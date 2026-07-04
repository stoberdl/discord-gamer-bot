package com.projects.league;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Current-patch id/name catalogs from Riot's Data Dragon (items + champions), cached with a
 * TTL so the long-running bot picks up new patches without a restart. All item name lookups
 * in the League pipeline MUST go through here - model training data about item ids is stale.
 */
public final class DataDragon {
  private static final Logger logger = LoggerFactory.getLogger(DataDragon.class);

  /** Refresh the catalogs every 6h; a new patch lands at most this late. */
  private static final long TTL_MS = 6 * 60 * 60 * 1000L;
  /** After a failed load, retry after 5 minutes instead of hammering every call. */
  private static final long RETRY_MS = 5 * 60 * 1000L;

  private static final OkHttpClient HTTP = new OkHttpClient.Builder()
      .connectTimeout(Duration.ofSeconds(10))
      .readTimeout(Duration.ofSeconds(20))
      .build();

  private static volatile Map<String, String> itemNames = Map.of();
  /** lowercase ddragon id AND lowercase display name -> ddragon id (e.g. "wukong" -> "MonkeyKing"). */
  private static volatile Map<String, String> championIds = Map.of();
  private static volatile String version = "";
  private static volatile long nextLoadAt;

  private DataDragon() {}

  /** Latest ddragon patch version, e.g. "16.13.1". Empty string if never loaded. */
  public static String version() {
    refresh();
    return version;
  }

  /** Item id -> current display name, or "Item#id" if unknown. */
  public static String itemName(final String id) {
    refresh();
    return itemNames.getOrDefault(id, "Item#" + id);
  }

  /** All current item id -> name pairs (may be empty if ddragon is unreachable). */
  public static Map<String, String> items() {
    refresh();
    return itemNames;
  }

  /** Resolves any champion spelling (id or display name, any case) to the ddragon id, or null. */
  public static String championId(final String name) {
    if (name == null || name.isBlank()) {
      return null;
    }
    refresh();
    return championIds.get(name.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", ""));
  }

  private static void refresh() {
    if (System.currentTimeMillis() < nextLoadAt && !itemNames.isEmpty()) {
      return;
    }
    synchronized (DataDragon.class) {
      if (System.currentTimeMillis() < nextLoadAt && !itemNames.isEmpty()) {
        return;
      }
      try {
        final String v = JsonParser.parseString(
            get("https://ddragon.leagueoflegends.com/api/versions.json"))
            .getAsJsonArray().get(0).getAsString();

        final Map<String, String> items = new HashMap<>();
        final JsonObject itemData = JsonParser.parseString(
            get("https://ddragon.leagueoflegends.com/cdn/" + v + "/data/en_US/item.json"))
            .getAsJsonObject().getAsJsonObject("data");
        for (final String id : itemData.keySet()) {
          items.put(id, itemData.getAsJsonObject(id).get("name").getAsString());
        }

        final Map<String, String> champs = new HashMap<>();
        final JsonObject champData = JsonParser.parseString(
            get("https://ddragon.leagueoflegends.com/cdn/" + v + "/data/en_US/champion.json"))
            .getAsJsonObject().getAsJsonObject("data");
        for (final String id : champData.keySet()) {
          final String display = champData.getAsJsonObject(id).get("name").getAsString();
          champs.put(id.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", ""), id);
          champs.put(display.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", ""), id);
        }

        itemNames = items;
        championIds = champs;
        version = v;
        nextLoadAt = System.currentTimeMillis() + TTL_MS;
        logger.info("[DDRAGON] loaded {} items, {} champions (patch {})",
            items.size(), champData.keySet().size(), v);
      } catch (final Exception e) {
        nextLoadAt = System.currentTimeMillis() + RETRY_MS;
        logger.warn("[DDRAGON] catalog load failed (keeping {} cached items): {}",
            itemNames.size(), e.getMessage());
      }
    }
  }

  private static String get(final String url) throws Exception {
    final Request req = new Request.Builder().url(url).get().build();
    try (Response resp = HTTP.newCall(req).execute()) {
      if (!resp.isSuccessful() || resp.body() == null) {
        throw new IllegalStateException("HTTP " + resp.code() + " for " + url);
      }
      return resp.body().string();
    }
  }
}
