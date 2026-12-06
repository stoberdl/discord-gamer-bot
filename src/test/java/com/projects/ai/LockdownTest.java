package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LockdownTest {

  @Test
  void everyoneButTheOwnerIsLockedDown() {
    assertFalse(ClaudeCliRunner.isLockedDown("WebSearch,Read,Edit,Write,Bash,Agent"));
    assertTrue(ClaudeCliRunner.isLockedDown("WebSearch,WebFetch,Read,Glob,Grep,Bash,mcp__discord"));
    assertTrue(ClaudeCliRunner.isLockedDown("WebSearch,WebFetch,Read,Glob,Grep,mcp__discord"));
  }

  @Test
  void settingsAreValidJsonWithSandboxAndSecretDenies() {
    final var json = JsonParser.parseString(ClaudeCliRunner.LOCKDOWN_SETTINGS).getAsJsonObject();
    assertTrue(json.getAsJsonObject("sandbox").get("enabled").getAsBoolean());
    final String deny = json.getAsJsonObject("permissions").get("deny").toString();
    assertTrue(deny.contains("Read(//") && deny.contains("/.env)"));
    assertTrue(deny.contains("/.gamer-bot/**)"));
    assertFalse(deny.contains("(null"));
  }

  @Test
  void lockedDownCommandCarriesSettingsOwnerDoesNot() {
    final List<String> locked = ClaudeCliRunner.buildCommand("sonnet", "Read,Bash", null, null,
        null, null, true);
    assertTrue(locked.contains("--settings"));
    final List<String> owner = ClaudeCliRunner.buildCommand("sonnet", "Read,Edit,Write,Bash,Agent",
        null, null, null, null, true);
    assertFalse(owner.contains("--settings"));
  }

  
  // Needs private data files or keys, so it is skipped here.
  @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRIVATE_FILES", matches = "true")
  @Test
  void contributorKeepsLockdownAndGetsEditFences() {
    final String tools = com.projects.botconfig.AiConfig.CONTRIBUTOR_TOOLS;
    assertTrue(tools.contains("Edit"));
    assertTrue(ClaudeCliRunner.isLockedDown(tools));
    final List<String> cmd = ClaudeCliRunner.buildCommand("sonnet", tools, null, null, null, null,
        true);
    final String settings = cmd.get(cmd.indexOf("--settings") + 1);
    final var json = JsonParser.parseString(settings).getAsJsonObject();
    assertTrue(json.getAsJsonObject("sandbox").get("failIfUnavailable").getAsBoolean());
    final String deny = json.getAsJsonObject("permissions").get("deny").toString();
    assertTrue(deny.contains("/.env)"), "secret denies kept");
    assertTrue(deny.contains("Edit(//") && deny.contains("/rules/**)"), "rules fenced");
    assertTrue(deny.contains("/personas/**)") && deny.contains("/pom.xml)"));
    assertTrue(deny.contains("/.claude/**)") && deny.contains("/.mcp.json)"), "repo claude config");
    assertTrue(deny.contains("/src/main/resources/**)"));
    assertFalse(deny.contains("/src/**)") || deny.contains("/docs/**)"), "src and docs stay open");
    assertFalse(deny.contains("/data/wow_forever_roster.json)") || deny.contains("/data/**)"),
        "wow roster stays editable");
    assertTrue(deny.contains("/data/persona_active.json)"), "rest of data fenced");
  }

  @Test
  void settingsFailClosedAndHideOwnerTranscripts() {
    assertTrue(ClaudeCliRunner.LOCKDOWN_SETTINGS.contains("\"failIfUnavailable\":true"));
    assertTrue(ClaudeCliRunner.LOCKDOWN_SETTINGS.contains("/.claude/**)"));
    assertTrue(ClaudeCliRunner.LOCKDOWN_SETTINGS.contains("/.lightd.env)"));
    assertFalse(ClaudeCliRunner.LOCKDOWN_SETTINGS.contains("Glob("));
  }

  @Test
  void automationJobsAreFencedAndNullToolsAreReadOnly() {
    final List<String> job = ClaudeCliRunner.buildCommand("opus", "Read,Write,Edit,Glob,Grep", null,
        null, null, null, false);
    assertTrue(job.contains(ClaudeCliRunner.AUTOMATION_SETTINGS));
    assertTrue(ClaudeCliRunner.AUTOMATION_SETTINGS.contains("/src/**)"));
    final List<String> none = ClaudeCliRunner.buildCommand("opus", null, null, null, null, null,
        false);
    assertEquals("WebSearch,WebFetch,Read,Glob,Grep", none.get(none.indexOf("--tools") + 1));
    assertFalse(ClaudeCliRunner.buildCommand("opus", "Read,Bash", null, null, null, null, false)
        .contains(ClaudeCliRunner.LOCKDOWN_SETTINGS));
  }

  @Test
  void imageDownloadsRefuseInternalHosts() {
    assertNotNull(DiscordCommandExecutor.privateTarget(java.net.URI.create("http://127.0.0.1:8787/go")));
    assertNotNull(DiscordCommandExecutor.privateTarget(java.net.URI.create("http://192.168.1.86/x")));
    assertNotNull(DiscordCommandExecutor.privateTarget(java.net.URI.create("http://localhost/x")));
    assertNotNull(DiscordCommandExecutor.privateTarget(java.net.URI.create("file:///etc/passwd")));
    assertNotNull(DiscordCommandExecutor.privateTarget(java.net.URI.create("http://169.254.169.254/")));
  }

  @Test
  void scrubRemovesBotSecretsKeepsClaudeAuthAndBridge() {
    final Map<String, String> env = new HashMap<>(Map.of(
        "DISCORD_BOT_TOKEN", "x", "SUPABASE_URL", "x", "LOL_API_KEY", "x", "ENSHROUDED_TOKEN", "x",
        "CLAUDE_CODE_OAUTH_TOKEN", "x", "DISCORD_BRIDGE_TOKEN", "x", "PATH", "x", "HOME", "x"));
    ClaudeCliRunner.scrubSecrets(env);
    assertTrue(env.keySet().containsAll(
        List.of("CLAUDE_CODE_OAUTH_TOKEN", "DISCORD_BRIDGE_TOKEN", "PATH", "HOME")));
    assertFalse(env.containsKey("DISCORD_BOT_TOKEN") || env.containsKey("SUPABASE_URL")
        || env.containsKey("LOL_API_KEY") || env.containsKey("ENSHROUDED_TOKEN"));
  }
}
