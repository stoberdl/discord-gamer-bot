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
  void mapsContributeExactlyNothingHoweverWellSampled() {
    final RivalsWinOdds.Odds none =
        RivalsWinOdds.estimate(json(ODDS), List.of(), null, 0, 0);
    for (final String map : new String[] {"1311", "1245"}) {
      final RivalsWinOdds.Odds withMap =
          RivalsWinOdds.estimate(json(ODDS), List.of(), map, 0, 0);
      assertEquals(0.0, withMap.mapDelta(), 1e-12, "map " + map + " must be inert");
      assertEquals(none.probability(), withMap.probability(), 1e-12);
    }
    assertEquals(40, RivalsWinOdds.estimate(json(ODDS), List.of(), "1311", 0, 0)
        .mapSamples());
    assertEquals(1, RivalsWinOdds.estimate(json(ODDS), List.of(), "1245", 0, 0)
        .mapSamples());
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
    final RivalsWinOdds.Odds team =
        RivalsWinOdds.teamEstimate(0.5, ours, theirs, 0, 0);
    final RivalsWinOdds.Odds solo =
        RivalsWinOdds.estimate(json(ODDS), 0, ours, theirs, null, 0, 0);
    // Same shared draft term for the team as for any individual on it.
    assertEquals(solo.draftDelta(), team.draftDelta(), 1e-12);
    assertTrue(team.probability() > 0.5, "was " + team.probability());
    assertTrue(team.probability() < 0.95);
  }

  @Test
  void teamEstimateDefaultsToACoinFlipWithNoInformation() {
    final RivalsWinOdds.Odds o = RivalsWinOdds.teamEstimate(0.5, List.of(), List.of(), 0, 0);
    assertEquals(0.5, o.probability(), 1e-9);
    final RivalsWinOdds.Odds zero =
        RivalsWinOdds.teamEstimate(0, List.of(), List.of(), 0, 0);
    assertEquals(0.5, zero.probability(), 1e-9, "a zero baseline must not become logit(0)");
  }

  @Test
  void teamEstimateTracksTheTeamsSkill() {
    final RivalsWinOdds.Odds weak =
        RivalsWinOdds.teamEstimate(0.40, List.of(), List.of(), 0, 0);
    final RivalsWinOdds.Odds strong =
        RivalsWinOdds.teamEstimate(0.60, List.of(), List.of(), 0, 0);
    assertTrue(strong.probability() > weak.probability());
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
      final var o = new RivalsWinOdds.Odds(p, 0.5, 0, 0, 0, 0, 0);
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
