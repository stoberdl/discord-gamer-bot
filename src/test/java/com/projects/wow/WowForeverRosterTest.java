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
}
