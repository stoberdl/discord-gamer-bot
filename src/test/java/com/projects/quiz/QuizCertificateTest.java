package com.projects.quiz;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class QuizCertificateTest {

  
  private static QuizSession sessionScoring(final String title, final int total, final int correct) {
    final List<QuizQuestion> qs = new ArrayList<>();
    for (int i = 0; i < total; i++) {
      qs.add(new QuizQuestion("Q" + i, List.of("a", "b"), 0, ""));
    }
    final QuizSession s = new QuizSession(new QuizSet(title, "D", qs));
    for (int i = 0; i < total; i++) {
      s.submit(i < correct ? 0 : 1);      s.advance();
    }
    return s;
  }

  @Test
  void eligibleAtExactly80PercentAnd10Questions() {
    assertTrue(QuizCertificate.isEligible(sessionScoring("T", 10, 8)));  }

  @Test
  void notEligibleBelow80Percent() {
    assertFalse(QuizCertificate.isEligible(sessionScoring("T", 10, 7)));  }

  @Test
  void notEligibleUnderTenQuestionsEvenIfPerfect() {
    assertFalse(QuizCertificate.isEligible(sessionScoring("T", 9, 9)));  }

  @Test
  void eligibleOnLongHighScore() {
    assertTrue(QuizCertificate.isEligible(sessionScoring("T", 24, 22)));  }

  @Test
  void percentRounds() {
    assertEquals(92, QuizCertificate.percent(sessionScoring("T", 24, 22)));
    assertEquals(80, QuizCertificate.percent(sessionScoring("T", 10, 8)));
  }

  @Test
  void payloadHasCertificateFields() {
    final QuizSession s = sessionScoring("[text kept private]", 24, 22);
    final JsonObject p = QuizCertificate.payload("Island2", "https://cdn/avatar.png", s);
    assertEquals("certificate", p.get("template").getAsString());
    assertEquals("Island2", p.get("recipient").getAsString());
    assertEquals("https://cdn/avatar.png", p.get("avatar_url").getAsString());
    assertEquals("22/24 (92%)", p.get("score_text").getAsString());
    assertEquals("[text kept private]", p.get("heading").getAsString());
    assertTrue(p.has("date"));
    assertTrue(p.has("color"));
  }

  @Test
  void payloadOmitsBlankAvatar() {
    final QuizSession s = sessionScoring("Trivia", 10, 10);
    final JsonObject p = QuizCertificate.payload("Nobody", "", s);
    assertFalse(p.has("avatar_url"));
    assertEquals("Certified Expert", p.get("heading").getAsString());
  }

  @Test
  void headingDerivesPersonNounFromTitle() {
    assertEquals("Certified Summoner", QuizCertificate.heading(null, "League Jungle Trivia"));
    assertEquals("[text kept private]",
        QuizCertificate.heading(null, "[text kept private]"));
    assertEquals("Certified Historian", QuizCertificate.heading(null, "World History 101"));
    assertEquals("Certified Expert", QuizCertificate.heading(null, "Random Pub Trivia"));
  }

  @Test
  void explicitCertNounWinsAndIsNormalizedToOneTitleCasedWord() {
    assertEquals("Certified Chef",
        QuizCertificate.heading("chef", "League of Legends Cooking Trivia"));
    assertEquals("Certified Sommelier",
        QuizCertificate.heading("  sommelier of wines ", "Wine Tasting"));
    assertEquals("Certified Summoner", QuizCertificate.heading("  ", "League Trivia"));
  }
}
