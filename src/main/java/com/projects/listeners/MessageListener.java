package com.projects.listeners;

import com.projects.ReadyCheckManager;
import com.projects.ai.BotChainStore;
import com.projects.ai.CcquotaTracker;
import com.projects.ai.ClaudeCliRunner;
import com.projects.ai.ClaudeSessionLimitManager;
import com.projects.ai.ClaudeUsageMonitor;
import com.projects.ai.ConversationLogger;
import com.projects.ai.RebuildSummaryReporter;
import com.projects.ai.DiscordCommandExecutor;
import com.projects.ai.JailbreakFilter;
import com.projects.ai.OpSecFilter;
import com.projects.ai.ServerContextBuilder;
import com.projects.botconfig.AiConfig;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MessageListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(MessageListener.class);
  private static final Random random = new Random();
  private static final Pattern R_PATTERN = Pattern.compile("^[rR](?:\\s+(in|at)\\s+([\\w:.,\\s]{1,50}))?$");
  private static final int MAX_DISCORD_LENGTH = 2000;
  private static final int MAX_CHUNKS = 5;
  private static final long LURKER_COOLDOWN_MS = 20 * 60 * 1000L;  private static final int LURKER_CONTEXT_MESSAGES = 5;
  // Secondary context for @-mention chat: the @-message is primary context; we
  // attach only the last few messages (text + attachment URLs, no image downloads)
  // as background. Anything older is fetched on demand via the Discord tools.
  private static final int SECONDARY_CONTEXT_MESSAGES = 5;
  // A reply target is the actual subject of the request, so it gets far more room than a
  // background message - link-heavy posts blew past the old 500 and lost the very URL being
  // asked about.
  private static final int REPLY_TARGET_CHARS = 1500;
  private final AtomicLong lastLurkerTime = new AtomicLong(0);
  private final Map<String, Boolean> processedMessages = new ConcurrentHashMap<>();

  private static final List<String> NORMAL_RESPONSES = Arrays.asList(
          "oh great, another ping",
          "yes?",
          "im literally right here",
          "stop pinging me bro",
          "sigh... what",
          "look behind you",
          "y̴̰̅o̶̺͝ṵ̵̈ ̶̰̇ẖ̵̊ä̸̰v̶̰̈ḛ̵̈ ̶̰̈ṡ̵̰ṵ̶̈m̵̰̈m̶̰̈ȯ̵̰n̶̰̈ḛ̵̈d̶̰̈ ̵̰̇m̶̰̈ḛ̵̈",
          "̷̰̅i̶̺͝ ̵̰̈ṡ̶̰e̵̱̊ḛ̸̈ ̶̰̈ÿ̵̰ö̶̰ṵ̵̇",
          "ಠ_ಠ disapproval act1vated"
  );

  
  private static final Pattern VERIFY_PATTERN = Pattern.compile(
      "(?i)\\b(fact[- ]?check|verify|double[- ]check|check (this|that|it)|confirm|is (this|that|it)"
      + " (right|true|correct|accurate|legit|real))\\b");

  private static final Pattern DISCORD_MSG_LINK_PATTERN = Pattern.compile(
      "https://discord\\.com/channels/(\\d+)/(\\d+)/(\\d+)");

  /** Claude asking the user a blocking question mid-chat: %%ASK{"question":"..."}%% */
  private static final Pattern ASK_PATTERN = Pattern.compile("%%ASK(\\{.*?\\})%%", Pattern.DOTALL);

  /**
   * First-person claim of a bot-code change. Deliberately narrow (first person + past-tense
   * change verb + code-ish object within the same sentence) so ordinary gaming chat about
   * "fixing" things never trips it - it exists to catch the bot claiming ITS code changed
   * when no coding session ran.
   */
  private static final Pattern CODE_CLAIM_PATTERN = Pattern.compile(
      "(?i)\\bi(?:'?ve)?\\s+(?:just\\s+)?"
      + "(?:added|fixed|changed|updated|patched|implemented|refactored|rewrote|wired)\\b"
      + "[^.\\n]{0,60}?"
      + "\\b(?:the\\s+)?(?:code|class|method|listener|handler|scheduler|prompt|config|"
      + "claude\\s?\\.?md|\\.java\\b|json\\b)");

  
  private static final List<String> OPSEC_DELETE_REASONS = Arrays.asList(
      "deleted that. quit posting your address for every flair in here to see",
      "yeah no. keep your school and neighborhood off main chat dumbass",
      "nuked it. flexing when your house is empty is how you get robbed",
      "gone. stop doxxing yourself for zero reason",
      "deleted - real name plus real location doesn't go in a discord server flair",
      "yoinked that. opsec is free, use your really brain",
      "not happening. that's exactly how some freak shows up at your house",
      "deleted. tell your business somewhere that isn't a public server"
  );

  private static final List<String> MEMBER9_LOSS_ROASTS = Arrays.asList(
      "Bredda... another loss? Your LP dropping faster than your metabolism. Go eat a salad and think about what you did.",
      "DEFEAT. Again. Member9 you are built like a geographical feature and you play like one too - slow, immovable, and everyone walks around you.",
      "mi see di L drop. At this point your MMR is a biome - vast, empty, and full of things that shouldn't exist.",
      "Another one. You know what burns more calories than ranked? Winning. Try it sometime, the weight might come off.",
      "Defeat posted. Somewhere Gragas is looking at you like 'at least I win teamfights, fatty.'",
      "The match history doesn't lie Member9. Neither does a scale. Both say the same thing: you need to do better.",
      "L detected. Your champion pool is as limited as your mobility. Pick someone with a dash - lord knows yuh cyaan dash irl.",
      "Rahtid... another loss fi di biome. The server sends thoughts and prayers. Mostly thoughts about how you keep dying.",
      "Defeat. Mi feel like di LP loss is just karma fi every time you enforced server rules you didn't follow yourself.",
      "Another game, another L. If you queued as much as you ate youd be challenger by now. Just saying."
  );

  /**
   * When a user replies in their DMs to a message the bot DM'd them, forward that reply back to
   * the channel where the DM was initiated, as a quoted reply to the original triggering message.
   */
  private boolean handleDmReply(final MessageReceivedEvent event) {
    return relayDmReply(event.getJDA(), event.getMessage());
  }

  /**
   * Relays a DM reply to where the DM was started, as a reply to the original message. Also used
   * by the startup catch-up for DM replies that arrived while the bot was down.
   */
  public static boolean relayDmReply(final net.dv8tion.jda.api.JDA jda, final Message dm) {
    final com.projects.ai.DmReplyStore.Origin origin =
        com.projects.ai.DmReplyStore.take(dm.getAuthor().getId());
    if (origin == null) {
      return false;
    }
    // Any channel type (thread, voice-text, news), not just plain text channels.
    final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel =
        com.projects.util.MsgChannels.messageChannel(jda, origin.channelId());
    if (channel == null) {
      return false;
    }
    // Attachments (screenshots, gifs) used to be dropped: an image-only reply arrived as
    // "(no text)". Their links go along with the quote.
    final String attachments = dm.getAttachments().stream()
        .map(net.dv8tion.jda.api.entities.Message.Attachment::getUrl)
        .collect(java.util.stream.Collectors.joining("\n"));
    final String replyText = getEffectiveContent(dm);
    final String quoted = replyText.isBlank() ? "> (no text)"
        : replyText.lines().map(line -> "> " + line).collect(java.util.stream.Collectors.joining("\n"));
    final String body = "📬 **" + dm.getAuthor().getName() + "** replied to their DM:\n"
        + (replyText.isBlank() && !attachments.isEmpty() ? "" : quoted)
        + (attachments.isEmpty() ? "" : (replyText.isBlank() ? "" : "\n") + attachments);
    channel.retrieveMessageById(origin.messageId()).queue(
        original -> original.reply(body).queue(),
        err -> channel.sendMessage(body).queue());
    return true;
  }

  /**
   * Bot-to-bot chain: an allowlisted peer bot replying to a message R authored gets a real answer
   * instead of being dropped, and R replies back so the chain continues off the next MESSAGE_CREATE.
   * Everything else from a bot (including R's own messages) stays ignored.
   *
   */
  private void handlePeerBotMessage(final MessageReceivedEvent event) {
    if (event.getAuthor().getIdLong() == event.getJDA().getSelfUser().getIdLong()) {
      return;
    }
    // Does it reply to a message WE authored? Prefer the referenced message; if JDA didn't
    // resolve it, a session id recorded for that message id also proves it was ours.
    final Message referenced = event.getMessage().getReferencedMessage();
    final var ref = event.getMessage().getMessageReference();
    final boolean repliesToUs = referenced != null
        ? referenced.getAuthor().getIdLong() == event.getJDA().getSelfUser().getIdLong()
        : ref != null && com.projects.ai.ChatSessionStore.get(ref.getMessageId()) != null;

    final String peerContent = getEffectiveContent(event.getMessage());
    final RTrigger peerTrigger = parseRTrigger(normalisePeerTrigger(peerContent));
    final boolean mentionsUs = event.getMessage().getMentions().isMentioned(event.getJDA().getSelfUser());
    final boolean invokesUs = repliesToUs || mentionsUs || peerTrigger != null;
    if (!BotChainStore.isChainTrigger(event.getAuthor().getId(), invokesUs)) {
      return;
    }
    if (processedMessages.putIfAbsent(event.getMessageId(), Boolean.TRUE) != null) {
      return;
    }
    final String chainId = event.getChannel().getId();
    final BotChainStore.Turn turn = BotChainStore.requestTurn(chainId, peerContent, !repliesToUs);
    if (!turn.allowed()) {
      logger.info("[BOT-CHAIN] ignoring {} in #{}: {}",
          event.getAuthor().getName(), event.getChannel().getName(), turn.reason());
      return;
    }
    logger.info("[BOT-CHAIN] turn {}/{} with {} in #{} (delay {}ms)",
        BotChainStore.turns(chainId), BotChainStore.getMaxTurns(), event.getAuthor().getName(),
        event.getChannel().getName(), turn.delayMs());
    if (event.isFromGuild()) {
      ConversationLogger.logMessage(event.getAuthor().getName() + " [bot]",
          event.getAuthor().getId(), event.getMessageId(), peerContent);
    }
    final String peerText = peerTrigger != null ? peerTrigger.text() : null;
    Thread.startVirtualThread(() -> {
      if (turn.delayMs() > 0) {
        try {
          Thread.sleep(turn.delayMs());
        } catch (final InterruptedException e) {
          Thread.currentThread().interrupt();
          return;
        }
      }
      handleBotMention(event, peerText, BotChainStore.CHAIN_MODEL);
    });
  }

  public void onMessageReceived(final MessageReceivedEvent event) {
    if (event.getAuthor().isBot()) {
      handlePeerBotMessage(event);
      return;
    }

    // Deduplicate - JDA can fire the same message event twice
    final String msgId = event.getMessageId();
    if (processedMessages.putIfAbsent(msgId, Boolean.TRUE) != null) {
      return;
    }
    // Prevent memory leak - cap at 500 entries
    if (processedMessages.size() > 500) {
      processedMessages.clear();
    }

    if (!event.isFromGuild()) {
      // Forwarding a reply the user made back in their DMs takes priority.
      if (handleDmReply(event)) {
        return;
      }
      if (com.projects.ai.ChatSessionStore.getRecentChannelSession(event.getChannel().getId()) != null
          && !getEffectiveContent(event.getMessage()).isBlank()) {
        handleBotMention(event);
      }
      return;
    }

    final String messageContent = getEffectiveContent(event.getMessage());

    // Log all incoming guild messages for daily conversation records (include message ID for link lookups)
    ConversationLogger.logMessage(
        event.getAuthor().getName(), event.getAuthor().getId(), event.getMessageId(), messageContent);

    BotChainStore.humanActivity(event.getChannel().getId(), event.getAuthor().getId());

    // Op-sec check - runs on every guild message, addressed to the bot or not, before any other
    // handling. Catches oversharing (address, school/neighborhood, a schedule that reveals a
    // home is empty) and deletes it before it sits in chat.
    if (OpSecFilter.isRisky(messageContent)) {
      handleOpSecRisk(event);
      return;
    }

    // Kill switch for a bot-to-bot chain: anyone can type the kill phrase to end the exchange in
    // this channel immediately (the peer bot saying it stops the chain too - see BotChainStore).
    if (BotChainStore.isKillPhrase(messageContent)) {
      BotChainStore.stop(event.getChannel().getId());
      event.getChannel().sendMessage("aight, done talking to that bot 🤐").queue();
      return;
    }

    final long now = System.currentTimeMillis();
    final long last = lastLurkerTime.get();
    final long msSinceLast = now - last;
    if (msSinceLast >= LURKER_COOLDOWN_MS && lastLurkerTime.compareAndSet(last, now)
        && random.nextInt(100) < 1) {
      logger.info("[text kept private]", event.getChannel().getName());
      Thread.startVirtualThread(() -> handleLurkerResponse(event));
    }


    if (event.getChannel() instanceof net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel) {
      final com.projects.coding.CodingSession cs =
          com.projects.coding.CodingSessionManager.get(event.getChannel().getId());
      if (cs != null && cs.status != com.projects.coding.CodingSession.Status.DONE) {
        if (cs.status == com.projects.coding.CodingSession.Status.AWAITING_ANSWER) {
          com.projects.coding.CodingFlow.continueFromMessage(cs, messageContent, event.getJDA());
        } else {
          com.projects.coding.CodingFlow.interruptWith(cs, messageContent, event.getJDA());
        }
        return;
      }
      if (cs == null && !messageContent.isBlank()
          && com.projects.coding.CodingFlow.resumeFromMessage(
              event.getJDA(), event.getChannel().getId(), messageContent,
              event.getAuthor().getId())) {
        return;
      }
    }

    // A 👍 reply to a ready check = "I'm ready": readied directly, or R rescues a detached check.
    if (event.isFromGuild() && event.getMessage().getReferencedMessage() != null
        && ReadyCheckRescue.handleThumbsUpReply(event.getMessage())) {
      return;
    }

    // "re" - stop every claude the bot is running. Matched EXACTLY so it stays clear of "ree"
    // (rebuild) below, which starts with the same two letters.
    if (messageContent.equalsIgnoreCase("re")) {
      handleStopClaudes(event);
      return;
    }

    // Handle ree command
    if (messageContent.startsWith("ree")) {
      handleRebuild(event, messageContent);
      return;
    }

    if (messageContent.equalsIgnoreCase("!daily-test")
        && "100000000000000001".equals(event.getAuthor().getId())) {
      com.projects.ai.DailyMessageScheduler.triggerNow(event.getJDA());
      event.getChannel().sendMessage("daily message triggered ✅").queue();
      return;
    }

    if (messageContent.startsWith("!rename-channels")
        && "100000000000000001".equals(event.getAuthor().getId())) {
      handleRenameChannels(event, messageContent);
      return;
    }

    // A plain reply (no @ needed) to an R message that belongs to a chat session continues
    // that session — this is how reply chains stay one context.
    final Message replyRef = event.getMessage().getReferencedMessage();
    if (replyRef != null
        && replyRef.getAuthor().getIdLong() == event.getJDA().getSelfUser().getIdLong()
        && com.projects.ai.ChatSessionStore.get(replyRef.getId()) != null) {
      handleBotMention(event);
      return;
    }

    if (replyRef != null && "1000000000000000005".equals(replyRef.getAuthor().getId())
        && !event.getAuthor().isBot()) {
      if (isVerificationRequest(messageContent)) {
        handlePeerbotAnswerReview(event, replyRef, messageContent);
        return;
      }
    }

    // R asked this user a question here just now — their next message IS the answer,
    // no reply or @ needed.
    if (com.projects.ai.ChatSessionStore.hasPendingAsk(
        event.getChannel().getId(), event.getAuthor().getId())) {
      handleBotMention(event);
      return;
    }

    if (event.getMessage().getMentions().isMentioned(event.getJDA().getSelfUser())) {
      handleBotMention(event);
      return;
    }

    // NOTE: R does NOT scan unaddressed messages for ready-check intent.
    //
    // A version of this scanned every message for phrasings like "lets go at
    // 9pm" or anything containing "ready check", and routed the match to the
    // chat agent. Over 6,491 real messages it fired 15 times and 13 of those
    // were people TALKING ABOUT ready checks ("fix the ready check theming",
    // "where is the ready check") - each one a model call to conclude nothing.
    //
    // It is also unnecessary. Setting a check has three explicit routes, and
    // every one of them already reaches the same `set_ready_check` command:
    //   - /ready                      (slash command)
    //   - "r" / "r in 10" / "r at 9"  (deterministic, handled below)
    //   - "r at 5:15cst" or an @      (routed to the agent, which sets/edits it)
    // R should act when it is addressed, not because it overheard a time.

    // Relative-time ready rally, caught deterministically BEFORE any model call:
    // "R in 25 for either", "r up in 10", "ready in 25 for either". Extract the offset
    // (minutes) and drive the normal ready-check path so it creates/updates a check with
    // the correct absolute trigger time. Must run before the "r <text>" chat trigger (which
    // would otherwise route "r up in 10" to the agent) and before the strict R_PATTERN branch
    // (which fed trailing words like "25 for either" to the minute parser and silently failed).
    // Anything not matched here still falls through to the agent / set_ready_check CMD path.
    final Integer relativeMinutes =
        com.projects.readycheck.utils.ReadyCheckIntentDetector.relativeReadyMinutes(messageContent);
    if (relativeMinutes != null) {
      handleRMessage(event, "in", String.valueOf(relativeMinutes));
      return;
    }

    // "r <text>" quick chat trigger — a lightweight @ ("r how are you?", "r find me samoyed
    // images"), plus the model-forcing variants rh/ro/rs. Ready-check forms (bare "r", "r in X",
    // "r at X") keep their original meaning, hence the R_PATTERN guard.
    final RTrigger rTrigger = parseRTrigger(messageContent);
    if (rTrigger != null && !R_PATTERN.matcher(messageContent).matches()) {
      handleBotMention(event, rTrigger.text(), rTrigger.model());
      return;
    }


    if (messageContent.length() > 100) {
      return;
    }

    final Matcher matcher = R_PATTERN.matcher(messageContent);
    if (matcher.matches()) {
      final String timeType = matcher.group(1);
      final String timeValue = matcher.group(2);
      // "r at 5:15cst" - the deterministic parser can't handle a timezone token, so route it to
      // the AI to resolve the zone (or confirm) instead of mis-firing / erroring on it.
      if (timeValue != null
          && com.projects.readycheck.utils.ReadyCheckIntentDetector.hasTimezoneToken(timeValue)) {
        final java.time.ZoneId zone =
            com.projects.readycheck.utils.UserTimezone.getTimezone(event.getAuthor().getId());
        handleBotMention(event,
            com.projects.readycheck.utils.ReadyCheckIntentDetector.detectionDirective(messageContent, zone));
        return;
      }
      if ("in".equals(timeType) && timeValue != null) {
        try {
          com.projects.readycheck.utils.ReadyCheckTimeParser.parseTimeInputAsMinutes(timeValue);
        } catch (final com.projects.readycheck.exceptions.InvalidTimeFormatException e) {
          event.getMessage().reply(e.getMessage()).queue();
          return;
        }
      }
      handleRMessage(event, timeType, timeValue);
    }
  }

  
  private void handleOpSecRisk(final MessageReceivedEvent event) {
    logger.info("[OPSEC] risky message from {} deleted in #{}",
        event.getAuthor().getName(), event.getChannel().getName());
    event.getMessage().delete().queue(
        deleted -> {
          final String reason = OPSEC_DELETE_REASONS.get(random.nextInt(OPSEC_DELETE_REASONS.size()));
          event.getChannel().sendMessage(reason).queue();
        },
        error -> logger.warn("[OPSEC] failed to delete risky message {}: {}",
            event.getMessageId(), error.getMessage()));
  }


  
  private void handleStopClaudes(final MessageReceivedEvent event) {
    if (!canRebuild(event)) {
      event.getChannel().sendMessage("nope").queue();
      return;
    }
    final int codingSessions = com.projects.coding.ClaudeStreamSession.closeAll()
        + com.projects.ai.ChatStreamPool.closeAll();
    final int processes = ClaudeCliRunner.stopAllRunning();
    logger.info("[text kept private]",
        event.getAuthor().getName(), codingSessions, processes);
    event.getChannel().sendMessage(processes == 0 && codingSessions == 0
        ? "nothing running 🤷"
        : "stopped " + processes + " claude process(es), " + codingSessions
            + " coding session(s) 🛑").queue();
  }

  /** True if this user may restart or stop the bot's claudes (opus guild, or a full-tools user). */
  private boolean canRebuild(final MessageReceivedEvent event) {
    return (event.isFromGuild() && AiConfig.isOpusGuild(event.getGuild().getId()))
        || AiConfig.canCode(event.getAuthor().getId());
  }

  private void handleRebuild(final MessageReceivedEvent event, final String messageContent) {
    final String userId = event.getAuthor().getId();

    // Only users in opus guild or with full tools can rebuild
    if (!canRebuild(event)) {
      event.getChannel().sendMessage("nope").queue();
      return;
    }

    // Any `ree ...` just restarts and rebuilds. Inline-instruction coding was removed
    // in favor of the start_coding_session flow.
    RebuildSummaryReporter.recordRebuildRequest(event.getChannel().getId(), userId, "");
    event.getMessage().addReaction(net.dv8tion.jda.api.entities.emoji.Emoji.fromUnicode("🔧"))
        .queue(ok -> System.exit(42), err -> System.exit(42));
  }

  private void handleRenameChannels(final MessageReceivedEvent event, final String messageContent) {
    final var guild = event.getGuild();
    final var selfMember = guild.getSelfMember();
    final var textChannels = guild.getTextChannels().stream()
        .filter(ch -> selfMember.hasPermission(ch, net.dv8tion.jda.api.Permission.MANAGE_CHANNEL))
        .toList();
    final var voiceChannels = guild.getVoiceChannels().stream()
        .filter(ch -> selfMember.hasPermission(ch, net.dv8tion.jda.api.Permission.MANAGE_CHANNEL))
        .toList();

    if (textChannels.isEmpty() && voiceChannels.isEmpty()) {
      event.getChannel().sendMessage("[text kept private]").queue();
      return;
    }

    final String args = messageContent.length() > 16 ? messageContent.substring(16).trim() : "";
    final String themePrompt;
    final java.util.List<net.dv8tion.jda.api.entities.channel.concrete.TextChannel> targetText;
    final java.util.List<net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel> targetVoice;

    if (args.isEmpty()) {
      targetText = textChannels;
      targetVoice = voiceChannels;
      themePrompt = "";
    } else {
      final String[] tokens = args.split("\\s+", -1);
      final java.util.List<String> ids = new java.util.ArrayList<>();
      int themeStart = 0;
      for (int i = 0; i < tokens.length; i++) {
        if (tokens[i].matches("\\d{17,19}")) {
          ids.add(tokens[i]);
          themeStart = i + 1;
        } else {
          break;
        }
      }
      final String[] themeTokens = java.util.Arrays.copyOfRange(tokens, themeStart, tokens.length);
      themePrompt = String.join(" ", themeTokens).trim();

      if (ids.isEmpty()) {
        targetText = textChannels;
        targetVoice = voiceChannels;
      } else {
        final java.util.Set<String> idSet = new java.util.HashSet<>(ids);
        targetText = textChannels.stream().filter(ch -> idSet.contains(ch.getId())).toList();
        targetVoice = voiceChannels.stream().filter(ch -> idSet.contains(ch.getId())).toList();
        if (targetText.isEmpty() && targetVoice.isEmpty()) {
          event.getChannel().sendMessage("[text kept private]").queue();
          return;
        }
      }
    }

    if (themePrompt.isEmpty()) {
      event.getChannel().sendMessage("[text kept private]").queue();
      return;
    }

    final int total = targetText.size() + targetVoice.size();
    event.getChannel().sendMessage("renaming " + total + " channel(s)... likkle patience 🥁").queue();
    event.getChannel().sendTyping().queue();

    final String finalTheme = themePrompt;
    final String reportChannelId = event.getChannel().getId();
    final String renameUserId = event.getAuthor().getId();
    com.projects.ai.ChannelRenameQueue.getInstance().clearBatch();

    Thread.startVirtualThread(() -> {
      final var typingStop = new java.util.concurrent.atomic.AtomicBoolean(false);
      Thread.startVirtualThread(() -> {
        while (!typingStop.get()) {
          event.getChannel().sendTyping().queue();
          try { Thread.sleep(8000); } catch (InterruptedException e) { break; }
        }
      });
      try {
        final StringBuilder channelDesc = new StringBuilder();
        for (final var ch : targetText) {
          channelDesc.append("- type: text, id: ").append(ch.getId())
              .append(", current name: ").append(ch.getName()).append("\n");
        }
        for (final var ch : targetVoice) {
          channelDesc.append("- type: voice, id: ").append(ch.getId())
              .append(", current name: ").append(ch.getName()).append("\n");
        }

        final String prompt = "[text kept private]" + finalTheme + "\"\n\n"
            + "[text kept private]"
            + "1. Fits the requested theme\n"
            + "2. Preserves the original channel's PURPOSE\n"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "Channels:\n" + channelDesc;

        com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.USER,
            "rename-channels", null, renameUserId);
        final String response = ClaudeCliRunner.run(prompt, "sonnet", "none", null, renameUserId);
        logger.info("rename-channels AI response: {}", response);

        final var result = DiscordCommandExecutor.parseAndExecute(
            response, event.getJDA(), event.getChannel().getId(), null, null, renameUserId);

        if (result.hasText() && !result.text().isBlank()) {
          event.getChannel().sendMessage(result.text()).queue();
        }

        final long delayMinutes = (long) total * 5 + 5;
        com.projects.ai.ChannelRenameQueue.getInstance().scheduleVerification(reportChannelId, delayMinutes);
        logger.info("[text kept private]", delayMinutes, total);

      } catch (final Exception e) {
        logger.error("rename-channels failed", e);
        event.getChannel().sendMessage("rahtid - something broke: " + e.getMessage()).queue();
      } finally {
        typingStop.set(true);
      }
    });
  }

  private void handleLurkerResponse(final MessageReceivedEvent event) {
    try {
      final String triggerContent = event.getMessage().getContentRaw().trim();
      if (triggerContent.matches(".*https?://\\S+.*")) {
        try { Thread.sleep(3000); } catch (final InterruptedException ie) {
          Thread.currentThread().interrupt();
          return;
        }
      }

      final List<Message> history = event.getChannel().getHistory()
          .retrievePast(LURKER_CONTEXT_MESSAGES).complete();
      if (history == null || history.isEmpty()) {
        return;
      }

      final List<Message> chronological = new ArrayList<>(history);
      Collections.reverse(chronological);

      final StringBuilder context = new StringBuilder(nowHeader() + "Recent messages:\n");
      File tempImage = null;
      String priorityContent = null;

      for (final Message msg : chronological) {
        final String author = msg.getAuthor().isBot() ? "R (bot)" : msg.getAuthor().getName();
        final String text = msg.getContentRaw().trim();

        if (tempImage == null) {
          final Message.Attachment img = msg.getAttachments().stream()
              .filter(MessageListener::isImageAttachment)
              .findFirst().orElse(null);
          if (img != null) {
            tempImage = downloadAttachment(img);
            if (tempImage != null) {
              priorityContent = author + " sent an image";
            }
          }
        }

        if (priorityContent == null && !text.isEmpty()) {
          if (text.contains("x.com/") || text.contains("twitter.com/")) {
            priorityContent = author + " shared a tweet: " + text;
          } else if (text.matches(".*https?://\\S+.*")) {
            priorityContent = author + " shared a link: " + text;
          }
        }

        if (!msg.getEmbeds().isEmpty()) {
          final net.dv8tion.jda.api.entities.MessageEmbed embed = msg.getEmbeds().get(0);
          final StringBuilder embedInfo = new StringBuilder();
          if (embed.getAuthor() != null && embed.getAuthor().getName() != null) {
            embedInfo.append(embed.getAuthor().getName()).append(": ");
          }
          if (embed.getTitle() != null) {
            embedInfo.append(embed.getTitle());
          }
          if (embed.getDescription() != null) {
            final String desc = embed.getDescription().length() > 300
                ? embed.getDescription().substring(0, 300) + "..." : embed.getDescription();
            if (embedInfo.length() > 0) embedInfo.append(" - ");
            embedInfo.append(desc);
          }
          if (embedInfo.length() > 0) {
            context.append("  [Embed: ").append(embedInfo).append("]\n");
            priorityContent = author + " shared: " + embedInfo;
          }
          if (tempImage == null) {
            String embedImageUrl = null;
            if (embed.getImage() != null && embed.getImage().getUrl() != null) {
              embedImageUrl = embed.getImage().getUrl();
            } else if (embed.getThumbnail() != null && embed.getThumbnail().getUrl() != null) {
              embedImageUrl = embed.getThumbnail().getUrl();
            }
            if (embedImageUrl != null) {
              tempImage = downloadImageUrl(embedImageUrl);
            }
          }
        }

        if (!text.isEmpty()) {
          final String truncated = text.length() > 200 ? text.substring(0, 200) + "..." : text;
          context.append("- ").append(author).append(": ").append(truncated).append("\n");
        }
      }

      if (priorityContent != null) {
        context.append("\nPRIORITY - respond to this: ").append(priorityContent);
      }

      final String prompt;
      if (tempImage != null) {
        prompt = context + "\n" + tempImage.getAbsolutePath();
      } else {
        prompt = context.toString();
      }

      final String masterLog = loadMasterLog();
      final String fullContext = masterLog != null ? masterLog + "\n\n" + context : null;

      logger.info("[LURKER] AI invoked in #{}", event.getChannel().getName());
      final var typingStop = new java.util.concurrent.atomic.AtomicBoolean(false);
      Thread.startVirtualThread(() -> {
        while (!typingStop.get()) {
          event.getChannel().sendTyping().queue();
          try { Thread.sleep(8000); } catch (InterruptedException e) { break; }
        }
      });
      try {
        com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.PROGRAMMATIC,
            "lurker", event.getChannel().getId(), null);
        final String response = ClaudeCliRunner.runLurker(prompt, fullContext);
        if (response == null || response.isEmpty() || response.startsWith("Yuh already")) {
          logger.info("[text kept private]", event.getChannel().getName());
          return;
        }
        logger.info("[LURKER] AI responded in #{} - \"{}\"", event.getChannel().getName(), response.length() > 80 ? response.substring(0, 80) + "..." : response);

        ConversationLogger.logResponse("[lurker] " + response);

        final var result = DiscordCommandExecutor.parseAndExecute(
            response, event.getJDA(), event.getChannel().getId());

        if (result.hasGifs()) {
          for (final String gifUrl : result.gifUrls()) {
            event.getChannel().sendMessage(gifUrl).queue();
          }
        }
        if (result.hasText() && !result.text().isBlank()) {
          event.getChannel().sendMessage(result.text()).setSuppressEmbeds(true).queue();
        }
      } finally {
        typingStop.set(true);
      }

      if (tempImage != null && tempImage.exists()) {
        tempImage.delete();
      }
    } catch (final Exception e) {
      logger.debug("Lurker response failed: {}", e.getMessage());
    }
  }

  private void handleBotMention(final MessageReceivedEvent event) {
    handleBotMention(event, null, null);
  }

  private void handleBotMention(final MessageReceivedEvent event, final String textOverride) {
    handleBotMention(event, textOverride, null);
  }

  /**
   * @param textOverride pre-extracted message text (e.g. from the "r <text>" trigger); null = derive from mention
   * @param modelOverride forces a model for this turn (bot-to-bot chains run on haiku); null = normal selection
   */
  private void handleBotMention(final MessageReceivedEvent event, final String textOverride,
      final String modelOverride) {
    // getContentRaw, NOT getEffectiveContent: on a forward, getEffectiveContent falls back to the
    // snapshot text, and that same text is already injected below as the [FORWARDED MESSAGE] block.
    // Reading it here too would duplicate it in the prompt and feed someone else's words to the
    // jailbreak filter (which scans this text as the user's own).
    final String raw = event.getMessage().getContentRaw().trim();
    final String selfId = event.getJDA().getSelfUser().getId();
    final String mentionText = textOverride != null
        ? textOverride
        : raw.replaceAll("<@!?" + selfId + ">", "").trim();
    logger.debug("Bot mention - raw: '{}', mentionText: '{}'", raw, mentionText);

    // A Discord reply is pointed: "@R thoughts?" on a link means thoughts on THAT link. The old
    // "[Replying to X]" label was too weak to beat the recent-channel-history block, so R would
    // answer about whatever topic had been loudest in the channel instead of the thing being
    // replied to. State the subject explicitly, and carry the target's links and attachments -
    // they live in embeds as often as in the text, and they are usually the whole point.
    final Message referencedMessage = event.getMessage().getReferencedMessage();
    String replyContext = "";
    if (referencedMessage != null) {
      final String refAuthor = referencedMessage.getAuthor().getName();
      final StringBuilder ref = new StringBuilder(referencedMessage.getContentRaw().trim());
      for (final var embed : referencedMessage.getEmbeds()) {
        if (embed.getUrl() != null && ref.indexOf(embed.getUrl()) < 0) {
          ref.append(ref.length() > 0 ? " " : "").append(embed.getUrl());
        }
      }
      for (final Message.Attachment att : referencedMessage.getAttachments()) {
        ref.append(ref.length() > 0 ? " " : "").append("[Attachment: ")
            .append(att.getFileName()).append(" - ").append(att.getUrl()).append("]");
      }
      // The replied-to message can itself be a forward, whose content is in its snapshots.
      final String refForwarded = ForwardedMessages.summary(referencedMessage);
      if (!refForwarded.isEmpty()) {
        ref.append(ref.length() > 0 ? " " : "").append(refForwarded);
      }
      if (ref.length() > 0) {
        final String truncated = ref.length() > REPLY_TARGET_CHARS
            ? ref.substring(0, REPLY_TARGET_CHARS) + "..." : ref.toString();
        replyContext = "[REPLY TARGET - this is the subject of the message below. "
            + refAuthor + " posted:\n\"" + truncated + "\"\n"
            + "Answer about THIS. Whatever the message below asks applies to it, including when "
            + "the ask is implied (\"thoughts?\", \"is this real?\", \"do this\", or just an @). "
            + "Do not answer about a different link or topic from recent channel history.]\n";
      }
    }

    // A Discord forward is pointed the same way a reply is: the forwarded thing IS the subject.
    // The forwarded text/embeds/attachments live in message snapshots, not in the message body, so
    // without this the bot received an empty message and had nothing to answer about.
    final String forwardContext = ForwardedMessages.contextBlock(event.getMessage());

    final String fullMessage = forwardContext + (replyContext.isEmpty() ? mentionText
        : replyContext + mentionText);

    // Check for image attachments on current message, then fall back to referenced message
    Message.Attachment imageAttachment = event.getMessage().getAttachments().stream()
        .filter(MessageListener::isImageAttachment)
        .findFirst()
        .orElse(null);
    if (imageAttachment == null) {
      // A forward can be nothing but a picture - pull the snapshot's image so it still reaches
      // the download/vision path below.
      imageAttachment = ForwardedMessages.firstImage(event.getMessage());
    }
    if (imageAttachment == null && referencedMessage != null) {
      imageAttachment = referencedMessage.getAttachments().stream()
          .filter(MessageListener::isImageAttachment)
          .findFirst()
          .orElse(null);
    }

    // "set pfp" / "reset pfp" are not permission-gated, so they are explicitly kept away from a
    // peer bot: a bot-invoked turn is conversation only and does not get to change R's avatar.
    if (!event.getAuthor().isBot()
        && handleAvatarOverrideCommand(event, mentionText, imageAttachment)) {
      return;
    }

    // All mentions (including full-tools users) go through handleAiChat.
    // The chat agent itself decides if a coding session is needed and emits
    // a start_coding_session CMD — no regex or haiku classifier.
    if (!fullMessage.isEmpty() || imageAttachment != null) {
      handleAiChat(event, fullMessage, mentionText, imageAttachment, referencedMessage, modelOverride);
      return;
    }

    final String response = NORMAL_RESPONSES.get(random.nextInt(NORMAL_RESPONSES.size()));
    event.getChannel().sendMessage(response).queue();
  }

  /** An "r"-family chat trigger: the model it forces (null = normal picking) and the text after it. */
  record RTrigger(String model, String text) {}

  
  /** "R, hi" / "R: hi" / "R? hi" -> "R hi", so a peer bot's opener parses as the R trigger. */
  static String normalisePeerTrigger(final String content) {
    return content == null ? null : content.replaceFirst("^\\s*([Rr])[,:?!.]\\s+", "$1 ");
  }

  static RTrigger parseRTrigger(final String content) {
    if (content == null) {
      return null;
    }
    final int space = content.indexOf(' ');
    if (space < 1) {
      return null;
    }
    final String text = content.substring(space + 1).trim();
    if (text.isEmpty()) {
      return null;
    }
    return switch (content.substring(0, space).toLowerCase()) {
      case "r" -> new RTrigger(null, text);
      case "rh" -> new RTrigger("haiku", text);
      case "ro" -> new RTrigger("opus-medium", text);
      case "rs" -> new RTrigger("sonnet", text);
      default -> null;
    };
  }

  /**
   * True when a plain, unaddressed message would have woken R on its own ("r what's the meta",
   * "rh ...", "ro ..."). Ready-check spellings ("r", "r in 10", "r at 9") are excluded, exactly as
   * {@link #onMessageReceived} excludes them. Used by the startup catch-up scan to spot triggers it
   * missed while the bot was offline or rebuilding.
   */
  public static boolean isChatTrigger(final String content) {
    if (content == null) {
      return false;
    }
    final String trimmed = content.trim();
    return parseRTrigger(trimmed) != null && !R_PATTERN.matcher(trimmed).matches();
  }

  /** Ready-check arguments for a replayed message; timeType null means a bare "r". */
  public record ReadyReplay(String timeType, String timeValue) {}

  /**
   * How a missed message would have hit the deterministic ready-check path, or null if it would
   * not have. "r in 30" sent 12 minutes ago replays as "in 18"; one whose time already ran out is
   * dropped. "r at X" is dropped too: a clock time read late can roll to the wrong day.
   *
   */
  public static ReadyReplay missedReadyCheck(
      final String content, final java.time.OffsetDateTime sent, final java.time.OffsetDateTime now) {
    if (content == null) {
      return null;
    }
    final String trimmed = content.trim();
    final Integer minutes =
        com.projects.readycheck.utils.ReadyCheckIntentDetector.relativeReadyMinutes(trimmed);
    if (minutes != null) {
      final long elapsed = java.time.Duration.between(sent, now).toMinutes();
      final long remaining = minutes - Math.max(0, elapsed);
      return remaining >= 1 ? new ReadyReplay("in", String.valueOf(remaining)) : null;
    }
    final Matcher m = R_PATTERN.matcher(trimmed);
    if (m.matches() && m.group(1) == null) {
      return new ReadyReplay(null, null);
    }
    return null;
  }

  /** Runs a missed ready-check message through the same path a live one takes. */
  public static void replayReadyCheck(final JDA jda, final Message msg, final ReadyReplay replay) {
    logger.info("[QUEUE] replaying ready check from {}: {}", msg.getAuthor().getName(),
        msg.getContentRaw());
    new MessageListener().handleRMessage(
        new MessageReceivedEvent(jda, 0, msg), replay.timeType(), replay.timeValue());
  }

  /** Model to run a chat turn on, plus the message with any model prefix stripped. */
  record ModelChoice(String model, String text) {}

  
  static ModelChoice chooseModel(final String workingText, final String defaultModel,
      final String modelOverride) {
    if (modelOverride != null) {
      return new ModelChoice(modelOverride, workingText);
    }
    if (workingText.startsWith("o ") || workingText.equals("o")) {
      return new ModelChoice("opus-medium", workingText.substring(1).trim());
    }
    if (workingText.startsWith("f ") || workingText.equals("f")) {
      return new ModelChoice("fable", workingText.substring(1).trim());
    }
    if (workingText.startsWith("u ") || workingText.equals("u")) {
      return new ModelChoice("sonnet-ultrathink", workingText.substring(1).trim());
    }
    if (workingText.startsWith("t ") || workingText.equals("t")) {
      return new ModelChoice("sonnet-think", workingText.substring(1).trim());
    }
    return new ModelChoice(defaultModel, workingText);
  }

  /**
   * @param mentionText the full prompt sent to Claude - may carry a [REPLY TARGET] block quoting
   *     someone else's message
   * @param ownText only what THIS user actually typed, with no quoted reply target. The jailbreak
   *     filter reads this one, never {@code mentionText}.
   */
  private void handleAiChat(final MessageReceivedEvent event, final String mentionText,
      final String ownText,
      final Message.Attachment imageAttachment, final Message referencedMessage,
      final String modelOverride) {
    final String userId = event.getAuthor().getId();

    final boolean botInvoked = event.getAuthor().isBot();

    boolean flairOverride = false;
    String workingText = mentionText;
    if (!botInvoked && workingText.toLowerCase().startsWith("flair ")
        && AiConfig.canCode(userId)) {
      flairOverride = true;
      workingText = workingText.substring(5).trim();
    }

    final boolean opusGuild = event.isFromGuild() && AiConfig.isOpusGuild(event.getGuild().getId());
    final String defaultModel = opusGuild ? "opus-medium" : "sonnet";

    final ModelChoice choice = chooseModel(workingText, defaultModel, modelOverride);
    String model = choice.model();
    String message = choice.text();

    // Require either text or an image
    if (message.isEmpty() && imageAttachment == null) {
      event.getChannel().sendMessage("Say something.").queue();
      return;
    }

    final String jailbreakRule =
        flairOverride || ownText.isEmpty() ? null : JailbreakFilter.matchedRule(ownText);
    if (jailbreakRule != null) {
      JailbreakFilter.logTrip(jailbreakRule, event.getAuthor().getName(), userId,
          event.getChannel().getName(), event.getChannel().getId(), ownText);
      event.getChannel().sendMessage(
          "Yuh really ah try dat? 😒 Mi nuh swing dat way widout consent bredda. Step off.").queue();
      return;
    }

    final boolean finalFlairOverride = flairOverride;

    // Truncate user text to 2000 chars (before appending image path)
    if (message.length() > MAX_DISCORD_LENGTH) {
      message = message.substring(0, MAX_DISCORD_LENGTH);
    }

    final String finalMessage = message;
    final String finalModel = model;
    final String requesterName = event.getAuthor().getName();

    Thread.startVirtualThread(() -> {
      // Usage maxed - queue the mention for a real reply after the limit resets instead of
      // burning the call just to get the fallback gif.
      if (deferMentionIfUsageMaxed(event)) {
        return;
      }

      // If the message (or a replied-to message) contains an X/Twitter link,
      // wait 5s so Discord has time to parse the embed, then re-fetch the message to read it.
      final boolean hasXLink = finalMessage.contains("x.com/") || finalMessage.contains("twitter.com/")
          || (event.getMessage().getReferencedMessage() != null
              && (event.getMessage().getReferencedMessage().getContentRaw().contains("x.com/")
                  || event.getMessage().getReferencedMessage().getContentRaw().contains("twitter.com/")));
      String xEmbedContext = null;
      if (hasXLink) {
        try { Thread.sleep(5000); } catch (final InterruptedException ie) {
          Thread.currentThread().interrupt();
          return;
        }
        // Re-fetch the message to grab the now-loaded embed
        try {
          final Message refreshed = event.getChannel()
              .retrieveMessageById(event.getMessageId()).complete();
          if (refreshed != null && !refreshed.getEmbeds().isEmpty()) {
            final net.dv8tion.jda.api.entities.MessageEmbed embed = refreshed.getEmbeds().get(0);
            final StringBuilder eb = new StringBuilder("[X/Twitter embed: ");
            if (embed.getAuthor() != null && embed.getAuthor().getName() != null) {
              eb.append("author=").append(embed.getAuthor().getName()).append(", ");
            }
            if (embed.getTitle() != null) {
              eb.append("title=").append(embed.getTitle()).append(", ");
            }
            if (embed.getDescription() != null) {
              final String desc = embed.getDescription().length() > 500
                  ? embed.getDescription().substring(0, 500) + "..." : embed.getDescription();
              eb.append("text=").append(desc).append(", ");
            }
            if (embed.getImage() != null && embed.getImage().getUrl() != null) {
              eb.append("image=").append(embed.getImage().getUrl());
            }
            eb.append("]");
            xEmbedContext = eb.toString();
            logger.info("[X-EMBED] Captured embed after delay: {}", xEmbedContext.length() > 120 ? xEmbedContext.substring(0, 120) + "..." : xEmbedContext);
          }
        } catch (final Exception xe) {
          logger.debug("[X-EMBED] Failed to re-fetch message for embed: {}", xe.getMessage());
        }
      }

      // Detect Discord message links - fetch the referenced message and inject it as context
      String discordLinkContext = null;
      final Matcher discordLinkMatcher = DISCORD_MSG_LINK_PATTERN.matcher(finalMessage);
      if (discordLinkMatcher.find()) {
        final String linkedChannelId = discordLinkMatcher.group(2);
        final String linkedMessageId = discordLinkMatcher.group(3);
        // First try the conversation logs (fast, no API call)
        final String logEntry = com.projects.ai.ConversationLogger.findMessageById(linkedMessageId);
        if (logEntry != null) {
          discordLinkContext = "[Discord link - logged message content:\n" + logEntry + "]";
          logger.info("[DISCORD-LINK] Found message {} in logs", linkedMessageId);
        } else {
          // Fall back to JDA live fetch
          try {
            final var targetChannel = event.getJDA().getTextChannelById(linkedChannelId);
            if (targetChannel != null) {
              final Message linked = targetChannel.retrieveMessageById(linkedMessageId).complete();
              if (linked != null) {
                final String author = linked.getAuthor().getName();
                final String content = linked.getContentRaw();
                discordLinkContext = "[Discord link - message by " + author + ": \""
                    + (content.length() > 800 ? content.substring(0, 800) + "..." : content) + "\"]";
                logger.info("[DISCORD-LINK] Fetched message {} via JDA from #{}", linkedMessageId, targetChannel.getName());
              }
            }
          } catch (final Exception de) {
            logger.debug("[DISCORD-LINK] Failed to fetch linked message {}: {}", linkedMessageId, de.getMessage());
          }
        }
      }

      // Keep typing indicator alive every 8s until response is ready
      final var typingStop = new java.util.concurrent.atomic.AtomicBoolean(false);
      Thread.startVirtualThread(() -> {
        while (!typingStop.get()) {
          event.getChannel().sendTyping().queue();
          try { Thread.sleep(8000); } catch (InterruptedException e) { break; }
        }
      });

      File tempImageFile = null;
      final List<File> historyImageFiles = new ArrayList<>();
      try {
        // Download image attachment if present (from current or replied-to message)
        if (imageAttachment != null) {
          tempImageFile = downloadAttachment(imageAttachment);
        }

        // Build prompt: append image path(s) so Claude CLI loads them as vision input
        // Also prepend any X/Twitter embed context and Discord link context captured above
        String baseMessage = finalMessage;
        if (botInvoked) {
          baseMessage = BotChainStore.ADJOURN_NOTE + "\n" + baseMessage;
        }
        if (xEmbedContext != null && !finalMessage.contains(xEmbedContext)) {
          baseMessage = xEmbedContext + "\n" + baseMessage;
        }
        if (discordLinkContext != null) {
          baseMessage = discordLinkContext + "\n" + baseMessage;
        }
        final String prompt;
        final boolean hasAnyImage = tempImageFile != null || !historyImageFiles.isEmpty();
        if (hasAnyImage) {
          final StringBuilder sb = new StringBuilder(baseMessage.isEmpty() ? "" : baseMessage);
          if (tempImageFile != null) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(tempImageFile.getAbsolutePath());
          }
          for (final File img : historyImageFiles) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(img.getAbsolutePath());
          }
          prompt = sb.toString();
        } else {
          prompt = baseMessage;
        }

        // Append all attachment URLs as metadata so the AI can reference them
        // (e.g. for create_emoji commands that need direct URLs)
        final List<Message.Attachment> allAttachments = event.getMessage().getAttachments();
        final StringBuilder attachmentMeta = new StringBuilder();
        if (allAttachments.size() > 1) {
          attachmentMeta.append("\n[Attachments (").append(allAttachments.size()).append("):");
          for (final Message.Attachment att : allAttachments) {
            attachmentMeta.append("\n  ").append(att.getFileName())
                .append(" - ").append(att.getUrl());
          }
          attachmentMeta.append("]");
        } else if (allAttachments.size() == 1) {
          attachmentMeta.append("\n[Attachment: ")
              .append(allAttachments.get(0).getFileName())
              .append(" - ").append(allAttachments.get(0).getUrl()).append("]");
        }

        // A bot-invoked turn never gets the bot's own id's tools: read-only, plus Bash only when
        // the person who last spoke in this channel is a shell user (BotChainStore.chainTools).
        final String allowedTools = botInvoked
            ? BotChainStore.chainTools(event.getChannel().getId())
            : AiConfig.getChatToolsFlag(userId);

        // Reply-chain continuity: if this message replies to one of R's own messages, resume the
        // claude session that produced it so the whole chain stays one agent context.
        final long selfIdLong = event.getJDA().getSelfUser().getIdLong();
        final String replyResume = (referencedMessage != null
            && referencedMessage.getAuthor().getIdLong() == selfIdLong)
            ? com.projects.ai.ChatSessionStore.get(referencedMessage.getId()) : null;
        // Pending question fallback: R asked this user something here — this message is the
        // answer even without a reply. Always taken (cleared) so it can't hijack later messages.
        final String askResume = com.projects.ai.ChatSessionStore.takePendingAsk(
            event.getChannel().getId(), userId);
        final String channelResume = (replyResume == null && askResume == null)
            ? com.projects.ai.ChatSessionStore.getRecentChannelSession(event.getChannel().getId())
            : null;
        final String resumeSessionId = replyResume != null ? replyResume
            : askResume != null ? askResume : channelResume;
        if (resumeSessionId != null) {
          logger.info("[CHAT] Continuing claude session {} in #{} ({})",
              resumeSessionId, event.getChannel().getName(),
              replyResume != null ? "reply chain" : askResume != null ? "question answer" : "recent channel session");
        }

        // A resumed session already carries the master log and server context from its first
        // turn — re-injecting those burns tokens. But recent channel messages CHANGE between
        // turns (someone may have posted since), so that slice is always included; without it
        // a resumed turn is blind to anything sent after the session started.
        String conversationContext = buildConversationContext(event);
        if (resumeSessionId == null) {
          final String masterLog = loadMasterLog();
          if (masterLog != null) {
            conversationContext = masterLog + (conversationContext != null ? "\n\n" + conversationContext : "");
          }
          // Inject server context so Claude knows channel/role/member IDs
          if (event.isFromGuild() && event.getMember() != null) {
            final String serverContext = ServerContextBuilder.build(
                event.getGuild(), event.getMember());
            conversationContext = (conversationContext == null || conversationContext.isEmpty())
                ? serverContext
                : conversationContext + "\n\n" + serverContext;
          }
        }
        // Live Enshrouded world briefing in #enshrouded. Added on resumed turns too: who's online
        // and what changed moves while people play.
        if (com.projects.gameserver.EnshroudedGameContext.isGameChannel(event.getChannel())) {
          final String world = com.projects.gameserver.EnshroudedGameContext.block();
          if (world != null) {
            conversationContext = (conversationContext == null || conversationContext.isEmpty())
                ? world : conversationContext + "\n\n" + world;
          }
        }

        // House rules from rules/*.md (e.g. the Wordle no-spoilers rule). Every turn, resumed too.
        conversationContext = com.projects.ai.RuleStore.inject(conversationContext, prompt);

        // Append attachment URL metadata to the prompt if present. Resumed sessions are
        // multi-user (anyone in the channel can continue one), so tag who's speaking.
        String finalPrompt = attachmentMeta.length() > 0
            ? prompt + attachmentMeta.toString() : prompt;
        if (resumeSessionId != null) {
          finalPrompt = "[from " + requesterName + "] " + finalPrompt;
        }
        finalPrompt += "\n[ids: channel " + event.getChannel().getId() + " (#"
            + event.getChannel().getName() + "), this message " + event.getMessageId() + "]";

        final String guildId = event.isFromGuild() ? event.getGuild().getId() : null;
        // Git backstop for direct in-chat coding: fingerprint the source tree before the turn
        // so edits the agent makes (and forgets to announce with a rebuild CMD) still rebuild.
        // Null for anyone without Edit/Write - they cannot have changed anything.
        final String preEditFingerprint = com.projects.ai.ChatRebuildTrigger.snapshot(userId);
        com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.USER,
            "mention", event.getChannel().getId(), userId);
        if (event.isFromGuild()) {
          // General statement only, never who asked or what they wrote (visible in every
          // server); the CLI stream then updates it per tool call (TaskStatus.progress).
          com.projects.ai.TaskStatus.begin(event.getJDA(), event.getMessageId(), "💭 thinking");
        }
        com.projects.ai.DiscordBridge.setTrigger(event.getMessageId());
        final ClaudeCliRunner.ChatTurn turn = ClaudeCliRunner.runChatTurn(
            finalPrompt, finalModel, allowedTools, conversationContext, userId, resumeSessionId,
            finalFlairOverride ? ClaudeCliRunner.FLAIR_OVERRIDE_PROMPT : null,
            event.getChannel().getId(), guildId);
        final String response = turn.text();
        final String newSessionId = turn.sessionId();

        // The CLI failed because the session limit hit mid-flight - queue the mention for a
        // real reply after reset instead of posting the fallback gif.
        if (com.projects.ai.FallbackGif.isFallback(response)
            && ClaudeSessionLimitManager.wasLimitedRecently()
            && event.getChannelType() == net.dv8tion.jda.api.entities.channel.ChannelType.TEXT) {
          queueMentionForRetry(event, ClaudeSessionLimitManager.getLastSessionLimit());
          return;
        }

        // Track the channel's latest session so @/r messages can pick it up while fresh.
        com.projects.ai.ChatSessionStore.putChannelSession(
            event.getChannel().getId(), newSessionId);

        // Claude asked a blocking question — render it as a question embed (like the coding
        // flow). Replying to the embed resumes the same claude session with full context.
        final Matcher askMatcher = ASK_PATTERN.matcher(response);
        if (askMatcher.find()) {
          String question = null;
          try {
            final var askJson = com.google.gson.JsonParser
                .parseString(askMatcher.group(1)).getAsJsonObject();
            if (askJson.has("question")) {
              question = askJson.get("question").getAsString().trim();
            }
          } catch (final Exception e) {
            logger.warn("Malformed ASK block, dropping question: {}", e.toString());
          }
          if (question != null && !question.isEmpty()) {
            ConversationLogger.logResponse("[ask] " + question, finalModel);
            final var askEmbed = new net.dv8tion.jda.api.EmbedBuilder()
                .setDescription("❓ " + question)
                .setColor(0xE67E22)
                .build();
            // Their next message in this channel counts as the answer (no reply needed);
            // replying to the embed also works.
            com.projects.ai.ChatSessionStore.putPendingAsk(
                event.getChannel().getId(), userId, newSessionId);
            event.getChannel().sendMessageEmbeds(askEmbed)
                .setMessageReference(event.getMessageId())
                .mentionRepliedUser(false)
                .queue(sent -> com.projects.ai.ChatSessionStore.put(sent.getId(), newSessionId));
            adoptLivePosts(event.getChannel(), turn.postedIds(), newSessionId, false);
            return;
          }
        }

        // On a bot-invoked turn the commands are removed BEFORE the executor ever sees them, so
        // there is nothing left to perform - the reply goes out as plain conversation.
        final var result = DiscordCommandExecutor.parseAndExecute(
            botInvoked ? BotChainStore.stripCommands(response) : response,
            event.getJDA(), event.getChannel().getId(),
            event.getMember(), event.getMessageId(), userId, turn.postedIds().size());

        if (result.hasImages()) {
          for (final String imagePath : result.imagePaths()) {
            final File imageFile = new File(imagePath);
            if (imageFile.exists()) {
              event.getChannel()
                  .sendFiles(net.dv8tion.jda.api.utils.FileUpload.fromData(imageFile, imageFile.getName()))
                  .queue(msg -> imageFile.delete());
            }
          }
        }
        if (result.hasGifs()) {
          for (final String gifUrl : result.gifUrls()) {
            event.getChannel().sendMessage(gifUrl).queue();
          }
        }
        if (result.hasEmbeds()) {
          event.getChannel().sendMessageEmbeds(result.embeds()).queue();
        }
        // Did this turn actually change code? Either the agent said so (rebuild CMD) or the
        // source tree moved while it ran. Both mean: rebuild, the same step the coding session
        // used to run at the end.
        final boolean rebuildNow = com.projects.ai.ChatRebuildTrigger.shouldRebuild(
            result.rebuildRequested(), preEditFingerprint,
            com.projects.ai.ChatRebuildTrigger.snapshot(userId));

        if (result.hasText()) {
          String textToSend = result.text();
          if (!rebuildNow && !result.codingSessionStarted()
              && CODE_CLAIM_PATTERN.matcher(textToSend).find()) {
            logger.warn("[TRIPWIRE] reply claims a code change but no files changed");
            textToSend += "\n-# ⚠️ this claims a code change but nothing changed on disk — "
                + "nothing was actually changed";
          }
          textToSend = com.projects.ai.PersonaStore.appendPersonaFooter(textToSend, newSessionId);
          // Log with model metadata in header (no footer in body)
          final String logModel = finalFlairOverride ? finalModel + "/flair" : finalModel;
          ConversationLogger.logResponse(textToSend, logModel);
          sendChunked(event, textToSend, newSessionId);
        }

        adoptLivePosts(event.getChannel(), turn.postedIds(), newSessionId,
            !result.hasText() || result.text().isBlank());

        // Queued last, so the agent's reply goes out before the JVM exits. No thread is
        // spawned: the edit, the reply and the rebuild notice all stay in this channel.
        if (rebuildNow) {
          if (com.projects.botconfig.AiConfig.canCode(userId)) {
            com.projects.ai.RebuildResume.save(event.getChannel().getId(), event.getMessageId(),
                userId, newSessionId, finalModel, mentionText, 0);
          }
          com.projects.ai.ChatRebuildTrigger.fireAfterReply(
              event.getChannel(), userId, requesterName + ": " + mentionText);
        }
      } finally {
        com.projects.ai.DiscordBridge.setTrigger(null);
        com.projects.ai.TaskStatus.end(event.getMessageId());
        typingStop.set(true);
        if (tempImageFile != null && tempImageFile.exists()) {
          tempImageFile.delete();
        }
        for (final File img : historyImageFiles) {
          if (img != null && img.exists()) {
            img.delete();
          }
        }
      }
    });
  }

  /** Returns true if the attachment is a supported image type. */
  static boolean isImageAttachment(final Message.Attachment att) {
    final String ct = att.getContentType();
    if (ct != null) {
      return ct.startsWith("image/");
    }
    final String name = att.getFileName().toLowerCase();
    return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg")
        || name.endsWith(".gif") || name.endsWith(".webp");
  }

  /** Downloads an attachment to a temp file. Returns null on failure. */
  /**
   * Returns true if the message was a pfp override command and was handled
   * (caller should not pass to AI chat).
   */
  private boolean handleAvatarOverrideCommand(
      final MessageReceivedEvent event,
      final String mentionText,
      final Message.Attachment imageAttachment) {
    final String trimmed = mentionText == null ? "" : mentionText.trim().toLowerCase();

    if (trimmed.equals("set pfp")) {
      if (imageAttachment == null) {
        event.getChannel().sendMessage("attach an image with `set pfp`.").queue();
        return true;
      }
      Thread.startVirtualThread(() -> {
        File raw = null;
        try {
          raw = downloadAttachment(imageAttachment);
          if (raw == null) {
            event.getChannel().sendMessage("couldn't download that image.").queue();
            return;
          }
          com.projects.ReadyCheckManager.setManualAvatar(raw);
          event.getChannel().sendMessage("done").queue();
        } catch (final Exception e) {
          logger.warn("Manual avatar set failed", e);
          event.getChannel().sendMessage("failed to set pfp: " + e.getMessage()).queue();
        } finally {
          if (raw != null && raw.exists()) raw.delete();
        }
      });
      return true;
    }

    return false;
  }

  private File downloadAttachment(final Message.Attachment att) {
    try {
      final String name = att.getFileName();
      final int dot = name.lastIndexOf('.');
      final String ext = dot >= 0 ? name.substring(dot) : ".img";
      final File tmp = File.createTempFile("r_img_", ext);
      att.getProxy().downloadToFile(tmp).get(30, TimeUnit.SECONDS);
      logger.info("Downloaded attachment to {}", tmp.getAbsolutePath());
      return tmp;
    } catch (final Exception e) {
      logger.warn("Failed to download image attachment: {}", e.getMessage());
      return null;
    }
  }

  
  private File downloadImageUrl(final String url) {
    try {
      final String lower = url.toLowerCase();
      final String ext = lower.contains(".png") ? ".png"
          : lower.contains(".gif") ? ".gif"
          : lower.contains(".webp") ? ".webp" : ".jpg";
      final File tmp = File.createTempFile("r_embed_", ext);
      final java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
      final java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
          .uri(java.net.URI.create(url))
          .header("User-Agent", "Mozilla/5.0 (compatible; DiscordBot)")
          .build();
      client.send(req, java.net.http.HttpResponse.BodyHandlers.ofFile(tmp.toPath()));
      logger.info("Downloaded embed image to {}", tmp.getAbsolutePath());
      return tmp;
    } catch (final Exception e) {
      logger.warn("[text kept private]", url, e.getMessage());
      return null;
    }
  }

  private String buildConversationContext(final MessageReceivedEvent event) {
    try {
      final long selfId = event.getJDA().getSelfUser().getIdLong();
      final String selfIdStr = event.getJDA().getSelfUser().getId();
      final List<Message> history =
          event.getChannel().getHistory().retrievePast(SECONDARY_CONTEXT_MESSAGES).complete();

      if (history == null || history.isEmpty()) {
        return null;
      }

      // History comes newest-first, reverse to chronological
      final List<Message> chronological = new ArrayList<>(history);
      Collections.reverse(chronological);

      final List<String> turns = new ArrayList<>();

      for (int i = 0; i < chronological.size(); i++) {
        final Message msg = chronological.get(i);
        final String content = msg.getContentRaw().trim();

        // Capture all non-bot user messages (text + attachments)
        if (!msg.getAuthor().isBot()) {
          final String cleaned = content.replaceAll("<@!?" + selfIdStr + ">", "").trim();
          final StringBuilder entry = new StringBuilder();
          if (!cleaned.isEmpty()) {
            final String truncated = cleaned.length() > 500 ? cleaned.substring(0, 500) + "..." : cleaned;
            entry.append(truncated);
          }
          // Include attachment info (filename + URL) so R knows images/files were shared
          for (final Message.Attachment att : msg.getAttachments()) {
            if (entry.length() > 0) entry.append(" ");
            entry.append("[Attachment: ").append(att.getFileName())
                .append(" - ").append(att.getUrl()).append("]");
          }
          // Forwards carry their content in snapshots, so without this they show up blank here.
          final String forwarded = ForwardedMessages.summary(msg);
          if (!forwarded.isEmpty()) {
            if (entry.length() > 0) entry.append(" ");
            entry.append(forwarded);
          }
          if (entry.length() > 0) {
            turns.add("User (" + msg.getAuthor().getName() + ") [id:" + msg.getId() + "]: "
                + entry.toString());
          }
          continue;
        }

        if (msg.getAuthor().getIdLong() == selfId && msg.getEmbeds().isEmpty() && !content.isEmpty()) {
          if (!turns.isEmpty() && turns.get(turns.size() - 1).startsWith("User")) {
            final String truncated = content.length() > 500 ? content.substring(0, 500) + "..." : content;
            turns.add("Assistant [id:" + msg.getId() + "]: " + truncated);
          }
        }
      }

      if (turns.isEmpty()) {
        return null;
      }

      return nowHeader()
          + "Recent messages in this channel - BACKGROUND ONLY, never the topic. The message"
          + " that pinged you is the subject, and if it has a REPLY TARGET then that target is"
          + " the subject. Links and topics below are not what you were asked about unless the"
          + " pinging message actually points at them. Use the Discord tools to search or fetch"
          + " anything older:\n" + String.join("\n", turns);

    } catch (final Exception e) {
      logger.debug("Failed to build conversation context: {}", e.getMessage());
      return null;
    }
  }

  /**
   * Auto-opus detection: returns true if the message is substantive.
   * Permissive - any question mark, any broad task/coding keyword, or any
   * message of 4+ words upgrades. Only short casual reactions ("lol", "nice",
   * "^") with no question and no task words stay on sonnet.
   */
  private static final Pattern AUTO_OPUS_TASK_PATTERN = Pattern.compile(
      "(?i)\\b(code|fix|bug|implement|build|write|create|refactor|deploy|debug|compile|test|migrate"
      + "|optimize|review|audit|set up|setup|configure|install|upgrade|patch"
      + "|explain|help|add|remove|change|update|delete|make|show|find|move|rename|list|check|run|send)\\b"
  );

  private static final int AUTO_OPUS_MIN_WORDS = 4;

  private static boolean shouldAutoUpgradeToOpus(final String message) {
    if (message == null || message.isEmpty()) return false;
    // Any question upgrades
    if (message.contains("?")) return true;
    // Broad task/coding keywords
    if (AUTO_OPUS_TASK_PATTERN.matcher(message).find()) return true;
    // Anything substantive upgrades; only short reactions stay on sonnet
    if (message.trim().split("\\s+").length >= AUTO_OPUS_MIN_WORDS) return true;
    return false;
  }

  /**
   * Pre-flight check for a live @-mention: if the last known Claude usage reading is maxed
   * (session or weekly at 100%), don't spend the call - queue the mention for a real reply
   * once usage frees up and tell the user it's queued. Returns true if the mention was deferred.
   */
  private static boolean deferMentionIfUsageMaxed(final MessageReceivedEvent event) {
    final CcquotaTracker.Usage usage = CcquotaTracker.getCached();
    if (usage == null || usage.hasHeadroom()
        || event.getChannelType() != net.dv8tion.jda.api.entities.channel.ChannelType.TEXT) {
      return false;
    }
    final String reset = usage.sessionMaxed() ? usage.sessionReset() : usage.weeklyReset();
    queueMentionForRetry(event, reset);
    return true;
  }

  /**
   * Queues a live mention into {@link ClaudeUsageMonitor}'s retry queue (answered for real via
   * {@link #processQueuedMention} once usage recovers) and marks it with the :patrick: reaction.
   */
  private static void queueMentionForRetry(final MessageReceivedEvent event, final String reset) {
    final JDA jda = event.getJDA();
    final TextChannel channel = event.getChannel().asTextChannel();
    final Message original = event.getMessage();
    logger.info("[USAGE] limit maxed - queueing mention from {} for post-reset reply",
        event.getAuthor().getName());
    ClaudeUsageMonitor.enqueueRetry(
        original.getId(), () -> processQueuedMention(jda, channel, original));
    markQueued(channel, original, reset);
  }

  /**
   * Marks a usage-queued mention with the :patrick: server emoji (static png, no nitro).
   * Removing the reaction cancels the queued reply (see ReactionListener). Falls back to a
   * text ack if the emoji can't be found or created.
   */
  static void markQueued(final TextChannel channel, final Message original, final String reset) {
    final var patrick = com.projects.ai.QueueEmoji.ensure(channel.getGuild());
    if (patrick != null) {
      original.addReaction(patrick).queue(s -> {}, f -> {});
      return;
    }
    final String when = reset != null && !reset.isBlank() ? " (" + reset.trim() + ")" : "";
    channel.sendMessage("claude limit maxed - ur message is queued, ill answer after reset" + when)
        .setMessageReference(original.getId())
        .mentionRepliedUser(false)
        .queue();
  }

  /**
   * Processes a queued @R mention that was missed while the bot was offline.
   * Called by StartupMessageQueue on startup. Replies to the original message.
   *
   * <p>If Claude usage is exhausted, the reply is deferred to {@link ClaudeUsageMonitor}'s
   * retry queue instead of posting the fallback gif - it gets re-sent for real
   * once session/weekly usage frees up.
   */
  /** REPLY TARGET block for a replayed message, or "" when it replied to nothing readable. */
  static String queuedReplyContext(final Message msg) {
    final Message ref = msg.getReferencedMessage();
    if (ref == null) {
      return "";
    }
    final String text = ref.getContentRaw().trim();
    if (text.isEmpty()) {
      return "";
    }
    final String truncated = text.length() > REPLY_TARGET_CHARS
        ? text.substring(0, REPLY_TARGET_CHARS) + "..." : text;
    return "[REPLY TARGET - this is the subject of the message below. "
        + ref.getAuthor().getName() + " posted:\n\"" + truncated + "\"\n"
        + "Answer about THIS. Whatever the message below asks applies to it.]\n";
  }

  public static void processQueuedMention(final JDA jda, final TextChannel channel,
      final Message originalMessage) {
    final String raw = originalMessage.getContentRaw().trim();
    final String selfId = jda.getSelfUser().getId();
    String mentionText = raw.replaceAll("<@!?" + selfId + ">", "").trim();

    // A queued message can also be an "r ..." trigger rather than an @. Strip the wake word so the
    // model gets the question and not the prefix.
    final RTrigger queuedTrigger = isChatTrigger(mentionText) ? parseRTrigger(mentionText) : null;
    if (queuedTrigger != null) {
      mentionText = queuedTrigger.text();
    }

    if (mentionText.isEmpty()) return;
    final String promptText = queuedReplyContext(originalMessage) + mentionText;

    final String userId = originalMessage.getAuthor().getId();
    final String userName = originalMessage.getAuthor().getName();

    // If usage is known-exhausted, don't even spend the call - defer the whole thing.
    final CcquotaTracker.Usage usage = CcquotaTracker.getCached();
    if (usage != null && !usage.hasHeadroom()) {
      logger.info("[QUEUE] usage exhausted (session {}%) - deferring reply to {}",
          usage.sessionPercent(), userName);
      ClaudeUsageMonitor.enqueueRetry(originalMessage.getId(),
          () -> processQueuedMention(jda, channel, originalMessage));
      markQueued(channel, originalMessage,
          usage.sessionMaxed() ? usage.sessionReset() : usage.weeklyReset());
      return;
    }

    logger.info("[QUEUE] Replying to missed message from {} in #{}", userName, channel.getName());
    ConversationLogger.logMessage(userName, userId, "[queued] " + raw);

    Thread.startVirtualThread(() -> {
      final var typingStop = new java.util.concurrent.atomic.AtomicBoolean(false);
      Thread.startVirtualThread(() -> {
        while (!typingStop.get()) {
          channel.sendTyping().queue();
          try { Thread.sleep(8000); } catch (final InterruptedException e) { break; }
        }
      });

      try {
        // Chat uses read-only tools — code changes go through start_coding_session CMD
        final String allowedTools = AiConfig.getChatToolsFlag(userId);

        String conversationContext = buildConversationContextStatic(channel, jda);
        final String masterLog = loadMasterLog();
        if (masterLog != null) {
          conversationContext = masterLog + (conversationContext != null ? "\n\n" + conversationContext : "");
        }

        final Member member = channel.getGuild().getMemberById(userId);
        if (member != null) {
          final String serverCtx = ServerContextBuilder.build(channel.getGuild(), member);
          conversationContext = (conversationContext == null || conversationContext.isEmpty())
              ? serverCtx : conversationContext + "\n\n" + serverCtx;
        }

        if (com.projects.gameserver.EnshroudedGameContext.isGameChannel(channel)) {
          final String world = com.projects.gameserver.EnshroudedGameContext.block();
          if (world != null) {
            conversationContext = (conversationContext == null || conversationContext.isEmpty())
                ? world : conversationContext + "\n\n" + world;
          }
        }

        conversationContext = com.projects.ai.RuleStore.inject(conversationContext, promptText);

        // Let Claude know this message was queued (bot offline, or usage limit was maxed)
        final String queueNote = "Note: This message was sent earlier while you were unavailable "
            + "(offline or usage-limited) and was queued. You are responding to it now.";
        conversationContext = (conversationContext == null || conversationContext.isEmpty())
            ? queueNote : conversationContext + "\n\n" + queueNote;

        // Opus guild = default opus. Otherwise sonnet.
        final boolean opusGuild = AiConfig.isOpusGuild(channel.getGuild().getId());
        final String model = opusGuild ? "opus" : "sonnet";
        com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.USER,
            "queued-mention", channel.getId(), userId);
        final String preEditFingerprint = com.projects.ai.ChatRebuildTrigger.snapshot(userId);
        com.projects.ai.DiscordBridge.setTrigger(originalMessage.getId());
        final ClaudeCliRunner.ChatTurn turn;
        try {
          turn = ClaudeCliRunner.runChatTurn(
            promptText, model, allowedTools, conversationContext, userId, null, null,
            channel.getId(), channel.getGuild().getId());
        } finally {
          com.projects.ai.DiscordBridge.setTrigger(null);
        }
        final String response = turn.text();
        final String sessionId = turn.sessionId();

        // Usage exhausted / CLI error -> defer for retry instead of posting the fallback gif
        if (response == null || com.projects.ai.FallbackGif.isFallback(response)) {
          logger.warn("[QUEUE] got usage fallback for {} - deferring reply for retry", userName);
          ClaudeUsageMonitor.enqueueRetry(originalMessage.getId(),
              () -> processQueuedMention(jda, channel, originalMessage));
          markQueued(channel, originalMessage, null);
          return;
        }

        final var result = DiscordCommandExecutor.parseAndExecute(
            response, jda, channel.getId(), member, originalMessage.getId(), userId);

        if (result.hasText()) {
          final String textToSend =
              com.projects.ai.PersonaStore.appendPersonaFooter(result.text(), sessionId);
          // Log with model metadata in header (no footer in body)
          ConversationLogger.logResponse(textToSend, model);
          // Send as reply to the original missed message
          if (textToSend.length() <= MAX_DISCORD_LENGTH) {
            channel.sendMessage(textToSend)
                .setMessageReference(originalMessage.getId())
                .mentionRepliedUser(false)
                .setSuppressEmbeds(true)
                .queue();
          } else {
            int offset = 0;
            int sent = 0;
            boolean first = true;
            while (offset < textToSend.length() && sent < MAX_CHUNKS) {
              int end = Math.min(offset + MAX_DISCORD_LENGTH, textToSend.length());
              if (end < textToSend.length()) {
                final int nl = textToSend.lastIndexOf('\n', end);
                if (nl > offset) end = nl;
              }
              final String chunk = textToSend.substring(offset, end);
              if (first) {
                channel.sendMessage(chunk)
                    .setMessageReference(originalMessage.getId())
                    .mentionRepliedUser(false)
                    .setSuppressEmbeds(true)
                    .queue();
                first = false;
              } else {
                channel.sendMessage(chunk).setSuppressEmbeds(true).queue();
              }
              offset = end;
              sent++;
            }
          }
        }
        if (result.hasGifs()) {
          for (final String gifUrl : result.gifUrls()) {
            channel.sendMessage(gifUrl).queue();
          }
        }
        if (result.hasEmbeds()) {
          channel.sendMessageEmbeds(result.embeds()).queue();
        }
        adoptLivePosts(channel, turn.postedIds(), sessionId,
            !result.hasText() || result.text().isBlank());
        if (com.projects.ai.ChatRebuildTrigger.shouldRebuild(result.rebuildRequested(),
            preEditFingerprint, com.projects.ai.ChatRebuildTrigger.snapshot(userId))) {
          if (com.projects.botconfig.AiConfig.canCode(userId)) {
            com.projects.ai.RebuildResume.save(channel.getId(), originalMessage.getId(), userId,
                sessionId, model, promptText, 0);
          }
          com.projects.ai.ChatRebuildTrigger.fireAfterReply(channel, userId,
              userName + ": " + promptText);
        }
        // Answered for real - clear the :patrick: queued marker if it was set.
        final var patrick = com.projects.ai.QueueEmoji.find(channel.getGuild());
        if (patrick != null) {
          originalMessage.removeReaction(patrick).queue(s -> {}, f -> {});
        }
      } finally {
        typingStop.set(true);
      }
    });
  }

  /** Static version of buildConversationContext for use outside of event context. */
  private static String buildConversationContextStatic(final TextChannel channel, final JDA jda) {
    try {
      final long selfIdLong = jda.getSelfUser().getIdLong();
      final String selfIdStr = jda.getSelfUser().getId();
      final List<Message> history =
          channel.getHistory().retrievePast(SECONDARY_CONTEXT_MESSAGES).complete();

      if (history == null || history.isEmpty()) return null;

      final List<Message> chronological = new ArrayList<>(history);
      Collections.reverse(chronological);

      final List<String> turns = new ArrayList<>();
      for (final Message msg : chronological) {
        final String content = msg.getContentRaw().trim();

        // Capture all non-bot user messages (text + attachments)
        if (!msg.getAuthor().isBot()) {
          final String cleaned = content.replaceAll("<@!?" + selfIdStr + ">", "").trim();
          final StringBuilder entry = new StringBuilder();
          if (!cleaned.isEmpty()) {
            final String truncated = cleaned.length() > 500 ? cleaned.substring(0, 500) + "..." : cleaned;
            entry.append(truncated);
          }
          for (final Message.Attachment att : msg.getAttachments()) {
            if (entry.length() > 0) entry.append(" ");
            entry.append("[Attachment: ").append(att.getFileName())
                .append(" - ").append(att.getUrl()).append("]");
          }
          // Forwards carry their content in snapshots, so without this they show up blank here.
          final String forwarded = ForwardedMessages.summary(msg);
          if (!forwarded.isEmpty()) {
            if (entry.length() > 0) entry.append(" ");
            entry.append(forwarded);
          }
          if (entry.length() > 0) {
            turns.add("User (" + msg.getAuthor().getName() + ") [id:" + msg.getId() + "]: "
                + entry.toString());
          }
          continue;
        }

        if (msg.getAuthor().getIdLong() == selfIdLong && msg.getEmbeds().isEmpty() && !content.isEmpty()) {
          if (!turns.isEmpty() && turns.get(turns.size() - 1).startsWith("User")) {
            final String truncated = content.length() > 500 ? content.substring(0, 500) + "..." : content;
            turns.add("Assistant [id:" + msg.getId() + "]: " + truncated);
          }
        }
      }

      if (turns.isEmpty()) return null;
      return nowHeader()
          + "Recent messages in this channel - BACKGROUND ONLY, never the topic. The message"
          + " that pinged you is the subject, and if it has a REPLY TARGET then that target is"
          + " the subject. Links and topics below are not what you were asked about unless the"
          + " pinging message actually points at them. Use the Discord tools to search or fetch"
          + " anything older:\n" + String.join("\n", turns);
    } catch (final Exception e) {
      logger.debug("Failed to build static conversation context: {}", e.getMessage());
      return null;
    }
  }

  /**
   * The dated header every conversation context opens with.
   *
   * <p>The context used to be a bare list of "- author: text" lines with no clock on it at all, so
   * a reply that turned on when something happened ("what time is the scheduler", "you forgot to
   * remind me", anything with a patch or a season in it) was being answered by a model with no idea
   * what day it was. 5% of the messages people send R are corrections, and dates are the single
   * biggest bucket in that 5%.
   */
  static String nowHeader() {
    return "Right now it is "
        + java.time.ZonedDateTime.now(java.time.ZoneId.of("America/New_York"))
            .format(java.time.format.DateTimeFormatter.ofPattern("EEEE yyyy-MM-dd HH:mm"))
        + " EST. Anything you know that moves with time (patches, seasons, prices, rosters,"
        + " schedules) is worth checking against that before you answer.\n";
  }

  static String loadMasterLog() {
    // Do NOT inline the master log. It is R's long-term memory and grows unbounded (nightly
    // compaction appends a dated entry every day). Dumping the whole file made the conversation
    // context arg cross Linux's 128KB single-argument limit (MAX_ARG_STRLEN), so every claude call
    // failed exec with errno 7 ("Argument list too long"). It also billed the entire log on every
    // turn. Instead we hand R a lean reference and let it Read/Grep the file on demand with the
    // tools it already has (Read, Grep, Glob, Bash), pulling only the part a given reply needs.
    final File f = new File("logs/master_log.md");
    if (!f.exists()) return null;
    return "## Server Memory (reference, do not expect it inline)\n"
        + "R's long-term server knowledge lives in `logs/master_log.md` (relative to the working "
        + "directory). It holds member profiles + IRL facts, server lore/events, relationship notes, "
        + "and dated nightly compaction entries. It is large and grows daily, so it is intentionally "
        + "NOT pasted here.\n"
        + "When a reply genuinely needs history about a specific member, a past event, an inside "
        + "joke, or a relationship detail, use your Read/Grep tools to pull just the relevant slice "
        + "(e.g. `Grep` the person's island name or Discord username in `logs/master_log.md`, then "
        + "`Read` around the hits). For casual one-liners, don't read it - stay fast. Never invent "
        + "facts about members; if it isn't in the log or the conversation, don't claim it.";
  }

  /**
   * Returns the effective text content of a message, falling back to forwarded message
   * snapshot content when the raw content is empty (Discord forwarded messages).
   */
  private static String getEffectiveContent(final Message message) {
    final String raw = message.getContentRaw().trim();
    if (!raw.isEmpty()) {
      return raw;
    }
    final String forwarded = ForwardedMessages.forwardedText(message);
    return forwarded.isEmpty() ? "" : "[forwarded] " + forwarded;
  }


  
  
  static void adoptLivePosts(final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel,
      final List<String> postedIds, final String sessionId, final boolean postedOnly) {
    if (postedIds == null || postedIds.isEmpty()) {
      return;
    }
    for (final String id : postedIds) {
      com.projects.ai.ChatSessionStore.put(id, sessionId);
    }
    if (!postedOnly) {
      return;
    }
    // Only a post in this channel can be found here; one sent elsewhere is left as it is.
    channel.retrieveMessageById(postedIds.get(postedIds.size() - 1)).queue(last -> {
      final String withFooter =
          com.projects.ai.PersonaStore.appendPersonaFooter(last.getContentRaw(), sessionId);
      if (withFooter != null && !withFooter.equals(last.getContentRaw())
          && withFooter.length() <= MAX_DISCORD_LENGTH) {
        last.editMessage(withFooter).queue(MessageListener::seedReactions, e -> {});
      } else {
        seedReactions(last);
      }
    }, e -> {});
  }

  /**
   * Continues the conversation whose turn triggered the last rebuild: same session, told the
   * outcome, asked to verify and finish, answering as a reply under the original request. See
   * {@link com.projects.ai.RebuildResume}.
   */
  public static void resumeAfterRebuild(final net.dv8tion.jda.api.JDA jda,
      final com.projects.ai.RebuildResume.Pending p) {
    Thread.startVirtualThread(() -> {
      final String key = "resume:" + p.messageId();
      try {
        net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel =
            com.projects.util.MsgChannels.messageChannel(jda, p.channelId());
        if (channel == null) {
          // DMs aren't cached after a restart: reopen the owner's DM.
          try {
            final var dm = jda.retrieveUserById(p.userId()).complete().openPrivateChannel()
                .complete();
            channel = dm.getId().equals(p.channelId()) ? dm : null;
          } catch (final Exception e) {
            logger.warn("Could not reopen DM for user {}: {}", p.userId(), e.toString());
            // fall through
          }
        }
        if (channel == null) {
          logger.warn("[RESUME] channel {} not found", p.channelId());
          return;
        }
        final net.dv8tion.jda.api.entities.Guild guild =
            channel instanceof net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel g
                ? g.getGuild() : null;
        Member member = null;
        if (guild != null) {
          try {
            member = guild.retrieveMemberById(p.userId()).complete();
          } catch (final Exception ignored) {
            // left the server: run without a member
          }
          com.projects.ai.TaskStatus.begin(jda, key, "🔁 verifying the rebuild");
        }
        logger.info("[RESUME] continuing session {} in {} after rebuild (chain {})",
            p.sessionId(), p.channelId(), p.chain());
        final String pre = com.projects.ai.ChatRebuildTrigger.snapshot(p.userId());
        com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.USER,
            "rebuild-resume", p.channelId(), p.userId());
        com.projects.ai.DiscordBridge.setTrigger(p.messageId());
        final ClaudeCliRunner.ChatTurn turn = ClaudeCliRunner.runChatTurn(
            com.projects.ai.RebuildResume.prompt(p), p.model(),
            AiConfig.getChatToolsFlag(p.userId()), null, p.userId(), p.sessionId(), null,
            p.channelId(), guild != null ? guild.getId() : null);
        if (com.projects.ai.FallbackGif.isFallback(turn.text())) {
          // CLI failed (usage maxed, session gone): retry later instead of dropping the resume.
          logger.warn("[RESUME] turn failed - queued for retry");
          ClaudeUsageMonitor.enqueueRetry("resume:" + p.messageId(),
              () -> resumeAfterRebuild(jda, p));
          return;
        }
        final var result = DiscordCommandExecutor.parseAndExecute(turn.text(), jda,
            p.channelId(), member, p.messageId(), p.userId(), turn.postedIds().size());
        if (result.hasEmbeds()) {
          channel.sendMessageEmbeds(result.embeds()).queue();
        }
        final boolean silent = !result.hasText() || result.text().isBlank();
        if (!silent) {
          final String text = com.projects.ai.PersonaStore.appendPersonaFooter(result.text(),
              turn.sessionId());
          ConversationLogger.logResponse(text, p.model());
          for (int off = 0, n = 0; off < text.length() && n < MAX_CHUNKS; n++) {
            final int end = Math.min(off + MAX_DISCORD_LENGTH, text.length());
            final boolean last = end >= text.length() || n + 1 >= MAX_CHUNKS;
            var action = channel.sendMessage(text.substring(off, end)).setSuppressEmbeds(true);
            if (n == 0) {
              action = action.setMessageReference(p.messageId()).mentionRepliedUser(false)
                  .failOnInvalidReply(false);
            }
            action.queue(m -> {
              com.projects.ai.ChatSessionStore.put(m.getId(), turn.sessionId());
              com.projects.ai.PostGuard.record(m.getId(), p.userId());
              if (last) {
                seedReactions(m);
              }
            });
            off = end;
          }
        }
        adoptLivePosts(channel, turn.postedIds(), turn.sessionId(), silent);
        if (turn.sessionId() != null) {
          com.projects.ai.ChatSessionStore.putChannelSession(p.channelId(), turn.sessionId());
        }
        if (com.projects.ai.ChatRebuildTrigger.shouldRebuild(result.rebuildRequested(), pre,
            com.projects.ai.ChatRebuildTrigger.snapshot(p.userId()))) {
          com.projects.ai.RebuildResume.save(p.channelId(), p.messageId(), p.userId(),
              turn.sessionId(), p.model(), p.request(), p.chain());
          com.projects.ai.ChatRebuildTrigger.fireAfterReply(channel, p.userId(),
              "resume: " + p.request());
        }
      } catch (final Exception e) {
        logger.warn("[RESUME] failed: {}", e.toString());
      } finally {
        com.projects.ai.DiscordBridge.setTrigger(null);
        com.projects.ai.TaskStatus.end(key);
      }
    });
  }

  static void seedReactions(final Message botMessage) {
    if (com.projects.ai.PersonaStore.killVotesEnabled()
        && botMessage.getContentRaw().contains(com.projects.ai.PersonaStore.FOOTER_PREFIX)) {
      botMessage.addReaction(net.dv8tion.jda.api.entities.emoji.Emoji.fromUnicode(
          com.projects.ai.PersonaStore.KILL_EMOJI)).queue();
    }
  }

  private void sendChunked(final MessageReceivedEvent event, final String text,
      final String sessionId) {
    // Reply to the message that pinged us, with the reply ping OFF, so the user
    // sees the answer threaded under their message without getting notified.
    // Map each sent message to the claude session so a reply to it resumes the chain.
    final String triggerId = event.getMessageId();
    if (text.length() <= MAX_DISCORD_LENGTH) {
      var single = event.getChannel().sendMessage(text)
          .setMessageReference(triggerId)
          .mentionRepliedUser(false)
          .setSuppressEmbeds(true);
      if (!com.projects.botconfig.AiConfig.canCode(event.getAuthor().getId())) {
        single = single.setAllowedMentions(com.projects.ai.PostGuard.SAFE_MENTIONS);
      }
      single.queue(sent -> {
            com.projects.ai.ChatSessionStore.put(sent.getId(), sessionId);
            com.projects.ai.PostGuard.record(sent.getId(), event.getAuthor().getId());
            seedReactions(sent);
          });
      return;
    }

    int sent = 0;
    int offset = 0;
    while (offset < text.length() && sent < MAX_CHUNKS) {
      int end = Math.min(offset + MAX_DISCORD_LENGTH, text.length());
      if (end < text.length()) {
        final int newline = text.lastIndexOf('\n', end);
        if (newline > offset) {
          end = newline;
        }
      }
      // Only the first chunk references the triggering message; only the last gets reactions.
      final boolean isLast = end >= text.length() || sent + 1 >= MAX_CHUNKS;
      var action = event.getChannel().sendMessage(text.substring(offset, end))
          .setSuppressEmbeds(true);
      if (!com.projects.botconfig.AiConfig.canCode(event.getAuthor().getId())) {
        action = action.setAllowedMentions(com.projects.ai.PostGuard.SAFE_MENTIONS);
      }
      if (sent == 0) {
        action.setMessageReference(triggerId).mentionRepliedUser(false);
      }
      action.queue(m -> {
        com.projects.ai.ChatSessionStore.put(m.getId(), sessionId);
        com.projects.ai.PostGuard.record(m.getId(), event.getAuthor().getId());
        if (isLast) {
          seedReactions(m);
        }
      });
      offset = end;
      sent++;
    }
  }

  private void handleRMessage(
          final MessageReceivedEvent event, final String timeType, final String timeValue) {
    // Ready checks live in plain text channels; in a thread asTextChannel() below would throw.
    if (event.getChannelType() != net.dv8tion.jda.api.entities.channel.ChannelType.TEXT) {
      return;
    }
    if (!ReadyCheckManager.isRecoveryComplete()) {
      // Just restarted: saved checks are still loading. Run once they are, so `r` joins the
      // restored check instead of posting a duplicate. "in N" counts from now, not from then.
      final long queuedAt = System.currentTimeMillis();
      ReadyCheckManager.runWhenRecovered(() -> handleRMessageNow(event, timeType,
          "in".equals(timeType) ? remainingMinutes(timeValue, queuedAt) : timeValue));
      return;
    }
    handleRMessageNow(event, timeType, timeValue);
  }

  /** "in N" minutes counted from {@code since}, at least 1; unparseable values pass through. */
  static String remainingMinutes(final String minutes, final long since) {
    try {
      final long n = Long.parseLong(minutes.trim());
      final long elapsed = (System.currentTimeMillis() - since) / 60_000L;
      return String.valueOf(Math.max(1, n - elapsed));
    } catch (final RuntimeException e) {
      return minutes;
    }
  }

  private void handleRMessageNow(
          final MessageReceivedEvent event, final String timeType, final String timeValue) {
    final String guildId = event.getGuild().getId();
    final String channelId = event.getChannel().getId();
    final Member initiator = event.getMember();
    if (initiator == null) {
      logger.warn("Initiator member is null for guild: {}", guildId);
      return;
    }

    final String userId = initiator.getId();

    // Channel override: any of the designated users in the override channel get the fixed member list
    final ReadyCheckManager.SavedReadyCheck override =
        com.projects.readycheck.ReadyCheckOverride.getOverride(channelId, userId);
    if (override != null) {
      // If there's already an active check in this channel, join it instead of creating a duplicate
      final String existingInChannel = ReadyCheckManager.findActiveReadyCheckInChannel(guildId, channelId);
      if (existingInChannel != null) {
        ReadyCheckManager.ensureUserInReadyCheck(existingInChannel, userId);
        handleExistingReadyCheck(existingInChannel, userId, timeType, timeValue, event);
        return;
      }
      startReadyCheckFromSaved(event, override, initiator, timeType, timeValue);
      return;
    }

    String existingCheckId = ReadyCheckManager.findActiveReadyCheckForUser(guildId, channelId, userId);

    if (existingCheckId != null) {
      handleExistingReadyCheck(existingCheckId, userId, timeType, timeValue, event);
      return;
    }

    existingCheckId = ReadyCheckManager.findActiveReadyCheckInChannel(guildId, channelId);
    if (existingCheckId != null) {
      ReadyCheckManager.ensureUserInReadyCheck(existingCheckId, userId);
      handleExistingReadyCheck(existingCheckId, userId, timeType, timeValue, event);
      return;
    }

    if (!startsNewReadyCheck(timeType, userId)) {
      return;
    }

    final List<ReadyCheckManager.SavedReadyCheck> savedChecks =
            ReadyCheckManager.getSavedReadyChecks(guildId);

    if (savedChecks.isEmpty()) {
      createDefaultReadyCheck(event, initiator, timeType, timeValue);
      return;
    }

    final ReadyCheckManager.SavedReadyCheck lastSavedCheck = savedChecks.get(savedChecks.size() - 1);
    startReadyCheckFromSaved(event, lastSavedCheck, initiator, timeType, timeValue);
  }

  
  static boolean startsNewReadyCheck(final String timeType, final String userId) {
    return timeType != null
        || com.projects.readycheck.ReadyCheckOverride.MEMBER3_OVERRIDE_USERS.contains(userId);
  }

  private void createDefaultReadyCheck(
          final MessageReceivedEvent event,
          final Member initiator,
          final String timeType,
          final String timeValue) {
    event.getChannel().sendMessage("No saved configurations found. Please use `/ready` to create a ready check first.").queue();
  }

  private void handleExistingReadyCheck(
          final String readyCheckId,
          final String userId,
          final String timeType,
          final String timeValue,
          final MessageReceivedEvent event) {
    try {
      if (timeType == null) {
        ReadyCheckManager.markUserReady(readyCheckId, userId);
      } else if ("in".equals(timeType) && timeValue != null) {
        ReadyCheckManager.scheduleReadyAt(readyCheckId, timeValue.trim(), userId, event.getJDA());
      } else if ("at".equals(timeType) && timeValue != null) {
        ReadyCheckManager.scheduleReadyAtSmart(readyCheckId, timeValue.trim(), userId, event.getJDA());
      }

      ReadyCheckManager.updateReadyCheckEmbed(readyCheckId, event.getJDA());

      if (ReadyCheckManager.checkIfAllReady(readyCheckId)) {
        ReadyCheckManager.notifyAllReady(readyCheckId, event.getJDA());
      }
    } catch (final Exception e) {
      logger.debug("Failed to parse time input '{}' for user {}: {}", timeValue, userId, e.getMessage());
    }
  }

  private void startReadyCheckFromSaved(
          final MessageReceivedEvent event,
          final ReadyCheckManager.SavedReadyCheck savedCheck,
          final Member initiator,
          final String timeType,
          final String timeValue) {
    if (savedCheck.isUserBased()) {
      handleUserBasedSavedCheck(event, savedCheck, initiator, timeType, timeValue);
    } else {
      handleRoleBasedSavedCheck(event, savedCheck, initiator, timeType, timeValue);
    }
  }

  private void handleUserBasedSavedCheck(
          final MessageReceivedEvent event,
          final ReadyCheckManager.SavedReadyCheck savedCheck,
          final Member initiator,
          final String timeType,
          final String timeValue) {
    final List<Member> targetMembers =
            getValidMembersFromIds(event, savedCheck.getUserIds(), initiator.getId());

    if (targetMembers.isEmpty()) {
      return;
    }

    // Check if a ready check with these exact users is already active - avoid duplicates
    final String existingId =
            ReadyCheckManager.findExistingReadyCheck(
                    event.getGuild().getId(), savedCheck, initiator.getId());
    if (existingId != null) {
      ReadyCheckManager.ensureUserInReadyCheck(existingId, initiator.getId());
      handleExistingReadyCheck(existingId, initiator.getId(), timeType, timeValue, event);
      return;
    }

    final String readyCheckId =
            ReadyCheckManager.createUserReadyCheck(
                    event.getGuild().getId(), event.getChannel().getId(), initiator.getId(), targetMembers);

    handleInitiatorReadyStatus(readyCheckId, initiator.getId(), timeType, timeValue, event);

    final String description = buildDescription(initiator, targetMembers);
    ReadyCheckManager.sendReadyCheck(
            readyCheckId, event.getChannel().asTextChannel(), targetMembers, initiator, description);
  }

  private void handleRoleBasedSavedCheck(
          final MessageReceivedEvent event,
          final ReadyCheckManager.SavedReadyCheck savedCheck,
          final Member initiator,
          final String timeType,
          final String timeValue) {
    final var targetRole = event.getGuild().getRoleById(savedCheck.getRoleId());
    if (targetRole == null) {
      return;
    }

    final List<Member> targetMembers =
            event.getGuild().getMembersWithRoles(targetRole).stream()
                    .filter(member -> !member.equals(initiator))
                    .toList();

    if (targetMembers.isEmpty()) {
      return;
    }

    final String readyCheckId =
            ReadyCheckManager.createReadyCheck(
                    event.getGuild().getId(), event.getChannel().getId(), initiator.getId(), targetRole.getId(), targetMembers);

    handleInitiatorReadyStatus(readyCheckId, initiator.getId(), timeType, timeValue, event);

    final String description = buildDescription(initiator, targetMembers);
    ReadyCheckManager.sendReadyCheck(
            readyCheckId, event.getChannel().asTextChannel(), targetMembers, initiator, description);
  }

  private void handleInitiatorReadyStatus(
          final String readyCheckId,
          final String userId,
          final String timeType,
          final String timeValue,
          final MessageReceivedEvent event) {
    try {
      if (timeType == null) {
        ReadyCheckManager.markUserReady(readyCheckId, userId);
      } else if ("in".equals(timeType) && timeValue != null) {
        ReadyCheckManager.scheduleReadyAt(readyCheckId, timeValue.trim(), userId, event.getJDA());
      } else if ("at".equals(timeType) && timeValue != null) {
        ReadyCheckManager.scheduleReadyAtSmart(readyCheckId, timeValue.trim(), userId, event.getJDA());
      }
    } catch (final Exception e) {
      logger.debug("[text kept private]", e.getMessage());
      ReadyCheckManager.markUserReady(readyCheckId, userId);
    }
  }

  private List<Member> getValidMembersFromIds(
          final MessageReceivedEvent event, final List<String> userIds, final String initiatorId) {
    return userIds.stream()
            .filter(userId -> !userId.equals(initiatorId))
            .map(userId -> event.getGuild().getMemberById(userId))
            .filter(Objects::nonNull)
            .distinct()
            .toList();
  }

  private String buildDescription(final Member initiator, final List<Member> targetMembers) {
    final int totalUsers = targetMembers.size() + 1;
    final String baseText = "**" + initiator.getEffectiveName() + "** started a ready check for " + totalUsers + " users";

    return baseText;
  }

  /**
   * Detects if a message is a verification/fact-check request. Looks for keywords like
   * "check", "verify", "fact-check", "confirm", "is this right", "accurate", etc.
   * Case-insensitive substring match.
   */
  static boolean isVerificationRequest(final String messageContent) {
    return messageContent != null && VERIFY_PATTERN.matcher(messageContent).find();
  }

  
  private void handlePeerbotAnswerReview(
      final MessageReceivedEvent event, final Message jarvisAnswer, final String userRequest) {
    final String jarvisContent = getEffectiveContent(jarvisAnswer);
    final String userContent = getEffectiveContent(event.getMessage());

    Thread.startVirtualThread(() -> {
      try {
        String originalQuestion = null;
        boolean isInferredContext = false;

        final Message jarvisRepliedTo = jarvisAnswer.getReferencedMessage();
        if (jarvisRepliedTo != null) {
          originalQuestion = getEffectiveContent(jarvisRepliedTo);
          isInferredContext = false;
        } else {
          final java.util.List<Message> history = event.getChannel()
              .getHistory()
              .retrievePast(3)              .complete();

          for (int i = 0; i < history.size(); i++) {
            if (history.get(i).getId().equals(jarvisAnswer.getId()) && i + 1 < history.size()) {
              for (int j = i + 1; j < history.size(); j++) {
                if (!history.get(j).getAuthor().isBot()) {
                  originalQuestion = getEffectiveContent(history.get(j));
                  isInferredContext = true;
                  break;
                }
              }
              break;
            }
          }
        }

        // Build the review prompt with full context
        final StringBuilder reviewPrompt = new StringBuilder();
        reviewPrompt.append("Review this bot answer for accuracy, unsupported claims, and missing info.\n\n");

        if (originalQuestion != null && !originalQuestion.isBlank()) {
          // Label inferred context so R knows it's a guess in a busy channel, not a confirmed question
          if (isInferredContext) {
            reviewPrompt.append("**Context (inferred from message history):**\n").append(originalQuestion).append("\n\n");
          } else {
            reviewPrompt.append("**Original question:**\n").append(originalQuestion).append("\n\n");
          }
        }

        reviewPrompt.append("**Peerbot answered:**\n").append(jarvisContent).append("\n\n");
        reviewPrompt.append("**User requested verification:** ").append(userContent).append("\n\n");
        reviewPrompt.append("Flag any unsupported claims, unconfirmed facts, incomplete answers, or missing context. ");
        reviewPrompt.append("Be specific: cite which parts are unverified. Keep it brief.");

        Thread.sleep(100);        handleAiChat(event, reviewPrompt.toString(), reviewPrompt.toString(), null, jarvisAnswer, "haiku");
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (final Exception e) {
        logger.error("Failed to fetch context for Peerbot answer review in channel {}: {}",
            event.getChannel().getId(), e.getMessage());
      }
    });
  }
}