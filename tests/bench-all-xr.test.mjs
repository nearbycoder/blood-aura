// Verifies the unified Blood XR benchmark & memory-leak regression gate:
// every compiled wasm in site/xr/ passes its target refresh budget with zero
// WASM memory page growth, and the CLI emits valid JSON and a markdown table.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync, readdirSync } from 'node:fs';
import { gzipSync } from 'node:zlib';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { benchAllXr, formatMarkdownReport } from '../tools/bench-all-xr.mjs';
import { BLOODXR_ARCADE_WORLD_BY_ID } from '../site/js/bloodxr-arcade.js';
import { LIVE_WASM_WORLD_BY_ID } from '../site/js/live-wasm-runner.js';
import { BENCHMARK_BY_ID } from '../site/js/wasm-bench-charts.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const toolPath = resolve(root, 'tools/bench-all-xr.mjs');
const expectedBinaries = ['aura-cinema', 'aura-pulse', 'blood-aura'];

let report = null;

before(async () => {
  report = await benchAllXr();
});

test('benchAllXr discovers every compiled wasm in site/xr and runs 1000-frame gates', () => {
  const onDisk = readdirSync(resolve(root, 'site/xr'))
    .filter((entry) => entry.endsWith('.wasm'))
    .map((entry) => entry.replace(/\.wasm$/, ''))
    .sort();
  assert.deepEqual(
    report.binaries.map((entry) => entry.name),
    onDisk,
    'benchmark should cover every .wasm in site/xr',
  );
  for (const name of expectedBinaries) {
    assert.ok(report.binaries.some((entry) => entry.name === name), `expected ${name} in benchmark report`);
  }
  assert.equal(report.workload.frames, 1000);
  assert.equal(report.summary.count, report.binaries.length);
  assert.equal(report.summary.passed, report.binaries.length);
  assert.equal(report.summary.failed, 0);
  assert.equal(report.pass, true);
});

test('every Blood XR binary meets the mean and p99 refresh budgets', () => {
  for (const entry of report.binaries) {
    assert.ok(entry.pass, `${entry.name} should pass: ${entry.error ?? JSON.stringify(entry.checks)}`);
    assert.equal(entry.error, undefined, `${entry.name} should not error`);
    assert.equal(entry.stats.count, 1000, `${entry.name} should sample 1000 frames`);
    assert.equal(entry.budget.targetHz, entry.boot.targetHz);
    for (const catalog of [BLOODXR_ARCADE_WORLD_BY_ID, LIVE_WASM_WORLD_BY_ID, BENCHMARK_BY_ID]) {
      assert.equal(catalog[entry.name].targetHz, entry.boot.targetHz, `${entry.name} target in browser catalog`);
    }
    assert.equal(entry.budget.frameBudgetUs, Math.round((1_000_000 / entry.budget.targetHz) * 1000) / 1000);
    assert.ok(
      entry.stats.p99Us <= entry.budget.p99LimitUs,
      `${entry.name} p99 ${entry.stats.p99Us} µs should be <= ${entry.budget.p99LimitUs} µs`,
    );
    assert.ok(entry.stats.p99Us <= entry.budget.frameBudgetUs * 0.5, `${entry.name} p99 should stay well under budget`);
    assert.ok(entry.stats.meanUs <= entry.budget.frameBudgetUs, `${entry.name} mean should stay under budget`);
    assert.ok(entry.budget.p99BudgetPct <= 50, `${entry.name} p99 budget pct should be <= 50%, got ${entry.budget.p99BudgetPct}`);
    assert.equal(entry.checks.budget, true);
    assert.equal(entry.render.minDraws > 0, true);
    assert.equal(entry.render.minInstances > 0, true);
  }
});

test('all Blood XR binaries show zero WASM memory page growth after warmup', () => {
  assert.equal(report.summary.totalGrowthPages, 0);
  for (const entry of report.binaries) {
    assert.equal(entry.memory.growthPages, 0, `${entry.name} grew ${entry.memory.growthPages} WASM pages`);
    assert.equal(entry.memory.afterWarmupPages, entry.memory.finalPages, `${entry.name} page count changed`);
    assert.equal(entry.memory.zeroGrowth, true);
    assert.equal(entry.checks.zeroMemoryGrowth, true);
    assert.ok(entry.memory.pages > 0);
  }
});

test('raw and gzipped sizes are measured for every binary', () => {
  let rawTotal = 0;
  let gzipTotal = 0;
  for (const entry of report.binaries) {
    const module = readFileSync(resolve(root, entry.path));
    const diskBytes = module.length;
    // The chart matches the published manifest. Measure the benchmark with this Node build's
    // zlib, since zlib-ng and zlib produce different byte counts at the same compression level.
    assert.equal(entry.gzipBytes, gzipSync(module, { level: 9 }).length);
    assert.equal(entry.bytes, diskBytes, `${entry.name} raw size should match disk`);
    assert.equal(entry.rawBytes, diskBytes);
    assert.ok(entry.gzipBytes > 0 && entry.gzipBytes < entry.bytes, `${entry.name} gzip size should be smaller than raw`);
    rawTotal += entry.bytes;
    gzipTotal += entry.gzipBytes;
  }
  assert.equal(report.summary.totalBytes, rawTotal);
  assert.equal(report.summary.totalGzipBytes, gzipTotal);
  assert.ok(report.summary.totalGzipBytes < report.summary.totalBytes);
});

test('markdown summary table lists every binary with verdicts and metrics', () => {
  const markdown = formatMarkdownReport(report);
  assert.match(markdown, /\| Binary \| Target \| Raw \(bytes\) \| Gzip \(bytes\) \| Mean \(µs\) \|/);
  assert.match(markdown, /Verdict: PASS/);
  for (const name of expectedBinaries) {
    assert.ok(markdown.includes(`| ${name} |`), `markdown table should include ${name}`);
  }
});

test('failed benchmark verdict counts the failures in a mixed run', () => {
  const mixed = {
    ...report,
    pass: false,
    binaries: report.binaries.slice(0, 3).map((entry, index) => ({ ...entry, pass: index === 0 })),
    summary: { ...report.summary, count: 3, passed: 1, failed: 2 },
  };
  assert.match(formatMarkdownReport(mixed), /Verdict: FAIL — 2\/3 binaries failed the benchmark gate\./);
});

test('CLI --json emits valid JSON and exits zero', () => {
  const result = spawnSync(process.execPath, [toolPath, '--json', '--frames', '600'], {
    cwd: root,
    encoding: 'utf8',
    env: { ...process.env, NO_COLOR: '1' },
  });
  assert.equal(result.status, 0, `CLI failed\n${result.stderr}\n${result.stdout}`);
  const parsed = JSON.parse(result.stdout);
  assert.equal(parsed.benchmark, 'blood-aura-xr-unified-benchmark');
  assert.equal(parsed.pass, true);
  assert.equal(parsed.binaries.length, report.binaries.length);
  for (const entry of parsed.binaries) {
    assert.equal(entry.pass, true, `${entry.name} should pass CLI gate`);
    assert.equal(entry.checks.budget, true);
    assert.equal(entry.checks.zeroMemoryGrowth, true);
    assert.equal(entry.memory.growthPages, 0);
    assert.equal(entry.stats.count, 600);
  }
});

test('CLI human mode prints the markdown summary table', () => {
  const result = spawnSync(process.execPath, [toolPath, '--frames', '600'], {
    cwd: root,
    encoding: 'utf8',
    env: { ...process.env, NO_COLOR: '1' },
  });
  assert.equal(result.status, 0, `CLI failed\n${result.stderr}\n${result.stdout}`);
  assert.match(result.stdout, /\| Binary \| Target \| Raw \(bytes\) \| Gzip \(bytes\) \|/);
  assert.match(result.stdout, /Verdict: PASS/);
  for (const name of expectedBinaries) {
    assert.ok(result.stdout.includes(`| ${name} |`), `CLI table should include ${name}`);
  }
});
