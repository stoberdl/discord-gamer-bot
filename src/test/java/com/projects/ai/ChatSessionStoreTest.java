package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;


class ChatSessionStoreTest {

  @Test
  void freshChannelSessionResumes() {
    final String channelId = "chan-" + System.nanoTime();
    ChatSessionStore.putChannelSession(channelId, "sess-abc");
    // A follow-up message right after a slash command picks up the same session.
    assertEquals("sess-abc", ChatSessionStore.getRecentChannelSession(channelId));
  }

  @Test
  void unknownChannelHasNoSession() {
    assertNull(ChatSessionStore.getRecentChannelSession("never-used-" + System.nanoTime()));
  }

  @Test
  void nullAndBlankInputsAreIgnored() {
    ChatSessionStore.putChannelSession(null, "sess");
    ChatSessionStore.putChannelSession("chan-x", null);
    ChatSessionStore.putChannelSession("chan-x", "");
    assertNull(ChatSessionStore.getRecentChannelSession("chan-x"));
    assertNull(ChatSessionStore.getRecentChannelSession(null));
  }

  @Test
  void latestChannelSessionWins() {
    final String channelId = "chan-" + System.nanoTime();
    ChatSessionStore.putChannelSession(channelId, "sess-1");
    ChatSessionStore.putChannelSession(channelId, "sess-2");
    assertEquals("sess-2", ChatSessionStore.getRecentChannelSession(channelId));
  }

  @Test
  void pendingAskIsTakenOnce() {
    final String channelId = "chan-" + System.nanoTime();
    final String userId = "user-1";
    ChatSessionStore.putPendingAsk(channelId, userId, "sess-ask");
    assertTrue(ChatSessionStore.hasPendingAsk(channelId, userId));
    assertEquals("sess-ask", ChatSessionStore.takePendingAsk(channelId, userId));
    // Consumed — a second take returns nothing and can't hijack a later message.
    assertFalse(ChatSessionStore.hasPendingAsk(channelId, userId));
    assertNull(ChatSessionStore.takePendingAsk(channelId, userId));
  }

  @Test
  void replyMessageMapsToSession() {
    ChatSessionStore.put("msg-42", "sess-reply");
    assertEquals("sess-reply", ChatSessionStore.get("msg-42"));
    assertNull(ChatSessionStore.get("no-such-msg"));
  }
}
