package com.projects.rivals;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
  }

  @AfterEach
  void reset() {
    RivalsMatchTracker.resetPresenceForTest();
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
    assertTrue(RivalsMatchTracker.isPresenceLive(), "one player still in game");
    RivalsMatchTracker.presenceStop(B, "player b");
    assertFalse(RivalsMatchTracker.isPresenceLive());
  }

  /** Discord re-delivers presence on every gateway reconnect. */
  @Test
  void repeatedStartsCountOnce() {
    RivalsMatchTracker.presenceStart(A, "player a");
    RivalsMatchTracker.presenceStart(A, "player a");
    RivalsMatchTracker.presenceStop(A, "player a");
    assertFalse(RivalsMatchTracker.isPresenceLive(), "a duplicate start must not stick");
  }

  @Test
  void stopWithoutStartIsIgnored() {
    RivalsMatchTracker.presenceStop(A, "player a");
    assertFalse(RivalsMatchTracker.isPresenceLive());
    assertFalse(RivalsMatchTracker.isFinalSweepPending(),
        "a stop for someone never in game must not book a closing refresh");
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
