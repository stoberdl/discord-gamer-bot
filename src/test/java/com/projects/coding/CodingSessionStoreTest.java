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
  }
}
