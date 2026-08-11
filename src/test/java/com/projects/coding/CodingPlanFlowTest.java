package com.projects.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.Test;


class CodingPlanFlowTest {

  @Test
  void reminderIsAppendedOnceApproved() {
    final CodingSession s = new CodingSession("t", "u", "c");
    assertEquals("do the thing", CodingFlow.withPlanReminder(s, "do the thing"));

    s.requirements = List.of("register /ping", "add a test");
    s.approach = "wire it into CommandListener";
    final String out = CodingFlow.withPlanReminder(s, "continue");
    assertTrue(out.startsWith("continue"));
    assertTrue(out.contains("Approved plan reminder"));
    assertTrue(out.contains("wire it into CommandListener"));
    assertTrue(out.contains("1. register /ping"));
    assertTrue(out.contains("2. add a test"));
  }

  @Test
  void checklistRendersStatusIcons() {
    final var input = JsonParser.parseString(
        "{\"todos\":[{\"content\":\"register /ping\",\"status\":\"completed\"},"
        + "{\"content\":\"add a test\",\"status\":\"in_progress\"},"
        + "{\"content\":\"update docs\",\"status\":\"pending\"}]}").getAsJsonObject();
    final String text = CodingFlow.checklistText(input);
    assertTrue(text.startsWith("📋"));
    assertTrue(text.contains("✅ register /ping"));
    assertTrue(text.contains("🔄 add a test"));
    assertTrue(text.contains("⬜ update docs"));
  }

  @Test
  void checklistIgnoresEmptyOrMalformedInput() {
    assertNull(CodingFlow.checklistText(null));
    assertNull(CodingFlow.checklistText(JsonParser.parseString("{}").getAsJsonObject()));
    assertNull(CodingFlow.checklistText(
        JsonParser.parseString("{\"todos\":[]}").getAsJsonObject()));
    assertNull(CodingFlow.checklistText(
        JsonParser.parseString("{\"todos\":[{\"status\":\"pending\"}]}").getAsJsonObject()));
  }

  @Test
  void questionTextIsCompactAndCarriesAnswerLine() {
    final CodingSession s = new CodingSession("t", "u", "c");
    s.lastQuestion = "Which storage?";
    s.options = List.of(
        new CodingSession.Option("a", "JSON file", "simple, no deps"),
        new CodingSession.Option("b", "SQLite", "queryable, heavier"));
    final String q = CodingFlow.questionText(s, null);
    assertTrue(q.contains("**Which storage?**"));
    assertTrue(q.contains("**A** — JSON file"));
    assertTrue(q.contains("-# simple, no deps"));
    final String locked = CodingFlow.questionText(s, "A — JSON file");
    assertTrue(locked.contains("✅ A — JSON file"));
  }
}
