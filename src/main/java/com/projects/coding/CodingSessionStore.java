package com.projects.coding;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class CodingSessionStore {

  private static final Logger logger = LoggerFactory.getLogger(CodingSessionStore.class);
  private static final Path FILE = Paths.get(AppPaths.PROJECT_DIR, "logs/coding_sessions.json");

  
  public record Record(String sessionId, String requesterId, String parentChannelId) {}

  private static final Map<String, Record> BY_THREAD = deserialize(readFile());

  private CodingSessionStore() {}

  
  public static synchronized void put(final String threadId, final String sessionId,
      final String requesterId, final String parentChannelId) {
    if (threadId == null || sessionId == null || sessionId.isBlank()) {
      return;
    }
    BY_THREAD.put(threadId, new Record(sessionId, requesterId, parentChannelId));
    save();
  }

  
  public static synchronized Record get(final String threadId) {
    return threadId == null ? null : BY_THREAD.get(threadId);
  }

  
  public static synchronized void remove(final String threadId) {
    if (threadId != null && BY_THREAD.remove(threadId) != null) {
      save();
    }
  }


  
  static String serialize(final Map<String, Record> map) {
    final JsonObject root = new JsonObject();
    for (final Map.Entry<String, Record> e : map.entrySet()) {
      final Record r = e.getValue();
      final JsonObject o = new JsonObject();
      o.addProperty("sessionId", r.sessionId());
      o.addProperty("requesterId", r.requesterId());
      o.addProperty("parentChannelId", r.parentChannelId());
      root.add(e.getKey(), o);
    }
    return new Gson().toJson(root);
  }

  
  static Map<String, Record> deserialize(final String json) {
    final Map<String, Record> map = new LinkedHashMap<>();
    if (json == null || json.isBlank()) {
      return map;
    }
    try {
      final JsonObject root = JsonParser.parseString(json).getAsJsonObject();
      for (final String threadId : root.keySet()) {
        final JsonObject o = root.getAsJsonObject(threadId);
        map.put(threadId, new Record(
            str(o, "sessionId"), str(o, "requesterId"), str(o, "parentChannelId")));
      }
    } catch (final RuntimeException e) {
      logger.warn("[CODING] could not parse {}: {}", FILE, e.getMessage());
    }
    return map;
  }


  private static String readFile() {
    try {
      return Files.exists(FILE) ? Files.readString(FILE, StandardCharsets.UTF_8) : null;
    } catch (final IOException e) {
      logger.warn("[CODING] could not read {}: {}", FILE, e.getMessage());
      return null;
    }
  }

  private static void save() {
    try {
      Files.createDirectories(FILE.getParent());
      Files.writeString(FILE, serialize(BY_THREAD), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.warn("[CODING] could not save {}: {}", FILE, e.getMessage());
    }
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : null;
  }
}
