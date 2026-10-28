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
  void resumePromptCarriesOutcomeAndRequest() {
    final var p = new RebuildResume.Pending("c", "m", "u", "s", "opus", "fix the queue", 1, 0L,
        "TESTS FAILED and the bot ROLLED BACK");
    final String prompt = RebuildResume.prompt(p);
    assertTrue(prompt.contains("TESTS FAILED") && prompt.contains("fix the queue"));
    assertTrue(prompt.contains("verify"));
  }
}
