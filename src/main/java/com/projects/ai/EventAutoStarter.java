package com.projects.ai;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.ScheduledEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class EventAutoStarter {
  private static final Logger logger = LoggerFactory.getLogger(EventAutoStarter.class);

  /** An event this far past its start that still never started is stale; leave it alone. */
  static final Duration STALE_AFTER = Duration.ofHours(6);

  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "event-autostart");
        t.setDaemon(true);
        return t;
      });

  /**
   * Events already sent a start PATCH, in flight or failed. Each event gets one try: a refused
   * start (channel override, stage perms) would otherwise retry every 30 s for 6 h and flood the
   * logs channel with WARNs, and an in-flight PATCH would be sent again. Ids drop out once the
   * event is no longer SCHEDULED, so the set stays small.
   */
  private static final Set<String> ATTEMPTED = ConcurrentHashMap.newKeySet();

  private EventAutoStarter() {}

  /** True the first time an event id is claimed, false on every later call. */
  static boolean claim(final String eventId) {
    return ATTEMPTED.add(eventId);
  }

  /** Forget claimed ids that are no longer SCHEDULED events. */
  static void retainOnly(final Set<String> stillScheduled) {
    ATTEMPTED.retainAll(stillScheduled);
  }

  public static void start(final JDA jda) {
    SCHED.scheduleAtFixedRate(() -> {
      try {
        tick(jda);
      } catch (final Exception e) {
        logger.warn("Event auto-start tick failed: {}", e.getMessage());
      }
    }, 15, 30, TimeUnit.SECONDS);
  }

  /** Pure decision: should an event with this status/start/end be started now. */
  static boolean shouldStart(final ScheduledEvent.Status status, final OffsetDateTime start,
      final OffsetDateTime end, final OffsetDateTime now) {
    if (status != ScheduledEvent.Status.SCHEDULED || start == null) return false;
    if (start.isAfter(now)) return false;
    if (end != null && !end.isAfter(now)) return false;
    return Duration.between(start, now).compareTo(STALE_AFTER) <= 0;
  }

  private static void tick(final JDA jda) {
    final OffsetDateTime now = OffsetDateTime.now();
    final Set<String> scheduled = new HashSet<>();
    for (final Guild guild : jda.getGuilds()) {
      for (final ScheduledEvent ev : guild.getScheduledEvents()) {
        if (ev.getStatus() == ScheduledEvent.Status.SCHEDULED) scheduled.add(ev.getId());
      }
    }
    retainOnly(scheduled);
    for (final Guild guild : jda.getGuilds()) {
      if (!guild.getSelfMember().hasPermission(Permission.MANAGE_EVENTS)) continue;
      for (final ScheduledEvent ev : guild.getScheduledEvents()) {
        if (!shouldStart(ev.getStatus(), ev.getStartTime(), ev.getEndTime(), now)) continue;
        if (!claim(ev.getId())) continue;
        ev.getManager().setStatus(ScheduledEvent.Status.ACTIVE).queue(
            ok -> logger.info("Auto-started event '{}' in {}", ev.getName(), guild.getName()),
            err -> logger.warn("Failed to auto-start event '{}' (no retry): {}", ev.getName(),
                err.getMessage()));
      }
    }
  }
}
