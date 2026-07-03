package com.projects.listeners;

import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.user.UserActivityEndEvent;
import net.dv8tion.jda.api.events.user.UserActivityStartEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class CsPresenceListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(CsPresenceListener.class);
  private static final String OWNER_ID = "100000000000000001";
  private static final String CHANNEL_ID = "1495574721331200003";
  private static final String LINK = "https://x.com/CS2Photos/status/2072858591232000072";

  
  private volatile boolean linkSentThisSession;

  @Override
  public void onUserActivityStart(@NotNull final UserActivityStartEvent event) {
    final Member member = event.getMember();
    if (member == null || !OWNER_ID.equals(member.getId()) || !isCs(event.getNewActivity())) {
      return;
    }
    if (linkSentThisSession) {
      return;
    }
    linkSentThisSession = true;
    final TextChannel channel = event.getJDA().getTextChannelById(CHANNEL_ID);
    if (channel == null) {
      logger.warn("[text kept private]", CHANNEL_ID);
      return;
    }
    channel.sendMessage(LINK).queue();
    logger.info("[text kept private]");
  }

  @Override
  public void onUserActivityEnd(@NotNull final UserActivityEndEvent event) {
    final Member member = event.getMember();
    if (member != null && OWNER_ID.equals(member.getId()) && isCs(event.getOldActivity())) {
      linkSentThisSession = false;
      logger.info("[text kept private]");
    }
  }

  private static boolean isCs(final Activity activity) {
    if (activity == null || activity.getName() == null) {
      return false;
    }
    final String name = activity.getName().toLowerCase();
    return name.contains("counter-strike") || name.equals("cs2") || name.equals("cs:go");
  }
}
