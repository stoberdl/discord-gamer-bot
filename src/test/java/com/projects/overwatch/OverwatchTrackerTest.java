package com.projects.overwatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonObject;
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
}
