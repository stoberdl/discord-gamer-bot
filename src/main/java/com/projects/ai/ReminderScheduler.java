package com.projects.ai;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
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

  /**
   * How overdue a reminder is allowed to be on startup and still get delivered.
   * The bot restarts frequently (rebuild pipeline), so a reminder due during a
   * restart gap should still fire; one that's been sitting for days should not
   * suddenly land out of nowhere.
   */
  static final long GRACE_WINDOW_SECONDS = TimeUnit.HOURS.toSeconds(2);

  private static final ScheduledExecutorService scheduler =
      Executors.newScheduledThreadPool(2, r -> {
        final Thread t = new Thread(r, "reminder-scheduler");
        t.setDaemon(true);
        return t;
      });

  /** Booked but not yet fired reminders by id, so {@link #cancel} can stop one. */
  private static final Map<Long, ScheduledFuture<?>> pendingFires = new ConcurrentHashMap<>();

  static final Set<Long> CANCELLED_ON_START = Set.of(58L, 59L);

  private static JDA jda;

  private ReminderScheduler() {}

  /** Called on bot startup. Loads pending reminders from DB and schedules them. */
  public static void start(final JDA jdaInstance) {
    jda = jdaInstance;
    final List<ReminderStore.Reminder> pending = ReminderStore.loadPending();
    logger.info("Loaded {} pending reminder(s) from database", pending.size());
    for (final ReminderStore.Reminder r : pending) {
      if (CANCELLED_ON_START.contains(r.id())) {
        logger.info("Reminder id={}: {}", r.id(), cancel(r.id()));
        continue;
      }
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

  /**
   * Cancels a reminder that has not fired yet, in memory and in Supabase.
   *
   * @return human-readable result; only says cancelled when the stored row was changed
   */
  public static String cancel(final long id) {
    stopPending(id);
    final Boolean cancelled = ReminderStore.cancel(id);
    if (cancelled == null) {
      return "[cancel_reminder: database error, id=" + id + " may come back after a restart]";
    }
    return cancelled
        ? "reminder cancelled (id=" + id + ")"
        : "[cancel_reminder: no pending reminder with id=" + id + "]";
  }

  /** Books {@code fire} under {@code id} so {@link #stopPending} can stop it. */
  static void book(final long id, final Runnable fire, final long delaySeconds) {
    pendingFires.put(id, scheduler.schedule(() -> {
      pendingFires.remove(id);
      fire.run();
    }, delaySeconds, TimeUnit.SECONDS));
  }

  /** Stops a booked reminder. False when none is booked under that id. */
  static boolean stopPending(final long id) {
    final ScheduledFuture<?> future = pendingFires.remove(id);
    return future != null && future.cancel(false);
  }

  private static void scheduleReminder(final long id, final String channelId,
      final String message, final OffsetDateTime triggerTime) {
    final OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    final long delaySeconds = ChronoUnit.SECONDS.between(now, triggerTime);

    if (delaySeconds < 0) {
      if (isWithinGraceWindow(delaySeconds)) {
        logger.warn("Reminder id={} overdue by {}s ({}), within grace window - firing now",
            id, -delaySeconds, triggerTime);
        scheduler.execute(() -> fireReminder(id, channelId, message));
      } else {
        logger.warn("Reminder id={} overdue by {}s ({}), past grace window - marking fired "
            + "without sending", id, -delaySeconds, triggerTime);
        ReminderStore.markFired(id);
      }
      return;
    }

    book(id, () -> fireReminder(id, channelId, message), delaySeconds);
    logger.info("Scheduled reminder id={} to fire in {}s (at {})", id, delaySeconds, triggerTime);
  }

  /** True if a reminder that's {@code delaySeconds} (negative) overdue should still fire. */
  static boolean isWithinGraceWindow(final long delaySeconds) {
    return delaySeconds < 0 && -delaySeconds <= GRACE_WINDOW_SECONDS;
  }

  private static void fireReminder(final long id, final String channelId, final String message) {
    try {
      if (jda == null) {
        logger.error("JDA not set - cannot fire reminder id={}", id);
        return;
      }
      if (isDmTarget(channelId)) {
        final String userId = dmUserId(channelId);
        jda.retrieveUserById(userId).queue(
            user -> user.openPrivateChannel().queue(
                dm -> {
                  dm.sendMessage(message).queue();
                  logger.info("Fired reminder id={} as DM to {}", id, userId);
                },
                err -> logger.warn("Reminder id={} openPrivateChannel failed: {}", id,
                    err.getMessage())),
            err -> logger.warn("Reminder id={} user {} not found: {}", id, userId,
                err.getMessage()));
      } else {
        final TextChannel channel = jda.getTextChannelById(channelId);
        if (channel != null) {
          channel.sendMessage(message).queue();
          logger.info("Fired reminder id={} in channel {}", id, channelId);
        } else {
          logger.warn("Reminder channel {} not found for id={}", channelId, id);
        }
      }
      ReminderStore.markFired(id);
    } catch (final Exception e) {
      logger.error("Failed to fire reminder id={}", id, e);
    }
  }

  /**
   * DM-delivered reminders persist their target as {@code "dm:<userId>"} in the reminder's
   * {@code channel_id} field. Discord channel ids are numeric snowflakes, so the {@code "dm:"}
   * prefix can never collide with a real channel, and because the marker is stored (not derived
   * at fire time) a DM reminder still fires as a DM after a restart replay via loadPending().
   */
  static final String DM_PREFIX = "dm:";

  /** Builds the persisted {@code channel_id} marker that routes a reminder to a user's DMs. */
  public static String dmTarget(final String userId) {
    return DM_PREFIX + userId;
  }

  /** True when a stored reminder target is a DM marker rather than a real channel id. */
  static boolean isDmTarget(final String channelId) {
    return channelId != null && channelId.startsWith(DM_PREFIX)
        && channelId.length() > DM_PREFIX.length();
  }

  /** Extracts the recipient user id from a DM marker; caller must have checked {@link #isDmTarget}. */
  static String dmUserId(final String channelId) {
    return channelId.substring(DM_PREFIX.length());
  }
}
