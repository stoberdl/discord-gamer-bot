package com.projects.ai;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Schedules persistent reminders backed by Supabase via ReminderStore.
 * On bot startup, loads all pending reminders and re-schedules them.
 */
public final class ReminderScheduler {
  private static final Logger logger = LoggerFactory.getLogger(ReminderScheduler.class);
  private static final ScheduledExecutorService scheduler =
      Executors.newScheduledThreadPool(2, r -> {
        final Thread t = new Thread(r, "reminder-scheduler");
        t.setDaemon(true);
        return t;
      });

  private static JDA jda;

  private ReminderScheduler() {}

  /** Called on bot startup. Loads pending reminders from DB and schedules them. */
  public static void start(final JDA jdaInstance) {
    jda = jdaInstance;
    final List<ReminderStore.Reminder> pending = ReminderStore.loadPending();
    logger.info("Loaded {} pending reminder(s) from database", pending.size());
    for (final ReminderStore.Reminder r : pending) {
      scheduleReminder(r.id(), r.channelId(), r.message(), r.triggerTime());
    }
  }

  /**
   * Saves a new reminder to Supabase and schedules it.
   *
   * @return human-readable confirmation string
   */
  public static String schedule(final String userId, final String channelId,
      final String message, final OffsetDateTime triggerTime) {
    final long id = ReminderStore.save(userId, channelId, message, triggerTime);
    if (id < 0) {
      return "rahtid - failed to save reminder to database";
    }
    scheduleReminder(id, channelId, message, triggerTime);
    return "reminder saved (id=" + id + ")";
  }

  private static void scheduleReminder(final long id, final String channelId,
      final String message, final OffsetDateTime triggerTime) {
    final OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    final long delaySeconds = ChronoUnit.SECONDS.between(now, triggerTime);

    if (delaySeconds < 0) {
      logger.warn("[text kept private]", id, triggerTime);
      ReminderStore.markFired(id);
      return;
    }

    scheduler.schedule(() -> {
      try {
        if (jda == null) {
          logger.error("JDA not set - cannot fire reminder id={}", id);
          return;
        }
        final TextChannel channel = jda.getTextChannelById(channelId);
        if (channel != null) {
          channel.sendMessage(message).queue();
          logger.info("Fired reminder id={} in channel {}", id, channelId);
        } else {
          logger.warn("Reminder channel {} not found for id={}", channelId, id);
        }
        ReminderStore.markFired(id);
      } catch (final Exception e) {
        logger.error("Failed to fire reminder id={}", id, e);
      }
    }, delaySeconds, TimeUnit.SECONDS);

    logger.info("Scheduled reminder id={} to fire in {}s (at {})", id, delaySeconds, triggerTime);
  }
}
