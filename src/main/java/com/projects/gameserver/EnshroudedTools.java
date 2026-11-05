package com.projects.gameserver;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bridge op ({@code action: "enshrouded"}) that lets the chat claude process run the Enshrouded
 * server: status, start/stop/restart/update, log, and reading/changing settings.
 *
 *
 * <p>Ops: {@code status}, {@code start}, {@code stop}, {@code restart}, {@code update}, {@code log}
 * {lines}, {@code settings}, {@code set} {changes:{key:value}}. Stop/restart need {@code
 * confirm:true} while players are online, same rule as the buttons.
 *
 * <p>{@code game} {path, query} reads the host's world data ({@code /game/*}: recipes, storage,
 * players, zones, nearest...). The handoff marks those read-only and fine for the LLM.
 */
public final class EnshroudedTools {
  private EnshroudedTools() {}

  public static JsonObject handle(final JsonObject req) {
    final String op = req.has("op") ? req.get("op").getAsString().trim().toLowerCase() : "";
    return switch (op) {
      case "status" -> status();
      case "start", "update" -> action(op);
      case "stop", "restart" -> {
        final int players = EnshroudedStatusMonitor.lastPlayers();
        final boolean confirmed = req.has("confirm") && req.get("confirm").getAsBoolean();
        if (players > 0 && !confirmed) {
          yield err(players + " player(s) are online. Tell the user, and only if they still want"
              + " it re-run with \"confirm\":true.");
        }
        yield action(op);
      }
      case "log" -> log(req.has("lines") ? req.get("lines").getAsInt() : 60);
      case "settings" -> settings();
      case "set" -> set(req);
      case "game" -> game(req);
      default -> err("unknown op '" + op
          + "'. ops: status start stop restart update log settings set game");
    };
  }

  
  public static JsonObject ownerHealth(final String userId) {
    if (!com.projects.botconfig.AiConfig.CODER_ID.equals(userId)) {
      return err("not available");
    }
    final EnshroudedApi.Reply r = EnshroudedApi.health();
    final JsonObject j = r.json();
    if (!r.ok() || j == null) {
      return err(r.describe());
    }
    final JsonObject out = ok();
    out.add("health", j);
    return out;
  }

  private static JsonObject status() {
    final EnshroudedApi.Reply r = EnshroudedApi.status();
    final JsonObject j = r.json();
    if (!r.ok() || j == null) {
      return err(r.describe());
    }
    final JsonObject out = ok();
    out.add("status", j);
    return out;
  }

  private static JsonObject action(final String op) {
    final EnshroudedApi.Reply r = EnshroudedApi.action(op);
    EnshroudedStatusMonitor.refreshSoon();
    if (!r.ok()) {
      return err(r.describe());
    }
    final JsonObject out = ok();
    out.addProperty("result", r.describe());
    if ("update".equals(op)) {
      out.addProperty("note", "update runs in the background (stop, SteamCMD, start; minutes)."
          + " Check op=status: busy is non-null until it finishes. The live status post in"
          + " pepito shows progress too.");
    }
    return out;
  }

  private static JsonObject log(final int lines) {
    final EnshroudedApi.Reply r = EnshroudedApi.log(lines);
    if (!r.ok()) {
      return err(r.describe());
    }
    final JsonObject out = ok();
    out.addProperty("log", r.body());
    return out;
  }

  private static JsonObject settings() {
    final EnshroudedApi.Reply r = EnshroudedApi.settings();
    final JsonObject j = r.json();
    if (!r.ok() || j == null) {
      return err(r.describe());
    }
    final JsonObject out = ok();
    final JsonObject editable = new JsonObject();
    for (final EnshroudedSettings.Entry e : EnshroudedSettings.editable(j)) {
      final JsonObject v = new JsonObject();
      final EnshroudedSettingInfo.Info info = EnshroudedSettingInfo.of(e.key());
      v.addProperty("name", info.name());
      if (!info.effect().isEmpty()) {
        v.addProperty("effect", info.effect());
      }
      v.add("value", e.value());
      v.addProperty("shown_as", EnshroudedSettings.display(e.key(), e.value()));
      final String hint = EnshroudedSettings.hint(e.key(), e.value());
      if (!hint.isEmpty()) {
        v.addProperty("accepts", hint);
      }
      editable.add(e.key(), v);
    }
    out.add("editable", editable);
    final JsonArray ro = new JsonArray();
    EnshroudedSettings.readOnly(j).forEach(ro::add);
    out.add("read_only", ro);
    out.addProperty("note", "Changes apply on the next restart. gameSettings only take effect"
        + " when gameSettingsPreset is Custom (op=set switches it automatically).");
    return out;
  }

  /**
   * {@code changes} maps keys (dotted, or bare like {@code enemyDamageFactor}) to values; also
   * accepts a single {@code key} + {@code value}. All-or-nothing, like the host.
   */
  private static JsonObject set(final JsonObject req) {
    final JsonObject changes = new JsonObject();
    if (req.has("changes") && req.get("changes").isJsonObject()) {
      req.getAsJsonObject("changes").entrySet()
          .forEach(e -> changes.add(e.getKey(), e.getValue()));
    } else if (req.has("changes") && req.get("changes").isJsonPrimitive()) {
      // Claude sometimes passes the object as a JSON string
      try {
        final JsonElement p = JsonParser.parseString(req.get("changes").getAsString());
        if (p.isJsonObject()) {
          p.getAsJsonObject().entrySet().forEach(e -> changes.add(e.getKey(), e.getValue()));
        }
      } catch (final RuntimeException ignored) {
        // fall through to the empty check
      }
    }
    if (req.has("key") && req.has("value")) {
      changes.add(req.get("key").getAsString(), req.get("value"));
    }
    if (changes.isEmpty()) {
      return err("set needs \"changes\":{\"key\":value,...} (or \"key\" + \"value\")");
    }
    final EnshroudedApi.Reply cur = EnshroudedApi.settings();
    final JsonObject current = cur.json();
    if (!cur.ok() || current == null) {
      return err("couldn't read current settings: " + cur.describe());
    }
    final Map<String, JsonElement> parsed = new LinkedHashMap<>();
    final JsonArray problems = new JsonArray();
    for (final var e : changes.entrySet()) {
      final String key = EnshroudedSettings.resolveKey(current, e.getKey());
      if (key == null || EnshroudedSettings.editable(current).stream()
          .noneMatch(x -> x.key().equals(key))) {
        problems.add("'" + e.getKey() + "' is not an editable setting");
        continue;
      }
      try {
        parsed.put(key, EnshroudedSettings.parse(key, e.getValue(),
            EnshroudedSettings.lookup(current, key)));
      } catch (final IllegalArgumentException ex) {
        problems.add(ex.getMessage());
      }
    }
    if (!problems.isEmpty()) {
      final JsonObject out = err("nothing changed - fix these and retry");
      out.add("problems", problems);
      return out;
    }
    final EnshroudedSettings.Prepared p = EnshroudedSettings.prepare(current, parsed);
    final EnshroudedApi.Reply r = EnshroudedApi.postSettings(p.patch());
    final JsonObject j = r.json();
    final List<String> hostErrors = EnshroudedControls.errors(j);
    if (!r.ok() || !hostErrors.isEmpty()) {
      final JsonObject out = err("host refused, nothing changed: "
          + (hostErrors.isEmpty() ? r.describe() : String.join("; ", hostErrors)));
      out.add("sent", p.patch());
      return out;
    }
    final JsonObject out = ok();
    final JsonObject changed = new JsonObject();
    for (final var e : parsed.entrySet()) {
      changed.addProperty(e.getKey(),
          EnshroudedSettings.display(e.getKey(), EnshroudedSettings.lookup(current, e.getKey()))
              + " -> " + EnshroudedSettings.display(e.getKey(), e.getValue()));
    }
    out.add("changed", changed);
    if (!p.notes().isEmpty()) {
      final JsonArray notes = new JsonArray();
      p.notes().forEach(notes::add);
      out.add("notes", notes);
    }
    out.addProperty("apply", "takes effect on the next restart (op=restart)");
    if (j != null && j.has("note") && !j.get("note").isJsonNull()) {
      out.add("host_note", j.get("note"));
    }
    return out;
  }

  static final String GAME_PATHS = "context sessions summary players bases recipes recipe items"
      + " stations zones where places progress finds nearest storage chests machines placed events"
      + " version";
  // Big answers (recipes status=all) would flood Claude's context; it can narrow with q/limit.
  private static final int GAME_MAX_CHARS = 40_000;

  /**
   * {@code path} is a /game/ path like {@code recipe} (a leading "/game/" and an inline
   * "?q=..." are tolerated); {@code query} is an object of query params.
   */
  private static JsonObject game(final JsonObject req) {
    String path = req.has("path") ? req.get("path").getAsString().trim() : "";
    path = path.replaceFirst("^/?(game/)?", "");
    final Map<String, String> params = new LinkedHashMap<>();
    final int qi = path.indexOf('?');
    if (qi >= 0) {
      for (final String pair : path.substring(qi + 1).split("&")) {
        final int eq = pair.indexOf('=');
        if (eq > 0) {
          params.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
              URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
      }
      path = path.substring(0, qi);
    }
    if (req.has("query") && req.get("query").isJsonObject()) {
      for (final var e : req.getAsJsonObject("query").entrySet()) {
        final JsonElement v = e.getValue();
        params.put(e.getKey(), v.isJsonPrimitive() ? v.getAsString() : v.toString());
      }
    }
    if (!path.matches("[a-z]+")) {
      return err("game needs \"path\": one of " + GAME_PATHS);
    }
    final EnshroudedApi.Reply r = EnshroudedApi.game(path, params);
    if (!r.ok()) {
      return err(r.code() == 503
          ? "the world data service is still loading (laptop just restarted); retry in ~10 s"
          : r.describe());
    }
    final JsonObject out = ok();
    if (r.body().length() > GAME_MAX_CHARS) {
      out.addProperty("data", r.body().substring(0, GAME_MAX_CHARS));
      out.addProperty("truncated", "answer was " + r.body().length()
          + " chars; narrow it with q / limit / status");
      return out;
    }
    try {
      out.add("data", JsonParser.parseString(r.body()));
    } catch (final RuntimeException e) {
      out.addProperty("data", r.body());
    }
    return out;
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
