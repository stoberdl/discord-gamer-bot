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


public final class ImpactScore {
  private static final Logger logger = LoggerFactory.getLogger(ImpactScore.class);

  /** Outcome anchor: winning shifts the blended performance by this much (±). */
  private static final double WIN_BONUS = 0.05;
  /** Sigmoid steepness mapping blended performance to 0-100. */
  private static final double SLOPE = 5.5;
  /** Penalty per solo death, capped. */
  private static final double SOLO_DEATH_PENALTY = 0.02;
  private static final double SOLO_DEATH_CAP = 0.06;

  /** Signal order: kp, dmg, eff, deaths, lane, cs, vis, obj. */
  private static final Map<String, double[]> ROLE_WEIGHTS = Map.of(
      "TOP", new double[] {.12, .20, .10, .18, .16, .09, .05, .10},
      "JUNGLE", new double[] {.20, .13, .08, .18, .12, .07, .07, .15},
      "MIDDLE", new double[] {.14, .22, .10, .18, .15, .08, .05, .08},
      "BOTTOM", new double[] {.13, .24, .10, .18, .14, .09, .04, .08},
      "UTILITY", new double[] {.24, .08, .06, .20, .10, .02, .22, .08});
  private static final double[] DEFAULT_WEIGHTS =
      {.15, .18, .09, .18, .13, .08, .07, .12};

  
  public record PlayerScore(String name, String champion, int score) {}

  private ImpactScore() {}

  /**
   * Scores the tracked players of a match. Returns an empty list for non-CLASSIC
   * modes or on any parse failure (the analysis posts fine without scores).
   *
   * @param trackedPlayerNames display names, "Name (Champion)" format accepted
   */
  public static List<PlayerScore> scoreTracked(final String matchDataJson,
      final String timelineJson, final List<String> trackedPlayerNames) {
    try {
      final JsonObject info = com.google.gson.JsonParser.parseString(matchDataJson)
          .getAsJsonObject().getAsJsonObject("info");
      if (!"CLASSIC".equals(str(info, "gameMode"))) {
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

      final Set<String> tracked = new HashSet<>();
      for (final String n : trackedPlayerNames) {
        final int paren = n.indexOf(" (");
        tracked.add((paren > 0 ? n.substring(0, paren) : n).trim());
      }

      final List<PlayerScore> out = new ArrayList<>();
      for (final JsonObject p : byId.values()) {
        final String name = str(p, "riotIdGameName");
        if (!tracked.contains(name)) {
          continue;
        }
        final int pid = (int) num(p, "participantId");
        final double[] w = ROLE_WEIGHTS.getOrDefault(str(p, "teamPosition"), DEFAULT_WEIGHTS);
        double comp = 0;
        double wsum = 0;
        for (int s = 0; s < w.length; s++) {
          final boolean invert = s == 3;          comp += w[s] * percentile(signals, s, signals.get(pid)[s], invert);
          wsum += w[s];
        }
        double perf = comp / wsum;
        perf -= Math.min(SOLO_DEATH_CAP,
            SOLO_DEATH_PENALTY * soloDeaths.getOrDefault(pid, 0));
        final boolean win = p.has("win") && p.get("win").getAsBoolean();
        final double raw = perf + (win ? WIN_BONUS : -WIN_BONUS);
        final int score = (int) Math.round(100 / (1 + Math.exp(-SLOPE * (raw - 0.5))));
        out.add(new PlayerScore(name, str(p, "championName"), score));
      }
      return out;
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] impact score failed", e);
      return List.of();
    }
  }

  
  public static String decorate(final String analysis, final String matchDataJson,
      final String timelineJson, final List<String> trackedPlayerNames) {
    final List<PlayerScore> scores =
        scoreTracked(matchDataJson, timelineJson, trackedPlayerNames);
    if (scores.isEmpty()) {
      return analysis;
    }
    return decorate(analysis, scores);
  }

  /** Testable core of {@link #decorate(String, String, String, List)}. */
  static String decorate(final String analysis, final List<PlayerScore> scores) {
    final String[] lines = analysis.split("\n", -1);
    final List<PlayerScore> unplaced = new ArrayList<>(scores);
    for (int i = 0; i < lines.length; i++) {
      if (!lines[i].startsWith("**")) {
        continue;      }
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

  /** Emoji tag for a score, falling back to bold text when the mapping is unavailable. */
  static String scoreTag(final int score) {
    final String tag = emojiTag(score);
    return tag != null ? tag : "**" + score + "**";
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
