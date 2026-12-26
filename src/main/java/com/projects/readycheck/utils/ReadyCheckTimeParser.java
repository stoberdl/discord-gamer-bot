package com.projects.readycheck.utils;

import com.projects.readycheck.exceptions.InvalidTimeFormatException;
import java.time.LocalTime;
import java.time.ZoneId;

public final class ReadyCheckTimeParser {
  private static final ZoneId SYSTEM_TIMEZONE = ZoneId.systemDefault();

  private ReadyCheckTimeParser() {}

  private static final java.util.regex.Pattern DURATION_PART = java.util.regex.Pattern.compile(
      "(\\d++(?:\\.\\d++)?|\\.\\d++)\\s*(hours|hour|hrs|hr|h|minutes|minute|mins|min|m)?(?![a-z])");

  public static long parseTimeInputAsMinutes(final String timeInput) throws InvalidTimeFormatException {
    String input = timeInput.trim().toLowerCase();

    final java.util.regex.Matcher clock = java.util.regex.Pattern
        .compile("(\\d{1,2}):(\\d{2})").matcher(input);
    if (clock.matches()) {
      input = clock.group(1) + "h " + clock.group(2) + "m";
    }
    input = input
        .replaceAll("\\bhalf\\s+(an?\\s+)?(hour|hr)\\b", "30 min")
        .replaceAll("\\ban?\\s+(?=(hour|hr|min|minute)\\b)", "1 ")
        .replaceAll("\\band\\b|[,+&]", " ")
        .replaceAll("[!.?\\s]+$", "")
        .replaceAll("(?<=[\\da-z])\\s*ish$", "")
        .trim();

    final java.util.regex.Matcher m = DURATION_PART.matcher(input);
    long total = 0;
    int end = 0;
    boolean any = false;
    boolean hoursSeen = false;
    boolean minutesSeen = false;
    while (m.find()) {
      if (!input.substring(end, m.start()).isBlank()) {
        throw badDuration();
      }
      final double n = Double.parseDouble(m.group(1));
      final boolean hours = m.group(2) != null && m.group(2).startsWith("h");
      if (minutesSeen || (hours && hoursSeen) || (m.group(2) == null && m.group(1).contains("."))) {
        throw badDuration();
      }
      hoursSeen |= hours;
      minutesSeen |= !hours;
      total += Math.round(hours ? n * 60 : n);
      end = m.end();
      any = true;
    }
    if (!any || !input.substring(end).isBlank()) {
      throw badDuration();
    }
    if (total < 1 || total > 1440) {
      throw new InvalidTimeFormatException("Minutes must be between 1 and 1440");
    }
    return total;
  }

  private static InvalidTimeFormatException badDuration() {
    return new InvalidTimeFormatException(
        "For 'r in X', use a duration like '30', '1h37m' or 'an hour 37 minutes'");
  }

  public static LocalTime parseTargetTime(final String timeInput) {
    return parseTargetTime(timeInput, SYSTEM_TIMEZONE);
  }

  public static LocalTime parseTargetTime(final String timeInput, final ZoneId timezone) {
    return parseTargetTime(timeInput, LocalTime.now(timezone));
  }

  /** "9", "930pm", "9 tonight", "9ish", "noon", "17:30"... Throws on anything it can't read. */
  static LocalTime parseTargetTime(final String timeInput, final LocalTime now) {
    String input = timeInput.trim().toLowerCase()
        .replaceAll("[!.?\\s]+$", "")
        .replaceFirst("^(?:around|about|like)\\s+", "");
    final boolean tonight = input.matches(".*\\d.*\\btonight$");
    input = input.replaceFirst("\\s*\\btonight$", "").replaceFirst("(?<=\\d)\\s*ish$", "").trim();

    if (input.equals("noon")) {
      return LocalTime.NOON;
    }
    if (input.equals("midnight")) {
      return LocalTime.MIDNIGHT;
    }
    final java.util.regex.Matcher ampm = AM_PM.matcher(input);
    if (ampm.matches()) {
      final int hour = Integer.parseInt(ampm.group(1));
      final int minute = ampm.group(2) == null ? 0 : Integer.parseInt(ampm.group(2));
      validateHour(hour);
      validateMinutes(minute);
      return LocalTime.of(hour % 12 + (ampm.group(3).equals("p") ? 12 : 0), minute);
    }
    final LocalTime time = parseWithoutAmPm(input, now);
    if (!tonight) {
      return time;
    }
    // "9 tonight" is 9 PM and "1 tonight" is 1 AM, whatever time it is now.
    final int h = time.getHour() % 12;
    return time.withHour(h >= 5 ? h + 12 : h);
  }

  private static final java.util.regex.Pattern AM_PM = java.util.regex.Pattern.compile(
      "(\\d{1,2}?)(?::?(\\d{2}))?\\s*([ap])\\.?(?:m\\.?)?");

  private static LocalTime parseWithoutAmPm(final String input, final LocalTime now) {

    if (input.contains(":") && is24HourFormat(input)) {
      return parse24HourFormat(input);
    }

    if (input.contains(":")) {
      return parseTimeWithColon(input, now);
    }

    if (input.matches("\\d{3,4}")) {
      return parseCompactTime(input, now);
    }

    return parseWithSmartDetection(input, now);
  }

  private static LocalTime parseTimeWithColon(final String input, final LocalTime now) {
    return parseTimeComponents(input, now);
  }

  private static LocalTime parseTimeComponents(final String input, final LocalTime now) {
    final String[] parts = input.split(":");
    if (parts.length != 2) {
      throw new IllegalArgumentException("Invalid time format");
    }

    try {
      final int hour = Integer.parseInt(parts[0]);
      final int minute = Integer.parseInt(parts[1]);

      validateMinutes(minute);
      validateHour(hour);

      return smartAmPmDetection(hour, minute, now);
    } catch (final NumberFormatException e) {
      throw new IllegalArgumentException("Invalid time format");
    }
  }

  private static void validateMinutes(final int minute) {
    if (minute < 0 || minute > 59) {
      throw new IllegalArgumentException("Invalid minutes");
    }
  }

  private static void validateHour(final int hour) {
    if (hour < 1 || hour > 12) {
      throw new IllegalArgumentException("Hour must be between 1 and 12 for ambiguous format");
    }
  }

  private static LocalTime parseCompactTime(final String input, final LocalTime now) {
    try {
      return switch (input.length()) {
        case 3 -> parseThreeDigitTime(input, now);
        case 4 -> parseFourDigitTime(input, now);
        default -> throw new IllegalArgumentException("Invalid time format");
      };
    } catch (final NumberFormatException e) {
      throw new IllegalArgumentException("Invalid time format");
    }
  }

  private static LocalTime parseThreeDigitTime(final String input, final LocalTime now) {
    final int hour = Integer.parseInt(input.substring(0, 1));
    final int minute = Integer.parseInt(input.substring(1, 3));

    validateMinutes(minute);

    if (hour >= 1 && hour <= 9) {
      return smartAmPmDetection(hour, minute, now);
    }
    throw new IllegalArgumentException("Invalid hour in time format");
  }

  private static LocalTime parseFourDigitTime(final String input, final LocalTime now) {
    final int hour = Integer.parseInt(input.substring(0, 2));
    final int minute = Integer.parseInt(input.substring(2, 4));

    validateMinutes(minute);

    if (hour == 0 || (hour >= 13 && hour <= 23)) {
      return LocalTime.of(hour, minute);
    }
    if (hour >= 1 && hour <= 12) {
      return smartAmPmDetection(hour, minute, now);
    }
    throw new IllegalArgumentException("Invalid hour in time format");
  }

  private static boolean is24HourFormat(final String input) {
    final String[] parts = input.split(":");
    if (parts.length >= 1) {
      try {
        final int hour = Integer.parseInt(parts[0]);
        return hour >= 13 || hour == 0;
      } catch (final NumberFormatException e) {
        return false;
      }
    }
    return false;
  }

  private static LocalTime parse24HourFormat(final String input) {
    final String[] parts = input.split(":");
    if (parts.length == 2) {
      final int hour = Integer.parseInt(parts[0]);
      final int minute = Integer.parseInt(parts[1]);

      if (hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59) {
        return LocalTime.of(hour, minute);
      }
    }
    throw new IllegalArgumentException("Invalid 24-hour format");
  }

  private static LocalTime parseWithSmartDetection(final String input, final LocalTime now) {
    final int hour = Integer.parseInt(input);

    if (hour < 1 || hour > 12) {
      throw new IllegalArgumentException("Hour must be between 1 and 12 for ambiguous format");
    }

    return smartAmPmDetection(hour, 0, now);
  }

  /**
   * No am/pm given: whichever of the two comes up next. The old rules sent "r at 1" typed at
   * 22:30 to 1 PM the next day and "r at 12:30" typed at 23:50 to 12:30 PM.
   */
  private static LocalTime smartAmPmDetection(
      final int hour, final int minute, final LocalTime now) {
    final LocalTime am = LocalTime.of(hour % 12, minute);
    final LocalTime pm = am.plusHours(12);
    return secondsUntil(now, am) <= secondsUntil(now, pm) ? am : pm;
  }

  /** Seconds from {@code now} to the next {@code time}; a time equal to now is tomorrow's. */
  private static int secondsUntil(final LocalTime now, final LocalTime time) {
    return Math.floorMod(time.toSecondOfDay() - now.toSecondOfDay() - 1, 24 * 60 * 60);
  }
}
