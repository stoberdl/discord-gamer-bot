package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WowForeverExtrasTest {

  private static JsonObject json(final String s) {
    return JsonParser.parseString(s).getAsJsonObject();
  }

  @Test
  void basicsGiveGuildXpSpiritAndTheFullStatPanel() {
    final JsonObject x = new JsonObject();
    WowForeverExtras.basics(x, json("{\"level\":27,\"experience\":6483,"
        + "\"guild\":{\"name\":\"cat enthusiasts cafe\"}}"), json("{\"spirit\":{\"base\":30,\"effective\":74},"
        + "\"melee_crit\":{\"value\":4.78},\"dodge\":{\"value\":11.78},\"defense\":{\"base\":130,\"effective\":132},"
        + "\"spell_power\":38,\"main_hand_damage_min\":59.8,\"main_hand_speed\":2.8,"
        + "\"fire_resistance\":{\"base\":0,\"effective\":5}}"));
    assertEquals("cat enthusiasts cafe", x.get("guild").getAsString());
    assertEquals(6483, x.getAsJsonObject("xp").get("cur").getAsInt());
    assertEquals(38900, x.getAsJsonObject("xp").get("next").getAsInt(), "27 -> 28 needs 38,900");
    assertEquals(74, x.get("spi").getAsInt());
    final JsonObject s = x.getAsJsonObject("stats2");
    assertEquals(4.78, s.get("melee_crit").getAsDouble(), 1e-6);
    assertEquals(132, s.get("defense").getAsInt());
    assertEquals(38, s.get("spell_power").getAsInt());
    assertEquals(2.8, s.getAsJsonObject("mh").get("speed").getAsDouble(), 1e-6);
    assertEquals(5, s.getAsJsonObject("resist").get("fire").getAsInt());
    assertEquals(0, s.getAsJsonObject("resist").get("shadow").getAsInt());
  }

  @Test
  void treeMergesTheCharactersRanksIntoEveryNode() {
    final JsonObject treeJson = json("{\"spec_talent_nodes\":["
        + node(1, 1, 8, 134399, "Ferocity", 16934, 5, "[]")
        + "," + node(2, 3, 8, 134400, "Savage Fury", 16998, 2, "[]")
        + "," + node(3, 4, 8, 134401, "Lacerate", 5000, 1, "[2]") + "]}");
    final var ranks = WowForeverExtras.picked(json("{\"specialization_groups\":[{\"is_active\":true,"
        + "\"specializations\":[{\"specialization\":{\"id\":134},\"talents\":["
        + "{\"talent\":{\"id\":134399},\"talent_rank\":3}]}]}]}"));
    final JsonObject t = WowForeverExtras.tree(134, "Feral Combat", "spec.jpg", treeJson,
        ranks.get(134), spell -> "icon-" + spell);
    assertEquals(3, t.get("spent").getAsInt());
    final var nodes = t.getAsJsonArray("nodes");
    final JsonObject fero = nodes.get(0).getAsJsonObject();
    assertEquals(3, fero.get("rank").getAsInt());
    assertEquals(5, fero.get("max").getAsInt());
    assertEquals("Ferocity rank 3", fero.get("desc").getAsString(), "current rank text");
    assertEquals("Ferocity rank 4", fero.get("next").getAsString(), "what the next point adds");
    assertEquals("icon-16934", fero.get("icon").getAsString());
    final JsonObject savage = nodes.get(1).getAsJsonObject();
    assertEquals(0, savage.get("rank").getAsInt());
    assertEquals("Savage Fury rank 1", savage.get("desc").getAsString(), "unpicked shows rank 1");
    assertTrue(savage.get("next").isJsonNull());
    assertEquals(2, nodes.get(2).getAsJsonObject().getAsJsonArray("locked_by").get(0).getAsInt());
    assertEquals(Map.of(), WowForeverExtras.picked(null));
  }

  private static String node(final int id, final int row, final int col, final int talent,
      final String name, final int spell, final int ranks, final String locked) {
    final StringBuilder r = new StringBuilder();
    for (int i = 1; i <= ranks; i++) {
      if (i > 1) r.append(',');
      r.append("{\"rank\":").append(i).append(",\"tooltip\":{\"talent\":{\"name\":\"").append(name)
          .append("\",\"id\":").append(talent).append("},\"spell_tooltip\":{\"spell\":{\"id\":")
          .append(spell).append("},\"description\":\"").append(name).append(" rank ").append(i)
          .append("\",\"cast_time\":\"Passive\"}}}");
    }
    return "{\"id\":" + id + ",\"display_row\":" + row + ",\"display_col\":" + col
        + ",\"locked_by\":" + locked + ",\"ranks\":[" + r + "]}";
  }

  @Test
  void reputationsBestStandingFirstAndQuestCounts() {
    final var reps = WowForeverExtras.reps(json("{\"reputations\":["
        + "{\"faction\":{\"name\":\"Darnassus\"},\"standing\":{\"name\":\"Neutral\",\"value\":10,\"max\":3000}},"
        + "{\"faction\":{\"name\":\"Stormwind\"},\"standing\":{\"name\":\"Friendly\",\"value\":5,\"max\":6000}},"
        + "{\"faction\":{\"name\":\"Ironforge\"},\"standing\":{\"name\":\"Friendly\",\"value\":900,\"max\":6000}}]}"));
    assertEquals("Ironforge", reps.get(0).getAsJsonObject().get("name").getAsString());
    assertEquals("Stormwind", reps.get(1).getAsJsonObject().get("name").getAsString());
    assertEquals("Darnassus", reps.get(2).getAsJsonObject().get("name").getAsString());
    final var q = WowForeverExtras.quests(json("{\"in_progress\":[{},{}]}"), json("{\"quests\":[{},{},{}]}"));
    assertEquals(2, q.get("in_progress").getAsInt());
    assertEquals(3, q.get("completed").getAsInt());
  }

  @Test
  void careerKeepsKnownCountersAndListsBossKills() {
    final JsonObject ach = json("{\"categories\":[{\"name\":\"Deaths\",\"statistics\":["
        + "{\"name\":\"Total deaths\",\"quantity\":38.0},{\"name\":\"Deaths from falling\",\"quantity\":0}]},"
        + "{\"name\":\"Dungeons & Raids\",\"statistics\":[],\"sub_categories\":[{\"name\":\"Boss Kills\","
        + "\"statistics\":[{\"name\":\"Edwin VanCleef Kills (Deadmines)\",\"quantity\":1.0},"
        + "{\"name\":\"Bazzalan kills (Ragefire Chasm)\",\"quantity\":3.0}]}]},"
        + "{\"name\":\"Skills\",\"statistics\":[{\"name\":\"Highest Alchemy skill\",\"quantity\":197}]}]}");
    final var career = WowForeverExtras.career(ach);
    assertEquals(1, career.size(), "zero counters and account-wide skill highs are left out");
    assertEquals("Deaths", career.get(0).getAsJsonObject().get("label").getAsString());
    assertEquals(38, career.get(0).getAsJsonObject().get("n").getAsInt());
    final var bosses = WowForeverExtras.bosses(ach);
    assertEquals("Edwin VanCleef (Deadmines)", bosses.get(0).getAsJsonObject().get("name").getAsString());
    assertEquals("Bazzalan (Ragefire Chasm)", bosses.get(1).getAsJsonObject().get("name").getAsString());
    assertEquals(3, bosses.get(1).getAsJsonObject().get("n").getAsInt());
  }

  @Test
  void petsWithoutLookupsKeepNameLevelAndSpecies() {
    final var pets = WowForeverExtras.pets(json("{\"hunter_pets\":[{\"name\":\"Birdio\",\"level\":23,"
        + "\"creature\":{\"name\":\"Shadowgale Shriekling\"},\"is_active\":true}]}"));
    final JsonObject p = pets.get(0).getAsJsonObject();
    assertEquals("Birdio", p.get("name").getAsString());
    assertEquals(23, p.get("level").getAsInt());
    assertEquals("Shadowgale Shriekling", p.get("species").getAsString());
    assertTrue(p.get("active").getAsBoolean());
    assertNull(p.get("icon"), "no display id, no model");
  }
}
