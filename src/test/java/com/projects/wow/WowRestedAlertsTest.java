package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WowRestedAlertsTest {
  private static final long H = 3_600_000L;
  private static final Instant NOON = Instant.parse("2026-12-02T17:10:00Z");

  @BeforeEach
  void reset() {
    WowRestedAlerts.resetForTest();
  }

  private static WowForeverRoster.Char ch(final String name, final int next, final long loginMs) {
    final JsonObject x = new JsonObject();
    final JsonObject xp = new JsonObject();
    xp.addProperty("cur", 100);
    xp.addProperty("next", next);
    x.add("xp", xp);
    return new WowForeverRoster.Char(name, true, 13, "Mage", "Human", "Frost", 0, 0, loginMs, null,
        null).withExtra(x);
  }

  private static List<WowForeverRoster.Owner> owners(final String owner, final String name) {
    return List.of(new WowForeverRoster.Owner(owner, List.of(name)));
  }

  @Test
  void capReachedAfterTenDaysAtInnRate() {
    final long now = NOON.toEpochMilli();
    assertFalse(WowRestedAlerts.full(11_400, now - 239 * H, 0, 0, now));
    assertTrue(WowRestedAlerts.full(11_400, now - 240 * H, 0, 0, now));
    assertEquals(17_100, WowRestedAlerts.estimate(11_400, now - 300 * H, 0, 0, now));
  }

  @Test
  void wellRestedRaisesCap() {
    final long now = NOON.toEpochMilli();
    // 5/5 Well Rested: cap 1.8 bars, so 1.5 bars is not full any more.
    assertFalse(WowRestedAlerts.full(10_000, now - 1, 15_000, 5, now));
    assertTrue(WowRestedAlerts.full(10_000, now - 1, 18_000, 5, now));
  }

  @Test
  void maxLevelNeverAlerts() {
    assertFalse(WowRestedAlerts.full(0, 1, 0, 0, NOON.toEpochMilli()));
  }

  @Test
  void pingsOwnerOncePerDayInPingHour() {
    final var owners = List.of(new WowForeverRoster.Owner("member6", List.of("Selene")),
        new WowForeverRoster.Owner("member3", List.of("Aeralune")));
    final Map<String, List<WowForeverRoster.Char>> chars = Map.of(
        "member6", List.of(ch("Selene", 11_400, NOON.toEpochMilli() - 14 * 24 * H)),
        "member3", List.of(ch("Aeralune", 23_200, NOON.toEpochMilli() - 13 * H)));
    // Before noon: nothing.
    assertTrue(WowRestedAlerts.due(owners, chars, NOON.minusSeconds(3600), n -> "<@1>").isEmpty());
    final List<String> first = WowRestedAlerts.due(owners, chars, NOON, n -> "<@1>");
    assertEquals(1, first.size());
    assertTrue(first.get(0).startsWith("<@1> rested xp maxed: Selene (lv 13, 17,100)"));
    // Next refresh in the same hour: no second ping.
    assertTrue(WowRestedAlerts.due(owners, chars, NOON.plusSeconds(1800), n -> "<@1>").isEmpty());
    // Next day, still capped: pinged again.
    assertEquals(1, WowRestedAlerts.due(owners, chars, NOON.plusSeconds(24 * 3600), n -> "<@1>")
        .size());
  }

  @Test
  void unknownMemberFallsBackToBoldName() {
    final List<String> out = WowRestedAlerts.due(owners("member6", "Selene"),
        Map.of("member6", List.of(ch("Selene", 11_400, 1))), NOON, n -> null);
    assertTrue(out.get(0).startsWith("**member6** rested xp maxed"));
  }

  @Test
  void optedOutOwnerGetsNameNotPing() {
    final List<String> out = WowRestedAlerts.due(owners("member4", "Eisen"),
        Map.of("member4", List.of(ch("Eisen", 11_400, 1))), NOON,
        n -> "<@100000000000000021>");
    assertTrue(out.get(0).startsWith("**member4** rested xp maxed"));
  }
}
