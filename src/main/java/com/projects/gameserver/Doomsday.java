package com.projects.gameserver;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One-off countdown to the server going down at a fixed moment. Everything here turns itself off at
 * {@link #DETONATE_EPOCH}: the pinned post and the bot status go back to normal after the nuke post.
 */
public final class Doomsday {
  private static final Logger logger = LoggerFactory.getLogger(Doomsday.class);

  
  public static final long DETONATE_EPOCH = 1793840400L;

  private static final long LATE_LIMIT_SECONDS = 600;
  private static final Path FIRED =
      Path.of(System.getProperty("user.home"), ".gamer-bot", "doomsday-fired");
  private static final Pattern PERCENT = Pattern.compile("(\\d+)%");

  private static final String NUKE = """
      ☢️ 💥 **ENSHROUDED SERVER DETONATED** 💥 ☢️
      ```
               _.-^^---....,,--
           _--                  --_
          <                        >)
          |                         |
           \\._                   _./
              '''--. . , ; .--'''
                    | |   |
                 .-=||  | |=-.
                 `-=#$%&%$#=-'
                    | ;  :|
           _____.,-#%&$@%#&#~,._____
      ```
      💣 **BOOM** 💣""";

  private Doomsday() {}

  public static boolean armed(final long nowEpoch) {
    return nowEpoch < DETONATE_EPOCH;
  }

  /** "26h 51m" with an hour or more left, then "59m 30s". */
  static String remaining(final long seconds) {
    final long s = Math.max(0, seconds);
    return s >= 3600 ? (s / 3600) + "h " + (s % 3600 / 60) + "m" : (s / 60) + "m " + (s % 60) + "s";
  }

  /** The idle bot status: the countdown while armed with usage percent last, else {@code usage}. */
  public static String idleStatus(final String usage, final long nowEpoch) {
    if (!armed(nowEpoch)) {
      return usage;
    }
    final Matcher pct = usage == null ? null : PERCENT.matcher(usage);
    return "💣 SERVER DETONATION " + remaining(DETONATE_EPOCH - nowEpoch) + " 🧨"
        + (pct != null && pct.find() ? " " + pct.group(1) + "%" : "");
  }

  /** The line on the pinned post; Discord counts the relative time down live for every viewer. */
  static String pinLine() {
    return "☢️ 💣 **SERVER DETONATION <t:" + DETONATE_EPOCH + ":R>** 🧨 ☢️\n"
        + "💥 Detonates <t:" + DETONATE_EPOCH + ":F> 💥\n";
  }

  static void start(final JDA jda, final ScheduledExecutorService scheduler) {
    final long wait = DETONATE_EPOCH - Instant.now().getEpochSecond();
    if (wait < -LATE_LIMIT_SECONDS || Files.exists(FIRED)) {
      return;
    }
    scheduler.schedule(() -> detonate(jda), Math.max(0, wait), TimeUnit.SECONDS);
  }

  /** Clean stop on the host; retries while another action is running. */
  private static void stopServer() {
    for (int i = 0; i < 18; i++) {
      final EnshroudedApi.Reply reply = EnshroudedApi.finalStop();
      logger.info("Doomsday: stop attempt {}: HTTP {}", i + 1, reply.code());
      if (reply.ok()) {
        return;
      }
      try {
        Thread.sleep(10_000);
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
    logger.warn("Doomsday: server did not accept the stop");
  }

  private static void detonate(final JDA jda) {
    try {
      final GuildMessageChannel channel = EnshroudedStatusMonitor.findChannel(jda);
      if (channel == null) {
        logger.warn("Doomsday: no channel for the nuke post");
        return;
      }
      Files.writeString(FIRED, Instant.now().toString());
      channel.sendMessage(NUKE).setAllowedMentions(java.util.List.of()).queue(
          ok -> logger.info("Doomsday: nuke posted"),
          e -> logger.warn("Doomsday: nuke post failed: {}", e.toString()));
      Thread.ofVirtual().start(Doomsday::stopServer);
    } catch (final Exception e) {
      logger.warn("Doomsday: {}", e.toString());
    }
  }
}
