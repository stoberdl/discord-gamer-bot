package com.projects.ai;

import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class PersonaStore {
  private static final Logger logger = LoggerFactory.getLogger(PersonaStore.class);

  private static final Path DIR = Paths.get(AppPaths.PROJECT_DIR, "personas");
  private static final String SHARED = "_shared";
  private static final int MAX_ENTRIES = 500;

  /** Leading text of the subtext footer every chat reply carries. */
  public static final String FOOTER_PREFIX = "-# persona: ";

  /**
   * The emoji people react with to vote a character out. Deliberately not 💀, which this server
   * already uses to mean "lmao" - a laughing reaction must never quietly count as an execution.
   */
  public static final String KILL_EMOJI = "🔫";

  /**
   * Matches the footer as its own final line so a vote can rewrite the tally in place. The name is
   * lazy and the tally is optional and emoji-agnostic, so footers written before the kill vote
   * shipped, and ones written while it still used a different emoji, both still parse - otherwise
   * a message already on screen would stop being attributable to the character that wrote it.
   */
  private static final Pattern FOOTER_PATTERN = Pattern.compile(
      "\\n" + Pattern.quote(FOOTER_PREFIX) + "(.+?)(?: · \\S+ kill \\d+/\\d+)?$");

  
  private static final Map<String, String> SESSION_PERSONA = Collections.synchronizedMap(
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, String> eldest) {
          return size() > MAX_ENTRIES;
        }
      });

  private PersonaStore() {}

  
  public static List<String> installed() {
    try (Stream<Path> files = Files.list(DIR)) {
      final List<String> names = new ArrayList<>();
      files.map(p -> p.getFileName().toString())
          .filter(n -> n.endsWith(".md"))
          .map(n -> n.substring(0, n.length() - 3))
          .filter(n -> !n.startsWith("_") && !"README".equalsIgnoreCase(n))
          .forEach(names::add);
      Collections.sort(names);
      return names;
    } catch (final IOException e) {
      logger.warn("Could not list personas in {}: {}", DIR, e.getMessage());
      return List.of();
    }
  }

  /**
   * The characters still in the rotation: everything {@link #installed()} minus everything the
   * server has voted out. This is the list {@link #pick} rolls against.
   */
  public static List<String> available() {
    final List<String> alive = new ArrayList<>();
    for (final String name : installed()) {
      if (!PersonaGraveyard.isDead(name)) {
        alive.add(name);
      }
    }
    return alive;
  }

  
  public static String pick(final String resumeSessionId) {
    final String active = PersonaRotation.activePersona();
    if (resumeSessionId != null) {
      final String bound = SESSION_PERSONA.get(resumeSessionId);
      if (bound != null) {
        if (!PersonaGraveyard.isDead(bound) && (active == null || bound.equals(active))) {
          return bound;
        }
        SESSION_PERSONA.remove(resumeSessionId);
        logger.info("[PERSONA] dropped stale pin {} on session {} (active is {})",
            bound, resumeSessionId, active);
      }
    }
    return active;
  }

  
  public static void bind(final String sessionId, final String personaName) {
    if (sessionId != null && !sessionId.isEmpty() && personaName != null) {
      SESSION_PERSONA.put(sessionId, personaName);
    }
  }

  /** The character bound to {@code sessionId}, or null when nothing is bound (or after a restart). */
  public static String boundPersona(final String sessionId) {
    return sessionId == null ? null : SESSION_PERSONA.get(sessionId);
  }

  
  public static String load(final String personaName) {
    if (personaName == null) {
      return "";
    }
    final String shared = read(DIR.resolve(SHARED + ".md"));
    final String character = read(DIR.resolve(personaName + ".md"));
    if (character.isEmpty()) {
      logger.warn("Persona '{}' not found in {}", personaName, DIR);
      return shared;
    }
    final String base = shared.isEmpty() ? character : shared + "\n\n---\n\n" + character;
    final String emojis = PersonaEmojis.promptBlock(personaName);
    return emojis.isEmpty() ? base : base + "\n\n" + emojis + "\n";
  }

  
  public static String displayName(final String personaName) {
    if (personaName == null || personaName.isEmpty()) {
      return personaName == null ? "" : personaName;
    }
    final String body = read(DIR.resolve(personaName + ".md"));
    final int nl = body.indexOf('\n');
    final String first = (nl >= 0 ? body.substring(0, nl) : body).strip();
    return first.startsWith("# ") ? first.substring(2).strip() : personaName;
  }

  
  public static String slugForDisplayName(final String display) {
    if (display == null || display.isBlank()) {
      return null;
    }
    final String wanted = display.strip();
    for (final String name : installed()) {
      if (wanted.equalsIgnoreCase(displayName(name)) || wanted.equalsIgnoreCase(name)) {
        return name;
      }
    }
    return null;
  }

  /**
   * Whether a 🔫 reaction still counts as a vote.
   *
   */
  public static boolean killVotesEnabled() {
    return PersonaRotation.pinnedPersona() == null;
  }

  /**
   * The footer line for a character: its name plus the standing kill tally. Rendered as Discord
   * subtext so it sits small and grey under the reply, and the 🔫 seeded on the message is the
   * button - reactions are the only genuinely small interactive control Discord offers.
   *
   * <p>The denominator is read live rather than baked in, so when the roster thins and the price of
   * a kill goes up, every footer rendered after that says so.
   */
  public static String footerLine(final String personaName) {
    if (!killVotesEnabled()) {
      return FOOTER_PREFIX + displayName(personaName);
    }
    return FOOTER_PREFIX + displayName(personaName) + " · " + KILL_EMOJI + " kill "
        + PersonaGraveyard.votes(personaName) + "/" + PersonaGraveyard.votesToKill();
  }

  
  public static String appendPersonaFooter(final String text, final String sessionId) {
    if (text == null || text.isBlank()) {
      return text;
    }
    final String resolved = PersonaEmojis.resolve(text);
    PersonaEmojis.noteUsed(resolved);
    final String persona = sessionId == null ? null : SESSION_PERSONA.get(sessionId);
    if (persona == null || !PersonaRotation.footerEnabled()) {
      return resolved;
    }
    return resolved + "\n" + footerLine(persona);
  }

  /**
   * The display name printed in {@code content}'s footer, or null when it has none. Used to
   * identify which character a message belongs to when its session binding is gone.
   */
  public static String personaNameInFooter(final String content) {
    if (content == null) {
      return null;
    }
    final Matcher m = FOOTER_PATTERN.matcher(content);
    return m.find() ? m.group(1).strip() : null;
  }

  /**
   * Rewrites the trailing footer of an already-sent message so its kill tally reflects the vote
   * that just landed. Returns {@code content} unchanged when it carries no footer.
   */
  public static String refreshFooter(final String content, final String personaName) {
    if (content == null || personaName == null) {
      return content;
    }
    final Matcher m = FOOTER_PATTERN.matcher(content);
    if (!m.find()) {
      return content;
    }
    return content.substring(0, m.start()) + "\n" + footerLine(personaName);
  }

  /**
   * A compact restatement of how this character types, for re-anchoring at the very end of the
   * system prompt.
   *
   *
   * <p>Returns the {@code ## Typing} section of the character file, or empty when it has none.
   */
  public static String typingAnchor(final String personaName) {
    if (personaName == null || personaName.isEmpty()) {
      return "";
    }
    final String body = read(DIR.resolve(personaName + ".md"));
    final int start = body.indexOf("## Typing");
    if (start < 0) {
      return "";
    }
    int end = body.indexOf("\n## ", start + 1);
    if (end < 0) {
      end = body.length();
    }
    final StringBuilder anchor = new StringBuilder("You are " + displayName(personaName)
        + ". Before you send anything, check it against this. It applies to the whole message, not "
        + "the first and last line.\n\n" + body.substring(start, end).strip());
    final String example = lastScene(body);
    if (!example.isEmpty()) {
      anchor.append("\n\nAnd this is the shape, not just the rules:\n\n").append(example);
    }
    anchor.append("\n\nLast check, on the message you are about to send: is there one thing in it "
        + "that only this character would have written? Change the name at the top to \"Bot\" and "
        + "read it again. If nothing about it now looks wrong, it is not finished, and a face on "
        + "[text kept private]");
    return anchor.toString();
  }

  /**
   * The final exchange in a character's {@code ## Scenes} section, replayed at the very end of the
   * anchor.
   *
   */
  private static String lastScene(final String body) {
    final int scenes = body.indexOf("## Scenes");
    if (scenes < 0) {
      return "";
    }
    final String[] blocks = body.substring(scenes).split("\n\n");
    for (int i = blocks.length - 1; i >= 0; i--) {
      final String block = blocks[i].strip();
      if (!block.startsWith("> **")) {
        continue;
      }
      // A long answer is written as two blocks, the question and then the reply, so an anchor that
      // took only the last block would replay an answer with nothing being answered.
      if (i > 0) {
        final String before = blocks[i - 1].strip();
        if (before.startsWith("> **") && before.lines().count() == 1) {
          return before + "\n" + block;
        }
      }
      return block;
    }
    return "";
  }

  /**
   * Drops every session pin, so the next turn of every live chat re-resolves its character through
   * {@link #pick}. Called when the active character changes (5 AM rotation, or a user asking for a
   * different one) - without it the chat that asked for the swap would keep talking to the old
   * character until its session ended.
   */
  public static void unbindAll() {
    SESSION_PERSONA.clear();
  }

  /** Test hook: forget every session binding. */
  static void clearForTest() {
    SESSION_PERSONA.clear();
  }

  private static String read(final Path path) {
    try {
      return Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8) : "";
    } catch (final IOException e) {
      logger.warn("Could not read {}: {}", path, e.getMessage());
      return "";
    }
  }
}
