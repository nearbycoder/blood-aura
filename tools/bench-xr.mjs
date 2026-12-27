#!/usr/bin/env node
// Blood Aura XR — 120 Hz WebAssembly frame benchmark harness.
//
// Loads dist/blood-aura.wasm, boots bxr_boot via the vendored Blood XR host,
// then runs 1,000 simulated 120 Hz frames across all 5 spatial modes with a
// moving 6DoF head and dual tracked 26-joint hands (wrist pose + 25 ABI joints
// per hand). Reports mean / p50 / p95 / p99 / max frame time in microseconds
// against the 8,333.33 µs XREAL Aura 120 Hz frame budget, plus WASM memory pages.
//
// Usage:
//   node tools/bench-xr.mjs [--json] [--frames N]

import { existsSync, readFileSync, statSync } from 'node:fs';
import { relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const WASM_PATH = resolve(ROOT, 'dist/blood-aura.wasm');
const TARGET_HZ = 120;
const FRAME_BUDGET_US = 1_000_000 / TARGET_HZ; // 8333.333… µs per frame at 120 Hz
const DEFAULT_FRAMES = 1000;
const MODE_IDS = ['command_center', 'imax_cinema', 'hyper_gaming', 'focus_pod', 'spatial_party'];
const WARMUP_FRAMES = 120;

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

function writeFrameInput(x, t) {
  const input = x.input;
  input.fill(0);
  input[abi.IN_TIME] = t;
  input[abi.IN_DT] = 1 / TARGET_HZ;
  input[abi.IN_VIEW_COUNT] = 1;
  input[abi.IN_MODE] = abi.MODE_AR;
  input[abi.IN_DEVICE] = abi.DEVICE_ANDROID_XR;
  input[abi.IN_REFRESH_HZ] = TARGET_HZ;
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

// ── Main benchmark ──────────────────────────────────────────────────────────

async function runBenchmark(options) {
  if (!existsSync(WASM_PATH)) {
    throw new Error(`Missing ${relative(ROOT, WASM_PATH)}. Run: node tools/build-xr.mjs`);
  }
  const wasmBytes = readFileSync(WASM_PATH);
  const wasmSize = statSync(WASM_PATH).size;

  const bootStart = process.hrtime.bigint();
  const x = await Experience.load(wasmBytes);
  const bootUs = round(Number(process.hrtime.bigint() - bootStart) / 1000, 1);

  if (typeof x.e.aura_command !== 'function') {
    throw new Error('WASM module does not export aura_command');
  }
  if (typeof x.e.bxr_frame !== 'function') {
    throw new Error('WASM module does not export bxr_frame');
  }

  // Warm up the JS<->WASM boundary and JIT before measuring.
  for (let frame = 0; frame < WARMUP_FRAMES; frame += 1) {
    writeFrameInput(x, frame / TARGET_HZ);
    x.frame();
  }

  const memoryAfterBootPages = x.e.memory.buffer.byteLength / 65536;
  const frames = options.frames;
  const basePerMode = Math.floor(frames / MODE_IDS.length);
  const extra = frames % MODE_IDS.length;

  const samplesUs = [];
  const perModeSamples = MODE_IDS.map(() => []);
  const counters = {
    minDraws: Infinity,
    maxDraws: 0,
    minInstances: Infinity,
    maxInstances: 0,
    maxTriangles: 0,
  };

  let globalFrame = 0;
  for (let modeIndex = 0; modeIndex < MODE_IDS.length; modeIndex += 1) {
    const modeFrames = basePerMode + (modeIndex < extra ? 1 : 0);
    if (modeFrames === 0) continue;

    // OP_SET_MODE = 0 (see xr-engine/commands.blood).
    const code = x.e.aura_command(x.h, 0, modeIndex, 0, 0, 0, 0);
    if (code !== 0) {
      throw new Error(`aura_command(OP_SET_MODE=${modeIndex}) returned ${code}`);
    }

    for (let local = 0; local < modeFrames; local += 1) {
      const t = (globalFrame + WARMUP_FRAMES) / TARGET_HZ;
      writeFrameInput(x, t);

      const start = process.hrtime.bigint();
      x.frame();
      const elapsedUs = Number(process.hrtime.bigint() - start) / 1000;

      samplesUs.push(elapsedUs);
      perModeSamples[modeIndex].push(elapsedUs);
      globalFrame += 1;

      const draws = x.out[abi.OUT_DRAWS];
      const instances = x.out[abi.OUT_INSTANCES];
      if (draws === 0 && modeFrames > 0) {
        throw new Error(`Frame ${globalFrame} in mode ${MODE_IDS[modeIndex]} produced 0 draws`);
      }
      if (instances === 0) {
        throw new Error(`Frame ${globalFrame} in mode ${MODE_IDS[modeIndex]} produced 0 instances`);
      }
      counters.minDraws = Math.min(counters.minDraws, draws);
      counters.maxDraws = Math.max(counters.maxDraws, draws);
      counters.minInstances = Math.min(counters.minInstances, instances);
      counters.maxInstances = Math.max(counters.maxInstances, instances);
      counters.maxTriangles = Math.max(counters.maxTriangles, x.out[abi.OUT_TRIANGLES]);
    }
  }

  const memoryFinalPages = x.e.memory.buffer.byteLength / 65536;
  const memoryPages = Math.max(memoryAfterBootPages, memoryFinalPages);
  const memoryBytes = memoryPages * 65536;

  const stats = summarizeMicros(samplesUs);
  const overBudgetFrames = samplesUs.filter((us) => us > FRAME_BUDGET_US).length;
  const perMode = MODE_IDS.map((modeId, index) => ({
    mode: modeId,
    frames: perModeSamples[index].length,
    ...summarizeMicros(perModeSamples[index]),
  }));

  // Validate the frame actually exercised the stage on every frame (counters are per-frame).
  const meanHeadroomUs = round(FRAME_BUDGET_US - stats.meanUs);
  const p99HeadroomUs = round(FRAME_BUDGET_US - stats.p99Us);
  const pass = stats.meanUs <= FRAME_BUDGET_US && stats.p99Us <= FRAME_BUDGET_US;

  x.free();

  return {
    benchmark: 'blood-aura-xr-120hz-wasm',
    timestamp: new Date().toISOString(),
    node: process.version,
    wasm: {
      path: relative(ROOT, WASM_PATH),
      bytes: wasmSize,
    },
    boot: {
      abiVersion: abi.VERSION,
      targetHz: TARGET_HZ,
      reportedTargetHz: x.targetHz,
      bootUs,
    },
    workload: {
      frames,
      warmupFrames: WARMUP_FRAMES,
      framesPerMode: MODE_IDS.map((modeId, index) => ({
        mode: modeId,
        frames: perModeSamples[index].length,
      })),
      modes: MODE_IDS,
      input: 'moving 6DoF head + dual tracked 26-joint hands (wrist pose + 25 ABI finger joints per hand)',
      headViews: 2,
    },
    budget: {
      targetHz: TARGET_HZ,
      frameBudgetUs: round(FRAME_BUDGET_US),
      overBudgetFrames,
    },
    stats,
    headroom: {
      meanUs: meanHeadroomUs,
      p99Us: p99HeadroomUs,
      meanBudgetPct: round((stats.meanUs / FRAME_BUDGET_US) * 100, 2),
      p99BudgetPct: round((stats.p99Us / FRAME_BUDGET_US) * 100, 2),
    },
    perMode,
    memory: {
      pages: memoryPages,
      bytes: memoryBytes,
      mib: round(memoryBytes / (1024 * 1024), 2),
      afterBootPages: memoryAfterBootPages,
      finalPages: memoryFinalPages,
    },
    render: {
      minDraws: counters.minDraws,
      maxDraws: counters.maxDraws,
      minInstances: counters.minInstances,
      maxInstances: counters.maxInstances,
      maxTriangles: counters.maxTriangles,
    },
    pass,
  };
}

function printHumanReport(report) {
  const us = (value) => `${value.toFixed(1)} µs`;
  const lines = [];
  lines.push('Blood Aura XR — 120 Hz WebAssembly Frame Benchmark');
  lines.push(`WASM: ${report.wasm.path} (${report.wasm.bytes.toLocaleString('en-US')} bytes)`);
  lines.push(
    `Boot: bxr_boot ok · bxr.abi v${report.boot.abiVersion} · reported target ${report.boot.reportedTargetHz} Hz · ${us(report.boot.bootUs)}`,
  );
  lines.push(
    `Workload: ${report.workload.frames.toLocaleString('en-US')} frames across ${report.workload.modes.length} spatial modes (${report.workload.modes.join(', ')})`,
  );
  lines.push(`Input: ${report.workload.input}`);
  lines.push(`Budget: ${us(report.budget.frameBudgetUs)} per frame @ ${report.budget.targetHz} Hz`);
  lines.push('');
  lines.push('Frame time (WASM bxr_frame, microseconds):');
  lines.push(`  mean    ${us(report.stats.meanUs).padStart(12)}   (${report.headroom.meanBudgetPct.toFixed(1)}% of budget)`);
  lines.push(`  p50     ${us(report.stats.p50Us).padStart(12)}`);
  lines.push(`  p95     ${us(report.stats.p95Us).padStart(12)}`);
  lines.push(`  p99     ${us(report.stats.p99Us).padStart(12)}   (${report.headroom.p99BudgetPct.toFixed(1)}% of budget)`);
  lines.push(`  max     ${us(report.stats.maxUs).padStart(12)}`);
  lines.push(`  min     ${us(report.stats.minUs).padStart(12)}`);
  lines.push(`  std dev ${us(report.stats.stdDevUs).padStart(12)}`);
  lines.push(`  over budget: ${report.budget.overBudgetFrames} / ${report.stats.count} frames`);
  lines.push(`  headroom: ${us(report.headroom.meanUs)} mean · ${us(report.headroom.p99Us)} p99`);
  lines.push('');
  lines.push('Per spatial mode (mean / p95 / p99 µs):');
  for (const mode of report.perMode) {
    lines.push(
      `  ${mode.mode.padEnd(15)} ${mode.frames.toString().padStart(3)} frames   ${us(mode.meanUs).padStart(10)} / ${us(mode.p95Us).padStart(10)} / ${us(mode.p99Us).padStart(10)}`,
    );
  }
  lines.push('');
  lines.push(
    `WASM memory: ${report.memory.pages} pages (${report.memory.mib.toFixed(2)} MiB) · boot ${report.memory.afterBootPages} → final ${report.memory.finalPages}`,
  );
  lines.push(
    `Render load: draws ${report.render.minDraws}–${report.render.maxDraws} · instances ${report.render.minInstances}–${report.render.maxInstances} · max triangles ${report.render.maxTriangles}`,
  );
  lines.push('');
  lines.push(
    `Verdict: ${report.pass ? 'PASS' : 'FAIL'} — ${report.pass ? 'within' : 'exceeds'} the ${report.budget.targetHz} Hz frame budget (mean ${us(report.stats.meanUs)}, p99 ${us(report.stats.p99Us)}).`,
  );
  console.log(lines.join('\n'));
}

async function main() {
  let options;
  try {
    options = parseArgs(process.argv.slice(2));
  } catch (error) {
    console.error(`bench-xr: ${error.message}`);
    process.exitCode = 2;
    return;
  }
  if (options.help) {
    console.log('Usage: node tools/bench-xr.mjs [--json] [--frames N]');
    return;
  }

  try {
    const report = await runBenchmark(options);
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
      console.error(`bench-xr: ${error.message}`);
    }
    process.exitCode = 1;
  }
}

await main();
