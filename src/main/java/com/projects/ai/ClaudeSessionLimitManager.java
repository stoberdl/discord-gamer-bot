package com.projects.ai;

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

  private ClaudeSessionLimitManager() {}

  /**
   * Initialize with JDA instance for status updates.
   *
   * @param jdaInstance the JDA bot instance
   */
  public static void init(final JDA jdaInstance) {
    jda = jdaInstance;
  }

  
  public static String processStderr(final String stderr) {
    if (stderr == null || stderr.isEmpty()) {
      return null;
    }

    final Pattern sessionLimitPattern =
        Pattern.compile("Session limit resets\\s+([\\d:]+(?:AM|PM)\\s*\\([^)]+\\))", Pattern.CASE_INSENSITIVE);
    final Matcher matcher = sessionLimitPattern.matcher(stderr);

    if (matcher.find()) {
      final String resetTime = matcher.group(1).trim();
      lastSessionLimit = resetTime;
      logger.info("Captured Claude session limit: {}", resetTime);

      // Only attempt to update JDA presence if JDA was initialized
      if (jda != null) {
        updateBotStatus(resetTime);
      } else {
        logger.debug("JDA not initialized; skipping presence update");
      }

      return "[text kept private]";
    }

    return null;
  }

  /** Update bot's Discord status with the session limit reset time. */
  private static void updateBotStatus(final String resetTime) {
    try {
      final String status = "Session limit resets " + resetTime;
      jda.getPresence().setActivity(Activity.customStatus(status));
      logger.debug("Updated bot status to: {}", status);
    } catch (final Exception e) {
      logger.warn("Failed to update bot status: {}", e.getMessage());
    }
  }

  /** Get the last captured session limit reset time. */
  public static String getLastSessionLimit() {
    return lastSessionLimit;
  }
}
