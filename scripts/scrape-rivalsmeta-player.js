#!/usr/bin/env node


const { chromium } = require('playwright');

const BASE = 'https://rivalsmeta.com';
const UPDATE_COOLDOWN_SECS = 30 * 60;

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
    uid: null, update: true, limit: 20, since: 0, waitSecs: 420, pollSecs: 25,
    pretty: false, roster: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    const next = () => argv[++i];
    switch (a) {
      case '--uid': case '-u': out.uid = next(); break;
      case '--no-update': out.update = false; break;
      case '--limit': case '-l': out.limit = parseInt(next(), 10); break;
      case '--since': out.since = parseInt(next(), 10) || 0; break;
      case '--wait-secs': out.waitSecs = parseInt(next(), 10); break;
      case '--poll-secs': out.pollSecs = parseInt(next(), 10); break;
      case '--pretty': case '-p': out.pretty = true; break;
      case '--roster': out.roster = true; break;
      case '--help': out.help = true; break;
      default:
        if (a.startsWith('--')) { console.error(`Unknown flag: ${a}`); process.exit(2); }
    }
  }
  return out;
}

function printHelp() {
  console.log(`[text kept private]`);
}

const sleep = (ms) => new Promise((res) => setTimeout(res, ms));

// In-page helpers reused across evaluate() calls. Serialized into the page, so
// they must be self-contained.
const PAGE_HELPERS = `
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

async function fetchPlayerPayload(page, uid, attempts = 3) {
  let lastErr;
  for (let i = 0; i < attempts; i++) {
    if (i > 0) await sleep(5000 * i);
    try {
      return await page.evaluate(async (id) => {
        const r = await fetch('/api/player/' + encodeURIComponent(id));
        if (r.status === 404) return { __notFound: true };
        if (!r.ok) throw new Error('player fetch failed: ' + r.status);
        return await r.json();
      }, uid);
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

function parseMatch(raw, playerId, roster, mapTable) {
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

  const comp = modeId === 2;
  const rsDelta = comp && dyn.add_score != null ? Math.round(num(dyn.add_score)) : null;
  const rsTotal = comp && dyn.new_score != null ? Math.round(num(dyn.new_score)) : null;
  const rank = comp ? rankFromLevel(dyn.new_level != null ? dyn.new_level : dyn.level) : null;

  const pid = playerId != null ? String(playerId) : null;
  return {
    match_uid: String(raw.match_uid || ''),
    timestamp: num(raw.match_time_stamp),
    season: raw.match_season != null ? String(raw.match_season) : null,
    game_mode_id: modeId,
    mode: MODE_NAMES[modeId] || ('Mode ' + modeId),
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
    rs_delta: rsDelta,
    rs_total: rsTotal,
    rank,
  };
}

async function fetchPagedHistory(page, uid, limit, season, since = 0) {
  const out = [];
  try {
    let skip = 0;
    while (out.length < limit) {
      const batch = await page.evaluate(async ({ id, skip, season }) => {
        const qs = 'skip=' + skip + '&game_mode_id=0&hero_id=0'
          + (season ? '&season=' + encodeURIComponent(season) : '');
        const r = await fetch('/api/player-match-history/' + encodeURIComponent(id) + '?' + qs);
        if (!r.ok) throw new Error('history fetch failed: ' + r.status);
        return await r.json();
      }, { id: uid, skip, season });
      const list = Array.isArray(batch) ? batch
        : (batch && (batch.match_history || batch.matches || batch.data)) || [];
      if (!list.length) break;
      out.push(...list);
      skip += list.length;
      if (since > 0 && list.some((m) => num(m.match_time_stamp) < since)) break;
    }
    return out.length ? out : null;
  } catch (e) {
    return null;
  }
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) { printHelp(); return; }
  if (!args.roster && !args.uid) {
    console.error(JSON.stringify({ error: 'missing --uid (or use --roster)' }));
    process.exit(2);
  }

  const browser = await chromium.launch({ headless: true });
  try {
    const page = await browser.newPage();

    if (args.roster) {
      await page.goto(BASE + '/characters', { waitUntil: 'networkidle', timeout: 60000 });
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
      { waitUntil: 'networkidle', timeout: 60000 });

    let payload = await fetchPlayerPayload(page, args.uid);
    if (!payload || payload.__notFound || !payload.player) {
      console.error(JSON.stringify({ error: 'player not found', uid: args.uid }));
      process.exit(1);
    }

    const rosterArr = await extractRoster(page);
    if (!rosterArr) throw new Error('Could not locate hero roster in site bundle');
    const roster = new Map();
    for (const h of rosterArr) {
      if (h && h.hero_id) roster.set(num(h.hero_id), { name: h.name, role: h.role || HERO_CLASS[h.class] || null });
    }
    const mapTable = await extractMapTable(page);
    const pre = num(payload.player.last_history_update);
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
              if (num(fresh.player.last_history_update) > pre) { update = 'refreshed'; break; }
            }
          }
        } else {
          update = 'declined';
        }
      }
    }

    const playerId = payload.player._id != null ? payload.player._id
      : (payload.player.info && payload.player.info.uid != null ? payload.player.info.uid : args.uid);

    const SINCE_CAP = 100;
    let rawMatches = payload.match_history || [];
    const season = rawMatches.length ? rawMatches[0].match_season : null;
    if (args.since > 0) {
      const paged = await fetchPagedHistory(page, args.uid, SINCE_CAP, season, args.since);
      const base = paged && paged.length ? paged : rawMatches;
      rawMatches = base.filter((m) => num(m.match_time_stamp) >= args.since);
    } else if (args.limit > rawMatches.length) {
      const paged = await fetchPagedHistory(page, args.uid, args.limit, season);
      if (paged && paged.length > rawMatches.length) rawMatches = paged;
    }

    const outLimit = args.since > 0 ? SINCE_CAP : args.limit;
    const matches = rawMatches
      .slice(0, outLimit)
      .map((m) => parseMatch(m, playerId, roster, mapTable));

    const result = {
      uid: String(args.uid),
      name: (payload.player.info && payload.player.info.name) || null,
      update,
      last_history_update: num(payload.player.last_history_update),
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
