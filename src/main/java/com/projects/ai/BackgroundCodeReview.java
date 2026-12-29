package com.projects.ai;

import com.projects.botconfig.AiConfig;
import com.projects.botconfig.AppPaths;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Background adversarial review of code that shipped through a {@code ree} rebuild.
 *
 * <p>Every rebuild commits as {@value #SUBJECT}. Once those commits have been quiet for an hour
 * (coding comes in ree-fix-ree bursts), the whole batch is reviewed in one pass: a reviewer
 * claude hunts for real bugs, a separate refuter tries to disprove each one, and only CONFIRMED
 * findings are DM'd to the owner. Clean runs say nothing. It never blocks a user's request.
 *
 * <p>Read-only: the reviewers get Read/Grep/Glob only, with secrets denied. Reports and state live
 * in {@code ~/.gamer-bot/code-reviews/}, outside the repo, so nothing is committed or pushed;
 * the diff goes to the reviewer on stdin (that directory is read-denied to it). Skipped when usage is high, the CLI is busy, or {@code BG_CODE_REVIEW=0}.
 */
public final class BackgroundCodeReview {
  private static final Logger logger = LoggerFactory.getLogger(BackgroundCodeReview.class);
  static final String SUBJECT = "bot: auto-commit after rebuild";
  static final String[] PATHS = {"src", "scripts", "pom.xml"};
  /** The newest rebuild commit must be this old, so a coding burst is reviewed once, at the end. */
  static final long QUIET_MS = TimeUnit.MINUTES.toMillis(60);
  private static final long TIMEOUT_MIN = 15;
  /** The diff goes on stdin (~30k tokens at most), so a review stays affordable. */
  static final int MAX_DIFF_CHARS = 120_000;
  /** A deferrable job never competes with chat for quota. */
  static final int MAX_SESSION_PCT = 50;
  static final int MAX_WEEKLY_PCT = 85;
  /** Usage readings older than this don't count (the run itself can take 30 min). */
  static final long USAGE_MAX_AGE_MS = TimeUnit.MINUTES.toMillis(15);
  /** A batch that fails this many times is skipped, so one bad diff can't burn opus forever. */
  static final int MAX_ATTEMPTS = 2;
  static final String CLEAN = "NO FINDINGS";

  private static final Path DIR =
      Paths.get(System.getProperty("user.home"), ".gamer-bot", "code-reviews");
  private static final Path STATE = DIR.resolve("last_reviewed_commit.txt");
  private static final Path LOCK = DIR.resolve("review.lock");

  private static volatile Process running;
  private static ScheduledExecutorService scheduler;

  private BackgroundCodeReview() {}

  /** Starts the periodic check (every 30 min, first at +10 min). */
  public static synchronized void start(final JDA jda) {
    if (scheduler != null) {
      return;
    }
    scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
      final Thread t = new Thread(r, "bg-code-review");
      t.setDaemon(true);
      return t;
    });
    // A rebuild exits the JVM: take the reviewer down with it instead of orphaning it.
    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
      final Process p = running;
      if (p != null) {
        kill(p);
      }
      try {
        Files.deleteIfExists(LOCK);
      } catch (final IOException ignored) {
        // best effort
      }
    }));
    scheduler.scheduleWithFixedDelay(() -> {
      try {
        check(jda);
      } catch (final RuntimeException e) {
        logger.warn("[CODE-REVIEW] check failed: {}", e.toString());
      }
    }, 10, 30, TimeUnit.MINUTES);
  }

  /** A rebuild commit: its hash and commit time (epoch seconds). */
  record Commit(String sha, long time) {}

  /** Parses {@code git log --format="%H %ct"} output, oldest first. */
  static List<Commit> parseCommits(final String log) {
    final List<Commit> out = new ArrayList<>();
    if (log == null) {
      return out;
    }
    for (final String line : log.split("\n")) {
      final String[] p = line.strip().split("\\s+");
      if (p.length == 2 && p[0].matches("[0-9a-f]{40}")) {
        try {
          out.add(0, new Commit(p[0], Long.parseLong(p[1])));
        } catch (final NumberFormatException ignored) {
          // not a log line
        }
      }
    }
    return out;
  }

  /** True when the newest commit has been quiet long enough to review the batch. */
  static boolean quiet(final List<Commit> commits, final long nowMs) {
    return !commits.isEmpty()
        && nowMs - commits.get(commits.size() - 1).time() * 1000L >= QUIET_MS;
  }

  /** Usage headroom for a deferrable job: unknown usage counts as no headroom. */
  static boolean usageAllows(final CcquotaTracker.Usage u, final long nowMs) {
    return u != null && nowMs - u.fetchedAt() <= USAGE_MAX_AGE_MS
        && u.sessionPercent() < MAX_SESSION_PCT && u.weeklyPercent() < MAX_WEEKLY_PCT;
  }

  /** Watermark + failed attempts on the batch after it. */
  record State(String sha, int attempts) {}

  static State parseState(final String text) {
    if (text == null || text.isBlank()) {
      return null;
    }
    final String[] p = text.strip().split("\\s+");
    int attempts = 0;
    if (p.length > 1) {
      try {
        attempts = Integer.parseInt(p[1]);
      } catch (final NumberFormatException ignored) {
        // keep 0
      }
    }
    return new State(p[0], attempts);
  }

  /**
   * True when a reviewer from this or an earlier JVM is still alive: same pid AND same start
   * time, so a pid reused after a reboot never blocks reviews forever.
   */
  static boolean lockHeld(final String lockText) {
    if (lockText == null || lockText.isBlank()) {
      return false;
    }
    final String[] p = lockText.strip().split("\\s+");
    try {
      final var handle = ProcessHandle.of(Long.parseLong(p[0]));
      if (handle.isEmpty() || !handle.get().isAlive()) {
        return false;
      }
      final String started = handle.get().info().startInstant().map(Object::toString).orElse("");
      return p.length > 1 && p[1].equals(started);
    } catch (final NumberFormatException e) {
      return false;
    }
  }

  static String lockText(final ProcessHandle h) {
    return h.pid() + " " + h.info().startInstant().map(Object::toString).orElse("");
  }

  static void check(final JDA jda) {
    if ("0".equals(System.getenv("BG_CODE_REVIEW"))) {
      return; // read per run: .env is re-sourced on every ree
    }
    if (running != null || lockHeld(read(LOCK))) {
      logger.debug("[CODE-REVIEW] a reviewer is still running - later");
      return;
    }
    final String head = git("rev-parse", "HEAD");
    if (head == null) {
      return;
    }
    final State state = parseState(read(STATE));
    if (state == null || git("cat-file", "-e", state.sha() + "^{commit}") == null) {
      writeState(head, 0); // first run, or history rewritten: start from here, no backlog
      return;
    }
    final List<String> logArgs = new ArrayList<>(List.of("log", "--no-merges",
        "--format=%H %ct", "--grep=^" + SUBJECT + "$", state.sha() + "..HEAD", "--"));
    logArgs.addAll(List.of(PATHS));
    final String log = git(logArgs.toArray(new String[0]));
    if (log == null) {
      return; // git failed (mid-commit, gc...): never read that as "nothing to review"
    }
    final List<Commit> commits = parseCommits(log);
    if (commits.isEmpty()) {
      if (!head.equals(state.sha())) {
        writeState(head, 0);
      }
      return;
    }
    if (!quiet(commits, System.currentTimeMillis())) {
      return;
    }
    if (!usageAllows(CcquotaTracker.refresh(USAGE_MAX_AGE_MS), System.currentTimeMillis())) {
      logger.debug("[CODE-REVIEW] usage too high, unknown or stale - later");
      return;
    }
    if (state.attempts() >= MAX_ATTEMPTS) {
      // Counted before each run, so a JVM killed mid-review (OOM, reboot) still counts.
      logger.warn("[CODE-REVIEW] skipping the batch up to {} after {} failed attempts",
          head.substring(0, 7), state.attempts());
      writeState(head, 0);
      return;
    }
    final boolean ran = ClaudeCliRunner.runUnderCliLock(5, () -> review(jda, commits, head, state));
    if (!ran) {
      logger.debug("[CODE-REVIEW] CLI busy - later");
    }
  }

  private static void review(final JDA jda, final List<Commit> commits, final String head,
      final State state) {
    writeState(state.sha(), state.attempts() + 1);
    try {
      final String diff = buildDiff(commits);
      final String shas = String.join(" ", commits.stream()
          .map(c -> c.sha().substring(0, 7)).toList());
      logger.info("[CODE-REVIEW] reviewing {} rebuild commit(s): {}", commits.size(), shas);

      final String findings = runClaude(ClaudeCliRunner.OPUS_MODEL, REVIEWER_PROMPT,
          reviewerTask(shas, diff));
      if (findings == null || (!isClean(findings) && countFindings(findings) == 0)) {
        logger.warn("[CODE-REVIEW] reviewer gave no usable answer: {}",
            findings == null ? "none" : abbreviate(findings));
        return; // the attempt is already counted
      }
      String verdicts = null;
      List<String> confirmed = List.of();
      if (!isClean(findings)) {
        if (!usageAllows(CcquotaTracker.refresh(USAGE_MAX_AGE_MS), System.currentTimeMillis())) {
          logger.info("[CODE-REVIEW] usage rose during the review - refuting later");
          return;
        }
        final String model = findings.matches("(?s).*category:\\s*(concurrency|security).*")
            ? ClaudeCliRunner.OPUS_MODEL : "sonnet";
        verdicts = runClaude(model, REFUTER_PROMPT, refuterTask(diff, findings));
        if (verdicts == null || countVerdicts(verdicts) == 0) {
          logger.warn("[CODE-REVIEW] refuter gave no usable answer: {}",
              verdicts == null ? "none" : abbreviate(verdicts));
          return;
        }
        if (countVerdicts(verdicts) != countFindings(findings)) {
          logger.warn("[CODE-REVIEW] refuter judged {} of {} findings",
              countVerdicts(verdicts), countFindings(findings));
        }
        confirmed = confirmedTitles(verdicts);
      }
      Files.createDirectories(DIR);
      final Path report = DIR.resolve(LocalDate.now() + "-" + head.substring(0, 7) + ".md");
      Files.writeString(report, "# Background code review " + LocalDate.now() + "\n\nCommits: "
          + shas + "\n\n## Reviewer\n\n" + findings + "\n\n## Refuter\n\n"
          + (verdicts == null ? "(not needed)" : verdicts) + "\n", StandardCharsets.UTF_8);
      logger.info("[CODE-REVIEW] done: {} confirmed -> {}", confirmed.size(), report);
      if (!confirmed.isEmpty()) {
        dm(jda, dmText(confirmed, shas, report));
      }
      writeState(head, 0);
    } catch (final IOException e) {
      logger.warn("[CODE-REVIEW] failed: {}", e.toString());
    }
  }

  private static String abbreviate(final String s) {
    final String one = s.replaceAll("\\s+", " ").strip();
    return one.length() > 200 ? one.substring(0, 200) + "…" : one;
  }

  /** The commits' changes, oldest first; deletions only as a stat. Capped, never silently. */
  static String buildDiff(final List<Commit> commits) throws IOException {
    final StringBuilder sb = new StringBuilder();
    for (final Commit c : commits) {
      final List<String> show = new ArrayList<>(List.of("show", "-U5", "--diff-filter=AMR",
          "--format=### commit %h %ad", "--date=iso", c.sha(), "--"));
      show.addAll(List.of(PATHS));
      final List<String> deleted = new ArrayList<>(List.of("show", "--stat", "--format=",
          "--diff-filter=D", c.sha(), "--"));
      deleted.addAll(List.of(PATHS));
      final String body = git(show.toArray(new String[0]));
      if (body == null) {
        throw new IOException("git show " + c.sha() + " failed");
      }
      sb.append(body).append('\n');
      final String del = git(deleted.toArray(new String[0]));
      if (del != null && !del.isBlank()) {
        sb.append("Deleted files:\n").append(del).append('\n');
      }
    }
    return cap(sb.toString());
  }

  static String cap(final String diff) {
    if (diff.length() <= MAX_DIFF_CHARS) {
      return diff;
    }
    int cut = diff.lastIndexOf('\n', MAX_DIFF_CHARS);
    if (cut <= 0) {
      cut = MAX_DIFF_CHARS;
    }
    final java.util.Set<String> omitted = new java.util.LinkedHashSet<>();
    final Matcher m = Pattern.compile("(?m)^diff --git a/(\\S+)").matcher(diff);
    while (m.find()) {
      if (m.start() >= cut) {
        omitted.add(m.group(1));
      }
    }
    return "[TRUNCATED: only the first " + cut + " of " + diff.length() + " chars are shown."
        + (omitted.isEmpty() ? "" : " Files not shown: " + String.join(", ", omitted) + ".")
        + " Say in your answer that the rest was not reviewed.]\n\n" + diff.substring(0, cut);
  }

  /** Clean only when the reviewer said exactly so; anything unparseable is a failed run. */
  static boolean isClean(final String output) {
    final String t = output.strip();
    return t.equals(CLEAN) || t.endsWith("\n" + CLEAN);
  }

  private static final Pattern FINDING =
      Pattern.compile("(?ms)^#{2,4}\\s*\\**(F\\d+\\s*[:\\-–][^\\n]+)\\n(.*?)(?=^#{2,4}\\s|\\z)");
  private static final Pattern CONFIRMED =
      Pattern.compile("(?is).*verdict\\W*\\s*CONFIRMED.*");
  private static final Pattern ANY_VERDICT =
      Pattern.compile("(?i)verdict\\W*\\s*(CONFIRMED|PLAUSIBLE|REFUTED)");

  static int countFindings(final String text) {
    int n = 0;
    final Matcher m = FINDING.matcher(text);
    while (m.find()) {
      n++;
    }
    return n;
  }

  static int countVerdicts(final String text) {
    int n = 0;
    final Matcher m = ANY_VERDICT.matcher(text);
    while (m.find()) {
      n++;
    }
    return n;
  }

  /** The titles of findings the refuter CONFIRMED (PLAUSIBLE stays in the report only). */
  static List<String> confirmedTitles(final String verdicts) {
    final List<String> out = new ArrayList<>();
    final Matcher m = FINDING.matcher(verdicts);
    while (m.find()) {
      if (CONFIRMED.matcher(m.group(2)).matches()) {
        out.add(m.group(1).replace("**", "").strip());
      }
    }
    return out;
  }

  static String dmText(final List<String> confirmed, final String shas, final Path report) {
    final StringBuilder sb = new StringBuilder("🔍 **Background code review** of what shipped via ree ("
        + shas + "): " + confirmed.size() + " confirmed\n");
    for (final String t : confirmed) {
      final String line = "- " + t + "\n";
      if (sb.length() + line.length() > 1700) {
        sb.append("- …\n");
        break;
      }
      sb.append(line);
    }
    return sb.append("Full report: `").append(report).append('`').toString();
  }

  static final String REVIEWER_PROMPT =
      "You are an adversarial code reviewer for a Java 21 / JDA Discord bot repo (cwd is the repo"
      + " root; docs/features/<feature>.md describe each feature). Assume the change you are given"
      + " is broken in ways its author didn't notice, and prove it. You are read-only.\n\n"
      + "Hunt for: correctness (wrong branch, null/empty handling, timezones, stale state, errors"
      + " swallowed or reported as success), concurrency (unguarded shared state, check-then-act"
      + " races, scheduler overlap), resources (leaked processes/threads, unbounded maps, missing"
      + " timeouts), security (permission checks bypassable on one path, injection, secrets in"
      + " logs), data integrity (state lost or wiped across a restart), Discord limits (2000-char"
      + " messages, 25 fields, 3 s interaction ack).\n\n"
      + "Rules: read the changed files and their callers before claiming anything. A finding needs"
      + " a concrete trigger and a traced path with file:line, or drop it. Comments quoting a user"
      + " request (// name (id), date: \"...\") are intended behaviour, not bugs. No style nits."
      + " Quality over count; at most 8 findings.\n\n"
      + "Output ONLY findings, each as:\n### F<n>: <one-line claim>\n- severity: high|medium|low\n"
      + "- category: correctness|concurrency|resource|security|data-integrity|external-api\n"
      + "- location: path:line\n- trigger: ...\n- outcome: ...\n- evidence: ...\n\n"
      + "If you find nothing real, output exactly: " + CLEAN;

  static final String REFUTER_PROMPT =
      "You are an adversarial refuter for a Java 21 / JDA Discord bot repo (cwd is the repo root)."
      + " Another reviewer claims the findings below are bugs. Disprove each one: open the cited"
      + " lines, the whole method and its callers, and look for an upstream guard, an unreachable"
      + " trigger, framework guarantees (JDA threading, executor semantics), a catch higher up, or"
      + " a code comment quoting a user request that makes it intended. Be honest both ways.\n\n"
      + "Output every finding as:\n### F<n>: <original claim>\n"
      + "- verdict: CONFIRMED|PLAUSIBLE|REFUTED\n- reasoning: <2-4 lines with file:line>\n"
      + "CONFIRMED only if you traced it end to end yourself.";

  static String reviewerTask(final String shas, final String diff) {
    return "Review the code that shipped in rebuild commit(s) " + shas + ". Its diff is below;"
        + " read whatever repo files you need around it.\n\n<diff>\n" + diff + "\n</diff>";
  }

  static String refuterTask(final String diff, final String findings) {
    return "The change under review:\n\n<diff>\n" + diff + "\n</diff>\n\nFindings to refute:\n\n"
        + findings;
  }

  /** One read-only claude run, prompt on stdin. Null on failure or timeout. */
  private static String runClaude(final String model, final String systemPrompt,
      final String task) {
    final List<String> cmd = List.of("claude", "--print", "--setting-sources", "user",
        "--model", model, "--tools", "Read,Grep,Glob", "--dangerously-skip-permissions",
        "--settings", ClaudeCliRunner.reviewSettings(), "--system-prompt", systemPrompt);
    Process p = null;
    try {
      final ProcessBuilder pb = new ProcessBuilder(cmd);
      pb.directory(new java.io.File(AppPaths.PROJECT_DIR));
      pb.redirectErrorStream(false);
      pb.redirectError(ProcessBuilder.Redirect.DISCARD);
      ClaudeCliRunner.scrubSecrets(pb.environment());
      p = pb.start();
      running = p;
      Files.createDirectories(DIR);
      Files.writeString(LOCK, lockText(p.toHandle()), StandardCharsets.UTF_8);
      try (OutputStream in = p.getOutputStream()) {
        in.write(task.getBytes(StandardCharsets.UTF_8));
      }
      final Process proc = p;
      final StringBuffer out = new StringBuffer();
      final Thread reader = Thread.startVirtualThread(() -> {
        try (BufferedReader r = new BufferedReader(
            new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
          String line;
          while ((line = r.readLine()) != null) {
            out.append(line).append('\n');
          }
        } catch (final IOException ignored) {
          // process killed
        }
      });
      if (!p.waitFor(TIMEOUT_MIN, TimeUnit.MINUTES)) {
        kill(p);
        logger.warn("[CODE-REVIEW] {} run timed out", model);
        return null;
      }
      reader.join(5000);
      p.descendants().forEach(ProcessHandle::destroyForcibly); // a grep left holding stdout
      final String text = out.toString().strip();
      return p.exitValue() == 0 && !text.isEmpty() ? text : null;
    } catch (final IOException e) {
      logger.warn("[CODE-REVIEW] claude failed: {}", e.toString());
      return null;
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      if (p != null) {
        kill(p);
      }
      return null;
    } finally {
      running = null;
      try {
        Files.deleteIfExists(LOCK);
      } catch (final IOException ignored) {
        // stale lock is checked by pid anyway
      }
    }
  }

  private static void kill(final Process p) {
    p.descendants().forEach(ProcessHandle::destroyForcibly);
    p.destroyForcibly();
  }

  private static void dm(final JDA jda, final String text) {
    final MessageChannel dm = RebuildSummaryReporter.resolveDmChannel(jda, AiConfig.CODER_ID);
    if (dm != null) {
      dm.sendMessage(text).queue(null, e -> logger.warn("[CODE-REVIEW] DM failed: {}",
          e.getMessage()));
    }
  }

  private static void writeState(final String sha, final int attempts) {
    try {
      Files.createDirectories(DIR);
      Files.writeString(STATE, sha + " " + attempts, StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.warn("[CODE-REVIEW] could not save state: {}", e.toString());
    }
  }

  private static String read(final Path p) {
    try {
      return Files.exists(p) ? Files.readString(p) : null;
    } catch (final IOException e) {
      return null;
    }
  }

  /** Runs git in the repo; trimmed stdout, or null on failure. */
  private static String git(final String... args) {
    final List<String> cmd = new ArrayList<>(List.of("git", "-C", AppPaths.PROJECT_DIR));
    cmd.addAll(List.of(args));
    try {
      final Process p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD)
          .start();
      final java.util.concurrent.atomic.AtomicReference<String> out =
          new java.util.concurrent.atomic.AtomicReference<>();
      final Thread reader = Thread.startVirtualThread(() -> {
        try {
          out.set(new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException ignored) {
          // killed
        }
      });
      if (!p.waitFor(60, TimeUnit.SECONDS)) {
        p.destroyForcibly(); // a hung git must not wedge the scheduler
        return null;
      }
      reader.join(5000);
      return p.exitValue() == 0 && out.get() != null ? out.get().strip() : null;
    } catch (final IOException e) {
      return null;
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }
}
