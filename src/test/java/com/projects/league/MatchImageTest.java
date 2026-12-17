package com.projects.league;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MatchImageTest {

  private static final String[] ROLES = {"TOP", "JUNGLE", "MIDDLE", "BOTTOM", "UTILITY"};
  private static final String[] BLUE = {"Aatrox", "Qiyana", "Zed", "Kaisa", "Nami"};
  private static final String[] RED = {"Renekton", "Talon", "Ahri", "Viktor", "Velkoz"};

  private static final String ANALYSIS = String.join("\n",
      "@@PLAYER Member5",
      "-# -978g @10 vs Talon",
      "## 🛤️ Pathing",
      "- Aatrox was **+1.6k at 10** and you never went top.",
      "## 🛤️ Lane",
      "- lane was even.",
      "## ✅ Good",
      "- Aatrox was **+1.6k at 10** and you never went top.",
      "## 🩸 Deaths",
      "- **3:04:** Talon solo, top river. <:doakes_stare:123456>",
      "- **9:30:** dove tower.",
      "## 🎯 Fix",
      "**Grubs up + top winning -> path top.**",
      "",
      "@@GAME",
      "- **Draft:** the enemy had the late game.",
      "- **Carry:** zed 12/2/3.");

  private static final Map<String, MatchCard.Tracked> TRACKED =
      Map.of("p2", new MatchCard.Tracked("Emerald II", " -18 LP"));

  @BeforeEach
  void fakeEmoji() {
    ImpactScore.setEmojiTagsForTest(Map.of());
  }

  @AfterEach
  void reset() {
    ImpactScore.setEmojiTagsForTest(null);
  }

  @Test
  void untaggedAnalysisHasNoSpec() {
    assertNull(MatchImage.spec(match(), timeline(), "**Summary**\nold", TRACKED, null));
  }

  @Test
  void specCarriesHeaderTilesAndBoard() {
    final JsonObject spec = MatchImage.spec(match(), timeline(), ANALYSIS, TRACKED, "Emerald I");
    assertNotNull(spec);
    final JsonObject p = spec.getAsJsonArray("players").get(0).getAsJsonObject();
    assertEquals("Member5", p.get("name").getAsString());
    assertEquals("Qiyana", p.get("champion").getAsString());
    assertEquals("Emerald II", p.get("rank").getAsString());
    assertEquals("−18 LP", p.get("lp").getAsString());
    assertTrue(p.has("score"));
    assertTrue(p.get("place").getAsString().endsWith(" of 10"));

    final JsonArray tiles = p.getAsJsonArray("tiles");
    assertEquals("GOLD @14", tiles.get(0).getAsJsonObject().get("label").getAsString());
    // p2 has 100 less gold than lane opponent Talon (p7) every frame
    assertEquals("−100 vs Talon", tiles.get(0).getAsJsonObject().get("sub").getAsString());
    assertEquals("3:04", tiles.get(3).getAsJsonObject().get("value").getAsString());

    final JsonArray teams = spec.getAsJsonArray("teams");
    assertEquals("YOUR TEAM  ·  WIN", teams.get(0).getAsJsonObject().get("label").getAsString());
    assertEquals("ENEMY  ·  LOSS", teams.get(1).getAsJsonObject().get("label").getAsString());
    assertEquals(2, spec.getAsJsonArray("tracked").get(0).getAsInt());
    assertEquals(2, spec.getAsJsonArray("deaths").size());
    assertEquals("Nov 8, 1:12 PM EST", spec.get("when").getAsString());
  }

  @Test
  void boardRowsCarryFinalBuildWithLastSurvivingPurchaseTime() {
    final JsonObject spec = MatchImage.spec(match(), timeline(), ANALYSIS, TRACKED, null);
    JsonArray items = null;
    for (final var r : spec.getAsJsonArray("teams").get(0).getAsJsonObject()
        .getAsJsonArray("rows")) {
      if (r.getAsJsonObject().get("pid").getAsInt() == 2) {
        items = r.getAsJsonObject().getAsJsonArray("items");
      }
    }
    assertNotNull(items);
    // item0 3031 bought 7:00, undone, rebought 12:30; item1 3006 bought 5:00; trinket skipped.
    // Sorted by buy time, so the 5:00 boots come first.
    assertEquals(2, items.size());
    assertEquals(3006, items.get(0).getAsJsonObject().get("id").getAsInt());
    assertEquals("5:00", items.get(0).getAsJsonObject().get("t").getAsString());
    assertEquals(3031, items.get(1).getAsJsonObject().get("id").getAsInt());
    assertEquals("12:30", items.get(1).getAsJsonObject().get("t").getAsString());
  }

  @Test
  void itemWithNoPurchaseEventHasNoTime() {
    final JsonObject p = new JsonObject();
    p.addProperty("participantId", 1);
    p.addProperty("item0", 3042); // muramana: transforms, never bought
    final JsonArray items = MatchImage.items(p, new JsonArray());
    assertEquals(1, items.size());
    assertFalse(items.get(0).getAsJsonObject().has("t"));
  }

  @Test
  void supportUpgradeWithoutPurchaseTakesBountyDestroyTime() {
    final JsonObject p = new JsonObject();
    p.addProperty("participantId", 5);
    p.addProperty("item0", 3871); // zaz'zak: no purchase event, only bounty destroyed
    p.addProperty("item1", 3020);
    final JsonArray events = new JsonArray();
    events.add(event("ITEM_DESTROYED", 5, 3867, 884_112));
    events.add(event("ITEM_PURCHASED", 5, 3020, 600_000));
    events.add(event("ITEM_DESTROYED", 6, 3867, 100_000));
    final JsonObject frame = new JsonObject();
    frame.add("events", events);
    final JsonArray frames = new JsonArray();
    frames.add(frame);
    final JsonArray items = MatchImage.items(p, frames);
    assertEquals("10:00", items.get(0).getAsJsonObject().get("t").getAsString());
    assertEquals("14:44", items.get(1).getAsJsonObject().get("t").getAsString());
  }

  @Test
  void componentsAndBootsKeepTheirBuyTime() {
    final JsonObject p = new JsonObject();
    p.addProperty("participantId", 2);
    p.addProperty("item0", 1036); // long sword, a component
    p.addProperty("item1", 1001); // plain boots
    final JsonArray events = new JsonArray();
    events.add(event("ITEM_PURCHASED", 2, 1036, 65_000));
    events.add(event("ITEM_PURCHASED", 2, 1001, 420_500));
    final JsonObject frame = new JsonObject();
    frame.add("events", events);
    final JsonArray frames = new JsonArray();
    frames.add(frame);
    final JsonArray items = MatchImage.items(p, frames);
    assertEquals("1:05", items.get(0).getAsJsonObject().get("t").getAsString());
    assertEquals("7:00", items.get(1).getAsJsonObject().get("t").getAsString());
  }

  @Test
  void keptCopyOfARebuyComponentKeepsItsOwnBuyTime() {
    final JsonObject p = new JsonObject();
    p.addProperty("participantId", 4);
    p.addProperty("item0", 1036);
    p.addProperty("item1", 1028); // ruby crystal, two held
    p.addProperty("item2", 1028);
    final JsonArray events = new JsonArray();
    events.add(event("ITEM_PURCHASED", 4, 1036, 60_000));
    events.add(event("ITEM_PURCHASED", 4, 1028, 120_000));
    events.add(event("ITEM_PURCHASED", 4, 1036, 480_000));
    events.add(event("ITEM_DESTROYED", 4, 1036, 540_000));
    events.add(event("ITEM_PURCHASED", 4, 1028, 600_000));
    events.add(event("ITEM_PURCHASED", 4, 1028, 700_000));
    events.add(event("ITEM_SOLD", 4, 1028, 710_000));
    final JsonObject frame = new JsonObject();
    frame.add("events", events);
    final JsonArray frames = new JsonArray();
    frames.add(frame);
    final JsonArray items = MatchImage.items(p, frames);
    assertEquals("1:00", items.get(0).getAsJsonObject().get("t").getAsString());
    assertEquals("2:00", items.get(1).getAsJsonObject().get("t").getAsString());
    assertEquals("10:00", items.get(2).getAsJsonObject().get("t").getAsString());
  }

  @Test
  void itemsSortByBuyTimeFirstToLast() {
    final JsonObject p = new JsonObject();
    p.addProperty("participantId", 3);
    p.addProperty("item0", 3031); // bought last
    p.addProperty("item1", 6698); // no purchase logged, goes after the timed ones
    p.addProperty("item2", 1001); // bought first
    p.addProperty("item3", 3071); // bought second
    final JsonArray events = new JsonArray();
    events.add(event("ITEM_PURCHASED", 3, 1001, 60_000));
    events.add(event("ITEM_PURCHASED", 3, 3071, 900_000));
    events.add(event("ITEM_PURCHASED", 3, 3031, 1_500_000));
    final JsonObject frame = new JsonObject();
    frame.add("events", events);
    final JsonArray frames = new JsonArray();
    frames.add(frame);
    final JsonArray items = MatchImage.items(p, frames);
    assertEquals(1001, items.get(0).getAsJsonObject().get("id").getAsInt());
    assertEquals(3071, items.get(1).getAsJsonObject().get("id").getAsInt());
    assertEquals(3031, items.get(2).getAsJsonObject().get("id").getAsInt());
    assertEquals(6698, items.get(3).getAsJsonObject().get("id").getAsInt());
    assertFalse(items.get(3).getAsJsonObject().has("t"));
  }

  private static JsonObject event(final String type, final int pid, final int item,
      final long ts) {
    final JsonObject e = new JsonObject();
    e.addProperty("type", type);
    e.addProperty("participantId", pid);
    e.addProperty("itemId", item);
    e.addProperty("timestamp", ts);
    return e;
  }

  @Test
  void deathBulletsGetMapBadgesAndMarkdownIsStripped() {
    final JsonObject spec = MatchImage.spec(match(), timeline(), ANALYSIS, TRACKED, null);
    final JsonArray sections = spec.getAsJsonArray("players").get(0).getAsJsonObject()
        .getAsJsonArray("sections");
    assertEquals("Pathing", sections.get(0).getAsJsonObject().get("name").getAsString());
    final JsonArray deaths = sections.get(1).getAsJsonObject().getAsJsonArray("items");
    final JsonObject first = deaths.get(0).getAsJsonObject();
    assertEquals("3:04: Talon solo, top river.", first.get("text").getAsString());
    assertEquals(1, first.getAsJsonArray("badges").get(0).getAsInt());
    assertEquals(2, deaths.get(1).getAsJsonObject().getAsJsonArray("badges").get(0).getAsInt());
    assertTrue(sections.get(2).getAsJsonObject().get("fix").getAsBoolean());
    assertFalse(sections.get(0).getAsJsonObject().get("fix").getAsBoolean());
  }

  @Test
  void laneAndGoodSectionsAreDropped() {
    final JsonArray sections = MatchImage.spec(match(), timeline(), ANALYSIS, TRACKED, null)
        .getAsJsonArray("players").get(0).getAsJsonObject().getAsJsonArray("sections");
    assertEquals(3, sections.size());
    for (final var s : sections) {
      final String name = s.getAsJsonObject().get("name").getAsString();
      assertFalse(name.equals("Lane") || name.equals("Good"), name);
    }
    assertTrue(MatchImage.dropped("🛤️ Lane"));
    assertFalse(MatchImage.dropped("🩸 Deaths"));
  }

  @Test
  void gameBulletsSplitIntoLabelAndText() {
    final JsonArray game = MatchImage.gameItems("- **Draft:** red win.\n- **Carry:** zed\nloose");
    assertEquals("Draft", game.get(0).getAsJsonObject().get("label").getAsString());
    assertEquals("red win.", game.get(0).getAsJsonObject().get("text").getAsString());
    assertEquals("", game.get(2).getAsJsonObject().get("label").getAsString());
  }

  @Test
  void rendersAnAnimatedGifOffline() throws Exception {
    Assumptions.assumeTrue(pillowAvailable(), "python3 + Pillow not installed");
    final JsonObject spec = MatchImage.spec(match(), timeline(), ANALYSIS, TRACKED, null);
    final byte[] gif = MatchImage.runScript(spec, true);
    assertEquals("GIF8", new String(gif, 0, 4, java.nio.charset.StandardCharsets.US_ASCII));
    try (javax.imageio.stream.ImageInputStream in = javax.imageio.ImageIO.createImageInputStream(
        new java.io.ByteArrayInputStream(gif))) {
      final javax.imageio.ImageReader r = javax.imageio.ImageIO.getImageReaders(in).next();
      r.setInput(in);
      assertTrue(r.getNumImages(true) > 1, "score glow should animate");
      // later frames carry only the score patches on their own palette, the rest clear
      final org.w3c.dom.Node gce = ((org.w3c.dom.Element) r.getImageMetadata(1)
          .getAsTree("javax_imageio_gif_image_1.0"))
          .getElementsByTagName("GraphicControlExtension").item(0);
      assertEquals("TRUE", gce.getAttributes().getNamedItem("transparentColorFlag")
          .getNodeValue());
      final org.w3c.dom.Node lct = ((org.w3c.dom.Element) r.getImageMetadata(1)
          .getAsTree("javax_imageio_gif_image_1.0"))
          .getElementsByTagName("LocalColorTable").item(0);
      assertTrue(lct != null, "glow frame should have its own local palette");
    }
  }

  @Test
  void scoreOnlyCardRendersWithoutCoaching() throws Exception {
    Assumptions.assumeTrue(pillowAvailable(), "python3 + Pillow not installed");
    final JsonObject spec = MatchImage.spec(match(), timeline(),
        MatchCard.scoreOnlyAnalysis(List.of("Member5 (Qiyana)")), TRACKED, null);
    assertEquals(0, spec.getAsJsonArray("players").get(0).getAsJsonObject()
        .getAsJsonArray("sections").size());
    final byte[] gif = MatchImage.runScript(spec, true);
    assertEquals("GIF8", new String(gif, 0, 4, java.nio.charset.StandardCharsets.US_ASCII));
  }

  @Test
  void renderReturnsNullInsteadOfThrowing() {
    assertNull(MatchImage.render("not json", null, ANALYSIS, TRACKED, null));
  }

  private static boolean pillowAvailable() {
    try {
      final Process p = new ProcessBuilder("python3", "-c", "import PIL").start();
      return p.waitFor() == 0;
    } catch (final Exception e) {
      return false;
    }
  }

  // ── fixture ───────────────────────────────────────────────────────────────

  
  private static String match() {
    final JsonObject info = new JsonObject();
    info.addProperty("gameMode", "CLASSIC");
    info.addProperty("queueId", 420);
    info.addProperty("mapId", 11);
    info.addProperty("gameDuration", 1574);
    info.addProperty("gameStartTimestamp", 1794161520000L);    info.addProperty("gameVersion", "16.22.834.8910");
    final JsonArray parts = new JsonArray();
    for (int i = 0; i < 10; i++) {
      final boolean blue = i < 5;
      final JsonObject p = new JsonObject();
      p.addProperty("participantId", i + 1);
      p.addProperty("puuid", "p" + (i + 1));
      p.addProperty("riotIdGameName", i == 1 ? "Member5" : "player" + (i + 1));
      p.addProperty("championName", blue ? BLUE[i] : RED[i - 5]);
      p.addProperty("teamPosition", ROLES[i % 5]);
      p.addProperty("teamId", blue ? 100 : 200);
      p.addProperty("win", blue);
      p.addProperty("kills", 5);
      p.addProperty("deaths", i == 1 ? 2 : 5);
      p.addProperty("assists", 4);
      p.addProperty("totalDamageDealtToChampions", 15000 + i * 1000);
      p.addProperty("goldEarned", 11000);
      p.addProperty("totalMinionsKilled", 180);
      p.addProperty("neutralMinionsKilled", 10);
      p.addProperty("visionScore", 20);
      if (i == 1) {
        p.addProperty("item0", 3031);
        p.addProperty("item1", 3006);
        p.addProperty("item6", 3340);
      }
      parts.add(p);
    }
    info.add("participants", parts);
    final JsonArray teams = new JsonArray();
    for (final int id : new int[] {100, 200}) {
      final JsonObject t = new JsonObject();
      t.addProperty("teamId", id);
      final JsonObject ob = new JsonObject();
      final JsonObject drag = new JsonObject();
      drag.addProperty("kills", id == 100 ? 3 : 1);
      ob.add("dragon", drag);
      t.add("objectives", ob);
      teams.add(t);
    }
    info.add("teams", teams);
    final JsonObject root = new JsonObject();
    root.add("info", info);
    return root.toString();
  }

  /** 16 one-minute frames; p2 dies at 3:04 and 9:30. */
  private static String timeline() {
    final JsonArray frames = new JsonArray();
    for (int m = 0; m < 16; m++) {
      final JsonObject f = new JsonObject();
      f.addProperty("timestamp", m * 60_000L);
      final JsonObject pf = new JsonObject();
      for (int id = 1; id <= 10; id++) {
        final JsonObject p = new JsonObject();
        p.addProperty("participantId", id);
        p.addProperty("totalGold", 500 + m * 400 + (id == 2 ? 0 : 100));
        p.addProperty("minionsKilled", m * 6);
        p.addProperty("jungleMinionsKilled", 0);
        p.addProperty("xp", m * 400);
        p.addProperty("level", 1 + m / 2);
        pf.add(String.valueOf(id), p);
      }
      f.add("participantFrames", pf);
      final JsonArray events = new JsonArray();
      for (final long ms : List.of(184_000L, 570_000L)) {
        if (ms / 60_000 == m) {
          final JsonObject e = new JsonObject();
          e.addProperty("type", "CHAMPION_KILL");
          e.addProperty("timestamp", ms);
          e.addProperty("victimId", 2);
          e.addProperty("killerId", 7);
          final JsonObject pos = new JsonObject();
          pos.addProperty("x", 7000);
          pos.addProperty("y", 7000);
          e.add("position", pos);
          events.add(e);
        }
      }
      for (final long[] buy : new long[][] {{300_000L, 3006}, {420_000L, 3031},
          {720_000L, 3031}, {750_000L, 3031}}) {
        if (buy[0] / 60_000 == m) {
          final JsonObject e = new JsonObject();
          e.addProperty("type", "ITEM_PURCHASED");
          e.addProperty("timestamp", buy[0]);
          e.addProperty("participantId", 2);
          e.addProperty("itemId", buy[1]);
          events.add(e);
        }
      }
      if (m == 7) { // undo the 7:00 infinity edge right after buying it
        final JsonObject u = new JsonObject();
        u.addProperty("type", "ITEM_UNDO");
        u.addProperty("timestamp", 425_000L);
        u.addProperty("participantId", 2);
        u.addProperty("beforeId", 3031);
        u.addProperty("afterId", 0);
        events.add(u);
      }
      f.add("events", events);
      frames.add(f);
    }
    final JsonObject info = new JsonObject();
    info.add("frames", frames);
    final JsonObject root = new JsonObject();
    root.add("info", info);
    return root.toString();
  }

  @Test
  void cardWithNoScoresEncodesAsStillGif() throws Exception {
    Assumptions.assumeTrue(pillowAvailable(), "python3 + Pillow not installed");
    final Process p = new ProcessBuilder("python3", "-c",
        "import sys; sys.path.insert(0, 'scripts'); import render_match_card as r;"
            + " from PIL import Image;"
            + " d = r.encode(Image.new('RGB', (40, 30), (10, 20, 30)), [], 4);"
            + " assert d[:3] == b'GIF'; print('ok')")
        .redirectErrorStream(true).start();
    final String out = new String(p.getInputStream().readAllBytes()).strip();
    assertEquals(0, p.waitFor(), out);
    assertTrue(out.endsWith("ok"), out);
  }

  @Test
  void rendererGetsRoomForSlowIconFetches() {
    org.junit.jupiter.api.Assertions.assertTrue(MatchImage.TIMEOUT_S >= 240);
  }

  @Test
  void hangingDdragonCannotOutlastTheRenderTimeout() throws Exception {
    Assumptions.assumeTrue(pillowAvailable(), "python3 + Pillow not installed");
    final Process p = new ProcessBuilder("python3", "-c",
        "import sys; sys.path.insert(0, 'scripts'); import render_match_card as r;"
            + " r._net['dead'] = True;"
            + " assert r.fetch('http://10.255.255.1/x.png', 'never_cached_zz.png') is None;"
            + " print(r.NET_BUDGET_S)")
        .redirectErrorStream(true).start();
    final String out = new String(p.getInputStream().readAllBytes()).strip();
    assertEquals(0, p.waitFor(), out);
    assertTrue(Integer.parseInt(out) + 60 < MatchImage.TIMEOUT_S, out);
  }
}
