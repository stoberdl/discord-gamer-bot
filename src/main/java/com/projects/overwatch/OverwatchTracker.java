package com.projects.overwatch;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.awt.Color;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Occasional-poll Overwatch match tracker. Every few minutes it re-reads each tracked player's
 * public career profile (OverFast); when the games-played counters move, the career-total
 * DELTAS are that match's stats (elims, deaths, damage, healing, blocked...) and the hero whose
 * playtime moved is who they played. One embed per poll cycle goes to {@code #overwatch},
 * players sorted tank &gt; damage &gt; support.
 *
 * <p>Hard limit baked into the design: Blizzard exposes no match/lobby API, so only TRACKED
 * players can appear - the other people in the lobby are invisible. Detection also lags a few
 * minutes behind match end (career pages update post-match, plus cache).
 *
 * <p>Roster lives in {@code logs/overwatch_roster.json} (editable via the {@code discord ow}
 * track/untrack ops), poll snapshots in {@code logs/overwatch_snapshots.json}.
 */
public final class OverwatchTracker {
  private static final Logger logger = LoggerFactory.getLogger(OverwatchTracker.class);
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  private static final Path ROSTER_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/overwatch_roster.json");
  private static final Path SNAP_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/overwatch_snapshots.json");
  private static final Path LAST_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/overwatch_last_match.json");
  private static final String CHANNEL_NAME = "overwatch";
  private static final long POLL_SECONDS = 180;
  private static final List<String> TRACKED_MODES = List.of("competitive");
  /** One-shot trigger: a JSON array of player ids whose baseline is wiped on next start. */
  private static final Path REBASELINE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/overwatch_rebaseline.json");

  
  private static final List<String[]> SEED_PLAYERS = List.of(
      new String[] {"c151a4c7e220cff4b1%7C1d9def2d56933a84b0ceeeb4a2521d0d", "Player7"},
      new String[] {"c457be8bbf5994bdece33aa1d506a10f%7C898a9f89a7cb79fd1fb181a8b2687427",
          "Member4"});

  /** Career-total counters worth snapshotting - monotonic within a season, so diffable. */
  private static final Set<String> SNAP_KEYS = Set.of(
      "games_played", "games_won", "games_lost", "time_played",
      "eliminations", "deaths", "assists", "final_blows", "solo_kills",
      "hero_damage_done", "all_damage_done", "healing_done", "damage_blocked",
      "objective_kills", "objective_time", "environmental_kills", "multikills");

  private static final ScheduledExecutorService SCHEDULER =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "ow-tracker");
        t.setDaemon(true);
        return t;
      });

  private static volatile JDA jda;
  private static volatile Map<String, JsonObject> heroInfo = Map.of();
  private static final Map<String, String> HERO_BANNERS = new ConcurrentHashMap<>();
  /** Last time a match post went out, and what it was - stops repeat re-posts of one game. */
  private static volatile long lastPostedAt;
  private static volatile String lastPostedKey = "";
  static final long REPOST_COOLDOWN_MS = 10 * 60 * 1000L;
  private static final Object FILE_LOCK = new Object();
  private static final Map<String, JsonObject> SNAPSHOTS = new ConcurrentHashMap<>();

  private OverwatchTracker() {}

  /** Starts polling. Safe to call once from bot startup. */
  public static void start(final JDA jdaInstance) {
    jda = jdaInstance;
    loadSnapshots();
    applyRebaseline();
    if (roster().isEmpty()) {
      final List<JsonObject> seeds = new ArrayList<>();
      for (final String[] seed : SEED_PLAYERS) {
        final JsonObject entry = new JsonObject();
        entry.addProperty("id", seed[0]);
        entry.addProperty("label", seed[1]);
        seeds.add(entry);
      }
      saveRoster(seeds);
      logger.info("[OW] seeded roster with {} pinned accounts", seeds.size());
    }
    SCHEDULER.scheduleWithFixedDelay(OverwatchTracker::pollSafely,
        30, POLL_SECONDS, TimeUnit.SECONDS);
    logger.info("[OW] tracker started - {} players, every {}s -> #{}",
        roster().size(), POLL_SECONDS, CHANNEL_NAME);
  }

  // --- roster (used by OverwatchTools ops too) ------------------------------

  /** Roster entries as {id, label}. Legacy name-only entries are dropped (they were resolved
   * by display name, which picks wrong same-name accounts - re-track via op=search). */
  public static synchronized List<JsonObject> roster() {
    try {
      if (Files.exists(ROSTER_FILE)) {
        final JsonObject o = JsonParser
            .parseString(Files.readString(ROSTER_FILE, StandardCharsets.UTF_8)).getAsJsonObject();
        final List<JsonObject> players = new ArrayList<>();
        boolean legacyDropped = false;
        for (final JsonElement el : o.getAsJsonArray("players")) {
          if (el.isJsonObject() && el.getAsJsonObject().has("id")) {
            players.add(el.getAsJsonObject());
          } else {
            legacyDropped = true;
          }
        }
        if (legacyDropped) {
          logger.warn("[OW] dropped legacy name-only roster entries - re-track by player_id");
          saveRoster(players);
        }
        return players;
      }
    } catch (final Exception e) {
      logger.warn("[OW] roster load failed: {}", e.getMessage());
    }
    return List.of();
  }

  /** Adds a pinned account. Returns false if the id or label is already tracked. */
  public static synchronized boolean track(final String playerId, final String label) {
    final List<JsonObject> players = new ArrayList<>(roster());
    for (final JsonObject p : players) {
      if (p.get("id").getAsString().equals(playerId)
          || p.get("label").getAsString().equalsIgnoreCase(label)) {
        return false;
      }
    }
    final JsonObject entry = new JsonObject();
    entry.addProperty("id", playerId);
    entry.addProperty("label", label);
    players.add(entry);
    saveRoster(players);
    return true;
  }

  /** Removes by label or player_id (case-insensitive). Returns false if not tracked. */
  public static synchronized boolean untrack(final String key) {
    final List<JsonObject> players = new ArrayList<>(roster());
    final boolean removed = players.removeIf(p -> {
      final boolean match = p.get("label").getAsString().equalsIgnoreCase(key)
          || p.get("id").getAsString().equalsIgnoreCase(key.replace("|", "%7C"));
      if (match) {
        SNAPSHOTS.remove(p.get("id").getAsString());
      }
      return match;
    });
    if (removed) {
      saveRoster(players);
    }
    return removed;
  }

  private static void saveRoster(final List<JsonObject> players) {
    try {
      final JsonObject o = new JsonObject();
      final JsonArray arr = new JsonArray();
      players.forEach(arr::add);
      o.add("players", arr);
      Files.createDirectories(ROSTER_FILE.getParent());
      Files.writeString(ROSTER_FILE, GSON.toJson(o), StandardCharsets.UTF_8);
    } catch (final Exception e) {
      logger.warn("[OW] roster save failed: {}", e.getMessage());
    }
  }

  // --- first-time account picker --------------------------------------------

  /** messageId -> candidate rows of a pending "which account is yours" picker. */
  private static final Map<String, JsonArray> PENDING_PICKS = new ConcurrentHashMap<>();
  public static final String PICK_PREFIX = "owpick:";

  /**
   * Posts the first-time disambiguation embed: one card per same-name account with its pfp,
   * fingerprint (top heroes, games, title) and a numbered button. Whoever clicks pins that
   * account into the tracker roster. Returns false if the channel is unavailable.
   */
  public static boolean postPicker(final String channelId, final String name,
      final JsonArray candidates) {
    final JDA j = jda;
    if (j == null) {
      return false;
    }
    final TextChannel channel = j.getTextChannelById(channelId);
    if (channel == null) {
      return false;
    }
    final int count = Math.min(candidates.size(), 9);
    final List<net.dv8tion.jda.api.entities.MessageEmbed> embeds = new ArrayList<>();
    final List<net.dv8tion.jda.api.interactions.components.buttons.Button> buttons =
        new ArrayList<>();
    for (int i = 0; i < count; i++) {
      final JsonObject c = candidates.get(i).getAsJsonObject();
      final boolean isPublic = c.has("public") && c.get("public").getAsBoolean();
      final EmbedBuilder eb = new EmbedBuilder()
          .setTitle((i + 1) + ". " + str(c, "name")
              + (str(c, "title").isEmpty() ? "" : " — " + str(c, "title")))
          .setColor(isPublic ? new Color(0x5865F2) : new Color(0x99AAB5));
      if (!str(c, "avatar").isEmpty()) {
        eb.setThumbnail(str(c, "avatar"));
      }
      final StringBuilder desc = new StringBuilder();
      desc.append(isPublic ? "✅ public" : "🔒 PRIVATE - can't track until flipped public");
      if (c.has("total_games")) {
        desc.append("\n").append(String.format(Locale.US, "%,d", c.get("total_games").getAsLong()))
            .append(" games");
      }
      if (c.has("top_heroes") && !c.getAsJsonArray("top_heroes").isEmpty()) {
        final List<String> tops = new ArrayList<>();
        c.getAsJsonArray("top_heroes").forEach(h -> tops.add(prettyHero(h.getAsString())));
        desc.append("\nmains: ").append(String.join(", ", tops));
      }
      if (c.has("profile_age_days")) {
        desc.append("\nprofile snapshot ").append(c.get("profile_age_days").getAsLong())
            .append("d old");
      }
      eb.setDescription(desc.toString());
      embeds.add(eb.build());
      buttons.add(net.dv8tion.jda.api.interactions.components.buttons.Button
          .primary(PICK_PREFIX + i, String.valueOf(i + 1)).withDisabled(!isPublic));
    }
    buttons.add(net.dv8tion.jda.api.interactions.components.buttons.Button
        .danger(PICK_PREFIX + "x", "none of these"));
    final List<net.dv8tion.jda.api.interactions.components.ActionRow> rows = new ArrayList<>();
    for (int i = 0; i < buttons.size(); i += 5) {
      rows.add(net.dv8tion.jda.api.interactions.components.ActionRow.of(
          buttons.subList(i, Math.min(i + 5, buttons.size()))));
    }
    channel.sendMessage("which **" + name + "** is the right one? pick by mains/pfp:")
        .setEmbeds(embeds)
        .setComponents(rows)
        .queue(msg -> {
          PENDING_PICKS.put(msg.getId(), candidates);
          logger.info("[OW] posted account picker for '{}' ({} candidates)", name, count);
        }, err -> logger.warn("[OW] picker post failed: {}", err.getMessage()));
    return true;
  }

  /** Button handler for {@link #PICK_PREFIX} clicks (routed from ButtonListener). */
  public static void handlePickButton(
      final net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent event) {
    final JsonArray candidates = PENDING_PICKS.get(event.getMessageId());
    if (candidates == null) {
      event.reply("this picker expired (bot restarted) - ask to track again")
          .setEphemeral(true).queue();
      return;
    }
    final String which = event.getComponentId().substring(PICK_PREFIX.length());
    if ("x".equals(which)) {
      PENDING_PICKS.remove(event.getMessageId());
      event.editMessage("picker cancelled - if the right account is missing, their career "
          + "profile is probably private (Options > Social > Career Profile Visibility)")
          .setEmbeds().setComponents().queue();
      return;
    }
    final JsonObject c = candidates.get(Integer.parseInt(which)).getAsJsonObject();
    final String label = str(c, "name");
    final boolean added = track(c.get("player_id").getAsString(), label);
    PENDING_PICKS.remove(event.getMessageId());
    final String by = event.getUser() != null ? event.getUser().getName() : "?";
    logger.info("[OW] picker: {} chose {} ({})", by, label,
        c.get("player_id").getAsString());
    event.editMessage(added
            ? "✅ locked in - tracking **" + label + "**, match embeds will hit #overwatch"
            : "**" + label + "** was already tracked - nothing changed")
        .setEmbeds(event.getMessage().getEmbeds().get(Integer.parseInt(which)))
        .setComponents().queue();
  }

  // --- polling --------------------------------------------------------------

  private static void pollSafely() {
    try {
      poll();
    } catch (final Exception e) {
      logger.warn("[OW] poll failed: {}", e.getMessage());
    }
  }

  private static void poll() throws Exception {
    final List<JsonObject> reports = new ArrayList<>();
    for (final JsonObject entry : roster()) {
      try {
        final JsonObject report = pollPlayer(
            entry.get("id").getAsString(), entry.get("label").getAsString());
        if (report != null) {
          reports.add(report);
        }
      } catch (final Exception e) {
        logger.debug("[OW] poll of {} failed: {}", str(entry, "label"), e.getMessage());
      }
      Thread.sleep(500);
    }
    if (!reports.isEmpty()) {
      saveSnapshots();
      saveLast(reports);
      postEmbed(reports);
    } else {
      saveSnapshots();
    }
  }

  /** Returns a finished-match report for this pinned account, or null if nothing new. */
  private static JsonObject pollPlayer(final String playerId, final String label) {
    final JsonObject summary = OverFastClient.summary(playerId).orElse(null);
    if (summary == null) {
      return null; // private or unreachable right now
    }
    final long updatedAt = summary.has("last_updated_at") && !summary.get("last_updated_at").isJsonNull()
        ? summary.get("last_updated_at").getAsLong() : 0;
    final JsonObject prev = SNAPSHOTS.get(playerId);
    if (prev != null && prev.get("updated").getAsLong() == updatedAt) {
      return null; // profile unchanged; our request keeps the OverFast cache revalidating
    }

    final JsonObject cur = new JsonObject();
    cur.addProperty("updated", updatedAt);
    cur.add("ranks", flattenRanks(summary));
    final JsonObject modes = new JsonObject();
    for (final String mode : TRACKED_MODES) {
      final JsonObject stats = OverFastClient.stats(playerId, mode, null).orElse(null);
      if (stats != null) {
        modes.add(mode, snapshotMode(stats));
      }
    }
    cur.add("modes", modes);
    cur.addProperty("checked_at", Instant.now().toString());
    SNAPSHOTS.put(playerId, cur);
    if (prev == null) {
      logger.info("[OW] baseline saved for {}", label);
      return null;
    }
    final JsonObject report = diff(label, prev, cur);
    if (report != null) {
      report.addProperty("avatar", str(summary, "avatar"));
      report.addProperty("namecard", str(summary, "namecard"));
      report.addProperty("title", str(summary, "title"));
      if (summary.has("endorsement") && summary.get("endorsement").isJsonObject()
          && summary.getAsJsonObject("endorsement").has("level")) {
        report.addProperty("endorsement",
            summary.getAsJsonObject("endorsement").get("level").getAsInt());
      }
      report.add("rank_badges", rankBadges(summary));
    }
    return report;
  }

  /** Keeps only the diffable counters: all-heroes + per played hero. */
  private static JsonObject snapshotMode(final JsonObject stats) {
    final JsonObject out = new JsonObject();
    for (final Map.Entry<String, JsonElement> hero : stats.entrySet()) {
      if (!hero.getValue().isJsonArray()) {
        continue;
      }
      final JsonObject flat = new JsonObject();
      for (final JsonElement catEl : hero.getValue().getAsJsonArray()) {
        final JsonObject cat = catEl.getAsJsonObject();
        if (!cat.has("stats") || !cat.get("stats").isJsonArray()) {
          continue;
        }
        for (final JsonElement sEl : cat.getAsJsonArray("stats")) {
          final JsonObject s = sEl.getAsJsonObject();
          final String statKey = s.get("key").getAsString();
          if (SNAP_KEYS.contains(statKey) && s.get("value").isJsonPrimitive()
              && s.getAsJsonPrimitive("value").isNumber()) {
            flat.addProperty(statKey, s.get("value").getAsLong());
          }
        }
      }
      if (flat.has("games_played") && flat.get("games_played").getAsLong() > 0) {
        out.add(hero.getKey(), flat);
      }
    }
    return out;
  }

  /** Builds one player's finished-match report from snapshot deltas, or null. */
  static JsonObject diff(final String name, final JsonObject prev, final JsonObject cur) {
    final JsonObject report = new JsonObject();
    report.addProperty("name", name);
    final JsonArray modeReports = new JsonArray();
    for (final String mode : TRACKED_MODES) {
      final JsonObject curMode = sub(sub(cur, "modes"), mode);
      JsonObject prevMode = sub(sub(prev, "modes"), mode);
      if (curMode == null) {
        continue;
      }
      final JsonObject curAll = sub(curMode, "all-heroes");
      JsonObject prevAll = prevMode == null ? null : sub(prevMode, "all-heroes");
      if (curAll == null) {
        continue;
      }
      if (prevAll != null && (delta(curAll, prevAll, "games_played") < 0
          || delta(curAll, prevAll, "time_played") < 0)) {
        prevMode = null;
        prevAll = null;
      }
      final long games = delta(curAll, prevAll, "games_played");
      if (games <= 0) {
        continue; // nothing new finished since the last poll
      }
      final JsonObject m = new JsonObject();
      m.addProperty("mode", mode);
      m.addProperty("games", games);
      m.addProperty("wins", Math.max(0, delta(curAll, prevAll, "games_won")));
      final JsonObject statDeltas = new JsonObject();
      for (final String k : List.of("eliminations", "deaths", "assists", "final_blows",
          "solo_kills", "hero_damage_done", "healing_done", "damage_blocked",
          "objective_kills", "objective_time", "environmental_kills", "multikills",
          "time_played")) {
        final long d = delta(curAll, prevAll, k);
        if (d > 0) {
          statDeltas.addProperty(k, d);
        }
      }
      m.add("stats", statDeltas);
      // whose playtime moved = the hero(es) they played
      final JsonArray heroes = new JsonArray();
      for (final Map.Entry<String, JsonElement> h : curMode.entrySet()) {
        if ("all-heroes".equals(h.getKey())) {
          continue;
        }
        final long heroTime = delta(h.getValue().getAsJsonObject(),
            prevMode == null ? null : sub(prevMode, h.getKey()), "time_played");
        if (heroTime > 30) {
          final JsonObject hr = new JsonObject();
          hr.addProperty("hero", h.getKey());
          hr.addProperty("seconds", heroTime);
          heroes.add(hr);
        }
      }
      m.add("heroes", heroes);
      modeReports.add(m);
    }
    if (modeReports.isEmpty()) {
      return null; // profile updated but no finished games (menu time, privacy toggles...)
    }
    report.add("modes", modeReports);
    final JsonArray rankChanges = new JsonArray();
    final JsonObject prevRanks = sub(prev, "ranks");
    for (final Map.Entry<String, JsonElement> e : sub(cur, "ranks").entrySet()) {
      final String before = prevRanks != null && prevRanks.has(e.getKey())
          ? prevRanks.get(e.getKey()).getAsString() : "";
      if (!before.isEmpty() && !before.equals(e.getValue().getAsString())) {
        rankChanges.add(e.getKey() + ": " + before + " → " + e.getValue().getAsString());
      }
    }
    report.add("rank_changes", rankChanges);
    return report;
  }

  private static void saveLast(final List<JsonObject> reports) {
    synchronized (FILE_LOCK) {
      try {
        final JsonArray arr = new JsonArray();
        reports.forEach(arr::add);
        Files.createDirectories(LAST_FILE.getParent());
        Files.writeString(LAST_FILE, GSON.toJson(arr), StandardCharsets.UTF_8);
      } catch (final Exception e) {
        logger.warn("[OW] last-match save failed: {}", e.getMessage());
      }
    }
  }

  /** Result of {@link #repostLast}: posted, nothing saved, or that same game went out recently. */
  public enum Repost { POSTED, NONE, RECENT }

  /** Re-posts the most recent finished-match card to #overwatch. */
  public static Repost repostLast() {
    final List<JsonObject> reports = loadLast();
    if (reports.isEmpty()) {
      return Repost.NONE;
    }
    if (isRecentRepeat(reports.toString(), System.currentTimeMillis())) {
      return Repost.RECENT;
    }
    postEmbed(reports);
    return Repost.POSTED;
  }

  /** True when this exact match already went out inside the cooldown. */
  static boolean isRecentRepeat(final String key, final long now) {
    return key.equals(lastPostedKey) && now - lastPostedAt < REPOST_COOLDOWN_MS;
  }

  static void markPosted(final String key, final long now) {
    lastPostedKey = key;
    lastPostedAt = now;
  }

  private static List<JsonObject> loadLast() {
    final List<JsonObject> reports = new ArrayList<>();
    synchronized (FILE_LOCK) {
      try {
        if (!Files.exists(LAST_FILE)) {
          return List.of();
        }
        JsonParser.parseString(Files.readString(LAST_FILE, StandardCharsets.UTF_8))
            .getAsJsonArray().forEach(e -> reports.add(e.getAsJsonObject()));
      } catch (final Exception e) {
        logger.warn("[OW] last-match load failed: {}", e.getMessage());
        return List.of();
      }
    }
    return reports;
  }

  // --- embed ----------------------------------------------------------------

  private static void postEmbed(final List<JsonObject> reports) {
    final JDA j = jda;
    if (j == null) {
      return;
    }
    final List<TextChannel> channels = j.getGuilds().stream()
        .flatMap(g -> com.projects.util.ChannelNames.find(g, CHANNEL_NAME).stream()).toList();
    if (channels.isEmpty()) {
      logger.warn("[OW] no #{} channel found - match embed dropped", CHANNEL_NAME);
      return;
    }
    markPosted(reports.toString(), System.currentTimeMillis());
    reports.sort(Comparator.comparingInt(OverwatchTracker::roleOrder));
    final byte[] png = OverwatchCard.render(reports, OverwatchTracker::heroInfo,
        OverwatchTracker::heroBanner);
    if (png != null) {
      channels.get(0).sendFiles(net.dv8tion.jda.api.utils.FileUpload.fromData(png,
          "ow_match.png")).queue(
          ok -> logger.info("[OW] match card posted ({} players)", reports.size()),
          err -> logger.warn("[OW] card post failed: {}", err.getMessage()));
      return;
    }

    long totalGames = 0;
    long totalWins = 0;
    boolean anyRanked = false;
    for (final JsonObject r : reports) {
      for (final JsonElement mEl : r.getAsJsonArray("modes")) {
        final JsonObject m = mEl.getAsJsonObject();
        totalGames += m.get("games").getAsLong();
        totalWins += m.get("wins").getAsLong();
        anyRanked |= "competitive".equals(m.get("mode").getAsString());
      }
    }
    final boolean allWon = totalWins == totalGames;
    final boolean allLost = totalWins == 0;
    final EmbedBuilder embed = new EmbedBuilder()
        .setColor(allWon ? new Color(0x43B581) : allLost ? new Color(0xF04747)
            : new Color(0xFAA61A))
        .setTitle((anyRanked ? "🏆 Ranked" : "🎮 Quickplay") + " · "
            + (totalGames == 1
                ? "match finished — " + (allWon ? "VICTORY" : "DEFEAT")
                : totalGames + " matches finished — " + totalWins + "W "
                    + (totalGames - totalWins) + "L"))
        .setFooter("tracked players only · blizzard exposes no lobby/scoreboard data · "
            + "stats are career deltas, may lag a few min");

    for (final JsonObject r : reports) {
      for (final JsonElement mEl : r.getAsJsonArray("modes")) {
        final JsonObject m = mEl.getAsJsonObject();
        embed.addField(fieldTitle(r, m), fieldBody(r, m), false);
      }
    }
    channels.get(0).sendMessageEmbeds(embed.build()).queue(
        ok -> logger.info("[OW] match embed posted ({} players)", reports.size()),
        err -> logger.warn("[OW] embed post failed: {}", err.getMessage()));
  }

  private static String fieldTitle(final JsonObject report, final JsonObject mode) {
    final StringBuilder heroes = new StringBuilder();
    final List<JsonObject> played = heroesByTime(mode);
    for (final JsonObject h : played) {
      if (heroes.length() > 0) {
        heroes.append(", ");
      }
      heroes.append(prettyHero(h.get("hero").getAsString()));
    }
    final long games = mode.get("games").getAsLong();
    final long wins = mode.get("wins").getAsLong();
    final String result = games == 1 ? (wins == 1 ? "✅ WIN" : "❌ LOSS")
        : "🔁 " + games + " games (" + wins + "W-" + (games - wins) + "L)";
    final String role = played.isEmpty() ? ""
        : roleEmoji(heroRole(played.get(0).get("hero").getAsString())) + " ";
    return role + report.get("name").getAsString()
        + (heroes.length() > 0 ? " — " + heroes : "") + " · " + result
        + ("competitive".equals(mode.get("mode").getAsString()) ? " (ranked)" : "");
  }

  private static String fieldBody(final JsonObject report, final JsonObject mode) {
    final JsonObject s = mode.getAsJsonObject("stats");
    final List<String> line1 = new ArrayList<>();
    addStat(line1, s, "eliminations", "Elims");
    addStat(line1, s, "deaths", "Deaths");
    addStat(line1, s, "assists", "Assists");
    addStat(line1, s, "final_blows", "Final blows");
    addStat(line1, s, "solo_kills", "Solo");
    final List<String> line2 = new ArrayList<>();
    addStat(line2, s, "hero_damage_done", "Dmg");
    addStat(line2, s, "healing_done", "Heal");
    addStat(line2, s, "damage_blocked", "Blocked");
    final List<String> line3 = new ArrayList<>();
    addStat(line3, s, "objective_kills", "Obj kills");
    if (s.has("objective_time")) {
      line3.add("Obj time " + mmss(s.get("objective_time").getAsLong()));
    }
    addStat(line3, s, "environmental_kills", "Env kills");
    addStat(line3, s, "multikills", "Multikills");
    if (s.has("time_played")) {
      line3.add("Played " + mmss(s.get("time_played").getAsLong()));
    }
    final StringBuilder body = new StringBuilder();
    if (!line1.isEmpty()) {
      body.append("`").append(String.join(" · ", line1)).append("`\n");
    }
    if (!line2.isEmpty()) {
      body.append("`").append(String.join(" · ", line2)).append("`\n");
    }
    if (!line3.isEmpty()) {
      body.append("`").append(String.join(" · ", line3)).append("`\n");
    }
    for (final JsonElement rc : report.getAsJsonArray("rank_changes")) {
      body.append("📈 ").append(rc.getAsString()).append("\n");
    }
    return body.length() == 0 ? "no stat movement recorded" : body.toString().stripTrailing();
  }

  private static void addStat(final List<String> line, final JsonObject stats,
      final String key, final String label) {
    if (stats.has(key)) {
      line.add(label + " " + String.format(Locale.US, "%,d", stats.get(key).getAsLong()));
    }
  }

  private static List<JsonObject> heroesByTime(final JsonObject mode) {
    final List<JsonObject> heroes = new ArrayList<>();
    for (final JsonElement h : mode.getAsJsonArray("heroes")) {
      heroes.add(h.getAsJsonObject());
    }
    heroes.sort(Comparator.comparingLong(h -> -h.get("seconds").getAsLong()));
    return heroes;
  }

  private static int roleOrder(final JsonObject report) {
    for (final JsonElement mEl : report.getAsJsonArray("modes")) {
      final List<JsonObject> played = heroesByTime(mEl.getAsJsonObject());
      if (!played.isEmpty()) {
        return switch (heroRole(played.get(0).get("hero").getAsString())) {
          case "tank" -> 0;
          case "damage" -> 1;
          case "support" -> 2;
          default -> 3;
        };
      }
    }
    return 3;
  }

  private static String heroRole(final String heroKey) {
    final JsonObject info = heroInfo(heroKey);
    return info == null ? "" : str(info, "role");
  }

  /** {key, name, role, portrait} from OverFast /heroes, cached; null when unknown. */
  static JsonObject heroInfo(final String heroKey) {
    if (heroInfo.isEmpty()) {
      final Map<String, JsonObject> all = new HashMap<>();
      OverFastClient.get("/heroes").ifPresent(resp -> {
        if (resp.isJsonArray()) {
          for (final JsonElement el : resp.getAsJsonArray()) {
            final JsonObject h = el.getAsJsonObject();
            all.put(h.get("key").getAsString(), h);
          }
        }
      });
      if (!all.isEmpty()) {
        heroInfo = all;
      }
    }
    return heroInfo.get(heroKey);
  }

  /** Smallest background art of a hero (OverFast /heroes/{key}), cached; "" when missing. */
  static String heroBanner(final String heroKey) {
    return HERO_BANNERS.computeIfAbsent(heroKey, k -> {
      try {
        final JsonElement resp = OverFastClient.get("/heroes/" + k).orElse(null);
        if (resp != null && resp.isJsonObject()
            && resp.getAsJsonObject().has("backgrounds")
            && resp.getAsJsonObject().get("backgrounds").isJsonArray()
            && !resp.getAsJsonObject().getAsJsonArray("backgrounds").isEmpty()) {
          return str(resp.getAsJsonObject().getAsJsonArray("backgrounds").get(0)
              .getAsJsonObject(), "url");
        }
      } catch (final Exception e) {
        logger.debug("[OW] banner lookup for {} failed: {}", k, e.getMessage());
      }
      return "";
    });
  }

  private static String roleEmoji(final String role) {
    return switch (role) {
      case "tank" -> "🛡️";
      case "damage" -> "⚔️";
      case "support" -> "💉";
      default -> "🎮";
    };
  }

  private static String prettyHero(final String key) {
    final StringBuilder out = new StringBuilder();
    for (final String part : key.split("-")) {
      if (out.length() > 0) {
        out.append(" ");
      }
      out.append(part.isEmpty() ? part
          : Character.toUpperCase(part.charAt(0)) + part.substring(1));
    }
    return out.toString();
  }

  private static String mmss(final long seconds) {
    return seconds / 60 + ":" + String.format(Locale.US, "%02d", seconds % 60);
  }

  // --- snapshot persistence ---------------------------------------------------

  private static void loadSnapshots() {
    synchronized (FILE_LOCK) {
      try {
        if (Files.exists(SNAP_FILE)) {
          final JsonObject all = JsonParser
              .parseString(Files.readString(SNAP_FILE, StandardCharsets.UTF_8)).getAsJsonObject();
          for (final Map.Entry<String, JsonElement> e : all.entrySet()) {
            SNAPSHOTS.put(e.getKey(), e.getValue().getAsJsonObject());
          }
          logger.info("[OW] loaded {} player snapshots", SNAPSHOTS.size());
        }
      } catch (final Exception e) {
        logger.warn("[OW] snapshot load failed - starting fresh: {}", e.getMessage());
      }
    }
  }

  /**
   * Wipes the stored games of every player id listed in {@link #REBASELINE_FILE}, so the next
   * poll counts all of their current games as new and posts a card. File is deleted after use.
   */
  private static void applyRebaseline() {
    try {
      if (!Files.exists(REBASELINE_FILE)) {
        return;
      }
      final JsonArray ids = JsonParser
          .parseString(Files.readString(REBASELINE_FILE, StandardCharsets.UTF_8)).getAsJsonArray();
      for (final JsonElement id : ids) {
        final JsonObject snap = SNAPSHOTS.get(id.getAsString());
        if (snap != null) {
          wipeGames(snap);
          logger.info("[OW] baseline reset for {}", id.getAsString());
        }
      }
      saveSnapshots();
      Files.delete(REBASELINE_FILE);
    } catch (final Exception e) {
      logger.warn("[OW] rebaseline failed: {}", e.getMessage());
    }
  }

  /** Forces the next poll to re-diff: stale update stamp, empty mode counters, ranks kept. */
  static void wipeGames(final JsonObject snap) {
    snap.addProperty("updated", 0);
    final JsonObject modes = new JsonObject();
    for (final String mode : TRACKED_MODES) {
      modes.add(mode, new JsonObject());
    }
    snap.add("modes", modes);
  }

  private static void saveSnapshots() {
    synchronized (FILE_LOCK) {
      try {
        final JsonObject all = new JsonObject();
        for (final Map.Entry<String, JsonObject> e : new LinkedHashMap<>(SNAPSHOTS).entrySet()) {
          all.add(e.getKey(), e.getValue());
        }
        Files.createDirectories(SNAP_FILE.getParent());
        Files.writeString(SNAP_FILE, GSON.toJson(all), StandardCharsets.UTF_8);
      } catch (final Exception e) {
        logger.warn("[OW] snapshot save failed: {}", e.getMessage());
      }
    }
  }

  // --- tiny helpers -----------------------------------------------------------

  private static JsonObject sub(final JsonObject o, final String key) {
    return o != null && o.has(key) && o.get(key).isJsonObject() ? o.getAsJsonObject(key) : null;
  }

  private static long delta(final JsonObject cur, final JsonObject prev, final String key) {
    final long c = cur != null && cur.has(key) ? cur.get(key).getAsLong() : 0;
    final long p = prev != null && prev.has(key) ? prev.get(key).getAsLong() : 0;
    return c - p;
  }

  /** role -> {label "Platinum 5", icon rank png}; pc wins over console. Empty if unranked. */
  static JsonObject rankBadges(final JsonObject summary) {
    final JsonObject out = new JsonObject();
    final JsonObject comp = sub(summary, "competitive");
    if (comp == null) {
      return out;
    }
    for (final String platform : List.of("pc", "console")) {
      final JsonObject p = sub(comp, platform);
      if (p == null) {
        continue;
      }
      for (final String role : List.of("tank", "damage", "support", "open")) {
        final JsonObject r = sub(p, role);
        if (r == null || out.has(role) || str(r, "division").isEmpty()) {
          continue;
        }
        final JsonObject badge = new JsonObject();
        final String div = str(r, "division");
        badge.addProperty("label", Character.toUpperCase(div.charAt(0)) + div.substring(1)
            + " " + str(r, "tier"));
        badge.addProperty("icon", str(r, "rank_icon"));
        out.add(role, badge);
      }
    }
    return out;
  }

  private static JsonObject flattenRanks(final JsonObject summary) {
    final JsonObject out = new JsonObject();
    if (!summary.has("competitive") || !summary.get("competitive").isJsonObject()) {
      return out;
    }
    for (final Map.Entry<String, JsonElement> platform
        : summary.getAsJsonObject("competitive").entrySet()) {
      if (!platform.getValue().isJsonObject()) {
        continue;
      }
      final JsonObject p = platform.getValue().getAsJsonObject();
      for (final String role : List.of("tank", "damage", "support", "open")) {
        if (p.has(role) && p.get(role).isJsonObject()) {
          final JsonObject r = p.getAsJsonObject(role);
          out.addProperty(platform.getKey() + " " + role,
              str(r, "division") + " " + r.get("tier").getAsInt());
        }
      }
    }
    return out;
  }

  private static String str(final JsonObject o, final String key) {
    return o.has(key) && !o.get(key).isJsonNull() && o.get(key).isJsonPrimitive()
        ? o.get(key).getAsString().trim() : "";
  }
}
