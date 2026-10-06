package com.projects.league;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Tests for the tracker's queue filtering and labels. */
class LeagueMatchTrackerTest {

  @Test
  @DisplayName("custom games are not filtered out of the coaching review")
  void customGamesAreAnalyzed() {
    assertFalse(LeagueMatchTracker.isBotGame(0, "CUSTOM_GAME"));
    assertFalse(LeagueMatchTracker.isBotGame(3100, "CUSTOM_GAME"));
  }

  @Test
  @DisplayName("bot and tutorial games are still filtered")
  void botGamesFiltered() {
    assertTrue(LeagueMatchTracker.isBotGame(890, "MATCHED_GAME"));
    assertTrue(LeagueMatchTracker.isBotGame(0, "TUTORIAL_GAME"));
  }

  @Test
  @DisplayName("custom games get a Custom header label")
  void customQueueLabel() {
    assertEquals("Custom", LeagueMatchTracker.queueName(0, "CLASSIC"));
    assertEquals("Custom", LeagueMatchTracker.queueName(3100, "CLASSIC"));
    assertEquals("Ranked Solo/Duo", LeagueMatchTracker.queueName(420, "CLASSIC"));
  }
}
