package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.projects.ai.BotChainStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


class ChatModelChoiceTest {

  @Test
  @DisplayName("[text kept private]")
  void chainTurnUsesHaiku() {
    final MessageListener.ModelChoice choice =
        MessageListener.chooseModel("yo whats good", "opus-medium", BotChainStore.CHAIN_MODEL);

    assertEquals("haiku", choice.model());
    assertEquals("yo whats good", choice.text());
  }

  @Test
  @DisplayName("The chain override beats a model prefix the peer bot wrote")
  void chainOverrideBeatsPrefix() {
    final MessageListener.ModelChoice choice =
        MessageListener.chooseModel("o think hard about this", "sonnet", BotChainStore.CHAIN_MODEL);

    assertEquals("haiku", choice.model());
  }

  @Test
  @DisplayName("Normal chat is untouched by the override - no haiku for humans")
  void normalChatKeepsItsModel() {
    assertEquals("sonnet", MessageListener.chooseModel("hey R", "sonnet", null).model());
    assertEquals("opus-medium", MessageListener.chooseModel("hey R", "opus-medium", null).model());
    for (final String msg : new String[] {"o hey R", "f hey R", "c fix it", "flair do it", "u hey R"}) {
      assertEquals("sonnet", MessageListener.chooseModel(msg, "sonnet", null).model(), msg);
      assertEquals(msg, MessageListener.chooseModel(msg, "sonnet", null).text(), msg);
    }
  }

}
