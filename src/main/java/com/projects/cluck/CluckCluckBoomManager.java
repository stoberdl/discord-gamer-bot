package com.projects.cluck;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;


public final class CluckCluckBoomManager {
  private static final Cache<String, CluckCluckBoomGame> GAMES = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofHours(1))
      .maximumSize(500)
      .build();

  private CluckCluckBoomManager() {}

  public static CluckCluckBoomGame startGame(final String playerId) {
    final CluckCluckBoomGame game = new CluckCluckBoomGame(playerId);
    GAMES.put(game.getGameId(), game);
    return game;
  }

  public static CluckCluckBoomGame getGame(final String gameId) {
    return GAMES.getIfPresent(gameId);
  }

  public static void removeGame(final String gameId) {
    GAMES.invalidate(gameId);
  }
}
