package com.projects.ai;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Persistent chat: one live {@code claude} process per active conversation (claude session),
 * reused across turns instead of a fresh {@code --print} + {@code --resume} per message, and
 * interruptible when the same person follows up mid-turn ("wait, do Y instead").
 *
 * <p>Safety, from the plan review:
 * <ul>
 *   <li>The command comes from {@link ClaudeCliRunner#buildCommand}, so {@code --tools} still
 *       limits the built-in tool set per tier (the coding stream command has no {@code --tools}).
 *       A process is reused only for the same tool tier, model and system prompt.</li>
 *   <li>The bridge token is passed as a FILE rewritten before each turn, so tool calls always act
 *       as the person who sent the current message, not whoever opened the process.</li>
 *   <li>RAM: at most {@link #MAX_LIVE} processes (~340 MB each on a 2.6 GB host), idle ones closed
 *       after {@link #IDLE_MS}, and no live process at all when MemAvailable is under
 *       {@link #MIN_AVAILABLE_KB}. Any time this returns null the caller runs the old one-shot
 *       path, so the pool can only add, never remove, a way to answer.</li>
 *   <li>Turns with image paths stay one-shot (vision input is only proven on that path).</li>
 * </ul>
 * Off with {@code AI_CHAT_STREAM=0}.
 */
public final class ChatStreamPool {
  private static final Logger logger = LoggerFactory.getLogger(ChatStreamPool.class);

  static final int MAX_LIVE = 2;
  static final long IDLE_MS = 10 * 60 * 1000L;
  static final long MIN_AVAILABLE_KB = 700_000L;
  private static final Path TOKEN_DIR =
      Paths.get(System.getProperty("java.io.tmpdir"), "gamer-bot-bridge");

  /** A live process plus what it was started with. {@code lock} = one turn at a time. */
  static final class Live {
    final ClaudeStreamSession session;
    final String key;
    final Path tokenFile;
    final ReentrantLock lock = new ReentrantLock();
    /** Context lines already sent to this process: only new ones go out on later turns. */
    final java.util.Set<String> sentContext = java.util.Collections.newSetFromMap(
        new java.util.LinkedHashMap<String, Boolean>(256, 0.75f, false) {
          @Override
          protected boolean removeEldestEntry(final Map.Entry<String, Boolean> e) {
            return size() > 2000;
          }
        });
    volatile String turnUserId;

    Live(final ClaudeStreamSession session, final String key, final Path tokenFile) {
      this.session = session;
      this.key = key;
      this.tokenFile = tokenFile;
    }
  }

  /**
   * The finished turn. {@code died}: the process ended mid-turn (killed by "re", crashed);
   * {@code error}: claude returned an error result (usage limit, API error). The caller must NOT
   * rerun either one-shot - the turn may already have acted.
   */
  record Outcome(String sessionId, JsonObject envelope, boolean interrupted, boolean timedOut,
      boolean died, boolean error, List<AnswerGate.ToolUse> tools) {
    Outcome(final String sessionId, final JsonObject envelope, final boolean interrupted,
        final boolean timedOut, final boolean died, final boolean error) {
      this(sessionId, envelope, interrupted, timedOut, died, error, List.of());
    }

    Outcome(final String sessionId, final JsonObject envelope, final boolean interrupted,
        final boolean timedOut) {
      this(sessionId, envelope, interrupted, timedOut, false, false);
    }

    String resultText() {
      return envelope != null && envelope.has("result") && !envelope.get("result").isJsonNull()
          ? envelope.get("result").getAsString() : "";
    }
  }

  /** claude session id -> its live process. */
  private static final Map<String, Live> BY_SESSION = new ConcurrentHashMap<>();
  /** Every live process, registered or still on its first turn: this is what MAX_LIVE counts. */
  private static final java.util.Set<Live> ALL = ConcurrentHashMap.newKeySet();
  private static final ScheduledExecutorService REAPER =
      Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "chat-stream-reaper");
        t.setDaemon(true);
        return t;
      });

  static {
    REAPER.scheduleWithFixedDelay(ChatStreamPool::reapIdle, 1, 1, TimeUnit.MINUTES);
  }

  private ChatStreamPool() {}

  /** True when this turn may use a live process. Low memory also frees idle ones. */
  static boolean usable(final String message) {
    if ("0".equals(System.getenv("AI_CHAT_STREAM"))) {
      return false;
    }
    if (message != null && message.contains("/r_img_")) {
      return false;
    }
    final long kb = memAvailableKb();
    if (kb >= 0 && kb < MIN_AVAILABLE_KB) {
      logger.info("[CHAT-STREAM] MemAvailable {} MB - using one-shot, freeing idle", kb / 1024);
      while (evictIdle()) {
        // close every idle live process
      }
      return false;
    }
    return true;
  }

  /**
   * Same person, same conversation, turn still running: interrupt it so their follow-up is
   * handled next with the partial work still in context. The interrupted turn ends silently.
   * Returns true when an interrupt was sent.
   */
  static boolean interruptForFollowUp(final String sessionId, final String userId) {
    final Live live = sessionId == null ? null : BY_SESSION.get(sessionId);
    if (live == null || userId == null || !userId.equals(live.turnUserId)
        || !live.session.isTurnRunning()) {
      return false;
    }
    if (CompactionGate.isCompacting(sessionId)) {
      // Interrupting now would throw the compaction away; the follow-up queues on live.lock.
      logger.info("[CHAT-STREAM] follow-up from {} - {} is compacting, queued instead",
          userId, sessionId);
      return false;
    }
    logger.info("[CHAT-STREAM] follow-up from {} - interrupting running turn in {}",
        userId, sessionId);
    return live.session.interrupt();
  }

  /**
   * Runs one turn on a live process, spawning (with {@code --resume}) when there is none.
   * Returns null only BEFORE anything was sent to claude, meaning "use the one-shot path"; in
   * that case no live process is left holding this session (one session, one writer).
   */
  static Outcome runTurn(final String resumeSessionId, final String model, final String tools,
      final String persona, final String override, final String context, final String message,
      final String userId, final String bridgeToken, final long timeoutSec) {
    final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec);
    final String key = key(model, tools, persona, override);
    Live live = resumeSessionId == null ? null : BY_SESSION.get(resumeSessionId);
    final boolean wantLive = usable(message);
    if (live != null && (!wantLive || !live.session.isAlive() || !live.key.equals(key))) {
      if (!retire(resumeSessionId, live, deadline)) {
        return new Outcome(resumeSessionId, null, false, true);
      }
      live = null;
    }
    if (!wantLive) {
      return null;
    }
    if (live == null) {
      live = spawn(resumeSessionId, model, tools, persona, override, key);
      if (live == null) {
        return null;
      }
    }
    try {
      if (!live.lock.tryLock(remaining(deadline), TimeUnit.NANOSECONDS)) {
        return new Outcome(resumeSessionId, null, false, true);
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      close(resumeSessionId, live);
      return null;
    }
    boolean started = false;
    final CompactionGate.Turn compaction =
        new CompactionGate.Turn(live.session.sessionId() != null
            ? live.session.sessionId() : resumeSessionId, TaskStatus.currentKey());
    try {
      writeToken(live.tokenFile, bridgeToken);
      live.turnUserId = userId;
      final CountDownLatch done = new CountDownLatch(1);
      final AtomicReference<JsonObject> envelope = new AtomicReference<>();
      final AtomicReference<String> subtype = new AtomicReference<>();
      final java.util.concurrent.atomic.AtomicBoolean isError =
          new java.util.concurrent.atomic.AtomicBoolean();
      final List<AnswerGate.ToolUse> used = new java.util.concurrent.CopyOnWriteArrayList<>();
      final ClaudeStreamSession.Listener listener = new ClaudeStreamSession.Listener() {
        @Override
        public void onToolUse(final String name, final JsonObject input) {
          used.add(new AnswerGate.ToolUse(name, String.valueOf(input)));
        }

        @Override
        public void onResultEnvelope(final JsonObject result) {
          envelope.set(result);
        }

        @Override
        public void onSystem(final JsonObject event) {
          compaction.observe(event.toString());
        }

        @Override
        public void onTurnEnd(final String sub, final boolean err, final Double costUsd) {
          subtype.set(sub);
          isError.set(err);
          done.countDown();
        }

        @Override
        public void onProcessExit(final int code) {
          done.countDown();
        }
      };
      final String fresh = newContext(live, context);
      final String text = fresh.isEmpty() ? message
          : "<turn-context>\n" + fresh + "\n</turn-context>\n\n" + message;
      if (!live.session.sendTurn(listener, text)) {
        close(live.session.sessionId(), live);
        return null;
      }
      started = true;
      final boolean finished = awaitTurn(done, live.session::lastActivityMs, live.session::isToolRunning, deadline);
      final String sid = live.session.sessionId() != null
          ? live.session.sessionId() : resumeSessionId;
      if (!finished) {
        live.session.interrupt();
        close(sid, live);
        return new Outcome(sid, null, false, true);
      }
      if (!live.session.isAlive() || envelope.get() == null) {
        close(sid, live);
        return new Outcome(sid, envelope.get(), false, false, true, false);
      }
      if (sid != null) {
        BY_SESSION.put(sid, live);
      }
      final boolean interrupted = "error_during_execution".equals(subtype.get());
      if (isError.get() && !interrupted) {
        // Usage limit / API error text: feed the limit manager like one-shot stderr does.
        ClaudeSessionLimitManager.processStderr(
            new Outcome(sid, envelope.get(), false, false).resultText());
        return new Outcome(sid, envelope.get(), false, false, false, true);
      }
      return new Outcome(sid, envelope.get(), interrupted, false, false, false, List.copyOf(used));
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      close(live.session.sessionId(), live);
      return started ? new Outcome(resumeSessionId, null, false, false, true, false) : null;
    } finally {
      compaction.close();
      live.turnUserId = null;
      writeToken(live.tokenFile, "");
      live.lock.unlock();
      trimToMax();
    }
  }

  /** Closes every live chat process ("re" stop-all). Returns how many. */
  public static int closeAll() {
    int n = 0;
    for (final Live l : List.copyOf(ALL)) {
      close(l.session.sessionId(), l);
      n++;
    }
    return n;
  }

  /** Live process count (including ones still on their first turn). */
  static int liveCount() {
    return ALL.size();
  }

  
  static String key(final String model, final String tools, final String persona,
      final String override) {
    return model + "|" + tools + "|" + persona + "@" + personaStamp(persona) + "|"
        + (override == null ? "" : Integer.toHexString(override.hashCode()));
  }

  
  private static String personaStamp(final String persona) {
    final Path dir = Paths.get(com.projects.botconfig.AppPaths.PROJECT_DIR, "personas");
    long stamp = 0;
    for (final String f : new String[] {persona + ".md", "_shared.md"}) {
      try {
        stamp = stamp * 31 + Files.getLastModifiedTime(dir.resolve(f)).toMillis();
      } catch (final IOException | RuntimeException ignored) {
        // missing file: part of the key either way
      }
    }
    return Long.toHexString(stamp);
  }

  /** Context lines this process hasn't seen yet (the transcript already holds the rest). */
  static String newContext(final Live live, final String context) {
    if (context == null || context.isBlank()) {
      return "";
    }
    final StringBuilder sb = new StringBuilder();
    for (final String line : context.split("\n")) {
      if (line.isBlank() || live.sentContext.add(line)) {
        sb.append(line).append('\n');
      }
    }
    return sb.toString().strip();
  }

  /** A live turn that prints nothing for this long is hung, not thinking. */
  static final long STALL_MS = 4 * 60 * 1000L;

  /**
   * Waits for the turn to end; false on the deadline or when the stream goes silent too long
   * while no tool call is in flight.
   */
  static boolean awaitTurn(final CountDownLatch done, final java.util.function.LongSupplier lastActivityMs,
      final java.util.function.BooleanSupplier toolRunning, final long deadline)
      throws InterruptedException {
    while (true) {
      final long left = remaining(deadline);
      if (left <= 0) {
        return done.getCount() == 0;
      }
      if (done.await(Math.min(left, TimeUnit.SECONDS.toNanos(5)), TimeUnit.NANOSECONDS)) {
        return true;
      }
      if (!toolRunning.getAsBoolean()
          && System.currentTimeMillis() - lastActivityMs.getAsLong() > STALL_MS) {
        logger.warn("[CHAT-STREAM] no output for {}s - treating turn as hung", STALL_MS / 1000);
        return false;
      }
    }
  }

  /** Waits for {@code live}'s turn (until the deadline) and closes it. False on timeout. */
  private static boolean retire(final String sessionId, final Live live, final long deadline) {
    try {
      if (!live.lock.tryLock(remaining(deadline), TimeUnit.NANOSECONDS)) {
        return false;
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
    try {
      close(sessionId, live);
      return true;
    } finally {
      live.lock.unlock();
    }
  }

  private static long remaining(final long deadline) {
    return Math.max(0, deadline - System.nanoTime());
  }

  private static Live spawn(final String resumeSessionId, final String model, final String tools,
      final String persona, final String override, final String key) {
    if (liveCount() >= MAX_LIVE && !evictIdle()) {
      logger.info("[CHAT-STREAM] {} live and all busy - using one-shot", MAX_LIVE);
      return null;
    }
    try {
      Files.createDirectories(TOKEN_DIR);
      final Path tokenFile = Files.createTempFile(TOKEN_DIR, "t", ".token",
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
      final List<String> cmd = streamCommand(ClaudeCliRunner.buildCommand(model, tools, null,
          override, resumeSessionId, persona, true));
      final String path = System.getenv("PATH");
      final Map<String, String> env = Map.of(
          "DISCORD_BRIDGE_URL", String.valueOf(DiscordBridge.baseUrl()),
          "DISCORD_BRIDGE_TOKEN_FILE", tokenFile.toString(),
          "PATH", com.projects.botconfig.AppPaths.PROJECT_DIR + "/scripts"
              + (path == null ? "" : ":" + path));
      final ClaudeStreamSession s = ClaudeStreamSession.spawn(
          "chat:" + (resumeSessionId == null ? "new" : resumeSessionId), cmd, env, model,
          ClaudeCliRunner.isLockedDown(tools) ? ClaudeCliRunner::scrubSecrets : null);
      final Live live = new Live(s, key, tokenFile);
      ALL.add(live);
      if (resumeSessionId != null) {
        BY_SESSION.put(resumeSessionId, live);
      }
      logger.info("[CHAT-STREAM] started live process ({}; model={}, {} live)",
          resumeSessionId == null ? "new session" : "resume " + resumeSessionId, model,
          liveCount());
      return live;
    } catch (final IOException e) {
      logger.warn("[CHAT-STREAM] spawn failed: {}", e.getMessage());
      return null;
    }
  }

  /** The one-shot chat command, switched to streaming JSON in and out. */
  static List<String> streamCommand(final List<String> oneShot) {
    final List<String> cmd = new ArrayList<>(oneShot);
    final int of = cmd.indexOf("--output-format");
    if (of >= 0 && of + 1 < cmd.size()) {
      cmd.set(of + 1, "stream-json");
    }
    final int print = cmd.indexOf("--print");
    cmd.addAll(print + 1, List.of("--input-format", "stream-json", "--verbose"));
    return cmd;
  }

  /** Closes the least recently used idle process. False when every one is mid-turn. */
  private static boolean evictIdle() {
    Live lru = null;
    for (final Live l : ALL) {
      if (!l.lock.isLocked()
          && (lru == null || l.session.lastActivityMs() < lru.session.lastActivityMs())) {
        lru = l;
      }
    }
    if (lru == null) {
      return false;
    }
    close(lru.session.sessionId(), lru);
    return true;
  }

  /** After a turn: bursts of new conversations may have spawned past MAX_LIVE. */
  private static void trimToMax() {
    while (liveCount() > MAX_LIVE && evictIdle()) {
      // evicted one
    }
  }

  private static void reapIdle() {
    final long now = System.currentTimeMillis();
    for (final Live l : List.copyOf(ALL)) {
      if (!l.session.isAlive() || (!l.lock.isLocked()
          && now - l.session.lastActivityMs() > IDLE_MS)) {
        close(l.session.sessionId(), l);
      }
    }
  }

  private static void close(final String sessionId, final Live live) {
    if (!ALL.remove(live)) {
      return;
    }
    BY_SESSION.values().removeIf(l -> l == live);
    Thread.startVirtualThread(() -> {
      live.session.close();
      try {
        Files.deleteIfExists(live.tokenFile);
      } catch (final IOException ignored) {
        // tmp file; the OS cleans it eventually
      }
    });
    logger.info("[CHAT-STREAM] closed live process for {}", sessionId);
  }

  private static void writeToken(final Path file, final String token) {
    try {
      Files.writeString(file, token == null ? "" : token, StandardCharsets.UTF_8);
    } catch (final IOException e) {
      logger.warn("[CHAT-STREAM] token write failed: {}", e.getMessage());
    }
  }

  /** MemAvailable from /proc/meminfo in kB, or -1 when unreadable. */
  static long memAvailableKb() {
    try {
      for (final String line : Files.readAllLines(Paths.get("/proc/meminfo"))) {
        if (line.startsWith("MemAvailable:")) {
          return Long.parseLong(line.replaceAll("\\D+", ""));
        }
      }
    } catch (final IOException | NumberFormatException e) {
      logger.debug("Could not read MemAvailable: {}", e.toString());
      // fall through
    }
    return -1;
  }
}
