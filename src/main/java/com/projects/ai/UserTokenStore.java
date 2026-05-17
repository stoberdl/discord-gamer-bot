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

/** Persists per-user token usage totals to a JSON file on disk. Thread-safe. */
public final class UserTokenStore {
  private static final Logger logger = LoggerFactory.getLogger(UserTokenStore.class);
  private static final Path STORE_PATH =
      Paths.get(com.projects.botconfig.AppPaths.PROJECT_DIR, "logs/user_tokens.json");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  public record UserUsage(long tokens, double cost, int requests) {}

  private UserTokenStore() {}

  /** Adds delta tokens/cost for a user. No-op if tokens <= 0. */
  public static synchronized void addUsage(
      final String userId, final long tokens, final double cost) {
    if (tokens <= 0) {
      return;
    }
    final Map<String, UserUsage> data = load();
    final UserUsage existing = data.getOrDefault(userId, new UserUsage(0, 0, 0));
    data.put(userId,
        new UserUsage(existing.tokens() + tokens, existing.cost() + cost, existing.requests() + 1));
    save(data);
  }

  /** Returns all stored user usages. */
  public static synchronized Map<String, UserUsage> getAll() {
    return load();
  }

  private static Map<String, UserUsage> load() {
    try {
      if (!Files.exists(STORE_PATH)) {
        return new HashMap<>();
      }
      final String content = Files.readString(STORE_PATH);
      if (content.isBlank()) {
        return new HashMap<>();
      }
      final JsonObject root = JsonParser.parseString(content).getAsJsonObject();
      final Map<String, UserUsage> result = new HashMap<>();
      for (final var entry : root.entrySet()) {
        final JsonObject u = entry.getValue().getAsJsonObject();
        result.put(entry.getKey(), new UserUsage(
            u.get("tokens").getAsLong(),
            u.get("cost").getAsDouble(),
            u.get("requests").getAsInt()));
      }
      return result;
    } catch (final Exception e) {
      logger.warn("Failed to load user tokens: {}", e.getMessage());
      return new HashMap<>();
    }
  }

  private static void save(final Map<String, UserUsage> data) {
    try {
      Files.createDirectories(STORE_PATH.getParent());
      final JsonObject root = new JsonObject();
      for (final var entry : data.entrySet()) {
        final JsonObject u = new JsonObject();
        u.addProperty("tokens", entry.getValue().tokens());
        u.addProperty("cost", entry.getValue().cost());
        u.addProperty("requests", entry.getValue().requests());
        root.add(entry.getKey(), u);
      }
      Files.writeString(STORE_PATH, GSON.toJson(root));
    } catch (final IOException e) {
      logger.warn("Failed to save user tokens: {}", e.getMessage());
    }
  }
}
