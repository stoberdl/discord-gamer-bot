package com.projects.listeners;

import com.projects.ReadyCheckManager;
import com.projects.foodle.FoodleEmbedBuilder;
import com.projects.foodle.FoodleGame;
import com.projects.foodle.FoodleManager;
import com.projects.loldle.LoldleEmbedBuilder;
import com.projects.loldle.LoldleGame;
import com.projects.loldle.LoldleManager;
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

    if (modalId.equals("foodle_guess_modal")) {
      handleFoodleGuessModal(event);
      return;
    }

    if (modalId.equals("loldle_guess_modal")) {
      handleLoldleGuessModal(event);
      return;
    }

    if (modalId.startsWith(READY_AT_PREFIX)) {
      handleReadyAtModal(event, modalId);
    }
  }

  private void handleFoodleGuessModal(final ModalInteractionEvent event) {
    final String playerId = event.getUser().getId();
    final String word = Objects.requireNonNull(event.getValue("word")).getAsString().trim().toLowerCase();

    final FoodleManager.GuessResult result = FoodleManager.submitGuess(playerId, word);

    switch (result.getStatus()) {
      case WRONG_LENGTH -> {
        event.reply("⚠️ Word must be 5 letters, bredrin.").setEphemeral(true).queue();
        return;
      }
      case INVALID_WORD -> {
        event.reply("⚠️ \"" + word + "\" nuh inna di word list.").setEphemeral(true).queue();
        return;
      }
      case DUPLICATE_GUESS -> {
        event.reply("⚠️ Yuh already guess dat one.").setEphemeral(true).queue();
        return;
      }
      case ALREADY_FINISHED -> {
        event.reply("[text kept private]").setEphemeral(true).queue();
        return;
      }
      default -> {}
    }

    final FoodleGame game = result.getGame();

    if (game.isFinished()) {
      event.replyEmbeds(FoodleEmbedBuilder.buildBoard(game)).setEphemeral(true).queue();

      final String playerName = event.getMember() != null
          ? event.getMember().getEffectiveName() : event.getUser().getName();
      final String hypeMsg = game.isWon()
          ? FoodleEmbedBuilder.getWinHypeMessage(game.getAttemptCount(), playerName)
          : FoodleEmbedBuilder.getLossMessage(playerName, game.getAnswer());
      event.getChannel().sendMessage(hypeMsg).queue();
      event.getChannel().sendMessageEmbeds(
          FoodleEmbedBuilder.buildCompletionCard(game, playerName)).queue();
    } else {
      event.replyEmbeds(FoodleEmbedBuilder.buildBoard(game))
          .addActionRow(
              Button.primary("foodle_guess", "📝 Guess"),
              Button.danger("foodle_giveup", "🏳️ Give Up"))
          .setEphemeral(true)
          .queue();
    }
  }

  private void handleLoldleGuessModal(final ModalInteractionEvent event) {
    final String playerId = event.getUser().getId();
    final String input = Objects.requireNonNull(event.getValue("champion")).getAsString().trim();

    final LoldleManager.GuessStatus result = LoldleManager.submitGuess(playerId, input);

    switch (result.status()) {
      case INVALID_CHAMPION -> {
        event.reply("\u26A0\uFE0F \"" + input + "[text kept private]")
            .setEphemeral(true).queue();
        return;
      }
      case DUPLICATE_GUESS -> {
        event.reply("[text kept private]").setEphemeral(true).queue();
        return;
      }
      case ALREADY_FINISHED -> {
        event.reply("[text kept private]")
            .setEphemeral(true).queue();
        return;
      }
      default -> {}
    }

    final LoldleGame game = result.game();
    final String playerName = event.getMember() != null
        ? event.getMember().getEffectiveName() : event.getUser().getName();
    final String boardMsgId = game.getBoardMessageId();

    event.deferReply(true).queue(hook -> hook.deleteOriginal().queue(null, err -> {}));

    if (boardMsgId != null) {
      if (game.isFinished()) {
        event.getChannel().editMessageEmbedsById(boardMsgId, LoldleEmbedBuilder.buildBoard(game))
            .setComponents(java.util.Collections.emptyList())
            .queue();
        final String msg = game.isWon()
            ? LoldleEmbedBuilder.getWinHypeMessage(game.getAttemptCount(), playerName)
            : LoldleEmbedBuilder.getLossMessage(playerName, game.getAnswer().name());
        event.getChannel().sendMessage(msg).queue();
        event.getChannel().sendMessageEmbeds(
            LoldleEmbedBuilder.buildCompletionCard(game, playerName)).queue();
      } else {
        event.getChannel().editMessageEmbedsById(boardMsgId, LoldleEmbedBuilder.buildBoard(game))
            .setActionRow(
                net.dv8tion.jda.api.interactions.components.buttons.Button.primary("loldle_guess", "\uD83C\uDFAE Guess"),
                net.dv8tion.jda.api.interactions.components.buttons.Button.danger("loldle_giveup", "\uD83C\uDFF3\uFE0F Give Up"))
            .queue();
      }
    } else {
      if (game.isFinished()) {
        event.getChannel().sendMessageEmbeds(LoldleEmbedBuilder.buildBoard(game))
            .setComponents(java.util.Collections.emptyList())
            .queue();
        final String msg = game.isWon()
            ? LoldleEmbedBuilder.getWinHypeMessage(game.getAttemptCount(), playerName)
            : LoldleEmbedBuilder.getLossMessage(playerName, game.getAnswer().name());
        event.getChannel().sendMessage(msg).queue();
        event.getChannel().sendMessageEmbeds(
            LoldleEmbedBuilder.buildCompletionCard(game, playerName)).queue();
      } else {
        event.getChannel().sendMessageEmbeds(LoldleEmbedBuilder.buildBoard(game))
            .setActionRow(
                net.dv8tion.jda.api.interactions.components.buttons.Button.primary("loldle_guess", "\uD83C\uDFAE Guess"),
                net.dv8tion.jda.api.interactions.components.buttons.Button.danger("loldle_giveup", "\uD83C\uDFF3\uFE0F Give Up"))
            .queue(msg -> game.setBoardMessageId(msg.getId()));
      }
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

    if ("69".equals(timeInput.trim())) {
      toggleSpecialMode(event);
      return;
    }

    try {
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