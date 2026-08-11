package com.projects.coding;

import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicBoolean;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class CodingLiveView implements ClaudeStreamSession.Listener {

  private static final Logger logger = LoggerFactory.getLogger(CodingLiveView.class);

  
  private static final long FLUSH_MS = 2000;
  
  private static final int MAX_BODY = 1700;
  
  private static final int MAX_LINES = 22;
  
  private static final int MAX_DIFF_LINES = 14;

  private final MessageChannel channel;
  private final Deque<String> lines = new ArrayDeque<>();
  private final StringBuilder prose = new StringBuilder();
  private final long startMs = System.currentTimeMillis();
  private final AtomicBoolean dirty = new AtomicBoolean(false);
  private final AtomicBoolean stopped = new AtomicBoolean(false);

  private volatile Message liveMessage;
  private volatile String model = "";
  private volatile int thinkingTokens;
  private volatile Double cost;
  private volatile String activity = "starting";
  private volatile int toolCount;

  public CodingLiveView(final MessageChannel channel, final String model) {
    this.channel = channel;
    this.model = model;
  }

  
  public void start() {
    channel.sendMessage(render()).queue(
        m -> {
          liveMessage = m;
          Thread.startVirtualThread(this::flushLoop);
        },
        err -> logger.warn("[CODING] live view could not post: {}", err.getMessage()));
  }

  
  public void stop() {
    if (stopped.compareAndSet(false, true)) {
      flushNow();
    }
  }

  
  public String prose() {
    return prose.toString();
  }

  private void flushLoop() {
    while (!stopped.get()) {
      try {
        Thread.sleep(FLUSH_MS);
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
      if (dirty.getAndSet(false)) {
        flushNow();
      }
    }
  }

  private void flushNow() {
    final Message m = liveMessage;
    if (m == null) {
      return;
    }
    try {
      m.editMessage(render()).queue(null,
          err -> logger.debug("[CODING] live edit failed: {}", err.getMessage()));
    } catch (final RuntimeException e) {
      logger.debug("[CODING] live edit threw: {}", e.getMessage());
    }
  }

  private void touch(final String line) {
    synchronized (lines) {
      lines.addLast(line);
      while (lines.size() > MAX_LINES) {
        lines.removeFirst();
      }
    }
    dirty.set(true);
  }

  // ── rendering ─────────────────────────────────────────────────────────────

  private String render() {
    final long secs = (System.currentTimeMillis() - startMs) / 1000;
    final StringBuilder sb = new StringBuilder();
    sb.append("🛠️ `").append(model).append("` · ").append(secs).append("s");
    if (toolCount > 0) {
      sb.append(" · ").append(toolCount).append(" tool call").append(toolCount == 1 ? "" : "s");
    }
    if (cost != null) {
      sb.append(" · $").append(String.format("%.4f", cost));
    }
    if (!stopped.get()) {
      sb.append(" · ").append(activity);
    }
    sb.append('\n');

    final StringBuilder body = new StringBuilder();
    synchronized (lines) {
      for (final String l : lines) {
        body.append(l).append('\n');
      }
    }
    if (thinkingTokens > 0 && !stopped.get()) {
      body.append("🧠 thinking… ~").append(thinkingTokens).append(" tokens\n");
    }
    String out = body.toString();
    if (out.length() > MAX_BODY) {
      out = "…\n" + out.substring(out.length() - MAX_BODY);
    }
    sb.append(out);
    final String full = sb.toString().stripTrailing();
    return full.isEmpty() ? "🛠️ starting…" : full;
  }


  @Override
  public void onSessionId(final String sessionId) {
    activity = "thinking";
    dirty.set(true);
  }

  @Override
  public void onThinking(final int estimatedTokens) {
    thinkingTokens = estimatedTokens;
    activity = "thinking";
    dirty.set(true);
  }

  @Override
  public void onToolUse(final String name, final JsonObject input) {
    toolCount++;
    activity = name;
    switch (name) {
      case "Edit", "Write" -> touch(editLine(name, input));
      case "Bash" -> touch("⚡ `" + truncate(str(input, "command"), 120) + "`");
      case "Read" -> touch("📖 " + str(input, "file_path"));
      case "Glob", "Grep" -> touch("🔎 `" + truncate(str(input, "pattern"), 60) + "`"
          + (input.has("path") ? " in " + str(input, "path") : ""));
      case "WebSearch", "WebFetch" -> touch("🌐 " + truncate(
          input.has("query") ? str(input, "query") : str(input, "url"), 90));
      case "Agent" -> touch("🤖 subagent: " + truncate(str(input, "description"), 70));
      case "TodoWrite" -> touch("📋 checklist updated");
      default -> touch("🔧 " + name);
    }
  }

  
  private static String editLine(final String name, final JsonObject input) {
    final String file = str(input, "file_path");
    final String old = str(input, "old_string");
    final String neu = "Write".equals(name) ? str(input, "content") : str(input, "new_string");
    final StringBuilder sb = new StringBuilder();
    sb.append("Write".equals(name) ? "📄 " : "✏️ ").append(file).append('\n');
    sb.append("```diff\n");
    int n = 0;
    for (final String l : old.isEmpty() ? new String[0] : old.split("\n", -1)) {
      if (n++ >= MAX_DIFF_LINES) {
        break;
      }
      sb.append('-').append(clip(l)).append('\n');
    }
    for (final String l : neu.isEmpty() ? new String[0] : neu.split("\n", -1)) {
      if (n++ >= MAX_DIFF_LINES) {
        break;
      }
      sb.append('+').append(clip(l)).append('\n');
    }
    final int total = countLines(old) + countLines(neu);
    if (total > MAX_DIFF_LINES) {
      sb.append("… ").append(total - MAX_DIFF_LINES).append(" more line(s)\n");
    }
    sb.append("```");
    return sb.toString();
  }

  @Override
  public void onToolResult(final String text, final boolean isError) {
    if (isError) {
      touch("   ⚠️ " + truncate(firstLine(text), 140));
    }
    dirty.set(true);
  }

  @Override
  public void onText(final String text) {
    prose.append(text);
    final String shown = text.replaceAll("%%CODE\\{.*?\\}%%", "").strip();
    if (!shown.isEmpty()) {
      touch("💬 " + truncate(shown, 900));
    }
  }

  @Override
  public void onTurnEnd(final String subtype, final boolean isError, final Double costUsd) {
    if (costUsd != null) {
      cost = costUsd;
    }
    activity = "done";
    if (isError && "error_during_execution".equals(subtype)) {
      touch("⏹️ interrupted");
    } else if (isError) {
      touch("⚠️ turn ended with an error (" + subtype + ")");
    }
    stop();
  }

  @Override
  public void onProcessExit(final int code) {
    if (!stopped.get()) {
      touch("💀 the coding process exited (" + code + ")");
      stop();
    }
  }


  private static int countLines(final String s) {
    return s.isEmpty() ? 0 : s.split("\n", -1).length;
  }

  private static String clip(final String l) {
    return l.length() > 110 ? l.substring(0, 110) + "…" : l;
  }

  private static String firstLine(final String s) {
    final int i = s.indexOf('\n');
    return i < 0 ? s : s.substring(0, i);
  }

  private static String truncate(final String s, final int max) {
    if (s == null) {
      return "";
    }
    final String one = s.replace("```", "` ` `");
    return one.length() <= max ? one : one.substring(0, max - 1) + "…";
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
  }


  static String editLineForTest(final String name, final JsonObject input) {
    return editLine(name, input);
  }

  static String truncateForTest(final String s, final int max) {
    return truncate(s, max);
  }
}
