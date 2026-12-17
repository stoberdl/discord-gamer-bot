package com.projects.league;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Permanent, append-only metrics log of every scored player: the deterministic impact score,
 * the coach's adjustment, and the final score the card shows. One JSON object per line in
 * {@code logs/league/impact_scores.jsonl}; a match already in the file is never written twice,
 * so a retried post cannot double-count.
 *
 */
public final class ImpactScoreLog {
  private static final Logger logger = LoggerFactory.getLogger(ImpactScoreLog.class);

  static Path file = Paths.get(AppPaths.PROJECT_DIR, "logs/league/impact_scores.jsonl");

  private ImpactScoreLog() {}

  /**
   * Appends one line per scored player of the match. No-op for unscored modes, for a match
   * already logged, and on any failure (logging must never block the post).
   *
   * @param trackedPuuids PUUIDs of the tracked players, flagged {@code "tracked":true}
   */
  public static synchronized void record(final String matchDataJson, final String timelineJson,
      final Map<String, ImpactScore.Adjust> adjust, final Set<String> trackedPuuids) {
    try {
      final List<ImpactScore.PlayerScore> base = ImpactScore.scoreAll(matchDataJson,
          timelineJson);
      if (base.isEmpty()) {
        return;
      }
      final JsonObject root = JsonParser.parseString(matchDataJson).getAsJsonObject();
      final String matchId = root.getAsJsonObject("metadata").get("matchId").getAsString();
      if (Files.exists(file) && Files.readString(file, StandardCharsets.UTF_8)
          .contains("\"match\":\"" + matchId + "\"")) {
        return;
      }
      final JsonObject info = root.getAsJsonObject("info");
      final Map<Integer, JsonObject> byId = MatchDigest.participantsById(matchDataJson);
      final StringBuilder out = new StringBuilder();
      for (final ImpactScore.PlayerScore s : base) {
        final JsonObject p = byId.values().stream()
            .filter(q -> MatchCard.str(q, "riotIdGameName").equals(s.name())
                && MatchCard.str(q, "championName").equals(s.champion()))
            .findFirst().orElse(new JsonObject());
        final ImpactScore.Adjust a = adjust == null ? null
            : adjust.get(ImpactScore.champKey(s.champion()));
        final int delta = a == null ? 0 : ImpactScore.clampAdjust(a.delta());
        final JsonObject line = new JsonObject();
        line.addProperty("match", matchId);
        line.addProperty("start", info.has("gameStartTimestamp")
            ? java.time.Instant.ofEpochMilli(info.get("gameStartTimestamp").getAsLong()).toString()
            : "");
        line.addProperty("mode", MatchCard.str(info, "gameMode"));
        line.addProperty("queue", MatchCard.intOf(info, "queueId"));
        line.addProperty("minutes", Math.round(MatchCard.intOf(info, "gameDuration") / 6.0) / 10.0);
        line.addProperty("name", s.name());
        line.addProperty("champion", s.champion());
        line.addProperty("role", MatchCard.str(p, "teamPosition"));
        line.addProperty("team", MatchCard.intOf(p, "teamId"));
        line.addProperty("win", p.has("win") && p.get("win").getAsBoolean());
        line.addProperty("tracked", trackedPuuids != null
            && trackedPuuids.contains(MatchCard.str(p, "puuid")));
        line.addProperty("base", s.score());
        line.addProperty("adjust", delta);
        line.addProperty("final", ImpactScore.finalScore(s.score(), a));
        line.addProperty("reason", a == null ? "" : a.reason());
        out.append(line).append('\n');
      }
      Files.createDirectories(file.getParent());
      Files.writeString(file, out.toString(), StandardCharsets.UTF_8,
          StandardOpenOption.CREATE, StandardOpenOption.APPEND);
      logger.info("[LEAGUE] impact scores logged for {} ({} players)", matchId, base.size());
    } catch (final IOException | RuntimeException e) {
      logger.warn("[LEAGUE] impact score log failed", e);
    }
  }
}
