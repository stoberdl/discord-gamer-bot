package com.projects.listeners;

import com.projects.apex.ApexSessionManager;
import com.projects.rivals.RivalsMatchTracker;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.user.UserActivityEndEvent;
import net.dv8tion.jda.api.events.user.UserActivityStartEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class GamePresenceListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(GamePresenceListener.class);

  /** Stops are held briefly - see {@link PresenceDebounce} for why presence stops lie. */
  private final PresenceDebounce debounce = new PresenceDebounce();

  
  record Game(String label, Predicate<String> matches,
      Consumer<Member> onStart, Consumer<Member> onStop, boolean seedOnStartup) {}

  static final List<Game> GAMES = List.of(
      // Apex does not seed: ApexSessionManager already restores its active session from disk.
      new Game("Apex Legends",
          name -> name.equals("apex legends"),
          ApexSessionManager::onMemberApexStart,
          ApexSessionManager::onMemberApexStop,
          false),
      new Game("Marvel Rivals",
          name -> name.equals("marvel rivals"),
          RivalsMatchTracker::onMemberRivalsStart,
          RivalsMatchTracker::onMemberRivalsStop,
          true));

  /**
   * Replays games already in progress at boot.
   *
   * <p>JDA only fires activity events on CHANGE, so a restart in the middle of a session sees
   * nothing at all - the member cache knows they are playing, but no start event ever arrives.
   * That is not a rare case here: the bot is redeployed several times in an evening, and each
   * restart silently dropped the crew back to the idle poll cadence while they were mid-game.
   *
   * <p>Safe to call repeatedly - handlers are idempotent about a start they already have.
   */
  public static void seedFromPresence(final JDA jda) {
    int seeded = 0;
    for (final Guild guild : jda.getGuilds()) {
      for (final Member member : guild.getMemberCache()) {
        for (final Activity activity : member.getActivities()) {
          final Optional<Game> game = gameFor(activity);
          if (game.isPresent() && game.get().seedOnStartup()) {
            deliver(game.get(), member, true);
            seeded++;
          }
        }
      }
    }
    if (seeded > 0) {
      logger.info("Presence: seeded {} in-progress game(s) from the member cache", seeded);
    }
  }

  
  static Optional<Game> gameFor(final Activity activity) {
    if (activity == null || activity.getName() == null) {
      return Optional.empty();
    }
    final String name = activity.getName().toLowerCase(Locale.ROOT).trim();
    return GAMES.stream().filter(g -> g.matches().test(name)).findFirst();
  }

  @Override
  public void onUserActivityStart(@NotNull final UserActivityStartEvent event) {
    dispatch(event.getMember(), event.getNewActivity(), true);
  }

  @Override
  public void onUserActivityEnd(@NotNull final UserActivityEndEvent event) {
    dispatch(event.getMember(), event.getOldActivity(), false);
  }

  private void dispatch(final Member member, final Activity activity, final boolean starting) {
    if (member == null) {
      return;
    }
    final Optional<Game> game = gameFor(activity);
    if (game.isEmpty()) {
      return;
    }
    final Game g = game.get();
    final String key = g.label() + ':' + member.getId();
    if (starting) {
      debounce.start(key, () -> deliver(g, member, true));
    } else {
      debounce.stop(key, () -> deliver(g, member, false));
    }
  }

  /**
   * A handler throwing must not kill the listener - one broken game tracker
   * would otherwise take presence down for all of them. Delivery can run on the
   * debounce thread, where an escaping exception would kill nothing but itself.
   */
  private static void deliver(final Game game, final Member member, final boolean starting) {
    try {
      if (starting) {
        game.onStart().accept(member);
      } else {
        game.onStop().accept(member);
      }
    } catch (final RuntimeException e) {
      logger.error("Presence: {} handler failed for {} ({})",
          game.label(), member.getEffectiveName(), starting ? "start" : "stop", e);
    }
  }
}
