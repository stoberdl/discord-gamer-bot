package com.projects.league;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Programmatic pro-analyst preprocessing of Riot match + timeline JSON.
 *
 * <p>Instead of shipping trimmed JSON to Claude (~50k chars), this extracts what an
 * actual coach looks at and renders it as compact plain text (~6k chars):
 * <ul>
 *   <li>per-player stat lines (KDA, kill participation, damage share, gold, cs/min, vision)</li>
 *   <li>lane gold/xp/cs diffs at 10 and 14 minutes from timeline participant frames</li>
 *   <li>jungle pathing: which map zone each jungler was in minute by minute + camps farmed</li>
 *   <li>a full kill/objective log with map zones resolved from event coordinates,
 *       solo-kill tags, shutdowns, dragons/grubs/herald/baron/soul, buildings</li>
 *   <li>turret plate summary</li>
 * </ul>
 * All participant ids are resolved to champion names and teams to blue/red so the
 * model never sees raw ids.
 */
public final class MatchDigest {
  private static final Logger logger = LoggerFactory.getLogger(MatchDigest.class);

  /** Summoner's Rift is ~14870x14870 units; (0,0) is blue base corner. */
  private static final int MAP = 14870;

  private MatchDigest() {}

  /**
   * Builds the digest text from raw Riot API JSON.
   *
   * @param matchDataJson full match-v5 match JSON
   * @param timelineJson  full match-v5 timeline JSON (nullable - frame-based sections skipped)
   * @return compact plain-text digest, or a minimal fallback on parse failure
   */
  public static String build(final String matchDataJson, final String timelineJson) {
    try {
      final JsonObject info = JsonParser.parseString(matchDataJson)
          .getAsJsonObject().getAsJsonObject("info");
      final JsonArray participants = info.getAsJsonArray("participants");
      final Map<Integer, JsonObject> byId = new LinkedHashMap<>();
      for (final JsonElement el : participants) {
        final JsonObject p = el.getAsJsonObject();
        byId.put(p.get("participantId").getAsInt(), p);
      }

      final boolean classic = "CLASSIC".equals(str(info, "gameMode"));
      final JsonArray frames = timelineFrames(timelineJson);

      final StringBuilder sb = new StringBuilder();
      appendHeader(sb, info);
      appendPlayerTable(sb, info, byId);
      if (frames != null && classic) {
        appendLaneDiffs(sb, byId, frames);
        appendJunglePathing(sb, byId, frames);
      }
      if (frames != null) {
        appendEventLog(sb, byId, frames, classic);
        appendPlates(sb, frames);
      }
      return sb.toString();
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] digest build failed, falling back to minimal digest", e);
      return "MATCH DATA UNAVAILABLE (digest failed: " + e.getMessage() + ")";
    }
  }

  /**
   * Header + player table only - the game-context block for the on-demand build
   * analysis, which doesn't need the full event log.
   */
  public static String roster(final String matchDataJson) {
    try {
      final JsonObject info = JsonParser.parseString(matchDataJson)
          .getAsJsonObject().getAsJsonObject("info");
      final Map<Integer, JsonObject> byId = participantsById(matchDataJson);
      final StringBuilder sb = new StringBuilder();
      appendHeader(sb, info);
      appendPlayerTable(sb, info, byId);
      return sb.toString();
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] roster build failed", e);
      return "";
    }
  }

  // ── header + player table ────────────────────────────────────────────────

  private static void appendHeader(final StringBuilder sb, final JsonObject info) {
    final int dur = intOf(info, "gameDuration");
    final String[] ver = str(info, "gameVersion").split("\\.");
    sb.append("MODE ").append(str(info, "gameMode"))
        .append(" queue ").append(intOf(info, "queueId"))
        .append(" len ").append(dur / 60).append(':').append(String.format("%02d", dur % 60));
    if (ver.length >= 2) {
      sb.append(" patch ").append(ver[0]).append('.').append(ver[1]);
    }
    sb.append('\n');
  }

  private static void appendPlayerTable(final StringBuilder sb, final JsonObject info,
      final Map<Integer, JsonObject> byId) {
    final double minutes = Math.max(1, intOf(info, "gameDuration")) / 60.0;
    final Map<Integer, Integer> teamKills = new HashMap<>();
    final Map<Integer, Long> teamDmg = new HashMap<>();
    for (final JsonObject p : byId.values()) {
      final int tid = intOf(p, "teamId");
      teamKills.merge(tid, intOf(p, "kills"), Integer::sum);
      teamDmg.merge(tid, (long) intOf(p, "totalDamageDealtToChampions"), Long::sum);
    }

    sb.append("\nPLAYERS (champ \"name\" role: K/D/A kp% dmg(team share) gold cs(/min) vision):\n");
    for (final int tid : new int[] {100, 200}) {
      final boolean win = teamWon(info, tid);
      sb.append(tid == 100 ? "BLUE" : "RED").append(win ? " (WIN):\n" : " (LOSS):\n");
      for (final JsonObject p : byId.values()) {
        if (intOf(p, "teamId") != tid) {
          continue;
        }
        final int cs = intOf(p, "totalMinionsKilled") + intOf(p, "neutralMinionsKilled");
        final int dmg = intOf(p, "totalDamageDealtToChampions");
        final long tDmg = Math.max(1, teamDmg.getOrDefault(tid, 1L));
        final int kp = 100 * (intOf(p, "kills") + intOf(p, "assists"))
            / Math.max(1, teamKills.getOrDefault(tid, 1));
        sb.append("  ").append(str(p, "championName"))
            .append(" \"").append(str(p, "riotIdGameName")).append("\" ")
            .append(role(p)).append(": ")
            .append(intOf(p, "kills")).append('/')
            .append(intOf(p, "deaths")).append('/')
            .append(intOf(p, "assists"))
            .append(" kp").append(kp).append('%')
            .append(" dmg ").append(dmg / 1000).append("k(")
            .append(100L * dmg / tDmg).append("%)")
            .append(" gold ").append(intOf(p, "goldEarned") / 1000).append('k')
            .append(" cs ").append(cs)
            .append(String.format(Locale.US, "(%.1f/m)", cs / minutes))
            .append(" vs ").append(intOf(p, "visionScore"))
            .append('\n');
      }
    }
  }

  private static boolean teamWon(final JsonObject info, final int teamId) {
    if (!info.has("teams")) {
      return false;
    }
    for (final JsonElement el : info.getAsJsonArray("teams")) {
      final JsonObject t = el.getAsJsonObject();
      if (intOf(t, "teamId") == teamId) {
        return t.has("win") && t.get("win").getAsBoolean();
      }
    }
    return false;
  }

  // ── lane diffs ──────────────────────────────────────────────────────────

  private static final String[] ROLES = {"TOP", "JUNGLE", "MIDDLE", "BOTTOM", "UTILITY"};

  private static void appendLaneDiffs(final StringBuilder sb,
      final Map<Integer, JsonObject> byId, final JsonArray frames) {
    final StringBuilder block = new StringBuilder();
    for (final int minute : new int[] {10, 14}) {
      if (minute >= frames.size()) {
        break;
      }
      final JsonObject pf = frames.get(minute).getAsJsonObject()
          .getAsJsonObject("participantFrames");
      final List<String> parts = new ArrayList<>();
      for (final String rol : ROLES) {
        final JsonObject blue = participantIn(byId, 100, rol);
        final JsonObject red = participantIn(byId, 200, rol);
        if (blue == null || red == null) {
          continue;
        }
        final JsonObject bf = pf.getAsJsonObject(String.valueOf(intOf(blue, "participantId")));
        final JsonObject rf = pf.getAsJsonObject(String.valueOf(intOf(red, "participantId")));
        if (bf == null || rf == null) {
          continue;
        }
        parts.add(rol.toLowerCase(Locale.US)
            + String.format(Locale.US, " %+dg %+dxp %+dcs",
                intOf(bf, "totalGold") - intOf(rf, "totalGold"),
                intOf(bf, "xp") - intOf(rf, "xp"),
                cs(bf) - cs(rf)));
      }
      if (!parts.isEmpty()) {
        block.append('@').append(minute).append("min: ")
            .append(String.join(" | ", parts)).append('\n');
      }
    }
    if (block.length() > 0) {
      sb.append("\nLANE DIFFS blue minus red (gold/xp/cs):\n").append(block);
    }
  }

  private static int cs(final JsonObject pf) {
    return intOf(pf, "minionsKilled") + intOf(pf, "jungleMinionsKilled");
  }

  private static JsonObject participantIn(final Map<Integer, JsonObject> byId,
      final int teamId, final String role) {
    for (final JsonObject p : byId.values()) {
      if (intOf(p, "teamId") == teamId && role.equals(str(p, "teamPosition"))) {
        return p;
      }
    }
    return null;
  }

  // ── jungle pathing ──────────────────────────────────────────────────────

  private static void appendJunglePathing(final StringBuilder sb,
      final Map<Integer, JsonObject> byId, final JsonArray frames) {
    final StringBuilder block = new StringBuilder();
    for (final JsonObject p : byId.values()) {
      if (!"JUNGLE".equals(str(p, "teamPosition"))) {
        continue;
      }
      final int pid = intOf(p, "participantId");
      final List<String> steps = new ArrayList<>();
      int prevCamps = 0;
      for (int minute = 1; minute < Math.min(15, frames.size()); minute++) {
        final JsonObject pf = frames.get(minute).getAsJsonObject()
            .getAsJsonObject("participantFrames").getAsJsonObject(String.valueOf(pid));
        if (pf == null) {
          continue;
        }
        final JsonObject pos = pf.getAsJsonObject("position");
        final int camps = intOf(pf, "jungleMinionsKilled");
        final int delta = camps - prevCamps;
        prevCamps = camps;
        steps.add(minute + "m " + zone(intOf(pos, "x"), intOf(pos, "y"))
            + (delta > 0 ? " +" + delta : ""));
      }
      if (!steps.isEmpty()) {
        block.append(str(p, "championName"))
            .append(" (").append(teamName(intOf(p, "teamId"))).append("): ")
            .append(String.join(" > ", steps)).append('\n');
      }
    }
    if (block.length() > 0) {
      sb.append("\nJUNGLE PATHING first 14min (zone at each minute, +jungle cs gained since "
          + "previous minute):\n").append(block);
    }
  }

  // ── event log ───────────────────────────────────────────────────────────

  private static void appendEventLog(final StringBuilder sb,
      final Map<Integer, JsonObject> byId, final JsonArray frames, final boolean classic) {
    final StringBuilder block = new StringBuilder();
    for (final JsonElement frameEl : frames) {
      final JsonArray events = frameEl.getAsJsonObject().getAsJsonArray("events");
      if (events == null) {
        continue;
      }
      for (final JsonElement el : events) {
        final JsonObject e = el.getAsJsonObject();
        final String line = eventLine(e, byId, classic);
        if (line != null) {
          block.append(line).append('\n');
        }
      }
    }
    if (block.length() > 0) {
      sb.append("\nEVENT LOG (mm:ss, zones from map coordinates, SOLO = no assists):\n")
          .append(block);
    }
  }

  private static String eventLine(final JsonObject e, final Map<Integer, JsonObject> byId,
      final boolean classic) {
    final String type = str(e, "type");
    final String t = mmss(longOf(e, "timestamp"));
    switch (type) {
      case "CHAMPION_KILL": {
        final StringBuilder line = new StringBuilder(t).append(' ')
            .append(champ(byId, intOf(e, "killerId")));
        final JsonArray assists = e.getAsJsonArray("assistingParticipantIds");
        if (assists != null && !assists.isEmpty()) {
          final List<String> names = new ArrayList<>();
          assists.forEach(a -> names.add(champ(byId, a.getAsInt())));
          line.append(" (+").append(String.join(",", names)).append(')');
        }
        line.append(" killed ").append(champ(byId, intOf(e, "victimId")));
        if (classic && e.has("position")) {
          final JsonObject pos = e.getAsJsonObject("position");
          line.append(" @").append(zone(intOf(pos, "x"), intOf(pos, "y")));
        }
        if (assists == null || assists.isEmpty()) {
          line.append(" SOLO");
        }
        final int shutdown = intOf(e, "shutdownBounty");
        if (shutdown > 0) {
          line.append(" shutdown ").append(shutdown).append('g');
        }
        return line.toString();
      }
      case "ELITE_MONSTER_KILL": {
        final String monster = e.has("monsterSubType")
            ? str(e, "monsterSubType") : str(e, "monsterType");
        return t + " " + teamName(intOf(e, "killerTeamId")) + " took " + monster
            + " (" + champ(byId, intOf(e, "killerId")) + ")";
      }
      case "BUILDING_KILL": {
        final String building = e.has("towerType")
            ? str(e, "towerType") : str(e, "buildingType");
        return t + " " + teamName(intOf(e, "teamId")) + " lost " + building + " "
            + str(e, "laneType") + " (killed by " + champ(byId, intOf(e, "killerId")) + ")";
      }
      case "CHAMPION_SPECIAL_KILL": {
        final String kind = str(e, "killType");
        if ("KILL_FIRST_BLOOD".equals(kind)) {
          return t + " FIRST BLOOD " + champ(byId, intOf(e, "killerId"));
        }
        if ("KILL_ACE".equals(kind)) {
          return t + " ACE by " + champ(byId, intOf(e, "killerId")) + "'s team";
        }
        // Triple+ multikills are notable; doubles are noise on top of the kill log.
        if ("KILL_MULTI".equals(kind) && intOf(e, "multiKillLength") >= 3) {
          return t + " MULTIKILL x" + intOf(e, "multiKillLength") + " "
              + champ(byId, intOf(e, "killerId"));
        }
        return null;
      }
      case "DRAGON_SOUL_GIVEN":
        return t + " " + str(e, "name") + " SOUL secured";
      default:
        return null;
    }
  }

  private static void appendPlates(final StringBuilder sb, final JsonArray frames) {
    final Map<String, Integer> plates = new TreeMap<>();
    for (final JsonElement frameEl : frames) {
      final JsonArray events = frameEl.getAsJsonObject().getAsJsonArray("events");
      if (events == null) {
        continue;
      }
      for (final JsonElement el : events) {
        final JsonObject e = el.getAsJsonObject();
        if ("TURRET_PLATE_DESTROYED".equals(str(e, "type"))) {
          final String lane = str(e, "laneType").replace("_LANE", "").toLowerCase(Locale.US);
          plates.merge(teamName(intOf(e, "teamId")) + " " + lane, 1, Integer::sum);
        }
      }
    }
    if (!plates.isEmpty()) {
      final List<String> parts = new ArrayList<>();
      plates.forEach((k, v) -> parts.add(k + " x" + v));
      sb.append("\nPLATES LOST: ").append(String.join(", ", parts)).append('\n');
    }
  }

  // ── zone mapping ────────────────────────────────────────────────────────

  /**
   * Maps Summoner's Rift coordinates to a named zone. Blue base is at (0,0),
   * red base at (~14870,~14870); mid lane runs along the x=y diagonal and the
   * river along the x+y=MAP anti-diagonal.
   */
  static String zone(final int x, final int y) {
    if (x + y < 4600) {
      return "blue base";
    }
    if (x + y > 2 * MAP - 4600) {
      return "red base";
    }
    if (dist(x, y, 5007, 10471) < 1300) {
      return "baron pit";
    }
    if (dist(x, y, 9866, 4414) < 1300) {
      return "dragon pit";
    }
    // Mid before river: the two bands cross at map center, which is mid lane.
    if (Math.abs(x - y) / 1.414 < 1050) {
      return "mid lane";
    }
    if (Math.abs(x + y - MAP) / 1.414 < 650) {
      return y > x ? "top river" : "bot river";
    }
    final int edge = Math.min(Math.min(x, y), Math.min(MAP - x, MAP - y));
    if (edge < 1500) {
      return y > x ? "top lane" : "bot lane";
    }
    final String side = x + y < MAP ? "blue" : "red";
    return side + (y > x ? " topside jungle" : " botside jungle");
  }

  private static double dist(final int x, final int y, final int cx, final int cy) {
    return Math.hypot((double) x - cx, (double) y - cy);
  }

  // ── shared helpers ──────────────────────────────────────────────────────

  static String mmss(final long ms) {
    return (ms / 60000) + ":" + String.format("%02d", (ms % 60000) / 1000);
  }

  static String teamName(final int teamId) {
    return teamId == 100 ? "blue" : "red";
  }

  /** Champion name for a participantId; killerId 0 means execution/minions. */
  static String champ(final Map<Integer, JsonObject> byId, final int pid) {
    final JsonObject p = byId.get(pid);
    return p == null ? "minions/tower" : str(p, "championName");
  }

  static JsonArray timelineFrames(final String timelineJson) {
    if (timelineJson == null || timelineJson.isBlank()) {
      return null;
    }
    try {
      return JsonParser.parseString(timelineJson).getAsJsonObject()
          .getAsJsonObject("info").getAsJsonArray("frames");
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] could not parse timeline JSON", e);
      return null;
    }
  }

  /** Participant map (participantId -> participant JSON) from raw match JSON. */
  static Map<Integer, JsonObject> participantsById(final String matchDataJson) {
    final Map<Integer, JsonObject> byId = new LinkedHashMap<>();
    final JsonArray participants = JsonParser.parseString(matchDataJson)
        .getAsJsonObject().getAsJsonObject("info").getAsJsonArray("participants");
    for (final JsonElement el : participants) {
      final JsonObject p = el.getAsJsonObject();
      byId.put(p.get("participantId").getAsInt(), p);
    }
    return byId;
  }

  private static String role(final JsonObject p) {
    final String pos = str(p, "teamPosition");
    return pos.isEmpty() ? str(p, "role") : pos;
  }

  private static String str(final JsonObject o, final String key) {
    return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
  }

  private static int intOf(final JsonObject o, final String key) {
    return o != null && o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsInt() : 0;
  }

  private static long longOf(final JsonObject o, final String key) {
    return o != null && o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsLong() : 0L;
  }
}
