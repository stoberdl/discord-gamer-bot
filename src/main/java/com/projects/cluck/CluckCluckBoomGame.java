package com.projects.cluck;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;


public final class CluckCluckBoomGame {
  public static final int GRID_SIZE = 5;
  public static final int NUM_CHICKENS = 5;

  public enum TileType { CHICKEN, BOMB }

  private final String gameId;
  private final String playerId;
  private final TileType[][] grid;
  private final boolean[][] revealed;
  private boolean gameOver;
  private boolean won;
  private int chickensFound;

  public CluckCluckBoomGame(final String playerId) {
    this.gameId = UUID.randomUUID().toString().substring(0, 8);
    this.playerId = playerId;
    this.grid = new TileType[GRID_SIZE][GRID_SIZE];
    this.revealed = new boolean[GRID_SIZE][GRID_SIZE];
    this.gameOver = false;
    this.won = false;
    this.chickensFound = 0;
    initGrid();
  }

  private void initGrid() {
    final List<TileType> tiles = new ArrayList<>();
    for (int i = 0; i < NUM_CHICKENS; i++) {
      tiles.add(TileType.CHICKEN);
    }
    for (int i = 0; i < GRID_SIZE * GRID_SIZE - NUM_CHICKENS; i++) {
      tiles.add(TileType.BOMB);
    }
    Collections.shuffle(tiles);
    int idx = 0;
    for (int r = 0; r < GRID_SIZE; r++) {
      for (int c = 0; c < GRID_SIZE; c++) {
        grid[r][c] = tiles.get(idx++);
      }
    }
  }

  
  public boolean reveal(final int row, final int col) {
    if (gameOver || revealed[row][col]) {
      return false;
    }
    revealed[row][col] = true;
    if (grid[row][col] == TileType.BOMB) {
      gameOver = true;
      revealAll();
      return false;
    }
    chickensFound++;
    if (chickensFound == NUM_CHICKENS) {
      gameOver = true;
      won = true;
      revealAll();
    }
    return true;
  }

  private void revealAll() {
    for (int r = 0; r < GRID_SIZE; r++) {
      for (int c = 0; c < GRID_SIZE; c++) {
        revealed[r][c] = true;
      }
    }
  }

  public TileType getTile(final int row, final int col) {
    return grid[row][col];
  }

  public boolean isRevealed(final int row, final int col) {
    return revealed[row][col];
  }

  public boolean isGameOver() {
    return gameOver;
  }

  public boolean isWon() {
    return won;
  }

  public int getChickensFound() {
    return chickensFound;
  }

  public String getGameId() {
    return gameId;
  }

  public String getPlayerId() {
    return playerId;
  }
}
