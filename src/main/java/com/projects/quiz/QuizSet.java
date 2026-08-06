package com.projects.quiz;

import java.util.List;


public record QuizSet(String title, String description, String certNoun,
    List<QuizQuestion> questions) {

  
  public QuizSet(final String title, final String description,
      final List<QuizQuestion> questions) {
    this(title, description, null, questions);
  }

  
  public QuizSet withCertNoun(final String noun) {
    return new QuizSet(title, description, noun, questions);
  }

  public int size() {
    return questions.size();
  }
}
