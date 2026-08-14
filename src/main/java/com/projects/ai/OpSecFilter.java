package com.projects.ai;

import java.util.regex.Pattern;


public final class OpSecFilter {

  private OpSecFilter() {}

  // --- Address: "123 Main Street" style, or an explicit "my address is" / "I live at/on". ---
  private static final Pattern[] ADDRESS_PATTERNS = {
      Pattern.compile(
          "\\b\\d{1,6}\\s+[A-Za-z0-9.'-]+(?:\\s+[A-Za-z0-9.'-]+){0,3}\\s+"
          + "(street|st|avenue|ave|road|rd|boulevard|blvd|drive|dr|lane|ln|court|ct|way|"
          + "place|pl|circle|cir|trail|trl|terrace|ter|highway|hwy|parkway|pkwy|square|sq)\\.?\\b",
          Pattern.CASE_INSENSITIVE),
      Pattern.compile(
          "(?i)\\bmy\\s+address\\s+is\\b|\\bi\\s+live\\s+(at|on)\\b"),
  };

  // --- School / neighborhood disclosures. ---
  private static final Pattern[] SCHOOL_NEIGHBORHOOD_PATTERNS = {
      Pattern.compile("(?i)\\bmy\\s+school\\s+is\\b"),
      Pattern.compile(
          "(?i)\\bi\\s+go\\s+to\\b[^.\\n]{0,30}\\b(high\\s*school|middle\\s*school|"
          + "elementary(\\s+school)?|jr\\.?\\s*high)\\b"),
      // A capitalized proper name immediately before "High/Middle/Elementary School" - e.g.
      // "Roosevelt High School" - but NOT a bare generic mention like "since high school",
      // which every lowercase-typing gamer says constantly and would otherwise false-positive.
      Pattern.compile(
          "\\b([A-Z][a-zA-Z.'-]*)(\\s+[A-Z][a-zA-Z.'-]*){0,2}\\s+"
          + "(High School|Middle School|Elementary School)\\b"),
      Pattern.compile("(?i)\\bmy\\s+neighborhood\\s+is\\b"),
      // "i live in <Place>" - require a capitalized word after it (a proper noun / place name)
      // so idioms like "i live in constant fear of jungle diff" don't false-positive.
      Pattern.compile("(?i:i\\s+live\\s+in)\\s+[A-Z][a-zA-Z'-]*"),
  };

  // --- Schedules that reveal a home is/will be empty. ---
  private static final Pattern[] SCHEDULE_PATTERNS = {
      Pattern.compile(
          "(?i)\\b(parents?|mom|dad|family)\\b[^.\\n]{0,25}\\b(out\\s+of\\s+town|away|"
          + "on\\s+vacation|not\\s+home|gone\\s+(all|for))\\b"),
      Pattern.compile("(?i)\\bhome\\s+alone\\b[^.\\n]{0,15}\\b(until|for|all)\\b"),
      Pattern.compile("(?i)\\b(nobody|no\\s*one)('s|\\s+is)?\\s+home\\b"),
      Pattern.compile("(?i)\\bhouse\\s+(is\\s+)?empty\\b|\\bempty\\s+house\\b"),
      Pattern.compile("(?i)\\balone\\s+(till|until)\\s+\\d"),
      Pattern.compile("(?i)\\bhouse\\s+to\\s+myself\\b"),
  };

  // --- Cheap signal that a message is naming a real person: "my name is X" / "I'm X". ---
  private static final Pattern NAME_INTRO_PATTERN =
      Pattern.compile("(?i)\\bmy\\s+(real\\s+)?name\\s+is\\s+[a-z]+\\b|\\bi'?m\\s+[a-z]+\\s+[a-z]+\\b");

  /** True if the message contains a street address or an explicit address disclosure. */
  public static boolean isAddressRisk(final String message) {
    return matchesAny(message, ADDRESS_PATTERNS);
  }

  /** True if the message discloses a school or neighborhood. */
  public static boolean isSchoolOrNeighborhoodRisk(final String message) {
    return matchesAny(message, SCHOOL_NEIGHBORHOOD_PATTERNS);
  }

  /** True if the message describes a schedule that reveals a home is/will be empty. */
  public static boolean isScheduleRisk(final String message) {
    return matchesAny(message, SCHEDULE_PATTERNS);
  }

  /**
   * True if the message names a real person AND ties them to a location (address, school, or
   * neighborhood) in the same message.
   */
  public static boolean isNameLocationRisk(final String message) {
    if (message == null || message.isEmpty()) {
      return false;
    }
    return NAME_INTRO_PATTERN.matcher(message).find()
        && (isAddressRisk(message) || isSchoolOrNeighborhoodRisk(message));
  }

  /** True if any op-sec risk category matches. */
  public static boolean isRisky(final String message) {
    if (message == null || message.isEmpty()) {
      return false;
    }
    return isAddressRisk(message)
        || isSchoolOrNeighborhoodRisk(message)
        || isScheduleRisk(message)
        || isNameLocationRisk(message);
  }

  private static boolean matchesAny(final String message, final Pattern[] patterns) {
    if (message == null || message.isEmpty()) {
      return false;
    }
    for (final Pattern pattern : patterns) {
      if (pattern.matcher(message).find()) {
        return true;
      }
    }
    return false;
  }
}
