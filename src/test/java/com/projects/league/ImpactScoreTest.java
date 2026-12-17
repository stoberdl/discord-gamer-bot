package com.projects.league;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Tests for the 0-100 impact score: a dominant winner must outscore a feeding loser,
 * scores stay in range, non-CLASSIC modes are skipped, and formatting picks the right
 * tier (including the shiny 90+ line). Fully offline on synthetic JSON.
 */
class ImpactScoreTest {

  /** Ten-player CLASSIC match: participant 1 hard-carries blue, participant 6 ints red. */
  private static String matchJson() {
    final StringBuilder parts = new StringBuilder();
    final String[] roles = {"TOP", "JUNGLE", "MIDDLE", "BOTTOM", "UTILITY"};
    for (int pid = 1; pid <= 10; pid++) {
      final boolean blue = pid <= 5;
      final boolean carry = pid == 1;
      final boolean feeder = pid == 6;
      if (pid > 1) {
        parts.append(',');
      }
      parts.append(String.format(
          "{\"participantId\":%d,\"teamId\":%d,\"riotIdGameName\":\"P%d\","
              + "\"championName\":\"C%d\",\"teamPosition\":\"%s\",\"win\":%b,"
              + "\"kills\":%d,\"deaths\":%d,\"assists\":%d,"
              + "\"totalDamageDealtToChampions\":%d,\"goldEarned\":%d,"
              + "\"totalMinionsKilled\":%d,\"neutralMinionsKilled\":0,"
              + "\"visionScore\":%d,\"damageDealtToObjectives\":%d}",
          pid, blue ? 100 : 200, pid, pid, roles[(pid - 1) % 5], blue,
          carry ? 15 : (feeder ? 0 : 3),
          carry ? 1 : (feeder ? 12 : 4),
          carry ? 8 : 3,
          carry ? 40000 : (feeder ? 4000 : 15000),
          carry ? 15000 : (feeder ? 6000 : 10000),
          carry ? 220 : (feeder ? 90 : 150),
          carry ? 30 : 15,
          carry ? 12000 : 3000));
    }
    return "{\"info\":{\"gameMode\":\"CLASSIC\",\"gameDuration\":1800,"
        + "\"participants\":[" + parts + "]}}";
  }

  @Test
  @DisplayName("carry on winning team outscores feeder on losing team")
  void carryBeatsFeeder() {
    final List<ImpactScore.PlayerScore> scores = ImpactScore.scoreTracked(
        matchJson(), null, List.of("P1 (C1)", "P6 (C6)"));
    assertEquals(2, scores.size());
    final int carry = scores.stream().filter(s -> s.name().equals("P1"))
        .findFirst().orElseThrow().score();
    final int feeder = scores.stream().filter(s -> s.name().equals("P6"))
        .findFirst().orElseThrow().score();
    assertTrue(carry >= 70, "carry should score high, got " + carry);
    assertTrue(feeder <= 30, "feeder should score low, got " + feeder);
    assertTrue(carry >= 0 && carry <= 100 && feeder >= 0 && feeder <= 100);
  }

  @Test
  @DisplayName("scoreAll rates the whole lobby")
  void scoreAllRatesEveryone() {
    final List<ImpactScore.PlayerScore> scores = ImpactScore.scoreAll(matchJson(), null);
    assertEquals(10, scores.size());
    assertTrue(scores.stream().allMatch(s -> s.score() >= 0 && s.score() <= 100));
  }

  @Test
  @DisplayName("non-CLASSIC modes and untracked players produce no scores")
  void skipsNonClassicAndUntracked() {
    final String arena = matchJson().replace("CLASSIC", "CHERRY");
    assertTrue(ImpactScore.scoreTracked(arena, null, List.of("P1 (C1)")).isEmpty());
    assertTrue(ImpactScore.scoreTracked(matchJson(), null, List.of("Nobody")).isEmpty());
    assertEquals("analysis", ImpactScore.decorate("analysis", arena, null, List.of("P1 (C1)")));
  }

  @Test
  @DisplayName("coach adjustment is capped at +-15 and the final score stays 0-100")
  void coachAdjustmentIsCapped() {
    final List<ImpactScore.PlayerScore> base = List.of(
        new ImpactScore.PlayerScore("a", "Ahri", 95),
        new ImpactScore.PlayerScore("b", "Kog'Maw", 10),
        new ImpactScore.PlayerScore("c", "Lux", 50));
    final java.util.Map<String, ImpactScore.Adjust> adj = java.util.Map.of(
        "ahri", new ImpactScore.Adjust(10, "won con"),
        "kogmaw", new ImpactScore.Adjust(-40, "fed"));
    final List<ImpactScore.PlayerScore> out = ImpactScore.adjusted(base, adj);
    assertEquals(100, out.get(0).score());
    assertEquals(0, out.get(1).score()); // -40 clamps to -15, 10-15 floors at 0
    assertEquals(50, out.get(2).score()); // no adjustment: base kept
    assertEquals(-ImpactScore.MAX_ADJUST, ImpactScore.clampAdjust(-40));
    assertEquals("kogmaw", ImpactScore.champKey("Kog'Maw"));
  }

  @Test
  @DisplayName("score log keeps base, adjustment and final once per match")
  void scoreLogWritesOncePerMatch(@org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir)
      throws Exception {
    final java.nio.file.Path old = ImpactScoreLog.file;
    ImpactScoreLog.file = dir.resolve("impact_scores.jsonl");
    try {
      final String match = matchJson().replace("{\"info\"",
          "{\"metadata\":{\"matchId\":\"NA1_1\"},\"info\"");
      final int base = ImpactScore.scoreAll(match, null).stream()
          .filter(s -> s.champion().equals("C1")).findFirst().orElseThrow().score();
      final java.util.Map<String, ImpactScore.Adjust> adj =
          java.util.Map.of("c1", new ImpactScore.Adjust(-12, "lane thrown"));
      ImpactScoreLog.record(match, null, adj, java.util.Set.of());
      ImpactScoreLog.record(match, null, adj, java.util.Set.of()); // retry: no duplicates
      final List<String> lines = java.nio.file.Files.readAllLines(ImpactScoreLog.file);
      assertEquals(10, lines.size());
      final com.google.gson.JsonObject c1 = lines.stream()
          .map(l -> com.google.gson.JsonParser.parseString(l).getAsJsonObject())
          .filter(o -> o.get("champion").getAsString().equals("C1")).findFirst().orElseThrow();
      assertEquals(base, c1.get("base").getAsInt());
      assertEquals(-12, c1.get("adjust").getAsInt());
      assertEquals(Math.max(0, base - 12), c1.get("final").getAsInt());
      assertEquals("lane thrown", c1.get("reason").getAsString());
      assertEquals("TOP", c1.get("role").getAsString());
      assertTrue(lines.stream().anyMatch(l -> l.contains("\"adjust\":0")));
    } finally {
      ImpactScoreLog.file = old;
    }
  }

  @Test
  @DisplayName("coach prompt lists every base score")
  void coachPromptListsBaseScores() {
    final String block = LeagueAnalyzer.impactBlock(matchJson(), null);
    assertEquals(11, block.lines().count()); // header + 10 players
    assertTrue(block.contains("P1 | C1 | TOP | "));
    assertTrue(block.contains("| W | base "));
    assertEquals("", LeagueAnalyzer.impactBlock(matchJson().replace("CLASSIC", "CHERRY"), null));
  }

  @Test
  @DisplayName("swiftplay scores like CLASSIC")
  void swiftplayGetsScores() {
    final String swift = matchJson().replace("CLASSIC", "SWIFTPLAY");
    assertEquals(ImpactScore.scoreAll(matchJson(), null),
        ImpactScore.scoreAll(swift, null));
  }

  @Test
  @DisplayName("decorate appends AI Score emoji to the player's coaching header")
  void decorateHeaders() {
    ImpactScore.setEmojiTagsForTest(java.util.Map.of(
        "93", "<a:ai_93:111>", "12", "<:ai_12:222>"));
    try {
      final String analysis = "**Summary**\nblah blah Player7 inted\n\n"
          + "**Player7 - Warwick**\ngreat pathing\n\n**Player6 - Zed**\nno vision";
      final String out = ImpactScore.decorate(analysis, List.of(
          new ImpactScore.PlayerScore("Player7", "Warwick", 93),
          new ImpactScore.PlayerScore("Player6", "Zed", 12)));
      assertTrue(out.contains("**Player7 - Warwick** - AI Score: <a:ai_93:111>"), out);
      assertTrue(out.contains("**Player6 - Zed** - AI Score: <:ai_12:222>"), out);
      // prose mentioning a name must NOT be decorated
      assertTrue(out.contains("blah blah Player7 inted\n"), out);
    } finally {
      ImpactScore.setEmojiTagsForTest(null);
    }
  }

  @Test
  @DisplayName("summary champion mentions get score emojis, even for untracked players")
  void decorateSummaryChampions() {
    ImpactScore.setEmojiTagsForTest(java.util.Map.of(
        "93", "<a:ai_93:111>", "12", "<:ai_12:222>", "55", "<:ai_55:333>"));
    try {
      final String analysis = "**Summary**\n"
          + "- Rek'Sai took over early while Lee Sin got outpathed\n"
          + "- Viego cleaned up the fight Vi started, then Rek'Sai sealed it\n\n"
          + "**Player7 - RekSai**\nRek'Sai pathing was clean";
      final String out = ImpactScore.decorate(analysis,
          List.of(new ImpactScore.PlayerScore("Player7", "RekSai", 93)),
          List.of(new ImpactScore.PlayerScore("Player7", "RekSai", 93),
              new ImpactScore.PlayerScore("Enemy", "LeeSin", 12),
              new ImpactScore.PlayerScore("Mid", "Viego", 55),
              new ImpactScore.PlayerScore("Top", "Vi", 12)));
      // punctuation-stripped API names match the prose spelling
      assertTrue(out.contains("Rek'Sai<a:ai_93:111> took over"), out);
      assertTrue(out.contains("Lee Sin<:ai_12:222> got outpathed"), out);
      // Vi must not match inside Viego
      assertTrue(out.contains("Viego<:ai_55:333> cleaned up the fight Vi<:ai_12:222> started"),
          out);
      // only the FIRST mention of a champion gets tagged
      assertTrue(out.contains("then Rek'Sai sealed it"), out);
      // mentions outside the summary section stay untouched
      assertTrue(out.contains("\nRek'Sai pathing was clean"), out);
      // header still decorated
      assertTrue(out.contains("**Player7 - RekSai** - AI Score: <a:ai_93:111>"), out);
    } finally {
      ImpactScore.setEmojiTagsForTest(null);
    }
  }

  @Test
  @DisplayName("decorate tolerates stray markdown heading prefixes on headers")
  void decorateToleratesHashHeaders() {
    ImpactScore.setEmojiTagsForTest(java.util.Map.of("93", "<a:ai_93:111>"));
    try {
      final String analysis = "## Summary\nWarwick ran the map\n\n"
          + "## **Player7 - Warwick**\ngreat pathing";
      final String out = ImpactScore.decorate(analysis,
          List.of(new ImpactScore.PlayerScore("Player7", "Warwick", 93)),
          List.of(new ImpactScore.PlayerScore("Player7", "Warwick", 93)));
      assertTrue(out.contains("## **Player7 - Warwick** - AI Score: <a:ai_93:111>"), out);
      assertTrue(out.contains("Warwick<a:ai_93:111> ran the map"), out);
    } finally {
      ImpactScore.setEmojiTagsForTest(null);
    }
  }

  @Test
  @DisplayName("players without a matching header get a bottom line; no map falls back to text")
  void decorateFallbacks() {
    ImpactScore.setEmojiTagsForTest(java.util.Map.of());
    try {
      final String out = ImpactScore.decorate("**Summary**\nstuff",
          List.of(new ImpactScore.PlayerScore("Player7", "Warwick", 42)));
      assertTrue(out.endsWith("Player7 (Warwick) - AI Score: **42**"), out);
    } finally {
      ImpactScore.setEmojiTagsForTest(null);
    }
  }
}
