package com.projects.gameserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import java.util.List;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;

class GameServerStatusTest {

  private static void str(final ByteArrayOutputStream o, final String s) {
    o.writeBytes(s.getBytes(StandardCharsets.UTF_8));
    o.write(0);
  }

  /** The exact shape the live Enshrouded server returned: 0/16 players, version 0.0.15.0. */
  private static byte[] enshroudedPacket() {
    final ByteArrayOutputStream o = new ByteArrayOutputStream();
    o.writeBytes(new byte[] {-1, -1, -1, -1, 0x49, 0x11});
    str(o, "Enshrouded Server");
    str(o, "");
    str(o, "Enshrouded");
    str(o, "Enshrouded");
    o.writeBytes(new byte[] {0, 0, 3, 16, 0, 'd', 'w', 1, 0});
    str(o, "203.0.113.10");
    return o.toByteArray();
  }

  private static String values(final MessageEmbed e) {
    return e.getFields().stream().map(f -> f.getName() + " " + f.getValue()).reduce("", String::concat);
  }

  @Test
  void parsesEnshroudedInfo() {
    final A2sQuery.Info info = A2sQuery.parseInfo(enshroudedPacket()).orElseThrow();
    assertEquals("Enshrouded Server", info.name());
    assertEquals(3, info.players());
    assertEquals(16, info.maxPlayers());
    assertEquals("203.0.113.10", info.version());
    assertTrue(info.passwordProtected());
  }

  @Test
  void challengeAndTruncatedPacketsAreEmpty() {
    assertTrue(A2sQuery.parseInfo(new byte[] {-1, -1, -1, -1, 0x41, 1, 2, 3, 4}).isEmpty());
    assertTrue(A2sQuery.parseInfo(new byte[] {-1, -1, -1, -1, 0x49, 0x11, 'x'}).isEmpty());
    assertTrue(A2sQuery.parseInfo(null).isEmpty());
  }

  @Test
  void pingStatsTrackLossAndSpread() {
    final PingStats s = new PingStats(4);
    s.record(OptionalLong.of(100));
    s.record(OptionalLong.empty());
    s.record(OptionalLong.of(140));
    s.record(OptionalLong.of(120));
    assertEquals(120, s.average().getAsLong());
    assertEquals(100, s.min().getAsLong());
    assertEquals(140, s.max().getAsLong());
    assertEquals(25, s.lossPercent());
    s.record(OptionalLong.of(110)); // pushes the first sample out of the window
    assertEquals(4, s.count());
  }

  @Test
  void embedShowsPingAndPlayersWhenUp() {
    final PingStats s = new PingStats(10);
    s.record(OptionalLong.of(99));
    final A2sQuery.Info info = new A2sQuery.Info("E", "Enshrouded", 2, 16, "203.0.113.10", false);
    final MessageEmbed e =
        EnshroudedStatusMonitor.buildEmbed(
            "h", 1, Optional.of(new A2sQuery.Result(info, 99)), s, Instant.now(), Instant.now());
    final String all = values(e);
    assertTrue(all.contains("2/16"));
    assertTrue(all.contains("99 ms"));
    assertTrue(all.contains("Up since"));
  }

  @Test
  void embedShowsDownWithNoReply() {
    final MessageEmbed e =
        EnshroudedStatusMonitor.buildEmbed(
            "h", 1, Optional.empty(), new PingStats(10), Instant.now(), Instant.now());
    assertTrue(values(e).contains("No answer"));
  }

  @Test
  void pepitoIsOnlyTheAnchor() {
    assertEquals("918290851430400019", EnshroudedStatusMonitor.PEPITO_CHANNEL_ID);
    assertEquals("enshrouded", EnshroudedStatusMonitor.CHANNEL_NAME);
  }

  @Test
  void findsTheEnshroudedChannelNotPepito() {
    final JDA jda = Mockito.mock(JDA.class);
    final TextChannel ens = Mockito.mock(TextChannel.class);
    final TextChannel other = Mockito.mock(TextChannel.class);
    Mockito.when(ens.getName()).thenReturn("enshrouded");
    Mockito.when(other.getName()).thenReturn("main");
    Mockito.when(jda.getTextChannels()).thenReturn(List.of(other, ens));
    assertEquals(ens, EnshroudedStatusMonitor.findChannel(jda));
  }

  @Test
  void embedShowsThePassword() {
    final A2sQuery.Info info = new A2sQuery.Info("n", "g", 0, 16, "1.0", true);
    final MessageEmbed e =
        EnshroudedStatusMonitor.buildEmbed(
            "h", 1, Optional.of(new A2sQuery.Result(info, 5)), new PingStats(10),
            Instant.now(), Instant.now());
    assertTrue(values(e).contains("member9"));
  }

  @Test
  void slashReplyPointsAtPinnedPostWithPassword() {
    final String withLink = EnshroudedStatusMonitor.slashReplyText("<#1>", "https://discord.com/channels/9/1/2");
    assertTrue(withLink.contains("<#1>"));
    assertTrue(withLink.contains("[jump](https://discord.com/channels/9/1/2)"));
    assertTrue(withLink.contains("`member9`"));
    final String bare = EnshroudedStatusMonitor.slashReplyText("#enshrouded", null);
    assertTrue(bare.contains("#enshrouded"));
    assertTrue(!bare.contains("jump"));
  }
}
