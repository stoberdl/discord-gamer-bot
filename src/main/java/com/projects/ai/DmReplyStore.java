package com.projects.ai;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Persists the origin (channel + triggering message) of an outgoing {@code dm_user} so that
 * when the DM'd user replies in their DMs, the reply can be forwarded back to the channel where
 * the DM was initiated, as a reply to the original triggering message.
 *
 * <p>Backed by a small JSON file so pending DM origins survive bot restarts. Keyed by the DM
 * recipient's user id; a new DM to the same user overwrites the previous origin. {@link #take}
 * consumes the entry (get + remove) so each DM is forwarded at most once.
 */
public final class DmReplyStore {
  private static final Logger logger = LoggerFactory.getLogger(DmReplyStore.class);
  private static final Path STORE_PATH =
      Paths.get(com.projects.botconfig.AppPaths.PROJECT_DIR, "data/dm_reply_origins.json");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  /** The channel + triggering message a DM was initiated from. */
  public record Origin(String channelId, String messageId) {}

  private DmReplyStore() {}

  /** Records where a DM to {@code userId} was initiated from. */
  public static synchronized void record(
      final String userId, final String channelId, final String messageId) {
    if (userId == null || channelId == null || messageId == null) {
      return;
    }
    final Map<String, Origin> data = load();
    data.put(userId, new Origin(channelId, messageId));
    save(data);
  }

  /** Users R DM'd whose reply hasn't been relayed yet (for the startup catch-up). */
  public static synchronized java.util.Set<String> pendingUsers() {
    return new java.util.HashSet<>(load().keySet());
  }

  /** Returns and removes the stored origin for {@code userId}, or {@code null} if none. */
  public static synchronized Origin take(final String userId) {
    final Map<String, Origin> data = load();
    final Origin origin = data.remove(userId);
    if (origin != null) {
      save(data);
    }
    return origin;
  }

  private static Map<String, Origin> load() {
    try {
      if (!Files.exists(STORE_PATH)) {
        return new HashMap<>();
      }
      final String content = Files.readString(STORE_PATH);
      if (content.isBlank()) {
        return new HashMap<>();
      }
      final JsonObject root = JsonParser.parseString(content).getAsJsonObject();
      final Map<String, Origin> result = new HashMap<>();
      for (final var entry : root.entrySet()) {
        final JsonObject o = entry.getValue().getAsJsonObject();
        result.put(entry.getKey(),
            new Origin(o.get("channelId").getAsString(), o.get("messageId").getAsString()));
      }
      return result;
    } catch (final Exception e) {
      logger.warn("Failed to load DM reply origins: {}", e.getMessage());
      return new HashMap<>();
    }
  }

  private static void save(final Map<String, Origin> data) {
    try {
      Files.createDirectories(STORE_PATH.getParent());
      final JsonObject root = new JsonObject();
      for (final var entry : data.entrySet()) {
        final JsonObject o = new JsonObject();
        o.addProperty("channelId", entry.getValue().channelId());
        o.addProperty("messageId", entry.getValue().messageId());
        root.add(entry.getKey(), o);
      }
      Files.writeString(STORE_PATH, GSON.toJson(root));
    } catch (final IOException e) {
      logger.warn("Failed to save DM reply origins: {}", e.getMessage());
    }
  }
}
