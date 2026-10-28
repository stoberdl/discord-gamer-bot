package com.projects.ai;

import com.projects.ai.CcquotaTracker.Usage;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.OnlineStatus;
import net.dv8tion.jda.api.entities.Activity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ClaudeUsageMonitor {
  private static final Logger logger = LoggerFactory.getLogger(ClaudeUsageMonitor.class);

  private static final long TICK_SECONDS = 120;  private static final long PERIODIC_REFRESH_MS = 5 * 60 * 1000L;  private static final long POST_CALL_DELAY_SEC = 8;
  /** One deferred retry; {@code key} (message id) makes it cancellable/replaceable, null = anonymous. */
  private record Pending(String key, Runnable retry) {}

  private static final Queue<Pending> PENDING = new ConcurrentLinkedQueue<>();
  private static final AtomicBoolean refreshScheduled = new AtomicBoolean(false);
  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "claude-usage-monitor");
        t.setDaemon(true);
        return t;
      });

  private static JDA jda;
  private static volatile long lastStatusUpdate;
  
  private static volatile int sessionPercentBeforeCall = -1;

  private ClaudeUsageMonitor() {}

  /** Starts the status + retry scheduler. */
  public static void start(final JDA jdaInstance) {
    jda = jdaInstance;
    SCHED.scheduleAtFixedRate(ClaudeUsageMonitor::tick, 20, TICK_SECONDS, TimeUnit.SECONDS);
    logger.info("ClaudeUsageMonitor started");
  }

  
  public static void notifyClaudeUsed() {
    if (jda == null) {
      return;    }
    if (refreshScheduled.compareAndSet(false, true)) {
      final Usage before = CcquotaTracker.getCached();
      sessionPercentBeforeCall = before != null ? before.sessionPercent() : -1;
      SCHED.schedule(() -> {
        refreshScheduled.set(false);
        try {
          final Usage after = applyUsage(CcquotaTracker.forceFetch());
          logSessionDelta(sessionPercentBeforeCall, after);
        } catch (final Exception e) {
          logger.debug("post-call usage refresh failed: {}", e.getMessage());
        }
      }, POST_CALL_DELAY_SEC, TimeUnit.SECONDS);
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
      final boolean statusStale =
          System.currentTimeMillis() - lastStatusUpdate >= PERIODIC_REFRESH_MS;
      if (!queuePending && !statusStale) {
        return;      }
      final Usage usage = applyUsage(CcquotaTracker.fetch());
      if (queuePending && (usage == null || !usage.hasHeadroom())) {
        logger.info("[USAGE] {} retr(ies) waiting - session {}%",
            PENDING.size(), usage != null ? usage.sessionPercent() : -1);
      }
    } catch (final Exception e) {
      logger.warn("ClaudeUsageMonitor tick failed: {}", e.getMessage());
    }
  }

  /** Updates the status from a reading and drains retries if usage has headroom. */
  private static Usage applyUsage(final Usage usage) {
    if (usage != null) {
      updateStatus(usage);
      lastStatusUpdate = System.currentTimeMillis();
      if (!PENDING.isEmpty() && usage.hasHeadroom()) {
        drainQueue();
      }
    }
    return usage;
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

  
  private static void logSessionDelta(final int before, final Usage after) {
    if (after == null || after.sessionPercent() < 0) {
      return;    }
    final int afterPct = after.sessionPercent();
    if (before < 0) {
      logger.info("[text kept private]", afterPct);
      return;
    }
    logger.info("[USAGE] claude call session% delta: {}% -> {}% ({}{}%)",
        before, afterPct, afterPct - before >= 0 ? "+" : "", afterPct - before);
  }

  private static void updateStatus(final Usage usage) {
    if (jda == null) {
      return;
    }
    try {
      final String reset = usage.sessionReset().replaceAll("\\s*\\(.*\\)", "").trim();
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
