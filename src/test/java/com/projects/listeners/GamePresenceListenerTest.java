package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.RichPresence;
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

  /**
   * A Medal recording combo: Medal's own activity name stays "Medal" while the game it is
   * capturing rides in the rich-presence detail/state fields.
   */
  private static Activity medalActivity(final String name, final String details,
      final String state) {
    final RichPresence rp = mock(RichPresence.class);
    when(rp.getDetails()).thenReturn(details);
    final Activity a = mock(Activity.class);
    when(a.getName()).thenReturn(name);
    when(a.getState()).thenReturn(state);
    when(a.isRich()).thenReturn(true);
    when(a.asRichPresence()).thenReturn(rp);
    return a;
  }

  private static String routed(final Activity activity) {
    return GamePresenceListener.gameFor(activity)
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

  /** Medal surfaces the captured game in the rich-presence detail line - Apex must still route. */
  @Test
  void medalSurfacedApexRoutesToApexViaDetails() {
    final Activity a = medalActivity("Medal", "Apex Legends", null);
    assertTrue(GamePresenceListener.indicatesApex(a));
    assertEquals("Apex Legends", routed(a));
  }

  /** Some Medal combos put the game in the state line instead - that must route too. */
  @Test
  void medalSurfacedApexRoutesToApexViaState() {
    final Activity a = medalActivity("Medal", null, "Playing Apex Legends");
    assertTrue(GamePresenceListener.indicatesApex(a));
    assertEquals("Apex Legends", routed(a));
  }

  /** A Medal combo capturing some OTHER game must not be mistaken for Apex. */
  @Test
  void medalCapturingAnotherGameDoesNotRouteToApex() {
    final Activity a = medalActivity("Medal", "Fortnite", null);
    assertFalse(GamePresenceListener.indicatesApex(a));
    assertEquals(null, routed(a));
  }

  /** The shared Apex matcher still honours a plain, directly-reported activity. */
  @Test
  void indicatesApexMatchesDirectActivity() {
    assertTrue(GamePresenceListener.indicatesApex(Activity.playing("Apex Legends")));
    assertFalse(GamePresenceListener.indicatesApex(Activity.playing("Apex")));
    assertFalse(GamePresenceListener.indicatesApex(null));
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
