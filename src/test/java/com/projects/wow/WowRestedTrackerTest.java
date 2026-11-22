package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class WowRestedTrackerTest {
  private static final long H = 3_600_000L;

  @Test
  void firstSightingStartsAtZero() {
    assertEquals(0, WowRestedTracker.advance(null, 1000, 23, 4701, 0).pool());
  }

  @Test
  void idleSessionKeepsThePoolAndAddsAccrual() {
    final var prev = new WowRestedTracker.Snap(0, 10000, 23, 4701);
    // 8h at level 23 (bar 29400): 5% = 1470.
    assertEquals(11470, WowRestedTracker.advance(prev, 8 * H, 23, 4701, 0).pool());
  }

  @Test
  void xpGainedSpendsHalfOfIt() {
    final var prev = new WowRestedTracker.Snap(0, 10000, 23, 4701);
    assertEquals(9470, WowRestedTracker.advance(prev, 8 * H, 23, 8701, 0).pool());
  }

  @Test
  void spentAcrossALevelUpAndFloorsAtZero() {
    assertEquals(29400 - 4701 + 100, WowRestedTracker.gained(23, 4701, 24, 100));
    final var prev = new WowRestedTracker.Snap(0, 1000, 23, 4701);
    assertEquals(0, WowRestedTracker.advance(prev, H, 24, 100, 0).pool());
  }

  @Test
  void poolIsCappedWithWellRested() {
    final var prev = new WowRestedTracker.Snap(0, 0, 23, 4701);
    assertEquals(52920, WowRestedTracker.advance(prev, 1000 * H, 23, 4701, 5).pool());
  }

  @Test
  void sameLogoutIsUnchanged() {
    final var prev = new WowRestedTracker.Snap(5000, 777, 23, 4701);
    assertEquals(prev, WowRestedTracker.advance(prev, 5000, 23, 9000, 0));
  }
}
