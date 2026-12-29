package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

class CcquotaTrackerTest {
  
  private static final long NOW = 1_788_494_400_000L;

  private static CcquotaTracker.Reading parse(final String info,
      final CcquotaTracker.Reading before) {
    return CcquotaTracker.parse(JsonParser.parseString(
        "{\"type\":\"rate_limit_event\",\"rate_limit_info\":" + info + "}").getAsJsonObject(),
        before, NOW);
  }

  /** Shape as posted in anthropics/claude-code#91857. */
  private static final String ALLOWED = "{\"status\":\"allowed\",\"resetsAt\":1788508800,"
      + "\"rateLimitType\":\"five_hour\",\"isUsingOverage\":false,\"unifiedWindows\":{"
      + "\"five_hour\":{\"utilization\":0.29,\"resetsAt\":1788508800},"
      + "\"seven_day\":{\"utilization\":0.13,\"resetsAt\":1789005600}}}";

  @Test
  void readsBothWindows() {
    final CcquotaTracker.Usage u = parse(ALLOWED, null).at(NOW);
    assertEquals(29, u.sessionPercent());
    assertEquals("Resets 4:00AM", u.sessionReset());
    assertEquals(13, u.weeklyPercent());
    assertEquals("Resets Sep 9, 10:00PM", u.weeklyReset());
    assertTrue(u.hasHeadroom());
  }

  @Test
  void nearlyFullIsNotMaxed() {
    final String full = ALLOWED.replace("0.29", "0.996");
    assertEquals(99, parse(full, null).at(NOW).sessionPercent());
  }

  @Test
  void rejectedIsMaxedUntilTheWindowResets() {
    final CcquotaTracker.Reading r = parse("{\"status\":\"rejected\",\"resetsAt\":1788508800,"
        + "\"rateLimitType\":\"five_hour\"}", parse(ALLOWED, null));
    assertTrue(r.at(NOW).sessionMaxed());
    assertEquals(13, r.at(NOW).weeklyPercent()); // not mentioned, so kept
    // Nothing calls claude while maxed, so the clock has to free it.
    final CcquotaTracker.Usage later = r.at(1_788_508_800_000L);
    assertEquals(0, later.sessionPercent());
    assertTrue(later.hasHeadroom());
  }

  @Test
  void anEventWithoutNumbersIsNotAReading() {
    assertNull(parse("{\"status\":\"allowed\",\"rateLimitType\":\"five_hour\"}", null));
  }

  @Test
  void onlyRateLimitLinesAreObserved() {
    CcquotaTracker.observeLine("{\"type\":\"result\",\"result\":\"ok\"}");
    CcquotaTracker.observeLine("not json \"rate_limit_event\"");
    CcquotaTracker.observeLine(null);
    assertNull(CcquotaTracker.getCached());
    final long reset = System.currentTimeMillis() / 1000 + 3600;
    CcquotaTracker.observeLine("{\"type\":\"rate_limit_event\",\"rate_limit_info\":"
        + ALLOWED.replaceAll("\"resetsAt\":\\d+", "\"resetsAt\":" + reset) + "}");
    assertEquals(29, CcquotaTracker.getCached().sessionPercent());
    assertFalse(CcquotaTracker.getCached().sessionMaxed());
  }
}
