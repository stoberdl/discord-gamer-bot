#!/usr/bin/env node
/*
 * Unit tests for the puppeteer launch configuration in render-card.js.
 *
 * Run: node --test scripts/test-render-card.js
 */

const test = require('node:test');
const assert = require('node:assert');

const { buildLaunchOpts, resolveExecPath, renderOnce } = require('./render-card.js');

test('[text kept private]', () => {
  const opts = buildLaunchOpts();
  assert.strictEqual(opts.protocolTimeout, 120000);
});

test('headless + hardening args are preserved alongside the timeout fix', () => {
  const opts = buildLaunchOpts();
  assert.strictEqual(opts.headless, true);
  assert.ok(opts.args.includes('--no-sandbox'), '--no-sandbox missing');
  assert.ok(opts.args.includes('--disable-setuid-sandbox'), '--disable-setuid-sandbox missing');
  assert.ok(opts.args.includes('--disable-dev-shm-usage'), '--disable-dev-shm-usage missing');
  assert.ok(opts.args.includes('--single-process'), '--single-process missing');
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
