package com.projects.rivals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RivalsScoreboardTest {

  /** Trimmed from a real /api/matches payload (5517266_1785196601_1245032_11001_12). */
  private static final String MATCH = """
      {"match_uid":"m1","mode":"Competitive","duration_secs":884,"replay_id":"10309690985",
       "players":[
        {"uid":"1488714675","name":"Player2","camp":1,"is_win":true,"hero_id":1014,
         "hero":"The Punisher","kills":49,"deaths":7,"assists":17,"damage":25595,"heal":805,
         "level":14,"rank":"Diamond 2","mvp":false,"svp":false},
        {"uid":"775211075","name":"Luigi4All","camp":1,"is_win":true,"hero_id":1033,
         "hero":"Black Widow","kills":39,"deaths":11,"assists":9,"damage":23391,"heal":0,
         "level":13,"rank":"Diamond 3","mvp":true,"svp":false},
        {"uid":"384076188","name":"Player3","camp":1,"is_win":true,"hero_id":1053,
         "hero":"Emma Frost","kills":25,"deaths":6,"assists":4,"damage":18764,"heal":0,
         "level":13,"rank":"Diamond 3","mvp":false,"svp":false},
        {"uid":"6266814","name":"Geoerge","camp":0,"is_win":false,"hero_id":1048,
         "hero":"Psylocke","kills":22,"deaths":16,"assists":3,"damage":22928,"heal":72,
         "level":14,"rank":"Diamond 2","mvp":false,"svp":true},
        {"uid":"999","name":"ikymud","camp":0,"is_win":false,"hero_id":1025,
         "hero":"Cloak & Dagger","kills":12,"deaths":7,"assists":25,"damage":7077,"heal":47193,
         "level":13,"rank":"Diamond 3","mvp":false,"svp":false}]}""";

  private static JsonObject match() {
    return JsonParser.parseString(MATCH).getAsJsonObject();
  }

  @BeforeEach
  void injectEmojis() {
    RivalsHeroEmoji.setTagsForTest(Map.of("1014", "<:mr_the_punisher:1>"));
    RivalsRankEmoji.setTagsForTest(Map.of(
        "level:14", "<:rr_diamond:2>",
        "level:13", "<:rr_diamond:2>",
        "mvp", "<:rr_mvp:3>",
        "svp", "<:rr_svp:4>"));
  }

  @AfterEach
  void reset() {
    RivalsHeroEmoji.setTagsForTest(null);
    RivalsRankEmoji.setTagsForTest(null);
  }

  @Test
  void splitPutsTheTrackedCrewOnOurSideRegardlessOfCamp() {
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(match(), Set.of("384076188"), ours, theirs);
    assertEquals(3, ours.size());
    assertEquals(2, theirs.size());
    // sorted by kills descending
    assertEquals(49, ours.get(0).get("kills").getAsInt());
    assertEquals(25, ours.get(2).get("kills").getAsInt());
  }

  @Test
  void splitFallsBackToTheWinningTeamWhenNobodyIsTracked() {
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(match(), Set.of(), ours, theirs);
    assertTrue(ours.stream().allMatch(p -> p.get("is_win").getAsBoolean()));
    assertEquals(3, ours.size());
  }

  @Test
  void playerRowLeadsWithHeroAndRankEmojiAndBoldsTrackedPlayers() {
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(match(), Set.of("1488714675"), ours, theirs);
    final String row = RivalsScoreboard.playerRow(ours.get(0), true);
    assertEquals("<:mr_the_punisher:1> <:rr_diamond:2> **Player2** `49/7/17` · 25.6k dmg · 805 heal",
        row);
  }

  @Test
  void oddsRenderOnTheRightOfTheRowNotTheLeft() {
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(match(), Set.of("1488714675"), ours, theirs);
    final String row = RivalsScoreboard.playerRow(ours.get(0), true, "<:ai_54:9>.9%");
    assertTrue(row.endsWith("<:ai_54:9>.9%"), row);
    assertTrue(row.startsWith("<:mr_the_punisher:1>"), row);
  }

  @Test
  void everyPlayerOnBothTeamsGetsAnOddsColumn() {
    // The whole point of the hero-pick number: the enemy team and untracked
    // teammates used to render blank because pricing them needed a profile read.
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(match(), Set.of("1488714675"), ours, theirs);
    final Map<String, String> odds = Map.of(
        "1488714675", "<:ai_54:9>.9%", "775211075", "<:ai_61:9>.0%",
        "384076188", "<:ai_47:9>.3%", "6266814", "<:ai_45:9>.1%",
        "999", "<:ai_38:9>.9%");
    for (final String block : List.of(
        RivalsScoreboard.teamBlock(ours, Set.of("1488714675"), odds),
        RivalsScoreboard.teamBlock(theirs, Set.of("1488714675"), odds))) {
      for (final String line : block.split("\n")) {
        assertTrue(line.contains("%"), "row had no odds: " + line);
      }
    }
  }

  @Test
  void oddsKeyFallsBackToTheHandleWhenThereIsNoUid() {
    // tracker.gg identifies strangers only by handle, and those are exactly the
    // rows that were blank before.
    final JsonObject named = JsonParser.parseString(
        "{\"name\":\"Bomb Voyage69\",\"hero_id\":1018}").getAsJsonObject();
    assertEquals("name:bomb voyage69", RivalsScoreboard.oddsKey(named));

    final JsonObject withUid = JsonParser.parseString(
        "{\"uid\":\"42\",\"name\":\"Player1\"}").getAsJsonObject();
    assertEquals("42", RivalsScoreboard.oddsKey(withUid));

    final String row = RivalsScoreboard.playerRow(named, false, "<:ai_45:9>.1%");
    assertTrue(row.endsWith("<:ai_45:9>.1%"), row);
  }

  @Test
  void untrackedPlayersAreNotBolded() {
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(match(), Set.of("1488714675"), ours, theirs);
    assertFalse(RivalsScoreboard.playerRow(ours.get(1), false).contains("**"));
  }

  @Test
  void mvpAndSvpBadgesAppendToTheRightPlayers() {
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(match(), Set.of("1488714675"), ours, theirs);
    assertTrue(RivalsScoreboard.playerRow(ours.get(1), false).endsWith("<:rr_mvp:3>"));
    assertTrue(RivalsScoreboard.teamBlock(theirs, Set.of()).contains("<:rr_svp:4>"));
  }

  @Test
  void healOnlyShowsForPlayersWhoHealed() {
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(match(), Set.of("1488714675"), ours, theirs);
    // Black Widow healed 0 -> no heal segment
    assertFalse(RivalsScoreboard.playerRow(ours.get(1), false).contains("heal"));
    // Cloak & Dagger healed 47193 -> shown, compacted
    assertTrue(RivalsScoreboard.teamBlock(theirs, Set.of()).contains("47.2k heal"));
  }

  @Test
  void teamsAreOrderedTankThenDamageThenSupport() {
    final String comp = """
        {"mode":"Competitive","timestamp":1785197775,"players":[
         {"uid":"a","name":"supp","camp":1,"is_win":true,"role":"Support","kills":5,"hero_id":1},
         {"uid":"b","name":"dps1","camp":1,"is_win":true,"role":"Damage","kills":20,"hero_id":2},
         {"uid":"c","name":"tank","camp":1,"is_win":true,"role":"Tank","kills":9,"hero_id":3},
         {"uid":"d","name":"dps2","camp":1,"is_win":true,"role":"Damage","kills":30,"hero_id":4}]}""";
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(JsonParser.parseString(comp).getAsJsonObject(),
        Set.of("a"), ours, theirs);
    assertEquals(List.of("tank", "dps2", "dps1", "supp"),
        ours.stream().map(p -> p.get("name").getAsString()).toList());
  }

  @Test
  void roleRankHandlesBothNamingSchemesAndUnknowns() {
    assertEquals(0, RivalsScoreboard.roleRank("Tank"));
    assertEquals(0, RivalsScoreboard.roleRank("Vanguard"));
    assertEquals(1, RivalsScoreboard.roleRank("Damage"));
    assertEquals(1, RivalsScoreboard.roleRank("Duelist"));
    assertEquals(2, RivalsScoreboard.roleRank("Support"));
    assertEquals(2, RivalsScoreboard.roleRank("Strategist"));
    assertEquals(3, RivalsScoreboard.roleRank(null));
    assertEquals(3, RivalsScoreboard.roleRank("Mystery"));
  }

  @Test
  void embedTimestampIsWhenTheGameWasPlayedNotWhenWePosted() {
    final JsonObject m = match();
    m.addProperty("timestamp", 1785197775L);
    final MessageEmbed e = RivalsScoreboard.build(m, Set.of("1488714675"));
    assertEquals(1785197775L, e.getTimestamp().toEpochSecond());
  }

  @Test
  void finalBlowsAndSoloKillsRenderWhenPresent() {
    final String withStats = """
        {"mode":"Competitive","players":[
         {"uid":"a","name":"punish","camp":1,"is_win":true,"role":"Damage","hero_id":1014,
          "kills":49,"deaths":7,"assists":17,"damage":25595,"final_blows":25,"solo_kills":10}]}""";
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(JsonParser.parseString(withStats).getAsJsonObject(),
        Set.of("a"), ours, theirs);
    assertTrue(RivalsScoreboard.playerRow(ours.get(0), true).endsWith("· 25fb/10sk"),
        RivalsScoreboard.playerRow(ours.get(0), true));
  }

  @Test
  void finalBlowsSectionIsOmittedWhenBothAreZero() {
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(match(), Set.of("1488714675"), ours, theirs);
    assertFalse(RivalsScoreboard.playerRow(ours.get(0), true).contains("fb"),
        RivalsScoreboard.playerRow(ours.get(0), true));
  }

  @Test
  void compactShortensThousands() {
    assertEquals("805", RivalsScoreboard.compact(805));
    assertEquals("25.6k", RivalsScoreboard.compact(25595));
    assertEquals("47.2k", RivalsScoreboard.compact(47193));
    assertEquals("142k", RivalsScoreboard.compact(142366));
    assertEquals("0", RivalsScoreboard.compact(0));
  }

  @Test
  void teamBlockStaysUnderDiscordsFieldLimit() {
    final List<JsonObject> many = new ArrayList<>();
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    RivalsScoreboard.splitTeams(match(), Set.of("1488714675"), ours, theirs);
    for (int i = 0; i < 60; i++) {
      many.add(ours.get(0));
    }
    assertTrue(RivalsScoreboard.teamBlock(many, Set.of()).length() <= 1024);
  }

  @Test
  void embedTitleReportsResultModeAndDuration() {
    final MessageEmbed e = RivalsScoreboard.build(match(), Set.of("1488714675"));
    assertEquals("🟢 VICTORY  ·  Competitive  ·  14m44s", e.getTitle());
    assertEquals(0x2ecc71, e.getColorRaw());
    assertEquals(2, e.getFields().size());
    assertTrue(e.getFooter().getText().contains("replay 10309690985"));
  }

  @Test
  void embedTitleCarriesTheMapAndTheFooterNamesTheSource() {
    // The map is stashed on the payload by the tracker from the history row -
    // neither match-detail endpoint resolves a map NAME.
    final JsonObject m = match();
    m.addProperty("_map", "KLYNTAR");
    m.addProperty("_mode_name", "DOMINATION");
    m.addProperty("match_source", "tracker");
    final MessageEmbed e = RivalsScoreboard.build(m, Set.of("1488714675"));
    assertEquals("🟢 VICTORY  ·  Competitive  ·  KLYNTAR  ·  14m44s", e.getTitle());
    assertTrue(e.getFooter().getText().startsWith("tracker.gg"), e.getFooter().getText());
    assertTrue(e.getFooter().getText().contains("DOMINATION"), e.getFooter().getText());
  }

  @Test
  void embedOmitsTheMapWhenWeCouldNotResolveOne() {
    // rivalsmeta's bundled map table is missing newer maps; the title must not
    // grow a stray separator.
    final MessageEmbed e = RivalsScoreboard.build(match(), Set.of("1488714675"));
    assertEquals("🟢 VICTORY  ·  Competitive  ·  14m44s", e.getTitle());
    assertTrue(e.getFooter().getText().startsWith("rivalsmeta"), e.getFooter().getText());
  }

  @Test
  void embedFlipsToDefeatWhenTheTrackedCrewLost() {
    // track someone on the losing camp
    final MessageEmbed e = RivalsScoreboard.build(match(), Set.of("6266814"));
    assertTrue(e.getTitle().startsWith("🔴 DEFEAT"));
    assertEquals(0xe74c3c, e.getColorRaw());
  }
}
