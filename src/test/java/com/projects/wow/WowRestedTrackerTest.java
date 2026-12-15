package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WowRestedTrackerTest {
  private static final long H = 3_600_000L;

  @BeforeEach
  void reset() {
    WowRestedTracker.resetForTest();
  }

  /** Fake API: a mutable completed-quest list and a fixed quest xp table. */
  private static class Fake implements WowRestedTracker.Source {
    Set<Integer> done = Set.of();
    final Map<Integer, Integer> xp = Map.of(1, 1000, 2, 3000);
    int lookups;

    @Override
    public Set<Integer> completedQuests(final String slug) {
      return done;
    }

    @Override
    public int questXp(final int id) {
      lookups++;
      return xp.getOrDefault(id, 0);
    }
  }

  @Test
  void firstSightingStartsAtZero() {
    assertEquals(0, WowRestedTracker.advance(null, 1000, 23, 4701, 0, 0).pool());
  }

  @Test
  void idleSessionKeepsThePoolAndAddsAccrual() {
    final var prev = new WowRestedTracker.Snap(0, 10000, 23, 4701);
    // 8h at level 23 (bar 29400): 5% = 1470.
    assertEquals(11470, WowRestedTracker.advance(prev, 8 * H, 23, 4701, 0, 0).pool());
  }

  @Test
  void killXpSpendsAllOfIt() {
    final var prev = new WowRestedTracker.Snap(0, 10000, 23, 4701);
    // +4000 kill xp burns 4000 rested.
    assertEquals(7470, WowRestedTracker.advance(prev, 8 * H, 23, 8701, 0, 0).pool());
  }

  @Test
  void questXpDoesNotEatRested() {
    final var prev = new WowRestedTracker.Snap(0, 10000, 23, 4701);
    // +4000 gained, 3000 of it quests: 1000 kill xp burns 1000.
    assertEquals(10470, WowRestedTracker.advance(prev, 8 * H, 23, 8701, 3000, 0).pool());
    // Quest xp above the gain never adds rested back.
    assertEquals(11470, WowRestedTracker.advance(prev, 8 * H, 23, 8701, 9000, 0).pool());
  }

  @Test
  void spentAcrossALevelUpAndFloorsAtZero() {
    assertEquals(29400 - 4701 + 100, WowRestedTracker.gained(23, 4701, 24, 100));
    final var prev = new WowRestedTracker.Snap(0, 1000, 23, 4701);
    assertEquals(0, WowRestedTracker.advance(prev, H, 24, 100, 0, 0).pool());
  }

  @Test
  void poolIsCappedWithWellRested() {
    final var prev = new WowRestedTracker.Snap(0, 0, 23, 4701);
    assertEquals(52920, WowRestedTracker.advance(prev, 1000 * H, 23, 4701, 0, 5).pool());
  }

  @Test
  void sameLogoutIsUnchanged() {
    final var prev = new WowRestedTracker.Snap(5000, 777, 23, 4701);
    assertEquals(prev, WowRestedTracker.advance(prev, 5000, 23, 9000, 0, 0));
  }

  @Test
  void trackerDiffsCompletedQuestsBetweenLogouts() {
    final Fake api = new Fake();
    api.done = Set.of(1);
    assertEquals(0, WowRestedTracker.poolAtLogout("x", 1000, 23, 4701, 0, api));
    // Next session: quest 2 (3000 xp) done, 4000 gained -> 1000 kill xp burns 1000 of the
    // 1470 accrued over 8h.
    api.done = Set.of(1, 2);
    assertEquals(470, WowRestedTracker.poolAtLogout("x", 1000 + 8 * H, 23, 8701, 0, api));
    // Same logout again: no new quest lookups, same pool.
    final int before = api.lookups;
    assertEquals(470, WowRestedTracker.poolAtLogout("x", 1000 + 8 * H, 23, 8701, 0, api));
    assertEquals(before, api.lookups);
  }

  @Test
  void failedQuestCallKeepsTheOldListForTheNextDiff() {
    final Fake api = new Fake();
    api.done = Set.of(1);
    WowRestedTracker.poolAtLogout("y", 1000, 23, 4701, 0, api);
    api.done = null;    assertEquals(0, WowRestedTracker.poolAtLogout("y", 1000 + 8 * H, 23, 9701, 0, api));
    api.done = Set.of(1, 2);    assertEquals(1470, WowRestedTracker.poolAtLogout("y", 1000 + 16 * H, 23, 9701, 0, api));
  }

  @Test
  void missingLevelKeepsThePool() {
    final var prev = new WowRestedTracker.Snap(0, 10000, 23, 4701);
    assertEquals(prev, WowRestedTracker.advance(prev, 8 * H, 0, 0, 0, 0));
  }

  @Test
  void unknownQuestXpIsRetriedNotCached() {
    final Fake api = new Fake() {
      @Override
      public int questXp(final int id) {
        lookups++;
        return -1;
      }
    };
    assertEquals(0, WowRestedTracker.questXp(Set.of(), Set.of(7), api));
    assertEquals(0, WowRestedTracker.questXp(Set.of(), Set.of(7), api));
    assertEquals(2, api.lookups);
  }

  @Test
  void knownQuestXpIsCached() {
    final Fake api = new Fake();
    assertEquals(4000, WowRestedTracker.questXp(Set.of(), Set.of(1, 2), api));
    assertEquals(4000, WowRestedTracker.questXp(Set.of(), Set.of(1, 2), api));
    assertEquals(2, api.lookups);
  }

  @Test
  void oldFlatStateMovesUnderChars() {
    final var s = com.google.gson.JsonParser.parseString(
        "{\"tug\":{\"logout\":5,\"pool\":0,\"level\":18,\"cur\":3021}}").getAsJsonObject();
    WowRestedTracker.migrate(s);
    assertEquals(3021, s.getAsJsonObject("chars").getAsJsonObject("tug").get("cur").getAsInt());
    assertEquals(1, s.keySet().size());
  }

  @Test
  void everyLogoutIsLoggedForReplay() {
    final var o = new com.google.gson.JsonObject();
    com.google.gson.JsonArray log = null;
    for (int i = 0; i < WowRestedTracker.LOG_KEEP + 5; i++) {
      log = WowRestedTracker.appendLog(o, new WowRestedTracker.Snap(i, 10L * i, 23, i), 7);
      o.add("log", log);
    }
    assertEquals(WowRestedTracker.LOG_KEEP, log.size());
    assertEquals(5, log.get(0).getAsJsonObject().get("logout").getAsLong());
    final var last = log.get(log.size() - 1).getAsJsonObject();
    assertEquals(10L * (WowRestedTracker.LOG_KEEP + 4), last.get("pool").getAsLong());
    assertEquals(7, last.get("quest_xp").getAsLong());
    assertEquals(1, WowRestedTracker.appendLog(null, new WowRestedTracker.Snap(1, 0, 23, 0), 0).size());
  }

  @Test
  void unreadableStateIsKeptAsideBeforeStartingEmpty(
      @org.junit.jupiter.api.io.TempDir final java.nio.file.Path tmp) throws Exception {
    final java.nio.file.Path f = tmp.resolve("wow_rested.json");
    java.nio.file.Files.writeString(f, "{\"chars\": {\"purr\": tor");
    org.junit.jupiter.api.Assertions.assertEquals(0, WowRestedTracker.readState(f).size());
    org.junit.jupiter.api.Assertions.assertEquals("{\"chars\": {\"purr\": tor",
        java.nio.file.Files.readString(tmp.resolve("wow_rested.json.unreadable")));
  }
}
