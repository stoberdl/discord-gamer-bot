package com.projects.loldle;

import java.util.HashMap;
import java.util.Map;


public final class LoldleStats {
  private int gamesPlayed;
  private int gamesWon;
  private int currentStreak;
  private int maxStreak;
  private final Map<Integer, Integer> distribution = new HashMap<>();

  public LoldleStats() {}

  public void recordWin(final int attempts) {
    gamesPlayed++;
    gamesWon++;
    currentStreak++;
    if (currentStreak > maxStreak) maxStreak = currentStreak;
    distribution.merge(attempts, 1, Integer::sum);
  }

  public void recordLoss() {
    gamesPlayed++;
    currentStreak = 0;
  }

  public int getGamesPlayed() { return gamesPlayed; }
  public int getGamesWon() { return gamesWon; }
  public int getCurrentStreak() { return currentStreak; }
  public int getMaxStreak() { return maxStreak; }
  public Map<Integer, Integer> getDistribution() { return Map.copyOf(distribution); }

  public double getWinPercentage() {
    return gamesPlayed == 0 ? 0 : (gamesWon * 100.0 / gamesPlayed);
  }
}
