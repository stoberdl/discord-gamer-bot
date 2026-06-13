package com.projects.listeners;

import com.projects.ReadyCheckManager;
import com.projects.coding.CodingFlow;
import com.projects.coding.CodingSession;
import com.projects.coding.CodingSessionManager;
import java.util.Objects;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModalListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(ModalListener.class);
  private static final String READY_AT_PREFIX = "ready_at_";
  private static final String CODING_PREFIX = "code:";

  @Override
  public void onModalInteraction(final ModalInteractionEvent event) {
    final String modalId = event.getModalId();

    if (modalId.startsWith(READY_AT_PREFIX)) {
      handleReadyAtModal(event, modalId);
    } else if (modalId.startsWith(CODING_PREFIX)) {
      handleCodingModal(event, modalId);
    }
  }

  
  private void handleCodingModal(final ModalInteractionEvent event, final String modalId) {
    final String threadId = modalId.substring(CODING_PREFIX.length());
    final CodingSession session = CodingSessionManager.get(threadId);
    if (session == null) {
      event.reply("this coding session expired.").setEphemeral(true).queue();
      return;
    }
    final String answer = event.getValue("answer") != null
        ? event.getValue("answer").getAsString().trim() : "";
    if (answer.isEmpty()) {
      event.reply("empty answer - try again.").setEphemeral(true).queue();
      return;
    }

    final MessageEmbed locked =
        CodingFlow.buildQuestionEmbed(session, "✏️ " + CodingFlow.truncate(answer, 200));
    if (event.getMessage() != null) {
      event.editMessageEmbeds(locked).setComponents().queue();
    } else {
      event.deferEdit().queue();
      CodingFlow.lockQuestionMessage(session, event.getJDA(), "✏️ " + answer);
    }
    CodingFlow.continueWithAnswer(session,
        "The user typed a custom answer: \"" + answer + "\". Proceed.", event.getJDA());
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

    if ("69".equals(timeInput.trim())) {
      toggleSpecialMode(event);
      return;
    }

    try {
      ReadyCheckManager.unmarkUserPassed(readyCheckId, userId);
      final String formattedTime = ReadyCheckManager.scheduleReadyAtSmart(readyCheckId, timeInput, userId, event.getJDA());
      ReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());
      
      final String response = ReadyCheckManager.isSpecialMode() 
          ? "y̴̰̅o̶̺͝ṵ̵̈ ̶̰̇ẘ̵̱ḭ̸̈l̶̰̈l̵̰̇ ̶̰̈b̵̰̈ḛ̵̈ ̶̰̈r̵̰̈ḛ̶̈å̵̱d̶̰̈ẏ̵̰ ̶̰̈ä̵̰ṫ̶̰ **" + formattedTime + "**"
          : "⏰ You'll be ready at **" + formattedTime + "**!";
      
      event.reply(response).setEphemeral(true).queue();
    } catch (final Exception e) {
      replyWithTimeFormatError(event);
    }
  }

  private void toggleSpecialMode(final ModalInteractionEvent event) {
    final boolean wasSpecialMode = ReadyCheckManager.isSpecialMode();
    ReadyCheckManager.setSpecialMode(!wasSpecialMode);
    
    final String response = ReadyCheckManager.isSpecialMode()
        ? "w̴̰̅e̶̺͝l̵̰̈ċ̶̰o̵̱̊m̸̰̈ḛ̶̈ ̶̰̈ṫ̵̰ö̶̰ ̶̰̈ẗ̶̰ḣ̵̰ḛ̶̈ ̶̰̈d̵̰̈ä̶̰̇ṟ̵̊k̸̰̈ ̶̰̈ṡ̵̰ḭ̶̈d̵̰̈ḛ̶̈..."
        : "special mode disabled";
    
    event.reply(response).setEphemeral(true).queue();
    logger.info("Special mode toggled: {}", ReadyCheckManager.isSpecialMode());
  }

  private String[] extractModalParts(final String modalId) {
    final String[] parts = modalId.replace(READY_AT_PREFIX, "").split("_");
    return parts.length < 2 ? null : parts;
  }

  private void replyWithTimeFormatError(final ModalInteractionEvent event) {
    final String response = ReadyCheckManager.isSpecialMode()
        ? "ṫ̶̰ẖ̵̊ḛ̸̈ ̶̰̈v̵̰̇ö̶̰ḭ̵̈ḋ̶̰ ̵̱̊r̸̰̈ḛ̶̈j̵̰̇ḛ̶̈c̵̰̈ṫ̶̰s̵̱̊ ̸̰̈ÿ̶̰ȯ̵̰ṵ̶̈r̵̰̈ ̶̰̇ṯ̵̊ḭ̸̈m̶̰̈ḛ̵̈"
        : "[text kept private]";
    
    event.reply(response).setEphemeral(true).queue();
  }
}