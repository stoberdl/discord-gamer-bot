package com.projects.gameserver;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.awt.Color;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.MessageEmbed;
import java.util.stream.Stream;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class EnshroudedStatusMonitor {
  private static final Logger logger = LoggerFactory.getLogger(EnshroudedStatusMonitor.class);

  static final String DEFAULT_HOST = "[text kept private]";
  static final int DEFAULT_PORT = 60716;
  private static final String CHANNEL_NAME_PART = "pepito";
  static final String DEFAULT_CHANNEL_ID = "918290851430400019";
  private static final long POLL_SECONDS = 30;
  private static final Path STATE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs", "enshrouded_status.json");

  private static final PingStats STATS = new PingStats(60);  private static ScheduledExecutorService scheduler;
  private static Instant stateSince = Instant.now();
  private static Boolean lastUp;
  private static String messageId;
  private static String channelId;

  private EnshroudedStatusMonitor() {}

  /** Starts the 30 second poll-and-edit loop. Safe to call once at boot. */
  public static synchronized void start(final JDA jda) {
    if (scheduler != null) {
      return;
    }
    loadState();
    scheduler =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              final Thread t = new Thread(r, "enshrouded-status");
              t.setDaemon(true);
              return t;
            });
    scheduler.scheduleWithFixedDelay(
        () -> {
          try {
            poll(jda);
          } catch (final RuntimeException e) {
            logger.error("Enshrouded status poll failed", e);
          }
        },
        15,
        POLL_SECONDS,
        TimeUnit.SECONDS);
    logger.info("Enshrouded status started for {}:{}", host(), port());
  }

  private static void poll(final JDA jda) {
    final Optional<A2sQuery.Result> result = A2sQuery.query(host(), port());
    STATS.record(
        result.map(r -> OptionalLong.of(r.pingMillis())).orElse(OptionalLong.empty()));
    final boolean up = result.isPresent();
    if (lastUp == null || lastUp != up) {
      lastUp = up;
      stateSince = Instant.now();
    }
    final GuildMessageChannel channel = findChannel(jda);
    if (channel == null) {
      logger.warn("Enshrouded status: no channel matching '{}' found", CHANNEL_NAME_PART);
      logVisibleChannels(jda);
      return;
    }
    final MessageEmbed embed =
        buildEmbed(host(), port(), result, STATS, stateSince, Instant.now());
    if (messageId == null || !channel.getId().equals(channelId)) {
      sendNew(channel, embed);
      return;
    }
    channel
        .editMessageEmbedsById(messageId, embed)
        .queue(
            ok -> {},
            err -> {
              if (err instanceof ErrorResponseException ere
                  && ere.getErrorResponse() == ErrorResponse.UNKNOWN_MESSAGE) {
                sendNew(channel, embed);              } else {
                logger.warn("Enshrouded status edit failed: {}", err.toString());
              }
            });
  }

  private static void sendNew(final GuildMessageChannel channel, final MessageEmbed embed) {
    channel
        .sendMessageEmbeds(embed)
        .queue(
            msg -> {
              messageId = msg.getId();
              channelId = channel.getId();
              saveState();
            },
            err -> logger.warn("Enshrouded status post failed: {}", err.toString()));
  }

  static GuildMessageChannel findChannel(final JDA jda) {
    final String forced = System.getenv("ENSHROUDED_CHANNEL_ID");
    final String id = forced != null && !forced.isBlank() ? forced.trim() : DEFAULT_CHANNEL_ID;
    final GuildMessageChannel byId = jda.getChannelById(GuildMessageChannel.class, id);
    if (byId != null) {
      return byId;
    }
    return Stream.concat(jda.getTextChannels().stream(), jda.getNewsChannels().stream())
        .filter(c -> c.getName().toLowerCase().contains(CHANNEL_NAME_PART))
        .findFirst()
        .orElse(null);
  }

  private static boolean loggedChannels;

  /** Once per boot, dump every guild and channel we can see so a wrong id is diagnosable. */
  private static void logVisibleChannels(final JDA jda) {
    if (loggedChannels) {
      return;
    }
    loggedChannels = true;
    for (final var guild : jda.getGuilds()) {
      logger.warn(
          "Enshrouded status: guild {} ({}) channels: {}",
          guild.getName(),
          guild.getId(),
          guild.getChannels().stream()
              .map(c -> c.getType() + ":" + c.getName() + "=" + c.getId())
              .toList());
    }
  }

  /** Pure renderer so the layout is unit-testable without a Discord connection. */
  static MessageEmbed buildEmbed(
      final String host,
      final int port,
      final Optional<A2sQuery.Result> result,
      final PingStats stats,
      final Instant since,
      final Instant now) {
    final EmbedBuilder eb = new EmbedBuilder().setTitle("Enshrouded server");
    eb.setDescription("`" + host + ":" + port + "`");
    if (result.isPresent()) {
      final A2sQuery.Info info = result.get().info();
      eb.setColor(new Color(0x2ECC71));
      eb.addField("Status", "🟢 Up since <t:" + since.getEpochSecond() + ":R>", false);
      eb.addField("Players", info.players() + "/" + info.maxPlayers(), true);
      eb.addField("Version", info.version().isBlank() ? "?" : info.version(), true);
      eb.addField("Password", info.passwordProtected() ? "yes" : "no", true);
      eb.addField("Ping now", result.get().pingMillis() + " ms", true);
    } else {
      eb.setColor(new Color(0xE74C3C));
      eb.addField(
          "Status", "🔴 No answer since <t:" + since.getEpochSecond() + ":R>", false);
    }
    eb.addField("Ping avg", ms(stats.average()), true);
    eb.addField("Ping best / worst", ms(stats.min()) + " / " + ms(stats.max()), true);
    eb.addField("Packet loss", stats.lossPercent() + "% of " + stats.count() + " checks", true);
    eb.setFooter("Checks every " + POLL_SECONDS + "s through the playit tunnel, last 30 min");
    eb.setTimestamp(now);
    return eb.build();
  }

  private static String ms(final OptionalLong value) {
    return value.isPresent() ? value.getAsLong() + " ms" : "-";
  }

  private static String host() {
    final String v = System.getenv("ENSHROUDED_HOST");
    return v == null || v.isBlank() ? DEFAULT_HOST : v.trim();
  }

  private static int port() {
    try {
      return Integer.parseInt(System.getenv("ENSHROUDED_PORT").trim());
    } catch (final RuntimeException e) {
      return DEFAULT_PORT;
    }
  }

  private static synchronized void loadState() {
    if (!Files.exists(STATE_FILE)) {
      return;
    }
    try {
      final JsonObject json =
          JsonParser.parseString(Files.readString(STATE_FILE, StandardCharsets.UTF_8))
              .getAsJsonObject();
      messageId = json.get("messageId").getAsString();
      channelId = json.get("channelId").getAsString();
    } catch (final IOException | RuntimeException e) {
      logger.warn("Could not read {}: {}", STATE_FILE, e.toString());
    }
  }

  private static synchronized void saveState() {
    try {
      Files.createDirectories(STATE_FILE.getParent());
      final JsonObject json = new JsonObject();
      json.addProperty("messageId", messageId);
      json.addProperty("channelId", channelId);
      Files.writeString(STATE_FILE, json.toString(), StandardCharsets.UTF_8);
    } catch (final IOException | RuntimeException e) {
      logger.warn("Could not write {}: {}", STATE_FILE, e.toString());
    }
  }
}
