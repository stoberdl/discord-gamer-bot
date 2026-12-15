package com.projects.listeners;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.ReadyCheckManager;
import com.projects.ai.FlairWordList;
import com.projects.ai.GameOfTheDayProvider;
import com.projects.ai.UserTokenStore;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.selections.StringSelectMenu;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class CommandListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(CommandListener.class);

  @Override
  public void onReady(@NotNull ReadyEvent event) {
    logger.info(
        "Gamer JDA is ready! Logged in as {}#{}",
        event.getJDA().getSelfUser().getName(),
        event.getJDA().getSelfUser().getDiscriminator());
  }

  @Override
  public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
    switch (event.getName()) {
      case "ready" -> {
        if (inTextChannel(event)) handleReadyCommand(event);
      }
      case "rdungeon" -> {
        if (inTextChannel(event)) handlePresetReadyCheck(event, DUNGEON_ROSTER);
      }
      case "usage" -> handleUsage(event);
      case "rg" -> handleRandomGame(event);
      case "addword" -> handleAddWord(event);
      case "enshrouded" -> handleEnshrouded(event);
      case "listemoji" -> handleListEmoji(event);
      case "wow" -> handleWow(event);
      case "price" -> handlePrice(event);
      case "member9" -> handleAsk(event);
      default -> {}
    }
  }

  private static final String[] ENV_JOKES = {
    "consumed **%d trees**, **%,d gallons of water**, and enough electricity to power a small Caribbean island for **%d days** 🌴💧⚡",
    "vaporized **%d ancient redwoods**, boiled **%,d gallons of ocean water**, and drained **%d diesel generators** dry 🌲🌊🔋",
    "personally deforested **%d hectares**, evaporated **%,d gallons** of pristine glacier water, and blacked out **%d cities** for a week 🌍💀⚡",
    "killed **%d endangered trees**, wasted **%,d gallons** of drinking water, and used enough electricity to charge **%d Teslas** from empty 🌳🥲🚗",
    "made **%d polar bears homeless**, steam-cleaned **%,d gallons** of the Pacific Ocean, and powered **%d crypto farms** for a month 🐻‍❄️🌊⛏️"
  };

  private void handleUsage(final SlashCommandInteractionEvent event) {
    event.deferReply().queue();
    final String reportType = event.getOption("report") != null
        ? event.getOption("report").getAsString()
        : "today";
    logger.info("[usage] deferReply sent, report type={}, starting ccusage fetch on background thread", reportType);

    Thread.ofVirtual().start(() -> {
      try {
        final String ccusagePath = "/home/botuser/.npm/_npx/5032fdcfd7bcf20e/node_modules/.bin/ccusage";
        logger.info("[usage] Running: {} daily --json", ccusagePath);
        final ProcessBuilder pb = new ProcessBuilder("sh", "-c", ccusagePath + " daily --json 2>&1");
        pb.environment().put("HOME", "/home/botuser");
        final Process proc = pb.start();

        final StringBuilder sb = new StringBuilder();
        try (final BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
          String line;
          while ((line = br.readLine()) != null) sb.append(line);
        }
        final boolean finished = proc.waitFor(10, TimeUnit.SECONDS);
        if (!finished) {
          proc.destroyForcibly();
          throw new IllegalStateException("ccusage timed out after 10s");
        }

        final String raw = sb.toString();
        logger.info("[usage] ccusage raw output (first 200 chars): {}", raw.length() > 200 ? raw.substring(0, 200) : raw);

        // Strip any non-JSON prefix (ANSI codes, warnings, etc.) before the first '{'
        final int jsonStart = raw.indexOf('{');
        if (jsonStart < 0) throw new IllegalStateException("No JSON in ccusage output: " + raw);
        final JsonObject root = JsonParser.parseString(raw.substring(jsonStart)).getAsJsonObject();
        final JsonArray daily = root.getAsJsonArray("daily");

        if (daily == null || daily.size() == 0) {
          event.getHook().sendMessage("No usage data found, yuh nuh use Claude yet? 🤷").queue();
          return;
        }

        final String line1;
        if ("today".equals(reportType)) {
          // Get today's entry (last in the sorted array)
          final JsonObject today = daily.get(daily.size() - 1).getAsJsonObject();
          final String date = today.get("date").getAsString();
          final long totalTokens = today.get("totalTokens").getAsLong();
          final double cost = today.get("totalCost").getAsDouble();
          final long inputTokens = today.get("inputTokens").getAsLong();
          final long outputTokens = today.get("outputTokens").getAsLong();
          final long cacheRead = today.has("cacheReadTokens") ? today.get("cacheReadTokens").getAsLong() : 0L;
          line1 = String.format(
              "📊 **Usage for %s**\n> 🔤 Tokens: **%,d** (in: %,d | out: %,d | cache: %,d)\n> 💸 Cost: **$%.4f**",
              date, totalTokens, inputTokens, outputTokens, cacheRead, cost);

        } else {
          // Aggregate entries: weekly = last 7, total = all
          final int count = "weekly".equals(reportType) ? Math.min(7, daily.size()) : daily.size();
          final int startIdx = daily.size() - count;
          long totalTokens = 0, inputTokens = 0, outputTokens = 0, cacheRead = 0;
          double cost = 0;
          final String firstDate = daily.get(startIdx).getAsJsonObject().get("date").getAsString();
          final String lastDate = daily.get(daily.size() - 1).getAsJsonObject().get("date").getAsString();
          for (int i = startIdx; i < daily.size(); i++) {
            final JsonObject d = daily.get(i).getAsJsonObject();
            totalTokens += d.get("totalTokens").getAsLong();
            inputTokens += d.get("inputTokens").getAsLong();
            outputTokens += d.get("outputTokens").getAsLong();
            cacheRead += d.has("cacheReadTokens") ? d.get("cacheReadTokens").getAsLong() : 0L;
            cost += d.get("totalCost").getAsDouble();
          }
          final String label = "weekly".equals(reportType)
              ? String.format("Weekly Report (%s → %s)", firstDate, lastDate)
              : String.format("All-time Total (%s → %s)", firstDate, lastDate);
          line1 = String.format(
              "📊 **%s**\n> 🔤 Tokens: **%,d** (in: %,d | out: %,d | cache: %,d)\n> 💸 Cost: **$%.4f**",
              label, totalTokens, inputTokens, outputTokens, cacheRead, cost);
        }

        // Build line 2 - random env joke
        final Random rng = new Random();
        final String template = ENV_JOKES[rng.nextInt(ENV_JOKES.length)];
        final int trees = rng.nextInt(40) + 10;
        final int water = (rng.nextInt(500) + 200) * 1000;
        final int elec = rng.nextInt(15) + 5;
        final String line2 = "🌿 *Session also* " + String.format(template, trees, water, elec);

        // Build per-user breakdown from UserTokenStore (ranked numbered list)
        final var userTotals = UserTokenStore.getAll();
        final StringBuilder perUser = new StringBuilder();
        if (!userTotals.isEmpty()) {
          perUser.append("\n\n**Per-User Usage (lifetime)**\n");
          final var sorted = userTotals.entrySet().stream()
              .sorted((a, b) -> Long.compare(b.getValue().tokens(), a.getValue().tokens()))
              .limit(10)
              .toList();
          for (int i = 0; i < sorted.size(); i++) {
            final var e = sorted.get(i);
            final net.dv8tion.jda.api.entities.User u =
                event.getJDA().getUserById(e.getKey());
            final String name = u != null ? u.getName() : e.getKey();
            perUser.append(String.format("%d. **%s** - %,d tokens | $%.4f | %d reqs\n",
                i + 1, name, e.getValue().tokens(), e.getValue().cost(), e.getValue().requests()));
          }
        }

        logger.info("[usage] Sending response for reportType={} cost={}", reportType, line1);
        event.getHook().sendMessage(line1 + perUser + "\n\n" + line2).queue();

      } catch (final Exception e) {
        logger.error("[usage] Failed to fetch ccusage data", e);
        event.getHook().sendMessage("❌ Couldn't fetch usage data: `" + e.getMessage() + "`").queue();
      }
    });
  }

  // ── Random Game command ──────────────────────────────────────────

  private void handleEnshrouded(final SlashCommandInteractionEvent event) {
    final var embed = com.projects.gameserver.EnshroudedStatusMonitor.lastEmbed();
    final var reply = event.reply(com.projects.gameserver.EnshroudedStatusMonitor.slashReplyText());
    (embed == null ? reply : reply.addEmbeds(embed)).queue();
  }

  private void handleWow(final SlashCommandInteractionEvent event) {
    event.deferReply(true).queue();
    com.projects.wow.WowForeverRoster.repost()
        .thenAccept(msg -> event.getHook().editOriginal(msg).queue());
  }

  private void handlePrice(final SlashCommandInteractionEvent event) {
    final String typed = event.getOption("item", "", OptionMapping::getAsString);
    if (!com.projects.wow.WowPrices.loaded()) {
      event.reply("Prices are still loading from TSM, try again in a minute.").setEphemeral(true).queue();
      return;
    }
    com.projects.wow.WowPrices.Price p = null;
    if (typed.startsWith("id:")) {
      try { p = com.projects.wow.WowPrices.byId(Integer.parseInt(typed.substring(3))); } catch (NumberFormatException ignored) { }
    }
    if (p == null) {
      final var hits = com.projects.wow.WowPrices.search(typed, 1);
      if (!hits.isEmpty()) p = hits.get(0);
    }
    if (p == null) {
      event.reply("No TSM price for \"" + typed + "\" on WoW Forever.").setEphemeral(true).queue();
      return;
    }
    event.replyEmbeds(com.projects.wow.WowPrices.embed(p)).queue();
  }

  @Override
  public void onCommandAutoCompleteInteraction(
      @NotNull final net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent event) {
    if (!"price".equals(event.getName())) return;
    final var choices = com.projects.wow.WowPrices.search(event.getFocusedOption().getValue(), 25).stream()
        .map(p -> new net.dv8tion.jda.api.interactions.commands.Command.Choice(
            p.name().length() > 100 ? p.name().substring(0, 100) : p.name(), "id:" + p.id()))
        .toList();
    event.replyChoices(choices).queue(null, e -> { });
  }

  private void handleRandomGame(final SlashCommandInteractionEvent event) {
    final GameOfTheDayProvider.Game game = GameOfTheDayProvider.getRandom();
    event.reply("🎮 **Random Game:** [" + game.name() + "](" + game.url() + ")")
        .setSuppressEmbeds(true).queue();
  }

  /**
   * Ready checks post into plain text channels; in a thread or voice chat asTextChannel() threw
   * before the command was answered ("The application did not respond").
   */
  private static boolean inTextChannel(final SlashCommandInteractionEvent event) {
    if (event.getGuild() != null
        && event.getChannelType() == net.dv8tion.jda.api.entities.channel.ChannelType.TEXT) {
      return true;
    }
    event.reply("❌ Ready checks only work in a normal server text channel.").setEphemeral(true)
        .queue();
    return false;
  }

  private void handleReadyCommand(final SlashCommandInteractionEvent event) {
    final String guildId = event.getGuild().getId();
    final Member initiator = event.getMember();
    final TextChannel channel = event.getChannel().asTextChannel();

    final OptionMapping targetsOption = event.getOption("targets");

    if (targetsOption == null) {
      handleSavedReadyCheck(event, guildId, initiator, channel);
      return;
    }

    final String targetsInput = targetsOption.getAsString();
    handleMixedTargetsReadyCheck(event, targetsInput, initiator, channel, guildId);
  }

  private static final List<String> DUNGEON_ROSTER = List.of(
      "100000000000000001",      "100000000000000023",      "100000000000000018");
  private void handlePresetReadyCheck(
      final SlashCommandInteractionEvent event, final List<String> roster) {
    if (event.getGuild() == null) {
      event.reply("❌ This command only works in a server.").setEphemeral(true).queue();
      return;
    }
    final Guild guild = event.getGuild();
    final String guildId = guild.getId();
    final Member initiator = event.getMember();
    final TextChannel channel = event.getChannel().asTextChannel();

    // Resolve roster IDs to members from the guild cache; skip any not present.
    final ParsedTargets parsed = new ParsedTargets();
    for (final String id : roster) {
      final Member member = guild.getMemberById(id);
      if (member != null) {
        parsed.addMember(member);
      }
    }

    if (parsed.getAllMembers().isEmpty()) {
      event.reply("❌ None of the roster members are in this server.").setEphemeral(true).queue();
      return;
    }

    final List<Member> targetMembers = getFilteredTargetMembers(parsed, initiator);
    if (targetMembers.isEmpty()) {
      sendSelfOnlyReply(event);
      return;
    }

    final String existingCheckId = findExistingReadyCheck(guildId, targetMembers, initiator);
    if (existingCheckId != null) {
      handleExistingCheck(event, existingCheckId);
      return;
    }

    createNewReadyCheck(event, targetMembers, initiator, guildId, channel, parsed);
  }

  private void handleMixedTargetsReadyCheck(
      final SlashCommandInteractionEvent event,
      final String targetsInput,
      final Member initiator,
      final TextChannel channel,
      final String guildId) {

    final ParsedTargets parsed = parseTargetsInput(event, targetsInput);

    if (parsed.getAllMembers().isEmpty()) {
      sendNoValidTargetsReply(event);
      return;
    }

    final List<Member> targetMembers = getFilteredTargetMembers(parsed, initiator);
    if (targetMembers.isEmpty()) {
      sendSelfOnlyReply(event);
      return;
    }

    final String existingCheckId = findExistingReadyCheck(guildId, targetMembers, initiator);
    if (existingCheckId != null) {
      handleExistingCheck(event, existingCheckId);
      return;
    }

    createNewReadyCheck(event, targetMembers, initiator, guildId, channel, parsed);
  }

  private void sendNoValidTargetsReply(final SlashCommandInteractionEvent event) {
    event
        .reply(
            """
            ❌ No valid targets found! Examples:
            • `@GameRole` - Ready check for a role
            • `@Alice @Bob @Charlie` - Ready check for specific users
            • `@GameRole @Alice @Bob` - Ready check for role + additional users\
            """)
        .setEphemeral(true)
        .queue();
  }

  private void sendSelfOnlyReply(final SlashCommandInteractionEvent event) {
    event.reply("❌ You can't start a ready check with only yourself!").setEphemeral(true).queue();
  }

  private List<Member> getFilteredTargetMembers(
      final ParsedTargets parsed, final Member initiator) {
    return parsed.getAllMembers().stream().filter(member -> !member.equals(initiator)).toList();
  }

  private String findExistingReadyCheck(
      final String guildId, final List<Member> targetMembers, final Member initiator) {
    final List<String> targetUserIds = targetMembers.stream().map(Member::getId).toList();
    return ReadyCheckManager.findExistingReadyCheck(guildId, targetUserIds, initiator.getId());
  }

  private void handleExistingCheck(
      final SlashCommandInteractionEvent event, final String existingCheckId) {
    ReadyCheckManager.resendExistingReadyCheck(existingCheckId, event.getJDA());
    event
        .reply(
            "♻️ Found an existing ready check with the same members! Refreshing that one"
                + " instead.")
        .setEphemeral(true)
        .queue();
  }

  private void createNewReadyCheck(
      final SlashCommandInteractionEvent event,
      final List<Member> targetMembers,
      final Member initiator,
      final String guildId,
      final TextChannel channel,
      final ParsedTargets parsed) {

    final String readyCheckId =
        ReadyCheckManager.createUserReadyCheck(
            guildId, channel.getId(), initiator.getId(), targetMembers);

    final String description = buildDescription(initiator, parsed);

    ReadyCheckManager.createReadyCheckResponse(
        event, readyCheckId, targetMembers, initiator, description);
  }

  private ParsedTargets parseTargetsInput(
      final SlashCommandInteractionEvent event, final String input) {
    final ParsedTargets result = new ParsedTargets();

    parseRoleMentions(event, input, result);
    parseUserMentions(event, input, result);

    if (result.getAllMembers().isEmpty() && result.getRoles().isEmpty()) {
      parseByNames(event, input, result);
    }

    return result;
  }

  private void parseRoleMentions(
      final SlashCommandInteractionEvent event, final String input, final ParsedTargets result) {
    final Pattern roleMentionPattern = Pattern.compile("<@&(\\d+)>");
    final Matcher roleMatcher = roleMentionPattern.matcher(input);

    while (roleMatcher.find()) {
      final String roleId = roleMatcher.group(1);
      final Role role = event.getGuild().getRoleById(roleId);
      if (role != null) {
        result.addRole(role);
        final List<Member> roleMembers = event.getGuild().getMembersWithRoles(role);
        result.addMembers(roleMembers);
      }
    }
  }

  private void parseUserMentions(
      final SlashCommandInteractionEvent event, final String input, final ParsedTargets result) {
    final Pattern userMentionPattern = Pattern.compile("<@!?(\\d+)>");
    final Matcher userMatcher = userMentionPattern.matcher(input);

    while (userMatcher.find()) {
      final String userId = userMatcher.group(1);
      final Member member = event.getGuild().getMemberById(userId);
      if (member != null) {
        result.addMember(member);
      }
    }
  }

  private void parseByNames(
      final SlashCommandInteractionEvent event, final String input, final ParsedTargets result) {
    final String[] parts = input.split("\\s+");
    for (final String part : parts) {
      final String trimmedPart = part.trim();
      if (!trimmedPart.isEmpty()) {
        final List<Member> foundMembers =
            event.getGuild().getMembersByEffectiveName(trimmedPart, true);
        if (!foundMembers.isEmpty()) {
          result.addMember(foundMembers.getFirst());
        }
      }
    }
  }

  private String buildDescription(final Member initiator, final ParsedTargets parsed) {
    final StringBuilder desc =
        new StringBuilder("**" + initiator.getEffectiveName() + "** started a ready check");

    final List<String> parts = new ArrayList<>();

    if (!parsed.getRoles().isEmpty()) {
      final String roleNames =
          parsed.getRoles().stream()
              .map(Role::getAsMention)
              .collect(java.util.stream.Collectors.joining(", "));
      parts.add("for " + roleNames);
    }

    if (!parsed.getDirectUsers().isEmpty()) {
      if (parts.isEmpty()) {
        parts.add("for specific users");
      } else {
        parts.add("+ specific users");
      }
    }

    if (!parts.isEmpty()) {
      desc.append(" ").append(String.join(" ", parts));
    }

    return desc.toString();
  }

  private static final class ParsedTargets {
    private final Set<Role> roles = new HashSet<>();
    private final Set<Member> directUsers = new HashSet<>();
    private final Set<Member> allMembers = new HashSet<>();

    public void addRole(final Role role) {
      roles.add(role);
    }

    public void addMember(final Member member) {
      directUsers.add(member);
      allMembers.add(member);
    }

    public void addMembers(final List<Member> members) {
      allMembers.addAll(members);
    }

    public Set<Role> getRoles() {
      return roles;
    }

    public Set<Member> getDirectUsers() {
      return directUsers;
    }

    public List<Member> getAllMembers() {
      return new ArrayList<>(allMembers);
    }
  }

  // ── /addword command ─────────────────────────────────────────────

  private void handleListEmoji(final SlashCommandInteractionEvent event) {
    event.deferReply().queue();
    event
        .getJDA()
        .retrieveApplicationEmojis()
        .queue(
            emojis ->
                event
                    .getHook()
                    .editOriginalEmbeds(EmojiListPaginator.buildEmbed(emojis, 0))
                    .setComponents(
                        EmojiListPaginator.buildButtons(0, EmojiListPaginator.pageCount(emojis)))
                    .queue(),
            err -> {
              logger.error("[listemoji] failed to fetch application emojis", err);
              event.getHook().editOriginal("couldn't pull the bot's emojis - try again").queue();
            });
  }

  private void handleAddWord(final SlashCommandInteractionEvent event) {
    final String word = event.getOption("word").getAsString().trim();
    if (word.length() > 15) {
      event.reply("Too long, flair - max 15 characters.").setEphemeral(true).queue();
      return;
    }
    if (word.isEmpty()) {
      event.reply("Empty word? Nuh ramp wid mi.").setEphemeral(true).queue();
      return;
    }
    final boolean added = FlairWordList.addWord(word);
    if (!added) {
      event.reply("**" + word + "** already in di list (or list full).").setEphemeral(true).queue();
      return;
    }
    event.reply("Added **" + word + "** to di list. " + FlairWordList.size() + " word(s) total.").queue();
  }


  private static final int MAX_DISCORD_LENGTH = 2000;
  private static final int MAX_CHUNKS = 5;
  /** Strips a Claude blocking-question wrapper (%%ASK{...}%%) down to just the question text. */
  private static final Pattern ASK_PATTERN = Pattern.compile("%%ASK\\{.*?\\}%%", Pattern.DOTALL);

  private void handleAsk(final SlashCommandInteractionEvent event) {
    final OptionMapping messageOption = event.getOption("message");
    final String message = messageOption != null ? messageOption.getAsString().trim() : "";
    if (message.isEmpty()) {
      event.reply("Say something.").setEphemeral(true).queue();
      return;
    }

    final String jailbreakRule = com.projects.ai.JailbreakFilter.matchedRule(message);
    if (jailbreakRule != null) {
      com.projects.ai.JailbreakFilter.logTrip(jailbreakRule, event.getUser().getName(),
          event.getUser().getId(), event.getChannel().getName(), event.getChannel().getId(),
          message);
      event.reply("Yuh really ah try dat? 😒 Mi nuh swing dat way widout consent bredda. Step off.")
          .setEphemeral(true).queue();
      return;
    }

    final long ageMs = interactionAgeMs(event.getIdLong(), System.currentTimeMillis());
    logger.info("[slash-member9] interaction {} reached bot {}ms after creation (guild={})",
        event.getId(), ageMs, event.isFromGuild() ? event.getGuild().getId() : "dm");
    final java.util.concurrent.CompletableFuture<?> ack = event.deferReply().submit();

    final String userId = event.getUser().getId();
    final Member member = event.getMember();
    final String requesterName = event.getUser().getName();
    final String askerName = member != null ? member.getEffectiveName()
        : event.getUser().getEffectiveName();
    final boolean fromGuild = event.isFromGuild();
    final String guildId = fromGuild ? event.getGuild().getId() : null;
    final String channelId = event.getChannel().getId();

    // Match the mention path's default model: opus for opus guilds, sonnet elsewhere / in DMs.
    final boolean opusGuild = fromGuild && com.projects.botconfig.AiConfig.isOpusGuild(guildId);
    final String model = opusGuild ? "opus-high" : "sonnet";
    Thread.startVirtualThread(() -> {
      try {
        final String allowedTools = com.projects.botconfig.AiConfig.getChatToolsFlag(userId);

        // Build context: master-log reference always, plus server context when in a guild
        // (gives Claude channel/role/member IDs).
        String conversationContext = MessageListener.loadMasterLog();
        if (fromGuild && member != null) {
          final String serverContext =
              com.projects.ai.ServerContextBuilder.build(event.getGuild(), member);
          conversationContext = (conversationContext == null || conversationContext.isEmpty())
              ? serverContext : conversationContext + "\n\n" + serverContext;
        }
        conversationContext = com.projects.ai.RuleStore.inject(conversationContext, message);
        conversationContext = (conversationContext == null || conversationContext.isEmpty())
            ? SLASH_BREVITY_HINT : conversationContext + "\n\n" + SLASH_BREVITY_HINT;

        com.projects.ai.ClaudeCallLog.mark(com.projects.ai.ClaudeCallLog.USER,
            "slash-member9", channelId, userId);
        final com.projects.ai.ClaudeCliRunner.ChatTurn turn =
            com.projects.ai.ClaudeCliRunner.runChatTurn(
                message, model, allowedTools, conversationContext, userId,
                slashResumeSession(channelId), null, channelId, guildId);
        final String response = turn.text();
        final String newSessionId = turn.sessionId();

        // Track the channel's latest session so follow-up @/r messages can pick it up.
        com.projects.ai.ChatSessionStore.putChannelSession(channelId, newSessionId);

        final var result = com.projects.ai.DiscordCommandExecutor.parseAndExecute(
            response, event.getJDA(), channelId, member, null, userId);

        if (ackFailed(ack)) {
          logger.warn("[slash-member9] ack failed for {} ({}ms old), sending answer by DM",
              requesterName, ageMs);
          final String dmText = result.hasText()
              ? ASK_PATTERN.matcher(result.text()).replaceAll("").trim() : "";
          final String body = "-# /member9 reply (Discord dropped the slash response)\n"
              + (dmText.isEmpty() ? "..." : dmText);
          event.getUser().openPrivateChannel().queue(dm -> {
            for (int i = 0; i < body.length() && i < MAX_DISCORD_LENGTH * MAX_CHUNKS;
                i += MAX_DISCORD_LENGTH) {
              dm.sendMessage(body.substring(i, Math.min(body.length(), i + MAX_DISCORD_LENGTH)))
                  .setSuppressEmbeds(true).queue();
            }
          }, err -> logger.error("[slash-member9] DM fallback failed", err));
          return;
        }

        boolean sentSomething = false;
        if (result.hasText() && !result.text().isBlank()) {
          String textToSend = ASK_PATTERN.matcher(result.text()).replaceAll("").trim();
          if (!textToSend.isEmpty()) {
            textToSend = com.projects.ai.PersonaStore.appendPersonaFooter(textToSend, newSessionId);
            textToSend = askedHeader(askerName, message) + textToSend;
            com.projects.ai.ConversationLogger.logResponse("[slash] " + textToSend, model);
            sendChunkedFollowup(event, textToSend, newSessionId);
            sentSomething = true;
          }
        }
        if (result.hasEmbeds()) {
          // gif urls, embeds and the error echo are model/user text too (review a268008 F2)
          event.getHook().sendMessageEmbeds(result.embeds())
              .setAllowedMentions(SLASH_MENTIONS).queue();
          sentSomething = true;
        }
        if (result.hasGifs()) {
          for (final String gifUrl : result.gifUrls()) {
            event.getHook().sendMessage(gifUrl).setAllowedMentions(SLASH_MENTIONS).queue();
          }
          sentSomething = true;
        }
        if (result.hasImages()) {
          for (final String imagePath : result.imagePaths()) {
            final java.io.File imageFile = new java.io.File(imagePath);
            if (imageFile.exists()) {
              event.getHook()
                  .sendFiles(net.dv8tion.jda.api.utils.FileUpload.fromData(imageFile, imageFile.getName()))
                  .queue(msg -> imageFile.delete());
              sentSomething = true;
            }
          }
        }

        if (!sentSomething) {
          // A turn that posted live still has to finish the deferred interaction.
          event.getHook().sendMessage(turn.postedIds().isEmpty() ? "..." : "-# posted ↑").queue();
        }
      } catch (final Exception e) {
        logger.error("[slash-member9] failed for {}", requesterName, e);
        event.getHook().sendMessage("rahtid - something broke: " + e.getMessage())
            .setAllowedMentions(SLASH_MENTIONS).queue();
      }
    });
  }

  
  static final String SLASH_BREVITY_HINT =
      "THIS TURN IS A /member9 SLASH ANSWER posted publicly in a channel (often another server). "
          + "A header with the question is added for you. Give ONLY the direct answer or the list "
          + "asked for. No preamble, no recap of the question or the image, no side commentary, "
          + "no extra offers, no filler lines. Shortest correct reply wins.";

  
  static final java.util.EnumSet<net.dv8tion.jda.api.entities.Message.MentionType> SLASH_MENTIONS =
      com.projects.ai.PostGuard.SAFE_MENTIONS;

  /** Longest question echoed back in the "asked:" header before it gets cut with an ellipsis. */
  static final int ASKED_HEADER_MAX = 300;

  
  static String askedHeader(final String name, final String question) {
    String q = question == null ? "" : question.strip().replaceAll("\\s*\\n\\s*", " ");
    if (q.length() > ASKED_HEADER_MAX) {
      q = q.substring(0, ASKED_HEADER_MAX).strip() + "…";
    }
    return "**" + name + "** asked: " + q + "\n\n";
  }

  /** Milliseconds between a Discord snowflake's creation and {@code nowMs}. */
  static long interactionAgeMs(final long snowflake, final long nowMs) {
    return nowMs - net.dv8tion.jda.api.utils.TimeUtil.getTimeCreated(snowflake)
        .toInstant().toEpochMilli();
  }

  /** True once the defer ack has finished with an error (e.g. 10062 Unknown interaction). */
  static boolean ackFailed(final java.util.concurrent.Future<?> ack) {
    try {
      ack.get(10, TimeUnit.SECONDS);
      return false;
    } catch (final Exception e) {
      logger.warn("Slash command defer ack failed: {}", e.toString());
      return true;
    }
  }

  
  static String slashResumeSession(final String channelId) {
    return com.projects.ai.ChatSessionStore.getRecentChannelSession(channelId);
  }

  /**
   * Sends text back through the interaction hook, splitting on the 2000-char Discord limit. Each
   * sent message is mapped to {@code sessionId} so a reply to it resumes the same chat.
   */
  private void sendChunkedFollowup(final SlashCommandInteractionEvent event, final String text,
      final String sessionId) {
    if (text.length() <= MAX_DISCORD_LENGTH) {
      event.getHook().sendMessage(text).setSuppressEmbeds(true)
          .setAllowedMentions(SLASH_MENTIONS)
          .queue(msg -> com.projects.ai.ChatSessionStore.put(msg.getId(), sessionId));
      return;
    }
    int offset = 0;
    int sent = 0;
    while (offset < text.length() && sent < MAX_CHUNKS) {
      int end = Math.min(offset + MAX_DISCORD_LENGTH, text.length());
      if (end < text.length()) {
        final int nl = text.lastIndexOf('\n', end);
        if (nl > offset) end = nl;
      }
      event.getHook().sendMessage(text.substring(offset, end)).setSuppressEmbeds(true)
          .setAllowedMentions(SLASH_MENTIONS)
          .queue(msg -> com.projects.ai.ChatSessionStore.put(msg.getId(), sessionId));
      offset = end;
      sent++;
    }
  }

  private void handleSavedReadyCheck(
      final SlashCommandInteractionEvent event,
      final String guildId,
      final Member initiator,
      final TextChannel channel) {

    final List<ReadyCheckManager.SavedReadyCheck> savedChecks =
        ReadyCheckManager.getSavedReadyChecks(guildId);

    if (savedChecks.isEmpty()) {
      sendNoSavedConfigsReply(event);
      return;
    }

    if (savedChecks.size() == 1) {
      startReadyCheckFromSaved(event, savedChecks.getFirst(), initiator, channel);
    } else {
      showSavedConfigMenu(event, savedChecks);
    }
  }

  private void sendNoSavedConfigsReply(final SlashCommandInteractionEvent event) {
    event
        .reply(
            """
            No saved ready check configurations found!
            **Usage:**
            • `/ready targets:@RoleName` - Ready check for a role
            • `/ready targets:@user1 @user2` - Ready check for specific users
            • Use 'Save for Later' button to save configurations\
            """)
        .setEphemeral(true)
        .queue();
  }

  private void showSavedConfigMenu(
      final SlashCommandInteractionEvent event,
      final List<ReadyCheckManager.SavedReadyCheck> savedChecks) {

    final StringSelectMenu.Builder menuBuilder =
        StringSelectMenu.create("select_saved_ready")
            .setPlaceholder("Choose a saved ready check configuration...");

    for (final ReadyCheckManager.SavedReadyCheck savedCheck : savedChecks) {
      addMenuOption(event, savedCheck, menuBuilder);
    }

    event
        .reply("Select a saved ready check configuration:")
        .addActionRow(menuBuilder.build())
        .setEphemeral(true)
        .queue();
  }

  private void addMenuOption(
      final SlashCommandInteractionEvent event,
      final ReadyCheckManager.SavedReadyCheck savedCheck,
      final StringSelectMenu.Builder menuBuilder) {

    if (savedCheck.isUserBased()) {
      menuBuilder.addOption(
          "User Group (" + savedCheck.getUserIds().size() + " users)",
          "users_" + savedCheck.getUserIds().hashCode(),
          "Ready check for specific users");
    } else {
      final Role role = event.getGuild().getRoleById(savedCheck.getRoleId());
      final String roleName = role != null ? role.getName() : "Unknown Role";
      menuBuilder.addOption(roleName, savedCheck.getRoleId(), "Ready check for " + roleName);
    }
  }

  private void startReadyCheckFromSaved(
      final SlashCommandInteractionEvent event,
      final ReadyCheckManager.SavedReadyCheck savedCheck,
      final Member initiator,
      final TextChannel channel) {

    if (savedCheck.isUserBased()) {
      handleUserBasedSavedCheck(event, savedCheck, initiator, channel);
    } else {
      handleRoleBasedSavedCheck(event, savedCheck, initiator, channel);
    }
  }

  private void handleUserBasedSavedCheck(
      final SlashCommandInteractionEvent event,
      final ReadyCheckManager.SavedReadyCheck savedCheck,
      final Member initiator,
      final TextChannel channel) {

    final List<Member> targetMembers = getValidMembersFromSaved(event, savedCheck, initiator);
    if (targetMembers.isEmpty()) {
      sendNoSavedUsersReply(event);
      return;
    }

    createUserBasedReadyCheck(event, targetMembers, initiator, channel);
  }

  private void handleRoleBasedSavedCheck(
      final SlashCommandInteractionEvent event,
      final ReadyCheckManager.SavedReadyCheck savedCheck,
      final Member initiator,
      final TextChannel channel) {

    final Role targetRole = event.getGuild().getRoleById(savedCheck.getRoleId());
    if (targetRole == null) {
      sendRoleNotExistsReply(event);
      return;
    }

    final List<Member> targetMembers = getRoleMembers(event, targetRole, initiator);
    if (targetMembers.isEmpty()) {
      sendNoRoleMembersReply(event, targetRole);
      return;
    }

    createRoleBasedReadyCheck(event, targetRole, targetMembers, initiator, channel);
  }

  private List<Member> getValidMembersFromSaved(
      final SlashCommandInteractionEvent event,
      final ReadyCheckManager.SavedReadyCheck savedCheck,
      final Member initiator) {

    final List<Member> targetMembers = new ArrayList<>();
    for (final String userId : savedCheck.getUserIds()) {
      if (!userId.equals(initiator.getId())) {
        final Member member = event.getGuild().getMemberById(userId);
        if (member != null) {
          targetMembers.add(member);
        }
      }
    }
    return targetMembers;
  }

  private List<Member> getRoleMembers(
      final SlashCommandInteractionEvent event, final Role targetRole, final Member initiator) {
    return event.getGuild().getMembersWithRoles(targetRole).stream()
        .filter(member -> !member.equals(initiator))
        .toList();
  }

  private void sendNoSavedUsersReply(final SlashCommandInteractionEvent event) {
    event
        .reply("No other saved users found or they are no longer in the server!")
        .setEphemeral(true)
        .queue();
  }

  private void sendRoleNotExistsReply(final SlashCommandInteractionEvent event) {
    event.reply("The saved role no longer exists!").setEphemeral(true).queue();
  }

  private void sendNoRoleMembersReply(
      final SlashCommandInteractionEvent event, final Role targetRole) {
    event
        .reply("No other members found with the role: " + targetRole.getAsMention())
        .setEphemeral(true)
        .queue();
  }

  private void createUserBasedReadyCheck(
      final SlashCommandInteractionEvent event,
      final List<Member> targetMembers,
      final Member initiator,
      final TextChannel channel) {

    final String readyCheckId =
        ReadyCheckManager.createUserReadyCheck(
            event.getGuild().getId(), channel.getId(), initiator.getId(), targetMembers);

    startUserBasedReadyCheck(event, readyCheckId, targetMembers, initiator);
  }

  private void createRoleBasedReadyCheck(
      final SlashCommandInteractionEvent event,
      final Role targetRole,
      final List<Member> targetMembers,
      final Member initiator,
      final TextChannel channel) {

    final String readyCheckId =
        ReadyCheckManager.createReadyCheck(
            event.getGuild().getId(),
            channel.getId(),
            initiator.getId(),
            targetRole.getId(),
            targetMembers);

    startRoleBasedReadyCheck(event, readyCheckId, targetRole, targetMembers, initiator);
  }

  private void startUserBasedReadyCheck(
      final SlashCommandInteractionEvent event,
      final String readyCheckId,
      final List<Member> targetMembers,
      final Member initiator) {
    ReadyCheckManager.createReadyCheckResponse(
        event,
        readyCheckId,
        targetMembers,
        initiator,
        "**" + initiator.getEffectiveName() + "** started a ready check for specific users");
  }

  private void startRoleBasedReadyCheck(
      final SlashCommandInteractionEvent event,
      final String readyCheckId,
      final Role targetRole,
      final List<Member> targetMembers,
      final Member initiator) {
    ReadyCheckManager.createReadyCheckResponse(
        event,
        readyCheckId,
        targetMembers,
        initiator,
        "**"
            + initiator.getEffectiveName()
            + "** started a ready check for "
            + targetRole.getAsMention());
  }
}