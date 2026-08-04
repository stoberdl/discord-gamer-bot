package com.projects.rivals;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.projects.league.ImpactScore;
import java.util.ArrayList;
import java.util.List;

/**
 * Retrospective win-probability estimate for one player in one match: given both
 * hero lineups, the map, and the rank gap between the two teams, how likely was
 * this player to win?
 *
 * <p>NOT a prediction. rivalsmeta has no live feed (every live endpoint 404s)
 * and the enemy lineup only exists in the post-match payload, so this can only
 * ever be computed after the game is over.
 *
 * <h2>The model</h2>
 *
 * Components combine in LOG-ODDS, not raw percentages: averaging percentages
 * compresses badly near 0 and 1, and these effects do not compose additively.
 *
 * This estimator used to learn matchup effects from the player's own history -
 * often two to five games against a given hero, where sampling noise alone is
 * about +/-22 pp. A variance decomposition on a 165-game profile suggested a
 * real effect, but pulling {@link RivalsGlobalStats} settled it against ~47M
 * hero-vs-hero pairings:
 *
 * <pre>
 *   hero strength            sd 3.6 pp    95% of all matchup variance
 *   counter-pick interaction sd 1.3 pp    the real rock-paper-scissors part
 * </pre>
 *
 *
 * <h2>Why the map term is small but not zero</h2>
 *
 * Two independent measurements found nothing at the scale they could see.
 * Per-player (214 games, 29 maps) the observed spread came in <i>below</i> its
 * pure-noise expectation. Globally (4.5M games, 55 heroes x 16 maps) the map main
 * effect is 0.28 pp and the hero x map interaction 0.44 pp - both noise. So no
 * global map term exists here and none should.
 *
 * <p>What survives is the one quantity neither test measured with any power:
 * PLAYER x map skill, taken only from the player's own record, weighted by
 * {@link #K_MAP} and hard-capped by {@link #MAX_PERSONAL_MAP} at about +/-3.7 pp.
 * See the {@link #K_MAP} javadoc for the full position.
 */
public final class RivalsWinOdds {

  /** Pseudo-games mixed into the overall record before it is trusted as a prior. */
  private static final double K_BASELINE = 20;
  
  private static final boolean USE_MAP = true;
  
  private static final double K_MAP = 40;
  
  private static final double MAX_PERSONAL_MAP = 0.15;
  /**
   * Damping on the summed draft advantage. The one knob here that is NOT
   * measured, so it is set conservatively.
   *
   * <p>Theory says it should be near 1.0: hero strengths are fitted from games
   * where the other ten players are random, so each already means "the effect of
   * one slot", and the Jensen attenuation from averaging over those ten works out
   * to only about 4%. Three things argue for less than that, none of them
   * quantified yet:
   * <ul>
   *   <li>stronger players tend to pick stronger heroes, so part of the draft gap
   *       is really a skill gap that {@link #RS_SCALE} already charges for;</li>
   *   <li>the scoreboard reports one hero per player, so mid-match swaps are
   *       invisible;</li>
   *   <li>both teams draft from the same meta, so picks are correlated.</li>
   * </ul>
   *
   * <p>Calibrate it the same way as {@link #RS_SCALE}: cached boards in
   * {@code logs/rivals_scoreboards/} hold every lineup plus the outcome.
   */
  private static final double DRAFT_SCALE = 0.7;
  
  private static final double K_MATCHUP = 24;
  
  private static final double MAX_PERSONAL_MATCHUP = 0.30;
  /** RS difference equal to one logit. Uncalibrated; deliberately conservative. */
  /**
   * Rank-score points per logit.
   *
   * <p>Was 400, which made a 47 RS gap worth ~2.9pp. One ranked game swings
   * 20-40 RS, so that is barely more than a single game's noise on a six-player
   * mean - and it was visibly moving scoreboard numbers on lobbies that were,
   * in practice, evenly matched.
   *
   * <p>Calibrated against the intent "a team averaging ~200 more RS - two
   * divisions - should matter, but only slightly, and it almost never happens":
   *
   * <pre>  47 RS (~1 game)      +1.0pp   noise, correctly ignored
   * 100 RS (one division)  +2.1pp
   * 200 RS (two divisions) +4.2pp   matters, still minor
   * 400 RS (a full tier)   +8.3pp</pre>
   *
   * <p>Nobody has measured whether mean-RS-gap actually predicts match outcome.
   * Until someone does, this stays deliberately weak.
   */
  private static final double RS_SCALE = 1200;
  /** Set false to drop the rank-gap term. */
  private static final boolean USE_RANK_GAP = true;
  /** Nothing is claimed outside this band - the inputs cannot support it. */
  private static final double FLOOR = 0.05;
  private static final double CEIL = 0.95;

  private RivalsWinOdds() {}

  /** An estimate plus the breakdown, so the reasoning stays inspectable. */
  public record Odds(double probability, double baseline, double draftDelta,
      double counterDelta, double matchupDelta, double mapDelta, double rankDelta,
      int matchupSamples) {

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
      if (tenth >= 10) { // guard the 41.999 -> 41 + ".10" edge
        whole++;
        tenth = 0;
      }
      whole = Math.max(0, Math.min(100, whole));
      return ImpactScore.scoreTag(whole) + "." + tenth + "%";
    }
  }

  /**
   * Estimates {@code player}'s win probability for a match.
   *
   * @param odds         the player's {@code odds} block from the scraper (ranked
   *                     record); null or an empty record yields null
   * @param ourHeroId    the hero this player was on, or 0 if unknown
   * @param ourHeroIds   hero ids on the player's team
   * @param enemyHeroIds hero ids on the opposing team
   * @param mapId        the match's map id, or null to skip the map term
   * @param teamRs       mean rank score of the player's team, or 0 to skip
   * @param enemyRs      mean rank score of the enemy team, or 0 to skip
   */
  public static Odds estimate(final JsonObject odds, final int ourHeroId,
      final List<Integer> ourHeroIds, final List<Integer> enemyHeroIds,
      final String mapId, final double teamRs, final double enemyRs) {
    return estimate(odds, ourHeroId, ourHeroIds, enemyHeroIds, mapId, teamRs, enemyRs, 0);
  }

  /**
   * Same, plus this player's own rank score.
   *
   * <p>{@code playerRs} does two jobs. For a player we have no ranked record for
   * - every untracked teammate - it IS the skill estimate, which is what lets
   * them be priced without scraping their profile. For everyone it also supplies
   * the solo-rank term: how far above or below their own team's level they are.
   * That is orthogonal to the team-vs-team rank gap, so the two do not
   * double-count: one compares the lobbies, the other compares a player to the
   * teammates they are being averaged with.
   *
   * @param playerRs this player's {@code rs_total}, or 0 if unknown
   */
  public static Odds estimate(final JsonObject odds, final int ourHeroId,
      final List<Integer> ourHeroIds, final List<Integer> enemyHeroIds,
      final String mapId, final double teamRs, final double enemyRs,
      final double playerRs) {

    final int rankedMatches = odds == null ? 0 : optInt(odds, "ranked_matches", 0);
    final int rankedWins = odds == null ? 0 : optInt(odds, "ranked_wins", 0);
    final boolean haveRecord = rankedMatches > 0;

    // Without a ranked record we are not stuck: rank score is already in the
    // scoreboard for all twelve players, so an untracked teammate is priced off
    // how far their RS sits from their own team's mean. With neither, there is
    // genuinely nothing to say about this player.
    final double soloRank = USE_RANK_GAP && playerRs > 0 && teamRs > 0
        ? (playerRs - teamRs) / RS_SCALE : 0;
    if (!haveRecord && soloRank == 0) {
      return null;
    }

    final double baseline =
        haveRecord ? shrink(rankedWins, rankedMatches, 0.5, K_BASELINE) : 0.5;
    final double baseLogit = logit(baseline);

    final double draftDelta =
        DRAFT_SCALE * RivalsGlobalStats.draftDelta(ourHeroIds, enemyHeroIds);
    final double counterDelta = RivalsGlobalStats.counterDelta(ourHeroId, enemyHeroIds);

    // Personal residual on top of what the global table already prices.
    double matchupDelta = 0;
    int matchupSamples = 0;
    if (haveRecord && enemyHeroIds != null) {
      double sum = 0;
      int cells = 0;
      for (final int hero : enemyHeroIds) {
        final int[] wl = matchupFor(odds, hero);
        if (wl == null) {
          continue;
        }
        sum += logit(shrink(wl[0], wl[1], baseline, K_MATCHUP)) - baseLogit;
        cells++;
        matchupSamples += wl[1];
      }
      if (cells > 0) {
        // Averaged, not summed: six correlated observations of one lobby, and
        // the player only really duels one or two of them.
        matchupDelta = Math.max(-MAX_PERSONAL_MATCHUP,
            Math.min(MAX_PERSONAL_MATCHUP, sum / cells));
      }
    }

    // Personal map skill - see K_MAP for why this is small but not zero.
    double mapDelta = 0;
    if (USE_MAP && haveRecord) {
      final int[] mapWl = mapFor(odds, mapId);
      if (mapWl != null) {
        final double raw = logit(shrink(mapWl[0], mapWl[1], baseline, K_MAP)) - baseLogit;
        mapDelta = Math.max(-MAX_PERSONAL_MAP, Math.min(MAX_PERSONAL_MAP, raw));
      }
    }

    final double rankDelta = (USE_RANK_GAP && teamRs > 0 && enemyRs > 0
        ? (teamRs - enemyRs) / RS_SCALE : 0) + soloRank;

    final double p = clamp(sigmoid(
        baseLogit + draftDelta + counterDelta + matchupDelta + mapDelta + rankDelta));
    return new Odds(p, baseline, draftDelta, counterDelta, matchupDelta, mapDelta,
        rankDelta, matchupSamples);
  }

  /** Convenience overload for callers with no lineup information. */
  public static Odds estimate(final JsonObject odds, final List<Integer> enemyHeroIds,
      final String mapId, final double teamRs, final double enemyRs) {
    return estimate(odds, 0, null, enemyHeroIds, mapId, teamRs, enemyRs, 0);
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

  /**
   * The whole team's expected win probability: the draft, plus a weak rank-gap
   * term. Nothing else.
   *
   *
   * <p>So the team estimate is now built from the same hero data the rows are
   * built from, and the only difference is summed-across-six versus averaged.
   * A team above 50% now means the draft is ahead, which is what the rows say
   * too. Personal ranked record is still gathered and cached; it simply no
   * longer inflates this.
   *
   * <p>Still deliberately NOT the mean of the individual estimates: those each
   * average the draft gap over six opponents, so averaging them back up would
   * understate a lineup whose edge is spread across every slot. Summing is the
   * whole point - see {@link RivalsGlobalStats#draftDelta}.
   */
  public static Odds teamEstimate(final List<Integer> ourHeroIds,
      final List<Integer> enemyHeroIds, final double teamRs, final double enemyRs) {
    final double draftDelta =
        DRAFT_SCALE * RivalsGlobalStats.draftDelta(ourHeroIds, enemyHeroIds);
    final double rankDelta = USE_RANK_GAP && teamRs > 0 && enemyRs > 0
        ? (teamRs - enemyRs) / RS_SCALE : 0;
    final double p = clamp(sigmoid(draftDelta + rankDelta));
    return new Odds(p, 0.5, draftDelta, 0, 0, 0, rankDelta, 0);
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

  
  public static Odds heroPick(final int heroId, final List<Integer> enemyHeroIds) {
    if (heroId <= 0 || enemyHeroIds == null || enemyHeroIds.isEmpty()) {
      return null;
    }
    double enemyStrength = 0;
    int n = 0;
    for (final int e : enemyHeroIds) {
      if (e <= 0) {
        continue;
      }
      enemyStrength += RivalsGlobalStats.strength(e);
      n++;
    }
    if (n == 0) {
      return null;
    }
    final double strengthGap = RivalsGlobalStats.strength(heroId) - enemyStrength / n;
    final double counter = RivalsGlobalStats.counterDelta(heroId, enemyHeroIds);
    final double p = clamp(sigmoid(strengthGap + counter));
    return new Odds(p, 0.5, strengthGap, counter, 0, 0, 0, 0);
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
