package com.projects.apex;

import java.util.Map;

/**
 * Maps Apex Legends rank names to hardcoded Discord custom emoji strings.
 * IDs sourced from server emoji CDN URLs (confirmed in chat logs).
 */
public final class ApexRankEmoji {

  private static final Map<String, String> CACHE = Map.of(
      "Apex Predator", "<:ApexPredatorRank:1472381897932800011> ",
      "Master",        "<:MasterRank:1472381897932800012> ",
      "Diamond",       "<:DiamondRank:1507895908761600013> ",
      "Platinum",      "<:platinum:1507895908761600014> ",
      "Gold",          "<:GoldRank:1472381897932800015> ",
      "Silver",        "<:SilverRank:1472381897932800016> ",
      "Bronze",        "<:BronzeRank:1472381897932800017> "
  );

  private static final String[] RANK_PREFIXES = {
      "Apex Predator", "Master", "Diamond", "Platinum", "Gold", "Silver", "Bronze", "Rookie"
  };

  private ApexRankEmoji() {}

  /** No-op - kept for call-site compatibility. Emojis are now hardcoded. */
  public static void initialize(final net.dv8tion.jda.api.entities.Guild guild) {}

  /**
   * Returns the formatted custom emoji string for a rank label, or "" if not found.
   *
   * @param rankLabel e.g. "Gold 2", "Master", "Apex Predator"
   * @return formatted emoji + space or ""
   */
  public static String emojiFor(final String rankLabel) {
    if (rankLabel == null || rankLabel.isBlank()) {
      return "";
    }
    if ("Unranked".equalsIgnoreCase(rankLabel)) {
      return "⬛ ";
    }
    for (final String prefix : RANK_PREFIXES) {
      if (rankLabel.startsWith(prefix)) {
        return CACHE.getOrDefault(prefix, "");
      }
    }
    return "";
  }
}
