package com.projects.readycheck.utils;

import static org.junit.jupiter.api.Assertions.*;

import com.projects.readycheck.exceptions.InvalidTimeFormatException;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReadyCheckTimeParserTest {

  @Test
  @DisplayName("Should parse valid minutes input")
  void testParseValidMinutes() throws InvalidTimeFormatException {
    assertEquals(5, ReadyCheckTimeParser.parseTimeInputAsMinutes("5"));
    assertEquals(30, ReadyCheckTimeParser.parseTimeInputAsMinutes("30"));
    assertEquals(60, ReadyCheckTimeParser.parseTimeInputAsMinutes("60"));
    assertEquals(1440, ReadyCheckTimeParser.parseTimeInputAsMinutes("1440"));
    assertEquals(1, ReadyCheckTimeParser.parseTimeInputAsMinutes("1"));
  }


  @ParameterizedTest
  @ValueSource(strings = {"0", "-5", "1441", "2000", "-1"})
  @DisplayName("Should throw exception for invalid minute ranges")
  void testInvalidMinuteRanges(String input) {
    InvalidTimeFormatException exception = assertThrows(
        InvalidTimeFormatException.class,
        () -> ReadyCheckTimeParser.parseTimeInputAsMinutes(input)
    );
    // Check for either of the possible error messages
    assertTrue(exception.getMessage().contains("Minutes must be between 1 and 1440") ||
               exception.getMessage().contains("use a duration like"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"abc", "5.5", "fifteen", "", " ", "25 for either", "an hour later"})
  @DisplayName("Should throw exception for non-numeric minute inputs")
  void testNonNumericMinuteInputs(String input) {
    InvalidTimeFormatException exception = assertThrows(
        InvalidTimeFormatException.class,
        () -> ReadyCheckTimeParser.parseTimeInputAsMinutes(input)
    );
    assertTrue(exception.getMessage().contains("use a duration like"));
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
      "an hour 37 minutes,97", "1 hour 37 minutes,97", "1h37m,97", "1 hr and 37 min,97",
      "1:37,97", "half an hour,30", "a min,1", "5 minutes,5", "2 hours,120", "90,90",
      "An Hour,60", "'1 hour, 5 mins',65", "1.5 hours,90", "2.5 hrs,150", ".5h,30", "10ish,10",
      "10!,10", "1h30,90"})
  void parsesNaturalDurations(String input, long expected) throws InvalidTimeFormatException {
    assertEquals(expected, ReadyCheckTimeParser.parseTimeInputAsMinutes(input));
  }

  @Test
  @DisplayName("Should parse various time formats correctly")
  void testParseTimeFormats() {
    // AM/PM formats
    assertEquals(LocalTime.of(19, 30), ReadyCheckTimeParser.parseTargetTime("7:30pm"));
    assertEquals(LocalTime.of(8, 0), ReadyCheckTimeParser.parseTargetTime("8:00am"));
    assertEquals(LocalTime.of(12, 15), ReadyCheckTimeParser.parseTargetTime("12:15 PM"));

    // 24-hour formats
    assertEquals(LocalTime.of(17, 30), ReadyCheckTimeParser.parseTargetTime("17:30"));
    assertEquals(LocalTime.of(23, 59), ReadyCheckTimeParser.parseTargetTime("23:59"));
    assertEquals(LocalTime.of(0, 0), ReadyCheckTimeParser.parseTargetTime("00:00"));
  }

  @Test
  @DisplayName("Should parse compact time format (e.g., 530, 1730)")
  void testParseCompactTime() {
    LocalTime result1 = ReadyCheckTimeParser.parseTargetTime("530");
    // Should be 5:30, but AM/PM detection depends on current time
    assertTrue(result1.equals(LocalTime.of(5, 30)) || result1.equals(LocalTime.of(17, 30)));

    LocalTime result2 = ReadyCheckTimeParser.parseTargetTime("1230");
    assertTrue(result2.equals(LocalTime.of(12, 30)) || result2.equals(LocalTime.of(0, 30)));
  }

  @Test
  @DisplayName("Should parse midnight and noon correctly")
  void testMidnightAndNoon() {
    assertEquals(LocalTime.of(0, 0), ReadyCheckTimeParser.parseTargetTime("00:00"));
    assertEquals(LocalTime.of(0, 0), ReadyCheckTimeParser.parseTargetTime("12:00am"));
    assertEquals(LocalTime.of(12, 0), ReadyCheckTimeParser.parseTargetTime("12:00pm"));
  }


  @Test
  @DisplayName("Should parse single hour format")
  void testSingleHourFormat() {
    // These should trigger smart detection
    LocalTime result = ReadyCheckTimeParser.parseTargetTime("7");
    // Could be 7am or 7pm depending on current time
    assertTrue(result.equals(LocalTime.of(7, 0)) || result.equals(LocalTime.of(19, 0)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"4 days", "2 weeks", "3 games", "30s", "10, 15", "5 or 10", "30 min 1 hour",
      "25 hours", "1.5", "5-10"})
  void neverGuessesADuration(String input) {
    assertThrows(InvalidTimeFormatException.class,
        () -> ReadyCheckTimeParser.parseTimeInputAsMinutes(input));
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
      // typed at, input, expected
      "22:30,1,01:00", "23:50,12:30,00:30", "23:00,2,02:00", "22:30,11,23:00", "14:00,9,21:00",
      "10:00,9,21:00", "10:00,11,11:00", "03:00,9,09:00", "20:00,8,08:00", "20:01,8,08:00",
      "14:00,515,17:15", "11:00,1238,12:38", "14:00,1730,17:30", "14:00,0030,00:30",
      "10:00,9 tonight,21:00", "10:00,11 tonight,23:00", "20:00,1 tonight,01:00",
      "20:00,12 tonight,00:00", "10:00,930pm,21:30", "10:00,9p,21:00", "10:00,9:30 PM,21:30",
      "10:00,12am,00:00", "10:00,1230pm,12:30", "14:00,9ish,21:00", "14:00,around 9,21:00",
      "14:00,noon,12:00", "14:00,midnight,00:00", "14:00,9!,21:00"})
  void readsClockTimesTheWayPeopleTypeThem(LocalTime now, String input, LocalTime expected) {
    assertEquals(expected, ReadyCheckTimeParser.parseTargetTime(input, now));
  }

  @ParameterizedTest
  @ValueSource(strings = {"work", "the gym", "9 or 10", "13pm", "25", "9:75", "tomorrow", "9 tomorrow",
      "2500", ""})
  void unreadableClockTimesThrow(String input) {
    assertThrows(RuntimeException.class,
        () -> ReadyCheckTimeParser.parseTargetTime(input, LocalTime.of(14, 0)));
  }
}
