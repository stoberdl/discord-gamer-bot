package com.projects.ai;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.OnlineStatus;
import net.dv8tion.jda.api.entities.Activity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The bot's custom status: the usage line normally, "🛠 name: request" while a chat turn runs.
 *
 * <p>Discord throttles presence updates (gateway: 120 events/min overall; presence changes are
 * reported to be limited to about 5/min), so changes are coalesced and applied at most once every
 * {@link #MIN_GAP_MS}. Bots can't show full Rich Presence (images/buttons), only a text activity.
 */
public final class TaskStatus {
  private static final Logger logger = LoggerFactory.getLogger(TaskStatus.class);
  static final long MIN_GAP_MS = 15_000L;
  private static final int MAX_LEN = 100;

  private static volatile JDA jda;
  private static volatile OnlineStatus usageOnline = OnlineStatus.ONLINE;
  private static volatile String usageText;
  /** Running turns in start order; the newest one is shown. Guarded by the class lock. */
  private static final Map<String, String> TASKS = new java.util.LinkedHashMap<>();
  private static volatile String latestKey;
  private static volatile long lastApplied;
  private static volatile String lastShown;
  private static final AtomicBoolean PENDING = new AtomicBoolean();
  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "task-status");
        t.setDaemon(true);
        return t;
      });

  private TaskStatus() {}

  /** Shows {@code label} while the turn {@code key} runs. */
  public static synchronized void begin(final JDA j, final String key, final String label) {
    if (j == null || key == null || label == null || label.isBlank()) {
      return;
    }
    jda = j;
    TASKS.put(key, label);
    latestKey = key;
    schedule();
  }

  /** The turn {@code key} finished; falls back to another running turn or the usage line. */
  public static synchronized void end(final String key) {
    if (key == null || TASKS.remove(key) == null) {
      return;
    }
    if (key.equals(latestKey)) {
      String newest = null;
      for (final String k : TASKS.keySet()) {
        newest = k;
      }
      latestKey = newest;
    }
    schedule();
  }

  /** The usage line (from {@code ClaudeUsageMonitor}); shown whenever no turn is running. */
  public static synchronized void setUsage(final JDA j, final OnlineStatus online,
      final String text) {
    jda = j;
    usageOnline = online;
    usageText = text;
    schedule();
  }

  /** What should be showing right now. */
  static synchronized String desired() {
    final String key = latestKey;
    final String task = key == null ? null : TASKS.get(key);
    if (task != null) {
      final String t = "🛠 " + task.replaceAll("\\s+", " ").strip();
      return t.length() > MAX_LEN ? t.substring(0, MAX_LEN - 1) + "…" : t;
    }
    return usageText;
  }

  private static void schedule() {
    if (!PENDING.compareAndSet(false, true)) {
      return;    }
    final long wait = Math.max(0, lastApplied + MIN_GAP_MS - System.currentTimeMillis());
    SCHED.schedule(TaskStatus::apply, wait, TimeUnit.MILLISECONDS);
  }

  private static void apply() {
    PENDING.set(false);
    final JDA j = jda;
    final String text = desired();
    final String shown = usageOnline + "|" + text;
    if (j == null || shown.equals(lastShown)) {
      return;
    }
    try {
      // No usage reading yet and no task: clear rather than leave a finished task's label up.
      j.getPresence().setPresence(usageOnline, text == null ? null : Activity.customStatus(text));
      lastShown = shown;
      lastApplied = System.currentTimeMillis();
    } catch (final Exception e) {
      logger.debug("status update failed: {}", e.getMessage());
    }
  }

  /** Short label for a request: "name: first words". */
  public static String label(final String name, final String request) {
    final String r = request == null ? "" : request.replaceAll("<[@#!&:a-zA-Z0-9_]+>", "").strip();
    return (name == null ? "" : name + ": ") + (r.length() > 70 ? r.substring(0, 69) + "…" : r);
  }
}
