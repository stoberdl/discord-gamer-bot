# Minigames, game presence, and small listeners

## 1. Purpose

- **Game presence routing**: `GamePresenceListener` turns Discord "playing X" presence into
  start/stop calls for the Apex and Marvel Rivals trackers. `PresenceDebounce` holds stops back
  90 s so rich-presence flapping doesn't look like quitting.
- **`/listemoji`**: a paged embed of the bot's application emojis, newest first.
- Also here: the `ai_N` score-emoji generator script and its mapping file. League owns the
  consumer.

## 2. Files

| File | Role |
|---|---|
| `src/main/java/com/projects/listeners/GamePresenceListener.java` | The `GAMES` routing table (Apex, Marvel Rivals), dispatch for activity start/end, boot-time `seedFromPresence`, and the shared `indicatesApex` matcher. |
| `src/main/java/com/projects/listeners/PresenceDebounce.java` | Starts go through at once. Stops wait 90 s on a single daemon scheduler thread and are cancelled if a start arrives first. |
| `src/main/java/com/projects/listeners/EmojiListPaginator.java` | Embed and Prev/Next buttons for `/listemoji`, 25 per page. The page number lives in the button id. |
| `src/main/java/com/projects/listeners/CommandListener.java` | `/listemoji` dispatch (`:56`) and `handleListEmoji` (`:476-493`). |
| `src/main/java/com/projects/Bot.java` | Registers `GamePresenceListener` (`:73`), calls `seedFromPresence` after the trackers start (`:112`), and registers the `/listemoji` slash command (`:261`). |
| `scripts/gen_ai_score_emojis.py` | Generates the 101 `ai_0`..`ai_100` application emojis, re-uploads them, and writes `data/ai_score_emojis.json`. |
| `data/ai_score_emojis.json` | Map from score string to `<:ai_N:id>` / `<a:ai_N:id>`, 101 keys. `league/ImpactScore.java:352-381` reads it (see [league.md](league.md)). |
| `src/test/java/com/projects/listeners/GamePresenceListenerTest.java` | Routing table: names, case, near-misses, Medal-surfaced Apex, seed opt-in, reachability. |
| `src/test/java/com/projects/listeners/PresenceDebounceTest.java` | Immediate starts, start cancelling a stop, delivery after the window, no clock restart, independent keys. |

### Which neighbouring doc owns the other listeners

| Listener / handler | Owner doc |
|---|---|
| `CommandListener` `/ready` `/rdungeon` `/rraid`, `SelectionMenuListener`, `ModalListener` `ready_at_`, `ButtonListener` ready buttons and `random_game_` | [ready-check.md](ready-check.md) |
| `CommandListener` `/usage` | [claude-cli.md](claude-cli.md) |
| `CommandListener` `/rg`, `ButtonListener` server-icon picker | [schedulers.md](schedulers.md) |
| `RivalsCommandListener`, rivals pager buttons | [rivals.md](rivals.md) |

What each game does on a presence start/stop (`ApexSessionManager.onMemberApex*`,
`RivalsMatchTracker.onMemberRivals*`) is documented in
covers the routing.

## 3. Entry points

| Trigger | Where |
|---|---|
| JDA `UserActivityStartEvent` / `UserActivityEndEvent` | `GamePresenceListener.java:154-162` (registered at `Bot.java:73`) |
| Boot-time presence seed | `Bot.java:112` to `GamePresenceListener.seedFromPresence` `:83-99` |
| Slash `/listemoji` | Registered at `Bot.java:261`. Dispatched at `CommandListener.java:56` to `:476-493` |
| Button `emojipage_<n>` | `ButtonListener.java:116-117` to `handleEmojiPageButton` `:137-160` |
| Manual run: `python3 scripts/gen_ai_score_emojis.py` (needs `DISCORD_BOT_TOKEN`) | `scripts/gen_ai_score_emojis.py:147-188` |

## 4. Paths

### 4.1 Launching a quiz (`start_quiz`)



### 4.2 Parsing and validation (`QuizLoader`)





### 4.3 Starting a run (cover Start button)



### 4.4 Answering, Next, Results (run buttons)





### 4.5 Set Title (cover button + modal)


### 4.6 Deriving the cert noun from the request (`certNounFromRequest`)


### 4.7 Cluck Cluck Boom




### 4.8 Presence routing (`GamePresenceListener`)

The `GAMES` table (`GamePresenceListener.java:59-71`):

| label | matcher | onStart / onStop | seedOnStartup |
|---|---|---|---|
| `Apex Legends` | `indicatesApex`: the lower-cased name + state + rich-presence details contain `"apex legends"` (`:117-146`) | `ApexSessionManager::onMemberApexStart` / `onMemberApexStop` | `false` (`:60`: Apex restores its own session from disk) |
| `Marvel Rivals` | `activityName(a)` (trimmed, lower-case) **equals** `"marvel rivals"` (`:68`, `:122-127`) | `RivalsMatchTracker::onMemberRivalsStart` / `onMemberRivalsStop` | `true` |

`gameFor(activity)` (`:102-107`) returns the **first** row whose predicate matches, or empty for
a null activity.

**Live events** (`:154-179`):
1. `onUserActivityStart` calls `dispatch(member, newActivity, true)`. `onUserActivityEnd` calls
   `dispatch(member, oldActivity, false)`.
2. `dispatch` skips a null member and any activity no row matches. The key is
   `label + ':' + memberId`.
3. A start goes to `debounce.start(key, deliver)`, which cancels any pending stop for the key and
   runs `deliver` **synchronously on the JDA event thread**.
4. A stop goes to `debounce.stop(key, deliver)`. That schedules delivery 90 s later, unless a
   stop is already pending for that key, in which case the clock is not restarted
   (`PresenceDebounce.java:60-69`).
5. `deliver` (`:186-197`) calls the handler and catches `RuntimeException`, logging ERROR
   "Presence: {label} handler failed for {name} (start|stop)". One broken tracker can't take the
   others down.

**Boot seed** (`seedFromPresence`, `:83-99`) runs at `Bot.java:112`, after every tracker's
`start(jda)`:
1. It walks every guild's member cache and each member's activities, and calls `deliver(game,
   member, true)` **directly**, skipping the debounce, for matched rows with `seedOnStartup`.
2. It logs an INFO line with the count only when the count is above zero.
3. Why it exists: JDA only fires on presence *change*, so without the seed a restart mid-game left
   Rivals on idle cadence (`:76-80`).

The listener writes nothing and posts nothing itself. Every Discord post and file write comes from
the per-game handlers (see [rivals.md](rivals.md) and

### 4.9 `/listemoji` and paging

1. `/listemoji` (`CommandListener.java:476-493`): `deferReply()` (public), then
   `jda.retrieveApplicationEmojis()`.
   - On success it edits the original with `buildEmbed(emojis, 0)` and
     `buildButtons(0, pageCount)`.
   - On failure it logs ERROR `[listemoji] failed to fetch application emojis` and edits the
     original to "couldn't pull the bot's emojis - try again".
2. `buildEmbed` (`EmojiListPaginator.java:32-62`):
   - Sorts by snowflake id, descending (newest first), and clamps the page to `[0, pages-1]`.
   - The title is "Bot Emojis - newest first". With no emojis, the description is "no emojis on
     the bot app yet" and there is no footer.
   - Otherwise there is one line per emoji: `<emoji>  `:name:`  *(animated)*  -  MMM d, yyyy`.
   - The footer reads "Page p/P  -  N emojis total".
3. `buildButtons(page, pages)` (`:64-71`) gives "◀ Prev" `emojipage_<page-1>` (disabled at
   `page <= 0`) and "Next ▶" `emojipage_<page+1>` (disabled at the last page).
4. Paging (`ButtonListener.java:137-160`):
   - If the suffix doesn't parse as an int, `deferEdit()` and stop.
   - Otherwise `deferEdit()`, then re-fetch **all** application emojis, clamp the page again, and
     `editOriginalEmbeds` plus the new buttons.
   - A fetch error is only logged, and the message stays as it was.

### 4.10 `gen_ai_score_emojis.py`

Run it by hand: `python3 scripts/gen_ai_score_emojis.py` with `DISCORD_BOT_TOKEN` in the
environment, or it exits with "DISCORD_BOT_TOKEN not set - source .env first" (`:148-150`).

1. `GET /oauth2/applications/@me` gives the app id. `GET /applications/{id}/emojis` gives the
   existing emojis (`:152-153`).
2. It **deletes every app emoji whose name starts with `ai_`**, sleeping 0.25 s between deletes
   (`:156-160`).
3. For scores 0..100 it renders and uploads `ai_<score>` (`:162-179`):
   - 0-89 are static PNGs. Tier colours come from `TIERS` (`:36-42`): red at 0, gray at 20,
     green at 40, blue at 60, purple at 75.
   - 90-95 are gold sparkle GIFs: 14 frames at 170 ms (`render_gold` `:110-115`).
   - 96-100 are pearlescent hue-cycling sparkle GIFs at 90 ms (`render_shiny` `:118-123`).
   - Sparkle positions are seeded per score (`random.seed(num)`, `:87`).
   - The font is `/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf`. The canvas is 128 px,
     and the font shrinks until the text is at most 112 px wide (`:62-67`).
4. The tag is `<a:` or `<:` + name + `:` + id + `>`. Uploads sleep 0.3 s apart.
5. `api()` (`:126-144`):
   - On a 429 it sleeps for `retry_after` + 0.2 s and retries.
   - On any other HTTP error it prints the error and returns `None`.
6. If an upload returns `None`, the script exits with "upload failed at score N - mapping NOT
   written" (`:173-174`). The emojis it already deleted stay deleted.
7. At the end it writes `data/ai_score_emojis.json` (`indent=1`) with keys `"0"`..`"100"` in
   order.

## 5. State & persistence

| State | Where | Thread-safety / lifetime | On restart |
|---|---|---|---|
| `PresenceDebounce.pendingStops` | `ConcurrentHashMap<String, ScheduledFuture>` per `GamePresenceListener` instance (`PresenceDebounce.java:38`) | It is shared between the JDA thread and the `presence-debounce` thread. | Lost. A stop that was pending at shutdown is never delivered. Trackers rebuild from their own state plus the seed. |
| `data/ai_score_emojis.json` | Written only by `gen_ai_score_emojis.py`. Read lazily, once per process, by `ImpactScore` (`ImpactScore.java:359-381`). | Cached in a `volatile` map. A missing or bad file falls back to text (`Map.of()`). | Re-read on the first use after start. |

Nothing in this feature writes to Supabase or `logs/`, apart from normal logging.

## 6. Timing & concurrency

- **Presence**:
  - Starts run synchronously on the JDA event thread. A slow tracker start blocks gateway event
  - Stops wait `STOP_DEBOUNCE_MS` = 90,000 ms (`PresenceDebounce.java:28`) on one shared static
    single-thread daemon scheduler named `presence-debounce` (`:30-36`), so every delayed stop
    handler runs on that one thread, one at a time.
  - Repeated stops don't push the deadline back (`:61-64`).
  - The boot seed runs on the main thread after `awaitReady()`, once the trackers are started
    (`Bot.java:105-112`).
- **gen script**: 0.25 s between deletes, 0.3 s between uploads, and it honours 429
  `retry_after`. A full run takes at least ~30 s of upload sleeps plus the deletes.

## 7. External dependencies

- **gen script**:
  - Python 3 and Pillow, plus the DejaVu Sans Bold font at the hard-coded path.
  - `DISCORD_BOT_TOKEN`.
  - Discord REST v10 application-emoji endpoints.

## 8. Invariants & gotchas

- **The Apex row must stay `seedOnStartup=false`.** `ApexSessionManager` restores from disk and
  runs its own boot scan using the shared `indicatesApex`. Seeding as well would double-start
  (pinned by `GamePresenceListenerTest.onlyOptedInGamesSeedAtStartup`). Rivals must stay `true`:
  "a redeploy mid-session must not drop the live cadence" (test message, `:124`).
- **Matches are exact for Rivals and substring for Apex.** A renamed Discord game entry goes
  silent instead of erroring (`GamePresenceListener.java:35-38`, which cites CS becoming
  "Counter-Strike 2"). `GamePresenceListenerTest.partialNamesDoNotRoute` pins that "Rivals",
  "Marvel Snap" and "Apex" must not route.
- **Order of `GAMES` matters.** `gameFor` takes the first match, so an activity matching two rows
  only reaches the first. `everyRegisteredGameIsReachable` guards against a row shadowing another.
- **`data/ai_score_emojis.json` is left out of rebuild-summary diffs**
  (`RebuildSummaryReporter.java:70`).
- No code comment in scope quotes a user request in the `// name (id), date: "..."` form.

## 9. Tests

Covered:
- **`GamePresenceListenerTest`**: routing by name, case and whitespace, untracked games and
  near-misses, null, Medal details/state Apex, Medal capturing another game, seed opt-in,
  reachability.
- **`PresenceDebounceTest`**: immediate start, start cancels a pending stop, real stop delivered,
  repeated stops don't restart the clock, independent keys.

Gaps:
- No test for `EmojiListPaginator` or `seedFromPresence`.
- There is no test of `gen_ai_score_emojis.py`.

