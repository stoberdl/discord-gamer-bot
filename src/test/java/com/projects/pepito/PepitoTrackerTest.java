package com.projects.pepito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.pepito.PepitoTracker.Event;
import org.junit.jupiter.api.Test;

class PepitoTrackerTest {

  @Test
  void parsesRealApiBody() {
    final Event e = PepitoTracker.parse("{\"event\":\"pepito\",\"type\":\"in\",\"time\":1793020533,"
        + "\"img\":\"https://storage.thecatdoor.com/assets/1793020533-in-236145826.jpg\"}").get();
    assertEquals("in", e.type());
    assertEquals(1793020533L, e.time());
    assertTrue(e.img().endsWith(".jpg"));
  }

  @Test
  void rejectsGarbage() {
    assertTrue(PepitoTracker.parse("not json").isEmpty());
    assertTrue(PepitoTracker.parse("{\"type\":\"sideways\",\"time\":1}").isEmpty());
    assertTrue(PepitoTracker.parse("{\"type\":\"out\"}").isEmpty());
  }

  @Test
  void formatUsesDiscordTimestampOfApiTime() {
    assertEquals("🐾 Pépito is **out** - <t:100:T> (<t:100:R>)",
        PepitoTracker.format(new Event("out", 100, null)));
    assertTrue(PepitoTracker.format(new Event("in", 5, null)).contains("back home"));
  }

  @Test
  void onlyNewerEventsAfterBaselinePost() {
    assertFalse(PepitoTracker.isNew(new Event("in", 10, null), -1));
    assertFalse(PepitoTracker.isNew(new Event("in", 10, null), 10));
    assertTrue(PepitoTracker.isNew(new Event("out", 11, null), 10));
  }
}
