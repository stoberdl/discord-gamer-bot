package com.projects.quiz;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class QuizCertificateTest {

  
  private static QuizSession sessionScoring(final String title, final int total, final int correct) {
    return sessionScoring(title, null, total, correct);
  }

  
  private static QuizSession sessionScoring(final String title, final String certNoun,
      final int total, final int correct) {
    final List<QuizQuestion> qs = new ArrayList<>();
    for (int i = 0; i < total; i++) {
      qs.add(new QuizQuestion("Q" + i, List.of("a", "b"), 0, ""));
    }
    final QuizSession s = new QuizSession(new QuizSet(title, "D", qs).withCertNoun(certNoun));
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
    final QuizSession s =
        sessionScoring("[text kept private]", "[text kept private]", 24, 22);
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
    assertEquals("Certified Graduate", p.get("heading").getAsString());
  }

  @Test
  void headingUsesTheComputedNoun() {
    assertEquals("[text kept private]", QuizCertificate.heading("[text kept private]"));
    assertEquals("Certified Summoner", QuizCertificate.heading("Summoner"));
  }

  @Test
  void headingFallsBackWhenNoNoun() {
    assertEquals("Certified Graduate", QuizCertificate.heading((String) null));
    assertEquals("Certified Graduate", QuizCertificate.heading("   "));
  }

  @Test
  void validateTitleInputTitleCasesEachWord() {
    assertEquals("[text kept private]", QuizCertificate.validateTitleInput("[text kept private]"));
    assertEquals("Norse Mythology", QuizCertificate.validateTitleInput("norse Mythology"));
    assertEquals("League Of LoL", QuizCertificate.validateTitleInput("league of LoL"));
    assertEquals("Roman History", QuizCertificate.validateTitleInput("  roman   history  "));
  }

  @Test
  void validateTitleInputRejectsBlank() {
    assertNull(QuizCertificate.validateTitleInput(null));
    assertNull(QuizCertificate.validateTitleInput(""));
    assertNull(QuizCertificate.validateTitleInput("   "));
  }

  @Test
  void validatedTitleFeedsCertificateHeading() {
    final String noun = QuizCertificate.validateTitleInput("[text kept private]");
    assertEquals("[text kept private]", QuizCertificate.heading(noun));
  }

  @Test
  void certNounExtractedFromRequestPhrase() {
    assertEquals("French Revolution",
        QuizCertificate.certNounFromRequest("give me a quiz on the french revolution"));
    assertEquals("Roman History",
        QuizCertificate.certNounFromRequest("quiz me about roman history"));
    assertEquals("League of Legends",
        QuizCertificate.certNounFromRequest("league of legends quiz"));
    assertEquals("Norse Mythology",
        QuizCertificate.certNounFromRequest("start a quiz covering norse mythology"));
    assertEquals("Wow Mythic Plus",
        QuizCertificate.certNounFromRequest("can you make a wow mythic plus quiz"));
  }

  @Test
  void certNounFromRequestFallsBackToNull() {
    assertNull(QuizCertificate.certNounFromRequest(null));
    assertNull(QuizCertificate.certNounFromRequest("give me a quiz"));
    assertNull(QuizCertificate.certNounFromRequest("!!!"));
  }
}
