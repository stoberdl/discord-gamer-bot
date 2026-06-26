package com.projects.league;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import com.projects.league.LeagueConfig.TrackedSummoner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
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
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LeagueMatchTracker {
  private static final Logger logger = LoggerFactory.getLogger(LeagueMatchTracker.class);

  private static final long POLL_MINUTES = 5;
  private static final long INITIAL_DELAY_SEC = 30;
  private static final int MATCH_FETCH_COUNT = 5;
  private static final int MAX_SEEN_IDS = 200;
  private static final int MIN_GAME_DURATION_SEC = 300;
  private static final Path STATE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/league_match_state.json");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "league-tracker");
        t.setDaemon(true);
        return t;
      });

  private static JDA jda;
  /** riotId ("Name#Tag") -> PUUID. */
  private static final Map<String, String> puuidCache = new HashMap<>();
  /** Match IDs that have already been analyzed or baselined. Insertion-ordered for trimming. */
  private static final Set<String> seenMatchIds = new LinkedHashSet<>();
  /** Whether the initial baseline has been completed (persisted to state file). */
  private static boolean baselined = false;

  private LeagueMatchTracker() {}

  /** Called once on bot startup. */
  public static void start(final JDA jdaInstance) {
    jda = jdaInstance;
    if (!LeagueConfig.isConfigured()) {
      logger.warn("League tracker: LOL_API_KEY not set - tracking disabled");
      return;
    }
    final List<TrackedSummoner> summoners = LeagueConfig.getTrackedSummoners();
    logger.info("League tracker starting - {} summoner(s), polling every {}min, channel {}",
        summoners.size(), POLL_MINUTES, LeagueConfig.getChannelId());

    loadState();
    SCHED.schedule(LeagueMatchTracker::initialize, INITIAL_DELAY_SEC, TimeUnit.SECONDS);

    // Daily cleanup of match data files older than 60 days
    SCHED.scheduleAtFixedRate(LeagueDataStore::cleanupOldFiles,
        24 * 60 * 60, 24 * 60 * 60, TimeUnit.SECONDS);
  }

  // ── initialization ─────────────────────────────────────────────────────

  private static void initialize() {
    try {
      resolvePuuids();
      if (puuidCache.isEmpty()) {
        logger.error("League tracker: could not resolve any PUUIDs - tracker will not poll");
        return;
      }
      if (!baselined) {
        populateBaseline();
        baselined = true;
        saveState();
        logger.info("League tracker: baseline completed and flagged");
      } else {
        logger.info("League tracker: baseline already done, skipping");
      }
      SCHED.scheduleAtFixedRate(LeagueMatchTracker::poll,
          POLL_MINUTES * 60, POLL_MINUTES * 60, TimeUnit.SECONDS);
      logger.info("League tracker: polling started, {} PUUID(s) resolved, {} seen IDs loaded",
          puuidCache.size(), seenMatchIds.size());
    } catch (final RuntimeException e) {
      logger.error("League tracker initialization failed", e);
    }
  }

  
  private static void resolvePuuids() {
    for (final TrackedSummoner summoner : LeagueConfig.getTrackedSummoners()) {
      final String riotId = summoner.riotId();
      if (puuidCache.containsKey(riotId)) {
        logger.info("League tracker: {} PUUID cached", riotId);
        continue;
      }
      final Optional<String> puuid = RiotApiClient.getPuuid(
          summoner.gameName(), summoner.tagLine());
      if (puuid.isPresent()) {
        puuidCache.put(riotId, puuid.get());
        logger.info("League tracker: resolved {} -> {}...", riotId,
            puuid.get().substring(0, Math.min(8, puuid.get().length())));
      } else {
        logger.warn("League tracker: failed to resolve PUUID for {}", riotId);
      }
      RiotApiClient.pause();
    }
    saveState();
  }

  /**
   * Fetches current match IDs for all tracked summoners and adds them to the
   * seen set without analyzing. Prevents old matches from being analyzed on
   * first run or when new summoners are added.
   */
  private static void populateBaseline() {
    int added = 0;
    for (final Map.Entry<String, String> entry : puuidCache.entrySet()) {
      final List<String> matchIds = RiotApiClient.getRecentMatchIds(
          entry.getValue(), MATCH_FETCH_COUNT);
      for (final String id : matchIds) {
        if (seenMatchIds.add(id)) {
          added++;
        }
      }
      RiotApiClient.pause();
    }
    if (added > 0) {
      trimSeenIds();
      saveState();
      logger.info("League tracker: baseline added {} new match ID(s)", added);
    }
  }

  // ── polling ────────────────────────────────────────────────────────────

  private static void poll() {
    try {
      // Collect new (unseen) matches across all summoners, deduped by match ID
      final Map<String, Set<String>> matchToTrackedPlayers = new HashMap<>();

      for (final Map.Entry<String, String> entry : puuidCache.entrySet()) {
        final String riotId = entry.getKey();
        final String puuid = entry.getValue();

        final List<String> matchIds = RiotApiClient.getRecentMatchIds(
            puuid, MATCH_FETCH_COUNT);
        for (final String matchId : matchIds) {
          if (!seenMatchIds.contains(matchId)) {
            matchToTrackedPlayers
                .computeIfAbsent(matchId, k -> new HashSet<>())
                .add(riotId);
          }
        }
        RiotApiClient.pause();
      }

      if (matchToTrackedPlayers.isEmpty()) {
        logger.debug("League tracker: no new matches");
        return;
      }

      logger.info("League tracker: {} new match(es) detected", matchToTrackedPlayers.size());

      for (final Map.Entry<String, Set<String>> entry : matchToTrackedPlayers.entrySet()) {
        final boolean success = processMatch(entry.getKey(), entry.getValue());
        if (success) {
          seenMatchIds.add(entry.getKey());
        } else {
          logger.warn("League tracker: match {} NOT marked as seen (will retry next cycle)",
              entry.getKey());
        }
      }

      trimSeenIds();
      saveState();
    } catch (final RuntimeException e) {
      logger.error("League tracker poll failed", e);
    }
  }

  // ── match processing ───────────────────────────────────────────────────

  /**
   * Processes a single match: fetches data, runs Claude analysis, posts to Discord.
   * @return true if analysis succeeded and was posted (match should be marked as seen),
   *         false if anything failed (match should be retried next cycle)
   */
  private static boolean processMatch(final String matchId, final Set<String> trackedRiotIds) {
    try {
      // Fetch match data
      final Optional<String> matchData = RiotApiClient.getMatchData(matchId);
      RiotApiClient.pause();
      if (matchData.isEmpty()) {
        logger.warn("League tracker: could not fetch match data for {}", matchId);
        return false;
      }

      final JsonObject matchJson = JsonParser.parseString(matchData.get()).getAsJsonObject();
      final JsonObject info = matchJson.getAsJsonObject("info");

      final String gameMode = info.has("gameMode") ? info.get("gameMode").getAsString() : "";
      if (!"CLASSIC".equals(gameMode)) {
        logger.info("League tracker: skipping non-SR match {} (mode: {})", matchId, gameMode);
        return true;      }

      // Filter: skip remakes (< 5 min) - mark as seen to skip next time
      final int duration = info.has("gameDuration") ? info.get("gameDuration").getAsInt() : 0;
      if (duration < MIN_GAME_DURATION_SEC) {
        logger.info("League tracker: skipping remake {} ({}s)", matchId, duration);
        return true;      }

      // Resolve tracked player display names from match participant data
      final List<String> trackedNames = resolveInGameNames(matchJson, trackedRiotIds);
      if (trackedNames.isEmpty()) {
        // Fallback to Riot IDs if PUUID matching failed
        trackedNames.addAll(trackedRiotIds);
      }

      // Fetch timeline
      final Optional<String> timeline = RiotApiClient.getMatchTimeline(matchId);
      RiotApiClient.pause();

      // Save full (untrimmed) match data to disk for each tracked player
      for (final String riotId : trackedRiotIds) {
        final int hash = riotId.lastIndexOf('#');
        if (hash > 0 && hash < riotId.length() - 1) {
          LeagueDataStore.saveMatchData(
              riotId.substring(0, hash), riotId.substring(hash + 1),
              matchId, matchData.get(), timeline.orElse(null));
        }
      }

      final String analysis = LeagueAnalyzer.analyze(
          matchData.get(), timeline.orElse(null), trackedNames);

      if (analysis == null || analysis.isBlank()) {
        logger.warn("League tracker: analysis returned empty for match {}", matchId);
        return false;      }

      if (analysis.contains("patrick-star") || analysis.contains("patrick-patrick-star")) {
        logger.warn("League tracker: got patrick star fallback for match {} - will retry", matchId);
        return false;
      }

      postToChannel(analysis);
      logger.info("League tracker: posted analysis for match {}", matchId);
      return true;
    } catch (final RuntimeException e) {
      logger.error("League tracker: error processing match {}", matchId, e);
      return false;
    }
  }

  /**
   * Finds tracked players in the match by PUUID and returns their display names
   * in "Name (Champion)" format.
   */
  private static List<String> resolveInGameNames(final JsonObject matchJson,
      final Set<String> trackedRiotIds) {
    // Build set of tracked PUUIDs
    final Set<String> trackedPuuids = new HashSet<>();
    for (final String riotId : trackedRiotIds) {
      final String puuid = puuidCache.get(riotId);
      if (puuid != null) {
        trackedPuuids.add(puuid);
      }
    }

    final List<String> names = new ArrayList<>();
    final JsonArray participants = matchJson.getAsJsonObject("info")
        .getAsJsonArray("participants");

    for (int i = 0; i < participants.size(); i++) {
      final JsonObject p = participants.get(i).getAsJsonObject();
      final String puuid = p.has("puuid") ? p.get("puuid").getAsString() : "";

      if (trackedPuuids.contains(puuid)) {
        final String gameName = p.has("riotIdGameName")
            ? p.get("riotIdGameName").getAsString() : "Unknown";
        final String champion = p.has("championName")
            ? p.get("championName").getAsString() : "Unknown";
        names.add(gameName + " (" + champion + ")");
      }
    }
    return names;
  }

  private static void postToChannel(final String analysis) {
    if (jda == null) {
      return;
    }
    final TextChannel channel = jda.getTextChannelById(LeagueConfig.getChannelId());
    if (channel == null) {
      logger.warn("League tracker: channel {} not found", LeagueConfig.getChannelId());
      return;
    }
    final String message = analysis.length() > 2000
        ? analysis.substring(0, 1997) + "..." : analysis;
    channel.sendMessage(message).queue(
        null,
        err -> logger.warn("League tracker: failed to post analysis: {}", err.getMessage()));
  }

  // ── state persistence ──────────────────────────────────────────────────

  private static void loadState() {
    try {
      if (Files.exists(STATE_FILE)) {
        final JsonObject state = JsonParser.parseString(
            Files.readString(STATE_FILE)).getAsJsonObject();

        if (state.has("seenMatchIds")) {
          final JsonArray arr = state.getAsJsonArray("seenMatchIds");
          arr.forEach(e -> seenMatchIds.add(e.getAsString()));
        }
        if (state.has("puuidCache")) {
          final JsonObject cache = state.getAsJsonObject("puuidCache");
          cache.entrySet().forEach(e ->
              puuidCache.put(e.getKey(), e.getValue().getAsString()));
        }
        if (state.has("baselined")) {
          baselined = state.get("baselined").getAsBoolean();
        }
        logger.info("League tracker: loaded state - {} seen IDs, {} cached PUUIDs",
            seenMatchIds.size(), puuidCache.size());
      }
    } catch (final IOException | RuntimeException e) {
      logger.warn("League tracker: could not load state", e);
    }
  }

  private static void saveState() {
    try {
      Files.createDirectories(STATE_FILE.getParent());
      final JsonObject state = new JsonObject();
      final JsonArray ids = new JsonArray();
      seenMatchIds.forEach(ids::add);
      state.add("seenMatchIds", ids);
      final JsonObject cache = new JsonObject();
      puuidCache.forEach(cache::addProperty);
      state.add("puuidCache", cache);
      state.addProperty("baselined", baselined);
      Files.writeString(STATE_FILE, GSON.toJson(state), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("League tracker: failed to save state", e);
    }
  }

  /** Keeps the seen set bounded to avoid unbounded growth. */
  private static void trimSeenIds() {
    while (seenMatchIds.size() > MAX_SEEN_IDS) {
      final var iterator = seenMatchIds.iterator();
      if (iterator.hasNext()) {
        iterator.next();
        iterator.remove();
      }
    }
  }
}
