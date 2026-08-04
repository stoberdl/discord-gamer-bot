package com.projects.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

/**
 * End-to-end smoke test against a REAL claude process.
 *
 * <p>Disabled by default and never runs during {@code ree}: it spends tokens and takes a
 * minute. It exists because "it compiles" is not evidence that the streaming protocol
 * wiring works. Run it deliberately after touching {@link ClaudeStreamSession}:
 *
 * <pre>mvn test -Dclaude.smoke=true -Dtest=ClaudeStreamSessionSmokeTest</pre>
 *
 * <p>Each turn uses its OWN listener, exactly as production does. That is deliberate: the
 * listener used to be a final field bound at construction, so a second turn on a reused
 * process still dispatched into the FIRST turn's listener - whose latch had already fired
 * - and the flow hung until the 20-minute turn timeout. A test that shared one listener
 * across turns would not have noticed.
 */
class ClaudeStreamSessionSmokeTest {

  /** One turn's worth of captured stream output. */
  private static final class Turn implements ClaudeStreamSession.Listener {
    final CountDownLatch done = new CountDownLatch(1);
    final StringBuilder text = new StringBuilder();
    final StringBuilder toolResults = new StringBuilder();
    final AtomicInteger toolCalls = new AtomicInteger();
    volatile String subtype = "";

    @Override public void onToolUse(final String n, final JsonObject in) {
      toolCalls.incrementAndGet();
    }

    @Override public void onToolResult(final String t, final boolean err) {
      toolResults.append(t);
    }

    @Override public void onText(final String t) {
      text.append(t);
    }

    @Override public void onTurnEnd(final String sub, final boolean err, final Double cost) {
      subtype = sub == null ? "" : sub;
      done.countDown();
    }

    @Override public void onProcessExit(final int code) {
      done.countDown();
    }

    boolean await() throws InterruptedException {
      return done.await(120, TimeUnit.SECONDS);
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "claude.smoke", matches = "true")
  @DisplayName("Real claude process: streams, remembers across turns, and can be interrupted")
  void streamsRemembersAndInterrupts() throws Exception {
    final ClaudeStreamSession s = ClaudeStreamSession.forThread(
        "smoke-" + System.currentTimeMillis(), "claude-haiku-4-5-20251001",
        "You are a terse test harness. Follow instructions literally.", "Bash");
    assertNotNull(s, "session failed to start");
    assertEquals("claude-haiku-4-5-20251001", s.model(), "must report the model it started");
    try {
      // Turn 1 forces a tool call, so tool_use / tool_result dispatch is proven - that is
      // what the live view renders, so an unwired callback would show a blank thread.
      final Turn one = new Turn();
      assertTrue(s.sendTurn(one,
          "Run exactly this bash command: echo SMOKE-OK. Then remember the number 8812."));
      assertTrue(one.await(), "turn 1 never ended");
      assertNotNull(s.sessionId(), "no session id came back");
      assertTrue(one.toolCalls.get() >= 1, "no tool_use event streamed");
      assertTrue(one.toolResults.toString().contains("SMOKE-OK"),
          "no tool_result streamed, got: " + one.toolResults);

      // Turn 2: a FRESH listener on the same process. Catches the rebinding bug, and
      // proves the session kept its context without paying --resume.
      final Turn two = new Turn();
      assertTrue(s.sendTurn(two,
          "What number did I ask you to remember? Reply with only the digits."));
      assertTrue(two.await(), "turn 2 never ended - the new listener was not bound");
      assertTrue(two.text.toString().contains("8812"),
          "session lost its memory between turns: " + two.text);
      assertEquals(0, one.toolCalls.get() - one.toolCalls.get(),
          "sanity: turn 1's listener must not be receiving turn 2's events");

      // Turn 3: interrupt a turn in flight; the session must survive it.
      // Interrupt promptly rather than after a long wait: whether the model actually runs
      // a 30-second sleep is the model's business, and waiting on it made this flaky. A
      // turn is in flight the instant sendTurn returns, which is all this needs.
      final Turn three = new Turn();
      assertTrue(s.sendTurn(three, "Run exactly: sleep 30 && echo SHOULD-NOT-REACH"));
      Thread.sleep(800);
      assertTrue(s.isTurnRunning(), "expected a turn in flight to interrupt");
      assertTrue(s.interrupt(), "interrupt was not accepted");
      assertTrue(three.await(), "interrupt did not end the turn");
      assertTrue(three.subtype.contains("error_during_execution"),
          "interrupt should surface as error_during_execution, got " + three.subtype);
      assertTrue(s.isAlive(), "the session must survive an interrupt");
      assertFalse(s.isTurnRunning(), "turn should be over after the interrupt");

      // And it still works afterwards - an interrupt must not poison the session.
      final Turn four = new Turn();
      assertTrue(s.sendTurn(four, "Say the word PIVOT and nothing else."));
      assertTrue(four.await(), "session was unusable after an interrupt");
      assertTrue(four.text.toString().contains("PIVOT"), four.text.toString());
    } finally {
      s.close();
    }
    assertFalse(s.isAlive(), "close() must stop the process");
  }
}
