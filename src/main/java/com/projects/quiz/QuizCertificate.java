package com.projects.quiz;

import com.google.gson.JsonObject;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;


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

  
  private static final Map<String, String> TOPIC_NOUNS = new LinkedHashMap<>();

  static {
    TOPIC_NOUNS.put("[text kept private]", "[text kept private]");
    TOPIC_NOUNS.put("[text kept private]", "[text kept private]");
    TOPIC_NOUNS.put("league of legends", "Summoner");
    TOPIC_NOUNS.put("league", "Summoner");
    TOPIC_NOUNS.put("history", "Historian");
    TOPIC_NOUNS.put("geography", "Geographer");
    TOPIC_NOUNS.put("science", "Scientist");
    TOPIC_NOUNS.put("math", "Mathematician");
    TOPIC_NOUNS.put("music", "Musician");
    TOPIC_NOUNS.put("film", "Cinephile");
    TOPIC_NOUNS.put("movie", "Cinephile");
    TOPIC_NOUNS.put("food", "Foodie");
    TOPIC_NOUNS.put("cooking", "Foodie");
    TOPIC_NOUNS.put("gaming", "Gamer");
    TOPIC_NOUNS.put("game", "Gamer");
  }

  
  private static final String FALLBACK_NOUN = "Expert";

  
  static String heading(final QuizSet set) {
    return heading(set == null ? null : set.certNoun(), set == null ? null : set.title());
  }

  
  static String heading(final String certNoun, final String title) {
    return "Certified " + personNoun(certNoun, title);
  }

  private static String personNoun(final String certNoun, final String title) {
    if (certNoun != null && !certNoun.isBlank()) {
      return oneWord(certNoun);
    }
    final String t = title == null ? "" : title.toLowerCase(Locale.ROOT);
    for (final Map.Entry<String, String> e : TOPIC_NOUNS.entrySet()) {
      if (t.contains(e.getKey())) {
        return e.getValue();
      }
    }
    return FALLBACK_NOUN;
  }

  
  private static String oneWord(final String raw) {
    final String first = raw.trim().split("\\s+")[0];
    if (first.isEmpty()) {
      return FALLBACK_NOUN;
    }
    return Character.toUpperCase(first.charAt(0)) + first.substring(1).toLowerCase(Locale.ROOT);
  }
}
