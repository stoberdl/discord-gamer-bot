package com.projects.apex;

import java.util.Map;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.emoji.RichCustomEmoji;


public final class ApexRankEmoji {

  private static final Map<String, String> RANK_TO_EMOJI = Map.of(
      "Bronze", "BronzeRank",
      "Silver", "SilverRank",
      "Gold", "GoldRank",
      "Platinum", "platinum",
      "Diamond", "DiamondRank",
      "Master", "MasterRank",
      "Apex Predator", "ApexPredatorRank"
  );

  private ApexRankEmoji() {}

  
  public static String emojiFor(final String rankLabel, final Guild guild) {
    if (rankLabel == null || guild == null) {
      return "";
    }
    for (final Map.Entry<String, String> entry : RANK_TO_EMOJI.entrySet()) {
      if (rankLabel.startsWith(entry.getKey())) {
        final var emojis = guild.getEmojisByName(entry.getValue(), true);
        if (!emojis.isEmpty()) {
          return emojis.get(0).getFormatted() + " ";
        }
        return "";
      }
    }
    return "";
  }
}
