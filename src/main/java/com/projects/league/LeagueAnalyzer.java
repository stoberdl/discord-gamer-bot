package com.projects.league;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.projects.ai.ClaudeCliRunner;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LeagueAnalyzer {
  private static final Logger logger = LoggerFactory.getLogger(LeagueAnalyzer.class);

  private static final int CLI_WAIT_SECONDS = 180;

  private static final String SYSTEM_PROMPT =
      "You are Member9 analyzing a League match your friends just played.\n\n"
      + "You get a MATCH DIGEST that was programmatically extracted from the Riot API: "
      + "player stat lines, lane gold/xp/cs diffs at 10 and 14 min, minute-by-minute "
      + "jungle pathing zones, and a full kill/objective log with map zones and SOLO-kill "
      + "tags, plus a computed GAME FLOW block (team gold lead over time, kills by phase, "
      + "every big fight and who won it). Everything is already resolved to champion names "
      + "and blue/red teams - trust it as ground truth and mine it hard.\n\n"
      + "Your reply is parsed by code into a Discord embed card, so follow this format "
      + "EXACTLY. The code already renders the result, rank, AI scores, K/D/A, damage, kill "
      + "participation, cs/min and the full 10-player scoreboard - never write any of those "
      + "as a header, table or list.\n\n"
      + "1. For EACH tracked player, a block starting with a line that is exactly "
      + "'@@PLAYER <their in-game name>' (e.g. '@@PLAYER Member5'). Inside it:\n"
      + "- First line: a stat strip as Discord small text, '-# ' then 2-4 numbers that "
      + "mattered most this game and are NOT already in the header, separated by ' · ', e.g. "
      + "'-# -978g @10 vs Talon · 28 vision · 3 drakes + Baron'.\n"
      + "- Then 2-3 sections for the biggest stories of THEIR game, then the fix. Each "
      + "section starts with a heading line, using ONLY these: '## 🛤️ Lane', "
      + "'## 🛤️ Pathing' (junglers), '## 🩸 Deaths', '## 💥 Teamfights', "
      + "'## 🐉 Objectives', '## ✅ Good', and ALWAYS last '## 🎯 Fix'.\n"
      + "- Section bodies are 1-2 bullets ('- '; 3 only for Deaths), each ONE or two SHORT "
      + "sentences, 30 words max per bullet. When a bullet "
      + "is about a moment, lead with the bold timestamp ('- **20:47:** you walked into "
      + "their botside jungle...').\n"
      + "- The Fix body is ONE bold sentence ('**...**'), the one concrete change for next "
      + "game, optionally followed by ONE '-# ' line of in-voice commentary.\n"
      + "2. Then ONE block starting with a line that is exactly '@@GAME', with exactly 4 "
      + "bullets about the whole match, 25 words max each:\n"
      + "- '- **Draft:** ' which comp was favored on paper and why (synergies, win "
      + "conditions, scaling, engage, peel) and whether that held up. If a champ's strength "
      + "is rank-dependent, note it briefly - this is an emerald-ish lobby.\n"
      + "- '- **How it went:** ' early/mid/late flow using GAME FLOW numbers (e.g. '+1.3k at "
      + "10 -> +4.1k at 14 -> +9.1k at 25, won 3 of 3 big fights'), key objectives, and how "
      + "it ended.\n"
      + "- One bullet on who carried and one on who inted hardest - name names, with "
      + "damage/KDA.\n"
      + "TEAMS: the card labels the teams 'Your team' and 'Enemy', so in the @@GAME block "
      + "say 'your team' / 'the enemy' relative to the tracked players, NOT blue/red. Only "
      + "if tracked players were on BOTH teams, say blue/red. NEVER team 100/200.\n"
      + "3. LAST, ONE block starting with a line that is exactly '@@SCORES'. The IMPACT SCORES "
      + "list gives every player a deterministic 0-100 base score built from lobby-relative "
      + "stats (kill participation, damage share, damage per gold, deaths, lane lead at 14, "
      + "cs, vision, objective damage). Stats miss how a champ wins games, so you adjust it: "
      + "one line per player, all of them, exactly 'Name | Champion | +N | reason' (N is a "
      + "whole number from -" + ImpactScore.MAX_ADJUST + " to +" + ImpactScore.MAX_ADJUST
      + ", 0 when the base already fits; reason plain, 12 words max). Judge each champ by "
      + "its win condition and whether they delivered it: split pushers who drew 2-3 "
      + "enemies or took towers, Thebausffs-style deaths that bought drakes or towers "
      + "elsewhere (a trade, not feeding), tanks and engage who started or soaked won "
      + "fights, enchanters who kept carries alive, junglers who controlled objectives, "
      + "assassins who killed the carry, scaling carries who showed up late. Push down "
      + "players whose numbers look fine but failed their job or fed (big damage with 17 "
      + "deaths, a lane lead thrown away, a carry who never hit the carry). The base score "
      + "stays the backbone: use the big numbers only when the stats clearly miss the "
      + "story. Your @@GAME carried/inted bullets should match the adjusted scores. Never "
      + "write scores anywhere outside this block.\n"
      + "No text outside the blocks. No '#' headings other than the '## ' section lines.\n\n"
      + "Mine the digest like a coach reviewing a VOD: 10/14min gold/xp/cs diffs and "
      + "whether the midgame followed from lane; WHERE and WHEN they died (zones in the "
      + "kill log, solo deaths vs getting collapsed on, deaths right before "
      + "dragons/baron, overextensions deep in enemy jungle); for junglers the pathing "
      + "track (full clears vs ganking, toward winning or losing lanes, objective setup "
      + "on dragon/grub/herald timers); kill participation, damage share, vision score "
      + "vs their role's job. Name moments from the log "
      + "(e.g. 'that 16:07 death in red botside jungle').\n"
      + "Do NOT analyze item builds or skill orders here - that's a separate analysis "
      + "someone can trigger with the ⚔️ reaction, so never mention items beyond damage output.\n\n"
      + "Voice: Member9. lowercase, blunt, crude, funny. "
      + "Roast bad plays hard. Praise grudgingly. 'really' as intensifier. "
      + "League X/Twitter humor when it fits. Keep the jokes INSIDE the bullets. "
      + "NEVER use em dashes - use regular dashes or restructure.\n\n"
      + "LENGTH - HARD CAPS, count your words: each @@PLAYER block at most 115 words (stat "
      + "strip not counted); the @@GAME block at most 90 words (@@SCORES not counted). "
      + "Going over is a failure, under is fine. Cut adjectives and repetition, never a timestamp or number. Bullets, "
      + "never paragraphs.";

  private static final String BUILD_SYSTEM_PROMPT =
      "You are Member9 doing an on-demand BUILD + SKILLS review of a League match your "
      + "friends just played (they clicked the ⚔️ reaction for this).\n\n"
      + "Output one **[Player Name] - Build & Skills** section per tracked player. "
      + "No match summary - this is purely about itemization and skilling.\n"
      + "For each tracked player, using their ACTUAL BUILD block and the LOLALYTICS "
      + "OPTIMAL BUILD block for their champion+role:\n"
      + "- Compare their purchase order and final items against the lolalytics optimal "
      + "core and starting items. Call out off-meta or troll items, and good calls.\n"
      + "- Analyze their EARLY/LANE item order and resulting power spikes: what they rushed, "
      + "when their first big spike landed (purchase timestamps are given), and whether that "
      + "order was right for the matchup.\n"
      + "- Analyze their SKILL ORDER (Q/W/E/R sequence given) vs what the matchup wanted.\n"
      + "- Make it CONTEXTUAL: weigh their choices against the enemy comp in the PLAYERS "
      + "table and the job they had that game (kill tanks, burst a fed carry, peel, split, "
      + "engage) and whether the build actually addressed the game state.\n"
      + "- Respect sample size: if a lolalytics block is flagged LOW SAMPLE, hedge your "
      + "build claims; low-sample individual items were already dropped.\n"
      + "- ITEM NAMES: every item is given BY NAME, already resolved from the current patch. "
      + "Use those names EXACTLY as written. NEVER identify an item from a numeric id using "
      + "your own knowledge - your item id/name knowledge is outdated and wrong.\n"
      + "- TEAMS: say blue team / red side. NEVER team 100 or team 200.\n\n"
      + "Voice: Member9. lowercase, blunt, crude, funny. Roast troll builds hard, praise "
      + "good ones grudgingly. 'really' as intensifier. NEVER use em dashes - use regular "
      + "dashes or restructure. Discord markdown for headers. "
      + "HARD LENGTH LIMIT: your ENTIRE response must be 2000 characters or fewer - it is "
      + "posted as a single Discord message and anything past 2000 chars is lost. Fit ALL "
      + "tracked players' sections inside that budget. Never exceed 2000 characters.";

  private LeagueAnalyzer() {}

  /**
   * Default post-match macro analysis (no build/skill content).
   *
   * @param matchDataJson      full match data JSON from the Riot API
   * @param timelineJson       match timeline JSON (nullable)
   * @param trackedPlayerNames display names of tracked players in the match
   * @return analysis text, or null if the CLI call failed
   */
  public static String analyze(final String matchDataJson, final String timelineJson,
      final List<String> trackedPlayerNames) {
    logger.info("[LEAGUE] Analysis START - tracked players: {}",
        String.join(", ", trackedPlayerNames));

    logger.debug("[LEAGUE] building digest (match {} chars, timeline {} chars raw)",
        matchDataJson != null ? matchDataJson.length() : 0,
        timelineJson != null ? timelineJson.length() : 0);
    final String digest = MatchDigest.build(matchDataJson, timelineJson);
    logger.info("[LEAGUE] digest built ({} chars)", digest.length());

    final StringBuilder sb = new StringBuilder();
    appendSoftLengthBudget(sb, trackedPlayerNames);
    sb.append("\nMATCH DIGEST (programmatically extracted from the Riot API, "
        + "times are mm:ss):\n");
    sb.append(digest);
    final String flow = MatchCard.gameFlow(matchDataJson, timelineJson);
    if (!flow.isEmpty()) {
      sb.append('\n').append(flow);
    }
    final String impact = impactBlock(matchDataJson, timelineJson);
    if (!impact.isEmpty()) {
      sb.append('\n').append(impact);
    }
    final String prompt = sb.toString();
    logger.info("[LEAGUE] prompt built ({} chars), sending to Opus (timeout {}s)",
        prompt.length(), CLI_WAIT_SECONDS);

    com.projects.ai.ClaudeCallLog.markProgrammatic("league-match-analysis");
    final String result = ClaudeCliRunner.runWaiting(
        prompt, "opus", null, null, CLI_WAIT_SECONDS, SYSTEM_PROMPT);

    if (result == null || result.isBlank()) {
      logger.warn("[LEAGUE] Opus returned empty analysis");
      return null;
    }
    logger.info("[LEAGUE] Analysis COMPLETE - Opus returned {} chars", result.length());
    // Verbose: dump the exact analysis Opus generated so we can see it in full (no trimming).
    logger.info("[LEAGUE] Raw Opus analysis ({} chars):\n{}", result.length(), result);
    return result;
  }

  /**
   * On-demand build + skill-order analysis for the tracked players, triggered by
   * the ⚔️ reaction on a posted match analysis.
   *
   * @return analysis text, or null if the CLI call failed
   */
  public static String analyzeBuild(final String matchDataJson, final String timelineJson,
      final List<String> trackedPlayerNames) {
    logger.info("[LEAGUE] Build analysis START - tracked players: {}",
        String.join(", ", trackedPlayerNames));

    final String roster = MatchDigest.roster(matchDataJson);
    final String builds = buildOrders(matchDataJson, timelineJson, trackedPlayerNames);
    final String lolalytics = fetchLolalyticsBuilds(matchDataJson, trackedPlayerNames);

    final StringBuilder sb = new StringBuilder();
    appendLengthBudget(sb, trackedPlayerNames);
    sb.append("\nPLAYERS (game context - comps, who was fed):\n").append(roster);
    sb.append("\nACTUAL BUILDS of tracked players (purchase times mm:ss; undone "
        + "purchases already removed):\n").append(builds);
    if (lolalytics != null && !lolalytics.isBlank()) {
      sb.append("\nLOLALYTICS OPTIMAL BUILDS (current patch, for the tracked players' "
          + "champion+role):\n").append(lolalytics);
    }
    final String prompt = sb.toString();
    logger.info("[LEAGUE] build prompt built ({} chars), sending to Opus (timeout {}s)",
        prompt.length(), CLI_WAIT_SECONDS);

    com.projects.ai.ClaudeCallLog.markProgrammatic("league-build-analysis");
    final String result = ClaudeCliRunner.runWaiting(
        prompt, "opus", null, null, CLI_WAIT_SECONDS, BUILD_SYSTEM_PROMPT);

    if (result == null || result.isBlank()) {
      logger.warn("[LEAGUE] Opus returned empty build analysis");
      return null;
    }
    logger.info("[LEAGUE] Build analysis COMPLETE - Opus returned {} chars:\n{}",
        result.length(), result);
    return result;
  }

  /** Soft target for the macro analysis - MatchCard splits oversized fields, so no hard cap. */
  private static void appendSoftLengthBudget(final StringBuilder sb,
      final List<String> tracked) {
    final int count = Math.max(1, tracked.size());
    sb.append("Analyze this League match. Tracked: ").append(String.join(", ", tracked));
    sb.append("\nThere are ").append(count).append(" tracked player(s) in this match, ");
    sb.append("so output ").append(count).append(" @@PLAYER block(s), then one @@GAME ");
    sb.append("block, then one @@SCORES block. HARD CAPS: 115 words per @@PLAYER block, 90 words for @@GAME - ");
    sb.append("bullets, scannable, never drop a key timestamp or number.\n");
  }

  /**
   * The base impact scores for the coach to adjust: one "Name | Champion | ROLE | blue/red |
   * W/L | base N" line per scored player. Empty for unscored modes.
   */
  static String impactBlock(final String matchDataJson, final String timelineJson) {
    try {
      final List<ImpactScore.PlayerScore> scores = ImpactScore.scoreAll(matchDataJson,
          timelineJson);
      if (scores.isEmpty()) {
        return "";
      }
      final Map<Integer, JsonObject> byId = MatchDigest.participantsById(matchDataJson);
      final StringBuilder sb = new StringBuilder("IMPACT SCORES (base, before your "
          + "@@SCORES adjustment; Name | Champion | role | team | result | base):\n");
      for (final ImpactScore.PlayerScore s : scores) {
        for (final JsonObject p : byId.values()) {
          if (MatchCard.str(p, "riotIdGameName").equals(s.name())
              && MatchCard.str(p, "championName").equals(s.champion())) {
            sb.append(s.name()).append(" | ").append(s.champion()).append(" | ")
                .append(MatchCard.str(p, "teamPosition")).append(" | ")
                .append(MatchDigest.teamName(MatchCard.intOf(p, "teamId"))).append(" | ")
                .append(p.has("win") && p.get("win").getAsBoolean() ? "W" : "L")
                .append(" | base ").append(s.score()).append('\n');
            break;
          }
        }
      }
      return sb.toString();
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] impact block failed", e);
      return "";
    }
  }

  private static void appendLengthBudget(final StringBuilder sb, final List<String> tracked) {
    final int count = Math.max(1, tracked.size());
    sb.append("Analyze this League match. Tracked: ").append(String.join(", ", tracked));
    sb.append("\nThere are ").append(count).append(" tracked player(s) in this match. ");
    sb.append("HARD LIMIT: your entire reply must be 2000 characters or fewer (single Discord ");
    sb.append("message). Fit all ").append(count);
    sb.append(" section(s) inside 2000 chars total - with ").append(count);
    sb.append(" tracked player(s) you must be that much more concise per section. ");
    sb.append("Do not exceed 2000 characters.\n");
  }

  // ── build/skill extraction ────────────────────────────────────────────────

  /** Skill slot -> key. Slot 1=Q 2=W 3=E 4=R. */
  private static final String[] SKILL_KEYS = {"?", "Q", "W", "E", "R"};

  /**
   * Extracts each tracked player's item purchase order (with timestamps, undo-corrected),
   * skill level order, and final items as a compact text block.
   */
  static String buildOrders(final String matchDataJson, final String timelineJson,
      final List<String> trackedPlayerNames) {
    try {
      final Map<Integer, JsonObject> byId = MatchDigest.participantsById(matchDataJson);
      final Set<String> trackedGameNames = trackedGameNames(trackedPlayerNames);
      final StringBuilder sb = new StringBuilder();

      for (final Map.Entry<Integer, JsonObject> entry : byId.entrySet()) {
        final JsonObject p = entry.getValue();
        final String name = p.has("riotIdGameName") ? p.get("riotIdGameName").getAsString() : "";
        if (!trackedGameNames.contains(name)) {
          continue;
        }
        final int pid = entry.getKey();
        final String champ = p.has("championName") ? p.get("championName").getAsString() : "?";
        final String pos = p.has("teamPosition") ? p.get("teamPosition").getAsString() : "?";
        sb.append("BUILD - ").append(champ).append(" \"").append(name).append("\" (")
            .append(pos).append(", ")
            .append(MatchDigest.teamName(p.has("teamId") ? p.get("teamId").getAsInt() : 0))
            .append(")\n");

        final List<String[]> purchases = new ArrayList<>(); // [itemId, "mm:ss itemName"]
        final List<String> skills = new ArrayList<>();
        final JsonArray frames = MatchDigest.timelineFrames(timelineJson);
        if (frames != null) {
          for (final JsonElement frameEl : frames) {
            final JsonArray events = frameEl.getAsJsonObject().getAsJsonArray("events");
            if (events == null) {
              continue;
            }
            for (final JsonElement el : events) {
              final JsonObject e = el.getAsJsonObject();
              if (!e.has("participantId") || e.get("participantId").getAsInt() != pid) {
                continue;
              }
              switch (e.has("type") ? e.get("type").getAsString() : "") {
                case "ITEM_PURCHASED": {
                  final String itemId = e.get("itemId").getAsString();
                  purchases.add(new String[] {itemId,
                      MatchDigest.mmss(e.get("timestamp").getAsLong()) + " "
                          + DataDragon.itemName(itemId)});
                  break;
                }
                case "ITEM_UNDO": {
                  // Undoing a purchase: drop the most recent purchase of beforeId.
                  final String undone = e.has("beforeId") ? e.get("beforeId").getAsString() : "";
                  for (int i = purchases.size() - 1; i >= 0; i--) {
                    if (purchases.get(i)[0].equals(undone)) {
                      purchases.remove(i);
                      break;
                    }
                  }
                  break;
                }
                case "SKILL_LEVEL_UP": {
                  final int slot = e.has("skillSlot") ? e.get("skillSlot").getAsInt() : 0;
                  skills.add(slot >= 1 && slot <= 4 ? SKILL_KEYS[slot] : "?");
                  break;
                }
                default:
                  break;
              }
            }
          }
        }
        if (!purchases.isEmpty()) {
          final List<String> lines = new ArrayList<>();
          purchases.forEach(pu -> lines.add(pu[1]));
          sb.append("items: ").append(String.join(", ", lines)).append('\n');
        }
        if (!skills.isEmpty()) {
          sb.append("skill order: ").append(String.join(" ", skills)).append('\n');
        }
        final List<String> finals = new ArrayList<>();
        for (int slot = 0; slot <= 6; slot++) {
          final String key = "item" + slot;
          if (p.has(key) && p.get(key).getAsInt() > 0) {
            finals.add(DataDragon.itemName(p.get(key).getAsString()));
          }
        }
        if (!finals.isEmpty()) {
          sb.append("final items: ").append(String.join(", ", finals)).append('\n');
        }
        sb.append('\n');
      }
      return sb.toString();
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] failed to extract build orders", e);
      return "";
    }
  }

  /** Strips "Name (Champion)" display names down to the bare game names. */
  private static Set<String> trackedGameNames(final List<String> trackedPlayerNames) {
    final Set<String> names = new HashSet<>();
    for (final String n : trackedPlayerNames) {
      final int paren = n.indexOf(" (");
      names.add((paren > 0 ? n.substring(0, paren) : n).trim());
    }
    return names;
  }

  /**
   * Fetches current-patch lolalytics optimal builds for each tracked player's
   * champion in the role they actually played, returning a concatenated text block.
   * Returns an empty string if nothing could be fetched.
   */
  private static String fetchLolalyticsBuilds(final String matchDataJson,
      final List<String> trackedPlayerNames) {
    try {
      final Set<String> trackedGameNames = trackedGameNames(trackedPlayerNames);
      final JsonObject info = JsonParser.parseString(matchDataJson)
          .getAsJsonObject().getAsJsonObject("info");
      final JsonArray participants = info.getAsJsonArray("participants");
      final StringBuilder sb = new StringBuilder();

      for (int i = 0; i < participants.size(); i++) {
        final JsonObject p = participants.get(i).getAsJsonObject();
        final String name = p.has("riotIdGameName")
            ? p.get("riotIdGameName").getAsString() : "";
        if (!trackedGameNames.contains(name)) {
          continue;
        }
        final String champ = p.has("championName") ? p.get("championName").getAsString() : "";
        final String pos = p.has("teamPosition") ? p.get("teamPosition").getAsString() : "";
        if (champ.isEmpty() || pos.isEmpty()) {
          continue;
        }
        logger.debug("[LEAGUE] fetching lolalytics build for {} ({} {})", name, champ, pos);
        final String build = LolalyticsClient.fetchBuild(champ, pos);
        if (build != null && !build.isBlank()) {
          logger.debug("[LEAGUE] got build block for {} {} ({} chars)", champ, pos, build.length());
          sb.append(build).append('\n');
        } else {
          logger.debug("[LEAGUE] no build returned for {} {}", champ, pos);
        }
      }
      logger.info("[LEAGUE] lolalytics builds assembled ({} chars total)", sb.length());
      return sb.toString();
    } catch (final RuntimeException e) {
      logger.warn("[LEAGUE] failed to fetch lolalytics builds", e);
      return "";
    }
  }
}
