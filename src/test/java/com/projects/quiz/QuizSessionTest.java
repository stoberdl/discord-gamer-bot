package com.projects.quiz;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class QuizSessionTest {

  private static QuizSet twoQuestions() {
    return new QuizSet("T", "D", List.of(
        new QuizQuestion("Q1?", List.of("a", "b"), 1, "e1"),
        new QuizQuestion("Q2?", List.of("x", "y", "z"), 0, "e2")));
  }

  @Test
  void startsOnFirstQuestionUnanswered() {
    final QuizSession s = new QuizSession(twoQuestions());
    assertEquals(1, s.number());
    assertEquals(2, s.total());
    assertEquals(0, s.correct());
    assertFalse(s.answered());
    assertFalse(s.isLastQuestion());
    assertFalse(s.isFinished());
    assertEquals("Q1?", s.current().question());
  }

  @Test
  void correctAnswerScores() {
    final QuizSession s = new QuizSession(twoQuestions());
    assertTrue(s.submit(1));
    assertEquals(1, s.correct());
    assertTrue(s.answered());
    assertEquals(1, s.lastChoice());
  }

  @Test
  void wrongAnswerDoesNotScore() {
    final QuizSession s = new QuizSession(twoQuestions());
    assertFalse(s.submit(0));
    assertEquals(0, s.correct());
    assertEquals(0, s.lastChoice());
  }

  @Test
  void submitIsIdempotent() {
    final QuizSession s = new QuizSession(twoQuestions());
    assertTrue(s.submit(1));    assertTrue(s.submit(0));
    assertEquals(1, s.correct());
    assertEquals(1, s.lastChoice());
  }

  @Test
  void advanceMovesToNextQuestionAndResetsAnswered() {
    final QuizSession s = new QuizSession(twoQuestions());
    s.submit(1);
    s.advance();
    assertEquals(2, s.number());
    assertTrue(s.isLastQuestion());
    assertFalse(s.answered());
    assertEquals(-1, s.lastChoice());
    assertEquals("Q2?", s.current().question());
  }

  @Test
  void fullRunChainsAndTallies() {
    final QuizSession s = new QuizSession(twoQuestions());
    assertTrue(s.submit(1));    assertFalse(s.isFinished());
    s.advance();
    assertTrue(s.submit(0));    s.advance();
    assertTrue(s.isFinished());
    assertEquals(2, s.correct());
    assertEquals(2, s.total());
  }

  @Test
  void advancePastEndStaysFinished() {
    final QuizSession s = new QuizSession(twoQuestions());
    s.advance();
    s.advance();
    assertTrue(s.isFinished());
    s.advance();    assertTrue(s.isFinished());
  }
}
