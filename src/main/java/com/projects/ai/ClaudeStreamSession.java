package com.projects.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One long-lived {@code claude} process driving a coding thread, spoken to over the
 * CLI's bidirectional streaming protocol.
 *
 * <p>This replaces the old one-process-per-turn {@code --print --output-format json}
 * call, which had three problems the Discord side could not work around:
 * <ol>
 *   <li>{@code --output-format json} buffers the WHOLE run and prints one blob at exit,
 *       so Discord saw nothing for minutes and then a wall of text;</li>
 *   <li>stdin was {@code /dev/null}, so there was no way to say anything to a running
 *       turn - a message could only be queued for after it finished;</li>
 *   <li>every turn paid {@code --resume} to reload the session's context.</li>
 * </ol>
 *
 * <p>With {@code --input-format stream-json} + {@code --output-format stream-json} we get
 * all three back: events arrive as they happen, stdin stays open for the next turn (same
 * process, same session id, measured ~1.2s to pick up vs a full resume), and a
 * {@code control_request} can abort a turn mid-flight - measured aborting a running
 * 25-second command in ~0ms, with the session surviving to take the next instruction.
 *
 * <p><b>Not held for the session's lifetime:</b> an idle process costs no quota, and the
 * bot is expected to answer chat while a coding session is open, so this deliberately does
 * NOT take {@code ClaudeCliRunner}'s global CLI lock. What it does instead is guarantee we
 * never accumulate processes: one per thread, {@link #MAX_LIVE} total, and idle ones are
 * reaped.
 *
 * <p><b>Thinking text is not available.</b> The stream carries {@code thinking} blocks but
 * their text is empty (signature only), so the live view can report THAT the model is
 * thinking and roughly how much, never what it is thinking.
 */
public final class ClaudeStreamSession implements AutoCloseable {

  private static final Logger logger = LoggerFactory.getLogger(ClaudeStreamSession.class);

  /**
   * Hard ceiling on concurrent coding processes. Running one alongside a chat reply is
   * fine and expected; what is not fine is accumulating processes because a thread went
   * quiet without closing. Starting an (N+1)th reaps the oldest idle one first.
   */
  private static final int MAX_LIVE = 3;
  /** An idle process older than this is dead weight - reap it. */
  private static final long IDLE_REAP_MS = 45 * 60 * 1000L;
  /** A single turn may not run longer than this before we give up on it. */
  static final long TURN_TIMEOUT_MS = 20 * 60 * 1000L;

  private static final Map<String, ClaudeStreamSession> LIVE = new ConcurrentHashMap<>();

  /** Callbacks for the renderer. All fire on the reader thread; keep them cheap. */
  public interface Listener {
    /** claude reported its session id (first event of the process). */
    default void onSessionId(String sessionId) {}

    /** Running estimate of thinking tokens for the current turn - the text is never given. */
    default void onThinking(int estimatedTokens) {}

    /** The model invoked a tool. {@code input} is the full argument object. */
    default void onToolUse(String name, JsonObject input) {}

    /** A tool returned. {@code text} is already flattened and may be long. */
    default void onToolResult(String text, boolean isError) {}

    /** Assistant prose. */
    default void onText(String text) {}

    /** The raw {@code result} envelope, for cost/token accounting. Fires before
     *  {@link #onTurnEnd}. */
    default void onResultEnvelope(JsonObject result) {}

    /** The turn ended. {@code subtype} is "success", "error_during_execution" (an
     *  interrupt), etc. The only callback a listener MUST implement. */
    void onTurnEnd(String subtype, boolean isError, Double costUsd);

    /** The process died. */
    default void onProcessExit(int code) {}

    /** Any other system event (status changes such as compacting, compact_boundary). */
    default void onSystem(JsonObject event) {}
  }

  private final String threadId;
  private final Process process;
  private final BufferedWriter stdin;
  private final String startedModel;
  /**
   * The listener belongs to the TURN, not the session - it is set by every
   * {@link #sendTurn}.
   *
   * <p>It was a final constructor field once, which meant the second turn on a reused
   * process still dispatched to the FIRST turn's listener: its live view was already
   * stopped and its completion latch already counted down, so the new turn's latch never
   * fired and the flow hung for the whole 20-minute turn timeout. Every turn after the
   * first appeared frozen.
   */
  private volatile Listener listener;
  private final AtomicBoolean turnRunning = new AtomicBoolean(false);
  private final AtomicBoolean closed = new AtomicBoolean(false);
  private volatile String sessionId;
  private volatile long lastActivityMs = System.currentTimeMillis();
  private volatile String currentActivity = "starting";
  /** tool_use blocks still waiting on their tool_result this turn. */
  private final java.util.concurrent.atomic.AtomicInteger toolsInFlight =
      new java.util.concurrent.atomic.AtomicInteger();

  private ClaudeStreamSession(final String threadId, final Process process,
      final String startedModel) {
    this.threadId = threadId;
    this.process = process;
    this.startedModel = startedModel;
    this.stdin = new BufferedWriter(
        new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
  }

  /**
   * The model this process was actually started with. A reused session keeps its original
   * model, so callers must report THIS rather than re-resolving - otherwise a usage-based
   * downgrade mid-session makes the UI claim a model the process is not running.
   */
  public String model() {
    return startedModel;
  }

  // ── lifecycle ─────────────────────────────────────────────────────────────

  /** Starts (or reuses) a live session for a thread with no resume context. */
  public static ClaudeStreamSession forThread(final String threadId, final String model,
      final String systemPrompt, final String allowedTools) {
    return forThread(threadId, model, systemPrompt, allowedTools, null);
  }

  /**
   * The live session for a thread, starting one if needed. Returns null if the process
   * could not be started.
   *
   * <p>{@code resumeSessionId} only matters when a NEW process has to be spawned - i.e. the
   * thread has no live process (fresh start, or after a bot restart). When it is non-blank the
   * process is started with {@code --resume}, so the reopened session keeps the context of the
   * earlier one. When an existing live process is found it is returned as-is and the resume id
   * is ignored (the context is already loaded).
   */
  public static ClaudeStreamSession forThread(final String threadId, final String model,
      final String systemPrompt, final String allowedTools, final String resumeSessionId) {
    final ClaudeStreamSession existing = LIVE.get(threadId);
    if (existing != null && existing.isAlive()) {
      return existing;
    }
    if (existing != null) {
      LIVE.remove(threadId);
    }
    reapIdle();
    if (LIVE.size() >= MAX_LIVE) {
      // Never let these pile up: drop the least recently used rather than spawning.
      LIVE.values().stream()
          .min((a, b) -> Long.compare(a.lastActivityMs, b.lastActivityMs))
          .ifPresent(s -> {
            logger.warn("[CODING] at MAX_LIVE={} processes - closing LRU thread {}",
                MAX_LIVE, s.threadId);
            s.close();
          });
    }
    try {
      final List<String> cmd = new ArrayList<>(List.of(
          "claude", "--print",
          "--input-format", "stream-json",
          "--output-format", "stream-json",
          "--verbose",
          "--dangerously-skip-permissions",
          "--model", model));
      // Resume the earlier claude session when we have one (a restart, or a reaped process):
      // this reloads its plan/context instead of starting cold. --resume takes exactly one
      // value, so it is safe to place before the variadic --allowedTools below.
      if (resumeSessionId != null && !resumeSessionId.isBlank()) {
        cmd.add("--resume");
        cmd.add(resumeSessionId);
      }
      // --allowedTools is variadic and swallows whatever follows it, so a single-value
      // flag must sit between it and anything positional. Same trap as the old path.
      cmd.add("--allowedTools");
      cmd.add(allowedTools);
      cmd.add("--system-prompt");
      cmd.add(systemPrompt);

      final ProcessBuilder pb = new ProcessBuilder(cmd);
      pb.directory(new File(AppPaths.PROJECT_DIR));
      final Process p = pb.start();
      final ClaudeStreamSession s = new ClaudeStreamSession(threadId, p, model);
      LIVE.put(threadId, s);
      Thread.startVirtualThread(s::readLoop);
      Thread.startVirtualThread(() -> s.drainStderr(p));
      logger.info("[CODING] started stream session for thread {} (model={}, {} live)",
          threadId, model, LIVE.size());
      return s;
    } catch (final Exception e) {
      logger.error("[CODING] could not start stream session for thread {}", threadId, e);
      return null;
    }
  }

  /**
   * Starts an UNTRACKED session from a prebuilt command: chat's {@code ChatStreamPool} manages
   * its own processes, so coding's LIVE map, MAX_LIVE cap and idle reaper never see these.
   * {@code env} is added to the process environment.
   */
  public static ClaudeStreamSession spawn(final String key, final List<String> cmd,
      final java.util.Map<String, String> env, final String model,
      final java.util.function.Consumer<java.util.Map<String, String>> scrub)
      throws java.io.IOException {
    final ProcessBuilder pb = new ProcessBuilder(cmd);
    pb.directory(new File(AppPaths.PROJECT_DIR));
    if (scrub != null) {
      scrub.accept(pb.environment());
    }
    pb.environment().putAll(env);
    final Process p = pb.start();
    final ClaudeStreamSession s = new ClaudeStreamSession(key, p, model);
    Thread.startVirtualThread(s::readLoop);
    Thread.startVirtualThread(() -> s.drainStderr(p));
    return s;
  }

  /** True while a tool call is running (silence then is the tool working, not a hang). */
  public boolean isToolRunning() {
    return toolsInFlight.get() > 0;
  }

  /** Millis of the last turn start or stream event. */
  public long lastActivityMs() {
    return lastActivityMs;
  }

  /** Closes any live process for a thread. Safe to call when there isn't one. */
  public static void closeThread(final String threadId) {
    final ClaudeStreamSession s = LIVE.remove(threadId);
    if (s != null) {
      s.close();
    }
  }

  public static int liveCount() {
    return LIVE.size();
  }

  /**
   * Closes every live stream session and reports how many there were. Backs the "re" stop-all
   * command: going through {@link #close()} (rather than only killing the OS process) is what
   * drops them out of {@link #LIVE} and lets each turn's listener see the stream end.
   */
  public static int closeAll() {
    int closed = 0;
    for (final ClaudeStreamSession s : List.copyOf(LIVE.values())) {
      LIVE.remove(s.threadId);
      s.close();
      closed++;
    }
    return closed;
  }

  private static void reapIdle() {
    final long now = System.currentTimeMillis();
    for (final ClaudeStreamSession s : List.copyOf(LIVE.values())) {
      if (!s.isAlive()) {
        LIVE.remove(s.threadId);
      } else if (!s.turnRunning.get() && now - s.lastActivityMs > IDLE_REAP_MS) {
        logger.info("[CODING] reaping idle stream session for thread {}", s.threadId);
        s.close();
      }
    }
  }

  public boolean isAlive() {
    return !closed.get() && process.isAlive();
  }

  public boolean isTurnRunning() {
    return turnRunning.get();
  }

  public String sessionId() {
    return sessionId;
  }

  /** What the model is doing right now, for the "you interrupted X" message. */
  public String currentActivity() {
    return currentActivity;
  }

  @Override
  public void close() {
    if (!closed.compareAndSet(false, true)) {
      return;
    }
    LIVE.remove(threadId, this);
    try {
      stdin.close();
    } catch (final Exception ignored) {
      // closing stdin is what asks claude to exit; failure here just means it already did
    }
    try {
      if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
        process.destroy();
        if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
          process.destroyForcibly();
        }
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      process.destroyForcibly();
    }
    logger.info("[CODING] closed stream session for thread {} ({} live)", threadId, LIVE.size());
  }

  // ── input ─────────────────────────────────────────────────────────────────

  /**
   * Sends a user message, starting a new turn. Returns false if the process is dead or a
   * turn is already running (callers must interrupt first).
   */
  public synchronized boolean sendTurn(final Listener turnListener, final String text) {
    if (!isAlive() || turnRunning.get()) {
      return false;
    }
    // Bind THIS turn's listener before anything can stream back to it.
    this.listener = turnListener;
    final JsonObject content = new JsonObject();
    content.addProperty("type", "text");
    content.addProperty("text", text);
    final JsonArray arr = new JsonArray();
    arr.add(content);
    final JsonObject msg = new JsonObject();
    msg.addProperty("role", "user");
    msg.add("content", arr);
    final JsonObject env = new JsonObject();
    env.addProperty("type", "user");
    env.add("message", msg);
    if (!write(env)) {
      return false;
    }
    turnRunning.set(true);
    toolsInFlight.set(0);
    lastActivityMs = System.currentTimeMillis();
    currentActivity = "thinking";
    return true;
  }

  /**
   * Aborts the turn in flight. The session SURVIVES - the next sendTurn works on the same
   * process and the same claude session, which is what makes "just type to redirect it"
   * safe. No-op when nothing is running.
   */
  public synchronized boolean interrupt() {
    if (!isAlive() || !turnRunning.get()) {
      return false;
    }
    final JsonObject req = new JsonObject();
    req.addProperty("subtype", "interrupt");
    final JsonObject env = new JsonObject();
    env.addProperty("type", "control_request");
    env.addProperty("request_id", "int-" + System.currentTimeMillis());
    env.add("request", req);
    return write(env);
  }

  private synchronized boolean write(final JsonObject env) {
    try {
      stdin.write(env.toString());
      stdin.write("\n");
      stdin.flush();
      return true;
    } catch (final Exception e) {
      logger.warn("[CODING] write to stream session {} failed: {}", threadId, e.getMessage());
      return false;
    }
  }

  // ── output ────────────────────────────────────────────────────────────────

  private void readLoop() {
    try (BufferedReader br = new BufferedReader(
        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
      String line;
      while ((line = br.readLine()) != null) {
        lastActivityMs = System.currentTimeMillis();
        JsonObject e;
        try {
          e = JsonParser.parseString(line).getAsJsonObject();
        } catch (final RuntimeException ex) {
          continue; // non-JSON noise on stdout is not fatal
        }
        try {
          dispatch(e);
        } catch (final RuntimeException ex) {
          logger.warn("[CODING] listener threw on {}: {}", str(e, "type"), ex.toString());
        }
      }
    } catch (final Exception e) {
      logger.warn("[CODING] read loop ended for thread {}: {}", threadId, e.getMessage());
    } finally {
      turnRunning.set(false);
      final int code = process.isAlive() ? -1 : process.exitValue();
      LIVE.remove(threadId, this);
      final Listener l = this.listener;
      try {
        if (l != null) {
          l.onProcessExit(code);
        }
      } catch (final RuntimeException ignored) {
        // nothing useful to do if the renderer fails on the way out
      }
    }
  }

  private void dispatch(final JsonObject e) {
    CcquotaTracker.observe(e); // before the listener check: usage counts between turns too
    // Snapshot it: a turn can end (and the next begin) while events are in flight.
    final Listener l = this.listener;
    if (l == null) {
      return; // between turns - nothing is listening, and that is fine
    }
    switch (str(e, "type")) {
      case "system" -> {
        final String sub = str(e, "subtype");
        if ("init".equals(sub)) {
          sessionId = str(e, "session_id");
          l.onSessionId(sessionId);
        } else if ("thinking_tokens".equals(sub)) {
          l.onThinking(e.has("estimated_tokens")
              ? e.get("estimated_tokens").getAsInt() : 0);
        } else {
          if ("status".equals(sub) && e.has("status") && e.get("status").isJsonPrimitive()
              && "compacting".equals(e.get("status").getAsString())) {
            currentActivity = "compacting";
          }
          l.onSystem(e);
        }
      }
      case "assistant" -> {
        for (final JsonElement el : contentOf(e)) {
          if (!el.isJsonObject()) {
            continue;
          }
          final JsonObject c = el.getAsJsonObject();
          switch (str(c, "type")) {
            case "text" -> {
              final String t = str(c, "text");
              if (!t.isBlank()) {
                currentActivity = "writing a reply";
                l.onText(t);
              }
            }
            case "tool_use" -> {
              final String name = str(c, "name");
              final JsonObject in = c.has("input") && c.get("input").isJsonObject()
                  ? c.getAsJsonObject("input") : new JsonObject();
              currentActivity = name + (in.has("file_path")
                  ? " " + str(in, "file_path") : "");
              toolsInFlight.incrementAndGet();
              l.onToolUse(name, in);
            }
            default -> { /* thinking blocks carry no text - only the signature */ }
          }
        }
      }
      case "user" -> {
        for (final JsonElement el : contentOf(e)) {
          if (!el.isJsonObject()) {
            continue;
          }
          final JsonObject c = el.getAsJsonObject();
          if ("tool_result".equals(str(c, "type"))) {
            toolsInFlight.updateAndGet(n -> Math.max(0, n - 1));
            l.onToolResult(flatten(c.get("content")),
                c.has("is_error") && c.get("is_error").getAsBoolean());
          }
        }
      }
      case "result" -> {
        turnRunning.set(false);
        toolsInFlight.set(0);
        currentActivity = "idle";
        if (sessionId == null) {
          sessionId = str(e, "session_id");
        }
        l.onResultEnvelope(e);
        l.onTurnEnd(str(e, "subtype"),
            e.has("is_error") && e.get("is_error").getAsBoolean(),
            e.has("total_cost_usd") && !e.get("total_cost_usd").isJsonNull()
                ? e.get("total_cost_usd").getAsDouble() : null);
      }
      default -> { /* control_response, etc - nothing to render */ }
    }
  }

  private void drainStderr(final Process p) {
    try (BufferedReader br = new BufferedReader(
        new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
      String line;
      while ((line = br.readLine()) != null) {
        if (!line.isBlank()) {
          logger.warn("[CODING] claude stderr [{}]: {}", threadId, line);
        }
      }
    } catch (final Exception ignored) {
      // stderr closing is normal on exit
    }
  }

  // ── json helpers ──────────────────────────────────────────────────────────

  private static JsonArray contentOf(final JsonObject e) {
    if (e.has("message") && e.get("message").isJsonObject()) {
      final JsonObject m = e.getAsJsonObject("message");
      if (m.has("content") && m.get("content").isJsonArray()) {
        return m.getAsJsonArray("content");
      }
    }
    return new JsonArray();
  }

  /** tool_result content is either a string or a list of {type:text,text:...} blocks. */
  static String flatten(final JsonElement el) {
    if (el == null || el.isJsonNull()) {
      return "";
    }
    if (el.isJsonPrimitive()) {
      return el.getAsString();
    }
    if (el.isJsonArray()) {
      final StringBuilder sb = new StringBuilder();
      for (final JsonElement c : el.getAsJsonArray()) {
        if (c.isJsonObject() && c.getAsJsonObject().has("text")) {
          sb.append(c.getAsJsonObject().get("text").getAsString());
        } else if (c.isJsonPrimitive()) {
          sb.append(c.getAsString());
        }
      }
      return sb.toString();
    }
    return el.toString();
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
  }
}
