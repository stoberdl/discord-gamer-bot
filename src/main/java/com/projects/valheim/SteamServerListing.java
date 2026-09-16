package com.projects.valheim;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class SteamServerListing {
  private static final Logger logger = LoggerFactory.getLogger(SteamServerListing.class);

  private static final String ENDPOINT =
      "https://api.steampowered.com/ISteamApps/GetServersAtAddress/v1?addr=";
  private static final Duration TIMEOUT = Duration.ofSeconds(8);

  private SteamServerListing() {}

  
  public static Optional<Integer> listedServers(final String host) {
    try {
      final HttpRequest request =
          HttpRequest.newBuilder(URI.create(ENDPOINT + host)).timeout(TIMEOUT).GET().build();
      final HttpResponse<String> response =
          HttpClient.newBuilder()
              .connectTimeout(TIMEOUT)
              .build()
              .send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        return Optional.empty();
      }
      return parseCount(response.body());
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    } catch (final Exception e) {
      logger.debug("Steam listing lookup for {} failed: {}", host, e.toString());
      return Optional.empty();
    }
  }

  
  public static Optional<Integer> parseCount(final String body) {
    try {
      final JsonObject root = JsonParser.parseString(body).getAsJsonObject();
      final JsonObject wrapper = root.getAsJsonObject("response");
      if (wrapper == null || !wrapper.has("success") || !wrapper.get("success").getAsBoolean()) {
        return Optional.empty();
      }
      if (!wrapper.has("servers")) {
        return Optional.of(0);
      }
      return Optional.of(wrapper.getAsJsonArray("servers").size());
    } catch (final RuntimeException e) {
      logger.debug("Unparseable Steam listing payload: {}", e.toString());
      return Optional.empty();
    }
  }

  
  public static String diagnosis(final Optional<Integer> listed) {
    if (listed.isEmpty()) {
      return "Steam's server directory didn't answer either, so this one is inconclusive.";
    }
    if (listed.get() == 0) {
      return "[text kept private]"
          + "(`-crossplay`, relayed through PlayFab) or the port isn't forwarded. A2S will never "
          + "[text kept private]"
          + "`-crossplay` and forward UDP 2456-2457 to make it pingable.";
    }
    return "Steam does list " + listed.get() + " server(s) at that IP, so the box is reachable "
        + "[text kept private]";
  }
}
