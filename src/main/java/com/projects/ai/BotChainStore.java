package com.projects.ai;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class BotChainStore {
  private static final Logger logger = LoggerFactory.getLogger(BotChainStore.class);

  
  public static final String CHAIN_MODEL = "haiku";

  /** A chain with no reply for this long is considered over; the next peer message starts a new one. */
  static final long CHAIN_IDLE_RESET_MS = 30 * 60 * 1000L;

  private static final int DEFAULT_MAX_TURNS = 10;
  private static final long DEFAULT_COOLDOWN_MS = 5_000L;
  private static final String DEFAULT_KILL_PHRASE = "stop chatting";

  private static volatile Set<String> peerBotIds = parseIds("PEER_BOT_IDS");
  private static volatile int maxTurns = parseInt("PEER_BOT_MAX_TURNS", DEFAULT_MAX_TURNS);
  private static volatile long cooldownMs = parseLong("PEER_BOT_COOLDOWN_MS", DEFAULT_COOLDOWN_MS);
  private static volatile String killPhrase = parseText("PEER_BOT_KILL_PHRASE", DEFAULT_KILL_PHRASE);

  private static final Map<String, Chain> CHAINS = new ConcurrentHashMap<>();

  private static final class Chain {
    int turns;
    long lastReplyAt;
    boolean stopped;
  }

  /**
   * Outcome of asking for permission to take one bot-to-bot turn.
   *
   * @param allowed true if R may reply
   * @param delayMs how long to wait before replying (per-chain cooldown), 0 if none
   * @param reason short why-not label for logs when {@code allowed} is false
   */
  public record Turn(boolean allowed, long delayMs, String reason) {}

  private BotChainStore() {}

  
  public static boolean isChainTrigger(final String authorId, final boolean repliesToOurMessage) {
    return repliesToOurMessage && authorId != null && peerBotIds.contains(authorId);
  }

  
  public static boolean isKillPhrase(final String text) {
    return text != null && !killPhrase.isEmpty()
        && text.toLowerCase().contains(killPhrase.toLowerCase());
  }

  /**
   * Claims one turn in {@code chainId}'s chain. Denies (and hard-stops the chain) on the kill
   * phrase or once the turn cap is used up; otherwise allows the turn and reports how long to
   * wait first so replies stay paced.
   */
  public static Turn requestTurn(final String chainId, final String peerText) {
    if (isKillPhrase(peerText)) {
      stop(chainId);
      logger.info("[BOT-CHAIN] kill phrase in {} - chain stopped", chainId);
      return new Turn(false, 0, "kill phrase");
    }
    final long now = System.currentTimeMillis();
    final Chain chain = CHAINS.compute(chainId, (k, existing) ->
        existing != null && now - existing.lastReplyAt < CHAIN_IDLE_RESET_MS ? existing : new Chain());
    synchronized (chain) {
      if (chain.stopped) {
        return new Turn(false, 0, "chain stopped");
      }
      if (chain.turns >= maxTurns) {
        chain.stopped = true;
        logger.info("[BOT-CHAIN] turn cap {} reached in {} - chain stopped", maxTurns, chainId);
        return new Turn(false, 0, "turn cap");
      }
      chain.turns++;
      final long delay = Math.max(0, cooldownMs - (now - chain.lastReplyAt));
      chain.lastReplyAt = now + delay;
      return new Turn(true, delay, null);
    }
  }

  /** Ends the chain in this channel immediately (kill phrase / stop command). */
  public static void stop(final String chainId) {
    final Chain chain = CHAINS.computeIfAbsent(chainId, k -> new Chain());
    synchronized (chain) {
      chain.stopped = true;
      chain.lastReplyAt = System.currentTimeMillis();
    }
  }

  /** Turns already used in this chain (0 if unknown). */
  public static int turns(final String chainId) {
    final Chain chain = CHAINS.get(chainId);
    return chain == null ? 0 : chain.turns;
  }

  public static int getMaxTurns() {
    return maxTurns;
  }

  public static long getCooldownMs() {
    return cooldownMs;
  }

  public static String getKillPhrase() {
    return killPhrase;
  }

  /** Test hook - env vars can't be set from a unit test, so let tests install a config directly. */
  static void configure(final Set<String> peers, final int turnCap, final long cooldown,
      final String kill) {
    peerBotIds = Set.copyOf(peers);
    maxTurns = turnCap;
    cooldownMs = cooldown;
    killPhrase = kill;
    CHAINS.clear();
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
    logger.info("{}: {} peer bot(s) allowed to start a chain", envVarName, ids.size());
    return Collections.unmodifiableSet(ids);
  }

  private static int parseInt(final String envVarName, final int fallback) {
    try {
      final String value = System.getenv(envVarName);
      return value == null || value.trim().isEmpty() ? fallback : Integer.parseInt(value.trim());
    } catch (final NumberFormatException e) {
      logger.warn("{}: not a number, using {}", envVarName, fallback);
      return fallback;
    }
  }

  private static long parseLong(final String envVarName, final long fallback) {
    try {
      final String value = System.getenv(envVarName);
      return value == null || value.trim().isEmpty() ? fallback : Long.parseLong(value.trim());
    } catch (final NumberFormatException e) {
      logger.warn("{}: not a number, using {}", envVarName, fallback);
      return fallback;
    }
  }

  private static String parseText(final String envVarName, final String fallback) {
    final String value = System.getenv(envVarName);
    return value == null || value.trim().isEmpty() ? fallback : value.trim();
  }
}
