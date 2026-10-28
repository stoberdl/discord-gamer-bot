package com.projects.ai;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.nio.file.Files;
import java.util.Random;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class DailyMessageScheduler {

  private static final Logger logger = LoggerFactory.getLogger(DailyMessageScheduler.class);
  private static final ZoneId EST = ZoneId.of("America/New_York");
  private static final String CHANNEL_ID = "1495574721331200003";
  private static final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "daily-message");
        t.setDaemon(true);
        return t;
      });

  private static final String[] CONTENT_TYPES = {"food", "quote", "food", "daily roast", "anime review", "quote", "food", "game trivia"};


  private static final String[] ANIME_TITLES = {
    "The Tatami Galaxy (2010)",
    "Kaiba (2008)",
    "Shigurui: Death Frenzy (2007)",
    "Rainbow: Nisha Rokubou no Shichinin (2010)",
    "Haibane Renmei (2002)",
    "Texhnolyze (2003)",
    "Kino's Journey (2003)",
    "Planetes (2003)",
    "[text kept private]",
    "The Twelve Kingdoms (2002)",
    "Shouwa Genroku Rakugo Shinjuu (2016)",
    "Baccano! (2007)",
    "Kids on the Slope (2012)",
    "Mononoke (2007)",
    "Paranoia Agent (2004)",
    "Kaiji: Ultimate Survivor (2007)",
    "Akagi (2005)",
    "Detroit Metal City (2008)",
    "Genshiken (2004)",
    "Beck: Mongolian Chop Squad (2004)",
    "House of Five Leaves (2010)",
    "Michiko & Hatchin (2008)",
    "91 Days (2016)",
    "Casshern Sins (2008)",
    "Bartender (2006)",
    "Humanity Has Declined (2012)",
    "Dennou Coil (2007)",
    "Space Brothers (2012)",
    "Natsume's Book of Friends (2008)",
    "Boogiepop Phantom (2000)",
    "Flag (2006)",
    "ef: A Tale of Memories (2007)",
    "Welcome to Irabu's Office (2009)",
    "[text kept private]",
    "Aria the Animation (2005)",
    "Patlabor: The Mobile Police (1989)",
    "Rose of Versailles (1979)",
    "Astuffa no Joe (1970)",
    "Major (2004)",
    "Toward the Terra (2007)",
    "Banner of the Stars (2000)",
    "Cross Game (2009)",
    "Hikaru no Go (2001)",
    "Nodame Cantabile (2007)",
    "Laughing Salesman New (2017)",
    "Space Adventure Cobra (1982)",
    "Mushishi (2005)",
    "Manabi Straight (2007)",
    "Jormungand (2012)",
  };

  private static final String[][] CS_QUOTES = {
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "karrigan"},
    {"[text kept private]", "s1mple"},
    {"[text kept private]", "s1mple"},
    {"[text kept private]", "s1mple"},
    {"[text kept private]", "s1mple"},
    {"[text kept private]", "s1mple"},
    {"[text kept private]", "s1mple"},
    {"[text kept private]", "s1mple"},
    {"[text kept private]", "NiKo"},
    {"[text kept private]", "NiKo"},
    {"[text kept private]", "NiKo"},
    {"[text kept private]", "NiKo"},
    {"[text kept private]", "NiKo"},
    {"[text kept private]", "ZywOo"},
    {"[text kept private]", "ZywOo"},
    {"[text kept private]", "ZywOo"},
    {"[text kept private]", "ZywOo"},
    {"[text kept private]", "device"},
    {"[text kept private]", "device"},
    {"[text kept private]", "device"},
    {"[text kept private]", "device"},
    {"[text kept private]", "donk"},
    {"[text kept private]", "donk"},
    {"[text kept private]", "donk"},
    {"[text kept private]", "donk"},
    {"[text kept private]", "f0rest"},
    {"[text kept private]", "GeT_RiGhT"},
    {"[text kept private]", "coldzera"},
    {"[text kept private]", "olofmeister"},
  };

  private static final String[][] FAKER_QUOTES = {
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
    {"[text kept private]", "Faker"},
  };

  private static final String[][] LOL_PRO_QUOTES = {
    {"[text kept private]", "Caps"},
    {"[text kept private]", "Caps"},
    {"[text kept private]", "Caps"},
    {"[text kept private]", "Doublelift"},
    {"[text kept private]", "Doublelift"},
    {"[text kept private]", "Doublelift"},
    {"[text kept private]", "Doublelift"},
    {"[text kept private]", "Chovy"},
    {"[text kept private]", "Chovy"},
    {"[text kept private]", "Chovy"},
    {"[text kept private]", "Ruler"},
    {"[text kept private]", "Ruler"},
    {"[text kept private]", "Ruler"},
    {"[text kept private]", "ShowMaker"},
    {"[text kept private]", "ShowMaker"},
    {"[text kept private]", "Peanut"},
    {"[text kept private]", "Peanut"},
    {"[text kept private]", "Zeus"},
    {"[text kept private]", "Zeus"},
    {"[text kept private]", "Smeb"},
  };

  private static final String[][] APEX_QUOTES = {
    {"[text kept private]", "ImperialHal"},
    {"[text kept private]", "ImperialHal"},
    {"[text kept private]", "ImperialHal"},
    {"[text kept private]", "ImperialHal"},
    {"[text kept private]", "ImperialHal"},
    {"[text kept private]", "ImperialHal"},
    {"[text kept private]", "ImperialHal"},
    {"[text kept private]", "HisWattson"},
    {"[text kept private]", "HisWattson"},
    {"[text kept private]", "HisWattson"},
    {"[text kept private]", "HisWattson"},
    {"[text kept private]", "HisWattson"},
    {"[text kept private]", "Mande"},
    {"[text kept private]", "Mande"},
    {"[text kept private]", "Mande"},
    {"[text kept private]", "Mande"},
    {"[text kept private]", "Mande"},
    {"[text kept private]", "Mande"},
  };

  private DailyMessageScheduler() {}

  public static void start(final JDA jda) {
    final String channelId = CHANNEL_ID;

    debugLog("DailyMessageScheduler.start() called");

    final long delaySeconds = secondsUntilElevenAm();
    logger.info("[text kept private]", delaySeconds, delaySeconds / 3600);
    debugLog("Next 11am fire in " + delaySeconds + "s (~" + (delaySeconds / 3600) + "h)");

    final int currentHour = ZonedDateTime.now(EST).getHour();
    if (!todayFlagExists() && currentHour >= 11) {
      logger.info("[text kept private]");
      debugLog("Scheduling startup fire in 15s (hour=" + currentHour + ")");
      scheduler.schedule((Runnable) () -> {
        debugLog("[text kept private]");
        try {
          runDailyMessage(jda, channelId);
        } catch (final Exception e) {
          debugLog("UNCAUGHT in startup task: " + e.getClass().getSimpleName() + ": " + e.getMessage());
          logger.error("Uncaught in daily startup task", e);
        }
      }, 15, TimeUnit.SECONDS);
    } else {
      debugLog("Skipping startup fire - hour=" + currentHour + ", flagExists=" + todayFlagExists());
    }

    scheduler.scheduleAtFixedRate((Runnable) () -> {
      debugLog("[text kept private]");
      try {
        runDailyMessage(jda, channelId);
      } catch (final Exception e) {
        debugLog("UNCAUGHT in scheduled task: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        logger.error("Uncaught in daily scheduled task", e);
      }
    }, delaySeconds, TimeUnit.DAYS.toSeconds(1), TimeUnit.SECONDS);
  }

  
  public static void triggerNow(final JDA jda) {
    final String channelId = CHANNEL_ID;
    logger.info("Manual trigger of daily message");
    debugLog("triggerNow called");
    Thread.startVirtualThread(() -> {
      debugLog("triggerNow virtual thread running");
      try {
        runDailyMessage(jda, channelId);
      } catch (final Exception e) {
        debugLog("UNCAUGHT in triggerNow: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        logger.error("Uncaught in triggerNow", e);
      }
    });
  }

  private static long secondsUntilElevenAm() {
    final ZonedDateTime now = ZonedDateTime.now(EST);
    ZonedDateTime next = now.toLocalDate().atTime(11, 0, 0).atZone(EST);
    if (!now.isBefore(next)) {
      next = next.plusDays(1);
    }
    return ChronoUnit.SECONDS.between(now, next);
  }

  private static final String DEBUG_LOG = "logs/daily_debug.log";
  private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("[text kept private]");

  private static void debugLog(final String msg) {
    final String line = "[" + ZonedDateTime.now(EST).format(FMT) + "] " + msg;
    logger.info("DAILY-DEBUG: {}", msg);
    try {
      final File logFile = new File(DEBUG_LOG);
      logFile.getParentFile().mkdirs();
      try (PrintWriter pw = new PrintWriter(new FileWriter(logFile, true))) {
        pw.println(line);
      }
    } catch (final Exception e) {
      logger.warn("Could not append to {}: {}", DEBUG_LOG, e.toString());
    }
  }

  private static boolean todayFlagExists() {
    return new File("logs/daily_sent_" + LocalDate.now(EST) + ".flag").exists();
  }

  private static void writeTodayFlag() {
    try {
      final File flag = new File("logs/daily_sent_" + LocalDate.now(EST) + ".flag");
      flag.getParentFile().mkdirs();
      Files.createFile(flag.toPath());
    } catch (final Exception e) {
      logger.warn("[text kept private]", e.toString());
    }
  }

  private static void runDailyMessage(final JDA jda, final String channelId) {
    if (todayFlagExists()) {
      debugLog("[text kept private]");
      return;
    }
    debugLog("runDailyMessage called, channelId=" + channelId);

    final TextChannel channel = jda.getTextChannelById(channelId);
    if (channel == null) {
      debugLog("[text kept private]" + channelId);
      logger.warn("Daily message channel {} not found", channelId);
      return;
    }
    debugLog("Channel found: " + channel.getName());

    final String contentType = pickContentType();
    debugLog("Content type: " + contentType);

    final String prompt = buildPrompt(contentType);

    try {
      debugLog("Calling ClaudeCliRunner.runWaiting with sonnet...");
      ClaudeCallLog.markProgrammatic("daily-message-scheduler");
      final String response = ClaudeCliRunner.runWaiting(prompt, "sonnet", null, null, 300);
      debugLog("ClaudeCliRunner returned: " + (response == null ? "null" : "length=" + response.length() + " preview=" + response.substring(0, Math.min(100, response.length()))));

      if (response == null || response.isBlank()) {
        debugLog("[text kept private]");
        channel.sendMessage("[text kept private]" + contentType).queue();
        return;
      }
      if (response.startsWith("Another AI request") || response.startsWith("Request timed out")
          || response.startsWith("Claude returned an error") || response.startsWith("Failed to run Claude")
          || response.startsWith("%%CMD")) {
        debugLog("[text kept private]" + response);
        channel.sendMessage("-# (debug) Daily " + contentType + " failed: " + response).queue();
        return;
      }

      final GameOfTheDayProvider.Game game = GameOfTheDayProvider.getRandom();
      final String gameFooter = "\n\n─────────────────────\n🎮 **Game of the Day:** [" + game.name() + "](" + game.url() + ")";

      final String fullFooter = gameFooter;

      final String base = response.length() > 1600 ? response.substring(0, 1600) + "..." : response;
      final String toSend = base + fullFooter;
      debugLog("Sending message to Discord (length=" + toSend.length() + ")");

      channel.sendMessage(toSend).setSuppressEmbeds(true).queue(
          success -> {
            debugLog("Daily " + contentType + " sent successfully");
            writeTodayFlag();
          },
          error -> debugLog("ERROR sending to Discord: " + error.getMessage())
      );
    } catch (final Exception e) {
      debugLog("EXCEPTION: " + e.getClass().getSimpleName() + ": " + e.getMessage());
      logger.error("Error generating daily {}: {}", contentType, e.getMessage());
      channel.sendMessage("-# (debug) Exception in daily message: " + e.getMessage()).queue();
    }
  }

  private static String pickContentType() {
    final int dayOfYear = LocalDate.now(EST).getDayOfYear();
    return CONTENT_TYPES[dayOfYear % CONTENT_TYPES.length];
  }

  private static String buildPrompt(final String contentType) {
    final String voiceNote =
        "[text kept private]"
        + "[text kept private]"
        + "improvise within it.";
    return switch (contentType) {
      case "food" -> {
        final int daySeed = LocalDate.now(EST).getDayOfYear();
        yield "[text kept private]"
            + "Today is day " + daySeed + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]" + voiceNote;
      }
      case "quote" -> {
        final Random rng = new Random();
        final int pick = rng.nextInt(4);        final String[][] pool;
        final String label;
        if (pick == 0) { pool = FAKER_QUOTES; label = "Faker (LoL GOAT) quote"; }
        else if (pick == 1) { pool = LOL_PRO_QUOTES; label = "LoL pro quote"; }
        else if (pick == 2) { pool = APEX_QUOTES; label = "Apex pro/streamer quote"; }
        else { pool = CS_QUOTES; label = "CS pro quote"; }
        final String[] picked = pool[rng.nextInt(pool.length)];
        yield "Here is a " + label + ": \"" + picked[0] + "\" - " + picked[1] + "\n"
            + "[text kept private]" + picked[1] + "' attribution, "
            + "[text kept private]" + voiceNote;
      }
      case "daily roast" -> "[text kept private]"
          + "[text kept private]"
          + "[text kept private]"
          + "[text kept private]"
          + "[text kept private]"
          + "[text kept private]"
          + "Never apologetic. Under 3 sentences." + voiceNote;
      case "anime review" -> {
        final String anime = ANIME_TITLES[LocalDate.now(EST).getDayOfYear() % ANIME_TITLES.length];
        yield "[text kept private]" + anime + "**. "
            + "[text kept private]"
            + "[text kept private]"
            + "[text kept private]" + voiceNote;
      }
      case "game trivia" -> "[text kept private]"
          + "[text kept private]"
          + "[text kept private]"
          + "[text kept private]" + voiceNote;
      default -> "[text kept private]" + voiceNote;
    };
  }
}
