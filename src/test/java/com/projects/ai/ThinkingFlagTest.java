package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Effort defaults: opus medium, sonnet high; no --think/--ultrathink (the CLI dropped them). */
class ThinkingFlagTest {

  private static String effortOf(final List<String> cmd) {
    final int i = cmd.indexOf("--effort");
    return i < 0 ? null : cmd.get(i + 1);
  }

  private static List<String> cmd(final String model) {
    return ClaudeCliRunner.buildCommand(model, null, null, "x", null, null, false);
  }

  @Test
  void opusMediumSonnetHigh() {
    assertEquals("high", effortOf(cmd("sonnet")));
    assertEquals("medium", effortOf(cmd("opus")));
    assertEquals("medium", effortOf(cmd("opus-medium")));
    assertEquals(null, effortOf(cmd("haiku")));
    assertFalse(cmd("sonnet").contains("--think"));
  }

  private static List<String> chat(final String model, final String tools) {
    return ClaudeCliRunner.buildCommand(model, tools, null, "x", null, null, true);
  }

  
  @Test
  void sonnetEditorGetsOpusAdvisor() {
    final List<String> c = chat("sonnet", "Read,Edit,Write,Bash,Agent");
    final int i = c.indexOf("--advisor");
    assertEquals(ClaudeCliRunner.OPUS_MODEL, c.get(i + 1));
  }

  @Test
  void noAdvisorWithoutEditOrOnOtherModels() {
    assertFalse(chat("sonnet", "Read,Grep").contains("--advisor"));
    assertFalse(chat("opus", "Read,Edit,Write").contains("--advisor"));
    assertFalse(chat("haiku", "Read,Edit,Write").contains("--advisor"));
    assertFalse(cmd("sonnet").contains("--advisor"));
    // background job (no JSON output) with Edit: no advisor
    assertFalse(ClaudeCliRunner.buildCommand("sonnet", "Read,Edit", null, "x", null, null, false)
        .contains("--advisor"));
  }
}
