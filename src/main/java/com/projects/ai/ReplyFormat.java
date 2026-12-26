package com.projects.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * House formatting rules applied to outgoing text in code, so they hold whatever the model does.
 */
final class ReplyFormat {
  private static final Pattern FENCE = Pattern.compile("(?s)```([\\w+-]*)[ \\t]*\\n(.*?)\\n?```");
  private static final Pattern DATA_TAG = Pattern.compile("(?i)|text|txt|md|markdown|diff|ansi");
  private static final Pattern CODE_LINE = Pattern.compile(
      "(?m)[{};]\\s*$|^\\s*(?:\\$ |#!|//|sudo |apt |npm |npx |git |curl |cd |pip |mvn |docker |claude |ssh "
      + "|systemctl |import |from \\w+ import|def |function |local |const |let |var |return |select "
      + "|<\\w+|/\\w+|[\\w.-]+\\s*=\\s*\\S)");
  private static final Pattern PRICE_LADDER = Pattern.compile(
      "\\s*(?:\\d+[gsc]\\b.*\\bx\\d+|\\+\\d+ more.*|none listed.*)\\s*");
  private static final Pattern SECOND_DRAFT = Pattern.compile(
      "(?im)^\\W*in character\\W*:\\W*");

  private ReplyFormat() {}

  static String clean(final String text) {
    if (text == null || text.isBlank()) {
      return text;
    }
    String out = text;
    if (!out.contains("%%CMD{") && !out.contains("%%ASK{")) {
      final Matcher m = SECOND_DRAFT.matcher(out);
      // Only when what follows is a whole second version, not a short aside.
      if (m.find() && out.length() - m.end() >= m.start() / 2 && !out.substring(m.end()).isBlank()) {
        out = out.substring(m.end());
      }
    }
    final StringBuilder sb = new StringBuilder();
    final Matcher f = FENCE.matcher(out);
    int from = 0;
    while (f.find()) {
      sb.append(dashes(out.substring(from, f.start())));
      sb.append(isData(f.group(1), f.group(2)) ? plainLines(f.group(2)) : f.group());
      from = f.end();
    }
    return sb.append(dashes(out.substring(from))).toString();
  }

  /** Links and command blocks are left exactly as written. */
  private static final Pattern VERBATIM = Pattern.compile("(?s)%%CMD\\{.*?\\}%%|https?://\\S+");

  private static String dashes(final String s) {
    final StringBuilder sb = new StringBuilder();
    final Matcher m = VERBATIM.matcher(s);
    int from = 0;
    while (m.find()) {
      sb.append(plainDashes(s.substring(from, m.start()))).append(m.group());
      from = m.end();
    }
    return sb.append(plainDashes(s.substring(from))).toString();
  }

  private static String plainDashes(final String s) {
    return s.replaceAll("(?<=\\d)[\\u2013\\u2014](?=\\d)", "-")
        .replaceAll("[ \\t]*\\u2014[ \\t]*", " - ").replace('\u2013', '-');
  }

  static boolean isData(final String tag, final String body) {
    if (!DATA_TAG.matcher(tag).matches() || CODE_LINE.matcher(body).find()) {
      return false;
    }
    final List<String> lines = body.lines().filter(l -> !l.isBlank()).toList();
    // Mixed indentation means structure (yaml, a tree, a log), and a "key:" line means config.
    final long indented = lines.stream().filter(l -> l.startsWith("  ") || l.startsWith("\t")).count();
    if ((indented > 0 && indented < lines.size()) || lines.stream().anyMatch(l -> l.matches("\\s*[\\w-]+:\\s*"))) {
      return false;
    }
    // One untagged line is usually something to copy.
    return !lines.isEmpty() && !(tag.isEmpty() && lines.size() == 1)
        && !lines.stream().allMatch(l -> PRICE_LADDER.matcher(l).matches());
  }

  /** Aligned columns fall apart in a proportional font, so they become "a · b · c". */
  private static String plainLines(final String body) {
    final List<String> out = new ArrayList<>();
    for (final String line : body.split("\n")) {
      if (!line.matches("[\\s|+=_-]*")) {
        out.add(dashes(line.strip()).replaceAll("\\s*\\|\\s*|\\t+| {2,}", " · "));
      }
    }
    return String.join("\n", out);
  }
}
