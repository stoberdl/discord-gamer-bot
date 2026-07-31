package com.projects.rivals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.Test;

class RivalsWinOddsTest {

  private static JsonObject json(final String s) {
    return JsonParser.parseString(s).getAsJsonObject();
  }

  
  private static final String ODDS = """
      {"ranked_matches":60,"ranked_wins":37,
       "matchups":[{"hero_id":1018,"matches":30,"wins":9},
                   {"hero_id":1036,"matches":7,"wins":2},
                   {"hero_id":1063,"matches":9,"wins":4}],
       "maps":{"1245":{"matches":1,"wins":1},
               "1311":{"matches":40,"wins":34}}}""";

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
    assertEquals(38.0 / 48.0, RivalsWinOdds.shrink(34, 40, 0.5, 8), 1e-9);
  }

  @Test
  void aOneGameMapIsNearlyInert() {
    final RivalsWinOdds.Odds withMap =
        RivalsWinOdds.estimate(json(ODDS), List.of(), "1245", 0, 0);
    assertNotNull(withMap);
    assertTrue(Math.abs(withMap.mapDelta()) < 0.25,
        "1-game map should barely move the estimate, was " + withMap.mapDelta());
    assertEquals(1, withMap.mapSamples());
  }

  @Test
  void aWellSampledMapActuallyMovesTheEstimate() {
    final RivalsWinOdds.Odds thin =
        RivalsWinOdds.estimate(json(ODDS), List.of(), "1245", 0, 0);
    final RivalsWinOdds.Odds thick =
        RivalsWinOdds.estimate(json(ODDS), List.of(), "1311", 0, 0);
    assertTrue(thick.mapDelta() > thin.mapDelta() * 2,
        "thick=" + thick.mapDelta() + " thin=" + thin.mapDelta());
    assertTrue(thick.probability() > thin.probability());
  }

  @Test
  void badMatchupsDragTheEstimateDown() {
    final RivalsWinOdds.Odds base = RivalsWinOdds.estimate(json(ODDS), List.of(), null, 0, 0);
    final RivalsWinOdds.Odds bad =
        RivalsWinOdds.estimate(json(ODDS), List.of(1018), null, 0, 0);
    assertTrue(bad.probability() < base.probability(),
        "bad=" + bad.probability() + " base=" + base.probability());
    assertTrue(bad.matchupDelta() < 0);
  }

  @Test
  void unseenEnemyHeroesContributeNothing() {
    final RivalsWinOdds.Odds base = RivalsWinOdds.estimate(json(ODDS), List.of(), null, 0, 0);
    final RivalsWinOdds.Odds same =
        RivalsWinOdds.estimate(json(ODDS), List.of(9999), null, 0, 0);
    assertEquals(base.probability(), same.probability(), 1e-9);
    assertEquals(0, same.matchupSamples());
  }

  @Test
  void sixEnemiesAreAveragedNotSummed() {
    final RivalsWinOdds.Odds one =
        RivalsWinOdds.estimate(json(ODDS), List.of(1018), null, 0, 0);
    final RivalsWinOdds.Odds six = RivalsWinOdds.estimate(
        json(ODDS), List.of(1018, 1018, 1018, 1018, 1018, 1018), null, 0, 0);
    assertEquals(one.matchupDelta(), six.matchupDelta(), 1e-9);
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
    final String lopsided = """
[text kept private]
""";
    final RivalsWinOdds.Odds o =
        RivalsWinOdds.estimate(json(lopsided), List.of(1), "9", 9999, 1);
    assertTrue(o.probability() <= 0.95, "was " + o.probability());
    assertTrue(o.probability() >= 0.05);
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
