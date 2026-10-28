package com.projects.ai;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Activity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Manages Claude API session limit tracking and bot status updates.
 *
 * <p>Parses Claude CLI stderr for "Session limit resets" messages and updates the bot's Discord
 * status accordingly. The bot displays the reset time so users know when the session limit will
 * refresh.
 */
public final class ClaudeSessionLimitManager {
  private static final Logger logger = LoggerFactory.getLogger(ClaudeSessionLimitManager.class);
  private static JDA jda;
  private static String lastSessionLimit;
  private static volatile long lastLimitCaptureMs;

  private ClaudeSessionLimitManager() {}

  /**
   * Initialize with JDA instance for status updates.
   *
   * @param jdaInstance the JDA bot instance
   */
  public static void init(final JDA jdaInstance) {
    jda = jdaInstance;
  }

  /**
   * Parse Claude CLI stderr for session limit info and update bot status.
   *
   * <p>Extracts the "Session limit resets X" message from stderr and sets the bot's Discord
   * activity status to reflect this. Also returns a formatted message with the fallback GIF
   * for Discord relay.
   *
   * @param stderr the stderr output from Claude CLI
   * @return Discord message with the fallback GIF and session limit info, or null if no limit found
   */
  public static String processStderr(final String stderr) {
    if (stderr == null || stderr.isEmpty()) {
      return null;
    }

    final String resetTime = parseResetTime(stderr);
    if (resetTime == null) {
      return null;
    }

    lastSessionLimit = resetTime;
    lastLimitCaptureMs = System.currentTimeMillis();
    logger.info("Captured Claude session limit: {}", resetTime);

    // Only attempt to update JDA presence if JDA was initialized
    if (jda != null) {
      updateBotStatus(resetTime);
    } else {
      logger.debug("JDA not initialized; skipping presence update");
    }

    // Return the fallback GIF command so callers can send it if desired
    return FallbackGif.command();
  }

  /** Eastern time zone used to format epoch reset timestamps. */
  private static final ZoneId EASTERN = ZoneId.of("America/New_York");
  private static final DateTimeFormatter RESET_FMT =
      DateTimeFormatter.ofPattern("h:mma z").withZone(EASTERN);

  /**
   * Extracts a human-readable reset time from Claude CLI stderr. Handles the headless
   * usage-limit format ("Claude AI usage limit reached|&lt;epoch&gt;"), the interactive
   * "Session limit resets ..." line, and the generic "limit will reset at ..." phrasing.
   * Returns null if no limit message is present.
   */
  private static String parseResetTime(final String stderr) {
    // Headless format: "Claude AI usage limit reached|1751569200" (epoch seconds)
    final Matcher epoch =
        Pattern.compile("usage limit reached\\|(\\d+)", Pattern.CASE_INSENSITIVE).matcher(stderr);
    if (epoch.find()) {
      try {
        return RESET_FMT.format(Instant.ofEpochSecond(Long.parseLong(epoch.group(1))));
      } catch (final Exception e) {
        logger.warn("Failed to format reset epoch: {}", e.getMessage());
        return "soon";
      }
    }

    // Interactive format: "Session limit resets HH:MMAM/PM (timezone)"
    final Matcher session = Pattern.compile(
        "Session limit resets\\s+([\\d:]+(?:AM|PM)\\s*\\([^)]+\\))",
        Pattern.CASE_INSENSITIVE).matcher(stderr);
    if (session.find()) {
      return session.group(1).trim();
    }

    // Generic phrasing: "limit will reset at 3pm" / "limit reached. Resets 3pm"
    final Matcher generic = Pattern.compile(
        "limit (?:will reset at|reset[s]?)\\s+([\\d:]+\\s*(?:am|pm)?(?:\\s*\\([^)]+\\))?)",
        Pattern.CASE_INSENSITIVE).matcher(stderr);
    if (generic.find()) {
      return generic.group(1).trim();
    }

    return null;
  }

  /** Update bot's Discord status with the session limit reset time. */
  private static void updateBotStatus(final String resetTime) {
    try {
      final String status = "Session limit resets " + resetTime;
      TaskStatus.setUsage(jda, net.dv8tion.jda.api.OnlineStatus.DO_NOT_DISTURB, status);
      logger.debug("Updated bot status to: {}", status);
    } catch (final Exception e) {
      logger.warn("Failed to update bot status: {}", e.getMessage());
    }
  }

  /** Get the last captured session limit reset time. */
  public static String getLastSessionLimit() {
    return lastSessionLimit;
  }

  /**
   * True if a session-limit message was captured from CLI stderr within the last minute -
   * used to tell "CLI failed because usage is maxed" apart from a generic CLI crash.
   */
  public static boolean wasLimitedRecently() {
    return System.currentTimeMillis() - lastLimitCaptureMs < 60_000L;
  }
}
