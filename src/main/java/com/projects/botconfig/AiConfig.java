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

  
  private static final boolean CODING_SESSIONS_ENABLED = parseFlag("AI_CODING_SESSIONS");

  private AiConfig() {}

  
  public static boolean areCodingSessionsEnabled() {
    return CODING_SESSIONS_ENABLED;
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
    if (TOOLS_FULL_USERS.contains(userId)) {
      return "WebSearch,WebFetch,Read,Glob,Grep,Edit,Write,Bash,Agent";
    }
    if (TOOLS_READ_USERS.contains(userId)) {
      return "WebSearch,WebFetch,Read,Glob,Grep";
    }
    return "WebSearch,WebFetch,Read,Glob,Grep";
  }

  
  public static String getChatToolsFlag(final String userId) {
    if (TOOLS_FULL_USERS.contains(userId)) {
      return "WebSearch,WebFetch,Read,Glob,Grep,Edit,Write,Bash,Agent,mcp__duckduckgo";
    }
    if (TOOLS_READ_USERS.contains(userId)) {
      return "WebSearch,WebFetch,Read,Glob,Grep,mcp__duckduckgo";
    }
    return "WebSearch,WebFetch,Read,Glob,Grep,mcp__duckduckgo";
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
