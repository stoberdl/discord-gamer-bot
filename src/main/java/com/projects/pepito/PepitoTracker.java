package com.projects.pepito;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.utils.FileUpload;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Posts Pépito the cat's cat-door events (out / back home) with the door-cam photo.
 *
 *
 * <p>Source is the cat door's own public API (no key, no X): {@code last-status} returns
 * {@code {event, type: in|out, time: unix seconds, img}}. Polled once a minute; the last
 * announced {@code time} is persisted so restarts never repost. The first ever poll only sets
 * the baseline.
 */
public final class PepitoTracker {
  private static final Logger logger = LoggerFactory.getLogger(PepitoTracker.class);

  static final String API_URL = "https://api.thecatdoor.com/rest/v1/last-status";
  
  private static final String DEFAULT_CHANNEL_ID = "918290851430400019";
  private static final long POLL_SECONDS = 60;
  private static final Path STATE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/pepito_state.txt");

  private static final OkHttpClient HTTP = new OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(20, TimeUnit.SECONDS)
      .build();
  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "pepito-tracker");
        t.setDaemon(true);
        return t;
      });

  private static JDA jda;
  private static long lastTime = -1;

  private PepitoTracker() {}

  /** One cat-door event. */
  record Event(String type, long time, String img) {}

  /** Parses the API body; empty if it is not a usable in/out event. */
  static Optional<Event> parse(final String body) {
    try {
      final JsonObject o = JsonParser.parseString(body).getAsJsonObject();
      final String type = o.has("type") ? o.get("type").getAsString() : null;
      if (!"in".equals(type) && !"out".equals(type) || !o.has("time")) {
        return Optional.empty();
      }
      final String img = o.has("img") && !o.get("img").isJsonNull()
          ? o.get("img").getAsString() : null;
      return Optional.of(new Event(type, o.get("time").getAsLong(), img));
    } catch (final RuntimeException e) {
      return Optional.empty();
    }
  }

  /** Message text: status plus Discord timestamps of the API event time. */
  static String format(final Event e) {
    final String status = "in".equals(e.type()) ? "🏠 Pépito is **back home**" : "🐾 Pépito is **out**";
    return status + " - <t:" + e.time() + ":T> (<t:" + e.time() + ":R>)";
  }

  /** True when this event should be posted given the last announced time (-1 = no baseline). */
  static boolean isNew(final Event e, final long last) {
    return last >= 0 && e.time() > last;
  }

  /** Called once on bot startup. */
  public static void start(final JDA jdaInstance) {
    jda = jdaInstance;
    lastTime = readState();
    SCHED.scheduleWithFixedDelay(PepitoTracker::poll, 20, POLL_SECONDS, TimeUnit.SECONDS);
    logger.info("Pepito tracker started, last announced time {}", lastTime);
  }

  private static void poll() {
    try {
      final Optional<Event> ev = fetch();
      if (ev.isEmpty()) {
        return;
      }
      final Event e = ev.get();
      if (lastTime < 0) {
        lastTime = e.time();
        writeState(lastTime);
        return;
      }
      if (!isNew(e, lastTime)) {
        return;
      }
      lastTime = e.time();
      writeState(lastTime);
      post(e);
    } catch (final Exception ex) {
      logger.warn("Pepito poll failed: {}", ex.toString());
    }
  }

  private static Optional<Event> fetch() throws Exception {
    try (Response r = HTTP.newCall(new Request.Builder().url(API_URL).build()).execute()) {
      if (!r.isSuccessful() || r.body() == null) {
        return Optional.empty();
      }
      return parse(r.body().string());
    }
  }

  private static void post(final Event e) {
    final String channelId = Optional.ofNullable(System.getenv("PEPITO_CHANNEL_ID"))
        .filter(s -> !s.isBlank()).orElse(DEFAULT_CHANNEL_ID);
    final MessageChannel channel = jda.getChannelById(MessageChannel.class, channelId);
    if (channel == null) {
      logger.warn("Pepito channel {} not found", channelId);
      return;
    }
    final byte[] pic = e.img() == null ? null : download(e.img());
    if (pic != null) {
      channel.sendMessage(format(e))
          .addFiles(FileUpload.fromData(pic, "pepito-" + e.time() + "-" + e.type() + ".jpg"))
          .queue();
    } else {
      channel.sendMessage(format(e) + (e.img() != null ? "\n" + e.img() : "")).queue();
    }
  }

  private static byte[] download(final String url) {
    try (Response r = HTTP.newCall(new Request.Builder().url(url).build()).execute()) {
      return r.isSuccessful() && r.body() != null ? r.body().bytes() : null;
    } catch (final Exception ex) {
      logger.warn("Pepito image download failed: {}", ex.toString());
      return null;
    }
  }

  private static long readState() {
    try {
      return Long.parseLong(Files.readString(STATE_FILE, StandardCharsets.UTF_8).trim());
    } catch (final Exception e) {
      logger.debug("Pepito: no readable state file ({}), starting fresh", e.toString());
      return -1;
    }
  }

  private static void writeState(final long t) {
    try {
      Files.writeString(STATE_FILE, Long.toString(t), StandardCharsets.UTF_8);
    } catch (final Exception e) {
      logger.warn("Pepito state write failed: {}", e.toString());
    }
  }
}
