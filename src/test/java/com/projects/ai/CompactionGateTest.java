package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class CompactionGateTest {

  @Test
  void classifiesCompactionEvents() {
    assertEquals(CompactionGate.Signal.STARTED, CompactionGate.classify(
        "{\"type\":\"system\",\"subtype\":\"status\",\"status\":\"compacting\",\"session_id\":\"s\"}"));
    assertEquals(CompactionGate.Signal.FINISHED, CompactionGate.classify(
        "{\"type\":\"system\",\"subtype\":\"status\",\"status\":null}"));
    assertEquals(CompactionGate.Signal.FINISHED, CompactionGate.classify(
        "{\"type\":\"system\",\"subtype\":\"compact_boundary\",\"compact_metadata\":{}}"));
    assertEquals(CompactionGate.Signal.NONE, CompactionGate.classify(
        "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"s\"}"));
    assertEquals(CompactionGate.Signal.NONE, CompactionGate.classify(
        "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"compacting\"}]}}"));
    assertEquals(CompactionGate.Signal.NONE, CompactionGate.classify("not json \"system\" status"));
  }

  @Test
  void turnMarksSessionAndCloseAlwaysReleases() {
    final CompactionGate.Turn t = new CompactionGate.Turn("sess-a", null);
    t.observe("{\"type\":\"system\",\"subtype\":\"status\",\"status\":\"compacting\"}");
    assertTrue(CompactionGate.isCompacting("sess-a"));
    t.close();
    assertFalse(CompactionGate.isCompacting("sess-a"));
  }

  @Test
  void queuedMessageWaitsUntilCompactBoundary() throws Exception {
    final CompactionGate.Turn t = new CompactionGate.Turn("sess-b", null);
    t.started();
    final AtomicBoolean waited = new AtomicBoolean();
    final CountDownLatch done = new CountDownLatch(1);
    Thread.startVirtualThread(() -> {
      waited.set(CompactionGate.awaitIfCompacting("sess-b", null, 5000));
      done.countDown();
    });
    assertFalse(done.await(200, TimeUnit.MILLISECONDS), "must wait while compacting");
    t.observe("{\"type\":\"system\",\"subtype\":\"compact_boundary\"}");
    assertTrue(done.await(2, TimeUnit.SECONDS));
    assertTrue(waited.get());
    assertFalse(CompactionGate.isCompacting("sess-b"));
  }

  @Test
  void noWaitWhenNotCompacting() {
    assertFalse(CompactionGate.awaitIfCompacting("idle-session", null, 5000));
    assertFalse(CompactionGate.awaitIfCompacting(null, null, 5000));
  }

  @Test
  void statusShowsCompactingThenThinking() {
    final net.dv8tion.jda.api.JDA jda = org.mockito.Mockito.mock(net.dv8tion.jda.api.JDA.class,
        org.mockito.Mockito.RETURNS_DEEP_STUBS);
    TaskStatus.setUsage(jda, net.dv8tion.jda.api.OnlineStatus.ONLINE, "Session 10%");
    TaskStatus.begin(jda, "compact-key", "💭 thinking");
    final CompactionGate.Turn t = new CompactionGate.Turn("sess-c", "compact-key");
    t.started();
    assertTrue(TaskStatus.desired().contains(CompactionGate.COMPACTING), TaskStatus.desired());
    t.finished();
    assertTrue(TaskStatus.desired().contains(CompactionGate.AFTER), TaskStatus.desired());
    TaskStatus.end("compact-key");
  }
}
