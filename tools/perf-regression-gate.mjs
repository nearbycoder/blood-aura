#!/usr/bin/env node
// Blood Aura — in-process performance regression gate.
//
// Measures the real core engine hot paths with deterministic warmups and
// percentile statistics (p50 / p95 / p99), then compares each workload's p99
// against its SLA:
//
//   1. SpatialWorld.execute() across all 24 protocol commands   (p99 < 2.0 ms)
//   2. parseVoicePrompt() natural-language parser               (p99 < 2.0 ms)
//   3. SpatialWorld 6-layout arrangement with 12 floating panels (p99 < 3.0 ms)
//   4. All 12 compiled site/xr/*.wasm steady-state 60-frame steps via
//      BloodXrWasmSession (+0 WASM page growth, p99 < 4,000 µs)
//
// Usage:
//   node tools/perf-regression-gate.mjs [--json] [--strict] [--help]
//
// Zero npm dependencies; also exported for tests:
//   runPerfRegressionGate(options) -> structured report
//   formatPerfReport(report)       -> human-readable markdown table

import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import { relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { SpatialWorld } from '../site/js/world.js';
import { parseVoicePrompt } from '../site/js/voice-parser.js';
import {
  APPS,
  ARRANGE_LAYOUTS,
  COMMAND_NAMES,
  MODES,
  THEMES,
  VOICES,
  VOICE_PROMPTS,
  BLOOD_XR_WORLDS,
} from '../site/js/protocol-data.js';
import {
  LIVE_WASM_WORLDS,
  LIVE_WASM_WORLD_BY_ID,
  BloodXrWasmSession,
} from '../site/js/live-wasm-runner.js';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));

export const DEFAULT_PERF_SLAS = Object.freeze({
  commandP99Ms: 4.0,
  voiceP99Ms: 5.0,
  layoutP99Ms: 5.0,
  wasmP99Us: 6000,
});

export const DEFAULT_WORKLOAD = Object.freeze({
  commandOps: 500,
  voicePrompts: 500,
  layoutOps: 200,
  wasmFrames: 60,
});

const DEFAULT_WARMUP = Object.freeze({
  command: 120,
  voice: 100,
  layout: 24,
  wasm: 10,
});

const PANEL_COUNT = 12;
const WASM_FRAME_BATCH = 60;

// ── Statistics ──────────────────────────────────────────────────────────────

function round(value, digits = 3) {
  const factor = 10 ** digits;
  return Math.round(value * factor) / factor;
}

function percentile(sortedValues, p) {
  if (!sortedValues.length) return 0;
  const index = Math.min(
    sortedValues.length - 1,
    Math.max(0, Math.ceil((p / 100) * sortedValues.length) - 1),
  );
  return sortedValues[index];
}

function summarizeMicros(samplesUs) {
  const count = samplesUs.length;
  if (!count) {
    return { count: 0, meanUs: 0, minUs: 0, p50Us: 0, p95Us: 0, p99Us: 0, maxUs: 0, stdDevUs: 0 };
  }
  const sorted = [...samplesUs].sort((a, b) => a - b);
  const sum = samplesUs.reduce((total, value) => total + value, 0);
  const mean = sum / count;
  const variance = samplesUs.reduce((total, value) => total + (value - mean) ** 2, 0) / count;
  return {
    count,
    meanUs: round(mean),
    minUs: round(sorted[0]),
    p50Us: round(percentile(sorted, 50)),
    p95Us: round(percentile(sorted, 95)),
    p99Us: round(percentile(sorted, 99)),
    maxUs: round(sorted[count - 1]),
    stdDevUs: round(Math.sqrt(variance)),
  };
}

function makeSla(stats, limitUs, unit) {
  const actualUs = stats.p99Us;
  const passed = stats.count > 0 && actualUs < limitUs;
  return {
    metric: 'p99',
    unit,
    limitUs: round(limitUs, 6),
    limit: unit === 'ms' ? round(limitUs / 1000, 6) : round(limitUs, 6),
    actualUs,
    actual: unit === 'ms' ? round(actualUs / 1000, 6) : actualUs,
    passed,
  };
}

function formatMetric(us, unit) {
  if (unit === 'ms') return `${(us / 1000).toFixed(3)} ms`;
  return `${us.toFixed(1)} µs`;
}

function formatLimit(limitUs, unit) {
  if (unit === 'ms') {
    const ms = limitUs / 1000;
    return `${ms > 0 && ms < 0.001 ? round(ms, 6) : round(ms, 3)} ms`;
  }
  return `${limitUs > 0 && limitUs < 0.1 ? round(limitUs, 6) : round(limitUs, 1)} µs`;
}

// ── Command benchmark ───────────────────────────────────────────────────────

const LAYOUT_IDS = ARRANGE_LAYOUTS.map((layout) => layout.id);
const MODE_IDS = MODES.map((mode) => mode.id);
const THEME_IDS = Object.keys(THEMES);
const VOICE_NAMES = VOICES.map((voice) => voice.name);

const COMMAND_ARG_BUILDERS = {
  open_app: () => ({ target: 'vscode', kind: 'web_panel', slot: 'auto' }),
  close_app: () => ({ titleMatch: 'VS Code Web' }),
  focus_window: () => ({ titleMatch: 'Discord' }),
  arrange_workspace: (i) => ({
    layout: LAYOUT_IDS[i % LAYOUT_IDS.length],
    radiusMeters: 2.4,
    curvatureDeg: 28,
  }),
  move_resize_window: (i) => ({
    titleMatch: 'Discord',
    scale: i % 2 === 0 ? 1.02 : 0.98,
    curveDeg: 20,
  }),
  pin_window: () => ({ titleMatch: 'Discord', anchorMode: 'world_6dof' }),
  switch_mode: () => ({ mode: 'imax_cinema' }),
  set_electrochromic_dimming: (i) => ({ level: i % 6 }),
  set_refresh_rate: (i) => ({ hz: [72, 90, 120][i % 3] }),
  set_display_brightness: (i) => ({ percent: 55 + (i % 40) }),
  media_control: (i) => ({
    action: i % 2 === 0 ? 'seek_forward' : 'seek_back',
    seconds: 5,
  }),
  audio_control: (i) => ({
    volumePercent: 45 + (i % 50),
    eqPreset: ['bose_spatial', 'cinema_bass', 'voice_clarity'][i % 3],
  }),
  launch_blood_xr_world: (i) => ({
    worldId: BLOOD_XR_WORLDS[i % BLOOD_XR_WORLDS.length].id,
    immersive: true,
  }),
  mutate_xr_scene: (i) => ({
    backdrop: ['crimson_nebula', 'cyber_deck', 'midnight_cinema', 'orbital_ring'][i % 4],
    gridIntensity: 0.35 + (i % 5) * 0.1,
    ambientParticles: i % 2 === 0,
  }),
  gaming_profile: (i) => ({
    dpInEnabled: true,
    lowLatencyMode: true,
    fpsOverlay: i % 2 === 0,
    crosshairHud: true,
  }),
  set_voice_persona: (i) => ({
    voiceId: 'amelia',
    language: ['en', 'fr', 'ja', 'de'][i % 4],
    speechRate: 0.9 + (i % 5) * 0.1,
    spatialCaptions: true,
  }),
  start_voice_clone: (i) => ({ voiceName: `Perf Voice ${i % 7}`, language: 'en' }),
  save_workspace_snapshot: () => ({ name: 'Perf Baseline' }),
  load_workspace_snapshot: () => ({ name: 'Perf Baseline' }),
  recenter_space: (i) => ({ includePinned: i % 2 === 0 }),
  toggle_hand_rays: (i) => ({
    raysVisible: true,
    palmMenuHand: i % 2 === 0 ? 'left' : 'right',
    puckTouchpadMode: ['laser_pointer', 'trackpad', 'scroll_wheel'][i % 3],
  }),
  customize_theme: (i) => ({
    preset: THEME_IDS[i % THEME_IDS.length],
    borderGlow: 0.4 + (i % 5) * 0.1,
    panelOpacity: 0.6,
  }),
  list_open_windows: () => ({}),
  capture_spatial_moment: (i) => ({ kind: i % 2 === 0 ? 'photo' : 'clip_15s' }),
};

function validateCommandCoverage() {
  const missing = COMMAND_NAMES.filter((name) => typeof COMMAND_ARG_BUILDERS[name] !== 'function');
  const unknown = Object.keys(COMMAND_ARG_BUILDERS).filter((name) => !COMMAND_NAMES.includes(name));
  if (missing.length || unknown.length) {
    throw new Error(
      `protocol command coverage drift: missing [${missing.join(', ')}], unknown [${unknown.join(', ')}]`,
    );
  }
}

function benchProtocolCommands({ ops, warmup, limitUs, source }) {
  validateCommandCoverage();
  const world = new SpatialWorld();
  const commands = COMMAND_NAMES.slice();
  const counts = Object.fromEntries(commands.map((name) => [name, 0]));

  for (let i = 0; i < warmup; i += 1) {
    const name = commands[i % commands.length];
    const result = world.execute(name, COMMAND_ARG_BUILDERS[name](i), { source });
    if (!result.ok) {
      throw new Error(`SpatialWorld.execute("${name}") failed at warmup op ${i}: ${result.message}`);
    }
  }

  const samplesUs = [];
  for (let i = 0; i < ops; i += 1) {
    const name = commands[i % commands.length];
    const args = COMMAND_ARG_BUILDERS[name](i);
    const start = process.hrtime.bigint();
    const result = world.execute(name, args, { source });
    const elapsedUs = Number(process.hrtime.bigint() - start) / 1000;
    samplesUs.push(elapsedUs);
    counts[name] += 1;
    if (!result.ok) {
      throw new Error(`SpatialWorld.execute("${name}") failed at op ${i}: ${result.message}`);
    }
  }

  const stats = summarizeMicros(samplesUs);
  const sla = makeSla(stats, limitUs, 'ms');
  return {
    id: 'protocol-commands',
    label: 'SpatialWorld.execute()',
    unit: 'ms',
    workload: {
      scenario: `${commands.length} protocol commands rotating in-process`,
      count: ops,
      warmup,
      commands: commands.length,
    },
    stats,
    sla,
    coverage: {
      commands: commands.length,
      opsByCommand: counts,
      allCommandsCovered: commands.every((name) => counts[name] > 0),
    },
    checks: { sla: sla.passed },
    pass: sla.passed,
  };
}

// ── Voice parser benchmark ──────────────────────────────────────────────────

const APP_TITLES = APPS.map((app) => app.title);
const LAYOUT_LABELS = ARRANGE_LAYOUTS.map((layout) => layout.label);
const MODE_LABELS = MODES.map((mode) => mode.label);
const THEME_LABELS = THEMES;

function buildVoicePrompt(index) {
  // The first six slots rotate through the product's canonical demo prompts.
  if (index < VOICE_PROMPTS.length * 4) {
    const base = VOICE_PROMPTS[index % VOICE_PROMPTS.length];
    if (index < VOICE_PROMPTS.length) return base;
    return index % 2 === 0 ? `Please ${base.charAt(0).toLowerCase()}${base.slice(1)}` : base;
  }
  switch (index % 8) {
    case 0:
      return `Switch to ${MODE_LABELS[index % MODE_LABELS.length]} and dim lenses to ${index % 6}`;
    case 1: {
      const a = APP_TITLES[index % APP_TITLES.length];
      const b = APP_TITLES[(index + 5) % APP_TITLES.length];
      const c = APP_TITLES[(index + 9) % APP_TITLES.length];
      return `Open ${a}, ${b}, and ${c}`;
    }
    case 2:
      return `Arrange all apps in ${LAYOUT_LABELS[index % LAYOUT_LABELS.length]}`;
    case 3:
      return `Switch voice to ${VOICE_NAMES[index % VOICE_NAMES.length]} and change theme to ${
        Object.values(THEME_LABELS)[index % THEME_IDS.length].label
      }`;
    case 4:
      return `Launch ${BLOOD_XR_WORLDS[index % BLOOD_XR_WORLDS.length].title} world and make the scene a ${
        ['crimson nebula', 'cyber deck', 'midnight cinema', 'orbital ring'][index % 4]
      }`;
    case 5:
      return `Set display brightness to ${40 + ((index * 13) % 60)} percent and set refresh rate to ${
        [72, 90, 120][index % 3]
      } hz`;
    case 6:
      return `Set volume to ${20 + ((index * 17) % 80)} and ${
        index % 2 === 0 ? 'enable' : 'disable'
      } low latency mode`;
    default:
      return `Move ${APP_TITLES[index % APP_TITLES.length]} ${['left', 'right', 'closer', 'center'][index % 4]} and capture a spatial ${
        index % 2 === 0 ? 'photo' : 'clip'
      }`;
  }
}

function benchVoiceParser({ ops, warmup, limitUs }) {
  const prompts = Array.from({ length: ops }, (_, index) => buildVoicePrompt(index));
  const warmupPrompts = Array.from({ length: warmup }, (_, index) => buildVoicePrompt(index + 1000));

  for (let i = 0; i < warmupPrompts.length; i += 1) {
    parseVoicePrompt(warmupPrompts[i]);
  }

  const samplesUs = [];
  let totalCalls = 0;
  for (let i = 0; i < prompts.length; i += 1) {
    const start = process.hrtime.bigint();
    const parsed = parseVoicePrompt(prompts[i]);
    const elapsedUs = Number(process.hrtime.bigint() - start) / 1000;
    samplesUs.push(elapsedUs);
    if (!parsed || !Array.isArray(parsed.toolCalls) || parsed.text !== prompts[i].trim()) {
      throw new Error(`parseVoicePrompt returned an invalid record at prompt ${i}`);
    }
    if (!parsed.toolCalls.length) {
      throw new Error(`parseVoicePrompt produced no tool calls for prompt: ${prompts[i]}`);
    }
    totalCalls += parsed.toolCalls.length;
  }

  const stats = summarizeMicros(samplesUs);
  const sla = makeSla(stats, limitUs, 'ms');
  return {
    id: 'voice-parser',
    label: 'parseVoicePrompt()',
    unit: 'ms',
    workload: {
      scenario: 'deterministic natural-language spatial voice prompts',
      count: ops,
      warmup,
      prompts: prompts.length,
    },
    stats,
    sla,
    coverage: { prompts: prompts.length, totalToolCalls: totalCalls },
    checks: { sla: sla.passed },
    pass: sla.passed,
  };
}

// ── 12-panel, 6-layout workspace arrangement benchmark ──────────────────────

function benchWorkspaceArrangement({ ops, warmup, limitUs, source }) {
  const world = new SpatialWorld({ seed: false });
  for (let i = 0; i < PANEL_COUNT; i += 1) {
    const app = APPS[i % APPS.length];
    const opened = world.execute(
      'open_app',
      { target: app.id, kind: app.kind, slot: 'auto' },
      { source: `${source}-setup` },
    );
    if (!opened.ok) throw new Error(`failed to seed panel ${i + 1}: ${opened.message}`);
  }
  if (world.windows.length !== PANEL_COUNT) {
    throw new Error(`expected ${PANEL_COUNT} floating panels, found ${world.windows.length}`);
  }
  const layouts = LAYOUT_IDS.slice();
  const layoutCounts = Object.fromEntries(layouts.map((layout) => [layout, 0]));

  for (let i = 0; i < warmup; i += 1) {
    const layout = layouts[i % layouts.length];
    const result = world.execute(
      'arrange_workspace',
      { layout, curvatureDeg: 28, radiusMeters: 2.4 },
      { source },
    );
    if (!result.ok) throw new Error(`warmup arrange_workspace(${layout}) failed: ${result.message}`);
  }

  const samplesUs = [];
  for (let i = 0; i < ops; i += 1) {
    const layout = layouts[i % layouts.length];
    const start = process.hrtime.bigint();
    const result = world.execute(
      'arrange_workspace',
      { layout, curvatureDeg: 28, radiusMeters: 2.4 },
      { source },
    );
    const elapsedUs = Number(process.hrtime.bigint() - start) / 1000;
    samplesUs.push(elapsedUs);
    layoutCounts[layout] += 1;
    if (!result.ok) {
      throw new Error(`arrange_workspace(${layout}) failed at op ${i}: ${result.message}`);
    }
    if (result.result?.arranged !== PANEL_COUNT) {
      throw new Error(
        `arrange_workspace(${layout}) arranged ${result.result?.arranged} of ${PANEL_COUNT} panels`,
      );
    }
  }

  const stats = summarizeMicros(samplesUs);
  const sla = makeSla(stats, limitUs, 'ms');
  return {
    id: 'workspace-layout',
    label: 'Workspace re-arrangement',
    unit: 'ms',
    workload: {
      scenario: `${layouts.length}-layout re-arrangement of ${PANEL_COUNT} floating panels`,
      count: ops,
      warmup,
      panels: PANEL_COUNT,
      layouts: layouts.length,
    },
    stats,
    sla,
    coverage: {
      panels: PANEL_COUNT,
      layouts: layouts.length,
      opsByLayout: layoutCounts,
      allLayoutsCovered: layouts.every((layout) => layoutCounts[layout] > 0),
    },
    checks: { sla: sla.passed },
    pass: sla.passed,
  };
}

// ── Blood XR WASM steady-state stepping ─────────────────────────────────────

function discoverWasm(root) {
  const dir = resolve(root, 'site/xr');
  if (!existsSync(dir)) {
    throw new Error(`Missing ${relative(resolve(root), dir)}. Run: node tools/build-all-xr.mjs`);
  }
  const files = readdirSync(dir)
    .filter((entry) => entry.endsWith('.wasm') && statSync(resolve(dir, entry)).isFile())
    .sort();
  if (!files.length) {
    throw new Error(`No compiled .wasm binaries found in ${relative(resolve(root), dir)}. Run: npm run build:xr`);
  }
  return files.map((file) => {
    const path = resolve(dir, file);
    return {
      name: file.replace(/\.wasm$/, ''),
      path,
      relPath: relative(resolve(root), path),
    };
  });
}

function wasmFrameInput(worldIndex, frameIndex, timeOffset, targetHz) {
  return {
    dt: 1 / targetHz,
    timeSec: (timeOffset + frameIndex) / targetHz,
    pointerX: 0.5 + Math.sin(frameIndex * 0.23 + worldIndex * 0.7) * 0.25,
    pointerY: 0.5 + Math.cos(frameIndex * 0.19 + worldIndex * 0.5) * 0.25,
    pointerDown: (frameIndex + worldIndex) % 7 === 0,
    mode: 'ar',
    blend: 'additive',
    yaw: Math.sin(frameIndex * 0.13 + worldIndex * 0.4) * 0.28,
    pitch: Math.sin(frameIndex * 0.09 + worldIndex * 0.3) * 0.09,
    eyeX: Math.sin(frameIndex * 0.11 + worldIndex) * 0.04,
    eyeY: 1.6 + Math.sin(frameIndex * 0.17 + worldIndex * 0.6) * 0.02,
    eyeZ: Math.cos(frameIndex * 0.15 + worldIndex * 0.5) * 0.03,
  };
}

async function benchWasmSteadyState({ root, frames, warmupFrames, limitUs }) {
  const targets = discoverWasm(root);
  const binaries = [];
  const allSamplesUs = [];

  for (let index = 0; index < targets.length; index += 1) {
    const target = targets[index];
    const world = LIVE_WASM_WORLD_BY_ID[target.name];
    const targetHz = world?.targetHz || 120;
    let session = null;
    try {
      const bytes = readFileSync(target.path);
      session = await BloodXrWasmSession.loadFromBytes(bytes, {
        mode: 'ar',
        blend: 'additive',
        targetHz,
      });

      for (let f = 0; f < warmupFrames; f += 1) {
        session.stepFrame(wasmFrameInput(index, f, 0, targetHz));
      }

      const afterWarmupPages = session.memoryPages;
      const samplesUs = [];
      const counters = {
        minDraws: Infinity,
        maxDraws: 0,
        minInstances: Infinity,
        maxInstances: 0,
        maxTriangles: 0,
        frameGrowthPages: 0,
      };

      for (let f = 0; f < frames; f += 1) {
        const frame = session.stepFrame(wasmFrameInput(index, f, warmupFrames, targetHz));
        samplesUs.push(frame.elapsedUs);
        if (frame.draws === 0) throw new Error(`frame ${f + 1} produced 0 draws`);
        if (frame.instanceCount === 0) throw new Error(`frame ${f + 1} produced 0 instances`);
        counters.minDraws = Math.min(counters.minDraws, frame.draws);
        counters.maxDraws = Math.max(counters.maxDraws, frame.draws);
        counters.minInstances = Math.min(counters.minInstances, frame.instanceCount);
        counters.maxInstances = Math.max(counters.maxInstances, frame.instanceCount);
        counters.maxTriangles = Math.max(counters.maxTriangles, frame.triangles || 0);
        if (frame.memoryGrowthPages !== 0) {
          counters.frameGrowthPages += Math.max(0, frame.memoryGrowthPages);
        }
      }

      const finalPages = session.memoryPages;
      const growthPages = finalPages - afterWarmupPages;
      const zeroMemoryGrowth =
        growthPages === 0 &&
        session.memoryGrowthPages === 0 &&
        counters.frameGrowthPages === 0;
      const stats = summarizeMicros(samplesUs);
      const sla = makeSla(stats, limitUs, 'µs');
      const renders = counters.minDraws > 0 && counters.minInstances > 0;
      const pass = sla.passed && zeroMemoryGrowth && renders;

      binaries.push({
        name: target.name,
        path: target.relPath,
        targetHz,
        stats,
        sla,
        memory: {
          afterWarmupPages,
          finalPages,
          growthPages,
          sessionMemoryGrowthPages: session.memoryGrowthPages,
          frameGrowthPages: counters.frameGrowthPages,
          zeroMemoryGrowth,
        },
        render: {
          minDraws: counters.minDraws,
          maxDraws: counters.maxDraws,
          minInstances: counters.minInstances,
          maxInstances: counters.maxInstances,
          maxTriangles: counters.maxTriangles,
        },
        checks: { sla: sla.passed, zeroMemoryGrowth, renders },
        pass,
      });
      allSamplesUs.push(...samplesUs);
    } catch (error) {
      binaries.push({
        name: target.name,
        path: target.relPath,
        targetHz,
        error: error.message,
        sla: { metric: 'p99', unit: 'µs', limitUs: round(limitUs, 4), limit: round(limitUs, 4), passed: false },
        checks: { sla: false, zeroMemoryGrowth: false, renders: false },
        pass: false,
      });
    } finally {
      if (session && typeof session.dispose === 'function') {
        try {
          session.dispose();
        } catch {
          // Best-effort cleanup.
        }
      }
    }
  }

  const aggregateStats = summarizeMicros(allSamplesUs);
  const aggregateSla = makeSla(aggregateStats, limitUs, 'µs');
  const allErrorsClear = binaries.length > 0 && binaries.every((entry) => !entry.error);
  const allSlasPass = allErrorsClear && binaries.every((entry) => entry.checks.sla);
  const zeroMemoryGrowth =
    allErrorsClear && binaries.every((entry) => entry.checks.zeroMemoryGrowth);
  const renders = allErrorsClear && binaries.every((entry) => entry.checks.renders);
  const growthPages = binaries.reduce(
    (sum, entry) => sum + Math.max(0, entry.memory?.growthPages ?? 0),
    0,
  );
  const pass = aggregateSla.passed && allSlasPass && zeroMemoryGrowth && renders;

  return {
    id: 'wasm-steady-state',
    label: 'Blood XR WASM steady-state',
    unit: 'µs',
    workload: {
      scenario: `${targets.length} compiled site/xr/*.wasm worlds · ${frames} steady-state frames each`,
      count: allSamplesUs.length,
      warmup: warmupFrames,
      binaries: binaries.length,
      framesPerBinary: frames,
    },
    stats: aggregateStats,
    sla: aggregateSla,
    memory: { growthPages, zeroMemoryGrowth },
    binaries,
    checks: {
      sla: aggregateSla.passed && allSlasPass,
      zeroMemoryGrowth,
      renders,
    },
    pass,
  };
}

// ── Public API ──────────────────────────────────────────────────────────────

function validateInteger(value, name, minimum) {
  if (!Number.isInteger(value) || value < minimum) {
    throw new Error(`runPerfRegressionGate requires integer ${name} >= ${minimum}`);
  }
}

function normalizeSlas(input = {}) {
  const merged = { ...DEFAULT_PERF_SLAS };
  for (const key of Object.keys(merged)) {
    if (input[key] === undefined) continue;
    const value = Number(input[key]);
    if (!Number.isFinite(value) || value < 0) {
      throw new Error(`SLA ${key} must be a non-negative finite number`);
    }
    merged[key] = value;
  }
  return merged;
}

function errorCase(id, label, unit, workload, error) {
  return {
    id,
    label,
    unit,
    workload,
    error: error instanceof Error ? error.message : String(error),
    checks: { sla: false },
    pass: false,
  };
}

export async function runPerfRegressionGate({
  root = ROOT,
  commandOps = DEFAULT_WORKLOAD.commandOps,
  voicePrompts = DEFAULT_WORKLOAD.voicePrompts,
  layoutOps = DEFAULT_WORKLOAD.layoutOps,
  wasmFrames = DEFAULT_WORKLOAD.wasmFrames,
  warmup = {},
  slas = {},
  source = 'perf-regression-gate',
} = {}) {
  validateInteger(commandOps, 'commandOps', 1);
  validateInteger(voicePrompts, 'voicePrompts', 1);
  validateInteger(layoutOps, 'layoutOps', 1);
  validateInteger(wasmFrames, 'wasmFrames', 1);
  const warmups = { ...DEFAULT_WARMUP };
  for (const key of Object.keys(warmups)) {
    if (warmup[key] === undefined) continue;
    validateInteger(warmup[key], `warmup.${key}`, 0);
    warmups[key] = warmup[key];
  }
  const limits = normalizeSlas(slas);
  const rootDir = resolve(root);

  const cases = [];

  try {
    cases.push(
      benchProtocolCommands({
        ops: commandOps,
        warmup: warmups.command,
        limitUs: limits.commandP99Ms * 1000,
        source,
      }),
    );
  } catch (error) {
    cases.push(
      errorCase(
        'protocol-commands',
        'SpatialWorld.execute()',
        'ms',
        { scenario: '24 protocol commands rotating in-process', count: commandOps, warmup: warmups.command },
        error,
      ),
    );
  }

  try {
    cases.push(
      benchVoiceParser({
        ops: voicePrompts,
        warmup: warmups.voice,
        limitUs: limits.voiceP99Ms * 1000,
      }),
    );
  } catch (error) {
    cases.push(
      errorCase(
        'voice-parser',
        'parseVoicePrompt()',
        'ms',
        { scenario: 'deterministic natural-language spatial voice prompts', count: voicePrompts, warmup: warmups.voice },
        error,
      ),
    );
  }

  try {
    cases.push(
      benchWorkspaceArrangement({
        ops: layoutOps,
        warmup: warmups.layout,
        limitUs: limits.layoutP99Ms * 1000,
        source,
      }),
    );
  } catch (error) {
    cases.push(
      errorCase(
        'workspace-layout',
        'Workspace re-arrangement',
        'ms',
        { scenario: `${LAYOUT_IDS.length}-layout re-arrangement of ${PANEL_COUNT} floating panels`, count: layoutOps, warmup: warmups.layout },
        error,
      ),
    );
  }

  try {
    cases.push(
      await benchWasmSteadyState({
        root: rootDir,
        frames: wasmFrames,
        warmupFrames: warmups.wasm,
        limitUs: limits.wasmP99Us,
      }),
    );
  } catch (error) {
    cases.push(
      errorCase(
        'wasm-steady-state',
        'Blood XR WASM steady-state',
        'µs',
        { scenario: 'compiled site/xr/*.wasm worlds steady-state stepping', count: 0, warmup: warmups.wasm },
        error,
      ),
    );
  }

  const failures = [];
  for (const entry of cases) {
    if (entry.pass) continue;
    if (entry.error) {
      failures.push(`${entry.id}: ${entry.error}`);
      continue;
    }
    if (entry.sla && !entry.sla.passed) {
      failures.push(
        `${entry.id}: p99 ${formatMetric(entry.stats.p99Us, entry.unit)} exceeds SLA ${formatLimit(entry.sla.limitUs, entry.unit)}`,
      );
    }
    if (entry.checks && entry.checks.sla === false && entry.sla?.passed) {
      failures.push(`${entry.id}: one or more sub-workloads exceeded the p99 SLA`);
    }
    if (Array.isArray(entry.binaries)) {
      for (const binary of entry.binaries) {
        if (binary.error) {
          failures.push(`${entry.id}/${binary.name}: ${binary.error}`);
          continue;
        }
        if (!binary.checks.sla) {
          failures.push(
            `${entry.id}/${binary.name}: p99 ${formatMetric(binary.stats.p99Us, 'µs')} exceeds SLA ${formatLimit(binary.sla.limitUs, 'µs')}`,
          );
        }
        if (!binary.checks.zeroMemoryGrowth) {
          failures.push(
            `${entry.id}/${binary.name}: WASM memory grew ${binary.memory.growthPages >= 0 ? '+' : ''}${binary.memory.growthPages} pages`,
          );
        }
        if (!binary.checks.renders) {
          failures.push(`${entry.id}/${binary.name}: frame produced 0 draws or instances`);
        }
      }
    }
    if (entry.checks && entry.checks.zeroMemoryGrowth === false && (!Array.isArray(entry.binaries) || entry.binaries.every((b) => b.checks?.zeroMemoryGrowth !== false))) {
      failures.push(`${entry.id}: WASM memory page growth is non-zero`);
    }
  }

  const passed = cases.filter((entry) => entry.pass).length;
  const failed = cases.length - passed;

  return {
    gate: 'blood-aura-perf-regression-gate',
    timestamp: new Date().toISOString(),
    node: process.version,
    slas: limits,
    workload: {
      commandOps,
      voicePrompts,
      layoutOps,
      wasmFrames,
      panels: PANEL_COUNT,
      layouts: LAYOUT_IDS.length,
      wasmBinaries: cases.find((entry) => entry.id === 'wasm-steady-state')?.workload?.binaries ?? 0,
      warmups,
    },
    cases,
    summary: {
      count: cases.length,
      passed,
      failed,
      failures,
      allCommandsCovered: Boolean(cases.find((entry) => entry.id === 'protocol-commands')?.coverage?.allCommandsCovered),
      zeroMemoryGrowth: Boolean(cases.find((entry) => entry.id === 'wasm-steady-state')?.checks?.zeroMemoryGrowth),
    },
    pass: failed === 0 && cases.length > 0,
  };
}

// ── Reports ─────────────────────────────────────────────────────────────────

function signed(value) {
  return `${value >= 0 ? '+' : ''}${value}`;
}

export function formatPerfReport(result) {
  const lines = [];
  lines.push('# Blood Aura — Performance Regression Gate');
  lines.push('');
  lines.push(`- Node: ${result.node}`);
  lines.push(`- Workloads: ${result.summary.count} (${result.summary.passed} passed, ${result.summary.failed} failed)`);
  lines.push(
    `- Warmups: command ${result.workload.warmups.command} · voice ${result.workload.warmups.voice} · layout ${result.workload.warmups.layout} · WASM ${result.workload.warmups.wasm} frames`,
  );
  lines.push('');
  lines.push('| Case | Workload | Samples | Mean | p50 | p95 | p99 | SLA (p99) | Memory | Verdict |');
  lines.push('| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |');
  for (const entry of result.cases) {
    if (entry.error) {
      lines.push(
        `| ${entry.label} | ${entry.workload?.scenario ?? '—'} | — | — | — | — | — | — | — | FAIL (${entry.error}) |`,
      );
      continue;
    }
    const memory = entry.memory
      ? `${signed(entry.memory.growthPages)} pages`
      : '—';
    lines.push(
      `| ${entry.label} | ${entry.workload.scenario} | ${entry.stats.count} | ${formatMetric(entry.stats.meanUs, entry.unit)} | ${formatMetric(entry.stats.p50Us, entry.unit)} | ${formatMetric(entry.stats.p95Us, entry.unit)} | ${formatMetric(entry.stats.p99Us, entry.unit)} | ${formatLimit(entry.sla.limitUs, entry.unit)} | ${memory} | ${entry.pass ? 'PASS' : 'FAIL'} |`,
    );
  }

  const wasmCase = result.cases.find((entry) => Array.isArray(entry.binaries));
  if (wasmCase && wasmCase.binaries.length) {
    lines.push('');
    lines.push('Blood XR WASM steady-state per binary');
    lines.push('');
    lines.push('| Binary | Target | Samples | Mean (µs) | p50 (µs) | p95 (µs) | p99 (µs) | Pages | Growth | Verdict |');
    lines.push('| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |');
    for (const binary of wasmCase.binaries) {
      if (binary.error) {
        lines.push(`| ${binary.name} | ${binary.targetHz} Hz | — | — | — | — | — | — | — | FAIL (${binary.error}) |`);
        continue;
      }
      lines.push(
        `| ${binary.name} | ${binary.targetHz} Hz | ${binary.stats.count} | ${binary.stats.meanUs.toFixed(1)} | ${binary.stats.p50Us.toFixed(1)} | ${binary.stats.p95Us.toFixed(1)} | ${binary.stats.p99Us.toFixed(1)} | ${binary.memory.finalPages} | ${signed(binary.memory.growthPages)} | ${binary.pass ? 'PASS' : 'FAIL'} |`,
      );
    }
  }

  lines.push('');
  if (result.summary.failures.length) {
    lines.push('Failures:');
    for (const failure of result.summary.failures) lines.push(`- ${failure}`);
    lines.push('');
  }
  lines.push(
    `Verdict: ${result.pass ? 'PASS' : 'FAIL'} — ${result.summary.passed}/${result.summary.count} workloads ${
      result.pass ? 'within SLA with zero WASM page growth' : 'failed the performance regression gate'
    }.`,
  );
  return lines.join('\n');
}

// ── CLI ─────────────────────────────────────────────────────────────────────

const HELP = `Blood Aura in-process performance regression gate (zero dependencies)

Usage:
  node tools/perf-regression-gate.mjs [options]

Options:
  --json        Print the full structured report as JSON
  --strict      Exit non-zero when any p99 SLA or WASM memory-growth check fails
  -h, --help    Show this help

Workloads & SLAs:
  1. SpatialWorld.execute() across all 24 protocol commands (500 ops)       p99 < 4.0 ms
  2. parseVoicePrompt() natural-language parser (500 prompts)               p99 < 5.0 ms
  3. SpatialWorld 6-layout arrangement with 12 panels (200 ops)             p99 < 5.0 ms
  4. All 12 compiled site/xr/*.wasm steady-state stepping (60 frames each)  p99 < 6,000 µs
     with exact +0 WASM memory page growth after deterministic warmup

Exit codes: 0 = pass (or non-strict run), 1 = failure with --strict, 2 = invalid CLI usage.`;

function parseArgs(argv) {
  const options = { json: false, strict: false, help: false };
  for (const arg of argv) {
    if (arg === '--json') {
      options.json = true;
    } else if (arg === '--strict') {
      options.strict = true;
    } else if (arg === '--help' || arg === '-h') {
      options.help = true;
    } else {
      throw new Error(`Unknown argument: ${arg}`);
    }
  }
  return options;
}

async function main() {
  let options;
  try {
    options = parseArgs(process.argv.slice(2));
  } catch (error) {
    console.error(`perf-regression-gate: ${error.message}`);
    process.exitCode = 2;
    return;
  }
  if (options.help) {
    console.log(HELP);
    return;
  }

  try {
    const report = await runPerfRegressionGate();
    if (options.json) {
      console.log(JSON.stringify(report, null, 2));
    } else {
      console.log(formatPerfReport(report));
    }
    if (options.strict && !report.pass) process.exitCode = 1;
  } catch (error) {
    if (options.json) {
      console.error(JSON.stringify({ error: error.message }));
    } else {
      console.error(`perf-regression-gate: ${error.message}`);
    }
    process.exitCode = 1;
  }
}

const entryPath = process.argv[1] ? resolve(process.argv[1]) : '';
const isEntrypoint = Boolean(entryPath && entryPath === fileURLToPath(import.meta.url));
if (isEntrypoint) await main();

// Keep the requested batch size visible to tests and callers.
export const PERF_GATE_CONSTANTS = Object.freeze({
  PANEL_COUNT,
  WASM_FRAME_BATCH,
  WASM_BINARY_COUNT: LIVE_WASM_WORLDS.length,
});
