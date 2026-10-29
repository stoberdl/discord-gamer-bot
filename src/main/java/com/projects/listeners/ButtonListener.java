package com.projects.listeners;

import com.projects.ReadyCheckEmbedBuilder;
import com.projects.ReadyCheckManager;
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
  private static final String CODING_PREFIX = "code:";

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
    final String rcId = readyCheckIdOf(buttonId);
    try {
      // A ready-check button on a check the bot no longer holds used to do nothing at all.
      if (rcId != null && ReadyCheckManager.getActiveReadyCheck(rcId) == null) {
        if (!ReadyCheckManager.isRecoveryComplete()) {
          // Just restarted: saved checks are still loading - not dead, don't rescue (duplicates).
          event.reply("⏳ still loading saved ready checks after a restart - press that again "
              + "in a few seconds").setEphemeral(true).queue(null, err -> {});
          return;
        }
        if (ReadyCheckManager.isEnded(rcId)) {
          // A late click on a check that just completed / was cancelled / expired: bringing it
          // back would re-ping everyone for a finished check.
          event.reply("that ready check already finished - start a new one with `r`")
              .setEphemeral(true).queue(null, err -> {});
          return;
        }
        final ReadyCheckRescue.Action action = ReadyCheckRescue.Action.ofButton(buttonId);
        final ReadyCheckRescue.Outcome outcome = ReadyCheckRescue.request(event.getJDA(),
            event.getChannel(), event.getMessage(), event.getUser(), event.getMember(), action,
            "they pressed '" + event.getButton().getLabel() + "' on this ready check, but the bot "
                + "has no live ready check for it (lost on a restart, or it broke)");
        event.reply(ReadyCheckRescue.replyFor(outcome, action)).setEphemeral(true)
            .queue(null, err -> {});
        return;
      }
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
      } else if (buttonId.startsWith(RANDOM_GAME_PREFIX)) {
        handleRandomGameButton(event);
      } else if (buttonId.startsWith(com.projects.rivals.RivalsSessionPager.PAGE_PREFIX)) {
        handleRivalsPage(event, buttonId);
      } else if (buttonId.startsWith(EmojiListPaginator.PAGE_PREFIX)) {
        handleEmojiPageButton(event, buttonId);
      } else if (buttonId.startsWith(CODING_PREFIX)) {
        handleCodingButton(event, buttonId);
      } else if (buttonId.startsWith(com.projects.ai.ServerIconPicker.PICK_PREFIX)) {
        com.projects.ai.ServerIconPicker.handle(event);
      }
    } catch (final Exception e) {
      logger.error("Unhandled exception in button interaction for buttonId={}", buttonId, e);
      if (rcId != null && ReadyCheckManager.getActiveReadyCheck(rcId) != null) {
        // The check is live and the handler may already have changed state before it threw, so
        // nothing is re-applied: refresh the embed and call R in to look at it.
        ReadyCheckRescue.crashed(event.getJDA(), event.getChannel(), event.getMessage(),
            event.getUser(), event.getMember(), rcId,
            "the ready check's '" + event.getButton().getLabel() + "' button crashed: " + e);
        final String note = "⚙️ that button broke - R is looking at the ready check";
        if (event.isAcknowledged()) {
          event.getHook().sendMessage(note).setEphemeral(true).queue(null, err -> {});
        } else {
          event.reply(note).setEphemeral(true).queue(null, err -> {});
        }
        return;
      }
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

  /** The ready-check id a Ready / Maybe / Pass / Ready-at button acts on, else null. */
  static String readyCheckIdOf(final String buttonId) {
    for (final String p : new String[] {TOGGLE_READY_PREFIX, MAYBE_PREFIX, PASS_PREFIX,
        READY_AT_PREFIX}) {
      if (buttonId.startsWith(p)) {
        return buttonId.substring(p.length());
      }
    }
    return null;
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
    if (!ReadyCheckManager.markUserPassedIfMember(readyCheckId, userId)) {
      event.getHook().editOriginal("you're not in this ready check - nothing to pass")
          .queue(msg -> scheduleEphemeralDeletion(event.getHook(), 15), err -> {});
      return;
    }

    if (ReadyCheckManager.checkIfAllReady(readyCheckId)) {
      ReadyCheckManager.notifyAllReady(readyCheckId, event.getJDA());
    } else {
      ReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());
    }

    final String response =
        "🚫 You passed - the check stays open until you're ready or maybe.";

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