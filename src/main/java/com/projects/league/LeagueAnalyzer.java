package com.projects.league;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.ai.ClaudeCliRunner;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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
      "You are Member9 analyzing a League match your friends just played.\n\n"
      + "Output EXACTLY two sections separated by a blank line:\n\n"
      + "**Summary**\n"
      + "3-5 sentences. Cover: winner, game length, early/mid/late flow, "
      + "who inted hardest (deaths/KDA), who dominated (damage/carry). "
      + "Name names. No bullet points.\n\n"
      + "**[Player Name] - Coaching**\n"
      + "[text kept private]"
      + "one concrete tip to improve. Repeat section for each tracked player.\n\n"
      + "Voice: Member9. lowercase, blunt, crude, funny. "
      + "Roast bad plays hard. Praise grudgingly. 'really' as intensifier. "
      + "League X/Twitter humor when it fits. "
      + "NEVER use em dashes - use regular dashes or restructure. "
      + "Discord markdown for headers. "
      + "HARD LIMIT: under 1500 characters total.";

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
    final String header = buildHeader(matchDataJson);
    return header != null ? header + "\n\n" + result : result;
  }

  private static final ZoneId EASTERN = ZoneId.of("America/New_York");
  private static final DateTimeFormatter WHEN_FMT =
      DateTimeFormatter.ofPattern("MMM d, h:mma z").withZone(EASTERN);

  
  static String buildHeader(final String matchDataJson) {
    try {
      final JsonObject info =
          JsonParser.parseString(matchDataJson).getAsJsonObject().getAsJsonObject("info");
      final int queueId = info.has("queueId") ? info.get("queueId").getAsInt() : 0;
      final String queue = switch (queueId) {
        case 420 -> "Ranked Solo/Duo";
        case 440 -> "Ranked Flex";
        case 400 -> "Normal Draft";
        case 430 -> "Normal Blind";
        case 490 -> "Quickplay";
        case 450 -> "ARAM";
        case 700, 720 -> "Clash";
        default -> "Summoner's Rift";
      };
      final StringBuilder h = new StringBuilder("## ").append(queue);
      final int dur = info.has("gameDuration") ? info.get("gameDuration").getAsInt() : 0;
      if (dur > 0) {
        h.append(" · ").append(dur / 60).append(':').append(String.format("%02d", dur % 60));
      }
      final long epochMs = info.has("gameEndTimestamp") ? info.get("gameEndTimestamp").getAsLong()
          : info.has("gameCreation") ? info.get("gameCreation").getAsLong() : 0L;
      if (epochMs > 0) {
        h.append(" · ").append(WHEN_FMT.format(Instant.ofEpochMilli(epochMs)));
      }
      return h.toString();
    } catch (final RuntimeException e) {
      logger.warn("Failed to build match header", e);
      return null;
    }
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
          if (!p.has(field)) {
            continue;
          }
          final var val = p.get(field);
          if (val.isJsonPrimitive() && val.getAsJsonPrimitive().isNumber()
              && val.getAsInt() == 0) {
            continue;
          }
          tp.add(field, val);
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
    sb.append("Analyze this League match. Tracked: ");
    sb.append(String.join(", ", trackedNames));
    sb.append("\nMATCH:\n");
    sb.append(matchData);
    sb.append("\nEVENTS:\n");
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
            event.remove("position");
            event.remove("bounty");
            event.remove("shutdownBounty");
            event.remove("killStreakLength");
            event.remove("realTimestamp");
            event.remove("victimDamageDealt");
            event.remove("victimDamageReceived");
            event.remove("victimTeamfightDamageDealt");
            event.remove("victimTeamfightDamageReceived");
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
