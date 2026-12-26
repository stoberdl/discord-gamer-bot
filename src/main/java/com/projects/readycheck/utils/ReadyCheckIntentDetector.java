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
    // "R in 1 hour 37 minutes" must be 97, not 60. Trailing chatter ("25 for either") is cut off
    // only when it starts with a word that can't be part of the time. "r in 4 days" and "r in 5 or
    // 10" used to keep the first number and ready people in 4 and 5 minutes; they are null now, so
    // the caller asks for a time it can read.
    final String rest = message.trim().substring(m.start(1));
    final Matcher chatter = TRAILING_CHATTER.matcher(rest);
    for (final String candidate : chatter.find()
        ? new String[] {rest, rest.substring(0, chatter.start())} : new String[] {rest}) {
      try {
        return (int) ReadyCheckTimeParser.parseTimeInputAsMinutes(candidate);
      } catch (final com.projects.readycheck.exceptions.InvalidTimeFormatException ignored) {
        // try without the chatter, else give up
      }
    }
    return null;
  }

  private static final Pattern TRAILING_CHATTER = Pattern.compile(
      "(?i)[\\s,.!?-]+(?:for|if|with|w|after|then|but|cuz|because|so|lol|lmao|pls|please|guys|boys"
      + "|yall|y'all|everyone|gotta|need|just|finishing|eating|brb|unless|max|tops|i|im|i'm|got|have"
      + "|my|the|lemme|let|wait|on)\\b.*$");

  /** "r!", "r !!!!", "r.", "r now", "r ready": the same as a bare "r". */
  private static final Pattern BARE_READY = Pattern.compile(
      "(?i)^r(?:\\s+(?:now|ready|rdy|up))?[\\s!.]*$");

  /**
   * Spells every "I'm ready" message as "r"; anything else comes back trimmed but unchanged.
   *
   */
  public static String normalizeReady(final String message) {
    if (message == null) {
      return null;
    }
    final String trimmed = message.trim();
    if (TIMED_READY.matcher(trimmed).matches()) {
      return trimmed.replaceFirst("[!.\\s]+$", ""); // "r at 9!!" is "r at 9"
    }
    return BARE_READY.matcher(trimmed).matches() ? "r" : trimmed;
  }

  private static final Pattern TIMED_READY = Pattern.compile("(?is)^r\\s+(?:in|at)\\s.*[!.]\\s*$");

  /** What to do with the value of "r in X" / "r at X". */
  public enum TimeKind { TIME, UNREADABLE, NOT_A_TIME }

  private static final Pattern VAGUE_TIME = Pattern.compile(
      "(?i)^(?:an?|one|two|three|five|ten|fifteen|twenty|thirty|forty|half|couple|few|bit|sec|min"
      + "|minute|hour|noon|midnight|tonight|tomorrow|later)\\b.*");

  /**
   * TIME: go ahead. UNREADABLE: meant as a time, so ask again and touch nothing (it used to start
   * a check and mark the sender ready on the spot). NOT_A_TIME: "r at what lvl do u get..." is a
   * question, so it goes to chat.
   */
  public static TimeKind classifyTime(final String timeType, final String value) {
    try {
      if ("in".equals(timeType)) {
        ReadyCheckTimeParser.parseTimeInputAsMinutes(value);
      } else {
        ReadyCheckTimeParser.parseTargetTime(value);
      }
      return TimeKind.TIME;
    } catch (final Exception e) {
      final String v = value.trim();
      final boolean startsLikeTime = Character.isDigit(v.isEmpty() ? ' ' : v.charAt(0))
          || VAGUE_TIME.matcher(v).matches();
      return startsLikeTime ? TimeKind.UNREADABLE : TimeKind.NOT_A_TIME;
    }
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

    final String lower = cleaned.toLowerCase().trim();
    if (lower.startsWith("in ")) {
      // Same strict duration reader as "r in X"; "in 4 days" throws instead of meaning 4 minutes.
      try {
        return nowInZone.plusMinutes(ReadyCheckTimeParser.parseTimeInputAsMinutes(
            lower.substring(3))).toOffsetDateTime();
      } catch (final com.projects.readycheck.exceptions.InvalidTimeFormatException e) {
        throw new IllegalArgumentException(e.getMessage(), e);
      }
    }
    final Matcher rel = RELATIVE_PATTERN.matcher(cleaned);
    if (rel.find()) {
      final long n = Long.parseLong(rel.group(1));
      final String unit = rel.group(2) == null ? "" : rel.group(2).toLowerCase();
      final ZonedDateTime target = unit.startsWith("h") ? nowInZone.plusHours(n) : nowInZone.plusMinutes(n);
      return target.toOffsetDateTime();
    }

    final LocalTime target = ReadyCheckTimeParser.parseTargetTime(cleaned, nowInZone.toLocalTime());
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
