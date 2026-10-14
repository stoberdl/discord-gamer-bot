package com.projects.botconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;


class AiConfigCodingGateTest {
  @Test
  void otherUsersCannotCodeAndGetNoWriteTools() {
    final String other = "100000000000000023";    assertFalse(AiConfig.canCode(other));
    final String flag = AiConfig.getChatToolsFlag(other);
    for (final String banned : List.of("Edit", "Write", "Bash", "Agent")) {
      assertFalse(List.of(flag.split(",")).contains(banned), banned + " leaked to a non-coder");
    }
    assertFalse(AiConfig.canCode(null));
  }

  
  @Test
  void nonCodersKeepReadOnlyDiscordTool() {
    final String flag = AiConfig.getChatToolsFlag("100000000000000023");
    assertEquals(true, List.of(flag.split(",")).contains("mcp__discord"));
    assertFalse(AiConfig.builtinTools(flag).contains("Bash"));
  }

  @Test
  void builtinToolsDropsMcpAndNone() {
    assertEquals("WebSearch,Read", AiConfig.builtinTools("WebSearch,Read,mcp__duckduckgo"));
    assertEquals("", AiConfig.builtinTools("none"));
  }
}
