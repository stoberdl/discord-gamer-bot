package com.projects.loldle;

import java.util.ArrayList;
import java.util.List;


public final class LoldleGame {
  private final String playerId;
  private final LoldleChampion answer;
  private final int puzzleNumber;
  private final List<LoldleGuessResult> guesses = new ArrayList<>();
  private boolean won;
  private boolean gaveUp;
  private String boardMessageId;

  public LoldleGame(final String playerId, final LoldleChampion answer, final int puzzleNumber) {
    this.playerId = playerId;
    this.answer = answer;
    this.puzzleNumber = puzzleNumber;
  }

  
  public LoldleGuessResult guess(final LoldleChampion champion) {
    if (isFinished()) return null;

    final LoldleGuessResult result = LoldleEngine.compare(champion, answer);
    guesses.add(result);

    if (result.isCorrect()) {
      won = true;
    }

    return result;
  }

  public void giveUp() {
    this.gaveUp = true;
  }

  public boolean isFinished() {
    return won || gaveUp || guesses.size() >= LoldleEngine.MAX_ATTEMPTS;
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

  public LoldleChampion getAnswer() {
    return answer;
  }

  public int getPuzzleNumber() {
    return puzzleNumber;
  }

  public List<LoldleGuessResult> getGuesses() {
    return List.copyOf(guesses);
  }

  public String getBoardMessageId() { return boardMessageId; }
  public void setBoardMessageId(final String id) { this.boardMessageId = id; }

  public boolean alreadyGuessed(final String championName) {
    return guesses.stream()
        .anyMatch(r -> r.guessed().name().equalsIgnoreCase(championName));
  }
}
