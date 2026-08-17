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
import net.dv8tion.jda.api.entities.RichPresence;
import net.dv8tion.jda.api.events.user.UserActivityEndEvent;
import net.dv8tion.jda.api.events.user.UserActivityStartEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one place Discord presence turns into game tracking. Every game the bot
 * reacts to registers a row in {@link #GAMES}; this class does nothing else.
 *
 * <p>It replaces a listener per game. Each copy carried its own null-member,
 * null-activity and name-matching checks, each subtly different, plus its own
 * chance of being left unregistered in {@code Bot}. Routing lives here; what a
 * game actually DOES on start/stop stays in that game's own package, so adding a
 * game is one row in {@link #GAMES}.
 *
 * <p>Matching runs over the whole {@link Activity}, not just its name. Most games
 * only need the lowercased, trimmed name, but some are surfaced indirectly: Medal's
 * recording combo reports the game it is capturing (e.g. Apex) through the activity's
 * rich-presence detail text while its own name stays "Medal". Be careful with exact
 * matches: Discord's game database renames titles (the CS entry became
 * "Counter-Strike 2" with nothing changing on our side), so a game that gets renamed
 * goes silent rather than erroring.
 */
public final class GamePresenceListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(GamePresenceListener.class);

  /** Stops are held briefly - see {@link PresenceDebounce} for why presence stops lie. */
  private final PresenceDebounce debounce = new PresenceDebounce();

  /**
   * One tracked game.
   *
   * @param label human name for logging
   * @param matches predicate over the whole Discord {@link Activity} (name + rich-presence text)
   * @param onStart called when a member starts playing it
   * @param onStop called when a member stops playing it
   * @param seedOnStartup whether {@link #seedFromPresence(JDA)} should replay an already-running
   *     game into this handler at boot (opt-in: it re-enters the handler as a fresh start)
   */
  record Game(String label, Predicate<Activity> matches,
      Consumer<Member> onStart, Consumer<Member> onStop, boolean seedOnStartup) {}

  static final List<Game> GAMES = List.of(
      // Apex does not seed: ApexSessionManager already restores its active session from disk.
      // Uses a shared matcher so Medal-surfaced Apex is caught here and in the Apex startup scan.
      new Game("Apex Legends",
          GamePresenceListener::indicatesApex,
          ApexSessionManager::onMemberApexStart,
          ApexSessionManager::onMemberApexStop,
          false),
      new Game("Marvel Rivals",
          a -> "marvel rivals".equals(activityName(a)),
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

  /** The tracked game an activity belongs to, if any. Package-private for tests. */
  static Optional<Game> gameFor(final Activity activity) {
    if (activity == null) {
      return Optional.empty();
    }
    return GAMES.stream().filter(g -> g.matches().test(activity)).findFirst();
  }

  private static final String APEX_MARKER = "apex legends";

  /**
   * True if this activity indicates Apex Legends - whether Discord surfaces it directly as the
   * game, or Medal's recording combo reports it through the rich-presence detail text while its
   * own activity name stays "Medal". Shared with {@code ApexSessionManager}'s startup scan so
   * both the live presence events and the boot-time cache scan agree on what counts as Apex.
   */
  public static boolean indicatesApex(final Activity activity) {
    return activityText(activity).contains(APEX_MARKER);
  }

  /** Lowercased, trimmed activity name, or {@code ""} when absent. */
  private static String activityName(final Activity activity) {
    if (activity == null || activity.getName() == null) {
      return "";
    }
    return activity.getName().toLowerCase(Locale.ROOT).trim();
  }

  /**
   * Every text field an activity exposes, lowercased: its name and state line plus, when it
   * carries rich presence, the details line. Medal fills those detail fields with the game it is
   * capturing, so scanning them is what lets a game surfaced only through Medal still route.
   */
  private static String activityText(final Activity activity) {
    if (activity == null) {
      return "";
    }
    final StringBuilder sb = new StringBuilder();
    append(sb, activity.getName());
    append(sb, activity.getState());
    final RichPresence rp = activity.isRich() ? activity.asRichPresence() : null;
    if (rp != null) {
      append(sb, rp.getDetails());
    }
    return sb.toString().toLowerCase(Locale.ROOT);
  }

  private static void append(final StringBuilder sb, final String value) {
    if (value != null && !value.isBlank()) {
      sb.append(value).append('\n');
    }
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
