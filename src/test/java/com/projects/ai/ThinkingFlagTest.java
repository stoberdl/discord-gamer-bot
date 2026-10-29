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
  void ultrathinkIsMaxEffort() {
    final List<String> cmd = ClaudeCliRunner.buildCommand("sonnet-ultrathink", null, null, "x",
        null, null, false);
    assertFalse(cmd.contains("--ultrathink"));
    assertEquals("max", effortOf(cmd));
  }

  @Test
  void thinkIsHighEffort() {
    final List<String> cmd = ClaudeCliRunner.buildCommand("sonnet-think", null, null, "x",
        null, null, false);
    assertFalse(cmd.contains("--think"));
    assertEquals("high", effortOf(cmd));
  }
}
