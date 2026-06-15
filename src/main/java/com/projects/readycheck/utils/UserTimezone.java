package com.projects.readycheck.utils;

import java.time.ZoneId;
import java.util.Map;

public final class UserTimezone {
  private static final ZoneId EASTERN = ZoneId.of("America/New_York");
  private static final ZoneId CENTRAL = ZoneId.of("America/Chicago");
  private static final ZoneId DEFAULT_TIMEZONE = EASTERN;

  private static final Map<String, ZoneId> USER_TIMEZONES = Map.of(
      "100000000000000023", CENTRAL,      "100000000000000021", CENTRAL,      "100000000000000043", CENTRAL,      "100000000000000044", CENTRAL,      "100000000000000018", EASTERN,      "100000000000000001", EASTERN,      "100000000000000022", EASTERN  );

  private UserTimezone() {}

  public static ZoneId getTimezone(final String userId) {
    return USER_TIMEZONES.getOrDefault(userId, DEFAULT_TIMEZONE);
  }
}
