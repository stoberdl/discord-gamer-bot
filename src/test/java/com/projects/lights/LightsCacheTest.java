package com.projects.lights;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LightsCacheTest {

  @Test
  @DisplayName("[text kept private]")
  void nbspNormalizes() {
    final String withNbsp = "Green Reign";
    final String withSpace = "Green Reign";
    assertFalse(withNbsp.equals(withSpace), "guard: the raw strings really do differ");
    assertEquals(LightsCache.sceneKey(withNbsp), LightsCache.sceneKey(withSpace));
    assertEquals("green reign", LightsCache.sceneKey(withNbsp));
  }

  @Test
  @DisplayName("scene key is case- and whitespace-insensitive but null-safe")
  void keyNormalization() {
    assertEquals("sunset glow", LightsCache.sceneKey("  Sunset   Glow "));
    assertEquals("", LightsCache.sceneKey(null));
    assertEquals("", LightsCache.sceneKey("   "));
  }

  @Test
  @DisplayName("duplicate DIY names across devices stay distinct by (deviceId, sceneId) pair")
  void duplicateDiyNamesAreDistinct() {
    final var a = JsonParser.parseString(
        "{\"scenes\":[],\"diy\":[{\"name\":\"Party\",\"id\":\"111\"}]}");
    final var b = JsonParser.parseString(
        "{\"scenes\":[],\"diy\":[{\"name\":\"Party\",\"id\":\"222\"}]}");
    final List<LightsCache.SceneRef> refs = new java.util.ArrayList<>();
    refs.addAll(LightsCache.parseScenes("devA", "Table Lamp", a));
    refs.addAll(LightsCache.parseScenes("devB", "Floor Lamp", b));

    assertEquals(2, refs.size());
    assertEquals(LightsCache.sceneKey(refs.get(0).sceneName()),
        LightsCache.sceneKey(refs.get(1).sceneName()), "same name...");
    assertFalse(refs.get(0).sceneId().equals(refs.get(1).sceneId()), "...different id");
    assertTrue(refs.stream().allMatch(LightsCache.SceneRef::diy));
  }

  @Test
  @DisplayName("built-in vs DIY scenes are flagged correctly")
  void diyFlagging() {
    final var body = JsonParser.parseString(
        "{\"scenes\":[{\"name\":\"Aurora\",\"id\":\"1\"}],\"diy\":[{\"name\":\"Mine\",\"id\":\"2\"}]}");
    final var refs = LightsCache.parseScenes("d", "Bookcase light", body);
    assertEquals(2, refs.size());
    assertFalse(refs.get(0).diy());
    assertTrue(refs.get(1).diy());
  }


  @Test
  @DisplayName("cloud device: online, colorRgb read; kelvin ignored when 0")
  void cloudRgbState() {
    final JsonObject body = obj(
        "{\"device\":\"Bookcase light\",\"transport\":\"cloud\",\"state\":"
        + "{\"online\":true,\"powerSwitch\":1,\"brightness\":100,\"colorRgb\":16757608,"
        + "\"colorTemperatureK\":0,\"lightScene\":\"\"}}");
    final DeviceState s = DeviceState.from(body);
    assertEquals(DeviceState.Online.ONLINE, s.online());
    assertTrue(s.on());
    assertEquals(100, s.brightnessPct());
    assertTrue(s.hasRgb());
    assertFalse(s.hasKelvin());
    assertEquals("FFB368", s.hexColor());
  }

  @Test
  @DisplayName("cloud device: kelvin read when set, rgb 0 means no rgb")
  void cloudKelvinState() {
    final JsonObject body = obj(
        "{\"device\":\"Floor Lamp\",\"transport\":\"cloud\",\"state\":"
        + "{\"online\":true,\"powerSwitch\":1,\"brightness\":95,\"colorRgb\":0,"
        + "\"colorTemperatureK\":4000}}");
    final DeviceState s = DeviceState.from(body);
    assertFalse(s.hasRgb());
    assertNull(s.hexColor());
    assertTrue(s.hasKelvin());
    assertEquals(4000, s.kelvin());
  }

  @Test
  @DisplayName("BLE device: different schema, no online key means UNKNOWN not OFFLINE")
  void bleState() {
    final JsonObject body = obj(
        "{\"device\":\"Table Light\",\"transport\":\"ble\",\"state\":"
        + "{\"power\":true,\"brightness_pct\":95,\"color_mode\":10,\"kelvin\":4000}}");
    final DeviceState s = DeviceState.from(body);
    assertEquals(DeviceState.Online.UNKNOWN, s.online(),
        "BLE has no online field - must not render as offline");
    assertTrue(s.on());
    assertEquals(95, s.brightnessPct());
    assertTrue(s.hasKelvin());
    assertFalse(s.hasRgb());
  }

  @Test
  @DisplayName("offline cloud device reads OFFLINE")
  void offlineCloud() {
    final JsonObject body = obj(
        "{\"device\":\"Bathroom light 1\",\"transport\":\"cloud\",\"state\":"
        + "{\"online\":false,\"powerSwitch\":0}}");
    final DeviceState s = DeviceState.from(body);
    assertEquals(DeviceState.Online.OFFLINE, s.online());
    assertFalse(s.on());
    assertNull(s.brightnessPct());
  }

  @Test
  @DisplayName("path segment encoding uses %20 not + for spaces (lightd 404s on +)")
  void pathSegmentEncoding() {
    assertEquals("Table%20Lamp", LightdClient.seg("Table Lamp"));
    assertEquals("Bathroom%20light%201", LightdClient.seg("Bathroom light 1"));
    assertFalse(LightdClient.seg("Table Lamp").contains("+"), "space must never encode to +");
  }

  private static JsonObject obj(final String json) {
    return JsonParser.parseString(json).getAsJsonObject();
  }
}
