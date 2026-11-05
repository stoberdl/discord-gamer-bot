package com.projects.gameserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

class EnshroudedHealthGateTest {
  @Test
  void otherUsersAreRefusedBeforeAnyHostCall() {
    for (final String id : new String[] {"123211874304000062", "", null}) {
      final JsonObject out = EnshroudedTools.ownerHealth(id);
      assertFalse(out.get("ok").getAsBoolean());
      assertEquals("not available", out.get("error").getAsString());
    }
  }

  @Test
  void theSharedOpsDoNotOfferHealth() {
    final JsonObject req = new JsonObject();
    req.addProperty("op", "health");
    assertFalse(EnshroudedTools.handle(req).get("ok").getAsBoolean());
  }
}
