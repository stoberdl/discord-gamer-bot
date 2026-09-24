package com.projects.ai;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Optional token-stats subtext line on every chat reply: this message's tokens, the whole
 * conversation's running total, and the current context size against the model's window.
 *
 *
 * <p>Message tokens come from the CLI's result envelope ({@code usage}, summed over every API call
 * in the turn). Conversation total and context size come from the session transcript jsonl, which
 * survives restarts: conversation = sum over every distinct assistant API call, context = the
 * prompt size (input + cache read + cache write) of the most recent call.
 */
public final class TokenStatsFooter {

  private static final Logger logger = LoggerFactory.getLogger(TokenStatsFooter.class);

  /** Leading text of the stats line, so it can be recognised in already-sent messages. */
  public static final String PREFIX = "-# tokens: ";

  private static Path storePath = Paths.get(AppPaths.PROJECT_DIR, "data", "token_footer.json");
  private static Path transcriptDir = Paths.get(System.getProperty("user.home"), ".claude",
      "projects", AppPaths.PROJECT_DIR.replaceAll("[^A-Za-z0-9]", "-"));
  private static Boolean enabled;

  /** Rendered line per session id, set at the end of each chat turn. */
  private static final Map<String, String> LINES = new ConcurrentHashMap<>();

  private TokenStatsFooter() {}

  /** Whether chat replies currently carry the stats line. Absent file means off. */
  public static synchronized boolean enabled() {
    if (enabled == null) {
      enabled = false;
      try {
        if (Files.exists(storePath)) {
          final JsonObject root = JsonParser.parseString(
              Files.readString(storePath, StandardCharsets.UTF_8)).getAsJsonObject();
          enabled = root.has("enabled") && root.get("enabled").getAsBoolean();
        }
      } catch (final Exception e) {
        logger.warn("[TOKENS] could not read {}", storePath, e);
      }
    }
    return enabled;
  }

  /** Flips the flag and writes it through. */
  public static synchronized void setEnabled(final boolean on) {
    enabled = on;
    try {
      Files.createDirectories(storePath.getParent());
      final JsonObject root = new JsonObject();
      root.addProperty("enabled", on);
      Files.writeString(storePath, root.toString(), StandardCharsets.UTF_8);
    } catch (final Exception e) {
      logger.warn("[TOKENS] could not write {}", storePath, e);
    }
    logger.info("[TOKENS] reply token footer {}", on ? "enabled" : "disabled");
  }

  /**
   * Records a finished chat turn's envelope against its session so the next footer render can
   * print it. Cheap no-op while the flag is off.
   */
  public static void record(final String sessionId, final JsonObject envelope) {
    if (sessionId == null || envelope == null || !enabled()) {
      return;
    }
    try {
      final long message = messageTokens(envelope);
      final long window = contextWindow(envelope);
      final long[] convoAndContext = fromTranscript(transcriptDir.resolve(sessionId + ".jsonl"));
      LINES.put(sessionId, render(message, convoAndContext[0], convoAndContext[1], window));
    } catch (final Exception e) {
      logger.warn("[TOKENS] could not compute stats for {}", sessionId, e);
    }
  }

  /** The stats line for a session, or null when off or nothing was recorded. */
  public static String lineFor(final String sessionId) {
    if (sessionId == null || !enabled()) {
      return null;
    }
    return LINES.get(sessionId);
  }

  static long messageTokens(final JsonObject envelope) {
    if (!envelope.has("usage") || !envelope.get("usage").isJsonObject()) {
      return 0;
    }
    return usageTotal(envelope.getAsJsonObject("usage"), true);
  }

  static long contextWindow(final JsonObject envelope) {
    long window = 0;
    if (envelope.has("modelUsage") && envelope.get("modelUsage").isJsonObject()) {
      for (final Map.Entry<String, JsonElement> e
          : envelope.getAsJsonObject("modelUsage").entrySet()) {
        if (e.getValue().isJsonObject() && e.getValue().getAsJsonObject().has("contextWindow")) {
          window = Math.max(window,
              e.getValue().getAsJsonObject().get("contextWindow").getAsLong());
        }
      }
    }
    return window;
  }

  /** {conversation total, current context} from a session transcript; zeros if unreadable. */
  static long[] fromTranscript(final Path file) {
    if (file == null || !Files.exists(file)) {
      return new long[] {0, 0};
    }
    // One API call is written as several lines (one per content block) sharing a message id and
    // usage, so dedupe by id or the totals double count.
    final Map<String, JsonObject> calls = new LinkedHashMap<>();
    try {
      final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
      for (final String line : lines) {
        if (!line.contains("\"usage\"")) {
          continue;
        }
        try {
          final JsonObject o = JsonParser.parseString(line).getAsJsonObject();
          if (!o.has("message") || !o.get("message").isJsonObject()) {
            continue;
          }
          final JsonObject msg = o.getAsJsonObject("message");
          if (!msg.has("usage") || !msg.get("usage").isJsonObject()) {
            continue;
          }
          final String id = msg.has("id") ? msg.get("id").getAsString() : "line" + calls.size();
          calls.remove(id);
          calls.put(id, msg.getAsJsonObject("usage"));
        } catch (final Exception ignored) {
          // a partial trailing line or a non-json line; skip it
        }
      }
    } catch (final Exception e) {
      logger.warn("[TOKENS] could not read transcript {}", file, e);
    }
    long convo = 0;
    JsonObject last = null;
    for (final JsonObject u : calls.values()) {
      convo += usageTotal(u, true);
      last = u;
    }
    return new long[] {convo, last == null ? 0 : usageTotal(last, false)};
  }

  private static long usageTotal(final JsonObject u, final boolean withOutput) {
    long t = num(u, "input_tokens") + num(u, "cache_creation_input_tokens")
        + num(u, "cache_read_input_tokens");
    if (withOutput) {
      t += num(u, "output_tokens");
    }
    return t;
  }

  private static long num(final JsonObject o, final String key) {
    return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsLong() : 0;
  }

  static String render(final long message, final long convo, final long context,
      final long window) {
    final StringBuilder sb = new StringBuilder(PREFIX)
        .append("msg ").append(compact(message))
        .append(" · convo ").append(compact(Math.max(convo, message)))
        .append(" · context ").append(compact(context));
    if (window > 0) {
      sb.append('/').append(compact(window))
          .append(" (").append(Math.round(context * 100.0 / window)).append("%)");
    }
    return sb.toString();
  }

  /** 950 -> "950", 12345 -> "12.3k", 2500000 -> "2.5M". */
  static String compact(final long n) {
    if (n < 1000) {
      return Long.toString(n);
    }
    if (n < 1_000_000) {
      return String.format(java.util.Locale.ROOT, "%.1fk", n / 1000.0);
    }
    return String.format(java.util.Locale.ROOT, "%.1fM", n / 1_000_000.0);
  }

  static synchronized void useForTest(final Path store, final Path transcripts) {
    storePath = store;
    transcriptDir = transcripts;
    enabled = null;
    LINES.clear();
  }
}
