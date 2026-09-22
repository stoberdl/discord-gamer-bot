package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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
}
