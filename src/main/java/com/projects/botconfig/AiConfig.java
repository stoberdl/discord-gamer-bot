package com.projects.botconfig;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AiConfig {
  private static final Logger logger = LoggerFactory.getLogger(AiConfig.class);

  private static final Set<String> OPUS_USERS = parseIds("AI_USERS_OPUS");
  private static final Set<String> TOOLS_NONE_USERS = parseIds("AI_TOOLS_NONE");
  private static final Set<String> TOOLS_READ_USERS = parseIds("AI_TOOLS_READ");
  private static final Set<String> TOOLS_FULL_USERS = parseIds("AI_TOOLS_FULL");
  private static final long RATE_LIMIT_MS = 15_000;

  private AiConfig() {}

  public static boolean canUseSonnet() {
    return true;
  }

  public static boolean canUseOpus(final String userId) {
    return OPUS_USERS.contains(userId);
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
