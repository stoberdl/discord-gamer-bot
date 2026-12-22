package com.projects.ai;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message.MentionType;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;

/**
 * The one permission check for everything R posts, edits or deletes on someone's behalf, shared by
 * the {@code %%CMD} path and the live bridge so neither can be used to get around the other.
 *
 * <p>Owner ({@code AiConfig.canCode}) is unrestricted. Everyone else may post in the channel they
 * are talking in, or in another channel of the same server where THEY can view and send, never
 * @everyone/@here/roles, and may only edit or delete messages R posted for them.
 */
public final class PostGuard {
  /** Mentions a non-owner post may resolve: people, channels, emoji. Never everyone/here/roles. */
  public static final EnumSet<MentionType> SAFE_MENTIONS =
      EnumSet.of(MentionType.USER, MentionType.CHANNEL, MentionType.EMOJI,
          MentionType.SLASH_COMMAND);

  /**
   * Bot-wide default for every message R sends, owner turns included: everything resolves except
   * @everyone and @here. Installed once in {@code Bot.main} via MessageRequest.setDefaultMentions.
   */
  public static final EnumSet<MentionType> DEFAULT_MENTIONS =
      EnumSet.complementOf(EnumSet.of(MentionType.EVERYONE, MentionType.HERE));

  /** Live posts one non-owner turn may make through the bridge before it is told to stop. */
  public static final int MAX_POSTS_PER_TURN = 5;

  private static final int LEDGER_SIZE = 2000;

  /** R message id -> the user it was posted for. Bounded; lost on restart (then owner-only). */
  private static final Map<String, String> LEDGER = Collections.synchronizedMap(
      new LinkedHashMap<>(256, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, String> eldest) {
          return size() > LEDGER_SIZE;
        }
      });

  private PostGuard() {}

  /** Remembers that R posted {@code messageId} for {@code requesterId}. */
  public static void record(final String messageId, final String requesterId) {
    if (messageId != null && requesterId != null) {
      LEDGER.put(messageId, requesterId);
    }
  }

  /**
   * Null when the requester may post in {@code target}, else a short reason. {@code requester} is
   * null on paths with no member (DMs, rerolls): those may only post where they are.
   */
  public static String sendDenied(final MessageChannel target, final String sourceChannelId,
      final Member requester, final boolean owner) {
    if (target == null) {
      return "channel not found";
    }
    if (owner || target.getId().equals(sourceChannelId)) {
      return null;
    }
    if (requester == null) {
      return "you can only post in this channel";
    }
    if (!(target instanceof GuildMessageChannel gc)
        || !gc.getGuild().getId().equals(requester.getGuild().getId())) {
      return "that channel is in another server or a DM";
    }
    if (target instanceof ThreadChannel t && !t.isPublic()) {
      return "private threads are only reachable from inside them";
    }
    final Permission send = target instanceof ThreadChannel
        ? Permission.MESSAGE_SEND_IN_THREADS : Permission.MESSAGE_SEND;
    return requester.hasPermission(gc, Permission.VIEW_CHANNEL, send)
        ? null : requester.getEffectiveName() + " can't post in #" + gc.getName();
  }

  /** Null when the requester may edit/delete R's message {@code messageId}, else a reason. */
  public static String changeDenied(final String messageId, final String requesterId,
      final boolean owner) {
    if (owner) {
      return null;
    }
    return requesterId != null && requesterId.equals(LEDGER.get(messageId))
        ? null : "you can only edit or delete messages R posted for you";
  }

  /** True when {@code member} is the bot owner (full tools). Null member is never the owner. */
  public static boolean isOwner(final Member member) {
    return member != null && com.projects.botconfig.AiConfig.canCode(member.getId());
  }
}
