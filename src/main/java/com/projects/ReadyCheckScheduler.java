package com.projects;

import com.projects.readycheck.utils.ReadyCheckTimeParser;
import com.projects.readycheck.utils.ReadyCheckUtils;
import com.projects.readycheck.utils.UserTimezone;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ReadyCheckScheduler {
  private static final Logger logger = LoggerFactory.getLogger(ReadyCheckScheduler.class);
  private static final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4);
  private static final ZoneId SYSTEM_TIMEZONE = ZoneId.systemDefault();
  private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("h:mm a");

  private ReadyCheckScheduler() {}

  public static ScheduledExecutorService getScheduler() {
    return scheduler;
  }

  public static void scheduleReadyAt(
      final ReadyCheckManager.ReadyCheck readyCheck,
      final String timeInput,
      final String userId,
      final JDA jda) {
    try {
      final long delayMinutes = ReadyCheckTimeParser.parseTimeInputAsMinutes(timeInput);

      ensureUserInTargets(readyCheck, userId);
      cancelExistingScheduledUser(readyCheck, userId);

      final Instant targetTime = Instant.now().plus(Duration.ofMinutes(delayMinutes));
      scheduleUserReady(readyCheck, userId, targetTime, jda);
    } catch (final com.projects.readycheck.exceptions.InvalidTimeFormatException e) {
      logger.error("Invalid time format for scheduling: {}", e.getMessage(), e);
    }
  }

  public static String scheduleReadyAtSmart(
      final ReadyCheckManager.ReadyCheck readyCheck,
      final String timeInput,
      final String userId,
      final JDA jda) {
    final ZoneId userZone = UserTimezone.getTimezone(userId);
    final LocalTime targetTime = ReadyCheckTimeParser.parseTargetTime(timeInput, userZone);
    // Parsed first: an unreadable time throws above and leaves their pick alone.
    ensureUserInTargets(readyCheck, userId);
    cancelExistingScheduledUser(readyCheck, userId);
    clearPick(readyCheck, userId);

    final Instant target = smartTarget(java.time.ZonedDateTime.now(userZone), targetTime);
    final ScheduledFuture<?> reminderFuture = scheduler.schedule(
        () -> sendReadyReminder(readyCheck.getId(), userId, jda),
        delayMillis(Instant.now(), target),
        TimeUnit.MILLISECONDS);

    final ReadyCheckManager.ScheduledUser scheduledUser =
        new ReadyCheckManager.ScheduledUser(target.toEpochMilli(), reminderFuture);
    readyCheck.getScheduledUsers().put(userId, scheduledUser);

    return targetTime.format(TIME_FORMATTER);
  }

  /**
   * The next {@code time} on the user's clock, today or tomorrow. Zoned, so a "r at 1pm" set the
   * day before a DST change still fires at 1pm local, not an hour off.
   */
  static Instant smartTarget(final java.time.ZonedDateTime now, final LocalTime time) {
    java.time.ZonedDateTime target = now.toLocalDate().atTime(time).atZone(now.getZone());
    if (!target.isAfter(now)) {
      target = now.toLocalDate().plusDays(1).atTime(time).atZone(now.getZone());
    }
    return target.toInstant();
  }

  /** Milliseconds until {@code target} (at least 1 s); minutes truncated made "r in 30" fire at 29. */
  static long delayMillis(final Instant now, final Instant target) {
    return Math.max(1000L, Duration.between(now, target).toMillis());
  }

  private static final String KARRIGAN_CHANNEL_ID = "1094773741977600004";
  private static final ZoneId EST = ZoneId.of("America/New_York");

  public static void scheduleKarriganBirthday(final JDA jda) {
    final LocalDateTime now = LocalDateTime.now(EST);

    final LocalDateTime shoutoutTime = LocalDateTime.of(2026, 4, 25, 10, 0);
    final LocalDateTime triviaTime = LocalDateTime.of(2026, 4, 25, 12, 17);

    if (now.isBefore(shoutoutTime)) {
      final long shoutoutDelay = Duration.between(now, shoutoutTime).toMinutes() + 1;
      scheduler.schedule(() -> sendKarriganBirthday(jda), shoutoutDelay, TimeUnit.MINUTES);
      logger.info("Karrigan birthday shoutout scheduled in {} minutes", shoutoutDelay);
    }

    if (now.isBefore(triviaTime)) {
      final long triviaDelay = Duration.between(now, triviaTime).toMinutes() + 1;
      scheduler.schedule(() -> sendKarriganTrivia(jda), triviaDelay, TimeUnit.MINUTES);
      logger.info("Karrigan trivia scheduled in {} minutes", triviaDelay);
    }
  }

  private static void sendKarriganBirthday(final JDA jda) {
    final net.dv8tion.jda.api.entities.channel.concrete.TextChannel channel =
        jda.getTextChannelById(KARRIGAN_CHANNEL_ID);
    if (channel == null) return;
    channel.sendMessage(
        "🎂 big up **Finn 'karrigan' Andersen** - di man turn 39 today (April 25)! "
        + "one of di greatest IGL CS has ever seen. 39 and still fragging, nuff respect. 🫡"
    ).queue();
  }

  private static void sendKarriganTrivia(final JDA jda) {
    final net.dv8tion.jda.api.entities.channel.concrete.TextChannel channel =
        jda.getTextChannelById(KARRIGAN_CHANNEL_ID);
    if (channel == null) return;
    channel.sendMessage(
        "🧠 **karrigan trivia fi di birthday man:**\n"
        + "- born April 25, 1987 in Randers, Denmark\n"
        + "- IGL for Astralis, FaZe, mousesports, Falcons - basically di whole CS history book\n"
        + "- won ESL One Cologne 2016 wid FaZe as one of di most iconic runs in CS:GO\n"
        + "- known fi di most creative utility and strat calling di game ever see\n"
        + "- recently moved to Falcons wid NiKo. di reunion people didn't know dem wanted 👀"
    ).queue();
  }

  public static void startPeriodicUpdater() {
    scheduler.scheduleWithFixedDelay(() -> {
      try {
        ReadyCheckManager.expireOld();
        updateAllReadyCheckCountdowns();
      } catch (final Exception e) {
        logger.error("Error in periodic updater: {}", e.getMessage(), e);
      }
    }, 1, 1, TimeUnit.MINUTES);
  }

  public static void cleanupExpiredScheduledUsers(final ReadyCheckManager.ReadyCheck readyCheck) {
    final long currentTime = System.currentTimeMillis();
    final Set<String> expiredUsers = readyCheck.getScheduledUsers().entrySet().stream()
        .filter(entry -> entry.getValue().readyTimestamp() <= currentTime)
        .map(java.util.Map.Entry::getKey)
        .collect(Collectors.toSet());

    expiredUsers.forEach(userId -> {
      final ReadyCheckManager.ScheduledUser s = readyCheck.getScheduledUsers().remove(userId);
      if (s != null) {
        readyCheck.readyAtFired(s.readyTimestamp());
      }
    });
  }

  public static void cancelExistingScheduledUser(
      final ReadyCheckManager.ReadyCheck readyCheck, final String userId) {
    final ReadyCheckManager.ScheduledUser existingScheduled =
        readyCheck.getScheduledUsers().remove(userId);
    if (existingScheduled != null) {
      existingScheduled.cancel();
    }
  }

  private static void updateAllReadyCheckCountdowns() {
    final JDA jda = ReadyCheckManager.getJDA();
    if (jda == null) return;

    for (final ReadyCheckManager.ReadyCheck readyCheck :
        ReadyCheckManager.getActiveReadyChecks().values()) {

      if (readyCheck.getStatus() != ReadyCheckManager.ReadyCheckStatus.ACTIVE) {
        continue;
      }

      removeBotsFromReadyCheck(readyCheck, jda);
      final boolean embedNeedsUpdate = checkAndReadyUsersInVoice(readyCheck, jda);

      ReadyCheckManager.updateReadyCheckEmbed(readyCheck.getId(), jda);

      if (embedNeedsUpdate && ReadyCheckManager.checkIfAllReady(readyCheck.getId())) {
        ReadyCheckManager.notifyAllReady(readyCheck.getId(), jda);
      }
    }
  }

  private static boolean removeBotsFromReadyCheck(
      final ReadyCheckManager.ReadyCheck readyCheck, final JDA jda) {
    final Guild guild = jda.getGuildById(readyCheck.getGuildId());
    if (guild == null) return false;

    final Set<String> allUsers = getAllUsers(readyCheck);
    final Set<String> botUsers = new HashSet<>();

    for (final String userId : allUsers) {
      final Member member = guild.getMemberById(userId);
      if (member != null && member.getUser().isBot()) {
        botUsers.add(userId);
      }
    }

    if (botUsers.isEmpty()) return false;

    for (final String botUserId : botUsers) {
      readyCheck.getTargetUsers().remove(botUserId);
      readyCheck.getReadyUsers().remove(botUserId);
      readyCheck.getPassedUsers().remove(botUserId);
      readyCheck.getScheduledUsers().remove(botUserId);
      readyCheck.getUserTimers().remove(botUserId);
    }

    return true;
  }

  private static boolean checkAndReadyUsersInVoice(
      final ReadyCheckManager.ReadyCheck readyCheck, final JDA jda) {
    final Guild guild = jda.getGuildById(readyCheck.getGuildId());
    if (guild == null) return false;

    boolean anyChanges = false;
    final Set<String> allUsers = getAllUsers(readyCheck);

    for (final String userId : allUsers) {
      if (isUserAlreadyProcessed(readyCheck, userId)) {
        continue;
      }

      final Member member = guild.getMemberById(userId);
      if (member == null) {
        continue;
      }

      if (shouldAutoReadyUserInVoice(member)) {
        autoReadyUserInVoice(readyCheck, userId);
        anyChanges = true;
      }
    }

    return anyChanges;
  }

  /**
   * Giving a time replaces an earlier Ready, Maybe or Pass. A leftover Maybe counted as ready and
   * completed the check before the time came; a leftover Pass held it open for good.
   */
  private static void clearPick(final ReadyCheckManager.ReadyCheck readyCheck, final String userId) {
    readyCheck.getReadyUsers().remove(userId);
    readyCheck.getMaybeUsers().remove(userId);
    readyCheck.getPassedUsers().remove(userId);
  }

  private static void scheduleUserReady(
      final ReadyCheckManager.ReadyCheck readyCheck,
      final String userId,
      final Instant targetTime,
      final JDA jda) {
    clearPick(readyCheck, userId);

    final ScheduledFuture<?> reminderFuture = scheduler.schedule(
        () -> sendReadyReminder(readyCheck.getId(), userId, jda),
        delayMillis(Instant.now(), targetTime),
        TimeUnit.MILLISECONDS);

    final ReadyCheckManager.ScheduledUser scheduledUser =
        new ReadyCheckManager.ScheduledUser(targetTime.toEpochMilli(), reminderFuture);
    readyCheck.getScheduledUsers().put(userId, scheduledUser);
  }

  public static void sendReadyReminder(final String readyCheckId, final String userId, final JDA jda) {
    final ReadyCheckManager.ReadyCheck readyCheck =
        ReadyCheckManager.getActiveReadyCheck(readyCheckId);
    if (readyCheck == null) return;

    final Guild guild = jda.getGuildById(readyCheck.getGuildId());
    if (guild == null) return;

    final Member member = guild.getMemberById(userId);
    if (member == null) return;

    final ReadyCheckManager.ScheduledUser due = readyCheck.getScheduledUsers().get(userId);
    // Its time came: the check lives an hour past it, so the reminder repost isn't expired at once.
    readyCheck.readyAtFired(due != null ? due.readyTimestamp() : System.currentTimeMillis());

    if (shouldAutoReadyUser(member)) {
      autoReadyUserFromReminder(readyCheck, userId, readyCheckId, jda);
      return;
    }

    readyCheck.getScheduledUsers().remove(userId);
    final TextChannel channel = guild.getTextChannelById(readyCheck.getChannelId());
    if (channel == null) return;

    deleteOldMessageAndSendReminder(readyCheck, readyCheckId, member, channel, jda);
  }

  private static boolean shouldAutoReadyUser(final Member member) {
    return member.getVoiceState() != null
        && member.getVoiceState().inAudioChannel()
        && !member.getVoiceState().isDeafened();
  }

  private static void autoReadyUserFromReminder(
      final ReadyCheckManager.ReadyCheck readyCheck,
      final String userId,
      final String readyCheckId,
      final JDA jda) {
    readyCheck.getScheduledUsers().remove(userId);
    readyCheck.getReadyUsers().add(userId);
    readyCheck.getPassedUsers().remove(userId);

    ReadyCheckManager.updateReadyCheckEmbed(readyCheckId, jda);

    if (ReadyCheckManager.checkIfAllReady(readyCheckId)) {
      ReadyCheckManager.notifyAllReady(readyCheckId, jda);
    }
  }

  private static void deleteOldMessageAndSendReminder(
      final ReadyCheckManager.ReadyCheck readyCheck,
      final String readyCheckId,
      final Member member,
      final TextChannel channel,
      final JDA jda) {
    if (readyCheck.getMessageId() != null) {
      final String oldMessageId = readyCheck.getMessageId();
      // Clear the message ID first so MessageDeleteListener doesn't wipe the ready check
      readyCheck.setMessageId(null);
      channel.retrieveMessageById(oldMessageId).queue(
          oldMessage -> {
            oldMessage.delete().queue(null, error -> {});
            sendUpdatedReadyCheckWithReminder(readyCheckId, member, jda);
          },
          error -> sendUpdatedReadyCheckWithReminder(readyCheckId, member, jda));
    } else {
      sendUpdatedReadyCheckWithReminder(readyCheckId, member, jda);
    }
  }

  private static void sendUpdatedReadyCheckWithReminder(
      final String readyCheckId, final Member member, final JDA jda) {
    final ReadyCheckManager.ReadyCheck readyCheck =
        ReadyCheckManager.getActiveReadyCheck(readyCheckId);
    if (readyCheck == null) return;

    final Guild guild = jda.getGuildById(readyCheck.getGuildId());
    final TextChannel channel = getChannelFromGuild(guild, readyCheck.getChannelId());
    if (channel == null) return;

    final String reminderHeader = "⏰ " + member.getAsMention() + " it's time to be ready!";

    final var embed = ReadyCheckEmbedBuilder.buildReadyCheckEmbed(
        readyCheck, jda, readyCheck.getDescription(), reminderHeader);
    final var mainButtons = createMainButtons(readyCheckId);
    final var saveButton = createSaveButton(readyCheckId);

    channel.sendMessageEmbeds(embed.build())
        .setComponents(ActionRow.of(mainButtons), ActionRow.of(saveButton))
        .queue(newMessage -> {
          if (!ReadyCheckManager.postedForLiveCheck(readyCheck, newMessage)) {
            return;
          }
          readyCheck.setMessageId(newMessage.getId());
          // Saved now, not on the next tick: a restart in between would fire the reminder twice.
          com.projects.readycheck.SupabasePersistence.saveActiveReadyCheck(readyCheck);
        }, error -> {
          // The old message is already gone: without the repost the check is a ghost nobody can
          // see or click, so end it quietly instead.
          logger.warn("ready check {}: reminder repost failed, cancelling it: {}", readyCheckId,
              error.getMessage());
          ReadyCheckManager.cancelReadyCheck(readyCheckId, jda);
          channel.sendMessage("⚠️ lost the ready check message - start a new one with `r`")
              .queue(null, e -> { });
        });
  }

  private static void ensureUserInTargets(final ReadyCheckManager.ReadyCheck readyCheck, final String userId) {
    readyCheck.getTargetUsers().add(userId);
  }

  /**
   * Someone who gave a time is left alone until it comes: "r in 30" typed while sitting in voice used
   * to be marked ready by the next one-minute tick. The reminder itself readies voice users.
   */
  static boolean isUserAlreadyProcessed(final ReadyCheckManager.ReadyCheck readyCheck, final String userId) {
    return readyCheck.getScheduledUsers().containsKey(userId) || readyCheck.getReadyUsers().contains(userId) || readyCheck.getPassedUsers().contains(userId) || readyCheck.getMaybeUsers().contains(userId);
  }

  private static boolean shouldAutoReadyUserInVoice(final Member member) {
    return member.getVoiceState() != null
        && member.getVoiceState().inAudioChannel()
        && !member.getVoiceState().isDeafened();
  }

  private static void autoReadyUserInVoice(final ReadyCheckManager.ReadyCheck readyCheck, final String userId) {
    if (!readyCheck.getMaybeUsers().contains(userId)) {
      readyCheck.getReadyUsers().add(userId);
    }
    if (readyCheck.getScheduledUsers().containsKey(userId)) {
      readyCheck.readyAtFired(System.currentTimeMillis());
    }
    cancelExistingScheduledUser(readyCheck, userId);
    readyCheck.getUserTimers().remove(userId);
  }

  private static Set<String> getAllUsers(final ReadyCheckManager.ReadyCheck readyCheck) {
    final Set<String> allUsers = new HashSet<>(readyCheck.getTargetUsers());
    allUsers.add(readyCheck.getInitiatorId());
    return allUsers;
  }

  private static TextChannel getChannelFromGuild(final Guild guild, final String channelId) {
    return guild != null ? guild.getTextChannelById(channelId) : null;
  }

  private static java.util.List<net.dv8tion.jda.api.interactions.components.buttons.Button> createMainButtons(final String readyCheckId) {
    return java.util.List.of(
        net.dv8tion.jda.api.interactions.components.buttons.Button.success("toggle_ready_" + readyCheckId, "Toggle Ready"),
        net.dv8tion.jda.api.interactions.components.buttons.Button.primary("ready_at_" + readyCheckId, "Ready At..."),
        net.dv8tion.jda.api.interactions.components.buttons.Button.secondary("maybe_" + readyCheckId, "Maybe"),
        net.dv8tion.jda.api.interactions.components.buttons.Button.danger("pass_" + readyCheckId, "Pass"));
  }

  private static java.util.List<net.dv8tion.jda.api.interactions.components.buttons.Button> createSaveButton(final String readyCheckId) {
    return java.util.List.of(net.dv8tion.jda.api.interactions.components.buttons.Button.secondary("save_ready_" + readyCheckId, "💾"));
  }
}