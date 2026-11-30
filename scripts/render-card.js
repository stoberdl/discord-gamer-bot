const puppeteer = require('puppeteer');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const https = require('https');
const http = require('http');

// argv[2] is the card JSON when run as a CLI. When this file is require()d
// (e.g. by the unit tests) there is no such arg, so fall back to an empty
// object instead of throwing on JSON.parse.
const data = JSON.parse((require.main === module && process.argv[2]) || '{}');
const color = data.color || '#5865F2';
const title = data.title || '';
const footer = data.footer || '';
const template = data.template || 'info';
const imageUrl = data.image_url || '';

function escapeHtml(str) {
  return String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function stripMarkdown(str) {
  return String(str).replace(/\*\*/g, '').replace(/\*/g, '').replace(/__/g, '').replace(/_/g, '');
}

function fetchUrl(url, redirects = 0) {
  return new Promise((resolve, reject) => {
    if (redirects > 5) return reject(new Error('Too many redirects'));
    const mod = url.startsWith('https') ? https : http;
    const req = mod.get(url, { timeout: 8000, headers: { 'User-Agent': 'Mozilla/5.0' } }, res => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        return resolve(fetchUrl(res.headers.location, redirects + 1));
      }
      if (res.statusCode !== 200) return reject(new Error(`HTTP ${res.statusCode}`));
      const contentType = res.headers['content-type'] || 'image/jpeg';
      const chunks = [];
      res.on('data', c => chunks.push(c));
      res.on('end', () => resolve({ buffer: Buffer.concat(chunks), contentType }));
      res.on('error', reject);
    });
    req.on('timeout', () => { req.destroy(); reject(new Error('Timeout')); });
    req.on('error', reject);
  });
}

// Wall-clock cap per image. fetchUrl's socket timeout only fires on 8s of *silence*;
// it does not bound DNS or a body that trickles in, so a slow CDN could eat the whole
// render budget before Chromium even launched.
const IMAGE_FETCH_TIMEOUT_MS = 10000;

async function toBase64(url) {
  if (!url) return null;
  let timer;
  try {
    const { buffer, contentType } = await Promise.race([
      fetchUrl(url),
      new Promise((_, reject) => {
        timer = setTimeout(() => reject(new Error('Timeout')), IMAGE_FETCH_TIMEOUT_MS);
      }),
    ]);
    if (buffer.length < 500) return null;
    if (!contentType.startsWith('image/')) {
      console.error('Not an image:', url, contentType);
      return null;
    }
    return `data:${contentType};base64,${buffer.toString('base64')}`;
  } catch (e) {
    console.error('Image fetch failed:', url, e.message);
    return null;
  } finally {
    clearTimeout(timer);
  }
}

// Pre-fetch all champion/item icons in parallel
async function prefetchIcons(sections) {
  if (!sections) return {};
  const iconMap = {};
  const promises = [];
  for (const s of sections) {
    if (s.champions && Array.isArray(s.champions)) {
      for (const c of s.champions) {
        if (c.icon_url && !iconMap[c.icon_url]) {
          iconMap[c.icon_url] = null; // mark as pending
          promises.push(
            toBase64(c.icon_url).then(b64 => { iconMap[c.icon_url] = b64; })
          );
        }
      }
    }
  }
  await Promise.all(promises);
  return iconMap;
}

function buildSections(sections, iconMap) {
  if (!sections || !sections.length) return '';
  return sections.map(s => {
    const heading = s.heading ? `<div class="section-heading">${escapeHtml(stripMarkdown(s.heading))}</div>` : '';

    // If section has champions array, render as icon grid
    if (s.champions && Array.isArray(s.champions)) {
      const champs = s.champions.map(c => {
        const name = escapeHtml(stripMarkdown(c.name));
        const iconSrc = c.icon_url && iconMap[c.icon_url] ? iconMap[c.icon_url] : null;
        const iconHtml = iconSrc
          ? `<img class="champ-icon" src="${iconSrc}" alt="${name}" />`
          : `<div class="champ-icon champ-icon-placeholder">${name.charAt(0)}</div>`;
        return `<div class="champ">${iconHtml}<span class="champ-name">${name}</span></div>`;
      }).join('');
      return `<div class="section">${heading}<div class="champ-grid">${champs}</div></div>`;
    }

    // Regular text section
    const body = s.body ? `<div class="section-body">${escapeHtml(stripMarkdown(s.body))}</div>` : '';
    return `<div class="section">${heading}${body}</div>`;
  }).join('');
}

function buildList(items) {
  if (!items || !items.length) return '';
  return `<div class="list">${items.map((item, i) => `
    <div class="list-item">
      <span class="list-num">${i + 1}</span>
      <span class="list-text">${escapeHtml(stripMarkdown(item))}</span>
    </div>
  `).join('')}</div>`;
}

function buildFields(fields) {
  if (!fields || !fields.length) return '';
  return `<div class="fields">${fields.map(f => `
    <div class="field">
      <div class="field-label">${escapeHtml(stripMarkdown(f.label))}</div>
      <div class="field-value">${escapeHtml(stripMarkdown(f.value))}</div>
    </div>
  `).join('')}</div>`;
}

const FALLBACK_BG = `background: linear-gradient(135deg, #0f0f1a 0%, #1a1a2e 50%, #16213e 100%);`;

/**
 * Letterboxd rating card: poster top-left, title and tags to its right, the rating
 * under those, and the time of rating as minor text bottom-right. Owns the whole
 * card body rather than going through the title/sections/footer shell, because that
 * shell stacks vertically and cannot put the poster beside the title.
 */
function buildLetterboxd(d, posterData, avatarData) {
  const genres = Array.isArray(d.genres) ? d.genres.slice(0, 4) : [];
  const tags = genres
    .map((g) => `<span class="lb-tag">${escapeHtml(g)}</span>`)
    .join('');
  const poster = posterData
    ? `<img class="lb-poster" src="${posterData}">`
    : '<div class="lb-poster lb-poster-empty">🎬</div>';
  // A re-rate shows where the score moved from; a first rating has no "was".
  // Scores arrive pre-formatted as strings ("3.5", "4"), so compare numerically.
  const hasPrevious = d.rerate_from !== undefined && d.rerate_from !== null
    && d.rerate_from !== '';
  const was = hasPrevious
    ? `<span class="lb-was">${Number(d.rerate_from) > Number(d.rating) ? '↓' : '↑'}`
      + ` was ${escapeHtml(String(d.rerate_from))}</span>`
    : '';

  return `
    <div class="lb-row">
      ${poster}
      <div class="lb-main">
        <div class="lb-head">
          <span class="lb-title">${escapeHtml(stripMarkdown(d.title || ''))}</span>
          ${d.year ? `<span class="lb-year">${escapeHtml(String(d.year))}</span>` : ''}
        </div>
        <div class="lb-meta">
          ${d.runtime ? `<span class="lb-runtime">${escapeHtml(d.runtime)}</span>` : ''}
          ${d.runtime && tags ? '<span class="lb-dot"></span>' : ''}
          ${tags}
        </div>
        <div class="lb-rule"></div>
        <div class="lb-rating">
          ${avatarData ? `<img class="lb-avatar" src="${avatarData}">` : ''}
          <span class="lb-stars">${escapeHtml(d.stars || '')}</span>
          <span class="lb-score">${escapeHtml(String(d.rating))}/5</span>
          ${was}
        </div>
      </div>
    </div>
    ${d.rated_at ? `<div class="lb-time">${escapeHtml(d.rated_at)}</div>` : ''}`;
}

// Completion certificate: recipient name + avatar on a formal parchment card.
function buildCertificate(d, avatarData) {
  const heading = escapeHtml(stripMarkdown(d.heading || 'Certificate of Completion'));
  const recipient = escapeHtml(stripMarkdown(d.recipient || 'Anonymous'));
  const subject = escapeHtml(stripMarkdown(d.title || 'the quiz'));
  const scoreText = escapeHtml(stripMarkdown(d.score_text || ''));
  const dateText = escapeHtml(stripMarkdown(d.date || ''));
  const sig = escapeHtml(stripMarkdown(d.footer || ''));
  const avatar = avatarData
    ? `<img class="cert-avatar" src="${avatarData}" />`
    : `<div class="cert-avatar cert-avatar-empty">🎓</div>`;
  return `
  <div class="cert">
    <div class="cert-inner">
      <div class="cert-heading">${heading}</div>
      <div class="cert-rule"></div>
      ${avatar}
      <div class="cert-presented">This certifies that</div>
      <div class="cert-name">${recipient}</div>
      <div class="cert-body">has successfully completed the <b>${subject}</b> quiz${scoreText ? ` with a score of <b>${scoreText}</b>` : ''}.</div>
      <div class="cert-seal">✓</div>
      <div class="cert-foot">
        <div class="cert-date">${dateText}</div>
        <div class="cert-sig">${sig}</div>
      </div>
    </div>
  </div>`;
}

const ICON_CACHE_DIR = path.join(os.homedir(), '.cache', 'gamer-bot-icons');
const WOW_CLASS_COLORS = {
  warrior: '#C69B6D', druid: '#FF7C0A', hunter: '#AAD372', mage: '#3FC7EB', rogue: '#FFF468',
  priest: '#FFFFFF', paladin: '#F48CBA', warlock: '#8788EE', shaman: '#0070DD',
};
const WOW_QUALITY_COLORS = {
  POOR: '#9d9d9d', COMMON: '#e8e8e8', UNCOMMON: '#1eff00', RARE: '#0070dd', EPIC: '#a335ee',
  LEGENDARY: '#ff8000',
};

async function cachedBase64(url, maxAgeMs = Infinity) {
  if (!url) return null;
  const fs = require('fs');
  const file = path.join(ICON_CACHE_DIR, crypto.createHash('sha1').update(url).digest('hex'));
  try {
    if (Date.now() - fs.statSync(file).mtimeMs > maxAgeMs) throw new Error('stale');
    return fs.readFileSync(file, 'utf8');
  } catch (e) { /* not cached yet */ }
  const b64 = await toBase64(url);
  if (b64) {
    try {
      fs.mkdirSync(ICON_CACHE_DIR, { recursive: true });
      fs.writeFileSync(file, b64);
    } catch (e) { /* cache is best effort */ }
  }
  return b64;
}

/** Race portrait + class icon from wowhead's CDN (Blizzard has no render for Forever chars). */
const WOW_RACE_ICON_ALIASES = { highorderskyborne: 'skyborne' };
function wowPortraitUrl(c) {
  const raw = String(c.race || '').toLowerCase().replace(/[^a-z]/g, '');
  const race = WOW_RACE_ICON_ALIASES[raw] || raw;
  const gender = String(c.gender || 'male').toLowerCase().startsWith('f') ? 'female' : 'male';
  return race ? `https://wow.zamimg.com/images/wow/icons/large/race_${race}_${gender}.jpg` : '';
}
function wowClassIconUrl(c) {
  const cls = String(c.cls || '').toLowerCase().replace(/[^a-z]/g, '');
  return cls ? `https://wow.zamimg.com/images/wow/icons/large/classicon_${cls}.jpg` : '';
}

function wowIconUrls(d) {
  const urls = new Set();
  for (const o of d.owners || []) {
    for (const c of o.chars || []) {
      if (!c.visible) continue;
      [wowPortraitUrl(c), wowClassIconUrl(c), c.spec_icon, ...(c.gear || []).map(g => g.icon),
        ...(c.talent_trees || []).map(t => t.icon), ...(c.pets || []).flatMap(p => [p.icon, p.family_icon]),
        ...(c.professions || []).map(p => p.icon)]
        .forEach(u => u && urls.add(u));
    }
  }
  return [...urls];
}

function wowAgo(ms, now) {
  const m = Math.max(0, Math.round((now - ms) / 60000));
  if (m < 60) return `${m}m ago`;
  if (m < 1440) return `${Math.round(m / 60)}h ago`;
  return `${Math.round(m / 1440)}d ago`;
}

/** Talent points per tree ("0/17/0"), total spent and unspent (a point per level from 10). */
function wowTalentSplit(c) {
  const t = c.talent_trees || [];
  const spent = t.reduce((a, x) => a + (x.spent || 0), 0);
  return { text: t.map(x => x.spent || 0).join('/'), spent,
    free: Math.max(0, (c.level || 0) - 9 - spent) };
}

/** The pet shown on a card: the active one, else the first. */
function wowPet(c) {
  return (c.pets || []).find(p => p.active) || (c.pets || [])[0] || null;
}

function wowRestedEst(c, now) {
  if (!c.xp || !c.xp.next || !c.last_login) return 0;
  const hours = Math.max(0, ((now || Date.now()) - c.last_login) / 3600000);
  const m = 1 + 0.04 * Math.max(0, Math.min(5, Number(c.well_rested) || 0));
  const base = Math.max(0, Number(c.rested_base) || 0);
  return Math.round(Math.min(1.5 * m * c.xp.next, base + (c.xp.next * 0.05 * m * hours) / 8));
}

function wowCardExtras(c, icons, now) {
  const t = wowTalentSplit(c);
  const xp = c.xp && c.xp.next ? Math.min(100, (100 * c.xp.cur) / c.xp.next) : 0;
  const fmt = n => Number(n || 0).toLocaleString('en-US');
  const rested = wowRestedEst(c, now);
  const rw = c.xp && c.xp.next ? Math.min(100 - xp, (100 * rested) / c.xp.next) : 0;
  const restBar = rested > 0 ? `<u style="left:${xp}%;width:${rw}%"></u>` : '';
  const restTxt = rested > 0 ? ` · ~${fmt(rested)} rested` : '';
  const trees = (c.talent_trees || []).map(x => `<img class="${x.spent ? 'on' : ''}" src="${icons[x.icon] || ''}">`).join('');
  const pet = wowPet(c);
  return {
    guild: c.guild ? `<div class="gld">&lt;${escapeHtml(c.guild)}&gt;</div>` : '',
    xp: c.xp && c.xp.next ? `<div class="xp"><i style="width:${xp}%"></i>${restBar}<span>XP ${fmt(c.xp.cur)} / ${fmt(c.xp.next)} · ${Math.floor(xp)}%${restTxt}</span></div>` : '',
    talents: trees ? `<div class="meta"><span class="tri">${trees}<b>${t.text}</b>${t.free ? `<em class="free">+${t.free} unspent</em>` : ''}</span></div>` : '',
    petModel: pet && icons[pet.icon] ? `<div class="petm"><img src="${icons[pet.icon]}"></div>` : '',
    petRow: pet ? `<div class="petl">${icons[pet.family_icon] ? `<img src="${icons[pet.family_icon]}">` : ''}`
      + `<div><div class="pn"><b>${escapeHtml(pet.name)}</b> <span>Lv ${pet.level}${pet.family ? ` ${escapeHtml(pet.family)}` : ''}</span></div>`
      + `<div class="ps">${escapeHtml(pet.species || '')}${(c.pets || []).length > 1 ? ` · ${(c.pets.length - 1)} more stabled` : ''}</div></div>`
      + `<em>PET</em></div>` : '',
  };
}

const WOW_TIER_COLORS = { Apprentice: '#bdbdbd', Journeyman: '#1eff00', Expert: '#3a9cff', Artisan: '#c77dff' };

function buildWowPanel(c, icons, now) {
  if (!c.visible) {
    return `<div class="p ghost"><div class="por q">?</div><div>`
      + `<div class="nm">${escapeHtml(c.name)}</div><div class="sub">not visible yet · probably under level 10</div></div></div>`;
  }
  const col = WOW_CLASS_COLORS[String(c.cls || '').toLowerCase()] || '#cccccc';
  const spec = c.spec ? String(c.spec).replace(/\s+combat$/i, '') + ' ' : '';
  const gear = (c.gear || []).map(g => `<img class="gi" style="border-color:`
    + `${WOW_QUALITY_COLORS[g.quality] || '#666'}" src="${icons[g.icon] || ''}">`).join('');
  const prof2 = Object.fromEntries((c.professions || []).map(p => [p.name, p]));
  const profs = (c.profs || []).map(p => {
    const pct = p.max > 0 ? Math.min(100, (100 * p.cur) / p.max) : 0;
    const x = prof2[p.name] || {};
    const icon = icons[x.icon] ? `<img class="pi" src="${icons[x.icon]}">` : '';
    const tier = x.tier ? `<em class="tr" style="color:${WOW_TIER_COLORS[x.tier] || '#bbb'}">${escapeHtml(x.tier)}</em>` : '';
    return `<div class="pr">${icon}<span>${escapeHtml(p.name)}${tier}</span><div class="bar"><i style="width:`
      + `${pct}%;background:${col}"></i></div><b>${p.cur}</b></div>`;
  }).join('');
  const sets = (c.sets || []).map(st => `<div class="set"><b>${escapeHtml(st.name)} `
    + `${st.have}/${st.total}</b>${(st.active || []).length ? ' · ' : ''}`
    + `${(st.active || []).map(escapeHtml).join(' · ')}</div>`).join('');
  const badge = icons[c.spec_icon] || icons[wowClassIconUrl(c)] || '';
  const portrait = icons[wowPortraitUrl(c)] || '';
  // The API only updates on logout, so last_login is really the logout time.
  const seen = c.last_login ? ` · logged out ${wowAgo(c.last_login, now)}` : '';
  const x = wowCardExtras(c, icons, now);
  const rend = icons[c.render] ? `<div class="rend${x.petModel ? ' withpet' : ''}"><img src="${icons[c.render]}"></div>` : '';
  return `<div class="p" style="--c:${col}">${rend}${x.petModel}
    <div class="top"><div class="porw">${portrait ? `<img class="por" src="${portrait}">`
      : '<div class="por q">?</div>'}${badge ? `<img class="ci" src="${badge}">` : ''}</div>
    <div><div class="nm">${escapeHtml(c.name)}</div>${x.guild}
    <div class="cl">Lv ${c.level} ${escapeHtml(spec)}${escapeHtml(c.cls || '')}</div>
    <div class="sub">${escapeHtml(c.gender || '')} ${escapeHtml(c.race || '')} · `
      + `${escapeHtml(c.faction || '')}${seen}</div></div>
    <div class="lvl">${c.level}</div></div>${x.xp}
    <div class="chips"><span><em>HP</em>${c.hp}</span><span><em>${escapeHtml(c.power_type || 'Power')}`
      + `</em>${c.power}</span><span><em>iLvl</em>${c.ilvl}</span><span><em>Armor</em>${c.armor}</span>`
      + `<span><em>AP</em>${c.ap}</span></div>
    <div class="stats"><span>STR <b>${c.str}</b></span><span>AGI <b>${c.agi}</b></span>`
      + `<span>STA <b>${c.sta}</b></span><span>INT <b>${c.int}</b></span></div>${x.talents}${x.petRow}
    <div class="gear">${gear}</div>${sets ? `<div class="sets">${sets}</div>` : ''}<div class="profs">${profs}</div></div>`;
}

const WOW_ROW_CARDS = 4;

/** Owners packed into rows: each row holds whole owner groups, at most WOW_ROW_CARDS cards. */
function wowRows(owners) {
  const rows = [];
  for (const o of owners || []) {
    const n = Math.max(1, (o.chars || []).length);
    let row = rows.find(r => r.n + n <= WOW_ROW_CARDS);
    if (!row) { row = { n: 0, owners: [] }; rows.push(row); }
    row.owners.push(o);
    row.n += n;
  }
  return rows;
}

function buildWowRosterHtml(d, icons, now = Date.now()) {
  const group = o => {
    const n = (o.chars || []).length;
    const cols = Math.min(WOW_ROW_CARDS, Math.max(1, n));
    return `<div class="grp" style="width:${cols * 466 + (cols - 1) * 12}px"><div class="gh">${escapeHtml(o.owner)}<span>${n} character`
      + `${n === 1 ? '' : 's'}</span></div><div class="gc">`
      + `${(o.chars || []).map(c => buildWowPanel(o.well_rested ? { ...c, well_rested: o.well_rested } : c, icons, now)).join('')}</div></div>`;
  };
  const body = wowRows(d.owners).map(r => `<div class="wrow">${r.owners.map(group).join('')}</div>`)
    .join('');
  return `<!DOCTYPE html><html><head><style>
  *{margin:0;padding:0;box-sizing:border-box} body{background:transparent;font-family:Inter,sans-serif;color:#eee}
  .card{width:2010px;padding:28px;border-radius:18px;background:radial-gradient(ellipse at top,#2b2318 0%,#120f0c 60%,#0a0908 100%);box-shadow:0 0 0 1px #4a3a22}
  h1{font-size:30px;color:#f8d78a;letter-spacing:1px;font-weight:800;text-shadow:0 2px 8px #000}
  .hsub{color:#a89878;font-size:14px;margin:4px 0 18px}
  .wrow{display:flex;align-items:stretch;padding:14px 0;border-top:2px solid #4a3a22}
  .wrow:first-of-type{border-top:0;padding-top:4px}
  .grp{flex:none;box-sizing:content-box;display:flex;flex-direction:column;padding:0 16px;border-left:2px solid #4a3a22}
  .grp:first-child{border-left:0;padding-left:0}
  .gh{font-size:21px;font-weight:800;color:#f3e6c8;margin-bottom:10px}
  .gh span{font-size:13px;color:#8f7f60;margin-left:10px;font-weight:500}
  .gc{display:flex;gap:12px;flex-wrap:wrap;align-items:flex-start;max-width:1900px}
  .gc .p{flex:none;width:466px}
  .p{position:relative;overflow:hidden;flex:1 1 440px;max-width:466px;background:linear-gradient(135deg,color-mix(in srgb,var(--c) 14%,transparent),rgba(255,255,255,.035));border:1px solid color-mix(in srgb,var(--c) 45%,transparent);border-left:4px solid var(--c);border-radius:12px;padding:14px}
  .p>*:not(.rend):not(.petm){position:relative;z-index:1}
  .rend.withpet{right:150px}
  .petm{position:absolute;top:40px;right:8px;width:140px;height:132px;z-index:0}
  .petm img{display:none}.petm canvas{position:absolute;filter:brightness(1.35) drop-shadow(0 0 6px rgba(0,0,0,.7))}
  .gld{font-size:12.5px;color:#ffd27a;margin-top:1px}
  .xp{position:relative;height:13px;margin:9px 0 0;background:rgba(0,0,0,.45);border:1px solid rgba(255,255,255,.12);border-radius:7px;overflow:hidden}
  .xp i{position:absolute;inset:0 auto 0 0;background:linear-gradient(90deg,#7a3fd0,#b67cff)}
  .xp u{position:absolute;top:0;bottom:0;background:repeating-linear-gradient(135deg,rgba(80,150,255,.55) 0 6px,rgba(80,150,255,.35) 6px 12px);border-right:2px solid #6fb4ff;box-shadow:inset 0 0 6px rgba(111,180,255,.6)}
  .xp span{position:relative;display:block;text-align:center;font-size:10px;line-height:12px;color:#fff;font-weight:700;text-shadow:0 1px 2px #000}
  .meta{display:flex;gap:8px;flex-wrap:wrap;margin-top:8px}
  .meta>span{display:flex;align-items:center;gap:6px;background:rgba(0,0,0,.35);border:1px solid rgba(255,255,255,.1);border-radius:8px;padding:3px 8px 3px 4px;font-size:13px;color:#ddd}
  .meta img{width:20px;height:20px;border-radius:4px;opacity:.35}.meta img.on{opacity:1}.meta b{color:#fff}.meta .free{color:#ffd100;font-style:normal}
  .petl{display:flex;align-items:center;gap:9px;margin-top:8px;padding:6px 10px 6px 6px;border-radius:9px;background:linear-gradient(90deg,rgba(170,211,114,.16),rgba(0,0,0,.3));border:1px solid rgba(170,211,114,.35)}
  .petl img{width:34px;height:34px;border-radius:6px;border:1px solid #aad372}
  .petl .pn{font-size:14px;color:#ddd}.petl .pn b{color:#fff;font-size:15px}.petl .pn span{color:#aad372;font-weight:700}
  .petl .ps{font-size:12px;color:#9aa0a0}.petl em{margin-left:auto;font-style:normal;font-size:10px;letter-spacing:.15em;color:#aad372;font-weight:800}
  .rend{position:absolute;top:4px;right:52px;width:130px;height:186px;z-index:0;overflow:hidden}
  .rend img{display:none} .rend canvas{position:absolute;filter:drop-shadow(0 0 8px rgba(0,0,0,.55))}
  .ghost{display:flex;gap:14px;align-items:center;opacity:.5;border:1px dashed #666;--c:#666;align-self:flex-start}
  .top{display:flex;gap:14px;align-items:center;position:relative}
  .porw{position:relative} .por{width:64px;height:64px;border-radius:10px;border:2px solid var(--c);box-shadow:0 0 14px color-mix(in srgb,var(--c) 50%,transparent)}
  .q{display:flex;align-items:center;justify-content:center;font-size:30px;color:#888;border-color:#666;background:#222}
  .ci{position:absolute;right:-8px;bottom:-8px;width:28px;height:28px;border-radius:50%;border:2px solid #111}
  .nm{font-size:20px;font-weight:800} .cl{color:var(--c);font-weight:700;font-size:15px;margin-top:2px} .sub{color:#9a9a9a;font-size:12px;margin-top:3px}
  .lvl{position:absolute;right:0;top:0;font-size:34px;font-weight:900;color:color-mix(in srgb,var(--c) 35%,transparent)}
  .chips{display:flex;gap:6px;margin-top:14px;flex-wrap:wrap} .chips span{background:rgba(0,0,0,.35);border:1px solid rgba(255,255,255,.08);border-radius:7px;padding:4px 8px;font-size:13px;font-weight:700}
  .chips em{font-style:normal;color:#8d8d8d;font-weight:500;margin-right:5px;font-size:11px}
  .stats{display:flex;gap:14px;margin-top:8px;font-size:12px;color:#999} .stats b{color:#eee}
  .gear{display:flex;gap:4px;margin-top:10px;flex-wrap:wrap} .gi{width:34px;height:34px;border-radius:5px;border:2px solid}
  .sets{margin-top:8px;font-size:13px;color:#b9b9b9;line-height:1.35} .set b{color:#1eff00;font-weight:600}
  .profs{margin-top:10px;display:grid;grid-template-columns:1fr 1fr;gap:4px 14px}
  .profs{gap:6px 14px}
  .pr{display:flex;align-items:center;gap:6px;font-size:11.5px;color:#bbb} .pr span{width:86px;line-height:1.1} .pr b{width:24px;text-align:right;color:#eee}
  .pi{width:22px;height:22px;border-radius:4px;flex:none} .tr{display:block;font-style:normal;font-size:10px;font-weight:700}
  .bar{flex:1;height:5px;background:rgba(255,255,255,.08);border-radius:3px;overflow:hidden} .bar i{display:block;height:100%}
  /* owner (100000000000000001), 2026-11-09 13:33 EST: "make the last updated text on wow to white and larger font" */
  .ft{color:#ffffff;font-size:15px;margin-top:6px;text-align:right}
  </style></head><body><div class="card">${d.title ? `<h1>${escapeHtml(d.title)}</h1>` : ''}
  ${d.subtitle ? `<div class="hsub">${escapeHtml(d.subtitle)}</div>` : ''}${body}
  <div class="ft">${escapeHtml(d.footer || '')}</div></div>
  <script>
  // Crop each character render to its visible pixels and fit it into its box (the API image is
  // 1600x1200 with the character small in the middle). Faint near-transparent pixels around the
  // model would show as a shaded box, so they are cleared. Runs on 'load', before the screenshot.
  window.addEventListener('load', () => {
    document.querySelectorAll('.rend img').forEach(im => {
      try {
        const w = im.naturalWidth, h = im.naturalHeight, cv = document.createElement('canvas');
        cv.width = w; cv.height = h;
        const g = cv.getContext('2d'); g.drawImage(im, 0, 0);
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
        const bw = x1 - x0 + 1, bh = y1 - y0 + 1, s = Math.min(H / bh, W / bw);
        cv.style.width = (w * s) + 'px';
        cv.style.left = ((W - bw * s) / 2 - x0 * s) + 'px';
        cv.style.top = (-y0 * s) + 'px';
        im.replaceWith(cv);
      } catch (e) { /* leave the box empty */ }
    });
    // Pet renders are game models on a flat dark backdrop (a JPEG, no transparency): fade out
    // pixels close to the corner colour, then crop to the creature and stand it on the box floor.
    document.querySelectorAll('.petm img').forEach(im => {
      try {
        const w = im.naturalWidth, h = im.naturalHeight, cv = document.createElement('canvas');
        cv.width = w; cv.height = h;
        const g = cv.getContext('2d'); g.drawImage(im, 0, 0);
        const img = g.getImageData(0, 0, w, h), px = img.data;
        const bg = [px[0], px[1], px[2]];
        let x0 = w, y0 = h, x1 = -1, y1 = -1;
        for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
          const i = (y * w + x) * 4;
          const d = Math.max(Math.abs(px[i] - bg[0]), Math.abs(px[i + 1] - bg[1]), Math.abs(px[i + 2] - bg[2]));
          const a = Math.max(0, Math.min(1, (d - 6) / 16));
          px[i + 3] = Math.round(a * 255);
          if (a > 0.5) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; }
        }
        if (x1 < 0) return;
        g.putImageData(img, 0, 0);
        const box = im.parentNode, W = box.clientWidth, H = box.clientHeight;
        const bw = x1 - x0 + 1, bh = y1 - y0 + 1, s = Math.min(H / bh, W / bw);
        cv.style.width = (w * s) + 'px'; cv.style.height = (h * s) + 'px';
        cv.style.left = ((W - bw * s) / 2 - x0 * s) + 'px';
        cv.style.top = (H - bh * s - y0 * s) + 'px';
        im.replaceWith(cv);
      } catch (e) { /* leave the box empty */ }
    });
  });
  </script></body></html>`;
}

async function buildWowRoster(d) {
  const icons = {};
  await Promise.all(wowIconUrls(d).map(async u => { icons[u] = await cachedBase64(u); }));
  const renders = (d.owners || []).flatMap(o => o.chars || []).filter(c => c.visible && c.render);
  await Promise.all(renders.map(async c => {
    icons[c.render] = await cachedBase64(c.render, 3 * 3600 * 1000);
  }));
  return buildWowRosterHtml(d, icons);
}

async function buildHtml() {
  if (template === 'wow_roster') return buildWowRoster(data);
  const isLetterboxd = template === 'letterboxd';
  const isCertificate = template === 'certificate';
  // In parallel, so the worst case is one IMAGE_FETCH_TIMEOUT_MS rather than three.
  // The letterboxd backdrop is the poster itself, so it is fetched once.
  const posterUrl = isLetterboxd ? (data.poster_url || imageUrl) : '';
  const [posterData, avatarData, fetchedBg] = await Promise.all([
    toBase64(posterUrl),
    (isLetterboxd || isCertificate) ? toBase64(data.avatar_url) : null,
    imageUrl && imageUrl !== posterUrl ? toBase64(imageUrl) : null,
  ]);
  const base64Bg = imageUrl && imageUrl === posterUrl ? posterData : fetchedBg;
  const bgImage = base64Bg
    ? `background-image: url('${base64Bg}'); background-size: cover; background-position: center;`
    : FALLBACK_BG;

  const iconMap = await prefetchIcons(data.sections);

  function buildBody() {
    switch (template) {
      case 'list': return buildList(data.items);
      case 'status': return buildFields(data.fields);
      case 'info':
      default: return buildSections(data.sections, iconMap);
    }
  }

  return `<!DOCTYPE html>
<html>
<head>
<style>
  /* Inter (fonts-inter) and Noto Color Emoji are installed system-wide, so no
     webfont fetch is needed at render time. */

  * { margin: 0; padding: 0; box-sizing: border-box; }

  body {
    background: transparent;
    padding: 0;
    margin: 0;
    font-family: 'Noto Color Emoji', 'Inter', sans-serif;
  }

  .card {
    font-family: 'Inter', -apple-system, BlinkMacSystemFont, 'Noto Color Emoji', sans-serif;
    width: 520px;
    border-radius: 16px;
    overflow: hidden;
    position: relative;
    box-shadow: 0 12px 40px rgba(0,0,0,0.6), 0 0 0 1px rgba(255,255,255,0.08);
  }

  .card-bg {
    ${bgImage}
    position: absolute;
    inset: 0;
    z-index: 0;
  }

  .card-bg::after {
    content: '';
    position: absolute;
    inset: 0;
    background: linear-gradient(
      180deg,
      rgba(0,0,0,0.4) 0%,
      rgba(0,0,0,0.7) 40%,
      rgba(0,0,0,0.85) 100%
    );
  }

  .card-content {
    position: relative;
    z-index: 1;
    padding: 28px 28px 24px;
  }

  .accent-line {
    width: 40px;
    height: 3px;
    background: ${color};
    border-radius: 2px;
    margin-bottom: 14px;
    box-shadow: 0 0 12px ${color}80;
  }

  .title {
    font-size: 22px;
    font-weight: 800;
    color: #ffffff;
    margin-bottom: 20px;
    letter-spacing: -0.03em;
    line-height: 1.2;
    text-shadow: 0 2px 8px rgba(0,0,0,0.5);
  }

  .section {
    margin-bottom: 10px;
    padding: 12px 16px;
    background: rgba(255,255,255,0.07);
    backdrop-filter: blur(12px);
    -webkit-backdrop-filter: blur(12px);
    border-radius: 10px;
    border: 1px solid rgba(255,255,255,0.08);
  }

  .section:last-child { margin-bottom: 0; }

  .section-heading {
    font-size: 13px;
    font-weight: 700;
    color: ${color};
    margin-bottom: 8px;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    text-shadow: 0 0 10px ${color}40;
  }

  .section-body {
    font-size: 14px;
    color: rgba(255,255,255,0.85);
    line-height: 1.55;
  }

  .champ-grid {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
  }

  .champ {
    display: flex;
    flex-direction: column;
    align-items: center;
    width: 56px;
  }

  .champ-icon {
    width: 42px;
    height: 42px;
    border-radius: 50%;
    object-fit: cover;
    border: 2px solid rgba(255,255,255,0.15);
    box-shadow: 0 2px 8px rgba(0,0,0,0.4);
  }

  .champ-icon-placeholder {
    display: flex;
    align-items: center;
    justify-content: center;
    background: rgba(255,255,255,0.1);
    color: rgba(255,255,255,0.6);
    font-size: 16px;
    font-weight: 700;
  }

  .champ-name {
    font-size: 9px;
    font-weight: 600;
    color: rgba(255,255,255,0.8);
    margin-top: 4px;
    text-align: center;
    line-height: 1.2;
    max-width: 56px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .list-item {
    display: flex;
    align-items: flex-start;
    gap: 14px;
    margin-bottom: 8px;
    padding: 11px 16px;
    background: rgba(255,255,255,0.07);
    backdrop-filter: blur(12px);
    -webkit-backdrop-filter: blur(12px);
    border-radius: 10px;
    border: 1px solid rgba(255,255,255,0.08);
  }

  .list-item:last-child { margin-bottom: 0; }

  .list-num {
    font-size: 12px;
    font-weight: 800;
    color: #fff;
    min-width: 26px;
    height: 26px;
    display: flex;
    align-items: center;
    justify-content: center;
    background: ${color};
    border-radius: 8px;
    flex-shrink: 0;
    box-shadow: 0 2px 8px ${color}60;
  }

  .list-text {
    font-size: 14px;
    color: rgba(255,255,255,0.85);
    line-height: 1.5;
    padding-top: 3px;
  }

  .fields {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 10px;
  }

  .field {
    padding: 14px 16px;
    background: rgba(255,255,255,0.07);
    backdrop-filter: blur(12px);
    -webkit-backdrop-filter: blur(12px);
    border-radius: 10px;
    border: 1px solid rgba(255,255,255,0.08);
  }

  .field-label {
    font-size: 10px;
    font-weight: 700;
    color: ${color};
    text-transform: uppercase;
    letter-spacing: 0.08em;
    margin-bottom: 6px;
  }

  .field-value {
    font-size: 16px;
    font-weight: 700;
    color: #ffffff;
    text-shadow: 0 1px 4px rgba(0,0,0,0.3);
  }

  .footer {
    margin-top: 18px;
    padding-top: 14px;
    border-top: 1px solid rgba(255,255,255,0.08);
    font-size: 11px;
    color: rgba(255,255,255,0.35);
    letter-spacing: 0.02em;
  }

  /* ── letterboxd rating card ─────────────────────────────────────────── */

  .lb-card { width: 600px; }

  /* The poster doubles as the backdrop: blown up, blurred and dimmed hard so the
     text stays readable over any poster, bright or dark. */
  .lb-card .card-bg { filter: blur(26px) saturate(1.3); transform: scale(1.25); }
  .lb-card .card-bg::after {
    background: linear-gradient(
      100deg,
      rgba(12,14,17,0.93) 0%,
      rgba(12,14,17,0.84) 48%,
      rgba(12,14,17,0.62) 100%
    );
  }

  .lb-row {
    position: relative;
    z-index: 1;
    display: flex;
    gap: 20px;
    padding: 22px 24px 26px;
  }

  .lb-poster {
    width: 104px;
    height: 156px;
    flex-shrink: 0;
    border-radius: 8px;
    object-fit: cover;
    border: 1px solid rgba(255,255,255,0.14);
    box-shadow: 0 8px 24px rgba(0,0,0,0.65);
  }

  .lb-poster-empty {
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 34px;
    background: rgba(255,255,255,0.07);
  }

  .lb-main { flex: 1; min-width: 0; }

  /* Plain text flow, not flex: a two-line title must let the year follow the last
     word instead of being pushed onto a line of its own. */
  .lb-head { line-height: 1.15; }

  .lb-title {
    display: inline;
    font-size: 25px;
    font-weight: 800;
    color: #ffffff;
    letter-spacing: -0.025em;
    line-height: 1.15;
    text-shadow: 0 2px 10px rgba(0,0,0,0.55);
  }

  .lb-year {
    display: inline;
    font-size: 16px;
    font-weight: 600;
    color: rgba(255,255,255,0.42);
    margin-left: 8px;
    white-space: nowrap;
  }

  .lb-meta {
    margin-top: 11px;
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 7px;
  }

  .lb-runtime {
    font-size: 12px;
    font-weight: 700;
    color: rgba(255,255,255,0.62);
    letter-spacing: 0.02em;
  }

  .lb-dot {
    width: 3px;
    height: 3px;
    border-radius: 50%;
    background: rgba(255,255,255,0.3);
  }

  .lb-tag {
    font-size: 10px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.07em;
    color: rgba(255,255,255,0.78);
    background: rgba(255,255,255,0.09);
    border: 1px solid rgba(255,255,255,0.11);
    padding: 3px 8px;
    border-radius: 5px;
  }

  .lb-rule {
    height: 1px;
    background: rgba(255,255,255,0.11);
    margin: 15px 0 13px;
  }

  /* Centre-aligned, not baseline: the avatar is a replaced element and would sit
     wrong against a text baseline. */
  .lb-rating { display: flex; align-items: center; gap: 11px; }

  /* Whose rating this is. Sits level with the stars, immediately left of them. */
  .lb-avatar {
    width: 27px;
    height: 27px;
    border-radius: 50%;
    object-fit: cover;
    border: 1px solid rgba(255,255,255,0.22);
    box-shadow: 0 2px 8px rgba(0,0,0,0.5);
  }

  .lb-stars {
    font-size: 23px;
    line-height: 1;
    color: ${color};
    letter-spacing: 1px;
    text-shadow: 0 0 14px ${color}55;
  }

  .lb-score {
    font-size: 14px;
    font-weight: 700;
    color: rgba(255,255,255,0.55);
  }

  .lb-was {
    font-size: 12px;
    font-weight: 600;
    color: rgba(255,255,255,0.42);
  }

  .lb-time {
    position: absolute;
    z-index: 1;
    right: 24px;
    bottom: 14px;
    font-size: 10px;
    font-weight: 500;
    color: rgba(255,255,255,0.34);
    letter-spacing: 0.04em;
  }

  /* ── completion certificate ─────────────────────────────────────────── */

  .cert-card { width: 720px; border-radius: 10px; }
  .cert-card .card-bg { display: none; }

  .cert {
    position: relative;
    z-index: 1;
    padding: 12px;
    background: linear-gradient(135deg, #d9b64e 0%, #b8912f 50%, #d9b64e 100%);
    border-radius: 10px;
  }

  .cert-inner {
    background: #fbf7ea;
    border: 2px solid ${color};
    border-radius: 6px;
    padding: 34px 44px 30px;
    text-align: center;
    color: #22305c;
    font-family: 'Georgia', 'Times New Roman', serif;
  }

  .cert-heading {
    font-size: 30px;
    font-weight: 800;
    letter-spacing: 0.12em;
    text-transform: uppercase;
    color: #22305c;
  }

  .cert-rule {
    width: 90px;
    height: 3px;
    margin: 12px auto 20px;
    background: ${color};
    border-radius: 2px;
  }

  .cert-avatar {
    width: 92px;
    height: 92px;
    border-radius: 50%;
    object-fit: cover;
    border: 3px solid ${color};
    box-shadow: 0 4px 14px rgba(0,0,0,0.25);
    display: block;
    margin: 0 auto 14px;
  }

  .cert-avatar-empty {
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 40px;
    background: #eee6cf;
  }

  .cert-presented {
    font-size: 14px;
    font-style: italic;
    color: #6a5f43;
    letter-spacing: 0.04em;
    margin-bottom: 6px;
  }

  .cert-name {
    font-size: 36px;
    font-weight: 800;
    color: #22305c;
    letter-spacing: 0.01em;
    margin-bottom: 12px;
    border-bottom: 2px solid ${color};
    display: inline-block;
    padding: 0 18px 6px;
  }

  .cert-body {
    font-size: 16px;
    line-height: 1.5;
    color: #3a3a3a;
    max-width: 520px;
    margin: 8px auto 0;
  }

  .cert-seal {
    width: 58px;
    height: 58px;
    border-radius: 50%;
    margin: 20px auto 0;
    background: radial-gradient(circle at 35% 30%, #e7c85a, ${color});
    color: #ffffff;
    font-size: 30px;
    font-weight: 900;
    display: flex;
    align-items: center;
    justify-content: center;
    box-shadow: 0 3px 10px rgba(0,0,0,0.3);
    border: 2px solid #ffffff;
  }

  .cert-foot {
    display: flex;
    justify-content: space-between;
    align-items: flex-end;
    margin-top: 26px;
    gap: 20px;
  }

  .cert-date, .cert-sig {
    font-size: 12px;
    color: #6a5f43;
    border-top: 1px solid #c9bfa0;
    padding-top: 6px;
    min-width: 180px;
  }

  .cert-date { text-align: left; }
  .cert-sig { text-align: right; }
</style>
</head>
<body>
  <div class="card${isLetterboxd ? ' lb-card' : ''}${isCertificate ? ' cert-card' : ''}">
    <div class="card-bg"></div>
    ${isLetterboxd ? buildLetterboxd(data, posterData, avatarData)
      : isCertificate ? buildCertificate(data, avatarData)
      : `<div class="card-content">
      <div class="accent-line"></div>
      ${title ? `<div class="title">${escapeHtml(stripMarkdown(title))}</div>` : ''}
      ${buildBody()}
      ${footer ? `<div class="footer">${escapeHtml(stripMarkdown(footer))}</div>` : ''}
    </div>`}
  </div>
</body>
</html>`;
}

// Prefer the Chromium puppeteer downloaded for us (version-matched, installed by
// `npm install` in this dir). Only fall back to a system browser if it is missing.
function resolveExecPath() {
  const fs = require('fs');
  let execPath = undefined;
  try {
    execPath = puppeteer.executablePath();
    if (!fs.existsSync(execPath)) execPath = undefined;
  } catch (e) {
    execPath = undefined;
  }
  if (!execPath) {
    const systemPaths = [
      '/usr/bin/chromium',
      '/usr/bin/google-chrome-stable',
      '/usr/bin/google-chrome',
      '/usr/bin/chromium-browser',
    ];
    for (const p of systemPaths) {
      if (fs.existsSync(p)) { execPath = p; break; }
    }
  }
  return execPath;
}

function buildLaunchOpts(execPath) {
  const launchOpts = {
    headless: true,
    // Must stay BELOW ATTEMPT_TIMEOUT_MS. It used to be 120s - longer than the whole
    // 100s render budget - so one wedged CDP call held attempt #1 until the watchdog
    // killed the process, and the retry never ran. That is how the ballerina, gone-girl
    // and city-of-god cards (Aug 18-29) each sat 100s and fell back to plain text.
    // A healthy call answers in milliseconds; a stuck one should fail fast and retry.
    protocolTimeout: 20000,
    args: [
      '--no-sandbox',
      '--disable-setuid-sandbox',
      '--disable-dev-shm-usage',
      '--disable-gpu',
      '--disable-software-rasterizer',
      '--disable-extensions',
      '--no-first-run',
      // No --single-process / --no-zygote: Chromium documents single-process as
      // unsupported, and it is the classic source of intermittent headless hangs.
      '--disable-background-networking',
      '--disable-default-apps',
      '--disable-sync',
      '--disable-translate',
      '--hide-scrollbars',
      '--metrics-recording-only',
      '--mute-audio',
      '--safebrowsing-disable-auto-update',
    ]
  };
  if (execPath) launchOpts.executablePath = execPath;
  return launchOpts;
}

const HARD_TIMEOUT_MS = 100000;
// A healthy render (launch, setContent, screenshot, close) takes ~4s on this host.
// Past this the attempt's Chromium is SIGKILLed and a fresh one tries. Without a
// per-attempt clock a single wedged call consumed the entire budget.
const ATTEMPT_TIMEOUT_MS = 25000;
const MAX_ATTEMPTS = 3;
// browser.close() is itself a CDP round-trip, so it hangs on exactly the
// browsers most in need of teardown. Past this we stop asking and SIGKILL.
const CLOSE_TIMEOUT_MS = 5000;

// Browser currently owned by renderOnce, so a bail-out can SIGKILL it rather
// than orphaning a headless Chromium on the host.
let activeBrowser = null;

// Closes the browser, or kills it outright if the graceful close stalls.
async function closeBrowser(browser) {
  const proc = browser.process();
  let timer;
  const killed = new Promise(resolve => {
    timer = setTimeout(() => {
      console.error('browser.close() stalled - SIGKILLing Chromium');
      try { if (proc) proc.kill('SIGKILL'); } catch (e) { /* already gone */ }
      resolve();
    }, CLOSE_TIMEOUT_MS);
  });
  await Promise.race([browser.close().catch(() => {}), killed]);
  clearTimeout(timer);
}

// One render attempt: launch, screenshot the .card, tear down. The browser is
// always closed in finally so a failed attempt can't leak a Chromium process.
async function renderOnce(html, launchOpts) {
  const browser = await puppeteer.launch(launchOpts);
  activeBrowser = browser;
  try {
    const page = await browser.newPage();
    // Viewport must be at least as wide as the card or the screenshot clips it.
    const cardWidth = template === 'letterboxd' ? 640 : template === 'certificate' ? 760
      : template === 'wow_roster' ? 2070 : 600;
    // The wide wow_roster (2010 css px) at 1.5x is ~3000 px, plenty for Discord's viewer.
    await page.setViewport({ width: cardWidth, height: 800,
      deviceScaleFactor: template === 'wow_roster' ? 1.5 : 2 });
    // Every image is already an inline data: URI and fonts are system-installed, so
    // there is no network to go idle on - 'load' is the right signal. networkidle2
    // could sit its full 30s and then re-run setContent with no timeout at all.
    await page.setContent(html, { waitUntil: 'load', timeout: 15000 });

    const card = await page.$('.card');
    const tmpFile = path.join(os.tmpdir(), `card-${crypto.randomUUID()}.png`);
    await card.screenshot({ path: tmpFile, omitBackground: true });
    return tmpFile;
  } finally {
    activeBrowser = null;
    await closeBrowser(browser);
  }
}

// Runs one attempt against its own deadline. On expiry the attempt's Chromium is
// SIGKILLed, which also unblocks whatever puppeteer call it was stuck in.
async function attemptWithDeadline(html, launchOpts, ms) {
  let timer;
  const deadline = new Promise((_, reject) => {
    timer = setTimeout(() => {
      if (activeBrowser) {
        try { activeBrowser.process().kill('SIGKILL'); } catch (e) { /* already gone */ }
      }
      reject(new Error(`attempt exceeded ${ms}ms`));
    }, ms);
  });
  const attempt = renderOnce(html, launchOpts);
  attempt.catch(() => {}); // a late rejection after the deadline must not crash node
  try {
    return await Promise.race([attempt, deadline]);
  } finally {
    clearTimeout(timer);
  }
}

async function main() {
  const html = await buildHtml();
  const launchOpts = buildLaunchOpts(resolveExecPath());
  let lastError;
  for (let i = 1; i <= MAX_ATTEMPTS; i++) {
    try {
      return await attemptWithDeadline(html, launchOpts, ATTEMPT_TIMEOUT_MS);
    } catch (e) {
      // Transient CDP timeouts / wedged launches clear on a fresh browser.
      lastError = e;
      console.error(`Card render attempt ${i}/${MAX_ATTEMPTS} failed: ${e.message}`);
      activeBrowser = null;
    }
  }
  throw lastError;
}

if (require.main === module) {
  // Backstop: bail out on our own clock so the caller logs a failure instead of
  // waiting forever. unref() so a healthy render is never held open by the timer.
  const watchdog = setTimeout(() => {
    console.error(`Card render exceeded ${HARD_TIMEOUT_MS}ms - aborting`);
    if (activeBrowser) {
      try { activeBrowser.process().kill('SIGKILL'); } catch (e) { /* already gone */ }
    }
    process.exit(1);
  }, HARD_TIMEOUT_MS);
  watchdog.unref();

  main()
    // Exit explicitly: a timed-out attempt's launch can still be holding a child
    // process handle, which would otherwise keep node alive until the Java backstop.
    .then(tmpFile => {
      clearTimeout(watchdog);
      process.stdout.write(tmpFile, () => process.exit(0));
    })
    .catch(err => { clearTimeout(watchdog); console.error(err); process.exit(1); });
}

module.exports = {
  wowRestedEst,
  buildLaunchOpts, resolveExecPath, renderOnce, closeBrowser, attemptWithDeadline,
  buildWowRosterHtml, wowIconUrls, wowPortraitUrl, cachedBase64, wowRows, wowTalentSplit, wowCardExtras,
  HARD_TIMEOUT_MS, CLOSE_TIMEOUT_MS, ATTEMPT_TIMEOUT_MS, MAX_ATTEMPTS, IMAGE_FETCH_TIMEOUT_MS,
};
