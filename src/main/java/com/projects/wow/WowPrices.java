package com.projects.wow;

import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class WowPrices {
  private static final Logger logger = LoggerFactory.getLogger(WowPrices.class);
  static final String BASE = "https://public-data.tradeskillmaster.com/forever/us/";
  static final String REALM_URL = BASE + "realm/roleplay-pvp-alliance/items.csv";
  static final String REGION_URL = BASE + "region/items.csv";
  static final String AH_NAME = "Roleplay PvP (Alliance)";
  static final Path OUT = Path.of(AppPaths.PROJECT_DIR, "data", "wow_forever_prices.csv");

  
  public record Price(int id, String name, long market, long minBuyout, long recent, long historical,
      long regionMarket, long regionAvgSale, double saleRate, double soldPerDay, String updated) {}

  private static volatile Map<Integer, Price> byId = Map.of();
  private static volatile String fetchedAt = "";
  private static ScheduledExecutorService scheduler;
  private static final HttpClient HTTP = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NORMAL).build();

  private WowPrices() {}

  public static synchronized void start() {
    if (scheduler != null) return;
    loadFromDisk();
    scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
      final Thread t = new Thread(r, "wow-prices");
      t.setDaemon(true);
      return t;
    });
    scheduler.scheduleWithFixedDelay(WowPrices::refreshSafely, 30, 3600, TimeUnit.SECONDS);
  }

  static void refreshSafely() {
    try {
      refresh();
    } catch (Exception e) {
      logger.warn("WoW prices: TSM refresh failed, keeping the last copy: {}", e.toString());
    }
  }

  static void refresh() throws IOException, InterruptedException {
    final List<Map<String, String>> realm = parse(get(REALM_URL));
    final List<Map<String, String>> region = parse(get(REGION_URL));
    if (realm.size() < 100) throw new IOException("realm file has only " + realm.size() + " rows");
    final Map<Integer, Price> merged = merge(realm, region);
    write(merged);
    byId = merged;
    fetchedAt = java.time.Instant.now().toString();
    logger.info("WoW prices: {} items from TSM ({})", merged.size(), AH_NAME);
  }

  private static String get(final String url) throws IOException, InterruptedException {
    final HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(url))
        .timeout(Duration.ofSeconds(60)).header("User-Agent", "gamer-bot").GET().build(),
        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    if (r.statusCode() != 200) throw new IOException(url + " -> HTTP " + r.statusCode());
    return r.body();
  }

  
  static List<Map<String, String>> parse(final String csv) {
    final List<Map<String, String>> rows = new ArrayList<>();
    final String[] lines = csv.split("\r?\n");
    if (lines.length == 0) return rows;
    final List<String> head = fields(lines[0]);
    for (int i = 1; i < lines.length; i++) {
      if (lines[i].isBlank()) continue;
      final List<String> f = fields(lines[i]);
      final Map<String, String> row = new HashMap<>();
      for (int c = 0; c < head.size() && c < f.size(); c++) row.put(head.get(c), f.get(c));
      rows.add(row);
    }
    return rows;
  }

  static List<String> fields(final String line) {
    final List<String> out = new ArrayList<>();
    final StringBuilder cur = new StringBuilder();
    boolean q = false;
    for (int i = 0; i < line.length(); i++) {
      final char ch = line.charAt(i);
      if (q) {
        if (ch == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
        else if (ch == '"') q = false;
        else cur.append(ch);
      } else if (ch == '"') q = true;
      else if (ch == ',') { out.add(cur.toString()); cur.setLength(0); }
      else cur.append(ch);
    }
    out.add(cur.toString());
    return out;
  }

  private static long num(final Map<String, String> r, final String k) {
    if (r == null) return -1;
    try { return Math.round(Double.parseDouble(r.getOrDefault(k, ""))); } catch (NumberFormatException e) { return -1; }
  }

  private static double dbl(final Map<String, String> r, final String k) {
    if (r == null) return -1;
    try { return Double.parseDouble(r.getOrDefault(k, "")); } catch (NumberFormatException e) { return -1; }
  }

  static Map<Integer, Price> merge(final List<Map<String, String>> realm, final List<Map<String, String>> region) {
    final Map<Integer, Map<String, String>> reg = new HashMap<>();
    for (final var r : region) {
      try { reg.put(Integer.parseInt(r.get("itemId")), r); } catch (NumberFormatException ignored) { }
    }
    final Map<Integer, Price> out = new LinkedHashMap<>();
    for (final var r : realm) {
      final int id;
      try { id = Integer.parseInt(r.get("itemId")); } catch (NumberFormatException e) { continue; }
      final var g = reg.get(id);
      out.put(id, new Price(id, r.getOrDefault("name", "?"), num(r, "marketValue"), num(r, "minBuyout"),
          num(r, "recent"), num(r, "historical"), num(g, "marketValue"), num(g, "avgSalePrice"),
          dbl(g, "saleRate"), dbl(g, "soldPerDay"), r.getOrDefault("updatedAt", "")));
    }
    for (final var e : reg.entrySet()) {      if (out.containsKey(e.getKey())) continue;
      final var g = e.getValue();
      out.put(e.getKey(), new Price(e.getKey(), g.getOrDefault("name", "?"), -1, -1, -1, -1,
          num(g, "marketValue"), num(g, "avgSalePrice"), dbl(g, "saleRate"), dbl(g, "soldPerDay"),
          g.getOrDefault("updatedAt", "")));
    }
    return out;
  }

  private static String csv(final String s) {
    return s.contains(",") || s.contains("\"") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
  }

  private static void write(final Map<Integer, Price> m) throws IOException {
    final StringBuilder sb = new StringBuilder(
        "itemId,name,market,minBuyout,recent,historical,regionMarket,regionAvgSale,saleRate,soldPerDay,"
        + "market_gold,minBuyout_gold,regionAvgSale_gold,updatedAt,updated_est\n");
    for (final Price p : m.values()) {
      sb.append(p.id()).append(',').append(csv(p.name())).append(',').append(p.market()).append(',')
          .append(p.minBuyout()).append(',').append(p.recent()).append(',').append(p.historical()).append(',')
          .append(p.regionMarket()).append(',').append(p.regionAvgSale()).append(',').append(p.saleRate())
          .append(',').append(p.soldPerDay()).append(',').append(gold(p.market())).append(',')
          .append(gold(p.minBuyout())).append(',').append(gold(p.regionAvgSale())).append(',')
          .append(p.updated()).append(',')
          .append(updatedEst(p.updated(), java.time.ZonedDateTime.now(EST)).replace("updated ", "")).append('\n');
    }
    Files.createDirectories(OUT.getParent());
    final Path tmp = OUT.resolveSibling(OUT.getFileName() + ".tmp");
    Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
    Files.move(tmp, OUT, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
  }

  private static void loadFromDisk() {
    try {
      if (!Files.exists(OUT)) return;
      final Map<Integer, Price> m = new LinkedHashMap<>();
      for (final var r : parse(Files.readString(OUT, StandardCharsets.UTF_8))) {
        try {
          final int id = Integer.parseInt(r.get("itemId"));
          m.put(id, new Price(id, r.get("name"), num(r, "market"), num(r, "minBuyout"), num(r, "recent"),
              num(r, "historical"), num(r, "regionMarket"), num(r, "regionAvgSale"), dbl(r, "saleRate"),
              dbl(r, "soldPerDay"), r.getOrDefault("updatedAt", "")));
        } catch (NumberFormatException ignored) { }
      }
      byId = m;
      fetchedAt = Files.getLastModifiedTime(OUT).toInstant().toString();
    } catch (IOException e) {
      logger.warn("WoW prices: could not read {}: {}", OUT, e.toString());
    }
  }

  static final java.time.ZoneId EST = java.time.ZoneId.of("America/New_York");

  
  static String updatedEst(final String iso, final java.time.ZonedDateTime now) {
    try {
      final var t = java.time.Instant.parse(iso).atZone(EST);
      final String time = t.format(java.time.format.DateTimeFormatter.ofPattern("h:mm a", Locale.US))
          + " " + (EST.getRules().isDaylightSavings(t.toInstant()) ? "EDT" : "EST");
      final long days = java.time.temporal.ChronoUnit.DAYS.between(t.toLocalDate(), now.toLocalDate());
      return "updated " + time + (days == 0 ? " today" : days == 1 ? " yesterday"
          : " " + t.format(java.time.format.DateTimeFormatter.ofPattern("MMM d", Locale.US)));
    } catch (RuntimeException e) {
      return "update time unknown";
    }
  }

  
  public static String gold(final long copper) {
    if (copper < 0) return "-";
    final long g = copper / 10000, s = copper / 100 % 100, c = copper % 100;
    final StringBuilder b = new StringBuilder();
    if (g > 0) b.append(String.format(Locale.US, "%,d", g)).append("g ");
    if (g > 0 || s > 0) b.append(s).append("s ");
    b.append(c).append('c');
    return b.toString();
  }

  
  public static List<Price> search(final String typed, final int limit) {
    final String t = typed == null ? "" : typed.trim().toLowerCase(Locale.ROOT);
    return byId.values().stream()
        .filter(p -> t.isEmpty() || p.name().toLowerCase(Locale.ROOT).contains(t) || String.valueOf(p.id()).equals(t))
        .sorted(Comparator.<Price>comparingInt(p -> rank(p, t)).thenComparing(p -> -p.soldPerDay())
            .thenComparing(Price::name))
        .limit(limit).toList();
  }

  private static int rank(final Price p, final String t) {
    final String n = p.name().toLowerCase(Locale.ROOT);
    if (n.equals(t) || String.valueOf(p.id()).equals(t)) return 0;
    return n.startsWith(t) ? 1 : 2;
  }

  public static Price byId(final int id) {
    return byId.get(id);
  }

  public static boolean loaded() {
    return !byId.isEmpty();
  }

  public static MessageEmbed embed(final Price p) {
    final EmbedBuilder e = new EmbedBuilder()
        .setTitle(p.name(), "https://www.wowhead.com/forever/item=" + p.id())
        .setColor(0xE5A823)
        .setDescription(p.minBuyout() > 0 ? "Listed on " + AH_NAME
            : (p.market() >= 0 ? "None listed on " + AH_NAME + " right now" : "Not seen on " + AH_NAME + " yet"));
    if (p.market() >= 0) e.addField("Market value", gold(p.market()), true);
    if (p.minBuyout() > 0) e.addField("Lowest buyout", gold(p.minBuyout()), true);
    if (p.historical() >= 0) e.addField("Historical", gold(p.historical()), true);
    if (p.regionAvgSale() > 0) e.addField("Avg sale (US Forever)", gold(p.regionAvgSale()), true);
    if (p.soldPerDay() >= 0) e.addField("Sold / day (US)", String.format(Locale.US, "%.1f", p.soldPerDay()), true);
    if (p.saleRate() >= 0) e.addField("Sale rate", String.format(Locale.US, "%.0f%%", p.saleRate() * 100), true);
    e.setFooter("TSM · " + AH_NAME + " · " + updatedEst(p.updated(), java.time.ZonedDateTime.now(EST)));
    return e.build();
  }
}
