package com.projects.overwatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class OverwatchCardTest {

  private static final String REPORT = """
      {"name":"Player7","avatar":"https://x/av.png","namecard":"https://x/nc.png",
       "modes":[{"mode":"quickplay","games":1,"wins":1,
         "stats":{"eliminations":30,"deaths":7,"hero_damage_done":15618,"time_played":781},
         "heroes":[{"hero":"mercy","seconds":40},{"hero":"shion","seconds":336}]}],
       "rank_changes":[],"endorsement":2,"title":"Shadow Dancer",
       "rank_badges":{"damage":{"label":"Platinum 5","icon":"https://x/plat.png"},
                      "support":{"label":"Gold 1","icon":"https://x/gold.png"}}}""";

  private static JsonObject hero(final String key) {
    final JsonObject h = new JsonObject();
    h.addProperty("name", key.substring(0, 1).toUpperCase() + key.substring(1));
    h.addProperty("role", "shion".equals(key) ? "damage" : "support");
    h.addProperty("portrait", "https://x/" + key + ".png");
    return h;
  }

  private static JsonObject spec() {
    return OverwatchCard.spec(List.of(JsonParser.parseString(REPORT).getAsJsonObject()),
        OverwatchCardTest::hero, k -> "https://x/bg_" + k + ".png");
  }

  @Test
  void specCarriesHeroPortraitsMostPlayedFirst() {
    final JsonObject row = spec().getAsJsonArray("rows").get(0).getAsJsonObject();
    final JsonObject main = row.getAsJsonArray("heroes").get(0).getAsJsonObject();
    assertEquals("Shion", main.get("name").getAsString());
    assertEquals("https://x/shion.png", main.get("portrait").getAsString());
    assertEquals("damage", main.get("role").getAsString());
    assertEquals("https://x/av.png", row.get("avatar").getAsString());
    assertEquals("WIN", row.get("result").getAsString());
  }

  @Test
  void rowCarriesRankForMainRoleEndorsementAndHeroTime() {
    final JsonObject row = spec().getAsJsonArray("rows").get(0).getAsJsonObject();
    assertEquals("Platinum 5", row.getAsJsonObject("rank").get("label").getAsString());
    assertEquals(2, row.get("endorsement").getAsInt());
    assertEquals("Shadow Dancer", row.get("title").getAsString());
    assertEquals("5:36", row.getAsJsonArray("heroes").get(0).getAsJsonObject()
        .get("time").getAsString());
  }

  @Test
  void rankBadgesReadDivisionAndIconPcFirst() {
    final JsonObject summary = JsonParser.parseString("""
        {"competitive":{"pc":{"damage":{"division":"platinum","tier":5,
          "rank_icon":"https://x/plat.png"},"tank":null},
          "console":{"damage":{"division":"bronze","tier":2,"rank_icon":"b"}}}}""")
        .getAsJsonObject();
    final JsonObject badges = OverwatchTracker.rankBadges(summary);
    assertEquals("Platinum 5", badges.getAsJsonObject("damage").get("label").getAsString());
    assertFalse(badges.has("tank"));
  }

  @Test
  void bannerIsMainHeroArtAndFooterSaysNoMap() {
    final JsonObject spec = spec();
    assertEquals("https://x/bg_shion.png", spec.get("banner_url").getAsString());
    assertEquals("VICTORY", spec.get("result").getAsString());
    assertEquals("QUICKPLAY", spec.get("mode_label").getAsString());
    assertTrue(spec.get("footer").getAsString().contains("map n/a"));
  }

  @Test
  void statTilesFormatTimeAndThousands() {
    final JsonObject row = spec().getAsJsonArray("rows").get(0).getAsJsonObject();
    final String tiles = row.getAsJsonArray("stats").toString();
    assertTrue(tiles.contains("15,618"));
    assertTrue(tiles.contains("13:01"));
  }

  @Test
  void sameMatchIsNotRepostedInsideCooldown() {
    OverwatchTracker.markPosted("game-a", 1_000L);
    assertTrue(OverwatchTracker.isRecentRepeat("game-a", 2_000L));
    assertFalse(OverwatchTracker.isRecentRepeat("game-b", 2_000L));
    assertFalse(OverwatchTracker.isRecentRepeat("game-a",
        1_000L + OverwatchTracker.REPOST_COOLDOWN_MS));
  }

  @Test
  void rendersAPngOffline() throws Exception {
    Assumptions.assumeTrue(pillowAvailable(), "python3 + Pillow not installed");
    final byte[] png = OverwatchCard.runScript(spec(), true);
    assertEquals((byte) 0x89, png[0]);
    assertEquals("PNG", new String(png, 1, 3, java.nio.charset.StandardCharsets.US_ASCII));
  }

  private static boolean pillowAvailable() {
    try {
      return new ProcessBuilder("python3", "-c", "import PIL").start().waitFor() == 0;
    } catch (final Exception e) {
      return false;
    }
  }
}
