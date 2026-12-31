// Blood Aura — release readiness preflight test suite.
// Verifies the programmatic preflight runner (fast + perf modes), human report
// formatting, and CLI `--fast --json` output against the live repository.

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { cpSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { writeSiteStats } from '../tools/generate-site-manifest.mjs';
import { REPO_ROOT } from '../tools/verify-site.mjs';
import {
  formatPreflightReport,
  runReleasePreflight,
} from '../scripts/release-preflight.mjs';

const { version } = JSON.parse(readFileSync(join(REPO_ROOT, 'package.json'), 'utf8'));
const scriptPath = join(REPO_ROOT, 'scripts', 'release-preflight.mjs');

function runCli(args = []) {
  return spawnSync(process.execPath, [scriptPath, ...args], {
    cwd: REPO_ROOT,
    encoding: 'utf8',
    timeout: 60000,
  });
}

test('runReleasePreflight({ runBench: false }) passes all fast gates', async () => {
  const result = await runReleasePreflight({ runBench: false });
  assert.equal(result.ok, true, `failing gates: ${JSON.stringify(result.gates.filter((g) => !g.ok))}`);
  assert.equal(result.passedCount, result.totalCount);
  assert.equal(result.totalCount, 5);
  assert.equal(result.gates.length, 5);
  assert.ok(result.durationMs >= 0);
  for (const gate of result.gates) {
    assert.equal(gate.ok, true, `${gate.id}: ${gate.summary}`);
    assert.equal(typeof gate.id, 'string');
    assert.equal(typeof gate.label, 'string');
    assert.equal(typeof gate.summary, 'string');
    assert.ok(gate.summary.length > 0);
    assert.ok(gate.durationMs >= 0);
  }
  const ids = result.gates.map((gate) => gate.id);
  assert.deepEqual(ids, [
    'site-verify',
    'lighthouse-budget',
    'security-audit',
    'manifest-freshness',
    'bundle-size',
  ]);
  const manifest = result.gates.find((gate) => gate.id === 'manifest-freshness');
  assert.match(manifest.summary, /\b(1[2-9]|[2-9]\d+) WASM worlds\b/);
  const bundle = result.gates.find((gate) => gate.id === 'bundle-size');
  assert.match(bundle.summary, /\b(1[2-9]|[2-9]\d+) WASM worlds\b/);
  assert.doesNotMatch(result.gates.map((gate) => gate.id).join(','), /perf-regression|wasm-bench/);
});

test('runReleasePreflight({ runBench: false, runPerf: true }) includes the perf regression gate', async () => {
  const result = await runReleasePreflight({ runBench: false, runPerf: true });
  assert.equal(result.ok, true, `failing gates: ${JSON.stringify(result.gates.filter((g) => !g.ok))}`);
  assert.equal(result.totalCount, 6);
  const ids = result.gates.map((gate) => gate.id);
  assert.deepEqual(ids, [
    'site-verify',
    'lighthouse-budget',
    'security-audit',
    'manifest-freshness',
    'bundle-size',
    'perf-regression',
  ]);
  const perf = result.gates.find((gate) => gate.id === 'perf-regression');
  assert.equal(perf.ok, true, perf.summary);
  assert.match(perf.summary, /within p99 SLA/);
  assert.match(perf.summary, /\b(1[2-9]|[2-9]\d+) WASM worlds\b/);
});

test('the release benchmark measures a full p99 sample for each world', async () => {
  const result = await runReleasePreflight({ runBench: true, runPerf: false });
  const bench = result.gates.find(gate => gate.id === 'wasm-bench');
  assert.equal(bench.ok, true, bench.summary);
  assert.match(bench.summary, /12\/12 binaries within budget/);
  assert.match(bench.summary, /1000 frames each/);
});

test('preflight names every damaged world even when every module and file count still matches', async t => {
  const root = mkdtempSync(join(tmpdir(), 'aura-damaged-world-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  cpSync(join(REPO_ROOT, 'workspace.blood'), join(root, 'workspace.blood'));
  const protocol = 'shared/protocol/aura_commands.json';
  cpSync(join(REPO_ROOT, protocol), join(root, protocol));
  for (let i = 0; i < 8; i++) {
    const dir = join(root, 'android', String(i));
    mkdirSync(dir, { recursive: true });
    writeFileSync(join(dir, 'build.gradle.kts'), '');
  }
  for (const file of readdirSync(join(REPO_ROOT, 'site/xr'))) {
    if (file.endsWith('.wasm')) cpSync(join(REPO_ROOT, 'site/xr', file), join(root, 'site/xr', file));
  }
  writeSiteStats({ root });
  for (const name of ['aura-zen.wasm', 'blood-aura.wasm']) {
    const file = join(root, 'site/xr', name);
    const bytes = readFileSync(file);
    bytes[0] = 1;
    writeFileSync(file, bytes);
  }

  const report = await runReleasePreflight({ root });
  const gate = id => report.gates.find(g => g.id === id);
  assert.equal(gate('manifest-freshness').ok, false);
  assert.match(gate('manifest-freshness').summary, /aura-zen\.wasm/);
  for (const id of ['perf-regression', 'wasm-bench']) {
    assert.equal(gate(id).ok, false);
    assert.match(gate(id).summary, /aura-zen/);
    assert.match(gate(id).summary, /blood-aura/);
    assert.doesNotMatch(gate(id).summary, /\+0 page growth|requires >= 12/);
  }
});

test('formatPreflightReport renders a crisp table and ready verdict', async () => {
  const result = await runReleasePreflight({ runBench: false });
  const report = formatPreflightReport(result);
  assert.ok(report.includes('Blood Aura — v' + version + ' Release Readiness Preflight'));
  assert.match(report, /Gate\s+Status\s+Time\s+Summary/);
  assert.match(report, /Site Verification\s+PASS/);
  assert.match(report, /Lighthouse Budget Gate\s+PASS/);
  assert.match(report, /Security & Supply-Chain Audit\s+PASS/);
  assert.match(report, /Repo Manifest Freshness\s+PASS/);
  assert.match(report, /Bundle Size Budget Gate\s+PASS/);
  assert.match(report, /Gates: 5\/5 passed/);
  assert.ok(report.includes('Verdict: READY FOR V' + version + ' RELEASE'));
  assert.doesNotMatch(report, /BLOCKED/);
});

test('formatPreflightReport renders BLOCKED when a gate fails', () => {
  const report = formatPreflightReport({
    ok: false,
    passedCount: 1,
    totalCount: 2,
    durationMs: 12,
    gates: [
      { id: 'a', label: 'Passing Gate', ok: true, summary: 'ok', durationMs: 5 },
      { id: 'b', label: 'Failing Gate', ok: false, summary: 'boom', durationMs: 7 },
    ],
  });
  assert.match(report, /Passing Gate\s+PASS/);
  assert.match(report, /Failing Gate\s+FAIL/);
  assert.match(report, /Gates: 1\/2 passed/);
  assert.match(report, /Verdict: BLOCKED/);
});

test('CLI --fast --json exits 0 with valid JSON and skips slow gates', () => {
  const proc = runCli(['--fast', '--json']);
  assert.equal(proc.status, 0, `stderr: ${proc.stderr}`);
  const parsed = JSON.parse(proc.stdout);
  assert.equal(parsed.ok, true);
  assert.equal(parsed.totalCount, 5);
  assert.equal(parsed.passedCount, 5);
  assert.equal(parsed.gates.length, 5);
  assert.ok(parsed.gates.every((gate) => gate.ok === true));
  assert.ok(!parsed.gates.some((gate) => gate.id === 'wasm-bench'));
  assert.ok(!parsed.gates.some((gate) => gate.id === 'perf-regression'));
});

test('CLI --help prints usage and exits 0', () => {
  const proc = runCli(['--help']);
  assert.equal(proc.status, 0);
  assert.match(proc.stdout, /Usage:/);
  assert.match(proc.stdout, /--fast/);
  assert.match(proc.stdout, /--json/);
  assert.ok(proc.stdout.includes('v' + version));
  assert.match(proc.stdout, /Bundle Size Budget Gate/);
  assert.match(proc.stdout, /Performance Regression Gate/);
  assert.match(proc.stdout, /All-12-WASM Benchmark Gate/);
});

test('CLI rejects unknown options with exit code 2', () => {
  const proc = runCli(['--bogus']);
  assert.equal(proc.status, 2);
  assert.match(proc.stderr, /unknown option/);
});
