package com.projects.botconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;


class LightsGateTest {

  private static final String OWNER = "100000000000000001";

  @Test
  @DisplayName("owner is allowed")
  void allowsOwner() {
    assertTrue(LightsGate.allowed(OWNER));
    assertTrue(LightsGate.check(OWNER, "status"));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @DisplayName("absent identity is denied, never treated as trusted")
  void deniesAbsentIdentity(final String userId) {
    assertFalse(LightsGate.allowed(userId));
    assertFalse(LightsGate.check(userId, "apply"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "   ",
      " 100000000000000001",
      "100000000000000001 ",
      "\t100000000000000001\n",
      "243524645683200074",      "24279986995200075",      "2438145559756800076",      "<@100000000000000001>",      "discord:100000000000000001"  })
  @DisplayName("near misses and other formats are denied")
  void deniesNearMisses(final String userId) {
    assertFalse(LightsGate.allowed(userId));
  }

  @Test
  @DisplayName("another full-tools user is still denied")
  void deniesOtherFullToolsUser() {
    final String otherFullToolsUser = "110890686873600046";
    assertFalse(LightsGate.allowed(otherFullToolsUser));
    assertFalse(LightsGate.check(otherFullToolsUser, "device"));
  }

  @Test
  @DisplayName("the gate reads no configuration at runtime")
  void idIsNotConfigurable() throws Exception {
    final Path source = Path.of(
        com.projects.botconfig.AppPaths.PROJECT_DIR,
        "src/main/java/com/projects/botconfig/LightsGate.java");
    assumeTrue(Files.exists(source), "source not present in this run");
    final String body = Files.readString(source).replaceAll("(?s)/\\*.*?\\*/", "");
    for (final String lookup : new String[] {"getenv", "getProperty", "Files.read", "AiConfig"}) {
      assertFalse(body.contains(lookup),
          "LightsGate must not read " + lookup + " - the id stays a compile-time constant");
    }
  }

  @Test
  @DisplayName("actor header is the discord: prefixed id")
  void actorHeaderShape() {
    assertEquals("discord:" + OWNER, LightsGate.actorHeader());
  }
}
