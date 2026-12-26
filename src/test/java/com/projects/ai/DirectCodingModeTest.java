package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.botconfig.AiConfig;
import java.lang.reflect.Field;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards the switch from the coding-session thread flow to direct in-chat coding.
 *
 *
 * <p>The coding-session flow is deleted outright, and the chat system prompt actually tells the agent to edit
 * files itself and rebuild afterwards. A prompt still ordering "you MUST emit
 * start_coding_session" against a disabled action would leave code requests going nowhere.
 */
class DirectCodingModeTest {

  private static String systemPrompt;

  @BeforeAll
  static void loadPrompt() throws Exception {
    final Field f = ClaudeCliRunner.class.getDeclaredField("SYSTEM_PROMPT");
    f.setAccessible(true);
    systemPrompt = (String) f.get(null);
  }

  // ── the feature flag ──────────────────────────────────────────────────────

  @Test
  @DisplayName("the flag re-enables on true/1/yes/on only")
  void flagParsing() {
    assertTrue(AiConfig.isTruthy("true"));
    assertTrue(AiConfig.isTruthy("TRUE"));
    assertTrue(AiConfig.isTruthy(" 1 "));
    assertTrue(AiConfig.isTruthy("yes"));
    assertTrue(AiConfig.isTruthy("on"));
    assertFalse(AiConfig.isTruthy(null));
    assertFalse(AiConfig.isTruthy(""));
    assertFalse(AiConfig.isTruthy("false"));
    assertFalse(AiConfig.isTruthy("0"));
  }

  @Test
  @DisplayName("the coding-session package is deleted")
  void codingFlowDeleted() {
    assertThrows(ClassNotFoundException.class,
        () -> Class.forName("com.projects.coding.CodingFlow"));
    assertFalse(systemPrompt.contains("start_coding_session"),
        "the prompt must not advertise the deleted action");
  }

  // ── the chat system prompt ────────────────────────────────────────────────

  @Test
  @DisplayName("the prompt no longer orders a coding session for code changes")
  void promptDoesNotDemandCodingSession() {
    assertFalse(systemPrompt.contains("you MUST immediately emit a start_coding_session"),
        "the old priority instruction must be gone");
    assertFalse(systemPrompt.contains("you MUST use this command"),
        "code changes are no longer routed through a command");
  }

  @Test
  @DisplayName("the prompt grants direct file edits beyond personas/")
  void promptGrantsDirectEdits() {
    assertTrue(systemPrompt.contains("using your own "
        + "Edit/Write/Bash tools"), "the agent is told to make the edits itself");
    assertTrue(systemPrompt.contains("you may edit anything in it"),
        "edit scope must reach past the personas/ directory");
  }

  @Test
  @DisplayName("the prompt describes the rebuild-after-edit behavior")
  void promptDescribesRebuild() {
    assertTrue(systemPrompt.contains("AUTO-REBUILD:"), "rebuild behavior must be documented");
    assertTrue(systemPrompt.contains("\"action\":\"rebuild\""),
        "the agent needs the exact CMD to emit");
    assertTrue(systemPrompt.contains("rebuilds anyway"),
        "the git backstop must be described so the agent knows edits always ship");
  }

  @Test
  @DisplayName("git safety rules survived the rewrite")
  void gitSafetyRulesIntact() {
    assertTrue(systemPrompt.contains("GIT SAFETY RULES:"));
    assertTrue(systemPrompt.contains("You are on the dev/bot branch. NEVER switch to main"));
    assertTrue(systemPrompt.contains(
        "NEVER run: git push to main, git push --force, git reset --hard"));
    assertTrue(systemPrompt.contains("push to dev/bot only: git push origin dev/bot"));
  }

  @Test
  @DisplayName("sensitive-file rules survived the rewrite")
  void sensitiveFileRulesIntact() {
    assertTrue(systemPrompt.contains("FILE ACCESS RULES:"));
    assertTrue(systemPrompt.contains("NEVER read, display, or reference the contents of: .env"));
    assertTrue(systemPrompt.contains("If asked to read a sensitive file, refuse and move on."));
  }

  
  @Test
  void answeringOutranksPersonaAndCodeBlocksStayOffData() {
    assertTrue(systemPrompt.startsWith("ANSWERING - THIS COMES BEFORE EVERYTHING ELSE"));
    assertTrue(systemPrompt.contains("If voice and accuracy pull apart, accuracy wins."));
    assertTrue(systemPrompt.contains("never proof that it doesn't exist"));
    assertFalse(systemPrompt.contains("You are Member9"), "contradicts the persona file");
    assertFalse(systemPrompt.contains("COLORED"), "contradicts rules/no-data-codeblocks.md");
  }
}
