package com.projects.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChannelNamesTest {

  @Test
  void stripsDecoration() {
    assertEquals("overwatch", ChannelNames.core("🕷️·-overwatch"));
    assertEquals("marvel-rivals", ChannelNames.core("·-marvel-rivals"));
    assertEquals("cmd", ChannelNames.core("CMD"));
    assertEquals("", ChannelNames.core(null));
  }

  @Test
  void matchesThemedNames() {
    assertTrue(ChannelNames.matches("overwatch", "overwatch"));
    assertTrue(ChannelNames.matches("🕷️·-overwatch", "overwatch"));
    assertTrue(ChannelNames.matches("🧪-cauldron-cmd", "cmd"));
    assertTrue(ChannelNames.matches("🕯️-seance-starboard", "starboard"));
    assertFalse(ChannelNames.matches("🎃-haunted-main", "cmd"));
    assertFalse(ChannelNames.matches("overwatch-clips", "overwatch"));
  }
}
