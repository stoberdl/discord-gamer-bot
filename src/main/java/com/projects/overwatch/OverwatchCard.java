package com.projects.overwatch;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.projects.botconfig.AppPaths;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The finished-match post as one PNG: banner with the main hero's art, result and mode, then one
 * row per tracked player per mode with hero portraits, avatar and stat tiles. Java builds a plain
 * JSON spec ({@link #spec}) and {@code scripts/render_ow_card.py} paints it with Pillow.
 * {@link #render} returns null on any failure so the tracker falls back to the embed.
 *
 */
public final class OverwatchCard {
  private static final Logger logger = LoggerFactory.getLogger(OverwatchCard.class);
  static final String SCRIPT = "scripts/render_ow_card.py";
  private static final long TIMEOUT_S = 60;

  private OverwatchCard() {}

  /** Renders the PNG, or null if anything fails. Never throws. */
  public static byte[] render(final List<JsonObject> reports,
      final Function<String, JsonObject> heroInfo, final Function<String, String> bannerUrl) {
    try {
      return runScript(spec(reports, heroInfo, bannerUrl), false);
    } catch (final Exception e) {
      logger.warn("[OW] image card failed, falling back to embed: {}", e.toString());
      return null;
    }
  }

  /**
   * The JSON the renderer paints. {@code heroInfo} maps a hero key to {name, role, portrait}
   * (null when unknown); {@code bannerUrl} maps the main hero key to its background art.
   */
  static JsonObject spec(final List<JsonObject> reports,
      final Function<String, JsonObject> heroInfo, final Function<String, String> bannerUrl) {
    long totalGames = 0;
    long totalWins = 0;
    boolean anyRanked = false;
    String mainHero = null;
    long mainSeconds = -1;
    String namecard = "";
    final JsonArray rows = new JsonArray();
    for (final JsonObject r : reports) {
      if (namecard.isEmpty()) {
        namecard = str(r, "namecard");
      }
      for (final JsonElement mEl : r.getAsJsonArray("modes")) {
        final JsonObject m = mEl.getAsJsonObject();
        final long games = m.get("games").getAsLong();
        final long wins = m.get("wins").getAsLong();
        totalGames += games;
        totalWins += wins;
        final boolean ranked = "competitive".equals(m.get("mode").getAsString());
        anyRanked |= ranked;

        final JsonObject row = new JsonObject();
        row.addProperty("name", r.get("name").getAsString());
        row.addProperty("avatar", str(r, "avatar"));
        final JsonArray heroes = new JsonArray();
        final List<JsonObject> played = new ArrayList<>();
        m.getAsJsonArray("heroes").forEach(h -> played.add(h.getAsJsonObject()));
        played.sort((a, b) -> Long.compare(b.get("seconds").getAsLong(),
            a.get("seconds").getAsLong()));
        for (final JsonObject h : played) {
          final String key = h.get("hero").getAsString();
          final JsonObject info = heroInfo.apply(key);
          final JsonObject hero = new JsonObject();
          hero.addProperty("key", key);
          hero.addProperty("name", info != null ? str(info, "name") : key);
          hero.addProperty("role", info != null ? str(info, "role") : "");
          hero.addProperty("portrait", info != null ? str(info, "portrait") : "");
          hero.addProperty("time", mmss(h.get("seconds").getAsLong()));
          heroes.add(hero);
          if (h.get("seconds").getAsLong() > mainSeconds) {
            mainSeconds = h.get("seconds").getAsLong();
            mainHero = key;
          }
        }
        row.add("heroes", heroes);
        row.addProperty("title", str(r, "title"));
        if (r.has("endorsement")) {
          row.addProperty("endorsement", r.get("endorsement").getAsInt());
        }
        // rank badge for the role they mostly played this match (or open queue)
        final JsonObject badges = r.has("rank_badges") && r.get("rank_badges").isJsonObject()
            ? r.getAsJsonObject("rank_badges") : new JsonObject();
        final String role = heroes.isEmpty() ? ""
            : heroes.get(0).getAsJsonObject().get("role").getAsString();
        if (badges.has(role)) {
          row.add("rank", badges.get(role));
        } else if (badges.has("open")) {
          row.add("rank", badges.get("open"));
        }
        row.addProperty("result", games == 1 ? (wins == 1 ? "WIN" : "LOSS")
            : wins + "W - " + (games - wins) + "L");
        row.addProperty("result_color", games == wins ? "#43B581"
            : wins == 0 ? "#F04747" : "#FAA61A");
        row.add("stats", tiles(m.getAsJsonObject("stats")));
        final List<String> extra = new ArrayList<>();
        extra.add(ranked ? "ranked" : "quickplay");
        if (games > 1) {
          extra.add(games + " games summed");
        }
        r.getAsJsonArray("rank_changes").forEach(rc -> extra.add(rc.getAsString()));
        row.addProperty("extra", String.join("  ·  ", extra));
        rows.add(row);
      }
    }
    final boolean allWon = totalWins == totalGames;
    final boolean allLost = totalWins == 0;
    final JsonObject spec = new JsonObject();
    spec.addProperty("mode_label", anyRanked ? "RANKED" : "QUICKPLAY");
    spec.addProperty("result", totalGames == 1 ? (allWon ? "VICTORY" : "DEFEAT")
        : totalWins + "W - " + (totalGames - totalWins) + "L");
    spec.addProperty("subtitle", totalGames == 1 ? "match finished"
        : totalGames + " matches finished since last check");
    spec.addProperty("color", allWon ? "#43B581" : allLost ? "#F04747" : "#FAA61A");
    spec.addProperty("banner_url", mainHero == null ? "" : nz(bannerUrl.apply(mainHero)));
    spec.addProperty("namecard_url", namecard);
    spec.add("rows", rows);
    spec.addProperty("footer", "tracked players only  ·  map n/a, blizzard exposes no match "
        + "history  ·  stats are career deltas, may lag a few min");
    return spec;
  }

  private static JsonArray tiles(final JsonObject s) {
    final JsonArray out = new JsonArray();
    for (final String[] kv : new String[][] {
        {"eliminations", "Elims"}, {"deaths", "Deaths"}, {"assists", "Assists"},
        {"final_blows", "Final blows"}, {"solo_kills", "Solo kills"},
        {"hero_damage_done", "Damage"}, {"healing_done", "Healing"},
        {"damage_blocked", "Blocked"}, {"objective_kills", "Obj kills"},
        {"objective_time", "Obj time"}, {"multikills", "Multikills"},
        {"environmental_kills", "Env kills"}, {"time_played", "Played"}}) {
      if (out.size() >= 15 || !s.has(kv[0])) {
        continue;
      }
      final long v = s.get(kv[0]).getAsLong();
      final JsonObject t = new JsonObject();
      t.addProperty("label", kv[1]);
      t.addProperty("value", kv[0].endsWith("_time") || "time_played".equals(kv[0])
          ? mmss(v) : String.format(Locale.US, "%,d", v));
      out.add(t);
    }
    return out;
  }

  /** Runs the python renderer on {@code spec}; offline skips all downloads (tests). */
  static byte[] runScript(final JsonObject spec, final boolean offline) throws Exception {
    final File script = new File(AppPaths.PROJECT_DIR, SCRIPT);
    final File in = File.createTempFile("ow_card_", ".json");
    final File out = File.createTempFile("ow_card_", ".png");
    final File log = File.createTempFile("ow_card_", ".log");
    try {
      Files.writeString(in.toPath(), spec.toString(), StandardCharsets.UTF_8);
      final List<String> cmd = new ArrayList<>(List.of("python3", script.getAbsolutePath(),
          in.getAbsolutePath(), out.getAbsolutePath(),
          new File(System.getProperty("java.io.tmpdir"), "gamer-bot-ow").getAbsolutePath()));
      if (offline) {
        cmd.add("--offline");
      }
      final ProcessBuilder pb = new ProcessBuilder(cmd);
      pb.redirectErrorStream(true);
      pb.redirectOutput(log);
      final Process p = pb.start();
      if (!p.waitFor(TIMEOUT_S, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        throw new IllegalStateException("renderer timed out after " + TIMEOUT_S + "s");
      }
      if (p.exitValue() != 0) {
        throw new IllegalStateException("renderer exit " + p.exitValue() + ": "
            + Files.readString(log.toPath()).strip());
      }
      final byte[] png = Files.readAllBytes(out.toPath());
      if (png.length < 100) {
        throw new IllegalStateException("renderer wrote " + png.length + " bytes");
      }
      return png;
    } finally {
      in.delete();
      out.delete();
      log.delete();
    }
  }

  private static String mmss(final long seconds) {
    return seconds / 60 + ":" + String.format(Locale.US, "%02d", seconds % 60);
  }

  private static String nz(final String s) {
    return s == null ? "" : s;
  }

  private static String str(final JsonObject o, final String key) {
    return o.has(key) && !o.get(key).isJsonNull() && o.get(key).isJsonPrimitive()
        ? o.get(key).getAsString().trim() : "";
  }
}
