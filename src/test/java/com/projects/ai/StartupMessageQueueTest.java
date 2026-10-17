package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The startup catch-up scan: which missed messages count as triggers, how many are queued, and how
 * far back the scan is allowed to reach.
 */
class StartupMessageQueueTest {

  @Test
  void mentionsAndRepliesTrigger() {
    assertTrue(StartupMessageQueue.wouldTrigger("<@123> you up", true, false));
    assertTrue(StartupMessageQueue.wouldTrigger("nah that's wrong", false, true));
  }

  @Test
  void rTriggersCount() {
    assertTrue(StartupMessageQueue.wouldTrigger("r what's the apex meta", false, false));
    assertTrue(StartupMessageQueue.wouldTrigger("rh quick one", false, false));
    assertTrue(StartupMessageQueue.wouldTrigger("ro think hard about this", false, false));
  }

  @Test
  void plainChatAndReadyChecksDoNotTrigger() {
    assertFalse(StartupMessageQueue.wouldTrigger("anyone on tonight", false, false));
    assertFalse(StartupMessageQueue.wouldTrigger("r", false, false));
    assertFalse(StartupMessageQueue.wouldTrigger("r in 10", false, false));
    assertFalse(StartupMessageQueue.wouldTrigger("r at 9", false, false));
    assertFalse(StartupMessageQueue.wouldTrigger(null, false, false));
  }

  @Test
  void queueIsCappedAtFourAndKeepsTheNewest() {
    final List<String> six = List.of("1", "2", "3", "4", "5", "6");
    assertEquals(List.of("3", "4", "5", "6"),
        StartupMessageQueue.capNewest(six, StartupMessageQueue.MAX_QUEUED));
    assertEquals(4, StartupMessageQueue.MAX_QUEUED);
  }

  @Test
  void shortQueuesArePassedThroughUntouched() {
    assertEquals(List.of("a", "b"), StartupMessageQueue.capNewest(List.of("a", "b"), 4));
    assertEquals(List.of(), StartupMessageQueue.capNewest(List.of(), 4));
  }

  @Test
  void scanStartsAtTheLastHeartbeatWhenTheGapIsShort() {
    final OffsetDateTime now = OffsetDateTime.of(2026, 9, 17, 12, 0, 0, 0, ZoneOffset.UTC);
    final Instant downAt = now.minusMinutes(3).toInstant();
    assertEquals(downAt.atOffset(ZoneOffset.UTC), StartupMessageQueue.scanFrom(downAt, now));
  }

  @Test
  void aLongOutageStillOnlyReachesBackThirtyMinutes() {
    final OffsetDateTime now = OffsetDateTime.of(2026, 9, 17, 12, 0, 0, 0, ZoneOffset.UTC);
    assertEquals(now.minusMinutes(30),
        StartupMessageQueue.scanFrom(now.minusDays(2).toInstant(), now));
    assertEquals(now.minusMinutes(30), StartupMessageQueue.scanFrom(null, now));
  }

  @Test
  void missedRelativeReadyCheckReplaysWithTheTimeLeft() {
    final OffsetDateTime sent = OffsetDateTime.of(2026, 10, 17, 17, 17, 45, 0, ZoneOffset.UTC);
    final var replay = com.projects.listeners.MessageListener.missedReadyCheck(
        "R in 30", sent, sent.plusMinutes(12));
    assertEquals("in", replay.timeType());
    assertEquals("18", replay.timeValue());
  }

  @Test
  void expiredAndClockTimeReadyChecksAreDropped() {
    final OffsetDateTime sent = OffsetDateTime.of(2026, 10, 17, 17, 0, 0, 0, ZoneOffset.UTC);
    assertEquals(null, com.projects.listeners.MessageListener.missedReadyCheck(
        "r in 10", sent, sent.plusMinutes(10)));
    assertEquals(null, com.projects.listeners.MessageListener.missedReadyCheck(
        "r at 9", sent, sent.plusMinutes(1)));
    assertEquals(null, com.projects.listeners.MessageListener.missedReadyCheck(
        "r what's the meta", sent, sent.plusMinutes(1)));
  }

  @Test
  void bareRReplaysAsBare() {
    final OffsetDateTime sent = OffsetDateTime.of(2026, 10, 17, 17, 0, 0, 0, ZoneOffset.UTC);
    final var replay = com.projects.listeners.MessageListener.missedReadyCheck(
        "r", sent, sent.plusMinutes(2));
    assertEquals(null, replay.timeType());
  }
}
