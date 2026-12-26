package com.projects.ai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Checks a finished chat answer against what the turn actually did, before anything is posted.
 *
 *
 * <p>Pure functions over (question, tools, reply), so every decision has a test.
 */
final class AnswerGate {

  /** One tool call of the turn: its name and its arguments as JSON text. */
  record ToolUse(String name, String input) {}

  /** Why an answer was sent back, and the line it carries if it never gets fixed. */
  enum Problem {
    NOT_LOOKED_UP("This states something from outside the chat, and you looked nothing up this turn. "
        + "Search it, open the best page, then answer.",
        "⚠️ from memory, not looked up"),
    SNIPPETS_ONLY("You searched but never opened a page, so this rests on search snippets. Open the "
        + "best 1-2 results (WebFetch, or curl) and answer from what they say.",
        "⚠️ from search snippets, no page opened"),
    GAVE_UP_EARLY("You said no, can't or not found after too few attempts. Try at least "
        + AnswerGate.MIN_ATTEMPTS + " really different ones: other words, the official source, "
        + "another site, an API, channel history. Then give the answer, or name what you checked and "
        + "give your best guess, marked as one.",
        "⚠️ stopped looking early"),
    NOT_RECHECKED("They said the last answer was wrong or asked again, and you looked nothing up "
        + "before replying. Check again a different way first.",
        "⚠️ not re-checked"),
    NEVER_TRIED("You said you can't, but you ran no tool this turn. Try it first. Only report a limit "
        + "after a real attempt failed, and say exactly what failed.",
        "⚠️ said no without trying"),
    CLAIMED_NOT_DONE("You said it's done, but no tool ran this turn and there is no action in your "
        + "reply. Do it now and check it worked, or say plainly it isn't done.",
        "⚠️ nothing was actually run");

    final String instruction;
    final String label;

    Problem(final String instruction, final String label) {
      this.instruction = instruction;
      this.label = label;
    }
  }

  
  static final int MAX_BOUNCES = 1;
  /** Different lookups before "couldn't find it" is an acceptable answer. */
  static final int MIN_ATTEMPTS = 4;
  /** A short follow-up may lean on pages opened this recently in the same session. */
  private static final long RECENT_LOOKUP_MS = 15 * 60 * 1000L;

  private static final Pattern QUESTION = Pattern.compile(
      "(?i)\\?|^\\W*(?:what|whats|when|where|how|why|who|whos|which|is|are|does|do|did|can|could|will"
      + "[text kept private]");
  private static final Pattern ARITHMETIC = Pattern.compile(
      "(?i)^\\W*(?:what(?:'?s| is))?[\\d\\s+\\-*/x%^().,=?$]+$|\\d\\s*(?:%|percent) of \\d");
  /** A date, price, version, count or link: something that is either right or wrong. */
  private static final Pattern FACT = Pattern.compile(
      "\\d{2,}|\\d\\s*%|\\$\\s?\\d|\\d+\\.\\d|https?://"
      + "|(?i:\\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.? \\d)");
  private static final Pattern GAVE_UP = Pattern.compile(
      "(?i)\\b(?:can'?t|cannot|cyaan|couldn'?t|could not|no|nuh|not|never|didn'?t)\\s+(?:\\w+\\s+){0,2}"
      + "(?:find|found|locate|confirm|verify)\\b"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "|\\b(?:go )?(?:look|check|search|google) (?:it )?(?:up )?yourself\\b");
  private static final Pattern FLAT_NO = Pattern.compile("[text kept private]");
  private static final Pattern CANT = Pattern.compile(
      "(?i)^\\W*(?:no\\W+)?(?:i |me |mi |bredda |sorry\\W+)*(?:can'?t|cannot|cyaan|can not|no can|won'?t|unable)\\b");
  private static final Pattern PUSHBACK = Pattern.compile(
      "(?i)\\b(?:wrong|incorrect|not true|u sure|you sure|are u sure|look again|check again|try again"
      + "|search again|double check|nonsense|false|thats not|that'?s not)\\b");
  private static final Pattern DONE_CLAIM = Pattern.compile(
      "(?i)^\\W*(?:done|fixed|sent|posted|deleted|renamed|pinned|changed|updated|added|removed"
      + "|set)\\b(?! (?:by|in|on|for) )|\\b(?:it'?s|is|now) live\\b");
  
  private static final Pattern HOUSE_RULE = Pattern.compile(
      "[text kept private]"
      + "[text kept private]");

  private static final Map<String, Long> LAST_LOOKUP = Collections.synchronizedMap(
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, Long> eldest) {
          return size() > 300;
        }
      });

  private AnswerGate() {}

  private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,:]\\d+)*");
  /** Claude's own plan-limit notice, passed through as the reply. */
  private static final Pattern LIMIT_NOTICE = Pattern.compile("(?i)^you'?ve hit your .{0,40}limit");
  /** End of the quoted-message block MessageListener puts before what the person typed. */
  private static final Pattern QUOTE_BLOCK = Pattern.compile(
      "(?s)^.*(?:applies to it\\.|from recent channel history\\.)\\]\\n");

  /**
   * The first thing wrong with this answer, or null when it may be posted.
   *
   * @param message the whole prompt, quoted message included
   * @param recentLookup pages were opened a few minutes ago in this same session
   */
  static Problem check(final String message, final List<ToolUse> tools, final String reply,
      final boolean recentLookup) {
    final String question = userText(message);
    if (reply == null || reply.isBlank() || question.isBlank()
        || reply.contains("%%CMD{") || reply.contains("%%ASK{")
        || message.contains("[Peer bot turn.") || LIMIT_NOTICE.matcher(reply).find()) {
      return null;    }
    final boolean asked = QUESTION.matcher(question).find();
    final boolean fact = FACT.matcher(reply).find() && !numbersAlreadyInChat(message, question, reply);
    if (HOUSE_RULE.matcher(question).find()) {
      return null;
    }
    if (asked && !ARITHMETIC.matcher(question).find()) {
      if ((GAVE_UP.matcher(reply).find() || FLAT_NO.matcher(reply).matches())
          && attempts(tools) < MIN_ATTEMPTS) {
        return Problem.GAVE_UP_EARLY;
      }
      if (fact && !opened(tools)) {
        final boolean searched = tools.stream().anyMatch(AnswerGate::isSearch);
        final boolean followUp = recentLookup && !searched && question.length() < 60
            && !PUSHBACK.matcher(question).find();
        if (!followUp) {
          return searched
              ? Problem.SNIPPETS_ONLY : Problem.NOT_LOOKED_UP;
        }
      }
    }
    if (tools.isEmpty()) {
      if (PUSHBACK.matcher(question).find() && (fact || GAVE_UP.matcher(reply).find())) {
        return Problem.NOT_RECHECKED;
      }
      if (CANT.matcher(reply).find()) {
        return Problem.NEVER_TRIED;
      }
      if (!asked && DONE_CLAIM.matcher(reply).find()) {
        return Problem.CLAIMED_NOT_DONE;
      }
    }
    return null;
  }

  /** The message that sends the model back to work. */
  static String bounce(final Problem p) {
    return "[text kept private]" + p.instruction
        + "\nThen write the complete final answer, in your normal voice and length. Don't mention this "
        + "check. If it was a joke or an opinion, keep it and leave out the made-up number. If it "
        + "refuses something actually harmful, send it again as it was.";
  }

  /** The reply with its honest label, for an answer that failed every time. */
  static String labelled(final String reply, final Problem p) {
    return reply.stripTrailing() + "\n-# " + p.label;
  }

  /** What the person typed, without the context blocks the listener wraps around it. */
  static String userText(final String message) {
    if (message == null) {
      return "";
    }
    String text = message;
    final int ids = text.lastIndexOf("\n[ids: channel");
    if (ids >= 0) {
      text = text.substring(0, ids);
    }
    text = QUOTE_BLOCK.matcher(text).replaceFirst("");
    return text.replaceFirst("^\\s*\\[from [^\\]]*\\]\\s*", "").strip();
  }

  /**
   * True when the reply adds no number of its own: every one is in the message it answers, or the
   * question is sums on numbers the person gave.
   */
  private static boolean numbersAlreadyInChat(final String message, final String question,
      final String reply) {
    if (reply.contains("http")) {
      return false;
    }
    if (NUMBER.matcher(question).results().count() >= 2
        && question.matches("[text kept private]")) {
      return true;
    }
    final List<String> known = NUMBER.matcher(message).results().map(m -> m.group()).toList();
    return NUMBER.matcher(reply).results().map(m -> m.group()).filter(n -> n.length() > 1)
        .allMatch(known::contains);
  }

  static void remember(final String sessionId, final List<ToolUse> tools) {
    if (sessionId != null && opened(tools)) {
      LAST_LOOKUP.put(sessionId, System.currentTimeMillis());
    }
  }

  static boolean lookedUpRecently(final String sessionId) {
    final Long at = sessionId == null ? null : LAST_LOOKUP.get(sessionId);
    return at != null && System.currentTimeMillis() - at < RECENT_LOOKUP_MS;
  }

  /** Different lookups: the same search or page twice counts once, a research agent as all. */
  static int attempts(final List<ToolUse> tools) {
    if (tools.stream().anyMatch(t -> t.name().equals("Agent") || t.name().equals("Task"))) {
      return MIN_ATTEMPTS;
    }
    return (int) tools.stream().filter(t -> isSearch(t) || opens(t)).distinct().count();
  }

  static boolean opened(final List<ToolUse> tools) {
    return tools.stream().anyMatch(AnswerGate::opens);
  }

  private static boolean isSearch(final ToolUse t) {
    return t.name().equals("WebSearch") || t.name().endsWith("_search");
  }

  /** Reads a source: a page, a file, the live server, or a command. Not a list of snippets. */
  private static boolean opens(final ToolUse t) {
    return !isSearch(t) && switch (t.name()) {
      case "WebFetch", "Read", "Grep", "Bash", "Agent", "Task" -> true;
      default -> t.name().startsWith("mcp__");
    };
  }

  /** Tool calls in raw {@code stream-json} output (the one-shot path). */
  static List<ToolUse> fromStream(final String stdout) {
    final List<ToolUse> out = new java.util.ArrayList<>();
    for (final String line : stdout.split("\n")) {
      if (!line.contains("\"tool_use\"")) {
        continue;
      }
      try {
        final var msg = com.google.gson.JsonParser.parseString(line).getAsJsonObject()
            .getAsJsonObject("message");
        for (final var block : msg.getAsJsonArray("content")) {
          final var o = block.getAsJsonObject();
          if ("tool_use".equals(o.get("type").getAsString())) {
            out.add(new ToolUse(o.get("name").getAsString(), String.valueOf(o.get("input"))));
          }
        }
      } catch (final RuntimeException ignored) {
        // not an assistant event
      }
    }
    return out;
  }
}
