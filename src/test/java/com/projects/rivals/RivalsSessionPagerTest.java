package com.projects.rivals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.buttons.ButtonStyle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RivalsSessionPagerTest {

  private static JsonObject row(final String uid, final String result) {
    return JsonParser.parseString(
        "{\"match_uid\":\"" + uid + "\",\"result\":\"" + result + "\"}").getAsJsonObject();
  }

  private static List<JsonObject> rows(final String... results) {
    final List<JsonObject> out = new ArrayList<>();
    for (int i = 0; i < results.length; i++) {
      out.add(row("m" + i, results[i]));
    }
    return out;
  }

  private static List<Button> flat(final List<ActionRow> actionRows) {
    final List<Button> out = new ArrayList<>();
    actionRows.forEach(r -> r.getButtons().forEach(out::add));
    return out;
  }

  @AfterEach
  void reset() {
    RivalsSessionPager.resetForTest();
  }

  private static JsonObject crewRow(final String uid, final String player, final int kills) {
    return JsonParser.parseString("{\"match_uid\":\"" + uid + "\",\"result\":\"W\","
        + "\"_player\":\"" + player + "\",\"kills\":" + kills
        + ",\"deaths\":2,\"assists\":3,\"hero_id\":1029}").getAsJsonObject();
  }

  @Test
  void aSharedGameMergesBothPlayersIntoOneMatch() {
    // The crew queue together, so both players' cycles find the same game. Both
    // rows must survive: addMatch used to drop every arrival after the first,
    // which made a duo game render as whichever cycle happened to run first.
    RivalsSessionPager.resetForTest();
    RivalsSessionPager.addMatch(crewRow("m1", "Player1", 13), null);
    RivalsSessionPager.addMatch(crewRow("m1", "Player3", 25), null);

    assertEquals(1, RivalsSessionPager.size(), "still one match, not two");
    final String list = RivalsMatchTracker.buildGroupedList(
        RivalsSessionPager.rowsForTest());
    assertEquals(1, list.split("\n").length, list);
    assertTrue(list.contains("13/2/3"), list);
    assertTrue(list.contains("25/2/3"), list);
    // Both named, so you can tell whose KDA is whose.
    assertTrue(list.contains("Player1"), list);
    assertTrue(list.contains("Player3"), list);
  }

  @Test
  void aSharedGameShowsEachPlayersOwnRankScore() {
    // Same team, different RS gain. Reporting one figure for the line would be
    // whichever cycle happened to land first.
    RivalsSessionPager.resetForTest();
    final JsonObject a = crewRow("m1", "Player1", 13);
    a.addProperty("rs_delta", 20);
    final JsonObject b = crewRow("m1", "Player3", 25);
    b.addProperty("rs_delta", 27);
    RivalsSessionPager.addMatch(a, null);
    RivalsSessionPager.addMatch(b, null);
    final String list = RivalsMatchTracker.buildGroupedList(
        RivalsSessionPager.rowsForTest());
    assertTrue(list.contains("+20"), list);
    assertTrue(list.contains("+27"), list);
  }

  @Test
  void theSamePlayerTwiceIsStillOneRow() {
    RivalsSessionPager.resetForTest();
    RivalsSessionPager.addMatch(crewRow("m1", "Player1", 13), null);
    RivalsSessionPager.addMatch(crewRow("m1", "Player1", 13), null);
    assertEquals(1, RivalsSessionPager.size());
    assertEquals(1, RivalsSessionPager.rowsForTest().size());
  }

  @Test
  void aSoloGameStaysCompactWithNoName() {
    // Only bother naming players when the line actually holds more than one.
    RivalsSessionPager.resetForTest();
    RivalsSessionPager.addMatch(crewRow("m1", "Player1", 13), null);
    final String list = RivalsMatchTracker.buildGroupedList(
        RivalsSessionPager.rowsForTest());
    assertFalse(list.contains("Player1"), list);
  }

  @Test
  void mergingACrewmateDoesNotAddAPageOrJumpThePager() {
    RivalsSessionPager.resetForTest();
    RivalsSessionPager.addMatch(crewRow("m1", "Player1", 13), null);
    RivalsSessionPager.addMatch(crewRow("m2", "Player1", 9), null);
    final int pageAfterTwoMatches = RivalsSessionPager.currentPageForTest();
    RivalsSessionPager.addMatch(crewRow("m1", "Player3", 25), null);
    assertEquals(2, RivalsSessionPager.size(), "a crewmate is not a new match");
    assertEquals(pageAfterTwoMatches, RivalsSessionPager.currentPageForTest(),
        "merging must not yank the live view back to an older match");
  }

  @Test
  void firstButtonIsTheAllMatchesListPage() {
    RivalsSessionPager.seedForTest("s1", rows("W", "L", "W"), 0);
    final Button first = flat(RivalsSessionPager.buttons()).get(0);
    assertEquals("rvpage_s1_0", first.getId());
    assertTrue(first.getLabel().contains("All 3"), first.getLabel());
    // on page 0 the list button is the disabled "you are here"
    assertTrue(first.isDisabled());
    assertTrue(first.getLabel().startsWith("["), first.getLabel());
  }

  @Test
  void matchButtonsCarryWinLossEmojiAndColour() {
    RivalsSessionPager.seedForTest("s1", rows("W", "L", "W"), 1);
    final List<Button> b = flat(RivalsSessionPager.buttons());
    // index 0 is the list button; matches follow
    assertEquals(ButtonStyle.SUCCESS, b.get(1).getStyle());
    assertEquals("🇼", b.get(1).getEmoji().getName());
    assertEquals(ButtonStyle.DANGER, b.get(2).getStyle());
    assertEquals("🇱", b.get(2).getEmoji().getName());
  }

  @Test
  void currentMatchIsDisabledAndBracketed() {
    RivalsSessionPager.seedForTest("s1", rows("W", "L", "W"), 2);
    final List<Button> b = flat(RivalsSessionPager.buttons());
    assertEquals("[2]", b.get(2).getLabel());
    assertTrue(b.get(2).isDisabled(), "current page must be disabled (dimmed)");
    assertFalse(b.get(1).isDisabled());
    assertEquals("1", b.get(1).getLabel());
  }

  @Test
  void buttonIdsEncodeSessionAndPage() {
    RivalsSessionPager.seedForTest("abc", rows("W", "L"), 0);
    final List<Button> b = flat(RivalsSessionPager.buttons());
    assertEquals("rvpage_abc_1", b.get(1).getId());
    assertEquals("rvpage_abc_2", b.get(2).getId());
  }

  @Test
  void parseIdSplitsSessionFromPage() {
    assertEquals("abc", RivalsSessionPager.parseId("rvpage_abc_3")[0]);
    assertEquals("3", RivalsSessionPager.parseId("rvpage_abc_3")[1]);
    assertEquals("win+", RivalsSessionPager.parseId("rvpage_abc_win+")[1]);
    assertNull(RivalsSessionPager.parseId("something_else"));
    assertNull(RivalsSessionPager.parseId("rvpage_noindex"));
  }

  @Test
  void selectPageRejectsAStaleSessionOrOutOfRangeIndex() {
    RivalsSessionPager.seedForTest("s1", rows("W", "L"), 0);
    assertTrue(RivalsSessionPager.selectPage("s1", 0));  // list page
    assertTrue(RivalsSessionPager.selectPage("s1", 2));  // last match
    assertFalse(RivalsSessionPager.selectPage("s1", 3)); // past the end
    assertFalse(RivalsSessionPager.selectPage("s1", -1));
    assertFalse(RivalsSessionPager.selectPage("OLD", 1), "stale session must not page");
  }

  @Test
  void longSessionsWindowAndGainAShifterRow() {
    final String[] many = new String[30];
    java.util.Arrays.fill(many, "W");
    RivalsSessionPager.seedForTest("s1", rows(many), 30);
    final List<ActionRow> r = RivalsSessionPager.buttons();
    // list + 19 matches = 4 rows, plus the shifter row = 5. Never 6.
    assertEquals(5, r.size(), "Discord rejects more than 5 action rows");
    final List<Button> b = flat(r);
    assertTrue(b.stream().anyMatch(x -> "◀ older".equals(x.getLabel())));
    assertTrue(b.stream().anyMatch(x -> "newer ▶".equals(x.getLabel())));
    assertTrue(b.size() <= 25, "Discord caps a message at 25 components");
  }

  @Test
  void shortSessionsGetNoShifterRow() {
    RivalsSessionPager.seedForTest("s1", rows("W", "L", "W"), 1);
    final List<Button> b = flat(RivalsSessionPager.buttons());
    assertFalse(b.stream().anyMatch(x -> x.getLabel().contains("older")));
    assertEquals(4, b.size(), "list button + 3 matches");
  }

  @Test
  void emptySessionRendersNoButtons() {
    RivalsSessionPager.seedForTest("s1", List.of(), 0);
    assertTrue(RivalsSessionPager.buttons().isEmpty());
  }
}
