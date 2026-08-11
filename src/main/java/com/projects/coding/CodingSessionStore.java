package com.projects.coding;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class CodingSessionStore {

  private static final Logger logger = LoggerFactory.getLogger(CodingSessionStore.class);
  private static final Path FILE = Paths.get(AppPaths.PROJECT_DIR, "logs/coding_sessions.json");

  
  public record Record(String sessionId, String requesterId, String parentChannelId,
      List<String> requirements, String approach, List<String> unmet, int attempts,
      boolean pendingVerify) {
    
    public Record(final String sessionId, final String requesterId, final String parentChannelId) {
      this(sessionId, requesterId, parentChannelId, List.of(), null, List.of(), 0, false);
    }
  }

  private static final Map<String, Record> BY_THREAD = deserialize(readFile());

  private CodingSessionStore() {}

  
  public static synchronized void put(final String threadId, final String sessionId,
      final String requesterId, final String parentChannelId) {
    if (threadId == null || sessionId == null || sessionId.isBlank()) {
      return;
    }
    final Record old = BY_THREAD.get(threadId);
    BY_THREAD.put(threadId, old == null
        ? new Record(sessionId, requesterId, parentChannelId)
        : new Record(sessionId, requesterId, parentChannelId,
            old.requirements(), old.approach(), old.unmet(), old.attempts(), old.pendingVerify()));
    save();
  }

  
  public static synchronized void putPlan(final String threadId,
      final List<String> requirements, final String approach) {
    final Record old = BY_THREAD.get(threadId);
    if (threadId == null || old == null) {
      return;
    }
    BY_THREAD.put(threadId, new Record(old.sessionId(), old.requesterId(), old.parentChannelId(),
        List.copyOf(requirements), approach, old.unmet(), old.attempts(), old.pendingVerify()));
    save();
  }

  
  public static synchronized void markRebuild(final String threadId, final List<String> unmet) {
    final Record old = BY_THREAD.get(threadId);
    if (threadId == null || old == null) {
      return;
    }
    BY_THREAD.put(threadId, new Record(old.sessionId(), old.requesterId(), old.parentChannelId(),
        old.requirements(), old.approach(), List.copyOf(unmet), old.attempts(), true));
    save();
  }

  
  public static synchronized void recordResumeAttempt(final String threadId) {
    final Record old = BY_THREAD.get(threadId);
    if (threadId == null || old == null) {
      return;
    }
    BY_THREAD.put(threadId, new Record(old.sessionId(), old.requesterId(), old.parentChannelId(),
        old.requirements(), old.approach(), old.unmet(), old.attempts() + 1, false));
    save();
  }

  
  public static synchronized void clearVerify(final String threadId) {
    final Record old = BY_THREAD.get(threadId);
    if (threadId == null || old == null || (!old.pendingVerify() && old.unmet().isEmpty())) {
      return;
    }
    BY_THREAD.put(threadId, new Record(old.sessionId(), old.requesterId(), old.parentChannelId(),
        old.requirements(), old.approach(), List.of(), old.attempts(), false));
    save();
  }

  
  public static synchronized Record get(final String threadId) {
    return threadId == null ? null : BY_THREAD.get(threadId);
  }

  
  public static synchronized Map<String, Record> pendingVerify() {
    final Map<String, Record> out = new LinkedHashMap<>();
    for (final Map.Entry<String, Record> e : BY_THREAD.entrySet()) {
      if (e.getValue().pendingVerify()) {
        out.put(e.getKey(), e.getValue());
      }
    }
    return out;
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
      if (!r.requirements().isEmpty()) {
        o.add("requirements", toArray(r.requirements()));
      }
      if (r.approach() != null && !r.approach().isBlank()) {
        o.addProperty("approach", r.approach());
      }
      if (!r.unmet().isEmpty()) {
        o.add("unmet", toArray(r.unmet()));
      }
      if (r.attempts() > 0) {
        o.addProperty("attempts", r.attempts());
      }
      if (r.pendingVerify()) {
        o.addProperty("pendingVerify", true);
      }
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
            str(o, "sessionId"), str(o, "requesterId"), str(o, "parentChannelId"),
            strList(o, "requirements"), str(o, "approach"), strList(o, "unmet"),
            o.has("attempts") && !o.get("attempts").isJsonNull() ? o.get("attempts").getAsInt() : 0,
            o.has("pendingVerify") && !o.get("pendingVerify").isJsonNull()
                && o.get("pendingVerify").getAsBoolean()));
      }
    } catch (final RuntimeException e) {
      logger.warn("[CODING] could not parse {}: {}", FILE, e.getMessage());
    }
    return map;
  }

  private static JsonArray toArray(final List<String> list) {
    final JsonArray arr = new JsonArray();
    for (final String s : list) {
      arr.add(s);
    }
    return arr;
  }

  private static List<String> strList(final JsonObject o, final String key) {
    final List<String> out = new ArrayList<>();
    if (o.has(key) && o.get(key).isJsonArray()) {
      for (final var el : o.getAsJsonArray(key)) {
        if (!el.isJsonNull()) {
          out.add(el.getAsString());
        }
      }
    }
    return out;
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
