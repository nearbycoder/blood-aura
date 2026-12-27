import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';

import {
  DEFAULT_HZ,
  DEFAULT_INSTANCES,
  DPR_MAX,
  DPR_MIN,
  DPR_STEP,
  HISTORY_CAPACITY,
  HZ_TIERS,
  MAX_INSTANCES,
  MIN_INSTANCES,
  PERF_LAB_CSS,
  PERF_LAB_STYLE_ID,
  PIPELINE_STAGES,
  SPIKE_DEFAULT_MS,
  STAGE_META,
  VERDICTS,
  computeFrameBudgetMs,
  createDprGovernor,
  ensurePerfLabStyles,
  escapeHtml,
  escapeSvgText,
  mountPerfProfilerLab,
  normalizeHz,
  normalizeInstanceCount,
  renderFlamebarSvg,
  renderSparklineSvg,
  simulateAdaptiveRecovery,
  simulatePipelineStages,
  stepDprGovernor,
} from '../site/js/perf-profiler-lab.js';

const JS_PATH = resolve('site/js/perf-profiler-lab.js');

/* ── Mock DOM helpers ───────────────────────────────────────────────────── */

function createMockElement(tagName = 'div', attrs = {}) {
  const listeners = new Map();
  const attributes = new Map(Object.entries(attrs));
  const classSet = new Set();
  return {
    tagName: String(tagName).toUpperCase(),
    id: attrs.id || '',
    textContent: '',
    innerHTML: '',
    value: attrs.value ?? '',
    checked: Boolean(attrs.checked),
    style: {},
    attributes,
    classList: {
      add: (name) => classSet.add(name),
      remove: (name) => classSet.delete(name),
      contains: (name) => classSet.has(name),
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(fn);
    },
    removeEventListener(type, fn) {
      listeners.get(type)?.delete(fn);
    },
    dispatch(type, event = {}) {
      const payload = { target: this, ...event };
      for (const fn of [...(listeners.get(type) || [])]) fn(payload);
    },
    listenerCount(type) {
      if (type === undefined) {
        let total = 0;
        for (const set of listeners.values()) total += set.size;
        return total;
      }
      return listeners.get(type)?.size || 0;
    },
    setAttribute(name, value) {
      attributes.set(name, String(value));
    },
    getAttribute(name) {
      return attributes.has(name) ? attributes.get(name) : null;
    },
  };
}

function createMockEnvironment() {
  const queryMap = new Map();
  const container = createMockElement('div');
  container.querySelector = (selector) => {
    if (!queryMap.has(selector)) {
      queryMap.set(selector, createMockElement('div'));
    }
    return queryMap.get(selector);
  };
  container.querySelectorAll = () => [];
  container.element = (selector) => container.querySelector(selector);

  const headChildren = [];
  const doc = {
    head: {
      children: headChildren,
      appendChild(el) {
        headChildren.push(el);
        return el;
      },
    },
    createElement(tag) {
      return createMockElement(tag);
    },
  };
  container.ownerDocument = doc;
  return { container, doc, headChildren };
}

/* ── 1. Module integrity & API ──────────────────────────────────────────── */

test('perf-profiler-lab module exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/perf-profiler-lab.js exists');
  const source = readFileSync(JS_PATH, 'utf8');
  assert.ok(source.length > 14000, `module is substantial (${source.length} bytes)`);
  assert.ok(statSync(JS_PATH).size > 100);
  assert.doesNotMatch(source, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
});

test('module exports the complete public API and constants', () => {
  for (const fn of [
    computeFrameBudgetMs,
    simulatePipelineStages,
    mountPerfProfilerLab,
    createDprGovernor,
    stepDprGovernor,
    simulateAdaptiveRecovery,
    renderFlamebarSvg,
    renderSparklineSvg,
    escapeSvgText,
    ensurePerfLabStyles,
    normalizeHz,
    normalizeInstanceCount,
  ]) {
    assert.equal(typeof fn, 'function');
  }
  assert.deepEqual([...HZ_TIERS], [72, 90, 120]);
  assert.equal(DEFAULT_HZ, 120);
  assert.equal(MIN_INSTANCES, 64);
  assert.equal(MAX_INSTANCES, 2048);
  assert.equal(DEFAULT_INSTANCES, 1024);
  assert.equal(SPIKE_DEFAULT_MS, 14);
  assert.equal(HISTORY_CAPACITY, 60);
  assert.equal(DPR_MAX, 1);
  assert.equal(DPR_MIN, 0.5);
  assert.equal(DPR_STEP, 0.125);
  assert.deepEqual([...PIPELINE_STAGES], [
    'posePredict',
    'wasmStep',
    'simdCull',
    'glassSort',
    'vulkanSubmit',
    'x1sWarp',
  ]);
  for (const stage of PIPELINE_STAGES) {
    assert.ok(STAGE_META[stage].label);
    assert.ok(STAGE_META[stage].color);
  }
  assert.equal(typeof PERF_LAB_CSS, 'string');
  assert.ok(PERF_LAB_CSS.includes('backdrop-filter'));
  assert.ok(PERF_LAB_CSS.includes('prefers-reduced-motion'));
  assert.equal(PERF_LAB_STYLE_ID, 'perf-profiler-lab-styles');
});

/* ── 2. Frame budget math ───────────────────────────────────────────────── */

test('computeFrameBudgetMs returns the 72/90/120 Hz refresh ladder', () => {
  assert.equal(computeFrameBudgetMs(120), 8.33);
  assert.equal(computeFrameBudgetMs(90), 11.11);
  assert.equal(computeFrameBudgetMs(72), 13.89);
  assert.equal(computeFrameBudgetMs('120'), 8.33);
  assert.equal(computeFrameBudgetMs(60), 16.67);
  assert.equal(computeFrameBudgetMs(0), 8.33);
  assert.equal(computeFrameBudgetMs(Number.NaN), 8.33);
  assert.equal(computeFrameBudgetMs(undefined), 8.33);
});

test('normalizeHz and normalizeInstanceCount clamp to supported ranges', () => {
  assert.equal(normalizeHz(120), 120);
  assert.equal(normalizeHz(90), 90);
  assert.equal(normalizeHz(72), 72);
  assert.equal(normalizeHz(100), 90);
  assert.equal(normalizeHz(144), 120);
  assert.equal(normalizeHz(30), 72);
  assert.equal(normalizeHz('bad'), 120);

  assert.equal(normalizeInstanceCount(64), 64);
  assert.equal(normalizeInstanceCount(2048), 2048);
  assert.equal(normalizeInstanceCount(1), 64);
  assert.equal(normalizeInstanceCount(999999), 2048);
  assert.equal(normalizeInstanceCount(1024.4), 1024);
  assert.equal(normalizeInstanceCount('bad'), 1024);
});

/* ── 3. Pipeline stage simulation ───────────────────────────────────────── */

test('simulatePipelineStages returns the full stage breakdown, headroom and verdict', () => {
  const result = simulatePipelineStages({
    hz: 120,
    instanceCount: 1024,
    foveated: true,
    simdEnabled: true,
    spikeMs: 0,
  });

  assert.equal(result.hz, 120);
  assert.equal(result.budgetMs, 8.33);
  assert.equal(result.frameBudgetMs, 8.33);
  assert.equal(result.instanceCount, 1024);
  assert.equal(result.simdEnabled, true);
  assert.equal(result.foveated, true);
  assert.equal(result.spikeMs, 0);
  assert.equal(result.spike, false);
  assert.equal(result.verdict, VERDICTS.LOCKED);
  assert.equal(result.overBudget, false);

  for (const stage of PIPELINE_STAGES) {
    assert.equal(typeof result[stage], 'number', `top-level ${stage}`);
    assert.equal(typeof result.stages[stage], 'number', `stages.${stage}`);
    assert.equal(result[stage], result.stages[stage]);
    assert.ok(result.stages[stage] > 0, `${stage} > 0`);
  }
  assert.equal(result.stages.x1sWarp, 3);

  const stageSum = PIPELINE_STAGES.reduce((sum, stage) => sum + result.stages[stage], 0);
  assert.ok(Math.abs(stageSum - result.totalMs) < 0.01);
  assert.ok(result.totalMs < result.budgetMs);
  assert.ok(result.headroomMs > 0);
  assert.ok(result.headroomPct > 15);
  assert.ok(
    Math.abs(result.headroomPct - ((result.budgetMs - result.totalMs) / result.budgetMs) * 100) < 0.5,
  );
});

test('SIMD 4-wide culler reduces only the cull stage and total frame time', () => {
  const scalar = simulatePipelineStages({
    hz: 120,
    instanceCount: 1024,
    simdEnabled: false,
    foveated: true,
    spikeMs: 0,
  });
  const simd = simulatePipelineStages({
    hz: 120,
    instanceCount: 1024,
    simdEnabled: true,
    foveated: true,
    spikeMs: 0,
  });

  assert.ok(simd.simdCull < scalar.simdCull, `${simd.simdCull} < ${scalar.simdCull}`);
  assert.ok(scalar.simdCull / simd.simdCull > 2.5, 'SIMD gives multi-wide speedup');
  assert.equal(simd.posePredict, scalar.posePredict);
  assert.equal(simd.wasmStep, scalar.wasmStep);
  assert.equal(simd.glassSort, scalar.glassSort);
  assert.equal(simd.vulkanSubmit, scalar.vulkanSubmit);
  assert.equal(simd.x1sWarp, scalar.x1sWarp);
  assert.ok(simd.totalMs < scalar.totalMs);
  assert.ok(simd.headroomPct > scalar.headroomPct);
});

test('foveated rendering cuts peripheral sort/submit/cull cost and total time', () => {
  const off = simulatePipelineStages({
    hz: 120,
    instanceCount: 1024,
    simdEnabled: true,
    foveated: false,
    spikeMs: 0,
  });
  const on = simulatePipelineStages({
    hz: 120,
    instanceCount: 1024,
    simdEnabled: true,
    foveated: true,
    spikeMs: 0,
  });

  assert.ok(on.glassSort < off.glassSort, `${on.glassSort} < ${off.glassSort}`);
  assert.ok(on.vulkanSubmit < off.vulkanSubmit, `${on.vulkanSubmit} < ${off.vulkanSubmit}`);
  assert.ok(on.simdCull < off.simdCull);
  assert.equal(on.posePredict, off.posePredict);
  assert.equal(on.wasmStep, off.wasmStep);
  assert.equal(on.x1sWarp, off.x1sWarp);
  assert.ok(on.totalMs < off.totalMs);
  assert.ok(on.headroomPct > off.headroomPct);
});

test('combined SIMD + foveation produces the largest savings and best verdict', () => {
  const bothOff = simulatePipelineStages({
    hz: 120,
    instanceCount: 1024,
    simdEnabled: false,
    foveated: false,
  });
  const bothOn = simulatePipelineStages({
    hz: 120,
    instanceCount: 1024,
    simdEnabled: true,
    foveated: true,
  });
  assert.ok(bothOn.totalMs < bothOff.totalMs);
  assert.ok(bothOn.headroomPct > bothOff.headroomPct + 10);
  assert.equal(bothOff.verdict, VERDICTS.TIGHT);
  assert.equal(bothOn.verdict, VERDICTS.LOCKED);
});

test('frame verdicts traverse LOCKED, TIGHT and DROPPED across tiers and instance load', () => {
  const maxOff120 = simulatePipelineStages({
    hz: 120,
    instanceCount: 2048,
    simdEnabled: false,
    foveated: false,
  });
  assert.equal(maxOff120.verdict, VERDICTS.DROPPED);
  assert.ok(maxOff120.overBudget);
  assert.ok(maxOff120.totalMs > maxOff120.budgetMs);
  assert.ok(maxOff120.headroomMs < 0);
  assert.ok(maxOff120.headroomPct < 0);

  const maxOn120 = simulatePipelineStages({
    hz: 120,
    instanceCount: 2048,
    simdEnabled: true,
    foveated: true,
  });
  assert.equal(maxOn120.verdict, VERDICTS.TIGHT);
  assert.ok(maxOn120.headroomPct >= 0 && maxOn120.headroomPct < 15);

  const maxOff90 = simulatePipelineStages({
    hz: 90,
    instanceCount: 2048,
    simdEnabled: false,
    foveated: false,
  });
  assert.equal(maxOff90.budgetMs, 11.11);
  assert.equal(maxOff90.verdict, VERDICTS.TIGHT);

  const maxOff72 = simulatePipelineStages({
    hz: 72,
    instanceCount: 2048,
    simdEnabled: false,
    foveated: false,
  });
  assert.equal(maxOff72.budgetMs, 13.89);
  assert.equal(maxOff72.verdict, VERDICTS.LOCKED);
});

test('instance count scales work and is clamped to 64..2048', () => {
  const low = simulatePipelineStages({ hz: 120, instanceCount: 64 });
  const high = simulatePipelineStages({ hz: 120, instanceCount: 2048 });
  assert.equal(low.instanceCount, 64);
  assert.equal(high.instanceCount, 2048);
  assert.ok(low.totalMs < high.totalMs);
  assert.ok(low.wasmStep < high.wasmStep);
  assert.ok(low.simdCull < high.simdCull);
  assert.ok(low.glassSort < high.glassSort);

  const clampedLow = simulatePipelineStages({ hz: 120, instanceCount: -500 });
  assert.equal(clampedLow.instanceCount, MIN_INSTANCES);
  const clampedHigh = simulatePipelineStages({ hz: 120, instanceCount: 99999 });
  assert.equal(clampedHigh.instanceCount, MAX_INSTANCES);
});

test('Inject 14ms GPU spike pushes the frame over budget and flags DROPPED', () => {
  const spike = simulatePipelineStages({
    hz: 120,
    instanceCount: 1024,
    foveated: true,
    simdEnabled: true,
    spikeMs: SPIKE_DEFAULT_MS,
  });
  const baseline = simulatePipelineStages({
    hz: 120,
    instanceCount: 1024,
    foveated: true,
    simdEnabled: true,
    spikeMs: 0,
  });

  assert.equal(spike.spike, true);
  assert.equal(spike.spikeMs, 14);
  assert.equal(spike.verdict, VERDICTS.DROPPED);
  assert.equal(spike.overBudget, true);
  assert.ok(spike.totalMs > spike.budgetMs);
  assert.ok(spike.totalMs > baseline.totalMs + 13.5);
  assert.ok(spike.vulkanSubmit > baseline.vulkanSubmit + 13.5);
  assert.ok(spike.headroomPct < 0);
});

test('optional DPR scaling shrinks GPU-bound stages without touching CPU/X1S stages', () => {
  const full = simulatePipelineStages({ hz: 120, instanceCount: 2048, dpr: 1 });
  const low = simulatePipelineStages({ hz: 120, instanceCount: 2048, dpr: 0.5 });
  assert.ok(low.simdCull < full.simdCull);
  assert.ok(low.glassSort < full.glassSort);
  assert.ok(low.vulkanSubmit < full.vulkanSubmit);
  assert.equal(low.posePredict, full.posePredict);
  assert.equal(low.wasmStep, full.wasmStep);
  assert.equal(low.x1sWarp, full.x1sWarp);
  assert.ok(low.totalMs < full.totalMs);
});

/* ── 4. Adaptive DPR Governor & spike recovery ──────────────────────────── */

test('Adaptive DPR Governor downshifts on dropped frames and recovers after fast frames', () => {
  let governor = createDprGovernor();
  assert.equal(governor.dpr, 1);
  assert.equal(governor.mode, 'LOCKED');

  const droppedFrame = { totalMs: 19.5, budgetMs: 8.33, verdict: VERDICTS.DROPPED };
  governor = stepDprGovernor(governor, droppedFrame);
  assert.equal(governor.dpr, 1 - DPR_STEP);
  assert.equal(governor.mode, 'DOWNSHIFT');
  assert.equal(governor.downshifts, 1);

  const lockedFrame = { totalMs: 5.6, budgetMs: 8.33, verdict: VERDICTS.LOCKED };
  governor = stepDprGovernor(governor, lockedFrame);
  assert.equal(governor.fastFrames, 1);
  assert.equal(governor.mode, 'RECOVERING');
  governor = stepDprGovernor(governor, lockedFrame);
  assert.equal(governor.fastFrames, 2);
  governor = stepDprGovernor(governor, lockedFrame);
  assert.equal(governor.dpr, 1);
  assert.equal(governor.mode, 'LOCKED');
  assert.equal(governor.upshifts, 1);

  // TIGHT frames reset the fast streak and hold DPR.
  const tight = stepDprGovernor(
    { ...governor, dpr: 0.875, fastFrames: 2, mode: 'RECOVERING' },
    { totalMs: 7.8, budgetMs: 8.33, verdict: VERDICTS.TIGHT },
  );
  assert.equal(tight.dpr, 0.875);
  assert.equal(tight.fastFrames, 0);
  assert.equal(tight.mode, 'TIGHT');

  // Repeated drops clamp at the DPR floor.
  let floorGov = createDprGovernor();
  for (let i = 0; i < 20; i += 1) floorGov = stepDprGovernor(floorGov, droppedFrame);
  assert.equal(floorGov.dpr, DPR_MIN);
  assert.equal(floorGov.mode, 'DROPPED');
});

test('simulateAdaptiveRecovery detects the 14ms spike, downshifts DPR and recovers', () => {
  const episode = simulateAdaptiveRecovery({
    hz: 120,
    instanceCount: 1024,
    foveated: true,
    simdEnabled: true,
    spikeMs: 14,
  });

  assert.ok(episode.frames.length >= 3);
  assert.equal(episode.frames[0].spike, true);
  assert.equal(episode.frames[0].verdict, VERDICTS.DROPPED);
  assert.equal(episode.frames[0].spikeMs, 14);
  assert.ok(episode.frames[0].totalMs > 18);

  // After the spike, every recovery frame returns under budget.
  for (const frame of episode.frames.slice(1)) {
    assert.notEqual(frame.verdict, VERDICTS.DROPPED);
    assert.equal(frame.spike, false);
  }
  assert.ok(episode.verdicts.includes(VERDICTS.DROPPED));
  assert.ok(episode.verdicts.includes(VERDICTS.LOCKED));
  assert.equal(episode.dprBefore, 1);
  assert.ok(episode.dprMin < episode.dprBefore);
  assert.ok(episode.dprMin >= DPR_MIN);
  assert.equal(episode.dprAfter, DPR_MAX);
  assert.equal(episode.recovered, true);
  assert.equal(episode.restored, true);
  assert.ok(episode.recoveryFrames >= 3);
  assert.equal(episode.final.verdict, VERDICTS.LOCKED);
  assert.equal(episode.final.dpr, DPR_MAX);
  assert.equal(episode.governor.mode, 'LOCKED');
  assert.equal(episode.frames.at(-1).verdict, VERDICTS.LOCKED);
});

test('simulateAdaptiveRecovery also handles a 14ms spike at 72 Hz', () => {
  const episode = simulateAdaptiveRecovery({
    hz: 72,
    instanceCount: 1024,
    foveated: true,
    simdEnabled: true,
    spikeMs: 14,
  });
  assert.equal(episode.spikeFrame.verdict, VERDICTS.DROPPED);
  assert.equal(episode.spikeFrame.hz, 72);
  assert.equal(episode.spikeFrame.budgetMs, 13.89);
  assert.equal(episode.recovered, true);
  assert.equal(episode.restored, true);
});

/* ── 5. SVG escaping & rendering ────────────────────────────────────────── */

test('escapeSvgText escapes XML-sensitive characters', () => {
  assert.equal(
    escapeSvgText(`<script>alert("x" & 'y')</script>`),
    '&lt;script&gt;alert(&quot;x&quot; &amp; &apos;y&apos;)&lt;/script&gt;',
  );
  assert.equal(escapeHtml('a < b > c'), 'a &lt; b &gt; c');
  assert.equal(escapeSvgText(null), '');
  assert.equal(escapeSvgText(undefined), '');
  assert.equal(escapeSvgText(42), '42');
});

test('renderFlamebarSvg draws all stage segments, budget marker and escapes labels', () => {
  const sim = simulatePipelineStages({ hz: 120, instanceCount: 1024 });
  const svg = renderFlamebarSvg(sim, { label: 'Flame <script>alert("pwn")</script>' });

  assert.ok(svg.startsWith('<svg'));
  assert.ok(svg.trim().endsWith('</svg>'));
  for (const stage of PIPELINE_STAGES) {
    assert.ok(svg.includes(`data-stage="${stage}"`), `segment for ${stage}`);
  }
  assert.ok(svg.includes('ppl-flame-seg'));
  assert.ok(svg.includes('stroke-dasharray'));
  assert.ok(svg.includes('aria-label="Flame &lt;script&gt;alert(&quot;pwn&quot;)&lt;/script&gt;'));
  assert.ok(!svg.includes('<script>'));
  assert.ok(!svg.includes('alert("pwn")'));
  assert.ok(!svg.includes('onerror='));
});

test('renderFlamebarSvg escapes malicious verdicts and handles over-budget frames', () => {
  const sim = simulatePipelineStages({
    hz: 120,
    instanceCount: 1024,
    spikeMs: 14,
  });
  const svg = renderFlamebarSvg(
    { ...sim, verdict: '<img src=x onerror=alert(1)>' },
    { label: `" onload="evil()` },
  );
  assert.ok(svg.includes('pwn') === false);
  assert.ok(svg.includes('&lt;img src=x onerror=alert(1)&gt;'));
  assert.ok(!svg.includes('<img'));
  assert.ok(svg.includes('&quot; onload=&quot;evil()'));
  assert.ok(svg.includes('rgba(255,92,122,0.16)'), 'over-budget highlight rendered');
  assert.ok(svg.includes('data-verdict="&lt;img'));
});

test('renderSparklineSvg plots the last 60 frames, spikes and escapes labels', () => {
  const history = [];
  for (let i = 0; i < 70; i += 1) {
    history.push({
      totalMs: i === 65 ? 22.5 : 5.6,
      verdict: i === 65 ? VERDICTS.DROPPED : VERDICTS.LOCKED,
      spike: i === 65,
    });
  }
  const svg = renderSparklineSvg(history, {
    budgetMs: 8.33,
    label: 'History <script>bad()</script>',
  });
  assert.ok(svg.startsWith('<svg'));
  assert.ok(svg.includes('ppl-spark-line'));
  assert.ok(svg.includes('ppl-spark-spike'));
  assert.ok(svg.includes('stroke-dasharray'));
  assert.ok(svg.includes('aria-label="History &lt;script&gt;bad()&lt;/script&gt;'));
  assert.ok(!svg.includes('<script>'));
  assert.ok(svg.includes('GPU spike'));
  assert.ok(svg.includes('-60f'));

  const empty = renderSparklineSvg([], { label: 'Empty' });
  assert.ok(empty.startsWith('<svg'));
  assert.ok(!empty.includes('ppl-spark-line'));
  assert.ok(empty.includes('aria-label="Empty"'));
});

/* ── 6. Mock-DOM mount, interactions & destroy ──────────────────────────── */

test('mountPerfProfilerLab renders the console and wires all controls', () => {
  const { container, headChildren } = createMockEnvironment();
  const controller = mountPerfProfilerLab(container);

  for (const method of [
    'setHz',
    'setInstances',
    'toggleSimd',
    'toggleFoveated',
    'injectSpike',
    'getState',
    'destroy',
  ]) {
    assert.equal(typeof controller[method], 'function', `${method} exists`);
  }

  assert.equal(headChildren.length, 1);
  assert.equal(headChildren[0].id, PERF_LAB_STYLE_ID);
  assert.equal(headChildren[0].textContent, PERF_LAB_CSS);
  assert.ok(container.innerHTML.includes('data-ppl-root'));
  assert.ok(container.innerHTML.includes('Inject 14ms GPU Spike'));
  assert.ok(container.innerHTML.includes('min="64" max="2048"'));
  assert.ok(container.innerHTML.includes('SIMD 4-Wide Culler'));
  assert.ok(container.innerHTML.includes('Foveated Rendering'));

  const state = controller.getState();
  assert.equal(state.hz, 120);
  assert.equal(state.instanceCount, 1024);
  assert.equal(state.simdEnabled, true);
  assert.equal(state.foveatedEnabled, true);
  assert.equal(state.verdict, VERDICTS.LOCKED);
  assert.equal(state.budgetMs, 8.33);
  assert.equal(state.history.length, HISTORY_CAPACITY);
  assert.equal(state.dpr, 1);

  // DOM readouts updated by initial render.
  assert.equal(container.element('[data-ppl-verdict]').textContent, 'LOCKED');
  assert.equal(container.element('[data-ppl-verdict]').getAttribute('data-verdict'), 'LOCKED');
  assert.equal(container.element('[data-ppl-total]').textContent, `${state.totalMs.toFixed(2)} / 8.33 ms`);
  assert.equal(container.element('[data-ppl-instances-readout]').textContent, '1024');
  assert.ok(container.element('[data-ppl-flamebar]').innerHTML.includes('<svg'));
  assert.ok(container.element('[data-ppl-sparkline]').innerHTML.includes('<svg'));
  assert.ok(container.element('[data-ppl-stage-value="simdCull"]').textContent.endsWith(' ms'));

  // DOM events drive controller state.
  const hzEl = container.element('[data-ppl-hz]');
  hzEl.value = '72';
  hzEl.dispatch('change', { target: hzEl });
  assert.equal(controller.getState().hz, 72);
  assert.equal(controller.getState().budgetMs, 13.89);

  const instancesEl = container.element('[data-ppl-instances]');
  instancesEl.value = '2048';
  instancesEl.dispatch('input', { target: instancesEl });
  assert.equal(controller.getState().instanceCount, 2048);

  hzEl.value = '120';
  hzEl.dispatch('change', { target: hzEl });
  assert.equal(controller.getState().hz, 120);
  assert.equal(controller.getState().budgetMs, 8.33);

  const simdEl = container.element('[data-ppl-simd]');
  simdEl.checked = false;
  simdEl.dispatch('change', { target: simdEl });
  assert.equal(controller.getState().simdEnabled, false);

  const foveatedEl = container.element('[data-ppl-foveated]');
  foveatedEl.checked = false;
  foveatedEl.dispatch('change', { target: foveatedEl });
  const heavy = controller.getState();
  assert.equal(heavy.foveatedEnabled, false);
  assert.equal(heavy.verdict, VERDICTS.DROPPED);

  // Restore the fast path before injecting the spike: 1024 instances at 120 Hz.
  simdEl.checked = true;
  simdEl.dispatch('change', { target: simdEl });
  foveatedEl.checked = true;
  foveatedEl.dispatch('change', { target: foveatedEl });
  instancesEl.value = '1024';
  instancesEl.dispatch('input', { target: instancesEl });
  assert.equal(controller.getState().verdict, VERDICTS.LOCKED);

  // Spike button triggers the adaptive recovery episode.
  const spikeEl = container.element('[data-ppl-spike]');
  spikeEl.dispatch('click', { target: spikeEl });
  const afterSpike = controller.getState();
  assert.equal(afterSpike.spikeCount, 1);
  assert.equal(afterSpike.spikeDetected, true);
  assert.ok(afterSpike.history.some((frame) => frame.spike === true));
  assert.ok(afterSpike.history.some((frame) => frame.verdict === VERDICTS.DROPPED));
  assert.ok(afterSpike.lastSpike);
  assert.equal(afterSpike.lastSpike.spikeMs, 14);
  assert.ok(afterSpike.recovery);
  assert.equal(afterSpike.recovery.recovered, true);
  assert.ok(afterSpike.recovery.dprMin < afterSpike.recovery.dprBefore);
  assert.ok(container.element('[data-ppl-spike-note]').textContent.includes('Spike 14.0 ms detected'));

  // Styles are only injected once even after a second mount.
  const second = createMockEnvironment();
  second.container.ownerDocument = container.ownerDocument;
  mountPerfProfilerLab(second.container);
  assert.equal(headChildren.length, 1);
});

test('controller setters normalize inputs and update rendered DOM', () => {
  const { container } = createMockEnvironment();
  const controller = mountPerfProfilerLab(container, {
    hz: 90,
    instanceCount: 512,
    simdEnabled: true,
    foveatedEnabled: false,
  });

  let state = controller.getState();
  assert.equal(state.hz, 90);
  assert.equal(state.instanceCount, 512);
  assert.equal(state.foveatedEnabled, false);

  controller.setHz(120);
  assert.equal(controller.getState().hz, 120);
  assert.equal(container.element('[data-ppl-hz]').value, '120');

  controller.setHz(144);
  assert.equal(controller.getState().hz, 120, '144 rounds to nearest supported tier');

  controller.setInstances(1);
  assert.equal(controller.getState().instanceCount, 64);
  assert.equal(container.element('[data-ppl-instances]').value, '64');
  assert.equal(container.element('[data-ppl-instances-readout]').textContent, '64');

  controller.setInstances(99999);
  assert.equal(controller.getState().instanceCount, 2048);

  state = controller.toggleSimd();
  assert.equal(controller.getState().simdEnabled, false);
  controller.toggleSimd(true);
  assert.equal(controller.getState().simdEnabled, true);
  controller.toggleSimd(false);
  assert.equal(controller.getState().simdEnabled, false);
  assert.equal(container.element('[data-ppl-simd]').checked, false);

  controller.toggleFoveated();
  assert.equal(controller.getState().foveatedEnabled, true);
  assert.equal(container.element('[data-ppl-foveated]').checked, true);

  const historyBefore = controller.getState().history.length;
  assert.equal(historyBefore, HISTORY_CAPACITY);
  for (let i = 0; i < 70; i += 1) controller.setInstances(100 + i);
  assert.equal(controller.getState().history.length, HISTORY_CAPACITY, 'history capped at 60 frames');
});

test('getState returns defensive copies and injectSpike shows DPR recovery', () => {
  const { container } = createMockEnvironment();
  const controller = mountPerfProfilerLab(container);

  const before = controller.getState();
  before.history[0].totalMs = 9999;
  before.stages.simdCull = 9999;
  before.governor.dpr = 0.1;
  const after = controller.getState();
  assert.notEqual(after.history[0].totalMs, 9999);
  assert.notEqual(after.stages.simdCull, 9999);
  assert.equal(after.governor.dpr, 1);

  controller.injectSpike();
  const spikeState = controller.getState();
  assert.equal(spikeState.lastSpike.verdict, VERDICTS.DROPPED);
  assert.ok(spikeState.lastSpike.totalMs > spikeState.budgetMs);
  assert.equal(spikeState.recovery.recovered, true);
  assert.equal(spikeState.recovery.restored, true);
  assert.equal(spikeState.recovery.dprBefore, 1);
  assert.ok(spikeState.recovery.dprMin < 1);
  assert.equal(spikeState.recovery.dprAfter, 1);
  assert.ok(spikeState.recovery.verdicts.includes(VERDICTS.DROPPED));
  assert.ok(spikeState.recovery.verdicts.includes(VERDICTS.LOCKED));
  assert.equal(spikeState.dpr, 1);
  assert.equal(spikeState.verdict, VERDICTS.LOCKED);

  // Custom spike magnitude is supported.
  controller.injectSpike(20);
  assert.equal(controller.getState().lastSpike.spikeMs, 20);
  assert.equal(controller.getState().spikeCount, 2);

  const sparkSvg = container.element('[data-ppl-sparkline]').innerHTML;
  assert.ok(sparkSvg.includes('ppl-spark-spike'));
});

test('destroy removes listeners, clears markup and makes mutators inert', () => {
  const { container } = createMockEnvironment();
  const controller = mountPerfProfilerLab(container);

  const elements = [
    '[data-ppl-hz]',
    '[data-ppl-instances]',
    '[data-ppl-simd]',
    '[data-ppl-foveated]',
    '[data-ppl-spike]',
  ].map((selector) => container.element(selector));

  for (const el of elements) {
    assert.ok(el.listenerCount() > 0, 'listener attached before destroy');
  }

  controller.destroy();
  for (const el of elements) {
    assert.equal(el.listenerCount(), 0, 'listener removed on destroy');
  }
  assert.equal(container.innerHTML, '');
  assert.equal(container.classList.contains('ppl-destroyed'), true);

  const frozen = controller.getState();
  controller.setHz(72);
  controller.setInstances(2048);
  controller.toggleSimd();
  controller.toggleFoveated();
  controller.injectSpike();
  const after = controller.getState();
  assert.equal(after.hz, frozen.hz);
  assert.equal(after.instanceCount, frozen.instanceCount);
  assert.equal(after.spikeCount, 0);

  assert.doesNotThrow(() => controller.destroy());
  assert.equal(controller.render(), null);
});

test('mounting on a missing or invalid container returns a safe no-op controller', () => {
  const controller = mountPerfProfilerLab(null);
  assert.equal(typeof controller.getState, 'function');
  assert.equal(controller.getState().hz, 120);
  assert.equal(controller.getState().history.length, HISTORY_CAPACITY);
  assert.doesNotThrow(() => controller.setHz(72));
  assert.doesNotThrow(() => controller.setInstances(2048));
  assert.doesNotThrow(() => controller.toggleSimd());
  assert.doesNotThrow(() => controller.toggleFoveated());
  assert.doesNotThrow(() => controller.injectSpike());
  assert.doesNotThrow(() => controller.destroy());
  assert.equal(controller.getState().hz, 120);

  const stringController = mountPerfProfilerLab('#does-not-exist');
  assert.equal(typeof stringController.getState, 'function');
  assert.doesNotThrow(() => stringController.destroy());
});
