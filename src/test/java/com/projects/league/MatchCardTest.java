package com.projects.league;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MatchCardTest {

  private static final String[] ROLES = {"TOP", "JUNGLE", "MIDDLE", "BOTTOM", "UTILITY"};
  private static final String[] BLUE = {"Aatrox", "Qiyana", "Zed", "Kaisa", "Nami"};
  private static final String[] RED = {"Renekton", "Talon", "Ahri", "Viktor", "Velkoz"};

  private static final String ANALYSIS = String.join("\n",
      "@@PLAYER Member5",
      "-# -978g @10 vs Talon · 28 vision",
      "",
      "## 🛤️ Pathing",
      "- Aatrox was **+1.6k at 10** and you never went top.",
      "## 🩸 Deaths",
      "- **3:04:** Talon solo, top river.",
      "- **20:47:** died to a 4/12 Renekton.",
      "## 🎯 Fix",
      "**Grubs up + top winning -> path top.**",
      "",
      "@@GAME",
      "- **Draft:** the enemy had the late game.",
      "- **How it went:** +1.3k at 10 -> +9.1k at 25.");

  @BeforeEach
  void fakeEmoji() {
    ImpactScore.setEmojiTagsForTest(Map.of());
  }

  @AfterEach
  void reset() {
    ImpactScore.setEmojiTagsForTest(null);
  }

  @Test
  void parsesPlayerAndGameBlocks() {
    final MatchCard.Parsed parsed = MatchCard.parse("preamble ignored\n" + ANALYSIS);
    assertEquals(1, parsed.players().size());
    final MatchCard.PlayerBlock p = parsed.players().get(0);
    assertEquals("Member5", p.name());
    assertEquals("-978g @10 vs Talon · 28 vision", p.strip());
    assertEquals(3, p.sections().size());
    assertEquals("🛤️ Pathing", p.sections().get(0).name());
    assertTrue(p.sections().get(1).body().contains("20:47"));
    assertEquals("🎯 Fix", p.sections().get(2).name());
    assertTrue(parsed.game().startsWith("- **Draft:**"));
  }

  @Test
  void toleratesBoldedMarkers() {
    final MatchCard.Parsed parsed = MatchCard.parse(
        "**@@PLAYER Member5**\n## 🎯 Fix\n**do it**\n**@@GAME**\n- game");
    assertEquals("Member5", parsed.players().get(0).name());
    assertEquals("- game", parsed.game());
  }

  @Test
  void coachScoresBlockParsesAndMovesTheCardScore() {
    final String analysis = ANALYSIS + "\n@@SCORES\n- Member5 | Qiyana | +6 | won her lane\n"
        + "**Ghost** | Vel'Koz | -40 | fed\nnot a score line\n";
    final MatchCard.Parsed parsed = MatchCard.parse(analysis);
    assertEquals(MatchCard.parse(ANALYSIS).game(), parsed.game());
    assertEquals(MatchCard.parse(ANALYSIS).players().size(), parsed.players().size());
    assertEquals(2, parsed.adjust().size());
    assertEquals(6, parsed.adjust().get("qiyana").delta());
    assertEquals("won her lane", parsed.adjust().get("qiyana").reason());
    assertEquals(-ImpactScore.MAX_ADJUST, parsed.adjust().get("velkoz").delta());

    final int base = ImpactScore.scoreAll(match(), null).stream()
        .filter(s -> s.champion().equals("Qiyana")).findFirst().orElseThrow().score();
    final MessageEmbed e = MatchCard.build(match(), null, analysis,
        Map.of("p2", new MatchCard.Tracked("Emerald II", "")), null).get(0);
    assertTrue(e.getDescription().contains("**" + Math.min(100, base + 6) + "**"));
  }

  @Test
  void scoreOnlyCardHasStatsButNoCoaching() {
    final String bare = MatchCard.scoreOnlyAnalysis(List.of("Member5 (Qiyana)", "Ghost#NA1"));
    assertEquals("@@PLAYER Member5\n@@PLAYER Ghost\n", bare);
    final List<MessageEmbed> embeds = MatchCard.build(match(), null, bare,
        Map.of("p2", new MatchCard.Tracked("Emerald II", "")), null);
    final MessageEmbed e = embeds.get(0);
    assertEquals("Member5 · Qiyana · Jungle · Emerald II", e.getTitle());
    assertTrue(e.getDescription().contains("**5/4/2**"));
    assertTrue(e.getFields().stream().noneMatch(f -> "🎯 Fix".equals(f.getName())));
    assertTrue(LeagueMatchTracker.isScoreOnly("SWIFTPLAY"));
    assertFalse(LeagueMatchTracker.isScoreOnly("CLASSIC"));
  }

  @Test
  void untaggedAnalysisRendersNothingSoTrackerFallsBack() {
    assertTrue(MatchCard.build(match(), null, "**Summary**\nold format",
        Map.of("p2", new MatchCard.Tracked("Emerald II", " +21 LP")), "Emerald II").isEmpty());
  }

  @Test
  void rendersPlayerFirstCardWithRankAtTheTop() {
    final List<MessageEmbed> embeds = MatchCard.build(match(), null, ANALYSIS,
        Map.of("p2", new MatchCard.Tracked("Emerald II", " +21 LP")), "Emerald II");
    assertEquals(1, embeds.size());
    final MessageEmbed e = embeds.get(0);
    assertEquals("Member5 · Qiyana · Jungle · Emerald II", e.getTitle());
    assertNotNull(e.getAuthor());
    assertEquals("WIN · Ranked Solo/Duo · +21 LP · 26:14 · Lobby avg Emerald II",
        e.getAuthor().getName());
    assertTrue(e.getDescription().contains("**5/4/2**"));
    assertTrue(e.getDescription().contains("-# -978g @10 vs Talon"));

    final List<String> names = e.getFields().stream().map(MessageEmbed.Field::getName).toList();
    assertEquals(List.of("🛤️ Pathing", "🩸 Deaths", "🎯 Fix", "📖 The game",
        "🟦 Your team · won", "🟥 Enemy · lost"), names);
    final String ours = e.getFields().get(4).getValue();
    assertTrue(ours.contains("**Qiyana** `5/4/2` ◀"));
    assertTrue(e.getFields().get(5).getValue().contains("Vel'Koz"));
    assertTrue(e.getFooter() == null || !e.getFooter().getText().contains("⚔️"));
  }

  @Test
  void skullGoesOnTheLowestScoreOnly() {
    final List<MessageEmbed> embeds = MatchCard.build(match(), null, ANALYSIS,
        Map.of("p2", new MatchCard.Tracked("Emerald II", "")), null);
    final String boards = embeds.get(0).getFields().get(4).getValue() + "\n"
        + embeds.get(0).getFields().get(5).getValue();
    assertEquals(1, boards.split("💀", -1).length - 1);
    // Renekton went 0/12/0 with no damage - he's the worst in the lobby
    assertTrue(boards.lines().anyMatch(l -> l.contains("Renekton") && l.endsWith("💀")));
  }

  @Test
  void bothSidesTrackedUsesBlueRedLabels() {
    final List<String[]> boards = MatchCard.boards(
        MatchDigest.participantsById(match()), null,
        List.of(participant(match(), 2), participant(match(), 7)), Map.of());
    assertEquals("🟦 Blue · won", boards.get(0)[0]);
    assertEquals("🟥 Red · lost", boards.get(1)[0]);
  }

  @Test
  void longSectionsSplitUnderTheFieldLimit() {
    final String longBody = ("- " + "x".repeat(300) + "\n").repeat(6);
    final String analysis = "@@PLAYER Member5\n## 🩸 Deaths\n" + longBody + "## 🎯 Fix\n**f**";
    final MessageEmbed e = MatchCard.build(match(), null, analysis,
        Map.of("p2", new MatchCard.Tracked("Emerald II", "")), null).get(0);
    assertTrue(e.getFields().stream().allMatch(f -> f.getValue().length() <= 1024));
    assertEquals("​", e.getFields().get(1).getName());
  }

  @Test
  void championDisplayNames() {
    assertEquals("Kai'Sa", MatchCard.championName("Kaisa"));
    assertEquals("Wukong", MatchCard.championName("MonkeyKing"));
    assertEquals("Miss Fortune", MatchCard.championName("MissFortune"));
    assertEquals("Jarvan IV", MatchCard.championName("JarvanIV"));
    assertEquals("Ahri", MatchCard.championName("Ahri"));
  }

  @Test
  void gameFlowEmptyWithoutTimeline() {
    assertEquals("", MatchCard.gameFlow(match(), null));
  }

  // ── fixture ───────────────────────────────────────────────────────────────

  private static JsonObject participant(final String json, final int id) {
    return MatchDigest.participantsById(json).get(id);
  }

  
  private static String match() {
    final JsonObject info = new JsonObject();
    info.addProperty("gameMode", "CLASSIC");
    info.addProperty("queueId", 420);
    info.addProperty("gameDuration", 1574);
    final JsonArray parts = new JsonArray();
    for (int i = 0; i < 10; i++) {
      final boolean blue = i < 5;
      final JsonObject p = new JsonObject();
      p.addProperty("participantId", i + 1);
      p.addProperty("puuid", "p" + (i + 1));
      p.addProperty("riotIdGameName", i == 1 ? "Member5" : "player" + (i + 1));
      p.addProperty("championName", blue ? BLUE[i] : RED[i - 5]);
      p.addProperty("teamPosition", ROLES[i % 5]);
      p.addProperty("teamId", blue ? 100 : 200);
      p.addProperty("win", blue);
      final boolean member5 = i == 1;
      final boolean feeder = i == 5;
      p.addProperty("kills", member5 ? 5 : feeder ? 0 : 6);
      p.addProperty("deaths", member5 ? 4 : feeder ? 12 : 5);
      p.addProperty("assists", member5 ? 2 : feeder ? 0 : 6);
      p.addProperty("totalDamageDealtToChampions", feeder ? 0 : 15000 + i * 1000);
      p.addProperty("goldEarned", feeder ? 5000 : 11000);
      p.addProperty("totalMinionsKilled", feeder ? 20 : 180);
      p.addProperty("neutralMinionsKilled", 10);
      p.addProperty("visionScore", 20);
      parts.add(p);
    }
    info.add("participants", parts);
    final JsonObject root = new JsonObject();
    root.add("info", info);
    return root.toString();
  }
}
