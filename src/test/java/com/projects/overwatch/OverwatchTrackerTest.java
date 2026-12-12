package com.projects.overwatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

class OverwatchTrackerTest {

  @Test
  void unknownOpListsLastAmongTheAvailableOps() {
    final JsonObject req = new JsonObject();
    req.addProperty("op", "nope");
    final JsonObject out = OverwatchTools.handle(req, "1");
    assertFalse(out.get("ok").getAsBoolean());
    assertEquals(true, out.get("error").getAsString().contains("last"));
  }

  @Test
  void pickPrefixStaysStableForButtonRouting() {
    assertEquals("owpick:", OverwatchTracker.PICK_PREFIX);
  }

  private static JsonObject snap(final String modes) {
    return JsonParser.parseString("{\"updated\":5,\"ranks\":{},\"modes\":" + modes + "}")
        .getAsJsonObject();
  }

  private static final String COMP_ONE_GAME =
      "{\"competitive\":{\"all-heroes\":{\"games_played\":1,\"games_won\":1,\"time_played\":1018}}";

  @Test
  void quickplayGamesAreIgnoredAndCompGamesCount() {
    final JsonObject prev = snap("{\"competitive\":{},\"quickplay\":{}}");
    final JsonObject qpOnly = snap(
        "{\"quickplay\":{\"all-heroes\":{\"games_played\":1,\"games_won\":1}}}");
    assertNull(OverwatchTracker.diff("x", prev, qpOnly));
    final JsonObject comp = OverwatchTracker.diff("x", prev, snap(COMP_ONE_GAME + "}"));
    assertNotNull(comp);
    assertEquals("competitive",
        comp.getAsJsonArray("modes").get(0).getAsJsonObject().get("mode").getAsString());
  }

  @Test
  void counterResetCountsCurrentTotalsAsNewGames() {
    // 1 game / 1018s, then Blizzard restarts the counters: 1 game / 692s on another hero
    final JsonObject prev = snap(COMP_ONE_GAME + "}");
    final JsonObject cur = snap("{\"competitive\":{\"all-heroes\":{\"games_played\":1,"
        + "\"games_won\":1,\"time_played\":692},\"hudson\":{\"games_played\":1,"
        + "\"time_played\":692}}}");
    final JsonObject report = OverwatchTracker.diff("x", prev, cur);
    assertNotNull(report);
    final JsonObject m = report.getAsJsonArray("modes").get(0).getAsJsonObject();
    assertEquals(1, m.get("games").getAsLong());
    assertEquals("hudson",
        m.getAsJsonArray("heroes").get(0).getAsJsonObject().get("hero").getAsString());
    // same snapshot twice still posts nothing
    assertNull(OverwatchTracker.diff("x", cur, cur));
  }

  @Test
  void wipedBaselineMakesExistingCompGameCountAsNew() {
    final JsonObject prev = snap(COMP_ONE_GAME + "}");
    final JsonObject cur = snap(COMP_ONE_GAME + "}");
    assertNull(OverwatchTracker.diff("x", prev, cur));
    OverwatchTracker.wipeGames(prev);
    assertEquals(0, prev.get("updated").getAsLong());
    assertNotNull(OverwatchTracker.diff("x", prev, cur));
  }
}
