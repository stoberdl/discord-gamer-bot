package com.projects.wow;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * WoW Forever auction prices for the crew's auction house, Roleplay PvP Alliance.
 *
 *
 *
 * <p>Output: {@code data/wow_forever_prices.csv} (gitignored) for R via rules/wow-forever-prices.md,
 * and memory for {@code /price}. Copper everywhere.
 */
public final class WowPrices {
  private static final Logger logger = LoggerFactory.getLogger(WowPrices.class);
  static final String AH_URL = "https://us.api.blizzard.com/data/wow/ruleset/1/auctions/123";
  static final String NS = "?namespace=dynamic-forever-us&locale=en_US";
  static final String TSM_BASE = "https://public-data.tradeskillmaster.com/forever/us/";
  static final String TSM_REALM = TSM_BASE + "realm/roleplay-pvp-alliance/items.csv";
  static final String TSM_REGION = TSM_BASE + "region/items.csv";
  static final String AH_NAME = "Roleplay PvP (Alliance)";
  static final Path OUT = Path.of(AppPaths.PROJECT_DIR, "data", "wow_forever_prices.csv");
  static final ZoneId EST = ZoneId.of("America/New_York");
  static final int MAX_TIERS = 8;

  /** TSM numbers for one item (not live). */
  record Tsm(String name, long market, long regionAvgSale, double saleRate, double soldPerDay) {}

  /** One price step on the live AH: unit price and how many are listed at it. */
  public record Tier(long price, long qty) {}

  /** One item as shown: live tiers (empty = none listed) plus TSM averages. */
  public record Price(int id, String name, List<Tier> tiers, long listed, int auctions, Tsm tsm) {
    public long lowest() { return tiers.isEmpty() ? -1 : tiers.get(0).price(); }
  }

  private static volatile Map<Integer, Tsm> tsm = Map.of();
  private static volatile Map<Integer, List<Tier>> live = Map.of();
  private static volatile Map<Integer, long[]> liveCounts = Map.of();   // id -> {qty, auctions}
  private static volatile Instant snapshot = null;
  private static volatile Instant tsmFetched = Instant.EPOCH;
  private static ScheduledExecutorService scheduler;
  private static final HttpClient HTTP = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NORMAL).build();

  private WowPrices() {}

  public static synchronized void start() {
    if (scheduler != null) return;
    scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
      final Thread t = new Thread(r, "wow-prices");
      t.setDaemon(true);
      return t;
    });
    // Blizzard publishes a new snapshot about once an hour; look every 10 minutes so a new one is
    // picked up soon after it appears. TSM only every 3 hours (its averages change daily).
    scheduler.scheduleWithFixedDelay(WowPrices::tick, 20, 600, TimeUnit.SECONDS);
  }

  static void tick() {
    try {
      if (tsm.isEmpty() || Instant.now().isAfter(tsmFetched.plus(3, ChronoUnit.HOURS))) refreshTsm();
    } catch (Exception e) {
      logger.warn("WoW prices: TSM refresh failed, keeping the last copy: {}", e.toString());
    }
    try {
      refreshLive();
    } catch (Exception e) {
      logger.warn("WoW prices: Blizzard auction snapshot failed, keeping the last one: {}", e.toString());
    }
  }

  // ---------- TSM ----------

  static void refreshTsm() throws IOException, InterruptedException {
    final var realm = parse(getText(TSM_REALM));
    final var region = parse(getText(TSM_REGION));
    if (region.size() < 100) throw new IOException("TSM region file has only " + region.size() + " rows");
    tsm = mergeTsm(realm, region);
    tsmFetched = Instant.now();
    logger.info("WoW prices: TSM averages for {} items", tsm.size());
    if (snapshot != null) write();
  }

  static Map<Integer, Tsm> mergeTsm(final List<Map<String, String>> realm, final List<Map<String, String>> region) {
    final Map<Integer, Tsm> out = new HashMap<>();
    final Map<Integer, Map<String, String>> rl = new HashMap<>();
    for (final var r : realm) {
      final Integer id = intOrNull(r.get("itemId"));
      if (id != null) rl.put(id, r);
    }
    for (final var g : region) {
      final Integer id = intOrNull(g.get("itemId"));
      if (id == null) continue;
      out.put(id, new Tsm(g.getOrDefault("name", "?"), num(rl.get(id), "marketValue"),
          num(g, "avgSalePrice"), dbl(g, "saleRate"), dbl(g, "soldPerDay")));
    }
    for (final var e : rl.entrySet()) {
      out.putIfAbsent(e.getKey(), new Tsm(e.getValue().getOrDefault("name", "?"),
          num(e.getValue(), "marketValue"), -1, -1, -1));
    }
    return out;
  }

  private static String getText(final String url) throws IOException, InterruptedException {
    final HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(url))
        .timeout(Duration.ofSeconds(60)).header("User-Agent", "gamer-bot").GET().build(),
        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    if (r.statusCode() != 200) throw new IOException(url + " -> HTTP " + r.statusCode());
    return r.body();
  }

  // ---------- Blizzard live snapshot ----------

  static void refreshLive() throws IOException, InterruptedException {
    final HttpResponse<String> r = blizzard(AH_URL + NS);
    final Instant lm = r.headers().firstValue("Last-Modified")
        .map(s -> ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).orElse(Instant.now());
    if (lm.equals(snapshot)) return;                                   // same snapshot as last time
    final List<JsonObject> auctions = new ArrayList<>();
    addAuctions(r.body(), auctions);
    try {
      final HttpResponse<String> c = blizzard(AH_URL + "/commodities" + NS);
      addAuctions(c.body(), auctions);
    } catch (IOException ignored) { }                                  // Forever has no separate commodities AH
    if (auctions.isEmpty()) throw new IOException("snapshot has no listings");
    build(auctions);
    snapshot = lm;
    write();
    logger.info("WoW prices: AH snapshot {} - {} listings, {} items", lm, auctions.size(), live.size());
    try {
      WowPriceAlerts.check();    } catch (Exception e) {
      logger.warn("WoW price alerts: check failed: {}", e.toString());
    }
  }

  private static HttpResponse<String> blizzard(final String url) throws IOException, InterruptedException {
    final HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(url))
        .header("Authorization", "Bearer " + WowForeverApi.bearerToken())
        .timeout(Duration.ofSeconds(120)).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    if (r.statusCode() == 401) WowForeverApi.tokenRejected();
    if (r.statusCode() != 200) throw new IOException("HTTP " + r.statusCode() + " for " + url.replaceAll("\\?.*", ""));
    return r;
  }

  private static void addAuctions(final String body, final List<JsonObject> out) {
    final JsonObject j = JsonParser.parseString(body).getAsJsonObject();
    if (!j.has("auctions")) return;
    for (final JsonElement e : j.getAsJsonArray("auctions")) out.add(e.getAsJsonObject());
  }

  /** Unit buyout price of one listing; -1 for bid-only. */
  static long unitPrice(final JsonObject a) {
    final long q = a.has("quantity") ? Math.max(1, a.get("quantity").getAsLong()) : 1;
    if (a.has("unit_price")) return a.get("unit_price").getAsLong();
    if (a.has("buyout") && a.get("buyout").getAsLong() > 0) return a.get("buyout").getAsLong() / q;
    return -1;
  }

  static void build(final List<JsonObject> auctions) {
    final Map<Integer, TreeMap<Long, Long>> byItem = new HashMap<>();
    final Map<Integer, long[]> counts = new HashMap<>();
    for (final JsonObject a : auctions) {
      final int id = a.getAsJsonObject("item").get("id").getAsInt();
      final long q = a.has("quantity") ? Math.max(1, a.get("quantity").getAsLong()) : 1;
      final long p = unitPrice(a);
      final long[] c = counts.computeIfAbsent(id, k -> new long[2]);
      c[0] += q;
      c[1]++;
      if (p > 0) byItem.computeIfAbsent(id, k -> new TreeMap<>()).merge(p, q, Long::sum);
    }
    final Map<Integer, List<Tier>> m = new HashMap<>();
    for (final var e : byItem.entrySet()) {
      final List<Tier> tiers = new ArrayList<>();
      e.getValue().forEach((p, q) -> tiers.add(new Tier(p, q)));
      m.put(e.getKey(), List.copyOf(tiers));
    }
    live = m;
    liveCounts = counts;
  }

  // ---------- lookups ----------

  public static boolean loaded() {
    return snapshot != null || !tsm.isEmpty();
  }

  static String nameOf(final int id) {
    final Tsm t = tsm.get(id);
    return t == null ? "Item " + id : t.name();
  }

  public static Price byId(final int id) {
    final List<Tier> tiers = live.getOrDefault(id, List.of());
    final long[] c = liveCounts.getOrDefault(id, new long[2]);
    if (tiers.isEmpty() && !tsm.containsKey(id)) return null;
    return new Price(id, nameOf(id), tiers, c[0], (int) c[1], tsm.get(id));
  }

  /** Best matches for what someone typed: exact, then starts-with, then contains; ties by listed now. */
  public static List<Price> search(final String typed, final int limit) {
    final String t = typed == null ? "" : typed.trim().toLowerCase(Locale.ROOT);
    final java.util.Set<Integer> ids = new java.util.HashSet<>(tsm.keySet());
    ids.addAll(live.keySet());
    return ids.stream().map(WowPrices::byId).filter(java.util.Objects::nonNull)
        .filter(p -> t.isEmpty() || p.name().toLowerCase(Locale.ROOT).contains(t) || String.valueOf(p.id()).equals(t))
        .sorted(Comparator.<Price>comparingInt(p -> rank(p, t)).thenComparing(p -> -p.listed())
            .thenComparing(Price::name))
        .limit(limit).toList();
  }

  private static int rank(final Price p, final String t) {
    final String n = p.name().toLowerCase(Locale.ROOT);
    if (n.equals(t) || String.valueOf(p.id()).equals(t)) return 0;
    return n.startsWith(t) ? 1 : 2;
  }

  // ---------- formatting ----------

  /** 129900 -> "12g 99s"; 2433 -> "24s 33c"; 29 -> "29c"; negative -> "-". */
  public static String gold(final long copper) {
    if (copper < 0) return "-";
    final long g = copper / 10000, s = copper / 100 % 100, c = copper % 100;
    if (g > 0) return String.format(Locale.US, "%,dg %02ds", g, s);
    if (s > 0) return s + "s " + String.format(Locale.US, "%02dc", c);
    return c + "c";
  }

  static String perDay(final double d) {
    if (d < 0) return "-";
    return d >= 10 ? String.format(Locale.US, "~%,d/day", Math.round(d)) : String.format(Locale.US, "~%.1f/day", d);
  }

  
  static String updatedEst(final Instant when, final ZonedDateTime now) {
    if (when == null) return "update time unknown";
    final var t = when.atZone(EST);
    final String time = t.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
        + " " + (EST.getRules().isDaylightSavings(when) ? "EDT" : "EST");
    final long days = ChronoUnit.DAYS.between(t.toLocalDate(), now.toLocalDate());
    return "updated " + time + (days == 0 ? " today" : days == 1 ? " yesterday"
        : " " + t.format(DateTimeFormatter.ofPattern("MMM d", Locale.US)));
  }

  public static String updated() {
    return updatedEst(snapshot, ZonedDateTime.now(EST));
  }

  /** Price steps as aligned lines, cheapest first; the rest folded into one "+N more" line. */
  static String tierLines(final List<Tier> tiers, final int max) {
    if (tiers.isEmpty()) return "none listed right now";
    final List<String> prices = new ArrayList<>();
    for (int i = 0; i < Math.min(max, tiers.size()); i++) prices.add(gold(tiers.get(i).price()));
    final int w = prices.stream().mapToInt(String::length).max().orElse(0);
    final StringBuilder b = new StringBuilder();
    for (int i = 0; i < prices.size(); i++) {
      b.append(String.format(Locale.US, "%" + w + "s  x%d%n", prices.get(i), tiers.get(i).qty()));
    }
    if (tiers.size() > max) {
      long rest = 0;
      for (int i = max; i < tiers.size(); i++) rest += tiers.get(i).qty();
      b.append("+").append(rest).append(" more up to ").append(gold(tiers.get(tiers.size() - 1).price())).append('\n');
    }
    return b.toString().stripTrailing();
  }

  public static MessageEmbed embed(final Price p) {
    final EmbedBuilder e = new EmbedBuilder()
        .setTitle(p.name(), "https://www.wowhead.com/forever/item=" + p.id())
        .setColor(0xE5A823)
        .setDescription("```\n" + tierLines(p.tiers(), MAX_TIERS) + "\n```");
    e.addField("Lowest now", gold(p.lowest()), true);
    e.addField("Listed", p.listed() + (p.auctions() > 0 ? " (" + p.auctions() + " auctions)" : ""), true);
    e.addBlankField(true);
    if (p.tsm() != null) {
      e.addField("TSM avg sale", gold(p.tsm().regionAvgSale()), true);
      e.addField("Sold per day", perDay(p.tsm().soldPerDay()), true);
      e.addField("Sale rate", p.tsm().saleRate() < 0 ? "-" : Math.round(p.tsm().saleRate() * 100) + "%", true);
    }
    e.setFooter(AH_NAME + " · " + updated());
    return e.build();
  }

  // ---------- CSV for R ----------

  static String csv(final String s) {
    return s.contains(",") || s.contains("\"") || s.contains("|") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
  }

  static void write() throws IOException {
    final String upd = updated().replace("updated ", "");
    final StringBuilder sb = new StringBuilder("itemId,name,lowest,lowest_gold,listed,auctions,tiers,"
        + "tsm_avg_sale,tsm_avg_sale_gold,sold_per_day,sale_rate,tsm_market_gold,updated_est\n");
    final java.util.Set<Integer> ids = new java.util.TreeSet<>(live.keySet());
    ids.addAll(tsm.keySet());
    for (final int id : ids) {
      final Price p = byId(id);
      if (p == null) continue;
      final Tsm t = p.tsm();
      final String tiers = p.tiers().isEmpty() ? "none listed"
          : String.join(" | ", tierLines(p.tiers(), MAX_TIERS).split("\n")).replaceAll(" {2,}", " ").trim();
      sb.append(id).append(',').append(csv(p.name())).append(',').append(p.lowest()).append(',')
          // gold() writes "1,980g 00s" past 999g; quote it or the row shifts a column (Plans: Lionheart Helm, 11-25)
          .append(csv(gold(p.lowest()))).append(',').append(p.listed()).append(',').append(p.auctions()).append(',')
          .append(csv(tiers)).append(',').append(t == null ? -1 : t.regionAvgSale()).append(',')
          .append(t == null ? "-" : csv(gold(t.regionAvgSale()))).append(',')
          .append(t == null ? "-" : perDay(t.soldPerDay())).append(',')
          .append(t == null || t.saleRate() < 0 ? "-" : Math.round(t.saleRate() * 100) + "%").append(',')
          .append(t == null ? "-" : csv(gold(t.market()))).append(',').append(upd).append('\n');
    }
    Files.createDirectories(OUT.getParent());
    final Path tmp = OUT.resolveSibling(OUT.getFileName() + ".tmp");
    Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
    Files.move(tmp, OUT, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
  }

  // ---------- CSV parsing (TSM) ----------

  static List<Map<String, String>> parse(final String csv) {
    final List<Map<String, String>> rows = new ArrayList<>();
    final String[] lines = csv.split("\r?\n");
    if (lines.length == 0) return rows;
    final List<String> head = fields(lines[0]);
    for (int i = 1; i < lines.length; i++) {
      if (lines[i].isBlank()) continue;
      final List<String> f = fields(lines[i]);
      final Map<String, String> row = new LinkedHashMap<>();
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

  private static Integer intOrNull(final String s) {
    try { return s == null ? null : Integer.parseInt(s); } catch (NumberFormatException e) { return null; }
  }

  private static long num(final Map<String, String> r, final String k) {
    if (r == null) return -1;
    try { return Math.round(Double.parseDouble(r.getOrDefault(k, ""))); } catch (NumberFormatException e) { return -1; }
  }

  private static double dbl(final Map<String, String> r, final String k) {
    if (r == null) return -1;
    try { return Double.parseDouble(r.getOrDefault(k, "")); } catch (NumberFormatException e) { return -1; }
  }
}
