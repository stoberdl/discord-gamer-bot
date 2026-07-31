package com.projects.rivals;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Global Marvel Rivals hero statistics, pulled from rivalsmeta over millions of
 * games by {@code scripts/fetch-rivals-global-stats.js}.
 *
 * <h2>Why this replaced per-player matchup history</h2>
 *
 * The estimator used to learn "how do you do against Hulk" from the tracked
 * player's own record - typically 2 to 5 games. The sampling noise on 5 games is
 * about +/-22 percentage points, which swamps any real effect; the old model was
 * mostly fitting coin flips. This table answers the same question from ~47M
 * hero-vs-hero pairings, so the per-player term is not merely improved, it is
 * unnecessary.
 *
 * A hero-vs-hero win rate splits into two very unequal parts:
 *
 * <pre>
 *   logit(WR[a vs b])  =  strength[a] - strength[b]  +  interaction[a][b]
 *
 *   strength     sd 0.145 logit  (3.6 pp)   <- how good the hero simply is
 *   interaction  sd 0.053 logit  (1.3 pp)   <- the genuine counter-pick effect
 * </pre>
 *
 * Hero strength alone explains <b>95%</b> of the variance in the matchup matrix.
 * The popular mental model - that lineups are rock-paper-scissors - is mostly
 * wrong: what matters about the enemy team is overwhelmingly how strong their
 * heroes are in general, not whether they happen to counter your pick. Both
 * terms are kept, but do not expect the interaction to move much.
 *
 * <p><b>Maps carry nothing.</b> The same pull covers 55 heroes x 16 maps over
 * 4.5M games: the map main effect is 0.28 pp and the hero x map interaction is
 * 0.44 pp, both indistinguishable from noise. That is why no map data is stored
 * here and why {@link RivalsWinOdds} holds its map term inert.
 *
 * <p>Missing heroes and missing cells return 0, so an unseen or brand-new hero
 * degrades to "perfectly average" rather than blowing up the estimate.
 */
public final class RivalsGlobalStats {

  private static final Logger logger = LoggerFactory.getLogger(RivalsGlobalStats.class);

  private static final Path FILE =
      Paths.get(AppPaths.PROJECT_DIR, "data/rivals_global_stats.json");
  private static final Path SCRIPT =
      Paths.get(AppPaths.PROJECT_DIR, "scripts/fetch-rivals-global-stats.js");

  /**
   * Refresh window. Balance patches move these numbers; individual days do not,
   * so anything inside a week is wasted requests. The exact deadline is drawn
   * once per load from this range rather than re-rolled on every check - re-
   * rolling would bias the effective wait toward the low end, because the first
   * check to clear a fresh draw wins.
   */
  private static final long REFRESH_MIN_DAYS = 5;
  private static final long REFRESH_MAX_DAYS = 7;

  private static final Map<Integer, Double> strength = new HashMap<>();
  private static final Map<Integer, Map<Integer, Double>> interaction = new HashMap<>();
  private static final AtomicBoolean refreshing = new AtomicBoolean(false);

  private static boolean loaded;
  private static long fetchedAt;
  private static int season;
  private static long refreshAfter;

  private RivalsGlobalStats() {}

  /** Reads the data file. Safe to call repeatedly; only the first does work. */
  public static synchronized void init() {
    if (loaded) {
      return;
    }
    reload();
  }

  /** Forces a re-read of the data file. Package-private hook for tests. */
  static synchronized void reload() {
    strength.clear();
    interaction.clear();
    loaded = false;
    fetchedAt = 0;
    season = 0;
    if (!Files.exists(FILE)) {
      logger.warn("Rivals global stats: {} missing - run scripts/fetch-rivals-global-stats.js",
          FILE);
      return;
    }
    try {
      final JsonObject root = JsonParser
          .parseString(Files.readString(FILE, StandardCharsets.UTF_8)).getAsJsonObject();
      fetchedAt = optLong(root, "fetched_at");
      season = (int) optLong(root, "season");

      if (root.has("heroes") && root.get("heroes").isJsonObject()) {
        for (final var e : root.getAsJsonObject("heroes").entrySet()) {
          final Integer id = parseId(e.getKey());
          if (id != null && e.getValue().isJsonObject()) {
            strength.put(id, optDouble(e.getValue().getAsJsonObject(), "strength"));
          }
        }
      }
      if (root.has("matchups") && root.get("matchups").isJsonObject()) {
        for (final var row : root.getAsJsonObject("matchups").entrySet()) {
          final Integer a = parseId(row.getKey());
          if (a == null || !row.getValue().isJsonObject()) {
            continue;
          }
          final Map<Integer, Double> inner = new HashMap<>();
          for (final var cell : row.getValue().getAsJsonObject().entrySet()) {
            final Integer b = parseId(cell.getKey());
            if (b != null && cell.getValue().isJsonObject()) {
              inner.put(b, optDouble(cell.getValue().getAsJsonObject(), "i"));
            }
          }
          interaction.put(a, inner);
        }
      }
      loaded = !strength.isEmpty();
      // Draw this load's deadline once - see REFRESH_MIN_DAYS. Uses the tracker's
      // shared ranged-RNG helper so every "somewhere between X and Y" in the
      // rivals code means the same thing.
      refreshAfter = fetchedAt + RivalsMatchTracker
          .between(REFRESH_MIN_DAYS * 86400, REFRESH_MAX_DAYS * 86400);
      logger.info("Rivals global stats: season {}, {} heroes, {} matchup rows, "
          + "fetched {}, next refresh after {}",
          season, strength.size(), interaction.size(), fetchedAt, refreshAfter);
    } catch (final Exception e) {
      logger.warn("Rivals global stats: could not read {}: {}", FILE, e.toString());
    }
  }

  /**
   * Re-pulls the data file if this load's jittered deadline has passed. Cheap to
   * call on every poll cycle - it is a clock comparison until the week is up.
   * The fetch runs on a virtual thread because it is two HTTPS round trips.
   */
  public static void refreshIfStale() {
    init();
    if (fetchedAt > 0 && System.currentTimeMillis() / 1000 < refreshAfter) {
      return;
    }
    if (!refreshing.compareAndSet(false, true)) {
      return;
    }
    Thread.startVirtualThread(() -> {
      try {
        logger.info("Rivals global stats: refreshing from rivalsmeta");
        final Process p = new ProcessBuilder(List.of("node", SCRIPT.toString()))
            .directory(new File(AppPaths.PROJECT_DIR))
            .redirectErrorStream(true)
            .start();
        final String out = new String(p.getInputStream().readAllBytes(),
            StandardCharsets.UTF_8);
        if (p.waitFor() == 0) {
          reload();
          logger.info("Rivals global stats: refreshed - {}", out.strip());
        } else {
          // Keep serving the stale table; a week-old meta beats no meta.
          logger.warn("Rivals global stats: refresh failed - {}", out.strip());
          refreshAfter = System.currentTimeMillis() / 1000 + 6 * 3600;
        }
      } catch (final Exception e) {
        logger.warn("Rivals global stats: refresh error: {}", e.toString());
        refreshAfter = System.currentTimeMillis() / 1000 + 6 * 3600;
      } finally {
        refreshing.set(false);
      }
    });
  }

  /** True once a usable table is in memory. */
  public static boolean loaded() {
    init();
    return loaded;
  }

  /** Epoch seconds the table was pulled, or 0. */
  public static long fetchedAt() {
    init();
    return fetchedAt;
  }

  /** Season the table describes, or 0. */
  public static int season() {
    init();
    return season;
  }

  /**
   * How much stronger than an average hero this one is, in logits. Positive is
   * better. Unknown heroes are treated as exactly average.
   */
  public static double strength(final int heroId) {
    init();
    return strength.getOrDefault(heroId, 0.0);
  }

  /**
   * The counter-pick residual for {@code ours} facing {@code theirs}, in logits -
   * what is left once both heroes' general strength is removed. Antisymmetric by
   * construction. Typically tiny (sd 0.053); the biggest pair in the game is
   * about 0.25.
   */
  public static double interaction(final int ours, final int theirs) {
    init();
    final Map<Integer, Double> row = interaction.get(ours);
    return row == null ? 0.0 : row.getOrDefault(theirs, 0.0);
  }

  /**
   * Draft advantage in logits: the summed strength of our lineup minus theirs.
   *
   * <p>Summed rather than averaged, and that is deliberate. Each hero's strength
   * is fitted from head-to-head games in which the other ten players are
   * effectively random, so it already means "the effect of ONE slot being this
   * hero". Six such slots therefore add. (Averaging would answer a different
   * question - "how strong is the typical hero here" - and would understate a
   * lineup that is stacked across every role.)
   *
   * <p>Sanity check on real drafts: across the cached boards the realised gap
   * runs about 0.5 logits rms, i.e. roughly a 13 pp swing, with the largest seen
   * at 0.8. That is big but not absurd for a full 6v6 draft difference.
   */
  public static double draftDelta(final List<Integer> ourHeroes,
      final List<Integer> enemyHeroes) {
    init();
    double d = 0;
    if (ourHeroes != null) {
      for (final int h : ourHeroes) {
        d += strength(h);
      }
    }
    if (enemyHeroes != null) {
      for (final int h : enemyHeroes) {
        d -= strength(h);
      }
    }
    return d;
  }

  /**
   * Mean counter-pick residual for one player's hero against the enemy lineup.
   *
   * <p>Averaged, not summed, because this is one player's duel exposure: they
   * meaningfully contest one or two opponents, not all six at once. Summing six
   * residuals would claim a confidence the single pick cannot carry.
   */
  public static double counterDelta(final int ourHero, final List<Integer> enemyHeroes) {
    init();
    if (enemyHeroes == null || enemyHeroes.isEmpty() || ourHero <= 0) {
      return 0;
    }
    double sum = 0;
    int n = 0;
    for (final int e : enemyHeroes) {
      if (e <= 0 || e == ourHero) {
        continue;
      }
      sum += interaction(ourHero, e);
      n++;
    }
    return n > 0 ? sum / n : 0;
  }

  private static Integer parseId(final String s) {
    try {
      return Integer.valueOf(s.trim());
    } catch (final NumberFormatException e) {
      return null;
    }
  }

  private static long optLong(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsLong() : 0;
  }

  private static double optDouble(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsDouble() : 0;
  }
}
