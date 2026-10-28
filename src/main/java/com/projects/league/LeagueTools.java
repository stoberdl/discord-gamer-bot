package com.projects.league;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Read-only League lookup toolbox exposed to the chat Claude process through the
 * {@link com.projects.ai.DiscordBridge} (action {@code league}, helper {@code discord lol ...}).
 * Wraps {@link RiotApiClient}, {@link LolalyticsClient} and {@link DataDragon} so Claude can
 * answer specific League questions live without ever seeing the Riot API key.
 *
 * <p>Big payloads (full match / timeline / champion detail) are written to a temp file and the
 * path is returned, so Claude Reads/greps them instead of blowing up the bridge response.
 */
public final class LeagueTools {
  private static final Logger logger = LoggerFactory.getLogger(LeagueTools.class);

  private LeagueTools() {}

  /** Dispatches one league op. Never throws; errors come back as {@code {ok:false,error}}. */
  public static JsonObject handle(final JsonObject req) {
    final String op = req.has("op") ? req.get("op").getAsString().trim().toLowerCase(Locale.US) : "";
    try {
      return switch (op) {
        case "account" -> account(req);
        case "rank" -> rank(req);
        case "matches" -> matches(req);
        case "match" -> match(req, false);
        case "timeline" -> match(req, true);
        case "build" -> build(req);
        case "item" -> item(req);
        case "champion" -> champion(req);
        case "active" -> active(req);
        case "mastery" -> mastery(req);
        default -> err("unknown op '" + op + "'. available: account, rank, matches, match, "
            + "timeline, build, item, champion, active, mastery");
      };
    } catch (final Exception e) {
      logger.warn("[LEAGUE-TOOL] op '{}' failed: {}", op, e.getMessage());
      return err("league op '" + op + "' failed: " + e.getMessage());
    }
  }

  /** Resolves {@code id} ("Name#Tag" riot id, or a raw puuid) to a puuid, or null. */
  private static String resolvePuuid(final JsonObject req) {
    final String id = str(req, "id");
    if (id.isEmpty()) {
      return null;
    }
    final int hash = id.indexOf('#');
    if (hash < 0) {
      return id; // already a puuid
    }
    return RiotApiClient.getPuuid(id.substring(0, hash).trim(), id.substring(hash + 1).trim())
        .orElse(null);
  }

  private static JsonObject account(final JsonObject req) {
    final String name = str(req, "name");
    final String tag = str(req, "tag");
    if (name.isEmpty() || tag.isEmpty()) {
      return err("account needs 'name' and 'tag' (riot id parts, e.g. name=Player7 tag=Soe)");
    }
    final Optional<String> puuid = RiotApiClient.getPuuid(name, tag);
    if (puuid.isEmpty()) {
      return err("no account found for " + name + "#" + tag);
    }
    final JsonObject out = ok();
    out.addProperty("puuid", puuid.get());
    RiotApiClient.pause();
    RiotApiClient.getSummonerByPuuid(puuid.get())
        .ifPresent(s -> out.add("summoner", JsonParser.parseString(s)));
    return out;
  }

  private static JsonObject rank(final JsonObject req) {
    final String puuid = resolvePuuid(req);
    if (puuid == null) {
      return err("rank needs 'id' (Name#Tag or puuid), and the riot id must exist");
    }
    RiotApiClient.pause();
    final Optional<String> entries = RiotApiClient.getLeagueEntriesByPuuid(puuid);
    if (entries.isEmpty()) {
      return err("no ranked data returned");
    }
    final JsonObject out = ok();
    out.add("entries", JsonParser.parseString(entries.get()));
    return out;
  }

  private static JsonObject matches(final JsonObject req) {
    final String puuid = resolvePuuid(req);
    if (puuid == null) {
      return err("matches needs 'id' (Name#Tag or puuid), and the riot id must exist");
    }
    final int count = Math.min(req.has("count") ? req.get("count").getAsInt() : 10, 20);
    final Integer queue = req.has("queue") ? req.get("queue").getAsInt() : null;
    RiotApiClient.pause();
    final JsonArray ids = new JsonArray();
    RiotApiClient.getMatchIds(puuid, count, queue).forEach(ids::add);
    final JsonObject out = ok();
    out.add("match_ids", ids);
    out.addProperty("note", "use op=match or op=timeline with a matchId for details");
    return out;
  }

  /** Full match data or timeline: saved to a temp file (huge), path returned for Read/grep. */
  private static JsonObject match(final JsonObject req, final boolean timeline) throws Exception {
    final String matchId = str(req, "matchId");
    if (matchId.isEmpty()) {
      return err((timeline ? "timeline" : "match") + " needs 'matchId' (e.g. NA1_5271...)");
    }
    final Optional<String> raw = timeline
        ? RiotApiClient.getMatchTimeline(matchId)
        : RiotApiClient.getMatchData(matchId);
    if (raw.isEmpty()) {
      return err("no data returned for " + matchId + " (bad id or api error)");
    }
    final Path tmp = Files.createTempFile("league_" + (timeline ? "timeline_" : "match_"), ".json");
    Files.writeString(tmp, raw.get(), StandardCharsets.UTF_8);
    final JsonObject out = ok();
    out.addProperty("path", tmp.toAbsolutePath().toString());
    out.addProperty("note", "large JSON - Read with offset/limit or grep it, don't cat whole");
    if (!timeline) {
      try {
        final JsonObject info = JsonParser.parseString(raw.get())
            .getAsJsonObject().getAsJsonObject("info");
        out.addProperty("gameMode", info.has("gameMode") ? info.get("gameMode").getAsString() : "");
        out.addProperty("gameDurationSec",
            info.has("gameDuration") ? info.get("gameDuration").getAsInt() : 0);
        final JsonArray players = new JsonArray();
        for (final var pEl : info.getAsJsonArray("participants")) {
          final JsonObject p = pEl.getAsJsonObject();
          players.add(str(p, "riotIdGameName") + "#" + str(p, "riotIdTagline")
              + " (" + str(p, "championName") + ")");
        }
        out.add("players", players);
      } catch (final RuntimeException e) {
        logger.debug("lol match summary skipped: {}", e.toString());
        // summary is best-effort; the full file is what matters
      }
    }
    return out;
  }

  private static JsonObject build(final JsonObject req) {
    final String champInput = str(req, "champion");
    final String lane = str(req, "lane");
    if (champInput.isEmpty() || lane.isEmpty()) {
      return err("build needs 'champion' and 'lane' (top/jungle/middle/bottom/support)");
    }
    final String champId = DataDragon.championId(champInput);
    final String block = LolalyticsClient.fetchBuild(
        champId != null ? champId : champInput, lane);
    if (block == null || block.isBlank()) {
      return err("no lolalytics build data for " + champInput + " " + lane);
    }
    final JsonObject out = ok();
    out.addProperty("build", block);
    return out;
  }

  /** Current-patch item search by id or name substring - the source of truth for item names. */
  private static JsonObject item(final JsonObject req) {
    final String query = str(req, "query").toLowerCase(Locale.US);
    if (query.isEmpty()) {
      return err("item needs 'query' (item id or name substring)");
    }
    final Map<String, String> items = DataDragon.items();
    if (items.isEmpty()) {
      return err("item catalog unavailable (ddragon unreachable)");
    }
    final JsonArray matches = new JsonArray();
    for (final Map.Entry<String, String> e : items.entrySet()) {
      if (e.getKey().equals(query) || e.getValue().toLowerCase(Locale.US).contains(query)) {
        final JsonObject m = new JsonObject();
        m.addProperty("id", e.getKey());
        m.addProperty("name", e.getValue());
        matches.add(m);
        if (matches.size() >= 15) {
          break;
        }
      }
    }
    final JsonObject out = ok();
    out.addProperty("patch", DataDragon.version());
    out.add("matches", matches);
    if (matches.isEmpty()) {
      out.addProperty("note", "no current-patch item matches '" + query + "'");
    }
    return out;
  }

  /** Full champion detail (stats, spells, tips) from the current patch, saved to a temp file. */
  private static JsonObject champion(final JsonObject req) {
    final String input = str(req, "name");
    final String champId = DataDragon.championId(input);
    if (champId == null) {
      return err("unknown champion '" + input + "'");
    }
    final String url = "https://ddragon.leagueoflegends.com/cdn/" + DataDragon.version()
        + "/data/en_US/champion/" + champId + ".json";
    final java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
    try {
      final var resp = client.send(
          java.net.http.HttpRequest.newBuilder().uri(java.net.URI.create(url)).build(),
          java.net.http.HttpResponse.BodyHandlers.ofString());
      if (resp.statusCode() >= 400) {
        return err("champion fetch failed with HTTP " + resp.statusCode());
      }
      final Path tmp = Files.createTempFile("league_champion_", ".json");
      Files.writeString(tmp, resp.body(), StandardCharsets.UTF_8);
      final JsonObject out = ok();
      out.addProperty("champion", champId);
      out.addProperty("patch", DataDragon.version());
      out.addProperty("path", tmp.toAbsolutePath().toString());
      out.addProperty("note", "current-patch kit/stats JSON - Read or grep this file");
      return out;
    } catch (final Exception e) {
      logger.warn("lol champion fetch failed: {}", e.toString());
      return err("champion fetch failed: " + e.getMessage());
    }
  }

  private static JsonObject active(final JsonObject req) {
    final String puuid = resolvePuuid(req);
    if (puuid == null) {
      return err("active needs 'id' (Name#Tag or puuid), and the riot id must exist");
    }
    RiotApiClient.pause();
    final Optional<String> game = RiotApiClient.getActiveGame(puuid);
    final JsonObject out = ok();
    if (game.isEmpty()) {
      out.addProperty("in_game", false);
      out.addProperty("note", "not currently in a game (or spectator data unavailable)");
      return out;
    }
    out.addProperty("in_game", true);
    out.add("game", JsonParser.parseString(game.get()));
    return out;
  }

  private static JsonObject mastery(final JsonObject req) {
    final String puuid = resolvePuuid(req);
    if (puuid == null) {
      return err("mastery needs 'id' (Name#Tag or puuid), and the riot id must exist");
    }
    final int count = Math.min(req.has("count") ? req.get("count").getAsInt() : 10, 30);
    RiotApiClient.pause();
    final Optional<String> raw = RiotApiClient.getChampionMastery(puuid, count);
    if (raw.isEmpty()) {
      return err("no mastery data returned");
    }
    final JsonObject out = ok();
    out.add("mastery", JsonParser.parseString(raw.get()));
    return out;
  }

  private static String str(final JsonObject o, final String key) {
    return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString().trim() : "";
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
