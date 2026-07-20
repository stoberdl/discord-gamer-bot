package com.projects.coding;

import com.projects.ai.ClaudeCliRunner;
import com.projects.ai.RebuildSummaryReporter;
import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class CodingFlow {

  private static final Logger logger = LoggerFactory.getLogger(CodingFlow.class);
  private static final int MAX_OPTIONS = 4;
  
  private static final String CMD_CHANNEL_ID = "444649911091200038";

  private CodingFlow() {}

  
  public static void startFromChannel(final JDA jda, final String channelId,
      final String triggerMessageId, final String userId, final String requestText) {
    final net.dv8tion.jda.api.entities.channel.concrete.TextChannel channel =
        jda.getTextChannelById(channelId);
    if (channel == null) {
      logger.warn("[CODING] channel {} not found for CMD-driven coding start", channelId);
      return;
    }
    final String name = "code: " + truncate(requestText.replaceAll("\\s+", " "), 40);
    if (triggerMessageId != null) {
      channel.retrieveMessageById(triggerMessageId).queue(
          msg -> msg.createThreadChannel(name)
              .setAutoArchiveDuration(ThreadChannel.AutoArchiveDuration.TIME_24_HOURS).queue(
              thread -> launchSession(thread, channelId, userId, requestText, jda),
              err -> {
                logger.warn("[CODING] thread creation failed: {}", err.getMessage());
                channel.sendMessage("couldn't open a coding thread - " + err.getMessage()).queue();
              }),
          err -> {
            logger.debug("[CODING] trigger message not found, creating standalone thread");
            channel.createThreadChannel(name).queue(
                thread -> launchSession(thread, channelId, userId, requestText, jda),
                err2 -> logger.warn("[CODING] standalone thread failed: {}", err2.getMessage()));
          });
    } else {
      channel.createThreadChannel(name).queue(
          thread -> launchSession(thread, channelId, userId, requestText, jda),
          err -> logger.warn("[CODING] standalone thread creation failed: {}", err.getMessage()));
    }
  }

  private static void launchSession(final ThreadChannel thread, final String parentChannelId,
      final String userId, final String requestText, final JDA jda) {
    final CodingSession session = new CodingSession(thread.getId(), userId, parentChannelId);
    CodingSessionManager.put(session);
    thread.sendMessage(
        "[text kept private]"
        + "or when it's done (then I auto-rebuild).").queue();
    Thread.startVirtualThread(() -> runTurn(thread, session, requestText, userId, jda));
  }

  
  public static void continueFromMessage(final CodingSession session, final String text,
      final JDA jda) {
    lockQuestionMessage(session, jda, "✏️ " + truncate(text, 200));
    continueWithAnswer(session, "The user answered: \"" + text + "\". Proceed.", jda);
  }

  
  public static void continueWithAnswer(final CodingSession session, final String answerForModel,
      final JDA jda) {
    final ThreadChannel thread = jda.getThreadChannelById(session.threadId);
    if (thread == null) {
      logger.warn("[CODING] thread {} not found for continuation", session.threadId);
      return;
    }
    Thread.startVirtualThread(
        () -> runTurn(thread, session, answerForModel, session.requesterId, jda));
  }

  private static void runTurn(final MessageChannel thread, final CodingSession session,
      final String message, final String userId, final JDA jda) {
    String input = message;
    while (true) {
      session.status = CodingSession.Status.ACTIVE;
      thread.sendTyping().queue();
      final var typingStop = new java.util.concurrent.atomic.AtomicBoolean(false);
      Thread.startVirtualThread(() -> {
        while (!typingStop.get()) {
          thread.sendTyping().queue();
          try { Thread.sleep(8000); } catch (InterruptedException e) { break; }
        }
      });
      try {
        com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.USER,
            "coding-session", session.threadId, userId);
        final ClaudeCliRunner.CodingTurn turn =
            ClaudeCliRunner.runCodingTurn(input, session.sessionId, userId);
        if (turn == null) {
          thread.sendMessage("⚠️ The coding engine was busy or errored. Reply here to retry.")
              .queue();
          session.status = CodingSession.Status.AWAITING_ANSWER;
          return;
        }
        session.sessionId = turn.sessionId();
        final CodingTurnResult r = CodingTurnResult.parse(turn.resultText());
        render(thread, session, r);
      } finally {
        typingStop.set(true);
      }
      if (session.status != CodingSession.Status.DONE && session.hasPendingMessages()) {
        final String queued = session.drainMessages();
        logger.info("[CODING] draining {} queued steering message(s) for thread {}",
            queued.split("\n").length, session.threadId);
        input = "The user sent additional instructions while you were working:\n" + queued
            + "\nPlease incorporate these and continue.";
      } else {
        break;
      }
    }
  }

  private static void render(final MessageChannel thread, final CodingSession session,
      final CodingTurnResult r) {
    switch (r.status) {
      case "need_info" -> renderQuestion(thread, session, r);
      case "done" -> renderDone(thread, session, r);
      case "usage_limit" -> {
        final String resetInfo = r.resetTime != null ? r.resetTime : "unknown";
        final String msg = "🎁 hit the usage limit - resets " + resetInfo;
        thread.sendMessage(msg).queue(
            sent -> sent.addReaction(Emoji.fromUnicode("🎁")).queue(),
            err -> logger.warn("[CODING] usage-limit message failed: {}", err.getMessage()));
        session.status = CodingSession.Status.AWAITING_ANSWER;
      }
      default -> {
        final String body = (r.prose == null || r.prose.isBlank()) ? "(no output)" : r.prose;
        thread.sendMessage(truncate(body, 1900)).queue();
        session.status = CodingSession.Status.AWAITING_ANSWER;      }
    }
  }

  private static void renderQuestion(final MessageChannel thread, final CodingSession session,
      final CodingTurnResult r) {
    List<CodingSession.Option> opts = r.options;
    if (opts.size() > MAX_OPTIONS) {
      opts = new ArrayList<>(opts.subList(0, MAX_OPTIONS));
    }
    session.options = opts;
    session.lastQuestion = r.question;
    session.lastPlan = r.plan;
    session.status = CodingSession.Status.AWAITING_ANSWER;

    final MessageEmbed embed = buildQuestionEmbed(session, null);
    final List<Button> buttons = new ArrayList<>();
    for (final CodingSession.Option o : opts) {
      buttons.add(Button.primary("code:" + session.threadId + ":" + o.key(),
          o.key().toUpperCase()));
    }
    buttons.add(Button.secondary("code:" + session.threadId + ":custom", "✏️ Custom"));

    thread.sendMessageEmbeds(embed).setActionRow(buttons).queue(
        msg -> session.questionMessageId = msg.getId(),
        err -> logger.warn("[CODING] failed to post question: {}", err.getMessage()));
  }

  private static void renderDone(final MessageChannel thread, final CodingSession session,
      final CodingTurnResult r) {
    session.status = CodingSession.Status.DONE;
    CodingSessionManager.remove(session.threadId);

    final EmbedBuilder eb = new EmbedBuilder();
    eb.setColor(new Color(0x2ECC71));
    eb.setTitle("✅ Coding task complete — rebuilding");
    final String summary = r.summary != null ? r.summary
        : (r.prose != null && !r.prose.isBlank() ? r.prose : "Done.");
    eb.setDescription(truncate(summary, 4000));
    if (r.files != null && !r.files.isEmpty()) {
      eb.addField("Files changed", truncate(String.join("\n", r.files), 1000), false);
    }
    if (r.plan != null && !r.plan.isBlank()) {
      eb.addField("Plan followed", truncate(r.plan, 1000), false);
    }

    final String requester = session.requesterId;
    final String reportSummary = r.summary != null ? r.summary : "code change";
    thread.sendMessageEmbeds(eb.build()).queue(
        msg -> requestRebuild(requester, reportSummary),
        err -> {
          logger.warn("[CODING] completion post failed, rebuilding anyway: {}", err.getMessage());
          requestRebuild(requester, reportSummary);
        });
  }

  private static void requestRebuild(final String requester, final String summary) {
    RebuildSummaryReporter.recordRebuildRequest(CMD_CHANNEL_ID, requester, "coding: " + summary);
    logger.info("[CODING] task complete, requesting rebuild (exit 42), summary -> #cmd");
    System.exit(42);
  }

  
  public static MessageEmbed buildQuestionEmbed(final CodingSession session,
      final String responseLine) {
    final EmbedBuilder eb = new EmbedBuilder();
    eb.setColor(new Color(0x5865F2));
    eb.setTitle("🛠️ Need a call");
    final StringBuilder desc = new StringBuilder();
    if (session.lastQuestion != null) {
      desc.append(session.lastQuestion).append("\n\n");
    }
    for (final CodingSession.Option o : session.options) {
      desc.append("**").append(o.key().toUpperCase()).append("** — ").append(o.label()).append("\n");
      if (o.description() != null && !o.description().isBlank()) {
        desc.append("  ↳ ").append(o.description()).append("\n");
      }
    }
    eb.setDescription(truncate(desc.toString(), 4000));
    if (session.lastPlan != null && !session.lastPlan.isBlank()) {
      eb.addField("Plan so far", truncate(session.lastPlan, 1000), false);
    }
    if (responseLine != null) {
      eb.addField("✅ Response", truncate(responseLine, 1000), false);
    }
    return eb.build();
  }

  
  public static void lockQuestionMessage(final CodingSession session, final JDA jda,
      final String responseLine) {
    if (session.questionMessageId == null) {
      return;
    }
    final ThreadChannel thread = jda.getThreadChannelById(session.threadId);
    if (thread == null) {
      return;
    }
    final MessageEmbed embed = buildQuestionEmbed(session, responseLine);
    thread.editMessageEmbedsById(session.questionMessageId, embed).setComponents(List.of()).queue(
        null, err -> logger.debug("[CODING] lock edit failed: {}", err.getMessage()));
  }

  public static String truncate(final String s, final int max) {
    if (s == null) {
      return "";
    }
    return s.length() > max ? s.substring(0, max - 1) + "…" : s;
  }
}
