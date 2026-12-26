package com.projects.ai;

import com.projects.botconfig.AppPaths;
import com.projects.listeners.MessageListener;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.utils.TimeUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Catches up on anything that would have woken R while it was down.
 *
 * <p>A rebuild takes the bot offline for a minute or two, and anyone who @s it, replies to it, or
 * types an "r ..." trigger in that window used to get silence. On startup this scans every text
 * channel that saw activity during the gap, finds the messages that WOULD have triggered a reply,
 * and answers them oldest-first through {@link MessageListener#processQueuedMention}.
 *
 *
 * <p>The gap is bounded two ways so a restart never re-answers old chat: a heartbeat file records
 * the last moment the bot was alive, and {@link #MAX_MISSED_WINDOW_MINUTES} caps how far back the
 * scan will ever reach even if the bot was down for a day.
 */
public final class StartupMessageQueue {

  private static final Logger logger = LoggerFactory.getLogger(StartupMessageQueue.class);
  private static final int HISTORY_LIMIT = 50;

  /** Never look further back than this, however long the bot was down. */
  private static final long MAX_MISSED_WINDOW_MINUTES = 30;

  
  static final int MAX_QUEUED = 4;

  /** How often the "I am alive" timestamp is written while the bot is running. */
  private static final long HEARTBEAT_SECONDS = 60;

  private static final Path HEARTBEAT =
      Paths.get(AppPaths.PROJECT_DIR, "data", "last_alive.txt");

  private StartupMessageQueue() {}

  public static void processOnStartup(final JDA jda) {
    startHeartbeat();
    Thread.startVirtualThread(() -> {
      try {
        // Small delay so the bot is fully ready before we start querying
        Thread.sleep(3000);
        scan(jda);
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (final Exception e) {
        logger.error("[QUEUE] Startup processing failed: {}", e.getMessage());
      }
    });
  }

  private static void scan(final JDA jda) throws InterruptedException {
    final OffsetDateTime after = scanFrom();
    final List<Message> missed = new ArrayList<>();

    for (final TextChannel channel : jda.getTextChannels()) {
      if (!channel.canTalk() || !hadActivityAfter(channel, after)) {
        continue;
      }
      try {
        missed.addAll(missedIn(jda, channel, after));
      } catch (final Exception e) {
        logger.warn("[QUEUE] could not read #{}: {}", channel.getName(), e.getMessage());
      }
    }

    relayMissedDmReplies(jda, after);

    if (missed.isEmpty()) {
      logger.info("[QUEUE] No missed messages since {}", after);
      return;
    }

    missed.sort(Comparator.comparing(Message::getTimeCreated));

    // Ready checks are deterministic and cost no model call, so they skip the cap and go first,
    // oldest-first, exactly as they would have landed live.
    final OffsetDateTime now = OffsetDateTime.now();
    final List<Message> chat = new ArrayList<>();
    for (final Message msg : missed) {
      final MessageListener.ReadyReplay replay =
          MessageListener.missedReadyCheck(msg.getContentRaw(), msg.getTimeCreated(), now);
      if (replay == null) {
        chat.add(msg);
        continue;
      }
      try {
        MessageListener.replayReadyCheck(jda, msg, replay);
      } catch (final Exception e) {
        logger.warn("[QUEUE] ready check replay failed: {}", e.getMessage());
      }
    }

    final List<Message> queue = capNewest(chat, MAX_QUEUED);
    logger.info("[QUEUE] {} missed message(s) found, answering {}", missed.size(), queue.size());

    for (final Message msg : queue) {
      MessageListener.processQueuedMention(jda, msg.getChannel().asTextChannel(), msg);
      // Small gap between queued responses to avoid hammering Claude CLI
      Thread.sleep(4000);
    }
  }

  /** DM replies to R that arrived while the bot was down: relay them like a live reply would. */
  private static void relayMissedDmReplies(final JDA jda, final OffsetDateTime after) {
    for (final String userId : DmReplyStore.pendingUsers()) {
      try {
        final var dm = jda.retrieveUserById(userId).complete().openPrivateChannel().complete();
        final List<Message> recent = dm.getHistory().retrievePast(10).complete();
        // Oldest first: the first reply from them after the bot went down is the answer.
        for (int i = recent.size() - 1; i >= 0; i--) {
          final Message m = recent.get(i);
          if (m.getAuthor().getId().equals(userId) && m.getTimeCreated().isAfter(after)) {
            if (MessageListener.relayDmReply(jda, m)) {
              logger.info("[QUEUE] relayed missed DM reply from {}", m.getAuthor().getName());
            }
            break;
          }
        }
      } catch (final Exception e) {
        logger.warn("[QUEUE] could not check DMs of {}: {}", userId, e.getMessage());
      }
    }
  }

  /** Triggering messages in one channel, newer than {@code after} and not yet replied to by R. */
  private static List<Message> missedIn(
      final JDA jda, final TextChannel channel, final OffsetDateTime after) {
    final List<Message> history = channel.getHistory().retrievePast(HISTORY_LIMIT).complete();
    final List<Message> found = new ArrayList<>();
    if (history == null || history.isEmpty()) {
      return found;
    }
    final String selfId = jda.getSelfUser().getId();

    final java.util.Set<String> answered = new java.util.HashSet<>();
    for (final Message msg : history) {
      if (msg.getAuthor().getId().equals(selfId) && msg.getMessageReference() != null) {
        answered.add(msg.getMessageReference().getMessageId());
      }
    }

    for (final Message msg : history) {
      if (msg.getTimeCreated().isBefore(after)) {
        break; // everything past here is older still
      }
      if (msg.getAuthor().isBot()) {
        continue;
      }
      // A missed ready check is found even if R has spoken since: a chat reply never handled it.
      if (MessageListener.missedReadyCheck(msg.getContentRaw(), msg.getTimeCreated(),
          OffsetDateTime.now()) != null) {
        found.add(msg);
        continue;
      }
      if (answered.contains(msg.getId()) || msg.getReactions().stream().anyMatch(r -> r.isSelf()
          && r.getEmoji().getName().equals(MessageListener.DONE_TICK))) {
        continue;
      }
      final Message ref = msg.getReferencedMessage();
      final boolean repliesToBot = ref != null && ref.getAuthor().getId().equals(selfId);
      if (wouldTrigger(msg.getContentRaw(), msg.getMentions().isMentioned(jda.getSelfUser()),
          repliesToBot)) {
        found.add(msg);
      }
    }
    return found;
  }

  /**
   * Would this message have woken R had the bot been online: an @, a reply to one of its messages,
   * or an "r ..." chat trigger. Ready-check spellings ("r", "r in 10") are not chat triggers; the
   * scan replays those separately through {@link MessageListener#missedReadyCheck}.
   */
  static boolean wouldTrigger(
      final String content, final boolean mentionsBot, final boolean repliesToBot) {
    if (mentionsBot || repliesToBot) {
      return true;
    }
    return MessageListener.isChatTrigger(content);
  }

  /** Keeps at most {@code max} entries from an oldest-first list, dropping the oldest ones. */
  static <T> List<T> capNewest(final List<T> oldestFirst, final int max) {
    if (oldestFirst.size() <= max) {
      return new ArrayList<>(oldestFirst);
    }
    return new ArrayList<>(oldestFirst.subList(oldestFirst.size() - max, oldestFirst.size()));
  }

  /** The oldest point the scan is allowed to reach: last heartbeat, floored at the window. */
  static OffsetDateTime scanFrom(final Instant lastAlive, final OffsetDateTime now) {
    final OffsetDateTime floor = now.minusMinutes(MAX_MISSED_WINDOW_MINUTES);
    if (lastAlive == null) {
      return floor;
    }
    final OffsetDateTime alive = lastAlive.atOffset(ZoneOffset.UTC);
    return alive.isAfter(floor) ? alive : floor;
  }

  private static OffsetDateTime scanFrom() {
    return scanFrom(lastAlive(), OffsetDateTime.now());
  }

  /** Cheap activity check: the channel's newest message id carries its timestamp, no API call. */
  private static boolean hadActivityAfter(final TextChannel channel, final OffsetDateTime after) {
    try {
      final long latest = channel.getLatestMessageIdLong();
      return latest != 0 && TimeUtil.getTimeCreated(latest).isAfter(after);
    } catch (final Exception e) {
      return false;
    }
  }

  private static Instant lastAlive() {
    try {
      if (!Files.isRegularFile(HEARTBEAT)) {
        return null;
      }
      return Instant.parse(Files.readString(HEARTBEAT, StandardCharsets.UTF_8).trim());
    } catch (final Exception e) {
      logger.warn("Could not read heartbeat {}: {}", HEARTBEAT, e.toString());
      return null;
    }
  }

  private static void startHeartbeat() {
    final ScheduledExecutorService exec =
        Executors.newSingleThreadScheduledExecutor(r -> {
          final Thread t = new Thread(r, "startup-queue-heartbeat");
          t.setDaemon(true);
          return t;
        });
    exec.scheduleAtFixedRate(StartupMessageQueue::writeHeartbeat,
        HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
  }

  private static void writeHeartbeat() {
    if (ChatRebuildTrigger.holdNewChats()) {
      return; // messages from here on are answered after the restart
    }
    try {
      Files.createDirectories(HEARTBEAT.getParent());
      Files.writeString(HEARTBEAT, Instant.now().toString(), StandardCharsets.UTF_8);
    } catch (final Exception e) {
      logger.debug("[QUEUE] heartbeat write failed: {}", e.getMessage());
    }
  }
}
