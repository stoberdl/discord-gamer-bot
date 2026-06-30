package com.projects.league;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LolalyticsClient {
  private static final Logger logger = LoggerFactory.getLogger(LolalyticsClient.class);

  private static final String MEGA = "https://a1.lolalytics.com/mega/";
  /** Day window; 30 = last 30 days, a robust current-meta sample. */
  private static final String PATCH = "30";
  private static final String TIER = "emerald_plus";
  private static final String QUEUE = "420";
  private static final String REGION = "all";
  private static final String UA =
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
      + "Chrome/120.0 Safari/537.36";

  /** Champions with fewer total games than this are flagged as a low/noisy sample. */
  private static final int LOW_SAMPLE_THRESHOLD = 10_000;
  /** Items appearing in fewer than this fraction of the champ's games are ignored as noise. */
  private static final double MIN_ITEM_SHARE = 0.02;
  private static final int MIN_ITEM_GAMES = 50;
  private static final int MAX_CORE_ITEMS = 8;
  private static final int MAX_EARLY_SETS = 5;

  private static final OkHttpClient HTTP = new OkHttpClient.Builder()
      .connectTimeout(Duration.ofSeconds(10))
      .readTimeout(Duration.ofSeconds(20))
      .build();

  private LolalyticsClient() {}

  /**
   * Fetches the optimal build for a champion in a given role and returns a formatted
   * text block, or {@code null} if the lookup failed (so analysis still proceeds).
   *
   * @param championName Riot championName (e.g. "Graves", "MonkeyKing")
   * @param teamPosition Riot teamPosition (TOP/JUNGLE/MIDDLE/BOTTOM/UTILITY)
   */
  public static String fetchBuild(final String championName, final String teamPosition) {
    final String slug = slug(championName);
    final String lane = lane(teamPosition);
    if (slug.isEmpty() || lane.isEmpty()) {
      logger.debug("[LOLALYTICS] skipping build fetch - unmapped champ/lane: {} {}",
          championName, teamPosition);
      return null;
    }
    logger.debug("[LOLALYTICS] fetching build for {} ({}) [slug={}, lane={}]",
        championName, teamPosition, slug, lane);
    try {
      final Optional<String> itemRaw = get("build-itemset", slug, lane);
      final Optional<String> earlyRaw = get("build-earlyset", slug, lane);
      if (itemRaw.isEmpty() && earlyRaw.isEmpty()) {
        logger.debug("[LOLALYTICS] no data returned for {} {}", championName, teamPosition);
        return null;
      }

      final StringBuilder sb = new StringBuilder();
      sb.append("LOLALYTICS OPTIMAL BUILD - ").append(championName)
          .append(" (").append(cap(lane)).append("), Emerald+, last ").append(PATCH)
          .append("d, ranked solo\n");

      // ── core / completed items ──────────────────────────────────────────
      int totalGames = 0;
      if (itemRaw.isPresent()) {
        final JsonObject root = JsonParser.parseString(itemRaw.get()).getAsJsonObject();
        if (root.has("itemSets") && root.getAsJsonObject("itemSets").has("itemSet1")) {
          final JsonArray set = root.getAsJsonObject("itemSets").getAsJsonArray("itemSet1");
          if (set.size() > 0) {
            totalGames = set.get(0).getAsJsonArray().get(1).getAsInt();
          }
          final int minGames = Math.max(MIN_ITEM_GAMES, (int) (totalGames * MIN_ITEM_SHARE));
          sb.append("Sample: ").append(totalGames).append(" games")
              .append(totalGames < LOW_SAMPLE_THRESHOLD
                  ? " (LOW SAMPLE <10k - treat build data as noisy)\n" : "\n");
          sb.append("Core/completed items (winrate, games; low-sample items dropped):\n");
          int shown = 0;
          for (int i = 0; i < set.size() && shown < MAX_CORE_ITEMS; i++) {
            final JsonArray e = set.get(i).getAsJsonArray();
            final int games = e.get(1).getAsInt();
            if (games < minGames) {
              continue;
            }
            final int wins = e.get(2).getAsInt();
            final double wr = games > 0 ? 100.0 * wins / games : 0;
            sb.append("- ").append(itemName(e.get(0).getAsString()))
                .append(String.format(Locale.US, " %.1f%% (%dg)%n", wr, games));
            shown++;
          }
        }
      }

      // ── early / starting item sequences (lane phase, power spikes) ───────
      if (earlyRaw.isPresent()) {
        final JsonObject root = JsonParser.parseString(earlyRaw.get()).getAsJsonObject();
        if (root.has("earlySet")) {
          final JsonArray sets = root.getAsJsonArray("earlySet");
          final int minGames = Math.max(MIN_ITEM_GAMES,
              (int) ((totalGames > 0 ? totalGames : sampleFromEarly(sets)) * MIN_ITEM_SHARE));
          sb.append("Early/starting item order (winrate, pickrate, games):\n");
          int shown = 0;
          for (int i = 0; i < sets.size() && shown < MAX_EARLY_SETS; i++) {
            final JsonArray e = sets.get(i).getAsJsonArray();
            final int games = e.get(3).getAsInt();
            if (games < minGames) {
              continue;
            }
            sb.append("- ").append(itemSequence(e.get(0).getAsString()))
                .append(String.format(Locale.US, " %.1f%% pr%.1f%% (%dg)%n",
                    e.get(1).getAsDouble(), e.get(2).getAsDouble(), games));
            shown++;
          }
        }
      }
      logger.debug("[LOLALYTICS] build block for {} {} ready ({} chars, {} sample games)",
          championName, teamPosition, sb.length(), totalGames);
      return sb.toString();
    } catch (final RuntimeException e) {
      logger.warn("[LOLALYTICS] build fetch failed for {} {}: {}",
          championName, teamPosition, e.getMessage());
      return null;
    }
  }

  private static int sampleFromEarly(final JsonArray sets) {
    int max = 0;
    for (int i = 0; i < sets.size(); i++) {
      max = Math.max(max, sets.get(i).getAsJsonArray().get(3).getAsInt());
    }
    return max;
  }

  private static Optional<String> get(final String ep, final String slug, final String lane) {
    final String url = MEGA + "?ep=" + ep + "&v=1&patch=" + PATCH + "&c=" + slug
        + "&lane=" + lane + "&tier=" + TIER + "&queue=" + QUEUE + "&region=" + REGION;
    final Request req = new Request.Builder()
        .url(url).header("User-Agent", UA).header("Referer", "https://lolalytics.com/").get().build();
    try (Response resp = HTTP.newCall(req).execute()) {
      final String body = resp.body() != null ? resp.body().string() : "";
      if (!resp.isSuccessful() || body.isBlank() || !body.startsWith("{")) {
        logger.debug("[LOLALYTICS] {} -> HTTP {} ({}b)", ep, resp.code(), body.length());
        return Optional.empty();
      }
      return Optional.of(body);
    } catch (final Exception e) {
      logger.debug("[LOLALYTICS] {} request failed: {}", ep, e.getMessage());
      return Optional.empty();
    }
  }

  // ── name / slug helpers ───────────────────────────────────────────────

  /** Riot championName -> lolalytics URL slug. */
  static String slug(final String championName) {
    if (championName == null) {
      return "";
    }
    final String lower = championName.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "");
    // Riot's internal name for Wukong is "MonkeyKing"; lolalytics uses "wukong".
    return "monkeyking".equals(lower) ? "wukong" : lower;
  }

  /** Riot teamPosition -> lolalytics lane. */
  static String lane(final String teamPosition) {
    if (teamPosition == null) {
      return "";
    }
    return switch (teamPosition.toUpperCase(Locale.US)) {
      case "TOP" -> "top";
      case "JUNGLE" -> "jungle";
      case "MIDDLE", "MID" -> "middle";
      case "BOTTOM", "BOT" -> "bottom";
      case "UTILITY", "SUPPORT" -> "support";
      default -> "";
    };
  }

  private static String cap(final String s) {
    return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  private static String itemSequence(final String combo) {
    final String[] ids = combo.split("_");
    final StringBuilder sb = new StringBuilder();
    for (int i = 0; i < ids.length; i++) {
      if (i > 0) {
        sb.append(" > ");
      }
      sb.append(itemName(ids[i]));
    }
    return sb.toString();
  }


  private static volatile Map<String, String> itemNames;

  private static String itemName(final String id) {
    final Map<String, String> names = items();
    final String name = names.get(id);
    return name != null ? name : "Item#" + id;
  }

  private static Map<String, String> items() {
    Map<String, String> local = itemNames;
    if (local != null) {
      return local;
    }
    synchronized (LolalyticsClient.class) {
      if (itemNames != null) {
        return itemNames;
      }
      local = loadItemNames();
      itemNames = local;
      return local;
    }
  }

  private static Map<String, String> loadItemNames() {
    final Map<String, String> map = new HashMap<>();
    try {
      final String version = ddragonVersion();
      final Request req = new Request.Builder()
          .url("https://ddragon.leagueoflegends.com/cdn/" + version + "/data/en_US/item.json")
          .get().build();
      try (Response resp = HTTP.newCall(req).execute()) {
        final String body = resp.body() != null ? resp.body().string() : "";
        final JsonObject data = JsonParser.parseString(body).getAsJsonObject()
            .getAsJsonObject("data");
        for (final String id : data.keySet()) {
          map.put(id, data.getAsJsonObject(id).get("name").getAsString());
        }
      }
      logger.info("[LOLALYTICS] loaded {} item names from ddragon {}", map.size(), version);
    } catch (final Exception e) {
      logger.warn("[LOLALYTICS] could not load ddragon item names: {}", e.getMessage());
    }
    return map;
  }

  private static String ddragonVersion() {
    try {
      final Request req = new Request.Builder()
          .url("https://ddragon.leagueoflegends.com/api/versions.json").get().build();
      try (Response resp = HTTP.newCall(req).execute()) {
        final String body = resp.body() != null ? resp.body().string() : "";
        return JsonParser.parseString(body).getAsJsonArray().get(0).getAsString();
      }
    } catch (final Exception e) {
      return "16.13.1";
    }
  }
}
