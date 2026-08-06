package com.projects.quiz;

import java.util.List;


public record QuizSet(String title, String description, List<QuizQuestion> questions) {

  public int size() {
    return questions.size();
  }
}
