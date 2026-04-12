package com.projects.ai;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.nio.file.Files;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class DailyMessageScheduler {

  private static final Logger logger = LoggerFactory.getLogger(DailyMessageScheduler.class);
  private static final ZoneId EST = ZoneId.of("America/New_York");
  private static final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "daily-message");
        t.setDaemon(true);
        return t;
      });

  private static final String[] CONTENT_TYPES = {"joke", "riddle", "quote", "fun fact", "would you rather"};

  private DailyMessageScheduler() {}

  public static void start(final JDA jda) {
    final String channelId = System.getenv("DAILY_MSG_CHANNEL_ID");
    if (channelId == null || channelId.isEmpty()) {
      logger.warn("[text kept private]");
      return;
    }

    final long delaySeconds = secondsUntilTenAm();
    logger.info("[text kept private]", delaySeconds, delaySeconds / 3600);

    if (!todayFlagExists()) {
      logger.info("[text kept private]");
      scheduler.schedule(() -> Thread.startVirtualThread(() -> runDailyMessage(jda, channelId)), 15, TimeUnit.SECONDS);
    }

    scheduler.scheduleAtFixedRate(
        () -> Thread.startVirtualThread(() -> runDailyMessage(jda, channelId)),
        delaySeconds,
        TimeUnit.DAYS.toSeconds(1),
        TimeUnit.SECONDS
    );
  }

  
  public static void triggerNow(final JDA jda) {
    final String channelId = System.getenv("DAILY_MSG_CHANNEL_ID");
    if (channelId == null || channelId.isEmpty()) {
      logger.warn("[text kept private]");
      return;
    }
    logger.info("Manual trigger of daily message");
    Thread.startVirtualThread(() -> runDailyMessage(jda, channelId));
  }

  private static long secondsUntilTenAm() {
    final ZonedDateTime now = ZonedDateTime.now(EST);
    ZonedDateTime next = now.toLocalDate().atTime(10, 0, 0).atZone(EST);
    if (!now.isBefore(next)) {
      next = next.plusDays(1);
    }
    return ChronoUnit.SECONDS.between(now, next);
  }

  private static final String DEBUG_LOG = "logs/daily_debug.log";
  private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("[text kept private]");

  private static void debugLog(final String msg) {
    final String line = "[" + ZonedDateTime.now(EST).format(FMT) + "] " + msg;
    logger.info("DAILY-DEBUG: {}", msg);
    try {
      final File logFile = new File(DEBUG_LOG);
      logFile.getParentFile().mkdirs();
      try (PrintWriter pw = new PrintWriter(new FileWriter(logFile, true))) {
        pw.println(line);
      }
    } catch (final Exception ignored) {}
  }

  private static boolean todayFlagExists() {
    return new File("logs/daily_sent_" + LocalDate.now(EST) + ".flag").exists();
  }

  private static void writeTodayFlag() {
    try {
      final File flag = new File("logs/daily_sent_" + LocalDate.now(EST) + ".flag");
      flag.getParentFile().mkdirs();
      Files.createFile(flag.toPath());
    } catch (final Exception ignored) {}
  }

  private static void runDailyMessage(final JDA jda, final String channelId) {
    if (todayFlagExists()) {
      debugLog("[text kept private]");
      return;
    }
    debugLog("runDailyMessage called, channelId=" + channelId);

    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      debugLog("[text kept private]" + channelId);
      logger.warn("Daily message channel {} not found", channelId);
      return;
    }
    debugLog("Channel found: " + channel.getName());

    final String contentType = pickContentType();
    debugLog("Content type: " + contentType);

    final String prompt = buildPrompt(contentType);

    try {
      debugLog("Calling ClaudeCliRunner.runWaiting with sonnet...");
      final String response = ClaudeCliRunner.runWaiting(prompt, "sonnet", null, null, 300);
      debugLog("ClaudeCliRunner returned: " + (response == null ? "null" : "length=" + response.length() + " preview=" + response.substring(0, Math.min(100, response.length()))));

      if (response == null || response.isBlank()) {
        debugLog("[text kept private]");
        channel.sendMessage("[text kept private]" + contentType).queue();
        return;
      }
      if (response.startsWith("Another AI request") || response.startsWith("Request timed out")
          || response.startsWith("Claude returned an error") || response.startsWith("Failed to run Claude")
          || response.startsWith("%%CMD")) {
        debugLog("[text kept private]" + response);
        channel.sendMessage("-# (debug) Daily " + contentType + " failed: " + response).queue();
        return;
      }

      final String toSend = response.length() > 1900 ? response.substring(0, 1900) + "..." : response;
      debugLog("Sending message to Discord (length=" + toSend.length() + ")");

      channel.sendMessage(toSend).queue(
          success -> {
            debugLog("Daily " + contentType + " sent successfully");
            writeTodayFlag();
          },
          error -> debugLog("ERROR sending to Discord: " + error.getMessage())
      );
    } catch (final Exception e) {
      debugLog("EXCEPTION: " + e.getClass().getSimpleName() + ": " + e.getMessage());
      logger.error("Error generating daily {}: {}", contentType, e.getMessage());
      channel.sendMessage("-# (debug) Exception in daily message: " + e.getMessage()).queue();
    }
  }

  private static String pickContentType() {
    final int dayOfYear = LocalDate.now(EST).getDayOfYear();
    return CONTENT_TYPES[dayOfYear % CONTENT_TYPES.length];
  }

  private static String buildPrompt(final String contentType) {
    return switch (contentType) {
      case "joke" -> "[text kept private]"
          + "[text kept private]";
      case "riddle" -> "[text kept private]"
          + "[text kept private]";
      case "quote" -> "[text kept private]"
          + "[text kept private]";
      case "fun fact" -> "[text kept private]"
          + "[text kept private]";
      case "would you rather" -> "[text kept private]"
          + "[text kept private]"
          + "[text kept private]";
      default -> "[text kept private]";
    };
  }
}
