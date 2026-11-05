package com.projects.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tracks chat sessions whose claude process is auto-compacting, so the status can say so and a
 * new message for that session waits for the compaction instead of resuming the old transcript.
 *
 * <p>Claude Code auto-compacts at 200k tokens ({@code autoCompactWindow} in ~/.claude/settings.json
 * and {@code CLAUDE_CODE_AUTO_COMPACT_WINDOW} on the service). In stream-json it reports
 * {@code {"type":"system","subtype":"status","status":"compacting"}} when it starts and a
 * {@code compact_boundary} system event when the summary is in place.
 */
public final class CompactionGate {
  private static final Logger logger = LoggerFactory.getLogger(CompactionGate.class);

  /** Status text while a session compacts. */
  static final String COMPACTING = "🗜️ compacting memory";
  /** Status text for a message waiting on another turn's compaction. */
  static final String QUEUED = "🗜️ compacting memory, message queued";
  /** Status text once compaction is done and the turn carries on. */
  static final String AFTER = "💭 thinking";
  /** Longest a queued message waits before running anyway. */
  static final long MAX_WAIT_MS = 10 * 60 * 1000L;

  /** Session id -> released when that session's compaction ends. */
  private static final Map<String, CountDownLatch> ACTIVE = new ConcurrentHashMap<>();

  private CompactionGate() {}

  public static boolean isCompacting(final String sessionId) {
    return sessionId != null && ACTIVE.containsKey(sessionId);
  }

  static void begin(final String sessionId) {
    if (sessionId == null || sessionId.isBlank()) {
      return;
    }
    if (ACTIVE.putIfAbsent(sessionId, new CountDownLatch(1)) == null) {
      logger.info("[COMPACT] session {} is compacting", sessionId);
    }
  }

  static void end(final String sessionId) {
    final CountDownLatch l = sessionId == null ? null : ACTIVE.remove(sessionId);
    if (l != null) {
      l.countDown();
      logger.info("[COMPACT] session {} finished compacting", sessionId);
    }
  }

  /**
   * Blocks while {@code sessionId} is compacting (at most {@code maxWaitMs}), showing
   * {@link #QUEUED} on {@code statusKey} meanwhile. Returns true if it had to wait.
   */
  static boolean awaitIfCompacting(final String sessionId, final String statusKey,
      final long maxWaitMs) {
    final CountDownLatch l = sessionId == null ? null : ACTIVE.get(sessionId);
    if (l == null) {
      return false;
    }
    logger.info("[COMPACT] message queued until session {} finishes compacting", sessionId);
    TaskStatus.update(statusKey, QUEUED);
    try {
      if (!l.await(maxWaitMs, TimeUnit.MILLISECONDS)) {
        logger.warn("[COMPACT] waited {}s on session {}, running anyway", maxWaitMs / 1000,
            sessionId);
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    TaskStatus.update(statusKey, AFTER);
    return true;
  }

  /** What one stream-json line says about compaction. */
  enum Signal { NONE, STARTED, FINISHED }

  static Signal classify(final String line) {
    if (line == null || !line.contains("\"system\"")
        || !(line.contains("compact") || line.contains("\"status\""))) {
      return Signal.NONE;
    }
    try {
      final JsonObject e = JsonParser.parseString(line).getAsJsonObject();
      if (!"system".equals(str(e, "type"))) {
        return Signal.NONE;
      }
      final String sub = str(e, "subtype");
      if ("compact_boundary".equals(sub)) {
        return Signal.FINISHED;
      }
      if ("status".equals(sub)) {
        return "compacting".equals(str(e, "status")) ? Signal.STARTED : Signal.FINISHED;
      }
    } catch (final RuntimeException ignored) {
      // not a JSON event
    }
    return Signal.NONE;
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
  }

  /** Follows one turn's output; {@link #close()} always releases anyone waiting. */
  static final class Turn implements AutoCloseable {
    private final String statusKey;
    private volatile String sessionId;
    private volatile boolean compacting;

    Turn(final String sessionId, final String statusKey) {
      this.sessionId = sessionId;
      this.statusKey = statusKey;
    }

    /** The session id this turn writes to, when the CLI reports it. */
    void sessionId(final String id) {
      if (id != null && !id.isBlank()) {
        sessionId = id;
      }
    }

    void observe(final String line) {
      switch (classify(line)) {
        case STARTED -> started();
        case FINISHED -> finished();
        default -> { }
      }
    }

    void started() {
      if (!compacting) {
        compacting = true;
        begin(sessionId);
        TaskStatus.update(statusKey, COMPACTING);
      }
    }

    void finished() {
      if (compacting) {
        compacting = false;
        end(sessionId);
        TaskStatus.update(statusKey, AFTER);
      }
    }

    @Override
    public void close() {
      if (compacting) {
        compacting = false;
        end(sessionId);
      }
    }
  }
}
