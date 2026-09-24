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
          iconMap[c.icon_url] = null;          promises.push(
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

async function buildHtml() {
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
      try { if (proc) proc.kill('SIGKILL'); } catch (e) {  }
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
    const cardWidth = template === 'letterboxd' ? 640 : template === 'certificate' ? 760 : 600;
    await page.setViewport({ width: cardWidth, height: 800, deviceScaleFactor: 2 });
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
        try { activeBrowser.process().kill('SIGKILL'); } catch (e) {  }
      }
      reject(new Error(`attempt exceeded ${ms}ms`));
    }, ms);
  });
  const attempt = renderOnce(html, launchOpts);
  attempt.catch(() => {});  try {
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
      try { activeBrowser.process().kill('SIGKILL'); } catch (e) {  }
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
  buildLaunchOpts, resolveExecPath, renderOnce, closeBrowser, attemptWithDeadline,
  HARD_TIMEOUT_MS, CLOSE_TIMEOUT_MS, ATTEMPT_TIMEOUT_MS, MAX_ATTEMPTS, IMAGE_FETCH_TIMEOUT_MS,
};
