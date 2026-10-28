package com.projects.coding;

import java.time.OffsetDateTime;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ThreadCleanupScheduler {

  private static final Logger logger = LoggerFactory.getLogger(ThreadCleanupScheduler.class);
  private static final String CODING_THREAD_PREFIX = "code: ";
  private static final long MAX_AGE_HOURS = 24;
  private static final long CHECK_INTERVAL_HOURS = 6;
  private static final String GUILD_ID = "435952602316800024";
  
  private static final String ARCH_CATEGORY_ID = "1495574721331200025";

  private static final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "thread-cleanup");
        t.setDaemon(true);
        return t;
      });

  private ThreadCleanupScheduler() {}

  public static void start(final JDA jda) {
    logger.info("[THREAD-CLEANUP] Scheduled every {} hours", CHECK_INTERVAL_HOURS);
    scheduler.scheduleAtFixedRate(
        () -> {
          try {
            cleanup(jda);
          } catch (final Exception e) {
            logger.error("[THREAD-CLEANUP] Unhandled error: {}", e.getMessage(), e);
          }
        },
        60,        TimeUnit.HOURS.toSeconds(CHECK_INTERVAL_HOURS),
        TimeUnit.SECONDS
    );
  }

  private static void cleanup(final JDA jda) {
    final Guild guild = jda.getGuildById(GUILD_ID);
    if (guild == null) {
      logger.warn("[THREAD-CLEANUP] Guild {} not found", GUILD_ID);
      return;
    }

    final OffsetDateTime cutoff = OffsetDateTime.now().minusHours(MAX_AGE_HOURS);
    int deleted = 0;

    for (final ThreadChannel thread : guild.getThreadChannels()) {
      if (isCodingThread(thread) && thread.getTimeCreated().isBefore(cutoff)) {
        deleteThread(thread, "active");
        deleted++;
      }
    }

    for (final TextChannel channel : guild.getTextChannels()) {
      if (ARCH_CATEGORY_ID.equals(
          channel.getParentCategory() != null ? channel.getParentCategory().getId() : null)) {
        continue;
      }
      try {
        for (final ThreadChannel thread :
            channel.retrieveArchivedPublicThreadChannels().complete()) {
          if (isCodingThread(thread) && thread.getTimeCreated().isBefore(cutoff)) {
            deleteThread(thread, "archived");
            deleted++;
          }
        }
      } catch (final Exception e) {
        logger.debug("Thread cleanup: skipping channel {}: {}", channel.getName(), e.toString());
      }
    }

    if (deleted > 0) {
      logger.info("[THREAD-CLEANUP] Deleted {} coding thread(s)", deleted);
    } else {
      logger.debug("[THREAD-CLEANUP] No stale coding threads found");
    }
  }

  private static boolean isCodingThread(final ThreadChannel thread) {
    return thread.getName().startsWith(CODING_THREAD_PREFIX);
  }

  private static void deleteThread(final ThreadChannel thread, final String type) {
    try {
      ClaudeStreamSession.closeThread(thread.getId());
      CodingSessionManager.remove(thread.getId());
      CodingSessionStore.remove(thread.getId());
      thread.delete().complete();
      logger.info("[THREAD-CLEANUP] Deleted {} thread: {} (created {})",
          type, thread.getName(), thread.getTimeCreated());
    } catch (final Exception e) {
      logger.warn("[THREAD-CLEANUP] Failed to delete {} thread {}: {}",
          type, thread.getName(), e.getMessage());
    }
  }
}
