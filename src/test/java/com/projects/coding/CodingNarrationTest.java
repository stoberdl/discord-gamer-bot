package com.projects.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


class CodingNarrationTest {

  private static List<String> chunk(final String prose) {
    final List<String> out = new ArrayList<>();
    CodingFlow.splitNarrationForTest(prose, out::add);
    return out;
  }

  @Test
  @DisplayName("Ordinary narration posts as one message, contract line stripped")
  void ordinaryNarration() {
    final List<String> parts = chunk("""
[text kept private]
""");
    assertEquals(1, parts.size(), parts.toString());
    assertFalse(parts.get(0).contains("%%CODE"), "the machinery line must not be shown");
    assertTrue(parts.get(0).contains("hero emoji has to lead"), parts.get(0));
    assertTrue(parts.get(0).contains("untracked players still resolve"), parts.get(0));
  }

  @Test
  @DisplayName("Long narration is SPLIT, never truncated - the reasoning is the payload")
  void longNarrationSplitsNotTruncates() {
    final StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 40; i++) {
      sb.append("Paragraph ").append(i)
        .append(" explaining a change in enough detail to be worth reading. ".repeat(3))
        .append("\n\n");
    }
    final String prose = sb.toString();
    final List<String> parts = chunk(prose);
    assertTrue(parts.size() > 1, "should have split across messages");
    for (final String p : parts) {
      assertTrue(p.length() <= 1900, "chunk over Discord's limit: " + p.length());
    }
    final String joined = String.join(" ", parts);
    for (int i = 0; i < 40; i++) {
      assertTrue(joined.contains("Paragraph " + i + " "), "lost paragraph " + i);
    }
  }

  @Test
  @DisplayName("A single oversized paragraph is still emitted, in pieces")
  void oversizedParagraph() {
    final String prose = "x".repeat(5000);
    final List<String> parts = chunk(prose);
    assertTrue(parts.size() >= 3, "expected several pieces, got " + parts.size());
    assertEquals(5000, parts.stream().mapToInt(String::length).sum());
  }

  @Test
  @DisplayName("Nothing is posted when there is no narration")
  void emptyNarrationPostsNothing() {
    assertTrue(chunk("").isEmpty());
    assertTrue(chunk("   ").isEmpty());
    assertTrue(chunk(null).isEmpty());
    assertTrue(chunk("%%CODE{\"status\":\"done\",\"summary\":\"x\"}%%").isEmpty());
  }
}
