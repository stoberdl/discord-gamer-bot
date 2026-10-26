package com.projects.readycheck;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.emoji.ApplicationEmoji;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Per-channel themed overrides for the GRIND category.
 *
 * <p>Themes are keyed by channel NAME (not id) so no channel ids need hardcoding. Each theme has a
 * fallback unicode emoji, an optional custom "icon" emoji name (a game logo, shown in the embed
 * title in place of the fallback when uploaded), and per-user custom emoji names shown next to a
 * member's name. Custom emoji names are resolved against the guild's uploaded emojis at render
 * time (see {@link #titleFor} / {@link #emojiFor}). If an emoji has not been uploaded, or was
 * deleted and re-uploaded under a new id, rendering silently falls back (to the unicode emoji, or
 * to no emoji) - it never renders a broken {@code <:name:0>} token.
 *
 * <p>The eight {@code grind_*} custom emojis referenced below are uploaded as the bot's own
 * application emojis (not guild emojis), so they resolve the same in every guild:
 * grind_blackpanther, grind_emmafrost, grind_magik, grind_apex, grind_destiny, grind_league,
 * grind_overwatch, grind_wow.
 */
public final class GrindTheme {
  private static final Logger logger = LoggerFactory.getLogger(GrindTheme.class);

  /**
   * A themed channel: a title, a fallback unicode emoji, an optional custom icon emoji name, and
   * per-user emoji names.
   */
  public record Theme(
      String title,
      String fallbackEmoji,
      String iconEmojiName,
      Map<String, String> emojiNamesByUserId) {}

  private static final String SIXTEAR = "100000000000000023";  private static final String MEMBER3 = "100000000000000018";  private static final String OWNER = "100000000000000001";
  /** Channel name (lowercase) -> theme. */
  private static final Map<String, Theme> THEMES = Map.of(
      "marvel-rivals", new Theme("Rivals Grind", "🦸", null, Map.of(
          SIXTEAR, "grind_blackpanther",
          MEMBER3, "grind_emmafrost",
          OWNER, "grind_magik")),
      "apex", new Theme("Apex Grind", "🏹", "grind_apex", Map.of()),
      "destiny", new Theme("Destiny Grind", "👻", "grind_destiny", Map.of()),
      "league", new Theme("League Grind", "⚔️", "grind_league", Map.of()),
      "overwatch", new Theme("Overwatch Grind", "🧡", "grind_overwatch", Map.of()),
      "wow-mplus", new Theme("M+ Grind", "🗝️", "grind_wow", Map.of()));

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
    return THEMES.get(com.projects.util.ChannelNames.core(channel.getName()));
  }

  /**
   * Returns the embed title for this channel: the theme's custom icon emoji (if uploaded) or its
   * unicode fallback, followed by the title text. Returns null when the channel is not themed, so
   * callers can fall back to the default ready-check style title.
   */
  public static String titleFor(final Guild guild, final String channelId) {
    final Theme theme = forChannel(guild, channelId);
    if (theme == null) {
      return null;
    }
    final String icon = theme.iconEmojiName() == null
        ? null
        : emojiCache(guild).get(theme.iconEmojiName().toLowerCase());
    final String prefix = icon != null ? icon : theme.fallbackEmoji();
    return prefix + " " + theme.title();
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
        final List<ApplicationEmoji> emojis = guild.getJDA().retrieveApplicationEmojis().complete();
        for (final ApplicationEmoji e : emojis) {
          byName.put(e.getName().toLowerCase(), e.getFormatted());
        }
      } catch (final Exception e) {
        logger.debug("[THEME] emoji lookup failed: {}", e.getMessage());
      }
      return byName;
    });
  }
}
