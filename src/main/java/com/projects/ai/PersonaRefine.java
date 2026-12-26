package com.projects.ai;

import com.projects.botconfig.AppPaths;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class PersonaRefine {

  private static final Logger logger = LoggerFactory.getLogger(PersonaRefine.class);
  private static final ZoneId EST = ZoneId.of("America/New_York");
  static final Path PERSONAS = Paths.get(AppPaths.PROJECT_DIR, "personas");
  static final Path JOURNAL_DIR = Paths.get(AppPaths.PROJECT_DIR, "data", "persona_refinements");
  private static final Path AVATARS = PERSONAS.resolve("avatars");
  private static final List<String> REQUIRED =
      List.of("## Voice", "## Typing", "## Sample lines", "## Scenes", "Under information load");
  
  static final int MAX_CHARS = 8000;
  /** Nights of changelog kept; the refine prompt reads the whole journal. */
  static final int JOURNAL_NIGHTS = 7;
  /** Audit notes ("closed 9 of 38 on 11-09", "34 in the logs") belong in the journal. */
  private static final Pattern AUDIT_NOTE = Pattern.compile(
      "(?i)\\bin (?:the )?logs\\b|\\b(?:opened|closed|ran) \\d+ (?:of|times)\\b|\\bon 1[0-2]-\\d\\d\\b");
  private static final Pattern IMAGE_LINE = Pattern.compile("(?m)^IMAGE: *(\\S+)\\s*$");

  private static final String SYSTEM_PROMPT =
      "You maintain a Discord bot's roleplay persona file. Use your tools to read the files you "
      + "are pointed to and do the work, then reply with ONLY what is asked for. Never use an em "
      + "dash anywhere.";

  private PersonaRefine() {}

  
  static void run(final String persona) {
    try {
      refineFile(persona);
    } catch (final Exception e) {
      logger.warn("Persona refine failed for {}: {}", persona, e.getMessage());
    }
    if (PersonaAvatar.isLocked(persona)) {
      logger.info("Persona avatar for {} was chosen by hand - left alone", persona);
      return;
    }
    try {
      refreshAvatar(persona);
    } catch (final Exception e) {
      logger.warn("Persona avatar refresh failed for {}: {}", persona, e.getMessage());
    }
  }

  private static void refineFile(final String persona) throws IOException {
    final Path file = PERSONAS.resolve(persona + ".md");
    if (!Files.exists(file)) {
      return;
    }
    final String before = Files.readString(file, StandardCharsets.UTF_8);
    Files.createDirectories(JOURNAL_DIR);
    final Path backup = JOURNAL_DIR.resolve(persona + ".md.bak");
    Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
    ClaudeCallLog.markProgrammatic("persona-refine");
    final String out = ClaudeCliRunner.runWaiting(refinePrompt(persona), "opus",
        "Read,Grep,Glob,Edit", null, 900, SYSTEM_PROMPT);
    final String after = Files.readString(file, StandardCharsets.UTF_8);
    final String problem = validate(before, after);
    if (problem != null) {
      Files.copy(backup, file, StandardCopyOption.REPLACE_EXISTING);
      logger.warn("Persona refine for {} rolled back: {}", persona, problem);
      return;
    }
    if (out != null && !out.isBlank() && !after.equals(before)) {
      final Path journal = JOURNAL_DIR.resolve(persona + ".md");
      final String old = Files.exists(journal)
          ? Files.readString(journal, StandardCharsets.UTF_8) : "";
      Files.writeString(journal, lastNights(old + "## " + LocalDate.now(EST) + "\n\n"
          + out.strip().replace("—", " - ") + "\n\n", JOURNAL_NIGHTS), StandardCharsets.UTF_8);
      logger.info("Persona {} refined ({} -> {} chars)", persona, before.length(), after.length());
    }
  }

  
  static String validate(final String before, final String after) {
    if (after == null || !after.startsWith("# ")) {
      return "lost the # Name first line";
    }
    for (final String section : REQUIRED) {
      if (!after.contains(section)) {
        return "lost " + section;
      }
    }
    if (after.indexOf('—') >= 0) {
      return "em dash";
    }
    if (auditNotes(after) > auditNotes(before)) {
      return "audit notes (dates, counts) written into the persona";
    }
    final boolean oversized = before.length() > MAX_CHARS;
    if (after.length() > MAX_CHARS && (!oversized || after.length() > before.length() * 0.85)) {
      return "over the " + MAX_CHARS + " char cap: " + before.length() + " to " + after.length();
    }
    // An oversized file is allowed to come down to the cap in one night.
    final double floor = oversized ? Math.min(MAX_CHARS, before.length()) * 0.7 : before.length() * 0.7;
    if (after.length() < floor || after.length() > before.length() * 1.3) {
      return "size swung from " + before.length() + " to " + after.length();
    }
    return null;
  }

  private static long auditNotes(final String text) {
    return AUDIT_NOTE.matcher(text).results().count();
  }

  /** The last {@code nights} "## yyyy-mm-dd" entries of the journal. */
  static String lastNights(final String journal, final int nights) {
    final String[] entries = journal.split("(?m)^(?=## \\d{4}-\\d\\d-\\d\\d)");
    final int from = Math.max(0, entries.length - nights);
    return String.join("", java.util.Arrays.copyOfRange(entries, from, entries.length));
  }

  static String refinePrompt(final String persona) {
    return """
        You are refining personas/%1$s.md, the character the bot plays. Read personas/README.md \
        first: it is the format spec and it is enforced by tests. Then read the persona file and \
        data/persona_refinements/%1$s.md if it exists (what earlier nights already changed, build \
        on it, do not undo it).

        Then study how the bot has ACTUALLY been talking as this character. Grep across ALL of \
        logs/conversations/*.md for the bot's replies (lines after "**R (bot)**"; this character's \
        replies carry its custom emojis, e.g. ":%1$s_" or "<:%1$s_"). Look at the whole history and \
        at the last few days in particular. Count the phrases, openers, swears, structures and \
        closers that keep coming back (use Grep -c across the files to get real counts). Anything \
        worn out is a problem: the file is teaching it.

        Then Edit the persona file. Tonight is a small change for variety, not a rewrite:
        - Swap out up to six sample lines and up to two scenes: the worn ones first. Every line you \
        add replaces one you remove.
        - A phrase that is overused gets removed from the file. Do not add a rule, a date, a count \
        or a note about it: those go in your changelog only. That is what bloated this file before.
        - Check the temperature against the source. If the replies have gone composed (measured \
        explanations, polished comebacks, explaining his own jokes), pick new lines that give him \
        back his real fuse. A fuse is for nonsense, never for a real question.
        - The file is about how he talks and nothing else. Never add anything about refusing, \
        answering less, skipping sources, not searching, or getting shorter when asked again.
        - Do not make up current facts in a scene (prices, release dates, patch numbers).
        - Keep every required section and the worked informational scene between 450 and 1000 \
        characters. The whole file stays at or under %2$d characters, and near its current size if \
        it is already under that. If it is over, cut it down: merge rules, drop examples. No em \
        dashes anywhere.

        When done, reply with a short plain changelog: the overused things you found with their \
        counts, and what you changed. Under 150 words.
        """.formatted(persona, MAX_CHARS);
  }

  private static void refreshAvatar(final String persona) throws IOException {
    final Path tmpDir = Files.createTempDirectory("persona-avatar-");
    ClaudeCallLog.markProgrammatic("persona-avatar");
    final String out = ClaudeCliRunner.runWaiting(avatarPrompt(persona, tmpDir), "sonnet",
        "Read,Grep,Glob,WebSearch,WebFetch,Bash", null, 600, SYSTEM_PROMPT);
    final Path image = imagePath(out, tmpDir);
    if (image == null) {
      logger.warn("Persona avatar for {}: no verified image came back", persona);
      return;
    }
    final BufferedImage img = ImageIO.read(image.toFile());
    if (img == null || Math.min(img.getWidth(), img.getHeight()) < 128) {
      logger.warn("Persona avatar for {}: {} is not a usable image", persona, image);
      return;
    }
    Files.createDirectories(AVATARS);
    for (final String ext : new String[] {".png", ".jpg", ".jpeg", ".gif"}) {
      Files.deleteIfExists(AVATARS.resolve(persona + ext));
    }
    ImageIO.write(squareCrop(img), "png", AVATARS.resolve(persona + ".png").toFile());
    PersonaAvatar.forceReapply(persona);
    logger.info("Persona avatar for {} replaced from {}", persona, image.getFileName());
  }

  /** Largest square, centred sideways but kept high, because portraits put the face near the top. */
  static BufferedImage squareCrop(final BufferedImage img) {
    final int side = Math.min(img.getWidth(), img.getHeight());
    final BufferedImage out = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
    final java.awt.Graphics2D g = out.createGraphics();
    g.drawImage(img.getSubimage((img.getWidth() - side) / 2, (img.getHeight() - side) / 6,
        side, side), 0, 0, null);
    g.dispose();
    return out;
  }

  /** The IMAGE: path from Claude's reply, only if it really is inside the temp dir we gave it. */
  static Path imagePath(final String out, final Path tmpDir) {
    if (out == null) {
      return null;
    }
    final Matcher m = IMAGE_LINE.matcher(out);
    if (!m.find()) {
      return null;
    }
    final Path p = Paths.get(m.group(1)).toAbsolutePath().normalize();
    return p.startsWith(tmpDir.toAbsolutePath().normalize()) && Files.isRegularFile(p) ? p : null;
  }

  static String avatarPrompt(final String persona, final Path tmpDir) {
    return """
        Read personas/%1$s.md to see which character this is, and data/persona_moods/%1$s.md if \
        it exists for today's mood. Find a NEW profile picture of that exact character (the real \
        character from the show/source, a still, screenshot, or art) that fits today's mood. Use \
        WebSearch/WebFetch to find a direct image URL, download it with Bash curl into %2$s, then \
        Read the downloaded file to look at it and confirm it really is that character, the face \
        is clearly visible, and it would read well as a small square avatar. If not, try another. \
        Do not reuse personas/avatars/%1$s.png.

        Reply with exactly one line: IMAGE: <absolute path of the verified file>
        or NONE if you could not find a good one.
        """.formatted(persona, tmpDir.toAbsolutePath());
  }
}
