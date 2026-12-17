package com.projects.league;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * dpm.lol-style 0-100 per-game impact score, computed programmatically (no model call).
 *
 * <p>Each of the 10 players is scored on eight signals - kill participation, team damage
 * share, damage per gold, deaths per minute (inverted), gold+xp lead vs role opponent at
 * 14 min, cs per minute, vision per minute, and objective damage per minute. Each signal
 * blends the player's rank within the lobby with how far ahead the raw value actually is
 * (min-max within the lobby), so a 42% damage share beats a 31% one by more than "one
 * rank". Signals are combined with role-specific weights (supports on vision/KP, junglers
 * on objectives, carries on damage), solo deaths subtract up to 6 points, winning nudges
 * the blend by ±5, and a sigmoid maps it to 0-100 - stretched so a dominant (not literally
 * perfect) game hits 100.
 *
 * <p>Tuned on ~90 saved lobbies: mean ~52, winners ~67, losers ~36, 90+ in ~8% of
 * performances, 100 in ~1%. A hard-carried loss outscores a carried win; nuclear smurf
 * games (25/1, 37/3) land 98-100.
 */
public final class ImpactScore {
  private static final Logger logger = LoggerFactory.getLogger(ImpactScore.class);

  /** Outcome anchor: winning shifts the blended performance by this much (±). */
  private static final double WIN_BONUS = 0.05;
  /** Sigmoid steepness mapping blended performance to 0-100. */
  private static final double SLOPE = 5.5;
  /** Penalty per solo death, capped. */
  private static final double SOLO_DEATH_PENALTY = 0.02;
  private static final double SOLO_DEATH_CAP = 0.06;
  /** Per-signal blend of lobby rank vs raw-value dominance (min-max within lobby). */
  private static final double PCT_WEIGHT = 0.5;
  private static final double MAG_WEIGHT = 0.5;
  /** Raw perf that maps to 100 - a dominant game, not a literally perfect one. */
  private static final double HI_RAW = 0.92;
  /** Worst attainable raw perf (lobby bottom, max penalties, loss) - maps to 0. */
  private static final double LO_RAW = -0.085;

  /** Signal order: kp, dmg, eff, deaths, lane, cs, vis, obj. */
  private static final Map<String, double[]> ROLE_WEIGHTS = Map.of(
      "TOP", new double[] {.12, .20, .10, .18, .16, .09, .05, .10},
      "JUNGLE", new double[] {.20, .13, .08, .18, .12, .07, .07, .15},
      "MIDDLE", new double[] {.14, .22, .10, .18, .15, .08, .05, .08},
      "BOTTOM", new double[] {.13, .24, .10, .18, .14, .09, .04, .08},
      "UTILITY", new double[] {.24, .11, .06, .20, .13, .02, .14, .10});
  private static final double[] DEFAULT_WEIGHTS =
      {.15, .18, .09, .18, .13, .08, .07, .12};

  /** Game modes that get an impact score. */
  static final Set<String> SCORED_MODES = Set.of("CLASSIC", "SWIFTPLAY");

  /** A player's computed score. */
  public record PlayerScore(String name, String champion, int score) {}

  
  static final int MAX_ADJUST = 15;

  /** The coach's nudge for one player (already clamped to +-{@link #MAX_ADJUST}) and why. */
  public record Adjust(int delta, String reason) {}

  /** Adjustment-map key for a champion: lowercase letters and digits only. */
  static String champKey(final String champion) {
    return champion == null ? ""
        : champion.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
  }

  /** Clamps a coach delta to +-{@link #MAX_ADJUST}. */
  static int clampAdjust(final int delta) {
    return Math.max(-MAX_ADJUST, Math.min(MAX_ADJUST, delta));
  }

  /** Base score plus the coach delta, kept inside 0-100. */
  static int finalScore(final int base, final Adjust adjust) {
    final int d = adjust == null ? 0 : clampAdjust(adjust.delta());
    return Math.max(0, Math.min(100, base + d));
  }

  /**
   * The scores a card shows: each base score with the coach's adjustment for that champion
   * applied ({@link #finalScore}). Players the coach skipped keep their base score.
   */
  public static List<PlayerScore> adjusted(final List<PlayerScore> base,
      final Map<String, Adjust> adjust) {
    final List<PlayerScore> out = new ArrayList<>();
    for (final PlayerScore s : base) {
      out.add(new PlayerScore(s.name(), s.champion(),
          finalScore(s.score(), adjust == null ? null : adjust.get(champKey(s.champion())))));
    }
    return out;
  }

  private ImpactScore() {}

  /**
   * Scores the tracked players of a match. Returns an empty list for non-CLASSIC
   * modes or on any parse failure (the analysis posts fine without scores).
   *
   * @param trackedPlayerNames display names, "Name (Champion)" format accepted
   */
  public static List<PlayerScore> scoreTracked(final String matchDataJson,
      final String timelineJson, final List<String> trackedPlayerNames) {
    final Set<String> tracked = baseNames(trackedPlayerNames);
    final List<PlayerScore> out = new ArrayList<>();
    for (final PlayerScore s : scoreAll(matchDataJson, timelineJson)) {
      if (tracked.contains(s.name())) {
        out.add(s);
      }
    }
    return out;
  }

  /**
   * Scores every player in the lobby. Returns an empty list for non-CLASSIC modes
   * or on any parse failure.
   */
  public static List<PlayerScore> scoreAll(final String matchDataJson,
      final String timelineJson) {
    try {
      final JsonObject info = com.google.gson.JsonParser.parseString(matchDataJson)
          .getAsJsonObject().getAsJsonObject("info");
      if (!SCORED_MODES.contains(str(info, "gameMode"))) {
        return List.of();
      }
      final Map<Integer, double[]> signals = new HashMap<>();
      final Map<Integer, JsonObject> byId = MatchDigest.participantsById(matchDataJson);
      final double minutes = Math.max(1, num(info, "gameDuration")) / 60.0;

      // team totals
      final Map<Integer, Double> teamKills = new HashMap<>();
      final Map<Integer, Double> teamDmg = new HashMap<>();
      for (final JsonObject p : byId.values()) {
        teamKills.merge((int) num(p, "teamId"), num(p, "kills"), Double::sum);
        teamDmg.merge((int) num(p, "teamId"),
            num(p, "totalDamageDealtToChampions"), Double::sum);
      }

      // solo deaths per participant from the timeline
      final Map<Integer, Integer> soloDeaths = new HashMap<>();
      final JsonArray frames = MatchDigest.timelineFrames(timelineJson);
      if (frames != null) {
        for (final JsonElement frameEl : frames) {
          final JsonArray events = frameEl.getAsJsonObject().getAsJsonArray("events");
          if (events == null) {
            continue;
          }
          for (final JsonElement el : events) {
            final JsonObject e = el.getAsJsonObject();
            if ("CHAMPION_KILL".equals(str(e, "type"))) {
              final JsonArray assists = e.getAsJsonArray("assistingParticipantIds");
              if (assists == null || assists.isEmpty()) {
                soloDeaths.merge((int) num(e, "victimId"), 1, Integer::sum);
              }
            }
          }
        }
      }

      // lane lead (gold + 0.7*xp vs role opponent) at 14 min or last frame
      final Map<Integer, Double> laneLead = new HashMap<>();
      if (frames != null && frames.size() > 1) {
        final JsonObject pf = frames.get(Math.min(14, frames.size() - 1))
            .getAsJsonObject().getAsJsonObject("participantFrames");
        for (final JsonObject p : byId.values()) {
          final JsonObject opp = roleOpponent(byId, p);
          if (opp == null || pf == null) {
            continue;
          }
          final JsonObject a = pf.getAsJsonObject(String.valueOf((int) num(p, "participantId")));
          final JsonObject b = pf.getAsJsonObject(String.valueOf((int) num(opp, "participantId")));
          if (a != null && b != null) {
            laneLead.put((int) num(p, "participantId"),
                (num(a, "totalGold") - num(b, "totalGold"))
                    + 0.7 * (num(a, "xp") - num(b, "xp")));
          }
        }
      }

      for (final JsonObject p : byId.values()) {
        final int pid = (int) num(p, "participantId");
        final int tid = (int) num(p, "teamId");
        signals.put(pid, new double[] {
            (num(p, "kills") + num(p, "assists")) / Math.max(1, teamKills.getOrDefault(tid, 1.0)),
            num(p, "totalDamageDealtToChampions") / Math.max(1, teamDmg.getOrDefault(tid, 1.0)),
            num(p, "totalDamageDealtToChampions") / Math.max(1, num(p, "goldEarned")),
            num(p, "deaths") / minutes,
            laneLead.getOrDefault(pid, 0.0),
            (num(p, "totalMinionsKilled") + num(p, "neutralMinionsKilled")) / minutes,
            num(p, "visionScore") / minutes,
            num(p, "damageDealtToObjectives") / minutes,
        });
      }

      // per-signal lobby min/max for the magnitude half of the blend
      final int nsig = DEFAULT_WEIGHTS.length;
      final double[] sigMin = new double[nsig];
      final double[] sigMax = new double[nsig];
      java.util.Arrays.fill(sigMin, Double.MAX_VALUE);
      java.util.Arrays.fill(sigMax, -Double.MAX_VALUE);
      for (final double[] row : signals.values()) {
        for (int s = 0; s < nsig; s++) {
          sigMin[s] = Math.min(sigMin[s], row[s]);
          sigMax[s] = Math.max(sigMax[s], row[s]);
        }
      }

      final List<PlayerScore> out = new ArrayList<>();
      for (final JsonObject p : byId.values()) {
        final int pid = (int) num(p, "participantId");
        final double[] w = ROLE_WEIGHTS.getOrDefault(str(p, "teamPosition"), DEFAULT_WEIGHTS);
        double comp = 0;
        double wsum = 0;
        for (int s = 0; s < w.length; s++) {
          final boolean invert = s == 3; // deaths: fewer is better
          final double v = signals.get(pid)[s];
          comp += w[s] * (PCT_WEIGHT * percentile(signals, s, v, invert)
              + MAG_WEIGHT * minmax(sigMin[s], sigMax[s], v, invert));
          wsum += w[s];
        }
        double perf = comp / wsum;
        perf -= Math.min(SOLO_DEATH_CAP,
            SOLO_DEATH_PENALTY * soloDeaths.getOrDefault(pid, 0));
        final boolean win = p.has("win") && p.get("win").getAsBoolean();
        final double raw = perf + (win ? WIN_BONUS : -WIN_BONUS);
        // stretch the sigmoid so [LO_RAW, HI_RAW] covers the full 0-100, clamped
        final double stretched = (sigmoid(raw) - sigmoid(LO_RAW))
            / (sigmoid(HI_RAW) - sigmoid(LO_RAW)) * 100;
        final int score = (int) Math.max(0, Math.min(100, Math.round(stretched)));
        out.add(new PlayerScore(str(p, "riotIdGameName"), str(p, "championName"), score));
      }
      return out;
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] impact score failed", e);
      return List.of();
    }
  }

  /**
   * Decorates the analysis with AI scores: each tracked player's coaching header
   * ("**Name - Champion**") gets " - AI Score: <emoji>" appended (players whose
   * header can't be found get a score line at the bottom), and every champion
   * mentioned inside the Summary section gets that player's score emoji appended
   * inline. Returns the analysis unchanged when nothing could be scored
   * (non-CLASSIC, parse failure).
   */
  public static String decorate(final String analysis, final String matchDataJson,
      final String timelineJson, final List<String> trackedPlayerNames) {
    final List<PlayerScore> all = scoreAll(matchDataJson, timelineJson);
    if (all.isEmpty()) {
      return analysis;
    }
    final Set<String> tracked = baseNames(trackedPlayerNames);
    final List<PlayerScore> headerScores = new ArrayList<>();
    for (final PlayerScore s : all) {
      if (tracked.contains(s.name())) {
        headerScores.add(s);
      }
    }
    if (headerScores.isEmpty()) {
      return analysis;
    }
    return decorate(analysis, headerScores, all);
  }

  /** Testable core, headers only (summary mentions tagged with the same scores). */
  static String decorate(final String analysis, final List<PlayerScore> scores) {
    return decorate(analysis, scores, scores);
  }

  /** Testable core of {@link #decorate(String, String, String, List)}. */
  static String decorate(final String analysis, final List<PlayerScore> headerScores,
      final List<PlayerScore> allScores) {
    // summary first so appended fallback lines can't be mistaken for summary prose
    final String[] lines = tagSummaryChampions(analysis, allScores).split("\n", -1);
    final List<PlayerScore> unplaced = new ArrayList<>(headerScores);
    for (int i = 0; i < lines.length; i++) {
      if (!stripHeadingPrefix(lines[i]).startsWith("**")) {
        continue; // only bold header lines (tolerating a stray leading # or ##)
      }
      final String lower = lines[i].toLowerCase(java.util.Locale.US);
      for (final var it = unplaced.iterator(); it.hasNext(); ) {
        final PlayerScore s = it.next();
        if (lower.contains(s.name().toLowerCase(java.util.Locale.US))) {
          lines[i] = lines[i].stripTrailing() + " - AI Score: " + scoreTag(s.score());
          it.remove();
          break;
        }
      }
    }
    final StringBuilder sb = new StringBuilder(String.join("\n", lines));
    for (final PlayerScore s : unplaced) {
      sb.append('\n').append(s.name()).append(" (").append(s.champion())
          .append(") - AI Score: ").append(scoreTag(s.score()));
    }
    return sb.toString();
  }

  /**
   * Appends the score emoji after every champion mention inside the Summary section
   * (from the "**Summary**" header up to the next bold header). Champions picked by
   * both teams are skipped since a mention would be ambiguous.
   */
  private static String tagSummaryChampions(final String analysis,
      final List<PlayerScore> scores) {
    final String[] lines = analysis.split("\n", -1);
    int start = -1;
    int end = lines.length;
    for (int i = 0; i < lines.length; i++) {
      final String t = stripHeadingPrefix(lines[i]);
      if (start < 0) {
        if (t.regionMatches(true, 0, "**summary", 0, 9)
            || t.regionMatches(true, 0, "summary", 0, 7) && t.length() < 12) {
          start = i + 1;
        }
      } else if (t.startsWith("**")) {
        end = i;
        break;
      }
    }
    if (start < 0) {
      return analysis;
    }

    final Map<String, String> tagByChampion = new java.util.LinkedHashMap<>();
    final Set<String> dupes = new HashSet<>();
    for (final PlayerScore s : scores) {
      if (tagByChampion.put(s.champion(), scoreTag(s.score())) != null) {
        dupes.add(s.champion());
      }
    }
    tagByChampion.keySet().removeAll(dupes);

    for (final Map.Entry<String, String> e : tagByChampion.entrySet()) {
      final java.util.regex.Pattern p = championPattern(e.getKey());
      for (int i = start; i < end; i++) {
        final java.util.regex.Matcher m = p.matcher(lines[i]);
        if (m.find()) { // first mention only - repeated tags are just noise
          lines[i] = lines[i].substring(0, m.end()) + e.getValue()
              + lines[i].substring(m.end());
          break;
        }
      }
    }
    return String.join("\n", lines);
  }

  /**
   * Case-insensitive pattern for a champion name in prose, tolerating the punctuation
   * Riot strips from API names (RekSai matches "Rek'Sai", LeeSin "Lee Sin",
   * DrMundo "Dr. Mundo"); MonkeyKing is matched as Wukong.
   */
  private static java.util.regex.Pattern championPattern(final String champion) {
    final String name = "MonkeyKing".equalsIgnoreCase(champion) ? "Wukong" : champion;
    final StringBuilder re = new StringBuilder("\\b");
    for (int i = 0; i < name.length(); i++) {
      re.append(java.util.regex.Pattern.quote(String.valueOf(name.charAt(i))));
      if (i < name.length() - 1) {
        re.append("[\\s'’.]?");
      }
    }
    re.append("\\b");
    return java.util.regex.Pattern.compile(
        re.toString(), java.util.regex.Pattern.CASE_INSENSITIVE);
  }

  /** Emoji tag for a score, falling back to bold text when the mapping is unavailable. */
  public static String scoreTag(final int score) {
    final String tag = emojiTag(score);
    return tag != null ? tag : "**" + score + "**";
  }

  /** Strips the " (Champion)" suffix off tracked display names. */
  private static Set<String> baseNames(final List<String> trackedPlayerNames) {
    final Set<String> names = new HashSet<>();
    for (final String n : trackedPlayerNames) {
      final int paren = n.indexOf(" (");
      names.add((paren > 0 ? n.substring(0, paren) : n).trim());
    }
    return names;
  }

  // ── app emoji mapping (generated by scripts/gen_ai_score_emojis.py) ──────

  private static final java.nio.file.Path EMOJI_FILE = java.nio.file.Paths.get(
      com.projects.botconfig.AppPaths.PROJECT_DIR, "data/ai_score_emojis.json");
  private static volatile Map<String, String> emojiTags;

  /** score -> "<a:ai_93:id>" tag from data/ai_score_emojis.json, or null if unavailable. */
  private static String emojiTag(final int score) {
    Map<String, String> tags = emojiTags;
    if (tags == null) {
      tags = loadEmojiTags();
      emojiTags = tags;
    }
    return tags.get(String.valueOf(Math.max(0, Math.min(100, score))));
  }

  private static Map<String, String> loadEmojiTags() {
    try {
      final JsonObject o = com.google.gson.JsonParser.parseString(
          java.nio.file.Files.readString(EMOJI_FILE)).getAsJsonObject();
      final Map<String, String> tags = new HashMap<>();
      o.entrySet().forEach(e -> tags.put(e.getKey(), e.getValue().getAsString()));
      logger.info("[LEAGUE] loaded {} ai score emoji tags", tags.size());
      return tags;
    } catch (final java.io.IOException | RuntimeException e) {
      logger.warn("[LEAGUE] no ai score emoji mapping ({}), using text fallback",
          e.getMessage());
      return Map.of();
    }
  }

  /** Test hook: inject a fake emoji mapping (null resets to lazy file load). */
  static void setEmojiTagsForTest(final Map<String, String> tags) {
    emojiTags = tags;
  }

  // ── helpers ─────────────────────────────────────────────────────────────

  private static double sigmoid(final double raw) {
    return 100 / (1 + Math.exp(-SLOPE * (raw - 0.5)));
  }

  /** Trims the line and drops a leading markdown heading prefix ("#", "##", ...). */
  private static String stripHeadingPrefix(final String line) {
    return line.trim().replaceFirst("^#{1,3}\\s*", "");
  }

  /** Percentile (0..1) of a signal value among all 10 players; ties count half. */
  private static double percentile(final Map<Integer, double[]> signals, final int idx,
      final double v, final boolean invert) {
    int below = 0;
    int equal = 0;
    for (final double[] row : signals.values()) {
      if (row[idx] < v) {
        below++;
      } else if (row[idx] == v) {
        equal++;
      }
    }
    final double p = (below + 0.5 * equal) / Math.max(1, signals.size());
    return invert ? 1 - p : p;
  }

  /** Position of v within the lobby's [min, max] for a signal (0..1); 0.5 when flat. */
  private static double minmax(final double lo, final double hi, final double v,
      final boolean invert) {
    if (hi == lo) {
      return 0.5;
    }
    final double n = (v - lo) / (hi - lo);
    return invert ? 1 - n : n;
  }

  private static JsonObject roleOpponent(final Map<Integer, JsonObject> byId,
      final JsonObject p) {
    final String role = str(p, "teamPosition");
    if (role.isEmpty()) {
      return null;
    }
    final int otherTeam = (int) num(p, "teamId") == 100 ? 200 : 100;
    for (final JsonObject o : byId.values()) {
      if ((int) num(o, "teamId") == otherTeam && role.equals(str(o, "teamPosition"))) {
        return o;
      }
    }
    return null;
  }

  private static String str(final JsonObject o, final String key) {
    return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
  }

  private static double num(final JsonObject o, final String key) {
    return o != null && o.has(key) && o.get(key).isJsonPrimitive()
        ? o.get(key).getAsDouble() : 0;
  }
}
