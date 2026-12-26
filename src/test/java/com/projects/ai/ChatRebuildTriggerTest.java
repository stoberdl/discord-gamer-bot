package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Covers the direct-edit + auto-rebuild path that replaced the coding-session flow.
 *
 *
 * <p>The decision logic is what matters here: an edit must never fail to rebuild (the change
 * would sit uncommitted), and an ordinary chat message must never rebuild (the bot would
 * restart on every "who counters Magik").
 */
class ChatRebuildTriggerTest {

  // ── the hybrid decision ───────────────────────────────────────────────────

  @Test
  @DisplayName("rebuild CMD alone fires a rebuild")
  void cmdFires() {
    assertTrue(ChatRebuildTrigger.shouldRebuild(true, "abc", "abc"),
        "the agent explicitly asked to rebuild");
  }

  @Test
  @DisplayName("backstop: a changed source fingerprint fires a rebuild without the CMD")
  void backstopFires() {
    assertTrue(ChatRebuildTrigger.shouldRebuild(false, "before", "after"),
        "files changed during the turn, so the edit must still go live");
  }

  @Test
  @DisplayName("an ordinary chat turn does not rebuild")
  void quietTurnDoesNotFire() {
    assertFalse(ChatRebuildTrigger.shouldRebuild(false, "same", "same"));
  }

  @Test
  @DisplayName("a missing fingerprint never fires on its own")
  void nullFingerprintsAreNoOpinion() {
    // null = not an editor, or git failed. Guessing "changed" there would restart the bot
    // for users who cannot edit anything at all.
    assertFalse(ChatRebuildTrigger.shouldRebuild(false, null, "after"));
    assertFalse(ChatRebuildTrigger.shouldRebuild(false, "before", null));
    assertFalse(ChatRebuildTrigger.shouldRebuild(false, null, null));
    assertFalse(ChatRebuildTrigger.changed(null, null));
  }

  @Test
  @DisplayName("an explicit CMD still wins when no fingerprint could be taken")
  void cmdWinsWithoutFingerprints() {
    assertTrue(ChatRebuildTrigger.shouldRebuild(true, null, null));
  }

  // ── fingerprinting ────────────────────────────────────────────────────────

  @Test
  @DisplayName("same tree state hashes the same, changed contents hash differently")
  void fingerprintTracksContent() {
    final String diff = "diff --git a/src/Foo.java b/src/Foo.java\n+int x = 1;";
    assertEquals(ChatRebuildTrigger.fingerprint(diff, ""),
        ChatRebuildTrigger.fingerprint(diff, ""));
    assertNotEquals(ChatRebuildTrigger.fingerprint(diff, ""),
        ChatRebuildTrigger.fingerprint(diff + "\n+int y = 2;", ""));
  }

  @Test
  @DisplayName("editing an already-modified file is detected")
  void secondEditToDirtyFileDetected() {
    // The regression this guards: `git status` prints " M src/Foo.java" before AND after a
    // further edit, so a status-line fingerprint would miss it. Hashing the diff body does not.
    final String before = ChatRebuildTrigger.fingerprint("@@ -1 +1 @@\n-a\n+b", "");
    final String after = ChatRebuildTrigger.fingerprint("@@ -1 +1 @@\n-a\n+c", "");
    assertTrue(ChatRebuildTrigger.changed(before, after));
  }

  @Test
  @DisplayName("a brand new untracked source file is detected")
  void newFileDetected() {
    final String before = ChatRebuildTrigger.fingerprint("", "");
    final String after = ChatRebuildTrigger.fingerprint("", "src/main/java/com/projects/New.java\n");
    assertTrue(ChatRebuildTrigger.changed(before, after));
  }

  @Test
  @DisplayName("fingerprint is null-safe")
  void fingerprintNullSafe() {
    assertEquals(ChatRebuildTrigger.fingerprint(null, null), ChatRebuildTrigger.fingerprint("", ""));
  }

  // ── what the backstop watches ─────────────────────────────────────────────

  @Test
  @DisplayName("backstop watches source, not the git-tracked files the bot rewrites at runtime")
  void watchedPathsAreSourceOnly() {
    assertTrue(ChatRebuildTrigger.SOURCE_PATHS.contains("src"), "code must be watched");
    assertTrue(ChatRebuildTrigger.SOURCE_PATHS.contains("pom.xml"), "build file must be watched");
    // These are rewritten by the running bot on ordinary messages. Watching them would make
    // the bot restart mid-conversation, over and over.
    for (final String runtimeState : new String[] {"logs", "data", "avatar_state.txt", "target"}) {
      assertFalse(ChatRebuildTrigger.SOURCE_PATHS.contains(runtimeState),
          runtimeState + " is runtime state, not source - watching it would restart-loop the bot");
    }
    assertFalse(ChatRebuildTrigger.SOURCE_PATHS.contains("personas"),
        "persona edits are live without a rebuild");
  }

  @Test
  @DisplayName("snapshot is null for a user who holds no edit tools")
  void nonEditorGetsNoSnapshot() {
    // A user who cannot edit can never have changed the tree, so no git call is made for them.
    // (.env is sourced before `mvn test`, so AI_TOOLS_FULL may be populated - only assert on an
    // id that is definitely not on it.)
    final String notAnEditor = "55";
    org.junit.jupiter.api.Assumptions.assumeFalse(
        com.projects.botconfig.AiConfig.isFullToolsUser(notAnEditor));
    org.junit.jupiter.api.Assertions.assertNull(ChatRebuildTrigger.snapshot(notAnEditor));
    org.junit.jupiter.api.Assertions.assertNull(ChatRebuildTrigger.snapshot(null));
  }

  @Test
  void chatRebuildWaitsForReplyWithoutPostingNotice() {
    assertTrue(ChatRebuildTrigger.REPLY_GRACE_SECONDS > 0,
        "exit must wait long enough for the queued reply to land");
  }

  
  @org.junit.jupiter.api.Test
  void restartWaitsForRunningAnswersButNotForever() {
    final java.util.concurrent.atomic.AtomicInteger polls = new java.util.concurrent.atomic.AtomicInteger();
    org.junit.jupiter.api.Assertions.assertTrue(ChatRebuildTrigger.awaitIdle(
        () -> polls.incrementAndGet() < 5 ? 1 : 0, 5_000, 5, 10));
    org.junit.jupiter.api.Assertions.assertTrue(polls.get() >= 6);
    org.junit.jupiter.api.Assertions.assertFalse(ChatRebuildTrigger.awaitIdle(() -> 1, 60, 5, 10));
    org.junit.jupiter.api.Assertions.assertEquals(0, ClaudeCliRunner.activeChatTurns());
  }
}
