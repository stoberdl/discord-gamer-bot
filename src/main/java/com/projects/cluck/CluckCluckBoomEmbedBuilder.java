package com.projects.cluck;

import java.util.ArrayList;
import java.util.List;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.buttons.ButtonStyle;


public final class CluckCluckBoomEmbedBuilder {
  private static final String HIDDEN_EMOJI  = "🟫";
  private static final String CHICKEN_EMOJI = "🐔";
  private static final String BOMB_EMOJI    = "💣";

  private CluckCluckBoomEmbedBuilder() {}

  
  public static List<ActionRow> buildGrid(final CluckCluckBoomGame game) {
    final List<ActionRow> rows = new ArrayList<>();
    for (int r = 0; r < CluckCluckBoomGame.GRID_SIZE; r++) {
      final List<Button> buttons = new ArrayList<>();
      for (int c = 0; c < CluckCluckBoomGame.GRID_SIZE; c++) {
        buttons.add(buildTileButton(game, r, c));
      }
      rows.add(ActionRow.of(buttons));
    }
    return rows;
  }

  private static Button buildTileButton(final CluckCluckBoomGame game, final int row, final int col) {
    final String buttonId = "cluck_" + game.getGameId() + "_" + row + "_" + col;

    if (!game.isRevealed(row, col)) {
      return Button.of(ButtonStyle.SECONDARY, buttonId, HIDDEN_EMOJI);
    }

    final CluckCluckBoomGame.TileType type = game.getTile(row, col);
    if (type == CluckCluckBoomGame.TileType.CHICKEN) {
      return Button.of(ButtonStyle.SUCCESS, buttonId, CHICKEN_EMOJI).asDisabled();
    } else {
      return Button.of(ButtonStyle.DANGER, buttonId, BOMB_EMOJI).asDisabled();
    }
  }

  public static String getStatusText(final CluckCluckBoomGame game, final String playerName) {
    if (game.isWon()) {
      return "🎉 **" + playerName + "** found all 5 chickens!! CLUCK CLUCK BOOM but yuh survived!! 🐔🏆";
    } else if (game.isGameOver()) {
      return "💥 **" + playerName + "** stepped on a bomb!! BOOM!! Game over 💣☠️";
    } else {
      return "🐔 **Cluck Cluck Boom** — "
          + game.getChickensFound() + "/" + CluckCluckBoomGame.NUM_CHICKENS
          + " chickens found. " + playerName + " keep clickin — bomb deh everywhere! 💣";
    }
  }
}
