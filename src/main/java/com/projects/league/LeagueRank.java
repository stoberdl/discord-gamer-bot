package com.projects.league;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Optional;

/**
 * Helpers for parsing, averaging, and pretty-printing League ranks.
 *
 * <p>Ranks are mapped to a monotonic integer "rung" so a lobby of mixed ranks can be
 * averaged and mapped back to a readable tier (e.g. "Emerald III"). Apex tiers
 * (Master/GM/Challenger) have no divisions.
 */
public final class LeagueRank {
  private static final List<String> TIERS = List.of(
      "IRON", "BRONZE", "SILVER", "GOLD", "PLATINUM", "EMERALD", "DIAMOND",
      "MASTER", "GRANDMASTER", "CHALLENGER");
  /** Index at/above which tiers have no divisions. */
  private static final int APEX_INDEX = 7; // MASTER

  private LeagueRank() {}

  /** A parsed solo-queue rank. lp is included for completeness; rung drives averaging. */
  public record Rank(String tier, String division, int leaguePoints, int rung) {
    /** Pretty display, e.g. "Emerald III" or "Master". */
    public String pretty() {
      return rungToString(rung);
    }

    /** Display with LP, e.g. "Emerald I 34 LP". */
    public String withLp() {
      return pretty() + " " + leaguePoints + " LP";
    }
  }

  /**
   * Extracts the RANKED_SOLO_5x5 rank from a league-v4 entries JSON array string.
   * Returns empty if the player is unranked or the JSON can't be parsed.
   */
  public static Optional<Rank> parseSolo(final String leagueEntriesJson) {
    if (leagueEntriesJson == null || leagueEntriesJson.isBlank()) {
      return Optional.empty();
    }
    try {
      final JsonArray arr = JsonParser.parseString(leagueEntriesJson).getAsJsonArray();
      for (int i = 0; i < arr.size(); i++) {
        final JsonObject e = arr.get(i).getAsJsonObject();
        if (e.has("queueType") && "RANKED_SOLO_5x5".equals(e.get("queueType").getAsString())) {
          final String tier = e.has("tier") ? e.get("tier").getAsString() : "";
          final String div = e.has("rank") ? e.get("rank").getAsString() : "";
          final int lp = e.has("leaguePoints") ? e.get("leaguePoints").getAsInt() : 0;
          final Integer rung = toRung(tier, div);
          if (rung != null) {
            return Optional.of(new Rank(tier, div, lp, rung));
          }
        }
      }
    } catch (final RuntimeException ignored) {
      // fall through to empty
    }
    return Optional.empty();
  }

  /** Maps a tier + roman division ("I".."IV") to a monotonic rung, or null if unknown. */
  static Integer toRung(final String tier, final String division) {
    if (tier == null) {
      return null;
    }
    final int t = TIERS.indexOf(tier.toUpperCase());
    if (t < 0) {
      return null;
    }
    if (t >= APEX_INDEX) {
      return t * 4; // apex tiers ignore division
    }
    return t * 4 + divisionOffset(division);
  }

  /** IV=0, III=1, II=2, I=3 (higher is better). Defaults to 0 for unknown. */
  private static int divisionOffset(final String division) {
    return switch (division == null ? "" : division.toUpperCase()) {
      case "I" -> 3;
      case "II" -> 2;
      case "III" -> 1;
      default -> 0; // IV or unknown
    };
  }

  /** Maps a rung back to a readable rank string, e.g. "Emerald III" / "Master". */
  static String rungToString(final int rung) {
    int t = rung / 4;
    if (t < 0) {
      t = 0;
    }
    if (t >= TIERS.size()) {
      t = TIERS.size() - 1;
    }
    final String tier = title(TIERS.get(t));
    if (t >= APEX_INDEX) {
      return tier;
    }
    final String[] divs = {"IV", "III", "II", "I"};
    return tier + " " + divs[rung % 4];
  }

  /**
   * Averages a list of rungs and returns the readable rank. Returns "Unranked"
   * if the list is empty.
   */
  public static String averageRank(final List<Integer> rungs) {
    if (rungs.isEmpty()) {
      return "Unranked";
    }
    long sum = 0;
    for (final int r : rungs) {
      sum += r;
    }
    return rungToString((int) Math.round((double) sum / rungs.size()));
  }

  private static String title(final String upper) {
    if (upper.isEmpty()) {
      return upper;
    }
    return upper.charAt(0) + upper.substring(1).toLowerCase();
  }
}
