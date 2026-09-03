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

  private static volatile String current;
  private static volatile Instant lastChange = Instant.EPOCH;
  private static volatile Instant blockedUntil = Instant.EPOCH;
  private static volatile boolean stateLoaded;

  private PersonaAvatar() {}

  
  public static void applyAsync(final String personaName) {
    if (personaName == null || personaName.isEmpty()) {
      return;
    }
    loadState();
    if (personaName.equals(current)) {
      return;    }
    final Instant now = Instant.now();
    if (now.isBefore(blockedUntil)) {
      logger.debug("[PFP] {} skipped, backing off until {}", personaName, blockedUntil);
      return;
    }
    if (Duration.between(lastChange, now).compareTo(MIN_GAP) < 0) {
      logger.debug("[text kept private]",
          personaName, Duration.between(lastChange, now).toSeconds());
      return;
    }
    final File image = imageFor(personaName);
    if (image == null) {
      return;
    }
    if (!IN_FLIGHT.compareAndSet(false, true)) {
      return;    }
    Thread.startVirtualThread(() -> {
      try {
        apply(personaName, image);
      } finally {
        IN_FLIGHT.set(false);
      }
    });
  }

  /** The image on disk for a character, or null when it has none (which is not an error). */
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
      logger.info("[PFP] bot is wearing {} (set {})", current, lastChange);
    } catch (final Exception e) {
      logger.warn("Could not read {}: {}", STATE, e.getMessage());
    }
  }

  private static void saveState() {
    final JsonObject o = new JsonObject();
    o.addProperty("persona", current);
    o.addProperty("changedAt", lastChange.toString());
    try {
      Files.createDirectories(STATE.getParent());
      Files.writeString(STATE, o.toString(), StandardCharsets.UTF_8);
    } catch (final Exception e) {
      logger.warn("Could not write {}: {}", STATE, e.getMessage());
    }
  }

  /** Test hook: reset the in-memory view without touching Discord. */
  static synchronized void resetForTest(final String wearing, final Instant changedAt) {
    stateLoaded = true;
    current = wearing;
    lastChange = changedAt;
    blockedUntil = Instant.EPOCH;
    IN_FLIGHT.set(false);
  }

  
  static String currentForTest() {
    return current;
  }

  
  static boolean wouldSwapForTest(final String personaName) {
    if (personaName == null || personaName.isEmpty() || personaName.equals(current)) {
      return false;
    }
    final Instant now = Instant.now();
    return !now.isBefore(blockedUntil)
        && Duration.between(lastChange, now).compareTo(MIN_GAP) >= 0
        && imageFor(personaName) != null;
  }
}
