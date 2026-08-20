package com.projects.ai;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class RecurringReminderScheduler {

  private static final Logger logger = LoggerFactory.getLogger(RecurringReminderScheduler.class);
  private static final Path CONFIG_FILE = Path.of("data", "recurring_reminders.json");
  private static final Path STATE_FILE = Path.of("data", "recurring_reminders_state.json");
  private static final Gson GSON = new Gson();

  
  static final List<String> WORDS = List.of(
      "anchor", "amber", "acorn", "atlas", "arrow", "aurora", "basalt", "beacon",
      "bramble", "breeze", "bucket", "canyon", "cedar", "chalk", "cinder", "clover",
      "cobalt", "comet", "copper", "crater", "cricket", "crimson", "dagger", "dawn",
      "delta", "dune", "ember", "engine", "falcon", "fathom", "fennel", "ferry",
      "flint", "forest", "fountain", "fossil", "gadget", "garnet", "glacier", "granite",
      "gravel", "grotto", "harbor", "hazel", "helix", "hollow", "horizon", "hurdle",
      "indigo", "ingot", "ivory", "jasper", "jetty", "junction", "kettle", "kindling",
      "lantern", "ledger", "lichen", "lumber", "magnet", "mallet", "marble", "meadow",
      "mesa", "meteor", "mineral", "mitten", "monsoon", "mortar", "nectar", "nickel",
      "nomad", "notch", "oasis", "obsidian", "onyx", "orbit", "otter", "oxide",
      "paddle", "pebble", "pigment", "pillar", "pinnacle", "plateau", "prairie", "prism",
      "quarry", "quartz", "quiver", "radish", "rafter", "ravine", "reef", "ribbon",
      "rivet", "rudder", "saffron", "sapling", "satchel", "shale", "shovel", "signal",
      "silo", "sledge", "socket", "spindle", "sprocket", "steeple", "summit", "syrup",
      "tackle", "talon", "tandem", "tapestry", "thicket", "thimble", "timber", "tundra",
      "turbine", "twine", "umber", "valley", "vessel", "vector", "walnut", "willow",
      "wharf", "whisker", "wicker", "windmill", "wrench", "zenith", "zephyr", "zinc");

  private static final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "recurring-reminder");
        t.setDaemon(true);
        return t;
      });

  
  private static final Map<String, Long> lastFired = new HashMap<>();

  private RecurringReminderScheduler() {}

  public static void start(final JDA jda) {
    loadState();
    scheduler.scheduleAtFixedRate(() -> {
      try {
        tick(jda);
      } catch (final Exception e) {
        logger.error("Recurring reminder tick failed", e);
      }
    }, 15, 30, TimeUnit.SECONDS);
    logger.info("RecurringReminderScheduler started (config={})", CONFIG_FILE);
  }

  private static void tick(final JDA jda) {
    if (!Files.exists(CONFIG_FILE)) {
      return;
    }
    final JsonArray reminders;
    try {
      reminders = JsonParser.parseString(Files.readString(CONFIG_FILE)).getAsJsonArray();
    } catch (final Exception e) {
      logger.error("Failed to read {}", CONFIG_FILE, e);
      return;
    }

    for (final var element : reminders) {
      final JsonObject r = element.getAsJsonObject();
      try {
        checkAndFire(jda, r);
      } catch (final Exception e) {
        logger.error("Bad recurring reminder entry: {}", r, e);
      }
    }
  }

  private static void checkAndFire(final JDA jda, final JsonObject r) {
    if (r.has("enabled") && !r.get("enabled").getAsBoolean()) {
      return;
    }
    final String id = r.get("id").getAsString();
    final ZoneId zone = ZoneId.of(r.has("zone") ? r.get("zone").getAsString() : "-06:00");
    final ZonedDateTime now = ZonedDateTime.now(zone);

    if (!matchesSchedule(r, now)) {
      return;
    }

    final long epochMinute = now.toEpochSecond() / 60;
    if (lastFired.getOrDefault(id, -1L) == epochMinute) {
      return;    }
    lastFired.put(id, epochMinute);
    saveState();

    final String userId = r.get("userId").getAsString();
    final String message = resolveMessage(r);
    jda.retrieveUserById(userId).queue(
        user -> user.openPrivateChannel().queue(
            channel -> channel.sendMessage(message).queue(
                ok -> logger.info("Recurring reminder '{}' DMed to {}", id, userId),
                err -> logger.error("Recurring reminder '{}' send failed: {}", id, err.getMessage())),
            err -> logger.error("Recurring reminder '{}' openPrivateChannel failed: {}", id, err.getMessage())),
        err -> logger.error("Recurring reminder '{}' user {} not found: {}", id, userId, err.getMessage()));
  }

  
  static boolean matchesSchedule(final JsonObject r, final ZonedDateTime now) {
    final int minute = r.get("minute").getAsInt();
    if (now.getMinute() != minute) {
      return false;
    }
    if (r.has("hours")) {
      for (final var h : r.getAsJsonArray("hours")) {
        if (h.getAsInt() == now.getHour()) {
          return true;
        }
      }
      return false;
    }
    return now.getHour() >= r.get("startHour").getAsInt()
        && now.getHour() <= r.get("endHour").getAsInt();
  }

  
  static String resolveMessage(final JsonObject r) {
    if (r.has("source") && "random_word".equals(r.get("source").getAsString())) {
      return randomWord();
    }
    return r.has("message") ? r.get("message").getAsString() : "";
  }

  
  static String randomWord() {
    return WORDS.get(ThreadLocalRandom.current().nextInt(WORDS.size()));
  }

  private static void loadState() {
    try {
      if (Files.exists(STATE_FILE)) {
        final JsonObject state = JsonParser.parseString(Files.readString(STATE_FILE)).getAsJsonObject();
        for (final String key : state.keySet()) {
          lastFired.put(key, state.get(key).getAsLong());
        }
      }
    } catch (final Exception e) {
      logger.warn("[text kept private]", e);
    }
  }

  private static void saveState() {
    try {
      Files.createDirectories(STATE_FILE.getParent());
      Files.writeString(STATE_FILE, GSON.toJson(lastFired));
    } catch (final Exception e) {
      logger.error("[text kept private]", e);
    }
  }
}
