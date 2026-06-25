package com.projects.league;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.ai.ClaudeCliRunner;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LeagueAnalyzer {
  private static final Logger logger = LoggerFactory.getLogger(LeagueAnalyzer.class);

  private static final int CLI_WAIT_SECONDS = 120;

  
  private static final Set<String> IMPORTANT_EVENTS = Set.of(
      "CHAMPION_KILL", "BUILDING_KILL", "ELITE_MONSTER_KILL",
      "GAME_END", "CHAMPION_SPECIAL_KILL", "TURRET_PLATE_DESTROYED");

  private static final String SYSTEM_PROMPT =
      "[text kept private]"
      + "[text kept private]"
      + "damage, vision, etc) and key timeline events (kills, objectives, buildings destroyed).\n\n"
      + "Write a Discord post covering:\n"
      + "1. **Game Overview** - who won, game duration, how decisive\n"
      + "2. **Timeline** - early/mid/late game key moments, fights, objectives, throws\n"
      + "3. **Who Inted** - worst performers: most deaths, worst KDA, biggest throws\n"
      + "[text kept private]"
      + "5. **Tracked Player Review** - how the tracked player(s) specifically performed\n"
      + "6. **Coaching Tip** - one concrete improvement tip for the tracked player(s)\n\n"
      + "Voice rules:\n"
      + "- You are Member9. Lowercase, blunt, crude, funny, slightly unhinged.\n"
      + "- Roast bad plays HARD. Praise good plays grudgingly.\n"
      + "- 'really' as default intensifier. 'bro', 'lmao'.\n"
      + "- League X/Twitter humor when it fits.\n"
      + "[text kept private]"
      + "[text kept private]"
      + "- Keep under 1800 characters total (Discord has a 2000 char limit).\n"
      + "- Use Discord markdown (**bold** headers, etc).\n"
      + "- The coaching tip should be genuinely useful, not just a roast.";

  private LeagueAnalyzer() {}

  
  public static String analyze(final String matchDataJson, final String timelineJson,
      final List<String> trackedPlayerNames) {
    final String trimmedMatch = trimMatchData(matchDataJson);
    final String events = extractTimelineEvents(timelineJson);
    final String prompt = buildPrompt(trimmedMatch, events, trackedPlayerNames);

    logger.info("[LEAGUE] Sending match to Opus for analysis (tracked: {})",
        String.join(", ", trackedPlayerNames));

    final String result = ClaudeCliRunner.runWaiting(
        prompt, "opus", null, null, CLI_WAIT_SECONDS, SYSTEM_PROMPT);

    if (result == null || result.isBlank()) {
      logger.warn("[LEAGUE] Opus returned empty analysis");
      return null;
    }
    return result;
  }

  
  private static final Set<String> KEEP_FIELDS = Set.of(
      "puuid", "riotIdGameName", "riotIdTagline", "championName", "teamId",
      "kills", "deaths", "assists", "totalDamageDealtToChampions",
      "totalDamageTaken", "goldEarned", "totalMinionsKilled", "neutralMinionsKilled",
      "visionScore", "wardsPlaced", "wardsKilled", "win",
      "teamPosition", "role", "lane", "champLevel",
      "item0", "item1", "item2", "item3", "item4", "item5", "item6",
      "summoner1Id", "summoner2Id", "firstBloodKill", "firstBloodAssist",
      "doubleKills", "tripleKills", "quadraKills", "pentaKills",
      "totalHealsOnTeammates", "damageDealtToObjectives", "dragonKills",
      "baronKills", "turretKills", "inhibitorKills"
  );

  
  static String trimMatchData(final String matchDataJson) {
    try {
      final JsonObject root = JsonParser.parseString(matchDataJson).getAsJsonObject();
      final JsonObject info = root.getAsJsonObject("info");
      final JsonObject trimmed = new JsonObject();

      final JsonObject trimmedInfo = new JsonObject();
      if (info.has("gameMode")) trimmedInfo.addProperty("gameMode", info.get("gameMode").getAsString());
      if (info.has("gameDuration")) trimmedInfo.addProperty("gameDuration", info.get("gameDuration").getAsInt());
      if (info.has("gameVersion")) trimmedInfo.addProperty("gameVersion", info.get("gameVersion").getAsString());
      if (info.has("queueId")) trimmedInfo.addProperty("queueId", info.get("queueId").getAsInt());

      final JsonArray participants = info.getAsJsonArray("participants");
      final JsonArray trimmedParticipants = new JsonArray();
      for (int i = 0; i < participants.size(); i++) {
        final JsonObject p = participants.get(i).getAsJsonObject();
        final JsonObject tp = new JsonObject();
        for (final String field : KEEP_FIELDS) {
          if (p.has(field)) {
            tp.add(field, p.get(field));
          }
        }
        trimmedParticipants.add(tp);
      }
      trimmedInfo.add("participants", trimmedParticipants);

      if (info.has("teams")) {
        trimmedInfo.add("teams", info.getAsJsonArray("teams"));
      }

      trimmed.add("info", trimmedInfo);
      return new Gson().toJson(trimmed);
    } catch (final RuntimeException e) {
      logger.warn("Failed to trim match data, using original", e);
      return matchDataJson;
    }
  }

  private static String buildPrompt(final String matchData, final String events,
      final List<String> trackedNames) {
    final StringBuilder sb = new StringBuilder();
    sb.append("Analyze this League match. Tracked player(s): ");
    sb.append(String.join(", ", trackedNames));
    sb.append("\n\n=== MATCH DATA ===\n");
    sb.append(matchData);
    sb.append("\n\n=== KEY EVENTS (kills, objectives, buildings) ===\n");
    sb.append(events);
    return sb.toString();
  }

  
  static String extractTimelineEvents(final String timelineJson) {
    if (timelineJson == null || timelineJson.isBlank()) {
      return "[]";
    }
    try {
      final JsonObject root = JsonParser.parseString(timelineJson).getAsJsonObject();
      final JsonArray frames = root.getAsJsonObject("info").getAsJsonArray("frames");
      final JsonArray filtered = new JsonArray();
      for (int i = 0; i < frames.size(); i++) {
        final JsonArray events = frames.get(i).getAsJsonObject().getAsJsonArray("events");
        if (events == null) {
          continue;
        }
        for (int j = 0; j < events.size(); j++) {
          final JsonObject event = events.get(j).getAsJsonObject();
          final String type = event.has("type") ? event.get("type").getAsString() : "";
          if (IMPORTANT_EVENTS.contains(type)) {
            filtered.add(event);
          }
        }
      }
      return new Gson().toJson(filtered);
    } catch (final RuntimeException e) {
      logger.warn("Failed to extract timeline events", e);
      return "[]";
    }
  }
}
