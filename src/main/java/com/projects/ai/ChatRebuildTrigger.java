package com.projects.ai;

import com.projects.botconfig.AiConfig;
import com.projects.botconfig.AppPaths;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Rebuilds the bot after the chat agent edits code <b>directly in a channel</b> - the
 * replacement for the old coding-session thread flow.
 *
 *
 * <p>Two independent signals fire the rebuild, because either one alone has a failure mode:
 * <ul>
 *   <li><b>The {@code rebuild} CMD</b> the agent emits when it is done editing - precise, but
 *       only as reliable as the model remembering to emit it.</li>
 *   <li><b>A git backstop</b> - a fingerprint of the source tree taken before and after the
 *       turn. Catches edits the model made and then forgot to announce, so a change can never
 *       sit uncommitted until someone notices.</li>
 * </ul>
 *
 * <p>The rebuild itself is exactly what {@code CodingFlow.requestRebuild} did: record the
 * request so the post-restart {@link RebuildSummaryReporter} answers in this channel, then
 * exit 42. {@code scripts/host-rebuild.sh} runs the tests, builds, auto-commits and pushes
 * dev/bot, and restarts.
 */
public final class ChatRebuildTrigger {
  private static final Logger logger = LoggerFactory.getLogger(ChatRebuildTrigger.class);

  
  static final List<String> SOURCE_PATHS =
      List.of("src", "scripts", "docs", "pom.xml");

  private static final int GIT_TIMEOUT_SEC = 20;

  private ChatRebuildTrigger() {}

  /**
   * Fingerprint of the source tree, or null when it could not be taken (non-editor user, or
   * git failed). Null means "no opinion" - {@link #changed} never fires on it.
   */
  public static String snapshot(final String userId) {
    if (userId == null || !AiConfig.canEdit(userId)) {
      return null; // only users who actually hold Edit/Write can have changed anything
    }
    final List<String> diffArgs = new ArrayList<>(List.of("diff", "HEAD", "--"));
    diffArgs.addAll(SOURCE_PATHS);
    final List<String> untrackedArgs =
        new ArrayList<>(List.of("ls-files", "--others", "--exclude-standard", "--"));
    untrackedArgs.addAll(SOURCE_PATHS);

    final String diff = git(diffArgs);
    final String untracked = git(untrackedArgs);
    if (diff == null && untracked == null) {
      return null;
    }
    return fingerprint(diff, untracked);
  }

  /**
   * Hashes the uncommitted source diff plus the untracked source file list. Hashing the diff
   * body (rather than {@code git status} lines) is what makes a second edit to an
   * already-modified file detectable - its status line never changes, its contents do.
   */
  static String fingerprint(final String diff, final String untracked) {
    final String payload = (diff == null ? "" : diff) + "\n--\n" + (untracked == null ? "" : untracked);
    try {
      final byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
      final StringBuilder sb = new StringBuilder(hash.length * 2);
      for (final byte b : hash) {
        sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
      }
      return sb.toString();
    } catch (final NoSuchAlgorithmException e) {
      return Integer.toHexString(payload.hashCode()); // SHA-256 is always present; belt and braces
    }
  }

  /** True only when both fingerprints were taken and they differ. */
  static boolean changed(final String before, final String after) {
    return before != null && after != null && !before.equals(after);
  }

  /**
   * The hybrid decision: rebuild when the agent asked for one, or when the source tree moved
   * under it during the turn.
   */
  public static boolean shouldRebuild(final boolean cmdRequested, final String before,
      final String after) {
    return cmdRequested || changed(before, after);
  }

  /** Grace period so the agent's queued reply reaches Discord before the process exits. */
  static final long REPLY_GRACE_SECONDS = 5;

  /**
   * Restarts silently a few seconds after the agent's reply was queued, so the user still sees
   * the reply before the bot goes down.
   */
  public static void fireAfterReply(final MessageChannel channel, final String userId,
      final String summary) {
    final String channelId = channel.getId();
    java.util.concurrent.CompletableFuture.runAsync(() -> fire(channelId, userId, summary),
        java.util.concurrent.CompletableFuture.delayedExecutor(
            REPLY_GRACE_SECONDS, java.util.concurrent.TimeUnit.SECONDS));
  }

  /** Records the rebuild request for the post-restart summary, then exits 42. */
  static void fire(final String channelId, final String userId, final String summary) {
    RebuildSummaryReporter.recordRebuildRequest(channelId, userId,
        "chat edit: " + (summary == null ? "" : summary));
    logger.info("[CHAT-REBUILD] direct edit finished, requesting rebuild (exit 42) -> channel {}",
        channelId);
    exitWhenIdle(userId);
  }

  /** Longest a restart waits for answers still being written: a turn may run 20 minutes. */
  static final long MAX_DRAIN_MS = TimeUnit.MINUTES.toMillis(25);

  private static final java.util.concurrent.atomic.AtomicBoolean EXITING =
      new java.util.concurrent.atomic.AtomicBoolean();
  private static volatile long exitRequestedMs;

  /** After this long, steady chat may no longer push the restart back. */
  static final long HOLD_AFTER_MS = TimeUnit.MINUTES.toMillis(3);

  /**
   * True while a restart has waited long enough that new channel messages should be left for
   * {@link StartupMessageQueue}, which answers them right after the restart. Its "last alive" stamp
   * stops moving at the same moment, so the scan starts from here.
   */
  public static boolean holdNewChats() {
    return EXITING.get() && System.currentTimeMillis() - exitRequestedMs > HOLD_AFTER_MS;
  }

  
  public static void exitWhenIdle(final String userId) {
    if (!EXITING.compareAndSet(false, true)) {
      logger.info("[CHAT-REBUILD] restart already waiting, request from {} joins it", userId);
      return;
    }
    exitRequestedMs = System.currentTimeMillis();
    Thread.ofPlatform().name("rebuild-drain").start(() -> {
      if (!awaitIdle(ClaudeCliRunner::activeChatTurns, MAX_DRAIN_MS, 1000,
          REPLY_GRACE_SECONDS * 1000)) {
        logger.warn("[CHAT-REBUILD] still {} answer(s) running after {} min, restarting anyway",
            ClaudeCliRunner.activeChatTurns(), MAX_DRAIN_MS / 60_000);
      }
      System.exit(42);
    });
  }

  /**
   * True once {@code active} has been 0 for {@code quietMs} (time for the last reply to post),
   * false when {@code maxMs} ran out first.
   */
  static boolean awaitIdle(final java.util.function.IntSupplier active, final long maxMs,
      final long pollMs, final long quietMs) {
    final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxMs);
    long quietSince = -1;
    while (System.nanoTime() < deadline) {
      final long now = System.nanoTime();
      if (active.getAsInt() > 0) {
        quietSince = -1;
      } else if (quietSince < 0) {
        quietSince = now;
      } else if (now - quietSince >= TimeUnit.MILLISECONDS.toNanos(quietMs)) {
        return true;
      }
      try {
        Thread.sleep(pollMs);
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
    return false;
  }

  /** Runs a git command in the project dir; trimmed stdout, or null on failure. */
  private static String git(final List<String> args) {
    final List<String> cmd = new ArrayList<>(List.of("git", "-C", AppPaths.PROJECT_DIR));
    cmd.addAll(args);
    try {
      final Process process = new ProcessBuilder(cmd).redirectErrorStream(false).start();
      final StringBuilder out = new StringBuilder();
      try (BufferedReader reader = new BufferedReader(
          new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          out.append(line).append('\n');
        }
      }
      if (!process.waitFor(GIT_TIMEOUT_SEC, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        return null;
      }
      return process.exitValue() == 0 ? out.toString() : null;
    } catch (final IOException e) {
      logger.warn("[CHAT-REBUILD] git {} failed: {}", String.join(" ", args), e.getMessage());
      return null;
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }
}
