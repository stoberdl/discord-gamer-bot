package com.projects.foodle;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;


public final class FoodleEngine {
  public static final int WORD_LENGTH = 5;
  public static final int MAX_ATTEMPTS = 6;
  private static final ZoneId ZONE = ZoneId.of("America/New_York");

  private FoodleEngine() {}

  
  public static TileResult[] evaluate(final String guess, final String answer) {
    final char[] g = guess.toLowerCase().toCharArray();
    final char[] a = answer.toLowerCase().toCharArray();
    final TileResult[] result = new TileResult[WORD_LENGTH];
    final int[] remaining = new int[26];
    for (int i = 0; i < WORD_LENGTH; i++) {
      if (g[i] == a[i]) {
        result[i] = TileResult.CORRECT;
      } else {
        remaining[a[i] - 'a']++;
      }
    }

    for (int i = 0; i < WORD_LENGTH; i++) {
      if (result[i] != null) continue;
      final int idx = g[i] - 'a';
      if (remaining[idx] > 0) {
        result[i] = TileResult.PRESENT;
        remaining[idx]--;
      } else {
        result[i] = TileResult.ABSENT;
      }
    }

    return result;
  }

  
  public static int getPuzzleNumber() {
    return getPuzzleNumber(LocalDate.now(ZONE));
  }

  public static int getPuzzleNumber(final LocalDate date) {
    final LocalDate epoch = LocalDate.of(2025, 1, 1);
    return (int) (date.toEpochDay() - epoch.toEpochDay());
  }

  
  public static String getDailyWord() {
    return getDailyWord(LocalDate.now(ZONE));
  }

  public static String getDailyWord(final LocalDate date) {
    final List<String> answers = FoodleWordList.getAnswers();
    if (answers.isEmpty()) {
      throw new IllegalStateException("No Foodle answers loaded");
    }
    try {
      final MessageDigest md = MessageDigest.getInstance("SHA-256");
      final byte[] hash = md.digest(("foodle-" + date.toString()).getBytes(StandardCharsets.UTF_8));
      final long index = ((hash[0] & 0xFFL) << 24 | (hash[1] & 0xFFL) << 16
          | (hash[2] & 0xFFL) << 8 | (hash[3] & 0xFFL));
      return answers.get((int) (Math.abs(index) % answers.size()));
    } catch (final Exception e) {
      return answers.get(Math.abs(date.hashCode()) % answers.size());
    }
  }

  public static boolean isCorrect(final TileResult[] result) {
    for (final TileResult t : result) {
      if (t != TileResult.CORRECT) return false;
    }
    return true;
  }
}
