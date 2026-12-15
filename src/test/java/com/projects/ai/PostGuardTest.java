package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.PrivateChannel;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import org.junit.jupiter.api.Test;

class PostGuardTest {

  private static Guild guild(final String id) {
    final Guild g = mock(Guild.class);
    when(g.getId()).thenReturn(id);
    return g;
  }

  private static TextChannel text(final String id, final Guild g) {
    final TextChannel c = mock(TextChannel.class);
    when(c.getId()).thenReturn(id);
    when(c.getGuild()).thenReturn(g);
    when(c.getName()).thenReturn("other");
    return c;
  }

  private static Member member(final Guild g, final boolean canPost) {
    final Member m = mock(Member.class);
    when(m.getGuild()).thenReturn(g);
    when(m.getEffectiveName()).thenReturn("tester");
    when(m.hasPermission(any(GuildChannel.class), any(Permission[].class))).thenReturn(canPost);
    return m;
  }

  @Test
  void sameChannelAlwaysAllowedEvenWithoutMember() {
    final Guild g = guild("g");
    assertNull(PostGuard.sendDenied(text("c1", g), "c1", null, false));
  }

  @Test
  void otherChannelNeedsAMember() {
    final Guild g = guild("g");
    assertNotNull(PostGuard.sendDenied(text("c2", g), "c1", null, false));
  }

  @Test
  void otherChannelFollowsRequesterPermissions() {
    final Guild g = guild("g");
    assertNull(PostGuard.sendDenied(text("c2", g), "c1", member(g, true), false));
    assertNotNull(PostGuard.sendDenied(text("c2", g), "c1", member(g, false), false));
  }

  @Test
  void threadsUseTheThreadSendPermission() {
    final Guild g = guild("g");
    final ThreadChannel t = mock(ThreadChannel.class);
    when(t.getId()).thenReturn("t1");
    when(t.getGuild()).thenReturn(g);
    final Member m = mock(Member.class);
    when(m.getGuild()).thenReturn(g);
    when(m.hasPermission(t, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND_IN_THREADS))
        .thenReturn(true);
    when(t.isPublic()).thenReturn(true);
    assertNull(PostGuard.sendDenied(t, "c1", m, false));
    when(t.isPublic()).thenReturn(false);
    assertNotNull(PostGuard.sendDenied(t, "c1", m, false));
    assertNull(PostGuard.sendDenied(t, "t1", m, false));
  }

  @Test
  void otherServerAndDmsAreRefusedForNonOwners() {
    final Member m = member(guild("g"), true);
    assertNotNull(PostGuard.sendDenied(text("c9", guild("other")), "c1", m, false));
    final PrivateChannel dm = mock(PrivateChannel.class);
    when(dm.getId()).thenReturn("dm");
    assertNotNull(PostGuard.sendDenied(dm, "c1", m, false));
  }

  @Test
  void ownerMayPostAnywhere() {
    assertNull(PostGuard.sendDenied(text("c9", guild("other")), "c1", null, true));
  }

  @Test
  void missingChannelIsRefused() {
    assertNotNull(PostGuard.sendDenied(null, "c1", null, true));
  }

  @Test
  void editDeleteOnlyMessagesPostedForTheRequester() {
    PostGuard.record("m1", "alice");
    assertNull(PostGuard.changeDenied("m1", "alice", false));
    assertNotNull(PostGuard.changeDenied("m1", "bob", false));
    assertNotNull(PostGuard.changeDenied("unknown", "alice", false));
    assertNotNull(PostGuard.changeDenied("m1", null, false));
    assertNull(PostGuard.changeDenied("unknown", null, true));
  }

  @Test
  void openBridgeActionsAreOnlyThePostActions() {
    assertEquals(java.util.Set.of("send_to_channel", "react", "edit_message", "delete_message"),
        DiscordBridge.OPEN_ACTIONS);
  }

  @Test
  void doneMarkerAndEmptyReplies() {
    assertEquals("", ClaudeCliRunner.finalText("%%DONE%%", 2));
    assertEquals("", ClaudeCliRunner.finalText("  ", 1));
    assertEquals("No response.", ClaudeCliRunner.finalText("", 0));
    // %%DONE%% with nothing posted = the user asked for silence: no "No response." message.
    assertEquals("", ClaudeCliRunner.finalText("%%DONE%%", 0));
    assertEquals("hi", ClaudeCliRunner.finalText("hi\n%%DONE%%", 1));
    assertEquals("hi", ClaudeCliRunner.finalText("hi", 0));
    // A CMD glued to the marker (sharing its %%) keeps its closing %%.
    assertEquals("x %%CMD{\"a\":1}%%", ClaudeCliRunner.finalText("x %%CMD{\"a\":1}%%DONE%%", 1));
    // No CMD: a JSON code block ending in } just loses the marker, no stray %%.
    assertEquals("```{\"a\":1}", ClaudeCliRunner.finalText("```{\"a\":1}%%DONE%%", 1));
    // A CMD right before the marker keeps its closing %%.
    assertEquals("ok %%CMD{\"action\":\"x\"}%%",
        ClaudeCliRunner.finalText("ok %%CMD{\"action\":\"x\"}%%%%DONE%%", 1));
  }

  @Test
  void postedOnlyTurns() {
    assertEquals(true, new ClaudeCliRunner.ChatTurn("s", "", java.util.List.of("1")).postedOnly());
    assertEquals(false, new ClaudeCliRunner.ChatTurn("s", "x", java.util.List.of("1")).postedOnly());
    assertEquals(false, new ClaudeCliRunner.ChatTurn("s", "").postedOnly());
  }

  @Test
  void defaultMentionsNeverPingEveryoneOrHere() {
    final var d = PostGuard.DEFAULT_MENTIONS;
    org.junit.jupiter.api.Assertions.assertFalse(
        d.contains(net.dv8tion.jda.api.entities.Message.MentionType.EVERYONE));
    org.junit.jupiter.api.Assertions.assertFalse(
        d.contains(net.dv8tion.jda.api.entities.Message.MentionType.HERE));
    org.junit.jupiter.api.Assertions.assertTrue(
        d.contains(net.dv8tion.jda.api.entities.Message.MentionType.USER));
    org.junit.jupiter.api.Assertions.assertTrue(
        d.contains(net.dv8tion.jda.api.entities.Message.MentionType.ROLE));
  }
}
