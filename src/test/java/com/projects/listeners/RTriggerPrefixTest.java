package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The "r"-family invocation prefixes.
 *
 */
class RTriggerPrefixTest {

  @Test
  @DisplayName("'r <text>' leaves the model to normal picking")
  void plainRUsesDefaultPicking() {
    final MessageListener.RTrigger trigger = MessageListener.parseRTrigger("r how are you?");

    assertNotNull(trigger);
    assertNull(trigger.model(), "plain 'r' must not force a model");
    assertEquals("how are you?", trigger.text());
  }

  @Test
  @DisplayName("rh / ro / rs force haiku / opus / sonnet")
  void prefixesForceTheirModel() {
    assertEquals("haiku", MessageListener.parseRTrigger("rh quick question").model());
    assertEquals("opus-medium", MessageListener.parseRTrigger("ro think hard").model());
    assertEquals("sonnet", MessageListener.parseRTrigger("rs normal one").model());

    // Only the prefix is consumed - the rest is the prompt.
    assertEquals("quick question", MessageListener.parseRTrigger("rh quick question").text());
    assertEquals("think hard", MessageListener.parseRTrigger("ro think hard").text());
  }

  @Test
  @DisplayName("The prefixes are case-insensitive, like the existing 'R ' trigger")
  void prefixesAreCaseInsensitive() {
    assertEquals("haiku", MessageListener.parseRTrigger("RH yo").model());
    assertEquals("opus-medium", MessageListener.parseRTrigger("Ro yo").model());
    assertNull(MessageListener.parseRTrigger("R hello").model());
  }

  @Test
  @DisplayName("Ready-check and rebuild spellings are not chat triggers")
  void nonChatSpellingsIgnored() {
    // "re" (stop all claudes) and "ree" (rebuild) are their own commands, never chat.
    assertNull(MessageListener.parseRTrigger("re"));
    assertNull(MessageListener.parseRTrigger("ree"));
    assertNull(MessageListener.parseRTrigger("ree rebuild now"));

    // Bare "r" and a prefix with nothing after it are not chat either.
    assertNull(MessageListener.parseRTrigger("r"));
    assertNull(MessageListener.parseRTrigger("rh"));
    assertNull(MessageListener.parseRTrigger("rh   "));
    assertNull(MessageListener.parseRTrigger(null));

    // Ordinary words that merely start with r must not be swallowed.
    assertNull(MessageListener.parseRTrigger("really good game"));
    assertNull(MessageListener.parseRTrigger("rip bozo"));
  }

  @Test
  @DisplayName("'r in 10' still parses as a trigger - the caller excludes ready checks")
  void readyCheckFormsLeftToTheCaller() {
    // parseRTrigger cannot tell "r in 10" from chat on its own; onMessageReceived guards it with
    // R_PATTERN. This test pins that contract so the guard is not dropped as redundant.
    assertNotNull(MessageListener.parseRTrigger("r in 10"));
  }

  @Test
  @DisplayName("bare 'r' starts a new ready check only for the three allowlisted users, timed forms for anyone")
  void bareROnlyStartsReadyCheckForThree() {
    final String other = "999828121190400054";
    org.junit.jupiter.api.Assertions.assertFalse(MessageListener.startsNewReadyCheck(null, other));
    org.junit.jupiter.api.Assertions.assertTrue(MessageListener.startsNewReadyCheck("in", other));
    org.junit.jupiter.api.Assertions.assertTrue(MessageListener.startsNewReadyCheck("at", other));
    for (String id : java.util.List.of("100000000000000001", "100000000000000023", "100000000000000018")) {
      org.junit.jupiter.api.Assertions.assertTrue(MessageListener.startsNewReadyCheck(null, id));
    }
  }

  @Test
  @DisplayName("member4 never starts a new ready check, timed or bare")
  void member4NeverStartsReadyCheck() {
    final String viral = "100000000000000021";
    org.junit.jupiter.api.Assertions.assertFalse(MessageListener.startsNewReadyCheck(null, viral));
    org.junit.jupiter.api.Assertions.assertFalse(MessageListener.startsNewReadyCheck("in", viral));
    org.junit.jupiter.api.Assertions.assertFalse(MessageListener.startsNewReadyCheck("at", viral));
  }

  @Test
  @DisplayName("a peer bot's 'R, ...' / 'R? ...' opener still parses as the R trigger")
  void peerTriggerPunctuationNormalised() {
    org.junit.jupiter.api.Assertions.assertEquals("what's up",
        MessageListener.parseRTrigger(MessageListener.normalisePeerTrigger("R, what's up")).text());
    org.junit.jupiter.api.Assertions.assertEquals("thoughts?",
        MessageListener.parseRTrigger(MessageListener.normalisePeerTrigger("R? thoughts?")).text());
    org.junit.jupiter.api.Assertions.assertNull(
        MessageListener.parseRTrigger(MessageListener.normalisePeerTrigger("Really, no")));
  }
}
