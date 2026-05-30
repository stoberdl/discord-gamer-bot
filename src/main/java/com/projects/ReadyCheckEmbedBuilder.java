package com.projects;

import java.awt.Color;
import java.time.Instant;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;

public class ReadyCheckEmbedBuilder {

  private static final Random random = new Random();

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
      if (ReadyCheckManager.isSpecialMode()) {
        status = "💀 t̴̰̅ḣ̵̰ḛ̶̈ ̶̰̈r̵̰̈ḭ̸̈ṫ̶̰ṵ̵̇ä̶̰l̵̰̇ ̶̰̈ḭ̸̈ṡ̵̱̊ ̶̰̈c̵̰̈ö̶̰m̵̱̊p̸̰̈l̶̰̈ḛ̵̈ṫ̶̰ḛ̵̈";
        color = Color.decode("#800080");
      } else {
        status = "🎉 Everyone is ready!";
        color = Color.GREEN;
      }
    } else {
      int readyCount = getReadyCount(readyCheck);
      int totalCount = getNonPassedCount(readyCheck);

      if (ReadyCheckManager.isSpecialMode()) {
        status = String.format("⚰️ %d/%d R", readyCount, totalCount);
        color = Color.decode("#301934");
      } else {
        status = String.format("⏳ %d/%d ready", readyCount, totalCount);
        color = readyCheck.getStyle().color;
      }
    }

    final String mentions = createMentions(readyCheck, jda, readyCheck.getId());
    final String mentionLine = (mentions != null && !mentions.isEmpty()) ? mentions + "\n\n" : "";

    final String fullDescription = (headerLine != null && !headerLine.isEmpty()
        ? headerLine + "\n\n" : "")
        + mentionLine + description + "\n\n" + buildMemberList(readyCheck, jda);

    EmbedBuilder embedBuilder = new EmbedBuilder()
        .setTitle(readyCheck.getStyle().title)
        .setDescription(fullDescription)
        .setColor(color)
        .setTimestamp(Instant.now());

    if (readyCheck.isRecovered()) {
      embedBuilder.setFooter("♻️");
    }

    return embedBuilder;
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
    return member != null ? member.getEffectiveName() : "Unknown User";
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
    if (ReadyCheckManager.isSpecialMode()) {
      return readyCheck.getStyle().passedEmoji + " ~~" + displayName + "~~ (escaped the void)";
    }
    return readyCheck.getStyle().passedEmoji + " ~~" + displayName + "~~";
  }

  private static String buildReadyStatus(
      ReadyCheckManager.ReadyCheck readyCheck, String userId, String displayName) {
    if (hasTimer(readyCheck, userId)) {
      return buildReadyWithTimerStatus(readyCheck, userId, displayName);
    }

    if (ReadyCheckManager.isSpecialMode()) {
      return readyCheck.getStyle().readyEmoji + " " + displayName + " (R)";
    }
    return readyCheck.getStyle().readyEmoji + " " + displayName;
  }

  private static boolean hasTimer(ReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getUserTimers().containsKey(userId);
  }

  private static String buildReadyWithTimerStatus(
      ReadyCheckManager.ReadyCheck readyCheck, String userId, String displayName) {
    Integer timerMinutes = readyCheck.getUserTimers().get(userId);
    
    if (ReadyCheckManager.isSpecialMode()) {
      return readyCheck.getStyle().readyEmoji + " " + displayName + "[text kept private]" + timerMinutes + "min)";
    }
    return readyCheck.getStyle().readyEmoji + " " + displayName + " (auto-unready in " + timerMinutes + "min)";
  }

  private static String buildMaybeStatus(ReadyCheckManager.ReadyCheck readyCheck, String displayName) {
    if (ReadyCheckManager.isSpecialMode()) {
      return getRandomDirtyMaybeStatus(displayName);
    }
    return "🤷 " + displayName;
  }

  private static String buildScheduledStatus(
      ReadyCheckManager.ReadyCheck readyCheck, String userId, String displayName) {
    ReadyCheckManager.ScheduledUser scheduledUser = readyCheck.getScheduledUsers().get(userId);
    long readyTimeMs = scheduledUser.readyTimestamp();
    long minutesLeft = calculateMinutesLeft(readyTimeMs);

    if (minutesLeft <= 0) {
      if (ReadyCheckManager.isSpecialMode()) {
        return readyCheck.getStyle().scheduledEmoji + " " + displayName + " (the time has come!)";
      }
      return readyCheck.getStyle().scheduledEmoji + " " + displayName + " (ready now!)";
    }

    String timeDisplay = formatScheduledTime(readyTimeMs, minutesLeft);
    String timePrefix = minutesLeft >= 60 ? "summoning " : (ReadyCheckManager.isSpecialMode() ? "cursed for " : "ready in ");
    
    if (ReadyCheckManager.isSpecialMode()) {
      return readyCheck.getStyle().scheduledEmoji + " " + displayName + " (" + timePrefix + timeDisplay + ")";
    }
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
      return ReadyCheckManager.isSpecialMode() ? "now!" : "ready now!";
    }
  }

  private static String buildNotReadyStatus(ReadyCheckManager.ReadyCheck readyCheck, String displayName) {
    if (ReadyCheckManager.isSpecialMode()) {
      return readyCheck.getStyle().notReadyEmoji + " " + displayName + "[text kept private]";
    }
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

  private static int getNonPassedCount(ReadyCheckManager.ReadyCheck readyCheck) {
    Set<String> allUsers = getAllUsers(readyCheck);
    return (int) allUsers.stream()
        .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
        .count();
  }

  private static boolean allNonPassedReady(ReadyCheckManager.ReadyCheck readyCheck) {
    Set<String> allUsers = getAllUsers(readyCheck);
    return allUsers.stream()
        .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
        .allMatch(userId -> readyCheck.getReadyUsers().contains(userId) || readyCheck.getMaybeUsers().contains(userId));
  }

  public static String createMentions(
      ReadyCheckManager.ReadyCheck readyCheck, JDA jda, String readyCheckId) {
    // Always mention all non-ready, non-scheduled users
    Set<String> allUsers = getAllUsers(readyCheck);
    Guild guild = jda.getGuildById(readyCheck.getGuildId());
    if (guild == null) return "";

    return allUsers.stream()
        .filter(userId -> !readyCheck.getReadyUsers().contains(userId))
        .filter(userId -> !readyCheck.getMaybeUsers().contains(userId))
        .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
        .filter(userId -> !readyCheck.getScheduledUsers().containsKey(userId))
        .map(userId -> {
          Member member = guild.getMemberById(userId);
          return member != null ? member.getAsMention() : null;
        })
        .filter(Objects::nonNull)
        .collect(Collectors.joining(" "));
  }

  private static String getRandomDirtyMaybeStatus(String displayName) {
    final String[] dirtyStatusTexts = {
      "🤷 " + displayName + " (b̶e̶i̶n̶g̶ ̶a̶ ̶t̶e̶a̶s̶e̶)",
      "🍆 " + displayName + " (h̶a̶r̶d̶ ̶t̶o̶ ̶g̶e̶t̶ ̶u̶p̶)",
      "💦 " + displayName + " (g̶e̶t̶t̶i̶n̶g̶ ̶w̶e̶t̶)",
      "😈 " + displayName + " (f̶u̶c̶k̶i̶n̶g̶ ̶a̶r̶o̶u̶n̶d̶)",
      "🫧 " + displayName + " (j̶u̶s̶t̶ ̶t̶h̶e̶ ̶t̶i̶p̶)",
      "🍑 " + displayName + " (p̶l̶a̶y̶i̶n̶g̶ ̶h̶a̶r̶d̶ ̶t̶o̶ ̶g̶e̶t̶)",
      "🥵 " + displayName + " (h̶o̶t̶ ̶a̶n̶d̶ ̶b̶o̶t̶h̶e̶r̶e̶d̶)",
      "😈🍆 " + displayName + " (e̶d̶g̶i̶n̶g̶)",
      "🍑💦 " + displayName + " (c̶o̶c̶k̶ ̶t̶e̶a̶s̶i̶n̶g̶)",
      "🫧🍆 " + displayName + " (s̶l̶i̶p̶p̶e̶r̶y̶ ̶w̶h̶e̶n̶ ̶w̶e̶t̶)",
      "🥵💦 " + displayName + " (t̶h̶r̶o̶b̶b̶i̶n̶g̶ ̶w̶i̶t̶h̶ ̶a̶n̶t̶i̶c̶i̶p̶a̶t̶i̶o̶n̶)",
      "🍆🫧 " + displayName + " (l̶u̶b̶e̶d̶ ̶u̶p̶ ̶a̶n̶d̶ ̶r̶e̶a̶d̶y̶?̶)"
    };
    return dirtyStatusTexts[random.nextInt(dirtyStatusTexts.length)];
  }
}