#!/usr/bin/env node
/**
 * Letterboxd profile scraper (Playwright).
 *
 * Two modes:
 *
 *   --mode activity   (default)  letterboxd.com/<user>/activity/
 *       The real event log. Every "rated" event carries a unique, monotonically
 *       increasing data-activity-id and an exact timestamp, and a RE-rating of an old
 *       film produces a brand new event -- so this is the only source that catches
 *       rating changes. Covers roughly the last month; one page load.
 *
 *   --mode films                 letterboxd.com/<user>/films/by/date/
 *       Complete watched list in "when added" order, newest first, paginated.
 *       Used for the one-off backfill and as the year/link lookup for activity rows.
 *
 * Do NOT go back to the bare letterboxd.com/<user>/films/ page: it is sorted by
 * RELEASE DATE, so walking it top-down and stopping at the last-seen film silently
 * drops every newly rated film that happens to be an older release. That bug is what
 * this script replaces.
 *
 * Cloudflare notes (both cost real debugging time):
 *   - Plain HTTP (curl/OkHttp) gets 200 on the bare /films/ URL but 403 on every
 *     sorted view and every /page/N/ URL. A browser is mandatory.
 *   - Playwright's DEFAULT headless build (headless_shell) is stopped by the
 *     "Just a moment..." interstitial and never clears it. channel:'chromium' -- the
 *     full browser build -- passes in ~2s. Keep that channel.
 *   - waitUntil:'networkidle' never settles here (analytics beacons). Use
 *     domcontentloaded.
 *
 * --since is what keeps the polling cost at ONE page load. Events at or below that
 * activity id are dropped before the year lookup runs, so a poll that finds nothing
 * new -- which is nearly all of them -- never loads a second page.
 *
 *   films:    {"user","mode":"films","scrapedAt","pages","truncated","films":[...]}
 *     films are NEWEST-ADDED FIRST.
 *
 *   --mode details --slugs a,b   poster/runtime/genres for just those films:
 *                {"user","mode":"details","scrapedAt","films":[{"slug",...}]}
 *
 * Since 2026-10 the activity feed's rows load from /ajax/activity-pagination/, which
 * sits behind a Cloudflare Turnstile dialog headless Chromium cannot pass. The page
 * itself returns 200 with an empty table, so activity mode yields zero events and
 * the tracker falls back to diffing page one of --mode films against what it posted.
 */

const { chromium } = require('playwright');
const fs = require('fs');
const path = require('path');

// Film metadata never changes, so it is cached by slug and a re-rate refetches nothing.
const CACHE_FILE = path.join(__dirname, '..', 'logs', 'letterboxd_films.json');

const UA =
  'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) ' +
  'Chrome/127.0.0.0 Safari/537.36';

const GRIDITEM = /<li class="griditem[^"]*">([\s\S]*?)<\/li>/g;
const SLUG = /data-item-slug="([^"]+)"/;
const NAME = /data-item-name="([^"]+)"/;
const LINK = /data-item-link="([^"]+)"/;
const RATED = /rated-(\d+)/;

const ACTIVITY_ROW = /<section data-activity-id="(\d+)"[\s\S]*?<\/section>/g;
const ACTIVITY_ID = /data-activity-id="(\d+)"/;
const ACTIVITY_FILM = /<a href="\/film\/([^/"]+)\/"[^>]*class="target"[^>]*>([\s\S]*?)<\/a>/;
const ACTIVITY_TIME = /datetime="([^"]+)"/;

function arg(name, fallback) {
  const i = process.argv.indexOf(name);
  return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : fallback;
}
const flag = (name) => process.argv.includes(name);

function decode(s) {
  return s
    .replace(/&#0?39;/g, "'")
    .replace(/&quot;/g, '"')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&nbsp;/g, ' ')
    .replace(/&amp;/g, '&');
}

/** Splits Letterboxd's "Title (Year)" display name. Year is null when absent. */
function splitName(raw) {
  const paren = raw.lastIndexOf('(');
  if (paren > 0 && raw.endsWith(')')) {
    const year = raw.slice(paren + 1, -1);
    if (/^\d{4}$/.test(year)) {
      return { title: raw.slice(0, paren).trim(), year };
    }
  }
  return { title: raw, year: null };
}

/** Pulls films out of one page of poster-grid HTML, in document order. */
function parseFilmGrid(html, includeUnrated) {
  const out = [];
  let m;
  GRIDITEM.lastIndex = 0;
  while ((m = GRIDITEM.exec(html)) !== null) {
    const block = m[1];
    const slug = SLUG.exec(block);
    const name = NAME.exec(block);
    if (!slug || !name) continue;

    const rated = RATED.exec(block);
    if (!rated && !includeUnrated) continue;

    const { title, year } = splitName(decode(name[1]));
    const link = LINK.exec(block);
    out.push({
      slug: slug[1],
      title,
      year,
      rating: rated ? Number(rated[1]) / 2 : null,
      link: link ? 'https://letterboxd.com' + link[1] : `https://letterboxd.com/film/${slug[1]}/`,
    });
  }
  return out;
}

/**
 * Pulls "<user> rated <film> ***" events out of the activity feed.
 * Non-rating rows (watchlist adds, likes, follows) are skipped. Newest first.
 */
function parseActivity(html) {
  const out = [];
  let m;
  ACTIVITY_ROW.lastIndex = 0;
  while ((m = ACTIVITY_ROW.exec(html)) !== null) {
    const row = m[0];
    const film = ACTIVITY_FILM.exec(row);
    const rated = RATED.exec(row);
    // Both must be present: a watchlist add links a film but carries no rating.
    if (!film || !rated) continue;

    out.push({
      activityId: ACTIVITY_ID.exec(row)[1],
      at: (ACTIVITY_TIME.exec(row) || [null, null])[1],
      slug: film[1],
      title: decode(film[2].replace(/<[^>]+>/g, '').trim()),
      year: null,
      rating: Number(rated[1]) / 2,
      link: `https://letterboxd.com/film/${film[1]}/`,
    });
  }
  return out;
}

/** "PT1H46M" -> 106. Handles hours-only and minutes-only forms. */
function parseIsoDuration(iso) {
  const m = /^PT(?:(\d+)H)?(?:(\d+)M)?/.exec(iso || '');
  if (!m || (!m[1] && !m[2])) return null;
  return Number(m[1] || 0) * 60 + Number(m[2] || 0);
}

/** 106 -> "1h 46m", 94 -> "1h 34m", 48 -> "48m". */
function humanRuntime(minutes) {
  if (!minutes) return null;
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return h ? `${h}h ${m}m` : `${m}m`;
}

/**
 * Reads a film page's JSON-LD block: poster, runtime and genres in one parse.
 * That block is machine-readable metadata rather than page markup, so it survives
 * redesigns far better than scraping the rendered page would.
 */
async function fetchFilmDetails(page, slug) {
  await load(page, `https://letterboxd.com/film/${slug}/`);
  await page
    .waitForSelector('script[type="application/ld+json"]', { timeout: 20000 })
    .catch(() => {});
  const raw = await page
    .$eval('script[type="application/ld+json"]', (s) => s.textContent)
    .catch(() => null);
  if (!raw) throw new Error('no JSON-LD block');

  // Letterboxd wraps the payload in a CDATA comment. Strip only those two markers -
  // a blanket comment-strip would eat any "/*" inside the film's description.
  const json = raw
    .replace(/^\s*\/\*\s*<!\[CDATA\[\s*\*\//, '')
    .replace(/\/\*\s*\]\]>\s*\*\/\s*$/, '')
    .trim();
  const d = JSON.parse(json);

  return {
    poster: d.image || null,
    runtimeMinutes: parseIsoDuration(d.duration),
    runtime: humanRuntime(parseIsoDuration(d.duration)),
    genres: Array.isArray(d.genre) ? d.genre : [],
  };
}

function readCache() {
  try {
    return JSON.parse(fs.readFileSync(CACHE_FILE, 'utf8'));
  } catch (e) {
    return {};
  }
}

function writeCache(cache) {
  try {
    fs.mkdirSync(path.dirname(CACHE_FILE), { recursive: true });
    fs.writeFileSync(CACHE_FILE, JSON.stringify(cache));
  } catch (e) {
    process.stderr.write(`film cache write failed: ${e.message}\n`);
  }
}

/**
 * Attaches poster/runtime/genres to each event, one film page per uncached slug.
 * A film that fails to load is left bare rather than dropped: the tracker still
 * posts the rating, just without the card.
 */
async function attachDetails(page, events) {
  const cache = readCache();
  let fetched = 0;
  for (const e of events) {
    if (cache[e.slug]) {
      Object.assign(e, cache[e.slug]);
      continue;
    }
    try {
      const details = await fetchFilmDetails(page, e.slug);
      cache[e.slug] = details;
      Object.assign(e, details);
      fetched += 1;
      await page.waitForTimeout(1000);
    } catch (err) {
      process.stderr.write(`details failed for ${e.slug}: ${err.message}\n`);
    }
  }
  if (fetched > 0) writeCache(cache);
}

async function openBrowser() {
  const launchArgs = ['--no-sandbox', '--disable-blink-features=AutomationControlled'];
  try {
    return await chromium.launch({ channel: 'chromium', args: launchArgs });
  } catch (e) {
    process.stderr.write(`chromium channel unavailable (${e.message}), falling back\n`);
    return chromium.launch({ args: launchArgs });
  }
}

async function newPage(browser) {
  const ctx = await browser.newContext({
    userAgent: UA,
    viewport: { width: 1440, height: 900 },
    locale: 'en-US',
  });
  const page = await ctx.newPage();
  // Posters are lazy images we never read; blocking them roughly halves page weight.
  await page.route('**/*', (route) =>
    ['image', 'font', 'media'].includes(route.request().resourceType())
      ? route.abort()
      : route.continue());
  return page;
}

/** True while Cloudflare's "Just a moment..." interstitial is on screen. */
async function isChallenge(page) {
  return page
    .evaluate(() => /just a moment|attention required/i.test(document.title)
      || Boolean(document.querySelector('#challenge-form, #cf-challenge-running, .cf-turnstile')))
    .catch(() => false);
}

/**
 * Loads a page, riding out Cloudflare along the way.
 *
 * Cloudflare's managed challenge answers the FIRST request with HTTP 403 and a
 * "Just a moment..." page, then its script solves itself and navigates to the
 * real page a few seconds later. The old load() threw on that first 403 - so
 * every burst of challenges (Aug 25, Sep 6-9: ~20 polls) failed outright even
 * though the browser would have passed if we had waited. The same interstitial
 * can also arrive as a 200, which is how two refreshes parsed zero films and
 * wrote "0 logged / 0 rated" over the ratings file R answers from.
 *
 * So: never judge by status alone. Wait out a challenge, and only if the page is
 * still blocked after that retry once with a fresh navigation after a pause.
 */
const CHALLENGE_WAIT_MS = 30000;
const LOAD_ATTEMPTS = 3;

async function load(page, url) {
  let lastError;
  for (let attempt = 1; attempt <= LOAD_ATTEMPTS; attempt++) {
    try {
      const resp = await page.goto(url, { waitUntil: 'domcontentloaded', timeout: 45000 });
      const status = resp ? resp.status() : 0;
      if (status === 200 && !(await isChallenge(page))) {
        return page.content();
      }
      if (status === 404) {
        throw Object.assign(new Error(`HTTP 404 on ${url}`), { fatal: true });
      }
      // 403/503 or a challenge page: give the in-page solver time to clear it.
      const cleared = await page
        .waitForFunction(
          () => !/just a moment|attention required/i.test(document.title)
            && !document.querySelector('#challenge-form, #cf-challenge-running, .cf-turnstile')
            && document.querySelector('body.profile, body.film, section[data-activity-id], li.griditem, .js-pagination-end, script[type="application/ld+json"]'),
          null, { timeout: CHALLENGE_WAIT_MS, polling: 500 })
        .then(() => true)
        .catch(() => false);
      if (cleared) {
        process.stderr.write(`cloudflare challenge cleared on ${url} (was HTTP ${status})\n`);
        await page.waitForLoadState('domcontentloaded').catch(() => {});
        return page.content();
      }
      lastError = new Error(`HTTP ${status} on ${url} (challenge did not clear)`);
    } catch (e) {
      if (e.fatal) throw e;
      lastError = e; // goto timeout, net error
    }
    if (attempt < LOAD_ATTEMPTS) {
      process.stderr.write(`load attempt ${attempt} failed: ${lastError.message}; retrying\n`);
      await page.waitForTimeout(5000 * attempt);
    }
  }
  throw lastError;
}

/** Walks /films/by/date/ from newest-added, following the "Older" link in-session. */
async function scrapeFilms(page, user, maxPages, includeUnrated) {
  const films = [];
  const seen = new Set();
  let pages = 0;
  let truncated = false;
  let url = `https://letterboxd.com/${user}/films/by/date/`;

  while (url && pages < maxPages) {
    await load(page, url);
    await page.waitForSelector('li.griditem', { timeout: 20000 }).catch(() => {});
    pages += 1;

    const pageFilms = parseFilmGrid(await page.content(), includeUnrated);
    for (const f of pageFilms) {
      if (!seen.has(f.slug)) {
        seen.add(f.slug);
        films.push(f);
      }
    }
    // A page with zero films is a block page or a layout change, never a real result
    // for this account. Fail loudly - a silent empty list is what wiped the ratings file.
    if (pageFilms.length === 0) {
      throw new Error(`no films parsed on ${url} (blocked or layout changed)`);
    }

    // A cold goto straight to /page/N/ gets Cloudflared; follow the rendered link.
    const next = await page
      .$eval('.paginate-nextprev a.next', (a) => a.getAttribute('href'))
      .catch(() => null);
    if (next && pages < maxPages) {
      url = 'https://letterboxd.com' + next;
      await page.waitForTimeout(2500); // be polite; rapid paging is what trips the challenge
    } else {
      truncated = Boolean(next);
      url = null;
    }
  }
  return { films, pages, truncated };
}

(async () => {
  const user = arg('--user', 'member4');
  const mode = arg('--mode', 'activity');
  const maxPages = flag('--all') ? Infinity : Number(arg('--pages', '1'));
  const includeUnrated = flag('--include-unrated');

  const browser = await openBrowser();
  try {
    const page = await newPage(browser);

    // Poster/runtime/genres for named films. The tracker's films-page fallback finds
    // new ratings without them, then asks for just those slugs here.
    if (mode === 'details') {
      const films = arg('--slugs', '').split(',').filter(Boolean).map((slug) => ({ slug }));
      await attachDetails(page, films);
      process.stdout.write(JSON.stringify({
        user, mode, scrapedAt: new Date().toISOString(), films,
      }) + '\n');
      return;
    }

    if (mode === 'films') {
      const { films, pages, truncated } = await scrapeFilms(
        page, user, flag('--all') ? Infinity : Math.max(maxPages, 1), includeUnrated);
      process.stdout.write(JSON.stringify({
        user, mode, scrapedAt: new Date().toISOString(), pages, truncated, films,
      }) + '\n');
      return;
    }

    await load(page, `https://letterboxd.com/${user}/activity/`);
    // The activity table is injected client-side ~1.5s after domcontentloaded, so the
    // HTML at load time has zero rows. Wait for a row (or for the feed's end marker,
    // which is what an account with no recent activity renders).
    await page
      .waitForSelector('section[data-activity-id], .js-pagination-end', { timeout: 20000 })
      .catch(() => {});
    let events = parseActivity(await page.content());

    const since = arg('--since', null);
    if (since) {
      const mark = BigInt(since);
      events = events.filter((e) => BigInt(e.activityId) > mark);
    }

    // Activity rows carry no release year. Enrich from the first page of the
    // when-added list, which is exactly where recently rated films live.
    if (events.length > 0) {
      try {
        const { films } = await scrapeFilms(page, user, 1, true);
        const byslug = new Map(films.map((f) => [f.slug, f]));
        for (const e of events) {
          const f = byslug.get(e.slug);
          if (f) {
            e.year = f.year;
            if (f.link) e.link = f.link;
          }
        }
      } catch (e) {
        process.stderr.write(`year enrichment skipped: ${e.message}\n`);
      }
    }

    if (flag('--with-details') && events.length > 0) {
      await attachDetails(page, events);
    }

    events.reverse(); // oldest first, ready to post in order
    process.stdout.write(JSON.stringify({
      user, mode, scrapedAt: new Date().toISOString(), events,
    }) + '\n');
  } finally {
    await browser.close();
  }
})().catch((e) => {
  process.stderr.write(`scrape-letterboxd failed: ${e.message}\n`);
  process.exit(1);
});
