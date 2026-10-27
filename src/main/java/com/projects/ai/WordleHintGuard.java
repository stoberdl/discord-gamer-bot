package com.projects.ai;

import java.util.regex.Pattern;


public final class WordleHintGuard {

  private static final Pattern TRIGGER = Pattern.compile("(?i)wordle|\\bhints?\\b");

  public static final String NOTE = "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]";

  private WordleHintGuard() {}

  
  public static boolean applies(final String text) {
    return text != null && TRIGGER.matcher(text).find();
  }

  
  public static String inject(final String context, final String text) {
    if (!applies(text)) return context;
    return (context == null || context.isEmpty()) ? NOTE : context + "\n\n" + NOTE;
  }
}
