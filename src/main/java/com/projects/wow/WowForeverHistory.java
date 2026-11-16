package com.projects.wow;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Per-character history of WoW Forever gear/level/spec/professions:
 * {@code logs/wow_forever/<slug>.jsonl}, one JSON line per refresh where something changed.
 * Unchanged refreshes write nothing, so the file is a change log, not a poll log.
 */
final class WowForeverHistory {
  private static final Logger logger = LoggerFactory.getLogger(WowForeverHistory.class);
  private static final Gson GSON = new Gson();
  static Path dir = Path.of(AppPaths.PROJECT_DIR, "logs", "wow_forever");
  /** slug -> last snapshot body (no timestamp), to skip unchanged refreshes. */
  private static final Map<String, String> LAST = new ConcurrentHashMap<>();

  private WowForeverHistory() {}

  /** The comparable part of a snapshot: level, ilvl, spec, gear by slot, professions. */
  static JsonObject snapshot(final WowForeverRoster.Char c, final JsonObject equipment) {
    final JsonObject j = new JsonObject();
    j.addProperty("name", c.name());
    j.addProperty("level", c.level());
    j.addProperty("itemLevel", c.itemLevel());
    j.addProperty("spec", c.spec());
    final JsonArray gear = new JsonArray();
    if (equipment != null && equipment.has("equipped_items")) {
      for (final JsonElement e : equipment.getAsJsonArray("equipped_items")) {
        final JsonObject i = e.getAsJsonObject();
        if (!i.has("item")) continue;
        final JsonObject g = new JsonObject();
        g.addProperty("slot", sub(i, "slot", "type"));
        g.addProperty("id", i.getAsJsonObject("item").get("id").getAsInt());
        g.addProperty("name", i.has("name") && i.get("name").isJsonPrimitive()
            ? i.get("name").getAsString() : null);
        g.addProperty("quality", sub(i, "quality", "type"));
        gear.add(g);
      }
    }
    j.add("gear", gear);
    final JsonArray profs = new JsonArray();
    final List<WowForeverRoster.Prof> ps =
        c.details() == null ? List.of() : c.details().profs();
    for (final WowForeverRoster.Prof p : ps) {
      final JsonObject pj = new JsonObject();
      pj.addProperty("name", p.name());
      pj.addProperty("cur", p.cur());
      pj.addProperty("max", p.max());
      profs.add(pj);
    }
    j.add("profs", profs);
    return j;
  }

  /**
   * {@link #record} guarded for the roster refresh: skips when the equipment or professions call
   * failed (either would log a fake "everything removed" change, then a fake "back" change on the
   * next good refresh), and swallows a RuntimeException from odd API JSON so one character's
   * history can never fail the whole roster update.
   */
  static boolean recordSafely(final String slug, final WowForeverRoster.Char c,
      final JsonObject equipment, final JsonObject profs, final Instant now) {
    if (equipment == null || profs == null) return false;
    try {
      return record(slug, c, equipment, now);
    } catch (final RuntimeException e) {
      logger.warn("WoW Forever history {} skipped: {}", slug, e.toString());
      return false;
    }
  }

  /** Appends a line for {@code slug} if it differs from the last one recorded. True if written. */
  static boolean record(final String slug, final WowForeverRoster.Char c,
      final JsonObject equipment, final Instant now) {
    if (c == null || !c.visible()) return false;
    final String body = GSON.toJson(snapshot(c, equipment));
    final Path file = dir.resolve(slug + ".jsonl");
    final String last = LAST.computeIfAbsent(slug, s -> lastOnDisk(file));
    if (body.equals(last)) return false;
    final JsonObject line = JsonParser.parseString(body).getAsJsonObject();
    line.addProperty("ts", now.toString());
    try {
      Files.createDirectories(dir);
      Files.writeString(file, GSON.toJson(line) + "\n", StandardCharsets.UTF_8,
          StandardOpenOption.CREATE, StandardOpenOption.APPEND);
      LAST.put(slug, body);
      return true;
    } catch (final IOException e) {
      logger.warn("WoW Forever history write {} failed: {}", slug, e.toString());
      return false;
    }
  }

  /** The last recorded snapshot body (timestamp stripped), or "" when there is none. */
  private static String lastOnDisk(final Path file) {
    try {
      if (!Files.exists(file)) return "";
      final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
      for (int i = lines.size() - 1; i >= 0; i--) {
        if (lines.get(i).isBlank()) continue;
        final JsonObject o = JsonParser.parseString(lines.get(i)).getAsJsonObject();
        o.remove("ts");
        return GSON.toJson(o);
      }
    } catch (final IOException | RuntimeException e) {
      logger.info("WoW Forever history unreadable {}: {}", file, e.toString());
    }
    return "";
  }

  static void resetForTest() {
    LAST.clear();
  }

  private static String sub(final JsonObject o, final String k, final String f) {
    if (!o.has(k) || !o.get(k).isJsonObject()) return null;
    final JsonObject s = o.getAsJsonObject(k);
    return s.has(f) && !s.get(f).isJsonNull() ? s.get(f).getAsString() : null;
  }
}
