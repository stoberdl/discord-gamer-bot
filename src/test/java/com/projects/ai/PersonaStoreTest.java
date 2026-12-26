package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// Needs the private personality and rule files, so it is skipped here.
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRIVATE_FILES", matches = "true")
class PersonaStoreTest {

  private static final Path DIR = Paths.get(AppPaths.PROJECT_DIR, "personas");

  @TempDir
  Path tmp;

  /**
   * {@link PersonaStore#pick} now resolves through {@link PersonaRotation}, which writes the day's
   * choice to disk - so point it at a scratch file, or running the suite would reroll (or reset)
   * the character the live bot is wearing today.
   */
  @BeforeEach
  void useScratchRotationStore() {
    PersonaRotation.useStoreForTest(tmp.resolve("persona_active.json"));
  }

  @AfterEach
  void clearBindings() {
    PersonaStore.clearForTest();
    PersonaStore.clearRecentTellsForTest();
    PersonaRotation.useStoreForTest(tmp.resolve("drained.json"));
  }

  /**
   * The tell rotation is global and every {@code typingAnchor} call advances it, so a test that
   * asserts on which tell was picked has to start from a known state or the test before it decides
   * the answer.
   */
  @BeforeEach
  void clearTellRotation() {
    PersonaStore.clearRecentTellsForTest();
  }

  /** The tell this anchor steered toward, which is the rotation's only observable output. */
  private static String steeredTell(final String anchor) {
    final int at = anchor.indexOf(STEER_PREFIX);
    if (at < 0) {
      return "";
    }
    final int from = at + STEER_PREFIX.length();
    return anchor.substring(from, anchor.indexOf('.', from));
  }

  private static final String STEER_PREFIX = "This message: reach for ";

  @Test
  void availableListsShippedPersonasAndHidesShared() {
    final List<String> names = PersonaStore.installed();
    assertFalse(names.isEmpty(), "no personas installed");
    assertFalse(names.contains("_shared"), "_shared is plumbing, not a character");
    assertFalse(names.contains("README"), "README is documentation, not a character");
    for (final String n : names) {
      assertFalse(n.endsWith(".md"), "name should be extensionless: " + n);
      assertFalse(n.startsWith("_"), "underscore files are plumbing: " + n);
    }
  }

  @Test
  void pickReturnsAnInstalledPersona() {
    assertTrue(PersonaStore.available().contains(PersonaStore.pick(null)));
  }

  /**
   * The whole point of binding: a resumed session must not change character mid-conversation - as
   * long as the pin still agrees with the roster. This used to pin a hard-coded "jeeves", which is
   * now the stale case {@link PersonaStore#pick} deliberately drops (that character is not the one
   * the rotation has active), so it pins the day's character instead.
   */
  @Test
  void boundSessionKeepsItsPersona() {
    final String active = PersonaRotation.activePersona();
    Assumptions.assumeTrue(active != null, "needs at least one persona installed");
    PersonaStore.bind("sess-1", active);
    for (int i = 0; i < 25; i++) {
      assertEquals(active, PersonaStore.pick("sess-1"));
    }
  }

  @Test
  void unknownSessionRollsFreshRatherThanFailing() {
    assertNotNull(PersonaStore.pick("never-seen-this-session"));
  }

  /**
   * New sessions no longer roll their own character - they all read today's.
   *
   */
  @Test
  void everyNewSessionGetsTheSameCharacterForTheDay() {
    final List<String> names = PersonaStore.available();
    assertFalse(names.isEmpty(), "every persona has been killed");
    final Set<String> seen = new HashSet<>();
    for (int i = 0; i < names.size() * 20; i++) {
      seen.add(PersonaStore.pick(null));
    }
    assertEquals(1, seen.size(), "a day has exactly one character, saw " + seen);
    assertTrue(names.contains(seen.iterator().next()));
    assertEquals(PersonaRotation.activePersona(), seen.iterator().next());
  }

  @Test
  void loadPrependsSharedPlumbingToTheCharacter() {
    final String name = PersonaStore.available().get(0);
    final String text = PersonaStore.load(name);
    assertTrue(text.contains("# Bot mechanics"), "shared plumbing missing from " + name);
    assertTrue(text.contains("No em dashes"), "shared rules missing from " + name);
    assertTrue(text.length() > 1000, "persona text suspiciously short: " + text.length());
  }

  @Test
  void nullPersonaLoadsNothing() {
    assertEquals("", PersonaStore.load(null));
  }

  /** The footer name is the file's "# Name" heading (e.g. "The Gumshoe"), not the slug. */
  @Test
  void displayNameIsTheHeadingNotTheSlug() throws IOException {
    final String name = PersonaStore.available().get(0);
    final String body = Files.readString(DIR.resolve(name + ".md"));
    final String expected = body.split("\n", 2)[0].strip().substring(2).strip();
    assertEquals(expected, PersonaStore.displayName(name));
  }

  @Test
  void displayNameFallsBackToSlugWhenUnknown() {
    assertEquals("no-such-persona", PersonaStore.displayName("no-such-persona"));
  }

  
  @Test
  void appendPersonaFooterAddsSubtextLineForBoundSession() {
    final String name = "gourmand";
    Assumptions.assumeTrue(PersonaStore.installed().contains(name), name + " is not installed");
    PersonaStore.bind("sess-1", name);
    final String out = PersonaStore.appendPersonaFooter("here is your answer", "sess-1");
    assertEquals("here is your answer\n" + PersonaStore.footerLine(name), out);
    assertTrue(out.contains("\n-# persona: The Gourmand · " + PersonaStore.KILL_EMOJI + " kill "),
        out);
  }

  /** The footer is the only durable record of who wrote a message once bindings are lost. */
  @Test
  void footerNameRoundTripsBackToItsSlug() {
    PersonaStore.bind("sess-r", "gourmand");
    final String out = PersonaStore.appendPersonaFooter("determination issued", "sess-r");
    assertEquals("The Gourmand", PersonaStore.personaNameInFooter(out));
    assertEquals("gourmand", PersonaStore.slugForDisplayName(PersonaStore.personaNameInFooter(out)));
  }

  /** Footers written before the kill tally shipped still have to parse, or old messages go mute. */
  @Test
  void personaNameInFooterReadsTallylessLegacyFooters() {
    assertEquals("The Gumshoe",
        PersonaStore.personaNameInFooter("an answer\n-# persona: The Gumshoe"));
    assertNull(PersonaStore.personaNameInFooter("an answer with no footer at all"));
  }

  /**
   * A vote rewrites the tally in place and leaves the body of the message untouched. The input here
   * deliberately still carries the old 💀 footer: messages posted before the emoji changed are still
   * on screen collecting votes, and they have to keep updating.
   */
  @Test
  void refreshFooterReplacesOnlyTheFooterLine() {
    final String body = "line one\nline two";
    final String withFooter = body + "\n-# persona: The Gumshoe · 💀 kill 0/3";
    final String out = PersonaStore.refreshFooter(withFooter, "gumshoe");
    assertEquals(body + "\n" + PersonaStore.footerLine("gumshoe"), out);
    assertTrue(out.startsWith(body), out);
  }

  @Test
  void refreshFooterLeavesFooterlessTextAlone() {
    assertEquals("no footer here", PersonaStore.refreshFooter("no footer here", "gumshoe"));
  }

  
  @Test
  void appendPersonaFooterLeavesTextAloneWhenNoPersonaBound() {
    assertEquals("plain text", PersonaStore.appendPersonaFooter("plain text", "never-bound"));
  }

  /** Blank/null text (CMD/card/image-only replies) must never get a bare footer. */
  @Test
  void appendPersonaFooterLeavesBlankOrNullTextAlone() {
    PersonaStore.bind("sess-2", "gumshoe");
    assertEquals("", PersonaStore.appendPersonaFooter("", "sess-2"));
    assertEquals("   ", PersonaStore.appendPersonaFooter("   ", "sess-2"));
    assertEquals(null, PersonaStore.appendPersonaFooter(null, "sess-2"));
  }

  @Test
  void appendPersonaFooterLeavesTextAloneWhenSessionIdNull() {
    assertEquals("text", PersonaStore.appendPersonaFooter("text", null));
  }

  
  @Test
  void appendPersonaFooterResolvesEmojisEvenWithNoSession() {
    PersonaEmojis.setFacesForTest("frieren",
        List.of(new PersonaEmojis.Face("frieren_sleep", "<a:frieren_sleep:222>", "bored", "Tired")));
    try {
      assertEquals("waited a while <a:frieren_sleep:222>",
          PersonaStore.appendPersonaFooter("waited a while :frieren_sleep:", null));
    } finally {
      PersonaEmojis.setFacesForTest(null, null);
    }
  }

  
  @Test
  void noPersonaFileContainsAnEmDash() throws IOException {
    Assumptions.assumeTrue(Files.isDirectory(DIR), "personas/ not present");
    try (var files = Files.list(DIR)) {
      for (final Path p : files.filter(f -> f.toString().endsWith(".md")).toList()) {
        final String body = Files.readString(p);
        assertFalse(body.contains("—"), "em dash in " + p.getFileName());
        assertFalse(body.contains("–"), "en dash in " + p.getFileName());
      }
    }
  }

  /** A character with no example scenes drifts back to assistant voice within a few turns. */
  @Test
  void everyPersonaShipsVoiceAndScenes() throws IOException {
    for (final String name : PersonaStore.installed()) {
      final String body = Files.readString(DIR.resolve(name + ".md"));
      assertTrue(body.contains("## Voice"), name + " has no Voice section");
      assertTrue(body.contains("## Sample lines"), name + " has no Sample lines section");
      assertTrue(body.contains("## Scenes"), name + " has no Scenes section");
      assertTrue(body.startsWith("# "), name + " does not open with its character name");
    }
  }

  
  @Test
  void everyPersonaSpecifiesItsTypingMechanics() throws IOException {
    for (final String name : PersonaStore.installed()) {
      final String body = Files.readString(DIR.resolve(name + ".md"));
      assertTrue(body.contains("## Typing"), name + " has no Typing section");
      assertTrue(body.contains("> WRONG:"), name + " has no WRONG/RIGHT contrast pair");
      assertTrue(body.contains("> RIGHT:"), name + " has no WRONG/RIGHT contrast pair");
    }
  }

  /** The anchor is what gets replayed after the conversation context, so it has to be non-empty. */
  @Test
  void typingAnchorCarriesTheMechanicsAndTheName() {
    final String anchor = PersonaStore.typingAnchor("streamer");
    assertTrue(anchor.contains("The Streamer"), anchor);
    assertTrue(anchor.contains("## Typing"), anchor);
    assertTrue(anchor.contains("WRONG:"), "anchor dropped the contrast pairs");
    assertFalse(anchor.contains("## Scenes"), "anchor ran past the Typing section");
    for (final String name : PersonaStore.installed()) {
      assertFalse(PersonaStore.typingAnchor(name).isBlank(), name + " has an empty typing anchor");
    }
  }

  @Test
  void typingAnchorIsEmptyForAnUnknownPersona() {
    assertEquals("", PersonaStore.typingAnchor("no-such-persona"));
    assertEquals("", PersonaStore.typingAnchor(null));
  }

  
  private static final int SCENE_MIN_CHARS = 450;

  /**
   * Ceiling: the scene is the shape the model copies, so a scene longer than the reply budget in
   * _shared.md teaches the model to blow that budget. Raw block length including "> " prefixes and
   * the asker's line, which is roughly the 120 word reply ceiling plus the quoting overhead.
   */
  private static final int SCENE_MAX_CHARS = 1000;

  /**
   * The drift that prompted this section: the voice held for the banter and evaporated for the
   * answer. Every character has to carry a worked example of itself explaining something, plus the
   * mechanics paragraph for how it renders a list, or it reverts to assistant prose the moment a
   * real question arrives.
   *
   * <p>The scene is bounded at both ends on purpose. It used to have a floor only, and the files
   * drifted to 1200-2700 character scenes that the model then treated as the target shape - by
   * 2026-08 roughly a quarter of real replies ran past 700 characters against a 274 median. A
   * scene has to demonstrate the voice surviving a technical answer <em>and</em> that answer
   * fitting in the budget, because the second half is the part that kept getting lost.
   */
  @Test
  void everyPersonaShowsItselfAnsweringAtLength() throws IOException {
    for (final String name : PersonaStore.installed()) {
      final String body = Files.readString(DIR.resolve(name + ".md"));
      assertTrue(body.contains("Under information load"),
          name + " has no 'Under information load' paragraph in its Voice section");
      final String scenes = body.substring(body.indexOf("## Scenes"));
      final int longest = java.util.Arrays.stream(scenes.split("\n\n"))
          .mapToInt(String::length).max().orElse(0);
      assertTrue(longest > SCENE_MIN_CHARS,
          name + " has no long-answer scene (longest is " + longest + " chars)");
      assertTrue(longest <= SCENE_MAX_CHARS,
          name + " long-answer scene is " + longest + " chars, over the " + SCENE_MAX_CHARS
              + " ceiling - it will teach the model to write replies that long");
    }
  }

  /**
   * The wiring, checked against the real files rather than a fixture: a character that owns emojis
   * gets them listed in its system prompt, and one that does not is left exactly as it was.
   */
  @Test
  void loadAppendsTheEmojiBlockForCharactersThatOwnEmojis() {
    for (final String name : PersonaStore.installed()) {
      final String text = PersonaStore.load(name);
      if (PersonaEmojis.facesFor(name).isEmpty()) {
        assertFalse(text.contains("## Your emojis"), name + " owns no emojis but was given a block");
      } else {
        assertTrue(text.contains("## Your emojis"), name + " owns emojis but was not told about them");
        assertTrue(text.contains(":" + PersonaEmojis.facesFor(name).get(0).name() + ":"), name);
      }
    }
  }

  
  @Test
  void typingAnchorCarriesTheLastSceneAsAWorkedExample() throws IOException {
    for (final String name : PersonaStore.installed()) {
      final String anchor = PersonaStore.typingAnchor(name);
      final String body = Files.readString(DIR.resolve(name + ".md"));
      if (!body.contains("## Scenes")) {
        continue;
      }
      assertTrue(anchor.contains("And this is the shape"), name + " anchor carries no example");
      final String[] blocks = body.substring(body.indexOf("## Scenes")).split("\n\n");
      String last = "";
      for (int i = blocks.length - 1; i >= 0 && last.isEmpty(); i--) {
        if (blocks[i].strip().startsWith("> **")) {
          last = blocks[i].strip();
        }
      }
      assertTrue(anchor.contains(last), name + " anchor does not carry its final scene");
      assertTrue(anchor.indexOf(last) > anchor.indexOf("And this is the shape"),
          name + " anchor puts the example before its own heading");
      assertTrue(anchor.contains("does not finish it."),
          name + " anchor has no Bot-swap check");
      assertTrue(anchor.contains("0. IS IT RIGHT, AND IS IT AN ANSWER"),
          name + " anchor checks the voice without checking the answer first");
      assertTrue(anchor.endsWith("beats a wrong or missing one in character."),
          name + " anchor must close on accuracy over voice");
      assertTrue(anchor.indexOf("Last check, on the message") > anchor.indexOf(last),
          name + " anchor runs the last check before the example it is checking against");
    }
  }

  
  @Test
  void anchorOpensOnABlockingPreSendChecklist() {
    for (final String name : PersonaStore.installed()) {
      final String anchor = PersonaStore.typingAnchor(name);
      assertTrue(anchor.contains("PRE-SEND CHECK"), name + " anchor has no pre-send checklist");
      assertTrue(anchor.contains("1. NAME THE TELL"), name + " checklist never asks for the tell");
      assertTrue(anchor.contains("2. ONE IN EVERY MESSAGE"),
          name + " checklist does not state the tell rate");
      assertTrue(anchor.contains("two once the message runs longer than two lines"),
          name + " checklist drops the second tell on longer messages");
      assertTrue(anchor.contains("3. SHORT IS NOT THE VOICE"),
          name + " checklist lets clipped sentences count as the voice");
      assertTrue(anchor.contains("4. FACTS ARE NOT AN EXCEPTION"),
          name + " checklist exempts factual answers, which is where the voice drops first");
      assertTrue(anchor.contains("5. IT COSTS A CLAUSE"),
          name + " checklist does not cap the tell, so it can be spent as extra length");
      assertTrue(anchor.contains("the message is not finished"),
          name + " checklist does not block a draft that carries no tell");
      // The checklist has to be read before the mechanics it is checking, not buried under them.
      assertTrue(anchor.indexOf("PRE-SEND CHECK") < anchor.indexOf("## Typing"),
          name + " buries the checklist under the mechanics list");
    }
  }

  /** A lookup or a stat report is still a message from the character, and it is the usual drift. */
  @Test
  void checklistNamesFactualAndToolResultRepliesExplicitly() {
    final String anchor = PersonaStore.typingAnchor("frieren");
    for (final String kind : List.of("meta lookup", "stat", "patch note", "price",
        "search result", "report of something you just ran")) {
      assertTrue(anchor.contains(kind), "checklist does not cover a " + kind);
    }
    assertTrue(anchor.contains("Keep every number exact"),
        "checklist trades accuracy for voice instead of asking for both");
  }

  /**
   * The raw first-person lines are what seeds the register, and they used to sit thousands of
   * tokens back with the whole conversation transcript between them and the model's turn.
   */
  @Test
  void anchorReplaysTheSampleLinesAfterTheMechanics() throws IOException {
    for (final String name : PersonaStore.installed()) {
      final String body = Files.readString(DIR.resolve(name + ".md"));
      if (!body.contains("## Sample lines")) {
        continue;
      }
      final String anchor = PersonaStore.typingAnchor(name);
      assertTrue(anchor.contains("## Sample lines"), name + " anchor drops its sample lines");
      final int cut = body.indexOf("## Sample lines");
      final String firstLine = body.substring(cut).lines().skip(2).findFirst().orElse("").strip();
      assertFalse(firstLine.isEmpty(), name + " has an empty sample lines section");
      assertTrue(anchor.contains(firstLine), name + " anchor carries the heading but not the lines");
      assertTrue(anchor.indexOf("## Sample lines") > anchor.indexOf("## Typing"),
          name + " anchor puts the sample lines before the mechanics");
    }
  }

  
  @Test
  void tellKindsComeOutOfThePersonaFile() throws IOException {
    final String body = Files.readString(DIR.resolve("frieren.md"));
    final List<String> kinds = PersonaStore.tellKinds(body);
    assertTrue(kinds.contains("A number of years"), kinds.toString());
    assertTrue(kinds.contains("A memory with a cost attached"), kinds.toString());
    assertTrue(kinds.contains("Her words"), kinds.toString());
    assertTrue(kinds.contains("A spell"), kinds.toString());
    // Top-level bullets in the same section are ordinary mechanics and must not be offered as tells.
    assertFalse(kinds.contains("Mimics"), "picked up a plain mechanics bullet as a tell");
    final String anchor = PersonaStore.typingAnchor("frieren");
    for (final String kind : kinds) {
      assertTrue(anchor.contains(kind), "checklist does not offer the tell " + kind);
    }
  }

  @Test
  void tellKindsAreEmptyForAFileThatListsNone() {
    assertTrue(PersonaStore.tellKinds("# X\n\n## Typing\n\n- **Plain mechanic** text\n").isEmpty());
    assertTrue(PersonaStore.tellKinds("# X\n\nno typing section at all\n").isEmpty());
  }

  /**
   * Same job as the recently-used-emoji hint: a tell that turns up in reply after reply has become
   * the signature the emoji already had to be talked out of being.
   */
  @Test
  void tellRotationSteersSomewhereNewEachMessage() {
    final String first = steeredTell(PersonaStore.typingAnchor("frieren"));
    final String second = steeredTell(PersonaStore.typingAnchor("frieren"));
    final String third = steeredTell(PersonaStore.typingAnchor("frieren"));
    assertFalse(first.isEmpty(), "anchor steered toward no tell at all");
    assertEquals(3, new HashSet<>(List.of(first, second, third)).size(),
        "rotation repeated a tell inside three messages: " + List.of(first, second, third));
    assertEquals(List.of(third, second, first), PersonaStore.recentTells(),
        "recent tells are not tracked newest first");
  }

  /** The hint reports what was just used, and stays a lean rather than an order. */
  @Test
  void tellRotationNamesWhatItJustUsedAndStaysASteer() {
    final String first = steeredTell(PersonaStore.typingAnchor("frieren"));
    final String anchor = PersonaStore.typingAnchor("frieren");
    assertTrue(anchor.contains("Just used, most recent first: " + first), anchor);
    assertTrue(anchor.contains("If the message genuinely cannot carry that one"),
        "rotation is an order, so a spell that does not fit gets forced in anyway");
  }

  
  @Test
  void tellRotationReachesEveryKindOnTheMenu() throws IOException {
    final List<String> kinds =
        PersonaStore.tellKinds(Files.readString(DIR.resolve("doakes.md")));
    assertTrue(kinds.size() > 4, "doakes menu too short to test reach: " + kinds);
    final java.util.Set<String> seen = new HashSet<>();
    for (int i = 0; i < 300; i++) {
      seen.add(steeredTell(PersonaStore.typingAnchor("doakes")));
    }
    assertEquals(new HashSet<>(kinds), seen, "rotation never reached some tells");
  }

  /** Bounded like the emoji memory: it steers off the last few, it does not accumulate forever. */
  @Test
  void tellRotationMemoryIsBounded() {
    for (int i = 0; i < 12; i++) {
      PersonaStore.typingAnchor("frieren");
    }
    assertTrue(PersonaStore.recentTells().size() <= 3,
        "tell memory grew unbounded: " + PersonaStore.recentTells());
  }

  /**
   * A character that enumerates no tells still gets the checklist, just without the menu. Frieren
   * is the only file that currently lists any, so every other installed character is this case.
   */
  @Test
  void anchorSurvivesAPersonaWithNoTellMenu() throws IOException {
    for (final String name : PersonaStore.installed()) {
      final String body = Files.readString(DIR.resolve(name + ".md"));
      if (!PersonaStore.tellKinds(body).isEmpty()) {
        continue;
      }
      final String anchor = PersonaStore.typingAnchor(name);
      assertTrue(anchor.contains("PRE-SEND CHECK"), name + " lost its checklist");
      assertFalse(anchor.contains("The tells that count"), name + " offered an empty tell menu");
      assertFalse(anchor.contains(STEER_PREFIX),
          name + " steered toward a tell its file never defines");
    }
  }

  
  @Test
  void personaFilesStayInsideTheCapAndNeverTeachRefusing() throws IOException {
    for (final String name : List.of("peon", "riddim")) {
      final String body = Files.readString(DIR.resolve(name + ".md"));
      assertTrue(body.length() <= PersonaRefine.MAX_CHARS, name + " is " + body.length());
      assertFalse(body.contains("refusal"), name);
      assertFalse(body.contains("in the logs"), name);
    }
    assertTrue(Files.readString(DIR.resolve("_shared.md")).contains("Right first, then funny"));
  }
}
