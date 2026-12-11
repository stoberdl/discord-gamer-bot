# Apex Legends sessions

Paths are relative to
`src/main/java/com/projects/` unless they start with `scripts/`, `data/`, `logs/` or `src/`.

Neighbours: presence routing and debounce live in [minigames-presence.md](minigames-presence.md);
the AI bridge (`DiscordBridge`, `scripts/discord`, `scripts/discord-mcp.js`) is in
[discord-tools.md](discord-tools.md); the system prompt text is in [claude-cli.md](claude-cli.md);
the button dispatcher is shared with [ready-check.md](ready-check.md); Rivals and League trackers
(similar shape) are in [rivals.md](rivals.md) and [league.md](league.md).

## 1. Purpose

- **Apex**: when a crew member's Discord presence shows Apex Legends, the bot opens a "session"
  message in the configured channel, re-reads every roster player's ranked RP from the Apex
  Legends Status (ALS) API every minute, edits that one message in place, and turns it into a
  recap when everyone has been off Apex for 5 minutes. It also logs each roster player's rank
  once a day, and offers `/apextrack`, `/apexsession`, `/apexrank`.

## 2. Files

### Apex
| File | Role |
|---|---|
| `apex/AlsApiClient.java` | OkHttp client for `https://api.mozambiquehe.re/bridge`; `RankSnapshot` record; global 600 ms call gate; 429 retry |
| `apex/ApexSessionManager.java` | Session lifecycle (presence start/stop, grace, startup resume), 1-minute update loop, message text, daily rank log, all `logs/apex_*` persistence except roster/config |
| `apex/ApexConfig.java` | Output channel id, `logs/apex_config.json`, seeded from `APEX_TRACKER_CHANNEL_ID` |
| `apex/ApexRankEmoji.java` | Hardcoded rank to custom-emoji map (guild emojis) |
| `apex/ApexLegendEmoji.java` | Legend to app-emoji lookup from `data/apex_legend_emojis.json` |
| `listeners/ApexCommandListener.java` | `/apextrack add/remove/list/channel`, `/apexsession start/stop/status`, `/apexrank` |
| `scripts/gen_apex_legend_emojis.py` | One-off generator: ALS legend list, portraits cropped to 128 px, uploaded as Discord **application** emojis `apex_<slug>`, writes the JSON map |
| `data/apex_legend_emojis.json` | `{"name:<lowercased legend>": "<:apex_<slug>:<id>>", ...}` (28 entries at time of writing). Read-only at runtime |
| `src/test/java/com/projects/apex/ApexLegendEmojiTest.java` | Lookup normalisation + shipped-file schema check |

### Wiring outside the scope (read, not owned)
| File:line | What it does for this feature |
|---|---|
| `Bot.java:74` | Registers `ApexCommandListener` |
| `Bot.java:213-234` | Slash command definitions for `apextrack`, `apexsession`, `apexrank` |
| `listeners/GamePresenceListener.java:62-66,117-119` | Apex row in `GAMES` (`seedOnStartup=false`) and shared `indicatesApex` matcher |
| `listeners/PresenceDebounce.java:28,50-69` | Starts delivered synchronously, stops held 90 s |
| `botconfig/AiConfig.java:85-87` | `isFullToolsUser`, the base of the Apex trigger set |

`DiscordCommandExecutor` / `BotSlashExecutor` have **no** Apex actions; the AI cannot
run the `/apex*` commands.

## 3. Entry points

| Trigger | Where |
|---|---|
| Bot startup: Apex scheduler + startup scan (15 s later) + daily rank log (1 min later, then every 24 h) | `Bot.java:105` -> `ApexSessionManager.start` `apex/ApexSessionManager.java:128-139` |
| Presence start of Apex by a trigger member | `GamePresenceListener.java:155-179` -> `ApexSessionManager.onMemberApexStart` `:178-191` |
| Presence stop of Apex (after 90 s debounce) | `GamePresenceListener.java:160-178` -> `onMemberApexStop` `:193-202` |
| `/apextrack add\|remove\|list\|channel` | `listeners/ApexCommandListener.java:61-74` |
| `/apexsession start\|stop\|status` | `ApexCommandListener.java:43-59` |
| `/apexrank` | `ApexCommandListener.java:151-201` |
| Manual script | `python3 scripts/gen_apex_legend_emojis.py` (needs `.env` sourced) |

---

## 4. Paths

### A. Apex

#### A1. Startup (`ApexSessionManager.start`, :128-139)
1. Stores `jda`. If `APEX_API_KEY` is blank (`AlsApiClient.isConfigured`, `AlsApiClient.java:59-61`),
   logs a warn and returns: **no startup scan, no daily log**. `jda` is still set, so
   `/apexsession start` can still begin a session, but every ALS fetch then logs
   `APEX_API_KEY not set` and returns empty (`AlsApiClient.java:104-107`).
2. Logs the roster size and channel (this first `ApexRoster.all()` / `ApexConfig.getChannelId()`
   triggers their lazy loads).
3. Schedules `startupScan` after `STARTUP_SCAN_DELAY_SEC = 15` (:67, :136), to let member chunking
   finish.
4. Schedules `logDailyRanks` at fixed rate: first run 1 minute after boot, then every 24 h
   (:137-138). Because the host reboots daily at 3 am, in practice it runs at about 03:02 every day
   (`logs/apex_sessions.log` shows `RANK LOG` lines at 03:02-03:03).

#### A2. Startup scan (`startupScan`, :142-174, synchronized)
1. For every guild member in the cache, `isApexTrigger(m)` (:513-524): trigger member AND any
   activity where `GamePresenceListener.indicatesApex(a)` (substring `apex legends` in the
   activity name, state, or rich-presence details, so Medal's capture of Apex also counts,
   `GamePresenceListener.java:117-146`). Matches go into `playersOnApex`.
2. `loadActive()` (:606-615) reads `logs/apex_active_session.json` (parse errors are logged and
   treated as "none").
3. Branches:
   - Stored session and **nobody** on Apex: sets `active = stored`, then `endSession()` (A6). The
     recap duration includes the downtime because `endMs` is "now".
   - Stored session and someone on Apex: resume. Sets `active = stored` and schedules a new
     1-minute `sessionUpdate` task (:162-163). It does **not** send a new message; the next
     update edits `stored.updateMessageId`.
   - No stored session and someone on Apex: `beginSession("startup")` (A4).
   - Otherwise idle.
4. Any `RuntimeException` is logged (:171-173).

GamePresenceListener deliberately does **not** seed Apex at boot (`seedOnStartup=false`,
`GamePresenceListener.java:60-66`). The scan above replaces it; seeding as well would start the
session twice (pinned by `GamePresenceListenerTest`, see Tests).

#### A3. Presence start / stop
- Delivery is synchronous on the JDA event thread: `PresenceDebounce.start` runs the handler
  inline (`PresenceDebounce.java:50-56`), so `beginSession`'s blocking ALS sweep runs on the
  gateway event thread while holding the class lock.
- `onMemberApexStop` (:193-202): runs on the debounce scheduler 90 s after Discord reports the
  stop, and only if no start for the same member arrived meanwhile (`PresenceDebounce.java:59-69`).
  It removes the member. If they were not in the set, it returns silently. It logs the line. If
  a session is active and the set is now empty, it sets `allOffSince = now` and schedules
  `graceCheck` in `GRACE + 5 s = 305 s` (:200).
- `graceCheck` (:204-211): returns if there is no session, someone is on Apex, or `allOffSince`
  is null. Otherwise it ends the session if at least 5 minutes have passed since `allOffSince`.
  Several checks can be pending; earlier ones see too little elapsed time and no-op, and the
  latest one ends the session.
- Effective end latency is about 90 s (debounce) + 305 s, so roughly 6.5 minutes after the last
  member closes Apex.

#### A4. Begin session (`beginSession`, :215-249; always called with the class lock held)
1. New `Session{startMs=now, triggeredBy}`.
2. For each `ApexRoster.all()` entry: build a `TrackedPlayer` (platform defaults to `PC`) and call
   `snapshot(tp)` (:526-532), which uses `fetchByUid` if a uid is set, else `fetchByName`. On
   success it sets `startRp/startRank/startKnown/currentLegend` and overwrites `eaName` with ALS's
   current name, so in-game renames show. The `end*` fields are seeded from `start*` so the first
   message has data (:236-239). `batchPause(fetches++)` (:563-569) sleeps 600 ms, or 5 s after
   every 4th call.
3. `active = s`, `saveActive(s)`, log `SESSION START - trigger=..., players=N`.
4. `sendText(buildText(s, false), s)` (:361-370): if there is no output channel (A10) nothing is
   sent. Otherwise the message is queued, and on success `updateMessageId` is set and the session
   is re-saved. **No failure callback.**
5. Schedules `sessionUpdate` every `UPDATE_MINUTES = 1` (:59, :247-248).

#### A5. Update tick (`sessionUpdate`, :252-259, synchronized)
`refreshCurrent(active)` (:281-295) re-fetches every player into the `end*` fields. A failed
fetch keeps the previous `end*` values, so data goes stale rather than vanishing. It sleeps
`batchPause(i)` between players (not after the last). Then
`editText(buildText(active, false, true))` and log `SESSION UPDATE`.

`editText` (:373-391):
- No channel: no-op.
- `updateMessageId == null` (the first send failed or has not completed): `sendText` again, so a
  permanently failing send retries every minute.
- Edit failure (message deleted, etc.): warn and send a new message, adopting its id and
  re-saving.

#### A6. End session (`endSession`, :261-278; called from `graceCheck`, `forceStop`, startup scan)
`endMs = now`; final `refreshCurrent`; edit into the recap (`buildText(s, true, true)`); log
`SESSION END`; cancel `updateTask`; `appendHistory(s)` (:625-642) reads the whole
`logs/apex_sessions.json` array, appends, and rewrites it. Any parse error is swallowed with a
warn, and the session is then **not** recorded. Then `clearActive()` deletes the active file and
resets `active` and `allOffSince`.

#### A7. Message text (`buildText`, :303-358)
Plain text, **not** an embed, despite the class javadoc.
- Header: `🎮 **APEX SESSION - LIVE**` / `🏁 **APEX SESSION - COMPLETE**` + duration (`Xh Ym` or
  `Ym`), plus `started by **<triggeredBy>**` while live.
- No players: a hint to `/apextrack add`.
- `filterZeroDelta` (true for every update and the recap, false only for the very first send):
  hides players whose start and end are both known with 0 RP change. If all are hidden:
  `_No RP changes - all tracked players unchanged._`
- Per player: `**displayName**`, where `displayName` (:534-544) is `"<Discord effective name>
  (<eaName>)"` if `discordUserId` resolves in any guild, else `eaName`. Lines are
  `> Start · <rank emoji><rank> · <rp> RP` or `_unavailable_`;
  `> Now/End · ... **(+N RP)**` with the signed delta only if both ends are known; and
  `> Playing · <legend emoji><legend>` when ALS reports a selected legend.
- Footer: `-# last updated · h:mm a z` in America/New_York.
- RP is formatted `%,d`; delta `+`-prefixed for >= 0.

#### A8. Manual control (`ApexCommandListener.handleApexSession`, :43-59)
- `start`: `forceStart(user effective name)` (:397-403). Returns false if a session is active.
  Reply: `🎮 Apex session started...` or `⚠️ Session already active...`. Note that `beginSession`
  runs all ALS fetches **before** the reply, on the JDA thread, without `deferReply`, so with a
  slow ALS and a large roster the 3 s interaction deadline can be missed.
- `stop`: `forceStop()` (:409-415), which runs `endSession` (one more full ALS sweep) before
  replying, also without defer.
- Anything else (including `status`): `statusText()` (:418-426), which reports session age,
  tracked count and members on Apex, or "No Apex session active. Roster has N player(s)."
- A force-started session with nobody on Apex never auto-ends: `graceCheck` is only scheduled
  from `onMemberApexStop`. See Known issues.

#### A9. Roster commands (`ApexCommandListener`)
- Dispatch (:25-41): `apextrack`, `apexsession`, `apexrank`; other names are ignored. Any
  `RuntimeException` is logged and the user gets `❌ Something went wrong...` (through the hook if
  already acknowledged, else an ephemeral reply).
- `/apextrack` with no subcommand: ephemeral usage hint (:63-66). Unknown subcommand: ephemeral
  "Unknown subcommand." (unreachable given the registered subcommands).
- **add** (:76-114): options `name`, `uid`, `platform`, `discord` (all optional, `Bot.java:215-222`).
  The platform goes through `normalizePlatform` (:212-223): blank -> `PC`;
  `PS5/PLAYSTATION/PS` -> `PS4`; `XBOX/XB/X` -> `X1`; `PC/PS4/X1/SWITCH` kept; anything else
  silently becomes `PC`. If neither name nor uid is given, an ephemeral error. Otherwise
  `deferReply` (public), then fetch, with uid winning over name. Not found: `❌ Couldn't find ...
  PC/Steam players must use their EA/Origin name.` Found: the stored name is the ALS name, else
  the typed name, else `uid:<uid>`. `ApexRoster.put` replaces any entry with the same uid or
  (case-insensitive) name. Reply includes the rank emoji + RP, or an "Unranked - placements or
  new season" note, plus `linked to <@id>`.
- **remove** (:116-122): `name` is required (`Bot.java:223-224`). Removes by case-insensitive
  `eaName` only (no uid removal). Public reply.
- **list** (:124-149): empty roster gives a public message. Otherwise defer, then for each entry
  fetch (uid preferred) and append `• **name** (platform) - <emoji><rank>, <rp> RP` or
  `RP unavailable`, plus the Discord mention, then `sleep()` 2.2 s (:225-231). One message at the
  end; there is no 2000-character guard.
- **channel** (:203-210): uses the `channel` option or the current channel and calls
  `ApexConfig.setChannelId`. The option type is any `CHANNEL`. If a non-text channel (voice,
  forum, thread) is picked, `jda.getTextChannelById` later returns null and all output is
  dropped with a warn (A10).
- `/apexrank` (:151-201): like list, but adds an online-state line (`🎮` in game / `🟢` online /
  `⚫` offline + `currentStateAsText`) and a detail line (legend emoji + legend, `Lv<level>`).
  Also sleeps 2.2 s per player.
- None of the Apex commands has `setDefaultPermissions` or a user check: anyone in the guild can
  edit the roster, move the output channel, or force-start or stop sessions.

#### A10. Output channel (`getOutputChannel`, :546-557; `ApexConfig`)
`ApexConfig.getChannelId()` lazy-loads `logs/apex_config.json` `{"channelId": "..."}`. If the
file is missing, unreadable, or has a null id, it falls back to env `APEX_TRACKER_CHANNEL_ID`
(`ApexConfig.java:45-62`). The env value is used in memory only and is not written until
`/apextrack channel` runs. Null/blank id or unknown channel: warn and return null; callers
silently skip posting. The live file currently points at `1495574721331200032`, which differs
from the `.env` value, so the env seed is dead once the file exists.

#### A11. Daily rank log (`logDailyRanks`, :431-452)
Reads `logs/apex_rank_history.jsonl` and collects uids already logged for today's date
(`uidsLoggedOn`, :454-476, which skips unparseable lines). For each roster entry not yet logged
(the check only works for entries **with** a uid), it fetches and appends one compact JSON line
`{date, uid, eaName, platform, rankName, rankDiv, rp, ts}` (:478-496) plus a `RANK LOG` line in
`apex_sessions.log`. It uses `batchPause` spacing. It is not synchronized and can run alongside a
session sweep; only `AlsApiClient`'s gate serialises the HTTP. Wrapped in a `RuntimeException`
catch.

#### A12. ALS client (`AlsApiClient.fetch`, :103-148)
- URL `BASE?auth=<key>&player=<name>|uid=<uid>&platform=<p>` (the key is in the query string;
  ALS's design).
- Per attempt: `awaitCallSlot()` (:88-101) is a global `synchronized` gate holding all callers to
  at least 600 ms apart (the free tier allows about 2 req/s). The thread sleeps **inside** the
  monitor.
- 429: retry up to 3 times with 2 s / 4 s / 8 s backoff (logged at debug on purpose, :117-119,
  so the #logs mirror isn't spammed), then a warn and empty.
- Non-2xx: warn with the first 200 characters of the body, empty. JSON with an `Error` key (ALS
  returns 200 + `{"Error": ...}` for unknown players): warn, empty.
- `parse` (:150-170): `global.name/uid/level`, `global.rank.rankScore/rankName/rankDiv`, and
  optional `realtime.selectedLegend/isOnline/isInGame/currentStateAsText`. Missing or null fields
  become `""`/0; a missing `global` throws an NPE, which is caught as "could not be parsed".
- `rankLabel()` (:48-53): `"Unranked"` for blank or Unranked, else `"<name> <div>"` (div omitted
  when 0, e.g. `Master`, `Apex Predator`).
- Timeouts: connect 15 s, read 25 s (OkHttp). Interrupts restore the flag and return empty.

#### A13. Emojis
- `ApexRankEmoji.emojiFor(label)` (:36-49): blank -> `""`; `Unranked` -> `⬛ `; otherwise the
  first matching prefix in `Apex Predator, Master, Diamond, Platinum, Gold, Silver, Bronze,
  Rookie`. Rookie has no map entry, so it returns `""`. Values are hardcoded **guild** custom
  emoji tags with a trailing space (:11-19). `initialize(Guild)` is a no-op with no callers.
- `ApexLegendEmoji.tagFor(legend)` (:32-38): key `"name:" + lowercase(legend).trim()`, returns the
  tag + space or `""`. The map is loaded once (`volatile`, racy double-load is harmless) from
  `data/apex_legend_emojis.json`. On any load failure it caches an **empty** map until restart
  (:56-59). `setTagsForTest` is the test hook.
- `scripts/gen_apex_legend_emojis.py`:
  1. Requires `DISCORD_BOT_TOKEN` and `APEX_API_KEY` (:149-155).
  2. `sample_player()` (:71-80) reads `logs/apex_roster.json` for any entry with a uid (exits if
     none).
  3. `fetch_legends` (:83-96) calls the ALS bridge `legends.all`, skipping `Global`.
  4. Fetches the app id and lists the app emojis, then **deletes every `apex_*` app emoji first**
     (:163-168).
  5. For each legend, `icon_png` (:140-146) tries the apexlegendsstatus.com portrait (cropped
     square around the alpha centre of mass of the top 35%, `head_centre` :107-116) and falls
     back to the bridge `ImgAssets.icon` padded square. The result is resized to 128 px PNG and
     uploaded as `apex_<slug>`. Discord 429s are honoured (`retry_after`). An icon failure skips
     that legend; an **upload** failure exits without writing the mapping (:180-181).
  6. Writes `data/apex_legend_emojis.json` with indent 1.

## 5. State & persistence

| Store | Format | Writer / reader | Restart behaviour |
|---|---|---|---|
| `logs/apex_config.json` | `{"channelId":"..."}` | `ApexConfig` (synchronized static) | Lazy-loaded; env seed when missing |
| `logs/apex_active_session.json` | pretty `Session` (`startMs, endMs, triggeredBy, updateMessageId, players[TrackedPlayer]`) | `ApexSessionManager.saveActive/loadActive/clearActive` | Restored by the startup scan (resume or finalize) |
| `logs/apex_sessions.log` | `yyyy-MM-dd HH:mm:ss  <text>` lines (start/stop, SESSION START/UPDATE/END, RANK LOG) | `logLine` (append; also mirrored to slf4j `[apex]`) | Append-only, unbounded; an UPDATE line every minute in session |
| `logs/apex_rank_history.jsonl` | one compact JSON per player per day | `logDailyRanks` | Deduped by (date, uid) |
| `data/apex_legend_emojis.json` | `{"name:<legend lowercased>":"<:apex_<slug>:<id>>"}`; keys must be `name:` + lowercase, values must match `<:apex_[a-z0-9_]+:\d+>` (enforced by test) | Written only by the script; read once by `ApexLegendEmoji` | Cached for the JVM lifetime |

## 6. Timing & concurrency

- **Apex executor**: `SCHED` is a 3-thread daemon pool named `apex-session`
  (`ApexSessionManager.java:82-87`). Tasks are the startup scan (+15 s), the daily log (+1 min,
  then 24 h), grace checks (+305 s), and the update loop (`scheduleAtFixedRate` 1 min). Almost
  everything that touches session state is `static synchronized`, so ALS sweeps hold the class
  lock for their whole duration: about `n` HTTP calls + 600 ms gaps + 5 s every 4th, and up to
  14 s extra per player on 429s. While a sweep runs, presence handlers (JDA event thread for
  starts, debounce thread for stops) and `/apexsession` commands block.
- An update sweep that takes longer than 1 minute makes `scheduleAtFixedRate` run back-to-back.
- `logDailyRanks` is not synchronized and can overlap a sweep; `AlsApiClient`'s 600 ms gate
  (global, `CALL_GATE`) serialises the HTTP across threads.
- Slash handlers run on the JDA event thread and sleep 2.2 s per roster entry (`/apexrank`,
  `/apextrack list`); `add`/`list`/`rank` defer first, but `start`/`stop` do not.
- **Presence**: starts are delivered inline, stops after 90 s (`PresenceDebounce.STOP_DEBOUNCE_MS`),
  then Apex's own 5-minute grace.

## 7. External dependencies

| Dependency | Used by | Notes |
|---|---|---|
| ALS `api.mozambiquehe.re/bridge` | Apex client + emoji script | env `APEX_API_KEY` (read once in the static init; changing it needs a full restart). Free tier about 2 req/s |
| apexlegendsstatus.com portraits | emoji script | `assets/legends-select/<name>.png` |
| Discord REST `/applications/{id}/emojis` | emoji script | `DISCORD_BOT_TOKEN` |
| env `APEX_TRACKER_CHANNEL_ID` | `ApexConfig` | Seed only (documented in `HOST_SETUP.md:217-219`) |
| env/`AiConfig` `AI_TOOLS_FULL` | Apex trigger set | via `AiConfig.isFullToolsUser` |
| Python 3 + Pillow | emoji script | |

## 8. Invariants & gotchas

- Apex must stay `seedOnStartup=false` (`GamePresenceListener.java:60`); its own startup scan +
  active-file restore does the job.
- `indicatesApex` is the single matcher for both live events and the boot scan; keep them shared
  (`GamePresenceListener.java:111-119`).
- ALS spacing: keep calls at least 600 ms apart, and 429 retries at debug level
  (`AlsApiClient.java:76-82,117-119`; `ApexSessionManager.java:61-66` records that the old
  300 ms spacing tripped the limiter on every sweep).
- Prefer the ALS **uid** over the name everywhere (it survives renames). `/apextrack add` stores
  the uid from the response even when the user gave a name.
- PC/Steam players must be added by EA/Origin name (`ApexCommandListener.java:98-100`).
- `filterZeroDelta` hides unchanged players from updates and the recap but never from the very
  first post.
- The Apex session message is plain text edited in place. The class javadoc's "embed" and "every
  15 minutes" are stale: the code is plain text and `UPDATE_MINUTES = 1`
  (`ApexSessionManager.java:47-50` vs `:59`).
- Rank emojis are **guild** emojis with hardcoded ids (`ApexRankEmoji.java:11-19`); legend emojis
  are **application** emojis (work in any guild). Regenerating the legend emojis changes every id,
  so the JSON must be rewritten in the same run, and the bot restarted to pick it up.

## 9. Tests

- `ApexLegendEmojiTest` (`src/test/java/com/projects/apex/ApexLegendEmojiTest.java`): tag with
  trailing space; case/whitespace-insensitive lookup; unknown/empty/null -> `""`; the shipped
  `data/apex_legend_emojis.json` has `name:`-prefixed lowercase keys and `<:apex_...:id>` values,
  and resolves Wraith / Mad Maggie / Bloodhound (skipped if the file is absent). It reads the
  real data file through `AppPaths.PROJECT_DIR` (read-only).
- `src/test/java/com/projects/listeners/GamePresenceListenerTest.java`: Apex routing by name
  (case-insensitive, exact `Apex` rejected), Medal-surfaced Apex via details and via state,
  Medal-capturing-another-game rejected, `indicatesApex` direct/null, and Apex
  `seedOnStartup == false` (:115-121).

## Overwatch tracker (restored 2026-12-11)

- `overwatch/OverwatchTracker` polls every 3 min (OverFast, public profiles), diffs career counters,
  posts a match embed to `#overwatch`. Roster `logs/overwatch_roster.json`, snapshots
  `logs/overwatch_snapshots.json`, newest finished match `logs/overwatch_last_match.json`.
- `discord ow last` re-posts that newest match embed on demand.
- `overwatch/OverwatchTools` = `discord ow <search|player|stats|check|track|untrack|roster|last>`,
  wired in `DiscordBridge` (`overwatch`), `scripts/discord`, `scripts/discord-mcp.js`, the
  `ClaudeCliRunner` tool prompt, `Bot.java` (start) and `ButtonListener` (`owpick:` picker buttons).
