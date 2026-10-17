package com.projects.gameserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.modals.Modal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Settings model, host client, Claude's bridge op and the editor embed, against a fake host. */
class EnshroudedControlTest {

  /** The shape GET /settings returns (enshrouded_server.json minus passwords). */
  static final String SETTINGS = """
      {"name":"Crew Server","saveDirectory":"./savegame","logDirectory":"./logs",
       "ip":"0.0.0.0","queryPort":15637,"slotCount":16,"voiceChatMode":"Proximity",
       "enableVoiceChat":false,"enableTextChat":false,"gameSettingsPreset":"Default",
       "gameSettings":{"playerHealthFactor":1,"playerManaFactor":1,"enableDurability":true,
         "enemyDamageFactor":1.0,"enemyHealthFactor":1.0,"tombstoneMode":"AddBackpackMaterials",
         "dayTimeDuration":1800000000000,"nightTimeDuration":720000000000,
         "fromHungerToStarving":600000000000,"curseModifier":"Normal","weirdNewThing":"Zorp"},
       "userGroups":[{"name":"Admin"},{"name":"Friend"},{"name":"Guest"}],"bannedAccounts":[]}
      """;

  private HttpServer server;
  private final List<String> seen = new ArrayList<>();
  private volatile String lastBody;
  private volatile String settingsReply = "{\"changed\":{},\"errors\":[],\"note\":\"applies on restart\"}";

  static JsonObject settings() {
    return JsonParser.parseString(SETTINGS).getAsJsonObject();
  }

  @BeforeEach
  void fakeHost() throws Exception {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", ex -> {
      final String auth = ex.getRequestHeaders().getFirst("Authorization");
      seen.add(ex.getRequestMethod() + " " + ex.getRequestURI() + " " + auth);
      final String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      String out;
      int code = 200;
      if (!"Bearer test-token".equals(auth)) {
        code = 401;
        out = "{\"error\":\"bad token\"}";
      } else {
        final String path = ex.getRequestURI().getPath();
        if (path.equals("/settings") && ex.getRequestMethod().equals("GET")) {
          out = SETTINGS;
        } else if (path.equals("/settings")) {
          lastBody = body;
          out = settingsReply;
        } else if (path.equals("/status")) {
          out = "{\"running\":true,\"pid\":42,\"ram_mb\":5120,\"uptime_min\":75,"
              + "\"query\":{\"players\":0,\"max\":16},\"busy\":null,\"address\":\"x.ply.gg:5015\"}";
        } else if (path.equals("/log")) {
          out = "line one\nline two";
        } else if (path.equals("/restart")) {
          code = 409;
          out = "{\"busy\":\"update in progress\"}";
        } else {
          out = "{\"result\":\"started, accepting players\"}";
        }
      }
      final byte[] b = out.getBytes(StandardCharsets.UTF_8);
      ex.sendResponseHeaders(code, b.length);
      ex.getResponseBody().write(b);
      ex.close();
    });
    server.start();
    EnshroudedApi.urlOverride = "http://127.0.0.1:" + server.getAddress().getPort();
    EnshroudedApi.tokenOverride = "test-token";
  }

  @AfterEach
  void stop() {
    server.stop(0);
    EnshroudedApi.urlOverride = null;
    EnshroudedApi.tokenOverride = null;
  }

  // --- settings model ----------------------------------------------------

  @Test
  void everyFileValueIsEditableOrShownReadOnly() {
    final List<EnshroudedSettings.Entry> e = EnshroudedSettings.editable(settings());
    assertEquals(6 + 11, e.size());
    final String ro = String.join("\n", EnshroudedSettings.readOnly(settings()));
    assertTrue(ro.contains("queryPort: 15637"));
    assertTrue(ro.contains("userGroups: Admin, Friend, Guest"));
    assertTrue(ro.contains("saveDirectory"));
  }

  @Test
  void groupsFitInModals() {
    final List<EnshroudedSettings.Group> g =
        EnshroudedSettings.groups(EnshroudedSettings.editable(settings()));
    assertEquals("Server", g.get(0).title());
    assertEquals(List.of("name", "slotCount", "gameSettingsPreset"), g.get(0).keys());
    assertEquals("Chat", g.get(1).title());
    assertEquals("Game 1", g.get(2).title());
    assertTrue(g.stream().allMatch(x -> x.keys().size() <= 5));
    assertEquals(17, g.stream().mapToInt(x -> x.keys().size()).sum());
  }

  @Test
  void parsesToTheCurrentType() {
    final JsonObject s = settings();
    assertEquals(new JsonPrimitive(12L), parse(s, "slotCount", "12"));
    assertEquals(new JsonPrimitive(false), parse(s, "gameSettings.enableDurability", "off"));
    assertEquals(new JsonPrimitive(0.5), parse(s, "gameSettings.enemyDamageFactor", "0.5"));
    assertEquals(new JsonPrimitive("Global"), parse(s, "voiceChatMode", "global"));
    assertEquals(new JsonPrimitive("Custom"), parse(s, "gameSettingsPreset", "CUSTOM"));
    assertEquals(new JsonPrimitive(2L), parse(s, "gameSettings.playerHealthFactor", "2"));
  }

  @Test
  void rejectsBadValuesWithReadableMessages() {
    final JsonObject s = settings();
    assertThrows(IllegalArgumentException.class, () -> parse(s, "slotCount", "17"));
    assertThrows(IllegalArgumentException.class, () -> parse(s, "slotCount", "lots"));
    assertThrows(IllegalArgumentException.class,
        () -> parse(s, "gameSettings.enableDurability", "maybe"));
    assertThrows(IllegalArgumentException.class, () -> parse(s, "voiceChatMode", "Loud"));
    assertThrows(IllegalArgumentException.class, () -> parse(s, "name", ""));
    assertThrows(IllegalArgumentException.class,
        () -> parse(s, "gameSettings.enemyDamageFactor", "NaN"));
  }

  @Test
  void durationsReadAndParseInHumanUnits() {
    final JsonObject s = settings();
    assertEquals("30m", EnshroudedSettings.display("gameSettings.dayTimeDuration",
        EnshroudedSettings.lookup(s, "gameSettings.dayTimeDuration")));
    assertEquals(new JsonPrimitive(2_700_000_000_000L),
        parse(s, "gameSettings.dayTimeDuration", "45m"));
    assertEquals(new JsonPrimitive(5_400_000_000_000L),
        parse(s, "gameSettings.dayTimeDuration", "1h30m"));
    assertEquals(new JsonPrimitive(1_800_000_000_000L),
        parse(s, "gameSettings.dayTimeDuration", "1800000000000"));
    // a bare small number is almost surely minutes typed without a unit: refuse, don't store 30ns
    assertThrows(IllegalArgumentException.class,
        () -> parse(s, "gameSettings.dayTimeDuration", "30"));
    assertThrows(IllegalArgumentException.class,
        () -> parse(s, "gameSettings.dayTimeDuration", "soon"));
    assertEquals("1h2m3s", EnshroudedSettings.formatDuration(3_723_000_000_000L));
  }

  @Test
  void staleOptionListNeverBlocksARealValue() {
    final JsonObject s = settings();
    // curseModifier's list is enforced because the file's value is in it...
    assertThrows(IllegalArgumentException.class,
        () -> parse(s, "gameSettings.curseModifier", "Brutal"));
    // ...but if the file holds something the list doesn't know, the list is stale: let it through
    s.getAsJsonObject("gameSettings").addProperty("curseModifier", "Nightmare");
    assertEquals(new JsonPrimitive("Brutal"), parse(s, "gameSettings.curseModifier", "Brutal"));
  }

  @Test
  void patchIsNestedAndGameChangesForceCustom() {
    final Map<String, JsonElement> c = new LinkedHashMap<>();
    c.put("slotCount", new JsonPrimitive(8));
    c.put("gameSettings.enemyDamageFactor", new JsonPrimitive(0.5));
    final EnshroudedSettings.Prepared p = EnshroudedSettings.prepare(settings(), c);
    assertEquals(8, p.patch().get("slotCount").getAsInt());
    assertEquals(0.5, p.patch().getAsJsonObject("gameSettings").get("enemyDamageFactor")
        .getAsDouble());
    assertEquals("Custom", p.patch().get("gameSettingsPreset").getAsString());
    assertEquals(1, p.notes().size());

    final Map<String, JsonElement> top = Map.of("slotCount", new JsonPrimitive(8));
    final EnshroudedSettings.Prepared q = EnshroudedSettings.prepare(settings(), top);
    assertFalse(q.patch().has("gameSettingsPreset"));
    assertTrue(q.notes().isEmpty());
  }

  @Test
  void bareKeysResolve() {
    assertEquals("gameSettings.enemyDamageFactor",
        EnshroudedSettings.resolveKey(settings(), "enemydamagefactor"));
    assertEquals("slotCount", EnshroudedSettings.resolveKey(settings(), "slotCount"));
    assertNull(EnshroudedSettings.resolveKey(settings(), "nope"));
  }

  // --- host client --------------------------------------------------------

  @Test
  void sendsBearerTokenAndMapsErrors() {
    assertTrue(EnshroudedApi.status().ok());
    assertTrue(seen.get(0).endsWith("Bearer test-token"));
    final EnshroudedApi.Reply busy = EnshroudedApi.action("restart");
    assertEquals(409, busy.code());
    assertEquals("busy: update in progress", busy.describe());
    EnshroudedApi.tokenOverride = "wrong";
    assertTrue(EnshroudedApi.status().describe().contains("401"));
  }

  @Test
  void unreachableHostIsDescribedNotThrown() {
    EnshroudedApi.urlOverride = "http://127.0.0.1:1";
    final EnshroudedApi.Reply r = EnshroudedApi.status();
    assertEquals(0, r.code());
    assertTrue(r.describe().startsWith("can't reach"));
  }

  @Test
  void logLinesAreClamped() {
    EnshroudedApi.log(9999);
    assertTrue(seen.get(0).contains("/log?lines=300"));
  }

  // --- Claude's bridge op -------------------------------------------------

  private static JsonObject op(final String json) {
    return EnshroudedTools.handle(JsonParser.parseString(json).getAsJsonObject());
  }

  @Test
  void claudeCanSetSettingsByBareKey() {
    final JsonObject out = op("{\"op\":\"set\",\"changes\":{\"slotCount\":10,"
        + "\"enemyDamageFactor\":\"0.75\",\"dayTimeDuration\":\"1h\"}}");
    assertTrue(out.get("ok").getAsBoolean(), out.toString());
    final JsonObject sent = JsonParser.parseString(lastBody).getAsJsonObject();
    assertEquals(10, sent.get("slotCount").getAsInt());
    assertEquals("Custom", sent.get("gameSettingsPreset").getAsString());
    assertEquals(3_600_000_000_000L,
        sent.getAsJsonObject("gameSettings").get("dayTimeDuration").getAsLong());
    assertEquals("30m -> 1h",
        out.getAsJsonObject("changed").get("gameSettings.dayTimeDuration").getAsString());
  }

  @Test
  void claudeSetIsAllOrNothing() {
    final JsonObject out =
        op("{\"op\":\"set\",\"changes\":{\"slotCount\":10,\"queryPort\":1,\"bogus\":2}}");
    assertFalse(out.get("ok").getAsBoolean());
    assertEquals(2, out.getAsJsonArray("problems").size());
    assertNull(lastBody);  }

  @Test
  void hostRejectionIsReported() {
    settingsReply = "{\"changed\":{},\"errors\":[\"slotCount: out of range\"]}";
    final JsonObject out = op("{\"op\":\"set\",\"key\":\"slotCount\",\"value\":3}");
    assertFalse(out.get("ok").getAsBoolean());
    assertTrue(out.get("error").getAsString().contains("out of range"));
  }

  @Test
  void claudeSeesEverySettingWithFormats() {
    final JsonObject out = op("{\"op\":\"settings\"}");
    final JsonObject ed = out.getAsJsonObject("editable");
    assertEquals(17, ed.size());
    assertEquals("30m",
        ed.getAsJsonObject("gameSettings.dayTimeDuration").get("shown_as").getAsString());
    assertTrue(out.getAsJsonArray("read_only").toString().contains("queryPort"));
    assertFalse(out.toString().contains("test-token"));
  }

  @Test
  void claudeOpsCoverActionsAndLog() {
    assertTrue(op("{\"op\":\"start\"}").get("ok").getAsBoolean());
    assertTrue(op("{\"op\":\"log\",\"lines\":5}").get("log").getAsString().contains("line two"));
    assertEquals(42, op("{\"op\":\"status\"}").getAsJsonObject("status").get("pid").getAsInt());
    assertFalse(op("{\"op\":\"nuke\"}").get("ok").getAsBoolean());
  }

  // --- editor + live post -------------------------------------------------

  private static EnshroudedControls.Editor editor() {
    return new EnshroudedControls.Editor("abc12345", "1", settings());
  }

  @Test
  void editorShowsEveryValueAndStagedEdits() {
    final EnshroudedControls.Editor ed = editor();
    ed.changes.put("slotCount", new JsonPrimitive(4L));
    ed.changes.put("gameSettings.dayTimeDuration", new JsonPrimitive(2_700_000_000_000L));
    final MessageEmbed e = EnshroudedControls.render(ed);
    final String all = e.getFields().stream().map(f -> f.getName() + "\n" + f.getValue())
        .reduce("", String::concat);
    assertTrue(all.contains("~~16~~ → **4**"));
    assertTrue(all.contains("~~30m~~ → **45m**"));
    assertTrue(all.contains("weirdNewThing"));
    assertTrue(all.contains("Custom"));    assertTrue(all.contains("queryPort: 15637"));
    assertTrue(e.getDescription().contains("2 unsaved changes"));
    assertTrue(e.getLength() <= 6000);
  }

  @Test
  void editorButtonsRespectDiscordLimits() {
    final EnshroudedControls.Editor ed = editor();
    List<ActionRow> rows = EnshroudedControls.rows(ed);
    assertTrue(rows.size() <= 5);
    rows.forEach(r -> assertTrue(r.getComponents().size() <= 5));
    final Button save = (Button) rows.get(rows.size() - 1).getComponents().get(0);
    assertTrue(save.isDisabled());    ed.changes.put("slotCount", new JsonPrimitive(4L));
    rows = EnshroudedControls.rows(ed);
    assertFalse(((Button) rows.get(rows.size() - 1).getComponents().get(0)).isDisabled());
  }

  @Test
  void modalIsPrefilledWithCurrentValues() {
    final EnshroudedControls.Editor ed = editor();
    final List<EnshroudedSettings.Group> groups =
        EnshroudedSettings.groups(EnshroudedSettings.editable(ed.original));
    final Modal m = EnshroudedControls.modal(ed, 0, groups.get(0));
    final String json = m.toData().toString();
    assertTrue(json.contains("Crew Server"));
    assertTrue(json.contains("\"16\""));
    assertTrue(json.contains("Default | Relaxed"));
    assertTrue(m.getComponents().size() <= 5);
    assertNotNull(m.getId());
  }

  @Test
  void liveButtonsAreAllThere() {
    final String ids = EnshroudedControls.liveRows().stream()
        .flatMap(r -> r.getComponents().stream())
        .map(c -> ((Button) c).getId()).reduce("", (a, b) -> a + " " + b);
    for (final String op : List.of("start", "stop", "restart", "update", "settings", "log")) {
      assertTrue(ids.contains("ens:" + op), op);
    }
  }

  @Test
  void statusPostShowsHostProcess() {
    final EnshroudedStatusMonitor.HostView hv = new EnshroudedStatusMonitor.HostView(
        JsonParser.parseString("{\"running\":true,\"ram_mb\":5120,\"uptime_min\":75,"
            + "\"query\":{\"players\":3,\"max\":16},\"busy\":null,\"address\":\"a.ply.gg:5015\"}")
            .getAsJsonObject(), null);
    final String line = EnshroudedStatusMonitor.processLine(hv);
    assertTrue(line.contains("RAM 5120 MB"));
    assertTrue(line.contains("up 1h 15m"));
    assertTrue(line.contains("3/16 players"));
    assertEquals(3, EnshroudedStatusMonitor.players(hv, Optional.empty()));
    final MessageEmbed e = EnshroudedStatusMonitor.buildEmbed("h", 1, Optional.empty(),
        new PingStats(5), java.time.Instant.now(), java.time.Instant.now(), hv);
    assertTrue(e.getDescription().contains("a.ply.gg:5015"));

    final String busy = EnshroudedStatusMonitor.processLine(new EnshroudedStatusMonitor.HostView(
        JsonParser.parseString("{\"running\":false,\"busy\":\"updating via SteamCMD\"}")
            .getAsJsonObject(), null));
    assertTrue(busy.contains("⏳ updating via SteamCMD"));
    assertTrue(busy.contains("stopped"));
    assertTrue(EnshroudedStatusMonitor.processLine(
        new EnshroudedStatusMonitor.HostView(null, "can't reach the server host")).contains("⚠️"));
  }

  private static JsonElement parse(final JsonObject s, final String key, final String text) {
    return EnshroudedSettings.parse(key, new JsonPrimitive(text), EnshroudedSettings.lookup(s, key));
  }
}
