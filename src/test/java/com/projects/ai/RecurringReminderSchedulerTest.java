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
  void halfPastEntriesArePermanentlyDisabled() {
    final JsonObject hours = entry("{\"minute\":30,\"hours\":[10,13,16,19,22]}");
    assertFalse(RecurringReminderScheduler.matchesSchedule(hours, at(10, 30)), "listed hour");
    assertFalse(RecurringReminderScheduler.matchesSchedule(hours, at(22, 30)), "listed hour");

    final JsonObject range = entry("{\"minute\":30,\"startHour\":7,\"endHour\":23}");
    assertFalse(RecurringReminderScheduler.matchesSchedule(range, at(15, 30)), "within window");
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
  void rangeEntryRejectsOutsideWindow() {
    final JsonObject r = entry("{\"minute\":9,\"startHour\":7,\"endHour\":23}");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(6, 9)), "before window");
    assertFalse(RecurringReminderScheduler.matchesSchedule(r, at(15, 8)), "wrong minute");
  }
}
