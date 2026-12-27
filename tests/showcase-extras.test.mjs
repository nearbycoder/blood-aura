// Blood Aura — Showcase Extras test suite.
// Covers: JS syntax, comparison matrix rows, FAQ items, battery estimator
// math across 72/90/120 Hz, RAM + thermal bounds, DOM mount safety and CSS
// validity against tokens.css.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  mountShowcaseExtras,
  calculateBatteryEstimate,
  buildShowcaseMarkup,
  escapeHtml,
  BATTERY_SPEC,
  REFRESH_RATES,
  VOICE_ACTIVITY_LEVELS,
  DIMMING_LABELS,
  DEFAULT_ESTIMATOR,
  COMPARISON_COLUMNS,
  COMPARISON_ROWS,
  FAQ_ITEMS,
} from '../site/js/showcase-extras.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'showcase-extras.js');
const CSS_PATH = join(ROOT, 'site', 'styles', 'showcase-extras.css');
const TOKENS_PATH = join(ROOT, 'site', 'styles', 'tokens.css');
const js = readFileSync(JS_PATH, 'utf8');
const css = readFileSync(CSS_PATH, 'utf8');
const tokens = readFileSync(TOKENS_PATH, 'utf8');

/* ── Syntax & exports ─────────────────────────────────────────────────────── */

test('showcase-extras.js passes node --check syntax validation', () => {
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || 'syntax check failed');
});

test('module exports mountShowcaseExtras and pure helpers', () => {
  assert.equal(typeof mountShowcaseExtras, 'function');
  assert.equal(typeof calculateBatteryEstimate, 'function');
  assert.equal(typeof buildShowcaseMarkup, 'function');
  assert.equal(typeof escapeHtml, 'function');
  assert.ok(Array.isArray(COMPARISON_ROWS));
  assert.ok(Array.isArray(FAQ_ITEMS));
});

test('mountShowcaseExtras returns null for invalid containers without touching the DOM', () => {
  assert.equal(mountShowcaseExtras(null), null);
  assert.equal(mountShowcaseExtras(undefined), null);
  assert.equal(mountShowcaseExtras({}), null);
});

test('escapeHtml neutralizes markup characters', () => {
  assert.equal(escapeHtml('<100KB gz & "x"'), '&lt;100KB gz &amp; &quot;x&quot;');
});

/* ── Comparison matrix ────────────────────────────────────────────────────── */

test('comparison matrix has 3 columns and exactly 10 axes', () => {
  assert.deepEqual(
    COMPARISON_COLUMNS.map((c) => c.id),
    ['bloodAura', 'stock', 'closed'],
  );
  assert.equal(COMPARISON_ROWS.length, 10);
});

test('comparison matrix covers all 10 required axes in order', () => {
  const expected = [
    'Unlimited Floating Apps',
    'Additive-Optics Black=Transparent UI',
    '5-Level Auto Electrochromic Dimming',
    '120Hz DP-In Gaming Cockpit',
    'Local 47ms NeuTTS Mini 1 Voice',
    '5-Second On-Device Voice Cloning',
    'OpenAI Subscription PKCE Login',
    'Native Blood XR Engine (<100KB gz)',
    'Zero Telemetry / Privacy LED Respect',
    '100% MIT Open Source',
  ];
  assert.deepEqual(COMPARISON_ROWS.map((row) => row.axis), expected);
});

test('Blood Aura leads every comparison axis and rows are well-formed', () => {
  for (const row of COMPARISON_ROWS) {
    for (const col of COMPARISON_COLUMNS) {
      const cell = row[col.id];
      assert.ok(cell, `${row.axis} missing column ${col.id}`);
      assert.ok(['yes', 'partial', 'no'].includes(cell.status), `${row.axis}/${col.id} bad status`);
      assert.ok(typeof cell.text === 'string' && cell.text.length > 12, `${row.axis}/${col.id} empty copy`);
    }
    assert.equal(row.bloodAura.status, 'yes', `${row.axis} should be a full Blood Aura win`);
    assert.ok(row.bloodAura.text.length >= 40, `${row.axis} Blood Aura copy too thin`);
  }
  const stockWins = COMPARISON_ROWS.filter((row) => row.stock.status === 'yes').length;
  const closedWins = COMPARISON_ROWS.filter((row) => row.closed.status === 'yes').length;
  assert.equal(stockWins, 0, 'stock launcher should not win any axis');
  assert.equal(closedWins, 0, 'closed smart-glass apps should not win any axis');
});

test('rendered markup contains the comparison table and key claims', () => {
  const markup = buildShowcaseMarkup();
  assert.match(markup, /<table class="sx-table">/);
  assert.match(markup, /Blood Aura/);
  assert.match(markup, /Stock Android XR Launcher/);
  assert.match(markup, /Closed Smart-Glass Apps/);
  assert.equal((markup.match(/<tr>/g) || []).length, COMPARISON_ROWS.length + 1, 'header + 10 data rows');
  assert.ok(markup.includes('&lt;100KB gz'));
  assert.ok(markup.includes('4,455 mAh'));
  assert.ok(markup.includes('34.84 Wh'));
  assert.match(markup, /<div class="sx-shell">/);
});

/* ── Battery & thermal estimator math ─────────────────────────────────────── */

test('battery spec matches the XREAL Aura Compute Puck 4,455 mAh / 34.84 Wh cell', () => {
  assert.equal(BATTERY_SPEC.mah, 4455);
  assert.equal(BATTERY_SPEC.wh, 34.84);
  assert.equal(BATTERY_SPEC.ramTiersGb.join(','), '12,16');
  assert.deepEqual(REFRESH_RATES, [72, 90, 120]);
  assert.equal(DIMMING_LABELS.length, 6);
});

test('default estimate returns realistic runtime, RAM and thermal values', () => {
  const est = calculateBatteryEstimate(DEFAULT_ESTIMATOR);
  assert.equal(est.input.activeApps, 6);
  assert.equal(est.input.refreshHz, 90);
  assert.equal(est.input.brightnessPct, 70);
  assert.equal(est.input.dimming, 2);
  assert.equal(est.input.voiceActivity, 'listening');
  assert.equal(est.batteryMah, 4455);
  assert.equal(est.batteryWh, 34.84);
  assert.ok(est.totalW > 5 && est.totalW < 15, `plausible total draw, got ${est.totalW}`);
  assert.ok(est.runtimeHours > 1.5 && est.runtimeHours < 6, `plausible runtime, got ${est.runtimeHours}`);
  assert.equal(est.runtimeMinutes, Math.round((BATTERY_SPEC.usableWh / est.totalW) * 60));
  assert.match(est.runtimeLabel, /^\d+h \d{2}m$/);
  assert.ok(est.ramGb > 2 && est.ramGb < 12);
  assert.equal(est.ramTierGb, 12);
  assert.ok(est.ramPct > 0 && est.ramPct < 100);
  assert.ok(est.thermal.headroomPct >= 0 && est.thermal.headroomPct <= 100);
  assert.ok(est.thermal.estTempC >= 30 && est.thermal.estTempC <= 60);
});

test('highest refresh rate consumes more power and shortens runtime (72 > 90 > 120 Hz)', () => {
  const base = { activeApps: 8, brightnessPct: 80, dimming: 3, voiceActivity: 'listening', ramTierGb: 12 };
  const at72 = calculateBatteryEstimate({ ...base, refreshHz: 72 });
  const at90 = calculateBatteryEstimate({ ...base, refreshHz: 90 });
  const at120 = calculateBatteryEstimate({ ...base, refreshHz: 120 });

  assert.equal(at72.input.refreshHz, 72);
  assert.equal(at90.input.refreshHz, 90);
  assert.equal(at120.input.refreshHz, 120);

  assert.ok(at72.totalW < at90.totalW, '72 Hz should draw less than 90 Hz');
  assert.ok(at90.totalW < at120.totalW, '90 Hz should draw less than 120 Hz');
  assert.ok(at72.breakdown.refreshW < at90.breakdown.refreshW);
  assert.ok(at90.breakdown.refreshW < at120.breakdown.refreshW);

  assert.ok(at72.runtimeMinutes > at90.runtimeMinutes, '72 Hz should last longer than 90 Hz');
  assert.ok(at90.runtimeMinutes > at120.runtimeMinutes, '90 Hz should last longer than 120 Hz');
  assert.ok(at72.runtimeHours > at90.runtimeHours && at90.runtimeHours > at120.runtimeHours);
  assert.ok(at72.thermal.headroomPct > at90.thermal.headroomPct);
  assert.ok(at90.thermal.headroomPct > at120.thermal.headroomPct);
});

test('every input monotonically increases power and shrinks runtime', () => {
  const baseline = calculateBatteryEstimate({
    activeApps: 4,
    refreshHz: 90,
    brightnessPct: 50,
    dimming: 1,
    voiceActivity: 'off',
    ramTierGb: 12,
  });

  const moreApps = calculateBatteryEstimate({ ...baseline.input, activeApps: 12 });
  assert.ok(moreApps.totalW > baseline.totalW);
  assert.ok(moreApps.runtimeMinutes < baseline.runtimeMinutes);
  assert.ok(moreApps.ramGb > baseline.ramGb);

  const brighter = calculateBatteryEstimate({ ...baseline.input, brightnessPct: 100 });
  assert.ok(brighter.totalW > baseline.totalW);
  assert.ok(brighter.runtimeMinutes < baseline.runtimeMinutes);

  const dimmer = calculateBatteryEstimate({ ...baseline.input, dimming: 5 });
  assert.ok(dimmer.totalW > baseline.totalW);

  const listening = calculateBatteryEstimate({ ...baseline.input, voiceActivity: 'listening' });
  const speaking = calculateBatteryEstimate({ ...baseline.input, voiceActivity: 'speaking' });
  assert.ok(listening.totalW > baseline.totalW);
  assert.ok(speaking.totalW > listening.totalW);
  assert.ok(speaking.runtimeMinutes < listening.runtimeMinutes);
  assert.ok(speaking.ramGb > listening.ramGb);
  assert.ok(listening.ramGb > baseline.ramGb);
});

test('extreme workloads stay clamped and RAM fits within 12/16 GB tiers', () => {
  const maxed = calculateBatteryEstimate({
    activeApps: 16,
    refreshHz: 120,
    brightnessPct: 100,
    dimming: 5,
    voiceActivity: 'speaking',
    ramTierGb: 12,
  });
  assert.equal(maxed.input.activeApps, 16);
  assert.equal(maxed.input.brightnessPct, 100);
  assert.equal(maxed.input.dimming, 5);
  assert.ok(maxed.ramGb < 12, `16 apps + speaking should fit 12 GB, got ${maxed.ramGb}`);
  assert.ok(maxed.ramPct <= 100);
  assert.ok(maxed.thermal.headroomPct >= 0 && maxed.thermal.headroomPct <= 100);
  assert.ok(maxed.runtimeMinutes > 60 && maxed.runtimeMinutes < 300);

  const min = calculateBatteryEstimate({
    activeApps: 1,
    refreshHz: 72,
    brightnessPct: 20,
    dimming: 0,
    voiceActivity: 'off',
    ramTierGb: 16,
  });
  assert.ok(min.runtimeHours > maxed.runtimeHours);
  assert.ok(min.thermal.headroomPct > maxed.thermal.headroomPct);
  assert.ok(min.thermal.tone === 'cool');
  assert.ok(min.ramPct < maxed.ramPct);

  const speaking16 = calculateBatteryEstimate({ ...maxed.input, ramTierGb: 16 });
  assert.equal(speaking16.ramTierGb, 16);
  assert.ok(speaking16.ramPct < maxed.ramPct, '16 GB tier should lower RAM percentage');

  // Out-of-range inputs clamp rather than produce NaN.
  const wild = calculateBatteryEstimate({
    activeApps: 99,
    refreshHz: 240,
    brightnessPct: 500,
    dimming: -4,
    voiceActivity: 'bogus',
    ramTierGb: 64,
  });
  assert.equal(wild.input.activeApps, 16);
  assert.equal(wild.input.refreshHz, 120);
  assert.equal(wild.input.brightnessPct, 100);
  assert.equal(wild.input.dimming, 0);
  assert.equal(wild.input.voiceActivity, 'listening');
  assert.equal(wild.input.ramTierGb, 12);
  assert.ok(Number.isFinite(wild.totalW));
  assert.ok(Number.isFinite(wild.runtimeHours));
});

test('thermal tone escalates from cool to critical across workloads', () => {
  const cool = calculateBatteryEstimate({
    activeApps: 1, refreshHz: 72, brightnessPct: 20, dimming: 0, voiceActivity: 'off', ramTierGb: 12,
  });
  const heavy = calculateBatteryEstimate({
    activeApps: 16, refreshHz: 120, brightnessPct: 100, dimming: 5, voiceActivity: 'speaking', ramTierGb: 16,
  });
  assert.equal(cool.thermal.tone, 'cool');
  assert.ok(['hot', 'critical'].includes(heavy.thermal.tone), `heavy load tone was ${heavy.thermal.tone}`);
  assert.ok(heavy.thermal.estTempC > cool.thermal.estTempC);
  assert.ok(heavy.thermal.loadPct > cool.thermal.loadPct);
  assert.equal(heavy.thermal.loadPct + heavy.thermal.headroomPct, 100);
  assert.equal(heavy.thermal.headroomLabel, `${heavy.thermal.headroomPct}% headroom`);

  // Sum of breakdown equals totalW within rounding.
  const sum = Object.values(heavy.breakdown).reduce((a, b) => a + b, 0);
  assert.ok(Math.abs(sum - heavy.totalW) < 0.03, `breakdown sum ${sum} vs total ${heavy.totalW}`);
});

/* ── FAQ accordion ────────────────────────────────────────────────────────── */

test('FAQ has exactly 8 high-signal items with unique questions and substantial answers', () => {
  assert.equal(FAQ_ITEMS.length, 8);
  const questions = FAQ_ITEMS.map((item) => item.question);
  assert.equal(new Set(questions).size, 8, 'questions should be unique');
  for (const item of FAQ_ITEMS) {
    assert.ok(typeof item.question === 'string' && item.question.length >= 25, `short question: ${item.question}`);
    assert.ok(typeof item.answer === 'string' && item.answer.length >= 140, `short answer: ${item.question}`);
  }
  const combined = FAQ_ITEMS.map((i) => `${i.question} ${i.answer}`).join(' ').toLowerCase();
  for (const keyword of ['xreal aura', 'pkce', 'neutts', 'license', 'sideload', 'blood xr', 'contribut', 'telemetry']) {
    assert.ok(combined.includes(keyword), `FAQ missing keyword: ${keyword}`);
  }
});

test('rendered FAQ uses accessible details/summary accordion', () => {
  const markup = buildShowcaseMarkup();
  assert.equal((markup.match(/<details class="sx-faq-item"/g) || []).length, 8);
  assert.equal((markup.match(/<summary class="sx-faq-q">/g) || []).length, 8);
  assert.match(markup, /id="sx-faq"/);
  assert.match(markup, /aria-labelledby="sx-faq-title"/);
});

test('rendered estimator exposes all required controls and outputs', () => {
  const markup = buildShowcaseMarkup();
  for (const id of [
    'sx-apps', 'sx-refresh-out', 'sx-brightness', 'sx-dimming', 'sx-voice-out',
    'sx-runtime', 'sx-ram', 'sx-thermal-label', 'sx-thermal-temp', 'sx-ram-meter', 'sx-thermal-meter',
  ]) {
    assert.ok(markup.includes(`id="${id}"`), `missing #${id}`);
  }
  assert.match(markup, /id="sx-apps"[^>]*min="1"[^>]*max="16"/);
  assert.match(markup, /id="sx-brightness"[^>]*min="20"[^>]*max="100"/);
  assert.match(markup, /id="sx-dimming"[^>]*min="0"[^>]*max="5"/);
  assert.match(markup, /data-refresh="72"/);
  assert.match(markup, /data-refresh="90"/);
  assert.match(markup, /data-refresh="120"/);
  assert.ok(VOICE_ACTIVITY_LEVELS.every((level) => markup.includes(`data-voice="${level.id}"`)));
});

/* ── CSS validity ─────────────────────────────────────────────────────────── */

test('showcase-extras.css exists, is non-empty and has balanced braces', () => {
  assert.ok(existsSync(CSS_PATH));
  assert.ok(css.length > 2000);
  let depth = 0;
  for (const ch of css) {
    if (ch === '{') depth += 1;
    else if (ch === '}') depth -= 1;
    assert.ok(depth >= 0, 'unexpected closing brace in CSS');
  }
  assert.equal(depth, 0, 'unclosed brace in CSS');
});

test('CSS references only design tokens defined in tokens.css', () => {
  const defined = new Set([...tokens.matchAll(/(--[a-z0-9-]+)\s*:/gi)].map((m) => m[1]));
  const used = [...css.matchAll(/var\(\s*(--[a-z0-9-]+)(\s*,)?/gi)];
  assert.ok(used.length > 20, 'CSS should consume design tokens');
  for (const match of used) {
    const name = match[1];
    const hasFallback = Boolean(match[2]);
    if (!hasFallback) {
      assert.ok(defined.has(name), `CSS uses undefined token ${name}`);
    }
  }
  assert.ok(!css.includes('undefined'), 'CSS contains literal undefined');
});

test('CSS provides core component styles and responsive breakpoints', () => {
  for (const selector of [
    '.sx-shell', '.sx-block', '.sx-table', '.sx-est-layout', '.sx-range',
    '.sx-seg-btn', '.sx-results', '.sx-meter', '.sx-faq-item', '.sx-faq-q', '.sx-faq-a',
  ]) {
    assert.ok(css.includes(selector), `CSS missing selector ${selector}`);
  }
  assert.match(css, /@media\s*\(max-width:\s*980px\)/);
  assert.match(css, /@media\s*\(max-width:\s*680px\)/);
  assert.match(css, /prefers-reduced-motion/);
  assert.match(css, /overflow-x:\s*auto/);
});

test('JS and CSS do not contain merge-conflict or placeholder markers', () => {
  for (const source of [js, css]) {
    assert.ok(!/^(<{7}|={7}|>{7})/m.test(source), 'conflict marker found');
    assert.ok(!/\bTODO\b|\bFIXME\b/.test(source), 'placeholder marker found');
  }
});
