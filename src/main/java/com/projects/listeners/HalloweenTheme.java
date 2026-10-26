package com.projects.listeners;

import com.projects.botconfig.AppPaths;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One-shot Halloween re-theme of the GRID server, applied on the first boot after it ships:
 * server name, icon, every category and channel name. GRIND keeps its names and only gains an
 * emoji. After applying it re-reads every name, retries anything that did not stick once, and
 * posts the result to main. A done flag in data/ stops it ever running twice.
 */
public class HalloweenTheme extends ListenerAdapter {

  private static final Logger logger = LoggerFactory.getLogger(HalloweenTheme.class);

  static final String GUILD_ID = "435952602316800024";
  static final String REPORT_CHANNEL_ID = "1495574721331200003";
  static final String ARCHIVE_CATEGORY_ID = "1495574721331200025";
  static final String ARCHIVE_PREFIX = "🪦-";
  static final String SERVER_NAME = "🎃 G R I M 🎃";
  static final String ICON_URL =
      "[text kept private]";
  static final Path DONE_FLAG = Paths.get(AppPaths.PROJECT_DIR, "data", "halloween_theme_done");

  /** Channel/category id -> new name. ARCH channels not listed just get {@link #ARCHIVE_PREFIX}. */
  static final Map<String, String> NAMES = new LinkedHashMap<>();

  static {
    NAMES.put("1494849945600000026", "🦇  C R Y P T");
    NAMES.put("1494849945600000027", "🎃  C O V E N");
    NAMES.put("1494849945600000028", "🕸️  G R I N D");
    NAMES.put("1494849945600000029", "⚰️  T O M B");
    NAMES.put(ARCHIVE_CATEGORY_ID, "🪦  G R A V E S");
    NAMES.put("1494849945600000030", "👻-the-void");
    NAMES.put("1495574721331200003", "🎃-haunted-main");
    NAMES.put("1564066027929600031", "🕯️-seance-starboard");
    NAMES.put("1495574721331200032", "🦇·-apex");
    NAMES.put("1512244563148800033", "👻·-destiny");
    NAMES.put("1495574721331200020", "🧛·-league");
    NAMES.put("1515506053939200034", "🧟·-marvel-rivals");
    NAMES.put("1512606951014400035", "🕷️·-overwatch");
    NAMES.put("1514781278208000036", "🐺·-wow-forever");
    NAMES.put("1560804537139200037", "🌫️·-enshrouded");
    NAMES.put("444649911091200038", "🧪-cauldron-cmd");
    NAMES.put("1520941871923200002", "📜-necro-logs");
    NAMES.put("1547033798246400039", "⚰️-valheim");
    NAMES.put("1510432623820800040", "🗺️-haunted-apex-map");
  }

  /** Discord may drop emoji variation selectors, so compare names without them. */
  static boolean same(final String a, final String b) {
    return a != null && b != null
        && a.replace("️", "").equalsIgnoreCase(b.replace("️", ""));
  }

  /** Target name for an ARCH channel with no explicit entry. */
  static String archiveName(final String current) {
    return current.startsWith(ARCHIVE_PREFIX) ? current : ARCHIVE_PREFIX + current;
  }

  static final String PEPITO_CHANNEL_ID = "918290851430400019";
  static final String COVEN_CATEGORY_ID = "1494849945600000027";

  /** Name with the archive grave prefix removed. */
  static String ungrave(final String name) {
    return name.startsWith(ARCHIVE_PREFIX) ? name.substring(ARCHIVE_PREFIX.length()) : name;
  }

  @Override
  public void onReady(@NotNull final ReadyEvent event) {
    final Guild guild = event.getJDA().getGuildById(GUILD_ID);
    if (guild == null) {
      return;
    }
    rescuePepito(guild);
    if (Files.exists(DONE_FLAG)) {
      return;
    }
    final Thread t = new Thread(() -> run(guild), "halloween-theme");
    t.setDaemon(true);
    t.start();
  }

  private static void rescuePepito(final Guild guild) {
    final var ch = guild.getChannelById(
        net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel.class,
        PEPITO_CHANNEL_ID);
    final Category coven = guild.getCategoryById(COVEN_CATEGORY_ID);
    if (ch == null) {
      return;
    }
    final boolean graved = ch.getName().startsWith(ARCHIVE_PREFIX);
    final boolean inGraves = ARCHIVE_CATEGORY_ID.equals(ch.getParentCategoryId());
    if (!graved && !inGraves) {
      return;
    }
    var mgr = ch.getManager().setName(ungrave(ch.getName()));
    if (inGraves && coven != null) {
      mgr = mgr.setParent(coven);
    }
    mgr.queue(ok -> logger.info("[HALLOWEEN] pepito un-graved"),
        err -> logger.warn("[HALLOWEEN] pepito un-grave failed: {}", err.getMessage()));
  }

  private static Map<String, String> plan(final Guild guild) {
    final Map<String, String> plan = new LinkedHashMap<>(NAMES);
    final Category arch = guild.getCategoryById(ARCHIVE_CATEGORY_ID);
    if (arch != null) {
      for (final GuildChannel c : arch.getChannels()) {
        if (PEPITO_CHANNEL_ID.equals(c.getId())) {
          continue;
        }
        plan.putIfAbsent(c.getId(), archiveName(c.getName()));
      }
    }
    return plan;
  }

  private static void run(final Guild guild) {
    try {
      Files.writeString(DONE_FLAG, "started " + java.time.Instant.now());
    } catch (final Exception e) {
      logger.warn("[HALLOWEEN] could not write done flag: {}", e.getMessage());
      return;
    }
    final Map<String, String> plan = plan(guild);
    final List<String> notes = new ArrayList<>();
    boolean iconOk = setIcon(guild) || setIcon(guild);
    boolean nameOk = rename(guild, SERVER_NAME) || rename(guild, SERVER_NAME);
    List<String> failed = applyAll(guild, plan);
    if (!failed.isEmpty()) {
      logger.info("[HALLOWEEN] retrying {} renames", failed.size());
      final Map<String, String> retry = new LinkedHashMap<>();
      failed.forEach(id -> retry.put(id, plan.get(id)));
      failed = applyAll(guild, retry);
    }
    if (!iconOk) {
      notes.add("icon NO stick");
    }
    if (!nameOk) {
      notes.add("server name NO stick");
    }
    for (final String id : failed) {
      final GuildChannel c = guild.getGuildChannelById(id);
      notes.add((c == null ? id : c.getName()) + " -> " + plan.get(id) + " NO stick");
    }
    final String report = notes.isEmpty()
        ? "🎃 work complete. server name, icon, " + plan.size()
            + " channel and category all spooky, me check every one twice"
        : "🎃 halloween mostly done, " + (plan.size() - failed.size()) + " of " + plan.size()
            + " rename stick. these no: " + String.join(", ", notes);
    logger.info("[HALLOWEEN] {}", report);
    final TextChannel out = guild.getTextChannelById(REPORT_CHANNEL_ID);
    if (out != null) {
      out.sendMessage(report).queue();
    }
  }

  /** Renames everything in the plan, then re-reads names; returns ids that still don't match. */
  private static List<String> applyAll(final Guild guild, final Map<String, String> plan) {
    for (final Map.Entry<String, String> e : plan.entrySet()) {
      final GuildChannel c = guild.getGuildChannelById(e.getKey());
      if (c == null || same(c.getName(), e.getValue())) {
        continue;
      }
      try {
        c.getManager().setName(e.getValue()).complete();
      } catch (final Exception ex) {
        logger.warn("[HALLOWEEN] rename {} failed: {}", e.getKey(), ex.getMessage());
      }
    }
    final List<String> failed = new ArrayList<>();
    for (final Map.Entry<String, String> e : plan.entrySet()) {
      final GuildChannel c = guild.getGuildChannelById(e.getKey());
      if (c == null || !same(c.getName(), e.getValue())) {
        failed.add(e.getKey());
      }
    }
    return failed;
  }

  private static boolean setIcon(final Guild guild) {
    try (InputStream in = URI.create(ICON_URL).toURL().openStream()) {
      guild.getManager().setIcon(Icon.from(in.readAllBytes())).complete();
      return true;
    } catch (final Exception e) {
      logger.warn("[HALLOWEEN] icon failed: {}", e.getMessage());
      return false;
    }
  }

  private static boolean rename(final Guild guild, final String name) {
    try {
      guild.getManager().setName(name).complete();
      return true;
    } catch (final Exception e) {
      logger.warn("[HALLOWEEN] server rename failed: {}", e.getMessage());
      return false;
    }
  }
}
