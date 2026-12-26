package com.projects.botconfig;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AiConfig {
  private static final Logger logger = LoggerFactory.getLogger(AiConfig.class);

  private static final String OPUS_GUILD = parseGuild("AI_OPUS_GUILD");
  private static final Set<String> TOOLS_NONE_USERS = parseIds("AI_TOOLS_NONE");
  private static final Set<String> TOOLS_READ_USERS = parseIds("AI_TOOLS_READ");
  private static final Set<String> TOOLS_FULL_USERS = parseIds("AI_TOOLS_FULL");
  private static final long RATE_LIMIT_MS = 15_000;


  /**
   * The only user who may code: Edit/Write/Bash, rebuilds, the "ree" restart and the flair
   * override. Everyone else on AI_TOOLS_FULL stays in the crew lists (Apex/Rivals triggers) but
   * chats with the read + search tools.
   *
   */
  public static final String CODER_ID = "100000000000000001";

  /** Contributor tool set: the owner's minus Agent (Agent is also what marks the owner's tier). */
  public static final String CONTRIBUTOR_TOOLS = "WebSearch,WebFetch,Read,Glob,Grep,Edit,Write,Bash";

  private AiConfig() {}

  /** True only for the owner: may edit code, run Bash, rebuild/restart the bot. */
  public static boolean canCode(final String userId) {
    return CODER_ID.equals(userId) && TOOLS_FULL_USERS.contains(userId);
  }

  /**
   * A contributor: any other AI_TOOLS_FULL user. They get Edit/Write inside the Bash sandbox and
   * a fenced settings block (see {@code ClaudeCliRunner.CONTRIBUTOR_SETTINGS}), may only touch
   * small parts of src/ and docs/, and every edit is scanned by {@code ContributorEditGuard}
   * before it can trigger a rebuild. Fails closed like {@link #canUseShell}: no working sandbox,
   * no contributor. They never get Agent, the rebuild CMD, or the owner-only gates ({@link
   * #canCode} is still the owner check everywhere else).
   *
   */
  public static boolean isContributor(final String userId) {
    return userId != null && !canCode(userId) && TOOLS_FULL_USERS.contains(userId)
        && sandboxWorks();
  }

  /** The owner or a contributor: may hold Edit/Write (contributors only inside the fences). */
  public static boolean canEdit(final String userId) {
    return canCode(userId) || isContributor(userId);
  }

  /**
   * Everyone on AI_TOOLS_FULL gets a shell (Bash) in chat; only {@link #canCode} also gets
   * Edit/Write/Agent and the rebuild paths.
   *
   */
  public static boolean canUseShell(final String userId) {
    return userId != null && TOOLS_FULL_USERS.contains(userId)
        && (canCode(userId) || sandboxWorks());
  }

  private static volatile Boolean sandboxOk;

  /**
   * Non-owner Bash only runs inside Claude Code's bubblewrap sandbox. If bubblewrap can't create
   * a user namespace (AppArmor profile lost after an upgrade) or socat is missing, the CLI would
   * refuse or run unsandboxed, so non-owners simply don't get Bash until it works again.
   * Checked once per JVM (every rebuild/restart).
   */
  static boolean sandboxWorks() {
    Boolean ok = sandboxOk;
    if (ok == null) {
      ok = runsOk("bwrap", "--unshare-user", "--ro-bind", "/", "/", "true")
          && runsOk("socat", "-V");
      if (!ok) {
        logger.warn("[LOCKDOWN] Bash sandbox unavailable (bwrap userns or socat) - non-owner "
            + "Bash disabled until fixed: see docs/features/claude-cli.md 'Lockdown'");
      }
      sandboxOk = ok;
    }
    return ok;
  }

  private static boolean runsOk(final String... cmd) {
    try {
      final Process p = new ProcessBuilder(cmd).redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
      return p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0;
    } catch (final Exception e) {
      logger.debug("Probe {} failed: {}", String.join(" ", cmd), e.toString());
      return false;
    }
  }


  public static boolean canUseSonnet() {
    return true;
  }

  /**
   * Returns true if the given guild is configured for opus model access.
   * All users in an opus guild get opus - no per-user list needed.
   */
  public static boolean isOpusGuild(final String guildId) {
    return OPUS_GUILD != null && OPUS_GUILD.equals(guildId);
  }

  /** @deprecated Use {@link #isOpusGuild(String)} instead. Kept for backward compat. */
  @Deprecated
  public static boolean canUseOpus(final String userId) {
    // Legacy fallback - always false now since we moved to guild-based
    return false;
  }

  public static boolean isFullToolsUser(final String userId) {
    return TOOLS_FULL_USERS.contains(userId);
  }

  public static long getRateLimitMs() {
    return RATE_LIMIT_MS;
  }

  /**
   * Returns the --allowedTools flag value for a user.
   * Full tools = all tools including web, file, and bash access.
   * Read tools = file reading + web search
   * None = web search only (safe default)
   */
  public static String getAllowedToolsFlag(final String userId) {
    if (canCode(userId)) {
      return "WebSearch,WebFetch,Read,Glob,Grep,Edit,Write,Bash,Agent";
    }
    if (isContributor(userId)) {
      return CONTRIBUTOR_TOOLS;
    }
    if (canUseShell(userId)) {
      return "WebSearch,WebFetch,Read,Glob,Grep,Bash";
    }
    if (TOOLS_READ_USERS.contains(userId)) {
      return "WebSearch,WebFetch,Read,Glob,Grep";
    }
    return "WebSearch,WebFetch,Read,Glob,Grep";
  }

  
  public static String getChatToolsFlag(final String userId) {
    // mcp__discord is the read-only bridge tool (scripts/discord-mcp.js) so non-coders keep
    // history search and League/Enshrouded lookups without Bash.
    if (canCode(userId)) {
      return "WebSearch,WebFetch,Read,Glob,Grep,Edit,Write,Bash,Agent,mcp__discord";
    }
    if (isContributor(userId)) {
      return CONTRIBUTOR_TOOLS + ",mcp__discord";
    }
    if (canUseShell(userId)) {
      return "WebSearch,WebFetch,Read,Glob,Grep,Bash,mcp__discord";
    }
    return "WebSearch,WebFetch,Read,Glob,Grep,mcp__discord";
  }

  /**
   * The built-in tools in an allow-list, i.e. without {@code mcp__*} entries, for the CLI's
   * {@code --tools} flag (which only takes built-ins; MCP tools are governed separately).
   */
  public static String builtinTools(final String toolsFlag) {
    final StringBuilder sb = new StringBuilder();
    for (final String t : toolsFlag.split(",")) {
      final String tool = t.trim();
      if (!tool.isEmpty() && !tool.equals("none") && !tool.startsWith("mcp__")) {
        if (sb.length() > 0) {
          sb.append(',');
        }
        sb.append(tool);
      }
    }
    return sb.toString();
  }

  /** Reads a boolean env flag; absent/blank/unrecognized means false. */
  static boolean parseFlag(final String envVarName) {
    return isTruthy(System.getenv(envVarName));
  }

  /** Pure truthiness test for an env flag value: true/1/yes/on (any case) only. */
  public static boolean isTruthy(final String value) {
    if (value == null) {
      return false;
    }
    final String v = value.trim().toLowerCase();
    return v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("on");
  }

  private static String parseGuild(final String envVarName) {
    final String value = System.getenv(envVarName);
    if (value == null || value.trim().isEmpty()) {
      logger.info("{}: not configured (no opus guild)", envVarName);
      return null;
    }
    final String trimmed = value.trim();
    logger.info("{}: opus guild set to {}", envVarName, trimmed);
    return trimmed;
  }

  private static Set<String> parseIds(final String envVarName) {
    final String value = System.getenv(envVarName);
    if (value == null || value.trim().isEmpty()) {
      return Collections.emptySet();
    }
    final Set<String> ids = new HashSet<>();
    for (final String id : value.split(",")) {
      final String trimmed = id.trim();
      if (!trimmed.isEmpty()) {
        ids.add(trimmed);
      }
    }
    logger.info("{}: {} user(s) configured", envVarName, ids.size());
    return Collections.unmodifiableSet(ids);
  }
}
