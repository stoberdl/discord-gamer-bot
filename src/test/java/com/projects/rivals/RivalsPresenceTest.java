package com.projects.rivals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The presence state machine that decides whether the tracker is on its live
 * cadence. {@code testMode} keeps every timer off the executor, so nothing here
 * can launch chromium or touch live state.
 */
class RivalsPresenceTest {

  private static final String A = "110890686873600046";
  private static final String B = "222143761612800047";

  @BeforeEach
  void enableTestMode() {
    RivalsMatchTracker.testMode = true;
    RivalsMatchTracker.resetPresenceForTest();
    RivalsMatchTracker.clearScheduleForTest();
  }

  @AfterEach
  void reset() {
    RivalsMatchTracker.resetPresenceForTest();
    RivalsMatchTracker.clearScheduleForTest();
    RivalsRoster.setForTest(null);
    RivalsMatchTracker.testMode = false;
  }

  @Test
  void startingAGameGoesLive() {
    assertFalse(RivalsMatchTracker.isPresenceLive());
    RivalsMatchTracker.presenceStart(A, "player a");
    assertTrue(RivalsMatchTracker.isPresenceLive());
  }

  @Test
  void stayLiveUntilTheLastPlayerQuits() {
    RivalsMatchTracker.presenceStart(A, "player a");
    RivalsMatchTracker.presenceStart(B, "player b");
    RivalsMatchTracker.presenceStop(A, "player a");
    assertEquals(1, RivalsMatchTracker.inGameCount(), "one player still in game");
    assertFalse(RivalsMatchTracker.isFinalSweepPending(), "not the last player out");
    RivalsMatchTracker.presenceStop(B, "player b");
    assertEquals(0, RivalsMatchTracker.inGameCount());
    assertTrue(RivalsMatchTracker.isFinalSweepPending(), "last one out books the closing refresh");
  }

  /** Discord re-delivers presence on every gateway reconnect. */
  @Test
  void repeatedStartsCountOnce() {
    RivalsMatchTracker.presenceStart(A, "player a");
    RivalsMatchTracker.presenceStart(A, "player a");
    assertEquals(1, RivalsMatchTracker.inGameCount());
    RivalsMatchTracker.presenceStop(A, "player a");
    assertEquals(0, RivalsMatchTracker.inGameCount(), "a duplicate start must not stick");
  }

  @Test
  void stopWithoutStartIsIgnored() {
    RivalsMatchTracker.presenceStop(A, "player a");
    assertFalse(RivalsMatchTracker.isPresenceLive());
    assertFalse(RivalsMatchTracker.isFinalSweepPending(),
        "a stop for someone never in game must not book a closing refresh");
  }

  /**
   * A dropped status must not fall back to the idle cadence - Discord drops the game
   * activity for a minute or two on alt-tab, and the closing refresh has not run yet.
   */
  @Test
  void staysLiveThroughTheClosingRefreshWindow() {
    RivalsMatchTracker.presenceStart(A, "player a");
    RivalsMatchTracker.presenceStop(A, "player a");
    assertTrue(RivalsMatchTracker.isFinalSweepPending());
    assertTrue(RivalsMatchTracker.isPresenceLive(),
        "cadence must hold until the closing refresh actually runs");
  }

  /**
   * The closing refresh must outlast the site's own 30-min update cooldown, or it can only re-read
   * a stale page instead of asking rivalsmeta to ingest the last game.
   */
  @Test
  void closingRefreshOutlastsTheSiteUpdateCooldown() {
    assertTrue(RivalsMatchTracker.PRESENCE_FINAL_REFRESH_MINUTES > 30,
        "must be past UPDATE_COOLDOWN_SECS (30min) in scrape-rivalsmeta-player.js");
  }

  @Test
  void lastPlayerLeavingBooksTheClosingRefresh() {
    RivalsMatchTracker.presenceStart(A, "player a");
    assertFalse(RivalsMatchTracker.isFinalSweepPending());
    RivalsMatchTracker.presenceStop(A, "player a");
    assertTrue(RivalsMatchTracker.isFinalSweepPending());
  }

  @Test
  void closingRefreshIsNotBookedWhileSomeoneIsStillPlaying() {
    RivalsMatchTracker.presenceStart(A, "player a");
    RivalsMatchTracker.presenceStart(B, "player b");
    RivalsMatchTracker.presenceStop(A, "player a");
    assertFalse(RivalsMatchTracker.isFinalSweepPending());
  }

  /**
   * The core of the presence-only model: with nobody in game and no manual add,
   * not a single roster player has a cycle booked. The old always-on idle
   * cadence would have scheduled every one of them.
   */
  @Test
  void idleRosterIsNeverScheduledForPolling() {
    RivalsRoster.setForTest(List.of(
        new RivalsRoster.Entry("A", "1001", null),
        new RivalsRoster.Entry("B", "1002", null)));
    // A clean, idle start (see @BeforeEach) must leave nothing to scrape.
    assertEquals(0, RivalsMatchTracker.scheduledPlayerCount(),
        "an idle roster must not be polled");
  }

  /** Presence is the ONLY thing that books polling - and it books the whole crew. */
  @Test
  void presenceStartSchedulesTheWholeRoster() {
    RivalsRoster.setForTest(List.of(
        new RivalsRoster.Entry("A", "1001", null),
        new RivalsRoster.Entry("B", "1002", null)));
    assertEquals(0, RivalsMatchTracker.scheduledPlayerCount());
    RivalsMatchTracker.presenceStart(A, "player a");
    assertEquals(2, RivalsMatchTracker.scheduledPlayerCount(),
        "one member starting puts the whole squad on the live cadence");
  }

  /** Queue dodging back in must cancel the pending finalise, not double it. */
  @Test
  void comingBackCancelsTheClosingRefresh() {
    RivalsMatchTracker.presenceStart(A, "player a");
    RivalsMatchTracker.presenceStop(A, "player a");
    assertTrue(RivalsMatchTracker.isFinalSweepPending());
    RivalsMatchTracker.presenceStart(A, "player a");
    assertFalse(RivalsMatchTracker.isFinalSweepPending());
    assertTrue(RivalsMatchTracker.isPresenceLive());
  }
}
