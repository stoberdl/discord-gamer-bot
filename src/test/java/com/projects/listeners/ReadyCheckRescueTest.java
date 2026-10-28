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
