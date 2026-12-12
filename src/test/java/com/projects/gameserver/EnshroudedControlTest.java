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
import net.dv8tion.jda.api.interactions.components.selections.StringSelectMenu;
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
  private volatile int gameCalls;
  private volatile int gameCode = 200;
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
        } else if (path.equals("/game/context")) {
          gameCalls++;
          code = gameCode;
          out = "Enshrouded world. Flame level 5.\nNobody is online.\n";
        } else if (path.startsWith("/game/")) {
          out = "{\"path\":\"" + path + "\",\"query\":\"" + ex.getRequestURI().getRawQuery()
              + "\"}";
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
    EnshroudedGameContext.reset();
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
  void categoriesHaveRealNamesAndCoverEverything() {
    final List<EnshroudedSettings.Group> c =
        EnshroudedSettings.categories(EnshroudedSettings.editable(settings()));
    final List<String> titles = c.stream().map(EnshroudedSettings.Group::title).toList();
    assertEquals(List.of("Server", "Chat", "Player", "Enemies & Combat", "World & Time",
        "Survival & Resources", "Other"), titles);
    assertEquals(17, c.stream().mapToInt(x -> x.keys().size()).sum());
    assertTrue(c.get(3).keys().contains("gameSettings.enemyDamageFactor"));
    assertTrue(c.get(4).keys().contains("gameSettings.dayTimeDuration"));
    assertEquals(List.of("gameSettings.weirdNewThing"), c.get(6).keys());
  }

  private static List<String> choiceValues(final String key) {
    return EnshroudedSettings.choices(key, EnshroudedSettings.lookup(settings(), key)).stream()
        .map(EnshroudedSettings.Choice::value).toList();
  }

  @Test
  void dropdownsOfferRealOptions() {
    assertEquals(List.of("true", "false"), choiceValues("enableVoiceChat"));
    assertEquals(List.of("Proximity", "Global"), choiceValues("voiceChatMode"));
    assertEquals(16, choiceValues("slotCount").size());
    assertTrue(choiceValues("gameSettings.dayTimeDuration").containsAll(List.of("30m", "1h")));
    final List<String> f = choiceValues("gameSettings.enemyDamageFactor");
    assertTrue(f.contains("1.0") && !f.contains("1"), f.toString()); // no "1" and "1.0" twice
    assertTrue(f.indexOf("0.5") < f.indexOf("1.0") && f.indexOf("1.0") < f.indexOf("2"));
    assertTrue(choiceValues("name").isEmpty()); // free text: typed, not picked
    assertTrue(choiceValues("gameSettings.weirdNewThing").isEmpty());
    // every offered value must parse back for its setting
    for (final EnshroudedSettings.Entry e : EnshroudedSettings.editable(settings())) {
      for (final String v : choiceValues(e.key())) {
        assertNotNull(EnshroudedSettings.parse(e.key(), new JsonPrimitive(v), e.value()), e.key());
      }
    }
  }

  @Test
  void wholeNumberFactorsStillTakeDecimals() {
    assertEquals(new JsonPrimitive(0.5), parse(settings(), "gameSettings.playerHealthFactor", "0.5"));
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
    assertNull(lastBody); // nothing was POSTed
  }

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

  @Test
  void claudeReadsWorldDataWithEncodedQuery() {
    final JsonObject out =
        op("{\"op\":\"game\",\"path\":\"recipe\",\"query\":{\"q\":\"iron bar\",\"limit\":5}}");
    assertTrue(out.get("ok").getAsBoolean(), out.toString());
    assertEquals("/game/recipe", out.getAsJsonObject("data").get("path").getAsString());
    assertEquals("q=iron+bar&limit=5", out.getAsJsonObject("data").get("query").getAsString());
    // "/game/storage?q=..." as Claude might copy it from the handoff table
    final JsonObject inline = op("{\"op\":\"game\",\"path\":\"/game/storage?q=iron\"}");
    assertEquals("/game/storage", inline.getAsJsonObject("data").get("path").getAsString());
  }

  @Test
  void worldDataCannotLeaveGamePaths() {
    for (final String bad : new String[] {"../stop", "", "recipe/../../restart", "STOP"}) {
      final JsonObject out = op("{\"op\":\"game\",\"path\":\"" + bad + "\"}");
      assertFalse(out.get("ok").getAsBoolean(), bad);
    }
    assertTrue(seen.isEmpty(), seen.toString());
  }

  @Test
  void briefingIsCachedAndSurvivesABlip() {
    final String block = EnshroudedGameContext.block();
    assertTrue(block.contains("Flame level 5"), block);
    assertTrue(seen.get(0).contains("/game/context?format=text"));
    EnshroudedGameContext.block();
    assertEquals(1, gameCalls); // cached
    gameCode = 503;
    EnshroudedGameContext.reset();
    assertNull(EnshroudedGameContext.block()); // nothing cached and host still loading
  }

  // Needs private data files or keys, so it is skipped here.
  @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRIVATE_FILES", matches = "true")
  @Test
  void briefingSaysWhoIsWho() {
    final String block = EnshroudedGameContext.block();
    assertTrue(block.contains("[text kept private]"
        + " \"Island4\""), block);
    assertTrue(block.contains("member3 (<@100000000000000018>, aka player4, member3) plays as"
        + " an unknown name"), block);
    final java.nio.file.Path real = EnshroudedGameContext.playersFile;
    EnshroudedGameContext.playersFile = java.nio.file.Path.of("no", "such.json");
    try {
      assertEquals("", EnshroudedGameContext.crew());
    } finally {
      EnshroudedGameContext.playersFile = real;
    }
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
    assertTrue(all.contains("Weird new thing")); // unknown key: readable fallback, not dropped
    assertTrue(all.contains("Enemy damage: 1.0×"));
    assertTrue(all.contains("Item durability: On"));
    assertTrue(all.contains("Custom")); // the On save preset note
    assertTrue(all.contains("queryPort: 15637"));
    assertTrue(e.getDescription().contains("2 unsaved changes"));
    assertTrue(e.getLength() <= 6000);
  }

  @Test
  void dropdownsDriveTheEditor() {
    final EnshroudedControls.Editor ed = editor();
    List<ActionRow> rows = EnshroudedControls.rows(ed);
    assertEquals(4, rows.size());
    final Button save = (Button) rows.get(3).getComponents().get(0);
    assertTrue(save.isDisabled()); // nothing to save yet
    assertEquals("name", ed.key);
    assertTrue(((StringSelectMenu) rows.get(2).getComponents().get(0)).isDisabled()); // typed only

    EnshroudedControls.select(ed, "cat", "3"); // Enemies & Combat
    assertEquals("gameSettings.enemyDamageFactor", ed.key);
    EnshroudedControls.select(ed, "val", "0.5");
    assertEquals(new JsonPrimitive(0.5), ed.changes.get("gameSettings.enemyDamageFactor"));
    EnshroudedControls.select(ed, "val", "1.0"); // back to the file value un-stages it
    assertTrue(ed.changes.isEmpty());

    EnshroudedControls.select(ed, "cat", "1"); // Chat
    EnshroudedControls.select(ed, "key", "voiceChatMode");
    EnshroudedControls.select(ed, "val", "Global");
    rows = EnshroudedControls.rows(ed);
    assertFalse(((Button) rows.get(3).getComponents().get(0)).isDisabled());
    final StringSelectMenu val = (StringSelectMenu) rows.get(2).getComponents().get(0);
    assertTrue(val.getOptions().stream().anyMatch(o -> o.getValue().equals("Global")
        && o.isDefault()));
    for (final ActionRow r : rows) {
      for (final var c : r.getComponents()) {
        if (c instanceof StringSelectMenu m) {
          assertTrue(m.getOptions().size() <= 25);
        }
      }
    }
  }

  @Test
  void typedValuesAreValidatedInTheEditor() {
    final EnshroudedControls.Editor ed = editor();
    EnshroudedControls.stage(ed, "slotCount", "40");
    assertTrue(ed.changes.isEmpty());
    assertEquals(1, ed.errors.size());
    EnshroudedControls.stage(ed, "name", "New Name");
    assertEquals(new JsonPrimitive("New Name"), ed.changes.get("name"));
  }

  @Test
  void typeFormIsPrefilledForTheSelectedSetting() {
    final EnshroudedControls.Editor ed = editor();
    EnshroudedControls.rows(ed);
    final Modal m = EnshroudedControls.modal(ed);
    final String json = m.toData().toString();
    assertTrue(json.contains("Crew Server"));
    assertTrue(json.contains("1-64 characters"));
    EnshroudedControls.select(ed, "cat", "4");
    EnshroudedControls.select(ed, "key", "gameSettings.dayTimeDuration");
    assertTrue(EnshroudedControls.modal(ed).toData().toString().contains("30m"));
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

  
  @Test
  void realServerFileFitsTheEditor() throws Exception {
    final JsonObject live;
    try (var in = getClass().getResourceAsStream("/enshrouded_settings_live.json")) {
      live = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8))
          .getAsJsonObject();
    }
    final List<EnshroudedSettings.Entry> entries = EnshroudedSettings.editable(live);
    assertEquals(6 + 38, entries.size());
    final EnshroudedControls.Editor ed = new EnshroudedControls.Editor("live0001", "1", live);
    final List<EnshroudedSettings.Group> cats = EnshroudedSettings.categories(entries);
    for (int ci = 0; ci < cats.size(); ci++) {
      EnshroudedControls.select(ed, "cat", String.valueOf(ci));
      for (final String key : cats.get(ci).keys()) {
        EnshroudedControls.select(ed, "key", key);
        final List<ActionRow> rows = EnshroudedControls.rows(ed);
        assertTrue(rows.size() <= 5);
        for (final EnshroudedSettings.Choice c : EnshroudedSettings.choices(key,
            EnshroudedSettings.lookup(live, key))) {
          assertNotNull(EnshroudedSettings.parse(key, new JsonPrimitive(c.value()),
              EnshroudedSettings.lookup(live, key)), key + "=" + c.value());
        }
      }
    }
    assertTrue(EnshroudedControls.render(ed).getLength() <= 6000);
    assertTrue(choiceValuesIn(live, "gameSettings.randomSpawnerAmount").contains("Automatic"));
    assertTrue(choiceValuesIn(live, "gameSettings.threatBonus").contains("0.5"));
    assertTrue(choiceValuesIn(live, "gameSettings.enemyDamageFactor").contains("0.5"));
    assertEquals(new JsonPrimitive(0.5), parse(live, "gameSettings.threatBonus", "0.5"));
  }

  
  @Test
  void everyRealSettingHasANameAndEffect() throws Exception {
    final JsonObject live;
    try (var in = getClass().getResourceAsStream("/enshrouded_settings_live.json")) {
      live = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8))
          .getAsJsonObject();
    }
    for (final EnshroudedSettings.Entry e : EnshroudedSettings.editable(live)) {
      assertTrue(EnshroudedSettingInfo.known(e.key()), "no name/effect for " + e.key());
      final EnshroudedSettingInfo.Info i = EnshroudedSettingInfo.of(e.key());
      assertFalse(i.effect().isBlank(), e.key());
      assertTrue(i.name().length() <= 40, e.key()); // fits dropdown labels with the value
    }
    assertEquals("Enemy damage", EnshroudedSettingInfo.name("gameSettings.enemyDamageFactor"));
    assertEquals("50% of normal",
        EnshroudedSettingInfo.optionEffect("gameSettings.enemyDamageFactor", "0.5"));
    assertEquals("Normal", EnshroudedSettingInfo.optionEffect("gameSettings.threatBonus", "1"));
    assertEquals("Drop everything you carry",
        EnshroudedSettingInfo.optionEffect("gameSettings.tombstoneMode", "Everything"));
    assertEquals("Some brand new key", EnshroudedSettingInfo.name("gameSettings.someBrandNewKey"));

    final EnshroudedControls.Editor ed = new EnshroudedControls.Editor("live0002", "1", live);
    EnshroudedControls.select(ed, "cat", "3"); // Enemies & Combat
    EnshroudedControls.select(ed, "key", "gameSettings.enemyDamageFactor");
    final MessageEmbed e = EnshroudedControls.render(ed);
    assertEquals("▶ Enemy damage", e.getFields().get(0).getName());
    assertTrue(e.getFields().get(0).getValue().contains("Damage enemies deal"));
    final List<ActionRow> rows = EnshroudedControls.rows(ed);
    final StringSelectMenu keys = (StringSelectMenu) rows.get(1).getComponents().get(0);
    assertTrue(keys.getOptions().stream().anyMatch(o -> o.getLabel().equals("Enemy damage (1×)")
        && o.getDescription().startsWith("Damage enemies deal")));
    final StringSelectMenu vals = (StringSelectMenu) rows.get(2).getComponents().get(0);
    assertTrue(vals.getOptions().stream().anyMatch(o -> o.getLabel().equals("0.5×")
        && "50% of normal".equals(o.getDescription())));
    assertTrue(vals.getOptions().stream().anyMatch(o -> o.getLabel().equals("1×")
        && o.getDescription().contains("current server value") && o.isDefault()));
    assertTrue(e.getLength() <= 6000);
  }

  private static List<String> choiceValuesIn(final JsonObject s, final String key) {
    return EnshroudedSettings.choices(key, EnshroudedSettings.lookup(s, key)).stream()
        .map(EnshroudedSettings.Choice::value).toList();
  }

  @Test
  void unreachableHostIsQuietOtherIoFailuresAreNot() {
    assertTrue(EnshroudedApi.hostUnreachable(new java.net.ConnectException("refused")));
    assertTrue(EnshroudedApi.hostUnreachable(
        new java.net.http.HttpConnectTimeoutException("connect timed out")));
    assertTrue(EnshroudedApi.hostUnreachable(new java.net.NoRouteToHostException("no route")));
    assertFalse(EnshroudedApi.hostUnreachable(new java.io.IOException("reset")));
    assertFalse(EnshroudedApi.hostUnreachable(new java.net.http.HttpTimeoutException("read")));
  }

  private static JsonElement parse(final JsonObject s, final String key, final String text) {
    return EnshroudedSettings.parse(key, new JsonPrimitive(text), EnshroudedSettings.lookup(s, key));
  }
}
