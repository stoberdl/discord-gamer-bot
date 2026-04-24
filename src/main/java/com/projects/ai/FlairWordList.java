package com.projects.ai;

import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;


public final class FlairWordList {

  private static final List<String> words = new CopyOnWriteArrayList<>();
  private static final Random random = new Random();
  private static final int MAX_WORDS = 100;
  // Matches "flair" case-insensitively as a whole token (not mid-word)
  private static final Pattern FLAIR_PATTERN =
      Pattern.compile("(?i)\\bflair\\b");

  private FlairWordList() {}

  
  public static boolean addWord(final String word) {
    if (words.size() >= MAX_WORDS) {
      return false;
    }
    // Case-insensitive duplicate check
    for (final String existing : words) {
      if (existing.equalsIgnoreCase(word)) {
        return false;
      }
    }
    words.add(word);
    return true;
  }

  /** Returns the current word count. */
  public static int size() {
    return words.size();
  }

  /**
   * Replaces every occurrence of "flair" in {@code text} with a random word from the list.
   * If the list is empty, the text is returned unchanged.
   */
  public static String applySubstitution(final String text) {
    if (text == null || words.isEmpty()) {
      return text;
    }
    final List<String> snapshot = List.copyOf(words);
    return FLAIR_PATTERN.matcher(text).replaceAll(mr -> snapshot.get(random.nextInt(snapshot.size())));
  }
}
