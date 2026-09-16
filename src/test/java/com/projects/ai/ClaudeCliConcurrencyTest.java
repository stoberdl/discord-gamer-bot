package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;


class ClaudeCliConcurrencyTest {

  @Test
  void globalConcurrencyAllowsMoreThanOne() {
    assertTrue(ClaudeCliRunner.globalConcurrency() > 1,
        "global CLI gate must allow more than 1 concurrent request");
  }

  @Test
  void globalConcurrencyDefaultsToFourWithoutEnvOverride() {
    final String raw = System.getenv("CLAUDE_CLI_CONCURRENCY");
    if (raw == null || raw.isBlank()) {
      assertEquals(4, ClaudeCliRunner.globalConcurrency());
    }
  }
}
