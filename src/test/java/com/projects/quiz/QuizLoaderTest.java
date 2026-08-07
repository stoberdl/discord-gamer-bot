package com.projects.quiz;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class QuizLoaderTest {

  
  private static String filler(final int n) {
    final StringBuilder sb = new StringBuilder();
    for (int i = 0; i < n; i++) {
      if (i > 0) {
        sb.append(',');
      }
      sb.append("{\"question\":\"F").append(i).append("?\",\"options\":[\"x\",\"y\"],\"answer\":0}");
    }
    return sb.toString();
  }

  @Test
  void parsesInlineQuizWithLetterAnswer() throws Exception {
    final String json = "{\"title\":\"T\",\"description\":\"D\",\"questions\":["
        + "{\"question\":\"Q1?\",\"options\":[\"a\",\"b\",\"c\"],\"answer\":\"B\","
        + "\"explanation\":\"because\"}," + filler(9) + "]}";
    final QuizSet set = QuizLoader.parse(json);
    assertEquals("T", set.title());
    assertEquals("D", set.description());
    assertNull(set.certNoun());    assertEquals(10, set.size());
    final QuizQuestion q = set.questions().get(0);
    assertEquals(1, q.correctIndex());
    assertEquals("b", q.correctOption());
    assertTrue(q.isCorrect(1));
    assertFalse(q.isCorrect(0));
    assertEquals("because", q.explanation());
  }

  
  @Test
  void inlineCertNounIsIgnored() throws Exception {
    final String json = "{\"title\":\"Norse Myth\",\"certNoun\":\"Viking\",\"questions\":["
        + filler(10) + "]}";
    final QuizSet set = QuizLoader.parse(json);
    assertNull(set.certNoun());
    assertEquals("Certified Graduate", QuizCertificate.heading(set));
  }

  @Test
  void parsesInlineQuizWithNumericIndexAnswer() throws Exception {
    final String json = "{\"questions\":[" + filler(10) + "]}";
    final QuizSet set = QuizLoader.parse(json);
    assertEquals("Quiz", set.title());    assertEquals(0, set.questions().get(0).correctIndex());
  }

  @Test
  void lowercaseLetterAnswerWorks() throws Exception {
    final String json = "{\"questions\":["
        + "{\"question\":\"Q?\",\"options\":[\"x\",\"y\",\"z\",\"w\"],\"answer\":\"d\"},"
        + filler(9) + "]}";
    final QuizSet set = QuizLoader.parse(json);
    assertEquals(3, set.questions().get(0).correctIndex());
  }

  @Test
  void rejectsMissingQuestionsArray() {
    assertThrows(QuizFormatException.class, () -> QuizLoader.parse("{\"title\":\"x\"}"));
  }

  @Test
  void rejectsEmptyQuestions() {
    assertThrows(QuizFormatException.class, () -> QuizLoader.parse("{\"questions\":[]}"));
  }

  
  @Test
  void rejectsTooFewQuestions() {
    final String json = "{\"questions\":[" + filler(QuizLoader.MIN_QUESTIONS - 1) + "]}";
    assertThrows(QuizFormatException.class, () -> QuizLoader.parse(json));
  }

  @Test
  void rejectsAnswerOutOfRange() {
    final String json = """
        {"questions":[{"question":"Q?","options":["a","b"],"answer":5}]}""";
    assertThrows(QuizFormatException.class, () -> QuizLoader.parse(json));
  }

  @Test
  void rejectsLetterAnswerOutOfRange() {
    final String json = """
        {"questions":[{"question":"Q?","options":["a","b"],"answer":"C"}]}""";
    assertThrows(QuizFormatException.class, () -> QuizLoader.parse(json));
  }

  @Test
  void rejectsTooFewOptions() {
    final String json = """
        {"questions":[{"question":"Q?","options":["a"],"answer":0}]}""";
    assertThrows(QuizFormatException.class, () -> QuizLoader.parse(json));
  }

  @Test
  void rejectsTooManyOptions() {
    final String json = """
        {"questions":[{"question":"Q?","options":["a","b","c","d","e"],"answer":0}]}""";
    assertThrows(QuizFormatException.class, () -> QuizLoader.parse(json));
  }

  @Test
  void rejectsMissingQuestionText() {
    final String json = """
        {"questions":[{"options":["a","b"],"answer":0}]}""";
    assertThrows(QuizFormatException.class, () -> QuizLoader.parse(json));
  }

  @Test
  void rejectsInvalidJson() {
    assertThrows(QuizFormatException.class, () -> QuizLoader.parse("not json {"));
  }

  @Test
  void unknownPresetThrows() {
    assertThrows(QuizFormatException.class, () -> QuizLoader.loadPreset("does-not-exist"));
  }

  @Test
  void blankPresetNameThrows() {
    assertThrows(QuizFormatException.class, () -> QuizLoader.loadPreset("   "));
  }

  @Test
  void x() throws Exception {
    final QuizSet set = QuizLoader.loadPreset("[text kept private]");
    assertTrue(set.size() >= QuizLoader.MIN_QUESTIONS,
        "preset must meet the " + QuizLoader.MIN_QUESTIONS + "-question floor");
    assertFalse(set.title().isBlank());
    for (final QuizQuestion q : set.questions()) {
      assertFalse(q.question().isBlank());
      assertTrue(q.options().size() >= QuizLoader.MIN_OPTIONS
          && q.options().size() <= QuizLoader.MAX_OPTIONS);
      assertTrue(q.correctIndex() >= 0 && q.correctIndex() < q.options().size(),
          "correctIndex must point at a real option");
    }
  }

  
  @Test
  void x() throws Exception {
    final QuizSet set = QuizLoader.loadPreset("[text kept private]");
    assertNull(set.certNoun());
    assertEquals("Certified Graduate", QuizCertificate.heading(set));
  }

  
  @Test
  void x() throws Exception {
    final QuizSet set = QuizLoader.loadPreset("[text kept private]");
    for (final QuizQuestion q : set.questions()) {
      int min = Integer.MAX_VALUE;
      int max = 0;
      for (final String opt : q.options()) {
        min = Math.min(min, opt.length());
        max = Math.max(max, opt.length());
      }
      assertTrue(max <= min * 1.7,
          "options should be similar length (min=" + min + ", max=" + max + "): " + q.question());
    }
  }
}
