package com.projects.overwatch;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class OverwatchTools {
  private static final Logger logger = LoggerFactory.getLogger(OverwatchTools.class);
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final Path TRACK_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/overwatch_track.json");
  private static final Object TRACK_LOCK = new Object();

  private OverwatchTools() {}

  /** Dispatches one overwatch op. Never throws; errors come back as {@code {ok:false,error}}. */
  public static JsonObject handle(final JsonObject req) {
    final String op = req.has("op") ? req.get("op").getAsString().trim().toLowerCase(Locale.US) : "";
    try {
      return switch (op) {
        case "player" -> player(req);
        case "stats" -> stats(req);
        case "check" -> check(req);
        case "track" -> track(req);
        case "untrack" -> untrack(req);
        case "roster" -> roster();
        default -> err("unknown op '" + op
            + "'. available: player, stats, check, track, untrack, roster");
      };
    } catch (final Exception e) {
      logger.warn("[OW-TOOL] op '{}' failed: {}", op, e.getMessage());
      return err("overwatch op '" + op + "' failed: " + e.getMessage());
    }
  }

  /** Profile summary: ranks per platform/role, endorsement, title. */
  private static JsonObject player(final JsonObject req) {
    final JsonObject found = OverFastClient.searchPlayer(str(req, "name"));
    if (found == null) {
      return err("no public Overwatch profile found for '" + str(req, "name")
          + "' (private profiles are invisible to every OW API)");
    }
    final String playerId = found.get("player_id").getAsString();
    final JsonObject summary = OverFastClient.summary(playerId).orElse(null);
    if (summary == null) {
      return err("profile summary fetch failed for " + str(found, "name"));
    }
    final JsonObject out = ok();
    out.addProperty("name", str(found, "name"));
    out.addProperty("player_id", playerId);
    out.addProperty("title", str(summary, "title"));
    if (summary.has("endorsement") && summary.get("endorsement").isJsonObject()) {
      out.addProperty("endorsement_level",
          summary.getAsJsonObject("endorsement").get("level").getAsInt());
    }
    out.add("ranks", flattenRanks(summary));
    addFreshness(out, summary);
    return out;
  }

  /**
   * Career stats. Default: merged all-modes summary (general + roles + top heroes), full JSON
   * saved to a temp file. With 'gamemode' (competitive/quickplay) and optional 'hero'/'platform':
   * the filtered career stats, hero block flattened.
   */
  private static JsonObject stats(final JsonObject req) throws Exception {
    final JsonObject found = OverFastClient.searchPlayer(str(req, "name"));
    if (found == null) {
      return err("no public Overwatch profile found for '" + str(req, "name") + "'");
    }
    final String playerId = found.get("player_id").getAsString();
    final String gamemode = str(req, "gamemode").toLowerCase(Locale.US);
    final JsonObject out = ok();
    out.addProperty("name", str(found, "name"));

    if (gamemode.isEmpty()) {
      final JsonObject stats = OverFastClient.statsSummary(playerId).orElse(null);
      if (stats == null || !stats.has("general")) {
        return err("no career stats available for " + str(found, "name"));
      }
      out.add("general", stats.get("general"));
      out.add("roles", condenseMap(stats, "roles", 4));
      out.add("top_heroes", topHeroes(stats, 8));
      out.addProperty("path", writeTemp("ow_stats_summary_", stats));
      out.addProperty("note", "all-modes career summary; full per-hero JSON at path. For "
          + "ranked-only numbers re-run with gamemode=competitive");
      return out;
    }

    final JsonObject stats =
        OverFastClient.stats(playerId, gamemode, str(req, "platform")).orElse(null);
    if (stats == null || stats.entrySet().isEmpty()) {
      return err("no " + gamemode + " career stats for " + str(found, "name")
          + " (comp stats on the career page cover the CURRENT season only)");
    }
    final String hero = str(req, "hero").toLowerCase(Locale.US).replace(" ", "-");
    final String key = hero.isEmpty() ? "all-heroes" : hero;
    if (!stats.has(key)) {
      return err("no " + gamemode + " data for hero '" + key + "'. heroes with data: "
          + String.join(", ", stats.keySet()));
    }
    out.addProperty("gamemode", gamemode);
    out.addProperty("hero", key);
    out.add("stats", flattenStatBlocks(stats.get(key).getAsJsonArray()));
    out.addProperty("path", writeTemp("ow_stats_", stats));
    out.addProperty("note", "flattened " + key + " block; every hero's full JSON at path. "
        + "Comp career stats reset each season");
    return out;
  }

  /**
   * Match-finish tracker: diffs games/wins/ranks against the previous check of this player.
   * First call just sets the baseline.
   */
  private static JsonObject check(final JsonObject req) throws Exception {
    final JsonObject found = OverFastClient.searchPlayer(str(req, "name"));
    if (found == null) {
      return err("no public Overwatch profile found for '" + str(req, "name") + "'");
    }
    final String playerId = found.get("player_id").getAsString();
    final JsonObject summary = OverFastClient.summary(playerId).orElse(null);
    final JsonObject stats = OverFastClient.statsSummary(playerId).orElse(null);
    if (summary == null) {
      return err("profile fetch failed for " + str(found, "name"));
    }
    long games = 0;
    long wins = 0;
    if (stats != null && stats.has("general") && stats.get("general").isJsonObject()) {
      final JsonObject general = stats.getAsJsonObject("general");
      games = general.has("games_played") ? general.get("games_played").getAsLong() : 0;
      wins = general.has("games_won") ? general.get("games_won").getAsLong() : 0;
    }
    final JsonObject ranks = flattenRanks(summary);

    final JsonObject current = new JsonObject();
    current.addProperty("games", games);
    current.addProperty("wins", wins);
    current.add("ranks", ranks);
    current.addProperty("last_updated_at",
        summary.has("last_updated_at") && !summary.get("last_updated_at").isJsonNull()
            ? summary.get("last_updated_at").getAsLong() : 0);
    current.addProperty("checked_at", Instant.now().toString());

    final String trackKey = str(found, "name").toLowerCase(Locale.US);
    final JsonObject previous;
    synchronized (TRACK_LOCK) {
      final JsonObject all = Files.exists(TRACK_FILE)
          ? JsonParser.parseString(Files.readString(TRACK_FILE, StandardCharsets.UTF_8))
              .getAsJsonObject()
          : new JsonObject();
      previous = all.has(trackKey) ? all.getAsJsonObject(trackKey) : null;
      all.add(trackKey, current);
      Files.createDirectories(TRACK_FILE.getParent());
      Files.writeString(TRACK_FILE, GSON.toJson(all), StandardCharsets.UTF_8);
    }

    final JsonObject out = ok();
    out.addProperty("name", str(found, "name"));
    out.addProperty("total_games", games);
    out.addProperty("total_wins", wins);
    out.add("ranks", ranks);
    addFreshness(out, summary);
    if (previous == null) {
      out.addProperty("first_check", true);
      out.addProperty("note", "baseline saved - run check again after they play; the diff will "
          + "show finished matches and W/L. Career data lags a few minutes behind match end, "
          + "and NO api can see a match in progress");
      return out;
    }
    final long newGames = games - previous.get("games").getAsLong();
    final long newWins = wins - previous.get("wins").getAsLong();
    out.addProperty("since", str(previous, "checked_at"));
    if (newGames < 0) {
      out.addProperty("note", "stat counters went DOWN since last check (career page season "
          + "reset or profile privacy flip) - baseline re-saved, diff not meaningful");
      return out;
    }
    out.addProperty("new_games", newGames);
    out.addProperty("new_wins", newWins);
    out.addProperty("new_losses", newGames - newWins);
    final JsonArray rankChanges = new JsonArray();
    final JsonObject prevRanks = previous.has("ranks") && previous.get("ranks").isJsonObject()
        ? previous.getAsJsonObject("ranks") : new JsonObject();
    for (final Map.Entry<String, JsonElement> e : ranks.entrySet()) {
      final String before = prevRanks.has(e.getKey()) ? prevRanks.get(e.getKey()).getAsString() : "";
      if (!before.isEmpty() && !before.equals(e.getValue().getAsString())) {
        rankChanges.add(e.getKey() + ": " + before + " -> " + e.getValue().getAsString());
      }
    }
    out.add("rank_changes", rankChanges);
    if (newGames == 0) {
      out.addProperty("note", "no finished matches since last check (data can lag a few "
          + "minutes after a match ends)");
    }
    return out;
  }

  
  private static JsonObject track(final JsonObject req) {
    final JsonObject found = OverFastClient.searchPlayer(str(req, "name"));
    if (found == null) {
      return err("no public Overwatch profile found for '" + str(req, "name")
          + "' - can't track an invisible profile");
    }
    final String canonical = str(found, "name");
    if (!OverwatchTracker.track(canonical)) {
      return err(canonical + " is already tracked");
    }
    final JsonObject out = ok();
    out.addProperty("tracked", canonical);
    out.addProperty("note", "match-finish embeds will post to #overwatch (first poll just sets "
        + "a baseline)");
    return out;
  }

  private static JsonObject untrack(final JsonObject req) {
    final String name = str(req, "name");
    if (!OverwatchTracker.untrack(name)) {
      return err("'" + name + "' is not on the tracked roster");
    }
    final JsonObject out = ok();
    out.addProperty("untracked", name);
    return out;
  }

  private static JsonObject roster() {
    final JsonObject out = ok();
    final JsonArray players = new JsonArray();
    OverwatchTracker.roster().forEach(players::add);
    out.add("tracked_players", players);
    return out;
  }

  // --- helpers --------------------------------------------------------------

  /** "pc damage" -> "platinum 5 (s22)" style map from a player summary. */
  private static JsonObject flattenRanks(final JsonObject summary) {
    final JsonObject out = new JsonObject();
    if (!summary.has("competitive") || !summary.get("competitive").isJsonObject()) {
      return out;
    }
    for (final Map.Entry<String, JsonElement> platform
        : summary.getAsJsonObject("competitive").entrySet()) {
      if (!platform.getValue().isJsonObject()) {
        continue;
      }
      final JsonObject p = platform.getValue().getAsJsonObject();
      final String season = p.has("season") && !p.get("season").isJsonNull()
          ? " (s" + p.get("season").getAsInt() + ")" : "";
      for (final String role : List.of("tank", "damage", "support", "open")) {
        if (p.has(role) && p.get(role).isJsonObject()) {
          final JsonObject r = p.getAsJsonObject(role);
          out.addProperty(platform.getKey() + " " + role,
              str(r, "division") + " " + r.get("tier").getAsInt() + season);
        }
      }
    }
    return out;
  }

  /** Top N heroes by playtime from a stats summary, with the key numbers. */
  private static JsonArray topHeroes(final JsonObject stats, final int n) {
    final JsonArray out = new JsonArray();
    if (!stats.has("heroes") || !stats.get("heroes").isJsonObject()) {
      return out;
    }
    final List<Map.Entry<String, JsonElement>> heroes =
        new ArrayList<>(stats.getAsJsonObject("heroes").entrySet());
    heroes.sort(Comparator.comparingLong(e ->
        -e.getValue().getAsJsonObject().get("time_played").getAsLong()));
    for (final Map.Entry<String, JsonElement> e : heroes.subList(0, Math.min(n, heroes.size()))) {
      final JsonObject h = e.getValue().getAsJsonObject();
      final JsonObject row = new JsonObject();
      row.addProperty("hero", e.getKey());
      row.addProperty("hours", Math.round(h.get("time_played").getAsLong() / 360.0) / 10.0);
      row.addProperty("games", h.get("games_played").getAsLong());
      row.addProperty("winrate", h.get("winrate").getAsDouble());
      row.addProperty("kda", h.get("kda").getAsDouble());
      out.add(row);
    }
    return out;
  }

  /** Keeps only games/winrate per entry of a nested map like "roles". */
  private static JsonObject condenseMap(final JsonObject stats, final String key, final int max) {
    final JsonObject out = new JsonObject();
    if (!stats.has(key) || !stats.get(key).isJsonObject()) {
      return out;
    }
    int count = 0;
    for (final Map.Entry<String, JsonElement> e : stats.getAsJsonObject(key).entrySet()) {
      if (count++ >= max) {
        break;
      }
      final JsonObject v = e.getValue().getAsJsonObject();
      out.addProperty(e.getKey(), v.get("games_played").getAsLong() + " games, "
          + v.get("winrate").getAsDouble() + "% wr");
    }
    return out;
  }

  /** OverFast career stat blocks ([{category, stats:[{key,value}]}]) -> one flat object. */
  private static JsonObject flattenStatBlocks(final JsonArray categories) {
    final JsonObject out = new JsonObject();
    for (final JsonElement catEl : categories) {
      final JsonObject cat = catEl.getAsJsonObject();
      if (!cat.has("stats") || !cat.get("stats").isJsonArray()) {
        continue;
      }
      for (final JsonElement sEl : cat.getAsJsonArray("stats")) {
        final JsonObject s = sEl.getAsJsonObject();
        out.add(s.get("key").getAsString(), s.get("value"));
      }
    }
    return out;
  }

  private static void addFreshness(final JsonObject out, final JsonObject summary) {
    if (summary.has("last_updated_at") && !summary.get("last_updated_at").isJsonNull()) {
      final long updatedAt = summary.get("last_updated_at").getAsLong();
      out.addProperty("profile_updated_min_ago",
          Math.max(0, (Instant.now().getEpochSecond() - updatedAt) / 60));
    }
  }

  private static String writeTemp(final String prefix, final JsonObject json) throws Exception {
    final Path tmp = Files.createTempFile(prefix, ".json");
    Files.writeString(tmp, json.toString(), StandardCharsets.UTF_8);
    return tmp.toAbsolutePath().toString();
  }

  private static String str(final JsonObject o, final String key) {
    return o.has(key) && !o.get(key).isJsonNull() && o.get(key).isJsonPrimitive()
        ? o.get(key).getAsString().trim() : "";
  }

  private static JsonObject ok() {
    final JsonObject o = new JsonObject();
    o.addProperty("ok", true);
    return o;
  }

  private static JsonObject err(final String message) {
    final JsonObject o = new JsonObject();
    o.addProperty("ok", false);
    o.addProperty("error", message);
    return o;
  }
}
