package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.selections.StringSelectMenu;
import org.junit.jupiter.api.Test;

class WowGearPickerTest {

  private static final JsonObject CARD = JsonParser.parseString("{\"owners\":["
      + "{\"owner\":\"owner\",\"chars\":[{\"name\":\"Purrscilla Catpuccino\",\"visible\":true,"
      + "\"level\":26,\"cls\":\"Druid\",\"spec\":\"Feral Combat\"}]},"
      + "{\"owner\":\"member2\",\"chars\":[{\"name\":\"Player5\",\"visible\":true,\"level\":23,"
      + "\"cls\":\"Warrior\",\"spec\":\"Protection\"},{\"name\":\"Hidden One\",\"visible\":false}]}]}")
      .getAsJsonObject();

  @Test
  void picksAreVisibleCharactersInRosterOrder() {
    final var picks = WowGearPicker.picksFrom(CARD);
    assertEquals(2, picks.size(), "the not-visible character has no screen");
    assertEquals("purrscilla-catpuccino", picks.get(0).slug());
    assertEquals("Lv 26 Feral Druid · owner", picks.get(0).line());
    assertEquals("Player5", picks.get(1).name());
  }

  @Test
  void rosterViewHasOnlyTheDropdownAndCharacterViewAddsBack() {
    final var picks = WowGearPicker.picksFrom(CARD);
    final var roster = WowGearPicker.rows(picks, null, WowGearPicker.View.ROSTER);
    assertEquals(1, roster.size());
    final var menu = (StringSelectMenu) roster.get(0).getComponents().get(0);
    assertEquals(WowGearPicker.SELECT_ID, menu.getId());
    assertEquals(2, menu.getOptions().size());
    assertTrue(menu.getOptions().stream().noneMatch(o -> o.isDefault()));

    final var view = WowGearPicker.rows(picks, "player5", WowGearPicker.View.GEAR);
    assertEquals(2, view.size());
    final var picked = (StringSelectMenu) view.get(0).getComponents().get(0);
    assertTrue(picked.getOptions().get(1).isDefault(), "picked character shows as chosen");
    assertEquals(WowGearPicker.BACK_ID, ((Button) view.get(1).getComponents().get(0)).getId());
    assertEquals(List.of(WowGearPicker.BACK_ID, "wowroster:page:TALENTS:player5",
        "wowroster:page:PROFESSIONS:player5", "wowroster:page:EXPLORATION:player5"),
        view.get(1).getComponents().stream().map(b -> ((Button) b).getId()).toList(),
        "gear screen offers Roster and the other three pages");
    final var tal = WowGearPicker.rows(picks, "player5", WowGearPicker.View.EXPLORATION);
    assertEquals(List.of("Roster", "Gear", "Talents", "Professions"),
        tal.get(1).getComponents().stream().map(b -> ((Button) b).getLabel()).toList(),
        "a page never links to itself");
    assertEquals("View a character’s details…", picked.getPlaceholder());
    assertEquals(WowGearPicker.View.PROFESSIONS, WowGearPicker.pageOf("wowroster:page:PROFESSIONS:player5"));
    assertEquals(null, WowGearPicker.pageOf("wowroster:page:ROSTER:x"));
    assertEquals(null, WowGearPicker.pageOf("wowroster:page:NOPE:x"));
    assertEquals("player5-exploration.png",
        WowGearPicker.pageFile("player5", WowGearPicker.View.EXPLORATION).getFileName().toString());
    assertEquals("player5-talents.png",
        WowGearPicker.pageFile("player5", WowGearPicker.View.TALENTS).getFileName().toString());
  }

  @Test
  void noPicksMeansNoComponents() {
    assertEquals(List.of(), WowGearPicker.rows(List.of(), null, WowGearPicker.View.ROSTER));
  }

  @Test
  void onlyChangedOrMissingScreensAreRedrawn() {
    final Map<String, String> hashes = new HashMap<>();
    assertEquals(List.of("Purrscilla Catpuccino", "Player5"),
        WowGearPicker.stale(CARD, hashes, s -> true), "nothing drawn yet");
    final var chars = CARD.getAsJsonArray("owners");
    hashes.put("purrscilla-catpuccino", WowGearPicker.hash(
        chars.get(0).getAsJsonObject().getAsJsonArray("chars").get(0).getAsJsonObject()));
    hashes.put("player5", WowGearPicker.hash(
        chars.get(1).getAsJsonObject().getAsJsonArray("chars").get(0).getAsJsonObject()));
    assertEquals(List.of(), WowGearPicker.stale(CARD, hashes, s -> true), "unchanged");
    assertEquals(List.of("Player5"),
        WowGearPicker.stale(CARD, hashes, s -> !s.equals("player5")), "file missing");
  }
}
