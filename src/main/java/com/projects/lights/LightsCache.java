package com.projects.lights;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LightsCache {
  private static final Logger logger = LoggerFactory.getLogger(LightsCache.class);

  private static final long MANIFEST_TTL_MS = 6 * 60 * 60 * 1000L;
  private static final long SCENES_TTL_MS = 24 * 60 * 60 * 1000L;

  private static volatile Snapshot manifest;
  private static volatile long manifestAt;

  private LightsCache() {}

  
  public record SceneRef(String deviceId, String deviceName, String sceneName, String sceneId,
      boolean diy) {}

  
  public record Device(String id, String name, String sku, List<String> transports, int sceneCount) {}

  private record Snapshot(List<Device> devices) {}

  
  public static List<Device> devices() {
    final Snapshot snap = manifest;
    if (snap != null && System.currentTimeMillis() - manifestAt < MANIFEST_TTL_MS) {
      return snap.devices();
    }
    return refreshManifest();
  }

  public static synchronized List<Device> refreshManifest() {
    final LightdClient.Result r = LightdClient.get("/manifest");
    if (!r.ok()) {
      logger.warn("[LIGHTS] manifest refresh failed status={}", r.status());
      return manifest != null ? manifest.devices() : List.of();
    }
    final List<Device> out = new ArrayList<>();
    final JsonArray arr = r.obj().has("devices") ? r.obj().getAsJsonArray("devices") : new JsonArray();
    for (final JsonElement el : arr) {
      final JsonObject d = el.getAsJsonObject();
      if (d.has("virtual") && d.get("virtual").getAsBoolean()) {
        continue;
      }
      final List<String> transports = new ArrayList<>();
      if (d.has("transports")) {
        d.getAsJsonArray("transports").forEach(t -> transports.add(t.getAsString()));
      }
      out.add(new Device(
          str(d, "id"), str(d, "name"), str(d, "sku"),
          List.copyOf(transports),
          d.has("scene_count") ? d.get("scene_count").getAsInt() : 0));
    }
    manifest = new Snapshot(List.copyOf(out));
    manifestAt = System.currentTimeMillis();
    logger.info("[LIGHTS] manifest cached: {} real devices", out.size());
    return manifest.devices();
  }

  
  static String sceneKey(final String rawName) {
    if (rawName == null) {
      return "";
    }
    return rawName
        .replace('\u00A0', ' ')        .replaceAll("\\s+", " ")
        .trim()
        .toLowerCase(Locale.ROOT);
  }

  
  static List<SceneRef> parseScenes(final String deviceId, final String deviceName,
      final JsonElement body) {
    final List<SceneRef> out = new ArrayList<>();
    if (body == null || !body.isJsonObject()) {
      return out;
    }
    final JsonObject o = body.getAsJsonObject();
    collect(out, deviceId, deviceName, o.getAsJsonArray("scenes"), false);
    collect(out, deviceId, deviceName, o.getAsJsonArray("diy"), true);
    return out;
  }

  private static void collect(final List<SceneRef> out, final String deviceId, final String deviceName,
      final JsonArray arr, final boolean diy) {
    if (arr == null) {
      return;
    }
    for (final JsonElement el : arr) {
      if (!el.isJsonObject()) {
        continue;
      }
      final JsonObject s = el.getAsJsonObject();
      out.add(new SceneRef(deviceId, deviceName, str(s, "name"),
          s.has("id") ? s.get("id").getAsString() : str(s, "paramId"), diy));
    }
  }

  private static String str(final JsonObject o, final String key) {
    return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
  }
}
