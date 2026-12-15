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

  /** Message ids posted through {@code run_command} under each live token, in order. */
  private static final Map<String, List<String>> POSTED = new ConcurrentHashMap<>();

  /** Send slots taken per token, reserved before sending so parallel calls can't beat the cap. */
  private static final Map<String, java.util.concurrent.atomic.AtomicInteger> SENDS =
      new ConcurrentHashMap<>();

  /** The {@code run_command} actions every chatter may use; the rest stay owner-only. */
  static final java.util.Set<String> OPEN_ACTIONS =
      java.util.Set.of("send_to_channel", "react", "edit_message", "delete_message");

  /** The user/channel/permission a given token is authorized to act as. */
  public record Scope(String guildId, String channelId, String userId, boolean fullTools,
      String triggerMessageId) {}

  
  private static final ThreadLocal<String> TRIGGER = new ThreadLocal<>();

  public static void setTrigger(final String messageId) {
    if (messageId == null) {
      TRIGGER.remove();
    } else {
      TRIGGER.set(messageId);
    }
  }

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
    TOKENS.put(token, new Scope(guildId, channelId, userId, fullTools, TRIGGER.get()));
    return token;
  }

  /** Revokes a token once the claude turn that owned it is finished. */
  public static void revoke(final String token) {
    if (token != null) {
      TOKENS.remove(token);
      POSTED.remove(token);
      SENDS.remove(token);
    }
  }

  /** Ids of the messages this token's turn posted live, oldest first. Read before revoking. */
  public static List<String> postedIds(final String token) {
    final List<String> ids = token == null ? null : POSTED.get(token);
    return ids == null ? List.of() : List.copyOf(ids);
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
      final JsonObject out = dispatch(action, req, scope, token);
      // Mirror every tool use + its context to #logs (com.projects.* INFO streams there).
      logger.info("[BRIDGE] {} used tool '{}' in {} | args={} -> {}",
          userLabel(scope.userId()), action, channelLabel(scope.channelId()),
          scope.guildId() == null ? "(dm, redacted)" : argsSummary(req), resultSummary(out));
      respond(ex, 200, out);
    } catch (final Exception e) {
      logger.warn("[BRIDGE] handler error", e);
      try {
        respond(ex, 500, err(String.valueOf(e.getMessage())));
      } catch (final IOException ignored) {
        logger.debug("[BRIDGE] client gone before error reply could be sent");
      }
    }
  }

  private static JsonObject dispatch(final String action, final JsonObject req, final Scope scope,
      final String token) {
    return switch (action) {
      case "search_messages" -> searchMessages(req);
      case "fetch_message" -> fetchMessage(req, scope);
      case "channel_history" -> channelHistory(req, scope);
      case "get_image" -> getImage(req, scope);
      case "run_command" -> runCommand(req, scope, token);
      // Read-only Riot/ddragon/lolalytics lookups - safe for any scope, no key exposure.
      case "league" -> com.projects.league.LeagueTools.handle(req);
      // Read-only OverFast lookups (public OW2 profiles, keyless). Channel id lets the track
      // op post its first-time account-picker embed where the conversation is happening.
      case "overwatch" -> com.projects.overwatch.OverwatchTools.handle(req, scope.channelId());
      case "enshrouded" -> req.has("op") && "health".equalsIgnoreCase(req.get("op").getAsString().trim())
          ? com.projects.gameserver.EnshroudedTools.ownerHealth(scope.userId())
          : com.projects.gameserver.EnshroudedTools.handle(req);
      default -> err("unknown action '" + action
          + "'. available: search_messages, fetch_message, channel_history, get_image, "
          + "run_command, league, overwatch, enshrouded");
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
    final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel = com.projects.util.MsgChannels.messageChannel(jda, scope.channelId());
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
    final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel = com.projects.util.MsgChannels.messageChannel(jda, scope.channelId());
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
  private static final java.util.regex.Pattern MESSAGE_LINK = java.util.regex.Pattern.compile(
      "https?://(?:ptb\\.|canary\\.)?discord(?:app)?\\.com/channels/(\\d+)/(\\d+)/(\\d+)");

  /** {guildId, channelId, messageId} of a Discord message link, or null if it is not one. */
  static String[] parseMessageLink(final String url) {
    if (url == null) {
      return null;
    }
    final java.util.regex.Matcher m = MESSAGE_LINK.matcher(url.trim());
    return m.find() ? new String[] {m.group(1), m.group(2), m.group(3)} : null;
  }

  private static JsonObject getImage(final JsonObject req, final Scope scope) {
    String url = req.has("url") ? req.get("url").getAsString().trim() : null;
    String channelId = scope.channelId();
    final String[] link = parseMessageLink(url != null && !url.isEmpty() ? url
        : (req.has("message_id") ? req.get("message_id").getAsString() : null));
    if (link != null) {
      if (scope.guildId() != null && !scope.guildId().equals(link[0])) {
        return err("that message link is from another server");
      }
      final net.dv8tion.jda.api.entities.channel.middleman.GuildChannel gc = jda.getGuildChannelById(link[1]);
      if (gc == null) {
        return err("channel " + link[1] + " not visible to the bot");
      }
      try {
        final net.dv8tion.jda.api.entities.Member asker = gc.getGuild().retrieveMemberById(scope.userId()).complete();
        if (asker == null || !asker.hasAccess(gc)) {
          return err("you cannot see channel " + link[1] + ", so neither can this tool");
        }
        if (!asker.hasPermission(gc, net.dv8tion.jda.api.Permission.MESSAGE_HISTORY)) {
          return err("[text kept private]" + link[1]
              + ", so neither can this tool");
        }
      } catch (final Exception e) {
        return err("could not check your access to channel " + link[1] + ": " + e.getMessage());
      }
      channelId = link[1];
      req.addProperty("message_id", link[2]);
      url = null;
    }
    if (url == null || url.isEmpty()) {
      final String messageId = req.has("message_id") ? req.get("message_id").getAsString().trim() : "";
      if (messageId.isEmpty()) {
        return err("get_image needs a 'message_id' or a direct 'url'");
      }
      final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel = com.projects.util.MsgChannels.messageChannel(jda, channelId);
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
    final DiscordCommandExecutor.ImageDownload dl = DiscordCommandExecutor.downloadImage(url);
    if (dl.file() == null) {
      return err("image download failed: " + dl.error());
    }
    final JsonObject out = ok();
    out.addProperty("path", dl.file().getAbsolutePath());
    out.addProperty("note", "read this file to view the image");
    return out;
  }

  /**
   * Runs any of the existing %%CMD actions through {@link DiscordCommandExecutor} and returns the
   * outcome, making the whole command set an iterable toolbox: Claude can run one, read the result,
   * and run more until satisfied. Media the action produces (gifs/embeds/images) is posted to the
   * scope channel; the status text comes back to Claude as tool output.
   */
  private static JsonObject runCommand(final JsonObject req, final Scope scope,
      final String token) {
    if (!req.has("command") || !req.get("command").isJsonObject()) {
      return err("run_command needs a 'command' object, e.g. {\"action\":\"react\",\"emoji\":\"🔥\",...}");
    }
    if (jda == null) {
      return err("discord connection unavailable");
    }
    final JsonObject cmd = req.getAsJsonObject("command");
    // The command is re-run as %%CMD text, so a "%%" inside any value could smuggle a second,
    // unchecked command past the allowlist and the cap below. Refuse it outright.
    if (cmd.toString().contains("%%")) {
      return err("command values may not contain '%%'");
    }
    final String act = cmd.has("action") ? cmd.get("action").getAsString() : "";
    // Owner: everything. AI_TOOLS_FULL: every Discord action too ("full perms except writing
    // code" - rebuild/start_coding_session stay owner-only inside the executor via canCode).
    // Everyone else: the post actions only.
    final boolean crew = scope.fullTools()
        || com.projects.botconfig.AiConfig.canUseShell(scope.userId());
    if (!crew && !OPEN_ACTIONS.contains(act)) {
      return err("'" + act + "' needs full-tools permission; open to everyone: " + OPEN_ACTIONS);
    }
    if ("send_to_channel".equals(act)) {
      if (jda.retrieveUserById(scope.userId()).complete().isBot()) {
        return err("bot-invoked turns can't post live; just reply");
      }
      if (!scope.fullTools() && SENDS.computeIfAbsent(token,
          k -> new java.util.concurrent.atomic.AtomicInteger()).incrementAndGet()
          > PostGuard.MAX_POSTS_PER_TURN) {
        return err("post limit reached (" + PostGuard.MAX_POSTS_PER_TURN + " per turn)");
      }
    }
    try {
      net.dv8tion.jda.api.entities.Member member = null;
      if (scope.guildId() != null) {
        final var guild = jda.getGuildById(scope.guildId());
        if (guild != null) {
          member = guild.retrieveMemberById(scope.userId()).complete();
        }
      }
      final DiscordCommandExecutor.Result result = DiscordCommandExecutor.parseAndExecute(
          "%%CMD" + cmd + "%%", jda, scope.channelId(), member, scope.triggerMessageId(),
          scope.userId());
      // A refused/failed send gives its reserved slot back.
      if ("send_to_channel".equals(act) && result.postedIds().isEmpty() && SENDS.containsKey(token)) {
        SENDS.get(token).decrementAndGet();
      }
      // A send that finished after the turn ended (token revoked) must not resurrect the entry.
      if (!result.postedIds().isEmpty() && TOKENS.containsKey(token)) {
        POSTED.computeIfAbsent(token, k -> new java.util.concurrent.CopyOnWriteArrayList<>())
            .addAll(result.postedIds());
      }

      // Post any media the action produced to the invoking channel.
      final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel channel = com.projects.util.MsgChannels.messageChannel(jda, scope.channelId());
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
      if (!result.postedIds().isEmpty()) {
        final JsonArray ids = new JsonArray();
        result.postedIds().forEach(ids::add);
        out.add("message_ids", ids);
      }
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
      final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel c = com.projects.util.MsgChannels.messageChannel(jda, channelId);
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
