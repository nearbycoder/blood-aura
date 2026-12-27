// Blood Aura — Perf Monitor test suite.
// Covers: syntax validity, zero-alloc FrameTimeRing stats, adaptive quality
// downgrade/upgrade hysteresis, cooldown, clamping, and headless monitor safety.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import createPerfMonitorDefault, {
  FrameTimeRing,
  AdaptiveQualityGovernor,
  createPerfMonitor,
  DEFAULT_RING_CAPACITY,
  JANK_THRESHOLD_MS,
  HIGH_P95_MS,
  LOW_P95_MS,
  QUALITY_LIMITS,
  DEFAULT_QUALITY,
  PERF_THRESHOLDS,
} from '../site/js/perf-monitor.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'perf-monitor.js');
const source = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, tolerance = 1e-6) => {
  assert.ok(
    Math.abs(actual - expected) <= tolerance,
    `expected ${actual} to be within ${tolerance} of ${expected}`,
  );
};

/* ── Syntax & exports ─────────────────────────────────────────────────────── */

test('perf-monitor.js passes node --check syntax validation', () => {
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || 'syntax check failed');
});

test('module exports the ring, governor, monitor factory, and constants', () => {
  assert.equal(typeof FrameTimeRing, 'function');
  assert.equal(typeof AdaptiveQualityGovernor, 'function');
  assert.equal(typeof createPerfMonitor, 'function');
  assert.equal(createPerfMonitorDefault, createPerfMonitor);
  assert.equal(DEFAULT_RING_CAPACITY, 120);
  assert.equal(JANK_THRESHOLD_MS, 25);
  assert.equal(HIGH_P95_MS, 18.5);
  assert.equal(LOW_P95_MS, 12);
  assert.equal(PERF_THRESHOLDS.highP95Ms, 18.5);
  assert.equal(PERF_THRESHOLDS.lowP95Ms, 12);
  assert.equal(DEFAULT_QUALITY.dprCap, 2);
  assert.equal(DEFAULT_QUALITY.particleScale, 1);
  assert.equal(DEFAULT_QUALITY.glowPasses, 2);
  assert.equal(DEFAULT_QUALITY.curveSegments, 24);
  assert.equal(QUALITY_LIMITS.dprCap.min, 1);
  assert.equal(QUALITY_LIMITS.dprCap.max, 2);
  assert.equal(QUALITY_LIMITS.particleScale.min, 0.25);
  assert.equal(QUALITY_LIMITS.glowPasses.max, 2);
  assert.equal(QUALITY_LIMITS.curveSegments.min, 8);
  assert.equal(QUALITY_LIMITS.curveSegments.max, 24);
});

test('module has no unguarded DOM lookups at import time', () => {
  assert.ok(!/^\s*(?:const|let|var)\s+\w+\s*=\s*document\./m.test(source));
  assert.ok(!/^\s*window\./m.test(source));
});

/* ── FrameTimeRing ────────────────────────────────────────────────────────── */

test('FrameTimeRing defaults to 120 samples backed by Float64Array', () => {
  const ring = new FrameTimeRing();
  assert.equal(ring.capacity, 120);
  assert.ok(ring._samples instanceof Float64Array);
  assert.equal(ring._samples.length, 120);
  assert.ok(ring._scratch instanceof Float64Array);
  assert.equal(ring.count, 0);
  assert.equal(ring.isEmpty, true);
  assert.equal(ring.fps, 0);
  assert.equal(ring.p50, 0);
  assert.equal(ring.p95, 0);
  assert.equal(ring.p99, 0);
  assert.equal(ring.jankRatio, 0);
});

test('FrameTimeRing rejects invalid capacities', () => {
  assert.throws(() => new FrameTimeRing(0), RangeError);
  assert.throws(() => new FrameTimeRing(-5), RangeError);
  assert.throws(() => new FrameTimeRing(Number.NaN), RangeError);
  assert.throws(() => new FrameTimeRing(Number.POSITIVE_INFINITY), RangeError);
});

test('FrameTimeRing computes fps and percentiles for steady 60 FPS frames', () => {
  const ring = new FrameTimeRing(120);
  const dt = 1000 / 60;
  for (let i = 0; i < 120; i += 1) assert.equal(ring.record(dt), true);

  assert.equal(ring.count, 120);
  approx(ring.fps, 60, 1e-6);
  approx(ring.mean, dt, 1e-9);
  approx(ring.p50, dt, 1e-9);
  approx(ring.p95, dt, 1e-9);
  approx(ring.p99, dt, 1e-9);
  assert.equal(ring.jankRatio, 0);
});

test('FrameTimeRing rolls over oldest samples without growing', () => {
  const ring = new FrameTimeRing(5);
  for (const dt of [10, 20, 30, 40, 50]) ring.record(dt);

  assert.equal(ring.count, 5);
  assert.deepEqual(ring.toArray(), [10, 20, 30, 40, 50]);
  approx(ring.p50, 30, 1e-9);
  approx(ring.p95, 50, 1e-9);

  ring.record(60);
  assert.equal(ring.count, 5);
  assert.equal(ring.capacity, 5);
  assert.deepEqual(ring.toArray(), [20, 30, 40, 50, 60]);
  approx(ring.fps, 25, 1e-9);
  approx(ring.p50, 40, 1e-9);
  approx(ring.p95, 60, 1e-9);
  approx(ring.p99, 60, 1e-9);
});

test('FrameTimeRing percentile order and jankRatio track slow frames', () => {
  const ring = new FrameTimeRing(10);
  for (let i = 0; i < 5; i += 1) ring.record(10);
  for (let i = 0; i < 5; i += 1) ring.record(50);

  assert.ok(ring.p50 <= ring.p95);
  assert.ok(ring.p95 <= ring.p99);
  approx(ring.p50, 10, 1e-9);
  approx(ring.p95, 50, 1e-9);
  approx(ring.p99, 50, 1e-9);
  assert.equal(ring.jankRatio, 0.5);

  // Rolling jank count stays accurate when slow frames are evicted.
  for (let i = 0; i < 5; i += 1) ring.record(16);
  assert.equal(ring.jankRatio, 0.5);
  for (let i = 0; i < 5; i += 1) ring.record(16);
  assert.equal(ring.jankRatio, 0);
  assert.ok(ring.p95 < JANK_THRESHOLD_MS);
});

test('FrameTimeRing ignores invalid samples and supports custom jank threshold', () => {
  const ring = new FrameTimeRing(4, 20);
  assert.equal(ring.record(0), false);
  assert.equal(ring.record(-4), false);
  assert.equal(ring.record(Number.NaN), false);
  assert.equal(ring.record(Number.POSITIVE_INFINITY), false);
  assert.equal(ring.record('16'), false);
  assert.equal(ring.count, 0);

  ring.record(20);
  ring.record(21);
  assert.equal(ring.jankRatio, 0.5);
});

test('FrameTimeRing record path reuses preallocated typed arrays', () => {
  const ring = new FrameTimeRing(16);
  const samples = ring._samples;
  const scratch = ring._scratch;
  for (let i = 0; i < 2000; i += 1) ring.record(16 + (i % 3));
  assert.equal(ring._samples, samples);
  assert.equal(ring._scratch, scratch);
  assert.equal(ring.count, 16);
});

test('FrameTimeRing reset clears all stats', () => {
  const ring = new FrameTimeRing(8);
  for (let i = 0; i < 8; i += 1) ring.record(40);
  assert.equal(ring.jankRatio, 1);
  ring.reset();
  assert.equal(ring.count, 0);
  assert.equal(ring.isEmpty, true);
  assert.equal(ring.fps, 0);
  assert.equal(ring.p95, 0);
  assert.equal(ring.jankRatio, 0);
  assert.deepEqual(ring.getStats(), {
    count: 0,
    capacity: 8,
    fps: 0,
    mean: 0,
    p50: 0,
    p95: 0,
    p99: 0,
    jankRatio: 0,
  });
});

/* ── AdaptiveQualityGovernor ──────────────────────────────────────────────── */

test('governor starts at full quality within bounds', () => {
  const governor = new AdaptiveQualityGovernor({ capacity: 20 });
  const quality = governor.getQuality();
  assert.deepEqual(quality, {
    dprCap: 2,
    particleScale: 1,
    glowPasses: 2,
    curveSegments: 24,
  });
  assert.deepEqual(governor.quality, quality);
  assert.equal(governor.cooldownRemainingMs, 0);
  assert.equal(governor.lastDirection, null);
});

test('governor holds quality steady on healthy and dead-band frame times', () => {
  const healthy = new AdaptiveQualityGovernor({ capacity: 30, minSamples: 10 });
  for (let i = 0; i < 60; i += 1) {
    assert.equal(healthy.record(16), null);
  }
  assert.equal(healthy.dprCap, 2);

  // 15 ms sits between low (12 ms) and high (18.5 ms): no change either way.
  const deadBand = new AdaptiveQualityGovernor({ capacity: 30, minSamples: 10, cooldownMs: 0 });
  for (let i = 0; i < 40; i += 1) {
    assert.equal(deadBand.record(15), null);
  }
  assert.equal(deadBand.dprCap, 2);
  assert.equal(deadBand.particleScale, 1);
  assert.equal(deadBand.glowPasses, 2);
  assert.equal(deadBand.curveSegments, 24);
});

test('governor downgrades when rolling p95 exceeds 18.5 ms', () => {
  const governor = new AdaptiveQualityGovernor({ capacity: 20, minSamples: 5, cooldownMs: 1000 });
  for (let i = 0; i < 4; i += 1) {
    assert.equal(governor.record(40), null);
  }
  assert.equal(governor.dprCap, 2);

  assert.equal(governor.record(40), 'downgrade');
  assert.ok(governor.dprCap < 2);
  assert.ok(governor.particleScale < 1);
  assert.equal(governor.glowPasses, 1);
  assert.ok(governor.curveSegments < 24);
  assert.equal(governor.lastDirection, 'downgrade');
  assert.equal(governor.adjustments, 1);

  // Values stay inside bounds.
  for (const [key, limit] of Object.entries(QUALITY_LIMITS)) {
    assert.ok(governor[key] >= limit.min && governor[key] <= limit.max, `${key} out of bounds`);
  }
});

test('governor thresholds are strict: 18.5 ms holds, 18.51 ms downgrades', () => {
  const atThreshold = new AdaptiveQualityGovernor({ capacity: 20, minSamples: 5, cooldownMs: 0 });
  for (let i = 0; i < 5; i += 1) assert.equal(atThreshold.record(18.5), null);
  assert.equal(atThreshold.dprCap, 2);
  assert.equal(atThreshold.adjustments, 0);

  const overThreshold = new AdaptiveQualityGovernor({ capacity: 20, minSamples: 5, cooldownMs: 0 });
  let direction = null;
  for (let i = 0; i < 5; i += 1) direction = overThreshold.record(18.51);
  assert.equal(direction, 'downgrade');
  assert.ok(overThreshold.dprCap < 2);
});

test('governor upgrades only when rolling p95 drops below 12 ms', () => {
  const lowered = {
    capacity: 20,
    minSamples: 5,
    cooldownMs: 0,
    dprCap: 1.5,
    particleScale: 0.75,
    glowPasses: 1,
    curveSegments: 16,
  };

  const atThreshold = new AdaptiveQualityGovernor(lowered);
  for (let i = 0; i < 5; i += 1) assert.equal(atThreshold.record(12), null);
  assert.equal(atThreshold.dprCap, 1.5);
  assert.equal(atThreshold.glowPasses, 1);
  assert.equal(atThreshold.adjustments, 0);

  const belowThreshold = new AdaptiveQualityGovernor(lowered);
  let direction = null;
  for (let i = 0; i < 5; i += 1) direction = belowThreshold.record(11.99);
  assert.equal(direction, 'upgrade');
  assert.ok(belowThreshold.dprCap > 1.5);
  assert.ok(belowThreshold.particleScale > 0.75);
  assert.equal(belowThreshold.glowPasses, 2);
  assert.ok(belowThreshold.curveSegments > 16);
});

test('governor enforces cooldown between adjustments', () => {
  const governor = new AdaptiveQualityGovernor({ capacity: 120, minSamples: 10, cooldownMs: 1000 });
  for (let i = 0; i < 10; i += 1) governor.record(40);
  assert.equal(governor.adjustments, 1);
  assert.equal(governor.dprCap, 1.875);
  assert.equal(governor.cooldownRemainingMs, 1000);

  // 24 more slow frames = 960 ms: still inside cooldown.
  for (let i = 0; i < 24; i += 1) {
    assert.equal(governor.record(40), null);
  }
  assert.equal(governor.adjustments, 1);
  assert.equal(governor.dprCap, 1.875);
  assert.equal(governor.cooldownRemainingMs, 40);

  // 25th frame crosses the cooldown boundary and downgrades again.
  assert.equal(governor.record(40), 'downgrade');
  assert.equal(governor.adjustments, 2);
  assert.equal(governor.dprCap, 1.75);
  assert.equal(governor.cooldownRemainingMs, 1000);
});

test('governor recovers after slow frames age out and cooldown expires', () => {
  const governor = new AdaptiveQualityGovernor({ capacity: 20, minSamples: 5, cooldownMs: 1000 });
  for (let i = 0; i < 5; i += 1) governor.record(40);
  assert.equal(governor.adjustments, 1);
  assert.equal(governor.dprCap, 1.875);

  // 20 fast frames age out all slow samples, but cooldown still has 840 ms left.
  for (let i = 0; i < 20; i += 1) assert.equal(governor.record(8), null);
  assert.equal(governor.ring.p95, 8);
  assert.equal(governor.cooldownRemainingMs, 840);
  assert.equal(governor.dprCap, 1.875);

  // 104 more fast frames = 832 ms: still 8 ms of cooldown remaining.
  for (let i = 0; i < 104; i += 1) assert.equal(governor.record(8), null);
  assert.equal(governor.cooldownRemainingMs, 8);
  assert.equal(governor.adjustments, 1);

  // Final fast frame expires cooldown and triggers the upgrade.
  assert.equal(governor.record(8), 'upgrade');
  assert.equal(governor.adjustments, 2);
  assert.equal(governor.dprCap, 2);
  assert.equal(governor.glowPasses, 2);
});

test('governor clamps at minimum and maximum bounds through repeated steps', () => {
  const governor = new AdaptiveQualityGovernor({ capacity: 10 });

  let changed = true;
  let steps = 0;
  while (changed && steps < 100) {
    changed = governor.downgrade();
    steps += 1;
  }
  assert.equal(changed, false);
  assert.ok(steps < 100);
  assert.equal(governor.dprCap, 1);
  assert.equal(governor.particleScale, 0.25);
  assert.equal(governor.glowPasses, 1);
  assert.equal(governor.curveSegments, 8);
  assert.equal(governor.downgrade(), false);

  changed = true;
  steps = 0;
  while (changed && steps < 100) {
    changed = governor.upgrade();
    steps += 1;
  }
  assert.equal(changed, false);
  assert.ok(steps < 100);
  assert.equal(governor.dprCap, 2);
  assert.equal(governor.particleScale, 1);
  assert.equal(governor.glowPasses, 2);
  assert.equal(governor.curveSegments, 24);
  assert.equal(governor.upgrade(), false);
});

test('governor clamps out-of-range injected values', () => {
  const governor = new AdaptiveQualityGovernor({ capacity: 10 });
  governor.dprCap = 99;
  governor.particleScale = -3;
  governor.glowPasses = 9;
  governor.curveSegments = 1000;
  governor.clamp();
  assert.equal(governor.dprCap, 2);
  assert.equal(governor.particleScale, 0.25);
  assert.equal(governor.glowPasses, 2);
  assert.equal(governor.curveSegments, 24);

  governor.setQuality({ dprCap: 0.2, particleScale: 5, glowPasses: 0, curveSegments: 1 });
  assert.deepEqual(governor.getQuality(), {
    dprCap: 1,
    particleScale: 1,
    glowPasses: 1,
    curveSegments: 8,
  });
});

test('governor emits onChange callbacks and resets to initial quality', () => {
  const events = [];
  const governor = new AdaptiveQualityGovernor({
    capacity: 20,
    minSamples: 5,
    cooldownMs: 1000,
    onChange: (quality, direction) => events.push({ quality, direction }),
  });

  for (let i = 0; i < 5; i += 1) governor.record(40);
  assert.equal(events.length, 1);
  assert.equal(events[0].direction, 'downgrade');
  assert.equal(events[0].quality.dprCap, 1.875);

  governor.reset();
  assert.equal(governor.ring.count, 0);
  assert.equal(governor.adjustments, 0);
  assert.equal(governor.lastDirection, null);
  assert.deepEqual(governor.getQuality(), DEFAULT_QUALITY);
});

test('governor accepts a shared FrameTimeRing instance', () => {
  const ring = new FrameTimeRing(20);
  const governor = new AdaptiveQualityGovernor({ ring, minSamples: 5, cooldownMs: 1000 });
  assert.equal(governor.ring, ring);
  for (let i = 0; i < 5; i += 1) governor.record(40);
  assert.equal(ring.count, 5);
  assert.equal(governor.adjustments, 1);
});

/* ── createPerfMonitor ────────────────────────────────────────────────────── */

test('createPerfMonitor returns a headless-safe monitor with stats and quality', () => {
  const monitor = createPerfMonitor({
    capacity: 30,
    minSamples: 5,
    cooldownMs: 500,
  });

  assert.ok(monitor.ring instanceof FrameTimeRing);
  assert.ok(monitor.governor instanceof AdaptiveQualityGovernor);
  assert.equal(monitor.running, false);
  assert.equal(monitor.start(), false);
  assert.equal(monitor.stop(), false);

  for (let i = 0; i < 10; i += 1) monitor.record(40);
  const snap = monitor.snapshot();
  assert.equal(snap.count, 10);
  assert.equal(snap.frames, 10);
  assert.equal(snap.capacity, 30);
  assert.equal(snap.fps, 25);
  assert.equal(snap.p50, 40);
  assert.equal(snap.p95, 40);
  assert.equal(snap.p99, 40);
  assert.equal(snap.jankRatio, 1);
  assert.equal(snap.adjustments, 1);
  assert.equal(snap.dprCap, 1.875);
  assert.equal(snap.particleScale, 0.875);
  assert.equal(snap.glowPasses, 1);
  assert.equal(snap.curveSegments, 22);
  assert.equal(monitor.fps, 25);
  assert.equal(monitor.p95, 40);
  assert.equal(monitor.dprCap, 1.875);
  assert.equal(monitor.count, 10);
  assert.deepEqual(monitor.getQuality(), monitor.governor.getQuality());
  assert.deepEqual(monitor.getStats(), monitor.ring.getStats());
});

test('createPerfMonitor tolerates missing or null options', () => {
  const a = createPerfMonitor();
  const b = createPerfMonitor(null);
  assert.equal(a.ring.capacity, DEFAULT_RING_CAPACITY);
  assert.equal(b.ring.capacity, DEFAULT_RING_CAPACITY);
  assert.equal(a.dprCap, 2);
  assert.equal(a.record(16.6), null);
  assert.equal(a.count, 1);
  assert.equal(a.record(-1), null);
  assert.equal(a.count, 1);
});

test('createPerfMonitor supports onChange and nested governor options', () => {
  const changes = [];
  const monitor = createPerfMonitor({
    capacity: 20,
    minSamples: 5,
    governor: { cooldownMs: 1000 },
    onQualityChange: (quality, direction) => changes.push({ quality, direction }),
  });

  for (let i = 0; i < 5; i += 1) monitor.record(40);
  assert.equal(changes.length, 1);
  assert.equal(changes[0].direction, 'downgrade');
  assert.equal(changes[0].quality.dprCap, 1.875);
});

test('monitor effectiveDpr respects adaptive cap and devicePixelRatio', () => {
  const monitor = createPerfMonitor({ window: { devicePixelRatio: 1.75 } });
  assert.equal(monitor.effectiveDpr(), 1.75);
  assert.equal(monitor.effectiveDpr(3), 2);
  assert.equal(monitor.effectiveDpr(1.25), 1.25);

  monitor.governor.setQuality({ dprCap: 1.25 });
  assert.equal(monitor.effectiveDpr(3), 1.25);
  assert.equal(monitor.effectiveDpr(), 1.25);
  assert.equal(monitor.effectiveDpr(0), 1);
  assert.equal(monitor.effectiveDpr(Number.NaN), 1);
});

test('monitor reset clears samples and restores quality', () => {
  const monitor = createPerfMonitor({ capacity: 20, minSamples: 5, cooldownMs: 1000 });
  for (let i = 0; i < 5; i += 1) monitor.record(40);
  assert.equal(monitor.dprCap, 1.875);

  monitor.reset();
  assert.equal(monitor.count, 0);
  assert.equal(monitor.dprCap, 2);
  assert.equal(monitor.particleScale, 1);
  assert.equal(monitor.glowPasses, 2);
  assert.equal(monitor.curveSegments, 24);
});

test('monitor rAF loop records frame deltas, skips stalls, and stops cleanly', () => {
  const pending = new Map();
  let nextId = 1;
  const requestAnimationFrame = (cb) => {
    const id = nextId;
    nextId += 1;
    pending.set(id, cb);
    return id;
  };
  const cancelAnimationFrame = (id) => pending.delete(id);

  const monitor = createPerfMonitor({
    capacity: 30,
    minSamples: 1000,
    requestAnimationFrame,
    cancelAnimationFrame,
    maxFrameMs: 250,
  });

  const runFrame = (timestamp) => {
    const entry = pending.entries().next().value;
    assert.ok(entry, 'expected a queued animation frame');
    const [id, cb] = entry;
    pending.delete(id);
    cb(timestamp);
  };

  assert.equal(monitor.start(), true);
  assert.equal(monitor.running, true);
  assert.equal(monitor.start(), true);
  assert.equal(pending.size, 1);

  runFrame(1000); // first timestamp establishes baseline, nothing recorded
  assert.equal(monitor.count, 0);

  runFrame(1016); // +16 ms
  assert.equal(monitor.count, 1);
  approx(monitor.p95, 16, 1e-9);

  runFrame(1032); // +16 ms
  assert.equal(monitor.count, 2);
  assert.equal(monitor.fps, 62.5);

  runFrame(5000); // 3968 ms stall (tab resume) is ignored
  assert.equal(monitor.count, 2);

  runFrame(5016); // baseline reset to stall timestamp; next 16 ms delta records
  assert.equal(monitor.count, 3);
  approx(monitor.p95, 16, 1e-9);

  assert.equal(monitor.stop(), true);
  assert.equal(monitor.running, false);
  assert.equal(pending.size, 0);

  // Restarting works after a clean stop, and destroy permanently disables start.
  assert.equal(monitor.start(), true);
  monitor.destroy();
  assert.equal(monitor.destroyed, true);
  assert.equal(monitor.running, false);
  assert.equal(monitor.start(), false);
  assert.equal(monitor.record(16), null);
});

test('monitor autoStart only activates when a scheduler exists', () => {
  const pending = new Map();
  let nextId = 1;
  const monitor = createPerfMonitor({
    autoStart: true,
    requestAnimationFrame: (cb) => {
      const id = nextId++;
      pending.set(id, cb);
      return id;
    },
    cancelAnimationFrame: (id) => pending.delete(id),
  });
  assert.equal(monitor.running, true);
  assert.equal(pending.size, 1);
  monitor.destroy();
  assert.equal(monitor.running, false);
  assert.equal(pending.size, 0);

  const headless = createPerfMonitor({ autoStart: true });
  assert.equal(headless.running, false);
});
