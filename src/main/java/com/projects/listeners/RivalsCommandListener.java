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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.Command;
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

  /** Discord hard-caps autocomplete at 25 choices and 100 chars per label. */
  private static final int MAX_CHOICES = 25;
  private static final int MAX_LABEL = 100;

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
        case "lookup" -> handleProfile(event, false);
        case "refresh" -> handleProfile(event, true);
        case "live" -> handleLive(event);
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

  /**
   * Suggests UIDs for {@code /rivalstrack add} from the people the tracked crew
   * actually queues with, so nobody has to go dig a UID out of rivalsmeta.
   *
   * <p>Served entirely from cached tracker state - Discord gives autocomplete a
   * ~3s budget, which rules out scraping. The duo list is refreshed as a
   * side effect of every normal tracker cycle.
   *
   * <p>Choice labels are plain text: Discord renders neither markdown nor custom
   * app emoji here (a {@code <:x:1>} tag would show literally), so the ranking
   * cue is a Unicode medal and the UID rides along in the label since there is
   * no secondary-text field in the API.
   */
  @Override
  public void onCommandAutoCompleteInteraction(
      @NotNull final CommandAutoCompleteInteractionEvent event) {
    if (!"rivalstrack".equals(event.getName())
        || !"add".equals(event.getSubcommandName())
        || !"uid".equals(event.getFocusedOption().getName())) {
      return;
    }
    try {
      final String typed = event.getFocusedOption().getValue().trim().toLowerCase();
      final List<RivalsMatchTracker.RivalsDuo> duos = RivalsMatchTracker.duoSuggestions();
      final List<Command.Choice> choices = new ArrayList<>();
      int rank = 0;
      for (final RivalsMatchTracker.RivalsDuo d : duos) {
        rank++;
        if (choices.size() >= MAX_CHOICES) {
          break;
        }
        final String name = d.name() == null || d.name().isBlank() ? "uid:" + d.uid() : d.name();
        if (!typed.isEmpty()
            && !name.toLowerCase().contains(typed)
            && !d.uid().startsWith(typed)) {
          continue;
        }
        choices.add(new Command.Choice(label(rank, name, d), d.uid()));
      }
      event.replyChoices(choices).queue(null,
          err -> logger.warn("Rivals autocomplete: reply failed: {}", err.getMessage()));
    } catch (final RuntimeException e) {
      logger.warn("Rivals autocomplete failed", e);
      event.replyChoices(List.of()).queue(null, err -> { });
    }
  }

  /**
   * {@code 🥇 PIDF Agent · 29 w/ crew · 55% · 1332643180}, clipped to Discord's
   * 100-char label cap. Package-private for tests.
   */
  static String label(final int rank, final String name,
      final RivalsMatchTracker.RivalsDuo duo) {
    final String medal = switch (rank) {
      case 1 -> "🥇";
      case 2 -> "🥈";
      case 3 -> "🥉";
      default -> "👥";
    };
    final int wr = duo.winRate();
    final StringBuilder sb = new StringBuilder(medal).append(' ').append(name)
        .append(" · ").append(duo.matches()).append(" w/ crew");
    if (wr >= 0) {
      sb.append(" · ").append(wr).append('%');
    }
    sb.append(" · ").append(duo.uid());
    return sb.length() > MAX_LABEL ? sb.substring(0, MAX_LABEL) : sb.toString();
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

  /**
   * On-demand profile: {@code lookup} shows current data (fast, no update
   * click), {@code refresh} clicks the site's Update button first (can take
   * several minutes while rivalsmeta reprocesses the profile).
   */
  private void handleProfile(final SlashCommandInteractionEvent event, final boolean update) {
    final String raw = event.getOption("player", OptionMapping::getAsString);
    if (raw == null || raw.isBlank()) {
      event.reply("Give me a tracked player's name or a rivalsmeta UID.")
          .setEphemeral(true).queue();
      return;
    }
    final String query = raw.trim();

    String uid = null;
    String display = null;
    if (query.matches("\\d{5,}")) {
      uid = query;
      final Optional<RivalsRoster.Entry> tracked = RivalsRoster.findByUid(uid);
      if (tracked.isPresent()) {
        display = tracked.get().name;
      }
    } else {
      final Optional<RivalsRoster.Entry> byName = RivalsRoster.all().stream()
          .filter(e -> e.name != null && e.name.equalsIgnoreCase(query))
          .findFirst();
      if (byName.isEmpty()) {
        event.reply("❓ **" + query + "** isn't on the roster - use the name from "
            + "`/rivalstrack list` or a numeric rivalsmeta UID.").setEphemeral(true).queue();
        return;
      }
      uid = byName.get().uid;
      display = byName.get().name;
    }

    event.deferReply().queue();
    if (update) {
      event.getHook().sendMessage("⏳ Hitting the update button on rivalsmeta - "
          + "fresh profile can take a few minutes to process.").queue();
    }
    RivalsMatchTracker.profileNow(uid, display, update,
        embed -> event.getHook().sendMessageEmbeds(embed).queue(null,
            err -> logger.warn("Rivals profile: failed to send embed: {}", err.getMessage())),
        reason -> event.getHook().sendMessage("❌ " + reason).queue(null,
            err -> logger.warn("Rivals profile: failed to send error: {}", err.getMessage())));
  }

  /**
   * {@code /rivalstrack live [on]} - toggles per-match session embeds. With no
   * option it just reports the current state. Tracking keeps running either way;
   * off only mutes the posting, and matches are still marked seen so flipping it
   * back on never dumps a backlog.
   */
  private void handleLive(final SlashCommandInteractionEvent event) {
    final OptionMapping opt = event.getOption("on");
    final OptionMapping boards = event.getOption("scoreboard");
    if (opt == null && boards == null) {
      event.reply("🕷️ Live match posts **" + onOff(RivalsConfig.isLivePosts())
          + "** · per-match scoreboards **" + onOff(RivalsConfig.isScoreboards())
          + "**.").queue();
      return;
    }
    final StringBuilder sb = new StringBuilder();
    if (opt != null) {
      final boolean on = opt.getAsBoolean();
      RivalsConfig.setLivePosts(on);
      sb.append(on
          ? "▶️ Live match posts **on** - sessions will post as games land."
          : "⏸️ Live match posts **off** - still tracking, just not posting. "
              + "Matches stay marked seen, so turning this back on won't dump a backlog.");
    }
    if (boards != null) {
      final boolean on = boards.getAsBoolean();
      RivalsConfig.setScoreboards(on);
      if (sb.length() > 0) {
        sb.append('\n');
      }
      sb.append(on
          ? "🧾 Per-match scoreboards **on** - every game gets its full 12-player board."
          : "🧾 Per-match scoreboards **off** - match history only.");
    }
    event.reply(sb.toString()).queue();
  }

  private static String onOff(final boolean b) {
    return b ? "on" : "off";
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
