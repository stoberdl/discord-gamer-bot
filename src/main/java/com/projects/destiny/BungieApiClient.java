package com.projects.destiny;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class BungieApiClient {
  private static final Logger logger = LoggerFactory.getLogger(BungieApiClient.class);
  private static final String BASE = "https://www.bungie.net/Platform";
  private static final String API_KEY =
      System.getenv("BUNGIE_API_KEY") == null ? "" : System.getenv("BUNGIE_API_KEY").trim();
  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

  
  private static final long MIN_CALL_INTERVAL_MS = 60L;
  private static final Object CALL_GATE = new Object();
  private static long lastCallAtMs = 0;

  private static final Map<String, JsonObject> ENTITY_CACHE = new ConcurrentHashMap<>();

  
  private static final long TYPE_RAID = 2043403989L;
  private static final long TYPE_DUNGEON = 608898761L;

  private static volatile Map<Long, String[]> activityCatalog = Collections.emptyMap();
  private static volatile long activityCatalogLoadedAt = 0;
  private static final long ACTIVITY_CATALOG_TTL_MS = Duration.ofHours(24).toMillis();

  private BungieApiClient() {}

  /** True if an API key is configured. */
  public static boolean isConfigured() {
    return !API_KEY.isBlank();
  }

  
  public static Optional<JsonObject> get(final String path) {
    return call(HttpRequest.newBuilder().uri(URI.create(BASE + path))
        .header("X-API-Key", API_KEY).GET().build());
  }

  
  public static Optional<JsonObject> post(final String path, final JsonObject body) {
    return call(HttpRequest.newBuilder().uri(URI.create(BASE + path))
        .header("X-API-Key", API_KEY)
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build());
  }

  
  public static Optional<com.google.gson.JsonArray> postArray(
      final String path, final JsonObject body) {
    return callRaw(HttpRequest.newBuilder().uri(URI.create(BASE + path))
        .header("X-API-Key", API_KEY)
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build())
        .filter(JsonElement::isJsonArray)
        .map(JsonElement::getAsJsonArray);
  }

  private static Optional<JsonObject> call(final HttpRequest request) {
    return callRaw(request).filter(JsonElement::isJsonObject).map(JsonElement::getAsJsonObject);
  }

  private static Optional<JsonElement> callRaw(final HttpRequest request) {
    if (API_KEY.isBlank()) {
      logger.warn("BUNGIE_API_KEY not set - cannot query Bungie API");
      return Optional.empty();
    }
    awaitCallSlot();
    try {
      final HttpResponse<String> resp = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
      if (resp.statusCode() >= 400) {
        logger.warn("Bungie API HTTP {} for {}: {}", resp.statusCode(),
            request.uri().getPath(), trim(resp.body()));
        return Optional.empty();
      }
      final JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
      final int errorCode = json.has("ErrorCode") ? json.get("ErrorCode").getAsInt() : -1;
      if (errorCode != 1) {
        logger.warn("Bungie API error {} ({}) for {}", errorCode,
            json.has("Message") ? json.get("Message").getAsString() : "?",
            request.uri().getPath());
        return Optional.empty();
      }
      final JsonElement response = json.get("Response");
      return Optional.ofNullable(response != null ? response : new JsonObject());
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    } catch (final Exception e) {
      logger.warn("Bungie API request failed for {}: {}", request.uri().getPath(), e.getMessage());
      return Optional.empty();
    }
  }

  
  public static JsonObject entity(final String entityType, final long hash) {
    final String key = entityType + ":" + hash;
    final JsonObject cached = ENTITY_CACHE.get(key);
    if (cached != null) {
      return cached;
    }
    final JsonObject def =
        get("/Destiny2/Manifest/" + entityType + "/" + hash + "/").orElse(null);
    if (def != null) {
      ENTITY_CACHE.put(key, def);
    }
    return def;
  }

  
  public static String entityName(final String entityType, final long hash) {
    final JsonObject def = entity(entityType, hash);
    if (def != null && def.has("displayProperties")) {
      final JsonObject dp = def.getAsJsonObject("displayProperties");
      if (dp.has("name") && !dp.get("name").getAsString().isBlank()) {
        return dp.get("name").getAsString();
      }
    }
    return "#" + hash;
  }

  
  public static Map<Long, String[]> raidActivities() {
    final long now = System.currentTimeMillis();
    if (!activityCatalog.isEmpty() && now - activityCatalogLoadedAt < ACTIVITY_CATALOG_TTL_MS) {
      return activityCatalog;
    }
    synchronized (BungieApiClient.class) {
      if (!activityCatalog.isEmpty() && now - activityCatalogLoadedAt < ACTIVITY_CATALOG_TTL_MS) {
        return activityCatalog;
      }
      try {
        final JsonObject manifest = get("/Destiny2/Manifest/").orElse(null);
        if (manifest == null) {
          return activityCatalog;
        }
        final String path = manifest.getAsJsonObject("jsonWorldComponentContentPaths")
            .getAsJsonObject("en").get("DestinyActivityDefinition").getAsString();
        final HttpResponse<String> resp = HTTP.send(
            HttpRequest.newBuilder().uri(URI.create("https://www.bungie.net" + path)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 400) {
          logger.warn("Bungie activity catalog download failed: HTTP {}", resp.statusCode());
          return activityCatalog;
        }
        final JsonObject all = JsonParser.parseString(resp.body()).getAsJsonObject();
        final Map<Long, String[]> catalog = new HashMap<>();
        for (final Map.Entry<String, JsonElement> e : all.entrySet()) {
          final JsonObject def = e.getValue().getAsJsonObject();
          final long typeHash =
              def.has("activityTypeHash") ? def.get("activityTypeHash").getAsLong() : 0;
          if (typeHash != TYPE_RAID && typeHash != TYPE_DUNGEON) {
            continue;
          }
          final JsonObject dp = def.getAsJsonObject("displayProperties");
          final String name = dp != null && dp.has("name") ? dp.get("name").getAsString() : "";
          if (name.isBlank()) {
            continue;
          }
          catalog.put(Long.parseLong(e.getKey()),
              new String[] {typeHash == TYPE_RAID ? "raid" : "dungeon", name});
        }
        activityCatalog = catalog;
        activityCatalogLoadedAt = System.currentTimeMillis();
        logger.info("Bungie activity catalog loaded: {} raid/dungeon activities", catalog.size());
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (final Exception e) {
        logger.warn("Bungie activity catalog load failed: {}", e.getMessage());
      }
      return activityCatalog;
    }
  }

  private static void awaitCallSlot() {
    synchronized (CALL_GATE) {
      final long waitMs = lastCallAtMs + MIN_CALL_INTERVAL_MS - System.currentTimeMillis();
      if (waitMs > 0) {
        try {
          Thread.sleep(waitMs);
        } catch (final InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      lastCallAtMs = System.currentTimeMillis();
    }
  }

  private static String trim(final String s) {
    return s != null && s.length() > 200 ? s.substring(0, 200) : s;
  }
}
