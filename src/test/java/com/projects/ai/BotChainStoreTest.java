package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Safety caps for bot-to-bot reply chains: allowlist, turn cap, cooldown, kill phrase. */
class BotChainStoreTest {

  private static final String PEER = "110890686873600046";
  private static final String CHANNEL = "999828121190400054";

  @BeforeEach
  void configureChain() {
    // Env vars can't be set from a unit test, so install a known config instead.
    BotChainStore.configure(Set.of(PEER), 3, 0L, "stop chatting");
  }

  @Test
  @DisplayName("[text kept private]")
  void allowlistedBotTriggersReply() {
    assertTrue(BotChainStore.isChainTrigger(PEER, true));

    final BotChainStore.Turn turn = BotChainStore.requestTurn(CHANNEL, "yo R what's good");
    assertTrue(turn.allowed());
    assertEquals(1, BotChainStore.turns(CHANNEL));
  }

  @Test
  @DisplayName("A bot that isn't allowlisted is still ignored")
  void nonAllowlistedBotIgnored() {
    assertFalse(BotChainStore.isChainTrigger("222143761612800047", true));
  }

  @Test
  @DisplayName("[text kept private]")
  void allowlistedBotNotReplyingIgnored() {
    assertFalse(BotChainStore.isChainTrigger(PEER, false));
  }

  @Test
  @DisplayName("[text kept private]")
  void turnCapEndsChain() {
    for (int i = 1; i <= 3; i++) {
      assertTrue(BotChainStore.requestTurn(CHANNEL, "turn " + i).allowed(), "turn " + i);
    }
    final BotChainStore.Turn capped = BotChainStore.requestTurn(CHANNEL, "one more");
    assertFalse(capped.allowed());
    assertEquals("turn cap", capped.reason());

    // Hard stop: the chain stays dead for every message after the cap.
    final BotChainStore.Turn after = BotChainStore.requestTurn(CHANNEL, "please?");
    assertFalse(after.allowed());
    assertEquals("chain stopped", after.reason());
  }

  @Test
  @DisplayName("The kill phrase ends the chain immediately")
  void killPhraseEndsChain() {
    assertTrue(BotChainStore.requestTurn(CHANNEL, "hello there").allowed());

    final BotChainStore.Turn killed = BotChainStore.requestTurn(CHANNEL, "alright STOP CHATTING now");
    assertFalse(killed.allowed());
    assertEquals("kill phrase", killed.reason());

    // Nothing revives it, even though the turn cap wasn't reached.
    assertFalse(BotChainStore.requestTurn(CHANNEL, "still there?").allowed());
  }

  @Test
  @DisplayName("A human typing the kill phrase stops the chain")
  void stopCommandEndsChain() {
    assertTrue(BotChainStore.isKillPhrase("Stop Chatting"));
    assertFalse(BotChainStore.isKillPhrase("carry on"));

    BotChainStore.stop(CHANNEL);
    assertFalse(BotChainStore.requestTurn(CHANNEL, "hello").allowed());
  }

  @Test
  @DisplayName("The per-chain cooldown paces replies")
  void cooldownPacesReplies() {
    BotChainStore.configure(Set.of(PEER), 10, 5_000L, "stop chatting");

    assertEquals(0, BotChainStore.requestTurn(CHANNEL, "first").delayMs());
    final long secondDelay = BotChainStore.requestTurn(CHANNEL, "second").delayMs();
    assertTrue(secondDelay > 0 && secondDelay <= 5_000L,
        "second turn should wait out the cooldown, was " + secondDelay);
  }
}
