package com.projects.readycheck.utils;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure, side-effect-free helpers for recognizing when a chat message is a
 * ready-check invocation and for resolving the time/timezone it refers to.
 *
 * <p>Detection is deliberately conservative (guards against false positives on
 * messages that merely mention a time). The actual decision to create a ready
 * check is delegated to the chat agent - this class only gates which messages
 * are worth consulting the agent about, and resolves timezone tokens the
 * deterministic {@link ReadyCheckTimeParser} can't handle.
 */
public final class ReadyCheckIntentDetector {

  private ReadyCheckIntentDetector() {}

  /**
   * US/UTC timezone abbreviations. Letter-lookarounds (not \b) so a digit-glued token like
   * "5:15cst" still matches, while a token embedded in a word ("get", "select") does not.
   */
  private static final Pattern TZ_TOKEN_PATTERN = Pattern.compile(
      "(?i)(?<![a-z])(est|edt|cst|cdt|mst|mdt|pst|pdt|et|ct|mt|pt|utc|gmt)(?![a-z])");

  private static final Pattern RELATIVE_PATTERN = Pattern.compile(
      "(?i)\\bin\\s+(\\d+)\\s*(m|min|mins|minute|minutes|hr|hrs|hour|hours)?\\b");

  /**
   * Relative-time rally phrasing anchored on a ready token. Matches a message that
   * STARTS with r/ready/rdy, an optional filler word (up/guys/all/team/...), then
   * "in N [unit]" - e.g. "R in 25", "r up in 10", "ready in 25 for either". Requiring
   * a digit immediately after "in", and anchoring "in N" right behind the ready token,
   * keeps it off chatter ("ready in a sec", "r in trouble", "r can you check in 5 min").
   */
  private static final Pattern RELATIVE_READY_PATTERN = Pattern.compile(
      "(?i)^(?:r|ready|rdy)(?:\\s+(?:up|guys|all|team|everyone|yall|y'all))?"
      + "\\s+in\\s+(\\d+)\\s*(m|min|mins|minute|minutes|hr|hrs|hour|hours)?\\b");


  /**
   * If {@code message} is a relative-time ready rally ("R in 25", "r up in 10",
   * "ready in 25 for either"), returns the offset in MINUTES (hours converted);
   * otherwise null. Lets the deterministic ready-check path fire before any model
   * call. Offsets outside 1..1440 minutes return null (matching the minute parser's
   * bounds), so an out-of-range value falls through to normal handling.
   */
  public static Integer relativeReadyMinutes(final String message) {
    if (message == null) {
      return null;
    }
    final Matcher m = RELATIVE_READY_PATTERN.matcher(message.trim());
    if (!m.find()) {
      return null;
    }
    final long n = Long.parseLong(m.group(1));
    final String unit = m.group(2) == null ? "" : m.group(2).toLowerCase();
    long minutes = unit.startsWith("h") ? n * 60 : n;
    try {
      minutes = ReadyCheckTimeParser.parseTimeInputAsMinutes(
          message.trim().substring(m.start(1)));
    } catch (final com.projects.readycheck.exceptions.InvalidTimeFormatException ignored) {
    }
    if (minutes < 1 || minutes > 1440) {
      return null;
    }
    return (int) minutes;
  }

  /** True if the text carries a standalone timezone abbreviation (est, cst, ...). */
  public static boolean hasTimezoneToken(final String text) {
    return text != null && TZ_TOKEN_PATTERN.matcher(text).find();
  }

  /**
   * Resolves a timezone token to a {@link ZoneId}. Accepts US abbreviations
   * (est/cst/mst/pst and their daylight/short forms), utc/gmt, or any valid IANA
   * id. Returns null when the token is null/blank or unrecognized.
   */
  public static ZoneId resolveTimezone(final String token) {
    if (token == null || token.isBlank()) {
      return null;
    }
    switch (token.trim().toLowerCase()) {
      case "est": case "edt": case "et": return ZoneId.of("America/New_York");
      case "cst": case "cdt": case "ct": return ZoneId.of("America/Chicago");
      case "mst": case "mdt": case "mt": return ZoneId.of("America/Denver");
      case "pst": case "pdt": case "pt": return ZoneId.of("America/Los_Angeles");
      case "utc": case "gmt": return ZoneId.of("UTC");
      default:
        try {
          return ZoneId.of(token.trim());
        } catch (final Exception e) {
          return null;
        }
    }
  }

  /** Extracts the first timezone token from the text, or returns {@code fallback}. */
  public static ZoneId timezoneFrom(final String text, final ZoneId fallback) {
    if (text != null) {
      final Matcher mm = TZ_TOKEN_PATTERN.matcher(text);
      if (mm.find()) {
        final ZoneId z = resolveTimezone(mm.group(1));
        if (z != null) {
          return z;
        }
      }
    }
    return fallback;
  }

  /** Removes any timezone abbreviation from a time string (e.g. "5:15cst" -> "5:15"). */
  public static String stripTimezoneToken(final String timeText) {
    if (timeText == null) {
      return null;
    }
    return TZ_TOKEN_PATTERN.matcher(timeText).replaceAll("").trim();
  }

  /**
   * Resolves a natural time string to the next {@link OffsetDateTime} it refers to,
   * in the given zone, relative to {@code now}. Handles relative "in N min/hours"
   * and absolute clock times (delegating to {@link ReadyCheckTimeParser}); a clock
   * time already past today rolls to tomorrow.
   */
  public static OffsetDateTime nextOccurrence(final String timeText, final ZoneId zone,
      final ZonedDateTime now) {
    final String cleaned = stripTimezoneToken(timeText);
    final ZonedDateTime nowInZone = now.withZoneSameInstant(zone);

    final Matcher rel = RELATIVE_PATTERN.matcher(cleaned);
    if (rel.find()) {
      final long n = Long.parseLong(rel.group(1));
      final String unit = rel.group(2) == null ? "" : rel.group(2).toLowerCase();
      final ZonedDateTime target = unit.startsWith("h") ? nowInZone.plusHours(n) : nowInZone.plusMinutes(n);
      return target.toOffsetDateTime();
    }

    final LocalTime target = ReadyCheckTimeParser.parseTargetTime(cleaned, zone);
    ZonedDateTime candidate = nowInZone.with(target);
    if (!candidate.isAfter(nowInZone)) {
      candidate = candidate.plusDays(1);
    }
    return candidate.toOffsetDateTime();
  }

  /**
   * Builds the instruction handed to the chat agent when a candidate ready-check
   * message is routed to it. Tells the agent to fire only on clear intent and to
   * confirm (not guess) when the time or timezone is ambiguous.
   */
  public static String detectionDirective(final String message, final ZoneId requesterZone) {
    final String zone = requesterZone != null ? requesterZone.getId() : "America/New_York";
    return "[ready-check detection] The message below was posted in a gaming channel and might be a "
        + "ready-check call - rallying people to get ready to play at a time. The person speaking is in "
        + zone + ". If it is CLEARLY a ready check, emit a set_ready_check CMD, parsing the time to "
        + "ISO 8601 with the correct timezone. If it is plausibly a ready check but the time or intent "
        + "is ambiguous, ask ONE short confirmation with %%ASK instead of guessing. If it is not a "
        + "ready check, just reply normally in your voice.\nMessage: \"" + message + "\"";
  }
}
