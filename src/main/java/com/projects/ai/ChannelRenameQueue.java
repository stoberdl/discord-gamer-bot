package com.projects.ai;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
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

  // Dedup by channelId - later enqueues replace earlier ones for same channel
  private final Map<String, String> pendingRenames = new LinkedHashMap<>();
  private final Map<String, Long> lastRenameTime = new ConcurrentHashMap<>();
  // Tracks expected names for the current batch verification
  private final Map<String, String> batchExpected = new ConcurrentHashMap<>();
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
    batchExpected.put(channelId, sanitized);
    logger.info("Queued rename for channel {}: '{}'", channelId, sanitized);
  }

  /**
   * Clears the batch tracking state. Call this before starting a new rename batch.
   */
  public synchronized void clearBatch() {
    batchExpected.clear();
  }

  /**
   * Schedules a verification check after the given delay.
   * Takes a snapshot of currently-expected renames, then after the delay checks each channel
   * and reports any that didn't get renamed as expected.
   *
   * @param reportChannelId Discord channel ID to send the report to
   * @param delayMinutes    How long to wait before checking
   */
  public void scheduleVerification(final String reportChannelId, final long delayMinutes) {
    final Map<String, String> snapshot;
    synchronized (this) {
      snapshot = new LinkedHashMap<>(batchExpected);
      batchExpected.clear();
    }
    if (snapshot.isEmpty()) {
      logger.info("Verification scheduled but batch is empty - skipping");
      return;
    }
    logger.info("Verification scheduled for {} channels in {} minutes", snapshot.size(), delayMinutes);

    scheduler.schedule(() -> {
      if (jda == null) {
        logger.warn("Rename verification: JDA not available");
        return;
      }
      int succeeded = 0;
      final StringBuilder failures = new StringBuilder();

      for (final var entry : snapshot.entrySet()) {
        final String channelId = entry.getKey();
        final String expectedName = entry.getValue();
        GuildChannel ch = jda.getGuildChannelById(channelId);
        if (ch == null) {
          ch = jda.getVoiceChannelById(channelId);
        }
        if (ch == null) {
          failures.append("❌ `").append(channelId).append("` - channel not found\n");
          continue;
        }
        if (ch.getName().equals(expectedName)) {
          succeeded++;
        } else {
          failures.append("❌ `").append(ch.getName()).append("` - expected `").append(expectedName).append("`\n");
        }
      }

      final net.dv8tion.jda.api.entities.channel.concrete.TextChannel reportChannel = jda.getTextChannelById(reportChannelId);
      if (reportChannel == null) {
        logger.warn("Rename verification: report channel {} not found", reportChannelId);
        return;
      }

      if (succeeded == snapshot.size()) {
        reportChannel.sendMessage("✅ rename check: all **" + succeeded + "** channels renamed irie 🥁").queue();
        logger.info("Rename verification passed: {}/{} channels renamed", succeeded, snapshot.size());
      } else {
        final String header = "⚠️ rename check: **" + succeeded + "/" + snapshot.size() + "** done. issues:\n";
        final String body = failures.toString();
        final String full = header + body;
        reportChannel.sendMessage(full.substring(0, Math.min(full.length(), 1900))).queue();
        logger.warn("Rename verification failures:\n{}", body);
      }
    }, delayMinutes, TimeUnit.MINUTES);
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
        logger.debug("Rate-limited rename for channel {} - {} ms remaining",
            channelId, RATE_LIMIT_MS - (now - last));
        continue;
      }

      try {
        GuildChannel channel = jda.getGuildChannelById(channelId);
        if (channel == null) {
          channel = jda.getVoiceChannelById(channelId);
        }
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

  /**
   * Sanitizes channel name: lowercase, spaces → hyphens, strip ASCII junk (keep a-z, 0-9, -),
   * preserve ALL non-ASCII chars (emoji, Unicode) by checking char value > 127 directly.
   * Java regex character class ranges are unreliable for surrogate pairs - we iterate manually.
   */
  public static String sanitize(final String name) {
    final String lowered = name.toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", "-");
    final StringBuilder sb = new StringBuilder();
    for (int i = 0; i < lowered.length(); i++) {
      final char c = lowered.charAt(i);
      // Keep ASCII alphanumeric + hyphen, AND keep everything non-ASCII (emoji surrogate pairs, unicode)
      if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c > 127) {
        sb.append(c);
      }
    }
    String result = sb.toString()
        .replaceAll("-{2,}", "-")
        .replaceAll("^-|-$", "");
    if (result.isEmpty()) {
      result = "channel";
    }
    return result.substring(0, Math.min(result.length(), 100));
  }
}
