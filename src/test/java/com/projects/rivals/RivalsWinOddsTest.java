package com.projects.rivals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.Test;

class RivalsWinOddsTest {

  private static JsonObject json(final String s) {
    return JsonParser.parseString(s).getAsJsonObject();
  }

  /** 37W/60 ranked, with a heavily-played map and a one-off map. */
  private static final String ODDS = """
      {"ranked_matches":60,"ranked_wins":37,
       "matchups":[{"hero_id":1018,"matches":30,"wins":9},
                   {"hero_id":1036,"matches":7,"wins":2},
                   {"hero_id":1063,"matches":9,"wins":4}],
       "maps":{"1245":{"matches":1,"wins":1},
               "1311":{"matches":40,"wins":34}}}""";

  /** Strongest / weakest hero in the live table, so tests survive a re-pull. */
  private static int[] extremes() {
    int best = 0;
    int worst = 0;
    double hi = Double.NEGATIVE_INFINITY;
    double lo = Double.POSITIVE_INFINITY;
    for (int id = 1000; id < 11000; id++) {
      final double s = RivalsGlobalStats.strength(id);
      if (s == 0) {
        continue;
      }
      if (s > hi) {
        hi = s;
        best = id;
      }
      if (s < lo) {
        lo = s;
        worst = id;
      }
    }
    return new int[] {best, worst};
  }

  // ── heroPick: the per-row number on the scoreboard, priced for all twelve ──

  @Test
  void heroPickIsACoinFlipInAMirrorMatch() {
    // Strengths cancel and a hero's interaction with itself is 0, so facing six
    // of yourself must be exactly 50%. This is the sanity anchor for the whole
    // formula - if it drifts off 50 the strength term is being double-counted.
    final RivalsWinOdds.Odds o =
        RivalsWinOdds.heroPick(1029, List.of(1029, 1029, 1029, 1029, 1029, 1029));
    assertNotNull(o);
    assertEquals(50.0, o.percent(), 0.05);
  }

  @Test
  void heroPickFavoursTheStrongerHeroAndIsSymmetric() {
    final int[] ex = extremes();
    assumeTrue(ex[0] > 0 && ex[1] > 0, "global stats not loaded");
    final List<Integer> sixWorst = List.of(ex[1], ex[1], ex[1], ex[1], ex[1], ex[1]);
    final List<Integer> sixBest = List.of(ex[0], ex[0], ex[0], ex[0], ex[0], ex[0]);

    final RivalsWinOdds.Odds strong = RivalsWinOdds.heroPick(ex[0], sixWorst);
    final RivalsWinOdds.Odds weak = RivalsWinOdds.heroPick(ex[1], sixBest);
    assertNotNull(strong);
    assertNotNull(weak);
    assertTrue(strong.percent() > 50.0, "best into worst was " + strong.percent());
    assertTrue(weak.percent() < 50.0, "worst into best was " + weak.percent());
    // Same gap either way round, so the column reads consistently down the board.
    assertEquals(strong.percent() - 50.0, 50.0 - weak.percent(), 0.2);
  }

  @Test
  void heroPickCarriesTheStrengthGapSoTheReasoningStaysInspectable() {
    final int[] ex = extremes();
    assumeTrue(ex[0] > 0 && ex[1] > 0, "global stats not loaded");
    final RivalsWinOdds.Odds o = RivalsWinOdds.heroPick(ex[0], List.of(ex[1]));
    assertNotNull(o);
    assertEquals(RivalsGlobalStats.strength(ex[0]) - RivalsGlobalStats.strength(ex[1]),
        o.draftDelta(), 1e-9);
    assertEquals(0.5, o.baseline(), 1e-9);
    assertEquals(0.0, o.matchupDelta(), 1e-9);
    assertEquals(0.0, o.rankDelta(), 1e-9);
  }

  @Test
  void heroPickNeedsBothAHeroAndALineup() {
    assertNull(RivalsWinOdds.heroPick(0, List.of(1018)));
    assertNull(RivalsWinOdds.heroPick(1029, List.of()));
    assertNull(RivalsWinOdds.heroPick(1029, null));
    // A lineup of nothing but unknown ids has no usable opponent either.
    assertNull(RivalsWinOdds.heroPick(1029, List.of(0, 0)));
  }

  @Test
  void nullOrEmptyRecordYieldsNoEstimate() {
    assertNull(RivalsWinOdds.estimate(null, List.of(1018), "1245", 0, 0));
    assertNull(RivalsWinOdds.estimate(
        json("{\"ranked_matches\":0,\"ranked_wins\":0}"), List.of(1018), "1245", 0, 0));
  }

  @Test
  void shrinkagePullsTinySamplesTowardThePrior() {
    // 1 game, 1 win, prior 0.5, k=8 -> (1 + 4) / (1 + 8) = 0.556, nowhere near 100%
    assertEquals(0.556, RivalsWinOdds.shrink(1, 1, 0.5, 8), 0.001);
    // (34 + 8*0.5) / (40 + 8) = 38/48
    assertEquals(38.0 / 48.0, RivalsWinOdds.shrink(34, 40, 0.5, 8), 1e-9);
  }

  @Test
  void theBaselineIsTheShrunkPersonalRecord() {
    // 37/60 shrunk toward a coin flip with k=20: (37 + 10) / (60 + 20) = 0.5875.
    final RivalsWinOdds.Odds o = RivalsWinOdds.estimate(json(ODDS), List.of(), null, 0, 0);
    assertNotNull(o);
    assertEquals(47.0 / 80.0, o.baseline(), 1e-9);
  }

  @Test
  void aWellPlayedMapHelpsAndAOneGameMapDoesNot() {
    // Personal map skill counts, but has to be earned: 34W/40 on 1311 registers,
    // while 1W/1 on 1245 is a coin flip dressed up as a 100% record.
    final RivalsWinOdds.Odds none =
        RivalsWinOdds.estimate(json(ODDS), List.of(), null, 0, 0);
    final RivalsWinOdds.Odds thick =
        RivalsWinOdds.estimate(json(ODDS), List.of(), "1311", 0, 0);
    final RivalsWinOdds.Odds thin =
        RivalsWinOdds.estimate(json(ODDS), List.of(), "1245", 0, 0);
    assertTrue(thick.mapDelta() > 0, "a 34/40 map should help, was " + thick.mapDelta());
    assertTrue(thick.probability() > none.probability());
    // 1W/1 is worth ~0.04 logits, about one percentage point - present, but not
    // something anyone would notice, which is the whole point of k=40.
    assertTrue(Math.abs(thin.mapDelta()) < 0.05,
        "a 1-game map should stay near-silent, was " + thin.mapDelta());
    assertTrue(thick.mapDelta() > thin.mapDelta() * 3);
  }

  @Test
  void thePersonalMapTermIsCapped() {
    // A perfect record on a map must not be able to outweigh the draft.
    final String perfectMap = """
        {"ranked_matches":300,"ranked_wins":150,
         "maps":{"1311":{"matches":200,"wins":200}}}""";
    final RivalsWinOdds.Odds o =
        RivalsWinOdds.estimate(json(perfectMap), List.of(), "1311", 0, 0);
    assertTrue(o.mapDelta() <= 0.15001, "map term must stay capped, was " + o.mapDelta());
  }

  @Test
  void aPersonalMatchupNudgesButCannotDominate() {
    final RivalsWinOdds.Odds base =
        RivalsWinOdds.estimate(json(ODDS), 0, null, List.of(), null, 0, 0, 0);
    final RivalsWinOdds.Odds bad =
        RivalsWinOdds.estimate(json(ODDS), 0, null, List.of(1018), null, 0, 0, 0);
    assertTrue(bad.matchupDelta() < 0, "was " + bad.matchupDelta());
    assertTrue(bad.probability() < base.probability());
    assertEquals(30, bad.matchupSamples());
  }

  @Test
  void aTinyPersonalMatchupSampleBarelyCounts() {
    // 2W/7 vs 1036 is nearly noise; it must move far less than the 30-game cell.
    final RivalsWinOdds.Odds thin =
        RivalsWinOdds.estimate(json(ODDS), 0, null, List.of(1036), null, 0, 0, 0);
    final RivalsWinOdds.Odds thick =
        RivalsWinOdds.estimate(json(ODDS), 0, null, List.of(1018), null, 0, 0, 0);
    assertTrue(Math.abs(thin.matchupDelta()) < Math.abs(thick.matchupDelta()),
        "thin=" + thin.matchupDelta() + " thick=" + thick.matchupDelta());
  }

  @Test
  void thePersonalMatchupTermIsCapped() {
    // A player who has lost every game against a hero must not be able to swamp
    // the global draft and counter terms, however lopsided their record is.
    final String awful = """
        {"ranked_matches":300,"ranked_wins":150,
         "matchups":[{"hero_id":1018,"matches":200,"wins":0}]}""";
    final RivalsWinOdds.Odds o =
        RivalsWinOdds.estimate(json(awful), 0, null, List.of(1018), null, 0, 0, 0);
    assertTrue(o.matchupDelta() >= -0.30001,
        "personal matchup must stay capped, was " + o.matchupDelta());
  }

  @Test
  void personalMatchupsAreAveragedNotSummed() {
    final RivalsWinOdds.Odds one =
        RivalsWinOdds.estimate(json(ODDS), 0, null, List.of(1018), null, 0, 0, 0);
    final RivalsWinOdds.Odds six = RivalsWinOdds.estimate(json(ODDS), 0, null,
        List.of(1018, 1018, 1018, 1018, 1018, 1018), null, 0, 0, 0);
    assertEquals(one.matchupDelta(), six.matchupDelta(), 1e-9);
  }

  @Test
  void anUntrackedTeammateIsPricedFromRankWhenTheProfileIsMissing() {
    // No ranked record at all: rather than dropping the player, fall back to how
    // far their RS sits from their own team's mean.
    final RivalsWinOdds.Odds above =
        RivalsWinOdds.estimate(null, 0, null, List.of(), null, 4200, 4200, 4500);
    final RivalsWinOdds.Odds below =
        RivalsWinOdds.estimate(null, 0, null, List.of(), null, 4200, 4200, 3900);
    assertNotNull(above);
    assertNotNull(below);
    assertTrue(above.probability() > below.probability(),
        "a higher-ranked teammate should read better: "
            + above.probability() + " vs " + below.probability());
    // Nothing at all to go on -> no estimate rather than a made-up 50%.
    assertNull(RivalsWinOdds.estimate(null, 0, null, List.of(), null, 0, 0, 0));
  }

  @Test
  void soloRankAndTeamGapDoNotDoubleCount() {
    // A player exactly at their team's level gets no solo-rank contribution, so
    // the only rank effect left is the team-vs-team gap.
    final RivalsWinOdds.Odds atTeamLevel =
        RivalsWinOdds.estimate(json(ODDS), 0, null, List.of(), null, 4200, 4100, 4200);
    final RivalsWinOdds.Odds teamGapOnly =
        RivalsWinOdds.estimate(json(ODDS), 0, null, List.of(), null, 4200, 4100, 0);
    assertEquals(teamGapOnly.rankDelta(), atTeamLevel.rankDelta(), 1e-9);
  }

  @Test
  void aStrongerDraftRaisesTheEstimate() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    final RivalsWinOdds.Odds good = RivalsWinOdds.estimate(json(ODDS), 0,
        List.of(e[0], e[0], e[0]), List.of(e[1], e[1], e[1]), null, 0, 0);
    final RivalsWinOdds.Odds bad = RivalsWinOdds.estimate(json(ODDS), 0,
        List.of(e[1], e[1], e[1]), List.of(e[0], e[0], e[0]), null, 0, 0);
    assertTrue(good.draftDelta() > 0 && bad.draftDelta() < 0);
    assertTrue(good.probability() > bad.probability(),
        "good=" + good.probability() + " bad=" + bad.probability());
  }

  @Test
  void mirroredLineupsContributeNothing() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    final RivalsWinOdds.Odds o = RivalsWinOdds.estimate(json(ODDS), 0,
        List.of(e[0], e[1]), List.of(e[1], e[0]), null, 0, 0);
    assertEquals(0.0, o.draftDelta(), 1e-12);
  }

  @Test
  void draftIsSummedAcrossSlotsNotAveraged() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    // Each hero strength is a per-slot effect, so a lineup stacked in every role
    // must count more than a single favourable pick.
    final RivalsWinOdds.Odds one = RivalsWinOdds.estimate(
        json(ODDS), 0, List.of(e[0]), List.of(e[1]), null, 0, 0);
    final RivalsWinOdds.Odds six = RivalsWinOdds.estimate(json(ODDS), 0,
        List.of(e[0], e[0], e[0], e[0], e[0], e[0]),
        List.of(e[1], e[1], e[1], e[1], e[1], e[1]), null, 0, 0);
    assertEquals(6 * one.draftDelta(), six.draftDelta(), 1e-9);
  }

  @Test
  void unknownHeroesLeaveTheEstimateUntouched() {
    final RivalsWinOdds.Odds base =
        RivalsWinOdds.estimate(json(ODDS), List.of(), null, 0, 0);
    final RivalsWinOdds.Odds same = RivalsWinOdds.estimate(
        json(ODDS), 999999, List.of(999998), List.of(999999), null, 0, 0);
    assertEquals(base.probability(), same.probability(), 1e-9);
    assertEquals(0.0, same.draftDelta(), 1e-12);
    assertEquals(0.0, same.counterDelta(), 1e-12);
    assertEquals(0.0, same.matchupDelta(), 1e-12);
  }

  @Test
  void rankGapNudgesInTheRightDirectionAndStaysModest() {
    final RivalsWinOdds.Odds even =
        RivalsWinOdds.estimate(json(ODDS), List.of(), null, 4250, 4250);
    final RivalsWinOdds.Odds ahead =
        RivalsWinOdds.estimate(json(ODDS), List.of(), null, 4300, 4200);
    assertTrue(ahead.probability() > even.probability());
    // a 100 RS edge is worth single-digit percentage points, not a landslide
    assertTrue(ahead.probability() - even.probability() < 0.10,
        "delta was " + (ahead.probability() - even.probability()));
  }

  @Test
  void estimateStaysInsideTheHonestBand() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    final String perfect = """
        {"ranked_matches":200,"ranked_wins":200,"maps":{"9":{"matches":200,"wins":200}}}""";
    final RivalsWinOdds.Odds o = RivalsWinOdds.estimate(json(perfect), 0,
        List.of(e[0], e[0], e[0], e[0], e[0], e[0]),
        List.of(e[1], e[1], e[1], e[1], e[1], e[1]), "9", 9999, 1);
    assertTrue(o.probability() <= 0.95, "was " + o.probability());
    assertTrue(o.probability() >= 0.05);
  }

  @Test
  void teamEstimateSharesTheDraftInsteadOfCompoundingIt() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    final List<Integer> ours = List.of(e[0], e[0], e[0]);
    final List<Integer> theirs = List.of(e[1], e[1], e[1]);
    final RivalsWinOdds.Odds team = RivalsWinOdds.teamEstimate(ours, theirs, 0, 0);
    final RivalsWinOdds.Odds solo =
        RivalsWinOdds.estimate(json(ODDS), 0, ours, theirs, null, 0, 0);
    // Same shared draft term for the team as for any individual on it.
    assertEquals(solo.draftDelta(), team.draftDelta(), 1e-12);
    // A better draft lands above 50%, not miles above it.
    assertTrue(team.probability() > 0.5, "was " + team.probability());
    assertTrue(team.probability() < 0.95);
  }

  @Test
  void teamEstimateDefaultsToACoinFlipWithNoInformation() {
    final RivalsWinOdds.Odds o = RivalsWinOdds.teamEstimate(List.of(), List.of(), 0, 0);
    assertEquals(0.5, o.probability(), 1e-9);
  }

  @Test
  void teamEstimateCarriesNoPersonalFormTerm() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    final List<Integer> ours = List.of(e[1], e[1], e[1]);
    final List<Integer> theirs = List.of(e[0], e[0], e[0]);
    final RivalsWinOdds.Odds behind = RivalsWinOdds.teamEstimate(ours, theirs, 0, 0);
    assertTrue(behind.probability() < 0.5,
        "a worse draft must never read above 50% - was " + behind.percent());
    assertEquals(0.5, behind.baseline(), 1e-9);
  }

  @Test
  void teamAndPlayerRowsAgreeOnWhoIsAhead() {
    assumeTrue(RivalsGlobalStats.loaded());
    // The user-visible contract: if every row on a team is under 50%, the team
    // number must not claim the team is favoured.
    final int[] e = extremes();
    final List<Integer> ours = List.of(e[1], e[1], e[1], e[1], e[1], e[1]);
    final List<Integer> theirs = List.of(e[0], e[0], e[0], e[0], e[0], e[0]);
    final RivalsWinOdds.Odds team = RivalsWinOdds.teamEstimate(ours, theirs, 0, 0);
    final RivalsWinOdds.Odds row = RivalsWinOdds.heroPick(e[1], theirs);
    assertNotNull(row);
    assertTrue(row.percent() < 50.0, "row was " + row.percent());
    assertTrue(team.percent() < 50.0, "team was " + team.percent());
    // Summed across six slots, so the team reads further from 50 than any row.
    assertTrue(team.percent() < row.percent(),
        "team " + team.percent() + " should be more extreme than row " + row.percent());
  }

  @Test
  void aTrivialRankGapIsWorthAlmostNothing() {
    // 47 RS is barely one game's worth; it used to buy ~2.9pp at RS_SCALE 400.
    final RivalsWinOdds.Odds tiny =
        RivalsWinOdds.teamEstimate(List.of(), List.of(), 4339, 4292);
    assertEquals(51.0, tiny.percent(), 0.3);
    // Two divisions should matter, but only slightly.
    final RivalsWinOdds.Odds twoDivisions =
        RivalsWinOdds.teamEstimate(List.of(), List.of(), 4400, 4200);
    assertEquals(54.2, twoDivisions.percent(), 0.3);
  }

  @Test
  void renderLetsTheEmojiSupplyTheWholeNumber() {
    // The ai_NN emoji IS the number, so the text after it must be only ".N%" -
    // anything matching a digit before the dot means the score got printed twice.
    final RivalsWinOdds.Odds o = RivalsWinOdds.estimate(json(ODDS), List.of(), null, 0, 0);
    final String s = o.render();
    assertTrue(s.matches("^(<a?:ai_\\d+:\\d+>|\\*\\*\\d+\\*\\*)\\.\\d%$"), s);
    assertFalse(s.matches(".*>\\s*\\d.*"), "score duplicated after the emoji: " + s);
  }

  @Test
  void renderFloorsSoTheEmojiMatchesTheDecimalShown() {
    // 41.6% must render as ai_41 + ".6%" (= "41.6%"), never ai_42 + ".6%".
    for (final double p : new double[] {0.416, 0.419, 0.4999, 0.501, 0.05, 0.95}) {
      final var o = new RivalsWinOdds.Odds(p, 0.5, 0, 0, 0, 0, 0, 0);
      final String s = o.render();
      final var m = java.util.regex.Pattern
          .compile("ai_(\\d+):\\d+>\\.(\\d)%|\\*\\*(\\d+)\\*\\*\\.(\\d)%").matcher(s);
      assertTrue(m.find(), s);
      final int whole = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(3));
      final int tenth = Integer.parseInt(m.group(2) != null ? m.group(2) : m.group(4));
      assertEquals(o.percent(), whole + tenth / 10.0, 1e-9,
          "emoji+decimal must reconstruct the real percent, got " + s);
    }
  }

  @Test
  void percentIsRoundedToOneDecimal() {
    final RivalsWinOdds.Odds o = RivalsWinOdds.estimate(json(ODDS), List.of(), null, 0, 0);
    assertEquals(Math.round(o.probability() * 1000) / 10.0, o.percent(), 1e-9);
  }

  @Test
  void meanRsAndHeroesReadTheRightCamp() {
    final JsonArray players = JsonParser.parseString("""
        [{"uid":"a","camp":1,"hero_id":11,"rs_total":4300},
         {"uid":"b","camp":1,"hero_id":12,"rs_total":4200},
         {"uid":"c","camp":0,"hero_id":21,"rs_total":4000}]""").getAsJsonArray();
    assertEquals(4250, RivalsWinOdds.meanRs(players, 1), 1e-9);
    assertEquals(4000, RivalsWinOdds.meanRs(players, 0), 1e-9);
    assertEquals(List.of(11, 12), RivalsWinOdds.heroesOn(players, 1));
    assertEquals(List.of(21), RivalsWinOdds.heroesOn(players, 0));
    assertEquals(0, RivalsWinOdds.meanRs(new JsonArray(), 1), 1e-9);
  }

  @Test
  void logitAndSigmoidRoundTrip() {
    for (final double p : new double[] {0.1, 0.37, 0.5, 0.8}) {
      assertEquals(p, RivalsWinOdds.sigmoid(RivalsWinOdds.logit(p)), 1e-9);
    }
  }
}
