package com.projects.ai;

import java.io.InputStream;
import java.util.List;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.emoji.RichCustomEmoji;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@code :patrick:} queue-marker emoji (static PNG - no nitro needed), created on demand
 * from the bundled first frame of the old patrick-star fallback gif.
 *
 * <p>The bot reacts with it on @-mentions that were queued because Claude usage was maxed;
 * removing the reaction cancels the queued reply (see ReactionListener).
 */
public final class QueueEmoji {
  private static final Logger logger = LoggerFactory.getLogger(QueueEmoji.class);

  public static final String NAME = "patrick";
  private static final String RESOURCE = "/patrick_queue.png";

  private QueueEmoji() {}

  /** Finds the emoji in the guild without creating it, or null. */
  public static RichCustomEmoji find(final Guild guild) {
    try {
      final List<RichCustomEmoji> emojis = guild.retrieveEmojis().complete();
      for (final RichCustomEmoji e : emojis) {
        if (NAME.equalsIgnoreCase(e.getName())) {
          return e;
        }
      }
    } catch (final Exception e) {
      logger.debug("[EMOJI] emoji lookup failed: {}", e.getMessage());
    }
    return null;
  }

  /** Finds the emoji, creating it from the bundled PNG if the guild doesn't have it yet. */
  public static RichCustomEmoji ensure(final Guild guild) {
    final RichCustomEmoji existing = find(guild);
    if (existing != null) {
      return existing;
    }
    try (InputStream in = QueueEmoji.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        logger.warn("[EMOJI] bundled resource {} missing", RESOURCE);
        return null;
      }
      final RichCustomEmoji created =
          guild.createEmoji(NAME, Icon.from(in.readAllBytes())).complete();
      logger.info("[EMOJI] created :{}: in {} from bundled png", NAME, guild.getName());
      return created;
    } catch (final Exception e) {
      logger.warn("[EMOJI] could not create :{}: in {}: {}", NAME, guild.getName(), e.getMessage());
      return null;
    }
  }
}
