package com.projects.wow;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.ai.DiscordCommandExecutor;
import com.projects.botconfig.AppPaths;
import java.awt.Color;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.messages.MessageEditBuilder;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Live WoW Forever roster post in #wow-forever: one rendered image (render-card.js template
 * {@code wow_roster}), grouped by owner (plain names, no pings), re-rendered every 30 minutes into
 * the same pinned message. Falls back to the old embed if the render fails. {@code /wow} reposts
 * it at the bottom of the channel.
 * Owners and characters live in {@code data/wow_forever_roster.json}.
 */
public final class WowForeverRoster {
  private static final Logger logger = LoggerFactory.getLogger(WowForeverRoster.class);
  static final String CHANNEL_ID = "1514781278208000036";
  static final String CHANNEL_NAME = "wow-forever";
  private static final Path ROSTER_FILE =
      Path.of(AppPaths.PROJECT_DIR, "data", "wow_forever_roster.json");
  private static final Path STATE_FILE =
      Path.of(AppPaths.PROJECT_DIR, "logs", "wow_forever_post.json");
  private static final Gson GSON = new Gson();
  private static final String IMAGE_NAME = "wow-roster.png";
  /** Message text above the roster image. */
  static final String TITLE = "## WoW Forever Roster";
  private static final DateTimeFormatter FOOTER_TIME =
      DateTimeFormatter.ofPattern("MMM d, h:mm a").withZone(ZoneId.of("America/New_York"));

  private static ScheduledExecutorService scheduler;
  private static volatile JDA jdaRef;
  private static String messageId;
  private static String channelId;

  /** One owner and the character names they listed, in order. */
  record Owner(String owner, List<String> characters, int wellRested) {
    Owner(final String owner, final List<String> characters) {
      this(owner, characters, 0);
    }
  }

  /** What the API said about one character. {@code visible=false} means a 404 so far. */
  record Char(String name, boolean visible, int level, String cls, String race, String spec,
      int specId, int itemLevel, long lastLoginMs, Details details, JsonObject extra) {
    static Char unseen(final String name) {
      return new Char(name, false, 0, null, null, null, 0, 0, 0, null, null);
    }

    /** The same character with the WowForeverExtras block (talents, pets, career, ...). */
    Char withExtra(final JsonObject x) {
      return new Char(name, visible, level, cls, race, spec, specId, itemLevel, lastLoginMs,
          details, x);
    }
  }

  /** The extra panel data for the image: identity, stats, gear and professions. */
  record Details(String gender, String faction, int hp, int power, String powerType, int str,
      int agi, int sta, int intel, int armor, int ap, List<Gear> gear, List<Prof> profs,
      List<GearSet> sets) {}

  /** One equipped item; slot ("Head") and name feed the character screen (WowGearPicker). */
  record Gear(int itemId, String quality, String slot, String name, List<String> stats,
      List<String> enchants) {}

  /** The display_string of each entry of an equipment array ("+8 Attack Power"). */
  private static List<String> displays(final JsonObject item, final String key, final boolean nested) {
    final List<String> out = new ArrayList<>();
    if (!item.has(key) || !item.get(key).isJsonArray()) return out;
    for (final JsonElement e : item.getAsJsonArray(key)) {
      final JsonObject o = e.getAsJsonObject();
      final JsonObject d = nested ? (o.has("display") ? o.getAsJsonObject("display") : null) : o;
      final String s = d == null ? null : str(d, "display_string");
      if (s != null && !s.isBlank()) out.add(s);
    }
    return out;
  }

  /** An item set the character wears pieces of: worn/total and the bonus lines already active. */
  record GearSet(String name, int have, int total, List<String> active) {}

  record Prof(String name, int cur, int max) {}

  static final long REFRESH_SECONDS = 1800;

  static final long REPOST_SECONDS = 7200;
  static final int SCREEN_PX = 1170;
  private static final int HISTORY_LIMIT = 50;
  private static final int CHARS_PER_LINE = 100;
  private static final int LINE_PX = 22;
  private static final int AUTHOR_HEADER_PX = 44;
  private static final int MAX_IMAGE_W = 550;
  private static final int MAX_IMAGE_H = 350;
  private static final int EMBED_PX = 120;

  /** What one later message looks like, enough to guess its height on desktop. */
  record Shape(String authorId, String text, List<int[]> images, int embeds) {}

  /** Rough desktop pixel height of these messages (oldest first), as Discord stacks them. */
  static int estimateHeightPx(final List<Shape> msgs) {
    int px = 0;
    String lastAuthor = null;
    for (final Shape m : msgs) {
      if (!m.authorId().equals(lastAuthor)) px += AUTHOR_HEADER_PX;
      lastAuthor = m.authorId();
      final String text = m.text() == null ? "" : m.text().strip();
      if (!text.isEmpty()) {
        for (final String line : text.split("\n", -1)) {
          px += LINE_PX * Math.max(1, (line.length() + CHARS_PER_LINE - 1) / CHARS_PER_LINE);
        }
      }
      for (final int[] wh : m.images()) {
        final int w = wh[0], h = wh[1];
        px += 8 + (w <= 0 || h <= 0 ? MAX_IMAGE_H
            : (int) Math.min(MAX_IMAGE_H, h * Math.min(1.0, (double) MAX_IMAGE_W / w)));
      }
      px += EMBED_PX * m.embeds();
    }
    return px;
  }
  private static volatile long lastRepostMs = System.currentTimeMillis();

  private static String lastMoveState;

  /** Fingerprint of everything the roster shows per character (level, xp, logout, gear, ...). */
  static String charState(final Map<String, List<Char>> chars) {
    final List<String> parts = new ArrayList<>();
    for (final List<Char> list : chars.values()) {
      for (final Char c : list) {
        parts.add(c.name() + "|" + c.visible() + "|" + c.level() + "|" + c.spec() + "|"
            + c.itemLevel() + "|" + c.lastLoginMs() + "|" + c.details() + "|" + c.extra());
      }
    }
    java.util.Collections.sort(parts);
    return String.join("\n", parts);
  }

  /** /wow always moves; a scheduled move needs a character change since the last move. */
  static boolean changedSinceMove(final boolean manual, final String state, final String last) {
    return manual || last == null || !last.equals(state);
  }

  static final long RETRY_SECONDS = 120;
  static final int MAX_RETRIES = 3;
  private static int retries;
  /** Whether the tracked message currently shows a rendered image (persisted in STATE_FILE). */
  private static boolean postedImage;
  /** Last good lookup per character, used when the API times out so a panel does not go gray. */
  private static final Map<String, Char> LAST_GOOD = new java.util.concurrent.ConcurrentHashMap<>();

  private WowForeverRoster() {}

  public static synchronized void start(final JDA jda) {
    if (scheduler != null) return;
    jdaRef = jda;
    loadState();
    scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
      final Thread t = new Thread(r, "wow-forever-roster");
      t.setDaemon(true);
      return t;
    });
    scheduler.scheduleWithFixedDelay(
        () -> {
          retries = 0; // each regular cycle gets its own retries
          final long now = System.currentTimeMillis();
          final int px = pxAfterPost();
          final long until = pausedUntil();
          logger.info("WoW Forever roster check: {}", paused(now, until)
              ? "move-down paused until " + java.time.Instant.ofEpochMilli(until) + ", editing in place"
              : moveDecision(now, lastRepostMs, px));
          logger.info("WoW Forever roster: {}",
              safeRun(!paused(now, until) && dueForRepost(now, lastRepostMs, px), false));
        }, 60, REFRESH_SECONDS,
        TimeUnit.SECONDS);
    scheduleDaily();
    logger.info("WoW Forever roster started");
  }

  
  private static void scheduleDaily() {
    final ScheduledExecutorService s = scheduler;
    if (s == null) return;
    final long ms = WowForeverDaily.untilNext(java.time.ZonedDateTime.now()).toMillis();
    s.schedule(() -> {
      try {
        final Instant now = Instant.now();
        final String text = WowForeverDaily.digest(WowForeverHistory.dir,
            now.minus(java.time.Duration.ofDays(1)), now);
        final GuildMessageChannel ch = findChannel(jdaRef);
        if (text != null && ch != null) ch.sendMessage(text).complete();
        logger.info("WoW Forever daily digest: {}", text == null ? "nothing changed" : "posted");
      } catch (final RuntimeException e) {
        logger.warn("WoW Forever daily digest failed: {}", e.toString());
      } finally {
        scheduleDaily();
      }
    }, ms, TimeUnit.MILLISECONDS);
  }

  /** /wow: refresh, post a fresh copy at the bottom, pin it, delete the old one. */
  public static CompletableFuture<String> repost() {
    final CompletableFuture<String> done = new CompletableFuture<>();
    final ScheduledExecutorService s = scheduler;
    if (s == null) {
      done.complete("Roster is not running yet, try again in a minute.");
      return done;
    }
    s.execute(() -> done.complete(safeRun(true, true)));
    return done;
  }

  /** When a Discord message was created, from its snowflake id. */
  static long postedAtMs(final String snowflake) {
    return net.dv8tion.jda.api.utils.TimeUtil.getTimeCreated(Long.parseLong(snowflake))
        .toInstant().toEpochMilli();
  }

  static String moveDecision(final long nowMs, final long lastRepostMs, final int pxAfter) {
    final long mins = (nowMs - lastRepostMs) / 60_000;
    return (dueForRepost(nowMs, lastRepostMs, pxAfter) ? "moving down" : "staying put")
        + ": chat under it ~" + pxAfter + "/" + SCREEN_PX + "px, " + mins + "/"
        + REPOST_SECONDS / 60 + " min since last move";
  }

  static final Path PAUSE_FILE =
      Path.of(System.getProperty("user.home"), ".gamer-bot", "wow-movedown-paused-until");

  /** Epoch ms the move-down pause ends, 0 when there is no pause file. */
  static long pausedUntil() {
    try {
      return Files.exists(PAUSE_FILE) ? Long.parseLong(Files.readString(PAUSE_FILE).trim()) : 0;
    } catch (final IOException | RuntimeException e) {
      logger.warn("WoW Forever pause file unreadable: {}", e.toString());
      return 0;
    }
  }

  static boolean paused(final long nowMs, final long untilMs) {
    return nowMs < untilMs;
  }

  /** Two hours since the last repost and enough chat under the post to bury it. */
  static boolean dueForRepost(final long nowMs, final long lastRepostMs, final int pxAfter) {
    return nowMs - lastRepostMs >= REPOST_SECONDS * 1000 - 60_000
        && pxAfter >= SCREEN_PX;
  }

  /** Estimated desktop height of the chat under the live post; 0 when unknown. */
  private static int pxAfterPost() {
    final JDA jda = jdaRef;
    final String id = messageId;
    if (jda == null || id == null || channelId == null) return 0;
    try {
      final GuildMessageChannel ch = jda.getChannelById(GuildMessageChannel.class, channelId);
      if (ch == null) return 0;
      final List<Shape> shapes = new ArrayList<>();
      final var history = new ArrayList<>(ch.getHistoryAfter(id, HISTORY_LIMIT).complete()
          .getRetrievedHistory());
      java.util.Collections.reverse(history); // retrieved newest first
      for (final var msg : history) {
        final List<int[]> images = new ArrayList<>();
        for (final var a : msg.getAttachments()) {
          if (a.isImage() || a.isVideo()) images.add(new int[] {a.getWidth(), a.getHeight()});
        }
        shapes.add(new Shape(msg.getAuthor().getId(), msg.getContentDisplay(), images,
            msg.getEmbeds().size()));
      }
      return estimateHeightPx(shapes);
    } catch (final RuntimeException e) {
      logger.info("WoW Forever roster: history check failed ({})", e.toString());
      return 0;
    }
  }

  private static String safeRun(final boolean fresh) {
    return safeRun(fresh, false);
  }

  private static String safeRun(final boolean fresh, final boolean manual) {
    try {
      return run(fresh, manual);
    } catch (final RuntimeException e) {
      logger.error("WoW Forever roster update failed", e);
      return "Roster update failed: " + e.getMessage();
    }
  }

  private static String run(boolean fresh, final boolean manual) {
    final JDA jda = jdaRef;
    final GuildMessageChannel channel = findChannel(jda);
    if (channel == null) {
      logger.warn("WoW Forever roster: no #{} channel", CHANNEL_NAME);
      return "No #" + CHANNEL_NAME + " channel found.";
    }
    final List<Owner> owners = loadRoster();
    final Map<String, List<Char>> chars = new HashMap<>();
    for (final Owner o : owners) {
      final List<Char> list = new ArrayList<>();
      for (final String name : o.characters()) {
        list.add(fetch(name, o.wellRested()));
      }
      chars.put(o.owner(), list);
    }
    pingRestedOwners(channel, owners, chars);
    final String state = charState(chars);
    if (fresh && !changedSinceMove(manual, state, lastMoveState)) {
      logger.info("WoW Forever roster: no character change since last move, editing in place");
      fresh = false;
    }
    final JsonObject card = buildCard(owners, chars, WowForeverRoster::itemIcon,
        WowForeverRoster::specIcon, WowForeverRoster::renderUrl, Instant.now());
    WowGearPicker.setPicks(card);
    final Path image = render(card);
    if (image == null) {
      scheduleRetry();
      // A failed render on the automatic move-down keeps the pinned image; only /wow forces a post.
      if (keepLastImage(fresh && manual, postedImage, messageId)) {
        logger.warn("WoW Forever render failed - kept the pinned image, retry {}/{} in {}s",
            retries, MAX_RETRIES, RETRY_SECONDS);
        return "Render failed, kept the last roster image.";
      }
    } else {
      retries = 0;
    }
    final MessageEmbed embed = image == null
        ? buildEmbed(owners, chars, emojis(jda, chars), Instant.now()) : null;
    try {
      final String before = messageId;
      final String result = post(jda, channel, fresh, image, embed);
      if (!java.util.Objects.equals(before, messageId)) {
        lastMoveState = state;
        saveState();
      }
      if (image != null) {
        WowGearPicker.keepRoster(image);
        postPreview(jda, image);
      }
      return result;
    } finally {
      // The character screens are drawn after the roster is up, so a slow first draw (~25s for
      // everyone) never delays the roster itself. Unchanged characters are skipped.
      WowGearPicker.refresh(card);
      if (image != null) {
        try {
          Files.deleteIfExists(image);
        } catch (final IOException ignored) {
          // temp file, the OS cleans it eventually
        }
      }
    }
  }

  /** Daily ping to owners whose characters sit at the rested cap (see WowRestedAlerts). */
  private static void pingRestedOwners(final GuildMessageChannel channel, final List<Owner> owners,
      final Map<String, List<Char>> chars) {
    try {
      for (final String msg : WowRestedAlerts.due(owners, chars, Instant.now())) {
        channel.sendMessage(msg).setAllowedMentions(List.of()).queue(ok -> {},
            e -> logger.warn("WoW rested ping failed: {}", e.toString()));
      }
    } catch (final RuntimeException e) {
      logger.warn("WoW rested alerts failed: {}", e.toString());
    }
  }

  private static MessageEditData editData(final Path image, final MessageEmbed embed) {
    final MessageEditBuilder b = new MessageEditBuilder();
    if (image != null) {
      b.setEmbeds(List.of()).setAttachments(FileUpload.fromData(image.toFile(), IMAGE_NAME))
          .setContent(TITLE).setComponents(PICKER_LIVE ? WowGearPicker.rosterRows() : List.of());
    } else {
      b.setEmbeds(embed).setAttachments(List.of());
    }
    return b.build();
  }

  private static String post(final JDA jda, final GuildMessageChannel channel, final boolean fresh,
      final Path image, final MessageEmbed embed) {
    if (!fresh && messageId != null && channel.getId().equals(channelId)) {
      try {
        channel.editMessageById(messageId, editData(image, embed)).complete();
        postedImage = image != null;
        saveState();
        return image != null ? "Roster updated." : "Roster updated (embed, render failed).";
      } catch (final RuntimeException e) {
        logger.info("WoW Forever roster edit failed ({}), posting fresh", e.toString());
      }
    }
    final String oldMessage = messageId;
    final String oldChannel = channelId;
    final var msg = image != null
        ? channel.sendFiles(FileUpload.fromData(image.toFile(), IMAGE_NAME)).setContent(TITLE)
            .setComponents(PICKER_LIVE ? WowGearPicker.rosterRows() : List.of()).complete()
        : channel.sendMessageEmbeds(embed).complete();
    messageId = msg.getId();
    channelId = channel.getId();
    lastRepostMs = System.currentTimeMillis();
    postedImage = image != null;
    saveState();
    msg.pin().queue(ok -> {}, e -> logger.warn("WoW Forever pin failed: {}", e.toString()));
    if (oldMessage != null && oldChannel != null) {
      final GuildMessageChannel old = jda.getChannelById(GuildMessageChannel.class, oldChannel);
      if (old != null) old.deleteMessageById(oldMessage).queue(ok -> {}, e -> {});
    }
    return "Roster reposted in <#" + channelId + "> and pinned.";
  }

  static final String PREVIEW_CHANNEL_ID = "1110356420198400045";
  static final boolean PICKER_LIVE = true;
  private static String previewMessageId;

  
  private static void postPreview(final JDA jda, final Path image) {
    if (PICKER_LIVE) return;
    final GuildMessageChannel ch = jda.getChannelById(GuildMessageChannel.class, PREVIEW_CHANNEL_ID);
    if (ch == null) return;
    try {
      if (previewMessageId != null) {
        try {
          ch.editMessageById(previewMessageId, new MessageEditBuilder().setContent("")
              .setEmbeds(List.of()).setAttachments(FileUpload.fromData(image.toFile(), IMAGE_NAME))
              .setComponents(WowGearPicker.rosterRows()).build()).complete();
          return;
        } catch (final RuntimeException e) {
          logger.info("WoW Forever preview edit failed ({}), posting fresh", e.toString());
        }
      }
      previewMessageId = ch.sendFiles(FileUpload.fromData(image.toFile(), IMAGE_NAME))
          .setComponents(WowGearPicker.rosterRows()).complete().getId();
      saveState();
    } catch (final RuntimeException e) {
      logger.warn("WoW Forever preview post failed: {}", e.toString());
    }
  }

  /** Fields only the character pages use (render-wow.js reads them from a file instead). */
  private static final java.util.Set<String> PAGE_ONLY =
      java.util.Set.of("stats2", "mounts", "reps", "quests", "career", "bosses", "explore",
          "milestones");

  /**
   * The card JSON for the roster image. render-card.js gets it as one command-line argument, and
   * Linux caps a single argument at 128 KB; the full talent trees and career stats (~25 KB a
   * character) would pass that, so the roster image gets each tree's icon and points only.
   */
  static JsonObject rosterCard(final JsonObject card) {
    final JsonObject out = card.deepCopy();
    for (final JsonElement oe : out.getAsJsonArray("owners")) {
      for (final JsonElement ce : oe.getAsJsonObject().getAsJsonArray("chars")) {
        final JsonObject c = ce.getAsJsonObject();
        PAGE_ONLY.forEach(c::remove);
        if (c.has("professions")) {
          final JsonArray tiers = new JsonArray();
          for (final JsonElement pe : c.getAsJsonArray("professions")) {
            final JsonObject t = new JsonObject();
            t.add("name", pe.getAsJsonObject().get("name"));
            t.add("tier", pe.getAsJsonObject().get("tier"));
            if (pe.getAsJsonObject().has("icon")) t.add("icon", pe.getAsJsonObject().get("icon"));
            tiers.add(t);
          }
          c.add("professions", tiers);
        }
        if (!c.has("talent_trees")) continue;
        final JsonArray slim = new JsonArray();
        for (final JsonElement te : c.getAsJsonArray("talent_trees")) {
          final JsonObject t = te.getAsJsonObject();
          final JsonObject st = new JsonObject();
          st.add("name", t.get("name"));
          st.add("icon", t.get("icon"));
          st.add("spent", t.get("spent"));
          slim.add(st);
        }
        c.add("talent_trees", slim);
      }
    }
    return out;
  }

  /** Renders the roster image; null when the renderer fails (caller falls back to the embed). */
  private static Path render(final JsonObject card) {
    final String path = DiscordCommandExecutor.renderCard(rosterCard(card));
    return path == null ? null : Path.of(path);
  }

  private static String renderUrl(final String name) {
    try {
      return WowForeverApi.renderUrl(WowForeverApi.slug(name)).orElse(null);
    } catch (final IOException e) {
      return null;
    }
  }

  private static String itemIcon(final int id) {
    try {
      return WowForeverApi.itemIconUrl(id).orElse(null);
    } catch (final IOException e) {
      return null;
    }
  }

  private static String specIcon(final int id) {
    try {
      return id == 0 ? null : WowForeverApi.specIconUrl(id).orElse(null);
    } catch (final IOException e) {
      return null;
    }
  }

  /** The render-card.js {@code wow_roster} payload. Icon lookups are injected for tests. */
  static JsonObject buildCard(final List<Owner> owners, final Map<String, List<Char>> chars,
      final IntFunction<String> itemIcon, final IntFunction<String> specIcon,
      final java.util.function.Function<String, String> render, final Instant now) {
    final JsonObject card = new JsonObject();
    card.addProperty("template", "wow_roster");
    card.addProperty("footer", "updated " + FOOTER_TIME.format(now) + " EST");
    final JsonArray os = new JsonArray();
    for (final Owner o : owners) {
      final JsonObject oj = new JsonObject();
      oj.addProperty("owner", o.owner());
      if (o.wellRested() > 0) oj.addProperty("well_rested", o.wellRested());
      final JsonArray cs = new JsonArray();
      for (final Char c : sorted(chars.getOrDefault(o.owner(), List.of()))) {
        if (!stale(c, now)) cs.add(charJson(c, itemIcon, specIcon, render));
      }
      if (cs.isEmpty() && !chars.getOrDefault(o.owner(), List.of()).isEmpty()) continue;
      oj.add("chars", cs);
      os.add(oj);
    }
    card.add("owners", os);
    return card;
  }

  static final java.time.Duration HIDE_AFTER = java.time.Duration.ofDays(14);

  /** Visible, with a known last login more than {@link #HIDE_AFTER} before {@code now}. */
  static boolean stale(final Char c, final Instant now) {
    return c.visible() && c.lastLoginMs() > 0
        && now.toEpochMilli() - c.lastLoginMs() > HIDE_AFTER.toMillis();
  }

  private static JsonObject charJson(final Char c, final IntFunction<String> itemIcon,
      final IntFunction<String> specIcon, final java.util.function.Function<String, String> render) {
    final JsonObject j = new JsonObject();
    j.addProperty("name", c.name());
    j.addProperty("visible", c.visible());
    if (!c.visible()) return j;
    j.addProperty("level", c.level());
    j.addProperty("cls", c.cls());
    j.addProperty("race", c.race());
    j.addProperty("spec", c.spec());
    j.addProperty("spec_icon", c.specId() == 0 ? null : specIcon.apply(c.specId()));
    j.addProperty("render", render.apply(c.name()));
    j.addProperty("ilvl", c.itemLevel());
    j.addProperty("last_login", c.lastLoginMs());
    final Details d = c.details();
    if (d == null) return j;
    j.addProperty("gender", d.gender());
    j.addProperty("faction", d.faction());
    j.addProperty("hp", d.hp());
    j.addProperty("power", d.power());
    j.addProperty("power_type", d.powerType());
    j.addProperty("str", d.str());
    j.addProperty("agi", d.agi());
    j.addProperty("sta", d.sta());
    j.addProperty("int", d.intel());
    j.addProperty("armor", d.armor());
    j.addProperty("ap", d.ap());
    final JsonArray gear = new JsonArray();
    for (final Gear g : d.gear()) {
      final JsonObject gj = new JsonObject();
      gj.addProperty("icon", itemIcon.apply(g.itemId()));
      gj.addProperty("quality", g.quality());
      gj.addProperty("id", g.itemId());
      gj.addProperty("slot", g.slot());
      gj.addProperty("name", g.name());
      final JsonArray st = new JsonArray();
      g.stats().forEach(st::add);
      gj.add("stats", st);
      final JsonArray en = new JsonArray();
      g.enchants().forEach(en::add);
      gj.add("enchants", en);
      gear.add(gj);
    }
    j.add("gear", gear);
    final JsonArray profs = new JsonArray();
    for (final Prof p : d.profs()) {
      final JsonObject pj = new JsonObject();
      pj.addProperty("name", p.name());
      pj.addProperty("cur", p.cur());
      pj.addProperty("max", p.max());
      profs.add(pj);
    }
    j.add("profs", profs);
    final JsonArray sets = new JsonArray();
    for (final GearSet g : d.sets() == null ? List.<GearSet>of() : d.sets()) {
      final JsonObject sj = new JsonObject();
      sj.addProperty("name", g.name());
      sj.addProperty("have", g.have());
      sj.addProperty("total", g.total());
      final JsonArray act = new JsonArray();
      g.active().forEach(act::add);
      sj.add("active", act);
      sets.add(sj);
    }
    j.add("sets", sets);
    // Talents, pets, career, reputations, ... (WowForeverExtras) go in as they are.
    if (c.extra() != null) c.extra().entrySet().forEach(e -> j.add(e.getKey(), e.getValue().deepCopy()));
    return j;
  }

  /** Visible characters first, highest level first. */
  static List<Char> sorted(final List<Char> in) {
    final List<Char> list = new ArrayList<>(in);
    list.sort(Comparator.comparing((Char c) -> !c.visible())
        .thenComparing(Comparator.comparingInt(Char::level).reversed()));
    return list;
  }

  private static Char fetch(final String name, final int wellRested) {
    final String slug = WowForeverApi.slug(name);
    try {
      final Optional<JsonObject> profile = WowForeverApi.profile(slug);
      if (profile.isEmpty()) return Char.unseen(name);
      final JsonObject specs = WowForeverApi.specializations(slug).orElse(null);
      final JsonObject equipment = optional(() -> WowForeverApi.equipment(slug));
      final JsonObject stats = optional(() -> WowForeverApi.statistics(slug));
      final JsonObject profs = optional(() -> WowForeverApi.professions(slug));
      final Char c = parse(name, profile.get(), specs, equipment, stats, profs)
          .withExtra(withRestedBase(slug, WowForeverExtras.build(slug, profile.get(), specs, stats,
              profs), profile.get(), wellRested));
      LAST_GOOD.put(name, c);
      // A failed equipment or professions call would log a fake "change"; recordSafely skips it.
      WowForeverHistory.recordSafely(slug, c, equipment, profs, Instant.now());
      return c;
    } catch (final IOException e) {
      // A timeout is not a 404: show what we knew last time rather than a gray tile.
      logger.warn("WoW Forever lookup {} failed: {} - using last good data", slug, e.getMessage());
      return orLastGood(name, LAST_GOOD);
    }
  }

  /** Adds "rested_base" (tracked pool at the last logout, see WowRestedTracker) to the extras. */
  private static JsonObject withRestedBase(final String slug, final JsonObject x,
      final JsonObject profile, final int wellRested) {
    try {
      final long logout = profile.has("last_login_timestamp")
          ? profile.get("last_login_timestamp").getAsLong() : 0;
      final int level = profile.has("level") ? profile.get("level").getAsInt() : 0;
      final int cur = profile.has("experience") ? profile.get("experience").getAsInt() : 0;
      final long base = WowRestedTracker.poolAtLogout(slug, logout, level, cur, wellRested,
          WowRestedTracker.API);
      if (base > 0) x.addProperty("rested_base", base);
    } catch (final RuntimeException e) {
      logger.warn("WoW rested tracking {} failed: {}", slug, e.toString());
    }
    return x;
  }

  /** The cached panel for {@code name}, or the gray "not visible yet" tile if there is none. */
  static Char orLastGood(final String name, final Map<String, Char> lastGood) {
    final Char c = lastGood.get(name);
    return c != null ? c : Char.unseen(name);
  }

  /** A failed scheduled render leaves an already-pinned image alone; /wow still posts. */
  static boolean keepLastImage(final boolean fresh, final boolean postedImage,
      final String messageId) {
    return !fresh && postedImage && messageId != null;
  }

  /** One soon retry after a failed render, at most MAX_RETRIES in a row. */
  private static void scheduleRetry() {
    final ScheduledExecutorService s = scheduler;
    if (s == null || retries >= MAX_RETRIES) return;
    retries++;
    s.schedule(() -> logger.info("WoW Forever roster retry: {}", safeRun(false)),
        RETRY_SECONDS, TimeUnit.SECONDS);
  }

  private interface Call {
    Optional<JsonObject> get() throws IOException;
  }

  /** A sub-endpoint that failed only costs that part of the panel, not the whole character. */
  private static JsonObject optional(final Call call) {
    try {
      return call.get().orElse(null);
    } catch (final IOException e) {
      logger.info("WoW Forever sub-lookup failed: {}", e.getMessage());
      return null;
    }
  }

  static Char parse(final String fallbackName, final JsonObject p, final JsonObject specs) {
    return parse(fallbackName, p, specs, null, null, null);
  }

  /** Builds a Char from the profile plus the optional specializations/equipment/stats/professions. */
  static Char parse(final String fallbackName, final JsonObject p, final JsonObject specs,
      final JsonObject equipment, final JsonObject stats, final JsonObject profs) {
    final String first = str(p, "name");
    final String surname = str(p, "surname");
    final String name = first == null ? fallbackName
        : surname == null || surname.isBlank() ? first : first + " " + surname;
    final int[] specId = {0};
    final String spec = activeSpec(specs, specId);
    return new Char(name, true, num(p, "level"), nested(p, "character_class"), nested(p, "race"),
        spec, specId[0], num(p, "equipped_item_level"),
        p.has("last_login_timestamp") ? p.get("last_login_timestamp").getAsLong() : 0,
        details(p, equipment, stats, profs), null);
  }

  static Details details(final JsonObject p, final JsonObject equipment, final JsonObject st,
      final JsonObject profs) {
    final List<Gear> gear = new ArrayList<>();
    final Map<String, GearSet> sets = new java.util.LinkedHashMap<>();
    if (equipment != null && equipment.has("equipped_items")) {
      for (final JsonElement e : equipment.getAsJsonArray("equipped_items")) {
        final JsonObject i = e.getAsJsonObject();
        if (!i.has("item")) continue;
        gear.add(new Gear(num(i.getAsJsonObject("item"), "id"),
            i.has("quality") ? str(i.getAsJsonObject("quality"), "type") : null,
            nested(i, "slot"), str(i, "name"),
            displays(i, "stats", true), displays(i, "enchantments", false)));
        if (i.has("set") && i.get("set").isJsonObject()) {
          final GearSet g = gearSet(i.getAsJsonObject("set"));
          if (g != null) sets.putIfAbsent(g.name(), g);
        }
      }
    }
    final List<Prof> plist = new ArrayList<>();
    if (profs != null) {
      for (final String k : new String[] {"primaries", "secondaries"}) {
        if (!profs.has(k)) continue;
        for (final JsonElement e : profs.getAsJsonArray(k)) {
          final JsonObject o = e.getAsJsonObject();
          if (!o.has("tiers") || o.getAsJsonArray("tiers").isEmpty()) continue;
          final JsonObject t = o.getAsJsonArray("tiers").get(0).getAsJsonObject();
          plist.add(new Prof(nested(o, "profession"), num(t, "skill_points"),
              num(t, "max_skill_points")));
        }
      }
    }
    final JsonObject s = st == null ? new JsonObject() : st;
    return new Details(nested(p, "gender"), nested(p, "faction"), num(s, "health"),
        num(s, "power"), nested(s, "power_type"), effective(s, "strength"),
        effective(s, "agility"), effective(s, "stamina"), effective(s, "intellect"),
        effective(s, "armor"), num(s, "attack_power"), gear, plist, new ArrayList<>(sets.values()));
  }

  /** Reads one equipped item's "set" block: pieces worn (is_equipped) and the bonuses that are on. */
  static GearSet gearSet(final JsonObject set) {
    final String name = nested(set, "item_set");
    if (name == null || !set.has("items")) return null;
    final JsonArray items = set.getAsJsonArray("items");
    int have = 0;
    for (final JsonElement e : items) {
      final JsonObject o = e.getAsJsonObject();
      if (o.has("is_equipped") && o.get("is_equipped").getAsBoolean()) have++;
    }
    final List<String> active = new ArrayList<>();
    if (set.has("effects")) {
      for (final JsonElement e : set.getAsJsonArray("effects")) {
        final JsonObject o = e.getAsJsonObject();
        final boolean on = o.has("is_active") ? o.get("is_active").getAsBoolean()
            : num(o, "required_count") <= have;
        final String text = str(o, "display_string");
        if (on && text != null) active.add(text.replaceFirst("^\\(\\d+\\) Set: ", ""));
      }
    }
    return new GearSet(name, have, items.size(), active);
  }

  private static int effective(final JsonObject o, final String k) {
    return o.has(k) && o.get(k).isJsonObject() ? num(o.getAsJsonObject(k), "effective") : 0;
  }

  /**
   * The active talent tree with the most spent points, or null when nothing is spent (low levels).
   * {@code idOut[0]} gets its specialization id.
   */
  static String activeSpec(final JsonObject specs, final int[] idOut) {
    if (specs == null || !specs.has("specialization_groups")) return null;
    String best = null;
    int bestPoints = 0;
    for (final JsonElement g : specs.getAsJsonArray("specialization_groups")) {
      final JsonObject group = g.getAsJsonObject();
      if (group.has("is_active") && !group.get("is_active").getAsBoolean()) continue;
      if (!group.has("specializations")) continue;
      for (final JsonElement s : group.getAsJsonArray("specializations")) {
        final JsonObject o = s.getAsJsonObject();
        final int pts = num(o, "spent_points");
        if (pts > bestPoints && o.has("specialization")) {
          bestPoints = pts;
          best = o.getAsJsonObject("specialization").get("name").getAsString();
          idOut[0] = o.getAsJsonObject("specialization").get("id").getAsInt();
        }
      }
    }
    return best;
  }

  /** "Feral Combat" -> "Feral", "Beast Mastery" stays. Short name used in the text line. */
  static String shortSpec(final String spec) {
    return spec == null ? null : spec.replaceFirst("(?i)\\s+combat$", "");
  }

  static String emojiName(final String s) {
    return "wow_" + s.toLowerCase().replaceAll("[^a-z0-9]", "");
  }

  static String specEmojiName(final String spec) {
    return emojiName(shortSpec(spec));
  }

  // Discord ansi code blocks only have 8 colours, so these approximate the class colours.
  // Colour shows on desktop/web; mobile renders the text plain.
  static String ansiColor(final String cls) {
    if (cls == null) return "0;37";
    return switch (cls.toLowerCase()) {
      case "warrior" -> "0;33";
      case "rogue" -> "1;33";
      case "paladin" -> "0;35";
      case "warlock" -> "1;35";
      case "hunter" -> "0;32";
      case "druid" -> "0;31";
      case "mage" -> "0;36";
      case "shaman" -> "0;34";
      case "priest" -> "1;37";
      default -> "0;37";
    };
  }

  /** The coloured "Lv 10 Feral Druid" line plus grey item level, as an ansi code block. */
  static String classBlock(final Char c) {
    final String spec = shortSpec(c.spec());
    final String text = "Lv " + c.level() + " " + (spec == null ? "" : spec + " ")
        + (c.cls() == null ? "?" : c.cls());
    return "```ansi\n\u001b[" + ansiColor(c.cls()) + "m" + text + "\u001b[0m"
        + "\u001b[0;30m · ilvl " + c.itemLevel() + "\u001b[0m\n```";
  }

  static MessageEmbed buildEmbed(final List<Owner> owners, final Map<String, List<Char>> chars,
      final Map<String, String> emojis, final Instant now) {
    final EmbedBuilder eb = new EmbedBuilder()
        .setTitle("WoW Forever Roster")
        .setColor(new Color(0xC79C6E))
        .setDescription("Grouped by owner. Updates hourly, `/wow` moves it down · last <t:"
            + now.getEpochSecond() + ":R>");
    for (final Owner o : owners) {
      final List<Char> list = sorted(chars.getOrDefault(o.owner(), List.of())).stream()
          .filter(c -> !stale(c, now)).toList();
      if (list.isEmpty() && !chars.getOrDefault(o.owner(), List.of()).isEmpty()) continue;
      final StringBuilder sb = new StringBuilder();
      for (final Char c : list) {
        if (!c.visible()) {
          sb.append("❔ **").append(c.name()).append("** · not visible yet\n");
          continue;
        }
        final String icon = c.spec() != null && emojis.containsKey(specEmojiName(c.spec()))
            ? emojis.get(specEmojiName(c.spec()))
            : emojis.getOrDefault(c.cls() == null ? "" : emojiName(c.cls()), "❔");
        final String race = emojis.getOrDefault(c.race() == null ? "" : emojiName(c.race()), "❔");
        sb.append(icon).append(race).append(" **").append(c.name()).append("**");
        if (c.lastLoginMs() > 0) sb.append(" · seen <t:").append(c.lastLoginMs() / 1000).append(":R>");
        sb.append('\n').append(classBlock(c)).append('\n');
      }
      String value = sb.toString().strip();
      if (value.isEmpty()) value = "no characters";
      if (value.length() > 1024) value = value.substring(0, 1020) + "...";
      eb.addField(o.owner(), value, false);
    }
    return eb.build();
  }

  /** name -> mention for the bot's app emojis; uploads a missing spec icon on the way. */
  private static Map<String, String> emojis(final JDA jda, final Map<String, List<Char>> chars) {
    final Map<String, String> out = new HashMap<>();
    try {
      jda.retrieveApplicationEmojis().complete()
          .forEach(e -> out.put(e.getName().toLowerCase(), e.getAsMention()));
    } catch (final RuntimeException e) {
      logger.warn("WoW Forever: listing app emojis failed: {}", e.toString());
      return out;
    }
    for (final List<Char> list : chars.values()) {
      for (final Char c : list) {
        if (c.spec() == null || c.specId() == 0) continue;
        final String name = specEmojiName(c.spec());
        if (out.containsKey(name)) continue;
        try {
          final Optional<String> url = WowForeverApi.specIconUrl(c.specId());
          if (url.isEmpty()) continue;
          final var emoji = jda.createApplicationEmoji(name,
              Icon.from(WowForeverApi.download(url.get()))).complete();
          out.put(name, emoji.getAsMention());
          logger.info("WoW Forever: uploaded spec emoji {}", name);
        } catch (final IOException | RuntimeException e) {
          logger.warn("WoW Forever: spec emoji {} upload failed: {}", name, e.toString());
        }
      }
    }
    return out;
  }

  static List<Owner> parseRoster(final String json) {
    final List<Owner> out = new ArrayList<>();
    final JsonObject root = JsonParser.parseString(json).getAsJsonObject();
    for (final JsonElement e : root.getAsJsonArray("owners")) {
      final JsonObject o = e.getAsJsonObject();
      final List<String> names = new ArrayList<>();
      o.getAsJsonArray("characters").forEach(n -> names.add(n.getAsString()));
      final int wr = o.has("well_rested") ? o.get("well_rested").getAsInt() : 0;
      out.add(new Owner(o.get("owner").getAsString(), names, wr));
    }
    return out;
  }

  private static List<Owner> loadRoster() {
    try {
      return parseRoster(Files.readString(ROSTER_FILE, StandardCharsets.UTF_8));
    } catch (final IOException | RuntimeException e) {
      logger.warn("WoW Forever roster file unreadable: {}", e.toString());
      return List.of();
    }
  }

  private static GuildMessageChannel findChannel(final JDA jda) {
    if (jda == null) return null;
    final GuildMessageChannel byId = jda.getChannelById(GuildMessageChannel.class, CHANNEL_ID);
    if (byId != null) return byId;
    return jda.getTextChannels().stream()
        .filter(c -> c.getName().toLowerCase().contains(CHANNEL_NAME))
        .findFirst().orElse(null);
  }

  private static void loadState() {
    try {
      if (!Files.exists(STATE_FILE)) return;
      final JsonObject j = JsonParser.parseString(Files.readString(STATE_FILE)).getAsJsonObject();
      messageId = str(j, "messageId");
      channelId = str(j, "channelId");
      postedImage = j.has("image") && j.get("image").getAsBoolean();
      previewMessageId = str(j, "previewMessageId");
      lastMoveState = str(j, "moveState");
      // The live post was created by the last move, so its id gives the time of that move; a
      // restart no longer restarts the hour.
      if (messageId != null) lastRepostMs = postedAtMs(messageId);
    } catch (final IOException | RuntimeException e) {
      logger.warn("WoW Forever state unreadable: {}", e.toString());
    }
  }

  private static void saveState() {
    try {
      final JsonObject j = new JsonObject();
      j.addProperty("messageId", messageId);
      j.addProperty("channelId", channelId);
      j.addProperty("image", postedImage);
      j.addProperty("previewMessageId", previewMessageId);
      j.addProperty("moveState", lastMoveState);
      Files.createDirectories(STATE_FILE.getParent());
      Files.writeString(STATE_FILE, GSON.toJson(j));
    } catch (final IOException e) {
      logger.warn("WoW Forever state save failed: {}", e.toString());
    }
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : null;
  }

  private static int num(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsInt() : 0;
  }

  private static String nested(final JsonObject o, final String k) {
    return o.has(k) && o.get(k).isJsonObject() ? str(o.getAsJsonObject(k), "name") : null;
  }
}
