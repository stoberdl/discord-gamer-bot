package com.projects.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.apex.ApexTracker;
import com.projects.apex.ApexTracker.ApexMatch;
import com.projects.apex.ApexTracker.ApexPlayerData;
import com.projects.foodle.FoodleEmbedBuilder;
import com.projects.foodle.FoodleManager;
import com.projects.loldle.LoldleEmbedBuilder;
import com.projects.loldle.LoldleManager;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Allows R to invoke its own slash commands programmatically via %%CMD blocks.
 * Sends output directly to a text channel (no SlashCommandInteractionEvent needed).
 */
public final class BotSlashExecutor {
  private static final Logger logger = LoggerFactory.getLogger(BotSlashExecutor.class);

  private BotSlashExecutor() {}

  /**
   * Execute a slash command by name, sending results to the given channel.
   *
   * @param jda       the JDA instance
   * @param channelId target channel
   * @param cmd       JSON with "command" (string) and optional "options" (object)
   */
  public static void execute(final JDA jda, final String channelId, final JsonObject cmd) {
    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      logger.warn("[bot-slash] Channel not found: {}", channelId);
      return;
    }

    final String command = cmd.has("command") ? cmd.get("command").getAsString() : "";
    final JsonObject options = cmd.has("options") ? cmd.getAsJsonObject("options") : new JsonObject();

    logger.info("[bot-slash] Executing /{} in channel {} with options {}", command, channelId, options);

    Thread.ofVirtual().start(() -> {
      try {
        switch (command) {
          case "rg" -> executeRandomGame(channel);
          case "apex" -> executeApex(channel);
          case "usage" -> executeUsage(channel, jda, options);
          case "foodle-leaderboard" -> executeFoodleLeaderboard(channel);
          case "loldle-leaderboard" -> executeLoldleLeaderboard(channel);
          case "foodle-stats" -> executeFoodleStats(channel, options);
          case "loldle-stats" -> executeLoldleStats(channel, options);
          default -> channel.sendMessage("❌ Unknown command: `/" + command + "`").queue();
        }
      } catch (final Exception e) {
        logger.error("[bot-slash] Failed to execute /{}", command, e);
        channel.sendMessage("❌ Failed to run `/" + command + "`: " + e.getMessage()).queue();
      }
    });
  }

  private static void executeRandomGame(final TextChannel channel) {
    final GameOfTheDayProvider.Game game = GameOfTheDayProvider.getRandom();
    channel.sendMessage("🎮 **Random Game:** [" + game.name() + "](" + game.url() + ")").queue();
  }

  private static void executeApex(final TextChannel channel) {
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

      channel.sendMessage(sb.toString()).queue();
    } catch (final Exception e) {
      channel.sendMessage("❌ Couldn't fetch Apex data: `" + e.getMessage() + "`").queue();
    }
  }

  private static final String[] ENV_JOKES = {
      "consumed **%d trees**, **%,d gallons of water**, and enough electricity to power a small Caribbean island for **%d days** 🌴💧⚡",
      "vaporized **%d ancient redwoods**, boiled **%,d gallons of ocean water**, and drained **%d diesel generators** dry 🌲🌊🔋",
      "personally deforested **%d hectares**, evaporated **%,d gallons** of pristine glacier water, and blacked out **%d cities** for a week 🌍💀⚡",
  };

  private static void executeUsage(final TextChannel channel, final JDA jda, final JsonObject options) {
    try {
      final String reportType = options.has("report") ? options.get("report").getAsString() : "today";
      final String ccusagePath = "/home/botuser/.npm/_npx/5032fdcfd7bcf20e/node_modules/.bin/ccusage";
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
        throw new IllegalStateException("ccusage timed out");
      }

      final String raw = sb.toString();
      final int jsonStart = raw.indexOf('{');
      if (jsonStart < 0) throw new IllegalStateException("No JSON in ccusage output");
      final JsonObject root = JsonParser.parseString(raw.substring(jsonStart)).getAsJsonObject();
      final var daily = root.getAsJsonArray("daily");

      if (daily == null || daily.isEmpty()) {
        channel.sendMessage("No usage data found 🤷").queue();
        return;
      }

      final String line1;
      if ("today".equals(reportType)) {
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

      // Per-user breakdown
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
          final net.dv8tion.jda.api.entities.User u = jda.getUserById(e.getKey());
          final String name = u != null ? u.getName() : e.getKey();
          perUser.append(String.format("%d. **%s** — %,d tokens | $%.4f | %d reqs\n",
              i + 1, name, e.getValue().tokens(), e.getValue().cost(), e.getValue().requests()));
        }
      }

      final Random rng = new Random();
      final String template = ENV_JOKES[rng.nextInt(ENV_JOKES.length)];
      final String line2 = "🌿 *Session also* " + String.format(template,
          rng.nextInt(40) + 10, (rng.nextInt(500) + 200) * 1000, rng.nextInt(15) + 5);

      channel.sendMessage(line1 + perUser + "\n\n" + line2).queue();
    } catch (final Exception e) {
      channel.sendMessage("❌ Couldn't fetch usage data: `" + e.getMessage() + "`").queue();
    }
  }

  private static void executeFoodleLeaderboard(final TextChannel channel) {
    final var entries = FoodleManager.getLeaderboard(10);
    final var guild = channel.getGuild();
    channel.sendMessageEmbeds(FoodleEmbedBuilder.buildLeaderboard(entries, userId -> {
      final Member m = guild.getMemberById(userId);
      return m != null ? m.getEffectiveName() : "Unknown";
    })).queue();
  }

  private static void executeLoldleLeaderboard(final TextChannel channel) {
    final var entries = LoldleManager.getLeaderboard(10);
    final var guild = channel.getGuild();
    channel.sendMessageEmbeds(LoldleEmbedBuilder.buildLeaderboard(entries, userId -> {
      final Member m = guild.getMemberById(userId);
      return m != null ? m.getEffectiveName() : "Unknown";
    })).queue();
  }

  private static void executeFoodleStats(final TextChannel channel, final JsonObject options) {
    final String userId = options.has("user") ? options.get("user").getAsString() : null;
    if (userId == null) {
      channel.sendMessage("[text kept private]").queue();
      return;
    }
    final var stats = FoodleManager.getStats(userId);
    final Member m = channel.getGuild().getMemberById(userId);
    final String name = m != null ? m.getEffectiveName() : "Unknown";
    channel.sendMessageEmbeds(FoodleEmbedBuilder.buildStats(stats, name)).queue();
  }

  private static void executeLoldleStats(final TextChannel channel, final JsonObject options) {
    final String userId = options.has("user") ? options.get("user").getAsString() : null;
    if (userId == null) {
      channel.sendMessage("[text kept private]").queue();
      return;
    }
    final var stats = LoldleManager.getStats(userId);
    final Member m = channel.getGuild().getMemberById(userId);
    final String name = m != null ? m.getEffectiveName() : "Unknown";
    channel.sendMessageEmbeds(LoldleEmbedBuilder.buildStats(stats, name)).queue();
  }
}
