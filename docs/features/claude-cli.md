# Claude CLI runner

## 1. Purpose

Every AI reply, background summary and persona utterance the bot produces is a child `claude`
process (Claude Code CLI, `--print` mode) spawned from the JVM. This feature builds those command
lines (system prompt, persona, tools, model, effort, resume, MCP), gates how many run at once,
enforces timeouts, parses the output, and watches subscription usage (session/weekly %) so the
bot can show it in its Discord status, downgrade opus when usage runs high, and defer replies when
usage is exhausted. It also covers the long-lived OAuth credential the CLI runs on.


## 2. Files

| File | Role |
|---|---|
| `src/main/java/com/projects/ai/ClaudeCliRunner.java` | All one-shot CLI paths: command builder, locks, process lifecycle, output parsing, the chat `SYSTEM_PROMPT`, coding prompt/tools, persona one-shot, `stopAllRunning`, arg-size logging |
| `src/main/java/com/projects/ai/ClaudeSessionLimitManager.java` | Parses CLI stderr for "usage limit" / "Session limit resets" lines, sets Discord custom status, exposes `wasLimitedRecently()` |
| `src/main/java/com/projects/ai/ClaudeUsageMonitor.java` | Shows each new usage reading in the status text + ONLINE/DND; 120 s tick holds the deferred-reply retry queue |
| `src/main/java/com/projects/ai/CcquotaTracker.java` | Reads session/weekly usage from the CLI's `rate_limit_event` stream lines; one tiny haiku probe when there is no recent reading |
| `src/main/java/com/projects/ai/ClaudeCallLog.java` | ThreadLocal call attribution (`mark` by callers, `emit` by runner) -> `[CLAUDE-CALL]` audit log line |
| `src/main/java/com/projects/ai/FallbackGif.java` | The "Claude failed" response: a `send_gif` CMD carrying `"fallback":true`; `isFallback()` is how callers detect a failed CLI call |
| `src/main/java/com/projects/ai/UserTokenStore.java` | `logs/user_tokens.json` per-user tokens/cost totals; written by coding usage only |
| `src/main/java/com/projects/botconfig/AiConfig.java` | Env-driven tiers: `AI_TOOLS_FULL/READ/NONE`, `AI_OPUS_GUILD`, `AI_CODING_SESSIONS`; `canCode`, `canUseShell`, `getChatToolsFlag`, `builtinTools` |
| `mcp.json` | MCP servers for chat turns: `discord` (`node scripts/discord-mcp.js`) |
| Tests: `src/test/java/com/projects/ai/ClaudeCliConcurrencyTest.java` | Global permits > 1 / default 4; user queue wait default 900 s; timeout message wording |
| `.../ai/ClaudeCommandSizeLoggingTest.java` | `logCommandSizes` INFO / WARN (>=100 KB) / ERROR (>=128 KB, names E2BIG) |
| `.../ai/ChatToolsRestrictionTest.java` | `buildCommand` emits `--tools` with MCP entries stripped |
| `.../ai/OpusModelTest.java` | `OPUS_MODEL == "claude-opus-5-6"`; `codingModel()` is opus or downgraded sonnet |
| `.../ai/DirectCodingModeTest.java` | `AI_CODING_SESSIONS` flag parsing; chat `SYSTEM_PROMPT` contains direct-edit, rebuild, git-safety and file-access sections |
| `.../ai/PersonaInjectionTest.java` | Single `--append-system-prompt` carrying persona + context + typing anchor, in that order; `--system-prompt` precedes it |
| `.../botconfig/AiConfigCodingGateTest.java` | Non-owner gets no Edit/Write/Agent; FULL users get Bash; strangers don't; `builtinTools` |
| `.../ai/TokenStatsFooterTest.java:116`, `.../logging/DiscordLogAppenderTest.java:45-46`, `.../ai/BotChainStoreTest.java:213`, `.../ai/ChatRebuildTriggerTest.java:124` | Incidental references to runner / AiConfig |

## 3. Entry points

Public API of `ClaudeCliRunner` and the callers that use it (callers' internals belong to other docs):

| API | Caller(s) |
|---|---|
| `run(message, model, tools, ctx, userId)` `:430` | Channel rename theme `MessageListener.java:632` (sonnet, tools `"none"`) |
| `runWaiting(...)` 5-arg `:448`, 6-arg `:457` | Nightly compaction `NightlyCompactionScheduler.java:229` (sonnet, `Read,Write,Edit,Glob,Grep`, 300 s); persona mood `PersonaMood.java:113` (sonnet, `Read,Grep,Glob`, 300 s); persona refine `PersonaRefine.java:80` (opus, `Read,Grep,Glob,Edit`, 900 s); persona avatar `PersonaRefine.java:155` (sonnet, `...,Bash`, 600 s); League analysis `LeagueAnalyzer.java:165,207` (opus, tools null, 180 s); daily message `DailyMessageScheduler.java:331` (disabled, `Bot.java:95-96`) |
| `runAsPersona(persona, prompt, model)` `:1484` | Persona death eulogy `PersonaEulogy.java:108` (model `opus-medium`) |
| `stopAllRunning()` `:112` | `re` text command -> `MessageListener.java:328` -> `handleStopClaudes` `:494-507` (gated by `canRebuild`: opus guild or `canCode`) |
| `runUnderCliLock(timeout, task)` `:159` | `CcquotaTracker.refresh` |
| `FLAIR_OVERRIDE_PROMPT` `:1289` | Passed as `systemPromptOverride` by `MessageListener.java:1327` when `flair ` prefix + `canCode` (`:1069-1073`) |
| `runCodingTurn`, `runWithTracking`, `runWithTrackingOverride` | **No callers** (dead) |

Other entry points:
- `Bot.java:84` `ClaudeSessionLimitManager.init(jda)`; `Bot.java:86` `ClaudeUsageMonitor.start(jda)` (after `awaitReady`).
- `ClaudeUsageMonitor.enqueueRetry` from `MessageListener.java:1657` (`queueMentionForRetry`), `:1712`, `:1772`; `ClaudeUsageMonitor.cancel` from `ReactionListener.java:105` (queue emoji removed).
- `CcquotaTracker.getCached()` read by `MessageListener.java:1637` (`deferMentionIfUsageMaxed`) and `:1708`.
- `ClaudeSessionLimitManager.wasLimitedRecently()/getLastSessionLimit()` read by `MessageListener.java:1335-1337`.
- `AiConfig` gates read by: `MessageListener` (`canRebuild` `:510-513`, flair `:1070`, opus guild `:1076,1755`, tools `:1264,1733`), `CommandListener.java:554,559`, `ReactionListener.java:254`, `BotChainStore.java:250` (`canUseShell` of the human sponsor), `ChatRebuildTrigger.java:64` (`canCode`), `DiscordCommandExecutor.java:252-267` (coding-session flag, `canCode`), `RivalsMatchTracker.java:501,528` and `ApexSessionManager.java:510` (`isFullToolsUser` as a crew list).

## 4. Paths

### 4.1 Command construction: `buildCommand` (`ClaudeCliRunner.java:1572-1677`)

Overloads: 3-arg `:1553` (no persona) and 4-arg `:1558` (persona = `PersonaStore.pick(null)`, i.e. today's active rotation persona; the comment at `:1560` saying "freshly rolled" is stale). 7-arg is package-private for tests.

Order of argv:
1. `claude --print` (`:1576-1577`).
2. If `jsonOutput`: `--output-format json`, plus `--mcp-config <PROJECT_DIR>/mcp.json` when the file exists (`:1578-1588`). Only chat turns pass `jsonOutput=true`, so MCP servers load only there (comment `:1581-1582`).
3. `--dangerously-skip-permissions` (`:1589`).
4. `--resume <id>` if resuming (`:1591-1594`), placed early so it is never right before a positional.
6. `--system-prompt <override or SYSTEM_PROMPT>` (`:1629-1631`).
7. One `--append-system-prompt` (`:1637-1664`) = persona text (`PersonaStore.load`) or, if that is empty/null persona, the full `CLAUDE.md` read fresh (`loadClaudeMd` `:1274-1286`) + `\n\n---\n\n` + conversation context + `\n\n---\n\n` + `PersonaStore.typingAnchor(persona)`. Only one flag because the CLI honours only the last `--append-system-prompt` (comment `:1639-1643`).
8. If `allowedTools != null`: `--tools <builtinTools(allowedTools)>` then `--allowedTools <allowedTools>` (`:1665-1674`).
9. No positional prompt: callers pipe the message on stdin (`:1675`). This is what makes it safe for the variadic `--allowedTools`/`--tools` to be last.

`builtinTools` (`AiConfig.java:136-148`) drops blank, `none` and `mcp__*` entries. So `"none"` yields `--tools ""` (all built-ins disabled) and `--allowedTools none`.

When `allowedTools == null` no `--tools` is emitted and, with `--dangerously-skip-permissions`, the model gets the CLI's full default tool set (Bash, Edit, Write…). Callers passing null: `runAsPersona`, `LeagueAnalyzer`, `DailyMessageScheduler`.

### 4.2 Chat turn: `runChatTurn` -> `executeChatTurnInternal` (`:527-677`)

1. Per-user slot: `lockFor(userId)` (fair `Semaphore(1)` per user id, `:62-64`), `tryAcquire(userQueueWaitSeconds())` (default 900 s, env `CLAUDE_USER_QUEUE_WAIT_SECONDS`, `:73-83`). Timeout -> `ChatTurn(resumeSessionId, USER_QUEUE_TIMEOUT_MESSAGE)` (`:532-534`). Interrupt also returns false -> same message.
2. Global slot: `GLOBAL_CLI_LOCK.tryAcquire(300 s)` (`:537`). Fail -> "Di queue full and mi cyaan get a slot, try again bredda." Interrupt -> "Interrupted waiting for CLI slot."
3. `PersonaStore.pick(resumeSessionId)` (`:565`): bound persona for a resumed session if still alive and active, else today's active persona. `PersonaAvatar.applyAsync(persona)` fires immediately (`:571`).
4. `buildCommand(..., persona, jsonOutput=true)` (`:572`); logs, `ClaudeCallLog.emit("chat", model, resume)` (`:580`; logs the requested model, not the effective one), `logCommandSizes("[chat/new]"|"[chat/resume]")`.
5. `DiscordBridge.issueToken(guild, channel, user, canCode(user))` (`:586`). If a token and `baseUrl` exist: env `DISCORD_BRIDGE_URL`, `DISCORD_BRIDGE_TOKEN`, and `PATH` prefixed with `PROJECT_DIR/scripts` so the `discord` helper is on PATH (`:591-597`). Revoked in `finally` (`:675`). See [discord-tools.md](discord-tools.md).
6. Spawn in `PROJECT_DIR`; virtual threads write the message to stdin then close it, and drain stdout/stderr line-by-line (`:598-628`).
7. `waitFor(1200 s)` (`TIMEOUT_SECONDS`, `:19`). Timeout -> `destroyForcibly`, join threads 3 s, return `ChatTurn(resume, "Request timed out.")` (`:630-638`).
8. Join 5 s each. Non-empty stderr -> WARN log + `ClaudeSessionLimitManager.processStderr` (`:643-647`).
9. Non-zero exit -> `ChatTurn(resume, FallbackGif.command())` (`:648-651`). stdout is discarded on this path.
10. Parse: first `{` in stdout onward as JSON (`:654-661`). No `{` -> returns raw stdout or "No response.". `session_id` (fallback: the resume id) and `result` (fallback ""). `PersonaStore.bind(sessionId, persona)`, `TokenStatsFooter.record(sessionId, env)` (`:667-668`). Empty result -> "No response.".
11. Any exception (including a JSON parse error) -> `ChatTurn(resume, "Failed to run Claude: " + msg)` (`:671-673`).
12. Back in `runChatTurn`: release global, release user, `ClaudeCallLog.clear()`.

Callers then detect failure with `FallbackGif.isFallback(text)` and, if `wasLimitedRecently()`, queue the mention (chat-routing.md).

### 4.3 Plain/legacy/system one-shots: `run`, `runWaiting`, `execute`, `executeInternal` (`:430-796`)

- `run` (`:430`): per-user slot (same queueing as 4.2), then `execute`. `runWithTracking`/`runWithTrackingOverride` are identical shapes with no callers.
- `runWaiting` (`:457`): `SYSTEM_LOCK` (single shared `Semaphore(1)`, `:47`) with the caller's `waitSeconds`; timeout or interrupt -> returns **null** (callers must null-check). Then `execute`.
- `execute` (`:684`): `GLOBAL_CLI_LOCK.tryAcquire(300 s)`; failures return the same strings as 4.2. Calls `executeInternal`, then releases.
- `executeInternal` (`:706`): `buildCommand` 4-arg (persona = active rotation persona appended even to custom system prompts like compaction/LeagueAnalyzer), `ClaudeCallLog.emit("execute", ...)`, size log, spawn, stdin pipe, 1200 s timeout -> "Request timed out."; stderr -> `processStderr`; non-zero exit -> `FallbackGif.command()`; else trimmed stdout (plain text, no JSON) or "No response."; exception -> "Failed to run Claude: …".

### 4.4 Model selection and opus downgrade (`effectiveModel` `:141-152`)

Any requested model whose lowercase contains `opus` becomes `"sonnet"` when `CcquotaTracker.getCached().sessionPercent() >= 70` (`USAGE_DOWNGRADE_THRESHOLD`, `:60`). Reads only the cache (no extra call). Null cache -> no downgrade. Logged `[USAGE] session N% >= 70% - downgrading`. Applied in `buildCommand`, `codingModel()`, and `runCodingTurn`. Weekly % is not considered.

### 4.5 Tool tiers (`AiConfig.java`)

- `canUseShell(u)` (`:57-59`): in `AI_TOOLS_FULL`.
- `getChatToolsFlag(u)` (`:118-130`), the one chat uses:
  - canCode: `WebSearch,WebFetch,Read,Glob,Grep,Edit,Write,Bash,Agent,mcp__discord`
  - canUseShell: `WebSearch,WebFetch,Read,Glob,Grep,Bash,mcp__discord`
  - everyone else: `WebSearch,WebFetch,Read,Glob,Grep,mcp__discord`
- Bot-invoked turns use `BotChainStore.chainTools` instead (read-only, + Bash only if the last human in the channel `canUseShell`).
- `getAllowedToolsFlag` (`:99-110`) is unused except in a test; `AI_TOOLS_READ` and default return the same list; `AI_TOOLS_NONE` is parsed (`:13`) but never consulted.
- `--tools` is what actually restricts the tool set; `--allowedTools` alone is a no-op under `--dangerously-skip-permissions` (comment `ClaudeCliRunner.java:1666-1669`).
- MCP tools are not restricted by `--tools`: every chat turn loads both MCP servers from `mcp.json`. `mcp__discord` capability is scoped server-side by the bridge token's `fullTools` flag.
- The chat `SYSTEM_PROMPT` tells the model to edit code itself and emit `%%CMD{"action":"rebuild"}%%` (`:847-864`); whether it actually can is decided only by the tool tier above.

### 4.6 Lurker (removed)

### 4.7 Persona one-shot (`runAsPersona` `:1484-1551`)

Null persona/prompt -> null. `GLOBAL_CLI_LOCK.tryAcquire(60 s)` (no per-user or system lock). `buildCommand(model, null, null, PERSONA_ONESHOT_PROMPT, null, personaName, false)`: named persona appended, no tools flag (so default tools), no JSON/MCP. Prompt on stdin. 180 s timeout -> null; non-zero exit -> null; stderr is never read. Success -> trimmed stdout or null if empty.

### 4.8 Coding (`:183-420`)

- Live path: `CodingFlow` gets `codingSystemPrompt()` (`CODING_SYSTEM_PROMPT`, persona-free, `%%CODE{…}%%` output contract `:183-234`), `codingTools()` = `WebSearch,WebFetch,Read,Glob,Grep,Edit,Write,Bash,Agent,TodoWrite` (`:236-237`) and `codingModel()` = `effectiveModel(OPUS_MODEL)`, and runs them in `ClaudeStreamSession` (stream-json, no global lock, MAX_LIVE 3). Usage from its result envelope -> `recordCodingUsage` -> `UserTokenStore.addUsage` (input+output tokens, `total_cost_usd`; skipped when tokens <= 0). The whole flow is off unless `AI_CODING_SESSIONS` is truthy (`AiConfig.java:29,62-64`).
- Dead one-shot path `runCodingTurn` (`:275-355`): global lock 60 s; `--output-format json`, `--resume`, `--allowedTools CODING_TOOLS` followed by `--system-prompt` (comment `:299-302` on the variadic trap), message positional; `runProcessCapture` (`:373-420`) 1200 s, stdin `/dev/null`, logs stderr only when stdout is empty; parses `session_id`/`result`.

### 4.9 Stop everything (`stopAllRunning` `:112-133`)

Walks `ProcessHandle.current().descendants()`; `destroyForcibly` on any whose executable is `claude`/`*/claude`, or whose command line contains the substring `claude`. Returns the count. `handleStopClaudes` also calls `ClaudeStreamSession.closeAll()` first and replies "nothing running 🤷" or "stopped N claude process(es), M coding session(s) 🛑".

### 4.10 Arg-size guard (`logCommandSizes` `:806-844`)

Run before every spawn in the runner. Sums UTF-8 bytes, itemises args >= 1 KB by the preceding `--flag` (or `argN`), logs INFO; WARN at >= 100 KB (`ARG_WARN_BYTES`); ERROR at >= 128 KB (`MAX_ARG_BYTES`, Linux `MAX_ARG_STRLEN`) naming E2BIG/errno 7. Values are never logged. It only observes; nothing truncates.

### 4.11 Call audit (`ClaudeCallLog`)

### 4.12 Session-limit stderr parse (`ClaudeSessionLimitManager.processStderr` `:47-70`)

Regexes in order (`:83-113`): `usage limit reached|<epoch>` -> formatted `h:mma z` in America/New_York (format failure -> "soon"); `Session limit resets <h:mm>AM|PM (<tz>)`; generic `limit will reset at|resets <time>`. On match: stores `lastSessionLimit`, `lastLimitCaptureMs`, sets JDA custom status "Session limit resets X" (if `init` ran), returns a FallbackGif command (callers ignore it). `wasLimitedRecently()` = capture within 60 s. Only chat and `executeInternal` feed it.

### 4.13 Usage monitoring (`CcquotaTracker`, `ClaudeUsageMonitor`)

- Source: `{"type":"rate_limit_event","rate_limit_info":{...,"unifiedWindows":{"five_hour":{"utilization":0.24,"resetsAt":<epoch s>},"seven_day":{...}}}}`, which the CLI adds to stream-json output on a model response. Works with the setup-token; no interactive login. `unifiedWindows` is not in the SDK types (anthropics/claude-code#91857), so a CLI update could change it.
- `observe` is called from `ClaudeStreamSession.dispatch` (live chat and coding), `observeLine` from the one-shot chat path. Text/json one-shots (persona, scheduled jobs) emit no event; the next chat turn catches up.
- `parse`: percent is floored (99.6 -> 99). Top-level `status: rejected` makes the window named by `rateLimitType` 100. A window the event doesn't mention keeps its old value. No numbers at all -> WARN with the raw event.
- `getCached()` reads a window as 0 % once its `resetsAt` passes. A maxed bot makes no calls, so no event would announce the reset.
- `refresh(maxAge)`: when the last reading is older, runs `claude --print --model haiku ... "ok"` from the temp dir under the CLI lock (60 s), at most every 5 min. Used by the tick (60 min) and `BackgroundCodeReview` (15 min).
- `tick` (first at 20 s, then every 120 s): `refresh`, status update, and with headroom `drainQueue` runs each pending retry once; callers re-enqueue themselves on failure. New events update only the status: draining on them would loop, since a failed retry emits an event too.
- Status: `Session N% · Resets h:mmPM[ · Wk W%]` (weekly at >= 80 %), `DO_NOT_DISTURB` when either is >= 100 else `ONLINE`.
- `enqueueRetry(key, r)` replaces any entry with the same key (message id); `cancel(key)` removes it.

### 4.14 Credential renewal (removed)

- The bot's CLI calls authenticate with `CLAUDE_CODE_OAUTH_TOKEN` from `~/.gamer-bot/claude-auth.env` (sourced by host-rebuild.sh each JVM start). It is a `claude setup-token` grant, scope `user:inference`, 365 days.

## 5. State & persistence

| State | Where | Thread-safety / lifetime |
|---|---|---|
| `GLOBAL_CLI_LOCK` | `ClaudeCliRunner.java:30`, `Semaphore(CLAUDE_CLI_CONCURRENCY or 4)`, non-fair | Static, read once at class init |
| `USER_LOCKS` | `:45`, `ConcurrentHashMap<userId, Semaphore(1, fair)>` | Grows forever (one entry per user ever seen) |
| `SYSTEM_LOCK` | `:47`, `Semaphore(1)` | Serialises all `runWaiting` callers |
| `ClaudeCallLog.CURRENT` | ThreadLocal | Cleared in each public entry's finally |
| `CcquotaTracker.latest` | volatile `Reading` | Lost on restart; the first tick (20 s) probes for a new one |
| `ClaudeUsageMonitor.PENDING` | `ConcurrentLinkedQueue<Pending>` | In-memory only: queued replies are lost on restart (chat-routing has a separate offline-message catch-up) |
| `ClaudeSessionLimitManager.lastSessionLimit` / `lastLimitCaptureMs` | static (the former not volatile) | Lost on restart |
| claude session transcripts | CLI's own store under `~/.claude` | Resume ids are kept by ChatSessionStore (chat-routing.md) |

## 6. Timing & concurrency

- Lock order for user paths: per-user slot (900 s) -> global (300 s). `runWaiting`: SYSTEM (caller's wait) -> global (300 s). `runAsPersona`, `runCodingTurn`: global only (60 s). usage probe: global (60 s).
- A user's second message waits behind their first (fair per-user semaphore), so worst-case wait before spawn is 900 + 300 s.
- Process timeouts: chat/execute/coding one-shot 1200 s; persona one-shot 180 s; usage probe 60 s.
- On timeout only the `claude` process is `destroyForcibly`'d, not its descendants.
- Usage monitor: tick every 120 s (first at 20 s); idle probe when the reading is over 60 min old.
- `ClaudeStreamSession` (coding) and `RebuildSummaryReporter` run claude outside the global semaphore.
- Startup: `ClaudeSessionLimitManager.init` and `ClaudeUsageMonitor.start` run after `jda.awaitReady()` (`Bot.java:84,86`); calls before that skip status updates.

## 7. External dependencies

- MCP servers (chat only): `node scripts/discord-mcp.js`.
- Playwright + Chromium (renewal); Discord REST (renewal DMs).
- Env vars: `CLAUDE_CLI_CONCURRENCY` (4), `CLAUDE_USER_QUEUE_WAIT_SECONDS` (900), `AI_TOOLS_FULL`, `AI_TOOLS_READ`, `AI_TOOLS_NONE` (unused), `AI_OPUS_GUILD`, `AI_CODING_SESSIONS`, `CLAUDE_CODE_OAUTH_TOKEN` (from claude-auth.env), `PROJECT_DIR` (via `AppPaths`), child env `DISCORD_BRIDGE_URL`/`DISCORD_BRIDGE_TOKEN`/`PATH`.
- `AiConfig` reads env once at class load; editing `.env` needs a JVM restart (`ree` re-sources it, host-rebuild.sh:60-70).

## 8. Invariants & gotchas

Status of the known history items:

| Item | Status in current code |
|---|---|
| `--allowedTools` is variadic and eats a following positional prompt | Handled in `buildCommand` (prompt goes via stdin, `:1675`), `runCodingTurn` (`--system-prompt` after it, `:299-306`) and `ClaudeStreamSession` (`:190-195`). |
| master_log dumps hit the 128 KB single-arg E2BIG limit | Fixed at the source: `MessageListener.loadMasterLog` (`:1921-1937`) returns a short reference, not the file (the file is now ~640 KB). `logCommandSizes` warns/errors before exec. Context still travels as one argv entry (`--append-system-prompt`), so a huge server context or recent-messages slice could still hit it. |
| `--system-prompt` does not suppress CLAUDE.md autoload; use `--setting-sources user` | Acknowledged in comments (`:310-314`, `:1633-1636`) and accepted: CLAUDE.md is no longer appended manually, but it **is** still auto-loaded into every call (chat, background), because `--setting-sources` is never passed. The `loadClaudeMd` fallback re-appends it when no persona resolves, which double-loads it. |

Pinned by quoted user requests:

Other must-holds:
- Only one `--append-system-prompt` per command; persona first, context, then anchor last (`:1639-1664`).
- `--tools` must accompany `--allowedTools` whenever a restricted tier is meant; `null` tools means *everything*.
- Messages for `buildCommand` callers go on stdin; never append a positional prompt after `--allowedTools`/`--tools`/`--mcp-config` (all variadic).
- `FallbackGif.isFallback` (marker `"fallback":true`) is the only supported failure test; don't sniff URLs.
- The coding prompt is persona-free on purpose (`:307-309`).

## 9. Tests

Covered: concurrency defaults and queue message; arg-size log levels; `--tools` presence and MCP stripping; opus constant; direct-coding flag and prompt sections; persona/context/anchor single-flag ordering; tool tiers and `builtinTools`.

Gaps: no test for argv ordering vs variadic flags; no test of `effectiveModel` downgrade at 70 %, model suffix parsing (`-think`, `-high`, `xhigh`), or `opus` alias; nothing for `ClaudeSessionLimitManager` regexes, `ClaudeUsageMonitor` queue/drain/status; nothing for timeout/exit-code/JSON-parse branches of `executeChatTurnInternal`; nothing for `stopAllRunning` matching.

## Persistent chat processes (`ai/ChatStreamPool`, 2026-10-28)

Chat turns first try a live `claude` process (`--print --input-format stream-json
--output-format stream-json --verbose`) and fall back to the one-shot path whenever the pool
returns null.

- **Command**: `streamCommand(buildCommand(model, tools, null, override, resume, persona, true))`,
  so `--tools`, `--mcp-config`, `--strict-mcp-config` (new: only mcp.json servers, never the
  account's claude.ai connectors) and the persona are identical to one-shot. Per-turn context
  (history, server context, house rules, Enshrouded briefing) goes into the user message inside
  `<turn-context>` instead of the system prompt.
- **Keying**: one live process per claude session id (`BY_SESSION`). Reused only when tools,
  model and system-prompt override match; otherwise the old process is closed first (a session is
  never driven by two processes). Spawned untracked via `ClaudeStreamSession.spawn`, so coding's
  `LIVE`/`MAX_LIVE`/reaper never see chat processes.
- **Bridge token**: env `DISCORD_BRIDGE_TOKEN_FILE` (0600 file under `java.io.tmpdir/
  gamer-bot-bridge/`) rewritten with the current speaker's token before each turn and blanked
  after. `scripts/discord` and `scripts/discord-mcp.js` read the file per call.
- **Limits**: `MAX_LIVE` = 2, idle close after 10 min (reaper every minute), LRU idle eviction on
  spawn, none when `/proc/meminfo` MemAvailable < 700 MB. Turns with `/r_img_` paths stay one-shot.
  `AI_CHAT_STREAM=0` disables it (needs a full service restart to read `.env`).
- **Follow-ups**: `runChatTurn` calls `interruptForFollowUp(resume, user)` before taking the user
  slot. If the same user's turn is running on that session it is interrupted; the interrupted turn
  returns `ChatTurn(sid, "", posted)` (silent) and the follow-up runs next on the same session.
  Only works when the follow-up resolves to the same session id (reply chain or channel latest).
- **Timeout**: interrupt + close the process; `Request timed out.` unless something was posted.
- `re` closes these too (`ChatStreamPool.closeAll`). Processes die with the JVM on rebuild; the
  next turn re-spawns with `--resume`.
- Measured on the host with haiku: turn 1 9.3 s (spawn), turn 2 3.3 s, context kept.

## Phase 4 candidates (not done, owner to decide)

Java that could become rules + generic tools: persona-refine / persona-mood schedulers
(`set_reminder` with a prompt could cover them), `GameOfTheDayProvider` (dead: daily message is
disabled), the `CODE_CLAIM_PATTERN` tripwire. Event-driven Java (ready checks, presence trackers,
starboard, league/rivals/apex/letterboxd/pepito pollers) stays.
- `runTurn` returns null ONLY before anything is sent; after that it returns an `Outcome` with
  `died` (process ended mid-turn: `re`, crash) or `error` (error result; text fed to
  `ClaudeSessionLimitManager.processStderr`). The runner answers those with the posted ids or the
  fallback gif and never reruns the turn one-shot.
- Before a session is handed to the one-shot path (images, low memory) or a process with a
  different key, its live process is retired (waiting out a running turn), so one claude
  session never has two writers.
- Reuse key = model | tools | persona@mtime(persona file, _shared.md) | override hash.
- Context lines are sent once per process (`Live.sentContext`); later turns only carry new lines.
- `ALL` counts every process including first-turn ones; `trimToMax` after each turn, and low
  MemAvailable closes all idle ones. One deadline covers lock wait + turn.
- Live posts and the final reply share the 5-send budget (`parseAndExecute(..., priorSends)`).
- Known: a background Bash loop started in one turn would act as the next speaker's token
  (Bash tiers only, which are already root-equivalent).

## Lockdown for everyone but the owner (2026-10-28)

- `isLockedDown(tools)` = the tool flag has no `Agent` (every tier except the owner's; contributors hold
  Edit/Write but still no Agent, so they stay locked down).
- Locked-down turns get `--settings LOCKDOWN_SETTINGS`: Bash sandbox on (bubblewrap;
  `allowUnsandboxedCommands:false`) + deny rules on Read/Grep/Glob for `.env`, `.env.*`,
  `~/.gamer-bot/**`, `~/.ssh/**`, `~/.claude/.credentials.json`, `~/.claude.json`,
  `/proc/*/environ`, and `Edit(~/**)` which also makes Bash read-only outside the temp dir.
- `scrubSecrets` removes the bot's `.env` secrets (`*TOKEN*`, `*KEY*`, `SUPABASE*`...) from the
  child env, keeping `CLAUDE_CODE_OAUTH_TOKEN` (claude hides it from Bash itself) and
  `DISCORD_BRIDGE_*`. Applied to one-shot turns and `ChatStreamPool` spawns.
- Host requirements: `socat` installed and `/etc/apparmor.d/bwrap` (profile granting `userns` to
  /usr/bin/bwrap, needed because `kernel.apparmor_restrict_unprivileged_userns=1`). Without them
  the CLI prints "Sandbox disabled" and Bash runs UNSANDBOXED - check after OS upgrades.
- Verified on the host: `.env`/claude-auth/credentials unreadable from Bash and Read; repo writes
  "Read-only file system"; sudo refused (no-new-privileges); bot secrets absent from `env`; tools
  work in `$TMPDIR`; repo readable.
- Bridge `run_command`: AI_TOOLS_FULL users may run every action (rebuild and coding sessions
  stay owner-only in the executor); others only `OPEN_ACTIONS`.
- Lockdown applies to chat turns only (`jsonOutput`). Background jobs with Edit/Write (nightly
  compaction, persona refine) get `AUTOMATION_SETTINGS`: Edit/Write denied on src, scripts, rules,
  .git, pom, mcp.json, CLAUDE.md, .env, ~/.claude, ~/.gamer-bot, ~/.ssh, ~/.config, shell rc
  files, ~/.local (prompt injection via chat logs can't reach code/config). Jobs with no tool
  list now get read-only tools instead of the full set.
- `downloadImage` (get_image, send_image, avatars) follows redirects by hand and refuses
  loopback/private/link-local hosts on every hop (`privateTarget`).
- Sandboxed Bash can't reach the loopback bridge; the prompt tells the model to use the discord
  MCP tool when the helper is refused.
  owner's transcripts should be rotated.

## Died-turn retry (2026-10-28)

`runChatTurn` re-runs a live chat turn once when the claude process DIED mid-turn (killed by `re`,
crashed) and had posted nothing yet. The caller still sets the reply reference, so a message queued
behind a wedged turn gets its answer in reply format instead of a fallback gif. Turns that already
posted, and plain API errors, are never rerun. See `ClaudeCliRunner.shouldRetryDied`.

## Advisor: sonnet codes, opus advises (2026-11-01)

- `buildCommand` adds `--advisor <OPUS_MODEL>` when `wantsAdvisor`: chat turn (`jsonOutput`), base
  model `sonnet`, tools contain `Edit` (the owner's tier), and opus is not being usage-downgraded.
  Opus turns never get one (the CLI wants the advisor ranked >= main), nor do background jobs.
- Trigger: prefix `c ` on a message (`MessageListener.chooseModel`) = sonnet (effort high). The
  advisor only attaches when the speaker can edit, so a non-owner `c ` is plain sonnet.
- The review critic is the existing `BackgroundCodeReview` (opus reviewer + refuter an hour after
  the last rebuild commit); nothing new there.
- CLI 2.1.316 accepts `--advisor`. Claimed stats (blog write-ups, not Anthropic): +2.7 pts SWE-bench
  Multilingual, -11.9% cost/task for sonnet+opus advisor. Check `[CLAUDE-CALL]`/token footer to compare.

## Auto-compaction (200k) and the compaction gate

`CompactionGate` (`src/main/java/com/projects/ai/CompactionGate.java`) follows each chat turn's
stream-json. `{"type":"system","subtype":"status","status":"compacting"}` marks the session
compacting and sets the Discord status to "🗜️ compacting memory"; `status:null` or
`compact_boundary` ends it ("💭 thinking"). While a session compacts:
- `runChatTurnOnce` makes any other turn for that session wait (after the user slot, before the
  global slot) with status "🗜️ compacting memory, message queued", up to 10 min, then resumes the
  compacted session. The session id does not change across a compaction (verified on 2.1.139).
- `ChatStreamPool.interruptForFollowUp` does not interrupt; the follow-up queues on `live.lock`.

## Contributor tier: minor, scanned edits (2026-11-12)

- `ClaudeCliRunner.runChatTurnOnce` takes `TREE_LOCK` (contributor turn = write lock, owner turns =
  read lock, because the global CLI lock has several permits), then `ContributorEditGuard.baseline()`
  (no baseline = turn refused, fail closed), and calls `vetAndRevert` in the `finally` (a crashing
  scan reverts everything that differs from the baseline). New git-ignored paths count as edits too. Only the delta of this turn is scanned: at
  most 6 files / 250 changed lines, java under src/main/java and src/test/java (minus
  `FENCED_CLASSES` and their tests) and `docs/*.md`; no deletes, binaries or symlinks; added lines
  may not match `DANGEROUS` (process, network, reflection, env/secrets, home paths, encoding
  tricks) and no line added or removed may match `AUTH` (permission/gate code).
- Limits: merged code runs inside the bot JVM (the scan makes an edit minor, not sandboxed); the
  scan is heuristic (file-write, process, network, reflection and env APIs are blocked by regex), a background process started in the sandbox could write after
  the vet, no rebuild cooldown, and the home fence only covers dirs that existed at startup.
  Reminders need no code (bridge `set_reminder`).

## Answer gate (`ai/AnswerGate`, `ai/ReplyFormat`, 2026-12-25)

Rules that matter are enforced in code, not only asked for in the prompt. `gatedChatTurn` wraps every
normal chat turn (not side jobs with their own system prompt, not `[rebuild...` turns, not peer-bot
turns). It collects the turn's tool calls and holds the reply until `AnswerGate.check` passes it:

| Problem | Fires when |
|---|---|
| `NOT_LOOKED_UP` | a question was answered with a number, date, price or link that isn't in the message or the recent chat, or it asks whether something is out/real/won, and nothing was opened |
| `SNIPPETS_ONLY` | same, but there was a search and no page was opened |
| `GAVE_UP_EARLY` | "can't find" before 4 different lookups, or "doesn't exist" with no page opened |
| `NOT_RECHECKED` | the person said it's wrong and nothing was looked up |
| `NEVER_TRIED` | "I can't" with no tool call |
| `LEFT_UNDONE` | asked to do something, it did part and asked leave for the rest ("say the word") |
| `CLAIMED_NOT_DONE` | "done" with no tool call and no `%%CMD` |

A failing reply goes back to the same session with the reason, once (each retry costs plan usage). If it still fails it is
posted with a small `-# ⚠️` line, never silently. A short follow-up may rest on a page opened in the
same session in the last 15 minutes. Wordle, image requests and secrets are exempt. Log tag: `[GATE]`.

One turn can print several `result` events: a background command finishing after the answer wakes
claude again. `resultLine` takes the last one with text, so a late `%%DONE%%` can't erase the answer.

A turn that already posted, edited or ran an action is only labelled, never run again (except
`LEFT_UNDONE`). A turn that acted and said nothing gets a ✅ on the message, which the catch-up scan
counts as answered. File edits made through Bash (`sed -i`, python `.write(`, `cat >`) count as acting. The retry quotes
the question and the draft, because another person's turn may have used the session in between.

Limits: it checks that work happened, not that the answer is true. Posts made live through the
`discord` helper during the turn are formatted but not gated.

`ReplyFormat.clean` runs on every reply: no em dashes, no code block around data (real code, commands
and the WoW price ladder keep theirs), and no second "In character:" draft.
