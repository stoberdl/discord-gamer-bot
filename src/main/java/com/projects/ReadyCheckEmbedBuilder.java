package com.projects;

import java.awt.Color;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;

public class ReadyCheckEmbedBuilder {

  private ReadyCheckEmbedBuilder() {}

  public static EmbedBuilder buildReadyCheckEmbed(
      ReadyCheckManager.ReadyCheck readyCheck, JDA jda, String description) {
    return buildReadyCheckEmbed(readyCheck, jda, description, null);
  }

  public static EmbedBuilder buildReadyCheckEmbed(
      ReadyCheckManager.ReadyCheck readyCheck, JDA jda, String description, String headerLine) {
    String status;
    Color color;

    if (allNonPassedReady(readyCheck)) {
      status = "🎉 Everyone is ready!";
      color = Color.GREEN;
    } else {
      int readyCount = getReadyCount(readyCheck);
      int totalCount = getAllUsers(readyCheck).size(); // passers count, they block completion
      status = String.format("⏳ %d/%d ready", readyCount, totalCount);
      color = readyCheck.getStyle().color;
    }

    final String mentions = createMentions(readyCheck, jda, readyCheck.getId());
    final String mentionLine = (mentions != null && !mentions.isEmpty()) ? mentions + "\n\n" : "";

    final String fullDescription = (headerLine != null && !headerLine.isEmpty()
        ? headerLine + "\n\n" : "")
        + mentionLine + description + "\n\n" + buildMemberList(readyCheck, jda);

    final String themedTitle = com.projects.readycheck.GrindTheme.titleFor(
        jda.getGuildById(readyCheck.getGuildId()), readyCheck.getChannelId());

    EmbedBuilder embedBuilder = new EmbedBuilder()
        .setTitle(themedTitle != null ? themedTitle : readyCheck.getStyle().title)
        .setDescription(capDescription(fullDescription))
        .setColor(color)
        .setTimestamp(Instant.now());

    if (readyCheck.isRecovered()) {
      embedBuilder.setFooter("♻️");
    }

    return embedBuilder;
  }

  /**
   * Builds the terminal "Cancelled Ready Check" embed shown when a check ends without hitting
   * 100% ready (timeout/cancel). It replaces the live embed in place, so it deliberately shows
   * the final roster snapshot but drops the "x/y ready" status line and uses a neutral gray.
   */
  public static EmbedBuilder buildCancelledEmbed(
      ReadyCheckManager.ReadyCheck readyCheck, JDA jda) {
    final String description = readyCheck.getDescription() != null ? readyCheck.getDescription() : "";
    final String fullDescription = description + "\n\n" + buildMemberList(readyCheck, jda);

    return new EmbedBuilder()
        .setTitle("🚫 Cancelled Ready Check")
        .setDescription(capDescription(fullDescription))
        .setColor(Color.GRAY)
        .setTimestamp(Instant.now());
  }

  private static String buildMemberList(ReadyCheckManager.ReadyCheck readyCheck, JDA jda) {
    Set<String> allUsers = getAllUsers(readyCheck);
    return allUsers.stream()
        .map(userId -> buildMemberStatus(readyCheck, userId, jda))
        .collect(Collectors.joining("\n"));
  }

  private static String buildMemberStatus(
      ReadyCheckManager.ReadyCheck readyCheck, String userId, JDA jda) {
    String displayName = getDisplayName(readyCheck, userId, jda);

    if (isUserPassed(readyCheck, userId)) {
      return buildPassedStatus(readyCheck, displayName);
    }

    if (isUserReady(readyCheck, userId)) {
      return buildReadyStatus(readyCheck, userId, displayName);
    }

    if (isUserMaybe(readyCheck, userId)) {
      return buildMaybeStatus(readyCheck, displayName);
    }

    if (isUserScheduled(readyCheck, userId)) {
      return buildScheduledStatus(readyCheck, userId, displayName);
    }

    return buildNotReadyStatus(readyCheck, displayName);
  }

  private static String getDisplayName(
      ReadyCheckManager.ReadyCheck readyCheck, String userId, JDA jda) {
    Guild guild = jda.getGuildById(readyCheck.getGuildId());
    Member member = guild != null ? guild.getMemberById(userId) : null;
    String name = member != null ? member.getEffectiveName() : "Unknown User";

    String emoji = com.projects.readycheck.GrindTheme.emojiFor(
        guild, readyCheck.getChannelId(), userId);
    return emoji.isEmpty() ? name : name + " " + emoji;
  }

  private static boolean isUserPassed(ReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getPassedUsers().contains(userId);
  }

  private static boolean isUserReady(ReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getReadyUsers().contains(userId);
  }

  private static boolean isUserScheduled(ReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getScheduledUsers().containsKey(userId);
  }

  private static boolean isUserMaybe(ReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getMaybeUsers().contains(userId);
  }

  private static String buildPassedStatus(ReadyCheckManager.ReadyCheck readyCheck, String displayName) {
    return readyCheck.getStyle().passedEmoji + " ~~" + displayName + "~~";
  }

  private static String buildReadyStatus(
      ReadyCheckManager.ReadyCheck readyCheck, String userId, String displayName) {
    if (hasTimer(readyCheck, userId)) {
      return buildReadyWithTimerStatus(readyCheck, userId, displayName);
    }

    return readyCheck.getStyle().readyEmoji + " " + displayName;
  }

  private static boolean hasTimer(ReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getUserTimers().containsKey(userId);
  }

  private static String buildReadyWithTimerStatus(
      ReadyCheckManager.ReadyCheck readyCheck, String userId, String displayName) {
    Integer timerMinutes = readyCheck.getUserTimers().get(userId);
    return readyCheck.getStyle().readyEmoji + " " + displayName + " (auto-unready in " + timerMinutes + "min)";
  }

  private static String buildMaybeStatus(ReadyCheckManager.ReadyCheck readyCheck, String displayName) {
    return "🤷 " + displayName;
  }

  private static String buildScheduledStatus(
      ReadyCheckManager.ReadyCheck readyCheck, String userId, String displayName) {
    ReadyCheckManager.ScheduledUser scheduledUser = readyCheck.getScheduledUsers().get(userId);
    long readyTimeMs = scheduledUser.readyTimestamp();
    long minutesLeft = calculateMinutesLeft(readyTimeMs);

    if (minutesLeft <= 0) {
      return readyCheck.getStyle().scheduledEmoji + " " + displayName + " (ready now!)";
    }

    String timeDisplay = formatScheduledTime(readyTimeMs, minutesLeft);
    String timePrefix = minutesLeft >= 60 ? "summoning " : "ready in ";
    return readyCheck.getStyle().scheduledEmoji + " " + displayName + " (" + timePrefix + timeDisplay + ")";
  }

  private static long calculateMinutesLeft(long readyTimeMs) {
    long currentTimeMs = System.currentTimeMillis();
    return Math.max(0, (readyTimeMs - currentTimeMs) / 60000);
  }

  private static String formatScheduledTime(long timestampMs, long minutesLeft) {
    if (minutesLeft >= 60) {
      long discordTimestamp = timestampMs / 1000;
      return "<t:" + discordTimestamp + ":t>";
    } else if (minutesLeft >= 1) {
      return minutesLeft + "min";
    } else {
      return "ready now!";
    }
  }

  private static String buildNotReadyStatus(ReadyCheckManager.ReadyCheck readyCheck, String displayName) {
    return readyCheck.getStyle().notReadyEmoji + " " + displayName;
  }

  private static Set<String> getAllUsers(ReadyCheckManager.ReadyCheck readyCheck) {
    Set<String> allUsers = new java.util.HashSet<>(readyCheck.getTargetUsers());
    allUsers.add(readyCheck.getInitiatorId());
    return allUsers;
  }

  private static int getReadyCount(ReadyCheckManager.ReadyCheck readyCheck) {
    Set<String> allUsers = getAllUsers(readyCheck);
    return (int) allUsers.stream()
        .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
        .filter(userId -> readyCheck.getReadyUsers().contains(userId) || readyCheck.getMaybeUsers().contains(userId))
        .count();
  }

  private static boolean allNonPassedReady(ReadyCheckManager.ReadyCheck readyCheck) {
    Set<String> allUsers = getAllUsers(readyCheck);
    return allUsers.stream()
        .allMatch(userId -> readyCheck.getReadyUsers().contains(userId) || readyCheck.getMaybeUsers().contains(userId));
  }

  public static String createMentions(
      ReadyCheckManager.ReadyCheck readyCheck, JDA jda, String readyCheckId) {
    // Always mention all non-ready, non-scheduled users
    Set<String> allUsers = getAllUsers(readyCheck);
    Guild guild = jda.getGuildById(readyCheck.getGuildId());
    if (guild == null) return "";

    return capMentions(allUsers.stream()
        .filter(userId -> !readyCheck.getReadyUsers().contains(userId))
        .filter(userId -> !readyCheck.getMaybeUsers().contains(userId))
        .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
        .filter(userId -> !readyCheck.getScheduledUsers().containsKey(userId))
        .map(userId -> {
          Member member = guild.getMemberById(userId);
          return member != null ? member.getAsMention() : null;
        })
        .filter(Objects::nonNull)
        .collect(Collectors.joining(" ")));
  }

  /** Discord caps message content at 2000 chars; a big role check's mentions went past it. */
  static final int MAX_MENTIONS = 1900;
  /** Embed descriptions are capped at 4096. */
  static final int MAX_DESCRIPTION = 4000;

  /** Space-separated mentions cut to fit one message, with "+N more". */
  public static String capMentions(final String mentions) {
    if (mentions == null || mentions.length() <= MAX_MENTIONS) {
      return mentions;
    }
    final String[] parts = mentions.split(" ");
    final StringBuilder sb = new StringBuilder();
    int used = 0;
    for (final String p : parts) {
      if (sb.length() + p.length() + 1 > MAX_MENTIONS - 12) {
        break;
      }
      if (sb.length() > 0) {
        sb.append(' ');
      }
      sb.append(p);
      used++;
    }
    return sb + " +" + (parts.length - used) + " more";
  }

  /** An embed description cut at a line break to stay under Discord's limit. */
  public static String capDescription(final String text) {
    if (text == null || text.length() <= MAX_DESCRIPTION) {
      return text;
    }
    final int cut = text.lastIndexOf('\n', MAX_DESCRIPTION - 20);
    return text.substring(0, cut > 0 ? cut : MAX_DESCRIPTION - 20) + "\n…and more";
  }
}