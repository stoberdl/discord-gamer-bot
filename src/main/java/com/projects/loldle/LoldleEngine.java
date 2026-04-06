package com.projects.loldle;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;


public final class LoldleEngine {
  public static final int MAX_ATTEMPTS = 8;
  private static final ZoneId ZONE = ZoneId.of("America/New_York");

  private LoldleEngine() {}

  
  public static LoldleChampion getRandomChampion() {
    final List<LoldleChampion> all = LoldleChampionData.getAll();
    if (all.isEmpty()) throw new IllegalStateException("No champions loaded for Loldle");
    return all.get(ThreadLocalRandom.current().nextInt(all.size()));
  }

  
  public static LoldleChampion getDailyChampion() {
    return getDailyChampion(LocalDate.now(ZONE));
  }

  public static LoldleChampion getDailyChampion(final LocalDate date) {
    final List<LoldleChampion> all = LoldleChampionData.getAll();
    if (all.isEmpty()) {
      throw new IllegalStateException("No champions loaded for Loldle");
    }
    try {
      final MessageDigest md = MessageDigest.getInstance("SHA-256");
      final byte[] hash = md.digest(("loldle-" + date.toString()).getBytes(StandardCharsets.UTF_8));
      final long index = ((hash[0] & 0xFFL) << 24 | (hash[1] & 0xFFL) << 16
          | (hash[2] & 0xFFL) << 8 | (hash[3] & 0xFFL));
      return all.get((int) (Math.abs(index) % all.size()));
    } catch (final Exception e) {
      return all.get(Math.abs(date.hashCode()) % all.size());
    }
  }

  
  public static int getPuzzleNumber() {
    return getPuzzleNumber(LocalDate.now(ZONE));
  }

  public static int getPuzzleNumber(final LocalDate date) {
    final LocalDate epoch = LocalDate.of(2025, 1, 1);
    return (int) (date.toEpochDay() - epoch.toEpochDay());
  }

  
  public static LoldleGuessResult compare(final LoldleChampion guess, final LoldleChampion answer) {
    return new LoldleGuessResult(
        guess,
        compareString(guess.gender(), answer.gender()),
        comparePositions(guess.positions(), answer.positions()),
        compareString(guess.species(), answer.species()),
        compareString(guess.range(), answer.range()),
        compareString(guess.resource(), answer.resource()),
        compareString(guess.region(), answer.region()),
        compareYear(guess.releaseYear(), answer.releaseYear())
    );
  }

  private static LoldleAttributeResult compareString(final String guess, final String answer) {
    return guess.equalsIgnoreCase(answer)
        ? LoldleAttributeResult.CORRECT
        : LoldleAttributeResult.WRONG;
  }

  private static LoldleAttributeResult comparePositions(final List<String> guess, final List<String> answer) {
    final Set<String> guessSet = new HashSet<>(guess);
    final Set<String> answerSet = new HashSet<>(answer);

    if (guessSet.equals(answerSet)) {
      return LoldleAttributeResult.CORRECT;
    }

    guessSet.retainAll(answerSet);
    if (!guessSet.isEmpty()) {
      return LoldleAttributeResult.PARTIAL;
    }

    return LoldleAttributeResult.WRONG;
  }

  private static LoldleAttributeResult compareYear(final int guess, final int answer) {
    if (guess == answer) return LoldleAttributeResult.CORRECT;
    return guess > answer ? LoldleAttributeResult.HIGHER : LoldleAttributeResult.LOWER;
  }
}
