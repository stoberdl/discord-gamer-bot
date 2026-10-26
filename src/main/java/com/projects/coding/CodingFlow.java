package com.projects.coding;

import com.google.gson.JsonObject;
import com.projects.ai.ClaudeCliRunner;
import com.projects.ai.RebuildSummaryReporter;
import java.util.ArrayList;
import java.util.List;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class CodingFlow {

  private static final Logger logger = LoggerFactory.getLogger(CodingFlow.class);
  private static final int MAX_OPTIONS = 4;

  private CodingFlow() {}

  
  public static void startFromChannel(final JDA jda, final String channelId,
      final String triggerMessageId, final String userId, final String requestText) {
    final net.dv8tion.jda.api.entities.channel.concrete.TextChannel origin =
        jda.getTextChannelById(channelId);
    if (origin == null) {
      logger.warn("[CODING] channel {} not found for CMD-driven coding start", channelId);
      return;
    }
    final String name = "code: " + truncate(requestText.replaceAll("\\s+", " "), 40);

    final net.dv8tion.jda.api.entities.channel.concrete.TextChannel host = codingHost(origin);
    if (!host.getId().equals(origin.getId())) {
      host.createThreadChannel(name).queue(
          thread -> {
            origin.sendMessage("🛠️ working on it in " + thread.getAsMention())
                .setSuppressedNotifications(true)
                .queue(null, e -> logger.debug("[CODING] pointer post failed: {}", e.getMessage()));
            launchSession(thread, channelId, userId, requestText, jda);
          },
          err -> {
            logger.warn("[CODING] #cmd thread failed ({}), falling back to origin channel",
                err.getMessage());
            startInOrigin(jda, origin, triggerMessageId, channelId, userId, requestText, name);
          });
      return;
    }
    startInOrigin(jda, origin, triggerMessageId, channelId, userId, requestText, name);
  }

  
  private static net.dv8tion.jda.api.entities.channel.concrete.TextChannel codingHost(
      final net.dv8tion.jda.api.entities.channel.concrete.TextChannel origin) {
    try {
      return com.projects.util.ChannelNames.find(origin.getGuild(), "cmd").stream()
          .filter(c -> c.canTalk() && c.getGuild().getSelfMember()
              .hasPermission(c, net.dv8tion.jda.api.Permission.CREATE_PUBLIC_THREADS))
          .findFirst()
          .orElse(origin);
    } catch (final RuntimeException e) {
      return origin;
    }
  }

  private static void startInOrigin(final JDA jda,
      final net.dv8tion.jda.api.entities.channel.concrete.TextChannel channel,
      final String triggerMessageId, final String channelId, final String userId,
      final String requestText, final String name) {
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
    Thread.startVirtualThread(() -> runTurn(thread, session, requestText, userId, jda));
  }

  
  public static void continueFromMessage(final CodingSession session, final String text,
      final JDA jda) {
    lockQuestionMessage(session, jda, "✏️ " + truncate(text, 200));
    continueWithAnswer(session, "The user answered: \"" + text + "\". If you were awaiting plan"
        + "[text kept private]",
        jda);
  }

  
  public static boolean resumeFromMessage(final JDA jda, final String threadId,
      final String text, final String userId) {
    final CodingSessionStore.Record rec = CodingSessionStore.get(threadId);
    if (rec == null) {
      return false;
    }
    final CodingSession session = rehydrate(threadId, rec);
    continueWithAnswer(session,
        "The user sent a new message in this coding thread:\n\"" + text + "\"\nPlease continue.",
        jda);
    return true;
  }

  
  static CodingSession rehydrate(final String threadId, final CodingSessionStore.Record rec) {
    final CodingSession session =
        new CodingSession(threadId, rec.requesterId(), rec.parentChannelId());
    session.sessionId = rec.sessionId();    session.status = CodingSession.Status.AWAITING_ANSWER;
    session.requirements = rec.requirements();
    session.approach = rec.approach();
    CodingSessionManager.put(session);
    return session;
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
      final java.util.concurrent.CountDownLatch turnDone =
          new java.util.concurrent.CountDownLatch(1);
      final java.util.concurrent.atomic.AtomicReference<String> endSubtype =
          new java.util.concurrent.atomic.AtomicReference<>("");

      final ClaudeStreamSession stream = ClaudeStreamSession.forThread(
          session.threadId, ClaudeCliRunner.codingModel(),
          ClaudeCliRunner.codingSystemPrompt(), ClaudeCliRunner.codingTools(),
          session.sessionId);
      if (stream == null) {
        thread.sendMessage("⚠️ Couldn't start the coding engine. Reply here to retry.").queue();
        session.status = CodingSession.Status.AWAITING_ANSWER;
        return;
      }
      final CodingLiveView view = new CodingLiveView(thread, stream.model());

      final ClaudeStreamSession.Listener turnListener =
          new ClaudeStreamSession.Listener() {
            @Override public void onSessionId(final String id) {
              session.sessionId = id;
              CodingSessionStore.put(session.threadId, id, session.requesterId,
                  session.parentChannelId);
              view.onSessionId(id);
            }

            @Override public void onThinking(final int t) {
              view.onThinking(t);
            }

            @Override public void onToolUse(final String n, final JsonObject i) {
              if ("TodoWrite".equals(n)) {
                updateChecklist(thread, session, i);
              }
              view.onToolUse(n, i);
            }

            @Override public void onToolResult(final String t, final boolean err) {
              view.onToolResult(t, err);
            }

            @Override public void onText(final String t) {
              view.onText(t);
            }

            @Override public void onResultEnvelope(final JsonObject r) {
              ClaudeCliRunner.recordCodingUsage(r, userId);
            }

            @Override public void onTurnEnd(final String sub, final boolean err,
                final Double cost) {
              endSubtype.set(sub == null ? "" : sub);
              view.onTurnEnd(sub, err, cost);
              turnDone.countDown();
            }

            @Override public void onProcessExit(final int code) {
              view.onProcessExit(code);
              turnDone.countDown();
            }
          };

      session.stream = stream;
      view.start();
      com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.USER,
          "coding-session", session.threadId, userId);

      if (!stream.sendTurn(turnListener, withPlanReminder(session, input))) {
        view.stop();
        thread.sendMessage("⚠️ The coding engine wouldn't accept that turn. Reply to retry.")
            .queue();
        session.status = CodingSession.Status.AWAITING_ANSWER;
        return;
      }

      try {
        if (!turnDone.await(ClaudeStreamSession.TURN_TIMEOUT_MS,
            java.util.concurrent.TimeUnit.MILLISECONDS)) {
          logger.warn("[CODING] turn timed out for thread {}", session.threadId);
          stream.interrupt();
          view.stop();
          thread.sendMessage("⚠️ That turn ran past the time limit and was stopped. "
              + "Reply here to continue.").queue();
          session.status = CodingSession.Status.AWAITING_ANSWER;
          return;
        }
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        view.stop();
        return;
      }
      view.stop();

      final boolean interrupted = "error_during_execution".equals(endSubtype.get());
      if (!interrupted) {
        final CodingTurnResult r = CodingTurnResult.parse(view.prose());
        render(thread, session, r);
      }

      if (session.hasPendingMessages()) {
        final String queued = session.drainMessages();
        logger.info("[CODING] applying {} steering message(s) for thread {}",
            queued.split("\n").length, session.threadId);
        if (session.status == CodingSession.Status.DONE) {
          session.status = CodingSession.Status.ACTIVE;
          CodingSessionManager.put(session);
        }
        input = interrupted
            ? "You were interrupted. New instruction from the user:\n" + queued
            : "The user sent additional instructions:\n" + queued
              + "\nPlease incorporate these and continue.";
      } else if (interrupted) {
        thread.sendMessage("⏹️ Stopped. Tell me what to do instead.").queue();
        session.status = CodingSession.Status.AWAITING_ANSWER;
        return;
      } else {
        break;
      }
    }
  }

  
  static String withPlanReminder(final CodingSession session, final String input) {
    if (session.requirements.isEmpty()) {
      return input;
    }
    final StringBuilder sb = new StringBuilder(input);
    sb.append("\n\n[Approved plan reminder - not a user message]\n");
    if (session.approach != null && !session.approach.isBlank()) {
      sb.append("Approach: ").append(session.approach).append('\n');
    }
    sb.append("Requirements (each needs a verdict before status:done):\n");
    int i = 1;
    for (final String r : session.requirements) {
      sb.append(i++).append(". ").append(r).append('\n');
    }
    return sb.toString();
  }

  
  public static void interruptWith(final CodingSession session, final String text,
      final JDA jda) {
    final ClaudeStreamSession stream = session.stream;
    session.queueMessage(text);
    if (stream == null || !stream.isTurnRunning()) {
      return;
    }
    final String was = stream.currentActivity();
    if (stream.interrupt()) {
      final ThreadChannel thread = jda.getThreadChannelById(session.threadId);
      if (thread != null) {
        thread.sendMessage("⏹️ Stopped mid-`" + was + "` — applying that now.").queue();
      }
      logger.info("[CODING] interrupted thread {} during {}", session.threadId, was);
    }
  }

  private static void render(final MessageChannel thread, final CodingSession session,
      final CodingTurnResult r) {
    postNarration(thread, r.prose);
    switch (r.status) {
      case "plan" -> renderPlan(thread, session, r);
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
      default -> session.status = CodingSession.Status.AWAITING_ANSWER;
    }
  }

  
  private static final int DISCORD_LIMIT = 1900;

  
  private static void postNarration(final MessageChannel thread, final String prose) {
    splitNarration(prose, chunk -> thread.sendMessage(chunk).queue(null,
        err -> logger.warn("[CODING] narration post failed: {}", err.getMessage())));
  }

  
  static void splitNarration(final String prose, final java.util.function.Consumer<String> out) {
    if (prose == null || prose.isBlank()) {
      return;
    }
    final String clean = prose.replaceAll("%%CODE\\{.*?\\}%%", "").strip();
    if (clean.isEmpty()) {
      return;
    }
    final StringBuilder chunk = new StringBuilder();
    for (final String para : clean.split("\n\n")) {
      if (para.length() > DISCORD_LIMIT) {
        if (!chunk.isEmpty()) {
          out.accept(chunk.toString());
          chunk.setLength(0);
        }
        for (int i = 0; i < para.length(); i += DISCORD_LIMIT) {
          out.accept(para.substring(i, Math.min(para.length(), i + DISCORD_LIMIT)));
        }
        continue;
      }
      if (chunk.length() + para.length() + 2 > DISCORD_LIMIT && !chunk.isEmpty()) {
        out.accept(chunk.toString());
        chunk.setLength(0);
      }
      if (!chunk.isEmpty()) {
        chunk.append("\n\n");
      }
      chunk.append(para);
    }
    if (!chunk.isEmpty()) {
      out.accept(chunk.toString());
    }
  }

  
  static void splitNarrationForTest(final String prose,
      final java.util.function.Consumer<String> out) {
    splitNarration(prose, out);
  }


  
  private static void renderPlan(final MessageChannel thread, final CodingSession session,
      final CodingTurnResult r) {
    session.pendingRequirements = r.requirements;
    session.pendingApproach = r.plan;
    session.status = CodingSession.Status.AWAITING_ANSWER;

    final StringBuilder sb = new StringBuilder("📋 **Plan**");
    if (r.plan != null && !r.plan.isBlank()) {
      sb.append('\n').append(r.plan);
    }
    if (!r.requirements.isEmpty()) {
      sb.append("\n**Requirements**");
      int i = 1;
      for (final String req : r.requirements) {
        sb.append('\n').append(i++).append(". ").append(req);
      }
    }
    thread.sendMessage(truncate(sb.toString(), DISCORD_LIMIT))
        .setActionRow(
            Button.success("code:" + session.threadId + ":approve", "✅ Approve"),
            Button.secondary("code:" + session.threadId + ":adjust", "✏️ Adjust"))
        .queue(msg -> {
          session.planMessageId = msg.getId();
          session.questionMessageId = msg.getId();        }, err -> logger.warn("[CODING] failed to post plan: {}", err.getMessage()));
  }

  
  public static void approvePlan(final CodingSession session, final JDA jda) {
    session.requirements = session.pendingRequirements;
    session.approach = session.pendingApproach;
    CodingSessionStore.putPlan(session.threadId, session.requirements, session.approach);
    continueWithAnswer(session, "Plan approved. Implement it now, keeping the TodoWrite"
        + " checklist in sync as you complete each requirement.", jda);
  }


  
  public static String questionText(final CodingSession session, final String responseLine) {
    final StringBuilder sb = new StringBuilder("❓ ");
    if (session.lastQuestion != null) {
      sb.append("**").append(session.lastQuestion).append("**");
    }
    for (final CodingSession.Option o : session.options) {
      sb.append('\n').append("**").append(o.key().toUpperCase()).append("** — ")
          .append(o.label());
      if (o.description() != null && !o.description().isBlank()) {
        sb.append("\n-# ").append(o.description());
      }
    }
    if (responseLine != null) {
      sb.append("\n✅ ").append(responseLine);
    }
    return truncate(sb.toString(), DISCORD_LIMIT);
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

    final List<Button> buttons = new ArrayList<>();
    for (final CodingSession.Option o : opts) {
      buttons.add(Button.primary("code:" + session.threadId + ":" + o.key(),
          o.key().toUpperCase()));
    }
    buttons.add(Button.secondary("code:" + session.threadId + ":custom", "✏️ Custom"));

    thread.sendMessage(questionText(session, null)).setActionRow(buttons).queue(
        msg -> session.questionMessageId = msg.getId(),
        err -> logger.warn("[CODING] failed to post question: {}", err.getMessage()));
  }


  
  private static void renderDone(final MessageChannel thread, final CodingSession session,
      final CodingTurnResult r) {
    session.status = CodingSession.Status.AWAITING_ANSWER;

    final String summary = r.summary != null ? r.summary
        : (r.prose != null && !r.prose.isBlank() ? r.prose : "Done.");
    session.pendingRebuildSummary = summary;

    final List<String> unmet = new ArrayList<>();
    final StringBuilder sb = new StringBuilder("✅ **Coding task complete**\n")
        .append(truncate(summary, 900));
    if (r.files != null && !r.files.isEmpty()) {
      sb.append("\n**Files:** ").append(truncate(String.join(", ", r.files), 300));
    }
    if (!session.requirements.isEmpty()) {
      if (r.verdicts.isEmpty()) {
        unmet.addAll(session.requirements);
        sb.append("\n⚠️ no requirement verdicts were given - nothing is verified.");
      } else {
        sb.append("\n**Requirements**");
        for (final CodingTurnResult.Verdict v : r.verdicts) {
          final String icon = v.met() ? "✅" : "unmet".equalsIgnoreCase(v.status()) ? "❌" : "❓";
          sb.append('\n').append(icon).append(' ').append(truncate(v.req(), 150));
          if (!v.met()) {
            unmet.add(v.req());
            if (v.evidence() != null && !v.evidence().isBlank()) {
              sb.append("\n-# ").append(truncate(v.evidence(), 150));
            }
          }
        }
        if (r.verdicts.size() < session.requirements.size()) {
          final int missing = session.requirements.size() - r.verdicts.size();
          unmet.add(missing + " requirement(s) with no verdict");
          sb.append("\n❓ ").append(missing).append(" requirement(s) got no verdict");
        }
      }
    }
    session.lastUnmet = List.copyOf(unmet);
    sb.append("\n-# nothing is committed or restarted until you pick");

    final List<Button> buttons = new ArrayList<>();
    if (unmet.isEmpty()) {
      buttons.add(Button.success("code:" + session.threadId + ":rebuild", "🚀 Rebuild now"));
      buttons.add(Button.secondary("code:" + session.threadId + ":keepgoing", "⏭️ Keep working"));
    } else {
      buttons.add(Button.success("code:" + session.threadId + ":keepgoing", "⏭️ Keep working"));
      buttons.add(Button.danger("code:" + session.threadId + ":rebuild", "🚀 Rebuild anyway"));
    }
    thread.sendMessage(truncate(sb.toString(), DISCORD_LIMIT))
        .setActionRow(buttons)
        .queue(null,
            err -> logger.warn("[CODING] completion post failed: {}", err.getMessage()));
  }

  
  public static void confirmRebuild(final CodingSession session, final JDA jda) {
    final String summary = session.pendingRebuildSummary != null
        ? session.pendingRebuildSummary : "code change";
    CodingSessionStore.markRebuild(session.threadId, session.lastUnmet);
    session.status = CodingSession.Status.DONE;
    ClaudeStreamSession.closeThread(session.threadId);
    CodingSessionManager.remove(session.threadId);
    final ThreadChannel thread = jda.getThreadChannelById(session.threadId);
    if (thread != null) {
      thread.sendMessage("🚀 Rebuilding…").queue(
          m -> requestRebuild(session.threadId, session.requesterId, summary),
          err -> requestRebuild(session.threadId, session.requesterId, summary));
    } else {
      requestRebuild(session.threadId, session.requesterId, summary);
    }
  }

  
  public static void keepWorking(final CodingSession session, final JDA jda) {
    session.pendingRebuildSummary = null;
    session.status = CodingSession.Status.AWAITING_ANSWER;
    final ThreadChannel thread = jda.getThreadChannelById(session.threadId);
    if (thread != null) {
      thread.sendMessage("⏭️ staying open").queue();
    }
  }

  private static void requestRebuild(final String threadId, final String requester,
      final String summary) {
    RebuildSummaryReporter.recordRebuildRequest(threadId, requester, "coding: " + summary);
    logger.info("[CODING] task complete, requesting rebuild (exit 42), summary -> thread {}",
        threadId);
    System.exit(42);
  }


  
  private static void updateChecklist(final MessageChannel thread, final CodingSession session,
      final JsonObject input) {
    final String text = checklistText(input);
    if (text == null) {
      return;
    }
    if (session.checklistMessageId == null) {
      thread.sendMessage(text).queue(
          msg -> session.checklistMessageId = msg.getId(),
          err -> logger.debug("[CODING] checklist post failed: {}", err.getMessage()));
    } else {
      thread.editMessageById(session.checklistMessageId, text).queue(null, err -> {
        session.checklistMessageId = null;
        logger.debug("[CODING] checklist edit failed: {}", err.getMessage());
      });
    }
  }

  
  static String checklistText(final JsonObject input) {
    if (input == null || !input.has("todos") || !input.get("todos").isJsonArray()) {
      return null;
    }
    final StringBuilder sb = new StringBuilder("📋 **Checklist**");
    int shown = 0;
    for (final var el : input.getAsJsonArray("todos")) {
      if (!el.isJsonObject()) {
        continue;
      }
      final JsonObject todo = el.getAsJsonObject();
      final String content = todo.has("content") && !todo.get("content").isJsonNull()
          ? todo.get("content").getAsString() : "";
      if (content.isBlank()) {
        continue;
      }
      final String status = todo.has("status") && !todo.get("status").isJsonNull()
          ? todo.get("status").getAsString() : "pending";
      final String icon = switch (status) {
        case "completed" -> "✅";
        case "in_progress" -> "🔄";
        default -> "⬜";
      };
      sb.append('\n').append(icon).append(' ').append(truncate(content, 120));
      shown++;
    }
    return shown == 0 ? null : truncate(sb.toString(), DISCORD_LIMIT);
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
    thread.retrieveMessageById(session.questionMessageId).queue(
        msg -> thread.editMessageById(session.questionMessageId,
                truncate(msg.getContentRaw() + "\n" + responseLine, DISCORD_LIMIT))
            .setComponents(List.of())
            .queue(null, err -> logger.debug("[CODING] lock edit failed: {}", err.getMessage())),
        err -> logger.debug("[CODING] lock fetch failed: {}", err.getMessage()));
  }

  public static String truncate(final String s, final int max) {
    if (s == null) {
      return "";
    }
    return s.length() > max ? s.substring(0, max - 1) + "…" : s;
  }
}
