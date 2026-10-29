package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** An "r in N" that waited for restart recovery still counts from when it was sent. */
class QueuedReadyTimeTest {

  @Test
  void waitingTimeIsSubtracted() {
    final long now = System.currentTimeMillis();
    assertEquals("30", MessageListener.remainingMinutes("30", now));
    assertEquals("28", MessageListener.remainingMinutes("30", now - 2 * 60_000L - 500));
    assertEquals("1", MessageListener.remainingMinutes("2", now - 10 * 60_000L));
    assertEquals("1h", MessageListener.remainingMinutes("1h", now));
  }
}
