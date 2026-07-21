package com.projects.listeners;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.rivals.RivalsConfig;
import com.projects.rivals.RivalsMatchTracker;
import com.projects.rivals.RivalsRoster;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handles the {@code /rivalstrack} slash command (Marvel Rivals match tracking). */
public final class RivalsCommandListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(RivalsCommandListener.class);

  private static final HttpClient HTTP = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(15))
      .followRedirects(HttpClient.Redirect.NORMAL)
      .build();
  private static final String UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
      + "(KHTML, like Gecko) Chrome/126.0 Safari/537.36";

  @Override
  public void onSlashCommandInteraction(@NotNull final SlashCommandInteractionEvent event) {
    if (!"rivalstrack".equals(event.getName())) {
      return;
    }
    try {
      final String sub = event.getSubcommandName();
      if (sub == null) {
        event.reply("Use `/rivalstrack add|remove|list|channel`.").setEphemeral(true).queue();
        return;
      }
      switch (sub) {
        case "add" -> handleAdd(event);
        case "remove" -> handleRemove(event);
        case "list" -> handleList(event);
        case "channel" -> handleChannel(event);
        default -> event.reply("Unknown subcommand.").setEphemeral(true).queue();
      }
    } catch (final RuntimeException e) {
      logger.error("Rivals command failed", e);
      if (event.isAcknowledged()) {
        event.getHook().sendMessage("❌ Something went wrong running that command.").queue();
      } else {
        event.reply("❌ Something went wrong running that command.").setEphemeral(true).queue();
      }
    }
  }

  private void handleAdd(final SlashCommandInteractionEvent event) {
    final String uid = event.getOption("uid", OptionMapping::getAsString);
    final String nameOpt = event.getOption("name", OptionMapping::getAsString);
    final OptionMapping discord = event.getOption("discord");
    final String discordId = discord != null ? discord.getAsUser().getId() : null;

    if (uid == null || !uid.trim().matches("\\d{5,}")) {
      event.reply("Provide the numeric rivalsmeta UID (from `rivalsmeta.com/player/<uid>` "
          + "or the bottom left of the in-game screen).").setEphemeral(true).queue();
      return;
    }
    final String cleanUid = uid.trim();

    event.deferReply().queue();
    final Optional<String> gameName = lookupName(cleanUid);
    if (gameName.isEmpty() && (nameOpt == null || nameOpt.isBlank())) {
      event.getHook().sendMessage("❌ Couldn't find UID `" + cleanUid
          + "` on rivalsmeta. Double-check it, or pass `name` to track it anyway.").queue();
      return;
    }

    final String display = nameOpt != null && !nameOpt.isBlank()
        ? nameOpt.trim() : gameName.orElse("uid:" + cleanUid);
    RivalsRoster.put(new RivalsRoster.Entry(display, cleanUid, discordId));
    RivalsMatchTracker.trackNow(cleanUid);

    final String verified = gameName.isEmpty()
        ? " (couldn't verify on rivalsmeta right now - tracking anyway)" : "";
    final String assoc = discordId != null ? " - linked to <@" + discordId + ">" : "";
    event.getHook().sendMessage("✅ Now tracking **" + display + "** (`" + cleanUid + "`)"
        + assoc + verified + ". First check runs in a minute; new matches get posted "
        + "as they appear.").queue();
  }

  private void handleRemove(final SlashCommandInteractionEvent event) {
    final String nameOrUid = event.getOption("name", OptionMapping::getAsString);
    final boolean removed = nameOrUid != null && RivalsRoster.remove(nameOrUid.trim());
    event.reply(removed
        ? "🗑️ Removed **" + nameOrUid + "** from the Rivals tracking roster."
        : "❓ **" + nameOrUid + "** isn't on the roster.").queue();
  }

  private void handleList(final SlashCommandInteractionEvent event) {
    final List<RivalsRoster.Entry> roster = RivalsRoster.all();
    if (roster.isEmpty()) {
      event.reply("The Rivals roster is empty. Add a player with `/rivalstrack add`.").queue();
      return;
    }
    final StringBuilder sb = new StringBuilder("🕷️ **Marvel Rivals tracking roster**\n");
    for (final RivalsRoster.Entry e : roster) {
      sb.append("• **").append(e.name).append("** (`").append(e.uid).append("`)");
      if (e.discordUserId != null && !e.discordUserId.isBlank()) {
        sb.append(" - <@").append(e.discordUserId).append('>');
      }
      sb.append('\n');
    }
    event.reply(sb.toString()).queue();
  }

  private void handleChannel(final SlashCommandInteractionEvent event) {
    final OptionMapping channelOpt = event.getOption("channel");
    final String channelId = channelOpt != null
        ? channelOpt.getAsChannel().getId()
        : event.getChannel().getId();
    RivalsConfig.setChannelId(channelId);
    event.reply("📨 Rivals tracking output will now post to <#" + channelId + ">.").queue();
  }

  /** One direct API probe to confirm the UID exists and grab the in-game name. */
  private static Optional<String> lookupName(final String uid) {
    try {
      final HttpRequest req = HttpRequest.newBuilder()
          .uri(URI.create("https://rivalsmeta.com/api/player/" + uid))
          .timeout(Duration.ofSeconds(20))
          .header("User-Agent", UA)
          .GET().build();
      final HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
      if (resp.statusCode() != 200) {
        logger.warn("Rivals add: player API returned {} for uid {}", resp.statusCode(), uid);
        return Optional.empty();
      }
      final JsonObject o = JsonParser.parseString(resp.body()).getAsJsonObject();
      if (!o.has("player") || o.get("player").isJsonNull()) {
        return Optional.empty();
      }
      final JsonObject player = o.getAsJsonObject("player");
      if (player.has("info") && player.getAsJsonObject("info").has("name")) {
        return Optional.of(player.getAsJsonObject("info").get("name").getAsString());
      }
      return Optional.empty();
    } catch (final Exception e) {
      logger.warn("Rivals add: lookup failed for uid {}: {}", uid, e.getMessage());
      return Optional.empty();
    }
  }
}
