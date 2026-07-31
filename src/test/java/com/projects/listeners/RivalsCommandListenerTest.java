package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.rivals.RivalsMatchTracker.RivalsDuo;
import org.junit.jupiter.api.Test;

class RivalsCommandListenerTest {

  @Test
  void labelLeadsWithMedalAndCarriesTheUid() {
    final String l = RivalsCommandListener.label(
        1, "PIDF Agent", new RivalsDuo("1332643180", "PIDF Agent", 29, 16));
    assertEquals("🥇 PIDF Agent · 29 w/ crew · 55% · 1332643180", l);
  }

  @Test
  void labelMedalsOnlyTheTopThree() {
    final RivalsDuo d = new RivalsDuo("42", "Someone", 4, 2);
    assertTrue(RivalsCommandListener.label(2, "Someone", d).startsWith("🥈"));
    assertTrue(RivalsCommandListener.label(3, "Someone", d).startsWith("🥉"));
    assertTrue(RivalsCommandListener.label(4, "Someone", d).startsWith("👥"));
    assertTrue(RivalsCommandListener.label(99, "Someone", d).startsWith("👥"));
  }

  @Test
  void labelOmitsWinRateWithNoGames() {
    final String l = RivalsCommandListener.label(
        5, "Fresh Meat", new RivalsDuo("777", "Fresh Meat", 0, 0));
    assertFalse(l.contains("%"), l);
    assertTrue(l.endsWith("777"), l);
  }

  @Test
  void labelIsClippedToDiscordsHundredCharCap() {
    final String longName = "x".repeat(150);
    final String l = RivalsCommandListener.label(
        1, longName, new RivalsDuo("1332643180", longName, 29, 16));
    assertEquals(100, l.length());
  }
}
