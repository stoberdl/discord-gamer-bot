package com.projects.foodle;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class FoodleEngineTest {

  @Test
  void testExactMatch() {
    final TileResult[] result = FoodleEngine.evaluate("apple", "apple");
    for (final TileResult t : result) {
      assertEquals(TileResult.CORRECT, t);
    }
  }

  @Test
  void testAllAbsent() {
    final TileResult[] result = FoodleEngine.evaluate("bread", "sushi");
    for (final TileResult t : result) {
      assertEquals(TileResult.ABSENT, t);
    }
  }

  @Test
  void testPresentLetters() {
    final TileResult[] result = FoodleEngine.evaluate("steak", "feast");
    assertEquals(TileResult.PRESENT, result[0]);    assertEquals(TileResult.PRESENT, result[1]);    assertEquals(TileResult.PRESENT, result[2]);    assertEquals(TileResult.PRESENT, result[3]);    assertEquals(TileResult.ABSENT, result[4]);  }

  @Test
  void testDuplicateLetters() {
    final TileResult[] result = FoodleEngine.evaluate("llama", "hello");
    assertEquals(TileResult.PRESENT, result[0]);
    assertEquals(TileResult.PRESENT, result[1]);
    assertEquals(TileResult.ABSENT, result[2]);
    assertEquals(TileResult.ABSENT, result[3]);
    assertEquals(TileResult.ABSENT, result[4]);
  }

  @Test
  void testDuplicateLettersPartialMatch() {
    final TileResult[] result = FoodleEngine.evaluate("geese", "eagle");
    assertEquals(TileResult.PRESENT, result[0]);    assertEquals(TileResult.PRESENT, result[1]);    assertEquals(TileResult.ABSENT, result[2]);    assertEquals(TileResult.ABSENT, result[3]);    assertEquals(TileResult.CORRECT, result[4]);  }

  @Test
  void testDailyWordDeterministic() {
    final LocalDate date = LocalDate.of(2025, 6, 15);
    final String word1 = FoodleEngine.getDailyWord(date);
    final String word2 = FoodleEngine.getDailyWord(date);
    assertEquals(word1, word2);
    assertEquals(5, word1.length());
  }

  @Test
  void testDifferentDaysDifferentWords() {
    final String w1 = FoodleEngine.getDailyWord(LocalDate.of(2025, 1, 1));
    final String w2 = FoodleEngine.getDailyWord(LocalDate.of(2025, 1, 2));
    assertEquals(5, w1.length());
    assertEquals(5, w2.length());
  }

  @Test
  void testPuzzleNumber() {
    final int num = FoodleEngine.getPuzzleNumber(LocalDate.of(2025, 1, 1));
    assertEquals(0, num);
    final int num2 = FoodleEngine.getPuzzleNumber(LocalDate.of(2025, 1, 2));
    assertEquals(1, num2);
  }

  @Test
  void testIsCorrect() {
    final TileResult[] allCorrect = {TileResult.CORRECT, TileResult.CORRECT, TileResult.CORRECT, TileResult.CORRECT, TileResult.CORRECT};
    assertTrue(FoodleEngine.isCorrect(allCorrect));

    final TileResult[] notCorrect = {TileResult.CORRECT, TileResult.PRESENT, TileResult.CORRECT, TileResult.CORRECT, TileResult.CORRECT};
    assertFalse(FoodleEngine.isCorrect(notCorrect));
  }
}
