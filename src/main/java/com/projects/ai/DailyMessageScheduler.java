package com.projects.ai;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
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

    final ZonedDateTime now = ZonedDateTime.now(EST);
    final ZonedDateTime tenAm = now.toLocalDate().atTime(10, 0, 0).atZone(EST);
    final long minutesPast = ChronoUnit.MINUTES.between(tenAm, now);
    if (minutesPast >= 0 && minutesPast <= 30) {
      logger.info("[text kept private]");
      scheduler.schedule(() -> runDailyMessage(jda, channelId), 5, TimeUnit.SECONDS);
    }

    scheduler.scheduleAtFixedRate(
        () -> runDailyMessage(jda, channelId),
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
    scheduler.submit(() -> runDailyMessage(jda, channelId));
  }

  private static long secondsUntilTenAm() {
    final ZonedDateTime now = ZonedDateTime.now(EST);
    ZonedDateTime next = now.toLocalDate().atTime(10, 0, 0).atZone(EST);
    if (!now.isBefore(next)) {
      next = next.plusDays(1);
    }
    return ChronoUnit.SECONDS.between(now, next);
  }

  private static void runDailyMessage(final JDA jda, final String channelId) {
    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      logger.warn("Daily message channel {} not found", channelId);
      return;
    }

    final String contentType = pickContentType();
    logger.info("Sending daily {} to channel {}", contentType, channelId);

    final String prompt = buildPrompt(contentType);

    try {
      final String response = ClaudeCliRunner.run(prompt, "haiku", "none", null);
      if (response != null && !response.isBlank()) {
        channel.sendMessage(response).queue(
            success -> logger.info("Daily {} sent successfully", contentType),
            error -> logger.error("Failed to send daily {}: {}", contentType, error.getMessage())
        );
      }
    } catch (final Exception e) {
      logger.error("Error generating daily {}: {}", contentType, e.getMessage());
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
