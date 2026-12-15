package com.projects.wow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WowPriceAlertsTest {

  @Test
  void parsesGoldStrings() {
    assertEquals(110000, WowPriceAlerts.parseCopper("11g"));
    assertEquals(115000, WowPriceAlerts.parseCopper("11g 50s"));
    assertEquals(115000, WowPriceAlerts.parseCopper("11.5"));
    assertEquals(110000, WowPriceAlerts.parseCopper("11"));
    assertEquals(7525, WowPriceAlerts.parseCopper("75s 25c"));
    assertEquals(-1, WowPriceAlerts.parseCopper("cheap"));
    assertEquals(-1, WowPriceAlerts.parseCopper(""));
    assertEquals(-1, WowPriceAlerts.parseCopper(null));
  }

  @Test
  void dueOnlyWhenListedStrictlyUnder() {
    final var a = new WowPriceAlerts.Alert(12363, "Arcane Crystal", 110000, "1", "2");
    assertTrue(WowPriceAlerts.due(List.of(a), id -> 129999).isEmpty());    assertTrue(WowPriceAlerts.due(List.of(a), id -> 110000).isEmpty());    assertTrue(WowPriceAlerts.due(List.of(a), id -> -1).isEmpty());    assertEquals(List.of(a), WowPriceAlerts.due(List.of(a), id -> 109999));
  }

  @Test
  void messagePingsUser() {
    final var a = new WowPriceAlerts.Alert(12363, "Arcane Crystal", 110000, "42", "2");
    final var p = new WowPrices.Price(12363, "Arcane Crystal",
        List.of(new WowPrices.Tier(105000, 6)), 6, 1, null);
    final String m = WowPriceAlerts.message(a, p);
    assertTrue(m.startsWith("<@42> **Arcane Crystal** dropped to **10g 50s** (x6)"), m);
    assertTrue(m.contains("under your 11g 00s alert"), m);
  }

  @Test
  void badInputRejectedAndNothingSaved(@TempDir final Path tmp) {
    final Path store = tmp.resolve("alerts.json");
    WowPriceAlerts.useForTest(store);
    assertTrue(WowPriceAlerts.add("Arcane Crystal", "cheap", "1", "2").contains("could not read price"));
    assertTrue(WowPriceAlerts.add("", "11g", "1", "2").contains("needs"));
    assertEquals("[no price alerts set]", WowPriceAlerts.list("1"));
    assertTrue(!Files.exists(store));
  }

  @Test
  void failedPingPutsAlertBackOnce(@TempDir final Path tmp) {
    WowPriceAlerts.useForTest(tmp.resolve("alerts.json"));
    final var a = new WowPriceAlerts.Alert(12363, "Arcane Crystal", 110000, "1", "2");
    WowPriceAlerts.restore(a);
    WowPriceAlerts.restore(a);
    assertTrue(WowPriceAlerts.list("1").contains("Arcane Crystal"));
    assertEquals(1, WowPriceAlerts.list("1").split("Arcane Crystal", -1).length - 1);
    assertTrue(Files.exists(tmp.resolve("alerts.json")));
  }
}
