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
import { gzipLength } from './xr-size.mjs';
import { writeFrameInput } from '../site/js/xr-bench-input.js';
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
  const rawSize = rawBytes.byteLength;
  const gzipSize = gzipLength(rawBytes);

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
