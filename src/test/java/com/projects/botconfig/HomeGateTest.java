package com.projects.botconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Set;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.SelfUser;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.guild.GuildJoinEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.requests.RestAction;
import org.junit.jupiter.api.Test;

class HomeGateTest {
  private final HomeGate gate = new HomeGate("1, 2");
  private final JDA jda = mock(JDA.class);

  private Guild guild(final String id) {
    final Guild g = mock(Guild.class);
    when(g.getId()).thenReturn(id);
    return g;
  }

  private User user(final String id, final boolean member) {
    final User u = mock(User.class);
    when(u.getId()).thenReturn(id);
    final Guild home = guild("1");
    if (member) {
      when(home.getMemberById(id)).thenReturn(mock(Member.class));
    }
    when(jda.getGuildById("1")).thenReturn(home);
    when(jda.getSelfUser()).thenReturn(mock(SelfUser.class));
    return u;
  }

  private boolean message(final String guildId, final boolean member) {
    final MessageReceivedEvent e = mock(MessageReceivedEvent.class);
    final User u = user("9", member);
    final Guild g = guildId == null ? null : guild(guildId);
    when(e.getJDA()).thenReturn(jda);
    when(e.getAuthor()).thenReturn(u);
    when(e.isFromGuild()).thenReturn(g != null);
    when(e.getGuild()).thenReturn(g);
    return gate.passes(e);
  }

  private boolean slash(final String guildId, final boolean member) {
    final SlashCommandInteractionEvent e = mock(SlashCommandInteractionEvent.class);
    final User u = user("9", member);
    final Guild g = guildId == null ? null : guild(guildId);
    when(e.getJDA()).thenReturn(jda);
    when(e.getUser()).thenReturn(u);
    when(e.getGuild()).thenReturn(g);
    return gate.passes(e);
  }

  @Test
  void messagesOnlyFromHomeServersAndMembersDms() {
    assertTrue(message("1", false));
    assertFalse(message("666", true));
    assertFalse(message("666", false));
    assertTrue(message(null, true));
    assertFalse(message(null, false));
  }

  @Test
  void membersKeepSlashCommandsElsewhereStrangersGetNothing() {
    assertTrue(slash("2", false));
    assertTrue(slash("666", true));
    assertTrue(slash(null, true));
    assertFalse(slash("666", false));
    assertFalse(slash(null, false));
  }

  @Test
  @SuppressWarnings("unchecked")
  void leavesAForeignServer() {
    final Guild g = guild("666");
    final RestAction<Void> leave = mock(RestAction.class);
    when(g.leave()).thenReturn(leave);
    final GuildJoinEvent e = mock(GuildJoinEvent.class);
    when(e.getGuild()).thenReturn(g);
    assertFalse(gate.passes(e));
    verify(g).leave();
  }

  @Test
  void unsetMeansOpenAndIdsAreTrimmed() {
    assertTrue(HomeGate.allowed(Set.of(), "666", false, false));
    assertEquals(Set.of("1", "2"), HomeGate.parse(" 1 ,2,"));
  }
}
