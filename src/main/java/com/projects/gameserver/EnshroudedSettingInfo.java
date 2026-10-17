package com.projects.gameserver;

import java.util.Map;

/**
 * Human names and what-it-does text for every Enshrouded server setting, keyed by the file's key.
 *
 *
 * <p>Keys missing here (a game update adding settings) fall back to a split-up camelCase name, so
 * a new key still shows up readable instead of disappearing.
 */
public final class EnshroudedSettingInfo {
  /** A readable name, and one line on what changing it does. */
  public record Info(String name, String effect) {}

  private static final Map<String, Info> INFO = Map.ofEntries(
      // server
      e("name", "Server name", "Name shown in the server browser."),
      e("slotCount", "Player slots", "Most players who can be on at once (1-16)."),
      e("gameSettingsPreset", "Difficulty preset",
          "Default/Relaxed/Hard/Survival use the game's built-in values. Custom uses the"
              + " settings below."),
      e("enableVoiceChat", "Voice chat", "In-game voice chat on or off."),
      e("enableTextChat", "Text chat", "In-game text chat on or off."),
      e("voiceChatMode", "Voice chat range",
          "Proximity: you hear players near you. Global: you hear everyone."),
      // player
      e("playerHealthFactor", "Player health", "Multiplies everyone's max health."),
      e("playerManaFactor", "Player mana", "Multiplies everyone's max mana."),
      e("playerStaminaFactor", "Player stamina", "Multiplies everyone's max stamina."),
      e("playerBodyHeatFactor", "Cold resistance",
          "Body heat pool: higher lets you stay out in the cold longer."),
      e("playerDivingTimeFactor", "Diving time", "How long you can stay underwater."),
      e("enableDurability", "Item durability", "Off: weapons and tools never wear out."),
      e("enableStarvingDebuff", "Starvation",
          "On: going without food long enough gives a starving debuff."),
      e("foodBuffDurationFactor", "Food buff duration", "How long food buffs last."),
      e("fromHungerToStarving", "Time until starving",
          "Time from hungry to starving, when starvation is on."),
      // world
      e("shroudTimeFactor", "Time in the Shroud",
          "How long you survive inside the Shroud before the timer kills you."),
      e("tombstoneMode", "What you drop on death",
          "What goes into your tombstone when you die."),
      e("enableGliderTurbulences", "Glider turbulence",
          "On: air turbulence shakes your glider."),
      e("weatherFrequency", "Weather frequency", "How often weather events like storms happen."),
      e("dayTimeDuration", "Day length", "Real time one in-game day lasts."),
      e("nightTimeDuration", "Night length", "Real time one in-game night lasts."),
      e("curseModifier", "Shroud curses", "How hard Shroud curses hit."),
      e("flameLevelFogRemoval", "Flame level that clears fog",
          "Flame Altar level at which fog lifts (added in 1.0)."),
      // survival & resources
      e("fishingDifficulty", "Fishing difficulty", "How hard the fishing minigame is."),
      e("miningDamageFactor", "Mining & chopping power",
          "Damage to rocks, ore and trees. Higher gathers faster."),
      e("plantGrowthSpeedFactor", "Plant growth speed", "How fast planted crops grow."),
      e("resourceDropStackAmountFactor", "Resource yield",
          "How many materials gathering and loot give."),
      e("factoryProductionSpeedFactor", "Crafting station speed",
          "How fast smelters, looms and other stations work."),
      // progression
      e("perkUpgradeRecyclingFactor", "Upgrade refund on salvage",
          "Share of upgrade runes you get back when salvaging gear (0.5 = half)."),
      e("perkCostFactor", "Upgrade cost", "Runes needed to upgrade weapons."),
      e("experienceCombatFactor", "Combat XP", "XP from killing enemies."),
      e("experienceMiningFactor", "Gathering XP", "XP from mining and gathering."),
      e("experienceExplorationQuestsFactor", "Exploration & quest XP",
          "XP from exploring and finishing quests."),
      // enemies
      e("randomSpawnerAmount", "Enemy numbers", "How many enemies spawn around the world."),
      e("aggroPoolAmount", "Enemies attacking at once",
          "How many enemies can attack you at the same time."),
      e("enemyDamageFactor", "Enemy damage", "Damage enemies deal. Higher is harder."),
      e("enemyHealthFactor", "Enemy health", "Enemy health. Higher takes longer to kill."),
      e("enemyStaminaFactor", "Enemy stamina",
          "Enemy stamina. Higher means they take longer to stagger."),
      e("enemyPerceptionRangeFactor", "Enemy detection range",
          "How far away enemies notice you."),
      e("bossDamageFactor", "Boss damage", "Damage bosses deal."),
      e("bossHealthFactor", "Boss health", "Boss health."),
      e("threatBonus", "Enemy aggression", "How often enemies attack. Higher is more often."),
      e("pacifyAllEnemies", "Peaceful enemies",
          "On: enemies leave you alone until you attack them."),
      e("tamingStartleRepercussion", "Taming when startled",
          "What happens to taming progress if you startle the animal."));

  /** What a specific option means, where its name doesn't say it. Keyed "shortKey=value". */
  private static final Map<String, String> OPTION_EFFECT = Map.ofEntries(
      Map.entry("tombstoneMode=AddBackpackMaterials", "Drop only materials; keep gear"),
      Map.entry("tombstoneMode=Everything", "Drop everything you carry"),
      Map.entry("tombstoneMode=NoTombstone", "Drop nothing, keep it all"),
      Map.entry("voiceChatMode=Proximity", "Hear players near you"),
      Map.entry("voiceChatMode=Global", "Hear everyone on the server"),
      Map.entry("gameSettingsPreset=Default", "The game's normal balance"),
      Map.entry("gameSettingsPreset=Relaxed", "Easier, more forgiving"),
      Map.entry("gameSettingsPreset=Hard", "Tougher enemies"),
      Map.entry("gameSettingsPreset=Survival", "Hardest: harsh survival rules"),
      Map.entry("gameSettingsPreset=Custom", "Use the individual settings"),
      Map.entry("randomSpawnerAmount=Automatic", "Game decides from player count"),
      Map.entry("tamingStartleRepercussion=KeepProgress", "Keep all progress"),
      Map.entry("tamingStartleRepercussion=LoseSomeProgress", "Lose some progress"),
      Map.entry("tamingStartleRepercussion=LoseAllProgress", "Start over"),
      Map.entry("weatherFrequency=Disabled", "No weather events"));

  private EnshroudedSettingInfo() {}

  private static Map.Entry<String, Info> e(final String key, final String name,
      final String effect) {
    return Map.entry(key, new Info(name, effect));
  }

  /** Info for a dotted or bare key; unknown keys get a readable fallback name. */
  public static Info of(final String dottedKey) {
    final String k = EnshroudedSettings.shortKey(dottedKey);
    final Info i = INFO.get(k);
    return i != null ? i : new Info(humanize(k), "");
  }

  public static String name(final String dottedKey) {
    return of(dottedKey).name();
  }

  /** What a dropdown option does, or "" when the option name says it all. */
  public static String optionEffect(final String dottedKey, final String value) {
    if (EnshroudedSettings.isMultiplier(dottedKey)) {
      try {
        final double d = Double.parseDouble(value);
        final long pct = Math.round(d * 100);
        return d == 1 ? "Normal" : pct + "% of normal";
      } catch (final NumberFormatException e) {
        return "";
      }
    }
    return OPTION_EFFECT.getOrDefault(EnshroudedSettings.shortKey(dottedKey) + "=" + value, "");
  }

  /** "enemyPerceptionRangeFactor" -> "Enemy perception range factor". */
  static String humanize(final String key) {
    final String spaced = key.replaceAll("([a-z0-9])([A-Z])", "$1 $2").toLowerCase();
    return spaced.isEmpty() ? key : Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
  }

  static boolean known(final String dottedKey) {
    return INFO.containsKey(EnshroudedSettings.shortKey(dottedKey));
  }
}
