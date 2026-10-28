package com.projects.listeners;

import com.projects.ReadyCheckManager;
import com.projects.ai.ClaudeCliRunner;
import com.projects.ai.DiscordCommandExecutor;
import com.projects.botconfig.AiConfig;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ReadyCheckRescue {
  private static final Logger logger = LoggerFactory.getLogger(ReadyCheckRescue.class);
  
  static final long COOLDOWN_MS = 120_000L;
  private static final Map<String, Long> LAST = new ConcurrentHashMap<>();
  static final Pattern THUMBS_UP = Pattern.compile("^\\s*👍[\\x{1F3FB}-\\x{1F3FF}]?\\s*$");

  private ReadyCheckRescue() {}

  
  static boolean isThumbsUp(final String content) {
    return content != null && THUMBS_UP.matcher(content).matches();
  }

  
  static boolean handleThumbsUpReply(final Message reply) {
    final Message target = reply.getReferencedMessage();
    if (target == null || !isThumbsUp(reply.getContentRaw())
        || target.getAuthor().getIdLong() != reply.getJDA().getSelfUser().getIdLong()) {
      return false;
    }
    final String userId = reply.getAuthor().getId();
    for (final ReadyCheckManager.ReadyCheck check : ReadyCheckManager.getActiveReadyChecks().values()) {
      if (target.getId().equals(check.getMessageId())) {
        ReadyCheckManager.ensureUserInReadyCheck(check.getId(), userId);
        ReadyCheckManager.markUserReady(check.getId(), userId);
        if (ReadyCheckManager.checkIfAllReady(check.getId())) {
          ReadyCheckManager.notifyAllReady(check.getId(), reply.getJDA());
        } else {
          ReadyCheckManager.updateReadyCheckEmbed(check.getId(), reply.getJDA());
        }
        reply.addReaction(net.dv8tion.jda.api.entities.emoji.Emoji.fromUnicode("✅"))
            .queue(null, e -> { });
        logger.info("[text kept private]", reply.getAuthor().getName(),
            check.getId());
        return true;
      }
    }
    if (looksLikeReadyCheck(target)) {
      request(reply.getJDA(), reply.getChannel(), target, reply.getAuthor(),
          "[text kept private]"
              + "[text kept private]");
      return true;
    }
    return false;
  }

  
  static boolean looksLikeReadyCheck(final Message m) {
    for (final MessageEmbed e : m.getEmbeds()) {
      if (e.getTitle() != null && e.getTitle().toLowerCase().contains("ready")) {
        return true;
      }
    }
    return m.getButtons().stream().anyMatch(b -> b.getId() != null
        && (b.getId().startsWith("toggle_ready_") || b.getId().startsWith("ready_at_")));
  }

  
  public static void request(final JDA jda, final MessageChannel channel, final Message rcMessage,
      final User user, final String problem) {
    final String key = rcMessage != null ? rcMessage.getId() : channel.getId();
    final long now = System.currentTimeMillis();
    final Long last = LAST.get(key);
    if (last != null && now - last < COOLDOWN_MS) {
      return;
    }
    LAST.put(key, now);
    logger.warn("[RC-RESCUE] {} in #{}: {}", user.getName(), channel.getName(), problem);
    Thread.startVirtualThread(() -> {
      try {
        final String guildId = channel instanceof GuildMessageChannel g ? g.getGuild().getId() : null;
        Member member = null;
        if (channel instanceof GuildMessageChannel g) {
          try {
            member = g.getGuild().retrieveMemberById(user.getId()).complete();
          } catch (final Exception ignored) {
          }
        }
        final String prompt = prompt(user, rcMessage, problem);
        final String model = guildId != null && AiConfig.isOpusGuild(guildId) ? "opus-medium" : "sonnet";
        com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.PROGRAMMATIC,
            "ready-check-rescue", channel.getId(), user.getId());
        com.projects.ai.DiscordBridge.setTrigger(rcMessage != null ? rcMessage.getId() : null);
        final ClaudeCliRunner.ChatTurn turn;
        try {
          turn = ClaudeCliRunner.runChatTurn(prompt, model, AiConfig.getChatToolsFlag(user.getId()),
              null, user.getId(), null, null, channel.getId(), guildId);
        } finally {
          com.projects.ai.DiscordBridge.setTrigger(null);
        }
        final var result = DiscordCommandExecutor.parseAndExecute(turn.text(), jda, channel.getId(),
            member, rcMessage != null ? rcMessage.getId() : null, user.getId(),
            turn.postedIds().size());
        if (result.hasEmbeds()) {
          channel.sendMessageEmbeds(result.embeds()).queue();
        }
        if (result.hasText() && !result.text().isBlank()
            && !com.projects.ai.FallbackGif.isFallback(result.text())) {
          var action = channel.sendMessage(result.text().length() > 2000
              ? result.text().substring(0, 2000) : result.text()).setSuppressEmbeds(true);
          if (rcMessage != null) {
            action = action.setMessageReference(rcMessage.getId()).mentionRepliedUser(false)
                .failOnInvalidReply(false);
          }
          action.queue(m -> com.projects.ai.ChatSessionStore.put(m.getId(), turn.sessionId()));
        }
      } catch (final Exception e) {
        logger.error("[RC-RESCUE] failed: {}", e.toString());
      }
    });
  }

  
  static String prompt(final User user, final Message rcMessage, final String problem) {
    final StringBuilder sb = new StringBuilder();
    sb.append("[system: READY CHECK PROBLEM - fix it now, do not explain the bug or ask questions.] ")
        .append(user.getName()).append(" (<@").append(user.getId()).append(">) ")
        .append("wants to be READY, but: ").append(problem).append(".\n");
    if (rcMessage != null) {
      sb.append("[text kept private]").append(rcMessage.getId()).append(". It shows:\n");
      for (final MessageEmbed e : rcMessage.getEmbeds()) {
        if (e.getTitle() != null) {
          sb.append(e.getTitle()).append('\n');
        }
        if (e.getDescription() != null) {
          sb.append(e.getDescription()).append('\n');
        }
        for (final MessageEmbed.Field f : e.getFields()) {
          sb.append(f.getName()).append(": ").append(f.getValue()).append('\n');
        }
      }
      if (!rcMessage.getContentRaw().isBlank()) {
        sb.append(rcMessage.getContentRaw()).append('\n');
      }
    }
    sb.append("[text kept private]"
        + "[text kept private]"
        + "[text kept private]").append(user.getName())
        .append("[text kept private]"
            + "[text kept private]");
    return sb.toString();
  }
}
