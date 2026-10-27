package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WordleHintGuardTest {

  @Test
  void triggersOnWordleAndHint() {
    assertTrue(WordleHintGuard.applies("R give me a wordle hint"));
    assertTrue(WordleHintGuard.applies("today's WORDLE is rough"));
    assertTrue(WordleHintGuard.applies("any hints?"));
    assertTrue(WordleHintGuard.applies("antiwordle today"));
  }

  @Test
  void ignoresUnrelatedText() {
    assertFalse(WordleHintGuard.applies("what's the apex meta"));
    assertFalse(WordleHintGuard.applies("thinking about it"));
    assertFalse(WordleHintGuard.applies(null));
  }

  @Test
  void injectAppendsNoteOnlyWhenTriggered() {
    assertEquals("ctx", WordleHintGuard.inject("ctx", "hello"));
    assertNull(WordleHintGuard.inject(null, "hello"));
    assertEquals(WordleHintGuard.NOTE, WordleHintGuard.inject(null, "wordle hint"));
    final String out = WordleHintGuard.inject("ctx", "wordle hint");
    assertTrue(out.startsWith("ctx\n\n"));
    assertTrue(out.contains("NEVER name any letter"));
    assertTrue(out.contains("nytimes.com/svc/wordle/v2/"));
    assertTrue(out.contains("never give up"));
  }
}
