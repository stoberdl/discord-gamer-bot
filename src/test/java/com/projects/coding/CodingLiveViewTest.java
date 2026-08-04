package com.projects.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


class CodingLiveViewTest {

  private static JsonObject json(final String s) {
    return JsonParser.parseString(s).getAsJsonObject();
  }

  @Test
  @DisplayName("[text kept private]")
  void editRendersAsDiff() {
    final JsonObject in = json("""
[text kept private]
""");
    final String out = CodingLiveView.editLineForTest("Edit", in);

    assertTrue(out.startsWith("✏️ scripts/sample.js"), out);
    assertTrue(out.contains("```diff"), "must be a diff block so Discord colours it");
    assertTrue(out.contains("-module.exports = { add };"), out);
    assertTrue(out.contains("+function subtract(a, b) {"), out);
    assertTrue(out.contains("+module.exports = { add, subtract };"), out);
    assertTrue(out.endsWith("```"), out);
  }

  @Test
  @DisplayName("A huge edit is clipped rather than flooding the thread")
  void hugeEditIsClipped() {
    final StringBuilder big = new StringBuilder();
    for (int i = 0; i < 200; i++) {
      big.append("line ").append(i).append("\\n");
    }
    final JsonObject in = new JsonObject();
    in.addProperty("file_path", "Big.java");
    in.addProperty("old_string", "");
    in.addProperty("new_string", big.toString().replace("\\n", "\n"));
    final String out = CodingLiveView.editLineForTest("Edit", in);
    assertTrue(out.contains("more line(s)"), "must say how much was elided");
    assertTrue(out.length() < 1800, "clipped diff was " + out.length() + " chars");
  }

  @Test
  @DisplayName("Write renders its content as additions")
  void writeRendersContent() {
    final JsonObject in = json("{\"file_path\":\"New.java\",\"content\":\"package a;\\nclass B {}\"}");
    final String out = CodingLiveView.editLineForTest("Write", in);
    assertTrue(out.startsWith("📄 New.java"), out);
    assertTrue(out.contains("+package a;"), out);
    assertTrue(out.contains("+class B {}"), out);
  }

  @Test
  @DisplayName("A code fence inside tool text cannot break out of the transcript")
  void nestedFencesAreDefused() {
    final String out = CodingLiveView.truncateForTest("echo '```' > x", 100);
    assertFalse(out.contains("```"), out);
  }

  @Test
  @DisplayName("tool_result content flattens from both string and block-array shapes")
  void toolResultFlattens() {
    assertEquals("hello", ClaudeStreamSession.flatten(
        JsonParser.parseString("\"hello\"")));
    assertEquals("ab", ClaudeStreamSession.flatten(
        JsonParser.parseString("[{\"type\":\"text\",\"text\":\"a\"},{\"type\":\"text\",\"text\":\"b\"}]")));
    assertEquals("", ClaudeStreamSession.flatten(null));
    assertEquals("", ClaudeStreamSession.flatten(JsonParser.parseString("null")));
  }
}
