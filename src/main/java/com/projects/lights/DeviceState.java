package com.projects.lights;

import com.google.gson.JsonObject;


public record DeviceState(
    String name,
    String transport,
    Online online,
    boolean on,
    Integer brightnessPct,
    int rgb,
    int kelvin) {

  
  public enum Online { ONLINE, OFFLINE, UNKNOWN }

  public boolean hasRgb() {
    return rgb > 0;
  }

  public boolean hasKelvin() {
    return kelvin > 0;
  }

  
  public String hexColor() {
    return hasRgb() ? String.format("%06X", rgb & 0xFFFFFF) : null;
  }

  
  public static DeviceState from(final JsonObject body) {
    final String name = str(body, "device", "?");
    final String transport = str(body, "transport", "?");
    final JsonObject s = body.has("state") && body.get("state").isJsonObject()
        ? body.getAsJsonObject("state") : new JsonObject();

    if ("ble".equalsIgnoreCase(transport) || s.has("power") || s.has("brightness_pct")) {
      final boolean on = s.has("power") && s.get("power").getAsBoolean();
      final Integer pct = s.has("brightness_pct") && !s.get("brightness_pct").isJsonNull()
          ? asInt(s, "brightness_pct") : null;
      final int kelvin = asInt(s, "kelvin");
      return new DeviceState(name, transport.isBlank() ? "ble" : transport,
          Online.UNKNOWN, on, pct, 0, kelvin);
    }

    final Online online = s.has("online")
        ? (s.get("online").getAsBoolean() ? Online.ONLINE : Online.OFFLINE)
        : Online.UNKNOWN;
    final boolean on = asInt(s, "powerSwitch") == 1;
    final Integer pct = s.has("brightness") && !s.get("brightness").isJsonNull()
        ? asInt(s, "brightness") : null;
    final int rgb = asInt(s, "colorRgb");
    final int kelvin = asInt(s, "colorTemperatureK");
    return new DeviceState(name, transport, online, on, pct, rgb, kelvin);
  }

  private static int asInt(final JsonObject o, final String key) {
    try {
      return o.has(key) && !o.get(key).isJsonNull() && o.get(key).getAsJsonPrimitive().isNumber()
          ? o.get(key).getAsInt() : 0;
    } catch (final RuntimeException e) {
      return 0;
    }
  }

  private static String str(final JsonObject o, final String key, final String dflt) {
    return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : dflt;
  }
}
