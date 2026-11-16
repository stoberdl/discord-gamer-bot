package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WowForeverHistoryTest {

  private static final String PROFILE = "{\"name\":\"Booty\",\"surname\":\"Full\",\"level\":11,"
      + "\"race\":{\"name\":\"Night Elf\"},\"character_class\":{\"name\":\"Hunter\"}}";

  private static JsonObject equip(final int id) {
    return JsonParser.parseString("{\"equipped_items\":[{\"slot\":{\"type\":\"HEAD\"},"
        + "\"item\":{\"id\":" + id + "},\"name\":\"Cap\",\"quality\":{\"type\":\"COMMON\"}}]}")
        .getAsJsonObject();
  }

  @Test
  void writesOnlyOnChangeAndSurvivesRestart(@TempDir final Path tmp) throws Exception {
    WowForeverHistory.dir = tmp;
    WowForeverHistory.resetForTest();
    final JsonObject p = JsonParser.parseString(PROFILE).getAsJsonObject();
    final var c = WowForeverRoster.parse("x", p, null, equip(1), null, null);
    final Instant t = Instant.ofEpochSecond(100);
    assertTrue(WowForeverHistory.record("booty-full", c, equip(1), t));
    assertFalse(WowForeverHistory.record("booty-full", c, equip(1), t));
    WowForeverHistory.resetForTest(); // restart: dedupe comes from the file
    assertFalse(WowForeverHistory.record("booty-full", c, equip(1), t));
    assertTrue(WowForeverHistory.record("booty-full", c, equip(2), t));
    final List<String> lines = Files.readAllLines(tmp.resolve("booty-full.jsonl"));
    assertEquals(2, lines.size());
    final JsonObject last = JsonParser.parseString(lines.get(1)).getAsJsonObject();
    assertEquals(2, last.getAsJsonArray("gear").get(0).getAsJsonObject().get("id").getAsInt());
    assertEquals("HEAD", last.getAsJsonArray("gear").get(0).getAsJsonObject().get("slot")
        .getAsString());
    assertEquals(11, last.get("level").getAsInt());
    assertEquals(t.toString(), last.get("ts").getAsString());
  }

  @Test
  void unseenCharacterIsNotRecorded(@TempDir final Path tmp) {
    WowForeverHistory.dir = tmp;
    WowForeverHistory.resetForTest();
    assertFalse(WowForeverHistory.record("x", WowForeverRoster.Char.unseen("x"), equip(1),
        Instant.EPOCH));
  }

  @Test
  void failedEquipmentOrProfessionsCallIsNotRecorded(@TempDir final Path tmp) {
    WowForeverHistory.dir = tmp;
    WowForeverHistory.resetForTest();
    final JsonObject p = JsonParser.parseString(PROFILE).getAsJsonObject();
    final var c = WowForeverRoster.parse("x", p, null, equip(1), null, null);
    final JsonObject profs = new JsonObject();
    assertFalse(WowForeverHistory.recordSafely("x", c, equip(1), null, Instant.EPOCH));
    assertFalse(WowForeverHistory.recordSafely("x", c, null, profs, Instant.EPOCH));
    assertTrue(WowForeverHistory.recordSafely("x", c, equip(1), profs, Instant.EPOCH));
  }

  @Test
  void malformedEquipmentIsSwallowedNotThrown(@TempDir final Path tmp) {
    WowForeverHistory.dir = tmp;
    WowForeverHistory.resetForTest();
    final JsonObject p = JsonParser.parseString(PROFILE).getAsJsonObject();
    final var c = WowForeverRoster.parse("x", p, null, equip(1), null, null);
    final JsonObject bad = JsonParser.parseString(
        "{\"equipped_items\":[{\"item\":{}}]}").getAsJsonObject();
    assertFalse(WowForeverHistory.recordSafely("x", c, bad, new JsonObject(), Instant.EPOCH));
  }
}
