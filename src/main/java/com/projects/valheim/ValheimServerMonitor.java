package com.projects.valheim;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import com.projects.valheim.ValheimQuery.ServerInfo;
import com.projects.valheim.ValheimStateMachine.Announcement;
import com.projects.valheim.ValheimStateMachine.State;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ValheimServerMonitor {
  private static final Logger logger = LoggerFactory.getLogger(ValheimServerMonitor.class);

  private static final long POLL_MINUTES = 10;
  private static final long INITIAL_DELAY_SEC = 20;
  
  private static final int FAILURES_BEFORE_DOWN = 2;

  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final Path STATE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs", "valheim_state.json");

  private static final ValheimStateMachine MACHINE = new ValheimStateMachine(FAILURES_BEFORE_DOWN);
  private static final AtomicReference<ServerInfo> lastSeen = new AtomicReference<>();
  private static final AtomicReference<Instant> lastChange = new AtomicReference<>();
  private static final AtomicReference<Instant> lastPoll = new AtomicReference<>();
  private static ScheduledExecutorService scheduler;

  private ValheimServerMonitor() {}

  
  public static synchronized void start(final JDA jda) {
    if (scheduler != null) {
      return;
    }
    loadState();
    scheduler =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              final Thread t = new Thread(r, "valheim-monitor");
              t.setDaemon(true);
              return t;
            });
    scheduler.scheduleAtFixedRate(
        () -> {
          try {
            poll(jda);
          } catch (final RuntimeException e) {
            logger.error("Valheim poll failed", e);
          }
        },
        INITIAL_DELAY_SEC,
        TimeUnit.MINUTES.toSeconds(POLL_MINUTES),
        TimeUnit.SECONDS);
    logger.info(
        "Valheim monitor started for {} (every {} min -> channel {})",
        ValheimConfig.address(),
        POLL_MINUTES,
        ValheimConfig.channelId());
  }

  
  static void poll(final JDA jda) {
    final Optional<ServerInfo> info =
        ValheimQuery.query(ValheimConfig.host(), ValheimConfig.gamePort());
    lastPoll.set(Instant.now());
    info.ifPresent(lastSeen::set);

    final Announcement announcement = MACHINE.observe(info.isPresent());
    if (announcement == Announcement.NONE) {
      saveState();
      return;
    }
    final Instant previousChange = lastChange.get();
    lastChange.set(Instant.now());
    saveState();

    final String message =
        announcement == Announcement.WENT_UP
            ? upMessage(info.orElse(null), previousChange)
            : downMessage(previousChange);
    post(jda, message);
  }

  private static String upMessage(final ServerInfo info, final Instant previousChange) {
    final StringBuilder sb = new StringBuilder("🟢 **Valheim server is UP** - `")
        .append(ValheimConfig.address())
        .append('`');
    if (info != null) {
      sb.append('\n').append(details(info));
    }
    downtime(previousChange).ifPresent(d -> sb.append("\nDown for ").append(d).append('.'));
    return sb.toString();
  }

  private static String downMessage(final Instant previousChange) {
    final StringBuilder sb = new StringBuilder("🔴 **Valheim server is DOWN** - `")
        .append(ValheimConfig.address())
        .append("` stopped answering Steam queries after ")
        .append(FAILURES_BEFORE_DOWN)
        .append(" checks in a row.");
    final ServerInfo last = lastSeen.get();
    if (last != null) {
      sb.append("\nLast seen: ").append(last.name()).append(" (").append(last.playerCount())
          .append(" online).");
    }
    downtime(previousChange).ifPresent(d -> sb.append("\nUp for ").append(d).append('.'));
    return sb.toString();
  }

  
  public static String details(final ServerInfo info) {
    final StringBuilder sb = new StringBuilder();
    sb.append("Name: ").append(info.name().isBlank() ? "(unnamed)" : info.name()).append('\n');
    if (!info.world().isBlank()) {
      sb.append("World: ").append(info.world()).append('\n');
    }
    sb.append("Players: ").append(info.playerCount()).append('\n');
    if (!info.version().isBlank()) {
      sb.append("Version: ").append(info.version()).append('\n');
    }
    if (!info.keywords().isBlank()) {
      sb.append("Tags: ").append(info.keywords()).append('\n');
    }
    sb.append("Password: ").append(info.passwordProtected() ? "yes" : "no")
        .append(" | Query port: ").append(info.queryPort())
        .append(" | Ping: ").append(info.roundTripMillis()).append("ms");
    return sb.toString();
  }

  
  private static Optional<String> downtime(final Instant since) {
    if (since == null) {
      return Optional.empty();
    }
    final Duration d = Duration.between(since, Instant.now());
    if (d.isNegative() || d.toMinutes() < 1) {
      return Optional.empty();
    }
    final long hours = d.toHours();
    final long minutes = d.toMinutes() % 60;
    return Optional.of(hours > 0 ? hours + "h " + minutes + "m" : minutes + "m");
  }

  private static void post(final JDA jda, final String message) {
    if (jda == null) {
      return;
    }
    final MessageChannel channel = jda.getChannelById(MessageChannel.class, ValheimConfig.channelId());
    if (channel == null) {
      logger.warn("Valheim channel {} not visible - dropping: {}",
          ValheimConfig.channelId(), message);
      return;
    }
    channel.sendMessage(message).queue(
        ok -> logger.info("Valheim state change posted"),
        err -> logger.warn("Valheim state change post failed: {}", err.toString()));
  }

  
  public static State currentState() {
    return MACHINE.state();
  }

  
  public static Optional<ServerInfo> lastSeen() {
    return Optional.ofNullable(lastSeen.get());
  }

  
  public static Optional<Instant> lastChange() {
    return Optional.ofNullable(lastChange.get());
  }

  
  public static Optional<Instant> lastPoll() {
    return Optional.ofNullable(lastPoll.get());
  }

  private static synchronized void loadState() {
    if (!Files.exists(STATE_FILE)) {
      return;
    }
    try {
      final JsonObject json =
          JsonParser.parseString(Files.readString(STATE_FILE, StandardCharsets.UTF_8))
              .getAsJsonObject();
      if (json.has("state")) {
        MACHINE.restore(State.valueOf(json.get("state").getAsString()));
      }
      if (json.has("lastChangeEpoch")) {
        lastChange.set(Instant.ofEpochSecond(json.get("lastChangeEpoch").getAsLong()));
      }
    } catch (final IOException | RuntimeException e) {
      logger.warn("Could not read {}: {}", STATE_FILE, e.toString());
    }
  }

  private static synchronized void saveState() {
    try {
      Files.createDirectories(STATE_FILE.getParent());
      final JsonObject json = new JsonObject();
      json.addProperty("address", ValheimConfig.address());
      json.addProperty("state", MACHINE.state().name());
      final Instant changed = lastChange.get();
      if (changed != null) {
        json.addProperty("lastChangeEpoch", changed.getEpochSecond());
      }
      final Instant polled = lastPoll.get();
      if (polled != null) {
        json.addProperty("lastPollEpoch", polled.getEpochSecond());
      }
      Files.writeString(STATE_FILE, GSON.toJson(json), StandardCharsets.UTF_8);
    } catch (final IOException | RuntimeException e) {
      logger.warn("Could not write {}: {}", STATE_FILE, e.toString());
    }
  }
}
