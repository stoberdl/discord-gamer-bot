package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import org.junit.jupiter.api.Test;

// Needs the private personality and rule files, so it is skipped here.
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRIVATE_FILES", matches = "true")
class PersonaStoreTest {

  private static final Path DIR = Paths.get(AppPaths.PROJECT_DIR, "personas");

  @AfterEach
  void clearBindings() {
    PersonaStore.clearForTest();
  }

  @Test
  void availableListsShippedPersonasAndHidesShared() {
    final List<String> names = PersonaStore.available();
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

  
  @Test
  void boundSessionKeepsItsPersona() {
    PersonaStore.bind("sess-1", "jeeves");
    for (int i = 0; i < 25; i++) {
      assertEquals("jeeves", PersonaStore.pick("sess-1"));
    }
  }

  @Test
  void unknownSessionRollsFreshRatherThanFailing() {
    assertNotNull(PersonaStore.pick("never-seen-this-session"));
  }

  
  @Test
  void rollingCoversTheWholeRoster() {
    final List<String> names = PersonaStore.available();
    final Set<String> seen = new HashSet<>();
    for (int i = 0; i < names.size() * 300; i++) {
      seen.add(PersonaStore.pick(null));
    }
    assertEquals(new HashSet<>(names), seen);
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
    PersonaStore.bind("sess-1", "gumshoe");
    final String out = PersonaStore.appendPersonaFooter("here is your answer", "sess-1");
    assertEquals("here is your answer\n-# persona: " + PersonaStore.displayName("gumshoe"), out);
    assertTrue(out.endsWith("\n-# persona: The Gumshoe"), out);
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
    for (final String name : PersonaStore.available()) {
      final String body = Files.readString(DIR.resolve(name + ".md"));
      assertTrue(body.contains("## Voice"), name + " has no Voice section");
      assertTrue(body.contains("## Scenes"), name + " has no Scenes section");
      assertTrue(body.startsWith("# "), name + " does not open with its character name");
    }
  }
}
