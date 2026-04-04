package com.projects.gamer.listeners;

import com.projects.gamer.GamerReadyCheckManager;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class GamerMessageListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(GamerMessageListener.class);
  private static final Random random = new Random();
  private static final Pattern R_PATTERN = Pattern.compile("^[rR](?:\\s+(in|at)\\s+([\\w:.,\\s]{1,50}))?$");

  private static final List<String> NORMAL_RESPONSES = Arrays.asList(
          "oh great, another ping",
          "yes?",
          "im literally right here",
          "stop pinging me bro",
          "sigh... what",
          "look behind you",
          "y̴̰̅o̶̺͝ṵ̵̈ ̶̰̇ẖ̵̊ä̸̰v̶̰̈ḛ̵̈ ̶̰̈ṡ̵̰ṵ̶̈m̵̰̈m̶̰̈ȯ̵̰n̶̰̈ḛ̵̈d̶̰̈ ̵̰̇m̶̰̈ḛ̵̈",
          "̷̰̅i̶̺͝ ̵̰̈ṡ̶̰e̵̱̊ḛ̸̈ ̶̰̈ÿ̵̰ö̶̰ṵ̵̇",
          "ಠ_ಠ disapproval act1vated"
  );

  private static final List<String> SPECIAL_RESPONSES = Arrays.asList(
          "[text kept private]",
          "I'm watching you sleep",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "I collect teeth",
          "I'm under your bed!",
          "hardstuck bronze mental",
          "uninstall life",
          "1v1 me irl scrub",
          "skill issue + ratio",
          "you're the reason I dodge",
          "diff gap too wide",
          "ff15 this existence",
          "report for griefing reality",
          "idk",
          "ARAM",
          "cs?",
          "⎛⎝ ≽ > ⩊ < ≼ ⎠⎞",
          "(っ´ཀ`)っ Ɑ͞ ̶͞ ̶͞ ̶͞ لں͞",
          "☆.𓋼𓍊 𓆏 𓍊𓋼𓍊.☆",
          "εつ▄█▀█●",
          "𓀐𓂸",
          "AMUMU!",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "(\uD83D\uDC41ˋ_ˊ\uD83D\uDC41)",
          "ur lacking r1zz fr fr",
          "no b1tches? 📱",
          "skill issue + L + rat1o",
          "imagine being th1s bad 💀",
          "[text kept private]",
          "hardstuck 1r0n with s1lv3r m3nt4l",
          "diff gap t00 wide unwinnable",
          "◉‿◉ watch1ng you",
          "(╯°□°）╯︵ ┻━┻",
          "( ͡° ͜ʖ ͡°) alway5 watching",
          "━╤デ╦︻(▀̿̿Ĺ̯̿̿▀̿ ̿)",
          "bussin fr n0 cap on god",
          "thats su5 af ngl",
          "caught y0u in 4k 📸",
          "ratio + you fell off",
          "built like a toothpick",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "🤖✍️📃 😁->☠️",
          "lulu sooooooo uuuuuggghhhhhhhheeeeeeeeeeee",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "https://discord.com/channels/1094411354112000065/1094773741977600063/1174861460275200066",
          "https://discord.com/channels/1094411354112000065/1094773741977600063/1188632199168000067"
  );

  @Override
  public void onMessageReceived(final MessageReceivedEvent event) {
    if (event.getAuthor().isBot() || !event.isFromGuild()) {
      return;
    }

    final String messageContent = event.getMessage().getContentRaw().trim();

    if (event.getMessage().getMentions().isMentioned(event.getJDA().getSelfUser())) {
      handleBotMention(event);
      return;
    }

    if (messageContent.length() > 100) {
      return;
    }

    final Matcher matcher = R_PATTERN.matcher(messageContent);
    if (matcher.matches()) {
      final String timeType = matcher.group(1);
      final String timeValue = matcher.group(2);
      handleRMessage(event, timeType, timeValue);
    }
  }

  private void handleBotMention(final MessageReceivedEvent event) {
    boolean isSpecialMode = GamerReadyCheckManager.isSpecialMode();
    String response;

    if (!isSpecialMode && random.nextInt(100) < 35) {
      GamerReadyCheckManager.setSpecialMode(true);
      final String specialResponse = SPECIAL_RESPONSES.get(random.nextInt(SPECIAL_RESPONSES.size()));
      response = "[text kept private]" + specialResponse;
    } else {
      final List<String> responses = isSpecialMode ? SPECIAL_RESPONSES : NORMAL_RESPONSES;
      response = responses.get(random.nextInt(responses.size()));
    }

    event.getChannel().sendMessage(response).queue();
  }

  private void handleRMessage(
          final MessageReceivedEvent event, final String timeType, final String timeValue) {
    final String guildId = event.getGuild().getId();
    final String channelId = event.getChannel().getId();
    final Member initiator = event.getMember();
    if (initiator == null) {
      logger.warn("Initiator member is null for guild: {}", guildId);
      return;
    }

    final String userId = initiator.getId();
    String existingCheckId = GamerReadyCheckManager.findActiveReadyCheckForUser(guildId, userId);

    if (existingCheckId != null) {
      handleExistingReadyCheck(existingCheckId, userId, timeType, timeValue, event);
      return;
    }

    existingCheckId = GamerReadyCheckManager.findActiveReadyCheckInChannel(guildId, channelId);
    if (existingCheckId != null) {
      GamerReadyCheckManager.ensureUserInReadyCheck(existingCheckId, userId);
      handleExistingReadyCheck(existingCheckId, userId, timeType, timeValue, event);
      return;
    }

    final List<GamerReadyCheckManager.SavedReadyCheck> savedChecks =
            GamerReadyCheckManager.getSavedReadyChecks(guildId);

    if (savedChecks.isEmpty()) {
      createDefaultReadyCheck(event, initiator, timeType, timeValue);
      return;
    }

    final GamerReadyCheckManager.SavedReadyCheck lastSavedCheck = savedChecks.get(savedChecks.size() - 1);
    startReadyCheckFromSaved(event, lastSavedCheck, initiator, timeType, timeValue);
  }

  private void createDefaultReadyCheck(
          final MessageReceivedEvent event,
          final Member initiator,
          final String timeType,
          final String timeValue) {
    event.getChannel().sendMessage("No saved configurations found. Please use `/ready` to create a ready check first.").queue();
  }

  private void handleExistingReadyCheck(
          final String readyCheckId,
          final String userId,
          final String timeType,
          final String timeValue,
          final MessageReceivedEvent event) {
    try {
      if (timeType == null) {
        GamerReadyCheckManager.markUserReady(readyCheckId, userId);
      } else if ("in".equals(timeType) && timeValue != null) {
        GamerReadyCheckManager.scheduleReadyAt(readyCheckId, timeValue.trim(), userId, event.getJDA());
      } else if ("at".equals(timeType) && timeValue != null) {
        GamerReadyCheckManager.scheduleReadyAtSmart(readyCheckId, timeValue.trim(), userId, event.getJDA());
      }

      GamerReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());

      if (GamerReadyCheckManager.checkIfAllReady(readyCheckId)) {
        GamerReadyCheckManager.notifyAllReady(readyCheckId, event.getJDA());
      }
    } catch (final Exception e) {
      logger.debug("Failed to parse time input '{}' for user {}: {}", timeValue, userId, e.getMessage());
    }
  }

  private void startReadyCheckFromSaved(
          final MessageReceivedEvent event,
          final GamerReadyCheckManager.SavedReadyCheck savedCheck,
          final Member initiator,
          final String timeType,
          final String timeValue) {
    if (savedCheck.isUserBased()) {
      handleUserBasedSavedCheck(event, savedCheck, initiator, timeType, timeValue);
    } else {
      handleRoleBasedSavedCheck(event, savedCheck, initiator, timeType, timeValue);
    }
  }

  private void handleUserBasedSavedCheck(
          final MessageReceivedEvent event,
          final GamerReadyCheckManager.SavedReadyCheck savedCheck,
          final Member initiator,
          final String timeType,
          final String timeValue) {
    final List<Member> targetMembers =
            getValidMembersFromIds(event, savedCheck.getUserIds(), initiator.getId());

    if (targetMembers.isEmpty()) {
      return;
    }

    final String readyCheckId =
            GamerReadyCheckManager.createUserReadyCheck(
                    event.getGuild().getId(), event.getChannel().getId(), initiator.getId(), targetMembers);

    handleInitiatorReadyStatus(readyCheckId, initiator.getId(), timeType, timeValue, event);

    final String description = buildDescription(initiator, targetMembers);
    GamerReadyCheckManager.sendReadyCheck(
            readyCheckId, event.getChannel().asTextChannel(), targetMembers, initiator, description);
  }

  private void handleRoleBasedSavedCheck(
          final MessageReceivedEvent event,
          final GamerReadyCheckManager.SavedReadyCheck savedCheck,
          final Member initiator,
          final String timeType,
          final String timeValue) {
    final var targetRole = event.getGuild().getRoleById(savedCheck.getRoleId());
    if (targetRole == null) {
      return;
    }

    final List<Member> targetMembers =
            event.getGuild().getMembersWithRoles(targetRole).stream()
                    .filter(member -> !member.equals(initiator))
                    .toList();

    if (targetMembers.isEmpty()) {
      return;
    }

    final String readyCheckId =
            GamerReadyCheckManager.createReadyCheck(
                    event.getGuild().getId(), event.getChannel().getId(), initiator.getId(), targetRole.getId(), targetMembers);

    handleInitiatorReadyStatus(readyCheckId, initiator.getId(), timeType, timeValue, event);

    final String description = buildDescription(initiator, targetMembers);
    GamerReadyCheckManager.sendReadyCheck(
            readyCheckId, event.getChannel().asTextChannel(), targetMembers, initiator, description);
  }

  private void handleInitiatorReadyStatus(
          final String readyCheckId,
          final String userId,
          final String timeType,
          final String timeValue,
          final MessageReceivedEvent event) {
    try {
      if (timeType == null) {
        GamerReadyCheckManager.markUserReady(readyCheckId, userId);
      } else if ("in".equals(timeType) && timeValue != null) {
        GamerReadyCheckManager.scheduleReadyAt(readyCheckId, timeValue.trim(), userId, event.getJDA());
      } else if ("at".equals(timeType) && timeValue != null) {
        GamerReadyCheckManager.scheduleReadyAtSmart(readyCheckId, timeValue.trim(), userId, event.getJDA());
      }
    } catch (final Exception e) {
      logger.debug("[text kept private]", e.getMessage());
      GamerReadyCheckManager.markUserReady(readyCheckId, userId);
    }
  }

  private List<Member> getValidMembersFromIds(
          final MessageReceivedEvent event, final List<String> userIds, final String initiatorId) {
    return userIds.stream()
            .filter(userId -> !userId.equals(initiatorId))
            .map(userId -> event.getGuild().getMemberById(userId))
            .filter(Objects::nonNull)
            .distinct()
            .toList();
  }

  private String buildDescription(final Member initiator, final List<Member> targetMembers) {
    final int totalUsers = targetMembers.size() + 1;
    final String baseText = "**" + initiator.getEffectiveName() + "** started a ready check for " + totalUsers + " users";

    return baseText;
  }
}