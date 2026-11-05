package com.projects.wow;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.botconfig.AppPaths;
import java.awt.Color;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class WowForeverRoster {
  private static final Logger logger = LoggerFactory.getLogger(WowForeverRoster.class);
  static final String CHANNEL_ID = "1514781278208000036";
  static final String CHANNEL_NAME = "wow-forever";
  private static final Path ROSTER_FILE =
      Path.of(AppPaths.PROJECT_DIR, "data", "wow_forever_roster.json");
  private static final Path STATE_FILE =
      Path.of(AppPaths.PROJECT_DIR, "logs", "wow_forever_post.json");
  private static final Gson GSON = new Gson();

  private static ScheduledExecutorService scheduler;
  private static volatile JDA jdaRef;
  private static String messageId;
  private static String channelId;

  /** One owner and the character names they listed, in order. */
  record Owner(String owner, List<String> characters) {}

  /** What the API said about one character. {@code visible=false} means a 404 so far. */
  record Char(String name, boolean visible, int level, String cls, String race, String spec,
      int specId, int itemLevel, long lastLoginMs) {
    static Char unseen(final String name) {
      return new Char(name, false, 0, null, null, null, 0, 0, 0);
    }
  }

  private WowForeverRoster() {}

  public static synchronized void start(final JDA jda) {
    if (scheduler != null) return;
    jdaRef = jda;
    loadState();
    scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
      final Thread t = new Thread(r, "wow-forever-roster");
      t.setDaemon(true);
      return t;
    });
    scheduler.scheduleWithFixedDelay(() -> safeRun(false), 60, 3600, TimeUnit.SECONDS);
    logger.info("WoW Forever roster started");
  }

  /** /wow: refresh, post a fresh copy at the bottom, pin it, delete the old one. */
  public static CompletableFuture<String> repost() {
    final CompletableFuture<String> done = new CompletableFuture<>();
    final ScheduledExecutorService s = scheduler;
    if (s == null) {
      done.complete("Roster is not running yet, try again in a minute.");
      return done;
    }
    s.execute(() -> done.complete(safeRun(true)));
    return done;
  }

  private static String safeRun(final boolean fresh) {
    try {
      return run(fresh);
    } catch (final RuntimeException e) {
      logger.error("WoW Forever roster update failed", e);
      return "Roster update failed: " + e.getMessage();
    }
  }

  private static String run(final boolean fresh) {
    final JDA jda = jdaRef;
    final GuildMessageChannel channel = findChannel(jda);
    if (channel == null) {
      logger.warn("WoW Forever roster: no #{} channel", CHANNEL_NAME);
      return "No #" + CHANNEL_NAME + " channel found.";
    }
    final List<Owner> owners = loadRoster();
    final Map<String, List<Char>> chars = new HashMap<>();
    for (final Owner o : owners) {
      final List<Char> list = new ArrayList<>();
      for (final String name : o.characters()) {
        list.add(fetch(name));
      }
      chars.put(o.owner(), list);
    }
    final Map<String, String> emojis = emojis(jda, chars);
    final MessageEmbed embed = buildEmbed(owners, chars, emojis, Instant.now());
    if (!fresh && messageId != null && channel.getId().equals(channelId)) {
      try {
        channel.editMessageEmbedsById(messageId, embed).complete();
        return "Roster updated.";
      } catch (final RuntimeException e) {
        logger.info("WoW Forever roster edit failed ({}), posting fresh", e.toString());
      }
    }
    final String oldMessage = messageId;
    final String oldChannel = channelId;
    final var msg = channel.sendMessageEmbeds(embed).complete();
    messageId = msg.getId();
    channelId = channel.getId();
    saveState();
    msg.pin().queue(ok -> {}, e -> logger.warn("WoW Forever pin failed: {}", e.toString()));
    if (oldMessage != null && oldChannel != null) {
      final GuildMessageChannel old = jda.getChannelById(GuildMessageChannel.class, oldChannel);
      if (old != null) old.deleteMessageById(oldMessage).queue(ok -> {}, e -> {});
    }
    return "Roster reposted in <#" + channelId + "> and pinned.";
  }

  private static Char fetch(final String name) {
    final String slug = WowForeverApi.slug(name);
    try {
      final Optional<JsonObject> profile = WowForeverApi.profile(slug);
      if (profile.isEmpty()) return Char.unseen(name);
      final JsonObject specs = WowForeverApi.specializations(slug).orElse(null);
      return parse(name, profile.get(), specs);
    } catch (final IOException e) {
      logger.warn("WoW Forever lookup {} failed: {}", slug, e.getMessage());
      return Char.unseen(name);
    }
  }

  
  static Char parse(final String fallbackName, final JsonObject p, final JsonObject specs) {
    final String first = str(p, "name");
    final String surname = str(p, "surname");
    final String name = first == null ? fallbackName
        : surname == null || surname.isBlank() ? first : first + " " + surname;
    final int[] specId = {0};
    final String spec = activeSpec(specs, specId);
    return new Char(name, true, num(p, "level"), nested(p, "character_class"), nested(p, "race"),
        spec, specId[0], num(p, "equipped_item_level"),
        p.has("last_login_timestamp") ? p.get("last_login_timestamp").getAsLong() : 0);
  }

  /**
   * The active talent tree with the most spent points, or null when nothing is spent (low levels).
   * {@code idOut[0]} gets its specialization id.
   */
  static String activeSpec(final JsonObject specs, final int[] idOut) {
    if (specs == null || !specs.has("specialization_groups")) return null;
    String best = null;
    int bestPoints = 0;
    for (final JsonElement g : specs.getAsJsonArray("specialization_groups")) {
      final JsonObject group = g.getAsJsonObject();
      if (group.has("is_active") && !group.get("is_active").getAsBoolean()) continue;
      if (!group.has("specializations")) continue;
      for (final JsonElement s : group.getAsJsonArray("specializations")) {
        final JsonObject o = s.getAsJsonObject();
        final int pts = num(o, "spent_points");
        if (pts > bestPoints && o.has("specialization")) {
          bestPoints = pts;
          best = o.getAsJsonObject("specialization").get("name").getAsString();
          idOut[0] = o.getAsJsonObject("specialization").get("id").getAsInt();
        }
      }
    }
    return best;
  }

  /** "Feral Combat" -> "Feral", "Beast Mastery" stays. Short name used in the text line. */
  static String shortSpec(final String spec) {
    return spec == null ? null : spec.replaceFirst("(?i)\\s+combat$", "");
  }

  static String emojiName(final String s) {
    return "wow_" + s.toLowerCase().replaceAll("[^a-z0-9]", "");
  }

  static String specEmojiName(final String spec) {
    return emojiName(shortSpec(spec));
  }

  // Discord ansi code blocks only have 8 colours, so these approximate the class colours.
  // Colour shows on desktop/web; mobile renders the text plain.
  static String ansiColor(final String cls) {
    if (cls == null) return "0;37";
    return switch (cls.toLowerCase()) {
      case "warrior" -> "0;33";
      case "rogue" -> "1;33";
      case "paladin" -> "0;35";
      case "warlock" -> "1;35";
      case "hunter" -> "0;32";
      case "druid" -> "0;31";
      case "mage" -> "0;36";
      case "shaman" -> "0;34";
      case "priest" -> "1;37";
      default -> "0;37";
    };
  }

  /** The coloured "Lv 10 Feral Druid" line plus grey item level, as an ansi code block. */
  static String classBlock(final Char c) {
    final String spec = shortSpec(c.spec());
    final String text = "Lv " + c.level() + " " + (spec == null ? "" : spec + " ")
        + (c.cls() == null ? "?" : c.cls());
    return "```ansi\n\u001b[" + ansiColor(c.cls()) + "m" + text + "\u001b[0m"
        + "\u001b[0;30m · ilvl " + c.itemLevel() + "\u001b[0m\n```";
  }

  static MessageEmbed buildEmbed(final List<Owner> owners, final Map<String, List<Char>> chars,
      final Map<String, String> emojis, final Instant now) {
    final EmbedBuilder eb = new EmbedBuilder()
        .setTitle("WoW Forever Roster")
        .setColor(new Color(0xC79C6E))
        .setDescription("Grouped by owner. Updates hourly, `/wow` moves it down · last <t:"
            + now.getEpochSecond() + ":R>");
    for (final Owner o : owners) {
      final List<Char> list = new ArrayList<>(chars.getOrDefault(o.owner(), List.of()));
      list.sort(Comparator.comparing((Char c) -> !c.visible())
          .thenComparing(Comparator.comparingInt(Char::level).reversed()));
      final StringBuilder sb = new StringBuilder();
      for (final Char c : list) {
        if (!c.visible()) {
          sb.append("❔ **").append(c.name()).append("** · not visible yet\n");
          continue;
        }
        final String icon = c.spec() != null && emojis.containsKey(specEmojiName(c.spec()))
            ? emojis.get(specEmojiName(c.spec()))
            : emojis.getOrDefault(c.cls() == null ? "" : emojiName(c.cls()), "❔");
        final String race = emojis.getOrDefault(c.race() == null ? "" : emojiName(c.race()), "❔");
        sb.append(icon).append(race).append(" **").append(c.name()).append("**");
        if (c.lastLoginMs() > 0) sb.append(" · seen <t:").append(c.lastLoginMs() / 1000).append(":R>");
        sb.append('\n').append(classBlock(c)).append('\n');
      }
      String value = sb.toString().strip();
      if (value.isEmpty()) value = "no characters";
      if (value.length() > 1024) value = value.substring(0, 1020) + "...";
      eb.addField(o.owner(), value, false);
    }
    return eb.build();
  }

  /** name -> mention for the bot's app emojis; uploads a missing spec icon on the way. */
  private static Map<String, String> emojis(final JDA jda, final Map<String, List<Char>> chars) {
    final Map<String, String> out = new HashMap<>();
    try {
      jda.retrieveApplicationEmojis().complete()
          .forEach(e -> out.put(e.getName().toLowerCase(), e.getAsMention()));
    } catch (final RuntimeException e) {
      logger.warn("WoW Forever: listing app emojis failed: {}", e.toString());
      return out;
    }
    for (final List<Char> list : chars.values()) {
      for (final Char c : list) {
        if (c.spec() == null || c.specId() == 0) continue;
        final String name = specEmojiName(c.spec());
        if (out.containsKey(name)) continue;
        try {
          final Optional<String> url = WowForeverApi.specIconUrl(c.specId());
          if (url.isEmpty()) continue;
          final var emoji = jda.createApplicationEmoji(name,
              Icon.from(WowForeverApi.download(url.get()))).complete();
          out.put(name, emoji.getAsMention());
          logger.info("WoW Forever: uploaded spec emoji {}", name);
        } catch (final IOException | RuntimeException e) {
          logger.warn("WoW Forever: spec emoji {} upload failed: {}", name, e.toString());
        }
      }
    }
    return out;
  }

  static List<Owner> parseRoster(final String json) {
    final List<Owner> out = new ArrayList<>();
    final JsonObject root = JsonParser.parseString(json).getAsJsonObject();
    for (final JsonElement e : root.getAsJsonArray("owners")) {
      final JsonObject o = e.getAsJsonObject();
      final List<String> names = new ArrayList<>();
      o.getAsJsonArray("characters").forEach(n -> names.add(n.getAsString()));
      out.add(new Owner(o.get("owner").getAsString(), names));
    }
    return out;
  }

  private static List<Owner> loadRoster() {
    try {
      return parseRoster(Files.readString(ROSTER_FILE, StandardCharsets.UTF_8));
    } catch (final IOException | RuntimeException e) {
      logger.warn("WoW Forever roster file unreadable: {}", e.toString());
      return List.of();
    }
  }

  private static GuildMessageChannel findChannel(final JDA jda) {
    if (jda == null) return null;
    final GuildMessageChannel byId = jda.getChannelById(GuildMessageChannel.class, CHANNEL_ID);
    if (byId != null) return byId;
    return jda.getTextChannels().stream()
        .filter(c -> c.getName().toLowerCase().contains(CHANNEL_NAME))
        .findFirst().orElse(null);
  }

  private static void loadState() {
    try {
      if (!Files.exists(STATE_FILE)) return;
      final JsonObject j = JsonParser.parseString(Files.readString(STATE_FILE)).getAsJsonObject();
      messageId = str(j, "messageId");
      channelId = str(j, "channelId");
    } catch (final IOException | RuntimeException e) {
      logger.warn("WoW Forever state unreadable: {}", e.toString());
    }
  }

  private static void saveState() {
    try {
      final JsonObject j = new JsonObject();
      j.addProperty("messageId", messageId);
      j.addProperty("channelId", channelId);
      Files.createDirectories(STATE_FILE.getParent());
      Files.writeString(STATE_FILE, GSON.toJson(j));
    } catch (final IOException e) {
      logger.warn("WoW Forever state save failed: {}", e.toString());
    }
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : null;
  }

  private static int num(final JsonObject o, final String k) {
    return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsInt() : 0;
  }

  private static String nested(final JsonObject o, final String k) {
    return o.has(k) && o.get(k).isJsonObject() ? str(o.getAsJsonObject(k), "name") : null;
  }
}
