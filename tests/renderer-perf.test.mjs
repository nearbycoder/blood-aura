// Blood Aura — Renderer performance primitives test suite.
// Covers: AdaptiveDprGovernor EMA + DPR hysteresis + reduced-motion/visibility,
// DirtyFrameScheduler static skip / animation / interaction wake,
// BoundedLruResourceCache LRU + byte budget + metrics, and telemetry math.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  DPR_MIN,
  DPR_MAX,
  DPR_STEP,
  EMA_WINDOW,
  SLOW_FRAME_MS,
  FAST_FRAME_MS,
  DOWNSHIFT_FRAMES,
  UPSHIFT_FRAMES,
  REDUCED_MOTION_DPR,
  DPR_DEFAULTS,
  DEFAULT_SCENE_EPSILON,
  DEFAULT_LRU_CAPACITY,
  DEFAULT_TELEMETRY_CAPACITY,
  DEFAULT_RESOURCE_CACHE_CAPACITIES,
  AdaptiveDprGovernor,
  hashSceneSignature,
  DirtyFrameScheduler,
  BoundedLruResourceCache,
  resourceCacheKey,
  createRendererResourceCaches,
  createRendererPerfTelemetry,
} from '../site/js/renderer-perf.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'renderer-perf.js');
const source = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, tolerance = 1e-6, message = '') => {
  assert.ok(
    Math.abs(actual - expected) <= tolerance,
    `${message ? `${message}: ` : ''}expected ${actual} to be within ${tolerance} of ${expected}`,
  );
};

const fakeEnvironment = ({ reducedMotion = false, visibilityState = 'visible' } = {}) => {
  const mqListeners = new Set();
  const docListeners = new Map();
  const mq = {
    matches: reducedMotion,
    addEventListener(type, cb) {
      if (type === 'change') mqListeners.add(cb);
    },
    removeEventListener(type, cb) {
      if (type === 'change') mqListeners.delete(cb);
    },
    emit(matches) {
      mq.matches = matches;
      for (const cb of [...mqListeners]) cb({ matches });
    },
  };
  const doc = {
    visibilityState,
    addEventListener(type, cb) {
      if (type === 'visibilitychange') docListeners.set(type, cb);
    },
    removeEventListener(type, cb) {
      if (docListeners.get(type) === cb) docListeners.delete(type);
    },
    emitVisibility(state) {
      doc.visibilityState = state;
      const cb = docListeners.get('visibilitychange');
      if (cb) cb();
    },
  };
  return {
    matchMedia(query) {
      assert.equal(query, '(prefers-reduced-motion: reduce)');
      return mq;
    },
    document: doc,
    mq,
    doc,
    listenerCounts() {
      return { mq: mqListeners.size, doc: docListeners.size };
    },
  };
};

/* ── Syntax & exports ─────────────────────────────────────────────────────── */

test('renderer-perf.js passes node --check syntax validation', () => {
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || 'syntax check failed');
});

test('module exports primitives, factories, and documented constants', () => {
  assert.equal(typeof AdaptiveDprGovernor, 'function');
  assert.equal(typeof DirtyFrameScheduler, 'function');
  assert.equal(typeof BoundedLruResourceCache, 'function');
  assert.equal(typeof createRendererPerfTelemetry, 'function');
  assert.equal(typeof hashSceneSignature, 'function');
  assert.equal(typeof createRendererResourceCaches, 'function');
  assert.equal(typeof resourceCacheKey, 'object');

  assert.equal(DPR_MIN, 0.75);
  assert.equal(DPR_MAX, 2);
  assert.equal(DPR_STEP, 0.125);
  assert.equal(EMA_WINDOW, 60);
  assert.equal(SLOW_FRAME_MS, 19);
  assert.equal(FAST_FRAME_MS, 11);
  assert.equal(DOWNSHIFT_FRAMES, 6);
  assert.equal(UPSHIFT_FRAMES, 45);
  assert.equal(REDUCED_MOTION_DPR, 1);
  assert.equal(DPR_DEFAULTS.minDpr, 0.75);
  assert.equal(DPR_DEFAULTS.maxDpr, 2);
  assert.equal(DEFAULT_SCENE_EPSILON.yaw, 0.0005);
  assert.equal(DEFAULT_SCENE_EPSILON.pitch, 0.0005);
  assert.equal(DEFAULT_SCENE_EPSILON.dim, 0.002);
  assert.equal(DEFAULT_LRU_CAPACITY, 128);
  assert.equal(DEFAULT_TELEMETRY_CAPACITY, 120);
  assert.equal(DEFAULT_RESOURCE_CACHE_CAPACITIES.radialGradients, 32);
  assert.equal(DEFAULT_RESOURCE_CACHE_CAPACITIES.glyphMetrics, 256);
  assert.equal(DEFAULT_RESOURCE_CACHE_CAPACITIES.projectedPanelPaths, 64);
});

test('module has no unguarded DOM lookups at import time', () => {
  assert.ok(!/^\s*(?:const|let|var)\s+\w+\s*=\s*document\./m.test(source));
  assert.ok(!/^\s*window\./m.test(source));
  assert.ok(!/^\s*document\./m.test(source));
});

/* ── AdaptiveDprGovernor ──────────────────────────────────────────────────── */

test('governor starts at maxDpr with 60-frame EMA defaults', () => {
  const governor = new AdaptiveDprGovernor();
  const snap = governor.snapshot();
  assert.equal(governor.dpr, 2);
  assert.equal(governor.currentDpr, 2);
  assert.equal(governor.maxDpr, 2);
  assert.equal(governor.minDpr, 0.75);
  assert.equal(governor.step, 0.125);
  assert.equal(governor.emaWindow, 60);
  approx(governor.emaAlpha, 2 / 61, 1e-12);
  assert.equal(governor.emaFrameMs, 0);
  assert.equal(governor.samples, 0);
  assert.equal(governor.adjustments, 0);
  assert.equal(governor.lastDirection, null);
  assert.equal(governor.visible, true);
  assert.equal(governor.prefersReducedMotion, false);
  assert.deepEqual(snap, {
    dpr: 2,
    minDpr: 0.75,
    maxDpr: 2,
    step: 0.125,
    emaWindow: 60,
    emaAlpha: governor.emaAlpha,
    emaFrameMs: 0,
    samples: 0,
    slowStreak: 0,
    fastStreak: 0,
    adjustments: 0,
    lastDirection: null,
    visible: true,
    prefersReducedMotion: false,
  });
  assert.deepEqual(governor.getStats(), snap);
});

test('governor constructor tolerates junk options and clamps bounds', () => {
  const a = new AdaptiveDprGovernor(null);
  assert.equal(a.dpr, 2);
  assert.equal(a.maxDpr, 2);

  const low = new AdaptiveDprGovernor({ maxDpr: 0.5 });
  assert.equal(low.maxDpr, 0.75);
  assert.equal(low.dpr, 0.75);

  const custom = new AdaptiveDprGovernor({
    maxDpr: 1.5,
    step: 0.25,
    initialDpr: 1.2,
    emaWindow: 10,
    slowFrameMs: 25,
    fastFrameMs: 14,
    downshiftFrames: 2,
    upshiftFrames: 3,
  });
  assert.equal(custom.maxDpr, 1.5);
  assert.equal(custom.dpr, 1.2);
  assert.equal(custom.step, 0.25);
  approx(custom.emaAlpha, 2 / 11, 1e-12);
  assert.equal(custom.slowFrameMs, 25);
  assert.equal(custom.fastFrameMs, 14);
});

test('governor tracks a 60-frame EMA seeded from the first frame', () => {
  const governor = new AdaptiveDprGovernor();
  assert.equal(governor.record(16), null);
  assert.equal(governor.emaFrameMs, 16);
  assert.equal(governor.samples, 1);

  governor.record(32);
  const expected = 16 + (2 / 61) * (32 - 16);
  approx(governor.emaFrameMs, expected, 1e-12);
  assert.equal(governor.ema, governor.emaFrameMs);

  for (let i = 0; i < 400; i += 1) governor.record(20);
  approx(governor.emaFrameMs, 20, 1e-4);
  assert.equal(governor.samples, 402);
});

test('governor ignores invalid frame samples', () => {
  const governor = new AdaptiveDprGovernor();
  for (const bad of [0, -1, -16, Number.NaN, Number.POSITIVE_INFINITY, '16', null, undefined, {}]) {
    assert.equal(governor.record(bad), null);
  }
  assert.equal(governor.samples, 0);
  assert.equal(governor.emaFrameMs, 0);
  assert.equal(governor.adjustments, 0);
});

test('governor downshifts smoothly after exactly 6 consecutive slow frames > 19 ms', () => {
  const events = [];
  const governor = new AdaptiveDprGovernor({
    onChange: (dpr, direction, source) => events.push({ dpr, direction, source }),
  });

  for (let i = 0; i < 5; i += 1) {
    assert.equal(governor.record(20), null);
    assert.equal(governor.dpr, 2);
    assert.equal(governor.slowStreak, i + 1);
  }
  assert.equal(governor.adjustments, 0);

  assert.equal(governor.record(20), 'downshift');
  assert.equal(governor.dpr, 1.875);
  assert.equal(governor.slowStreak, 0);
  assert.equal(governor.fastStreak, 0);
  assert.equal(governor.adjustments, 1);
  assert.equal(governor.lastDirection, 'downshift');
  assert.equal(events.length, 1);
  assert.equal(events[0].dpr, 1.875);
  assert.equal(events[0].direction, 'downshift');
  assert.equal(events[0].source, governor);

  // A second downshift needs another full 6-frame streak.
  for (let i = 0; i < 5; i += 1) assert.equal(governor.record(25), null);
  assert.equal(governor.dpr, 1.875);
  assert.equal(governor.record(25), 'downshift');
  assert.equal(governor.dpr, 1.75);
  assert.equal(governor.adjustments, 2);
  assert.equal(events.length, 2);
});

test('governor slow threshold is strict and neutral frames break streaks', () => {
  // Exactly 19 ms is dead-band and resets the slow streak.
  const dead = new AdaptiveDprGovernor();
  for (let i = 0; i < 5; i += 1) assert.equal(dead.record(20), null);
  assert.equal(dead.record(19), null);
  assert.equal(dead.slowStreak, 0);
  for (let i = 0; i < 5; i += 1) assert.equal(dead.record(20), null);
  assert.equal(dead.dpr, 2);
  assert.equal(dead.record(20), 'downshift');
  assert.equal(dead.dpr, 1.875);

  const justOver = new AdaptiveDprGovernor();
  for (let i = 0; i < 5; i += 1) assert.equal(justOver.record(19.01), null);
  assert.equal(justOver.record(19.01), 'downshift');

  // Mid-band frames (12..18 ms) also break streaks.
  const mixed = new AdaptiveDprGovernor();
  for (let i = 0; i < 3; i += 1) mixed.record(22);
  mixed.record(16);
  assert.equal(mixed.slowStreak, 0);
  for (let i = 0; i < 5; i += 1) assert.equal(mixed.record(22), null);
  assert.equal(mixed.dpr, 2);
  assert.equal(mixed.record(22), 'downshift');
  assert.equal(mixed.dpr, 1.875);
});

test('governor upshifts only after 45 consecutive fast frames < 11 ms', () => {
  const governor = new AdaptiveDprGovernor({ initialDpr: 1 });
  for (let i = 0; i < 44; i += 1) {
    assert.equal(governor.record(10), null);
    assert.equal(governor.dpr, 1);
  }
  assert.equal(governor.fastStreak, 44);
  assert.equal(governor.adjustments, 0);

  assert.equal(governor.record(10), 'upshift');
  assert.equal(governor.dpr, 1.125);
  assert.equal(governor.fastStreak, 0);
  assert.equal(governor.adjustments, 1);
  assert.equal(governor.lastDirection, 'upshift');

  // Next upshift requires another full 45-frame run.
  for (let i = 0; i < 44; i += 1) assert.equal(governor.record(10), null);
  assert.equal(governor.dpr, 1.125);
  assert.equal(governor.record(10), 'upshift');
  assert.equal(governor.dpr, 1.25);
});

test('governor fast threshold is strict and dead-band breaks fast streaks', () => {
  const atThreshold = new AdaptiveDprGovernor({ initialDpr: 1 });
  for (let i = 0; i < 44; i += 1) atThreshold.record(10);
  assert.equal(atThreshold.record(11), null);
  assert.equal(atThreshold.fastStreak, 0);
  for (let i = 0; i < 44; i += 1) assert.equal(atThreshold.record(10), null);
  assert.equal(atThreshold.dpr, 1);
  assert.equal(atThreshold.record(10), 'upshift');
  assert.equal(atThreshold.dpr, 1.125);

  const justUnder = new AdaptiveDprGovernor({ initialDpr: 1 });
  for (let i = 0; i < 44; i += 1) justUnder.record(10.99);
  assert.equal(justUnder.record(10.99), 'upshift');
});

test('governor hysteresis: slow frames reset fast streak and vice versa', () => {
  const governor = new AdaptiveDprGovernor({ initialDpr: 1 });

  for (let i = 0; i < 44; i += 1) governor.record(9);
  assert.equal(governor.record(20), null); // slow frame resets fast streak
  assert.equal(governor.fastStreak, 0);
  assert.equal(governor.slowStreak, 1);
  for (let i = 0; i < 44; i += 1) assert.equal(governor.record(9), null);
  assert.equal(governor.dpr, 1);
  assert.equal(governor.record(9), 'upshift');
  assert.equal(governor.dpr, 1.125);

  // A single fast frame resets an in-progress slow streak.
  for (let i = 0; i < 5; i += 1) governor.record(22);
  governor.record(9);
  assert.equal(governor.slowStreak, 0);
  for (let i = 0; i < 5; i += 1) assert.equal(governor.record(22), null);
  assert.equal(governor.dpr, 1.125);
  assert.equal(governor.record(22), 'downshift');
  assert.equal(governor.dpr, 1);
});

test('governor clamps at 0.75 floor and maxDpr ceiling through repeated streaks', () => {
  const governor = new AdaptiveDprGovernor();

  let downshifts = 0;
  for (let i = 0; i < 6 * 14; i += 1) {
    const direction = governor.record(20);
    if (direction === 'downshift') downshifts += 1;
    else assert.equal(direction, null);
  }
  assert.equal(downshifts, 10);
  assert.equal(governor.dpr, 0.75);
  assert.equal(governor.adjustments, 10);
  assert.equal(governor.downgrade(), false);
  assert.equal(governor.adjustments, 10);

  const eventsBefore = [];
  const railed = new AdaptiveDprGovernor({
    initialDpr: 0.75,
    onChange: (dpr, direction) => eventsBefore.push([dpr, direction]),
  });
  for (let i = 0; i < 18; i += 1) assert.equal(railed.record(20), null);
  assert.equal(railed.dpr, 0.75);
  assert.equal(railed.adjustments, 0);
  assert.deepEqual(eventsBefore, []);

  let upshifts = 0;
  for (let i = 0; i < 45 * 12; i += 1) {
    const direction = governor.record(9);
    if (direction === 'upshift') upshifts += 1;
    else assert.equal(direction, null);
  }
  assert.equal(upshifts, 10);
  assert.equal(governor.dpr, 2);
  assert.equal(governor.adjustments, 20);
  assert.equal(governor.upgrade(), false);
  assert.equal(governor.adjustments, 20);
});

test('governor effectiveDpr clamps device DPR to the adaptive cap', () => {
  const governor = new AdaptiveDprGovernor({ initialDpr: 1.5 });
  assert.equal(governor.effectiveDpr(3), 1.5);
  assert.equal(governor.effectiveDpr(1.25), 1.25);
  assert.equal(governor.effectiveDpr(1.5), 1.5);
  assert.equal(governor.effectiveDpr(0), 1);
  assert.equal(governor.effectiveDpr(-2), 1);
  assert.equal(governor.effectiveDpr(Number.NaN), 1);
  assert.equal(governor.effectiveDpr(), 1);

  governor.record(20); // seed
  for (let i = 0; i < 5; i += 1) governor.record(20);
  assert.equal(governor.dpr, 1.375);
  assert.equal(governor.effectiveDpr(3), 1.375);
  assert.equal(governor.effectiveDpr(1), 1);
});

test('governor respects prefers-reduced-motion by capping DPR and freezing adaptation', () => {
  const events = [];
  const governor = new AdaptiveDprGovernor({
    prefersReducedMotion: true,
    onChange: (dpr, direction) => events.push([dpr, direction]),
  });
  assert.equal(governor.prefersReducedMotion, true);
  assert.equal(governor.dpr, 1);
  assert.equal(governor.adjustments, 0);
  for (let i = 0; i < 12; i += 1) assert.equal(governor.record(30), null);
  assert.equal(governor.dpr, 1);
  assert.equal(governor.adjustments, 0);
  for (let i = 0; i < 60; i += 1) assert.equal(governor.record(8), null);
  assert.equal(governor.dpr, 1);
  assert.equal(governor.downgrade(), false);
  assert.equal(governor.upgrade(), false);
  assert.deepEqual(events, []);

  // Toggling reduced motion on from full DPR caps to 1 and emits once.
  const live = new AdaptiveDprGovernor({ onChange: (dpr, direction) => events.push([dpr, direction]) });
  live.prefersReducedMotion = true;
  assert.equal(live.dpr, 1);
  assert.equal(live.adjustments, 1);
  assert.equal(live.lastDirection, 'reduced-motion');
  assert.deepEqual(events, [[1, 'reduced-motion']]);

  // Repeating the same value is a no-op.
  live.setPrefersReducedMotion(true);
  assert.equal(live.adjustments, 1);

  // Turning it off resumes normal hysteresis-driven upshifts.
  live.setPrefersReducedMotion(false);
  assert.equal(live.dpr, 1);
  for (let i = 0; i < 44; i += 1) assert.equal(live.record(9), null);
  assert.equal(live.record(9), 'upshift');
  assert.equal(live.dpr, 1.125);

  // Lower maxDpr is respected as the reduced-motion target.
  const tiny = new AdaptiveDprGovernor({ maxDpr: 0.8, prefersReducedMotion: true });
  assert.equal(tiny.dpr, 0.8);
  assert.equal(tiny.reducedMotionDpr, 0.8);
});

test('governor pauses while hidden and resets streaks on visibility changes', () => {
  const governor = new AdaptiveDprGovernor({ visible: 'hidden' });
  assert.equal(governor.visible, false);
  for (let i = 0; i < 10; i += 1) assert.equal(governor.record(30), null);
  assert.equal(governor.samples, 0);
  assert.equal(governor.emaFrameMs, 0);
  assert.equal(governor.dpr, 2);

  governor.setVisibility('visible');
  assert.equal(governor.visible, true);
  for (let i = 0; i < 5; i += 1) assert.equal(governor.record(20), null);
  assert.equal(governor.samples, 5);
  const emaBefore = governor.emaFrameMs;

  governor.setVisible(false);
  assert.equal(governor.slowStreak, 0);
  assert.equal(governor.record(20), null);
  assert.equal(governor.record(999), null);
  assert.equal(governor.samples, 5);
  assert.equal(governor.emaFrameMs, emaBefore);
  assert.equal(governor.dpr, 2);

  // Hidden gap must not count toward the slow streak; first frame after
  // resume also re-seeds the EMA instead of blending in the stale value.
  governor.visible = true;
  governor.record(12);
  assert.equal(governor.emaFrameMs, 12);
  for (let i = 0; i < 5; i += 1) assert.equal(governor.record(20), null);
  assert.equal(governor.slowStreak, 5);
  assert.equal(governor.dpr, 2);
  assert.equal(governor.record(20), 'downshift');
  assert.equal(governor.dpr, 1.875);

  // setVisibility accepts booleans too.
  governor.setVisibility(false);
  assert.equal(governor.visible, false);
  governor.setVisibility(true);
  assert.equal(governor.visible, true);
});

test('governor reset restores initial DPR, EMA, and counters', () => {
  const governor = new AdaptiveDprGovernor({ initialDpr: 1.5, prefersReducedMotion: false });
  for (let i = 0; i < 6; i += 1) governor.record(20);
  assert.equal(governor.dpr, 1.375);
  assert.equal(governor.adjustments, 1);

  governor.reset();
  assert.equal(governor.dpr, 1.5);
  assert.equal(governor.emaFrameMs, 0);
  assert.equal(governor.samples, 0);
  assert.equal(governor.slowStreak, 0);
  assert.equal(governor.fastStreak, 0);
  assert.equal(governor.adjustments, 0);
  assert.equal(governor.lastDirection, null);
  assert.equal(governor.record(16), null);
  assert.equal(governor.emaFrameMs, 16);

  // Reset still honors active reduced-motion cap.
  governor.setPrefersReducedMotion(true);
  governor.setPrefersReducedMotion(false);
  governor.dpr = 1.875;
  governor.reset();
  assert.ok(governor.dpr <= 1.5);
});

test('governor fromEnvironment wires reduced-motion and visibility listeners safely', () => {
  const env = fakeEnvironment({ reducedMotion: true, visibilityState: 'visible' });
  const governor = AdaptiveDprGovernor.fromEnvironment(env, { maxDpr: 1.5 });

  assert.equal(governor.dpr, 1);
  assert.equal(governor.prefersReducedMotion, true);
  assert.equal(governor.visible, true);
  assert.deepEqual(env.listenerCounts(), { mq: 1, doc: 1 });

  env.mq.emit(false);
  assert.equal(governor.prefersReducedMotion, false);
  for (let i = 0; i < 44; i += 1) assert.equal(governor.record(9), null);
  assert.equal(governor.record(9), 'upshift');
  assert.equal(governor.dpr, 1.125);

  env.doc.emitVisibility('hidden');
  assert.equal(governor.visible, false);
  assert.equal(governor.record(999), null);
  env.doc.emitVisibility('visible');
  assert.equal(governor.visible, true);
  for (let i = 0; i < 44; i += 1) assert.equal(governor.record(9), null);
  assert.equal(governor.record(9), 'upshift');
  assert.equal(governor.dpr, 1.25);

  env.mq.emit(true);
  assert.equal(governor.prefersReducedMotion, true);
  assert.equal(governor.dpr, 1);

  governor.detachEnvironment();
  assert.deepEqual(env.listenerCounts(), { mq: 0, doc: 0 });
  env.mq.emit(false);
  env.doc.emitVisibility('hidden');
  assert.equal(governor.prefersReducedMotion, true);
  assert.equal(governor.visible, true);
});

test('governor fromEnvironment starts paused when document is hidden', () => {
  const env = fakeEnvironment({ reducedMotion: false, visibilityState: 'hidden' });
  const governor = AdaptiveDprGovernor.fromEnvironment(env);
  assert.equal(governor.visible, false);
  for (let i = 0; i < 8; i += 1) assert.equal(governor.record(30), null);
  assert.equal(governor.dpr, 2);
  assert.equal(governor.samples, 0);

  env.doc.emitVisibility('visible');
  assert.equal(governor.visible, true);
  for (let i = 0; i < 5; i += 1) assert.equal(governor.record(30), null);
  assert.equal(governor.record(30), 'downshift');
  assert.equal(governor.dpr, 1.875);
  governor.detachEnvironment();
});

test('governor fromEnvironment is headless-safe with empty or missing environments', () => {
  for (const env of [undefined, null, {}, { matchMedia: () => { throw new Error('blocked'); } }]) {
    const governor = AdaptiveDprGovernor.fromEnvironment(env);
    assert.equal(governor.dpr, 2);
    assert.equal(governor.visible, true);
    assert.equal(governor.prefersReducedMotion, false);
    governor.detachEnvironment();
  }
  const brokenDoc = {
    get document() {
      throw new Error('blocked');
    },
  };
  const governor = AdaptiveDprGovernor.fromEnvironment(brokenDoc);
  assert.equal(governor.dpr, 2);
});

/* ── DirtyFrameScheduler ──────────────────────────────────────────────────── */

test('scheduler derives canonical quantized signatures and deterministic hashes', () => {
  const scheduler = new DirtyFrameScheduler();
  assert.equal(scheduler.yawEpsilon, 0.0005);
  assert.equal(scheduler.pitchEpsilon, 0.0005);
  assert.equal(scheduler.dimEpsilon, 0.002);

  const state = { yaw: 0.5, pitch: -0.25, dim: 0.5, panelCount: 3, activeAnim: 'spin' };
  assert.equal(scheduler.signature(state), '1000|-500|250|3|spin');
  assert.equal(scheduler.hash(state), hashSceneSignature('1000|-500|250|3|spin'));
  assert.equal(DirtyFrameScheduler.hashSignature('abc'), hashSceneSignature('abc'));
  assert.equal(hashSceneSignature(''), 0x811c9dc5);
  assert.ok(hashSceneSignature('scene') >= 0 && hashSceneSignature('scene') <= 0xffffffff);
  assert.equal(hashSceneSignature('scene'), hashSceneSignature('scene'));
  assert.notEqual(hashSceneSignature('scene-a'), hashSceneSignature('scene-b'));

  // Custom epsilon buckets:
  const coarse = new DirtyFrameScheduler({ yawEpsilon: 0.05, pitchEpsilon: 0.05, dimEpsilon: 0.1 });
  assert.equal(coarse.signature({ yaw: 0.26, pitch: -0.04, dim: 0.3, panelCount: 2.9 }), '5|-1|3|2|');
  const viaObject = new DirtyFrameScheduler({ epsilon: { yaw: 0.05, pitch: 0.05, dim: 0.1 } });
  assert.equal(viaObject.yawEpsilon, 0.05);
  assert.equal(viaObject.dimEpsilon, 0.1);

  // Defaults/coercion for missing or malformed state fields.
  assert.equal(scheduler.signature({}), '0|0|0|0|');
  assert.equal(scheduler.signature(null), '0|0|0|0|');
  assert.equal(
    scheduler.signature({ yaw: Number.NaN, pitch: '0.25', dim: 'bad', panelCount: -4, activeAnim: 0 }),
    `0|${Math.round(0.25 / 0.0005)}|0|0|`,
  );
});

test('scheduler draws the first frame and skips unchanged static frames', () => {
  const scheduler = new DirtyFrameScheduler();
  const state = { yaw: 0.4, pitch: -0.1, dim: 0.5, panelCount: 4, activeAnim: null };

  const first = scheduler.evaluate(state);
  assert.equal(first.draw, true);
  assert.equal(first.skipped, false);
  assert.equal(first.reason, 'initial');
  assert.deepEqual(first.changedFields, []);
  assert.equal(first.activeAnim, false);
  assert.equal(first.hash, scheduler.hash(state));

  for (let i = 0; i < 3; i += 1) {
    const result = scheduler.evaluate({ ...state });
    assert.equal(result.draw, false);
    assert.equal(result.skipped, true);
    assert.equal(result.reason, 'static');
    assert.deepEqual(result.changedFields, []);
  }

  assert.equal(scheduler.frames, 4);
  assert.equal(scheduler.drawn, 1);
  assert.equal(scheduler.skipped, 3);
  approx(scheduler.skipRate, 0.75, 1e-12);
  assert.equal(scheduler.shouldDraw({ ...state }), false);
  assert.equal(scheduler.frames, 5);
  assert.equal(scheduler.skipped, 4);
  assert.deepEqual(scheduler.snapshot(), {
    frames: 5,
    drawn: 1,
    skipped: 4,
    skipRate: 0.8,
    lastSignature: scheduler.lastSignature,
  });
  assert.equal(scheduler.lastSignature, scheduler.signature(state));
  assert.deepEqual(scheduler.getStats(), scheduler.snapshot());
});

test('scheduler skips sub-epsilon camera jitter but wakes on visible changes', () => {
  const scheduler = new DirtyFrameScheduler();
  const base = { yaw: 0, pitch: 0, dim: 0.5, panelCount: 2, activeAnim: '' };
  assert.equal(scheduler.evaluate(base).draw, true);

  const jitter = { yaw: 0.0002, pitch: -0.0002, dim: 0.5008, panelCount: 2, activeAnim: '' };
  const jittered = scheduler.evaluate(jitter);
  assert.equal(jittered.draw, false);
  assert.equal(jittered.reason, 'static');
  assert.deepEqual(jittered.changedFields, []);

  const yawed = scheduler.evaluate({ ...jitter, yaw: 0.002 });
  assert.equal(yawed.draw, true);
  assert.equal(yawed.reason, 'changed');
  assert.deepEqual(yawed.changedFields, ['yaw']);

  const pitched = scheduler.evaluate({ ...jitter, yaw: 0.002, pitch: 0.002 });
  assert.equal(pitched.reason, 'changed');
  assert.deepEqual(pitched.changedFields, ['pitch']);

  const dimmed = scheduler.evaluate({ ...jitter, yaw: 0.002, pitch: 0.002, dim: 0.52 });
  assert.equal(dimmed.reason, 'changed');
  assert.deepEqual(dimmed.changedFields, ['dim']);

  const paneled = scheduler.evaluate({ ...jitter, yaw: 0.002, pitch: 0.002, dim: 0.52, panelCount: 3 });
  assert.equal(paneled.reason, 'changed');
  assert.deepEqual(paneled.changedFields, ['panelCount']);

  // Stable again after interaction stops.
  assert.equal(scheduler.evaluate({ yaw: 0.002, pitch: 0.002, dim: 0.52, panelCount: 3 }).draw, false);
});

test('scheduler runs 120 fps animations while static scenes skip redraws', () => {
  const animated = new DirtyFrameScheduler();
  const state = { yaw: 0.2, pitch: 0.1, dim: 0.4, panelCount: 5, activeAnim: 'pulse' };
  let drawn = 0;
  for (let frame = 0; frame < 120; frame += 1) {
    const result = animated.evaluate(state);
    if (result.draw) drawn += 1;
    assert.equal(result.draw, true);
    assert.ok(result.reason === 'initial' || result.reason === 'animation');
  }
  assert.equal(drawn, 120);
  assert.equal(animated.skipped, 0);
  assert.equal(animated.skipRate, 0);

  const staticScheduler = new DirtyFrameScheduler();
  const still = { yaw: 0.2, pitch: 0.1, dim: 0.4, panelCount: 5, activeAnim: false };
  for (let frame = 0; frame < 120; frame += 1) staticScheduler.evaluate(still);
  assert.equal(staticScheduler.drawn, 1);
  assert.equal(staticScheduler.skipped, 119);
  assert.equal(staticScheduler.frames, 120);
  approx(staticScheduler.skipRate, 119 / 120, 1e-12);
});

test('scheduler animation end draws one final frame then returns to static skipping', () => {
  const scheduler = new DirtyFrameScheduler();
  const base = { yaw: 0.1, pitch: 0.2, dim: 0.3, panelCount: 1 };
  assert.equal(scheduler.evaluate({ ...base, activeAnim: 'orbit' }).reason, 'initial');
  assert.equal(scheduler.evaluate({ ...base, activeAnim: 'orbit' }).reason, 'animation');
  assert.equal(scheduler.evaluate({ ...base, activeAnim: 'orbit' }).reason, 'animation');

  const ended = scheduler.evaluate({ ...base, activeAnim: null });
  assert.equal(ended.draw, true);
  assert.equal(ended.reason, 'changed');
  assert.deepEqual(ended.changedFields, ['activeAnim']);

  const after = scheduler.evaluate({ ...base, activeAnim: null });
  assert.equal(after.draw, false);
  assert.equal(after.reason, 'static');
});

test('scheduler treats true, non-zero numbers and strings as active animations', () => {
  for (const active of [true, 1, 42, 'orbit', '0']) {
    const scheduler = new DirtyFrameScheduler();
    const state = { yaw: 0.3, pitch: 0.1, dim: 0.6, panelCount: 2, activeAnim: active };
    assert.equal(scheduler.evaluate(state).draw, true);
    const second = scheduler.evaluate(state);
    assert.equal(second.draw, true);
    assert.equal(second.reason, 'animation');
    assert.equal(second.activeAnim, true);
  }
  for (const inactive of [false, null, undefined, 0, '']) {
    const scheduler = new DirtyFrameScheduler();
    const state = { yaw: 0.3, pitch: 0.1, dim: 0.6, panelCount: 2, activeAnim: inactive };
    assert.equal(scheduler.evaluate(state).draw, true);
    const second = scheduler.evaluate(state);
    assert.equal(second.draw, false);
    assert.equal(second.reason, 'static');
    assert.equal(second.activeAnim, false);
  }
});

test('scheduler markDirty / wake / invalidate force exactly the next frame', () => {
  const scheduler = new DirtyFrameScheduler();
  const state = { yaw: 0.15, pitch: 0.05, dim: 0.45, panelCount: 3, activeAnim: '' };
  scheduler.evaluate(state);
  assert.equal(scheduler.evaluate(state).draw, false);

  assert.equal(scheduler.markDirty(), scheduler);
  const forced = scheduler.evaluate(state);
  assert.equal(forced.draw, true);
  assert.equal(forced.reason, 'forced');
  assert.deepEqual(forced.changedFields, []);
  assert.equal(scheduler.evaluate(state).draw, false);

  scheduler.wake();
  assert.equal(scheduler.evaluate(state).reason, 'forced');
  assert.equal(scheduler.evaluate(state).draw, false);

  scheduler.invalidate();
  assert.equal(scheduler.evaluate(state).reason, 'forced');
  assert.equal(scheduler.evaluate(state).draw, false);
});

test('scheduler reports every changed field in stable order', () => {
  const scheduler = new DirtyFrameScheduler();
  const first = { yaw: 0.01, pitch: 0.02, dim: 0.5, panelCount: 2, activeAnim: '' };
  const second = { yaw: 0.03, pitch: 0.04, dim: 0.6, panelCount: 3, activeAnim: 'fade' };
  scheduler.evaluate(first);
  const changed = scheduler.evaluate(second);
  assert.equal(changed.reason, 'animation');
  assert.equal(changed.draw, true);
  assert.deepEqual(changed.changedFields, ['yaw', 'pitch', 'dim', 'panelCount', 'activeAnim']);

  const stopped = scheduler.evaluate({ ...second, activeAnim: '' });
  assert.equal(stopped.reason, 'changed');
  assert.deepEqual(stopped.changedFields, ['activeAnim']);
});

test('scheduler reset clears counters, signature, and forced state', () => {
  const scheduler = new DirtyFrameScheduler();
  const state = { yaw: 0.3, pitch: 0.1, dim: 0.6, panelCount: 2, activeAnim: '' };
  for (let i = 0; i < 4; i += 1) scheduler.evaluate(state);
  scheduler.markDirty();
  assert.equal(scheduler.frames, 4);
  assert.equal(scheduler.skipped, 3);
  assert.equal(scheduler.lastSignature, scheduler.signature(state));

  assert.equal(scheduler.reset(), scheduler);
  assert.equal(scheduler.frames, 0);
  assert.equal(scheduler.drawn, 0);
  assert.equal(scheduler.skipped, 0);
  assert.equal(scheduler.skipRate, 0);
  assert.equal(scheduler.lastSignature, null);

  const fresh = scheduler.evaluate(state);
  assert.equal(fresh.draw, true);
  assert.equal(fresh.reason, 'initial');
  assert.equal(scheduler.evaluate(state).draw, false);
});

test('scheduler interaction then idle narrative: skip, wake on pointer, idle, animate', () => {
  const scheduler = new DirtyFrameScheduler();
  const render = (state) => scheduler.evaluate(state);

  // Idle static canvas.
  assert.equal(render({ yaw: 0, pitch: 0, dim: 0, panelCount: 2, activeAnim: '' }).draw, true);
  for (let i = 0; i < 10; i += 1) {
    assert.equal(render({ yaw: 0, pitch: 0, dim: 0, panelCount: 2, activeAnim: '' }).draw, false);
  }

  // Pointer drag updates yaw → redraw while moving, skip when settled.
  for (let i = 1; i <= 4; i += 1) {
    const result = render({ yaw: i * 0.02, pitch: 0, dim: 0, panelCount: 2, activeAnim: '' });
    assert.equal(result.draw, true);
    assert.deepEqual(result.changedFields, ['yaw']);
  }
  assert.equal(render({ yaw: 0.08, pitch: 0, dim: 0, panelCount: 2, activeAnim: '' }).draw, false);

  // Interaction without a state change (hover/tap) wakes exactly one frame.
  scheduler.wake();
  assert.equal(render({ yaw: 0.08, pitch: 0, dim: 0, panelCount: 2, activeAnim: '' }).reason, 'forced');
  assert.equal(render({ yaw: 0.08, pitch: 0, dim: 0, panelCount: 2, activeAnim: '' }).draw, false);

  // An active animation keeps drawing at refresh rate.
  for (let i = 0; i < 12; i += 1) {
    assert.equal(render({ yaw: 0.08, pitch: 0, dim: 0, panelCount: 2, activeAnim: 'glow' }).draw, true);
  }
  // Animation stops → final clean frame then idle skips.
  assert.equal(render({ yaw: 0.08, pitch: 0, dim: 0, panelCount: 2, activeAnim: '' }).draw, true);
  assert.equal(render({ yaw: 0.08, pitch: 0, dim: 0, panelCount: 2, activeAnim: '' }).draw, false);
});

/* ── BoundedLruResourceCache ──────────────────────────────────────────────── */

test('LRU cache defaults, numeric shorthand, and validation', () => {
  const cache = new BoundedLruResourceCache();
  assert.equal(cache.maxEntries, 128);
  assert.equal(cache.maxBytes, Infinity);
  assert.equal(cache.size, 0);
  assert.equal(cache.bytes, 0);
  assert.equal(cache.hits, 0);
  assert.equal(cache.misses, 0);
  assert.equal(cache.hitRate, 0);
  assert.equal(cache.missRate, 0);

  const shorthand = new BoundedLruResourceCache(4);
  assert.equal(shorthand.maxEntries, 4);

  const alias = new BoundedLruResourceCache({ capacity: 6, maxBytes: 1024 });
  assert.equal(alias.maxEntries, 6);
  assert.equal(alias.maxBytes, 1024);

  for (const bad of [0, -1, 1.5, Number.NaN, '4']) {
    assert.throws(() => new BoundedLruResourceCache({ maxEntries: bad }), RangeError);
  }
  for (const bad of [0, -5, Number.NaN, '10']) {
    assert.throws(() => new BoundedLruResourceCache({ maxBytes: bad }), RangeError);
  }
  assert.doesNotThrow(() => new BoundedLruResourceCache({ maxEntries: Infinity, maxBytes: Infinity }));
});

test('LRU cache evicts deterministically in least-recently-used order', () => {
  const evicted = [];
  const cache = new BoundedLruResourceCache({
    capacity: 3,
    onEvict: (key, value, bytes, reason) => evicted.push({ key, value, bytes, reason }),
  });

  assert.equal(cache.set('a', 1), true);
  assert.equal(cache.set('b', 2), true);
  assert.equal(cache.set('c', 3), true);
  assert.deepEqual(cache.keys(), ['a', 'b', 'c']);

  assert.equal(cache.get('a'), 1); // a becomes MRU
  assert.deepEqual(cache.keys(), ['b', 'c', 'a']);
  assert.equal(cache.set('d', 4), true);
  assert.deepEqual(cache.keys(), ['c', 'a', 'd']);
  assert.equal(cache.has('b'), false);
  assert.equal(cache.get('b'), undefined);
  assert.equal(cache.size, 3);
  assert.equal(cache.evictions, 1);
  assert.equal(cache.sets, 4);
  assert.deepEqual(evicted, [{ key: 'b', value: 2, bytes: 1, reason: 'capacity' }]);
  assert.deepEqual(cache.values(), [3, 1, 4]);
  assert.deepEqual(cache.entries(), [['c', 3], ['a', 1], ['d', 4]]);
});

test('LRU cache peek/has/touch do not silently alter recency or metrics', () => {
  const peeking = new BoundedLruResourceCache(2);
  peeking.set('a', 1);
  peeking.set('b', 2);
  assert.equal(peeking.peek('a'), 1);
  assert.equal(peeking.has('a'), true);
  assert.equal(peeking.hits, 0);
  assert.equal(peeking.misses, 0);
  assert.deepEqual(peeking.keys(), ['a', 'b']);
  peeking.set('c', 3); // evicts a because peek/has did not refresh it
  assert.deepEqual(peeking.keys(), ['b', 'c']);

  const touched = new BoundedLruResourceCache(2);
  touched.set('a', 1);
  touched.set('b', 2);
  assert.equal(touched.touch('a'), true);
  assert.equal(touched.touch('missing'), false);
  assert.equal(touched.hitRate, 0);
  assert.equal(touched.touch('b'), true);
  assert.deepEqual(touched.keys(), ['a', 'b']);
  touched.touch('a');
  assert.deepEqual(touched.keys(), ['b', 'a']);
  touched.set('c', 3); // evicts b
  assert.equal(touched.has('b'), false);
  assert.equal(touched.has('a'), true);
});

test('LRU cache updating an existing key refreshes recency without growing', () => {
  const evicted = [];
  const cache = new BoundedLruResourceCache({
    capacity: 2,
    onEvict: (key) => evicted.push(key),
  });
  cache.set('a', 1);
  cache.set('b', 2);
  assert.equal(cache.set('a', 10), true);
  assert.deepEqual(cache.keys(), ['b', 'a']);
  assert.equal(cache.size, 2);
  assert.equal(cache.evictions, 0);
  assert.equal(cache.bytes, 2);
  assert.equal(cache.get('a'), 10);

  cache.set('c', 3);
  assert.deepEqual(cache.keys(), ['a', 'c']);
  assert.equal(cache.has('b'), false);
  assert.equal(cache.evictions, 1);
  assert.deepEqual(evicted, ['b']);
});

test('LRU cache enforces maxBytes deterministically and rejects oversize entries', () => {
  const evicted = [];
  const cache = new BoundedLruResourceCache({
    capacity: 10,
    maxBytes: 10,
    onEvict: (key, value, bytes, reason) => evicted.push({ key, value, bytes, reason }),
  });

  assert.equal(cache.set('a', 'A', { bytes: 4 }), true);
  assert.equal(cache.set('b', 'B', 4), true);
  assert.equal(cache.bytes, 8);
  assert.equal(cache.set('c', 'C', { bytes: 4 }), true);
  assert.equal(cache.bytes, 8);
  assert.deepEqual(cache.keys(), ['b', 'c']);
  assert.deepEqual(evicted.splice(0), [{ key: 'a', value: 'A', bytes: 4, reason: 'bytes' }]);

  // A 10-byte entry fits only after evicting both older entries.
  assert.equal(cache.set('d', 'D', 10), true);
  assert.deepEqual(cache.keys(), ['d']);
  assert.equal(cache.bytes, 10);
  assert.deepEqual(evicted, [
    { key: 'b', value: 'B', bytes: 4, reason: 'bytes' },
    { key: 'c', value: 'C', bytes: 4, reason: 'bytes' },
  ]);
  assert.equal(cache.evictions, 3);
  evicted.splice(0);

  // Oversize new entry: not stored, existing bytes untouched.
  assert.equal(cache.set('e', 'E', 11), false);
  assert.equal(cache.has('e'), false);
  assert.deepEqual(cache.keys(), ['d']);
  assert.equal(cache.bytes, 10);
  assert.equal(cache.oversizeSkips, 1);
  assert.equal(cache.evictions, 3);

  // Oversize update removes the old entry and reports oversize eviction.
  assert.equal(cache.set('d', 'D2', 12), false);
  assert.equal(cache.has('d'), false);
  assert.equal(cache.bytes, 0);
  assert.equal(cache.oversizeSkips, 2);
  assert.equal(cache.evictions, 4);
  assert.deepEqual(evicted, [{ key: 'd', value: 'D', bytes: 10, reason: 'oversize' }]);

  // Zero-byte entries still respect maxEntries.
  const zero = new BoundedLruResourceCache({ capacity: 2, maxBytes: 4 });
  zero.set('x', 1, 0);
  zero.set('y', 2, 0);
  zero.set('z', 3, 0);
  assert.deepEqual(zero.keys(), ['y', 'z']);
  assert.equal(zero.bytes, 0);
});

test('LRU cache validates entry sizes and leaves state intact on error', () => {
  const cache = new BoundedLruResourceCache(4);
  cache.set('a', 1, 3);
  for (const bad of [-1, Number.NaN, Number.POSITIVE_INFINITY, '3']) {
    assert.throws(() => cache.set('a', 99, bad), RangeError);
    assert.throws(() => cache.set('b', 99, { bytes: bad }), RangeError);
  }
  assert.equal(cache.size, 1);
  assert.equal(cache.bytes, 3);
  assert.equal(cache.get('a'), 1);
  assert.equal(cache.has('b'), false);
});

test('LRU cache tracks hit/miss metrics and reset semantics', () => {
  const cache = new BoundedLruResourceCache(4);
  assert.equal(cache.hitRate, 0);
  assert.equal(cache.missRate, 0);
  assert.equal(cache.get('missing-1'), undefined);
  assert.equal(cache.get('missing-2'), undefined);
  cache.set('k', 7);
  assert.equal(cache.get('k'), 7);
  assert.equal(cache.get('k'), 7);
  assert.equal(cache.get('missing-3'), undefined);
  assert.equal(cache.hits, 2);
  assert.equal(cache.misses, 3);
  assert.equal(cache.lookups, 5);
  approx(cache.hitRate, 2 / 5, 1e-12);
  approx(cache.missRate, 3 / 5, 1e-12);

  // peek/has/delete do not touch lookup metrics.
  cache.peek('k');
  cache.has('k');
  assert.equal(cache.lookups, 5);

  const snap = cache.snapshot();
  assert.equal(snap.size, 1);
  assert.equal(snap.maxEntries, 4);
  assert.equal(snap.bytes, 1);
  assert.equal(snap.maxBytes, Infinity);
  assert.equal(snap.hits, 2);
  assert.equal(snap.misses, 3);
  assert.equal(snap.lookups, 5);
  approx(snap.hitRate, 0.4, 1e-12);
  approx(snap.missRate, 0.6, 1e-12);
  assert.equal(snap.evictions, 0);
  assert.equal(snap.sets, 1);
  assert.equal(snap.oversizeSkips, 0);
  assert.deepEqual(cache.getStats(), snap);
  assert.deepEqual(cache.stats(), snap);

  cache.resetStats();
  assert.equal(cache.size, 1);
  assert.equal(cache.has('k'), true);
  assert.equal(cache.hits, 0);
  assert.equal(cache.misses, 0);
  assert.equal(cache.hitRate, 0);

  cache.set('k2', 8, 2);
  assert.equal(cache.delete('k'), true);
  assert.equal(cache.delete('nope'), false);
  assert.equal(cache.bytes, 2);
  cache.clear();
  assert.equal(cache.size, 0);
  assert.equal(cache.bytes, 0);
  assert.equal(cache.sets, 1); // clear keeps metrics

  cache.get('k');
  cache.set('z', 1);
  cache.reset();
  assert.equal(cache.size, 0);
  assert.equal(cache.bytes, 0);
  assert.equal(cache.hits, 0);
  assert.equal(cache.misses, 0);
  assert.equal(cache.evictions, 0);
  assert.equal(cache.sets, 0);
});

test('LRU cache getOrCreate computes once, caches hits, and supports size functions', () => {
  let calls = 0;
  const cache = new BoundedLruResourceCache(3);
  const factory = (key) => {
    calls += 1;
    return { key };
  };

  const first = cache.getOrCreate('g', factory);
  const second = cache.getOrCreate('g', factory);
  assert.equal(first, second);
  assert.deepEqual(first, { key: 'g' });
  assert.equal(calls, 1);
  assert.equal(cache.misses, 1);
  assert.equal(cache.hits, 1);
  assert.equal(cache.sets, 1);
  approx(cache.hitRate, 0.5, 1e-12);

  // Non-function factories are stored directly; size can be a function.
  const value = cache.getOrCreate('static', [1, 2, 3], (key, v) => v.length);
  assert.deepEqual(value, [1, 2, 3]);
  assert.equal(cache.bytes, 4); // default 1 byte for 'g' + 3 for the array
  assert.equal(cache.sets, 2);

  // Cached undefined values are still hits and do not re-run the factory.
  let undefinedCalls = 0;
  const undef = new BoundedLruResourceCache(2);
  assert.equal(undef.getOrCreate('u', () => { undefinedCalls += 1; return undefined; }), undefined);
  assert.equal(undef.getOrCreate('u', () => { undefinedCalls += 1; return undefined; }), undefined);
  assert.equal(undefinedCalls, 1);
  assert.equal(undef.has('u'), true);
  assert.equal(undef.hits, 1);
  assert.equal(undef.misses, 1);

  // Factory errors propagate without caching a bogus value.
  const failing = new BoundedLruResourceCache(2);
  assert.throws(() => failing.getOrCreate('boom', () => { throw new Error('fail'); }), /fail/);
  assert.equal(failing.has('boom'), false);
  assert.equal(failing.misses, 1);
});

test('resource key builders are deterministic and differentiate inputs', () => {
  const { radialGradient, glyphMetrics, panelPath } = resourceCacheKey;

  assert.equal(
    radialGradient(100, 50, 25, 0, '0:#fff|1:#000'),
    'radialGradient:100,50,25,0|0:#fff|1:#000',
  );
  assert.equal(radialGradient(100.00001, 50, 25.00002), radialGradient(100, 50, 25));
  assert.notEqual(radialGradient(100, 50, 25), radialGradient(100, 50, 26));
  assert.notEqual(radialGradient(100, 50, 25, 0, 'a'), radialGradient(100, 50, 25, 0, 'b'));

  assert.equal(glyphMetrics('A', 'Inter 16'), 'glyphMetrics:Inter 16|A');
  assert.notEqual(glyphMetrics('A', 'Inter 16'), glyphMetrics('A', 'Inter 17'));
  assert.notEqual(glyphMetrics('A', 'Inter 16'), glyphMetrics('B', 'Inter 16'));
  assert.equal(glyphMetrics('Ω'), 'glyphMetrics:|Ω');

  assert.equal(panelPath('win-1', 640, 480, 12, 'yaw=0'), 'panelPath:win-1:640x480@12|yaw=0');
  assert.notEqual(panelPath('win-1', 640, 480), panelPath('win-2', 640, 480));
  assert.notEqual(panelPath('win-1', 640, 480), panelPath('win-1', 640, 481));
});

test('createRendererResourceCaches builds independent caches for the three resource classes', () => {
  const caches = createRendererResourceCaches();
  assert.ok(caches.radialGradients instanceof BoundedLruResourceCache);
  assert.ok(caches.glyphMetrics instanceof BoundedLruResourceCache);
  assert.ok(caches.projectedPanelPaths instanceof BoundedLruResourceCache);
  assert.equal(caches.radialGradients.maxEntries, 32);
  assert.equal(caches.glyphMetrics.maxEntries, 256);
  assert.equal(caches.projectedPanelPaths.maxEntries, 64);

  const custom = createRendererResourceCaches({
    glyphMetrics: { capacity: 2 },
    radialGradients: { capacity: 1, maxBytes: 100 },
  });
  assert.equal(custom.glyphMetrics.maxEntries, 2);
  assert.equal(custom.radialGradients.maxEntries, 1);
  assert.equal(custom.radialGradients.maxBytes, 100);
  assert.equal(custom.projectedPanelPaths.maxEntries, 64);

  const gradientKey = resourceCacheKey.radialGradient(10, 20, 30);
  const gradient = { type: 'radial' };
  assert.equal(custom.radialGradients.getOrCreate(gradientKey, () => gradient), gradient);
  assert.equal(custom.radialGradients.getOrCreate(gradientKey, () => ({ type: 'new' })), gradient);

  const glyphKey = resourceCacheKey.glyphMetrics('A', 'Inter 16');
  const glyph = { width: 9.5, advance: 11 };
  custom.glyphMetrics.set(glyphKey, glyph, { bytes: 2 });
  custom.glyphMetrics.set('other', {}, 2);
  assert.equal(custom.glyphMetrics.get(glyphKey), glyph);
  assert.equal(custom.glyphMetrics.get('other') !== undefined, true);
  assert.equal(custom.glyphMetrics.get('missing'), undefined);

  const pathKey = resourceCacheKey.panelPath('p1', 640, 480, 12);
  const path = [{ x: 0, y: 0 }, { x: 640, y: 480 }];
  assert.equal(custom.projectedPanelPaths.getOrCreate(pathKey, () => path, 2), path);
  assert.equal(custom.projectedPanelPaths.getOrCreate(pathKey, () => []), path);

  // Each cache keeps independent size / hit-rate metrics.
  assert.equal(custom.radialGradients.size, 1);
  assert.equal(custom.glyphMetrics.size, 2);
  assert.equal(custom.projectedPanelPaths.size, 1);
  approx(custom.radialGradients.hitRate, 0.5, 1e-12);
  approx(custom.glyphMetrics.hitRate, 2 / 3, 1e-12);
  approx(custom.projectedPanelPaths.hitRate, 0.5, 1e-12);

  // Bounded eviction applies per cache.
  custom.radialGradients.set('another', { type: 'radial-2' });
  assert.equal(custom.radialGradients.size, 1);
  assert.equal(custom.radialGradients.has(gradientKey), false);
});

/* ── createRendererPerfTelemetry ──────────────────────────────────────────── */

test('telemetry empty snapshot has zeroed metrics and compact HUD', () => {
  const telemetry = createRendererPerfTelemetry();
  assert.equal(telemetry.capacity, 120);
  const snap = telemetry.snapshot();
  assert.deepEqual(snap, {
    fps: 0,
    p95Ms: 0,
    p99Ms: 0,
    frames: 0,
    skippedFrames: 0,
    totalFrames: 0,
    skipRate: 0,
    dpr: 1,
    cacheHitRate: 0,
    hud: '0.0fps p95 0.0ms p99 0.0ms dpr 1.00 skip 0 (0.0%) cache 0%',
  });
  assert.deepEqual(telemetry.getSnapshot(), snap);
  assert.equal(telemetry.hud, snap.hud);
  assert.equal(telemetry.fps, 0);
  assert.equal(telemetry.p95, 0);
  assert.equal(telemetry.p99, 0);
  assert.equal(telemetry.p95Ms, 0);
  assert.equal(telemetry.p99Ms, 0);
  assert.equal(telemetry.frames, 0);
  assert.equal(telemetry.skippedFrames, 0);
  assert.equal(telemetry.dpr, 1);
  assert.equal(telemetry.cacheHitRate, 0);

  // Tolerates junk options and invalid capacities.
  for (const options of [undefined, null, {}, { capacity: 0 }, { capacity: -3 }, { capacity: Number.NaN }]) {
    const t = createRendererPerfTelemetry(options);
    assert.equal(t.capacity, 120);
    assert.equal(t.snapshot().frames, 0);
  }
  assert.equal(createRendererPerfTelemetry({ capacity: 2.9 }).capacity, 2);
  assert.equal(createRendererPerfTelemetry({ sampleCapacity: 7 }).capacity, 7);
  assert.equal(createRendererPerfTelemetry({ dpr: 1.25 }).snapshot().dpr, 1.25);
  assert.equal(createRendererPerfTelemetry({ dpr: 'bad' }).snapshot().dpr, 1);
});

test('telemetry aggregates FPS, p95/p99 frame ms using nearest-rank quantiles', () => {
  const telemetry = createRendererPerfTelemetry({ capacity: 100 });
  // Two outliers recorded first; 98 steady 10 ms frames follow.
  assert.equal(telemetry.recordFrame(200), true);
  assert.equal(telemetry.recordFrame(300), true);
  for (let i = 0; i < 98; i += 1) assert.equal(telemetry.record(10), true);

  const snap = telemetry.snapshot();
  assert.equal(snap.frames, 100);
  approx(snap.fps, 100000 / 1480, 1e-12);
  assert.equal(snap.p95Ms, 10);
  assert.equal(snap.p99Ms, 200);
  assert.equal(snap.skippedFrames, 0);
  assert.equal(snap.totalFrames, 100);
  assert.equal(snap.skipRate, 0);
  assert.equal(telemetry.fps, snap.fps);
  assert.equal(telemetry.p95, 10);
  assert.equal(telemetry.p99, 200);
  assert.equal(telemetry.p95Ms, 10);
  assert.equal(telemetry.p99Ms, 200);

  // All-steady stream gives fps = 1000 / mean.
  const steady = createRendererPerfTelemetry({ capacity: 16 });
  for (let i = 0; i < 16; i += 1) assert.equal(steady.frame(i % 2 === 0 ? 1000 / 60 : 1000 / 120), true);
  approx(steady.fps, 1000 / ((1000 / 60 + 1000 / 120) / 2), 1e-9);
  assert.equal(steady.p95Ms, 1000 / 60);
  assert.equal(steady.p99Ms, 1000 / 60);

  // Nearest-rank p95/p99 on a full 100-frame window of 1..100 ms.
  const ramp = createRendererPerfTelemetry({ capacity: 100 });
  for (let ms = 1; ms <= 100; ms += 1) ramp.recordFrame(ms);
  const rampSnap = ramp.snapshot();
  approx(rampSnap.fps, 100000 / 5050, 1e-12);
  assert.equal(rampSnap.p95Ms, 95);
  assert.equal(rampSnap.p99Ms, 99);
});

test('telemetry ignores invalid frame samples and rolls its sample window', () => {
  const telemetry = createRendererPerfTelemetry({ capacity: 4 });
  for (const bad of [0, -16, Number.NaN, Number.POSITIVE_INFINITY, '16', null, undefined]) {
    assert.equal(telemetry.recordFrame(bad), false);
  }
  assert.equal(telemetry.frames, 0);
  assert.equal(telemetry.fps, 0);

  for (const dt of [10, 20, 30, 40]) assert.equal(telemetry.recordFrame(dt), true);
  approx(telemetry.fps, 4 * 1000 / 100, 1e-12);
  assert.equal(telemetry.p95Ms, 40);

  assert.equal(telemetry.recordFrame(50), true);
  assert.equal(telemetry.frames, 4);
  approx(telemetry.fps, 4000 / 140, 1e-12);
  const snap = telemetry.snapshot();
  assert.equal(snap.p95Ms, 50);
  assert.equal(snap.p99Ms, 50);
  assert.equal(snap.totalFrames, 4);
});

test('telemetry tracks skipped frames and skip rate', () => {
  const telemetry = createRendererPerfTelemetry({ capacity: 8 });
  for (let i = 0; i < 9; i += 1) telemetry.recordFrame(16);
  assert.equal(telemetry.frames, 8);

  assert.equal(telemetry.recordSkip(), 1); // default +1
  assert.equal(telemetry.recordSkip(2), 3);
  assert.equal(telemetry.skip(4), 7);
  for (const ignored of [0, -3, Number.NaN, 'bad']) assert.equal(telemetry.recordSkip(ignored), 7);

  const snap = telemetry.snapshot();
  assert.equal(snap.frames, 8);
  assert.equal(snap.skippedFrames, 7);
  assert.equal(snap.totalFrames, 15);
  approx(snap.skipRate, 7 / 15, 1e-12);
  assert.equal(telemetry.skippedFrames, 7);

  // Skips alone still produce a meaningful skip rate.
  const skipOnly = createRendererPerfTelemetry();
  skipOnly.recordSkip(3);
  const skipSnap = skipOnly.snapshot();
  assert.equal(skipSnap.frames, 0);
  assert.equal(skipSnap.skippedFrames, 3);
  assert.equal(skipSnap.totalFrames, 3);
  assert.equal(skipSnap.skipRate, 1);
  assert.equal(skipSnap.fps, 0);
});

test('telemetry reads live DPR and cache hit rate from overrides or attached sources', () => {
  const telemetry = createRendererPerfTelemetry({ capacity: 8, dpr: 1.25 });
  assert.equal(telemetry.snapshot().dpr, 1.25);

  telemetry.setDpr(1.5);
  assert.equal(telemetry.snapshot().dpr, 1.5);
  telemetry.setDpr({ dpr: 1.75 });
  assert.equal(telemetry.snapshot().dpr, 1.75);
  telemetry.setDpr(null);
  assert.equal(telemetry.snapshot().dpr, 1.25);

  const governor = new AdaptiveDprGovernor({ maxDpr: 1.5 });
  telemetry.attach({ governor });
  assert.equal(telemetry.governor, governor);
  assert.equal(telemetry.snapshot().dpr, 1.5);
  for (let i = 0; i < 6; i += 1) governor.record(20);
  assert.equal(governor.dpr, 1.375);
  assert.equal(telemetry.snapshot().dpr, 1.375);

  // Explicit override wins, clearing returns to the live governor.
  telemetry.setDpr(2);
  assert.equal(telemetry.snapshot().dpr, 2);
  telemetry.setDpr(undefined);
  assert.equal(telemetry.snapshot().dpr, 1.375);

  // attach() accepts the dprGovernor alias and null detaches.
  const other = new AdaptiveDprGovernor({ maxDpr: 1.25 });
  telemetry.attach({ dprGovernor: other });
  assert.equal(telemetry.snapshot().dpr, 1.25);
  telemetry.attach({ governor: null });
  assert.equal(telemetry.governor, null);
  assert.equal(telemetry.snapshot().dpr, 1.25); // falls back to options dpr

  // Cache hit rate: override, clamping, live cache, clear.
  telemetry.setCacheHitRate(0.75);
  assert.equal(telemetry.snapshot().cacheHitRate, 0.75);
  telemetry.setCacheHitRate(5);
  assert.equal(telemetry.snapshot().cacheHitRate, 1);
  telemetry.setCacheHitRate(-1);
  assert.equal(telemetry.snapshot().cacheHitRate, 0);
  telemetry.setCacheHitRate(null);

  const cache = new BoundedLruResourceCache(4);
  cache.set('a', 1);
  cache.get('a');
  cache.get('a');
  cache.get('miss');
  telemetry.attach({ cache });
  assert.equal(telemetry.cache, cache);
  approx(telemetry.snapshot().cacheHitRate, 2 / 3, 1e-12);
  telemetry.setCacheHitRate({ hitRate: 0.25 });
  assert.equal(telemetry.snapshot().cacheHitRate, 0.25);
  telemetry.setCacheHitRate(null);
  approx(telemetry.snapshot().cacheHitRate, 2 / 3, 1e-12);
  telemetry.attach({ cache: null });
  assert.equal(telemetry.snapshot().cacheHitRate, 0);
});

test('telemetry folds scheduler skipped frames into the snapshot', () => {
  const scheduler = new DirtyFrameScheduler();
  scheduler.evaluate({ yaw: 0, activeAnim: '' }); // initial draw
  scheduler.evaluate({ yaw: 0, activeAnim: '' }); // skip
  scheduler.evaluate({ yaw: 0, activeAnim: '' }); // skip
  assert.equal(scheduler.skipped, 2);

  const telemetry = createRendererPerfTelemetry({ capacity: 4, scheduler });
  assert.equal(telemetry.scheduler, scheduler);
  telemetry.recordFrame(16);
  telemetry.recordFrame(16);
  assert.equal(telemetry.snapshot().skippedFrames, 2);

  // Local skips are additive with scheduler skips; scheduler reset clears its part.
  telemetry.recordSkip(1);
  assert.equal(telemetry.snapshot().skippedFrames, 3);
  assert.equal(telemetry.snapshot().totalFrames, 5);
  approx(telemetry.snapshot().skipRate, 3 / 5, 1e-12);

  scheduler.reset();
  scheduler.evaluate({ yaw: 0 }); // initial draw, no skip
  assert.equal(telemetry.snapshot().skippedFrames, 1);

  telemetry.attach({ scheduler: null });
  assert.equal(telemetry.scheduler, null);
  assert.equal(telemetry.snapshot().skippedFrames, 1);
});

test('telemetry HUD string is compact and reflects the aggregated snapshot', () => {
  const telemetry = createRendererPerfTelemetry({ capacity: 30, dpr: 1.5 });
  for (let i = 0; i < 27; i += 1) telemetry.recordFrame(1000 / 60);
  telemetry.recordSkip(3);
  telemetry.setCacheHitRate(0.9333);
  // Reset dpr override behavior: snapshot dpr comes from options.dpr when no override.
  telemetry.setDpr(null);

  const snap = telemetry.snapshot();
  approx(snap.fps, 60, 1e-9);
  approx(snap.p95Ms, 1000 / 60, 1e-9);
  approx(snap.p99Ms, 1000 / 60, 1e-9);
  assert.equal(snap.dpr, 1.5);
  approx(snap.cacheHitRate, 0.9333, 1e-12);
  assert.equal(snap.skippedFrames, 3);
  assert.equal(snap.totalFrames, 30);
  approx(snap.skipRate, 0.1, 1e-12);
  assert.equal(snap.hud, '60.0fps p95 16.7ms p99 16.7ms dpr 1.50 skip 3 (10.0%) cache 93%');
  assert.equal(telemetry.hud, snap.hud);
});

test('telemetry reset clears samples and skips but keeps attached sources', () => {
  const governor = new AdaptiveDprGovernor({ maxDpr: 1.75 });
  const cache = new BoundedLruResourceCache(2);
  cache.set('a', 1);
  cache.get('a'); // hit rate 1
  const telemetry = createRendererPerfTelemetry({ capacity: 4, governor, cache });
  telemetry.recordFrame(16);
  telemetry.recordFrame(32);
  telemetry.recordSkip(2);
  telemetry.setDpr(1.25);
  telemetry.setCacheHitRate(0.4);

  const before = telemetry.snapshot();
  assert.equal(before.frames, 2);
  assert.equal(before.skippedFrames, 2);
  assert.equal(before.dpr, 1.25);

  assert.equal(telemetry.reset(), telemetry);
  const after = telemetry.snapshot();
  assert.equal(after.frames, 0);
  assert.equal(after.fps, 0);
  assert.equal(after.p95Ms, 0);
  assert.equal(after.p99Ms, 0);
  assert.equal(after.skippedFrames, 0);
  assert.equal(after.totalFrames, 0);
  assert.equal(after.skipRate, 0);
  // Overrides and attached sources survive a stats reset.
  assert.equal(after.dpr, 1.25);
  assert.equal(after.cacheHitRate, 0.4);
  assert.equal(telemetry.governor, governor);
  assert.equal(telemetry.cache, cache);

  telemetry.resetStats();
  assert.equal(telemetry.snapshot().frames, 0);
  // Fresh samples after reset work normally.
  assert.equal(telemetry.recordFrame(20), true);
  approx(telemetry.snapshot().fps, 50, 1e-12);
  assert.equal(telemetry.snapshot().p95Ms, 20);
});

test('telemetry integration: governor + dirty scheduler + LRU cache drive one HUD snapshot', () => {
  const governor = new AdaptiveDprGovernor({ maxDpr: 1.5 });
  const cache = new BoundedLruResourceCache(4);
  cache.set('grad', { id: 'grad' });
  cache.get('grad');
  cache.get('grad');
  cache.get('missing'); // 2 hits / 3 lookups

  const scheduler = new DirtyFrameScheduler();
  const scene = { yaw: 0.1, pitch: 0.05, dim: 0.4, panelCount: 3, activeAnim: '' };
  scheduler.evaluate(scene); // draw
  scheduler.evaluate(scene); // skip
  scheduler.evaluate(scene); // skip

  const telemetry = createRendererPerfTelemetry({
    capacity: 10,
    governor,
    cache,
    scheduler,
  });

  for (let i = 0; i < 10; i += 1) telemetry.recordFrame(16);
  let snap = telemetry.snapshot();
  approx(snap.fps, 62.5, 1e-12);
  assert.equal(snap.p95Ms, 16);
  assert.equal(snap.p99Ms, 16);
  assert.equal(snap.dpr, 1.5);
  approx(snap.cacheHitRate, 2 / 3, 1e-12);
  assert.equal(snap.frames, 10);
  assert.equal(snap.skippedFrames, 2);
  assert.equal(snap.totalFrames, 12);
  approx(snap.skipRate, 2 / 12, 1e-12);

  // Slow frames step the governor down; HUD follows immediately.
  for (let i = 0; i < 6; i += 1) governor.record(20);
  assert.equal(governor.dpr, 1.375);
  snap = telemetry.snapshot();
  assert.equal(snap.dpr, 1.375);
  assert.ok(snap.hud.includes('dpr 1.38'));

  // Animation wakes the scheduler: every frame draws, no new skips.
  const before = scheduler.skipped;
  for (let i = 0; i < 5; i += 1) scheduler.evaluate({ ...scene, activeAnim: 'pulse' });
  assert.equal(scheduler.skipped, before);
  assert.equal(telemetry.snapshot().skippedFrames, 2);
});
