package com.projects.ai;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


class RebuildSummaryReporterTest {

  @Test
  @DisplayName("[text kept private]")
  void extractsUserIdForDmDelivery() {
    final String json =
        "{\"channelId\":\"111\",\"userId\":\"100000000000000001\",\"instruction\":\"fix it\"}";
    assertEquals("100000000000000001",
        RebuildSummaryReporter.parseRequestField(json, "userId"));
  }

  @Test
  @DisplayName("[text kept private]")
  void missingUserIdReturnsNull() {
    final String json = "{\"channelId\":\"111\",\"instruction\":\"fix it\"}";
    assertNull(RebuildSummaryReporter.parseRequestField(json, "userId"));
  }

  @Test
  @DisplayName("[text kept private]")
  void malformedJsonReturnsNull() {
    assertNull(RebuildSummaryReporter.parseRequestField("not json", "userId"));
    assertNull(RebuildSummaryReporter.parseRequestField("", "userId"));
  }
}
