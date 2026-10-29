package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The background reviewer's gates and parsing (no claude, no git, no Discord). */
class BackgroundCodeReviewTest {
  private static final String A = "a".repeat(40);
  private static final String B = "b".repeat(40);

  @Test
  void commitsParseOldestFirst() {
    final List<BackgroundCodeReview.Commit> c =
        BackgroundCodeReview.parseCommits(B + " 200\n" + A + " 100\njunk\n");
    assertEquals(List.of(A, B), c.stream().map(BackgroundCodeReview.Commit::sha).toList());
    assertTrue(BackgroundCodeReview.parseCommits(null).isEmpty());
  }

  @Test
  void waitsUntilTheCodingBurstIsQuiet() {
    final List<BackgroundCodeReview.Commit> c =
        List.of(new BackgroundCodeReview.Commit(A, 1_000_000L));
    final long newest = 1_000_000_000L;
    assertFalse(BackgroundCodeReview.quiet(c, newest + BackgroundCodeReview.QUIET_MS - 1));
    assertTrue(BackgroundCodeReview.quiet(c, newest + BackgroundCodeReview.QUIET_MS));
    assertFalse(BackgroundCodeReview.quiet(List.of(), newest * 2));
  }

  @Test
  void neverCompetesWithChatForQuota() {
    final long now = 10_000_000L;
    assertFalse(BackgroundCodeReview.usageAllows(null, now));
    assertTrue(BackgroundCodeReview.usageAllows(new CcquotaTracker.Usage(20, "", 40, "", now), now));
    assertFalse(BackgroundCodeReview.usageAllows(new CcquotaTracker.Usage(50, "", 40, "", now), now));
    assertFalse(BackgroundCodeReview.usageAllows(new CcquotaTracker.Usage(10, "", 85, "", now), now));
    // A stale reading doesn't count.
    assertFalse(BackgroundCodeReview.usageAllows(new CcquotaTracker.Usage(1, "", 1, "",
        now - BackgroundCodeReview.USAGE_MAX_AGE_MS - 1), now));
  }

  @Test
  void lockHeldOnlyWhileTheReviewerLives() {
    assertTrue(BackgroundCodeReview.lockHeld(
        BackgroundCodeReview.lockText(ProcessHandle.current())));
    // Same pid but a different start time = a reused pid after a reboot.
    assertFalse(BackgroundCodeReview.lockHeld(ProcessHandle.current().pid() + " 2001-01-01T00:00:00Z"));
    assertFalse(BackgroundCodeReview.lockHeld("999999999 x"));
    assertFalse(BackgroundCodeReview.lockHeld(null));
    assertFalse(BackgroundCodeReview.lockHeld("x"));
  }

  @Test
  void stateKeepsAttempts() {
    assertEquals(new BackgroundCodeReview.State(A, 1), BackgroundCodeReview.parseState(A + " 1"));
    assertEquals(new BackgroundCodeReview.State(A, 0), BackgroundCodeReview.parseState(A));
    assertNull(BackgroundCodeReview.parseState(" "));
  }

  @Test
  void onlyConfirmedFindingsAreDmed() {
    final String verdicts = "### F1: race in foo\n- verdict: CONFIRMED\n- reasoning: x\n"
        + "### F2: maybe leak\n- verdict: PLAUSIBLE\n"
        + "### F3: nope\n- verdict: **REFUTED**\n"
        + "### F4: npe in bar\n- verdict: **CONFIRMED**\n"
        + "### F5: off by one\n- **verdict**: CONFIRMED\n";
    assertEquals(List.of("F1: race in foo", "F4: npe in bar", "F5: off by one"),
        BackgroundCodeReview.confirmedTitles(verdicts));
    assertEquals(5, BackgroundCodeReview.countVerdicts(verdicts));
    assertEquals(5, BackgroundCodeReview.countFindings(verdicts));
    assertTrue(BackgroundCodeReview.isClean("NO FINDINGS"));
    assertTrue(BackgroundCodeReview.isClean("Looked at it all.\nNO FINDINGS"));
    // A refusal or prose is NOT clean - it must not advance past unreviewed code.
    assertFalse(BackgroundCodeReview.isClean("I couldn't read the diff."));
    assertEquals(0, BackgroundCodeReview.countFindings("I couldn't read the diff."));
    assertFalse(BackgroundCodeReview.isClean("### F1: x\n- severity: high"));
    final String dm = BackgroundCodeReview.dmText(List.of("F1: race in foo"), "abc1234",
        Path.of("/r.md"));
    assertTrue(dm.contains("1 confirmed") && dm.contains("F1: race in foo") && dm.length() < 2000);
  }

  @Test
  void bigDiffsAreCutVisibly() {
    final String big = "diff --git a/A.java b/A.java\n" + "x\n".repeat(BackgroundCodeReview.MAX_DIFF_CHARS / 2)
        + "diff --git a/B.java b/B.java\n+y\n";
    final String capped = BackgroundCodeReview.cap(big);
    assertTrue(capped.startsWith("[TRUNCATED") && capped.contains("Files not shown: B.java"));
    assertTrue(capped.length() < BackgroundCodeReview.MAX_DIFF_CHARS + 500);
    assertEquals("small", BackgroundCodeReview.cap("small"));
  }

  @Test
  void promptsKeepTheirContracts() {
    assertTrue(BackgroundCodeReview.REVIEWER_PROMPT.contains(BackgroundCodeReview.CLEAN));
    assertTrue(BackgroundCodeReview.reviewerTask("abc", "+new line").contains("<diff>\n+new line"));
    assertTrue(ClaudeCliRunner.reviewSettings().contains(".gamer-bot"));
  }
}
