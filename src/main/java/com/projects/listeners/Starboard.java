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

  
  static String header(final Message message, final int stars) {
    final net.dv8tion.jda.api.entities.Member member = message.getMember();
    final String name =
        member != null ? member.getEffectiveName() : message.getAuthor().getEffectiveName();
    return STAR + " **" + stars + "** - " + name + " in <#"
        + message.getChannel().getId() + "> - " + message.getJumpUrl();
  }

  private static final java.util.regex.Pattern MENTION =
      java.util.regex.Pattern.compile("<@!?(\\d+)>");

  
  static String unmention(final String content,
      final java.util.function.Function<String, String> nameOf) {
    final java.util.regex.Matcher m = MENTION.matcher(content);
    final StringBuilder out = new StringBuilder();
    while (m.find()) {
      final String name = nameOf.apply(m.group(1));
      m.appendReplacement(out,
          java.util.regex.Matcher.quoteReplacement(name != null ? name : "someone"));
    }
    m.appendTail(out);
    return out.toString();
  }

  
  private static void fixOldHeaders(final Guild guild, final TextChannel board) {
    int fixed = 0;
    try {
      for (final Message m : board.getIterableHistory().cache(false)) {
        final String content = m.getContentRaw();
        if (m.getAuthor().getIdLong() != guild.getJDA().getSelfUser().getIdLong()
            || !content.startsWith(STAR) || !MENTION.matcher(content).find()) {
          continue;
        }
        final String updated = unmention(content, id -> {
          final net.dv8tion.jda.api.entities.Member mem = guild.getMemberById(id);
          if (mem != null) {
            return mem.getEffectiveName();
          }
          try {
            return guild.getJDA().retrieveUserById(id).complete().getEffectiveName();
          } catch (final Exception e) {
            return null;
          }
        });
        m.editMessage(updated).setAllowedMentions(List.of()).complete();
        fixed++;
      }
    } catch (final Exception e) {
      logger.warn("[STARBOARD] header fix stopped in #{}: {}", board.getName(), e.getMessage());
    }
    logger.info("[STARBOARD] rewrote {} old @ headers in #{}", fixed, board.getName());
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
    loaded = false;
  }

  
  static void onStar(final Message message) {
    if (!message.isFromGuild() || com.projects.util.ChannelNames.matches(message.getChannel().getName(), "starboard")) {
      return;
    }
    final int stars = starCount(message.getReactions());
    if (stars < THRESHOLD) {
      return;
    }
    final TextChannel board = ensureChannel(message.getGuild());
    if (board != null && claim(message.getId())) {
      post(board, message, stars, false);
    }
  }

  /** Startup hook: makes sure the channel exists and runs the history backfill once. */
  public static void start(final JDA jda) {
    load();
    Thread.startVirtualThread(() -> {
      for (final Guild guild : jda.getGuilds()) {
        for (final TextChannel board : com.projects.util.ChannelNames.find(guild, "starboard")) {
          fixOldHeaders(guild, board);
        }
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

  private static void post(final TextChannel board, final Message message, final int stars,
      final boolean blocking) {
    final MessageCreateData head = new net.dv8tion.jda.api.utils.messages.MessageCreateBuilder()
        .setContent(header(message, stars))
        .setAllowedMentions(List.of())
        .setSuppressEmbeds(true)
        .build();
    try {
      if (blocking) {
        board.sendMessage(head).complete();
        message.forwardTo(board).complete();
      } else {
        board.sendMessage(head).queue(ok -> message.forwardTo(board).queue(null,
            err -> logger.warn("[STARBOARD] forward failed: {}", err.getMessage())));
      }
      logger.info("[STARBOARD] posted {} ({} stars)", message.getId(), stars);
    } catch (final Exception e) {
      logger.warn("[STARBOARD] could not post {}: {}", message.getId(), e.getMessage());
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
      final JsonArray ids = new JsonArray();
      forwarded.forEach(ids::add);
      root.add("forwarded", ids);
      Files.writeString(storePath, root.toString(), StandardCharsets.UTF_8);
    } catch (final Exception e) {
      logger.warn("[STARBOARD] could not write {}", storePath, e);
    }
  }
}
