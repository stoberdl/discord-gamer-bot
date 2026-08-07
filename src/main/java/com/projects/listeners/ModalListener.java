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
  private static final String QUIZ_TITLE_PREFIX = "quiztitle_";

  @Override
  public void onModalInteraction(final ModalInteractionEvent event) {
    final String modalId = event.getModalId();

    if (modalId.startsWith(READY_AT_PREFIX)) {
      handleReadyAtModal(event, modalId);
    } else if (modalId.startsWith(CODING_PREFIX)) {
      handleCodingModal(event, modalId);
    } else if (modalId.startsWith(QUIZ_TITLE_PREFIX)) {
      handleQuizTitleModal(event, modalId);
    }
  }

  
  private void handleQuizTitleModal(final ModalInteractionEvent event, final String modalId) {
    final String quizId = modalId.substring(QUIZ_TITLE_PREFIX.length());
    final String raw = event.getValue("title") != null
        ? event.getValue("title").getAsString() : "";
    final String certNoun = com.projects.quiz.QuizCertificate.validateTitleInput(raw);
    if (certNoun == null) {
      event.reply("[text kept private]").setEphemeral(true).queue();
      return;
    }
    final com.projects.quiz.QuizSet updated =
        com.projects.quiz.QuizManager.updateCertNoun(quizId, certNoun);
    if (updated == null) {
      event.reply("[text kept private]").setEphemeral(true).queue();
      return;
    }
    event.editMessageEmbeds(com.projects.quiz.QuizEmbedBuilder.cover(updated)).queue();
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

    try {
      ReadyCheckManager.unmarkUserPassed(readyCheckId, userId);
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