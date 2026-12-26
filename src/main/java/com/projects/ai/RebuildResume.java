package com.projects.ai;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lets a chat turn survive the rebuild it triggers: before exit 42 the conversation (channel,
 * trigger message, session, model, user) is saved; after the bot is back, that same session gets
 * one more turn telling it the new build is live (or rolled back) so it verifies its change and
 * finishes the job, replying where the conversation was.
 *
 * <p>The file lives in {@code logs/} (git-ignored and excluded from host-rebuild.sh's failure
 * stash) so a FAILED rebuild still resumes and the file is never committed.
 *
 * <p>Owner turns only (only they can rebuild). One-shot: the file is consumed on read, so a crash
 * can't replay it forever, and {@link #MAX_CHAIN} caps fix-rebuild-verify loops. Ignored when
 * older than {@link #MAX_AGE_MS} (the rebuild hung or the box rebooted).
 */
public final class RebuildResume {
  private static final Logger logger = LoggerFactory.getLogger(RebuildResume.class);
  static final int MAX_CHAIN = 2;
  static final long MAX_AGE_MS = 20 * 60 * 1000L;
  private static final Path FILE =
      Paths.get(com.projects.botconfig.AppPaths.PROJECT_DIR, "logs/rebuild_resume.json");
  private static final Path STATUS_FILE =
      Paths.get(com.projects.botconfig.AppPaths.PROJECT_DIR, "logs/rebuild_status.txt");

  /** A saved conversation to continue after the restart. {@code outcome} is filled on load. */
  public record Pending(String channelId, String messageId, String userId, String sessionId,
      String model, String request, int chain, long savedAt, String outcome) {}

  private RebuildResume() {}

  /** Saves the conversation that is about to trigger a rebuild. */
  public static void save(final String channelId, final String messageId, final String userId,
      final String sessionId, final String model, final String request, final int chain) {
    if (sessionId == null || chain >= MAX_CHAIN) {
      return;
    }
    final JsonObject o = new JsonObject();
    o.addProperty("channelId", channelId);
    o.addProperty("messageId", messageId);
    o.addProperty("userId", userId);
    o.addProperty("sessionId", sessionId);
    o.addProperty("model", model);
    o.addProperty("request", request == null ? "" : request);
    o.addProperty("chain", chain + 1);
    o.addProperty("savedAt", System.currentTimeMillis());
    try {
      Files.createDirectories(FILE.getParent());
      Files.writeString(FILE, new Gson().toJson(o), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.warn("[RESUME] could not save: {}", e.getMessage());
    }
  }

  /**
   * Reads and deletes the saved conversation, with the build outcome. Must run at startup BEFORE
   * {@code RebuildSummaryReporter.report} (which deletes the status file). Null when none/stale.
   */
  public static Pending take() {
    if (!Files.exists(FILE)) {
      return null;
    }
    try {
      final JsonObject o = new Gson().fromJson(Files.readString(FILE), JsonObject.class);
      Files.deleteIfExists(FILE);
      final long savedAt = o.get("savedAt").getAsLong();
      if (System.currentTimeMillis() - savedAt > MAX_AGE_MS) {
        logger.info("[RESUME] saved conversation is stale - not resuming");
        return null;
      }
      final String status = Files.exists(STATUS_FILE) ? Files.readString(STATUS_FILE) : "";
      final String outcome = status.isBlank() ? "the build and tests PASSED and the new version is live"
          : (status.startsWith("FAILED_TESTS") ? "TESTS FAILED" : "THE BUILD FAILED")
              + " and the bot ROLLED BACK to the last good version (your edits are stashed). "
              + "Details:\n" + status.strip();
      return new Pending(str(o, "channelId"), str(o, "messageId"), str(o, "userId"),
          str(o, "sessionId"), str(o, "model"), str(o, "request"), o.get("chain").getAsInt(),
          savedAt, outcome);
    } catch (final Exception e) {
      logger.warn("[RESUME] unreadable saved conversation: {}", e.getMessage());
      try {
        Files.deleteIfExists(FILE);
      } catch (final IOException ignored) {
        // nothing else to do
      }
      return null;
    }
  }

  /** The prompt for the continuation turn. */
  /** Start of the "check your rebuild" prompt; AnswerGate leaves those turns alone. */
  static final String RESUME_PREFIX = "[system: the bot just restarted";

  public static String prompt(final Pending p) {
    return RESUME_PREFIX + " after the rebuild your last turn triggered. Outcome: "
        + p.outcome() + ". You are now running on that build. Continue the task the user asked "
        + "for (\"" + p.request() + "\"): actually verify the change works on the live bot "
        + "(journalctl -u gamer-bot -n 300 --no-pager, run or exercise what you changed) and "
        + "finish anything left. Your reply before the restart already told the user: if it passed "
        + "and checks out, post NOTHING - end with exactly " + ClaudeCliRunner.DONE_MARKER
        + " and no other text. Only reply (one short message) if it failed, verification found a "
        + "problem, or you need the user's input. If it failed, fix it. Don't rebuild again unless "
        + "you changed code to fix a real problem you found.]";
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : null;
  }
}
