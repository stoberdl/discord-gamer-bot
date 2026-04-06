package com.projects.foodle;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FoodleWordList {
  private static final Logger logger = LoggerFactory.getLogger(FoodleWordList.class);
  private static final List<String> ANSWERS;
  private static final Set<String> VALID_GUESSES;

  static {
    ANSWERS = loadResource("foodle_answers.txt");
    final Set<String> guesses = loadResource("foodle_valid_guesses.txt").stream()
        .map(String::toLowerCase)
        .collect(Collectors.toSet());
    ANSWERS.forEach(a -> guesses.add(a.toLowerCase()));
    VALID_GUESSES = Collections.unmodifiableSet(guesses);
    logger.info("Loaded {} answers and {} valid guesses for Foodle", ANSWERS.size(), VALID_GUESSES.size());
  }

  private FoodleWordList() {}

  public static List<String> getAnswers() {
    return ANSWERS;
  }

  public static boolean isValidGuess(final String word) {
    return word != null && VALID_GUESSES.contains(word.toLowerCase());
  }

  public static int getAnswerCount() {
    return ANSWERS.size();
  }

  private static List<String> loadResource(final String filename) {
    try (final var is = FoodleWordList.class.getClassLoader().getResourceAsStream(filename)) {
      if (is == null) {
        logger.error("Resource not found: {}", filename);
        return List.of();
      }
      return new BufferedReader(new InputStreamReader(is))
          .lines()
          .map(String::trim)
          .filter(line -> !line.isEmpty())
          .map(String::toLowerCase)
          .collect(Collectors.toList());
    } catch (final Exception e) {
      logger.error("Failed to load {}", filename, e);
      return List.of();
    }
  }
}
