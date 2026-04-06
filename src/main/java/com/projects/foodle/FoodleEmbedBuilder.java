package com.projects.foodle;

import java.awt.Color;
import java.util.List;
import java.util.Map;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;


public final class FoodleEmbedBuilder {
  private static final Color FOODLE_COLOR = new Color(0xF5C518);
  private static final Color WIN_COLOR = new Color(0x538D4E);
  private static final Color LOSS_COLOR = new Color(0x3A3A3C);
  private static final String EMPTY_TILE = "⬜ ";

  private static final String[] WIN_MESSAGES = {
    "🤯 ONE GUESS?! YUH A CHEATA OR YUH A PROPHET?? ABSOLUTE MADNESS!!",
    "🔥🔥 TWO GUESSES BREDDA!! DAT IS NEXT LEVEL TING RIGHT DERE!!",
    "💪 THREE GUESSES MON!! DAT IS ELITE STATUS — BIG UP YUHSELF!!",
    "✅ Four guesses — solid work bredrin, yuh nuh miss!!",
    "😅 Five guesses... di struggle was REAL but yuh pull through mon!",
    "😤 Six guesses... yuh barely survive but A WIN IS A WIN!!",
  };

  private static final String[] LOSS_MESSAGES = {
    "[text kept private]",
    "[text kept private]",
    "[text kept private]",
  };

  private FoodleEmbedBuilder() {}

  
  public static MessageEmbed buildBoard(final FoodleGame game) {
    final EmbedBuilder eb = new EmbedBuilder();
    eb.setTitle("Foodle #" + game.getPuzzleNumber());

    if (game.isWon()) {
      eb.setColor(WIN_COLOR);
    } else if (game.isFinished()) {
      eb.setColor(LOSS_COLOR);
    } else {
      eb.setColor(FOODLE_COLOR);
    }

    final StringBuilder board = new StringBuilder();
    final List<String> guesses = game.getGuesses();
    final List<TileResult[]> results = game.getResults();

    for (int row = 0; row < FoodleEngine.MAX_ATTEMPTS; row++) {
      if (row < guesses.size()) {
        final TileResult[] result = results.get(row);
        final String guess = guesses.get(row);
        for (int i = 0; i < result.length; i++) {
          if (i > 0) board.append(" ");
          board.append(result[i].getEmoji()).append(Character.toUpperCase(guess.charAt(i)));
        }
      } else {
        board.append(EMPTY_TILE.repeat(FoodleEngine.WORD_LENGTH).trim());
      }
      board.append("\n");
    }
    eb.setDescription(board.toString());

    eb.addField("", buildKeyboard(game.getKeyboard()), false);

    if (game.isWon()) {
      final int attempts = game.getAttemptCount();
      eb.setFooter(attempts + "/" + FoodleEngine.MAX_ATTEMPTS + " ✔ " + getWinFooter(attempts));
    } else if (game.isFinished()) {
      eb.setFooter("X/" + FoodleEngine.MAX_ATTEMPTS + "  |  The word was: " + game.getAnswer().toUpperCase());
    } else {
      eb.setFooter("Attempt " + (game.getAttemptCount() + 1) + "/" + FoodleEngine.MAX_ATTEMPTS + "  |  Use the buttons below to guess");
    }

    return eb.build();
  }

  
  public static MessageEmbed buildCompletionCard(final FoodleGame game, final String playerName) {
    final EmbedBuilder eb = new EmbedBuilder();
    eb.setColor(game.isWon() ? WIN_COLOR : LOSS_COLOR);

    final String result = game.isWon()
        ? game.getAttemptCount() + "/" + FoodleEngine.MAX_ATTEMPTS
        : "X/" + FoodleEngine.MAX_ATTEMPTS;

    eb.setTitle("🍽 Foodle #" + game.getPuzzleNumber() + "  " + playerName + "  " + result);

    final StringBuilder grid = new StringBuilder();
    for (final TileResult[] row : game.getResults()) {
      for (final TileResult t : row) {
        grid.append(t.getEmoji());
      }
      grid.append("\n");
    }
    eb.setDescription(grid.toString());

    if (game.isWon()) {
      eb.setFooter("🍽️ Foodle  |  " + getWinFooter(game.getAttemptCount()));
    } else {
      eb.setFooter("🍽️ Foodle  |  Come back tomorrow 😔");
    }

    return eb.build();
  }

  
  public static MessageEmbed buildStats(final FoodleStats stats, final String playerName) {
    final EmbedBuilder eb = new EmbedBuilder();
    eb.setTitle("Foodle Stats — " + playerName);
    eb.setColor(FOODLE_COLOR);

    eb.addField("Played", String.valueOf(stats.getGamesPlayed()), true);
    eb.addField("Win %", String.format("%.0f%%", stats.getWinPercentage()), true);
    eb.addField("Current Streak", String.valueOf(stats.getCurrentStreak()), true);
    eb.addField("Max Streak", String.valueOf(stats.getMaxStreak()), true);

    if (!stats.getDistribution().isEmpty()) {
      final StringBuilder dist = new StringBuilder();
      final int maxCount = stats.getDistribution().values().stream().mapToInt(i -> i).max().orElse(1);
      for (int i = 1; i <= FoodleEngine.MAX_ATTEMPTS; i++) {
        final int count = stats.getDistribution().getOrDefault(i, 0);
        final int bars = maxCount > 0 ? (int) Math.ceil(count * 8.0 / maxCount) : 0;
        dist.append(i).append(" ").append("🟩".repeat(Math.max(bars, 0)));
        if (count > 0) dist.append(" ").append(count);
        dist.append("\n");
      }
      eb.addField("Guess Distribution", dist.toString(), false);
    }

    return eb.build();
  }

  
  public static MessageEmbed buildLeaderboard(
      final List<Map.Entry<String, FoodleStats>> entries,
      final java.util.function.Function<String, String> nameResolver) {
    final EmbedBuilder eb = new EmbedBuilder();
    eb.setTitle("Foodle Leaderboard \uD83C\uDFC6");
    eb.setColor(FOODLE_COLOR);

    if (entries.isEmpty()) {
      eb.setDescription("No qualifying players yet (min 3 games).");
      return eb.build();
    }

    final StringBuilder sb = new StringBuilder();
    final String[] medals = {"🥇", "🥈", "🥉"};
    for (int i = 0; i < entries.size(); i++) {
      final var entry = entries.get(i);
      final String name = nameResolver.apply(entry.getKey());
      final FoodleStats s = entry.getValue();
      final String prefix = i < 3 ? medals[i] : (i + 1) + ".";
      sb.append(prefix).append(" **").append(name).append("** — ")
          .append(String.format("%.0f%%", s.getWinPercentage()))
          .append(" (").append(s.getGamesPlayed()).append(" games, ")
          .append(s.getMaxStreak()).append(" max streak)\n");
    }
    eb.setDescription(sb.toString());

    return eb.build();
  }

  private static String buildKeyboard(final Map<Character, TileResult> keyboard) {
    final String[] rows = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    final StringBuilder sb = new StringBuilder();
    for (final String row : rows) {
      for (final char c : row.toCharArray()) {
        final TileResult r = keyboard.get(c);
        final String square = r == null ? "⬜" : r.getEmoji();
        sb.append(square).append(Character.toUpperCase(c)).append(" ");
      }
      sb.append("\n");
    }
    return sb.toString().trim();
  }

  private static String getWinFooter(final int attempts) {
    return switch (attempts) {
      case 1 -> "ONE GUESS?! ARE YUH A GOD?!";
      case 2 -> "TWO GUESSES — ELITE BREDRIN!";
      case 3 -> "Three guesses — sharp like a knife!";
      case 4 -> "Four guesses — solid work mon!";
      case 5 -> "Five guesses... di struggle was real 😅";
      default -> "Six guesses... barely survive but a win!!";
    };
  }

  
  public static String getWinHypeMessage(final int attempts, final String playerName) {
    final String base = WIN_MESSAGES[Math.min(attempts - 1, WIN_MESSAGES.length - 1)];
    return "**" + playerName + "** got today's Foodle! " + base;
  }

  
  public static String getLossMessage(final String playerName, final String answer) {
    final String[] msgs = LOSS_MESSAGES;
    final String template = msgs[(playerName.hashCode() & Integer.MAX_VALUE) % msgs.length];
    return template.replace("{name}", "**" + playerName + "**").replace("{word}", answer.toUpperCase());
  }
}
