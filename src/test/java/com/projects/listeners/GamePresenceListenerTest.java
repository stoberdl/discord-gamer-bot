package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.dv8tion.jda.api.entities.Activity;
import org.junit.jupiter.api.Test;

/**
 * Routing only - what each game does on start/stop is that game's own test.
 * These exist because the routing table is the single point of failure now: a
 * name that stops matching takes its whole tracker offline silently.
 */
class GamePresenceListenerTest {

  private static String routed(final String activityName) {
    return GamePresenceListener.gameFor(Activity.playing(activityName))
        .map(GamePresenceListener.Game::label)
        .orElse(null);
  }

  @Test
  void routesEachTrackedGameToItsOwnHandler() {
    assertEquals("Apex Legends", routed("Apex Legends"));
    assertEquals("Marvel Rivals", routed("Marvel Rivals"));
  }

  @Test
  void matchingIsCaseAndWhitespaceInsensitive() {
    assertEquals("Marvel Rivals", routed("MARVEL RIVALS"));
    assertEquals("Marvel Rivals", routed("  marvel rivals  "));
    assertEquals("Apex Legends", routed("apex legends"));
  }

  @Test
  void untrackedGamesAreIgnored() {
    assertEquals(null, routed("League of Legends"));
    assertEquals(null, routed("Visual Studio Code"));
    assertEquals(null, routed("Spotify"));
  }

  /** Near-misses must not route: "Rivals" alone is a different game entirely. */
  @Test
  void partialNamesDoNotRoute() {
    assertEquals(null, routed("Rivals"));
    assertEquals(null, routed("Marvel Snap"));
    assertEquals(null, routed("Apex"));
  }

  @Test
  void nullActivityIsIgnored() {
    assertTrue(GamePresenceListener.gameFor(null).isEmpty());
  }

  /**
   * Seeding replays a start into the handler at boot, so only games whose handler is idempotent
   * about that should opt in. Apex restores its own session from disk and must stay opted out.
   */
  @Test
  void onlyOptedInGamesSeedAtStartup() {
    for (final GamePresenceListener.Game g : GamePresenceListener.GAMES) {
      if ("Apex Legends".equals(g.label())) {
        assertFalse(g.seedOnStartup(), "Apex restores its own session; seeding would double-start");
      }
      if ("Marvel Rivals".equals(g.label())) {
        assertTrue(g.seedOnStartup(), "a redeploy mid-session must not drop the live cadence");
      }
    }
  }

  /** Every row must be reachable - a shadowed predicate is a silently dead tracker. */
  @Test
  void everyRegisteredGameIsReachable() {
    for (final GamePresenceListener.Game g : GamePresenceListener.GAMES) {
      assertTrue(GamePresenceListener.gameFor(Activity.playing(g.label())).isPresent(),
          g.label() + " does not match its own label");
      assertEquals(g.label(), routed(g.label()));
    }
    assertFalse(GamePresenceListener.GAMES.isEmpty());
  }
}
