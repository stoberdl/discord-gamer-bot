package com.projects.gameserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DoomsdayTest {
  private static final long T = Doomsday.DETONATE_EPOCH;

  @Test
  void statusCountsDownWithUsagePercentLast() {
    final String s = Doomsday.idleStatus("Claude usage 23% used", T - 3 * 3600 - 120);
    assertTrue(s.startsWith("💣"), s);
    assertTrue(s.contains("3h 2m"), s);
    assertTrue(s.endsWith(" 23%"), s);
    assertTrue(s.length() <= 100, s);
  }

  @Test
  void lastHourShowsSeconds() {
    assertEquals("59m 30s", Doomsday.remaining(3570));
  }

  @Test
  void returnsToTheNormalUsageLineAtDetonation() {
    assertFalse(Doomsday.armed(T));
    assertEquals("usage 23%", Doomsday.idleStatus("usage 23%", T));
  }
}
