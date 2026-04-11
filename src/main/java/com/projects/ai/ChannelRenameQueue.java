package com.projects.ai;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Thread-safe queue for Discord channel renames.
 * Enforces a 5-minute per-channel rate limit (Discord allows 2 per 10 min; we are conservative).
 * Drains every 30 seconds via a background scheduler.
 */
public final class ChannelRenameQueue {
  private static final Logger logger = LoggerFactory.getLogger(ChannelRenameQueue.class);
  private static final ChannelRenameQueue INSTANCE = new ChannelRenameQueue();
  private static final long RATE_LIMIT_MS = TimeUnit.MINUTES.toMillis(5);

  private record RenameTask(String channelId, String newName) {}

  private final Map<String, String> pendingRenames = new LinkedHashMap<>();
  private final Map<String, Long> lastRenameTime = new java.util.concurrent.ConcurrentHashMap<>();
  private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
      r -> Thread.ofVirtual().unstarted(r));
  private volatile JDA jda;

  private ChannelRenameQueue() {}

  public static ChannelRenameQueue getInstance() {
    return INSTANCE;
  }

  public void init(final JDA jda) {
    this.jda = jda;
    scheduler.scheduleAtFixedRate(this::drain, 30, 30, TimeUnit.SECONDS);
    logger.info("ChannelRenameQueue initialized");
  }

  /**
   * Enqueues a rename. If the channel is already pending, replaces the name.
   *
   * @param channelId Discord text channel ID
   * @param newName   Desired new name (will be sanitized)
   */
  public synchronized void enqueue(final String channelId, final String newName) {
    final String sanitized = sanitize(newName);
    pendingRenames.put(channelId, sanitized);
    logger.info("Queued rename for channel {}: '{}'", channelId, sanitized);
  }

  private void drain() {
    if (jda == null) {
      return;
    }
    final long now = System.currentTimeMillis();
    final Map<String, String> snapshot;
    synchronized (this) {
      snapshot = new LinkedHashMap<>(pendingRenames);
    }

    for (final var entry : snapshot.entrySet()) {
      final String channelId = entry.getKey();
      final String newName = entry.getValue();
      final long last = lastRenameTime.getOrDefault(channelId, 0L);
      if (now - last < RATE_LIMIT_MS) {
        logger.debug("[text kept private]",
            channelId, RATE_LIMIT_MS - (now - last));
        continue;
      }

      try {
        final TextChannel channel = jda.getTextChannelById(channelId);
        if (channel == null) {
          logger.warn("Channel {} not found, removing from queue", channelId);
          synchronized (this) {
            pendingRenames.remove(channelId);
          }
          continue;
        }
        channel.getManager().setName(newName).complete();
        lastRenameTime.put(channelId, System.currentTimeMillis());
        synchronized (this) {
          pendingRenames.remove(channelId);
        }
        logger.info("Renamed channel {} to '{}'", channelId, newName);
      } catch (final Exception e) {
        logger.error("Failed to rename channel {}: {}", channelId, e.getMessage());
      }
    }
  }

  
  public static String sanitize(final String name) {
    return name.toLowerCase()
        .replaceAll("\\s+", "-")
        .replaceAll("[^a-z0-9\\-]", "")
        .replaceAll("-{2,}", "-")
        .replaceAll("^-|-$", "")
        .substring(0, Math.min(name.length(), 100));
  }
}
