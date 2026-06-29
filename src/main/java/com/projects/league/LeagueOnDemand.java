package com.projects.league;

import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * On-demand League match lookup for chat-triggered analysis.
 * Fetches a user's last match data via the Riot API and formats it
 * for injection into the Claude chat prompt.
 */
public final class LeagueOnDemand {
  private static final Logger logger = LoggerFactory.getLogger(LeagueOnDemand.class);

  /** Queue ID for ranked solo/duo. */
  private static final int RANKED_SOLO = 420;

  private LeagueOnDemand() {}

  /**
   * Fetches the last match for a Discord user and returns formatted context for Claude.
   *
   * @param discordUserId the Discord user ID
   * @param rankedOnly    true to filter to ranked solo/duo only
   * @return formatted match context string, or null if lookup failed or user not mapped
   */
  public static String fetchLastMatch(final String discordUserId, final boolean rankedOnly) {
    if (!LeagueConfig.isConfigured()) {
      logger.debug("[LEAGUE-OD] API key not configured");
      return null;
    }

    final Optional<LeagueConfig.TrackedSummoner> summoner =
        LeagueConfig.getRiotIdForDiscord(discordUserId);
    if (summoner.isEmpty()) {
      logger.debug("[LEAGUE-OD] No Riot ID mapping for Discord user {}", discordUserId);
      return null;
    }

    return fetchForSummoner(summoner.get(), rankedOnly);
  }

  /**
   * Fetches the last match for a specific Riot ID.
   *
   * @param tagLine    Riot tag line (e.g. "Soe")
   * @param rankedOnly true to filter to ranked solo/duo only
   * @return formatted match context string, or null if lookup failed
   */
  public static String fetchForRiotId(final String gameName, final String tagLine,
      final boolean rankedOnly) {
    if (!LeagueConfig.isConfigured()) {
      return null;
    }
    return fetchForSummoner(new LeagueConfig.TrackedSummoner(gameName, tagLine), rankedOnly);
  }

  private static String fetchForSummoner(final LeagueConfig.TrackedSummoner summoner,
      final boolean rankedOnly) {
    try {
      // 1. Resolve PUUID
      final Optional<String> puuid =
          RiotApiClient.getPuuid(summoner.gameName(), summoner.tagLine());
      if (puuid.isEmpty()) {
        logger.warn("[LEAGUE-OD] Could not resolve PUUID for {}", summoner.riotId());
        return null;
      }
      RiotApiClient.pause();

      // 2. Fetch match IDs
      final Integer queueId = rankedOnly ? RANKED_SOLO : null;
      final List<String> matchIds = RiotApiClient.getMatchIds(puuid.get(), 1, queueId);
      if (matchIds.isEmpty()) {
        logger.info("[LEAGUE-OD] No recent matches for {} (ranked={})",
            summoner.riotId(), rankedOnly);
        return null;
      }

      // 3. Fetch match data
      final Optional<String> matchData = RiotApiClient.getMatchData(matchIds.get(0));
      RiotApiClient.pause();
      if (matchData.isEmpty()) {
        logger.warn("[LEAGUE-OD] Could not fetch match data for {}", matchIds.get(0));
        return null;
      }

      // 4. Fetch timeline
      final Optional<String> timeline = RiotApiClient.getMatchTimeline(matchIds.get(0));
      RiotApiClient.pause();

      final String trimmedMatch = LeagueAnalyzer.trimMatchData(matchData.get());
      final String events = LeagueAnalyzer.extractTimelineEvents(timeline.orElse(null));

      logger.info("[LEAGUE-OD] Fetched match {} for {} (ranked={})",
          matchIds.get(0), summoner.riotId(), rankedOnly);

      return buildContext(trimmedMatch, events, summoner.riotId());
    } catch (final RuntimeException e) {
      logger.error("[LEAGUE-OD] Failed to fetch match data", e);
      return null;
    }
  }

  private static String buildContext(final String matchData, final String events,
      final String riotId) {
    return "Analyze this League match. Tracked: " + riotId + "\n"
        + "Two sections: Summary (3-5 sentences, who won, who inted, who carried) "
        + "then Coaching (stats + concrete tips). No length limit, be as thorough as the data warrants.\n"
        + "MATCH:\n" + matchData + "\n"
        + "EVENTS:\n" + events;
  }
}
