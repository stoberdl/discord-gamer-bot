package com.projects.apex;

import java.util.LinkedHashMap;
import java.util.Map;
import net.dv8tion.jda.api.entities.Guild;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ApexRankEmoji {
  private static final Logger logger = LoggerFactory.getLogger(ApexRankEmoji.class);

  
  private static final Map<String, String> RANK_TO_EMOJI;
  static {
    RANK_TO_EMOJI = new LinkedHashMap<>();
    RANK_TO_EMOJI.put("Apex Predator", "ApexPredatorRank");
    RANK_TO_EMOJI.put("Master", "MasterRank");
    RANK_TO_EMOJI.put("Diamond", "DiamondRank");
    RANK_TO_EMOJI.put("Platinum", "PlatinumRank");
    RANK_TO_EMOJI.put("Gold", "GoldRank");
    RANK_TO_EMOJI.put("Silver", "SilverRank");
    RANK_TO_EMOJI.put("Bronze", "BronzeRank");
    RANK_TO_EMOJI.put("Rookie", "RookieRank");
  }

  
  private static final Map<String, String> UNICODE_FALLBACK = Map.of(
      "Rookie", "🔰",
      "Bronze", "🟤",
      "Silver", "⚪",
      "Gold", "🟡",
      "Platinum", "💠",
      "Diamond", "💎",
      "Master", "🟣",
      "Apex Predator", "🔴"
  );

  private ApexRankEmoji() {}

  
  public static String emojiFor(final String rankLabel, final Guild guild) {
    if (rankLabel == null || rankLabel.isBlank()) {
      return "";
    }
    for (final Map.Entry<String, String> entry : RANK_TO_EMOJI.entrySet()) {
      if (rankLabel.startsWith(entry.getKey())) {
        if (guild != null) {
          final var emojis = guild.getEmojisByName(entry.getValue(), true);
          if (!emojis.isEmpty()) {
            return emojis.get(0).getFormatted() + " ";
          }
        }
        final String unicode = UNICODE_FALLBACK.get(entry.getKey());
        if (unicode != null) {
          return unicode + " ";
        }
        return "";
      }
    }
    if ("Unranked".equalsIgnoreCase(rankLabel)) {
      return "⬛ ";
    }
    return "";
  }
}
