package com.projects.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.spi.FilterReply;
import org.junit.jupiter.api.Test;

/** Colour rendering rules for the #logs mirror. */
class DiscordLogAppenderTest {

  private static final String ESC = "\u001B[";

  private static FilterReply decide(final String loggerName, final Level level) {
    final LoggingEvent event = new LoggingEvent();
    event.setLoggerName(loggerName);
    event.setLevel(level);
    return DiscordLogAppender.mirrorDecision(event);
  }

  @Test
  void levelsGetTheirOwnColour() {
    assertEquals(ESC + "1;31m", DiscordLogAppender.colourFor(Level.ERROR));
    assertEquals(ESC + "33m", DiscordLogAppender.colourFor(Level.WARN));
  }

  /** Colour is a signal, not decoration - routine levels stay grey. */
  @Test
  void routineLevelsShareTheQuietColour() {
    assertEquals(DiscordLogAppender.colourFor(Level.INFO),
        DiscordLogAppender.colourFor(Level.DEBUG));
    assertEquals(ESC + "30m", DiscordLogAppender.colourFor(Level.INFO));
  }

  @Test
  void nullLevelDoesNotBlowUp() {
    assertEquals(ESC + "30m", DiscordLogAppender.colourFor(null));
  }

  @Test
  void claudeLoggersAreRecognised() {
    assertTrue(DiscordLogAppender.isClaude("ClaudeCliRunner"));
    assertTrue(DiscordLogAppender.isClaude("ClaudeCallLog"));
    assertTrue(DiscordLogAppender.isClaude("ClaudeUsageMonitor"));
    assertTrue(DiscordLogAppender.isClaude("ClaudeSessionLimitManager"));
  }

  @Test
  void nonClaudeLoggersAreNot() {
    assertFalse(DiscordLogAppender.isClaude("RivalsMatchTracker"));
    assertFalse(DiscordLogAppender.isClaude("MessageListener"));
    assertFalse(DiscordLogAppender.isClaude(null));
    assertFalse(DiscordLogAppender.isClaude("MyClaudeThing"), "match is on the prefix, not anywhere");
  }

  /**
   * A jailbreak trip is reported by logging at WARN from {@code JailbreakFilter} rather than by
   * posting to the channel directly - so the mirror is the only thing carrying it to the logs
   * channel. If this rule ever stops forwarding that logger, the trips go silent.
   */
  @Test
  void jailbreakTripsAreMirroredToTheLogsChannel() {
    assertEquals(FilterReply.NEUTRAL,
        decide("com.projects.ai.JailbreakFilter", Level.WARN));
  }

  /** A logged string carrying its own fence would end the code block early. */
  @Test
  void sanitizeNeutralisesFences() {
    assertFalse(DiscordLogAppender.sanitize("output was ```json {}").contains("```"));
  }

  /** A logged escape could otherwise repaint every line after it. */
  @Test
  void sanitizeStripsEscapes() {
    final String dirty = "scraper said " + ESC + "31mRED";
    assertFalse(DiscordLogAppender.sanitize(dirty).contains("\u001B"));
  }

  @Test
  void wrapUsesTheAnsiFence() {
    final String wrapped = DiscordLogAppender.wrap("hello");
    assertTrue(wrapped.startsWith("```ansi\n"), wrapped);
    assertTrue(wrapped.endsWith("\n```"), wrapped);
  }

  /** Log posts must not @-mention anyone - the per-message ping was removed. */
  @Test
  void logPostsCarryNoMention() {
    final String out = DiscordLogAppender.wrap("scraper log");
    assertFalse(out.contains("<@"), out);
    assertTrue(out.startsWith("```ansi"), out);
  }

  /**
   * #logs is a signal channel, not a firehose: our own DEBUG stays in the journal. The league
   * poll's "no new matches" DEBUG alone was 285 Discord lines a day.
   */
  @Test
  void ourDebugIsNotMirroredButOurInfoIs() {
    assertEquals(FilterReply.DENY, decide("com.projects.league.LeagueMatchTracker", Level.DEBUG));
    assertEquals(FilterReply.NEUTRAL, decide("com.projects.league.LeagueMatchTracker", Level.INFO));
  }

  /** A library WARN/ERROR still gets through; its DEBUG firehose never does. */
  @Test
  void libraryNoiseIsFilteredByLevel() {
    assertEquals(FilterReply.DENY, decide("net.dv8tion.jda.internal.Requester", Level.DEBUG));
    assertEquals(FilterReply.DENY, decide("net.dv8tion.jda.internal.Requester", Level.INFO));
    assertEquals(FilterReply.NEUTRAL, decide("net.dv8tion.jda.internal.Requester", Level.WARN));
  }

  /** Half an escape sequence renders as literal junk mid-line. */
  @Test
  void longLineSplitsBeforeAnUnfinishedEscape() {
    final String line = "abcdefg" + ESC + "1;31mtail";
    final int cut = DiscordLogAppender.safeSplitIndex(line, 10);
    assertEquals(7, cut, "must back up to the start of the escape at index 7");
  }

  @Test
  void longLineSplitsAtTheLimitWhenNoEscapeIsStraddled() {
    assertEquals(10, DiscordLogAppender.safeSplitIndex("abcdefghijklmno", 10));
    assertEquals(10, DiscordLogAppender.safeSplitIndex(ESC + "31mabcdefghij", 10),
        "a completed escape before the cut is fine");
  }
}
