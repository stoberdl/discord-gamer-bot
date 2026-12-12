package com.projects.gameserver;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;


public final class EnshroudedApi {
  private static final Logger logger = LoggerFactory.getLogger(EnshroudedApi.class);
  static final String DEFAULT_URL = "http://192.168.1.86:8791";
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);
  private static final Duration ACTION_TIMEOUT = Duration.ofSeconds(120);
  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final ReentrantLock ACTION = new ReentrantLock();

  // Tests point these at a local fake server.
  static volatile String urlOverride;
  static volatile String tokenOverride;

  /** One host reply. {@code code} is 0 when the host could not be reached at all. */
  public record Reply(int code, String body) {
    public boolean ok() {
      return code >= 200 && code < 300;
    }

    /** The body as a JSON object, or null when it is not one (e.g. /log text). */
    public JsonObject json() {
      try {
        final JsonElement e = JsonParser.parseString(body);
        return e.isJsonObject() ? e.getAsJsonObject() : null;
      } catch (final RuntimeException e) {
        return null;
      }
    }

    /** Human text for Discord: the host's {@code result} on success, else what went wrong. */
    public String describe() {
      final JsonObject j = json();
      if (ok()) {
        return j != null && j.has("result") ? j.get("result").getAsString() : "ok";
      }
      return switch (code) {
        case 0 -> "can't reach the server host (" + body + ")";
        case -1 -> "the control token isn't set on the bot (ENSHROUDED_TOKEN in .env)";
        case 401 -> "the host rejected the bot's token (401)";
        case 409 -> "busy: " + (j != null && j.has("busy") && !j.get("busy").isJsonNull()
            ? j.get("busy").getAsString() : j != null && j.has("error")
            ? j.get("error").getAsString() : body);
        default -> "host error " + code + (j != null && j.has("error")
            ? ": " + j.get("error").getAsString() : body.isBlank() ? "" : ": " + clip(body, 300));
      };
    }
  }

  private EnshroudedApi() {}

  public static boolean configured() {
    return token() != null;
  }

  public static Reply status() {
    return send("GET", "/status", null, READ_TIMEOUT);
  }

  public static Reply log(final int lines) {
    return send("GET", "/log?lines=" + Math.max(1, Math.min(300, lines)), null, READ_TIMEOUT);
  }

  public static Reply settings() {
    return send("GET", "/settings", null, READ_TIMEOUT);
  }

  /** Home app health, {@code GET /health}. Owner-only: reached through {@link EnshroudedTools#ownerHealth}. */
  public static Reply health() {
    return send("GET", "/health", null, READ_TIMEOUT);
  }

  
  public static Reply game(final String path, final Map<String, String> params) {
    if (!path.matches("[a-z]+")) {
      throw new IllegalArgumentException("bad game path " + path);
    }
    final StringBuilder q = new StringBuilder();
    params.forEach((k, v) -> q.append(q.length() == 0 ? '?' : '&')
        .append(URLEncoder.encode(k, StandardCharsets.UTF_8)).append('=')
        .append(URLEncoder.encode(v, StandardCharsets.UTF_8)));
    return send("GET", "/game/" + path + q, null, READ_TIMEOUT);
  }

  public static Reply postSettings(final JsonObject patch) {
    return send("POST", "/settings", patch.toString(), Duration.ofSeconds(30));
  }

  /** start | stop | restart | update. Refuses with a local 409 while another action runs. */
  public static Reply action(final String name) {
    if (!name.matches("start|stop|restart|update")) {
      throw new IllegalArgumentException("unknown action " + name);
    }
    if (!ACTION.tryLock()) {
      return new Reply(409, "{\"busy\":\"another server action from Discord is still running\"}");
    }
    try {
      return send("POST", "/" + name, "", ACTION_TIMEOUT);
    } finally {
      ACTION.unlock();
    }
  }

  /** The one-off stop at {@link Doomsday#DETONATE_EPOCH}; the host refuses it at any other time. */
  static Reply finalStop() {
    return send("POST", "/final", "", Duration.ofSeconds(30));
  }

  private static Reply send(
      final String method, final String path, final String body, final Duration timeout) {
    final String token = token();
    if (token == null) {
      return new Reply(-1, "");
    }
    try {
      final HttpRequest.Builder b =
          HttpRequest.newBuilder(URI.create(baseUrl() + path))
              .timeout(timeout)
              .header("Authorization", "Bearer " + token);
      if ("POST".equals(method)) {
        b.header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
      } else {
        b.GET();
      }
      final HttpResponse<String> resp =
          HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      return new Reply(resp.statusCode(), resp.body() == null ? "" : resp.body());
    } catch (final IOException e) {
      if (hostUnreachable(e)) {
        logger.debug("Enshrouded API {} {} unreachable: {}", method, path, e.toString());
      } else {
        logger.warn("Enshrouded API {} {} failed: {}", method, path, e.toString());
      }
      return new Reply(0, e.getClass().getSimpleName()
          + (e.getMessage() == null ? "" : ": " + e.getMessage()));
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Reply(0, "interrupted");
    }
  }

  /** True when the host is simply off or not listening, which is routine, not worth a WARN. */
  static boolean hostUnreachable(final IOException e) {
    return e instanceof java.net.ConnectException
        || e instanceof java.net.http.HttpConnectTimeoutException
        || e instanceof java.net.NoRouteToHostException;
  }

  static String baseUrl() {
    if (urlOverride != null) {
      return urlOverride;
    }
    final String v = System.getenv("ENSHROUDED_API_URL");
    return v == null || v.isBlank() ? DEFAULT_URL : v.trim().replaceAll("/+$", "");
  }

  private static String token() {
    if (tokenOverride != null) {
      return tokenOverride;
    }
    final String v = System.getenv("ENSHROUDED_TOKEN");
    return v == null || v.isBlank() ? null : v.trim();
  }

  static String clip(final String s, final int max) {
    return s.length() <= max ? s : s.substring(0, max) + "...";
  }
}
