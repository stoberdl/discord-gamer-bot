package com.projects.letterboxd;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;


public final class LetterboxdTracker {
  private static final Logger logger = LoggerFactory.getLogger(LetterboxdTracker.class);

  private static final String LETTERBOXD_NS = "https://letterboxd.com";
  private static final long POLL_MINUTES = 20;
  private static final long INITIAL_DELAY_SEC = 30;
  private static final int MAX_ANNOUNCE_PER_POLL = 5;
  private static final String DEFAULT_CHANNEL_ID = "1514781278208000036";  private static final String DEFAULT_USERNAME = "member4";

  private static final Pattern GRIDITEM_PATTERN =
      Pattern.compile("<li class=\"griditem\">(.*?)</li>", Pattern.DOTALL);
  private static final Pattern ITEM_NAME_PATTERN =
      Pattern.compile("data-item-name=\"([^\"]+)\"");
  private static final Pattern ITEM_SLUG_PATTERN =
      Pattern.compile("data-item-slug=\"([^\"]+)\"");
  private static final Pattern ITEM_LINK_PATTERN =
      Pattern.compile("data-item-link=\"([^\"]+)\"");
  private static final Pattern RATED_PATTERN =
      Pattern.compile("rated-(\\d+)");

  private static final Path STATE_FILE =
      Paths.get(AppPaths.PROJECT_DIR, "logs/letterboxd_state.json");

  private static final OkHttpClient HTTP = new OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(10, TimeUnit.SECONDS)
      .build();

  private static final ScheduledExecutorService SCHED =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "letterboxd-tracker");
        t.setDaemon(true);
        return t;
      });

  private static JDA jda;

  private LetterboxdTracker() {}

  /** Called once on bot startup. */
  public static void start(final JDA jdaInstance) {
    jda = jdaInstance;
    final String username = getUsername();
    logger.info("Letterboxd tracker starting for user '{}', polling every {} min",
        username, POLL_MINUTES);
    SCHED.scheduleAtFixedRate(
        LetterboxdTracker::poll, INITIAL_DELAY_SEC, POLL_MINUTES * 60, TimeUnit.SECONDS);
    SCHED.schedule(LetterboxdTracker::validateFeedOnStartup, 5, TimeUnit.SECONDS);
  }

  
  private static void validateFeedOnStartup() {
    try {
      final String username = getUsername();
      final String feedUrl = "https://letterboxd.com/" + username + "/rss/";
      final Request req = new Request.Builder()
          .url(feedUrl).header("User-Agent", "Mozilla/5.0 (GamerBot Letterboxd Tracker)").build();
      try (Response resp = HTTP.newCall(req).execute()) {
        if (!resp.isSuccessful()) {
          logger.warn("Letterboxd startup check: RSS feed returned HTTP {}", resp.code());
        } else {
          final List<RatedFilm> rssFilms = parseRatedFilms(resp.body().string());
          if (!rssFilms.isEmpty()) {
            logger.info("Letterboxd startup check: RSS feed OK, {} rated items found", rssFilms.size());
            return;
          }
          logger.warn("Letterboxd startup check: RSS feed is empty (diary likely private)");
        }
      }
      final List<RatedFilm> htmlFilms = scrapeFilmsPage(username);
      if (!htmlFilms.isEmpty()) {
        logger.info("Letterboxd startup check: HTML fallback OK, {} rated films on /films/ page",
            htmlFilms.size());
      } else {
        logger.warn("[text kept private]");
      }
    } catch (final Exception e) {
      logger.error("Letterboxd startup validation failed", e);
    }
  }

  // ── polling ─────────────────────────────────────────────────────────────

  private static void poll() {
    try {
      final String username = getUsername();
      final String feedUrl = "https://letterboxd.com/" + username + "/rss/";

      final Request request = new Request.Builder()
          .url(feedUrl)
          .header("User-Agent", "Mozilla/5.0 (GamerBot Letterboxd Tracker)")
          .build();

      List<RatedFilm> films = List.of();
      try (Response response = HTTP.newCall(request).execute()) {
        if (!response.isSuccessful()) {
          logger.warn("Letterboxd RSS fetch failed: HTTP {}", response.code());
        } else {
          films = parseRatedFilms(response.body().string());
        }
      }

      String source = "RSS";
      if (films.isEmpty()) {
        films = scrapeFilmsPage(username);
        source = "HTML";
        if (films.isEmpty()) {
          logger.info("Letterboxd: no rated items from RSS or HTML fallback");
          return;
        }
      }

      final String lastSeenGuid = loadLastSeenGuid();
      final List<RatedFilm> newFilms = findNewFilms(films, lastSeenGuid);

      if (newFilms.isEmpty()) {
        if (lastSeenGuid == null) {
          saveLastSeenGuid(films.get(0).guid);
          logger.info("Letterboxd: first run via {}, saved baseline state ({})",
              source, films.get(0).guid);
        } else {
          logger.info("Letterboxd: no new ratings since last check (via {})", source);
        }
        return;
      }

      final List<RatedFilm> toAnnounce = newFilms.size() > MAX_ANNOUNCE_PER_POLL
          ? newFilms.subList(newFilms.size() - MAX_ANNOUNCE_PER_POLL, newFilms.size())
          : newFilms;

      if (newFilms.size() > MAX_ANNOUNCE_PER_POLL) {
        logger.warn("Letterboxd: {} new ratings found, capping to newest {}",
            newFilms.size(), MAX_ANNOUNCE_PER_POLL);
      }

      for (final RatedFilm film : toAnnounce) {
        postRating(film);
      }

      saveLastSeenGuid(films.get(0).guid);
      logger.info("Letterboxd: announced {} new rating(s) via {}", toAnnounce.size(), source);

    } catch (final Exception e) {
      logger.error("Letterboxd poll failed", e);
    }
  }


  
  private record RatedFilm(
      String guid, String title, String year, String rating,
      String watchedDate, String link) {}

  
  static List<RatedFilm> parseRatedFilms(final String xml) {
    try {
      final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(true);
      final DocumentBuilder builder = factory.newDocumentBuilder();
      final Document doc = builder.parse(
          new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

      final NodeList items = doc.getElementsByTagName("item");
      final List<RatedFilm> result = new ArrayList<>();

      for (int i = 0; i < items.getLength(); i++) {
        final Element item = (Element) items.item(i);

        final String memberRating = getTagText(item, LETTERBOXD_NS, "memberRating");
        if (memberRating == null || memberRating.isBlank()) {
          continue;        }

        result.add(new RatedFilm(
            getTagText(item, null, "guid"),
            getTagText(item, LETTERBOXD_NS, "filmTitle"),
            getTagText(item, LETTERBOXD_NS, "filmYear"),
            memberRating,
            getTagText(item, LETTERBOXD_NS, "watchedDate"),
            getTagText(item, null, "link")));
      }
      return result;
    } catch (final Exception e) {
      logger.error("Failed to parse Letterboxd RSS XML", e);
      return List.of();
    }
  }

  
  private static String getTagText(final Element parent, final String ns, final String localName) {
    final NodeList nodes = (ns != null)
        ? parent.getElementsByTagNameNS(ns, localName)
        : parent.getElementsByTagName(localName);
    if (nodes.getLength() == 0) {
      return null;
    }
    return nodes.item(0).getTextContent();
  }


  
  static List<RatedFilm> scrapeFilmsPage(final String username) {
    try {
      final String url = "https://letterboxd.com/" + username + "/films/";
      final Request req = new Request.Builder()
          .url(url).header("User-Agent", "Mozilla/5.0 (GamerBot Letterboxd Tracker)").build();

      final String html;
      try (Response resp = HTTP.newCall(req).execute()) {
        if (!resp.isSuccessful()) {
          logger.warn("Letterboxd HTML fallback: /films/ returned HTTP {}", resp.code());
          return List.of();
        }
        html = resp.body().string();
      }

      final List<RatedFilm> result = new ArrayList<>();
      final Matcher gridMatcher = GRIDITEM_PATTERN.matcher(html);

      while (gridMatcher.find()) {
        final String block = gridMatcher.group(1);

        final Matcher ratedMatcher = RATED_PATTERN.matcher(block);
        if (!ratedMatcher.find()) {
          continue;        }
        final double ratingVal = Integer.parseInt(ratedMatcher.group(1)) / 2.0;
        final String rating = ratingVal == (int) ratingVal
            ? String.valueOf((int) ratingVal) : String.valueOf(ratingVal);

        final Matcher slugMatcher = ITEM_SLUG_PATTERN.matcher(block);
        final Matcher nameMatcher = ITEM_NAME_PATTERN.matcher(block);
        final Matcher linkMatcher = ITEM_LINK_PATTERN.matcher(block);
        if (!slugMatcher.find() || !nameMatcher.find()) {
          continue;
        }

        final String slug = slugMatcher.group(1);
        final String rawName = nameMatcher.group(1)
            .replace("&#039;", "'").replace("&amp;", "&").replace("&quot;", "\"");
        final String link = linkMatcher.find()
            ? "https://letterboxd.com" + linkMatcher.group(1) : null;

        String title = rawName;
        String year = null;
        final int parenIdx = rawName.lastIndexOf('(');
        if (parenIdx > 0 && rawName.endsWith(")")) {
          title = rawName.substring(0, parenIdx).trim();
          year = rawName.substring(parenIdx + 1, rawName.length() - 1);
        }

        result.add(new RatedFilm(slug, title, year, rating, null, link));
      }

      return result;
    } catch (final Exception e) {
      logger.error("Letterboxd HTML fallback scrape failed", e);
      return List.of();
    }
  }


  
  private static List<RatedFilm> findNewFilms(
      final List<RatedFilm> films, final String lastSeenGuid) {
    if (lastSeenGuid == null || lastSeenGuid.isBlank()) {
      return List.of();
    }

    final List<RatedFilm> newFilms = new ArrayList<>();
    for (final RatedFilm film : films) {
      if (film.guid.equals(lastSeenGuid)) {
        break;      }
      newFilms.add(film);
    }

    Collections.reverse(newFilms);
    return newFilms;
  }

  // ── Discord posting ─────────────────────────────────────────────────────

  private static void postRating(final RatedFilm film) {
    final TextChannel channel = getOutputChannel();
    if (channel == null) {
      return;
    }
    final String message = formatRatingMessage(film);
    channel.sendMessage(message).queue(
        null,
        err -> logger.warn("Failed to post Letterboxd rating: {}", err.getMessage()));
  }

  
  static String formatRatingMessage(final RatedFilm film) {
    final String stars = toStars(film.rating);
    final StringBuilder sb = new StringBuilder();
    sb.append("🎬 **").append(film.title).append("** (").append(film.year).append(")\n");
    sb.append(stars).append("  -  ").append(film.rating).append("/5\n");
    if (film.watchedDate != null) {
      sb.append("📅 Watched: ").append(film.watchedDate).append('\n');
    }
    if (film.link != null) {
      sb.append(film.link);
    }
    return sb.toString();
  }

  
  static String toStars(final String ratingStr) {
    try {
      final double rating = Double.parseDouble(ratingStr);
      final int fullStars = (int) rating;
      final boolean halfStar = (rating - fullStars) >= 0.5;
      final StringBuilder sb = new StringBuilder();
      for (int i = 0; i < fullStars; i++) {
        sb.append("★");
      }
      if (halfStar) {
        sb.append("½");
      }
      return sb.toString();
    } catch (final NumberFormatException e) {
      return ratingStr;
    }
  }

  // ── state persistence ───────────────────────────────────────────────────

  private static String loadLastSeenGuid() {
    try {
      if (Files.exists(STATE_FILE)) {
        final JsonObject o = JsonParser.parseString(
            Files.readString(STATE_FILE)).getAsJsonObject();
        if (o.has("lastSeenGuid") && !o.get("lastSeenGuid").isJsonNull()) {
          return o.get("lastSeenGuid").getAsString();
        }
      }
    } catch (final IOException | RuntimeException e) {
      logger.warn("Could not read letterboxd_state.json", e);
    }
    return null;
  }

  private static void saveLastSeenGuid(final String guid) {
    try {
      Files.createDirectories(STATE_FILE.getParent());
      final JsonObject o = new JsonObject();
      o.addProperty("lastSeenGuid", guid);
      o.addProperty("username", getUsername());
      Files.writeString(STATE_FILE, new Gson().toJson(o), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.error("Failed to write letterboxd_state.json", e);
    }
  }

  // ── config helpers ──────────────────────────────────────────────────────

  private static String getUsername() {
    final String env = System.getenv("LETTERBOXD_USERNAME");
    return (env != null && !env.isBlank()) ? env.trim() : DEFAULT_USERNAME;
  }

  private static String getChannelId() {
    final String env = System.getenv("LETTERBOXD_CHANNEL_ID");
    return (env != null && !env.isBlank()) ? env.trim() : DEFAULT_CHANNEL_ID;
  }

  private static TextChannel getOutputChannel() {
    if (jda == null) {
      return null;
    }
    final TextChannel channel = jda.getTextChannelById(getChannelId());
    if (channel == null) {
      logger.warn("Letterboxd output channel {} not found", getChannelId());
    }
    return channel;
  }
}
