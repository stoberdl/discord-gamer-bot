package com.projects.coding;

import java.util.concurrent.ConcurrentHashMap;


public final class CodingSessionManager {

  private static final ConcurrentHashMap<String, CodingSession> BY_THREAD = new ConcurrentHashMap<>();

  private CodingSessionManager() {}

  public static void put(final CodingSession session) {
    BY_THREAD.put(session.threadId, session);
  }

  public static CodingSession get(final String threadId) {
    return BY_THREAD.get(threadId);
  }

  public static void remove(final String threadId) {
    BY_THREAD.remove(threadId);
  }
}
