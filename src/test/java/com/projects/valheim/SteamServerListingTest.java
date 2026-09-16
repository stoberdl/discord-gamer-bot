package com.projects.valheim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


final class SteamServerListingTest {

  @Test
  @DisplayName("an empty server array parses as a confident zero")
  void emptyArrayIsZero() {
    final String body =
        "{\"response\":{\"success\":true,\"servers\":[],\"message\":\"No servers found\"}}";
    assertEquals(Optional.of(0), SteamServerListing.parseCount(body));
  }

  @Test
  @DisplayName("listed servers are counted")
  void countsServers() {
    final String body =
        "{\"response\":{\"success\":true,\"servers\":[{\"addr\":\"203.0.113.10:2456\"},"
            + "{\"addr\":\"203.0.113.10:2458\"}]}}";
    assertEquals(Optional.of(2), SteamServerListing.parseCount(body));
  }

  @Test
  @DisplayName("an unsuccessful or unparseable payload is inconclusive, not a zero")
  void failuresAreEmpty() {
    assertTrue(SteamServerListing.parseCount("{\"response\":{\"success\":false}}").isEmpty());
    assertTrue(SteamServerListing.parseCount("not json").isEmpty());
  }

  @Test
  @DisplayName("[text kept private]")
  void zeroMeansCrossplay() {
    final String text = SteamServerListing.diagnosis(Optional.of(0));
    assertTrue(text.contains("crossplay-only"));
    assertTrue(text.contains("join code"));
  }

  @Test
  @DisplayName("a listed server points at the query port instead")
  void listedMeansQueryPort() {
    assertTrue(SteamServerListing.diagnosis(Optional.of(1)).contains("off or firewalled"));
  }

  @Test
  @DisplayName("no answer from Steam is reported as inconclusive")
  void emptyIsInconclusive() {
    assertTrue(SteamServerListing.diagnosis(Optional.empty()).contains("inconclusive"));
  }
}
