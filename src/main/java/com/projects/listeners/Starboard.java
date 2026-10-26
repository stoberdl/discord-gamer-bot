package com.projects.listeners;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageReaction;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starboard: any message that reaches {@link #THRESHOLD} ⭐ reactions is reposted to the
 * {@code ·-starboard} channel as a gold embed card (username + avatar top left, see {@link #card}).
 *
 *
 * <p>State lives in {@code data/starboard.json}: forwarded message ids (so nothing posts twice) and
 * whether the backfill has finished.
 */
public final class Starboard {
  private static final Logger logger = LoggerFactory.getLogger(Starboard.class);

  public static final String STAR = "⭐";
  public static final int THRESHOLD = 2;
  public static final String CHANNEL_NAME = "·-starboard";
  /** CORE category, next to #main. Falls back to no category if it is gone. */
  private static final String CATEGORY_ID = "1494849945600000027";

  static Path storePath = Paths.get(AppPaths.PROJECT_DIR, "data", "starboard.json");
  private static final Set<String> forwarded = new LinkedHashSet<>();
  private static boolean backfillDone;
  private static boolean loaded;

  private Starboard() {}

  /** Stars on a message, counting only the ⭐ reaction (variation selector tolerated). */
  static int starCount(final List<MessageReaction> reactions) {
    if (reactions == null) {
      return 0;
    }
    int count = 0;
    for (final MessageReaction r : reactions) {
      if (isStar(r.getEmoji().getName())) {
        count += r.getCount();
      }
    }
    return count;
  }

  static boolean isStar(final String emojiName) {
    return emojiName != null && emojiName.startsWith(STAR);
  }

  private static final java.util.regex.Pattern JUMP = java.util.regex.Pattern.compile(
      "https://(?:\\w+\\.)?discord(?:app)?\\.com/channels/(\\d+)/(\\d+)/(\\d+)");

  /**
   * Channel id and message id out of the jump link in an old-style header line, or null if the
   * line is not an old starboard header.
   */
  static String[] parseOldHeader(final String content) {
    if (content == null || !content.startsWith(STAR)) {
      return null;
    }
    final java.util.regex.Matcher m = JUMP.matcher(content);
    return m.find() ? new String[] {m.group(2), m.group(3)} : null;
  }

  /** Channel id and message id out of any discord jump link in {@code text}, or null. */
  static String[] parseJump(final String text) {
    if (text == null) {
      return null;
    }
    final java.util.regex.Matcher m = JUMP.matcher(text);
    return m.find() ? new String[] {m.group(2), m.group(3)} : null;
  }

  /** The starred original a board post points at: old header text first, else the card embed. */
  static String[] boardTarget(final Message m) {
    final String[] fromText = parseJump(m.getContentRaw());
    if (fromText != null) {
      return fromText;
    }
    for (final net.dv8tion.jda.api.entities.MessageEmbed e : m.getEmbeds()) {
      if (e.getAuthor() != null && parseJump(e.getAuthor().getUrl()) != null) {
        return parseJump(e.getAuthor().getUrl());
      }
      if (parseJump(e.getUrl()) != null) {
        return parseJump(e.getUrl());
      }
    }
    return null;
  }

  
  private static void repostAll(final Guild guild, final TextChannel board) {
    final long self = guild.getJDA().getSelfUser().getIdLong();
    final java.util.TreeMap<Long, String[]> targets = new java.util.TreeMap<>();
    int deleted = 0;
    try {
      for (final Message m : board.getIterableHistory().cache(false)) {
        if (m.getAuthor().getIdLong() != self) {
          continue;
        }
        final String[] ids = m.getMessageSnapshots().isEmpty() ? boardTarget(m) : null;
        if (ids != null) {
          targets.put(Long.parseLong(ids[1]), ids);
        }
        m.delete().complete();
        deleted++;
      }
    } catch (final Exception e) {
      logger.warn("[STARBOARD] repost wipe stopped in #{}: {}", board.getName(), e.getMessage());
    }
    final java.util.TreeMap<Long, String> wanted = new java.util.TreeMap<>();
    for (final String id : forwardedIds()) {
      wanted.put(Long.parseLong(id), null);
    }
    targets.values().forEach(ids -> wanted.put(Long.parseLong(ids[1]), ids[0]));
    int posted = 0;
    for (final java.util.Map.Entry<Long, String> want : wanted.entrySet()) {
      final String msgId = String.valueOf(want.getKey());
      try {
        final Message orig = findMessage(guild, want.getValue(), msgId, board);
        if (orig == null) {
          logger.warn("[STARBOARD] original {} not found in any channel", msgId);
          continue;
        }
        sendCard(board, orig, Math.max(THRESHOLD, starCount(orig.getReactions())), true);
        posted++;
      } catch (final Exception e) {
        logger.warn("[STARBOARD] could not repost {}: {}", msgId, e.getMessage());
      }
    }
    logger.info("[STARBOARD] wiped {} board posts, reposted {} cards in #{}", deleted, posted,
        board.getName());
  }

  static synchronized List<String> forwardedIds() {
    load();
    return new ArrayList<>(forwarded);
  }

  /** The original by id: its known channel first, else every readable text channel in turn. */
  private static Message findMessage(final Guild guild, final String channelId,
      final String messageId, final TextChannel board) {
    final List<TextChannel> order = new ArrayList<>();
    if (channelId != null && guild.getTextChannelById(channelId) != null) {
      order.add(guild.getTextChannelById(channelId));
    }
    order.addAll(guild.getTextChannels());
    for (final TextChannel ch : order) {
      if (ch.getIdLong() == board.getIdLong()) {
        continue;
      }
      try {
        return ch.retrieveMessageById(messageId).complete();
      } catch (final Exception ignored) {
        // not in this channel
      }
    }
    return null;
  }

  /**
   * Claims {@code messageId} for the starboard. Returns false if it was already posted, so two
   * reactions landing at once can't double-post.
   */
  static synchronized boolean claim(final String messageId) {
    load();
    if (!forwarded.add(messageId)) {
      return false;
    }
    save();
    return true;
  }

  static synchronized void resetForTest() {
    forwarded.clear();
    backfillDone = false;
    examplePosted = false;
    reposted = false;
    loaded = false;
  }

  static synchronized boolean isForwarded(final String messageId) {
    load();
    return forwarded.contains(messageId);
  }

  
  static void onStar(final Message message) {
    if (!message.isFromGuild() || com.projects.util.ChannelNames.matches(message.getChannel().getName(), "starboard")) {
      return;
    }
    final int stars = starCount(message.getReactions());
    final boolean known = isForwarded(message.getId());
    if (!known && stars < THRESHOLD) {
      return;
    }
    final TextChannel board = ensureChannel(message.getGuild());
    if (board == null) {
      return;
    }
    if (!known && claim(message.getId())) {
      post(board, message, stars, false);
    } else if (known) {
      Thread.startVirtualThread(() -> refresh(board, message));
    }
  }

  /** Re-reads the original (latest count wins if stars land fast) and edits its board card. */
  private static void refresh(final TextChannel board, final Message stale) {
    try {
      final Message orig = stale.getChannel().retrieveMessageById(stale.getId()).complete();
      final long self = board.getJDA().getSelfUser().getIdLong();
      for (final Message post : board.getIterableHistory().cache(false)) {
        final String[] ids = post.getAuthor().getIdLong() == self ? boardTarget(post) : null;
        if (ids != null && ids[1].equals(orig.getId())) {
          editCount(post, orig);
          return;
        }
      }
      logger.warn("[STARBOARD] no board card found for {}", orig.getId());
    } catch (final Exception e) {
      logger.warn("[STARBOARD] could not refresh {}: {}", stale.getId(), e.getMessage());
    }
  }

  /** Edits a board card to the original's current star count; no-op if it already matches. */
  private static void editCount(final Message post, final Message orig) {
    final int stars = starCount(orig.getReactions());
    if (post.getEmbeds().isEmpty() || cardStars(post.getEmbeds().get(0)) == stars) {
      return;
    }
    post.editMessageEmbeds(card(orig, stars)).setAllowedMentions(List.of()).complete();
    logger.info("[STARBOARD] {} now {} stars", orig.getId(), stars);
  }

  /** Star count printed in a card's footer, or -1 if it has none. */
  static int cardStars(final net.dv8tion.jda.api.entities.MessageEmbed embed) {
    if (embed == null || embed.getFooter() == null || embed.getFooter().getText() == null) {
      return -1;
    }
    final java.util.regex.Matcher m =
        java.util.regex.Pattern.compile("(\\d+) stars?").matcher(embed.getFooter().getText());
    return m.find() ? Integer.parseInt(m.group(1)) : -1;
  }

  /** Startup pass: every card on the board gets its count re-read, catching stars added offline. */
  private static void syncCounts(final Guild guild, final TextChannel board) {
    final long self = guild.getJDA().getSelfUser().getIdLong();
    int checked = 0;
    try {
      for (final Message post : board.getIterableHistory().cache(false)) {
        final String[] ids = post.getAuthor().getIdLong() == self ? boardTarget(post) : null;
        if (ids == null) {
          continue;
        }
        final Message orig = findMessage(guild, ids[0], ids[1], board);
        if (orig != null) {
          editCount(post, orig);
          checked++;
        }
      }
    } catch (final Exception e) {
      logger.warn("[STARBOARD] count sync stopped in #{}: {}", board.getName(), e.getMessage());
    }
    logger.info("[STARBOARD] synced counts on {} cards in #{}", checked, board.getName());
  }

  /** Startup hook: makes sure the channel exists and runs the history backfill once. */
  public static void start(final JDA jda) {
    load();
    Thread.startVirtualThread(() -> postExampleOnce(jda));
    Thread.startVirtualThread(() -> {
      final boolean needRepost;
      synchronized (Starboard.class) {
        needRepost = !reposted;
      }
      for (final Guild guild : jda.getGuilds()) {
        for (final TextChannel board : com.projects.util.ChannelNames.find(guild, "starboard")) {
          if (needRepost) {
            repostAll(guild, board);
          }
          syncCounts(guild, board);
        }
      }
      synchronized (Starboard.class) {
        reposted = true;
        save();
      }
    });
    if (backfillDone) {
      return;
    }
    Thread.startVirtualThread(() -> {
      for (final Guild guild : jda.getGuilds()) {
        final TextChannel board = ensureChannel(guild);
        if (board != null) {
          backfill(guild, board);
        }
      }
      synchronized (Starboard.class) {
        backfillDone = true;
        save();
      }
    });
  }

  private static void backfill(final Guild guild, final TextChannel board) {
    final List<Message> hits = new ArrayList<>();
    for (final TextChannel ch : guild.getTextChannels()) {
      if (ch.getIdLong() == board.getIdLong()
          || !guild.getSelfMember().hasPermission(ch, Permission.VIEW_CHANNEL,
              Permission.MESSAGE_HISTORY)) {
        continue;
      }
      int scanned = 0;
      try {
        for (final Message m : ch.getIterableHistory().cache(false)) {
          scanned++;
          if (starCount(m.getReactions()) >= THRESHOLD) {
            hits.add(m);
          }
        }
      } catch (final Exception e) {
        logger.warn("[STARBOARD] backfill stopped in #{}: {}", ch.getName(), e.getMessage());
      }
      logger.info("[STARBOARD] scanned {} messages in #{}", scanned, ch.getName());
    }
    hits.sort(Comparator.comparing(Message::getTimeCreated));
    logger.info("[STARBOARD] backfill found {} starred messages", hits.size());
    for (final Message m : hits) {
      if (claim(m.getId())) {
        post(board, m, starCount(m.getReactions()), true);
      }
    }
  }

  /** Gold bar down the left of every starboard card. */
  static final int EMBED_COLOR = 0xF1C40F;

  
  static net.dv8tion.jda.api.entities.MessageEmbed card(final Message message, final int stars) {
    final net.dv8tion.jda.api.entities.User author = message.getAuthor();
    final net.dv8tion.jda.api.EmbedBuilder eb = new net.dv8tion.jda.api.EmbedBuilder()
        .setColor(EMBED_COLOR)
        .setAuthor(author.getName(), message.getJumpUrl(), author.getEffectiveAvatarUrl())
        .setTimestamp(message.getTimeCreated())
        .setFooter(STAR + " " + stars + " stars");
    String body = message.getContentRaw();
    if (body.length() > 4000) {
      body = body.substring(0, 4000) + "...";
    }
    if (!body.isBlank()) {
      eb.setDescription(body);
    }
    final String image = firstImage(message);
    if (image != null) {
      eb.setImage(image);
    }
    eb.addField("", "<#" + message.getChannel().getId() + "> - [jump to message]("
        + message.getJumpUrl() + ")", false);
    return eb.build();
  }

  /** First image attachment, else the first image inside one of the message's own embeds. */
  static String firstImage(final Message message) {
    for (final Message.Attachment a : message.getAttachments()) {
      if (a.isImage()) {
        return a.getUrl();
      }
    }
    for (final net.dv8tion.jda.api.entities.MessageEmbed e : message.getEmbeds()) {
      if (e.getImage() != null && e.getImage().getUrl() != null) {
        return e.getImage().getUrl();
      }
      if (e.getThumbnail() != null && e.getThumbnail().getUrl() != null) {
        return e.getThumbnail().getUrl();
      }
    }
    return null;
  }

  private static void post(final TextChannel board, final Message message, final int stars,
      final boolean blocking) {
    sendCard(board, message, stars, blocking);
  }

  private static void sendCard(final net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
      target, final Message message, final int stars, final boolean blocking) {
    final MessageCreateData data = new net.dv8tion.jda.api.utils.messages.MessageCreateBuilder()
        .setEmbeds(card(message, stars))
        .setAllowedMentions(List.of())
        .build();
    try {
      if (blocking) {
        target.sendMessage(data).complete();
      } else {
        target.sendMessage(data).queue(null,
            err -> logger.warn("[STARBOARD] post failed: {}", err.getMessage()));
      }
      logger.info("[STARBOARD] posted {} ({} stars)", message.getId(), stars);
    } catch (final Exception e) {
      logger.warn("[STARBOARD] could not post {}: {}", message.getId(), e.getMessage());
    }
  }

  
  static final String EXAMPLE_CHANNEL_ID = "444649911091200038";
  static final String EXAMPLE_MESSAGE_ID = "1564066027929600042";
  private static boolean examplePosted;
  private static boolean reposted;

  private static void postExampleOnce(final JDA jda) {
    synchronized (Starboard.class) {
      if (examplePosted) {
        return;
      }
    }
    final TextChannel ch = jda.getTextChannelById(EXAMPLE_CHANNEL_ID);
    if (ch == null) {
      return;
    }
    try {
      final Message m = ch.retrieveMessageById(EXAMPLE_MESSAGE_ID).complete();
      sendCard(ch, m, Math.max(THRESHOLD, starCount(m.getReactions())), true);
      synchronized (Starboard.class) {
        examplePosted = true;
        save();
      }
    } catch (final Exception e) {
      logger.warn("[STARBOARD] example post failed: {}", e.getMessage());
    }
  }

  private static synchronized TextChannel ensureChannel(final Guild guild) {
    final List<TextChannel> existing = com.projects.util.ChannelNames.find(guild, "starboard");
    if (!existing.isEmpty()) {
      return existing.get(0);
    }
    try {
      final Category core = guild.getCategoryById(CATEGORY_ID);
      final var action = core != null
          ? core.createTextChannel(CHANNEL_NAME)
          : guild.createTextChannel(CHANNEL_NAME);
      final TextChannel ch = action.setTopic(STAR + " " + THRESHOLD + "+ stars gets forwarded here")
          .complete();
      logger.info("[STARBOARD] created #{} in {}", CHANNEL_NAME, guild.getName());
      return ch;
    } catch (final Exception e) {
      logger.warn("[STARBOARD] could not create channel in {}: {}", guild.getName(), e.getMessage());
      return null;
    }
  }

  private static synchronized void load() {
    if (loaded) {
      return;
    }
    loaded = true;
    try {
      if (Files.exists(storePath)) {
        final JsonObject root = JsonParser.parseString(
            Files.readString(storePath, StandardCharsets.UTF_8)).getAsJsonObject();
        backfillDone = root.has("backfillDone") && root.get("backfillDone").getAsBoolean();
        examplePosted = root.has("examplePosted") && root.get("examplePosted").getAsBoolean();
        reposted = root.has("reposted2") && root.get("reposted2").getAsBoolean();
        if (root.has("forwarded")) {
          root.getAsJsonArray("forwarded").forEach(e -> forwarded.add(e.getAsString()));
        }
      }
    } catch (final Exception e) {
      logger.warn("[STARBOARD] could not read {}", storePath, e);
    }
  }

  private static synchronized void save() {
    try {
      Files.createDirectories(storePath.getParent());
      final JsonObject root = new JsonObject();
      root.addProperty("backfillDone", backfillDone);
      root.addProperty("examplePosted", examplePosted);
      root.addProperty("reposted2", reposted);
      final JsonArray ids = new JsonArray();
      forwarded.forEach(ids::add);
      root.add("forwarded", ids);
      Files.writeString(storePath, root.toString(), StandardCharsets.UTF_8);
    } catch (final Exception e) {
      logger.warn("[STARBOARD] could not write {}", storePath, e);
    }
  }
}
