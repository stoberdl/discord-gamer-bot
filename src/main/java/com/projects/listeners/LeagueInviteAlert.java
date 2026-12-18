package com.projects.listeners;

import java.util.List;
import java.util.Locale;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageActivity;
import net.dv8tion.jda.api.entities.RichPresence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LeagueInviteAlert {
  private static final Logger logger = LoggerFactory.getLogger(LeagueInviteAlert.class);

  
  static final String ALERT_USER_ID = "100000000000000001";
  
  static final String RIFT_ALERT_USER_ID = "100000000000000023";
  /** League of Legends' Discord application id. */
  static final long LEAGUE_APP_ID = 401163367219200041L;

  private LeagueInviteAlert() {}

  
  static int dmCount(final String userId) {
    return ALERT_USER_ID.equals(userId) ? 2 : 1;
  }

  /**
   * True when the message is a League invite card: it carries a message activity (join/spectate
   * invite) and the application is League, or (application missing) the poster is playing League.
   */
  static boolean isLeagueInvite(final Message message, final Member author) {
    final MessageActivity activity = message.getActivity();
    if (activity == null) {
      return false;
    }
    final MessageActivity.Application app = activity.getApplication();
    if (app != null) {
      return app.getIdLong() == LEAGUE_APP_ID || isLeagueName(app.getName());
    }
    final List<Activity> playing = author == null ? List.of() : author.getActivities();
    return playing.stream().anyMatch(a -> isLeagueName(a.getName()));
  }

  static boolean isLeagueName(final String name) {
    return name != null && name.toLowerCase().contains("league of legends");
  }

  /** The poster's League rich-presence text (details, state, image captions), lowercased. */
  static String leagueModeText(final Member author) {
    if (author == null) {
      return "";
    }
    final StringBuilder sb = new StringBuilder();
    for (final Activity a : author.getActivities()) {
      if (!isLeagueName(a.getName()) || !a.isRich()) {
        continue;
      }
      final RichPresence rp = a.asRichPresence();
      sb.append(rp.getDetails()).append(' ').append(rp.getState()).append(' ');
      if (rp.getLargeImage() != null) {
        sb.append(rp.getLargeImage().getText()).append(' ');
      }
      if (rp.getSmallImage() != null) {
        sb.append(rp.getSmallImage().getText()).append(' ');
      }
    }
    return sb.toString().toLowerCase(Locale.ROOT);
  }

  /** True when the presence text names a Summoner's Rift queue (not ARAM, Arena, TFT, Brawl...). */
  static boolean isRiftMode(final String text) {
    if (text == null || text.isBlank()
        || text.matches("(?s).*\\b(aram|arena|tft|teamfight|brawl|nexus blitz|swarm|howling abyss)\\b.*")) {
      return false;
    }
    return text.matches("(?s).*(summoner'?s rift|\\brift\\b|ranked|draft|blind|swiftplay|quickplay"
        + "|clash|urf|flex|solo/duo|co-op|coop|normal).*");
  }

  static String alertText(final String poster, final String jumpUrl) {
    return "🎮 **" + poster + "** just posted a League invite: " + jumpUrl;
  }

  
  static List<String> recipients(final String posterId, final String modeText) {
    final List<String> out = new java.util.ArrayList<>();
    if (!ALERT_USER_ID.equals(posterId)) {
      out.add(ALERT_USER_ID);
    }
    if (!RIFT_ALERT_USER_ID.equals(posterId) && isRiftMode(modeText)) {
      out.add(RIFT_ALERT_USER_ID);
    }
    return out;
  }

  /** Call on every guild message; DMs subscribers if it is a League invite from someone else. */
  public static void check(final Message message, final Member author) {
    try {
      if (!isLeagueInvite(message, author)) {
        return;
      }
      final String poster = author != null ? author.getEffectiveName() : message.getAuthor().getName();
      final String text = alertText(poster, message.getJumpUrl());
      for (final String userId : recipients(message.getAuthor().getId(), leagueModeText(author))) {
        for (int i = 0; i < dmCount(userId); i++) {
          message.getJDA().retrieveUserById(userId)
              .flatMap(u -> u.openPrivateChannel())
              .flatMap(ch -> ch.sendMessage(text))
              .queue(ok -> logger.info("League invite alert to {} for {}", userId, message.getId()),
                  err -> logger.warn("League invite alert to {} failed: {}", userId, err.getMessage()));
        }
      }
    } catch (final RuntimeException e) {
      logger.warn("League invite check failed: {}", e.getMessage());
    }
  }
}
