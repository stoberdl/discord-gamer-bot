package com.projects.ai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Maps a Discord message R has sent to the claude CLI session id that produced it, so that when a
 * user replies to one of R's messages the chat can resume that same session ({@code --resume}) and
 * keep the whole reply chain as one agent context. Bounded LRU; in-memory only (a reply after a bot
 * restart simply starts a fresh session, which is fine).
 */
public final class ChatSessionStore {
  private static final int MAX_ENTRIES = 500;

  private static final Map<String, String> MSG_TO_SESSION = Collections.synchronizedMap(
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, String> eldest) {
          return size() > MAX_ENTRIES;
        }
      });

  private ChatSessionStore() {}

  /** Records that {@code messageId} (a message R sent) belongs to claude session {@code sessionId}. */
  public static void put(final String messageId, final String sessionId) {
    if (messageId != null && sessionId != null && !sessionId.isEmpty()) {
      MSG_TO_SESSION.put(messageId, sessionId);
    }
  }

  /** Returns the claude session id for a message R sent, or null if unknown. */
  public static String get(final String messageId) {
    return messageId == null ? null : MSG_TO_SESSION.get(messageId);
  }

  // --- pending asks -------------------------------------------------------
  // When R asks a user a question, their NEXT message in that channel counts as the answer —
  // no reply/@ needed (users won't remember to hit reply). Expires after 5 minutes.

  private static final long PENDING_ASK_TTL_MS = 5 * 60 * 1000L;

  private record PendingAsk(String sessionId, long createdAt) {}

  private static final Map<String, PendingAsk> PENDING_ASKS = new java.util.concurrent.ConcurrentHashMap<>();

  private static String askKey(final String channelId, final String userId) {
    return channelId + ":" + userId;
  }

  /** Records that R just asked {@code userId} a question in {@code channelId} on this session. */
  public static void putPendingAsk(final String channelId, final String userId, final String sessionId) {
    if (channelId != null && userId != null && sessionId != null && !sessionId.isEmpty()) {
      PENDING_ASKS.put(askKey(channelId, userId), new PendingAsk(sessionId, System.currentTimeMillis()));
    }
  }

  /** True if this user has a live (unexpired) question waiting in this channel. */
  public static boolean hasPendingAsk(final String channelId, final String userId) {
    final PendingAsk ask = PENDING_ASKS.get(askKey(channelId, userId));
    if (ask == null) {
      return false;
    }
    if (System.currentTimeMillis() - ask.createdAt() > PENDING_ASK_TTL_MS) {
      PENDING_ASKS.remove(askKey(channelId, userId));
      return false;
    }
    return true;
  }

  /** Returns and clears the pending question's session id, or null if none/expired. */
  public static String takePendingAsk(final String channelId, final String userId) {
    final PendingAsk ask = PENDING_ASKS.remove(askKey(channelId, userId));
    if (ask == null || System.currentTimeMillis() - ask.createdAt() > PENDING_ASK_TTL_MS) {
      return null;
    }
    return ask.sessionId();
  }

  // --- channel sessions -----------------------------------------------------
  // The most recent chat session per channel. An `r <text>` or @ message resumes it if it's
  // fresh (any user can pick up any session); older than the TTL starts a new session.
  // Replies bypass this entirely (message-id mapping above, no time limit).

  private static final long CHANNEL_SESSION_TTL_MS = 30 * 60 * 1000L;

  private record ChannelSession(String sessionId, long at) {}

  private static final Map<String, ChannelSession> CHANNEL_SESSIONS =
      new java.util.concurrent.ConcurrentHashMap<>();

  /** Records that the latest chat turn in this channel belongs to this claude session. */
  public static void putChannelSession(final String channelId, final String sessionId) {
    if (channelId != null && sessionId != null && !sessionId.isEmpty()) {
      CHANNEL_SESSIONS.put(channelId, new ChannelSession(sessionId, System.currentTimeMillis()));
    }
  }

  
  public static String getRecentChannelSession(final String channelId) {
    final ChannelSession cs = channelId == null ? null : CHANNEL_SESSIONS.get(channelId);
    if (cs == null) {
      return null;
    }
    if (System.currentTimeMillis() - cs.at() > CHANNEL_SESSION_TTL_MS) {
      CHANNEL_SESSIONS.remove(channelId);
      return null;
    }
    return cs.sessionId();
  }
}
