package com.projects.ai;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Behaviour rules as files: every {@code rules/*.md} is read fresh on each chat turn and added to
 * the turn's context, so "from now on do X" is a file edit that is live on the next message, with
 * no Java change and no rebuild ({@code rules/} is outside {@code ChatRebuildTrigger.SOURCE_PATHS}).
 *
 * <p>A rule file may start with one {@code when: <regex>} line; it then applies only to messages
 * matching that regex (case-insensitive). Without it the rule applies to every turn. Files whose
 * name starts with {@code _} or is {@code README.md} are ignored.
 */
public final class RuleStore {
  private static final Logger logger = LoggerFactory.getLogger(RuleStore.class);
  private static final Path DIR = Paths.get(com.projects.botconfig.AppPaths.PROJECT_DIR, "rules");
  private static final Pattern WHEN = Pattern.compile("^when:\\s*(.+)$");
  private static final Pattern HTML_COMMENT = Pattern.compile("(?s)<!--.*?-->");
  /** Per-file and total caps: rules ride in one --append-system-prompt arg (128 KB OS limit). */
  static final int MAX_FILE_CHARS = 4000;
  static final int MAX_TOTAL_CHARS = 16000;
  /** A `when:` regex sees at most this much of the message and gets this long. */
  private static final int MATCH_CHARS = 2000;
  private static final long MATCH_BUDGET_NANOS = 50_000_000L;

  /** Last seen file set + sizes + mtimes, so a change is logged once (mirrored to #logs). */
  private static volatile String lastSignature = "";

  private RuleStore() {}

  /** One parsed rule file. {@code when} is null for an always-on rule. */
  record Rule(String name, Pattern when, String body) {
    boolean appliesTo(final String text) {
      if (when == null) {
        return true;
      }
      if (text == null) {
        return false;
      }
      // Model-written regexes can backtrack catastrophically; bound input and time, skip on fail.
      final String head = text.length() > MATCH_CHARS ? text.substring(0, MATCH_CHARS) : text;
      try {
        return when.matcher(new Deadline(head, System.nanoTime() + MATCH_BUDGET_NANOS)).find();
      } catch (final RuntimeException | StackOverflowError e) {
        logger.warn("[RULES] '{}' when-regex gave up ({})", name, e.getClass().getSimpleName());
        return false;
      }
    }
  }

  /** Appends every rule that applies to {@code text} onto {@code context}. */
  public static String inject(final String context, final String text) {
    final String rules = render(load(DIR), text);
    if (rules.isEmpty()) {
      return context;
    }
    return context == null || context.isEmpty() ? rules : context + "\n\n" + rules;
  }

  /** The applicable rules as one context block, or "" when none apply. */
  static String render(final List<Rule> rules, final String text) {
    final StringBuilder sb = new StringBuilder();
    for (final Rule r : rules) {
      if (!r.appliesTo(text)) {
        continue;
      }
      if (sb.length() + r.body().length() > MAX_TOTAL_CHARS) {
        logger.warn("[RULES] total over {} chars - '{}' left out this turn",
            MAX_TOTAL_CHARS, r.name());
        continue;
      }
      {
        sb.append(sb.length() == 0 ? "HOUSE RULES (rules/*.md, follow them):\n" : "\n")
            .append("[").append(r.name()).append("] ").append(r.body().strip()).append('\n');
      }
    }
    return sb.toString().strip();
  }

  /** Reads and parses every rule file in {@code dir}; unreadable or empty files are skipped. */
  static List<Rule> load(final Path dir) {
    final List<Rule> out = new ArrayList<>();
    if (!Files.isDirectory(dir)) {
      return out;
    }
    final StringBuilder signature = new StringBuilder();
    final List<String> skipped = new ArrayList<>();
    try (Stream<Path> files = Files.list(dir)) {
      for (final Path p : files.sorted().toList()) {
        final String name = p.getFileName().toString();
        if (!name.endsWith(".md") || name.startsWith("_") || name.equals("README.md")) {
          continue;
        }
        String problem = null;
        try {
          signature.append(name).append(':').append(Files.size(p)).append(':')
              .append(Files.getLastModifiedTime(p).toMillis()).append(';');
          final Rule rule = parse(name.substring(0, name.length() - 3),
              Files.readString(p, StandardCharsets.UTF_8));
          if (rule != null && rule.body().length() > MAX_FILE_CHARS) {
            problem = rule.body().length() + " chars, max " + MAX_FILE_CHARS;
          } else if (rule != null) {
            out.add(rule);
          }
        } catch (final IOException | PatternSyntaxException e) {
          problem = e.getMessage();
        }
        if (problem != null) {
          skipped.add(name + " (" + problem + ")");
        }
      }
    } catch (final IOException e) {
      logger.warn("[RULES] can't list {}: {}", dir, e.getMessage());
    }
    final String sig = signature.toString();
    // Logged once per change of the rules dir (WARN/INFO mirror to #logs), not every turn.
    if (!sig.equals(lastSignature)) {
      lastSignature = sig;
      logger.info("[RULES] loaded {} rule(s): {}", out.size(),
          out.stream().map(Rule::name).toList());
      if (!skipped.isEmpty()) {
        logger.warn("[RULES] skipped: {}", skipped);
      }
    }
    return out;
  }

  /** Parses one file's text; null when it has no body. */
  static Rule parse(final String name, final String content) {
    // HTML comments hold attribution for humans; they are not sent to the model.
    String body = HTML_COMMENT.matcher(content).replaceAll("").strip();
    Pattern when = null;
    final int nl = body.indexOf('\n');
    final String first = (nl < 0 ? body : body.substring(0, nl)).strip();
    final var m = WHEN.matcher(first);
    if (m.matches()) {
      when = Pattern.compile(m.group(1).strip(), Pattern.CASE_INSENSITIVE);
      body = nl < 0 ? "" : body.substring(nl + 1).strip();
    }
    return body.isEmpty() ? null : new Rule(name, when, body);
  }

  /** A CharSequence that throws once its deadline passes, so a runaway regex stops. */
  private record Deadline(CharSequence s, long deadlineNanos) implements CharSequence {
    @Override
    public char charAt(final int i) {
      if (System.nanoTime() > deadlineNanos) {
        throw new IllegalStateException("regex time budget exceeded");
      }
      return s.charAt(i);
    }

    @Override
    public int length() {
      return s.length();
    }

    @Override
    public CharSequence subSequence(final int start, final int end) {
      return new Deadline(s.subSequence(start, end), deadlineNanos);
    }

    @Override
    public String toString() {
      return s.toString();
    }
  }
}
