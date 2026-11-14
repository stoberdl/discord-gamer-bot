package com.projects.wow;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Everything beyond the basic roster panel, as one JSON block merged into the character's card
 * JSON: guild, XP, spirit and the full stat panel, talent trees (every node with icon, rank and
 * description), hunter pets (game model render + family), mounts, reputations, quest counts and
 * career statistics. Static game data (talent trees, icons, creatures) never changes inside a game
 * version, so it is cached on disk in {@code ~/.gamer-bot/wow-static-cache.json}.
 */
final class WowForeverExtras {
  private static final Logger logger = LoggerFactory.getLogger(WowForeverExtras.class);
  private static final Path CACHE_FILE =
      Path.of(System.getProperty("user.home"), ".gamer-bot", "wow-static-cache.json");
  private static final Gson GSON = new Gson();
  private static final Map<String, JsonElement> CACHE = new ConcurrentHashMap<>();
  private static volatile boolean cacheLoaded;
  private static volatile boolean cacheDirty;

  /** XP needed to go from level L to L+1 (classic table; the API only gives the current XP). */
  static final int[] XP_TO_NEXT = {0, 400, 900, 1400, 2100, 2800, 3600, 4500, 5400, 6500, 7600,
      8800, 10100, 11400, 12900, 14400, 16000, 17700, 19400, 21300, 23200, 25200, 27300, 29400,
      31700, 34000, 36400, 38900, 41400, 44300, 47400, 50800, 54100, 57500, 61000, 64600, 68300,
      72100, 76000, 80000, 84100, 88300, 92600, 97000, 101500, 106100, 110800, 115600, 120500,
      125500, 130600, 135800, 141100, 146500, 152000, 157600, 163300, 169100, 175000, 180900};

  static final List<String> STANDINGS = List.of("Hated", "Hostile", "Unfriendly", "Neutral",
      "Friendly", "Honored", "Revered", "Exalted");

  /** Career lines: label shown, Blizzard statistic name. Per-character counters only. */
  static final String[][] CAREER = {
      {"Deaths", "Total deaths"}, {"Dungeon deaths", "Total deaths in 5-player dungeons"},
      {"Deaths from falling", "Deaths from falling"},
      {"Deaths to players", "Total deaths from other players"}, {"Kills", "Total kills"},
      {"Killing blows", "Total Killing Blows"}, {"Critters killed", "Critters killed"},
      {"Quests completed", "Quests completed"}, {"Quests abandoned", "Quests abandoned"},
      {"Dungeons entered", "Total 5-player dungeons entered"},
      {"Health potions", "Health potions consumed"}, {"Mana potions", "Mana potions consumed"},
      {"Food eaten", "Food eaten"}, {"Drinks", "Beverages consumed"},
      {"Fish caught", "Fish caught"}, {"Hearthstones", "Number of times hearthed"},
      {"Flight paths", "Flight paths taken"}, {"Need rolls", "Need rolls made on loot"},
      {"Greed rolls", "Greed rolls made on loot"}, {"Times camped", "Times camped"}};

  private static final Pattern TREE_PATH =
      Pattern.compile("/data/wow/talent-tree/\\d+/playable-specialization/\\d+");

  private WowForeverExtras() {}

  /** All extras for one character; parts whose lookup fails are left out. Never throws. */
  static JsonObject build(final String slug, final JsonObject profile, final JsonObject specs,
      final JsonObject stats, final JsonObject profs) {
    final JsonObject x = new JsonObject();
    try {
      basics(x, profile, stats);
      final int classId = nestedId(profile, "character_class");
      if (classId > 0) x.add("talent_trees", talentTrees(classId, picked(specs)));
      if ("Hunter".equals(nestedName(profile, "character_class"))) {
        x.add("pets", pets(profile(slug, "hunter-pets")));
      }
      x.add("mounts", mounts(profile(slug, "collections/mounts")));
      x.add("reps", reps(profile(slug, "reputations")));
      x.add("quests", quests(profile(slug, "quests"), profile(slug, "quests/completed")));
      final JsonObject ach = profile(slug, "achievements/statistics");
      x.add("career", career(ach));
      x.add("bosses", bosses(ach));
      if (profs != null) x.add("professions", professions(profs, WowForeverExtras::staticJson,
          WowForeverExtras::mediaAsset));
      final JsonObject earned = profile(slug, "achievements");
      if (earned != null) {
        x.add("explore", exploration(earned, exploreZones()));
        x.add("milestones", milestones(earned, WowForeverExtras::staticJson,
            WowForeverExtras::mediaAsset));
      }
    } catch (final RuntimeException e) {
      logger.info("WoW Forever extras for {} incomplete: {}", slug, e.toString());
    }
    saveCache();
    return x;
  }

  // ---------- pure parsing (tested) ----------

  static void basics(final JsonObject x, final JsonObject p, final JsonObject st) {
    final JsonObject guild = obj(p, "guild");
    if (guild != null) x.addProperty("guild", str(guild, "name"));
    final int level = num(p, "level");
    final JsonObject xp = new JsonObject();
    xp.addProperty("cur", num(p, "experience"));
    xp.addProperty("next", level > 0 && level < XP_TO_NEXT.length ? XP_TO_NEXT[level] : 0);
    x.add("xp", xp);
    if (st == null) return;
    x.addProperty("spi", effective(st, "spirit"));
    final JsonObject s = new JsonObject();
    for (final String k : new String[] {"melee_crit", "ranged_crit", "spell_crit", "dodge", "parry",
        "block"}) {
      s.addProperty(k, value(st, k));
    }
    s.addProperty("defense", value(st, "defense"));
    s.addProperty("spell_power", value(st, "spell_power"));
    s.addProperty("mana_regen", value(st, "mana_regen"));
    s.addProperty("mana_regen_combat", value(st, "mana_regen_combat"));
    for (final String hand : new String[] {"main_hand", "off_hand"}) {
      final JsonObject w = new JsonObject();
      w.addProperty("min", value(st, hand + "_damage_min"));
      w.addProperty("max", value(st, hand + "_damage_max"));
      w.addProperty("speed", value(st, hand + "_speed"));
      w.addProperty("dps", value(st, hand + "_dps"));
      s.add(hand.equals("main_hand") ? "mh" : "oh", w);
    }
    final JsonObject res = new JsonObject();
    for (final String k : new String[] {"arcane", "fire", "frost", "nature", "shadow"}) {
      final Double v = value(st, k + "_resistance");
      res.addProperty(k, v == null ? 0 : v.intValue());
    }
    s.add("resist", res);
    x.add("stats2", s);
  }

  /** Spec id -> (talent id -> rank) for the active talent group. */
  static Map<Integer, Map<Integer, Integer>> picked(final JsonObject specs) {
    final Map<Integer, Map<Integer, Integer>> out = new HashMap<>();
    if (specs == null || !specs.has("specialization_groups")) return out;
    for (final JsonElement ge : specs.getAsJsonArray("specialization_groups")) {
      final JsonObject g = ge.getAsJsonObject();
      if (g.has("is_active") && !g.get("is_active").getAsBoolean()) continue;
      for (final JsonElement se : arr(g, "specializations")) {
        final JsonObject s = se.getAsJsonObject();
        final Map<Integer, Integer> ranks = new HashMap<>();
        for (final JsonElement te : arr(s, "talents")) {
          final JsonObject t = te.getAsJsonObject();
          ranks.put(nestedId(t, "talent"), t.has("talent_rank") ? t.get("talent_rank").getAsInt() : 1);
        }
        out.put(nestedId(s, "specialization"), ranks);
      }
    }
    return out;
  }

  /** One tree from the static spec talent tree JSON plus the character's ranks. */
  static JsonObject tree(final int specId, final String name, final String icon,
      final JsonObject treeJson, final Map<Integer, Integer> ranks,
      final java.util.function.IntFunction<String> spellIcon) {
    final JsonObject t = new JsonObject();
    t.addProperty("id", specId);
    t.addProperty("name", name);
    t.addProperty("icon", icon);
    final JsonArray nodes = new JsonArray();
    int spent = 0;
    for (final JsonElement ne : arr(treeJson, "spec_talent_nodes")) {
      final JsonObject n = ne.getAsJsonObject();
      final JsonArray rk = arr(n, "ranks");
      if (rk.isEmpty()) continue;
      final JsonObject tip = rk.get(0).getAsJsonObject().getAsJsonObject("tooltip");
      final int talentId = nestedId(tip, "talent");
      final JsonObject spell = tip.getAsJsonObject("spell_tooltip");
      final int rank = Math.min(rk.size(), ranks.getOrDefault(talentId, 0));
      spent += rank;
      final List<String> descs = new ArrayList<>();
      for (final JsonElement r : rk) {
        descs.add(str(r.getAsJsonObject().getAsJsonObject("tooltip").getAsJsonObject("spell_tooltip"),
            "description"));
      }
      final JsonObject o = new JsonObject();
      o.addProperty("id", num(n, "id"));
      o.addProperty("row", num(n, "display_row"));
      o.addProperty("col", num(n, "display_col"));
      o.addProperty("name", nestedName(tip, "talent"));
      o.addProperty("max", rk.size());
      o.addProperty("rank", rank);
      o.addProperty("icon", spellIcon.apply(nestedId(spell, "spell")));
      o.addProperty("desc", descs.get(Math.max(0, rank - 1)));
      o.addProperty("next", rank > 0 && rank < descs.size() ? descs.get(rank) : null);
      o.addProperty("cast", str(spell, "cast_time"));
      final JsonArray locked = new JsonArray();
      for (final JsonElement l : arr(n, "locked_by")) locked.add(l.getAsInt());
      o.add("locked_by", locked);
      nodes.add(o);
    }
    t.addProperty("spent", spent);
    t.add("nodes", nodes);
    return t;
  }

  static JsonArray pets(final JsonObject hp) {
    final JsonArray out = new JsonArray();
    for (final JsonElement e : arr(hp, "hunter_pets")) {
      final JsonObject p = e.getAsJsonObject();
      final JsonObject o = new JsonObject();
      o.addProperty("name", str(p, "name"));
      o.addProperty("level", num(p, "level"));
      o.addProperty("species", nestedName(p, "creature"));
      o.addProperty("active", p.has("is_active") && p.get("is_active").getAsBoolean());
      final int display = nestedId(p, "creature_display");
      if (display > 0) o.addProperty("icon", mediaAsset("/data/wow/media/creature-display/" + display, "zoom"));
      final int creature = nestedId(p, "creature");
      if (creature > 0) {
        final JsonObject cj = staticJson("/data/wow/creature/" + creature);
        if (cj != null && cj.has("family")) {
          o.addProperty("family", nestedName(cj, "family"));
          o.addProperty("family_icon",
              mediaAsset("/data/wow/media/creature-family/" + nestedId(cj, "family"), "icon"));
        }
      }
      out.add(o);
    }
    return out;
  }

  static JsonArray mounts(final JsonObject m) {
    final JsonArray out = new JsonArray();
    for (final JsonElement e : arr(m, "mounts")) {
      final JsonObject mo = e.getAsJsonObject();
      final JsonObject o = new JsonObject();
      o.addProperty("name", nestedName(mo, "mount"));
      final JsonObject md = staticJson("/data/wow/mount/" + nestedId(mo, "mount"));
      final JsonArray disp = arr(md, "creature_displays");
      if (!disp.isEmpty()) {
        o.addProperty("icon", mediaAsset("/data/wow/media/creature-display/"
            + num(disp.get(0).getAsJsonObject(), "id"), "zoom"));
      }
      out.add(o);
    }
    return out;
  }

  /** Reputations, best standing first. */
  static JsonArray reps(final JsonObject r) {
    final List<JsonObject> list = new ArrayList<>();
    for (final JsonElement e : arr(r, "reputations")) {
      final JsonObject x = e.getAsJsonObject();
      final JsonObject st = obj(x, "standing");
      if (st == null) continue;
      final JsonObject o = new JsonObject();
      o.addProperty("name", nestedName(x, "faction"));
      o.addProperty("standing", str(st, "name"));
      o.addProperty("value", num(st, "value"));
      o.addProperty("max", num(st, "max"));
      list.add(o);
    }
    list.sort(Comparator.comparingInt((JsonObject o) -> -STANDINGS.indexOf(str(o, "standing")))
        .thenComparingInt(o -> -num(o, "value")));
    final JsonArray out = new JsonArray();
    list.forEach(out::add);
    return out;
  }

  static JsonObject quests(final JsonObject inLog, final JsonObject done) {
    final JsonObject q = new JsonObject();
    q.addProperty("in_progress", arr(inLog, "in_progress").size());
    q.addProperty("completed", arr(done, "quests").size());
    return q;
  }

  static JsonArray career(final JsonObject ach) {
    final Map<String, Double> all = new HashMap<>();
    walk(arr(ach, "categories"), all, null);
    final JsonArray out = new JsonArray();
    for (final String[] c : CAREER) {
      final Double v = all.get(c[1]);
      if (v == null || v <= 0) continue;
      final JsonObject o = new JsonObject();
      o.addProperty("label", c[0]);
      o.addProperty("n", v.longValue());
      out.add(o);
    }
    return out;
  }

  /** Profession tier from the trained skill cap (75/150/225/300). */
  static String tier(final int max) {
    if (max <= 75) return "Apprentice";
    if (max <= 150) return "Journeyman";
    if (max <= 225) return "Expert";
    return "Artisan";
  }

  /**
   * Every profession with skill, cap, tier and known recipes (icon, what it makes and its quality,
   * reagents). The gathering skill itself ("Herbalism" under Herbalism) is not a recipe.
   */
  static JsonArray professions(final JsonObject pj,
      final java.util.function.Function<String, JsonObject> stat,
      final java.util.function.BiFunction<String, String, String> media) {
    final JsonArray out = new JsonArray();
    for (final String kind : new String[] {"primaries", "secondaries"}) {
      for (final JsonElement e : arr(pj, kind)) {
        final JsonObject p = e.getAsJsonObject();
        final JsonArray tiers = arr(p, "tiers");
        if (tiers.isEmpty()) continue;
        final JsonObject t = tiers.get(0).getAsJsonObject();
        final String name = nestedName(p, "profession");
        final int max = num(t, "max_skill_points");
        final JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("kind", "primaries".equals(kind) ? "primary" : "secondary");
        o.addProperty("skill", num(t, "skill_points"));
        o.addProperty("max", max);
        o.addProperty("tier", tier(max));
        final String icon = media.apply("/data/wow/media/profession/" + nestedId(p, "profession"), "icon");
        if (icon != null) o.addProperty("icon", icon);
        final JsonArray recs = new JsonArray();
        for (final JsonElement re : arr(t, "known_recipes")) {
          final JsonObject r = re.getAsJsonObject();
          final String rn = str(r, "name");
          final int id = num(r, "id");
          if (rn == null || rn.equals(name)) continue;
          final JsonObject rj = new JsonObject();
          rj.addProperty("name", rn);
          final String ri = media.apply("/data/wow/media/recipe/" + id, "icon");
          if (ri != null) rj.addProperty("icon", ri);
          final JsonObject rd = stat.apply("/data/wow/recipe/" + id);
          final JsonObject ci = obj(rd, "crafted_item");
          if (ci != null) {
            rj.addProperty("item", str(ci, "name"));
            final int iid = num(ci, "id");
            final String q = iid > 0 ? str(obj(stat.apply("/data/wow/item/" + iid), "quality"), "type") : null;
            if (q != null) rj.addProperty("quality", q);
          }
          final JsonObject cq = obj(rd, "crafted_quantity");
          if (cq != null && cq.has("value")) rj.addProperty("qty", cq.get("value").getAsDouble());
          final JsonArray rg = new JsonArray();
          for (final JsonElement ge : arr(rd, "reagents")) {
            final JsonObject g = ge.getAsJsonObject();
            final JsonObject gj = new JsonObject();
            gj.addProperty("name", nestedName(g, "reagent"));
            gj.addProperty("n", num(g, "quantity"));
            rg.add(gj);
          }
          rj.add("reagents", rg);
          recs.add(rj);
        }
        o.add("recipes", recs);
        out.add(o);
      }
    }
    return out;
  }

  /** Continent achievement categories whose "Explore <zone>" achievements make the map. */
  static final List<String> CONTINENTS = List.of("Kalimdor", "Eastern Kingdoms");

  /** Every "Explore <zone>" achievement (static JSON) with its continent, from the static data. */
  private static List<Map.Entry<String, JsonObject>> exploreZones() {
    final List<Map.Entry<String, JsonObject>> out = new ArrayList<>();
    for (final JsonElement ce : arr(staticJson("/data/wow/achievement-category/index"), "categories")) {
      final JsonObject c = ce.getAsJsonObject();
      if (CONTINENTS.contains(str(c, "name"))) exploreCat(num(c, "id"), str(c, "name"), out, 0);
    }
    return out;
  }

  private static void exploreCat(final int id, final String cont,
      final List<Map.Entry<String, JsonObject>> out, final int depth) {
    final JsonObject cat = staticJson("/data/wow/achievement-category/" + id);
    for (final JsonElement ae : arr(cat, "achievements")) {
      final JsonObject st = staticJson("/data/wow/achievement/" + num(ae.getAsJsonObject(), "id"));
      final String n = str(st, "name");
      if (n != null && n.startsWith("Explore ")) out.add(Map.entry(cont, st));
    }
    if (depth < 3) {
      for (final JsonElement se : arr(cat, "subcategories")) {
        exploreCat(num(se.getAsJsonObject(), "id"), cont, out, depth + 1);
      }
    }
  }

  /** The character's earned/in-progress achievements by achievement id. */
  private static Map<Integer, JsonObject> earnedById(final JsonObject earned) {
    final Map<Integer, JsonObject> m = new HashMap<>();
    for (final JsonElement e : arr(earned, "achievements")) {
      m.put(num(e.getAsJsonObject(), "id"), e.getAsJsonObject());
    }
    return m;
  }

  /** Criteria id -> the character's progress on it. */
  private static Map<Integer, JsonObject> progress(final JsonObject a) {
    final Map<Integer, JsonObject> m = new HashMap<>();
    for (final JsonElement e : arr(obj(a, "criteria"), "child_criteria")) {
      m.put(num(e.getAsJsonObject(), "id"), e.getAsJsonObject());
    }
    return m;
  }

  /** Zones with every area (sub-criterion) and whether this character has discovered it. */
  static JsonArray exploration(final JsonObject earned, final List<Map.Entry<String, JsonObject>> zones) {
    final Map<Integer, JsonObject> got = earnedById(earned);
    final JsonArray out = new JsonArray();
    for (final Map.Entry<String, JsonObject> z : zones) {
      final JsonObject st = z.getValue();
      final JsonObject mine = got.get(num(st, "id"));
      final Map<Integer, JsonObject> have = progress(mine);
      final JsonObject o = new JsonObject();
      o.addProperty("zone", str(st, "name").substring("Explore ".length()));
      o.addProperty("cont", z.getKey());
      o.addProperty("done", mine != null && mine.has("completed_timestamp"));
      final JsonArray subs = new JsonArray();
      for (final JsonElement ce : arr(obj(st, "criteria"), "child_criteria")) {
        final JsonObject c = ce.getAsJsonObject();
        final JsonObject a = new JsonObject();
        a.addProperty("name", str(c, "description"));
        final JsonObject h = have.get(num(c, "id"));
        a.addProperty("done", h != null && h.has("is_completed") && h.get("is_completed").getAsBoolean());
        subs.add(a);
      }
      o.add("subs", subs);
      out.add(o);
    }
    return out;
  }

  /**
   * Other achievements the character has started or earned (dungeon Spelunker lists, profession
   * ranks, class level), each criterion matched to its progress by criteria id.
   */
  static JsonArray milestones(final JsonObject earned,
      final java.util.function.Function<String, JsonObject> stat,
      final java.util.function.BiFunction<String, String, String> media) {
    final JsonArray out = new JsonArray();
    for (final JsonElement e : arr(earned, "achievements")) {
      final JsonObject mine = e.getAsJsonObject();
      final String name = nestedName(mine, "achievement");
      if (name == null || name.startsWith("Explore ")) continue;
      final JsonObject st = stat.apply("/data/wow/achievement/" + num(mine, "id"));
      final JsonObject o = new JsonObject();
      o.addProperty("name", name);
      o.addProperty("done", mine.has("completed_timestamp"));
      o.addProperty("cat", nestedName(st, "category"));
      o.addProperty("desc", str(st, "description"));
      final int mid = nestedId(st, "media");
      final String icon = mid > 0 ? media.apply("/data/wow/media/achievement/" + mid, "icon") : null;
      if (icon != null) o.addProperty("icon", icon);
      final Map<Integer, JsonObject> have = progress(mine);
      final JsonArray crit = new JsonArray();
      for (final JsonElement ce : arr(obj(st, "criteria"), "child_criteria")) {
        final JsonObject c = ce.getAsJsonObject();
        final JsonObject h = have.get(num(c, "id"));
        final JsonObject k = new JsonObject();
        k.addProperty("d", str(c, "description"));
        k.addProperty("need", num(c, "amount"));
        k.addProperty("have", num(h, "amount"));
        k.addProperty("ok", h != null && h.has("is_completed") && h.get("is_completed").getAsBoolean());
        crit.add(k);
      }
      o.add("crit", crit);
      out.add(o);
    }
    return out;
  }

  /** Dungeon bosses killed: "Edwin VanCleef (Deadmines)" with the count. */
  static JsonArray bosses(final JsonObject ach) {
    final List<JsonObject> list = new ArrayList<>();
    walk(arr(ach, "categories"), new HashMap<>(), list);
    final JsonArray out = new JsonArray();
    list.forEach(out::add);
    return out;
  }

  private static void walk(final JsonArray cats, final Map<String, Double> all,
      final List<JsonObject> bosses) {
    for (final JsonElement ce : cats) {
      final JsonObject c = ce.getAsJsonObject();
      final boolean bossCat = "Boss Kills".equals(str(c, "name"));
      for (final JsonElement se : arr(c, "statistics")) {
        final JsonObject s = se.getAsJsonObject();
        final double q = s.has("quantity") ? s.get("quantity").getAsDouble() : 0;
        all.put(str(s, "name"), q);
        if (bossCat && bosses != null && q > 0) {
          final JsonObject b = new JsonObject();
          b.addProperty("name", str(s, "name").replaceAll("\\s+[kK]ills\\s+\\(", " ("));
          b.addProperty("n", (long) q);
          bosses.add(b);
        }
      }
      walk(arr(c, "sub_categories"), all, bosses);
    }
  }

  // ---------- lookups ----------

  private static JsonArray talentTrees(final int classId, final Map<Integer, Map<Integer, Integer>> ranks) {
    final JsonArray out = new JsonArray();
    final JsonObject cls = staticJson("/data/wow/playable-class/" + classId);
    for (final JsonElement se : arr(cls, "specializations")) {
      final JsonObject sp = se.getAsJsonObject();
      final int id = num(sp, "id");
      final JsonObject spec = staticJson("/data/wow/playable-specialization/" + id);
      final JsonObject treeRef = obj(spec, "spec_talent_tree");
      final String href = treeRef == null ? "" : str(obj(treeRef, "key"), "href");
      final Matcher m = TREE_PATH.matcher(href == null ? "" : href);
      final JsonObject tree = m.find() ? staticJson(m.group()) : null;
      out.add(tree(id, str(sp, "name"),
          mediaAsset("/data/wow/media/playable-specialization/" + id, "icon"),
          tree == null ? new JsonObject() : tree, ranks.getOrDefault(id, Map.of()),
          spell -> mediaAsset("/data/wow/media/spell/" + spell, "icon")));
    }
    return out;
  }

  private static JsonObject profile(final String slug, final String what) {
    try {
      return WowForeverApi.characterSub(slug, what).orElse(null);
    } catch (final IOException e) {
      logger.info("WoW Forever {} for {} failed: {}", what, slug, e.getMessage());
      return null;
    }
  }

  /** Static game data, from the disk cache or the API (404s are cached as empty). */
  static JsonObject staticJson(final String path) {
    loadCache();
    final JsonElement hit = CACHE.get(path);
    if (hit != null) return hit.isJsonObject() ? hit.getAsJsonObject() : null;
    try {
      final Optional<JsonObject> j = WowForeverApi.staticData(path);
      CACHE.put(path, j.isPresent() ? j.get() : com.google.gson.JsonNull.INSTANCE);
      cacheDirty = true;
      return j.orElse(null);
    } catch (final IOException e) {
      logger.info("WoW Forever static {} failed: {}", path, e.getMessage());
      return null;
    }
  }

  private static String mediaAsset(final String path, final String key) {
    for (final JsonElement e : arr(staticJson(path), "assets")) {
      final JsonObject a = e.getAsJsonObject();
      if (key.equals(str(a, "key"))) return str(a, "value");
    }
    return null;
  }

  private static synchronized void loadCache() {
    if (cacheLoaded) return;
    cacheLoaded = true;
    try {
      if (!Files.exists(CACHE_FILE)) return;
      JsonParser.parseString(Files.readString(CACHE_FILE)).getAsJsonObject().entrySet()
          .forEach(e -> CACHE.put(e.getKey(), e.getValue()));
    } catch (final IOException | RuntimeException e) {
      logger.info("WoW Forever static cache unreadable ({}), starting fresh", e.toString());
    }
  }

  private static synchronized void saveCache() {
    if (!cacheDirty) return;
    try {
      final JsonObject j = new JsonObject();
      CACHE.forEach(j::add);
      Files.createDirectories(CACHE_FILE.getParent());
      Files.writeString(CACHE_FILE, GSON.toJson(j));
      cacheDirty = false;
    } catch (final IOException e) {
      logger.info("WoW Forever static cache not saved: {}", e.getMessage());
    }
  }

  // ---------- json helpers ----------

  private static JsonArray arr(final JsonObject o, final String k) {
    return o != null && o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
  }

  private static JsonObject obj(final JsonObject o, final String k) {
    return o != null && o.has(k) && o.get(k).isJsonObject() ? o.getAsJsonObject(k) : null;
  }

  private static String str(final JsonObject o, final String k) {
    return o != null && o.has(k) && !o.get(k).isJsonNull() && o.get(k).isJsonPrimitive()
        ? o.get(k).getAsString() : null;
  }

  private static int num(final JsonObject o, final String k) {
    return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsInt() : 0;
  }

  private static String nestedName(final JsonObject o, final String k) {
    return str(obj(o, k), "name");
  }

  private static int nestedId(final JsonObject o, final String k) {
    return num(obj(o, k), "id");
  }

  /** A stat that is a number, or an object with "value" or "effective". */
  private static Double value(final JsonObject st, final String k) {
    if (st == null || !st.has(k) || st.get(k).isJsonNull()) return null;
    final JsonElement e = st.get(k);
    if (e.isJsonPrimitive()) return e.getAsDouble();
    final JsonObject o = e.getAsJsonObject();
    if (o.has("value")) return o.get("value").getAsDouble();
    if (o.has("effective")) return o.get("effective").getAsDouble();
    return null;
  }

  private static Integer effective(final JsonObject st, final String k) {
    final Double v = value(st, k);
    return v == null ? null : v.intValue();
  }
}
