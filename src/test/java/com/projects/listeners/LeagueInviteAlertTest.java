package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageActivity;
import net.dv8tion.jda.api.entities.User;
import org.junit.jupiter.api.Test;

class LeagueInviteAlertTest {

  private static Message withActivity(final MessageActivity.Application app) {
    final Message msg = mock(Message.class);
    final MessageActivity act = mock(MessageActivity.class);
    when(act.getApplication()).thenReturn(app);
    when(msg.getActivity()).thenReturn(act);
    return msg;
  }

  private static MessageActivity.Application app(final long id, final String name) {
    final MessageActivity.Application a = mock(MessageActivity.Application.class);
    when(a.getIdLong()).thenReturn(id);
    when(a.getName()).thenReturn(name);
    return a;
  }

  @Test
  void plainMessageIsNotInvite() {
    assertFalse(LeagueInviteAlert.isLeagueInvite(mock(Message.class), null));
  }

  @Test
  void leagueAppById() {
    assertTrue(LeagueInviteAlert.isLeagueInvite(
        withActivity(app(LeagueInviteAlert.LEAGUE_APP_ID, "x")), null));
  }

  @Test
  void leagueAppByName() {
    assertTrue(LeagueInviteAlert.isLeagueInvite(withActivity(app(1L, "League of Legends")), null));
  }

  @Test
  void otherGameInviteIgnored() {
    assertFalse(LeagueInviteAlert.isLeagueInvite(withActivity(app(2L, "Overwatch 2")), null));
  }

  @Test
  void noAppFallsBackToPosterPresence() {
    final Member m = mock(Member.class);
    final Activity a = mock(Activity.class);
    when(a.getName()).thenReturn("League of Legends");
    when(m.getActivities()).thenReturn(List.of(a));
    assertTrue(LeagueInviteAlert.isLeagueInvite(withActivity(null), m));
    when(m.getActivities()).thenReturn(List.of());
    assertFalse(LeagueInviteAlert.isLeagueInvite(withActivity(null), m));
  }

  @Test
  void alertTextHasLink() {
    assertTrue(LeagueInviteAlert.alertText("member4", "https://discord.com/channels/1/2/3")
        .contains("https://discord.com/channels/1/2/3"));
  }

  @Test
  void riftModesMatch() {
    assertTrue(LeagueInviteAlert.isRiftMode("summoner's rift (ranked) in lobby"));
    assertTrue(LeagueInviteAlert.isRiftMode("ranked solo/duo in queue"));
    assertTrue(LeagueInviteAlert.isRiftMode("swiftplay in lobby"));
    assertTrue(LeagueInviteAlert.isRiftMode("arurf"));
  }

  @Test
  void nonRiftModesSkip() {
    assertFalse(LeagueInviteAlert.isRiftMode("aram in lobby"));
    assertFalse(LeagueInviteAlert.isRiftMode("arena in queue"));
    assertFalse(LeagueInviteAlert.isRiftMode("tft ranked"));
    assertFalse(LeagueInviteAlert.isRiftMode(""));
  }

  @Test
  void recipientsSplitByMode() {
    final String sto = LeagueInviteAlert.ALERT_USER_ID;
    final String tear = LeagueInviteAlert.RIFT_ALERT_USER_ID;
    assertEquals(List.of(sto, tear), LeagueInviteAlert.recipients("1", "summoner's rift (normal)"));
    assertEquals(List.of(sto), LeagueInviteAlert.recipients("1", "aram"));
    assertEquals(List.of(tear), LeagueInviteAlert.recipients(sto, "ranked flex"));
    assertEquals(List.of(sto), LeagueInviteAlert.recipients(tear, "ranked flex"));
  }

  @Test
  void eachRecipientGetsOneDm() {
    final Message msg = withActivity(app(LeagueInviteAlert.LEAGUE_APP_ID, "x"));
    final User poster = mock(User.class);
    when(poster.getId()).thenReturn("1");
    when(poster.getName()).thenReturn("member4");
    when(msg.getAuthor()).thenReturn(poster);
    when(msg.getJumpUrl()).thenReturn("https://discord.com/channels/1/2/3");
    final JDA jda = mock(JDA.class, RETURNS_DEEP_STUBS);
    when(msg.getJDA()).thenReturn(jda);
    LeagueInviteAlert.check(msg, null);
    verify(jda, times(1)).retrieveUserById(LeagueInviteAlert.ALERT_USER_ID);
  }
}
