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
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Persists full Riot API match data and summoner profiles to disk.
 * Files are organized by summoner and match, and auto-cleaned after 30 days.
 *
 * <p>Structure:
 * <pre>
 *   logs/league/{gameName}_{tagLine}/
 *     profile.json                         (summoner + ranked stats)
 *     matches/
 *       {YYYY-MM-DD}_{matchId}.json        (full match data + timeline)
 * </pre>
 *
 * <p>Claude reads these files via Read/Glob tools when answering League questions.
 */
public final class LeagueDataStore {
  private static final Logger logger = LoggerFactory.getLogger(LeagueDataStore.class);

  private static final Path BASE_DIR =
      Paths.get(AppPaths.PROJECT_DIR, "logs/league");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
  private static final int CLEANUP_DAYS = 30;
  private static final int RECENT_MATCH_COUNT = 10;

  private LeagueDataStore() {}

  /** Returns the base directory path for League data files. */
  public static String getBasePath() {
    return BASE_DIR.toString();
  }

  // ── profile ────────────────────────────────────────────────────────────

  /**
   * Fetches summoner profile + ranked stats from the Riot API and saves to profile.json.
   * Returns true on success.
   */
  public static boolean fetchAndSaveProfile(final String gameName, final String tagLine) {
    try {
      // 1. Resolve PUUID
      final Optional<String> puuidOpt = RiotApiClient.getPuuid(gameName, tagLine);
      if (puuidOpt.isEmpty()) {
        logger.warn("[LEAGUE-DS] Could not resolve PUUID for {}#{}", gameName, tagLine);
        return false;
      }
      final String puuid = puuidOpt.get();
      RiotApiClient.pause();

      // 2. Fetch summoner data (level, icon)
      final Optional<String> summonerOpt = RiotApiClient.getSummonerByPuuid(puuid);
      RiotApiClient.pause();

      // 3. Fetch ranked entries
      String summonerId = null;
      JsonObject profile = new JsonObject();
      profile.addProperty("riotId", gameName + "#" + tagLine);
      profile.addProperty("puuid", puuid);
      profile.addProperty("fetchedAt", Instant.now().toString());

      if (summonerOpt.isPresent()) {
        final JsonObject summoner = JsonParser.parseString(summonerOpt.get()).getAsJsonObject();
        summonerId = summoner.has("id") ? summoner.get("id").getAsString() : null;
        if (summoner.has("summonerLevel")) {
          profile.addProperty("summonerLevel", summoner.get("summonerLevel").getAsLong());
        }
        if (summoner.has("profileIconId")) {
          profile.addProperty("profileIconId", summoner.get("profileIconId").getAsInt());
        }
      }

      if (summonerId != null) {
        final Optional<String> leagueOpt = RiotApiClient.getLeagueEntries(summonerId);
        RiotApiClient.pause();
        if (leagueOpt.isPresent()) {
          final JsonArray entries = JsonParser.parseString(leagueOpt.get()).getAsJsonArray();
          profile.add("rankedEntries", entries);
        }
      }

      // 4. Save
      final Path dir = summonerDir(gameName, tagLine);
      Files.createDirectories(dir);
      Files.writeString(dir.resolve("profile.json"), GSON.toJson(profile), StandardCharsets.UTF_8);
      logger.info("[LEAGUE-DS] Saved profile for {}#{}", gameName, tagLine);
      return true;
    } catch (final IOException | RuntimeException e) {
      logger.error("[LEAGUE-DS] Failed to save profile for {}#{}", gameName, tagLine, e);
      return false;
    }
  }

  // ── match data ─────────────────────────────────────────────────────────

  /**
   * Saves full match data (and optional timeline) to disk.
   * The match JSON is stored UNTRIMMED - all fields preserved.
   *
   * @param gameName  Riot game name for directory organization
   * @param tagLine   Riot tag line
   * @param matchId   e.g. "NA1_1234567890"
   * @param matchJson full match data JSON from Riot API
   * @param timelineJson full timeline JSON (nullable)
   */
  public static void saveMatchData(final String gameName, final String tagLine,
      final String matchId, final String matchJson, final String timelineJson) {
    try {
      final Path matchDir = summonerDir(gameName, tagLine).resolve("matches");
      Files.createDirectories(matchDir);

      // Extract game date from match data for filename
      String dateStr = LocalDate.now().format(DATE_FMT);
      try {
        final JsonObject root = JsonParser.parseString(matchJson).getAsJsonObject();
        final JsonObject info = root.getAsJsonObject("info");
        if (info.has("gameCreation")) {
          final long epochMs = info.get("gameCreation").getAsLong();
          dateStr = Instant.ofEpochMilli(epochMs)
              .atZone(ZoneId.of("America/New_York"))
              .toLocalDate().format(DATE_FMT);
        }
      } catch (final RuntimeException e) {
        logger.debug("League store: no usable gameCreation, using fallback date: {}", e.toString());
      }

      // Build combined JSON with match data + timeline
      final JsonObject combined = new JsonObject();
      combined.add("matchData", JsonParser.parseString(matchJson));
      if (timelineJson != null && !timelineJson.isBlank()) {
        combined.add("timeline", JsonParser.parseString(timelineJson));
      }

      final String filename = dateStr + "_" + matchId + ".json";
      Files.writeString(matchDir.resolve(filename), GSON.toJson(combined), StandardCharsets.UTF_8);
      logger.info("[LEAGUE-DS] Saved match {} for {}#{}", matchId, gameName, tagLine);
    } catch (final IOException | RuntimeException e) {
      logger.error("[LEAGUE-DS] Failed to save match {} for {}#{}", matchId, gameName, tagLine, e);
    }
  }

  /**
   * Checks if a match file already exists for this summoner and match ID.
   */
  public static boolean matchExists(final String gameName, final String tagLine,
      final String matchId) {
    try {
      final Path matchDir = summonerDir(gameName, tagLine).resolve("matches");
      if (!Files.exists(matchDir)) return false;
      try (Stream<Path> files = Files.list(matchDir)) {
        return files.anyMatch(f -> f.getFileName().toString().contains(matchId));
      }
    } catch (final IOException e) {
      logger.warn("League store: could not list matches for {}#{}: {}", gameName, tagLine, e.toString());
      return false;
    }
  }

  /**
   * Loads a previously saved match by ID from any tracked summoner's directory.
   * Returns the combined JSON object ({@code matchData} + optional {@code timeline}),
   * or empty if no saved file contains this match.
   */
  public static Optional<JsonObject> loadMatchData(final String matchId) {
    try {
      if (!Files.exists(BASE_DIR)) {
        return Optional.empty();
      }
      try (Stream<Path> summonerDirs = Files.list(BASE_DIR)) {
        for (final Path dir : summonerDirs.toList()) {
          final Path matchDir = dir.resolve("matches");
          if (!Files.isDirectory(matchDir)) {
            continue;
          }
          try (Stream<Path> files = Files.list(matchDir)) {
            final Optional<Path> hit = files
                .filter(f -> f.getFileName().toString().contains(matchId))
                .findFirst();
            if (hit.isPresent()) {
              return Optional.of(JsonParser.parseString(
                  Files.readString(hit.get(), StandardCharsets.UTF_8)).getAsJsonObject());
            }
          }
        }
      }
      return Optional.empty();
    } catch (final IOException | RuntimeException e) {
      logger.warn("[LEAGUE-DS] Failed to load match {}", matchId, e);
      return Optional.empty();
    }
  }

  // ── bulk fetch ─────────────────────────────────────────────────────────

  /**
   * Fetches profiles + recent matches for ALL tracked summoners and saves to disk.
   * Called by the league_fetch CMD action.
   *
   * @return summary string describing what was fetched
   */
  public static String fetchAndSaveAll() {
    if (!LeagueConfig.isConfigured()) {
      return "LOL_API_KEY not configured";
    }

    final List<TrackedSummoner> summoners = LeagueConfig.getTrackedSummoners();
    int profiles = 0;
    int matches = 0;

    for (final TrackedSummoner summoner : summoners) {
      // Fetch profile
      if (fetchAndSaveProfile(summoner.gameName(), summoner.tagLine())) {
        profiles++;
      }

      // Resolve PUUID for match fetching
      final Optional<String> puuidOpt = RiotApiClient.getPuuid(
          summoner.gameName(), summoner.tagLine());
      if (puuidOpt.isEmpty()) continue;
      RiotApiClient.pause();

      // Fetch recent match IDs
      final List<String> matchIds = RiotApiClient.getMatchIds(
          puuidOpt.get(), RECENT_MATCH_COUNT, null);
      RiotApiClient.pause();

      for (final String matchId : matchIds) {
        if (matchExists(summoner.gameName(), summoner.tagLine(), matchId)) {
          continue; // skip already saved
        }

        final Optional<String> matchData = RiotApiClient.getMatchData(matchId);
        RiotApiClient.pause();
        if (matchData.isEmpty()) continue;

        final Optional<String> timeline = RiotApiClient.getMatchTimeline(matchId);
        RiotApiClient.pause();

        saveMatchData(summoner.gameName(), summoner.tagLine(),
            matchId, matchData.get(), timeline.orElse(null));
        matches++;
      }
    }

    final String summary = "fetched " + profiles + " profile(s) and " + matches
        + " new match(es) for " + summoners.size() + " summoner(s)";
    logger.info("[LEAGUE-DS] fetchAndSaveAll complete: {}", summary);
    return summary;
  }

  // ── cleanup ────────────────────────────────────────────────────────────

  /** Deletes match files older than 30 days. Called daily. */
  public static void cleanupOldFiles() {
    try {
      if (!Files.exists(BASE_DIR)) return;
      final long cutoff = Instant.now()
          .minus(java.time.Duration.ofDays(CLEANUP_DAYS)).toEpochMilli();
      int deleted = 0;

      try (Stream<Path> summonerDirs = Files.list(BASE_DIR)) {
        for (final Path dir : summonerDirs.toList()) {
          final Path matchDir = dir.resolve("matches");
          if (!Files.isDirectory(matchDir)) continue;

          try (Stream<Path> matchFiles = Files.list(matchDir)) {
            for (final Path file : matchFiles.toList()) {
              if (Files.getLastModifiedTime(file).toMillis() < cutoff) {
                Files.delete(file);
                deleted++;
              }
            }
          }
        }
      }

      if (deleted > 0) {
        logger.info("[LEAGUE-DS] Cleanup: deleted {} file(s) older than {} days",
            deleted, CLEANUP_DAYS);
      }
    } catch (final IOException e) {
      logger.error("[LEAGUE-DS] Cleanup failed", e);
    }
  }

  // ── helpers ────────────────────────────────────────────────────────────

  private static Path summonerDir(final String gameName, final String tagLine) {
    // Sanitize for filesystem safety
    final String dirName = sanitize(gameName) + "_" + sanitize(tagLine);
    return BASE_DIR.resolve(dirName);
  }

  private static String sanitize(final String s) {
    return s.replaceAll("[^a-zA-Z0-9_\\-]", "_");
  }
}
