package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ChatStreamPoolTest {

  @Test
  void streamCommandSwitchesFormatsAndKeepsTools() {
    final List<String> oneShot = ClaudeCliRunner.buildCommand("sonnet", "Read,Grep,mcp__discord",
        null, null, "abc", null, true);
    final List<String> cmd = ChatStreamPool.streamCommand(oneShot);
    assertEquals("stream-json", cmd.get(cmd.indexOf("--output-format") + 1));
    assertEquals("stream-json", cmd.get(cmd.indexOf("--input-format") + 1));
    assertTrue(cmd.contains("--verbose"));
    assertTrue(cmd.contains("--tools"));
    assertEquals("abc", cmd.get(cmd.indexOf("--resume") + 1));
    assertEquals(oneShot.size() + 3, cmd.size());
  }

  @Test
  void reuseKeySeparatesPersonaToolsAndModel() {
    final String k = ChatStreamPool.key("opus", "Read", "peon", null);
    assertEquals(k, ChatStreamPool.key("opus", "Read", "peon", null));
    assertFalse(k.equals(ChatStreamPool.key("opus", "Read", "doakes", null)));
    assertFalse(k.equals(ChatStreamPool.key("opus", "Read,Bash", "peon", null)));
    assertFalse(k.equals(ChatStreamPool.key("sonnet", "Read", "peon", null)));
    assertFalse(k.equals(ChatStreamPool.key("opus", "Read", "peon", "flair")));
  }

  @Test
  void contextLinesAreSentOncePerProcess() {
    final ChatStreamPool.Live live = new ChatStreamPool.Live(null, "k", null);
    assertEquals("rule A\nmsg 1", ChatStreamPool.newContext(live, "rule A\nmsg 1"));
    assertEquals("msg 2", ChatStreamPool.newContext(live, "rule A\nmsg 1\nmsg 2"));
    assertEquals("", ChatStreamPool.newContext(live, "rule A"));
    assertEquals("", ChatStreamPool.newContext(live, null));
  }

  @Test
  void imageTurnsStayOneShot() {
    assertFalse(ChatStreamPool.usable("look\n/tmp/r_img_123.png"));
  }

  @Test
  void memInfoIsReadable() {
    assertTrue(ChatStreamPool.memAvailableKb() > 0);
  }

  @Test
  void noFollowUpInterruptWithoutALiveTurn() {
    assertFalse(ChatStreamPool.interruptForFollowUp("nope", "u"));
    assertFalse(ChatStreamPool.interruptForFollowUp(null, "u"));
  }

  @Test
  void outcomeReadsResultText() {
    final com.google.gson.JsonObject env = new com.google.gson.JsonObject();
    env.addProperty("result", "hi");
    assertEquals("hi", new ChatStreamPool.Outcome("s", env, false, false).resultText());
    assertEquals("", new ChatStreamPool.Outcome("s", null, false, true).resultText());
  }

  @org.junit.jupiter.api.Test
  void awaitTurnGivesUpOnSilentStream() throws Exception {
    final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
    final long stale = System.currentTimeMillis() - ChatStreamPool.STALL_MS - 1000;
    final long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(20);
    org.junit.jupiter.api.Assertions.assertFalse(
        ChatStreamPool.awaitTurn(done, () -> stale, () -> false, deadline));
  }

  @org.junit.jupiter.api.Test
  void awaitTurnReturnsTrueWhenDone() throws Exception {
    final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
    done.countDown();
    final long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(1);
    org.junit.jupiter.api.Assertions.assertTrue(
        ChatStreamPool.awaitTurn(done, System::currentTimeMillis, () -> false, deadline));
  }

  @org.junit.jupiter.api.Test
  void awaitTurnWaitsOutSilentToolCall() throws Exception {
    final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
    final long stale = System.currentTimeMillis() - ChatStreamPool.STALL_MS - 1000;
    final long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(300);
    // Silent past STALL_MS but a tool is running: it rides to the deadline instead of bailing.
    final long t0 = System.nanoTime();
    org.junit.jupiter.api.Assertions.assertFalse(
        ChatStreamPool.awaitTurn(done, () -> stale, () -> true, deadline));
    org.junit.jupiter.api.Assertions.assertTrue(System.nanoTime() - t0 >= 250_000_000L);
  }
}
