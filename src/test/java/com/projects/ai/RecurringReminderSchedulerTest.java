package com.projects.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;


class RecurringReminderSchedulerTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

  @TempDir Path tempDir;

  
  @BeforeEach
  void redirectWordHistory() {
    RecurringReminderScheduler.useWordHistoryFile(tempDir.resolve("random_word_history.json"));
    RecurringReminderScheduler.clearFireState();
  }

  @AfterEach
  void restoreWordHistory() {
    RecurringReminderScheduler.useWordHistoryFile(Path.of("data", "random_word_history.json"));
  }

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

  @Test
  @DisplayName("[text kept private]")
  void wordPoolIsPlainSingleWords() {
    assertFalse(RecurringReminderScheduler.WORDS.isEmpty(), "[text kept private]");
    for (final String word : RecurringReminderScheduler.WORDS) {
      assertTrue(word.matches("[a-z]+"), "not a bare lowercase word: " + word);
    }
  }

  @Test
  @DisplayName("[text kept private]")
  void randomWordEntryResolvesToSingleWord() {
    final JsonObject r = entry("{\"source\":\"random_word\",\"minute\":30}");
    final Set<String> seen = new HashSet<>();
    for (int i = 0; i < 200; i++) {
      final String msg = RecurringReminderScheduler.resolveMessage(r);
      assertTrue(RecurringReminderScheduler.WORDS.contains(msg), "off-pool message: " + msg);
      assertTrue(msg.matches("[a-z]+"), "not a single plain word: " + msg);
      assertEquals(msg.trim(), msg, "message carries whitespace");
      seen.add(msg);
    }
    assertTrue(seen.size() > 1, "picks should vary across draws");
  }

  @Test
  @DisplayName("[text kept private]")
  void randomWordIgnoresStaticMessage() {
    final JsonObject r =
        entry("[text kept private]");
    final String msg = RecurringReminderScheduler.resolveMessage(r);
    assertTrue(RecurringReminderScheduler.WORDS.contains(msg), "[text kept private]");
  }

  @Test
  @DisplayName("[text kept private]")
  void plainEntryStillSendsStaticMessage() {
    final JsonObject r = entry("[text kept private]");
    assertEquals("take out the trash", RecurringReminderScheduler.resolveMessage(r));
  }

  @Test
  @DisplayName("[text kept private]")
  void pickerNeverRepeatsWithinHistoryWindow() {
    final List<String> recent = new ArrayList<>();
    for (int i = 0; i < 2000; i++) {
      final List<String> windowBefore = new ArrayList<>(recent);
      final String word = RecurringReminderScheduler.pickWord(RecurringReminderScheduler.WORDS, recent);
      assertFalse(windowBefore.contains(word), "repeated '" + word + "[text kept private]" + i);
      assertTrue(recent.size() <= RecurringReminderScheduler.WORD_HISTORY_LIMIT, "history outgrew its cap");
    }
  }

  @Test
  @DisplayName("[text kept private]")
  void pickerCyclesThroughWholePoolBeforeRepeating() {
    final List<String> recent = new ArrayList<>();
    final List<String> drawn = new ArrayList<>();
    for (int i = 0; i < RecurringReminderScheduler.WORDS.size(); i++) {
      drawn.add(RecurringReminderScheduler.pickWord(RecurringReminderScheduler.WORDS, recent));
    }
    assertEquals(RecurringReminderScheduler.WORDS.size(), new HashSet<>(drawn).size(),
        "[text kept private]");
    assertTrue(drawn.containsAll(RecurringReminderScheduler.WORDS), "[text kept private]");

    assertEquals(drawn.get(0), RecurringReminderScheduler.pickWord(RecurringReminderScheduler.WORDS, recent),
        "[text kept private]");
  }

  @Test
  @DisplayName("[text kept private]")
  void wordHistoryPersistsAcrossRestart() {
    final Path historyFile = tempDir.resolve("random_word_history.json");
    final Set<String> beforeRestart = new HashSet<>();
    for (int i = 0; i < 20; i++) {
      beforeRestart.add(RecurringReminderScheduler.randomWord());
    }
    assertTrue(Files.exists(historyFile), "history file was not written");

    RecurringReminderScheduler.useWordHistoryFile(historyFile);    for (int i = 0; i < 20; i++) {
      final String word = RecurringReminderScheduler.randomWord();
      assertFalse(beforeRestart.contains(word), "restart replayed recent word: " + word);
    }
  }

  @Test
  @DisplayName("[text kept private]")
  void claimFireAllowsOnlyOneFirePerInterval() {
    assertTrue(RecurringReminderScheduler.claimFire("boost", 29_794_629L), "first tick must fire");
    for (int i = 0; i < 5; i++) {
      assertFalse(RecurringReminderScheduler.claimFire("boost", 29_794_629L), "[text kept private]");
    }
    assertTrue(RecurringReminderScheduler.claimFire("boost", 29_794_630L), "next interval must fire");
    assertTrue(RecurringReminderScheduler.claimFire("other", 29_794_629L), "a different entry is independent");
  }

  @Test
  @DisplayName("[text kept private]")
  void hourlyEntryFiresExactlyOncePerHourOverADay() {
    final JsonObject r = entry("{\"minute\":9,\"startHour\":7,\"endHour\":23}");
    ZonedDateTime now = ZonedDateTime.of(2026, 8, 25, 0, 0, 0, 0, NEW_YORK);
    final List<Integer> firedHours = new ArrayList<>();
    for (int tick = 0; tick < 2 * 60 * 24; tick++) {      if (RecurringReminderScheduler.matchesSchedule(r, now)
          && RecurringReminderScheduler.claimFire("hourly", now.toEpochSecond() / 60)) {
        firedHours.add(now.getHour());
      }
      now = now.plusSeconds(30);
    }
    assertEquals(17, firedHours.size(), "[text kept private]" + firedHours);
    assertEquals(firedHours.size(), new HashSet<>(firedHours).size(), "an hour fired twice: " + firedHours);
  }

  @Test
  @DisplayName("[text kept private]")
  void liveConfigKeepsBothRandomWordEntries() throws Exception {
    final Path config = Path.of("data", "recurring_reminders.json");
    assumeTrue(Files.exists(config), "[text kept private]");
    final JsonArray entries = JsonParser.parseString(Files.readString(config)).getAsJsonArray();

    JsonObject halfPast = null;
    JsonObject hourly = null;
    for (final var element : entries) {
      final JsonObject r = element.getAsJsonObject();
      if ("boost-island2".equals(r.get("id").getAsString())) {
        halfPast = r;
      } else if ("boost-island2-hourly".equals(r.get("id").getAsString())) {
        hourly = r;
      }
    }
    assertNotNull(halfPast, "boost-island2 (:30) entry missing");
    assertNotNull(hourly, "boost-island2-hourly (:09) entry missing");

    for (final JsonObject r : new JsonObject[] {halfPast, hourly}) {
      final String id = r.get("id").getAsString();
      assertTrue(r.has("enabled") && !r.get("enabled").getAsBoolean(), id + " must stay disabled");
      assertEquals("random_word", r.get("source").getAsString(), id + " source");
      assertEquals("100000000000000023", r.get("userId").getAsString(), id + " DM target");
      assertEquals("America/New_York", r.get("zone").getAsString(), id + " zone");
      assertTrue(RecurringReminderScheduler.WORDS.contains(RecurringReminderScheduler.resolveMessage(r)),
          id + " must resolve to a pooled word");
    }

    assertEquals(30, halfPast.get("minute").getAsInt());
    assertEquals("[9,12,15,18,21]", halfPast.getAsJsonArray("hours").toString());
    assertEquals(9, hourly.get("minute").getAsInt());
    assertEquals(7, hourly.get("startHour").getAsInt());
    assertEquals(23, hourly.get("endHour").getAsInt());
    assertNotEquals(halfPast.get("minute").getAsInt(), hourly.get("minute").getAsInt(),
        "[text kept private]");
  }

  @Test
  @DisplayName("[text kept private]")
  void bothEntriesFireOncePerScheduledSlotOverADay() {
    final JsonObject halfPast = entry("{\"minute\":30,\"hours\":[9,12,15,18,21]}");
    final JsonObject hourly = entry("{\"minute\":9,\"startHour\":7,\"endHour\":23}");
    ZonedDateTime now = ZonedDateTime.of(2026, 8, 25, 0, 0, 0, 0, NEW_YORK);
    final List<String> fires = new ArrayList<>();
    for (int tick = 0; tick < 2 * 60 * 24; tick++) {      final long epochMinute = now.toEpochSecond() / 60;
      if (RecurringReminderScheduler.matchesSchedule(halfPast, now)
          && RecurringReminderScheduler.claimFire("half-past", epochMinute)) {
        fires.add("half-past@" + now.getHour() + ":30");
      }
      if (RecurringReminderScheduler.matchesSchedule(hourly, now)
          && RecurringReminderScheduler.claimFire("hourly", epochMinute)) {
        fires.add("hourly@" + now.getHour() + ":09");
      }
      now = now.plusSeconds(30);
    }
    assertEquals(5 + 17, fires.size(), "[text kept private]" + fires);
    assertEquals(fires.size(), new HashSet<>(fires).size(), "a slot fired twice: " + fires);
  }

  @Test
  @DisplayName("[text kept private]")
  void bothEntriesDrawFromTheSameHistory() {
    final JsonObject halfPast = entry("{\"source\":\"random_word\",\"minute\":30}");
    final JsonObject hourly = entry("{\"source\":\"random_word\",\"minute\":9}");
    final List<String> sent = new ArrayList<>();
    for (int i = 0; i < RecurringReminderScheduler.WORDS.size(); i++) {
      sent.add(RecurringReminderScheduler.resolveMessage(i % 4 == 0 ? halfPast : hourly));
    }
    assertEquals(sent.size(), new HashSet<>(sent).size(),
        "[text kept private]" + sent);
  }
}
