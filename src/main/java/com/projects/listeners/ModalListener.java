package com.projects.listeners;

import com.projects.ReadyCheckManager;
import java.util.Objects;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModalListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(ModalListener.class);
  private static final String READY_AT_PREFIX = "ready_at_";

  @Override
  public void onModalInteraction(final ModalInteractionEvent event) {
    final String modalId = event.getModalId();

    if (modalId.startsWith(READY_AT_PREFIX)) {
      handleReadyAtModal(event, modalId);
    }
  }

  private void handleReadyAtModal(final ModalInteractionEvent event, final String modalId) {
    final String[] parts = extractModalParts(modalId);
    if (parts == null) {
      event.reply("❌ Invalid modal format.").setEphemeral(true).queue();
      return;
    }

    final String readyCheckId = parts[0];
    final String userId = parts[1];
    final String timeInput = Objects.requireNonNull(event.getValue("time")).getAsString();

    try {
      // Clears an earlier Pass/Maybe itself, and only once the time has been read.
      final String formattedTime = ReadyCheckManager.scheduleReadyAtSmart(readyCheckId, timeInput, userId, event.getJDA());
      ReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());
      
      final String response = "⏰ You'll be ready at **" + formattedTime + "**!";
      
      event.reply(response).setEphemeral(true).queue();
    } catch (final Exception e) {
      replyWithTimeFormatError(event);
    }
  }

  private String[] extractModalParts(final String modalId) {
    final String[] parts = modalId.replace(READY_AT_PREFIX, "").split("_");
    return parts.length < 2 ? null : parts;
  }

  private void replyWithTimeFormatError(final ModalInteractionEvent event) {
    final String response =
        "❌ Invalid time format. Please use formats like: **5**, **530**, **5:30 PM**, **3:45pm**, **17:30**, **8:00**";
    
    event.reply(response).setEphemeral(true).queue();
  }
}