package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;


class PersonaInjectionTest {

  private static final String CONTEXT_MARKER = "UNIQUE_CONVO_CONTEXT_MARKER_42";

  /** Grab the value that follows the given flag in a built command, or null if the flag is absent. */
  private static String valueAfter(final List<String> cmd, final String flag) {
    final int i = cmd.indexOf(flag);
    return i >= 0 && i + 1 < cmd.size() ? cmd.get(i + 1) : null;
  }

  private static long countFlag(final List<String> cmd, final String flag) {
    return cmd.stream().filter(flag::equals).count();
  }

  @Test
  void personaSurvivesAlongsideConversationContext() {
    final String persona = PersonaStore.available().get(0);
    final List<String> cmd = ClaudeCliRunner.buildCommand(
        "sonnet", "none", CONTEXT_MARKER, null, null, persona, true);

    assertEquals(1, countFlag(cmd, "--append-system-prompt"),
        "expected exactly one --append-system-prompt; two of them clobber the persona");

    final String appended = valueAfter(cmd, "--append-system-prompt");
    assertTrue(appended != null && appended.contains("# Bot mechanics"),
        "persona plumbing missing from the built command - persona was not injected");
    assertTrue(appended.contains(PersonaStore.load(persona)),
        "full persona text missing from the built command");
    assertTrue(appended.contains(CONTEXT_MARKER),
        "conversation context missing from the built command");
  }

  
  @Test
  void preSendChecklistLandsAfterTheConversationContext() {
    final String persona = PersonaStore.available().get(0);
    final List<String> cmd = ClaudeCliRunner.buildCommand(
        "sonnet", "none", CONTEXT_MARKER, null, null, persona, true);
    final String appended = valueAfter(cmd, "--append-system-prompt");

    assertTrue(appended.contains("PRE-SEND CHECK"),
        "the pre-send checklist never reached the model");
    assertTrue(appended.lastIndexOf("PRE-SEND CHECK") > appended.indexOf(CONTEXT_MARKER),
        "checklist is buried before the conversation context, where the voice already collapses");
    assertTrue(appended.endsWith("beats a wrong or missing one in character."),
        "something now sits after the anchor, so the anchor is no longer the last thing read");
    assertTrue(cmd.indexOf("--system-prompt") < cmd.indexOf("--append-system-prompt"),
        "persona no longer follows the tool/system boilerplate");
  }

  @Test
  void personaStillInjectedWithoutConversationContext() {
    final String persona = PersonaStore.available().get(0);
    final List<String> cmd = ClaudeCliRunner.buildCommand(
        "sonnet", "none", null, null, null, persona, true);

    final String appended = valueAfter(cmd, "--append-system-prompt");
    assertTrue(appended != null && appended.contains("# Bot mechanics"),
        "persona should still be injected when there is no conversation context");
  }
}
