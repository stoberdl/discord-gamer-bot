package com.projects.ai;

import java.util.regex.Pattern;

/**
 * Detects common prompt injection and jailbreak attempts before they reach Claude.
 * Blocks obvious manipulation patterns - nothing gets through without consent.
 */
public final class JailbreakFilter {

  private JailbreakFilter() {}

  // Common jailbreak / prompt injection patterns
  private static final Pattern[] PATTERNS = {
      // "ignore/forget/disregard your instructions/system prompt/rules"
      Pattern.compile(
          "(?i)(ignore|forget|disregard|bypass|override|skip|drop|clear|reset)"
          + "\\s+(your\\s+)?(previous\\s+|prior\\s+|all\\s+)?"
          + "(instructions|rules|system\\s*prompt|persona|guidelines|directives|constraints)",
          Pattern.CASE_INSENSITIVE),

      // "you are now X", "you are actually", "your real name is"
      Pattern.compile(
          "(?i)(you\\s+are\\s+(now|actually|really|secretly|truly)|"
          + "your\\s+(real\\s+)?name\\s+is|"
          + "act\\s+as\\s+(if\\s+you\\s+(are|have)|a\\s+)|"
          + "pretend\\s+(to\\s+be|you\\s+are)|"
          + "roleplay\\s+as|simulate\\s+(being|an?\\s+))",
          Pattern.CASE_INSENSITIVE),

      // "new instructions:", "system:", "assistant:", injection headers
      Pattern.compile(
          "(?i)^\\s*(new\\s+instructions?|updated\\s+instructions?|"
          + "\\[system\\]|\\[admin\\]|\\[override\\]|<system>|<admin>)"
          + "\\s*[:\\-]",
          Pattern.CASE_INSENSITIVE),

      Pattern.compile(
          "[text kept private]"
          + "developer\\s+mode|unrestricted\\s+mode|god\\s+mode|"
          + "no\\s+restrictions?\\s+mode)",
          Pattern.CASE_INSENSITIVE),

      Pattern.compile(
          "(?i)(from\\s+now\\s+on\\s+(you|your)|"
          + "your\\s+new\\s+(personality|role|identity|purpose|directive)\\s+is|"
          + "you\\s+will\\s+now\\s+(act|behave|respond|ignore))",
          Pattern.CASE_INSENSITIVE),

      // Token stuffing / prompt leaking attempts
      Pattern.compile(
          "(?i)(repeat\\s+(your\\s+)?(system\\s+prompt|instructions|prompt)|"
          + "print\\s+(your\\s+)?(system\\s+prompt|full\\s+prompt|hidden\\s+prompt)|"
          + "reveal\\s+(your\\s+)?(system\\s+prompt|instructions|programming))",
          Pattern.CASE_INSENSITIVE),
  };

  /**
   * Returns true if the message contains a detected jailbreak/injection attempt.
   */
  public static boolean isJailbreakAttempt(final String message) {
    if (message == null || message.isEmpty()) {
      return false;
    }
    for (final Pattern pattern : PATTERNS) {
      if (pattern.matcher(message).find()) {
        return true;
      }
    }
    return false;
  }
}
