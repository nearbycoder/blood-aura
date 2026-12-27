#!/usr/bin/env node
// Blood Aura — static bundle size analyzer + gzip budget gate.
//
// Zero dependencies. Measures exact raw byte sizes for every shipped static
// asset and gzip-compressed sizes for text (HTML/CSS/JS) and WASM binaries,
// then enforces per-file gzip budgets.
//
// Usage:
//   node tools/bundle-size-analyzer.mjs
//   node tools/bundle-size-analyzer.mjs --json
//   node tools/bundle-size-analyzer.mjs --strict
//   node tools/bundle-size-analyzer.mjs --root <path> [--json] [--strict]
//   node tools/bundle-size-analyzer.mjs --help
//
// Exports:
//   DEFAULT_BUDGETS
//   analyzeSiteBundles({ root, budgets })
//   formatBundleReport(report)

import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { join, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';

export const REPO_ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));

const KB = 1024;

/** Per-file gzip budgets for the static Blood Aura site (bytes). */
export const DEFAULT_BUDGETS = Object.freeze({
  wasmGzipBytes: 120 * KB,
  indexHtmlGzipBytes: 45 * KB,
  redesignCssGzipBytes: 25 * KB,
  cssGzipBytes: 25 * KB,
  jsGzipBytes: 45 * KB,
});

const CATEGORY_ORDER = Object.freeze([
  'html', 'css', 'js', 'wasm', 'clips', 'posters', 'reel',
]);

const COMPRESSIBLE_CATEGORIES = new Set(['html', 'css', 'js', 'wasm']);
const TOP_CATEGORIES = new Set(['js', 'css', 'wasm']);

const compareStrings = (a, b) => (a < b ? -1 : a > b ? 1 : 0);
const toPosix = (value) => value.split(sep).join('/');

function listFiles(dir, predicate) {
  if (!existsSync(dir)) return [];
  let entries;
  try {
    entries = readdirSync(dir, { withFileTypes: true });
  } catch {
    return [];
  }
  return entries
    .filter((entry) => entry.isFile() && predicate(entry.name))
    .map((entry) => entry.name)
    .sort(compareStrings);
}

function gzipBytes(buffer) {
  return gzipSync(buffer, { level: 9 }).length;
}

function readTextEntry(siteDir, relPath, category) {
  const full = join(siteDir, relPath);
  const buffer = readFileSync(full);
  return {
    path: toPosix(relPath),
    category,
    rawBytes: buffer.length,
    gzipBytes: gzipBytes(buffer),
  };
}

function statBinaryEntry(siteDir, relPath, category) {
  const full = join(siteDir, relPath);
  const info = statSync(full);
  return {
    path: toPosix(relPath),
    category,
    rawBytes: info.size,
    gzipBytes: null,
  };
}

function normalizeBudgets(input = {}) {
  const budgets = { ...DEFAULT_BUDGETS };
  for (const key of Object.keys(DEFAULT_BUDGETS)) {
    const value = input[key];
    if (typeof value === 'number' && Number.isFinite(value) && value >= 0) {
      budgets[key] = value;
    }
  }
  return budgets;
}

function buildCheck({ id, kind, target, actualBytes, limitBytes }) {
  const present = typeof actualBytes === 'number' && Number.isFinite(actualBytes);
  const ok = present && actualBytes < limitBytes;
  const targetLabel = target || kind;
  const message = present
    ? ok
      ? `${targetLabel}: ${actualBytes} B gzip < ${limitBytes} B budget`
      : `${targetLabel}: ${actualBytes} B gzip exceeds ${limitBytes} B budget`
    : `${targetLabel}: missing required file`;
  return {
    id,
    kind,
    target: targetLabel,
    actualBytes: present ? actualBytes : null,
    limitBytes,
    ok,
    message,
  };
}

function emptyCategory() {
  return { count: 0, rawBytes: 0, gzipBytes: 0, files: [] };
}

/**
 * Analyze the static site under `<root>/site`.
 *
 * @param {{ root?: string, budgets?: Partial<typeof DEFAULT_BUDGETS> }} [options]
 */
export function analyzeSiteBundles(options = {}) {
  const root = resolve(options.root || REPO_ROOT);
  const siteDir = join(root, 'site');
  const budgets = normalizeBudgets(options.budgets);

  const categories = {};
  for (const name of CATEGORY_ORDER) {
    categories[name] = emptyCategory();
    if (!COMPRESSIBLE_CATEGORIES.has(name)) categories[name].gzipBytes = null;
  }

  const files = [];
  const addEntry = (entry) => {
    files.push(entry);
    const category = categories[entry.category];
    category.count += 1;
    category.rawBytes += entry.rawBytes;
    if (COMPRESSIBLE_CATEGORIES.has(entry.category)) {
      category.gzipBytes += entry.gzipBytes;
    }
    category.files.push(entry.path);
  };

  const scanTextCategory = (category, subdir, extension) => {
    const dir = subdir ? join(siteDir, subdir) : siteDir;
    for (const name of listFiles(dir, (file) => file.endsWith(extension))) {
      const relPath = subdir ? `${subdir}/${name}` : name;
      addEntry(readTextEntry(siteDir, relPath, category));
    }
  };

  const scanBinaryCategory = (category, subdir, extension) => {
    if (!subdir) return;
    const dir = join(siteDir, subdir);
    for (const name of listFiles(dir, (file) => file.endsWith(extension))) {
      addEntry(statBinaryEntry(siteDir, `${subdir}/${name}`, category));
    }
  };

  scanTextCategory('html', '', '.html');
  scanTextCategory('css', 'styles', '.css');
  scanTextCategory('js', 'js', '.js');
  scanTextCategory('wasm', 'xr', '.wasm');
  scanBinaryCategory('clips', 'media/clips', '.mp4');
  scanBinaryCategory('posters', 'media/posters', '.webp');

  const reelRel = 'media/blood-aura-demo-reel.mp4';
  if (existsSync(join(siteDir, reelRel))) {
    addEntry(statBinaryEntry(siteDir, reelRel, 'reel'));
  }

  files.sort((a, b) => compareStrings(a.path, b.path));

  const wasmFiles = files.filter((file) => file.category === 'wasm');
  const topLargest = files
    .filter((file) => TOP_CATEGORIES.has(file.category))
    .sort((a, b) => b.rawBytes - a.rawBytes || compareStrings(a.path, b.path))
    .slice(0, 10)
    .map((file) => ({ ...file }));

  const byPath = new Map(files.map((file) => [file.path, file]));
  const checks = [];

  const indexHtml = byPath.get('index.html');
  checks.push(buildCheck({
    id: 'index-html-gzip',
    kind: 'html',
    target: 'index.html',
    actualBytes: indexHtml?.gzipBytes,
    limitBytes: budgets.indexHtmlGzipBytes,
  }));

  const redesignCss = byPath.get('styles/redesign.css');
  checks.push(buildCheck({
    id: 'redesign-css-gzip',
    kind: 'css',
    target: 'styles/redesign.css',
    actualBytes: redesignCss?.gzipBytes,
    limitBytes: budgets.redesignCssGzipBytes,
  }));

  for (const file of files.filter((entry) => entry.category === 'css')) {
    checks.push(buildCheck({
      id: `css-gzip:${file.path}`,
      kind: 'css',
      target: file.path,
      actualBytes: file.gzipBytes,
      limitBytes: budgets.cssGzipBytes,
    }));
  }

  for (const file of files.filter((entry) => entry.category === 'js')) {
    checks.push(buildCheck({
      id: `js-gzip:${file.path}`,
      kind: 'js',
      target: file.path,
      actualBytes: file.gzipBytes,
      limitBytes: budgets.jsGzipBytes,
    }));
  }

  for (const file of wasmFiles) {
    checks.push(buildCheck({
      id: `wasm-gzip:${file.path}`,
      kind: 'wasm',
      target: file.path,
      actualBytes: file.gzipBytes,
      limitBytes: budgets.wasmGzipBytes,
    }));
  }

  const failures = checks.filter((check) => !check.ok);

  let rawBytes = 0;
  let gzipBytesTotal = 0;
  let mediaRawBytes = 0;
  let compressibleRawBytes = 0;
  for (const file of files) {
    rawBytes += file.rawBytes;
    if (COMPRESSIBLE_CATEGORIES.has(file.category)) {
      compressibleRawBytes += file.rawBytes;
      gzipBytesTotal += file.gzipBytes;
    } else {
      mediaRawBytes += file.rawBytes;
    }
  }

  return {
    ok: failures.length === 0,
    root,
    siteDir,
    budgets,
    wasmCount: wasmFiles.length,
    wasmFiles: wasmFiles.map((file) => ({ ...file })),
    categories,
    files,
    topLargest,
    totals: {
      files: files.length,
      rawBytes,
      gzipBytes: gzipBytesTotal,
      mediaRawBytes,
      compressibleRawBytes,
    },
    checks,
    failures,
  };
}

const formatBytes = (bytes) => {
  if (bytes === null || typeof bytes !== 'number') return '—';
  const rounded = (bytes / KB).toFixed(1);
  return `${String(bytes).replace(/\B(?=(\d{3})+(?!\d))/g, ',')} B (${rounded} KB)`;
};

const formatCount = (count) => String(count).replace(/\B(?=(\d{3})+(?!\d))/g, ',');

/**
 * Render a deterministic human-readable report.
 *
 * @param {ReturnType<typeof analyzeSiteBundles>} report
 * @returns {string}
 */
export function formatBundleReport(report) {
  if (!report || typeof report !== 'object') {
    throw new TypeError('formatBundleReport expects a report object');
  }

  const lines = [];
  const passedChecks = report.checks.filter((check) => check.ok).length;

  lines.push('Blood Aura — Bundle Size Report');
  lines.push(`Root: ${report.root}`);
  lines.push(`Status: ${report.ok ? 'PASS' : 'FAIL'} (${passedChecks}/${report.checks.length} budget checks passed)`);
  lines.push('');

  lines.push('Categories:');
  for (const name of CATEGORY_ORDER) {
    const category = report.categories?.[name];
    if (!category) continue;
    const gzipLabel = category.gzipBytes === null
      ? 'gzip n/a'
      : `gzip ${formatCount(category.gzipBytes)} B`;
    lines.push(
      `  ${name.padEnd(8)} ${String(category.count).padStart(3)} file(s)  ` +
      `raw ${formatCount(category.rawBytes).padStart(11)} B  ${gzipLabel}`,
    );
  }

  const totals = report.totals;
  lines.push('');
  lines.push(
    `Totals: ${totals.files} files, raw ${formatBytes(totals.rawBytes)}, ` +
    `text/WASM gzip ${formatBytes(totals.gzipBytes)}, media raw ${formatBytes(totals.mediaRawBytes)}`,
  );
  lines.push(`WASM binaries: ${report.wasmCount}`);

  lines.push('');
  lines.push(`Top ${report.topLargest.length} largest JS/CSS/WASM files (by raw bytes):`);
  if (report.topLargest.length === 0) {
    lines.push('  (none)');
  } else {
    report.topLargest.forEach((file, index) => {
      lines.push(
        `  ${String(index + 1).padStart(2)}. ${file.path}  ` +
        `raw ${formatBytes(file.rawBytes)}, gzip ${formatBytes(file.gzipBytes)}`,
      );
    });
  }

  lines.push('');
  lines.push(`Budget checks (${passedChecks}/${report.checks.length} passed):`);
  for (const check of report.checks) {
    lines.push(`  ${check.ok ? 'PASS' : 'FAIL'}  ${check.message}`);
  }

  if (report.failures.length > 0) {
    lines.push('');
    lines.push(`Failures: ${report.failures.length}`);
    for (const failure of report.failures) {
      lines.push(`  - ${failure.message}`);
    }
  }

  return lines.join('\n');
}

const HELP = `Blood Aura — bundle size analyzer

Usage:
  node tools/bundle-size-analyzer.mjs [options]

Options:
  --root <path>   Repository root containing site/ (default: repo root)
  --json          Print the full analysis report as JSON
  --strict        Exit with code 1 if any gzip budget fails
  --help, -h      Show this help and exit

Budgets:
  Every site/xr/*.wasm gzip < ${DEFAULT_BUDGETS.wasmGzipBytes / KB} KB
  site/index.html gzip < ${DEFAULT_BUDGETS.indexHtmlGzipBytes / KB} KB
  site/styles/redesign.css gzip < ${DEFAULT_BUDGETS.redesignCssGzipBytes / KB} KB
  Every site/styles/*.css gzip < ${DEFAULT_BUDGETS.cssGzipBytes / KB} KB
  Every site/js/*.js gzip < ${DEFAULT_BUDGETS.jsGzipBytes / KB} KB
`;

export function parseCliArgs(argv) {
  const options = { root: REPO_ROOT, json: false, strict: false, help: false };
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--help' || arg === '-h') {
      options.help = true;
    } else if (arg === '--json') {
      options.json = true;
    } else if (arg === '--strict') {
      options.strict = true;
    } else if (arg === '--root') {
      const value = argv[i + 1];
      if (!value || value.startsWith('--')) {
        throw new Error('--root requires a path');
      }
      options.root = value;
      i += 1;
    } else if (arg.startsWith('--root=')) {
      const value = arg.slice('--root='.length);
      if (!value) throw new Error('--root requires a path');
      options.root = value;
    } else {
      throw new Error(`Unknown option: ${arg}`);
    }
  }
  return options;
}

function main(argv = process.argv.slice(2)) {
  let options;
  try {
    options = parseCliArgs(argv);
  } catch (error) {
    process.stderr.write(`${error.message}\n\n${HELP}`);
    return 2;
  }

  if (options.help) {
    process.stdout.write(HELP);
    return 0;
  }

  const report = analyzeSiteBundles({ root: options.root });
  if (options.json) {
    process.stdout.write(`${JSON.stringify(report, null, 2)}\n`);
  } else {
    process.stdout.write(`${formatBundleReport(report)}\n`);
  }

  if (!report.ok) {
    if (options.strict) return 1;
    if (!options.json) {
      process.stderr.write(`\nBundle size budget failed (${report.failures.length} check(s)).\n`);
    }
  }
  return 0;
}

const isDirectRun = (() => {
  if (!process.argv[1]) return false;
  try {
    return resolve(process.argv[1]) === fileURLToPath(import.meta.url);
  } catch {
    return false;
  }
})();

if (isDirectRun) {
  process.exitCode = main();
}
