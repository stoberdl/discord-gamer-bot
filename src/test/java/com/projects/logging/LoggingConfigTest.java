package com.projects.logging;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.ai.DiscordCommandExecutorTestHook;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;


class LoggingConfigTest {

  private static String mainConfig() throws Exception {
    try (InputStream in = LoggingConfigTest.class.getResourceAsStream("/logback.xml")) {
      assertNotNull(in, "src/main/resources/logback.xml must be on the classpath");
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void mainConfigWritesRollingFileAndKeepsOurDebug() throws Exception {
    final String xml = mainConfig();
    assertTrue(xml.contains("RollingFileAppender"));
    assertTrue(xml.contains("<file>logs/bot.log</file>"));
    assertTrue(xml.contains("<maxHistory>14</maxHistory>"));
    assertTrue(xml.contains("<logger name=\"com.projects\" level=\"DEBUG\"/>"));
    assertTrue(xml.contains("<logger name=\"okhttp3\" level=\"WARN\"/>"));
  }

  @Test
  void testConfigNeverWritesTheLiveLogFile() throws Exception {
    try (InputStream in = LoggingConfigTest.class.getResourceAsStream("/logback-test.xml")) {
      assertNotNull(in);
      assertFalse(new String(in.readAllBytes(), StandardCharsets.UTF_8).contains("bot.log"));
    }
  }

  @Test
  void failedDiscordActionResultsAreRecognised() {
    assertTrue(DiscordCommandExecutorTestHook.isFailure("[Failed to kick member: Missing perms]"));
    assertTrue(DiscordCommandExecutorTestHook.isFailure("[Invalid time format - use ISO 8601]"));
    assertTrue(DiscordCommandExecutorTestHook.isFailure("[⚠️ command failed: x]"));
    assertFalse(DiscordCommandExecutorTestHook.isFailure("✅ Pinned message"));
    assertFalse(DiscordCommandExecutorTestHook.isFailure(null));
  }
}
