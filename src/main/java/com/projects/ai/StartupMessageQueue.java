package com.projects.ai;

import com.projects.listeners.MessageListener;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class StartupMessageQueue {

  private static final Logger logger = LoggerFactory.getLogger(StartupMessageQueue.class);
  private static final String MAIN_CHANNEL_ID = "1495574721331200003";
  private static final int HISTORY_LIMIT = 50;
  private static final long MAX_MISSED_WINDOW_MINUTES = 30;

  private StartupMessageQueue() {}

  public static void processOnStartup(final JDA jda) {
    Thread.startVirtualThread(() -> {
      try {
        // Small delay so the bot is fully ready before we start querying
        Thread.sleep(3000);

        final TextChannel channel = jda.getTextChannelById(MAIN_CHANNEL_ID);
        if (channel == null) {
          logger.warn("[QUEUE] Main channel {} not found", MAIN_CHANNEL_ID);
          return;
        }

        final List<Message> history = channel.getHistory().retrievePast(HISTORY_LIMIT).complete();
        if (history == null || history.isEmpty()) return;

        final String botId = jda.getSelfUser().getId();
        final OffsetDateTime cutoff = OffsetDateTime.now().minusMinutes(MAX_MISSED_WINDOW_MINUTES);

        OffsetDateTime botLastTime = null;
        for (final Message msg : history) {
          if (msg.getAuthor().getId().equals(botId)) {
            botLastTime = msg.getTimeCreated();
            break;
          }
        }

        if (botLastTime == null) {
          logger.info("[text kept private]");
          return;
        }

        final List<Message> missed = new ArrayList<>();
        for (final Message msg : history) {
          if (msg.getAuthor().isBot()) continue;
          if (!msg.getTimeCreated().isAfter(botLastTime)) continue;
          if (msg.getTimeCreated().isBefore(cutoff)) continue;
          if (msg.getMentions().isMentioned(jda.getSelfUser())) {
            missed.add(msg);
          }
        }

        if (missed.isEmpty()) {
          logger.info("[text kept private]");
          return;
        }

        Collections.reverse(missed);
        logger.info("[text kept private]", missed.size());

        for (final Message msg : missed) {
          MessageListener.processQueuedMention(jda, channel, msg);
          // Small gap between queued responses to avoid hammering Claude CLI
          Thread.sleep(4000);
        }

      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (final Exception e) {
        logger.error("[QUEUE] Startup processing failed: {}", e.getMessage());
      }
    });
  }
}
