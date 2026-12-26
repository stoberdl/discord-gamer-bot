package com.projects.readycheck.utils;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReadyCheckIntentDetectorTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
  private static final ZoneId EASTERN = ZoneId.of("America/New_York");


  @Test
  @DisplayName("Resolves US timezone abbreviations and IANA ids")
  void resolvesTimezones() {
    assertEquals(CHICAGO, ReadyCheckIntentDetector.resolveTimezone("cst"));
    assertEquals(CHICAGO, ReadyCheckIntentDetector.resolveTimezone("CDT"));
    assertEquals(CHICAGO, ReadyCheckIntentDetector.resolveTimezone("ct"));
    assertEquals(EASTERN, ReadyCheckIntentDetector.resolveTimezone("est"));
    assertEquals(ZoneId.of("America/Los_Angeles"), ReadyCheckIntentDetector.resolveTimezone("pst"));
    assertEquals(ZoneId.of("America/Denver"), ReadyCheckIntentDetector.resolveTimezone("mst"));
    assertEquals(ZoneId.of("UTC"), ReadyCheckIntentDetector.resolveTimezone("utc"));
    assertEquals(CHICAGO, ReadyCheckIntentDetector.resolveTimezone("America/Chicago"));
  }

  @Test
  @DisplayName("Returns null for unknown/blank timezone tokens")
  void unknownTimezoneIsNull() {
    assertNull(ReadyCheckIntentDetector.resolveTimezone("xyz"));
    assertNull(ReadyCheckIntentDetector.resolveTimezone(""));
    assertNull(ReadyCheckIntentDetector.resolveTimezone(null));
  }

  @Test
  @DisplayName("Detects and extracts timezone tokens; falls back when absent")
  void timezoneTokenHelpers() {
    assertTrue(ReadyCheckIntentDetector.hasTimezoneToken("5:15cst"));
    assertTrue(ReadyCheckIntentDetector.hasTimezoneToken("9pm est"));
    assertFalse(ReadyCheckIntentDetector.hasTimezoneToken("5:15"));

    assertEquals(CHICAGO, ReadyCheckIntentDetector.timezoneFrom("9pm cst", EASTERN));
    assertEquals(EASTERN, ReadyCheckIntentDetector.timezoneFrom("9pm", EASTERN));
  }

  // ---------- Time resolution across timezones ----------

  @Test
  @DisplayName("Resolves relative 'in N' times deterministically")
  void resolvesRelativeTimes() {
    final ZonedDateTime now = ZonedDateTime.of(2026, 8, 3, 20, 0, 0, 0, CHICAGO);
    assertEquals(now.plusMinutes(10).toOffsetDateTime(),
        ReadyCheckIntentDetector.nextOccurrence("in 10 min", CHICAGO, now));
    assertEquals(now.plusMinutes(15).toOffsetDateTime(),
        ReadyCheckIntentDetector.nextOccurrence("in 15", CHICAGO, now));
    assertEquals(now.plusHours(2).toOffsetDateTime(),
        ReadyCheckIntentDetector.nextOccurrence("in 2 hours", CHICAGO, now));
  }

  @Test
  @DisplayName("Absolute clock time carries the target zone's offset")
  void absoluteTimeUsesZoneOffset() {
    final ZonedDateTime now = ZonedDateTime.of(2026, 8, 3, 12, 0, 0, 0, CHICAGO);
    final OffsetDateTime cst = ReadyCheckIntentDetector.nextOccurrence("9pm", CHICAGO, now);
    final OffsetDateTime est = ReadyCheckIntentDetector.nextOccurrence("9pm", EASTERN, now);
    assertEquals(21, cst.getHour());
    assertEquals(21, est.getHour());
    // Same wall-clock hour in different zones must produce different UTC instants.
    assertNotEquals(cst.toInstant(), est.toInstant());
  }

  // ---------- Regression: the documented "R at 5:15cst" mis-fire ----------

  /**
   * Historical incorrect logic: a message like "R at 5:15cst" was handed straight to the
   * deterministic {@link ReadyCheckTimeParser}, which choked on the trailing "cst" timezone
   * token (throwing on Integer.parseInt("15cst")) - so the bot either errored or mis-fired a
   * ready check without ever resolving the timezone or confirming intent.
   *
   * <p>Correct logic: the timezone token is detected (so production routes the message to the
   * AI instead of the naive parser), and once stripped the remaining "5:15" parses cleanly in
   * the resolved zone.
   */
  @Test
  @DisplayName("Regression: 'R at 5:15cst' - tz token is handled, not choked on")
  void regressionReadyAtWithTimezone() {
    final String timeValue = "5:15cst";

    // The OLD path fed "5:15cst" straight to the parser and blew up on the "cst" suffix.
    assertThrows(IllegalArgumentException.class,
        () -> ReadyCheckTimeParser.parseTargetTime(timeValue, CHICAGO),
        "old behavior: raw tz-suffixed time was unparseable");

    // The NEW path detects the timezone (so it is routed to the AI, never blindly fired)...
    assertTrue(ReadyCheckIntentDetector.hasTimezoneToken(timeValue));
    assertEquals(CHICAGO, ReadyCheckIntentDetector.timezoneFrom(timeValue, EASTERN));

    // ...and once the token is stripped the remaining clock time parses cleanly.
    final LocalTime parsed =
        ReadyCheckTimeParser.parseTargetTime(ReadyCheckIntentDetector.stripTimezoneToken(timeValue), CHICAGO);
    assertEquals(15, parsed.getMinute());
    assertTrue(parsed.getHour() == 5 || parsed.getHour() == 17,
        "5:15 resolves to 05:15 or 17:15 depending on smart am/pm detection");
  }

  // ---------- Relative-time rally detection (heavy regex, no model call) ----------

  @Test
  @DisplayName("Catches relative-time ready rallies and returns the offset in minutes")
  void relativeReadyRallies() {
    // The exact message that failed in production: matched the strict pattern but the
    // trailing "for either" made the minute parser choke, so nothing fired.
    assertEquals(25, ReadyCheckIntentDetector.relativeReadyMinutes("R in 25 for either"));
    assertEquals(10, ReadyCheckIntentDetector.relativeReadyMinutes("r up in 10"));
    assertEquals(25, ReadyCheckIntentDetector.relativeReadyMinutes("ready in 25 for either"));
    // Bare forms and explicit units still resolve.
    assertEquals(25, ReadyCheckIntentDetector.relativeReadyMinutes("R in 25"));
    assertEquals(5, ReadyCheckIntentDetector.relativeReadyMinutes("r in 5 min"));
    assertEquals(97, ReadyCheckIntentDetector.relativeReadyMinutes("R in 1 hour 37 minutes"));
    assertEquals(120, ReadyCheckIntentDetector.relativeReadyMinutes("r in 2 hours"));
    assertEquals(15, ReadyCheckIntentDetector.relativeReadyMinutes("rdy in 15 for apex"));
  }

  @Test
  @DisplayName("Ignores non-rally phrasing and out-of-range offsets")
  void relativeReadyNonMatches() {
    // No digit after "in" - just chatter, not a rally.
    assertNull(ReadyCheckIntentDetector.relativeReadyMinutes("ready in a sec"));
    assertNull(ReadyCheckIntentDetector.relativeReadyMinutes("r in trouble"));
    // Doesn't start with a ready token, or "in N" isn't right behind it.
    assertNull(ReadyCheckIntentDetector.relativeReadyMinutes("really in 5 minutes im gone"));
    assertNull(ReadyCheckIntentDetector.relativeReadyMinutes("r can you check in 5 minutes"));
    assertNull(ReadyCheckIntentDetector.relativeReadyMinutes("the game ends in 10"));
    // Offsets outside 1..1440 minutes fall through to normal handling.
    assertNull(ReadyCheckIntentDetector.relativeReadyMinutes("r in 0"));
    assertNull(ReadyCheckIntentDetector.relativeReadyMinutes("r in 5000"));
    assertNull(ReadyCheckIntentDetector.relativeReadyMinutes(null));
  }

  @Test
  @DisplayName("Regression: a bare time mention carries no ready-check trigger")
  void regressionUnrelatedTimeMention() {
    // Merely stating a time is not a ready check, and there is no longer any
    // code path by which one could become one: R only acts when addressed.
    // What the detector still owes us is the timezone handling, and only that.
    assertFalse(ReadyCheckIntentDetector.hasTimezoneToken("the game ended at 5:15pm"));
    assertFalse(ReadyCheckIntentDetector.hasTimezoneToken("my alarm is set for 6am"));
  }

  /** Everything here made the bot ready someone at the wrong moment, or ignore them. */
  @Test
  void relativeReadyNeverKeepsHalfATime() {
    for (final String t : new String[] {"r in 4 days", "r in 2 weeks", "r in 3 games", "r in 5 or 10",
        "r in 30s", "r in 5-10"}) {
      assertNull(ReadyCheckIntentDetector.relativeReadyMinutes(t), t);
    }
    assertEquals(90, ReadyCheckIntentDetector.relativeReadyMinutes("r in 1.5 hours"));
    assertEquals(10, ReadyCheckIntentDetector.relativeReadyMinutes("r in 10!"));
    assertEquals(20, ReadyCheckIntentDetector.relativeReadyMinutes("r in 20 min gotta eat"));
    assertEquals(20, ReadyCheckIntentDetector.relativeReadyMinutes("r in 20, finishing a game"));
  }

  @Test
  void shoutedReadyIsReady() {
    for (final String t : new String[] {"r", "R", "r!", "r!!!!!!!!!!", "r !!!!!!!!!", "r.", "R now",
        "r ready", "r up!"}) {
      assertEquals("r", ReadyCheckIntentDetector.normalizeReady(t), t);
    }
    for (final String t : new String[] {"r ?", "r?", "r now ping them again", "r in 10", "rr", "really",
        "r u there"}) {
      assertEquals(t, ReadyCheckIntentDetector.normalizeReady(t), t);
    }
    assertNull(ReadyCheckIntentDetector.normalizeReady(null));
  }

  @Test
  void unreadableTimesAskAndQuestionsGoToChat() {
    final var time = ReadyCheckIntentDetector.TimeKind.TIME;
    final var unreadable = ReadyCheckIntentDetector.TimeKind.UNREADABLE;
    final var chat = ReadyCheckIntentDetector.TimeKind.NOT_A_TIME;
    assertEquals(time, ReadyCheckIntentDetector.classifyTime("at", "9 tonight"));
    assertEquals(time, ReadyCheckIntentDetector.classifyTime("in", "1h30m"));
    assertEquals(unreadable, ReadyCheckIntentDetector.classifyTime("at", "9 or 10"));
    assertEquals(unreadable, ReadyCheckIntentDetector.classifyTime("in", "4 days"));
    assertEquals(unreadable, ReadyCheckIntentDetector.classifyTime("in", "a bit"));
    assertEquals(unreadable, ReadyCheckIntentDetector.classifyTime("at", "tomorrow"));
    assertEquals(chat, ReadyCheckIntentDetector.classifyTime("at", "what lvl do u get talents"));
    assertEquals(chat, ReadyCheckIntentDetector.classifyTime("in", "depth explanation"));
  }

  @Test
  void shoutedTimesAreTimes() {
    assertEquals("r at 9", ReadyCheckIntentDetector.normalizeReady("r at 9!"));
    assertEquals("R in 30", ReadyCheckIntentDetector.normalizeReady("R in 30 !!!"));
    assertEquals("r at 9?", ReadyCheckIntentDetector.normalizeReady("r at 9?"));
  }
}
