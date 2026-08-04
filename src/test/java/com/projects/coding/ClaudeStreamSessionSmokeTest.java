package com.projects.coding;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;


class ClaudeStreamSessionSmokeTest {

  @Test
  @EnabledIfSystemProperty(named = "claude.smoke", matches = "true")
  @DisplayName("Real claude process: streams, remembers across turns, and can be interrupted")
  void streamsRemembersAndInterrupts() throws Exception {
    final CountDownLatch t1 = new CountDownLatch(1);
    final CountDownLatch t2 = new CountDownLatch(1);
    final CountDownLatch t3 = new CountDownLatch(1);
    final AtomicInteger turns = new AtomicInteger();
    final StringBuilder text = new StringBuilder();
    final AtomicInteger toolCalls = new AtomicInteger();
    final StringBuilder toolResults = new StringBuilder();
    final StringBuilder lastSubtype = new StringBuilder();

    final ClaudeStreamSession s = ClaudeStreamSession.forThread(
        "smoke-" + System.currentTimeMillis(), "claude-haiku-4-5-20251001",
        "You are a terse test harness. Follow instructions literally.", "Bash",
        new ClaudeStreamSession.Listener() {
          @Override public void onToolUse(final String n, final JsonObject in) {
            toolCalls.incrementAndGet();
          }

          @Override public void onToolResult(final String t, final boolean err) {
            toolResults.append(t);
          }

          @Override public void onText(final String t) {
            text.append(t);
          }

          @Override public void onTurnEnd(final String sub, final boolean err, final Double c) {
            lastSubtype.setLength(0);
            lastSubtype.append(sub);
            switch (turns.incrementAndGet()) {
              case 1 -> t1.countDown();
              case 2 -> t2.countDown();
              default -> t3.countDown();
            }
          }
        });
    assertNotNull(s, "session failed to start");
    try {
      assertTrue(s.sendTurn(
          "Run exactly this bash command: echo SMOKE-OK. Then remember the number 8812."));
      assertTrue(t1.await(120, TimeUnit.SECONDS), "turn 1 never ended");
      assertNotNull(s.sessionId(), "no session id came back");
      assertTrue(toolCalls.get() >= 1, "no tool_use event streamed");
      assertTrue(toolResults.toString().contains("SMOKE-OK"),
          "no tool_result streamed, got: " + toolResults);

      text.setLength(0);
      assertTrue(s.sendTurn("What number did I ask you to remember? Reply with only digits."));
      assertTrue(t2.await(120, TimeUnit.SECONDS), "turn 2 never ended");
      assertTrue(text.toString().contains("8812"),
          "session lost its memory between turns: " + text);

      assertTrue(s.sendTurn("Run exactly: sleep 30 && echo SHOULD-NOT-REACH"));
      Thread.sleep(6000);
      assertTrue(s.isTurnRunning(), "expected a turn in flight to interrupt");
      assertTrue(s.interrupt(), "interrupt was not accepted");
      assertTrue(t3.await(60, TimeUnit.SECONDS), "interrupt did not end the turn");
      assertTrue(lastSubtype.toString().contains("error_during_execution"),
          "interrupt should surface as error_during_execution, got " + lastSubtype);
      assertTrue(s.isAlive(), "the session must survive an interrupt");
      assertFalse(s.isTurnRunning(), "turn should be over after the interrupt");
    } finally {
      s.close();
    }
    assertFalse(s.isAlive(), "close() must stop the process");
  }
}
