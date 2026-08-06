package com.projects.quiz;

import com.google.gson.JsonObject;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;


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
    final String title = session.set().title();
    final JsonObject cmd = new JsonObject();
    cmd.addProperty("template", "certificate");
    cmd.addProperty("heading", heading(title));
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

  
  static String heading(final String title) {
    final String t = title == null ? "" : title.toLowerCase(Locale.ROOT);
    return t.contains("[text kept private]") ? "[text kept private]"
        : "Certificate of Completion";
  }
}
