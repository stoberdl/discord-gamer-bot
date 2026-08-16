package com.projects.listeners;

import static com.projects.apex.ApexRankEmoji.emojiFor;

import com.projects.apex.AlsApiClient;
import com.projects.apex.AlsApiClient.RankSnapshot;
import com.projects.apex.ApexConfig;
import com.projects.apex.ApexLegendEmoji;
import com.projects.apex.ApexRoster;
import com.projects.apex.ApexSessionManager;
import java.util.List;
import java.util.Optional;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handles the {@code /apextrack} and {@code /apexsession} slash commands. */
public final class ApexCommandListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(ApexCommandListener.class);

  @Override
  public void onSlashCommandInteraction(@NotNull final SlashCommandInteractionEvent event) {
    try {
      switch (event.getName()) {
        case "apextrack" -> handleApexTrack(event);
        case "apexsession" -> handleApexSession(event);
        case "apexrank" -> handleRankLookup(event);
        default -> { /* not ours */ }
      }
    } catch (final RuntimeException e) {
      logger.error("Apex command failed", e);
      if (event.isAcknowledged()) {
        event.getHook().sendMessage("❌ Something went wrong running that command.").queue();
      } else {
        event.reply("❌ Something went wrong running that command.").setEphemeral(true).queue();
      }
    }
  }

  private void handleApexSession(final SlashCommandInteractionEvent event) {
    final String sub = event.getSubcommandName();
    if ("start".equals(sub)) {
      final String who = event.getUser().getEffectiveName();
      final boolean started = ApexSessionManager.forceStart(who);
      event.reply(started
          ? "🎮 Apex session started - tracking roster, message incoming."
          : "⚠️ Session already active. Use `/apexsession status` to check it.").queue();
    } else if ("stop".equals(sub)) {
      final boolean stopped = ApexSessionManager.forceStop();
      event.reply(stopped
          ? "🏁 Apex session stopped - recap posted."
          : "⚠️ No active session to stop.").queue();
    } else {
      event.reply(ApexSessionManager.statusText()).queue();
    }
  }

  private void handleApexTrack(final SlashCommandInteractionEvent event) {
    final String sub = event.getSubcommandName();
    if (sub == null) {
      event.reply("Use `/apextrack add|remove|list|channel`.").setEphemeral(true).queue();
      return;
    }
    switch (sub) {
      case "add" -> handleAdd(event);
      case "remove" -> handleRemove(event);
      case "list" -> handleList(event);
      case "channel" -> handleChannel(event);
      default -> event.reply("Unknown subcommand.").setEphemeral(true).queue();
    }
  }

  private void handleAdd(final SlashCommandInteractionEvent event) {
    final String name = event.getOption("name", OptionMapping::getAsString);
    final String uidOpt = event.getOption("uid", OptionMapping::getAsString);
    final String platform = normalizePlatform(event.getOption("platform", OptionMapping::getAsString));
    final OptionMapping discord = event.getOption("discord");
    final String discordId = discord != null ? discord.getAsUser().getId() : null;

    final boolean hasName = name != null && !name.isBlank();
    final boolean hasUid = uidOpt != null && !uidOpt.isBlank();
    if (!hasName && !hasUid) {
      event.reply("Provide either `name` (EA/Origin in-game name) or `uid`.")
          .setEphemeral(true).queue();
      return;
    }

    event.deferReply().queue();
    final Optional<RankSnapshot> snap = hasUid
        ? AlsApiClient.fetchByUid(uidOpt.trim(), platform)
        : AlsApiClient.fetchByName(name, platform);
    if (snap.isEmpty()) {
      final String what = hasUid ? "UID `" + uidOpt.trim() + "`" : "**" + name + "**";
      event.getHook().sendMessage(
          "❌ Couldn't find " + what + " on **" + platform
              + "**. Check the value and platform (PC, PS4, X1, SWITCH). "
              + "PC/Steam players must use their EA/Origin name.").queue();
      return;
    }
    final RankSnapshot rs = snap.get();
    final String eaName = !rs.eaName().isBlank() ? rs.eaName()
        : (hasName ? name : "uid:" + rs.uid());
    ApexRoster.put(new ApexRoster.Entry(eaName, platform, rs.uid(), discordId));

    final String rpPart = "Unranked".equals(rs.rankLabel())
        ? "currently **Unranked** - placements or new season; RP will start tracking once they're ranked"
        : emojiFor(rs.rankLabel()) + "**" + rs.rankLabel() + "**, **" + rs.rp() + " RP**";
    final String assoc = discordId != null ? " - linked to <@" + discordId + ">" : "";
    event.getHook().sendMessage(
        "✅ Now tracking **" + eaName + "** (" + platform + ") - " + rpPart + assoc + ".").queue();
  }

  private void handleRemove(final SlashCommandInteractionEvent event) {
    final String name = event.getOption("name", OptionMapping::getAsString);
    final boolean removed = ApexRoster.remove(name);
    event.reply(removed
        ? "🗑️ Removed **" + name + "** from the Apex tracking roster."
        : "❓ **" + name + "** isn't on the roster.").queue();
  }

  private void handleList(final SlashCommandInteractionEvent event) {
    final List<ApexRoster.Entry> roster = ApexRoster.all();
    if (roster.isEmpty()) {
      event.reply("The Apex roster is empty. Add a player with `/apextrack add`.").queue();
      return;
    }
    event.deferReply().queue();
    final StringBuilder sb = new StringBuilder("🎯 **Apex tracking roster**\n");
    for (final ApexRoster.Entry e : roster) {
      final String platform = e.platform != null ? e.platform : "PC";
      final Optional<RankSnapshot> snap = e.uid != null && !e.uid.isBlank()
          ? AlsApiClient.fetchByUid(e.uid, platform)
          : AlsApiClient.fetchByName(e.eaName, platform);
      sb.append("• **").append(e.eaName).append("** (").append(platform).append(") - ");
      sb.append(snap.isPresent()
          ? emojiFor(snap.get().rankLabel()) + snap.get().rankLabel()
              + ", " + snap.get().rp() + " RP"
          : "RP unavailable");
      if (e.discordUserId != null && !e.discordUserId.isBlank()) {
        sb.append(" - <@").append(e.discordUserId).append('>');
      }
      sb.append('\n');
      sleep();
    }
    event.getHook().sendMessage(sb.toString()).queue();
  }

  private void handleRankLookup(final SlashCommandInteractionEvent event) {
    final List<ApexRoster.Entry> roster = ApexRoster.all();
    if (roster.isEmpty()) {
      event.reply("Apex roster is empty. Add players with `/apextrack add`.").queue();
      return;
    }
    event.deferReply().queue();
    final StringBuilder sb = new StringBuilder("**Apex Ranks**\n");
    for (final ApexRoster.Entry e : roster) {
      final String platform = e.platform != null ? e.platform : "PC";
      final Optional<RankSnapshot> snap = e.uid != null && !e.uid.isBlank()
          ? AlsApiClient.fetchByUid(e.uid, platform)
          : AlsApiClient.fetchByName(e.eaName, platform);
      sb.append("• **").append(e.eaName).append("** - ");
      if (snap.isPresent()) {
        final RankSnapshot rs = snap.get();
        sb.append(emojiFor(rs.rankLabel()))
            .append(rs.rankLabel()).append(", ").append(rs.rp()).append(" RP");
        if (e.discordUserId != null && !e.discordUserId.isBlank()) {
          sb.append(" - <@").append(e.discordUserId).append('>');
        }
        sb.append('\n');
        final String statusEmoji = rs.inGame() ? "🎮" : rs.online() ? "🟢" : "⚫";
        final String stateText = !rs.currentState().isBlank()
            ? rs.currentState()
            : (rs.online() ? "Online" : "Offline");
        sb.append("  ").append(statusEmoji).append(' ').append(stateText).append('\n');
        final StringBuilder detail = new StringBuilder();
        if (!rs.selectedLegend().isBlank()) {
          detail.append(ApexLegendEmoji.tagFor(rs.selectedLegend())).append(rs.selectedLegend());
        }
        if (rs.level() > 0) {
          if (detail.length() > 0) {
            detail.append(" · ");
          }
          detail.append("Lv").append(rs.level());
        }
        if (detail.length() > 0) {
          sb.append("  ").append(detail).append('\n');
        }
      } else {
        sb.append("unavailable");
        if (e.discordUserId != null && !e.discordUserId.isBlank()) {
          sb.append(" - <@").append(e.discordUserId).append('>');
        }
        sb.append('\n');
      }
      sleep();
    }
    event.getHook().sendMessage(sb.toString()).queue();
  }

  private void handleChannel(final SlashCommandInteractionEvent event) {
    final OptionMapping channelOpt = event.getOption("channel");
    final String channelId = channelOpt != null
        ? channelOpt.getAsChannel().getId()
        : event.getChannel().getId();
    ApexConfig.setChannelId(channelId);
    event.reply("📨 All Apex tracking output will now post to <#" + channelId + ">.").queue();
  }

  private static String normalizePlatform(final String raw) {
    if (raw == null || raw.isBlank()) {
      return "PC";
    }
    final String p = raw.trim().toUpperCase();
    return switch (p) {
      case "PC", "PS4", "X1", "SWITCH" -> p;
      case "PS5", "PLAYSTATION", "PS" -> "PS4";
      case "XBOX", "XB", "X" -> "X1";
      default -> "PC";
    };
  }

  private static void sleep() {
    try {
      Thread.sleep(2200); // respect ALS free-tier rate limit
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
