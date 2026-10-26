package com.projects.util;

import java.util.List;
import java.util.Locale;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;

/**
 * Finds channels by their plain key ("overwatch", "cmd", "starboard") no matter what decoration
 * sits in front of it. The server renames channels for themes, e.g. "·-overwatch" or
 * "🕷️·-overwatch", and exact-name lookups silently broke every time.
 */
public final class ChannelNames {

  private ChannelNames() {}

  /** Lowercased name with any leading non-letter/digit decoration (emoji, dots, dashes) removed. */
  public static String core(final String name) {
    if (name == null) {
      return "";
    }
    final String lower = name.toLowerCase(Locale.ROOT);
    int i = 0;
    while (i < lower.length()) {
      final char c = lower.charAt(i);
      if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
        break;
      }
      i++;
    }
    return lower.substring(i);
  }

  /** True if the channel name is {@code key} or ends in "-key" once decoration is stripped. */
  public static boolean matches(final String name, final String key) {
    final String c = core(name);
    final String k = key.toLowerCase(Locale.ROOT);
    return c.equals(k) || c.endsWith("-" + k);
  }

  /** Text channels in the guild whose name {@link #matches} the key. */
  public static List<TextChannel> find(final Guild guild, final String key) {
    return guild.getTextChannels().stream().filter(c -> matches(c.getName(), key)).toList();
  }
}
