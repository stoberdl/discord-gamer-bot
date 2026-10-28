package com.projects.rivals;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.buttons.ButtonStyle;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The single crew-wide session message: one live summary embed, one paged
 * scoreboard embed, and a Google-style pager where each match is its own
 * button.
 *
 * <h2>Why one message</h2>
 * A squad night used to cost one session embed PER TRACKED PLAYER plus one
 * message per match - ten messages for a seven-game night. Sessions are crew
 * wide here, and only ONE scoreboard renders at a time, so the message count is
 * flat at one no matter how long you play. Editing a message never re-notifies,
 * so that is also one ping.
 *
 * <h2>The pager</h2>
 * Buttons carry the result emoji (win/loss) with the match number as the label,
 * so you can see how a game went before clicking it. The current page is a
 * DISABLED button, which Discord dims - the "you are here" state, exactly like
 * the current page in a search-result pager. There are deliberately no
 * first/prev/next/last controls: every match is one tap away, so they would be
 * pure clutter.
 *
 * <p>Discord allows 5 buttons per row and 5 rows. Four rows are given to
 * matches ({@link #MAX_BUTTONS}); past that the last row becomes a window
 * shifter, and it only appears once it is actually needed.
 *
 * <h2>State</h2>
 * Everything is persisted. Buttons live on the message forever, so a click must
 * still work after a restart - which means the session index and the scoreboard
 * payloads both have to survive one. Scoreboards are cached on disk per
 * match_uid because re-scraping on click would take ~20s and Discord kills an
 * un-acked interaction after 3.
 */
public final class RivalsSessionPager {
  private static final Logger logger = LoggerFactory.getLogger(RivalsSessionPager.class);

  /** Button id prefix; {@code ButtonListener} routes on this. */
  public static final String PAGE_PREFIX = "rvpage_";

  /**
   * Discord caps a message at 5 action rows of 5 components = 25 total, and the
   * list button eats one slot. So: up to {@link #WINDOW_THRESHOLD} matches fit
   * without windowing (1 + 24 = 25 = exactly 5 rows); past that we show
   * {@link #MAX_BUTTONS} matches (1 + 19 = 20 = 4 rows) and give row 5 to the
   * window shifter. Getting this wrong builds a 6-row message that Discord
   * rejects outright.
   */
  static final int MAX_BUTTONS = 19;
  static final int WINDOW_THRESHOLD = 24;
  private static final int PER_ROW = 5;

  private static final Path STATE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/rivals_session.json");
  private static final Path CACHE_DIR =
      Paths.get(AppPaths.PROJECT_DIR, "logs/rivals_scoreboards");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  /** Cached boards older than this are pruned. */
  private static final long CACHE_TTL_DAYS = 7;

  private RivalsSessionPager() {}

  // ── session state (crew-wide, persisted) ────────────────────────────────

  /** Stable across restarts so button ids stay valid. */
  private static String sessionId;
  private static String messageId;
  private static String channelId;
  private static boolean open;
  private static long lastMatchMs;
  private static int page;
  /** Window start when a session runs past {@link #MAX_BUTTONS}. */
  private static int windowStart;
  /** Ordered oldest-first: the match_uids in this session. */
  private static final List<String> matchUids = new ArrayList<>();
  /**
   * match_uid -&gt; one summary row per TRACKED player in that match, so we never
   * re-scrape it.
   *
   * <p>A list, not a single row, because the crew queue together: when two
   * tracked players share a game both cycles find it, and both belong on the
   * same line. This used to be one row per match and {@link #addMatch} dropped
   * every later arrival, so a duo game rendered as whichever player's cycle
   * happened to run first - the list looked like a random mix of solo games.
   */
  private static final Map<String, List<JsonObject>> summaries = new LinkedHashMap<>();

  public static synchronized boolean isOpen() {
    return open;
  }

  public static synchronized String messageId() {
    return messageId;
  }

  public static synchronized int size() {
    return matchUids.size();
  }

  /** Starts a new crew session, discarding any previous one. */
  public static synchronized void openSession(final String channel) {
    sessionId = Long.toString(System.currentTimeMillis(), 36);
    channelId = channel;
    messageId = null;
    open = true;
    page = 0;
    windowStart = 0;
    matchUids.clear();
    summaries.clear();
    lastMatchMs = System.currentTimeMillis();
    save();
  }

  /** Closes the session. The message stays paginable; nothing new is appended. */
  public static synchronized void closeSession() {
    open = false;
    save();
  }

  public static synchronized long lastMatchMs() {
    return lastMatchMs;
  }

  public static synchronized void setMessageId(final String id) {
    messageId = id;
    save();
  }

  public static synchronized String channelId() {
    return channelId;
  }

  /**
   * Appends a match. {@code summary} is the tracker's match row (used for the
   * live embed) and {@code board} the full scoreboard payload, which is cached
   * to disk. Auto-jumps to the new match - this is a live view.
   *
   * <p>Calling this again with the same {@code match_uid} and a different
   * {@code _player} MERGES that player into the existing match rather than
   * being ignored: that is the crew sharing a game, and both players belong on
   * one line. A repeat from the same player is still a no-op, and a merge does
   * not re-jump the pager - no new match landed.
   */
  public static synchronized void addMatch(final JsonObject summary, final JsonObject board) {
    final String uid = str(summary, "match_uid");
    if (uid.isEmpty()) {
      return;
    }
    final List<JsonObject> crew = summaries.get(uid);
    if (crew != null) {
      final String who = str(summary, "_player");
      final boolean known = crew.stream().anyMatch(r -> str(r, "_player").equals(who));
      if (!known) {
        crew.add(summary);
        if (board != null) {
          cacheBoard(uid, board); // a later arrival may carry a board the first lacked
        }
        lastMatchMs = System.currentTimeMillis();
        save();
      }
      return;
    }
    matchUids.add(uid);
    summaries.put(uid, new ArrayList<>(List.of(summary)));
    if (board != null) {
      cacheBoard(uid, board);
    }
    lastMatchMs = System.currentTimeMillis();
    // Page 0 is the full match list; matches are pages 1..N. Auto-jump to the
    // one that just landed - this is a live view.
    page = matchUids.size();
    final int idx = page - 1;
    if (idx >= windowStart + MAX_BUTTONS - 1) {
      windowStart = Math.max(0, idx - MAX_BUTTONS + 2);
    }
    save();
  }

  /** Selects a page by index; returns false when the id is stale or invalid. */
  public static synchronized boolean selectPage(final String id, final int index) {
    // index 0 = the match list, 1..N = individual scoreboards
    if (sessionId == null || !sessionId.equals(id) || index < 0
        || index > matchUids.size()) {
      return false;
    }
    page = index;
    save();
    return true;
  }

  /** Shifts the button window when a session runs past {@link #MAX_BUTTONS}. */
  public static synchronized boolean shiftWindow(final String id, final int delta) {
    if (sessionId == null || !sessionId.equals(id)) {
      return false;
    }
    final int max = Math.max(0, matchUids.size() - MAX_BUTTONS);
    windowStart = Math.max(0, Math.min(max, windowStart + delta));
    save();
    return true;
  }

  // ── rendering ───────────────────────────────────────────────────────────

  /** The whole message: live embed + current scoreboard + pager buttons. */
  public static synchronized MessageEditData render(final Set<String> trackedUids) {
    // Flattened, but still grouped: every crew member's row for a match sits
    // together, so buildGroupedList renders one line per match with all of them.
    final List<JsonObject> rows = new ArrayList<>();
    for (final String uid : matchUids) {
      final List<JsonObject> crew = summaries.get(uid);
      if (crew != null) {
        rows.addAll(crew);
      }
    }

    // Page 0 is the full match list; 1..N are the individual scoreboards. One
    // embed at a time, so the 6000-char ceiling never binds however long you play.
    final List<MessageEmbed> embeds = new ArrayList<>();
    JsonObject board = null;
    if (page > 0 && page <= matchUids.size()) {
      board = loadBoard(matchUids.get(page - 1));
    }
    if (board != null) {
      final Map<String, String> odds = new LinkedHashMap<>();
      if (board.has("_odds") && board.get("_odds").isJsonObject()) {
        board.getAsJsonObject("_odds").entrySet()
            .forEach(e -> odds.put(e.getKey(), e.getValue().getAsString()));
      }
      embeds.add(RivalsScoreboard.build(board, trackedUids, odds,
          "Match " + page + " of " + matchUids.size()));
    } else {
      // page 0, or a board we could not load - fall back to the list
      embeds.add(RivalsMatchTracker.sessionEmbed(rows, open));
    }
    return MessageEditData.fromCreateData(
        new net.dv8tion.jda.api.utils.messages.MessageCreateBuilder()
            .setEmbeds(embeds)
            .setComponents(buttons())
            .build());
  }

  /**
   * One button per match: result emoji + match number, coloured to match, with
   * the current page disabled so Discord dims it. Package-private for tests.
   */
  static synchronized List<ActionRow> buttons() {
    if (matchUids.isEmpty()) {
      return List.of();
    }
    final boolean windowed = matchUids.size() > WINDOW_THRESHOLD;
    final int start = windowed ? windowStart : 0;
    final int end = Math.min(matchUids.size(),
        start + (windowed ? MAX_BUTTONS : WINDOW_THRESHOLD));

    final List<Button> flat = new ArrayList<>();
    // Page 0: the whole session at a glance.
    flat.add(Button.of(ButtonStyle.PRIMARY, PAGE_PREFIX + sessionId + "_0",
            page == 0 ? "[All " + matchUids.size() + "]" : "All " + matchUids.size(),
            net.dv8tion.jda.api.entities.emoji.Emoji.fromUnicode("📋"))
        .withDisabled(page == 0));
    for (int i = start; i < end; i++) {
      // Any crew row carries the result; they agree unless the crew were on
      // opposite sides, in which case the first one to arrive names the button.
      final List<JsonObject> crew = summaries.get(matchUids.get(i));
      final JsonObject s = crew == null || crew.isEmpty() ? null : crew.get(0);
      final boolean win = s != null && "W".equals(str(s, "result"));
      // Literal W / L letter tiles (regional indicators), not colour boxes.
      // Button labels do NOT render markdown, so the current match cannot be
      // bolded - it is marked with brackets plus Discord's own dimming of a
      // disabled button, which together read as "you are here".
      final int n = i + 1; // match n == page n
      final Button b = Button.of(
              win ? ButtonStyle.SUCCESS : ButtonStyle.DANGER,
              PAGE_PREFIX + sessionId + "_" + n,
              n == page ? "[" + n + "]" : Integer.toString(n),
              net.dv8tion.jda.api.entities.emoji.Emoji.fromUnicode(win ? "🇼" : "🇱"))
          .withDisabled(n == page);
      flat.add(b);
    }

    final List<ActionRow> rows = new ArrayList<>();
    for (int i = 0; i < flat.size(); i += PER_ROW) {
      rows.add(ActionRow.of(flat.subList(i, Math.min(flat.size(), i + PER_ROW))));
    }
    if (windowed) {
      rows.add(ActionRow.of(
          Button.secondary(PAGE_PREFIX + sessionId + "_win-", "◀ older")
              .withDisabled(start == 0),
          Button.secondary(PAGE_PREFIX + sessionId + "_win+", "newer ▶")
              .withDisabled(end >= matchUids.size())));
    }
    return rows;
  }

  /** Parses {@code rvpage_<session>_<index|win+|win->}. Package-private for tests. */
  public static String[] parseId(final String componentId) {
    if (componentId == null || !componentId.startsWith(PAGE_PREFIX)) {
      return null;
    }
    final String body = componentId.substring(PAGE_PREFIX.length());
    final int split = body.lastIndexOf('_');
    if (split <= 0 || split == body.length() - 1) {
      return null;
    }
    return new String[] {body.substring(0, split), body.substring(split + 1)};
  }

  // ── scoreboard disk cache ───────────────────────────────────────────────

  /** Cached board for a match, or null. Package-private for tests. */
  public static JsonObject loadBoard(final String matchUid) {
    try {
      final Path f = CACHE_DIR.resolve(safe(matchUid) + ".json");
      if (!Files.exists(f)) {
        return null;
      }
      return JsonParser.parseString(Files.readString(f)).getAsJsonObject();
    } catch (final IOException | RuntimeException e) {
      logger.warn("Rivals pager: could not read cached board {}: {}", matchUid, e.getMessage());
      return null;
    }
  }

  static void cacheBoard(final String matchUid, final JsonObject board) {
    try {
      Files.createDirectories(CACHE_DIR);
      Files.writeString(CACHE_DIR.resolve(safe(matchUid) + ".json"),
          board.toString(), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.warn("Rivals pager: could not cache board {}: {}", matchUid, e.getMessage());
    }
  }

  /** Drops cached boards older than {@link #CACHE_TTL_DAYS}. */
  public static void pruneCache() {
    try {
      if (!Files.exists(CACHE_DIR)) {
        return;
      }
      final long cutoff = System.currentTimeMillis() - CACHE_TTL_DAYS * 86_400_000L;
      try (var s = Files.list(CACHE_DIR)) {
        s.filter(p -> {
          try {
            return Files.getLastModifiedTime(p).toMillis() < cutoff;
          } catch (final IOException e) {
            logger.debug("Rivals pager: could not stat cache file {}: {}", p, e.toString());
            return false;
          }
        }).forEach(p -> {
          try {
            Files.delete(p);
          } catch (final IOException e) {
            logger.warn("Rivals pager: could not delete stale cache file {}: {}", p, e.toString());
          }
        });
      }
    } catch (final IOException e) {
      logger.warn("Rivals pager: cache prune failed: {}", e.getMessage());
    }
  }

  private static String safe(final String uid) {
    return uid.replaceAll("[^A-Za-z0-9_-]", "_");
  }

  // ── persistence ─────────────────────────────────────────────────────────

  public static synchronized void load() {
    try {
      if (!Files.exists(STATE_FILE)) {
        return;
      }
      final JsonObject o = JsonParser.parseString(
          Files.readString(STATE_FILE)).getAsJsonObject();
      sessionId = has(o, "sessionId") ? o.get("sessionId").getAsString() : null;
      messageId = has(o, "messageId") ? o.get("messageId").getAsString() : null;
      channelId = has(o, "channelId") ? o.get("channelId").getAsString() : null;
      open = has(o, "open") && o.get("open").getAsBoolean();
      page = has(o, "page") ? o.get("page").getAsInt() : 0;
      windowStart = has(o, "windowStart") ? o.get("windowStart").getAsInt() : 0;
      lastMatchMs = has(o, "lastMatchMs") ? o.get("lastMatchMs").getAsLong() : 0;
      matchUids.clear();
      summaries.clear();
      if (o.has("matches")) {
        // Regroup the flat array; sessions saved before crew-grouping simply
        // come back as one row per match, which is still correct.
        for (final var el : o.getAsJsonArray("matches")) {
          final JsonObject m = el.getAsJsonObject();
          final String uid = str(m, "match_uid");
          if (uid.isEmpty()) {
            continue;
          }
          if (!summaries.containsKey(uid)) {
            matchUids.add(uid);
            summaries.put(uid, new ArrayList<>());
          }
          summaries.get(uid).add(m);
        }
      }
      logger.info("Rivals pager: loaded session {} ({} match(es), open={})",
          sessionId, matchUids.size(), open);
    } catch (final IOException | RuntimeException e) {
      logger.warn("Rivals pager: could not load session state", e);
    }
  }

  /** Tests drive this class directly; they must never write the live session file. */
  private static boolean testMode;

  private static synchronized void save() {
    if (testMode) {
      return;
    }
    try {
      Files.createDirectories(STATE_FILE.getParent());
      final JsonObject o = new JsonObject();
      o.addProperty("sessionId", sessionId);
      o.addProperty("messageId", messageId);
      o.addProperty("channelId", channelId);
      o.addProperty("open", open);
      o.addProperty("page", page);
      o.addProperty("windowStart", windowStart);
      o.addProperty("lastMatchMs", lastMatchMs);
      // Flat array of rows; each carries its own match_uid, so load() regroups.
      final JsonArray arr = new JsonArray();
      for (final String uid : matchUids) {
        final List<JsonObject> crew = summaries.get(uid);
        if (crew != null) {
          crew.forEach(arr::add);
        }
      }
      o.add("matches", arr);
      Files.writeString(STATE_FILE, GSON.toJson(o), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Rivals pager: failed to save session state", e);
    }
  }

  private static boolean has(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull();
  }

  private static String str(final JsonObject o, final String k) {
    return has(o, k) ? o.get(k).getAsString() : "";
  }

  /** Test hook: wipe in-memory session state. */
  static synchronized void resetForTest() {
    testMode = true;
    sessionId = null;
    messageId = null;
    channelId = null;
    open = false;
    page = 0;
    windowStart = 0;
    lastMatchMs = 0;
    matchUids.clear();
    summaries.clear();
  }

  /** Test hook: every crew row, flattened in render order. */
  static synchronized List<JsonObject> rowsForTest() {
    final List<JsonObject> out = new ArrayList<>();
    for (final String uid : matchUids) {
      final List<JsonObject> crew = summaries.get(uid);
      if (crew != null) {
        out.addAll(crew);
      }
    }
    return out;
  }

  /** Test hook: the page the live view is currently parked on. */
  static synchronized int currentPageForTest() {
    return page;
  }

  /** Test hook: build a session without touching disk. */
  static synchronized void seedForTest(final String id, final List<JsonObject> rows,
      final int current) {
    resetForTest();
    testMode = true;
    sessionId = id;
    open = true;
    for (final JsonObject r : rows) {
      final String uid = str(r, "match_uid");
      if (!summaries.containsKey(uid)) {
        matchUids.add(uid);
        summaries.put(uid, new ArrayList<>());
      }
      summaries.get(uid).add(r);
    }
    page = current;
  }
}
