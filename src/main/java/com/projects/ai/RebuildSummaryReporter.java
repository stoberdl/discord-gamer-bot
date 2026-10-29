package com.projects.ai;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * After a {@code !rebuild}-triggered restart, posts a short Claude (Haiku)
 * summary of what code changed in the rebuild's commit.
 *
 * <p><b>Routing:</b> the summary goes back to the channel/thread the request came
 * from - the coding thread for a coding-session rebuild, or wherever {@code ree}
 * was typed - <b>not</b> a DM. A DM is only sent when the request explicitly asked
 * for one ({@code dm=true}). Earlier this always DM'd the requester, which meant a
 * rebuild kicked off from a channel or coding thread notified the user privately
 * instead of in the place they were working.
 *
 * <p>State files live under {@code logs/} (git-ignored):
 * <ul>
 *   <li>{@code rebuild_request.json} - channel/user of the !rebuild request.
 *   <li>{@code rebuild_status.txt} - written by the rebuild wrapper on failure.
 *   <li>{@code last_summarized_commit.txt} - guards against re-summarizing.
 * </ul>
 */
public final class RebuildSummaryReporter {
  private static final Logger logger = LoggerFactory.getLogger(RebuildSummaryReporter.class);

  private static final String PROJECT_DIR = AppPaths.PROJECT_DIR;
  private static final Path REQUEST_FILE = Paths.get(PROJECT_DIR, "logs/rebuild_request.json");
  private static final Path STATUS_FILE = Paths.get(PROJECT_DIR, "logs/rebuild_status.txt");
  private static final Path LAST_COMMIT_FILE =
      Paths.get(PROJECT_DIR, "logs/last_summarized_commit.txt");

  /**
   * Diff budget sent to Claude. Kept well under Linux's ~128KB single-argument
   * limit because the prompt goes to the CLI as an argv entry, not on stdin -
   * overshooting that fails the whole call with errno 7.
   */
  private static final int MAX_DIFF_CHARS = 40000;

  /**
   * Generated blobs excluded from the diff. These are machine-written data files
   * that say nothing about behaviour, and they are big enough to swallow the
   * whole budget: {@code rivals_global_stats.json} alone is ~154KB and, because
   * git emits diffs in path order, it starved every source file behind it - a
   * 305KB rebuild diff summarised down to nothing but a JSON dump. The --stat
   * still lists them, so their existence is visible without the contents.
   */
  private static final List<String> EXCLUDED_PATHS = List.of(
      ":(exclude)logs",
      ":(exclude)data/rivals_global_stats.json",
      ":(exclude)data/rivals_hero_emojis.json",
      ":(exclude)data/rivals_rank_emojis.json",
      ":(exclude)data/ai_score_emojis.json",
      ":(exclude)*.png",
      ":(exclude)*.jpg",
      ":(exclude)*.flag",
      ":(exclude)avatar_state.txt");
  private static final int CLAUDE_TIMEOUT_SEC = 150;
  private static final int MAX_DISCORD_CHARS = 1800;

  /** Successful rebuilds post nothing (see runReport); flip to bring the Haiku summary back. */
  static final boolean ANNOUNCE_SUCCESS = false;

  /**
   * Asks for a bulleted changelog rather than prose, and explicitly scales the
   * length to the size of the change - a one-line tweak should read as one short
   * bullet, not a paragraph padded out to meet a sentence count.
   */
  private static final String SYSTEM_PROMPT =
      "You summarize git commits for a software project's developer channel. "
          + "You will be given commit message(s), a list of changed files, and a code diff.\n\n"
          + "Output ONLY a markdown bulleted list. One bullet per distinct change, each "
          + "starting with '- '. Describe changes piece by piece - do not merge unrelated "
          + "changes into one bullet, and do not split one change across several bullets.\n\n"
          + "Scale the output to the size of the change:\n"
          + "- Tiny change (a constant, a typo, one line): ONE bullet, under 10 words.\n"
          + "- Small change: 1-3 short bullets.\n"
          + "- Medium change: 3-6 bullets, one line each.\n"
          + "- Large or massive change: as many bullets as it genuinely takes, grouped under "
          + "bold '**Area**' headings, and say briefly WHY for anything non-obvious.\n\n"
          + "Lead with what changed in behaviour, not which files moved. Name the specific "
          + "thing (command, constant, class) rather than saying 'various' or 'several'. "
          + "Ignore log files, generated data and routine noise. "
          + "No preamble, no persona, no sign-off, no closing summary line - bullets only.";

  private RebuildSummaryReporter() {}

  /**
   * Records a {@code !rebuild} request so the next startup can report back in the channel/thread
   * it came from. Use this overload for the normal case; the summary is posted to {@code channelId},
   * never DM'd.
   */
  public static void recordRebuildRequest(final String channelId, final String userId,
      final String instruction) {
    recordRebuildRequest(channelId, userId, instruction, false);
  }

  /**
   * Records a {@code !rebuild} request. When {@code dm} is true the summary is DM'd to
   * {@code userId} instead of being posted to {@code channelId} - only for requests that
   * explicitly asked to be DM'd.
   */
  public static void recordRebuildRequest(final String channelId, final String userId,
      final String instruction, final boolean dm) {
    try {
      Files.createDirectories(REQUEST_FILE.getParent());
      final JsonObject o = new JsonObject();
      o.addProperty("channelId", channelId);
      o.addProperty("userId", userId);
      o.addProperty("instruction", instruction == null ? "" : instruction);
      o.addProperty("dm", dm);
      Files.writeString(REQUEST_FILE, new Gson().toJson(o), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Failed to record rebuild request", e);
    }
  }

  /** On startup: if this restart followed a {@code !rebuild}, post the summary. */
  public static void report(final JDA jda) {
    Thread.startVirtualThread(() -> {
      try {
        runReport(jda);
      } catch (final RuntimeException e) {
        logger.error("Rebuild summary reporter failed", e);
      }
    });
  }

  private static void runReport(final JDA jda) {
    if (!Files.exists(REQUEST_FILE)) {
      return; // not a !rebuild restart - nothing to report
    }
    final String request = readRequest();
    final String userId = parseRequestField(request, "userId");
    final String channelId = parseRequestField(request, "channelId");
    final boolean dm = wantsDm(request);
    // Default: post back where the request came from. DM only when it explicitly asked to be.
    final MessageChannel channel = dm
        ? resolveDmChannel(jda, userId)
        : resolveChannel(jda, channelId);
    if (channel == null) {
      logger.warn("Rebuild summary: could not resolve target (dm={}, user={}, channel={})",
          dm, userId, channelId);
      cleanup();
      return;
    }

    final String status = readFile(STATUS_FILE);
    if (status != null && !status.isBlank()) {
      final String kind = status.startsWith("FAILED_TESTS") ? "tests failed" : "build failed";
      final String detail = status.contains("\n") ? status.substring(status.indexOf('\n') + 1) : "";
      channel.sendMessage("❌ **Rebuild - " + kind + ".** Rolled back to the last good version.\n"
          + codeBlock(detail)).queue();
      cleanup();
      return;
    }

    final String head = git("rev-parse", "HEAD");
    if (!ANNOUNCE_SUCCESS) {
      if (head != null) {
        writeLastCommit(head);
      }
      cleanup();
      return;
    }
    if (head == null) {
      channel.sendMessage("✅ Rebuilt and back online.").queue();
      cleanup();
      return;
    }
    final String last = trimOrNull(readFile(LAST_COMMIT_FILE));
    if (head.equals(last)) {
      channel.sendMessage("✅ Rebuilt and back online - no committed code changes.").queue();
      cleanup();
      return;
    }

    final String range = (last != null && commitExists(last)) ? last + "..HEAD" : "HEAD~1..HEAD";
    // --stat keeps every path visible (including the excluded blobs); the diff
    // body spends its budget only on files whose contents are worth reading.
    final String stat = git("diff", "--stat", range, "--", ":(exclude)logs");
    final String diff = orderedDiff(range);
    final String commits = git("log", "--no-merges", "--format=- %s", range);

    if (diff == null || diff.isBlank()) {
      channel.sendMessage("✅ Rebuilt and back online - only routine/log changes were committed.")
          .queue();
      writeLastCommit(head);
      cleanup();
      return;
    }

    final String shortHash = head.length() >= 7 ? head.substring(0, 7) : head;
    final String summary = summarize(commits, stat, diff);
    final String body = (summary != null && !summary.isBlank())
        ? summary
        : "_(Claude summary unavailable)_\nCommits:\n" + safe(commits);
    channel.sendMessage(
        "🔧 **Rebuild summary** - commit `" + shortHash + "`\n" + truncate(body, MAX_DISCORD_CHARS))
        .queue();
    writeLastCommit(head);
    cleanup();
  }

  /**
   * The diff, with real source code FIRST.
   *
   * <p>git emits diffs in path order, which on this repo means docs and data are
   * handed over before {@code src/} - so on a large rebuild the truncation limit
   * was reached while still inside the markdown, and the code that actually
   * changed behaviour never got summarised. Source and scripts go first now, and
   * everything else spends whatever budget is left.
   */
  private static String orderedDiff(final String range) {
    final List<String> code = new ArrayList<>(List.of("diff", range, "--", "src", "scripts"));
    final List<String> rest = new ArrayList<>(List.of("diff", range, "--", "."));
    rest.add(":(exclude)src");
    rest.add(":(exclude)scripts");
    rest.addAll(EXCLUDED_PATHS);

    final String codeDiff = safeBlank(git(code.toArray(new String[0])));
    final String restDiff = safeBlank(git(rest.toArray(new String[0])));
    if (codeDiff.isBlank()) {
      return restDiff;
    }
    if (restDiff.isBlank()) {
      return codeDiff;
    }
    return codeDiff + "\n" + restDiff;
  }

  private static String safeBlank(final String s) {
    return s == null ? "" : s;
  }

  // ── Claude (Haiku) ───────────────────────────────────────────────────────

  private static String summarize(final String commits, final String stat, final String diff) {
    final String prompt = "Commit message(s):\n" + safe(commits)
        + "\n\nChanged files:\n" + safe(stat)
        + "\n\nCode diff:\n" + truncate(diff, MAX_DIFF_CHARS);
    final List<String> cmd = List.of(
        "claude", "--print", "--model", "haiku", "--dangerously-skip-permissions",
        "--system-prompt", SYSTEM_PROMPT, prompt);
    try {
      final ProcessBuilder pb = new ProcessBuilder(cmd);
      pb.directory(new File(PROJECT_DIR));
      pb.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
      pb.redirectErrorStream(false);
      final Process process = pb.start();
      final StringBuilder out = new StringBuilder();
      try (BufferedReader reader = new BufferedReader(
          new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          out.append(line).append('\n');
        }
      }
      if (!process.waitFor(CLAUDE_TIMEOUT_SEC, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        logger.warn("Claude Haiku summary timed out");
        return null;
      }
      return out.toString().trim();
    } catch (final IOException e) {
      logger.error("Claude Haiku summary failed", e);
      return null;
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }

  // ── git ──────────────────────────────────────────────────────────────────

  private static boolean commitExists(final String ref) {
    return git("cat-file", "-e", ref + "^{commit}") != null;
  }

  /** Runs a git command in the project dir; returns trimmed stdout, or null on failure. */
  private static String git(final String... args) {
    final List<String> cmd = new ArrayList<>();
    cmd.add("git");
    cmd.add("-C");
    cmd.add(PROJECT_DIR);
    for (final String a : args) {
      cmd.add(a);
    }
    try {
      final Process process = new ProcessBuilder(cmd).redirectErrorStream(false).start();
      final StringBuilder out = new StringBuilder();
      try (BufferedReader reader = new BufferedReader(
          new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          out.append(line).append('\n');
        }
      }
      if (!process.waitFor(30, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        return null;
      }
      return process.exitValue() == 0 ? out.toString().trim() : null;
    } catch (final IOException e) {
      logger.error("git {} failed", String.join(" ", args), e);
      return null;
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }

  // ── state files ──────────────────────────────────────────────────────────

  /** Opens (or reuses) the DM channel to the rebuild requester, or null if it can't. */
  static MessageChannel resolveDmChannel(final JDA jda, final String userId) {
    if (userId == null || userId.isBlank()) {
      return null;
    }
    try {
      return jda.retrieveUserById(userId).complete().openPrivateChannel().complete();
    } catch (final RuntimeException e) {
      logger.warn("Rebuild summary: DM open failed for user {}: {}", userId, e.getMessage());
      return null;
    }
  }

  /**
   * Resolves the originating channel or thread by id. Works for both text channels and coding
   * threads (both are {@link MessageChannel}s); returns null when it is not in cache - e.g. an
   * archived thread the restart did not reload - so we skip rather than fall back to a DM.
   */
  private static MessageChannel resolveChannel(final JDA jda, final String channelId) {
    if (channelId == null || channelId.isBlank()) {
      return null;
    }
    try {
      return jda.getChannelById(MessageChannel.class, channelId);
    } catch (final RuntimeException e) {
      logger.warn("Rebuild summary: channel lookup failed for {}: {}", channelId, e.getMessage());
      return null;
    }
  }

  private static String readRequest() {
    try {
      return Files.readString(REQUEST_FILE);
    } catch (final IOException e) {
      logger.error("Could not read rebuild_request.json", e);
      return null;
    }
  }

  /** True only when the request explicitly asked to be DM'd; defaults to false. */
  static boolean wantsDm(final String json) {
    try {
      final JsonObject o = JsonParser.parseString(json).getAsJsonObject();
      return o.has("dm") && !o.get("dm").isJsonNull() && o.get("dm").getAsBoolean();
    } catch (final RuntimeException e) {
      return false;
    }
  }

  /** Pure extractor for a single string field of the rebuild-request JSON; null if absent/bad. */
  static String parseRequestField(final String json, final String field) {
    try {
      final JsonObject o = JsonParser.parseString(json).getAsJsonObject();
      return o.has(field) ? o.get(field).getAsString() : null;
    } catch (final RuntimeException e) {
      return null;
    }
  }

  private static void writeLastCommit(final String head) {
    try {
      Files.writeString(LAST_COMMIT_FILE, head, StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.warn("Failed to write last_summarized_commit.txt", e);
    }
  }

  private static void cleanup() {
    deleteQuietly(REQUEST_FILE);
    deleteQuietly(STATUS_FILE);
  }

  private static void deleteQuietly(final Path path) {
    try {
      Files.deleteIfExists(path);
    } catch (final IOException e) {
      logger.warn("Failed to delete {}", path, e);
    }
  }

  private static String readFile(final Path path) {
    try {
      return Files.exists(path) ? Files.readString(path) : null;
    } catch (final IOException e) {
      logger.warn("Failed to read {}", path, e);
      return null;
    }
  }

  // ── formatting ───────────────────────────────────────────────────────────

  private static String trimOrNull(final String s) {
    if (s == null) {
      return null;
    }
    final String t = s.trim();
    return t.isEmpty() ? null : t;
  }

  private static String safe(final String s) {
    return s == null ? "(none)" : s;
  }

  private static String truncate(final String s, final int max) {
    if (s == null) {
      return "";
    }
    return s.length() > max ? s.substring(0, max) + "\n…(truncated)" : s;
  }

  private static String codeBlock(final String s) {
    final String body = truncate(s == null ? "" : s, 1500);
    return "```\n" + body + "\n```";
  }
}
