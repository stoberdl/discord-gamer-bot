const puppeteer = require('puppeteer');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const https = require('https');
const http = require('http');

const data = JSON.parse(process.argv[2]);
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

async function toBase64(url) {
  if (!url) return null;
  try {
    const { buffer, contentType } = await fetchUrl(url);
    if (buffer.length < 500) return null;
    if (!contentType.startsWith('image/')) {
      console.error('Not an image:', url, contentType);
      return null;
    }
    return `data:${contentType};base64,${buffer.toString('base64')}`;
  } catch (e) {
    console.error('Image fetch failed:', url, e.message);
    return null;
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

async function buildHtml() {
  const base64Bg = await toBase64(imageUrl);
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
</style>
</head>
<body>
  <div class="card">
    <div class="card-bg"></div>
    <div class="card-content">
      <div class="accent-line"></div>
      ${title ? `<div class="title">${escapeHtml(stripMarkdown(title))}</div>` : ''}
      ${buildBody()}
      ${footer ? `<div class="footer">${escapeHtml(stripMarkdown(footer))}</div>` : ''}
    </div>
  </div>
</body>
</html>`;
}

(async () => {
  const html = await buildHtml();

  // Prefer the Chromium puppeteer downloaded for us (version-matched, installed by
  // `npm install` in this dir). Only fall back to a system browser if it is missing.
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

  const launchOpts = {
    headless: true,
    args: [
      '--no-sandbox',
      '--disable-setuid-sandbox',
      '--disable-dev-shm-usage',
      '--disable-gpu',
      '--disable-software-rasterizer',
      '--disable-extensions',
      '--no-first-run',
      '--no-zygote',
      '--single-process',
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

  const browser = await puppeteer.launch(launchOpts);

  const page = await browser.newPage();
  await page.setViewport({ width: 600, height: 800, deviceScaleFactor: 2 });
  await page.setContent(html, { waitUntil: 'networkidle2', timeout: 15000 }).catch(() =>
    page.setContent(html, { waitUntil: 'domcontentloaded' })
  );

  const card = await page.$('.card');
  const tmpFile = path.join(os.tmpdir(), `card-${crypto.randomUUID()}.png`);
  await card.screenshot({ path: tmpFile, omitBackground: true });

  await browser.close();
  process.stdout.write(tmpFile);
})();
