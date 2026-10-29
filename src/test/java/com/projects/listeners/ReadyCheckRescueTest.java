package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import net.dv8tion.jda.api.entities.User;
import org.junit.jupiter.api.Test;

class ReadyCheckRescueTest {

  @Test
  void thumbsUpAnySkinToneOnly() {
    assertTrue(ReadyCheckRescue.isThumbsUp("👍"));
    assertTrue(ReadyCheckRescue.isThumbsUp(" 👍🏽 "));
    assertFalse(ReadyCheckRescue.isThumbsUp("👍 nice"));
    assertFalse(ReadyCheckRescue.isThumbsUp("ok"));
    assertFalse(ReadyCheckRescue.isThumbsUp(null));
    // Phone keyboards send the emoji-presentation form; some people send two.
    assertTrue(ReadyCheckRescue.isThumbsUp("👍\uFE0F"));
    assertTrue(ReadyCheckRescue.isThumbsUp("👍👍"));
    assertTrue(ReadyCheckRescue.isThumbsUp("👍🏿\uFE0F 👍"));
  }

  @Test
  void repliesTellTheTruthAboutWhatHappened() {
    assertTrue(ReadyCheckRescue.replyFor(ReadyCheckRescue.Outcome.APPLIED,
        ReadyCheckRescue.Action.MAYBE).contains("marked you maybe"));
    assertTrue(ReadyCheckRescue.replyFor(ReadyCheckRescue.Outcome.COOLDOWN,
        ReadyCheckRescue.Action.READY).contains("start a new one"));
    assertTrue(ReadyCheckRescue.replyFor(ReadyCheckRescue.Outcome.ENDED,
        ReadyCheckRescue.Action.READY).contains("already finished"));
    assertTrue(ReadyCheckRescue.replyFor(ReadyCheckRescue.Outcome.STARTED,
        ReadyCheckRescue.Action.PASS).contains("marking you passed"));
    // Ready At on a dead check sets no time - it says so instead of "marked you ready at...".
    assertTrue(ReadyCheckRescue.replyFor(ReadyCheckRescue.Outcome.STARTED,
        ReadyCheckRescue.Action.READY_AT).contains("when it appears"));
    assertTrue(ReadyCheckRescue.replyFor(ReadyCheckRescue.Outcome.APPLIED,
        ReadyCheckRescue.Action.READY_AT).contains("press **Ready At...**"));
  }

  @Test
  void rosterIsReadOffTheDeadMessage() {
    final net.dv8tion.jda.api.entities.Message m =
        mock(net.dv8tion.jda.api.entities.Message.class);
    final net.dv8tion.jda.api.entities.MessageEmbed e =
        mock(net.dv8tion.jda.api.entities.MessageEmbed.class);
    when(m.getContentRaw()).thenReturn("<@444287523225600049>");
    when(e.getDescription()).thenReturn("<@444287523225600049>\n\nraid tonight\n\n"
        + "**Ann** started a ready check for 3 users\n\n"
        + "✅ Ann\n🤷 Bob 🎮\n🚫 ~~Cy~~\n❌ Dee (ready in 5min)");
    when(m.getEmbeds()).thenReturn(java.util.List.of(e));
    final net.dv8tion.jda.api.entities.Guild g = mock(net.dv8tion.jda.api.entities.Guild.class);
    member(g, "Ann", "1");
    member(g, "Bob", "2");
    member(g, "Cy", "3");
    member(g, "Dee", "444287523225600049");
    final ReadyCheckRescue.Roster r = ReadyCheckRescue.readRoster(m, g);
    assertEquals("ready", r.status().get("1"));
    assertEquals("maybe", r.status().get("2"));
    assertEquals("passed", r.status().get("3"));
    assertEquals("", r.status().get("444287523225600049"));
    assertEquals("Ann", r.initiatorName());
    assertEquals("raid tonight\n\n**Ann** started a ready check for 3 users", r.description());
  }

  private static void member(final net.dv8tion.jda.api.entities.Guild g, final String name,
      final String id) {
    final net.dv8tion.jda.api.entities.Member mem =
        mock(net.dv8tion.jda.api.entities.Member.class);
    when(mem.getId()).thenReturn(id);
    when(g.getMembersByEffectiveName(name, true)).thenReturn(java.util.List.of(mem));
  }

  @Test
  void readyButtonsMapToTheirCheckId() {
    assertEquals("abc", ButtonListener.readyCheckIdOf("toggle_ready_abc"));
    assertEquals("abc", ButtonListener.readyCheckIdOf("maybe_abc"));
    assertEquals("abc", ButtonListener.readyCheckIdOf("pass_abc"));
    assertNull(ButtonListener.readyCheckIdOf("code:123"));
    assertNull(ButtonListener.readyCheckIdOf("save_ready_abc"));
  }

  @Test
  void promptTellsRToFixAndReadyNotExplain() {
    final User u = mock(User.class);
    when(u.getName()).thenReturn("member3");
    when(u.getId()).thenReturn("100000000000000018");
    final String p = ReadyCheckRescue.prompt(u, ReadyCheckRescue.Action.READY, null,
        "the check was lost on a restart");
    assertTrue(p.contains("do not explain") && p.contains("mark member3 ready"));
    assertTrue(ReadyCheckRescue.prompt(u, ReadyCheckRescue.Action.PASS, null, "x")
        .contains("mark member3 passed"));
    assertEquals(ReadyCheckRescue.Action.MAYBE, ReadyCheckRescue.Action.ofButton("maybe_x"));
    assertEquals(ReadyCheckRescue.Action.PASS, ReadyCheckRescue.Action.ofButton("pass_x"));
    assertEquals(ReadyCheckRescue.Action.READY, ReadyCheckRescue.Action.ofButton("toggle_ready_x"));
    assertTrue(p.contains("lost on a restart"));
  }
}
