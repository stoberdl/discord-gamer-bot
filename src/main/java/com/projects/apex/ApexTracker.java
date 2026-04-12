package com.projects.apex;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.StringReader;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ApexTracker {

  private static final Logger logger = LoggerFactory.getLogger(ApexTracker.class);
  private static final String BASE_URL = "https://api.mozambiquehe.re";
  private static final String PLAYER_NAME = "player1";
  private static final String PLATFORM = "PC";

  private static final OkHttpClient HTTP = new OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .build();

  private static String apiKey = "";
  private static String trackerChannelId = "";
  private static String cachedUid = null;
  private static long lastKnownRp = -1;
  private static String lastKnownRankName = null;

  private static final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "apex-tracker");
        t.setDaemon(true);
        return t;
      });

  private ApexTracker() {}

  
  public static void start(final JDA jda) {
    apiKey = System.getenv().getOrDefault("APEX_API_KEY", "");
    trackerChannelId = System.getenv().getOrDefault("APEX_TRACKER_CHANNEL_ID", "");

    if (apiKey.isEmpty()) {
      logger.warn("[apex] APEX_API_KEY not set — tracker disabled");
      return;
    }

    Thread.ofVirtual().start(() -> seedInitialData());

    scheduler.scheduleAtFixedRate(() -> pollAndAnnounce(jda), 5, 5, TimeUnit.MINUTES);
    logger.info("[apex] tracker started, polling every 5 min for {}", PLAYER_NAME);
  }

  
  public static ApexPlayerData fetchPlayerData() throws IOException {
    final String uid = getOrFetchUid();
    final String url = BASE_URL + "/bridge?auth=" + apiKey
        + "&player=" + PLAYER_NAME + "&platform=" + PLATFORM;

    final JsonObject root = get(url);
    return parsePlayerData(root);
  }

  
  public static List<ApexMatch> fetchRecentMatches(final int limit) throws IOException {
    if (!apiKey.isEmpty()) {
      final String uid = getOrFetchUid();
      if (uid != null) {
        final String url = BASE_URL + "/games?auth=" + apiKey + "&uid=" + uid
            + "&limit=" + limit + "&mode=BATTLE_ROYALE";
        try {
          final String raw = getRaw(url);
          final JsonElement el = parseLenient(raw);
          if (el.isJsonArray()) {
            return parseMatchArray(el.getAsJsonArray(), limit);
          }
          logger.warn("[apex] match history returned non-array, falling back to browser scraper");
        } catch (final Exception e) {
          logger.warn("[apex] API match history failed ({}), falling back to browser scraper", e.getMessage());
        }
      }
    }

    logger.info("[apex] using browser scraper for match history");
    final ApexBrowserScraper.ApexScrapedData scraped = ApexBrowserScraper.scrape();
    final List<ApexMatch> all = scraped.matches();
    return all.size() > limit ? all.subList(0, limit) : all;
  }

  private static List<ApexMatch> parseMatchArray(final JsonArray arr, final int limit) {
    final List<ApexMatch> matches = new ArrayList<>();
    for (final JsonElement el : arr) {
      if (matches.size() >= limit) break;
      try {
        final JsonObject m = el.getAsJsonObject();
        final long timestamp = m.has("timestamp") ? m.get("timestamp").getAsLong() : 0L;
        final String legend = m.has("legend_played") ? m.get("legend_played").getAsString() : "Unknown";
        final int placement = m.has("placement") ? m.get("placement").getAsInt() : 0;
        final int rpGain = m.has("RP") ? m.get("RP").getAsInt() : 0;
        final int kills = m.has("kills") ? m.get("kills").getAsInt() : 0;
        final int damage = m.has("damage") ? m.get("damage").getAsInt() : 0;
        matches.add(new ApexMatch(timestamp, legend, placement, rpGain, kills, damage));
      } catch (final Exception e) {
        logger.debug("[apex] skipping malformed match entry: {}", e.getMessage());
      }
    }
    return matches;
  }


  private static void seedInitialData() {
    try {
      final ApexPlayerData data = fetchPlayerData();
      lastKnownRp = data.rankScore();
      lastKnownRankName = data.rankName();
      cachedUid = data.uid();
      logger.info("[apex] seeded: {} — {} {} ({}RP)", PLAYER_NAME,
          data.rankName(), data.rankDiv(), data.rankScore());
    } catch (final Exception e) {
      logger.warn("[apex] seed failed: {}", e.getMessage());
    }
  }

  private static void pollAndAnnounce(final JDA jda) {
    try {
      final ApexPlayerData data = fetchPlayerData();
      final long newRp = data.rankScore();
      final String newRank = data.rankName();

      if (lastKnownRp < 0) {
        lastKnownRp = newRp;
        lastKnownRankName = newRank;
        return;
      }

      final long diff = newRp - lastKnownRp;
      if (diff == 0) return;

      lastKnownRp = newRp;

      final String msg = buildChangeMessage(data, diff);
      postToChannel(jda, msg);
      lastKnownRankName = newRank;

    } catch (final Exception e) {
      logger.warn("[apex] poll failed: {}", e.getMessage());
    }
  }

  private static String buildChangeMessage(final ApexPlayerData data, final long diff) {
    final String arrow = diff > 0 ? "📈" : "📉";
    final String sign = diff > 0 ? "+" : "";
    final boolean rankUp = !data.rankName().equals(lastKnownRankName);

    final StringBuilder sb = new StringBuilder();
    sb.append("**player1** just played Apex ");
    sb.append(arrow).append(" `").append(sign).append(diff).append(" RP`");
    sb.append(" → **").append(data.rankName()).append(" ").append(data.rankDiv()).append("**");
    sb.append(" (").append(data.rankScore()).append(" total)");

    if (rankUp) {
      sb.append("\n🎉 RANK UP from **").append(lastKnownRankName).append("**!! ez clap");
    }
    return sb.toString();
  }

  private static void postToChannel(final JDA jda, final String msg) {
    if (trackerChannelId.isEmpty()) return;
    final TextChannel ch = jda.getTextChannelById(trackerChannelId);
    if (ch != null) {
      ch.sendMessage(msg).queue();
    }
  }

  private static String getOrFetchUid() throws IOException {
    if (cachedUid != null) return cachedUid;
    final String url = BASE_URL + "/bridge?auth=" + apiKey
        + "&player=" + PLAYER_NAME + "&platform=" + PLATFORM;
    final JsonObject root = get(url);
    final ApexPlayerData data = parsePlayerData(root);
    cachedUid = data.uid();
    return cachedUid;
  }

  private static ApexPlayerData parsePlayerData(final JsonObject root) {
    final JsonObject global = root.getAsJsonObject("global");
    final JsonObject rank = global != null ? global.getAsJsonObject("rank") : null;
    final JsonObject realtime = root.getAsJsonObject("realtime");

    final String uid = global != null && global.has("uid") ? global.get("uid").getAsString() : null;
    final String name = global != null && global.has("name") ? global.get("name").getAsString() : PLAYER_NAME;
    final String level = global != null && global.has("level") ? global.get("level").getAsString() : "?";
    final String rankName = rank != null && rank.has("rankName") ? rank.get("rankName").getAsString() : "Unranked";
    final int rankDiv = rank != null && rank.has("rankDiv") ? rank.get("rankDiv").getAsInt() : 0;
    final long rankScore = rank != null && rank.has("rankScore") ? rank.get("rankScore").getAsLong() : 0L;
    final String legend = realtime != null && realtime.has("selectedLegend")
        ? realtime.get("selectedLegend").getAsString() : "Unknown";
    final boolean online = realtime != null && realtime.has("isOnline")
        && realtime.get("isOnline").getAsInt() == 1;

    return new ApexPlayerData(uid, name, level, rankName, rankDiv, rankScore, legend, online);
  }

  private static JsonObject get(final String url) throws IOException {
    final String raw = getRaw(url);
    return parseLenient(raw).getAsJsonObject();
  }

  private static JsonElement parseLenient(final String raw) {
    final JsonReader reader = new JsonReader(new StringReader(raw));
    reader.setLenient(true);
    return JsonParser.parseReader(reader);
  }

  private static String getRaw(final String url) throws IOException {
    final Request req = new Request.Builder()
        .url(url)
        .header("Authorization", apiKey)
        .build();
    try (final Response resp = HTTP.newCall(req).execute()) {
      if (!resp.isSuccessful()) {
        throw new IOException("HTTP " + resp.code() + " from Apex API");
      }
      final String body = resp.body() != null ? resp.body().string() : "{}";
      return body;
    }
  }


  public record ApexPlayerData(
      String uid,
      String name,
      String level,
      String rankName,
      int rankDiv,
      long rankScore,
      String selectedLegend,
      boolean online
  ) {}

  public record ApexMatch(
      long timestamp,
      String legend,
      int placement,
      int rpGain,
      int kills,
      int damage
  ) {}
}
