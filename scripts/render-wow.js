const fs = require('fs');
const path = require('path');
const https = require('https');
const crypto = require('crypto');
const os = require('os');
const rc = require('./render-card.js');
const puppeteer = require('puppeteer');

const TOOLTIP_DIR = path.join(os.homedir(), '.cache', 'gamer-bot-wowhead');
const TOOLTIP_MAX_AGE_MS = 7 * 24 * 3600 * 1000;
const PAGE_TIMEOUT_MS = 30000;
const HARD_TIMEOUT_MS = 200000;

const CLASS_COLORS = {
  warrior: '#c69b6d', paladin: '#f48cba', hunter: '#aad372', rogue: '#fff468', priest: '#ffffff',
  shaman: '#0070dd', mage: '#3fc7eb', warlock: '#8788ee', druid: '#ff7c0a',
};
const QUALITY_COLORS = {
  POOR: '#9d9d9d', COMMON: '#e8e8e8', UNCOMMON: '#1eff00', RARE: '#0070dd', EPIC: '#a335ee',
  LEGENDARY: '#ff8000',
};
// The in-game paper doll: left column top to bottom, right column, then weapons.
const LEFT = ['Head', 'Neck', 'Shoulders', 'Back', 'Chest', 'Shirt', 'Tabard', 'Wrist'];
const RIGHT = ['Hands', 'Waist', 'Legs', 'Feet', 'Ring 1', 'Ring 2', 'Trinket 1', 'Trinket 2'];
const WEAPONS = ['Main Hand', 'Off Hand', 'Ranged'];

const esc = s => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;')
  .replace(/>/g, '&gt;').replace(/"/g, '&quot;');

function getJson(url) {
  return new Promise((resolve, reject) => {
    const req = https.get(url, { timeout: 10000, headers: { 'User-Agent': 'Mozilla/5.0' } }, res => {
      if (res.statusCode !== 200) { res.resume(); return reject(new Error(`HTTP ${res.statusCode}`)); }
      const chunks = [];
      res.on('data', c => chunks.push(c));
      res.on('end', () => { try { resolve(JSON.parse(Buffer.concat(chunks).toString('utf8'))); } catch (e) { reject(e); } });
    });
    req.on('timeout', () => req.destroy(new Error('timeout')));
    req.on('error', reject);
  });
}

/** Wowhead's WoW Forever tooltip for one item, cached on disk for a week. */
async function tooltip(id) {
  const file = path.join(TOOLTIP_DIR, `${id}.json`);
  try {
    if (Date.now() - fs.statSync(file).mtimeMs < TOOLTIP_MAX_AGE_MS) {
      return JSON.parse(fs.readFileSync(file, 'utf8'));
    }
  } catch (e) {  }
  try {
    const j = await getJson(`https://nether.wowhead.com/forever/tooltip/item/${id}`);
    try { fs.mkdirSync(TOOLTIP_DIR, { recursive: true }); fs.writeFileSync(file, JSON.stringify(j)); } catch (e) {  }
    return j;
  } catch (e) {
    try { return JSON.parse(fs.readFileSync(file, 'utf8')); } catch (e2) { return null; }
  }
}

/** Wowhead tooltip html trimmed for a picture: no comments, drop source, sell price or durability. */
function cleanTooltip(html) {
  return String(html || '')
    .replace(/<!--[\s\S]*?-->/g, '')
    .replace(/<div class="whtt-(extra|sellprice)[^"]*">[\s\S]*?<\/div>/g, '')
    .replace(/<br\s*\/?>\s*Durability \d+ \/ \d+/g, '')
    .replace(/<a [^>]*>/g, '').replace(/<\/a>/g, '');
}

const SET_START = /<br\s*\/?>\s*<span class="q"><a href="[^"]*item-set=/;

/**
 * The item set block shows once per set, on its first piece in paper-doll order, with the real
 * worn count, worn pieces highlighted and active bonuses green as in game. Later pieces drop it
 * (it used to repeat on every piece and made a full-set character screen twice as tall).
 */
function setBlock(html, sets, worn, seen) {
  const raw = String(html || '');
  const m = raw.match(SET_START);
  if (!m) return raw;
  const start = m.index;
  const end = raw.indexOf('</td>', start);
  const block = raw.slice(start, end < 0 ? raw.length : end);
  const name = (block.match(/item-set=[^"]*"[^>]*>([^<]+)<\/a>/) || [])[1] || '';
  if (seen.has(name)) return raw.slice(0, start) + (end < 0 ? '' : raw.slice(end));
  seen.add(name);
  const st = (sets || []).find(x => x.name === name);
  const have = st ? st.have : 0;
  let b = block;
  if (st) b = b.replace(/\(\d+\/\d+\)/, `(${st.have}/${st.total})`);
  b = b.replace(/>([^<>]+)<\/a><\/span>/g, (all, n) => worn.has(n.trim())
    ? `><span class="worn">${n}</span></a></span>` : all);
  b = b.replace(/<span>\((\d+)\) Set :/g, (all, n) => Number(n) <= have
    ? '<span class="on">(' + n + ') Set :' : all);
  return raw.slice(0, start) + b + (end < 0 ? '' : raw.slice(end));
}

function ago(ms, now) {
  const m = Math.max(0, (now - ms) / 60000);
  if (m < 60) return `${Math.round(m)}m ago`;
  if (m < 1440) return `${Math.round(m / 60)}h ago`;
  return `${Math.round(m / 1440)}d ago`;
}

const RANDOM_LINE = /<span class="q2">&lt;Random enchantment&gt;<\/span>/;

/** The Wowhead tooltip with this copy's real name, rolled stats and enchants filled in. */
function withRolls(html, g) {
  let h = String(html || '');
  if (RANDOM_LINE.test(h) && (g.stats || []).length) {
    h = h.replace(RANDOM_LINE, (g.stats || []).map(s => `<span class="q2">${esc(s)}</span>`).join('<br>'));
    if (g.name) h = h.replace(/(<!--nstart--><b class="q\d">)[^<]*(<\/b>)/, `$1${esc(g.name)}$2`);
  }
  const ench = (g.enchants || []).map(e => `<br><span class="q2">${esc(e)}</span>`).join('');
  if (ench) h = h.includes('<!--e-->') ? h.replace('<!--e-->', '<!--e-->' + ench) : h + ench;
  return h;
}

function slotCard(slot, g, tips, icons, ctx) {
  if (!g) return `<div class="tt empty"><div class="slot">${esc(slot)}</div><div class="none">empty</div></div>`;
  const t = tips[g.id];
  const q = QUALITY_COLORS[g.quality] || '#666';
  const body = t && t.tooltip ? cleanTooltip(setBlock(withRolls(t.tooltip, g), ctx.sets, ctx.worn, ctx.seen))
    : `<b style="color:${q}">${esc(g.name || ('Item ' + g.id))}</b>`;
  return `<div class="tt"><div class="slot">${esc(slot)}</div><div class="row">`
    + `<img class="ic" style="border-color:${q}" src="${icons[g.icon] || ''}"><div class="body">${body}</div></div></div>`;
}

/** The character screen: paper-doll columns of full tooltips around a big character render. */
function gearHtml(c, owner, tips, icons, now) {
  const col = CLASS_COLORS[String(c.cls || '').toLowerCase()] || '#cccccc';
  const bySlot = {};
  for (const g of c.gear || []) if (g.slot) bySlot[g.slot] = g;
  const ctx = { sets: c.sets, worn: new Set((c.gear || []).map(g => g.name)), seen: new Set() };
  const side = slots => slots
    .filter(s => bySlot[s] || !/^(Shirt|Tabard|Trinket 2|Ring 2)$/.test(s))
    .map(s => slotCard(s, bySlot[s], tips, icons, ctx)).join('');
  const left = side(LEFT);
  const right = side(RIGHT);
  const weapons = WEAPONS.filter(s => bySlot[s]).map(s => slotCard(s, bySlot[s], tips, icons, ctx)).join('');
  const spec = c.spec ? String(c.spec).replace(/\s+combat$/i, '') + ' ' : '';
  const profs = (c.profs || []).map(p => {
    const pct = p.max > 0 ? Math.min(100, (100 * p.cur) / p.max) : 0;
    return `<div class="pr"><span>${esc(p.name)}</span><div class="bar"><i style="width:${pct}%"></i></div><b>${p.cur}</b></div>`;
  }).join('');
  const portrait = icons[rc.wowPortraitUrl(c)] || '';
  const render = icons[c.render] || '';
  // Absolute time: a screen is kept until the character changes, so "2h ago" would go stale.
  const seen = c.last_login ? ` · last logout ${new Date(c.last_login).toLocaleString('en-US',
    { timeZone: 'America/New_York', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' })}` : '';
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><style>
  *{margin:0;padding:0;box-sizing:border-box}
  body{background:transparent;font-family:Inter,sans-serif;color:#eee}
  .card{--c:${col};width:1600px;padding:26px 28px 22px;border-radius:18px;
    background:radial-gradient(ellipse at 50% 40%,color-mix(in srgb,var(--c) 16%,#1b2236) 0%,#11141d 55%,#0a0b10 100%);box-shadow:0 0 0 1px #3a3f52}
  .hd{display:flex;align-items:center;gap:18px;margin-bottom:18px}
  .por{width:84px;height:84px;border-radius:14px;border:3px solid var(--c);box-shadow:0 0 18px color-mix(in srgb,var(--c) 50%,transparent)}
  .nm{font-size:40px;font-weight:800;color:var(--c);line-height:1.05}
  .cl{font-size:20px;color:#e6e6e6;margin-top:4px}.sub{font-size:16px;color:#9aa0b0;margin-top:3px}
  .hstats{margin-left:auto;display:flex;flex-direction:column;align-items:flex-end;gap:8px}
  .chips{display:flex;gap:8px}.chips span{background:rgba(0,0,0,.4);border:1px solid rgba(255,255,255,.1);border-radius:9px;padding:6px 11px;font-size:19px;font-weight:700}
  .chips em{font-style:normal;color:#9a9a9a;font-weight:500;font-size:14px;margin-right:6px}
  .attrs{display:flex;gap:16px;font-size:17px;color:#a8a8a8}.attrs b{color:#fff}
  .grid{display:grid;grid-template-columns:400px 1fr 400px;gap:16px;align-items:stretch}
  .col{display:flex;flex-direction:column;gap:10px}
  .mid{display:flex;flex-direction:column;gap:12px;min-width:0}
  .model{flex:1;min-height:640px;position:relative;overflow:hidden}
  .model img{display:none}.model canvas{position:absolute;filter:drop-shadow(0 14px 30px rgba(0,0,0,.7))}
  .weap{display:flex;gap:10px}.weap .tt{flex:1;min-width:0}
  .profs{display:grid;grid-template-columns:1fr 1fr;gap:6px 18px;padding:10px 14px;background:rgba(0,0,0,.3);border-radius:10px;border:1px solid rgba(255,255,255,.07)}
  .pr{display:flex;align-items:center;gap:8px;font-size:15px;color:#ccc}.pr span{width:96px}.pr b{width:30px;text-align:right;color:#fff}
  .bar{flex:1;height:6px;background:rgba(255,255,255,.1);border-radius:3px;overflow:hidden}.bar i{display:block;height:100%;background:var(--c)}
  .tt{background:rgba(8,12,30,.93);border:1px solid #545a70;border-radius:7px;padding:8px 11px;box-shadow:0 4px 14px rgba(0,0,0,.55)}
  .tt.empty{opacity:.45;padding:6px 11px}.none{font-size:14px;color:#888}
  .slot{font-size:11px;letter-spacing:.14em;text-transform:uppercase;color:#7f879c;margin-bottom:4px}
  .row{display:flex;gap:10px}.ic{width:44px;height:44px;border:2px solid;border-radius:6px;flex:none}
  .body{font-size:15px;line-height:1.32;color:#fff;min-width:0;font-family:Verdana,'DejaVu Sans',sans-serif}
  .body table{border-collapse:collapse;width:100%}.body td,.body th{padding:0;vertical-align:top;font-weight:400;text-align:left}
  .body th{text-align:right;padding-left:12px}.worn{color:#ffd100}.on,.on *{color:#1eff00}.body b{font-size:16.5px}
  .q0{color:#9d9d9d}.q1{color:#fff}.q2{color:#1eff00}.q3{color:#0070dd}.q4{color:#a335ee}.q5{color:#ff8000}.q{color:#ffd100}.q9{color:#71d5ff}
  .ft{color:#7c8296;font-size:14px;margin-top:14px;text-align:right}
  </style></head><body><div class="card">
  <div class="hd"><img class="por" src="${portrait}"><div>
    <div class="nm">${esc(c.name)}</div>
    <div class="cl">Level ${c.level} ${esc(spec)}${esc(c.cls || '')} · ${esc(c.gender || '')} ${esc(c.race || '')}</div>
    <div class="sub">${esc(owner)} · ${esc(c.faction || '')}${seen}</div></div>
    <div class="hstats"><div class="chips"><span><em>HP</em>${c.hp ?? 0}</span><span><em>${esc(c.power_type || 'Power')}</em>${c.power ?? 0}</span>`
      + `<span><em>iLvl</em>${c.ilvl ?? 0}</span><span><em>Armor</em>${c.armor ?? 0}</span><span><em>AP</em>${c.ap ?? 0}</span></div>
    <div class="attrs"><span>STR <b>${c.str ?? 0}</b></span><span>AGI <b>${c.agi ?? 0}</b></span><span>STA <b>${c.sta ?? 0}</b></span><span>INT <b>${c.int ?? 0}</b></span></div></div></div>
  <div class="grid"><div class="col">${left}</div>
    <div class="mid"><div class="model">${render ? `<img src="${render}">` : ''}</div>
      ${weapons ? `<div class="weap">${weapons}</div>` : ''}${profs ? `<div class="profs">${profs}</div>` : ''}</div>
    <div class="col">${right}</div></div>
  <div class="ft">tooltips from Wowhead (WoW Forever) · gear from the Blizzard API</div></div>
  <script>
  // Crop the 1600x1200 API render to the character's own pixels and fill the model box with it.
  window.addEventListener('load', () => {
    const im = document.querySelector('.model img'); if (!im) return;
    try {
      const w = im.naturalWidth, h = im.naturalHeight, cv = document.createElement('canvas');
      cv.width = w; cv.height = h; const g = cv.getContext('2d'); g.drawImage(im, 0, 0);
      const img = g.getImageData(0, 0, w, h), px = img.data;
      let x0 = w, y0 = h, x1 = -1, y1 = -1;
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        const i = (y * w + x) * 4 + 3;
        if (px[i] <= 24) { px[i] = 0; continue; }
        if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y;
      }
      if (x1 < 0) return;
      g.putImageData(img, 0, 0);
      const box = im.parentNode, W = box.clientWidth, H = box.clientHeight;
      const bw = x1 - x0 + 1, bh = y1 - y0 + 1, s = Math.min(H * 0.96 / bh, W * 0.96 / bw);
      cv.style.width = (w * s) + 'px'; cv.style.height = (h * s) + 'px';
      cv.style.left = ((W - bw * s) / 2 - x0 * s) + 'px'; cv.style.top = ((H - bh * s) / 2 - y0 * s) + 'px';
      im.replaceWith(cv);
    } catch (e) { /* leave the box empty */ }
  });
  </script></body></html>`;
}

// One character on its own, in the same panel the roster image uses.
const TILE_CSS = '<style>.card{width:500px;padding:10px;border-radius:14px}h1,.hsub,.ft,.gh{display:none}'
  + '.wrow{padding:0;border:0}.grp{padding:0;border:0}.gc .p{width:480px;max-width:none}</style>';

async function shot(browser, html, file, width, scale) {
  const page = await browser.newPage();
  try {
    await page.setViewport({ width, height: 800, deviceScaleFactor: scale });
    await page.setContent(html, { waitUntil: 'load', timeout: PAGE_TIMEOUT_MS });
    const el = await page.$('.card');
    await el.screenshot({ path: file, omitBackground: true });
  } finally {
    await page.close().catch(() => {});
  }
}

async function main() {
  const input = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
  const now = Date.now();
  const out = input.out_dir;
  fs.mkdirSync(out, { recursive: true });
  const gearFor = new Set(input.gear_for || []);
  const flat = [];
  for (const o of input.owners || []) for (const c of o.chars || []) flat.push({ owner: o.owner, c });

  const urls = new Set(rc.wowIconUrls(input));
  for (const { c } of flat) if (c.visible && c.render) urls.add(c.render);
  const icons = {};
  await Promise.all([...urls].map(async u => {
    icons[u] = await rc.cachedBase64(u, u.includes('render.worldofwarcraft') ? 3 * 3600 * 1000 : Infinity);
  }));
  const tips = {};
  const ids = new Set(flat.filter(({ c }) => gearFor.has(c.name)).flatMap(({ c }) => (c.gear || []).map(g => g.id)));
  await Promise.all([...ids].filter(Boolean).map(async id => { tips[id] = await tooltip(id); }));

  const browser = await puppeteer.launch(rc.buildLaunchOpts(rc.resolveExecPath()));
  const result = { cards: [], gear: [] };
  try {
    for (let n = 0; n < flat.length; n++) {
      const { owner, c } = flat[n];
      if (input.cards !== false) {
        const one = { owners: [{ owner, chars: [c] }] };
        const cardFile = path.join(out, `card-${n}.png`);
        await shot(browser, rc.buildWowRosterHtml(one, icons, now).replace('</head>', TILE_CSS + '</head>'), cardFile, 520, 2);
        result.cards.push(cardFile);
      }
      if (c.visible && gearFor.has(c.name)) {
        const gearFile = path.join(out, `gear-${n}.png`);
        await shot(browser, gearHtml(c, owner, tips, icons, now), gearFile, 1660, 1.25);
        result.gear.push(gearFile);
      }
    }
  } finally {
    await rc.closeBrowser(browser);
  }
  return result;
}

module.exports = { gearHtml, cleanTooltip, withRolls, setBlock, LEFT, RIGHT, WEAPONS };

if (require.main === module) {
  const watchdog = setTimeout(() => { console.error('render-wow exceeded time limit'); process.exit(1); }, HARD_TIMEOUT_MS);
  watchdog.unref();
  main()
    .then(r => { clearTimeout(watchdog); process.stdout.write(JSON.stringify(r), () => process.exit(0)); })
    .catch(e => { clearTimeout(watchdog); console.error(e); process.exit(1); });
}
