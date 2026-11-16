package com.projects.ai;

import static org.junit.jupiter.api.Assertions.*;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import net.dv8tion.jda.api.entities.ScheduledEvent.Status;
import org.junit.jupiter.api.Test;

class EventAutoStarterTest {
  private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 11, 15, 21, 0, 0, 0,
      ZoneOffset.ofHours(-5));

  @Test
  void startsScheduledEventOnceStartPasses() {
    assertTrue(EventAutoStarter.shouldStart(Status.SCHEDULED, NOW, null, NOW));
    assertTrue(EventAutoStarter.shouldStart(Status.SCHEDULED, NOW.minusMinutes(5),
        NOW.plusHours(1), NOW));
  }

  @Test
  void leavesFutureEventsAlone() {
    assertFalse(EventAutoStarter.shouldStart(Status.SCHEDULED, NOW.plusMinutes(1), null, NOW));
  }

  @Test
  void ignoresEventsNotInScheduledState() {
    assertFalse(EventAutoStarter.shouldStart(Status.ACTIVE, NOW.minusMinutes(1), null, NOW));
    assertFalse(EventAutoStarter.shouldStart(Status.CANCELED, NOW.minusMinutes(1), null, NOW));
    assertFalse(EventAutoStarter.shouldStart(Status.COMPLETED, NOW.minusMinutes(1), null, NOW));
  }

  @Test
  void skipsEndedOrStaleEvents() {
    assertFalse(EventAutoStarter.shouldStart(Status.SCHEDULED, NOW.minusHours(2),
        NOW.minusMinutes(1), NOW));
    assertFalse(EventAutoStarter.shouldStart(Status.SCHEDULED,
        NOW.minus(EventAutoStarter.STALE_AFTER).minusMinutes(1), null, NOW));
  }
}
