package com.projects.ai;

import com.projects.readycheck.utils.ReadyCheckIntentDetector;
import com.projects.readycheck.utils.UserTimezone;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.audit.ActionType;
import net.dv8tion.jda.api.audit.AuditLogEntry;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.Invite;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.ScheduledEvent;
import net.dv8tion.jda.api.entities.UserSnowflake;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.managers.channel.concrete.TextChannelManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DiscordCommandExecutor {
  private static final Logger logger = LoggerFactory.getLogger(DiscordCommandExecutor.class);
  private static final Pattern CMD_PATTERN = Pattern.compile("%%CMD(\\{.*?\\})%%", Pattern.DOTALL);
  /** Matches bare URLs not already wrapped in angle brackets. */
  private static final Pattern BARE_URL_PATTERN = Pattern.compile("(?<!<)(https?://[^\\s<>]+)(?!>)");
  private static final Gson gson = new Gson();
  private static final int MAX_DELETE_COUNT = 50;
  // Backstop only, and it must stay above render-card.js's own HARD_TIMEOUT_MS
  // (100s) so the script's watchdog is what ends a stalled render. It logs why
  // and SIGKILLs a wedged Chromium; destroyForcibly here does neither.
  private static final int RENDER_TIMEOUT_SECONDS = 120;

  private DiscordCommandExecutor() {}

  // Backward-compatible overload for rename calls
  public static Result parseAndExecute(final String rawResponse, final JDA jda,
      final String channelId) {
    return parseAndExecute(rawResponse, jda, channelId, null, null);
  }

  public static Result parseAndExecute(final String rawResponse, final JDA jda,
      final String channelId, final Member requestingUser, final String triggerMessageId) {
    return parseAndExecute(rawResponse, jda, channelId, requestingUser, triggerMessageId,
        requestingUser != null ? requestingUser.getId() : null);
  }

  /**
   * Full form. {@code requesterId} is who asked (also known in DMs, where there is no
   * {@code Member}); it decides owner rights and the edit/delete ledger. Null = system path.
   */
  public static Result parseAndExecute(final String rawResponse, final JDA jda,
      final String channelId, final Member requestingUser, final String triggerMessageId,
      final String requesterId) {
    return parseAndExecute(rawResponse, jda, channelId, requestingUser, triggerMessageId,
        requesterId, 0);
  }

  /** As above; {@code priorSends} = posts the turn already made live, sharing one send budget. */
  public static Result parseAndExecute(final String rawResponse, final JDA jda,
      final String channelId, final Member requestingUser, final String triggerMessageId,
      final String requesterId, final int priorSends) {
    final boolean owner = requesterId != null
        && com.projects.botconfig.AiConfig.canCode(requesterId);
    final List<MessageEmbed> embeds = new ArrayList<>();
    final List<String> imagePaths = new ArrayList<>();
    final List<String> gifUrls = new ArrayList<>();
    final Matcher matcher = CMD_PATTERN.matcher(rawResponse);
    final StringBuilder cleanedText = new StringBuilder();
    final List<String> postedIds = new ArrayList<>();
    // Non-owner message sends (send_to_channel + dm_user) allowed per reply, matching the bridge.
    int sendsLeft = owner ? Integer.MAX_VALUE : PostGuard.MAX_POSTS_PER_TURN - priorSends;
    boolean rebuildRequested = false;
    int lastEnd = 0;

    // Resolve guild once
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel sourceChannel = com.projects.util.MsgChannels.byId(jda, channelId);
    final net.dv8tion.jda.api.entities.channel.middleman.GuildChannel anyChannel =
        channelId == null ? null : jda.getGuildChannelById(channelId);
    final Guild guild = sourceChannel != null ? sourceChannel.getGuild()
        : anyChannel != null ? anyChannel.getGuild() : null;

    while (matcher.find()) {
      cleanedText.append(rawResponse, lastEnd, matcher.start());
      lastEnd = matcher.end();

      final String json = matcher.group(1);
      try {
        final JsonObject cmd = gson.fromJson(json, JsonObject.class);
        final String action = cmd.get("action").getAsString();
        logger.info("Executing discord command: action={}, channel={}", action, channelId);

        String resultText = null;

        switch (action) {
          // === EXISTING ACTIONS ===
          case "delete_messages" -> resultText = requireManage(jda, channelId, requestingUser, owner) != null
              ? requireManage(jda, channelId, requestingUser, owner)
              : executeDeleteMessages(jda, channelId, cmd, triggerMessageId);
          case "delete_message" -> resultText = executeDeleteOwn(jda, channelId, cmd, requesterId, owner);
          case "pin_message", "unpin_message" -> {
            resultText = requireManage(jda, channelId, requestingUser, owner);
            if (resultText == null) {
              resultText = executePinUnpinDelete(jda, channelId, cmd,
                  action.startsWith("pin") ? "pin" : "unpin");
            }
          }
          case "send_embed" -> embeds.add(buildEmbed(cmd));
          case "send_card" -> {
            final String imgPath = executeSendCard(cmd);
            if (imgPath != null) imagePaths.add(imgPath);
          }
          case "send_image" -> {
            final String imgPath = executeFetchImage(cmd);
            if (imgPath != null) imagePaths.add(imgPath);
          }
          case "send_gif" -> {
            if (cmd.has("url")) {
              gifUrls.add(cmd.get("url").getAsString());
            }
          }
          case "rename_channel", "rename_voice_channel" -> {
            final String targetId = cmd.has("channel_id")
                ? cmd.get("channel_id").getAsString() : channelId;
            final var target = jda.getGuildChannelById(targetId);
            if (!owner && (requestingUser == null || target == null
                || !requestingUser.hasPermission(target, net.dv8tion.jda.api.Permission.MANAGE_CHANNEL))) {
              resultText = "[rename refused: needs Manage Channels on that channel]";
            } else if (cmd.has("name")) {
              ChannelRenameQueue.getInstance().enqueue(targetId, cmd.get("name").getAsString());
            }
          }
          case "run_slash" -> BotSlashExecutor.execute(jda, channelId, cmd);

          // === MESSAGE ACTIONS ===
          case "delete_user_messages" -> resultText = requireManage(jda, channelId, requestingUser, owner) != null
              ? requireManage(jda, channelId, requestingUser, owner)
              : executeDeleteUserMessages(jda, channelId, cmd, triggerMessageId);
          case "send_to_channel" -> resultText = sendsLeft-- <= 0
              ? "[post limit reached (" + PostGuard.MAX_POSTS_PER_TURN + " per reply)]"
              : executeSendToChannel(jda, channelId, cmd, requestingUser, requesterId, owner, postedIds);
          case "react" -> resultText = executeReact(jda, channelId, cmd, requestingUser, owner);
          case "remove_reactions" -> resultText = requireManage(jda, channelId, requestingUser, owner) != null
              ? requireManage(jda, channelId, requestingUser, owner)
              : executeRemoveReactions(jda, channelId, cmd);
          case "create_thread" -> resultText = executeCreateThread(jda, channelId, cmd, requestingUser);
          case "dm_user" -> resultText = sendsLeft-- <= 0
              ? "[post limit reached (" + PostGuard.MAX_POSTS_PER_TURN + " per reply)]"
              : executeDmUser(jda, cmd, channelId, triggerMessageId);

          // === CHANNEL & CATEGORY MANAGEMENT ===
          case "create_category" -> resultText = executeCreateCategory(guild, cmd, requestingUser);
          case "delete_category" -> resultText = executeDeleteCategory(guild, cmd, requestingUser);
          case "rename_category" -> resultText = executeRenameCategory(guild, cmd, requestingUser);
          case "create_text_channel" -> resultText = executeCreateTextChannel(guild, cmd, requestingUser);
          case "create_voice_channel" -> resultText = executeCreateVoiceChannel(guild, cmd, requestingUser);
          case "delete_channel" -> resultText = executeDeleteChannel(guild, jda, cmd, requestingUser);
          case "set_channel_topic" -> resultText = executeSetChannelTopic(jda, channelId, cmd, requestingUser);
          case "set_slowmode" -> resultText = executeSetSlowmode(jda, channelId, cmd, requestingUser);
          case "set_age_restricted" -> resultText = executeSetAgeRestricted(jda, channelId, cmd, requestingUser);
          case "move_channel" -> resultText = executeMoveChannel(guild, jda, cmd, requestingUser);
          case "shuffle_channels" -> resultText = executeShuffleChannels(guild, requestingUser);
          case "set_channel_permissions" -> resultText = executeSetChannelPermissions(guild, jda, cmd, requestingUser);

          // === ROLE MANAGEMENT ===
          case "create_role" -> resultText = executeCreateRole(guild, cmd, requestingUser);
          case "delete_role" -> resultText = executeDeleteRole(guild, cmd, requestingUser);
          case "edit_role" -> resultText = executeEditRole(guild, cmd, requestingUser);
          case "assign_role" -> resultText = executeAssignRole(guild, cmd, requestingUser);
          case "remove_role" -> resultText = executeRemoveRole(guild, cmd, requestingUser);

          // === MEMBER MANAGEMENT ===
          case "kick_member" -> resultText = executeKickMember(guild, cmd, requestingUser);
          case "ban_member" -> resultText = executeBanMember(guild, cmd, requestingUser);
          case "unban_member" -> resultText = executeUnbanMember(guild, cmd, requestingUser);
          case "timeout_member" -> resultText = executeTimeoutMember(guild, cmd, requestingUser);
          case "remove_timeout" -> resultText = executeRemoveTimeout(guild, cmd, requestingUser);
          case "set_nickname" -> resultText = executeSetNickname(guild, cmd, requestingUser);
          case "move_to_voice" -> resultText = executeMoveToVoice(guild, cmd, requestingUser);
          case "disconnect_voice" -> resultText = executeDisconnectVoice(guild, cmd, requestingUser);
          case "server_mute" -> resultText = executeServerMute(guild, cmd, requestingUser);
          case "server_deafen" -> resultText = executeServerDeafen(guild, cmd, requestingUser);

          // === SERVER SETTINGS ===
          case "rename_server" -> resultText = executeRenameServer(guild, cmd, requestingUser);
          case "set_server_icon" -> resultText = executeSetServerIcon(guild, cmd, requestingUser);
          case "set_server_banner" -> resultText = executeSetServerBanner(guild, cmd, requestingUser);
          case "get_server_icon", "get_server_banner" -> {
            final boolean wantIcon = "get_server_icon".equals(action);
            final String label = wantIcon ? "icon" : "banner";
            final String imgUrl = guild == null ? null
                : wantIcon ? guild.getIconUrl() : guild.getBannerUrl();
            if (imgUrl == null) {
              resultText = "[server has no " + label + " set]";
            } else {
              final ImageDownload dl = downloadImage(imgUrl + "?size=1024");
              if (dl.file() != null) imagePaths.add(dl.file().getAbsolutePath());
              else resultText = "[failed to download server " + label + ": " + dl.error() + "]";
            }
          }
          case "propose_server_icons" -> resultText = ServerIconPicker.propose(jda, channelId, cmd);
          case "set_server_description" -> resultText = executeSetServerDescription(guild, cmd, requestingUser);
          case "set_verification_level" -> resultText = executeSetVerificationLevel(guild, cmd, requestingUser);
          case "set_default_notifications" -> resultText = executeSetDefaultNotifications(guild, cmd, requestingUser);
          case "set_afk_channel" -> resultText = executeSetAfkChannel(guild, cmd, requestingUser);
          case "set_system_channel" -> resultText = executeSetSystemChannel(guild, cmd, requestingUser);

          // === EVENTS ===
          case "create_event" -> resultText = executeCreateEvent(guild, cmd, requestingUser);
          case "cancel_event" -> resultText = executeCancelEvent(guild, cmd, requestingUser);

          // === AUDIT LOG & INVITES ===
          case "query_audit_log" -> resultText = executeQueryAuditLog(guild, cmd, requestingUser);
          case "create_invite" -> resultText = executeCreateInvite(jda, cmd, requestingUser);
          case "list_invites" -> resultText = executeListInvites(guild, requestingUser);
          case "delete_invite" -> resultText = executeDeleteInvite(jda, cmd, requestingUser);

          // === REMINDERS ===
          case "set_reminder" -> resultText = executeSetReminder(cmd, channelId);
          case "cancel_reminder" -> resultText = executeCancelReminder(cmd);

          // === READY CHECKS ===
          case "set_ready_check" -> resultText = executeSetReadyCheck(jda, channelId, cmd,
              requestingUser, triggerMessageId, owner);
          case "cancel_ready_check" -> resultText = executeCancelReadyCheck(jda, channelId, cmd,
              requestingUser, owner);
          case "add_to_ready_check" -> resultText = executeAddToReadyCheck(jda, channelId, cmd,
              requestingUser, owner);

          // === PERSONA ===
          case "set_persona" -> resultText = executeSetPersona(cmd, owner);
          case "list_personas" -> resultText = executeListPersonas();

          // === FLAIR WORD LIST ===
          case "flair_add_word" -> resultText = executeFlairAddWord(cmd);
          case "flair_remove_word" -> resultText = executeFlairRemoveWord(cmd);
          case "flair_list_words" -> resultText = executeFlairListWords();

          case "price_alert" -> resultText = com.projects.wow.WowPriceAlerts.add(
              cmd.has("item") ? cmd.get("item").getAsString() : null,
              cmd.has("below") ? cmd.get("below").getAsString() : null,
              cmd.has("user_id") ? cmd.get("user_id").getAsString()
                  : requestingUser != null ? requestingUser.getId() : null,
              cmd.has("channel_id") ? cmd.get("channel_id").getAsString() : channelId);
          case "price_alert_list" -> resultText = com.projects.wow.WowPriceAlerts.list(
              requestingUser != null ? requestingUser.getId() : null);
          case "price_alert_remove" -> resultText = com.projects.wow.WowPriceAlerts.remove(
              cmd.has("item") ? cmd.get("item").getAsString() : null,
              requestingUser != null ? requestingUser.getId() : null);

          // === TOKEN STATS FOOTER ===
          case "token_footer" -> resultText = executeTokenFooter(cmd);

          case "set_bot_avatar" -> resultText = executeSetBotAvatar(jda, cmd, owner);
          case "get_avatar" -> {
            final String avatarUrl = resolveAvatarUrl(jda, cmd);
            if (avatarUrl == null) {
              resultText = "[get_avatar requires 'user_id']";
            } else {
              final JsonObject imgCmd = new JsonObject();
              imgCmd.addProperty("url", avatarUrl);
              final String imgPath = executeFetchImage(imgCmd);
              if (imgPath != null) imagePaths.add(imgPath);
              else resultText = "[get_avatar failed to download avatar]";
            }
          }

          // === PRESENCE ===
          case "get_presence" -> resultText = executePresence(guild, cmd);

          // === LEAGUE DATA ===
          case "league_fetch" -> resultText = executeLeagueFetch();

          // === REBUILD (after a direct in-chat code edit) ===
          // The chat agent emits this once it has finished editing files; MessageListener runs
          // the same rebuild step the coding session used to (build + restart + auto-commit).
          case "rebuild" -> {
            final String reqUserId = requestingUser != null ? requestingUser.getId() : null;
            if (reqUserId != null && com.projects.botconfig.AiConfig.canCode(reqUserId)) {
              rebuildRequested = true;
            } else {
              resultText = "[rebuilds are restricted to full-tools users]";
            }
          }

          // === EMOJI & STICKER MANAGEMENT ===
          case "create_emoji" -> resultText = executeCreateEmoji(guild, cmd, requestingUser);
          case "create_app_emoji" -> resultText = executeCreateAppEmoji(jda, guild, cmd, requestingUser);
          case "delete_emoji" -> resultText = executeDeleteEmoji(guild, cmd, requestingUser);
          case "create_sticker" -> resultText = executeCreateSticker(guild, cmd, requestingUser);
          case "delete_sticker" -> resultText = executeDeleteSticker(guild, cmd, requestingUser);

          // === MORE MESSAGE TOOLS ===
          case "edit_message" -> resultText = executeEditMessage(jda, channelId, cmd, requesterId, owner);
          case "send_poll" -> resultText = executeSendPoll(jda, channelId, cmd);
          case "list_pins" -> resultText = executeListPins(jda, channelId, cmd);
          case "get_reactions" -> resultText = executeGetReactions(jda, channelId, cmd);
          case "send_webhook" -> resultText = executeSendWebhook(jda, channelId, cmd, requestingUser);

          // === THREADS / EVENTS / VOICE EXTRAS ===
          case "manage_thread" -> resultText = executeManageThread(guild, cmd, requestingUser);
          case "list_events" -> resultText = executeListEvents(guild);
          case "edit_event" -> resultText = executeEditEvent(guild, cmd, requestingUser);
          case "set_voice_status" -> resultText = executeSetVoiceStatus(guild, cmd, requestingUser);

          default -> {
            logger.warn("Unknown command action: {}", action);
            // Surface it: a silently-dropped CMD is how "fired but nothing happened" starts.
            resultText = "[⚠️ unknown action: " + action + " — nothing was executed]";
          }
        }

        if (isFailureResult(resultText)) {
          logger.warn("Discord command failed: action={}, channel={}, result={}", action,
              channelId, resultText);
        }
        if (resultText != null) {
          cleanedText.append(resultText);
        }
      } catch (final Exception e) {
        // Action name only: the JSON can carry DM text, and ERROR is mirrored to #logs.
        final Matcher am = Pattern.compile("\"action\"\\s*:\\s*\"([^\"]{0,40})\"").matcher(json);
        logger.error("Failed to execute command (action={}): {}", am.find() ? am.group(1) : "?",
            e.toString());
        // Never swallow a failed CMD silently: the model (and the user) must see it failed,
        // or the reply reads as a success for an action that never happened.
        final String reason = e.getMessage() != null ? e.getMessage()
            : e.getClass().getSimpleName();
        cleanedText.append("[⚠️ command failed: ").append(reason).append("]");
      }
    }

    cleanedText.append(rawResponse, lastEnd, rawResponse.length());
    final String substituted = FlairWordList.applySubstitution(cleanedText.toString().trim());
    final String finalText = suppressUrlEmbeds(substituted);
    return new Result(finalText, embeds, imagePaths, gifUrls,
        rebuildRequested, postedIds);
  }

  /** True for the "[Failed ...]" / "[Invalid ...]" / "[⚠️ ...]" strings execute* returns on error. */
  static boolean isFailureResult(final String resultText) {
    return resultText != null && (resultText.startsWith("[Failed")
        || resultText.startsWith("[Invalid") || resultText.startsWith("[⚠️"));
  }

  // ========== URL EMBED SUPPRESSION ==========

  /**
   * Wraps bare URLs in angle brackets so Discord does not generate link preview embeds.
   * Already-wrapped URLs ({@code <https://...>}) are left untouched.
   */
  static String suppressUrlEmbeds(final String text) {
    if (text == null || text.isEmpty()) return text;
    return BARE_URL_PATTERN.matcher(text).replaceAll("<$1>");
  }

  // ========== PERMISSION HELPER ==========

  private static String requirePermission(final Member requester, final Permission perm) {
    if (requester == null) return null;
    if (requester.hasPermission(perm)) return null;
    logger.warn("Permission denied: {} lacks {}", requester.getEffectiveName(), perm);
    return "[Permission denied - requires " + perm.getName() + "]";
  }

  private static String requireGuild(final Guild guild) {
    if (guild != null) return null;
    return "[Could not resolve server]";
  }

  // ========== PERMISSION RESOLUTION ==========

  private static Permission resolvePermission(final String name) {
    try {
      return Permission.valueOf(name.toUpperCase().replace(" ", "_"));
    } catch (final IllegalArgumentException e) {
      return switch (name.toUpperCase().replace(" ", "_")) {
        case "SEND_MESSAGES" -> Permission.MESSAGE_SEND;
        case "MANAGE_MESSAGES" -> Permission.MESSAGE_MANAGE;
        case "READ_MESSAGES", "READ" -> Permission.VIEW_CHANNEL;
        case "EMBED_LINKS" -> Permission.MESSAGE_EMBED_LINKS;
        case "ATTACH_FILES" -> Permission.MESSAGE_ATTACH_FILES;
        case "ADD_REACTIONS" -> Permission.MESSAGE_ADD_REACTION;
        case "USE_EXTERNAL_EMOJIS" -> Permission.MESSAGE_EXT_EMOJI;
        case "CONNECT" -> Permission.VOICE_CONNECT;
        case "SPEAK" -> Permission.VOICE_SPEAK;
        case "MUTE_MEMBERS" -> Permission.VOICE_MUTE_OTHERS;
        case "DEAFEN_MEMBERS" -> Permission.VOICE_DEAF_OTHERS;
        case "MOVE_MEMBERS" -> Permission.VOICE_MOVE_OTHERS;
        case "MANAGE_NICKNAMES" -> Permission.NICKNAME_MANAGE;
        case "MANAGE_WEBHOOKS" -> Permission.MANAGE_WEBHOOKS;
        case "MANAGE_EMOJIS" -> Permission.MANAGE_GUILD_EXPRESSIONS;
        default -> {
          logger.warn("Unknown permission name: {}", name);
          yield null;
        }
      };
    }
  }

  // ========== MESSAGE ACTIONS ==========

  private static String executeDeleteMessages(final JDA jda, final String channelId,
      final JsonObject cmd, final String triggerMessageId) {
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, channelId);
    if (channel == null) return null;

    int count = cmd.has("count") ? cmd.get("count").getAsInt() : 1;
    count = Math.min(Math.max(count, 1), MAX_DELETE_COUNT);

    // Retrieve extra messages to account for skipping the trigger
    final int fetchCount = Math.min(count + 5, 100);
    final List<Message> history = channel.getHistory().retrievePast(fetchCount).complete();
    if (history.isEmpty()) return null;

    // Filter out the trigger message and bot's own messages about this action
    final List<Message> toDelete = new ArrayList<>();
    for (final Message msg : history) {
      if (triggerMessageId != null && msg.getId().equals(triggerMessageId)) continue;
      toDelete.add(msg);
      if (toDelete.size() >= count) break;
    }

    if (toDelete.isEmpty()) return null;

    try {
      if (toDelete.size() == 1) {
        toDelete.get(0).delete().complete();
      } else {
        final List<CompletableFuture<Void>> futures = channel.purgeMessages(toDelete);
        for (final CompletableFuture<Void> future : futures) {
          future.get(10, TimeUnit.SECONDS);
        }
      }
      logger.info("Deleted {} messages in channel {}", toDelete.size(), channelId);
    } catch (final Exception e) {
      logger.error("Failed to delete messages", e);
      return "[Failed to delete some messages: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeDeleteUserMessages(final JDA jda, final String channelId,
      final JsonObject cmd, final String triggerMessageId) {
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, channelId);
    if (channel == null) return null;

    final String userId = cmd.get("user_id").getAsString();
    int count = cmd.has("count") ? cmd.get("count").getAsInt() : 5;
    count = Math.min(Math.max(count, 1), MAX_DELETE_COUNT);

    final List<Message> history = channel.getHistory().retrievePast(100).complete();
    final List<Message> toDelete = new ArrayList<>();
    for (final Message msg : history) {
      if (triggerMessageId != null && msg.getId().equals(triggerMessageId)) continue;
      if (msg.getAuthor().getId().equals(userId)) {
        toDelete.add(msg);
        if (toDelete.size() >= count) break;
      }
    }

    if (toDelete.isEmpty()) return "[No messages found from that user]";

    try {
      if (toDelete.size() == 1) {
        toDelete.get(0).delete().complete();
      } else {
        final List<CompletableFuture<Void>> futures = channel.purgeMessages(toDelete);
        for (final CompletableFuture<Void> future : futures) {
          future.get(10, TimeUnit.SECONDS);
        }
      }
      logger.info("Deleted {} messages from user {} in channel {}", toDelete.size(), userId, channelId);
    } catch (final Exception e) {
      logger.error("Failed to delete user messages", e);
      return "[Failed to delete some messages: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String fetchLatestMessageId(final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel) {
    final List<Message> history = channel.getHistory().retrievePast(1).complete();
    return history.isEmpty() ? null : history.get(0).getId();
  }

  private static String executePinUnpinDelete(final JDA jda, final String channelId,
      final JsonObject cmd, final String operation) {
    final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel =
        com.projects.util.MsgChannels.messageChannel(jda, channelId);
    if (channel == null) return "[" + operation + ": channel not found]";
    final String messageId = cmd.has("message_id")
        ? cmd.get("message_id").getAsString()
        : fetchLatestMessageId(channel);
    if (messageId == null) return "[" + operation + ": no message]";
    final Message message = channel.retrieveMessageById(messageId).complete();
    switch (operation) {
      case "delete" -> message.delete().complete();
      case "pin" -> message.pin().complete();
      case "unpin" -> message.unpin().complete();
    }
    logger.info("{} message {} in channel {}", operation, messageId, channelId);
    return null;
  }

  /**
   * Posts a message: to {@code channel_id} (default: the conversation channel), optionally as a
   * reply ({@code reply_to}) and/or with an uploaded file ({@code file_path}, owner only). Gated
   * by {@link PostGuard}. The sent id goes into {@code postedIds} so the bridge can hand it back.
   */
  private static String executeSendToChannel(final JDA jda, final String sourceChannelId,
      final JsonObject cmd, final Member requester, final String requesterId, final boolean owner,
      final List<String> postedIds) {
    final String targetChannelId = cmd.has("channel_id")
        ? cmd.get("channel_id").getAsString() : sourceChannelId;
    final String raw = cmd.has("message") ? cmd.get("message").getAsString()
        : cmd.has("text") ? cmd.get("text").getAsString() : "";
    final String filePath = cmd.has("file_path") ? cmd.get("file_path").getAsString() : null;
    if (raw.isBlank() && filePath == null) return "[send_to_channel needs 'message' or 'file_path']";
    final String message = suppressUrlEmbeds(
        ReplyFormat.clean(FlairWordList.applySubstitution(raw)));
    if (message.length() > 2000) {
      return "[message is " + message.length() + " chars, max 2000 - send several]";
    }
    final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel =
        com.projects.util.MsgChannels.messageChannel(jda, targetChannelId);
    final String denied = PostGuard.sendDenied(channel, sourceChannelId, requester, owner);
    if (denied != null) return "[send_to_channel refused: " + denied + "]";
    if (filePath != null && !owner) return "[file_path uploads are owner-only]";
    final java.io.File file = filePath == null ? null : new java.io.File(filePath);
    if (file != null && !file.isFile()) return "[no such file: " + filePath + "]";
    var action = file != null
        ? channel.sendFiles(net.dv8tion.jda.api.utils.FileUpload.fromData(file, file.getName()))
            .setContent(message.isBlank() ? null : message)
        : channel.sendMessage(message);
    action = action.setSuppressEmbeds(true).mentionRepliedUser(false);
    if (cmd.has("reply_to")) {
      action = action.setMessageReference(cmd.get("reply_to").getAsString())
          .failOnInvalidReply(false);
    }
    if (!owner) {
      action = action.setAllowedMentions(PostGuard.SAFE_MENTIONS);
    }
    final Message sent = action.complete();
    postedIds.add(sent.getId());
    PostGuard.record(sent.getId(), requesterId);
    if (channel instanceof net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel) {
      ConversationLogger.logResponse(message.isBlank() ? "[file] " + file.getName() : message, "post");
    }
    logger.info("Sent message {} to channel {}", sent.getId(), targetChannelId);
    return null;
  }

  /**
   * Null when the requester may bulk-delete or pin here (owner, or Manage Messages in this
   * channel), else a refusal. These purge or pin other people's messages, so they must not be
   * reachable by anyone who can merely talk to R.
   */
  private static String requireManage(final JDA jda, final String channelId,
      final Member requester, final boolean owner) {
    if (owner) return null;
    final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel ch =
        com.projects.util.MsgChannels.messageChannel(jda, channelId);
    return requester != null
        && ch instanceof net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel gc
        && requester.hasPermission(gc, net.dv8tion.jda.api.Permission.MESSAGE_MANAGE)
        ? null : "[refused: needs Manage Messages in this channel]";
  }

  /** Deletes a message; non-owners only ones R posted for them. */
  private static String executeDeleteOwn(final JDA jda, final String channelId,
      final JsonObject cmd, final String requesterId, final boolean owner) {
    if (!cmd.has("message_id")) return "[delete_message needs 'message_id']";
    final String messageId = cmd.get("message_id").getAsString();
    final String denied = PostGuard.changeDenied(messageId, requesterId, owner);
    if (denied != null) return "[delete_message refused: " + denied + "]";
    final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel =
        com.projects.util.MsgChannels.messageChannel(jda,
            cmd.has("channel_id") ? cmd.get("channel_id").getAsString() : channelId);
    if (channel == null) return "[channel not found]";
    channel.deleteMessageById(messageId).complete();
    logger.info("delete message {} in channel {}", messageId, channel.getId());
    return null;
  }

  private static String executeReact(final JDA jda, final String sourceChannelId,
      final JsonObject cmd, final Member requester, final boolean owner) {
    final String channelId = cmd.has("channel_id")
        ? cmd.get("channel_id").getAsString() : sourceChannelId;
    final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel =
        com.projects.util.MsgChannels.messageChannel(jda, channelId);
    final String denied = PostGuard.sendDenied(channel, sourceChannelId, requester, owner);
    if (denied != null) return channel == null ? null : "[react refused: " + denied + "]";
    final String messageId = cmd.has("message_id")
        ? cmd.get("message_id").getAsString()
        : fetchLatestMessageId(channel);
    if (messageId == null) return null;
    final String emojiStr = cmd.get("emoji").getAsString();
    final Message message = channel.retrieveMessageById(messageId).complete();
    try {
      if (emojiStr.startsWith("<") || emojiStr.contains(":")) {
        message.addReaction(Emoji.fromFormatted(emojiStr)).complete();
      } else {
        message.addReaction(Emoji.fromUnicode(emojiStr)).complete();
      }
    } catch (final Exception e) {
      logger.error("Failed to react", e);
      return "[Failed to react: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeRemoveReactions(final JDA jda, final String channelId,
      final JsonObject cmd) {
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, channelId);
    if (channel == null) return null;
    final String messageId = cmd.has("message_id")
        ? cmd.get("message_id").getAsString()
        : fetchLatestMessageId(channel);
    if (messageId == null) return null;
    final Message message = channel.retrieveMessageById(messageId).complete();
    try {
      if (cmd.has("emoji")) {
        final String emojiStr = cmd.get("emoji").getAsString();
        if (emojiStr.startsWith("<") || emojiStr.contains(":")) {
          message.clearReactions(Emoji.fromFormatted(emojiStr)).complete();
        } else {
          message.clearReactions(Emoji.fromUnicode(emojiStr)).complete();
        }
      } else {
        message.clearReactions().complete();
      }
    } catch (final Exception e) {
      logger.error("Failed to remove reactions", e);
      return "[Failed to remove reactions: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeCreateThread(final JDA jda, final String channelId,
      final JsonObject cmd, final Member requester) {
    final String denied = requirePermission(requester, Permission.CREATE_PUBLIC_THREADS);
    if (denied != null) return denied;

    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, channelId);
    if (channel == null) return "[Channel not found]";
    final String name = cmd.get("name").getAsString();

    try {
      if (cmd.has("message_id")) {
        final String messageId = cmd.get("message_id").getAsString();
        channel.retrieveMessageById(messageId).complete()
            .createThreadChannel(name).complete();
      } else {
        channel.createThreadChannel(name).complete();
      }
      logger.info("Created thread '{}' in channel {}", name, channelId);
    } catch (final Exception e) {
      logger.error("Failed to create thread", e);
      return "[Failed to create thread: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeDmUser(final JDA jda, final JsonObject cmd,
      final String channelId, final String triggerMessageId) {
    final String userId = cmd.get("user_id").getAsString();
    final String message = cmd.get("message").getAsString();
    try {
      jda.retrieveUserById(userId).complete()
          .openPrivateChannel().complete()
          .sendMessage(message).complete();
      logger.info("Sent DM to user {}", userId);
      // Remember where this DM came from so the user's reply can be forwarded back here.
      if (channelId != null && triggerMessageId != null) {
        DmReplyStore.record(userId, channelId, triggerMessageId);
      }
    } catch (final Exception e) {
      logger.error("Failed to DM user", e);
      return "[Failed to DM user: " + e.getMessage() + "]";
    }
    return null;
  }

  // ========== CATEGORY MANAGEMENT ==========

  private static String executeCreateCategory(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (err != null) return err;

    final String name = cmd.get("name").getAsString();
    try {
      final Category cat = guild.createCategory(name).complete();
      logger.info("Created category '{}' (id: {})", name, cat.getId());
    } catch (final Exception e) {
      return "[Failed to create category: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeDeleteCategory(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (err != null) return err;

    final String catId = cmd.get("category_id").getAsString();
    final Category cat = guild.getCategoryById(catId);
    if (cat == null) return "[Category not found]";
    try {
      cat.delete().complete();
      logger.info("Deleted category '{}'", cat.getName());
    } catch (final Exception e) {
      return "[Failed to delete category: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeRenameCategory(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (err != null) return err;

    final String catId = cmd.get("category_id").getAsString();
    final String newName = cmd.get("name").getAsString();
    final Category cat = guild.getCategoryById(catId);
    if (cat == null) return "[Category not found]";
    try {
      cat.getManager().setName(newName).complete();
      logger.info("Renamed category to '{}'", newName);
    } catch (final Exception e) {
      return "[Failed to rename category: " + e.getMessage() + "]";
    }
    return null;
  }

  // ========== CHANNEL MANAGEMENT ==========

  private static String executeCreateTextChannel(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (err != null) return err;

    final String name = cmd.get("name").getAsString();
    try {
      var action = cmd.has("category_id")
          ? guild.getCategoryById(cmd.get("category_id").getAsString()).createTextChannel(name)
          : guild.createTextChannel(name);
      if (cmd.has("topic")) {
        action = action.setTopic(cmd.get("topic").getAsString());
      }
      final TextChannel ch = action.complete();
      logger.info("Created text channel #{} (id: {})", name, ch.getId());
    } catch (final Exception e) {
      return "[Failed to create text channel: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeCreateVoiceChannel(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (err != null) return err;

    final String name = cmd.get("name").getAsString();
    try {
      var action = cmd.has("category_id")
          ? guild.getCategoryById(cmd.get("category_id").getAsString()).createVoiceChannel(name)
          : guild.createVoiceChannel(name);
      if (cmd.has("user_limit")) {
        action = action.setUserlimit(cmd.get("user_limit").getAsInt());
      }
      final VoiceChannel vc = action.complete();
      logger.info("Created voice channel '{}' (id: {})", name, vc.getId());
    } catch (final Exception e) {
      return "[Failed to create voice channel: " + e.getMessage() + "]";
    }
    return null;
  }

  private static final String ARCHIVE_CATEGORY_NAME = "Archive";

  private static Category getOrCreateArchiveCategory(final Guild guild) {
    // Look for existing Archive category (case-insensitive)
    for (final Category cat : guild.getCategories()) {
      if (cat.getName().toLowerCase().contains("archive")) {
        return cat;
      }
    }
    // Create it if not found
    return guild.createCategory(ARCHIVE_CATEGORY_NAME).complete();
  }

  private static String executeDeleteChannel(final Guild guild, final JDA jda,
      final JsonObject cmd, final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (err != null) return err;

    final String chId = cmd.get("channel_id").getAsString();
    final GuildChannel channel = guild.getGuildChannelById(chId);
    if (channel == null) return "[Channel not found]";
    try {
      final Category archive = getOrCreateArchiveCategory(guild);
      if (channel instanceof TextChannel tc) {
        tc.getManager().setParent(archive).complete();
      } else if (channel instanceof VoiceChannel vc) {
        vc.getManager().setParent(archive).complete();
      } else {
        return "[Channel type not supported for archiving]";
      }
      logger.info("Archived channel '{}' to category '{}'", channel.getName(), archive.getName());
    } catch (final Exception e) {
      return "[Failed to archive channel: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeSetChannelTopic(final JDA jda, final String channelId,
      final JsonObject cmd, final Member requester) {
    final String denied = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (denied != null) return denied;

    final String targetId = cmd.has("channel_id") ? cmd.get("channel_id").getAsString() : channelId;
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, targetId);
    if (channel == null) return "[Channel not found]";
    try {
      channel.getManager().setTopic(cmd.get("topic").getAsString()).complete();
      logger.info("Set topic on #{}", channel.getName());
    } catch (final Exception e) {
      return "[Failed to set topic: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeSetSlowmode(final JDA jda, final String channelId,
      final JsonObject cmd, final Member requester) {
    final String denied = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (denied != null) return denied;

    final String targetId = cmd.has("channel_id") ? cmd.get("channel_id").getAsString() : channelId;
    final TextChannel channel = jda.getTextChannelById(targetId);
    if (channel == null) return "[Channel not found]";
    final int seconds = cmd.get("seconds").getAsInt();
    try {
      channel.getManager().setSlowmode(seconds).complete();
      logger.info("Set slowmode {}s on #{}", seconds, channel.getName());
    } catch (final Exception e) {
      return "[Failed to set slowmode: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeSetAgeRestricted(final JDA jda, final String channelId,
      final JsonObject cmd, final Member requester) {
    final String denied = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (denied != null) return denied;

    final String targetId = cmd.has("channel_id") ? cmd.get("channel_id").getAsString() : channelId;
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, targetId);
    if (channel == null) return "[Channel not found]";
    final boolean enabled = cmd.get("enabled").getAsBoolean();
    try {
      channel.getManager().setNSFW(enabled).complete();
      logger.info("Set AGE_RESTRICTED={} on #{}", enabled, channel.getName());
    } catch (final Exception e) {
      return "[Failed to set AGE_RESTRICTED: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeMoveChannel(final Guild guild, final JDA jda,
      final JsonObject cmd, final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (err != null) return err;

    final String chId = cmd.get("channel_id").getAsString();
    final String catId = cmd.get("category_id").getAsString();
    final Category category = guild.getCategoryById(catId);
    if (category == null) return "[Category not found]";
    try {
      final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel textCh = com.projects.util.MsgChannels.byId(jda, chId);
      if (textCh != null) {
        textCh.getManager().setParent(category).complete();
      } else {
        final VoiceChannel voiceCh = guild.getVoiceChannelById(chId);
        if (voiceCh == null) return "[Channel not found]";
        voiceCh.getManager().setParent(category).complete();
      }
      final GuildChannel channel = guild.getGuildChannelById(chId);
      logger.info("Moved channel '{}' to category '{}'", channel.getName(), category.getName());
    } catch (final Exception e) {
      return "[Failed to move channel: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeShuffleChannels(final Guild guild, final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (err != null) return err;

    try {
      final List<TextChannel> channels = new ArrayList<>(guild.getTextChannels());
      if (channels.isEmpty()) return "[No text channels to shuffle]";
      Collections.shuffle(channels);
      // Build an index map from the shuffled order
      final java.util.Map<String, Integer> indexMap = new java.util.HashMap<>();
      for (int i = 0; i < channels.size(); i++) {
        indexMap.put(channels.get(i).getId(), i);
      }
      guild.modifyTextChannelPositions()
          .sortOrder(java.util.Comparator.comparingInt(ch -> indexMap.getOrDefault(ch.getId(), Integer.MAX_VALUE)))
          .complete();
      logger.info("Shuffled {} text channels", channels.size());
    } catch (final Exception e) {
      logger.error("Failed to shuffle channels", e);
      return "[Failed to shuffle channels: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeSetChannelPermissions(final Guild guild, final JDA jda,
      final JsonObject cmd, final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_CHANNEL);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_PERMISSIONS);
    if (err != null) return err;

    final String chId = cmd.get("channel_id").getAsString();
    final String targetId = cmd.get("target_id").getAsString();
    final String targetType = cmd.get("target_type").getAsString();
    final GuildChannel channel = guild.getGuildChannelById(chId);
    if (channel == null) return "[Channel not found]";

    final EnumSet<Permission> allowPerms = EnumSet.noneOf(Permission.class);
    final EnumSet<Permission> denyPerms = EnumSet.noneOf(Permission.class);

    if (cmd.has("allow")) {
      for (final JsonElement el : cmd.getAsJsonArray("allow")) {
        final Permission p = resolvePermission(el.getAsString());
        if (p != null) allowPerms.add(p);
      }
    }
    if (cmd.has("deny")) {
      for (final JsonElement el : cmd.getAsJsonArray("deny")) {
        final Permission p = resolvePermission(el.getAsString());
        if (p != null) denyPerms.add(p);
      }
    }

    try {
      if ("role".equalsIgnoreCase(targetType)) {
        final Role role = guild.getRoleById(targetId);
        if (role == null) return "[Role not found]";
        channel.getPermissionContainer()
            .upsertPermissionOverride(role)
            .grant(allowPerms)
            .deny(denyPerms)
            .complete();
      } else {
        final Member member = guild.getMemberById(targetId);
        if (member == null) return "[Member not found]";
        channel.getPermissionContainer()
            .upsertPermissionOverride(member)
            .grant(allowPerms)
            .deny(denyPerms)
            .complete();
      }
      logger.info("Updated permissions on channel '{}'", channel.getName());
    } catch (final Exception e) {
      return "[Failed to set permissions: " + e.getMessage() + "]";
    }
    return null;
  }

  // ========== ROLE MANAGEMENT ==========


  /**
   * Resolves the optional 'permissions' field of create_role/edit_role.
   *
   * <p>Accepts an array of permission names, or the literal string "all"/"full" meaning every
   * permission the bot itself currently holds (it cannot grant what it does not have).
   *
   * @return the resolved permissions, or null if the field was absent
   * @throws IllegalArgumentException if a permission name is not recognised
   */
  private static EnumSet<Permission> parseRolePermissions(final JsonElement el, final Member self) {
    if (el == null || el.isJsonNull()) return null;

    if (el.isJsonPrimitive()) {
      final String raw = el.getAsString().trim();
      if ("all".equalsIgnoreCase(raw) || "full".equalsIgnoreCase(raw)) {
        if (self == null) {
          throw new IllegalArgumentException(
              "Cannot resolve \"" + raw + "\" permissions: bot member unavailable");
        }
        final EnumSet<Permission> mine = EnumSet.noneOf(Permission.class);
        mine.addAll(self.getPermissions());
        return mine;
      }
      return toPermissions(List.of(raw));
    }

    final List<String> names = new ArrayList<>();
    for (final JsonElement item : el.getAsJsonArray()) names.add(item.getAsString());
    return toPermissions(names);
  }

  /** Maps permission names to JDA permissions, rejecting unknown ones instead of dropping them. */
  private static EnumSet<Permission> toPermissions(final List<String> names) {
    final EnumSet<Permission> perms = EnumSet.noneOf(Permission.class);
    for (final String name : names) {
      final Permission p = resolvePermission(name);
      if (p == null) {
        throw new IllegalArgumentException("Unknown permission name: " + name);
      }
      perms.add(p);
    }
    return perms;
  }

  /**
   * Clamps a requested role position to strictly below the bot's own highest role, since Discord
   * rejects any attempt to create or move a role at or above your own top role. Position 1 is the
   * lowest assignable slot (@everyone owns position 0).
   */
  private static int clampRolePosition(final int desired, final int botTopPosition) {
    final int max = botTopPosition - 1;
    if (max < 1) return 1;
    return Math.max(1, Math.min(desired, max));
  }

  /** Applies the optional 'position' field, clamped below the bot's top role. */
  private static String applyRolePosition(final Guild guild, final Role role, final int desired) {
    final Member self = guild.getSelfMember();
    final List<Role> selfRoles = self == null ? List.of() : self.getRoles();
    final int botTop = selfRoles.isEmpty() ? 0 : selfRoles.get(0).getPosition();
    final int target = clampRolePosition(desired, botTop);
    try {
      final var order = guild.modifyRolePositions();
      final List<Role> current = order.getCurrentOrder();
      final int idx = current.indexOf(role);
      if (idx < 0) return "[Role not found while repositioning]";
      // The order list excludes @everyone, so ascending index i holds position i + 1.
      int targetIdx = order.isAscendingOrder() ? target - 1 : current.size() - target;
      targetIdx = Math.max(0, Math.min(targetIdx, current.size() - 1));
      order.selectPosition(idx).moveTo(targetIdx).complete();
      logger.info("Moved role '{}' to position {} (bot top role at {})",
          role.getName(), target, botTop);
    } catch (final Exception e) {
      return "[Failed to set role position: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeCreateRole(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_ROLES);
    if (err != null) return err;

    final String name = cmd.get("name").getAsString();
    final EnumSet<Permission> perms;
    try {
      perms = parseRolePermissions(cmd.get("permissions"), guild.getSelfMember());
    } catch (final IllegalArgumentException e) {
      return "[" + e.getMessage() + "]";
    }

    final Role role;
    try {
      var action = guild.createRole().setName(name);
      if (cmd.has("color")) {
        action = action.setColor(Color.decode(cmd.get("color").getAsString()));
      }
      if (cmd.has("hoist")) {
        action = action.setHoisted(cmd.get("hoist").getAsBoolean());
      }
      if (cmd.has("mentionable")) {
        action = action.setMentionable(cmd.get("mentionable").getAsBoolean());
      }
      if (perms != null) {
        action = action.setPermissions(perms);
      }
      role = action.complete();
      logger.info("Created role '{}' (id: {})", name, role.getId());
    } catch (final Exception e) {
      return "[Failed to create role: " + e.getMessage() + "]";
    }

    if (cmd.has("position")) {
      return applyRolePosition(guild, role, cmd.get("position").getAsInt());
    }
    return null;
  }

  private static String executeDeleteRole(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_ROLES);
    if (err != null) return err;

    final Role role = guild.getRoleById(cmd.get("role_id").getAsString());
    if (role == null) return "[Role not found]";
    try {
      role.delete().complete();
      logger.info("Deleted role '{}'", role.getName());
    } catch (final Exception e) {
      return "[Failed to delete role: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeEditRole(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_ROLES);
    if (err != null) return err;

    final Role role = guild.getRoleById(cmd.get("role_id").getAsString());
    if (role == null) return "[Role not found]";

    final EnumSet<Permission> perms;
    try {
      perms = parseRolePermissions(cmd.get("permissions"), guild.getSelfMember());
    } catch (final IllegalArgumentException e) {
      return "[" + e.getMessage() + "]";
    }

    try {
      var manager = role.getManager();
      if (cmd.has("name")) manager = manager.setName(cmd.get("name").getAsString());
      if (cmd.has("color")) manager = manager.setColor(Color.decode(cmd.get("color").getAsString()));
      if (cmd.has("hoist")) manager = manager.setHoisted(cmd.get("hoist").getAsBoolean());
      if (cmd.has("mentionable")) manager = manager.setMentionable(cmd.get("mentionable").getAsBoolean());
      if (perms != null) manager = manager.setPermissions(perms);
      manager.complete();
      logger.info("Edited role '{}'", role.getName());
    } catch (final Exception e) {
      return "[Failed to edit role: " + e.getMessage() + "]";
    }

    if (cmd.has("position")) {
      return applyRolePosition(guild, role, cmd.get("position").getAsInt());
    }
    return null;
  }

  private static String executeAssignRole(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_ROLES);
    if (err != null) return err;

    final Member target = guild.getMemberById(cmd.get("user_id").getAsString());
    final Role role = guild.getRoleById(cmd.get("role_id").getAsString());
    if (target == null) return "[Member not found]";
    if (role == null) return "[Role not found]";
    try {
      guild.addRoleToMember(target, role).complete();
      logger.info("Assigned role '{}' to {}", role.getName(), target.getEffectiveName());
    } catch (final Exception e) {
      return "[Failed to assign role: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeRemoveRole(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_ROLES);
    if (err != null) return err;

    final Member target = guild.getMemberById(cmd.get("user_id").getAsString());
    final Role role = guild.getRoleById(cmd.get("role_id").getAsString());
    if (target == null) return "[Member not found]";
    if (role == null) return "[Role not found]";
    try {
      guild.removeRoleFromMember(target, role).complete();
      logger.info("Removed role '{}' from {}", role.getName(), target.getEffectiveName());
    } catch (final Exception e) {
      return "[Failed to remove role: " + e.getMessage() + "]";
    }
    return null;
  }

  // ========== MEMBER MANAGEMENT ==========

  private static String executeKickMember(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.KICK_MEMBERS);
    if (err != null) return err;

    final Member target = guild.getMemberById(cmd.get("user_id").getAsString());
    if (target == null) return "[Member not found]";
    try {
      final String reason = cmd.has("reason") ? cmd.get("reason").getAsString() : null;
      guild.kick(target).reason(reason).complete();
      logger.info("Kicked member {}", target.getEffectiveName());
    } catch (final Exception e) {
      return "[Failed to kick member: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeBanMember(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.BAN_MEMBERS);
    if (err != null) return err;

    final String userId = cmd.get("user_id").getAsString();
    try {
      final int deleteDays = cmd.has("delete_days") ? cmd.get("delete_days").getAsInt() : 0;
      final String reason = cmd.has("reason") ? cmd.get("reason").getAsString() : null;
      guild.ban(UserSnowflake.fromId(userId), deleteDays, TimeUnit.DAYS).reason(reason).complete();
      logger.info("Banned user {}", userId);
    } catch (final Exception e) {
      return "[Failed to ban member: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeUnbanMember(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.BAN_MEMBERS);
    if (err != null) return err;

    final String userId = cmd.get("user_id").getAsString();
    try {
      guild.unban(UserSnowflake.fromId(userId)).complete();
      logger.info("Unbanned user {}", userId);
    } catch (final Exception e) {
      return "[Failed to unban: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeTimeoutMember(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MODERATE_MEMBERS);
    if (err != null) return err;

    final Member target = guild.getMemberById(cmd.get("user_id").getAsString());
    if (target == null) return "[Member not found]";
    try {
      final long minutes = cmd.get("duration_minutes").getAsLong();
      target.timeoutFor(Duration.ofMinutes(minutes))
          .reason(cmd.has("reason") ? cmd.get("reason").getAsString() : null)
          .complete();
      logger.info("Timed out {} for {} minutes", target.getEffectiveName(), minutes);
    } catch (final Exception e) {
      return "[Failed to timeout member: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeRemoveTimeout(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MODERATE_MEMBERS);
    if (err != null) return err;

    final Member target = guild.getMemberById(cmd.get("user_id").getAsString());
    if (target == null) return "[Member not found]";
    try {
      target.removeTimeout().complete();
      logger.info("Removed timeout from {}", target.getEffectiveName());
    } catch (final Exception e) {
      return "[Failed to remove timeout: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeSetNickname(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.NICKNAME_MANAGE);
    if (err != null) return err;

    final Member target = guild.getMemberById(cmd.get("user_id").getAsString());
    if (target == null) return "[Member not found]";
    try {
      final String nickname = cmd.get("nickname").isJsonNull() ? null : cmd.get("nickname").getAsString();
      target.modifyNickname(nickname).complete();
      logger.info("Set nickname for {} to '{}'", target.getUser().getName(), nickname);
    } catch (final Exception e) {
      return "[Failed to set nickname: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeMoveToVoice(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.VOICE_MOVE_OTHERS);
    if (err != null) return err;

    final Member target = guild.getMemberById(cmd.get("user_id").getAsString());
    final VoiceChannel vc = guild.getVoiceChannelById(cmd.get("channel_id").getAsString());
    if (target == null) return "[Member not found]";
    if (vc == null) return "[Voice channel not found]";
    if (target.getVoiceState() == null || !target.getVoiceState().inAudioChannel())
      return "[Member is not in a voice channel]";
    try {
      guild.moveVoiceMember(target, vc).complete();
      logger.info("Moved {} to voice channel '{}'", target.getEffectiveName(), vc.getName());
    } catch (final Exception e) {
      return "[Failed to move member: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeDisconnectVoice(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.VOICE_MOVE_OTHERS);
    if (err != null) return err;

    final Member target = guild.getMemberById(cmd.get("user_id").getAsString());
    if (target == null) return "[Member not found]";
    if (target.getVoiceState() == null || !target.getVoiceState().inAudioChannel())
      return "[Member is not in a voice channel]";
    try {
      guild.kickVoiceMember(target).complete();
      logger.info("Disconnected {} from voice", target.getEffectiveName());
    } catch (final Exception e) {
      return "[Failed to disconnect: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeServerMute(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.VOICE_MUTE_OTHERS);
    if (err != null) return err;

    final Member target = guild.getMemberById(cmd.get("user_id").getAsString());
    if (target == null) return "[Member not found]";
    final boolean muted = cmd.get("muted").getAsBoolean();
    try {
      target.mute(muted).complete();
      logger.info("{} {}", muted ? "Muted" : "Unmuted", target.getEffectiveName());
    } catch (final Exception e) {
      return "[Failed to mute/unmute: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeServerDeafen(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.VOICE_DEAF_OTHERS);
    if (err != null) return err;

    final Member target = guild.getMemberById(cmd.get("user_id").getAsString());
    if (target == null) return "[Member not found]";
    final boolean deafened = cmd.get("deafened").getAsBoolean();
    try {
      target.deafen(deafened).complete();
      logger.info("{} {}", deafened ? "Deafened" : "Undeafened", target.getEffectiveName());
    } catch (final Exception e) {
      return "[Failed to deafen/undeafen: " + e.getMessage() + "]";
    }
    return null;
  }

  // ========== SERVER SETTINGS ==========

  private static String executeRenameServer(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_SERVER);
    if (err != null) return err;

    final String newName = cmd.get("name").getAsString();
    try {
      guild.getManager().setName(newName).complete();
      logger.info("Renamed server to '{}'", newName);
    } catch (final Exception e) {
      return "[Failed to rename server: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeSetServerIcon(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_SERVER);
    if (err != null) return err;

    if (!cmd.has("url")) {
      return "[set_server_icon requires 'url'. If the user didn't give or clearly imply one "
          + "specific image, do NOT pick one yourself: find 2-4 candidate images and run "
          + "propose_server_icons {\"urls\":[...]} so they can pick with buttons]";
    }
    final String url = cmd.get("url").getAsString();
    final ImageDownload dl = downloadImage(url);
    if (dl.file() == null) {
      return "[Failed to download icon image (" + dl.error() + ") - try an image from a "
          + "different host]";
    }
    try {
      final Icon icon = Icon.from(dl.file());
      guild.getManager().setIcon(icon).complete();
      logger.info("Updated server icon from {}", url);
    } catch (final Exception e) {
      return "[Failed to set server icon: " + e.getMessage() + "]";
    } finally {
      dl.file().delete();
    }
    return null;
  }

  private static String executeSetServerBanner(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_SERVER);
    if (err != null) return err;

    if (!cmd.has("url")) return "[set_server_banner requires 'url']";
    final String url = cmd.get("url").getAsString();
    final ImageDownload dl = downloadImage(url);
    if (dl.file() == null) {
      return "[Failed to download banner image (" + dl.error() + ") - try an image from a "
          + "different host]";
    }
    try {
      final Icon banner = Icon.from(dl.file());
      guild.getManager().setBanner(banner).complete();
      logger.info("Updated server banner from {}", url);
    } catch (final Exception e) {
      return "[Failed to set server banner: " + e.getMessage() + "]";
    } finally {
      dl.file().delete();
    }
    return null;
  }

  private static String executeSetServerDescription(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_SERVER);
    if (err != null) return err;

    try {
      guild.getManager().setDescription(cmd.get("description").getAsString()).complete();
      logger.info("Updated server description");
    } catch (final Exception e) {
      return "[Failed to set description: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeSetVerificationLevel(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_SERVER);
    if (err != null) return err;

    final String level = cmd.get("level").getAsString().toUpperCase();
    try {
      guild.getManager().setVerificationLevel(Guild.VerificationLevel.valueOf(level)).complete();
      logger.info("Set verification level to {}", level);
    } catch (final Exception e) {
      return "[Failed to set verification level: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeSetDefaultNotifications(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_SERVER);
    if (err != null) return err;

    final String level = cmd.get("level").getAsString().toLowerCase();
    try {
      final Guild.NotificationLevel notifLevel = "all".equals(level)
          ? Guild.NotificationLevel.ALL_MESSAGES
          : Guild.NotificationLevel.MENTIONS_ONLY;
      guild.getManager().setDefaultNotificationLevel(notifLevel).complete();
      logger.info("Set default notification level to {}", notifLevel);
    } catch (final Exception e) {
      return "[Failed to set notification level: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeSetAfkChannel(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_SERVER);
    if (err != null) return err;

    final VoiceChannel vc = guild.getVoiceChannelById(cmd.get("channel_id").getAsString());
    if (vc == null) return "[Voice channel not found]";
    try {
      var manager = guild.getManager().setAfkChannel(vc);
      if (cmd.has("timeout_seconds")) {
        final Guild.Timeout timeout = Guild.Timeout.fromKey(cmd.get("timeout_seconds").getAsInt());
        if (timeout != null) manager = manager.setAfkTimeout(timeout);
      }
      manager.complete();
      logger.info("Set AFK channel to '{}'", vc.getName());
    } catch (final Exception e) {
      return "[Failed to set AFK channel: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeSetSystemChannel(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_SERVER);
    if (err != null) return err;

    final TextChannel channel = guild.getTextChannelById(cmd.get("channel_id").getAsString());
    if (channel == null) return "[Text channel not found]";
    try {
      guild.getManager().setSystemChannel(channel).complete();
      logger.info("Set system channel to #{}", channel.getName());
    } catch (final Exception e) {
      return "[Failed to set system channel: " + e.getMessage() + "]";
    }
    return null;
  }

  // ========== SCHEDULED EVENTS ==========

  private static String executeCreateEvent(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_EVENTS);
    if (err != null) return err;

    final String name = cmd.get("name").getAsString();
    try {
      final OffsetDateTime startTime = OffsetDateTime.parse(cmd.get("start_time").getAsString());
      if (cmd.has("channel_id")) {
        final VoiceChannel vc = guild.getVoiceChannelById(cmd.get("channel_id").getAsString());
        if (vc == null) return "[Voice channel not found]";
        var action = guild.createScheduledEvent(name, vc, startTime);
        if (cmd.has("description")) action.setDescription(cmd.get("description").getAsString());
        if (cmd.has("end_time")) action.setEndTime(OffsetDateTime.parse(cmd.get("end_time").getAsString()));
        action.complete();
      } else if (cmd.has("location")) {
        final OffsetDateTime endTime = cmd.has("end_time")
            ? OffsetDateTime.parse(cmd.get("end_time").getAsString())
            : startTime.plusHours(2);
        var action = guild.createScheduledEvent(name, cmd.get("location").getAsString(), startTime, endTime);
        if (cmd.has("description")) action.setDescription(cmd.get("description").getAsString());
        action.complete();
      } else {
        return "[Either channel_id or location is required for events]";
      }
      logger.info("Created scheduled event '{}'", name);
      // EventAutoStarter's poller starts it at startTime (one path for every event).
    } catch (final DateTimeParseException e) {
      return "[Invalid time format - use ISO 8601, e.g. 2026-04-20T19:00:00-04:00]";
    } catch (final Exception e) {
      return "[Failed to create event: " + e.getMessage() + "]";
    }
    return null;
  }

  private static String executeCancelEvent(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_EVENTS);
    if (err != null) return err;

    final String eventId = cmd.get("event_id").getAsString();
    final ScheduledEvent event = guild.getScheduledEventById(eventId);
    if (event == null) return "[Event not found]";
    try {
      event.delete().complete();
      logger.info("Cancelled event '{}'", event.getName());
    } catch (final Exception e) {
      return "[Failed to cancel event: " + e.getMessage() + "]";
    }
    return null;
  }

  // ========== AUDIT LOG & INVITES ==========

  private static String executeQueryAuditLog(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.VIEW_AUDIT_LOGS);
    if (err != null) return err;

    final int limit = cmd.has("limit") ? cmd.get("limit").getAsInt() : 10;
    try {
      var query = guild.retrieveAuditLogs().limit(Math.min(limit, 25));
      if (cmd.has("action_type")) {
        try {
          query = query.type(ActionType.valueOf(cmd.get("action_type").getAsString().toUpperCase()));
        } catch (final IllegalArgumentException ignored) {}
      }
      final List<AuditLogEntry> entries = query.complete();
      if (entries.isEmpty()) return "\n*No audit log entries found.*\n";

      final StringBuilder sb = new StringBuilder("\n**Audit Log:**\n");
      for (final AuditLogEntry entry : entries) {
        sb.append("- **").append(entry.getType().name()).append("**");
        if (entry.getUser() != null) {
          sb.append(" by ").append(entry.getUser().getName());
        }
        if (entry.getReason() != null) {
          sb.append(" - reason: ").append(entry.getReason());
        }
        sb.append(" (").append(entry.getTimeCreated().toLocalDateTime()).append(")\n");
      }
      return sb.toString();
    } catch (final Exception e) {
      return "[Failed to query audit log: " + e.getMessage() + "]";
    }
  }

  private static String executeCreateInvite(final JDA jda, final JsonObject cmd,
      final Member requester) {
    final String denied = requirePermission(requester, Permission.CREATE_INSTANT_INVITE);
    if (denied != null) return denied;

    final String channelId = cmd.get("channel_id").getAsString();
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, channelId);
    if (channel == null) return "[Channel not found]";
    try {
      var action = channel.createInvite();
      if (cmd.has("max_age")) action = action.setMaxAge(cmd.get("max_age").getAsInt());
      if (cmd.has("max_uses")) action = action.setMaxUses(cmd.get("max_uses").getAsInt());
      final Invite invite = action.complete();
      return "\n**Invite created:** " + invite.getUrl() + "\n";
    } catch (final Exception e) {
      return "[Failed to create invite: " + e.getMessage() + "]";
    }
  }

  private static String executeListInvites(final Guild guild, final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_SERVER);
    if (err != null) return err;

    try {
      final List<Invite> invites = guild.retrieveInvites().complete();
      if (invites.isEmpty()) return "\n*No active invites.*\n";

      final StringBuilder sb = new StringBuilder("\n**Active Invites:**\n");
      for (final Invite inv : invites) {
        sb.append("- ").append(inv.getUrl());
        if (inv.getInviter() != null) sb.append(" (by ").append(inv.getInviter().getName()).append(")");
        sb.append(" - uses: ").append(inv.getUses());
        if (inv.getMaxUses() > 0) sb.append("/").append(inv.getMaxUses());
        sb.append("\n");
      }
      return sb.toString();
    } catch (final Exception e) {
      return "[Failed to list invites: " + e.getMessage() + "]";
    }
  }

  private static String executeDeleteInvite(final JDA jda, final JsonObject cmd,
      final Member requester) {
    final String denied = requirePermission(requester, Permission.MANAGE_SERVER);
    if (denied != null) return denied;

    final String code = cmd.get("invite_code").getAsString();
    try {
      Invite.resolve(jda, code).complete().delete().complete();
      logger.info("Deleted invite {}", code);
    } catch (final Exception e) {
      return "[Failed to delete invite: " + e.getMessage() + "]";
    }
    return null;
  }

  // ========== PERSONA ==========

  /**
   * Swaps the character R is wearing, because somebody asked for one in plain conversation.
   *
   *
   * <p>The swap takes effect in the chat that asked for it and holds until the next 5 AM rotation.
   * The cooldown lives in {@link PersonaRotation}'s state file rather than here, so it is one
   * global limit that survives restarts instead of one per conversation.
   */
  static String executeSetPersona(final JsonObject cmd) {
    return executeSetPersona(cmd, false);
  }

  
  static String executeSetPersona(final JsonObject cmd, final boolean owner) {
    final boolean hasPin = cmd.has("pin") && !cmd.get("pin").isJsonNull();
    final boolean pinning = hasPin ? cmd.get("pin").getAsBoolean() : owner;
    if (hasPin && !pinning) {
      final String wasPinned = PersonaRotation.pinnedPersona();
      if (wasPinned == null) {
        return "[persona was not pinned - the daily rotation is already running. Active: "
            + PersonaStore.displayName(PersonaRotation.activePersona()) + "]";
      }
      PersonaRotation.unpin();
      final String now = PersonaRotation.activePersona();
      PersonaAvatar.applyAsync(now);
      return "[persona pin on " + PersonaStore.displayName(wasPinned) + " released - now wearing "
          + PersonaStore.displayName(now) + " (" + now + "), 5am rotation and swaps are back on]";
    }
    if (!cmd.has("name") || cmd.get("name").isJsonNull()) {
      return "[set_persona requires 'name' field]";
    }
    final String requested = cmd.get("name").getAsString().trim();
    final PersonaRotation.Change change =
        pinning ? PersonaRotation.pinByUser(requested) : PersonaRotation.setByUser(requested);
    return switch (change.status()) {
      case CHANGED -> {
        // Put the new character's face on the bot now; the reply this action came with is already
        // being sent, so waiting for the next turn's avatar swap would look like nothing happened.
        PersonaAvatar.applyAsync(change.persona());
        yield pinning
            ? "[persona pinned to " + PersonaStore.displayName(change.persona()) + " ("
                + change.persona() + ") - the 5am rotation and all swaps are off until someone "
                + "asks to unpin]"
            : "[persona set to " + PersonaStore.displayName(change.persona()) + " ("
                + change.persona() + ") - active until the next 5am rotation]";
      }
      case COOLDOWN -> "[persona change on cooldown - " + PersonaRotation.describe(change.remaining())
          + " left. Tell the user how long is left; do NOT retry.]";
      case UNKNOWN -> "[no persona named '" + requested + "'. Available: "
          + String.join(", ", PersonaStore.available()) + "]";
      case PINNED -> "[persona is pinned to " + PersonaStore.displayName(change.persona())
          + " and cannot be changed. Say so in character; do NOT retry.]";
    };
  }

  /** The characters that can be asked for, plus whichever one is active right now. */
  static String executeListPersonas() {
    final java.util.List<String> names = PersonaStore.available();
    if (names.isEmpty()) {
      return "[no personas installed]";
    }
    final java.util.List<String> labelled = new ArrayList<>();
    for (final String name : names) {
      labelled.add(name + " (" + PersonaStore.displayName(name) + ")");
    }
    return "[personas (" + names.size() + "): " + String.join(", ", labelled)
        + " | active: " + PersonaRotation.activePersona() + "]";
  }

  // ========== FLAIR WORD LIST ==========

  private static String executeFlairAddWord(final JsonObject cmd) {
    if (!cmd.has("word")) return "[flair_add_word requires 'word' field]";
    final String word = cmd.get("word").getAsString().trim();
    if (word.isEmpty()) return "[word cannot be empty]";
    final boolean added = FlairWordList.addWord(word);
    return added
        ? "[flair word added: '" + word + "' - " + FlairWordList.size() + " total]"
        : "['" + word + "' already in list or list is full (" + FlairWordList.size() + "/100)]";
  }

  private static String executeFlairRemoveWord(final JsonObject cmd) {
    if (!cmd.has("word")) return "[flair_remove_word requires 'word' field]";
    final String word = cmd.get("word").getAsString().trim();
    final boolean removed = FlairWordList.removeWord(word);
    return removed
        ? "[flair word removed: '" + word + "' - " + FlairWordList.size() + " remaining]"
        : "['" + word + "' not found in flair word list]";
  }

  private static String executeFlairListWords() {
    final java.util.List<String> ws = FlairWordList.getWords();
    if (ws.isEmpty()) return "[flair word list is empty]";
    return "[flair words (" + ws.size() + "): " + String.join(", ", ws) + "]";
  }

  private static String executeTokenFooter(final JsonObject cmd) {
    if (!cmd.has("enabled") || cmd.get("enabled").isJsonNull()) {
      return "[token footer is " + (TokenStatsFooter.enabled() ? "on" : "off") + "]";
    }
    final boolean on = cmd.get("enabled").getAsBoolean();
    TokenStatsFooter.setEnabled(on);
    return "[token footer " + (on ? "enabled" : "disabled") + "]";
  }

  // ========== REMINDERS ==========

  private static String executeSetReminder(final JsonObject cmd, final String channelId) {
    try {
      final String userId = cmd.has("user_id") ? cmd.get("user_id").getAsString() : null;
      final String message = cmd.has("message") ? cmd.get("message").getAsString() : null;
      final String triggerTimeStr = cmd.has("trigger_time")
          ? cmd.get("trigger_time").getAsString() : null;

      if (userId == null || message == null || triggerTimeStr == null) {
        return "[set_reminder: missing required fields: user_id, message, trigger_time]";
      }

      // Reminders are always delivered to the user's DMs, never posted in-channel (per user
      // request). Any channel_id/dm hint in the command is ignored - the DM marker is persisted
      // via channel_id so the reminder still fires as a DM after a restart replay.
      final String targetChannelId = ReminderScheduler.dmTarget(userId);

      final java.time.OffsetDateTime triggerTime = java.time.OffsetDateTime.parse(triggerTimeStr);
      return ReminderScheduler.schedule(userId, targetChannelId, message, triggerTime);
    } catch (final Exception e) {
      logger.error("Failed to set reminder", e);
      return "[set_reminder failed: " + e.getMessage() + "]";
    }
  }

  static String executeCancelReminder(final JsonObject cmd) {
    try {
      return cmd.has("id")
          ? ReminderScheduler.cancel(cmd.get("id").getAsLong())
          : "[cancel_reminder: missing required field: id]";
    } catch (final RuntimeException e) {
      return "[cancel_reminder failed: " + e.getMessage() + "]";
    }
  }

  // ========== READY CHECKS ==========

  /**
   * Null when {@code requester} may act on ready checks in {@code target}: the owner anywhere,
   * everyone else only in the server they asked from.
   */
  static String readyCheckScopeError(final Member requester, final boolean owner,
      final net.dv8tion.jda.api.entities.channel.middleman.GuildChannel target) {
    if (owner) {
      return null;
    }
    if (requester == null || target == null
        || !requester.getGuild().getId().equals(target.getGuild().getId())) {
      return "[ready checks can only be changed in your own server]";
    }
    return null;
  }

  private static String executeSetReadyCheck(final JDA jda, final String channelId,
      final JsonObject cmd, final Member requester, final String triggerMessageId,
      final boolean owner) {
    if (requester == null) {
      return "[set_ready_check needs a requesting user]";
    }
    final String targetChannelId = cmd.has("channel_id")
        ? cmd.get("channel_id").getAsString() : channelId;
    final TextChannel channel = jda.getTextChannelById(targetChannelId);
    if (channel == null) {
      return "[set_ready_check: channel not found]";
    }
    final String scopeError = readyCheckScopeError(requester, owner, channel);
    if (scopeError != null) {
      return scopeError;
    }
    final Guild guild = channel.getGuild();
    final String guildId = guild.getId();
    // Part of a ready-check rescue where the clicker pressed Maybe/Pass: don't auto-ready them
    // (the rescue applies their real pick afterwards, and a ready could complete the check).
    final com.projects.listeners.ReadyCheckRescue.Action rescuePick =
        com.projects.listeners.ReadyCheckRescue.pendingAction(triggerMessageId, requester.getId());
    final boolean autoReady = rescuePick == null
        || rescuePick == com.projects.listeners.ReadyCheckRescue.Action.READY;

    // Read the time before touching anything: an unreadable one used to mean "ready now".
    final Long timerMinutes;
    try {
      timerMinutes = readyTimerMinutes(cmd, requester.getId(), OffsetDateTime.now());
    } catch (final RuntimeException e) {
      return "[set_ready_check: can't read the time '" + cmd.get("time").getAsString()
          + "', nothing was set. Use ISO 8601 with an offset, at most 24 hours ahead, or ask them]";
    }

    // If a check is already running in this channel, join it instead of posting a
    // duplicate - mirrors what typing 'r' does.
    final String existing =
        com.projects.ReadyCheckManager.findActiveReadyCheckInChannel(guildId, targetChannelId);
    if (existing != null) {
      com.projects.ReadyCheckManager.ensureUserInReadyCheck(existing, requester.getId());
      if (timerMinutes != null) {
        com.projects.ReadyCheckManager.scheduleReadyAt(
            existing, String.valueOf(timerMinutes), requester.getId(), jda);
      } else if (autoReady) {
        com.projects.ReadyCheckManager.markUserReady(existing, requester.getId());
      }
      com.projects.ReadyCheckManager.updateReadyCheckEmbed(existing, jda);
      if (com.projects.ReadyCheckManager.checkIfAllReady(existing)) {
        com.projects.ReadyCheckManager.notifyAllReady(existing, jda);
      }
      return null;
    }

    // Resolve who to ping. An explicit role_id wins; otherwise use the guild's saved
    // ready-check config - the same source the 'r' command reads - so we spawn the
    // normal default server ready check rather than a bespoke one.
    final List<Member> targets;
    String roleId = null;
    final List<String> userIds = readyCheckUserIds(cmd);
    if (!userIds.isEmpty()) {
      // Exact people (the ready-check rescue rebuilding a lost check) - never the saved default.
      targets = membersFromIds(guild, userIds, requester);
    } else if (cmd.has("role_id") && !cmd.get("role_id").getAsString().isBlank()) {
      roleId = cmd.get("role_id").getAsString();
      final Role role = guild.getRoleById(roleId);
      if (role == null) {
        return "[set_ready_check: role " + roleId + " not found]";
      }
      targets = membersWithRole(guild, role, requester);
    } else {
      final com.projects.ReadyCheckManager.SavedReadyCheck channelList =
          com.projects.readycheck.ReadyCheckOverride.getOverride(targetChannelId, requester.getId());
      final List<com.projects.ReadyCheckManager.SavedReadyCheck> saved =
          com.projects.ReadyCheckManager.getSavedReadyChecks(guildId);
      if (channelList == null && saved.isEmpty()) {
        return "[set_ready_check: no saved ready check configured - set one up with /ready first]";
      }
      final com.projects.ReadyCheckManager.SavedReadyCheck cfg =
          channelList != null ? channelList : saved.get(saved.size() - 1);
      if (cfg.isUserBased()) {
        targets = membersFromIds(guild, cfg.getUserIds(), requester);
      } else {
        final Role role = guild.getRoleById(cfg.getRoleId());
        if (role == null) {
          return "[set_ready_check: saved ready check role not found]";
        }
        roleId = cfg.getRoleId();
        targets = membersWithRole(guild, role, requester);
      }
    }

    if (targets.isEmpty()) {
      return "[set_ready_check: no members to ping]";
    }

    final String description = buildReadyCheckDescription(requester, targets, cmd);

    try {
      final String rcId = roleId != null
          ? com.projects.ReadyCheckManager.createReadyCheck(
              guildId, targetChannelId, requester.getId(), roleId, targets)
          : com.projects.ReadyCheckManager.createUserReadyCheck(
              guildId, targetChannelId, requester.getId(), targets);
      if (!autoReady) {
        com.projects.ReadyCheckManager.getActiveReadyCheck(rcId).getReadyUsers()
            .remove(requester.getId());
      }
      if (timerMinutes != null) {
        com.projects.ReadyCheckManager.scheduleReadyAt(
            rcId, String.valueOf(timerMinutes), requester.getId(), jda);
      }
      com.projects.ReadyCheckManager.sendReadyCheck(rcId, channel, targets, requester, description);
      logger.info("Created ready check {} in #{} pinging {}", rcId, channel.getName(),
          roleId != null ? "role " + roleId : targets.size() + " users");
    } catch (final Exception e) {
      logger.error("Failed to create ready check", e);
      return "[set_ready_check failed: " + e.getMessage() + "]";
    }

    // Optional: fire a reminder that pings the role at the scheduled play time.
    if (roleId != null && cmd.has("time") && !cmd.get("time").getAsString().isBlank()) {
      try {
        final OffsetDateTime trigger = resolveReadyCheckTime(cmd, requester.getId());
        final String label = cmd.has("message") ? " " + cmd.get("message").getAsString() : "";
        ReminderScheduler.schedule(requester.getId(), targetChannelId,
            ("⏰ ready check time! <@&" + roleId + ">" + label).trim(), trigger);
      } catch (final Exception e) {
        logger.warn("set_ready_check: could not schedule reminder: {}", e.getMessage());
        return "[ready check posted, but couldn't parse the time for a reminder: " + e.getMessage() + "]";
      }
    }
    return null;
  }

  /** set_ready_check's optional "user_ids": a JSON array or a comma/space list of ids/mentions. */
  static List<String> readyCheckUserIds(final JsonObject cmd) {
    final List<String> out = new ArrayList<>();
    if (!cmd.has("user_ids") || cmd.get("user_ids").isJsonNull()) {
      return out;
    }
    final var v = cmd.get("user_ids");
    final List<String> raw = new ArrayList<>();
    if (v.isJsonArray()) {
      v.getAsJsonArray().forEach(e -> raw.add(e.getAsString()));
    } else {
      raw.addAll(java.util.Arrays.asList(v.getAsString().split("[,\\s]+")));
    }
    for (final String r : raw) {
      final String id = r.replaceAll("\\D", "");
      if (!id.isEmpty() && !out.contains(id)) {
        out.add(id);
      }
    }
    return out;
  }

  /** Non-bot holders of {@code role}, excluding the initiator (added back on creation). */
  private static List<Member> membersWithRole(
      final Guild guild, final Role role, final Member requester) {
    final List<Member> out = new ArrayList<>();
    for (final Member m : guild.getMembersWithRoles(role)) {
      if (!m.getUser().isBot() && !m.getId().equals(requester.getId())) {
        out.add(m);
      }
    }
    return out;
  }

  /** Resolves saved user IDs to members, excluding the initiator and any bots. */
  private static List<Member> membersFromIds(
      final Guild guild, final List<String> userIds, final Member requester) {
    final List<Member> out = new ArrayList<>();
    if (userIds == null) {
      return out;
    }
    for (final String uid : userIds) {
      if (uid.equals(requester.getId())) {
        continue;
      }
      final Member m = guild.getMemberById(uid);
      if (m != null && !m.getUser().isBot()) {
        out.add(m);
      }
    }
    return out;
  }

  /** Standard "X started a ready check for N users" text, with an optional rally note. */
  private static String buildReadyCheckDescription(
      final Member initiator, final List<Member> targets, final JsonObject cmd) {
    final int totalUsers = targets.size() + 1;
    final String base = "**" + initiator.getEffectiveName()
        + "** started a ready check for " + totalUsers + " users";
    if (cmd.has("message") && !cmd.get("message").getAsString().isBlank()) {
      return cmd.get("message").getAsString() + "\n\n" + base;
    }
    return base;
  }

  /** Whole minutes from now until the command's time, or null for no time / right now. */
  static Long readyTimerMinutes(final JsonObject cmd, final String userId, final OffsetDateTime now) {
    if (!cmd.has("time") || cmd.get("time").getAsString().isBlank()) {
      return null;
    }
    final long secs = java.time.Duration.between(now, resolveReadyCheckTime(cmd, userId)).getSeconds();
    final long minutes = Math.round(secs / 60.0);
    if (minutes > 1440) {
      throw new IllegalArgumentException("more than 24 hours ahead");
    }
    if (minutes < -2) {
      // Null means "ready now", which is never what a wrong date or am/pm meant.
      throw new IllegalArgumentException("that time is already past");
    }
    return minutes >= 1 ? minutes : null;
  }

  private static OffsetDateTime resolveReadyCheckTime(final JsonObject cmd, final String userId) {
    final String time = cmd.get("time").getAsString().trim();
    try {
      return OffsetDateTime.parse(time); // ISO 8601 with offset
    } catch (final DateTimeParseException ignored) {
      ZoneId zone = cmd.has("timezone")
          ? ReadyCheckIntentDetector.resolveTimezone(cmd.get("timezone").getAsString()) : null;
      if (zone == null) {
        zone = ReadyCheckIntentDetector.timezoneFrom(time, UserTimezone.getTimezone(userId));
      }
      return ReadyCheckIntentDetector.nextOccurrence(time, zone, ZonedDateTime.now(zone));
    }
  }

  private static String executeAddToReadyCheck(final JDA jda, final String channelId,
      final JsonObject cmd, final Member requester, final boolean owner) {
    if (!cmd.has("user_id")) {
      return "[add_to_ready_check requires 'user_id']";
    }
    final String userId = cmd.get("user_id").getAsString().replaceAll("\\D", "");
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, 
        cmd.has("channel_id") ? cmd.get("channel_id").getAsString() : channelId);
    String rcId = cmd.has("id") ? cmd.get("id").getAsString() : null;
    if (rcId == null && channel != null) {
      rcId = com.projects.ReadyCheckManager.findActiveReadyCheckInChannel(
          channel.getGuild().getId(), channel.getId());
    }
    if (rcId == null || com.projects.ReadyCheckManager.getActiveReadyCheck(rcId) == null) {
      return "[no active ready check in that channel]";
    }
    final String scopeError = readyCheckScopeError(requester, owner,
        jda.getGuildChannelById(com.projects.ReadyCheckManager.getActiveReadyCheck(rcId).getChannelId()));
    if (scopeError != null) {
      return scopeError;
    }
    if (!com.projects.ReadyCheckManager.addUserToReadyCheck(rcId, userId)) {
      return "[user " + userId + " is already in ready check " + rcId + "]";
    }
    com.projects.ReadyCheckManager.updateReadyCheckEmbed(rcId, jda);
    logger.info("Added {} to ready check {}", userId, rcId);
    return "[added user " + userId + " to ready check " + rcId + "]";
  }

  private static String executeCancelReadyCheck(final JDA jda, final String channelId,
      final JsonObject cmd, final Member requester, final boolean owner) {
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, 
        cmd.has("channel_id") ? cmd.get("channel_id").getAsString() : channelId);
    String rcId = cmd.has("id") ? cmd.get("id").getAsString() : null;
    if (rcId == null && channel != null) {
      rcId = com.projects.ReadyCheckManager.findActiveReadyCheckInChannel(
          channel.getGuild().getId(), channel.getId());
    }
    if (rcId == null) {
      return "[no active ready check to cancel]";
    }
    final com.projects.ReadyCheckManager.ReadyCheck check =
        com.projects.ReadyCheckManager.getActiveReadyCheck(rcId);
    if (check == null) {
      return "[no active ready check to cancel]";
    }
    final var checkChannel = jda.getGuildChannelById(check.getChannelId());
    final String scopeError = readyCheckScopeError(requester, owner, checkChannel);
    if (scopeError != null) {
      return scopeError;
    }
    // Anyone in the check (or a mod) can call it off - not a stranger from another channel.
    if (!owner && !inReadyCheck(check, requester.getId())
        && !(checkChannel != null && requester.hasPermission(checkChannel,
            net.dv8tion.jda.api.Permission.MESSAGE_MANAGE))) {
      return "[only people in that ready check (or a mod) can cancel it]";
    }
    com.projects.ReadyCheckManager.cancelReadyCheck(rcId, jda);
    logger.info("Cancelled ready check {}", rcId);
    return null;
  }

  static boolean inReadyCheck(final com.projects.ReadyCheckManager.ReadyCheck check,
      final String userId) {
    return userId.equals(check.getInitiatorId()) || check.getTargetUsers().contains(userId)
        || check.getPassedUsers().contains(userId);
  }

  // ========== EXISTING UTILITY METHODS ==========

  /**
   * Locates render-card.js. Defaults to the script in the repo working directory
   * (systemd sets WorkingDirectory to the repo root); CARD_SCRIPT_PATH overrides.
   */
  private static String resolveCardScript() {
    final String override = System.getenv("CARD_SCRIPT_PATH");
    if (override != null && !override.isBlank()) {
      return override;
    }
    return new File(System.getProperty("user.dir"), "scripts/render-card.js").getAbsolutePath();
  }

  /**
   * Renders a card via {@code render-card.js} and returns the temp PNG path (or
   * null on failure). Public so other features can
   * reuse the exact same, already-hardened render pipeline.
   */
  public static String renderCard(final JsonObject cmd) {
    return executeSendCard(cmd);
  }

  private static String executeSendCard(final JsonObject cmd) {
    try {
      final String json = gson.toJson(cmd);
      final ProcessBuilder pb = new ProcessBuilder("node", resolveCardScript(), json);
      pb.redirectErrorStream(false);
      final Process process = pb.start();

      final StringBuilder stdout = new StringBuilder();
      final StringBuilder stderr = new StringBuilder();

      // Both pipes are drained on their own threads. Draining stdout on this
      // thread instead would block until the child closes it, which a wedged
      // Chromium never does - that made the waitFor timeout below unreachable
      // and let one render hang for 8.5 minutes holding this thread.
      final Thread stdoutThread = Thread.startVirtualThread(
          () -> drainStream(process.getInputStream(), stdout));
      final Thread stderrThread = Thread.startVirtualThread(
          () -> drainStream(process.getErrorStream(), stderr));

      final boolean finished = process.waitFor(RENDER_TIMEOUT_SECONDS, TimeUnit.SECONDS);

      if (!finished) {
        killProcessTree(process);
        logger.warn("Card render timed out after {}s - killed node and Chromium",
            RENDER_TIMEOUT_SECONDS);
        return null;
      }

      // Killing the process closes both pipes, so these always terminate.
      stdoutThread.join(3000);
      stderrThread.join(3000);

      if (!stderr.isEmpty()) {
        logger.warn("Card render stderr: {}", stderr.toString().trim());
      }

      if (process.exitValue() != 0) {
        logger.warn("Card render failed with exit code {}", process.exitValue());
        return null;
      }

      final String imagePath = stdout.toString().trim();
      if (imagePath.isEmpty() || !new File(imagePath).exists()) {
        logger.warn("Card render produced no output file");
        return null;
      }

      logger.info("Card rendered to {}", imagePath);
      return imagePath;

    } catch (final Exception e) {
      logger.error("Failed to render card", e);
      return null;
    }
  }

  /** Reads a child stream to EOF into {@code sink}; the caller joins before reading it. */
  private static void drainStream(final java.io.InputStream in, final StringBuilder sink) {
    try (BufferedReader reader =
        new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        sink.append(line).append('\n');
      }
    } catch (final Exception ignored) {
      // A killed child closes the pipe mid-read; nothing useful to report.
    }
  }

  /**
   * Force-kills a render subprocess and everything under it. node leaves its
   * Chromium behind when killed on its own, so descendants are collected first
   * (the parent's exit would otherwise reparent and hide them).
   */
  private static void killProcessTree(final Process process) {
    process.descendants().forEach(ProcessHandle::destroyForcibly);
    process.destroyForcibly();
  }

  private static String executeFetchImage(final JsonObject cmd) {
    if (!cmd.has("url")) {
      logger.warn("send_image action missing url parameter");
      return null;
    }
    final String url = cmd.get("url").getAsString();
    final ImageDownload dl = downloadImage(url);
    if (dl.file() == null) {
      logger.error("Failed to fetch image from URL: {} ({})", url, dl.error());
      return null;
    }
    logger.info("Fetched image from {} to {}", url, dl.file().getAbsolutePath());
    return dl.file().getAbsolutePath();
  }

  /** Result of an image download: {@code file} is null on failure and {@code error} says why. */
  public record ImageDownload(File file, String error) {}

  
  public static ImageDownload downloadImage(final String url) {
    try {
      java.net.URI uri = java.net.URI.create(url);
      // Redirects are followed by hand so every hop is checked: any chatter can name the URL, and
      // the JVM runs outside the sandbox (e.g. the LAN lights API mints tokens on a GET).
      for (int hop = 0; hop < 5; hop++) {
        final String blocked = privateTarget(uri);
        if (blocked != null) {
          return new ImageDownload(null, blocked);
        }
        ImageDownload result =
            attemptImageDownload(uri, "Mozilla/5.0 (compatible; GamerBot/1.0)", null);
        if (result.file() == null && result.error() != null && result.error().startsWith("HTTP 403")) {
          result = attemptImageDownload(uri,
              "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                  + "(KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36",
              uri.getScheme() + "://" + uri.getHost() + "/");
        }
        if (result.file() == null && result.error() != null && result.error().startsWith(REDIRECT)) {
          uri = uri.resolve(result.error().substring(REDIRECT.length()));
          continue;
        }
        return result;
      }
      return new ImageDownload(null, "too many redirects");
    } catch (final Exception e) {
      return new ImageDownload(null, e.getMessage());
    }
  }

  private static final String REDIRECT = "REDIRECT ";

  /** Null when {@code uri} is a public http(s) host, else why it's refused (SSRF guard). */
  static String privateTarget(final java.net.URI uri) {
    final String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
    if (!scheme.equals("http") && !scheme.equals("https") || uri.getHost() == null) {
      return "only public http(s) URLs";
    }
    try {
      for (final java.net.InetAddress a : java.net.InetAddress.getAllByName(uri.getHost())) {
        if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()
            || a.isAnyLocalAddress() || a.isMulticastAddress()
            || (a instanceof java.net.Inet6Address && (a.getAddress()[0] & 0xfe) == 0xfc)) {
          return "refused: " + uri.getHost() + " is a private/internal address";
        }
      }
    } catch (final java.net.UnknownHostException e) {
      return "unknown host " + uri.getHost();
    }
    return null;
  }

  private static ImageDownload attemptImageDownload(final java.net.URI uri, final String userAgent,
      final String referer) throws Exception {
    final java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
        .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(10))
        .build();
    final java.net.http.HttpRequest.Builder rb = java.net.http.HttpRequest.newBuilder()
        .uri(uri)
        .timeout(Duration.ofSeconds(25))
        .header("User-Agent", userAgent)
        .header("Accept", "image/avif,image/webp,image/png,image/jpeg,image/*;q=0.9,*/*;q=0.8")
        .header("Accept-Language", "en-US,en;q=0.9");
    if (referer != null) rb.header("Referer", referer);
    final java.net.http.HttpResponse<byte[]> resp =
        client.send(rb.build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray());
    if (resp.statusCode() >= 300 && resp.statusCode() < 400) {
      return new ImageDownload(null, REDIRECT + resp.headers().firstValue("location").orElse("/"));
    }
    if (resp.statusCode() >= 400) {
      return new ImageDownload(null, "HTTP " + resp.statusCode() + " from " + uri.getHost());
    }

    String ext = "jpg";
    final String contentType = resp.headers().firstValue("content-type").orElse("");
    if (contentType.contains("png")) ext = "png";
    else if (contentType.contains("gif")) ext = "gif";
    else if (contentType.contains("webp")) ext = "webp";
    else if (contentType.isEmpty() || !contentType.contains("jpeg")) {
      final String path = uri.getPath().toLowerCase();
      if (path.endsWith(".png")) ext = "png";
      else if (path.endsWith(".gif")) ext = "gif";
      else if (path.endsWith(".webp")) ext = "webp";
    }

    final File tmpFile = File.createTempFile("fetched_", "." + ext);
    try (final java.io.FileOutputStream out = new java.io.FileOutputStream(tmpFile)) {
      out.write(resp.body());
    }
    return new ImageDownload(tmpFile, null);
  }

  private static MessageEmbed buildEmbed(final JsonObject cmd) {
    final EmbedBuilder eb = new EmbedBuilder();
    if (cmd.has("title")) eb.setTitle(cmd.get("title").getAsString());
    if (cmd.has("description")) eb.setDescription(cmd.get("description").getAsString());
    if (cmd.has("color")) {
      eb.setColor(Color.decode(cmd.get("color").getAsString()));
    } else {
      eb.setColor(Color.decode("#5865F2"));
    }
    if (cmd.has("fields")) {
      final JsonArray fields = cmd.getAsJsonArray("fields");
      for (final JsonElement field : fields) {
        final JsonObject f = field.getAsJsonObject();
        final String name = f.get("name").getAsString();
        final String value = f.get("value").getAsString();
        final boolean inline = f.has("inline") && f.get("inline").getAsBoolean();
        eb.addField(name, value, inline);
      }
    }
    return eb.build();
  }

  // ========== EMOJI MANAGEMENT ==========

  private static String executeCreateEmoji(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_GUILD_EXPRESSIONS);
    if (err != null) return err;

    if (!cmd.has("name") || !cmd.has("url")) {
      return "[create_emoji requires 'name' and 'url']";
    }

    final String name = cmd.get("name").getAsString().replaceAll("[^a-zA-Z0-9_]", "_");
    if (name.length() < 2 || name.length() > 32) {
      return "[Emoji name must be 2-32 characters: '" + name + "']";
    }

    final String url = cmd.get("url").getAsString();
    try {
      final java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
          .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
          .build();
      final java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
          .uri(java.net.URI.create(url))
          .header("User-Agent", "Mozilla/5.0 (compatible; DiscordBot)")
          .build();
      final java.net.http.HttpResponse<byte[]> resp =
          client.send(req, java.net.http.HttpResponse.BodyHandlers.ofByteArray());

      if (resp.statusCode() != 200) {
        return "[Failed to download emoji image: HTTP " + resp.statusCode() + "]";
      }

      final byte[] data = resp.body();
      if (data.length > 256_000) {
        return "[Emoji image too large (" + (data.length / 1024) + "KB) - Discord max is 256KB]";
      }

      final Icon icon = Icon.from(data);
      final var emoji = guild.createEmoji(name, icon).complete();
      logger.info("Created emoji '{}' (id: {})", name, emoji.getId());
      return null;
    } catch (final Exception e) {
      logger.error("Failed to create emoji '{}'", name, e);
      return "[Failed to create emoji '" + name + "': " + e.getMessage() + "]";
    }
  }

  /**
   * Uploads an application (bot-owned) emoji from a direct image URL. Idempotent: if one with
   * the same name already exists it is returned instead. The result text is the emoji mention
   * ({@code <:name:id>}) so the caller can use it straight away.
   */
  private static String executeCreateAppEmoji(final JDA jda, final Guild guild,
      final JsonObject cmd, final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_GUILD_EXPRESSIONS);
    if (err != null) return err;
    if (!cmd.has("name") || !cmd.has("url")) {
      return "[create_app_emoji requires 'name' and 'url']";
    }
    final String name = sanitizeEmojiName(cmd.get("name").getAsString());
    if (name.length() < 2 || name.length() > 32) {
      return "[Emoji name must be 2-32 characters: '" + name + "']";
    }
    try {
      for (final var e : jda.retrieveApplicationEmojis().complete()) {
        if (e.getName().equalsIgnoreCase(name)) {
          return "[app emoji already exists] " + e.getAsMention();
        }
      }
      final java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
          .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
          .connectTimeout(java.time.Duration.ofSeconds(10))
          .build();
      final java.net.http.HttpResponse<byte[]> resp = client.send(
          java.net.http.HttpRequest.newBuilder()
              .uri(java.net.URI.create(cmd.get("url").getAsString()))
              .timeout(java.time.Duration.ofSeconds(20))
              .header("User-Agent", "Mozilla/5.0 (compatible; DiscordBot)")
              .build(),
          java.net.http.HttpResponse.BodyHandlers.ofByteArray());
      if (resp.statusCode() != 200) {
        return "[Failed to download emoji image: HTTP " + resp.statusCode() + "]";
      }
      if (resp.body().length > 256_000) {
        return "[Emoji image too large (" + (resp.body().length / 1024) + "KB) - max is 256KB]";
      }
      final var emoji = jda.createApplicationEmoji(name, Icon.from(resp.body())).complete();
      logger.info("Created application emoji '{}' (id: {})", name, emoji.getId());
      return "[created app emoji] " + emoji.getAsMention();
    } catch (final Exception e) {
      logger.error("Failed to create application emoji '{}'", name, e);
      return "[Failed to create app emoji '" + name + "': " + e.getMessage() + "]";
    }
  }

  /** Discord emoji names allow only letters, digits and underscores. */
  static String sanitizeEmojiName(final String raw) {
    return raw == null ? "" : raw.replaceAll("[^a-zA-Z0-9_]", "_");
  }

  private static String executeDeleteEmoji(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_GUILD_EXPRESSIONS);
    if (err != null) return err;

    if (!cmd.has("emoji_id") && !cmd.has("name")) {
      return "[delete_emoji requires 'emoji_id' or 'name']";
    }

    try {
      net.dv8tion.jda.api.entities.emoji.RichCustomEmoji target = null;
      if (cmd.has("emoji_id")) {
        target = guild.getEmojiById(cmd.get("emoji_id").getAsString());
      } else {
        final String name = cmd.get("name").getAsString();
        target = guild.getEmojisByName(name, true).stream().findFirst().orElse(null);
      }

      if (target == null) return "[Emoji not found]";
      target.delete().complete();
      logger.info("Deleted emoji '{}'", target.getName());
    } catch (final Exception e) {
      return "[Failed to delete emoji: " + e.getMessage() + "]";
    }
    return null;
  }

  // ========== STICKERS ==========

  private static String executeCreateSticker(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_GUILD_EXPRESSIONS);
    if (err != null) return err;
    if (!cmd.has("name") || !cmd.has("url") || !cmd.has("tag")) {
      return "[create_sticker requires 'name', 'url' (png/apng, 320x320 recommended) and 'tag' "
          + "(one related unicode emoji, e.g. \"😭\")]";
    }
    final String name = cmd.get("name").getAsString();
    final String description = cmd.has("description") ? cmd.get("description").getAsString() : "";
    try {
      final java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
          .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
          .build();
      final java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
          .uri(java.net.URI.create(cmd.get("url").getAsString()))
          .header("User-Agent", "Mozilla/5.0 (compatible; DiscordBot)")
          .build();
      final java.net.http.HttpResponse<byte[]> resp =
          client.send(req, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
      if (resp.statusCode() != 200) {
        return "[Failed to download sticker image: HTTP " + resp.statusCode() + "]";
      }
      if (resp.body().length > 512_000) {
        return "[Sticker image too large (" + (resp.body().length / 1024) + "KB) - max 512KB]";
      }
      final var sticker = guild.createSticker(name, description,
          net.dv8tion.jda.api.utils.FileUpload.fromData(resp.body(), "sticker.png"),
          List.of(cmd.get("tag").getAsString())).complete();
      logger.info("Created sticker '{}' (id: {})", name, sticker.getId());
      return null;
    } catch (final Exception e) {
      logger.error("Failed to create sticker '{}'", name, e);
      return "[Failed to create sticker: " + e.getMessage() + "]";
    }
  }

  private static String executeDeleteSticker(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_GUILD_EXPRESSIONS);
    if (err != null) return err;
    if (!cmd.has("sticker_id")) return "[delete_sticker requires 'sticker_id']";
    try {
      guild.deleteSticker(net.dv8tion.jda.api.entities.sticker.StickerSnowflake.fromId(
          cmd.get("sticker_id").getAsString())).complete();
      return null;
    } catch (final Exception e) {
      return "[Failed to delete sticker: " + e.getMessage() + "]";
    }
  }

  // ========== MORE MESSAGE TOOLS ==========

  /** Edits one of R's own previous messages in place. */
  private static String executeEditMessage(final JDA jda, final String channelId,
      final JsonObject cmd, final String requesterId, final boolean owner) {
    final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel =
        com.projects.util.MsgChannels.messageChannel(jda,
            cmd.has("channel_id") ? cmd.get("channel_id").getAsString() : channelId);
    if (channel == null) return null;
    if (!cmd.has("message_id") || (!cmd.has("content") && !cmd.has("embed"))) {
      return "[edit_message requires 'message_id' and 'content' and/or 'embed']";
    }
    final String denied = PostGuard.changeDenied(cmd.get("message_id").getAsString(),
        requesterId, owner);
    if (denied != null) return "[edit_message refused: " + denied + "]";
    try {
      final Message msg =
          channel.retrieveMessageById(cmd.get("message_id").getAsString()).complete();
      if (msg.getAuthor().getIdLong() != jda.getSelfUser().getIdLong()) {
        return "[edit_message can only edit the bot's own messages]";
      }
      msg.editMessage(editRequest(cmd)).complete();
      return null;
    } catch (final Exception e) {
      return "[Failed to edit message: " + e.getMessage() + "]";
    }
  }

  /** The edit for edit_message: new content and/or a replacement embed (send_embed shape). */
  static net.dv8tion.jda.api.utils.messages.MessageEditData editRequest(final JsonObject cmd) {
    final var b = new net.dv8tion.jda.api.utils.messages.MessageEditBuilder();
    if (cmd.has("content")) {
      b.setContent(suppressUrlEmbeds(cmd.get("content").getAsString()));
    }
    if (cmd.has("embed") && cmd.get("embed").isJsonObject()) {
      b.setEmbeds(buildEmbed(cmd.getAsJsonObject("embed")));
    }
    return b.build();
  }

  /** Posts a native Discord poll in the current channel. */
  private static String executeSendPoll(final JDA jda, final String channelId,
      final JsonObject cmd) {
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, channelId);
    if (channel == null) return null;
    if (!cmd.has("question") || !cmd.has("answers")
        || !cmd.get("answers").isJsonArray()) {
      return "[send_poll requires 'question' and 'answers' (array of 2-10 strings)]";
    }
    final JsonArray answers = cmd.getAsJsonArray("answers");
    if (answers.size() < 2 || answers.size() > 10) {
      return "[send_poll needs 2-10 answers, got " + answers.size() + "]";
    }
    try {
      final var poll = net.dv8tion.jda.api.utils.messages.MessagePollData
          .builder(cmd.get("question").getAsString());
      for (final JsonElement a : answers) {
        poll.addAnswer(a.getAsString());
      }
      final long hours = cmd.has("duration_hours") ? cmd.get("duration_hours").getAsLong() : 24;
      poll.setDuration(Duration.ofHours(Math.max(1, Math.min(hours, 7 * 24))));
      poll.setMultiAnswer(cmd.has("multi") && cmd.get("multi").getAsBoolean());
      channel.sendMessagePoll(poll.build()).complete();
      return null;
    } catch (final Exception e) {
      return "[Failed to send poll: " + e.getMessage() + "]";
    }
  }

  /** Lists the pinned messages of the current (or given) channel. */
  private static String executeListPins(final JDA jda, final String channelId,
      final JsonObject cmd) {
    final String targetId = cmd.has("channel_id") ? cmd.get("channel_id").getAsString() : channelId;
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, targetId);
    if (channel == null) return "[Channel not found]";
    try {
      final List<Message> pins = channel.retrievePinnedMessages().complete();
      if (pins.isEmpty()) return "[No pinned messages in #" + channel.getName() + "]";
      final StringBuilder sb = new StringBuilder("[Pins in #" + channel.getName() + ":");
      for (int i = 0; i < pins.size() && i < 25; i++) {
        final Message m = pins.get(i);
        final String snippet = m.getContentDisplay().length() > 80
            ? m.getContentDisplay().substring(0, 80) + "..." : m.getContentDisplay();
        sb.append("\n").append(m.getId()).append(" | ").append(m.getAuthor().getName())
            .append(": ").append(snippet.isBlank() ? "(attachment/embed)" : snippet);
      }
      return sb.append("]").toString();
    } catch (final Exception e) {
      return "[Failed to list pins: " + e.getMessage() + "]";
    }
  }

  /** Reports who reacted with what on a message. */
  private static String executeGetReactions(final JDA jda, final String channelId,
      final JsonObject cmd) {
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, channelId);
    if (channel == null) return null;
    if (!cmd.has("message_id")) return "[get_reactions requires 'message_id']";
    try {
      final Message msg =
          channel.retrieveMessageById(cmd.get("message_id").getAsString()).complete();
      if (msg.getReactions().isEmpty()) return "[No reactions on that message]";
      final StringBuilder sb = new StringBuilder("[Reactions:");
      for (final var reaction : msg.getReactions()) {
        final String users = reaction.retrieveUsers().complete().stream()
            .limit(20).map(u -> u.getName()).collect(Collectors.joining(", "));
        sb.append("\n").append(reaction.getEmoji().getFormatted())
            .append(" x").append(reaction.getCount()).append(" - ").append(users);
      }
      return sb.append("]").toString();
    } catch (final Exception e) {
      return "[Failed to get reactions: " + e.getMessage() + "]";
    }
  }

  
  private static String executeSendWebhook(final JDA jda, final String channelId,
      final JsonObject cmd, final Member requester) {
    final String err = requirePermission(requester, Permission.MANAGE_WEBHOOKS);
    if (err != null) return err;
    if (!cmd.has("name") || !cmd.has("message")) {
      return "[send_webhook requires 'name' (display name) and 'message'; "
          + "optional 'avatar_url' and 'channel_id']";
    }
    final String targetId = cmd.has("channel_id") ? cmd.get("channel_id").getAsString() : channelId;
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, targetId);
    if (channel == null) return "[Channel not found]";
    try {
      final var hook = channel.retrieveWebhooks().complete().stream()
          .filter(w -> "R-hook".equals(w.getName()))
          .findFirst()
          .orElseGet(() -> channel.createWebhook("R-hook").complete());
      final var client = net.dv8tion.jda.api.entities.WebhookClient.createClient(jda, hook.getUrl());
      final var send = client.sendMessage(cmd.get("message").getAsString())
          .setUsername(cmd.get("name").getAsString());
      if (cmd.has("avatar_url")) {
        send.setAvatarUrl(cmd.get("avatar_url").getAsString());
      }
      send.complete();
      return null;
    } catch (final Exception e) {
      return "[Failed to send webhook message: " + e.getMessage() + "]";
    }
  }

  // ========== THREADS / EVENTS / VOICE EXTRAS ==========

  /** archive / unarchive / lock / unlock / delete a thread. */
  private static String executeManageThread(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_THREADS);
    if (err != null) return err;
    if (!cmd.has("thread_id") || !cmd.has("op")) {
      return "[manage_thread requires 'thread_id' and 'op' (archive/unarchive/lock/unlock/delete)]";
    }
    final var thread = guild.getThreadChannelById(cmd.get("thread_id").getAsString());
    if (thread == null) return "[Thread not found]";
    try {
      switch (cmd.get("op").getAsString().toLowerCase()) {
        case "archive" -> thread.getManager().setArchived(true).complete();
        case "unarchive" -> thread.getManager().setArchived(false).complete();
        case "lock" -> thread.getManager().setLocked(true).complete();
        case "unlock" -> thread.getManager().setLocked(false).complete();
        case "delete" -> thread.delete().complete();
        default -> {
          return "[Unknown thread op - use archive/unarchive/lock/unlock/delete]";
        }
      }
      return null;
    } catch (final Exception e) {
      return "[Failed to manage thread: " + e.getMessage() + "]";
    }
  }

  /** Lists the guild's scheduled events. */
  private static String executeListEvents(final Guild guild) {
    final String err = requireGuild(guild);
    if (err != null) return err;
    final List<ScheduledEvent> events = guild.getScheduledEvents();
    if (events.isEmpty()) return "[No scheduled events]";
    final StringBuilder sb = new StringBuilder("[Scheduled events:");
    for (final ScheduledEvent e : events) {
      sb.append("\n").append(e.getId()).append(" | ").append(e.getName())
          .append(" | ").append(e.getStartTime())
          .append(" | ").append(e.getStatus());
    }
    return sb.append("]").toString();
  }

  /** Edits an existing scheduled event's name/description/times/location. */
  private static String executeEditEvent(final Guild guild, final JsonObject cmd,
      final Member requester) {
    String err = requireGuild(guild);
    if (err != null) return err;
    err = requirePermission(requester, Permission.MANAGE_EVENTS);
    if (err != null) return err;
    if (!cmd.has("event_id")) return "[edit_event requires 'event_id']";
    final ScheduledEvent event = guild.getScheduledEventById(cmd.get("event_id").getAsString());
    if (event == null) return "[Event not found]";
    try {
      final var mgr = event.getManager();
      if (cmd.has("name")) mgr.setName(cmd.get("name").getAsString());
      if (cmd.has("description")) mgr.setDescription(cmd.get("description").getAsString());
      if (cmd.has("start_time")) mgr.setStartTime(OffsetDateTime.parse(cmd.get("start_time").getAsString()));
      if (cmd.has("end_time")) mgr.setEndTime(OffsetDateTime.parse(cmd.get("end_time").getAsString()));
      if (cmd.has("location")) mgr.setLocation(cmd.get("location").getAsString());
      mgr.complete();
      return null;
    } catch (final DateTimeParseException e) {
      return "[Invalid time format - use ISO 8601 with offset, e.g. 2026-07-04T20:00:00-04:00]";
    } catch (final Exception e) {
      return "[Failed to edit event: " + e.getMessage() + "]";
    }
  }

  /** Sets the little status line on a voice channel. */
  private static String executeSetVoiceStatus(final Guild guild, final JsonObject cmd,
      final Member requester) {
    final String err = requireGuild(guild);
    if (err != null) return err;
    if (!cmd.has("channel_id")) return "[set_voice_status requires 'channel_id' and 'status']";
    final VoiceChannel vc = guild.getVoiceChannelById(cmd.get("channel_id").getAsString());
    if (vc == null) return "[Voice channel not found]";
    try {
      vc.modifyStatus(cmd.has("status") ? cmd.get("status").getAsString() : "").complete();
      return null;
    } catch (final Exception e) {
      return "[Failed to set voice status: " + e.getMessage() + "]";
    }
  }

  // ========== BOT AVATAR ==========

  private static String executeSetBotAvatar(final JDA jda, final JsonObject cmd,
      final boolean owner) {
    if (!cmd.has("url")) return "[set_bot_avatar requires 'url']";
    String url = cmd.get("url").getAsString();

    // Discord CDN serves WEBP but Java ImageIO can't read it - switch to PNG
    if (url.contains("cdn.discordapp.com") && url.contains(".webp")) {
      url = url.replace(".webp", ".png");
    }

    File tmp = null;
    try {
      final String lower = url.split("\\?")[0].toLowerCase();
      final String ext = lower.endsWith(".png") ? ".png"
          : lower.endsWith(".gif") ? ".gif"
          : ".jpg";
      tmp = File.createTempFile("r_pfp_url_", ext);

      final java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
      final java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
          .uri(java.net.URI.create(url))
          .header("User-Agent", "Mozilla/5.0 (compatible; DiscordBot)")
          .build();
      client.send(req, java.net.http.HttpResponse.BodyHandlers.ofFile(tmp.toPath()));

      com.projects.ReadyCheckManager.setManualAvatar(tmp);
      logger.info("Bot avatar set from URL: {}", url);
      return owner && PersonaAvatar.adoptLive(tmp)
          ? "[avatar set, and saved as this persona's picture]" : null;
    } catch (final Exception e) {
      logger.error("Failed to set bot avatar from URL: {}", url, e);
      return "[Failed to set bot avatar: " + e.getMessage() + "]";
    } finally {
      if (tmp != null && tmp.exists()) tmp.delete();
    }
  }

  /**
   * Resolves a user's avatar URL via JDA. {@code user_id} of "self" returns the bot's own
   * effective avatar. Returns null if {@code user_id} is missing or the user cannot be resolved.
   */
  private static String resolveAvatarUrl(final JDA jda, final JsonObject cmd) {
    if (!cmd.has("user_id")) return null;
    final String userId = cmd.get("user_id").getAsString();
    int size = cmd.has("size") ? cmd.get("size").getAsInt() : 512;
    if (size != 512 && size != 1024) size = 512;

    final String baseUrl;
    if ("self".equalsIgnoreCase(userId)) {
      baseUrl = jda.getSelfUser().getEffectiveAvatarUrl();
    } else {
      try {
        baseUrl = jda.retrieveUserById(userId).complete().getEffectiveAvatarUrl();
      } catch (final Exception e) {
        logger.error("get_avatar failed to resolve user {}", userId, e);
        return null;
      }
    }
    return baseUrl + "?size=" + size;
  }

  // ========== LEAGUE DATA ==========

  private static String executeLeagueFetch() {
    Thread.startVirtualThread(() -> {
      try {
        com.projects.league.LeagueDataStore.fetchAndSaveAll();
      } catch (final Exception e) {
        logger.error("league_fetch background task failed", e);
      }
    });
    return "[league data fetch started - files will be saved to logs/league/]";
  }

  // ========== PRESENCE ==========

  private static String executePresence(final Guild guild, final JsonObject cmd) {
    final String err = requireGuild(guild);
    if (err != null) return err;
    if (!cmd.has("user_id")) return "[get_presence requires 'user_id']";

    final String userId = cmd.get("user_id").getAsString();
    final Member member = guild.getMemberById(userId);
    if (member == null) return "[Member not found or not cached]";

    final StringBuilder sb = new StringBuilder();
    sb.append("[presence for ").append(member.getEffectiveName())
        .append(": status=").append(member.getOnlineStatus().getKey());
    final List<Activity> activities = member.getActivities();
    if (activities.isEmpty()) {
      sb.append(", no activities");
    } else {
      for (final Activity a : activities) {
        sb.append("; ").append(a.getType().name().toLowerCase()).append("=").append(a.getName());
        if (a.getState() != null && !a.getState().isBlank()) {
          sb.append(" (").append(a.getState()).append(")");
        }
      }
    }
    return sb.append("]").toString();
  }

  public record Result(String text, List<MessageEmbed> embeds, List<String> imagePaths,
      List<String> gifUrls, boolean rebuildRequested,
      List<String> postedIds) {
    public boolean hasEmbeds() { return embeds != null && !embeds.isEmpty(); }
    public boolean hasText() { return text != null && !text.isEmpty(); }
    public boolean hasImages() { return imagePaths != null && !imagePaths.isEmpty(); }
    public boolean hasGifs() { return gifUrls != null && !gifUrls.isEmpty(); }
  }
}
