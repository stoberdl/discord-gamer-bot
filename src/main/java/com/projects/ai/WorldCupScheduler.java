package com.projects.ai;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class WorldCupScheduler {

  private static final Logger logger = LoggerFactory.getLogger(WorldCupScheduler.class);
  private static final ZoneId ET = ZoneId.of("America/New_York");
  private static final String CHANNEL_ID = "1495574721331200003";  private static final ScheduledExecutorService scheduler =
      Executors.newScheduledThreadPool(2, r -> {
        final Thread t = new Thread(r, "worldcup-scheduler");
        t.setDaemon(true);
        return t;
      });

  private static final String STREAM_LINKS =
      "[text kept private]";

  private static final Map<String, Integer> TEAM_RATINGS = Map.ofEntries(
      Map.entry("France", 96), Map.entry("Argentina", 94), Map.entry("Spain", 93),
      Map.entry("England", 91), Map.entry("Portugal", 91), Map.entry("Brazil", 89),
      Map.entry("Germany", 86), Map.entry("Netherlands", 85), Map.entry("Uruguay", 83),
      Map.entry("Colombia", 81), Map.entry("Croatia", 80), Map.entry("Belgium", 79),
      Map.entry("Morocco", 79), Map.entry("Japan", 77), Map.entry("United States", 77),
      Map.entry("Austria", 76), Map.entry("Switzerland", 76), Map.entry("Turkiye", 75),
      Map.entry("Norway", 75), Map.entry("Senegal", 74), Map.entry("Ivory Coast", 74),
      Map.entry("Mexico", 74), Map.entry("Ecuador", 73), Map.entry("Egypt", 73),
      Map.entry("South Korea", 73), Map.entry("Sweden", 73), Map.entry("Scotland", 72),
      Map.entry("Algeria", 71), Map.entry("Czechia", 71), Map.entry("Canada", 71),
      Map.entry("Tunisia", 69), Map.entry("Bosnia and Herzegovina", 69),
      Map.entry("Iran", 68), Map.entry("Ghana", 68), Map.entry("Australia", 68),
      Map.entry("Paraguay", 67), Map.entry("South Africa", 66), Map.entry("Saudi Arabia", 65),
      Map.entry("Iraq", 63), Map.entry("DR Congo", 63), Map.entry("Panama", 62),
      Map.entry("Qatar", 61), Map.entry("Cape Verde", 60), Map.entry("Uzbekistan", 59),
      Map.entry("Jordan", 57), Map.entry("New Zealand", 56),
      Map.entry("Curacao", 50), Map.entry("Haiti", 48)
  );

  
  private static double[] computeProbs(final String teamA, final String teamB) {
    final int rA = TEAM_RATINGS.getOrDefault(teamA, 65);
    final int rB = TEAM_RATINGS.getOrDefault(teamB, 65);
    final double expA = 1.0 / (1.0 + Math.pow(10, (rB - rA) / 25.0));
    final double diff = Math.abs(rA - rB);
    final double drawProb = Math.max(0.15, 0.29 - diff * 0.004);
    final double winA = expA * (1.0 - drawProb);
    final double winB = (1.0 - expA) * (1.0 - drawProb);
    return new double[]{winA, drawProb, winB};
  }

  
  static String computeOddsLine(final String teamA, final String teamB) {
    final double[] p = computeProbs(teamA, teamB);
    return teamA + " **" + toMoneyline(p[0]) + "** | Draw **" + toMoneyline(p[1])
        + "** | " + teamB + " **" + toMoneyline(p[2]) + "**";
  }

  
  static String compactOdds(final String teamA, final String teamB) {
    final double[] p = computeProbs(teamA, teamB);
    return "(" + toMoneyline(p[0]) + " / " + toMoneyline(p[1]) + " / " + toMoneyline(p[2]) + ")";
  }

  
  private static String toMoneyline(final double p) {
    if (p <= 0.01) return "+5000";
    if (p >= 0.50) {
      final int ml = (int) Math.round(-100.0 * p / (1.0 - p));
      return String.valueOf(ml);
    }
    int ml = (int) Math.round(100.0 * (1.0 - p) / p);
    if (ml > 500) {
      ml = 500 + (int) ((ml - 500) * 0.5);
    }
    if (ml > 1200) {
      ml = 1200;
    }
    return "+" + ml;
  }

  private WorldCupScheduler() {}

  
  public record Match(int month, int day, int hour, int minute,
      String teamA, String teamB, String group, String venue, String notable) {}

  
  private static final List<Match> MATCHES = List.of(
      new Match(6, 16, 15, 0, "France", "Senegal", "I", "East Rutherford, NJ",
          "[text kept private]"),
      new Match(6, 16, 18, 0, "Iraq", "Norway", "I", "Foxborough, MA",
          "[text kept private]"),
      new Match(6, 16, 21, 0, "Argentina", "Algeria", "J", "Kansas City, MO",
          "[text kept private]"),
      new Match(6, 17, 0, 0, "Austria", "Jordan", "J", "Santa Clara, CA",
          "[text kept private]"),

      new Match(6, 17, 13, 0, "Portugal", "DR Congo", "K", "Houston, TX",
          "[text kept private]"),
      new Match(6, 17, 16, 0, "England", "Croatia", "L", "Arlington, TX",
          "[text kept private]"),
      new Match(6, 17, 19, 0, "Ghana", "Panama", "L", "Toronto, CAN",
          "[text kept private]"),
      new Match(6, 17, 22, 0, "Uzbekistan", "Colombia", "K", "Mexico City, MEX",
          "[text kept private]"),

      new Match(6, 18, 12, 0, "Czechia", "South Africa", "A", "Atlanta, GA",
          "[text kept private]"),
      new Match(6, 18, 15, 0, "Switzerland", "Bosnia and Herzegovina", "B", "Inglewood, CA",
          "[text kept private]"),
      new Match(6, 18, 18, 0, "Canada", "Qatar", "B", "Vancouver, CAN",
          "[text kept private]"),
      new Match(6, 18, 23, 0, "Mexico", "South Korea", "A", "Zapopan, MEX",
          "[text kept private]"),

      new Match(6, 19, 15, 0, "United States", "Australia", "D", "Seattle, WA",
          "[text kept private]"),
      new Match(6, 19, 18, 0, "Scotland", "Morocco", "C", "Foxborough, MA",
          "[text kept private]"),
      new Match(6, 19, 21, 0, "Brazil", "Haiti", "C", "Philadelphia, PA",
          "[text kept private]"),
      new Match(6, 20, 0, 0, "Turkiye", "Paraguay", "D", "Santa Clara, CA",
          "[text kept private]"),

      new Match(6, 20, 13, 0, "Netherlands", "Sweden", "F", "Houston, TX",
          "[text kept private]"),
      new Match(6, 20, 16, 0, "Germany", "Ivory Coast", "E", "Toronto, CAN",
          "[text kept private]"),
      new Match(6, 20, 20, 0, "Ecuador", "Curacao", "E", "Kansas City, MO",
          "[text kept private]"),
      new Match(6, 21, 0, 0, "Tunisia", "Japan", "F", "Guadalupe, MEX",
          "[text kept private]"),

      new Match(6, 21, 12, 0, "Spain", "Saudi Arabia", "H", "Atlanta, GA",
          "[text kept private]"),
      new Match(6, 21, 15, 0, "Belgium", "Iran", "G", "Inglewood, CA",
          "[text kept private]"),
      new Match(6, 21, 18, 0, "Uruguay", "Cape Verde", "H", "Miami Gardens, FL",
          "[text kept private]"),
      new Match(6, 21, 21, 0, "New Zealand", "Egypt", "G", "Vancouver, CAN",
          "[text kept private]"),

      new Match(6, 22, 13, 0, "Argentina", "Austria", "J", "Arlington, TX",
          "[text kept private]"),
      new Match(6, 22, 17, 0, "France", "Iraq", "I", "Philadelphia, PA",
          "[text kept private]"),
      new Match(6, 22, 20, 0, "Norway", "Senegal", "I", "East Rutherford, NJ",
          "[text kept private]"),
      new Match(6, 22, 23, 0, "Jordan", "Algeria", "J", "Santa Clara, CA",
          "[text kept private]"),

      new Match(6, 23, 13, 0, "Portugal", "Uzbekistan", "K", "Houston, TX",
          "[text kept private]"),
      new Match(6, 23, 16, 0, "England", "Ghana", "L", "Foxborough, MA",
          "[text kept private]"),
      new Match(6, 23, 19, 0, "Panama", "Croatia", "L", "Toronto, CAN",
          "[text kept private]"),
      new Match(6, 23, 22, 0, "Colombia", "DR Congo", "K", "Zapopan, MEX",
          "[text kept private]"),

      new Match(6, 24, 15, 0, "Switzerland", "Canada", "B", "Vancouver, CAN",
          "[text kept private]"),
      new Match(6, 24, 15, 0, "Bosnia and Herzegovina", "Qatar", "B", "Seattle, WA",
          "[text kept private]"),
      new Match(6, 24, 18, 0, "Scotland", "Brazil", "C", "Miami Gardens, FL",
          "[text kept private]"),
      new Match(6, 24, 18, 0, "Morocco", "Haiti", "C", "Atlanta, GA",
          "[text kept private]"),
      new Match(6, 24, 21, 0, "Czechia", "Mexico", "A", "Mexico City, MEX",
          "[text kept private]"),
      new Match(6, 24, 21, 0, "South Africa", "South Korea", "A", "Guadalupe, MEX",
          "[text kept private]"),

      new Match(6, 25, 16, 0, "Ecuador", "Germany", "E", "East Rutherford, NJ",
          "[text kept private]"),
      new Match(6, 25, 16, 0, "Curacao", "Ivory Coast", "E", "Philadelphia, PA",
          "Group E finale - Ivory Coast favored"),
      new Match(6, 25, 19, 0, "Japan", "Sweden", "F", "Arlington, TX",
          "[text kept private]"),
      new Match(6, 25, 19, 0, "Tunisia", "Netherlands", "F", "Kansas City, MO",
          "[text kept private]"),
      new Match(6, 25, 22, 0, "Turkiye", "United States", "D", "Inglewood, CA",
          "[text kept private]"),
      new Match(6, 25, 22, 0, "Paraguay", "Australia", "D", "Santa Clara, CA",
          "[text kept private]"),

      new Match(6, 26, 15, 0, "Norway", "France", "I", "Foxborough, MA",
          "[text kept private]"),
      new Match(6, 26, 15, 0, "Senegal", "Iraq", "I", "Toronto, CAN",
          "[text kept private]"),
      new Match(6, 26, 20, 0, "Cape Verde", "Saudi Arabia", "H", "Houston, TX",
          "[text kept private]"),
      new Match(6, 26, 20, 0, "Uruguay", "Spain", "H", "Zapopan, MEX",
          "[text kept private]"),
      new Match(6, 26, 23, 0, "Egypt", "Iran", "G", "Seattle, WA",
          "Salah hunting knockouts. Group G decider"),
      new Match(6, 26, 23, 0, "New Zealand", "Belgium", "G", "Vancouver, CAN",
          "[text kept private]"),

      new Match(6, 27, 17, 0, "Panama", "England", "L", "East Rutherford, NJ",
          "[text kept private]"),
      new Match(6, 27, 17, 0, "Croatia", "Ghana", "L", "Philadelphia, PA",
          "[text kept private]"),
      new Match(6, 27, 19, 30, "Colombia", "Portugal", "K", "Miami Gardens, FL",
          "[text kept private]"),
      new Match(6, 27, 19, 30, "DR Congo", "Uzbekistan", "K", "Atlanta, GA",
          "[text kept private]"),
      new Match(6, 27, 22, 0, "Algeria", "Austria", "J", "Kansas City, MO",
          "Group J finale - who joins Argentina?"),
      new Match(6, 27, 22, 0, "Jordan", "Argentina", "J", "Arlington, TX",
          "[text kept private]")
  );

  private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("h:mm a");

  public static void start(final JDA jda) {
    logger.info("[text kept private]", MATCHES.size());
    final ZonedDateTime now = ZonedDateTime.now(ET);
    int scheduled = 0;

    for (final Match match : MATCHES) {
      final ZonedDateTime kickoff = ZonedDateTime.of(2026, match.month(), match.day(),
          match.hour(), match.minute(), 0, 0, ET);
      final ZonedDateTime reminderTime = kickoff.minusMinutes(30);
      final long delaySec = ChronoUnit.SECONDS.between(now, reminderTime);

      if (delaySec < 0) {
        continue;
      }

      final String timeStr = kickoff.format(TIME_FMT) + " ET";
      final String msg = buildReminderMessage(match, timeStr);

      scheduler.schedule(() -> {
        try {
          final TextChannel channel = jda.getTextChannelById(CHANNEL_ID);
          if (channel != null) {
            channel.sendMessage(msg).setSuppressEmbeds(true).queue();
            logger.info("Sent WC reminder: {} vs {} at {}", match.teamA(), match.teamB(), timeStr);
          }
        } catch (final Exception e) {
          logger.error("[text kept private]", match.teamA(), match.teamB(), e);
        }
      }, delaySec, TimeUnit.SECONDS);
      scheduled++;
    }

    logger.info("WorldCupScheduler: {} reminders scheduled, {} already passed",
        scheduled, MATCHES.size() - scheduled);
  }

  private static String buildReminderMessage(final Match match, final String timeStr) {
    return "## ⚽ World Cup 2026 - Kickoff in 30 minutes!\n"
        + "### " + flagEmoji(match.teamA()) + " **" + match.teamA()
        + "** vs **" + match.teamB() + "** " + flagEmoji(match.teamB()) + "\n"
        + "📅 **Group " + match.group() + "** | ⏰ **" + timeStr + "**\n"
        + "🏟️ " + match.venue() + "\n"
        + "🔥 " + match.notable() + "\n"
        + "🎰 " + computeOddsLine(match.teamA(), match.teamB()) + "\n\n"
        + STREAM_LINKS + "\n"
        + "[text kept private]";
  }

  
  public static String getTodayMatchups() {
    final LocalDate today = LocalDate.now(ET);
    final List<Match> todayMatches = new ArrayList<>();

    for (final Match m : MATCHES) {
      final LocalDate matchDate = LocalDate.of(2026, m.month(), m.day());
      if (matchDate.equals(today)) {
        todayMatches.add(m);
      }
      if (matchDate.equals(today.plusDays(1)) && m.hour() < 4) {
        todayMatches.add(m);
      }
    }

    if (todayMatches.isEmpty()) {
      return null;
    }

    final StringBuilder sb = new StringBuilder();
    sb.append("\n\n─────────────────────\n");
    sb.append("⚽ **World Cup 2026 - Today's Matches:**\n");

    for (final Match m : todayMatches) {
      final ZonedDateTime kickoff = ZonedDateTime.of(2026, m.month(), m.day(),
          m.hour(), m.minute(), 0, 0, ET);
      final String timeStr = kickoff.format(TIME_FMT) + " ET";
      sb.append(flagEmoji(m.teamA())).append(" **").append(m.teamA())
          .append("** vs **").append(m.teamB()).append("** ")
          .append(flagEmoji(m.teamB()))
          .append(" - ").append(timeStr)
          .append(" (Group ").append(m.group()).append(") ")
          .append(compactOdds(m.teamA(), m.teamB())).append("\n");
    }

    sb.append(STREAM_LINKS);
    return sb.toString();
  }

  
  private static String flagEmoji(final String team) {
    return switch (team) {
      case "France" -> "🇫🇷";
      case "Senegal" -> "🇸🇳";
      case "Iraq" -> "🇮🇶";
      case "Norway" -> "🇳🇴";
      case "Argentina" -> "🇦🇷";
      case "Algeria" -> "🇩🇿";
      case "Austria" -> "🇦🇹";
      case "Jordan" -> "🇯🇴";
      case "Portugal" -> "🇵🇹";
      case "DR Congo" -> "🇨🇩";
      case "England" -> "🏴󠁧󠁢󠁥󠁮󠁧󠁿";
      case "Croatia" -> "🇭🇷";
      case "Ghana" -> "🇬🇭";
      case "Panama" -> "🇵🇦";
      case "Uzbekistan" -> "🇺🇿";
      case "Colombia" -> "🇨🇴";
      case "Czechia" -> "🇨🇿";
      case "South Africa" -> "🇿🇦";
      case "Switzerland" -> "🇨🇭";
      case "Bosnia and Herzegovina" -> "🇧🇦";
      case "Canada" -> "🇨🇦";
      case "Qatar" -> "🇶🇦";
      case "Mexico" -> "🇲🇽";
      case "South Korea" -> "🇰🇷";
      case "United States" -> "🇺🇸";
      case "Australia" -> "🇦🇺";
      case "Scotland" -> "🏴󠁧󠁢󠁳󠁣󠁴󠁿";
      case "Morocco" -> "🇲🇦";
      case "Brazil" -> "🇧🇷";
      case "Haiti" -> "🇭🇹";
      case "Turkiye" -> "🇹🇷";
      case "Paraguay" -> "🇵🇾";
      case "Netherlands" -> "🇳🇱";
      case "Sweden" -> "🇸🇪";
      case "Germany" -> "🇩🇪";
      case "Ivory Coast" -> "🇨🇮";
      case "Ecuador" -> "🇪🇨";
      case "Curacao" -> "🇨🇼";
      case "Tunisia" -> "🇹🇳";
      case "Japan" -> "🇯🇵";
      case "Spain" -> "🇪🇸";
      case "Saudi Arabia" -> "🇸🇦";
      case "Belgium" -> "🇧🇪";
      case "Iran" -> "🇮🇷";
      case "Uruguay" -> "🇺🇾";
      case "Cape Verde" -> "🇨🇻";
      case "New Zealand" -> "🇳🇿";
      case "Egypt" -> "🇪🇬";
      default -> "⚽";
    };
  }
}
