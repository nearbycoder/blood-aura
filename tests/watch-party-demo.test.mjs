// Blood Aura — Interactive Watch Party Sync & Sports Quad-Box Simulator tests.
// Covers module syntax/self-containment, SPORTS_FEEDS integrity, sync-nudge math,
// deterministic 4-viewer drift simulation, reaction bursts, multiview audio solo,
// rendered markup, injected CSS validity and mount lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  RATE_MIN,
  RATE_MAX,
  RATE_STEP,
  RATE_PILLS,
  RATE_MAX_OFFSET,
  SYNC_DEADBAND_MS,
  SYNC_FULL_DRIFT_MS,
  RESYNC_SNAP_MS,
  REACTION_TTL_MS,
  MAX_ACTIVE_REACTIONS,
  REACTION_EMOJIS,
  MULTIVIEW_MUTE_DB,
  DEVICE_NAME,
  VIEWER_DEFS,
  SPORTS_FEEDS,
  WATCH_PARTY_STYLE_ID,
  WATCH_PARTY_CSS,
  normalizePlaybackRate,
  formatRate,
  formatDriftMs,
  computeSyncNudge,
  multiviewAudioGains,
  createWatchPartySim,
  buildWatchPartyMarkup,
  ensureWatchPartyStyles,
  mountWatchPartyDemo,
} from '../site/js/watch-party-demo.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/watch-party-demo.js');
const jsSource = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, epsilon = 1e-6) => {
  assert.ok(Math.abs(actual - expected) <= epsilon, `expected ${actual} to be within ${epsilon} of ${expected}`);
};

function freshSim(overrides = {}) {
  return createWatchPartySim({ jitterMs: 0, ...overrides });
}

function createMockDocument() {
  const headChildren = [];
  const doc = {
    head: {
      appendChild(el) {
        headChildren.push(el);
        el.parentNode = doc.head;
        return el;
      },
    },
    createElement(tag) {
      return {
        tagName: String(tag).toUpperCase(),
        id: '',
        textContent: '',
        className: '',
        innerHTML: '',
        style: { setProperty() {} },
        setAttribute() {},
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
  };
  doc._headChildren = headChildren;
  return doc;
}

function createMockContainer(doc) {
  const listeners = new Map();
  return {
    innerHTML: '',
    ownerDocument: doc || null,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    querySelector() {
      return null;
    },
    querySelectorAll() {
      return [];
    },
    _listeners: listeners,
  };
}

// ---------------------------------------------------------------------------
// 1. File presence, syntax & pure-module hygiene
// ---------------------------------------------------------------------------

test('module exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/watch-party-demo.js exists');
  assert.ok(statSync(JS_PATH).size > 30000, 'module is substantial');
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
  assert.doesNotMatch(jsSource, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(jsSource, /^document\.|^window\./m);
  assert.equal(typeof createWatchPartySim, 'function');
  assert.equal(typeof computeSyncNudge, 'function');
  assert.equal(typeof mountWatchPartyDemo, 'function');
  assert.match(jsSource, /export function createWatchPartySim\s*\(/);
  assert.match(jsSource, /export function computeSyncNudge\s*\(/);
  assert.match(jsSource, /export function mountWatchPartyDemo\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.match(jsSource, /export const SPORTS_FEEDS\s*=\s*Object\.freeze/);
});

test('module imports cleanly in Node without touching the DOM', () => {
  assert.equal(typeof globalThis.document, 'undefined');
  assert.equal(globalThis.document, undefined);
  assert.doesNotMatch(jsSource, /^document\.|^window\./m, 'no top-level DOM access');
  assert.equal(ensureWatchPartyStyles(undefined), null);
});

// ---------------------------------------------------------------------------
// 2. Constants & SPORTS_FEEDS catalog
// ---------------------------------------------------------------------------

test('rate constants expose the 0.97×–1.03× nudge range on a 0.01 grid', () => {
  assert.equal(RATE_MIN, 0.97);
  assert.equal(RATE_MAX, 1.03);
  assert.equal(RATE_STEP, 0.01);
  assert.equal(RATE_MAX_OFFSET, 0.03);
  assert.deepEqual([...RATE_PILLS], [0.97, 0.98, 0.99, 1.0, 1.01, 1.02, 1.03]);
  assert.ok(Object.isFrozen(RATE_PILLS));
  assert.equal(SYNC_DEADBAND_MS, 15);
  assert.equal(SYNC_FULL_DRIFT_MS, 600);
  assert.equal(RESYNC_SNAP_MS, 1500);
  assert.equal(REACTION_TTL_MS, 2200);
  assert.equal(MAX_ACTIVE_REACTIONS, 24);
  assert.equal(MULTIVIEW_MUTE_DB, -60);
  assert.ok(REACTION_EMOJIS.length >= 6);
  assert.ok(Object.isFrozen(REACTION_EMOJIS));
});

test('VIEWER_DEFS describes four distinct XREAL Aura viewers', () => {
  assert.equal(VIEWER_DEFS.length, 4);
  assert.ok(Object.isFrozen(VIEWER_DEFS));
  const ids = new Set(VIEWER_DEFS.map((v) => v.id));
  const colors = new Set(VIEWER_DEFS.map((v) => v.color));
  assert.equal(ids.size, 4);
  assert.equal(colors.size, 4);
  for (const def of VIEWER_DEFS) {
    assert.ok(def.id && def.name && def.seat);
    assert.match(def.color, /^#[0-9a-f]{6}$/i);
    assert.ok(Number.isFinite(def.initialDriftMs));
    assert.ok(Number.isFinite(def.latencyMs) && def.latencyMs >= 0);
    assert.ok(Object.isFrozen(def));
  }
  assert.equal(DEVICE_NAME, 'XREAL Aura');
});

test('SPORTS_FEEDS contains four complete, frozen multiview feeds', () => {
  assert.equal(SPORTS_FEEDS.length, 4);
  assert.ok(Object.isFrozen(SPORTS_FEEDS));
  const ids = new Set();
  const slots = [];
  for (const feed of SPORTS_FEEDS) {
    assert.ok(Object.isFrozen(feed));
    assert.match(feed.id, /^[a-z]+$/);
    ids.add(feed.id);
    slots.push(feed.slot);
    for (const key of ['channel', 'league', 'event', 'matchup', 'score', 'clock', 'icon', 'commentary']) {
      assert.equal(typeof feed[key], 'string', `${feed.id}.${key} is a string`);
      assert.ok(feed[key].trim().length > 0, `${feed.id}.${key} is non-empty`);
    }
    assert.match(feed.channel, /^Aura Sports [1-4]$/);
    assert.match(feed.accent, /^#[0-9a-f]{6}$/i);
    assert.ok(Number.isFinite(feed.crowdDb) && feed.crowdDb < 0);
  }
  assert.equal(ids.size, 4);
  assert.deepEqual(slots, [1, 2, 3, 4]);
  assert.deepEqual([...ids], ['football', 'basketball', 'motorsport', 'tennis']);
});

// ---------------------------------------------------------------------------
// 3. computeSyncNudge — pure drift → playback-rate math
// ---------------------------------------------------------------------------

test('computeSyncNudge holds 1.00× inside the ±15 ms deadband', () => {
  for (const drift of [0, 1, -1, 14.9, -14.9, 15, -15]) {
    const nudge = computeSyncNudge(drift);
    assert.equal(nudge.rate, 1, `drift ${drift} holds 1.00×`);
    assert.equal(nudge.playbackRate, 1);
    assert.equal(nudge.offset, 0);
    assert.equal(nudge.magnitude, 0);
    assert.equal(nudge.steps, 0);
    assert.equal(nudge.direction, 'synced');
    assert.equal(nudge.status, 'synced');
    assert.equal(nudge.action, 'hold');
    assert.equal(nudge.clamped, false);
    assert.equal(nudge.correctionMsPerSec, 0);
    assert.equal(nudge.label, '1.00×');
    assert.equal(nudge.deadbandMs, SYNC_DEADBAND_MS);
  }
});

test('viewer ahead of host slows down (rate < 1.00×) proportional to drift', () => {
  const mild = computeSyncNudge(84);
  assert.equal(mild.direction, 'ahead');
  assert.equal(mild.action, 'slow');
  assert.equal(mild.rate, 0.99);
  assert.equal(mild.offset, -0.01);
  assert.equal(mild.magnitude, 0.01);
  assert.equal(mild.steps, 1);
  assert.equal(mild.correctionMsPerSec, -10);
  assert.equal(mild.label, '0.99×');
  assert.equal(mild.clamped, false);

  const mid = computeSyncNudge(212);
  assert.equal(mid.rate, 0.98);
  assert.equal(mid.offset, -0.02);
  assert.equal(mid.correctionMsPerSec, -20);

  const heavy = computeSyncNudge(600);
  assert.equal(heavy.rate, 0.97);
  assert.equal(heavy.offset, -0.03);
  assert.equal(heavy.correctionMsPerSec, -30);
  assert.equal(heavy.clamped, true);
});

test('viewer behind host speeds up (rate > 1.00×) and mirrors ahead drift', () => {
  for (const drift of [16, 40, 84, 130, 212, 380, 600, 900]) {
    const ahead = computeSyncNudge(drift);
    const behind = computeSyncNudge(-drift);
    assert.equal(behind.direction, 'behind');
    assert.equal(behind.action, 'speed');
    approx(behind.rate + ahead.rate, 2, 1e-9);
    approx(behind.offset, -ahead.offset, 1e-9);
    assert.equal(behind.steps, ahead.steps);
    assert.equal(behind.clamped, ahead.clamped);
  }
  const nudge = computeSyncNudge(-212);
  assert.equal(nudge.rate, 1.02);
  assert.equal(nudge.offset, 0.02);
  assert.equal(nudge.correctionMsPerSec, 20);
  assert.equal(nudge.label, '1.02×');
});

test('computeSyncNudge clamps extreme drift to 0.97× / 1.03× and flags clamping', () => {
  const ahead = computeSyncNudge(50000);
  assert.equal(ahead.rate, RATE_MIN);
  assert.equal(ahead.offset, -0.03);
  assert.equal(ahead.clamped, true);
  assert.equal(ahead.direction, 'ahead');

  const behind = computeSyncNudge(-50000);
  assert.equal(behind.rate, RATE_MAX);
  assert.equal(behind.offset, 0.03);
  assert.equal(behind.clamped, true);
  assert.equal(behind.direction, 'behind');
});

test('every nudge rate stays inside 0.97×–1.03×, on the 0.01 grid and monotonic in |drift|', () => {
  let prevAheadMag = 0;
  let prevBehindMag = 0;
  const samples = [];
  for (let drift = 0; drift <= 2000; drift += 7) samples.push(drift);
  for (const drift of samples) {
    const ahead = computeSyncNudge(drift);
    const behind = computeSyncNudge(-drift);
    for (const n of [ahead, behind]) {
      assert.ok(n.rate >= RATE_MIN && n.rate <= RATE_MAX, `rate ${n.rate} in range`);
      approx(n.rate * 100, Math.round(n.rate * 100), 1e-9);
      assert.ok(n.offset >= -0.0300001 && n.offset <= 0.0300001);
    }
    assert.ok(ahead.magnitude >= prevAheadMag, 'ahead magnitude never decreases');
    assert.ok(behind.magnitude >= prevBehindMag, 'behind magnitude never decreases');
    prevAheadMag = ahead.magnitude;
    prevBehindMag = behind.magnitude;
  }
  assert.equal(computeSyncNudge(2000).rate, 0.97);
  assert.equal(computeSyncNudge(-2000).rate, 1.03);
});

test('computeSyncNudge handles invalid input and custom thresholds', () => {
  for (const bad of [undefined, null, NaN, Infinity, -Infinity, 'not-a-number', {}]) {
    const nudge = computeSyncNudge(bad);
    assert.equal(nudge.driftMs, 0);
    assert.equal(nudge.rate, 1);
    assert.equal(nudge.direction, 'synced');
  }
  assert.equal(computeSyncNudge('212').rate, 0.98);
  assert.equal(computeSyncNudge(-212.4).driftMs, -212.4);

  const custom = computeSyncNudge(100, { deadbandMs: 0, fullDriftMs: 100 });
  assert.equal(custom.rate, 0.97);
  assert.equal(custom.clamped, true);
  assert.equal(custom.deadbandMs, 0);
  const wide = computeSyncNudge(100, { deadbandMs: 150, fullDriftMs: 100 });
  assert.equal(wide.rate, 1);
  assert.equal(wide.direction, 'synced');
  // fullDriftMs is floored to at least one step (0.01) so maths stays finite.
  const tiny = computeSyncNudge(50, { deadbandMs: 0, fullDriftMs: 0 });
  assert.ok(tiny.rate >= RATE_MIN && tiny.rate <= RATE_MAX);
});

test('computeSyncNudge returns a fresh object per call', () => {
  const a = computeSyncNudge(84);
  const b = computeSyncNudge(84);
  assert.notEqual(a, b);
  assert.deepEqual(a, b);
  a.rate = 1.5;
  assert.equal(computeSyncNudge(84).rate, 0.99);
});

// ---------------------------------------------------------------------------
// 4. Formatting & rate normalization helpers
// ---------------------------------------------------------------------------

test('normalizePlaybackRate clamps, snaps to 0.01 and tolerates bad input', () => {
  assert.equal(normalizePlaybackRate(1), 1);
  assert.equal(normalizePlaybackRate(0.5), 0.97);
  assert.equal(normalizePlaybackRate(2), 1.03);
  assert.equal(normalizePlaybackRate(0.994), 0.99);
  assert.equal(normalizePlaybackRate(1.006), 1.01);
  assert.equal(normalizePlaybackRate(0.969), 0.97);
  assert.equal(normalizePlaybackRate('1.02'), 1.02);
  assert.equal(normalizePlaybackRate(NaN), 1);
  assert.equal(normalizePlaybackRate(undefined, 0.985), 0.99);
  assert.equal(normalizePlaybackRate('junk', 1.015), 1.02);
  assert.equal(normalizePlaybackRate(0.5, 1.02), 0.97);
});

test('formatRate and formatDriftMs render readable UI labels', () => {
  assert.equal(formatRate(0.97), '0.97×');
  assert.equal(formatRate(1), '1.00×');
  assert.equal(formatRate(1.03), '1.03×');
  assert.equal(formatRate('0.985'), '0.99×');
  assert.equal(formatRate(9), '1.03×');
  assert.equal(formatDriftMs(0), '0 ms');
  assert.equal(formatDriftMs(-0), '0 ms');
  assert.equal(formatDriftMs(84), '+84 ms');
  assert.equal(formatDriftMs(84.26), '+84.3 ms');
  assert.equal(formatDriftMs(-212), '-212 ms');
  assert.equal(formatDriftMs('bad'), '0 ms');
});

// ---------------------------------------------------------------------------
// 5. multiviewAudioGains — 4-Box Sports audio solo
// ---------------------------------------------------------------------------

test('multiviewAudioGains solos exactly one feed at 0 dB and mutes the other three', () => {
  for (const feed of SPORTS_FEEDS) {
    const gains = multiviewAudioGains(feed.id);
    assert.equal(gains.length, 4);
    const solo = gains.filter((g) => g.solo);
    assert.equal(solo.length, 1);
    assert.equal(solo[0].feedId, feed.id);
    assert.equal(solo[0].gainDb, 0);
    assert.equal(solo[0].gain, 1);
    assert.equal(solo[0].muted, false);
    for (const other of gains.filter((g) => !g.solo)) {
      assert.equal(other.muted, true);
      assert.equal(other.gain, 0);
      assert.equal(other.gainDb, MULTIVIEW_MUTE_DB);
    }
  }
});

test('multiviewAudioGains falls back to the first feed for unknown ids', () => {
  for (const bad of [undefined, null, '', 'nope', '__proto__', 42]) {
    const gains = multiviewAudioGains(bad);
    assert.equal(gains.find((g) => g.solo).feedId, SPORTS_FEEDS[0].id);
    assert.equal(gains.filter((g) => g.solo).length, 1);
  }
});

// ---------------------------------------------------------------------------
// 6. createWatchPartySim — initial state
// ---------------------------------------------------------------------------

test('createWatchPartySim seeds four viewers, rates, multiview and zeroed stats', () => {
  const sim = freshSim();
  assert.equal(sim.timeMs, 0);
  assert.equal(sim.autoSync, false);
  assert.equal(sim.jitterMs, 0);
  assert.equal(sim.viewers.length, 4);
  assert.deepEqual(sim.viewers.map((v) => v.id), VIEWER_DEFS.map((d) => d.id));
  assert.deepEqual(sim.viewers.map((v) => v.name), VIEWER_DEFS.map((d) => d.name));
  for (let i = 0; i < 4; i += 1) {
    const viewer = sim.viewers[i];
    const def = VIEWER_DEFS[i];
    assert.equal(viewer.device, DEVICE_NAME);
    assert.equal(viewer.color, def.color);
    assert.equal(viewer.seat, def.seat);
    assert.equal(viewer.latencyMs, def.latencyMs);
    assert.equal(viewer.driftMs, def.initialDriftMs);
    const nudge = computeSyncNudge(def.initialDriftMs);
    assert.equal(viewer.playbackRate, nudge.rate);
    assert.equal(viewer.direction, nudge.direction);
    assert.equal(viewer.lastNudge.rate, nudge.rate);
    assert.equal(viewer.reactionsSent, 0);
    assert.equal(viewer.snaps, 0);
    assert.equal(viewer.lastSnapAtMs, null);
  }
  assert.deepEqual(sim.viewers.map((v) => v.playbackRate), [0.99, 1.02, 0.98, 1]);
  assert.deepEqual(sim.viewers.map((v) => v.direction), ['ahead', 'behind', 'ahead', 'synced']);
  assert.equal(sim.multiview.audioSoloId, SPORTS_FEEDS[0].id);
  assert.equal(sim.multiview.focusedId, SPORTS_FEEDS[0].id);
  assert.deepEqual(sim.multiview.feedIds, SPORTS_FEEDS.map((f) => f.id));
  assert.deepEqual(sim.reactions, []);
  assert.deepEqual(sim.stats, { ticks: 0, nudges: 0, snaps: 0, reactions: 0 });
});

test('createWatchPartySim applies viewer overrides and initialDriftsMs', () => {
  const sim = freshSim({
    initialDriftsMs: { maya: 40, cole: -70 },
    viewers: [
      { id: 'maya', name: 'Living Room', seat: 'Loft', color: '#abcdef', latencyMs: 5.4 },
      { id: 'dev', driftMs: 999, playbackRate: 0.5 },
    ],
  });
  const maya = sim.getViewer('maya');
  const dev = sim.getViewer('dev');
  const rin = sim.getViewer('rin');
  assert.equal(maya.name, 'Living Room');
  assert.equal(maya.seat, 'Loft');
  assert.equal(maya.color, '#abcdef');
  assert.equal(maya.latencyMs, 5);
  assert.equal(maya.driftMs, 40);
  assert.equal(maya.playbackRate, computeSyncNudge(40).rate);
  assert.equal(dev.driftMs, 999);
  assert.equal(dev.playbackRate, 0.97, 'explicit overrides clamp to range');
  assert.equal(rin.driftMs, VIEWER_DEFS[2].initialDriftMs);
  assert.equal(sim.getViewer('cole').driftMs, -70);
  assert.equal(sim.getViewer('cole').playbackRate, computeSyncNudge(-70).rate);
});

test('independent simulations do not share viewer, reaction or multiview state', () => {
  const a = freshSim({ seed: 1 });
  const b = freshSim({ seed: 1 });
  a.step(500);
  a.soloAudio('tennis');
  a.sendReaction('maya', '🔥');
  a.applyNudge('dev');
  assert.equal(b.timeMs, 0);
  assert.equal(b.multiview.audioSoloId, 'football');
  assert.equal(b.reactions.length, 0);
  assert.equal(b.viewers[1].lastNudge.driftMs, -212);
  assert.notEqual(a.viewers, b.viewers);
  assert.notEqual(a.multiview, b.multiview);
});

test('createWatchPartySim tolerates missing or malformed options', () => {
  for (const opts of [undefined, null, 'weird', 42]) {
    const sim = createWatchPartySim(opts);
    assert.equal(sim.viewers.length, 4);
    assert.equal(sim.timeMs, 0);
    assert.ok(sim.jitterMs >= 0);
    assert.equal(sim.getViewer('maya').id, 'maya');
  }
  const sim = createWatchPartySim({ seed: 'bad', jitterMs: -50, reactionTtlMs: 1, viewers: 'nope' });
  assert.equal(sim.jitterMs, 0);
  assert.equal(sim.reactionTtlMs, 200);
  assert.equal(sim.viewers.length, 4);
});

// ---------------------------------------------------------------------------
// 7. Drift physics, auto-sync, snapping, reactions
// ---------------------------------------------------------------------------

test('step advances host clock and drift by (playbackRate − 1) × dt', () => {
  const sim = freshSim();
  const snap = sim.step(1000);
  assert.equal(sim.timeMs, 1000);
  assert.equal(snap.timeMs, 1000);
  assert.equal(sim.stats.ticks, 1);
  assert.equal(sim.getViewer('maya').driftMs, 74); // 84 + (0.99 - 1) * 1000
  assert.equal(sim.getViewer('dev').driftMs, -192); // -212 + 0.02 * 1000
  assert.equal(sim.getViewer('rin').driftMs, 228); // 248 - 0.02 * 1000
  assert.equal(sim.getViewer('cole').driftMs, -6); // 1.00× holds

  sim.step(500);
  assert.equal(sim.timeMs, 1500);
  assert.equal(sim.getViewer('maya').driftMs, 69);
  assert.equal(sim.getViewer('dev').driftMs, -182);
  assert.equal(sim.stats.ticks, 2);
});

test('step ignores zero, negative and non-finite deltas', () => {
  const sim = freshSim();
  const before = sim.snapshot();
  for (const dt of [0, -5, -1000, NaN, null, 'abc']) {
    const snap = sim.step(dt);
    assert.deepEqual(snap, before);
  }
  assert.equal(sim.timeMs, 0);
  assert.equal(sim.stats.ticks, 0);
});

test('manual playback rate drives drift toward or away from host', () => {
  const sim = freshSim({ viewers: [{ id: 'maya', driftMs: 0, playbackRate: 1.03 }] });
  sim.step(1000);
  assert.equal(sim.getViewer('maya').driftMs, 30);
  sim.setPlaybackRate('maya', 0.97);
  sim.step(1000);
  assert.equal(sim.getViewer('maya').driftMs, 0);
});

test('drift beyond ±1500 ms triggers an immediate snap-resync', () => {
  const sim = freshSim({
    viewers: [
      { id: 'maya', driftMs: 1490, playbackRate: 1.03 },
      { id: 'dev', driftMs: -1490, playbackRate: 0.97 },
    ],
  });
  sim.step(1000);
  const maya = sim.getViewer('maya');
  const dev = sim.getViewer('dev');
  assert.equal(maya.snaps, 1);
  assert.equal(dev.snaps, 1);
  assert.equal(sim.stats.snaps, 2);
  assert.equal(maya.lastSnapAtMs, 1000);
  assert.equal(dev.lastSnapAtMs, 1000);
  assert.ok(Math.abs(maya.driftMs) <= 2);
  assert.ok(Math.abs(dev.driftMs) <= 2);
  assert.equal(sim.getViewer('rin').snaps, 0);
});

test('jitter is deterministic for a given seed and varies across seeds', () => {
  const run = (seed) => {
    const sim = createWatchPartySim({ seed, jitterMs: 12 });
    sim.step(250);
    sim.step(250);
    sim.step(400);
    return sim.snapshot();
  };
  const a = run(42);
  const b = run(42);
  const c = run(43);
  assert.deepEqual(a, b);
  assert.notDeepEqual(a.viewers.map((v) => v.driftMs), c.viewers.map((v) => v.driftMs));
  // Jitter stays bounded across the three steps (initial -6 ms + ≤12 ms per step).
  assert.ok(Math.abs(a.viewers[3].driftMs) <= 6 + 3 * 12 + 1e-6);
});

test('autoSync recomputes rates on every step and converges all four viewers into the deadband', () => {
  const sim = freshSim({ autoSync: true });
  const initial = sim.summary();
  assert.equal(initial.maxAbsDriftMs, 248);
  sim.step(250);
  for (const viewer of sim.viewers) {
    assert.equal(viewer.playbackRate, computeSyncNudge(viewer.driftMs).rate);
    assert.equal(viewer.lastNudge.driftMs, viewer.driftMs);
  }
  for (let i = 0; i < 100; i += 1) sim.step(250);
  assert.ok(sim.stats.nudges > 0, 'auto-sync issued rate changes as drift crossed pill thresholds');
  assert.equal(sim.timeMs, 25250);
  const summary = sim.summary();
  assert.equal(summary.syncedCount, 4);
  assert.ok(summary.maxAbsDriftMs <= SYNC_DEADBAND_MS);
  for (const viewer of sim.viewers) assert.equal(viewer.playbackRate, 1);
});

test('setAutoSync(true) nudges immediately; disabling freezes computed rates', () => {
  const sim = freshSim();
  sim.setPlaybackRate('maya', 1.03);
  assert.equal(sim.autoSync, false);
  assert.equal(sim.setAutoSync(true), true);
  assert.equal(sim.getViewer('maya').playbackRate, 0.99);
  assert.equal(sim.setAutoSync(false), false);
  sim.setPlaybackRate('maya', 0.97);
  const beforeDrift = sim.getViewer('maya').driftMs;
  sim.step(250);
  assert.equal(sim.getViewer('maya').playbackRate, 0.97, 'manual rate survives when autoSync is off');
  assert.equal(sim.getViewer('maya').driftMs, beforeDrift - 7.5);
});

test('applyNudge updates a single viewer and nudgeAll updates all four', () => {
  const sim = freshSim();
  sim.setPlaybackRate('maya', 1.03);
  const nudgesBefore = sim.stats.nudges;
  const nudge = sim.applyNudge('maya');
  assert.equal(nudge.rate, 0.99);
  assert.equal(sim.getViewer('maya').playbackRate, 0.99);
  assert.deepEqual(sim.getViewer('maya').lastNudge, nudge);
  assert.equal(sim.stats.nudges, nudgesBefore + 1);

  // Re-applying the same nudge does not double count.
  sim.applyNudge('maya');
  assert.equal(sim.stats.nudges, nudgesBefore + 1);
  assert.equal(sim.applyNudge('ghost'), null);

  for (const v of sim.viewers) sim.setPlaybackRate(v.id, v.id === 'dev' ? 0.97 : 1.03);
  const all = sim.nudgeAll();
  assert.equal(all.length, 4);
  for (let i = 0; i < 4; i += 1) {
    const viewer = sim.viewers[i];
    const expected = computeSyncNudge(viewer.driftMs);
    assert.equal(all[i].rate, expected.rate);
    assert.equal(viewer.playbackRate, expected.rate);
  }
});

test('setPlaybackRate clamps to 0.97×–1.03×, snaps to 0.01 and rejects unknown viewers', () => {
  const sim = freshSim();
  const viewer = sim.getViewer('rin');
  const driftBefore = viewer.driftMs;

  assert.equal(sim.setPlaybackRate('rin', 0.5).playbackRate, 0.97);
  assert.equal(sim.setPlaybackRate('rin', 5).playbackRate, 1.03);
  assert.equal(sim.setPlaybackRate('rin', 0.994).playbackRate, 0.99);
  assert.equal(sim.setPlaybackRate('rin', '1.015').playbackRate, 1.02);
  assert.equal(sim.setPlaybackRate('rin', 'junk').playbackRate, 1.02);
  assert.equal(sim.setPlaybackRate('ghost', 1), null);
  assert.equal(viewer.driftMs, driftBefore, 'setting rate never teleports drift');
  assert.ok(viewer.playbackRate >= RATE_MIN && viewer.playbackRate <= RATE_MAX);
});

test('reactions spawn with viewer metadata, age over time and expire after ttl', () => {
  const sim = freshSim({ reactionTtlMs: 2200 });
  const reaction = sim.sendReaction('dev', '👏');
  assert.equal(reaction.id, 'react-1');
  assert.equal(reaction.viewerId, 'dev');
  assert.equal(reaction.viewerName, 'Dev');
  assert.equal(reaction.color, VIEWER_DEFS[1].color);
  assert.equal(reaction.emoji, '👏');
  assert.equal(reaction.ageMs, 0);
  assert.equal(reaction.ttlMs, 2200);
  assert.equal(reaction.bornAtMs, 0);
  assert.ok(reaction.xPercent >= 10 && reaction.xPercent <= 84);
  assert.ok(reaction.tiltDeg >= -12 && reaction.tiltDeg <= 12);
  assert.equal(sim.reactions.length, 1);
  assert.equal(sim.getViewer('dev').reactionsSent, 1);
  assert.equal(sim.stats.reactions, 1);

  sim.step(1000);
  assert.equal(sim.reactions.length, 1);
  assert.equal(sim.reactions[0].ageMs, 1000);
  assert.equal(sim.summary().activeReactions, 1);

  sim.step(1199);
  assert.equal(sim.reactions.length, 1, 'still alive at 2199 ms');
  sim.step(1);
  assert.equal(sim.reactions.length, 0, 'expired at 2200 ms');
  assert.equal(sim.stats.reactions, 1, 'lifetime counter keeps history');
  assert.equal(sim.getViewer('dev').reactionsSent, 1);
});

test('sendReaction picks default emojis, trims input and rejects unknown viewers', () => {
  const sim = freshSim();
  assert.equal(sim.sendReaction('ghost', '🔥'), null);
  assert.equal(sim.reactions.length, 0);
  const blank = sim.sendReaction('maya', '   ');
  assert.ok(REACTION_EMOJIS.includes(blank.emoji));
  const custom = sim.sendReaction('maya', '  🚀  ');
  assert.equal(custom.emoji, '🚀');
  const long = sim.sendReaction('maya', 'x'.repeat(50));
  assert.equal(long.emoji.length, 16);
  assert.deepEqual(sim.reactions.map((r) => r.id), ['react-1', 'react-2', 'react-3']);
});

test('active reactions are capped at MAX_ACTIVE_REACTIONS, dropping oldest first', () => {
  const sim = freshSim();
  const ids = ['maya', 'dev', 'rin', 'cole'];
  for (let i = 0; i < MAX_ACTIVE_REACTIONS + 8; i += 1) {
    sim.sendReaction(ids[i % 4], REACTION_EMOJIS[i % REACTION_EMOJIS.length]);
  }
  assert.equal(sim.reactions.length, MAX_ACTIVE_REACTIONS);
  assert.equal(sim.reactions[0].id, 'react-9');
  assert.equal(sim.reactions[sim.reactions.length - 1].id, `react-${MAX_ACTIVE_REACTIONS + 8}`);
  assert.equal(sim.stats.reactions, MAX_ACTIVE_REACTIONS + 8);
  assert.equal(sim.viewers.reduce((sum, v) => sum + v.reactionsSent, 0), MAX_ACTIVE_REACTIONS + 8);
});

test('reaction placement is deterministic and spreads across the stage', () => {
  const a = freshSim();
  const b = freshSim();
  for (const viewer of ['maya', 'dev', 'rin', 'cole']) {
    a.sendReaction(viewer);
    b.sendReaction(viewer);
  }
  assert.deepEqual(a.reactions, b.reactions);
  const xs = new Set(a.reactions.map((r) => r.xPercent));
  assert.equal(xs.size, 4, 'each viewer burst lands on a distinct lane');
});

// ---------------------------------------------------------------------------
// 8. soloAudio, summary, snapshot
// ---------------------------------------------------------------------------

test('soloAudio switches the audible box and updates audioGains', () => {
  const sim = freshSim();
  assert.equal(sim.multiview.audioSoloId, 'football');
  assert.deepEqual(sim.audioGains().map((g) => g.solo), [true, false, false, false]);

  for (const feed of SPORTS_FEEDS) {
    const returned = sim.soloAudio(feed.id);
    assert.equal(returned.id, feed.id);
    assert.equal(sim.multiview.audioSoloId, feed.id);
    assert.equal(sim.multiview.focusedId, feed.id);
    const gains = sim.audioGains();
    assert.deepEqual(gains.map((g) => g.solo), SPORTS_FEEDS.map((f) => f.id === feed.id));
    assert.deepEqual(gains.map((g) => g.gainDb), SPORTS_FEEDS.map((f) => (f.id === feed.id ? 0 : MULTIVIEW_MUTE_DB)));
  }

  assert.equal(sim.soloAudio('nope'), null);
  assert.equal(sim.multiview.audioSoloId, 'tennis', 'invalid solo leaves current selection');
  assert.equal(sim.soloAudio('tennis').id, 'tennis', 're-selecting active solo is idempotent');
  assert.equal(sim.multiview.audioSoloId, 'tennis');
});

test('summary reports synced count, drift extremes, reactions and stats', () => {
  const sim = freshSim({ viewers: [{ id: 'maya', driftMs: 0 }, { id: 'dev', driftMs: -10 }] });
  sim.soloAudio('basketball');
  sim.sendReaction('maya', '🔥');
  const summary = sim.summary();
  assert.equal(summary.timeMs, 0);
  assert.equal(summary.autoSync, false);
  assert.equal(summary.viewerCount, 4);
  assert.equal(summary.syncedCount, 3);
  assert.equal(summary.maxAbsDriftMs, 248);
  assert.equal(summary.avgAbsDriftMs, (0 + 10 + 248 + 6) / 4);
  assert.equal(summary.activeReactions, 1);
  assert.equal(summary.audioSoloId, 'basketball');
  assert.deepEqual(summary.stats, { ticks: 0, nudges: 0, snaps: 0, reactions: 1 });
  assert.notEqual(summary.stats, sim.stats);
});

test('snapshot is a deep, JSON-safe copy decoupled from live state', () => {
  const sim = freshSim({ autoSync: true });
  sim.sendReaction('maya', '🎉');
  sim.soloAudio('motorsport');
  sim.step(500);
  const snap = sim.snapshot();
  const json = JSON.stringify(snap);
  assert.equal(typeof json, 'string');
  assert.deepEqual(JSON.parse(json), snap);
  assert.equal(snap.viewers.length, 4);
  assert.equal(snap.reactions.length, 1);
  assert.equal(snap.multiview.audioSoloId, 'motorsport');

  const driftBefore = snap.viewers[0].driftMs;
  sim.step(1000);
  sim.sendReaction('dev', '👏');
  sim.soloAudio('tennis');
  snap.viewers[0].driftMs = 12345;
  assert.notEqual(sim.getViewer('maya').driftMs, 12345);
  assert.equal(snap.viewers[0].driftMs, 12345);
  assert.equal(sim.snapshot().reactions.length, 2);
  assert.equal(snap.reactions.length, 1);
  assert.notEqual(snap.viewers[0].driftMs, driftBefore);
  assert.equal(snap.multiview.audioSoloId, 'motorsport');
});

// ---------------------------------------------------------------------------
// 9. Markup, escaping & CSS
// ---------------------------------------------------------------------------

test('buildWatchPartyMarkup renders four viewer cards with drift meters and 28 nudge pills', () => {
  const sim = freshSim();
  const html = buildWatchPartyMarkup(sim);
  assert.match(html, /class="wp-demo"/);
  assert.equal((html.match(/class="wp-viewer"/g) || []).length, 4);
  for (const viewer of sim.viewers) {
    assert.ok(html.includes(`data-wp-viewer="${viewer.id}"`), `card for ${viewer.id}`);
    assert.ok(html.includes(`--wp-viewer-color:${viewer.color}`), `color for ${viewer.id}`);
    assert.ok(html.includes(`${viewer.name}`));
  }
  assert.equal((html.match(/data-wp-drift-track/g) || []).length, 4);
  assert.equal((html.match(/data-wp-drift-fill/g) || []).length, 4);
  assert.equal((html.match(/data-wp-drift>/g) || []).length, 4);
  assert.equal((html.match(/role="meter"/g) || []).length, 4);
  assert.ok(html.includes(DEVICE_NAME));
  assert.ok(html.includes('+84 ms'));
  assert.ok(html.includes('-212 ms'));

  const pills = html.match(/data-wp-action="set-rate"[^>]*data-wp-rate="[0-9.]+"/g) || [];
  assert.equal(pills.length, 28, '7 rate pills per viewer × 4 viewers');
  for (const label of ['0.97×', '0.98×', '0.99×', '1.00×', '1.01×', '1.02×', '1.03×']) {
    assert.equal(html.split(label).length - 1 >= 4, true, `pill ${label} present for each viewer`);
  }
  const activePills = html.match(/class="wp-pill is-active"[^>]*aria-pressed="true"/g) || [];
  assert.equal(activePills.length, 4);
  assert.equal((html.match(/data-wp-action="react"/g) || []).length, 16);
  assert.equal((html.match(/data-wp-reactions/g) || []).length, 1, 'floating reaction layer present');
  assert.ok(html.includes('aria-live="polite"'));
  assert.ok(html.includes('data-wp-action="toggle-sync"'));
  assert.ok(html.includes('data-wp-action="nudge-all"'));
});

test('buildWatchPartyMarkup renders a clickable 4-box multiview with the active audio solo', () => {
  const sim = freshSim();
  let html = buildWatchPartyMarkup(sim);
  const feedButtons = html.match(/data-wp-action="solo-audio"/g) || [];
  assert.equal(feedButtons.length, 4);
  const unescaped = html.replace(/&#39;/g, "'");
  for (const feed of SPORTS_FEEDS) {
    assert.ok(html.includes(`data-wp-feed="${feed.id}"`), `feed ${feed.id}`);
    assert.ok(unescaped.includes(feed.channel));
    assert.ok(unescaped.includes(feed.score));
    assert.ok(unescaped.includes(feed.clock));
    assert.ok(unescaped.includes(feed.league));
  }
  assert.equal((html.match(/class="wp-feed is-solo"/g) || []).length, 1);
  assert.equal((html.match(/class="wp-feed is-muted"/g) || []).length, 3);
  assert.equal((html.match(/AUDIO SOLO/g) || []).length >= 1, true);
  assert.equal((html.match(/>MUTED</g) || []).length, 3);
  assert.ok(html.includes('Audio solo: Aura Sports 1 · Northside FC vs Riviera United — other 3 boxes muted'));
  assert.ok(html.includes('aria-pressed="true"') && html.includes('aria-pressed="false"'));

  sim.soloAudio('tennis');
  html = buildWatchPartyMarkup(sim);
  const soloMatch = html.match(/class="wp-feed is-solo" data-wp-action="solo-audio" data-wp-feed="([a-z]+)"/);
  assert.ok(soloMatch);
  assert.equal(soloMatch[1], 'tennis');
  assert.equal((html.match(/class="wp-feed is-muted"/g) || []).length, 3);
  assert.ok(html.includes('Audio solo: Aura Sports 4 · Alcaraz vs Sinner · Set 2 — other 3 boxes muted'));
});

test('buildWatchPartyMarkup escapes viewer overrides to prevent HTML injection', () => {
  const sim = freshSim({
    viewers: [{ id: 'maya', name: '<img src=x onerror="alert(1)">', seat: '<b>Loft</b>', color: '" onmouseover="x' }],
  });
  const html = buildWatchPartyMarkup(sim);
  assert.doesNotMatch(html, /<img src=x/);
  assert.ok(html.includes('&lt;img src=x onerror=&quot;alert(1)&quot;&gt;'));
  assert.ok(html.includes('&lt;b&gt;Loft&lt;/b&gt;'));
  assert.ok(!html.includes('onmouseover="x"'));
});

test('buildWatchPartyMarkup tolerates a minimal state object', () => {
  const html = buildWatchPartyMarkup({});
  assert.match(html, /class="wp-demo"/);
  assert.equal((html.match(/data-wp-action="solo-audio"/g) || []).length, 4);
  assert.equal((html.match(/class="wp-feed is-solo"/g) || []).length, 1);
});

test('WATCH_PARTY_CSS is scoped, balanced, animated and reduced-motion aware', () => {
  assert.equal(typeof WATCH_PARTY_CSS, 'string');
  assert.ok(WATCH_PARTY_CSS.length > 8000, 'stylesheet is substantial');
  assert.doesNotMatch(WATCH_PARTY_CSS, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.equal((WATCH_PARTY_CSS.match(/\{/g) || []).length, (WATCH_PARTY_CSS.match(/\}/g) || []).length);
  assert.doesNotMatch(WATCH_PARTY_CSS, /@import|url\(\s*['"]?https?:/i, 'no external network assets');
  for (const selector of ['.wp-demo', '.wp-viewer', '.wp-pill.is-active', '.wp-feed.is-solo', '.wp-feed.is-muted', '.wp-burst', '.wp-burst-emoji', '.wp-reactions', '.wp-drift-fill']) {
    assert.ok(WATCH_PARTY_CSS.includes(selector), `stylesheet styles ${selector}`);
  }
  assert.match(WATCH_PARTY_CSS, /@keyframes wp-burst-float/);
  assert.match(WATCH_PARTY_CSS, /@keyframes wp-wave/);
  assert.match(WATCH_PARTY_CSS, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(WATCH_PARTY_CSS, /@media \(max-width: 640px\)/);
  assert.match(WATCH_PARTY_CSS, /grid-template-columns: repeat\(2, minmax\(0, 1fr\)\)/);
  assert.match(WATCH_PARTY_CSS, /animation:\s*wp-burst-float 2\.2s/);
});

test('ensureWatchPartyStyles injects the stylesheet once per document', () => {
  assert.equal(ensureWatchPartyStyles(null), null);
  assert.equal(ensureWatchPartyStyles({}), null);
  const doc = createMockDocument();
  const first = ensureWatchPartyStyles(doc);
  assert.equal(first.id, WATCH_PARTY_STYLE_ID);
  assert.equal(first.textContent, WATCH_PARTY_CSS);
  assert.equal(doc._headChildren.length, 1);
  const second = ensureWatchPartyStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._headChildren.length, 1, 'second call reuses existing style node');
});

// ---------------------------------------------------------------------------
// 10. mountWatchPartyDemo lifecycle & integration scenarios
// ---------------------------------------------------------------------------

test('mountWatchPartyDemo returns null for missing or unresolvable containers', () => {
  assert.equal(mountWatchPartyDemo(null), null);
  assert.equal(mountWatchPartyDemo(undefined), null);
  assert.equal(mountWatchPartyDemo('#missing'), null, 'selector strings need a real DOM');
  assert.equal(mountWatchPartyDemo(''), null);
});

test('mountWatchPartyDemo wires markup, styles, controls and teardown', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountWatchPartyDemo(container, { autoStart: false, seed: 7, jitterMs: 0 });
  assert.ok(demo);
  assert.equal(doc._headChildren.length, 1, 'stylesheet injected into document head');
  assert.match(container.innerHTML, /class="wp-demo"/);
  assert.match(container.innerHTML, /data-wp-viewer="maya"/);
  assert.match(container.innerHTML, /data-wp-feed="football"/);
  assert.equal(demo.sim.viewers.length, 4);
  assert.equal(demo.sim.autoSync, true, 'autoSync defaults to on when mounted');
  assert.equal((container._listeners.get('click') || []).length, 1);

  // Manual rate pill click path disables autoSync and clamps the rate.
  assert.equal(demo.setManualRate('maya', 0.5), 0.97);
  assert.equal(demo.sim.autoSync, false);
  assert.equal(demo.sim.getViewer('maya').playbackRate, 0.97);
  assert.equal(demo.setManualRate('ghost', 1), null);

  // Toggle auto-sync back on and nudge all viewers.
  assert.equal(demo.setAutoSync(true), true);
  assert.equal(demo.sim.getViewer('maya').playbackRate, computeSyncNudge(demo.sim.getViewer('maya').driftMs).rate);
  assert.equal(demo.setAutoSync(false), false);
  assert.equal(demo.nudgeAll().length, 4);

  // Solo switcher updates the simulation.
  assert.equal(demo.soloAudio('basketball').id, 'basketball');
  assert.equal(demo.sim.multiview.audioSoloId, 'basketball');
  assert.equal(demo.soloAudio('ghost'), null);

  // Reaction burst recorded even without a rendered reaction layer.
  const reaction = demo.sendReaction('rin', '🎉');
  assert.equal(reaction.viewerId, 'rin');
  assert.equal(demo.sim.reactions.length, 1);

  // Manual stepping advances the clock and prunes reactions after ttl.
  const snap = demo.step(500);
  assert.equal(snap.timeMs, 500);
  assert.equal(demo.step(2000).reactions.length, 0);

  // Click delegation handles actions from closest('[data-wp-action]') targets.
  const makeTrigger = (attrs) => ({
    closest(sel) {
      return sel === '[data-wp-action]' ? { getAttribute: (key) => attrs[key] ?? null } : null;
    },
  });
  const [onClick] = container._listeners.get('click');
  onClick({ target: makeTrigger({ 'data-wp-action': 'solo-audio', 'data-wp-feed': 'tennis' }) });
  assert.equal(demo.sim.multiview.audioSoloId, 'tennis');
  onClick({ target: makeTrigger({ 'data-wp-action': 'react', 'data-wp-viewer': 'cole', 'data-wp-emoji': '🔥' }) });
  assert.equal(demo.sim.getViewer('cole').reactionsSent, 1);
  onClick({ target: makeTrigger({ 'data-wp-action': 'toggle-sync' }) });
  assert.equal(demo.sim.autoSync, true);
  onClick({ target: { closest: () => null } });
  onClick({});

  demo.destroy();
  assert.equal(container.innerHTML, '');
  assert.equal((container._listeners.get('click') || []).length, 0);
  assert.equal(demo.step(100), null);
  assert.equal(demo.sendReaction('maya', '🔥'), null);
  assert.equal(demo.setAutoSync(true), null);
  assert.equal(demo.soloAudio('football'), null);
  assert.equal(demo.nudgeAll(), null);
  demo.destroy(); // idempotent
});

test('mounting twice on one document reuses the injected stylesheet', () => {
  const doc = createMockDocument();
  const a = mountWatchPartyDemo(createMockContainer(doc), { autoStart: false });
  const b = mountWatchPartyDemo(createMockContainer(doc), { autoStart: false, seed: 99 });
  assert.ok(a && b);
  assert.equal(doc._headChildren.length, 1);
  assert.notEqual(a.sim, b.sim);
  a.destroy();
  b.destroy();
});

test('mountWatchPartyDemo can start and stop its animation loop safely', () => {
  const rafQueue = [];
  const fakeWindow = {
    requestAnimationFrame(fn) {
      rafQueue.push(fn);
      return rafQueue.length;
    },
    cancelAnimationFrame(id) {
      rafQueue[id - 1] = null;
    },
  };
  const doc = createMockDocument();
  doc.defaultView = fakeWindow;
  const container = createMockContainer(doc);
  const demo = mountWatchPartyDemo(container, { seed: 3, jitterMs: 0 });
  assert.equal(rafQueue.length, 1);
  const frame = rafQueue[0];
  frame(100);
  frame(116);
  assert.equal(demo.sim.timeMs, 32, 'first frame is treated as a 16 ms tick, then 16 ms elapsed');
  assert.equal(demo.sim.stats.ticks, 2);
  assert.equal(rafQueue.length, 3, 'each frame schedules the next');
  demo.stop();
  assert.equal(rafQueue[2], null, 'pending animation frame cancelled');
  const timeAtStop = demo.sim.timeMs;
  demo.destroy();
  assert.equal(demo.sim.timeMs, timeAtStop);
});

test('end-to-end watch party scenario: sync, react, switch audio and pass ttl', () => {
  const sim = freshSim({ autoSync: true, seed: 11, reactionTtlMs: 2200 });
  assert.equal(sim.summary().syncedCount, 1);

  // Four friends fire reactions while the match runs.
  sim.soloAudio('football');
  sim.sendReaction('maya', '🔥');
  sim.step(400);
  sim.sendReaction('dev', '👏');
  sim.sendReaction('rin', '😱');
  sim.sendReaction('cole', '🎉');
  assert.equal(sim.reactions.length, 4);
  assert.equal(sim.stats.reactions, 4);

  // Switch the solo box to basketball mid-play, keep stepping to lock drift.
  sim.soloAudio('basketball');
  assert.equal(sim.audioGains().filter((g) => !g.muted).length, 1);
  for (let i = 0; i < 120; i += 1) sim.step(250);
  const summary = sim.summary();
  assert.equal(summary.syncedCount, 4);
  assert.ok(summary.maxAbsDriftMs <= SYNC_DEADBAND_MS);
  assert.equal(summary.audioSoloId, 'basketball');
  assert.equal(summary.activeReactions, 0, 'all bursts expired after ttl');
  assert.equal(summary.stats.reactions, 4);
  assert.equal(summary.stats.snaps, 0, 'auto-sync prevented snap resyncs');

  // Snapshot is stable and serialisable at the end of the session.
  const snap = sim.snapshot();
  assert.equal(snap.multiview.audioSoloId, 'basketball');
  assert.equal(JSON.parse(JSON.stringify(snap)).timeMs, snap.timeMs);
  assert.ok(snap.timeMs > 20000);
});
