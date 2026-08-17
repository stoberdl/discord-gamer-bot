package com.projects.apex;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.apex.AlsApiClient.RankSnapshot;
import com.projects.botconfig.AiConfig;
import com.projects.botconfig.AppPaths;
import com.projects.listeners.GamePresenceListener;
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
import java.util.HashSet;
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
import static com.projects.apex.ApexRankEmoji.emojiFor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tracks Apex Legends ranked play sessions and reports RP gained/lost.
 *
 * <p>A session starts when an {@code AI_TOOLS_FULL} member's Discord status shows
 * "Apex Legends"; it ends once every such member has been off Apex for 5
 * continuous minutes (tolerating brief tab-outs).
 *
 * <p>The whole session lives in a <b>single embed message</b>: posted at start,
 * edited in place every 15 minutes, and edited one final time into the recap
 * when the session ends. Each roster player's rank/RP is also appended to
 * {@code logs/apex_rank_history.jsonl} once per day for later graphing.
 */
public final class ApexSessionManager {
  private static final Logger logger = LoggerFactory.getLogger(ApexSessionManager.class);

  
  private static final String ISLAND3_ID = "100000000000000018";
  private static final Duration GRACE = Duration.ofMinutes(5);
  private static final long UPDATE_MINUTES = 1;
  private static final long DAILY_LOG_MINUTES = 24 * 60;
  // ALS calls run in batches of 4 with a multi-second breather between batches. The free-tier
  // key only allows ~2 req/sec, so calls inside a batch must ALSO stay >=600ms apart - the old
  // 300ms spacing burst at ~3.3/sec and tripped their limiter on every in-session sweep.
  private static final int API_BATCH_SIZE = 4;
  private static final long API_BATCH_PAUSE_MS = 5_000;
  private static final long API_INTRA_BATCH_MS = 600;
  private static final long STARTUP_SCAN_DELAY_SEC = 15; // let member chunking finish

  private static final Path LOG_FILE = Paths.get(AppPaths.PROJECT_DIR, "logs/apex_sessions.log");
  private static final Path HISTORY = Paths.get(AppPaths.PROJECT_DIR, "logs/apex_sessions.json");
  private static final Path ACTIVE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/apex_active_session.json");
  private static final Path RANK_HISTORY =
      Paths.get(AppPaths.PROJECT_DIR, "logs/apex_rank_history.jsonl");
  private static final DateTimeFormatter TS =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
  private static final DateTimeFormatter DATE_FMT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault());
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final Gson GSON_COMPACT = new Gson();

  private static final ScheduledExecutorService SCHED =
      Executors.newScheduledThreadPool(3, r -> {
        final Thread t = new Thread(r, "apex-session");
        t.setDaemon(true);
        return t;
      });

  /** Discord user IDs of trigger members currently shown as playing Apex. */
  private static final Set<String> playersOnApex = ConcurrentHashMap.newKeySet();

  private static JDA jda;
  private static Session active;
  private static Instant allOffSince;
  private static ScheduledFuture<?> updateTask;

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
    String currentLegend;
  }

  /** A play session. Times are epoch millis for clean JSON round-tripping. */
  static final class Session {
    long startMs;
    long endMs;
    String triggeredBy;
    String updateMessageId; // ID of the single embed message edited in-place
    List<TrackedPlayer> players = new ArrayList<>();
  }

  // ── lifecycle ────────────────────────────────────────────────────────────

  /** Called once on bot startup. */
  public static synchronized void start(final JDA jdaInstance) {
    jda = jdaInstance;
    if (!AlsApiClient.isConfigured()) {
      logger.warn("Apex tracker: APEX_API_KEY not set - tracking disabled");
      return;
    }
    logger.info("Apex tracker initializing - roster: {} player(s), output channel: {}",
        ApexRoster.all().size(), ApexConfig.getChannelId());
    SCHED.schedule(ApexSessionManager::startupScan, STARTUP_SCAN_DELAY_SEC, TimeUnit.SECONDS);
    SCHED.scheduleAtFixedRate(
        ApexSessionManager::logDailyRanks, 1, DAILY_LOG_MINUTES, TimeUnit.MINUTES);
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
          logger.info("Apex tracker: stored session found but nobody on Apex - finalizing it");
          endSession();
        } else {
          logger.info("Apex tracker: resuming stored session ({} player(s))",
              stored.players.size());
          updateTask = SCHED.scheduleAtFixedRate(ApexSessionManager::sessionUpdate,
              UPDATE_MINUTES, UPDATE_MINUTES, TimeUnit.MINUTES);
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

  // ── presence events (called by GamePresenceListener) ─────────────────────

  public static synchronized void onMemberApexStart(final Member member) {
    if (member == null || !isTriggerMember(member.getId())) {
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
      return; // session over already, or someone is (back) on Apex
    }
    if (Duration.between(allOffSince, Instant.now()).compareTo(GRACE) >= 0) {
      endSession();
    }
  }

  // ── session start / update / end ─────────────────────────────────────────

  private static void beginSession(final String triggeredBy) {
    final Session s = new Session();
    s.startMs = System.currentTimeMillis();
    s.triggeredBy = triggeredBy;
    int fetches = 0;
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
        tp.currentLegend = snap.get().selectedLegend();
        if (!snap.get().eaName().isBlank()) {
          tp.eaName = snap.get().eaName();
        }
      }
      // Seed the "current" fields so the first embed shows live data immediately.
      tp.endRp = tp.startRp;
      tp.endRank = tp.startRank;
      tp.endKnown = tp.startKnown;
      s.players.add(tp);
      batchPause(fetches++);
    }
    active = s;
    saveActive(s);
    logLine("SESSION START - trigger=" + triggeredBy + ", players=" + s.players.size());
    sendText(buildText(s, false), s);
    updateTask = SCHED.scheduleAtFixedRate(ApexSessionManager::sessionUpdate,
        UPDATE_MINUTES, UPDATE_MINUTES, TimeUnit.MINUTES);
  }

  /** Every UPDATE_MINUTES: re-snapshot RP and edit the live embed in place. */
  private static synchronized void sessionUpdate() {
    if (active == null) {
      return;
    }
    refreshCurrent(active);
    editText(buildText(active, false, true), active);
    logLine("SESSION UPDATE");
  }

  private static void endSession() {
    final Session s = active;
    if (s == null) {
      return;
    }
    s.endMs = System.currentTimeMillis();
    refreshCurrent(s);
    editText(buildText(s, true, true), s);
    logLine("SESSION END");
    if (updateTask != null) {
      updateTask.cancel(false);
      updateTask = null;
    }
    appendHistory(s);
    clearActive();
    active = null;
    allOffSince = null;
  }

  /** Re-fetches each player's current RP into the end* fields, in rate-friendly batches. */
  private static void refreshCurrent(final Session s) {
    for (int i = 0; i < s.players.size(); i++) {
      final TrackedPlayer tp = s.players.get(i);
      final Optional<RankSnapshot> snap = snapshot(tp);
      if (snap.isPresent()) {
        tp.endRp = snap.get().rp();
        tp.endRank = snap.get().rankLabel();
        tp.endKnown = true;
        tp.currentLegend = snap.get().selectedLegend();
      }
      if (i < s.players.size() - 1) {
        batchPause(i);
      }
    }
  }

  // ── text message ─────────────────────────────────────────────────────────

  private static String buildText(final Session s, final boolean ended) {
    return buildText(s, ended, false);
  }

  private static String buildText(final Session s, final boolean ended,
      final boolean filterZeroDelta) {
    final long endRef = ended ? s.endMs : System.currentTimeMillis();
    final Duration dur = Duration.ofMillis(Math.max(0, endRef - s.startMs));
    final StringBuilder sb = new StringBuilder();

    sb.append(ended ? "🏁 **APEX SESSION - COMPLETE**" : "🎮 **APEX SESSION - LIVE**");
    sb.append("  |  ").append(humanDuration(dur));
    if (!ended) {
      sb.append("  ·  started by **").append(s.triggeredBy).append("**");
    }
    sb.append('\n');

    if (s.players.isEmpty()) {
      sb.append("\n_No players tracked. Add players with `/apextrack add`._\n");
    }

    final String currentLabel = ended ? "End  " : "Now  ";
    int shown = 0;
    for (final TrackedPlayer tp : s.players) {
      if (filterZeroDelta && tp.startKnown && tp.endKnown
          && tp.endRp - tp.startRp == 0) {
        continue;
      }
      sb.append('\n');
      sb.append("**").append(displayName(tp)).append("**\n");
      sb.append("> Start · ").append(tp.startKnown
          ? emojiFor(tp.startRank) + tp.startRank + " · " + rp(tp.startRp) + " RP"
          : "_unavailable_").append('\n');
      sb.append("> ").append(currentLabel).append("· ");
      if (tp.startKnown && tp.endKnown) {
        sb.append(emojiFor(tp.endRank)).append(tp.endRank)
            .append(" · ").append(rp(tp.endRp)).append(" RP")
            .append("  **(").append(signed(tp.endRp - tp.startRp)).append(" RP)**");
      } else if (tp.endKnown) {
        sb.append(emojiFor(tp.endRank)).append(tp.endRank)
            .append(" · ").append(rp(tp.endRp)).append(" RP");
      } else {
        sb.append("_unavailable_");
      }
      sb.append('\n');
      if (tp.currentLegend != null && !tp.currentLegend.isBlank()) {
        sb.append("> Playing · ").append(ApexLegendEmoji.tagFor(tp.currentLegend))
            .append(tp.currentLegend).append('\n');
      }
      shown++;
    }
    if (shown == 0 && !s.players.isEmpty()) {
      sb.append("\n_No RP changes - all tracked players unchanged._\n");
    }

    final DateTimeFormatter timeFmt =
        DateTimeFormatter.ofPattern("h:mm a z").withZone(ZoneId.of("America/New_York"));
    sb.append("\n-# last updated · ").append(timeFmt.format(Instant.now()));
    return sb.toString();
  }

  /** Sends the session as a plain text message and stores its ID for later edits. */
  private static void sendText(final String text, final Session s) {
    final TextChannel channel = getOutputChannel();
    if (channel == null) {
      return;
    }
    channel.sendMessage(text).queue(msg -> {
      s.updateMessageId = msg.getId();
      saveActive(s);
    });
  }

  /** Edits the stored session message in place; falls back to a new message if it's gone. */
  private static void editText(final String text, final Session s) {
    final TextChannel channel = getOutputChannel();
    if (channel == null) {
      return;
    }
    if (s.updateMessageId == null) {
      sendText(text, s);
      return;
    }
    channel.editMessageById(s.updateMessageId, text).queue(
        null,
        err -> {
          logger.warn("Apex tracker: failed to edit message {} - sending new", s.updateMessageId);
          channel.sendMessage(text).queue(msg -> {
            s.updateMessageId = msg.getId();
            saveActive(s);
          });
        });
  }

  /**
   * Manually force-starts a session. Returns {@code false} if one is already active.
   * Called by {@code /apexsession start}.
   */
  public static synchronized boolean forceStart(final String triggeredBy) {
    if (active != null) {
      return false;
    }
    beginSession(triggeredBy);
    return true;
  }

  /**
   * Manually force-stops the active session. Returns {@code false} if nothing is active.
   * Called by {@code /apexsession stop}.
   */
  public static synchronized boolean forceStop() {
    if (active == null) {
      return false;
    }
    endSession();
    return true;
  }

  /** Status line for the {@code /apexsession} command. */
  public static synchronized String statusText() {
    if (active == null) {
      return "No Apex session active. Roster has " + ApexRoster.all().size() + " player(s).";
    }
    final Duration d = Duration.between(Instant.ofEpochMilli(active.startMs), Instant.now());
    return "Apex session active - running " + humanDuration(d) + ", tracking "
        + active.players.size() + " player(s); " + playersOnApex.size()
        + " member(s) currently on Apex.";
  }

  // ── daily rank logging ───────────────────────────────────────────────────

  /** Appends each roster player's rank/RP to apex_rank_history.jsonl, once per day. */
  private static void logDailyRanks() {
    try {
      final String today = DATE_FMT.format(Instant.now());
      final Set<String> alreadyLogged = uidsLoggedOn(today);
      int fetches = 0;
      for (final ApexRoster.Entry e : ApexRoster.all()) {
        if (e.uid != null && alreadyLogged.contains(e.uid)) {
          continue;
        }
        final String platform = e.platform != null ? e.platform : "PC";
        final Optional<RankSnapshot> snap = e.uid != null && !e.uid.isBlank()
            ? AlsApiClient.fetchByUid(e.uid, platform)
            : AlsApiClient.fetchByName(e.eaName, platform);
        if (snap.isPresent()) {
          appendRankHistory(today, snap.get());
        }
        batchPause(fetches++);
      }
    } catch (final RuntimeException e) {
      logger.error("Apex daily rank logging failed", e);
    }
  }

  private static Set<String> uidsLoggedOn(final String date) {
    final Set<String> uids = new HashSet<>();
    try {
      if (Files.exists(RANK_HISTORY)) {
        for (final String line : Files.readAllLines(RANK_HISTORY, StandardCharsets.UTF_8)) {
          if (line.isBlank()) {
            continue;
          }
          try {
            final JsonObject o = JsonParser.parseString(line).getAsJsonObject();
            if (date.equals(o.get("date").getAsString())) {
              uids.add(o.get("uid").getAsString());
            }
          } catch (final RuntimeException ignored) {
            // skip an unparseable line
          }
        }
      }
    } catch (final IOException e) {
      logger.warn("Failed to read apex_rank_history.jsonl", e);
    }
    return uids;
  }

  private static void appendRankHistory(final String date, final RankSnapshot rs) {
    final JsonObject o = new JsonObject();
    o.addProperty("date", date);
    o.addProperty("uid", rs.uid());
    o.addProperty("eaName", rs.eaName());
    o.addProperty("platform", rs.platform());
    o.addProperty("rankName", rs.rankName());
    o.addProperty("rankDiv", rs.rankDiv());
    o.addProperty("rp", rs.rp());
    o.addProperty("ts", System.currentTimeMillis());
    try {
      Files.createDirectories(RANK_HISTORY.getParent());
      Files.writeString(RANK_HISTORY, GSON_COMPACT.toJson(o) + System.lineSeparator(),
          StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
      logLine("RANK LOG " + date + " " + rs.eaName() + " " + rs.rankLabel() + " " + rs.rp() + "RP");
    } catch (final IOException e) {
      logger.warn("Failed to append apex_rank_history.jsonl", e);
    }
  }

  // ── helpers ──────────────────────────────────────────────────────────────

  private static Guild getGuild() {
    if (jda == null || jda.getGuilds().isEmpty()) {
      return null;
    }
    return jda.getGuilds().get(0);
  }

  
  static boolean isTriggerMember(final String userId) {
    return AiConfig.isFullToolsUser(userId) || ISLAND3_ID.equals(userId);
  }

  private static boolean isApexTrigger(final Member m) {
    if (m == null || !isTriggerMember(m.getId())) {
      return false;
    }
    for (final Activity a : m.getActivities()) {
      // Shared matcher: catches Apex whether shown directly or surfaced via Medal's combo.
      if (GamePresenceListener.indicatesApex(a)) {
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

  private static TextChannel getOutputChannel() {
    final String channelId = ApexConfig.getChannelId();
    if (jda == null || channelId == null || channelId.isBlank()) {
      logger.warn("Apex tracker: no output channel set - set one with /apextrack channel");
      return null;
    }
    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      logger.warn("Apex output channel {} not found", channelId);
    }
    return channel;
  }

  /**
   * Spaces ALS calls in a sweep: short gap within a batch, long pause at every
   * {@link #API_BATCH_SIZE}th call. {@code fetchIndex} is the 0-based count of calls made so far.
   */
  private static void batchPause(final int fetchIndex) {
    try {
      Thread.sleep((fetchIndex + 1) % API_BATCH_SIZE == 0 ? API_BATCH_PAUSE_MS : API_INTRA_BATCH_MS);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static String signed(final int n) {
    return (n >= 0 ? "+" : "") + rp(n);
  }

  private static String rp(final int n) {
    return String.format("%,d", n);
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
