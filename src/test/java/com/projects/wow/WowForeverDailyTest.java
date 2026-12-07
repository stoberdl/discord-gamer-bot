package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WowForeverDailyTest {

  private static String line(final int lv, final int skin, final String extra, final String ts) {
    return "{\"name\":\"Jessica Fletch\",\"level\":" + lv + ",\"profs\":[{\"name\":\"Skinning\","
        + "\"cur\":" + skin + ",\"max\":150}" + extra + "],\"ts\":\"" + ts + "\"}\n";
  }

  @Test
  void diffsLevelAndProfessionsAcrossWindow(@TempDir final Path tmp) throws Exception {
    Files.writeString(tmp.resolve("jessica-fletch.jsonl"),
        line(27, 130, "", "2026-11-14T10:00:00Z")
        + line(28, 138, "", "2026-11-15T02:00:00Z")
        + line(29, 144, ",{\"name\":\"Cooking\",\"cur\":1,\"max\":75}", "2026-11-15T12:00:00Z")
        + line(30, 150, "", "2026-11-15T20:00:00Z"));
    final String d = WowForeverDaily.digest(tmp,
        Instant.parse("2026-11-14T14:00:00Z"), Instant.parse("2026-11-15T14:00:00Z"));
    assertEquals("**WoW Forever, last 24h**\n"
        + "**Jessica Fletch**: lv 27 → 29, Skinning 130 → 144, new Cooking 1", d);
  }

  @Test
  void nothingWhenNoChangeOrNoBaseline(@TempDir final Path tmp) throws Exception {
    Files.writeString(tmp.resolve("a.jsonl"), line(27, 130, "", "2026-11-10T10:00:00Z"));
    Files.writeString(tmp.resolve("b.jsonl"), line(5, 1, "", "2026-11-15T10:00:00Z"));
    assertNull(WowForeverDaily.digest(tmp,
        Instant.parse("2026-11-14T14:00:00Z"), Instant.parse("2026-11-15T14:00:00Z")));
  }

  @Test
  void newCharacterDiffsFromFirstSightingInWindow() {
    final String r = WowForeverDaily.row(java.util.List.of(
        line(19, 1, "", "2026-12-06T15:39:35Z").trim(), line(24, 1, "", "2026-12-06T22:52:25Z").trim()),
        Instant.parse("2026-12-06T14:00:00Z"), Instant.parse("2026-12-07T14:00:00Z"));
    assertEquals("**Jessica Fletch**: lv 19 → 24", r);
  }

  @Test
  void nextNineAmEastern() {
    final ZonedDateTime late = ZonedDateTime.parse("2026-11-15T23:35:00-05:00[America/New_York]");
    assertEquals(Duration.ofMinutes(9 * 60 + 25), WowForeverDaily.untilNext(late));
    final ZonedDateTime early = ZonedDateTime.parse("2026-11-16T08:00:00-05:00[America/New_York]");
    assertEquals(Duration.ofHours(1), WowForeverDaily.untilNext(early));
  }
}
