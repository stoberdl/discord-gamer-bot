package com.projects.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Posts candidate server-icon images as numbered embeds with pick buttons; the first authorized
 * click sets the guild icon. No state is kept: the chosen image URL is read back out of the
 * clicked message's embeds, so proposals keep working across bot restarts.
 */
public final class ServerIconPicker {
  private static final Logger logger = LoggerFactory.getLogger(ServerIconPicker.class);
  public static final String PICK_PREFIX = "srvicon:";
  private static final Color EMBED_COLOR = Color.decode("#5865F2");

  private ServerIconPicker() {}

  /** Handles the propose_server_icons command. Returns status text for the model. */
  public static String propose(final JDA jda, final String channelId, final JsonObject cmd) {
    final net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel channel = com.projects.util.MsgChannels.byId(jda, channelId);
    if (channel == null) return "[channel unavailable]";
    if (!cmd.has("urls") || !cmd.get("urls").isJsonArray()) {
      return "[propose_server_icons requires 'urls': an array of 2-4 direct image urls]";
    }
    final JsonArray urls = cmd.getAsJsonArray("urls");
    if (urls.size() < 2 || urls.size() > 4) {
      return "[propose_server_icons needs 2-4 urls, got " + urls.size() + "]";
    }

    final String title = cmd.has("title")
        ? cmd.get("title").getAsString()
        : "pick the new server icon";
    final List<MessageEmbed> embeds = new ArrayList<>();
    final List<Button> buttons = new ArrayList<>();
    for (int i = 0; i < urls.size(); i++) {
      embeds.add(new EmbedBuilder()
          .setTitle("option " + (i + 1))
          .setImage(urls.get(i).getAsString())
          .setColor(EMBED_COLOR)
          .build());
      buttons.add(Button.primary(PICK_PREFIX + i, String.valueOf(i + 1)));
    }
    buttons.add(Button.secondary(PICK_PREFIX + "cancel", "none of these"));

    try {
      channel.sendMessage("**" + title + "**")
          .setEmbeds(embeds)
          .setActionRow(buttons)
          .complete();
    } catch (final Exception e) {
      logger.error("Failed to post server icon proposal", e);
      return "[failed to post icon candidates: " + e.getMessage() + "]";
    }
    return "[posted " + urls.size() + " icon candidates with pick buttons - a click sets the "
        + "icon, so you're done; don't set one yourself]";
  }

  /** Handles srvicon: button clicks from ButtonListener. */
  public static void handle(final ButtonInteractionEvent event) {
    final String key = event.getComponentId().substring(PICK_PREFIX.length());
    if ("cancel".equals(key)) {
      event.editMessage("server icon change cancelled").setEmbeds().setComponents().queue();
      return;
    }

    final Guild guild = event.getGuild();
    final Member member = event.getMember();
    if (guild == null || member == null) {
      event.reply("this only works in a server").setEphemeral(true).queue();
      return;
    }
    if (!member.hasPermission(Permission.MANAGE_SERVER)) {
      event.reply("you need Manage Server to pick the icon").setEphemeral(true).queue();
      return;
    }

    final int idx;
    try {
      idx = Integer.parseInt(key);
    } catch (final NumberFormatException e) {
      event.deferEdit().queue();
      return;
    }
    final List<MessageEmbed> embeds = event.getMessage().getEmbeds();
    if (idx < 0 || idx >= embeds.size() || embeds.get(idx).getImage() == null) {
      event.reply("couldn't find that option's image anymore").setEphemeral(true).queue();
      return;
    }
    // Prefer Discord's cached proxy copy - the original host may 403 or be gone by now.
    final MessageEmbed.ImageInfo img = embeds.get(idx).getImage();
    final String url = img.getProxyUrl() != null ? img.getProxyUrl() : img.getUrl();

    event.deferEdit().queue();
    Thread.startVirtualThread(() -> applyPick(event, guild, member, idx, url));
  }

  private static void applyPick(final ButtonInteractionEvent event, final Guild guild,
      final Member member, final int idx, final String url) {
    final DiscordCommandExecutor.ImageDownload dl = DiscordCommandExecutor.downloadImage(url);
    if (dl.file() == null) {
      event.getHook().sendMessage("download failed (" + dl.error() + ") - icon unchanged")
          .queue(null, err -> {});
      return;
    }
    try {
      guild.getManager().setIcon(Icon.from(dl.file())).complete();
      final MessageEmbed chosen = new EmbedBuilder()
          .setTitle("option " + (idx + 1))
          .setImage(url)
          .setColor(EMBED_COLOR)
          .build();
      event.getHook()
          .editOriginal("✅ **" + member.getEffectiveName() + "** picked option " + (idx + 1)
              + " - server icon updated")
          .setEmbeds(chosen)
          .setComponents()
          .queue(null, err -> logger.warn("srvicon: result edit failed: {}", err.getMessage()));
      logger.info("Server icon set via picker by {} from {}", member.getId(), url);
    } catch (final Exception e) {
      logger.error("Failed to set server icon from picker", e);
      event.getHook().sendMessage("failed to set icon: " + e.getMessage()).queue(null, err -> {});
    } finally {
      dl.file().delete();
    }
  }
}
