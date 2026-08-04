#!/usr/bin/env node
/*
 * scrape-rivalsmeta-player.js
 *
 * Pulls a player's profile + recent match history for the Rivals tracker.
 *
 * ── TWO SOURCES, ONE OUTPUT SHAPE ─────────────────────────────────────────
 * MATCH HISTORY comes from tracker.gg (default). EVERYTHING ELSE - the hero
 * roster, the map table, the duo list, and the win-odds inputs (per-enemy-hero
 * matchups + per-map record) - still comes from rivalsmeta, unchanged.
 *
 * `match_uid` is BYTE-IDENTICAL across both sites (both carry the game's own
 * id), as are `hero_id` and `map_id`. So the seen-set in
 * logs/rivals_match_state.json, the hero roster, the map table and every emoji
 * lookup carry over with no migration. Verified field-by-field on four matches
 * present in both: hero, K/D/A, duration, result, round score, RS delta and
 * rank tier all agree.
 *
 * Flip back with `--match-source rivalsmeta` (or RIVALS_MATCH_SOURCE=rivalsmeta)
 * if/when the site is fixed. tracker.gg failures fall back to rivalsmeta
 * automatically, Update click included, so a bad day at TRN degrades instead of
 * going dark.
 *
 * ── rivalsmeta endpoints (Nuxt app, XHR/API interception, not HTML parsing) ─
 *     GET /api/player/{uid}                      full profile JSON, incl.
 *                                                match_history (last 20)
 *     GET /api/player-match-history/{uid}?skip=N&game_mode_id=0&hero_id=0&season=S
 *                                                paginated history, 20/page
 *     GET /api/update-player/{uid}               queue a server-side profile
 *                                                refresh (what the Update
 *                                                button fires). NOTE: this
 *                                                moved from /update-player/,
 *                                                which now hard-404s.
 *     GET /api/matches/{match_uid}               full 12-player scoreboard
 *
 * ── tracker.gg endpoints ──────────────────────────────────────────────────
 *     GET {TRN}/matches/ign/{ign}[?next=N]       match list, 25/page
 *     GET {TRN}/matches/{match_uid}              full 12-player scoreboard
 *     (TRN = https://api.tracker.gg/api/v2/marvel-rivals/standard)
 *
 * TRACKER.GG ACCESS IS FUSSY - this took the longest to work out:
 *   - curl / plain HTTP  -> 403, Tracker Network's own anti-scraper page
 *   - headless Playwright -> 403, same page (all headless variants tried)
 *   - fetch() from a page on tracker.gg to api.tracker.gg -> 403 (separate
 *     origin, the main site's Cloudflare clearance does not cover it)
 *   - HEADED Playwright navigating DIRECTLY to the api.tracker.gg URL -> 200,
 *     plain JSON in document.body.innerText. This is the only thing that works.
 * Headed needs an X display, so with no $DISPLAY this script re-execs itself
 * under `xvfb-run` (see ensureDisplay). If xvfb-run is missing it carries on
 * and simply falls back to rivalsmeta.
 *
 * CACHE (rivalsmeta): /api/player/{uid} is served `cache-control: public,
 *   max-age=180`. Polling it in-page after clicking Update re-reads the
 *   BROWSER's cached copy for a full 3 minutes, so the pre-click snapshot is
 *   what comes back. Every read goes through __api(), which appends a unique
 *   query string AND passes cache:'reload'.
 *
 * Update semantics (reverse-engineered from the UpdateBtn component):
 *   - client-side cooldown is 30 min, computed from player.last_update_request
 *   - last_history_update only advances when there was actually new data, so
 *     update:"timeout" USED to mean "already current". Since the ingest broke
 *     it also masks real staleness - hence "stale", emitted when the server
 *     accepts the request but last_update_request does not move.
 *
 * IMPORTANT - rivalsmeta backfills OUT OF ORDER. A match played at 19:36 can be
 * inserted after one played at 20:16, so a "newest timestamp" high-water mark
 * permanently orphans anything that lands underneath it. Paging is therefore
 * driven by SEEN MATCH IDS, never by timestamps: feed the caller's seen set in
 * on stdin (--seen-stdin) and we page back until an entire page is already
 * known, then stop. Every returned match is tagged {"seen": true|false}.
 * The tracker.gg path pages by exactly the same rule.
 *
 * Rank ladder (from the site bundle): new_level 1-3 Bronze, 4-6 Silver,
 * 7-9 Gold, 10-12 Platinum, 13-15 Diamond, 16-18 Grandmaster, 19-21 Celestial,
 * 22 Eternity, 23-25 One Above All. Division = 3 - ((level-1) % 3) for <= 21.
 *
 * Usage:
 *   node scrape-rivalsmeta-player.js --uid 1404174882 [--no-update] [--limit 20]
 *        [--seen-stdin] [--deep] [--wait-secs 60] [--poll-secs 8] [--pretty]
 *        [--match-source tracker|rivalsmeta]
 *   node scrape-rivalsmeta-player.js --roster        # hero roster + icon URLs
 *   node scrape-rivalsmeta-player.js --uid X --teammates   # duo list only
 *
 * Output (stdout): JSON
 *   { uid, name, match_source: "tracker|rivalsmeta",
 *     update: "refreshed|on_cooldown|timeout|stale|declined|skipped|tracker",
 *     last_history_update, pages_fetched, stopped_on: "all-seen|cap|exhausted",
 *     teammates: [ { uid, name, matches, wins } ],
 *     matches: [ { match_uid, seen, timestamp, season, game_mode_id, mode, map,
 *     mode_name, duration_secs, hero_id, hero, role, result: "W|L|D",
 *     kills, deaths, assists, kda, mvp, svp, escaped,
 *     score_self, score_enemy, rs_delta, rs_total, rank } ] }
 * Errors: {"error": ...} on stderr, exit 1.
 */

const { chromium } = require('playwright');
const fs = require('fs');
const path = require('path');

const BASE = 'https://rivalsmeta.com';
const TRN = 'https://api.tracker.gg/api/v2/marvel-rivals/standard';
const UPDATE_COOLDOWN_SECS = 30 * 60;
/** Hard cap on matches pulled in one run - protects the 1GB host. */
const PAGE_CAP = 100;
/** tracker.gg returns 25 per page; cap the paging so a bad seen-set can't spin. */
const TRN_MAX_PAGES = 6;

const MODE_NAMES = {
  1: 'Quick Play',
  2: 'Competitive',
  3: 'Custom',
  4: 'Arcade',
  5: 'Tutorial',
  6: 'Practice',
  7: 'Practice vs AI',
  9: 'Tournament',
  10: 'Tournament',
};

/**
 * tracker.gg mode slug -> rivalsmeta game_mode_id. The ids matter: the Java
 * tracker never announces 1/5/6/7 (Quick Play, Tutorial, Practice, vs AI).
 * Unknown slugs map to 0 so they stay visible rather than being silently
 * swallowed by a wrong guess.
 */
const TRN_MODE_IDS = {
  'quick-match': 1,
  quickmatch: 1,
  'quick-play': 1,
  quickplay: 1,
  competitive: 2,
  custom: 3,
  arcade: 4,
  event: 4,
  '18v18-annihilation': 4,
  tutorial: 5,
  practice: 6,
  'practice-vs-ai': 7,
  tournament: 9,
};

const RANK_TIERS = ['Bronze', 'Silver', 'Gold', 'Platinum', 'Diamond', 'Grandmaster', 'Celestial'];

const HERO_CLASS = { 1: 'Vanguard', 2: 'Duelist', 3: 'Strategist' };

function rankFromLevel(level) {
  const lv = Number(level);
  if (!lv || lv < 1) return null;
  if (lv <= 21) {
    const tier = RANK_TIERS[Math.floor((lv - 1) / 3)];
    const div = 3 - ((lv - 1) % 3);
    return `${tier} ${div}`;
  }
  if (lv === 22) return 'Eternity';
  if (lv <= 25) return 'One Above All';
  return null;
}

const ROMAN_DIV = { i: 1, ii: 2, iii: 3 };

/**
 * tracker.gg writes divisions in Roman numerals ("Diamond III"); rivalsmeta and
 * every downstream emoji lookup expect "Diamond 3". RivalsRankEmoji strips a
 * trailing \d+ to find the tier, so "III" would leave it with "diamond iii" and
 * no emoji at all.
 */
function trnRankLabel(tierName) {
  if (!tierName) return null;
  const s = String(tierName).trim();
  const m = /^(.*?)\s+(i{1,3})$/i.exec(s);
  if (!m) return s;
  return `${m[1]} ${ROMAN_DIV[m[2].toLowerCase()]}`;
}

/** Inverse of rankFromLevel: "Diamond III" -> 13. Null when unrecognised. */
function trnLevelFromTier(tierName) {
  const label = trnRankLabel(tierName);
  if (!label) return null;
  if (/^eternity$/i.test(label)) return 22;
  if (/^one above all$/i.test(label)) return 23;
  const m = /^(.*?)\s+([123])$/.exec(label);
  if (!m) return null;
  const idx = RANK_TIERS.findIndex((t) => t.toLowerCase() === m[1].toLowerCase());
  if (idx < 0) return null;
  return idx * 3 + (3 - Number(m[2])) + 1;
}

function parseArgs(argv) {
  const out = {
    uid: null, update: true, limit: 20, seenStdin: false, deep: false,
    waitSecs: 60, pollSecs: 8, pretty: false, roster: false, teammates: false,
    match: null,
    matchSource: (process.env.RIVALS_MATCH_SOURCE || 'tracker').toLowerCase(),
  };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    const next = () => argv[++i];
    switch (a) {
      case '--uid': case '-u': out.uid = next(); break;
      case '--no-update': out.update = false; break;
      case '--limit': case '-l': out.limit = parseInt(next(), 10); break;
      case '--seen-stdin': out.seenStdin = true; break;
      case '--deep': out.deep = true; break;
      case '--wait-secs': out.waitSecs = parseInt(next(), 10); break;
      case '--poll-secs': out.pollSecs = parseInt(next(), 10); break;
      case '--pretty': case '-p': out.pretty = true; break;
      case '--roster': out.roster = true; break;
      case '--teammates': out.teammates = true; break;
      case '--match': out.match = next(); break;
      case '--match-source': out.matchSource = String(next() || '').toLowerCase(); break;
      case '--help': out.help = true; break;
      default:
        if (a.startsWith('--')) { console.error(`Unknown flag: ${a}`); process.exit(2); }
    }
  }
  if (out.matchSource !== 'rivalsmeta') out.matchSource = 'tracker';
  return out;
}

function printHelp() {
  console.log(`Pull a player profile + match history for the Rivals tracker.
Match history comes from tracker.gg; roster/maps/duos/win-odds come from rivalsmeta.

Usage:
  node scrape-rivalsmeta-player.js --uid <uid> [options]
  node scrape-rivalsmeta-player.js --roster

Options:
  --uid, -u <uid>      rivalsmeta player UID (numeric, from the profile URL)
  --match-source <s>   'tracker' (default) or 'rivalsmeta'. tracker.gg failures
                       fall back to rivalsmeta automatically either way.
                       Env: RIVALS_MATCH_SOURCE
  --no-update          Skip clicking rivalsmeta's Update button (only used on
                       the rivalsmeta path; the tracker path never clicks it)
  --limit, -l <n>      Max matches to output when not in seen mode (default 20)
  --seen-stdin         Read already-seen match_uids (one per line) from stdin and
                       page back until a whole page is already known. This is how
                       the tracker avoids losing out-of-order backfilled matches.
  --deep               Sweep the full ${PAGE_CAP}-match window even if an early page is
                       all-seen - catches matches the site inserted late
  --wait-secs <n>      Max seconds to wait for a rivalsmeta refresh to land
                       (default 60)
  --poll-secs <n>      Seconds between refresh polls (default 8)
  --teammates          Output only the duo list (uid/name/matches/wins)
  --match <match_uid>  Output the full 12-player scoreboard for one match
                       (damage/heal/accuracy/rank). Tries tracker.gg first, then
                       rivalsmeta - rivalsmeta 404s on matches it never ingested.
  --pretty, -p         Pretty-print the JSON output
  --roster             Print the hero roster [{hero_id,name,role,class,icon_url}]
  --help               Show this help`);
}

const sleep = (ms) => new Promise((res) => setTimeout(res, ms));

// ── rivalsmeta cache ────────────────────────────────────────────────────────
//
// rivalsmeta is loaded ONLY for slow-moving reference data now: the hero
// roster, the map table, and each player's IGN / duo list / odds block. None of
// it changes between matches - the roster and map table change on patches, the
// duo list when you play with someone new - yet it was being re-scraped every
// cycle, from a site that currently times out roughly 40% of the time and takes
// 60-90s when it does answer. That made a static hero list the single biggest
// cost and the only failure source in the whole tracker.
//
// So it is cached on disk for a day, like data/rivals_global_stats.json. On a
// hit the tracker never touches rivalsmeta at all: it goes straight to
// tracker.gg and a cycle costs one page load instead of two.
const CACHE_FILE = path.join(__dirname, '..', 'data', 'rivals_meta_cache.json');
const CACHE_TTL_MS = 24 * 60 * 60 * 1000;

function loadCache() {
  try {
    const c = JSON.parse(fs.readFileSync(CACHE_FILE, 'utf8'));
    return c && typeof c === 'object' ? c : {};
  } catch (e) {
    return {};
  }
}

function saveCache(cache) {
  try {
    fs.mkdirSync(path.dirname(CACHE_FILE), { recursive: true });
    // Write-then-rename: a half-written cache read by a concurrent cycle would
    // look like a corrupt one and force everybody back onto the live site.
    const tmp = CACHE_FILE + '.tmp';
    fs.writeFileSync(tmp, JSON.stringify(cache, null, 2));
    fs.renameSync(tmp, CACHE_FILE);
  } catch (e) {
    log(`cache write failed (${e.message}) - continuing`);
  }
}

const cacheFresh = (ts) => typeof ts === 'number' && Date.now() - ts < CACHE_TTL_MS;
const cacheAgeH = (ts) => ((Date.now() - ts) / 3600000).toFixed(1);

const START_MS = Date.now();
/**
 * Progress logging. ALWAYS stderr, never stdout - stdout is the JSON payload
 * the Java tracker parses, and a stray line there breaks the whole cycle.
 * RivalsMatchTracker logs these back out, so this is what you read when a cycle
 * looks wrong.
 */
function log(msg) {
  const t = ((Date.now() - START_MS) / 1000).toFixed(1);
  process.stderr.write(`[scraper +${t}s] ${msg}\n`);
}

/**
 * tracker.gg needs a HEADED browser, which needs an X display. On the bare
 * host there isn't one, so re-exec under xvfb-run (a virtual framebuffer).
 * Returns false if it could not - the caller then just runs on, and the
 * tracker.gg path will fail over to rivalsmeta.
 */
function ensureDisplay() {
  if (process.env.DISPLAY || process.env.RIVALS_XVFB_CHILD) return true;
  const { spawnSync } = require('child_process');
  const r = spawnSync('xvfb-run',
    ['-a', '--server-args=-screen 0 1280x800x24',
      process.execPath, __filename, ...process.argv.slice(2)],
    { stdio: 'inherit', env: { ...process.env, RIVALS_XVFB_CHILD: '1' } });
  if (r.error) return false; // xvfb-run not installed - carry on without it
  process.exit(r.status == null ? 1 : r.status);
  return true; // unreachable
}

/** Reads newline-separated match_uids from stdin. Empty set if nothing piped. */
function readSeenFromStdin() {
  return new Promise((resolve) => {
    if (process.stdin.isTTY) { resolve([]); return; }
    let buf = '';
    process.stdin.setEncoding('utf8');
    process.stdin.on('data', (d) => { buf += d; });
    process.stdin.on('end', () => {
      resolve(buf.split('\n').map((s) => s.trim()).filter(Boolean));
    });
    process.stdin.on('error', () => resolve([]));
  });
}

// In-page helpers reused across evaluate() calls. Serialized into the page, so
// they must be self-contained.
const PAGE_HELPERS = `
  // Bypass the 180s cache-control on /api/*: unique query string + reload.
  async function __api(path) {
    const sep = path.includes('?') ? '&' : '?';
    const r = await fetch(path + sep + '_=' + Date.now() + '_' + Math.random(),
      { cache: 'reload' });
    if (!r.ok) throw new Error('fetch failed ' + r.status + ' for ' + path);
    return await r.json();
  }
  // Extract a JSON.parse(\`...\`) call expression from minified source by
  // balancing parens (same technique as scrape-rivalsmeta.js), then eval it.
  function __extractParseCall(t, i) {
    const p = t.lastIndexOf('JSON.parse(', i);
    if (p < 0) return null;
    let depth = 0;
    for (let k = p + 'JSON.parse'.length; k < t.length; k++) {
      if (t[k] === '(') depth++;
      else if (t[k] === ')') { depth--; if (depth === 0) return t.slice(p, k + 1); }
    }
    return null;
  }
  // From an index inside an object literal, walk outward to the outermost
  // enclosing brace whose preceding char is '=' (i.e. \`const a={...}\`), then
  // brace-balance forward to capture the full literal.
  function __extractObjectLiteral(t, i) {
    let balance = 0, start = -1;
    for (let k = i; k >= 0; k--) {
      const c = t[k];
      if (c === '}') balance++;
      else if (c === '{') {
        if (balance > 0) { balance--; continue; }
        // unmatched opener enclosing i - outermost if assigned via '='
        let j = k - 1;
        while (j >= 0 && /\\s/.test(t[j])) j--;
        if (t[j] === '=') { start = k; break; }
      }
    }
    if (start < 0) return null;
    let depth = 0;
    for (let k = start; k < t.length; k++) {
      if (t[k] === '{') depth++;
      else if (t[k] === '}') { depth--; if (depth === 0) return t.slice(start, k + 1); }
    }
    return null;
  }
  async function __bundleTexts() {
    const urls = performance.getEntriesByType('resource')
      .map(e => e.name).filter(u => u.endsWith('.js') && u.includes('rivalsmeta'));
    const texts = [];
    for (const u of urls) {
      try { texts.push(await (await fetch(u)).text()); } catch (e) { /* skip */ }
    }
    return texts;
  }
`;

/**
 * Cache-bypassing profile read. Retries transient failures (rivalsmeta
 * occasionally 504s) with backoff.
 */
async function fetchPlayerPayload(page, uid, attempts = 3) {
  let lastErr;
  for (let i = 0; i < attempts; i++) {
    if (i > 0) await sleep(5000 * i);
    try {
      return await page.evaluate(`(async () => {
        ${PAGE_HELPERS}
        const id = ${JSON.stringify(String(uid))};
        try {
          return await __api('/api/player/' + encodeURIComponent(id));
        } catch (e) {
          if (String(e.message).includes('404')) return { __notFound: true };
          throw e;
        }
      })()`);
    } catch (e) {
      lastErr = e;
    }
  }
  throw lastErr;
}

async function extractRoster(page) {
  return page.evaluate(`(async () => {
    ${PAGE_HELPERS}
    for (const t of await __bundleTexts()) {
      const i = t.indexOf('[{"hero_id":');
      if (i < 0) continue;
      const call = __extractParseCall(t, i);
      if (!call) continue;
      try {
        const arr = (0, eval)(call);
        if (Array.isArray(arr) && arr.length) return arr;
      } catch (e) { /* keep scanning */ }
    }
    return null;
  })()`);
}

async function extractMapTable(page) {
  return page.evaluate(`(async () => {
    ${PAGE_HELPERS}
    for (const t of await __bundleTexts()) {
      let from = 0;
      for (let n = 0; n < 5; n++) { // a bundle may mention MapName outside the table
        const i = t.indexOf('MapName', from);
        if (i < 0) break;
        from = i + 1;
        const lit = __extractObjectLiteral(t, i);
        if (!lit) continue;
        try {
          const obj = (0, eval)('(' + lit + ')');
          if (obj && typeof obj === 'object'
              && Object.values(obj).some(v => v && typeof v === 'object' && 'MapName' in v)) {
            return obj;
          }
        } catch (e) { /* keep scanning */ }
      }
    }
    return null;
  })()`);
}

// Click rivalsmeta's Update button and wait for the /update-player/ response.
// Returns "queued" | "declined" | "missing".
async function clickUpdate(page) {
  const btn = page.locator('.update-btn button');
  if (await btn.count() === 0) return 'missing';
  try {
    const respPromise = page.waitForResponse(
      (r) => r.url().includes('/update-player/'), { timeout: 30000 });
    await btn.first().click();
    const resp = await respPromise;
    let body = null;
    try { body = await resp.json(); } catch (e) { /* non-JSON */ }
    if (body && body.status === 'success') return 'queued';
    return 'declined';
  } catch (e) {
    return 'declined';
  }
}

function num(v) {
  const n = Number(v);
  return Number.isFinite(n) ? n : 0;
}

function parseMatch(raw, playerId, roster, mapTable, seenSet) {
  const mp = raw.match_player || {};
  const ph = mp.player_hero || {};
  const dyn = mp.dynamic_fields || {};
  const modeId = num(raw.game_mode_id);
  const heroId = num(ph.hero_id != null ? ph.hero_id : mp.hero_id);
  const hero = roster.get(heroId) || null;
  const mapInfo = (mapTable && mapTable[raw.match_map_id]) || null;

  const kills = num(mp.k != null ? mp.k : mp.kills);
  const deaths = num(mp.d != null ? mp.d : mp.deaths);
  const assists = num(mp.a != null ? mp.a : mp.assists);
  const kda = deaths > 0 ? (kills + assists) / deaths : kills + assists;

  let result = 'D';
  if (num(mp.is_win) === 1) result = 'W';
  else if (mp.is_win != null && num(mp.is_win) === 0) result = 'L';

  // Round score lives on the match's own dynamic_fields, keyed by camp side.
  const scoreInfo = (raw.dynamic_fields && raw.dynamic_fields.score_info) || null;
  let scoreSelf = null;
  let scoreEnemy = null;
  if (scoreInfo && mp.camp != null) {
    const mine = String(mp.camp);
    const other = Object.keys(scoreInfo).find((k) => k !== mine);
    if (scoreInfo[mine] != null) scoreSelf = num(scoreInfo[mine]);
    if (other != null && scoreInfo[other] != null) scoreEnemy = num(scoreInfo[other]);
  }

  const comp = modeId === 2;
  const rsDelta = comp && dyn.add_score != null ? Math.round(num(dyn.add_score)) : null;
  const rsTotal = comp && dyn.new_score != null ? Math.round(num(dyn.new_score)) : null;
  const rank = comp ? rankFromLevel(dyn.new_level != null ? dyn.new_level : dyn.level) : null;

  const pid = playerId != null ? String(playerId) : null;
  const matchUid = String(raw.match_uid || '');
  return {
    match_uid: matchUid,
    seen: seenSet ? seenSet.has(matchUid) : false,
    timestamp: num(raw.match_time_stamp),
    season: raw.match_season != null ? String(raw.match_season) : null,
    game_mode_id: modeId,
    mode: MODE_NAMES[modeId] || ('Mode ' + modeId),
    map_id: raw.match_map_id != null ? String(raw.match_map_id) : null,
    map: mapInfo ? mapInfo.MapName || null : null,
    mode_name: mapInfo ? mapInfo.ModeName || null : null,
    duration_secs: Math.round(num(raw.match_play_duration)),
    hero_id: heroId,
    hero: hero ? hero.name : ('#' + heroId),
    role: hero ? hero.role : null,
    result,
    kills,
    deaths,
    assists,
    kda: +kda.toFixed(1),
    mvp: pid != null && String(raw.mvp_uid) === pid,
    svp: pid != null && String(raw.svp_uid) === pid,
    escaped: mp.has_escaped === true,
    score_self: scoreSelf,
    score_enemy: scoreEnemy,
    rs_delta: rsDelta,
    rs_total: rsTotal,
    rank,
  };
}

// ── tracker.gg ──────────────────────────────────────────────────────────────

/**
 * One tracker.gg API read. MUST be a top-level navigation in a HEADED browser -
 * an in-page fetch() to api.tracker.gg is always 403, and every headless
 * variant is blocked outright. The JSON arrives as the document body.
 */
async function trnGet(page, path) {
  let resp;
  try {
    resp = await page.goto(TRN + path, { waitUntil: 'domcontentloaded', timeout: 60000 });
  } catch (e) {
    throw new Error(`tracker.gg navigation failed for ${path}: ${String(e.message).split('\n')[0]}`);
  }
  const status = resp ? resp.status() : 0;
  const txt = await page.evaluate(() => document.body.innerText);
  if (status !== 200) {
    throw new Error(`tracker.gg ${status} for ${path}: ${txt.replace(/\s+/g, ' ').slice(0, 120)}`);
  }
  try {
    return JSON.parse(txt);
  } catch (e) {
    throw new Error(`tracker.gg returned non-JSON for ${path}`);
  }
}

/** A headed browser + page pointed at tracker.gg. Caller closes the browser. */
async function openTrnBrowser() {
  const browser = await chromium.launch({ headless: false, channel: 'chromium' });
  const ctx = await browser.newContext({
    viewport: { width: 1280, height: 800 },
    locale: 'en-US',
    timezoneId: 'America/New_York',
  });
  return { browser, page: await ctx.newPage() };
}

/**
 * tracker.gg match row -> the exact shape parseMatch() emits, so nothing
 * downstream can tell the difference. hero_id / map_id / match_uid are the
 * game's own ids and are identical on both sites, so the rivalsmeta roster and
 * map table resolve tracker.gg rows directly.
 */
function parseTrnMatch(raw, roster, mapTable, seenSet) {
  const attrs = raw.attributes || {};
  const meta = raw.metadata || {};
  const segs = Array.isArray(raw.segments) ? raw.segments : [];
  const seg = segs.find((s) => s.type === 'overview') || segs[0] || {};
  const sm = seg.metadata || {};
  const st = seg.stats || {};
  const sv = (k) => (st[k] && st[k].value != null ? num(st[k].value) : null);

  const matchUid = String(attrs.id || '');
  const modeKey = String(attrs.mode || '').toLowerCase();
  const modeId = TRN_MODE_IDS[modeKey] != null ? TRN_MODE_IDS[modeKey] : 0;

  // heroes[] is ordered by play time, so [0] is the match's primary hero -
  // verified against rivalsmeta on four overlapping matches.
  const heroes = Array.isArray(sm.heroes) ? sm.heroes : [];
  const heroId = num(heroes.length ? heroes[0].heroId : 0);
  const hero = roster.get(heroId) || null;

  const mapId = attrs.mapId != null ? String(attrs.mapId) : null;
  const mapInfo = (mapTable && mapId && mapTable[mapId]) || null;

  const kills = num(sv('kills'));
  const deaths = num(sv('deaths'));
  const assists = num(sv('assists'));
  const kda = deaths > 0 ? (kills + assists) / deaths : kills + assists;

  const res = String(sm.result || '').toLowerCase();
  const result = res === 'win' ? 'W' : (res === 'loss' || res === 'lose' ? 'L' : 'D');

  // metadata.scores is indexed by teamId, and ours is on the segment.
  const scores = Array.isArray(meta.scores) ? meta.scores : null;
  let scoreSelf = null;
  let scoreEnemy = null;
  if (scores && sm.teamId != null) {
    const mine = num(sm.teamId);
    if (scores[mine] != null) scoreSelf = num(scores[mine]);
    if (scores[1 - mine] != null) scoreEnemy = num(scores[1 - mine]);
  }

  const comp = modeId === 2;
  const rankedMeta = (st.ranked && st.ranked.metadata) || {};
  const ts = meta.timestamp ? Math.floor(new Date(meta.timestamp).getTime() / 1000) : 0;

  return {
    match_uid: matchUid,
    seen: seenSet ? seenSet.has(matchUid) : false,
    timestamp: ts,
    // TRN does not stamp a season on a match row. Nothing downstream reads it;
    // it only ever drove rivalsmeta's own history query.
    season: null,
    game_mode_id: modeId,
    mode: MODE_NAMES[modeId] || meta.modeName || ('Mode ' + modeId),
    map_id: mapId,
    map: (mapInfo && mapInfo.MapName) || meta.mapName || null,
    mode_name: (mapInfo && mapInfo.ModeName) || meta.mapModeName || null,
    duration_secs: Math.round(num(meta.duration)),
    hero_id: heroId,
    hero: hero ? hero.name : (heroes.length ? heroes[0].name : '#' + heroId),
    role: hero ? hero.role : null,
    result,
    kills,
    deaths,
    assists,
    kda: +kda.toFixed(1),
    mvp: sm.isMvp === true,
    svp: sm.isSvp === true,
    escaped: false, // not exposed by tracker.gg
    score_self: scoreSelf,
    score_enemy: scoreEnemy,
    rs_delta: comp && sv('rankedDelta') != null ? Math.round(sv('rankedDelta')) : null,
    rs_total: comp && sv('ranked') != null ? Math.round(sv('ranked')) : null,
    rank: comp ? trnRankLabel(rankedMeta.tierName) : null,
  };
}

/**
 * tracker.gg match list. ONE PAGE unless --deep.
 *
 * The rivalsmeta path pages back until a whole page is already seen, because
 * rivalsmeta backfills out of order and a match can land underneath ones we
 * already have. That rule is pointless here for the normal cycle: page 1 is 25
 * matches, the crew plays well under 25 games a day, and the Java side refuses
 * to announce anything older than ANNOUNCE_MAX_AGE_HOURS (48) anyway. So every
 * match a deeper page could reveal is one that would be folded in silently -
 * three extra navigations to discover nothing announceable.
 *
 * --deep still sweeps (up to TRN_MAX_PAGES) - that is the periodic safety net
 * for anything genuinely inserted late, and it is where paging earns its keep.
 */
async function fetchTrnUntilSeen(page, ign, seenSet, deep) {
  const rows = [];
  let next = null;
  let pages = 0;
  let stoppedOn = 'exhausted';
  const maxPages = deep ? TRN_MAX_PAGES : 1;
  while (rows.length < PAGE_CAP && pages < maxPages) {
    const path = `/matches/ign/${encodeURIComponent(ign)}`
      + (next != null ? `?next=${encodeURIComponent(next)}` : '');
    const body = await trnGet(page, path);
    const data = (body && body.data) || {};
    const list = Array.isArray(data.matches) ? data.matches : [];
    if (!list.length) { stoppedOn = 'exhausted'; break; }
    rows.push(...list);
    pages++;
    const unseen = list.filter((m) => !seenSet.has(String((m.attributes || {}).id))).length;
    log(`tracker.gg page ${pages}: ${list.length} match(es), ${unseen} unseen`);
    if (pages >= maxPages) { stoppedOn = deep ? 'cap' : 'page-1'; break; }
    if (unseen === 0) { stoppedOn = 'all-seen'; break; }
    if (rows.length >= PAGE_CAP) { stoppedOn = 'cap'; break; }
    next = (data.metadata || {}).next;
    if (next == null) { stoppedOn = 'exhausted'; break; }
    await sleep(1200); // be polite; TRN blocks hard
  }
  return { rows: rows.slice(0, PAGE_CAP), pages, stoppedOn };
}

/**
 * 12-player scoreboard from tracker.gg, shaped exactly like fetchMatchDetail().
 *
 * `nameToUid` maps lowercased IGN -> rivalsmeta numeric uid: TRN identifies
 * players by an opaque accountId GUID, but the Java scoreboard highlights
 * tracked players by rivalsmeta uid. The map is built from the requesting
 * player plus their rivalsmeta duo list, which is exactly the set of crew
 * members who can show up in the same match.
 */
async function fetchTrnMatchDetail(page, matchUid, roster, nameToUid) {
  const body = await trnGet(page, '/matches/' + encodeURIComponent(matchUid));
  const data = (body && body.data) || null;
  if (!data) return null;
  const meta = data.metadata || {};
  const segs = Array.isArray(data.segments) ? data.segments : [];
  const playerSegs = segs.filter((s) => s.type === 'player');
  if (!playerSegs.length) return null;

  // Per-hero rows (mid-match swaps), grouped by the player they belong to.
  const heroesByAccount = new Map();
  for (const h of segs.filter((s) => s.type === 'hero')) {
    const acct = String((h.attributes || {}).accountId || '');
    if (!heroesByAccount.has(acct)) heroesByAccount.set(acct, []);
    const hs = h.stats || {};
    const hv = (k) => (hs[k] && hs[k].value != null ? num(hs[k].value) : 0);
    const hid = num((h.attributes || {}).heroId);
    heroesByAccount.get(acct).push({
      hero_id: hid,
      hero: (roster.get(hid) || {}).name || (h.metadata || {}).name || ('#' + hid),
      play_time: Math.round(hv('timePlayed')),
      kills: hv('kills'),
      deaths: hv('deaths'),
      assists: hv('assists'),
    });
  }

  let mvpUid = null;
  let svpUid = null;

  const players = playerSegs.map((s) => {
    const sm = s.metadata || {};
    const st = s.stats || {};
    const sv = (k) => (st[k] && st[k].value != null ? num(st[k].value) : 0);
    const pi = sm.platformInfo || {};
    const name = pi.platformUserHandle || pi.platformUserIdentifier || null;
    const acct = String((s.attributes || {}).accountId || '');
    const mine = heroesByAccount.get(acct) || [];
    mine.sort((a, b) => b.play_time - a.play_time);
    const heroId = mine.length ? mine[0].hero_id : 0;
    const hero = roster.get(heroId) || null;
    const uid = name && nameToUid ? nameToUid.get(String(name).toLowerCase()) || null : null;
    const shots = sv('sessionHitRate');
    const rankedMeta = (st.ranked && st.ranked.metadata) || {};
    const level = trnLevelFromTier(rankedMeta.tierName);

    if (sm.isMvp === true && uid) mvpUid = uid;
    if (sm.isSvp === true && uid) svpUid = uid;

    return {
      uid,
      name,
      camp: sm.teamId != null ? num(sm.teamId) : 0,
      is_win: String(sm.result || '').toLowerCase() === 'win',
      hero_id: heroId,
      hero: hero ? hero.name : (mine.length ? mine[0].hero : '#' + heroId),
      role: hero ? hero.role : null,
      kills: sv('kills'),
      deaths: sv('deaths'),
      assists: sv('assists'),
      damage: Math.round(sv('totalHeroDamage')),
      heal: Math.round(sv('totalHeroHeal')),
      damage_taken: Math.round(sv('totalDamageTaken')),
      final_blows: sv('lastKills'),
      solo_kills: sv('soloKills'),
      accuracy: shots ? +(shots * 100).toFixed(1) : null,
      level,
      rank: trnRankLabel(rankedMeta.tierName),
      rs_total: st.ranked && st.ranked.value != null ? Math.round(num(st.ranked.value)) : null,
      rs_delta: st.rankedDelta && st.rankedDelta.value != null
        ? Math.round(num(st.rankedDelta.value)) : null,
      mvp: sm.isMvp === true,
      svp: sm.isSvp === true,
      heroes: mine,
    };
  });

  // rivalsmeta keys score_info by camp; rebuild the same shape from scores[].
  let scoreInfo = null;
  if (Array.isArray(meta.scores)) {
    scoreInfo = {};
    meta.scores.forEach((v, i) => { scoreInfo[String(i)] = num(v); });
  }

  const modeKey = String((data.attributes || {}).mode || '').toLowerCase();
  const modeId = TRN_MODE_IDS[modeKey] != null ? TRN_MODE_IDS[modeKey] : 0;

  return {
    match_uid: String((data.attributes || {}).id || matchUid),
    timestamp: meta.timestamp ? Math.floor(new Date(meta.timestamp).getTime() / 1000) : 0,
    game_mode_id: modeId,
    mode: MODE_NAMES[modeId] || meta.modeName || ('Mode ' + modeId),
    duration_secs: Math.round(num(meta.duration)),
    replay_id: meta.replayId != null ? String(meta.replayId) : null,
    mvp_uid: mvpUid,
    svp_uid: svpUid,
    score_info: scoreInfo,
    players,
  };
}

// ── rivalsmeta history ──────────────────────────────────────────────────────

/** One page (20) of raw history rows. Cache-bypassed. */
async function fetchHistoryPage(page, uid, skip, season) {
  return page.evaluate(`(async () => {
    ${PAGE_HELPERS}
    const qs = 'skip=${num(skip)}&game_mode_id=0&hero_id=0'
      + ${JSON.stringify(season ? '&season=' + encodeURIComponent(season) : '')};
    const batch = await __api('/api/player-match-history/'
      + encodeURIComponent(${JSON.stringify(String(uid))}) + '?' + qs);
    return Array.isArray(batch) ? batch
      : (batch && (batch.match_history || batch.matches || batch.data)) || [];
  })()`);
}

/**
 * Pages back through history until a whole page is already in `seenSet`, which
 * means there is nothing older left to discover. Deliberately NOT timestamp
 * driven: the site inserts matches out of order, so "everything newer than X"
 * silently drops anything backfilled underneath the mark.
 *
 * With an empty seenSet (first ever run) a single page is enough - the caller
 * baselines off it without announcing.
 *
 * Returns { rows, pages, stoppedOn }.
 */
async function fetchUntilSeen(page, uid, season, seenSet, deep) {
  const rows = [];
  let skip = 0;
  let pages = 0;
  let stoppedOn = 'exhausted';
  while (rows.length < PAGE_CAP) {
    let list;
    try {
      list = await fetchHistoryPage(page, uid, skip, season);
    } catch (e) {
      stoppedOn = 'error';
      break;
    }
    if (!list.length) { stoppedOn = 'exhausted'; break; }
    rows.push(...list);
    pages++;
    skip += list.length;
    const anyUnseen = list.some((m) => !seenSet.has(String(m.match_uid)));
    if (!anyUnseen && !deep) { stoppedOn = 'all-seen'; break; }
    if (rows.length >= PAGE_CAP) { stoppedOn = 'cap'; break; }
    if (seenSet.size === 0 && !deep) { stoppedOn = 'baseline'; break; }
  }
  return { rows: rows.slice(0, PAGE_CAP), pages, stoppedOn };
}

/**
 * Full 12-player scoreboard for one match, from the undocumented
 * /api/matches/{match_uid}. Carries everything the per-match history rows lack:
 * hero damage, healing, damage taken, solo/final kills, accuracy, mid-match hero
 * swaps and each player's rank score. Camps are 0/1; the winner is whichever
 * camp the winning players sit in.
 *
 * NOTE: 404s for any match rivalsmeta never ingested, which since the ingest
 * broke is most recent ones - the tracker.gg path above is tried first.
 */
async function fetchMatchDetail(page, matchUid, roster) {
  const raw = await page.evaluate(`(async () => {
    ${PAGE_HELPERS}
    return await __api('/api/matches/'
      + encodeURIComponent(${JSON.stringify(String(matchUid))}));
  })()`);
  if (!raw || !Array.isArray(raw.match_players)) return null;

  const players = raw.match_players.map((p) => {
    const dyn = p.dynamic_fields || {};
    const heroId = num(p.cur_hero_id);
    const hero = roster.get(heroId) || null;
    const shots = num(p.session_hit_rate);
    return {
      uid: p.player_uid != null ? String(p.player_uid) : null,
      name: p.nick_name || null,
      camp: num(p.camp),
      is_win: num(p.is_win) === 1,
      hero_id: heroId,
      hero: hero ? hero.name : ('#' + heroId),
      role: hero ? hero.role : null,
      kills: num(p.k),
      deaths: num(p.d),
      assists: num(p.a),
      damage: Math.round(num(p.total_hero_damage)),
      heal: Math.round(num(p.total_hero_heal)),
      damage_taken: Math.round(num(p.total_damage_taken)),
      final_blows: num(p.last_kill),
      solo_kills: num(p.solo_kill),
      accuracy: shots ? +(shots * 100).toFixed(1) : null,
      level: dyn.new_level != null ? num(dyn.new_level) : null,
      rank: dyn.new_level != null ? rankFromLevel(dyn.new_level) : null,
      rs_total: dyn.new_score != null ? Math.round(num(dyn.new_score)) : null,
      rs_delta: dyn.add_score != null ? Math.round(num(dyn.add_score)) : null,
      mvp: String(raw.mvp_uid) === String(p.player_uid),
      svp: String(raw.svp_uid) === String(p.player_uid),
      heroes: (p.player_heroes || []).map((h) => ({
        hero_id: num(h.hero_id),
        hero: (roster.get(num(h.hero_id)) || {}).name || ('#' + num(h.hero_id)),
        play_time: Math.round(num(h.play_time)),
        kills: num(h.k), deaths: num(h.d), assists: num(h.a),
      })),
    };
  });

  const score = (raw.dynamic_fields && raw.dynamic_fields.score_info) || null;
  return {
    match_uid: String(raw.match_uid || matchUid),
    timestamp: num(raw.match_time_stamp),
    game_mode_id: num(raw.game_mode_id),
    mode: MODE_NAMES[num(raw.game_mode_id)] || ('Mode ' + num(raw.game_mode_id)),
    duration_secs: Math.round(num(raw.match_play_duration)),
    replay_id: raw.replay_id != null ? String(raw.replay_id) : null,
    mvp_uid: raw.mvp_uid != null ? String(raw.mvp_uid) : null,
    svp_uid: raw.svp_uid != null ? String(raw.svp_uid) : null,
    score_info: score,
    players,
  };
}

function mapTeammates(payload) {
  return (payload.teammates || []).map((t) => ({
    uid: t.info && t.info.player_uid != null ? String(t.info.player_uid) : null,
    name: (t.info && t.info.nick_name) || null,
    icon: t.info && t.info.player_icon != null ? String(t.info.player_icon) : null,
    matches: num(t.matches),
    wins: num(t.win),
  })).filter((t) => t.uid);
}

/**
 * The two "other tabs" of a profile, flattened for the win-odds estimator:
 * per-enemy-hero record (the Matchups tab) and per-map record (the Maps tab),
 * plus the overall ranked record used as the shrinkage prior. STILL RIVALSMETA -
 * the source swap only moved the match feed.
 *
 * Sample sizes here are TINY - often a single game per map - so the consumer
 * must shrink toward the prior rather than trust a raw rate. Junk hero ids
 * (0 and out-of-range team-up ids) are dropped.
 */
function mapOdds(payload, roster) {
  const stats = payload.stats || {};
  const matchups = (payload.matchups || [])
    .filter((m) => num(m.hero_id) > 0 && roster.has(num(m.hero_id)))
    .map((m) => ({ hero_id: num(m.hero_id), matches: num(m.matches), wins: num(m.wins) }));
  const maps = {};
  for (const [id, v] of Object.entries(payload.maps || {})) {
    maps[String(id)] = { matches: num(v.matches), wins: num(v.win) };
  }
  return {
    ranked_matches: num(stats.ranked_matches),
    ranked_wins: num(stats.ranked_matches_wins),
    total_matches: num(stats.total_matches),
    total_wins: num(stats.total_wins),
    matchups,
    maps,
  };
}

/** lowercased IGN -> rivalsmeta uid, for the player plus their duo list. */
function buildNameToUid(payload, uid) {
  const map = new Map();
  const self = payload.player && payload.player.info && payload.player.info.name;
  if (self) map.set(String(self).toLowerCase(), String(uid));
  for (const t of mapTeammates(payload)) {
    if (t.name) map.set(String(t.name).toLowerCase(), t.uid);
  }
  return map;
}

/** Roster array -> the {hero_id -> {name, role}} Map the parsers want. */
function rosterMap(rosterArr) {
  const roster = new Map();
  for (const h of rosterArr || []) {
    if (h && h.hero_id) {
      roster.set(num(h.hero_id), { name: h.name, role: h.role || HERO_CLASS[h.class] || null });
    }
  }
  return roster;
}

/**
 * Everything we need from rivalsmeta, served from the day-old cache when it is
 * fresh and scraped otherwise. `navigate` is called at most once, and only on a
 * miss - that laziness is the point: a cache hit means the tracker never opens
 * rivalsmeta at all.
 *
 * Returns { roster, mapTable, ign, teammates, odds, fromCache }.
 */
async function resolveMeta(cache, uid, navigate) {
  const players = cache.players || {};
  const entry = uid != null ? players[String(uid)] : null;
  const staticOk = cacheFresh(cache.fetched_at) && Array.isArray(cache.roster) && cache.roster.length;
  const playerOk = uid == null || (entry && cacheFresh(entry.fetched_at));

  if (staticOk && playerOk) {
    log(`rivalsmeta cache HIT (static ${cacheAgeH(cache.fetched_at)}h old`
      + (entry ? `, player ${cacheAgeH(entry.fetched_at)}h` : '') + ') - not loading the site');
    return {
      roster: rosterMap(cache.roster),
      mapTable: cache.map_table || null,
      ign: entry ? entry.name : null,
      teammates: entry ? entry.teammates || [] : [],
      odds: entry ? entry.odds || null : null,
      fromCache: true,
    };
  }

  log('rivalsmeta cache MISS'
    + (staticOk ? ' (player entry stale)' : ' (roster/map table stale)') + ' - loading the site');
  const page = await navigate();

  let rosterArr = staticOk ? cache.roster : await extractRoster(page);
  let mapTable = staticOk ? cache.map_table : await extractMapTable(page);
  if (!rosterArr || !rosterArr.length) {
    // Never overwrite a good cached roster with a failed scrape.
    if (Array.isArray(cache.roster) && cache.roster.length) {
      rosterArr = cache.roster;
      mapTable = cache.map_table || mapTable;
      log('roster scrape failed - reusing the stale cached roster');
    } else {
      throw new Error('Could not locate hero roster in site bundle');
    }
  }

  let ign = null;
  let teammates = [];
  let odds = null;
  if (uid != null) {
    const payload = await fetchPlayerPayload(page, uid);
    if (!payload || payload.__notFound || !payload.player) {
      throw new Error('player not found: ' + uid);
    }
    ign = (payload.player.info && payload.player.info.name) || null;
    teammates = mapTeammates(payload);
    odds = mapOdds(payload, rosterMap(rosterArr));
  }

  cache.fetched_at = Date.now();
  cache.roster = rosterArr;
  if (mapTable) cache.map_table = mapTable;
  if (uid != null) {
    cache.players = cache.players || {};
    cache.players[String(uid)] = { fetched_at: Date.now(), name: ign, teammates, odds };
  }
  saveCache(cache);

  return { roster: rosterMap(rosterArr), mapTable: mapTable || null, ign, teammates, odds,
    fromCache: false };
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) { printHelp(); return; }
  if (!args.roster && !args.uid) {
    console.error(JSON.stringify({ error: 'missing --uid (or use --roster)' }));
    process.exit(2);
  }
  // Anything that may touch tracker.gg needs a display before a browser starts.
  if (args.matchSource === 'tracker' && !args.roster && !args.teammates) {
    ensureDisplay();
  }

  const seenSet = new Set(args.seenStdin ? await readSeenFromStdin() : []);

  const browser = await chromium.launch({ headless: true });
  let trn = null;
  const cache = loadCache();
  try {
    const page = await browser.newPage();

    // Opens the rivalsmeta player page - ONCE, and only when something actually
    // needs it. On a cache hit nothing calls this and the site is never touched.
    let navigated = false;
    const navigate = async () => {
      if (!navigated) {
        // domcontentloaded, NOT networkidle: rivalsmeta loads a dozen ad
        // trackers that keep firing, so networkidle regularly blew the budget.
        await page.goto(`${BASE}/player/${encodeURIComponent(args.uid || '1')}`,
          { waitUntil: 'domcontentloaded', timeout: 60000 });
        await page.waitForTimeout(3000);
        navigated = true;
      }
      return page;
    };

    if (args.match) {
      const meta = await resolveMeta(cache, args.uid || null, navigate);
      const roster = meta.roster;

      // Name -> uid so the Java scoreboard can highlight tracked players
      // (tracker.gg only exposes an opaque accountId). The roster-side backfill
      // in RivalsMatchTracker is the real safety net; this is the cheap path.
      const nameToUid = new Map();
      if (meta.ign) nameToUid.set(String(meta.ign).toLowerCase(), String(args.uid));
      for (const t of meta.teammates || []) {
        if (t.name && t.uid) nameToUid.set(String(t.name).toLowerCase(), t.uid);
      }

      let detail = null;
      let detailSource = null;
      if (args.matchSource === 'tracker') {
        try {
          log(`scoreboard ${args.match} from tracker.gg`);
          trn = await openTrnBrowser();
          detail = await fetchTrnMatchDetail(trn.page, args.match, roster, nameToUid);
          if (detail) detailSource = 'tracker';
        } catch (e) {
          log(`tracker.gg scoreboard FAILED (${e.message}) - trying rivalsmeta`);
          detail = null;
        }
      }
      if (!detail) {
        // rivalsmeta 404s on anything it never ingested - expected now. This is
        // also the one place the cache cannot help: the board is per-match.
        try {
          log(`scoreboard ${args.match} from rivalsmeta`);
          detail = await fetchMatchDetail(await navigate(), args.match, roster);
          if (detail) detailSource = 'rivalsmeta';
        } catch (e) {
          log(`rivalsmeta scoreboard failed too: ${e.message}`);
          detail = null;
        }
      }
      if (!detail) {
        console.error(JSON.stringify({ error: 'match not found', match: args.match }));
        process.exit(1);
      }
      log(`scoreboard ok: source=${detailSource} players=${detail.players.length}`);
      detail.match_source = detailSource;
      console.log(JSON.stringify(detail, null, args.pretty ? 2 : 0));
      return;
    }

    if (args.roster) {
      // 'networkidle' never settles here - the page keeps ad tags chattering.
      await page.goto(BASE + '/characters', { waitUntil: 'domcontentloaded', timeout: 60000 });
      await page.waitForTimeout(4000);
      const roster = await extractRoster(page);
      if (!roster) throw new Error('Could not locate hero roster in site bundle');
      const rows = roster.filter((h) => h && h.hero_id).map((h) => ({
        hero_id: h.hero_id,
        name: h.name,
        role: h.role || HERO_CLASS[h.class] || null,
        class: h.class != null ? h.class : null,
        icon_url: `${BASE}/images/heroes/SelectHero/img_selecthero_${h.hero_id}001.png`,
      }));
      console.log(JSON.stringify(rows, null, args.pretty ? 2 : 0));
      return;
    }

    // Roster, map table, IGN, duo list and odds - from the day-old cache when
    // fresh, so a normal cycle never opens rivalsmeta at all.
    const meta = await resolveMeta(cache, args.uid, navigate);
    const roster = meta.roster;
    const mapTable = meta.mapTable; // null tolerated: map fields become null

    if (args.teammates) {
      console.log(JSON.stringify({
        uid: String(args.uid),
        name: meta.ign,
        teammates: meta.teammates,
      }, null, args.pretty ? 2 : 0));
      return;
    }

    // Only the rivalsmeta fallback path needs the live profile payload; the
    // tracker path is served entirely by `meta`.
    let payload = null;

    // ── match feed: tracker.gg first, rivalsmeta as the fallback ────────────
    let matches = null;
    let matchSource = 'rivalsmeta';
    let update = 'skipped';
    let pages = 0;
    let stoppedOn = 'payload';
    let sourceError = null;

    if (args.matchSource === 'tracker') {
      const ign = meta.ign;
      if (!ign) {
        sourceError = 'no IGN on the rivalsmeta profile';
        log('no IGN on the rivalsmeta profile - falling back to rivalsmeta');
      } else {
        try {
          log(`source=tracker.gg ign=${ign} seen=${seenSet.size}${args.deep ? ' deep' : ''}`);
          trn = await openTrnBrowser();
          const paged = await fetchTrnUntilSeen(trn.page, ign, seenSet, args.deep);
          if (!paged.rows.length) throw new Error('tracker.gg returned no matches');
          pages = paged.pages;
          stoppedOn = paged.stoppedOn;
          matches = paged.rows.map((r) => parseTrnMatch(r, roster, mapTable, seenSet));
          matchSource = 'tracker';
          update = 'tracker';
          log(`tracker.gg ok: ${matches.length} match(es), `
            + `${matches.filter((m) => !m.seen).length} unseen, stopped_on=${paged.stoppedOn}`);
        } catch (e) {
          sourceError = String(e.message);
          matches = null;
          log(`tracker.gg FAILED (${sourceError}) - falling back to rivalsmeta`);
        } finally {
          if (trn) { await trn.browser.close(); trn = null; }
        }
      }
    }

    if (matches === null) {
      log('source=rivalsmeta' + (args.update ? ' (will try the Update button)' : ''));
      // The fallback genuinely needs the live profile, so this is where the
      // cache stops helping and we pay for the page.
      await navigate();
      payload = await fetchPlayerPayload(page, args.uid);
      if (!payload || payload.__notFound || !payload.player) {
        console.error(JSON.stringify({ error: 'player not found', uid: args.uid }));
        process.exit(1);
      }
      // rivalsmeta path, unchanged - including the Update click.
      const pre = num(payload.player.last_history_update);
      const preNewest = String(((payload.match_history || [])[0] || {}).match_uid || '');
      const preReq = num(payload.player.last_update_request);
      const lastReq = preReq;

      if (args.update) {
        const nowSecs = Math.floor(Date.now() / 1000);
        const cooldownLeft = UPDATE_COOLDOWN_SECS - (nowSecs - lastReq);
        if (lastReq && cooldownLeft > 0) {
          update = 'on_cooldown';
        } else {
          const clicked = await clickUpdate(page);
          if (clicked === 'queued') {
            // The server used to commit in seconds. Every poll below bypasses
            // the 180s cache-control.
            update = 'timeout';
            const deadline = Date.now() + args.waitSecs * 1000;
            let reqMoved = false;
            while (Date.now() < deadline) {
              await sleep(args.pollSecs * 1000);
              let fresh = null;
              try { fresh = await fetchPlayerPayload(page, args.uid, 1); } catch (e) { /* poll on */ }
              if (fresh && fresh.player) {
                payload = fresh;
                if (num(fresh.player.last_update_request) > preReq) reqMoved = true;
                const newest = String(((fresh.match_history || [])[0] || {}).match_uid || '');
                if (num(fresh.player.last_history_update) > pre
                    || (newest && newest !== preNewest)) {
                  update = 'refreshed';
                  break;
                }
              }
            }
            // The site accepted the request but never recorded it: the ingest
            // is broken, not merely "already current". Worth its own status so
            // it stops hiding behind 'timeout'.
            if (update === 'timeout' && !reqMoved) update = 'stale';
          } else {
            update = 'declined';
          }
        }
        log(`rivalsmeta update=${update}`);
      }

      const playerId = payload.player._id != null ? payload.player._id
        : (payload.player.info && payload.player.info.uid != null
          ? payload.player.info.uid : args.uid);

      let rawMatches = payload.match_history || [];
      const season = rawMatches.length ? rawMatches[0].match_season : null;

      if (args.seenStdin || args.deep) {
        const paged = await fetchUntilSeen(page, args.uid, season, seenSet, args.deep);
        pages = paged.pages;
        stoppedOn = paged.stoppedOn;
        if (paged.rows.length) rawMatches = paged.rows;
      } else if (args.limit > rawMatches.length) {
        const paged = await fetchUntilSeen(page, args.uid, season, new Set(), false);
        pages = paged.pages;
        stoppedOn = paged.stoppedOn;
        if (paged.rows.length > rawMatches.length) rawMatches = paged.rows;
      }

      matches = rawMatches.map((m) => parseMatch(m, playerId, roster, mapTable, seenSet));
    }

    const outLimit = (args.seenStdin || args.deep) ? PAGE_CAP : args.limit;
    matches = matches.slice(0, outLimit);

    // Duo list and odds come from the cache on the tracker path and from the
    // live payload on the fallback, which is by definition the fresher of the
    // two - prefer it when we have it.
    const result = {
      uid: String(args.uid),
      name: (payload && payload.player.info && payload.player.info.name) || meta.ign,
      match_source: matchSource,
      meta_source: meta.fromCache ? 'cache' : 'rivalsmeta',
      update,
      last_history_update: payload ? num(payload.player.last_history_update) : 0,
      pages_fetched: pages,
      stopped_on: stoppedOn,
      unseen_count: matches.filter((m) => !m.seen).length,
      teammates: payload ? mapTeammates(payload) : meta.teammates,
      odds: payload ? mapOdds(payload, roster) : meta.odds,
      matches,
    };
    if (sourceError) result.source_error = sourceError;
    log(`done: source=${matchSource} meta=${result.meta_source} update=${update} `
      + `matches=${matches.length} unseen=${result.unseen_count} pages=${pages} `
      + `stopped_on=${stoppedOn}`);
    console.log(JSON.stringify(result, null, args.pretty ? 2 : 0));
  } finally {
    if (trn) { try { await trn.browser.close(); } catch (e) { /* ignore */ } }
    await browser.close();
  }
}

// Only run when invoked as a script, so the pure mapping helpers below can be
// required by test-rivals-scraper.js.
if (require.main === module) {
  main().catch((err) => {
    console.error(JSON.stringify({ error: err.message }));
    process.exit(1);
  });
}

module.exports = {
  rankFromLevel, trnRankLabel, trnLevelFromTier, parseTrnMatch, parseMatch,
  buildNameToUid, TRN_MODE_IDS, MODE_NAMES,
};
