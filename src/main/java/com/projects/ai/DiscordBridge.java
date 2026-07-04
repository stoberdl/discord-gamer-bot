package com.projects.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Live bridge between the bot (which holds the Discord/JDA connection) and the separate {@code claude}
 * CLI process that answers @-mentions. The claude process cannot touch Discord on its own; it reaches
 * back through this loopback HTTP endpoint via the {@code scripts/discord} helper (invoked from its
 * Bash tool), so Claude can search history, fetch messages, download images, and act — re-running
 * commands agentically within one invocation until it's satisfied.
 *
 * <p>Every claude invocation is handed a short-lived token bound server-side to the invoking user +
 * channel + permission level, so Claude cannot escalate by forging identity — it only ever holds its
 * own token, and the token is revoked when the turn ends.
 */
public final class DiscordBridge {
  private static final Logger logger = LoggerFactory.getLogger(DiscordBridge.class);
  private static final String LOG_DIR =
      com.projects.botconfig.AppPaths.PROJECT_DIR + "/logs/conversations";

  private static volatile JDA jda;
  private static volatile String baseUrl;
  private static HttpServer server;

  private static final Map<String, Scope> TOKENS = new ConcurrentHashMap<>();

  /** The user/channel/permission a given token is authorized to act as. */
  public record Scope(String guildId, String channelId, String userId, boolean fullTools) {}

  private DiscordBridge() {}

  /** Starts the loopback HTTP server once, holding the shared JDA instance. Call after awaitReady(). */
  public static synchronized void start(final JDA jdaInstance) {
    jda = jdaInstance;
    if (server != null) {
      return;
    }
    try {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.createContext("/tool", DiscordBridge::handle);
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      server.start();
      baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/tool";
      logger.info("[BRIDGE] Discord tool bridge listening on {}", baseUrl);
    } catch (final IOException e) {
      logger.error("[BRIDGE] failed to start Discord tool bridge", e);
    }
  }

  /** The loopback URL the helper posts to, or null if the bridge failed to start. */
  public static String baseUrl() {
    return baseUrl;
  }

  /** Issues a one-time token bound to this invocation's scope. Returns null if the bridge is down. */
  public static String issueToken(final String guildId, final String channelId,
      final String userId, final boolean fullTools) {
    if (baseUrl == null) {
      return null;
    }
    final String token = UUID.randomUUID().toString().replace("-", "");
    TOKENS.put(token, new Scope(guildId, channelId, userId, fullTools));
    return token;
  }

  /** Revokes a token once the claude turn that owned it is finished. */
  public static void revoke(final String token) {
    if (token != null) {
      TOKENS.remove(token);
    }
  }

  private static void handle(final HttpExchange ex) {
    try {
      if (!"POST".equals(ex.getRequestMethod())) {
        respond(ex, 405, err("POST only"));
        return;
      }
      final String token = ex.getRequestHeaders().getFirst("X-Bridge-Token");
      final Scope scope = token == null ? null : TOKENS.get(token);
      if (scope == null) {
        respond(ex, 401, err("invalid or expired bridge token"));
        return;
      }
      final String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      final JsonObject req = JsonParser.parseString(body.isBlank() ? "{}" : body).getAsJsonObject();
      final String action = req.has("action") ? req.get("action").getAsString() : "";
      final JsonObject out = dispatch(action, req, scope);
      // Mirror every tool use + its context to #logs (com.projects.* INFO streams there).
      logger.info("[BRIDGE] {} used tool '{}' in {} | args={} -> {}",
          userLabel(scope.userId()), action, channelLabel(scope.channelId()),
          argsSummary(req), resultSummary(out));
      respond(ex, 200, out);
    } catch (final Exception e) {
      logger.warn("[BRIDGE] handler error: {}", e.getMessage());
      try {
        respond(ex, 500, err(String.valueOf(e.getMessage())));
      } catch (final IOException ignored) {
      }
    }
  }

  private static JsonObject dispatch(final String action, final JsonObject req, final Scope scope) {
    return switch (action) {
      case "search_messages" -> searchMessages(req);
      case "fetch_message" -> fetchMessage(req, scope);
      case "channel_history" -> channelHistory(req, scope);
      case "get_image" -> getImage(req, scope);
      case "run_command" -> runCommand(req, scope);
      // Read-only Riot/ddragon/lolalytics lookups - safe for any scope, no key exposure.
      case "league" -> com.projects.league.LeagueTools.handle(req);
      case "destiny" -> com.projects.destiny.DestinyTools.handle(req);
      // Read-only OverFast lookups (public OW2 profiles, keyless). Channel id lets the track
      // op post its first-time account-picker embed where the conversation is happening.
      case "overwatch" -> com.projects.overwatch.OverwatchTools.handle(req, scope.channelId());
      default -> err("unknown action '" + action
          + "'. available: search_messages, fetch_message, channel_history, get_image, "
          + "run_command, league, destiny, overwatch");
    };
  }

  // --- read actions -------------------------------------------------------

  /** Case-insensitive scan of the recent on-disk conversation logs for a text query. */
  private static JsonObject searchMessages(final JsonObject req) {
    final String query = req.has("query") ? req.get("query").getAsString().trim() : "";
    if (query.isEmpty()) {
      return err("search_messages needs a 'query'");
    }
    final int limit = req.has("limit") ? Math.min(req.get("limit").getAsInt(), 50) : 20;
    final String needle = query.toLowerCase();
    final JsonArray matches = new JsonArray();
    try {
      final Path dir = Paths.get(LOG_DIR);
      if (Files.isDirectory(dir)) {
        // newest log files first, scan up to the last week
        final List<Path> files;
        try (var stream = Files.list(dir)) {
          files = stream.filter(p -> p.getFileName().toString().endsWith(".md"))
              .sorted(java.util.Comparator.reverseOrder())
              .limit(7)
              .toList();
        }
        for (final Path f : files) {
          if (matches.size() >= limit) {
            break;
          }
          for (final String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            if (line.toLowerCase().contains(needle)) {
              matches.add(line.length() > 400 ? line.substring(0, 400) + "..." : line);
              if (matches.size() >= limit) {
                break;
              }
            }
          }
        }
      }
    } catch (final IOException e) {
      return err("log search failed: " + e.getMessage());
    }
    final JsonObject out = ok();
    out.addProperty("count", matches.size());
    out.add("matches", matches);
    if (matches.isEmpty()) {
      out.addProperty("note", "no matches in the last week of logs");
    }
    return out;
  }

  /** Fetches a specific message by id: first from the on-disk logs, then live from the scope channel. */
  private static JsonObject fetchMessage(final JsonObject req, final Scope scope) {
    final String messageId = req.has("message_id") ? req.get("message_id").getAsString().trim() : "";
    if (messageId.isEmpty()) {
      return err("fetch_message needs a 'message_id'");
    }
    final String logged = ConversationLogger.findMessageById(messageId);
    if (logged != null) {
      final JsonObject out = ok();
      out.addProperty("source", "log");
      out.addProperty("content", logged);
      return out;
    }
    final TextChannel channel = jda == null ? null : jda.getTextChannelById(scope.channelId());
    if (channel == null) {
      return err("message not in logs and channel unavailable for live fetch");
    }
    try {
      final Message msg = channel.retrieveMessageById(messageId).complete();
      if (msg == null) {
        return err("message " + messageId + " not found");
      }
      final JsonObject out = ok();
      out.addProperty("source", "live");
      out.addProperty("author", msg.getAuthor().getName());
      out.addProperty("content", msg.getContentRaw());
      out.add("attachments", attachmentUrls(msg));
      return out;
    } catch (final Exception e) {
      return err("live fetch failed: " + e.getMessage());
    }
  }

  /** Returns the last N messages of the invoking channel (text + attachment URLs). */
  private static JsonObject channelHistory(final JsonObject req, final Scope scope) {
    final int limit = req.has("limit") ? Math.min(req.get("limit").getAsInt(), 50) : 20;
    final TextChannel channel = jda == null ? null : jda.getTextChannelById(scope.channelId());
    if (channel == null) {
      return err("channel unavailable");
    }
    try {
      final List<Message> history = channel.getHistory().retrievePast(limit).complete();
      final JsonArray arr = new JsonArray();
      // chronological (oldest first) reads more naturally for the model
      for (int i = history.size() - 1; i >= 0; i--) {
        final Message msg = history.get(i);
        final JsonObject m = new JsonObject();
        m.addProperty("id", msg.getId());
        m.addProperty("author", msg.getAuthor().getName());
        m.addProperty("content", msg.getContentRaw());
        final JsonArray atts = attachmentUrls(msg);
        if (!atts.isEmpty()) {
          m.add("attachments", atts);
        }
        arr.add(m);
      }
      final JsonObject out = ok();
      out.addProperty("count", arr.size());
      out.add("messages", arr);
      return out;
    } catch (final Exception e) {
      return err("history fetch failed: " + e.getMessage());
    }
  }

  /**
   * Downloads an image so Claude can Read it as vision input. Accepts either a {@code message_id}
   * (fetches the message live and takes its first image attachment / embed image) or a direct
   * {@code url}. Returns the local temp-file path.
   */
  private static JsonObject getImage(final JsonObject req, final Scope scope) {
    String url = req.has("url") ? req.get("url").getAsString().trim() : null;
    if (url == null || url.isEmpty()) {
      final String messageId = req.has("message_id") ? req.get("message_id").getAsString().trim() : "";
      if (messageId.isEmpty()) {
        return err("get_image needs a 'message_id' or a direct 'url'");
      }
      final TextChannel channel = jda == null ? null : jda.getTextChannelById(scope.channelId());
      if (channel == null) {
        return err("channel unavailable");
      }
      try {
        final Message msg = channel.retrieveMessageById(messageId).complete();
        url = msg.getAttachments().stream()
            .filter(a -> {
              final String ct = a.getContentType();
              return ct != null && ct.startsWith("image/");
            })
            .map(Message.Attachment::getUrl)
            .findFirst()
            .orElse(null);
        if (url == null && !msg.getEmbeds().isEmpty()
            && msg.getEmbeds().get(0).getImage() != null) {
          url = msg.getEmbeds().get(0).getImage().getUrl();
        }
        if (url == null) {
          return err("message " + messageId + " has no image attachment or embed image");
        }
      } catch (final Exception e) {
        return err("could not fetch message " + messageId + ": " + e.getMessage());
      }
    }
    try {
      final String lower = url.toLowerCase();
      final String ext = lower.contains(".png") ? ".png"
          : lower.contains(".gif") ? ".gif"
          : lower.contains(".webp") ? ".webp" : ".jpg";
      final Path tmp = Files.createTempFile("bridge_img_", ext);
      final java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
      final java.net.http.HttpRequest httpReq = java.net.http.HttpRequest.newBuilder()
          .uri(java.net.URI.create(url))
          .header("User-Agent", "Mozilla/5.0 (compatible; DiscordBot)")
          .build();
      final var resp = client.send(httpReq, java.net.http.HttpResponse.BodyHandlers.ofFile(tmp));
      if (resp.statusCode() >= 400) {
        Files.deleteIfExists(tmp);
        return err("image download failed with HTTP " + resp.statusCode());
      }
      final JsonObject out = ok();
      out.addProperty("path", tmp.toAbsolutePath().toString());
      out.addProperty("note", "read this file to view the image");
      return out;
    } catch (final Exception e) {
      return err("image download failed: " + e.getMessage());
    }
  }

  /**
   * Runs any of the existing %%CMD actions through {@link DiscordCommandExecutor} and returns the
   * outcome, making the whole command set an iterable toolbox: Claude can run one, read the result,
   * and run more until satisfied. Media the action produces (gifs/embeds/images) is posted to the
   * scope channel; the status text comes back to Claude as tool output.
   */
  private static JsonObject runCommand(final JsonObject req, final Scope scope) {
    if (!scope.fullTools()) {
      return err("[text kept private]");
    }
    if (!req.has("command") || !req.get("command").isJsonObject()) {
      return err("run_command needs a 'command' object, e.g. {\"action\":\"react\",\"emoji\":\"🔥\",...}");
    }
    if (jda == null) {
      return err("discord connection unavailable");
    }
    final JsonObject cmd = req.getAsJsonObject("command");
    try {
      net.dv8tion.jda.api.entities.Member member = null;
      if (scope.guildId() != null) {
        final var guild = jda.getGuildById(scope.guildId());
        if (guild != null) {
          member = guild.retrieveMemberById(scope.userId()).complete();
        }
      }
      final DiscordCommandExecutor.Result result = DiscordCommandExecutor.parseAndExecute(
          "%%CMD" + cmd + "%%", jda, scope.channelId(), member, null);

      // Post any media the action produced to the invoking channel.
      final TextChannel channel = jda.getTextChannelById(scope.channelId());
      int posted = 0;
      if (channel != null) {
        for (final String gifUrl : result.gifUrls()) {
          channel.sendMessage(gifUrl).queue();
          posted++;
        }
        if (!result.embeds().isEmpty()) {
          channel.sendMessageEmbeds(result.embeds()).queue();
          posted += result.embeds().size();
        }
        for (final String imagePath : result.imagePaths()) {
          final java.io.File imageFile = new java.io.File(imagePath);
          if (imageFile.exists()) {
            channel.sendFiles(net.dv8tion.jda.api.utils.FileUpload.fromData(imageFile, imageFile.getName()))
                .queue(m -> imageFile.delete());
            posted++;
          }
        }
      }
      final JsonObject out = ok();
      final String text = result.text() == null ? "" : result.text().trim();
      out.addProperty("result", text.isEmpty() ? "(no status text)" : text);
      if (posted > 0) {
        out.addProperty("posted_media", posted);
      }
      return out;
    } catch (final Exception e) {
      return err("command failed: " + e.getMessage());
    }
  }

  // --- helpers ------------------------------------------------------------

  /** Human-readable user label for #logs (falls back to the raw id if not cached). */
  private static String userLabel(final String userId) {
    if (jda != null && userId != null) {
      final var u = jda.getUserById(userId);
      if (u != null) {
        return u.getName() + " (" + userId + ")";
      }
    }
    return "user " + userId;
  }

  /** Human-readable channel label for #logs (falls back to the raw id). */
  private static String channelLabel(final String channelId) {
    if (jda != null && channelId != null) {
      final TextChannel c = jda.getTextChannelById(channelId);
      if (c != null) {
        return "#" + c.getName();
      }
    }
    return "channel " + channelId;
  }

  /** Compact one-line summary of the tool's input args (everything but "action") for the log. */
  private static String argsSummary(final JsonObject req) {
    final JsonObject copy = req.deepCopy();
    copy.remove("action");
    final String s = copy.toString();
    return s.length() > 300 ? s.substring(0, 300) + "..." : s;
  }

  /** Compact one-line summary of the tool's outcome for the log. */
  private static String resultSummary(final JsonObject out) {
    if (out.has("ok") && !out.get("ok").getAsBoolean()) {
      return "error: " + (out.has("error") ? out.get("error").getAsString() : "unknown");
    }
    if (out.has("count")) {
      return "ok (count=" + out.get("count").getAsInt() + ")";
    }
    if (out.has("source")) {
      return "ok (source=" + out.get("source").getAsString() + ")";
    }
    return "ok";
  }

  private static JsonArray attachmentUrls(final Message msg) {
    final JsonArray atts = new JsonArray();
    for (final Message.Attachment a : msg.getAttachments()) {
      final JsonObject o = new JsonObject();
      o.addProperty("filename", a.getFileName());
      o.addProperty("url", a.getUrl());
      atts.add(o);
    }
    return atts;
  }

  private static JsonObject ok() {
    final JsonObject o = new JsonObject();
    o.addProperty("ok", true);
    return o;
  }

  private static JsonObject err(final String message) {
    final JsonObject o = new JsonObject();
    o.addProperty("ok", false);
    o.addProperty("error", message);
    return o;
  }

  private static void respond(final HttpExchange ex, final int status, final JsonObject body)
      throws IOException {
    final byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().add("Content-Type", "application/json");
    ex.sendResponseHeaders(status, bytes.length);
    try (var os = ex.getResponseBody()) {
      os.write(bytes);
    }
  }
}
