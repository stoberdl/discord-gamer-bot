package com.projects.rivals;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;

/**
 * Renders the full 12-player scoreboard for one match, from the scraper's
 * {@code --match} output ({@code /api/matches/{match_uid}}).
 *
 * <p>Laid out like the in-game board: two team blocks, each sorted by kills,
 * every row leading with the hero icon and the player's rank badge. Custom
 * emoji do NOT render inside code blocks, so this deliberately uses emoji +
 * markdown rows rather than a monospace table - columns won't align to the
 * pixel, but the icons are the point.
 */
public final class RivalsScoreboard {

  private static final int COLOR_WIN = 0x2ecc71;
  private static final int COLOR_LOSS = 0xe74c3c;
  /** Discord caps an embed field at 1024 chars. */
  private static final int MAX_FIELD = 1024;

  private RivalsScoreboard() {}

  /**
   * Builds the scoreboard embed. {@code trackedUids} get their name bolded so
   * the crew stands out among the ten strangers; pass an empty set for none.
   */
  public static MessageEmbed build(final JsonObject detail, final Set<String> trackedUids) {
    return build(detail, trackedUids, java.util.Map.of());
  }

  /**
   * Same, with the per-player hero-pick win chance rendered on the RIGHT of each
   * row. Keyed by {@link #oddsKey} (uid, else {@code name:<handle>}); a player
   * absent from the map simply gets no number, so the row still renders.
   * All twelve players are normally present - the estimate comes from the global
   * hero table and needs no per-player lookup.
   */
  public static MessageEmbed build(final JsonObject detail, final Set<String> trackedUids,
      final java.util.Map<String, String> oddsByUid) {
    return build(detail, trackedUids, oddsByUid, null);
  }

  /**
   * Same, with a pager position ("Match 3 of 9") prefixed to the title so the
   * paged view says where you are without spending a whole embed field on it.
   */
  public static MessageEmbed build(final JsonObject detail, final Set<String> trackedUids,
      final java.util.Map<String, String> oddsByUid, final String position) {
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    splitTeams(detail, trackedUids, ours, theirs);
    return buildFrom(detail, trackedUids, oddsByUid, ours, theirs, position);
  }

  private static MessageEmbed buildFrom(final JsonObject detail,
      final Set<String> trackedUids, final java.util.Map<String, String> oddsByUid,
      final List<JsonObject> ours, final List<JsonObject> theirs, final String position) {

    final boolean won = !ours.isEmpty() && bool(ours.get(0), "is_win");
    final String mode = optString(detail, "mode");
    final int secs = optInt(detail, "duration_secs", 0);

    final StringBuilder title = new StringBuilder();
    if (position != null && !position.isBlank()) {
      title.append(position).append("  ·  ");
    }
    title.append(won ? "🟢 VICTORY" : "🔴 DEFEAT");
    if (!mode.isEmpty()) {
      title.append("  ·  ").append(mode);
    }
    // Where it was played. Stashed on the payload by the tracker from the
    // history row - the match-detail endpoints carry a map id but no name.
    final String map = optString(detail, "_map");
    if (!map.isEmpty()) {
      title.append("  ·  ").append(map);
    }
    if (secs > 0) {
      title.append("  ·  ").append(secs / 60).append('m').append(secs % 60).append('s');
    }

    // Timestamp is WHEN THE GAME WAS PLAYED, not when we posted it - matches can
    // surface hours after the fact, so Discord's "Today at HH:MM" on the post
    // time was actively misleading.
    final long played = optLong(detail, "timestamp", 0);
    final EmbedBuilder eb = new EmbedBuilder()
        .setTitle(title.toString())
        .setColor(won ? COLOR_WIN : COLOR_LOSS)
        .setTimestamp(played > 0 ? Instant.ofEpochSecond(played) : Instant.now());

    // Team expected win rate, same emoji+decimal style as the per-player number.
    final String team = oddsByUid.get("_team");
    final String ourLabel = (won ? "🏆 Your team" : "Your team")
        + (team != null ? "  ·  expected " + team : "");
    eb.addField(ourLabel, teamBlock(ours, trackedUids, oddsByUid), false);
    eb.addField(won ? "Enemy team" : "🏆 Enemy team",
        teamBlock(theirs, trackedUids, oddsByUid), false);

    final String source = optString(detail, "match_source");
    final StringBuilder footer = new StringBuilder(
        "tracker".equals(source) ? "tracker.gg" : "rivalsmeta");
    final String gameMode = optString(detail, "_mode_name");
    if (!gameMode.isEmpty()) {
      footer.append(" · ").append(gameMode);
    }
    final String replay = optString(detail, "replay_id");
    if (!replay.isEmpty()) {
      footer.append(" · replay ").append(replay);
    }
    eb.setFooter(footer.toString());
    return eb.build();
  }

  /**
   * Splits the roster into "ours" and "theirs" by camp. The tracked crew's camp
   * is ours; with nobody tracked in the lobby, the winning camp leads.
   * Package-private for tests.
   */
  static void splitTeams(final JsonObject detail, final Set<String> trackedUids,
      final List<JsonObject> ours, final List<JsonObject> theirs) {
    final JsonArray players = detail.has("players") && detail.get("players").isJsonArray()
        ? detail.getAsJsonArray("players") : new JsonArray();

    Integer ourCamp = null;
    for (final JsonElement el : players) {
      final JsonObject p = el.getAsJsonObject();
      if (trackedUids.contains(optString(p, "uid"))) {
        ourCamp = optInt(p, "camp", 0);
        break;
      }
    }
    if (ourCamp == null) {
      for (final JsonElement el : players) {
        final JsonObject p = el.getAsJsonObject();
        if (bool(p, "is_win")) {
          ourCamp = optInt(p, "camp", 0);
          break;
        }
      }
    }
    final int camp = ourCamp != null ? ourCamp : 0;
    for (final JsonElement el : players) {
      final JsonObject p = el.getAsJsonObject();
      (optInt(p, "camp", 0) == camp ? ours : theirs).add(p);
    }
    // Role order, like the in-game scoreboard, so the comp reads at a glance:
    // Tank (Vanguard) -> Damage (Duelist) -> Support (Strategist), kills within.
    final Comparator<JsonObject> byComp =
        Comparator.comparingInt((JsonObject p) -> roleRank(optString(p, "role")))
            .thenComparing(Comparator.comparingInt(
                (JsonObject p) -> optInt(p, "kills", 0)).reversed());
    ours.sort(byComp);
    theirs.sort(byComp);
  }

  /** Tank 0, Damage 1, Support 2, unknown last. Package-private for tests. */
  static int roleRank(final String role) {
    if (role == null) {
      return 3;
    }
    return switch (role.toLowerCase(java.util.Locale.ROOT)) {
      case "tank", "vanguard" -> 0;
      case "damage", "duelist", "dps" -> 1;
      case "support", "strategist", "healer" -> 2;
      default -> 3;
    };
  }

  /** One team's rows, clipped to Discord's field limit. Package-private for tests. */
  static String teamBlock(final List<JsonObject> team, final Set<String> trackedUids) {
    return teamBlock(team, trackedUids, java.util.Map.of());
  }

  static String teamBlock(final List<JsonObject> team, final Set<String> trackedUids,
      final java.util.Map<String, String> oddsByUid) {
    if (team.isEmpty()) {
      return "_no data_";
    }
    final StringBuilder sb = new StringBuilder();
    for (final JsonObject p : team) {
      final String row = playerRow(p, trackedUids.contains(optString(p, "uid")),
          oddsByUid.get(oddsKey(p)));
      if (sb.length() + row.length() + 1 > MAX_FIELD) {
        break;
      }
      sb.append(row).append('\n');
    }
    return sb.toString().stripTrailing();
  }

  /**
   * Odds lookup key: uid, else {@code name:<lowercased handle>}. Mirrors
   * RivalsMatchTracker.oddsKey - tracker.gg leaves strangers without a
   * rivalsmeta uid, and those rows still get a hero-pick number.
   * Package-private for tests.
   */
  static String oddsKey(final JsonObject p) {
    final String uid = optString(p, "uid");
    if (!uid.isEmpty()) {
      return uid;
    }
    final String name = optString(p, "name");
    return name.isEmpty() ? "" : "name:" + name.toLowerCase(java.util.Locale.ROOT);
  }

  static String playerRow(final JsonObject p, final boolean tracked) {
    return playerRow(p, tracked, null);
  }

  /**
   * {@code <hero><rank> **Name** 49/7/17 · 25.6k dmg <MVP>  <odds>}, with the
   * hero-pick win chance TRAILING the row. Healing only shows for players who
   * actually healed, so duelist rows stay short.
   *
   * <p>The odds sit on the right, and every one of the twelve players carries
   * one, so the column reads down the board as "who is winning their matchup" -
   * above 50% pulls the draft up, below drags it down. It used to lead the row
   * and only ever appeared for the tracked crew.
   * Package-private for tests.
   */
  static String playerRow(final JsonObject p, final boolean tracked, final String odds) {
    final StringBuilder sb = new StringBuilder();
    sb.append(RivalsHeroEmoji.tagFor(optInt(p, "hero_id", 0)));
    final int level = optInt(p, "level", 0);
    if (level > 0) {
      sb.append(RivalsRankEmoji.forLevel(level));
    }

    final String name = optString(p, "name");
    sb.append(tracked ? "**" + name + "**" : name);
    sb.append(" `").append(optInt(p, "kills", 0)).append('/')
        .append(optInt(p, "deaths", 0)).append('/')
        .append(optInt(p, "assists", 0)).append('`');

    final int dmg = optInt(p, "damage", 0);
    if (dmg > 0) {
      sb.append(" · ").append(compact(dmg)).append(" dmg");
    }
    final int heal = optInt(p, "heal", 0);
    if (heal > 0) {
      sb.append(" · ").append(compact(heal)).append(" heal");
    }
    // Final blows / solo kills ride along in the same /api/matches payload - no
    // extra request. In game these sit behind the expanded scoreboard.
    final int fb = optInt(p, "final_blows", 0);
    final int sk = optInt(p, "solo_kills", 0);
    if (fb > 0 || sk > 0) {
      sb.append(" · ").append(fb).append("fb");
      if (sk > 0) {
        sb.append('/').append(sk).append("sk");
      }
    }
    if (bool(p, "mvp")) {
      sb.append(' ').append(RivalsRankEmoji.mvp().stripTrailing());
    } else if (bool(p, "svp")) {
      sb.append(' ').append(RivalsRankEmoji.svp().stripTrailing());
    }
    // Hero-pick win chance, hard right - two spaces so it reads as its own
    // column rather than trailing off the stat line.
    if (odds != null && !odds.isBlank()) {
      sb.append("  ").append(odds);
    }
    return sb.toString().stripTrailing();
  }

  /** 25595 -> "25.6k", 805 -> "805". Package-private for tests. */
  static String compact(final int n) {
    if (n < 1000) {
      return Integer.toString(n);
    }
    final double k = n / 1000.0;
    return (k < 100 ? String.format("%.1f", k) : Long.toString(Math.round(k))) + "k";
  }

  private static boolean has(final JsonObject o, final String key) {
    return o.has(key) && !o.get(key).isJsonNull();
  }

  private static String optString(final JsonObject o, final String key) {
    return has(o, key) ? o.get(key).getAsString() : "";
  }

  private static int optInt(final JsonObject o, final String key, final int def) {
    return has(o, key) ? o.get(key).getAsInt() : def;
  }

  private static long optLong(final JsonObject o, final String key, final long def) {
    return has(o, key) ? o.get(key).getAsLong() : def;
  }

  private static boolean bool(final JsonObject o, final String key) {
    return has(o, key) && o.get(key).getAsBoolean();
  }
}
