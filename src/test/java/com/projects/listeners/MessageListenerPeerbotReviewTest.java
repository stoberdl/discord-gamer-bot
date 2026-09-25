package com.projects.listeners;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Calls the real {@link MessageListener#isVerificationRequest}, not a copy of its logic. */
class MessageListenerPeerbotReviewTest {

  @ParameterizedTest
  @ValueSource(strings = {"fact check this", "fact-check that", "can you verify", "confirm?",
      "is this right", "Is that TRUE", "is it accurate", "check this", "double-check it"})
  void detectsVerificationAsks(final String message) {
    assertTrue(MessageListener.isVerificationRequest(message));
  }

  @ParameterizedTest
  @ValueSource(strings = {"alright cool", "bright idea", "true lol", "thanks", "got it",
      "checking my email", "that's right up my alley"})
  void ignoresCasualReplies(final String message) {
    assertFalse(MessageListener.isVerificationRequest(message));
  }

  @org.junit.jupiter.api.Test
  void nullIsNotARequest() {
    assertFalse(MessageListener.isVerificationRequest(null));
  }
}
