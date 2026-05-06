package com.projects;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.ai.ClaudeCliRunner;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LeagueMatchMonitor {

  private static final Logger logger = LoggerFactory.getLogger(LeagueMatchMonitor.class);
  private static final String MEMBER9_DISCORD_ID = "100000000000000022";
  private static final String GAME_NAME = "Member5";
  private static final String TAG_LINE = "NA1";

  private static final OkHttpClient HTTP = new OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .build();

  private static final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "league-monitor");
        t.setDaemon(true);
        return t;
      });

  private static String apiKey = "";
  private static String puuid = null;
  private static String lastSeenMatchId = null;

  private LeagueMatchMonitor() {}

  
  public static void start(final JDA jda) {
    apiKey = System.getenv().getOrDefault("RIOT_API_KEY", "");
    if (apiKey.isEmpty()) {
      logger.warn("[league-monitor] RIOT_API_KEY not set — Member9 loss monitor disabled");
      return;
    }

    Thread.ofVirtual().start(() -> {
      try {
        puuid = fetchPuuid();
        seedLastMatch();
      } catch (final Exception e) {
        logger.warn("[league-monitor] init failed: {}", e.getMessage());
      }
    });

    scheduler.scheduleAtFixedRate(() -> checkForNewLoss(jda), 5, 5, TimeUnit.MINUTES);
    logger.info("[league-monitor] started — watching {}#{} every 5 min", GAME_NAME, TAG_LINE);
  }


  private static void checkForNewLoss(final JDA jda) {
    try {
      if (puuid == null) {
        puuid = fetchPuuid();
        seedLastMatch();
        return;
      }

      final List<String> matchIds = fetchMatchIds(5);
      if (matchIds.isEmpty()) return;

      final List<String> newMatchIds = new ArrayList<>();
      for (final String id : matchIds) {
        if (id.equals(lastSeenMatchId)) break;
        newMatchIds.add(id);
      }

      if (newMatchIds.isEmpty()) return;

      lastSeenMatchId = matchIds.get(0);

      for (final String matchId : newMatchIds) {
        try {
          if (isLoss(matchId)) {
            logger.info("[league-monitor] loss detected in {} — generating Claude roast", matchId);
            final String prompt = "Member9 (member5 on Discord, summoner Member5#NA1) just lost a ranked "
                + "[text kept private]"
                + "[text kept private]"
                + "[text kept private]";
            String roast;
            try {
              roast = ClaudeCliRunner.run(prompt, "sonnet", "none", null, MEMBER9_DISCORD_ID);
              if (roast == null || roast.isBlank()) roast = "yuh lost again. di rift collective ashamed.";
              else roast = roast.trim();
            } catch (final Exception claudeEx) {
              logger.warn("[league-monitor] Claude failed: {}", claudeEx.getMessage());
              roast = "yuh lost again. di rift collective ashamed.";
            }
            dmTanner(jda, roast);
            logger.info("[league-monitor] DM'd Member9: {}", roast);
          }
        } catch (final Exception e) {
          logger.warn("[league-monitor] error processing match {}: {}", matchId, e.getMessage());
        }
      }

    } catch (final Exception e) {
      logger.warn("[league-monitor] poll error: {}", e.getMessage());
    }
  }


  private static String fetchPuuid() throws IOException {
    final String url = "https://americas.api.riotgames.com/riot/account/v1/accounts/by-riot-id/"
        + GAME_NAME + "/" + TAG_LINE;
    final JsonObject resp = get(url);
    final String p = resp.get("puuid").getAsString();
    logger.info("[league-monitor] resolved PUUID for {}#{}", GAME_NAME, TAG_LINE);
    return p;
  }

  private static void seedLastMatch() throws IOException {
    final List<String> matches = fetchMatchIds(1);
    if (!matches.isEmpty()) {
      lastSeenMatchId = matches.get(0);
      logger.info("[league-monitor] seeded last seen match: {}", lastSeenMatchId);
    }
  }

  private static List<String> fetchMatchIds(final int count) throws IOException {
    final String url = "https://americas.api.riotgames.com/lol/match/v5/matches/by-puuid/"
        + puuid + "/ids?start=0&count=" + count + "&type=ranked";
    final String raw = getRaw(url);
    final JsonArray arr = JsonParser.parseString(raw).getAsJsonArray();
    final List<String> ids = new ArrayList<>();
    for (final var el : arr) ids.add(el.getAsString());
    return ids;
  }

  private static boolean isLoss(final String matchId) throws IOException {
    final String url = "https://americas.api.riotgames.com/lol/match/v5/matches/" + matchId;
    final JsonObject root = get(url);
    final JsonObject info = root.getAsJsonObject("info");
    final JsonArray participants = info.getAsJsonArray("participants");

    for (final var el : participants) {
      final JsonObject p = el.getAsJsonObject();
      if (puuid.equals(p.get("puuid").getAsString())) {
        return !p.get("win").getAsBoolean();
      }
    }
    return false;
  }


  private static void dmTanner(final JDA jda, final String message) {
    jda.retrieveUserById(MEMBER9_DISCORD_ID).queue(
        user -> user.openPrivateChannel().queue(
            ch -> ch.sendMessage(message).queue(
                ok -> logger.info("[league-monitor] DM sent to Member9"),
                err -> logger.warn("[league-monitor] DM send failed: {}", err.getMessage())
            ),
            err -> logger.warn("[league-monitor] DM channel open failed: {}", err.getMessage())
        ),
        err -> logger.warn("[league-monitor] Member9 user lookup failed: {}", err.getMessage())
    );
  }


  private static JsonObject get(final String url) throws IOException {
    return JsonParser.parseString(getRaw(url)).getAsJsonObject();
  }

  private static String getRaw(final String url) throws IOException {
    final Request req = new Request.Builder()
        .url(url)
        .header("X-Riot-Token", apiKey)
        .build();
    try (final Response resp = HTTP.newCall(req).execute()) {
      if (!resp.isSuccessful()) {
        throw new IOException("HTTP " + resp.code() + " from Riot API — " + url);
      }
      return resp.body() != null ? resp.body().string() : "{}";
    }
  }
}
