package com.projects.rivals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RivalsMatchTrackerTest {

  private static JsonObject match(final String json) {
    return JsonParser.parseString(json).getAsJsonObject();
  }

  private static final String WIN_COMP = """
      {"match_uid":"m1","game_mode_id":2,"mode":"Competitive","map":"YGGSGARD",
       "hero_id":1059,"hero":"Elsa Bloodstone","result":"W",
       "kills":27,"deaths":4,"assists":5,"kda":8.0,
       "mvp":true,"svp":false,"rs_delta":40,"rs_total":4010,"rank":"Platinum 3"}""";

  private static final String LOSS_COMP = """
      {"match_uid":"m2","game_mode_id":2,"mode":"Competitive","map":"KLYNTAR",
       "hero_id":1029,"hero":"Magik","result":"L",
       "kills":8,"deaths":9,"assists":3,"kda":1.2,
       "mvp":false,"svp":true,"rs_delta":-24,"rs_total":3986,"rank":"Platinum 3"}""";

  private static final String WIN_QP = """
      {"match_uid":"m3","game_mode_id":1,"mode":"Quick Play","map":"CENTRAL PARK",
       "hero_id":1047,"hero":"Jeff The Land Shark","result":"W",
       "kills":4,"deaths":2,"assists":21,"kda":12.5,
       "mvp":false,"svp":false,"rs_delta":null,"rs_total":null,"rank":null}""";

  /** Shape the rewritten scraper actually emits: round score, duration, escaped. */
  private static final String WIN_FULL = """
      {"match_uid":"m4","seen":false,"game_mode_id":2,"mode":"Competitive",
       "map":"TOKYO 2099","duration_secs":884,"score_self":3,"score_enemy":2,
       "hero_id":1059,"hero":"Elsa Bloodstone","result":"W",
       "kills":25,"deaths":6,"assists":4,"kda":4.8,"escaped":false,
       "mvp":true,"svp":false,"rs_delta":32,"rs_total":4204,"rank":"Diamond 3"}""";

  private static final String LEAVER = """
      {"match_uid":"m5","game_mode_id":2,"mode":"Competitive","map":"KLYNTAR",
       "hero_id":1029,"hero":"Magik","result":"L","kills":1,"deaths":7,"assists":0,
       "kda":0.1,"escaped":true,"mvp":false,"svp":false,
       "rs_delta":-30,"rs_total":3950,"rank":"Diamond 3"}""";

  @BeforeEach
  void injectEmojis() {
    RivalsHeroEmoji.setTagsForTest(Map.of(
        "1059", "<:mr_elsa_bloodstone:1>",
        "name:elsa bloodstone", "<:mr_elsa_bloodstone:1>"));
  }

  @AfterEach
  void resetEmojis() {
    RivalsHeroEmoji.setTagsForTest(null);
  }

  @Test
  void matchLinesRenderResultKdaMapAndRs() {
    final String lines = RivalsMatchTracker.buildMatchLines(
        List.of(match(WIN_COMP), match(LOSS_COMP), match(WIN_QP)));

    assertTrue(lines.contains(
        "<:mr_elsa_bloodstone:1> **W** Elsa Bloodstone · 27/4/5 (8.0) · Competitive"
        + " · YGGSGARD · **+40 RS** (Platinum 3) · 🏅 MVP"));
    assertTrue(lines.contains("**L** Magik · 8/9/3 (1.2) · Competitive · KLYNTAR"
        + " · **-24 RS** (Platinum 3) · 🎖️ SVP"));
    // Quick Play line has no RS segment
    assertTrue(lines.contains("**W** Jeff The Land Shark · 4/2/21 (12.5)"
        + " · Quick Play · CENTRAL PARK"));
    assertEquals(3, lines.split("\n").length);
  }

  @Test
  void matchLineIncludesRoundScoreWhenPresent() {
    final String lines = RivalsMatchTracker.buildMatchLines(List.of(match(WIN_FULL)));
    assertTrue(lines.contains("· TOKYO 2099 · 3-2 · **+32 RS** (Diamond 3) · 🏅 MVP"),
        lines);
  }

  @Test
  void matchLineOmitsRoundScoreWhenAbsent() {
    // Older payloads have no score_info: the line must not grow a stray "0-0".
    final String lines = RivalsMatchTracker.buildMatchLines(List.of(match(WIN_COMP)));
    assertFalse(lines.contains("0-0"), lines);
  }

  @Test
  void matchLineFlagsLeavers() {
    final String lines = RivalsMatchTracker.buildMatchLines(List.of(match(LEAVER)));
    assertTrue(lines.contains("🚪 left"), lines);
  }

  @Test
  void summaryCountsRecordAndRs() {
    final String summary = RivalsMatchTracker.buildSummary(
        List.of(match(WIN_COMP), match(LOSS_COMP), match(WIN_QP)));
    // 2W-1L 67%, net +16 RS, current RS from the last comp match in the batch
    assertEquals("**2W-1L** (67%) · net **+16 RS** · now **3986 RS** (Platinum 3)"
        + " · 🏅 1 MVP · 🎖️ 1 SVP", summary);
  }

  @Test
  void summaryWithoutCompMatchesOmitsRs() {
    final String summary = RivalsMatchTracker.buildSummary(List.of(match(WIN_QP)));
    assertEquals("**1W-0L** (100%)", summary);
    assertFalse(summary.contains("net"));
  }

  @Test
  void summaryAddsPlaytimeOnlyWhenDurationsArePresent() {
    assertTrue(RivalsMatchTracker.buildSummary(List.of(match(WIN_FULL))).endsWith(" · 15m"));
    // no duration_secs in the batch -> no trailing time segment at all
    // (plain contains("m") would false-positive on "Platinum")
    assertFalse(RivalsMatchTracker.buildSummary(List.of(match(WIN_COMP)))
        .matches(".* · \\d+[hm].*"));
  }

  @Test
  void formatDurationRollsOverIntoHours() {
    assertEquals("15m", RivalsMatchTracker.formatDuration(884));
    assertEquals("47m", RivalsMatchTracker.formatDuration(47 * 60));
    assertEquals("1h 24m", RivalsMatchTracker.formatDuration(84 * 60));
    assertEquals("2h 0m", RivalsMatchTracker.formatDuration(120 * 60));
  }

  @Test
  void unknownHeroFallsBackToTextOnly() {
    final String lines = RivalsMatchTracker.buildMatchLines(List.of(match(LOSS_COMP)));
    // hero 1029 has no injected emoji: the line starts directly with the result
    assertTrue(lines.startsWith("**L** Magik"));
  }

  @Test
  void profileDescriptionCombinesLinesAndSummary() {
    final String desc = RivalsMatchTracker.buildProfileDescription(
        List.of(match(WIN_COMP), match(LOSS_COMP)));
    assertTrue(desc.contains("**W** Elsa Bloodstone"));
    assertTrue(desc.contains("\n\n**1W-1L** (50%)"));
    assertTrue(desc.length() <= 4000);
  }

  @Test
  void longSessionDropsOldestLinesButKeepsTheNewestAndTheFullRecord() {
    // A marathon session must not blow the 4096 embed cap.
    final List<JsonObject> many = new ArrayList<>();
    for (int i = 0; i < 60; i++) {
      many.add(match(WIN_FULL));
    }
    many.add(match(LOSS_COMP));    final String desc = RivalsMatchTracker.buildProfileDescription(many);

    assertTrue(desc.length() <= 4000, "was " + desc.length());
    assertTrue(desc.contains("earlier_"), desc.substring(0, 60));
    assertTrue(desc.contains("**L** Magik"), "newest match was trimmed");
    // the summary still reflects every match, not just the rendered ones
    assertTrue(desc.contains("**60W-1L**"), desc.substring(desc.length() - 120));
  }

  @Test
  void updateLabelMapsScraperStatuses() {
    assertEquals("profile refreshed", RivalsMatchTracker.updateLabel("refreshed"));
    assertEquals("update on cooldown (30min) - showing latest",
        RivalsMatchTracker.updateLabel("on_cooldown"));
    assertEquals("refresh still processing - showing latest",
        RivalsMatchTracker.updateLabel("timeout"));
    assertEquals("no refresh requested", RivalsMatchTracker.updateLabel("skipped"));
  }

  @Test
  void duoMergePoolsMatchesAcrossPlayersAndComputesWinRate() {
    final var a = new RivalsMatchTracker.RivalsDuo("42", "PIDF Agent", 29, 16);
    final var b = new RivalsMatchTracker.RivalsDuo("42", "PIDF Agent", 11, 4);
    final var merged = a.merge(b);
    assertEquals(40, merged.matches());
    assertEquals(20, merged.wins());
    assertEquals(50, merged.winRate());
    assertEquals("PIDF Agent", merged.name());
  }

  @Test
  void duoWinRateIsNegativeWithNoGames() {
    assertEquals(-1, new RivalsMatchTracker.RivalsDuo("7", "Nobody", 0, 0).winRate());
  }

  @Test
  void jitterSpreadsDelaysAroundTheNominalValue() {
    // 60 should land roughly 40-80, 15 roughly 7-25 (the spec'd shape).
    for (final long base : new long[] {60, 15, 3, 12, 20}) {
      long lo = Long.MAX_VALUE;
      long hi = Long.MIN_VALUE;
      for (int i = 0; i < 4000; i++) {
        final long v = RivalsMatchTracker.jitter(base);
        lo = Math.min(lo, v);
        hi = Math.max(hi, v);
        assertTrue(v >= 1, "jitter must never schedule sooner than a minute: " + v);
      }
      assertTrue(lo < base && hi > base,
          "base " + base + " should span it, got " + lo + ".." + hi);
      assertTrue(lo >= Math.round(base * 0.5) && hi <= Math.round(base * 1.6),
          "base " + base + " ranged " + lo + ".." + hi);
    }
  }

  @Test
  void jitterNeverReturnsZeroForTinyBases() {
    for (int i = 0; i < 100; i++) {
      assertTrue(RivalsMatchTracker.jitter(1) >= 1);
      assertTrue(RivalsMatchTracker.jitter(0) >= 1);
    }
  }

  @Test
  void squadGamesPostOnlyOneScoreboard() {
    // Three tracked players in one lobby share a match_uid - the first cycle to
    // reach it claims the board, the other two must not repost it.
    final String shared = "squad_" + System.nanoTime();
    assertTrue(RivalsMatchTracker.markScoreboardPosted(shared));
    assertFalse(RivalsMatchTracker.markScoreboardPosted(shared));
    assertFalse(RivalsMatchTracker.markScoreboardPosted(shared));
    // a different match is unaffected
    assertTrue(RivalsMatchTracker.markScoreboardPosted(shared + "_b"));
  }

  @Test
  void colorTracksWinLossBalance() {
    assertEquals(0x2ecc71, RivalsMatchTracker.colorFor(List.of(match(WIN_COMP))));
    assertEquals(0xe74c3c, RivalsMatchTracker.colorFor(List.of(match(LOSS_COMP))));
    assertEquals(0xf1c40f,
        RivalsMatchTracker.colorFor(List.of(match(WIN_COMP), match(LOSS_COMP))));
  }
}
