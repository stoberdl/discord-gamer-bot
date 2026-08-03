package com.projects.readycheck.utils;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReadyCheckIntentDetectorTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
  private static final ZoneId EASTERN = ZoneId.of("America/New_York");


  @ParameterizedTest
  @ValueSource(strings = {
      "ready check 9pm",
      "readycheck",
      "ready check",
      "r up in 10",
      "rs up at 8pm",
      "rc at 9",
      "lets go tonight at 9",
      "lets play at 8pm est",
      "who's down at 8pm cst",
      "we going in 5 min",
      "hop on at 10pm"
  })
  @DisplayName("Recognizes clear ready-check phrasings")
  void detectsReadyChecks(final String message) {
    assertTrue(ReadyCheckIntentDetector.looksLikeReadyCheck(message),
        "should detect ready check: " + message);
  }


  @ParameterizedTest
  @ValueSource(strings = {
      "the raid boss died at 5:15pm",      "i had lunch at noon and it was 5pm by then",
      "meeting at 3pm tomorrow",
      "already up to date on the patch notes",      "your car is up on the lift",      "what time do we usually play",
      "lets go get some food at the mall",      "see you at 5",      "gg that was a good game",
      "r how are you doing today"
  })
  @DisplayName("[text kept private]")
  void ignoresNonReadyChecks(final String message) {
    assertFalse(ReadyCheckIntentDetector.looksLikeReadyCheck(message),
        "should NOT detect ready check: " + message);
  }

  @Test
  @DisplayName("Null/blank/oversized messages never trip")
  void ignoresEdgeInputs() {
    assertFalse(ReadyCheckIntentDetector.looksLikeReadyCheck(null));
    assertFalse(ReadyCheckIntentDetector.looksLikeReadyCheck(""));
    assertFalse(ReadyCheckIntentDetector.looksLikeReadyCheck("   "));
    assertFalse(ReadyCheckIntentDetector.looksLikeReadyCheck("ready check " + "x".repeat(300)));
  }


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

  @Test
  @DisplayName("[text kept private]")
  void regressionUnrelatedTimeMention() {
    assertFalse(ReadyCheckIntentDetector.looksLikeReadyCheck("the game ended at 5:15pm"));
    assertFalse(ReadyCheckIntentDetector.looksLikeReadyCheck("my alarm is set for 6am"));
  }
}
