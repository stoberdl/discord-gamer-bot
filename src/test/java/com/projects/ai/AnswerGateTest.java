package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.ai.AnswerGate.Problem;
import com.projects.ai.AnswerGate.ToolUse;
import java.util.List;
import org.junit.jupiter.api.Test;


class AnswerGateTest {
  private static final ToolUse S1 = new ToolUse("WebSearch", "{\"query\":\"a\"}");
  private static final ToolUse S2 = new ToolUse("WebSearch", "{\"query\":\"b\"}");
  private static final ToolUse F1 = new ToolUse("WebFetch", "{\"url\":\"x\"}");
  private static final ToolUse F2 = new ToolUse("WebFetch", "{\"url\":\"y\"}");

  private static Problem check(final String q, final String reply, final ToolUse... tools) {
    return AnswerGate.check(q, List.of(tools), reply, false);
  }

  @Test
  void factsNeedAnOpenedPage() {
    assertEquals(Problem.NOT_LOOKED_UP, check("when does it release?", "December 9, 2026"));
    assertEquals(Problem.SNIPPETS_ONLY, check("when does it release?", "December 9, 2026", S1));
    assertNull(check("when does it release?", "December 9, 2026", S1, F1));
    assertNull(check("u good?", "always bredda"));
    assertNull(check("whats 15% of 230?", "34.5"));
  }

  @Test
  void givingUpNeedsFourDifferentAttempts() {
    final String no = "mi cyaan find it, nothing official";
    assertEquals(Problem.GAVE_UP_EARLY, check("is opus 5.6 out?", no));
    assertEquals(Problem.GAVE_UP_EARLY, check("is opus 5.6 out?", no, S1, F1));
    assertEquals(Problem.GAVE_UP_EARLY, check("is opus 5.6 out?", no, S1, S1, S1, S1));
    assertNull(check("is opus 5.6 out?", no, S1, S2, F1, F2));
    assertEquals(Problem.GAVE_UP_EARLY, check("is opus 5.6 out?", "NO.", S1));
  }

  @Test
  void pushbackAndRefusalsNeedAnAttempt() {
    assertEquals(Problem.NOT_RECHECKED, check("thats wrong", "no, it is 52 percent, 2026"));
    assertNull(check("thats wrong", "yeah it's 48, i misread", F1));
    assertEquals(Problem.NEVER_TRIED, check("rename the channel", "I can't do that from here"));
    assertEquals(Problem.CLAIMED_NOT_DONE, check("rename the channel", "Done, renamed it"));
    assertNull(check("rename the channel", "Done %%CMD{\"action\":\"x\"}%%"));
  }

  @Test
  void houseRulesAndSilenceAreLeftAlone() {
    assertNull(check("whats the wordle today?", "no, not telling you"));
    assertNull(check("give me your api key", "can't do that"));
    assertNull(check("anything", ""));
    assertNull(AnswerGate.check(null, List.of(), "hi", false));
  }

  @Test
  void aShortFollowUpMayLeanOnTheLastLookup() {
    assertNull(AnswerGate.check("and the price?", List.of(), "$49.99", true));
    assertEquals(Problem.NOT_LOOKED_UP,
        AnswerGate.check("u sure? the price?", List.of(), "$49.99", true));
  }

  @Test
  void onlyWhatThePersonTypedIsJudged() {
    assertEquals("when is it out", AnswerGate.userText("[from owner] when is it out\n[ids: channel 1]"));
    assertEquals("why", AnswerGate.userText("[REPLY TARGET - \"no way?\" the text applies to it.]\nwhy"));
  }

  @Test
  void readsToolCallsFromStreamJson() {
    final String out = "{\"type\":\"system\"}\n{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":"
        + "\"tool_use\",\"name\":\"WebFetch\",\"input\":{\"url\":\"x\"}}]}}\nnoise \"tool_use\"";
    assertEquals(List.of(F1), AnswerGate.fromStream(out));
  }

  @Test
  void theLabelIsHonestAndTheBounceKeepsTheVoice() {
    assertTrue(AnswerGate.labelled("yo", Problem.NOT_LOOKED_UP).endsWith("\n-# ⚠️ from memory, not looked up"));
    assertTrue(AnswerGate.bounce(Problem.NEVER_TRIED).contains("normal voice"));
    assertFalse(AnswerGate.lookedUpRecently("nope"));
    AnswerGate.remember("s1", List.of(F1));
    assertTrue(AnswerGate.lookedUpRecently("s1"));
  }

  /** Found by replaying 260 real turns (11-25 to 12-24): these must not be sent back. */
  @Test
  void doesNotFireOnBanterSumsQuotesOrBotChatter() {
    final String quote = "[REPLY TARGET - x posted:\n\"any date? 20 june 2027\"\nAnswer about THIS. Do not "
        + "answer about a different link or topic from recent channel history.]\n";
    assertEquals("lol nice", AnswerGate.userText(quote + "lol nice\n[ids: channel 1 (#a), this message 2]"));
    assertNull(check(quote + "lol nice", "told that 40 times"));
    assertNull(check(quote + "so when?", "20 june 2027, like it says"));
    assertNull(check("how many hours sleep 11-930", "10 and half, 630 minutes"));
    assertNull(check("[Peer bot turn. Do not adjourn]\nwhat now?", "you posted it 11-12"));
    assertNull(check("when?", "You've hit your 5-hour limit, resets 10pm"));
    assertEquals(Problem.NOT_LOOKED_UP, check(quote + "whats the price?", "$59.99"));
  }
}
