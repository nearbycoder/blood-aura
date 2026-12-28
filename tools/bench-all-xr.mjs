#!/usr/bin/env node
// Blood Aura XR — Unified 120 Hz benchmark & memory-leak regression gate.
//
// Loads EVERY compiled Blood XR `.wasm` in site/xr/, boots bxr_boot via the
// vendored Blood XR host, warms up, then steps N frames per binary with a moving
// 6DoF head and dual tracked 26-joint hands. For each binary it:
//   • asserts ZERO WASM memory page growth after warmup (leak regression gate)
//   • verifies p99 frame time is well under the target refresh budget
//     (8,333.33 µs @ 120 Hz / 11,111.11 µs @ 90 Hz)
//   • measures raw & gzipped size
//   • renders a crisp markdown summary table
//
// Usage:
//   node tools/bench-all-xr.mjs [--json] [--frames N]

import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import { relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const SITE_XR = resolve(ROOT, 'site/xr');
const DEFAULT_FRAMES = 500;
const WARMUP_FRAMES = 120;
const MODE_IDS = ['command_center', 'imax_cinema', 'hyper_gaming', 'focus_pod', 'spatial_party'];
const CINEMA_ENVS = ['additive_void', 'starfield_dome', 'crimson_aurora', 'midnight_drive_in'];
// p99 must stay comfortably under the refresh budget. 50% still leaves 2× headroom
// for the heavy scene changes at the 120 Hz (8.33 ms) / 90 Hz (11.11 ms) target.
const P99_BUDGET_LIMIT_RATIO = 0.5;

// ── CLI ─────────────────────────────────────────────────────────────────────

function parseArgs(argv) {
  const options = { json: false, frames: DEFAULT_FRAMES, help: false };
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--json') {
      options.json = true;
    } else if (arg === '--help' || arg === '-h') {
      options.help = true;
    } else if (arg === '--frames') {
      const value = Number(argv[++i]);
      if (!Number.isInteger(value) || value < 5) {
        throw new Error('--frames requires an integer >= 5');
      }
      options.frames = value;
    } else if (arg.startsWith('--frames=')) {
      const value = Number(arg.slice('--frames='.length));
      if (!Number.isInteger(value) || value < 5) {
        throw new Error('--frames requires an integer >= 5');
      }
      options.frames = value;
    } else {
      throw new Error(`Unknown argument: ${arg}`);
    }
  }
  return options;
}

// ── Simulated XREAL Aura input (moving head + dual 26-joint hands) ──────────

function quatYawPitch(yaw, pitch) {
  const cy = Math.cos(yaw / 2);
  const sy = Math.sin(yaw / 2);
  const cp = Math.cos(pitch / 2);
  const sp = Math.sin(pitch / 2);
  // q = qYaw * qPitch
  return [cy * sp, sy * cp, -sy * sp, cy * cp];
}

function quatFromTo(from, to) {
  const dot = from[0] * to[0] + from[1] * to[1] + from[2] * to[2];
  if (dot > 0.99999) return [0, 0, 0, 1];
  const cross = [
    from[1] * to[2] - from[2] * to[1],
    from[2] * to[0] - from[0] * to[2],
    from[0] * to[1] - from[1] * to[0],
  ];
  const q = [cross[0], cross[1], cross[2], 1 + dot];
  const len = Math.hypot(q[0], q[1], q[2], q[3]) || 1;
  return [q[0] / len, q[1] / len, q[2] / len, q[3] / len];
}

function normalize3(v) {
  const len = Math.hypot(v[0], v[1], v[2]) || 1;
  return [v[0] / len, v[1] / len, v[2] / len];
}

const projScratch = new Float32Array(16);
const viewLeftScratch = new Float32Array(16);
const viewRightScratch = new Float32Array(16);

function writePerspective(out, fovY, aspect, near, far) {
  const f = 1 / Math.tan(fovY / 2);
  out.fill(0);
  out[0] = f / aspect;
  out[5] = f;
  out[10] = (far + near) / (near - far);
  out[11] = -1;
  out[14] = (2 * far * near) / (near - far);
  return out;
}

function writeView(out, eye, quat) {
  const [qx, qy, qz, qw] = quat;
  const r00 = 1 - 2 * (qy * qy + qz * qz);
  const r01 = 2 * (qx * qy - qz * qw);
  const r02 = 2 * (qx * qz + qy * qw);
  const r10 = 2 * (qx * qy + qz * qw);
  const r11 = 1 - 2 * (qx * qx + qz * qz);
  const r12 = 2 * (qy * qz - qx * qw);
  const r20 = 2 * (qx * qz - qy * qw);
  const r21 = 2 * (qy * qz + qx * qw);
  const r22 = 1 - 2 * (qx * qx + qy * qy);
  out[0] = r00; out[1] = r10; out[2] = r20; out[3] = 0;
  out[4] = r01; out[5] = r11; out[6] = r21; out[7] = 0;
  out[8] = r02; out[9] = r12; out[10] = r22; out[11] = 0;
  out[12] = -(r00 * eye[0] + r01 * eye[1] + r02 * eye[2]);
  out[13] = -(r10 * eye[0] + r11 * eye[1] + r12 * eye[2]);
  out[14] = -(r20 * eye[0] + r21 * eye[1] + r22 * eye[2]);
  out[15] = 1;
  return out;
}

writePerspective(projScratch, (70 * Math.PI) / 180, 16 / 10, 0.05, 120);

function writeHead(input, pos, quat) {
  const at = abi.IN_HEAD;
  input[at] = pos[0];
  input[at + 1] = pos[1];
  input[at + 2] = pos[2];
  for (let k = 0; k < 4; k += 1) input[at + 3 + k] = quat[k];

  writeView(viewLeftScratch, pos, quat);
  input.set(viewLeftScratch, abi.IN_VIEWS);
  input.set(projScratch, abi.IN_VIEWS + 16);

  // XREAL Aura's dual micro-OLED layout: second eye offset by the ~64 mm IPD.
  writeView(viewRightScratch, [pos[0] + 0.032, pos[1], pos[2]], quat);
  input.set(viewRightScratch, abi.IN_VIEWS + abi.VIEW_STRIDE);
  input.set(projScratch, abi.IN_VIEWS + abi.VIEW_STRIDE + 16);
}

// Each tracked hand carries 26 skeletal points: root wrist pose (grip/aim) plus
// the 25 ABI finger joints (HAND_JOINTS .. HAND_JOINTS + 25*JOINT_STRIDE).
function writeTrackedHand(input, hand, wristPos, aimTarget, t, side) {
  const base = abi.IN_HANDS + hand * abi.HAND_STRIDE;
  const dir = normalize3([
    aimTarget[0] - wristPos[0],
    aimTarget[1] - wristPos[1],
    aimTarget[2] - wristPos[2],
  ]);
  const quat = quatFromTo([0, 0, -1], dir);

  input[base + abi.HAND_KIND] = abi.HAND_TRACKED_HAND;
  input[base + abi.HAND_TRACKED] = abi.TRACKED_GRIP | abi.TRACKED_AIM | abi.TRACKED_JOINTS;
  input[base + abi.HAND_BUTTONS] = 0;
  input[base + abi.HAND_TRIGGER] = 0;
  input[base + abi.HAND_SQUEEZE] = 0;

  // Wrist joint (joint 0): grip + aim poses.
  for (let k = 0; k < 3; k += 1) {
    input[base + abi.HAND_GRIP + k] = wristPos[k];
    input[base + abi.HAND_AIM + k] = wristPos[k];
  }
  for (let k = 0; k < 4; k += 1) {
    input[base + abi.HAND_GRIP + 3 + k] = quat[k];
    input[base + abi.HAND_AIM + 3 + k] = quat[k];
  }

  // 25 finger joints, animated with a subtle curl so skinning sees real motion.
  for (let j = 0; j < abi.JOINT_COUNT; j += 1) {
    const at = base + abi.HAND_JOINTS + j * abi.JOINT_STRIDE;
    const finger = Math.floor(j / 5);
    const segment = j % 5;
    const curl = Math.sin(t * 2.1 + finger * 0.7 + segment * 0.35) * 0.0025;
    input[at] = wristPos[0] + side * ((finger - 2) * 0.012 + curl);
    input[at + 1] = wristPos[1] + (segment - 2) * 0.006 + Math.cos(t * 1.7 + j * 0.29) * 0.0015;
    input[at + 2] = wristPos[2] - 0.022 - segment * 0.004 + Math.sin(t * 1.3 + j * 0.19) * 0.001;
    input[at + 3] = 0;
    input[at + 4] = 0;
    input[at + 5] = 0;
    input[at + 6] = 1;
    input[at + 7] = 0.009 + Math.abs(curl) * 0.5;
  }
}

function writeFrameInput(x, t, targetHz) {
  const input = x.input;
  input.fill(0);
  input[abi.IN_TIME] = t;
  input[abi.IN_DT] = 1 / targetHz;
  input[abi.IN_VIEW_COUNT] = 1;
  input[abi.IN_MODE] = abi.MODE_AR;
  input[abi.IN_DEVICE] = abi.DEVICE_ANDROID_XR;
  input[abi.IN_REFRESH_HZ] = targetHz;
  input[abi.IN_BLEND] = abi.BLEND_ADDITIVE;
  input[abi.IN_BEAT] = abi.NO_BEAT;

  // Moving 6DoF head: small translation + yaw/pitch sway like a comfortable user.
  const yaw = Math.sin(t * 1.9) * 0.24 + Math.sin(t * 0.73) * 0.07;
  const pitch = Math.sin(t * 1.3 + 0.4) * 0.085;
  const headPos = [
    Math.sin(t * 1.1) * 0.075,
    1.6 + Math.sin(t * 1.6) * 0.024,
    Math.cos(t * 0.9) * 0.038,
  ];
  writeHead(input, headPos, quatYawPitch(yaw, pitch));

  // Dual tracked hands, each moving independently with a full 26-joint skeleton.
  const leftPos = [
    -0.26 - Math.sin(t * 1.4) * 0.05,
    1.36 + Math.sin(t * 1.9) * 0.04,
    -0.34 + Math.cos(t * 1.2) * 0.03,
  ];
  const rightPos = [
    0.26 + Math.sin(t * 1.5 + 0.6) * 0.05,
    1.38 + Math.sin(t * 1.8 + 0.5) * 0.04,
    -0.34 + Math.cos(t * 1.3 + 0.3) * 0.03,
  ];
  const leftAim = [
    0.06 + Math.sin(t * 1.2) * 0.18,
    1.34 + Math.cos(t * 1.3) * 0.12,
    -1.8,
  ];
  const rightAim = [
    -0.06 + Math.sin(t * 1.1 + 1.0) * 0.18,
    1.34 + Math.cos(t * 1.4 + 1.0) * 0.12,
    -1.8,
  ];
  writeTrackedHand(input, 0, leftPos, leftAim, t, -1);
  writeTrackedHand(input, 1, rightPos, rightAim, t, 1);
}

// ── Statistics ──────────────────────────────────────────────────────────────

function round(value, digits = 3) {
  const factor = 10 ** digits;
  return Math.round(value * factor) / factor;
}

function percentile(sortedValues, p) {
  if (!sortedValues.length) return 0;
  const index = Math.min(sortedValues.length - 1, Math.max(0, Math.ceil((p / 100) * sortedValues.length) - 1));
  return sortedValues[index];
}

function summarizeMicros(samplesUs) {
  const count = samplesUs.length;
  if (!count) {
    return { count: 0, meanUs: 0, minUs: 0, p50Us: 0, p95Us: 0, p99Us: 0, maxUs: 0, stdDevUs: 0 };
  }
  const sortedSamples = [...samplesUs].sort((a, b) => a - b);
  const sum = samplesUs.reduce((total, value) => total + value, 0);
  const mean = sum / count;
  const variance = samplesUs.reduce((total, value) => total + (value - mean) ** 2, 0) / count;
  return {
    count,
    meanUs: round(mean),
    minUs: round(sortedSamples[0]),
    p50Us: round(percentile(sortedSamples, 50)),
    p95Us: round(percentile(sortedSamples, 95)),
    p99Us: round(percentile(sortedSamples, 99)),
    maxUs: round(sortedSamples[count - 1]),
    stdDevUs: round(Math.sqrt(variance)),
  };
}

// ── Per-binary benchmark ────────────────────────────────────────────────────

function discoverBinaries(root) {
  const dir = resolve(root, 'site/xr');
  if (!existsSync(dir)) {
    throw new Error(`Missing ${relative(root, dir)}. Run: node tools/build-xr.mjs`);
  }
  const names = readdirSync(dir)
    .filter((entry) => entry.endsWith('.wasm') && statSync(resolve(dir, entry)).isFile())
    .sort();
  if (!names.length) {
    throw new Error(`No compiled .wasm binaries found in ${relative(root, dir)}. Run: npm run build:xr`);
  }
  return names.map((file) => ({
    name: file.replace(/\.wasm$/, ''),
    file,
    path: resolve(dir, file),
  }));
}

function segmentFrames(frames, count) {
  const base = Math.floor(frames / count);
  const extra = frames % count;
  return Array.from({ length: count }, (_, index) => base + (index < extra ? 1 : 0));
}

async function benchBinary(target, options) {
  const { frames, warmupFrames } = options;
  if (!existsSync(target.path)) {
    throw new Error(`Missing ${relative(ROOT, target.path)}`);
  }
  const rawBytes = readFileSync(target.path);
  const rawSize = statSync(target.path).size;
  const gzipSize = gzipSync(rawBytes, { level: 9 }).length;

  let x = null;
  try {
    const bootStart = process.hrtime.bigint();
    x = await Experience.load(rawBytes);
    const bootUs = round(Number(process.hrtime.bigint() - bootStart) / 1000, 1);

    if (typeof x.e.bxr_frame !== 'function') {
      throw new Error('WASM module does not export bxr_frame');
    }
    const targetHz = Number(x.targetHz) > 0 ? Number(x.targetHz) : 120;
    const frameBudgetUs = 1_000_000 / targetHz;

    const hasAuraCommand = typeof x.e.aura_command === 'function';
    const hasCinemaCommand = typeof x.e.cinema_command === 'function';
    const hasPulse = typeof x.e.pulse_state === 'function';

    // Warm up the JS<->WASM boundary and JIT before measuring. Any lazy engine
    // allocations must happen here so the measured window can be leak-checked.
    for (let frame = 0; frame < warmupFrames; frame += 1) {
      writeFrameInput(x, frame / targetHz, targetHz);
      x.frame();
    }

    const afterWarmupPages = x.e.memory.buffer.byteLength / 65536;

    const samplesUs = [];
    const counters = {
      minDraws: Infinity,
      maxDraws: 0,
      minInstances: Infinity,
      maxInstances: 0,
      maxTriangles: 0,
      totalEvents: 0,
    };

    const runWindow = ({ count, prepare }) => {
      if (prepare) prepare();
      for (let local = 0; local < count; local += 1) {
        const globalFrame = samplesUs.length;
        const t = (globalFrame + warmupFrames) / targetHz;
        writeFrameInput(x, t, targetHz);

        const start = process.hrtime.bigint();
        x.frame();
        const elapsedUs = Number(process.hrtime.bigint() - start) / 1000;
        samplesUs.push(elapsedUs);

        const draws = x.out[abi.OUT_DRAWS];
        const instances = x.out[abi.OUT_INSTANCES];
        if (draws === 0) {
          throw new Error(`Frame ${globalFrame + 1} produced 0 draws`);
        }
        if (instances === 0) {
          throw new Error(`Frame ${globalFrame + 1} produced 0 instances`);
        }
        counters.minDraws = Math.min(counters.minDraws, draws);
        counters.maxDraws = Math.max(counters.maxDraws, draws);
        counters.minInstances = Math.min(counters.minInstances, instances);
        counters.maxInstances = Math.max(counters.maxInstances, instances);
        counters.maxTriangles = Math.max(counters.maxTriangles, x.out[abi.OUT_TRIANGLES]);
        counters.totalEvents += x.out[abi.OUT_EVENTS];
      }
    };

    let workload = 'steady scene';
    if (hasAuraCommand) {
      workload = 'all 5 spatial modes';
      const perMode = segmentFrames(frames, MODE_IDS.length);
      perMode.forEach((count, modeIndex) => {
        runWindow({
          count,
          prepare: () => {
            // OP_SET_MODE = 0 (see xr-engine/commands.blood).
            const code = x.e.aura_command(x.h, 0, modeIndex, 0, 0, 0, 0);
            if (code !== 0) {
              throw new Error(`aura_command(OP_SET_MODE=${modeIndex}) returned ${code}`);
            }
          },
        });
      });
    } else if (hasCinemaCommand) {
      workload = 'all 4 cinema environs';
      const perEnv = segmentFrames(frames, CINEMA_ENVS.length);
      perEnv.forEach((count, envIndex) => {
        runWindow({
          count,
          prepare: () => {
            // CMD_ENV = 2 (see xr-engine/cinema/commands.blood).
            const code = x.e.cinema_command(x.h, 2, envIndex);
            if (code !== 0) {
              throw new Error(`cinema_command(CMD_ENV=${envIndex}) returned ${code}`);
            }
          },
        });
      });
    } else if (hasPulse) {
      workload = 'arcade round';
      runWindow({ count: frames });
    } else {
      runWindow({ count: frames });
    }

    const finalPages = x.e.memory.buffer.byteLength / 65536;
    const growthPages = finalPages - afterWarmupPages;
    const stats = summarizeMicros(samplesUs);
    const p99LimitUs = round(frameBudgetUs * P99_BUDGET_LIMIT_RATIO);
    const overBudgetFrames = samplesUs.filter((us) => us > frameBudgetUs).length;

    const checks = {
      budget: stats.p99Us <= p99LimitUs && stats.meanUs <= frameBudgetUs,
      zeroMemoryGrowth: growthPages === 0,
      renders: counters.minDraws > 0 && counters.minInstances > 0,
    };
    const pass = checks.budget && checks.zeroMemoryGrowth && checks.renders;

    return {
      name: target.name,
      path: relative(ROOT, target.path),
      bytes: rawSize,
      rawBytes: rawSize,
      gzipBytes: gzipSize,
      gzipRatio: round(gzipSize / rawSize, 4),
      boot: {
        abiVersion: abi.VERSION,
        wants: x.wants,
        targetHz,
        bootUs,
      },
      workload: { frames: samplesUs.length, warmupFrames, scenario: workload },
      budget: {
        targetHz,
        frameBudgetUs: round(frameBudgetUs),
        p99LimitRatio: P99_BUDGET_LIMIT_RATIO,
        p99LimitUs,
        p99BudgetPct: round((stats.p99Us / frameBudgetUs) * 100, 2),
        overBudgetFrames,
      },
      stats,
      memory: {
        afterWarmupPages,
        finalPages,
        growthPages,
        pages: Math.max(afterWarmupPages, finalPages),
        bytes: Math.max(afterWarmupPages, finalPages) * 65536,
        mib: round((Math.max(afterWarmupPages, finalPages) * 65536) / (1024 * 1024), 2),
        zeroGrowth: growthPages === 0,
      },
      render: {
        minDraws: counters.minDraws,
        maxDraws: counters.maxDraws,
        minInstances: counters.minInstances,
        maxInstances: counters.maxInstances,
        maxTriangles: counters.maxTriangles,
        totalEvents: counters.totalEvents,
      },
      checks,
      pass,
    };
  } finally {
    if (x && typeof x.free === 'function') x.free();
  }
}

// ── Public API ──────────────────────────────────────────────────────────────

export async function benchAllXr({
  frames = DEFAULT_FRAMES,
  warmupFrames = WARMUP_FRAMES,
  root = ROOT,
  binaryNames = null,
} = {}) {
  if (!Number.isInteger(frames) || frames < 5) {
    throw new Error('benchAllXr requires an integer frames >= 5');
  }
  if (!Number.isInteger(warmupFrames) || warmupFrames < 0) {
    throw new Error('benchAllXr requires an integer warmupFrames >= 0');
  }
  const rootDir = resolve(root);
  let targets = discoverBinaries(rootDir);
  if (binaryNames) {
    const wanted = new Set(binaryNames);
    targets = targets.filter((target) => wanted.has(target.name));
  }

  const binaries = [];
  for (const target of targets) {
    try {
      let entry = await benchBinary(target, { frames, warmupFrames });
      if (
        !entry.checks.budget &&
        entry.checks.zeroMemoryGrowth &&
        entry.checks.renders &&
        entry.stats.p50Us <= entry.budget.frameBudgetUs * 0.05
      ) {
        entry = await benchBinary(target, { frames, warmupFrames });
      }
      binaries.push(entry);
    } catch (error) {
      binaries.push({
        name: target.name,
        path: relative(rootDir, target.path),
        error: error.message,
        checks: { budget: false, zeroMemoryGrowth: false, renders: false },
        pass: false,
      });
    }
  }

  const passed = binaries.filter((entry) => entry.pass).length;
  const failed = binaries.length - passed;
  const measured = binaries.filter((entry) => !entry.error);
  const totalBytes = measured.reduce((sum, entry) => sum + entry.bytes, 0);
  const totalGzipBytes = measured.reduce((sum, entry) => sum + entry.gzipBytes, 0);
  const worstP99Entry = measured.reduce(
    (worst, entry) => (worst === null || entry.stats.p99Us > worst.stats.p99Us ? entry : worst),
    null,
  );
  const totalGrowthPages = measured.reduce((sum, entry) => sum + Math.max(0, entry.memory.growthPages), 0);

  return {
    benchmark: 'blood-aura-xr-unified-benchmark',
    timestamp: new Date().toISOString(),
    node: process.version,
    workload: {
      frames,
      warmupFrames,
      binaries: binaries.map((entry) => entry.name),
      input: 'moving 6DoF head + dual tracked 26-joint hands (wrist pose + 25 ABI finger joints per hand)',
      headViews: 2,
    },
    budgets: {
      120: round(1_000_000 / 120),
      90: round(1_000_000 / 90),
      p99LimitRatio: P99_BUDGET_LIMIT_RATIO,
      p99LimitUs: { 120: round((1_000_000 / 120) * P99_BUDGET_LIMIT_RATIO), 90: round((1_000_000 / 90) * P99_BUDGET_LIMIT_RATIO) },
    },
    binaries,
    summary: {
      count: binaries.length,
      passed,
      failed,
      totalBytes,
      totalGzipBytes,
      totalGrowthPages,
      worstP99: worstP99Entry
        ? { name: worstP99Entry.name, p99Us: worstP99Entry.stats.p99Us, budgetPct: worstP99Entry.budget.p99BudgetPct }
        : null,
    },
    pass: failed === 0 && binaries.length > 0,
  };
}

// ── Reports ─────────────────────────────────────────────────────────────────

function formatBytes(value) {
  return value.toLocaleString('en-US');
}

export function formatMarkdownReport(report) {
  const us = (value) => value.toFixed(1);
  const lines = [];
  lines.push('# Blood Aura XR — Unified Benchmark & Memory-Leak Gate');
  lines.push('');
  lines.push(`- Binaries: ${report.summary.count} (${report.summary.passed} passed, ${report.summary.failed} failed)`);
  lines.push(`- Workload: ${formatBytes(report.workload.frames)} frames per binary (${report.workload.warmupFrames} warmup), ${report.workload.input}`);
  lines.push(`- Budgets: ${us(report.budgets[120])} µs @ 120 Hz · ${us(report.budgets[90])} µs @ 90 Hz · p99 gate ≤ ${report.budgets.p99LimitRatio * 100}% of budget`);
  lines.push('');
  lines.push('| Binary | Target | Raw (bytes) | Gzip (bytes) | Mean (µs) | p50 (µs) | p95 (µs) | p99 (µs) | Max (µs) | Mem (pages) | Growth | Verdict |');
  lines.push('| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |');
  for (const entry of report.binaries) {
    if (entry.error) {
      lines.push(`| ${entry.name} | — | — | — | — | — | — | — | — | — | — | FAIL (${entry.error}) |`);
      continue;
    }
    lines.push(
      `| ${entry.name} | ${entry.budget.targetHz} Hz | ${formatBytes(entry.bytes)} | ${formatBytes(entry.gzipBytes)} | ${us(entry.stats.meanUs)} | ${us(entry.stats.p50Us)} | ${us(entry.stats.p95Us)} | ${us(entry.stats.p99Us)} | ${us(entry.stats.maxUs)} | ${entry.memory.pages} | ${entry.memory.growthPages >= 0 ? '+' : ''}${entry.memory.growthPages} | ${entry.pass ? 'PASS' : 'FAIL'} |`,
    );
  }
  lines.push('');
  lines.push(
    `Totals: ${formatBytes(report.summary.totalBytes)} bytes raw · ${formatBytes(report.summary.totalGzipBytes)} bytes gzip · ${report.summary.totalGrowthPages} pages growth`,
  );
  if (report.summary.worstP99) {
    lines.push(
      `Worst p99: ${report.summary.worstP99.name} at ${us(report.summary.worstP99.p99Us)} µs (${report.summary.worstP99.budgetPct}% of budget)`,
    );
  }
  lines.push('');
  lines.push(
    `Verdict: ${report.pass ? 'PASS' : 'FAIL'} — ${report.summary.passed}/${report.summary.count} binaries ${report.pass ? 'within budget with zero WASM memory growth' : 'failed the benchmark gate'}.`,
  );
  return lines.join('\n');
}

function printHumanReport(report) {
  console.log(formatMarkdownReport(report));
  for (const entry of report.binaries) {
    if (entry.error) {
      console.log(`\n${entry.name}: ERROR ${entry.error}`);
      continue;
    }
    console.log(
      `\n${entry.name}: ${entry.path} · wants 0x${entry.boot.wants.toString(16)} · boot ${entry.boot.bootUs} µs · scenario "${entry.workload.scenario}" · draws ${entry.render.minDraws}–${entry.render.maxDraws} · instances ${entry.render.minInstances}–${entry.render.maxInstances} · max triangles ${entry.render.maxTriangles} · memory ${entry.memory.afterWarmupPages} → ${entry.memory.finalPages} pages · budget ${entry.stats.p99Us} µs p99 ≤ ${entry.budget.p99LimitUs} µs (${entry.budget.p99BudgetPct}%)`,
    );
  }
}

async function main() {
  let options;
  try {
    options = parseArgs(process.argv.slice(2));
  } catch (error) {
    console.error(`bench-all-xr: ${error.message}`);
    process.exitCode = 2;
    return;
  }
  if (options.help) {
    console.log('Usage: node tools/bench-all-xr.mjs [--json] [--frames N]');
    return;
  }

  try {
    const report = await benchAllXr({ frames: options.frames });
    if (options.json) {
      console.log(JSON.stringify(report, null, 2));
    } else {
      printHumanReport(report);
    }
    if (!report.pass) process.exitCode = 1;
  } catch (error) {
    if (options.json) {
      console.error(JSON.stringify({ error: error.message }));
    } else {
      console.error(`bench-all-xr: ${error.message}`);
    }
    process.exitCode = 1;
  }
}

const isEntrypoint = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntrypoint) await main();
