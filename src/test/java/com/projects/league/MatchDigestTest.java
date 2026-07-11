package com.projects.league;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Tests for the programmatic match digest: map zone resolution, digest content
 * (player table, event log, jungle pathing), and build-order extraction with
 * ITEM_UNDO correction. Runs fully offline on synthetic Riot JSON - item names
 * may be unresolved ("Item#id") without network, so assertions avoid them.
 */
class MatchDigestTest {

  // ── zone mapping ────────────────────────────────────────────────────────

  @Test
  @DisplayName("zone() maps Summoner's Rift coordinates to named zones")
  void zoneMapping() {
    assertEquals("blue base", MatchDigest.zone(400, 400));
    assertEquals("red base", MatchDigest.zone(14400, 14400));
    assertEquals("baron pit", MatchDigest.zone(5007, 10471));
    assertEquals("dragon pit", MatchDigest.zone(9866, 4414));
    assertEquals("mid lane", MatchDigest.zone(7435, 7435));
    assertEquals("top lane", MatchDigest.zone(1000, 12000));
    assertEquals("bot lane", MatchDigest.zone(12000, 1000));
    assertEquals("top river", MatchDigest.zone(6000, 8870));
    assertEquals("bot river", MatchDigest.zone(8870, 6000));
    assertEquals("blue topside jungle", MatchDigest.zone(4000, 6500));
    assertEquals("blue botside jungle", MatchDigest.zone(6500, 4000));
    assertEquals("red topside jungle", MatchDigest.zone(9000, 11000));
    assertEquals("red botside jungle", MatchDigest.zone(11000, 9000));
  }

  // ── synthetic match fixtures ────────────────────────────────────────────

  private static String matchJson() {
    return """
        {"info":{"gameMode":"CLASSIC","gameDuration":1200,"gameVersion":"16.13.1","queueId":420,
         "participants":[
           {"participantId":1,"teamId":100,"riotIdGameName":"Player7","championName":"Graves",
            "teamPosition":"JUNGLE","kills":5,"deaths":2,"assists":3,
            "totalDamageDealtToChampions":20000,"goldEarned":12000,"totalMinionsKilled":30,
            "neutralMinionsKilled":150,"visionScore":25,"win":true,
            "item0":1055,"item1":2003,"item2":0},
           {"participantId":6,"teamId":200,"riotIdGameName":"Enemy","championName":"Ahri",
            "teamPosition":"MIDDLE","kills":2,"deaths":5,"assists":1,
            "totalDamageDealtToChampions":15000,"goldEarned":9000,"totalMinionsKilled":180,
            "neutralMinionsKilled":0,"visionScore":15,"win":false,
            "item0":0,"item1":0,"item2":0}],
         "teams":[{"teamId":100,"win":true},{"teamId":200,"win":false}]}}
        """;
  }

  private static String timelineJson() {
    return """
        {"info":{"frames":[
          {"events":[],"participantFrames":{}},
          {"events":[
             {"type":"ITEM_PURCHASED","participantId":1,"itemId":1055,"timestamp":7000},
             {"type":"ITEM_PURCHASED","participantId":1,"itemId":2003,"timestamp":8000},
             {"type":"ITEM_PURCHASED","participantId":1,"itemId":3070,"timestamp":9000},
             {"type":"ITEM_UNDO","participantId":1,"beforeId":3070,"afterId":0,"timestamp":9500},
             {"type":"SKILL_LEVEL_UP","participantId":1,"skillSlot":1,"timestamp":10000},
             {"type":"SKILL_LEVEL_UP","participantId":1,"skillSlot":2,"timestamp":70000},
             {"type":"CHAMPION_KILL","killerId":1,"victimId":6,"timestamp":95000,
              "position":{"x":7435,"y":7435},"shutdownBounty":0},
             {"type":"CHAMPION_KILL","killerId":6,"victimId":1,"timestamp":100000,
              "position":{"x":9866,"y":4414},"shutdownBounty":150,
              "assistingParticipantIds":[1]},
             {"type":"ELITE_MONSTER_KILL","killerId":1,"killerTeamId":100,
              "monsterType":"DRAGON","monsterSubType":"FIRE_DRAGON","timestamp":110000,
              "position":{"x":9866,"y":4414}},
             {"type":"TURRET_PLATE_DESTROYED","killerId":1,"teamId":200,
              "laneType":"MID_LANE","timestamp":115000,"position":{"x":8955,"y":8510}}],
           "participantFrames":{
             "1":{"participantId":1,"position":{"x":4000,"y":6500},
                  "jungleMinionsKilled":8,"minionsKilled":0,"totalGold":800,"xp":500},
             "6":{"participantId":6,"position":{"x":7435,"y":7435},
                  "jungleMinionsKilled":0,"minionsKilled":10,"totalGold":600,"xp":450}}}
        ]}}
        """;
  }

  // ── digest content ──────────────────────────────────────────────────────

  @Test
  @DisplayName("digest contains player table with KDA, kp and blue/red teams")
  void digestPlayerTable() {
    final String digest = MatchDigest.build(matchJson(), timelineJson());
    assertTrue(digest.contains("BLUE (WIN):"), digest);
    assertTrue(digest.contains("RED (LOSS):"), digest);
    assertTrue(digest.contains("Graves \"Player7\" JUNGLE: 5/2/3"), digest);
    assertTrue(digest.contains("kp"), digest);
    // 30 lane cs + 150 jungle cs over 20 min
    assertTrue(digest.contains("cs 180(9.0/m)"), digest);
  }

  @Test
  @DisplayName("digest event log resolves names, zones, solo kills and shutdowns")
  void digestEventLog() {
    final String digest = MatchDigest.build(matchJson(), timelineJson());
    assertTrue(digest.contains("1:35 Graves killed Ahri @mid lane SOLO"), digest);
    assertTrue(digest.contains("1:40 Ahri (+Graves) killed Graves @dragon pit shutdown 150g"),
        digest);
    assertTrue(digest.contains("1:50 blue took FIRE_DRAGON (Graves)"), digest);
    assertTrue(digest.contains("PLATES LOST: red mid x1"), digest);
    // raw ids must never leak
    assertFalse(digest.contains("participantId"), digest);
    assertFalse(digest.contains("team 100"), digest);
    assertFalse(digest.contains("teamId"), digest);
  }

  @Test
  @DisplayName("digest includes jungle pathing track for junglers")
  void digestJunglePathing() {
    final String digest = MatchDigest.build(matchJson(), timelineJson());
    assertTrue(digest.contains("JUNGLE PATHING"), digest);
    assertTrue(digest.contains("Graves (blue): 1m blue topside jungle +8"), digest);
  }

  @Test
  @DisplayName("digest survives a missing timeline")
  void digestWithoutTimeline() {
    final String digest = MatchDigest.build(matchJson(), null);
    assertTrue(digest.contains("Graves \"Player7\""), digest);
    assertFalse(digest.contains("EVENT LOG"), digest);
  }

  // ── build order extraction ──────────────────────────────────────────────

  @Test
  @DisplayName("buildOrders extracts purchases with undo correction and skill order")
  void buildOrders() {
    final String out = LeagueAnalyzer.buildOrders(
        matchJson(), timelineJson(), List.of("Player7 (Graves)"));
    assertTrue(out.contains("BUILD - Graves \"Player7\" (JUNGLE, blue)"), out);
    // 3 purchases minus 1 undo = 2 item entries with timestamps
    assertTrue(out.contains("0:07"), out);
    assertTrue(out.contains("0:08"), out);
    assertFalse(out.contains("0:09 "), "undone purchase should be removed:\n" + out);
    assertTrue(out.contains("skill order: Q W"), out);
    assertTrue(out.contains("final items:"), out);
    // untracked players get no build block
    assertFalse(out.contains("Ahri"), out);
  }
}
