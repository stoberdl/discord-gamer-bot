package com.projects.league;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Schema guard for {@code data/quinn_matchups.json}, the parsed matchup section of tangy's
 * onetricks.gg Quinn guide. Chat answers Quinn matchup questions straight out of this file, so a
 * re-parse that silently drops a field or a description would quietly degrade those answers.
 * Assertions are structural only - tiers and wording belong to tangy and may change on a re-pull.
 */
class QuinnMatchupsDataTest {

  /** Every tier tangy's guide uses, hardest matchup first. */
  private static final List<String> TIERS = List.of("S+", "S", "A", "B", "C", "D", "F");

  private static JsonObject file() {
    final Path path = Paths.get(AppPaths.PROJECT_DIR, "data/quinn_matchups.json");
    Assumptions.assumeTrue(Files.exists(path), "data/quinn_matchups.json absent");
    try {
      return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    } catch (final Exception e) {
      throw new AssertionError("quinn_matchups.json is not valid JSON", e);
    }
  }

  @Test
  void guideMetadataIsPresent() {
    final JsonObject guide = file().getAsJsonObject("guide");
    for (final String key : new String[] {"author", "url", "patch", "lane", "build_archetype",
        "champion", "title"}) {
      assertTrue(guide.has(key) && !guide.get(key).getAsString().isBlank(),
          "guide metadata missing " + key);
    }
    assertEquals("Quinn", guide.get("champion").getAsString());
    assertTrue(guide.get("url").getAsString().startsWith("https://www.onetricks.gg/"),
        "guide url should point at the onetricks.gg source");
    assertFalse(file().get("fetched_at").getAsString().isBlank(), "fetched_at missing");
  }

  @Test
  void everyMatchupHasTheRequiredFields() {
    final JsonObject root = file();
    final JsonArray matchups = root.getAsJsonArray("matchups");
    assertFalse(matchups.isEmpty(), "no matchups parsed");
    assertEquals(root.get("matchup_count").getAsInt(), matchups.size(),
        "matchup_count disagrees with the array");

    final Set<String> seen = new HashSet<>();
    for (final var element : matchups) {
      final JsonObject m = element.getAsJsonObject();
      final String who = m.has("champion") ? m.get("champion").getAsString() : "<unnamed>";
      for (final String key : new String[] {"champion", "champion_key", "difficulty",
          "difficulty_label", "description"}) {
        assertTrue(m.has(key) && !m.get(key).getAsString().isBlank(),
            "matchup " + who + " missing " + key);
      }
      assertTrue(TIERS.contains(m.get("difficulty").getAsString()),
          "matchup " + who + " has an unknown tier: " + m.get("difficulty").getAsString());
      assertTrue(root.getAsJsonObject("tier_legend").has(m.get("difficulty").getAsString()),
          "tier not in legend for " + who);
      assertTrue(seen.add(m.get("champion_key").getAsString()), "duplicate matchup: " + who);
    }
  }

  
  @Test
  void everyMatchupKeepsTangysDescription() {
    for (final var element : file().getAsJsonArray("matchups")) {
      final JsonObject m = element.getAsJsonObject();
      assertFalse(m.get("description").getAsString().isBlank(),
          "no description for " + m.get("champion").getAsString());
    }
  }

  @Test
  void matchupsAreSortedHardestFirst() {
    int previous = -1;
    for (final var element : file().getAsJsonArray("matchups")) {
      final int rank = TIERS.indexOf(element.getAsJsonObject().get("difficulty").getAsString());
      assertTrue(rank >= previous, "matchups are not ordered hardest-first");
      previous = rank;
    }
  }
}
