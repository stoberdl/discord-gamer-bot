package com.projects.quiz;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.UUID;


public final class QuizManager {

  private static final Cache<String, QuizSet> QUIZZES = Caffeine.newBuilder()
      .expireAfterAccess(Duration.ofHours(2))
      .maximumSize(200)
      .build();

  private static final Cache<String, QuizSession> SESSIONS = Caffeine.newBuilder()
      .expireAfterAccess(Duration.ofHours(2))
      .maximumSize(2000)
      .build();

  private QuizManager() {}

  
  public static String register(final QuizSet set) {
    final String quizId = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    QUIZZES.put(quizId, set);
    return quizId;
  }

  public static QuizSet get(final String quizId) {
    return QUIZZES.getIfPresent(quizId);
  }

  
  public static QuizSet updateCertNoun(final String quizId, final String certNoun) {
    final QuizSet set = QUIZZES.getIfPresent(quizId);
    if (set == null) {
      return null;
    }
    final QuizSet updated = set.withCertNoun(certNoun);
    QUIZZES.put(quizId, updated);
    return updated;
  }

  
  public static QuizSession startSession(final String quizId, final String userId) {
    final QuizSet set = QUIZZES.getIfPresent(quizId);
    if (set == null) {
      return null;
    }
    final QuizSession session = new QuizSession(set);
    SESSIONS.put(key(quizId, userId), session);
    return session;
  }

  public static QuizSession session(final String quizId, final String userId) {
    return SESSIONS.getIfPresent(key(quizId, userId));
  }

  public static void endSession(final String quizId, final String userId) {
    SESSIONS.invalidate(key(quizId, userId));
  }

  private static String key(final String quizId, final String userId) {
    return quizId + ":" + userId;
  }
}
