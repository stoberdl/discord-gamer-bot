package com.projects.letterboxd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.projects.letterboxd.LetterboxdTracker.RatingEvent;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Covers the parts of the tracker that decide what gets posted and what the card is
 * told to draw. Nothing here touches the network, the state file or Discord - the
 * scraper and renderer are exercised by running their scripts directly.
 *
 * <p>The regression these guard: the old tracker read a RELEASE-DATE sorted page and
 * stopped at a high-water slug, so a newly rated older film was never announced.
 * Selection is now driven by activity id plus a per-slug rating map, which has no
 * ordering assumption at all.
 */
class LetterboxdTrackerTest {

  private static final String AVATAR =
      "https://cdn.discordapp.com/avatars/100000000000000021/abc.png?size=128";

  private static RatingEvent event(final String id, final String slug, final double rating) {
    return new RatingEvent(id, "2026-08-01T03:40:22.266Z", slug, "Some Film", "1995",
        rating, "https://letterboxd.com/film/" + slug + "/",
        "https://a.ltrbxd.com/poster.jpg", "1h 46m", List.of("Thriller", "Crime"));
  }

  /** An event whose film-page lookup failed: no poster, no runtime, no genres. */
  private static RatingEvent bareEvent(final double rating) {
    return new RatingEvent("1", "2026-08-01T03:40:22.266Z", "some-film", "Some Film",
        null, rating, null, null, null, List.of());
  }

  // ── scraper payload ─────────────────────────────────────────────────────

  @Test
  void parsesScraperPayload() {
    final String json = """
        {"user":"member4","mode":"activity","scrapedAt":"2026-08-01T14:15:16.856Z",
         "events":[
          {"activityId":"12493897747","at":"2026-07-31T02:47:58.225Z",
           "slug":"spider-man-brand-new-day","title":"Spider-Man: Brand New Day",
           "year":"2026","rating":3.5,
           "link":"https://letterboxd.com/film/spider-man-brand-new-day/",
           "poster":"https://a.ltrbxd.com/spidey.jpg","runtime":"2h 25m",
           "genres":["Science Fiction","Action","Adventure"]},
          {"activityId":"12507021406","at":"2026-08-01T03:40:22.266Z",
           "slug":"the-usual-suspects","title":"The Usual Suspects",
           "year":"1995","rating":3.5,
           "link":"https://letterboxd.com/film/the-usual-suspects/",
           "poster":"https://a.ltrbxd.com/usual.jpg","runtime":"1h 46m",
           "genres":["Thriller","Drama","Crime"]}]}
        """;
    final List<RatingEvent> events = LetterboxdTracker.parseEvents(json);

    assertEquals(2, events.size());
    // Scraper emits oldest first; that order must survive parsing so posts read
    // chronologically in the channel.
    assertEquals("12493897747", events.get(0).activityId());
    assertEquals("2h 25m", events.get(0).runtime());
    assertEquals(List.of("Thriller", "Drama", "Crime"), events.get(1).genres());
    assertEquals("The Usual Suspects", events.get(1).title());
    assertEquals(3.5, events.get(1).rating());
  }

  @Test
  void parsesAnEventWhoseFilmPageLookupFailed() {
    // The scraper leaves an event bare rather than dropping it, so the rating still
    // gets posted as text.
    final String json = """
        {"events":[{"activityId":"1","slug":"some-film","title":"Some Film",
                    "rating":4.0}]}
        """;
    final List<RatingEvent> events = LetterboxdTracker.parseEvents(json);
    assertEquals(1, events.size());
    assertEquals(List.of(), events.get(0).genres());
    assertEquals(null, events.get(0).poster());
  }

  @Test
  void parsesEmptyFeed() {
    assertTrue(LetterboxdTracker.parseEvents("{\"events\":[]}").isEmpty());
    assertTrue(LetterboxdTracker.parseEvents("").isEmpty());
  }

  @Test
  void skipsEventsWithoutARating() {
    // Watchlist adds link a film but carry no rating; the scraper filters them, and
    // the parser must not trip over one if a payload ever contains it.
    final String json =
        "{\"events\":[{\"activityId\":\"1\",\"slug\":\"victoria\",\"rating\":null}]}";
    assertTrue(LetterboxdTracker.parseEvents(json).isEmpty());
  }

  // ── selection ───────────────────────────────────────────────────────────

  @Test
  void announcesOnlyEventsAboveTheHighWaterMark() {
    final List<RatingEvent> feed = List.of(
        event("100", "old-film", 3.0),
        event("200", "mid-film", 4.0),
        event("300", "new-film", 2.5));

    final List<RatingEvent> fresh =
        LetterboxdTracker.selectNewEvents(feed, "200", Map.of("old-film", 3.0));

    assertEquals(1, fresh.size());
    assertEquals("new-film", fresh.get(0).slug());
  }

  @Test
  void announcesAnOlderReleaseRatedToday() {
    // The exact case the old release-date walk dropped: a 1995 film rated after a
    // 2026 film. Activity ids are chronological, so release year is irrelevant.
    final List<RatingEvent> feed = List.of(
        event("12493897747", "spider-man-brand-new-day", 3.5),
        event("12507021406", "the-usual-suspects", 3.5));

    final List<RatingEvent> fresh = LetterboxdTracker.selectNewEvents(
        feed, "12493897747", Map.of("spider-man-brand-new-day", 3.5));

    assertEquals(1, fresh.size());
    assertEquals("the-usual-suspects", fresh.get(0).slug());
  }

  @Test
  void announcesAChangedRatingForAnAlreadySeenFilm() {
    final List<RatingEvent> feed = List.of(event("400", "the-odyssey-2026", 5.0));

    final List<RatingEvent> fresh = LetterboxdTracker.selectNewEvents(
        feed, "300", Map.of("the-odyssey-2026", 4.0));

    assertEquals(1, fresh.size());
    assertEquals(5.0, fresh.get(0).rating());
  }

  @Test
  void ignoresARepeatedEventAtTheSameRating() {
    final List<RatingEvent> feed = List.of(event("400", "the-odyssey-2026", 4.0));

    assertTrue(LetterboxdTracker.selectNewEvents(
        feed, "300", Map.of("the-odyssey-2026", 4.0)).isEmpty());
  }

  @Test
  void doesNotMutateTheCallersSeenMap() {
    final Map<String, Double> seen = new LinkedHashMap<>(Map.of("a-film", 3.0));
    LetterboxdTracker.selectNewEvents(List.of(event("500", "b-film", 4.0)), "1", seen);
    assertEquals(1, seen.size());
    assertFalse(seen.containsKey("b-film"));
  }

  @Test
  void collapsesTwoRatingsOfTheSameFilmInOneFeed() {
    // Rate, then re-rate, then re-rate back before the next poll: only the changes
    // that actually differ from what was last announced should post.
    final List<RatingEvent> feed = List.of(
        event("600", "a-film", 3.0),
        event("700", "a-film", 4.0),
        event("800", "a-film", 4.0));

    final List<RatingEvent> fresh =
        LetterboxdTracker.selectNewEvents(feed, "500", Map.of());

    assertEquals(2, fresh.size());
    assertEquals(3.0, fresh.get(0).rating());
    assertEquals(4.0, fresh.get(1).rating());
  }

  // ── quiet hours ─────────────────────────────────────────────────────────

  @Test
  void skipsScanningBetweenOneAndEightAm() {
    for (int hour = 1; hour < 8; hour++) {
      assertTrue(LetterboxdTracker.isQuietHour(hour), "hour " + hour + " should be quiet");
    }
    // Boundaries: 1am is in, 8am is back out, midnight is still awake.
    assertFalse(LetterboxdTracker.isQuietHour(0));
    assertFalse(LetterboxdTracker.isQuietHour(8));
    assertFalse(LetterboxdTracker.isQuietHour(23));
  }

  @Test
  void defersToTheEndOfTheQuietWindow() {
    final ZoneId zone = ZoneId.of("America/New_York");
    final ZonedDateTime threeAm = ZonedDateTime.of(2026, 8, 1, 3, 0, 0, 0, zone);
    assertEquals(5 * 3600, LetterboxdTracker.secondsUntilHour(threeAm, 8));

    // Past 8am today, the next 8am is tomorrow rather than a negative delay.
    final ZonedDateTime tenAm = ZonedDateTime.of(2026, 8, 1, 10, 0, 0, 0, zone);
    assertEquals(22 * 3600, LetterboxdTracker.secondsUntilHour(tenAm, 8));
  }

  // ── card payload ────────────────────────────────────────────────────────

  @Test
  void buildsCardPayloadForANewRating() {
    final JsonObject card =
        LetterboxdTracker.buildCardPayload(
            event("1", "the-usual-suspects", 3.5), null, AVATAR);

    assertEquals("letterboxd", card.get("template").getAsString());
    assertEquals("Some Film", card.get("title").getAsString());
    assertEquals("1995", card.get("year").getAsString());
    assertEquals("1h 46m", card.get("runtime").getAsString());
    assertEquals("★★★½", card.get("stars").getAsString());
    assertEquals("3.5", card.get("rating").getAsString());
    assertEquals(2, card.getAsJsonArray("genres").size());
    // The poster doubles as the blurred backdrop, so both keys must be set.
    assertEquals(card.get("poster_url"), card.get("image_url"));
    assertFalse(card.has("rerate_from"));
    assertTrue(card.get("rated_at").getAsString().startsWith("rated "));
  }

  @Test
  void buildsCardPayloadForARerate() {
    final JsonObject card =
        LetterboxdTracker.buildCardPayload(
            event("1", "the-odyssey-2026", 4.0), 3.5, AVATAR);

    assertEquals("3.5", card.get("rerate_from").getAsString());
    assertEquals("4", card.get("rating").getAsString());
    assertTrue(card.get("rated_at").getAsString().startsWith("rerated "));
  }

  @Test
  void putsTheTrackedPersonsAvatarOnTheCard() {
    final JsonObject card = LetterboxdTracker.buildCardPayload(
        event("1", "the-usual-suspects", 3.5), null, AVATAR);
    assertEquals(AVATAR, card.get("avatar_url").getAsString());

    // A failed avatar lookup must not block the card; it just renders without one.
    final JsonObject noAvatar = LetterboxdTracker.buildCardPayload(
        event("1", "the-usual-suspects", 3.5), null, null);
    assertFalse(noAvatar.has("avatar_url"));
  }

  @Test
  void buildsCardPayloadWithoutMetadata() {
    // Nothing must throw when the film page lookup came back empty.
    final JsonObject card = LetterboxdTracker.buildCardPayload(bareEvent(4.0), null, null);
    assertFalse(card.has("poster_url"));
    assertFalse(card.has("runtime"));
    assertFalse(card.has("year"));
    assertEquals(0, card.getAsJsonArray("genres").size());
  }

  @Test
  void formatsTheRatedAtStamp() {
    final String stamp = LetterboxdTracker.formatRatedAt("2026-08-01T03:40:22.266Z");
    assertFalse(stamp.isBlank());
    // Unparseable input must degrade to blank rather than blowing up the card.
    assertEquals("", LetterboxdTracker.formatRatedAt("not-a-date"));
    assertEquals("", LetterboxdTracker.formatRatedAt(null));
  }

  // ── text fallback formatting ────────────────────────────────────────────

  @Test
  void formatsStarsAndScores() {
    assertEquals("★★★½", LetterboxdTracker.toStars(3.5));
    assertEquals("★★★★", LetterboxdTracker.toStars(4.0));
    assertEquals("½", LetterboxdTracker.toStars(0.5));
    assertEquals("3.5", LetterboxdTracker.formatScore(3.5));
    assertEquals("4", LetterboxdTracker.formatScore(4.0));
  }

  @Test
  void formatsANewRating() {
    final String msg = LetterboxdTracker.formatRating(event("1", "the-usual-suspects", 3.5));
    assertTrue(msg.startsWith("🎬 **Some Film** (1995)"), msg);
    assertTrue(msg.contains("★★★½  -  3.5/5"), msg);
    assertTrue(msg.endsWith("https://letterboxd.com/film/the-usual-suspects/"), msg);
  }

  @Test
  void omitsAMissingYearRatherThanPrintingNull() {
    final String msg = LetterboxdTracker.formatRating(bareEvent(4.0));
    assertFalse(msg.contains("null"), msg);
    assertTrue(msg.startsWith("🎬 **Some Film**\n"), msg);
  }

  @Test
  void formatsARerateWithTheOldScore() {
    final String msg =
        LetterboxdTracker.formatRerate(event("1", "the-odyssey-2026", 4.5), 4.0);
    assertTrue(msg.contains("rerated"), msg);
    assertTrue(msg.contains("★★★★½  -  4.5/5"), msg);
    assertTrue(msg.contains("was 4/5"), msg);
    assertTrue(msg.contains("↑"), msg);
    assertTrue(LetterboxdTracker.formatRerate(event("1", "x", 2.0), 4.0).contains("↓"));
  }

  @Test
  void usesNoEmDashesAnywhere() {
    // Server-wide style rule: em dashes are banned in everything the bot posts.
    final String neu = LetterboxdTracker.formatRating(event("1", "a-film", 3.5));
    final String re = LetterboxdTracker.formatRerate(event("1", "a-film", 3.5), 2.0);
    assertFalse(neu.contains("—"), neu);
    assertFalse(re.contains("—"), re);
  }

  @Test
  void refusesToOverwriteTheRatingsFileWithABlockedScrape() {
    // Sep 9 and Sep 16: a Cloudflare page parsed as zero films and replaced 449.
    assertFalse(LetterboxdTracker.isPlausibleRefresh(0, 449));
    assertFalse(LetterboxdTracker.isPlausibleRefresh(0, -1));
    // A partial walk (page 1 only) is also rejected.
    assertFalse(LetterboxdTracker.isPlausibleRefresh(72, 449));
  }

  @Test
  void acceptsNormalRefreshesIncludingTheFirstOne() {
    assertTrue(LetterboxdTracker.isPlausibleRefresh(450, 449));
    assertTrue(LetterboxdTracker.isPlausibleRefresh(449, 449));
    assertTrue(LetterboxdTracker.isPlausibleRefresh(440, 449)); // a few removals are fine
    assertTrue(LetterboxdTracker.isPlausibleRefresh(440, -1)); // no file yet
  }

  @Test
  void auditFlagsRatingsTheBotNeverPostedAndMissedRerates() {
    final List<JsonObject> films = List.of(
        film("city-of-god", 3.5), film("gone-girl", 4.5), film("new-film", 3.0),
        film("unrated-film", null));
    final Map<String, Double> seen = new LinkedHashMap<>();
    seen.put("city-of-god", 3.5);
    seen.put("gone-girl", 4.0);
    assertEquals(List.of("gone-girl 4.5/5 (bot has 4)", "new-film 3/5"),
        LetterboxdTracker.findUnannounced(films, seen));
  }

  @Test
  void auditIsCleanWhenEverythingWasAnnounced() {
    final Map<String, Double> seen = new LinkedHashMap<>();
    seen.put("city-of-god", 3.5);
    assertTrue(LetterboxdTracker.findUnannounced(
        List.of(film("city-of-god", 3.5), film("unrated", null)), seen).isEmpty());
  }

  @Test
  void describesARatingForTheLogs() {
    assertEquals("Some Film 4/5", LetterboxdTracker.describe(bareEvent(4.0), null));
    assertTrue(LetterboxdTracker.describe(bareEvent(4.0), 3.0).endsWith("4/5, was 3/5"));
  }

  // ── films-page fallback (activity feed went behind Turnstile, 2026-10) ──

  private static final String FILMS_PAGE = "{\"user\":\"member4\",\"mode\":\"films\","
      + "\"films\":["
      + "{\"slug\":\"you-can-see-everything\",\"title\":\"You Can See Everything\","
      + "\"year\":\"2026\",\"rating\":4.5,\"link\":\"https://letterboxd.com/film/you-can-see-everything/\"},"
      + "{\"slug\":\"stoker\",\"title\":\"Stoker\",\"year\":\"2013\",\"rating\":3.5},"
      + "{\"slug\":\"the-lobster\",\"title\":\"The Lobster\",\"year\":\"2015\",\"rating\":2.5},"
      + "{\"slug\":\"unrated-one\",\"title\":\"Unrated\",\"rating\":null}]}";

  @Test
  void parsesTheFilmsPageKeepingUnratedLogs() {
    final List<RatingEvent> films = LetterboxdTracker.parseFilms(FILMS_PAGE);
    assertEquals(4, films.size());
    assertTrue(LetterboxdTracker.isUnrated(films.get(3)));
    assertEquals("you-can-see-everything", films.get(0).slug());
    assertEquals(4.5, films.get(0).rating());
    assertEquals("2026", films.get(0).year());
    assertTrue(LetterboxdTracker.parseFilms("").isEmpty());
  }

  @Test
  void filmsPageAnnouncesOnlyNewAndChangedRatingsOldestFirst() {
    final Map<String, Double> seen = new LinkedHashMap<>();
    seen.put("stoker", 3.0);       // re-rated 3 -> 3.5
    seen.put("the-lobster", 2.5);  // unchanged
    final List<RatingEvent> gaps =
        LetterboxdTracker.selectFilmGaps(LetterboxdTracker.parseFilms(FILMS_PAGE), seen);
    assertEquals(List.of("stoker", "you-can-see-everything"),
        gaps.stream().map(RatingEvent::slug).toList());
  }

  @Test
  void filmsPageWithEverythingAnnouncedIsQuiet() {
    final Map<String, Double> seen = Map.of(
        "you-can-see-everything", 4.5, "stoker", 3.5, "the-lobster", 2.5);
    assertTrue(LetterboxdTracker.selectFilmGaps(
        LetterboxdTracker.parseFilms(FILMS_PAGE), seen).isEmpty());
  }

  @Test
  void unratedLogsStayQuietUntilTheBaselineIsSeeded() {
    final List<RatingEvent> gaps = LetterboxdTracker.selectFilmGaps(
        LetterboxdTracker.parseFilms(FILMS_PAGE), Map.of(
            "you-can-see-everything", 4.5, "stoker", 3.5, "the-lobster", 2.5));
    assertTrue(gaps.isEmpty());
  }

  @Test
  void seedsOldUnratedLogsThenPostsOnlyFreshOnes() {
    final String ratingsFile = "{\"films\":[{\"slug\":\"stoker\",\"rating\":3.5},"
        + "{\"slug\":\"old-unrated\",\"rating\":null}]}";
    final Map<String, Double> seen = LetterboxdTracker.seedUnrated(
        Map.of("you-can-see-everything", 4.5, "stoker", 3.5, "the-lobster", 2.5),
        ratingsFile);
    assertTrue(seen.containsKey(LetterboxdTracker.UNRATED_BASELINE_KEY));
    assertEquals(LetterboxdTracker.UNRATED, seen.get("old-unrated"));
    assertEquals(3.5, seen.get("stoker"));

    final String page = "{\"films\":[{\"slug\":\"fresh-log\",\"title\":\"Fresh\","
        + "\"rating\":null},{\"slug\":\"old-unrated\",\"rating\":null},"
        + "{\"slug\":\"stoker\",\"rating\":3.5}]}";
    assertEquals(List.of("fresh-log"), LetterboxdTracker.selectFilmGaps(
        LetterboxdTracker.parseFilms(page), seen).stream().map(RatingEvent::slug).toList());
  }

  @Test
  void seedingNeedsAReadableRatingsFileAndRunsOnce() {
    final Map<String, Double> seen = Map.of("stoker", 3.5);
    assertEquals(seen, LetterboxdTracker.seedUnrated(seen, null));
    assertEquals(seen, LetterboxdTracker.seedUnrated(seen, "{\"films\":[]}"));
    final Map<String, Double> done =
        Map.of(LetterboxdTracker.UNRATED_BASELINE_KEY, 0.0, "stoker", 3.5);
    assertEquals(done, LetterboxdTracker.seedUnrated(done, "{\"films\":[{\"slug\":\"x\"}]}"));
  }

  @Test
  void aLaterRatingOfAnUnratedLogIsAnnounced() {
    final Map<String, Double> seen = Map.of(
        LetterboxdTracker.UNRATED_BASELINE_KEY, 0.0, "stoker", 0.0);
    final String page = "{\"films\":[{\"slug\":\"stoker\",\"rating\":3.5}]}";
    assertEquals(1, LetterboxdTracker.selectFilmGaps(
        LetterboxdTracker.parseFilms(page), seen).size());
  }

  @Test
  void drawsAndWritesAnUnratedLog() {
    final RatingEvent log = event("9", "fresh-log", LetterboxdTracker.UNRATED);
    final JsonObject card = LetterboxdTracker.buildCardPayload(log, null, null);
    assertEquals("?", card.get("rating").getAsString());
    assertEquals("", card.get("stars").getAsString());
    assertTrue(card.get("rated_at").getAsString().startsWith("logged "));
    assertTrue(LetterboxdTracker.formatRating(log).contains("logged, no rating"));
    assertFalse(LetterboxdTracker.formatRating(log).contains("/5"));
    assertEquals("Some Film (1995) logged, no rating", LetterboxdTracker.describe(log, null));
  }

  @Test
  void attachesFilmDetailsAndLeavesMissingOnesBare() {
    final String json = "{\"mode\":\"details\",\"films\":[{\"slug\":\"stoker\","
        + "\"poster\":\"https://a.ltrbxd.com/p.jpg\",\"runtime\":\"1h 39m\","
        + "\"genres\":[\"Thriller\"]}]}";
    final List<RatingEvent> out = LetterboxdTracker.withDetails(
        LetterboxdTracker.parseFilms(FILMS_PAGE), LetterboxdTracker.parseDetails(json));
    final RatingEvent stoker = out.get(1);
    assertEquals("https://a.ltrbxd.com/p.jpg", stoker.poster());
    assertEquals("1h 39m", stoker.runtime());
    assertEquals(List.of("Thriller"), stoker.genres());
    assertEquals(null, out.get(0).poster());
    assertTrue(LetterboxdTracker.parseDetails("not json").isEmpty());
  }

  @Test
  void cardForAFilmsPageFindHasNoTrailingSpaceInTheStamp() {
    final RatingEvent e = LetterboxdTracker.parseFilms(FILMS_PAGE).get(0);
    assertEquals("rated", LetterboxdTracker.buildCardPayload(e, null, null)
        .get("rated_at").getAsString());
  }

  private static JsonObject film(final String slug, final Double rating) {
    final JsonObject o = new JsonObject();
    o.addProperty("slug", slug);
    o.addProperty("title", slug);
    if (rating == null) {
      o.add("rating", com.google.gson.JsonNull.INSTANCE);
    } else {
      o.addProperty("rating", rating);
    }
    return o;
  }

  @Test
  void webhookBodyAttachesCardWhenRendered() throws Exception {
    final java.io.File png = java.io.File.createTempFile("card", ".png");
    png.deleteOnExit();
    java.nio.file.Files.write(png.toPath(), new byte[] {1, 2, 3});
    final okhttp3.RequestBody body = LetterboxdTracker.webhookBody("https://lb/film/x/", png);
    assertTrue(body instanceof okhttp3.MultipartBody);
    final okio.Buffer buf = new okio.Buffer();
    body.writeTo(buf);
    final String raw = buf.readUtf8();
    assertTrue(raw.contains("name=\"payload_json\""));
    assertTrue(raw.contains("name=\"files[0]\"; filename=\"rating.png\""));
    assertTrue(raw.contains("https://lb/film/x/"));
  }

  @Test
  void webhookBodyIsPlainJsonWithoutCard() throws Exception {
    final okhttp3.RequestBody body = LetterboxdTracker.webhookBody("Film 4/5", null);
    assertFalse(body instanceof okhttp3.MultipartBody);
    final okio.Buffer buf = new okio.Buffer();
    body.writeTo(buf);
    assertTrue(buf.readUtf8().contains("\"content\":\"Film 4/5\""));
  }

  @Test
  void ratingCardsPostToFireplace() {
    assertEquals("1495574721331200003", LetterboxdTracker.DEFAULT_CHANNEL_ID);
  }
}
