package com.projects.rivals;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.projects.league.ImpactScore;
import java.util.ArrayList;
import java.util.List;


public final class RivalsWinOdds {

  /** Pseudo-games mixed into the overall record before it is trusted as a prior. */
  private static final double K_BASELINE = 20;
  
  private static final double K_MATCHUP = 8;
  
  private static final double K_MAP = 8;
  /** RS difference equal to one logit. Uncalibrated; deliberately conservative. */
  private static final double RS_SCALE = 400;
  
  private static final boolean USE_RANK_GAP = true;
  /** Nothing is claimed outside this band - the inputs cannot support it. */
  private static final double FLOOR = 0.05;
  private static final double CEIL = 0.95;

  private RivalsWinOdds() {}

  /** An estimate plus the breakdown, so the reasoning stays inspectable. */
  public record Odds(double probability, double baseline, double matchupDelta,
      double mapDelta, double rankDelta, int matchupSamples, int mapSamples) {

    /** Estimate as a percent to one decimal, e.g. {@code 63.4}. */
    public double percent() {
      return Math.round(probability * 1000) / 10.0;
    }

    /**
     * {@code <:ai_63:id>.4%} - which READS as "63.4%".
     *
     * <p>The ai_NN emoji is an image of the number itself, so printing the score
     * again after it renders as "63 63.4%". The emoji supplies the whole part and
     * only the decimal and the percent sign follow it.
     *
     * <p>The whole part is FLOORED, not rounded, so it always matches the digit
     * the emoji shows: 41.6% must be ai_41 + ".6%", never ai_42 + ".6%".
     */
    public String render() {
      final double pct = percent();
      int whole = (int) Math.floor(pct);
      int tenth = (int) Math.round((pct - whole) * 10);
      if (tenth >= 10) {        whole++;
        tenth = 0;
      }
      whole = Math.max(0, Math.min(100, whole));
      return ImpactScore.scoreTag(whole) + "." + tenth + "%";
    }
  }

  
  public static Odds estimate(final JsonObject odds, final List<Integer> enemyHeroIds,
      final String mapId, final double teamRs, final double enemyRs) {
    if (odds == null) {
      return null;
    }
    final int rankedMatches = optInt(odds, "ranked_matches", 0);
    final int rankedWins = optInt(odds, "ranked_wins", 0);
    if (rankedMatches <= 0) {
      return null;
    }

    final double baseline = shrink(rankedWins, rankedMatches, 0.5, K_BASELINE);
    final double baseLogit = logit(baseline);

    double matchupSum = 0;
    int matchupCells = 0;
    int matchupSamples = 0;
    for (final int heroId : enemyHeroIds == null ? List.<Integer>of() : enemyHeroIds) {
      final int[] wl = matchupFor(odds, heroId);
      if (wl == null) {
        continue;
      }
      matchupSum += logit(shrink(wl[0], wl[1], baseline, K_MATCHUP)) - baseLogit;
      matchupCells++;
      matchupSamples += wl[1];
    }
    final double matchupDelta = matchupCells > 0 ? matchupSum / matchupCells : 0;

    double mapDelta = 0;
    int mapSamples = 0;
    final int[] mapWl = mapFor(odds, mapId);
    if (mapWl != null) {
      mapDelta = logit(shrink(mapWl[0], mapWl[1], baseline, K_MAP)) - baseLogit;
      mapSamples = mapWl[1];
    }

    final double rankDelta = USE_RANK_GAP && teamRs > 0 && enemyRs > 0
        ? (teamRs - enemyRs) / RS_SCALE : 0;

    final double p = clamp(sigmoid(baseLogit + matchupDelta + mapDelta + rankDelta));
    return new Odds(p, baseline, matchupDelta, mapDelta, rankDelta,
        matchupSamples, mapSamples);
  }

  /** {@code {wins, matches}} against a hero, or null when never faced. */
  private static int[] matchupFor(final JsonObject odds, final int heroId) {
    if (!odds.has("matchups") || !odds.get("matchups").isJsonArray()) {
      return null;
    }
    for (final JsonElement el : odds.getAsJsonArray("matchups")) {
      final JsonObject m = el.getAsJsonObject();
      if (optInt(m, "hero_id", -1) == heroId) {
        final int n = optInt(m, "matches", 0);
        return n > 0 ? new int[] {optInt(m, "wins", 0), n} : null;
      }
    }
    return null;
  }

  /** {@code {wins, matches}} on a map, or null when never played. */
  private static int[] mapFor(final JsonObject odds, final String mapId) {
    if (mapId == null || mapId.isBlank()
        || !odds.has("maps") || !odds.get("maps").isJsonObject()) {
      return null;
    }
    final JsonObject maps = odds.getAsJsonObject("maps");
    if (!maps.has(mapId) || !maps.get(mapId).isJsonObject()) {
      return null;
    }
    final JsonObject m = maps.getAsJsonObject(mapId);
    final int n = optInt(m, "matches", 0);
    return n > 0 ? new int[] {optInt(m, "wins", 0), n} : null;
  }

  /** Mean rank score of one camp in a scoreboard payload, or 0 if unavailable. */
  public static double meanRs(final JsonArray players, final int camp) {
    double sum = 0;
    int n = 0;
    for (final JsonElement el : players) {
      final JsonObject p = el.getAsJsonObject();
      if (optInt(p, "camp", -1) == camp && p.has("rs_total")
          && !p.get("rs_total").isJsonNull()) {
        sum += p.get("rs_total").getAsDouble();
        n++;
      }
    }
    return n > 0 ? sum / n : 0;
  }

  /** Hero ids on a given camp. */
  public static List<Integer> heroesOn(final JsonArray players, final int camp) {
    final List<Integer> out = new ArrayList<>();
    for (final JsonElement el : players) {
      final JsonObject p = el.getAsJsonObject();
      if (optInt(p, "camp", -1) == camp) {
        final int id = optInt(p, "hero_id", 0);
        if (id > 0) {
          out.add(id);
        }
      }
    }
    return out;
  }

  // ── math ────────────────────────────────────────────────────────────────

  /** Bayesian shrinkage: {@code (wins + k*prior) / (matches + k)}. */
  static double shrink(final int wins, final int matches, final double prior,
      final double k) {
    return (wins + k * prior) / (matches + k);
  }

  static double logit(final double p) {
    final double q = Math.max(1e-6, Math.min(1 - 1e-6, p));
    return Math.log(q / (1 - q));
  }

  static double sigmoid(final double x) {
    return 1.0 / (1.0 + Math.exp(-x));
  }

  static double clamp(final double p) {
    return Math.max(FLOOR, Math.min(CEIL, p));
  }

  private static int optInt(final JsonObject o, final String key, final int def) {
    return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsInt() : def;
  }
}
