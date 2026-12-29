package com.projects.ai;

import com.projects.ai.CcquotaTracker.Usage;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.OnlineStatus;
import net.dv8tion.jda.api.entities.Activity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the bot's Discord status showing the real Claude session usage (percent + reset time)
 * and holds a retry queue for work that was deferred because usage was exhausted.
 *
 * <p>Every {@code rate_limit_event} a chat turn produces updates the status at once
 * ({@link #onReading}). A tick (every {@code TICK_SECONDS}) handles what no event announces: a
 * window that reset, deferred retries waiting on it, and a missing or hour-old reading.
 */
public final class ClaudeUsageMonitor {
  private static final Logger logger = LoggerFactory.getLogger(ClaudeUsageMonitor.class);

  private static final long TICK_SECONDS = 120;                 // retry poll while maxed
  /** Quiet this long: spend one tiny call, since usage also moves outside the bot. */
  private static final long IDLE_REFRESH_MS = 60 * 60 * 1000L;

  /** One deferred retry; {@code key} (message id) makes it cancellable/replaceable, null = anonymous. */
  private record Pending(String key, Runnable retry) {}

  private static final Queue<Pending> PENDING = new ConcurrentLinkedQueue<>();
  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "claude-usage-monitor");
        t.setDaemon(true);
        return t;
      });

  private static JDA jda;

  private ClaudeUsageMonitor() {}

  /** Starts the status + retry scheduler. */
  public static void start(final JDA jdaInstance) {
    jda = jdaInstance;
    SCHED.scheduleAtFixedRate(ClaudeUsageMonitor::tick, 20, TICK_SECONDS, TimeUnit.SECONDS);
    logger.info("ClaudeUsageMonitor started");
  }

  /**
   * A new reading arrived: show it. Retries are left to the tick, because a retry that fails emits
   * an event of its own and draining on that would loop without a pause.
   */
  static void onReading() {
    final Usage usage = CcquotaTracker.getCached();
    if (usage != null) {
      updateStatus(usage);
    }
  }

  /**
   * Queues work to retry once Claude usage frees up. The retry should be idempotent and
   * re-enqueue itself if usage is still exhausted when it runs.
   */
  public static void enqueueRetry(final Runnable retry) {
    enqueueRetry(null, retry);
  }

  /**
   * Keyed variant: {@code key} (the queued message id) lets the entry be cancelled via
   * {@link #cancel} and deduplicates - re-enqueueing the same key replaces the old entry,
   * so defer loops and repeat pings never double-answer one message.
   */
  public static void enqueueRetry(final String key, final Runnable retry) {
    if (key != null) {
      PENDING.removeIf(p -> key.equals(p.key()));
    }
    PENDING.offer(new Pending(key, retry));
    logger.info("[USAGE] queued a deferred reply for retry ({} pending)", PENDING.size());
  }

  /** Cancels a queued retry by key. Returns true if an entry was actually removed. */
  public static boolean cancel(final String key) {
    if (key == null) {
      return false;
    }
    final boolean removed = PENDING.removeIf(p -> key.equals(p.key()));
    if (removed) {
      logger.info("[USAGE] unqueued deferred reply for message {} ({} pending)",
          key, PENDING.size());
    }
    return removed;
  }

  private static void tick() {
    try {
      final boolean queuePending = !PENDING.isEmpty();
      final Usage usage = CcquotaTracker.refresh(IDLE_REFRESH_MS);
      applyUsage(usage);
      if (queuePending && (usage == null || !usage.hasHeadroom())) {
        logger.info("[USAGE] {} retr(ies) waiting - session {}%",
            PENDING.size(), usage != null ? usage.sessionPercent() : -1);
      }
    } catch (final Exception e) {
      logger.warn("ClaudeUsageMonitor tick failed: {}", e.getMessage());
    }
  }

  /** Updates the status from a reading and drains retries if usage has headroom. */
  private static void applyUsage(final Usage usage) {
    if (usage != null) {
      updateStatus(usage);
      if (!PENDING.isEmpty() && usage.hasHeadroom()) {
        drainQueue();
      }
    }
  }

  /** Runs each currently-pending retry once; ones that fail again re-enqueue themselves. */
  private static void drainQueue() {
    final int batch = PENDING.size();
    logger.info("[USAGE] usage recovered - draining {} deferred repl(ies)", batch);
    for (int i = 0; i < batch; i++) {
      final Pending p = PENDING.poll();
      if (p == null) {
        break;
      }
      try {
        p.retry().run();
      } catch (final Exception e) {
        logger.warn("[USAGE] deferred retry failed: {}", e.getMessage());
      }
    }
  }

  private static void updateStatus(final Usage usage) {
    if (jda == null) {
      return;
    }
    try {
      final String reset = usage.sessionReset();
      final StringBuilder status = new StringBuilder();
      status.append("Session ").append(usage.sessionPercent()).append('%');
      if (!reset.isEmpty()) {
        status.append(" · ").append(reset);
      }
      if (usage.weeklyPercent() >= 80) {
        status.append(" · Wk ").append(usage.weeklyPercent()).append('%');
      }
      // Red (DND) when a limit is maxed - red reads as "error/issue" at a glance. Green otherwise.
      final boolean maxed = usage.sessionMaxed() || usage.weeklyMaxed();
      // Via TaskStatus: a running chat turn's task text takes priority, throttled together.
      TaskStatus.setUsage(jda, maxed ? OnlineStatus.DO_NOT_DISTURB : OnlineStatus.ONLINE,
          status.toString());
    } catch (final Exception e) {
      logger.debug("Failed to set usage status: {}", e.getMessage());
    }
  }
}
