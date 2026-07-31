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
  private static boolean livePosts = true;
  private static boolean scoreboards = true;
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

  /**
   * Whether per-match session embeds get posted as games land. Off still tracks
   * and still marks matches seen - it only suppresses the posting, so turning it
   * back on doesn't dump a backlog. Defaults on.
   */
  public static synchronized boolean isLivePosts() {
    if (!loaded) {
      load();
    }
    return livePosts;
  }

  /** Sets and persists the live-post toggle. */
  public static synchronized void setLivePosts(final boolean on) {
    if (!loaded) {
      load();
    }
    livePosts = on;
    save();
    logger.info("Rivals live match posts {}", on ? "ENABLED" : "DISABLED");
  }

  /**
   * Whether each announced match also gets its full 12-player scoreboard posted
   * under the session embed. Defaults ON. Costs one extra scraper run per match,
   * so it can be muted independently of the match-history posts themselves.
   */
  public static synchronized boolean isScoreboards() {
    if (!loaded) {
      load();
    }
    return scoreboards;
  }

  /** Sets and persists the per-match scoreboard toggle. */
  public static synchronized void setScoreboards(final boolean on) {
    if (!loaded) {
      load();
    }
    scoreboards = on;
    save();
    logger.info("Rivals per-match scoreboards {}", on ? "ENABLED" : "DISABLED");
  }

  private static void load() {
    loaded = true;
    try {
      if (Files.exists(FILE)) {
        final JsonObject o = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
        if (o.has("livePosts") && !o.get("livePosts").isJsonNull()) {
          livePosts = o.get("livePosts").getAsBoolean();
        }
        if (o.has("scoreboards") && !o.get("scoreboards").isJsonNull()) {
          scoreboards = o.get("scoreboards").getAsBoolean();
        }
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
      o.addProperty("livePosts", livePosts);
      o.addProperty("scoreboards", scoreboards);
      Files.writeString(FILE, new Gson().toJson(o), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Failed to write rivals_config.json", e);
    }
  }
}
