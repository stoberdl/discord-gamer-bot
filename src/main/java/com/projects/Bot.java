package com.projects;

import com.projects.ai.AdvertisementScheduler;
import com.projects.ai.ChannelRenameQueue;
import com.projects.ai.FlairWordList;
import com.projects.ai.DailyMessageScheduler;
import com.projects.ai.NightlyCompactionScheduler;
import com.projects.ai.ReminderScheduler;
import com.projects.apex.ApexTracker;
import com.projects.botconfig.BotConfig;
import com.projects.listeners.*;
import java.io.File;
import java.nio.file.Files;
import java.util.EnumSet;
import java.util.List;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.cache.CacheFlag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.projects.ReadyCheckManager.initializeBotAvatar;

public final class Bot {
  private static final Logger logger = LoggerFactory.getLogger(Bot.class);
  private static JDA jda;

  private Bot() {}

  public static void main(final String[] args) {
    final String botToken = BotConfig.getBotToken();

    if (botToken.isEmpty()) {
      logger.error("Bot token not found in environment. Please provide a valid token.");
      return;
    }

    validateSupabaseConfig();

    try {
      jda =
          JDABuilder.createDefault(botToken)
              .enableIntents(EnumSet.allOf(GatewayIntent.class))
              .enableCache(CacheFlag.MEMBER_OVERRIDES)
              .setMemberCachePolicy(MemberCachePolicy.ALL)
              .addEventListeners(new CommandListener())
              .addEventListeners(new MessageListener())
              .addEventListeners(new ModalListener())
              .addEventListeners(new ButtonListener())
              .addEventListeners(new SelectionMenuListener())
              .addEventListeners(new MessageDeleteListener())
              .build();

      jda.awaitReady();
      logger.info("Bot is online and ready!");

      ReadyCheckManager.setJDA(jda);
      ChannelRenameQueue.getInstance().init(jda);
      FlairWordList.loadFromDatabase();
      registerSlashCommands();
      initializeBotAvatar();
      reportBuildFailure();
      reportTestFailure();
      NightlyCompactionScheduler.start(jda);
      DailyMessageScheduler.start(jda);
      ApexTracker.start(jda);
      VoiceLandmineScheduler.start(jda);
      AdvertisementScheduler.start(jda);
      MixMixSwirlManager.autoStart(jda);
      ReminderScheduler.start(jda);
    } catch (final InterruptedException e) {
      logger.error("Bot startup was interrupted: ", e);
      Thread.currentThread().interrupt();
    } catch (final Exception e) {
      logger.error("Error starting the bot: ", e);
    }
  }

  private static void validateSupabaseConfig() {
    String supabaseUrl = System.getenv("SUPABASE_URL");
    String supabaseKey = System.getenv("SUPABASE_KEY");

    if (supabaseUrl == null || supabaseUrl.isEmpty()) {
      logger.error("SUPABASE_URL environment variable not set!");
      throw new IllegalStateException("Supabase URL not configured");
    }

    if (supabaseKey == null || supabaseKey.isEmpty()) {
      logger.error("SUPABASE_KEY environment variable not set!");
      throw new IllegalStateException("Supabase key not configured");
    }

    logger.info("Supabase configuration validated");
  }

  private static void reportBuildFailure() {
    try {
      final File errorFile = new File("/app/last-build-error.txt");
      if (errorFile.exists()) {
        final String error = Files.readString(errorFile.toPath());
        logger.warn("Previous build failed: {}", error);

        final String buildFailChannelId = "1376711501414400068";
        final net.dv8tion.jda.api.entities.channel.concrete.TextChannel channel =
            jda.getTextChannelById(buildFailChannelId);

        if (channel != null) {
          final String msg = error.length() > 1800
              ? error.substring(0, 1800) + "..." : error;
          channel.sendMessage("**Build failed — rolled back to last good version.**\n" + msg + " (￣﹏￣；)").queue();
        } else {
          logger.warn("Build failure channel {} not found", buildFailChannelId);
        }
        errorFile.delete();
      }
    } catch (final Exception e) {
      logger.error("Failed to report build error", e);
    }
  }

  private static void reportTestFailure() {
    try {
      final File errorFile = new File("/app/test-failures.txt");
      if (errorFile.exists()) {
        final String error = Files.readString(errorFile.toPath());
        logger.warn("Tests failed on last rebuild: {}", error);

        final String buildFailChannelId = "1376711501414400068";
        final net.dv8tion.jda.api.entities.channel.concrete.TextChannel channel =
            jda.getTextChannelById(buildFailChannelId);

        if (channel != null) {
          final String msg = error.length() > 1800
              ? error.substring(0, 1800) + "..." : error;
          channel.sendMessage("**Tests failed on rebuild — rolled back to last good version.**\n" + msg).queue();
        } else {
          logger.warn("Build failure channel {} not found", buildFailChannelId);
        }
        errorFile.delete();
      }
    } catch (final Exception e) {
      logger.error("Failed to report test failure", e);
    }
  }

  private static void registerSlashCommands() {
    if (jda == null) {
      logger.error("JDA instance is not initialized. Cannot register slash commands.");
      return;
    }

    logger.info("Registering Slash Commands...");
    jda.updateCommands()
        .addCommands(
            Commands.slash("ready", "Start a ready check")
                .addOption(
                    OptionType.STRING, "targets", "Roles and/or users: @GameRole @Alice @Bob", false)
                .addOption(
                    OptionType.BOOLEAN,
                    "people",
                    "Whether to @mention people in messages (default: true)",
                    false),
            Commands.slash("foodle", "Start today's Foodle puzzle"),
            Commands.slash("foodle-stats", "View your Foodle stats"),
            Commands.slash("foodle-leaderboard", "View the Foodle leaderboard"),
            Commands.slash("foodle-giveup", "Give up on today's Foodle"),
            Commands.slash("loldle", "Start today's Loldle puzzle — guess the champion!"),
            Commands.slash("loldle-stats", "View your Loldle stats"),
            Commands.slash("loldle-leaderboard", "View the Loldle leaderboard"),
            Commands.slash("rg", "Get a random daily game to play"),
            Commands.slash("apex", "Show player1's current Apex Legends rank + recent matches"),
            Commands.slash("mixmixswirl", "Toggle continuous channel shuffle — runs every 15s until you run it again"),
            Commands.slash("addword", "Add a word to R's substitution list (replaces 'flair' in responses)")
                .addOption(OptionType.STRING, "word", "Word to add (max 15 chars)", true),
            Commands.slash("usage", "Show Claude AI usage stats")
                .addOptions(new OptionData(OptionType.STRING, "report", "Report type (default: today)", false)
                    .addChoices(
                        new Command.Choice("Today", "today"),
                        new Command.Choice("Weekly (last 7 days)", "weekly"),
                        new Command.Choice("All-time total", "total"))))
        .queue(
            success -> logger.info("Slash commands registered successfully!"),
            failure -> logger.error("Failed to register slash commands: ", failure));
  }
}
