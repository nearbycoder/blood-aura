// Blood Aura — static Lighthouse-style budget gate test suite.
// Audits the real `site/` directory and exercises synthetic temp-directory
// fixtures for every performance, accessibility and best-practices rule.

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import {
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  DEFAULT_BUDGETS,
  REPO_ROOT,
  auditSiteBudgets,
} from '../tools/lighthouse-budget.mjs';

const toolPath = join(REPO_ROOT, 'tools', 'lighthouse-budget.mjs');

function runCli(args = [], { cwd = REPO_ROOT } = {}) {
  return spawnSync(process.execPath, [toolPath, ...args], {
    cwd,
    encoding: 'utf8',
    timeout: 30000,
  });
}

function makeTempSite(t) {
  const dir = mkdtempSync(join(tmpdir(), 'blood-aura-lighthouse-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));

  const files = {
    'index.html': `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Blood Aura Fixture — Spatial OS</title>
  <meta name="description" content="Synthetic static site fixture for budget tests.">
  <link rel="stylesheet" href="./styles/site.css">
</head>
<body>
  <main>
    <img src="./assets/icon.svg" alt="Blood Aura brand mark">
    <svg role="img" aria-label="Aura icon"><path d="M0 0h1v1z"/></svg>
    <svg aria-hidden="true"><path d="M0 0h1v1z"/></svg>
    <a href="https://example.com/" target="_blank" rel="noopener noreferrer">External</a>
  </main>
  <script src="./js/site.js"></script>
</body>
</html>
`,
    'styles/site.css': `:root { color-scheme: dark; }
@media (prefers-reduced-motion: reduce) {
  *, *::before, *::after { animation: none !important; transition: none !important; }
}
`,
    'js/site.js': `export const ready = true;\n`,
    '.nojekyll': '',
  };

  for (const [rel, content] of Object.entries(files)) {
    const full = join(dir, rel);
    mkdirSync(dirname(full), { recursive: true });
    writeFileSync(full, content);
  }

  // Twelve tiny synthetic WASM binaries mirror the Blood XR world bundle layout.
  const wasm = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
  mkdirSync(join(dir, 'xr'), { recursive: true });
  for (let i = 1; i <= 12; i++) {
    writeFileSync(join(dir, 'xr', `fixture-world-${i}.wasm`), wasm);
  }

  return dir;
}

function writeSiteFile(dir, rel, content) {
  const full = join(dir, rel);
  mkdirSync(dirname(full), { recursive: true });
  writeFileSync(full, content);
  return full;
}

function replaceIndex(dir, search, replacement) {
  const indexPath = join(dir, 'index.html');
  const html = readFileSync(indexPath, 'utf8');
  assert.ok(html.includes(search), `fixture index.html should contain ${search}`);
  writeFileSync(indexPath, html.replace(search, replacement));
}

function findError(result, id) {
  return result.errors.find((error) => error.id === id);
}

test('real site passes every performance, accessibility and best-practices budget', () => {
  const result = auditSiteBudgets({ siteDir: join(REPO_ROOT, 'site') });

  assert.equal(
    result.ok,
    true,
    `audit failed: ${result.errors.map((error) => error.message).join('; ')}`,
  );
  assert.equal(result.errors.length, 0);
  assert.equal(result.warnings.length, 0);
  assert.ok(result.score >= 90, `expected score >= 90, got ${result.score}`);
  assert.equal(result.score, 100);
  assert.ok(result.score >= 0 && result.score <= 100);
  assert.equal(result.metrics.wasmCount, 12);
  assert.ok(result.metrics.indexHtmlGzipBytes <= DEFAULT_BUDGETS.indexHtmlGzipBytes);
  assert.ok(result.metrics.cssMaxGzipBytes <= DEFAULT_BUDGETS.cssFileGzipBytes);
  assert.ok(result.metrics.jsMaxGzipBytes <= DEFAULT_BUDGETS.jsFileGzipBytes);
  assert.ok(result.metrics.wasmTotalGzipBytes <= DEFAULT_BUDGETS.wasmTotalGzipBytes);
  assert.equal(result.metrics.renderBlockingExternalScripts, 0);

  // Structured result contract.
  assert.ok(Array.isArray(result.checks));
  assert.ok(result.checks.length >= 15);
  assert.ok(Array.isArray(result.warnings));
  assert.ok(Array.isArray(result.errors));
  for (const check of result.checks) {
    assert.ok(['pass', 'warn', 'fail'].includes(check.status));
    assert.equal(typeof check.id, 'string');
    assert.equal(typeof check.label, 'string');
    assert.ok(['performance', 'accessibility', 'bestPractices'].includes(check.category));
  }
  assert.equal(typeof result.categories.performance.score, 'number');
  assert.equal(typeof result.categories.accessibility.score, 'number');
  assert.equal(typeof result.categories.bestPractices.score, 'number');
  assert.ok(result.categories.performance.score >= 90);
  assert.ok(result.categories.accessibility.score >= 90);
  assert.ok(result.categories.bestPractices.score >= 90);

  // The default site directory resolves to the repository's site/.
  const defaultResult = auditSiteBudgets();
  assert.equal(defaultResult.ok, true);
  assert.equal(defaultResult.metrics.wasmCount, 12);
});

test('CLI prints a scored report and supports --json, --strict and --help', () => {
  const textRun = runCli();
  assert.equal(textRun.status, 0, textRun.stderr);
  assert.match(textRun.stdout, /Blood Aura Lighthouse Budget Gate/);
  assert.match(textRun.stdout, /Performance/);
  assert.match(textRun.stdout, /Accessibility/);
  assert.match(textRun.stdout, /Best Practices/);
  assert.match(textRun.stdout, /Overall\s+100\/100/);
  assert.match(textRun.stdout, /All \d+ checks passed/);
  assert.ok(!textRun.stdout.includes('\x1b['), 'text report should not contain ANSI escapes');

  const jsonRun = runCli(['--json']);
  assert.equal(jsonRun.status, 0, jsonRun.stderr);
  assert.ok(!jsonRun.stdout.includes('\x1b['), '--json must emit clean JSON');
  const report = JSON.parse(jsonRun.stdout);
  assert.equal(report.ok, true);
  assert.equal(report.score, 100);
  assert.equal(report.metrics.wasmCount, 12);
  assert.ok(Array.isArray(report.checks));
  assert.equal(report.errors.length, 0);
  assert.equal(report.warnings.length, 0);

  const strictRun = runCli(['--strict']);
  assert.equal(strictRun.status, 0, strictRun.stderr);

  const strictJsonRun = runCli(['--json', '--strict']);
  assert.equal(strictJsonRun.status, 0, strictJsonRun.stderr);
  assert.equal(JSON.parse(strictJsonRun.stdout).ok, true);

  const helpRun = runCli(['--help']);
  assert.equal(helpRun.status, 0);
  assert.match(helpRun.stdout, /Usage:/);
  assert.match(helpRun.stdout, /--json/);
  assert.match(helpRun.stdout, /--strict/);
  assert.match(helpRun.stdout, /--site/);
});

test('baseline synthetic fixture passes all checks', (t) => {
  const dir = makeTempSite(t);
  const result = auditSiteBudgets({ siteDir: dir });
  assert.equal(
    result.ok,
    true,
    `baseline fixture should pass: ${result.errors.map((error) => error.message).join('; ')}`,
  );
  assert.equal(result.score, 100);
  assert.equal(result.metrics.wasmCount, 12);
  assert.equal(result.metrics.images, 1);
  assert.equal(result.metrics.cssFiles, 1);
  assert.equal(result.metrics.jsFiles, 1);
});

test('catches oversized index.html, CSS, JS and WASM bundles', (t) => {
  // Oversized index.html (> 45 KB gzip).
  const indexDir = makeTempSite(t);
  const bigComment = randomBytes(120 * 1024).toString('base64');
  replaceIndex(indexDir, '</body>', `<!-- ${bigComment} --></body>`);
  const indexResult = auditSiteBudgets({ siteDir: indexDir });
  assert.equal(indexResult.ok, false);
  const indexError = findError(indexResult, 'index-html-gzip-budget');
  assert.ok(indexError, 'oversized index.html should fail');
  assert.match(indexError.message, /index\.html/);
  assert.ok(indexResult.metrics.indexHtmlGzipBytes > DEFAULT_BUDGETS.indexHtmlGzipBytes);

  // Oversized CSS (> 25 KB gzip).
  const cssDir = makeTempSite(t);
  writeSiteFile(cssDir, 'styles/huge.css', randomBytes(80 * 1024).toString('base64'));
  const cssResult = auditSiteBudgets({ siteDir: cssDir });
  assert.equal(cssResult.ok, false);
  const cssError = findError(cssResult, 'css-gzip-budget');
  assert.ok(cssError, 'oversized CSS should fail');
  assert.match(cssError.message, /huge\.css/);
  assert.ok(cssResult.metrics.cssMaxGzipBytes > DEFAULT_BUDGETS.cssFileGzipBytes);

  // Oversized JS (> 45 KB gzip).
  const jsDir = makeTempSite(t);
  writeSiteFile(jsDir, 'js/huge.js', randomBytes(140 * 1024).toString('base64'));
  const jsResult = auditSiteBudgets({ siteDir: jsDir });
  assert.equal(jsResult.ok, false);
  const jsError = findError(jsResult, 'js-gzip-budget');
  assert.ok(jsError, 'oversized JS should fail');
  assert.match(jsError.message, /huge\.js/);
  assert.ok(jsResult.metrics.jsMaxGzipBytes > DEFAULT_BUDGETS.jsFileGzipBytes);

  // Oversized total WASM payload (> 1050 KB gzip across 12 binaries).
  const wasmDir = makeTempSite(t);
  for (let i = 1; i <= 12; i++) {
    writeSiteFile(wasmDir, `xr/fixture-world-${i}.wasm`, randomBytes(120 * 1024));
  }
  const wasmResult = auditSiteBudgets({ siteDir: wasmDir });
  assert.equal(wasmResult.ok, false);
  assert.equal(wasmResult.metrics.wasmCount, 12);
  const wasmError = findError(wasmResult, 'wasm-total-gzip-budget');
  assert.ok(wasmError, 'oversized total WASM should fail');
  assert.match(wasmError.message, /WASM/);
  assert.ok(wasmResult.metrics.wasmTotalGzipBytes > DEFAULT_BUDGETS.wasmTotalGzipBytes);
});

test('enforces custom budget overrides', (t) => {
  const dir = makeTempSite(t);
  const result = auditSiteBudgets({
    siteDir: dir,
    budgets: {
      indexHtmlGzipBytes: 10,
      cssFileGzipBytes: 10,
      jsFileGzipBytes: 10,
      wasmTotalGzipBytes: 10,
    },
  });
  assert.equal(result.ok, false);
  assert.ok(findError(result, 'index-html-gzip-budget'));
  assert.ok(findError(result, 'css-gzip-budget'));
  assert.ok(findError(result, 'js-gzip-budget'));
  assert.ok(findError(result, 'wasm-total-gzip-budget'));
});

test('catches render-blocking external CDN scripts, but allows async ones', (t) => {
  const dir = makeTempSite(t);
  replaceIndex(
    dir,
    '</head>',
    '  <script src="https://cdn.example.com/blocking.js"></script>\n</head>',
  );
  const result = auditSiteBudgets({ siteDir: dir });
  assert.equal(result.ok, false);
  const error = findError(result, 'render-blocking-external-scripts');
  assert.ok(error, 'external blocking script should fail');
  assert.match(error.message, /cdn\.example\.com/);
  assert.equal(result.metrics.renderBlockingExternalScripts, 1);

  const asyncDir = makeTempSite(t);
  replaceIndex(
    asyncDir,
    '</head>',
    '  <script async src="https://cdn.example.com/deferred.js"></script>\n</head>',
  );
  const asyncResult = auditSiteBudgets({ siteDir: asyncDir });
  assert.equal(asyncResult.ok, true);
  assert.equal(asyncResult.metrics.renderBlockingExternalScripts, 0);
});

test('catches missing lang on <html>', (t) => {
  const dir = makeTempSite(t);
  replaceIndex(dir, '<html lang="en">', '<html>');
  const result = auditSiteBudgets({ siteDir: dir });
  assert.equal(result.ok, false);
  const error = findError(result, 'html-lang');
  assert.ok(error, 'missing lang should fail');
  assert.match(error.message, /lang/i);
  assert.ok(result.categories.accessibility.score < 100);

  const wrongLangDir = makeTempSite(t);
  replaceIndex(wrongLangDir, '<html lang="en">', '<html lang="fr">');
  const wrongLangResult = auditSiteBudgets({ siteDir: wrongLangDir });
  assert.equal(wrongLangResult.ok, false);
  assert.ok(findError(wrongLangResult, 'html-lang'));
});

test('catches missing img alt, viewport, title, description and main landmark', (t) => {
  const altDir = makeTempSite(t);
  replaceIndex(
    altDir,
    '<img src="./assets/icon.svg" alt="Blood Aura brand mark">',
    '<img src="./assets/icon.svg">',
  );
  const altResult = auditSiteBudgets({ siteDir: altDir });
  assert.equal(altResult.ok, false);
  const altError = findError(altResult, 'img-alt');
  assert.ok(altError, 'missing img alt should fail');
  assert.match(altError.message, /alt/i);

  const metaDir = makeTempSite(t);
  replaceIndex(
    metaDir,
    '<meta name="viewport" content="width=device-width, initial-scale=1">',
    '',
  );
  const viewportResult = auditSiteBudgets({ siteDir: metaDir });
  assert.equal(viewportResult.ok, false);
  assert.ok(findError(viewportResult, 'meta-viewport'));

  const titleDir = makeTempSite(t);
  replaceIndex(
    titleDir,
    '<title>Blood Aura Fixture — Spatial OS</title>',
    '<title>  </title>',
  );
  const titleResult = auditSiteBudgets({ siteDir: titleDir });
  assert.equal(titleResult.ok, false);
  assert.ok(findError(titleResult, 'document-title'));

  const descDir = makeTempSite(t);
  replaceIndex(
    descDir,
    '<meta name="description" content="Synthetic static site fixture for budget tests.">',
    '',
  );
  const descResult = auditSiteBudgets({ siteDir: descDir });
  assert.equal(descResult.ok, false);
  assert.ok(findError(descResult, 'meta-description'));

  const mainDir = makeTempSite(t);
  replaceIndex(mainDir, '<main>', '<div>');
  replaceIndex(mainDir, '</main>', '</div>');
  const mainResult = auditSiteBudgets({ siteDir: mainDir });
  assert.equal(mainResult.ok, false);
  assert.ok(findError(mainResult, 'main-landmark'));
});

test('checks SVG accessible names and reduced-motion CSS', (t) => {
  const svgDir = makeTempSite(t);
  replaceIndex(
    svgDir,
    '<svg role="img" aria-label="Aura icon"><path d="M0 0h1v1z"/></svg>',
    '<svg><path d="M0 0h1v1z"/></svg>',
  );
  const svgResult = auditSiteBudgets({ siteDir: svgDir });
  assert.equal(svgResult.ok, false);
  const svgError = findError(svgResult, 'svg-accessible');
  assert.ok(svgError, 'unlabelled visible SVG should fail');
  assert.match(svgError.message, /svg/i);
  assert.ok(svgResult.metrics.visibleSvgs >= 1);

  // A visible SVG with a <title> child should pass.
  const titledDir = makeTempSite(t);
  replaceIndex(
    titledDir,
    '<svg role="img" aria-label="Aura icon"><path d="M0 0h1v1z"/></svg>',
    '<svg><title>Aura icon</title><path d="M0 0h1v1z"/></svg>',
  );
  assert.equal(auditSiteBudgets({ siteDir: titledDir }).ok, true);

  // An SVG inside an aria-hidden ancestor is fine without its own label.
  const ancestorDir = makeTempSite(t);
  replaceIndex(
    ancestorDir,
    '<img src="./assets/icon.svg" alt="Blood Aura brand mark">',
    '<span aria-hidden="true"><svg><path d="M0 0h1v1z"/></svg></span><img src="./assets/icon.svg" alt="Blood Aura brand mark">',
  );
  assert.equal(auditSiteBudgets({ siteDir: ancestorDir }).ok, true);

  const motionDir = makeTempSite(t);
  writeSiteFile(motionDir, 'styles/site.css', ':root { color-scheme: dark; }\nbody { margin: 0; }\n');
  const motionResult = auditSiteBudgets({ siteDir: motionDir });
  assert.equal(motionResult.ok, false);
  const motionError = findError(motionResult, 'reduced-motion');
  assert.ok(motionError, 'missing reduced-motion media query should fail');
  assert.match(motionError.message, /prefers-reduced-motion/);
});

test('catches javascript: hrefs, hardcoded secrets and unsafe target="_blank"', (t) => {
  const jsHrefDir = makeTempSite(t);
  replaceIndex(
    jsHrefDir,
    '</main>',
    '  <a href="javascript:alert(1)">Bad link</a>\n  </main>',
  );
  const jsHrefResult = auditSiteBudgets({ siteDir: jsHrefDir });
  assert.equal(jsHrefResult.ok, false);
  const jsHrefError = findError(jsHrefResult, 'no-javascript-hrefs');
  assert.ok(jsHrefError, 'javascript: href should fail');
  assert.match(jsHrefError.message, /javascript:/i);
  assert.match(jsHrefError.message, /href/i);

  // Entity-obfuscated javascript: href is caught too.
  const obfuscatedDir = makeTempSite(t);
  replaceIndex(
    obfuscatedDir,
    '</main>',
    '  <a href="java&#115;cript:alert(1)">Obfuscated bad link</a>\n  </main>',
  );
  const obfuscatedResult = auditSiteBudgets({ siteDir: obfuscatedDir });
  assert.equal(obfuscatedResult.ok, false);
  assert.ok(findError(obfuscatedResult, 'no-javascript-hrefs'));

  const secretDir = makeTempSite(t);
  writeSiteFile(
    secretDir,
    'js/site.js',
    'export const config = { apiKey: "sk-live-1234567890abcdefghijklmnop" };\n',
  );
  const secretResult = auditSiteBudgets({ siteDir: secretDir });
  assert.equal(secretResult.ok, false);
  const secretError = findError(secretResult, 'no-hardcoded-secrets');
  assert.ok(secretError, 'hardcoded API key should fail');
  assert.match(secretError.message, /sk-l/);
  assert.ok(secretResult.metrics.secretHits >= 1);

  const genericSecretDir = makeTempSite(t);
  writeSiteFile(
    genericSecretDir,
    'js/site.js',
    'const API_KEY = "0123456789abcdef0123456789abcdef";\n',
  );
  const genericResult = auditSiteBudgets({ siteDir: genericSecretDir });
  assert.equal(genericResult.ok, false);
  assert.ok(findError(genericResult, 'no-hardcoded-secrets'));

  const blankDir = makeTempSite(t);
  replaceIndex(
    blankDir,
    '</main>',
    '  <a href="https://example.com/unsafe" target="_blank">Unsafe</a>\n  </main>',
  );
  const blankResult = auditSiteBudgets({ siteDir: blankDir });
  assert.equal(blankResult.ok, false);
  const blankError = findError(blankResult, 'external-blank-rel');
  assert.ok(blankError, 'unsafe target=_blank should fail');
  assert.match(blankError.message, /noopener/);
  assert.match(blankError.message, /example\.com\/unsafe/);

  // rel="noreferrer" is also an accepted safe token.
  const noreferrerDir = makeTempSite(t);
  replaceIndex(
    noreferrerDir,
    '</main>',
    '  <a href="https://example.com/safe" target="_blank" rel="noreferrer">Safe</a>\n  </main>',
  );
  assert.equal(auditSiteBudgets({ siteDir: noreferrerDir }).ok, true);
});

test('requires .nojekyll and exactly 12 WASM binaries when site/xr exists', (t) => {
  const noJekyllDir = makeTempSite(t);
  rmSync(join(noJekyllDir, '.nojekyll'), { force: true });
  const noJekyllResult = auditSiteBudgets({ siteDir: noJekyllDir });
  assert.equal(noJekyllResult.ok, false);
  const noJekyllError = findError(noJekyllResult, 'nojekyll');
  assert.ok(noJekyllError, 'missing .nojekyll should fail');
  assert.match(noJekyllError.message, /nojekyll/);

  const wasmCountDir = makeTempSite(t);
  rmSync(join(wasmCountDir, 'xr', 'fixture-world-12.wasm'), { force: true });
  const countResult = auditSiteBudgets({ siteDir: wasmCountDir });
  assert.equal(countResult.ok, false);
  assert.equal(countResult.metrics.wasmCount, 11);
  const countError = findError(countResult, 'wasm-count');
  assert.ok(countError, 'missing WASM binary should fail');
  assert.match(countError.message, /expected 12.*found 11/);
});

test('CLI exits non-zero for a failing site and serializes the failure with --json', (t) => {
  const dir = makeTempSite(t);
  replaceIndex(dir, '<html lang="en">', '<html>');
  replaceIndex(
    dir,
    '<img src="./assets/icon.svg" alt="Blood Aura brand mark">',
    '<img src="./assets/icon.svg">',
  );

  const textRun = runCli(['--site', dir]);
  assert.equal(textRun.status, 1);
  assert.match(textRun.stdout, /Overall/);
  assert.match(textRun.stdout, /html-lang/);
  assert.match(textRun.stdout, /img-alt/);

  const jsonRun = runCli(['--json', '--site', dir]);
  assert.equal(jsonRun.status, 1);
  const report = JSON.parse(jsonRun.stdout);
  assert.equal(report.ok, false);
  assert.ok(report.score < 100);
  assert.ok(report.errors.some((error) => error.id === 'html-lang'));
  assert.ok(report.errors.some((error) => error.id === 'img-alt'));
  assert.ok(existsSync(join(dir, 'index.html')));
});
