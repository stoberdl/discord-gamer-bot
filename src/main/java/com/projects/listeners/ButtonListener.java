package com.projects.listeners;

import com.projects.ReadyCheckEmbedBuilder;
import com.projects.ReadyCheckManager;
import com.projects.cluck.CluckCluckBoomEmbedBuilder;
import com.projects.cluck.CluckCluckBoomGame;
import com.projects.cluck.CluckCluckBoomManager;
import com.projects.coding.CodingFlow;
import com.projects.coding.CodingSession;
import com.projects.coding.CodingSessionManager;
import com.projects.readycheck.SupabasePersistence;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.text.TextInput;
import net.dv8tion.jda.api.interactions.components.text.TextInputStyle;
import net.dv8tion.jda.api.interactions.modals.Modal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ButtonListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(ButtonListener.class);
  private static final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
  private static final Random random = new Random();
  private static final String READY_AT_PREFIX = "ready_at_";
  private static final String TOGGLE_READY_PREFIX = "toggle_ready_";
  private static final String MAYBE_PREFIX = "maybe_";
  private static final String PASS_PREFIX = "pass_";
  private static final String SAVE_READY_PREFIX = "save_ready_";
  private static final String RANDOM_GAME_PREFIX = "random_game_";
  private static final String QUIZ_TITLE_PREFIX = "quiztitle_";
  private static final String CLUCK_PREFIX = "cluck_";
  private static final String CODING_PREFIX = "code:";
  private static final String QUIZ_PREFIX = "quiz_";

  private static final String[] RANDOM_GAMES = {
    "🏆 Apex Legends",
    "🎮 League of Legends",
    "⚔️ Marvel Rivals",
    "💀 Deadlock",
    "🛡️ Overwatch 2",
    "🌌 Destiny 2",
    "🍔 Member9's Choice"
  };

  /**
   * Rivals session pager: flip to a match scoreboard, or shift the button
   * window on a long session. Renders from the on-disk board cache, so the
   * interaction is acked well inside Discord's 3s budget - re-scraping here
   * would take ~20s and the interaction would already be dead.
   */
  private void handleRivalsPage(final ButtonInteractionEvent event, final String buttonId) {
    final String[] parts = com.projects.rivals.RivalsSessionPager.parseId(buttonId);
    if (parts == null) {
      event.deferEdit().queue();
      return;
    }
    final String session = parts[0];
    final String arg = parts[1];
    final boolean ok;
    if ("win-".equals(arg)) {
      ok = com.projects.rivals.RivalsSessionPager.shiftWindow(session, -5);
    } else if ("win+".equals(arg)) {
      ok = com.projects.rivals.RivalsSessionPager.shiftWindow(session, 5);
    } else {
      int idx;
      try {
        idx = Integer.parseInt(arg);
      } catch (final NumberFormatException e) {
        idx = -1;
      }
      ok = com.projects.rivals.RivalsSessionPager.selectPage(session, idx);
    }
    if (!ok) {
      // Stale buttons from a previous session - acknowledge so Discord does not
      // show "interaction failed", but change nothing.
      event.deferEdit().queue();
      return;
    }
    final java.util.Set<String> tracked = new java.util.HashSet<>();
    com.projects.rivals.RivalsRoster.all().forEach(r -> tracked.add(r.uid));
    event.editMessage(com.projects.rivals.RivalsSessionPager.render(tracked)).queue(null,
        err -> logger.warn("Rivals pager: edit failed: {}", err.getMessage()));
  }

  @Override
  public void onButtonInteraction(final ButtonInteractionEvent event) {
    final String buttonId = event.getComponentId();
    try {
      if (buttonId.startsWith(QUIZ_PREFIX)) {
        handleQuizButton(event, buttonId);
      } else if (buttonId.startsWith(CLUCK_PREFIX)) {
        handleCluckTile(event, buttonId);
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
      } else if (buttonId.startsWith(RANDOM_GAME_PREFIX)) {
        handleRandomGameButton(event);
      } else if (buttonId.startsWith(com.projects.rivals.RivalsSessionPager.PAGE_PREFIX)) {
        handleRivalsPage(event, buttonId);
      } else if (buttonId.startsWith(EmojiListPaginator.PAGE_PREFIX)) {
        handleEmojiPageButton(event, buttonId);
      } else if (buttonId.startsWith(CODING_PREFIX)) {
        handleCodingButton(event, buttonId);
      } else if (buttonId.startsWith(com.projects.overwatch.OverwatchTracker.PICK_PREFIX)) {
        com.projects.overwatch.OverwatchTracker.handlePickButton(event);
      } else if (buttonId.startsWith(com.projects.ai.ServerIconPicker.PICK_PREFIX)) {
        com.projects.ai.ServerIconPicker.handle(event);
      }
    } catch (final Exception e) {
      logger.error("Unhandled exception in button interaction for buttonId={}", buttonId, e);
      if (event.isAcknowledged()) {
        event.getHook().sendMessage("something broke - try again").setEphemeral(true)
            .queue(null, err -> {});
      } else {
        event.reply("something broke - try again").setEphemeral(true)
            .queue(null, err -> {});
      }
    }
  }

  private void handleEmojiPageButton(final ButtonInteractionEvent event, final String buttonId) {
    final int page;
    try {
      page = Integer.parseInt(buttonId.substring(EmojiListPaginator.PAGE_PREFIX.length()));
    } catch (final NumberFormatException e) {
      event.deferEdit().queue();
      return;
    }
    event.deferEdit().queue();
    event
        .getJDA()
        .retrieveApplicationEmojis()
        .queue(
            emojis -> {
              final int pages = EmojiListPaginator.pageCount(emojis);
              final int safePage = Math.max(0, Math.min(page, pages - 1));
              event
                  .getHook()
                  .editOriginalEmbeds(EmojiListPaginator.buildEmbed(emojis, safePage))
                  .setComponents(EmojiListPaginator.buildButtons(safePage, pages))
                  .queue();
            },
            err -> logger.error("[listemoji] failed to fetch application emojis for paging", err));
  }

  
  private void handleQuizButton(final ButtonInteractionEvent event, final String buttonId) {
    final String[] parts = buttonId.split("_");
    if (parts.length < 3) {
      event.deferEdit().queue();
      return;
    }
    final String quizId = parts[1];

    if (parts.length == 3) {
      if ("s".equals(parts[2])) {
        handleQuizStart(event, quizId);
      } else if ("t".equals(parts[2])) {
        handleQuizSetTitle(event, quizId);
      } else {
        event.deferEdit().queue();
      }
      return;
    }

    final String ownerId = parts[2];
    final String token = parts[3];
    if (!event.getUser().getId().equals(ownerId)) {
      event.reply("[text kept private]")
          .setEphemeral(true).queue();
      return;
    }

    final com.projects.quiz.QuizSession session =
        com.projects.quiz.QuizManager.session(quizId, ownerId);
    if (session == null) {
      event.reply("[text kept private]").setEphemeral(true).queue();
      return;
    }
    final String name = playerName(event);

    if ("n".equals(token)) {
      session.advance();
      if (session.isFinished()) {
        finishQuiz(event, quizId, ownerId, session, name);
      } else {
        event.editMessageEmbeds(com.projects.quiz.QuizEmbedBuilder.question(session, name))
            .setComponents(ActionRow.of(
                com.projects.quiz.QuizEmbedBuilder.answerButtons(quizId, ownerId, session)))
            .queue();
      }
      return;
    }

    if ("r".equals(token)) {
      finishQuiz(event, quizId, ownerId, session, name);
      return;
    }

    if (token.startsWith("a")) {
      final int choice;
      try {
        choice = Integer.parseInt(token.substring(1));
      } catch (final NumberFormatException e) {
        event.deferEdit().queue();
        return;
      }
      if (choice < 0 || choice >= session.current().options().size()) {
        event.deferEdit().queue();
        return;
      }
      final boolean correct = session.submit(choice);
      event.editMessageEmbeds(com.projects.quiz.QuizEmbedBuilder.feedback(session, correct, name))
          .setComponents(
              ActionRow.of(com.projects.quiz.QuizEmbedBuilder.feedbackButtons(quizId, ownerId, session)),
              ActionRow.of(com.projects.quiz.QuizEmbedBuilder.continueButton(quizId, ownerId, session)))
          .queue();
      return;
    }

    event.deferEdit().queue();
  }

  private void handleQuizStart(final ButtonInteractionEvent event, final String quizId) {
    final String ownerId = event.getUser().getId();
    final com.projects.quiz.QuizSession started =
        com.projects.quiz.QuizManager.startSession(quizId, ownerId);
    if (started == null) {
      event.reply("[text kept private]").setEphemeral(true).queue();
      return;
    }
    final String name = playerName(event);
    event.replyEmbeds(com.projects.quiz.QuizEmbedBuilder.question(started, name))
        .addComponents(ActionRow.of(
            com.projects.quiz.QuizEmbedBuilder.answerButtons(quizId, ownerId, started)))
        .queue();
  }

  
  private void handleQuizSetTitle(final ButtonInteractionEvent event, final String quizId) {
    final com.projects.quiz.QuizSet set = com.projects.quiz.QuizManager.get(quizId);
    if (set == null) {
      event.reply("[text kept private]").setEphemeral(true).queue();
      return;
    }
    final TextInput.Builder inputBuilder =
        TextInput.create("title", "Certification title", TextInputStyle.SHORT)
            .setPlaceholder("[text kept private]")
            .setRequiredRange(1, 60);
    final String seed = set.certNoun();
    if (seed != null && !seed.isBlank() && seed.length() <= 60) {
      inputBuilder.setValue(seed);
    }
    final Modal modal = Modal.create(QUIZ_TITLE_PREFIX + quizId, "Set certification title")
        .addActionRow(inputBuilder.build())
        .build();
    event.replyModal(modal).queue();
  }

  private void finishQuiz(final ButtonInteractionEvent event, final String quizId,
      final String ownerId, final com.projects.quiz.QuizSession session, final String name) {
    event.editMessageEmbeds(com.projects.quiz.QuizEmbedBuilder.results(session, name))
        .setComponents()
        .queue();
    com.projects.quiz.QuizManager.endSession(quizId, ownerId);

    if (com.projects.quiz.QuizCertificate.isEligible(session)) {
      mintCertificate(event, session, name);
    }
  }

  
  private void mintCertificate(final ButtonInteractionEvent event,
      final com.projects.quiz.QuizSession session, final String name) {
    final String avatarUrl = event.getUser().getEffectiveAvatarUrl() + "?size=256";
    final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel =
        event.getChannel();
    Thread.startVirtualThread(() -> {
      try {
        final String path = com.projects.ai.DiscordCommandExecutor.renderCard(
            com.projects.quiz.QuizCertificate.payload(name, avatarUrl, session));
        if (path == null) {
          return;
        }
        final java.io.File file = new java.io.File(path);
        if (!file.exists()) {
          return;
        }
        channel.sendMessage("🎓 **" + name + "** earned a certificate!")
            .addFiles(net.dv8tion.jda.api.utils.FileUpload.fromData(file, "certificate.png"))
            .queue(msg -> file.delete(), err -> file.delete());
      } catch (final Exception e) {
        logger.warn("quiz certificate render failed: {}", e.getMessage());
      }
    });
  }

  private static String playerName(final ButtonInteractionEvent event) {
    return event.getMember() != null
        ? event.getMember().getEffectiveName() : event.getUser().getName();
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

  private String extractReadyCheckId(final String buttonId, final String prefix) {
    return buttonId.replace(prefix, "");
  }

  private void scheduleEphemeralDeletion(final InteractionHook hook, final int seconds) {
    scheduler.schedule(
        () -> hook.deleteOriginal().queue(null, error -> {}), seconds, TimeUnit.SECONDS);
  }

  private void handleToggleReadyButton(final ButtonInteractionEvent event, final String readyCheckId) {
    // Ack within Discord's 3s window before doing any work - the host can be
    // under heavy swap pressure and even small GC pauses blow the deadline.
    event.deferEdit().queue();
    final String userId = event.getUser().getId();
    ReadyCheckManager.ensureUserInReadyCheck(readyCheckId, userId);
    final boolean isNowReady = ReadyCheckManager.toggleUserReady(readyCheckId, userId);

    final ReadyCheckManager.ReadyCheck readyCheck = ReadyCheckManager.getActiveReadyCheck(readyCheckId);
    if (readyCheck == null) {
      return;
    }

    if (isNowReady && ReadyCheckManager.checkIfAllReady(readyCheckId)) {
      ReadyCheckManager.notifyAllReady(readyCheckId, event.getJDA());
      return;
    }

    final EmbedBuilder embed = ReadyCheckEmbedBuilder.buildReadyCheckEmbed(
        readyCheck, event.getJDA(), readyCheck.getDescription());
    event.getHook().editOriginalEmbeds(embed.build())
        .setComponents(
            ActionRow.of(buildMainButtons(readyCheckId)),
            ActionRow.of(buildSaveButton(readyCheckId)))
        .queue(null, err -> logger.warn("toggle ready: edit failed: {}", err.getMessage()));
    Thread.startVirtualThread(() -> SupabasePersistence.saveActiveReadyCheck(readyCheck));
  }

  private List<Button> buildMainButtons(final String readyCheckId) {
    return List.of(
        Button.success("toggle_ready_" + readyCheckId, "Toggle Ready"),
        Button.primary("ready_at_" + readyCheckId, "Ready At..."),
        Button.secondary("maybe_" + readyCheckId, "Maybe"),
        Button.danger("pass_" + readyCheckId, "Pass"));
  }

  private List<Button> buildSaveButton(final String readyCheckId) {
    return List.of(
        Button.secondary("save_ready_" + readyCheckId, "💾"),
        Button.secondary("random_game_" + readyCheckId, "🎲"));
  }

  private void handleMaybeButton(final ButtonInteractionEvent event, final String readyCheckId) {
    event.deferReply(true).queue();
    final String userId = event.getUser().getId();

    ReadyCheckManager.ensureUserInReadyCheck(readyCheckId, userId);
    ReadyCheckManager.markUserMaybe(readyCheckId, userId);

    // If this push completes the check, notifyAllReady deletes the embed and
    // posts the summary - skip the redundant edit to avoid the same race the
    // toggle path was patched for.
    if (ReadyCheckManager.checkIfAllReady(readyCheckId)) {
      ReadyCheckManager.notifyAllReady(readyCheckId, event.getJDA());
    } else {
      ReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());
    }

    final String response = "🤷 You're marked as maybe - this counts as ready for the check!";

    event.getHook().editOriginal(response)
        .queue(msg -> scheduleEphemeralDeletion(event.getHook(), 15),
               err -> logger.warn("maybe: hook edit failed: {}", err.getMessage()));
  }

  private void handlePassButton(final ButtonInteractionEvent event, final String readyCheckId) {
    event.deferReply(true).queue();
    final String userId = event.getUser().getId();
    ReadyCheckManager.markUserPassed(readyCheckId, userId);

    if (ReadyCheckManager.checkIfAllReady(readyCheckId)) {
      ReadyCheckManager.notifyAllReady(readyCheckId, event.getJDA());
    } else {
      ReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());
    }

    final String response =
        "[text kept private]";

    event.getHook().editOriginal(response)
        .queue(msg -> scheduleEphemeralDeletion(event.getHook(), 15),
               err -> logger.warn("pass: hook edit failed: {}", err.getMessage()));
  }

  private void handleReadyAtButton(final ButtonInteractionEvent event, final String readyCheckId) {
    // unmarkUserPassed deferred to ModalListener so dismissing the modal
    // doesn't silently clear the user's passed state.
    final String userId = event.getUser().getId();

    final String placeholder = "Examples: 5, 530, 5:30, 5:30pm, 17:30";
    final String title = "Ready At Specific Time";

    final TextInput timeInput = createTimeInput("When will you be ready?", placeholder);
    final Modal modal = createModal(READY_AT_PREFIX + readyCheckId + "_" + userId, title, timeInput);
    event.replyModal(modal).queue();
  }

  private void handleRandomGameButton(final ButtonInteractionEvent event) {
    event.deferReply().queue();
    final String game = RANDOM_GAMES[random.nextInt(RANDOM_GAMES.length)];
    event.getHook().editOriginal("🎲 Tonight we're playing: **" + game + "**")
        .queue(null, err -> logger.warn("random_game: hook edit failed: {}", err.getMessage()));
  }

  
  private void handleCodingButton(final ButtonInteractionEvent event, final String buttonId) {
    final String[] parts = buttonId.split(":");
    if (parts.length < 3) {
      event.reply("malformed coding button").setEphemeral(true).queue();
      return;
    }
    final String threadId = parts[1];
    final String key = parts[2];
    final CodingSession session = CodingSessionManager.get(threadId);
    if (session == null) {
      event.reply("this coding session expired.").setEphemeral(true).queue();
      return;
    }
    if (!event.getUser().getId().equals(session.requesterId)) {
      event.reply("not your coding task, flair.").setEphemeral(true).queue();
      return;
    }

    if ("rebuild".equals(key)) {
      event.deferEdit().setComponents().queue();
      CodingFlow.confirmRebuild(session, event.getJDA());
      return;
    }
    if ("keepgoing".equals(key)) {
      event.deferEdit().setComponents().queue();
      CodingFlow.keepWorking(session, event.getJDA());
      return;
    }

    if ("approve".equals(key)) {
      event.editMessage(CodingFlow.truncate(
              event.getMessage().getContentRaw() + "\n✅ **approved**", 1990))
          .setComponents().queue();
      CodingFlow.approvePlan(session, event.getJDA());
      return;
    }
    if ("adjust".equals(key) || "custom".equals(key)) {
      final boolean adjust = "adjust".equals(key);
      final TextInput input = TextInput.create("answer",
              adjust ? "What should change?" : "Your answer", TextInputStyle.PARAGRAPH)
          .setRequired(true)
          .setMaxLength(1000)
          .setPlaceholder(adjust
              ? "[text kept private]"
              : "[text kept private]")
          .build();
      final Modal modal = Modal.create(CODING_PREFIX + threadId,
              adjust ? "Adjust plan" : "Custom answer")
          .addComponents(ActionRow.of(input))
          .build();
      event.replyModal(modal).queue();
      return;
    }

    final String label = session.labelForKey(key);
    event.editMessage(CodingFlow.truncate(
            event.getMessage().getContentRaw() + "\n✅ **" + key.toUpperCase() + "** — " + label,
            1990))
        .setComponents().queue();
    CodingFlow.continueWithAnswer(session,
        "The user chose option " + key + ": \"" + label + "\". Proceed.", event.getJDA());
  }

  private void handleSaveReadyButton(final ButtonInteractionEvent event, final String readyCheckId) {
    event.deferReply(true).queue();
    ReadyCheckManager.saveReadyCheck(readyCheckId);

    final String response =
        "💾 Ready check configuration saved! Use `/r` to quickly start this type of ready check again.(or type 'r' in chat for most recent)";

    event.getHook().editOriginal(response)
        .queue(msg -> scheduleEphemeralDeletion(event.getHook(), 20),
               err -> logger.warn("save_ready: hook edit failed: {}", err.getMessage()));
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

}