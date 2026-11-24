package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.projects.ai.BotChainStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


class ChatModelChoiceTest {

  @Test
  @DisplayName("A bot-to-bot chain turn is forced onto opus high, never haiku")
  void chainTurnUsesOpusHigh() {
    final MessageListener.ModelChoice choice =
        MessageListener.chooseModel("yo whats good", "sonnet", BotChainStore.CHAIN_MODEL);

    assertEquals("opus-high", choice.model());
    assertEquals("yo whats good", choice.text());
  }

  @Test
  @DisplayName("The chain override beats a model prefix the peer bot wrote")
  void chainOverrideBeatsPrefix() {
    final MessageListener.ModelChoice choice =
        MessageListener.chooseModel("o think hard about this", "sonnet", BotChainStore.CHAIN_MODEL);

    assertEquals("opus-high", choice.model());
  }

  @Test
  @DisplayName("Normal chat is untouched by the override - no haiku for humans")
  void normalChatKeepsItsModel() {
    assertEquals("sonnet", MessageListener.chooseModel("hey R", "sonnet", null).model());
    assertEquals("opus-high", MessageListener.chooseModel("hey R", "opus-high", null).model());
    for (final String msg : new String[] {"o hey R", "f hey R", "c fix it", "flair do it", "u hey R"}) {
      assertEquals("sonnet", MessageListener.chooseModel(msg, "sonnet", null).model(), msg);
      assertEquals(msg, MessageListener.chooseModel(msg, "sonnet", null).text(), msg);
    }
  }

}
