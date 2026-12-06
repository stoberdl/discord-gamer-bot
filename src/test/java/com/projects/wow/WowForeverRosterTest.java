package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WowForeverRosterTest {

  private static JsonObject json(final String s) {
    return JsonParser.parseString(s).getAsJsonObject();
  }

  private static final String PROFILE = "{\"name\":\"Booty\",\"surname\":\"Full\",\"level\":11,"
      + "\"race\":{\"name\":\"Night Elf\",\"id\":4},\"character_class\":{\"name\":\"Hunter\",\"id\":3},"
      + "\"equipped_item_level\":1,\"last_login_timestamp\":1793849827000}";
  private static final String SPECS = "{\"specialization_groups\":[{\"is_active\":true,"
      + "\"specializations\":[{\"specialization\":{\"name\":\"Marksmanship\",\"id\":163},"
      + "\"spent_points\":1},{\"specialization\":{\"name\":\"Survival\",\"id\":164},"
      + "\"spent_points\":0}]}]}";

  @Test
  void slugJoinsNameAndSurname() {
    assertEquals("purrscilla-clawmydia", WowForeverApi.slug("Purrscilla Clawmydia"));
    assertEquals("booty-full", WowForeverApi.slug(" Booty  Full "));
  }

  @Test
  void parsePicksTreeWithMostPoints() {
    final var c = WowForeverRoster.parse("x", json(PROFILE), json(SPECS));
    assertTrue(c.visible());
    assertEquals("Booty Full", c.name());
    assertEquals(11, c.level());
    assertEquals("Marksmanship", c.spec());
    assertEquals(163, c.specId());
    assertEquals("Night Elf", c.race());
  }

  @Test
  void noPointsSpentMeansNoSpec() {
    final var c = WowForeverRoster.parse("x", json(PROFILE),
        json("{\"specialization_groups\":[{\"is_active\":true}]}"));
    assertNull(c.spec());
  }

  @Test
  void emojiNamesMatchUploadedOnes() {
    assertEquals("wow_feral", WowForeverRoster.specEmojiName("Feral Combat"));
    assertEquals("wow_marksmanship", WowForeverRoster.specEmojiName("Marksmanship"));
    assertEquals("wow_nightelf", WowForeverRoster.emojiName("Night Elf"));
  }

  @Test
  void classTextIsColouredAnsi() {
    final var c = WowForeverRoster.parse("x", json(PROFILE), json(SPECS));
    final String block = WowForeverRoster.classBlock(c);
    assertTrue(block.startsWith("```ansi\n\u001b[0;32mLv 11 Marksmanship Hunter"), block);
    assertEquals("0;31", WowForeverRoster.ansiColor("Druid"));
  }

  @Test
  void embedGroupsByOwnerKeepsUnseenAndUsesSpecIcon() {
    final var owners = WowForeverRoster.parseRoster(
        "{\"owners\":[{\"owner\":\"member5\",\"characters\":[\"Booty Full\"]},"
            + "{\"owner\":\"owner\",\"characters\":[\"Tugnar Stormstroke\"]}]}");
    final var booty = WowForeverRoster.parse("Booty Full", json(PROFILE), json(SPECS));
    final var embed = WowForeverRoster.buildEmbed(owners,
        Map.of("member5", List.of(booty),
            "owner", List.of(WowForeverRoster.Char.unseen("Tugnar Stormstroke"))),
        Map.of("wow_marksmanship", "<:wow_marksmanship:1>", "wow_hunter", "<:wow_hunter:2>",
            "wow_nightelf", "<:wow_nightelf:3>"),
        Instant.ofEpochSecond(100));
    assertEquals("member5", embed.getFields().get(0).getName());
    final String v = embed.getFields().get(0).getValue();
    assertTrue(v.startsWith("<:wow_marksmanship:1><:wow_nightelf:3> **Booty Full**"), v);
    assertFalse(v.contains("<:wow_hunter:2>"));
    assertFalse(v.contains("@"));
    assertTrue(embed.getFields().get(1).getValue().contains("Tugnar Stormstroke** · not visible yet"));
  }

  @Test
  void setBonusCountsWornPiecesAndActiveBonusesOncePerSet() {
    final String set = "{\"item_set\":{\"name\":\"Defias Leather\",\"id\":161},\"items\":["
        + "{\"item\":{\"id\":1},\"is_equipped\":true},{\"item\":{\"id\":2},\"is_equipped\":true},"
        + "{\"item\":{\"id\":3}},{\"item\":{\"id\":4}},{\"item\":{\"id\":5}}],\"effects\":["
        + "{\"display_string\":\"(2) Set: +5 Arcane Resistance.\",\"required_count\":2},"
        + "{\"display_string\":\"(3) Set: +15 Attack Power.\",\"required_count\":3}]}";
    final var eq = json("{\"equipped_items\":[{\"item\":{\"id\":1},\"set\":" + set + "},"
        + "{\"item\":{\"id\":2},\"set\":" + set + "},{\"item\":{\"id\":9}}]}");
    final var d = WowForeverRoster.details(json(PROFILE), eq, null, null);
    assertEquals(1, d.sets().size(), "one set, not one per piece");
    final var s = d.sets().get(0);
    assertEquals("Defias Leather", s.name());
    assertEquals(2, s.have());
    assertEquals(5, s.total());
    assertEquals(List.of("+5 Arcane Resistance."), s.active());
    assertEquals(0, WowForeverRoster.details(json(PROFILE), json("{\"equipped_items\":[]}"),
        null, null).sets().size());
  }

  @Test
  void cardCarriesStatsGearAndProfessionsAndKeepsUnseen() {
    final var p = json(PROFILE);
    p.add("gender", json("{\"name\":\"Female\"}"));
    p.add("faction", json("{\"name\":\"Alliance\"}"));
    final var eq = json("{\"equipped_items\":[{\"item\":{\"id\":15479},"
        + "\"slot\":{\"type\":\"HEAD\",\"name\":\"Head\"},\"name\":\"Rugged Cap\","
        + "\"stats\":[{\"display\":{\"display_string\":\"+8 Attack Power\"}}],"
        + "\"enchantments\":[{\"display_string\":\"Enchanted: Armor +20\"}],"
        + "\"quality\":{\"type\":\"UNCOMMON\"}}]}");
    final var st = json("{\"health\":226,\"power\":330,\"power_type\":{\"name\":\"Mana\"},"
        + "\"strength\":{\"effective\":21},\"agility\":{\"effective\":41},"
        + "\"armor\":{\"effective\":231},\"attack_power\":64}");
    final var pr = json("{\"primaries\":[{\"profession\":{\"name\":\"Skinning\"},"
        + "\"tiers\":[{\"skill_points\":44,\"max_skill_points\":75}]}]}");
    final var booty = WowForeverRoster.parse("Booty Full", p, json(SPECS), eq, st, pr);
    final var owners = WowForeverRoster.parseRoster(
        "{\"owners\":[{\"owner\":\"member2\",\"characters\":[\"Jessica Breach\",\"Booty Full\"]}]}");
    final var card = WowForeverRoster.buildCard(owners,
        Map.of("member2", List.of(WowForeverRoster.Char.unseen("Jessica Breach"), booty)),
        id -> "https://icon/" + id, id -> "https://spec/" + id, n -> "https://render/" + n,
        Instant.ofEpochSecond(100));
    assertEquals("wow_roster", card.get("template").getAsString());
    final var chars = card.getAsJsonArray("owners").get(0).getAsJsonObject().getAsJsonArray("chars");
    final var b = chars.get(0).getAsJsonObject();
    assertEquals("Booty Full", b.get("name").getAsString(), "visible first");
    assertEquals(226, b.get("hp").getAsInt());
    assertEquals("Mana", b.get("power_type").getAsString());
    assertEquals(41, b.get("agi").getAsInt());
    assertEquals(231, b.get("armor").getAsInt());
    assertEquals("Female", b.get("gender").getAsString());
    assertEquals("https://spec/163", b.get("spec_icon").getAsString());
    assertEquals("https://render/Booty Full", b.get("render").getAsString());
    final var g = b.getAsJsonArray("gear").get(0).getAsJsonObject();
    assertEquals("https://icon/15479", g.get("icon").getAsString());
    assertEquals("UNCOMMON", g.get("quality").getAsString());
    assertEquals(15479, g.get("id").getAsInt(), "character screen needs the item id");
    assertEquals("Head", g.get("slot").getAsString());
    assertEquals("Rugged Cap", g.get("name").getAsString());
    assertEquals("+8 Attack Power", g.getAsJsonArray("stats").get(0).getAsString(), "rolled stats");
    assertEquals("Enchanted: Armor +20", g.getAsJsonArray("enchants").get(0).getAsString());
    assertEquals(44, b.getAsJsonArray("profs").get(0).getAsJsonObject().get("cur").getAsInt());
    final var j = chars.get(1).getAsJsonObject();
    assertEquals("Jessica Breach", j.get("name").getAsString());
    assertFalse(j.get("visible").getAsBoolean());
    assertFalse(card.toString().contains("@"));
  }

  
  @Test
  void cardHidesCharsNotSeenForTwoWeeks() {
    final Instant now = Instant.parse("2026-12-06T12:00:00Z");
    final long day = 86_400_000L;
    final var fresh = new WowForeverRoster.Char("Fresh", true, 20, "Rogue", "Human", null, 0, 0,
        now.toEpochMilli() - 13 * day, null, null);
    final var old = new WowForeverRoster.Char("Old", true, 20, "Rogue", "Human", null, 0, 0,
        now.toEpochMilli() - 15 * day, null, null);
    final var gone = new WowForeverRoster.Char("Gone", true, 13, "Mage", "Human", null, 0, 0,
        now.toEpochMilli() - 17 * day, null, null);
    final var owners = WowForeverRoster.parseRoster("{\"owners\":[{\"owner\":\"a\","
        + "\"characters\":[\"Fresh\",\"Old\",\"Unseen\"]},{\"owner\":\"b\","
        + "\"characters\":[\"Gone\"]}]}");
    final var card = WowForeverRoster.buildCard(owners,
        Map.of("a", List.of(fresh, old, WowForeverRoster.Char.unseen("Unseen")), "b", List.of(gone)),
        id -> "i", id -> "s", n -> "r", now);
    final var os = card.getAsJsonArray("owners");
    assertEquals(1, os.size(), "owner with only stale chars drops off");
    final String json = os.toString();
    assertTrue(json.contains("Fresh") && json.contains("Unseen"));
    assertFalse(json.contains("\"Old\""));
  }

  @Test
  void refreshesEveryThirtyMinutes() {
    assertEquals(1800, WowForeverRoster.REFRESH_SECONDS);
  }

  @Test
  void timeoutFallsBackToLastGoodPanel() {
    final WowForeverRoster.Char good = WowForeverRoster.parse("Booty Full", json(PROFILE), json(SPECS));
    assertEquals(good, WowForeverRoster.orLastGood("Booty Full", Map.of("Booty Full", good)));
    assertFalse(WowForeverRoster.orLastGood("Nobody", Map.of()).visible());
  }

  @Test
  void failedScheduledRenderKeepsPinnedImage() {
    assertTrue(WowForeverRoster.keepLastImage(false, true, "123"));
    assertFalse(WowForeverRoster.keepLastImage(true, true, "123"), "/wow still reposts");
    assertFalse(WowForeverRoster.keepLastImage(false, false, "123"), "embed post gets updated");
    assertFalse(WowForeverRoster.keepLastImage(false, true, null));
  }

  @Test
  void movesDownOnlyAfterTwoHoursAndEnoughChat() {
    final long hour = WowForeverRoster.REPOST_SECONDS * 1000;
    final int min = WowForeverRoster.SCREEN_PX;
    assertFalse(WowForeverRoster.dueForRepost(hour / 2, 0, min), "one hour: edit only");
    assertFalse(WowForeverRoster.dueForRepost(hour, 0, min - 1), "quiet chat: edit only");
    assertTrue(WowForeverRoster.dueForRepost(hour, 0, min), "two hours + buried: repost");
  }

  @Test
  void scheduledMoveNeedsACharacterChangeButSlashAlwaysMoves() {
    final var a = WowForeverRoster.Char.unseen("Purrscilla");
    final var b = new WowForeverRoster.Char("Purrscilla", true, 33, "Druid", "Night Elf", null,
        0, 30, 1_000L, null, null);
    final String s1 = WowForeverRoster.charState(Map.of("owner", List.of(a)));
    final String s2 = WowForeverRoster.charState(Map.of("owner", List.of(b)));
    final String later = WowForeverRoster.charState(Map.of("owner", List.of(
        new WowForeverRoster.Char("Purrscilla", true, 33, "Druid", "Night Elf", null,
            0, 30, 2_000L, null, null))));
    assertEquals(s2, WowForeverRoster.charState(Map.of("owner", List.of(b))), "stable");
    assertFalse(WowForeverRoster.changedSinceMove(false, s2, s2), "nothing changed: stay");
    assertTrue(WowForeverRoster.changedSinceMove(false, s2, s1), "level up: move");
    assertTrue(WowForeverRoster.changedSinceMove(false, later, s2), "new logout: move");
    assertTrue(WowForeverRoster.changedSinceMove(true, s2, s2), "/wow always moves");
    assertTrue(WowForeverRoster.changedSinceMove(false, s2, null), "no record yet: move");
  }

  @Test
  void moveDownPauseHoldsUntilItsEndTime() {
    assertTrue(WowForeverRoster.paused(1_000, 2_000), "before the end: paused");
    assertFalse(WowForeverRoster.paused(2_000, 2_000), "at the end: moves again");
    assertFalse(WowForeverRoster.paused(1_000, 0), "no pause file: not paused");
  }

  @Test
  void buriedIsAboutAScreenNotAMessageCount() {
    final List<int[]> none = List.of();
    final int screen = WowForeverRoster.SCREEN_PX;
    // Four one-liners from two people: the roster is still in view.
    final var shortChat = List.of(
        new WowForeverRoster.Shape("a", "lol", none, 0),
        new WowForeverRoster.Shape("b", "ya same", none, 0),
        new WowForeverRoster.Shape("a", "ok", none, 0),
        new WowForeverRoster.Shape("b", "gn", none, 0));
    assertTrue(WowForeverRoster.estimateHeightPx(shortChat) < screen);
    // Four messages with a very long AI answer: buried (one 2500-char answer no longer is).
    final var longChat = List.of(
        new WowForeverRoster.Shape("a", "r what spec", none, 0),
        new WowForeverRoster.Shape("bot", "x".repeat(4500), none, 0),
        new WowForeverRoster.Shape("a", "ty", none, 0),
        new WowForeverRoster.Shape("b", "nice", none, 0));
    assertTrue(WowForeverRoster.estimateHeightPx(longChat) >= screen);
    assertTrue(WowForeverRoster.estimateHeightPx(List.of(
        new WowForeverRoster.Shape("a", "", List.of(new int[] {2000, 2400}), 0),
        new WowForeverRoster.Shape("b", "", List.of(new int[] {1080, 1920}), 0))) < screen);
    final var images = List.of(
        new WowForeverRoster.Shape("a", "", List.of(new int[] {2000, 2400}), 0),
        new WowForeverRoster.Shape("b", "", List.of(new int[] {1080, 1920}), 0),
        new WowForeverRoster.Shape("a", "", List.of(new int[] {1080, 1920}), 0));
    assertTrue(WowForeverRoster.estimateHeightPx(images) >= screen);
    // Same author in a row only pays the name header once.
    assertTrue(WowForeverRoster.estimateHeightPx(List.of(
        new WowForeverRoster.Shape("a", "hi", none, 0),
        new WowForeverRoster.Shape("a", "hi", none, 0)))
        < WowForeverRoster.estimateHeightPx(List.of(
        new WowForeverRoster.Shape("a", "hi", none, 0),
        new WowForeverRoster.Shape("b", "hi", none, 0))));
  }

  @Test
  void moveDecisionSaysWhatItMeasuredAndRepostClockComesFromThePostId() {
    final long h = 3_600_000L;
    assertEquals("staying put: chat under it ~1200/1170px, 61/120 min since last move",
        WowForeverRoster.moveDecision(10 * h + 61 * 60_000, 10 * h, 1200));
    assertEquals("moving down: chat under it ~1200/1170px, 121/120 min since last move",
        WowForeverRoster.moveDecision(10 * h + 121 * 60_000, 10 * h, 1200));
    assertEquals("staying put: chat under it ~800/1170px, 180/120 min since last move",
        WowForeverRoster.moveDecision(13 * h, 10 * h, 800));
    assertEquals(java.time.LocalDate.of(2026, 11, 13), java.time.Instant.ofEpochMilli(
        WowForeverRoster.postedAtMs("1570589009510400064")).atZone(java.time.ZoneOffset.UTC).toLocalDate());
  }

  @Test
  void rosterImageGetsASlimCardThatFitsOneCommandLineArgument() {
    final StringBuilder nodes = new StringBuilder();
    for (int i = 0; i < 20; i++) {
      if (i > 0) nodes.append(',');
      nodes.append("{\"name\":\"Talent ").append(i).append("\",\"desc\":\"")
          .append("x".repeat(400)).append("\"}");
    }
    final StringBuilder chars = new StringBuilder();
    for (int c = 0; c < 10; c++) {
      if (c > 0) chars.append(',');
      chars.append("{\"name\":\"C").append(c).append("\",\"visible\":true,\"guild\":\"g\",")
          .append("\"explore\":[{\"zone\":\"Westfall\"}],\"milestones\":[],")
          .append("\"professions\":[{\"name\":\"Alchemy\",\"tier\":\"Expert\",\"icon\":\"a.jpg\",")
          .append("\"recipes\":[{\"name\":\"").append("r".repeat(2000)).append("\"}]}],")
          .append("\"career\":[{\"label\":\"Deaths\",\"n\":3}],\"reps\":[],\"stats2\":{},")
          .append("\"pets\":[{\"name\":\"Birdio\"}],\"talent_trees\":[");
      for (int t = 0; t < 3; t++) {
        if (t > 0) chars.append(',');
        chars.append("{\"name\":\"T").append(t).append("\",\"icon\":\"i.jpg\",\"spent\":")
            .append(t).append(",\"nodes\":[").append(nodes).append("]}");
      }
      chars.append("]}");
    }
    final var card = com.google.gson.JsonParser.parseString("{\"owners\":[{\"owner\":\"o\",\"chars\":["
        + chars + "]}]}").getAsJsonObject();
    assertTrue(card.toString().length() > 128 * 1024, "the full card would not fit");
    final var slim = WowForeverRoster.rosterCard(card);
    assertTrue(slim.toString().length() < 32 * 1024, "the roster image card does");
    final var c0 = slim.getAsJsonArray("owners").get(0).getAsJsonObject().getAsJsonArray("chars")
        .get(0).getAsJsonObject();
    assertEquals(3, c0.getAsJsonArray("talent_trees").size());
    assertEquals(2, c0.getAsJsonArray("talent_trees").get(2).getAsJsonObject().get("spent").getAsInt());
    assertTrue(!c0.getAsJsonArray("talent_trees").get(0).getAsJsonObject().has("nodes"));
    assertTrue(!c0.has("career") && !c0.has("stats2"), "page-only data left out");
    assertTrue(!c0.has("explore") && !c0.has("milestones"), "no exploration on the roster");
    final var prof = c0.getAsJsonArray("professions").get(0).getAsJsonObject();
    assertEquals("Expert", prof.get("tier").getAsString());
    assertEquals("a.jpg", prof.get("icon").getAsString());
    assertTrue(!prof.has("recipes"), "the card gets tier and icon only");
    assertEquals("## WoW Forever Roster", WowForeverRoster.TITLE);
    assertEquals("Birdio", c0.getAsJsonArray("pets").get(0).getAsJsonObject().get("name").getAsString());
    assertTrue(card.getAsJsonArray("owners").get(0).getAsJsonObject().getAsJsonArray("chars").get(0)
        .getAsJsonObject().has("career"), "the original card keeps everything for the pages");
  }

  @Test
  void parseRosterReadsWellRestedRank() {
    final var owners = WowForeverRoster.parseRoster(
        "{\"owners\":[{\"owner\":\"owner\",\"well_rested\":5,\"characters\":[\"A\"]},"
            + "{\"owner\":\"member5\",\"characters\":[\"B\"]}]}");
    assertEquals(5, owners.get(0).wellRested());
    assertEquals(0, owners.get(1).wellRested());
  }
}
