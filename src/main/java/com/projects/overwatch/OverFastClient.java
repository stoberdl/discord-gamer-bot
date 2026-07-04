package com.projects.overwatch;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Thin client for the OverFast API (unofficial Overwatch 2 API, no key needed). It scrapes the
 * official Blizzard career pages, so it only sees PUBLIC profiles, and data updates a few
 * minutes AFTER a match ends - there is no live in-match signal anywhere for Overwatch.
 *
 * <p>Player ids are opaque Blizzard ids returned by the name search, already URL-encoded
 * (they contain an encoded pipe) - never re-encode them.
 */
public final class OverFastClient {
  private static final Logger logger = LoggerFactory.getLogger(OverFastClient.class);
  private static final String BASE = "https://overfast-api.tekrop.fr";
  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

  private OverFastClient() {}

  /** GET a path (already query-encoded) and parse the JSON body; empty on any failure. */
  public static Optional<JsonElement> get(final String path) {
    try {
      final HttpResponse<String> resp = HTTP.send(
          HttpRequest.newBuilder().uri(URI.create(BASE + path))
              .timeout(Duration.ofSeconds(25)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
      if (resp.statusCode() >= 400) {
        logger.debug("OverFast HTTP {} for {}", resp.statusCode(), path);
        return Optional.empty();
      }
      return Optional.of(JsonParser.parseString(resp.body()));
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    } catch (final Exception e) {
      logger.warn("OverFast request failed for {}: {}", path, e.getMessage());
      return Optional.empty();
    }
  }

  
  public static JsonObject searchPlayer(final String name) {
    final String query = name == null ? "" : name.trim();
    if (query.isEmpty()) {
      return null;
    }
    final JsonElement resp = get("/players?name="
        + URLEncoder.encode(query, StandardCharsets.UTF_8)).orElse(null);
    if (resp == null || !resp.isJsonObject() || !resp.getAsJsonObject().has("results")) {
      return null;
    }
    final JsonArray results = resp.getAsJsonObject().getAsJsonArray("results");
    JsonObject fallback = null;
    for (final JsonElement el : results) {
      final JsonObject r = el.getAsJsonObject();
      if (r.has("is_public") && !r.get("is_public").getAsBoolean()) {
        continue;
      }
      final String rName = r.has("name") ? r.get("name").getAsString() : "";
      if (rName.equalsIgnoreCase(query)
          || rName.toLowerCase(Locale.US).startsWith(query.toLowerCase(Locale.US) + "#")) {
        return r;
      }
      if (fallback == null) {
        fallback = r;
      }
    }
    return fallback;
  }

  /** Player summary (ranks, endorsement) by opaque player id. */
  public static Optional<JsonObject> summary(final String playerId) {
    return get("/players/" + playerId + "/summary")
        .filter(JsonElement::isJsonObject).map(JsonElement::getAsJsonObject);
  }

  /** Merged career stats summary (all modes) by opaque player id. */
  public static Optional<JsonObject> statsSummary(final String playerId) {
    return get("/players/" + playerId + "/stats/summary")
        .filter(JsonElement::isJsonObject).map(JsonElement::getAsJsonObject);
  }

  /** Filtered career stats (gamemode required by the API; platform optional). */
  public static Optional<JsonObject> stats(
      final String playerId, final String gamemode, final String platform) {
    String path = "/players/" + playerId + "/stats?gamemode="
        + URLEncoder.encode(gamemode, StandardCharsets.UTF_8);
    if (platform != null && !platform.isBlank()) {
      path += "&platform=" + URLEncoder.encode(platform, StandardCharsets.UTF_8);
    }
    return get(path).filter(JsonElement::isJsonObject).map(JsonElement::getAsJsonObject);
  }
}
