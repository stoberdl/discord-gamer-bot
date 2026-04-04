package com.projects.gamer.listeners;

import com.projects.gamer.GamerReadyCheckManager;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.components.text.TextInput;
import net.dv8tion.jda.api.interactions.components.text.TextInputStyle;
import net.dv8tion.jda.api.interactions.modals.Modal;

public final class GamerButtonListener extends ListenerAdapter {
  private static final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
  private static final Random random = new Random();
  private static final String READY_AT_PREFIX = "ready_at_";
  private static final String TOGGLE_READY_PREFIX = "toggle_ready_";
  private static final String MAYBE_PREFIX = "maybe_";
  private static final String PASS_PREFIX = "pass_";
  private static final String SAVE_READY_PREFIX = "save_ready_";

  @Override
  public void onButtonInteraction(final ButtonInteractionEvent event) {
    final String buttonId = event.getComponentId();

    if (buttonId.startsWith(TOGGLE_READY_PREFIX)) {
      handleToggleReadyButton(event, extractReadyCheckId(buttonId, TOGGLE_READY_PREFIX));
    } else if (buttonId.startsWith(MAYBE_PREFIX)) {
      handleMaybeButton(event, extractReadyCheckId(buttonId, MAYBE_PREFIX));
    } else if (buttonId.startsWith(PASS_PREFIX)) {
      handlePassButton(event, extractReadyCheckId(buttonId, PASS_PREFIX));
    } else if (buttonId.startsWith(READY_AT_PREFIX)) {
      handleReadyAtButton(event, extractReadyCheckId(buttonId, READY_AT_PREFIX));
    } else if (buttonId.startsWith(SAVE_READY_PREFIX)) {
      handleSaveReadyButton(event, extractReadyCheckId(buttonId, SAVE_READY_PREFIX));
    }
  }

  private String extractReadyCheckId(final String buttonId, final String prefix) {
    return buttonId.replace(prefix, "");
  }

  private void scheduleEphemeralDeletion(final InteractionHook hook, final int seconds) {
    scheduler.schedule(
        () -> hook.deleteOriginal().queue(null, error -> {}), seconds, TimeUnit.SECONDS);
  }

  private void handleToggleReadyButton(final ButtonInteractionEvent event, final String readyCheckId) {
    final String userId = event.getUser().getId();

    GamerReadyCheckManager.ensureUserInReadyCheck(readyCheckId, userId);
    final boolean isNowReady = GamerReadyCheckManager.toggleUserReady(readyCheckId, userId);
    GamerReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());

    final boolean allReady = GamerReadyCheckManager.checkIfAllReady(readyCheckId);

    if (allReady && isNowReady) {
      GamerReadyCheckManager.notifyAllReady(readyCheckId, event.getJDA());
    }

    event.deferEdit().queue();
  }

  private void handleMaybeButton(final ButtonInteractionEvent event, final String readyCheckId) {
    final String userId = event.getUser().getId();

    GamerReadyCheckManager.ensureUserInReadyCheck(readyCheckId, userId);
    GamerReadyCheckManager.markUserMaybe(readyCheckId, userId);
    GamerReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());

    final boolean allReady = GamerReadyCheckManager.checkIfAllReady(readyCheckId);

    if (allReady) {
      GamerReadyCheckManager.notifyAllReady(readyCheckId, event.getJDA());
    }

    final String response = GamerReadyCheckManager.isSpecialMode()
        ? getRandomDirtyMaybeResponse()
        : "[text kept private]";

    event.reply(response).setEphemeral(true).queue(hook -> scheduleEphemeralDeletion(hook, 15));
  }

  private void handlePassButton(final ButtonInteractionEvent event, final String readyCheckId) {
    final String userId = event.getUser().getId();
    GamerReadyCheckManager.markUserPassed(readyCheckId, userId);
    GamerReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());

    final String response = GamerReadyCheckManager.isSpecialMode()
        ? "👻 Y̶̰̅o̶̺͝ṵ̵̈ ̶̰̇ḧ̵̰ä̶̰̇v̵̰̈ḛ̶̈ ̶̰̈ḛ̵̈s̶̰̈c̵̰̈ä̶̰̇p̵̰̈ḛ̶̈d̵̰̈ ̶̰̈ṫ̵̰ḧ̶̰̈ḛ̶̈ ̵̰̇v̶̰̈ö̵̰ḭ̶̈d̵̰̈..."
        : "[text kept private]";

    event.reply(response).setEphemeral(true).queue(hook -> scheduleEphemeralDeletion(hook, 15));
  }

  private void handleReadyAtButton(final ButtonInteractionEvent event, final String readyCheckId) {
    final String userId = event.getUser().getId();
    GamerReadyCheckManager.unmarkUserPassed(readyCheckId, userId);

    final String placeholder = GamerReadyCheckManager.isSpecialMode()
        ? "ḛ̸̈ṅ̵̰ṫ̶̰ḛ̵̈r̶̰̈ ̵̰̇ÿ̶̰ö̵̰ṵ̶̈r̵̰̈ ̶̰̇f̵̰̈ä̶̰̇ṫ̶̰ḛ̵̈..."
        : "Examples: 5, 530, 5:30, 5:30pm, 17:30";

    final String title = GamerReadyCheckManager.isSpecialMode()
        ? "S̶̰̈ṵ̵̇m̶̰̈m̵̰̈ö̶̰ṉ̵̊ ̶̰̈Ṫ̵̰ḭ̸̈m̶̰̈ḛ̵̈"
        : "Ready At Specific Time";

    final TextInput timeInput = createTimeInput("When will you be ready?", placeholder);
    final Modal modal = createModal(READY_AT_PREFIX + readyCheckId + "_" + userId, title, timeInput);
    event.replyModal(modal).queue();
  }

  private void handleSaveReadyButton(final ButtonInteractionEvent event, final String readyCheckId) {
    GamerReadyCheckManager.saveReadyCheck(readyCheckId);

    final String response = GamerReadyCheckManager.isSpecialMode()
        ? "💀 R̶̰̈ḭ̸̈ṫ̶̰ṵ̵̇ä̶̰l̵̰̇ ̶̰̈ḭ̸̈ṁ̵̰p̶̰̈r̵̰̈ḭ̸̈ṅ̵̰ṫ̶̰ḛ̶̈d̵̰̈ ̶̰̈ḭ̸̈ṅ̵̰ ̶̰̇ḛ̵̈ṫ̶̰ḛ̶̈r̵̰̈ṅ̵̰ḭ̶̈ṫ̶̰ÿ̵̰! (saved)"
        : "[text kept private]";

    event.reply(response).setEphemeral(true).queue(hook -> scheduleEphemeralDeletion(hook, 20));
  }

  private TextInput createTimeInput(final String label, final String placeholder) {
    return TextInput.create("time", label, TextInputStyle.SHORT)
        .setPlaceholder(placeholder)
        .setMinLength(1)
        .setMaxLength(20)
        .build();
  }

  private Modal createModal(final String modalId, final String title, final TextInput input) {
    return Modal.create(modalId, title).addActionRow(input).build();
  }

  private String getRandomDirtyMaybeResponse() {
    final String[] dirtyResponses = {
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]",
      "[text kept private]"
    };
    return dirtyResponses[random.nextInt(dirtyResponses.length)];
  }
}