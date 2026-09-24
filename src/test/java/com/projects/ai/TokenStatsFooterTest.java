package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TokenStatsFooterTest {

  @TempDir
  Path tmp;

  private static final String ENVELOPE = "{\"session_id\":\"s1\",\"usage\":{\"input_tokens\":10,"
      + "\"cache_creation_input_tokens\":1000,\"cache_read_input_tokens\":20000,"
      + "\"output_tokens\":500},\"modelUsage\":{\"claude-opus\":{\"contextWindow\":200000}}}";

  @BeforeEach
  void setUp() {
    TokenStatsFooter.useForTest(tmp.resolve("token_footer.json"), tmp);
  }

  @AfterEach
  void tearDown() {
    TokenStatsFooter.useForTest(
        Paths.get(AppPaths.PROJECT_DIR, "data", "token_footer.json"),
        Paths.get(System.getProperty("user.home"), ".claude", "projects",
            AppPaths.PROJECT_DIR.replaceAll("[^A-Za-z0-9]", "-")));
  }

  private static JsonObject env() {
    return JsonParser.parseString(ENVELOPE).getAsJsonObject();
  }

  @Test
  void offByDefaultAndTogglePersists() {
    assertFalse(TokenStatsFooter.enabled());
    TokenStatsFooter.setEnabled(true);
    TokenStatsFooter.useForTest(tmp.resolve("token_footer.json"), tmp);
    assertTrue(TokenStatsFooter.enabled());
    TokenStatsFooter.setEnabled(false);
    assertFalse(TokenStatsFooter.enabled());
  }

  @Test
  void messageTokensAndWindowFromEnvelope() {
    assertEquals(21510, TokenStatsFooter.messageTokens(env()));
    assertEquals(200000, TokenStatsFooter.contextWindow(env()));
  }

  @Test
  void transcriptDedupesCallsAndTakesLastPromptAsContext() throws Exception {
    final String a = "{\"type\":\"assistant\",\"message\":{\"id\":\"m1\",\"usage\":"
        + "{\"input_tokens\":100,\"cache_read_input_tokens\":900,\"output_tokens\":50}}}";
    final String b = "{\"type\":\"assistant\",\"message\":{\"id\":\"m2\",\"usage\":"
        + "{\"input_tokens\":5,\"cache_read_input_tokens\":1995,\"output_tokens\":20}}}";
    Files.writeString(tmp.resolve("s1.jsonl"),
        String.join("\n", a, a, "{\"type\":\"user\"}", b, "{broken"));
    // convo = (100+900+50) + (5+1995+20); context = 5+1995
    assertArrayEquals(new long[] {3070, 2000},
        TokenStatsFooter.fromTranscript(tmp.resolve("s1.jsonl")));
    assertArrayEquals(new long[] {0, 0}, TokenStatsFooter.fromTranscript(tmp.resolve("x.jsonl")));
  }

  @Test
  void renderAndCompact() {
    assertEquals("950", TokenStatsFooter.compact(950));
    assertEquals("12.3k", TokenStatsFooter.compact(12345));
    assertEquals("2.5M", TokenStatsFooter.compact(2_500_000));
    assertEquals("-# tokens: msg 21.5k · convo 40.0k · context 50.0k/200.0k (25%)",
        TokenStatsFooter.render(21510, 40000, 50000, 200000));
    assertEquals("-# tokens: msg 500 · convo 500 · context 0",
        TokenStatsFooter.render(500, 0, 0, 0));
  }

  @Test
  void recordOnlyWhileEnabled() {
    TokenStatsFooter.record("s1", env());
    assertNull(TokenStatsFooter.lineFor("s1"));
    TokenStatsFooter.setEnabled(true);
    TokenStatsFooter.record("s1", env());
    assertTrue(TokenStatsFooter.lineFor("s1").startsWith("-# tokens: msg 21.5k"));
    TokenStatsFooter.setEnabled(false);
    assertNull(TokenStatsFooter.lineFor("s1"));
  }

  @Test
  void statsLineSitsAbovePersonaFooter() {
    TokenStatsFooter.setEnabled(true);
    TokenStatsFooter.record("tok-sess", env());
    final String out = PersonaStore.appendPersonaFooter("answer", "tok-sess");
    assertTrue(out.startsWith("answer\n-# tokens: msg 21.5k"), out);
    assertFalse(out.contains("-# tokens:") && out.indexOf("-# tokens:") < out.indexOf("answer"));
  }

  /** Queued replies (sent while the bot was restarting) must take the chat-turn path too. */
  @Test
  void queuedMentionPathCarriesSessionForFooter() throws Exception {
    final String src = Files.readString(Paths.get(
        "src/main/java/com/projects/listeners/MessageListener.java"));
    final int start = src.indexOf("void processQueuedMention(");
    assertTrue(start > 0);
    final int next = src.indexOf("\n  private ", start + 1);
    final String body = src.substring(start, next > 0 ? next : src.length());
    assertTrue(body.contains("ClaudeCliRunner.runChatTurn("), "queued path lost its session");
    assertFalse(body.contains("runWithTracking("), "queued path went back to text-only execute");
    assertTrue(body.contains("appendPersonaFooter(result.text(), sessionId)"));
  }
}
