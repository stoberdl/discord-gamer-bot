package com.projects.gameserver;

import com.google.gson.JsonElement;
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
import net.dv8tion.jda.api.entities.channel.attribute.ICategorizableChannel;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import java.util.stream.Stream;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One live status post for the crew's Enshrouded server, edited in place every 30 seconds.
 *
 *
 *
 * <p>Posts to the #enshrouded text channel next to pepito (or {@code
 * ENSHROUDED_CHANNEL_ID}). The message id is persisted so a restart keeps editing the same post.
 * Address comes from {@code ENSHROUDED_HOST}/{@code ENSHROUDED_PORT}: the playit UDP tunnel.
 */
public final class EnshroudedStatusMonitor {
  private static final Logger logger = LoggerFactory.getLogger(EnshroudedStatusMonitor.class);

  static final String DEFAULT_HOST = "203.0.113.10";
  static final int DEFAULT_PORT = 15637;
  static final String CHANNEL_NAME = "enshrouded";
  static final String SERVER_PASSWORD = "member9";
  static final String PEPITO_CHANNEL_ID = "918290851430400019";
  private static boolean triedCreate;
  private static final long POLL_SECONDS = 30;
  private static final Path STATE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs", "enshrouded_status.json");

  private static final PingStats STATS = new PingStats(60); // 30 minutes of samples
  private static ScheduledExecutorService scheduler;
  private static volatile JDA jdaRef;
  private static Instant stateSince = Instant.now();
  private static Boolean lastUp;
  private static String messageId;
  private static String channelId;
  private static volatile int lastPlayers;
  private static volatile MessageEmbed lastEmbed;

  /**
   * What the host control API said on the last poll. {@code status} is the /status JSON when the
   * call worked; {@code error} says why not otherwise. A null HostView means no token configured.
   */
  public record HostView(JsonObject status, String error) {}

  private EnshroudedStatusMonitor() {}

  /** Starts the 30 second poll-and-edit loop. Safe to call once at boot. */
  public static synchronized void start(final JDA jda) {
    if (scheduler != null) {
      return;
    }
    jdaRef = jda;
    loadState();
    scheduler =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              final Thread t = new Thread(r, "enshrouded-status");
              t.setDaemon(true);
              return t;
            });
    scheduler.scheduleWithFixedDelay(
        EnshroudedStatusMonitor::safePoll, 15, POLL_SECONDS, TimeUnit.SECONDS);
    Doomsday.start(jda, scheduler);
    logger.info("Enshrouded status started for {}:{}", host(), port());
  }

  /** Re-polls and re-renders right away (after a button or Claude changed something). */
  public static void refreshSoon() {
    final ScheduledExecutorService s = scheduler;
    if (s != null) {
      s.schedule(EnshroudedStatusMonitor::safePoll, 2, TimeUnit.SECONDS);
    }
  }

  /** Players online at the last poll (host API count, else the A2S answer). */
  public static int lastPlayers() {
    return lastPlayers;
  }

  /** The status embed from the last poll, or null before the first one has run. */
  public static MessageEmbed lastEmbed() {
    return lastEmbed;
  }

  /** Text for /enshrouded: where the live post lives (and the password). */
  public static String slashReplyText() {
    final String where = channelId == null ? "#" + CHANNEL_NAME : "<#" + channelId + ">";
    final String link = channelId != null && messageId != null && jdaRef != null
        ? jumpLink(jdaRef.getChannelById(GuildMessageChannel.class, channelId), channelId, messageId)
        : null;
    return slashReplyText(where, link);
  }

  static String slashReplyText(final String where, final String link) {
    return "Live server details are pinned in " + where
        + (link == null ? "" : " ([jump](" + link + "))")
        + ". Password: `" + SERVER_PASSWORD + "`";
  }

  private static String jumpLink(
      final GuildMessageChannel ch, final String channel, final String message) {
    return ch == null ? null
        : "https://discord.com/channels/" + ch.getGuild().getId() + "/" + channel + "/" + message;
  }

  private static void safePoll() {
    try {
      poll(jdaRef);
    } catch (final RuntimeException e) {
      logger.error("Enshrouded status poll failed", e);
    }
  }

  private static void poll(final JDA jda) {
    final HostView hostView = fetchHost();
    final Optional<A2sQuery.Result> result = A2sQuery.query(host(), port());
    STATS.record(
        result.map(r -> OptionalLong.of(r.pingMillis())).orElse(OptionalLong.empty()));
    final boolean up = result.isPresent();
    if (lastUp == null || lastUp != up) {
      lastUp = up;
      stateSince = Instant.now();
    }
    lastPlayers = players(hostView, result);
    final GuildMessageChannel found = findChannel(jda);
    final GuildMessageChannel channel = found != null ? found : createChannel(jda);
    if (channel == null) {
      logger.warn("Enshrouded status: no channel named '{}' found", CHANNEL_NAME);
      logVisibleChannels(jda);
      return;
    }
    final MessageEmbed embed =
        buildEmbed(host(), port(), result, STATS, stateSince, Instant.now(), hostView);
    lastEmbed = embed;
    if (messageId == null || !channel.getId().equals(channelId)) {
      sendNew(channel, embed);
      return;
    }
    channel
        .editMessageEmbedsById(messageId, embed)
        .setComponents(EnshroudedControls.liveRows())
        .queue(
            ok -> {},
            err -> {
              if (err instanceof ErrorResponseException ere
                  && ere.getErrorResponse() == ErrorResponse.UNKNOWN_MESSAGE) {
                sendNew(channel, embed); // someone deleted the post, make a fresh one
              } else {
                logger.warn("Enshrouded status edit failed: {}", err.toString());
              }
            });
  }

  private static HostView fetchHost() {
    if (!EnshroudedApi.configured()) {
      return null;
    }
    final EnshroudedApi.Reply r = EnshroudedApi.status();
    final JsonObject j = r.json();
    return r.ok() && j != null ? new HostView(j, null) : new HostView(null, r.describe());
  }

  static int players(final HostView hostView, final Optional<A2sQuery.Result> result) {
    if (hostView != null && hostView.status() != null) {
      final JsonElement q = hostView.status().get("query");
      if (q != null && q.isJsonObject() && q.getAsJsonObject().has("players")) {
        return q.getAsJsonObject().get("players").getAsInt();
      }
    }
    return result.map(r -> r.info().players()).orElse(0);
  }

  private static void sendNew(final GuildMessageChannel channel, final MessageEmbed embed) {
    final String oldMessage = messageId;
    final String oldChannel = channelId;
    channel
        .sendMessageEmbeds(embed)
        .setComponents(EnshroudedControls.liveRows())
        .queue(
            msg -> {
              messageId = msg.getId();
              channelId = channel.getId();
              saveState();
              msg.pin().queue(ok -> {}, e -> logger.warn("Enshrouded pin failed: {}", e.toString()));
              if (oldMessage != null && oldChannel != null && !oldChannel.equals(channelId)) {
                final GuildMessageChannel old =
                    jdaRef == null ? null : jdaRef.getChannelById(GuildMessageChannel.class, oldChannel);
                if (old != null) {
                  old.deleteMessageById(oldMessage).queue(ok -> {}, e -> {});
                }
              }
            },
            err -> logger.warn("Enshrouded status post failed: {}", err.toString()));
  }

  static GuildMessageChannel findChannel(final JDA jda) {
    final String forced = System.getenv("ENSHROUDED_CHANNEL_ID");
    if (forced != null && !forced.isBlank() && !forced.trim().equals(PEPITO_CHANNEL_ID)) {
      final GuildMessageChannel byId = jda.getChannelById(GuildMessageChannel.class, forced.trim());
      if (byId != null) {
        return byId;
      }
    }
    final GuildMessageChannel anchor = jda.getChannelById(GuildMessageChannel.class, PEPITO_CHANNEL_ID);
    return jda.getTextChannels().stream()
        .filter(c -> c.getName().toLowerCase().contains(CHANNEL_NAME))
        .filter(c -> anchor == null || c.getGuild().getId().equals(anchor.getGuild().getId()))
        .findFirst()
        .orElse(null);
  }

  /** Makes #enshrouded in pepito's guild and category, once per boot. */
  private static GuildMessageChannel createChannel(final JDA jda) {
    if (triedCreate) {
      return null;
    }
    triedCreate = true;
    final GuildMessageChannel anchor = jda.getChannelById(GuildMessageChannel.class, PEPITO_CHANNEL_ID);
    if (anchor == null) {
      return null;
    }
    try {
      final Category parent =
          anchor instanceof ICategorizableChannel c ? c.getParentCategory() : null;
      return anchor.getGuild()
          .createTextChannel(CHANNEL_NAME, parent)
          .setTopic("Enshrouded server status and controls. Password: " + SERVER_PASSWORD)
          .complete();
    } catch (final RuntimeException e) {
      logger.warn("Enshrouded channel create failed: {}", e.toString());
      return null;
    }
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
    return buildEmbed(host, port, result, stats, since, now, null);
  }

  static MessageEmbed buildEmbed(
      final String host,
      final int port,
      final Optional<A2sQuery.Result> result,
      final PingStats stats,
      final Instant since,
      final Instant now,
      final HostView hostView) {
    final EmbedBuilder eb = new EmbedBuilder().setTitle("Enshrouded server");
    final JsonObject hs = hostView == null ? null : hostView.status();
    final String address = hs != null && hs.has("address") && !hs.get("address").isJsonNull()
        ? hs.get("address").getAsString() : host + ":" + port;
    final boolean armed = Doomsday.armed(now.getEpochSecond());
    eb.setDescription((armed ? Doomsday.pinLine() : "") + "`" + address + "`");
    if (result.isPresent()) {
      final A2sQuery.Info info = result.get().info();
      eb.setColor(new Color(0x2ECC71));
      eb.addField("Status", "🟢 Up since <t:" + since.getEpochSecond() + ":R>", false);
      eb.addField("Players", info.players() + "/" + info.maxPlayers(), true);
      eb.addField("Version", info.version().isBlank() ? "?" : info.version(), true);
      eb.addField("Password", info.passwordProtected() ? SERVER_PASSWORD : "none", true);
      eb.addField("Ping now", result.get().pingMillis() + " ms", true);
    } else {
      eb.setColor(new Color(0xE74C3C));
      eb.addField(
          "Status", "🔴 No answer since <t:" + since.getEpochSecond() + ":R>", false);
    }
    if (hostView != null) {
      eb.addField("Server process", processLine(hostView), false);
      if (hs != null && hs.has("busy") && !hs.get("busy").isJsonNull()) {
        eb.setColor(new Color(0xF1C40F));
      }
    }
    eb.addField("Ping avg", ms(stats.average()), true);
    eb.addField("Ping best / worst", ms(stats.min()) + " / " + ms(stats.max()), true);
    eb.addField("Packet loss", stats.lossPercent() + "% of " + stats.count() + " checks", true);
    if (armed) {
      eb.setColor(new Color(0xFF0000));
    }
    eb.setFooter("Checks every " + POLL_SECONDS + "s, ping stats over the last 30 min");
    eb.setTimestamp(now);
    return eb.build();
  }

  static String processLine(final HostView hostView) {
    final JsonObject hs = hostView.status();
    if (hs == null) {
      return "⚠️ control API: " + hostView.error();
    }
    final StringBuilder sb = new StringBuilder();
    if (hs.has("busy") && !hs.get("busy").isJsonNull()) {
      sb.append("⏳ ").append(hs.get("busy").getAsString()).append('\n');
    }
    final boolean running = hs.has("running") && hs.get("running").getAsBoolean();
    if (!running) {
      return sb.append("⚫ stopped").toString();
    }
    sb.append("🟢 running");
    if (hs.has("ram_mb") && !hs.get("ram_mb").isJsonNull()) {
      sb.append(" · RAM ").append(hs.get("ram_mb").getAsInt()).append(" MB");
    }
    if (hs.has("uptime_min") && !hs.get("uptime_min").isJsonNull()) {
      final int m = hs.get("uptime_min").getAsInt();
      sb.append(" · up ").append(m >= 60 ? m / 60 + "h " + m % 60 + "m" : m + "m");
    }
    final JsonElement q = hs.get("query");
    if (q != null && q.isJsonObject() && q.getAsJsonObject().has("players")) {
      sb.append(" · ").append(q.getAsJsonObject().get("players").getAsInt()).append('/')
          .append(q.getAsJsonObject().has("max") ? q.getAsJsonObject().get("max").getAsInt() : "?")
          .append(" players");
    }
    return sb.toString();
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
