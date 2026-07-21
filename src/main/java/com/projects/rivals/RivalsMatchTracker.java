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
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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
import net.dv8tion.jda.api.JDA;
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
  
  private static final Set<Integer> IGNORED_MODES = Set.of(5, 6, 7);

  private static final Path STATE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/rivals_match_state.json");
  private static final Path SCRAPER =
      Paths.get(AppPaths.PROJECT_DIR, "scripts/scrape-rivalsmeta-player.js");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  private static final ZoneId EASTERN = ZoneId.of("America/New_York");
  private static final DateTimeFormatter WHEN_FMT =
      DateTimeFormatter.ofPattern("h:mm a z").withZone(EASTERN);
  private static final long POST_DELAY_MS = 1200;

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
    final java.time.ZonedDateTime now = java.time.ZonedDateTime.now(EASTERN);
    if (now.getHour() < QUIET_END_HOUR) {
      final long untilEight = java.time.Duration.between(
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

    try {
      cycle(uid, entry.get());
    } catch (final RuntimeException e) {
      logger.error("Rivals tracker: cycle failed for {}", uid, e);
    } finally {
      lastCycleEndMs = System.currentTimeMillis();
      scheduleNext(uid, ThreadLocalRandom.current()
          .nextLong(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES + 1));
    }
  }

  private static void cycle(final String uid, final RivalsRoster.Entry entry) {
    final Optional<JsonObject> result = runScraper(uid);
    if (result.isEmpty()) {
      logger.warn("Rivals tracker: scraper returned nothing for {} - will retry next cycle", uid);
      return;
    }
    final JsonObject json = result.get();
    final String update = optString(json, "update");
    final JsonArray matches = json.has("matches") ? json.getAsJsonArray("matches")
        : new JsonArray();
    logger.info("Rivals tracker: {} scraped - update={}, {} match(es) returned",
        uid, update, matches.size());

    final PlayerState st;
    synchronized (RivalsMatchTracker.class) {
      st = players.computeIfAbsent(uid, k -> new PlayerState());
    }

    if (!st.baselined) {
      for (final JsonElement el : matches) {
        st.seenMatchUids.add(optString(el.getAsJsonObject(), "match_uid"));
      }
      st.baselined = true;
      updateLastRs(st, matches);
      saveState();
      logger.info("Rivals tracker: baselined {} with {} match(es) - nothing announced",
          uid, matches.size());
      return;
    }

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

    if (fresh.isEmpty()) {
      logger.info("Rivals tracker: no new matches for {}", uid);
      saveState();
      return;
    }

    final String display = entry.name != null && !entry.name.isBlank()
        ? entry.name : optString(json, "name");
    final String report = buildMatchReport(display, entry.discordUserId, fresh);
    if (!postToChannel(report)) {
      logger.warn("Rivals tracker: post failed for {} - matches stay unseen for retry", uid);
      return;
    }
    for (final JsonObject m : fresh) {
      st.seenMatchUids.add(optString(m, "match_uid"));
    }
    trimSeen(st);
    updateLastRs(st, matches);
    saveState();
    logger.info("Rivals tracker: announced {} new match(es) for {}", fresh.size(), uid);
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

  private static void trimSeen(final PlayerState st) {
    while (st.seenMatchUids.size() > MAX_SEEN_PER_PLAYER) {
      final var it = st.seenMatchUids.iterator();
      it.next();
      it.remove();
    }
  }

  // ── scraper invocation ──────────────────────────────────────────────────

  private static Optional<JsonObject> runScraper(final String uid) {
    try {
      final ProcessBuilder pb = new ProcessBuilder(
          "node", SCRAPER.toString(), "--uid", uid);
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

  
  static String buildMatchReport(final String name, final String discordUserId,
      final List<JsonObject> newMatches) {
    final StringBuilder sb = new StringBuilder();
    sb.append("🕷️ **MARVEL RIVALS - ").append(name).append("** - ")
        .append(newMatches.size()).append(" new match(es)");
    if (discordUserId != null && !discordUserId.isBlank()) {
      sb.append(" - <@").append(discordUserId).append('>');
    }
    sb.append('\n');

    int wins = 0;
    int losses = 0;
    int netRs = 0;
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

      sb.append(RivalsHeroEmoji.tagFor(optInt(m, "hero_id", 0)));
      sb.append("**").append(result.isEmpty() ? "?" : result).append("** · ");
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
        netRs += delta;
        anyRs = true;
        if (has(m, "rs_total")) {
          nowRs = optInt(m, "rs_total", 0);
          nowRank = rank;
        }
      }
      if (bool(m, "mvp")) {
        sb.append(" · MVP");
      } else if (bool(m, "svp")) {
        sb.append(" · SVP");
      }
      sb.append('\n');
    }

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
    sb.append("\n-# last checked · ").append(WHEN_FMT.format(Instant.now()));
    return sb.toString();
  }


  private static boolean postToChannel(final String text) {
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
    final List<String> chunks = splitForDiscord(text, 2000);
    for (int i = 0; i < chunks.size(); i++) {
      if (i > 0) {
        try {
          Thread.sleep(POST_DELAY_MS);
        } catch (final InterruptedException ie) {
          Thread.currentThread().interrupt();
          return false;
        }
      }
      channel.sendMessage(chunks.get(i)).queue(null,
          err -> logger.warn("Rivals tracker: failed to post: {}", err.getMessage()));
    }
    return true;
  }

  
  static List<String> splitForDiscord(final String text, final int limit) {
    final List<String> chunks = new ArrayList<>();
    String rest = text == null ? "" : text;
    while (rest.length() > limit) {
      int cut = rest.lastIndexOf("\n\n", limit);
      if (cut <= 0) {
        cut = rest.lastIndexOf('\n', limit);
      }
      if (cut <= 0) {
        cut = rest.lastIndexOf(' ', limit);
      }
      if (cut <= 0) {
        cut = limit;
      }
      chunks.add(rest.substring(0, cut).stripTrailing());
      rest = rest.substring(cut).stripLeading();
    }
    if (!rest.isBlank()) {
      chunks.add(rest);
    }
    return chunks;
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
        playersJson.add(e.getKey(), o);
      }
      state.add("players", playersJson);
      Files.writeString(STATE_FILE, GSON.toJson(state), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Rivals tracker: failed to save state", e);
    }
  }
}
