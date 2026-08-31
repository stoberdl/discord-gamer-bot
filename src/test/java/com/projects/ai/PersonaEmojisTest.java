package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.ai.PersonaEmojis.Face;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PersonaEmojisTest {

  private static final Face STARE =
      new Face("frieren_stare", "<a:frieren_stare:111>", "flat, unimpressed", "Flat, no reaction");
  private static final Face SLEEP =
      new Face("frieren_sleep", "<a:frieren_sleep:222>", "bored, or a long wait", "Tired");

  @BeforeEach
  void injectFaces() {
    PersonaEmojis.setFacesForTest("frieren", List.of(STARE, SLEEP));
  }

  @AfterEach
  void resetFaces() {
    PersonaEmojis.setFacesForTest(null, null);
    PersonaEmojis.clearRecentForTest();
  }

  @Test
  void facesForIsEmptyForCharactersWithNoEmojis() {
    assertTrue(PersonaEmojis.facesFor("gumshoe").isEmpty());
    assertTrue(PersonaEmojis.facesFor(null).isEmpty());
    assertEquals(2, PersonaEmojis.facesFor("frieren").size());
  }

  /** The prompt shows the short form: the numeric id is noise the model never copies correctly. */
  @Test
  void promptBlockListsShortFormsAndTheirUses() {
    final String block = PersonaEmojis.promptBlock("frieren");
    assertTrue(block.startsWith("## Your emojis"), block);
    assertTrue(block.contains("`:frieren_stare:` flat, unimpressed"), block);
    assertTrue(block.contains("`:frieren_sleep:` bored, or a long wait"), block);
    assertFalse(block.contains("111"), "prompt should not carry raw emoji ids: " + block);
  }

  @Test
  void promptBlockIsEmptyForCharactersWithNoEmojis() {
    assertEquals("", PersonaEmojis.promptBlock("gumshoe"));
    assertEquals("", PersonaEmojis.promptBlock(null));
  }

  @Test
  void resolveTurnsShorthandIntoTheRealTag() {
    assertEquals("That is a mimic.\n<a:frieren_stare:111>",
        PersonaEmojis.resolve("That is a mimic.\n:frieren_stare:"));
  }

  /** The model invents the id whenever it writes a full tag, so an existing tag is rewritten too. */
  @Test
  void resolveRepairsInventedEmojiIds() {
    assertEquals("<a:frieren_stare:111>", PersonaEmojis.resolve("<a:frieren_stare:1234567890>"));
    assertEquals("<a:frieren_stare:111>", PersonaEmojis.resolve("<:frieren_stare:0>"));
  }

  /** A tag that is already correct has to survive the pass unchanged, not get rewrapped. */
  @Test
  void resolveIsIdempotent() {
    final String once = PersonaEmojis.resolve("no. :frieren_sleep:");
    assertEquals("no. <a:frieren_sleep:222>", once);
    assertEquals(once, PersonaEmojis.resolve(once));
  }

  /** Other parts of the bot emit their own emoji tags through the same reply path. */
  @Test
  void resolveLeavesUnknownEmojisAndOrdinaryColonsAlone() {
    assertEquals("<:mr_hulk:1528914404966400058>",
        PersonaEmojis.resolve("<:mr_hulk:1528914404966400058>"));
    assertEquals("gold 4: not very long", PersonaEmojis.resolve("gold 4: not very long"));
    assertEquals(":shrug:", PersonaEmojis.resolve(":shrug:"));
    assertEquals("https://tenor.com/view/x", PersonaEmojis.resolve("https://tenor.com/view/x"));
  }

  @Test
  void resolveHandlesNullAndColonlessText() {
    assertEquals(null, PersonaEmojis.resolve(null));
    assertEquals("plain", PersonaEmojis.resolve("plain"));
  }

  /** The reply funnel resolves emojis whether or not the session still has a character pinned. */
  @Test
  void personaFooterPathResolvesEmojis() {
    PersonaStore.clearForTest();
    assertEquals("<a:frieren_stare:111>",
        PersonaStore.appendPersonaFooter(":frieren_stare:", "unbound-session"));
  }

  /** Faces are grouped by situation so the model picks by meaning, not by list position. */
  @Test
  void promptBlockGroupsFacesBySituation() {
    final String block = PersonaEmojis.promptBlock("frieren");
    assertTrue(block.contains("**Flat, no reaction**"), block);
    assertTrue(block.contains("**Tired**"), block);
    assertTrue(block.indexOf("**Flat, no reaction**") < block.indexOf(":frieren_stare:")
        || block.contains("`:frieren_stare:`"), block);
  }

  
  @Test
  void promptBlockNamesTheFacesJustUsedSoTheyAreNotReusedImmediately() {
    assertFalse(PersonaEmojis.promptBlock("frieren").contains("You have just used"));
    PersonaEmojis.noteUsed("a reply <a:frieren_stare:111> ending");
    final String block = PersonaEmojis.promptBlock("frieren");
    assertTrue(block.contains("You have just used"), block);
    assertTrue(block.contains("frieren_stare"), block);
    assertEquals(List.of("frieren_stare"), PersonaEmojis.recent());
  }

  /** Recency is newest first, bounded, and an unknown or repeated name never doubles up. */
  @Test
  void recentTracksNewestFirstWithoutDuplicates() {
    PersonaEmojis.noteUsed("<a:frieren_stare:111>");
    PersonaEmojis.noteUsed("<a:frieren_sleep:222>");
    PersonaEmojis.noteUsed("<a:frieren_stare:111>");
    PersonaEmojis.noteUsed("<:mr_hulk:9>");
    assertEquals(List.of("frieren_stare", "frieren_sleep"), PersonaEmojis.recent());
  }

  /** The reply funnel is what feeds recency, so it must record on the way out. */
  @Test
  void appendPersonaFooterRecordsWhatItJustSent() {
    PersonaStore.clearForTest();
    PersonaStore.appendPersonaFooter("that is a mimic :frieren_sleep:", "unbound");
    assertEquals(List.of("frieren_sleep"), PersonaEmojis.recent());
  }
}
