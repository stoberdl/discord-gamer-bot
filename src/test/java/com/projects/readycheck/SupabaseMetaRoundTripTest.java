package com.projects.readycheck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.projects.ReadyCheckManager;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Maybe users and the fired ready-at time survive a save + load (no live Supabase involved). */
class SupabaseMetaRoundTripTest {

  @Test
  void maybeAndFiredReadyAtRoundTrip() {
    final ReadyCheckManager.ReadyCheck c = new ReadyCheckManager.ReadyCheck(
        "rc-1", "g", "ch", "init", null, List.of("a", "b"));
    c.getMaybeUsers().add("a");
    c.getReadyUsers().add("init");
    c.readyAtFired(1_793_000_000_000L);
    c.getScheduledUsers().put("b", new ReadyCheckManager.ScheduledUser(1_793_000_600_000L, null));
    c.setMessageId("m1");

    final Gson gson = new Gson();
    final Map<String, Object> row = gson.fromJson(
        gson.toJson(SupabasePersistence.createActiveReadyCheckData(c, scheduled(c))),
        new TypeToken<Map<String, Object>>() {}.getType());
    final ReadyCheckManager.ReadyCheck back = SupabasePersistence.mapToReadyCheck(row);

    assertTrue(back.getMaybeUsers().contains("a"));
    assertEquals(1_793_000_000_000L, back.getFiredReadyAt());
    assertEquals(1_793_000_600_000L, back.getScheduledUsers().get("b").readyTimestamp());
    assertFalse(back.getScheduledUsers().containsKey(SupabasePersistence.META_KEY));
    assertEquals("m1", back.getMessageId());
  }

  @Test
  void oldRowsWithoutMetaStillLoad() {
    final Map<String, Object> row = new java.util.HashMap<>(Map.of(
        "id", "rc-2", "guild_id", "g", "channel_id", "ch", "initiator_id", "init",
        "target_users", List.of("a"), "scheduled_users", "{\"a\":{\"readyTimestamp\":5.0}}",
        "user_timers", "{\"a\":null}", "status", "ACTIVE", "message_id", "m2"));
    final ReadyCheckManager.ReadyCheck back = SupabasePersistence.mapToReadyCheck(row);
    assertEquals(5L, back.getScheduledUsers().get("a").readyTimestamp());
    assertEquals(0L, back.getFiredReadyAt());
    assertTrue(back.getUserTimers().isEmpty());
  }

  private static Map<String, Object> scheduled(final ReadyCheckManager.ReadyCheck c) {
    try {
      final var m = SupabasePersistence.class.getDeclaredMethod("createScheduledUsersData",
          ReadyCheckManager.ReadyCheck.class);
      m.setAccessible(true);
      @SuppressWarnings("unchecked")
      final Map<String, Object> out = (Map<String, Object>) m.invoke(null, c);
      return out;
    } catch (final ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }
}
