package com.projects.quiz;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import org.junit.jupiter.api.Test;

class QuizManagerTest {

  private static QuizSet oneQuestion() {
    return new QuizSet("T", "D",
        List.of(new QuizQuestion("Q?", List.of("a", "b"), 0, "")));
  }

  @Test
  void registerReturnsRetrievableId() {
    final String id = QuizManager.register(oneQuestion());
    assertNotNull(QuizManager.get(id));
    assertEquals("T", QuizManager.get(id).title());
  }

  @Test
  void registerGivesUniqueIds() {
    assertNotEquals(QuizManager.register(oneQuestion()), QuizManager.register(oneQuestion()));
  }

  @Test
  void sessionsAreKeyedPerUser() {
    final String id = QuizManager.register(oneQuestion());
    final QuizSession a = QuizManager.startSession(id, "userA");
    final QuizSession b = QuizManager.startSession(id, "userB");
    assertNotNull(a);
    assertNotNull(b);
    a.submit(0);    assertEquals(1, QuizManager.session(id, "userA").correct());
    assertEquals(0, QuizManager.session(id, "userB").correct());
    assertSame(a, QuizManager.session(id, "userA"));
  }

  @Test
  void startSessionOnExpiredQuizReturnsNull() {
    assertNull(QuizManager.startSession("nope-not-real", "userA"));
  }

  @Test
  void updateCertNounReplacesTitleOnRegisteredQuiz() {
    final String id = QuizManager.register(oneQuestion());
    final QuizSet updated = QuizManager.updateCertNoun(id, "[text kept private]");
    assertNotNull(updated);
    assertEquals("[text kept private]", updated.certNoun());
    assertEquals("[text kept private]", QuizManager.get(id).certNoun());
  }

  @Test
  void updateCertNounOnExpiredQuizReturnsNull() {
    assertNull(QuizManager.updateCertNoun("nope-not-real", "Whatever"));
  }

  @Test
  void endSessionClearsIt() {
    final String id = QuizManager.register(oneQuestion());
    QuizManager.startSession(id, "userC");
    QuizManager.endSession(id, "userC");
    assertNull(QuizManager.session(id, "userC"));
  }
}
