package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TaskStatusTest {

  @Test
  void labelStripsMentionsAndTruncates() {
    assertEquals("owner: what changed today",
        TaskStatus.label("owner", "<@1390119852441600060> what changed today"));
    assertTrue(TaskStatus.label("x", "y".repeat(200)).length() <= 74);
  }

  @Test
  void runningTaskWinsOverUsageThenFallsBack() {
    TaskStatus.setUsage(null, net.dv8tion.jda.api.OnlineStatus.ONLINE, "Session 5%");
    assertEquals("Session 5%", TaskStatus.desired());
    TaskStatus.begin(null, "k", "ignored without jda");
    assertEquals("Session 5%", TaskStatus.desired());
  }

  @Test
  void runningTaskIsPrefixedWithBareUsagePercent() throws Exception {
    final net.dv8tion.jda.api.JDA jda = org.mockito.Mockito.mock(net.dv8tion.jda.api.JDA.class,
        org.mockito.Mockito.RETURNS_DEEP_STUBS);
    TaskStatus.setUsage(jda, net.dv8tion.jda.api.OnlineStatus.ONLINE, "Session 73% · 6:09pm");
    TaskStatus.begin(jda, "pct-test", "🔎 searching the web");
    assertEquals("73% 🔎 searching the web (0s)", TaskStatus.desired());
    TaskStatus.end("pct-test");
    assertEquals("Session 73% · 6:09pm", TaskStatus.desired());
  }

  @Test
  void elapsedShorthand() {
    assertEquals("0s", TaskStatus.shortElapsed(400));
    assertEquals("45s", TaskStatus.shortElapsed(45_000));
    assertEquals("3m", TaskStatus.shortElapsed(200_000));
    assertEquals("1h", TaskStatus.shortElapsed(3_600_000));
    assertEquals("1h5m", TaskStatus.shortElapsed(3_900_000));
  }

  @Test
  void toolCallsBecomeGeneralStatements() {
    final com.google.gson.JsonObject none = new com.google.gson.JsonObject();
    assertEquals("🔎 searching the web", TaskStatus.describe("WebSearch", none));
    assertEquals("📂 reading files", TaskStatus.describe("Grep", none));
    assertEquals("✏️ editing code", TaskStatus.describe("Edit", none));
    final com.google.gson.JsonObject bash = new com.google.gson.JsonObject();
    bash.addProperty("command", "set -a; . ./.env; mvn -q test");
    assertEquals("🧪 running tests", TaskStatus.describe("Bash", bash));
    bash.addProperty("command", "journalctl -u gamer-bot -n 300");
    assertEquals("📜 checking logs", TaskStatus.describe("Bash", bash));
    final com.google.gson.JsonObject mcp = new com.google.gson.JsonObject();
    mcp.addProperty("sub", "run");
    assertEquals("💬 posting in Discord", TaskStatus.describe("mcp__discord__discord", mcp));
    assertEquals("🛠 working", TaskStatus.describe("SomethingNew", none));
  }

  @Test
  void streamedOutputKeepsTheResultEnvelope() {
    final String raw = "{\"type\":\"system\",\"subtype\":\"init\"}\n"
        + "{\"type\":\"assistant\",\"message\":{\"content\":[]}}\n"
        + "{\"type\":\"result\",\"session_id\":\"s1\",\"result\":\"hi\"}";
    assertTrue(ClaudeCliRunner.resultLine(raw).contains("\"session_id\":\"s1\""));
    assertEquals("plain", ClaudeCliRunner.resultLine("plain"));
    final java.util.List<String> cmd = ClaudeCliRunner.progressCommand(
        java.util.List.of("claude", "--print", "--output-format", "json", "--model", "x"));
    assertEquals(java.util.List.of("claude", "--print", "--output-format", "stream-json",
        "--verbose", "--model", "x"), cmd);
  }

  
  @Test
  void lateSignOffDoesNotReplaceTheAnswer() {
    final String answer = "{\"type\":\"result\",\"session_id\":\"s1\",\"result\":\"the answer\"}";
    final String done = "{\"type\":\"result\",\"session_id\":\"s1\",\"result\":\"%%DONE%%\"}";
    final String update = "{\"type\":\"result\",\"session_id\":\"s1\",\"result\":\"newer\"}";
    assertEquals(answer, ClaudeCliRunner.resultLine(answer + "\n" + done));
    assertEquals(update, ClaudeCliRunner.resultLine(answer + "\n" + update + "\n" + done));
    assertEquals(done, ClaudeCliRunner.resultLine(done), "asked for silence stays silent");
  }

  @Test
  void resumePromptCarriesOutcomeAndRequest() {
    final var p = new RebuildResume.Pending("c", "m", "u", "s", "opus", "fix the queue", 1, 0L,
        "TESTS FAILED and the bot ROLLED BACK");
    final String prompt = RebuildResume.prompt(p);
    assertTrue(prompt.contains("TESTS FAILED") && prompt.contains("fix the queue"));
    assertTrue(prompt.contains("verify"));
    // A clean resume stays silent: the pre-restart reply already told the user.
    assertTrue(prompt.contains(ClaudeCliRunner.DONE_MARKER) && prompt.contains("post NOTHING"));
  }
}
