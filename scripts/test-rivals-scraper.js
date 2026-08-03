#!/usr/bin/env node
/*
 * Unit tests for the pure mapping helpers in scrape-rivalsmeta-player.js.
 *
 * Run: node --test scripts/test-rivals-scraper.js
 */

const test = require('node:test');
const assert = require('node:assert');

const {
  rankFromLevel, trnRankLabel, trnLevelFromTier, parseTrnMatch,
  buildNameToUid, TRN_MODE_IDS,
} = require('./scrape-rivalsmeta-player.js');

// Roster/map table as the scraper builds them from the rivalsmeta bundle.
const ROSTER = new Map([
  [1029, { name: 'Magik', role: 'Damage' }],
  [1059, { name: 'Elsa Bloodstone', role: 'Damage' }],
  [1020, { name: 'Mantis', role: 'Support' }],
]);
const MAP_TABLE = {
  1291: { MapName: 'EMPIRE OF ETERNAL NIGHT', ModeName: 'CONVOY' },
};

/** Real tracker.gg row for a match rivalsmeta also has. */
const TRN_ROW = {
  attributes: { id: '5514111_1785198883_1434005_11001_12', mode: 'competitive', mapId: 1434 },
  metadata: {
    mapName: '', mapModeName: 'Convergence', timestamp: '2026-07-28T00:51:33+00:00',
    duration: 720, modeName: 'Competitive', isRanked: true, winningTeamId: 0, scores: [2, 0],
  },
  segments: [{
    type: 'overview',
    attributes: { accountId: '1e20d8dc-621d-4ef2-8501-01e8c0cb5bd8' },
    metadata: {
      platformInfo: { platformUserHandle: 'Player1' },
      result: 'win', isMvp: false, isSvp: false, teamId: 0,
      heroes: [{ heroId: 1029, name: 'Magik' }, { heroId: 1059, name: 'Elsa Bloodstone' }],
    },
    stats: {
      kills: { value: 26 }, deaths: { value: 3 }, assists: { value: 3 },
      ranked: { value: 4281.0, metadata: { tierName: 'Diamond III' } },
      rankedDelta: { value: 29.0 },
    },
  }],
};

test('rank label: Roman divisions become the digits everything downstream expects', () => {
  // RivalsRankEmoji.forRankName strips a trailing \d+ to find the tier, so
  // "Diamond III" would leave it looking up "diamond iii" and finding nothing.
  assert.strictEqual(trnRankLabel('Diamond III'), 'Diamond 3');
  assert.strictEqual(trnRankLabel('Platinum I'), 'Platinum 1');
  assert.strictEqual(trnRankLabel('Grandmaster II'), 'Grandmaster 2');
  assert.strictEqual(trnRankLabel('Eternity'), 'Eternity');
  assert.strictEqual(trnRankLabel('One Above All'), 'One Above All');
  assert.strictEqual(trnRankLabel(null), null);
});

test('level round-trips through rankFromLevel', () => {
  // trnLevelFromTier is the inverse of rankFromLevel; the scoreboard emoji
  // lookup takes the raw level, which tracker.gg never sends.
  for (let lv = 1; lv <= 21; lv++) {
    assert.strictEqual(trnLevelFromTier(rankFromLevel(lv)), lv, 'level ' + lv);
  }
  assert.strictEqual(trnLevelFromTier('Eternity'), 22);
  assert.strictEqual(trnLevelFromTier('One Above All'), 23);
  assert.strictEqual(trnLevelFromTier('nonsense'), null);
});

test('mode slugs map onto the ids the Java tracker filters on', () => {
  // IGNORED_MODES in RivalsMatchTracker is {1,5,6,7}; competitive MUST be 2 or
  // rs_delta/rank are dropped as non-ranked.
  assert.strictEqual(TRN_MODE_IDS.competitive, 2);
  assert.strictEqual(TRN_MODE_IDS['quick-match'], 1);
  assert.strictEqual(TRN_MODE_IDS.tournament, 9);
});

test('a tracker.gg row parses to exactly what rivalsmeta returned for it', () => {
  const m = parseTrnMatch(TRN_ROW, ROSTER, MAP_TABLE, new Set());
  assert.strictEqual(m.match_uid, '5514111_1785198883_1434005_11001_12');
  assert.strictEqual(m.timestamp, 1785199893);
  assert.strictEqual(m.game_mode_id, 2);
  assert.strictEqual(m.mode, 'Competitive');
  assert.strictEqual(m.map_id, '1434');
  assert.strictEqual(m.duration_secs, 720);
  // heroes[] is ordered by play time, so [0] is the match's primary hero.
  assert.strictEqual(m.hero_id, 1029);
  assert.strictEqual(m.hero, 'Magik');
  assert.strictEqual(m.role, 'Damage');
  assert.strictEqual(m.result, 'W');
  assert.strictEqual(m.kills, 26);
  assert.strictEqual(m.deaths, 3);
  assert.strictEqual(m.assists, 3);
  assert.strictEqual(m.kda, 9.7);
  assert.strictEqual(m.rs_delta, 29);
  assert.strictEqual(m.rs_total, 4281);
  assert.strictEqual(m.rank, 'Diamond 3');
  assert.strictEqual(m.mvp, false);
  assert.strictEqual(m.svp, false);
});

test('round score is indexed by our teamId, not by array order', () => {
  // The losing side sits at scores[0] as often as not; reading positionally
  // silently inverts the scoreline on half of all matches.
  const ours = parseTrnMatch(TRN_ROW, ROSTER, MAP_TABLE, new Set());
  assert.strictEqual(ours.score_self, 2);
  assert.strictEqual(ours.score_enemy, 0);

  const flipped = JSON.parse(JSON.stringify(TRN_ROW));
  flipped.metadata.scores = [1, 3];
  flipped.segments[0].metadata.teamId = 1;
  flipped.segments[0].metadata.result = 'loss';
  const other = parseTrnMatch(flipped, ROSTER, MAP_TABLE, new Set());
  assert.strictEqual(other.score_self, 3);
  assert.strictEqual(other.score_enemy, 1);
  assert.strictEqual(other.result, 'L');
});

test('rivalsmeta map table wins, tracker.gg mapModeName fills the gaps', () => {
  // rivalsmeta's bundled table is missing newer maps (1434 here); tracker.gg
  // carries a mode name for them, and an empty mapName must not become "".
  const gap = parseTrnMatch(TRN_ROW, ROSTER, MAP_TABLE, new Set());
  assert.strictEqual(gap.map, null);
  assert.strictEqual(gap.mode_name, 'Convergence');

  const known = JSON.parse(JSON.stringify(TRN_ROW));
  known.attributes.mapId = 1291;
  const hit = parseTrnMatch(known, ROSTER, MAP_TABLE, new Set());
  assert.strictEqual(hit.map, 'EMPIRE OF ETERNAL NIGHT');
  assert.strictEqual(hit.mode_name, 'CONVOY');
});

test('seen set is honoured by match_uid', () => {
  const seen = new Set(['5514111_1785198883_1434005_11001_12']);
  assert.strictEqual(parseTrnMatch(TRN_ROW, ROSTER, MAP_TABLE, seen).seen, true);
  assert.strictEqual(parseTrnMatch(TRN_ROW, ROSTER, MAP_TABLE, new Set()).seen, false);
});

test('non-competitive modes drop the ranked fields', () => {
  const qp = JSON.parse(JSON.stringify(TRN_ROW));
  qp.attributes.mode = 'quick-match';
  const m = parseTrnMatch(qp, ROSTER, MAP_TABLE, new Set());
  assert.strictEqual(m.game_mode_id, 1);
  assert.strictEqual(m.rs_delta, null);
  assert.strictEqual(m.rs_total, null);
  assert.strictEqual(m.rank, null);
});

test('unknown hero ids degrade to the tracker.gg name rather than throwing', () => {
  const odd = JSON.parse(JSON.stringify(TRN_ROW));
  odd.segments[0].metadata.heroes = [{ heroId: 9999, name: 'Someone New' }];
  const m = parseTrnMatch(odd, ROSTER, MAP_TABLE, new Set());
  assert.strictEqual(m.hero_id, 9999);
  assert.strictEqual(m.hero, 'Someone New');
  assert.strictEqual(m.role, null);
});

test('name->uid map covers the player and their duos', () => {
  // tracker.gg identifies players by an opaque GUID, so the scoreboard can only
  // highlight tracked players by matching IGN back to a rivalsmeta uid.
  const payload = {
    player: { info: { name: 'Player1' } },
    teammates: [
      { info: { player_uid: 384076188, nick_name: 'Player3' }, matches: 9, win: 5 },
      { info: { player_uid: null, nick_name: 'Ghost' }, matches: 1, win: 0 },
    ],
  };
  const map = buildNameToUid(payload, '1404174882');
  assert.strictEqual(map.get('player1'), '1404174882');
  assert.strictEqual(map.get('player3'), '384076188');
  assert.strictEqual(map.get('ghost'), undefined); // no uid - can't be highlighted
});
