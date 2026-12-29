// Focused regression tests for FrameTimeRing's sorted-cache maintenance.
// The governor reads p95 after every frame, so a full re-sort per sample is
// high-rate work; the ring should update its sorted scratch buffer in place
// once it has been built, and fall back to lazy sorting after reset.

import test from 'node:test';
import assert from 'node:assert/strict';

import {
  FrameTimeRing,
  AdaptiveQualityGovernor,
  JANK_THRESHOLD_MS,
} from '../site/js/perf-monitor.js';

const referenceQuantile = (values, fraction) => {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((a, b) => a - b);
  const index = Math.min(sorted.length - 1, Math.max(0, Math.ceil(fraction * sorted.length) - 1));
  return sorted[index];
};

const assertMatchesModel = (ring, values, jankThresholdMs = JANK_THRESHOLD_MS) => {
  const stats = ring.getStats();
  const sum = values.reduce((acc, value) => acc + value, 0);
  const jankCount = values.filter((value) => value > jankThresholdMs).length;
  assert.equal(stats.count, values.length);
  assert.equal(stats.capacity, ring.capacity);
  assert.ok(Math.abs(stats.mean - sum / values.length) < 1e-9);
  assert.ok(Math.abs(stats.fps - (values.length * 1000) / sum) < 1e-9);
  assert.ok(Math.abs(stats.p50 - referenceQuantile(values, 0.5)) < 1e-12);
  assert.ok(Math.abs(stats.p95 - referenceQuantile(values, 0.95)) < 1e-12);
  assert.ok(Math.abs(stats.p99 - referenceQuantile(values, 0.99)) < 1e-12);
  assert.ok(Math.abs(stats.jankRatio - jankCount / values.length) < 1e-12);
};

test('percentiles match a sorted window at every insertion, eviction and reset', () => {
  for (const capacity of [1, 2, 7, 120]) {
    const ring = new FrameTimeRing(capacity);
    const model = [];
    for (let i = 0; i < 1024; i += 1) {
      if (i === 517) {
        ring.reset();
        model.length = 0;
      }
      const dt = (i * 137 % 41) + 0.25;
      ring.record(dt);
      model.push(dt);
      if (model.length > capacity) model.shift();
      assertMatchesModel(ring, model);
    }
  }
});

test('recording only, including during cooldown, leaves the scratch buffer alone', () => {
  const ring = new FrameTimeRing(7);
  for (let i = 1; i <= ring.capacity; i += 1) ring.record(i);
  assert.equal(ring.p95, 7);
  const warm = ring._scratch.slice();
  for (let i = 1; i <= 100; i += 1) ring.record(10 * i);
  assert.deepEqual(ring._scratch, warm);
  assertMatchesModel(ring, [940, 950, 960, 970, 980, 990, 1000]);

  const governor = new AdaptiveQualityGovernor({ capacity: 30, minSamples: 5, cooldownMs: 1000 });
  for (let i = 0; i < 500; i += 1) governor.record(40);
  assert.ok(governor.adjustments > 1);
  assert.equal(governor.ring.p95, 40);
});

test('the governor reuses the sorted window while checking quality every frame', () => {
  const governor = new AdaptiveQualityGovernor({ capacity: 30, minSamples: 5 });
  const scratch = governor.ring._scratch;
  const sort = scratch.sort.bind(scratch);
  let sorts = 0;
  scratch.sort = () => {
    sorts += 1;
    return sort();
  };
  for (let i = 0; i < 500; i += 1) governor.record(13 + i % 6);
  assert.equal(governor.adjustments, 0);
  assert.equal(governor.ring.p95, 18);
  assert.equal(governor.ring._scratch, scratch);
  assert.equal(sorts, 1);
});
