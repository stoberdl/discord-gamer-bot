package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.util.ChannelNames;
import org.junit.jupiter.api.Test;

class HalloweenThemeTest {

  @Test
  void ignoresVariationSelectors() {
    assertTrue(HalloweenTheme.same("🕷️·-overwatch", "🕷·-overwatch"));
    assertFalse(HalloweenTheme.same("·-overwatch", "🕷️·-overwatch"));
  }

  @Test
  void archivePrefixOnlyOnce() {
    assertEquals("🪦-iillllii", HalloweenTheme.archiveName("iillllii"));
    assertEquals("🪦-iillllii", HalloweenTheme.archiveName("🪦-iillllii"));
  }

  @Test
  void codeLookupsStillFindRenamedChannels() {
    assertTrue(ChannelNames.matches(HalloweenTheme.NAMES.get("1512606951014400035"), "overwatch"));
    assertTrue(ChannelNames.matches(HalloweenTheme.NAMES.get("444649911091200038"), "cmd"));
    assertTrue(ChannelNames.matches(HalloweenTheme.NAMES.get("1564066027929600031"), "starboard"));
    assertTrue(HalloweenTheme.NAMES.get("1560804537139200037").contains("enshrouded"));
  }

  @Test
  void noEmDashes() {
    HalloweenTheme.NAMES.values().forEach(n -> assertFalse(n.contains("—")));
  }
}
