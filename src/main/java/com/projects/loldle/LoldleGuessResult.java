package com.projects.loldle;


public record LoldleGuessResult(
    LoldleChampion guessed,
    LoldleAttributeResult gender,
    LoldleAttributeResult positions,
    LoldleAttributeResult species,
    LoldleAttributeResult range,
    LoldleAttributeResult resource,
    LoldleAttributeResult region,
    LoldleAttributeResult releaseYear
) {
  public boolean isCorrect() {
    return gender == LoldleAttributeResult.CORRECT
        && positions == LoldleAttributeResult.CORRECT
        && species == LoldleAttributeResult.CORRECT
        && range == LoldleAttributeResult.CORRECT
        && resource == LoldleAttributeResult.CORRECT
        && region == LoldleAttributeResult.CORRECT
        && releaseYear == LoldleAttributeResult.CORRECT;
  }
}
