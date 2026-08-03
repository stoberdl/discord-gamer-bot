package com.projects.listeners;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Holds "stopped playing" events back briefly, because Discord presence lies about stops.
 *
 *
 * <p>Starts are delivered immediately - reacting late to someone starting is the whole thing we
 * were trying to fix. A stop waits {@link #STOP_DEBOUNCE_MS}; if a start for the same key lands
 * first, the stop is cancelled and neither is delivered (handlers are idempotent, so a redundant
 * start is a no-op). This also covers the real-world case where alt-tabbing drops the game status
 * for a minute or two.
 */
final class PresenceDebounce {

  /** Long enough to swallow a rich-presence refresh, short enough that a real quit is prompt. */
  static final long STOP_DEBOUNCE_MS = 90_000;

  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(
          r -> {
            final Thread t = new Thread(r, "presence-debounce");
            t.setDaemon(true);
            return t;
          });

  private final Map<String, ScheduledFuture<?>> pendingStops = new ConcurrentHashMap<>();
  private final long delayMs;

  PresenceDebounce() {
    this(STOP_DEBOUNCE_MS);
  }

  /** Test constructor - lets a test use a delay it can actually wait out. */
  PresenceDebounce(final long delayMs) {
    this.delayMs = delayMs;
  }

  /** Delivers a start now, cancelling any stop still waiting for the same key. */
  void start(final String key, final Runnable deliver) {
    final ScheduledFuture<?> pending = pendingStops.remove(key);
    if (pending != null) {
      pending.cancel(false);
    }
    deliver.run();
  }

  /** Delivers a stop only if no start for the same key arrives first. */
  void stop(final String key, final Runnable deliver) {
    final ScheduledFuture<?> previous = pendingStops.get(key);
    if (previous != null && !previous.isDone()) {
      return; // already waiting on this one; don't restart the clock
    }
    pendingStops.put(key, SCHED.schedule(() -> {
      pendingStops.remove(key);
      deliver.run();
    }, delayMs, TimeUnit.MILLISECONDS));
  }

  /** Whether a stop for this key is still waiting. Package-private for tests. */
  boolean isStopPending(final String key) {
    final ScheduledFuture<?> pending = pendingStops.get(key);
    return pending != null && !pending.isDone();
  }
}
