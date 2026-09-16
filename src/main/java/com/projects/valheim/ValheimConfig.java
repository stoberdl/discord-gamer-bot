package com.projects.valheim;


public final class ValheimConfig {

  
  public static final int DEFAULT_GAME_PORT = 2456;

  private ValheimConfig() {}

  
  public static String host() {
    return env("VALHEIM_HOST", "203.0.113.10");
  }

  
  public static int gamePort() {
    try {
      return Integer.parseInt(env("VALHEIM_PORT", String.valueOf(DEFAULT_GAME_PORT)));
    } catch (final NumberFormatException e) {
      return DEFAULT_GAME_PORT;
    }
  }

  
  public static String channelId() {
    return env("VALHEIM_CHANNEL_ID", "918290851430400019");
  }

  
  public static String address() {
    return host() + ":" + gamePort();
  }

  private static String env(final String key, final String fallback) {
    final String value = System.getenv(key);
    return value == null || value.isBlank() ? fallback : value.trim();
  }
}
