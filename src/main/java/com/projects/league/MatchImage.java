package com.projects.league;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The post-match card as one animated GIF image: header per tracked player, @14 stat tiles,
 * Claude's coaching sections, the game story, a 10-player scoreboard and a Summoner's Rift death
 * map. Only the impact scores move; they glow in the same tier colours as the ai_N emojis
 * ({@code scripts/gen_ai_score_emojis.py}).
 *
 * <p>Java builds a plain JSON spec ({@link #spec}) and {@code scripts/render_match_card.py}
 * paints it with Pillow. {@link #render} returns null on any failure so the tracker can fall back
 * to the embed card, then to plain text: a broken renderer never loses a post.
 *
 *
 *
 */
public final class MatchImage {
  private static final Logger logger = LoggerFactory.getLogger(MatchImage.class);

  static final String SCRIPT = "scripts/render_match_card.py";
  static final long TIMEOUT_S = 240;
  /** Minute the lane tiles are read at; matches the "@14" numbers Claude's strip uses. */
  static final int TILE_MINUTE = 14;

  private static final Pattern TIME = Pattern.compile("\\b(\\d{1,2}):(\\d{2})\\b");
  private static final Pattern CUSTOM_EMOJI = Pattern.compile("<a?:\\w+:\\d+>");
  private static final Pattern GAME_ITEM = Pattern.compile("^[-*•]\\s*([^:]{1,24}):\\s*(.+)$");

  private MatchImage() {}

  /**
   * Renders the card GIF, or null if anything fails (bad analysis, missing python/Pillow,
   * timeout, empty output). Never throws.
   */
  public static byte[] render(final String matchDataJson, final String timelineJson,
      final String analysis, final Map<String, MatchCard.Tracked> trackedByPuuid,
      final String lobbyAvg) {
    try {
      final JsonObject spec = spec(matchDataJson, timelineJson, analysis, trackedByPuuid,
          lobbyAvg);
      if (spec == null) {
        return null;
      }
      return runScript(spec, false);
    } catch (final Exception e) {
      logger.warn("[LEAGUE] image card failed, falling back to embeds: {}", e.toString());
      return null;
    }
  }

  /** Runs the python renderer on {@code spec}; offline skips all asset downloads (tests). */
  static byte[] runScript(final JsonObject spec, final boolean offline) throws Exception {
    final File script = new File(AppPaths.PROJECT_DIR, SCRIPT);
    final File in = File.createTempFile("league_card_", ".json");
    final File out = File.createTempFile("league_card_", ".gif");
    final File log = File.createTempFile("league_card_", ".log");
    try {
      Files.writeString(in.toPath(), spec.toString(), StandardCharsets.UTF_8);
      final List<String> cmd = new ArrayList<>(List.of("python3", script.getAbsolutePath(),
          in.getAbsolutePath(), out.getAbsolutePath(),
          new File(System.getProperty("java.io.tmpdir"), "gamer-bot-ddragon").getAbsolutePath()));
      if (offline) {
        cmd.add("--offline");
      }
      final ProcessBuilder pb = new ProcessBuilder(cmd);
      pb.redirectErrorStream(true);
      pb.redirectOutput(log); // to a file so a chatty child can never block us
      final Process p = pb.start();
      if (!p.waitFor(TIMEOUT_S, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        throw new IllegalStateException("renderer timed out after " + TIMEOUT_S + "s");
      }
      if (p.exitValue() != 0) {
        throw new IllegalStateException("renderer exit " + p.exitValue() + ": "
            + Files.readString(log.toPath()).strip());
      }
      final byte[] gif = Files.readAllBytes(out.toPath());
      if (gif.length < 100) {
        throw new IllegalStateException("renderer wrote " + gif.length + " bytes");
      }
      return gif;
    } finally {
      in.delete();
      out.delete();
      log.delete();
    }
  }

  // ── spec ──────────────────────────────────────────────────────────────────

  private static final java.time.format.DateTimeFormatter WHEN_FMT =
      java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a z", Locale.US)
          .withZone(java.time.ZoneId.of("America/New_York"));

  /** The JSON the renderer paints. Null when the analysis has no tagged player block. */
  public static JsonObject spec(final String matchDataJson, final String timelineJson,
      final String analysis, final Map<String, MatchCard.Tracked> trackedByPuuid,
      final String lobbyAvg) {
    final MatchCard.Parsed parsed = MatchCard.parse(analysis);
    if (parsed.players().isEmpty()) {
      return null;
    }
    final JsonObject info = JsonParser.parseString(matchDataJson)
        .getAsJsonObject().getAsJsonObject("info");
    final Map<Integer, JsonObject> byId = MatchDigest.participantsById(matchDataJson);
    final JsonArray frames = timelineJson == null ? null
        : MatchDigest.timelineFrames(timelineJson);

    final Map<Integer, Integer> scores = new HashMap<>();
    for (final ImpactScore.PlayerScore s : ImpactScore.adjusted(
        ImpactScore.scoreAll(matchDataJson, timelineJson), parsed.adjust())) {
      for (final JsonObject p : byId.values()) {
        if (MatchCard.str(p, "riotIdGameName").equals(s.name())
            && MatchCard.str(p, "championName").equals(s.champion())) {
          scores.put(MatchCard.intOf(p, "participantId"), s.score());
        }
      }
    }

    final List<JsonObject> tracked = new ArrayList<>();
    for (final JsonObject p : byId.values()) {
      if (trackedByPuuid.containsKey(MatchCard.str(p, "puuid"))) {
        tracked.add(p);
      }
    }

    final int dur = MatchCard.intOf(info, "gameDuration");
    final JsonObject spec = new JsonObject();
    spec.addProperty("version", MatchCard.str(info, "gameVersion"));
    spec.addProperty("queue", LeagueMatchTracker.queueName(MatchCard.intOf(info, "queueId"),
        MatchCard.str(info, "gameMode")));
    spec.addProperty("length", dur / 60 + ":" + String.format("%02d", dur % 60));
    final long start = info.has("gameStartTimestamp")
        ? info.get("gameStartTimestamp").getAsLong()
        : info.has("gameCreation") ? info.get("gameCreation").getAsLong() : 0L;
    if (start > 0) {
      spec.addProperty("when", WHEN_FMT.format(java.time.Instant.ofEpochMilli(start)));
    }
    spec.addProperty("map", MatchCard.intOf(info, "mapId") == 0 ? 11
        : MatchCard.intOf(info, "mapId"));
    if (lobbyAvg != null) {
      spec.addProperty("lobbyAvg", lobbyAvg);
    }

    // death list first: player sections number their badges from it
    final Map<Integer, List<long[]>> deathsOf = new LinkedHashMap<>(); // pid -> [ms, x, y]
    final JsonArray deaths = new JsonArray();
    if (frames != null) {
      for (final JsonElement fe : frames) {
        final JsonArray events = fe.getAsJsonObject().getAsJsonArray("events");
        if (events == null) {
          continue;
        }
        for (final JsonElement ee : events) {
          final JsonObject e = ee.getAsJsonObject();
          if (!"CHAMPION_KILL".equals(MatchCard.str(e, "type")) || !e.has("position")) {
            continue;
          }
          final int victim = MatchCard.intOf(e, "victimId");
          final JsonObject pos = e.getAsJsonObject("position");
          final long[] d = {e.get("timestamp").getAsLong(), MatchCard.intOf(pos, "x"),
              MatchCard.intOf(pos, "y")};
          deathsOf.computeIfAbsent(victim, k -> new ArrayList<>()).add(d);
          final JsonObject dj = new JsonObject();
          dj.addProperty("x", d[1]);
          dj.addProperty("y", d[2]);
          dj.addProperty("team", MatchCard.intOf(byId.get(victim), "teamId"));
          dj.addProperty("pid", victim);
          dj.addProperty("n", deathsOf.get(victim).size());
          deaths.add(dj);
        }
      }
    }
    spec.add("deaths", deaths);

    final List<Integer> ranked = new ArrayList<>(scores.keySet());
    ranked.sort(Comparator.comparing(scores::get).reversed());

    final JsonArray players = new JsonArray();
    final JsonArray trackedIds = new JsonArray();
    for (final MatchCard.PlayerBlock block : parsed.players()) {
      final JsonObject p = MatchCard.findParticipant(tracked, byId, block.name());
      final JsonObject pj = new JsonObject();
      pj.addProperty("name", block.name());
      if (p != null) {
        final int pid = MatchCard.intOf(p, "participantId");
        trackedIds.add(pid);
        final MatchCard.Tracked t = trackedByPuuid.getOrDefault(MatchCard.str(p, "puuid"),
            new MatchCard.Tracked(null, ""));
        pj.addProperty("pid", pid);
        pj.addProperty("name", MatchCard.str(p, "riotIdGameName"));
        pj.addProperty("champion", MatchCard.str(p, "championName"));
        pj.addProperty("champName", MatchCard.championName(MatchCard.str(p, "championName")));
        pj.addProperty("role", MatchCard.roleName(MatchCard.str(p, "teamPosition")));
        pj.addProperty("win", MatchCard.bool(p, "win"));
        if (t.rank() != null) {
          pj.addProperty("rank", t.rank());
        }
        if (t.lp() != null && !t.lp().isBlank()) {
          pj.addProperty("lp", t.lp().strip().replace("-", "−"));
        }
        pj.addProperty("kda", MatchCard.intOf(p, "kills") + " / " + MatchCard.intOf(p, "deaths")
            + " / " + MatchCard.intOf(p, "assists"));
        pj.addProperty("stats", plain(MatchCard.statLine(p, info, byId)
            .replaceFirst("^\\*\\*[^*]+\\*\\*\\s*·\\s*", "")));
        if (scores.containsKey(pid)) {
          pj.addProperty("score", scores.get(pid));
          pj.addProperty("place", ordinal(ranked.indexOf(pid) + 1) + " of " + ranked.size());
        }
        pj.add("tiles", tiles(p, byId, info, frames, deathsOf.get(pid)));
      }
      final List<long[]> mine = p == null ? List.of()
          : deathsOf.getOrDefault(MatchCard.intOf(p, "participantId"), List.of());
      if (block.intro() != null && !block.intro().isBlank()) {
        pj.addProperty("intro", plain(block.intro()));
      }
      final JsonArray sections = new JsonArray();
      for (final MatchCard.Section s : block.sections()) {
        if (!dropped(s.name())) {
          sections.add(section(s, mine));
        }
      }
      pj.add("sections", sections);
      players.add(pj);
    }
    spec.add("players", players);
    spec.add("tracked", trackedIds);
    spec.add("game", gameItems(parsed.game()));
    spec.add("teams", teams(byId, tracked, scores, frames));
    return spec;
  }

  /** Gold / CS / XP at minute 14 vs the lane opponent, first death, team objectives. */
  private static JsonArray tiles(final JsonObject p, final Map<Integer, JsonObject> byId,
      final JsonObject info, final JsonArray frames, final List<long[]> deaths) {
    final JsonArray out = new JsonArray();
    final int team = MatchCard.intOf(p, "teamId");
    final String pos = MatchCard.str(p, "teamPosition");
    JsonObject opp = null;
    for (final JsonObject o : byId.values()) {
      if (MatchCard.intOf(o, "teamId") != team && !pos.isEmpty()
          && pos.equals(MatchCard.str(o, "teamPosition"))) {
        opp = o;
      }
    }
    if (frames != null && !frames.isEmpty()) {
      final int idx = Math.min(TILE_MINUTE, frames.size() - 1);
      final JsonObject pf = frames.get(idx).getAsJsonObject().getAsJsonObject("participantFrames");
      final JsonObject me = pf.getAsJsonObject(String.valueOf(MatchCard.intOf(p, "participantId")));
      final JsonObject them = opp == null ? null
          : pf.getAsJsonObject(String.valueOf(MatchCard.intOf(opp, "participantId")));
      final String vs = opp == null ? null
          : MatchCard.championName(MatchCard.str(opp, "championName"));
      if (me != null) {
        final int cs = MatchCard.intOf(me, "minionsKilled") + MatchCard.intOf(me, "jungleMinionsKilled");
        final int ocs = them == null ? 0
            : MatchCard.intOf(them, "minionsKilled") + MatchCard.intOf(them, "jungleMinionsKilled");
        out.add(tile("GOLD @" + idx, MatchCard.intOf(me, "totalGold"),
            them == null ? null : MatchCard.intOf(them, "totalGold"), vs));
        out.add(tile("CS @" + idx, cs, them == null ? null : ocs, vs));
        out.add(tile("XP @" + idx, MatchCard.intOf(me, "xp"),
            them == null ? null : MatchCard.intOf(them, "xp"), vs));
      }
    }
    final JsonObject first = new JsonObject();
    first.addProperty("label", "FIRST DEATH");
    if (deaths == null || deaths.isEmpty()) {
      first.addProperty("value", "none");
      first.addProperty("sub", "deathless");
    } else {
      first.addProperty("value", MatchDigest.mmss(deaths.get(0)[0]));
      first.addProperty("sub", deaths.size() + " total");
      first.addProperty("bad", deaths.get(0)[0] < 10 * 60_000L);
    }
    out.add(first);
    out.add(objectives(info, team));
    return out;
  }

  private static JsonObject tile(final String label, final int mine, final Integer theirs,
      final String vs) {
    final JsonObject t = new JsonObject();
    t.addProperty("label", label);
    t.addProperty("value", String.format(Locale.US, "%,d", mine));
    if (theirs != null) {
      final int diff = mine - theirs;
      t.addProperty("sub", (diff >= 0 ? "+" : "−") + String.format(Locale.US, "%,d",
          Math.abs(diff)) + " vs " + vs);
      t.addProperty("bad", diff < 0);
      t.addProperty("good", diff > 0);
    }
    return t;
  }

  private static JsonObject objectives(final JsonObject info, final int team) {
    final JsonObject t = new JsonObject();
    t.addProperty("label", "OBJECTIVES");
    final JsonArray teams = info.getAsJsonArray("teams");
    int drakes = 0;
    int grubs = 0;
    int barons = 0;
    int towers = 0;
    if (teams != null) {
      for (final JsonElement te : teams) {
        final JsonObject o = te.getAsJsonObject();
        if (MatchCard.intOf(o, "teamId") != team || !o.has("objectives")) {
          continue;
        }
        final JsonObject ob = o.getAsJsonObject("objectives");
        drakes = kills(ob, "dragon");
        grubs = kills(ob, "horde");
        barons = kills(ob, "baron");
        towers = kills(ob, "tower");
      }
    }
    t.addProperty("value", drakes + (drakes == 1 ? " drake" : " drakes"));
    t.addProperty("sub", grubs + " grubs · " + barons + " baron · " + towers + " tower");
    return t;
  }

  private static int kills(final JsonObject ob, final String key) {
    return ob.has(key) ? MatchCard.intOf(ob.getAsJsonObject(key), "kills") : 0;
  }

  /**
   * One coaching section: bullet lines (markdown stripped), each tagged with the numbers of
   * this player's deaths whose time it mentions, so the badge matches the dot on the map.
   */
  static JsonObject section(final MatchCard.Section s, final List<long[]> deaths) {
    final JsonObject o = new JsonObject();
    final String name = s.name().replaceAll("^[^\\p{L}\\p{N}]+", "").strip();
    o.addProperty("name", name.isEmpty() ? s.name() : name);
    o.addProperty("fix", name.toLowerCase(Locale.US).startsWith("fix"));
    final JsonArray items = new JsonArray();
    for (final String raw : s.body().split("\n")) {
      String line = raw.strip();
      if (line.isEmpty()) {
        continue;
      }
      final boolean note = line.startsWith("-#");
      line = plain(line.replaceFirst("^(-#|[-*•])\\s*", ""));
      if (line.isEmpty()) {
        continue;
      }
      final JsonObject it = new JsonObject();
      it.addProperty("text", line);
      if (note) {
        it.addProperty("note", true);
      }
      final JsonArray badges = new JsonArray();
      final Matcher m = TIME.matcher(line);
      while (m.find()) {
        final long sec = Integer.parseInt(m.group(1)) * 60L + Integer.parseInt(m.group(2));
        for (int i = 0; i < deaths.size(); i++) {
          if (Math.abs(deaths.get(i)[0] / 1000 - sec) <= 2 && !badges.contains(
              new com.google.gson.JsonPrimitive(i + 1))) {
            badges.add(i + 1);
          }
        }
      }
      it.add("badges", badges);
      items.add(it);
    }
    o.add("items", items);
    return o;
  }

  /**
   * Lane and Good sections stay off the image card.
   *
   */
  static boolean dropped(final String sectionName) {
    final String n = sectionName.replaceAll("^[^\\p{L}\\p{N}]+", "").strip()
        .toLowerCase(Locale.US);
    return n.startsWith("lane") || n.startsWith("good");
  }

  /** "- **Draft:** text" bullets -> {label, text}; unlabelled lines keep an empty label. */
  static JsonArray gameItems(final String game) {
    final JsonArray out = new JsonArray();
    for (final String raw : game.split("\n")) {
      final String line = plain(raw.strip());
      if (line.isEmpty() || raw.strip().startsWith("-#")) {
        continue;
      }
      final Matcher m = GAME_ITEM.matcher(line);
      final JsonObject o = new JsonObject();
      o.addProperty("label", m.matches() ? m.group(1).strip() : "");
      o.addProperty("text", m.matches() ? m.group(2).strip()
          : line.replaceFirst("^[-*•]\\s*", ""));
      out.add(o);
    }
    return out;
  }

  private static JsonArray teams(final Map<Integer, JsonObject> byId,
      final List<JsonObject> tracked, final Map<Integer, Integer> scores,
      final JsonArray frames) {
    final JsonArray out = new JsonArray();
    final java.util.Set<Integer> trackedTeams = new java.util.HashSet<>();
    final java.util.Set<Integer> trackedIds = new java.util.HashSet<>();
    for (final JsonObject p : tracked) {
      trackedTeams.add(MatchCard.intOf(p, "teamId"));
      trackedIds.add(MatchCard.intOf(p, "participantId"));
    }
    final boolean bothSides = trackedTeams.size() > 1;
    final int mine = tracked.isEmpty() ? 100 : MatchCard.intOf(tracked.get(0), "teamId");
    Integer worst = null;
    for (final Map.Entry<Integer, Integer> e : scores.entrySet()) {
      if (worst == null || e.getValue() < scores.get(worst)) {
        worst = e.getKey();
      }
    }
    for (final int teamId : new int[] {mine, mine == 100 ? 200 : 100}) {
      final JsonArray rows = new JsonArray();
      boolean won = false;
      for (final JsonObject p : byId.values()) {
        if (MatchCard.intOf(p, "teamId") != teamId) {
          continue;
        }
        won = MatchCard.bool(p, "win");
        final int pid = MatchCard.intOf(p, "participantId");
        final JsonObject r = new JsonObject();
        r.addProperty("pid", pid);
        r.addProperty("name", MatchCard.str(p, "riotIdGameName"));
        r.addProperty("champion", MatchCard.str(p, "championName"));
        r.addProperty("champName", MatchCard.championName(MatchCard.str(p, "championName")));
        r.addProperty("kda", MatchCard.intOf(p, "kills") + "/" + MatchCard.intOf(p, "deaths")
            + "/" + MatchCard.intOf(p, "assists"));
        if (scores.containsKey(pid)) {
          r.addProperty("score", scores.get(pid));
        }
        r.addProperty("tracked", trackedIds.contains(pid));
        r.addProperty("worst", Integer.valueOf(pid).equals(worst));
        r.add("items", items(p, frames));
        rows.add(r);
      }
      if (rows.isEmpty()) {
        continue;
      }
      final JsonObject t = new JsonObject();
      t.addProperty("teamId", teamId);
      t.addProperty("label", (bothSides || tracked.isEmpty()
          ? (teamId == 100 ? "BLUE" : "RED") : (teamId == mine ? "YOUR TEAM" : "ENEMY"))
          + "  ·  " + (won ? "WIN" : "LOSS"));
      t.addProperty("won", won);
      t.add("rows", rows);
      out.add(t);
    }
    return out;
  }

  /** Bounty of Worlds, the support item's last free stage before the picked upgrade. */
  static final int BOUNTY_OF_WORLDS = 3867;

  /** Celestial Opposition, Dream Maker, Zaz'Zak's Realmspike, Solstice Sleigh, Bloodsong. */
  static final Set<Integer> SUPPORT_UPGRADES = Set.of(3869, 3870, 3871, 3876, 3877);

  
  static JsonArray items(final JsonObject p, final JsonArray frames) {
    final int pid = MatchCard.intOf(p, "participantId");
    final Map<Integer, List<Long>> bought = new HashMap<>();    final Map<Integer, List<Long>> held = new HashMap<>();
    long bountyGone = -1; // when Bounty of Worlds turned into the picked support upgrade
    if (frames != null) {
      for (final JsonElement fe : frames) {
        final JsonArray events = fe.getAsJsonObject().getAsJsonArray("events");
        if (events == null) {
          continue;
        }
        for (final JsonElement ee : events) {
          final JsonObject e = ee.getAsJsonObject();
          if (MatchCard.intOf(e, "participantId") != pid) {
            continue;
          }
          final String type = MatchCard.str(e, "type");
          if ("ITEM_PURCHASED".equals(type)) {
            final int id = MatchCard.intOf(e, "itemId");
            final long ts = e.get("timestamp").getAsLong();
            bought.computeIfAbsent(id, k -> new ArrayList<>()).add(ts);
            held.computeIfAbsent(id, k -> new ArrayList<>()).add(ts);
          } else if ("ITEM_DESTROYED".equals(type) || "ITEM_SOLD".equals(type)) {
            final int id = MatchCard.intOf(e, "itemId");
            if ("ITEM_DESTROYED".equals(type) && id == BOUNTY_OF_WORLDS) {
              bountyGone = e.get("timestamp").getAsLong();
            }
            popLast(held.get(id));
          } else if ("ITEM_UNDO".equals(type)) {
            final int id = MatchCard.intOf(e, "beforeId");
            popLast(bought.get(id));
            popLast(held.get(id));
          }
        }
      }
    }
    final List<long[]> order = new ArrayList<>(); // {buy ms or MAX, slot}
    final Map<Integer, JsonObject> bySlot = new HashMap<>();
    // Slots holding each id. If the log shows more copies held than slots (a removal never got
    // logged), the newest copies are the ones still owned.
    final Map<Integer, Integer> slotsOf = new HashMap<>();
    for (int slot = 0; slot < 6; slot++) {
      slotsOf.merge(MatchCard.intOf(p, "item" + slot), 1, Integer::sum);
    }
    final Map<Integer, Integer> nextCopy = new HashMap<>(); // id -> held copy the next slot takes
    for (int slot = 0; slot < 6; slot++) {
      final int id = MatchCard.intOf(p, "item" + slot);
      if (id <= 0) {
        continue;
      }
      final JsonObject it = new JsonObject();
      it.addProperty("id", id);
      final List<Long> h = held.get(id);
      final int copy = nextCopy.merge(id, 1, Integer::sum) - 1
          + (h == null ? 0 : Math.max(0, h.size() - slotsOf.get(id)));
      final List<Long> l = bought.get(id);
      long ms = Long.MAX_VALUE;
      if (h != null && copy < h.size()) {
        ms = h.get(copy); // two held copies each get their own buy time, oldest first
      } else if (l != null && !l.isEmpty()) {
        ms = l.get(l.size() - 1); // log lost track (undo restored components): latest buy
      } else if (SUPPORT_UPGRADES.contains(id) && bountyGone >= 0) {
        ms = bountyGone;
      }
      if (ms != Long.MAX_VALUE) {
        it.addProperty("t", MatchDigest.mmss(ms));
      }
      order.add(new long[] {ms, slot});
      bySlot.put(slot, it);
    }
    order.sort((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
    final JsonArray out = new JsonArray();
    for (final long[] o : order) {
      out.add(bySlot.get((int) o[1]));
    }
    return out;
  }

  private static void popLast(final List<Long> l) {
    if (l != null && !l.isEmpty()) {
      l.remove(l.size() - 1);
    }
  }

  /** Strips Discord markdown and custom emoji tags; the renderer draws plain text. */
  static String plain(final String s) {
    return CUSTOM_EMOJI.matcher(s).replaceAll("")
        .replace("**", "").replace("__", "").replace("`", "").replace("||", "")
        .replaceAll("(?<!\\w)\\*(?!\\s)|(?<!\\s)\\*(?!\\w)", "")
        .replaceAll("\\s{2,}", " ").strip();
  }

  private static String ordinal(final int n) {
    final int mod = n % 100;
    final String suf = mod >= 11 && mod <= 13 ? "th"
        : switch (n % 10) {
          case 1 -> "st";
          case 2 -> "nd";
          case 3 -> "rd";
          default -> "th";
        };
    return n + suf;
  }
}
