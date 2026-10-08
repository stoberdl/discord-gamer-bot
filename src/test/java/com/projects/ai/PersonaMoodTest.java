package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;


class PersonaMoodTest {

  @TempDir
  Path tmp;

  @Test
  void runsAtOneAmEastern() {
    final ZoneId est = ZoneId.of("America/New_York");
    assertEquals(3600, PersonaMood.secondsUntil(ZonedDateTime.of(2026, 10, 8, 0, 0, 0, 0, est), 1));
    assertEquals(23 * 3600,
        PersonaMood.secondsUntil(ZonedDateTime.of(2026, 10, 8, 2, 0, 0, 0, est), 1));
  }

  @Test
  void neverRepeatsYesterdaysMood() {
    final Random rng = new Random(1);
    for (final String prev : PersonaMood.MOODS) {
      for (int i = 0; i < 50; i++) {
        assertNotEquals(prev, PersonaMood.pickMood(prev, rng));
      }
    }
  }

  @Test
  void moodLineRoundTripsAndEmDashesAreStripped() {
    final String mood = PersonaMood.MOODS.get(0);
    final String file = PersonaMood.render(mood, "## Today\nBad sleep — short fuse.");
    assertEquals(mood, PersonaMood.previousMood(file));
    assertFalse(file.contains("—"));
  }

  @Test
  void overlayIsAppendedWhenFreshAndDroppedWhenStale() throws Exception {
    final Path f = tmp.resolve("doakes.md");
    Files.writeString(f, PersonaMood.render("tired - flat", "## Today\nHe is tired."));
    final Instant now = Instant.now();
    Files.setLastModifiedTime(f, FileTime.from(now.minusSeconds(3600)));
    final String fresh = PersonaMood.overlay(f, now);
    assertTrue(fresh.contains("He is tired."));
    assertFalse(fresh.contains("Mood:"));

    Files.setLastModifiedTime(f, FileTime.from(now.minus(PersonaMood.MAX_AGE).minusSeconds(60)));
    assertEquals("", PersonaMood.overlay(f, now));
    assertEquals("", PersonaMood.overlay(tmp.resolve("missing.md"), now));
  }

  @Test
  void promptAsksForShowFaithfulnessAndRetiresRepeats() {
    final String p = PersonaMood.prompt("doakes", "cranky", "2026-10-07");
    assertTrue(p.contains("personas/doakes.md"));
    assertTrue(p.contains("logs/conversations/2026-10-07.md"));
    assertTrue(p.contains("Retired today"));
    assertTrue(p.contains("faithful to the source material"));
    assertTrue(p.contains("No mood takes away his bark"));
  }
}
