package com.projects.listeners;

import com.projects.valheim.ValheimConfig;
import com.projects.valheim.ValheimQuery;
import com.projects.valheim.ValheimQuery.Address;
import com.projects.valheim.ValheimQuery.ServerInfo;
import com.projects.valheim.ValheimServerMonitor;
import com.projects.valheim.SteamServerListing;
import java.util.Optional;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ValheimCommandListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(ValheimCommandListener.class);

  @Override
  public void onSlashCommandInteraction(@NotNull final SlashCommandInteractionEvent event) {
    if (!"valheim".equals(event.getName())) {
      return;
    }
    final String raw = event.getOption("address", OptionMapping::getAsString);
    final Optional<Address> parsed =
        raw == null || raw.isBlank()
            ? Optional.of(new Address(ValheimConfig.host(), ValheimConfig.gamePort()))
            : ValheimQuery.parseAddress(raw);

    if (parsed.isEmpty()) {
      event.reply("❌ Couldn't read `" + raw + "[text kept private]")
          .setEphemeral(true)
          .queue();
      return;
    }

    final Address address = parsed.get();
    event.deferReply().queue();
    event.getHook().sendMessage(lookup(address)).queue(
        ok -> {  },
        err -> logger.warn("/valheim reply failed: {}", err.toString()));
  }

  
  static String lookup(final Address address) {
    final Optional<ServerInfo> info = ValheimQuery.query(address.host(), address.gamePort());
    if (info.isPresent()) {
      return "🟢 **Valheim server is UP** - `" + address + "`\n"
          + ValheimServerMonitor.details(info.get());
    }
    final StringBuilder sb = new StringBuilder("🔴 **No response** from `")
        .append(address)
        .append("` (tried query port ")
        .append(ValheimQuery.queryPortFor(address.gamePort()))
        .append(" and ")
        .append(address.gamePort())
        .append(").");
    ValheimServerMonitor.lastSeen().ifPresent(last ->
        sb.append("\nLast successful read: ").append(last.name())
          .append(" - ").append(last.playerCount()).append(" online."));
    sb.append("\n").append(SteamServerListing.diagnosis(
        SteamServerListing.listedServers(address.host())));
    sb.append("[text kept private]"
        + "[text kept private]");
    return sb.toString();
  }
}
