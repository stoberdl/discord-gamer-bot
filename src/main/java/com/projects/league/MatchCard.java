package com.projects.league;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Renders a post-match analysis as Discord embeds: a player-first coaching card per tracked
 * player, then the game story and a 10-player scoreboard with AI scores.
 *
 *
 * <p>Claude writes tagged blocks ({@code @@PLAYER <name>} with {@code ## <emoji> <Label>}
 * sections, then {@code @@GAME} bullets); this class adds the header, stats and scoreboard.
 * {@link #build} returns an empty list when the analysis doesn't parse, so the caller can fall
 * back to the plain-text post.
 */
public final class MatchCard {
  private static final Logger logger = LoggerFactory.getLogger(MatchCard.class);

  static final String PLAYER_MARK = "@@PLAYER";
  static final String GAME_MARK = "@@GAME";
  /** Coach score adjustments: one "Name | Champion | +N | reason" line per player. */
  static final String SCORES_MARK = "@@SCORES";
  private static final java.util.regex.Pattern ADJUST_LINE = java.util.regex.Pattern.compile(
      "^[-*\\s]*([^|]*?)\\s*\\|\\s*([^|]+?)\\s*\\|\\s*([+-]?\\d+)\\s*(?:\\|\\s*(.*))?$");

  private static final Color WIN = new Color(0x2ECC71);
  private static final Color LOSS = new Color(0xE74C3C);
  private static final String BLANK = "\u200b";
  /** Headroom under Discord's 6000-char per-embed cap. */
  private static final int EMBED_BUDGET = 5800;
  private static final int FIELD_MAX = MessageEmbed.VALUE_MAX_LENGTH;
  public static final String BUILD_HINT = "react ⚔️ for build + skills";

  /** A tracked player's solo rank ("Emerald II" / "Unranked") and LP change (" +21 LP" or ""). */
  public record Tracked(String rank, String lp) {}

  record Section(String name, String body) {}

  record PlayerBlock(String name, String strip, String intro, List<Section> sections) {}

  /**
   * @param adjust the coach's score nudges keyed by {@link ImpactScore#champKey}, already
   *               clamped; empty when the analysis has no {@code @@SCORES} block
   */
  record Parsed(List<PlayerBlock> players, String game, Map<String, ImpactScore.Adjust> adjust) {}

  private MatchCard() {}

  // ── parsing ───────────────────────────────────────────────────────────────

  /** Splits Claude's tagged output into player blocks and the game block. */
  static Parsed parse(final String analysis) {
    final List<PlayerBlock> players = new ArrayList<>();
    final StringBuilder game = new StringBuilder();
    String name = null;
    String strip = null;
    StringBuilder intro = new StringBuilder();
    List<Section> sections = new ArrayList<>();
    String secName = null;
    StringBuilder secBody = new StringBuilder();
    boolean inGame = false;
    boolean inScores = false;
    final Map<String, ImpactScore.Adjust> adjust = new HashMap<>();

    for (final String raw : (analysis == null ? "" : analysis).split("\n", -1)) {
      final String line = raw.stripTrailing();
      final String t = line.strip().replace("**", "").startsWith("@@")
          ? line.strip().replace("**", "") : line.strip();
      if (t.regionMatches(true, 0, PLAYER_MARK, 0, PLAYER_MARK.length())
          || t.regionMatches(true, 0, GAME_MARK, 0, GAME_MARK.length())
          || t.regionMatches(true, 0, SCORES_MARK, 0, SCORES_MARK.length())) {
        if (name != null) {
          if (secName != null) {
            sections.add(new Section(secName, tidy(secBody.toString())));
          }
          players.add(new PlayerBlock(name, strip, tidy(intro.toString()), sections));
        }
        name = null;
        strip = null;
        intro = new StringBuilder();
        sections = new ArrayList<>();
        secName = null;
        secBody = new StringBuilder();
        inGame = t.regionMatches(true, 0, GAME_MARK, 0, GAME_MARK.length());
        inScores = t.regionMatches(true, 0, SCORES_MARK, 0, SCORES_MARK.length());
        if (!inGame && !inScores) {
          name = t.substring(PLAYER_MARK.length()).replaceAll("^[\\s:\\-]+", "").strip();
        }
        continue;
      }
      if (inScores) {
        final java.util.regex.Matcher m = ADJUST_LINE.matcher(t.replace("**", ""));
        if (m.matches()) {
          final String reason = m.group(4) == null ? "" : m.group(4).strip();
          adjust.put(ImpactScore.champKey(m.group(2)), new ImpactScore.Adjust(
              ImpactScore.clampAdjust(Integer.parseInt(m.group(3).replace("+", ""))), reason));
        }
        continue;
      }
      if (inGame) {
        if (!t.startsWith("#") || t.startsWith("-#")) {
          game.append(line).append('\n');
        }
        continue;
      }
      if (name == null) {
        continue; // preamble before the first block
      }
      if (t.startsWith("## ") || t.startsWith("### ")) {
        if (secName != null) {
          sections.add(new Section(secName, tidy(secBody.toString())));
        }
        secName = t.replaceFirst("^#+\\s*", "").replace("**", "").strip();
        secBody = new StringBuilder();
        continue;
      }
      if (secName == null) {
        if (strip == null && t.startsWith("-# ")) {
          strip = t.substring(3).strip();
        } else if (!t.isEmpty()) {
          intro.append(line).append('\n');
        }
        continue;
      }
      secBody.append(line).append('\n');
    }
    if (name != null) {
      if (secName != null) {
        sections.add(new Section(secName, tidy(secBody.toString())));
      }
      players.add(new PlayerBlock(name, strip, tidy(intro.toString()), sections));
    }
    players.removeIf(p -> p.name().isEmpty());
    return new Parsed(players, tidy(game.toString()), adjust);
  }

  /**
   * Bare player blocks for a no-coaching card: one {@code @@PLAYER} line per tracked player,
   * names given as "Name" or "Name (Champion)".
   */
  static String scoreOnlyAnalysis(final List<String> trackedNames) {
    final StringBuilder sb = new StringBuilder();
    for (final String n : trackedNames) {
      final String name = n.replaceFirst("\\s*\\([^)]*\\)\\s*$", "").replaceFirst("#.*$", "")
          .strip();
      if (!name.isEmpty()) {
        sb.append(PLAYER_MARK).append(' ').append(name).append('\n');
      }
    }
    return sb.toString();
  }

  /** Trims and collapses blank-line runs. */
  private static String tidy(final String s) {
    return s.strip().replaceAll("\n{3,}", "\n\n");
  }

  // ── rendering ─────────────────────────────────────────────────────────────

  /**
   * Builds the card embeds (one per message). Empty when the analysis has no parseable
   * player block or rendering fails.
   *
   * @param trackedByPuuid tracked participants' rank info, keyed by PUUID
   * @param lobbyAvg       lobby average rank, or null
   */
  public static List<MessageEmbed> build(final String matchDataJson, final String timelineJson,
      final String analysis, final Map<String, Tracked> trackedByPuuid, final String lobbyAvg) {
    try {
      final Parsed parsed = parse(analysis);
      if (parsed.players().isEmpty()) {
        logger.warn("[LEAGUE] card: no {} blocks in analysis", PLAYER_MARK);
        return List.of();
      }
      final JsonObject info = JsonParser.parseString(matchDataJson)
          .getAsJsonObject().getAsJsonObject("info");
      final Map<Integer, JsonObject> byId = MatchDigest.participantsById(matchDataJson);
      final Map<String, Integer> scores = new HashMap<>();
      for (final ImpactScore.PlayerScore s : ImpactScore.adjusted(
          ImpactScore.scoreAll(matchDataJson, timelineJson), parsed.adjust())) {
        scores.put(scoreKey(s.name(), s.champion()), s.score());
      }

      final List<JsonObject> tracked = new ArrayList<>();
      for (final JsonObject p : byId.values()) {
        if (trackedByPuuid.containsKey(str(p, "puuid"))) {
          tracked.add(p);
        }
      }

      final int dur = intOf(info, "gameDuration");
      final String queue = LeagueMatchTracker.queueName(intOf(info, "queueId"),
          str(info, "gameMode"));
      final String length = dur / 60 + ":" + String.format("%02d", dur % 60);

      final List<EmbedBuilder> embeds = new ArrayList<>();
      for (final PlayerBlock block : parsed.players()) {
        final JsonObject p = findParticipant(tracked, byId, block.name());
        embeds.add(playerEmbed(block, p, info, byId, scores, trackedByPuuid, queue, length,
            lobbyAvg));
      }

      // the game story + scoreboard ride on the last card if they fit, else get their own
      final List<String[]> gameFields = new ArrayList<>();
      if (!parsed.game().isEmpty()) {
        gameFields.add(new String[] {"📖 The game", parsed.game(), "0"});
      }
      gameFields.addAll(boards(byId, info, tracked, scores));
      if (!gameFields.isEmpty()) {
        final EmbedBuilder last = embeds.get(embeds.size() - 1);
        final int extra = gameFields.stream().mapToInt(f -> f[0].length() + f[1].length()).sum();
        final EmbedBuilder target;
        if (embeds.size() == 1 && last.length() + extra < EMBED_BUDGET) {
          target = last;
        } else {
          final boolean anyWin = !tracked.isEmpty() && bool(tracked.get(0), "win");
          target = new EmbedBuilder().setColor(anyWin ? WIN : LOSS);
          if (lobbyAvg != null && embeds.size() > 1) {
            target.setFooter("Lobby avg " + lobbyAvg);
          }
          embeds.add(target);
        }
        for (final String[] f : gameFields) {
          addSplit(target, f[0], f[1], "1".equals(f[2]));
        }
      }

      final List<MessageEmbed> out = new ArrayList<>();
      for (final EmbedBuilder eb : embeds) {
        out.add(eb.build());
      }
      return out;
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] card render failed, falling back to text", e);
      return List.of();
    }
  }

  private static EmbedBuilder playerEmbed(final PlayerBlock block, final JsonObject p,
      final JsonObject info, final Map<Integer, JsonObject> byId,
      final Map<String, Integer> scores, final Map<String, Tracked> trackedByPuuid,
      final String queue, final String length, final String lobbyAvg) {
    final EmbedBuilder eb = new EmbedBuilder();
    if (p == null) {
      eb.setColor(new Color(0x5865F2)).setAuthor(queue + " · " + length).setTitle(block.name());
    } else {
      final boolean win = bool(p, "win");
      final Tracked t = trackedByPuuid.getOrDefault(str(p, "puuid"), new Tracked(null, ""));
      final StringBuilder author = new StringBuilder(win ? "WIN" : "LOSS").append(" · ")
          .append(queue);
      if (t.lp() != null && !t.lp().isBlank()) {
        author.append(" · ").append(t.lp().strip().replace("-", "−"));
      }
      author.append(" · ").append(length);
      if (lobbyAvg != null) {
        author.append(" · Lobby avg ").append(lobbyAvg);
      }
      final StringBuilder title = new StringBuilder(str(p, "riotIdGameName"))
          .append(" · ").append(championName(str(p, "championName")));
      final String role = roleName(str(p, "teamPosition"));
      if (!role.isEmpty()) {
        title.append(" · ").append(role);
      }
      if (t.rank() != null) {
        title.append(" · ").append(t.rank());
      }
      eb.setColor(win ? WIN : LOSS).setAuthor(author.toString()).setTitle(title.toString());

      final StringBuilder desc = new StringBuilder();
      final Integer score = scores.get(scoreKey(str(p, "riotIdGameName"), str(p, "championName")));
      if (score != null) {
        final String tag = ImpactScore.scoreTag(score);
        desc.append(tag.startsWith("**") ? tag : tag + " **" + score + "**").append("  ·  ");
      }
      desc.append(statLine(p, info, byId));
      if (block.strip() != null && !block.strip().isEmpty()) {
        desc.append("\n-# ").append(block.strip());
      }
      if (!block.intro().isEmpty()) {
        desc.append("\n\n").append(block.intro());
      }
      eb.setDescription(desc.toString());
    }
    for (final Section s : block.sections()) {
      addSplit(eb, s.name(), s.body(), false);
    }
    return eb;
  }

  /** "**5/4/2**  ·  12k dmg (17%)  ·  19% KP  ·  7.3 cs/min" (cs/min skipped for supports). */
  static String statLine(final JsonObject p, final JsonObject info,
      final Map<Integer, JsonObject> byId) {
    final int team = intOf(p, "teamId");
    long teamDmg = 0;
    int teamKills = 0;
    for (final JsonObject o : byId.values()) {
      if (intOf(o, "teamId") == team) {
        teamDmg += intOf(o, "totalDamageDealtToChampions");
        teamKills += intOf(o, "kills");
      }
    }
    final int k = intOf(p, "kills");
    final int a = intOf(p, "assists");
    final int dmg = intOf(p, "totalDamageDealtToChampions");
    final StringBuilder sb = new StringBuilder("**").append(k).append('/')
        .append(intOf(p, "deaths")).append('/').append(a).append("**");
    sb.append("  ·  ").append(Math.round(dmg / 1000.0)).append("k dmg");
    if (teamDmg > 0) {
      sb.append(" (").append(Math.round(100.0 * dmg / teamDmg)).append("%)");
    }
    if (teamKills > 0) {
      sb.append("  ·  ").append(Math.round(100.0 * (k + a) / teamKills)).append("% KP");
    }
    final double minutes = Math.max(1, intOf(info, "gameDuration")) / 60.0;
    if (!"UTILITY".equals(str(p, "teamPosition"))) {
      final int cs = intOf(p, "totalMinionsKilled") + intOf(p, "neutralMinionsKilled");
      sb.append("  ·  ").append(String.format(Locale.US, "%.1f", cs / minutes)).append(" cs/min");
    }
    return sb.toString();
  }

  /**
   * The two team columns: AI score emoji, champion, K/D/A; tracked players bold with ◀ and a
   * 💀 on the lowest score in the lobby. Labels say Your team / Enemy unless tracked players
   * were on both sides (customs), then Blue / Red. Empty for non-5v5 layouts.
   */
  static List<String[]> boards(final Map<Integer, JsonObject> byId, final JsonObject info,
      final List<JsonObject> tracked, final Map<String, Integer> scores) {
    final Map<Integer, List<JsonObject>> teams = new java.util.LinkedHashMap<>();
    for (final JsonObject p : byId.values()) {
      teams.computeIfAbsent(intOf(p, "teamId"), x -> new ArrayList<>()).add(p);
    }
    if (teams.size() != 2 || !teams.containsKey(100) || !teams.containsKey(200)) {
      return List.of();
    }
    final java.util.Set<Integer> trackedTeams = new java.util.HashSet<>();
    final java.util.Set<String> trackedPuuids = new java.util.HashSet<>();
    for (final JsonObject p : tracked) {
      trackedTeams.add(intOf(p, "teamId"));
      trackedPuuids.add(str(p, "puuid"));
    }
    final boolean bothSides = trackedTeams.size() > 1;
    final int mine = tracked.isEmpty() ? 100 : intOf(tracked.get(0), "teamId");

    String worst = null;
    int worstScore = Integer.MAX_VALUE;
    for (final JsonObject p : byId.values()) {
      final Integer s = scores.get(scoreKey(str(p, "riotIdGameName"), str(p, "championName")));
      if (s != null && s < worstScore) {
        worstScore = s;
        worst = str(p, "puuid");
      }
    }

    final List<String[]> out = new ArrayList<>();
    for (final int teamId : new int[] {mine, mine == 100 ? 200 : 100}) {
      final List<JsonObject> members = teams.get(teamId);
      final boolean won = !members.isEmpty() && bool(members.get(0), "win");
      final String side = teamId == 100 ? "🟦 " : "🟥 ";
      final String who = bothSides || tracked.isEmpty()
          ? (teamId == 100 ? "Blue" : "Red") : (teamId == mine ? "Your team" : "Enemy");
      final StringBuilder sb = new StringBuilder();
      for (final JsonObject p : members) {
        final Integer s = scores.get(scoreKey(str(p, "riotIdGameName"), str(p, "championName")));
        if (s != null) {
          sb.append(ImpactScore.scoreTag(s)).append(' ');
        }
        final String champ = championName(str(p, "championName"));
        final String kda = "`" + intOf(p, "kills") + "/" + intOf(p, "deaths") + "/"
            + intOf(p, "assists") + "`";
        if (trackedPuuids.contains(str(p, "puuid"))) {
          sb.append("**").append(champ).append("** ").append(kda).append(" ◀");
        } else {
          sb.append(champ).append(' ').append(kda);
        }
        if (str(p, "puuid").equals(worst)) {
          sb.append(" 💀");
        }
        sb.append('\n');
      }
      out.add(new String[] {side + who + " · " + (won ? "won" : "lost"),
          sb.toString().strip(), "1"});
    }
    return out;
  }

  /** Adds a field, splitting values over 1024 chars on line breaks into continuation fields. */
  private static void addSplit(final EmbedBuilder eb, final String name, final String value,
      final boolean inline) {
    String rest = value == null || value.isBlank() ? BLANK : value;
    String fieldName = name.length() > MessageEmbed.TITLE_MAX_LENGTH
        ? name.substring(0, MessageEmbed.TITLE_MAX_LENGTH) : name;
    while (rest.length() > FIELD_MAX) {
      int cut = rest.lastIndexOf('\n', FIELD_MAX);
      if (cut <= 0) {
        cut = rest.lastIndexOf(' ', FIELD_MAX);
      }
      if (cut <= 0) {
        cut = FIELD_MAX;
      }
      eb.addField(fieldName, rest.substring(0, cut).strip(), inline);
      rest = rest.substring(cut).strip();
      fieldName = BLANK;
    }
    eb.addField(fieldName, rest, inline);
  }

  static JsonObject findParticipant(final List<JsonObject> tracked,
      final Map<Integer, JsonObject> byId, final String blockName) {
    final String want = blockName.toLowerCase(Locale.US);
    for (final List<JsonObject> pool : List.of(tracked, new ArrayList<>(byId.values()))) {
      for (final JsonObject p : pool) {
        if (str(p, "riotIdGameName").equalsIgnoreCase(blockName)) {
          return p;
        }
      }
      for (final JsonObject p : pool) {
        final String n = str(p, "riotIdGameName").toLowerCase(Locale.US);
        if (!n.isEmpty() && (want.contains(n) || n.contains(want))) {
          return p;
        }
      }
    }
    return null;
  }

  // ── game flow (prompt input) ──────────────────────────────────────────────

  /**
   * Programmatic game-flow block for the prompt: team gold lead every 5 minutes and its peaks,
   * kills by phase, and every big fight (4+ kills, gaps under 25s) with its winner. Gives the
   * "How it went" bullet real numbers instead of eyeballed ones. Empty for non-CLASSIC modes or
   * without a timeline.
   */
  public static String gameFlow(final String matchDataJson, final String timelineJson) {
    try {
      final JsonObject info = JsonParser.parseString(matchDataJson)
          .getAsJsonObject().getAsJsonObject("info");
      final JsonArray frames = MatchDigest.timelineFrames(timelineJson);
      if (frames == null || !"CLASSIC".equals(str(info, "gameMode"))) {
        return "";
      }
      final Map<Integer, JsonObject> byId = MatchDigest.participantsById(matchDataJson);
      final StringBuilder gold = new StringBuilder();
      int peakBlue = 0;
      int peakBlueMin = 0;
      int peakRed = 0;
      int peakRedMin = 0;
      final List<long[]> kills = new ArrayList<>(); // [ms, victim team]
      for (final JsonElement fe : frames) {
        final JsonObject f = fe.getAsJsonObject();
        final int minute = (int) (f.get("timestamp").getAsLong() / 60000);
        int lead = 0;
        for (final Map.Entry<String, JsonElement> e
            : f.getAsJsonObject("participantFrames").entrySet()) {
          final JsonObject p = byId.get(Integer.parseInt(e.getKey()));
          final int g = intOf(e.getValue().getAsJsonObject(), "totalGold");
          lead += p != null && intOf(p, "teamId") == 200 ? -g : g;
        }
        if (lead > peakBlue) {
          peakBlue = lead;
          peakBlueMin = minute;
        }
        if (-lead > peakRed) {
          peakRed = -lead;
          peakRedMin = minute;
        }
        if (minute > 0 && minute % 5 == 0) {
          gold.append(gold.length() > 0 ? " · " : "").append(minute).append(":00 ")
              .append(leadText(lead));
        }
        final JsonArray events = f.getAsJsonArray("events");
        if (events != null) {
          for (final JsonElement ee : events) {
            final JsonObject e = ee.getAsJsonObject();
            if ("CHAMPION_KILL".equals(str(e, "type"))) {
              final JsonObject victim = byId.get(intOf(e, "victimId"));
              kills.add(new long[] {e.get("timestamp").getAsLong(),
                  victim == null ? 0 : intOf(victim, "teamId")});
            }
          }
        }
      }

      final StringBuilder sb = new StringBuilder("GAME FLOW (computed; team gold lead, "
          + "+ = blue ahead):\n");
      sb.append("gold lead: ").append(gold).append('\n');
      sb.append("peak leads: blue +").append(peakBlue).append(" at ").append(peakBlueMin)
          .append(":00 · red +").append(peakRed).append(" at ").append(peakRedMin)
          .append(":00\n");
      final int[][] phases = {{0, 14}, {14, 25}, {25, Integer.MAX_VALUE}};
      sb.append("kills by phase (blue-red):");
      for (final int[] ph : phases) {
        int b = 0;
        int r = 0;
        for (final long[] k : kills) {
          final long min = k[0] / 60000;
          if (min >= ph[0] && min < ph[1]) {
            if (k[1] == 200) {
              b++;
            } else {
              r++;
            }
          }
        }
        sb.append(' ').append(ph[1] == Integer.MAX_VALUE ? ph[0] + "+" : ph[0] + "-" + ph[1])
            .append(": ").append(b).append('-').append(r);
      }
      sb.append('\n');

      final List<String> fights = new ArrayList<>();
      int blueWins = 0;
      int redWins = 0;
      int i = 0;
      while (i < kills.size()) {
        int j = i + 1;
        while (j < kills.size() && kills.get(j)[0] - kills.get(j - 1)[0] <= 25_000) {
          j++;
        }
        if (j - i >= 4) {
          int b = 0;
          int r = 0;
          for (int x = i; x < j; x++) {
            if (kills.get(x)[1] == 200) {
              b++;
            } else {
              r++;
            }
          }
          final String winner = b > r ? "blue" : r > b ? "red" : "even";
          if (b > r) {
            blueWins++;
          } else if (r > b) {
            redWins++;
          }
          fights.add(MatchDigest.mmss(kills.get(i)[0]) + " " + winner + " " + Math.max(b, r)
              + "-" + Math.min(b, r));
        }
        i = j;
      }
      sb.append("big fights (4+ kills; blue won ").append(blueWins).append(", red won ")
          .append(redWins).append("): ")
          .append(fights.isEmpty() ? "none" : String.join(" · ", fights)).append('\n');
      return sb.toString();
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] game flow failed", e);
      return "";
    }
  }

  private static String leadText(final int lead) {
    return (lead >= 0 ? "blue +" : "red +") + Math.abs(lead);
  }

  // ── names + helpers ───────────────────────────────────────────────────────

  private static final Map<String, String> CHAMP_NAMES = Map.ofEntries(
      Map.entry("MonkeyKing", "Wukong"), Map.entry("Kaisa", "Kai'Sa"),
      Map.entry("Velkoz", "Vel'Koz"), Map.entry("Khazix", "Kha'Zix"),
      Map.entry("Chogath", "Cho'Gath"), Map.entry("KogMaw", "Kog'Maw"),
      Map.entry("RekSai", "Rek'Sai"), Map.entry("Belveth", "Bel'Veth"),
      Map.entry("KSante", "K'Sante"), Map.entry("DrMundo", "Dr. Mundo"),
      Map.entry("FiddleSticks", "Fiddlesticks"), Map.entry("Nunu", "Nunu"),
      Map.entry("Leblanc", "LeBlanc"), Map.entry("RenataGlasc", "Renata"));

  /** Riot API championName -> display name ("MissFortune" -> "Miss Fortune"). */
  static String championName(final String api) {
    final String known = CHAMP_NAMES.get(api);
    if (known != null) {
      return known;
    }
    return api.replaceAll("(?<=[a-z])(?=[A-Z])", " ");
  }

  static String roleName(final String pos) {
    return switch (pos) {
      case "TOP" -> "Top";
      case "JUNGLE" -> "Jungle";
      case "MIDDLE" -> "Mid";
      case "BOTTOM" -> "Bot";
      case "UTILITY" -> "Support";
      default -> "";
    };
  }

  static String scoreKey(final String name, final String champion) {
    return name + "\u0000" + champion;
  }

  static String str(final JsonObject o, final String key) {
    return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
  }

  static int intOf(final JsonObject o, final String key) {
    return o != null && o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsInt() : 0;
  }

  static boolean bool(final JsonObject o, final String key) {
    return o != null && o.has(key) && o.get(key).isJsonPrimitive() && o.get(key).getAsBoolean();
  }
}
