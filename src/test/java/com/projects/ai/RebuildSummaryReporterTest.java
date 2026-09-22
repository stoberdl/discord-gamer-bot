package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Covers the rebuild-summary routing decision: post back to the originating channel/thread by
 * default, and DM only when the request explicitly asked to be DM'd. These are the pure parsers
 * {@code runReport} uses to pick a target, so they can be checked without JDA or disk.
 */
class RebuildSummaryReporterTest {

  @Test
  void defaultsToChannelNotDm() {
    // No "dm" field (the normal case, incl. legacy requests): must NOT DM.
    final String json = "{\"channelId\":\"thread-123\",\"userId\":\"user-1\"}";
    assertFalse(RebuildSummaryReporter.wantsDm(json));
    assertEquals("thread-123", RebuildSummaryReporter.parseRequestField(json, "channelId"));
  }

  @Test
  void dmOnlyWhenExplicit() {
    final String json = "{\"channelId\":\"c\",\"userId\":\"u\",\"dm\":true}";
    assertTrue(RebuildSummaryReporter.wantsDm(json));
  }

  @Test
  void explicitDmFalseStaysChannel() {
    final String json = "{\"channelId\":\"c\",\"userId\":\"u\",\"dm\":false}";
    assertFalse(RebuildSummaryReporter.wantsDm(json));
  }

  @Test
  void garbageNeverDms() {
    // A corrupt request file must not accidentally route a private DM.
    assertFalse(RebuildSummaryReporter.wantsDm("not json"));
    assertFalse(RebuildSummaryReporter.wantsDm(null));
    assertNull(RebuildSummaryReporter.parseRequestField("not json", "channelId"));
  }

  @Test
  void successfulRebuildsStaySilent() {
    assertFalse(RebuildSummaryReporter.ANNOUNCE_SUCCESS);
  }
}
