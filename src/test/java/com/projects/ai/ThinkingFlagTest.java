package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;


class ThinkingFlagTest {

  private static String effortOf(final List<String> cmd) {
    final int i = cmd.indexOf("--effort");
    return i < 0 ? null : cmd.get(i + 1);
  }

  @Test
  void plainSonnetDefaultsToHighEffort() {
    assertEquals("high", effortOf(ClaudeCliRunner.buildCommand("sonnet", null, null, "x",
        null, null, false)));
    assertEquals("medium", effortOf(ClaudeCliRunner.buildCommand("opus-medium", null, null, "x",
        null, null, false)));
    assertEquals(null, effortOf(ClaudeCliRunner.buildCommand("haiku", null, null, "x",
        null, null, false)));
  }

  @Test
  void thinkIsMediumEffort() {
    final List<String> cmd = ClaudeCliRunner.buildCommand("sonnet-think", null, null, "x",
        null, null, false);
    assertFalse(cmd.contains("--think"));
    assertEquals("medium", effortOf(cmd));
  }
}
