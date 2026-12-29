package com.projects.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The real Claude subscription usage (session and weekly %, reset times), read from the
 * {@code rate_limit_event} lines the CLI puts in its stream-json output on every model response.
 * It works with the yearly {@code CLAUDE_CODE_OAUTH_TOKEN}, so no interactive login is involved.
 *
 * <p>Chat turns feed it for free through {@link #observe}. {@link #refresh} spends one tiny haiku
 * call, for when there is no recent chat to read from (after a restart, or a long quiet spell).
 */
public final class CcquotaTracker {
  private static final Logger logger = LoggerFactory.getLogger(CcquotaTracker.class);

  private static final long PROBE_TIMEOUT_SEC = 60;
  /** A failing probe is not repeated sooner than this. */
  private static final long PROBE_GAP_MS = 5 * 60 * 1000L;
  private static final ZoneId ZONE = ZoneId.of("America/New_York");
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mma", Locale.US);
  private static final DateTimeFormatter DAY =
      DateTimeFormatter.ofPattern("MMM d, h:mma", Locale.US);

  /** Latest usage reading. percent fields are 0-100; -1 means unknown. */
  public record Usage(int sessionPercent, String sessionReset,
                      int weeklyPercent, String weeklyReset, long fetchedAt) {
    public boolean sessionMaxed() {
      return sessionPercent >= 100;
    }

    public boolean weeklyMaxed() {
      return weeklyPercent >= 100;
    }

    /** True when there's headroom on both the session and weekly limits. */
    public boolean hasHeadroom() {
      return !sessionMaxed() && !weeklyMaxed();
    }
  }

  /** One limit window; {@code resetsAt} is epoch seconds, 0 when unknown. */
  record Window(int percent, long resetsAt) {
    static final Window UNKNOWN = new Window(-1, 0);

    /**
     * 0% once the reset time has passed. A maxed bot makes no calls, so no event would ever say
     * the window rolled over, and the deferred replies would wait forever.
     */
    Window at(final long nowMs) {
      return resetsAt > 0 && nowMs >= resetsAt * 1000L ? new Window(0, 0) : this;
    }
  }

  /** Both windows as last reported. */
  record Reading(Window session, Window weekly, long observedAt) {
    Usage at(final long nowMs) {
      final Window s = session.at(nowMs);
      final Window w = weekly.at(nowMs);
      return new Usage(s.percent(), resetText(s.resetsAt(), nowMs),
          w.percent(), resetText(w.resetsAt(), nowMs), observedAt);
    }
  }

  private static volatile Reading latest;
  private static volatile long lastProbeMs;

  private CcquotaTracker() {}

  /** Returns the most recent reading without spending a call, or null if none yet. */
  public static Usage getCached() {
    final Reading r = latest;
    return r == null ? null : r.at(System.currentTimeMillis());
  }

  /** {@link #observe(JsonObject)} for a raw output line; anything else is ignored. */
  static void observeLine(final String line) {
    if (line == null || !line.contains("\"rate_limit_event\"")) {
      return;
    }
    try {
      observe(JsonParser.parseString(line).getAsJsonObject());
    } catch (final RuntimeException e) {
      logger.debug("unreadable rate_limit_event: {}", e.toString());
    }
  }

  /** Takes the usage out of one stream-json event, if it is a {@code rate_limit_event}. */
  static void observe(final JsonObject event) {
    if (!event.has("type") || !"rate_limit_event".equals(event.get("type").getAsString())) {
      return;
    }
    final Reading before;
    final Reading after;
    synchronized (CcquotaTracker.class) {
      before = latest;
      after = parse(event, before, System.currentTimeMillis());
      if (after == null) {
        logger.warn("[USAGE] rate_limit_event without usage numbers: {}", event);
        return;
      }
      latest = after;
    }
    if (before == null || before.session().percent() != after.session().percent()
        || before.weekly().percent() != after.weekly().percent()) {
      logger.info("[USAGE] session {}% -> {}%, weekly {}% -> {}%",
          before == null ? "?" : before.session().percent(), after.session().percent(),
          before == null ? "?" : before.weekly().percent(), after.weekly().percent());
    }
    ClaudeUsageMonitor.onReading();
  }

  /**
   * The reading in {@code event}, keeping {@code before}'s value for a window it doesn't mention.
   * Null when it has no usable number at all.
   */
  static Reading parse(final JsonObject event, final Reading before, final long nowMs) {
    final JsonObject info = obj(event, "rate_limit_info");
    if (info == null) {
      return null;
    }
    final JsonObject windows = obj(info, "unifiedWindows");
    final Window session = window(info, windows, "five_hour");
    final Window weekly = window(info, windows, "seven_day");
    if (session == null && weekly == null) {
      return null;
    }
    return new Reading(
        session != null ? session : before != null ? before.session() : Window.UNKNOWN,
        weekly != null ? weekly : before != null ? before.weekly() : Window.UNKNOWN, nowMs);
  }

  private static Window window(final JsonObject info, final JsonObject windows, final String name) {
    // The top-level fields describe only the limiting window, and carry no utilization while the
    // status is "allowed"; unifiedWindows has every window every time.
    final boolean limiting = info.has("rateLimitType")
        && name.equals(info.get("rateLimitType").getAsString());
    final JsonObject own = windows == null ? null : obj(windows, name);
    final JsonObject w = own != null ? own : limiting ? info : null;
    if (w == null) {
      return null;
    }
    final long resetsAt = w.has("resetsAt") ? w.get("resetsAt").getAsLong() : 0;
    if (limiting && info.has("status") && "rejected".equals(info.get("status").getAsString())) {
      return new Window(100, resetsAt);
    }
    // Floor, so 99.6% used is not shown (and treated) as maxed. The epsilon absorbs 0.29 * 100.
    return w.has("utilization")
        ? new Window((int) Math.floor(w.get("utilization").getAsDouble() * 100 + 1e-6), resetsAt)
        : null;
  }

  /** "Resets 3:49PM", with the date when it is more than a day away; "" when unknown. */
  static String resetText(final long resetsAt, final long nowMs) {
    if (resetsAt <= 0) {
      return "";
    }
    final boolean today = resetsAt * 1000L - nowMs < TimeUnit.DAYS.toMillis(1);
    return "Resets " + (today ? TIME : DAY).format(Instant.ofEpochSecond(resetsAt).atZone(ZONE));
  }

  /**
   * Returns a reading no older than {@code maxAgeMs} if possible, spending one tiny haiku call
   * when the last one is older. Falls back to the last known reading (possibly null).
   */
  public static Usage refresh(final long maxAgeMs) {
    final Reading r = latest;
    final long now = System.currentTimeMillis();
    if ((r == null || now - r.observedAt() > maxAgeMs) && now - lastProbeMs >= PROBE_GAP_MS) {
      lastProbeMs = now;
      if (!ClaudeCliRunner.runUnderCliLock(PROBE_TIMEOUT_SEC, CcquotaTracker::probe)) {
        logger.debug("[USAGE] CLI busy, keeping the last reading");
      }
    }
    return getCached();
  }

  /** One-word haiku call whose only purpose is the rate_limit_event that comes with it. */
  private static void probe() {
    try {
      final Process proc = new ProcessBuilder(List.of("claude", "--print", "--model", "haiku",
          "--output-format", "stream-json", "--verbose", "--no-session-persistence",
          "--strict-mcp-config", "--tools", "", "--system-prompt", "Reply with: ok", "ok"))
          // Not the repo: its CLAUDE.md would be loaded into the prompt.
          .directory(new File(System.getProperty("java.io.tmpdir")))
          .redirectInput(new File("/dev/null"))
          .redirectErrorStream(true)
          .start();
      final Reading before = latest;
      final StringBuffer lastLine = new StringBuffer();
      final Thread reader = Thread.startVirtualThread(() -> {
        try (BufferedReader br = new BufferedReader(
            new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
          String line;
          while ((line = br.readLine()) != null) {
            observeLine(line);
            lastLine.setLength(0);
            lastLine.append(line);
          }
        } catch (final Exception e) {
          logger.debug("[USAGE] probe read ended: {}", e.toString());
        }
      });
      if (!proc.waitFor(PROBE_TIMEOUT_SEC, TimeUnit.SECONDS)) {
        proc.destroyForcibly();
      }
      reader.join(2000);
      if (latest == before) {
        logger.warn("[USAGE] probe gave no reading, last output: {}",
            lastLine.length() > 600 ? lastLine.substring(0, 600) : lastLine);
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (final Exception e) {
      logger.warn("[USAGE] probe failed: {}", e.getMessage());
    }
  }

  private static JsonObject obj(final JsonObject root, final String key) {
    return root.has(key) && root.get(key).isJsonObject() ? root.getAsJsonObject(key) : null;
  }
}
