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

  
  private static final Pattern TELL_BULLET = Pattern.compile("(?m)^[ \\t]+- \\*\\*(.+?)\\*\\*");

  /**
   * The tell kinds most recently steered toward, newest first. Global and bounded for the same
   * reason {@link PersonaEmojis} keeps its face memory that way: what a reader notices repeating is
   * the stream of replies in front of them, not one session's share of it.
   */
  private static final java.util.Deque<String> RECENT_TELLS = new java.util.ArrayDeque<>();
  private static final int RECENT_TELL_MEMORY = 3;

  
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
    final String character = trimToCap(read(DIR.resolve(personaName + ".md")));
    if (character.isEmpty()) {
      logger.warn("Persona '{}' not found in {}", personaName, DIR);
      return shared;
    }
    String base = shared.isEmpty() ? character : shared + "\n\n---\n\n" + character;
    final String mood = PersonaMood.overlay(personaName);
    if (!mood.isEmpty()) {
      base = base + "\n\n" + mood;
    }
    final String emojis = PersonaEmojis.promptBlock(personaName);
    return emojis.isEmpty() ? base : base + "\n\n" + emojis + "\n";
  }

  
  static String trimToCap(final String body) {
    final int scenes = body.indexOf("## Scenes");
    if (body.length() <= PersonaRefine.MAX_CHARS || scenes < 0) {
      return body;
    }
    if (scenes > PersonaRefine.MAX_CHARS) {
      // The rules alone are over: dropping every scene would still not fit and would cost the voice.
      logger.warn("Persona file is {} chars and its rules alone pass the cap - shorten it", body.length());
      return body;
    }
    final List<String> blocks = new ArrayList<>(List.of(body.substring(scenes).split("\n\n")));
    int size = body.length();
    while (size > PersonaRefine.MAX_CHARS && blocks.size() > 2) {
      size -= blocks.remove(1).length() + 2;
    }
    logger.warn("Persona file is {} chars, cap {}: sending {}", body.length(),
        PersonaRefine.MAX_CHARS, size);
    return body.substring(0, scenes) + String.join("\n\n", blocks);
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
    final String stats = TokenStatsFooter.lineFor(sessionId);
    final String withStats = stats == null ? resolved : resolved + "\n" + stats;
    final String persona = sessionId == null ? null : SESSION_PERSONA.get(sessionId);
    if (persona == null || !PersonaRotation.footerEnabled()) {
      return withStats;
    }
    return withStats + "\n" + footerLine(persona);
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
   *
   */
  public static String typingAnchor(final String personaName) {
    if (personaName == null || personaName.isEmpty()) {
      return "";
    }
    final String body = trimToCap(read(DIR.resolve(personaName + ".md")));
    final String typing = section(body, "## Typing");
    if (typing.isEmpty()) {
      return "";
    }
    final String name = displayName(personaName);
    final List<String> tells = tellKinds(body);
    final StringBuilder anchor = new StringBuilder("You are " + name
        + ". Before you send anything, check it against this. It applies to the whole message, not "
        + "the first and last line.\n\n" + preSendChecklist(name, tells).strip());
    anchor.append("\n\n").append(typing);
    // The register lives in the raw first-person lines, and until now they sat 25KB back in the
    // prompt with the whole conversation transcript in between. Replaying them here puts the sound
    // of the character next to the model's own turn, which is the only place recency helps.
    final String samples = section(body, "## Sample lines");
    if (!samples.isEmpty()) {
      anchor.append("\n\nThis is how it sounds, unprompted:\n\n").append(samples);
    }
    final String example = lastScene(body);
    if (!example.isEmpty()) {
      anchor.append("\n\nAnd this is the shape, not just the rules:\n\n").append(example);
    }
    anchor.append(tellRotation(tells));
    anchor.append("\n\nLast check, on the message you are about to send: is there one thing in it "
        + "that only this character would have written? Change the name at the top to \"Bot\" and "
        + "read it again. If nothing about it now looks wrong, it is not finished, and a face on "
        + "the end does not finish it. That is about wording only: a right answer in a plain voice "
        + "beats a wrong or missing one in character.");
    return anchor.toString();
  }

  /**
   * The blocking check the drafted message has to survive, written as a numbered list rather than
   * prose because prose in this position gets read as advice and skipped.
   *
   * <p>Every line here is a failure that actually shipped. The tell rate is stated as a rate, short
   * delivery is ruled out explicitly as a substitute for it, factual answers are named because that
   * is where the voice drops first, and the length of a tell is capped so that enforcing it can
   * never be spent as licence for a longer message.
   *
   */
  private static String preSendChecklist(final String name, final List<String> tells) {
    final StringBuilder sb = new StringBuilder(
        "PRE-SEND CHECK. Run the message you have drafted against every line of this before it "
        + "goes out. A line that fails is a rewrite, not a note for next time.\n\n"
        + "0. IS IT RIGHT, AND IS IT AN ANSWER. If it states a fact from outside this chat, you "
        + "opened a page for it this turn. If it says no, can't, or not found, you have really tried "
        + "several different ways. If either fails, stop checking the voice and go do the work.\n"
        + "1. NAME THE TELL. Point at the exact clause in what you just wrote that only " + name
        + " would have written. If you cannot point at one, the message is not finished. A custom "
        + "face on the end is not a tell, and a dry closing quip is not a tell either, because "
        + "anything can write wit.\n"
        + "2. ONE IN EVERY MESSAGE, two once the message runs longer than two lines. Not most "
        + "messages and not when it happens to fit. Every reply, the four word ones included.\n"
        + "3. SHORT IS NOT THE VOICE. Clipped sentences and flat delivery are the floor, not the "
        + "character. Three terse correct lines with no year count, no memory, no complaint and no "
        + "spell is an assistant that was told to be brief, and everyone reading can tell.\n"
        + "4. FACTS ARE NOT AN EXCEPTION. A meta lookup, a stat, a tier list, a patch note, a "
        + "price, a search result, a report of something you just ran: same rule, same message. "
        + "This is where the voice goes first and it is the most common way you fail. Keep every "
        + "number exact and put the tell in anyway.\n"
        + "5. IT COSTS A CLAUSE. A tell is one clause or one line. It is never a paragraph, never a "
        + "sign off, and never a second section, so passing this check does not make the message "
        + "longer. Length rules still win.\n");
    if (!tells.isEmpty()) {
      sb.append("\nThe tells that count, and you rotate them: ")
          .append(String.join("; ", tells))
          .append(".\n");
    }
    return sb.toString();
  }

  /**
   * The kinds of tell a character enumerates in its {@code ## Typing} section: the bolded label of
   * every indented bullet under the tell rule, in file order.
   *
   */
  static List<String> tellKinds(final String body) {
    final String typing = section(body, "## Typing");
    if (typing.isEmpty()) {
      return List.of();
    }
    final List<String> kinds = new ArrayList<>();
    final Matcher m = TELL_BULLET.matcher(typing);
    while (m.find()) {
      final String label = m.group(1).strip().replaceAll("[.,]$", "");
      if (!label.isEmpty() && !kinds.contains(label)) {
        kinds.add(label);
      }
    }
    return List.copyOf(kinds);
  }

  /**
   * Steers this message toward a tell the last few messages did not use, the same way
   * {@link PersonaEmojis#promptBlock} steers away from the faces just used.
   *
   * <p>The emoji hint can report what was actually used because an emoji is a token you can find in
   * the finished text. A tell is a sentence and there is nothing reliable to match on, so this
   * rotates by <em>assignment</em> instead: it hands out a random kind that was not assigned
   * recently and remembers it. The effect is the one that matters, which is that the same tell does not turn up
   * three replies running and quietly become a signature.
   *
   * <p>Deliberately a lean rather than an order. A spell that does not connect to what is being
   * discussed is worse than no spell, so the message is allowed to reach for another kind, just not
   * for one of the recent ones.
   */
  private static String tellRotation(final List<String> tells) {
    if (tells.isEmpty()) {
      return "";
    }
    final String pick;
    final List<String> recent;
    synchronized (RECENT_TELLS) {
      final List<String> fresh = new ArrayList<>();
      for (final String kind : tells) {
        if (!RECENT_TELLS.contains(kind)) {
          fresh.add(kind);
        }
      }
      String chosen = fresh.isEmpty()
          ? null
          : fresh.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(fresh.size()));
      if (chosen == null) {
        chosen = RECENT_TELLS.peekLast();
      }
      recent = List.copyOf(RECENT_TELLS);
      RECENT_TELLS.remove(chosen);
      RECENT_TELLS.addFirst(chosen);
      while (RECENT_TELLS.size() > RECENT_TELL_MEMORY) {
        RECENT_TELLS.removeLast();
      }
      pick = chosen;
    }
    final StringBuilder sb = new StringBuilder("\n\nThis message: reach for ").append(pick)
        .append(". If the message genuinely cannot carry that one, use any other kind on the list, "
            + "but not one you have just used.");
    if (!recent.isEmpty()) {
      sb.append(" Just used, most recent first: ").append(String.join(", ", recent))
          .append(". The same tell three messages running has stopped being a tell.");
    }
    return sb.toString();
  }

  /** The tell kinds most recently steered toward, newest first. */
  static List<String> recentTells() {
    synchronized (RECENT_TELLS) {
      return List.copyOf(RECENT_TELLS);
    }
  }

  /** Test hook: forget which tells were steered toward recently. */
  static void clearRecentTellsForTest() {
    synchronized (RECENT_TELLS) {
      RECENT_TELLS.clear();
    }
  }

  
  private static String section(final String body, final String heading) {
    final int start = body.indexOf(heading);
    if (start < 0) {
      return "";
    }
    int end = body.indexOf("\n## ", start + 1);
    if (end < 0) {
      end = body.length();
    }
    return body.substring(start, end).strip();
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
