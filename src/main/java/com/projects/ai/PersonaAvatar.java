package com.projects.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.ReadyCheckManager;
import com.projects.botconfig.AppPaths;
import com.projects.util.AvatarUtil;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Icon;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Puts the current character's face on the bot.
 *
 *
 * <p><b>Why this is careful.</b> Changing a bot's global avatar is heavily rate limited by Discord
 * and the limit is shared with everything else the bot does, so this never fires speculatively:
 *
 */
public final class PersonaAvatar {
  private static final Logger logger = LoggerFactory.getLogger(PersonaAvatar.class);

  private static final Path DIR = Paths.get(AppPaths.PROJECT_DIR, "personas", "avatars");
  private static final Path STATE =
      Paths.get(AppPaths.PROJECT_DIR, "data", "persona_avatar_state.json");

  /** Floor between avatar changes. Discord's own limit is stricter than its documentation. */
  private static final Duration MIN_GAP = Duration.ofMinutes(10);

  /** How long to stop trying after Discord rejects a change. */
  private static final Duration BACKOFF = Duration.ofMinutes(30);

  private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
  private static final AtomicBoolean RETRY_SCHEDULED = new AtomicBoolean(false);

  /** The face that wanted to go up but couldn't yet. Latest request wins. */
  private static volatile String pending;

  private static volatile String current;
  private static volatile Instant lastChange = Instant.EPOCH;
  private static volatile Instant blockedUntil = Instant.EPOCH;
  private static volatile boolean stateLoaded;

  /**
   * Personas whose picture somebody chose by hand: nothing automatic may replace it.
   *
   */
  private static final java.util.Set<String> LOCKED =
      java.util.concurrent.ConcurrentHashMap.newKeySet();

  
  static boolean isLocked(final String personaName) {
    loadState();
    return LOCKED.contains(personaName);
  }

  private PersonaAvatar() {}

  
  public static void applyAsync(final String personaName) {
    if (personaName == null || personaName.isEmpty()) {
      return;
    }
    loadState();
    final File image = imageFor(personaName);
    if (personaName.equals(current) && !imageChangedSince(image, lastChange)) {
      pending = null; // already wearing this face: the continuing-conversation case, costs nothing
      return;
    }
    if (image == null) {
      return;
    }
    final Instant now = Instant.now();
    if (now.isBefore(blockedUntil)) {
      logger.debug("[PFP] {} queued, backing off until {}", personaName, blockedUntil);
      queue(personaName, blockedUntil);
      return;
    }
    final Instant openAt = lastChange.plus(MIN_GAP);
    if (now.isBefore(openAt)) {
      logger.debug("[PFP] {} queued, last change was {}s ago",
          personaName, Duration.between(lastChange, now).toSeconds());
      queue(personaName, openAt);
      return;
    }
    pending = null;
    if (!IN_FLIGHT.compareAndSet(false, true)) {
      return; // another swap is mid-flight; this turn keeps whatever is up
    }
    Thread.startVirtualThread(() -> {
      try {
        apply(personaName, image);
      } finally {
        IN_FLIGHT.set(false);
      }
    });
  }

  /**
   * Holds a skipped swap and wakes up once to retry it. Only one waiter ever exists; every further
   * request while it sleeps just overwrites {@code pending}, so the face that lands is the one the
   * bot actually wants by then, not a backlog of stale ones.
   */
  private static void queue(final String personaName, final Instant readyAt) {
    pending = personaName;
    if (!RETRY_SCHEDULED.compareAndSet(false, true)) {
      return;
    }
    final long waitMs = Math.max(1000L, Duration.between(Instant.now(), readyAt).toMillis() + 1000L);
    Thread.startVirtualThread(() -> {
      try {
        Thread.sleep(waitMs);
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        RETRY_SCHEDULED.set(false);
        return;
      }
      RETRY_SCHEDULED.set(false);
      final String next = pending;
      if (next != null) {
        applyAsync(next);
      }
    });
  }

  /** The image on disk for a character, or null when it has none (which is not an error). */
  /** True when the face file on disk was written after {@code since}, i.e. it is not what's up. */
  static boolean imageChangedSince(final File image, final Instant since) {
    return image != null && image.lastModified() > since.toEpochMilli();
  }

  private static File imageFor(final String personaName) {
    for (final String ext : new String[] {".png", ".jpg", ".jpeg", ".gif"}) {
      final File f = DIR.resolve(personaName + ext).toFile();
      if (f.isFile()) {
        return f;
      }
    }
    logger.debug("[PFP] no avatar image for persona {}", personaName);
    return null;
  }

  private static void apply(final String personaName, final File image) {
    final JDA jda = ReadyCheckManager.getJDA();
    if (jda == null) {
      return;
    }
    File prepared = null;
    try {
      prepared = AvatarUtil.prepareForAvatar(image);
      jda.getSelfUser().getManager().setAvatar(Icon.from(prepared)).complete();
      current = personaName;
      lastChange = Instant.now();
      saveState();
      logger.info("[PFP] avatar swapped to {}", personaName);
    } catch (final Exception e) {
      // Almost always Discord refusing the change (rate limit). Back off rather than hammering it;
      // the reply still goes out, just under the previous face.
      blockedUntil = Instant.now().plus(BACKOFF);
      logger.warn("[PFP] could not set avatar to {} ({}), backing off until {}",
          personaName, e.getMessage(), blockedUntil);
    } finally {
      if (prepared != null && !prepared.delete()) {
        prepared.deleteOnExit();
      }
    }
  }

  
  private static synchronized void loadState() {
    if (stateLoaded) {
      return;
    }
    stateLoaded = true;
    if (!Files.exists(STATE)) {
      return;
    }
    try {
      final JsonObject o =
          JsonParser.parseString(Files.readString(STATE, StandardCharsets.UTF_8)).getAsJsonObject();
      if (o.has("persona") && !o.get("persona").isJsonNull()) {
        current = o.get("persona").getAsString();
      }
      if (o.has("changedAt") && !o.get("changedAt").isJsonNull()) {
        lastChange = Instant.parse(o.get("changedAt").getAsString());
      }
      if (o.has("locked")) {
        o.getAsJsonArray("locked").forEach(e -> LOCKED.add(e.getAsString()));
      }
      logger.info("[PFP] bot is wearing {} (set {}), chosen by hand: {}", current, lastChange, LOCKED);
    } catch (final Exception e) {
      logger.warn("Could not read {}: {}", STATE, e.getMessage());
    }
  }

  private static void saveState() {
    final JsonObject o = new JsonObject();
    o.addProperty("persona", current);
    o.addProperty("changedAt", lastChange.toString());
    final var locked = new com.google.gson.JsonArray();
    LOCKED.stream().sorted().forEach(locked::add);
    o.add("locked", locked);
    try {
      Files.createDirectories(STATE.getParent());
      Files.writeString(STATE, o.toString(), StandardCharsets.UTF_8);
    } catch (final Exception e) {
      logger.warn("Could not write {}: {}", STATE, e.getMessage());
    }
  }

  
  public static void forceReapply(final String personaName) {
    loadState();
    synchronized (PersonaAvatar.class) {
      if (personaName.equals(current)) {
        current = null;
      }
    }
    applyAsync(personaName);
  }

  
  public static boolean adoptLive(final File picture) {
    return adoptLive(picture, PersonaRotation.activePersona(), DIR);
  }

  static synchronized boolean adoptLive(final File picture, final String persona, final Path dir) {
    if (persona == null || picture.getName().endsWith(".gif")) {
      return false;
    }
    File square = null;
    try {
      final var image = javax.imageio.ImageIO.read(picture);
      if (image == null) {
        return false;
      }
      loadState();
      Files.createDirectories(dir);
      square = File.createTempFile("face", ".png", dir.toFile());
      if (!javax.imageio.ImageIO.write(image, "png", square)) {
        return false;
      }
      Files.move(square.toPath(), dir.resolve(persona + ".png"),
          java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      // After the file is written, so the file never looks newer than the face that is up.
      current = persona;
      lastChange = Instant.now().plusSeconds(1);
      pending = null;
      LOCKED.add(persona);
      saveState();
      return true;
    } catch (final Exception e) {
      logger.warn("[PFP] live avatar not saved for {}: {}", persona, e.getMessage());
      return false;
    } finally {
      if (square != null && square.exists() && !square.delete()) {
        square.deleteOnExit();
      }
    }
  }

  /** Test hook: reset the in-memory view without touching Discord. */
  static synchronized void resetForTest(final String wearing, final Instant changedAt) {
    stateLoaded = true;
    LOCKED.clear();
    current = wearing;
    lastChange = changedAt;
    blockedUntil = Instant.EPOCH;
    pending = null;
    IN_FLIGHT.set(false);
    RETRY_SCHEDULED.set(false);
  }

  
  static String currentForTest() {
    return current;
  }

  /** Test hook: the face waiting on the rate limit, or null when nothing is queued. */
  static String pendingForTest() {
    return pending;
  }

  
  static boolean wouldSwapForTest(final String personaName) {
    if (personaName == null || personaName.isEmpty()) {
      return false;
    }
    if (personaName.equals(current) && !imageChangedSince(imageFor(personaName), lastChange)) {
      return false;
    }
    final Instant now = Instant.now();
    return !now.isBefore(blockedUntil)
        && Duration.between(lastChange, now).compareTo(MIN_GAP) >= 0
        && imageFor(personaName) != null;
  }
}
