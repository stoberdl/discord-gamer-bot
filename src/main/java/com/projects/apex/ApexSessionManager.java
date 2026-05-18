package com.projects.apex;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.projects.apex.AlsApiClient.RankSnapshot;
import com.projects.botconfig.AiConfig;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ApexSessionManager {
  private static final Logger logger = LoggerFactory.getLogger(ApexSessionManager.class);

  private static final String APEX_ACTIVITY = "Apex Legends";
  private static final Duration GRACE = Duration.ofMinutes(5);
  private static final long HOURLY_MINUTES = 60;
  private static final long API_SPACING_MS = 2200;  private static final long STARTUP_SCAN_DELAY_SEC = 15;
  private static final Path LOG_FILE = Paths.get(AppPaths.PROJECT_DIR, "logs/apex_sessions.log");
  private static final Path HISTORY = Paths.get(AppPaths.PROJECT_DIR, "logs/apex_sessions.json");
  private static final Path ACTIVE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/apex_active_session.json");
  private static final DateTimeFormatter TS =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  private static final ScheduledExecutorService SCHED =
      Executors.newScheduledThreadPool(2, r -> {
        final Thread t = new Thread(r, "apex-session");
        t.setDaemon(true);
        return t;
      });

  /** Discord user IDs of trigger members currently shown as playing Apex. */
  private static final Set<String> playersOnApex = ConcurrentHashMap.newKeySet();

  private static JDA jda;
  private static Session active;
  private static Instant allOffSince;
  private static ScheduledFuture<?> hourlyTask;

  private ApexSessionManager() {}

  // ── persisted data shapes ────────────────────────────────────────────────

  /** One tracked player's RP across a session. */
  static final class TrackedPlayer {
    String eaName;
    String platform;
    String uid;
    String discordUserId;
    int startRp;
    String startRank;
    boolean startKnown;
    int endRp;
    String endRank;
    boolean endKnown;
  }

  /** A play session. Times are epoch millis for clean JSON round-tripping. */
  static final class Session {
    long startMs;
    long endMs;
    String triggeredBy;
    String updateMessageId;    List<TrackedPlayer> players = new ArrayList<>();
  }

  // ── lifecycle ────────────────────────────────────────────────────────────

  /** Called once on bot startup. */
  public static synchronized void start(final JDA jdaInstance) {
    jda = jdaInstance;
    if (!AlsApiClient.isConfigured()) {
      logger.warn("Apex tracker: APEX_API_KEY not set — tracking disabled");
      return;
    }
    logger.info("Apex tracker initializing — roster: {} player(s), output channel: {}",
        ApexRoster.all().size(), ApexConfig.getChannelId());
    SCHED.schedule(ApexSessionManager::startupScan, STARTUP_SCAN_DELAY_SEC, TimeUnit.SECONDS);
  }

  /** Detects members already playing Apex and resumes/finalizes a stored session. */
  private static synchronized void startupScan() {
    try {
      if (jda != null) {
        for (final Guild guild : jda.getGuilds()) {
          for (final Member m : guild.getMembers()) {
            if (isApexTrigger(m)) {
              playersOnApex.add(m.getId());
            }
          }
        }
      }
      final Session stored = loadActive();
      if (stored != null) {
        active = stored;
        if (playersOnApex.isEmpty()) {
          logger.info("Apex tracker: stored session found but nobody on Apex — finalizing it");
          endSession();
        } else {
          logger.info("Apex tracker: resuming stored session ({} player(s))",
              stored.players.size());
          hourlyTask = SCHED.scheduleAtFixedRate(ApexSessionManager::hourlyUpdate,
              HOURLY_MINUTES, HOURLY_MINUTES, TimeUnit.MINUTES);
        }
      } else if (!playersOnApex.isEmpty()) {
        logger.info("Apex tracker: {} member(s) already on Apex at startup", playersOnApex.size());
        beginSession("startup");
      } else {
        logger.info("Apex tracker: idle, waiting for an Apex Legends status");
      }
    } catch (final RuntimeException e) {
      logger.error("Apex tracker startup scan failed", e);
    }
  }


  public static synchronized void onMemberApexStart(final Member member) {
    if (member == null || !AiConfig.isFullToolsUser(member.getId())) {
      return;
    }
    final boolean added = playersOnApex.add(member.getId());
    allOffSince = null;
    if (!added) {
      return;
    }
    logLine(member.getEffectiveName() + " started playing Apex");
    if (active == null) {
      beginSession(member.getEffectiveName());
    }
  }

  public static synchronized void onMemberApexStop(final Member member) {
    if (member == null || !playersOnApex.remove(member.getId())) {
      return;
    }
    logLine(member.getEffectiveName() + " stopped playing Apex");
    if (active != null && playersOnApex.isEmpty()) {
      allOffSince = Instant.now();
      SCHED.schedule(ApexSessionManager::graceCheck, GRACE.toSeconds() + 5, TimeUnit.SECONDS);
    }
  }

  private static synchronized void graceCheck() {
    if (active == null || !playersOnApex.isEmpty() || allOffSince == null) {
      return;    }
    if (Duration.between(allOffSince, Instant.now()).compareTo(GRACE) >= 0) {
      endSession();
    }
  }

  // ── session start / update / end ─────────────────────────────────────────

  private static void beginSession(final String triggeredBy) {
    final Session s = new Session();
    s.startMs = System.currentTimeMillis();
    s.triggeredBy = triggeredBy;
    for (final ApexRoster.Entry e : ApexRoster.all()) {
      final TrackedPlayer tp = new TrackedPlayer();
      tp.eaName = e.eaName;
      tp.platform = e.platform != null ? e.platform : "PC";
      tp.uid = e.uid;
      tp.discordUserId = e.discordUserId;
      final Optional<RankSnapshot> snap = snapshot(tp);
      if (snap.isPresent()) {
        tp.startRp = snap.get().rp();
        tp.startRank = snap.get().rankLabel();
        tp.startKnown = true;
        if (!snap.get().eaName().isBlank()) {
          tp.eaName = snap.get().eaName();
        }
      }
      s.players.add(tp);
      pause();
    }
    active = s;
    saveActive(s);
    logLine("SESSION START — trigger=" + triggeredBy + ", players=" + s.players.size());
    announceStart(triggeredBy, s);
    hourlyTask = SCHED.scheduleAtFixedRate(ApexSessionManager::hourlyUpdate,
        HOURLY_MINUTES, HOURLY_MINUTES, TimeUnit.MINUTES);
  }

  private static synchronized void hourlyUpdate() {
    if (active == null) {
      return;
    }
    for (final TrackedPlayer tp : active.players) {
      final Optional<RankSnapshot> snap = snapshot(tp);
      if (snap.isPresent()) {
        tp.endRp = snap.get().rp();
        tp.endRank = snap.get().rankLabel();
        tp.endKnown = true;
      }
      pause();
    }
    final String updateText = buildUpdateText(active);
    if (active.updateMessageId != null) {
      edit(active.updateMessageId, updateText);
    } else {
      sendAndStore(updateText, active);
    }
    logLine("HOURLY UPDATE");
  }

  
  private static String buildUpdateText(final Session s) {
    final StringBuilder sb = new StringBuilder("📊 **Apex session update** — RP so far\n");
    for (final TrackedPlayer tp : s.players) {
      if (!tp.startKnown || !tp.endKnown) {
        continue;      }
      final int delta = tp.endRp - tp.startRp;
      if (delta == 0) {
        continue;      }
      sb.append("• ").append(displayName(tp)).append(" — ")
          .append(tp.startRp).append(" → ").append(tp.endRp)
          .append(" (").append(signed(delta)).append(" RP)")
          .append("  [").append(tp.endRank).append("]\n");
    }
    return sb.toString().trim().isEmpty()
        ? "📊 **Apex session update** — no RP changes yet"
        : sb.toString();
  }

  private static void endSession() {
    final Session s = active;
    if (s == null) {
      return;
    }
    s.endMs = System.currentTimeMillis();
    for (final TrackedPlayer tp : s.players) {
      final Optional<RankSnapshot> snap = snapshot(tp);
      if (snap.isPresent()) {
        tp.endRp = snap.get().rp();
        tp.endRank = snap.get().rankLabel();
        tp.endKnown = true;
      }
      pause();
    }
    announceEnd(s);
    logLine("SESSION END");
    if (hourlyTask != null) {
      hourlyTask.cancel(false);
      hourlyTask = null;
    }
    appendHistory(s);
    clearActive();
    active = null;
    allOffSince = null;
  }


  private static void announceStart(final String triggeredBy, final Session s) {
    final StringBuilder sb = new StringBuilder();
    sb.append("🎮 **Apex tracking started** — ").append(triggeredBy)
        .append(" is playing Apex Legends.\n");
    if (s.players.isEmpty()) {
      sb.append("_No players on the tracking roster — add one with_ `/apextrack add`.");
    } else {
      sb.append("Starting RP:\n");
      for (final TrackedPlayer tp : s.players) {
        sb.append("• ").append(displayName(tp)).append(" — ");
        sb.append(tp.startKnown
            ? tp.startRp + " RP (" + tp.startRank + ")"
            : "RP unavailable");
        sb.append('\n');
      }
    }
    send(sb.toString());

    final String updateText = buildUpdateText(s);
    sendAndStore(updateText, s);
  }

  private static void announceEnd(final Session s) {
    final StringBuilder sb = new StringBuilder("🏁 **Apex session ended** — RP results\n");
    int changed = 0;
    int unknown = 0;
    for (final TrackedPlayer tp : s.players) {
      if (!tp.startKnown || !tp.endKnown) {
        unknown++;
        continue;
      }
      final int delta = tp.endRp - tp.startRp;
      if (delta == 0) {
        continue;      }
      changed++;
      sb.append("• ").append(displayName(tp)).append(" — ")
          .append(tp.startRp).append(" → ").append(tp.endRp)
          .append("  **").append(signed(delta)).append(" RP**  [").append(tp.endRank).append("]\n");
    }
    if (changed == 0) {
      sb.append("_No RP changes this session._\n");
    }
    if (unknown > 0) {
      sb.append("_(").append(unknown).append(" player(s) had no RP data this session.)_\n");
    }
    sb.append("_Duration: ")
        .append(humanDuration(Duration.ofMillis(Math.max(0, s.endMs - s.startMs))))
        .append('_');
    send(sb.toString());
  }

  /** Status line for the {@code /apexsession} command. */
  public static synchronized String statusText() {
    if (active == null) {
      return "No Apex session active. Roster has " + ApexRoster.all().size() + " player(s).";
    }
    final Duration d = Duration.between(Instant.ofEpochMilli(active.startMs), Instant.now());
    return "Apex session active — running " + humanDuration(d) + ", tracking "
        + active.players.size() + " player(s); " + playersOnApex.size()
        + " member(s) currently on Apex.";
  }

  // ── helpers ──────────────────────────────────────────────────────────────

  private static boolean isApexTrigger(final Member m) {
    if (m == null || !AiConfig.isFullToolsUser(m.getId())) {
      return false;
    }
    for (final Activity a : m.getActivities()) {
      if (a.getName() != null && a.getName().equalsIgnoreCase(APEX_ACTIVITY)) {
        return true;
      }
    }
    return false;
  }

  private static Optional<RankSnapshot> snapshot(final TrackedPlayer tp) {
    final String platform = tp.platform != null ? tp.platform : "PC";
    if (tp.uid != null && !tp.uid.isBlank()) {
      return AlsApiClient.fetchByUid(tp.uid, platform);
    }
    return AlsApiClient.fetchByName(tp.eaName, platform);
  }

  private static String displayName(final TrackedPlayer tp) {
    if (tp.discordUserId != null && !tp.discordUserId.isBlank() && jda != null) {
      for (final Guild guild : jda.getGuilds()) {
        final Member m = guild.getMemberById(tp.discordUserId);
        if (m != null) {
          return m.getEffectiveName() + " (" + tp.eaName + ")";
        }
      }
    }
    return tp.eaName;
  }

  private static void send(final String message) {
    final TextChannel channel = getOutputChannel();
    if (channel == null) {
      return;
    }
    channel.sendMessage(message).queue();
  }

  
  private static void sendAndStore(final String message, final Session s) {
    final TextChannel channel = getOutputChannel();
    if (channel == null) {
      return;
    }
    channel.sendMessage(message).queue(msg -> {
      s.updateMessageId = msg.getId();
      saveActive(s);
    });
  }

  
  private static void edit(final String messageId, final String newContent) {
    final TextChannel channel = getOutputChannel();
    if (channel == null) {
      return;
    }
    channel.editMessageById(messageId, newContent).queue(
        null,
        err -> {
          logger.warn("Apex tracker: failed to edit message {} — sending new", messageId);
          channel.sendMessage(newContent).queue();
        });
  }

  private static TextChannel getOutputChannel() {
    final String channelId = ApexConfig.getChannelId();
    if (jda == null || channelId == null || channelId.isBlank()) {
      logger.warn("Apex tracker: no output channel set — set one with /apextrack channel");
      return null;
    }
    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      logger.warn("Apex output channel {} not found", channelId);
    }
    return channel;
  }

  private static void pause() {
    try {
      Thread.sleep(API_SPACING_MS);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static String signed(final int n) {
    return (n >= 0 ? "+" : "") + n;
  }

  private static String humanDuration(final Duration d) {
    final long h = d.toHours();
    final long m = d.toMinutesPart();
    return h > 0 ? h + "h " + m + "m" : m + "m";
  }

  private static void logLine(final String text) {
    final String line = TS.format(Instant.now()) + "  " + text + System.lineSeparator();
    logger.info("[apex] {}", text);
    try {
      Files.createDirectories(LOG_FILE.getParent());
      Files.writeString(LOG_FILE, line, StandardCharsets.UTF_8,
          StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    } catch (final IOException e) {
      logger.warn("Failed to append apex_sessions.log", e);
    }
  }

  private static void saveActive(final Session s) {
    try {
      Files.createDirectories(ACTIVE_FILE.getParent());
      Files.writeString(ACTIVE_FILE, GSON.toJson(s), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.warn("Failed to persist active Apex session", e);
    }
  }

  private static Session loadActive() {
    try {
      if (Files.exists(ACTIVE_FILE)) {
        return GSON.fromJson(Files.readString(ACTIVE_FILE), Session.class);
      }
    } catch (final IOException | RuntimeException e) {
      logger.warn("Failed to read stored active Apex session", e);
    }
    return null;
  }

  private static void clearActive() {
    try {
      Files.deleteIfExists(ACTIVE_FILE);
    } catch (final IOException e) {
      logger.warn("Failed to clear stored active Apex session", e);
    }
  }

  private static void appendHistory(final Session s) {
    try {
      Files.createDirectories(HISTORY.getParent());
      final List<Session> all = new ArrayList<>();
      if (Files.exists(HISTORY)) {
        final Session[] existing = GSON.fromJson(Files.readString(HISTORY), Session[].class);
        if (existing != null) {
          for (final Session e : existing) {
            all.add(e);
          }
        }
      }
      all.add(s);
      Files.writeString(HISTORY, GSON.toJson(all), StandardCharsets.UTF_8);
    } catch (final IOException | RuntimeException e) {
      logger.warn("Failed to append apex_sessions.json", e);
    }
  }
}
