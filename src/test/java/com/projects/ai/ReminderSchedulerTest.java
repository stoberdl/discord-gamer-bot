package com.projects.ai;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Covers the restart-grace-window decision: reminders that come due while the
 * bot is down (frequent, since the rebuild pipeline restarts it often) should
 * still fire on startup if the miss was short; stale ones should not suddenly
 * land out of nowhere.
 */
class ReminderSchedulerTest {

  @Test
  @DisplayName("a reminder that's not overdue is never in the grace window")
  void futureReminderNotInGraceWindow() {
    assertFalse(ReminderScheduler.isWithinGraceWindow(0));
    assertFalse(ReminderScheduler.isWithinGraceWindow(300));
  }

  @Test
  @DisplayName("overdue but inside the grace window fires late")
  void slightlyOverdueFiresLate() {
    assertTrue(ReminderScheduler.isWithinGraceWindow(-1));
    assertTrue(ReminderScheduler.isWithinGraceWindow(-60));
    assertTrue(ReminderScheduler.isWithinGraceWindow(-ReminderScheduler.GRACE_WINDOW_SECONDS));
  }

  @Test
  @DisplayName("overdue past the grace window is dropped silently")
  void farOverdueIsDropped() {
    assertFalse(ReminderScheduler.isWithinGraceWindow(-ReminderScheduler.GRACE_WINDOW_SECONDS - 1));
    assertFalse(ReminderScheduler.isWithinGraceWindow(-ReminderScheduler.GRACE_WINDOW_SECONDS * 100));
  }
}
