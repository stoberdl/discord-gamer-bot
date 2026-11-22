package com.projects.wow;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


final class WowRestedTracker {
  private static final Logger logger = LoggerFactory.getLogger(WowRestedTracker.class);
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final Path FILE = Path.of(AppPaths.PROJECT_DIR, "logs", "wow_rested.json");
  private static final double HOUR_MS = 3_600_000d;
  private static JsonObject state;

  private WowRestedTracker() {}

  /** Snapshot at a logout: its time, the rested pool then, and where the xp bar stood. */
  record Snap(long logoutMs, long pool, int level, int cur) {}

  /** Rested rate/cap multiplier for a Well Rested rank (+4% per rank, max 5). */
  static double mult(final int wellRested) {
    return 1 + 0.04 * Math.max(0, Math.min(5, wellRested));
  }

  /** Rested cap in xp for a level: 1.5 bars. */
  static long cap(final int level, final int wellRested) {
    return Math.round(1.5 * mult(wellRested) * next(level));
  }

  static int next(final int level) {
    final int[] t = WowForeverExtras.XP_TO_NEXT;
    return level > 0 && level < t.length ? t[level] : 0;
  }

  /** Total xp gained going from (level a, cur a) to (level b, cur b). */
  static long gained(final int la, final int ca, final int lb, final int cb) {
    if (lb < la || (lb == la && cb <= ca)) return 0;
    if (lb == la) return cb - ca;
    long g = next(la) - ca;
    for (int l = la + 1; l < lb; l++) g += next(l);
    return g + cb;
  }

  
  static Snap advance(final Snap prev, final long logoutMs, final int level, final int cur,
      final int wellRested) {
    if (prev == null || next(level) == 0) return new Snap(logoutMs, 0, level, cur);
    if (logoutMs <= prev.logoutMs()) return prev;
    final double hours = (logoutMs - prev.logoutMs()) / HOUR_MS;
    final long accrued = Math.round(next(prev.level()) * 0.05 * mult(wellRested) * hours / 8);
    final long before = Math.min(cap(prev.level(), wellRested), prev.pool() + accrued);
    final long spent = gained(prev.level(), prev.cur(), level, cur) / 2;
    final long pool = Math.max(0, Math.min(cap(level, wellRested), before - spent));
    return new Snap(logoutMs, pool, level, cur);
  }

  /** Updates the stored snapshot for {@code slug} and returns the rested pool at its logout. */
  static synchronized long poolAtLogout(final String slug, final long logoutMs, final int level,
      final int cur, final int wellRested) {
    if (logoutMs <= 0) return 0;
    load();
    final JsonObject o = state.has(slug) ? state.getAsJsonObject(slug) : null;
    final Snap prev = o == null ? null : new Snap(o.get("logout").getAsLong(),
        o.get("pool").getAsLong(), o.get("level").getAsInt(), o.get("cur").getAsInt());
    final Snap s = advance(prev, logoutMs, level, cur, wellRested);
    if (!s.equals(prev)) {
      final JsonObject j = new JsonObject();
      j.addProperty("logout", s.logoutMs());
      j.addProperty("pool", s.pool());
      j.addProperty("level", s.level());
      j.addProperty("cur", s.cur());
      state.add(slug, j);
      save();
    }
    return s.pool();
  }

  private static void load() {
    if (state != null) return;
    try {
      state = Files.exists(FILE)
          ? JsonParser.parseString(Files.readString(FILE)).getAsJsonObject() : new JsonObject();
    } catch (final IOException | RuntimeException e) {
      logger.warn("WoW rested state unreadable: {}", e.toString());
      state = new JsonObject();
    }
  }

  private static void save() {
    try {
      Files.createDirectories(FILE.getParent());
      Files.writeString(FILE, GSON.toJson(state));
    } catch (final IOException e) {
      logger.warn("WoW rested state save failed: {}", e.toString());
    }
  }
}
