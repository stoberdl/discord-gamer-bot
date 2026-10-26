package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.dv8tion.jda.api.entities.MessageReaction;
import net.dv8tion.jda.api.entities.emoji.EmojiUnion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;


class StarboardTest {
  @TempDir Path tmp;
  private Path original;

  @BeforeEach
  void setUp() {
    original = Starboard.storePath;
    Starboard.storePath = tmp.resolve("starboard.json");
    Starboard.resetForTest();
  }

  @AfterEach
  void tearDown() {
    Starboard.storePath = original;
    Starboard.resetForTest();
  }

  private static MessageReaction reaction(final String name, final int count) {
    final MessageReaction r = mock(MessageReaction.class);
    final EmojiUnion e = mock(EmojiUnion.class);
    when(e.getName()).thenReturn(name);
    when(r.getEmoji()).thenReturn(e);
    when(r.getCount()).thenReturn(count);
    return r;
  }

  @Test
  void countsOnlyStars() {
    assertEquals(2, Starboard.starCount(List.of(reaction("⭐", 2), reaction("❌", 5))));
    assertEquals(0, Starboard.starCount(List.of(reaction("🌟", 3))));
    assertEquals(0, Starboard.starCount(null));
  }

  @Test
  void thresholdIsTwo() {
    assertEquals(2, Starboard.THRESHOLD);
    assertTrue(Starboard.isStar("⭐"));
    assertFalse(Starboard.isStar("🔄"));
  }

  @Test
  void claimOnlyOnceAndPersists() throws Exception {
    assertTrue(Starboard.claim("123"));
    assertFalse(Starboard.claim("123"));
    assertTrue(Files.readString(Starboard.storePath).contains("123"));
    Starboard.resetForTest();
    assertFalse(Starboard.claim("123"), "reloaded from disk");
  }

  
  @Test
  void forwardedIdsSurviveReloadInOrder() {
    Starboard.claim("111");
    Starboard.claim("222");
    Starboard.resetForTest();
    assertEquals(java.util.List.of("111", "222"), Starboard.forwardedIds());
  }
  
  @Test
  void parsesOldHeaderJumpLink() {
    final String[] ids = Starboard.parseOldHeader(
        "\u2b50 **3** - Player4 in <#42> - https://discord.com/channels/1/42/7");
    assertEquals("42", ids[0]);
    assertEquals("7", ids[1]);
    org.junit.jupiter.api.Assertions.assertNull(Starboard.parseOldHeader("hello"));
    org.junit.jupiter.api.Assertions.assertNull(Starboard.parseOldHeader("\u2b50 no link"));
  }

  
  @Test
  void cardUsesUsernameAvatarAndNoPing() {
    final net.dv8tion.jda.api.entities.Message m =
        mock(net.dv8tion.jda.api.entities.Message.class);
    final net.dv8tion.jda.api.entities.User u = mock(net.dv8tion.jda.api.entities.User.class);
    final net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion ch =
        mock(net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion.class);
    when(u.getName()).thenReturn("member3");
    when(u.getEffectiveName()).thenReturn("Player4");
    when(u.getEffectiveAvatarUrl()).thenReturn("https://cdn.discordapp.com/avatars/1/a.png");
    when(m.getAuthor()).thenReturn(u);
    when(m.getChannel()).thenReturn(ch);
    when(ch.getId()).thenReturn("42");
    when(m.getJumpUrl()).thenReturn("https://discord.com/channels/1/42/7");
    when(m.getContentRaw()).thenReturn("huge play");
    when(m.getTimeCreated()).thenReturn(java.time.OffsetDateTime.now());
    when(m.getAttachments()).thenReturn(List.of());
    when(m.getEmbeds()).thenReturn(List.of());
    final net.dv8tion.jda.api.entities.MessageEmbed e = Starboard.card(m, 3);
    assertEquals("member3", e.getAuthor().getName());
    assertEquals("https://cdn.discordapp.com/avatars/1/a.png", e.getAuthor().getIconUrl());
    assertEquals("huge play", e.getDescription());
    assertEquals(Starboard.EMBED_COLOR, e.getColorRaw());
    assertTrue(e.getFooter().getText().contains("3"));
    assertTrue(e.getFields().get(0).getValue().contains("<#42>"));
    assertFalse(e.toData().toString().contains("<@"));

    final net.dv8tion.jda.api.entities.Message post =
        mock(net.dv8tion.jda.api.entities.Message.class);
    when(post.getContentRaw()).thenReturn("");
    when(post.getEmbeds()).thenReturn(List.of(e));
    final String[] ids = Starboard.boardTarget(post);
    assertEquals("42", ids[0]);
    assertEquals("7", ids[1]);
    org.junit.jupiter.api.Assertions.assertNull(Starboard.parseJump("no link here"));
  }

  @Test
  void readsStarCountBackOffCard() {
    final net.dv8tion.jda.api.entities.MessageEmbed e = new net.dv8tion.jda.api.EmbedBuilder()
        .setDescription("x").setFooter(Starboard.STAR + " 5 stars").build();
    assertEquals(5, Starboard.cardStars(e));
    assertEquals(-1, Starboard.cardStars(
        new net.dv8tion.jda.api.EmbedBuilder().setDescription("x").build()));
    assertFalse(Starboard.isForwarded("99"));
    Starboard.claim("99");
    assertTrue(Starboard.isForwarded("99"));
  }
}
