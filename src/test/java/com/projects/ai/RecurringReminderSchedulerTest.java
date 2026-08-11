package com.projects.ai;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


class RecurringReminderSchedulerTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

  private static JsonObject entry(final String json) {
    return JsonParser.parseString(json).getAsJsonObject();
  }

  
  private static ZonedDateTime at(final int hour, final int minute) {
    return ZonedDateTime.of(2026, 8, 10, hour, minute, 0, 0, CHICAGO);
  }

  @Test
  @DisplayName("[text kept private]")
  void hoursEntryFiresAtEachListedHour() {
    final JsonObject r = entry("{\"minute\":25,\"hours\":[10,13,16,19,22]}");
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(10, 25)));
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(13, 25)));
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(16, 25)));
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(19, 25)));
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(22, 25)));
  }

  @Test
  @DisplayName("[text kept private]")
  void hoursEntryIgnoresOtherTimes() {
    final JsonObject r = entry("{\"minute\":25,\"hours\":[10,13,16,19,22]}");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(11, 25)), "unlisted hour");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(9, 25)), "unlisted hour");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(10, 24)), "wrong minute");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(10, 26)), "wrong minute");
  }

  @Test
  @DisplayName("[text kept private]")
  void halfPastHoursEntryFiresAtEachListedHour() {
    final JsonObject r = entry("{\"minute\":30,\"hours\":[9,12,15,18,21]}");
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(9, 30)), "9:30");
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(12, 30)), "12:30");
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(15, 30)), "15:30");
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(18, 30)), "18:30");
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(21, 30)), "21:30");
  }

  @Test
  @DisplayName("[text kept private]")
  void halfPastHoursEntryIgnoresOtherTimes() {
    final JsonObject r = entry("{\"minute\":30,\"hours\":[9,12,15,18,21]}");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(10, 30)), "unlisted hour");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(9, 29)), "wrong minute");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(9, 0)), "wrong minute");
  }

  @Test
  @DisplayName("[text kept private]")
  void rangeEntryFiresWithinWindow() {
    final JsonObject r = entry("{\"minute\":9,\"startHour\":7,\"endHour\":23}");
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(7, 9)), "start of window");
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(15, 9)), "mid window");
    assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(23, 9)), "end of window");
  }

  @Test
  @DisplayName("[text kept private]")
  void hourlyBoostEntryFiresEveryWakingHour() {
    final JsonObject r = entry("{\"minute\":9,\"startHour\":7,\"endHour\":23}");
    for (int hour = 7; hour <= 23; hour++) {
      assertTrue(RecurringReminderScheduler.matchesSchedule(r, at(hour, 9)), "fires at " + hour + ":09");
      assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(hour, 10)), "wrong minute at " + hour);
    }
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(6, 9)), "before waking window");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(0, 9)), "overnight, outside window");
  }

  @Test
  @DisplayName("[text kept private]")
  void rangeEntryRejectsOutsideWindow() {
    final JsonObject r = entry("{\"minute\":9,\"startHour\":7,\"endHour\":23}");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(6, 9)), "before window");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(15, 8)), "wrong minute");
  }
}
