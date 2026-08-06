package com.projects.quiz;


public final class QuizSession {

  private final QuizSet set;
  private int index;  private int correct;
  private boolean answered;  private int lastChoice = -1;

  public QuizSession(final QuizSet set) {
    this.set = set;
  }

  public QuizSet set() {
    return set;
  }

  public QuizQuestion current() {
    return set.questions().get(index);
  }

  
  public int number() {
    return index + 1;
  }

  public int total() {
    return set.size();
  }

  public int correct() {
    return correct;
  }

  public boolean answered() {
    return answered;
  }

  public int lastChoice() {
    return lastChoice;
  }

  public boolean isLastQuestion() {
    return index >= set.size() - 1;
  }

  public boolean isFinished() {
    return index >= set.size();
  }

  
  public boolean submit(final int choice) {
    if (answered) {
      return current().isCorrect(lastChoice);
    }
    answered = true;
    lastChoice = choice;
    final boolean ok = current().isCorrect(choice);
    if (ok) {
      correct++;
    }
    return ok;
  }

  
  public void advance() {
    if (index < set.size()) {
      index++;
      answered = false;
      lastChoice = -1;
    }
  }
}
