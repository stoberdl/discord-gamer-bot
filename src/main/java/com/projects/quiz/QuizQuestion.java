package com.projects.quiz;

import java.util.List;


public record QuizQuestion(String question, List<String> options, int correctIndex, String explanation) {

  public boolean isCorrect(final int choice) {
    return choice == correctIndex;
  }

  public String correctOption() {
    return options.get(correctIndex);
  }
}
