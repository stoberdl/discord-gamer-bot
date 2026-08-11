package com.projects.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;


class CodingSessionStoreTest {

  @Test
  void roundTripsRecords() {
    final Map<String, CodingSessionStore.Record> map = new LinkedHashMap<>();
    map.put("thread-1", new CodingSessionStore.Record("sess-abc", "user-1", "chan-9"));
    map.put("thread-2", new CodingSessionStore.Record("sess-def", "user-2", "chan-8"));

    final Map<String, CodingSessionStore.Record> back =
        CodingSessionStore.deserialize(CodingSessionStore.serialize(map));

    assertEquals(2, back.size());
    assertEquals("sess-abc", back.get("thread-1").sessionId());
    assertEquals("user-1", back.get("thread-1").requesterId());
    assertEquals("chan-9", back.get("thread-1").parentChannelId());
    assertEquals("sess-def", back.get("thread-2").sessionId());
  }

  @Test
  void deserializeHandlesGarbage() {
    assertTrue(CodingSessionStore.deserialize("not json at all").isEmpty());
    assertTrue(CodingSessionStore.deserialize("").isEmpty());
    assertTrue(CodingSessionStore.deserialize(null).isEmpty());
  }

  @Test
  void deserializeToleratesMissingFields() {
    final Map<String, CodingSessionStore.Record> back =
        CodingSessionStore.deserialize("{\"thread-x\":{\"sessionId\":\"only-session\"}}");
    assertEquals("only-session", back.get("thread-x").sessionId());
    assertNull(back.get("thread-x").requesterId());
    assertNull(back.get("thread-x").parentChannelId());
    assertTrue(back.get("thread-x").requirements().isEmpty());
    assertTrue(back.get("thread-x").unmet().isEmpty());
    assertEquals(0, back.get("thread-x").attempts());
    assertTrue(!back.get("thread-x").pendingVerify());
  }

  @Test
  void roundTripsPlanAndVerifyState() {
    final Map<String, CodingSessionStore.Record> map = new LinkedHashMap<>();
    map.put("thread-p", new CodingSessionStore.Record("sess-p", "user-p", "chan-p",
        java.util.List.of("req one", "req two"), "small refactor",
        java.util.List.of("req two"), 1, true));

    final Map<String, CodingSessionStore.Record> back =
        CodingSessionStore.deserialize(CodingSessionStore.serialize(map));

    final CodingSessionStore.Record r = back.get("thread-p");
    assertEquals(java.util.List.of("req one", "req two"), r.requirements());
    assertEquals("small refactor", r.approach());
    assertEquals(java.util.List.of("req two"), r.unmet());
    assertEquals(1, r.attempts());
    assertTrue(r.pendingVerify());
  }
}
