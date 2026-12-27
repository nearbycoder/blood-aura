// Blood Aura — v1.0.0 release readiness preflight test suite.
// Verifies the programmatic preflight runner (fast mode), human report
// formatting, and CLI `--fast --json` output against the live repository.

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { join } from 'node:path';

import { REPO_ROOT } from '../tools/verify-site.mjs';
import {
  formatPreflightReport,
  runReleasePreflight,
} from '../scripts/release-preflight.mjs';

const scriptPath = join(REPO_ROOT, 'scripts', 'release-preflight.mjs');

function runCli(args = []) {
  return spawnSync(process.execPath, [scriptPath, ...args], {
    cwd: REPO_ROOT,
    encoding: 'utf8',
    timeout: 60000,
  });
}

test('runReleasePreflight({ runBench: false }) passes all gates', async () => {
  const result = await runReleasePreflight({ runBench: false });
  assert.equal(result.ok, true, `failing gates: ${JSON.stringify(result.gates.filter((g) => !g.ok))}`);
  assert.equal(result.passedCount, result.totalCount);
  assert.equal(result.totalCount, 4);
  assert.equal(result.gates.length, 4);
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
  assert.deepEqual(ids, ['site-verify', 'lighthouse-budget', 'security-audit', 'manifest-freshness']);
});

test('formatPreflightReport renders a crisp table and ready verdict', async () => {
  const result = await runReleasePreflight({ runBench: false });
  const report = formatPreflightReport(result);
  assert.match(report, /Blood Aura — v1\.0\.0 Release Readiness Preflight/);
  assert.match(report, /Gate\s+Status\s+Time\s+Summary/);
  assert.match(report, /Site Verification\s+PASS/);
  assert.match(report, /Lighthouse Budget Gate\s+PASS/);
  assert.match(report, /Security & Supply-Chain Audit\s+PASS/);
  assert.match(report, /Repo Manifest Freshness\s+PASS/);
  assert.match(report, /Gates: 4\/4 passed/);
  assert.match(report, /Verdict: READY FOR V1\.0\.0 RELEASE/);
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

test('CLI --fast --json exits 0 with valid JSON', () => {
  const proc = runCli(['--fast', '--json']);
  assert.equal(proc.status, 0, `stderr: ${proc.stderr}`);
  const parsed = JSON.parse(proc.stdout);
  assert.equal(parsed.ok, true);
  assert.equal(parsed.totalCount, 4);
  assert.equal(parsed.passedCount, 4);
  assert.equal(parsed.gates.length, 4);
  assert.ok(parsed.gates.every((gate) => gate.ok === true));
  assert.ok(!parsed.gates.some((gate) => gate.id === 'wasm-bench'));
});

test('CLI --help prints usage and exits 0', () => {
  const proc = runCli(['--help']);
  assert.equal(proc.status, 0);
  assert.match(proc.stdout, /Usage:/);
  assert.match(proc.stdout, /--fast/);
  assert.match(proc.stdout, /--json/);
});

test('CLI rejects unknown options with exit code 2', () => {
  const proc = runCli(['--bogus']);
  assert.equal(proc.status, 2);
  assert.match(proc.stderr, /unknown option/);
});
