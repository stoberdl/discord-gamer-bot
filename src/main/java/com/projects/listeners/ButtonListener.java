package com.projects.listeners;

import com.projects.ReadyCheckManager;
import com.projects.cluck.CluckCluckBoomEmbedBuilder;
import com.projects.cluck.CluckCluckBoomGame;
import com.projects.cluck.CluckCluckBoomManager;
import com.projects.foodle.FoodleEmbedBuilder;
import com.projects.foodle.FoodleGame;
import com.projects.foodle.FoodleManager;
import com.projects.loldle.LoldleEmbedBuilder;
import com.projects.loldle.LoldleGame;
import com.projects.loldle.LoldleManager;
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

public final class ButtonListener extends ListenerAdapter {
  private static final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
  private static final Random random = new Random();
  private static final String READY_AT_PREFIX = "ready_at_";
  private static final String TOGGLE_READY_PREFIX = "toggle_ready_";
  private static final String MAYBE_PREFIX = "maybe_";
  private static final String PASS_PREFIX = "pass_";
  private static final String SAVE_READY_PREFIX = "save_ready_";
  private static final String CLUCK_PREFIX = "cluck_";
  private static final String FOODLE_GUESS = "foodle_guess";
  private static final String FOODLE_GIVEUP = "foodle_giveup";
  private static final String LOLDLE_GUESS = "loldle_guess";
  private static final String LOLDLE_GIVEUP = "loldle_giveup";

  @Override
  public void onButtonInteraction(final ButtonInteractionEvent event) {
    final String buttonId = event.getComponentId();

    if (buttonId.startsWith(CLUCK_PREFIX)) {
      handleCluckTile(event, buttonId);
    } else if (buttonId.equals(FOODLE_GUESS)) {
      handleFoodleGuessButton(event);
    } else if (buttonId.equals(FOODLE_GIVEUP)) {
      handleFoodleGiveUpButton(event);
    } else if (buttonId.equals(LOLDLE_GUESS)) {
      handleLoldleGuessButton(event);
    } else if (buttonId.equals(LOLDLE_GIVEUP)) {
      handleLoldleGiveUpButton(event);
    } else if (buttonId.startsWith(TOGGLE_READY_PREFIX)) {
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

  private void handleCluckTile(final ButtonInteractionEvent event, final String buttonId) {
    final String[] parts = buttonId.split("_");
    if (parts.length != 4) {
      event.deferEdit().queue();
      return;
    }
    final String gameId = parts[1];
    final int row;
    final int col;
    try {
      row = Integer.parseInt(parts[2]);
      col = Integer.parseInt(parts[3]);
    } catch (final NumberFormatException e) {
      event.deferEdit().queue();
      return;
    }

    final CluckCluckBoomGame game = CluckCluckBoomManager.getGame(gameId);
    if (game == null) {
      event.reply("[text kept private]").setEphemeral(true).queue();
      return;
    }

    final String playerName = event.getMember() != null
        ? event.getMember().getEffectiveName() : event.getUser().getName();

    game.reveal(row, col);
    final String status = CluckCluckBoomEmbedBuilder.getStatusText(game, playerName);

    if (game.isGameOver()) {
      CluckCluckBoomManager.removeGame(gameId);
    }

    event.editMessage(status)
        .setComponents(CluckCluckBoomEmbedBuilder.buildGrid(game))
        .queue();
  }

  private void handleFoodleGuessButton(final ButtonInteractionEvent event) {
    final TextInput wordInput = TextInput.create("word", "Your 5-letter guess", TextInputStyle.SHORT)
        .setPlaceholder("e.g. CRANE")
        .setMinLength(5)
        .setMaxLength(5)
        .build();
    final Modal modal = Modal.create("foodle_guess_modal", "Foodle Guess")
        .addActionRow(wordInput)
        .build();
    event.replyModal(modal).queue();
  }

  private void handleFoodleGiveUpButton(final ButtonInteractionEvent event) {
    final String playerId = event.getUser().getId();
    final FoodleGame game = FoodleManager.giveUp(playerId);

    final String playerName = event.getMember() != null
        ? event.getMember().getEffectiveName() : event.getUser().getName();

    if (game.getAttemptCount() == 0 && game.isGaveUp()) {
      event.editMessageEmbeds(FoodleEmbedBuilder.buildBoard(game))
          .setComponents()
          .queue();
      event.getHook().sendMessage("[text kept private]" + game.getAnswer().toUpperCase() + "**.").setEphemeral(true).queue();
      event.getChannel().sendMessage("😂 **" + playerName + "** gave up without even trying! "
          + "The word was **" + game.getAnswer().toUpperCase() + "**. Big shame pon dem 🪦").queue();
    } else {
      event.editMessageEmbeds(FoodleEmbedBuilder.buildBoard(game))
          .setComponents()
          .queue();
      event.getChannel().sendMessage(FoodleEmbedBuilder.getLossMessage(playerName, game.getAnswer())).queue();
      event.getChannel().sendMessageEmbeds(
          FoodleEmbedBuilder.buildCompletionCard(game, playerName)).queue();
    }
  }

  private void handleLoldleGuessButton(final ButtonInteractionEvent event) {
    final TextInput champInput = TextInput.create("champion", "Champion name", TextInputStyle.SHORT)
        .setPlaceholder("e.g. Ahri, Lee Sin, Miss Fortune")
        .setMinLength(2)
        .setMaxLength(30)
        .build();
    final Modal modal = Modal.create("loldle_guess_modal", "Loldle Guess")
        .addActionRow(champInput)
        .build();
    event.replyModal(modal).queue();
  }

  private void handleLoldleGiveUpButton(final ButtonInteractionEvent event) {
    final String playerId = event.getUser().getId();
    final LoldleGame game = LoldleManager.giveUp(playerId);

    final String playerName = event.getMember() != null
        ? event.getMember().getEffectiveName() : event.getUser().getName();

    if (game.getAttemptCount() == 0 && game.isGaveUp()) {
      event.editMessageEmbeds(LoldleEmbedBuilder.buildBoard(game))
          .setComponents()
          .queue();
      event.getChannel().sendMessage("\uD83D\uDE02 **" + playerName
          + "[text kept private]"
          + game.getAnswer().name() + "**. Shame! \uD83E\uDEA6").queue();
    } else {
      event.editMessageEmbeds(LoldleEmbedBuilder.buildBoard(game))
          .setComponents()
          .queue();
      event.getChannel().sendMessage(
          LoldleEmbedBuilder.getLossMessage(playerName, game.getAnswer().name())).queue();
      event.getChannel().sendMessageEmbeds(
          LoldleEmbedBuilder.buildCompletionCard(game, playerName)).queue();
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

    ReadyCheckManager.ensureUserInReadyCheck(readyCheckId, userId);
    final boolean isNowReady = ReadyCheckManager.toggleUserReady(readyCheckId, userId);
    ReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());

    final boolean allReady = ReadyCheckManager.checkIfAllReady(readyCheckId);

    if (allReady && isNowReady) {
      ReadyCheckManager.notifyAllReady(readyCheckId, event.getJDA());
    }

    event.deferEdit().queue();
  }

  private void handleMaybeButton(final ButtonInteractionEvent event, final String readyCheckId) {
    final String userId = event.getUser().getId();

    ReadyCheckManager.ensureUserInReadyCheck(readyCheckId, userId);
    ReadyCheckManager.markUserMaybe(readyCheckId, userId);
    ReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());

    final boolean allReady = ReadyCheckManager.checkIfAllReady(readyCheckId);

    if (allReady) {
      ReadyCheckManager.notifyAllReady(readyCheckId, event.getJDA());
    }

    final String response = ReadyCheckManager.isSpecialMode()
        ? getRandomDirtyMaybeResponse()
        : "[text kept private]";

    event.reply(response).setEphemeral(true).queue(hook -> scheduleEphemeralDeletion(hook, 15));
  }

  private void handlePassButton(final ButtonInteractionEvent event, final String readyCheckId) {
    final String userId = event.getUser().getId();
    ReadyCheckManager.markUserPassed(readyCheckId, userId);
    ReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());

    final String response = ReadyCheckManager.isSpecialMode()
        ? "👻 Y̶̰̅o̶̺͝ṵ̵̈ ̶̰̇ḧ̵̰ä̶̰̇v̵̰̈ḛ̶̈ ̶̰̈ḛ̵̈s̶̰̈c̵̰̈ä̶̰̇p̵̰̈ḛ̶̈d̵̰̈ ̶̰̈ṫ̵̰ḧ̶̰̈ḛ̶̈ ̵̰̇v̶̰̈ö̵̰ḭ̶̈d̵̰̈..."
        : "[text kept private]";

    event.reply(response).setEphemeral(true).queue(hook -> scheduleEphemeralDeletion(hook, 15));
  }

  private void handleReadyAtButton(final ButtonInteractionEvent event, final String readyCheckId) {
    final String userId = event.getUser().getId();
    ReadyCheckManager.unmarkUserPassed(readyCheckId, userId);

    final String placeholder = ReadyCheckManager.isSpecialMode()
        ? "ḛ̸̈ṅ̵̰ṫ̶̰ḛ̵̈r̶̰̈ ̵̰̇ÿ̶̰ö̵̰ṵ̶̈r̵̰̈ ̶̰̇f̵̰̈ä̶̰̇ṫ̶̰ḛ̵̈..."
        : "Examples: 5, 530, 5:30, 5:30pm, 17:30";

    final String title = ReadyCheckManager.isSpecialMode()
        ? "S̶̰̈ṵ̵̇m̶̰̈m̵̰̈ö̶̰ṉ̵̊ ̶̰̈Ṫ̵̰ḭ̸̈m̶̰̈ḛ̵̈"
        : "Ready At Specific Time";

    final TextInput timeInput = createTimeInput("When will you be ready?", placeholder);
    final Modal modal = createModal(READY_AT_PREFIX + readyCheckId + "_" + userId, title, timeInput);
    event.replyModal(modal).queue();
  }

  private void handleSaveReadyButton(final ButtonInteractionEvent event, final String readyCheckId) {
    ReadyCheckManager.saveReadyCheck(readyCheckId);

    final String response = ReadyCheckManager.isSpecialMode()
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