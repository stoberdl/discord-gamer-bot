package com.projects.letterboxd;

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
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.utils.FileUpload;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Polls a Letterboxd user's public activity feed and announces new film ratings -
 * and changes to existing ratings - to a Discord channel as rendered cards.
 *
 * <p><b>Why the activity feed and not the films page.</b> This tracker used to scrape
 * {@code letterboxd.com/<user>/films/}, walking it top-down and stopping at the last
 * announced film. That page is sorted by <i>release date</i>, not by when anything was
 * watched, so the only film that could ever be announced was one whose release date beat
 * the previous high-water mark. Everything else sorted <i>below</i> the mark and was
 * invisible forever: in six weeks it announced 3 of 220 rated films. The activity feed
 * ({@code /activity/}) is a real event log - unique monotonic ids, exact timestamps, and
 * a fresh event for every re-rating - so it catches both new ratings and rating changes.
 *
 * <p>Cloudflare 403s every sorted/paginated Letterboxd view for non-browser clients, so
 * the scrape runs through {@code scripts/scrape-letterboxd.js} (Playwright) rather than
 * OkHttp. See that file for the browser-channel trap.
 *
 * <p>State ({@code logs/letterboxd_state.json}) keeps a per-slug map of the last
 * announced rating alongside the activity high-water mark. The map is what makes
 * re-ratings detectable and what stops a feed reorder from re-announcing old films.
 */
public final class LetterboxdTracker {
  private static final Logger logger = LoggerFactory.getLogger(LetterboxdTracker.class);

  /**
   * Base gap between polls. Each poll is a single page load of the activity feed
   * (~70KB) unless something new turned up, so at this cadence Letterboxd sees about
   * a dozen requests a day. Jitter keeps them off a robotic two-hour grid.
   */
  private static final long POLL_MINUTES = 120;
  private static final long JITTER_MINUTES = 20;
  private static final long INITIAL_DELAY_SEC = 30;
  /** Nothing is scraped between these hours; a poll landing inside defers to 8am. */
  private static final int QUIET_START_HOUR = 1;
  private static final int QUIET_END_HOUR = 8;
  /** Same zone the rivals tracker uses for its quiet window. */
  private static final ZoneId TRACKER_ZONE = ZoneId.of("America/New_York");
  /** Sanity guard only - the activity feed itself holds ~a month of events. */
  private static final int MAX_ANNOUNCE_PER_POLL = 25;
  private static final long POST_SPACING_MS = 1200;
  /** Generous: a poll with several new films fetches a film page for each of them. */
  private static final long SCRAPER_TIMEOUT_SEC = 300;
  
  private static final long RENDER_TIMEOUT_SEC = 120;
  private static final int STATE_VERSION = 2;
  /** Letterboxd's green, used for the stars on the card. */
  private static final String CARD_ACCENT = "#00e054";

  static final String DEFAULT_CHANNEL_ID = "1495574721331200003"; // #fireplace
  private static final String DEFAULT_USERNAME = "member4";

  /** Rating value standing in for "logged, no stars". Letterboxd's lowest real rating is 0.5. */
  static final double UNRATED = 0.0;
  /**
   * Marker in {@code seen}: once present, every film that was already logged unrated has been
   * seeded, so an unrated film missing from {@code seen} is a fresh log worth posting.
   */
  static final String UNRATED_BASELINE_KEY = "__unrated_baseline__";
  /** The tracked person's Discord account, whose avatar goes on the card. */
  private static final String DEFAULT_DISCORD_USER_ID = "100000000000000021";

  private static final Path SCRAPER =
      Paths.get(AppPaths.PROJECT_DIR, "scripts/scrape-letterboxd.js");
  private static final Path CARD_SCRIPT =
      Paths.get(AppPaths.PROJECT_DIR, "scripts/render-card.js");
  private static final Path STATE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/letterboxd_state.json");
  /** Source of truth for any question about the tracked user's films. */
  private static final Path RATINGS_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "data/letterboxd_ratings.json");
  private static final int RATINGS_MAX_AGE_DAYS = 7;
  /**
   * After a failed stale-refresh, wait this long before trying again. Without it a
   * stale file retried the full 7-page walk on every poll, and during the Sep 6-9
   * Cloudflare burst that meant ~20 back-to-back walks keeping the block alive.
   */
  private static final Duration REFRESH_FAILURE_BACKOFF = Duration.ofHours(12);
  /**
   * A scrape that shrinks the logged list by more than this is treated as a bad
   * scrape, not as the user deleting films. Films are only ever added in practice.
   */
  private static final double MAX_LOGGED_SHRINK = 0.10;

  private static final DateTimeFormatter RATED_AT =
      DateTimeFormatter.ofPattern("MMM d 'at' h:mm a", Locale.ENGLISH);

  private static final Gson GSON = new Gson();
  /**
   * The ratings file must keep {@code "rating": null} for logged-but-unrated films.
   * Plain Gson drops null members, which would leave those entries with no rating key
   * at all and make "unrated" indistinguishable from a parse failure.
   */
  private static final Gson GSON_KEEPING_NULLS =
      new GsonBuilder().serializeNulls().create();

  private static final OkHttpClient HTTP = new OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(10, TimeUnit.SECONDS)
      .build();

  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "letterboxd-tracker");
        t.setDaemon(true);
        return t;
      });

  private static JDA jda;
  private static volatile String cachedAvatarUrl;
  private static volatile Instant lastRefreshFailure;

  private LetterboxdTracker() {}

  /**
   * A "user rated film" event from the activity feed. Everything from {@code poster}
   * onward comes from the film page and is null when that lookup failed, which is what
   * makes the plain-text fallback possible.
   */
  record RatingEvent(
      String activityId, String at, String slug, String title, String year,
      double rating, String link, String poster, String runtime, List<String> genres) {}

  /** Persisted tracker state. {@code seen} maps film slug to its last announced rating. */
  record State(String lastActivityId, Map<String, Double> seen) {}

  // ── lifecycle ───────────────────────────────────────────────────────────

  /** Called once on bot startup. */
  public static void start(final JDA jdaInstance) {
    jda = jdaInstance;
    final String username = getUsername();
    logger.info("Letterboxd tracker starting for user '{}', polling activity every "
        + "{}±{} min, quiet {}:00-{}:00", username, POLL_MINUTES, JITTER_MINUTES,
        QUIET_START_HOUR, QUIET_END_HOUR);
    SCHED.schedule(LetterboxdTracker::pollAndReschedule, INITIAL_DELAY_SEC,
        TimeUnit.SECONDS);
  }

  /**
   * Self-rescheduling poll. Each run picks its own next delay so the requests land on
   * a jittered cadence rather than the same second of every other hour; a fixed-rate
   * schedule would also stack runs if a scrape ever ran long.
   */
  private static void pollAndReschedule() {
    long nextSec;
    try {
      nextSec = runOnce();
    } catch (final Exception e) {
      logger.error("Letterboxd poll cycle failed", e);
      nextSec = jitteredDelaySec();
    }
    SCHED.schedule(LetterboxdTracker::pollAndReschedule, nextSec, TimeUnit.SECONDS);
  }

  /** Runs one cycle unless it lands in the quiet window. Returns seconds until the next. */
  private static long runOnce() {
    final ZonedDateTime now = ZonedDateTime.now(TRACKER_ZONE);
    if (isQuietHour(now.getHour())) {
      // Defer rather than scrape: nobody is reading the channel at 4am, and it keeps
      // the overnight request count at zero.
      final long wait = secondsUntilHour(now, QUIET_END_HOUR)
          + ThreadLocalRandom.current().nextLong(0, JITTER_MINUTES * 60);
      logger.info("Letterboxd: quiet hours ({}:00-{}:00), deferring {} min",
          QUIET_START_HOUR, QUIET_END_HOUR, wait / 60);
      return wait;
    }
    poll();
    return jitteredDelaySec();
  }

  /** True when the hour falls in the quiet window. Wrap-safe if it ever crosses midnight. */
  static boolean isQuietHour(final int hour) {
    return QUIET_START_HOUR <= QUIET_END_HOUR
        ? hour >= QUIET_START_HOUR && hour < QUIET_END_HOUR
        : hour >= QUIET_START_HOUR || hour < QUIET_END_HOUR;
  }

  /** Seconds from {@code now} to the next occurrence of {@code hour}:00. */
  static long secondsUntilHour(final ZonedDateTime now, final int hour) {
    ZonedDateTime target = now.withHour(hour).withMinute(0).withSecond(0).withNano(0);
    if (!target.isAfter(now)) {
      target = target.plusDays(1);
    }
    return Duration.between(now, target).toSeconds();
  }

  private static long jitteredDelaySec() {
    return POLL_MINUTES * 60 + ThreadLocalRandom.current()
        .nextLong(-JITTER_MINUTES * 60, JITTER_MINUTES * 60 + 1);
  }

  // ── polling ─────────────────────────────────────────────────────────────

  private static void poll() {
    try {
      final String username = getUsername();
      final State state = loadState();

      // Hand the high-water mark to the scraper: with nothing new it skips both the
      // film pages and the year lookup, so a quiet poll costs exactly one request.
      final Optional<List<RatingEvent>> scraped =
          scrapeActivity(username, state.lastActivityId());
      if (scraped.isEmpty()) {
        // Scraper already logged the reason; the films page may still be reachable.
        announceFromFilmsPage(state);
        return;
      }
      final List<RatingEvent> events = scraped.get(); // oldest first
      if (events.isEmpty()) {
        announceFromFilmsPage(state);
        return;
      }

      final String newestId = events.get(events.size() - 1).activityId();

      if (state.lastActivityId() == null) {
        // No baseline yet: adopt the current feed head without announcing a month of
        // back-history. Rated films are seeded so re-rate detection starts clean.
        final Map<String, Double> seeded = new LinkedHashMap<>(state.seen());
        events.forEach(e -> seeded.put(e.slug(), e.rating()));
        saveState(new State(newestId, seeded));
        logger.info("Letterboxd: first run, baseline set at activity {}", newestId);
        return;
      }

      final List<RatingEvent> fresh =
          selectNewEvents(events, state.lastActivityId(), state.seen());
      if (fresh.isEmpty()) {
        final State advanced = new State(newestId, state.seen());
        saveState(advanced);
        announceFromFilmsPage(advanced);
        return;
      }
      announce(fresh, newestId, state.seen());

    } catch (final Exception e) {
      logger.error("Letterboxd poll failed", e);
    }
  }

  /** Posts the events oldest first, then saves state and refreshes the ratings file. */
  private static void announce(
      final List<RatingEvent> fresh, final String newestId, final Map<String, Double> known) {
    final List<RatingEvent> toAnnounce = fresh.size() > MAX_ANNOUNCE_PER_POLL
        ? fresh.subList(fresh.size() - MAX_ANNOUNCE_PER_POLL, fresh.size())
        : fresh;
    if (fresh.size() > MAX_ANNOUNCE_PER_POLL) {
      logger.warn("Letterboxd: {} new rating events, capping to newest {}",
          fresh.size(), MAX_ANNOUNCE_PER_POLL);
    }

    // Oldest first, so the channel reads chronologically.
    final Map<String, Double> seen = new LinkedHashMap<>(known);
    for (final RatingEvent e : toAnnounce) {
      final Double previous = seen.get(e.slug());
      // A film first logged unrated and rated later is a first rating, not a rerate.
      post(e, previous == null || previous == UNRATED ? null : previous);
      seen.put(e.slug(), e.rating());
      sleep(POST_SPACING_MS);
    }

    saveState(new State(newestId, seen));
    logger.info("Letterboxd: announced {} rating event(s), high-water {}",
        toAnnounce.size(), newestId);
    refreshRatingsFile(true);
  }

  
  private static void announceFromFilmsPage(final State state) {
    final Optional<String> raw = runScraper(List.of(
        "--user", getUsername(), "--mode", "films", "--pages", "1", "--include-unrated"));
    if (raw.isEmpty()) {
      refreshRatingsFile(false);
      return;
    }
    final Map<String, Double> seen = seedUnrated(state.seen(), readRatingsFile());
    if (seen.containsKey(UNRATED_BASELINE_KEY)
        && !state.seen().containsKey(UNRATED_BASELINE_KEY)) {
      saveState(new State(state.lastActivityId(), seen));
      logger.info("Letterboxd: seeded {} already-logged unrated film(s)",
          seen.size() - state.seen().size() - 1);
    }
    final List<RatingEvent> gaps = selectFilmGaps(parseFilms(raw.get()), seen);
    if (gaps.isEmpty()) {
      logger.info("Letterboxd: no new ratings since last check");
      refreshRatingsFile(false);
      return;
    }
    logger.info("Letterboxd: activity feed empty, {} new rating(s) found on the films page",
        gaps.size());
    final List<String> slugs = gaps.stream().map(RatingEvent::slug).toList();
    final Map<String, JsonObject> details = runScraper(List.of(
        "--user", getUsername(), "--mode", "details", "--slugs", String.join(",", slugs)))
        .map(LetterboxdTracker::parseDetails).orElse(Map.of());
    announce(withDetails(gaps, details), state.lastActivityId(), seen);
  }

  /**
   * Seeds every film the ratings file already lists as logged-but-unrated into {@code seen}
   * (once, marked by {@link #UNRATED_BASELINE_KEY}), so turning on diary posts does not dump
   * 200+ old unrated logs into the channel. Without a readable film list it seeds nothing and
   * sets no marker, and {@link #selectFilmGaps} then keeps quiet about unrated films.
   */
  static Map<String, Double> seedUnrated(
      final Map<String, Double> seen, final String ratingsJson) {
    if (seen.containsKey(UNRATED_BASELINE_KEY) || ratingsJson == null) {
      return seen;
    }
    try {
      final JsonObject root = JsonParser.parseString(ratingsJson).getAsJsonObject();
      if (!root.has("films") || root.getAsJsonArray("films").isEmpty()) {
        return seen;
      }
      final Map<String, Double> out = new LinkedHashMap<>(seen);
      for (final JsonElement el : root.getAsJsonArray("films")) {
        final JsonObject o = el.getAsJsonObject();
        final String slug = str(o, "slug");
        if (slug != null && ratingOf(o) < 0) {
          out.putIfAbsent(slug, UNRATED);
        }
      }
      out.put(UNRATED_BASELINE_KEY, UNRATED);
      return out;
    } catch (final RuntimeException e) {
      return seen;
    }
  }

  private static String readRatingsFile() {
    try {
      return Files.exists(RATINGS_FILE) ? Files.readString(RATINGS_FILE) : null;
    } catch (final IOException e) {
      return null;
    }
  }

  /** Films-mode payload to bare events, in page order. Unrated logs carry {@link #UNRATED}. */
  static List<RatingEvent> parseFilms(final String json) {
    final List<RatingEvent> out = new ArrayList<>();
    if (json == null || json.isBlank()) {
      return out;
    }
    final JsonObject root = JsonParser.parseString(json.trim()).getAsJsonObject();
    if (!root.has("films")) {
      return out;
    }
    for (final JsonElement el : root.getAsJsonArray("films")) {
      final JsonObject o = el.getAsJsonObject();
      if (str(o, "slug") == null) {
        continue;
      }
      out.add(new RatingEvent(null, null, str(o, "slug"), str(o, "title"), str(o, "year"),
          ratingOf(o) < 0 ? UNRATED : ratingOf(o), str(o, "link"), null, null, List.of()));
    }
    return out;
  }

  /**
   * Films whose rating was never announced or has changed, plus fresh unrated logs (only
   * once the unrated baseline is seeded, and never for a film already posted). The page
   * lists newest added first, so the result is reversed to post oldest first.
   */
  static List<RatingEvent> selectFilmGaps(
      final List<RatingEvent> films, final Map<String, Double> seen) {
    final boolean postUnrated = seen.containsKey(UNRATED_BASELINE_KEY);
    final List<RatingEvent> out = new ArrayList<>();
    for (final RatingEvent f : films) {
      final Double known = seen.get(f.slug());
      if (isUnrated(f)) {
        if (postUnrated && known == null) {
          out.add(0, f);
        }
        continue;
      }
      if (known == null || known != f.rating()) {
        out.add(0, f);
      }
    }
    return out;
  }

  /** Details-mode payload keyed by slug. */
  static Map<String, JsonObject> parseDetails(final String json) {
    final Map<String, JsonObject> out = new LinkedHashMap<>();
    try {
      final JsonObject root = JsonParser.parseString(json.trim()).getAsJsonObject();
      for (final JsonElement el : root.getAsJsonArray("films")) {
        final JsonObject o = el.getAsJsonObject();
        if (str(o, "slug") != null) {
          out.put(str(o, "slug"), o);
        }
      }
    } catch (final RuntimeException e) {
      logger.warn("Letterboxd: unreadable film details: {}", e.getMessage());
    }
    return out;
  }

  /** Copies poster/runtime/genres onto each event; a film with no details stays bare. */
  static List<RatingEvent> withDetails(
      final List<RatingEvent> events, final Map<String, JsonObject> details) {
    final List<RatingEvent> out = new ArrayList<>();
    for (final RatingEvent e : events) {
      final JsonObject d = details.get(e.slug());
      if (d == null) {
        out.add(e);
        continue;
      }
      final List<String> genres = new ArrayList<>();
      if (d.has("genres") && d.get("genres").isJsonArray()) {
        d.getAsJsonArray("genres").forEach(g -> genres.add(g.getAsString()));
      }
      out.add(new RatingEvent(e.activityId(), e.at(), e.slug(), e.title(), e.year(),
          e.rating(), e.link(), str(d, "poster"), str(d, "runtime"), List.copyOf(genres)));
    }
    return out;
  }

  /**
   * Filters the feed down to events worth announcing: newer than the high-water mark,
   * and either a film we have never announced or one whose rating actually changed.
   * A repeated event at the same rating (Letterboxd re-emits these) is dropped.
   */
  static List<RatingEvent> selectNewEvents(
      final List<RatingEvent> events, final String lastActivityId,
      final Map<String, Double> seen) {
    final long mark = parseId(lastActivityId);
    final Map<String, Double> known = new LinkedHashMap<>(seen);
    final List<RatingEvent> out = new ArrayList<>();
    for (final RatingEvent e : events) {
      if (parseId(e.activityId()) <= mark) {
        continue;
      }
      final Double previous = known.get(e.slug());
      if (previous != null && previous == e.rating()) {
        continue;
      }
      out.add(e);
      known.put(e.slug(), e.rating());
    }
    return out;
  }

  private static long parseId(final String id) {
    try {
      return id == null ? -1L : Long.parseLong(id);
    } catch (final NumberFormatException e) {
      return -1L;
    }
  }

  // ── scraping ────────────────────────────────────────────────────────────

  /**
   * Runs the Playwright scraper and returns rating events newer than {@code since},
   * oldest first. A null {@code since} returns the whole feed (first run only).
   */
  private static Optional<List<RatingEvent>> scrapeActivity(
      final String username, final String since) {
    final List<String> args = new ArrayList<>(
        List.of("--user", username, "--mode", "activity", "--with-details"));
    if (since != null) {
      args.add("--since");
      args.add(since);
    }
    return runScraper(args).map(LetterboxdTracker::parseEvents);
  }

  /** Runs the Playwright scraper with the given args and returns its stdout. */
  private static Optional<String> runScraper(final List<String> args) {
    try {
      final List<String> cmd = new ArrayList<>(List.of("node", SCRAPER.toString()));
      cmd.addAll(args);
      final ProcessBuilder pb = new ProcessBuilder(cmd);
      pb.directory(new File(AppPaths.PROJECT_DIR));
      final Process p = pb.start();
      p.getOutputStream().close();

      final StringBuilder out = new StringBuilder();
      final StringBuilder err = new StringBuilder();
      final Thread outReader = Thread.startVirtualThread(() -> {
        try (var r = p.inputReader(StandardCharsets.UTF_8)) {
          r.lines().forEach(l -> out.append(l).append('\n'));
        } catch (final IOException e) {
          logger.warn("Letterboxd: stdout read failed: {}", e.getMessage());
        }
      });
      final Thread errReader = Thread.startVirtualThread(() -> {
        try (var r = p.errorReader(StandardCharsets.UTF_8)) {
          r.lines().forEach(l -> err.append(l).append('\n'));
        } catch (final IOException e) {
          logger.debug("Letterboxd: stderr read ended: {}", e.toString());
        }
      });

      if (!p.waitFor(SCRAPER_TIMEOUT_SEC, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        logger.warn("Letterboxd: scraper timed out after {}s", SCRAPER_TIMEOUT_SEC);
        return Optional.empty();
      }
      outReader.join(3000);
      errReader.join(3000);

      // On success stderr carries the scraper's own recovery notes - a Cloudflare
      // challenge it waited out, a load it retried. Surface them so #logs shows the
      // 403 handling working rather than only ever showing it fail.
      if (p.exitValue() == 0 && !err.toString().isBlank()) {
        err.toString().lines().filter(l -> !l.isBlank())
            .forEach(l -> logger.info("Letterboxd scraper: {}", l.trim()));
      }

      if (p.exitValue() != 0) {
        logger.warn("Letterboxd: scraper exited {} - {}",
            p.exitValue(), err.toString().trim());
        return Optional.empty();
      }
      return Optional.of(out.toString());

    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    } catch (final Exception e) {
      logger.error("Letterboxd: scraper invocation failed", e);
      return Optional.empty();
    }
  }

  // ── ratings data file ───────────────────────────────────────────────────

  /**
   * Rebuilds {@code data/letterboxd_ratings.json}, the file R answers movie questions
   * from. Before this existed R was asked for the top 3 and scanned the channel for
   * announcement messages, which meant reading a few hundred posts and missing the
   * two 5-star films entirely. A single sorted file removes that failure mode.
   *
   * <p>Runs when the file is a week stale and again right after anything is announced,
   * so at most a couple of full walks a week.
   */
  private static void refreshRatingsFile(final boolean force) {
    if (!force && !ratingsFileIsStale()) {
      return;
    }
    if (!force && lastRefreshFailure != null
        && lastRefreshFailure.plus(REFRESH_FAILURE_BACKOFF).isAfter(Instant.now())) {
      return; // backing off after a failed walk; the existing file stays in place
    }
    final Optional<String> raw = runScraper(List.of(
        "--user", getUsername(), "--mode", "films", "--all", "--include-unrated"));
    if (raw.isEmpty() || raw.get().isBlank()) {
      lastRefreshFailure = Instant.now();
      return;
    }
    try {
      final JsonElement parsed = JsonParser.parseString(raw.get().trim());
      if (!parsed.isJsonObject() || !parsed.getAsJsonObject().has("films")) {
        logger.warn("Letterboxd: ratings scrape returned no film list, keeping data file");
        lastRefreshFailure = Instant.now();
        return;
      }
      final JsonObject root = parsed.getAsJsonObject();
      if (root.has("truncated") && root.get("truncated").getAsBoolean()) {
        logger.warn("Letterboxd: ratings scrape truncated, not overwriting data file");
        lastRefreshFailure = Instant.now();
        return;
      }
      final JsonArray films = root.getAsJsonArray("films");
      final int previousLogged = existingLoggedCount();
      if (!isPlausibleRefresh(films.size(), previousLogged)) {
        logger.warn("Letterboxd: ratings scrape found {} films vs {} on file - looks like a "
            + "blocked/partial scrape, keeping data file", films.size(), previousLogged);
        lastRefreshFailure = Instant.now();
        return;
      }

      // Highest rated first so "top films" questions are answered by reading the head
      // of the list rather than sorting 440 entries.
      final List<JsonObject> sorted = new ArrayList<>();
      films.forEach(f -> sorted.add(f.getAsJsonObject()));
      sorted.sort((a, b) -> {
        final double ra = ratingOf(a);
        final double rb = ratingOf(b);
        return ra != rb ? Double.compare(rb, ra)
            : a.get("title").getAsString().compareToIgnoreCase(b.get("title").getAsString());
      });

      final JsonArray out = new JsonArray();
      int rated = 0;
      for (final JsonObject f : sorted) {
        if (ratingOf(f) >= 0) {
          rated++;
        }
        out.add(f);
      }

      final JsonObject doc = new JsonObject();
      doc.addProperty("user", getUsername());
      doc.addProperty("profile", "https://letterboxd.com/" + getUsername() + "/");
      doc.addProperty("updated_at", Instant.now().toString());
      doc.addProperty("logged_films", out.size());
      doc.addProperty("rated_films", rated);
      doc.addProperty("_how_to_use",
          "Every film member4 has logged on Letterboxd, highest rating first. "
          + "rating is out of 5 in half-star steps, or null when logged but not rated. "
          + "Answer any question about his films from this file. Do NOT scan Discord "
          + "channel history for it and do NOT web search.");
      doc.add("films", out);

      Files.createDirectories(RATINGS_FILE.getParent());
      Files.writeString(
          RATINGS_FILE, GSON_KEEPING_NULLS.toJson(doc), StandardCharsets.UTF_8);
      lastRefreshFailure = null;
      logger.info("Letterboxd: ratings file refreshed, {} logged / {} rated",
          out.size(), rated);
      auditAgainstState(sorted, loadState().seen());
    } catch (final IOException | RuntimeException e) {
      lastRefreshFailure = Instant.now();
      logger.error("Letterboxd: could not write ratings file", e);
    }
  }

  /**
   * Cross-checks the full profile against what the tracker has announced. The poll
   * only reads the first page of the activity feed, which holds about a month, so a
   * burst of ratings between polls or a long outage could slip past it. This walk
   * already happens, so the check is free - and it turns "the profile shows a rating
   * the bot never posted" into a WARN in #logs instead of something noticed by eye.
   */
  private static void auditAgainstState(
      final List<JsonObject> films, final Map<String, Double> seen) {
    final List<String> gaps = findUnannounced(films, seen);
    if (gaps.isEmpty()) {
      logger.info("Letterboxd: audit OK - all {} rated films on the profile were announced",
          (int) films.stream().filter(f -> ratingOf(f) >= 0).count());
    } else {
      logger.warn("Letterboxd: audit found {} rating(s) on the profile the bot never "
          + "posted: {}", gaps.size(), String.join(", ", gaps));
    }
  }

  /** Rated films whose rating is missing from, or differs from, the announced map. */
  static List<String> findUnannounced(
      final List<JsonObject> films, final Map<String, Double> seen) {
    final List<String> gaps = new ArrayList<>();
    for (final JsonObject f : films) {
      final double r = ratingOf(f);
      if (r < 0 || !f.has("slug")) {
        continue;
      }
      final String slug = f.get("slug").getAsString();
      final Double known = seen.get(slug);
      if (known == null) {
        gaps.add(slug + " " + formatScore(r) + "/5");
      } else if (known != r) {
        gaps.add(slug + " " + formatScore(r) + "/5 (bot has " + formatScore(known) + ")");
      }
    }
    return gaps;
  }

  /**
   * Whether a fresh scrape is safe to write over the file R answers from. Twice in
   * September a Cloudflare page parsed as zero films and replaced 449 logged films
   * with an empty list, so every "what did he rate X" question came back blank.
   */
  static boolean isPlausibleRefresh(final int scraped, final int previous) {
    if (scraped <= 0) {
      return false;
    }
    return previous <= 0 || scraped >= previous * (1 - MAX_LOGGED_SHRINK);
  }

  /** {@code logged_films} from the current ratings file, or -1 if there is none. */
  private static int existingLoggedCount() {
    try {
      if (!Files.exists(RATINGS_FILE)) {
        return -1;
      }
      final JsonObject o =
          JsonParser.parseString(Files.readString(RATINGS_FILE)).getAsJsonObject();
      return o.has("logged_films") ? o.get("logged_films").getAsInt() : -1;
    } catch (final IOException | RuntimeException e) {
      logger.warn("Letterboxd: could not read logged_films from {}: {}", RATINGS_FILE, e.toString());
      return -1;
    }
  }

  /** Rating as a number, or -1 for an unrated entry so it sorts to the bottom. */
  private static double ratingOf(final JsonObject film) {
    return film.has("rating") && !film.get("rating").isJsonNull()
        ? film.get("rating").getAsDouble() : -1;
  }

  private static boolean ratingsFileIsStale() {
    try {
      if (!Files.exists(RATINGS_FILE)) {
        return true;
      }
      final JsonObject o =
          JsonParser.parseString(Files.readString(RATINGS_FILE)).getAsJsonObject();
      final Instant updated = Instant.parse(o.get("updated_at").getAsString());
      return updated.isBefore(Instant.now().minus(Duration.ofDays(RATINGS_MAX_AGE_DAYS)));
    } catch (final IOException | RuntimeException e) {
      logger.warn("Letterboxd: ratings file unreadable, treating as stale: {}", e.toString());
      return true;
    }
  }

  /** Parses the scraper's JSON payload. Returns events in the order given (oldest first). */
  static List<RatingEvent> parseEvents(final String json) {
    final List<RatingEvent> out = new ArrayList<>();
    if (json == null || json.isBlank()) {
      return out;
    }
    final JsonObject root = JsonParser.parseString(json.trim()).getAsJsonObject();
    final JsonArray events = root.has("events")
        ? root.getAsJsonArray("events") : new JsonArray();
    for (final JsonElement el : events) {
      final JsonObject o = el.getAsJsonObject();
      if (!o.has("rating") || o.get("rating").isJsonNull()) {
        continue;
      }
      final List<String> genres = new ArrayList<>();
      if (o.has("genres") && o.get("genres").isJsonArray()) {
        o.getAsJsonArray("genres").forEach(g -> genres.add(g.getAsString()));
      }
      out.add(new RatingEvent(
          str(o, "activityId"), str(o, "at"), str(o, "slug"), str(o, "title"),
          str(o, "year"), o.get("rating").getAsDouble(), str(o, "link"),
          str(o, "poster"), str(o, "runtime"), List.copyOf(genres)));
    }
    return out;
  }

  private static String str(final JsonObject o, final String key) {
    return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
  }

  // ── card rendering ──────────────────────────────────────────────────────

  /**
   * Builds the payload for {@code render-card.js}'s letterboxd template: poster
   * top-left, title and tags beside it, the rating under those, time of rating as
   * minor text bottom-right.
   */
  static JsonObject buildCardPayload(
      final RatingEvent e, final Double previous, final String avatarUrl) {
    final JsonObject o = new JsonObject();
    o.addProperty("template", "letterboxd");
    o.addProperty("color", CARD_ACCENT);
    o.addProperty("title", e.title());
    if (avatarUrl != null) {
      o.addProperty("avatar_url", avatarUrl);
    }
    if (e.year() != null) {
      o.addProperty("year", e.year());
    }
    if (e.runtime() != null) {
      o.addProperty("runtime", e.runtime());
    }
    if (e.poster() != null) {
      o.addProperty("poster_url", e.poster());
      o.addProperty("image_url", e.poster()); // doubles as the blurred backdrop
    }
    final JsonArray genres = new JsonArray();
    e.genres().forEach(genres::add);
    o.add("genres", genres);
    o.addProperty("stars", toStars(e.rating()));
    // Template draws "<rating>/5": an unrated diary log reads "?/5" with no stars.
    o.addProperty("rating", isUnrated(e) ? "?" : formatScore(e.rating()));
    if (previous != null) {
      o.addProperty("rerate_from", formatScore(previous));
    }
    // Films-page finds carry no timestamp, so the stamp is just "rated".
    final String verb = isUnrated(e) ? "logged " : previous == null ? "rated " : "rerated ";
    o.addProperty("rated_at", (verb + formatRatedAt(e.at())).strip());
    return o;
  }

  /** ISO instant to "Jul 31 at 11:40 PM" in the host's zone. Blank if unparseable. */
  static String formatRatedAt(final String iso) {
    try {
      return RATED_AT.format(Instant.parse(iso).atZone(ZoneId.systemDefault()));
    } catch (final RuntimeException e) {
      return "";
    }
  }

  /** Renders the card and returns the PNG path, or empty if rendering failed. */
  private static Optional<File> renderCard(final RatingEvent e, final Double previous) {
    // No early-out when the film page lookup failed: the template draws a placeholder
    // poster and still carries title, stars, avatar and time, which beats plain text.
    try {
      final ProcessBuilder pb = new ProcessBuilder("node", CARD_SCRIPT.toString(),
          GSON.toJson(buildCardPayload(e, previous, trackedAvatarUrl())));
      pb.directory(new File(AppPaths.PROJECT_DIR));
      final Process p = pb.start();
      p.getOutputStream().close();

      final StringBuilder out = new StringBuilder();
      final Thread outReader = Thread.startVirtualThread(() -> {
        try (var r = p.inputReader(StandardCharsets.UTF_8)) {
          r.lines().forEach(out::append);
        } catch (final IOException ignored) {
          // handled by the emptiness check below
        }
      });
      Thread.startVirtualThread(() -> {
        try (var r = p.errorReader(StandardCharsets.UTF_8)) {
          r.lines().forEach(l -> logger.warn("Letterboxd card render: {}", l));
        } catch (final IOException ioe) {
          logger.debug("Letterboxd card render: stderr read ended: {}", ioe.toString());
        }
      });

      if (!p.waitFor(RENDER_TIMEOUT_SEC, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        logger.warn("Letterboxd: card render timed out for {}", e.slug());
        return Optional.empty();
      }
      outReader.join(3000);

      final File png = new File(out.toString().trim());
      if (p.exitValue() != 0 || !png.exists()) {
        logger.warn("Letterboxd: card render produced nothing for {}", e.slug());
        return Optional.empty();
      }
      return Optional.of(png);

    } catch (final InterruptedException ie) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    } catch (final Exception ex) {
      logger.error("Letterboxd: card render failed for {}", e.slug(), ex);
      return Optional.empty();
    }
  }

  // ── Discord posting ─────────────────────────────────────────────────────

  /**
   * Posts the card with the film link beneath it. If the renderer itself fails (it
   * already retries on fresh browsers internally) the rating still goes out as plain
   * text rather than being silently dropped.
   */
  private static void post(final RatingEvent e, final Double previous) {
    final String fallback = previous == null
        ? formatRating(e) : formatRerate(e, previous);
    final String what = describe(e, previous);
    final long renderStart = System.nanoTime();
    final Optional<File> card = renderCard(e, previous);
    final long renderMs = (System.nanoTime() - renderStart) / 1_000_000;
    final TextChannel channel = getOutputChannel();

    if (card.isEmpty()) {
      logger.warn("Letterboxd: card FAILED for {} after {} ms - posting plain text instead",
          what, renderMs);
      if (channel != null) {
        channel.sendMessage(fallback).setSuppressEmbeds(true).queue(
            ok -> logger.info("Letterboxd: posted plain-text rating for {}", what),
            err -> logger.warn("Failed to post Letterboxd rating: {}",
                err.getMessage()));
      }
      forwardToWebhook(fallback, null);
      return;
    }

    final File png = card.get();
    final String cardLink = e.link() == null ? "" : e.link();
    forwardToWebhook(cardLink, png);
    if (channel != null) {
      final String link = e.link() == null ? "" : e.link();
      channel.sendMessage(link)
          .setSuppressEmbeds(true)
          .setFiles(FileUpload.fromData(png, "rating.png"))
          .queue(
              ok -> {
                logger.info("Letterboxd: posted card for {} (rendered in {} ms)",
                    what, renderMs);
                deleteQuietly(png);
              },
              err -> {
                logger.warn("Failed to post Letterboxd card: {}", err.getMessage());
                deleteQuietly(png);
              });
    } else {
      deleteQuietly(png);
    }
  }

  /** "City of God (2002) 3.5/5" or "... 4/5, was 3/5" for log lines. */
  static String describe(final RatingEvent e, final Double previous) {
    final StringBuilder sb = new StringBuilder(String.valueOf(e.title()));
    if (e.year() != null && !e.year().isBlank()) {
      sb.append(" (").append(e.year()).append(')');
    }
    if (isUnrated(e)) {
      return sb.append(" logged, no rating").toString();
    }
    sb.append(' ').append(formatScore(e.rating())).append("/5");
    if (previous != null) {
      sb.append(", was ").append(formatScore(previous)).append("/5");
    }
    return sb.toString();
  }

  private static void deleteQuietly(final File f) {
    try {
      Files.deleteIfExists(f.toPath());
    } catch (final IOException e) {
      logger.debug("Could not delete rendered card {}", f, e);
    }
  }

  /**
   * Forwards a rating to the configured Discord webhook URL, if set. With a card the
   * PNG is attached (multipart) and {@code message} is the film link; without one it
   * is the plain-text fallback line.
   */
  private static void forwardToWebhook(final String message, final File png) {
    final String webhookUrl = getWebhookUrl();
    if (webhookUrl == null) {
      return;
    }
    try {
      final Request request = new Request.Builder().url(webhookUrl)
          .post(webhookBody(message, png)).build();
      try (Response response = HTTP.newCall(request).execute()) {
        if (!response.isSuccessful()) {
          logger.warn("Letterboxd webhook forward failed: HTTP {}", response.code());
        }
      }
    } catch (final Exception e) {
      logger.error("Letterboxd webhook forward error", e);
    }
  }

  /** JSON body for text-only, multipart (payload_json + files[0]) when a card is attached. */
  static RequestBody webhookBody(final String message, final File png) {
    final JsonObject payload = new JsonObject();
    payload.addProperty("content", message);
    payload.addProperty("username", "Letterboxd");
    final JsonObject mentions = new JsonObject();
    mentions.add("parse", new JsonArray());
    payload.add("allowed_mentions", mentions);
    if (png == null) {
      return RequestBody.create(
          payload.toString(), MediaType.get("application/json; charset=utf-8"));
    }
    payload.addProperty("flags", 4); // SUPPRESS_EMBEDS, matches the in-server post
    return new MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("payload_json", payload.toString())
        .addFormDataPart("files[0]", "rating.png",
            RequestBody.create(png, MediaType.get("image/png")))
        .build();
  }

  // ── message formatting (fallback when the card cannot render) ────────────

  static boolean isUnrated(final RatingEvent e) {
    return e.rating() == UNRATED;
  }

  /** A first-time rating, or a diary log with no stars. */
  static String formatRating(final RatingEvent film) {
    final StringBuilder sb = new StringBuilder();
    sb.append("🎬 **").append(film.title()).append('*').append('*');
    if (film.year() != null && !film.year().isBlank()) {
      sb.append(" (").append(film.year()).append(')');
    }
    if (isUnrated(film)) {
      sb.append("\nlogged, no rating");
    } else {
      sb.append('\n')
          .append(toStars(film.rating())).append("  -  ")
          .append(formatScore(film.rating())).append("/5");
    }
    if (film.link() != null) {
      sb.append('\n').append(film.link());
    }
    return sb.toString();
  }

  /** A changed rating on a film that was already announced. */
  static String formatRerate(final RatingEvent film, final double previous) {
    final String direction = film.rating() > previous ? "↑" : "↓";
    final StringBuilder sb = new StringBuilder();
    sb.append("🔄 **").append(film.title()).append('*').append('*');
    if (film.year() != null && !film.year().isBlank()) {
      sb.append(" (").append(film.year()).append(')');
    }
    sb.append(" - rerated\n")
        .append(toStars(film.rating())).append("  -  ")
        .append(formatScore(film.rating())).append("/5  ")
        .append(direction).append("  was ")
        .append(formatScore(previous)).append("/5");
    if (film.link() != null) {
      sb.append('\n').append(film.link());
    }
    return sb.toString();
  }

  /** 3.5 -> "3.5", 4.0 -> "4". */
  static String formatScore(final double rating) {
    return rating == Math.rint(rating)
        ? String.valueOf((int) rating) : String.valueOf(rating);
  }

  /** Converts a numeric rating like 3.5 to star text like "★★★½". */
  static String toStars(final double rating) {
    final int fullStars = (int) rating;
    final StringBuilder sb = new StringBuilder();
    for (int i = 0; i < fullStars; i++) {
      sb.append('★');
    }
    if (rating - fullStars >= 0.5) {
      sb.append('½');
    }
    return sb.toString();
  }

  // ── state persistence ───────────────────────────────────────────────────

  /**
   * Reads state, tolerating the v1 format (a single {@code lastSeenGuid} high-water
   * slug). v1 carries no usable activity mark, so it upgrades to "no baseline yet".
   */
  static State loadState() {
    try {
      if (Files.exists(STATE_FILE)) {
        final JsonObject o =
            JsonParser.parseString(Files.readString(STATE_FILE)).getAsJsonObject();
        final Map<String, Double> seen = new LinkedHashMap<>();
        if (o.has("seen") && o.get("seen").isJsonObject()) {
          for (final var entry : o.getAsJsonObject("seen").entrySet()) {
            if (!entry.getValue().isJsonNull()) {
              seen.put(entry.getKey(), entry.getValue().getAsDouble());
            }
          }
        }
        return new State(str(o, "lastActivityId"), seen);
      }
    } catch (final IOException | RuntimeException e) {
      logger.warn("Could not read letterboxd_state.json", e);
    }
    return new State(null, new LinkedHashMap<>());
  }

  private static void saveState(final State state) {
    try {
      Files.createDirectories(STATE_FILE.getParent());
      final JsonObject o = new JsonObject();
      o.addProperty("version", STATE_VERSION);
      o.addProperty("username", getUsername());
      o.addProperty("lastActivityId", state.lastActivityId());
      final JsonObject seen = new JsonObject();
      state.seen().forEach(seen::addProperty);
      o.add("seen", seen);
      Files.writeString(STATE_FILE, GSON.toJson(o), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Failed to write letterboxd_state.json", e);
    }
  }

  private static void sleep(final long ms) {
    try {
      Thread.sleep(ms);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  // ── config helpers ──────────────────────────────────────────────────────

  private static String getUsername() {
    final String env = System.getenv("LETTERBOXD_USERNAME");
    return (env != null && !env.isBlank()) ? env.trim() : DEFAULT_USERNAME;
  }

  private static String getWebhookUrl() {
    final String env = System.getenv("LETTERBOXD_WEBHOOK_URL");
    return (env != null && !env.isBlank()) ? env.trim() : null;
  }

  /**
   * The tracked person's Discord avatar, drawn beside the stars so it is obvious
   * whose rating the card shows. Resolved once and cached; null if the lookup fails,
   * in which case the card simply renders without it.
   */
  private static String trackedAvatarUrl() {
    if (cachedAvatarUrl != null) {
      return cachedAvatarUrl;
    }
    if (jda == null) {
      return null;
    }
    try {
      final User user = jda.retrieveUserById(getTrackedDiscordUserId()).complete();
      if (user == null) {
        return null;
      }
      // Animated avatars come back as .gif; the card is a still render, so take the
      // PNG frame rather than handing the renderer an animation.
      cachedAvatarUrl = user.getEffectiveAvatarUrl().replace(".gif", ".png") + "?size=128";
      return cachedAvatarUrl;
    } catch (final Exception e) {
      logger.warn("Letterboxd: could not resolve tracked user avatar: {}", e.getMessage());
      return null;
    }
  }

  private static String getTrackedDiscordUserId() {
    final String env = System.getenv("LETTERBOXD_DISCORD_USER_ID");
    return (env != null && !env.isBlank()) ? env.trim() : DEFAULT_DISCORD_USER_ID;
  }

  private static String getChannelId() {
    final String env = System.getenv("LETTERBOXD_CHANNEL_ID");
    return (env != null && !env.isBlank()) ? env.trim() : DEFAULT_CHANNEL_ID;
  }

  private static TextChannel getOutputChannel() {
    if (jda == null) {
      return null;
    }
    final TextChannel channel = jda.getTextChannelById(getChannelId());
    if (channel == null) {
      logger.warn("Letterboxd output channel {} not found", getChannelId());
    }
    return channel;
  }
}
