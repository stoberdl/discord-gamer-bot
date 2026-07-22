package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * Guards the arg-size logging added to {@link ClaudeCliRunner}. This is the observability that was
 * missing when an inlined master log silently pushed a single argv entry past Linux's 128KB
 * MAX_ARG_STRLEN and every claude call started failing with errno 7. The guard must ESCALATE to
 * WARN as an arg nears the limit and ERROR once it would exceed it, so it shows up in the #logs
 * mirror before (not after) calls break.
 */
class ClaudeCommandSizeLoggingTest {

  private static final int MAX_ARG_BYTES = 128 * 1024;

  private Logger logger;
  private ListAppender<ILoggingEvent> appender;

  @BeforeEach
  void attachAppender() {
    logger = (Logger) LoggerFactory.getLogger(ClaudeCliRunner.class);
    appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
  }

  @AfterEach
  void detachAppender() {
    logger.detachAppender(appender);
  }

  private ILoggingEvent invokeWith(final List<String> command) throws Exception {
    final Method m = ClaudeCliRunner.class.getDeclaredMethod(
        "logCommandSizes", String.class, List.class);
    m.setAccessible(true);
    m.invoke(null, "[test]", command);
    // The helper logs exactly one event per call.
    assertEquals(1, appender.list.size(), "expected exactly one log event");
    return appender.list.get(0);
  }

  private static String arg(final int bytes) {
    return "x".repeat(bytes); // ASCII => 1 byte each
  }

  @Test
  @DisplayName("normal-sized command logs at INFO with count/total")
  void logsInfoForNormalCommand() throws Exception {
    final ILoggingEvent e = invokeWith(List.of("claude", "--print", "--system-prompt", arg(8 * 1024)));
    assertEquals(Level.INFO, e.getLevel());
    final String msg = e.getFormattedMessage();
    assertTrue(msg.contains("[test] claude cmd: 4 args"), msg);
    assertTrue(msg.contains("--system-prompt="), msg);
  }

  @Test
  @DisplayName("arg nearing the single-arg limit escalates to WARN")
  void warnsWhenNearingLimit() throws Exception {
    // Between ARG_WARN_BYTES (100KB) and the 128KB hard limit.
    final ILoggingEvent e = invokeWith(List.of("--append-system-prompt", arg(110 * 1024)));
    assertEquals(Level.WARN, e.getLevel());
    assertTrue(e.getFormattedMessage().contains("nearing the single-arg limit"), e.getFormattedMessage());
  }

  @Test
  @DisplayName("arg over the OS limit escalates to ERROR and names E2BIG")
  void errorsWhenOverLimit() throws Exception {
    final ILoggingEvent e = invokeWith(List.of("--append-system-prompt", arg(MAX_ARG_BYTES + 1)));
    assertEquals(Level.ERROR, e.getLevel());
    final String msg = e.getFormattedMessage();
    assertTrue(msg.contains("E2BIG"), msg);
    assertTrue(msg.contains("errno 7"), msg);
  }
}
