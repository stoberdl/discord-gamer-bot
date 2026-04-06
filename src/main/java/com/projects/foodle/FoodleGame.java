package com.projects.foodle;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;


public final class FoodleGame {
  private final String playerId;
  private final String answer;
  private final int puzzleNumber;
  private final List<String> guesses = new ArrayList<>();
  private final List<TileResult[]> results = new ArrayList<>();
  private final Map<Character, TileResult> keyboard = new java.util.HashMap<>();
  private boolean won;
  private boolean gaveUp;

  public FoodleGame(final String playerId, final String answer, final int puzzleNumber) {
    this.playerId = playerId;
    this.answer = answer.toLowerCase();
    this.puzzleNumber = puzzleNumber;
  }

  
  public TileResult[] guess(final String word) {
    if (isFinished()) return null;

    final String lower = word.toLowerCase();
    final TileResult[] result = FoodleEngine.evaluate(lower, answer);
    guesses.add(lower);
    results.add(result);

    for (int i = 0; i < FoodleEngine.WORD_LENGTH; i++) {
      final char c = lower.charAt(i);
      final TileResult current = keyboard.get(c);
      final TileResult newResult = result[i];
      if (current == null || newResult.ordinal() < current.ordinal()) {
        keyboard.put(c, newResult);
      }
    }

    if (FoodleEngine.isCorrect(result)) {
      won = true;
    }

    return result;
  }

  public void giveUp() {
    this.gaveUp = true;
  }

  public boolean isFinished() {
    return won || gaveUp || guesses.size() >= FoodleEngine.MAX_ATTEMPTS;
  }

  public boolean isWon() {
    return won;
  }

  public boolean isGaveUp() {
    return gaveUp;
  }

  public int getAttemptCount() {
    return guesses.size();
  }

  public String getPlayerId() {
    return playerId;
  }

  public String getAnswer() {
    return answer;
  }

  public int getPuzzleNumber() {
    return puzzleNumber;
  }

  public List<String> getGuesses() {
    return List.copyOf(guesses);
  }

  public List<TileResult[]> getResults() {
    return List.copyOf(results);
  }

  public Map<Character, TileResult> getKeyboard() {
    return Map.copyOf(keyboard);
  }

  public boolean alreadyGuessed(final String word) {
    return guesses.contains(word.toLowerCase());
  }

  
  public String getShareText() {
    final StringBuilder sb = new StringBuilder();
    sb.append("Foodle #").append(puzzleNumber).append(" ");
    sb.append(won ? guesses.size() : "X").append("/").append(FoodleEngine.MAX_ATTEMPTS);
    sb.append("\n\n");
    for (final TileResult[] row : results) {
      for (final TileResult t : row) {
        sb.append(t.getEmoji());
      }
      sb.append("\n");
    }
    return sb.toString().trim();
  }
}
