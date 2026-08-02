package com.projects.listeners;

import com.projects.apex.ApexSessionManager;
import com.projects.rivals.RivalsMatchTracker;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.user.UserActivityEndEvent;
import net.dv8tion.jda.api.events.user.UserActivityStartEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class GamePresenceListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(GamePresenceListener.class);

  
  record Game(String label, Predicate<String> matches,
      Consumer<Member> onStart, Consumer<Member> onStop) {}

  static final List<Game> GAMES = List.of(
      new Game("Apex Legends",
          name -> name.equals("apex legends"),
          ApexSessionManager::onMemberApexStart,
          ApexSessionManager::onMemberApexStop),
      new Game("Marvel Rivals",
          name -> name.equals("marvel rivals"),
          RivalsMatchTracker::onMemberRivalsStart,
          RivalsMatchTracker::onMemberRivalsStop));

  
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

  
  private static void dispatch(final Member member, final Activity activity,
      final boolean starting) {
    if (member == null) {
      return;
    }
    final Optional<Game> game = gameFor(activity);
    if (game.isEmpty()) {
      return;
    }
    try {
      if (starting) {
        game.get().onStart().accept(member);
      } else {
        game.get().onStop().accept(member);
      }
    } catch (final RuntimeException e) {
      logger.error("Presence: {} handler failed for {} ({})",
          game.get().label(), member.getEffectiveName(), starting ? "start" : "stop", e);
    }
  }
}
