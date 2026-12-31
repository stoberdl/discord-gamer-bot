package com.projects;

import com.projects.ai.ChannelRenameQueue;
import com.projects.ai.FlairWordList;
import com.projects.ai.ClaudeSessionLimitManager;
import com.projects.ai.ClaudeUsageMonitor;
import com.projects.ai.NightlyCompactionScheduler;
import com.projects.ai.RebuildSummaryReporter;
import com.projects.ai.ReminderScheduler;
import com.projects.ai.StartupMessageQueue;
import com.projects.apex.ApexSessionManager;
import com.projects.league.LeagueMatchTracker;
import com.projects.letterboxd.LetterboxdTracker;
import com.projects.botconfig.BotConfig;
import com.projects.listeners.*;
import java.io.File;
import java.nio.file.Files;
import java.util.EnumSet;
import java.util.List;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.interactions.IntegrationType;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.cache.CacheFlag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class Bot {
  private static final Logger logger = LoggerFactory.getLogger(Bot.class);
  private static JDA jda;

  private Bot() {}

  public static void main(final String[] args) {
    final String logsChannelId =
        System.getenv().getOrDefault("LOGS_CHANNEL_ID", "1520941871923200002");
    com.projects.logging.DiscordLogAppender.install(logsChannelId);

    final String botToken = BotConfig.getBotToken();

    if (botToken.isEmpty()) {
      logger.error("Bot token not found in environment. Please provide a valid token.");
      return;
    }

    validateSupabaseConfig();

    net.dv8tion.jda.api.utils.messages.MessageRequest.setDefaultMentions(
        com.projects.ai.PostGuard.DEFAULT_MENTIONS);

    try {
      jda =
          JDABuilder.createDefault(botToken)
              .enableIntents(EnumSet.allOf(GatewayIntent.class))
              .enableCache(CacheFlag.MEMBER_OVERRIDES, CacheFlag.ACTIVITY, CacheFlag.ONLINE_STATUS, CacheFlag.EMOJI,
                  CacheFlag.SCHEDULED_EVENTS)
              .setMemberCachePolicy(MemberCachePolicy.ALL)
              .setEventManager(new com.projects.botconfig.HomeGate())
              .addEventListeners(new CommandListener())
              .addEventListeners(new MessageListener())
              .addEventListeners(new ModalListener())
              .addEventListeners(new ButtonListener())
              .addEventListeners(new SelectionMenuListener())
              .addEventListeners(new com.projects.wow.WowGearPicker())
              .addEventListeners(new MessageDeleteListener())
              .addEventListeners(new ReactionListener())
              .addEventListeners(new com.projects.listeners.HalloweenTheme())
              .addEventListeners(new GamePresenceListener())
              .addEventListeners(new ApexCommandListener())
              .addEventListeners(new RivalsCommandListener())
              .addEventListeners(new com.projects.gameserver.EnshroudedControls())
              .addEventListeners(new com.projects.food.FoodLog())
              .addEventListeners(new com.projects.todo.TodoDm())
              .build();

      jda.awaitReady();
      com.projects.logging.DiscordLogAppender.setJda(jda);
      logger.info("Bot is online and ready!");

      ReadyCheckManager.setJDA(jda);
      ClaudeSessionLimitManager.init(jda);
      com.projects.ai.ContributorEditGuard.init(jda);
      com.projects.ai.DiscordBridge.start(jda);
      ClaudeUsageMonitor.start(jda);
      ChannelRenameQueue.getInstance().init(jda);
      FlairWordList.loadFromDatabase();
      registerSlashCommands();
      reportBuildFailure();
      reportTestFailure();
      // Read before report() deletes the build status file it needs.
      final com.projects.ai.RebuildResume.Pending resume = com.projects.ai.RebuildResume.take();
      RebuildSummaryReporter.report(jda);
      NightlyCompactionScheduler.start(jda);
      com.projects.ai.PersonaRotation.start();
      com.projects.ai.PersonaMood.start();
      ReminderScheduler.start(jda);
      com.projects.ai.EventAutoStarter.start(jda);
      StartupMessageQueue.processOnStartup(jda);
      if (resume != null) {
        com.projects.listeners.MessageListener.resumeAfterRebuild(jda, resume);
      }
      ApexSessionManager.start(jda);
      com.projects.overwatch.OverwatchTracker.start(jda);
      LetterboxdTracker.start(jda);
      com.projects.pepito.PepitoTracker.start(jda);
      LeagueMatchTracker.start(jda);
      com.projects.rivals.RivalsMatchTracker.start(jda);
      // Trackers are up; hand them anything already in progress (no start event ever fires
      // for a game that was already running when we connected).
      GamePresenceListener.seedFromPresence(jda);
      com.projects.listeners.Starboard.start(jda);
      com.projects.gameserver.EnshroudedStatusMonitor.start(jda);
      com.projects.wow.WowForeverRoster.start(jda);
      com.projects.wow.WowPriceAlerts.start(jda);
      com.projects.wow.WowPrices.start();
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

        final String buildFailChannelId = "1495574721331200003";
        final net.dv8tion.jda.api.entities.channel.concrete.TextChannel channel =
            jda.getTextChannelById(buildFailChannelId);

        if (channel != null) {
          final String msg = error.length() > 1800
              ? error.substring(0, 1800) + "..." : error;
          channel.sendMessage("**Build failed - rolled back to last good version.**\n" + msg + " (￣﹏￣；)").queue();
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

        final String buildFailChannelId = "1495574721331200003";
        final net.dv8tion.jda.api.entities.channel.concrete.TextChannel channel =
            jda.getTextChannelById(buildFailChannelId);

        if (channel != null) {
          final String msg = error.length() > 1800
              ? error.substring(0, 1800) + "..." : error;
          channel.sendMessage("**Tests failed on rebuild - rolled back to last good version.**\n" + msg).queue();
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
                    OptionType.STRING, "targets", "Roles and/or users: @GameRole @Alice @Bob", false),
            Commands.slash("rdungeon", "Start a ready check for the dungeon crew (3)"),
            Commands.slash("rg", "Get a random daily game to play"),
            Commands.slash("addword", "Add a word to R's substitution list (replaces 'flair' in responses)")
                .addOption(OptionType.STRING, "word", "Word to add (max 15 chars)", true),
            Commands.slash("usage", "Show Claude AI usage stats")
                .addOptions(new OptionData(OptionType.STRING, "report", "Report type (default: today)", false)
                    .addChoices(
                        new Command.Choice("Today", "today"),
                        new Command.Choice("Weekly (last 7 days)", "weekly"),
                        new Command.Choice("All-time total", "total"))),
            Commands.slash("apextrack", "Manage Apex RP session tracking")
                .addSubcommands(
                    new SubcommandData("add", "Add a player to the Apex tracking roster")
                        .addOption(
                            OptionType.STRING, "name", "Apex / EA in-game name (or provide uid)", false)
                        .addOption(
                            OptionType.STRING, "uid", "ALS player UID (alternative to name)", false)
                        .addOption(
                            OptionType.STRING, "platform", "PC, PS4, X1 or SWITCH (default PC)", false)
                        .addOption(OptionType.USER, "discord", "Discord user to link (optional)", false),
                    new SubcommandData("remove", "Remove a player from the roster")
                        .addOption(OptionType.STRING, "name", "EA in-game name to remove", true),
                    new SubcommandData("list", "Show tracked players and their current RP"),
                    new SubcommandData("channel", "Set the channel for all Apex tracking output")
                        .addOption(
                            OptionType.CHANNEL, "channel", "Target channel (defaults to here)", false)),
            Commands.slash("apexsession", "Apex session controls")
                .addSubcommands(
                    new SubcommandData("status", "Show the current Apex tracking session status"),
                    new SubcommandData("start", "Manually force-start an Apex session"),
                    new SubcommandData("stop", "Manually stop the active Apex session")),
            Commands.slash("apexrank", "Quick rank lookup for all players on the Apex roster"),
            Commands.slash("rivalstrack", "Manage Marvel Rivals match tracking")
                .addSubcommands(
                    new SubcommandData("add", "Track a player by rivalsmeta UID")
                        .addOption(OptionType.STRING, "uid",
                            "rivalsmeta player UID - suggests the crew's regular duos", true, true)
                        .addOption(OptionType.STRING, "name",
                            "Display name (defaults to in-game name)", false)
                        .addOption(OptionType.USER, "discord", "Discord user to link (optional)", false),
                    new SubcommandData("remove", "Stop tracking a player")
                        .addOption(OptionType.STRING, "name", "Name or UID to remove", true),
                    new SubcommandData("list", "Show tracked Rivals players"),
                    new SubcommandData("lookup", "Show a player's profile + recent matches (no refresh)")
                        .addOption(OptionType.STRING, "player",
                            "Tracked player name or rivalsmeta UID", true),
                    new SubcommandData("refresh", "Click the rivalsmeta update button and show the fresh profile")
                        .addOption(OptionType.STRING, "player",
                            "Tracked player name or rivalsmeta UID", true),
                    new SubcommandData("live", "Toggle live match posts (tracking keeps running)")
                        .addOption(OptionType.BOOLEAN, "on",
                            "Match history posts on/off (omit to check current state)", false)
                        .addOption(OptionType.BOOLEAN, "scoreboard",
                            "Full 12-player scoreboard per match (default on)", false),
                    new SubcommandData("channel", "Set the channel for Rivals tracking output")
                        .addOption(
                            OptionType.CHANNEL, "channel", "Target channel (defaults to here)", false)),
            Commands.slash("enshrouded", "Show the Enshrouded server status and where its details live"),
            Commands.slash("wow", "Repost the WoW Forever roster at the bottom of #wow-forever"),
            Commands.slash("price", "WoW Forever auction price (TSM, Roleplay PvP Alliance)")
                .addOption(OptionType.STRING, "item", "Item name", true, true),
            Commands.slash("listemoji", "List the bot's application emojis, newest first"),
            Commands.slash("member9", "Ask Member9 anything - works like @mentioning him")
                .addOption(OptionType.STRING, "message", "What you want to ask or say", true)
                .setIntegrationTypes(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)
                .setContexts(
                    InteractionContextType.GUILD,
                    InteractionContextType.BOT_DM,
                    InteractionContextType.PRIVATE_CHANNEL))
        .queue(
            success -> logger.info("Slash commands registered successfully!"),
            failure -> logger.error("Failed to register slash commands: ", failure));
  }
}
