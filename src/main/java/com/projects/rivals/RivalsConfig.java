package com.projects.rivals;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Persists the Discord channel used for Marvel Rivals tracking output.
 * Set at runtime via {@code /rivalstrack channel}; seeded once from the
 * {@code RIVALS_TRACKER_CHANNEL_ID} env var if no channel has been chosen yet.
 */
public final class RivalsConfig {
  private static final Logger logger = LoggerFactory.getLogger(RivalsConfig.class);
  private static final Path FILE = Paths.get(AppPaths.PROJECT_DIR, "logs/rivals_config.json");

  private static String channelId;
  private static boolean loaded;

  private RivalsConfig() {}

  /** The configured output channel ID, or null if none is set. */
  public static synchronized String getChannelId() {
    if (!loaded) {
      load();
    }
    return channelId;
  }

  /** Sets and persists the output channel ID. */
  public static synchronized void setChannelId(final String id) {
    channelId = id;
    loaded = true;
    save();
    logger.info("Rivals output channel set to {}", id);
  }

  private static void load() {
    loaded = true;
    try {
      if (Files.exists(FILE)) {
        final JsonObject o = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
        if (o.has("channelId") && !o.get("channelId").isJsonNull()) {
          channelId = o.get("channelId").getAsString();
          return;
        }
      }
    } catch (final IOException | RuntimeException e) {
      logger.warn("Could not read rivals_config.json - falling back to env", e);
    }
    final String env = System.getenv("RIVALS_TRACKER_CHANNEL_ID");
    if (env != null && !env.isBlank()) {
      channelId = env.trim();
    }
  }

  private static void save() {
    try {
      Files.createDirectories(FILE.getParent());
      final JsonObject o = new JsonObject();
      o.addProperty("channelId", channelId);
      Files.writeString(FILE, new Gson().toJson(o), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Failed to write rivals_config.json", e);
    }
  }
}
