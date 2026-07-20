package com.projects.listeners;

import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.emoji.RichCustomEmoji;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;

/** Builds the paged embed + nav buttons for /listemoji. Page number lives in the button id. */
public final class EmojiListPaginator {

  public static final String PAGE_PREFIX = "emojipage_";
  private static final int PER_PAGE = 25;
  private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy");

  private EmojiListPaginator() {}

  /** Emojis newest first (snowflake ids are time-ordered). */
  private static List<RichCustomEmoji> sortedEmojis(final Guild guild) {
    return guild.getEmojis().stream()
        .sorted(Comparator.comparingLong(RichCustomEmoji::getIdLong).reversed())
        .toList();
  }

  public static int pageCount(final Guild guild) {
    final int total = sortedEmojis(guild).size();
    return Math.max(1, (total + PER_PAGE - 1) / PER_PAGE);
  }

  public static MessageEmbed buildEmbed(final Guild guild, final int page) {
    final List<RichCustomEmoji> all = sortedEmojis(guild);
    final int pages = Math.max(1, (all.size() + PER_PAGE - 1) / PER_PAGE);
    final int safePage = Math.max(0, Math.min(page, pages - 1));

    final EmbedBuilder embed = new EmbedBuilder().setTitle("Custom Emojis - newest first");

    if (all.isEmpty()) {
      embed.setDescription("[text kept private]");
      return embed.build();
    }

    final int from = safePage * PER_PAGE;
    final int to = Math.min(from + PER_PAGE, all.size());
    final StringBuilder body = new StringBuilder();
    for (final RichCustomEmoji emoji : all.subList(from, to)) {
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
