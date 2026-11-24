package com.projects.listeners;

import com.projects.ai.ChatSessionStore;
import com.projects.ai.ClaudeCliRunner;
import com.projects.ai.ClaudeUsageMonitor;
import com.projects.ai.ConversationLogger;
import com.projects.ai.DiscordCommandExecutor;
import com.projects.ai.PersonaEulogy;
import com.projects.ai.PersonaGraveyard;
import com.projects.ai.PersonaStore;
import com.projects.ai.QueueEmoji;
import com.projects.botconfig.AiConfig;
import com.projects.league.LeagueMatchTracker;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.events.message.react.MessageReactionAddEvent;
import net.dv8tion.jda.api.events.message.react.MessageReactionRemoveEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reaction controls on messages R can see:
 */
public final class ReactionListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(ReactionListener.class);
  private static final String DELETE_EMOJI = "❌";
  private static final String REROLL_EMOJI = "🔄";
  private static final int MAX_DISCORD_LENGTH = 2000;

  private static final String REROLL_NUDGE =
      "The user hit re-roll on your last answer - they were NOT satisfied with it. Rethink it: "
          + "take a different angle, double-check your work, and verify anything uncertain with your "
          + "tools (discord search/history, web search) before answering. Do not repeat the same "
          + "answer. Give the improved answer directly.";

  @Override
  public void onMessageReactionAdd(final MessageReactionAddEvent event) {
    if (!event.isFromGuild() || event.getUser() == null || event.getUser().isBot()) {
      return;
    }
    final String emoji = event.getEmoji().getName();
    if (Starboard.isStar(emoji)) {
      event.retrieveMessage().queue(Starboard::onStar,
          err -> logger.debug("[STARBOARD] could not retrieve message: {}", err.getMessage()));
      return;
    }
    final boolean isDelete = DELETE_EMOJI.equals(emoji);
    final boolean isReroll = REROLL_EMOJI.equals(emoji);
    final boolean isKill = PersonaStore.KILL_EMOJI.equals(emoji) && PersonaStore.killVotesEnabled();
    // League build analysis; unicode name may arrive with or without the variation
    // selector (⚔️ vs ⚔), so match on the base codepoint.
    final boolean isBuild = emoji.startsWith("⚔");
    if (!isDelete && !isReroll && !isBuild && !isKill) {
      return;
    }

    event.retrieveMessage().queue(message -> {
      final boolean ownMessage =
          message.getAuthor().getIdLong() == event.getJDA().getSelfUser().getIdLong();
      if (isDelete) {
        handleDelete(event, message, ownMessage);
        return;
      }
      if (!ownMessage) {
        return; // re-roll / kill vote / build stay limited to R's own messages
      }
      if (isBuild) {
        final String userName = event.getUser() != null ? event.getUser().getName() : "?";
        LeagueMatchTracker.handleBuildReaction(message.getId(), event.getChannel(), userName);
        return;
      }
      if (isKill) {
        handleKillVote(event, message);
        return;
      }
      handleReroll(event, message);
    }, err -> logger.debug("[REACT] could not retrieve message: {}", err.getMessage()));
  }

  @Override
  public void onMessageReactionRemove(final MessageReactionRemoveEvent event) {
    if (!event.isFromGuild()
        || event.getUserIdLong() == event.getJDA().getSelfUser().getIdLong()) {
      return; // bot clearing its own marker after answering is not a cancel
    }
    if (Starboard.isStar(event.getEmoji().getName())) {
      event.retrieveMessage().queue(Starboard::onStar,
          err -> logger.debug("[STARBOARD] could not retrieve message: {}", err.getMessage()));
      return;
    }
    if (PersonaStore.KILL_EMOJI.equals(event.getEmoji().getName())) {
      if (PersonaStore.killVotesEnabled()) {
        handleKillVoteWithdrawn(event);
      }
      return;
    }
    if (!QueueEmoji.NAME.equalsIgnoreCase(event.getEmoji().getName())) {
      return;
    }
    if (ClaudeUsageMonitor.cancel(event.getMessageId())) {
      logger.info("[REACT] :{}: removed on {} - queued reply cancelled",
          QueueEmoji.NAME, event.getMessageId());
    }
  }

  /**
   * ❌ cleanup. R's own messages stay deletable by anyone, as they always were; any other author's
   * message needs the reactor to actually be a moderator here.
   *
   */
  private void handleDelete(final MessageReactionAddEvent event, final Message message,
      final boolean ownMessage) {
    final String userName = event.getUser() != null ? event.getUser().getName() : event.getUserId();
    final String channelName = event.getChannel().getName();
    if (!ownMessage) {
      if (!canManageMessages(event.getMember(), event.getGuildChannel())) {
        logger.debug("[REACT] {} lacks Manage Messages in #{} - ❌ delete ignored",
            userName, channelName);
        return;
      }
      // R can only delete someone else's message with Manage Messages of its own; without it the
      // delete would just fail, so say why instead of throwing a stack trace at the log.
      if (!canManageMessages(event.getGuild().getSelfMember(), event.getGuildChannel())) {
        logger.warn("[REACT] {} asked to delete message {} in #{} but R is missing Manage Messages",
            userName, message.getId(), channelName);
        return;
      }
    }
    logger.info("[REACT] {} deleted message {} by {} in #{}",
        userName, message.getId(), ownMessage ? "R" : message.getAuthor().getName(), channelName);
    message.delete().queue(null,
        err -> logger.warn("[REACT] could not delete message {}: {}",
            message.getId(), err.getMessage()));
  }

  /**
   * Whether {@code member} may manage messages in {@code channel}. JDA folds ADMINISTRATOR and
   * guild-owner into this check already, and it is channel-scoped so per-channel overrides count.
   */
  static boolean canManageMessages(final Member member, final GuildChannel channel) {
    return member != null && channel != null
        && member.hasPermission(channel, Permission.MESSAGE_MANAGE);
  }

  /**
   * Counts one 🔫 against the character that wrote {@code message}, rewrites the tally into that
   * message's footer, and stages the death message when the vote is the fatal one.
   */
  private void handleKillVote(final MessageReactionAddEvent event, final Message message) {
    final String persona = personaOf(message);
    if (persona == null) {
      return;    }
    final PersonaGraveyard.Vote vote =
        PersonaGraveyard.castKillVote(persona, event.getUserId());
    final String voter = event.getUser() != null ? event.getUser().getName() : event.getUserId();
    logger.info("[REACT] {} voted to kill {} -> {} ({}/{})",
        voter, persona, vote.outcome(), vote.votes(), vote.needed());

    switch (vote.outcome()) {
      case KILLED -> {
        refreshFooter(message, persona);
        PersonaEulogy.announce(persona, event.getChannel());
      }
      case PROTECTED -> {
        refreshFooter(message, persona);
        event.getChannel().sendMessage("-# " + PersonaStore.displayName(persona)
            + " survives: the rotation is down to its last " + PersonaGraveyard.MIN_ALIVE
            + " and they can't be voted out.").queue();
      }
      case COUNTED -> refreshFooter(message, persona);
      default -> { /* duplicate vote or already dead: the footer already says the truth */ }
    }
  }

  /** Someone took their 🔫 back: drop the vote and put the message's tally back where it was. */
  private void handleKillVoteWithdrawn(final MessageReactionRemoveEvent event) {
    event.retrieveMessage().queue(message -> {
      if (message.getAuthor().getIdLong() != event.getJDA().getSelfUser().getIdLong()) {
        return;
      }
      final String persona = personaOf(message);
      if (persona != null && PersonaGraveyard.withdrawKillVote(persona, event.getUserId())) {
        refreshFooter(message, persona);
      }
    }, err -> logger.debug("[REACT] could not retrieve message: {}", err.getMessage()));
  }

  /**
   * Which character wrote {@code message}. The session binding is the accurate answer but lives in
   * memory, so after a restart it is gone while the message is still on screen collecting votes;
   * the footer R printed on the message itself is the durable fallback.
   */
  private static String personaOf(final Message message) {
    final String sessionId = ChatSessionStore.get(message.getId());
    final String bound = PersonaStore.boundPersona(sessionId);
    if (bound != null) {
      return bound;
    }
    return PersonaStore.slugForDisplayName(
        PersonaStore.personaNameInFooter(message.getContentRaw()));
  }

  /**
   * Rewrites the message's footer line so the new tally is visible where the vote was cast.
   *
   */
  private static void refreshFooter(final Message message, final String persona) {
    final String current = message.getContentRaw();
    final String updated = PersonaStore.refreshFooter(current, persona);
    if (updated == null || updated.equals(current)) {
      return;
    }
    message.editMessage(updated)
        .setSuppressEmbeds(message.getFlags().contains(Message.MessageFlag.EMBEDS_SUPPRESSED))
        .queue(null,
            err -> logger.debug("[REACT] could not refresh persona footer: {}", err.getMessage()));
  }

  private void handleReroll(final MessageReactionAddEvent event, final Message message) {
    final String sessionId = ChatSessionStore.get(message.getId());
    if (sessionId == null) {
      return; // not a chat-session message (or mapping lost) — ignore silently
    }
    final String userId = event.getUserId();
    final String userName = event.getUser() != null ? event.getUser().getName() : userId;
    logger.info("[REACT] {} re-rolled R message {} in #{} (session {})",
        userName, message.getId(), event.getChannel().getName(), sessionId);

    Thread.startVirtualThread(() -> {
      final var typingStop = new java.util.concurrent.atomic.AtomicBoolean(false);
      Thread.startVirtualThread(() -> {
        while (!typingStop.get()) {
          event.getChannel().sendTyping().queue();
          try { Thread.sleep(8000); } catch (final InterruptedException e) { break; }
        }
      });
      try {
        com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.USER,
            "reroll-reaction", event.getChannel().getId(), userId);
        final ClaudeCliRunner.ChatTurn turn = ClaudeCliRunner.runChatTurn(
            REROLL_NUDGE, "opus-high", AiConfig.getChatToolsFlag(userId), null, userId,
            sessionId, null, event.getChannel().getId(),
            event.isFromGuild() ? event.getGuild().getId() : null);
        ChatSessionStore.putChannelSession(event.getChannel().getId(), turn.sessionId());

        final var result = DiscordCommandExecutor.parseAndExecute(
            turn.text(), event.getJDA(), event.getChannel().getId(), null, null, userId);
        MessageListener.adoptLivePosts(event.getChannel(), turn.postedIds(), turn.sessionId(),
            !result.hasText() || result.text().isBlank());
        if (result.hasGifs()) {
          for (final String gifUrl : result.gifUrls()) {
            event.getChannel().sendMessage(gifUrl).queue();
          }
        }
        if (result.hasText() && !result.text().isBlank()) {
          ConversationLogger.logResponse("[reroll] " + result.text(), "opus-high");
          String text = PersonaStore.appendPersonaFooter(result.text(), turn.sessionId());
          if (text.length() > MAX_DISCORD_LENGTH) {
            text = text.substring(0, MAX_DISCORD_LENGTH);
          }
          event.getChannel().sendMessage(text)
              .setMessageReference(message.getId())
              .mentionRepliedUser(false)
              .setSuppressEmbeds(true)
              .queue(sent -> {
                ChatSessionStore.put(sent.getId(), turn.sessionId());
                MessageListener.seedReactions(sent);
              });
        }
      } finally {
        typingStop.set(true);
      }
    });
  }
}
