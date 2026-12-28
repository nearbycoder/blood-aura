// Blood Aura — 120 Hz Performance Profiler Lab.
// Zero-dependency ES module. Pure frame-budget + pipeline-stage simulators,
// Adaptive DPR Governor recovery, and an interactive obsidian-glass telemetry mount.
//
// Mirrors the Wave 13 performance stack:
//   • 120 Hz Frame Pacer budgets: 120 Hz = 8.33 ms, 90 Hz = 11.11 ms, 72 Hz = 13.89 ms
//   • C++20 4-Wide SIMD Culler (bxr_simd_culler.hpp) — NEON float32x4 batch culling
//   • Radix Glass Sorter (xr_glass_sorter.hpp) — LSD radix sort of additive glass keys
//   • Foveated Rendering — 20° full-quality foveal cone, peripheral resolution/LOD trim
//   • X1S async reprojection/warp window (~3 ms motion-to-photon)
//   • WebXR Adaptive DPR Governor — downshift on dropped/spiked frames, gradual recovery

/* ── Constants ──────────────────────────────────────────────────────────── */

export const HZ_TIERS = Object.freeze([72, 90, 120]);
export const DEFAULT_HZ = 120;

export const HZ_TIER_LABELS = Object.freeze({
  72: '72 Hz · Power Saver',
  90: '90 Hz · Command Center',
  120: '120 Hz · Hyper Gaming',
});

export const MIN_INSTANCES = 64;
export const MAX_INSTANCES = 2048;
export const DEFAULT_INSTANCES = 1024;
export const INSTANCE_STEP = 64;

export const PIPELINE_STAGES = Object.freeze([
  'posePredict',
  'wasmStep',
  'simdCull',
  'glassSort',
  'vulkanSubmit',
  'x1sWarp',
]);

export const STAGE_META = Object.freeze({
  posePredict: Object.freeze({
    label: 'Pose Predict',
    short: 'POSE',
    color: '#7aa2ff',
    detail: '3 ms X1S constant-velocity extrapolation',
  }),
  wasmStep: Object.freeze({
    label: 'WASM Step',
    short: 'WASM',
    color: '#b388ff',
    detail: 'Blood 0.0.25 bxr_frame world tick',
  }),
  simdCull: Object.freeze({
    label: 'SIMD Cull',
    short: 'CULL',
    color: '#3fc8ff',
    detail: 'C++20 4-wide dual-eye frustum + LOD',
  }),
  glassSort: Object.freeze({
    label: 'Radix Glass Sort',
    short: 'SORT',
    color: '#ff5c7a',
    detail: 'LSD radix sort of 64-bit additive keys',
  }),
  vulkanSubmit: Object.freeze({
    label: 'Vulkan Submit',
    short: 'VK',
    color: '#ffd166',
    detail: 'Staging ring + OpenXR multilayer submit',
  }),
  x1sWarp: Object.freeze({
    label: 'X1S Warp',
    short: 'X1S',
    color: '#6bffb0',
    detail: 'Async reprojection / panel scanout window',
  }),
});

export const SPIKE_DEFAULT_MS = 14;
export const TIGHT_HEADROOM_PCT = 15;
export const HISTORY_CAPACITY = 60;

export const DPR_MAX = 1;
export const DPR_MIN = 0.5;
export const DPR_STEP = 0.125;
export const RECOVERY_FAST_FRAMES = 3;
export const MAX_RECOVERY_FRAMES = 12;

// X1S stabilization / async warp window (ms). Fixed physical cost per frame.
export const X1S_WARP_MS = 3.0;

export const VERDICTS = Object.freeze({
  LOCKED: 'LOCKED',
  TIGHT: 'TIGHT',
  DROPPED: 'DROPPED',
});

/* ── Small helpers ──────────────────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

const finiteOr = (value, fallback) => {
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value);
    if (Number.isFinite(parsed)) return parsed;
  }
  return fallback;
};

const positiveOr = (value, fallback) => {
  const n = finiteOr(value, fallback);
  return n > 0 ? n : fallback;
};

const roundTo = (value, places = 2) => {
  const factor = 10 ** places;
  return Math.round((value + Number.EPSILON) * factor) / factor;
};

/** Escapes text for inclusion in SVG / HTML text nodes and attributes. */
export function escapeSvgText(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => {
    switch (ch) {
      case '&': return '&amp;';
      case '<': return '&lt;';
      case '>': return '&gt;';
      case '"': return '&quot;';
      case "'": return '&apos;';
      default: return ch;
    }
  });
}

export const escapeHtml = escapeSvgText;

/* ── Frame budget & input normalization ─────────────────────────────────── */

/**
 * Returns the refresh interval in milliseconds for a panel refresh rate.
 * 120 Hz -> 8.33 ms, 90 Hz -> 11.11 ms, 72 Hz -> 13.89 ms.
 */
export function computeFrameBudgetMs(hz) {
  const rate = positiveOr(hz, DEFAULT_HZ);
  return roundTo(1000 / rate, 2);
}

/** Clamps an arbitrary refresh rate to the supported 72 / 90 / 120 Hz ladder. */
export function normalizeHz(hz) {
  const rate = positiveOr(hz, DEFAULT_HZ);
  if (HZ_TIERS.includes(rate)) return rate;
  let best = DEFAULT_HZ;
  let bestDelta = Infinity;
  for (const tier of HZ_TIERS) {
    const delta = Math.abs(tier - rate);
    if (delta < bestDelta) {
      bestDelta = delta;
      best = tier;
    }
  }
  return best;
}

/** Clamps an instance count into the 64..2,048 showcase range. */
export function normalizeInstanceCount(instanceCount) {
  return clamp(
    Math.round(finiteOr(instanceCount, DEFAULT_INSTANCES)),
    MIN_INSTANCES,
    MAX_INSTANCES,
  );
}

/* ── Pipeline stage simulator ───────────────────────────────────────────── */

/**
 * Simulates the per-frame stage breakdown for the Wave 13 pipeline.
 *
 * @param {object} [input]
 * @param {number} [input.hz=120] Panel refresh rate (72 / 90 / 120 typical).
 * @param {number} [input.instanceCount=1024] Scene instance count (64..2048).
 * @param {boolean} [input.foveated=true] Foveated rendering enabled.
 * @param {boolean} [input.simdEnabled=true] 4-wide SIMD culler enabled.
 * @param {number} [input.spikeMs=0] Extra GPU stall injected into Vulkan submit.
 * @param {number} [input.dpr=1] Adaptive DPR scale applied to GPU-bound stages.
 * @returns {object} Per-stage ms, headroom, and LOCKED / TIGHT / DROPPED verdict.
 */
export function simulatePipelineStages(input = {}) {
  const opts = input && typeof input === 'object' ? input : {};
  const hz = positiveOr(opts.hz, DEFAULT_HZ);
  const budgetMs = computeFrameBudgetMs(hz);
  const instanceCount = normalizeInstanceCount(opts.instanceCount);
  const simdEnabled = Boolean(opts.simdEnabled ?? true);
  const foveated = Boolean(opts.foveated ?? true);
  const spikeMs = Math.max(0, finiteOr(opts.spikeMs, 0));
  const dpr = clamp(finiteOr(opts.dpr, DPR_MAX), DPR_MIN, DPR_MAX);
  const scale = instanceCount / 1024;

  // CPU-side stages (not affected by DPR scaling).
  const posePredict = 0.16 + 0.02 * scale;
  const wasmStep = 0.55 + 0.72 * scale;

  // GPU-bound stages. SIMD cuts culling ~3.6x; foveation trims peripheral
  // glass/cull work and fill-bound submission; DPR scales resolution-bound work.
  const cullBase = 1.15 * scale;
  const simdFactor = simdEnabled ? 1 / 3.6 : 1;
  const foveatedCullFactor = foveated ? 0.72 : 1;
  const simdCull = cullBase * simdFactor * foveatedCullFactor * dpr;

  const glassSort = 0.68 * scale * (foveated ? 0.52 : 1) * dpr;
  const vulkanSubmitBase = (0.78 + 0.42 * scale) * (foveated ? 0.48 : 1);
  const vulkanSubmit = vulkanSubmitBase * dpr + spikeMs;

  const x1sWarp = X1S_WARP_MS;

  const rawStages = {
    posePredict,
    wasmStep,
    simdCull,
    glassSort,
    vulkanSubmit,
    x1sWarp,
  };

  const stages = {};
  for (const stage of PIPELINE_STAGES) {
    stages[stage] = roundTo(rawStages[stage], 3);
  }

  const rawTotal = PIPELINE_STAGES.reduce((sum, stage) => sum + rawStages[stage], 0);
  const totalMs = roundTo(rawTotal, 3);
  const headroomMs = roundTo(budgetMs - rawTotal, 3);
  const headroomPct = roundTo(((budgetMs - rawTotal) / budgetMs) * 100, 2);

  let verdict;
  if (rawTotal > budgetMs) verdict = VERDICTS.DROPPED;
  else if (headroomPct < TIGHT_HEADROOM_PCT) verdict = VERDICTS.TIGHT;
  else verdict = VERDICTS.LOCKED;

  return {
    hz,
    budgetMs,
    frameBudgetMs: budgetMs,
    instanceCount,
    simdEnabled,
    foveated,
    spikeMs,
    dpr,
    stages,
    ...stages,
    totalMs,
    headroomMs,
    headroomPct,
    verdict,
    overBudget: rawTotal > budgetMs,
    spike: spikeMs > 0,
    tightHeadroomPct: TIGHT_HEADROOM_PCT,
  };
}

/* ── Adaptive DPR Governor ──────────────────────────────────────────────── */

/** Creates an Adaptive DPR Governor state object at full resolution. */
export function createDprGovernor(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const maxDpr = clamp(positiveOr(opts.maxDpr, DPR_MAX), DPR_MIN, DPR_MAX);
  const minDpr = clamp(positiveOr(opts.minDpr, DPR_MIN), 0.25, maxDpr);
  const step = positiveOr(opts.step, DPR_STEP);
  const dpr = clamp(finiteOr(opts.dpr, maxDpr), minDpr, maxDpr);
  return {
    dpr,
    minDpr,
    maxDpr,
    step,
    upshiftFrames: Math.max(1, Math.round(positiveOr(opts.upshiftFrames, RECOVERY_FAST_FRAMES))),
    mode: dpr >= maxDpr ? 'LOCKED' : 'RECOVERING',
    fastFrames: 0,
    slowFrames: 0,
    downshifts: 0,
    upshifts: 0,
  };
}

function normalizeGovernor(governor) {
  const g = governor && typeof governor === 'object' ? governor : {};
  const base = createDprGovernor(g);
  return {
    ...base,
    ...g,
    dpr: clamp(finiteOr(g.dpr, base.dpr), base.minDpr, base.maxDpr),
    minDpr: base.minDpr,
    maxDpr: base.maxDpr,
    step: positiveOr(g.step, DPR_STEP),
    upshiftFrames: Math.max(1, Math.round(positiveOr(g.upshiftFrames, RECOVERY_FAST_FRAMES))),
    fastFrames: Math.max(0, finiteOr(g.fastFrames, 0)),
    slowFrames: Math.max(0, finiteOr(g.slowFrames, 0)),
    downshifts: Math.max(0, finiteOr(g.downshifts, 0)),
    upshifts: Math.max(0, finiteOr(g.upshifts, 0)),
  };
}

/**
 * Advances the Adaptive DPR Governor by one rendered frame.
 * Dropped frames immediately step DPR down; sustained LOCKED frames step it back up.
 * Returns a new governor state (does not mutate the input).
 */
export function stepDprGovernor(governor, frame) {
  const g = normalizeGovernor(governor);
  const f = frame && typeof frame === 'object' ? frame : {};
  const totalMs = finiteOr(f.totalMs, 0);
  const budgetMs = positiveOr(f.budgetMs, computeFrameBudgetMs(f.hz));
  const dropped = f.verdict === VERDICTS.DROPPED || totalMs > budgetMs;
  const locked = !dropped && f.verdict === VERDICTS.LOCKED;

  if (dropped) {
    const nextDpr = clamp(roundTo(g.dpr - g.step, 6), g.minDpr, g.maxDpr);
    const shifted = nextDpr < g.dpr;
    return {
      ...g,
      dpr: nextDpr,
      fastFrames: 0,
      slowFrames: g.slowFrames + 1,
      downshifts: g.downshifts + (shifted ? 1 : 0),
      mode: shifted ? 'DOWNSHIFT' : 'DROPPED',
    };
  }

  if (f.verdict === VERDICTS.TIGHT) {
    return {
      ...g,
      fastFrames: 0,
      slowFrames: 0,
      mode: g.dpr < g.maxDpr ? 'TIGHT' : 'TIGHT',
    };
  }

  if (locked) {
    const fastFrames = g.fastFrames + 1;
    if (fastFrames >= g.upshiftFrames && g.dpr < g.maxDpr) {
      const nextDpr = clamp(roundTo(g.dpr + g.step, 6), g.minDpr, g.maxDpr);
      return {
        ...g,
        dpr: nextDpr,
        fastFrames: 0,
        slowFrames: 0,
        upshifts: g.upshifts + 1,
        mode: nextDpr >= g.maxDpr ? 'LOCKED' : 'RECOVERING',
      };
    }
    return {
      ...g,
      fastFrames,
      slowFrames: 0,
      mode: g.dpr < g.maxDpr ? 'RECOVERING' : 'LOCKED',
    };
  }

  return {
    ...g,
    fastFrames: 0,
    mode: g.dpr < g.maxDpr ? 'RECOVERING' : 'LOCKED',
  };
}

function makeFrameRecord(result, extra = {}) {
  return {
    index: finiteOr(extra.index, 0),
    hz: result.hz,
    budgetMs: result.budgetMs,
    totalMs: result.totalMs,
    headroomMs: result.headroomMs,
    headroomPct: result.headroomPct,
    verdict: result.verdict,
    dpr: result.dpr,
    spike: Boolean(extra.spike ?? result.spike),
    spikeMs: finiteOr(extra.spikeMs, result.spikeMs),
  };
}

/**
 * Runs a full Adaptive DPR Governor spike-recovery episode:
 *   1. Injects `spikeMs` (default 14 ms) into Vulkan submit -> frame DROPPED.
 *   2. Governor steps DPR down immediately.
 *   3. Subsequent frames settle LOCKED, then recover DPR back to max after
 *      `upshiftFrames` consecutive locked frames.
 *
 * @returns {object} episode frames, governor state, and recovery summary.
 */
export function simulateAdaptiveRecovery(input = {}) {
  const opts = input && typeof input === 'object' ? input : {};
  const hz = positiveOr(opts.hz, DEFAULT_HZ);
  const instanceCount = normalizeInstanceCount(opts.instanceCount);
  const foveated = Boolean(opts.foveated ?? true);
  const simdEnabled = Boolean(opts.simdEnabled ?? true);
  const spikeMs = Math.max(0, finiteOr(opts.spikeMs, SPIKE_DEFAULT_MS));
  const maxFrames = Math.max(2, Math.round(positiveOr(opts.maxFrames, MAX_RECOVERY_FRAMES)));

  let governor = normalizeGovernor(
    opts.governor || createDprGovernor({ dpr: opts.dpr }),
  );
  const dprBefore = governor.dpr;
  let dprMin = governor.dpr;

  const baseParams = { hz, instanceCount, foveated, simdEnabled };

  // Frame 0: the injected GPU spike at the current DPR.
  const spikeResult = simulatePipelineStages({
    ...baseParams,
    dpr: governor.dpr,
    spikeMs,
  });
  const spikeFrame = makeFrameRecord(spikeResult, {
    index: 0,
    spike: true,
    spikeMs,
  });
  const frames = [spikeFrame];
  governor = stepDprGovernor(governor, spikeFrame);
  dprMin = Math.min(dprMin, governor.dpr);

  let finalResult = spikeResult;
  let finalFrame = spikeFrame;
  let recovered = spikeFrame.verdict === VERDICTS.LOCKED;
  let restored = governor.dpr >= governor.maxDpr;

  for (let i = 1; i < maxFrames; i += 1) {
    const result = simulatePipelineStages({
      ...baseParams,
      dpr: governor.dpr,
      spikeMs: 0,
    });
    const frame = makeFrameRecord(result, { index: i, spike: false, spikeMs: 0 });
    frames.push(frame);
    const nextGovernor = stepDprGovernor(governor, frame);
    governor = nextGovernor;
    dprMin = Math.min(dprMin, frame.dpr);
    finalResult = result;
    finalFrame = frame;
    recovered = frame.verdict !== VERDICTS.DROPPED;
    restored = governor.dpr >= governor.maxDpr;
    if (
      frame.verdict === VERDICTS.LOCKED &&
      finiteOr(frame.dpr, 0) >= governor.maxDpr - 1e-9 &&
      governor.dpr >= governor.maxDpr &&
      governor.mode === 'LOCKED'
    ) {
      recovered = true;
      restored = true;
      break;
    }
  }

  return {
    frames,
    spikeFrame,
    finalFrame,
    final: finalResult,
    governor,
    spikeMs,
    dprBefore,
    dprMin,
    dprAfter: governor.dpr,
    recoveryFrames: Math.max(0, frames.length - 1),
    verdicts: frames.map((frame) => frame.verdict),
    recovered,
    restored,
  };
}

/* ── SVG renderers ──────────────────────────────────────────────────────── */

/**
 * Renders the stacked stage flamebar SVG. All dynamic labels are XML-escaped.
 */
export function renderFlamebarSvg(simulation, options = {}) {
  const sim = simulation && typeof simulation === 'object' ? simulation : {};
  const opts = options && typeof options === 'object' ? options : {};
  const stages = sim.stages && typeof sim.stages === 'object' ? sim.stages : sim;
  const budgetMs = positiveOr(sim.budgetMs, 8.33);
  const totalMs = Math.max(0, finiteOr(sim.totalMs, PIPELINE_STAGES.reduce(
    (sum, stage) => sum + Math.max(0, finiteOr(stages[stage], 0)),
    0,
  )));
  const maxMs = Math.max(budgetMs, totalMs, 0.001);
  const verdict = String(sim.verdict ?? VERDICTS.LOCKED);
  const label = opts.label ?? opts.title
    ?? `Frame budget flamebar: ${totalMs.toFixed(2)} ms of ${budgetMs.toFixed(2)} ms budget, ${verdict}`;

  const W = 640;
  const H = 76;
  const PAD_X = 6;
  const BAR_Y = 16;
  const BAR_H = 26;
  const INNER_W = W - PAD_X * 2;
  const pxPerMs = INNER_W / maxMs;

  let cursor = PAD_X;
  const segments = [];
  for (const stage of PIPELINE_STAGES) {
    const meta = STAGE_META[stage];
    const ms = Math.max(0, finiteOr(stages[stage], 0));
    const width = Math.max(0, ms * pxPerMs);
    const pctBudget = budgetMs > 0 ? (ms / budgetMs) * 100 : 0;
    const segLabel = `${meta.label}: ${ms.toFixed(2)} ms (${pctBudget.toFixed(1)}% of budget)`;
    segments.push(
      `<rect class="ppl-flame-seg" data-stage="${escapeSvgText(stage)}" x="${cursor.toFixed(2)}" y="${BAR_Y}" width="${width.toFixed(2)}" height="${BAR_H}" rx="3" fill="${escapeSvgText(meta.color)}" fill-opacity="${verdict === VERDICTS.DROPPED ? '0.78' : '0.9'}">` +
      `<title>${escapeSvgText(segLabel)}</title></rect>`,
    );
    cursor += width;
  }

  const budgetX = PAD_X + budgetMs * pxPerMs;
  const grid = [0.25, 0.5, 0.75, 1].map((fraction) => {
    const x = PAD_X + INNER_W * fraction * (budgetMs / maxMs);
    return `<line x1="${x.toFixed(2)}" y1="${BAR_Y - 5}" x2="${x.toFixed(2)}" y2="${BAR_Y + BAR_H + 6}" stroke="rgba(255,255,255,0.16)" stroke-width="1" stroke-dasharray="2 4" />`;
  }).join('');

  const overBudget = totalMs > budgetMs;
  const overRect = overBudget
    ? `<rect x="${budgetX.toFixed(2)}" y="${BAR_Y - 3}" width="${Math.max(0, (PAD_X + totalMs * pxPerMs) - budgetX).toFixed(2)}" height="${BAR_H + 6}" rx="3" fill="rgba(255,92,122,0.16)" stroke="rgba(255,92,122,0.55)" stroke-width="1" />`
    : '';

  const axis = [0, 0.25, 0.5, 0.75, 1].map((fraction) => {
    const ms = maxMs * fraction;
    const x = PAD_X + INNER_W * fraction;
    const anchor = fraction === 0 ? 'start' : fraction === 1 ? 'end' : 'middle';
    return `<text x="${x.toFixed(2)}" y="${H - 6}" text-anchor="${anchor}" class="ppl-svg-axis">${ms.toFixed(2)} ms</text>`;
  }).join('');

  return (
    `<svg class="ppl-flame-svg" viewBox="0 0 ${W} ${H}" role="img" aria-label="${escapeSvgText(label)}" data-verdict="${escapeSvgText(verdict)}" preserveAspectRatio="none">` +
    `<title>${escapeSvgText(label)}</title>` +
    `<rect x="${PAD_X}" y="${BAR_Y}" width="${INNER_W}" height="${BAR_H}" rx="4" fill="rgba(255,255,255,0.05)" stroke="rgba(255,255,255,0.10)" />` +
    `${grid}${segments.join('')}${overRect}` +
    `<line x1="${budgetX.toFixed(2)}" y1="${BAR_Y - 6}" x2="${budgetX.toFixed(2)}" y2="${BAR_Y + BAR_H + 7}" stroke="${overBudget ? '#ff5c7a' : '#6bffb0'}" stroke-width="1.5" stroke-dasharray="4 3" />` +
    `${axis}` +
    `</svg>`
  );
}

/**
 * Renders the rolling 60-frame history sparkline SVG. All dynamic labels are escaped.
 */
export function renderSparklineSvg(history, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const raw = Array.isArray(history) ? history : [];
  const frames = raw.slice(-HISTORY_CAPACITY);
  const budgetMs = positiveOr(opts.budgetMs, 8.33);
  const label = opts.label ?? opts.title
    ?? `Last ${frames.length} of ${HISTORY_CAPACITY} frames versus ${budgetMs.toFixed(2)} ms budget`;

  const W = 640;
  const H = 96;
  const PAD_X = 8;
  const TOP = 10;
  const BOTTOM = 22;
  const PLOT_W = W - PAD_X * 2;
  const PLOT_H = H - TOP - BOTTOM;

  let peakMs = budgetMs;
  for (const frame of frames) {
    const total = frame && typeof frame === 'object'
      ? finiteOr(frame.totalMs, 0)
      : finiteOr(frame, 0);
    if (total > peakMs) peakMs = total;
  }
  const ceiling = Math.max(peakMs * 1.12, budgetMs * 1.15, 0.001);
  const plotY = (ms) => TOP + PLOT_H - (clamp(ms, 0, ceiling) / ceiling) * PLOT_H;
  const plotX = (index) => {
    if (frames.length <= 1) return PAD_X + PLOT_W;
    return PAD_X + (index / (frames.length - 1)) * PLOT_W;
  };

  const budgetY = plotY(budgetMs).toFixed(2);
  const points = [];
  const spikes = [];

  frames.forEach((frame, index) => {
    const total = frame && typeof frame === 'object'
      ? finiteOr(frame.totalMs, 0)
      : finiteOr(frame, 0);
    const x = plotX(index);
    const y = plotY(total);
    points.push(`${x.toFixed(2)},${y.toFixed(2)}`);
    const isSpike = Boolean(frame && typeof frame === 'object' && frame.spike);
    const verdict = frame && typeof frame === 'object' ? frame.verdict : '';
    if (isSpike || verdict === VERDICTS.DROPPED || total > budgetMs) {
      const tip = `Frame ${index + 1}: ${total.toFixed(2)} ms (${isSpike ? 'GPU spike' : 'over budget'})`;
      spikes.push(
        `<circle class="ppl-spark-spike" cx="${x.toFixed(2)}" cy="${y.toFixed(2)}" r="3.4" fill="#ff5c7a" stroke="#04050a" stroke-width="1.2">` +
        `<title>${escapeSvgText(tip)}</title></circle>`,
      );
    }
  });

  const line = points.length > 0
    ? `<polyline class="ppl-spark-line" points="${points.join(' ')}" fill="none" stroke="#4fd8ff" stroke-width="2" stroke-linejoin="round" stroke-linecap="round" />`
    : '';
  const area = points.length > 0
    ? `<polygon points="${PAD_X},${(TOP + PLOT_H).toFixed(2)} ${points.join(' ')} ${(PAD_X + (frames.length > 1 ? PLOT_W : 0)).toFixed(2)},${(TOP + PLOT_H).toFixed(2)}" fill="rgba(79,216,255,0.10)" />`
    : '';

  const xTicks = [0, 0.5, 1].map((fraction) => {
    const x = PAD_X + PLOT_W * fraction;
    const anchor = fraction === 0 ? 'start' : fraction === 1 ? 'end' : 'middle';
    const text = fraction === 0
      ? `-${frames.length}f`
      : fraction === 1 ? 'NOW' : `-${Math.round(frames.length / 2)}f`;
    return `<text x="${x.toFixed(2)}" y="${H - 5}" text-anchor="${anchor}" class="ppl-svg-axis">${escapeSvgText(text)}</text>`;
  }).join('');

  return (
    `<svg class="ppl-spark-svg" viewBox="0 0 ${W} ${H}" role="img" aria-label="${escapeSvgText(label)}" preserveAspectRatio="none">` +
    `<title>${escapeSvgText(label)}</title>` +
    `<rect x="${PAD_X}" y="${TOP}" width="${PLOT_W}" height="${PLOT_H}" rx="4" fill="rgba(255,255,255,0.035)" stroke="rgba(255,255,255,0.08)" />` +
    `<line x1="${PAD_X}" y1="${budgetY}" x2="${PAD_X + PLOT_W}" y2="${budgetY}" stroke="rgba(107,255,176,0.55)" stroke-width="1" stroke-dasharray="4 4" />` +
    `${area}${line}${spikes.join('')}${xTicks}` +
    `</svg>`
  );
}

/* ── Lab styles & markup ────────────────────────────────────────────────── */

export const PERF_LAB_STYLE_ID = 'perf-profiler-lab-styles';

export const PERF_LAB_CSS = `
.ppl {
  --ppl-bg: #05060b;
  --ppl-glass: rgba(12, 15, 24, 0.72);
  --ppl-glass-strong: rgba(16, 20, 32, 0.9);
  --ppl-border: rgba(160, 200, 255, 0.16);
  --ppl-border-hot: rgba(255, 92, 122, 0.36);
  --ppl-text: #eef4ff;
  --ppl-muted: #8b9bb8;
  --ppl-cyan: #4fd8ff;
  --ppl-crimson: #ff5c7a;
  --ppl-green: #6bffb0;
  --ppl-amber: #ffd166;
  position: relative;
  color: var(--ppl-text);
  background:
    radial-gradient(circle at 12% 0%, rgba(255, 92, 122, 0.14), transparent 46%),
    radial-gradient(circle at 92% 8%, rgba(79, 216, 255, 0.12), transparent 42%),
    linear-gradient(160deg, rgba(10, 12, 20, 0.96), var(--ppl-bg));
  border: 1px solid var(--ppl-border);
  border-radius: 18px;
  padding: 18px;
  font-family: ui-sans-serif, system-ui, -apple-system, "Segoe UI", sans-serif;
  display: grid;
  gap: 16px;
  box-shadow: 0 24px 70px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.05);
  backdrop-filter: blur(18px);
  -webkit-backdrop-filter: blur(18px);
  overflow: hidden;
}
.ppl * { box-sizing: border-box; }
.ppl-header { display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 10px; }
.ppl-title { font-size: 19px; font-weight: 750; letter-spacing: 0.01em; margin: 0; }
.ppl-sub { color: var(--ppl-muted); font-size: 12px; margin: 4px 0 0; line-height: 1.45; }
.ppl-badge { display: inline-flex; align-items: center; gap: 6px; padding: 4px 11px; border-radius: 999px; font-size: 11px; font-weight: 800; letter-spacing: 0.1em; border: 1px solid currentColor; background: rgba(0, 0, 0, 0.35); white-space: nowrap; }
.ppl-badge::before { content: ""; width: 6px; height: 6px; border-radius: 50%; background: currentColor; box-shadow: 0 0 10px currentColor; }
.ppl-badge[data-verdict="LOCKED"] { color: var(--ppl-green); }
.ppl-badge[data-verdict="TIGHT"] { color: var(--ppl-amber); }
.ppl-badge[data-verdict="DROPPED"] { color: var(--ppl-crimson); }
.ppl-grid { display: grid; grid-template-columns: minmax(250px, 0.95fr) minmax(280px, 1.35fr); gap: 14px; }
.ppl-panel { background: var(--ppl-glass); border: 1px solid var(--ppl-border); border-radius: 14px; padding: 14px; display: grid; gap: 11px; align-content: start; box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.035); }
.ppl-panel h3 { margin: 0; font-size: 11px; text-transform: uppercase; letter-spacing: 0.14em; color: var(--ppl-cyan); font-weight: 700; }
.ppl-control { display: grid; gap: 5px; font-size: 12px; color: var(--ppl-muted); }
.ppl-control select, .ppl-control input[type="range"] { width: 100%; accent-color: var(--ppl-cyan); }
.ppl-control select { background: rgba(5, 7, 13, 0.9); color: var(--ppl-text); border: 1px solid var(--ppl-border); border-radius: 9px; padding: 7px 9px; font-size: 12px; }
.ppl-control select:focus-visible, .ppl-control input:focus-visible, .ppl-toggle input:focus-visible, .ppl-spike-btn:focus-visible { outline: 2px solid var(--ppl-cyan); outline-offset: 2px; }
.ppl-toggles { display: grid; gap: 7px; }
.ppl-toggle { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 7px 9px; border: 1px solid var(--ppl-border); border-radius: 9px; background: rgba(255, 255, 255, 0.025); font-size: 12px; color: var(--ppl-text); cursor: pointer; }
.ppl-toggle input { width: 16px; height: 16px; accent-color: var(--ppl-crimson); margin: 0; }
.ppl-toggle small { display: block; color: var(--ppl-muted); font-size: 10px; margin-top: 2px; }
.ppl-spike-btn { appearance: none; border: 1px solid var(--ppl-border-hot); border-radius: 10px; padding: 9px 12px; font-size: 12px; font-weight: 700; letter-spacing: 0.03em; color: #fff; background: linear-gradient(180deg, rgba(255, 92, 122, 0.32), rgba(255, 92, 122, 0.14)); cursor: pointer; transition: transform 120ms ease, box-shadow 160ms ease, background 160ms ease; }
.ppl-spike-btn:hover { box-shadow: 0 0 22px rgba(255, 92, 122, 0.28); transform: translateY(-1px); }
.ppl-spike-btn:active { transform: translateY(0); }
.ppl-note { font-size: 11px; color: var(--ppl-muted); line-height: 1.4; min-height: 15px; }
.ppl-note strong { color: var(--ppl-crimson); font-weight: 700; }
.ppl-metrics { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
.ppl-metric { background: rgba(4, 6, 12, 0.62); border: 1px solid rgba(255, 255, 255, 0.07); border-radius: 10px; padding: 8px 10px; display: grid; gap: 3px; }
.ppl-metric-label { font-size: 9px; text-transform: uppercase; letter-spacing: 0.11em; color: var(--ppl-muted); }
.ppl-metric-value { font-size: 13px; font-weight: 700; font-variant-numeric: tabular-nums; color: var(--ppl-text); }
.ppl-stage-list { list-style: none; margin: 0; padding: 0; display: grid; gap: 5px; }
.ppl-stage-row { display: grid; grid-template-columns: 10px 1fr auto; align-items: center; gap: 7px; font-size: 11px; color: var(--ppl-muted); }
.ppl-stage-row strong { color: var(--ppl-text); font-variant-numeric: tabular-nums; font-weight: 650; }
.ppl-dot { width: 8px; height: 8px; border-radius: 50%; display: inline-block; }
.ppl-flame, .ppl-spark { width: 100%; min-height: 76px; border-radius: 10px; overflow: hidden; background: rgba(4, 6, 12, 0.55); border: 1px solid rgba(255, 255, 255, 0.06); }
.ppl-spark { min-height: 96px; }
.ppl-flame-svg, .ppl-spark-svg { display: block; width: 100%; height: auto; }
.ppl-svg-axis { fill: rgba(180, 196, 220, 0.75); font-size: 9px; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.ppl-legend { display: flex; flex-wrap: wrap; gap: 6px 12px; font-size: 10px; color: var(--ppl-muted); }
.ppl-legend-item { display: inline-flex; align-items: center; gap: 5px; }
.ppl-workspace { display: grid; gap: 14px; }
.ppl-destroyed { opacity: 0.4; }
@media (max-width: 760px) {
  .ppl-grid { grid-template-columns: 1fr; }
  .ppl-metrics { grid-template-columns: 1fr 1fr; }
}
@media (prefers-reduced-motion: reduce) {
  .ppl-spike-btn { transition: none; }
}
`;

/** Injects the scoped lab stylesheet into a document head exactly once. */
export function ensurePerfLabStyles(doc) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  const head = doc.head || doc.documentElement || null;
  if (!head || typeof head.appendChild !== 'function') return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(PERF_LAB_STYLE_ID);
    if (existing) return existing;
  }
  if (Array.isArray(head.children)) {
    const existing = head.children.find((child) => child && child.id === PERF_LAB_STYLE_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = PERF_LAB_STYLE_ID;
  style.textContent = PERF_LAB_CSS;
  head.appendChild(style);
  return style;
}

function labMarkup() {
  const hzOptions = HZ_TIERS
    .map((hz) => `<option value="${hz}">${HZ_TIER_LABELS[hz]}</option>`)
    .join('');
  const stageRows = PIPELINE_STAGES
    .map((stage) => {
      const meta = STAGE_META[stage];
      return (
        `<li class="ppl-stage-row" title="${meta.detail}">` +
        `<span class="ppl-dot" style="background:${meta.color}"></span>` +
        `<span>${meta.label}</span>` +
        `<strong data-ppl-stage-value="${stage}">--</strong>` +
        `</li>`
      );
    })
    .join('');
  const legend = PIPELINE_STAGES
    .map((stage) => {
      const meta = STAGE_META[stage];
      return (
        `<span class="ppl-legend-item">` +
        `<span class="ppl-dot" style="background:${meta.color}"></span>` +
        `${meta.label}` +
        `</span>`
      );
    })
    .join('');

  return `
<div class="ppl" data-ppl-root>
  <div class="ppl-header">
    <div>
      <h2 class="ppl-title">120 Hz Performance Profiler Lab</h2>
      <p class="ppl-sub">Frame Pacer · C++20 4-Wide SIMD Culler · Radix Glass Sorter · Foveated Rendering · Adaptive DPR Governor</p>
    </div>
    <span class="ppl-badge" data-ppl-verdict data-verdict="LOCKED">LOCKED</span>
  </div>

  <div class="ppl-grid">
    <section class="ppl-panel" aria-label="Pipeline controls">
      <h3>Frame Pacer Controls</h3>
      <label class="ppl-control">
        <span>Panel Refresh Tier</span>
        <select data-ppl-hz aria-label="Panel refresh tier">${hzOptions}</select>
      </label>
      <label class="ppl-control">
        <span>Scene Instances <strong data-ppl-instances-readout>1024</strong></span>
        <input type="range" min="${MIN_INSTANCES}" max="${MAX_INSTANCES}" step="${INSTANCE_STEP}" value="${DEFAULT_INSTANCES}" data-ppl-instances aria-label="Scene instance count" />
      </label>
      <div class="ppl-toggles">
        <label class="ppl-toggle">
          <span>
            SIMD 4-Wide Culler
            <small>NEON float32x4 dual-eye frustum cull</small>
          </span>
          <input type="checkbox" data-ppl-simd checked aria-label="Enable 4-wide SIMD culler" />
        </label>
        <label class="ppl-toggle">
          <span>
            Foveated Rendering
            <small>20° foveal cone · peripheral trim</small>
          </span>
          <input type="checkbox" data-ppl-foveated checked aria-label="Enable foveated rendering" />
        </label>
      </div>
      <button type="button" class="ppl-spike-btn" data-ppl-spike>Inject 14ms GPU Spike</button>
      <div class="ppl-note" data-ppl-spike-note role="status" aria-live="polite">Adaptive DPR Governor armed · 1.000×</div>
    </section>

    <section class="ppl-panel" aria-label="Frame telemetry">
      <h3>Live Telemetry</h3>
      <div class="ppl-metrics">
        <div class="ppl-metric">
          <span class="ppl-metric-label">Frame / Budget</span>
          <span class="ppl-metric-value" data-ppl-total>--</span>
        </div>
        <div class="ppl-metric">
          <span class="ppl-metric-label">Headroom</span>
          <span class="ppl-metric-value" data-ppl-headroom>--</span>
        </div>
        <div class="ppl-metric">
          <span class="ppl-metric-label">Adaptive DPR</span>
          <span class="ppl-metric-value" data-ppl-dpr>--</span>
        </div>
        <div class="ppl-metric">
          <span class="ppl-metric-label">Governor</span>
          <span class="ppl-metric-value" data-ppl-governor>--</span>
        </div>
      </div>
      <ul class="ppl-stage-list" aria-label="Per-stage millisecond breakdown">${stageRows}</ul>
    </section>
  </div>

  <div class="ppl-workspace">
    <section class="ppl-panel" aria-label="Stacked stage flamebar">
      <h3>Stacked Stage Flamebar</h3>
      <div class="ppl-flame" data-ppl-flamebar></div>
      <div class="ppl-legend">${legend}</div>
    </section>
    <section class="ppl-panel" aria-label="60-frame history sparkline">
      <h3>60-Frame History · Adaptive DPR Governor Recovery</h3>
      <div class="ppl-spark" data-ppl-sparkline></div>
    </section>
  </div>
</div>`;
}

/* ── Interactive lab controller ─────────────────────────────────────────── */

function defaultLabState(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  return {
    hz: normalizeHz(opts.hz ?? DEFAULT_HZ),
    instanceCount: normalizeInstanceCount(opts.instanceCount ?? DEFAULT_INSTANCES),
    simdEnabled: Boolean(opts.simdEnabled ?? true),
    foveatedEnabled: Boolean(opts.foveatedEnabled ?? opts.foveated ?? true),
    governor: createDprGovernor({ dpr: opts.dpr ?? DPR_MAX }),
    history: [],
    frameCounter: 0,
    spikeCount: 0,
    lastSimulation: null,
    lastSpike: null,
    lastRecovery: null,
    note: '',
  };
}

function simulationParams(state) {
  return {
    hz: state.hz,
    instanceCount: state.instanceCount,
    simdEnabled: state.simdEnabled,
    foveated: state.foveatedEnabled,
  };
}

function appendHistory(state, frameRecord) {
  const record = { ...frameRecord, index: state.frameCounter };
  state.frameCounter += 1;
  state.history.push(record);
  if (state.history.length > HISTORY_CAPACITY) {
    state.history.splice(0, state.history.length - HISTORY_CAPACITY);
  }
  return record;
}

function seedHistory(state, count) {
  const result = simulatePipelineStages({
    ...simulationParams(state),
    dpr: state.governor.dpr,
    spikeMs: 0,
  });
  state.lastSimulation = result;
  for (let i = 0; i < count; i += 1) {
    appendHistory(state, makeFrameRecord(result, { spike: false, spikeMs: 0 }));
  }
  state.note = governorIdleNote(state.governor);
}

function governorIdleNote(governor) {
  return `Adaptive DPR Governor armed · ${governor.dpr.toFixed(3)}× · ${governor.mode}`;
}

function commitLiveFrame(state, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const spikeMs = Math.max(0, finiteOr(opts.spikeMs, 0));
  const result = simulatePipelineStages({
    ...simulationParams(state),
    dpr: state.governor.dpr,
    spikeMs,
  });
  const frame = appendHistory(state, makeFrameRecord(result, {
    spike: spikeMs > 0,
    spikeMs,
  }));
  state.lastSimulation = result;
  state.governor = stepDprGovernor(state.governor, frame);
  if (!opts.keepNote) {
    state.note = governorIdleNote(state.governor);
  }
  return { result, frame };
}

function buildStateSnapshot(state) {
  const sim = state.lastSimulation;
  const history = state.history.map((frame) => ({ ...frame }));
  const recovery = state.lastRecovery
    ? {
      ...state.lastRecovery,
      verdicts: Array.isArray(state.lastRecovery.verdicts)
        ? [...state.lastRecovery.verdicts]
        : [],
    }
    : null;
  return {
    hz: state.hz,
    instanceCount: state.instanceCount,
    simdEnabled: state.simdEnabled,
    foveatedEnabled: state.foveatedEnabled,
    foveated: state.foveatedEnabled,
    dpr: state.governor.dpr,
    governor: { ...state.governor },
    budgetMs: sim.budgetMs,
    frameBudgetMs: sim.budgetMs,
    totalMs: sim.totalMs,
    headroomMs: sim.headroomMs,
    headroomPct: sim.headroomPct,
    verdict: sim.verdict,
    stages: { ...sim.stages },
    ...sim.stages,
    simulation: sim,
    history,
    historyLength: history.length,
    spikeCount: state.spikeCount,
    spikeDetected: state.spikeCount > 0,
    lastSpike: state.lastSpike ? { ...state.lastSpike } : null,
    recovery,
    recovered: recovery ? Boolean(recovery.recovered) : false,
    restored: recovery ? Boolean(recovery.restored) : true,
    note: state.note,
  };
}

function makeNoopController(options = {}) {
  const state = defaultLabState(options);
  seedHistory(state, HISTORY_CAPACITY);
  const noop = () => {};
  const snapshot = () => buildStateSnapshot(state);
  return {
    setHz: noop,
    setInstances: noop,
    toggleSimd: noop,
    toggleFoveated: noop,
    injectSpike: noop,
    getState: snapshot,
    render: noop,
    destroy: noop,
  };
}

/**
 * Mounts the interactive 120 Hz Performance Profiler Lab into `containerEl`.
 * Returns a controller exposing setHz, setInstances, toggleSimd, toggleFoveated,
 * injectSpike, getState and destroy.
 */
export function mountPerfProfilerLab(containerEl, options = {}) {
  let container = containerEl;
  if (typeof container === 'string') {
    const doc = typeof document !== 'undefined' ? document : null;
    container = doc && typeof doc.querySelector === 'function'
      ? doc.querySelector(container)
      : null;
  }
  if (!container || typeof container !== 'object') {
    return makeNoopController(options);
  }

  const doc = container.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (doc) ensurePerfLabStyles(doc);

  const resolve = (selector) => {
    if (typeof container.querySelector === 'function') {
      try {
        return container.querySelector(selector);
      } catch {
        return null;
      }
    }
    return null;
  };

  const state = defaultLabState(options);

  try {
    container.innerHTML = labMarkup();
  } catch {
    return makeNoopController(options);
  }

  const els = {
    hz: resolve('[data-ppl-hz]'),
    instances: resolve('[data-ppl-instances]'),
    instancesReadout: resolve('[data-ppl-instances-readout]'),
    simd: resolve('[data-ppl-simd]'),
    foveated: resolve('[data-ppl-foveated]'),
    spike: resolve('[data-ppl-spike]'),
    note: resolve('[data-ppl-spike-note]'),
    verdict: resolve('[data-ppl-verdict]'),
    total: resolve('[data-ppl-total]'),
    headroom: resolve('[data-ppl-headroom]'),
    dpr: resolve('[data-ppl-dpr]'),
    governor: resolve('[data-ppl-governor]'),
    flamebar: resolve('[data-ppl-flamebar]'),
    sparkline: resolve('[data-ppl-sparkline]'),
    stageValues: {},
  };
  for (const stage of PIPELINE_STAGES) {
    els.stageValues[stage] = resolve(`[data-ppl-stage-value="${stage}"]`);
  }

  const listeners = [];
  const listen = (el, type, handler) => {
    if (!el || typeof el.addEventListener !== 'function') return;
    el.addEventListener(type, handler);
    listeners.push({ el, type, handler });
  };

  let destroyed = false;

  const setText = (el, text) => {
    if (el && 'textContent' in el) el.textContent = text;
  };
  const setValue = (el, value) => {
    if (el && 'value' in el) el.value = String(value);
  };
  const setChecked = (el, value) => {
    if (el && 'checked' in el) el.checked = Boolean(value);
  };
  const setAttr = (el, name, value) => {
    if (el && typeof el.setAttribute === 'function') el.setAttribute(name, String(value));
  };
  const setHtml = (el, html) => {
    if (el && 'innerHTML' in el) el.innerHTML = html;
  };

  const render = () => {
    if (destroyed) return null;
    const sim = state.lastSimulation || simulatePipelineStages({
      ...simulationParams(state),
      dpr: state.governor.dpr,
      spikeMs: 0,
    });
    const snapshot = buildStateSnapshot(state);

    setValue(els.hz, state.hz);
    setValue(els.instances, state.instanceCount);
    setText(els.instancesReadout, String(state.instanceCount));
    setChecked(els.simd, state.simdEnabled);
    setChecked(els.foveated, state.foveatedEnabled);

    setText(els.verdict, sim.verdict);
    setAttr(els.verdict, 'data-verdict', sim.verdict);
    setText(els.total, `${sim.totalMs.toFixed(2)} / ${sim.budgetMs.toFixed(2)} ms`);
    setText(els.headroom, `${sim.headroomPct.toFixed(1)}%`);
    setText(els.dpr, `${state.governor.dpr.toFixed(3)}×`);
    setText(els.governor, state.governor.mode);
    setText(els.note, state.note);

    for (const stage of PIPELINE_STAGES) {
      setText(els.stageValues[stage], `${sim.stages[stage].toFixed(2)} ms`);
    }

    setHtml(
      els.flamebar,
      renderFlamebarSvg(sim, {
        label: `${sim.hz} Hz stage flamebar — ${sim.totalMs.toFixed(2)} ms of ${sim.budgetMs.toFixed(2)} ms budget, ${sim.verdict}`,
      }),
    );
    setHtml(
      els.sparkline,
      renderSparklineSvg(snapshot.history, {
        budgetMs: sim.budgetMs,
        label: `60-frame ${sim.hz} Hz history sparkline versus ${sim.budgetMs.toFixed(2)} ms budget`,
      }),
    );

    return snapshot;
  };

  const recordAndRender = () => {
    commitLiveFrame(state);
    return render();
  };

  const setHz = (hz) => {
    if (destroyed) return getState();
    const next = normalizeHz(hz);
    if (next === state.hz) return render();
    state.hz = next;
    return recordAndRender();
  };

  const setInstances = (count) => {
    if (destroyed) return getState();
    const next = normalizeInstanceCount(count);
    if (next === state.instanceCount) return render();
    state.instanceCount = next;
    return recordAndRender();
  };

  const toggleSimd = (enabled) => {
    if (destroyed) return getState();
    const next = typeof enabled === 'boolean' ? enabled : !state.simdEnabled;
    if (next === state.simdEnabled) return render();
    state.simdEnabled = next;
    return recordAndRender();
  };

  const toggleFoveated = (enabled) => {
    if (destroyed) return getState();
    const next = typeof enabled === 'boolean' ? enabled : !state.foveatedEnabled;
    if (next === state.foveatedEnabled) return render();
    state.foveatedEnabled = next;
    return recordAndRender();
  };

  const injectSpike = (spikeMs = SPIKE_DEFAULT_MS) => {
    if (destroyed) return getState();
    const ms = Math.max(0, finiteOr(spikeMs, SPIKE_DEFAULT_MS));
    const episode = simulateAdaptiveRecovery({
      ...simulationParams(state),
      spikeMs: ms,
      governor: state.governor,
    });

    for (const frame of episode.frames) {
      appendHistory(state, {
        ...frame,
        index: 0,
      });
    }
    state.governor = episode.governor;
    state.lastSimulation = episode.final;
    state.lastSpike = {
      ...episode.spikeFrame,
      ms,
    };
    state.lastRecovery = {
      active: false,
      recovered: episode.recovered,
      restored: episode.restored,
      spikeMs: ms,
      frameCount: episode.recoveryFrames,
      dprBefore: episode.dprBefore,
      dprMin: episode.dprMin,
      dprAfter: episode.dprAfter,
      verdicts: episode.verdicts,
      finalVerdict: episode.final.verdict,
    };
    state.spikeCount += 1;
    state.note =
      `Spike ${ms.toFixed(1)} ms detected → DPR ${episode.dprBefore.toFixed(3)}× → ` +
      `${episode.dprMin.toFixed(3)}× → ${episode.dprAfter.toFixed(3)}× · ` +
      `${episode.recovered ? 'recovered' : 'holding'} in ${episode.recoveryFrames} frames`;
    return render();
  };

  const getState = () => buildStateSnapshot(state);

  const destroy = () => {
    if (destroyed) return;
    destroyed = true;
    for (const { el, type, handler } of listeners) {
      if (el && typeof el.removeEventListener === 'function') {
        el.removeEventListener(type, handler);
      }
    }
    listeners.length = 0;
    try {
      container.innerHTML = '';
    } catch {
      // ignore read-only hosts
    }
    if (container.classList && typeof container.classList.add === 'function') {
      container.classList.add('ppl-destroyed');
    }
  };

  listen(els.hz, 'change', (event) => {
    const value = event?.target?.value ?? els.hz?.value;
    if (value !== undefined) setHz(Number(value));
  });
  listen(els.instances, 'input', (event) => {
    const value = event?.target?.value ?? els.instances?.value;
    if (value !== undefined) setInstances(Number(value));
  });
  listen(els.simd, 'change', (event) => {
    const checked = event?.target?.checked ?? Boolean(els.simd?.checked);
    toggleSimd(Boolean(checked));
  });
  listen(els.foveated, 'change', (event) => {
    const checked = event?.target?.checked ?? Boolean(els.foveated?.checked);
    toggleFoveated(Boolean(checked));
  });
  listen(els.spike, 'click', () => {
    injectSpike();
  });

  seedHistory(state, HISTORY_CAPACITY);
  render();

  return {
    setHz,
    setInstances,
    toggleSimd,
    toggleFoveated,
    injectSpike,
    getState,
    render,
    destroy,
  };
}

export default mountPerfProfilerLab;
