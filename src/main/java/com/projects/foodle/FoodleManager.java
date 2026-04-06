package com.projects.foodle;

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


public final class FoodleManager {
  private static final Logger logger = LoggerFactory.getLogger(FoodleManager.class);
  private static final Path STATS_FILE = Path.of("data", "foodle_stats.json");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final Type STATS_MAP_TYPE = new TypeToken<ConcurrentHashMap<String, FoodleStats>>() {}.getType();

  private static final Cache<String, FoodleGame> ACTIVE_GAMES = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofHours(24))
      .maximumSize(1000)
      .build();

  private static final ConcurrentHashMap<String, FoodleStats> STATS = new ConcurrentHashMap<>();

  static {
    loadStats();
  }

  private FoodleManager() {}

  
  public static FoodleGame getOrCreateGame(final String playerId) {
    return ACTIVE_GAMES.get(playerId, id -> {
      final String answer = FoodleEngine.getDailyWord();
      final int puzzleNum = FoodleEngine.getPuzzleNumber();
      return new FoodleGame(id, answer, puzzleNum);
    });
  }

  
  public static FoodleGame getGame(final String playerId) {
    return ACTIVE_GAMES.getIfPresent(playerId);
  }

  
  public static GuessResult submitGuess(final String playerId, final String word) {
    final FoodleGame game = getOrCreateGame(playerId);

    if (game.isFinished()) {
      return new GuessResult(game, GuessResult.Status.ALREADY_FINISHED);
    }

    if (word.length() != FoodleEngine.WORD_LENGTH) {
      return new GuessResult(game, GuessResult.Status.WRONG_LENGTH);
    }

    if (!FoodleWordList.isValidGuess(word)) {
      return new GuessResult(game, GuessResult.Status.INVALID_WORD);
    }

    if (game.alreadyGuessed(word)) {
      return new GuessResult(game, GuessResult.Status.DUPLICATE_GUESS);
    }

    game.guess(word);

    if (game.isFinished()) {
      recordCompletion(game);
    }

    return new GuessResult(game, GuessResult.Status.OK);
  }

  
  public static FoodleGame giveUp(final String playerId) {
    final FoodleGame game = getOrCreateGame(playerId);
    if (!game.isFinished()) {
      game.giveUp();
      recordCompletion(game);
    }
    return game;
  }

  public static FoodleStats getStats(final String playerId) {
    return STATS.computeIfAbsent(playerId, id -> new FoodleStats());
  }

  
  public static List<Map.Entry<String, FoodleStats>> getLeaderboard(final int limit) {
    return STATS.entrySet().stream()
        .filter(e -> e.getValue().getGamesPlayed() >= 3)
        .sorted(Comparator.<Map.Entry<String, FoodleStats>>comparingDouble(e -> e.getValue().getWinPercentage())
            .reversed()
            .thenComparing(e -> e.getValue().getMaxStreak(), Comparator.reverseOrder()))
        .limit(limit)
        .collect(Collectors.toList());
  }

  private static void recordCompletion(final FoodleGame game) {
    final FoodleStats stats = getStats(game.getPlayerId());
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
        final ConcurrentHashMap<String, FoodleStats> loaded = GSON.fromJson(json, STATS_MAP_TYPE);
        if (loaded != null) {
          STATS.putAll(loaded);
          logger.info("Loaded Foodle stats for {} players", STATS.size());
        }
      }
    } catch (final IOException e) {
      logger.error("Failed to load Foodle stats", e);
    }
  }

  private static synchronized void saveStats() {
    try {
      Files.createDirectories(STATS_FILE.getParent());
      Files.writeString(STATS_FILE, GSON.toJson(STATS));
    } catch (final IOException e) {
      logger.error("Failed to save Foodle stats", e);
    }
  }

  
  public static final class GuessResult {
    public enum Status { OK, WRONG_LENGTH, INVALID_WORD, DUPLICATE_GUESS, ALREADY_FINISHED }

    private final FoodleGame game;
    private final Status status;

    public GuessResult(final FoodleGame game, final Status status) {
      this.game = game;
      this.status = status;
    }

    public FoodleGame getGame() { return game; }
    public Status getStatus() { return status; }
    public boolean isOk() { return status == Status.OK; }
  }
}
