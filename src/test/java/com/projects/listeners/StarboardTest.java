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
}
