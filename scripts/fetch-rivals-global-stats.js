#!/usr/bin/env node
/**
 * Pulls rivalsmeta's GLOBAL hero statistics into data/rivals_global_stats.json.
 *
 * Why this exists
 * ---------------
 * The win-odds estimator used to learn matchup effects from a tracked player's
 * OWN history - often 2-5 games against a given hero. That is hopeless: the
 * sampling noise on 5 games is +/-22pp, far larger than any real effect. These
 * two endpoints hand us the same quantities computed over millions of games.
 *
 * Endpoints (Nuxt payloads, no auth, no browser needed)
 * -----------------------------------------------------
 *   /characters/<any-slug>/matchups/_payload.json
 *       The ENTIRE 54x54 hero-vs-hero matrix. The slug is irrelevant - every
 *       hero's page ships the identical matrix, so this is ONE request, not 54.
 *       Perfectly symmetric: m[a][b].matches == m[b][a].matches and
 *       wins[a][b] + wins[b][a] == matches. ~45M hero-games (long window).
 *   /characters/_payload.json
 *       Per-rank hero totals (mirror-excluded win rates), hero x map tables,
 *       ban rates and team-up records. Season-scoped, ~9.7M hero-games.
 *
 * The two cover DIFFERENT populations (45M vs 9.7M, and their win rates differ
 * by 1-4pp), so they are not interchangeable. We take each one's strength:
 *   - hero STRENGTH from /characters/  (current season, mirror-excluded)
 *   - matchup INTERACTION from the matrix (needs volume; more stable anyway)
 *
 * Nuxt payload format: a flat array where every object's values are INDICES
 * into that same array. resolve() walks it back into real JSON.
 *
 * Run weekly-ish. Balance patches move these numbers, individual days do not.
 */

const fs = require('fs');
const path = require('path');

const MATCHUPS_URL =
  'https://rivalsmeta.com/characters/mantis/matchups/_payload.json';
const CHARACTERS_URL = 'https://rivalsmeta.com/characters/_payload.json';
const OUT = path.join(__dirname, '..', 'data', 'rivals_global_stats.json');
/** Neither payload carries hero NAMES - only ids. This file has both. */
const EMOJI_FILE = path.join(__dirname, '..', 'data', 'rivals_hero_emojis.json');

/** Minimum games before a cell is trusted at all. */
const MIN_HERO_GAMES = 300;
const MIN_CELL_GAMES = 200;

async function getJson(url) {
  const r = await fetch(url, {
    cache: 'reload',
    headers: { 'user-agent': 'Mozilla/5.0 gamer-bot/1.0' },
  });
  if (!r.ok) throw new Error(`fetch failed ${r.status} for ${url}`);
  return await r.json();
}

/** Walks a Nuxt flat payload back into ordinary nested JSON. */
function resolve(flat, i, depth = 0) {
  if (depth > 40) return null;
  const v = flat[i];
  if (Array.isArray(v)) return v.map((j) => resolve(flat, j, depth + 1));
  if (v && typeof v === 'object') {
    const out = {};
    for (const [k, j] of Object.entries(v)) out[k] = resolve(flat, j, depth + 1);
    return out;
  }
  return v;
}

/** The single data object hanging off the payload's opaque hash key. */
function rootOf(flat) {
  const holder = flat[2];
  const key = Object.keys(holder)[0];
  return resolve(flat, holder[key]);
}

const logit = (p) => Math.log(Math.min(Math.max(p, 1e-9), 1 - 1e-9)
  / (1 - Math.min(Math.max(p, 1e-9), 1 - 1e-9)));

/**
 * Bradley-Terry style strength fit on the head-to-head matrix:
 * logit(WR[a][b]) ~= s[a] - s[b]. Solved by repeated averaging, which converges
 * in a few dozen passes on a matrix this dense. Mean-centred.
 *
 * These strengths are used ONLY to define the interaction residual, so that the
 * residual is internally consistent with the matrix it came from.
 */
function fitStrengths(matrix) {
  const ids = Object.keys(matrix);
  const s = Object.fromEntries(ids.map((a) => [a, 0]));
  for (let pass = 0; pass < 400; pass++) {
    const next = {};
    for (const a of ids) {
      let acc = 0;
      let n = 0;
      for (const b of ids) {
        if (a === b) continue;
        const c = matrix[a][b];
        if (!c || c.matches < MIN_CELL_GAMES) continue;
        acc += logit(c.wins / c.matches) + s[b];
        n++;
      }
      next[a] = n > 0 ? acc / n : 0;
    }
    const mean = ids.reduce((t, a) => t + next[a], 0) / ids.length;
    for (const a of ids) s[a] = next[a] - mean;
  }
  return s;
}

/**
 * Hero id -> display name, recovered from the emoji map. That file holds both
 * {@code "1011": "<:mr_hulk:...>"} and {@code "name:hulk": "<:mr_hulk:...>"},
 * so the emoji string itself is the join key. Names are stored alongside the
 * numbers so the data file is readable on its own - the bot answers matchup
 * questions straight out of it and should not need a second lookup table.
 */
function heroNames() {
  try {
    const m = JSON.parse(fs.readFileSync(EMOJI_FILE, 'utf8'));
    const byEmoji = {};
    for (const [k, v] of Object.entries(m)) {
      if (k.startsWith('name:')) byEmoji[v] = k.slice(5);
    }
    const out = {};
    for (const [k, v] of Object.entries(m)) {
      if (!k.startsWith('name:') && byEmoji[v]) out[k] = byEmoji[v];
    }
    return out;
  } catch (e) {
    process.stderr.write(`hero names unavailable (${e.message}) - ids only\n`);
    return {};
  }
}

async function main() {
  const [mFlat, cFlat] = await Promise.all([
    getJson(MATCHUPS_URL),
    getJson(CHARACTERS_URL),
  ]);

  // ── hero-vs-hero matrix ──
  const mRoot = mFlat[2];
  const mOuter = resolve(mFlat, mRoot[Object.keys(mRoot)[0]]);
  const matrix = {};
  for (const [a, row] of Object.entries(mOuter)) {
    matrix[a] = {};
    for (const [b, cell] of Object.entries(row)) {
      matrix[a][b] = { matches: cell.matches, wins: cell.wins };
    }
  }
  const sMatrix = fitStrengths(matrix);

  // ── season hero totals, all ranks pooled ──
  const cRoot = rootOf(cFlat);
  const pooled = {};
  for (const tier of cRoot.heroes || []) {
    for (const h of tier.heroes || []) {
      if (h.hero_id == null) continue; // one anonymous placeholder row exists
      const k = String(h.hero_id);
      const acc = pooled[k] || (pooled[k] = { wr_matches: 0, wr_wins: 0 });
      acc.wr_matches += h.wr_matches || 0;
      acc.wr_wins += h.wr_wins || 0;
    }
  }
  const heroes = {};
  const raw = {};
  for (const [k, v] of Object.entries(pooled)) {
    if (v.wr_matches < MIN_HERO_GAMES) continue;
    raw[k] = logit(v.wr_wins / v.wr_matches);
  }
  const keys = Object.keys(raw);
  const mean = keys.reduce((t, k) => t + raw[k], 0) / keys.length;
  const names = heroNames();
  for (const k of keys) {
    heroes[k] = {
      name: names[k] || null,
      strength: +(raw[k] - mean).toFixed(5),
      win_rate: +(pooled[k].wr_wins / pooled[k].wr_matches).toFixed(4),
      matches: pooled[k].wr_matches,
      wins: pooled[k].wr_wins,
    };
  }

  // ── interaction residuals: what is left of a matchup once BOTH heroes'
  //    general strength is removed. This is the genuine counter-pick term. ──
  const matchups = {};
  for (const [a, row] of Object.entries(matrix)) {
    const out = {};
    for (const [b, cell] of Object.entries(row)) {
      if (a === b || cell.matches < MIN_CELL_GAMES) continue;
      const resid = logit(cell.wins / cell.matches) - (sMatrix[a] - sMatrix[b]);
      out[b] = { i: +resid.toFixed(5), n: cell.matches };
    }
    if (Object.keys(out).length) matchups[a] = out;
  }

  const payload = {
    _comment: 'Generated by scripts/fetch-rivals-global-stats.js - do not hand edit. '
      + 'This file is REPLACED wholesale on every pull, never appended to.',
    _how_to_use: {
      units: 'strength and i are LOG-ODDS (logits), mean-centred across heroes',
      one_v_one: 'P(a beats b) = sigmoid(strength[a] - strength[b] + matchups[a][b].i)',
      team: 'P(our team wins) = sigmoid(0.7 * (sum strength[ours] - sum strength[theirs]))',
      sigmoid: '1 / (1 + exp(-x))',
      note: 'strength sd is ~0.145 and interaction sd ~0.053, so hero strength '
        + 'dominates counter-picking by roughly 3 to 1. Maps carry no signal and '
        + 'are deliberately not stored.',
    },
    fetched_at: Math.floor(Date.now() / 1000),
    source_timestamp: cRoot.timestamp || null,
    season: cRoot.season != null ? cRoot.season : null,
    hero_games: Object.values(pooled).reduce((t, v) => t + v.wr_matches, 0),
    matchup_games: Object.values(matrix)
      .reduce((t, r) => t + Object.values(r).reduce((u, c) => u + c.matches, 0), 0),
    heroes,
    matchups,
  };

  fs.mkdirSync(path.dirname(OUT), { recursive: true });
  fs.writeFileSync(OUT, JSON.stringify(payload, null, 1));

  const sd = Math.sqrt(keys.reduce((t, k) => t + (raw[k] - mean) ** 2, 0) / keys.length);
  const ints = Object.values(matchups).flatMap((r) => Object.values(r).map((c) => c.i));
  const isd = Math.sqrt(ints.reduce((t, x) => t + x * x, 0) / ints.length);
  process.stderr.write(
    `season ${payload.season}  heroes ${keys.length}  `
    + `hero-games ${payload.hero_games}  matchup-games ${payload.matchup_games}\n`
    + `strength sd ${sd.toFixed(4)} logit (${(sd / 4 * 100).toFixed(2)} pp)  `
    + `interaction sd ${isd.toFixed(4)} logit (${(isd / 4 * 100).toFixed(2)} pp)\n`
    + `wrote ${OUT}\n`);
}

main().catch((e) => {
  process.stderr.write(String((e && e.stack) || e) + '\n');
  process.exit(1);
});
