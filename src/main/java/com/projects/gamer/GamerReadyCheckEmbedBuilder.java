package com.projects.gamer;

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

public class GamerReadyCheckEmbedBuilder {

  private static final Random random = new Random();

  private GamerReadyCheckEmbedBuilder() {}

  public static EmbedBuilder buildReadyCheckEmbed(
      GamerReadyCheckManager.ReadyCheck readyCheck, JDA jda, String description) {
    String status;
    Color color;

    if (allNonPassedReady(readyCheck)) {
      if (GamerReadyCheckManager.isSpecialMode()) {
        status = "💀 t̴̰̅ḣ̵̰ḛ̶̈ ̶̰̈r̵̰̈ḭ̸̈ṫ̶̰ṵ̵̇ä̶̰l̵̰̇ ̶̰̈ḭ̸̈ṡ̵̱̊ ̶̰̈c̵̰̈ö̶̰m̵̱̊p̸̰̈l̶̰̈ḛ̵̈ṫ̶̰ḛ̵̈";
        color = Color.decode("#800080");
      } else {
        status = "🎉 Everyone is ready!";
        color = Color.GREEN;
      }
    } else {
      int readyCount = getReadyCount(readyCheck);
      int totalCount = getNonPassedCount(readyCheck);
      
      if (GamerReadyCheckManager.isSpecialMode()) {
        status = String.format("⚰️ %d/%d R", readyCount, totalCount);
        color = Color.decode("#301934");
      } else {
        status = String.format("⏳ %d/%d ready", readyCount, totalCount);
      }
      color = readyCheck.getStyle().color;
    }

    EmbedBuilder embedBuilder = new EmbedBuilder()
        .setTitle(readyCheck.getStyle().title)
        .setDescription(description + "\n\n" + buildMemberList(readyCheck, jda))
        .setColor(color)
        .setTimestamp(Instant.now());

    if (readyCheck.isRecovered()) {
      embedBuilder.setFooter("♻️");
    }

    return embedBuilder;
  }

  private static String buildMemberList(GamerReadyCheckManager.ReadyCheck readyCheck, JDA jda) {
    Set<String> allUsers = getAllUsers(readyCheck);
    return allUsers.stream()
        .map(userId -> buildMemberStatus(readyCheck, userId, jda))
        .collect(Collectors.joining("\n"));
  }

  private static String buildMemberStatus(
      GamerReadyCheckManager.ReadyCheck readyCheck, String userId, JDA jda) {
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
      GamerReadyCheckManager.ReadyCheck readyCheck, String userId, JDA jda) {
    Guild guild = jda.getGuildById(readyCheck.getGuildId());
    Member member = guild != null ? guild.getMemberById(userId) : null;
    return member != null ? member.getEffectiveName() : "Unknown User";
  }

  private static boolean isUserPassed(GamerReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getPassedUsers().contains(userId);
  }

  private static boolean isUserReady(GamerReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getReadyUsers().contains(userId);
  }

  private static boolean isUserScheduled(GamerReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getScheduledUsers().containsKey(userId);
  }

  private static boolean isUserMaybe(GamerReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getMaybeUsers().contains(userId);
  }

  private static String buildPassedStatus(GamerReadyCheckManager.ReadyCheck readyCheck, String displayName) {
    if (GamerReadyCheckManager.isSpecialMode()) {
      return readyCheck.getStyle().passedEmoji + " ~~" + displayName + "~~ (escaped the void)";
    }
    return readyCheck.getStyle().passedEmoji + " ~~" + displayName + "~~";
  }

  private static String buildReadyStatus(
      GamerReadyCheckManager.ReadyCheck readyCheck, String userId, String displayName) {
    if (hasTimer(readyCheck, userId)) {
      return buildReadyWithTimerStatus(readyCheck, userId, displayName);
    }

    if (GamerReadyCheckManager.isSpecialMode()) {
      return readyCheck.getStyle().readyEmoji + " " + displayName + " (R)";
    }
    return readyCheck.getStyle().readyEmoji + " " + displayName;
  }

  private static boolean hasTimer(GamerReadyCheckManager.ReadyCheck readyCheck, String userId) {
    return readyCheck.getUserTimers().containsKey(userId);
  }

  private static String buildReadyWithTimerStatus(
      GamerReadyCheckManager.ReadyCheck readyCheck, String userId, String displayName) {
    Integer timerMinutes = readyCheck.getUserTimers().get(userId);
    
    if (GamerReadyCheckManager.isSpecialMode()) {
      return readyCheck.getStyle().readyEmoji + " " + displayName + "[text kept private]" + timerMinutes + "min)";
    }
    return readyCheck.getStyle().readyEmoji + " " + displayName + " (auto-unready in " + timerMinutes + "min)";
  }

  private static String buildMaybeStatus(GamerReadyCheckManager.ReadyCheck readyCheck, String displayName) {
    if (GamerReadyCheckManager.isSpecialMode()) {
      return getRandomDirtyMaybeStatus(displayName);
    }
    return "🤷 " + displayName;
  }

  private static String buildScheduledStatus(
      GamerReadyCheckManager.ReadyCheck readyCheck, String userId, String displayName) {
    GamerReadyCheckManager.ScheduledUser scheduledUser = readyCheck.getScheduledUsers().get(userId);
    long readyTimeMs = scheduledUser.readyTimestamp();
    long minutesLeft = calculateMinutesLeft(readyTimeMs);

    if (minutesLeft <= 0) {
      if (GamerReadyCheckManager.isSpecialMode()) {
        return readyCheck.getStyle().scheduledEmoji + " " + displayName + " (the time has come!)";
      }
      return readyCheck.getStyle().scheduledEmoji + " " + displayName + " (ready now!)";
    }

    String timeDisplay = formatScheduledTime(readyTimeMs, minutesLeft);
    String timePrefix = minutesLeft >= 60 ? "summoning " : (GamerReadyCheckManager.isSpecialMode() ? "cursed for " : "ready in ");
    
    if (GamerReadyCheckManager.isSpecialMode()) {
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
      return GamerReadyCheckManager.isSpecialMode() ? "now!" : "ready now!";
    }
  }

  private static String buildNotReadyStatus(GamerReadyCheckManager.ReadyCheck readyCheck, String displayName) {
    if (GamerReadyCheckManager.isSpecialMode()) {
      return readyCheck.getStyle().notReadyEmoji + " " + displayName + "[text kept private]";
    }
    return readyCheck.getStyle().notReadyEmoji + " " + displayName;
  }

  private static Set<String> getAllUsers(GamerReadyCheckManager.ReadyCheck readyCheck) {
    Set<String> allUsers = new java.util.HashSet<>(readyCheck.getTargetUsers());
    allUsers.add(readyCheck.getInitiatorId());
    return allUsers;
  }

  private static int getReadyCount(GamerReadyCheckManager.ReadyCheck readyCheck) {
    Set<String> allUsers = getAllUsers(readyCheck);
    return (int) allUsers.stream()
        .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
        .filter(userId -> readyCheck.getReadyUsers().contains(userId) || readyCheck.getMaybeUsers().contains(userId))
        .count();
  }

  private static int getNonPassedCount(GamerReadyCheckManager.ReadyCheck readyCheck) {
    Set<String> allUsers = getAllUsers(readyCheck);
    return (int) allUsers.stream()
        .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
        .count();
  }

  private static boolean allNonPassedReady(GamerReadyCheckManager.ReadyCheck readyCheck) {
    Set<String> allUsers = getAllUsers(readyCheck);
    return allUsers.stream()
        .filter(userId -> !readyCheck.getPassedUsers().contains(userId))
        .allMatch(userId -> readyCheck.getReadyUsers().contains(userId) || readyCheck.getMaybeUsers().contains(userId));
  }

  public static String createMentions(
      GamerReadyCheckManager.ReadyCheck readyCheck, JDA jda, String readyCheckId) {
    boolean mentionPeople = GamerReadyCheckManager.getMentionPreference(readyCheckId);
    if (!mentionPeople) {
      return "";
    }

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