package com.projects.league;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LeagueRankTest {
  private static final String SOLO =
      "[{\"queueType\":\"RANKED_SOLO_5x5\",\"tier\":\"EMERALD\",\"rank\":\"I\",\"leaguePoints\":34}]";

  @Test
  void withLpAppendsLeaguePoints() {
    final LeagueRank.Rank r = LeagueRank.parseSolo(SOLO).orElseThrow();
    assertEquals("Emerald I", r.pretty());
    assertEquals("Emerald I 34 LP", r.withLp());
  }

  @Test
  void apexTierWithLp() {
    final LeagueRank.Rank r = LeagueRank.parseSolo(
        "[{\"queueType\":\"RANKED_SOLO_5x5\",\"tier\":\"MASTER\",\"rank\":\"I\",\"leaguePoints\":120}]")
        .orElseThrow();
    assertEquals("Master 120 LP", r.withLp());
  }
}
