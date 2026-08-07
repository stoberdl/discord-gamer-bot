package com.projects.quiz;

import com.google.gson.JsonObject;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;


public final class QuizCertificate {

  public static final int MIN_QUESTIONS = 10;
  public static final int PASS_PERCENT = 80;

  private static final DateTimeFormatter DATE_FMT =
      DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH);
  private static final String ACCENT = "#c9a227";
  private QuizCertificate() {}

  
  public static boolean isEligible(final QuizSession session) {
    final int total = session.total();
    return total >= MIN_QUESTIONS && session.correct() * 100 >= total * PASS_PERCENT;
  }

  public static int percent(final QuizSession session) {
    final int total = session.total();
    return total == 0 ? 0 : (int) Math.round(100.0 * session.correct() / total);
  }

  
  public static JsonObject payload(final String recipientName, final String avatarUrl,
      final QuizSession session) {
    final QuizSet set = session.set();
    final String title = set.title();
    final JsonObject cmd = new JsonObject();
    cmd.addProperty("template", "certificate");
    cmd.addProperty("heading", heading(set));
    cmd.addProperty("title", title);
    cmd.addProperty("recipient", recipientName);
    if (avatarUrl != null && !avatarUrl.isBlank()) {
      cmd.addProperty("avatar_url", avatarUrl);
    }
    cmd.addProperty("score_text",
        session.correct() + "/" + session.total() + " (" + percent(session) + "%)");
    cmd.addProperty("date", LocalDate.now().format(DATE_FMT));
    cmd.addProperty("footer", "Member9 · Gamer-Bot");
    cmd.addProperty("color", ACCENT);
    return cmd;
  }

  
  private static final String FALLBACK_NOUN = "Graduate";

  
  private static final Set<String> QUIZ_WORDS =
      Set.of("quiz", "quizzes", "quizz", "trivia", "test", "tests", "exam");

  
  private static final Set<String> FILLERS = Set.of(
      "give", "gimme", "me", "us", "a", "an", "the", "please", "pls", "plz", "can", "could",
      "would", "will", "you", "make", "made", "making", "start", "started", "create", "creating",
      "generate", "gen", "do", "run", "launch", "set", "up", "some", "another", "new", "one",
      "hey", "yo", "member9", "bot", "i", "we", "want", "wanna", "need", "lets", "let", "get",
      "got", "how", "today", "now");

  
  private static final Set<String> LEAD_PREPS = Set.of(
      "about", "on", "regarding", "covering", "over", "concerning", "re", "with", "involving",
      "around", "of", "for", "to", "in", "into");

  
  private static final Set<String> SMALL_WORDS =
      Set.of("of", "and", "the", "a", "an", "in", "on", "to", "for", "with", "or");

  
  static String heading(final QuizSet set) {
    return heading(set == null ? null : set.certNoun());
  }

  
  static String heading(final String certNoun) {
    if (certNoun == null || certNoun.isBlank()) {
      return "Certified " + FALLBACK_NOUN;
    }
    return "Certified " + certNoun.trim();
  }

  
  public static String validateTitleInput(final String raw) {
    if (raw == null) {
      return null;
    }
    final String trimmed = raw.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    final String[] tok = trimmed.split("\\s+");
    final StringBuilder sb = new StringBuilder();
    for (final String w : tok) {
      if (w.isEmpty()) {
        continue;
      }
      if (sb.length() > 0) {
        sb.append(' ');
      }
      sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
    }
    return sb.length() == 0 ? null : sb.toString();
  }

  
  public static String certNounFromRequest(final String request) {
    if (request == null) {
      return null;
    }
    final String norm = request.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").trim();
    if (norm.isEmpty()) {
      return null;
    }
    final List<String> words = new ArrayList<>(Arrays.asList(norm.split("\\s+")));

    int qi = -1;
    for (int i = 0; i < words.size(); i++) {
      if (QUIZ_WORDS.contains(words.get(i))) {
        qi = i;
        break;
      }
    }

    List<String> span = words;
    if (qi >= 0) {
      final List<String> after = words.subList(qi + 1, words.size());
      span = hasContent(after) ? after : words.subList(0, qi);
    }

    final List<String> topic = trimEdges(span);
    if (topic.isEmpty()) {
      return null;
    }
    final List<String> capped = topic.size() > 6 ? topic.subList(0, 6) : topic;
    return titleCase(capped);
  }

  
  private static boolean hasContent(final List<String> words) {
    for (final String w : words) {
      if (isContent(w)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isContent(final String w) {
    return !w.isEmpty() && !FILLERS.contains(w) && !LEAD_PREPS.contains(w)
        && !QUIZ_WORDS.contains(w) && !SMALL_WORDS.contains(w);
  }

  
  private static List<String> trimEdges(final List<String> span) {
    int start = 0;
    int end = span.size();
    while (start < end && !isContent(span.get(start))) {
      start++;
    }
    while (end > start && isTailNoise(span.get(end - 1))) {
      end--;
    }
    return new ArrayList<>(span.subList(start, end));
  }

  private static boolean isTailNoise(final String w) {
    return FILLERS.contains(w) || LEAD_PREPS.contains(w)
        || QUIZ_WORDS.contains(w) || SMALL_WORDS.contains(w);
  }

  private static String titleCase(final List<String> words) {
    final StringBuilder sb = new StringBuilder();
    for (int i = 0; i < words.size(); i++) {
      final String w = words.get(i);
      if (sb.length() > 0) {
        sb.append(' ');
      }
      if (i > 0 && SMALL_WORDS.contains(w)) {
        sb.append(w);
      } else {
        sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
      }
    }
    return sb.toString();
  }
}
