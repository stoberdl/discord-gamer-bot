package com.projects.gameserver;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure (no network, no Discord) model of the Enshrouded server config as the host's {@code GET
 * /settings} returns it: which keys are editable, how to show and parse each value, and how to turn
 * a set of dotted-key edits into the nested patch {@code POST /settings} takes. Shared by the
 * settings editor buttons ({@link EnshroudedControls}) and Claude's bridge op ({@link
 * EnshroudedTools}) so both validate the same way.
 */
public final class EnshroudedSettings {
  /** Top-level keys the host API accepts. Everything else in the file is shown read-only. */
  static final List<String> TOP_EDITABLE =
      List.of("name", "slotCount", "gameSettingsPreset", "enableVoiceChat", "enableTextChat",
          "voiceChatMode");

  static final String PRESET = "gameSettingsPreset";
  static final String GAME = "gameSettings";

  /**
   * Allowed values for string settings. Used for case-fixing and as hints; a list is only
   * enforced while the file's current value is in it, so a stale list can't block a real value.
   */
  static final Map<String, List<String>> KNOWN_OPTIONS = Map.of(
      "voiceChatMode", List.of("Proximity", "Global"),
      PRESET, List.of("Default", "Relaxed", "Hard", "Survival", "Custom"),
      "gameSettings.tombstoneMode", List.of("AddBackpackMaterials", "Everything", "NoTombstone"),
      "gameSettings.weatherFrequency", List.of("Disabled", "Rare", "Normal", "Often"),
      "gameSettings.fishingDifficulty", List.of("VeryEasy", "Easy", "Normal", "Hard", "VeryHard"),
      // "Automatic" is the live server's value (1.0); the host does not validate these strings
      "gameSettings.randomSpawnerAmount",
          List.of("Automatic", "Few", "Normal", "Many", "Extreme"),
      "gameSettings.aggroPoolAmount", List.of("Few", "Normal", "Many", "Extreme"),
      "gameSettings.tamingStartleRepercussion",
          List.of("KeepProgress", "LoseSomeProgress", "LoseAllProgress"),
      "gameSettings.curseModifier", List.of("Easy", "Normal", "Hard"));

  private static final long NANOS_PER_SEC = 1_000_000_000L;
  private static final Pattern DURATION_PART = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*([dhms])");

  /** One editable setting: dotted key (e.g. {@code gameSettings.enemyDamageFactor}) + value. */
  public record Entry(String key, JsonElement value) {}

  /** A titled block of keys: one entry in the editor's category dropdown. */
  public record Group(String title, List<String> keys) {}

  /** A patch ready to POST, plus anything the caller should tell the user about it. */
  public record Prepared(JsonObject patch, List<String> notes) {}

  private EnshroudedSettings() {}

  /** Every editable setting in file order: the top-level ones, then each gameSettings key. */
  public static List<Entry> editable(final JsonObject settings) {
    final List<Entry> out = new ArrayList<>();
    for (final String k : TOP_EDITABLE) {
      if (settings.has(k) && settings.get(k).isJsonPrimitive()) {
        out.add(new Entry(k, settings.get(k)));
      }
    }
    if (settings.has(GAME) && settings.get(GAME).isJsonObject()) {
      for (final var e : settings.getAsJsonObject(GAME).entrySet()) {
        if (e.getValue().isJsonPrimitive()) {
          out.add(new Entry(GAME + "." + e.getKey(), e.getValue()));
        }
      }
    }
    return out;
  }

  /** Everything else in the file (ports, paths, groups...) as display lines; not editable. */
  public static List<String> readOnly(final JsonObject settings) {
    final List<String> out = new ArrayList<>();
    for (final var e : settings.entrySet()) {
      final String k = e.getKey();
      if (TOP_EDITABLE.contains(k) || GAME.equals(k)) {
        continue;
      }
      final JsonElement v = e.getValue();
      if (v.isJsonPrimitive()) {
        out.add(k + ": " + v.getAsString());
      } else if (v.isJsonArray()) {
        final List<String> names = new ArrayList<>();
        for (final JsonElement item : v.getAsJsonArray()) {
          if (item.isJsonObject() && item.getAsJsonObject().has("name")) {
            names.add(item.getAsJsonObject().get("name").getAsString());
          } else if (item.isJsonPrimitive()) {
            names.add(item.getAsString());
          }
        }
        out.add(k + ": " + (names.isEmpty() ? v.getAsJsonArray().size() + " entries"
            : String.join(", ", names)));
      } else if (v.isJsonObject()) {
        out.add(k + ": {" + v.getAsJsonObject().size() + " keys}");
      }
    }
    return out;
  }

  /** One dropdown choice: what the user sees, and the text {@link #parse} turns into the value. */
  public record Choice(String label, String value) {}

  /**
   * Settings grouped by what they're about, for the editor's category dropdown.
   *
   */
  public static List<Group> categories(final List<Entry> entries) {
    final Map<String, List<String>> byCat = new LinkedHashMap<>();
    for (final String c : List.of("Server", "Chat", "Player", "Enemies & Combat", "World & Time",
        "Progression", "Survival & Resources", "Other")) {
      byCat.put(c, new ArrayList<>());
    }
    for (final Entry e : entries) {
      byCat.get(category(e.key())).add(e.key());
    }
    final List<Group> out = new ArrayList<>();
    for (final var e : byCat.entrySet()) {
      final List<String> keys = e.getValue();
      for (int i = 0; i < keys.size(); i += 25) { // a dropdown holds 25 options
        out.add(new Group(e.getKey() + (i == 0 ? "" : " " + (i / 25 + 1)),
            keys.subList(i, Math.min(keys.size(), i + 25))));
      }
    }
    out.removeIf(g -> g.keys().isEmpty());
    return out;
  }

  static String category(final String dottedKey) {
    if (!dottedKey.startsWith(GAME + ".")) {
      return dottedKey.toLowerCase(Locale.ROOT).contains("chat") ? "Chat" : "Server";
    }
    final String k = shortKey(dottedKey).toLowerCase(Locale.ROOT);
    if (k.startsWith("player")) {
      return "Player";
    }
    if (k.startsWith("enemy") || k.startsWith("boss") || k.contains("aggro")
        || k.contains("threat") || k.contains("spawner") || k.contains("pacify")
        || k.contains("taming")) {
      return "Enemies & Combat";
    }
    if (k.contains("daytime") || k.contains("nighttime") || k.contains("weather")
        || k.contains("shroud") || k.contains("curse") || k.contains("tombstone")
        || k.contains("glider")) {
      return "World & Time";
    }
    if (k.startsWith("experience") || k.startsWith("perk")) {
      return "Progression";
    }
    if (k.contains("mining") || k.contains("plant") || k.contains("resource")
        || k.contains("factory") || k.contains("fishing") || k.contains("food")
        || k.contains("hunger") || k.contains("starving") || k.contains("durability")) {
      return "Survival & Resources";
    }
    return "Other";
  }

  private static final List<String> FACTORS =
      List.of("0.1", "0.25", "0.5", "0.75", "1", "1.25", "1.5", "2", "2.5", "3", "4", "5");
  private static final List<String> DURATIONS =
      List.of("5m", "10m", "15m", "20m", "30m", "45m", "1h", "1h30m", "2h", "3h");

  /**
   * The dropdown options for a setting (at most 25, current value always included), or an empty
   * list when only typing makes sense (free text like the server name).
   */
  public static List<Choice> choices(final String dottedKey, final JsonElement current) {
    if (current == null || !current.isJsonPrimitive()) {
      return List.of();
    }
    final JsonPrimitive p = current.getAsJsonPrimitive();
    final String now = display(dottedKey, current);
    final List<String> values = new ArrayList<>();
    if (p.isBoolean()) {
      return List.of(new Choice("On", "true"), new Choice("Off", "false"));
    }
    final List<String> opts = KNOWN_OPTIONS.get(dottedKey);
    if (opts != null) {
      values.addAll(opts);
      if (!values.contains(now)) {
        values.add(0, now);
      }
    } else if (p.isNumber()) {
      if (dottedKey.equals("slotCount")) {
        for (int i = 1; i <= 16; i++) {
          values.add(String.valueOf(i));
        }
      } else if (isDuration(dottedKey, current)) {
        values.addAll(DURATIONS);
      } else if (isMultiplier(dottedKey) || !isIntegral(p)) {
        values.addAll(FACTORS);
      }
      if (!values.isEmpty() && !values.contains(now)) {
        // "1.0" in the file and "1" in the list are the same choice: show the file's spelling
        final double n = sortKey(dottedKey, current, now);
        values.removeIf(v -> sortKey(dottedKey, current, v) == n);
        values.add(now);
        values.sort(java.util.Comparator.comparingDouble(v -> sortKey(dottedKey, current, v)));
      }
    }
    final List<Choice> out = new ArrayList<>();
    for (final String v : values.subList(0, Math.min(25, values.size()))) {
      out.add(new Choice(v, v));
    }
    return out;
  }

  private static double sortKey(final String key, final JsonElement current, final String v) {
    try {
      return isDuration(key, current) ? parseDuration(key, v) : Double.parseDouble(v);
    } catch (final RuntimeException e) {
      return Double.MAX_VALUE;
    }
  }

  /** The value at a dotted key, or null. */
  public static JsonElement lookup(final JsonObject settings, final String dottedKey) {
    JsonElement cur = settings;
    for (final String part : dottedKey.split("\\.")) {
      if (cur == null || !cur.isJsonObject() || !cur.getAsJsonObject().has(part)) {
        return null;
      }
      cur = cur.getAsJsonObject().get(part);
    }
    return cur;
  }

  /** Last segment of a dotted key: the name people actually type. */
  public static String shortKey(final String dottedKey) {
    final int i = dottedKey.lastIndexOf('.');
    return i < 0 ? dottedKey : dottedKey.substring(i + 1);
  }

  /** Resolves a bare key like {@code enemyDamageFactor} to {@code gameSettings.enemyDamageFactor}. */
  public static String resolveKey(final JsonObject settings, final String key) {
    if (lookup(settings, key) != null) {
      return key;
    }
    for (final Entry e : editable(settings)) {
      if (shortKey(e.key()).equalsIgnoreCase(key) || e.key().equalsIgnoreCase(key)) {
        return e.key();
      }
    }
    return null;
  }

  static boolean isDuration(final String dottedKey, final JsonElement current) {
    final String k = shortKey(dottedKey);
    return current != null && current.isJsonPrimitive() && current.getAsJsonPrimitive().isNumber()
        && (k.endsWith("Duration") || k.equals("fromHungerToStarving"));
  }

  /** How a value reads in the embed and is prefilled in the editor (durations as 30m etc.). */
  public static String display(final String dottedKey, final JsonElement value) {
    if (value == null || value.isJsonNull()) {
      return "-";
    }
    if (isDuration(dottedKey, value)) {
      return formatDuration(value.getAsLong());
    }
    return value.getAsString();
  }

  /** Placeholder hint for the editor input. */
  public static String hint(final String dottedKey, final JsonElement current) {
    final List<String> opts = KNOWN_OPTIONS.get(dottedKey);
    if (opts != null) {
      return String.join(" | ", opts);
    }
    if (current == null || !current.isJsonPrimitive()) {
      return "";
    }
    final JsonPrimitive p = current.getAsJsonPrimitive();
    if (p.isBoolean()) {
      return "true | false";
    }
    if (isDuration(dottedKey, current)) {
      return "duration, e.g. 30m, 1h30m, 90s";
    }
    if (p.isNumber()) {
      if (dottedKey.equals("slotCount")) {
        return "1-16";
      }
      return isIntegral(p) ? "whole number" : "number, e.g. 1.5";
    }
    return dottedKey.equals("name") ? "1-64 characters" : "text";
  }

  /**
   * Parses typed text (or a JSON value from Claude) into the same JSON type as the current value.
   *
   * @throws IllegalArgumentException with a message fit to show a user
   */
  public static JsonElement parse(final String dottedKey, final JsonElement input,
      final JsonElement current) {
    if (current == null || !current.isJsonPrimitive()) {
      throw new IllegalArgumentException(dottedKey + " is not an editable setting");
    }
    final JsonPrimitive cur = current.getAsJsonPrimitive();
    final String text = input == null || input.isJsonNull() ? "" : input.getAsString().trim();
    if (cur.isBoolean()) {
      return switch (text.toLowerCase(Locale.ROOT)) {
        case "true", "on", "yes", "1", "enabled", "enable" -> new JsonPrimitive(true);
        case "false", "off", "no", "0", "disabled", "disable" -> new JsonPrimitive(false);
        default -> throw new IllegalArgumentException(shortKey(dottedKey) + " must be true or false");
      };
    }
    if (cur.isNumber()) {
      if (isDuration(dottedKey, current)) {
        if (input != null && input.isJsonPrimitive() && input.getAsJsonPrimitive().isNumber()) {
          return checkDuration(dottedKey, input.getAsLong());
        }
        return checkDuration(dottedKey, parseDuration(dottedKey, text));
      }
      try {
        if (isIntegral(cur) && !(isMultiplier(dottedKey) && !text.matches("-?\\d+"))) {
          final long v = Long.parseLong(text);
          if (dottedKey.equals("slotCount") && (v < 1 || v > 16)) {
            throw new IllegalArgumentException("slotCount must be 1-16");
          }
          return new JsonPrimitive(v);
        }
        final double d = Double.parseDouble(text);
        if (Double.isNaN(d) || Double.isInfinite(d)) {
          throw new NumberFormatException();
        }
        return new JsonPrimitive(d);
      } catch (final NumberFormatException e) {
        throw new IllegalArgumentException(shortKey(dottedKey) + " must be a "
            + (isIntegral(cur) ? "whole number" : "number") + ", got '" + text + "'");
      }
    }
    // string
    if (dottedKey.equals("name") && (text.isEmpty() || text.length() > 64)) {
      throw new IllegalArgumentException("name must be 1-64 characters");
    }
    final List<String> opts = KNOWN_OPTIONS.get(dottedKey);
    if (opts != null) {
      for (final String o : opts) {
        if (o.equalsIgnoreCase(text)) {
          return new JsonPrimitive(o);
        }
      }
      if (opts.contains(cur.getAsString())) {
        throw new IllegalArgumentException(shortKey(dottedKey) + " must be one of "
            + String.join(", ", opts));
      }
    }
    if (text.isEmpty()) {
      throw new IllegalArgumentException(shortKey(dottedKey) + " can't be empty");
    }
    return new JsonPrimitive(text);
  }

  /**
   * Builds the nested patch for a set of already-parsed edits. Game settings only take effect on
   * the Custom preset, so when any change and the preset isn't (and isn't being set to) Custom,
   * the patch also switches it to Custom and says so.
   */
  public static Prepared prepare(final JsonObject current, final Map<String, JsonElement> changes) {
    final Map<String, JsonElement> all = new LinkedHashMap<>(changes);
    final List<String> notes = new ArrayList<>();
    final boolean touchesGame = all.keySet().stream().anyMatch(k -> k.startsWith(GAME + "."));
    final JsonElement presetNow = all.containsKey(PRESET) ? all.get(PRESET) : current.get(PRESET);
    if (touchesGame && presetNow != null && !"Custom".equals(presetNow.getAsString())) {
      all.put(PRESET, new JsonPrimitive("Custom"));
      notes.add("preset switched " + presetNow.getAsString()
          + " -> Custom (game settings only apply on Custom)");
    }
    final JsonObject patch = new JsonObject();
    for (final var e : all.entrySet()) {
      final String[] parts = e.getKey().split("\\.");
      JsonObject node = patch;
      for (int i = 0; i < parts.length - 1; i++) {
        if (!node.has(parts[i])) {
          node.add(parts[i], new JsonObject());
        }
        node = node.getAsJsonObject(parts[i]);
      }
      node.add(parts[parts.length - 1], e.getValue());
    }
    return new Prepared(patch, notes);
  }

  /** Multipliers are stored as whole numbers (1) but take decimals; the host accepts 0.5 there. */
  static boolean isMultiplier(final String dottedKey) {
    final String k = shortKey(dottedKey);
    return k.endsWith("Factor") || k.equals("threatBonus");
  }

  static boolean isIntegral(final JsonPrimitive p) {
    final String s = p.getAsString();
    return !s.contains(".") && !s.contains("e") && !s.contains("E");
  }

  /** "1h30m", "45m", "90s", "2d" or raw nanoseconds into nanoseconds. */
  static long parseDuration(final String dottedKey, final String text) {
    final String t = text.toLowerCase(Locale.ROOT).replace(" ", "");
    if (t.matches("\\d+")) {
      return Long.parseLong(t); // raw nanoseconds, as stored in the file
    }
    final Matcher m = DURATION_PART.matcher(t);
    double seconds = 0;
    int end = 0;
    while (m.find()) {
      if (m.start() != end) {
        break;
      }
      end = m.end();
      final double n = Double.parseDouble(m.group(1));
      seconds += switch (m.group(2)) {
        case "d" -> n * 86400;
        case "h" -> n * 3600;
        case "m" -> n * 60;
        default -> n;
      };
    }
    if (end == 0 || end != t.length()) {
      throw new IllegalArgumentException(shortKey(dottedKey)
          + " needs a duration like 30m, 1h30m or 90s, got '" + text + "'");
    }
    return Math.round(seconds * NANOS_PER_SEC);
  }

  private static JsonPrimitive checkDuration(final String dottedKey, final long nanos) {
    if (nanos < NANOS_PER_SEC) {
      throw new IllegalArgumentException(shortKey(dottedKey)
          + " is in nanoseconds; use a unit like 30m (a bare number under 1s is almost surely a"
          + " mistake)");
    }
    return new JsonPrimitive(nanos);
  }

  static String formatDuration(final long nanos) {
    long s = nanos / NANOS_PER_SEC;
    if (s == 0) {
      return nanos + "ns";
    }
    final StringBuilder sb = new StringBuilder();
    final long h = s / 3600;
    s %= 3600;
    final long m = s / 60;
    s %= 60;
    if (h > 0) {
      sb.append(h).append('h');
    }
    if (m > 0) {
      sb.append(m).append('m');
    }
    if (s > 0) {
      sb.append(s).append('s');
    }
    return sb.toString();
  }
}
