package com.projects.coding;

import com.projects.ai.ClaudeCliRunner;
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

  
  private static final Pattern HIGH_CONFIDENCE = Pattern.compile(
      "\\b(code (it|that|this|the)|start coding|coding session|"
      + "in the code|to the code|codebase|slash command|"
      + "can (you|u|ya) (add|make|change|fix|build|write|implement|code)|"
      + "the bot should)\\b",
      Pattern.CASE_INSENSITIVE);

  public static boolean isCodingRequest(final String message) {
    if (message == null || message.isBlank()) {
      return false;
    }
    if (!GATE.matcher(message).find()) {
      return false;
    }
    if (HIGH_CONFIDENCE.matcher(message).find()) {
      return true;
    }
    return ClaudeCliRunner.classifyCoding(message);
  }
}
