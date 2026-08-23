package com.projects.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class CcquotaTracker {
  private static final Logger logger = LoggerFactory.getLogger(CcquotaTracker.class);

  
  private static volatile String lastLoggedReading;
  private static final long CALL_TIMEOUT_SEC = 60;
  private static final long CACHE_TTL_MS = 5 * 60 * 1000L;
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

  private static volatile Usage cached;

  private CcquotaTracker() {}

  
  public static Usage getCached() {
    return cached;
  }

  
  public static Usage fetch() {
    return fetch(false);
  }

  
  public static Usage forceFetch() {
    return fetch(true);
  }

  private static Usage fetch(final boolean force) {
    final Usage current = cached;
    if (!force && current != null
        && System.currentTimeMillis() - current.fetchedAt() < CACHE_TTL_MS) {
      return current;
    }
    final boolean ran = ClaudeCliRunner.runUnderCliLock(CALL_TIMEOUT_SEC, () -> {
      final Usage fresh = runCcquota();
      if (fresh != null) {
        cached = fresh;
      }
    });
    if (!ran) {
      logger.debug("[text kept private]");
    }
    return cached;
  }

  private static final String PROJECT_DIR = com.projects.botconfig.AppPaths.PROJECT_DIR;

  private static Usage runCcquota() {
    try {
      final ProcessBuilder pb = new ProcessBuilder("bash", "scripts/claude-usage.sh");
      pb.directory(new java.io.File(PROJECT_DIR));
      pb.environment().remove("CLAUDE_CODE_OAUTH_TOKEN");
      final Process proc = pb.start();

      final StringBuilder sb = new StringBuilder();
      final StringBuilder err = new StringBuilder();
      final Thread errReader = Thread.startVirtualThread(() -> {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getErrorStream()))) {
          String line;
          while ((line = br.readLine()) != null) {
            err.append(line).append('\n');
          }
        } catch (final Exception ignored) {
        }
      });

      try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
        String line;
        while ((line = br.readLine()) != null) {
          sb.append(line);
        }
      }
      errReader.join(2000);

      final boolean finished = proc.waitFor(CALL_TIMEOUT_SEC, TimeUnit.SECONDS);
      if (!finished) {
        proc.destroyForcibly();
        logger.warn("ccquota timed out");
        return null;
      }

      final String raw = sb.toString();
      final int jsonStart = raw.indexOf('{');
      if (jsonStart < 0) {
        final String reason = err.toString().strip();
        logger.warn("[text kept private]",
            proc.exitValue(),
            raw.length() > 200 ? raw.substring(0, 200) : raw,
            reason.length() > 600 ? reason.substring(0, 600) : reason);
        return null;
      }

      final JsonObject root = JsonParser.parseString(raw.substring(jsonStart)).getAsJsonObject();
      final JsonObject session = obj(root, "currentsession");
      final JsonObject weekly = obj(root, "currentweekallmodels");

      final Usage usage = new Usage(
          percent(session), reset(session),
          percent(weekly), reset(weekly),
          System.currentTimeMillis());
      final String reading = usage.sessionPercent() + "/" + usage.weeklyPercent();
      if (reading.equals(lastLoggedReading)) {
        logger.debug("ccquota: session {}% ({}), weekly {}% (unchanged)",
            usage.sessionPercent(), usage.sessionReset(), usage.weeklyPercent());
      } else {
        lastLoggedReading = reading;
        logger.info("ccquota: session {}% ({}), weekly {}%",
            usage.sessionPercent(), usage.sessionReset(), usage.weeklyPercent());
      }
      return usage;
    } catch (final Exception e) {
      logger.warn("ccquota call failed: {}", e.getMessage());
      return null;
    }
  }

  private static JsonObject obj(final JsonObject root, final String key) {
    return root.has(key) && root.get(key).isJsonObject() ? root.getAsJsonObject(key) : null;
  }

  private static int percent(final JsonObject o) {
    return o != null && o.has("percent") ? o.get("percent").getAsInt() : -1;
  }

  private static String reset(final JsonObject o) {
    return o != null && o.has("reset") ? o.get("reset").getAsString() : "";
  }
}
