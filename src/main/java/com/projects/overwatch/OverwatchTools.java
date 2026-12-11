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

/**
 * Read-only Overwatch 2 lookup toolbox exposed to the chat Claude process through the
 * {@link com.projects.ai.DiscordBridge} (action {@code overwatch}, helper {@code discord ow}).
 * Backed by Blizzard's career search (account discovery) + the OverFast API (data).
 *
 * <p>IDENTITY: battletag digits (#12345) are not searchable in ANY Overwatch API anymore -
 * Blizzard removed them platform-wide. Same-name accounts can only be told apart by
 * fingerprint: title, top heroes, games played. The {@code search} op surfaces those
 * fingerprints; every other op then accepts the chosen {@code player_id} (an opaque, stable
 * Blizzard id) so the right account stays pinned forever.
 *
 * <p>Overwatch also has NO live-match API: career profiles only update a few minutes after a
 * match ends. The {@code check} op diffs the games played / won counters and ranks against the
 * previous check (persisted in {@code logs/overwatch_track.json}), so "did we just finish /
 * did we win" is answerable even though "are we in a match right now" is not.
 */
public final class OverwatchTools {
  private static final Logger logger = LoggerFactory.getLogger(OverwatchTools.class);
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final Path TRACK_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/overwatch_track.json");
  private static final Object TRACK_LOCK = new Object();

  private OverwatchTools() {}

  /** Dispatches one overwatch op. Never throws; errors come back as {@code {ok:false,error}}. */
  public static JsonObject handle(final JsonObject req, final String channelId) {
    final String op = req.has("op") ? req.get("op").getAsString().trim().toLowerCase(Locale.US) : "";
    try {
      return switch (op) {
        case "search" -> search(req);
        case "player" -> player(req);
        case "stats" -> stats(req);
        case "check" -> check(req);
        case "track" -> track(req, channelId);
        case "untrack" -> untrack(req);
        case "roster" -> roster();
        case "last" -> {
          final JsonObject out = new JsonObject();
          final OverwatchTracker.Repost r = OverwatchTracker.repostLast();
          out.addProperty("ok", r == OverwatchTracker.Repost.POSTED);
          out.addProperty(r == OverwatchTracker.Repost.POSTED ? "note" : "error", switch (r) {
            case POSTED -> "most recent tracked match card re-posted to #overwatch";
            case RECENT -> "that same match was already posted to #overwatch in the last 10 "
                + "min - NOT re-posted. do not call last again, point them at the post";
            default -> "no finished match saved yet - the tracker saves one after its next "
                + "detected game";
          });
          yield out;
        }
        default -> err("unknown op '" + op
            + "'. available: search, player, stats, check, track, untrack, roster, last");
      };
    } catch (final Exception e) {
      logger.warn("[OW-TOOL] op '{}' failed: {}", op, e.getMessage());
      return err("overwatch op '" + op + "' failed: " + e.getMessage());
    }
  }

  /**
   * Resolves the request to {@code {player_id, name[, is_public]}}. An explicit 'id' always
   * wins; otherwise the display name must match exactly one account, else the error lists all
   * candidates so the caller can fingerprint via op=search and retry with a player_id.
   */
  private static JsonObject resolve(final JsonObject req) {
    final String id = str(req, "id");
    if (id.contains("%7C") || id.contains("|")) {
      final JsonObject who = new JsonObject();
      who.addProperty("player_id", id.replace("|", "%7C"));
      final String label = !str(req, "label").isEmpty() ? str(req, "label") : str(req, "name");
      who.addProperty("name", label.isEmpty() ? "player" : label);
      return who;
    }
    final String name = !str(req, "name").isEmpty() ? str(req, "name") : id;
    if (name.isEmpty()) {
      return err("need 'name' (display name, no #digits - they are not searchable) or 'id' "
          + "(player_id from op=search)");
    }
    final JsonArray candidates = OverFastClient.accountSearch(name);
    final JsonArray exact = new JsonArray();
    for (final JsonElement el : candidates) {
      if (name.equalsIgnoreCase(str(el.getAsJsonObject(), "name"))) {
        exact.add(el);
      }
    }
    final JsonArray pool = exact.isEmpty() ? candidates : exact;
    if (pool.isEmpty()) {
      return err("no Overwatch account named '" + name + "' found");
    }
    if (pool.size() == 1) {
      final JsonObject c = pool.get(0).getAsJsonObject();
      final JsonObject who = new JsonObject();
      who.addProperty("player_id", c.get("player_id").getAsString());
      who.addProperty("name", str(c, "name"));
      who.addProperty("is_public", c.get("is_public").getAsBoolean());
      return who;
    }
    final JsonObject out = err(pool.size() + " different accounts are named '" + name
        + "' and battletag digits are not searchable in any OW api. Run op=search for top-hero "
        + "fingerprints, pick the right one, then retry with its player_id");
    out.add("candidates", candidateRows(pool, 0));
    return out;
  }

  /**
   * Account disambiguation: every account with this display name (private ones included),
   * public ones fingerprinted with games played + top heroes so the right person is
   * identifiable without battletag digits.
   */
  private static JsonObject search(final JsonObject req) {
    final String name = str(req, "name");
    if (name.isEmpty()) {
      return err("search needs 'name' (display name only - #digits don't exist in the api)");
    }
    final JsonArray candidates = OverFastClient.accountSearch(name);
    if (candidates.isEmpty()) {
      return err("no Overwatch account named '" + name + "' found (any region, any platform)");
    }
    final JsonObject out = ok();
    out.add("candidates", candidateRows(candidates, 5));
    out.addProperty("note", "pick by top_heroes/title (ask the person their mains if unsure), "
        + "then use the player_id in other ops or op=track. Private profiles have no "
        + "fingerprint and can't be tracked until flipped public in-game (Options > Social)");
    return out;
  }

  /** Candidate list rows; fingerprints (top heroes) for up to {@code fingerprints} public ones. */
  private static JsonArray candidateRows(final JsonArray candidates, final int fingerprints) {
    final JsonArray rows = new JsonArray();
    int fetched = 0;
    for (final JsonElement el : candidates) {
      final JsonObject c = el.getAsJsonObject();
      final JsonObject row = new JsonObject();
      row.addProperty("name", str(c, "name"));
      row.addProperty("player_id", c.get("player_id").getAsString());
      row.addProperty("public", c.get("is_public").getAsBoolean());
      if (!str(c, "title").isEmpty()) {
        row.addProperty("title", str(c, "title"));
      }
      if (!str(c, "avatar").isEmpty()) {
        row.addProperty("avatar", str(c, "avatar"));
      }
      final long updated = c.has("last_updated_at") ? c.get("last_updated_at").getAsLong() : 0;
      if (updated > 0) {
        row.addProperty("profile_age_days",
            (Instant.now().getEpochSecond() - updated) / 86400);
      }
      if (c.get("is_public").getAsBoolean() && fetched < fingerprints) {
        fetched++;
        final JsonObject stats =
            OverFastClient.statsSummary(c.get("player_id").getAsString()).orElse(null);
        if (stats != null && stats.has("general") && stats.get("general").isJsonObject()) {
          row.addProperty("total_games",
              stats.getAsJsonObject("general").get("games_played").getAsLong());
          final JsonArray top = new JsonArray();
          if (stats.has("heroes") && stats.get("heroes").isJsonObject()) {
            final List<Map.Entry<String, JsonElement>> heroes =
                new ArrayList<>(stats.getAsJsonObject("heroes").entrySet());
            heroes.sort(Comparator.comparingLong(h ->
                -h.getValue().getAsJsonObject().get("time_played").getAsLong()));
            for (final Map.Entry<String, JsonElement> h : heroes.subList(0,
                Math.min(4, heroes.size()))) {
              top.add(h.getKey());
            }
          }
          row.add("top_heroes", top);
        }
      }
      rows.add(row);
    }
    return rows;
  }

  /** Profile summary: ranks per platform/role, endorsement, title. */
  private static JsonObject player(final JsonObject req) {
    final JsonObject who = resolve(req);
    if (!who.has("player_id")) {
      return who;
    }
    if (who.has("is_public") && !who.get("is_public").getAsBoolean()) {
      return err(str(who, "name") + "'s career profile is PRIVATE - no api can see their data "
          + "until they flip it public in-game (Options > Social > Career Profile Visibility)");
    }
    final String playerId = who.get("player_id").getAsString();
    final JsonObject summary = OverFastClient.summary(playerId).orElse(null);
    if (summary == null) {
      return err("profile summary fetch failed for " + str(who, "name")
          + " (private profile, or bad player_id)");
    }
    final JsonObject out = ok();
    out.addProperty("name", !str(summary, "username").isEmpty()
        ? str(summary, "username") : str(who, "name"));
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
    final JsonObject who = resolve(req);
    if (!who.has("player_id")) {
      return who;
    }
    final String playerId = who.get("player_id").getAsString();
    final String gamemode = str(req, "gamemode").toLowerCase(Locale.US);
    final JsonObject out = ok();
    out.addProperty("name", str(who, "name"));

    if (gamemode.isEmpty()) {
      final JsonObject stats = OverFastClient.statsSummary(playerId).orElse(null);
      if (stats == null || !stats.has("general")) {
        return err("no career stats available for " + str(who, "name")
            + " (private profile?)");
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
      return err("no " + gamemode + " career stats for " + str(who, "name")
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
    final JsonObject who = resolve(req);
    if (!who.has("player_id")) {
      return who;
    }
    final String playerId = who.get("player_id").getAsString();
    final JsonObject summary = OverFastClient.summary(playerId).orElse(null);
    final JsonObject stats = OverFastClient.statsSummary(playerId).orElse(null);
    if (summary == null) {
      return err("profile fetch failed for " + str(who, "name") + " (private profile?)");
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

    final JsonObject previous;
    synchronized (TRACK_LOCK) {
      final JsonObject all = Files.exists(TRACK_FILE)
          ? JsonParser.parseString(Files.readString(TRACK_FILE, StandardCharsets.UTF_8))
              .getAsJsonObject()
          : new JsonObject();
      previous = all.has(playerId) ? all.getAsJsonObject(playerId) : null;
      all.add(playerId, current);
      Files.createDirectories(TRACK_FILE.getParent());
      Files.writeString(TRACK_FILE, GSON.toJson(all), StandardCharsets.UTF_8);
    }

    final JsonObject out = ok();
    out.addProperty("name", !str(summary, "username").isEmpty()
        ? str(summary, "username") : str(who, "name"));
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

  /**
   * Adds a player to the auto-tracker roster. Preferred: {@code id} (player_id from op=search)
   * + {@code label} (what the embed calls them). A bare name works too: unambiguous names
   * track directly, ambiguous ones post a first-time picker embed (pfp + fingerprint per
   * candidate, numbered buttons) in the channel so the user chooses the right account.
   */
  private static JsonObject track(final JsonObject req, final String channelId) {
    if (!str(req, "id").contains("%7C") && !str(req, "id").contains("|")) {
      final String name = !str(req, "name").isEmpty() ? str(req, "name") : str(req, "id");
      if (!name.isEmpty()) {
        final JsonArray candidates = OverFastClient.accountSearch(name);
        final JsonArray exact = new JsonArray();
        for (final JsonElement el : candidates) {
          if (name.equalsIgnoreCase(str(el.getAsJsonObject(), "name"))) {
            exact.add(el);
          }
        }
        final JsonArray pool = exact.isEmpty() ? candidates : exact;
        if (pool.size() > 1 && channelId != null && !channelId.isBlank()) {
          final JsonArray rows = candidateRows(pool, 5);
          if (OverwatchTracker.postPicker(channelId, name, rows)) {
            final JsonObject out = ok();
            out.addProperty("picker_posted", true);
            out.addProperty("note", pool.size() + " accounts are named '" + name + "' - a "
                + "picker embed with each account's pfp + top-hero fingerprint was just posted "
                + "in this channel. The USER clicks the right button; do NOT re-run track and "
                + "do not pick for them. Just tell them to hit the button for their account.");
            return out;
          }
        }
      }
    }
    final JsonObject who = resolve(req);
    if (!who.has("player_id")) {
      return who;
    }
    if (who.has("is_public") && !who.get("is_public").getAsBoolean()) {
      return err(str(who, "name") + "'s career profile is PRIVATE - tracking is pointless until "
          + "they flip it public in-game (Options > Social > Career Profile Visibility)");
    }
    final String playerId = who.get("player_id").getAsString();
    String label = str(who, "name");
    if (label.isEmpty() || "player".equals(label)) {
      final JsonObject summary = OverFastClient.summary(playerId).orElse(null);
      if (summary == null) {
        return err("player_id did not resolve to a readable profile - private or wrong id");
      }
      label = str(summary, "username");
    }
    if (!OverwatchTracker.track(playerId, label)) {
      return err(label + " is already tracked");
    }
    final JsonObject out = ok();
    out.addProperty("tracked", label);
    out.addProperty("player_id", playerId);
    out.addProperty("note", "match-finish embeds will post to #overwatch (first poll just sets "
        + "a baseline)");
    return out;
  }

  private static JsonObject untrack(final JsonObject req) {
    final String key = !str(req, "name").isEmpty() ? str(req, "name") : str(req, "id");
    if (!OverwatchTracker.untrack(key)) {
      return err("'" + key + "' is not on the tracked roster (try op=roster to see labels)");
    }
    final JsonObject out = ok();
    out.addProperty("untracked", key);
    return out;
  }

  private static JsonObject roster() {
    final JsonObject out = ok();
    final JsonArray players = new JsonArray();
    for (final JsonObject entry : OverwatchTracker.roster()) {
      final JsonObject row = new JsonObject();
      row.addProperty("label", str(entry, "label"));
      row.addProperty("player_id", str(entry, "id"));
      players.add(row);
    }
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
