package com.projects.listeners;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.MixMixSwirlManager;
import com.projects.ReadyCheckManager;
import com.projects.ai.FlairWordList;
import com.projects.ai.GameOfTheDayProvider;
import com.projects.ai.UserTokenStore;
import com.projects.apex.ApexTracker;
import com.projects.apex.ApexTracker.ApexMatch;
import com.projects.apex.ApexTracker.ApexPlayerData;
import com.projects.foodle.FoodleEmbedBuilder;
import com.projects.foodle.FoodleGame;
import com.projects.foodle.FoodleManager;
import com.projects.foodle.FoodleStats;
import com.projects.loldle.LoldleEmbedBuilder;
import com.projects.loldle.LoldleGame;
import com.projects.loldle.LoldleManager;
import com.projects.loldle.LoldleStats;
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
      case "ready" -> handleReadyCommand(event);
      case "apex" -> handleApex(event);
      case "foodle" -> handleFoodle(event);
      case "foodle-stats" -> handleFoodleStats(event);
      case "foodle-leaderboard" -> handleFoodleLeaderboard(event);
      case "foodle-giveup" -> handleFoodleGiveUp(event);
      case "loldle" -> handleLoldle(event);
      case "loldle-stats" -> handleLoldleStats(event);
      case "loldle-leaderboard" -> handleLoldleLeaderboard(event);
      case "usage" -> handleUsage(event);
      case "rg" -> handleRandomGame(event);
      case "mixmixswirl" -> handleMixMixSwirl(event);
      case "addword" -> handleAddWord(event);
      default -> {}
    }
  }


  private void handleApex(final SlashCommandInteractionEvent event) {
    event.deferReply().queue();
    Thread.ofVirtual().start(() -> {
      try {
        final ApexPlayerData data = ApexTracker.fetchPlayerData();
        final List<ApexMatch> matches = ApexTracker.fetchRecentMatches(5);

        final StringBuilder sb = new StringBuilder();

        final String statusDot = data.online() ? "🟢" : "⚫";
        sb.append(statusDot).append(" **player1** — Level ").append(data.level()).append("\n");
        sb.append("🏆 **").append(data.rankName());
        if (data.rankDiv() > 0) sb.append(" ").append(data.rankDiv());
        sb.append("** — ").append(data.rankScore()).append(" RP\n");
        sb.append("🎮 Currently on: **").append(data.selectedLegend()).append("**\n");

        if (!matches.isEmpty()) {
          sb.append("\n**Last ").append(matches.size()).append(" matches:**\n");
          for (final ApexMatch m : matches) {
            final String rpStr = m.rpGain() >= 0 ? "+" + m.rpGain() : String.valueOf(m.rpGain());
            final String rpEmoji = m.rpGain() >= 0 ? "📈" : "📉";
            sb.append(rpEmoji).append(" `").append(rpStr).append(" RP`");
            sb.append(" — ").append(m.legend());
            sb.append(" | #").append(m.placement());
            sb.append(" | ").append(m.kills()).append("K");
            sb.append(" | ").append(m.damage()).append(" dmg\n");
          }
        } else {
          sb.append("[text kept private]");
        }

        event.getHook().sendMessage(sb.toString()).queue();
      } catch (final Exception e) {
        logger.error("[apex] /apex command failed", e);
        event.getHook().sendMessage("❌ Couldn't fetch Apex data: `" + e.getMessage() + "`").queue();
      }
    });
  }


  private void handleFoodle(final SlashCommandInteractionEvent event) {
    final String playerId = event.getUser().getId();
    final FoodleGame game = FoodleManager.getOrCreateGame(playerId);

    if (game.isFinished()) {
      event.replyEmbeds(FoodleEmbedBuilder.buildBoard(game)).setEphemeral(true).queue();
    } else {
      event.replyEmbeds(FoodleEmbedBuilder.buildBoard(game))
          .addActionRow(
              Button.primary("foodle_guess", "📝 Guess"),
              Button.danger("foodle_giveup", "🏳️ Give Up"))
          .setEphemeral(true)
          .queue();
    }
  }

  private void handleFoodleStats(final SlashCommandInteractionEvent event) {
    final String playerId = event.getUser().getId();
    final String playerName = event.getMember() != null
        ? event.getMember().getEffectiveName() : event.getUser().getName();
    final FoodleStats stats = FoodleManager.getStats(playerId);
    event.replyEmbeds(FoodleEmbedBuilder.buildStats(stats, playerName)).setEphemeral(true).queue();
  }

  private void handleFoodleLeaderboard(final SlashCommandInteractionEvent event) {
    final var entries = FoodleManager.getLeaderboard(10);
    event.replyEmbeds(FoodleEmbedBuilder.buildLeaderboard(entries, userId -> {
      final Member m = event.getGuild().getMemberById(userId);
      return m != null ? m.getEffectiveName() : "Unknown";
    })).setEphemeral(true).queue();
  }

  private void handleFoodleGiveUp(final SlashCommandInteractionEvent event) {
    final String playerId = event.getUser().getId();
    final FoodleGame game = FoodleManager.giveUp(playerId);

    final String playerName = event.getMember() != null
        ? event.getMember().getEffectiveName() : event.getUser().getName();
    if (game.getAttemptCount() == 0 && game.isGaveUp()) {
      event.reply("[text kept private]" + game.getAnswer().toUpperCase() + "**.")
          .setEphemeral(true).queue();
      event.getChannel().sendMessage("😂 **" + playerName + "** gave up without even trying! "
          + "The word was **" + game.getAnswer().toUpperCase() + "**. Big shame pon dem 🪦").queue();
    } else {
      event.replyEmbeds(FoodleEmbedBuilder.buildBoard(game)).setEphemeral(true).queue();
      event.getChannel().sendMessage(FoodleEmbedBuilder.getLossMessage(playerName, game.getAnswer())).queue();
      event.getChannel().sendMessageEmbeds(
          FoodleEmbedBuilder.buildCompletionCard(game, playerName)).queue();
    }
  }


  private void handleLoldle(final SlashCommandInteractionEvent event) {
    final String playerId = event.getUser().getId();
    final LoldleGame game = LoldleManager.getOrCreateGame(playerId);

    event.replyEmbeds(LoldleEmbedBuilder.buildBoard(game))
        .addActionRow(
            Button.primary("loldle_guess", "\uD83C\uDFAE Guess"),
            Button.danger("loldle_giveup", "\uD83C\uDFF3\uFE0F Give Up"))
        .queue(hook -> hook.retrieveOriginal().queue(msg -> game.setBoardMessageId(msg.getId())));
  }

  private void handleLoldleStats(final SlashCommandInteractionEvent event) {
    final String playerId = event.getUser().getId();
    final String playerName = event.getMember() != null
        ? event.getMember().getEffectiveName() : event.getUser().getName();
    final LoldleStats stats = LoldleManager.getStats(playerId);
    event.replyEmbeds(LoldleEmbedBuilder.buildStats(stats, playerName)).queue();
  }

  private void handleLoldleLeaderboard(final SlashCommandInteractionEvent event) {
    final var entries = LoldleManager.getLeaderboard(10);
    event.replyEmbeds(LoldleEmbedBuilder.buildLeaderboard(entries, userId -> {
      final Member m = event.getGuild().getMemberById(userId);
      return m != null ? m.getEffectiveName() : "Unknown";
    })).queue();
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
            perUser.append(String.format("%d. **%s** — %,d tokens | $%.4f | %d reqs\n",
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

  private void handleRandomGame(final SlashCommandInteractionEvent event) {
    final GameOfTheDayProvider.Game game = GameOfTheDayProvider.getRandom();
    event.reply("🎮 **Random Game:** [" + game.name() + "](" + game.url() + ")")
        .queue();
  }


  private void handleMixMixSwirl(final SlashCommandInteractionEvent event) {
    if (event.getGuild() == null) {
      event.reply("[text kept private]").setEphemeral(true).queue();
      return;
    }
    MixMixSwirlManager.toggle(event.getGuild());
    event.reply("[text kept private]").queue();
  }

  private void handleReadyCommand(final SlashCommandInteractionEvent event) {
    final String guildId = event.getGuild().getId();
    final Member initiator = event.getMember();
    final TextChannel channel = event.getChannel().asTextChannel();

    final OptionMapping targetsOption = event.getOption("targets");
    final boolean mentionPeople = event.getOption("people", true, OptionMapping::getAsBoolean);

    if (targetsOption == null) {
      handleSavedReadyCheck(event, guildId, initiator, channel, mentionPeople);
      return;
    }

    final String targetsInput = targetsOption.getAsString();
    handleMixedTargetsReadyCheck(event, targetsInput, initiator, channel, guildId, mentionPeople);
  }

  private void handleMixedTargetsReadyCheck(
      final SlashCommandInteractionEvent event,
      final String targetsInput,
      final Member initiator,
      final TextChannel channel,
      final String guildId,
      final boolean mentionPeople) {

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

    createNewReadyCheck(event, targetMembers, initiator, guildId, channel, mentionPeople, parsed);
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
      final boolean mentionPeople,
      final ParsedTargets parsed) {

    final String readyCheckId =
        ReadyCheckManager.createUserReadyCheck(
            guildId, channel.getId(), initiator.getId(), targetMembers);

    ReadyCheckManager.setMentionPreference(readyCheckId, mentionPeople);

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

    if (ReadyCheckManager.isSpecialMode()) {
      return desc.toString().replace("ready check", "d̶̰̈ä̶̰̇ṟ̵̊k̸̰̈ ̶̰̈r̵̰̈ḭ̸̈ṫ̶̰ṵ̵̇ä̶̰l̵̰̇");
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

  private void handleAddWord(final SlashCommandInteractionEvent event) {
    final String word = event.getOption("word").getAsString().trim();
    if (word.length() > 15) {
      event.reply("Too long, flair — max 15 characters.").setEphemeral(true).queue();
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

  private void handleSavedReadyCheck(
      final SlashCommandInteractionEvent event,
      final String guildId,
      final Member initiator,
      final TextChannel channel,
      final boolean mentionPeople) {

    final List<ReadyCheckManager.SavedReadyCheck> savedChecks =
        ReadyCheckManager.getSavedReadyChecks(guildId);

    if (savedChecks.isEmpty()) {
      sendNoSavedConfigsReply(event);
      return;
    }

    if (savedChecks.size() == 1) {
      startReadyCheckFromSaved(event, savedChecks.getFirst(), initiator, channel, mentionPeople);
    } else {
      showSavedConfigMenu(event, savedChecks, mentionPeople);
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
      final List<ReadyCheckManager.SavedReadyCheck> savedChecks,
      final boolean mentionPeople) {

    final StringSelectMenu.Builder menuBuilder =
        StringSelectMenu.create("select_saved_ready_" + mentionPeople)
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
      final TextChannel channel,
      final boolean mentionPeople) {

    if (savedCheck.isUserBased()) {
      handleUserBasedSavedCheck(event, savedCheck, initiator, channel, mentionPeople);
    } else {
      handleRoleBasedSavedCheck(event, savedCheck, initiator, channel, mentionPeople);
    }
  }

  private void handleUserBasedSavedCheck(
      final SlashCommandInteractionEvent event,
      final ReadyCheckManager.SavedReadyCheck savedCheck,
      final Member initiator,
      final TextChannel channel,
      final boolean mentionPeople) {

    final List<Member> targetMembers = getValidMembersFromSaved(event, savedCheck, initiator);
    if (targetMembers.isEmpty()) {
      sendNoSavedUsersReply(event);
      return;
    }

    createUserBasedReadyCheck(event, targetMembers, initiator, channel, mentionPeople);
  }

  private void handleRoleBasedSavedCheck(
      final SlashCommandInteractionEvent event,
      final ReadyCheckManager.SavedReadyCheck savedCheck,
      final Member initiator,
      final TextChannel channel,
      final boolean mentionPeople) {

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

    createRoleBasedReadyCheck(event, targetRole, targetMembers, initiator, channel, mentionPeople);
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
      final TextChannel channel,
      final boolean mentionPeople) {

    final String readyCheckId =
        ReadyCheckManager.createUserReadyCheck(
            event.getGuild().getId(), channel.getId(), initiator.getId(), targetMembers);

    ReadyCheckManager.setMentionPreference(readyCheckId, mentionPeople);
    startUserBasedReadyCheck(event, readyCheckId, targetMembers, initiator);
  }

  private void createRoleBasedReadyCheck(
      final SlashCommandInteractionEvent event,
      final Role targetRole,
      final List<Member> targetMembers,
      final Member initiator,
      final TextChannel channel,
      final boolean mentionPeople) {

    final String readyCheckId =
        ReadyCheckManager.createReadyCheck(
            event.getGuild().getId(),
            channel.getId(),
            initiator.getId(),
            targetRole.getId(),
            targetMembers);

    ReadyCheckManager.setMentionPreference(readyCheckId, mentionPeople);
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