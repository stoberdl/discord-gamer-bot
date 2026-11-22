#!/usr/bin/env node
/*
 * Unit tests for the puppeteer launch configuration in render-card.js.
 *
 * Run: node --test scripts/test-render-card.js
 */

const test = require('node:test');
const assert = require('node:assert');

const {
  buildLaunchOpts, resolveExecPath, renderOnce, closeBrowser, HARD_TIMEOUT_MS,
} = require('./render-card.js');

test('protocolTimeout fails a wedged CDP call inside one attempt, so the retry can run', () => {
  // Was 120s - longer than the whole 100s budget - so a single stuck call ate every
  // attempt and three Letterboxd cards in a row fell back to plain text.
  const { ATTEMPT_TIMEOUT_MS } = require('./render-card.js');
  const opts = buildLaunchOpts();
  assert.ok(opts.protocolTimeout > 0);
  assert.ok(opts.protocolTimeout < ATTEMPT_TIMEOUT_MS,
    'protocolTimeout must be shorter than one attempt or the retry is dead');
});

test('headless + hardening args are preserved, and single-process is gone', () => {
  const opts = buildLaunchOpts();
  assert.strictEqual(opts.headless, true);
  // Sandbox/dev-shm flags are required for rendering on this host.
  assert.ok(opts.args.includes('--no-sandbox'), '--no-sandbox missing');
  assert.ok(opts.args.includes('--disable-setuid-sandbox'), '--disable-setuid-sandbox missing');
  assert.ok(opts.args.includes('--disable-dev-shm-usage'), '--disable-dev-shm-usage missing');
  assert.ok(!opts.args.includes('--single-process'), '--single-process is unsupported and hangs');
});

test('every attempt plus the image fetches fits inside the hard timeout', () => {
  const { ATTEMPT_TIMEOUT_MS, MAX_ATTEMPTS, IMAGE_FETCH_TIMEOUT_MS } = require('./render-card.js');
  assert.ok(MAX_ATTEMPTS >= 2, 'need at least one retry');
  assert.ok(IMAGE_FETCH_TIMEOUT_MS + MAX_ATTEMPTS * ATTEMPT_TIMEOUT_MS < HARD_TIMEOUT_MS,
    'the last attempt must get to run before the watchdog kills the process');
});

test('attemptWithDeadline rejects a hung attempt instead of waiting on it', async () => {
  const { attemptWithDeadline } = require('./render-card.js');
  const puppeteer = require('puppeteer');
  const realLaunch = puppeteer.launch;
  puppeteer.launch = () => new Promise(() => {}); // a launch that never returns
  try {
    const t0 = Date.now();
    await assert.rejects(attemptWithDeadline('<div class="card"></div>', {}, 200), /exceeded 200ms/);
    assert.ok(Date.now() - t0 < 2000);
  } finally {
    puppeteer.launch = realLaunch;
  }
});

test('executablePath is only set when a real browser path is resolved', () => {
  // A bogus executablePath would make puppeteer.launch throw; when none is
  // found we must leave it unset so puppeteer picks its bundled Chromium.
  assert.strictEqual(buildLaunchOpts(undefined).executablePath, undefined);
  assert.strictEqual(buildLaunchOpts('/usr/bin/chromium').executablePath, '/usr/bin/chromium');
});

test('resolveExecPath returns a string path or undefined, never throws', () => {
  const p = resolveExecPath();
  assert.ok(p === undefined || typeof p === 'string');
});

test('renderOnce is exported so main() can retry a failed attempt on a fresh browser', () => {
  // The retry path in main() depends on renderOnce being an awaitable that
  // fully owns one browser lifecycle; guard against it being dropped.
  assert.strictEqual(typeof renderOnce, 'function');
});


test('a hard timeout bounds the whole render and fires before the caller gives up', () => {
  // Java's DiscordCommandExecutor.RENDER_TIMEOUT_SECONDS is 90s. Ours must be
  // lower so node aborts itself first and the caller gets a real exit code and
  // stderr, rather than being killed mid-flight with no explanation.
  assert.ok(HARD_TIMEOUT_MS > 0, 'hard timeout must be set');
  assert.ok(HARD_TIMEOUT_MS < 120000,
    'hard timeout must fire before the 120s Java backstop in BOTH callers '
    + '(DiscordCommandExecutor and LetterboxdTracker) - if it does not, the JVM kills node '
    + 'before this watchdog can log the stall or SIGKILL a wedged Chromium');
});

test('closeBrowser resolves normally when the browser closes cleanly', async () => {
  let killed = false;
  const browser = {
    close: async () => {},
    process: () => ({ kill: () => { killed = true; } }),
  };
  await closeBrowser(browser);
  assert.strictEqual(killed, false, 'a clean close must not SIGKILL the browser');
});

test('closeBrowser SIGKILLs Chromium when the graceful close hangs', async () => {
  // The exact 8.5-minute stall: close() never settles. Without the race here
  // the await sits forever and no timeout in the process can end it.
  let signal = null;
  const browser = {
    close: () => new Promise(() => {}), // never resolves
    process: () => ({ kill: sig => { signal = sig; } }),
  };
  await closeBrowser(browser);
  assert.strictEqual(signal, 'SIGKILL', 'a stalled close must escalate to SIGKILL');
});

test('closeBrowser survives a browser with no process handle', async () => {
  const browser = { close: () => new Promise(() => {}), process: () => null };
  await closeBrowser(browser); // must not throw
});

test('wow_roster groups by owner, ghosts unseen chars, colours gear by quality', () => {
  const { buildWowRosterHtml, wowIconUrls, wowPortraitUrl } = require('./render-card.js');
  const d = { owners: [
    { owner: 'member2', chars: [
      { name: 'Player5', visible: true, level: 11, cls: 'Warrior', race: 'Night Elf',
        gender: 'Female', faction: 'Alliance', hp: 250, power: 100, power_type: 'Rage', ilvl: 3,
        armor: 497, ap: 77, str: 32, agi: 33, sta: 33, int: 21, last_login: 1000,
        render: 'https://r/peach.png',
        gear: [{ icon: 'https://x/1.jpg', quality: 'UNCOMMON' }],
        profs: [{ name: 'Skinning', cur: 69, max: 75 }] },
      { name: 'Jessica Breach', visible: false },
    ] },
  ] };
  const html = buildWowRosterHtml(d, { 'https://r/peach.png': 'data:image/png;base64,QQ' },
    1000 + 3 * 3600 * 1000);
  assert.ok(html.includes('logged out 3h ago'));
  assert.ok(html.includes('<div class="rend"><img src="data:image/png;base64,QQ"></div>'));
  assert.strictEqual(buildWowRosterHtml({ owners: [{ owner: 'x', chars: [{ ...d.owners[0].chars[0],
    render: null }] }] }, {}, 0).includes('class="rend"'), false, 'no render, no box');
  assert.ok(html.includes('>member2<'));
  assert.ok(html.includes('Lv 11 Warrior'));
  assert.ok(html.includes('Jessica Breach</div><div class="sub">not visible yet · probably under level 10'));
  assert.ok(html.includes('#1eff00'), 'uncommon gear border');
  assert.ok(!html.includes('class="sets"'), 'no sets, no set line');
  const withSet = buildWowRosterHtml({ owners: [{ owner: 'x', chars: [{ ...d.owners[0].chars[0],
    sets: [{ name: 'Defias Leather', have: 2, total: 5, active: ['+5 Arcane Resistance.'] }] }] }] }, {}, 0);
  assert.ok(withSet.includes('<b>Defias Leather 2/5</b> · +5 Arcane Resistance.'), 'set line');
  assert.ok(html.includes('#C69B6D'), 'warrior colour');
  assert.ok(!html.includes('@'));
  assert.ok(html.includes('.ft{color:#ffffff;font-size:15px'), 'updated footer white + larger');
  assert.strictEqual(wowPortraitUrl(d.owners[0].chars[0]),
    'https://wow.zamimg.com/images/wow/icons/large/race_nightelf_female.jpg');
  assert.strictEqual(wowPortraitUrl({ race: 'High Order Skyborne', gender: 'Female' }),
    'https://wow.zamimg.com/images/wow/icons/large/race_skyborne_female.jpg');
  const urls = wowIconUrls(d);
  assert.ok(urls.includes('https://x/1.jpg'));
  assert.strictEqual(urls.length, 3, 'portrait + class icon + gear, nothing for the unseen char');
});

test('wow_roster packs owner groups into wide rows of up to 4 cards, in order', () => {
  const { wowRows, buildWowRosterHtml } = require('./render-card.js');
  const o = (owner, n) => ({ owner, chars: Array.from({ length: n }, (_, i) => ({ name: owner + i, visible: false })) });
  const rows = wowRows([o('owner', 2), o('member2', 3), o('member5', 1), o('member4', 1), o('evan', 1)]);
  assert.deepStrictEqual(rows.map(r => r.owners.map(x => x.owner)),
    [['owner', 'member5', 'member4'], ['member2', 'evan']]);
  assert.deepStrictEqual(wowRows([o('big', 6)]).map(r => r.n), [6], 'a big owner keeps one group');
  const html = buildWowRosterHtml({ owners: [o('a', 1), o('b', 1)] }, {}, 0);
  assert.strictEqual((html.match(/class="wrow"/g) || []).length, 1);
  assert.strictEqual((html.match(/class="grp"/g) || []).length, 2);
  assert.ok(buildWowRosterHtml({ owners: [o('s', 2)] }, {}, 0).includes('class="grp" style="width:944px"'),
    'two cards sit side by side, not stacked');
});

test('wow_roster cards show guild, XP, talent split and the hunter pet with its model', () => {
  const { wowCardExtras, wowTalentSplit, wowIconUrls } = require('./render-card.js');
  const c = { name: 'Jessica Fletch', visible: true, level: 23, guild: 'cat enthusiasts cafe',
    xp: { cur: 4701, next: 29400 },
    talent_trees: [{ icon: 'bm.jpg', spent: 14 }, { icon: 'mm.jpg', spent: 0 }, { icon: 'sv.jpg', spent: 0 }],
    pets: [{ name: 'Birdio', level: 23, species: 'Shadowgale Shriekling', family: 'Bird of Prey',
      active: true, icon: 'pet.jpg', family_icon: 'fam.jpg' }] };
  const icons = { 'pet.jpg': 'data:P', 'fam.jpg': 'data:F', 'bm.jpg': 'data:B' };
  assert.deepStrictEqual(wowTalentSplit(c), { text: '14/0/0', spent: 14, free: 0 });
  assert.strictEqual(wowTalentSplit({ level: 27, talent_trees: [{ spent: 17 }] }).free, 1, 'one unspent');
  const x = wowCardExtras(c, icons);
  assert.ok(x.guild.includes('&lt;cat enthusiasts cafe&gt;'));
  assert.ok(x.xp.includes('XP 4,701 / 29,400 · 15%'));
  assert.ok(x.talents.includes('<b>14/0/0</b>'));
  assert.ok(x.petModel.includes('class="petm"><img src="data:P"'), 'pet game model next to the character');
  assert.ok(x.petRow.includes('<b>Birdio</b> <span>Lv 23 Bird of Prey</span>'));
  assert.ok(x.petRow.includes('Shadowgale Shriekling'));
  assert.strictEqual(wowCardExtras({ name: 'x', level: 5 }, {}).petRow, '', 'no pet, no row');
  assert.ok(!x.xp.includes('rested'), 'no logout time, no rested estimate');
  const urls = wowIconUrls({ owners: [{ chars: [{ ...c, race: 'Night Elf', gender: 'Female', cls: 'Hunter' }] }] });
  assert.ok(urls.includes('pet.jpg') && urls.includes('fam.jpg') && urls.includes('bm.jpg'));
});

test('wow_roster XP bar fills in an estimated rested share from logout time', () => {
  const { wowCardExtras, wowRestedEst } = require('./render-card.js');
  const H = 3600000;
  const c = { name: 'a', level: 23, xp: { cur: 4701, next: 29400 }, last_login: 1000 };
  assert.strictEqual(wowRestedEst(c, 1000 + 8 * H), 1470, '5% of bar per 8h');
  assert.strictEqual(wowRestedEst(c, 1000 + 1000 * H), 44100, 'capped at 1.5 bars');
  assert.strictEqual(wowRestedEst({ ...c, xp: { cur: 0, next: 0 } }, 1000 + 8 * H), 0, 'max level: none');
  assert.strictEqual(wowRestedEst({ ...c, well_rested: 5 }, 1000 + 8 * H), 1764, 'Well Rested 5/5: +20% rate');
  assert.strictEqual(wowRestedEst({ ...c, well_rested: 5 }, 1000 + 1000 * H), 52920, 'Well Rested 5/5: +20% cap');
  assert.strictEqual(wowRestedEst({ ...c, rested_base: 10000 }, 1000 + 8 * H), 11470, 'carried pool + accrual');
  assert.strictEqual(wowRestedEst({ ...c, rested_base: 44000 }, 1000 + 8 * H), 44100, 'carried pool still capped');
  const html = require('./render-card.js').buildWowRosterHtml(
    { owners: [{ owner: 'owner', well_rested: 5, chars: [{ ...c, visible: true, cls: 'Druid' }] }] }, {}, 1000 + 8 * H);
  assert.ok(html.includes('~1,764 rested'), 'owner rank reaches the card');
  const x = wowCardExtras(c, {}, 1000 + 8 * H);
  assert.ok(x.xp.includes('~1,470 rested'));
  assert.ok(x.xp.includes('<u style="left:'), 'rested segment drawn after the XP fill');
  assert.ok(/width:84\.\d+%"><\/u>/.test(wowCardExtras(c, {}, 1000 + 1000 * H).xp), 'segment stops at the bar end');
});

test('wow_roster profession rows show tier and icon; no title in the picture', () => {
  const rc = require('./render-card.js');
  const c = { name: 'Purr', visible: true, level: 27, cls: 'Druid', profs: [{ name: 'Alchemy', cur: 225, max: 225 }],
    professions: [{ name: 'Alchemy', tier: 'Expert', icon: 'alc.jpg' }] };
  const html = rc.buildWowRosterHtml({ owners: [{ owner: 'owner', chars: [c] }] }, { 'alc.jpg': 'data:A' }, Date.now());
  assert.ok(html.includes('<img class="pi" src="data:A">'));
  assert.ok(html.includes('>Expert</em>'));
  assert.ok(!html.includes('<h1>'), 'title lives in the message text now');
  assert.ok(rc.wowIconUrls({ owners: [{ chars: [c] }] }).includes('alc.jpg'));
});
