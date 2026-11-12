package com.projects.botconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;


class AiConfigCodingGateTest {
  @Test
  void otherUsersCannotCodeAndNeverGetAgent() {
    final String other = "100000000000000023";    assertFalse(AiConfig.canCode(other));
    final String flag = AiConfig.getChatToolsFlag(other);
    assertFalse(List.of(flag.split(",")).contains("Agent"), "Agent leaked to a non-coder");
    // Edit/Write only come with the contributor tier (sandboxed, scanned), never for strangers.
    assertEquals(AiConfig.isContributor(other), List.of(flag.split(",")).contains("Edit"));
    assertEquals(AiConfig.isContributor(other), List.of(flag.split(",")).contains("Write"));
    assertFalse(AiConfig.canCode(null));
  }

  
  // Needs private data files or keys, so it is skipped here.
  @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRIVATE_FILES", matches = "true")
  @Test
  void contributorTierIsFullToolsMinusOwnerAndNeverStrangers() {
    assertFalse(AiConfig.isContributor(null));
    assertFalse(AiConfig.isContributor("1"));
    assertFalse(AiConfig.isContributor(AiConfig.CODER_ID));
    assertFalse(AiConfig.canEdit("1"));
    assertEquals(true, AiConfig.canEdit(AiConfig.CODER_ID));
    final String sixtear = "100000000000000023";
    assertEquals(AiConfig.isContributor(sixtear), AiConfig.canEdit(sixtear));
    assertFalse(AiConfig.getAllowedToolsFlag("1").contains("Edit"));
    assertFalse(AiConfig.getChatToolsFlag("1").contains("Edit"));
  }

  
  @Test
  void nonCodersKeepReadOnlyDiscordTool() {
    final String flag = AiConfig.getChatToolsFlag("100000000000000023");
    assertEquals(true, List.of(flag.split(",")).contains("mcp__discord"));
  }

  
  @Test
  void fullToolsUsersGetAShellButStrangersDoNot() {
    final String sixtear = "100000000000000023";
    final boolean listed = AiConfig.isFullToolsUser(sixtear);
    assertEquals(listed, AiConfig.canUseShell(sixtear));
    assertEquals(listed, List.of(AiConfig.getChatToolsFlag(sixtear).split(",")).contains("Bash"));
    final String stranger = "1";
    assertFalse(AiConfig.canUseShell(stranger));
    assertFalse(AiConfig.getChatToolsFlag(stranger).contains("Bash"));
    assertFalse(AiConfig.getAllowedToolsFlag(stranger).contains("Bash"));
    assertFalse(AiConfig.canUseShell(null));
  }

  @Test
  void builtinToolsDropsMcpAndNone() {
    assertEquals("WebSearch,Read", AiConfig.builtinTools("WebSearch,Read,mcp__duckduckgo"));
    assertEquals("", AiConfig.builtinTools("none"));
  }
}
