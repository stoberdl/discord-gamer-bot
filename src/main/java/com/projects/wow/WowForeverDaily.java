package com.projects.wow;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


final class WowForeverDaily {
  private static final Logger logger = LoggerFactory.getLogger(WowForeverDaily.class);
  static final ZoneId ZONE = ZoneId.of("America/New_York");
  static final LocalTime AT = LocalTime.of(9, 0);

  private WowForeverDaily() {}

  /** Delay until the next 9am Eastern after {@code now}. */
  static Duration untilNext(final ZonedDateTime now) {
    ZonedDateTime next = now.withZoneSameInstant(ZONE).with(AT);
    if (!next.isAfter(now)) next = next.plusDays(1).with(AT);
    return Duration.between(now, next);
  }

  /** The digest text for changes in (from, to], or null when nobody gained anything. */
  static String digest(final Path dir, final Instant from, final Instant to) {
    final List<String> rows = new ArrayList<>();
    if (!Files.isDirectory(dir)) return null;
    try (Stream<Path> files = Files.list(dir)) {
      for (final Path f : files.filter(p -> p.toString().endsWith(".jsonl")).sorted().toList()) {
        final String row = row(f, from, to);
        if (row != null) rows.add(row);
      }
    } catch (final IOException e) {
      logger.warn("WoW Forever daily digest: {}", e.toString());
      return null;
    }
    if (rows.isEmpty()) return null;
    return "**WoW Forever, last 24h**\n" + String.join("\n", rows);
  }

  /** One character's line, or null when level and professions did not go up. */
  static String row(final Path file, final Instant from, final Instant to) {
    try {
      return row(Files.readAllLines(file, StandardCharsets.UTF_8), from, to);
    } catch (final IOException | RuntimeException e) {
      logger.info("WoW Forever daily skip {}: {}", file, e.toString());
      return null;
    }
  }

  /** Same as above over the change log's raw jsonl lines. */
  static String row(final List<String> lines, final Instant from, final Instant to) {
    JsonObject before = null;
    JsonObject first = null;
    JsonObject after = null;
    for (final String l : lines) {
      if (l.isBlank()) continue;
      final JsonObject o = JsonParser.parseString(l).getAsJsonObject();
      final Instant ts = Instant.parse(o.get("ts").getAsString());
      if (!ts.isAfter(from)) before = o;
      else if (first == null && !ts.isAfter(to)) first = o;
      if (!ts.isAfter(to)) after = o;
    }
    if (before == null) before = first;
    if (after == null || after == before) return null;
    final List<String> parts = new ArrayList<>();
    final int lv0 = before == null ? 0 : before.get("level").getAsInt();
    final int lv1 = after.get("level").getAsInt();
    if (before != null && lv1 > lv0) parts.add("lv " + lv0 + " → " + lv1);
    final Map<String, Integer> p0 = profs(before);
    for (final Map.Entry<String, Integer> e : profs(after).entrySet()) {
      final Integer old = p0.get(e.getKey());
      if (old == null && before != null) parts.add("new " + e.getKey() + " " + e.getValue());
      else if (old != null && e.getValue() > old) {
        parts.add(e.getKey() + " " + old + " → " + e.getValue());
      }
    }
    if (parts.isEmpty()) return null;
    return "**" + after.get("name").getAsString() + "**: " + String.join(", ", parts);
  }

  private static Map<String, Integer> profs(final JsonObject snap) {
    final Map<String, Integer> m = new LinkedHashMap<>();
    if (snap == null || !snap.has("profs")) return m;
    for (final JsonElement e : snap.getAsJsonArray("profs")) {
      final JsonObject p = e.getAsJsonObject();
      m.put(p.get("name").getAsString(), p.get("cur").getAsInt());
    }
    return m;
  }
}
