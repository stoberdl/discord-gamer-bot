package com.projects.readycheck;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.emoji.RichCustomEmoji;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class GrindTheme {
  private static final Logger logger = LoggerFactory.getLogger(GrindTheme.class);

  
  public record Theme(String title, Map<String, String> emojiNamesByUserId) {}

  private static final String ISLAND2 = "100000000000000001";
  private static final String MEMBER3 = "100000000000000023";
  private static final String Player7 = "100000000000000018";

  /** Channel name (lowercase) -> theme. */
  private static final Map<String, Theme> THEMES = Map.of(
      "marvel-rivals", new Theme("🦸 Rivals Grind", Map.of(
          ISLAND2, "blackpanther",
          MEMBER3, "emmafrost",
          Player7, "magik")),
      "apex", new Theme("🏹 Apex Grind", Map.of()),
      "destiny", new Theme("👻 Destiny Grind", Map.of()),
      "league", new Theme("⚔️ League Grind", Map.of()),
      "overwatch", new Theme("🧡 Overwatch Grind", Map.of()),
      "wow-mplus", new Theme("🗝️ M+ Grind", Map.of()));

  /** guildId -> (lowercase emoji name -> formatted mention). Populated lazily. */
  private static final Map<String, Map<String, String>> EMOJI_CACHE = new ConcurrentHashMap<>();

  private GrindTheme() {}

  /** Returns the theme for the given channel id, or null if the channel is not themed. */
  public static Theme forChannel(final Guild guild, final String channelId) {
    if (guild == null || channelId == null) {
      return null;
    }
    final TextChannel channel = guild.getTextChannelById(channelId);
    if (channel == null) {
      return null;
    }
    return THEMES.get(channel.getName().toLowerCase());
  }

  /**
   * Returns the formatted custom emoji for this user in this channel (e.g. {@code <a:magik:123>}),
   * or an empty string when the channel is not themed, the user has no mapping, or the emoji is
   * not uploaded to the guild.
   */
  public static String emojiFor(final Guild guild, final String channelId, final String userId) {
    final Theme theme = forChannel(guild, channelId);
    if (theme == null) {
      return "";
    }
    final String emojiName = theme.emojiNamesByUserId().get(userId);
    if (emojiName == null) {
      return "";
    }
    final String formatted = emojiCache(guild).get(emojiName.toLowerCase());
    if (formatted == null) {
      logger.debug("[THEME] emoji :{}: not uploaded in {}", emojiName, guild.getName());
      return "";
    }
    return formatted;
  }

  /** Clears the cached emoji lookup for a guild so newly uploaded emojis are picked up. */
  public static void invalidate(final String guildId) {
    EMOJI_CACHE.remove(guildId);
  }

  private static Map<String, String> emojiCache(final Guild guild) {
    return EMOJI_CACHE.computeIfAbsent(guild.getId(), id -> {
      final Map<String, String> byName = new ConcurrentHashMap<>();
      try {
        final List<RichCustomEmoji> emojis = guild.retrieveEmojis().complete();
        for (final RichCustomEmoji e : emojis) {
          byName.put(e.getName().toLowerCase(), e.getFormatted());
        }
      } catch (final Exception e) {
        logger.debug("[THEME] emoji lookup failed: {}", e.getMessage());
      }
      return byName;
    });
  }
}
