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
}
