package com.projects.lights;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LightdClient {
  private static final Logger logger = LoggerFactory.getLogger(LightdClient.class);

  private static final Path ENV_FILE = Path.of(System.getProperty("user.home"), ".lightd.env");
  private static final String ACTOR = com.projects.botconfig.LightsGate.actorHeader();

  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  private LightdClient() {}

  
  public record Result(int status, JsonElement body) {
    public boolean ok() {
      return status >= 200 && status < 300;
    }

    public JsonObject obj() {
      return body != null && body.isJsonObject() ? body.getAsJsonObject() : new JsonObject();
    }

    
    public boolean tokenRotated() {
      return status == 401;
    }

    
    public boolean actorRefused() {
      return status == 403 && obj().toString().contains("actor_not_bound");
    }

    
    public boolean deliberateRefusal() {
      return status == 409;
    }
  }

  public static Result get(final String path) {
    return send(builder(path).GET().build());
  }

  
  public static String seg(final String value) {
    return java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8)
        .replace("+", "%20");
  }

  
  public static Result device(final String name, final String suffix) {
    return get("/devices/" + seg(name) + suffix);
  }

  public static Result post(final String path, final String jsonBody) {
    final HttpRequest.Builder b = builder(path).header("Content-Type", "application/json");
    b.POST(jsonBody == null || jsonBody.isBlank()
        ? HttpRequest.BodyPublishers.noBody()
        : HttpRequest.BodyPublishers.ofString(jsonBody));
    return send(b.build());
  }

  private static HttpRequest.Builder builder(final String path) {
    final Creds c = creds();
    return HttpRequest.newBuilder()
        .uri(URI.create(c.url() + path))
        .timeout(Duration.ofSeconds(25))
        .header("Authorization", "Bearer " + c.token())
        .header("X-Actor", ACTOR);
  }

  private static Result send(final HttpRequest request) {
    try {
      final HttpResponse<String> resp = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
      JsonElement parsed = null;
      try {
        if (resp.body() != null && !resp.body().isBlank()) {
          parsed = JsonParser.parseString(resp.body());
        }
      } catch (final RuntimeException ignored) {
      }
      final Result r = new Result(resp.statusCode(), parsed);
      if (r.tokenRotated()) {
        logger.warn("[text kept private]");
      } else if (r.actorRefused()) {
        logger.warn("[text kept private]");
      }
      return r;
    } catch (final IOException | InterruptedException e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      logger.warn("[LIGHTS] lightd request failed: {} {}", request.method(), request.uri(), e);
      return new Result(0, null);
    }
  }

  private record Creds(String url, String token) {}

  
  private static Creds creds() {
    String url = "";
    String token = "";
    try {
      for (final String raw : Files.readAllLines(ENV_FILE)) {
        final String line = raw.trim();
        if (line.startsWith("#") || !line.contains("=")) {
          continue;
        }
        final int eq = line.indexOf('=');
        final String key = line.substring(0, eq).trim();
        final String val = line.substring(eq + 1).trim();
        if (key.equals("LIGHTD_URL")) {
          url = stripTrailingSlash(val);
        } else if (key.equals("LIGHTD_TOKEN")) {
          token = val;
        }
      }
    } catch (final IOException e) {
      logger.warn("[LIGHTS] cannot read {} - lights unavailable until it exists", ENV_FILE, e);
    }
    return new Creds(url, token);
  }

  private static String stripTrailingSlash(final String s) {
    return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
  }

  
  public static boolean configured() {
    return Files.exists(ENV_FILE);
  }
}
