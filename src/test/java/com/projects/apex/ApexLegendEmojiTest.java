package com.projects.apex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ApexLegendEmojiTest {

  @BeforeEach
  void injectTags() {
    ApexLegendEmoji.setTagsForTest(Map.of(
        "name:wraith", "<:apex_wraith:1>",
        "name:mad maggie", "<:apex_mad_maggie:2>"));
  }

  @AfterEach
  void resetTags() {
    ApexLegendEmoji.setTagsForTest(null);
  }

  @Test
  void tagsKnownLegendWithTrailingSpace() {
    assertEquals("<:apex_wraith:1> ", ApexLegendEmoji.tagFor("Wraith"));
  }

  @Test
  void lookupIsCaseAndWhitespaceInsensitive() {
    assertEquals("<:apex_mad_maggie:2> ", ApexLegendEmoji.tagFor("  MAD Maggie "));
  }

  @Test
  void unknownOrEmptyLegendFallsBackToPlainText() {
    assertEquals("", ApexLegendEmoji.tagFor("Nobody"));
    assertEquals("", ApexLegendEmoji.tagFor(""));
    assertEquals("", ApexLegendEmoji.tagFor(null));
  }

  /**
   * Guards the shipped mapping against a generator change that breaks lookups: ALS gives us
   * legend names like "Mad Maggie", and {@code tagFor} only ever asks for the lowercased form.
   */
  @Test
  void shippedMappingIsLookupCompatible() {
    final Path file = Paths.get(AppPaths.PROJECT_DIR, "data/apex_legend_emojis.json");
    Assumptions.assumeTrue(Files.exists(file), "emoji mapping not generated yet");
    final JsonObject o;
    try {
      o = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    } catch (final Exception e) {
      throw new AssertionError("apex_legend_emojis.json is not valid JSON", e);
    }
    assertFalse(o.entrySet().isEmpty(), "mapping is empty");
    for (final var e : o.entrySet()) {
      final String key = e.getKey();
      assertTrue(key.startsWith("name:"), "key not name-scoped: " + key);
      assertEquals(key.toLowerCase(Locale.ROOT), key, "key not lowercased: " + key);
      assertTrue(e.getValue().getAsString().matches("<:apex_[a-z0-9_]+:\\d+>"),
          "bad emoji tag for " + key + ": " + e.getValue().getAsString());
    }
    // End to end against the real file, using names exactly as ALS reports them.
    ApexLegendEmoji.setTagsForTest(null);
    for (final String legend : new String[] {"Wraith", "Mad Maggie", "Bloodhound"}) {
      assertFalse(ApexLegendEmoji.tagFor(legend).isBlank(), "no emoji for " + legend);
    }
  }
}
