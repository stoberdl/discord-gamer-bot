package com.projects.listeners;

import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.emoji.ApplicationEmoji;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;

/** Builds the paged embed + nav buttons for /listemoji. Page number lives in the button id. */
public final class EmojiListPaginator {

  public static final String PAGE_PREFIX = "emojipage_";
  private static final int PER_PAGE = 25;
  private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy");

  private EmojiListPaginator() {}

  /** Emojis newest first (snowflake ids are time-ordered). */
  private static List<ApplicationEmoji> sortedEmojis(final List<ApplicationEmoji> emojis) {
    return emojis.stream()
        .sorted(Comparator.comparingLong(ApplicationEmoji::getIdLong).reversed())
        .toList();
  }

  public static int pageCount(final List<ApplicationEmoji> emojis) {
    return Math.max(1, (emojis.size() + PER_PAGE - 1) / PER_PAGE);
  }

  public static MessageEmbed buildEmbed(final List<ApplicationEmoji> emojis, final int page) {
    final List<ApplicationEmoji> all = sortedEmojis(emojis);
    final int pages = Math.max(1, (all.size() + PER_PAGE - 1) / PER_PAGE);
    final int safePage = Math.max(0, Math.min(page, pages - 1));

    final EmbedBuilder embed = new EmbedBuilder().setTitle("Bot Emojis - newest first");

    if (all.isEmpty()) {
      embed.setDescription("no emojis on the bot app yet");
      return embed.build();
    }

    final int from = safePage * PER_PAGE;
    final int to = Math.min(from + PER_PAGE, all.size());
    final StringBuilder body = new StringBuilder();
    for (final ApplicationEmoji emoji : all.subList(from, to)) {
      body.append(emoji.getFormatted())
          .append("  `:")
          .append(emoji.getName())
          .append(":`")
          .append(emoji.isAnimated() ? "  *(animated)*" : "")
          .append("  -  ")
          .append(emoji.getTimeCreated().format(DATE_FMT))
          .append('\n');
    }

    embed.setDescription(body.toString());
    embed.setFooter(
        "Page " + (safePage + 1) + "/" + pages + "  -  " + all.size() + " emojis total");
    return embed.build();
  }

  public static List<ActionRow> buildButtons(final int page, final int pages) {
    final Button prev = Button.secondary(PAGE_PREFIX + (page - 1), "◀ Prev");
    final Button next = Button.secondary(PAGE_PREFIX + (page + 1), "Next ▶");
    return List.of(
        ActionRow.of(
            page <= 0 ? prev.asDisabled() : prev,
            page >= pages - 1 ? next.asDisabled() : next));
  }
}
