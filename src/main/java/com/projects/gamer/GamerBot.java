package com.projects.gamer;

import com.projects.botconfig.BotConfig;
import com.projects.gamer.listeners.*;
import java.util.EnumSet;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.cache.CacheFlag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.projects.gamer.GamerReadyCheckManager.initializeBotAvatar;

public final class GamerBot {
  private static final Logger logger = LoggerFactory.getLogger(GamerBot.class);
  private static JDA jda;

  private GamerBot() {}

  public static void main(final String[] args) {
    final String botToken = BotConfig.getBotToken();

    if (botToken.isEmpty()) {
      logger.error("Bot token not found in environment. Please provide a valid writtoken.");
      return;
    }

    validateSupabaseConfig();

    try {
      jda =
          JDABuilder.createDefault(botToken)
              .enableIntents(EnumSet.allOf(GatewayIntent.class))
              .enableCache(CacheFlag.MEMBER_OVERRIDES)
              .setMemberCachePolicy(MemberCachePolicy.ALL)
              .addEventListeners(new GamerCommandListener())
              .addEventListeners(new GamerMessageListener())
              .addEventListeners(new GamerModalListener())
              .addEventListeners(new GamerButtonListener())
              .addEventListeners(new GamerSelectionMenuListener())
              .build();

      jda.awaitReady();
      logger.info("Gamer Bot is online and ready!");

      GamerReadyCheckManager.setJDA(jda);
      registerSlashCommands();
      initializeBotAvatar();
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

  private static void registerSlashCommands() {
    if (jda == null) {
      logger.error("JDA instance is not initialized. Cannot register slash commands.");
      return;
    }

    logger.info("Registering Gamer Slash Commands...");
    jda.updateCommands()
        .addCommands(
            Commands.slash("ready", "Start a ready check")
                .addOption(
                    OptionType.STRING, "targets", "Roles and/or users: @GameRole @Alice @Bob", false)
                .addOption(
                    OptionType.BOOLEAN,
                    "people",
                    "Whether to @mention people in messages (default: true)",
                    false))
        .queue(
            success -> logger.info("Gamer slash commands registered successfully!"),
            failure -> logger.error("Failed to register slash commands: ", failure));
  }
}