package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The flap guard. Rich presence re-sends an activity every few seconds, which JDA reports as
 * end-then-start of the same game; without this, one player sitting in a match looked like dozens
 * of sessions starting and ending.
 */
class PresenceDebounceTest {

  private static final String KEY = "Marvel Rivals:1234";

  @Test
  void startsAreDeliveredImmediately() {
    final List<String> delivered = new ArrayList<>();
    new PresenceDebounce(60_000).start(KEY, () -> delivered.add("start"));
    assertEquals(List.of("start"), delivered);
  }

  @Test
  void aStopFollowedByAStartDeliversNeitherStop() throws Exception {
    final PresenceDebounce d = new PresenceDebounce(30_000);
    final List<String> delivered = new ArrayList<>();
    d.stop(KEY, () -> delivered.add("stop"));
    assertTrue(d.isStopPending(KEY));
    d.start(KEY, () -> delivered.add("start"));
    assertFalse(d.isStopPending(KEY), "the start must cancel the pending stop");
    assertEquals(List.of("start"), delivered, "the flap's stop must never reach the handler");
  }

  @Test
  void aRealStopIsDeliveredOnceTheWindowPasses() throws Exception {
    final PresenceDebounce d = new PresenceDebounce(60);
    final CountDownLatch latch = new CountDownLatch(1);
    d.stop(KEY, latch::countDown);
    assertTrue(latch.await(5, TimeUnit.SECONDS), "a genuine stop must still be delivered");
    assertFalse(d.isStopPending(KEY));
  }

  /** Repeated stop events must not keep pushing the delivery further out. */
  @Test
  void repeatedStopsDoNotRestartTheClock() throws Exception {
    final PresenceDebounce d = new PresenceDebounce(60);
    final CountDownLatch latch = new CountDownLatch(1);
    d.stop(KEY, latch::countDown);
    for (int i = 0; i < 5; i++) {
      d.stop(KEY, latch::countDown);
    }
    assertTrue(latch.await(5, TimeUnit.SECONDS));
    assertEquals(0, latch.getCount());
  }

  /** Two players in the same game are tracked separately. */
  @Test
  void keysAreIndependent() {
    final PresenceDebounce d = new PresenceDebounce(30_000);
    d.stop("Marvel Rivals:aaa", () -> { });
    d.stop("Marvel Rivals:bbb", () -> { });
    d.start("Marvel Rivals:aaa", () -> { });
    assertFalse(d.isStopPending("Marvel Rivals:aaa"));
    assertTrue(d.isStopPending("Marvel Rivals:bbb"));
  }
}
