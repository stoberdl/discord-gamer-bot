package com.projects.rivals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
  void updateLabelMapsScraperStatuses() {
    assertEquals("profile refreshed", RivalsMatchTracker.updateLabel("refreshed"));
    assertEquals("update on cooldown (30min) - showing latest",
        RivalsMatchTracker.updateLabel("on_cooldown"));
    assertEquals("refresh still processing - showing latest",
        RivalsMatchTracker.updateLabel("timeout"));
    assertEquals("no refresh requested", RivalsMatchTracker.updateLabel("skipped"));
  }

  @Test
  void newestTimestampPicksTheLatestAcrossBatch() {
    final JsonArray batch = new JsonArray();
    batch.add(match("{\"match_uid\":\"a\",\"timestamp\":1784322951}"));
    batch.add(match("{\"match_uid\":\"b\",\"timestamp\":1784763868}"));    batch.add(match("{\"match_uid\":\"c\",\"timestamp\":1784067729}"));
    assertEquals(1784763868L, RivalsMatchTracker.newestTimestamp(batch));
  }

  @Test
  void newestTimestampIsZeroForEmptyOrMissing() {
    assertEquals(0L, RivalsMatchTracker.newestTimestamp(new JsonArray()));
    final JsonArray noTs = new JsonArray();
    noTs.add(match("{\"match_uid\":\"a\"}"));
    assertEquals(0L, RivalsMatchTracker.newestTimestamp(noTs));
  }

  @Test
  void colorTracksWinLossBalance() {
    assertEquals(0x2ecc71, RivalsMatchTracker.colorFor(List.of(match(WIN_COMP))));
    assertEquals(0xe74c3c, RivalsMatchTracker.colorFor(List.of(match(LOSS_COMP))));
    assertEquals(0xf1c40f,
        RivalsMatchTracker.colorFor(List.of(match(WIN_COMP), match(LOSS_COMP))));
  }
}
