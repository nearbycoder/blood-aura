// Blood Aura — site manifest/stats generator tests.
// Validates collectSiteStats invariants against the live repository, verifies
// deterministic output, and exercises writeSiteStats + the CLI (--out, --check,
// --json, --include-timestamp) in temporary directories.

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
  existsSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';

import {
  CANONICAL_CONSTANTS,
  DEFAULT_OUT_PATH,
  checkSiteStats,
  collectSiteStats,
  serializeSiteStats,
  writeSiteStats,
} from '../tools/generate-site-manifest.mjs';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const TOOL = join(ROOT, 'tools/generate-site-manifest.mjs');
const STATS_PATH = join(ROOT, DEFAULT_OUT_PATH);

function tempDir(t) {
  const dir = mkdtempSync(join(tmpdir(), 'blood-aura-site-stats-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function runCli(args = [], opts = {}) {
  return spawnSync(process.execPath, [TOOL, ...args], {
    cwd: opts.cwd || ROOT,
    encoding: 'utf8',
    timeout: 60000,
  });
}

test('collectSiteStats returns exact protocol invariants', () => {
  const stats = collectSiteStats({ root: ROOT });
  assert.equal(stats.commandsCount, 24);
  assert.equal(stats.modesCount, 5);
  assert.equal(stats.protocolVersion, '1.0.0');
  assert.equal(stats.project, 'Blood Aura');
  assert.equal(stats.schemaVersion, '1.0.0');
});

test('collectSiteStats enumerates all 12 WASM worlds with verified hashes and gzip metrics', () => {
  const stats = collectSiteStats({ root: ROOT });
  assert.equal(stats.wasmWorldsCount, 12);
  assert.equal(stats.wasmWorlds.length, 12);

  let rawSum = 0;
  let gzipSum = 0;
  const ids = [];
  for (const world of stats.wasmWorlds) {
    assert.deepEqual(Object.keys(world).sort(), ['file', 'gzipBytes', 'id', 'rawBytes', 'sha256']);
    assert.equal(world.file, `${world.id}.wasm`);
    assert.match(world.sha256, /^[0-9a-f]{64}$/);
    assert.ok(Number.isInteger(world.rawBytes) && world.rawBytes > 0);
    assert.ok(Number.isInteger(world.gzipBytes) && world.gzipBytes > 0);
    assert.ok(world.gzipBytes < world.rawBytes, `${world.id} gzip should be smaller than raw`);

    const buffer = readFileSync(join(ROOT, 'site/xr', world.file));
    assert.equal(world.rawBytes, buffer.length);
    assert.equal(world.gzipBytes, gzipSync(buffer, { level: 9 }).length);
    assert.equal(world.sha256, createHash('sha256').update(buffer).digest('hex'));
    rawSum += world.rawBytes;
    gzipSum += world.gzipBytes;
    ids.push(world.id);
  }

  assert.deepEqual(ids, [...ids].sort());
  assert.ok(ids.includes('blood-aura'));
  assert.equal(stats.totalRawBytes, rawSum);
  assert.equal(stats.totalGzipBytes, gzipSum);
});

test('collectSiteStats reports Android, site JS, and docs metrics', () => {
  const stats = collectSiteStats({ root: ROOT });
  assert.ok(stats.androidModules >= 8, `expected >= 8 android modules, got ${stats.androidModules}`);
  assert.ok(stats.androidKotlinMainFiles > 0);
  assert.ok(stats.androidKotlinTestFiles > 0);
  assert.equal(
    stats.androidKotlinFiles,
    stats.androidKotlinMainFiles + stats.androidKotlinTestFiles,
  );
  assert.ok(stats.androidCppFiles > 0);
  assert.equal(stats.androidCppFiles, stats.androidCppHeaders + stats.androidCppSources);

  assert.ok(stats.jsModules > 0);
  assert.ok(stats.jsTotalBytes > 0);
  assert.equal(Number.isInteger(stats.jsModules), true);

  assert.equal(stats.docsCount, stats.docs.length);
  assert.ok(stats.docsCount > 0);
  assert.deepEqual(stats.docs, [...stats.docs].sort());
  assert.ok(stats.docs.includes('ARCHITECTURE.md'));
  for (const doc of stats.docs) {
    assert.ok(existsSync(join(ROOT, 'docs', doc)));
  }
});

test('collectSiteStats includes canonical hardware and voice constants', () => {
  const stats = collectSiteStats({ root: ROOT });
  assert.deepEqual(CANONICAL_CONSTANTS, {
    fovDeg: 70,
    resolutionPerEye: '1920x1200',
    ppd: 32,
    maxRefreshHz: 120,
    peakNits: 1050,
    voicesCount: 22,
    languagesCount: 9,
    ttfaMedianMs: 47,
  });
  assert.equal(stats.fovDeg, 70);
  assert.equal(stats.resolutionPerEye, '1920x1200');
  assert.equal(stats.ppd, 32);
  assert.equal(stats.maxRefreshHz, 120);
  assert.equal(stats.peakNits, 1050);
  assert.equal(stats.voicesCount, 22);
  assert.equal(stats.languagesCount, 9);
  assert.equal(stats.ttfaMedianMs, 47);
});

test('collectSiteStats is deterministic and omits timestamps by default', () => {
  const first = collectSiteStats({ root: ROOT });
  const second = collectSiteStats({ root: ROOT });
  assert.deepEqual(first, second);
  assert.equal(serializeSiteStats(first), serializeSiteStats(second));
  assert.equal('generatedAt' in first, false);

  const stamped = collectSiteStats({ root: ROOT, includeTimestamp: true });
  assert.ok(typeof stamped.generatedAt === 'string');
  assert.ok(!Number.isNaN(Date.parse(stamped.generatedAt)));

  const { generatedAt, ...unstamped } = stamped;
  assert.deepEqual(unstamped, first);
});

test('writeSiteStats writes pretty JSON with trailing newline to a custom path', (t) => {
  const dir = tempDir(t);
  const outPath = join(dir, 'nested', 'site-stats.json');
  const stats = writeSiteStats({ root: ROOT, outPath });
  assert.ok(existsSync(outPath));
  const text = readFileSync(outPath, 'utf8');
  assert.ok(text.endsWith('\n'));
  assert.equal(text, serializeSiteStats(stats));
  assert.deepEqual(JSON.parse(text), collectSiteStats({ root: ROOT }));
  // Pretty printed (multi-line, 2-space indent)
  assert.ok(text.includes('\n  "schemaVersion": "1.0.0"'));
});

test('CLI --out writes stats and --check passes, then fails after drift', (t) => {
  const dir = tempDir(t);
  const outPath = join(dir, 'stats.json');

  const write = runCli(['--out', outPath]);
  assert.equal(write.status, 0, write.stderr);
  assert.ok(existsSync(outPath));
  const text = readFileSync(outPath, 'utf8');
  assert.ok(text.endsWith('\n'));
  assert.deepEqual(JSON.parse(text), collectSiteStats({ root: ROOT }));

  const checkOk = runCli(['--out', outPath, '--check']);
  assert.equal(checkOk.status, 0, checkOk.stderr);

  const drifted = { ...JSON.parse(text), commandsCount: 999 };
  writeFileSync(outPath, `${JSON.stringify(drifted, null, 2)}\n`, 'utf8');
  const checkFail = runCli(['--out', outPath, '--check']);
  assert.equal(checkFail.status, 1);
  assert.equal(checkFail.stdout.trim(), '');

  const missing = runCli(['--out', join(dir, 'missing.json'), '--check']);
  assert.equal(missing.status, 1);
});

test('CLI --json prints parseable stats JSON', (t) => {
  const dir = tempDir(t);
  const result = runCli(['--json', '--out', join(dir, 'out.json')]);
  assert.equal(result.status, 0, result.stderr);
  const parsed = JSON.parse(result.stdout);
  assert.deepEqual(parsed, collectSiteStats({ root: ROOT }));
});

test('CLI --include-timestamp adds generatedAt', (t) => {
  const dir = tempDir(t);
  const outPath = join(dir, 'stamped.json');
  const result = runCli(['--out', outPath, '--include-timestamp']);
  assert.equal(result.status, 0, result.stderr);
  const parsed = JSON.parse(readFileSync(outPath, 'utf8'));
  assert.ok(typeof parsed.generatedAt === 'string');
  assert.ok(!Number.isNaN(Date.parse(parsed.generatedAt)));
  const { generatedAt, ...rest } = parsed;
  assert.deepEqual(rest, collectSiteStats({ root: ROOT }));
});

test('collectSiteStats ignores files a local Android build leaves behind', (t) => {
  const direct = collectSiteStats({ root: ROOT });
  const tracked = spawnSync('git', ['ls-files', '--cached', '--others', '--exclude-standard', 'android'], { cwd: ROOT, encoding: 'utf8' });
  if (tracked.status !== 0) return t.skip('needs a git checkout');
  const sources = tracked.stdout.split('\n').filter((file) => file.endsWith('.cpp') && existsSync(join(ROOT, file)));
  assert.equal(direct.androidCppSources, sources.length);
});

test('checked-in site/assets/site-stats.json matches current repository state', () => {
  assert.ok(existsSync(STATS_PATH), 'site/assets/site-stats.json must be generated');
  const check = runCli(['--check']);
  assert.equal(check.status, 0, check.stderr);
  const direct = checkSiteStats({ root: ROOT });
  assert.equal(direct.ok, true, direct.reason || 'checkSiteStats should pass');
});

test('published gzip sizes must agree for each world and add up across zlib versions', t => {
  const outPath = join(tempDir(t), 'stats.json');
  const stats = collectSiteStats({ root: ROOT });
  const check = value => {
    writeFileSync(outPath, JSON.stringify(value));
    return checkSiteStats({ root: ROOT, outPath });
  };
  // A different zlib can change individual sizes. The manifest still has to be consistent.
  const [first, second] = stats.wasmWorlds;
  first.gzipBytes += 100;
  stats.totalGzipBytes += 100;
  assert.equal(check(stats).ok, true);
  stats.totalGzipBytes--;
  assert.equal(check(stats).ok, false);
  stats.totalGzipBytes++;
  first.gzipBytes += 10_000;
  second.gzipBytes -= 10_000;
  const drift = check(stats);
  assert.equal(drift.ok, false);
  assert.ok(drift.reason.includes(first.file));
  assert.equal(check(null).ok, false);
});
