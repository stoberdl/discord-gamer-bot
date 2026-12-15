package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.ai.ChatSessionStore;
import org.junit.jupiter.api.Test;


class SlashTannerResumeTest {

  @Test
  void resumesTheChannelsRecentSession() {
    final String channelId = "slash-chan-" + System.nanoTime();
    ChatSessionStore.putChannelSession(channelId, "sess-slash-1");
    assertEquals("sess-slash-1", CommandListener.slashResumeSession(channelId));
  }

  @Test
  void secondSlashTurnPicksUpTheFirstTurnsSession() {
    final String channelId = "slash-chan-" + System.nanoTime();
    assertNull(CommandListener.slashResumeSession(channelId));
    ChatSessionStore.putChannelSession(channelId, "sess-first");
    assertEquals("sess-first", CommandListener.slashResumeSession(channelId));
  }

  @Test
  void unknownChannelStartsFresh() {
    assertNull(CommandListener.slashResumeSession("never-used-" + System.nanoTime()));
  }

  @Test
  void interactionAgeComesFromTheSnowflake() {
    final long created = 1_800_000_000_000L;
    final long snowflake = (created - 1420070400000L) << 22;
    assertEquals(4200, CommandListener.interactionAgeMs(snowflake, created + 4200));
  }

  @Test
  void failedAckIsDetectedSoTheAnswerFallsBackToDm() {
    assertTrue(CommandListener.ackFailed(java.util.concurrent.CompletableFuture.failedFuture(
        new IllegalStateException("10062: Unknown interaction"))));
    assertFalse(CommandListener.ackFailed(
        java.util.concurrent.CompletableFuture.completedFuture("ok")));
  }

  @Test
  void answerStartsWithWhoAskedWhatThenABlankLine() {
    assertEquals("**owner** asked: best burger?\n\n",
        CommandListener.askedHeader("owner", "  best burger?  "));
  }

  @Test
  void slashTurnsCarryABrevityHint() {
    assertTrue(CommandListener.SLASH_BREVITY_HINT.contains("/member9"));
    assertTrue(CommandListener.SLASH_BREVITY_HINT.contains("ONLY the direct answer"));
  }

  @Test
  void askedHeaderFlattensNewlinesAndCapsLength() {
    assertEquals("**t** asked: a b\n\n", CommandListener.askedHeader("t", "a\n  b"));
    final String header = CommandListener.askedHeader("t", "x".repeat(500));
    assertTrue(header.endsWith("…\n\n"));
    assertEquals("**t** asked: ".length() + CommandListener.ASKED_HEADER_MAX + 3, header.length());
  }

  @Test
  void slashAnswersNeverPingEveryoneOrRoles() {
    // The "asked:" header echoes the raw question, so @everyone in it must stay inert.
    assertFalse(CommandListener.SLASH_MENTIONS.contains(
        net.dv8tion.jda.api.entities.Message.MentionType.EVERYONE));
    assertFalse(CommandListener.SLASH_MENTIONS.contains(
        net.dv8tion.jda.api.entities.Message.MentionType.HERE));
    assertFalse(CommandListener.SLASH_MENTIONS.contains(
        net.dv8tion.jda.api.entities.Message.MentionType.ROLE));
    assertTrue(CommandListener.SLASH_MENTIONS.contains(
        net.dv8tion.jda.api.entities.Message.MentionType.USER));
  }

  @Test
  void everyTannerReplySendCarriesTheMentionGuard() throws Exception {
    final String src = java.nio.file.Files.readString(java.nio.file.Path.of(
        "src/main/java/com/projects/listeners/CommandListener.java"));
    for (final String send : new String[] {
        "sendMessage(gifUrl)", "sendMessageEmbeds(result.embeds())",
        "sendMessage(\"rahtid - something broke: \" + e.getMessage())"}) {
      final int at = src.indexOf(send);
      assertTrue(at > 0, send);
      final String tail = src.substring(at, src.indexOf(".queue(", at));
      assertTrue(tail.contains("setAllowedMentions(SLASH_MENTIONS)"), send);
    }
  }
}
