package com.projects.apex;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ApexBrowserScraper {

  private static final Logger logger = LoggerFactory.getLogger(ApexBrowserScraper.class);

  private static final String PROFILE_URL =
      "https://apexlegendsstatus.com/profile/PC/player1#S-match-history";

  private static final int WAIT_MS = 15_000;

  private ApexBrowserScraper() {}

  
  public static ApexScrapedData scrape() {
    final List<String> capturedBodies = new CopyOnWriteArrayList<>();
    final CountDownLatch matchLatch = new CountDownLatch(1);

    try (Playwright playwright = Playwright.create()) {
      final BrowserType.LaunchOptions opts = new BrowserType.LaunchOptions()
          .setHeadless(true)
          .setArgs(List.of(
              "--no-sandbox",
              "--disable-setuid-sandbox",
              "--disable-dev-shm-usage",
              "--disable-gpu"
          ));

      try (Browser browser = playwright.chromium().launch(opts)) {
        try (BrowserContext ctx = browser.newContext()) {
          final Page page = ctx.newPage();

          page.onResponse(response -> {
            final String url = response.url();
            if (!looksLikeDataEndpoint(url)) return;
            try {
              final String body = response.text();
              if (body != null && body.startsWith("[") || (body != null && body.startsWith("{"))) {
                capturedBodies.add(body);
                logger.debug("[apex-scraper] captured response from: {}", url);
                if (body.contains("\"placement\"") || body.contains("\"legend\"")
                    || body.contains("\"rankScore\"") || body.contains("\"rankName\"")) {
                  matchLatch.countDown();
                }
              }
            } catch (final Exception e) {
              logger.debug("[apex-scraper] could not read response body from {}: {}", url, e.getMessage());
            }
          });

          logger.info("[apex-scraper] opening profile page...");
          page.navigate(PROFILE_URL);

          final boolean got = matchLatch.await(WAIT_MS, TimeUnit.MILLISECONDS);
          if (!got) {
            logger.warn("[text kept private]");
          }

          page.waitForTimeout(2_000);
        }
      }
    } catch (final Exception e) {
      logger.error("[apex-scraper] browser scrape failed: {}", e.getMessage(), e);
      return ApexScrapedData.empty();
    }

    return parseCaptures(capturedBodies);
  }


  private static boolean looksLikeDataEndpoint(final String url) {
    if (url == null) return false;
    final String lower = url.toLowerCase();
    if (lower.endsWith(".js") || lower.endsWith(".css") || lower.endsWith(".png")
        || lower.endsWith(".jpg") || lower.endsWith(".svg") || lower.endsWith(".woff2")
        || lower.contains("google") || lower.contains("analytics") || lower.contains("ads")) {
      return false;
    }
    return lower.contains("apexlegendsstatus.com") && (
        lower.contains("/api/") || lower.contains("match") || lower.contains("player1")
        || lower.contains("stats") || lower.contains("history") || lower.contains("rank")
    );
  }


  private static ApexScrapedData parseCaptures(final List<String> bodies) {
    String rankName = "Unknown";
    long rankScore = -1;
    final List<ApexTracker.ApexMatch> matches = new ArrayList<>();

    for (final String body : bodies) {
      try {
        final JsonElement el = JsonParser.parseString(body);
        if (el.isJsonObject()) {
          final JsonObject obj = el.getAsJsonObject();
          final String rn = extractRankName(obj);
          if (rn != null) rankName = rn;
          final long rs = extractRankScore(obj);
          if (rs >= 0) rankScore = rs;
          final JsonArray nested = findMatchArray(obj);
          if (nested != null) {
            parseMatchArray(nested, matches);
          }
        } else if (el.isJsonArray()) {
          parseMatchArray(el.getAsJsonArray(), matches);
        }
      } catch (final Exception e) {
        logger.debug("[apex-scraper] failed to parse body snippet: {}", e.getMessage());
      }
    }

    logger.info("[apex-scraper] parsed: rankName={} rankScore={} matches={}", rankName, rankScore, matches.size());
    return new ApexScrapedData(rankName, rankScore, matches);
  }

  private static String extractRankName(final JsonObject obj) {
    if (obj.has("rankName")) return obj.get("rankName").getAsString();
    if (obj.has("rank")) {
      final JsonElement rankEl = obj.get("rank");
      if (rankEl.isJsonObject()) {
        final JsonObject rankObj = rankEl.getAsJsonObject();
        if (rankObj.has("rankName")) return rankObj.get("rankName").getAsString();
      } else if (rankEl.isJsonPrimitive()) {
        return rankEl.getAsString();
      }
    }
    for (final String key : List.of("data", "player", "global", "stats")) {
      if (obj.has(key) && obj.get(key).isJsonObject()) {
        final String found = extractRankName(obj.getAsJsonObject(key));
        if (found != null) return found;
      }
    }
    return null;
  }

  private static long extractRankScore(final JsonObject obj) {
    if (obj.has("rankScore")) return obj.get("rankScore").getAsLong();
    if (obj.has("RP")) return obj.get("RP").getAsLong();
    if (obj.has("rank") && obj.get("rank").isJsonObject()) {
      final JsonObject rankObj = obj.getAsJsonObject("rank");
      if (rankObj.has("rankScore")) return rankObj.get("rankScore").getAsLong();
    }
    for (final String key : List.of("data", "player", "global", "stats")) {
      if (obj.has(key) && obj.get(key).isJsonObject()) {
        final long found = extractRankScore(obj.getAsJsonObject(key));
        if (found >= 0) return found;
      }
    }
    return -1;
  }

  private static JsonArray findMatchArray(final JsonObject obj) {
    for (final String key : List.of("matches", "matchHistory", "history", "games", "data", "results")) {
      if (obj.has(key) && obj.get(key).isJsonArray()) {
        return obj.getAsJsonArray(key);
      }
    }
    return null;
  }

  private static void parseMatchArray(final JsonArray arr, final List<ApexTracker.ApexMatch> out) {
    for (final JsonElement el : arr) {
      if (!el.isJsonObject()) continue;
      try {
        final JsonObject m = el.getAsJsonObject();
        final long timestamp = longOr(m, "timestamp", 0L);
        final String legend = strOr(m, List.of("legend", "legend_played", "legendPlayed", "character"), "Unknown");
        final int placement = intOr(m, List.of("placement", "place", "finishingPosition"), 0);
        final int rpGain = intOr(m, List.of("RP", "rp", "rpGain", "rpChange", "rankScore"), 0);
        final int kills = intOr(m, List.of("kills", "kill_count"), 0);
        final int damage = intOr(m, List.of("damage", "damageDealt"), 0);
        out.add(new ApexTracker.ApexMatch(timestamp, legend, placement, rpGain, kills, damage));
      } catch (final Exception e) {
        logger.debug("[apex-scraper] skipping malformed match: {}", e.getMessage());
      }
    }
  }


  private static long longOr(final JsonObject obj, final String key, final long fallback) {
    return obj.has(key) ? obj.get(key).getAsLong() : fallback;
  }

  private static int intOr(final JsonObject obj, final List<String> keys, final int fallback) {
    for (final String k : keys) {
      if (obj.has(k)) return obj.get(k).getAsInt();
    }
    return fallback;
  }

  private static String strOr(final JsonObject obj, final List<String> keys, final String fallback) {
    for (final String k : keys) {
      if (obj.has(k)) return obj.get(k).getAsString();
    }
    return fallback;
  }


  public record ApexScrapedData(
      String rankName,
      long rankScore,
      List<ApexTracker.ApexMatch> matches
  ) {
    public static ApexScrapedData empty() {
      return new ApexScrapedData("Unknown", -1, List.of());
    }

    public boolean hasData() {
      return rankScore >= 0 || !matches.isEmpty();
    }
  }
}
