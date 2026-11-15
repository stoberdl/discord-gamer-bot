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
  } catch (e) { /* not cached yet */ }
  try {
    const j = await getJson(`https://nether.wowhead.com/forever/tooltip/item/${id}`);
    try { fs.mkdirSync(TOOLTIP_DIR, { recursive: true }); fs.writeFileSync(file, JSON.stringify(j)); } catch (e) { /* best effort */ }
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
function baseGearHtml(c, owner, tips, icons, now) {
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


const fmt = n => (n == null ? '–' : Number(n).toLocaleString('en-US'));
const pct = (v, d = 2) => (v == null ? '–' : `${Number(v).toFixed(d)}%`);
const STANDING = {
  Hated: '#cc2222', Hostile: '#ff4444', Unfriendly: '#ee6622', Neutral: '#e6d300',
  Friendly: '#00cc33', Honored: '#00e0a0', Revered: '#00c8ff', Exalted: '#c27cff',
};
const RES = { arcane: '#e8e8ff', fire: '#ff6a2a', frost: '#6fc3ff', nature: '#5fe05f', shadow: '#b07cff' };

/** "0/17/0" with each tree's points, plus unspent (talent points = level - 9). */
function talentSplit(c) {
  const t = c.talent_trees || [];
  const spent = t.reduce((a, x) => a + x.spent, 0);
  const free = Math.max(0, (c.level || 0) - 9 - spent);
  return { text: t.map(x => x.spent).join('/'), spent, free, top: t.slice().sort((a, b) => b.spent - a.spent)[0] };
}

// ---------- character screen v2 ----------
const SHEET_CSS = `<style>
.hd .gld{font-size:17px;color:#ffd27a;margin-top:3px}
.xpw{margin:-4px 0 16px;position:relative;height:18px;background:rgba(0,0,0,.5);border:1px solid rgba(255,255,255,.12);border-radius:9px;overflow:hidden}
.xpw i{position:absolute;inset:0 auto 0 0;background:linear-gradient(90deg,#6a35c0,#b67cff)}
.xpw span{position:relative;display:block;text-align:center;font-size:13px;line-height:16px;font-weight:700;color:#fff;text-shadow:0 1px 2px #000}
.lower{display:grid;grid-template-columns:1.3fr 1.3fr 1fr 1fr;gap:14px;margin-top:16px;align-items:start}
.pn{background:rgba(8,12,30,.88);border:1px solid #454b62;border-radius:10px;padding:12px 14px}
.pn h3{font-size:12px;letter-spacing:.16em;text-transform:uppercase;color:#ffd100;margin-bottom:8px;font-weight:700}
.pn h4{font-size:11px;letter-spacing:.12em;text-transform:uppercase;color:#7f879c;margin:10px 0 4px}
.two>div>h4:first-child{margin-top:0}.two{align-items:start}
.kv{display:grid;grid-template-columns:1fr auto;gap:2px 10px;font-size:14.5px;color:#c9cbd6;white-space:nowrap}
.kv b{color:#fff;text-align:right;font-weight:600}
.two{display:grid;grid-template-columns:1fr 1fr;gap:0 18px}
.res{display:flex;gap:6px}.res span{flex:1;text-align:center;border-radius:7px;padding:4px 0;font-size:15px;font-weight:700;background:rgba(0,0,0,.4);border:1px solid}
.res em{display:block;font-style:normal;font-size:10px;letter-spacing:.08em;text-transform:uppercase;opacity:.85;font-weight:500}
.boss{display:flex;flex-wrap:wrap;gap:5px;margin-top:4px}.boss span{font-size:12.5px;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.1);border-radius:6px;padding:2px 7px;color:#ddd}.boss b{color:#ffd100}
.rep{display:grid;grid-template-columns:1fr 118px;gap:3px 10px;align-items:center;font-size:14px;color:#ddd}
.rep .rb{height:14px;border-radius:4px;background:rgba(255,255,255,.08);position:relative;overflow:hidden}
.rep .rb i{position:absolute;inset:0 auto 0 0}.rep .rb span{position:relative;display:block;font-size:10px;line-height:14px;text-align:center;color:#fff;font-weight:700;text-shadow:0 1px 2px #000}
.trees{display:flex;flex-direction:column;gap:6px}
.trees div{display:flex;align-items:center;gap:8px;font-size:15px;color:#bbb}.trees img{width:30px;height:30px;border-radius:6px;border:1px solid #555}
.trees .off img{filter:grayscale(1);opacity:.45}.trees b{margin-left:auto;color:#fff;font-size:17px}
.trees .free{color:#ffd100;font-size:14px}
.pet{display:flex;gap:10px;align-items:center;margin-top:4px}.pet img,.pet canvas{width:76px;height:76px;flex:none;border-radius:10px;border:2px solid #aad372;object-fit:cover;background:#000}
.pet .pn2{font-size:17px;font-weight:700;color:#fff}.pet .ps{font-size:13.5px;color:#aab}
.mts{display:flex;flex-direction:column;gap:6px;margin-top:4px}.mts div{display:flex;gap:8px;align-items:center;font-size:14.5px;color:#ddd}
.mts img,.mts canvas{width:52px;height:52px;flex:none;border-radius:8px;border:1px solid #666;object-fit:cover;background:#000}
.qs{display:flex;gap:10px}.qs span{flex:1;background:rgba(0,0,0,.35);border-radius:8px;padding:6px;text-align:center;font-size:12px;color:#aab}.qs b{display:block;font-size:22px;color:#fff}
</style>`;

// Pet and mount renders are a small model on a dark backdrop: crop to the pixels that differ from
// the backdrop (corner colour) and draw that square, so the creature fills its frame.
const CROP_JS = `<script>window.addEventListener('load',()=>{for(const im of document.querySelectorAll('img.crop')){try{
const w=im.naturalWidth,h=im.naturalHeight;if(!w)continue;const cv=document.createElement('canvas');cv.width=w;cv.height=h;
const g=cv.getContext('2d');g.drawImage(im,0,0);const d=g.getImageData(0,0,w,h).data;const bg=[d[0],d[1],d[2]];
let x0=w,y0=h,x1=-1,y1=-1;for(let y=0;y<h;y++)for(let x=0;x<w;x++){const i=(y*w+x)*4;
if(Math.abs(d[i]-bg[0])+Math.abs(d[i+1]-bg[1])+Math.abs(d[i+2]-bg[2])>40){if(x<x0)x0=x;if(x>x1)x1=x;if(y<y0)y0=y;if(y>y1)y1=y;}}
if(x1<0)continue;const side=Math.max(x1-x0,y1-y0)*1.12,cx=(x0+x1)/2,cy=(y0+y1)/2;const o=document.createElement('canvas');o.width=o.height=160;
const og=o.getContext('2d');og.fillStyle='rgb('+bg.join(',')+')';og.fillRect(0,0,160,160);og.drawImage(cv,cx-side/2,cy-side/2,side,side,0,0,160,160);
o.className=im.className;o.style.cssText=getComputedStyle(im).cssText;im.replaceWith(o);}catch(e){}}});</script>`;

function statsPanel(c) {
  const s = c.stats2 || {};
  const mh = s.mh || {};
  const oh = s.oh || {};
  const wpn = (label, w) => (w && w.speed ? `<span>${label}</span><b>${Math.round(w.min)}–${Math.round(w.max)}</b>`
    + `<span style="padding-left:12px;color:#8f95a8">speed · dps</span><b>${Number(w.speed).toFixed(2)} · ${Number(w.dps).toFixed(1)}</b>` : '');
  const hasOff = (c.gear || []).some(g => g.slot === 'Off Hand');
  const res = Object.entries(s.resist || {}).map(([k, v]) => `<span style="border-color:${RES[k]};color:${RES[k]}"><em>${k}</em>${v ?? 0}</span>`).join('');
  return `<div class="pn"><h3>Character stats</h3><div class="two">
    <div><h4>Base</h4><div class="kv"><span>Strength</span><b>${c.str}</b><span>Agility</span><b>${c.agi}</b><span>Stamina</span><b>${c.sta}</b><span>Intellect</span><b>${c.int}</b><span>Spirit</span><b>${c.spi ?? '–'}</b></div>
      <h4>Defense</h4><div class="kv"><span>Armor</span><b>${fmt(c.armor)}</b><span>Defense</span><b>${s.defense ?? '–'}</b><span>Dodge</span><b>${pct(s.dodge)}</b><span>Parry</span><b>${pct(s.parry)}</b><span>Block</span><b>${pct(s.block)}</b></div></div>
    <div><h4>Melee</h4><div class="kv"><span>Attack power</span><b>${c.ap}</b><span>Crit</span><b>${pct(s.melee_crit)}</b></div>
      <div class="kv" style="margin-top:2px">${wpn('Main hand', mh)}${hasOff ? wpn('Off hand', oh) : ''}</div>
      <h4>Ranged</h4><div class="kv"><span>Crit</span><b>${pct(s.ranged_crit)}</b></div>
      <h4>Spell</h4><div class="kv"><span>Spell power</span><b>${s.spell_power ?? '–'}</b><span>Crit</span><b>${pct(s.spell_crit)}</b><span>Mana regen</span><b>${s.mana_regen != null ? Math.round(s.mana_regen) + ' / 5s' : '–'}</b></div></div></div>
    <h4>Resistances</h4><div class="res">${res}</div></div>`;
}

function careerPanel(c) {
  const rows = (c.career || []).map(x => `<span>${esc(x.label)}</span><b>${fmt(x.n)}</b>`);
  const half = Math.ceil(rows.length / 2);
  const bosses = (c.bosses || []).map(b => `<span>${esc(b.name)}${b.n > 1 ? ` <b>×${b.n}</b>` : ''}</span>`).join('');
  return `<div class="pn"><h3>Career</h3><div class="two"><div class="kv">${rows.slice(0, half).join('')}</div><div class="kv">${rows.slice(half).join('')}</div></div>`
    + (bosses ? `<h4>Dungeon bosses killed</h4><div class="boss">${bosses}</div>` : '') + '</div>';
}

function repPanel(c) {
  const reps = (c.reps || []).slice(0, 9).map(r => {
    const w = r.max ? Math.min(100, (100 * r.value) / r.max) : 100;
    const col = STANDING[r.standing] || '#888';
    return `<span>${esc(r.name)}</span><div class="rb"><i style="width:${w}%;background:${col}"></i><span>${esc(r.standing)}</span></div>`;
  }).join('');
  return `<div class="pn"><h3>Reputation</h3><div class="rep">${reps || '<span>none yet</span>'}</div></div>`;
}

function sidePanel(c, icons) {
  const t = talentSplit(c);
  const trees = (c.talent_trees || []).map(x => `<div class="${x.spent ? '' : 'off'}"><img src="${icons[x.icon] || ''}">${esc(x.name)}<b>${x.spent}</b></div>`).join('');
  const pets = (c.pets || []).map(p => `<div class="pet"><img class="crop" src="${icons[p.icon] || ''}"><div><div class="pn2">${esc(p.name)}</div>`
    + `<div class="ps">Level ${p.level}${p.family ? ` ${esc(p.family)}` : ''} · ${esc(p.species)}${p.active ? ' · active' : ''}</div></div></div>`).join('');
  const mounts = (c.mounts || []).map(m => `<div><img class="crop" src="${icons[m.icon] || ''}">${esc(m.name)}</div>`).join('');
  const q = c.quests || {};
  return `<div class="pn"><h3>Talents</h3><div class="trees">${trees}${t.free ? `<div class="free">${t.free} talent point${t.free > 1 ? 's' : ''} unspent</div>` : ''}</div>`
    + (pets ? `<h4 style="margin-top:12px">Pet</h4>${pets}` : '')
    + (mounts ? `<h4 style="margin-top:12px">Mounts</h4><div class="mts">${mounts}</div>` : '')
    + `<h4 style="margin-top:12px">Quests</h4><div class="qs"><span><b>${q.in_progress ?? 0}</b>in log</span><span><b>${q.completed ?? 0}</b>completed</span></div></div>`;
}

function sheetHtml(c, owner, tips, icons, now) {
  let html = baseGearHtml(c, owner, tips, icons, now);
  if (c.guild) html = html.replace(/(<div class="sub">)/, `<div class="gld">&lt;${esc(c.guild)}&gt;</div>$1`);
  const xp = c.xp && c.xp.next ? Math.min(100, (100 * c.xp.cur) / c.xp.next) : 0;
  const xpBar = c.xp && c.xp.next ? `<div class="xpw"><i style="width:${xp}%"></i><span>Level ${c.level} · ${fmt(c.xp.cur)} / ${fmt(c.xp.next)} XP · ${Math.floor(xp)}% to ${c.level + 1}</span></div>` : '';
  html = html.replace('<div class="grid">', xpBar + '<div class="grid">');
  const lower = `<div class="lower">${statsPanel(c)}${careerPanel(c)}${repPanel(c)}${sidePanel(c, icons)}</div>`;
  html = html.replace('<div class="ft">', lower + '<div class="ft">');
  return html.replace('</head>', SHEET_CSS + '</head>').replace('</body>', CROP_JS + '</body>');
}

// ---------- talent page ----------
// Blizzard's WoW Forever data has a few typo'd positions (Improved Serpent Sting row 63, Lightning
// Reflexes column 170): an extra digit. Columns are per tree (1-4, 7-10, 14-17), so each tree is
// shifted to 1-4 and anything still outside the 4x7 grid loses its extra digit.
function fixTree(tr) {
  const sane = tr.nodes.filter(n => n.row <= 9 && n.col <= 40);
  const base = Math.min(...sane.map(n => n.col));
  const fix = (v, lo, hi) => { while (v > hi && v >= 10) v = Math.floor(v / 10); return v; };
  return { ...tr, nodes: tr.nodes.map(n => ({ ...n, row: fix(n.row, 1, 9), col: fix(n.col, base, base + 3) - base + 1 })) };
}
function talentHtml(c, owner, icons) {
  const col = { warrior: '#c69b6d', paladin: '#f48cba', hunter: '#aad372', rogue: '#fff468', priest: '#ffffff', shaman: '#0070dd', mage: '#3fc7eb', warlock: '#8788ee', druid: '#ff7c0a' }[String(c.cls).toLowerCase()] || '#ccc';
  const t = talentSplit(c);
  const trees = (c.talent_trees || []).map(fixTree);
  const ncols = 4;
  const nrows = Math.max(7, ...trees.flatMap(x => x.nodes.map(n => n.row)));
  const c0 = 1;
  const CELL = 66; const GAP = 22;
  const treeHtml = tr => {
    const byId = Object.fromEntries(tr.nodes.map(n => [n.id, n]));
    const pos = n => ({ x: (n.col - c0) * (CELL + GAP), y: (n.row - 1) * (CELL + GAP) });
    const arrows = tr.nodes.flatMap(n => (n.locked_by || []).map(id => {
      const a = byId[id]; if (!a) return '';
      const pa = pos(a), pb = pos(n);
      const on = a.rank === a.max;
      const cls = on ? 'ar on' : 'ar';
      if (pa.x === pb.x) {
        return `<div class="${cls}" style="left:${pa.x + CELL / 2 - 3}px;top:${pa.y + CELL}px;width:6px;height:${pb.y - pa.y - CELL}px"></div>`;
      }
      if (pa.y === pb.y) {
        const l = Math.min(pa.x, pb.x) + CELL, w = Math.abs(pb.x - pa.x) - CELL;
        return `<div class="${cls}" style="left:${l}px;top:${pa.y + CELL / 2 - 3}px;width:${w}px;height:6px"></div>`;
      }
      // L shape: across from a, then down into b
      const xl = Math.min(pa.x + CELL, pb.x + CELL / 2), xr = Math.max(pa.x, pb.x + CELL / 2 + 3);
      return `<div class="${cls}" style="left:${pa.x < pb.x ? pa.x + CELL : pb.x + CELL / 2 - 3}px;top:${pa.y + CELL / 2 - 3}px;width:${Math.abs(pb.x + CELL / 2 - (pa.x < pb.x ? pa.x + CELL : pa.x)) + 3}px;height:6px"></div>`
        + `<div class="${cls}" style="left:${pb.x + CELL / 2 - 3}px;top:${pa.y + CELL / 2 - 3}px;width:6px;height:${pb.y - pa.y - CELL / 2 + 3}px"></div>`;
    })).join('');
    const cells = tr.nodes.map(n => {
      const p = pos(n);
      const st = n.rank === 0 ? 'zero' : n.rank === n.max ? 'max' : 'part';
      return `<div class="tc ${st}" style="left:${p.x}px;top:${p.y}px"><img src="${icons[n.icon] || ''}"><span class="rk">${n.rank}/${n.max}</span></div>`;
    }).join('');
    const picked = tr.nodes.filter(n => n.rank > 0).sort((a, b) => a.row - b.row || a.col - b.col);
    const list = picked.map(n => `<div class="li"><img src="${icons[n.icon] || ''}"><div><div class="ln">${esc(n.name)} <span class="${n.rank === n.max ? 'mx' : 'pt'}">${n.rank}/${n.max}</span>`
      + `${n.cast && n.cast !== 'Passive' ? ` <em>${esc(n.cast)}</em>` : ''}</div><div class="ld">${esc(n.desc)}</div>`
      + `${n.next ? `<div class="nx">Next rank: ${esc(n.next)}</div>` : ''}</div></div>`).join('');
    const w = ncols * CELL + (ncols - 1) * GAP, h = nrows * CELL + (nrows - 1) * GAP;
    return `<div class="tree ${tr.spent ? '' : 'dim'}"><div class="th"><img src="${icons[tr.icon] || ''}"><div><div class="tn">${esc(tr.name)}</div>`
      + `<div class="ts">${tr.spent} point${tr.spent === 1 ? '' : 's'}</div></div></div>`
      + `<div class="board"><div class="gridt" style="width:${w}px;height:${h}px">${arrows}${cells}</div></div>`
      + `<div class="list">${list || '<div class="empty">No points in this tree.</div>'}</div></div>`;
  };
  const portrait = icons[rc.wowPortraitUrl(c)] || '';
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><style>
  *{margin:0;padding:0;box-sizing:border-box}body{background:transparent;font-family:Inter,sans-serif;color:#eee}
  .card{--c:${col};width:1600px;padding:26px 28px 22px;border-radius:18px;background:radial-gradient(ellipse at 50% 30%,color-mix(in srgb,var(--c) 14%,#1b2236) 0%,#11141d 55%,#0a0b10 100%);box-shadow:0 0 0 1px #3a3f52}
  .hd{display:flex;align-items:center;gap:18px;margin-bottom:18px}
  .por{width:84px;height:84px;border-radius:14px;border:3px solid var(--c)}
  .nm{font-size:40px;font-weight:800;color:var(--c);line-height:1.05}.cl{font-size:20px;color:#e6e6e6;margin-top:4px}
  .sum{margin-left:auto;text-align:right}.sum .big{font-size:44px;font-weight:900;color:#fff;letter-spacing:.02em}.sum .sm{font-size:16px;color:#9aa0b0}.sum .free{color:#ffd100;font-weight:700}
  .trees{display:grid;grid-template-columns:repeat(3,1fr);gap:16px;align-items:start}
  .tree{background:rgba(8,12,30,.88);border:1px solid #454b62;border-radius:12px;padding:14px;min-width:0}
  .tree.dim .board{opacity:.55}
  .th{display:flex;align-items:center;gap:10px;margin-bottom:12px}.th img{width:42px;height:42px;border-radius:8px;border:1px solid #666}
  .tn{font-size:21px;font-weight:800;color:#fff}.ts{font-size:14px;color:#ffd100}.tree.dim .ts{color:#7f879c}
  .board{display:flex;justify-content:center;padding:10px 0 14px;border-bottom:1px solid rgba(255,255,255,.08);margin-bottom:10px;background:radial-gradient(ellipse at center,rgba(255,255,255,.04),transparent 70%)}
  .gridt{position:relative}
  .tc{position:absolute;width:${CELL}px;height:${CELL}px;border-radius:9px;border:3px solid #555;background:#000}
  .tc img{width:100%;height:100%;border-radius:6px;display:block}
  .tc.zero img{filter:grayscale(1) brightness(.55)}.tc.zero{border-color:#3a3d46}
  .tc.part{border-color:#1eff00;box-shadow:0 0 10px rgba(30,255,0,.45)}
  .tc.max{border-color:#ffd100;box-shadow:0 0 12px rgba(255,209,0,.55)}
  .rk{position:absolute;right:-8px;bottom:-9px;background:#0b0d14;border:1px solid #555;border-radius:6px;padding:0 5px;font-size:12.5px;font-weight:800;color:#bbb}
  .part .rk{color:#1eff00;border-color:#1eff00}.max .rk{color:#ffd100;border-color:#ffd100}
  .ar{position:absolute;background:#3a3d46;border-radius:3px}.ar.on{background:#ffd100}
  .list{display:flex;flex-direction:column;gap:9px}
  .li{display:flex;gap:9px}.li img{width:34px;height:34px;border-radius:6px;border:1px solid #666;flex:none}
  .ln{font-size:15.5px;font-weight:700;color:#fff}.ln .mx{color:#ffd100}.ln .pt{color:#1eff00}.ln em{font-style:normal;font-size:12px;color:#9aa0b0;font-weight:500}
  .ld{font-size:13.5px;line-height:1.35;color:#ffd96a;font-family:Verdana,'DejaVu Sans',sans-serif}
  .nx{font-size:12.5px;line-height:1.3;color:#8f95a8;margin-top:2px;font-family:Verdana,'DejaVu Sans',sans-serif}
  .empty{font-size:14px;color:#7f879c;text-align:center;padding:6px}
  .ft{color:#7c8296;font-size:14px;margin-top:14px;text-align:right}
  </style></head><body><div class="card">
  <div class="hd"><img class="por" src="${portrait}"><div><div class="nm">${esc(c.name)}</div>
    <div class="cl">Level ${c.level} ${esc(t.top && t.top.spent ? t.top.name : '')} ${esc(c.cls)} · ${esc(owner)}</div></div>
    <div class="sum"><div class="big">${t.text}</div><div class="sm">${t.spent} of ${Math.max(0, c.level - 9)} points spent${t.free ? ` · <span class="free">${t.free} unspent</span>` : ''}</div></div></div>
  <div class="trees">${trees.map(treeHtml).join('')}</div>
  <div class="ft">talent trees and descriptions from the Blizzard API (WoW Forever) · gold = maxed, green = partly ranked</div></div></body></html>`;
}


/** The character screen with the extras (falls back to the plain screen without them). */
function gearHtml(c, owner, tips, icons, now) {
  return sheetHtml(c, owner, tips, icons, now);
}

const PROF_TIER_COL = { Apprentice: '#bdbdbd', Journeyman: '#1eff00', Expert: '#3a9cff', Artisan: '#c77dff' };
const ITEM_Q = { POOR: '#9d9d9d', COMMON: '#ffffff', UNCOMMON: '#1eff00', RARE: '#0070dd', EPIC: '#a335ee', LEGENDARY: '#ff8000' };
// Next tier and the character level classic trainers ask for it.
const PROF_NEXT = { Apprentice: ['Journeyman', 10], Journeyman: ['Expert', 20], Expert: ['Artisan', 35] };
const GATHERING = new Set(['Herbalism', 'Mining', 'Skinning', 'Fishing']);

function professionsHtml(c, owner, icons) {
  const col = CLASS_COLORS[String(c.cls || '').toLowerCase()] || '#ffd27a';
  const portrait = icons[rc.wowPortraitUrl(c)] || '';
  const ms = c.milestones || [];
  const list = c.professions || [];
  const secs = list.map(p => {
    const nx = PROF_NEXT[p.tier];
    const recs = p.recipes || [];
    const goal = ms.find(m => m.cat === p.name && !m.done);
    const tc = PROF_TIER_COL[p.tier] || '#bbb';
    const meta = [
      p.skill >= p.max && nx ? `<span class="cap">At the ${esc(p.tier)} cap: train ${nx[0]} (level ${nx[1]})</span>`
        : nx ? `${p.max - p.skill} points to the ${esc(p.tier)} cap` : 'Highest tier',
      goal && goal.crit[0] ? `<span class="am">${esc(goal.name)}: ${goal.crit[0].have}/${goal.crit[0].need}</span>` : '',
      GATHERING.has(p.name) ? 'gathering' : '',
      recs.length ? `<b>${recs.length}</b> recipe${recs.length > 1 ? 's' : ''} known` : '',
    ].filter(Boolean).join(' · ');
    const grid = recs.length ? `<div class="rg">${recs.map(r => `<div class="rc">`
      + `<img src="${icons[r.icon] || ''}" style="border-color:${ITEM_Q[r.quality] || '#666'}">`
      + `<div><b style="color:${ITEM_Q[r.quality] || '#fff'}">${esc(r.item || r.name)}${r.qty > 1 ? ` ×${r.qty}` : ''}</b>`
      + `<div class="rr">${(r.reagents || []).map(g => `${g.n} ${esc(g.name)}`).join(' · ') || 'no reagents'}</div></div></div>`).join('')}</div>` : '';
    return `<div class="ps"><div class="ph"><img src="${icons[p.icon] || ''}"><div class="pn">${esc(p.name)}`
      + `<span class="tier" style="color:${tc};border-color:${tc}">${esc(p.tier)}</span>`
      + `${p.kind === 'secondary' ? '<span class="sec">secondary</span>' : ''}</div>`
      + `<div class="pbar"><i style="width:${p.max ? (100 * p.skill) / p.max : 0}%;background:${tc}"></i>`
      + `<span>${p.skill} / ${p.max}</span></div></div><div class="pmeta">${meta}</div>${grid}</div>`;
  }).join('') || '<div class="none">No professions learned yet.</div>';
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><style>
body{margin:0;background:transparent;font-family:Inter,'Segoe UI',system-ui,sans-serif}
.card{width:1500px;padding:22px 26px;background:linear-gradient(180deg,#141a26,#0b0f17);color:#ddd;border-radius:14px;box-sizing:border-box}
.hd{display:flex;align-items:center;gap:16px;margin-bottom:14px}.por{width:64px;height:64px;border-radius:10px;border:2px solid ${col}}
.nm{font-size:30px;font-weight:800;color:${col}}.cl{color:#aaa;font-size:16px}
.ps{background:rgba(255,255,255,.035);border:1px solid rgba(255,255,255,.07);border-radius:10px;padding:12px 14px;margin-bottom:10px}
.ph{display:flex;align-items:center;gap:12px}.ph img{width:38px;height:38px;border-radius:7px;border:1px solid #444}
.pn{font-size:19px;font-weight:700;color:#fff;width:330px;display:flex;align-items:center;gap:8px}
.tier{font-size:12px;font-weight:700;border:1.5px solid;border-radius:20px;padding:1px 9px}.sec{font-size:11px;color:#888}
.pbar{flex:1;position:relative;height:20px;background:rgba(0,0,0,.5);border-radius:10px;overflow:hidden;border:1px solid rgba(255,255,255,.1)}
.pbar i{position:absolute;left:0;top:0;bottom:0;opacity:.75}.pbar span{position:relative;display:block;text-align:center;font-size:12.5px;font-weight:700;color:#fff;line-height:20px;text-shadow:0 1px 2px #000}
.pmeta{color:#999;font-size:13px;margin:7px 0 0 50px}.pmeta b{color:#eee}.cap{color:#ffd27a}.am{color:#c7a4ff}
.rg{display:grid;grid-template-columns:repeat(3,1fr);gap:7px 14px;margin:10px 0 2px 50px}
.rc{display:flex;gap:8px;align-items:flex-start}.rc img{width:32px;height:32px;border-radius:5px;border:2px solid;flex:none}
.rc b{font-size:13.5px;font-weight:600}.rr{color:#8b8b8b;font-size:11.5px;margin-top:1px}
.none{color:#999;font-size:16px;padding:20px}.ft{color:#777;font-size:12px;text-align:right;margin-top:8px}
</style></head><body><div class="card"><div class="hd">${portrait ? `<img class="por" src="${portrait}">` : ''}<div>
<div class="nm">${esc(c.name)} · Professions</div><div class="cl">Level ${c.level} ${esc(c.cls)} · ${esc(owner)}</div></div></div>
${secs}<div class="ft">recipes, reagents and skill from the Blizzard API (WoW Forever) · tier colour = skill cap trained</div></div></body></html>`;
}

const MAP_ZONES = {
  Kalimdor: {
    Teldrassil: [[[435, 75]], 1, 10], Moonglade: [[[550, 147]], 1, 60], Winterspring: [[[595, 150], [620, 200]], 55, 60],
    Darkshore: [[[485, 185], [465, 240]], 10, 20], Felwood: [[[545, 220]], 48, 55], 'Mount Hyjal': [[[595, 270]], 0, 0, 1],
    Azshara: [[[650, 235]], 45, 55], Ashenvale: [[[520, 290], [470, 275]], 18, 30], 'Stonetalon Mountains': [[[420, 300]], 15, 27],
    Durotar: [[[600, 330]], 1, 10], 'The Barrens': [[[530, 400]], 10, 25], Mulgore: [[[485, 415]], 1, 10],
    Desolace: [[[420, 380]], 30, 40], 'Dustwallow Marsh': [[[560, 455]], 35, 45], Feralas: [[[435, 470]], 40, 50],
    "Shen'dralas": [[[384, 470]], 0, 0, 1], 'Thousand Needles': [[[550, 500]], 25, 35], "Un'Goro Crater": [[[510, 560]], 48, 55],
    Silithus: [[[430, 555]], 55, 60], Tanaris: [[[580, 560]], 40, 50],
  },
  'Eastern Kingdoms': {
    'Tirisfal Glades': [[[445, 145]], 1, 10], 'Western Plaguelands': [[[515, 135]], 51, 58], 'Eastern Plaguelands': [[[630, 70]], 53, 60],
    Riverglades: [[[408, 268]], 0, 0, 1], 'Silverpine Forest': [[[420, 220]], 10, 20], 'Alterac Mountains': [[[545, 207]], 30, 40],
    'The Hinterlands': [[[590, 145]], 40, 50], 'Hillsbrad Foothills': [[[495, 215], [470, 235]], 20, 30],
    'Arathi Highlands': [[[550, 245]], 30, 40], Wetlands: [[[545, 310]], 20, 30], 'Dun Morogh': [[[470, 370]], 1, 10],
    'Loch Modan': [[[595, 360]], 10, 20], 'Searing Gorge': [[[495, 435]], 43, 50], Badlands: [[[585, 420]], 35, 45],
    'Burning Steppes': [[[535, 460]], 50, 58], 'Elwynn Forest': [[[470, 465]], 1, 10], 'Redridge Mountains': [[[585, 470]], 15, 25],
    Westfall: [[[420, 515]], 10, 20], Duskwood: [[[485, 515]], 18, 30], 'Deadwind Pass': [[[520, 520]], 55, 60],
    'Swamp of Sorrows': [[[570, 500]], 35, 45], 'Stranglethorn Vale': [[[495, 565], [470, 610]], 30, 45],
    'Blasted Lands': [[[555, 540]], 45, 55],
  },
};
// Continent art file and the part of it the page shows [x, y, w, h], drawn at 2x.
const MAP_ART = { Kalimdor: ['kalimdor.jpg', [365, 25, 345, 630]], 'Eastern Kingdoms': ['eastern-kingdoms.jpg', [365, 10, 345, 630]] };
const MAP_DIR = path.join(__dirname, 'assets', 'wow-maps');
const mapArt = {};
function mapArtUrl(file) {
  if (!(file in mapArt)) {
    try { mapArt[file] = 'data:image/jpeg;base64,' + fs.readFileSync(path.join(MAP_DIR, file)).toString('base64'); }
    catch { mapArt[file] = ''; }
  }
  return mapArt[file];
}

function explorationHtml(c, owner, icons) {
  const col = CLASS_COLORS[String(c.cls || '').toLowerCase()] || '#ffd27a';
  const portrait = icons[rc.wowPortraitUrl(c)] || '';
  const all = c.explore || [];
  const conts = Object.entries(MAP_ZONES).map(([cont, zs], i) => ({ name: cont, src: mapArtUrl(MAP_ART[cont][0]),
    crop: MAP_ART[cont][1], ox: i * 700, zones: Object.entries(zs).map(([name, p]) => {
      const e = all.find(z => z.zone === name) || { subs: [], done: false };
      return { name, seeds: p[0], min: p[1], max: p[2], fo: !!p[3], n: e.subs.filter(s => s.done).length, t: e.subs.length, done: !!e.done };
    }) }));
  const done = all.filter(z => z.done).length, visited = all.filter(z => z.subs.some(s => s.done)).length;
  const areas = all.reduce((a, z) => a + z.subs.length, 0), seen = all.reduce((a, z) => a + z.subs.filter(s => s.done).length, 0);
  const share = z => z.subs.filter(s => s.done).length / z.subs.length;
  const near = all.filter(z => !z.done && z.subs.some(s => s.done)).sort((a, b) => share(b) - share(a)).slice(0, 6)
    .map(z => `<div class="nz"><b>${esc(z.zone)}</b> <span>${z.subs.filter(s => s.done).length}/${z.subs.length}</span>`
      + `<div class="miss">${z.subs.filter(s => !s.done).map(s => esc(s.name)).join(' · ')}</div></div>`).join('')
    || '<div class="miss">Nothing started yet.</div>';
  const spel = (c.milestones || []).filter(m => m.cat === 'Dungeons').map(m => `<div class="sp"><b>${esc(m.name)}</b> `
    + `<span>${m.crit.filter(k => k.ok).length}/${m.crit.length}</span><div class="dgs">`
    + m.crit.map(k => `<i class="${k.ok ? 'ok' : ''}">${k.ok ? '✔' : '○'} ${esc(k.d)}</i>`).join('') + '</div></div>').join('')
    || '<div class="miss">None started.</div>';
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><style>
body{margin:0;background:transparent;font-family:Inter,'Segoe UI',system-ui,sans-serif}
.card{width:2040px;padding:20px;background:#0b0f17;border-radius:14px;box-sizing:border-box;color:#ddd}
.hd{display:flex;align-items:center;gap:16px;margin:0 6px 12px}.por{width:60px;height:60px;border-radius:10px;border:2px solid ${col}}
.nm{font-size:30px;font-weight:800;color:${col};font-family:Georgia,'DejaVu Serif',serif}.cl{color:#aaa;font-size:16px}
.sum{margin-left:auto;text-align:right;font-size:15px;color:#aaa}.sum b{color:#ffd27a;font-size:24px}
.body{display:flex;gap:20px}canvas{display:block;border-radius:10px;box-shadow:0 0 0 1px rgba(255,210,122,.25)}
.side{flex:1;display:flex;flex-direction:column;gap:8px;min-width:0}
.lh{color:#ffd27a;font-weight:800;letter-spacing:.12em;font-size:12px;margin:6px 0 4px}
.nz{font-size:15px;color:#eee;margin-bottom:6px}.nz span{color:#5fe07a;font-weight:700}.miss{color:#8f8f8f;font-size:12.5px}
.sp{background:rgba(255,255,255,.04);border-radius:8px;padding:8px 10px;font-size:14.5px;color:#eee}.sp span{color:#aaa}
.dgs{display:flex;flex-wrap:wrap;gap:3px 12px;margin-top:4px}.dgs i{font-style:normal;font-size:12.5px;color:#888}.dgs i.ok{color:#9be59b}
.leg{color:#999;font-size:13px;line-height:1.6;background:rgba(255,255,255,.03);border-radius:8px;padding:8px 10px}
.ft{color:#777;font-size:12px;text-align:right;margin-top:8px}
</style></head><body><div class="card">
<div class="hd">${portrait ? `<img class="por" src="${portrait}">` : ''}<div><div class="nm">${esc(c.name)} · Exploration</div>
<div class="cl">Level ${c.level} ${esc(c.cls)} · ${esc(owner)}</div></div>
<div class="sum"><b>${done}</b> zones explored · <b>${visited}</b> visited · <b>${seen}</b>/${areas} areas</div></div>
<div class="body"><canvas id="m" width="1400" height="1260"></canvas><div class="side">
<div class="leg">bright = explored (fills from the bottom) · fog = not yet · ★ gold edge = fully explored<br>
level: <b style="color:#9d9d9d">grey</b> too low · <b style="color:#40c040">green</b> right · <b style="color:#ffd100">yellow</b> a bit high · <b style="color:#ff3b3b">red</b> too high<br>
dashed ring = Forever-only zone (not on the classic map; place and levels approximate)</div>
<div class="lh">CLOSEST TO DONE · AREAS STILL MISSING</div>${near}
<div class="lh">DUNGEON ACHIEVEMENTS</div>${spel}</div></div>
<div class="ft">areas from the Blizzard API (WoW Forever) · classic continent map art with our overlay</div>
${conts.map((m, i) => m.src ? `<img id="art${i}" src="${m.src}" style="display:none">` : '').join('')}</div><script>${MAP_JS}
draw(${JSON.stringify(conts.map(({ src, ...m }) => m))}, ${Number(c.level) || 1});</script></body></html>`;
}

// Runs in the page: finds each zone's shape on the art, then paints fog, fill, edges and labels.
const MAP_JS = `function draw(C,L){window.addEventListener('load',()=>paint(C,C.map((c,i)=>{const im=document.getElementById('art'+i);return im&&im.naturalWidth?im:null;}),L));}
function paint(C,I,L){
const cv=document.getElementById('m'),g=cv.getContext('2d'),S=2,band=z=>!z.min?'#7cc8ff':z.max<=L-6?'#9d9d9d':L>=z.min?'#40c040':L>=z.min-3?'#ffd100':'#ff3b3b';
g.fillStyle='#1b1a16';g.fillRect(0,0,cv.width,cv.height);
C.forEach((c,ci)=>{const img=I[ci];if(!img)return;
const W=img.naturalWidth,H=img.naturalHeight,[cx,cy,cw,ch]=c.crop,o=document.createElement('canvas');o.width=W;o.height=H;
const og=o.getContext('2d');og.drawImage(img,0,0);const d=og.getImageData(0,0,W,H).data;
const land=new Uint8Array(W*H),line=new Uint8Array(W*H),Lu=new Float32Array(W*H);
for(let k=0;k<W*H;k++){const r=d[k*4],gg=d[k*4+1],b=d[k*4+2],mx=Math.max(r,gg,b),mn=Math.min(r,gg,b);land[k]=mx>90&&(mx-mn)/mx>0.42?1:0;Lu[k]=r*.3+gg*.59+b*.11;}
{const e=new Uint8Array(W*H);for(let k=W+1;k<W*H-W-1;k++)e[k]=land[k]&&land[k-1]&&land[k+1]&&land[k-W]&&land[k+W]&&land[k-W-1]&&land[k+W+1]?1:0;land.set(e);}
for(let y=3;y<H-3;y++)for(let x=3;x<W-3;x++){let s=0;for(let j=-3;j<=3;j++)for(let i=-3;i<=3;i++)s+=Lu[(y+j)*W+x+i];line[y*W+x]=Lu[y*W+x]<s/49-11?1:0;}
const own=new Int16Array(W*H).fill(-1),dist=new Uint16Array(W*H),q=[],inC=k=>{const x=k%W,y=(k/W)|0;return x>=cx&&x<cx+cw&&y>=cy&&y<cy+ch;};
c.zones.forEach((z,i)=>{for(const s of z.seeds){const k=s[1]*W+s[0];own[k]=i;q.push(k);}});
const mk=new Set(c.zones.map((z,i)=>z.fo&&z.name!=='Mount Hyjal'?i:-1));
for(let h=0;h<q.length;h++){const k=q[h];if(mk.has(own[k]))continue;const x=k%W;for(const n of [k-1,k+1,k-W,k+W]){if(n<0||n>=W*H||Math.abs(n%W-x)>1)continue;
 if(own[n]>=0||!land[n]||line[n]||!inC(n)||dist[k]>=150)continue;dist[n]=dist[k]+1;own[n]=own[k];q.push(n);}}
// border pixels join the zone next to them so shapes meet on the drawn line
for(let p=0;p<3;p++){const add=[];for(let k=W;k<W*H-W;k++){if(own[k]>=0||!(line[k]||land[k])||!inC(k))continue;for(const n of [k-1,k+1,k-W,k+W])if(own[n]>=0&&!mk.has(own[n])){add.push([k,own[n]]);break;}}for(const [k,v] of add)own[k]=v;}
for(const i of mk)if(i>=0)for(const s of c.zones[i].seeds)own[s[1]*W+s[0]]=-1;
const bb=c.zones.map(()=>[1e9,-1e9,0,0,0]);
for(let k=0;k<W*H;k++){const i=own[k];if(i<0)continue;const y=(k/W)|0,b=bb[i];if(y<b[0])b[0]=y;if(y>b[1])b[1]=y;b[2]+=k%W;b[3]+=y;b[4]++;}
const frac=c.zones.map(z=>z.done?1:(z.t?z.n/z.t:0));
g.imageSmoothingQuality='high';g.drawImage(img,cx,cy,cw,ch,c.ox,0,cw*S,ch*S);
const im=g.getImageData(c.ox,0,cw*S,ch*S),D=im.data,DW=cw*S;
for(let y=0;y<ch*S;y++)for(let x=0;x<DW;x++){const sx=cx+(x/S|0),sy=cy+(y/S|0),k=sy*W+sx,i=own[k],p=(y*DW+x)*4;if(i<0)continue;
 const z=c.zones[i],b=bb[i],lvl=b[1]+1-(b[1]+1-b[0])*frac[i],fy=cy+y/S;
 const edge=own[k-1]!==i||own[k+1]!==i||own[k-W]!==i||own[k+W]!==i;
 if(fy<lvl){const m=D[p]*.3+D[p+1]*.59+D[p+2]*.11;D[p]=m*.32+18;D[p+1]=m*.34+22;D[p+2]=m*.4+34;}
 if(z.done&&edge){D[p]=255;D[p+1]=206;D[p+2]=80;}
 else if(!z.done&&frac[i]>0&&Math.abs(fy-lvl)<.6){D[p]=255;D[p+1]=240;D[p+2]=170;}}
g.putImageData(im,c.ox,0);
// sea/parchment outside the land darkens a touch so the zones read first
g.textAlign='center';g.font='italic 700 34px Georgia,"DejaVu Serif",serif';g.fillStyle='rgba(60,36,10,.55)';
g.fillText(c.name.toUpperCase().split('').join(' '),c.ox+cw,1236);
// label spots: zone centre, then nudged apart so names never sit on each other
const P=c.zones.map((z,i)=>{const b=bb[i],m=mk.has(i);const x=!m&&b[4]?(b[2]/b[4]-cx)*S:(z.seeds[0][0]-cx)*S,y=!m&&b[4]?(b[3]/b[4]-cy)*S:(z.seeds[0][1]-cy)*S;
 g.font='italic 700 17px Georgia,"DejaVu Serif",serif';const nw=g.measureText(z.name).width;g.font='700 13px Inter,"DejaVu Sans",sans-serif';const tw=g.measureText('levels ? · 00/00').width+14;return {x,y:m?y+46:y,ax:x,ay:y,w:Math.max(nw,tw)+14,h:z.fo?62:50,m};});
for(let it=0;it<200;it++){for(const p of P){p.x=Math.min(Math.max(p.x,p.w/2+4),cw*S-p.w/2-4);p.y=Math.min(Math.max(p.y,40),ch*S-60);}for(let a=0;a<P.length;a++)for(let b2=a+1;b2<P.length;b2++){const p=P[a],q=P[b2],ox=(p.w+q.w)/2-Math.abs(p.x-q.x),oy=(p.h+q.h)/2-Math.abs(p.y-q.y);
 if(ox<=0||oy<=0)continue;if(oy<ox){const s2=(p.y<q.y?-1:1)*oy/2;p.y+=s2;q.y-=s2;}else{const s2=(p.x<q.x?-1:1)*ox/2;p.x+=s2;q.x-=s2;}}}
for(const p of P){p.x=Math.min(Math.max(p.x,p.w/2+4),cw*S-p.w/2-4);p.y=Math.min(Math.max(p.y,40),ch*S-60);}
c.zones.forEach((z,i)=>{const m=mk.has(i),Q=P[i];let x=c.ox+Q.x,y=Q.y;
 if(!m&&Math.hypot(Q.x-Q.ax,Q.y-Q.ay)>28){g.strokeStyle='rgba(255,230,170,.8)';g.lineWidth=1.5;g.beginPath();g.moveTo(c.ox+Q.ax,Q.ay);g.lineTo(x,y+(Q.ay>y?20:-22));g.stroke();g.fillStyle='#ffe6aa';g.beginPath();g.arc(c.ox+Q.ax,Q.ay,3.5,0,7);g.fill();}
 if(m){const mx=c.ox+(z.seeds[0][0]-cx)*S,my=(z.seeds[0][1]-cy)*S;g.save();g.setLineDash([7,6]);g.lineWidth=3;g.strokeStyle='#7cc8ff';g.fillStyle=z.n?'rgba(124,200,255,.25)':'rgba(10,14,22,.55)';
  g.beginPath();g.arc(mx,my,26,0,7);g.fill();g.stroke();g.restore();}
 const lvl=z.min?(z.min===1&&z.max===60?'all levels':z.min+'–'+z.max):'levels ?';
 g.font='italic 700 17px Georgia,"DejaVu Serif",serif';g.lineWidth=4;g.strokeStyle='rgba(20,12,4,.9)';g.lineJoin='round';
 g.fillStyle=z.done?'#ffe08a':z.n?'#ffffff':'#d0d0d0';g.strokeText(z.name,x,y-4);g.fillText(z.name,x,y-4);
 const col=band(z),tag=lvl+' · '+z.n+'/'+z.t;g.font='700 13px Inter,"DejaVu Sans",sans-serif';
 const w=g.measureText(tag).width+14;g.fillStyle='rgba(12,10,8,.85)';g.beginPath();g.roundRect(x-w/2,y+2,w,19,9);g.fill();
 g.strokeStyle=col;g.lineWidth=1.3;g.stroke();g.fillStyle=col;g.fillText(tag,x,y+16);
 if(z.fo){g.font='600 12px Inter,sans-serif';g.lineWidth=3;g.strokeStyle='rgba(10,10,10,.8)';g.strokeText('Forever',x,y+34);g.fillStyle='#7cc8ff';g.fillText('Forever',x,y+34);}
 if(z.done){g.font='22px serif';g.fillStyle='#ffd34a';g.strokeStyle='rgba(20,12,4,.9)';g.lineWidth=3;g.strokeText('★',x,y-26);g.fillText('★',x,y-26);}
});});}`;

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
  for (const { c } of flat) {
    if (c.visible && c.render) urls.add(c.render);
    for (const t of c.talent_trees || []) { if (t.icon) urls.add(t.icon); for (const n of t.nodes || []) if (n.icon) urls.add(n.icon); }
    for (const p of c.pets || []) [p.icon, p.family_icon].forEach(u => u && urls.add(u));
    for (const m of c.mounts || []) if (m.icon) urls.add(m.icon);
    for (const p of c.professions || []) { if (p.icon) urls.add(p.icon); for (const r of p.recipes || []) if (r.icon) urls.add(r.icon); }
  }
  const icons = {};
  await Promise.all([...urls].map(async u => {
    icons[u] = await rc.cachedBase64(u, u.includes('render.worldofwarcraft') ? 3 * 3600 * 1000 : Infinity);
  }));
  const tips = {};
  const ids = new Set(flat.filter(({ c }) => gearFor.has(c.name)).flatMap(({ c }) => (c.gear || []).map(g => g.id)));
  await Promise.all([...ids].filter(Boolean).map(async id => { tips[id] = await tooltip(id); }));

  const browser = await puppeteer.launch(rc.buildLaunchOpts(rc.resolveExecPath()));
  const result = { cards: [], gear: [], talents: [], professions: [], exploration: [] };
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
        if ((c.talent_trees || []).some(t => (t.nodes || []).length)) {
          const talFile = path.join(out, `talents-${n}.png`);
          await shot(browser, talentHtml(c, owner, icons), talFile, 1660, 1.25);
          result.talents.push(talFile);
        }
        if (c.professions) {
          const f = path.join(out, `professions-${n}.png`);
          await shot(browser, professionsHtml(c, owner, icons), f, 1500, 1.25);
          result.professions.push(f);
        }
        if (c.explore) {
          const f = path.join(out, `exploration-${n}.png`);
          await shot(browser, explorationHtml(c, owner, icons), f, 2080, 1);
          result.exploration.push(f);
        }
      }
    }
  } finally {
    await rc.closeBrowser(browser);
  }
  return result;
}

module.exports = { gearHtml, talentHtml, professionsHtml, explorationHtml, MAP_ZONES, fixTree, talentSplit, cleanTooltip, withRolls, setBlock, LEFT, RIGHT, WEAPONS };

if (require.main === module) {
  const watchdog = setTimeout(() => { console.error('render-wow exceeded time limit'); process.exit(1); }, HARD_TIMEOUT_MS);
  watchdog.unref();
  main()
    .then(r => { clearTimeout(watchdog); process.stdout.write(JSON.stringify(r), () => process.exit(0)); })
    .catch(e => { clearTimeout(watchdog); console.error(e); process.exit(1); });
}
