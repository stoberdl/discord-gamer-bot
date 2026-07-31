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

  
  public static MessageEmbed build(final JsonObject detail, final Set<String> trackedUids,
      final java.util.Map<String, String> oddsByUid) {
    final List<JsonObject> ours = new ArrayList<>();
    final List<JsonObject> theirs = new ArrayList<>();
    splitTeams(detail, trackedUids, ours, theirs);
    return buildFrom(detail, trackedUids, oddsByUid, ours, theirs);
  }

  private static MessageEmbed buildFrom(final JsonObject detail,
      final Set<String> trackedUids, final java.util.Map<String, String> oddsByUid,
      final List<JsonObject> ours, final List<JsonObject> theirs) {

    final boolean won = !ours.isEmpty() && bool(ours.get(0), "is_win");
    final String mode = optString(detail, "mode");
    final int secs = optInt(detail, "duration_secs", 0);

    final StringBuilder title = new StringBuilder(won ? "🟢 VICTORY" : "🔴 DEFEAT");
    if (!mode.isEmpty()) {
      title.append("  ·  ").append(mode);
    }
    if (secs > 0) {
      title.append("  ·  ").append(secs / 60).append('m').append(secs % 60).append('s');
    }

    final EmbedBuilder eb = new EmbedBuilder()
        .setTitle(title.toString())
        .setColor(won ? COLOR_WIN : COLOR_LOSS)
        .setTimestamp(Instant.now());

    eb.addField(won ? "🏆 Your team" : "Your team",
        teamBlock(ours, trackedUids, oddsByUid), false);
    eb.addField(won ? "Enemy team" : "🏆 Enemy team",
        teamBlock(theirs, trackedUids, oddsByUid), false);

    final String replay = optString(detail, "replay_id");
    final StringBuilder footer = new StringBuilder("rivalsmeta");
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
    final Comparator<JsonObject> byKills =
        Comparator.comparingInt((JsonObject p) -> optInt(p, "kills", 0)).reversed();
    ours.sort(byKills);
    theirs.sort(byKills);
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
          oddsByUid.get(optString(p, "uid")));
      if (sb.length() + row.length() + 1 > MAX_FIELD) {
        break;
      }
      sb.append(row).append('\n');
    }
    return sb.toString().stripTrailing();
  }

  static String playerRow(final JsonObject p, final boolean tracked) {
    return playerRow(p, tracked, null);
  }

  
  static String playerRow(final JsonObject p, final boolean tracked, final String odds) {
    final StringBuilder sb = new StringBuilder();
    if (odds != null && !odds.isBlank()) {
      sb.append(odds).append(' ');
    }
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
    if (bool(p, "mvp")) {
      sb.append(' ').append(RivalsRankEmoji.mvp().stripTrailing());
    } else if (bool(p, "svp")) {
      sb.append(' ').append(RivalsRankEmoji.svp().stripTrailing());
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

  private static boolean bool(final JsonObject o, final String key) {
    return has(o, key) && o.get(key).getAsBoolean();
  }
}
