package com.projects.ai;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bot-to-bot conversation support: config + safety caps for a reply chain between R and another
 * AI Discord bot.
 *
 *
 *
 *
 * <p>A chain is keyed by channel (a chain lives in one channel) and goes idle after
 * {@link #CHAIN_IDLE_RESET_MS} with no reply, after which the next peer message starts fresh.
 */
public final class BotChainStore {
  private static final Logger logger = LoggerFactory.getLogger(BotChainStore.class);

  
  public static final String CHAIN_MODEL = "opus-high";

  /** A chain with no reply for this long is considered over; the next peer message starts a new one. */
  static final long CHAIN_IDLE_RESET_MS = 30 * 60 * 1000L;

  /**
   * A peer bot OPENING a new conversation (it addressed R fresh - "R ...", an @-mention - rather
   * than replying to one of R's messages) restarts a stopped chain once the last turn is at least
   * this old, so an earlier ADJOURNED / turn cap does not mute it for half an hour.
   *
   */
  static final long OPENER_RESTART_MS = 2 * 60 * 1000L;

  
  public static final String PEERBOT_BOT_ID = "1000000000000000005";

  private static final int DEFAULT_MAX_TURNS = 10;
  private static final long DEFAULT_COOLDOWN_MS = 5_000L;
  private static final String DEFAULT_KILL_PHRASE = "stop chatting";
  /**
   * Always honoured on top of the configured phrase - the request named this one specifically, and
   * a kill switch nobody can remember is not a kill switch.
   */
  private static final String ALWAYS_KILL_PHRASE = "end chain";

  private static volatile Set<String> peerBotIds = parseIds("PEER_BOT_IDS");
  private static volatile int maxTurns = parseInt("PEER_BOT_MAX_TURNS", DEFAULT_MAX_TURNS);
  private static volatile long cooldownMs = parseLong("PEER_BOT_COOLDOWN_MS", DEFAULT_COOLDOWN_MS);
  private static volatile String killPhrase = parseText("PEER_BOT_KILL_PHRASE", DEFAULT_KILL_PHRASE);

  private static final Map<String, Chain> CHAINS = new ConcurrentHashMap<>();

  private static final class Chain {
    int turns;
    long lastReplyAt;
    boolean stopped;
    /** The previous peer message, to catch a chain that has started repeating itself. */
    String lastPeerText;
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

  /**
   * True if this author is an allowlisted peer bot AND the message actually invoked us (the "R"
   * trigger, an @-mention, or a reply to something R said - see the caller). Any other bot, and
   * any peer-bot message that was not addressed to us, stays ignored.
   */
  public static boolean isChainTrigger(final String authorId, final boolean invokesUs) {
    return invokesUs && authorId != null && peerBotIds.contains(authorId);
  }

  
  public static Set<String> defaultPeerBotIds() {
    return Set.of(PEERBOT_BOT_ID);
  }

  /** True if this author is on the peer-bot allowlist, regardless of what they said. */
  public static boolean isPeerBot(final String authorId) {
    return authorId != null && peerBotIds.contains(authorId);
  }

  /**
   * Tools a bot-invoked turn is allowed: read-only lookups only.
   *
   */
  public static final String CHAIN_TOOLS = "WebSearch,WebFetch,Read,Glob,Grep";

  private static final Pattern CMD_PATTERN = Pattern.compile("%%CMD(\\{.*?\\})%%", Pattern.DOTALL);

  /**
   * Strips every {@code %%CMD{...}%%} block out of a reply to a peer bot, leaving just the prose.
   *
   */
  public static String stripCommands(final String response) {
    return response == null ? "" : CMD_PATTERN.matcher(response).replaceAll("").trim();
  }

  /**
   * The terminal word both bots send, alone, once they agree. The receiving bot logs it and does
   * not reply, so a finished exchange ends instead of trading acknowledgements until the turn cap.
   *
   */
  public static final String TERMINAL_WORD = "ADJOURNED";

  /**
   * Told to R on every bot-invoked turn so it emits {@link #TERMINAL_WORD} instead of small talk.
   *
   */
  public static final String ADJOURN_NOTE = "[Peer bot turn. Do not adjourn early: if the other"
      + " bot dodged the question, contradicted itself, made a claim it has not backed up, or the"
      + " original ask is still unresolved, push on that like an investigator and make it answer."
      + " Only once the matter is genuinely settled and there is nothing left to say, reply with"
      + " exactly " + TERMINAL_WORD + " and nothing else. Never answer an acknowledgement with"
      + " another acknowledgement.]";

  /**
   * True if the message is the terminal word alone (case-insensitive, punctuation ignored).
   * "ADJOURN" counts too.
   *
   */
  public static boolean isAdjourned(final String text) {
    if (text == null) {
      return false;
    }
    final String letters = text.replaceAll("[^A-Za-z]", "");
    return (letters.equalsIgnoreCase(TERMINAL_WORD) || letters.equalsIgnoreCase("ADJOURN"))
        && text.trim().length() <= TERMINAL_WORD.length() + 2;
  }

  /**
   * True if the text carries a kill phrase - the configured one, "end chain", or the terminal
   * word on its own (case-insensitive).
   */
  public static boolean isKillPhrase(final String text) {
    if (text == null) {
      return false;
    }
    final String lower = text.toLowerCase();
    return isAdjourned(text)
        || lower.contains(ALWAYS_KILL_PHRASE)
        || (!killPhrase.isEmpty() && lower.contains(killPhrase.toLowerCase()));
  }

  /**
   * A human said something in this channel: the chain is over and the cap is forgiven, so the next
   * peer message starts a fresh one.
   *
   */
  public static void humanActivity(final String chainId) {
    if (chainId != null) {
      CHAINS.remove(chainId);
    }
  }

  /** As {@link #humanActivity(String)}, also remembering who spoke (see {@link #chainTools}). */
  public static void humanActivity(final String chainId, final String userId) {
    humanActivity(chainId);
    if (chainId != null && userId != null) {
      LAST_HUMAN.put(chainId, new Human(userId, System.currentTimeMillis()));
    }
  }

  private record Human(String userId, long at) {}

  private static final Map<String, Human> LAST_HUMAN = new ConcurrentHashMap<>();

  /** A human's say-so carries over to the bot turns after it for this long. */
  static final long SPONSOR_WINDOW_MS = 15 * 60 * 1000L;

  /**
   * Tools for one bot-driven turn. Read-only ({@link #CHAIN_TOOLS}) unless the most recent person
   * to speak in this channel, within {@link #SPONSOR_WINDOW_MS}, is a shell user: then the turn
   * also gets Bash, as that person would. Never Edit/Write/Agent, and discord commands stay
   * stripped ({@link #stripCommands}).
   *
   */
  public static String chainTools(final String chainId) {
    final String sponsor = sponsor(chainId, System.currentTimeMillis());
    return sponsor != null && com.projects.botconfig.AiConfig.canUseShell(sponsor)
        ? CHAIN_TOOLS + ",Bash" : CHAIN_TOOLS;
  }

  /** The person whose say-so a bot turn in this channel runs under right now, or null. */
  static String sponsor(final String chainId, final long now) {
    final Human h = chainId == null ? null : LAST_HUMAN.get(chainId);
    return h != null && now - h.at() <= SPONSOR_WINDOW_MS ? h.userId() : null;
  }

  /**
   * Claims one turn in {@code chainId}'s chain. Denies (and hard-stops the chain) on the kill
   * phrase or once the turn cap is used up; otherwise allows the turn and reports how long to
   * wait first so replies stay paced.
   */
  public static Turn requestTurn(final String chainId, final String peerText) {
    return requestTurn(chainId, peerText, false);
  }

  /**
   * As {@link #requestTurn(String, String)}; {@code opener} marks a message that addresses R fresh
   * instead of replying to it, which may restart a stopped chain (see {@link #OPENER_RESTART_MS}).
   */
  public static Turn requestTurn(final String chainId, final String peerText, final boolean opener) {
    if (isKillPhrase(peerText)) {
      stop(chainId);
      logger.info("[BOT-CHAIN] kill phrase in {} - chain stopped", chainId);
      return new Turn(false, 0, "kill phrase");
    }
    final long now = System.currentTimeMillis();
    final Chain chain = CHAINS.compute(chainId, (k, existing) ->
        existing == null
            || now - existing.lastReplyAt >= CHAIN_IDLE_RESET_MS
            || (opener && existing.stopped && now - existing.lastReplyAt >= OPENER_RESTART_MS)
            ? new Chain() : existing);
    synchronized (chain) {
      if (chain.stopped) {
        return new Turn(false, 0, "chain stopped");
      }
      if (chain.turns >= maxTurns) {
        chain.stopped = true;
        logger.info("[BOT-CHAIN] turn cap {} reached in {} - chain stopped", maxTurns, chainId);
        return new Turn(false, 0, "turn cap");
      }
      // Two agents with nothing new to say start echoing each other. That is the loop the cap
      // exists for, and it is recognisable well before turn 10, so end it as soon as it shows.
      final String normalised = peerText == null ? "" : peerText.trim().toLowerCase();
      if (!normalised.isEmpty() && normalised.equals(chain.lastPeerText)) {
        chain.stopped = true;
        logger.info("[BOT-CHAIN] repeated message in {} - chain stopped", chainId);
        return new Turn(false, 0, "duplicate message");
      }
      chain.lastPeerText = normalised;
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
  /** Test hook - pretend the last turn in this chain happened {@code agoMs} ago. */
  static void ageChain(final String chainId, final long agoMs) {
    final Chain chain = CHAINS.get(chainId);
    if (chain != null) {
      synchronized (chain) {
        chain.lastReplyAt = System.currentTimeMillis() - agoMs;
      }
    }
  }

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
      return defaultPeerBotIds();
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
