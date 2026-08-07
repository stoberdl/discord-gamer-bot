package com.projects.quiz;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;


public final class QuizLoader {

  
  static final int MAX_OPTIONS = 4;
  static final int MIN_OPTIONS = 2;
  static final int MAX_QUESTIONS = 25;
  
  static final int MIN_QUESTIONS = 10;

  private QuizLoader() {}

  
  public static QuizSet loadPreset(final String name) throws QuizFormatException {
    final String safe = name == null ? "" : name.toLowerCase().replaceAll("[^a-z0-9_-]", "");
    if (safe.isEmpty()) {
      throw new QuizFormatException("no preset name given");
    }
    final Path path = Paths.get(AppPaths.PROJECT_DIR, "data", "quizzes", safe + ".json");
    if (!Files.exists(path)) {
      throw new QuizFormatException("no preset quiz named '" + safe + "'");
    }
    final String raw;
    try {
      raw = Files.readString(path, StandardCharsets.UTF_8);
    } catch (final Exception e) {
      throw new QuizFormatException("could not read preset '" + safe + "': " + e.getMessage());
    }
    return parse(raw);
  }

  
  public static QuizSet parse(final String json) throws QuizFormatException {
    final JsonElement el;
    try {
      el = JsonParser.parseString(json);
    } catch (final Exception e) {
      throw new QuizFormatException("quiz is not valid JSON: " + e.getMessage());
    }
    if (el == null || !el.isJsonObject()) {
      throw new QuizFormatException("quiz must be a JSON object");
    }
    return parse(el.getAsJsonObject());
  }

  
  public static QuizSet parse(final JsonObject root) throws QuizFormatException {
    final String title = optString(root, "title", "Quiz");
    final String description = optString(root, "description", "");

    if (!root.has("questions") || !root.get("questions").isJsonArray()) {
      throw new QuizFormatException("quiz needs a \"questions\" array");
    }
    final JsonArray arr = root.getAsJsonArray("questions");
    if (arr.isEmpty()) {
      throw new QuizFormatException("quiz has no questions");
    }
    if (arr.size() > MAX_QUESTIONS) {
      throw new QuizFormatException("too many questions (max " + MAX_QUESTIONS + ")");
    }

    final List<QuizQuestion> questions = new ArrayList<>();
    for (int i = 0; i < arr.size(); i++) {
      if (!arr.get(i).isJsonObject()) {
        throw new QuizFormatException("question " + (i + 1) + " is not an object");
      }
      questions.add(parseQuestion(arr.get(i).getAsJsonObject(), i + 1));
    }
    if (questions.size() < MIN_QUESTIONS) {
      throw new QuizFormatException(
          "quiz needs at least " + MIN_QUESTIONS + " questions (had " + questions.size() + ")");
    }
    return new QuizSet(title, description, questions);
  }

  private static QuizQuestion parseQuestion(final JsonObject q, final int number)
      throws QuizFormatException {
    final String text = optString(q, "question", "");
    if (text.isBlank()) {
      throw new QuizFormatException("question " + number + " has no \"question\" text");
    }
    if (!q.has("options") || !q.get("options").isJsonArray()) {
      throw new QuizFormatException("question " + number + " needs an \"options\" array");
    }
    final JsonArray optArr = q.getAsJsonArray("options");
    if (optArr.size() < MIN_OPTIONS || optArr.size() > MAX_OPTIONS) {
      throw new QuizFormatException(
          "question " + number + " must have " + MIN_OPTIONS + "-" + MAX_OPTIONS + " options");
    }
    final List<String> options = new ArrayList<>();
    for (final JsonElement o : optArr) {
      options.add(o.getAsString());
    }

    if (!q.has("answer")) {
      throw new QuizFormatException("question " + number + " needs an \"answer\"");
    }
    final int correct = resolveAnswer(q.get("answer"), options.size(), number);
    final String explanation = optString(q, "explanation", "");
    return new QuizQuestion(text, options, correct, explanation);
  }

  
  private static int resolveAnswer(final JsonElement answer, final int optionCount, final int number)
      throws QuizFormatException {
    int idx = -1;
    try {
      idx = answer.getAsInt();
    } catch (final NumberFormatException | UnsupportedOperationException | IllegalStateException ignored) {
      final String s = answer.getAsString().trim();
      if (s.length() == 1 && Character.isLetter(s.charAt(0))) {
        idx = Character.toUpperCase(s.charAt(0)) - 'A';
      } else {
        try {
          idx = Integer.parseInt(s);
        } catch (final NumberFormatException e) {
          idx = -1;
        }
      }
    }
    if (idx < 0 || idx >= optionCount) {
      throw new QuizFormatException(
          "question " + number + " has an answer outside its options (0-" + (optionCount - 1)
              + " or A-" + (char) ('A' + optionCount - 1) + ")");
    }
    return idx;
  }

  private static String optString(final JsonObject obj, final String key, final String fallback) {
    if (obj.has(key) && !obj.get(key).isJsonNull()) {
      return obj.get(key).getAsString();
    }
    return fallback;
  }
}
