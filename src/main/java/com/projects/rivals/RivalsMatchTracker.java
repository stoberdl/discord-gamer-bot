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
import java.io.OutputStream;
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
  private static final long MAX_DELAY_MINUTES = 270;  /**
   * Cadence while a session is live. The site only accepts an Update every 30
   * min, so this is the read-only "has a teammate's refresh backfilled anything"
   * check; the refresh click itself lands whenever the cooldown has lapsed.
   */
  private static final long SESSION_POLL_MINUTES = 12;
  /** Nominal retry after a scraper failure. */
  private static final long RETRY_MINUTES = 20;
  /** jitter() spreads a delay across [base*LOW, base*HIGH]. */
  private static final double JITTER_LOW = 0.55;
  private static final double JITTER_HIGH = 1.5;
  /** A session with no new matches for this long is over. */
  private static final long SESSION_IDLE_CLOSE_MINUTES = 50;
  /** Minimum gap between any two players' cycles; colliding timers defer randomly. */
  private static final long MIN_GAP_MINUTES = 3;
  /** No cycles run between midnight and this hour (ET). */
  private static final int QUIET_END_HOUR = 8;
  private static final long SCRAPER_TIMEOUT_MINUTES = 9;
  /**
   * Seen ids must outlive the fetch window by a wide margin now that dedup is
   * id-based and the scraper can page 100 matches back. These are ~40-char
   * strings, so 400 is a few KB per player.
   */
  private static final int MAX_SEEN_PER_PLAYER = 400;
  /** Every Nth cycle sweeps the full window for out-of-order backfill. */
  private static final int DEEP_SWEEP_EVERY = 8;
  /**
   * On the one-time switch to id-based dedup, matches older than this are
   * marked seen without being announced - the id set suddenly reaches back
   * further than the old watermark did, and nobody wants a week of necro-posts.
   */
  private static final long ABSORB_MAX_AGE_HOURS = 48;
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
    /**
     * One-time migration off the old timestamp watermark. The watermark had
     * orphaned matches that the site backfilled underneath it; the first
     * id-based cycle folds every one of them in silently rather than
     * necro-posting days of history.
     */
    boolean absorbed;
    final LinkedHashSet<String> seenMatchUids = new LinkedHashSet<>();
    Integer lastRsTotal;
    int cyclesSinceDeep;

    // ── live session ──
    boolean sessionOpen;
    /** When the most recent new match was picked up (epoch ms). */
    long sessionLastMatchMs;
    /** Message being edited in place for this session, if already posted. */
    String sessionMessageId;
    /** Announced matches this session, oldest-first, for the living embed. */
    final List<JsonObject> sessionMatches = new ArrayList<>();
  }

  /** uid -> tracking state (persisted). */
  private static final Map<String, PlayerState> players = new HashMap<>();
  /** uid -> the pending scheduled run, so re-adds don't double-schedule. */
  private static final Map<String, ScheduledFuture<?>> nextRuns = new HashMap<>();
  /** uid -> epoch ms its pending run is due, so nudges never push a run later. */
  private static final Map<String, Long> nextRunDueMs = new HashMap<>();

  private RivalsMatchTracker() {}

  /** Called once on bot startup. */
  public static synchronized void start(final JDA jdaInstance) {
    jda = jdaInstance;
    loadState();
    final List<RivalsRoster.Entry> roster = RivalsRoster.all();
    logger.info("Rivals tracker starting - {} player(s), idle {}-{}min / session ~{}min, channel {}",
        roster.size(), MIN_DELAY_MINUTES, MAX_DELAY_MINUTES, SESSION_POLL_MINUTES,
        RivalsConfig.getChannelId());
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
        final Optional<JsonObject> result = runScraper(uid, update, null, false, 20);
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

  /**
   * Duo suggestions for the {@code /rivalstrack add} autocomplete, pooled across
   * every tracked player and ranked by how often the group has queued with them.
   * Served from persisted state (autocomplete has a 3s budget - no scraping).
   */
  public static synchronized List<RivalsDuo> duoSuggestions() {
    final Map<String, RivalsDuo> pooled = new HashMap<>();
    for (final var e : duosByPlayer.entrySet()) {
      for (final RivalsDuo d : e.getValue()) {
        pooled.merge(d.uid(), d, RivalsDuo::merge);
      }
    }
    final Set<String> tracked = new java.util.HashSet<>();
    RivalsRoster.all().forEach(r -> tracked.add(r.uid));
    final List<RivalsDuo> out = new ArrayList<>();
    pooled.values().stream()
        .filter(d -> !tracked.contains(d.uid()))
        .sorted((a, b) -> Integer.compare(b.matches(), a.matches()))
        .forEach(out::add);
    return out;
  }

  /** A recurring teammate, pooled across the roster. */
  public record RivalsDuo(String uid, String name, int matches, int wins) {
    RivalsDuo merge(final RivalsDuo other) {
      return new RivalsDuo(uid,
          name != null && !name.isBlank() ? name : other.name,
          matches + other.matches, wins + other.wins);
    }

    /** Win rate as a whole percent, or -1 when there are no games. */
    public int winRate() {
      return matches > 0 ? Math.round(100f * wins / matches) : -1;
    }
  }

  /** uid -> that player's teammate list from its last scrape (persisted). */
  private static final Map<String, List<RivalsDuo>> duosByPlayer = new HashMap<>();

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
    st.absorbed = true;
    trimSeen(st);
    updateLastRs(st, newestFirst);
    saveState();
    scheduleNext(uid, ThreadLocalRandom.current()
        .nextLong(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES + 1));
  }

  /**
   * Spreads a nominal delay over a range derived from the number itself, so the
   * poll pattern never looks mechanical to the site: 60 lands somewhere around
   * 40-80, 15 around 7-25. Applied to every cadence rather than a fixed jitter,
   * so short and long waits both scale sensibly.
   *
   * <p>Package-private for tests. Always returns at least 1.
   */
  static long jitter(final long base) {
    if (base <= 1) {
      return Math.max(1, base);
    }
    final long low = Math.max(1, Math.round(base * JITTER_LOW));
    final long high = Math.max(low + 1, Math.round(base * JITTER_HIGH));
    return ThreadLocalRandom.current().nextLong(low, high + 1);
  }

  private static synchronized void scheduleNext(final String uid, final long delayMinutes) {
    final ScheduledFuture<?> existing = nextRuns.get(uid);
    if (existing != null) {
      existing.cancel(false);
    }
    nextRuns.put(uid,
        SCHED.schedule(() -> runPlayer(uid), delayMinutes, TimeUnit.MINUTES));
    nextRunDueMs.put(uid, System.currentTimeMillis() + delayMinutes * 60_000L);
    logger.info("Rivals tracker: next check for {} in {}min", uid, delayMinutes);
  }

  /**
   * Pulls a player's next check earlier, never later. Used when a squadmate's
   * cycle found new matches - this group queues together, so one live session
   * almost always means everyone is playing.
   */
  private static synchronized void nudgeSooner(final String uid, final long delayMinutes) {
    final Long due = nextRunDueMs.get(uid);
    final long wanted = System.currentTimeMillis() + delayMinutes * 60_000L;
    if (due != null && due <= wanted) {
      return;    }
    scheduleNext(uid, delayMinutes);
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
        nextRunDueMs.remove(uid);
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
      final long delay = MIN_GAP_MINUTES + jitter(MIN_GAP_MINUTES);
      logger.info("Rivals tracker: spacing - deferring {} for {}min", uid, delay);
      scheduleNext(uid, delay);
      return;
    }

    boolean ok = false;
    boolean session = false;
    try {
      ok = cycle(uid, entry.get());
      synchronized (RivalsMatchTracker.class) {
        final PlayerState st = players.get(uid);
        session = st != null && st.sessionOpen;
      }
    } catch (final RuntimeException e) {
      logger.error("Rivals tracker: cycle failed for {}", uid, e);
    } finally {
      lastCycleEndMs = System.currentTimeMillis();
      final long delay;
      if (!ok) {
        delay = jitter(RETRY_MINUTES);
      } else if (session) {
        delay = jitter(SESSION_POLL_MINUTES);
      } else {
        delay = ThreadLocalRandom.current().nextLong(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES + 1);
      }
      scheduleNext(uid, delay);
    }
  }

  private static boolean cycle(final String uid, final RivalsRoster.Entry entry) {
    final PlayerState st;
    synchronized (RivalsMatchTracker.class) {
      st = players.computeIfAbsent(uid, k -> new PlayerState());
    }

    // Periodic deep sweep catches matches the site inserted BELOW the newest
    // ones after we had already paged past that point.
    final boolean deep = st.cyclesSinceDeep >= DEEP_SWEEP_EVERY;
    final Optional<JsonObject> result = runScraper(uid, true, st.seenMatchUids, deep, null);
    if (result.isEmpty()) {
      logger.warn("Rivals tracker: scraper returned nothing for {} - retrying soon", uid);
      return false;
    }
    st.cyclesSinceDeep = deep ? 0 : st.cyclesSinceDeep + 1;

    final JsonObject json = result.get();
    final String update = optString(json, "update");
    final JsonArray matches = json.has("matches") ? json.getAsJsonArray("matches")
        : new JsonArray();
    logger.info("Rivals tracker: {} scraped - update={}, {} match(es), {} unseen, "
        + "{} page(s), stopped_on={}{}",
        uid, update, matches.size(), optInt(json, "unseen_count", 0),
        optInt(json, "pages_fetched", 0), optString(json, "stopped_on"),
        deep ? " (deep sweep)" : "");

    rememberDuos(uid, json);
    if (json.has("odds") && json.get("odds").isJsonObject()) {
      cacheOdds(uid, json.getAsJsonObject("odds"));
    }

    final String display = entry.name != null && !entry.name.isBlank()
        ? entry.name : optString(json, "name");

    // One-time migration off the timestamp watermark. The old watermark orphaned
    // whatever the site backfilled underneath it, so the first id-based cycle
    // sees days of history at once. Anything genuinely old is folded in silently
    // rather than necro-posting it; the last couple of days still get announced,
    // so a session that finished just before the switch isn't lost.
    if (!st.absorbed) {
      final long cutoff = Instant.now().getEpochSecond() - ABSORB_MAX_AGE_HOURS * 3600L;
      int folded = 0;
      for (final JsonElement el : matches) {
        final JsonObject m = el.getAsJsonObject();
        final String matchUid = optString(m, "match_uid");
        if (!matchUid.isEmpty() && optLong(m, "timestamp", 0) < cutoff
            && st.seenMatchUids.add(matchUid)) {
          folded++;
        }
      }
      st.absorbed = true;
      trimSeen(st);
      saveState();
      logger.info("Rivals tracker: absorbed {} match(es) older than {}h for {} "
          + "(one-time switch to id-based dedup)", folded, ABSORB_MAX_AGE_HOURS, uid);
      // deliberately falls through - anything newer is announced as normal
    }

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

    if (fresh.isEmpty()) {
      if (st.sessionOpen && System.currentTimeMillis() - st.sessionLastMatchMs
          >= SESSION_IDLE_CLOSE_MINUTES * 60_000L) {
        closeSession(uid, display, st);
      } else if (st.sessionOpen) {
        logger.info("Rivals tracker: no new matches for {} - session still open", uid);
      } else {
        logger.info("Rivals tracker: no new matches for {}", uid);
      }
      st.baselined = true;
      saveState();
      return true;
    }

    final boolean kickoff = !st.baselined;
    if (!st.sessionOpen) {
      st.sessionOpen = true;
      st.sessionMatches.clear();
      st.sessionMessageId = null;
    }
    st.sessionMatches.addAll(fresh);
    st.sessionLastMatchMs = System.currentTimeMillis();

    if (!renderSession(uid, display, st, kickoff, false)) {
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
    logger.info("Rivals tracker: announced {} new match(es) for {} ({} this session, {})",
        fresh.size(), uid, st.sessionMatches.size(), kickoff ? "kickoff" : "session");

    if (!kickoff) {
      postScoreboards(uid, fresh);
    }

    // This crew queues together - if one of them is live, check the rest soon,
    // spaced out so the scraper never runs two profiles back-to-back.
    int slot = 1;
    for (final RivalsRoster.Entry other : RivalsRoster.all()) {
      if (!other.uid.equals(uid)) {
        nudgeSooner(other.uid, jitter(MIN_GAP_MINUTES * slot++));
      }
    }
    return true;
  }

  /** Caches the scraper's teammate list for the /rivalstrack add autocomplete. */
  private static void rememberDuos(final String uid, final JsonObject json) {
    if (!json.has("teammates") || !json.get("teammates").isJsonArray()) {
      return;
    }
    final List<RivalsDuo> duos = new ArrayList<>();
    for (final JsonElement el : json.getAsJsonArray("teammates")) {
      final JsonObject t = el.getAsJsonObject();
      final String duoUid = optString(t, "uid");
      if (!duoUid.isEmpty()) {
        duos.add(new RivalsDuo(duoUid, optString(t, "name"),
            optInt(t, "matches", 0), optInt(t, "wins", 0)));
      }
    }
    synchronized (RivalsMatchTracker.class) {
      duosByPlayer.put(uid, duos);
    }
  }

  // ── session rendering ───────────────────────────────────────────────────

  
  private static boolean renderSession(final String uid, final String display,
      final PlayerState st, final boolean kickoff, final boolean closing) {
    if (jda == null) {
      return false;
    }
    if (!RivalsConfig.isLivePosts()) {
      logger.info("Rivals tracker: live posts off - {} match(es) for {} recorded silently",
          st.sessionMatches.size(), uid);
      return true;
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

    final int n = st.sessionMatches.size();
    final String content = kickoff
        ? "🕷️ **MARVEL RIVALS** · now tracking **" + display + "** · recent matches"
        : closing
            ? "🕷️ **MARVEL RIVALS** · **" + display + "** · session over · "
                + n + " match" + (n == 1 ? "" : "es")
            : "🕷️ **MARVEL RIVALS** · **" + display + "** · playing now · "
                + n + " match" + (n == 1 ? "" : "es");
    final MessageEmbed embed = new EmbedBuilder()
        .setAuthor(display, "https://rivalsmeta.com/player/" + uid)
        .setDescription(buildProfileDescription(st.sessionMatches))
        .setColor(colorFor(st.sessionMatches))
        .setFooter("rivalsmeta tracker" + (closing ? "" : " · live"))
        .setTimestamp(Instant.now())
        .build();

    if (st.sessionMessageId == null) {
      channel.sendMessageEmbeds(embed).setContent(content).queue(
          msg -> {
            synchronized (RivalsMatchTracker.class) {
              st.sessionMessageId = msg.getId();
              saveState();
            }
          },
          err -> logger.warn("Rivals tracker: failed to post: {}", err.getMessage()));
      return true;
    }
    channel.editMessageEmbedsById(st.sessionMessageId, embed).setContent(content).queue(null,
        err -> {
          logger.warn("Rivals tracker: edit failed ({}), posting fresh", err.getMessage());
          synchronized (RivalsMatchTracker.class) {
            st.sessionMessageId = null;
          }
          channel.sendMessageEmbeds(embed).setContent(content).queue(
              msg -> {
                synchronized (RivalsMatchTracker.class) {
                  st.sessionMessageId = msg.getId();
                  saveState();
                }
              },
              e2 -> logger.warn("Rivals tracker: fallback post failed: {}", e2.getMessage()));
        });
    return true;
  }

  
  private static void postScoreboards(final String uid, final List<JsonObject> fresh) {
    if (!RivalsConfig.isLivePosts() || !RivalsConfig.isScoreboards() || jda == null) {
      return;
    }
    final String channelId = RivalsConfig.getChannelId();
    final TextChannel channel = channelId == null ? null : jda.getTextChannelById(channelId);
    if (channel == null) {
      return;
    }
    final Set<String> tracked = new java.util.HashSet<>();
    RivalsRoster.all().forEach(r -> tracked.add(r.uid));

    for (final JsonObject m : fresh) {
      final String matchUid = optString(m, "match_uid");
      if (matchUid.isEmpty() || !markScoreboardPosted(matchUid)) {
        continue;      }
      try {
        final Optional<JsonObject> detail =
            runScraper(uid, false, null, false, null, matchUid);
        if (detail.isEmpty()) {
          logger.warn("Rivals tracker: no scoreboard for {} - skipping", matchUid);
          continue;
        }
        final Map<String, String> odds =
            computeOdds(detail.get(), optString(m, "map_id"));
        channel.sendMessageEmbeds(RivalsScoreboard.build(detail.get(), tracked, odds))
            .queue(null, err ->
                logger.warn("Rivals tracker: scoreboard post failed: {}", err.getMessage()));
      } catch (final RuntimeException e) {
        logger.warn("Rivals tracker: scoreboard build failed for {}: {}",
            matchUid, e.getMessage());
      }
    }
  }

  
  private static Map<String, String> computeOdds(final JsonObject detail,
      final String mapId) {
    final Map<String, String> out = new HashMap<>();
    if (!detail.has("players") || !detail.get("players").isJsonArray()) {
      return out;
    }
    final JsonArray players = detail.getAsJsonArray("players");

    final Set<String> tracked = new java.util.HashSet<>();
    RivalsRoster.all().forEach(r -> tracked.add(r.uid));

    Integer ourCamp = null;
    for (final JsonElement el : players) {
      final JsonObject p = el.getAsJsonObject();
      if (tracked.contains(optString(p, "uid"))) {
        ourCamp = optInt(p, "camp", 0);
        break;
      }
    }
    if (ourCamp == null) {
      return out;
    }
    final int enemyCamp = ourCamp == 0 ? 1 : 0;
    final List<Integer> enemyHeroes = RivalsWinOdds.heroesOn(players, enemyCamp);
    final double ourRs = RivalsWinOdds.meanRs(players, ourCamp);
    final double theirRs = RivalsWinOdds.meanRs(players, enemyCamp);

    for (final JsonElement el : players) {
      final JsonObject p = el.getAsJsonObject();
      if (optInt(p, "camp", -1) != ourCamp) {
        continue;
      }
      final String uid = optString(p, "uid");
      if (uid.isEmpty()) {
        continue;
      }
      final JsonObject block = oddsBlockFor(uid, tracked.contains(uid));
      if (block == null) {
        continue;
      }
      final RivalsWinOdds.Odds o =
          RivalsWinOdds.estimate(block, enemyHeroes, mapId, ourRs, theirRs);
      if (o != null) {
        out.put(uid, o.render());
      }
    }
    return out;
  }

  /** How long a fetched odds block stays usable before we re-read the profile. */
  private static final long ODDS_CACHE_MINUTES = 180;

  private static final Map<String, JsonObject> oddsCache = new HashMap<>();
  private static final Map<String, Long> oddsCacheAt = new HashMap<>();

  /**
   * The {@code odds} block for a uid: from the live cache for tracked players
   * (populated every cycle), otherwise a cached read-only profile fetch.
   */
  private static JsonObject oddsBlockFor(final String uid, final boolean isTracked) {
    synchronized (RivalsMatchTracker.class) {
      final Long at = oddsCacheAt.get(uid);
      if (at != null && System.currentTimeMillis() - at < ODDS_CACHE_MINUTES * 60_000L) {
        return oddsCache.get(uid);
      }
    }
    if (isTracked) {
      return null;    }
    final Optional<JsonObject> profile = runScraper(uid, false, null, false, 1);
    final JsonObject block = profile.isPresent() && profile.get().has("odds")
        ? profile.get().getAsJsonObject("odds") : null;
    cacheOdds(uid, block);
    return block;
  }

  private static synchronized void cacheOdds(final String uid, final JsonObject block) {
    if (block != null) {
      oddsCache.put(uid, block);
    }
    oddsCacheAt.put(uid, System.currentTimeMillis());
  }

  /** match_uid -> already had its scoreboard posted (bounded, in-memory). */
  private static final LinkedHashSet<String> scoreboardsPosted = new LinkedHashSet<>();

  /**
   * True if this call claimed the match; false if a squadmate already posted it.
   * Package-private for tests.
   */
  static synchronized boolean markScoreboardPosted(final String matchUid) {
    if (!scoreboardsPosted.add(matchUid)) {
      return false;
    }
    while (scoreboardsPosted.size() > MAX_SEEN_PER_PLAYER) {
      final var it = scoreboardsPosted.iterator();
      it.next();
      it.remove();
    }
    return true;
  }

  
  private static void closeSession(final String uid, final String display,
      final PlayerState st) {
    logger.info("Rivals tracker: session closed for {} after {} match(es)",
        uid, st.sessionMatches.size());
    if (!st.sessionMatches.isEmpty()) {
      renderSession(uid, display, st, false, true);
    }
    st.sessionOpen = false;
    st.sessionMessageId = null;
    st.sessionMatches.clear();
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

  /**
   * Runs the scraper. When {@code seen} is non-null the ids are piped in on
   * stdin (NOT argv - the set runs to hundreds of ids and argv has a hard size
   * limit) and the scraper pages back until a whole page is already known.
   */
  private static Optional<JsonObject> runScraper(final String uid, final boolean update,
      final Set<String> seen, final boolean deep, final Integer limit) {
    return runScraper(uid, update, seen, deep, limit, null);
  }

  private static Optional<JsonObject> runScraper(final String uid, final boolean update,
      final Set<String> seen, final boolean deep, final Integer limit, final String matchUid) {
    try {
      final List<String> cmd = new ArrayList<>(
          List.of("node", SCRAPER.toString(), "--uid", uid));
      if (matchUid != null) {
        cmd.add("--match");
        cmd.add(matchUid);
      }
      if (!update) {
        cmd.add("--no-update");
      }
      if (seen != null) {
        cmd.add("--seen-stdin");
      }
      if (deep) {
        cmd.add("--deep");
      }
      if (limit != null) {
        cmd.add("--limit");
        cmd.add(Integer.toString(limit));
      }
      final ProcessBuilder pb = new ProcessBuilder(cmd);
      pb.directory(new File(AppPaths.PROJECT_DIR));
      final Process p = pb.start();

      // Feed the seen set in and close stdin so the scraper's reader completes.
      final List<String> snapshot = seen == null ? List.of() : List.copyOf(seen);
      Thread.startVirtualThread(() -> {
        try (OutputStream os = p.getOutputStream()) {
          for (final String id : snapshot) {
            os.write((id + "\n").getBytes(StandardCharsets.UTF_8));
          }
        } catch (final IOException e) {
          logger.warn("Rivals tracker: could not write seen ids: {}", e.getMessage());
        }
      });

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

  /**
   * One line per match: hero emoji, result, hero, KDA, mode, map, round score,
   * RS change and MVP/SVP. Matches must be ordered oldest-first.
   * Package-private for tests.
   */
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
      if (has(m, "score_self") && has(m, "score_enemy")) {
        sb.append(" · ").append(optInt(m, "score_self", 0))
            .append('-').append(optInt(m, "score_enemy", 0));
      }
      if (has(m, "rs_delta")) {
        final int delta = optInt(m, "rs_delta", 0);
        sb.append(" · **").append(delta >= 0 ? "+" : "").append(delta).append(" RS**");
        final String rank = optString(m, "rank");
        if (!rank.isEmpty()) {
          sb.append(" (").append(rank).append(')');
        }
      }
      if (bool(m, "escaped")) {
        sb.append(" · 🚪 left");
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

  /**
   * Summary line: W-L record, win rate, net/current RS, MVP/SVP counts and
   * total time played when the batch carries durations. Package-private for tests.
   */
  static String buildSummary(final List<JsonObject> newMatches) {
    int wins = 0;
    int losses = 0;
    int netRs = 0;
    int mvps = 0;
    int svps = 0;
    int seconds = 0;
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
      seconds += optInt(m, "duration_secs", 0);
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
    if (seconds > 0) {
      sb.append(" · ").append(formatDuration(seconds));
    }
    return sb.toString();
  }

  /** {@code 1h 24m} / {@code 47m}. Package-private for tests. */
  static String formatDuration(final int seconds) {
    final int mins = Math.round(seconds / 60f);
    return mins >= 60 ? (mins / 60) + "h " + (mins % 60) + "m" : mins + "m";
  }

  /**
   * Match lines + summary, capped to the embed limit. Oldest lines are dropped
   * first when a long session overflows, so the newest games always survive.
   * Package-private for tests.
   */
  static String buildProfileDescription(final List<JsonObject> matches) {
    List<JsonObject> shown = matches;
    String description = buildMatchLines(shown) + "\n\n" + buildSummary(matches);
    while (description.length() > MAX_DESCRIPTION && shown.size() > 1) {
      shown = shown.subList(1, shown.size());
      description = "_…" + (matches.size() - shown.size()) + " earlier_\n"
          + buildMatchLines(shown) + "\n\n" + buildSummary(matches);
    }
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
            st.absorbed = o.has("absorbed") && o.get("absorbed").getAsBoolean();
            if (o.has("seenMatchUids")) {
              o.getAsJsonArray("seenMatchUids").forEach(id ->
                  st.seenMatchUids.add(id.getAsString()));
            }
            if (has(o, "lastRsTotal")) {
              st.lastRsTotal = o.get("lastRsTotal").getAsInt();
            }
            if (has(o, "cyclesSinceDeep")) {
              st.cyclesSinceDeep = o.get("cyclesSinceDeep").getAsInt();
            }
            st.sessionOpen = o.has("sessionOpen") && o.get("sessionOpen").getAsBoolean();
            if (has(o, "sessionLastMatchMs")) {
              st.sessionLastMatchMs = o.get("sessionLastMatchMs").getAsLong();
            }
            if (has(o, "sessionMessageId")) {
              st.sessionMessageId = o.get("sessionMessageId").getAsString();
            }
            if (o.has("sessionMatches")) {
              o.getAsJsonArray("sessionMatches").forEach(m ->
                  st.sessionMatches.add(m.getAsJsonObject()));
            }
            players.put(e.getKey(), st);
          }
        }
        if (state.has("duos")) {
          for (final var e : state.getAsJsonObject("duos").entrySet()) {
            final List<RivalsDuo> list = new ArrayList<>();
            for (final JsonElement el : e.getValue().getAsJsonArray()) {
              final JsonObject d = el.getAsJsonObject();
              list.add(new RivalsDuo(optString(d, "uid"), optString(d, "name"),
                  optInt(d, "matches", 0), optInt(d, "wins", 0)));
            }
            duosByPlayer.put(e.getKey(), list);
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
        final PlayerState st = e.getValue();
        final JsonObject o = new JsonObject();
        o.addProperty("baselined", st.baselined);
        o.addProperty("absorbed", st.absorbed);
        final JsonArray ids = new JsonArray();
        st.seenMatchUids.forEach(ids::add);
        o.add("seenMatchUids", ids);
        if (st.lastRsTotal != null) {
          o.addProperty("lastRsTotal", st.lastRsTotal);
        }
        o.addProperty("cyclesSinceDeep", st.cyclesSinceDeep);
        o.addProperty("sessionOpen", st.sessionOpen);
        if (st.sessionLastMatchMs > 0) {
          o.addProperty("sessionLastMatchMs", st.sessionLastMatchMs);
        }
        if (st.sessionMessageId != null) {
          o.addProperty("sessionMessageId", st.sessionMessageId);
        }
        final JsonArray sess = new JsonArray();
        st.sessionMatches.forEach(sess::add);
        o.add("sessionMatches", sess);
        playersJson.add(e.getKey(), o);
      }
      state.add("players", playersJson);
      final JsonObject duosJson = new JsonObject();
      for (final var e : duosByPlayer.entrySet()) {
        final JsonArray arr = new JsonArray();
        for (final RivalsDuo d : e.getValue()) {
          final JsonObject o = new JsonObject();
          o.addProperty("uid", d.uid());
          o.addProperty("name", d.name());
          o.addProperty("matches", d.matches());
          o.addProperty("wins", d.wins());
          arr.add(o);
        }
        duosJson.add(e.getKey(), arr);
      }
      state.add("duos", duosJson);
      Files.writeString(STATE_FILE, GSON.toJson(state), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Rivals tracker: failed to save state", e);
    }
  }
}
