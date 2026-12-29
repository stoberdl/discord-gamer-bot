package com.projects.todo;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.projects.food.FoodLog;
import java.time.Duration;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.GenericComponentInteractionCreateEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class TodoDm extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(TodoDm.class);
  static final String PREFIX = "todo:";
  private static final Duration WAIT = Duration.ofSeconds(90);
  private static final long TALKING_MS = 15 * 60_000;
  private static volatile long lastTalk;
  /** Naming the list always means the list, even with another DM conversation open. */
  private static final Pattern NAMES_LIST = Pattern.compile(
      "\\bto-?do['’]?s?\\b|\\bto do(?:['’]?s| lists?)\\b|^\\s*to do\\b|\\bmy list\\b", Pattern.CASE_INSENSITIVE);

  /**
   * Is this DM for the to-do list? Any plain DM from the owner is, unless it belongs to another
   * conversation: a DM the bot sent for a channel and is waiting on, or an open chat session.
   */
  public static boolean wants(final Message m) {
    return m.getChannelType() == ChannelType.PRIVATE
        && FoodLog.OWNER.equals(m.getAuthor().getId())
        && wants(m, com.projects.ai.DmReplyStore.pendingUsers().contains(FoodLog.OWNER)
            || com.projects.ai.ChatSessionStore.getRecentChannelSession(m.getChannel().getId()) != null,
            System.currentTimeMillis() - lastTalk < TALKING_MS);
  }

  static boolean wants(final Message m, final boolean otherChatOpen, final boolean talking) {
    if (m.getChannelType() != ChannelType.PRIVATE || !FoodLog.OWNER.equals(m.getAuthor().getId())
        || !m.getAttachments().isEmpty() || m.getContentRaw().isBlank()) {
      return false;
    }
    if (m.getMessageReference() != null) {
      return isTodoCard(m.getReferencedMessage());
    }
    return talking || !otherChatOpen || NAMES_LIST.matcher(m.getContentRaw()).find();
  }

  /** A Discord reply to one of the list's own cards is about the list, never relayed to a channel. */
  private static boolean isTodoCard(final Message replied) {
    return replied != null && replied.getAuthor().isBot() && replied.getComponents().stream()
        .flatMap(row -> row.getActionComponents().stream())
        .anyMatch(c -> c.getId() != null && c.getId().startsWith(PREFIX));
  }

  public static void handle(final Message m) {
    lastTalk = System.currentTimeMillis();
    Thread.startVirtualThread(() -> {
      try {
        m.getChannel().sendTyping().queue(null, e -> {});
        final JsonObject body = new JsonObject();
        body.addProperty("text", m.getContentRaw());
        final FoodLog.Answer r = FoodLog.post("todo/read", body.toString(), WAIT);
        if (r.json() == null) {
          m.reply(r.problem()).queue();
          return;
        }
        for (final JsonElement card : r.json().getAsJsonArray("cards")) {
          m.reply(render(card.getAsJsonObject())).mentionRepliedUser(false).queue();
        }
      } catch (final Exception e) {
        logger.warn("To-do message failed: {}", e.getClass().getSimpleName());
        m.reply("Something went wrong with the to-do list, try again.").queue(null, x -> {});
      }
    });
  }

  @Override
  public void onButtonInteraction(final ButtonInteractionEvent event) {
    act(event, null);
  }

  @Override
  public void onStringSelectInteraction(final StringSelectInteractionEvent event) {
    act(event, event.getValues().isEmpty() ? null : event.getValues().get(0));
  }

  private static void act(final GenericComponentInteractionCreateEvent event, final String value) {
    final String[] id = event.getComponentId().split(":");
    if (!event.getComponentId().startsWith(PREFIX) || id.length != 3) {
      return;
    }
    event.deferEdit().queue();
    if (!FoodLog.OWNER.equals(event.getUser().getId()) || event.getChannelType() != ChannelType.PRIVATE) {
      return;
    }
    Thread.startVirtualThread(() -> {
      final JsonObject body = new JsonObject();
      body.addProperty("do", value == null ? id[1] : "done");
      body.addProperty("ticket", id[2]);
      if (value != null) {
        body.addProperty("value", value);
      }
      final FoodLog.Answer r = FoodLog.post("todo/act", body.toString(), WAIT);
      if (r.json() == null) {
        event.getHook().sendMessage(r.problem()).queue(null, e -> {});
        return;
      }
      event.getHook().editOriginal(MessageEditData.fromCreateData(render(r.json())))
          .queue(null, e -> logger.warn("To-do card edit failed: {}", e.getClass().getSimpleName()));
    });
  }

  static MessageCreateData render(final JsonObject card) {
    return FoodLog.render(card, PREFIX, "Check one off");
  }
}
