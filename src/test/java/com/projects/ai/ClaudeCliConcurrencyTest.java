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

  
  @Test
  void userQueueWaitIsLongEnoughToActuallyQueueATurn() {
    final String raw = System.getenv("CLAUDE_USER_QUEUE_WAIT_SECONDS");
    if (raw == null || raw.isBlank()) {
      assertEquals(900, ClaudeCliRunner.userQueueWaitSeconds());
    }
    assertTrue(ClaudeCliRunner.userQueueWaitSeconds() > 60,
        "queued requests must wait minutes, not fail instantly");
  }

  @Test
  void busyMessageNoLongerTellsUsersToWait() {
    assertTrue(!ClaudeCliRunner.USER_QUEUE_TIMEOUT_MESSAGE.contains("already have a request"),
        "second message from a user should queue, not be rejected as already running");
  }
}
