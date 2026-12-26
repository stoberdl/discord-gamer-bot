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
    CURRENT.set(key);
    jda = j;
    TASKS.put(key, label);
    STARTED.put(key, System.currentTimeMillis());
    latestKey = key;
    schedule();
  }

  /** The turn {@code key} finished; falls back to another running turn or the usage line. */
  public static synchronized void end(final String key) {
    if (key != null && key.equals(CURRENT.get())) {
      CURRENT.remove();
    }
    if (key == null || TASKS.remove(key) == null) {
      return;
    }
    STARTED.remove(key);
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

  static {
    // Keeps the idle countdown moving; apply() skips the update when the text has not changed.
    SCHED.scheduleWithFixedDelay(
        TaskStatus::schedule, MIN_GAP_MS, MIN_GAP_MS, TimeUnit.MILLISECONDS);
  }

  /** What should be showing right now. */
  static synchronized String desired() {
    final String key = latestKey;
    final String task = key == null ? null : TASKS.get(key);
    if (task != null) {
      final java.util.regex.Matcher pct = usageText == null ? null
          : java.util.regex.Pattern.compile("(\\d+)%").matcher(usageText);
      final Long since = STARTED.get(key);
      final String t = (pct != null && pct.find() ? pct.group(1) + "% " : "")
          + task.replaceAll("\\s+", " ").strip()
          + (since == null ? "" : " (" + shortElapsed(System.currentTimeMillis() - since) + ")");
      return t.length() > MAX_LEN ? t.substring(0, MAX_LEN - 1) + "…" : t;
    }
    return usageText;
  }

  /** {@link #desired()}, with the countdown in place of the idle usage line. */
  private static synchronized String showing() {
    final String text = desired();
    return java.util.Objects.equals(text, usageText)
        ? com.projects.gameserver.Doomsday.idleStatus(text, System.currentTimeMillis() / 1000)
        : text;
  }

  private static void schedule() {
    if (!PENDING.compareAndSet(false, true)) {
      return; // an apply is already queued; it will read the latest state
    }
    final long wait = Math.max(0, lastApplied + MIN_GAP_MS - System.currentTimeMillis());
    SCHED.schedule(TaskStatus::apply, wait, TimeUnit.MILLISECONDS);
  }

  private static void apply() {
    PENDING.set(false);
    final JDA j = jda;
    final String text = showing();
    final String shown = usageOnline + "|" + text;
    if (j == null || shown.equals(lastShown)) {
      tickWhileWorking();
      return;
    }
    try {
      // No usage reading yet and no task: clear rather than leave a finished task's label up.
      j.getPresence().setPresence(usageOnline, text == null ? null : Activity.customStatus(text));
      lastShown = shown;
      lastApplied = System.currentTimeMillis();
      tickWhileWorking();
    } catch (final Exception e) {
      logger.debug("status update failed: {}", e.getMessage());
    }
  }

  /** When each running task began, for the elapsed suffix. */
  private static final Map<String, Long> STARTED = new java.util.HashMap<>();

  
  static String shortElapsed(final long ms) {
    final long s = Math.max(0, ms / 1000);
    if (s < 60) {
      return s + "s";
    }
    final long m = s / 60;
    return m < 60 ? m + "m" : (m / 60) + "h" + (m % 60 == 0 ? "" : (m % 60) + "m");
  }

  /** The task started on this thread (the chat turn), so the CLI reader can report progress. */
  private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

  public static String currentKey() {
    return CURRENT.get();
  }

  /** Replaces a running task's text (no-op once it ended). */
  public static synchronized void update(final String key, final String text) {
    if (key != null && text != null && TASKS.containsKey(key) && !text.equals(TASKS.get(key))) {
      TASKS.put(key, text);
      schedule();
    }
  }

  /**
   * One line of the CLI's stream-json output: when it is a tool call, show what kind of work it
   * is - never who asked or what they wrote.
   */
  public static void progress(final String key, final String line) {
    if (key == null || line == null || !line.contains("\"tool_use\"")) {
      return;
    }
    try {
      final var e = com.google.gson.JsonParser.parseString(line).getAsJsonObject();
      if (!"assistant".equals(e.has("type") ? e.get("type").getAsString() : "")) {
        return;
      }
      for (final var c : e.getAsJsonObject("message").getAsJsonArray("content")) {
        final var o = c.getAsJsonObject();
        if ("tool_use".equals(o.get("type").getAsString())) {
          update(key, describe(o.get("name").getAsString(),
              o.has("input") ? o.getAsJsonObject("input") : new com.google.gson.JsonObject()));
        }
      }
    } catch (final RuntimeException ignored) {
      // not a JSON event we understand
    }
  }

  /** A general description of a tool call. */
  static String describe(final String tool, final com.google.gson.JsonObject input) {
    final String cmd = input.has("command") && input.get("command").isJsonPrimitive()
        ? input.get("command").getAsString() : "";
    final String sub = input.has("sub") ? input.get("sub").getAsString() : "";
    return switch (tool) {
      case "WebSearch" -> "🔎 searching the web";
      case "WebFetch" -> "🌐 reading a web page";
      case "Read", "Grep", "Glob" -> "📂 reading files";
      case "Edit", "Write", "NotebookEdit" -> "✏️ editing code";
      case "Agent", "Task" -> "🤖 working on a subtask";
      case "mcp__discord__discord" -> switch (sub) {
        case "run" -> "💬 posting in Discord";
        case "lol" -> "🎮 looking up League";
        case "ens" -> "🎮 checking the game server";
        case "get-image" -> "🖼️ looking at an image";
        default -> "💬 reading Discord";
      };
      case "Bash" -> cmd.matches("(?s).*\\bmvn\\b.*") ? "🧪 running tests"
          : cmd.matches("(?s).*\\b(journalctl|tail|grep)\\b.*") ? "📜 checking logs"
          : cmd.matches("(?s).*\\bgit\\b.*") ? "📦 checking git"
          : cmd.matches("(?s).*\\bdiscord\\b.*") ? "💬 working in Discord"
          : cmd.matches("(?s).*\\b(curl|wget)\\b.*") ? "🌐 fetching something"
          : "⚙️ running a command";
      default -> "🛠 working";
    };
  }

  /** While any turn runs, re-apply every MIN_GAP_MS so the elapsed time keeps moving. */
  private static void tickWhileWorking() {
    final boolean working;
    synchronized (TaskStatus.class) {
      working = !TASKS.isEmpty();
    }
    if (working) {
      schedule();
    }
  }

  /** Short label for a request: "name: first words". */
  public static String label(final String name, final String request) {
    final String r = request == null ? "" : request.replaceAll("<[@#!&:a-zA-Z0-9_]+>", "").strip();
    return (name == null ? "" : name + ": ") + (r.length() > 70 ? r.substring(0, 69) + "…" : r);
  }
}
