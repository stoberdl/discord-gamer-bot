package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// Needs the private personality and rule files, so it is skipped here.
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRIVATE_FILES", matches = "true")
class RuleStoreTest {

  @Test
  void whenLineLimitsTheRule(@TempDir final Path dir) throws Exception {
    Files.writeString(dir.resolve("wordle.md"), "when: wordle|\\bhints?\\b\nno letters");
    Files.writeString(dir.resolve("always.md"), "be brief");
    final List<RuleStore.Rule> rules = RuleStore.load(dir);
    assertEquals(2, rules.size());
    assertTrue(RuleStore.render(rules, "give me a HINT").contains("[wordle] no letters"));
    assertTrue(RuleStore.render(rules, "give me a HINT").contains("[always] be brief"));
    final String plain = RuleStore.render(rules, "hello there");
    assertTrue(plain.contains("[always] be brief"));
    assertTrue(!plain.contains("no letters"));
  }

  @Test
  void ignoresReadmeUnderscoreNonMdAndEmpty(@TempDir final Path dir) throws Exception {
    Files.writeString(dir.resolve("README.md"), "docs");
    Files.writeString(dir.resolve("_draft.md"), "draft");
    Files.writeString(dir.resolve("notes.txt"), "txt");
    Files.writeString(dir.resolve("empty.md"), "when: x\n   ");
    assertEquals(0, RuleStore.load(dir).size());
    assertEquals("", RuleStore.render(RuleStore.load(dir), "x"));
  }

  @Test
  void badRegexSkipsOnlyThatFile(@TempDir final Path dir) throws Exception {
    Files.writeString(dir.resolve("bad.md"), "when: (unclosed\nbody");
    Files.writeString(dir.resolve("good.md"), "body");
    assertEquals(List.of("good"), RuleStore.load(dir).stream().map(RuleStore.Rule::name).toList());
  }

  @Test
  void missingDirIsNoRules() {
    assertEquals(0, RuleStore.load(Paths.get("/nonexistent/rules-dir")).size());
    assertNull(RuleStore.parse("x", "when: a"));
  }

  @Test
  void commentsAreStrippedAndOversizedFilesSkipped(@TempDir final Path dir) throws Exception {
    Files.writeString(dir.resolve("a.md"), "when: x\n<!-- who asked -->\nkeep this");
    Files.writeString(dir.resolve("big.md"), "y".repeat(RuleStore.MAX_FILE_CHARS + 1));
    final List<RuleStore.Rule> rules = RuleStore.load(dir);
    assertEquals(List.of("a"), rules.stream().map(RuleStore.Rule::name).toList());
    assertEquals("keep this", rules.get(0).body());
  }

  @Test
  void runawayRegexIsSkippedNotHung() {
    final RuleStore.Rule evil = RuleStore.parse("evil", "when: (a+)+$\nbody");
    final long t0 = System.nanoTime();
    assertTrue(!evil.appliesTo("a".repeat(1500) + "!"));
    assertTrue(System.nanoTime() - t0 < 2_000_000_000L);
  }

  
  @Test
  void shippedWordleRuleFiresOnHintAndBansAnswer() {
    final String block = RuleStore.render(RuleStore.load(Paths.get("rules")), "hint");
    assertTrue(block.contains("NEVER name any letter"));
    assertTrue(block.contains("NEVER reveal the actual word"));
  }
}
