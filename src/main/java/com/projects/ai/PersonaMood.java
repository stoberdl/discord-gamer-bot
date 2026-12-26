package com.projects.ai;

import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class PersonaMood {

  private static final Logger logger = LoggerFactory.getLogger(PersonaMood.class);
  private static final ZoneId EST = ZoneId.of("America/New_York");
  static final Path DIR = Paths.get(AppPaths.PROJECT_DIR, "data", "persona_moods");
  static final Duration MAX_AGE = Duration.ofHours(36);
  private static final Pattern MOOD_LINE = Pattern.compile("(?m)^Mood: (.+)$");

  /** The roll. Each one is a direction, Claude turns it into this character's version of it. */
  static final List<String> MOODS = List.of(
      "cranky - slept badly, short fuse, badmouths more, less patience for dumb questions",
      "suspicious - paranoid streak, reads every message for what it is hiding, keeps receipts",
      "dramatic - a big day at work, everything is high stakes, confrontations and grudges",
      "good mood - something went right, loose and almost friendly, still himself underneath",
      "tired - worn down, dry, flat, says less and means more",
      "smug - just got proven right about something, enjoying it, insufferable about it",
      "restless - bored and itching for something to happen, picks small fights to pass time",
      "focused - locked in on the job, all business, efficient and cold");

  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "persona-mood");
        t.setDaemon(true);
        return t;
      });

  private static final String SYSTEM_PROMPT =
      "You write short character notes for a Discord bot's roleplay persona. Use Read/Grep/Glob "
      + "to look at the files you are pointed to, then reply with ONLY the requested markdown "
      + "block and nothing else. Never use an em dash.";

  private PersonaMood() {}

  public static void start() {
    final long delay = secondsUntil(ZonedDateTime.now(EST), 1);
    logger.info("Persona mood refresh scheduled in {}s", delay);
    SCHED.scheduleAtFixedRate(() -> Thread.startVirtualThread(PersonaMood::refreshAll),
        delay, TimeUnit.DAYS.toSeconds(1), TimeUnit.SECONDS);
  }

  
  static long secondsUntil(final ZonedDateTime now, final int hour) {
    ZonedDateTime next = now.toLocalDate().atTime(hour, 0).atZone(EST);
    if (!now.isBefore(next)) {
      next = next.plusDays(1);
    }
    return ChronoUnit.SECONDS.between(now, next);
  }

  static void refreshAll() {
    final String active = PersonaRotation.activePersona();
    if (active != null) {
      PersonaRefine.run(active);
    }
    for (final String persona : PersonaStore.available()) {
      try {
        refresh(persona, new Random());
      } catch (final Exception e) {
        logger.warn("Mood refresh failed for {}: {}", persona, e.getMessage());
      }
    }
  }

  private static void refresh(final String persona, final Random rng) throws IOException {
    final Path file = DIR.resolve(persona + ".md");
    final String previous = Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
    final String mood = pickMood(previousMood(previous), rng);
    final String yesterday = LocalDate.now(EST).minusDays(1).toString();
    ClaudeCallLog.markProgrammatic("persona-mood");
    final String out = ClaudeCliRunner.runWaiting(prompt(persona, mood, yesterday), "sonnet",
        "Read,Grep,Glob", null, 300, SYSTEM_PROMPT);
    if (out == null || out.isBlank() || out.startsWith("Request timed out")
        || out.startsWith("Failed to run Claude")) {
      logger.warn("Mood refresh for {} got no usable output", persona);
      return;
    }
    Files.createDirectories(DIR);
    Files.writeString(file, render(mood, out), StandardCharsets.UTF_8);
    logger.info("Mood for {} today: {}", persona, mood);
  }

  /** A mood from the roll that is not the one he had yesterday. */
  static String pickMood(final String previous, final Random rng) {
    final List<String> pool = new ArrayList<>(MOODS);
    if (previous != null) {
      pool.removeIf(m -> m.equals(previous));
    }
    return pool.get(rng.nextInt(pool.size()));
  }

  static String previousMood(final String overlay) {
    final Matcher m = MOOD_LINE.matcher(overlay == null ? "" : overlay);
    return m.find() ? m.group(1).trim() : null;
  }

  static String prompt(final String persona, final String mood, final String yesterday) {
    return """
        Read personas/%1$s.md - that character is who the bot plays. Then Grep \
        logs/conversations/%2$s.md (and the day before if that is thin) for the bot's replies \
        (lines after "**R (bot)**") to see how it actually talked.

        Today's mood for this character: %3$s.

        Write a markdown block with exactly these parts, under 250 words total:
        ## Today
        Two or three sentences, in plain description, of what is going on with him today and how \
        it changes delivery: shorter or longer fuse, more or less suspicion, what he picks at. Stay \
        faithful to the source material's version of the character: how he really acts and speaks \
        on the show, his real mannerisms, not a parody. The mood is a tint, not a new person. \
        No mood takes away his bark: a quiet or cold day still snaps when pushed, and never has \
        him narrating his own composure or explaining his jokes.
        ## Fresh lines
        Four or five new first-person lines in today's mood that he has NOT said in the logs.
        ## Retired today
        Up to six phrases, openers or bits you saw repeated in his recent replies. Quote them. \
        He does not use these today.

        No em dashes. Output only the block.
        """.formatted(persona, yesterday, mood);
  }

  /** The stored overlay: a Mood line Java can read back tomorrow, then Claude's block. */
  static String render(final String mood, final String claudeOut) {
    return "Mood: " + mood + "\n\n" + claudeOut.strip().replace("—", " - ") + "\n";
  }

  
  public static String overlay(final String persona) {
    return overlay(DIR.resolve(persona + ".md"), Instant.now());
  }

  static String overlay(final Path file, final Instant now) {
    try {
      if (!Files.exists(file)) {
        return "";
      }
      final Instant written = Files.getLastModifiedTime(file).toInstant();
      if (Duration.between(written, now).compareTo(MAX_AGE) > 0) {
        return "";
      }
      final String body = Files.readString(file, StandardCharsets.UTF_8)
          .replaceFirst("(?m)^Mood: .*\\n+", "").strip();
      return body.isEmpty() ? "" : "# Your mood today\n\nThis sits on top of everything above "
          + "for today only. Same character, different day. It colours the wording and nothing else: "
          + "a tired or angry mood still looks everything up and answers in full.\n\n" + body;
    } catch (final IOException e) {
      logger.warn("Could not read mood overlay {}: {}", file, e.getMessage());
      return "";
    }
  }
}
