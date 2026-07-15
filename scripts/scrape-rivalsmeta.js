#!/usr/bin/env node
/*
 * scrape-rivalsmeta.js
 *
 * Scrapes hero stats (ban rate, win rate, pick rate, tier) from
 * https://rivalsmeta.com/characters, filtered by rank tier / season / game mode.
 *
 * APPROACH: XHR / API interception (not HTML table parsing).
 * The rivalsmeta characters page is a Nuxt app. On load / season change it
 * fetches ONE JSON endpoint:
 *
 *     GET /api/heroes/stats?season={seasonId}
 *
 * which returns raw per-rank counts:
 *     { season, timestamp, bans:[{rank, bans:[{hero_id, bans}]}...],
 *       heroes:[{rank, heroes:[{hero_id, matches, wins, wr_matches, wr_wins, mirror_matches}]}...] }
 *
 * Rank + game-mode filtering is done entirely client-side. This script loads the
 * page (to satisfy Cloudflare / same-origin), fetches that API in the page
 * context, reads the site's own hero roster + season list, then reproduces the
 * exact client-side aggregation / formulas (reverse-engineered from the site JS)
 * to emit clean structured JSON.
 *
 * Formulas (from the site's minified bundle):
 *   win_rate  = wr_wins / wr_matches * 100          (mirror matches excluded)
 *   pick_rate = matches / (Σmatches_in_bucket / 6) * 100   (6 picks per game)
 *   ban_rate  = bans    / (Σbans_in_bucket   / 2) * 100
 *   tierScore = round((wr/100*0.87 + pr/100*wPick + br/100*wBan) * 100)
 *               where with ban data: wPick=0.05, wBan=0.08
 *               without ban data:    wPick=0.20, wBan=0
 *   tierLetter= >=48.5 S, >=45 A, >=42 B, >=38 C, else D
 *
 * DEFAULT BEHAVIOR (for callers/tools invoking this script, e.g. the bot):
 * if the caller doesn't specify a rank or gamemode, use
 *   --gamemode competitive --rank "Diamond+"
 * (NOT "All Ranks"). This mirrors the script's own built-in defaults below.
 *
 * Usage:
 *   node scrape-rivalsmeta.js [--rank "Gold"] [--season 9] [--gamemode competitive] [--hero "Mantis"]
 *   node scrape-rivalsmeta.js --help
 *
 * Examples:
 *   node scrape-rivalsmeta.js
 *   node scrape-rivalsmeta.js --rank "Diamond+" --season 9 --gamemode competitive
 *   node scrape-rivalsmeta.js --gamemode quickplay --hero "Iron Man"
 */

const { chromium } = require('playwright');

const BASE = 'https://rivalsmeta.com';
const CHARACTERS_URL = BASE + '/characters';

// Rank display label -> internal rank code (reverse-engineered from site JS).
// NB: codes are NOT in rank order. "99" = All Ranks (aggregate all real ranks).
const RANK_MAP = {
  'all ranks': '99',
  'all': '99',
  'bronze': '1',
  'silver': '2',
  'gold': '3',
  'platinum': '4',
  'plat': '4',
  'diamond': '5',
  'diamond+': '5+',
  'grandmaster': '6',
  'gm': '6',
  'grandmaster+': '6+',
  'gm+': '6+',
  'celestial': '9',
  'celestial+': '9+',
  'eternity': '7',
  'eternity+': '7+',
  'one above all': '8',
  'oaa': '8',
};

// "+" rank codes -> the set of base rank codes they aggregate.
const PLUS_MAP = {
  '5+': ['5', '6', '7', '8', '9'],
  '6+': ['6', '7', '8', '9'],
  '9+': ['7', '8', '9'],
  '7+': ['7', '8'],
};

// ---- tier scoring (mirrors site fn W = weighted score, O = letter) ----
function tierScore(winRate, pickRate, banRate) {
  let wWin = 0.87, wPick = 0.05, wBan = 0.08;
  if (!banRate) { wBan = 0; wPick = 0.20; }
  const f = (winRate / 100) * wWin + (pickRate / 100) * wPick + (banRate / 100) * wBan;
  return Math.round(f * 100);
}
function tierLetter(score) {
  if (score >= 48.5) return 'S';
  if (score >= 45) return 'A';
  if (score >= 42) return 'B';
  if (score >= 38) return 'C';
  return 'D';
}

function parseArgs(argv) {
  const out = { rank: 'Diamond+', season: null, gamemode: 'competitive', hero: null, pretty: false };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    const next = () => argv[++i];
    switch (a) {
      case '--rank': case '-r': out.rank = next(); break;
      case '--season': case '-s': out.season = next(); break;
      case '--gamemode': case '--mode': case '-m': out.gamemode = next(); break;
      case '--hero': case '-h': out.hero = next(); break;
      case '--pretty': case '-p': out.pretty = true; break;
      case '--help': out.help = true; break;
      default:
        if (a.startsWith('--')) { console.error(`Unknown flag: ${a}`); process.exit(2); }
    }
  }
  return out;
}

function printHelp() {
  console.log(`Scrape hero stats from rivalsmeta.com/characters (via API interception).

Usage:
  node scrape-rivalsmeta.js [options]

Options:
  --rank, -r <name>       Rank tier. One of:
                          All Ranks, Bronze, Silver, Gold, Platinum, Diamond,
                          Diamond+, Grandmaster, Grandmaster+, Celestial,
                          Celestial+, Eternity, Eternity+, One Above All.
                          (default: Diamond+; ignored when --gamemode quickplay)
  --season, -s <label>    Season, e.g. "9", "4.5", "Season 9" (default: latest)
  --gamemode, -m <mode>   competitive | quickplay  (default: competitive)
  --hero, -h <name>       Only output this hero (case-insensitive match)
  --pretty, -p            Pretty-print the JSON output
  --help                  Show this help

Output: JSON array of { hero, role, win_rate, pick_rate, ban_rate, tier, matches }
        (or a single object when --hero is given).`);
}

function normalizeGamemode(g) {
  const v = (g || '').toLowerCase().replace(/[\s_-]/g, '');
  if (['quickplay', 'qp', 'quick', 'normal'].includes(v)) return 'quickplay';
  if (['competitive', 'comp', 'ranked', 'rank'].includes(v)) return 'competitive';
  throw new Error(`Unknown gamemode "${g}" (use "competitive" or "quickplay")`);
}

function resolveRankCode(rankLabel, gamemode) {
  // Quick Play has no ranks; the site uses the rank "0" bucket for it.
  if (gamemode === 'quickplay') return '0';
  const key = (rankLabel || 'all ranks').toLowerCase().trim();
  const code = RANK_MAP[key];
  if (!code) {
    throw new Error(`Unknown rank "${rankLabel}". Valid: ${Object.keys(RANK_MAP).join(', ')}`);
  }
  return code;
}

// Resolve a user season arg against the site's season option list.
// options: [{ value, label }]  label like "Season 9" / "Season 4.5"
function resolveSeason(seasonArg, options) {
  if (!options.length) throw new Error('No season options found on page');
  if (!seasonArg) return options[options.length - 1]; // latest (last in list)
  const raw = String(seasonArg).trim();
  const wantNum = raw.replace(/^season\s*/i, '').trim(); // "9" / "4.5"
  const want = ('season ' + wantNum).toLowerCase();
  let m = options.find(o => o.label.toLowerCase() === want);
  if (!m) m = options.find(o => o.value === raw); // allow raw internal id
  if (!m) {
    const labels = options.map(o => o.label).join(', ');
    throw new Error(`Unknown season "${seasonArg}". Available: ${labels}`);
  }
  return m;
}

// Which data buckets (by their rank code) feed a given selected rankCode.
// - "0"  (Quick Play)        -> only the rank-0 bucket
// - "99" (All Ranks / comp)  -> every real rank bucket (excludes rank 0)
// - "5+" etc                 -> the PLUS_MAP set
// - single code              -> just that bucket
function includeBucket(bucketRank, rankCode) {
  if (rankCode === '0') return bucketRank === '0';
  if (bucketRank === '0') return false; // rank 0 never mixes into competitive views
  if (rankCode === '99') return true;
  const codes = PLUS_MAP[rankCode] || [rankCode];
  return codes.includes(bucketRank);
}

// Aggregate hero counts across the buckets selected by rank code (mirrors site fn z).
function aggregateHeroes(heroBuckets, rankCode) {
  const acc = new Map();
  for (const bucket of heroBuckets) {
    if (!includeBucket(bucket.rank, rankCode)) continue;
    for (const h of bucket.heroes || []) {
      if (!h.hero_id) continue;
      const cur = acc.get(h.hero_id) || { matches: 0, wins: 0, wr_matches: 0, wr_wins: 0 };
      cur.matches += h.matches || 0;
      cur.wins += h.wins || 0;
      cur.wr_matches += h.wr_matches || 0;
      cur.wr_wins += h.wr_wins || 0;
      acc.set(h.hero_id, cur);
    }
  }
  return acc;
}

// Single-bucket views (a specific rank, or Quick Play's rank-0 bucket) use the
// RAW bucket total for their rate denominators - the site sums every row,
// including a "no hero" entry (hero_id 0/absent). Aggregated views (All Ranks /
// "+") drop those (site fns z/U), matching our aggregate maps.
function isSingleBucket(rankCode) {
  return rankCode !== '99' && !PLUS_MAP[rankCode];
}

// Pick-rate denominator Y = (Σ matches in selected buckets) / 6  (6 picks per game).
function pickDenominator(heroBuckets, rankCode) {
  const single = isSingleBucket(rankCode);
  let sum = 0;
  for (const b of heroBuckets) {
    if (!includeBucket(b.rank, rankCode)) continue;
    for (const h of b.heroes || []) {
      if (!single && !h.hero_id) continue;
      sum += h.matches || 0;
    }
  }
  return sum / 6;
}

// Ban-rate denominator Z = (Σ bans in selected buckets) / 2  (2 bans per game).
function banDenominator(banBuckets, rankCode) {
  const single = isSingleBucket(rankCode);
  let sum = 0;
  for (const b of banBuckets || []) {
    if (!includeBucket(b.rank, rankCode)) continue;
    for (const x of b.bans || []) {
      if (!single && !x.hero_id) continue;
      sum += x.bans || 0;
    }
  }
  return sum / 2;
}

// Aggregate ban counts across selected buckets (mirrors site fn U).
function aggregateBans(banBuckets, rankCode) {
  const acc = new Map();
  for (const bucket of banBuckets || []) {
    if (!includeBucket(bucket.rank, rankCode)) continue; // rank 0 (Quick Play) has no bans
    for (const b of bucket.bans || []) {
      if (!b.hero_id) continue;
      acc.set(b.hero_id, (acc.get(b.hero_id) || 0) + (b.bans || 0));
    }
  }
  return acc;
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) { printHelp(); return; }

  const gamemode = normalizeGamemode(args.gamemode);
  const rankCode = resolveRankCode(args.rank, gamemode);

  const browser = await chromium.launch({ headless: true });
  let payload;
  try {
    const page = await browser.newPage();
    await page.goto(CHARACTERS_URL, { waitUntil: 'networkidle', timeout: 60000 });

    // Pull season options + hero roster from the site's own runtime/bundle.
    const meta = await page.evaluate(async () => {
      // season options from the Season <select>
      const selects = [...document.querySelectorAll('select')];
      const seasonSel = selects.find(s =>
        (s.closest('.filter')?.querySelector('label')?.textContent || '').trim().toLowerCase() === 'season');
      const seasons = seasonSel
        ? [...seasonSel.options].map(o => ({ value: o.value, label: o.textContent.trim() }))
        : [];

      // hero roster (hero_id -> name/role) from the loaded JS chunks
      const jsUrls = performance.getEntriesByType('resource')
        .map(e => e.name).filter(u => u.endsWith('.js') && u.includes('rivalsmeta'));
      // The roster is embedded as `JSON.parse(`[...]`)` (a template literal), so
      // the raw source isn't valid JSON. Extract that exact call expression by
      // balancing parens, then eval it in-page so JS resolves the template
      // literal and returns the parsed array.
      const extractCall = (t, i) => {
        // find the `JSON.parse(` that precedes the array at index i
        const p = t.lastIndexOf('JSON.parse(', i);
        if (p < 0) return null;
        let depth = 0;
        for (let k = p + 'JSON.parse'.length; k < t.length; k++) {
          if (t[k] === '(') depth++;
          else if (t[k] === ')') { depth--; if (depth === 0) return t.slice(p, k + 1); }
        }
        return null;
      };

      let roster = null;
      for (const u of jsUrls) {
        let t;
        try { t = await (await fetch(u)).text(); } catch (e) { continue; }
        const i = t.indexOf('[{"hero_id":');
        if (i < 0) continue;
        const call = extractCall(t, i);
        if (!call) continue;
        try {
          // eslint-disable-next-line no-eval
          const arr = (0, eval)(call);
          if (Array.isArray(arr) && arr.length) { roster = arr; break; }
        } catch (e) { /* keep scanning */ }
      }
      return { seasons, roster };
    });

    if (!meta.roster) throw new Error('Could not locate hero roster in site bundle');

    const season = resolveSeason(args.season, meta.seasons);

    // Intercept/fetch the stats API in the page context (same-origin, past Cloudflare).
    const stats = await page.evaluate(async (sid) => {
      const r = await fetch(`/api/heroes/stats?season=${encodeURIComponent(sid)}`);
      if (!r.ok) throw new Error('stats fetch failed: ' + r.status);
      return await r.json();
    }, season.value);

    payload = { meta, season, stats };
  } finally {
    await browser.close();
  }

  const { meta, season, stats } = payload;

  // roster lookup: hero_id -> { name, role }
  const roster = new Map();
  for (const h of meta.roster) {
    if (h && h.hero_id) roster.set(h.hero_id, { name: h.name, role: h.role || null });
  }

  const heroAgg = aggregateHeroes(stats.heroes || [], rankCode);
  const banAgg = aggregateBans(stats.bans || [], rankCode);

  const pickDenom = pickDenominator(stats.heroes || [], rankCode);
  const banDenom = banDenominator(stats.bans || [], rankCode);

  const rows = [];
  for (const [heroId, h] of heroAgg) {
    if (!h.matches) continue;
    const info = roster.get(heroId) || { name: `#${heroId}`, role: null };
    const winRate = h.wr_matches ? (h.wr_wins / h.wr_matches) * 100 : 0;
    const pickRate = pickDenom ? (h.matches / pickDenom) * 100 : 0;
    const bans = banAgg.get(heroId) || 0;
    const banRate = (bans && banDenom) ? (bans / banDenom) * 100 : 0;
    const tier = tierLetter(tierScore(winRate, pickRate, banRate));
    rows.push({
      hero: info.name,
      role: info.role,
      win_rate: +winRate.toFixed(2),
      pick_rate: +pickRate.toFixed(2),
      ban_rate: +banRate.toFixed(2),
      tier,
      matches: h.matches,
    });
  }

  // default site sort: pick rate descending
  rows.sort((a, b) => b.pick_rate - a.pick_rate);

  const context = {
    rank: gamemode === 'quickplay' ? 'Quick Play (unranked)' : args.rank,
    season: season.label,
    gamemode,
  };

  let result;
  if (args.hero) {
    const want = args.hero.toLowerCase().trim();
    const match = rows.find(r => r.hero.toLowerCase() === want)
      || rows.find(r => r.hero.toLowerCase().includes(want));
    if (!match) {
      console.error(JSON.stringify({ error: `Hero "${args.hero}" not found for this filter`, context }));
      process.exit(1);
    }
    result = { context, hero: match };
  } else {
    result = { context, count: rows.length, heroes: rows };
  }

  console.log(JSON.stringify(result, null, args.pretty ? 2 : 0));
}

main().catch(err => {
  console.error(JSON.stringify({ error: err.message }));
  process.exit(1);
});
