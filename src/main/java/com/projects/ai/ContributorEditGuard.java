package com.projects.ai;

import com.projects.botconfig.AppPaths;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.JDA;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The scan every code edit by a contributor (see {@code AiConfig.isContributor}) must pass before
 * it can trigger a rebuild. It runs in plain Java at the end of the contributor's chat turn, inside
 * the global CLI lock (so nobody else's turn can have changed the tree meanwhile): a prompt
 * instruction is no gate because the requester writes the prompt.
 *
 * <p>The turn is bracketed by {@link #baseline()} and {@link #vetAndRevert}. Files that differ
 * after the turn are checked against: an allowlist of paths (java under src/main and src/test,
 * markdown under docs/), the security classes that are off limits, a size cap ("minor"), and a
 * deny-pattern scan of the changed lines (processes, network, reflection, env, secrets paths,
 * obfuscation). A failing edit is put back to its pre-turn content, so the working tree - and with
 * it the fingerprint {@link ChatRebuildTrigger} watches - is unchanged and nothing rebuilds. A
 * passing edit is left in the tree and rebuilds through the normal fingerprint backstop. Both
 * outcomes are logged (no DMs, by request), and {@link BackgroundCodeReview} still reviews the
 * committed diff later.
 *
 */
public final class ContributorEditGuard {
  private static final Logger logger = LoggerFactory.getLogger(ContributorEditGuard.class);

  /** "Minor": at most this many files and added+removed lines per turn. */
  static final int MAX_FILES = 6;
  static final int MAX_CHANGED_LINES = 250;
  private static final int GIT_TIMEOUT_SEC = 20;

  /** Bot-written runtime state: never part of an edit (and contributors are denied it anyway). */
  private static final List<String> RUNTIME = List.of("logs/", "data/", "target/");

  /** Classes that hold the gates, the sandbox, the bridge and the rebuild path: off limits. */
  static final Set<String> FENCED_CLASSES = Set.of("AiConfig", "ClaudeCliRunner", "ChatStreamPool",
      "ClaudeStreamSession", "DiscordBridge", "PostGuard", "DiscordCommandExecutor",
      "ChatRebuildTrigger", "ContributorEditGuard", "BackgroundCodeReview",
      "RebuildSummaryReporter", "RebuildResume", "AppPaths", "Bot", "AiConfigCodingGateTest",
      "LockdownTest");

  /** Code that can run commands, reach the network, reflect, read env/secrets or hide itself. */
  static final Pattern DANGEROUS = Pattern.compile(
      "ProcessBuilder|ProcessHandle|Runtime\\s*\\.|\\.exec\\s*\\("
      + "|System\\s*\\.\\s*(getenv|exit|setProperty|setSecurityManager|load|loadLibrary|getProperties)"
      + "|\\bnative\\b|java\\.net\\.|javax\\.net|HttpClient|HttpURLConnection|URLConnection"
      + "|java\\.lang\\.(reflect|invoke)|Class\\s*\\.\\s*forName|ClassLoader|\\.getMethod"
      + "|\\.getDeclared|setAccessible|\\.invoke\\s*\\(|MethodHandle|Unsafe|ScriptEngine"
      + "|javax\\.script|jdk\\.|sun\\.[a-z]+\\."
      + "|\\.env|\\.ssh|\\.gamer-bot|\\.claude|\\.lightd|/etc/|/proc/|/home/|user\\.home|user\\.dir"
      + "|credential|id_rsa|authorized_keys|\\b(curl|wget|sudo|chmod|chown|bash|ncat?|powershell)\\b"
      + "|Base64|Files\\s*\\.\\s*(delete|walk|walkFileTree|createSymbolicLink|createLink"
      + "|setPosixFilePermissions|write|writeString|newOutputStream|newBufferedWriter|copy|move"
      + "|setAttribute|createFile|createDirector|createTemp|newByteChannel|setOwner|setLastModified)"
      + "|FileUtils|setExecutable|FileOutputStream|FileWriter|RandomAccessFile|PrintWriter|PrintStream"
      + "|FileChannel|Dotenv|dotenv|getenv"
      + "|\\\\u[0-9a-fA-F]{4}|[A-Za-z0-9+/=]{120,}",
      Pattern.CASE_INSENSITIVE);

  /** Permission and gate logic: neither adding nor removing a line that mentions these is minor. */
  static final Pattern AUTH = Pattern.compile(
      "AiConfig|canCode|canEdit|isContributor|canUseShell|isFullToolsUser|isOpusGuild|PostGuard"
      + "|ChatRebuildTrigger|ContributorEditGuard|CODER_ID|isLockedDown|LOCKDOWN|CONTRIBUTOR_"
      + "|BackgroundCodeReview|DiscordBridge|OPEN_ACTIONS|TOOLS_FULL");

  private static volatile JDA jda;

  private ContributorEditGuard() {}

  /** Lets the guard DM verdicts. Called once at startup. */
  public static void init(final JDA jdaInstance) {
    jda = jdaInstance;
  }

  /** Dirty files (and their bytes) before the contributor's turn; null bytes = file absent. */
  record Baseline(Map<String, byte[]> dirty, Set<String> ignored) {}

  /** Outcome of one vet: {@code changed} files, and the reasons when {@code ok} is false. */
  record Verdict(boolean ok, List<String> changed, List<String> problems) {}

  public static Baseline baseline() {
    final Map<String, byte[]> dirty = new LinkedHashMap<>();
    for (final String p : dirtyPaths()) {
      dirty.put(p, read(p));
    }
    return new Baseline(dirty, ignoredPaths());
  }

  /**
   * Checks what the turn changed; on a failing scan puts every changed file back to its pre-turn
   * content. Never throws: a guard failure must not take the turn down, and an unreadable tree
   * counts as a failed scan (fail closed, nothing to revert to).
   */
  public static Verdict vetAndRevert(final Baseline before, final String userId) {
    final Verdict v;
    try {
      v = vet(before);
    } catch (final RuntimeException e) {
      logger.warn("[CONTRIB] guard failed for {}: {}", userId, e.toString());
      // Fail closed: put back everything that differs from the baseline we can still see.
      try {
        final Set<String> all = new LinkedHashSet<>(before.dirty().keySet());
        all.addAll(dirtyPaths());
        all.addAll(ignoredPaths());
        all.removeAll(before.ignored());
        final List<String> moved = new ArrayList<>();
        for (final String p : all) {
          final byte[] was = before.dirty().containsKey(p) ? before.dirty().get(p) : head(p);
          if (!Arrays.equals(was, read(p))) {
            moved.add(p);
          }
        }
        revert(before, moved);
        notify(userId, "edit scan crashed (" + e + "), reverted: " + moved);
      } catch (final RuntimeException again) {
        logger.error("[CONTRIB] could not revert after guard failure: {}", again.toString());
        notify(userId, "edit scan crashed and the revert also failed: " + again);
      }
      return new Verdict(false, List.of(), List.of("guard error: " + e));
    }
    if (v.changed().isEmpty()) {
      return v;
    }
    if (!v.ok()) {
      revert(before, v.changed());
      logger.warn("[CONTRIB] REJECTED edit by {}: {} -> {}", userId, v.changed(), v.problems());
      notify(userId, "edit scan FAILED and was reverted. files: " + v.changed() + "\nwhy: "
          + String.join("; ", v.problems()));
    } else {
      logger.info("[CONTRIB] accepted edit by {}: {}", userId, v.changed());
      notify(userId, "edit scan passed, rebuilding. files: " + v.changed());
    }
    return v;
  }

  /** Pure-ish core: compares the tree with the baseline and scans the delta. */
  static Verdict vet(final Baseline before) {
    final Set<String> candidates = new LinkedHashSet<>(before.dirty().keySet());
    candidates.addAll(dirtyPaths());
    // Git-ignored paths that appeared during the turn (git status never lists them): treated as
    // new files, so config dropped in an ignored spot fails the path check and is deleted.
    for (final String p : ignoredPaths()) {
      if (!before.ignored().contains(p)) {
        candidates.add(p);
      }
    }
    final List<String> changed = new ArrayList<>();
    final Map<String, byte[]> pre = new HashMap<>();
    final Map<String, byte[]> cur = new HashMap<>();
    for (final String p : candidates) {
      final boolean newDir = p.endsWith("/"); // a whole new ignored directory
      final byte[] was = newDir ? null
          : before.dirty().containsKey(p) ? before.dirty().get(p) : head(p);
      final byte[] now = newDir ? new byte[] {'d'} : read(p);
      if (!Arrays.equals(was, now)) {
        changed.add(p);
        pre.put(p, was);
        cur.put(p, now);
      }
    }
    return scan(changed, pre, cur, symlinks(changed));
  }

  /** Scan of an already-computed delta (testable without git). */
  static Verdict scan(final List<String> changed, final Map<String, byte[]> pre,
      final Map<String, byte[]> cur, final Set<String> symlinks) {
    final List<String> problems = new ArrayList<>();
    if (changed.size() > MAX_FILES) {
      problems.add("too many files (" + changed.size() + " > " + MAX_FILES + ")");
    }
    int lines = 0;
    for (final String p : changed) {
      final String pathProblem = pathProblem(p);
      if (pathProblem != null) {
        problems.add(p + ": " + pathProblem);
        continue;
      }
      if (symlinks.contains(p)) {
        problems.add(p + ": symlink");
        continue;
      }
      final byte[] now = cur.get(p);
      if (now == null) {
        problems.add(p + ": deleting files is not a minor change");
        continue;
      }
      if (indexOfZero(now)) {
        problems.add(p + ": binary content");
        continue;
      }
      final List<String> added = new ArrayList<>();
      final List<String> removed = new ArrayList<>();
      diff(text(pre.get(p)), text(now), added, removed);
      lines += added.size() + removed.size();
      for (final String l : added) {
        if (DANGEROUS.matcher(l).find()) {
          problems.add(p + ": blocked pattern in added line: " + clip(l));
        }
      }
      for (final String l : concat(added, removed)) {
        if (AUTH.matcher(l).find()) {
          problems.add(p + ": touches permission/gate code: " + clip(l));
        }
      }
    }
    if (lines > MAX_CHANGED_LINES) {
      problems.add("too big (" + lines + " changed lines > " + MAX_CHANGED_LINES + ")");
    }
    return new Verdict(problems.isEmpty(), List.copyOf(changed), List.copyOf(problems));
  }

  /** Why a path may not be edited by a contributor, or null when it may. */
  static String pathProblem(final String p) {
    if (p.contains("..") || p.startsWith("/") || p.contains("\\")) {
      return "bad path";
    }
    final boolean java = p.endsWith(".java")
        && (p.startsWith("src/main/java/") || p.startsWith("src/test/java/"));
    if (java) {
      return isFenced(p) ? "security-critical class" : null;
    }
    if (p.startsWith("docs/") && p.endsWith(".md")) {
      return null;
    }
    return "outside the editable area (src/main/java, src/test/java, docs/*.md)";
  }

  /** True for the fenced classes and their {@code <Name>Test}. */
  static boolean isFenced(final String path) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    if (name.endsWith(".java")) {
      name = name.substring(0, name.length() - 5);
    }
    return FENCED_CLASSES.contains(name)
        || (name.endsWith("Test") && FENCED_CLASSES.contains(name.substring(0, name.length() - 4)));
  }

  /** Repo-relative paths of the fenced classes that exist (for the settings' Edit/Write denies). */
  static List<String> fencedPaths(final Path root) {
    final List<String> out = new ArrayList<>();
    for (final String dir : new String[] {"src/main/java", "src/test/java"}) {
      final Path base = root.resolve(dir);
      if (!Files.isDirectory(base)) {
        continue;
      }
      try (var walk = Files.walk(base)) {
        walk.filter(Files::isRegularFile).map(f -> root.relativize(f).toString())
            .filter(p -> p.endsWith(".java") && isFenced(p)).forEach(out::add);
      } catch (final IOException e) {
        logger.warn("[CONTRIB] could not list fenced classes under {}: {}", dir, e.toString());
      }
    }
    return out;
  }

  /** Line multiset diff: lines only in {@code now} are added, only in {@code was} are removed. */
  static void diff(final String was, final String now, final List<String> added,
      final List<String> removed) {
    final Map<String, Integer> count = new HashMap<>();
    for (final String l : was.split("\n", -1)) {
      count.merge(l.strip(), 1, Integer::sum);
    }
    for (final String l : now.split("\n", -1)) {
      final String k = l.strip();
      final Integer c = count.get(k);
      if (c != null && c > 0) {
        count.put(k, c - 1);
      } else if (!k.isEmpty()) {
        added.add(l);
      }
    }
    for (final Map.Entry<String, Integer> e : count.entrySet()) {
      if (!e.getKey().isEmpty()) {
        for (int i = 0; i < e.getValue(); i++) {
          removed.add(e.getKey());
        }
      }
    }
  }

  private static void revert(final Baseline before, final List<String> files) {
    for (final String p : files) {
      final Path f = Paths.get(AppPaths.PROJECT_DIR, p);
      try {
        final byte[] was = before.dirty().containsKey(p) ? before.dirty().get(p) : head(p);
        if (was == null) {
          if (Files.isDirectory(f) && !Files.isSymbolicLink(f)) {
            try (var walk = Files.walk(f)) {
              for (final Path x : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(x);
              }
            }
          } else {
            Files.deleteIfExists(f);
          }
        } else {
          Files.createDirectories(f.getParent());
          Files.write(f, was);
        }
      } catch (final IOException e) {
        logger.error("[CONTRIB] could NOT revert {}: {}", p, e.toString());
      }
    }
  }

  private static void notify(final String contributorId, final String text) {
    logger.info("[CONTRIB] [contributor {}] {}", contributorId, text);
  }

  // ---- git / file helpers ---------------------------------------------------------------

  /** Changed or untracked repo files, minus bot-written runtime state. */
  private static List<String> dirtyPaths() {
    final byte[] out = git("status", "--porcelain=v1", "-z", "--untracked-files=all");
    if (out == null) {
      throw new IllegalStateException("git status failed");
    }
    final List<String> paths = new ArrayList<>();
    final String[] tok = new String(out, StandardCharsets.UTF_8).split("\0");
    for (int i = 0; i < tok.length; i++) {
      final String t = tok[i];
      if (t.length() < 4) {
        continue;
      }
      final String status = t.substring(0, 2);
      final String path = t.substring(3);
      if (status.indexOf('R') >= 0 || status.indexOf('C') >= 0) {
        i++; // rename/copy: the next token is the original path
      }
      if (!runtime(path)) {
        paths.add(path);
      }
    }
    return paths;
  }

  /** Ignored paths (directories collapsed, trailing slash), minus known runtime noise. */
  private static Set<String> ignoredPaths() {
    final byte[] out = git("ls-files", "--others", "--ignored", "--exclude-standard", "--directory",
        "-z");
    final Set<String> paths = new LinkedHashSet<>();
    if (out == null) {
      return paths;
    }
    for (final String t : new String(out, StandardCharsets.UTF_8).split("\0")) {
      if (!t.isEmpty() && !runtime(t) && !t.endsWith(".cc-writes/") && !t.startsWith("scripts/node_modules")
          && !t.equals(".bot.lock") && !t.equals("avatar_override.flag")
          && !t.equals("saved_ready_checks.json")) {
        paths.add(t);
      }
    }
    return paths;
  }

  static boolean runtime(final String path) {
    return "avatar_state.txt".equals(path) || RUNTIME.stream().anyMatch(path::startsWith);
  }

  private static Set<String> symlinks(final List<String> paths) {
    final Set<String> out = new LinkedHashSet<>();
    for (final String p : paths) {
      if (Files.isSymbolicLink(Paths.get(AppPaths.PROJECT_DIR, p))) {
        out.add(p);
      }
    }
    return out;
  }

  private static byte[] read(final String path) {
    try {
      final Path f = Paths.get(AppPaths.PROJECT_DIR, path);
      return Files.isRegularFile(f, java.nio.file.LinkOption.NOFOLLOW_LINKS) ? Files.readAllBytes(f)
          : Files.isSymbolicLink(f) ? new byte[] {'l'} : null;
    } catch (final IOException e) {
      return null;
    }
  }

  private static byte[] head(final String path) {
    return git("show", "HEAD:" + path);
  }

  private static byte[] git(final String... args) {
    final List<String> cmd = new ArrayList<>(List.of("git", "-C", AppPaths.PROJECT_DIR));
    cmd.addAll(List.of(args));
    try {
      final Process p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD)
          .start();
      final ByteArrayOutputStream buf = new ByteArrayOutputStream();
      try (InputStream in = p.getInputStream()) {
        in.transferTo(buf);
      }
      if (!p.waitFor(GIT_TIMEOUT_SEC, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        return null;
      }
      return p.exitValue() == 0 ? buf.toByteArray() : null;
    } catch (final IOException e) {
      return null;
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }

  private static String text(final byte[] b) {
    return b == null ? "" : new String(b, StandardCharsets.UTF_8);
  }

  private static boolean indexOfZero(final byte[] b) {
    for (final byte x : b) {
      if (x == 0) {
        return true;
      }
    }
    return false;
  }

  private static List<String> concat(final List<String> a, final List<String> b) {
    final List<String> out = new ArrayList<>(a);
    out.addAll(b);
    return out;
  }

  private static String clip(final String s) {
    final String t = s.strip();
    return t.length() > 80 ? t.substring(0, 80) + "..." : t;
  }
}
