package com.projects.loldle;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LoldleManager {
  private static final Logger logger = LoggerFactory.getLogger(LoldleManager.class);
  private static final Path STATS_FILE = Path.of("data", "loldle_stats.json");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final Type STATS_MAP_TYPE =
      new TypeToken<ConcurrentHashMap<String, LoldleStats>>() {}.getType();

  private static final Cache<String, LoldleGame> ACTIVE_GAMES = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofHours(24))
      .maximumSize(1000)
      .build();

  private static final ConcurrentHashMap<String, LoldleStats> STATS = new ConcurrentHashMap<>();

  static {
    loadStats();
  }

  private LoldleManager() {}

  public static LoldleGame getOrCreateGame(final String playerId) {
    final LoldleGame existing = ACTIVE_GAMES.getIfPresent(playerId);
    if (existing != null && !existing.isFinished()) {
      return existing;
    }
    final LoldleChampion answer = LoldleEngine.getRandomChampion();
    final int gameNum = getStats(playerId).getGamesPlayed() + 1;
    final LoldleGame game = new LoldleGame(playerId, answer, gameNum);
    ACTIVE_GAMES.put(playerId, game);
    return game;
  }

  public static LoldleGame getGame(final String playerId) {
    return ACTIVE_GAMES.getIfPresent(playerId);
  }

  
  public static GuessStatus submitGuess(final String playerId, final String championName) {
    final LoldleGame game = getOrCreateGame(playerId);

    if (game.isFinished()) {
      return new GuessStatus(game, Status.ALREADY_FINISHED);
    }

    if (!LoldleChampionData.isValidChampion(championName)) {
      return new GuessStatus(game, Status.INVALID_CHAMPION);
    }

    if (game.alreadyGuessed(championName)) {
      return new GuessStatus(game, Status.DUPLICATE_GUESS);
    }

    final LoldleChampion champion = LoldleChampionData.findByName(championName);
    game.guess(champion);

    if (game.isFinished()) {
      recordCompletion(game);
    }

    return new GuessStatus(game, Status.OK);
  }

  public static LoldleGame giveUp(final String playerId) {
    final LoldleGame game = getOrCreateGame(playerId);
    if (!game.isFinished()) {
      game.giveUp();
      recordCompletion(game);
    }
    return game;
  }

  public static LoldleStats getStats(final String playerId) {
    return STATS.computeIfAbsent(playerId, id -> new LoldleStats());
  }

  public static List<Map.Entry<String, LoldleStats>> getLeaderboard(final int limit) {
    return STATS.entrySet().stream()
        .filter(e -> e.getValue().getGamesPlayed() >= 3)
        .sorted(Comparator.<Map.Entry<String, LoldleStats>>comparingDouble(
                e -> e.getValue().getWinPercentage())
            .reversed()
            .thenComparing(e -> e.getValue().getMaxStreak(), Comparator.reverseOrder()))
        .limit(limit)
        .collect(Collectors.toList());
  }

  private static void recordCompletion(final LoldleGame game) {
    final LoldleStats stats = getStats(game.getPlayerId());
    if (game.isWon()) {
      stats.recordWin(game.getAttemptCount());
    } else {
      stats.recordLoss();
    }
    saveStats();
  }

  private static void loadStats() {
    try {
      if (Files.exists(STATS_FILE)) {
        final String json = Files.readString(STATS_FILE);
        final ConcurrentHashMap<String, LoldleStats> loaded = GSON.fromJson(json, STATS_MAP_TYPE);
        if (loaded != null) {
          STATS.putAll(loaded);
          logger.info("Loaded Loldle stats for {} players", STATS.size());
        }
      }
    } catch (final IOException e) {
      logger.error("Failed to load Loldle stats", e);
    }
  }

  private static synchronized void saveStats() {
    try {
      Files.createDirectories(STATS_FILE.getParent());
      Files.writeString(STATS_FILE, GSON.toJson(STATS));
    } catch (final IOException e) {
      logger.error("Failed to save Loldle stats", e);
    }
  }

  public enum Status { OK, INVALID_CHAMPION, DUPLICATE_GUESS, ALREADY_FINISHED }

  public record GuessStatus(LoldleGame game, Status status) {
    public boolean isOk() { return status == Status.OK; }
  }
}
