package com.projects.rivals;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class RivalsMatchTracker {
  private static final Logger logger = LoggerFactory.getLogger(RivalsMatchTracker.class);

  private static final long MIN_DELAY_MINUTES = 60;
  private static final long MAX_DELAY_MINUTES = 270;  /** Minimum gap between any two players' cycles; colliding timers defer randomly. */
  private static final long MIN_GAP_MINUTES = 3;
  /** No cycles run between midnight and this hour (ET). */
  private static final int QUIET_END_HOUR = 8;
  private static final long SCRAPER_TIMEOUT_MINUTES = 9;
  private static final int MAX_SEEN_PER_PLAYER = 100;
  /** Embed description hard cap is 4096; leave headroom. */
  private static final int MAX_DESCRIPTION = 4000;
  /** Quick Play / Tutorial / Practice / Practice vs AI - never announced. */
  private static final Set<Integer> IGNORED_MODES = Set.of(1, 5, 6, 7);

  private static final int COLOR_WIN = 0x2ecc71;
  private static final int COLOR_LOSS = 0xe74c3c;
  private static final int COLOR_EVEN = 0xf1c40f;

  private static final Path STATE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/rivals_match_state.json");
  private static final Path SCRAPER =
      Paths.get(AppPaths.PROJECT_DIR, "scripts/scrape-rivalsmeta-player.js");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  private static final ZoneId EASTERN = ZoneId.of("America/New_York");

  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "rivals-tracker");
        t.setDaemon(true);
        return t;
      });

  private static JDA jda;

  private static final class PlayerState {
    boolean baselined;
    final LinkedHashSet<String> seenMatchUids = new LinkedHashSet<>();
    Integer lastRsTotal;
    
    long lastSeenTs;
  }

  /** uid -> tracking state (persisted). */
  private static final Map<String, PlayerState> players = new HashMap<>();
  /** uid -> the pending scheduled run, so re-adds don't double-schedule. */
  private static final Map<String, ScheduledFuture<?>> nextRuns = new HashMap<>();

  private RivalsMatchTracker() {}

  /** Called once on bot startup. */
  public static synchronized void start(final JDA jdaInstance) {
    jda = jdaInstance;
    loadState();
    final List<RivalsRoster.Entry> roster = RivalsRoster.all();
    logger.info("Rivals tracker starting - {} player(s), random {}-{}min cycles, channel {}",
        roster.size(), MIN_DELAY_MINUTES, MAX_DELAY_MINUTES, RivalsConfig.getChannelId());
    for (int i = 0; i < roster.size(); i++) {
      scheduleNext(roster.get(i).uid, 3 + i * 8L);
    }
  }

  
  public static synchronized void trackNow(final String uid) {
    scheduleNext(uid, 1);
  }

  /**
   * On-demand profile pull for {@code /rivalstrack lookup|refresh}. Runs on the
   * tracker thread (so only one chromium ever runs) and bypasses the quiet-hours
   * and spacing guards - this is a human asking, not the automatic poller.
   * With {@code update} the site's Update button is clicked first and, for
   * tracked players, the returned matches are folded into tracker state so the
   * scheduled cycle won't re-announce them (and its timer is re-rolled).
   * Callbacks fire on the tracker thread: {@code onDone} gets the profile embed,
   * {@code onFail} a short human-readable reason.
   */
  public static void profileNow(final String uid, final String displayName,
      final boolean update, final java.util.function.Consumer<MessageEmbed> onDone,
      final java.util.function.Consumer<String> onFail) {
    SCHED.execute(() -> {
      try {
        final Optional<JsonObject> result = runScraper(uid, update, 0L);
        if (update) {
          lastCycleEndMs = System.currentTimeMillis();        }
        if (result.isEmpty()) {
          onFail.accept("rivalsmeta scrape failed or timed out - try again in a bit");
          return;
        }
        final JsonObject json = result.get();
        final JsonArray matches = json.has("matches")
            ? json.getAsJsonArray("matches") : new JsonArray();

        // Profile view: oldest-first like tracker posts; hide only tutorial/practice
        // modes - Quick Play stays visible here even though it's not auto-announced.
        final List<JsonObject> shown = new ArrayList<>();
        for (int i = matches.size() - 1; i >= 0; i--) {
          final JsonObject m = matches.get(i).getAsJsonObject();
          if (!Set.of(5, 6, 7).contains(optInt(m, "game_mode_id", 0))) {
            shown.add(m);
          }
        }
        if (shown.isEmpty()) {
          onFail.accept("no recent matches on that profile");
          return;
        }
        final String name = displayName != null && !displayName.isBlank()
            ? displayName : optString(json, "name");
        final MessageEmbed embed = new EmbedBuilder()
            .setAuthor(name, "https://rivalsmeta.com/player/" + uid)
            .setDescription(buildProfileDescription(shown))
            .setColor(colorFor(shown))
            .setFooter("rivalsmeta tracker · " + updateLabel(optString(json, "update")))
            .setTimestamp(Instant.now())
            .build();
        if (update) {
          absorbIntoState(uid, matches);
        }
        onDone.accept(embed);
      } catch (final RuntimeException e) {
        logger.error("Rivals tracker: on-demand profile failed for {}", uid, e);
        onFail.accept("something broke pulling that profile - check the logs");
      }
    });
  }

  /** Footer label for the scraper's update status. Package-private for tests. */
  static String updateLabel(final String status) {
    return switch (status) {
      case "refreshed" -> "profile refreshed";
      case "on_cooldown" -> "update on cooldown (30min) - showing latest";
      case "timeout" -> "refresh still processing - showing latest";
      case "declined" -> "update rejected by site - showing latest";
      default -> "no refresh requested";
    };
  }

  
  private static void absorbIntoState(final String uid, final JsonArray newestFirst) {
    if (RivalsRoster.findByUid(uid).isEmpty()) {
      return;
    }
    final PlayerState st;
    synchronized (RivalsMatchTracker.class) {
      st = players.computeIfAbsent(uid, k -> new PlayerState());
    }
    for (final JsonElement el : newestFirst) {
      final String matchUid = optString(el.getAsJsonObject(), "match_uid");
      if (!matchUid.isEmpty()) {
        st.seenMatchUids.add(matchUid);
      }
    }
    st.baselined = true;
    trimSeen(st);
    updateLastRs(st, newestFirst);
    advanceHighWater(st, newestFirst);
    saveState();
    scheduleNext(uid, ThreadLocalRandom.current()
        .nextLong(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES + 1));
  }

  private static synchronized void scheduleNext(final String uid, final long delayMinutes) {
    final ScheduledFuture<?> existing = nextRuns.get(uid);
    if (existing != null) {
      existing.cancel(false);
    }
    nextRuns.put(uid,
        SCHED.schedule(() -> runPlayer(uid), delayMinutes, TimeUnit.MINUTES));
    logger.info("Rivals tracker: next check for {} in {}min", uid, delayMinutes);
  }

  // ── the per-player cycle ────────────────────────────────────────────────

  /** End of the last completed cycle, for spacing different players' runs apart. */
  private static volatile long lastCycleEndMs;

  private static void runPlayer(final String uid) {
    final Optional<RivalsRoster.Entry> entry = RivalsRoster.findByUid(uid);
    if (entry.isEmpty()) {
      logger.info("Rivals tracker: {} no longer on roster - stopping its loop", uid);
      synchronized (RivalsMatchTracker.class) {
        nextRuns.remove(uid);
      }
      return;
    }

    // Quiet window: nothing runs midnight-8am ET; defer to after 8am with jitter.
    final ZonedDateTime now = ZonedDateTime.now(EASTERN);
    if (now.getHour() < QUIET_END_HOUR) {
      final long untilEight = Duration.between(
          now, now.withHour(QUIET_END_HOUR).withMinute(0).withSecond(0)).toMinutes();
      final long delay = Math.max(1, untilEight) + ThreadLocalRandom.current().nextLong(0, 46);
      logger.info("Rivals tracker: quiet hours - deferring {} for {}min (to ~8am ET)",
          uid, delay);
      scheduleNext(uid, delay);
      return;
    }

    // Spacing: if another player's cycle just ran, defer instead of running
    // back-to-back so the site never sees two profile updates in quick succession.
    if (lastCycleEndMs > 0
        && System.currentTimeMillis() - lastCycleEndMs < MIN_GAP_MINUTES * 60_000L) {
      final long delay = ThreadLocalRandom.current().nextLong(MIN_GAP_MINUTES, 11);
      logger.info("Rivals tracker: spacing - deferring {} for {}min", uid, delay);
      scheduleNext(uid, delay);
      return;
    }

    boolean ok = false;
    try {
      ok = cycle(uid, entry.get());
    } catch (final RuntimeException e) {
      logger.error("Rivals tracker: cycle failed for {}", uid, e);
    } finally {
      lastCycleEndMs = System.currentTimeMillis();
      scheduleNext(uid, ok
          ? ThreadLocalRandom.current().nextLong(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES + 1)
          : ThreadLocalRandom.current().nextLong(15, 31));
    }
  }

  private static boolean cycle(final String uid, final RivalsRoster.Entry entry) {
    final PlayerState st;
    synchronized (RivalsMatchTracker.class) {
      st = players.computeIfAbsent(uid, k -> new PlayerState());
    }

    final long since = st.baselined ? st.lastSeenTs : 0L;
    final Optional<JsonObject> result = runScraper(uid, true, since);
    if (result.isEmpty()) {
      logger.warn("Rivals tracker: scraper returned nothing for {} - retrying soon", uid);
      return false;
    }
    final JsonObject json = result.get();
    final String update = optString(json, "update");
    final JsonArray matches = json.has("matches") ? json.getAsJsonArray("matches")
        : new JsonArray();
    logger.info("Rivals tracker: {} scraped - update={}, since={}, {} match(es) returned",
        uid, update, since, matches.size());

    final String display = entry.name != null && !entry.name.isBlank()
        ? entry.name : optString(json, "name");

    // Announceable matches the tracker hasn't seen yet, oldest-first
    // (the script returns newest-first).
    final List<JsonObject> fresh = new ArrayList<>();
    for (int i = matches.size() - 1; i >= 0; i--) {
      final JsonObject m = matches.get(i).getAsJsonObject();
      final String matchUid = optString(m, "match_uid");
      if (matchUid.isEmpty() || st.seenMatchUids.contains(matchUid)) {
        continue;
      }
      if (IGNORED_MODES.contains(optInt(m, "game_mode_id", 0))) {
        st.seenMatchUids.add(matchUid);        continue;
      }
      fresh.add(m);
    }

    advanceHighWater(st, matches);

    if (fresh.isEmpty()) {
      logger.info("Rivals tracker: no new matches for {}", uid);
      st.baselined = true;
      saveState();
      return true;
    }

    final boolean kickoff = !st.baselined;
    final String content = kickoff
        ? "🕷️ **MARVEL RIVALS** · now tracking **" + display + "** · recent matches"
        : "🕷️ **MARVEL RIVALS** · **" + display + "** · " + fresh.size() + " new match(es)";
    if (!postEmbed(content, display, uid, fresh)) {
      logger.warn("Rivals tracker: post failed for {} - matches stay unseen for retry", uid);
      return false;
    }
    for (final JsonObject m : fresh) {
      st.seenMatchUids.add(optString(m, "match_uid"));
    }
    st.baselined = true;
    trimSeen(st);
    updateLastRs(st, matches);
    saveState();
    logger.info("Rivals tracker: announced {} match(es) for {} ({})",
        fresh.size(), uid, kickoff ? "kickoff" : "update");
    return true;
  }

  /** Remembers the newest competitive RS total for cross-batch context. */
  private static void updateLastRs(final PlayerState st, final JsonArray newestFirst) {
    for (final JsonElement el : newestFirst) {
      final JsonObject m = el.getAsJsonObject();
      if (optInt(m, "game_mode_id", 0) == 2 && has(m, "rs_total")) {
        st.lastRsTotal = optInt(m, "rs_total", 0);
        return;
      }
    }
  }

  
  private static void advanceHighWater(final PlayerState st, final JsonArray matches) {
    final long newest = newestTimestamp(matches);
    if (newest > st.lastSeenTs) {
      st.lastSeenTs = newest;
    }
  }

  
  static long newestTimestamp(final JsonArray matches) {
    long max = 0;
    for (final JsonElement el : matches) {
      final long ts = optLong(el.getAsJsonObject(), "timestamp", 0);
      if (ts > max) {
        max = ts;
      }
    }
    return max;
  }

  private static void trimSeen(final PlayerState st) {
    while (st.seenMatchUids.size() > MAX_SEEN_PER_PLAYER) {
      final var it = st.seenMatchUids.iterator();
      it.next();
      it.remove();
    }
  }

  // ── scraper invocation ──────────────────────────────────────────────────

  private static Optional<JsonObject> runScraper(final String uid, final boolean update,
      final long since) {
    try {
      final List<String> cmd = new ArrayList<>(
          List.of("node", SCRAPER.toString(), "--uid", uid));
      if (!update) {
        cmd.add("--no-update");
      }
      if (since > 0) {
        cmd.add("--since");
        cmd.add(Long.toString(since));
      }
      final ProcessBuilder pb = new ProcessBuilder(cmd);
      pb.directory(new File(AppPaths.PROJECT_DIR));
      final Process p = pb.start();

      final StringBuilder out = new StringBuilder();
      final StringBuilder err = new StringBuilder();
      final Thread outReader = Thread.startVirtualThread(() -> {
        try (var r = p.inputReader(StandardCharsets.UTF_8)) {
          r.lines().forEach(l -> out.append(l).append('\n'));
        } catch (final IOException e) {
          logger.warn("Rivals tracker: stdout read failed: {}", e.getMessage());
        }
      });
      Thread.startVirtualThread(() -> {
        try (var r = p.errorReader(StandardCharsets.UTF_8)) {
          r.lines().forEach(l -> err.append(l).append('\n'));
        } catch (final IOException e) {
        }
      });

      if (!p.waitFor(SCRAPER_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
        p.destroyForcibly();
        logger.warn("Rivals tracker: scraper timed out for {} after {}min",
            uid, SCRAPER_TIMEOUT_MINUTES);
        return Optional.empty();
      }
      outReader.join(3000);
      if (p.exitValue() != 0) {
        logger.warn("Rivals tracker: scraper exit {} for {}: {}",
            p.exitValue(), uid, err.toString().strip());
        return Optional.empty();
      }
      return Optional.of(JsonParser.parseString(out.toString()).getAsJsonObject());
    } catch (final IOException | RuntimeException e) {
      logger.error("Rivals tracker: scraper invocation failed for {}", uid, e);
      return Optional.empty();
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    }
  }

  // ── report building (programmatic, no AI) ───────────────────────────────

  
  static String buildMatchLines(final List<JsonObject> newMatches) {
    final StringBuilder sb = new StringBuilder();
    for (final JsonObject m : newMatches) {
      final String result = optString(m, "result");
      sb.append(RivalsHeroEmoji.tagFor(optInt(m, "hero_id", 0)));
      sb.append("**").append(result.isEmpty() ? "?" : result).append("** ");
      sb.append(optString(m, "hero"));
      sb.append(" · ").append(optInt(m, "kills", 0)).append('/')
          .append(optInt(m, "deaths", 0)).append('/').append(optInt(m, "assists", 0));
      if (has(m, "kda")) {
        sb.append(" (").append(String.format("%.1f", m.get("kda").getAsDouble())).append(')');
      }
      sb.append(" · ").append(optString(m, "mode"));
      final String map = optString(m, "map");
      if (!map.isEmpty()) {
        sb.append(" · ").append(map);
      }
      if (has(m, "rs_delta")) {
        final int delta = optInt(m, "rs_delta", 0);
        sb.append(" · **").append(delta >= 0 ? "+" : "").append(delta).append(" RS**");
        final String rank = optString(m, "rank");
        if (!rank.isEmpty()) {
          sb.append(" (").append(rank).append(')');
        }
      }
      if (bool(m, "mvp")) {
        sb.append(" · 🏅 MVP");
      } else if (bool(m, "svp")) {
        sb.append(" · 🎖️ SVP");
      }
      sb.append('\n');
    }
    return sb.toString().stripTrailing();
  }

  
  static String buildSummary(final List<JsonObject> newMatches) {
    int wins = 0;
    int losses = 0;
    int netRs = 0;
    int mvps = 0;
    int svps = 0;
    boolean anyRs = false;
    Integer nowRs = null;
    String nowRank = null;
    for (final JsonObject m : newMatches) {
      final String result = optString(m, "result");
      if ("W".equals(result)) {
        wins++;
      } else if ("L".equals(result)) {
        losses++;
      }
      if (bool(m, "mvp")) {
        mvps++;
      } else if (bool(m, "svp")) {
        svps++;
      }
      if (has(m, "rs_delta")) {
        netRs += optInt(m, "rs_delta", 0);
        anyRs = true;
        if (has(m, "rs_total")) {
          nowRs = optInt(m, "rs_total", 0);
          nowRank = optString(m, "rank");
        }
      }
    }
    final StringBuilder sb = new StringBuilder();
    sb.append("**").append(wins).append("W-").append(losses).append("L**");
    final int decided = wins + losses;
    if (decided > 0) {
      sb.append(" (").append(Math.round(100.0 * wins / decided)).append("%)");
    }
    if (anyRs) {
      sb.append(" · net **").append(netRs >= 0 ? "+" : "").append(netRs).append(" RS**");
      if (nowRs != null) {
        sb.append(" · now **").append(nowRs).append(" RS**");
        if (nowRank != null && !nowRank.isEmpty()) {
          sb.append(" (").append(nowRank).append(')');
        }
      }
    }
    if (mvps > 0) {
      sb.append(" · 🏅 ").append(mvps).append(" MVP");
    }
    if (svps > 0) {
      sb.append(" · 🎖️ ").append(svps).append(" SVP");
    }
    return sb.toString();
  }

  
  static String buildProfileDescription(final List<JsonObject> matches) {
    final String description = buildMatchLines(matches) + "\n\n" + buildSummary(matches);
    return description.length() > MAX_DESCRIPTION
        ? description.substring(0, MAX_DESCRIPTION) : description;
  }

  /** Embed color from the batch's W/L balance. Package-private for tests. */
  static int colorFor(final List<JsonObject> newMatches) {
    int wins = 0;
    int losses = 0;
    for (final JsonObject m : newMatches) {
      final String result = optString(m, "result");
      if ("W".equals(result)) {
        wins++;
      } else if ("L".equals(result)) {
        losses++;
      }
    }
    return wins > losses ? COLOR_WIN : losses > wins ? COLOR_LOSS : COLOR_EVEN;
  }


  private static boolean postEmbed(final String content, final String display,
      final String uid, final List<JsonObject> newMatches) {
    if (jda == null) {
      return false;
    }
    final String channelId = RivalsConfig.getChannelId();
    if (channelId == null) {
      logger.warn("Rivals tracker: no output channel configured (/rivalstrack channel)");
      return false;
    }
    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      logger.warn("Rivals tracker: channel {} not found", channelId);
      return false;
    }
    final MessageEmbed embed = new EmbedBuilder()
        .setAuthor(display, "https://rivalsmeta.com/player/" + uid)
        .setDescription(buildProfileDescription(newMatches))
        .setColor(colorFor(newMatches))
        .setFooter("rivalsmeta tracker")
        .setTimestamp(Instant.now())
        .build();
    channel.sendMessageEmbeds(embed).setContent(content).queue(null,
        err -> logger.warn("Rivals tracker: failed to post: {}", err.getMessage()));
    return true;
  }

  // ── json helpers ────────────────────────────────────────────────────────

  private static boolean has(final JsonObject o, final String key) {
    return o.has(key) && !o.get(key).isJsonNull();
  }

  private static String optString(final JsonObject o, final String key) {
    return has(o, key) ? o.get(key).getAsString() : "";
  }

  private static int optInt(final JsonObject o, final String key, final int def) {
    return has(o, key) ? o.get(key).getAsInt() : def;
  }

  private static long optLong(final JsonObject o, final String key, final long def) {
    return has(o, key) ? o.get(key).getAsLong() : def;
  }

  private static boolean bool(final JsonObject o, final String key) {
    return has(o, key) && o.get(key).getAsBoolean();
  }

  // ── state persistence ───────────────────────────────────────────────────

  private static void loadState() {
    try {
      if (Files.exists(STATE_FILE)) {
        final JsonObject state = JsonParser.parseString(
            Files.readString(STATE_FILE)).getAsJsonObject();
        if (state.has("players")) {
          for (final var e : state.getAsJsonObject("players").entrySet()) {
            final JsonObject o = e.getValue().getAsJsonObject();
            final PlayerState st = new PlayerState();
            st.baselined = o.has("baselined") && o.get("baselined").getAsBoolean();
            if (o.has("seenMatchUids")) {
              o.getAsJsonArray("seenMatchUids").forEach(id ->
                  st.seenMatchUids.add(id.getAsString()));
            }
            if (has(o, "lastRsTotal")) {
              st.lastRsTotal = o.get("lastRsTotal").getAsInt();
            }
            if (has(o, "lastSeenTs")) {
              st.lastSeenTs = o.get("lastSeenTs").getAsLong();
            }
            players.put(e.getKey(), st);
          }
        }
        logger.info("Rivals tracker: loaded state for {} player(s)", players.size());
      }
    } catch (final IOException | RuntimeException e) {
      logger.warn("Rivals tracker: could not load state", e);
    }
  }

  private static synchronized void saveState() {
    try {
      Files.createDirectories(STATE_FILE.getParent());
      final JsonObject state = new JsonObject();
      final JsonObject playersJson = new JsonObject();
      for (final var e : players.entrySet()) {
        final JsonObject o = new JsonObject();
        o.addProperty("baselined", e.getValue().baselined);
        final JsonArray ids = new JsonArray();
        e.getValue().seenMatchUids.forEach(ids::add);
        o.add("seenMatchUids", ids);
        if (e.getValue().lastRsTotal != null) {
          o.addProperty("lastRsTotal", e.getValue().lastRsTotal);
        }
        if (e.getValue().lastSeenTs > 0) {
          o.addProperty("lastSeenTs", e.getValue().lastSeenTs);
        }
        playersJson.add(e.getKey(), o);
      }
      state.add("players", playersJson);
      Files.writeString(STATE_FILE, GSON.toJson(state), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Rivals tracker: failed to save state", e);
    }
  }
}
