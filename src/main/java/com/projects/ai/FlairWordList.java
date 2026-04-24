package com.projects.ai;

import com.projects.readycheck.SupabasePersistence;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds the server's custom flair-substitution word list.
 * Words are persisted to Supabase and replace "flair" in AI responses at send time.
 */
public final class FlairWordList {

  private static final Logger logger = LoggerFactory.getLogger(FlairWordList.class);
  private static final List<String> words = new CopyOnWriteArrayList<>();
  private static final Random random = new Random();
  private static final int MAX_WORDS = 100;
  // Matches "flair" case-insensitively as a whole token (not mid-word)
  private static final Pattern FLAIR_PATTERN =
      Pattern.compile("(?i)\\bflair\\b");

  private FlairWordList() {}

  /** Load words from Supabase into the in-memory list. Call once on bot startup. */
  public static void loadFromDatabase() {
    try {
      List<String> loaded = SupabasePersistence.loadFlairWords();
      words.clear();
      words.addAll(loaded);
      logger.info("Loaded {} flair words from database", words.size());
    } catch (Exception e) {
      logger.error("Failed to load flair words from database: {}", e.getMessage(), e);
    }
  }

  /**
   * Adds a word to the list and persists it to Supabase.
   *
   * @param word the word to add (caller must pre-trim)
   * @return true if added, false if duplicate or list full
   */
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
    SupabasePersistence.saveFlairWord(word);
    return true;
  }

  /**
   * Removes a word from the list (case-insensitive) and deletes it from Supabase.
   *
   * @param word the word to remove
   * @return true if removed, false if not found
   */
  public static boolean removeWord(final String word) {
    // Find the exact-case version stored in the list
    String toRemove = null;
    for (final String existing : words) {
      if (existing.equalsIgnoreCase(word)) {
        toRemove = existing;
        break;
      }
    }
    if (toRemove == null) {
      return false;
    }
    words.remove(toRemove);
    SupabasePersistence.deleteFlairWord(toRemove);
    return true;
  }

  /** Returns an unmodifiable snapshot of the current word list. */
  public static List<String> getWords() {
    return List.copyOf(words);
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
