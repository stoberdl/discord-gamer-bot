package com.projects.rivals;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AiConfig;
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
import java.util.HashSet;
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
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tracks Marvel Rivals players on rivalsmeta.com: periodically runs the
 * Playwright scraper ({@code scripts/scrape-rivalsmeta-player.js}), which
 * clicks the site's Update button and pulls fresh match history, then posts a
 * programmatic match-history embed (no AI calls) for any unseen matches.
 *
 * <p><b>Dedup is by match id, never by timestamp.</b> rivalsmeta backfills
 * matches OUT OF ORDER - a game played at 19:36 can be inserted after one
 * played at 20:16 - so the old "everything newer than the high-water mark"
 * window permanently orphaned anything that landed underneath it. Instead the
 * seen-id set is handed to the scraper on stdin and it pages back until a whole
 * page is already known. Every Nth cycle does a {@code --deep} sweep of the
 * full 100-match window to catch late inserts that landed below the surface.
 *
 * <p><b>Presence-driven, nothing else.</b> The tracker has no standing poll: an
 * idle roster is never scraped. Discord presence is the ONLY thing that opens
 * and drives a session. {@link #onMemberRivalsStart} fires when a linked roster
 * member starts playing Marvel Rivals and puts the whole crew on the
 * ~{@link #SESSION_POLL_MINUTES}min live cadence, so a night's matches post as
 * they land rather than trickling out over the following days. Polling continues
 * through one closing refresh - {@link #PRESENCE_FINAL_REFRESH_MINUTES} after the
 * last player's presence drops (see {@link #isPresenceLive}) - which catches the
 * final games rivalsmeta ingests late; then the session embed is finalised and
 * all polling stops until presence fires again. The embed is posted when the
 * first match lands and then EDITED in place as more arrive, so the channel gets
 * one living scoreboard per night rather than a string of one-match posts. A
 * session also closes early after {@link #SESSION_IDLE_CLOSE_MINUTES} with
 * nothing new. Finding a match for one player nudges the rest of the roster to
 * check in soon (spaced apart), since this group plays as a squad.
 *
 * <p>Non-per-player upkeep still runs on its own clock: the global hero table
 * ({@link RivalsGlobalStats}) refreshes on a fixed schedule whether or not
 * anyone is playing.
 *
 * <p>Within a live session different players' cycles are kept a few random
 * minutes apart (colliding timers get deferred, not run back-to-back). Next-run
 * times are NOT persisted - a restart just drops back to idle until presence
 * fires again; the per-player seen set is what prevents old matches from being
 * (re-)announced. The single-threaded executor doubles as the "one chromium at a
 * time" guard for the 1GB host.
 */
public final class RivalsMatchTracker {
  private static final Logger logger = LoggerFactory.getLogger(RivalsMatchTracker.class);

  /**
   * How often the standalone background job checks whether the global hero table
   * is due a refresh. It is only a clock comparison until the ~weekly window is
   * up (see {@link RivalsGlobalStats#refreshIfStale}), so this can be coarse -
   * it runs whether or not anyone is playing, decoupled from player polling.
   */
  private static final long GLOBAL_STATS_CHECK_MINUTES = 360;
  /**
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
  /**
   * Grace after the last linked player's Discord presence drops before the closing refresh runs.
   *
   * <p>Sized off the SITE's cooldown, not off impatience. rivalsmeta only accepts an Update request
   * every 30 minutes ({@code UPDATE_COOLDOWN_SECS} in the scraper), and the live cadence will have
   * clicked it at some point during the session - possibly seconds before the last game ended. A
   * closing refresh inside that window can only re-READ the same stale page; it cannot ask the site
   * to ingest anything. 32 minutes is past the cooldown from the latest possible click, so the
   * closing pass is guaranteed to be a real refresh rather than a wasted page load.
   *
   * <p>The tracker stays on the live ~12min cadence for this whole window (see
   * {@link #isPresenceLive}), so a game the site ingests early is still picked up early - this
   * delay is the deadline, not the only chance.
   */
  static final long PRESENCE_FINAL_REFRESH_MINUTES = 32;
  /**
   * Slack on top of the sweep's own spacing before the session embed is
   * finalised, so every player's closing cycle has landed first.
   */
  private static final long PRESENCE_CLOSE_SLACK_MINUTES = 6;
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
  /**
   * A match older than this is NEVER announced, whatever path found it - it is
   * folded into the seen set silently instead.
   *
   */
  private static final long ANNOUNCE_MAX_AGE_HOURS = 48;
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
    RivalsSessionPager.load();
    RivalsGlobalStats.init();
    // Presence-only: no player is scraped on a standing schedule. The tracker
    // stays dark until onMemberRivalsStart puts the crew on the live cadence.
    // Only the global hero table refreshes on its own clock, independent of play.
    SCHED.scheduleAtFixedRate(RivalsGlobalStats::refreshIfStale,
        1, GLOBAL_STATS_CHECK_MINUTES, TimeUnit.MINUTES);
    logger.info("Rivals tracker starting - {} player(s), presence-driven "
        + "(session ~{}min), channel {}",
        RivalsRoster.all().size(), SESSION_POLL_MINUTES, RivalsConfig.getChannelId());
  }

  /**
   * Kicks off a one-time baseline cycle for a newly added player so its seen set
   * is established before any presence-driven session. This does NOT start a
   * standing poll: once the single cycle runs the player stays idle until Discord
   * presence fires (see {@link #runPlayer}).
   */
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
          lastCycleEndMs = System.currentTimeMillis(); // counts as a site touch
        }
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
      case "stale" -> "rivalsmeta refresh not landing - showing latest";
      case "tracker" -> "matches via tracker.gg";
      default -> "no refresh requested";
    };
  }

  /**
   * After a manual refresh of a tracked player, marks all returned matches as
   * seen so a later presence-driven session won't re-announce them.
   */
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
    return between(Math.round(base * JITTER_LOW), Math.round(base * JITTER_HIGH));
  }

  /**
   * Uniform random value in {@code [low, high]}, inclusive - the one place any
   * ranged RNG in the tracker goes through, so "somewhere between X and Y" always
   * means the same thing. Tolerates a reversed or degenerate range.
   *
   * <p>Package-private for tests.
   */
  static long between(final long low, final long high) {
    final long lo = Math.max(1, Math.min(low, high));
    final long hi = Math.max(lo + 1, Math.max(low, high));
    return ThreadLocalRandom.current().nextLong(lo, hi + 1);
  }

  /**
   * Set by tests. Timers still book their due time (so scheduling logic stays
   * assertable) but nothing is handed to the executor - a unit test must never
   * be able to launch chromium against the live site or touch live state, and
   * these delays are minutes, well inside a build's lifetime.
   */
  static volatile boolean testMode;

  private static synchronized void scheduleNext(final String uid, final long delayMinutes) {
    final ScheduledFuture<?> existing = nextRuns.get(uid);
    if (existing != null) {
      existing.cancel(false);
    }
    nextRunDueMs.put(uid, System.currentTimeMillis() + delayMinutes * 60_000L);
    if (testMode) {
      return;
    }
    nextRuns.put(uid,
        SCHED.schedule(() -> runPlayer(uid), delayMinutes, TimeUnit.MINUTES));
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
      return; // already scheduled at least that soon
    }
    scheduleNext(uid, delayMinutes);
  }

  /**
   * How many players currently have a cycle booked. In the presence-only model
   * this is 0 whenever the crew is idle. Package-private for tests.
   */
  static synchronized int scheduledPlayerCount() {
    return nextRunDueMs.size();
  }

  /**
   * Drops every pending schedule booking. Package-private for tests only, so a
   * presence test starts from a known-idle state.
   */
  static synchronized void clearScheduleForTest() {
    nextRuns.values().forEach(f -> f.cancel(false));
    nextRuns.clear();
    nextRunDueMs.clear();
  }

  // ── Discord presence ────────────────────────────────────────────────────

  /**
   * Discord ids of linked roster members currently shown as playing Marvel
   * Rivals. Deliberately NOT persisted: presence is re-delivered by the gateway
   * on connect, and a stale "in game" across a restart would poll all night.
   */
  private static final Set<String> playersInGame = new HashSet<>();
  /** Pending post-session refresh, cancelled if anyone starts playing again. */
  private static ScheduledFuture<?> finalSweep;
  /** Mirrors {@link #finalSweep}, so the booking is observable under testMode. */
  private static boolean finalSweepPending;

  /**
   * True while the crew should be treated as playing. That includes the window between the last
   * player's presence dropping and the closing refresh actually running: Discord drops a game
   * status for a minute or two when you alt-tab, and falling back to the 60-270min idle cadence on
   * that would undo the whole point.
   */
  static synchronized boolean isPresenceLive() {
    return !playersInGame.isEmpty() || finalSweepPending;
  }

  /**
   * A linked roster member started playing - the ONLY thing that opens a session.
   * Nothing scrapes until this fires, so a night starts the moment someone boots
   * the game rather than after a finished match has already surfaced on
   * rivalsmeta and been caught by a poll.
   *
   * <p>The crew is the {@code AI_TOOLS_FULL} user list - the same group every
   * other tracker watches, so no tracker keeps its own idea of who counts. A
   * roster entry's optional {@code discordUserId} is display only and is
   * deliberately NOT consulted here.
   *
   * <p>The whole roster is pulled in, not just this player: this group queues
   * together, so one of them starting means everyone's matches are coming.
   */
  public static void onMemberRivalsStart(final Member member) {
    if (member == null || !AiConfig.isFullToolsUser(member.getId())) {
      return;
    }
    presenceStart(member.getId(), member.getEffectiveName());
  }

  /** The state machine behind {@link #onMemberRivalsStart}. Package-private for tests. */
  static synchronized void presenceStart(final String discordId, final String display) {
    if (!playersInGame.add(discordId)) {
      return; // already counted - Discord re-delivers presence on reconnect
    }
    cancelFinalSweep();
    logger.info("Rivals presence: {} started Marvel Rivals - live cadence (~{}min)",
        display, SESSION_POLL_MINUTES);
    final List<RivalsRoster.Entry> roster = RivalsRoster.all();
    for (int i = 0; i < roster.size(); i++) {
      nudgeSooner(roster.get(i).uid, 1 + i * MIN_GAP_MINUTES);
    }
  }

  /**
   * A linked roster member stopped playing. When the last one drops, one final
   * refresh runs after {@link #PRESENCE_FINAL_REFRESH_MINUTES} so the night's
   * last match still lands in the session embed, and the embed is finalised
   * after that rather than waiting out {@link #SESSION_IDLE_CLOSE_MINUTES}.
   */
  public static void onMemberRivalsStop(final Member member) {
    if (member == null || !AiConfig.isFullToolsUser(member.getId())) {
      return;
    }
    presenceStop(member.getId(), member.getEffectiveName());
  }

  /** The state machine behind {@link #onMemberRivalsStop}. Package-private for tests. */
  static synchronized void presenceStop(final String discordId, final String display) {
    if (!playersInGame.remove(discordId)) {
      return; // never counted as in-game (unlinked, or a stop without a start)
    }
    logger.info("Rivals presence: {} stopped Marvel Rivals ({} still in game)",
        display, playersInGame.size());
    if (playersInGame.isEmpty()) {
      scheduleFinalSweep();
    }
  }

  /** How many linked members are in-game right now. Package-private for tests. */
  static synchronized int inGameCount() {
    return playersInGame.size();
  }

  /** True while a post-session closing refresh is booked. Package-private for tests. */
  static synchronized boolean isFinalSweepPending() {
    return finalSweepPending;
  }

  /**
   * Drops all presence state. Package-private for tests only - presence is
   * event-driven in production and nothing there needs to force it back to idle.
   */
  static synchronized void resetPresenceForTest() {
    playersInGame.clear();
    cancelFinalSweep();
  }

  private static synchronized void scheduleFinalSweep() {
    cancelFinalSweep();
    finalSweepPending = true;
    logger.info("Rivals presence: everyone off - closing refresh in {}min",
        PRESENCE_FINAL_REFRESH_MINUTES);
    if (testMode) {
      return;
    }
    finalSweep = SCHED.schedule(RivalsMatchTracker::runFinalSweep,
        PRESENCE_FINAL_REFRESH_MINUTES, TimeUnit.MINUTES);
  }

  private static synchronized void cancelFinalSweep() {
    if (finalSweep != null) {
      finalSweep.cancel(false);
      finalSweep = null;
    }
    finalSweepPending = false;
  }

  /** The post-session refresh: one more pass over the roster, then finalise. */
  private static synchronized void runFinalSweep() {
    finalSweep = null;
    finalSweepPending = false;
    if (isPresenceLive()) {
      return; // someone came back before the grace ran out
    }
    final List<RivalsRoster.Entry> roster = RivalsRoster.all();
    for (int i = 0; i < roster.size(); i++) {
      nudgeSooner(roster.get(i).uid, 1 + i * MIN_GAP_MINUTES);
    }
    SCHED.schedule(RivalsMatchTracker::closeAfterSweep,
        1 + roster.size() * MIN_GAP_MINUTES + PRESENCE_CLOSE_SLACK_MINUTES,
        TimeUnit.MINUTES);
  }

  /** Finalises the session embed once the closing sweep has landed. */
  private static synchronized void closeAfterSweep() {
    if (isPresenceLive() || !RivalsSessionPager.isOpen()) {
      return;
    }
    logger.info("Rivals presence: finalising session after closing refresh");
    for (final Map.Entry<String, PlayerState> e : players.entrySet()) {
      if (e.getValue().sessionOpen) {
        closeSession(e.getKey(), e.getKey(), e.getValue());
      }
    }
    if (RivalsSessionPager.isOpen()) {
      RivalsSessionPager.closeSession();
      publishSession();
      RivalsSessionPager.pruneCache();
    }
    saveState();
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

    // Global hero table ages out every 5-7 days; this is a clock comparison
    // until then, and the pull itself is two HTTPS calls on a virtual thread.
    RivalsGlobalStats.refreshIfStale();

    // Quiet window: nothing runs midnight-8am ET; defer to after 8am with jitter.
    final ZonedDateTime now = ZonedDateTime.now(EASTERN);
    if (now.getHour() < QUIET_END_HOUR && !isPresenceLive()) {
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
      // Presence-only: keep cycling ONLY while this crew is playing, or while a
      // session is still open (so the last games and the closing refresh land).
      // Once nobody is in game and the session has closed there is nothing left
      // to catch, so this player's loop stops entirely - an idle roster is never
      // polled again until presence fires.
      if (session || isPresenceLive()) {
        // Failures (scraper crash, rivalsmeta 5xx) retry soon; otherwise the
        // scraper's own 30-min UPDATE_COOLDOWN_SECS decides when a poll also
        // clicks Update, so ~12min means a refresh click roughly every third
        // cycle and a free read of anything a squadmate backfilled in between.
        scheduleNext(uid, ok ? jitter(SESSION_POLL_MINUTES) : jitter(RETRY_MINUTES));
      } else {
        synchronized (RivalsMatchTracker.class) {
          nextRuns.remove(uid);
          nextRunDueMs.remove(uid);
        }
        logger.info("Rivals tracker: {} idle and nobody in game - stopping poll "
            + "until presence resumes", uid);
      }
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
    final String source = optString(json, "match_source");
    logger.info("Rivals tracker: {} scraped - source={}, update={}, {} match(es), {} unseen, "
        + "{} page(s), stopped_on={}{}",
        uid, source.isEmpty() ? "rivalsmeta" : source, update, matches.size(),
        optInt(json, "unseen_count", 0), optInt(json, "pages_fetched", 0),
        optString(json, "stopped_on"), deep ? " (deep sweep)" : "");
    // A fallback means tracker.gg did not answer - worth a WARN, because a run
    // of these is the signal that the source needs looking at again.
    final String sourceError = optString(json, "source_error");
    if (!sourceError.isEmpty()) {
      logger.warn("Rivals tracker: {} fell back to rivalsmeta - {}", uid, sourceError);
    }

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
    final long announceCutoff =
        Instant.now().getEpochSecond() - ANNOUNCE_MAX_AGE_HOURS * 3600L;
    final List<JsonObject> fresh = new ArrayList<>();
    int stale = 0;
    for (int i = matches.size() - 1; i >= 0; i--) {
      final JsonObject m = matches.get(i).getAsJsonObject();
      final String matchUid = optString(m, "match_uid");
      if (matchUid.isEmpty() || st.seenMatchUids.contains(matchUid)) {
        continue;
      }
      if (IGNORED_MODES.contains(optInt(m, "game_mode_id", 0))) {
        st.seenMatchUids.add(matchUid); // never announced, don't re-consider
        continue;
      }
      final long played = optLong(m, "timestamp", 0);
      if (played > 0 && played < announceCutoff) {
        // Unseen but ancient - a deep sweep reaching past the old window, not a
        // new game. Fold it in quietly rather than necro-posting it.
        st.seenMatchUids.add(matchUid);
        stale++;
        continue;
      }
      fresh.add(m);
    }
    if (stale > 0) {
      logger.info("Rivals tracker: folded {} match(es) older than {}h for {} without "
          + "announcing (deep sweep reached past the old window)",
          stale, ANNOUNCE_MAX_AGE_HOURS, uid);
      saveState();
    }

    if (fresh.isEmpty()) {
      if (RivalsSessionPager.isOpen()
          && System.currentTimeMillis() - RivalsSessionPager.lastMatchMs()
             >= SESSION_IDLE_CLOSE_MINUTES * 60_000L) {
        closeSession(uid, display, st);
      } else if (RivalsSessionPager.isOpen()) {
        logger.info("Rivals tracker: no new matches for {} - session still open", uid);
      } else {
        logger.info("Rivals tracker: no new matches for {}", uid);
      }
      st.baselined = true;
      saveState();
      return true;
    }

    final boolean kickoff = !st.baselined;
    // Crew-wide session: one message for the whole roster, not one per player.
    if (!RivalsSessionPager.isOpen()) {
      RivalsSessionPager.openSession(RivalsConfig.getChannelId());
    }
    for (final JsonObject m : fresh) {
      // Label the row with who played it - the list page mixes all players.
      m.addProperty("_player", display);
      final JsonObject board = kickoff ? null : fetchBoard(uid, m);
      if (board != null && board.has("_odds")
          && board.getAsJsonObject("_odds").has(uid)) {
        // the list page shows each player's own number next to their hero
        m.addProperty("_odds", board.getAsJsonObject("_odds").get(uid).getAsString());
      }
      RivalsSessionPager.addMatch(m, board);
    }
    st.sessionOpen = true;
    st.sessionLastMatchMs = System.currentTimeMillis();

    if (!publishSession()) {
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
        fresh.size(), uid, RivalsSessionPager.size(), kickoff ? "kickoff" : "session");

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

  /**
   * Publishes the crew-wide session message: ONE message holding the paged
   * embed and its buttons, posted once and EDITED from then on. Editing never
   * re-notifies, so a whole night costs a single ping.
   */
  private static boolean publishSession() {
    if (jda == null) {
      return false;
    }
    if (!RivalsConfig.isLivePosts()) {
      logger.info("Rivals tracker: live posts off - {} match(es) recorded silently",
          RivalsSessionPager.size());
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
    final Set<String> tracked = new java.util.HashSet<>();
    RivalsRoster.all().forEach(r -> tracked.add(r.uid));
    final var data = RivalsSessionPager.render(tracked);
    final String existing = RivalsSessionPager.messageId();

    if (existing == null) {
      channel.sendMessage(net.dv8tion.jda.api.utils.messages.MessageCreateData
              .fromEditData(data))
          .queue(msg -> RivalsSessionPager.setMessageId(msg.getId()),
              err -> logger.warn("Rivals tracker: failed to post session: {}",
                  err.getMessage()));
      return true;
    }
    channel.editMessageById(existing, data).queue(null, err -> {
      logger.warn("Rivals tracker: session edit failed ({}), reposting", err.getMessage());
      RivalsSessionPager.setMessageId(null);
      channel.sendMessage(net.dv8tion.jda.api.utils.messages.MessageCreateData
              .fromEditData(data))
          .queue(msg -> RivalsSessionPager.setMessageId(msg.getId()),
              e2 -> logger.warn("Rivals tracker: repost failed: {}", e2.getMessage()));
    });
    return true;
  }

  /**
   * Full scoreboard for one match, cached on disk by the pager so button clicks
   * never re-scrape. Null on failure - a missing board falls back to the list
   * page and never blocks the match itself.
   */
  private static JsonObject fetchBoard(final String uid, final JsonObject match) {
    final String matchUid = optString(match, "match_uid");
    if (matchUid.isEmpty() || !RivalsConfig.isScoreboards()) {
      return null;
    }
    final JsonObject cached = RivalsSessionPager.loadBoard(matchUid);
    if (cached != null) {
      backfillRosterUids(cached); // boards cached before the fix have null uids
      return cached;
    }
    try {
      final JsonObject board = runScraper(uid, false, null, false, null, matchUid).orElse(null);
      if (board == null) {
        return null;
      }
      backfillRosterUids(board);
      // Priced ONCE, here, and baked into the payload before it is cached. A
      // button click has 3s to render and an untracked teammate's profile read
      // takes ~20, so this can never be deferred to click time.
      final JsonObject odds = new JsonObject();
      computeOdds(board, optString(match, "map_id")).forEach(odds::addProperty);
      board.add("_odds", odds);
      // The map lives on the history row, not on the match detail (neither
      // source puts a resolved map NAME on the scoreboard payload). Carry it
      // across here so the board can show where the game was played.
      if (has(match, "map")) {
        board.addProperty("_map", optString(match, "map"));
      }
      if (has(match, "mode_name")) {
        board.addProperty("_mode_name", optString(match, "mode_name"));
      }
      return board;
    } catch (final RuntimeException e) {
      logger.warn("Rivals tracker: board fetch failed for {}: {}", matchUid, e.getMessage());
      return null;
    }
  }

  /**
   * Hero-pick odds for ALL TWELVE players, plus the team expected win rate.
   *
   * <p>Every player is priced off the global hero table only - their hero
   * against the opposing six. That is what makes twelve numbers affordable: the
   * table is already in memory, so this costs zero requests and is never blank.
   *
   *
   * <p>Keyed by uid, with {@code _team} holding the team estimate. Rows whose
   * uid we could not resolve are keyed by {@code name:<lowercased name>} instead,
   * because tracker.gg identifies strangers only by handle.
   */
  private static Map<String, String> computeOdds(final JsonObject detail,
      final String mapId) {
    final Map<String, String> out = new HashMap<>();
    if (!detail.has("players") || !detail.get("players").isJsonArray()) {
      return out;
    }
    final JsonArray players = detail.getAsJsonArray("players");

    final Set<String> tracked = new java.util.HashSet<>();
    RivalsRoster.all().forEach(r -> tracked.add(r.uid));

    // Our camp is whichever side the tracked crew is on; with nobody tracked in
    // the lobby the winning camp leads, matching RivalsScoreboard.splitTeams.
    Integer ourCamp = null;
    for (final JsonElement el : players) {
      final JsonObject p = el.getAsJsonObject();
      if (tracked.contains(optString(p, "uid"))) {
        ourCamp = optInt(p, "camp", 0);
        break;
      }
    }
    if (ourCamp == null) {
      for (final JsonElement el : players) {
        final JsonObject p = el.getAsJsonObject();
        if (has(p, "is_win") && p.get("is_win").getAsBoolean()) {
          ourCamp = optInt(p, "camp", 0);
          break;
        }
      }
    }
    if (ourCamp == null) {
      return out;
    }
    final int enemyCamp = ourCamp == 0 ? 1 : 0;
    final List<Integer> ourHeroes = RivalsWinOdds.heroesOn(players, ourCamp);
    final List<Integer> enemyHeroes = RivalsWinOdds.heroesOn(players, enemyCamp);
    final double ourRs = RivalsWinOdds.meanRs(players, ourCamp);
    final double theirRs = RivalsWinOdds.meanRs(players, enemyCamp);

    int priced = 0;
    for (final JsonElement el : players) {
      final JsonObject p = el.getAsJsonObject();
      // Each player is measured against whoever is on the OTHER side of them.
      final List<Integer> facing =
          optInt(p, "camp", -1) == ourCamp ? enemyHeroes : ourHeroes;
      final RivalsWinOdds.Odds o =
          RivalsWinOdds.heroPick(optInt(p, "hero_id", 0), facing);
      if (o == null) {
        continue;
      }
      final String key = oddsKey(p);
      if (key != null) {
        out.put(key, o.render());
        priced++;
      }
    }

    final RivalsWinOdds.Odds team =
        RivalsWinOdds.teamEstimate(ourHeroes, enemyHeroes, ourRs, theirRs);
    out.put("_team", team.render());
    logger.debug("Rivals odds: priced {}/{} players from the global table; team {} "
        + "(draft {}, rank {})", priced, players.size(), team.render(),
        String.format("%+.4f", team.draftDelta()), String.format("%+.4f", team.rankDelta()));
    return out;
  }

  /**
   * Stamps roster uids onto board rows that only carry a handle.
   *
   *
   * <p>The roster already holds name-&gt;uid for exactly the players who need
   * identifying, so this needs no network and cannot fail. Package-private for
   * tests.
   */
  static void backfillRosterUids(final JsonObject board) {
    if (board == null || !board.has("players") || !board.get("players").isJsonArray()) {
      return;
    }
    final Map<String, String> byName = new HashMap<>();
    for (final RivalsRoster.Entry r : RivalsRoster.all()) {
      if (r.name != null && !r.name.isBlank() && r.uid != null) {
        byName.put(r.name.toLowerCase(java.util.Locale.ROOT), r.uid);
      }
    }
    if (byName.isEmpty()) {
      return;
    }
    for (final JsonElement el : board.getAsJsonArray("players")) {
      final JsonObject p = el.getAsJsonObject();
      if (!optString(p, "uid").isEmpty()) {
        continue;
      }
      final String name = optString(p, "name");
      final String uid = name.isEmpty()
          ? null : byName.get(name.toLowerCase(java.util.Locale.ROOT));
      if (uid != null) {
        p.addProperty("uid", uid);
      }
    }
  }

  /**
   * Scoreboard odds key for a player row: uid when we have one, else
   * {@code name:<lowercased handle>}. tracker.gg gives strangers no rivalsmeta
   * uid, and those are precisely the rows that most needed a number.
   */
  static String oddsKey(final JsonObject p) {
    final String uid = optString(p, "uid");
    if (!uid.isEmpty()) {
      return uid;
    }
    final String name = optString(p, "name");
    return name.isEmpty() ? null : "name:" + name.toLowerCase(java.util.Locale.ROOT);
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
      return null; // cycle populates it; nothing cached yet means skip this once
    }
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
    saveState(); // persisted: a restart must not repost boards already sent
    return true;
  }

  /** Finalises the crew session message and drops back to the idle cadence. */
  private static void closeSession(final String uid, final String display,
      final PlayerState st) {
    if (RivalsSessionPager.isOpen()) {
      logger.info("Rivals tracker: session closed after {} match(es)",
          RivalsSessionPager.size());
      RivalsSessionPager.closeSession();
      publishSession();
      RivalsSessionPager.pruneCache();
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
          logger.debug("Rivals tracker: stderr read ended: {}", e.toString());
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
      // The scraper narrates itself on stderr (source chosen, page counts,
      // fallbacks). Surface it rather than throwing it away on success - it is
      // the only view into which site actually answered.
      final String trace = err.toString().strip();
      if (!trace.isEmpty()) {
        logger.info("Rivals scraper [{}]: {}", uid, trace.replace('\n', '|'));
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
      // When the game was actually played. <t:unix:t> renders in each viewer's
      // own timezone, and matters because a match can surface hours late.
      final long played = optLong(m, "timestamp", 0);
      if (played > 0) {
        sb.append("<t:").append(played).append(":t> ");
      }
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

  /**
   * Max match rows on the list page. With hero + impact emoji for three tracked
   * players a row costs ~287 chars against the 4000 description cap, so 13 is
   * the honest ceiling. Overflow keeps the NEWEST and marks the rest - the
   * pager buttons still reach every match independently.
   */
  private static final int MAX_LIST_ROWS = 13;

  /**
   * One row per MATCH, not per player. Squad games share a match_uid, so with
   * three tracked players the old list repeated the same game three times.
   * Players are nested into their match's row instead.
   */
  static String buildGroupedList(final List<JsonObject> rows) {
    final Map<String, List<JsonObject>> byMatch = new java.util.LinkedHashMap<>();
    for (final JsonObject r : rows) {
      byMatch.computeIfAbsent(optString(r, "match_uid"), k -> new ArrayList<>()).add(r);
    }
    final List<String> keys = new ArrayList<>(byMatch.keySet());
    int dropped = 0;
    if (keys.size() > MAX_LIST_ROWS) {
      dropped = keys.size() - MAX_LIST_ROWS;
      keys.subList(0, dropped).clear();
    }
    final StringBuilder sb = new StringBuilder();
    if (dropped > 0) {
      sb.append("_…").append(dropped).append(" earlier_\n");
    }
    for (final String key : keys) {
      final List<JsonObject> players = byMatch.get(key);
      final JsonObject first = players.get(0);
      final long played = optLong(first, "timestamp", 0);
      if (played > 0) {
        sb.append("<t:").append(played).append(":t> ");
      }
      sb.append("**").append(optString(first, "result")).append("**");
      if (has(first, "score_self") && has(first, "score_enemy")) {
        sb.append(" ").append(optInt(first, "score_self", 0))
            .append('-').append(optInt(first, "score_enemy", 0));
      }
      final String map = optString(first, "map");
      if (!map.isEmpty()) {
        sb.append(" · ").append(map);
      }
      // One segment per TRACKED player in this match. With the crew queuing
      // together a match commonly has two or three, and without the name you
      // cannot tell whose hero and KDA you are looking at - so the name shows
      // as soon as there is more than one. A solo game stays compact.
      final boolean shared = players.size() > 1;
      for (final JsonObject p : players) {
        sb.append(" · ");
        final String odds = optString(p, "_odds");
        if (!odds.isEmpty()) {
          sb.append(odds).append(' ');
        }
        sb.append(RivalsHeroEmoji.tagFor(optInt(p, "hero_id", 0)));
        final String who = optString(p, "_player");
        if (shared && !who.isEmpty()) {
          sb.append(who).append(' ');
        }
        sb.append(optInt(p, "kills", 0)).append('/').append(optInt(p, "deaths", 0))
            .append('/').append(optInt(p, "assists", 0));
        // Each player gains their own RS, so once the line names people it has
        // to show theirs - the shared trailing figure below would silently be
        // whichever cycle reported first.
        if (shared && has(p, "rs_delta")) {
          final int d = optInt(p, "rs_delta", 0);
          sb.append(' ').append(d >= 0 ? "+" : "").append(d);
        }
      }
      if (!shared && has(first, "rs_delta")) {
        final int d = optInt(first, "rs_delta", 0);
        sb.append(" · **").append(d >= 0 ? "+" : "").append(d).append(" RS**");
      }
      sb.append('\n');
    }
    final String out = sb.toString().stripTrailing();
    return out.length() > MAX_DESCRIPTION ? out.substring(0, MAX_DESCRIPTION) : out;
  }

  /**
   * The crew-wide "all matches" page: every tracked player's games this session,
   * oldest-first, plus the running record. Used as page 0 of
   * {@link RivalsSessionPager}.
   */
  static MessageEmbed sessionEmbed(final List<JsonObject> rows, final boolean live) {
    final int n = rows.size();
    return new EmbedBuilder()
        .setTitle("🕷️ MARVEL RIVALS · session · " + n + " match" + (n == 1 ? "" : "es")
            + (live ? " · live" : ""))
        .setDescription(rows.isEmpty() ? "_no matches yet_"
            : buildGroupedList(rows) + "\n\n" + buildSummary(rows))
        .setColor(colorFor(rows))
        .setFooter("rivalsmeta tracker" + (live ? " · updating" : " · session over"))
        .setTimestamp(Instant.now())
        .build();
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
        if (state.has("scoreboardsPosted")) {
          state.getAsJsonArray("scoreboardsPosted")
              .forEach(id -> scoreboardsPosted.add(id.getAsString()));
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
    if (players.isEmpty() && Files.exists(STATE_FILE)) {
      logger.warn("Rivals tracker: refusing to save empty state over {} - "
          + "in-memory state is not loaded", STATE_FILE);
      return;
    }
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
      final JsonArray boards = new JsonArray();
      scoreboardsPosted.forEach(boards::add);
      state.add("scoreboardsPosted", boards);
      Files.writeString(STATE_FILE, GSON.toJson(state), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Rivals tracker: failed to save state", e);
    }
  }
}
