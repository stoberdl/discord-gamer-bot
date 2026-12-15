package com.projects.wow;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.projects.botconfig.AppPaths;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.LongUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One-shot WoW Forever price alerts on our auction house (Roleplay PvP Alliance).
 *
 */
public final class WowPriceAlerts {
  private static final Logger logger = LoggerFactory.getLogger(WowPriceAlerts.class);
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  static Path store = Path.of(AppPaths.PROJECT_DIR, "data", "wow_price_alerts.json");
  private static volatile JDA jda;
  private static List<Alert> alerts;

  /** One alert: fire when the item's lowest unit price is below {@code below} copper. */
  public record Alert(int itemId, String name, long below, String userId, String channelId) {}

  private WowPriceAlerts() {}

  public static void start(final JDA j) {
    jda = j;
  }

  private static synchronized List<Alert> all() {
    if (alerts == null) {
      alerts = new ArrayList<>();
      try {
        if (Files.exists(store)) {
          final List<Alert> l = GSON.fromJson(Files.readString(store, StandardCharsets.UTF_8),
              new TypeToken<List<Alert>>() { }.getType());
          if (l != null) alerts.addAll(l);
        }
      } catch (Exception e) {
        logger.warn("WoW price alerts: could not read {}: {}", store, e.toString());
      }
    }
    return alerts;
  }

  private static synchronized void save() {
    try {
      Files.createDirectories(store.getParent());
      final Path tmp = store.resolveSibling(store.getFileName() + ".tmp");
      Files.writeString(tmp, GSON.toJson(all()), StandardCharsets.UTF_8);
      Files.move(tmp, store, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (Exception e) {
      logger.warn("WoW price alerts: could not save: {}", e.toString());
    }
  }

  private static final Pattern GOLD = Pattern.compile(
      "^\\s*(?:(\\d+(?:\\.\\d+)?)\\s*g)?\\s*(?:(\\d+)\\s*s)?\\s*(?:(\\d+)\\s*c)?\\s*$");

  /** "11g", "11g 50s", "75s", "11.5", "11" (bare = gold) -> copper; -1 when unreadable. */
  static long parseCopper(final String raw) {
    if (raw == null) return -1;
    final String s = raw.trim().toLowerCase(Locale.ROOT).replace(",", "");
    if (s.isEmpty()) return -1;
    if (s.matches("\\d+(\\.\\d+)?")) return Math.round(Double.parseDouble(s) * 10000);
    final Matcher m = GOLD.matcher(s);
    if (!m.matches() || (m.group(1) == null && m.group(2) == null && m.group(3) == null)) return -1;
    long c = 0;
    if (m.group(1) != null) c += Math.round(Double.parseDouble(m.group(1)) * 10000);
    if (m.group(2) != null) c += Long.parseLong(m.group(2)) * 100;
    if (m.group(3) != null) c += Long.parseLong(m.group(3));
    return c;
  }

  /** Add (or replace, same user + item) an alert. Returns a status line for the chat agent. */
  public static String add(final String item, final String below, final String userId, final String channelId) {
    if (item == null || item.isBlank() || userId == null || channelId == null) {
      return "[price_alert needs 'item' and 'below']";
    }
    final long copper = parseCopper(below);
    if (copper <= 0) return "[price_alert: could not read price '" + below + "', use like 11g or 11g 50s]";
    final var hits = WowPrices.search(item, 1);
    if (hits.isEmpty()) return "[price_alert: no item matching '" + item + "' in the price data]";
    final WowPrices.Price p = hits.get(0);
    synchronized (WowPriceAlerts.class) {
      all().removeIf(a -> a.itemId() == p.id() && a.userId().equals(userId));
      all().add(new Alert(p.id(), p.name(), copper, userId, channelId));
      save();
    }
    return "[price alert set: " + p.name() + " (" + p.id() + ") below " + WowPrices.gold(copper)
        + " on " + WowPrices.AH_NAME + ", lowest now " + WowPrices.gold(p.lowest())
        + ". Checked each hourly AH snapshot, pings once in this channel then clears]";
  }

  public static synchronized String list(final String userId) {
    final List<String> lines = new ArrayList<>();
    for (final Alert a : all()) {
      if (userId == null || a.userId().equals(userId)) lines.add(a.name() + " below " + WowPrices.gold(a.below()));
    }
    return lines.isEmpty() ? "[no price alerts set]" : "[price alerts: " + String.join("; ", lines) + "]";
  }

  public static String remove(final String item, final String userId) {
    final String t = item == null ? "" : item.trim().toLowerCase(Locale.ROOT);
    final boolean gone;
    synchronized (WowPriceAlerts.class) {
      gone = all().removeIf(a -> a.userId().equals(userId)
          && (t.isEmpty() || a.name().toLowerCase(Locale.ROOT).contains(t)));
      if (gone) save();
    }
    return gone ? "[price alert removed]" : "[no matching price alert]";
  }

  /** Alerts whose item is listed (lowest > 0) strictly under the threshold. */
  static List<Alert> due(final List<Alert> all, final LongUnaryOperator lowest) {
    final List<Alert> out = new ArrayList<>();
    for (final Alert a : all) {
      final long low = lowest.applyAsLong(a.itemId());
      if (low > 0 && low < a.below()) out.add(a);
    }
    return out;
  }

  static String message(final Alert a, final WowPrices.Price p) {
    final long qty = p.tiers().isEmpty() ? 0 : p.tiers().get(0).qty();
    return "<@" + a.userId() + "> **" + a.name() + "** dropped to **" + WowPrices.gold(p.lowest()) + "** (x"
        + qty + ") on " + WowPrices.AH_NAME + ", under your " + WowPrices.gold(a.below()) + " alert. alert cleared\n"
        + "-# " + WowPrices.updated();
  }

  /** Called by WowPrices after a new snapshot is built. */
  static void check() {
    final List<Alert> fire;
    synchronized (WowPriceAlerts.class) {
      if (all().isEmpty()) return;
      fire = due(all(), id -> {
        final WowPrices.Price p = WowPrices.byId((int) id);
        return p == null ? -1 : p.lowest();
      });
      if (fire.isEmpty() || jda == null) return;
      all().removeAll(fire);
      save();
    }
    for (final Alert a : fire) {
      final MessageChannel ch = jda.getChannelById(MessageChannel.class, a.channelId());
      if (ch == null) {
        logger.warn("WoW price alerts: channel {} gone, dropping alert for {}", a.channelId(), a.name());
        continue;
      }
      ch.sendMessage(message(a, WowPrices.byId(a.itemId()))).queue(ok -> { }, err -> {
        logger.warn("WoW price alerts: send failed, keeping alert: {}", err.toString());
        restore(a);
      });
    }
  }

  
  static synchronized void restore(final Alert a) {
    if (!all().contains(a)) {
      all().add(a);
      save();
    }
  }

  static synchronized void useForTest(final Path p) {
    store = p;
    alerts = null;
  }
}
