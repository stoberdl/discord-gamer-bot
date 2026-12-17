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
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LeagueMatchTracker {
  private static final Logger logger = LoggerFactory.getLogger(LeagueMatchTracker.class);

  private static final long POLL_MINUTES = 5;
  private static final long INITIAL_DELAY_SEC = 30;
  private static final int MATCH_FETCH_COUNT = 5;
  private static final int MAX_SEEN_IDS = 200;
  private static final int MIN_GAME_DURATION_SEC = 300; // skip remakes (< 5 min)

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
  /**
   * Persistent per-PUUID absolute-LP snapshot (rung*100 + LP) for tracked players, used to
   * compute LP gained/lost per ranked-solo match. Survives restarts via the state file.
   */
  private static final Map<String, Integer> rankSnapshots = new HashMap<>();

  /** ⚔️ - reacting with this on a posted analysis triggers the build + skills deep dive. */
  public static final String BUILD_EMOJI = "⚔️";
  private static final int MAX_PENDING_BUILDS = 50;
  /** Analysis messageId -> match that can still get a ⚔️ build analysis. Persisted. */
  private static final Map<String, PendingBuild> pendingBuilds =
      new java.util.LinkedHashMap<>();
  /** Message IDs whose build analysis is currently running (double-click guard). */
  private static final Set<String> buildInFlight = ConcurrentHashMap.newKeySet();

  private record PendingBuild(String matchId, Set<String> riotIds) {}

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

  /**
   * Resolves Riot IDs to PUUIDs, using cached values where available.
   *
   * <p>Logs one summary line, not one per summoner: a cache hit is the normal case for
   * every tracked player on every boot, so seven "PUUID cached" lines said nothing the
   * following "N PUUID(s) resolved" line did not. Newly resolved ids and outright
   * failures are still named individually - those are the ones you would act on.
   */
  private static void resolvePuuids() {
    int cached = 0;
    final List<String> resolved = new ArrayList<>();
    final List<String> failed = new ArrayList<>();
    for (final TrackedSummoner summoner : LeagueConfig.getTrackedSummoners()) {
      final String riotId = summoner.riotId();
      if (puuidCache.containsKey(riotId)) {
        cached++;
        continue;
      }
      final Optional<String> puuid = RiotApiClient.getPuuid(
          summoner.gameName(), summoner.tagLine());
      if (puuid.isPresent()) {
        puuidCache.put(riotId, puuid.get());
        resolved.add(riotId);
      } else {
        failed.add(riotId);
      }
      RiotApiClient.pause();
    }
    if (resolved.isEmpty() && failed.isEmpty()) {
      logger.info("League tracker: {} PUUID(s) from cache", cached);
    } else {
      logger.info("League tracker: PUUIDs - {} cached, {} newly resolved{}",
          cached, resolved.size(), resolved.isEmpty() ? "" : " " + resolved);
    }
    if (!failed.isEmpty()) {
      logger.warn("League tracker: failed to resolve PUUID for {}", failed);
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
      logger.info("League tracker: processing match {} (tracked: {})", matchId, trackedRiotIds);

      // Fetch match data
      logger.debug("League tracker: fetching match data for {}", matchId);
      final Optional<String> matchData = RiotApiClient.getMatchData(matchId);
      RiotApiClient.pause();
      if (matchData.isEmpty()) {
        logger.warn("League tracker: could not fetch match data for {}", matchId);
        return false;
      }
      logger.debug("League tracker: fetched match data for {} ({} chars)",
          matchId, matchData.get().length());

      final JsonObject matchJson = JsonParser.parseString(matchData.get()).getAsJsonObject();
      final JsonObject info = matchJson.getAsJsonObject("info");

      // Filter: skip ARAM only - every other mode gets summarized. Mark as seen to skip next time.
      final String gameMode = info.has("gameMode") ? info.get("gameMode").getAsString() : "";
      if ("ARAM".equals(gameMode)) {
        logger.info("League tracker: skipping ARAM match {}", matchId);
        return true; // not retryable, mark as seen
      }

      final int queueId = info.has("queueId") ? info.get("queueId").getAsInt() : 0;
      final String gameType = info.has("gameType") ? info.get("gameType").getAsString() : "";
      if (isBotGame(queueId, gameType)) {
        logger.info("League tracker: skipping bot/AI match {} (queue {})", matchId, queueId);
        return true; // not retryable, mark as seen
      }

      // Filter: skip remakes (< 5 min) - mark as seen to skip next time
      final int duration = info.has("gameDuration") ? info.get("gameDuration").getAsInt() : 0;
      if (duration < MIN_GAME_DURATION_SEC) {
        logger.info("League tracker: skipping remake {} ({}s)", matchId, duration);
        return true; // not retryable, mark as seen
      }

      // Resolve tracked player display names from match participant data
      logger.debug("League tracker: resolving in-game names for match {}", matchId);
      final List<String> trackedNames = resolveInGameNames(matchJson, trackedRiotIds);
      if (trackedNames.isEmpty()) {
        // Fallback to Riot IDs if PUUID matching failed
        logger.debug("League tracker: name resolution empty for {}, falling back to Riot IDs",
            matchId);
        trackedNames.addAll(trackedRiotIds);
      }
      logger.info("League tracker: match {} tracked players: {}", matchId, trackedNames);

      // Fetch timeline
      logger.debug("League tracker: fetching timeline for {}", matchId);
      final Optional<String> timeline = RiotApiClient.getMatchTimeline(matchId);
      RiotApiClient.pause();
      logger.debug("League tracker: timeline for {} {}", matchId,
          timeline.isPresent() ? "fetched (" + timeline.get().length() + " chars)" : "unavailable");

      // Save full (untrimmed) match data to disk for each tracked player
      logger.debug("League tracker: saving match data to disk for {}", matchId);
      for (final String riotId : trackedRiotIds) {
        final int hash = riotId.lastIndexOf('#');
        if (hash > 0 && hash < riotId.length() - 1) {
          LeagueDataStore.saveMatchData(
              riotId.substring(0, hash), riotId.substring(hash + 1),
              matchId, matchData.get(), timeline.orElse(null));
        }
      }

      final boolean scoreOnly = isScoreOnly(gameMode);
      if (scoreOnly) {
        logger.info("League tracker: {} is {}, score card only (no coaching)", matchId, gameMode);
      } else {
        logger.info("League tracker: starting analysis for match {}", matchId);
      }
      final String analysis = scoreOnly ? MatchCard.scoreOnlyAnalysis(trackedNames)
          : LeagueAnalyzer.analyze(matchData.get(), timeline.orElse(null), trackedNames);

      if (analysis == null || analysis.isBlank()) {
        logger.warn("League tracker: analysis returned empty for match {}", matchId);
        return false; // Claude failed, retry next cycle
      }

      // Check for the fallback gif (Claude CLI failure indicator)
      if (com.projects.ai.FallbackGif.isFallback(analysis)) {
        logger.warn("League tracker: got usage fallback for match {} - will retry", matchId);
        return false;
      }

      // Persona emoji (":doakes_stare:") only render as real <:name:id> tags.
      final String resolved = com.projects.ai.PersonaEmojis.resolve(analysis);
      logger.debug("League tracker: collecting ranks for match {}", matchId);
      final RankInfo ranks = collectRanks(matchJson, trackedRiotIds);
      ImpactScoreLog.record(matchData.get(), timeline.orElse(null),
          MatchCard.parse(resolved).adjust(), ranks.byPuuid().keySet());
      final List<net.dv8tion.jda.api.entities.MessageEmbed> card = MatchCard.build(
          matchData.get(), timeline.orElse(null), resolved, ranks.byPuuid(), ranks.lobbyAvg());
      final byte[] gif = card.isEmpty() ? null : MatchImage.render(matchData.get(),
          timeline.orElse(null), resolved, ranks.byPuuid(), ranks.lobbyAvg());
      if (gif != null) {
        logger.info("League tracker: posting image card ({} KB) for match {}",
            gif.length / 1024, matchId);
        postImage(gif, card, matchId, trackedRiotIds);
      } else if (!card.isEmpty()) {
        logger.debug("League tracker: posting card ({} embed(s)) for match {}", card.size(),
            matchId);
        postCard(card, matchId, trackedRiotIds);
      } else {
        // Untagged output: old text post, dpm.lol-style impact score on the coaching headers
        logger.warn("League tracker: analysis for {} didn't parse into a card, posting text",
            matchId);
        final String body = ImpactScore.decorate(
            resolved, matchData.get(), timeline.orElse(null), trackedNames);
        final String title = buildTitle(matchId, matchJson, ranks);
        postToChannel(title != null ? title + "\n\n" + body : body,
            trackedRiotIds.size(), matchId, trackedRiotIds);
      }
      logger.info("League tracker: posted analysis for match {}", matchId);
      return true;
    } catch (final RuntimeException e) {
      logger.error("League tracker: error processing match {}", matchId, e);
      return false;
    }
  }

  /** Modes that get the score card without the Opus coaching pass. */
  static boolean isScoreOnly(final String gameMode) {
    return "SWIFTPLAY".equals(gameMode);
  }

  /** Bot / co-op vs AI queue IDs (legacy + current 870/880/890). */
  private static final Set<Integer> BOT_QUEUE_IDS =
      Set.of(800, 810, 820, 830, 840, 850, 860, 870, 880, 890);

  /** True for bot / co-op vs AI / tutorial games, which should not be analyzed or logged. */
  static boolean isBotGame(final int queueId, final String gameType) {
    return BOT_QUEUE_IDS.contains(queueId) || "TUTORIAL_GAME".equals(gameType);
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

  // ── summary title ────────────────────────────────────────────────────────

  private static final ZoneId EASTERN = ZoneId.of("America/New_York");
  private static final DateTimeFormatter WHEN_FMT =
      DateTimeFormatter.ofPattern("MMM d, h:mma z").withZone(EASTERN);

  /** Short-lived per-PUUID rank cache so a night of games doesn't re-fetch every lobby. */
  private record CachedRank(LeagueRank.Rank rank, long fetchedAt) {}

  private static final Map<String, CachedRank> RANK_CACHE = new ConcurrentHashMap<>();
  private static final long RANK_TTL_MS = 2 * 60 * 60 * 1000L; // 2h

  /** Tracked players' rank/LP keyed by PUUID, plus the lobby's average rank (null if unknown). */
  record RankInfo(Map<String, MatchCard.Tracked> byPuuid, String lobbyAvg) {}

  /**
   * Looks up every participant's solo rank (cached; tracked players fresh so back-to-back
   * games show accurate LP deltas) and records the tracked players' rank + LP change. Every
   * tracked participant is in the map even when a lookup fails.
   */
  private static RankInfo collectRanks(final JsonObject matchJson,
      final Set<String> trackedRiotIds) {
    final Map<String, MatchCard.Tracked> byPuuid = new java.util.LinkedHashMap<>();
    final Set<String> trackedPuuids = new HashSet<>();
    for (final String riotId : trackedRiotIds) {
      final String p = puuidCache.get(riotId);
      if (p != null) {
        trackedPuuids.add(p);
      }
    }
    try {
      final JsonObject info = matchJson.getAsJsonObject("info");
      // LP delta only makes sense for ranked solo (420); a normal game never moves solo rank.
      final boolean rankedSolo = info.has("queueId") && info.get("queueId").getAsInt() == 420;
      final JsonArray participants = info.getAsJsonArray("participants");
      for (int i = 0; i < participants.size(); i++) {
        final JsonObject p = participants.get(i).getAsJsonObject();
        final String puuid = p.has("puuid") ? p.get("puuid").getAsString() : "";
        if (trackedPuuids.contains(puuid)) {
          byPuuid.put(puuid, new MatchCard.Tracked("Unranked", ""));
        }
      }
      final List<Integer> allRungs = new ArrayList<>();
      for (int i = 0; i < participants.size(); i++) {
        final JsonObject p = participants.get(i).getAsJsonObject();
        final String puuid = p.has("puuid") ? p.get("puuid").getAsString() : "";
        if (puuid.isEmpty()) {
          continue;
        }
        final boolean tracked = trackedPuuids.contains(puuid);
        final Optional<LeagueRank.Rank> rank = tracked ? lookupRankFresh(puuid) : lookupRank(puuid);
        rank.ifPresent(r -> allRungs.add(r.rung()));
        if (tracked) {
          byPuuid.put(puuid, new MatchCard.Tracked(
              rank.map(LeagueRank.Rank::withLp).orElse("Unranked"),
              rankedSolo ? lpDelta(puuid, rank.orElse(null)) : ""));
        }
      }
      return new RankInfo(byPuuid, LeagueRank.averageRank(allRungs));
    } catch (final RuntimeException e) {
      logger.warn("League tracker: rank lookup failed", e);
      return new RankInfo(byPuuid, null);
    }
  }

  /**
   * Text-fallback title: match type, time, each tracked player with their champion and solo
   * rank, and the lobby's average rank - separated by bars. Returns null on failure so the
   * analysis still posts without a title.
   */
  private static String buildTitle(final String matchId, final JsonObject matchJson,
      final RankInfo ranks) {
    try {
      final JsonObject info = matchJson.getAsJsonObject("info");
      final JsonArray participants = info.getAsJsonArray("participants");
      final List<String> trackedParts = new ArrayList<>();
      for (int i = 0; i < participants.size(); i++) {
        final JsonObject p = participants.get(i).getAsJsonObject();
        final String puuid = p.has("puuid") ? p.get("puuid").getAsString() : "";
        final MatchCard.Tracked t = ranks.byPuuid().get(puuid);
        if (t == null) {
          continue;
        }
        final String name = p.has("riotIdGameName")
            ? p.get("riotIdGameName").getAsString() : "Unknown";
        final String champ = p.has("championName")
            ? p.get("championName").getAsString() : "?";
        final boolean win = p.has("win") && p.get("win").getAsBoolean();
        trackedParts.add("**" + name + "** " + champ + " · " + t.rank()
            + " · " + (win ? "W" : "L") + t.lp());
      }
      final String lobby = ranks.lobbyAvg() != null ? ranks.lobbyAvg() : "?";

      final int queueId = info.has("queueId") ? info.get("queueId").getAsInt() : 0;
      final String gameMode = info.has("gameMode") ? info.get("gameMode").getAsString() : "";
      final int dur = info.has("gameDuration") ? info.get("gameDuration").getAsInt() : 0;
      final long epochMs = info.has("gameEndTimestamp") ? info.get("gameEndTimestamp").getAsLong()
          : info.has("gameCreation") ? info.get("gameCreation").getAsLong() : 0L;

      final StringBuilder sb = new StringBuilder("## ").append(queueName(queueId, gameMode));
      sb.append('\n');
      if (!trackedParts.isEmpty()) {
        sb.append(String.join("  |  ", trackedParts));
        sb.append("  |  Lobby Avg: ").append(lobby);
      } else {
        sb.append("Lobby Avg: ").append(lobby);
      }
      sb.append("\n-# ");
      if (dur > 0) {
        sb.append(dur / 60).append(':').append(String.format("%02d", dur % 60)).append(" · ");
      }
      sb.append(epochMs > 0 ? WHEN_FMT.format(Instant.ofEpochMilli(epochMs)) : "");
      if (matchId != null && !matchId.isEmpty()) {
        sb.append(" · Match ").append(matchId);
      }
      return sb.toString();
    } catch (final RuntimeException e) {
      logger.warn("League tracker: failed to build title", e);
      return null;
    }
  }

  /** Looks up a player's solo rank by PUUID, caching the result for {@link #RANK_TTL_MS}. */
  private static Optional<LeagueRank.Rank> lookupRank(final String puuid) {
    final CachedRank cached = RANK_CACHE.get(puuid);
    if (cached != null && System.currentTimeMillis() - cached.fetchedAt() < RANK_TTL_MS) {
      return Optional.ofNullable(cached.rank());
    }
    return lookupRankFresh(puuid);
  }

  /** Always fetches a player's solo rank (bypassing the TTL) and refreshes the cache. */
  private static Optional<LeagueRank.Rank> lookupRankFresh(final String puuid) {
    final Optional<String> json = RiotApiClient.getLeagueEntriesByPuuid(puuid);
    RiotApiClient.pause();
    final LeagueRank.Rank rank = json.flatMap(LeagueRank::parseSolo).orElse(null);
    RANK_CACHE.put(puuid, new CachedRank(rank, System.currentTimeMillis()));
    return Optional.ofNullable(rank);
  }

  /**
   * Returns the LP change string (e.g. " +18 LP") for a tracked player by diffing the current
   * rank against the persisted snapshot, then updates the snapshot to the current value.
   * Returns "" when there is no prior snapshot or the player is unranked.
   */
  private static String lpDelta(final String puuid, final LeagueRank.Rank current) {
    if (current == null) {
      return "";
    }
    final int cur = current.rung() * 100 + current.leaguePoints();
    final Integer prev = rankSnapshots.put(puuid, cur);
    if (prev == null) {
      return "";
    }
    final int delta = cur - prev;
    return " " + (delta >= 0 ? "+" : "-") + Math.abs(delta) + " LP";
  }

  /** Maps a queueId to a readable label, falling back to the title-cased game mode. */
  static String queueName(final int queueId, final String gameMode) {
    return switch (queueId) {
      case 420 -> "Ranked Solo/Duo";
      case 440 -> "Ranked Flex";
      case 400 -> "Normal Draft";
      case 430 -> "Normal Blind";
      case 490 -> "Quickplay";
      case 700 -> "Clash";
      case 710 -> "Ranked 5v5";
      case 1700 -> "Arena";
      case 900, 1900 -> "URF";
      case 0, 3100 -> "Custom"; // match-v5 reports customs as 0, spectator as 3100
      default -> {
        if (gameMode == null || gameMode.isEmpty()) {
          yield "Summoner's Rift";
        }
        yield gameMode.charAt(0) + gameMode.substring(1).toLowerCase();
      }
    };
  }

  /** Delay between successive Discord sends to avoid hitting rate limits. */
  private static final long POST_DELAY_MS = 1200;

  /**
   * Posts the match card, one embed per message; the last one gets the ⚔️ reaction and is
   * remembered for the on-demand build analysis.
   */
  private static void postCard(final List<net.dv8tion.jda.api.entities.MessageEmbed> embeds,
      final String matchId, final Set<String> trackedRiotIds) {
    if (jda == null) {
      return;
    }
    final TextChannel channel = jda.getTextChannelById(LeagueConfig.getChannelId());
    if (channel == null) {
      logger.warn("League tracker: channel {} not found", LeagueConfig.getChannelId());
      return;
    }
    logger.info("League tracker: posting card for match {} as {} embed message(s)",
        matchId, embeds.size());
    for (int i = 0; i < embeds.size(); i++) {
      if (i > 0) {
        try {
          Thread.sleep(POST_DELAY_MS);
        } catch (final InterruptedException ie) {
          Thread.currentThread().interrupt();
          return;
        }
      }
      final boolean last = i == embeds.size() - 1;
      channel.sendMessageEmbeds(embeds.get(i)).queue(
          sent -> {
            if (last && matchId != null) {
              registerPendingBuild(sent.getId(), matchId, trackedRiotIds);
            }
          },
          err -> logger.warn("League tracker: failed to post card: {}", err.getMessage()));
    }
  }

  /**
   * Posts the image card as one GIF attachment and arms ⚔️ on it. If Discord rejects the upload
   * the embed card goes out instead.
   */
  private static void postImage(final byte[] gif,
      final List<net.dv8tion.jda.api.entities.MessageEmbed> fallback, final String matchId,
      final Set<String> trackedRiotIds) {
    if (jda == null) {
      return;
    }
    final TextChannel channel = jda.getTextChannelById(LeagueConfig.getChannelId());
    if (channel == null) {
      logger.warn("League tracker: channel {} not found", LeagueConfig.getChannelId());
      return;
    }
    channel.sendFiles(net.dv8tion.jda.api.utils.FileUpload.fromData(gif,
        "match-" + matchId + ".gif")).queue(
        sent -> {
          registerPendingBuild(sent.getId(), matchId, trackedRiotIds);
        },
        err -> {
          logger.warn("League tracker: image card upload failed ({}), posting embeds",
              err.getMessage());
          postCard(fallback, matchId, trackedRiotIds);
        });
  }

  private static void postToChannel(final String analysis, final int trackedCount,
      final String matchId, final Set<String> trackedRiotIds) {
    if (jda == null) {
      return;
    }
    final TextChannel channel = jda.getTextChannelById(LeagueConfig.getChannelId());
    if (channel == null) {
      logger.warn("League tracker: channel {} not found", LeagueConfig.getChannelId());
      return;
    }
    // The build/skills deep dive runs on demand: the last message gets a ⚔️ reaction
    // and a footer hint, and the messageId -> matchId mapping is remembered.
    final String text = analysis;
    // No programmatic trimming: the 2000-char limit is enforced in the Claude prompt instead.
    // Split into Discord's 2000-char messages, pacing sends to dodge rate limits.
    final List<String> chunks = splitForDiscord(text, 2000);
    logger.info(
        "League tracker: posting analysis ({} chars, {} tracked player(s)) as {} Discord message(s)",
        analysis.length(), trackedCount, chunks.size());
    for (int i = 0; i < chunks.size(); i++) {
      if (i > 0) {
        try {
          Thread.sleep(POST_DELAY_MS);
        } catch (final InterruptedException ie) {
          Thread.currentThread().interrupt();
          return;
        }
      }
      final boolean last = i == chunks.size() - 1;
      channel.sendMessage(chunks.get(i)).queue(
          sent -> {
            if (last && matchId != null) {
              registerPendingBuild(sent.getId(), matchId, trackedRiotIds);
            }
          },
          err -> logger.warn("League tracker: failed to post analysis: {}", err.getMessage()));
    }
  }

  // ── on-demand build analysis (⚔️ reaction) ─────────────────────────────

  private static synchronized void registerPendingBuild(final String messageId,
      final String matchId, final Set<String> trackedRiotIds) {
    pendingBuilds.put(messageId, new PendingBuild(matchId, new HashSet<>(trackedRiotIds)));
    while (pendingBuilds.size() > MAX_PENDING_BUILDS) {
      final var it = pendingBuilds.keySet().iterator();
      it.next();
      it.remove();
    }
    saveState();
    logger.info("League tracker: ⚔️ armed on message {} for match {}", messageId, matchId);
  }

  /**
   * Handles a ⚔️ reaction on one of the tracker's analysis messages: reloads the match
   * (from disk, else re-fetches from the Riot API) and posts the build + skills analysis.
   * The mapping is consumed on success, so the deep dive runs once per match.
   *
   * @return true if the message was a pending analysis message (reaction handled)
   */
  public static boolean handleBuildReaction(final String messageId,
      final MessageChannel channel, final String userName) {
    final PendingBuild pending;
    synchronized (LeagueMatchTracker.class) {
      pending = pendingBuilds.get(messageId);
    }
    if (pending == null) {
      return false;
    }
    if (!buildInFlight.add(messageId)) {
      logger.debug("League tracker: build analysis already running for message {}", messageId);
      return true;
    }
    logger.info("League tracker: {} triggered ⚔️ build analysis for match {} (message {})",
        userName, pending.matchId(), messageId);

    Thread.startVirtualThread(() -> {
      final var typingStop = new java.util.concurrent.atomic.AtomicBoolean(false);
      Thread.startVirtualThread(() -> {
        while (!typingStop.get()) {
          channel.sendTyping().queue();
          try {
            Thread.sleep(8000);
          } catch (final InterruptedException e) {
            break;
          }
        }
      });
      try {
        String matchData = null;
        String timeline = null;
        final Optional<JsonObject> saved = LeagueDataStore.loadMatchData(pending.matchId());
        if (saved.isPresent()) {
          matchData = saved.get().get("matchData").toString();
          timeline = saved.get().has("timeline") ? saved.get().get("timeline").toString() : null;
          logger.debug("League tracker: loaded match {} from disk for build analysis",
              pending.matchId());
        } else {
          logger.info("League tracker: match {} not on disk, re-fetching for build analysis",
              pending.matchId());
          matchData = RiotApiClient.getMatchData(pending.matchId()).orElse(null);
          RiotApiClient.pause();
          timeline = RiotApiClient.getMatchTimeline(pending.matchId()).orElse(null);
        }
        if (matchData == null) {
          channel.sendMessage("couldn't pull that match back up, riot api is being a flair")
              .queue();
          return;
        }

        final JsonObject matchJson = JsonParser.parseString(matchData).getAsJsonObject();
        final List<String> names = resolveInGameNames(matchJson, pending.riotIds());
        if (names.isEmpty()) {
          names.addAll(pending.riotIds());
        }

        final String analysis = LeagueAnalyzer.analyzeBuild(matchData, timeline, names);
        if (analysis == null || analysis.isBlank()
            || com.projects.ai.FallbackGif.isFallback(analysis)) {
          // Keep the mapping so the reaction can be retried.
          channel.sendMessage("build analysis stuff itself, hit the ⚔️ again to retry").queue();
          return;
        }
        synchronized (LeagueMatchTracker.class) {
          pendingBuilds.remove(messageId);
          saveState();
        }
        final List<String> chunks = splitForDiscord(analysis, 2000);
        for (int i = 0; i < chunks.size(); i++) {
          if (i > 0) {
            try {
              Thread.sleep(POST_DELAY_MS);
            } catch (final InterruptedException ie) {
              Thread.currentThread().interrupt();
              return;
            }
          }
          final var action = channel.sendMessage(chunks.get(i));
          if (i == 0) {
            action.setMessageReference(messageId).mentionRepliedUser(false);
          }
          action.queue(null, err ->
              logger.warn("League tracker: failed to post build analysis: {}",
                  err.getMessage()));
        }
        logger.info("League tracker: posted build analysis for match {}", pending.matchId());
      } catch (final RuntimeException e) {
        logger.error("League tracker: build analysis failed for match {}", pending.matchId(), e);
      } finally {
        typingStop.set(true);
        buildInFlight.remove(messageId);
      }
    });
    return true;
  }

  /**
   * Splits text into Discord-sendable chunks no longer than {@code limit} chars,
   * preferring to break on paragraph then line boundaries to keep markdown intact.
   */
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
        if (state.has("rankSnapshots")) {
          final JsonObject snaps = state.getAsJsonObject("rankSnapshots");
          snaps.entrySet().forEach(e ->
              rankSnapshots.put(e.getKey(), e.getValue().getAsInt()));
        }
        if (state.has("pendingBuilds")) {
          final JsonObject pb = state.getAsJsonObject("pendingBuilds");
          pb.entrySet().forEach(e -> {
            final JsonObject o = e.getValue().getAsJsonObject();
            final Set<String> riotIds = new HashSet<>();
            if (o.has("riotIds")) {
              o.getAsJsonArray("riotIds").forEach(id -> riotIds.add(id.getAsString()));
            }
            pendingBuilds.put(e.getKey(),
                new PendingBuild(o.get("matchId").getAsString(), riotIds));
          });
        }
        logger.info("League tracker: loaded state - {} seen IDs, {} cached PUUIDs, "
                + "{} pending build reaction(s)",
            seenMatchIds.size(), puuidCache.size(), pendingBuilds.size());
      }
    } catch (final IOException | RuntimeException e) {
      logger.warn("League tracker: could not load state", e);
    }
  }

  private static synchronized void saveState() {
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
      final JsonObject snaps = new JsonObject();
      rankSnapshots.forEach(snaps::addProperty);
      state.add("rankSnapshots", snaps);
      final JsonObject pb = new JsonObject();
      pendingBuilds.forEach((msgId, pending) -> {
        final JsonObject o = new JsonObject();
        o.addProperty("matchId", pending.matchId());
        final JsonArray riotIds = new JsonArray();
        pending.riotIds().forEach(riotIds::add);
        o.add("riotIds", riotIds);
        pb.add(msgId, o);
      });
      state.add("pendingBuilds", pb);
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
