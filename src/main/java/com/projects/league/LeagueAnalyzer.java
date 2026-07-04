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

  private static final int CLI_WAIT_SECONDS = 180;

  
  private static final Set<String> IMPORTANT_EVENTS = Set.of(
      "CHAMPION_KILL", "BUILDING_KILL", "ELITE_MONSTER_KILL",
      "GAME_END", "CHAMPION_SPECIAL_KILL", "TURRET_PLATE_DESTROYED");

  
  private static final Set<String> BUILD_EVENTS = Set.of(
      "ITEM_PURCHASED", "SKILL_LEVEL_UP");

  private static final String SYSTEM_PROMPT =
      "You are Member9 analyzing a League match your friends just played.\n\n"
      + "Output a Summary section, then one Coaching section per tracked player.\n\n"
      + "**Summary**\n"
      + "4-6 sentences. Cover: winner, game length, early/mid/late flow, "
      + "who inted hardest (deaths/KDA), who dominated (damage/carry). "
      + "[text kept private]"
      + "paper and why (synergies, win conditions, scaling, engage tools, peel), and "
      + "[text kept private]"
      + "If a champ's strength is rank-dependent (e.g. strong in high elo with "
      + "[text kept private]"
      + "is an emerald-ish lobby. Name names. No bullet points.\n\n"
      + "**[Player Name] - Coaching**\n"
      + "[text kept private]"
      + "[text kept private]"
      + "LOLALYTICS OPTIMAL BUILD blocks provided for that player's champion+role:\n"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "what the matchup wanted.\n"
      + "[text kept private]"
      + "[text kept private]"
      + "split, engage?) and whether their build actually addressed the game state.\n"
      + "[text kept private]"
      + "low-sample individual items have already been dropped from the blocks.\n"
      + "[text kept private]"
      + "patch (participants have an 'items' array; ITEM_PURCHASED events have 'itemName'; "
      + "[text kept private]"
      + "[text kept private]"
      + "outdated and wrong for current items.\n"
      + "[text kept private]"
      + "[text kept private]"
      + "slips through anywhere, 100 = blue, 200 = red; in timeline events participantId 1-5 "
      + "is blue and 6-10 is red.\n"
      + "Repeat the Coaching section for each tracked player.\n\n"
      + "Voice: Member9. lowercase, blunt, crude, funny. "
      + "Roast bad plays hard. Praise grudgingly. 'really' as intensifier. "
      + "League X/Twitter humor when it fits. "
      + "NEVER use em dashes - use regular dashes or restructure. "
      + "Discord markdown for headers. "
      + "HARD LENGTH LIMIT: your ENTIRE response must be 2000 characters or fewer - it is "
      + "[text kept private]"
      + "[text kept private]"
      + "[text kept private]"
      + "each section must be. Never exceed 2000 characters.";

  private LeagueAnalyzer() {}

  
  public static String analyze(final String matchDataJson, final String timelineJson,
      final List<String> trackedPlayerNames) {
    logger.info("[LEAGUE] Analysis START - tracked players: {}",
        String.join(", ", trackedPlayerNames));

    logger.debug("[LEAGUE] Step 1/5: trimming match data ({} chars raw)",
        matchDataJson != null ? matchDataJson.length() : 0);
    final String trimmedMatch = trimMatchData(matchDataJson);
    logger.debug("[LEAGUE] Step 1/5 done: trimmed match data is {} chars", trimmedMatch.length());

    logger.debug("[LEAGUE] Step 2/5: extracting timeline events ({} chars raw)",
        timelineJson != null ? timelineJson.length() : 0);
    final String events = extractTimelineEvents(timelineJson);
    logger.debug("[LEAGUE] Step 2/5 done: extracted events block is {} chars", events.length());

    logger.debug("[LEAGUE] Step 3/5: fetching lolalytics builds");
    final String builds = fetchLolalyticsBuilds(matchDataJson, trackedPlayerNames);

    logger.debug("[LEAGUE] Step 4/5: building analysis prompt");
    final String prompt = buildPrompt(trimmedMatch, events, trackedPlayerNames, builds);
    logger.info("[LEAGUE] Step 4/5 done: prompt built ({} chars)", prompt.length());

    logger.info("[LEAGUE] Step 5/5: sending match to Opus for analysis (timeout {}s)",
        CLI_WAIT_SECONDS);
    final String result = ClaudeCliRunner.runWaiting(
        prompt, "opus", null, null, CLI_WAIT_SECONDS, SYSTEM_PROMPT);

    if (result == null || result.isBlank()) {
      logger.warn("[LEAGUE] Opus returned empty analysis");
      return null;
    }
    logger.info("[LEAGUE] Analysis COMPLETE - Opus returned {} chars", result.length());
    // Verbose: dump the exact analysis Opus generated so we can see it in full (no trimming).
    logger.info("[LEAGUE] Raw Opus analysis ({} chars):\n{}", result.length(), result);
    return result;
  }

  
  private static final Set<String> KEEP_FIELDS = Set.of(
      "puuid", "participantId", "riotIdGameName", "riotIdTagline", "championName",
      "kills", "deaths", "assists", "totalDamageDealtToChampions",
      "totalDamageTaken", "goldEarned", "totalMinionsKilled", "neutralMinionsKilled",
      "visionScore", "wardsPlaced", "wardsKilled", "win",
      "teamPosition", "role", "lane", "champLevel",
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
        if (p.has("teamId")) {
          tp.addProperty("team", p.get("teamId").getAsInt() == 100 ? "blue" : "red");
        }
        final JsonArray items = new JsonArray();
        for (int slot = 0; slot <= 6; slot++) {
          final String key = "item" + slot;
          if (p.has(key) && p.get(key).getAsInt() > 0) {
            items.add(DataDragon.itemName(p.get(key).getAsString()));
          }
        }
        if (!items.isEmpty()) {
          tp.add("items", items);
        }
        trimmedParticipants.add(tp);
      }
      trimmedInfo.add("participants", trimmedParticipants);

      if (info.has("teams")) {
        final JsonArray teams = new JsonArray();
        for (final var tEl : info.getAsJsonArray("teams")) {
          final JsonObject team = tEl.getAsJsonObject().deepCopy();
          if (team.has("teamId")) {
            team.addProperty("team", team.get("teamId").getAsInt() == 100 ? "blue" : "red");
            team.remove("teamId");
          }
          teams.add(team);
        }
        trimmedInfo.add("teams", teams);
      }

      trimmed.add("info", trimmedInfo);
      return new Gson().toJson(trimmed);
    } catch (final RuntimeException e) {
      logger.warn("Failed to trim match data, using original", e);
      return matchDataJson;
    }
  }

  private static String buildPrompt(final String matchData, final String events,
      final List<String> trackedNames, final String builds) {
    final StringBuilder sb = new StringBuilder();
    final int trackedCount = Math.max(1, trackedNames.size());
    sb.append("Analyze this League match. Tracked: ");
    sb.append(String.join(", ", trackedNames));
    sb.append("\nThere are ").append(trackedCount).append(" tracked player(s) in this match. ");
    sb.append("HARD LIMIT: your entire reply must be 2000 characters or fewer (single Discord ");
    sb.append("message). Fit the Summary plus all ").append(trackedCount);
    sb.append(" coaching section(s) inside 2000 chars total - with ").append(trackedCount);
    sb.append("[text kept private]");
    sb.append("\nMATCH:\n");
    sb.append(matchData);
    sb.append("\nEVENTS (includes ITEM_PURCHASED + SKILL_LEVEL_UP per participantId):\n");
    sb.append(events);
    if (builds != null && !builds.isBlank()) {
      sb.append("\nLOLALYTICS OPTIMAL BUILDS (current patch, for the tracked players' "
          + "champion+role - use these for the build analysis):\n");
      sb.append(builds);
    }
    return sb.toString();
  }

  /**
   * Fetches current-patch lolalytics optimal builds for each tracked player's
   * champion in the role they actually played, returning a concatenated text block.
   * Returns an empty string if nothing could be fetched.
   */
  private static String fetchLolalyticsBuilds(final String matchDataJson,
      final List<String> trackedPlayerNames) {
    try {
      final Set<String> trackedGameNames = new java.util.HashSet<>();
      for (final String n : trackedPlayerNames) {
        final int paren = n.indexOf(" (");
        trackedGameNames.add((paren > 0 ? n.substring(0, paren) : n).trim());
      }

      final JsonObject info = JsonParser.parseString(matchDataJson)
          .getAsJsonObject().getAsJsonObject("info");
      final JsonArray participants = info.getAsJsonArray("participants");
      final StringBuilder sb = new StringBuilder();

      for (int i = 0; i < participants.size(); i++) {
        final JsonObject p = participants.get(i).getAsJsonObject();
        final String name = p.has("riotIdGameName")
            ? p.get("riotIdGameName").getAsString() : "";
        if (!trackedGameNames.contains(name)) {
          continue;
        }
        final String champ = p.has("championName") ? p.get("championName").getAsString() : "";
        final String pos = p.has("teamPosition") ? p.get("teamPosition").getAsString() : "";
        if (champ.isEmpty() || pos.isEmpty()) {
          continue;
        }
        logger.debug("[LEAGUE] fetching lolalytics build for {} ({} {})", name, champ, pos);
        final String build = LolalyticsClient.fetchBuild(champ, pos);
        if (build != null && !build.isBlank()) {
          logger.debug("[LEAGUE] got build block for {} {} ({} chars)", champ, pos, build.length());
          sb.append(build).append('\n');
        } else {
          logger.debug("[LEAGUE] no build returned for {} {}", champ, pos);
        }
      }
      logger.info("[LEAGUE] lolalytics builds assembled ({} chars total)", sb.length());
      return sb.toString();
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] failed to fetch lolalytics builds", e);
      return "";
    }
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
          } else if (BUILD_EVENTS.contains(type)) {
            if (event.has("itemId")) {
              event.addProperty("itemName", DataDragon.itemName(event.get("itemId").getAsString()));
            }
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
