package com.projects.ai;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one character R wears for a whole day, and the plain-text way to change it.
 *
 *
 * <p>Chat used to roll a fresh character per session, so three people talking to R in the same hour
 * got three different characters. Now the roll happens once a day at {@link #ROTATE_HOUR}:00 and
 * every new session that day resumes the same one - {@link PersonaStore#pick} falls back here
 * instead of to a random draw.
 *
 *
 */
public final class PersonaRotation {
  private static final Logger logger = LoggerFactory.getLogger(PersonaRotation.class);

  /** Server-local zone, the same one every other scheduler in this bot runs on. */
  static final ZoneId ZONE = ZoneId.of("America/New_York");

  
  static final int ROTATE_HOUR = 5;

  
  public static final Duration USER_CHANGE_COOLDOWN = Duration.ofMinutes(10);

  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  private static final ScheduledExecutorService SCHEDULER =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "persona-rotation");
        t.setDaemon(true);
        return t;
      });

  private static Path storePath = Paths.get(AppPaths.PROJECT_DIR, "data", "persona_active.json");

  /** Persisted state. Guarded by the class monitor. */
  private static String pinned;
  private static boolean footer = true;
  private static String persona;
  private static String day;
  private static long lastUserChangeAt;
  private static boolean loaded;

  private PersonaRotation() {}

  
  public enum Status {
    /** The active character was changed. */
    CHANGED,
    /** Refused: another change landed less than {@link #USER_CHANGE_COOLDOWN} ago. */
    COOLDOWN,
    /** No living character goes by that name. */
    UNKNOWN,
    /** Refused: the roster is pinned to one character and swapping is off. */
    PINNED
  }

  /**
   * Outcome of {@link #setByUser}: what happened, which character is active now, and - when
   * refused - how long is left on the cooldown.
   */
  public record Change(Status status, String persona, Duration remaining) {}

  /**
   * Starts the 5 AM reroll. Also settles today's character right away, which is what catches a bot
   * that was down across a boundary: the read either finds a still-current choice and keeps it, or
   * sees a stale day and rolls.
   */
  public static void start() {
    logger.info("[PERSONA] active persona for today: {}", activePersona());
    final long delay = secondsUntilNextRotation(ZonedDateTime.now(ZONE));
    logger.info("[PERSONA] next rotation in {}h {}m", delay / 3600, (delay % 3600) / 60);
    PersonaAvatar.applyAsync(activePersona());
    SCHEDULER.scheduleAtFixedRate(() -> {
      rotate();
      PersonaAvatar.applyAsync(activePersona());
    }, delay, TimeUnit.DAYS.toSeconds(1), TimeUnit.SECONDS);
  }

  /** Seconds from {@code now} to the next {@link #ROTATE_HOUR}:00 in server-local time. */
  static long secondsUntilNextRotation(final ZonedDateTime now) {
    ZonedDateTime next = now.toLocalDate().atTime(ROTATE_HOUR, 0).atZone(ZONE);
    if (!now.isBefore(next)) {
      next = next.plusDays(1);
    }
    return ChronoUnit.SECONDS.between(now, next);
  }

  
  static String personaDay(final ZonedDateTime now) {
    return now.minusHours(ROTATE_HOUR).toLocalDate().toString();
  }

  /**
   * The character the roster is pinned to, or null when the daily rotation is running normally.
   *
   *
   */
  public static synchronized String pinnedPersona() {
    load();
    return pinned != null && PersonaStore.installed().contains(pinned) ? pinned : null;
  }

  
  public static synchronized boolean footerEnabled() {
    load();
    return footer;
  }

  /** Turns the reply footer on or off and writes the choice through. */
  public static synchronized void setFooterEnabled(final boolean enabled) {
    load();
    footer = enabled;
    save();
    logger.info("[PERSONA] reply footer {}", enabled ? "enabled" : "disabled");
  }

  /** Pins the roster to one character. Takes effect on the next turn of every live chat. */
  public static synchronized void pin(final String slug) {
    pinned = slug;
    persona = slug;
    day = personaDay(ZonedDateTime.now(ZONE));
    save();
    PersonaStore.unbindAll();
    logger.info("[PERSONA] pinned to {} - rotation and kill votes are off", slug);
  }

  /**
   * Pins the roster to a character somebody named in chat, so the 5 AM roll stops moving it.
   *
   */
  public static synchronized Change pinByUser(final String requestedName) {
    load();
    final String slug = resolve(requestedName);
    if (slug == null) {
      return new Change(Status.UNKNOWN, persona, Duration.ZERO);
    }
    pin(slug);
    return new Change(Status.CHANGED, slug, Duration.ZERO);
  }

  /**
   * Releases the pin and hands the roster back to the daily rotation.
   *
   */
  public static synchronized void unpin() {
    load();
    final String released = pinned;
    pinned = null;
    rollDifferentFrom(released);
    save();
    PersonaStore.unbindAll();
    logger.info(
        "[PERSONA] pin released ({}) - now wearing {}, daily rotation resumes", released, persona);
  }

  
  public static String activePersona() {
    return activePersonaAt(ZonedDateTime.now(ZONE));
  }

  /**
   * {@link #activePersona()} as of an arbitrary moment, so the day boundary is testable.
   *
   */
  static synchronized String activePersonaAt(final ZonedDateTime now) {
    load();
    final String pin = pinnedPersona();
    if (pin != null) {
      return pin;
    }
    final String today = personaDay(now);
    if (persona != null && today.equals(day) && PersonaStore.available().contains(persona)) {
      return persona;
    }
    return roll(today);
  }

  
  static synchronized void rotate() {
    if (pinnedPersona() != null) {
      logger.info("[PERSONA] daily rotation skipped: pinned to {}", pinnedPersona());
      return;
    }
    final String previous = persona;
    final String rolled = roll(personaDay(ZonedDateTime.now(ZONE)));
    logger.info("[PERSONA] daily rotation: {} -> {}", previous, rolled);
    // Existing sessions are pinned to the old character; drop those pins so the new day's
    // character is what every session resolves to.
    PersonaStore.unbindAll();
  }

  /**
   * Switches the active character because somebody asked in chat. Applies to the chat it was asked
   * in (session pins are dropped, so the very next turn resolves to the new character) and stands
   * until the next 5 AM rotation. Refused while the cooldown is running.
   */
  public static synchronized Change setByUser(final String requestedName) {
    load();
    final String pin = pinnedPersona();
    if (pin != null) {
      return new Change(Status.PINNED, pin, Duration.ZERO);
    }
    final Duration left = cooldownRemaining();
    if (!left.isZero()) {
      return new Change(Status.COOLDOWN, persona, left);
    }
    final String slug = resolve(requestedName);
    if (slug == null) {
      return new Change(Status.UNKNOWN, persona, Duration.ZERO);
    }
    persona = slug;
    day = personaDay(ZonedDateTime.now(ZONE));
    lastUserChangeAt = System.currentTimeMillis();
    save();
    PersonaStore.unbindAll();
    logger.info("[PERSONA] active persona set by user to {}", slug);
    return new Change(Status.CHANGED, slug, Duration.ZERO);
  }

  /** How long is left before another user-requested change is allowed. Zero when none. */
  public static synchronized Duration cooldownRemaining() {
    load();
    if (lastUserChangeAt <= 0) {
      return Duration.ZERO;
    }
    final Duration elapsed = Duration.ofMillis(System.currentTimeMillis() - lastUserChangeAt);
    if (elapsed.isNegative() || elapsed.compareTo(USER_CHANGE_COOLDOWN) >= 0) {
      return Duration.ZERO;
    }
    return USER_CHANGE_COOLDOWN.minus(elapsed);
  }

  /** "3m 20s" - how a refusal tells the user what they're waiting on. */
  public static String describe(final Duration remaining) {
    final long total = Math.max(0, remaining.toSeconds());
    return (total / 60) + "m " + (total % 60) + "s";
  }

  /**
   * The slug for a name a user typed: file slug or the display name off the footer, case
   * insensitive. Dead characters do not resolve - a killed one must stay killed.
   */
  private static String resolve(final String requested) {
    if (requested == null || requested.isBlank()) {
      return null;
    }
    final String wanted = requested.strip();
    for (final String name : PersonaStore.available()) {
      if (wanted.equalsIgnoreCase(name) || wanted.equalsIgnoreCase(PersonaStore.displayName(name))) {
        return name;
      }
    }
    return null;
  }

  /**
   * Rolls a living character for today, avoiding {@code avoid} while any other one is alive. Used
   * by {@link #unpin} so releasing a pin actually moves the character off the pinned one.
   */
  private static void rollDifferentFrom(final String avoid) {
    final String today = personaDay(ZonedDateTime.now(ZONE));
    final List<String> names = new ArrayList<>(PersonaStore.available());
    names.remove(avoid);
    if (names.isEmpty()) {
      roll(today);
      return;
    }
    persona = names.get(ThreadLocalRandom.current().nextInt(names.size()));
    day = today;
  }

  /** Rolls a living character for {@code forDay} and writes it through. */
  private static String roll(final String forDay) {
    final List<String> names = PersonaStore.available();
    if (names.isEmpty()) {
      return persona;
    }
    persona = names.get(ThreadLocalRandom.current().nextInt(names.size()));
    day = forDay;
    save();
    return persona;
  }

  /** Test hook: point the store at a scratch file and forget everything in memory (a "restart"). */
  static synchronized void useStoreForTest(final Path path) {
    storePath = path;
    pinned = null;
    footer = true;
    persona = null;
    day = null;
    lastUserChangeAt = 0;
    loaded = false;
  }

  private static void load() {
    if (loaded) {
      return;
    }
    loaded = true;
    if (!Files.exists(storePath)) {
      return;
    }
    try {
      final JsonObject root =
          JsonParser.parseString(Files.readString(storePath, StandardCharsets.UTF_8))
              .getAsJsonObject();
      if (root.has("footer") && !root.get("footer").isJsonNull()) {
        footer = root.get("footer").getAsBoolean();
      }
      if (root.has("pinned") && !root.get("pinned").isJsonNull()) {
        pinned = root.get("pinned").getAsString();
      }
      if (root.has("persona") && !root.get("persona").isJsonNull()) {
        persona = root.get("persona").getAsString();
      }
      if (root.has("day") && !root.get("day").isJsonNull()) {
        day = root.get("day").getAsString();
      }
      if (root.has("lastUserChangeAt") && !root.get("lastUserChangeAt").isJsonNull()) {
        lastUserChangeAt = root.get("lastUserChangeAt").getAsLong();
      }
      logger.info("[PERSONA] rotation state loaded: {} (day {})", persona, day);
    } catch (final Exception e) {
      // A corrupt file must not take chat down; roll fresh and overwrite.
      logger.warn("Could not read {}: {}", storePath, e.getMessage());
    }
  }

  private static void save() {
    final JsonObject root = new JsonObject();
    if (pinned != null) {
      root.addProperty("pinned", pinned);
    }
    root.addProperty("footer", footer);
    root.addProperty("persona", persona);
    root.addProperty("day", day);
    root.addProperty("lastUserChangeAt", lastUserChangeAt);
    try {
      final Path parent = storePath.getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      Files.writeString(storePath, GSON.toJson(root), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Could not write {}", storePath, e);
    }
  }
}
