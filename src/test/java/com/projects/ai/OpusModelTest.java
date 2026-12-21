package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;


class OpusModelTest {

  @Test
  void opusModelIsOpusFiveSix() {
    assertEquals("claude-opus-5-6", ClaudeCliRunner.OPUS_MODEL);
  }

  @Test
  void codingModelUsesTheOpusConstantUnlessDowngraded() {
    final String model = ClaudeCliRunner.codingModel();
    assertEquals(true, ClaudeCliRunner.OPUS_MODEL.equals(model) || "sonnet".equals(model),
        "coding model must be the opus constant, or sonnet when usage-downgraded, got: " + model);
  }
}
