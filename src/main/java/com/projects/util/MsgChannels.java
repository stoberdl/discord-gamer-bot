package com.projects.util;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel;

/**
 * Looks up a guild text OR announcement (news) channel by id. {@code jda.getTextChannelById}
 * returns null for news channels, which broke every bridge call and %%CMD action in pepito.
 */
public final class MsgChannels {
  private MsgChannels() {}

  /** Text or announcement channel with this id, or null. */
  public static StandardGuildMessageChannel byId(final JDA jda, final String id) {
    if (jda == null || id == null || id.isBlank()) {
      return null;
    }
    try {
      return jda.getChannelById(StandardGuildMessageChannel.class, id);
    } catch (final NumberFormatException e) {
      return null;
    }
  }

  /**
   * Any channel R can post in by id: text, news, voice-text, thread, or a cached DM. Null if none.
   * {@link #byId} skips threads and DMs, which broke every bridge call made from one.
   */
  public static net.dv8tion.jda.api.entities.channel.middleman.MessageChannel messageChannel(
      final JDA jda, final String id) {
    if (jda == null || id == null || id.isBlank()) {
      return null;
    }
    try {
      final var guildChannel = jda.getChannelById(
          net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel.class, id);
      return guildChannel != null ? guildChannel : jda.getPrivateChannelById(id);
    } catch (final NumberFormatException e) {
      return null;
    }
  }
}
