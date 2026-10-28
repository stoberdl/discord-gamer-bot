package com.projects.gameserver;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;

/**
 * The live world briefing for chat in #enshrouded: the host's {@code GET
 * /game/context?format=text} (about a screen of plain text written for an LLM prompt: flame level,
 * who's online and where, this session's unlocks, crafters, stations, safe/deadly regions,
 * storage). Follow-up questions go through the {@code ens game} bridge op.
 *
 */
public final class EnshroudedGameContext {
  private static final Logger logger = LoggerFactory.getLogger(EnshroudedGameContext.class);
  private static final long FRESH_MS = 30_000;
  // A briefing older than this is worse than none: who's online and where would be wrong.
  private static final long STALE_MS = 10 * 60_000;

  static Path playersFile = Path.of("data", "enshrouded_players.json");

  private static String text;
  private static long fetchedAt;
  private static long triedAt;

  private EnshroudedGameContext() {}

  /** True for #enshrouded and threads under it. */
  public static boolean isGameChannel(final MessageChannel channel) {
    final String name =
        channel instanceof ThreadChannel t ? t.getParentChannel().getName() : channel.getName();
    return name.toLowerCase().contains(EnshroudedStatusMonitor.CHANNEL_NAME);
  }

  /** The prompt block, or null when the host has nothing usable (chat goes on without it). */
  public static String block() {
    final String b = briefing();
    if (b == null) {
      return null;
    }
    return "## Enshrouded world (live from our server)\n"
        + b
        + crew()
        + "\nFor anything deeper (recipes and what they need, do we have X in storage, what's in the"
        + " smelter/kilns, nearest"
        + " ore/place to a player, zones, past sessions) use `discord ens game` - see the"
        + " ENSHROUDED WORLD DATA section of your instructions.";
  }

  /** "Who's who" lines from {@link #playersFile}; empty when the file is missing or broken. */
  static String crew() {
    try {
      final JsonObject root =
          JsonParser.parseString(Files.readString(playersFile)).getAsJsonObject();
      final StringBuilder sb = new StringBuilder();
      for (final JsonElement e : root.getAsJsonArray("players")) {
        final JsonObject p = e.getAsJsonObject();
        sb.append("\n- ").append(p.get("discord").getAsString())
            .append(" (<@").append(p.get("discordId").getAsString()).append(">");
        if (p.has("aka") && !p.getAsJsonArray("aka").isEmpty()) {
          final StringBuilder aka = new StringBuilder();
          p.getAsJsonArray("aka").forEach(a -> aka.append(aka.length() == 0 ? "" : ", ")
              .append(a.getAsString()));
          sb.append(", aka ").append(aka);
        }
        sb.append(") plays as ").append(p.has("inGame") && !p.get("inGame").isJsonNull()
            ? "\"" + p.get("inGame").getAsString() + "\""
            : "an unknown name (an online player not listed here is probably them)");
      }
      return sb.length() == 0 ? "" : "\nWho's who (use the in-game name as player= for \"me\"/"
          + "\"near me\"):" + sb;
    } catch (final Exception e) {
      logger.warn("Enshrouded who's-who section failed: {}", e.toString());
      return "";
    }
  }

  static synchronized String briefing() {
    final long now = System.currentTimeMillis();
    if (text != null && now - fetchedAt < FRESH_MS) {
      return text;
    }
    // Host down: don't add a 10 s timeout to every message, retry at most every 30 s.
    if (now - triedAt >= FRESH_MS) {
      triedAt = now;
      if (EnshroudedApi.configured()) {
        final EnshroudedApi.Reply r = EnshroudedApi.game("context", Map.of("format", "text"));
        if (r.ok() && !r.body().isBlank()) {
          text = r.body().trim();
          fetchedAt = now;
          return text;
        }
      }
    }
    return text != null && now - fetchedAt < STALE_MS ? text : null;
  }

  // Tests reset the cache between cases.
  static synchronized void reset() {
    text = null;
    fetchedAt = 0;
    triedAt = 0;
  }
}
