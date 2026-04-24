package com.projects.ai;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

  private NightlyCompactionScheduler() {}

  public static void start() {
    final long delaySeconds = secondsUntilNextRun();
    logger.info("Nightly compaction scheduled in {} seconds (~{} hours)",
        delaySeconds, delaySeconds / 3600);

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
    if (lastCompacted == null) {
      logger.info("[text kept private]");
      return;
    }

    final LocalDate yesterday = LocalDate.now(EST).minusDays(1);
    if (!lastCompacted.isBefore(yesterday)) {
      logger.info("Compaction up to date (last: {})", lastCompacted);
      return;
    }

    final List<LocalDate> missed = new ArrayList<>();
    LocalDate date = lastCompacted.plusDays(1);
    while (!date.isAfter(yesterday)) {
      final File logFile = new File("/app/project/logs/conversations/" + date + ".md");
      if (logFile.exists()) {
        missed.add(date);
      }
      date = date.plusDays(1);
    }

    if (missed.isEmpty()) {
      logger.info("[text kept private]");
      return;
    }

    logger.info("Catch-up: compacting {} missed day(s): {}", missed.size(), missed);
    for (final LocalDate missedDate : missed) {
      runCompactionFor(missedDate.toString());
    }
  }

  private static LocalDate readLastCompactedDate() {
    try {
      final File masterLog = new File("[text kept private]");
      if (!masterLog.exists()) return null;
      final String content = Files.readString(masterLog.toPath());
      final Matcher m = LAST_COMPACTED_PATTERN.matcher(content);
      LocalDate last = null;
      while (m.find()) {
        last = LocalDate.parse(m.group(1));
      }
      return last;
    } catch (final IOException e) {
      logger.warn("Could not read master_log.md for last compacted date: {}", e.getMessage());
      return null;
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

    final String prompt = """
[text kept private]
""".formatted(date, date);

    try {
      final String result = ClaudeCliRunner.runWaiting(prompt, "sonnet", TOOLS, null, 300);
      if (result == null || result.startsWith("Another AI request") || result.startsWith("Request timed out")
          || result.startsWith("Claude returned an error") || result.startsWith("Failed to run Claude")) {
        logger.warn("Compaction failed for {}: {}", date, result);
      } else {
        logger.info("Compaction complete for {}", date);
      }
    } catch (final Exception e) {
      logger.error("Compaction failed for {}: {}", date, e.getMessage());
    }
  }
}
