#!/usr/bin/env node


const { chromium } = require('playwright');

const BASE = 'https://rivalsmeta.com';
const UPDATE_COOLDOWN_SECS = 30 * 60;
/** Hard cap on matches pulled in one run - protects the 1GB host. */
const PAGE_CAP = 100;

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

function parseArgs(argv) {
  const out = {
    uid: null, update: true, limit: 20, seenStdin: false, deep: false,
    waitSecs: 60, pollSecs: 8, pretty: false, roster: false, teammates: false,
    match: null,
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
      case '--help': out.help = true; break;
      default:
        if (a.startsWith('--')) { console.error(`Unknown flag: ${a}`); process.exit(2); }
    }
  }
  return out;
}

function printHelp() {
  console.log(`Pull a player profile + match history from rivalsmeta.com (via API interception).

Usage:
  node scrape-rivalsmeta-player.js --uid <uid> [options]
  node scrape-rivalsmeta-player.js --roster

Options:
  --uid, -u <uid>      rivalsmeta player UID (numeric, from the profile URL)
  --no-update          Skip clicking the site's Update button (fast, ~15s)
  --limit, -l <n>      Max matches to output when not in seen mode (default 20)
  --seen-stdin         Read already-seen match_uids (one per line) from stdin and
                       page back until a whole page is already known. This is how
                       the tracker avoids losing out-of-order backfilled matches.
  --deep               Sweep the full ${PAGE_CAP}-match window even if an early page is
                       all-seen - catches matches the site inserted late
  --wait-secs <n>      Max seconds to wait for the refresh to land (default 60;
                       an already-current profile never signals, so this is the
                       floor cost per cycle, not a symptom of failure)
  --poll-secs <n>      Seconds between refresh polls (default 8)
  --teammates          Output only the duo list (uid/name/matches/wins)
  --match <match_uid>  Output the full 12-player scoreboard for one match
                       (damage/heal/accuracy/rank, via /api/matches)
  --pretty, -p         Pretty-print the JSON output
  --roster             Print the hero roster [{hero_id,name,role,class,icon_url}]
  --help               Show this help`);
}

const sleep = (ms) => new Promise((res) => setTimeout(res, ms));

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

async function clickUpdate(page) {
  const btn = page.locator('.update-btn button');
  if (await btn.count() === 0) return 'missing';
  try {
    const respPromise = page.waitForResponse(
      (r) => r.url().includes('/update-player/'), { timeout: 30000 });
    await btn.first().click();
    const resp = await respPromise;
    let body = null;
    try { body = await resp.json(); } catch (e) {  }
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

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) { printHelp(); return; }
  if (!args.roster && !args.uid) {
    console.error(JSON.stringify({ error: 'missing --uid (or use --roster)' }));
    process.exit(2);
  }

  const seenSet = new Set(args.seenStdin ? await readSeenFromStdin() : []);

  const browser = await chromium.launch({ headless: true });
  try {
    const page = await browser.newPage();

    if (args.match) {
      await page.goto(`${BASE}/player/${encodeURIComponent(args.uid || '1')}`,
        { waitUntil: 'domcontentloaded', timeout: 60000 });
      await page.waitForTimeout(2500);
      const rosterArr = await extractRoster(page);
      const roster = new Map();
      for (const h of rosterArr || []) {
        if (h && h.hero_id) {
          roster.set(num(h.hero_id),
            { name: h.name, role: h.role || HERO_CLASS[h.class] || null });
        }
      }
      const detail = await fetchMatchDetail(page, args.match, roster);
      if (!detail) {
        console.error(JSON.stringify({ error: 'match not found', match: args.match }));
        process.exit(1);
      }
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

    await page.goto(`${BASE}/player/${encodeURIComponent(args.uid)}`,
      { waitUntil: 'domcontentloaded', timeout: 60000 });
    await page.waitForTimeout(3000);

    let payload = await fetchPlayerPayload(page, args.uid);
    if (!payload || payload.__notFound || !payload.player) {
      console.error(JSON.stringify({ error: 'player not found', uid: args.uid }));
      process.exit(1);
    }

    if (args.teammates) {
      console.log(JSON.stringify({
        uid: String(args.uid),
        name: (payload.player.info && payload.player.info.name) || null,
        teammates: mapTeammates(payload),
      }, null, args.pretty ? 2 : 0));
      return;
    }

    const rosterArr = await extractRoster(page);
    if (!rosterArr) throw new Error('Could not locate hero roster in site bundle');
    const roster = new Map();
    for (const h of rosterArr) {
      if (h && h.hero_id) roster.set(num(h.hero_id), { name: h.name, role: h.role || HERO_CLASS[h.class] || null });
    }
    const mapTable = await extractMapTable(page);
    const pre = num(payload.player.last_history_update);
    const preNewest = String(((payload.match_history || [])[0] || {}).match_uid || '');
    const lastReq = num(payload.player.last_update_request);

    let update = 'skipped';
    if (args.update) {
      const nowSecs = Math.floor(Date.now() / 1000);
      const cooldownLeft = UPDATE_COOLDOWN_SECS - (nowSecs - lastReq);
      if (lastReq && cooldownLeft > 0) {
        update = 'on_cooldown';
      } else {
        const clicked = await clickUpdate(page);
        if (clicked === 'queued') {
          update = 'timeout';
          const deadline = Date.now() + args.waitSecs * 1000;
          while (Date.now() < deadline) {
            await sleep(args.pollSecs * 1000);
            let fresh = null;
            try { fresh = await fetchPlayerPayload(page, args.uid, 1); } catch (e) {  }
            if (fresh && fresh.player) {
              payload = fresh;
              const newest = String(((fresh.match_history || [])[0] || {}).match_uid || '');
              if (num(fresh.player.last_history_update) > pre
                  || (newest && newest !== preNewest)) {
                update = 'refreshed';
                break;
              }
            }
          }
        } else {
          update = 'declined';
        }
      }
    }

    const playerId = payload.player._id != null ? payload.player._id
      : (payload.player.info && payload.player.info.uid != null ? payload.player.info.uid : args.uid);

    let rawMatches = payload.match_history || [];
    const season = rawMatches.length ? rawMatches[0].match_season : null;
    let pages = 0;
    let stoppedOn = 'payload';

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

    const outLimit = (args.seenStdin || args.deep) ? PAGE_CAP : args.limit;
    const matches = rawMatches
      .slice(0, outLimit)
      .map((m) => parseMatch(m, playerId, roster, mapTable, seenSet));

    const result = {
      uid: String(args.uid),
      name: (payload.player.info && payload.player.info.name) || null,
      update,
      last_history_update: num(payload.player.last_history_update),
      pages_fetched: pages,
      stopped_on: stoppedOn,
      unseen_count: matches.filter((m) => !m.seen).length,
      teammates: mapTeammates(payload),
      odds: mapOdds(payload, roster),
      matches,
    };
    console.log(JSON.stringify(result, null, args.pretty ? 2 : 0));
  } finally {
    await browser.close();
  }
}

main().catch((err) => {
  console.error(JSON.stringify({ error: err.message }));
  process.exit(1);
});
