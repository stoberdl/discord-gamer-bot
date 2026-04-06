package com.projects.loldle;

import java.awt.Color;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;


public final class LoldleEmbedBuilder {
  private static final Color LOLDLE_COLOR = new Color(0x5865F2);
  private static final Color WIN_COLOR = new Color(0x57F287);
  private static final Color LOSS_COLOR = new Color(0xED4245);

  private static final String HEADER = "`Champion  ` `Gen` `Pos` `Spc` `Rng` `Res` `Reg` `Year`";

  private static final String[] WIN_MESSAGES = {
      "🤯 ONE GUESS?! YUH KNOW EVERY CHAMPION INNA DI GAME!!",
      "🔥 TWO GUESSES — DEM CALL YUH DI CHAMPION WHISPERER!!",
      "💪 THREE GUESSES — SHARP LIKE A BLADE, BREDRIN!!",
      "✅ Four guesses — solid knowledge, big up yuhself!",
      "😅 Five guesses... but yuh still pull through!",
      "😤 Six guesses... di struggle was real...",
      "🫣 Seven guesses... barely scraped it mon!",
      "💀 Eight guesses... last chance and yuh took it!!",
  };

  private LoldleEmbedBuilder() {}

  
  public static MessageEmbed buildBoard(final LoldleGame game) {
    final EmbedBuilder eb = new EmbedBuilder();
    eb.setTitle("Loldle #" + game.getPuzzleNumber());

    if (game.isWon()) {
      eb.setColor(WIN_COLOR);
    } else if (game.isFinished()) {
      eb.setColor(LOSS_COLOR);
    } else {
      eb.setColor(LOLDLE_COLOR);
    }

    final StringBuilder board = new StringBuilder();
    board.append(HEADER).append("\n");

    for (final LoldleGuessResult r : game.getGuesses()) {
      board.append(formatGuessRow(r)).append("\n");
    }

    final int remaining = LoldleEngine.MAX_ATTEMPTS - game.getAttemptCount();
    for (int i = 0; i < remaining; i++) {
      board.append("`...       ` `...` `...` `...` `...` `...` `...` `... `\n");
    }

    eb.setDescription(board.toString());

    if (game.isWon()) {
      final int attempts = game.getAttemptCount();
      eb.setFooter(attempts + "/" + LoldleEngine.MAX_ATTEMPTS + " \u2714 " + getWinFooter(attempts));
    } else if (game.isFinished()) {
      eb.setFooter("X/" + LoldleEngine.MAX_ATTEMPTS + "  |  The champion was: " + game.getAnswer().name());
    } else {
      eb.setFooter("Attempt " + (game.getAttemptCount() + 1) + "/" + LoldleEngine.MAX_ATTEMPTS
          + "  |  Guess a champion!");
    }

    return eb.build();
  }

  
  public static MessageEmbed buildCompletionCard(final LoldleGame game, final String playerName) {
    final EmbedBuilder eb = new EmbedBuilder();
    eb.setColor(game.isWon() ? WIN_COLOR : LOSS_COLOR);

    final String result = game.isWon()
        ? game.getAttemptCount() + "/" + LoldleEngine.MAX_ATTEMPTS
        : "X/" + LoldleEngine.MAX_ATTEMPTS;

    eb.setTitle("\uD83C\uDFAE Loldle #" + game.getPuzzleNumber() + "  " + playerName + "  " + result);

    final StringBuilder grid = new StringBuilder();
    for (final LoldleGuessResult r : game.getGuesses()) {
      grid.append(r.gender().getEmoji())
          .append(r.positions().getEmoji())
          .append(r.species().getEmoji())
          .append(r.range().getEmoji())
          .append(r.resource().getEmoji())
          .append(r.region().getEmoji())
          .append(r.releaseYear().getEmoji())
          .append("\n");
    }
    eb.setDescription(grid.toString());

    if (game.isWon()) {
      eb.setFooter("\uD83C\uDFAE Loldle  |  " + getWinFooter(game.getAttemptCount()));
    } else {
      eb.setFooter("\uD83C\uDFAE Loldle  |  Come back tomorrow \uD83D\uDE14");
    }

    return eb.build();
  }

  
  public static MessageEmbed buildStats(final LoldleStats stats, final String playerName) {
    final EmbedBuilder eb = new EmbedBuilder();
    eb.setTitle("Loldle Stats \u2014 " + playerName);
    eb.setColor(LOLDLE_COLOR);

    eb.addField("Played", String.valueOf(stats.getGamesPlayed()), true);
    eb.addField("Win %", String.format("%.0f%%", stats.getWinPercentage()), true);
    eb.addField("Current Streak", String.valueOf(stats.getCurrentStreak()), true);
    eb.addField("Max Streak", String.valueOf(stats.getMaxStreak()), true);

    if (!stats.getDistribution().isEmpty()) {
      final StringBuilder dist = new StringBuilder();
      final int maxCount = stats.getDistribution().values().stream().mapToInt(i -> i).max().orElse(1);
      for (int i = 1; i <= LoldleEngine.MAX_ATTEMPTS; i++) {
        final int count = stats.getDistribution().getOrDefault(i, 0);
        final int bars = maxCount > 0 ? (int) Math.ceil(count * 8.0 / maxCount) : 0;
        dist.append(i).append(" ").append("\uD83D\uDFE9".repeat(Math.max(bars, 0)));
        if (count > 0) dist.append(" ").append(count);
        dist.append("\n");
      }
      eb.addField("Guess Distribution", dist.toString(), false);
    }

    return eb.build();
  }

  
  public static MessageEmbed buildLeaderboard(
      final List<Map.Entry<String, LoldleStats>> entries,
      final Function<String, String> nameResolver) {
    final EmbedBuilder eb = new EmbedBuilder();
    eb.setTitle("Loldle Leaderboard \uD83C\uDFC6");
    eb.setColor(LOLDLE_COLOR);

    if (entries.isEmpty()) {
      eb.setDescription("No qualifying players yet (min 3 games).");
      return eb.build();
    }

    final StringBuilder sb = new StringBuilder();
    final String[] medals = {"\uD83E\uDD47", "\uD83E\uDD48", "\uD83E\uDD49"};
    for (int i = 0; i < entries.size(); i++) {
      final var entry = entries.get(i);
      final String name = nameResolver.apply(entry.getKey());
      final LoldleStats s = entry.getValue();
      final String prefix = i < 3 ? medals[i] : (i + 1) + ".";
      sb.append(prefix).append(" **").append(name).append("** \u2014 ")
          .append(String.format("%.0f%%", s.getWinPercentage()))
          .append(" (").append(s.getGamesPlayed()).append(" games, ")
          .append(s.getMaxStreak()).append(" max streak)\n");
    }
    eb.setDescription(sb.toString());

    return eb.build();
  }

  private static String formatGuessRow(final LoldleGuessResult r) {
    final String name = padRight(r.guessed().name(), 10);
    return "`" + name + "` "
        + "`" + r.gender().getEmoji() + " ` "
        + "`" + r.positions().getEmoji() + " ` "
        + "`" + r.species().getEmoji() + " ` "
        + "`" + r.range().getEmoji() + " ` "
        + "`" + r.resource().getEmoji() + " ` "
        + "`" + r.region().getEmoji() + " ` "
        + "`" + r.releaseYear().getEmoji() + " `";
  }

  private static String padRight(final String s, final int n) {
    if (s.length() >= n) return s.substring(0, n);
    return s + " ".repeat(n - s.length());
  }

  public static String getWinHypeMessage(final int attempts, final String playerName) {
    final String base = WIN_MESSAGES[Math.min(attempts - 1, WIN_MESSAGES.length - 1)];
    return "**" + playerName + "** got today's Loldle! " + base;
  }

  public static String getLossMessage(final String playerName, final String championName) {
    return "\uD83D\uDC80 **" + playerName + "** couldn't guess today's champion. It was **"
        + championName + "**! Come back stronger tomorrow, bredrin!";
  }

  private static String getWinFooter(final int attempts) {
    return switch (attempts) {
      case 1 -> "ONE GUESS?! ABSOLUTE LEGEND!!";
      case 2 -> "Two guesses -- champion knowledge on point!";
      case 3 -> "Three guesses -- well played!";
      case 4 -> "Four guesses -- solid work!";
      case 5 -> "Five guesses -- kept at it!";
      case 6 -> "Six guesses -- persistence!";
      case 7 -> "Seven guesses -- close one!";
      default -> "Eight guesses -- just barely!";
    };
  }
}
