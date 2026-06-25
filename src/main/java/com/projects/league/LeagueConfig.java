package com.projects.league;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Configuration for the League match tracker.
 * Reads Riot API key, tracked summoners, and output channel from environment variables.
 */
public final class LeagueConfig {
  private static final Logger logger = LoggerFactory.getLogger(LeagueConfig.class);

  private static final String DEFAULT_CHANNEL_ID = "1495574721331200020";  private static final String DEFAULT_SUMMONERS = "Player7#Soe,Member5#na1,Player6#7676,Player5#NA2,Member4#NA1";

  /** A tracked summoner identified by Riot ID (gameName#tagLine). */
  public record TrackedSummoner(String gameName, String tagLine) {
    public String riotId() {
      return gameName + "#" + tagLine;
    }
  }

  private LeagueConfig() {}

  public static String getApiKey() {
    final String key = System.getenv("LOL_API_KEY");
    return key != null ? key.trim() : "";
  }

  public static boolean isConfigured() {
    return !getApiKey().isBlank();
  }

  public static String getChannelId() {
    final String env = System.getenv("LEAGUE_CHANNEL_ID");
    return (env != null && !env.isBlank()) ? env.trim() : DEFAULT_CHANNEL_ID;
  }

  /**
   * Parses tracked summoners from the LEAGUE_TRACKED_SUMMONERS env var.
   * Format: "Name1#Tag1,Name2#Tag2,Name3#Tag3"
   */
  public static List<TrackedSummoner> getTrackedSummoners() {
    final String env = System.getenv("LEAGUE_TRACKED_SUMMONERS");
    final String raw = (env != null && !env.isBlank()) ? env.trim() : DEFAULT_SUMMONERS;
    final List<TrackedSummoner> result = new ArrayList<>();
    for (final String entry : raw.split(",")) {
      final String trimmed = entry.trim();
      final int hash = trimmed.lastIndexOf('#');
      if (hash > 0 && hash < trimmed.length() - 1) {
        result.add(new TrackedSummoner(
            trimmed.substring(0, hash), trimmed.substring(hash + 1)));
      } else {
        logger.warn("Invalid summoner format (expected Name#Tag): {}", trimmed);
      }
    }
    return result;
  }
}
