package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;


class ChatToolsRestrictionTest {
  @Test
  void chatCommandRestrictsToolsNotJustPreApproves() {
    final List<String> cmd = ClaudeCliRunner.buildCommand(
        "sonnet", "WebSearch,Read,mcp__duckduckgo", null, null, null, null, true);
    final int i = cmd.indexOf("--tools");
    assertFalse(i < 0, "--tools missing: every chatter would get Bash/Edit/Write");
    assertEquals("WebSearch,Read", cmd.get(i + 1));
  }
}
