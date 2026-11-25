package com.projects.wow;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Minimal Blizzard API client for WoW Forever character profiles. Credentials come from
 * {@code ~/.gamer-bot/wow-forever.env} (WOW_FOREVER_CLIENT_ID / WOW_FOREVER_CLIENT_SECRET) and are
 * never logged. Characters are looked up by "name-surname" slug, no realm, namespace
 * {@code profile-forever-us}.
 */
final class WowForeverApi {
  private static final Logger logger = LoggerFactory.getLogger(WowForeverApi.class);
  private static final Path ENV_FILE =
      Path.of(System.getProperty("user.home"), ".gamer-bot", "wow-forever.env");
  private static final String HOST = "https://us.api.blizzard.com";
  private static final HttpClient HTTP = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(10))
      .followRedirects(HttpClient.Redirect.NORMAL)
      .build();

  private static String token;
  private static Instant tokenExpires = Instant.EPOCH;

  private WowForeverApi() {}

  /** "Purrscilla Clawmydia" -> "purrscilla-clawmydia". */
  static String slug(final String name) {
    return name.trim().toLowerCase().replaceAll("[^\\p{L}\\p{N}]+", "-").replaceAll("^-|-$", "");
  }

  /** The profile JSON, or empty on 404 (not visible to the API yet). Throws on other failures. */
  static Optional<JsonObject> profile(final String slug) throws IOException {
    return get("/profile/wow/character/" + slug + "?namespace=profile-forever-us&locale=en_US");
  }

  static Optional<JsonObject> specializations(final String slug) throws IOException {
    return get("/profile/wow/character/" + slug
        + "/specializations?namespace=profile-forever-us&locale=en_US");
  }

  static Optional<JsonObject> equipment(final String slug) throws IOException {
    return sub(slug, "equipment");
  }

  static Optional<JsonObject> statistics(final String slug) throws IOException {
    return sub(slug, "statistics");
  }

  static Optional<JsonObject> professions(final String slug) throws IOException {
    return sub(slug, "professions");
  }

  private static Optional<JsonObject> sub(final String slug, final String what) throws IOException {
    return get("/profile/wow/character/" + slug + "/" + what
        + "?namespace=profile-forever-us&locale=en_US");
  }

  /** Any character sub-endpoint ("hunter-pets", "reputations", ...); empty on 404. */
  static Optional<JsonObject> characterSub(final String slug, final String what) throws IOException {
    return sub(slug, what);
  }

  /** Static game data ("/data/wow/..."), namespace static-forever-us; empty on 404. */
  static Optional<JsonObject> staticData(final String path) throws IOException {
    return get(path + "?namespace=static-forever-us&locale=en_US");
  }

  // Media urls never change, so each one is looked up once per process.
  private static final Map<String, String> ICON_CACHE = new ConcurrentHashMap<>();

  private static final Map<String, String> RENDER_CACHE = new ConcurrentHashMap<>();

  /** Full-body character render (main-raw: 1600x1200, transparent), or empty on 404. The url
   * stays the same while the image behind it follows the character's gear. */
  static Optional<String> renderUrl(final String slug) throws IOException {
    final String hit = RENDER_CACHE.get(slug);
    if (hit != null) return Optional.of(hit);
    final Optional<String> url = sub(slug, "character-media").flatMap(j -> {
      if (!j.has("assets")) return Optional.empty();
      for (final var a : j.getAsJsonArray("assets")) {
        final JsonObject o = a.getAsJsonObject();
        if ("main-raw".equals(o.get("key").getAsString())) {
          return Optional.of(o.get("value").getAsString());
        }
      }
      return Optional.empty();
    });
    url.ifPresent(u -> RENDER_CACHE.put(slug, u));
    return url;
  }

  /** Icon URL of a playable specialization. */
  static Optional<String> specIconUrl(final int specId) throws IOException {
    return mediaIcon("/data/wow/media/playable-specialization/" + specId);
  }

  /** Icon URL of an item, for the gear row of the roster image. */
  static Optional<String> itemIconUrl(final int itemId) throws IOException {
    return mediaIcon("/data/wow/media/item/" + itemId);
  }

  private static Optional<String> mediaIcon(final String path) throws IOException {
    final String hit = ICON_CACHE.get(path);
    if (hit != null) return Optional.of(hit);
    final Optional<String> url = get(path + "?namespace=static-forever-us").flatMap(j -> {
      if (!j.has("assets")) return Optional.empty();
      for (final var a : j.getAsJsonArray("assets")) {
        final JsonObject o = a.getAsJsonObject();
        if ("icon".equals(o.get("key").getAsString())) {
          return Optional.of(o.get("value").getAsString());
        }
      }
      return Optional.empty();
    });
    url.ifPresent(u -> ICON_CACHE.put(path, u));
    return url;
  }

  static byte[] download(final String url) throws IOException {
    try {
      final HttpResponse<byte[]> r = HTTP.send(HttpRequest.newBuilder(URI.create(url))
          .timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofByteArray());
      if (r.statusCode() != 200) throw new IOException("HTTP " + r.statusCode() + " for icon");
      return r.body();
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted", e);
    }
  }

  private static Optional<JsonObject> get(final String path) throws IOException {
    try {
      final HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(HOST + path))
              .header("Authorization", "Bearer " + token())
              .timeout(Duration.ofSeconds(20)).build(),
          HttpResponse.BodyHandlers.ofString());
      if (r.statusCode() == 404) return Optional.empty();
      if (r.statusCode() == 401) {
        tokenExpires = Instant.EPOCH; // force a fresh token next call
      }
      if (r.statusCode() != 200) throw new IOException("HTTP " + r.statusCode() + " for " + path);
      return Optional.of(JsonParser.parseString(r.body()).getAsJsonObject());
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted", e);
    }
  }

  /** Bearer token for other WoW Forever calls (WowPrices: auction snapshot). */
  static String bearerToken() throws IOException, InterruptedException {
    return token();
  }

  /** A caller got 401: fetch a fresh token next time. */
  static synchronized void tokenRejected() {
    tokenExpires = Instant.EPOCH;
  }

  private static synchronized String token() throws IOException, InterruptedException {
    if (token != null && Instant.now().isBefore(tokenExpires)) return token;
    final Map<String, String> env = readEnv();
    final String id = env.get("WOW_FOREVER_CLIENT_ID");
    final String secret = env.get("WOW_FOREVER_CLIENT_SECRET");
    if (id == null || secret == null) throw new IOException("WoW Forever credentials missing");
    final String basic = Base64.getEncoder()
        .encodeToString((id + ":" + secret).getBytes(StandardCharsets.UTF_8));
    final HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(
            URI.create("https://oauth.battle.net/token"))
            .header("Authorization", "Basic " + basic)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(
                "grant_type=" + URLEncoder.encode("client_credentials", StandardCharsets.UTF_8)))
            .timeout(Duration.ofSeconds(20)).build(),
        HttpResponse.BodyHandlers.ofString());
    if (r.statusCode() != 200) throw new IOException("token HTTP " + r.statusCode());
    final JsonObject j = JsonParser.parseString(r.body()).getAsJsonObject();
    token = j.get("access_token").getAsString();
    final long ttl = j.has("expires_in") ? j.get("expires_in").getAsLong() : 3600;
    tokenExpires = Instant.now().plusSeconds(Math.max(60, ttl - 300));
    logger.info("WoW Forever API token refreshed");
    return token;
  }

  private static Map<String, String> readEnv() throws IOException {
    final Map<String, String> out = new HashMap<>();
    for (final String line : Files.readAllLines(ENV_FILE)) {
      final String l = line.trim().replaceFirst("^export\\s+", "");
      final int eq = l.indexOf('=');
      if (l.startsWith("#") || eq <= 0) continue;
      out.put(l.substring(0, eq).trim(), l.substring(eq + 1).trim().replaceAll("^[\"']|[\"']$", ""));
    }
    return out;
  }
}
