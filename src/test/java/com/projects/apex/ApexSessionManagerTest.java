package com.projects.apex;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Trigger-membership rules for the Apex session tracker. The full presence flow needs live JDA,
 * a roster and the ALS API, so it is exercised in the bot; this pins the one decision that
 * determines whose Apex presence counts toward a session.
 */
class ApexSessionManagerTest {

  
  @Test
  void island3CountsAsTriggerMember() {
    assertTrue(ApexSessionManager.isTriggerMember("100000000000000018"));
  }

  /** An unrelated, non-full-tools user is not a trigger member. */
  @Test
  void randomUserIsNotTriggerMember() {
    assertFalse(ApexSessionManager.isTriggerMember("61"));
  }
}
