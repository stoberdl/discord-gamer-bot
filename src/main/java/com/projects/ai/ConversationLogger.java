package com.projects.ai;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logs Discord conversations to daily markdown files.
 * Files are written to {PROJECT_DIR}/logs/conversations/YYYY-MM-DD.md
 */
public final class ConversationLogger {

  private static final Logger logger = LoggerFactory.getLogger(ConversationLogger.class);
  private static final String LOG_DIR =
      com.projects.botconfig.AppPaths.PROJECT_DIR + "/logs/conversations";
  private static final ZoneId EST = ZoneId.of("America/New_York");
  private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
  private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

  /**
   * How much of one message the log keeps. Discord caps a single message at 2000 characters, so
   * this sits above the real ceiling on purpose: the old 1000 silently clipped the longest replies,
   * which made the log useless for the one question worth asking of it - how long are the bad ones.
   */
  private static final int MAX_LOGGED_CHARS = 2500;

  private ConversationLogger() {}

  /**
   * Log a user message received from Discord.
   */
  public static void logMessage(final String username, final String userId, final String message) {
    writeEntry("[" + formatTime() + " EST] **" + username + "** (`" + userId + "`)", message);
  }

  /**
   * Log a user message received from Discord, including the Discord message ID for link lookups.
   */
  public static void logMessage(
      final String username, final String userId, final String messageId, final String message) {
    writeEntry(
        "[" + formatTime() + " EST] **" + username + "** (`" + userId + "`) [msgid:" + messageId + "]",
        message);
  }

  /**
   * Search today's and yesterday's logs for a message with the given Discord message ID.
   * Returns the message content if found, null otherwise.
   */
  public static String findMessageById(final String messageId) {
    final java.time.LocalDate today = java.time.LocalDate.now(EST);
    for (int i = 0; i <= 1; i++) {
      final String date = today.minusDays(i).format(DATE_FMT);
      final Path logFile = Paths.get(LOG_DIR).resolve(date + ".md");
      if (!Files.exists(logFile)) continue;
      try {
        final String content = Files.readString(logFile, StandardCharsets.UTF_8);
        // Find the entry containing [msgid:messageId]
        final String marker = "[msgid:" + messageId + "]";
        final int idx = content.indexOf(marker);
        if (idx < 0) continue;
        // Find the start of this entry (beginning of the line)
        int lineStart = content.lastIndexOf('\n', idx);
        lineStart = lineStart < 0 ? 0 : lineStart + 1;
        // Find the end of this entry (next --- separator)
        int entryEnd = content.indexOf("---", idx);
        entryEnd = entryEnd < 0 ? content.length() : entryEnd;
        return content.substring(lineStart, entryEnd).trim();
      } catch (final IOException e) {
        logger.warn("Failed to search log file {}: {}", date, e.getMessage());
      }
    }
    return null;
  }

  /**
   * Log a response sent by R (the bot).
   */
  public static void logResponse(final String message) {
    writeEntry("[" + formatTime() + " EST] **R (bot)**", message);
  }

  /**
   * Log a response sent by R (the bot) with model metadata in the header.
   */
  public static void logResponse(final String message, final String model) {
    if (model == null || model.isEmpty() || "sonnet".equals(model)) {
      logResponse(message);
    } else {
      writeEntry("[" + formatTime() + " EST] **R (bot)** [model:" + model + "]", message);
    }
  }

  private static String formatTime() {
    return ZonedDateTime.now(EST).format(TIME_FMT);
  }

  private static String formatDate() {
    return ZonedDateTime.now(EST).format(DATE_FMT);
  }

  private static void writeEntry(final String header, final String body) {
    try {
      final Path dir = Paths.get(LOG_DIR);
      if (!Files.exists(dir)) {
        Files.createDirectories(dir);
      }

      final String date = formatDate();
      final Path logFile = dir.resolve(date + ".md");

      // Write header if this is a new file
      if (!Files.exists(logFile)) {
        Files.writeString(logFile,
            "# Discord Conversation Log - " + date + "\n\n",
            StandardCharsets.UTF_8);
      }

      // Truncate very long messages in the log
      final String truncated = body.length() > MAX_LOGGED_CHARS
          ? body.substring(0, MAX_LOGGED_CHARS) + "..."
          : body;
      final String entry = header + "\n" + truncated + "\n\n---\n\n";

      Files.writeString(logFile, entry, StandardCharsets.UTF_8, StandardOpenOption.APPEND);

    } catch (final IOException e) {
      logger.warn("Failed to write conversation log: {}", e.getMessage());
    }
  }
}
