# Schedulers and timed jobs

All file:line references are to `src/main/java/com/projects/ai/<File>.java` unless another path
is given. `MessageListener` = `src/main/java/com/projects/listeners/MessageListener.java`,
`DCE` = `src/main/java/com/projects/ai/DiscordCommandExecutor.java`, `Bot` =
`src/main/java/com/projects/Bot.java`.

Related docs: [chat-routing.md](chat-routing.md) (what `processQueuedMention` does once the
startup queue hands it a message), [claude-cli.md](claude-cli.md) (`runWaiting`, `SYSTEM_LOCK`,
the error strings the CLI wrappers return), [ready-check.md](ready-check.md) (what a replayed
ready check does), [discord-tools.md](discord-tools.md) (the `set_reminder`, `rename_channel`,
`propose_server_icons` CMD surface and its permission gates).

## 1. Purpose

These are the bot's background and timed jobs that don't belong to a game tracker:

- **Nightly compaction** (live): at 23:59 ET, Claude folds the day's conversation log into
  `logs/master_log.md`. On startup it catches up any days it missed.
- **Startup message queue** (live): after a restart, it answers the @s, replies and `r ...`
  triggers it missed while down, and replays missed ready checks.
- **Server icon picker**: stateless button proposals. **Channel rename queue**: a rate-limited
  background drain plus delayed verification.

## 2. Files

| File | Role |
|---|---|
| `src/main/java/com/projects/ai/NightlyCompactionScheduler.java` | Runs the 23:59 ET compaction through `ClaudeCliRunner.runWaiting` (sonnet, file tools). On startup it catches up missed days, posts status to #tasks, and keeps `logs/last_compacted.txt` updated. |
| `src/main/java/com/projects/ai/ReminderScheduler.java` | One-off reminders. On startup it reloads pending rows, applies a 2 h grace window, and delivers by DM (`dm:<userId>` marker) or in-channel. |
| `src/main/java/com/projects/ai/EventAutoStarter.java` | Every 30 s (first at +15 s) flips any guild scheduled event that is still SCHEDULED, past its start, not past its end and under 6 h late to ACTIVE, and flips any ACTIVE event past its end time to COMPLETED (no end time = left running). Covers hand-made events and restarts, and is the only start path (`create_event` no longer sets its own timer). One try per event id: a refused start logs one WARN and is not retried. Needs `CacheFlag.SCHEDULED_EVENTS` (enabled in `Bot`). Tests: `EventAutoStarterTest`. |
| `src/main/java/com/projects/ai/ReminderStore.java` | Supabase REST client for the `reminders` table: `save`, `loadPending`, `markFired`. |
| `src/main/java/com/projects/ai/GameOfTheDayProvider.java` | Static list of 476 daily web games. `getRandom()`. |
| `src/main/java/com/projects/ai/StartupMessageQueue.java` | Writes a 60 s heartbeat to `data/last_alive.txt`. On startup it scans for missed triggers, replays ready checks and answers up to 4 chat triggers. |
| `src/main/java/com/projects/ai/ServerIconPicker.java` | `propose_server_icons` CMD posts candidate embeds plus `srvicon:` buttons. A click sets the guild icon. |
| `src/main/java/com/projects/ai/ChannelRenameQueue.java` | Singleton rename queue with dedupe per channel, a 5 min per-channel rate limit, a 30 s drain and delayed verification reports. |
| `src/main/java/com/projects/Bot.java` | Wires the jobs at startup (`:87`, `:94-104`) and registers `/rg` (`:204`). |
| `data/last_alive.txt` | ISO-8601 instant of the last heartbeat, read once on startup to bound the catch-up scan. |
| `logs/last_compacted.txt` | Java-owned date of the last successful compaction. It is authoritative. |
| `logs/daily_debug.log` | Append-only debug trace shared by the daily-message and compaction jobs. |
| Supabase table `reminders` | One-off reminder rows: `id, user_id, channel_id, message, trigger_time, fired` (`ReminderStore.java:18-30`). |
| `src/test/java/com/projects/ai/ReminderSchedulerTest.java` | Grace window and DM marker helpers. |
| `src/test/java/com/projects/ai/StartupMessageQueueTest.java` | `wouldTrigger`, `capNewest`, `scanFrom` and `missedReadyCheck` arithmetic. |

Callers outside the scope files: `MessageListener:338-344` (`!daily-test`), `MessageListener:347-350`
and `:533-655` (`!rename-channels`), `DCE:120-126` (`rename_channel`/`rename_voice_channel`),
`DCE:187` (`propose_server_icons`), `DCE:205` and `:1835-1857` (`set_reminder`), `DCE:1948-1960`
(ready-check reminder), `listeners/ButtonListener.java:122-123` (`srvicon:` buttons),
`listeners/CommandListener.java:53`, `:193-197` (`/rg`), and `BotSlashExecutor.java:46`,
`:57-60` (`run_slash rg`).

## 3. Entry points

| Trigger | Where |
|---|---|
| Startup: `ChannelRenameQueue.getInstance().init(jda)` | `Bot:87` |
| Startup: `NightlyCompactionScheduler.start(jda)` | `Bot:94` |
| Startup: `ReminderScheduler.start(jda)` | `Bot:101` |
| Startup: `StartupMessageQueue.processOnStartup(jda)` | `Bot:104` |
| Schedule: compaction daily at 23:59 America/New_York | `NightlyCompactionScheduler.java:79-84`, `:181-188` |
| Schedule: compaction catch-up 20 s after start | `NightlyCompactionScheduler.java:87`, `:91-133` |
| Schedule: daily message at 11:00 ET, plus a startup fire 15 s after start (only if `start` runs) | `DailyMessageScheduler.java:216-253` |
| Schedule: one-off reminder at `trigger_time` | `ReminderScheduler.java:66-86` |
| Schedule: heartbeat every 60 s (first write at +60 s) | `StartupMessageQueue.java:228-237` |
| Schedule: startup scan 3 s after start | `StartupMessageQueue.java:61-74` |
| Schedule: rename drain every 30 s (first at +30 s) | `ChannelRenameQueue.java:41-45` |
| Schedule: rename verification `5*N + 5` min after `!rename-channels` | `MessageListener:642-643` → `ChannelRenameQueue.java:75-130` |
| Text: `!daily-test` (author id `100000000000000001` only) → `triggerNow` | `MessageListener:338-344` |
| AI CMD: `set_reminder` | `DCE:205` → `:1835-1857` |
| AI CMD: `set_ready_check` with `role_id`/saved role **and** `time` → role-ping reminder | `DCE:1948-1960` |
| AI CMD: `rename_channel` / `rename_voice_channel` → `enqueue` | `DCE:120-126` |
| AI CMD: `propose_server_icons` | `DCE:187` |
| Button: `srvicon:<n>` / `srvicon:cancel` | `ButtonListener.java:122-123` → `ServerIconPicker.java:74-110` |
| Slash `/rg`, and `run_slash` `rg` → `GameOfTheDayProvider.getRandom()` | `CommandListener.java:53`, `:193-197`; `BotSlashExecutor.java:46`, `:57-60` |

## 4. Paths

### 4.1 Nightly compaction: `start` (`NightlyCompactionScheduler.java:70-88`)

1. It stores the `jda` static (`:71`) and computes `secondsUntilNextRun()` (`:181-188`), which is
   the time until today 23:59:00 ET, or tomorrow's if 23:59 has already passed.
2. It writes `Scheduler started - next run in Xh Ym` to the debug log and posts
   `:clock1130: Nightly compaction scheduled - next run in ...` to #tasks (`STATUS_CHANNEL_ID
   1424909087539200010`, `:49`). It posts this **on every startup** (`:76-77`).
3. `scheduleAtFixedRate(() -> Thread.startVirtualThread(runCompactionForToday), delay, 86400 s)`
   (`:79-84`). Each run is handed to its own virtual thread, so the single scheduler thread
   never blocks.
4. `Thread.startVirtualThread(catchUpMissedDays)` (`:87`).

### 4.2 Compaction catch-up (`:91-133`)

1. It sleeps 20 s (`:93`). If interrupted, it returns.
2. `readLastCompactedDate()` (`:135-167`):
   - Primary source: `PROJECT_DIR/logs/last_compacted.txt`, parsed as `LocalDate` (`:137-147`).
     A parse failure logs a warning and falls through.
   - Fallback: the **last** `Last compacted: yyyy-MM-dd` match in `logs/master_log.md`
     (`:149-166`). A missing file gives null, and an IOException gives null.
3. Null → posts `:warning: Catch-up skipped...` and returns (`:102-106`).
4. If `lastCompacted < yesterday`, it walks `lastCompacted+1 .. yesterday` and collects each date
   whose `logs/conversations/<date>.md` exists (`:109-119`). Dates without a log are skipped
   silently.
5. Nothing missed → info log, debug log, and a `:white_check_mark: Catch-up check complete` post
   to #tasks (`:121-124`). This is also posted on every startup.
6. Otherwise it posts the list and runs `runCompactionFor(date)` **sequentially** for each date
   on this virtual thread (`:125-131`).

Today is never caught up. A missed "today" is left to the 23:59 run.

### 4.3 Compaction run: `runCompactionFor(date)` (`:194-247`)

1. Posts `:brain: Compaction started for <date>...` (`:197`).
2. If `logs/conversations/<date>.md` is missing, it posts a warning and returns without touching
   the tracker (`:200-206`).
3. Prompt (`:208-224`): the model is told to read the conversation log and `logs/master_log.md`,
   extract facts actually said by users, correct inaccuracies, append a section for the date,
   and set `*Last compacted: <date>*`. The prompt passes file **paths** and the model reads them
   with tools. No file content goes into argv (see the E2BIG history in claude-cli.md).
4. `ClaudeCallLog.markProgrammatic("nightly-compaction-scheduler")`, then
   `ClaudeCliRunner.runWaiting(prompt, "sonnet", "Read,Write,Edit,Glob,Grep", null, 300,
   COMPACTION_SYSTEM_PROMPT)` (`:228-229`, `TOOLS` `:44`, system prompt `:55-58`). It waits up to
   300 s for `SYSTEM_LOCK`, and the CLI itself has a 1200 s timeout (claude-cli.md §4.3).
5. Result classification (`:230-241`):
   - `null` → `:x: ... timed out waiting for Claude lock`. The tracker is not written.
   - Starts with `Request timed out` or `Failed to run Claude` → `:x:` with the first 200 chars.
     The tracker is not written.
   - **Anything else** → success: `writeLastCompactedDate(date)` (`:170-179`, overwrites the file
     with this date) and `:white_check_mark: Compaction complete`.
6. An exception posts `:x: Compaction exception` (`:242-246`).
7. `sendStatus` (`:249-259`) does nothing when `jda` is null or the channel is missing. Send
   failures are logged at warn.

### 4.4 Daily message (disabled)

- `start` (`DailyMessageScheduler.java:216-253`), when enabled: if no flag exists for today and
  the ET hour is ≥11, it fires once 15 s after start (`:226-242`). It also schedules
  `scheduleAtFixedRate` at the next 11:00 ET with a 24 h period (`:244-252`, `:271-278`). The
  class javadoc says "10 AM" (`:23`), but the code uses 11.
- `triggerNow` (`:256-269`) runs `runDailyMessage` on a virtual thread. `MessageListener:339-344`
  gates it to author `100000000000000001` and replies `daily message triggered ✅` immediately,
  whatever the outcome.
- `debugLog` (`:283-293`) appends to the relative path `logs/daily_debug.log` and mirrors to
  `logger.info("DAILY-DEBUG: ...")`. The flag files use relative `logs/` too (`:295-305`).

### 4.5 One-off reminders: creation

**`set_reminder` CMD** (`DCE:1835-1857`):
1. Requires `user_id`, `message` and `trigger_time`. If any is missing it returns `[set_reminder:
   missing required fields...]`.
2. The target is **always** `ReminderScheduler.dmTarget(userId)` = `"dm:<userId>"`
   (`DCE:1846-1849`, `ReminderScheduler.java:132-137`). Any `channel_id`/`dm` in the command is
   ignored (prompt drift is noted in discord-tools.md).
3. `OffsetDateTime.parse(trigger_time)`. A parse error → `[set_reminder failed: ...]`.
4. `ReminderScheduler.schedule(...)` (`ReminderScheduler.java:56-64`):
   `ReminderStore.save` → id. If `id < 0` it returns `"rahtid - failed to save reminder to
   database"`. Otherwise it calls `scheduleReminder` and returns `"reminder saved (id=N)"`.

**Ready-check role reminder** (`DCE:1948-1960`): after a ready check is posted, if a `roleId` was
resolved and `time` is non-blank, `schedule(requester, targetChannelId, "⏰ ready check time!
<@&role> <message>", resolveReadyCheckTime(...))`. That is a **real channel id**, so it is
delivered in-channel. A time parse failure returns `[ready check posted, but couldn't parse the
time...]`. The `schedule` return value (including the save-failure string) is discarded.

**`ReminderStore.save`** (`ReminderStore.java:45-75`): `POST {SUPABASE_URL}/rest/v1/reminders`
with `Prefer: return=representation`. It returns `arr[0].id`. A non-2xx response or empty body
logs `save reminder got status N` → -1. An exception → -1.

### 4.6 One-off reminders: scheduling and firing

`scheduleReminder` (`ReminderScheduler.java:66-86`) computes `delaySeconds = trigger - now (UTC)`.
- `delay >= 0`: `scheduler.schedule(fire, delay)` (`:84`). This lives in memory only.
- `delay < 0` and overdue by ≤ 7200 s (`GRACE_WINDOW_SECONDS`, `:28`; `isWithinGraceWindow`
  `:89-91`): it logs a warning and fires immediately (`:72-75`).
- `delay < 0` and overdue by more than that: it logs a warning and calls `markFired(id)`
  **without sending** (`:76-80`). This applies at creation time too. A `set_reminder` with a
  trigger more than 2 h in the past still returns `reminder saved (id=N)` and never fires.

`fireReminder` (`:93-124`):
1. `jda == null` → error log and return. **The reminder is not marked fired**, so it comes back
   on the next restart.
2. DM marker (`isDmTarget` `:140-143`: prefix `dm:` and a non-empty remainder):
   `retrieveUserById` → `openPrivateChannel` → `sendMessage(message).queue()`. Each async
   failure is logged at warn (`:99-110`). The sendMessage failure has no handler.
3. Otherwise `getTextChannelById`. If it exists, `sendMessage(message).queue()`. If it doesn't,
   it logs a warning (`:111-119`).
4. `ReminderStore.markFired(id)` runs **synchronously right after dispatch** (`:120`). Because
   that happens before the async send completes, a failed or missing delivery still counts as
   fired.
5. Any exception is logged, and markFired is skipped (`:121-123`).

`markFired` (`ReminderStore.java:111-127`) sends `PATCH ...?id=eq.<id>` `{"fired":true}`. Only
`logger.debug` records the status. A non-2xx response is not treated as an error.

### 4.7 One-off reminders: startup reload

### 4.8 Startup message queue (`StartupMessageQueue.java`)

1. `processOnStartup` (`:61-74`): `startHeartbeat()` creates a new single-thread daemon executor
   that writes `Instant.now()` to `PROJECT_DIR/data/last_alive.txt` every 60 s, **first write at
   +60 s** (`:228-246`). A write failure logs at debug. A virtual thread sleeps 3 s, then calls
   `scan(jda)`, and any exception is logged as `[QUEUE] Startup processing failed`.
2. `scanFrom()` (`:193-205`) returns the later of the last heartbeat and `now - 30 min`
   (`MAX_MISSED_WINDOW_MINUTES`, `:48`). A missing or unparsable heartbeat gives the 30 min
   floor (`:217-226`). The scan runs before the first new heartbeat is written, so it reads the
   previous process's last heartbeat.
3. For every `jda.getTextChannels()` channel where `canTalk()` holds and `hadActivityAfter`
   (`:207-215`, which decodes the latest message id's snowflake timestamp with no API call):
   `missedIn` (`:127-170`) runs. Per-channel exceptions are logged at warn and skipped
   (`:84-88`).
4. `missedIn`: `retrievePast(50).complete()` (`HISTORY_LIMIT`, `:45`). This is newest-first.
   - `botLast` is the timestamp of R's most recent message in those 50 (`:138-144`).
   - It walks newest→oldest and stops at the first message older than `after` (`:147-149`). Bot
     authors are skipped (`:150-152`).
   - A message that is a missed ready check (`MessageListener.missedReadyCheck`, `:986`) is added
     **even if R has spoken since** (`:153-158`).
   - Otherwise it is skipped if it is not after `botLast` (`:159-161`), then tested with
     `wouldTrigger(content, mentionsBot, repliesToBot)` (`:177-183`): an @mention, a reply to an
     R message, or `MessageListener.isChatTrigger` (`:966`, which covers `r ...`/`rh`/`ro`/`rs`
     but not bare `r` / `r in X` / `r at X`).
5. Back in `scan` (`:91-123`): if nothing was found, it logs `[QUEUE] No missed messages since
   <after>`. Otherwise it sorts oldest-first and splits the list:
   - Ready checks: `missedReadyCheck` is re-run with the current `now`. A non-null result is
     replayed **synchronously, uncapped, in order** via `MessageListener.replayReadyCheck`
     (`:1007`). Each replay is wrapped in try/catch. "r in 30" sent 12 min ago becomes "in 18".
     An expired relative check or any "r at X" is dropped. Details are in ready-check.md.
   - Chat: `capNewest(chat, 4)` (`:186-191`, `MAX_QUEUED` `:51`) keeps the 4 newest. Each goes
     to `MessageListener.processQueuedMention(jda, channel, msg)` (`:1688`, chat-routing.md),
     with a 4 s `Thread.sleep` between them (`:119-123`). `processQueuedMention` spawns its own
     virtual thread, so the 4 s only staggers starts.

### 4.9 Game of the Day (`GameOfTheDayProvider.java`)

`getRandom()` (`:530-532`) is a uniform pick from `GAMES` (476 `Game(name, url)` records,
`:17-525`) using a shared `java.util.Random`. It keeps no history and no per-day stability, so it
is "random game", not "game of the day". Callers: the daily-message footer (disabled),
`/rg` (`CommandListener.java:193-197`), and `run_slash rg` (`BotSlashExecutor.java:57-60`). Both
callers post `🎮 **Random Game:** [name](url)` with embeds suppressed. `getGameCount()`
(`:535-537`) has no callers in `src/`.

### 4.10 Server icon picker (`ServerIconPicker.java`)

**Propose** (`:34-71`), from the `propose_server_icons` CMD (`DCE:187`; no permission gate when
posting):
1. The current channel must resolve as a TextChannel. If not → `[channel unavailable]`.
2. `urls` must be a JSON array of 2-4 entries. Otherwise it returns a bracketed error
   (`:37-43`).
3. `title` defaults to `pick the new server icon`. It builds one embed per url (`option N`,
   image = url, colour #5865F2), buttons `srvicon:0..n-1` labelled `1..n`, and a secondary
   `srvicon:cancel` "none of these" (`:48-58`).
4. `sendMessage(**title**).setEmbeds(...).setActionRow(...).complete()`. On failure it returns
   `[failed to post icon candidates: ...]`. On success it returns a note telling the model not
   to set an icon itself (`:69-70`).

**Click** (`:74-110`, from `ButtonListener.java:122-123`):
1. `cancel` → edits the message to `server icon change cancelled` and strips the embeds and
   buttons. **There is no guild or permission check** (`:76-79`).
2. Otherwise it needs a guild and member (else an ephemeral "only works in a server") and
   `MANAGE_SERVER` (else an ephemeral "you need Manage Server") (`:81-90`).
3. Parses the index. A non-number → `deferEdit()` and silent return (`:92-98`). Out of range, or
   an embed with no image → ephemeral "couldn't find that option's image anymore" (`:99-103`).
4. Prefers the embed image's **proxy URL** (Discord's cached copy) over the original
   (`:104-106`). Calls `deferEdit()`, then `applyPick` on a virtual thread (`:108-109`).
5. `applyPick` (`:112-140`): `DCE.downloadImage(url)`. A failure sends a follow-up `download
   failed (...) - icon unchanged`, and the buttons stay so someone can retry. Otherwise
   `guild.getManager().setIcon(...).complete()`, then it edits the original message to
   `✅ <name> picked option N - server icon updated` with only the chosen embed and no buttons.
   An exception sends a follow-up `failed to set icon: ...`. The temp file is always deleted.

It is stateless: the URL is read back from the clicked message, so proposals survive restarts
(`:22-24`).

### 4.11 Channel rename queue (`ChannelRenameQueue.java`)

1. **Enqueue** (`:53-58`, synchronized), from `DCE:120-126` (`rename_channel` /
   `rename_voice_channel`; `channel_id` defaults to the source channel, and a missing `name` is a
   silent no-op): `sanitize(name)` then `pendingRenames.put` (a later enqueue replaces an
   earlier one for the same channel) **and** `batchExpected.put`.
2. **`sanitize`** (`:181-198`): lowercase (ROOT), whitespace becomes `-`, and only `a-z0-9-` and
   every char > 127 (emoji and other unicode, kept char by char so surrogate pairs survive) are
   kept. Repeated `-` collapse, leading and trailing `-` are trimmed, an empty result becomes
   `channel`, and the result is cut to 100 chars. This also applies to **voice** channels.
3. **Drain** (`:132-174`, every 30 s): it snapshots `pendingRenames` under the lock. For each
   entry:
   - It is skipped if this channel was renamed less than 5 min ago (`RATE_LIMIT_MS`, `:22`,
     `:145-150`). `lastRenameTime` is in memory only and resets on restart.
   - It looks up a text channel, then a voice channel. If neither exists, the entry is removed
     with a warning (`:153-163`).
   - `channel.getManager().setName(newName).complete()` blocks the drain thread, including
     through JDA's own 429 waits. On success it records the time and removes the entry
     (`:164-169`).
   - An exception is logged at error and **the entry stays queued**, so it is retried every 30 s
     (`:170-172`).
5. **Verification** (`:75-130`): it snapshots and clears `batchExpected`. If the snapshot is
   empty it logs and returns. Otherwise, after the delay, it compares each channel's current name
   to the expected one. Results: `✅ rename check: all N channels renamed irie 🥁`, or
   `⚠️ rename check: X/N done. issues:` followed by one line per failure, truncated to 1900
   chars. A missing report channel produces only a warning.

## 5. State & persistence

| State | Where | Thread-safety | Restart behaviour |
|---|---|---|---|
| Compaction `jda` static | `NightlyCompactionScheduler.java:66` | Written once in `start` | Re-set |
| `logs/last_compacted.txt` | Plain `yyyy-MM-dd`, overwritten by `writeLastCompactedDate` | One writer at a time in practice (catch-up thread and nightly thread can overlap, §10) | Drives catch-up |
| `logs/master_log.md` | Edited by Claude, not Java. Java only reads the `Last compacted` line as a fallback | n/a | n/a |
| `logs/daily_debug.log` | Append, used by daily and compaction | Separate `FileWriter` per line | Grows forever |
| `logs/daily_sent_<date>.flag` | Created on successful daily send | `Files.createFile`, errors ignored | Prevents a second daily send that day |
| Supabase `reminders` | `id BIGSERIAL, user_id, channel_id ("dm:<uid>" or a channel snowflake), message, trigger_time TIMESTAMPTZ, fired BOOLEAN` | HTTP | `loadPending` replays `fired=false` rows |
| One-off pending timers | `ReminderScheduler` 2-thread `ScheduledThreadPool` (`:30-35`) | Executor | Lost on restart and rebuilt from the DB |
| `data/last_alive.txt` | One ISO instant | Single writer thread | Read once at startup |
| `ChannelRenameQueue` maps | `pendingRenames` (a `LinkedHashMap` guarded by `synchronized(this)`), `lastRenameTime` and `batchExpected` (`ConcurrentHashMap`) | See left | **All lost on restart.** Pending renames and a scheduled verification vanish |
| Server icon proposals | None. The URL lives in the Discord message embeds | n/a | Survives restarts |
| `GameOfTheDayProvider.RNG` | Static `Random` | Thread-safe | n/a |

Paths: compaction and the heartbeat use `AppPaths.PROJECT_DIR` (env `PROJECT_DIR`, else
`user.dir`). The daily message (`logs/...`) uses a **relative**
path and depends on the CWD. `gamer-bot.service` sets `WorkingDirectory=/home/bot/Gamer-Bot`, so
it resolves to the same place today.

## 6. Timing & concurrency

| Job | Executor / thread | Schedule | Overlap / dedupe |
|---|---|---|---|
| Compaction | `nightly-compaction` single daemon thread, which spawns a virtual thread per run | First run at the next 23:59 ET, then a fixed 24 h period | `runWaiting` holds `SYSTEM_LOCK` (`Semaphore(1)`, shared with every `runWaiting` caller), so runs serialise. Nothing else dedupes |
| Compaction catch-up | Virtual thread | +20 s after start | Sequential over missed dates. Can interleave with the nightly run |
| Daily message (off) | `daily-message` single daemon thread | Next 11:00 ET, then 24 h; startup fire at +15 s | The day flag, checked at run start and written only on send success |
| One-off reminders | `reminder-scheduler` pool of 2 | `trigger_time` (+0 if within grace) | None in memory. The `fired` column is the only guard |
| Heartbeat | `startup-queue-heartbeat` single daemon thread | Every 60 s from +60 s | n/a |
| Startup scan | Virtual thread | +3 s | Bounded by the heartbeat, the 30 min floor, `botLast`, and the cap of 4 |
| Rename drain | Single-thread scheduler whose thread factory makes a **virtual** thread | Every 30 s from +30 s | Dedupe per channel in `pendingRenames` and the 5 min per-channel limit |
| Rename verification | Same scheduler | One-shot, `5N+5` min | Snapshot/clear of `batchExpected` |

Fixed 24 h periods drift by an hour across a DST change, because the delay is computed once per
`start`. The host reboots daily at 03:00 (`systemctl reboot -i`) and every rebuild restarts the
bot, which recomputes the delay, so in practice the drift doesn't persist.

## 7. External dependencies

- **Claude CLI**: through `ClaudeCliRunner.runWaiting` (compaction, daily message). It also runs
  through the chat path for queued mentions and `!rename-channels` (`ClaudeCliRunner.run`). See
  claude-cli.md.
- **Supabase REST**: `SUPABASE_URL` and `SUPABASE_KEY` env vars (`ReminderStore.java:35-36`),
  read once at class load. `Bot.validateSupabaseConfig` throws if they are unset.
- **Rate limits**: Discord allows 2 channel renames per 10 min (the queue uses 5 min
  per channel). JDA `.complete()`/`.queue()` handle 429s internally.
- **Image download**: `DCE.downloadImage` for icon picks.

## 8. Invariants & gotchas

- **The random-word body is exactly one bare lowercase word** with no emoji or punctuation (pool
  javadoc `:69-73`, test `:140-147`).
- **Named zones over fixed offsets.** Fixed offsets drift with DST (`:41-42`). The fallback
  `-06:00` is a fixed offset.
- **The scan never reaches back more than 30 min**, however long the outage
  (`StartupMessageQueue.java:38-40`, `:47-48`).
- **Reminders are always DMs** for `set_reminder` ("per user request", with no quote, at
  `DCE:1846-1848`). Ready-check role reminders must stay in-channel. The test at
  `ReminderSchedulerTest.java:49` pins that a numeric id is not a DM target. The `dm:` marker is
  persisted rather than derived, so DMs survive a restart replay (`ReminderScheduler.java:126-131`).
- **The grace window is 2 h.** A reminder due during a rebuild gap still fires, but "one that's
  been sitting for days should not suddenly land out of nowhere" (`ReminderScheduler.java:22-28`).
- **The compaction tracker is Java-owned.** "written after each successful compaction, never
  depends on Claude" (`NightlyCompactionScheduler.java:45`). The master_log line is legacy
  fallback only.
- **The compaction prompt passes paths, not file contents.** Don't inline master_log or the day
  log into the prompt (the E2BIG incident).
- **Icon picks prefer the proxy URL**, because "the original host may 403 or be gone by now"
  (`ServerIconPicker.java:104`). The model is told not to set an icon itself after proposing
  (`:69-70`).
- **Rename sanitizer**: Java regex ranges are unreliable for surrogate pairs, so it iterates
  chars manually (`ChannelRenameQueue.java:176-180`).

## 9. Tests

- `ReminderSchedulerTest`: grace-window boundaries (0, positive, -1, -7200, -7201) and the
  `dmTarget`/`isDmTarget`/`dmUserId` round trip, including `null` and `"dm:"`.
- `StartupMessageQueueTest`: `wouldTrigger` (mention, reply, `r`/`rh`/`ro`, and the negatives for
  bare `r`, `r in 10`, `r at 9`, null), `capNewest`, `scanFrom` (short gap, 2-day gap, null
  heartbeat), and `missedReadyCheck` (`R in 30` + 12 min → `in 18`, expired or clock-time
  checks dropped, bare `r`).

