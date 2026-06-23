package com.projects.listeners;

import com.projects.ReadyCheckManager;
import com.projects.ai.ClaudeCliRunner;
import com.projects.ai.ConversationLogger;
import com.projects.ai.RebuildSummaryReporter;
import com.projects.ai.DiscordCommandExecutor;
import com.projects.ai.JailbreakFilter;
import com.projects.ai.ServerContextBuilder;
import com.projects.ai.Steganography;
import com.projects.botconfig.AiConfig;
import com.projects.cluck.CluckCluckBoomEmbedBuilder;
import com.projects.cluck.CluckCluckBoomGame;
import com.projects.cluck.CluckCluckBoomManager;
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
import net.dv8tion.jda.api.entities.messages.MessageSnapshot;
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

  private static final List<String> SPECIAL_RESPONSES = Arrays.asList(
          "[text kept private]",
          "I'm watching you sleep",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "I collect teeth",
          "I'm under your bed!",
          "hardstuck bronze mental",
          "uninstall life",
          "1v1 me irl scrub",
          "skill issue + ratio",
          "you're the reason I dodge",
          "diff gap too wide",
          "ff15 this existence",
          "report for griefing reality",
          "idk",
          "ARAM",
          "cs?",
          "⎛⎝ ≽ > ⩊ < ≼ ⎠⎞",
          "(っ´ཀ`)っ Ɑ͞ ̶͞ ̶͞ ̶͞ لں͞",
          "☆.𓋼𓍊 𓆏 𓍊𓋼𓍊.☆",
          "εつ▄█▀█●",
          "𓀐𓂸",
          "AMUMU!",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "(\uD83D\uDC41ˋ_ˊ\uD83D\uDC41)",
          "ur lacking r1zz fr fr",
          "no b1tches? 📱",
          "skill issue + L + rat1o",
          "imagine being th1s bad 💀",
          "[text kept private]",
          "hardstuck 1r0n with s1lv3r m3nt4l",
          "diff gap t00 wide unwinnable",
          "◉‿◉ watch1ng you",
          "(╯°□°）╯︵ ┻━┻",
          "( ͡° ͜ʖ ͡°) alway5 watching",
          "━╤デ╦︻(▀̿̿Ĺ̯̿̿▀̿ ̿)",
          "bussin fr n0 cap on god",
          "thats su5 af ngl",
          "caught y0u in 4k 📸",
          "ratio + you fell off",
          "built like a toothpick",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "🤖✍️📃 😁->☠️",
          "lulu sooooooo uuuuuggghhhhhhhheeeeeeeeeeee",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "[text kept private]",
          "https://discord.com/channels/1094411354112000065/1094773741977600063/1174861460275200066",
          "https://discord.com/channels/1094411354112000065/1094773741977600063/1188632199168000067"
  );

  private static final String LEAGUE_CHANNEL_ID = "1495574721331200020";
  private static final String MEMBER9_USER_ID = "100000000000000022";
  private static final Pattern DISCORD_MSG_LINK_PATTERN = Pattern.compile(
      "https://discord\\.com/channels/(\\d+)/(\\d+)/(\\d+)");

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

  public void onMessageReceived(final MessageReceivedEvent event) {
    if (!event.isFromGuild()) {
      return;
    }

    if (event.getAuthor().isBot()) {
      if (LEAGUE_CHANNEL_ID.equals(event.getChannel().getId())) {
        Thread.startVirtualThread(() -> handleLeagueBotMessage(event));
      }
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

    final String messageContent = getEffectiveContent(event.getMessage());

    // Log all incoming guild messages for daily conversation records (include message ID for link lookups)
    ConversationLogger.logMessage(
        event.getAuthor().getName(), event.getAuthor().getId(), event.getMessageId(), messageContent);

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
          cs.queueMessage(messageContent);
          event.getChannel().sendMessage("[text kept private]").queue();
        }
        return;
      }
    }

    if (messageContent.startsWith("!steg")) {
      handleSteg(event, messageContent);
      return;
    }

    if (messageContent.equalsIgnoreCase("cluck") || messageContent.equalsIgnoreCase("!cluck")) {
      handleCluck(event);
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

    if (event.getMessage().getMentions().isMentioned(event.getJDA().getSelfUser())) {
      handleBotMention(event);
      return;
    }

    if (messageContent.length() > 100) {
      return;
    }

    final Matcher matcher = R_PATTERN.matcher(messageContent);
    if (matcher.matches()) {
      final String timeType = matcher.group(1);
      final String timeValue = matcher.group(2);
      handleRMessage(event, timeType, timeValue);
    }
  }

  
  private void handleCluck(final MessageReceivedEvent event) {
    final String playerId = event.getAuthor().getId();
    final String playerName = event.getMember() != null
        ? event.getMember().getEffectiveName() : event.getAuthor().getName();
    final CluckCluckBoomGame game = CluckCluckBoomManager.startGame(playerId);
    final String status = CluckCluckBoomEmbedBuilder.getStatusText(game, playerName);
    event.getChannel().sendMessage(status)
        .setComponents(CluckCluckBoomEmbedBuilder.buildGrid(game))
        .queue();
  }

  private void handleSteg(final MessageReceivedEvent event, final String messageContent) {
    final String args = messageContent.length() > 5 ? messageContent.substring(5).trim() : "";

    if (args.startsWith("encode ")) {
      final String rest = args.substring(7).trim();
      final int sep = rest.indexOf(" | ");
      if (sep < 0) {
        event.getChannel().sendMessage(
            "[text kept private]").queue();
        return;
      }
      final String carrier = rest.substring(0, sep).trim();
      final String secret  = rest.substring(sep + 3).trim();
      if (carrier.isEmpty() || secret.isEmpty()) {
        event.getChannel().sendMessage("[text kept private]").queue();
        return;
      }
      try {
        final String encoded = Steganography.encode(carrier, secret);
        event.getChannel().sendMessage(encoded).queue();
      } catch (final IllegalArgumentException e) {
        event.getChannel().sendMessage("Error: " + e.getMessage()).queue();
      }
      return;
    }

    if (args.startsWith("decode") || args.isEmpty()) {
      String textToDecode = args.startsWith("decode") ? args.substring(6).trim() : "";

      if (textToDecode.isEmpty()) {
        final Message ref = event.getMessage().getReferencedMessage();
        if (ref != null) {
          textToDecode = ref.getContentRaw();
        }
      }

      if (textToDecode.isEmpty()) {
        event.getChannel().sendMessage(
            "[text kept private]").queue();
        return;
      }

      final String secret = Steganography.decode(textToDecode);
      if (secret == null || secret.isEmpty()) {
        event.getChannel().sendMessage("No hidden message found.").queue();
      } else {
        event.getChannel().sendMessage("🔍 Hidden message: **" + secret + "**").queue();
      }
      return;
    }

    event.getChannel().sendMessage(
        "[text kept private]").queue();
  }

  private void handleRebuild(final MessageReceivedEvent event, final String messageContent) {
    final String userId = event.getAuthor().getId();

    // Only users in opus guild or with full tools can rebuild
    final boolean canRebuild = (event.isFromGuild() && AiConfig.isOpusGuild(event.getGuild().getId()))
        || AiConfig.isFullToolsUser(userId);
    if (!canRebuild) {
      event.getChannel().sendMessage("nope").queue();
      return;
    }

    final String instruction = messageContent.length() > 3
        ? messageContent.substring(3).trim() : "";

    if (instruction.isEmpty()) {
      RebuildSummaryReporter.recordRebuildRequest(event.getChannel().getId(), userId, "");
      event.getChannel().sendMessage("Rebuilding and restarting...").queue(
          msg -> System.exit(42));
      return;
    }

    event.getChannel().sendMessage("Working on it...").queue();
    event.getChannel().sendTyping().queue();

    Thread.startVirtualThread(() -> {
      final var typingStop = new java.util.concurrent.atomic.AtomicBoolean(false);
      Thread.startVirtualThread(() -> {
        while (!typingStop.get()) {
          event.getChannel().sendTyping().queue();
          try { Thread.sleep(8000); } catch (InterruptedException e) { break; }
        }
      });
      try {
        final String tools = AiConfig.getAllowedToolsFlag(userId);
        final String response = ClaudeCliRunner.run(instruction, "opus", tools, null, userId);

        final String truncated = response.length() > 1800
            ? response.substring(0, 1800) + "..." : response;
        RebuildSummaryReporter.recordRebuildRequest(
            event.getChannel().getId(), userId, instruction);
        event.getChannel().sendMessage(truncated + "\n\nRebuilding...").queue(
            msg -> System.exit(42));
      } catch (final Exception e) {
        logger.error("Rebuild instruction failed", e);
        event.getChannel().sendMessage("Failed: " + e.getMessage()).queue();
      } finally {
        typingStop.set(true);
      }
    });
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

        final String response = ClaudeCliRunner.run(prompt, "sonnet", "none", null, renameUserId);
        logger.info("rename-channels AI response: {}", response);

        final var result = DiscordCommandExecutor.parseAndExecute(
            response, event.getJDA(), event.getChannel().getId());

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

  private void handleLeagueBotMessage(final MessageReceivedEvent event) {
    try {
      final var embeds = event.getMessage().getEmbeds();
      if (embeds.isEmpty()) return;
      final String rawContent = event.getMessage().getContentRaw().toLowerCase();
      final String botName = event.getAuthor().getName().toLowerCase();

      final boolean isOpgg = botName.contains("op.gg") || botName.contains("opgg")
          || botName.contains("op gg");

      boolean isLoss = false;
      boolean isTanner = rawContent.contains("member5");

      for (final net.dv8tion.jda.api.entities.MessageEmbed embed : embeds) {
        final String title = embed.getTitle() != null ? embed.getTitle().toLowerCase() : "";
        final String desc = embed.getDescription() != null ? embed.getDescription().toLowerCase() : "";
        final String authorName = embed.getAuthor() != null && embed.getAuthor().getName() != null
            ? embed.getAuthor().getName().toLowerCase() : "";
        final String footer = embed.getFooter() != null && embed.getFooter().getText() != null
            ? embed.getFooter().getText().toLowerCase() : "";
        final String embedUrl = embed.getUrl() != null ? embed.getUrl().toLowerCase() : "";

        final boolean embedIsOpgg = embedUrl.contains("op.gg") || authorName.contains("op.gg")
            || footer.contains("op.gg");

        if (!isOpgg && !embedIsOpgg) continue;
        if (authorName.contains("member5") || title.contains("member5")
            || desc.contains("member5") || footer.contains("member5")) {
          isTanner = true;
        }

        if (title.contains("defeat") || desc.startsWith("defeat")) {
          isLoss = true;
        }

        if (embed.getColorRaw() != 0x1FFFFFFF) {
          final int r = (embed.getColorRaw() >> 16) & 0xFF;
          final int g = (embed.getColorRaw() >> 8) & 0xFF;
          final int b = embed.getColorRaw() & 0xFF;
          if (r > 150 && r > g * 2 && r > b * 2) {
            isLoss = true;
          }
        }
      }

      if (isLoss && isTanner) {
        logger.info("[text kept private]");
        Thread.startVirtualThread(() -> {
          try {
            final String prompt = "[text kept private]"
                + "[text kept private]"
                + "[text kept private]"
                + "[text kept private]";
            final String roast = ClaudeCliRunner.run(prompt, "sonnet", "none", null, MEMBER9_USER_ID);
            final String finalRoast = (roast == null || roast.isBlank())
                ? "[text kept private]" : roast.trim();
            final net.dv8tion.jda.api.entities.User member9 =
                event.getJDA().retrieveUserById(MEMBER9_USER_ID).complete();
            if (member9 != null) {
              member9.openPrivateChannel().queue(ch -> ch.sendMessage(finalRoast).queue());
              logger.info("[text kept private]", finalRoast);
            }
          } catch (final Exception ex) {
            logger.warn("[text kept private]", ex.getMessage());
          }
        });
      }
    } catch (final Exception e) {
      logger.debug("Loss watcher error: {}", e.getMessage());
    }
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

      final StringBuilder context = new StringBuilder("Recent messages:\n");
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
    final String raw = getEffectiveContent(event.getMessage());
    final String selfId = event.getJDA().getSelfUser().getId();
    final String mentionText = raw.replaceAll("<@!?" + selfId + ">", "").trim();
    logger.debug("Bot mention - raw: '{}', mentionText: '{}'", raw, mentionText);

    final Message referencedMessage = event.getMessage().getReferencedMessage();
    String replyContext = "";
    if (referencedMessage != null) {
      final String refContent = referencedMessage.getContentRaw().trim();
      final String refAuthor = referencedMessage.getAuthor().getName();
      if (!refContent.isEmpty()) {
        final String truncated = refContent.length() > 500 ? refContent.substring(0, 500) + "..." : refContent;
        replyContext = "[Replying to " + refAuthor + ": \"" + truncated + "\"]\n";
      }
    }

    final String fullMessage = replyContext.isEmpty() ? mentionText : replyContext + mentionText;

    // Check for image attachments on current message, then fall back to referenced message
    Message.Attachment imageAttachment = event.getMessage().getAttachments().stream()
        .filter(MessageListener::isImageAttachment)
        .findFirst()
        .orElse(null);
    if (imageAttachment == null && referencedMessage != null) {
      imageAttachment = referencedMessage.getAttachments().stream()
          .filter(MessageListener::isImageAttachment)
          .findFirst()
          .orElse(null);
    }

    if (handleAvatarOverrideCommand(event, mentionText, imageAttachment)) {
      return;
    }

    // All mentions (including full-tools users) go through handleAiChat.
    // The chat agent itself decides if a coding session is needed and emits
    // a start_coding_session CMD — no regex or haiku classifier.
    if (!fullMessage.isEmpty() || imageAttachment != null) {
      handleAiChat(event, fullMessage, imageAttachment, referencedMessage);
      return;
    }

    boolean isSpecialMode = ReadyCheckManager.isSpecialMode();
    String response;

    if (!isSpecialMode && random.nextInt(100) < 35) {
      ReadyCheckManager.setSpecialMode(true);
      final String specialResponse = SPECIAL_RESPONSES.get(random.nextInt(SPECIAL_RESPONSES.size()));
      response = "[text kept private]" + specialResponse;
    } else {
      final List<String> responses = isSpecialMode ? SPECIAL_RESPONSES : NORMAL_RESPONSES;
      response = responses.get(random.nextInt(responses.size()));
    }

    event.getChannel().sendMessage(response).queue();
  }

  private void handleAiChat(final MessageReceivedEvent event, final String mentionText,
      final Message.Attachment imageAttachment, final Message referencedMessage) {
    if (random.nextInt(100) == 0) {
      event.getChannel().sendMessage(
          "[text kept private]"
      ).queue();
      return;
    }

    final String userId = event.getAuthor().getId();

    boolean flairOverride = false;
    String workingText = mentionText;
    if (workingText.toLowerCase().startsWith("flair ") && AiConfig.isFullToolsUser(userId)) {
      flairOverride = true;
      workingText = workingText.substring(5).trim();
    }

    final boolean opusGuild = event.isFromGuild() && AiConfig.isOpusGuild(event.getGuild().getId());
    final String defaultModel = opusGuild ? "opus" : "sonnet";

    String model = defaultModel;
    String message = workingText;
    if (workingText.startsWith("o ") || workingText.equals("o")) {
      model = "opus";
      message = workingText.substring(1).trim();
    } else if (workingText.startsWith("f ") || workingText.equals("f")) {
      model = "fable";
      message = workingText.substring(1).trim();
    } else if (workingText.startsWith("u ") || workingText.equals("u")) {
      model = "sonnet-ultrathink";
      message = workingText.substring(1).trim();
    } else if (workingText.startsWith("t ") || workingText.equals("t")) {
      model = "sonnet-think";
      message = workingText.substring(1).trim();
    }

    // Require either text or an image
    if (message.isEmpty() && imageAttachment == null) {
      event.getChannel().sendMessage("Say something.").queue();
      return;
    }

    if (!flairOverride && !message.isEmpty() && JailbreakFilter.isJailbreakAttempt(message)) {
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

      final boolean isSummarizeWithReply = wantsChatHistory(finalMessage) && referencedMessage != null;
      final boolean isSummarizeNoReply = wantsChatHistory(finalMessage) && referencedMessage == null;

      File tempImageFile = null;
      final List<File> historyImageFiles = new ArrayList<>();
      try {
        // Download image attachment if present (from current or replied-to message)
        if (imageAttachment != null) {
          tempImageFile = downloadAttachment(imageAttachment);
        }

        if (isSummarizeNoReply && imageAttachment == null) {
          historyImageFiles.addAll(collectImagesFromHistory(event));
        }

        // Build prompt: append image path(s) so Claude CLI loads them as vision input
        // Also prepend any X/Twitter embed context and Discord link context captured above
        String baseMessage = finalMessage;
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

        // Chat uses read-only tools — code changes go through start_coding_session CMD
        final String allowedTools = AiConfig.getChatToolsFlag(userId);
        String conversationContext = isSummarizeWithReply
            ? buildConversationContext(event)
            : (isSummarizeNoReply ? buildFullChannelContext(event) : buildConversationContext(event));
        final String masterLog = loadMasterLog();
        if (masterLog != null) {
          conversationContext = masterLog + (conversationContext != null ? "\n\n" + conversationContext : "");
        }
        if (!finalFlairOverride && "fable".equals(finalModel)) {
          final String fableNote = "[text kept private]" + requesterName + " • Fable";
          conversationContext = (conversationContext == null || conversationContext.isEmpty())
              ? fableNote
              : conversationContext + "\n\n" + fableNote;
        }
        if (!finalFlairOverride && "opus".equals(finalModel)) {
          final String opusNote = "[text kept private]" + requesterName + " • Opus";
          conversationContext = (conversationContext == null || conversationContext.isEmpty())
              ? opusNote
              : conversationContext + "\n\n" + opusNote;
        }
        if (!finalFlairOverride && finalModel.endsWith("-ultrathink")) {
          final String ultrathinkNote = "[text kept private]" + requesterName + " • ultrathink";
          conversationContext = (conversationContext == null || conversationContext.isEmpty())
              ? ultrathinkNote
              : conversationContext + "\n\n" + ultrathinkNote;
        }
        if (!finalFlairOverride && finalModel.endsWith("-think")) {
          final String thinkNote = "[text kept private]" + requesterName + " • CoT";
          conversationContext = (conversationContext == null || conversationContext.isEmpty())
              ? thinkNote
              : conversationContext + "\n\n" + thinkNote;
        }
        // Inject server context so Claude knows channel/role/member IDs
        if (event.isFromGuild() && event.getMember() != null) {
          final String serverContext = ServerContextBuilder.build(
              event.getGuild(), event.getMember());
          conversationContext = (conversationContext == null || conversationContext.isEmpty())
              ? serverContext
              : conversationContext + "\n\n" + serverContext;
        }

        final String finalPrompt = attachmentMeta.length() > 0
            ? prompt + attachmentMeta.toString() : prompt;

        final String response = finalFlairOverride
            ? ClaudeCliRunner.runWithTrackingOverride(finalPrompt, finalModel, allowedTools,
                conversationContext, userId, ClaudeCliRunner.FLAIR_OVERRIDE_PROMPT)
            : ClaudeCliRunner.runWithTracking(finalPrompt, finalModel, allowedTools, conversationContext, userId);

        final var result = DiscordCommandExecutor.parseAndExecute(
            response, event.getJDA(), event.getChannel().getId(),
            event.getMember(), event.getMessageId());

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
        if (result.hasText()) {
          String textToSend = result.text();
          if (finalFlairOverride) {
            final StringBuilder flairFooter = new StringBuilder("\n-# " + requesterName + " ⚠️ flair");
            if ("fable".equals(finalModel)) flairFooter.append(" • Fable");
            else if ("opus".equals(finalModel)) flairFooter.append(" • Opus");
            else if (finalModel.endsWith("-ultrathink")) flairFooter.append(" • ultrathink");
            else if (finalModel.endsWith("-think")) flairFooter.append(" • CoT");
            flairFooter.append(" - following command");
            textToSend = textToSend + flairFooter;
          } else {
            if ("fable".equals(finalModel) && !textToSend.contains("• Fable")) {
              textToSend = textToSend + "\n-# " + requesterName + " • Fable";
            } else if ("opus".equals(finalModel) && !textToSend.contains("• Opus")) {
              textToSend = textToSend + "\n-# " + requesterName + " • Opus";
            } else if (finalModel.endsWith("-ultrathink") && !textToSend.contains("• ultrathink")) {
              textToSend = textToSend + "\n-# " + requesterName + " 🧠 ultrathink";
            } else if (finalModel.endsWith("-think") && !textToSend.contains("• CoT")) {
              textToSend = textToSend + "\n-# " + requesterName + " 💭 CoT";
            }
          }
          ConversationLogger.logResponse(textToSend);
          textToSend = stripModelFooter(textToSend);
          sendChunked(event, textToSend);
        }
      } finally {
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

  
  private List<File> collectImagesFromHistory(final MessageReceivedEvent event) {
    final List<File> result = new ArrayList<>();
    try {
      final List<Message> history = event.getChannel().getHistory().retrievePast(30).complete();
      if (history == null) return result;
      for (final Message msg : history) {
        if (result.size() >= 3) break;
        final Message.Attachment img = msg.getAttachments().stream()
            .filter(MessageListener::isImageAttachment)
            .findFirst().orElse(null);
        if (img != null) {
          final File tmp = downloadAttachment(img);
          if (tmp != null) result.add(tmp);
        }
      }
    } catch (final Exception e) {
      logger.debug("collectImagesFromHistory failed: {}", e.getMessage());
    }
    return result;
  }

  /** Returns true if the attachment is a supported image type. */
  private static boolean isImageAttachment(final Message.Attachment att) {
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
      final List<Message> history = event.getChannel().getHistory().retrievePast(50).complete();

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
          if (entry.length() > 0) {
            turns.add("User (" + msg.getAuthor().getName() + "): " + entry.toString());
          }
          continue;
        }

        if (msg.getAuthor().getIdLong() == selfId && msg.getEmbeds().isEmpty() && !content.isEmpty()) {
          if (!turns.isEmpty() && turns.get(turns.size() - 1).startsWith("User")) {
            final String truncated = content.length() > 500 ? content.substring(0, 500) + "..." : content;
            turns.add("Assistant: " + truncated);
          }
        }
      }

      if (turns.isEmpty()) {
        return null;
      }

      return "Previous conversation in this channel:\n" + String.join("\n", turns);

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

  private static final Pattern CHAT_HISTORY_PATTERN = Pattern.compile(
      "(?i)("
      + "[text kept private]"
      + "|tldr|tl;dr"
      + "[text kept private]"
      + "[text kept private]"
      + "|last.*(message|few|\\d+)"
      + "|what did \\S+ say"
      + "|who said"
      + "|what.*(in here|in this)"
      + "|fill me in"
      + "|bring me up to speed"
      + "|what.*(missed|miss)"
      + ")"
  );

  private boolean wantsChatHistory(final String message) {
    return CHAT_HISTORY_PATTERN.matcher(message).find();
  }

  private String buildFullChannelContext(final MessageReceivedEvent event) {
    try {
      final long selfId = event.getJDA().getSelfUser().getIdLong();
      final List<Message> history = event.getChannel().getHistory().retrievePast(50).complete();

      if (history == null || history.isEmpty()) {
        return null;
      }

      final List<Message> chronological = new ArrayList<>(history);
      Collections.reverse(chronological);

      final List<String> lines = new ArrayList<>();

      for (final Message msg : chronological) {
        final String content = msg.getContentRaw().trim();
        if (content.isEmpty()) {
          continue;
        }

        if (msg.getAuthor().getIdLong() == selfId && !msg.getEmbeds().isEmpty()) {
          continue;
        }

        final String author = msg.getAuthor().getIdLong() == selfId
            ? "R (you)"
            : msg.getAuthor().getName();
        final String truncated = content.length() > 300 ? content.substring(0, 300) + "..." : content;
        lines.add(author + ": " + truncated);
      }

      if (lines.isEmpty()) {
        return null;
      }

      return "[text kept private]" + String.join("\n", lines);

    } catch (final Exception e) {
      logger.debug("[text kept private]", e.getMessage());
      return null;
    }
  }

  /**
   * Processes a queued @R mention that was missed while the bot was offline.
   * Called by StartupMessageQueue on startup. Replies to the original message.
   */
  public static void processQueuedMention(final JDA jda, final TextChannel channel,
      final Message originalMessage) {
    final String raw = originalMessage.getContentRaw().trim();
    final String selfId = jda.getSelfUser().getId();
    final String mentionText = raw.replaceAll("<@!?" + selfId + ">", "").trim();

    if (mentionText.isEmpty()) return;

    final String userId = originalMessage.getAuthor().getId();
    final String userName = originalMessage.getAuthor().getName();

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

        final String queueNote = "[text kept private]";
        conversationContext = (conversationContext == null || conversationContext.isEmpty())
            ? queueNote : conversationContext + "\n\n" + queueNote;

        // Opus guild = default opus. Otherwise sonnet.
        final boolean opusGuild = AiConfig.isOpusGuild(channel.getGuild().getId());
        final String model = opusGuild ? "opus" : "sonnet";
        if ("fable".equals(model)) {
          logger.info("[text kept private]", userId, channel.getGuild().getId());
          final String fableNote = "[text kept private]" + userName + " • Fable";
          conversationContext = conversationContext.isEmpty()
              ? fableNote : conversationContext + "\n\n" + fableNote;
        }

        final String response = ClaudeCliRunner.runWithTracking(
            mentionText, model, allowedTools, conversationContext, userId);

        final var result = DiscordCommandExecutor.parseAndExecute(
            response, jda, channel.getId(), member, originalMessage.getId());

        if (result.hasText()) {
          String textToSend = result.text();
          if ("fable".equals(model) && !textToSend.contains("• Fable")) {
            textToSend = textToSend + "\n-# " + userName + " • Fable";
          } else if ("opus".equals(model) && !textToSend.contains("• Opus")) {
            textToSend = textToSend + "\n-# " + userName + " • Opus";
          }
          ConversationLogger.logResponse(textToSend);
          textToSend = stripModelFooter(textToSend);
          // Send as reply to the original missed message
          if (textToSend.length() <= MAX_DISCORD_LENGTH) {
            channel.sendMessage(textToSend)
                .setMessageReference(originalMessage.getId())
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
      final List<Message> history = channel.getHistory().retrievePast(50).complete();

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
          if (entry.length() > 0) {
            turns.add("User (" + msg.getAuthor().getName() + "): " + entry.toString());
          }
          continue;
        }

        if (msg.getAuthor().getIdLong() == selfIdLong && msg.getEmbeds().isEmpty() && !content.isEmpty()) {
          if (!turns.isEmpty() && turns.get(turns.size() - 1).startsWith("User")) {
            final String truncated = content.length() > 500 ? content.substring(0, 500) + "..." : content;
            turns.add("Assistant: " + truncated);
          }
        }
      }

      if (turns.isEmpty()) return null;
      return "Previous conversation in this channel:\n" + String.join("\n", turns);
    } catch (final Exception e) {
      logger.debug("Failed to build static conversation context: {}", e.getMessage());
      return null;
    }
  }

  private static String loadMasterLog() {
    try {
      final File f = new File("logs/master_log.md");
      if (!f.exists()) return null;
      final String content = Files.readString(f.toPath());
      return "## Server Knowledge (master_log)\n" + content;
    } catch (final Exception e) {
      logger.debug("Could not load master_log: {}", e.getMessage());
      return null;
    }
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
    final List<MessageSnapshot> snapshots = message.getMessageSnapshots();
    if (snapshots == null || snapshots.isEmpty()) {
      return "";
    }
    final StringBuilder sb = new StringBuilder();
    for (final MessageSnapshot snap : snapshots) {
      final String content = snap.getContentRaw();
      if (content != null && !content.isBlank()) {
        if (sb.length() > 0) sb.append("\n");
        sb.append("[forwarded] ").append(content);
      }
    }
    return sb.toString().trim();
  }

  
  private static String stripModelFooter(final String text) {
    if (text == null) return text;
    final int lastNewline = text.lastIndexOf('\n');
    if (lastNewline < 0) return text;
    final String lastLine = text.substring(lastNewline + 1).trim();
    if (lastLine.startsWith("-#") && (lastLine.contains("Opus") || lastLine.contains("Fable")
        || lastLine.contains("CoT") || lastLine.contains("ultrathink") || lastLine.contains("flair"))) {
      return text.substring(0, lastNewline).trim();
    }
    return text;
  }

  private void sendChunked(final MessageReceivedEvent event, final String text) {
    if (text.length() <= MAX_DISCORD_LENGTH) {
      event.getChannel().sendMessage(text).setSuppressEmbeds(true).queue();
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
      event.getChannel().sendMessage(text.substring(offset, end)).setSuppressEmbeds(true).queue();
      offset = end;
      sent++;
    }
  }

  private void handleRMessage(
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

    final List<ReadyCheckManager.SavedReadyCheck> savedChecks =
            ReadyCheckManager.getSavedReadyChecks(guildId);

    if (savedChecks.isEmpty()) {
      createDefaultReadyCheck(event, initiator, timeType, timeValue);
      return;
    }

    final ReadyCheckManager.SavedReadyCheck lastSavedCheck = savedChecks.get(savedChecks.size() - 1);
    startReadyCheckFromSaved(event, lastSavedCheck, initiator, timeType, timeValue);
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
}