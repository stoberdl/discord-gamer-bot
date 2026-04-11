package com.projects.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class CcusageTracker {
  private static final Logger logger = LoggerFactory.getLogger(CcusageTracker.class);
  private static final String CCUSAGE_PATH =
      "[text kept private]";

  public record CcusageSnapshot(long totalTokens, double totalCost) {}

  private CcusageTracker() {}

  
  public static CcusageSnapshot snapshot() {
    try {
      final ProcessBuilder pb =
          new ProcessBuilder("sh", "-c", CCUSAGE_PATH + " daily --json 2>&1");
      pb.environment().put("HOME", "/home/botuser");
      final Process proc = pb.start();

      final StringBuilder sb = new StringBuilder();
      try (final BufferedReader br =
          new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
        String line;
        while ((line = br.readLine()) != null) {
          sb.append(line);
        }
      }

      final boolean finished = proc.waitFor(10, TimeUnit.SECONDS);
      if (!finished) {
        proc.destroyForcibly();
        return new CcusageSnapshot(0, 0);
      }

      final String raw = sb.toString();
      final int jsonStart = raw.indexOf('{');
      if (jsonStart < 0) {
        return new CcusageSnapshot(0, 0);
      }

      final JsonObject root = JsonParser.parseString(raw.substring(jsonStart)).getAsJsonObject();
      final JsonArray daily = root.getAsJsonArray("daily");
      if (daily == null) {
        return new CcusageSnapshot(0, 0);
      }

      long totalTokens = 0;
      double totalCost = 0;
      for (int i = 0; i < daily.size(); i++) {
        final JsonObject day = daily.get(i).getAsJsonObject();
        totalTokens += day.get("totalTokens").getAsLong();
        totalCost += day.get("totalCost").getAsDouble();
      }
      return new CcusageSnapshot(totalTokens, totalCost);

    } catch (final Exception e) {
      logger.debug("ccusage snapshot failed: {}", e.getMessage());
      return new CcusageSnapshot(0, 0);
    }
  }
}
