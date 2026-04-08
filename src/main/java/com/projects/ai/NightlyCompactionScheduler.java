package com.projects.ai;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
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

  private NightlyCompactionScheduler() {}

  public static void start() {
    final long delaySeconds = secondsUntilNextRun();
    logger.info("Nightly compaction scheduled in {} seconds (~{} hours)",
        delaySeconds, delaySeconds / 3600);

    scheduler.scheduleAtFixedRate(
        NightlyCompactionScheduler::runCompaction,
        delaySeconds,
        TimeUnit.DAYS.toSeconds(1),
        TimeUnit.SECONDS
    );
  }

  private static long secondsUntilNextRun() {
    final ZonedDateTime now = ZonedDateTime.now(EST);
    ZonedDateTime next = now.toLocalDate().atTime(23, 59, 0).atZone(EST);
    if (!now.isBefore(next)) {
      next = next.plusDays(1);
    }
    return ChronoUnit.SECONDS.between(now, next);
  }

  private static void runCompaction() {
    final String today = LocalDate.now(EST).toString();
    logger.info("Running nightly compaction for {}", today);

    final String prompt = """
[text kept private]
""".formatted(today);

    try {
      ClaudeCliRunner.run(prompt, "sonnet", "[text kept private]", null);
      logger.info("Nightly compaction complete for {}", today);
    } catch (final Exception e) {
      logger.error("Nightly compaction failed for {}: {}", today, e.getMessage());
    }
  }
}
