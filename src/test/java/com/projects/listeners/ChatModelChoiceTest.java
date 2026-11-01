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
    assertEquals("opus-medium", MessageListener.chooseModel("o hey R", "sonnet", null).model());
    assertEquals("sonnet", MessageListener.chooseModel("u hey R", "sonnet", null).model());
    assertEquals("u hey R", MessageListener.chooseModel("u hey R", "sonnet", null).text());
    assertEquals("sonnet", MessageListener.chooseModel("t hey R", "sonnet", null).model());
    assertEquals("fable", MessageListener.chooseModel("f hey R", "sonnet", null).model());
    assertEquals("sonnet", MessageListener.chooseModel("c fix it", "opus-medium", null).model());
    assertEquals("fix it", MessageListener.chooseModel("c fix it", "opus-medium", null).text());
    assertEquals("opus-medium", MessageListener.chooseModel("cat pics", "opus-medium", null).model());
  }

  @Test
  @DisplayName("[text kept private]")
  void prefixStrippedFromText() {
    assertEquals("hey R", MessageListener.chooseModel("o hey R", "sonnet", null).text());
    assertEquals("hey R", MessageListener.chooseModel("hey R", "sonnet", null).text());
  }
}
