package com.projects;

import com.projects.botconfig.BotConfig;
import com.projects.listeners.*;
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
              .build();

      jda.awaitReady();
      logger.info("Bot is online and ready!");

      ReadyCheckManager.setJDA(jda);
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
                    false))
        .queue(
            success -> logger.info("Slash commands registered successfully!"),
            failure -> logger.error("Failed to register slash commands: ", failure));
  }
}
