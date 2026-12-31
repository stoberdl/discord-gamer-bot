package com.projects.botconfig;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.GenericEvent;
import net.dv8tion.jda.api.events.guild.GenericGuildEvent;
import net.dv8tion.jda.api.events.guild.GuildJoinEvent;
import net.dv8tion.jda.api.events.guild.GuildReadyEvent;
import net.dv8tion.jda.api.events.interaction.GenericInteractionCreateEvent;
import net.dv8tion.jda.api.events.message.GenericMessageEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.InterfacedEventManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one door every Discord event goes through before any listener sees it. Anyone on Discord can add
 * this bot to a server or to their own account, and the bot runs Claude on this machine, so it only
 * listens to the servers in HOME_GUILDS and to people who are members of one. Members may still use
 * slash commands elsewhere. A foreign server is left at once.
 */
public final class HomeGate extends InterfacedEventManager {
  private static final Logger logger = LoggerFactory.getLogger(HomeGate.class);
  private final Set<String> home;

  public HomeGate() {
    this(System.getenv("HOME_GUILDS"));
  }

  HomeGate(final String ids) {
    home = parse(ids);
    if (home.isEmpty()) {
      logger.warn("HOME_GUILDS is not set: the bot answers in ANY server it is added to");
    }
  }

  static Set<String> parse(final String ids) {
    return ids == null ? Set.of() : Arrays.stream(ids.split(",")).map(String::trim)
        .filter(s -> !s.isEmpty()).collect(Collectors.toUnmodifiableSet());
  }

  /** guildId is null outside servers. An interaction is judged by the person, a message by the server. */
  static boolean allowed(final Set<String> home, final String guildId, final boolean interaction,
      final boolean member) {
    if (home.isEmpty() || (guildId != null && home.contains(guildId))) {
      return true;
    }
    return member && (guildId == null || interaction);
  }

  private boolean isMember(final GenericEvent e, final String userId) {
    return home.stream().map(e.getJDA()::getGuildById)
        .anyMatch(g -> g != null && g.getMemberById(userId) != null);
  }

  boolean passes(final GenericEvent event) {
    if (home.isEmpty()) {
      return true;
    }
    if (event instanceof GenericInteractionCreateEvent i) {
      final Guild g = i.getGuild();
      return allowed(home, g == null ? null : g.getId(), true, isMember(event, i.getUser().getId()));
    }
    if (event instanceof GenericMessageEvent m) {
      if (m.isFromGuild()) {
        return allowed(home, m.getGuild().getId(), false, false);
      }
      return !(m instanceof MessageReceivedEvent r)
          || r.getAuthor().equals(event.getJDA().getSelfUser())
          || allowed(home, null, false, isMember(event, r.getAuthor().getId()));
    }
    if (event instanceof GenericGuildEvent g) {
      final boolean ok = home.contains(g.getGuild().getId());
      if (ok && event instanceof GuildReadyEvent) {
        logger.info("Home server ready: {} of {} members known", g.getGuild().getMemberCache().size(),
            g.getGuild().getMemberCount());
      }
      if (!ok && (event instanceof GuildJoinEvent || event instanceof GuildReadyEvent)) {
        logger.warn("Leaving server {}: not in HOME_GUILDS", g.getGuild().getId());
        g.getGuild().leave().queue(null, t -> logger.warn("Could not leave: {}", t.toString()));
      }
      return ok;
    }
    return true;
  }

  @Override
  public void handle(final GenericEvent event) {
    if (passes(event)) {
      super.handle(event);
    }
  }
}
