package com.projects.apex;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Thin client for the Apex Legends Status (ALS) API {@code /bridge} endpoint.
 * Used to read a player's current ranked RP. Key comes from {@code APEX_API_KEY}.
 */
public final class AlsApiClient {
  private static final Logger logger = LoggerFactory.getLogger(AlsApiClient.class);
  private static final String BASE = "https://api.mozambiquehe.re/bridge";
  private static final String API_KEY =
      System.getenv("APEX_API_KEY") == null ? "" : System.getenv("APEX_API_KEY").trim();
  private static final OkHttpClient HTTP =
      new OkHttpClient.Builder()
          .connectTimeout(Duration.ofSeconds(15))
          .readTimeout(Duration.ofSeconds(25))
          .build();

  /** A single point-in-time rank reading for one player. */
  public record RankSnapshot(
      String eaName,
      String uid,
      String platform,
      int rp,
      String rankName,
      int rankDiv,
      int level,
      String selectedLegend,
      boolean online,
      boolean inGame,
      String currentState,
      Instant fetchedAt) {

    /** Human-readable rank, e.g. "Gold 2" or "Unranked". */
    public String rankLabel() {
      if (rankName == null || rankName.isBlank() || "Unranked".equalsIgnoreCase(rankName)) {
        return "Unranked";
      }
      return rankDiv > 0 ? rankName + " " + rankDiv : rankName;
    }
  }

  private AlsApiClient() {}

  /** True if an API key is configured. */
  public static boolean isConfigured() {
    return !API_KEY.isBlank();
  }

  /** Looks a player up by EA/Origin in-game name. */
  public static Optional<RankSnapshot> fetchByName(final String eaName, final String platform) {
    return fetch("player=" + enc(eaName) + "&platform=" + enc(platform), platform);
  }

  /** Looks a player up by stable ALS UID - survives in-game name changes. */
  public static Optional<RankSnapshot> fetchByUid(final String uid, final String platform) {
    return fetch("uid=" + enc(uid) + "&platform=" + enc(platform), platform);
  }

  private static final int MAX_RETRIES = 3;
  private static final long RETRY_BASE_MS = 2_000L;

  /**
   * Minimum spacing between ALS requests across ALL callers — an anti-burst floor so calls from
   * different scheduler threads (session update, daily rank log, startup scan) can't land
   * back-to-back. The main pacing is ApexSessionManager's batch-and-pause sweeps; this gate
   * only smooths out cross-thread interleaving.
   */
  private static final long MIN_CALL_INTERVAL_MS = 600L; // free-tier key allows ~2 req/sec

  private static final Object CALL_GATE = new Object();
  private static long lastCallAtMs = 0;

  /** Blocks until at least MIN_CALL_INTERVAL_MS has passed since the previous ALS request. */
  private static void awaitCallSlot() {
    synchronized (CALL_GATE) {
      final long now = System.currentTimeMillis();
      final long waitMs = lastCallAtMs + MIN_CALL_INTERVAL_MS - now;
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

  private static Optional<RankSnapshot> fetch(final String query, final String platform) {
    if (API_KEY.isBlank()) {
      logger.error("APEX_API_KEY not set - cannot query ALS API");
      return Optional.empty();
    }
    final Request request =
        new Request.Builder().url(BASE + "?auth=" + API_KEY + "&" + query).get().build();
    for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
      awaitCallSlot();
      try (Response response = HTTP.newCall(request).execute()) {
        final String raw = response.body() == null ? "" : response.body().string();
        if (response.code() == 429) {
          if (attempt < MAX_RETRIES) {
            final long delay = RETRY_BASE_MS * (1L << attempt);
            // debug, not warn: intermediate retries are routine and warn-level spams the
            // #logs mirror every time a 429 slips through during a session sweep.
            logger.debug("ALS rate limited - retry {}/{} in {}ms", attempt + 1, MAX_RETRIES, delay);
            Thread.sleep(delay);
            continue;
          }
          logger.warn("ALS rate limited - all retries exhausted");
          return Optional.empty();
        }
        if (!response.isSuccessful()) {
          logger.warn("ALS API HTTP {}: {}", response.code(), trim(raw));
          return Optional.empty();
        }
        final JsonObject json = JsonParser.parseString(raw).getAsJsonObject();
        if (json.has("Error")) {
          logger.warn("ALS API error: {}", json.get("Error").getAsString());
          return Optional.empty();
        }
        return Optional.of(parse(json, platform));
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        return Optional.empty();
      } catch (final IOException e) {
        logger.error("ALS API request failed", e);
        return Optional.empty();
      } catch (final RuntimeException e) {
        logger.error("ALS API response could not be parsed", e);
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  private static RankSnapshot parse(final JsonObject json, final String platform) {
    final JsonObject global = json.getAsJsonObject("global");
    final JsonObject rank = global.getAsJsonObject("rank");
    final JsonObject realtime =
        json.has("realtime") && json.get("realtime").isJsonObject()
            ? json.getAsJsonObject("realtime")
            : null;
    return new RankSnapshot(
        str(global, "name"),
        str(global, "uid"),
        platform,
        intOf(rank, "rankScore"),
        str(rank, "rankName"),
        intOf(rank, "rankDiv"),
        intOf(global, "level"),
        realtime == null ? "" : str(realtime, "selectedLegend"),
        realtime != null && intOf(realtime, "isOnline") == 1,
        realtime != null && intOf(realtime, "isInGame") == 1,
        realtime == null ? "" : str(realtime, "currentStateAsText"),
        Instant.now());
  }

  private static String str(final JsonObject o, final String key) {
    return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
  }

  private static int intOf(final JsonObject o, final String key) {
    try {
      return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsInt() : 0;
    } catch (final NumberFormatException e) {
      return 0;
    }
  }

  private static String enc(final String s) {
    return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
  }

  private static String trim(final String s) {
    return s.length() > 200 ? s.substring(0, 200) : s;
  }
}
