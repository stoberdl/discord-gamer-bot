package com.projects.coding;

import java.util.regex.Pattern;


public final class CodingClassifier {

  private CodingClassifier() {}

  
  private static final Pattern GATE = Pattern.compile(
      "\\b(add|adds|adding|fix|fixes|fixing|change|changes|changing|refactor|implement|"
      + "create|build|write|update|remove|delete|rename|wire|hook up|support|"
      + "replace|replacing|swap|swapping|rewrite|redesign|rework|overhaul|redo|"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "code (it|that|this|the|something|a)|start coding|coding session|"
      + "[text kept private]"
      + "new (command|feature|button|listener))\\b",
      Pattern.CASE_INSENSITIVE);

  public static boolean isCodingRequest(final String message) {
    if (message == null || message.isBlank()) {
      return false;
    }
    return GATE.matcher(message).find();
  }
}
