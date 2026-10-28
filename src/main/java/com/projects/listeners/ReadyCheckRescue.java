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

  /** What the person was trying to do. */
  public enum Action {
    READY("ready"), MAYBE("maybe"), PASS("passed"), READY_AT("ready at a later time");

    final String words;

    Action(final String words) {
      this.words = words;
    }

    /** The action a ready-check button press means. */
    static Action ofButton(final String buttonId) {
      return buttonId.startsWith("maybe_") ? MAYBE : buttonId.startsWith("pass_") ? PASS
          : buttonId.startsWith("ready_at_") ? READY_AT : READY;
    }
  }

  /** Who is waiting on a rescue of each dead ready-check message: user id -> action. */
  private static final Map<String, Map<String, Action>> PENDING = new ConcurrentHashMap<>();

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
        apply(check.getId(), userId, Action.READY, reply.getJDA());
        reply.addReaction(net.dv8tion.jda.api.entities.emoji.Emoji.fromUnicode("✅"))
            .queue(null, e -> { });
        logger.info("[text kept private]", reply.getAuthor().getName(),
            check.getId());
        return true;
      }
    }
    if (looksLikeReadyCheck(target)) {
      request(reply.getJDA(), reply.getChannel(), target, reply.getAuthor(), reply.getMember(),
          Action.READY, "[text kept private]"
              + "[text kept private]");
      return true;
    }
    return false;
  }

  /**
   * Only a message that still carries ready-check buttons. Completed / cancelled summaries
   * ("✅ Ready Check Complete") have none, so a 👍 on them never starts a new check.
   */
  static boolean looksLikeReadyCheck(final Message m) {
    return m.getButtons().stream().anyMatch(b -> b.getId() != null
        && (b.getId().startsWith("toggle_ready_") || b.getId().startsWith("ready_at_")));
  }

  /** Applies one person's choice to a live check, as the buttons would. */
  static void apply(final String checkId, final String userId, final Action action, final JDA jda) {
    ReadyCheckManager.ensureUserInReadyCheck(checkId, userId);
    switch (action) {
      case MAYBE -> ReadyCheckManager.markUserMaybe(checkId, userId);
      case PASS -> ReadyCheckManager.markUserPassed(checkId, userId);
      case READY_AT -> {  }
      case READY -> {
        final ReadyCheckManager.ReadyCheck c = ReadyCheckManager.getActiveReadyCheck(checkId);
        if (c != null) {
          c.getMaybeUsers().remove(userId);
        }
        ReadyCheckManager.markUserReady(checkId, userId);
      }
    }
    if (ReadyCheckManager.checkIfAllReady(checkId)) {
      ReadyCheckManager.notifyAllReady(checkId, jda);
    } else {
      ReadyCheckManager.updateReadyCheckEmbed(checkId, jda);
    }
  }

  
  public static void request(final JDA jda, final MessageChannel channel, final Message rcMessage,
      final User user, final Member member, final Action action, final String problem) {
    final String key = rcMessage != null ? rcMessage.getId() : channel.getId();
    synchronized (ReadyCheckRescue.class) {
      final Map<String, Action> running = PENDING.get(key);
      if (running != null) {
        running.put(user.getId(), action);        return;
      }
      final Long last = LAST.get(key);
      if (last != null && System.currentTimeMillis() - last < COOLDOWN_MS) {
        return;      }
      final Map<String, Action> waiting = new ConcurrentHashMap<>();
      waiting.put(user.getId(), action);
      PENDING.put(key, waiting);
      LAST.put(key, System.currentTimeMillis());
    }
    logger.warn("[RC-RESCUE] {} in #{}: {}", user.getName(), channel.getName(), problem);
    Thread.startVirtualThread(() -> {
      try {
        final String guildId = channel instanceof GuildMessageChannel g ? g.getGuild().getId() : null;
        Member asker = member;
        if (asker == null && channel instanceof GuildMessageChannel g) {
          try {
            asker = g.getGuild().retrieveMemberById(user.getId()).complete();
          } catch (final Exception ignored) {
          }
        }
        final String prompt = prompt(user, action, rcMessage, problem);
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
            asker, rcMessage != null ? rcMessage.getId() : null, user.getId(),
            turn.postedIds().size());
        if (result.hasEmbeds()) {
          channel.sendMessageEmbeds(result.embeds()).queue();
        }
        final String liveId = guildId == null ? null
            : ReadyCheckManager.findActiveReadyCheckInChannel(guildId, channel.getId());
        final Map<String, Action> todo = PENDING.remove(key);
        if (liveId != null && todo != null) {
          todo.forEach((uid, act) -> apply(liveId, uid, act, jda));
        }
        final ReadyCheckManager.ReadyCheck live = liveId == null ? null
            : ReadyCheckManager.getActiveReadyCheck(liveId);
        if (rcMessage != null && live != null && !rcMessage.getId().equals(live.getMessageId())) {
          rcMessage.delete().queue(null, e -> { });
        }
        final boolean said = result.hasText() && !result.text().isBlank()
            && !com.projects.ai.FallbackGif.isFallback(result.text());
        if (said) {
          var post = channel.sendMessage(result.text().length() > 2000
              ? result.text().substring(0, 2000) : result.text()).setSuppressEmbeds(true);
          if (rcMessage != null && live == null) {
            post = post.setMessageReference(rcMessage.getId()).mentionRepliedUser(false)
                .failOnInvalidReply(false);
          }
          post.queue(m -> com.projects.ai.ChatSessionStore.put(m.getId(), turn.sessionId()));
        } else if (live == null) {
          channel.sendMessage("⚠️ couldn't bring that ready check back automatically - start a new "
              + "one with `r` or /ready").queue();
        }
      } catch (final Exception e) {
        logger.error("[RC-RESCUE] failed: {}", e.toString());
        PENDING.remove(key);
        channel.sendMessage("⚠️ couldn't bring that ready check back automatically - start a new "
            + "one with `r` or /ready").queue(null, err -> { });
      }
    });
  }

  
  static String prompt(final User user, final Action action, final Message rcMessage,
      final String problem) {
    final StringBuilder sb = new StringBuilder();
    sb.append("[system: READY CHECK PROBLEM - fix it now, do not explain the bug or ask questions.] ")
        .append(user.getName()).append(" (<@").append(user.getId()).append(">) ")
        .append("wants to be ").append(action.words.toUpperCase()).append(" on a ready check, but: ")
        .append(problem).append(".\n");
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
        + "[text kept private]").append(user.getName()).append(' ')
        .append(action.words).append(", and confirm in ONE short line. If a live check already "
            + "exists in this channel, add them to it instead of making a new one.");
    return sb.toString();
  }
}
