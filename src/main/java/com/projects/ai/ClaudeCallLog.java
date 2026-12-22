package com.projects.ai;

import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Universal audit log for every Claude CLI invocation.
 *
 * <p>Callers tag the invocation they are about to make with {@link #mark}; the chokepoints inside
 * {@link ClaudeCliRunner} then call {@link #emit} right before spawning the CLI process. Because
 * this logs through slf4j under {@code com.projects}, entries are shipped to the bot's Discord log
 * channel automatically by {@code DiscordLogAppender} — no extra REST traffic needed.
 *
 * <p>Context is held in a ThreadLocal so no signature changes ripple through the call sites. If a
 * path never calls {@link #mark}, it is reported as PROGRAMMATIC/unknown, which is the correct
 * default for schedulers and background jobs.
 */
public final class ClaudeCallLog {

  private static final Logger logger = LoggerFactory.getLogger(ClaudeCallLog.class);

  /** Trigger source of a Claude call. */
  public static final String USER = "USER";

  /** Trigger source for scheduler/background-driven calls. */
  public static final String PROGRAMMATIC = "PROGRAMMATIC";

  /**
   * What caused this call.
   *
   * @param trigger   {@link #USER} or {@link #PROGRAMMATIC}
   * @param origin    short label for the code path (e.g. "mention", "daily-scheduler")
   * @param channelId Discord channel the call originated from, or null
   * @param userId    Discord user who triggered it, or null for programmatic calls
   */
  public record Context(String trigger, String origin, String channelId, String userId) {}

  private static final Context UNKNOWN = new Context(PROGRAMMATIC, "unattributed", null, null);

  private static final ThreadLocal<Context> CURRENT = new ThreadLocal<>();

  private ClaudeCallLog() {}

  /** Tags the current thread's next Claude call. Cleared by the runner when the call completes. */
  public static void mark(final String trigger, final String origin, final String channelId,
      final String userId) {
    CURRENT.set(new Context(trigger, origin, channelId, userId));
  }

  /** Convenience for background/scheduled callers with no Discord context. */
  public static void markProgrammatic(final String origin) {
    mark(PROGRAMMATIC, origin, null, null);
  }

  /** Drops the current thread's context. Called from ClaudeCliRunner's public entry points. */
  public static void clear() {
    CURRENT.remove();
  }

  /**
   * Writes one audit line for a Claude invocation that is about to run.
   *
   * @param callType  which CLI path is being used (chat, coding, execute)
   * @param model     model id/alias passed to the CLI
   * @param sessionId resumed session id, or null for a new session
   */
  public static void emit(final String callType, final String model, final String sessionId) {
    final Context ctx = CURRENT.get() != null ? CURRENT.get() : UNKNOWN;
    logger.info(
        "[CLAUDE-CALL] type={} trigger={} origin={} channel={} user={} model={} session={} ts={}",
        callType,
        ctx.trigger(),
        ctx.origin(),
        ctx.channelId() == null ? "-" : ctx.channelId(),
        ctx.userId() == null ? "-" : ctx.userId(),
        model == null ? "default" : model,
        sessionId == null || sessionId.isEmpty() ? "new" : sessionId,
        Instant.now());
  }
}
