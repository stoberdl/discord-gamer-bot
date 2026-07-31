package com.projects.rivals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Exercises the global hero table against the real {@code data/} file, because
 * the point of that file is that it is real. Assertions are structural - actual
 * strengths shift every time the weekly pull runs, so nothing here pins a number
 * that a balance patch is allowed to move.
 */
class RivalsGlobalStatsTest {

  /** Strongest and weakest hero ids in the current table. */
  private static int[] extremes() {
    int best = 0;
    int worst = 0;
    double hi = Double.NEGATIVE_INFINITY;
    double lo = Double.POSITIVE_INFINITY;
    // Hero ids are 4-5 digit, 10xx / 105xx; scan the plausible space.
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
  void theTableLoads() {
    assumeTrue(RivalsGlobalStats.loaded(),
        "data/rivals_global_stats.json absent - run scripts/fetch-rivals-global-stats.js");
    assertTrue(RivalsGlobalStats.season() > 0, "season should be known");
    assertTrue(RivalsGlobalStats.fetchedAt() > 0, "fetch time should be known");
  }

  @Test
  void unknownHeroesAreExactlyAverage() {
    // A brand-new hero must degrade to "no opinion", never blow up the estimate.
    assertEquals(0.0, RivalsGlobalStats.strength(999999), 1e-12);
    assertEquals(0.0, RivalsGlobalStats.interaction(999999, 888888), 1e-12);
    assertEquals(0.0, RivalsGlobalStats.counterDelta(999999, List.of(1011)), 1e-12);
  }

  @Test
  void strengthsAreCentredAndModest() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    // Real spread, but nobody is a 90% win rate hero: the whole range is small.
    assertTrue(RivalsGlobalStats.strength(e[0]) > 0, "best hero should be above average");
    assertTrue(RivalsGlobalStats.strength(e[1]) < 0, "worst hero should be below average");
    assertTrue(RivalsGlobalStats.strength(e[0]) < 1.5,
        "a hero worth >1.5 logits would be a data bug, was "
            + RivalsGlobalStats.strength(e[0]));
  }

  @Test
  void interactionIsAntisymmetric() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    final double ab = RivalsGlobalStats.interaction(e[0], e[1]);
    final double ba = RivalsGlobalStats.interaction(e[1], e[0]);
    // The residual is a zero-sum duel term: what one hero gains the other loses.
    assertEquals(ab, -ba, 1e-4, "interaction should be antisymmetric");
  }

  @Test
  void draftDeltaSumsBothLineups() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    final int best = e[0];
    final int worst = e[1];

    // Mirror lineups cancel exactly.
    assertEquals(0.0,
        RivalsGlobalStats.draftDelta(List.of(best, worst), List.of(best, worst)), 1e-12);

    // Six of the best against six of the worst is six times one-vs-one, because
    // strengths are per-slot effects and slots add.
    final double one = RivalsGlobalStats.draftDelta(List.of(best), List.of(worst));
    final double six = RivalsGlobalStats.draftDelta(
        List.of(best, best, best, best, best, best),
        List.of(worst, worst, worst, worst, worst, worst));
    assertEquals(6 * one, six, 1e-9);
    assertTrue(one > 0, "best-vs-worst should favour us");
  }

  @Test
  void draftDeltaToleratesNullsAndUnknowns() {
    assertEquals(0.0, RivalsGlobalStats.draftDelta(null, null), 1e-12);
    assertEquals(0.0, RivalsGlobalStats.draftDelta(List.of(999999), List.of(888888)), 1e-12);
  }

  @Test
  void counterDeltaAveragesRatherThanSums() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    final int ours = e[0];
    final int them = e[1];
    final double one = RivalsGlobalStats.counterDelta(ours, List.of(them));
    final double six = RivalsGlobalStats.counterDelta(
        ours, List.of(them, them, them, them, them, them));
    // One player duels one or two opponents, not all six - facing the same hero
    // six times must not six-times the counter term.
    assertEquals(one, six, 1e-9);
  }

  @Test
  void counterDeltaIgnoresTheMirror() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    // A hero facing itself is a 50/50 by construction and carries no information.
    assertEquals(0.0, RivalsGlobalStats.counterDelta(e[0], List.of(e[0])), 1e-12);
  }

  @Test
  void counterIsMuchSmallerThanStrength() {
    assumeTrue(RivalsGlobalStats.loaded());
    final int[] e = extremes();
    // The headline finding: hero strength dominates counter-picking. If this ever
    // flips, the model's whole premise needs revisiting.
    final double strengthGap =
        Math.abs(RivalsGlobalStats.strength(e[0]) - RivalsGlobalStats.strength(e[1]));
    final double counter = Math.abs(RivalsGlobalStats.interaction(e[0], e[1]));
    assertTrue(strengthGap > counter,
        "strength gap " + strengthGap + " should dwarf counter " + counter);
  }
}
