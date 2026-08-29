package com.projects.botconfig;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LightsGate {
  private static final Logger logger = LoggerFactory.getLogger(LightsGate.class);

  
  private static final String OWNER = "100000000000000001";

  private LightsGate() {}

  
  public static boolean allowed(final String userId) {
    return OWNER.equals(userId);
  }

  
  public static boolean check(final String userId, final String op) {
    if (allowed(userId)) {
      return true;
    }
    logger.warn("[LIGHTS] DENIED op={} actor={}", op, userId == null ? "<none>" : userId);
    return false;
  }

  
  public static String actorHeader() {
    return "discord:" + OWNER;
  }
}
