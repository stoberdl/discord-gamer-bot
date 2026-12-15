package com.projects.wow;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Carries each character's estimated rested pool from one logout to the next, so the roster's
 * rested estimate is not reset to zero every login.
 *
 *
 *
 */
final class WowRestedTracker {
  private static final Logger logger = LoggerFactory.getLogger(WowRestedTracker.class);
  private static final Gson GSON = new GsonBuilder().create();
  private static final Path FILE = Path.of(AppPaths.PROJECT_DIR, "logs", "wow_rested.json");
  private static final double HOUR_MS = 3_600_000d;
  private static JsonObject state;

  private WowRestedTracker() {}

  /** Where the game stands for a character: completed quests come from the API. */
  interface Source {
    /** Completed quest ids, or null if the call failed. */
    Set<Integer> completedQuests(String slug);

    /** Experience reward of one quest, or -1 if unknown. */
    int questXp(int questId);
  }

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

  /**
   * The snapshot for a new logout, given the previous one ({@code null} = first sighting) and the
   * quest xp earned in between.
   */
  static Snap advance(final Snap prev, final long logoutMs, final int level, final int cur,
      final long questXp, final int wellRested) {
    // A profile with no level (0) is a bad read, not a reset: keep what we had.
    if (level <= 0) return prev != null ? prev : new Snap(logoutMs, 0, level, cur);
    if (prev == null || next(level) == 0) return new Snap(logoutMs, 0, level, cur);
    if (logoutMs <= prev.logoutMs()) return prev;
    final double hours = (logoutMs - prev.logoutMs()) / HOUR_MS;
    final long accrued = Math.round(next(prev.level()) * 0.05 * mult(wellRested) * hours / 8);
    final long before = Math.min(cap(prev.level(), wellRested), prev.pool() + accrued);
    final long killXp = Math.max(0, gained(prev.level(), prev.cur(), level, cur) - questXp);
    final long pool = Math.max(0, Math.min(cap(level, wellRested), before - killXp));
    return new Snap(logoutMs, pool, level, cur);
  }

  /** Sum of known quest xp for quests in {@code now} but not in {@code before}. */
  static long questXp(final Set<Integer> before, final Set<Integer> now, final Source src) {
    if (before == null || now == null) return 0;
    long sum = 0;
    for (final int id : now) {
      if (before.contains(id)) continue;
      final Integer cached = cachedQuestXp(id);
      final int xp = cached != null ? cached : src.questXp(id);
      if (cached == null && xp >= 0) cacheQuestXp(id, xp);
      sum += Math.max(0, xp);
    }
    return sum;
  }

  /** Updates the stored snapshot for {@code slug} and returns the rested pool at its logout. */
  static synchronized long poolAtLogout(final String slug, final long logoutMs, final int level,
      final int cur, final int wellRested, final Source src) {
    if (logoutMs <= 0) return 0;
    load();
    final JsonObject o = chars().has(slug) ? chars().getAsJsonObject(slug) : null;
    final Snap prev = o == null ? null : new Snap(o.get("logout").getAsLong(),
        o.get("pool").getAsLong(), o.get("level").getAsInt(), o.get("cur").getAsInt());
    if (prev != null && (logoutMs <= prev.logoutMs() || level <= 0)) return prev.pool();
    // Quests are fetched only when there is a new logout to account for.
    final Set<Integer> quests = src.completedQuests(slug);
    final Set<Integer> before = o == null ? null : ids(o.get("quests"));
    final long qxp = questXp(before, quests, src);
    final Snap s = advance(prev, logoutMs, level, cur, qxp, wellRested);
    final JsonObject j = new JsonObject();
    j.addProperty("logout", s.logoutMs());
    j.addProperty("pool", s.pool());
    j.addProperty("level", s.level());
    j.addProperty("cur", s.cur());
    // A failed quest call keeps the old list, so the next diff still covers this session.
    final Set<Integer> keep = quests != null ? quests : before;
    if (keep != null) {
      final JsonArray a = new JsonArray();
      new TreeSet<>(keep).forEach(a::add);
      j.add("quests", a);
    }
    j.add("log", appendLog(o, s, qxp));
    chars().add(slug, j);
    save();
    return s.pool();
  }

  static final int LOG_KEEP = 60;

  /** The character's per-logout log with this logout appended, oldest dropped past LOG_KEEP. */
  static JsonArray appendLog(final JsonObject o, final Snap s, final long questXp) {
    final JsonArray old = o != null && o.has("log") && o.get("log").isJsonArray()
        ? o.getAsJsonArray("log") : new JsonArray();
    final JsonArray out = new JsonArray();
    for (int i = Math.max(0, old.size() + 1 - LOG_KEEP); i < old.size(); i++) out.add(old.get(i));
    final JsonObject e = new JsonObject();
    e.addProperty("logout", s.logoutMs());
    e.addProperty("level", s.level());
    e.addProperty("cur", s.cur());
    e.addProperty("quest_xp", questXp);
    e.addProperty("pool", s.pool());
    out.add(e);
    return out;
  }

  private static Set<Integer> ids(final JsonElement e) {
    if (e == null || !e.isJsonArray()) return null;
    final Set<Integer> out = new TreeSet<>();
    e.getAsJsonArray().forEach(x -> out.add(x.getAsInt()));
    return out;
  }

  private static JsonObject section(final String k) {
    if (!state.has(k)) state.add(k, new JsonObject());
    return state.getAsJsonObject(k);
  }

  private static JsonObject chars() {
    return section("chars");
  }

  private static Integer cachedQuestXp(final int id) {
    if (state == null) return null;
    final JsonObject q = section("quest_xp");
    return q.has(String.valueOf(id)) ? q.get(String.valueOf(id)).getAsInt() : null;
  }

  private static void cacheQuestXp(final int id, final int xp) {
    if (state != null) section("quest_xp").addProperty(String.valueOf(id), xp);
  }

  private static void load() {
    if (state != null) return;
    state = readState(FILE);
    migrate(state);
  }

  
  static JsonObject readState(final Path file) {
    try {
      return Files.exists(file)
          ? JsonParser.parseString(Files.readString(file)).getAsJsonObject() : new JsonObject();
    } catch (final IOException | RuntimeException e) {
      final Path aside = file.resolveSibling(file.getFileName() + ".unreadable");
      try {
        Files.copy(file, aside, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        logger.warn("WoW rested state unreadable, kept a copy at {}: {}", aside, e.toString());
      } catch (final IOException | RuntimeException copyFail) {
        logger.warn("WoW rested state unreadable and not copied: {}", e.toString());
      }
      return new JsonObject();
    }
  }

  /** The first version kept characters at the top level with no quest lists: move them. */
  static void migrate(final JsonObject s) {
    if (s.has("chars")) return;
    final JsonObject chars = new JsonObject();
    for (final String k : new java.util.ArrayList<>(s.keySet())) {
      if (s.get(k).isJsonObject() && s.getAsJsonObject(k).has("logout")) {
        chars.add(k, s.remove(k));
      }
    }
    s.add("chars", chars);
  }

  /** For tests: an empty in-memory state that is never written. */
  static synchronized void resetForTest() {
    state = new JsonObject();
    testMode = true;
  }

  private static boolean testMode;

  private static void save() {
    if (testMode) return;
    try {
      Files.createDirectories(FILE.getParent());
      // Write then move, so a crash mid-write never leaves a torn file that resets everyone.
      final Path tmp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
      Files.writeString(tmp, GSON.toJson(state));
      Files.move(tmp, FILE, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
          java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    } catch (final IOException e) {
      logger.warn("WoW rested state save failed: {}", e.toString());
    }
  }

  /** The live API source. */
  static final Source API = new Source() {
    @Override
    public Set<Integer> completedQuests(final String slug) {
      try {
        final var r = WowForeverApi.characterSub(slug, "quests/completed");
        if (r.isEmpty() || !r.get().has("quests")) return null;
        final Set<Integer> out = new TreeSet<>();
        r.get().getAsJsonArray("quests").forEach(q -> out.add(q.getAsJsonObject().get("id").getAsInt()));
        return out;
      } catch (final IOException | RuntimeException e) {
        logger.info("WoW rested: completed quests for {} failed: {}", slug, e.toString());
        return null;
      }
    }

    @Override
    public int questXp(final int questId) {
      try {
        final var r = WowForeverApi.staticData("/data/wow/quest/" + questId);
        if (r.isEmpty()) return -1;        final JsonObject q = r.get();
        return q.has("rewards") && q.getAsJsonObject("rewards").has("experience")
            ? q.getAsJsonObject("rewards").get("experience").getAsInt() : 0;
      } catch (final IOException | RuntimeException e) {
        return -1;
      }
    }
  };
}
