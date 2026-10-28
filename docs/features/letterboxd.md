# Letterboxd rating cards + ratings data file

## 1. Purpose

## 2. Files

| File | Role |
|---|---|
| `src/main/java/com/projects/letterboxd/LetterboxdTracker.java` | The whole feature in Java: scheduler, poll, selection, films-page fallback, ratings-file refresh + audit, card render subprocess, Discord post, webhook forward, state I/O. Static utility class (`LetterboxdTracker.java:65`). |
| `scripts/scrape-letterboxd.js` | Playwright scraper with three modes: `activity` (default), `films`, `details`. Rides out Cloudflare challenges. Prints one JSON line to stdout. |
| `scripts/render-card.js` | Puppeteer card renderer shared with the AI `%%CMD` card command (see [discord-tools.md](discord-tools.md)). Has a dedicated `letterboxd` template (`render-card.js:152`). Prints the temp PNG path to stdout. |
| `scripts/test-render-card.js` | `node --test` unit tests for render-card.js launch options and timeout ordering. Not wired into Maven or `host-rebuild.sh`, so you have to run it by hand. |
| `scripts/package.json` | Declares `playwright ^1.61.1` (scraper) and `puppeteer ^23.0.0` (renderer). |
| `src/test/java/com/projects/letterboxd/LetterboxdTrackerTest.java` | JUnit tests for parsing, selection, quiet hours, card payload, text fallback, plausibility guard, audit, films-page fallback and webhook body. |
| `logs/letterboxd_state.json` | Tracker state: activity high-water mark + per-slug last-announced rating. |
| `logs/letterboxd_films.json` | Scraper's film-details cache (poster/runtime/genres keyed by slug). |
| `CLAUDE.md:98-126` | Chat rules for answering movie questions from the data file. |
| `src/main/java/com/projects/Bot.java:107` | Startup wiring (`LetterboxdTracker.start(jda)`). |

## 3. Entry points

- **Startup**: `Bot.java:107` calls `LetterboxdTracker.start(jda)` after `jda.awaitReady()`,
  between `ApexSessionManager.start` and `LeagueMatchTracker.start`. `start` (`LetterboxdTracker.java:171`)
  stores the JDA, logs the cadence, and schedules the first `pollAndReschedule` 30s later (`:75`, `:177`).
- **Self-rescheduling poll**: `pollAndReschedule` (`:186`) runs every 120 ±20 min (`:73-74`, `:229-232`),
  deferring to 08:00 + 0-20 min jitter during quiet hours (`:198-211`).

## 4. Paths

### 4.1 Scheduling loop

1. `pollAndReschedule` (`:186-195`) calls `runOnce()`. Any exception is logged as
   "Letterboxd poll cycle failed" and the next delay falls back to `jitteredDelaySec()`. It always
   reschedules itself on `SCHED`, so a throw never stops the loop. An `Error`, however, is not caught.
2. `runOnce` (`:198-211`) takes `now` in `America/New_York` (`:80`). If `isQuietHour(hour)`
   (`:214-218`, 01:00 ≤ h < 08:00, wrap-safe), it returns `secondsUntilHour(now, 8)` (`:221-227`,
   rolls to tomorrow if 08:00 has passed) plus 0-1199s of jitter, and logs
   "quiet hours ... deferring N min". Otherwise it runs `poll()` and returns `jitteredDelaySec()`
   (6000-8400s).
3. Because a restart reschedules from scratch (30s initial delay), the nightly 03:00 reboot logs
   "tracker starting" followed 30s later by a quiet-hours deferral (seen in journal).

### 4.2 `poll()`: activity feed (primary)

`LetterboxdTracker.java:236-281`. The whole body is wrapped in `catch (Exception)` → "Letterboxd poll failed".

1. `loadState()` (`:1011-1030`): reads `logs/letterboxd_state.json`. If the file is missing or
   unreadable, it returns `State(null, {})` (an unreadable file logs a WARN). Null values in
   `seen` are skipped. v1 files (only `lastSeenGuid`) carry no `lastActivityId`, so they upgrade
   to "no baseline".
2. `scrapeActivity(username, state.lastActivityId())` (`:453-462`) runs
   `node scripts/scrape-letterboxd.js --user U --mode activity --with-details [--since ID]` through
   `runScraper` (4.6) and parses stdout with `parseEvents` (`:702-725`). `parseEvents` skips events
   with a missing or null `rating`, keeps order (the scraper emits oldest first), and copies
   `genres`. It throws on non-JSON stdout, which propagates to `poll()`'s catch.
3. Branches:
   - **Scraper failed** (`Optional.empty`, `:245-249`) → `announceFromFilmsPage(state)` (4.3).
   - **Zero events** (`:251-254`) → `announceFromFilmsPage(state)`. Since 2026-10 this is the
     normal case: the activity rows sit behind Turnstile (`scrape-letterboxd.js:51-54`,
     `LetterboxdTracker.java:308-317`). So every non-quiet poll now costs two scraper runs (activity
     + films page 1), not the "exactly one request" the comments at `:241-242` and
     `scrape-letterboxd.js:35-37` promise.
   - **No baseline** (`lastActivityId == null`, `:258-266`): it seeds `seen` with every event's
     slug→rating, saves `State(newestId, seeded)`, logs "first run, baseline set", and announces
     nothing.
   - **Has baseline**: `selectNewEvents(events, mark, seen)` (`:419-437`) keeps events whose
     numeric id is greater than the mark (`parseId` maps null or non-numeric ids to -1, `:439-445`)
     AND whose rating differs from the running `known` map. The map is a copy updated as it goes, so
     rate-3 → 4 → 4 in one feed yields two events (test `collapsesTwoRatingsOfTheSameFilmInOneFeed`).
     - **Nothing fresh** (`:270-275`): it saves `State(newestId, seen)` (advancing the mark), then
       still runs `announceFromFilmsPage(advanced)`.
     - **Fresh events** → `announce(fresh, newestId, state.seen())` (4.4).

### 4.3 `announceFromFilmsPage(state)`: films-page fallback

1. `runScraper(--user U --mode films --pages 1)` (no `--include-unrated`, so only rated films).
   - Failure → `refreshRatingsFile(false)` and return.
2. `parseFilms` (`:341-359`) turns the `films` array into bare `RatingEvent`s (activityId/at/poster/
   runtime null, genres empty) and skips unrated films or films without a slug. It throws on non-JSON
   (caught by `poll()`).
3. `selectFilmGaps(films, state.seen())` (`:365-375`) keeps films whose slug is not in `seen` or
   whose rating differs. Each one is inserted at index 0, so the result is oldest-added first.
   - Empty → logs "no new ratings since last check" and runs `refreshRatingsFile(false)`. (Every
     quiet poll in the journal ends with this line.)
4. Otherwise it logs "activity feed empty, N new rating(s) found on the films page" and runs
   `runScraper(--mode details --slugs a,b,...)` → `parseDetails` (`:378-392`), which maps slug to an
   object and swallows parse errors to `{}` with a WARN. Then `withDetails` (`:395-412`) copies
   poster/runtime/genres. A film with no details stays bare and still gets a card with a
   placeholder poster.
5. `announce(..., state.lastActivityId(), state.seen())`. The activity mark is passed through
   unchanged, and may be null. See Known issues: with no baseline, this path announces everything
   on page 1.

### 4.4 `announce(fresh, newestId, known)`

`:284-306`.

1. If `fresh.size() > 25` (`MAX_ANNOUNCE_PER_POLL`, `:82`), it keeps only the newest 25 (the tail)
   and logs a WARN. The dropped events are never posted, and they are not added to `seen` either.
2. For each event, oldest first: `post(e, seen.get(slug))`, where previous == null means a new
   rating and non-null means a re-rate. Then `seen.put(slug, rating)`, then
   `sleep(1200 ms)` (`:83`).
3. `saveState(State(newestId, seen))` runs only after the whole loop. A crash mid-loop re-posts
   the already-sent ones next poll.
4. Logs "announced N rating event(s), high-water X", then runs `refreshRatingsFile(true)`

### 4.5 `post(e, previous)`: render + Discord + webhook

`:837-882`.

1. Builds the text fallback (`formatRating` `:952-965` for new ratings, `formatRerate` `:968-984`
   for re-rates, with ↑/↓ and "was X/5") and a log label from `describe` (`:885-895`).
2. `renderCard(e, previous)` (`:781-828`):
   - The payload comes from `buildCardPayload` (`:738-769`): `template:"letterboxd"`,
     `color:"#00e054"`, title, optional `avatar_url`/`year`/`runtime`, `poster_url` and
     `image_url` (both set to the poster, which doubles as the blurred backdrop), `genres` (always
     an array), `stars` (`toStars` `:993-1003`), `rating` (`formatScore` `:987-990`, "4" not
     "4.0"), optional `rerate_from`, and `rated_at` = "rated "/"rerated " + `formatRatedAt(at)`,
     stripped. Films-page finds have no `at`, so the stamp is just "rated".
   - `formatRatedAt` (`:772-778`) formats as "MMM d 'at' h:mm a" in `ZoneId.systemDefault()` (the
     host is America/New_York). It returns "" on any parse failure or null.
   - `trackedAvatarUrl()` (`:1073-1093`) does a blocking `jda.retrieveUserById(...).complete()` on
     the first call, rewrites `.gif` to `.png`, appends `?size=128`, and caches the result for the
     life of the process. On failure it returns null and the card renders without an avatar.
   - Runs `node scripts/render-card.js '<json>'` with cwd `PROJECT_DIR`. Stdout is concatenated
     without newlines. Each stderr line is logged at WARN as "Letterboxd card render: ...".
   - `waitFor(120s)` (`RENDER_TIMEOUT_SEC`, `:94`). On timeout it runs `destroyForcibly`, logs a
     WARN, and returns empty. If the exit code is non-zero or the PNG path doesn't exist, it logs
     "card render produced nothing" and returns empty. Exceptions return empty.
3. **No card**: logs WARN "card FAILED for X after N ms - posting plain text instead". If the
   channel resolves, it runs `sendMessage(fallback).setSuppressEmbeds(true).queue(...)` and logs the
   outcome. Then `forwardToWebhook(fallback, null)`.
4. **Card**: it first calls `forwardToWebhook(link, png)`, synchronously, so the file still exists.
   Then it sends `channel.sendMessage(link).setSuppressEmbeds(true).setFiles(rating.png)` and
   deletes the PNG in both the success and failure callbacks. If there is no channel, the PNG is
   deleted immediately.
5. `getOutputChannel()` (`:1105-1114`): `jda.getTextChannelById(LETTERBOXD_CHANNEL_ID or
   is skipped. The webhook forward still runs.
6. `forwardToWebhook` (`:910-926`): a no-op unless `LETTERBOXD_WEBHOOK_URL` is set (it is not in
   `.env` today). It builds the body with `webhookBody` (`:929-947`): JSON with `content`,
   `username:"Letterboxd"` and `allowed_mentions.parse:[]`. With a PNG it adds `flags:4`
   (SUPPRESS_EMBEDS) and sends multipart `payload_json` + `files[0]`=rating.png. OkHttp uses 10s
   connect/read timeouts (`:138-141`). A non-2xx response logs a WARN, and exceptions log an ERROR.
   Neither is retried.

### 4.6 `runScraper(args)`

`:465-521`.

- `node scripts/scrape-letterboxd.js <args>`, cwd `PROJECT_DIR`, stdin closed. Stdout and stderr
  are read on virtual threads.
- `waitFor(300s)` (`:85`). On timeout: `destroyForcibly`, WARN, empty.
- Exit 0 with non-blank stderr: each stderr line is logged at INFO as "Letterboxd scraper: ...".
  These are the scraper's recovery notes ("cloudflare challenge cleared", "load attempt N failed
  ... retrying").
- Non-zero exit: WARN "scraper exited N - <stderr>", empty.
- `InterruptedException` re-interrupts and returns empty. Other exceptions log an ERROR and return empty.

### 4.7 `refreshRatingsFile(force)`: the data file

`:534-614`. It is called with `false` from every quiet poll (via 4.3) and with `true` after any
announce.

1. When not forced: return unless `ratingsFileIsStale()` (`:687-699`). The file counts as stale if
   it is missing, unparseable, or its `updated_at` is more than 7 days old (`:113`). Also return if
   the last failure was less than 12h ago (`REFRESH_FAILURE_BACKOFF`, `:119`; `lastRefreshFailure`
   is in-memory only).
2. Runs `runScraper(--mode films --all --include-unrated)`. If it is empty or blank, it sets
   `lastRefreshFailure` and returns.
3. Guards, each of which sets `lastRefreshFailure`, logs a WARN and keeps the old file:
   - the payload is not an object or has no `films` (`:550-554`);
   - `truncated:true` (`:556-560`). With `--all` the scraper's `maxPages` is Infinity, so this
     can't fire from the tracker;
   - `isPlausibleRefresh(scraped, previous)` (`:660-665`) is false. That covers 0 films, or fewer
     than 90% of the current `logged_films` (`existingLoggedCount` `:668-679`, which is -1 when the
     file is missing or unreadable, and then any positive count passes). The empty-scrape wipe
     guard was added after Sep 9 and Sep 16, when a Cloudflare page "replaced 449 logged films with
     an empty list" (`:655-659`).
4. Sorts by rating descending, with unrated (`ratingOf` = -1, `:682-685`) last and ties broken by
   case-insensitive title (`:574-579`). It counts `rated` (rating ≥ 0).
5. Writes `{user, profile, updated_at, logged_films, rated_films, _how_to_use, films}` with
   `GSON_KEEPING_NULLS` (`:135-136`), so unrated films keep `"rating": null`. This is a plain
   `Files.writeString`, not an atomic replace. It clears `lastRefreshFailure` and logs
   "ratings file refreshed, N logged / M rated".
6. `auditAgainstState(sorted, loadState().seen())` (`:623-633`) → `findUnannounced` (`:636-653`)
   lists rated films missing from `seen` or with a different rating. It logs INFO "audit OK" or WARN
   "audit found N rating(s) on the profile the bot never posted: ...". This is report-only and
   nothing gets posted.
7. Any `IOException`/`RuntimeException` (for example a film with no `title` in the comparator)
   sets `lastRefreshFailure` and logs an ERROR.

### 4.8 Scraper internals (`scripts/scrape-letterboxd.js`)

- **Browser** (`openBrowser` `:251-259`): `chromium.launch({channel:'chromium'})` with
  `--no-sandbox --disable-blink-features=AutomationControlled`. If that throws, it logs a note to
  stderr and falls back to the default headless shell, which the header says cannot pass Cloudflare
  (`:25-27`). `newPage` (`:261-274`) sets a fixed Chrome 127 UA, a 1440x900 viewport and en-US, and
  aborts image/font/media requests.
- **`load(page, url)`** (`:298-338`), the Cloudflare wait. It makes up to 3 attempts. Each one runs
  `goto` with `domcontentloaded` and a 45s timeout. Status 200 with no challenge (`isChallenge`
  `:277-282`: title "just a moment"/"attention required", or `#challenge-form`,
  `#cf-challenge-running`, `.cf-turnstile`) returns the content. 404 throws a fatal error. Anything
  else (403/503, or a 200 challenge) waits up to 30s for the challenge to clear AND for a real-page
  marker (`body.profile`, `body.film`, `section[data-activity-id]`, `li.griditem`,
  `.js-pagination-end`, JSON-LD). If it clears, it logs "cloudflare challenge cleared on URL (was
  HTTP N)" to stderr. Otherwise it records an error, logs "load attempt N failed ... retrying" and
  sleeps 5s × attempt. After 3 failures it throws. Its worst case is about 3×(45+30)+15s, which fits
  inside Java's 300s timeout for a single load but not for a multi-page walk.
- **Activity mode** (`:411-451`): loads `/<user>/activity/`, waits up to 20s for
  `section[data-activity-id]` or `.js-pagination-end` (it swallows a timeout), then runs
  `parseActivity` (`:138-160`). A row is kept only if it has both an `<a href="/film/slug/"
  class="target">` and a `rated-N` class. `rating = N/2`, `year:null`, and the link is built from
  the slug. `--since` drops ids ≤ mark (BigInt compare). If any events remain, it does year/link
  enrichment from films page 1 including unrated films (a failure logs "year enrichment skipped").
  `--with-details` → `attachDetails`. It reverses the list to oldest-first and prints
  `{user, mode, scrapedAt, events}`.
- **Films mode** (`scrapeFilms` `:341-379`): walks `/<user>/films/by/date/` (newest added first),
  waits up to 20s for `li.griditem`, and parses with `parseFilmGrid` (`:108-132`): it needs
  `data-item-slug` and `data-item-name`, uses `rated-N` for the rating (null when unrated, and the
  film is skipped unless `--include-unrated`), splits "Title (Year)" with `splitName` (`:96-105`),
  and takes the link from `data-item-link`. Slugs are deduped. **A page that parses zero films
  throws** "no films parsed on URL (blocked or layout changed)" (`:360-364`), which is the
  scraper-side half of the wipe guard. It follows `.paginate-nextprev a.next` in-session, because a
  cold `/page/N/` gets Cloudflared, with a 2.5s pause between pages. `truncated` is true only when a
  next link exists but `maxPages` was hit. Output: `{user, mode, scrapedAt, pages, truncated, films}`.
- **Details mode** (`:393-400`): `--slugs a,b` → `attachDetails` → prints
  `{user, mode, scrapedAt, films:[{slug, poster?, runtimeMinutes?, runtime?, genres?}]}`.
- **`attachDetails`** (`:230-249`): it uses the cache (`logs/letterboxd_films.json`, `:62`, plain
  `readFileSync`, `{}` on any error) when present. Otherwise it calls `fetchFilmDetails` (`:182-206`):
  load `/film/slug/`, read the `application/ld+json` script, strip only the CDATA wrapper markers
  (`:192-197`), and JSON.parse it to get `image`, `duration` (`parseIsoDuration` `:163-167` →
  `humanRuntime` `:170-175`, e.g. "1h 46m") and `genre`. It waits 1s between fetches. A failure
  logs "details failed for slug" and leaves that event bare. The cache is written only if
  something was fetched. Failures are never cached.
- **Exit**: any uncaught error → stderr "scrape-letterboxd failed: msg", exit 1 (`:455-458`).
  `browser.close()` runs in `finally`.

### 4.9 Renderer internals (`scripts/render-card.js`, letterboxd template)

- CLI arg `argv[2]` is the JSON payload. Under `require()` it is `{}` (`:8-11`).
- `buildHtml` (`:223-256`) fetches the poster (`poster_url || image_url`) and the avatar in
  parallel through `toBase64` (`:55-77`): `fetchUrl` with an 8s socket timeout and up to 5
  redirects, raced against a 10s wall clock (`IMAGE_FETCH_TIMEOUT_MS`, `:53`). It returns null for
  bodies under 500 bytes, non-`image/*` types or errors, logging to stderr (which Java logs at
  WARN). Because `image_url === poster_url`, the backdrop reuses the poster data and is not fetched
  twice (`:234`).
- `buildLetterboxd` (`:152-192`): poster image or a 🎬 placeholder, title + year (inline flow), at
  most 4 genre tags, runtime, a rule, then a rating row with the avatar, stars in accent colour,
  "X/5", and `↓/↑ was Y` when `rerate_from` is present (compared numerically, `:162-167`), plus
  `rated_at` bottom-right. Text is HTML-escaped. CSS is at `:469-619`: card width 600px, poster
  104×156, blurred and dimmed poster backdrop.
- Launch (`buildLaunchOpts` `:783-814`): headless, **`protocolTimeout: 20000`**, sandbox/dev-shm/GPU
  flags, no `--single-process`. `resolveExecPath` (`:760-781`) prefers puppeteer's bundled Chromium,
  then falls back to system paths.
- `main` (`:901-916`): up to 3 attempts (`MAX_ATTEMPTS`), each raced against
  `ATTEMPT_TIMEOUT_MS = 25000` by `attemptWithDeadline` (`:882-899`), which SIGKILLs `activeBrowser`
  when the deadline expires. `renderOnce` (`:857-878`) sets the viewport to 640 wide at 2x DPR, runs
  `setContent` with `waitUntil:'load'` and a 15s timeout, screenshots `.card` with
  `omitBackground` to `os.tmpdir()/card-<uuid>.png`, and closes the browser in `finally` via
  `closeBrowser` (`:841-853`), which falls back to SIGKILL after 5s.
- Watchdog (`:918-938`): `HARD_TIMEOUT_MS = 100000`, unref'd. On expiry it logs "Card render
  exceeded ...", SIGKILLs the active browser and exits 1. On success it writes the path to stdout
  and calls `process.exit(0)`. On failure it calls `process.exit(1)`.

## 5. State & persistence

- **`logs/letterboxd_state.json`**: `{version:2, username, lastActivityId, seen:{slug: rating}}`.
  It is written by `saveState` (`:1032-1046`, non-atomic, not null-preserving, so a null
  `lastActivityId` is dropped and reads back as null anyway) and read by `loadState` at the start
  of every poll and by the audit. `seen` holds every announced or seeded slug (227 entries, matching
  `rated_films`).
- **`logs/letterboxd_films.json`**: the scraper's details cache
  `{slug: {poster, runtimeMinutes, runtime, genres}}`. It is never evicted and is only written by
  the scraper.
- **Temp PNGs**: `os.tmpdir()/card-<uuid>.png`, deleted by `post()` after the Discord send.
- **In-memory**: `jda` (static, not volatile), `cachedAvatarUrl` (volatile, never invalidated),
  `lastRefreshFailure` (volatile, resets on restart, so the 12h backoff does not survive the nightly
  reboot). All of them are touched only from the single `letterboxd-tracker` thread, plus JDA
  callback threads that only delete files.
- **Restart**: state comes back from the files. The first poll is 30s after startup, or a deferral
  during quiet hours.

## 6. Timing & concurrency

- One daemon `ScheduledExecutorService` thread, `letterboxd-tracker` (`:143-148`). Everything,
  including scraper runs, renders, the 1.2s post spacing, the synchronous webhook POSTs and the
  blocking avatar `complete()`, runs serially on it, so polls never overlap.
- Cadence: first run at 30s, then 120 ±20 min, with quiet hours 01:00-08:00 America/New_York
  (deferral to 08:00 + 0-20 min).
- Timeouts, outermost first: scraper 300s (Java) > `load` 45s goto + 30s challenge wait, ×3; render
  120s (Java) > 100s watchdog > 3 × 25s attempts + 10s image fetch; `setContent` 15s; CDP
  `protocolTimeout` 20s; `closeBrowser` 5s; OkHttp 10s/10s.
- Backoff: ratings-file refresh gets 12h after any failure (non-forced only). Scraper loads use
  5s/10s between attempts and 2.5s between pages. Details fetches are 1s apart.
- Discord sends are `queue()`d (async). Several posts in one poll keep their order only because of
  the 1.2s sleep. JDA queues per channel, so order should hold either way.

## 7. External dependencies

- **Letterboxd** (letterboxd.com) behind Cloudflare: managed challenge (403, or a 200
  interstitial) on sorted and paginated views, and since 2026-10 Turnstile on
  `/ajax/activity-pagination/`, which leaves the activity feed empty.
- **Playwright** `chromium` channel (full build), plus **Puppeteer** with its bundled Chromium
  (`scripts/package.json`). Node is run as `node` from the service `PATH`.
- **Discord**: JDA for the channel post and the avatar lookup. Optional webhook via OkHttp.
- **Image CDNs** (a.ltrbxd.com posters, cdn.discordapp.com avatars), fetched by render-card.js.

## 8. Invariants & gotchas

- **Never go back to the release-date `/films/` page.** It made the tracker announce 3 of 220
  rated films in six weeks (`LetterboxdTracker.java:48-55`, `scrape-letterboxd.js:17-20`). The films
  fallback uses `/films/by/date/` (when added).
- **The scraper must keep `channel:'chromium'`.** The default headless shell never clears "Just a
  moment..." (`scrape-letterboxd.js:25-27`). Use `domcontentloaded`, never `networkidle`
  (`:28-29`). Follow the "next" link and never cold-load `/page/N/` (`:366`).
- **Never judge a load by status alone.** A challenge can come back as a 200, which is how two
  refreshes wrote "0 logged / 0 rated" (`scrape-letterboxd.js:284-297`).
- **The empty-scrape wipe guard is two layers**: the scraper throws on any zero-film page
  (`:360-364`), and Java refuses scrapes with 0 films, truncated walks, or a shrink of more than 10%
  (`LetterboxdTracker.java:655-665`).
- **Timeout ordering is load-bearing**: `protocolTimeout (20s) < ATTEMPT_TIMEOUT_MS (25s)`;
  `IMAGE_FETCH + 3×ATTEMPT (85s) < HARD_TIMEOUT_MS (100s) < Java backstop (120s)`. Both Java callers
  must keep 120s (`LetterboxdTracker.java:86-94`). `test-render-card.js` asserts this.
- **`"rating": null` must survive serialization** (`GSON_KEEPING_NULLS`, `:130-136`), because
  "logged but unrated" and "not seen" are different answers (`CLAUDE.md:116-118`).
- **Chat must read the file, never the channel**, and must match on `slug`, not title
  (`scary-movie-2000` vs `scary-movie-2026`, `CLAUDE.md:122-124`). Answering "top 3" off the channel
  missed both 5-star films (`CLAUDE.md:108-112`, `LetterboxdTracker.java:526-529`).
- **The first activity run seeds and never announces** back-history (`:258-266`).
- **A repeated event at the same rating is dropped**, because Letterboxd re-emits these (`:414-418`).
- **The card's PNG must be forwarded to the webhook before it is deleted.** That is why the
  webhook call is synchronous and happens before `sendMessage` (`:861-863`).
- **Animated avatars are flattened to PNG** (`:1085-1087`).
- **No em dashes in posted text** (test `usesNoEmDashesAnywhere`; server-wide style rule).
- See [discord-tools.md](discord-tools.md) for the other caller of render-card.js,
  [rivals.md](rivals.md) for the matching quiet-hours window and Playwright scraper pattern,
  [chat-routing.md](chat-routing.md) for how the CLAUDE.md rules reach the model,
  above.

## 9. Tests

`LetterboxdTrackerTest` (pure functions only, with no network, files or Discord):
- `parseEvents`: full payload with order preserved, a bare event, an empty or blank payload,
  null-rating rows skipped.
- `selectNewEvents`: high-water mark, an older release rated today, a re-rate, a same-rating repeat,
  no mutation of the caller's map, collapsing in-feed changes.
- `isQuietHour` boundaries and `secondsUntilHour` (same day and next day).
- `buildCardPayload`: new rating, re-rate, avatar present or absent, bare metadata, "rated" with no
  trailing space for films-page finds. Plus `formatRatedAt` (valid, invalid, null).
- `toStars`/`formatScore`/`formatRating`/`formatRerate`/`describe`, the missing-year case, and
  no em dashes.
- `isPlausibleRefresh` (0 vs 449, 0 vs -1, 72 vs 449 rejected; 450, 449 and 440 vs 449 and 440 vs
  -1 accepted).
- `findUnannounced` (new and re-rated gaps, unrated ignored, clean case).
- `parseFilms`/`selectFilmGaps`/`parseDetails`/`withDetails` (films-page fallback).
- `webhookBody` (multipart with a card, JSON without).

`scripts/test-render-card.js` (`node --test`): protocolTimeout < attempt, launch flags,
attempts + fetch < hard timeout, `attemptWithDeadline` rejects a hung launch, executablePath
handling, the hard timeout < 120s, and `closeBrowser` handling a clean close, a hung close (→ SIGKILL)
and no process.

**Gaps**: nothing covers `poll()`'s branch wiring (no-baseline seeding, fallback ordering),
`announce` capping, `refreshRatingsFile` (sorting, null preservation, backoff, staleness), the state
round-trip or v1 upgrade, `runScraper`/`renderCard` subprocess handling, `post()` fallback
behaviour, or anything in `scrape-letterboxd.js` (no tests for `parseActivity`, `parseFilmGrid`,
`splitName`, `load`, or CDATA stripping). `buildLetterboxd` HTML isn't tested. `test-render-card.js`
isn't run by any build step.

