package com.projects.destiny;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class DestinyTools {
  private static final Logger logger = LoggerFactory.getLogger(DestinyTools.class);

  
  private static final Map<String, JsonObject> MEMBERSHIP_CACHE = new ConcurrentHashMap<>();

  
  private static final Set<Long> GEAR_BUCKETS = Set.of(
      1498876634L,      2465295065L,      953998645L,      3448274439L,      3551918588L,      14239492L,      20886954L,      1585787867L,      3284755031L,      4023194814L  );

  private DestinyTools() {}

  
  public static JsonObject handle(final JsonObject req) {
    final String op = req.has("op") ? req.get("op").getAsString().trim().toLowerCase(Locale.US) : "";
    if (!BungieApiClient.isConfigured()) {
      return err("[text kept private]"
          + "[text kept private]");
    }
    try {
      return switch (op) {
        case "player" -> player(req);
        case "loadout" -> loadout(req);
        case "raids" -> raids(req);
        default -> err("unknown op '" + op + "'. available: player, loadout, raids");
      };
    } catch (final Exception e) {
      logger.warn("[DESTINY-TOOL] op '{}' failed: {}", op, e.getMessage());
      return err("destiny op '" + op + "' failed: " + e.getMessage());
    }
  }

  
  private static JsonObject resolveMembership(final JsonObject req) {
    final String raw = str(req, "id").replaceAll("\\s*#\\s*", "#").trim();
    if (raw.isEmpty()) {
      return null;
    }
    final String cacheKey = raw.toLowerCase(Locale.US);
    final JsonObject cached = MEMBERSHIP_CACHE.get(cacheKey);
    if (cached != null) {
      return cached;
    }
    final int hash = raw.lastIndexOf('#');
    JsonArray memberships;
    if (hash > 0 && hash < raw.length() - 1) {
      final int code;
      try {
        code = Integer.parseInt(raw.substring(hash + 1).trim());
      } catch (final NumberFormatException e) {
        return null;
      }
      final JsonObject body = new JsonObject();
      body.addProperty("displayName", raw.substring(0, hash).trim());
      body.addProperty("displayNameCode", code);
      memberships = BungieApiClient
          .postArray("/Destiny2/SearchDestinyPlayerByBungieName/-1/", body).orElse(null);
      if (memberships == null || memberships.isEmpty()) {
        memberships = searchByNamePrefix(raw.substring(0, hash).trim(), code);
      }
    } else {
      memberships = searchByNamePrefix(raw, -1);
    }
    if (memberships == null || memberships.isEmpty()) {
      return null;
    }
    JsonObject pick = memberships.get(0).getAsJsonObject();
    for (final JsonElement el : memberships) {
      final JsonObject m = el.getAsJsonObject();
      final int override = m.has("crossSaveOverride") ? m.get("crossSaveOverride").getAsInt() : 0;
      if (override != 0 && m.get("membershipType").getAsInt() == override) {
        pick = m;
        break;
      }
    }
    final JsonObject membership = new JsonObject();
    membership.addProperty("membershipType", pick.get("membershipType").getAsInt());
    membership.addProperty("membershipId", pick.get("membershipId").getAsString());
    membership.addProperty("name",
        str(pick, "bungieGlobalDisplayName") + "#" + pick.get("bungieGlobalDisplayNameCode"));
    MEMBERSHIP_CACHE.put(cacheKey, membership);
    return membership;
  }

  
  private static JsonArray searchByNamePrefix(final String name, final int code) {
    final JsonObject body = new JsonObject();
    body.addProperty("displayNamePrefix", name);
    final JsonObject resp =
        BungieApiClient.post("/User/Search/GlobalName/0/", body).orElse(null);
    if (resp == null || !resp.has("searchResults")) {
      return null;
    }
    JsonArray fallback = null;
    for (final JsonElement el : resp.getAsJsonArray("searchResults")) {
      final JsonObject result = el.getAsJsonObject();
      final JsonArray dms = result.has("destinyMemberships")
          ? result.getAsJsonArray("destinyMemberships") : null;
      if (dms == null || dms.isEmpty()) {
        continue;
      }
      final boolean nameMatches = name.equalsIgnoreCase(str(result, "bungieGlobalDisplayName"));
      if (code >= 0) {
        if (nameMatches && result.has("bungieGlobalDisplayNameCode")
            && result.get("bungieGlobalDisplayNameCode").getAsInt() == code) {
          return dms;
        }
        continue;
      }
      if (nameMatches) {
        return dms;
      }
      if (fallback == null) {
        fallback = dms;
      }
    }
    return fallback;
  }

  
  private static JsonObject player(final JsonObject req) {
    final JsonObject m = resolveMembership(req);
    if (m == null) {
      return err("[text kept private]");
    }
    final JsonObject profile = getProfile(m, "100,200");
    if (profile == null) {
      return err("profile fetch failed for " + str(m, "name"));
    }
    final JsonObject out = ok();
    out.addProperty("name", str(m, "name"));
    out.addProperty("membershipType", m.get("membershipType").getAsInt());
    out.addProperty("membershipId", str(m, "membershipId"));
    final JsonObject chars = componentData(profile, "characters");
    if (chars == null) {
      out.addProperty("note", "characters are private or unavailable");
      return out;
    }
    final JsonArray characters = new JsonArray();
    for (final Map.Entry<String, JsonElement> e : chars.entrySet()) {
      final JsonObject c = e.getValue().getAsJsonObject();
      final JsonObject row = new JsonObject();
      row.addProperty("characterId", e.getKey());
      row.addProperty("class", className(c));
      row.addProperty("light", c.has("light") ? c.get("light").getAsInt() : 0);
      row.addProperty("hoursPlayed",
          c.has("minutesPlayedTotal") ? c.get("minutesPlayedTotal").getAsLong() / 60 : 0);
      row.addProperty("lastPlayed", str(c, "dateLastPlayed"));
      characters.add(row);
    }
    out.add("characters", characters);
    return out;
  }

  
  private static JsonObject loadout(final JsonObject req) {
    final JsonObject m = resolveMembership(req);
    if (m == null) {
      return err("[text kept private]");
    }
    final JsonObject profile = getProfile(m, "200,205,300,305");
    if (profile == null) {
      return err("profile fetch failed for " + str(m, "name"));
    }
    final JsonObject chars = componentData(profile, "characters");
    final JsonObject equipment = componentData(profile, "characterEquipment");
    if (chars == null || equipment == null) {
      return err("equipment is private or unavailable for " + str(m, "name"));
    }
    final String charId = pickCharacter(chars, str(req, "character"));
    if (charId == null) {
      return err("no matching character (use 'character': titan/hunter/warlock, or omit for "
          + "most recently played)");
    }
    final JsonObject character = chars.getAsJsonObject(charId);
    final JsonObject itemComponents = profile.getAsJsonObject("itemComponents");
    final JsonObject instances = subData(itemComponents, "instances");
    final JsonObject sockets = subData(itemComponents, "sockets");

    final JsonObject out = ok();
    out.addProperty("name", str(m, "name"));
    out.addProperty("class", className(character));
    out.addProperty("light", character.has("light") ? character.get("light").getAsInt() : 0);
    out.addProperty("lastPlayed", str(character, "dateLastPlayed"));
    final JsonArray items = new JsonArray();
    for (final JsonElement el : equipment.getAsJsonObject(charId).getAsJsonArray("items")) {
      final JsonObject item = el.getAsJsonObject();
      final long bucketHash = item.get("bucketHash").getAsLong();
      if (!GEAR_BUCKETS.contains(bucketHash)) {
        continue;      }
      final long itemHash = item.get("itemHash").getAsLong();
      final JsonObject def = BungieApiClient.entity("DestinyInventoryItemDefinition", itemHash);
      final JsonObject row = new JsonObject();
      row.addProperty("slot",
          BungieApiClient.entityName("DestinyInventoryBucketDefinition", bucketHash));
      row.addProperty("name", BungieApiClient.entityName("DestinyInventoryItemDefinition", itemHash));
      if (def != null) {
        row.addProperty("type", str(def, "itemTypeDisplayName"));
        if (def.has("inventory")) {
          row.addProperty("tier", str(def.getAsJsonObject("inventory"), "tierTypeName"));
        }
      }
      final String instanceId = str(item, "itemInstanceId");
      if (instances != null && instances.has(instanceId)) {
        final JsonObject inst = instances.getAsJsonObject(instanceId);
        if (inst.has("primaryStat") && inst.get("primaryStat").isJsonObject()) {
          row.addProperty("power", inst.getAsJsonObject("primaryStat").get("value").getAsInt());
        }
      }
      if (sockets != null && sockets.has(instanceId)) {
        final JsonArray perks = new JsonArray();
        for (final JsonElement sEl : sockets.getAsJsonObject(instanceId).getAsJsonArray("sockets")) {
          final JsonObject socket = sEl.getAsJsonObject();
          if (!socket.has("plugHash")
              || (socket.has("isVisible") && !socket.get("isVisible").getAsBoolean())) {
            continue;
          }
          final String plug = BungieApiClient.entityName(
              "DestinyInventoryItemDefinition", socket.get("plugHash").getAsLong());
          if (isNoisePlug(plug)) {
            continue;
          }
          perks.add(plug);
          if (perks.size() >= 14) {
            break;
          }
        }
        if (!perks.isEmpty()) {
          row.add("perks", perks);
        }
      }
      items.add(row);
    }
    out.add("items", items);
    return out;
  }

  
  private static JsonObject raids(final JsonObject req) {
    final JsonObject m = resolveMembership(req);
    if (m == null) {
      return err("[text kept private]");
    }
    final Map<Long, String[]> catalog = BungieApiClient.raidActivities();
    if (catalog.isEmpty()) {
      return err("raid activity catalog unavailable (manifest unreachable)");
    }
    final JsonObject profile = getProfile(m, "200");
    final JsonObject chars = profile == null ? null : componentData(profile, "characters");
    if (chars == null) {
      return err("characters are private or unavailable for " + str(m, "name"));
    }
    final Map<String, Long> raidClears = new LinkedHashMap<>();
    final Map<String, Long> dungeonClears = new LinkedHashMap<>();
    final String base = "/Destiny2/" + m.get("membershipType").getAsInt()
        + "/Account/" + str(m, "membershipId") + "/Character/";
    for (final String charId : chars.keySet()) {
      final JsonObject stats = BungieApiClient
          .get(base + charId + "/Stats/AggregateActivityStats/").orElse(null);
      if (stats == null || !stats.has("activities")) {
        continue;
      }
      for (final JsonElement el : stats.getAsJsonArray("activities")) {
        final JsonObject activity = el.getAsJsonObject();
        final String[] entry = catalog.get(activity.get("activityHash").getAsLong());
        if (entry == null) {
          continue;
        }
        final long clears = (long) activity.getAsJsonObject("values")
            .getAsJsonObject("activityCompletions").getAsJsonObject("basic")
            .get("value").getAsDouble();
        if (clears <= 0) {
          continue;
        }
        final Map<String, Long> target = "raid".equals(entry[0]) ? raidClears : dungeonClears;
        target.merge(entry[1], clears, Long::sum);
      }
    }
    final JsonObject out = ok();
    out.addProperty("name", str(m, "name"));
    out.add("raids", toSortedArray(raidClears));
    out.addProperty("raid_total", raidClears.values().stream().mapToLong(Long::longValue).sum());
    out.add("dungeons", toSortedArray(dungeonClears));
    out.addProperty("dungeon_total",
        dungeonClears.values().stream().mapToLong(Long::longValue).sum());
    return out;
  }

  // --- helpers --------------------------------------------------------------

  private static JsonObject getProfile(final JsonObject membership, final String components) {
    return BungieApiClient.get("/Destiny2/" + membership.get("membershipType").getAsInt()
        + "/Profile/" + str(membership, "membershipId") + "/?components=" + components)
        .orElse(null);
  }

  
  private static JsonObject componentData(final JsonObject profile, final String component) {
    if (profile == null || !profile.has(component)) {
      return null;
    }
    final JsonObject wrapper = profile.getAsJsonObject(component);
    return wrapper.has("data") && wrapper.get("data").isJsonObject()
        ? wrapper.getAsJsonObject("data") : null;
  }

  private static JsonObject subData(final JsonObject itemComponents, final String key) {
    return itemComponents == null ? null : componentData(itemComponents, key);
  }

  
  private static String pickCharacter(final JsonObject chars, final String wanted) {
    final String want = wanted.toLowerCase(Locale.US);
    String best = null;
    String bestPlayed = "";
    for (final Map.Entry<String, JsonElement> e : chars.entrySet()) {
      final JsonObject c = e.getValue().getAsJsonObject();
      if (!want.isEmpty()) {
        if (className(c).toLowerCase(Locale.US).startsWith(want)) {
          return e.getKey();
        }
        continue;
      }
      final String played = str(c, "dateLastPlayed");
      if (played.compareTo(bestPlayed) > 0) {
        bestPlayed = played;
        best = e.getKey();
      }
    }
    return best;
  }

  private static String className(final JsonObject character) {
    final int classType = character.has("classType") ? character.get("classType").getAsInt() : -1;
    return switch (classType) {
      case 0 -> "Titan";
      case 1 -> "Hunter";
      case 2 -> "Warlock";
      default -> "Unknown";
    };
  }

  
  private static boolean isNoisePlug(final String name) {
    final String n = name.toLowerCase(Locale.US);
    return n.startsWith("#") || n.contains("shader") || n.contains("tracker")
        || n.startsWith("empty") || n.contains("default ornament")
        || n.contains("restore defaults") || n.contains("change energy type");
  }

  private static JsonArray toSortedArray(final Map<String, Long> clears) {
    final List<Map.Entry<String, Long>> sorted = new ArrayList<>(clears.entrySet());
    sorted.sort(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()));
    final JsonArray arr = new JsonArray();
    for (final Map.Entry<String, Long> e : sorted) {
      final JsonObject row = new JsonObject();
      row.addProperty("name", e.getKey());
      row.addProperty("clears", e.getValue());
      arr.add(row);
    }
    return arr;
  }

  private static String str(final JsonObject o, final String key) {
    return o.has(key) && !o.get(key).isJsonNull() && o.get(key).isJsonPrimitive()
        ? o.get(key).getAsString().trim() : "";
  }

  private static JsonObject ok() {
    final JsonObject o = new JsonObject();
    o.addProperty("ok", true);
    return o;
  }

  private static JsonObject err(final String message) {
    final JsonObject o = new JsonObject();
    o.addProperty("ok", false);
    o.addProperty("error", message);
    return o;
  }
}
