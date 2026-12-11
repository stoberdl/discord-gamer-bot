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

  /**
   * All accounts matching a display name, straight from Blizzard's own career search (the
   * OverFast wrapper silently drops most same-name accounts). Battletag digits are NOT exposed
   * by any API anymore, so same-name accounts can only be told apart by fingerprint (title,
   * top heroes, games) - hence returning every candidate, private ones included.
   * Each entry is normalized to {player_id, name, is_public, title, last_updated_at, avatar}.
   */
  public static JsonArray accountSearch(final String name) {
    final String query = name == null ? "" : name.trim().replaceAll("#\\d+$", "").trim();
    final JsonArray out = new JsonArray();
    if (query.isEmpty()) {
      return out;
    }
    try {
      final HttpResponse<String> resp = HTTP.send(
          HttpRequest.newBuilder()
              .uri(URI.create("https://overwatch.blizzard.com/en-us/search/account-by-name/"
                  + URLEncoder.encode(query, StandardCharsets.UTF_8) + "/"))
              .header("User-Agent", "Mozilla/5.0 (gamer-bot)")
              .timeout(Duration.ofSeconds(25)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
      if (resp.statusCode() >= 400) {
        logger.warn("Blizzard account search HTTP {} for '{}'", resp.statusCode(), query);
        return out;
      }
      for (final JsonElement el : JsonParser.parseString(resp.body()).getAsJsonArray()) {
        final JsonObject r = el.getAsJsonObject();
        final JsonObject norm = new JsonObject();
        norm.addProperty("player_id", r.get("url").getAsString());
        norm.addProperty("name", r.get("name").getAsString());
        norm.addProperty("is_public", r.get("isPublic").getAsBoolean());
        String title = "";
        if (r.has("title") && r.get("title").isJsonObject()
            && r.getAsJsonObject("title").has("en_US")) {
          title = r.getAsJsonObject("title").get("en_US").getAsString();
        }
        norm.addProperty("title", title);
        norm.addProperty("last_updated_at",
            r.has("lastUpdated") ? r.get("lastUpdated").getAsLong() : 0);
        norm.addProperty("avatar", r.has("avatar") && !r.get("avatar").isJsonNull()
            ? r.get("avatar").getAsString() : "");
        out.add(norm);
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (final Exception e) {
      logger.warn("Blizzard account search failed for '{}': {}", query, e.getMessage());
    }
    return out;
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
