# Marvel Rivals tracking

## 1. Purpose

Tracks the crew's Marvel Rivals matches with no AI calls. Discord presence ("playing Marvel Rivals")
puts the roster on a ~12 min live poll. A Node/Playwright scraper pulls each player's match history
(tracker.gg by default, rivalsmeta as fallback). New matches go into ONE crew-wide session message
that is edited in place: a match list page plus a paged 12-player scoreboard per match, with hero-pick
win odds priced from a global hero table. `/rivalstrack` manages the roster, the channel and the
toggles, and gives on-demand profile lookups.

## 2. Files

| File | Role |
|---|---|
| `src/main/java/com/projects/rivals/RivalsMatchTracker.java` | Core: presence state machine, per-player scheduling, cycle, scraper invocation, odds pricing, list/summary rendering, state persistence |
| `src/main/java/com/projects/rivals/RivalsSessionPager.java` | The single crew session message: session state, scoreboard disk cache, render, pager buttons |
| `src/main/java/com/projects/rivals/RivalsScoreboard.java` | Renders one match's 12-player board embed (team split, role sort, rows, odds column) |
| `src/main/java/com/projects/rivals/RivalsWinOdds.java` | Win-probability math: `heroPick` (per row), `teamEstimate` (team), legacy `estimate` (unused in prod) |
| `src/main/java/com/projects/rivals/RivalsGlobalStats.java` | Loads `data/rivals_global_stats.json` (hero strength + counter interaction), refreshes it every 5-7 days |
| `src/main/java/com/projects/rivals/RivalsRoster.java` | Tracked players (`logs/rivals_roster.json`) |
| `src/main/java/com/projects/rivals/RivalsConfig.java` | Output channel + `livePosts` / `scoreboards` toggles (`logs/rivals_config.json`) |
| `src/main/java/com/projects/rivals/RivalsHeroEmoji.java` | hero_id / hero name to `<:mr_x:id>` (`data/rivals_hero_emojis.json`) |
| `src/main/java/com/projects/rivals/RivalsRankEmoji.java` | rank level/tier/name + MVP/SVP to `<:rr_x:id>` (`data/rivals_rank_emojis.json`) |
| `src/main/java/com/projects/listeners/RivalsCommandListener.java` | `/rivalstrack` subcommands + `add uid` autocomplete |
| `src/main/java/com/projects/listeners/ButtonListener.java:60-92,114-115` | Routes `rvpage_*` pager buttons (not rivals-owned, but the only click path) |
| `src/main/java/com/projects/listeners/GamePresenceListener.java:67-71` | Registers the "marvel rivals" presence row (start/stop, `seedOnStartup=true`) |
| `src/main/java/com/projects/Bot.java:75,109,112,235-260` | Listener registration, `RivalsMatchTracker.start`, presence seeding, slash command definition |
| `scripts/scrape-rivalsmeta-player.js` | Per-player scraper: match feed (tracker.gg, fallback rivalsmeta), `--match` scoreboard, `--roster`, `--teammates`; also exports pure helpers for tests |
| `scripts/fetch-rivals-global-stats.js` | Pulls rivalsmeta's global hero payloads, fits strengths + counter residuals, writes `data/rivals_global_stats.json` |
| `scripts/scrape-rivalsmeta.js` | Standalone hero tier-list scraper (`/characters` stats). Not called by Java; the AI runs it via Bash per `CLAUDE.md:63-65` |
| `scripts/test-rivals-scraper.js` | `node --test` unit tests for the tracker.gg-to-rivalsmeta shape mapping |
| `scripts/gen_rivals_hero_emojis.py` | Regenerates `mr_*` hero app emojis + `data/rivals_hero_emojis.json` |
| `scripts/gen_rivals_rank_emojis.py` | Regenerates `rr_*` rank + MVP/SVP app emojis + `data/rivals_rank_emojis.json` |
| `data/rivals_meta_cache.json` | Scraper's 24h rivalsmeta reference cache (gitignored, `.gitignore:56-62`) |
| `src/test/java/com/projects/rivals/*Test.java` | 6 JUnit classes (see §9) |

Related: `CLAUDE.md:67-90` tells the chat AI to answer matchup questions from
`data/rivals_global_stats.json`. `RebuildSummaryReporter.java:65-69` excludes the three tracked
`data/rivals_*.json` from rebuild diffs. `ImpactScore.scoreTag` (League, see [league.md](league.md))
supplies the `ai_NN` number emoji used by odds rendering.

## 3. Entry points

| Trigger | Where |
|---|---|
| Bot startup | `Bot.java:109` calls `RivalsMatchTracker.start(jda)` (`RivalsMatchTracker.java:216-229`) |
| Presence seed at boot (game already running) | `Bot.java:112` `GamePresenceListener.seedFromPresence` (`GamePresenceListener.java:83-99`), Rivals row opted in (`:67-71`) |
| Presence start / stop (debounced stops, 90 s, `PresenceDebounce.java:28`) | `GamePresenceListener.java:175-177` to `RivalsMatchTracker.onMemberRivalsStart` (`:500`) / `onMemberRivalsStop` (`:527`) |
| `/rivalstrack add\|remove\|list\|lookup\|refresh\|live\|channel` | `RivalsCommandListener.java:41-69`; defined at `Bot.java:235-260` |
| `/rivalstrack add` `uid` autocomplete | `RivalsCommandListener.java:85-116` |
| Pager button `rvpage_<session>_<n\|win+\|win->` | `ButtonListener.java:114-115` to `handleRivalsPage` (`:60-92`) |
| Global-stats timer, every 360 min, first after 1 min | `RivalsMatchTracker.java:224-225` |
| Per-player timers (`SCHED`) | `scheduleNext` `RivalsMatchTracker.java:417-429` |
| Manual scripts | `node scripts/fetch-rivals-global-stats.js`, `python3 scripts/gen_rivals_*_emojis.py`, `node scripts/scrape-rivalsmeta.js`, `node --test scripts/test-rivals-scraper.js` |

## 4. Paths

### 4.1 Startup
`start` (`RivalsMatchTracker.java:216-229`): stores JDA, `loadState()` (`:1578`), `RivalsSessionPager.load()`
(`RivalsSessionPager.java:391`), `RivalsGlobalStats.init()`, then schedules only
`RivalsGlobalStats::refreshIfStale` at a fixed rate of 360 min (`GLOBAL_STATS_CHECK_MINUTES`, `:93`). **No
player is scheduled.** Next-run times are not persisted (javadoc `:77-82`), so a restart mid-session goes
idle until presence fires. `Bot.java:110-112` then replays already-running games through
`seedFromPresence`, which re-enters `onMemberRivalsStart` for anyone in game.

### 4.2 Presence start
`onMemberRivalsStart` (`:500-505`): ignores a null member or anyone **not on `AI_TOOLS_FULL`**
(`AiConfig.isFullToolsUser`). The roster entry's `discordUserId` is deliberately not consulted
(`:492-495`). `presenceStart` (`:508-519`, synchronized):
1. `playersInGame.add(id)`; if it was already present, return (gateway re-delivery, `:509-511`).
2. `cancelFinalSweep()` (`:577-583`): cancels any booked closing refresh and clears `finalSweepPending`.
3. For each roster entry `i`, `nudgeSooner(uid, 1 + i*3)` (`:516-518`): the whole crew is pulled in,
   staggered 1/4/7 min.

`nudgeSooner` (`:436-443`) only moves a booking earlier: if `nextRunDueMs` is already at or before the
wanted time, it does nothing. Otherwise it calls `scheduleNext`.

### 4.3 Presence stop, closing sweep, finalise
`onMemberRivalsStop` (`:527-532`) applies the same AI_TOOLS_FULL gate. `presenceStop` (`:535-544`): if the
id was not in game, return (`:536-538`). When the set becomes empty, `scheduleFinalSweep` (`:565-575`) sets
`finalSweepPending=true` and books `runFinalSweep` in **32 min** (`PRESENCE_FINAL_REFRESH_MINUTES`,
`:123`). The figure is sized past the site's 30 min Update cooldown (`:110-122`). In `testMode` the
booking is recorded but not handed to the executor (`:570-572`).

`isPresenceLive()` (`:482-484`) = someone in game OR `finalSweepPending`, so the live cadence holds
through the 32 min window.

`runFinalSweep` (`:586-599`): clears the pending flag. If presence came back, return. Otherwise it nudges
the whole roster again (1+3i min) and schedules `closeAfterSweep` at `1 + roster*3 + 6` min (`:596-598`,
slack `:128`).

`closeAfterSweep` (`:602-618`, synchronized): returns if presence is live or the pager is already closed.
Otherwise it calls `closeSession` for every player with `sessionOpen`, closes, publishes and prunes the
pager if it is still open, then calls `saveState`.

### 4.4 Per-player loop: `runPlayer` (`:625-694`)
Runs on the single `rivals-tracker` daemon thread (`SCHED`, `:174-179`). That thread doubles as the
"one chromium at a time" guard (`:81-82`).
1. **Removed from roster**: drop `nextRuns`/`nextRunDueMs` and return. The loop dies (`:626-634`).
2. `RivalsGlobalStats.refreshIfStale()` (`:638`), a clock check (see 4.15).
3. **Quiet hours**: ET hour < 8 and presence not live. Defer to about 8am plus 0-45 min random
   (`:641-650`), and **keep the loop alive**. While presence is live, quiet hours are ignored.
4. **Spacing**: if any cycle ended less than 3 min ago (`lastCycleEndMs`, `:623`), defer
   `3 + jitter(3)` min (5-8) (`:654-660`).
5. `cycle()` inside try/catch(RuntimeException) (`:662-672`). `session` = the player's `sessionOpen`
   after the cycle.
6. `finally` (`:672-693`): stamps `lastCycleEndMs`. If `session || isPresenceLive()`, it reschedules at
   `jitter(12)` (7-18 min) on success or `jitter(20)` (11-30) on failure. Otherwise it removes the
   booking and logs "idle and nobody in game - stopping poll" (`:686-691`).

`jitter(base)` = `between(round(base*0.55), round(base*1.5))` (`:389-394`). `between` is inclusive,
floors at 1 and tolerates reversed ranges (`:403-407`).

### 4.5 One cycle: `cycle(uid, entry)` (`:696-851`)
1. Get or create `PlayerState`. `deep = cyclesSinceDeep >= 8` (`DEEP_SWEEP_EVERY`, `:139`).
2. `runScraper(uid, update=true, seen=seenMatchUids, deep, limit=null)` (`:705`). Empty result: WARN,
   return false, retry cadence (`:706-709`). `cyclesSinceDeep` resets on deep, else +1 (`:710`).
3. Logs source/update/counts. A non-empty `source_error` (tracker.gg fell back) is a WARN (`:724-727`).
4. `rememberDuos` (`:854-870`) caches the `teammates` array for autocomplete. `cacheOdds` stores the
   `odds` block, which is only read by the dead `oddsBlockFor` (§10).
5. Display name = roster name, else the scraper's `name` (`:734-735`).
6. **One-time absorb** (`!st.absorbed`, `:742-759`): every match older than 48 h
   (`ABSORB_MAX_AGE_HOURS`) is added to seen silently. Sets `absorbed`, trims, saves, and falls through.
7. **Filter**, oldest-first, because the scraper returns newest-first (`:763-792`): skip empty or seen
   uids. Modes `{1,5,6,7}` (QP, Tutorial, Practice, vs AI; `IGNORED_MODES` `:160`) are marked seen and
   never announced (`:773-776`). Unseen but played more than 48 h ago (`ANNOUNCE_MAX_AGE_HOURS`, `:156`):
   folded silently, counted as `stale` (`:777-784`). The rest are `fresh`. Saves if anything was folded.
8. **No fresh** (`:794-807`): if the pager is open and `now - pager.lastMatchMs >= 50 min`
   (`SESSION_IDLE_CLOSE_MINUTES`), `closeSession(uid,...)`. Else it logs "still open" or "no new matches".
   Sets `baselined=true`, saves, returns true.
9. **Fresh** (`:809-850`): `kickoff = !baselined`. If the pager is closed, `openSession(channel)`. For
   each fresh match it sets `_player`, and when not kickoff calls `fetchBoard` (4.6). If the board's
   `_odds` has this uid, it copies it to `m._odds` (`:818-822`). Then `RivalsSessionPager.addMatch(m,
   board)`. Sets `sessionOpen=true` and `sessionLastMatchMs`.
10. `publishSession()` false: WARN "matches stay unseen for retry", return false (`:828-831`). Matches are
    already in the pager (re-adding the same `_player` is a no-op).
11. Success: add fresh uids to seen, `baselined=true`, `trimSeen` (cap 400, oldest first, `:1196-1202`),
    `updateLastRs`, save. Then `nudgeSooner` every **other** roster player at `jitter(3*slot)`
    (`:844-849`), even if no presence is live.

### 4.6 Scoreboard fetch + pricing: `fetchBoard` (`:927-963`)
- Returns null if no match_uid or `RivalsConfig.isScoreboards()` is off.
- A disk-cache hit (`RivalsSessionPager.loadBoard`) gets `backfillRosterUids` and is returned (`:932-936`).
- Otherwise `runScraper(uid, false, null, false, null, matchUid)` adds `--match <uid> --no-update`. On
  success: `backfillRosterUids(board)`, then `computeOdds(board, map_id)` baked into `board._odds`. The
  comment at `:943-945` explains why: a button click has 3 s and a profile read takes about 20 s. Copies
  history-row `map` to `_map` and `mode_name` to `_mode_name` (`:949-957`). Any RuntimeException: WARN,
  null. A missing board never blocks the match.
- The board is written to disk by `addMatch` to `cacheBoard`, not here.

`backfillRosterUids` (`:1070-1095`) stamps roster uids onto rows that have none, matching the name
case-insensitively, with no network. Its javadoc records the incident it fixed: on 5513602 null uids made
`splitTeams` treat the winners as "Your team" on every loss.

`computeOdds` (`:983-1052`):
- `ourCamp` = the camp of the first tracked uid, else the camp of the first `is_win` row, else return
  empty (`:996-1015`).
- Each row gets `RivalsWinOdds.heroPick(hero_id, heroes on the other camp)` under
  `oddsKey(p)` (uid, else `name:<lowercased>`, `:1102-1109`).
- `_team` = `teamEstimate(ourHeroes, enemyHeroes, ourRs, theirRs)`.
- Logs a DEBUG breakdown.

### 4.7 Publishing the session message: `publishSession` (`:879-920`)
- `jda == null`: false.
- `livePosts` off: logs "recorded silently" and returns **true**, so matches are marked seen (`:883-887`).
- No channel configured / channel not found: WARN, false.
- Renders `RivalsSessionPager.render(trackedUids)`.
- With no `messageId`: `sendMessage(...)`, and the async success callback stores the id. It returns
  true before Discord answers. A failed send only logs (`:903-910`).
- Otherwise it edits by id. An edit failure clears the id and reposts (`:911-918`).

### 4.8 Closing a session: `closeSession` (`:1171-1183`)
If the pager is open: log, `RivalsSessionPager.closeSession()`, `publishSession()` (footer flips to
"session over", title drops "· live"), `pruneCache()`. Then clears **only this player's**
`sessionOpen`, the legacy `sessionMessageId` and the legacy `sessionMatches`.

### 4.9 Running the scraper: `runScraper` (`:1211-1298`)
- Command: `node scripts/scrape-rivalsmeta-player.js --uid <uid>`, plus `--match <id>`, `--no-update`,
  `--seen-stdin`, `--deep` and `--limit <n>` as applicable. The working directory is `PROJECT_DIR`.
- The seen ids are written to stdin on a virtual thread and stdin is closed. They are not passed on argv,
  because of argv size (`:1207-1209`).
- stdout and stderr are drained on virtual threads.
- `waitFor(9 min)`: on timeout, `destroyForcibly` and empty (`:1271-1276`). `outReader.join(3000)`.
- A non-zero exit logs WARN with stderr and returns empty. On success, stderr (the scraper's narration) is
  logged at INFO joined by `|` (`:1286-1289`), then stdout is parsed as one JSON object.
- IOException or RuntimeException (including JSON parse): ERROR, empty. Interrupt: re-flag, empty.

### 4.10 Scraper script: match-feed mode (`scrape-rivalsmeta-player.js` `main`, `:1090-1351`)
1. `parseArgs` (`:196-226`): defaults are `update=true`, `limit=20`, `waitSecs=60`, `pollSecs=8`, and
   `matchSource = $RIVALS_MATCH_SOURCE || 'tracker'`. Anything that isn't `rivalsmeta` becomes `tracker`
   (`:224`). An unknown `--flag` exits 2.
2. With no `--uid` and no `--roster`: exit 2 (`:1093-1096`).
3. For the tracker source (and not roster/teammates), `ensureDisplay` (`:322-332`): if there is no
   `$DISPLAY` and it isn't already the child, it re-execs itself under
   `xvfb-run -a --server-args=-screen 0 1280x800x24` with `stdio: inherit` and `RIVALS_XVFB_CHILD=1`, then
   exits with the child's status. A missing `xvfb-run` makes it carry on, and tracker.gg will then fail
   over.
4. Reads the seen set from stdin (`:335-346`). Launches a **headless** chromium (`:1104`) and loads the
   meta cache.
5. `resolveMeta` (`:1028-1088`): reuses the cache when the static part (roster + map table) is under 24 h
   old and this uid's player entry is under 24 h old. On a hit it never opens rivalsmeta. On a miss it
   navigates once to `rivalsmeta.com/player/<uid>` (`domcontentloaded` + 3 s, `:1113-1123`), and
   extracts the roster (`:432-447`) and map table (`:449-471`) from the JS bundles when the static part
   is stale. A failed roster scrape reuses the stale cached roster if one exists, else throws
   (`:1053-1062`). `fetchPlayerPayload` (3 attempts, 5 s/10 s backoff, cache-busting `__api`) supplies
   the IGN, teammates (`mapTeammates`, `:959-967`) and odds (`mapOdds`, `:979-996`). "Player not found"
   throws. The cache is written via tmp+rename (`:288-299`).
6. **tracker.gg path** (`:1217-1243`): with no IGN, `source_error` is set and it falls back. Otherwise it
   opens a **headed** chromium (`openTrnBrowser`, `:592-600`, a second browser alongside the headless
   one) and calls `fetchTrnUntilSeen` (`:701-726`). That fetches **one page** (25) unless `--deep` (up
   to `TRN_MAX_PAGES=6`, capped at 100), stopping on `page-1` / `all-seen` / `cap` / `exhausted`, with a
   1.2 s sleep between pages. Each read is `trnGet` (`:572-589`): a top-level navigation to
   `api.tracker.gg`. Non-200 or non-JSON throws. Zero rows throws. Rows are mapped by `parseTrnMatch`
   (`:608-682`) and `update='tracker'`. Any throw sets `source_error` and falls through to rivalsmeta.
   The headed browser is always closed.
7. **rivalsmeta fallback** (`:1245-1320`): navigates, reads the payload (not found: exit 1). With
   `update`: if `last_update_request` is under 30 min old it reports `on_cooldown`. Otherwise
   `clickUpdate` (`:475-492`, `.update-btn button`, waits for a response URL containing
   `/update-player/`). On `queued` it polls every `pollSecs` up to `waitSecs` for
   `last_history_update` to advance or the newest match_uid to change (`refreshed`). Otherwise
   `timeout`, downgraded to `stale` if `last_update_request` never moved (`:1292`). A non-success click
   is `declined`. History: with `--seen-stdin`/`--deep` it calls `fetchUntilSeen` (`:864-887`, 20/page,
   stops `all-seen` unless deep / `cap` 100 / `baseline` on an empty seen set / `error` / `exhausted`).
   With a larger `--limit` it pages with an empty seen set. Rows go through `parseMatch` (`:499-563`).
8. Output (`:1322-1346`): the slice is 100 in seen/deep mode, else `limit`. The JSON is `{uid, name,
   match_source, meta_source, update, last_history_update, pages_fetched, stopped_on, unseen_count,
   teammates, odds, matches[], source_error?}`. Teammates and odds come from the live payload on
   fallback, else from the cache. Any uncaught error prints `{"error"}` on stderr and exits 1
   (`:1355-1360`).

Row shape (both parsers): `match_uid, seen, timestamp (epoch s), season, game_mode_id, mode, map_id, map,
mode_name, duration_secs, hero_id, hero, role, result W|L|D, kills, deaths, assists, kda, mvp, svp,
escaped, score_self, score_enemy, rs_delta, rs_total, rank`. The ranked fields are null unless
`game_mode_id==2`. On the tracker path, `escaped` is always false and `season` is always null
(`:656-658,675`).

### 4.11 Scraper script: `--match` scoreboard (`:1125-1171`)
`resolveMeta(cache, uid)` (this can load rivalsmeta), then builds an IGN-to-uid map from the cached IGN
and teammates. On the tracker source it tries `fetchTrnMatchDetail` (`:737-836`): player segments become
rows. The primary hero is the per-hero segment with the most play time. `camp` = `teamId`, else 0.
`level` comes from `trnLevelFromTier`. Damage, heal, final blows, solo kills, accuracy, rank, RS and
mvp/svp are included, and `score_info` is rebuilt from `scores[]`. On failure or null it falls back to
rivalsmeta `fetchMatchDetail` (`:899-957`, `/api/matches/<id>`, which 404s on un-ingested matches). If
both fail: `{"error":"match not found"}`, exit 1. Success emits the detail plus `match_source`.

### 4.12 Scraper script: `--roster` / `--teammates`
`--roster` (`:1173-1188`) loads `/characters`, extracts the bundle roster, and prints
`[{hero_id,name,role,class,icon_url}]`. The icon URL is
`/images/heroes/SelectHero/img_selecthero_<id>001.png`. It is used only by `gen_rivals_hero_emojis.py`.
`--teammates` (`:1196-1203`) prints `{uid,name,teammates}` from `resolveMeta`. No Java caller.

### 4.13 `/rivalstrack` commands (`RivalsCommandListener.java`)
- Dispatch `:41-69`. No subcommand: an ephemeral usage line (it omits lookup/refresh/live). Any
  RuntimeException becomes "❌ Something went wrong", via the hook if the interaction was acked, else an
  ephemeral reply.
- **add** (`:140-172`): `uid` must match `\d{5,}`, else an ephemeral error. Defers the reply (public).
  `lookupName` (`:297-322`) makes one plain `HttpClient` GET to `rivalsmeta.com/api/player/<uid>` (20 s,
  browser UA) and reads `player.info.name`. Anything else is empty. With no name found and no `name`
  option: "Couldn't find UID". Otherwise it calls `RivalsRoster.put(name || IGN || "uid:<uid>", uid,
  discordId)`, which replaces any entry with the same uid or the same name case-insensitively
  (`RivalsRoster.java:203-212`). Then `RivalsMatchTracker.trackNow(uid)` books one cycle in 1 min
  (`:237-239`) and the bot replies "Now tracking ...". That first cycle is a normal cycle: it absorbs
  matches older than 48 h and **announces** the rest without boards (kickoff). If it found any, the
  player's `sessionOpen` keeps the loop alive.
- **add autocomplete** (`:85-116`): applies only to the `add` subcommand and the `uid` option. It is
  served from `RivalsMatchTracker.duoSuggestions()` (`:306-321`): teammates pooled across players
  (`RivalsDuo.merge` sums matches/wins), tracked uids excluded, sorted by matches descending. The typed
  text filters on name contains or uid prefix. The medal reflects the unfiltered rank. Max 25, label
  ≤100 chars (`label`, `:122-138`). Errors produce empty choices.
- **remove** (`:174-180`): `RivalsRoster.remove(name or uid)`, public reply. Tracker state, duos and any
  booked run are left alone. The run ends itself at step 4.4.1.
- **list** (`:182-197`): a public list with `<@discord>` mentions where linked.
- **channel** (`:287-294`): the option channel or the current one, passed to
  `RivalsConfig.setChannelId` (persists).
- **live** (`:252-281`): with no options it reports both toggles. `on` calls `setLivePosts`, and
  `scoreboard` calls `setScoreboards`. Both persist and reply publicly.
- **lookup / refresh** (`:204-244`): a numeric `\d{5,}` is a uid (with a roster name if tracked).
  Otherwise there must be an exact case-insensitive roster name, else an ephemeral error. The reply is
  deferred. `refresh` first posts "⏳ Hitting the update button on rivalsmeta". Then
  `RivalsMatchTracker.profileNow` (4.14).

### 4.14 On-demand profile: `profileNow` (`RivalsMatchTracker.java:251-299`)
It calls `runScraper(uid, update, seen=null, deep=false, limit=20)`. With `update` it stamps
`lastCycleEndMs`. An empty result reports "rivalsmeta scrape failed or timed out". It shows every mode
except 5/6/7 (QP is visible here), oldest first. If nothing is left: "no recent matches". The embed
has the author linking to rivalsmeta, the description from `buildProfileDescription` (`:1429-1439`,
dropping the oldest lines past 4000 chars with an "…N earlier" marker), the colour from `colorFor`, and
the footer `updateLabel(update)` (`:341-354`). With `update` and a tracked uid, `absorbIntoState`
(`:360-379`) marks **all returned matches seen**, so the live session will never announce them. Callbacks
run on the tracker thread and send via the interaction hook.

### 4.15 Global stats refresh (`RivalsGlobalStats.java`)
- `init` / `reload` (`:87-148`): parses `heroes[id].strength` and `matchups[a][b].i`. `loaded =
  !strength.isEmpty()`. `refreshAfter = fetched_at + between(5d, 7d)`, drawn once per load (`:65-71`). A
  missing file only logs WARN. All lookups degrade to 0 ("perfectly average").
- `refreshIfStale` (`:155-187`): called from the 6 h timer and from every `runPlayer`. It returns early
  while `fetchedAt > 0 && now < refreshAfter`. A CAS on `refreshing` ensures a single flight. A virtual
  thread runs `node scripts/fetch-rivals-global-stats.js` (no timeout, stderr merged). Exit 0 reloads.
  Failure keeps the stale table and sets `refreshAfter = now + 6 h`.
- `fetch-rivals-global-stats.js`: two plain `fetch`es (no browser). The first is the matchups payload
  (`/characters/mantis/matchups/_payload.json`, the full hero-vs-hero matrix whichever slug is used,
  `:37`). The second is `/characters/_payload.json` (`:39`). It decodes the Nuxt flat payload
  (`resolve`, `:58-68`).
  - **Strength**: pooled across all rank tiers, mirror-excluded `wr_wins/wr_matches`, heroes with ≥300
    games, logit, mean-centred (`:155-183`).
  - **Interaction**: Bradley-Terry fit on the matrix (400 passes of averaging, cells ≥200 games,
    `:88-109`). Residual = `logit(cell WR) - (s[a]-s[b])` per cell ≥200 games (`:187-197`).
  - Hero names are joined from `data/rivals_hero_emojis.json` (`:118-134`).
  - It writes the file wholesale (`:220-221`) and prints the sds to stderr, which Java logs as "refreshed -
    ...".

### 4.16 Win-odds model (`RivalsWinOdds.java`)
- **Per row**, `heroPick(hero, enemies)` (`:402-425`): `p = clamp(sigmoid(strength[hero] -
  mean(strength[enemies]) + counterDelta(hero, enemies)))`. `counterDelta` (`RivalsGlobalStats.java:266-281`)
  averages the interaction over non-mirror opponents. It returns null for an unknown hero or an empty
  lineup, and is clamped to [0.05, 0.95] (`:163-164`).
- **Render**, `Odds.render` (`:188-198`): `ImpactScore.scoreTag(floor(pct)) + "." + tenth + "%"`, so the
  `ai_NN` emoji supplies the whole number. It floors so the emoji digit matches, and carries a tenth that
  rounds to 10.
- **Legacy** `estimate(...)` (`:213-309`): baseline from the personal ranked record shrunk with k=20,
  plus draft, counter, personal matchup (k=24, cap 0.30), personal map (k=40, cap 0.15, `USE_MAP=true`)
  and rank gap + solo rank. **No production caller** (only `RivalsWinOddsTest`).

### 4.17 Pager clicks (`ButtonListener.java:60-92`)
`parseId` (`RivalsSessionPager.java:320-330`) splits at the last `_`. A malformed id gets `deferEdit`.
`win-`/`win+` call `shiftWindow(±5)` (`:216-224`, clamped to `[0, size-19]`). Otherwise `selectPage(idx)`
(`:204-213`, rejects a stale session id or out of range). A rejection gets `deferEdit()` with no change
(old session messages go inert). Success: `event.editMessage(render(trackedUids))`. A board is never
re-scraped on click.

### 4.18 Pager render (`RivalsSessionPager.java`)
- `openSession` (`:125-136`): new base-36 `sessionId` from the current ms, resets everything (the old
  message stays as-is), saves.
- `addMatch` (`:168-201`): a known match_uid with a different `_player` merges into the same row list
  (caching the board if this arrival has one) and does not jump the pager. The same player again is a
  no-op. A new match appends, caches the board, sets `page = size` (auto-jump), and slides `windowStart`
  once `idx >= windowStart + 18`.
- `render` (`:229-264`): page 0 or an unloadable board gives `RivalsMatchTracker.sessionEmbed(rows, open)`
  (`:1526-1537`: title "🕷️ MARVEL RIVALS · session · N matches · live", `buildGroupedList` + `buildSummary`,
  colour by W/L, footer "· updating" / "· session over"). Page n gives `RivalsScoreboard.build(board,
  tracked, board._odds, "Match n of N")`.
- `buildGroupedList` (`:1454-1519`): one line per match_uid. At most 13 rows (`MAX_LIST_ROWS`,
  `:1447`), keeping the newest, with "…N earlier". With more than one tracked player in a match, each
  segment names the player and shows their own RS delta. A solo match shows the RS once at the end.
  Each segment leads with the row's `_odds` if present.
- `buttons()` (`:270-317`): first a "📋 All N" PRIMARY button (disabled and bracketed when on page 0).
  Then one button per match: SUCCESS 🇼 / DANGER 🇱 coloured from the **first** crew row's result, label n
  (bracketed and disabled when current). Rows of 5. At ≤24 matches all are shown (1+24=25). Above 24 it
  shows a 19-button window plus a 5th row with "◀ older"/"newer ▶" (`:309-315`).
- Board cache: `logs/rivals_scoreboards/<safe uid>.json` (`:335-356`). `pruneCache` (`:359-383`)
  deletes files with mtime older than 7 days. It runs only on session close.

### 4.19 Scoreboard embed (`RivalsScoreboard.java`)
- `splitTeams` (`:428-463`): our camp is the camp of the first tracked uid, else the winning camp, else 0.
  Each team is sorted Tank, then Damage, then Support (`roleRank` `:466-476`), and by kills descending
  within a role.
- `buildFrom` (`:363-421`): title `[Match n of N ·] 🟢 VICTORY|🔴 DEFEAT · mode · _map · XmYs`. The
  timestamp is the **played** time (`:389-396`). Field 1 is "🏆 Your team · expected <_team>", field 2 is
  the enemy team. The footer is `tracker.gg` or `rivalsmeta`, plus `_mode_name`, plus `replay <id>`.
- `playerRow` (`:530-573`): hero emoji, rank emoji by `level`, the name (bold if tracked), `` `K/D/A` ``,
  `· Nk dmg`, `· Nk heal` (only if >0), `· fb/sk`, MVP/SVP badge, then two spaces and the odds.
- `teamBlock` stops before exceeding 1024 chars (`:483-498`).

### 4.20 Emojis
`RivalsHeroEmoji` / `RivalsRankEmoji` lazily load their JSON once (volatile map, no reload). A missing or
broken file gives `Map.of()`, a WARN, and "" everywhere. Used: `tagFor(int)` (list, profile, board),
`forLevel`, `mvp`, `svp`. Unused: `tagFor(String)`, `forTier`, `forRankName`.

Regenerating:
- `gen_rivals_hero_emojis.py` (needs `DISCORD_BOT_TOKEN`, PIL, node + the scraper's `--roster`): deletes
  **every** `mr_*` app emoji (`:99-104`), uploads each icon padded to 128 px, and writes
  `{hero_id: tag, "name:<lower>": tag}`. One failed upload makes it `sys.exit` **without writing the
  mapping** (`:117-118`). The old emojis are already deleted by then, so the existing JSON then points
  at dead ids.
- `gen_rivals_rank_emojis.py`: same pattern for `rr_*` (prefix chosen so the hero script doesn't wipe
  them, `:11-12`). Tier icons are `rivalsmeta.com/images/DanIcon/img_rank_dan_01..09.png`. MVP/SVP are
  drawn with PIL (DejaVu Bold). Key layout: `tier:1-9`, `name:<tier>`, `level:1-21` (3 per tier for
  tiers 1-7), `level:22` Eternity, `level:23-25` OAA (`:162-168`), `mvp`, `svp`.

### 4.21 `scripts/scrape-rivalsmeta.js` (AI tool, not wired into Java)
Headless Playwright with `networkidle` (`:267`). It reads the season `<select>` and the bundle roster,
fetches `/api/heroes/stats?season=`, and reproduces the site's client-side math (`:24-31`, `:181-254`):
win rate excludes mirrors, pick rate uses Σ/6, ban rate uses Σ/2, then tier score and letter. The
defaults are `--rank Diamond+ --gamemode competitive` (`:101`), pinned by `CLAUDE.md:63-65`. It prints
JSON to stdout. Errors print `{"error"}` and exit 1.

## 5. State & persistence

| Store | Format | Writer / reader | Restart |
|---|---|---|---|
| `logs/rivals_session.json` | `{sessionId, messageId, channelId, open, page, windowStart, lastMatchMs, matches:[flat rows, each with match_uid/_player/_odds…]}` | `RivalsSessionPager.save/load` (`:391-460`). Regrouped by match_uid on load. `testMode` blocks saves | Survives, so old buttons keep working |
| `logs/rivals_scoreboards/<match_uid>.json` | The scraper's `--match` JSON plus `_odds{uid or name:x → render string, _team}`, `_map`, `_mode_name` | `cacheBoard` / `loadBoard` | Pruned after 7 days, on session close only |
| `logs/rivals_roster.json` | `[{name, uid, discordUserId?}]` | `RivalsRoster` (lazy load, saves on put/remove) | Survives |
| `logs/rivals_config.json` | `{channelId, livePosts, scoreboards}` | `RivalsConfig`. Lazy load. Env `RIVALS_TRACKER_CHANNEL_ID` is used only when the file has no channelId (`:102-113`) | Survives |
| `data/rivals_global_stats.json` | `{_comment, _how_to_use, fetched_at, source_timestamp, season, hero_games, matchup_games, heroes:{id:{name,strength,win_rate,matches,wins}}, matchups:{a:{b:{i,n}}}}`. Today: season 21, 56 heroes | The fetch script writes. `RivalsGlobalStats` and the chat AI read | Reloaded on refresh |
| `data/rivals_hero_emojis.json` | `{"<hero_id>": "<:mr_x:id>", "name:<lower>": …}` (108 keys today) | The gen script writes, `RivalsHeroEmoji` reads, and the fetch script reads it for names | Read once per JVM |
| `data/rivals_rank_emojis.json` | `tier:N`, `name:<tier>`, `level:1-25`, `mvp`, `svp` (45 keys) | The gen script / `RivalsRankEmoji` | Read once per JVM |
| `data/rivals_meta_cache.json` | `{fetched_at(ms), roster:[full bundle hero objects], map_table:{mapId:{MapName,ModeName,…}}, players:{uid:{fetched_at, name, teammates[], odds{ranked_matches, ranked_wins, total_matches, total_wins, matchups[], maps{}}}}}` | The scraper only, with a 24 h TTL. Gitignored | n/a (scraper-side) |

In-memory, not persisted: `nextRuns`/`nextRunDueMs`, `playersInGame`, `finalSweep*`, `lastCycleEndMs`,
`oddsCache*`. Thread-safety: almost everything runs on the single `SCHED` thread. Presence entry points
and `scheduleNext` synchronize on `RivalsMatchTracker.class`. `RivalsSessionPager` methods are static
`synchronized`, because button clicks arrive on JDA threads. `RivalsGlobalStats` maps are plain
`HashMap`s, cleared and refilled by `reload()` on a virtual thread while readers do unsynchronized
`getOrDefault`.

## 6. Timing & concurrency

- Live cadence `jitter(12)`: 7-18 min. Failure retry `jitter(20)`: 11-30. Inter-player spacing ≥3 min
  (defer 5-8). Presence nudges at 1/4/7 min. Squad nudge after a find at `jitter(3*slot)`.
- Deep sweep every 8th successful cycle (counted per player; it resets only on success).
- Session idle close 50 min after the last **detected** match (pager `lastMatchMs`, set at detection
  time, not play time).
- Closing refresh 32 min after the last presence stop. Finalise `1+3n+6` min later (16 min for 3
  players). Presence stops are already held 90 s by `PresenceDebounce`.
- Quiet hours 00:00-08:00 America/New_York, only when presence is not live. Deferral is to 8:00 + 0-45
  min.
- Scraper hard timeout 9 min per process. Each fresh match adds one more `--match` scraper run, serially,
  on the tracker thread.
- The global stats check runs every 6 h plus every cycle. Refresh after 5-7 days. Failure backoff 6 h.
- The scraper's rivalsmeta cache TTL is 24 h. The rivalsmeta Update cooldown is 30 min (scraper
  `:110`). The scraper waits up to 60 s, polling every 8 s, for a refresh.
- Discord limits: autocomplete about 3 s (served from memory), button ack 3 s (served from the disk
  cache), interaction hook 15 min (`profileNow` can queue behind a 9 min cycle).

## 7. External dependencies

- **tracker.gg** `https://api.tracker.gg/api/v2/marvel-rivals/standard` `/matches/ign/{ign}[?next=]`,
  `/matches/{match_uid}`. This requires **headed** Chromium via a top-level navigation. Headless and
  in-page fetch both get 403 (`scrape-rivalsmeta-player.js:49-58`). That means **xvfb-run** must be
  installed (it is at `/usr/bin/xvfb-run`, but `HOST_SETUP.md` does not mention it).
- **Playwright + Chromium** (node module `playwright`), **Node** with global `fetch`. **Python3 + PIL**
  for the emoji scripts.
- **Discord REST** (emoji scripts): `/oauth2/applications/@me`, `/applications/{id}/emojis`, with 429
  retry.
- Env vars: `RIVALS_TRACKER_CHANNEL_ID` (seed channel), `RIVALS_MATCH_SOURCE` (`tracker`|`rivalsmeta`),
  `RIVALS_XVFB_CHILD` (internal), `DISPLAY`, `PROJECT_DIR` (`AppPaths`), `DISCORD_BOT_TOKEN` (scripts),
  `AI_TOOLS_FULL` (presence crew, via `AiConfig`).

## 8. Invariants & gotchas

- **Dedup is by match_uid, never timestamp** (`RivalsMatchTracker.java:49-55`; scraper `:73-79`).
  rivalsmeta backfills out of order. match_uid, hero_id and map_id are byte-identical between tracker.gg
  and rivalsmeta (scraper `:20-25`). That is why the source swap needed no migration.
- **Presence-only**: an idle roster is never polled (`:57-71`, test `idleRosterIsNeverScheduledForPolling`).
  Only `AI_TOOLS_FULL` members count. A roster `discordUserId` is display-only (`:492-495`).
- **The closing refresh must exceed the 30 min site cooldown**: 32 min (`:110-122`). This is pinned by
  `RivalsPresenceTest.closingRefreshOutlastsTheSiteUpdateCooldown`. It now only matters on the rivalsmeta
  fallback, because tracker.gg has no cooldown.
- **One message per night**: post once, then edit, because editing never re-pings
  (`RivalsSessionPager.java:33-38`). The button math must never exceed 5 rows: ≤24 matches flat,
  otherwise 19 plus a shifter row (`:65-74`). Getting it wrong builds a 6-row message that Discord
  rejects.
- **Odds are computed at fetch time and baked into the cached board**, never at click time
  (`:943-945`).
- **Scraper stdout is JSON only**. All narration goes to stderr (scraper `:305-314`). A stray stdout
  line breaks the whole cycle.
- **Seen ids go over stdin, not argv** (`:1207-1209`). The argv-limit lesson matches the master_log
  E2BIG memory.
- The `rr_` prefix must stay distinct from `mr_`, because the hero script wipes all `mr_*`
  (`gen_rivals_rank_emojis.py:11-12`).
- tracker.gg rank labels are Roman ("Diamond III") and must be converted to "Diamond 3" (`trnRankLabel`).
  `RivalsRankEmoji.forRankName` strips a trailing `\d+`.
- tracker.gg round scores are indexed by `teamId`, not array position (test `round score is indexed by our
  teamId`).
- The `ai_NN` odds emoji is floored so it matches the decimal shown (`RivalsWinOdds.java:181-187`).
- User-pinned behaviour: `CLAUDE.md:63-65`, "default to `--gamemode competitive --rank "Diamond+"`,
  NOT "All Ranks"" for `scrape-rivalsmeta.js`. `CLAUDE.md:67-90`: "Do NOT web search" for matchups;
  read `data/rivals_global_stats.json`. No `// name (id), date: "..."` quoted-request comments exist in
  the rivals code.
- Tests must never touch live state. Seams: `RivalsMatchTracker.testMode` (timers booked, not executed,
  `:409-415`), `RivalsRoster.setForTest` (no disk, `:176-183`), `RivalsSessionPager.resetForTest/seedForTest`
  (sets `testMode`, blocks `save`), `*Emoji.setTagsForTest`.

## 9. Tests

- `RivalsMatchTrackerTest`: match lines (timestamp, round score, leaver, MVP/SVP, emoji fallback),
  summary (record, RS, playtime), `formatDuration`, profile description truncation, grouped list
  (squad merge, 13-row cap), `backfillRosterUids`, `updateLabel`, duo merge/win rate, `jitter`/`between`
  ranges, `colorFor`, and `markScoreboardPosted` (dead code, and it writes state, see §10).
- `RivalsPresenceTest`: the presence state machine in `testMode`: dedupe, last-out books the sweep, the
  sweep keeps it live, a rejoin cancels, an idle roster books nothing, a start books the whole roster.
- `RivalsSessionPagerTest`: crew merge, per-player RS, no page jump on merge, button styles/emoji/
  disabled current, id encode/parse, stale `selectPage`, windowing and the shifter row, empty session.
- `RivalsScoreboardTest`: split (tracked side vs winner fallback), row format, odds on the right for all
  12, name-keyed odds, MVP/SVP, heal visibility, role sort, played-time timestamp, fb/sk, `compact`,
  the 1024 cap, title/footer/map/source, defeat flip.
- `RivalsWinOddsTest`: `heroPick` (mirror = 50%, symmetry, null cases), legacy `estimate` (shrinkage,
  map/matchup caps, solo rank), `teamEstimate` (no form term, agreement with rows), render flooring,
  `meanRs`/`heroesOn`, logit/sigmoid. These run against the **live** `data/rivals_global_stats.json`
  (several are `assumeTrue(loaded)`).
- `RivalsGlobalStatsTest`: structural checks on the real data file (centred, antisymmetric, draft
  sums, counter averages, unknowns are 0).
- `scripts/test-rivals-scraper.js`: rank label/level round-trip, mode ids, `parseTrnMatch` field parity
  with rivalsmeta, score by teamId, map table priority, seen flag, QP drops ranked fields, unknown hero,
  `buildNameToUid`. **Not run by the Maven build or host-rebuild** (only manually).
- **Gaps**: no tests for `cycle()`, `runPlayer` gating (quiet hours, spacing, stop), `publishSession`,
  `closeSession`/`closeAfterSweep`, `computeOdds`, `fetchBoard`, `runScraper`, state load/save,
  `RivalsConfig`, `RivalsRoster.put/remove`, `RivalsCommandListener` (only `label` is package-private
  and untested), `parseMatch`/`fetchTrnMatchDetail`/`resolveMeta`, the global-stats fetch math or the
  emoji scripts.

