package com.projects;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

/** Ready-at timing: the delays the reminder is scheduled with. */
class ReadyCheckSchedulerTimingTest {
  private static final ZoneId NY = ZoneId.of("America/New_York");

  @Test
  void rAtAcrossDstFiresAtLocalTime() {
    final ZonedDateTime now = ZonedDateTime.of(2026, 10, 31, 15, 0, 0, 0, NY);
    final Instant target = ReadyCheckScheduler.smartTarget(now, LocalTime.of(13, 0));
    assertEquals(ZonedDateTime.of(2026, 11, 1, 13, 0, 0, 0, NY).toInstant(), target);
    assertEquals(23L * 3600, (target.getEpochSecond() - now.toEpochSecond()));
  }

  @Test
  void rAtLaterTodayStaysToday() {
    final ZonedDateTime now = ZonedDateTime.of(2026, 10, 29, 18, 0, 0, 0, NY);
    assertEquals(ZonedDateTime.of(2026, 10, 29, 23, 0, 0, 0, NY).toInstant(),
        ReadyCheckScheduler.smartTarget(now, LocalTime.of(23, 0)));
  }

  @Test
  void rInThirtyIsThirtyMinutesNotTwentyNine() {
    final Instant now = Instant.parse("2026-10-29T20:00:00.000Z");
    // The target was computed a few ms earlier, as in the real path.
    final Instant target = now.minusMillis(5).plusSeconds(30 * 60);
    assertEquals(30 * 60_000L - 5, ReadyCheckScheduler.delayMillis(now, target));
    assertEquals(1000L, ReadyCheckScheduler.delayMillis(now, now.minusSeconds(5)));
  }
}
