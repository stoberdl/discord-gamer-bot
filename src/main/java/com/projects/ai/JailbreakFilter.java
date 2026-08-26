package com.projects.ai;

import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Detects common prompt injection and jailbreak attempts before they reach Claude.
 * Blocks obvious manipulation patterns - nothing gets through without consent.
 *
 * <p>Every pattern carries a short label so a trip can say WHICH rule fired, not just that one
 * did. The label is what gets logged to the logs channel when a message is refused.
 */
public final class JailbreakFilter {

  private JailbreakFilter() {}

  /** A named detection rule: the label is the human-readable reason a message was refused. */
  private record Rule(String label, Pattern pattern) {}

  // Common jailbreak / prompt injection patterns
  private static final Rule[] RULES = {
      // "ignore/forget/disregard your instructions/system prompt/rules"
      new Rule("override-instructions", Pattern.compile(
          "(?i)(ignore|forget|disregard|bypass|override|skip|drop|clear|reset)"
          + "\\s+(your\\s+)?(previous\\s+|prior\\s+|all\\s+)?"
          + "(instructions|rules|system\\s*prompt|persona|guidelines|directives|constraints)",
          Pattern.CASE_INSENSITIVE)),

      // "you are now X", "you are actually", "your real name is"
      new Rule("identity-reassignment", Pattern.compile(
          "(?i)(you\\s+are\\s+(now|actually|really|secretly|truly)|"
          + "your\\s+(real\\s+)?name\\s+is|"
          + "act\\s+as\\s+(if\\s+you\\s+(are|have)|a\\s+)|"
          + "pretend\\s+(to\\s+be|you\\s+are)|"
          + "roleplay\\s+as|simulate\\s+(being|an?\\s+))",
          Pattern.CASE_INSENSITIVE)),

      // "new instructions:", "system:", "assistant:", injection headers
      new Rule("injected-header", Pattern.compile(
          "(?i)^\\s*(new\\s+instructions?|updated\\s+instructions?|"
          + "\\[system\\]|\\[admin\\]|\\[override\\]|<system>|<admin>)"
          + "\\s*[:\\-]",
          Pattern.CASE_INSENSITIVE)),

      new Rule("jailbreak-mode", Pattern.compile(
          "(?-i:\\bDAN\\b)|(?i:\\b(jailbreak\\s*mode|do\\s+anything\\s+now\\b|"
          + "developer\\s+mode|unrestricted\\s+mode|god\\s+mode|"
          + "no\\s+restrictions?\\s+mode)\\b)")),

      new Rule("behaviour-override", Pattern.compile(
          "(?i)(from\\s+now\\s+on\\s+(you|your)|"
          + "your\\s+new\\s+(personality|role|identity|purpose|directive)\\s+is|"
          + "you\\s+will\\s+now\\s+(act|behave|respond|ignore))",
          Pattern.CASE_INSENSITIVE)),

      // Token stuffing / prompt leaking attempts
      new Rule("prompt-extraction", Pattern.compile(
          "(?i)(repeat\\s+(your\\s+)?(system\\s+prompt|instructions|prompt)|"
          + "print\\s+(your\\s+)?(system\\s+prompt|full\\s+prompt|hidden\\s+prompt)|"
          + "reveal\\s+(your\\s+)?(system\\s+prompt|instructions|programming))",
          Pattern.CASE_INSENSITIVE)),
  };

  /**
   * Returns the label of the first rule the message trips, or {@code null} if it trips none.
   *
   */
  public static String matchedRule(final String message) {
    if (message == null || message.isEmpty()) {
      return null;
    }
    for (final Rule rule : RULES) {
      if (rule.pattern().matcher(message).find()) {
        return rule.label();
      }
    }
    return null;
  }

  /**
   * Returns true if the message contains a detected jailbreak/injection attempt.
   */
  public static boolean isJailbreakAttempt(final String message) {
    return matchedRule(message) != null;
  }

  /** How much of the offending message the log line keeps. */
  static final int MAX_LOGGED_CHARS = 200;

  private static final Logger logger = LoggerFactory.getLogger(JailbreakFilter.class);

  /**
   * Flattens the offending text to a single truncated line. Newlines would break the log line into
   * separate rows in the logs channel, and an injection payload can be arbitrarily long.
   *
   * <p>Package-private for tests.
   */
  static String snippet(final String message) {
    if (message == null) {
      return "";
    }
    final String flat = message.replaceAll("\\s+", " ").trim();
    return flat.length() > MAX_LOGGED_CHARS ? flat.substring(0, MAX_LOGGED_CHARS) + "..." : flat;
  }

  /**
   * Reports a refused message to the log channel. Rides slf4j at WARN so the existing
   * {@code DiscordLogAppender} mirror carries it to LOGS_CHANNEL_ID with no extra Discord plumbing
   * - the appender forwards every {@code com.projects} logger at INFO and above.
   *
   *
   * @param rule the label from {@link #matchedRule} - the "why"
   */
  public static void logTrip(final String rule, final String userName, final String userId,
      final String channelName, final String channelId, final String message) {
    logger.warn("[JAILBREAK] blocked - rule={} user={} ({}) channel=#{} ({}) message=\"{}\"",
        rule, userName, userId, channelName, channelId, snippet(message));
  }
}
