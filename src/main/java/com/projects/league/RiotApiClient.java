package com.projects.league;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * HTTP client for the Riot Games API.
 * Handles account lookup, match list, match data, and match timeline endpoints.
 * Rate limiting is managed via {@link #pause()} spacing between calls.
 */
public final class RiotApiClient {
  private static final Logger logger = LoggerFactory.getLogger(RiotApiClient.class);

  private static final String AMERICAS = "https://americas.api.riotgames.com";
  private static final String NA1 = "https://na1.api.riotgames.com";
  /** 1.5s between requests - safe under the 20 req/1s dev key limit. */
  private static final long SPACING_MS = 1500;

  private static final OkHttpClient HTTP = new OkHttpClient.Builder()
      .connectTimeout(Duration.ofSeconds(15))
      .readTimeout(Duration.ofSeconds(30))
      .build();

  private RiotApiClient() {}

  /** Resolves a Riot ID (gameName#tagLine) to a PUUID. */
  public static Optional<String> getPuuid(final String gameName, final String tagLine) {
    final String url = AMERICAS + "/riot/account/v1/accounts/by-riot-id/"
        + enc(gameName) + "/" + enc(tagLine);
    return fetchJson(url).map(raw ->
        JsonParser.parseString(raw).getAsJsonObject().get("puuid").getAsString());
  }

  /** Epoch seconds for June 23, 2026 00:00:00 UTC - ignore matches before this date. */
  private static final long START_TIME_CUTOFF = 1782172800L;

  /** Returns recent match IDs for a PUUID (all queues from 6/23/2026 onward; ARAM filtered later). */
  public static List<String> getRecentMatchIds(final String puuid, final int count) {
    final String url = AMERICAS + "/lol/match/v5/matches/by-puuid/" + puuid
        + "/ids?start=0&count=" + count + "&startTime=" + START_TIME_CUTOFF;
    final Optional<String> raw = fetchJson(url);
    if (raw.isEmpty()) {
      return List.of();
    }
    final JsonArray arr = JsonParser.parseString(raw.get()).getAsJsonArray();
    final List<String> ids = new ArrayList<>();
    arr.forEach(e -> ids.add(e.getAsString()));
    return ids;
  }

  /** Returns recent match IDs with optional queue filter and no time cutoff (for on-demand lookups). */
  public static List<String> getMatchIds(final String puuid, final int count, final Integer queueId) {
    String url = AMERICAS + "/lol/match/v5/matches/by-puuid/" + puuid
        + "/ids?start=0&count=" + count;
    if (queueId != null) {
      url += "&queue=" + queueId;
    }
    final Optional<String> raw = fetchJson(url);
    if (raw.isEmpty()) {
      return List.of();
    }
    final JsonArray arr = JsonParser.parseString(raw.get()).getAsJsonArray();
    final List<String> ids = new ArrayList<>();
    arr.forEach(e -> ids.add(e.getAsString()));
    return ids;
  }

  /** Returns full match data JSON for a match ID. */
  public static Optional<String> getMatchData(final String matchId) {
    return fetchJson(AMERICAS + "/lol/match/v5/matches/" + matchId);
  }

  /** Returns match timeline JSON for a match ID. */
  public static Optional<String> getMatchTimeline(final String matchId) {
    return fetchJson(AMERICAS + "/lol/match/v5/matches/" + matchId + "/timeline");
  }

  /** Returns summoner data (id, accountId, puuid, profileIconId, summonerLevel) by PUUID. */
  public static Optional<String> getSummonerByPuuid(final String puuid) {
    return fetchJson(NA1 + "/lol/summoner/v4/summoners/by-puuid/" + enc(puuid));
  }

  /** Returns league entries (ranked stats) for a summoner ID. */
  public static Optional<String> getLeagueEntries(final String summonerId) {
    return fetchJson(NA1 + "/lol/league/v4/entries/by-summoner/" + enc(summonerId));
  }

  /** Returns league entries (ranked stats) for a PUUID. */
  public static Optional<String> getLeagueEntriesByPuuid(final String puuid) {
    return fetchJson(NA1 + "/lol/league/v4/entries/by-puuid/" + enc(puuid));
  }

  /** Returns the live game a PUUID is currently in (spectator-v5), or empty if not in game. */
  public static Optional<String> getActiveGame(final String puuid) {
    return fetchJson(NA1 + "/lol/spectator/v5/active-games/by-summoner/" + enc(puuid));
  }

  /** Returns top champion mastery entries for a PUUID. */
  public static Optional<String> getChampionMastery(final String puuid, final int count) {
    return fetchJson(NA1 + "/lol/champion-mastery/v4/champion-masteries/by-puuid/"
        + enc(puuid) + "/top?count=" + count);
  }

  /** Pauses between API calls to respect rate limits (20 req/1s, 100 req/2min). */
  public static void pause() {
    try {
      Thread.sleep(SPACING_MS);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static Optional<String> fetchJson(final String url) {
    final String apiKey = LeagueConfig.getApiKey();
    if (apiKey.isBlank()) {
      logger.error("LOL_API_KEY not set");
      return Optional.empty();
    }
    final Request request = new Request.Builder()
        .url(url)
        .header("X-Riot-Token", apiKey)
        .get()
        .build();
    try (Response response = HTTP.newCall(request).execute()) {
      final String body = response.body() != null ? response.body().string() : "";
      if (response.code() == 429) {
        final String retryAfter = response.header("Retry-After", "10");
        logger.warn("Riot API rate limited, Retry-After: {}s", retryAfter);
        try {
          Thread.sleep(Long.parseLong(retryAfter) * 1000);
        } catch (final NumberFormatException | InterruptedException e) {
          if (e instanceof InterruptedException) {
            Thread.currentThread().interrupt();
          }
        }
        return Optional.empty();
      }
      if (response.code() == 403) {
        logger.error("Riot API 403 Forbidden - LOL_API_KEY may be expired or invalid");
        return Optional.empty();
      }
      if (!response.isSuccessful()) {
        logger.warn("Riot API HTTP {}: {}", response.code(),
            body.length() > 200 ? body.substring(0, 200) : body);
        return Optional.empty();
      }
      return Optional.of(body);
    } catch (final IOException e) {
      logger.error("Riot API request failed", e);
      return Optional.empty();
    }
  }

  private static String enc(final String s) {
    return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
