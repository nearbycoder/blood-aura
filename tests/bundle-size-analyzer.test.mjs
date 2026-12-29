// Blood Aura — bundle size analyzer tests.
// Covers live repository analysis (12 WASM binaries, all budgets passing),
// deterministic report formatting, CLI flags (--json, --help, --strict,
// --root), and synthetic oversize-budget failure detection.

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import {
  mkdirSync,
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
  DEFAULT_BUDGETS,
  analyzeSiteBundles,
  formatBundleReport,
} from '../tools/bundle-size-analyzer.mjs';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const TOOL = join(ROOT, 'tools/bundle-size-analyzer.mjs');

function runCli(args = [], opts = {}) {
  return spawnSync(process.execPath, [TOOL, ...args], {
    cwd: opts.cwd || ROOT,
    encoding: 'utf8',
    timeout: 60000,
  });
}

function makeSyntheticSite(t) {
  const root = mkdtempSync(join(tmpdir(), 'blood-aura-bundle-size-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));

  mkdirSync(join(root, 'site', 'xr'), { recursive: true });
  mkdirSync(join(root, 'site', 'styles'), { recursive: true });
  mkdirSync(join(root, 'site', 'js'), { recursive: true });

  // Incompressible payloads that exceed each gzip budget.
  const hugeWasm = randomBytes(DEFAULT_BUDGETS.wasmGzipBytes + 8 * 1024);
  const hugeHtml = randomBytes(DEFAULT_BUDGETS.indexHtmlGzipBytes + 8 * 1024).toString('base64');
  const hugeCss = randomBytes(DEFAULT_BUDGETS.redesignCssGzipBytes + 8 * 1024).toString('base64');
  writeFileSync(join(root, 'site', 'xr', 'huge.wasm'), hugeWasm);
  writeFileSync(join(root, 'site', 'index.html'), hugeHtml);
  writeFileSync(join(root, 'site', 'styles', 'redesign.css'), hugeCss);
  writeFileSync(join(root, 'site', 'js', 'small.js'), 'export const ok = true;\n');

  return {
    root,
    hugeWasm,
    hugeHtml,
    hugeCss,
  };
}

test('live repo analysis detects 12 WASM binaries and all budgets pass', () => {
  const report = analyzeSiteBundles({ root: ROOT });

  assert.equal(report.ok, true, `budget failures: ${JSON.stringify(report.failures, null, 2)}`);
  assert.equal(report.wasmCount, 12);
  assert.equal(report.wasmFiles.length, 12);
  assert.equal(report.categories.wasm.count, 12);

  // Only top-level site/xr/*.wasm are scanned (not site/xr/host/**).
  for (const wasm of report.wasmFiles) {
    assert.match(wasm.path, /^xr\/[^/]+\.wasm$/);
    assert.equal(wasm.category, 'wasm');
    const buffer = readFileSync(join(ROOT, 'site', wasm.path));
    assert.equal(wasm.rawBytes, buffer.length);
    assert.equal(wasm.gzipBytes, gzipSync(buffer, { level: 9 }).length);
    assert.ok(wasm.gzipBytes < DEFAULT_BUDGETS.wasmGzipBytes, `${wasm.path} should be under WASM budget`);
  }

  const wasmPaths = report.wasmFiles.map((file) => file.path);
  assert.deepEqual(wasmPaths, [...wasmPaths].sort());
  assert.ok(wasmPaths.includes('xr/blood-aura.wasm'));
  assert.ok(wasmPaths.includes('xr/aura-synth.wasm'));
  assert.ok(wasmPaths.includes('xr/aura-earth.wasm'));
  assert.ok(!wasmPaths.some((path) => path.includes('/host/')));

  assert.equal(report.failures.length, 0);
  assert.equal(report.checks.length > 0, true);
  assert.ok(report.checks.every((check) => check.ok));

  const indexCheck = report.checks.find((check) => check.id === 'index-html-gzip');
  assert.ok(indexCheck && indexCheck.ok);
  assert.equal(indexCheck.actualBytes, gzipSync(readFileSync(join(ROOT, 'site/index.html')), { level: 9 }).length);
  assert.equal(indexCheck.limitBytes, DEFAULT_BUDGETS.indexHtmlGzipBytes);

  const redesignCheck = report.checks.find((check) => check.id === 'redesign-css-gzip');
  assert.ok(redesignCheck && redesignCheck.ok);
  assert.equal(redesignCheck.actualBytes, gzipSync(readFileSync(join(ROOT, 'site/styles/redesign.css')), { level: 9 }).length);
  assert.equal(redesignCheck.limitBytes, DEFAULT_BUDGETS.redesignCssGzipBytes);

  const wasmChecks = report.checks.filter((check) => check.kind === 'wasm');
  assert.equal(wasmChecks.length, 12);
  assert.ok(wasmChecks.every((check) => check.ok));
});

test('live repo analysis computes accurate category totals, top largest list, and media raw sizes', () => {
  const report = analyzeSiteBundles({ root: ROOT });

  assert.deepEqual(
    Object.keys(report.categories),
    ['html', 'css', 'js', 'wasm', 'clips', 'posters', 'reel'],
  );

  assert.equal(report.categories.html.count, 4);
  assert.equal(report.categories.css.count, 12);
  assert.ok(report.categories.js.count >= 40, `expected >= 40 JS modules, got ${report.categories.js.count}`);
  assert.equal(report.categories.clips.count, 49);
  assert.equal(report.categories.posters.count, 49);
  assert.equal(report.categories.reel.count, 1);

  // Reel raw size matches the exact file length on disk.
  const reel = readFileSync(join(ROOT, 'site/media/blood-aura-demo-reel.mp4'));
  assert.equal(report.categories.reel.rawBytes, reel.length);
  assert.equal(report.categories.reel.gzipBytes, null);

  // Compressible category totals must equal the sum of their entries.
  for (const category of ['html', 'css', 'js', 'wasm']) {
    const entries = report.files.filter((file) => file.category === category);
    assert.equal(report.categories[category].count, entries.length);
    assert.equal(
      report.categories[category].rawBytes,
      entries.reduce((sum, file) => sum + file.rawBytes, 0),
    );
    assert.equal(
      report.categories[category].gzipBytes,
      entries.reduce((sum, file) => sum + file.gzipBytes, 0),
    );
  }

  // Media totals are exact raw byte sizes.
  for (const category of ['clips', 'posters', 'reel']) {
    const entries = report.files.filter((file) => file.category === category);
    assert.equal(
      report.categories[category].rawBytes,
      entries.reduce((sum, file) => sum + file.rawBytes, 0),
    );
    assert.equal(report.categories[category].gzipBytes, null);
    assert.ok(entries.every((file) => file.gzipBytes === null));
  }

  // Top 10 is constrained to JS/CSS/WASM and sorted by raw size descending.
  assert.equal(report.topLargest.length, 10);
  assert.ok(report.topLargest.every((file) => ['js', 'css', 'wasm'].includes(file.category)));
  for (let i = 1; i < report.topLargest.length; i += 1) {
    const prev = report.topLargest[i - 1];
    const current = report.topLargest[i];
    assert.ok(
      prev.rawBytes > current.rawBytes ||
      (prev.rawBytes === current.rawBytes && prev.path < current.path),
      'topLargest must be sorted deterministically by raw bytes descending',
    );
  }

  const allCandidates = report.files
    .filter((file) => ['js', 'css', 'wasm'].includes(file.category))
    .sort((a, b) => b.rawBytes - a.rawBytes || (a.path < b.path ? -1 : 1));
  assert.deepEqual(
    report.topLargest.map((file) => file.path),
    allCandidates.slice(0, 10).map((file) => file.path),
  );

  // Totals add up.
  assert.equal(
    report.totals.rawBytes,
    Object.values(report.categories).reduce((sum, category) => sum + category.rawBytes, 0),
  );
  assert.equal(
    report.totals.gzipBytes,
    Object.values(report.categories).reduce((sum, category) => sum + (category.gzipBytes ?? 0), 0),
  );
  assert.equal(
    report.totals.mediaRawBytes,
    report.categories.clips.rawBytes + report.categories.posters.rawBytes + report.categories.reel.rawBytes,
  );
  assert.equal(
    report.totals.rawBytes,
    report.totals.compressibleRawBytes + report.totals.mediaRawBytes,
  );
  assert.equal(report.totals.files, report.files.length);
});

test('formatBundleReport renders a deterministic human-readable report', () => {
  const report = analyzeSiteBundles({ root: ROOT });
  const formatted = formatBundleReport(report);

  assert.equal(formatted, formatBundleReport(report));
  assert.match(formatted, /Blood Aura — Bundle Size Report/);
  assert.match(formatted, /Status: PASS/);
  assert.match(formatted, /WASM binaries: 12/);
  assert.match(formatted, /Categories:/);
  assert.match(formatted, /Top 10 largest JS\/CSS\/WASM files/);
  assert.match(formatted, /Budget checks \(/);
  assert.match(formatted, /xr\/blood-aura\.wasm/);
  assert.match(formatted, /index\.html/);
  assert.match(formatted, /styles\/redesign\.css/);
  assert.doesNotMatch(formatted, /FAIL/);
  assert.throws(() => formatBundleReport(null), TypeError);
});

test('CLI --strict exits 0 on the live repository', () => {
  const result = runCli(['--strict']);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /Status: PASS/);
  assert.match(result.stdout, /WASM binaries: 12/);
});

test('CLI --json emits parseable report with 12 WASM binaries and passing budgets', () => {
  const result = runCli(['--json']);
  assert.equal(result.status, 0, result.stderr);

  const parsed = JSON.parse(result.stdout);
  assert.equal(parsed.ok, true);
  assert.equal(parsed.wasmCount, 12);
  assert.equal(parsed.wasmFiles.length, 12);
  assert.equal(parsed.categories.wasm.count, 12);
  assert.equal(parsed.failures.length, 0);
  assert.equal(parsed.topLargest.length, 10);
  assert.ok(parsed.checks.length > 0);
  assert.ok(parsed.checks.every((check) => check.ok === true));
  assert.deepEqual(parsed.budgets, DEFAULT_BUDGETS);
});

test('CLI --help exits 0 and documents supported flags and budgets', () => {
  const result = runCli(['--help']);
  assert.equal(result.status, 0);
  assert.match(result.stdout, /Usage:/);
  assert.match(result.stdout, /--root/);
  assert.match(result.stdout, /--json/);
  assert.match(result.stdout, /--strict/);
  assert.match(result.stdout, /--help/);
  assert.match(result.stdout, /120 KiB/);
  assert.match(result.stdout, /45 KiB/);
  assert.match(result.stdout, /25 KiB/);
});

test('CLI rejects unknown options and missing --root values', () => {
  const unknown = runCli(['--not-a-flag']);
  assert.equal(unknown.status, 2);
  assert.match(unknown.stderr, /Unknown option/);

  const missingRoot = runCli(['--root']);
  assert.equal(missingRoot.status, 2);
  assert.match(missingRoot.stderr, /--root requires a path/);
});

test('synthetic oversize bundles fail the budget checks', (t) => {
  const { root, hugeWasm, hugeHtml, hugeCss } = makeSyntheticSite(t);
  const report = analyzeSiteBundles({ root });

  assert.equal(report.ok, false);
  assert.equal(report.wasmCount, 1);
  assert.equal(report.wasmFiles[0].path, 'xr/huge.wasm');
  assert.equal(report.wasmFiles[0].rawBytes, hugeWasm.length);
  assert.equal(report.wasmFiles[0].gzipBytes, gzipSync(hugeWasm, { level: 9 }).length);
  assert.ok(report.wasmFiles[0].gzipBytes >= DEFAULT_BUDGETS.wasmGzipBytes);

  const failures = new Map(report.failures.map((check) => [check.id, check]));
  assert.ok(failures.has('wasm-gzip:xr/huge.wasm'));
  assert.ok(failures.has('index-html-gzip'));
  assert.ok(failures.has('redesign-css-gzip'));
  assert.ok(failures.has('css-gzip:styles/redesign.css'));
  assert.ok(!failures.has('js-gzip:js/small.js'));

  const wasmFailure = failures.get('wasm-gzip:xr/huge.wasm');
  assert.equal(wasmFailure.ok, false);
  assert.equal(wasmFailure.limitBytes, DEFAULT_BUDGETS.wasmGzipBytes);
  assert.ok(wasmFailure.actualBytes >= wasmFailure.limitBytes);
  assert.match(wasmFailure.message, /exceeds/);

  const htmlFailure = failures.get('index-html-gzip');
  assert.equal(htmlFailure.actualBytes, gzipSync(Buffer.from(hugeHtml), { level: 9 }).length);
  assert.ok(htmlFailure.actualBytes >= DEFAULT_BUDGETS.indexHtmlGzipBytes);

  const cssFailure = failures.get('redesign-css-gzip');
  assert.equal(cssFailure.actualBytes, gzipSync(Buffer.from(hugeCss), { level: 9 }).length);
  assert.ok(cssFailure.actualBytes >= DEFAULT_BUDGETS.redesignCssGzipBytes);

  // Category totals still reflect the synthetic site precisely.
  assert.equal(report.categories.wasm.rawBytes, hugeWasm.length);
  assert.equal(report.categories.html.rawBytes, Buffer.byteLength(hugeHtml));
  assert.equal(report.categories.css.rawBytes, Buffer.byteLength(hugeCss));
  assert.equal(report.categories.js.count, 1);
  assert.equal(report.categories.clips.count, 0);
  assert.equal(report.categories.reel.count, 0);

  const formatted = formatBundleReport(report);
  assert.match(formatted, /Status: FAIL/);
  assert.match(formatted, /Failures: /);
  assert.match(formatted, /exceeds/);
});

test('CLI --strict on synthetic oversize bundles exits 1, non-strict exits 0', (t) => {
  const { root } = makeSyntheticSite(t);

  const strict = runCli(['--root', root, '--strict']);
  assert.equal(strict.status, 1, strict.stderr);
  assert.match(strict.stdout, /Status: FAIL/);
  assert.match(strict.stdout, /xr\/huge\.wasm/);

  const nonStrict = runCli(['--root', root]);
  assert.equal(nonStrict.status, 0, nonStrict.stderr);
  assert.match(nonStrict.stdout, /Status: FAIL/);

  const jsonStrict = runCli(['--root', root, '--json', '--strict']);
  assert.equal(jsonStrict.status, 1);
  const parsed = JSON.parse(jsonStrict.stdout);
  assert.equal(parsed.ok, false);
  assert.ok(parsed.failures.some((check) => check.id === 'wasm-gzip:xr/huge.wasm'));
  assert.ok(parsed.failures.some((check) => check.id === 'index-html-gzip'));
  assert.ok(parsed.failures.some((check) => check.id === 'redesign-css-gzip'));
});

test('custom budgets can relax or tighten the gate', (t) => {
  const { root } = makeSyntheticSite(t);

  const stillFails = analyzeSiteBundles({
    root,
    budgets: { wasmGzipBytes: 1024 * 1024 },
  });
  // WASM budget is now satisfied, but index.html and redesign.css still fail.
  assert.equal(stillFails.ok, false);
  assert.equal(
    stillFails.checks.find((check) => check.id === 'wasm-gzip:xr/huge.wasm').ok,
    true,
  );

  const allRelaxed = analyzeSiteBundles({
    root,
    budgets: {
      wasmGzipBytes: 1024 * 1024,
      indexHtmlGzipBytes: 1024 * 1024,
      redesignCssGzipBytes: 1024 * 1024,
      cssGzipBytes: 1024 * 1024,
      jsGzipBytes: 1024 * 1024,
    },
  });
  assert.equal(allRelaxed.ok, true);
  assert.equal(allRelaxed.failures.length, 0);
});
