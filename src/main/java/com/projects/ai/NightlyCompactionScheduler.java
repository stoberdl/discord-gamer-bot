package com.projects.ai;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class NightlyCompactionScheduler {

  private static final Logger logger = LoggerFactory.getLogger(NightlyCompactionScheduler.class);
  private static final ZoneId EST = ZoneId.of("America/New_York");
  private static final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "nightly-compaction");
        t.setDaemon(true);
        return t;
      });

  private static final Pattern LAST_COMPACTED_PATTERN =
      Pattern.compile("Last compacted: (\\d{4}-\\d{2}-\\d{2})");
  private static final String TOOLS = "Read,Write,Edit,Glob,Grep";
  /** Java-owned tracker file - written after each successful compaction, never depends on Claude. */
  private static final String LAST_COMPACTED_FILE =
      com.projects.botconfig.AppPaths.PROJECT_DIR + "/logs/last_compacted.txt";
  
  private static final String STATUS_CHANNEL_ID = "1424909087539200010";
  private static final String DEBUG_LOG =
      com.projects.botconfig.AppPaths.PROJECT_DIR + "/logs/daily_debug.log";
  private static final DateTimeFormatter DEBUG_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

  
  private static final String COMPACTION_SYSTEM_PROMPT =
      "You are a file processing assistant. You have access to Read, Write, Edit, Glob, and Grep tools. "
      + "When given instructions to read files and update them, do exactly that - use your tools, "
      + "make the changes, and confirm when done. Do not roleplay or chat. Just execute the task.";

  private static void debugLog(final String msg) {
    try (PrintWriter pw = new PrintWriter(new FileWriter(DEBUG_LOG, true))) {
      pw.println("[" + LocalDateTime.now(EST).format(DEBUG_FMT) + "] [COMPACTION] " + msg);
    } catch (final IOException e) {
      logger.warn("Could not append to {}: {}", DEBUG_LOG, e.toString());
    }
  }

  private static JDA jda;

  private NightlyCompactionScheduler() {}

  public static void start(final JDA jdaInstance) {
    jda = jdaInstance;
    final long delaySeconds = secondsUntilNextRun();
    logger.info("Nightly compaction scheduled in {} seconds (~{} hours)",
        delaySeconds, delaySeconds / 3600);
    final String eta = (delaySeconds / 3600) + "h " + ((delaySeconds % 3600) / 60) + "m";
    debugLog("Scheduler started - next run in " + eta);
    sendStatus(":clock1130: Nightly compaction scheduled - next run in `" + eta + "`");

    scheduler.scheduleAtFixedRate(
        () -> Thread.startVirtualThread(NightlyCompactionScheduler::runCompactionForToday),
        delaySeconds,
        TimeUnit.DAYS.toSeconds(1),
        TimeUnit.SECONDS
    );

    // Catch up any missed compactions from previous days on startup
    Thread.startVirtualThread(NightlyCompactionScheduler::catchUpMissedDays);
  }

  /** On startup, compact any days that have log files but were never processed. */
  private static void catchUpMissedDays() {
    // Let the bot finish initializing before doing file I/O
    try { Thread.sleep(20_000); } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return;
    }

    final LocalDate lastCompacted = readLastCompactedDate();
    final LocalDate today = LocalDate.now(EST);
    final LocalDate yesterday = today.minusDays(1);

    if (lastCompacted == null) {
      logger.info("Could not read last compacted date - skipping catch-up");
      sendStatus(":warning: Catch-up skipped - could not read last compacted date from master log");
      return;
    }

    // Find all days with log files that haven't been compacted yet (up to yesterday)
    final List<LocalDate> missed = new ArrayList<>();
    if (lastCompacted.isBefore(yesterday)) {
      LocalDate date = lastCompacted.plusDays(1);
      while (!date.isAfter(yesterday)) {
        final File logFile = new File(com.projects.botconfig.AppPaths.PROJECT_DIR + "/logs/conversations/" + date + ".md");
        if (logFile.exists()) {
          missed.add(date);
        }
        date = date.plusDays(1);
      }
    }

    if (missed.isEmpty()) {
      logger.info("Compaction catch-up: nothing missed (last compacted: {})", lastCompacted);
      debugLog("Catch-up: nothing missed. Last compacted=" + lastCompacted + " yesterday=" + yesterday);
      sendStatus(":white_check_mark: Catch-up check complete - last compacted: `" + lastCompacted + "`, nothing missed");
    } else {
      logger.info("Catch-up: compacting {} missed day(s): {}", missed.size(), missed);
      debugLog("Catch-up: found " + missed.size() + " missed day(s): " + missed);
      sendStatus(":arrows_counterclockwise: Catch-up: found `" + missed.size() + "` uncompacted day(s): " + missed);
      for (final LocalDate missedDate : missed) {
        runCompactionFor(missedDate.toString());
      }
    }
  }

  private static LocalDate readLastCompactedDate() {
    // Primary: Java-owned tracker file - always authoritative if it exists
    final File tracker = new File(LAST_COMPACTED_FILE);
    if (tracker.exists()) {
      try {
        final String raw = Files.readString(tracker.toPath()).trim();
        final LocalDate date = LocalDate.parse(raw);
        logger.info("Last compacted date from tracker file: {}", date);
        return date;
      } catch (final Exception e) {
        logger.warn("Could not parse tracker file {}: {}", LAST_COMPACTED_FILE, e.getMessage());
      }
    }
    // Fallback: parse master_log.md (legacy, for first-time runs before tracker exists)
    try {
      final File masterLog =
          new File(com.projects.botconfig.AppPaths.PROJECT_DIR + "/logs/master_log.md");
      if (!masterLog.exists()) return null;
      final String content = Files.readString(masterLog.toPath());
      final Matcher m = LAST_COMPACTED_PATTERN.matcher(content);
      LocalDate last = null;
      while (m.find()) {
        last = LocalDate.parse(m.group(1));
      }
      if (last != null) {
        logger.info("Last compacted date from master_log.md (fallback): {}", last);
      }
      return last;
    } catch (final IOException e) {
      logger.warn("Could not read master_log.md for last compacted date: {}", e.getMessage());
      return null;
    }
  }

  /** Writes the compacted date to the Java-owned tracker file. Never depends on Claude. */
  private static void writeLastCompactedDate(final LocalDate date) {
    try {
      final File tracker = new File(LAST_COMPACTED_FILE);
      tracker.getParentFile().mkdirs();
      Files.writeString(tracker.toPath(), date.toString());
      logger.info("Wrote last compacted date to tracker: {}", date);
    } catch (final IOException e) {
      logger.error("Failed to write last compacted date to tracker file: {}", e.getMessage());
    }
  }

  private static long secondsUntilNextRun() {
    final ZonedDateTime now = ZonedDateTime.now(EST);
    ZonedDateTime next = now.toLocalDate().atTime(23, 59, 0).atZone(EST);
    if (!now.isBefore(next)) {
      next = next.plusDays(1);
    }
    return ChronoUnit.SECONDS.between(now, next);
  }

  private static void runCompactionForToday() {
    runCompactionFor(LocalDate.now(EST).toString());
  }

  private static void runCompactionFor(final String date) {
    logger.info("Running compaction for {}", date);
    debugLog("Compaction starting for " + date);
    sendStatus(":brain: Compaction started for `" + date + "`...");

    // Check if log file exists before running
    final File logFile = new File(com.projects.botconfig.AppPaths.PROJECT_DIR + "/logs/conversations/" + date + ".md");
    if (!logFile.exists()) {
      logger.warn("No conversation log found for {} - skipping", date);
      debugLog("No conversation log found for " + date + " - skipping");
      sendStatus(":warning: No conversation log found for `" + date + "` - skipping");
      return;
    }

    final String prompt = """
        Read today's Discord conversation log at logs/conversations/%s.md \
        and the master log at logs/master_log.md. Then do the following:

        1. Extract meaningful new facts: who said what, relationships, game stats, server lore, \
        preferences. Only log things actually said by Discord users - never invent or infer facts.

        2. CORRECT any inaccuracies in the master log: if today's log shows a fact was wrong \
        (e.g. someone was misidentified, an event was misattributed), update the master log \
        to reflect what users actually said. Mark corrections clearly.

        3. Add a new compaction section at the bottom for today's date with the \
        compacted summary. Do not duplicate existing entries.

        4. Update the "Last compacted" line at the bottom of master_log.md to today's date (%s). \
        The line must look exactly like: *Last compacted: %s*
        """.formatted(date, date, date);

    try {
      debugLog("Calling ClaudeCliRunner.runWaiting for " + date + "...");
      ClaudeCallLog.markProgrammatic("nightly-compaction-scheduler");
      final String result = ClaudeCliRunner.runWaiting(prompt, "sonnet", TOOLS, null, 300, COMPACTION_SYSTEM_PROMPT);
      if (result == null) {
        debugLog("Compaction FAILED for " + date + ": result was null (semaphore timeout?)");
        sendStatus(":x: Compaction FAILED for `" + date + "`: timed out waiting for Claude lock");
      } else if (result.startsWith("Request timed out") || result.startsWith("Failed to run Claude")) {
        debugLog("Compaction FAILED for " + date + ": " + result.substring(0, Math.min(result.length(), 200)));
        sendStatus(":x: Compaction FAILED for `" + date + "`: `" + result.substring(0, Math.min(result.length(), 200)) + "`");
      } else {
        debugLog("Compaction complete for " + date + " - result length=" + result.length());
        logger.info("Compaction complete for {}", date);
        writeLastCompactedDate(LocalDate.parse(date));
        sendStatus(":white_check_mark: Compaction complete for `" + date + "`");
      }
    } catch (final Exception e) {
      logger.error("Compaction failed for {}: {}", date, e.getMessage());
      debugLog("Compaction exception for " + date + ": " + e.getMessage());
      sendStatus(":x: Compaction exception for `" + date + "`: `" + e.getMessage() + "`");
    }
  }

  private static void sendStatus(final String message) {
    if (jda == null) return;
    try {
      final TextChannel channel = jda.getTextChannelById(STATUS_CHANNEL_ID);
      if (channel != null) {
        channel.sendMessage(message).queue(null, err -> logger.warn("Failed to send compaction status: {}", err.getMessage()));
      }
    } catch (final Exception e) {
      logger.warn("sendStatus failed: {}", e.getMessage());
    }
  }
}
