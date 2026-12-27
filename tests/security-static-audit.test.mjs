// Blood Aura — repository-wide static security & hygiene audit.
// Fast, read-only regression checks for secrets, client code injection,
// stray compiled artifacts, zero runtime dependencies, and Android manifest posture.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync, statSync, existsSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, extname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');

const SKIP_DIRS = new Set([
  '.git',
  'node_modules',
  'build',
  '.gradle',
  '.blood',
  'dist',
  'tests',
]);

const BINARY_EXTS = new Set([
  '.class', '.jar', '.png', '.jpg', '.jpeg', '.gif', '.webp', '.ico',
  '.woff', '.woff2', '.ttf', '.otf', '.eot',
  '.mp3', '.mp4', '.ogg', '.wav', '.webm',
  '.gguf', '.mtv', '.wasm', '.apk', '.aab', '.zip', '.aar', '.so',
  '.pdf', '.bin',
]);

function walk(dir, { skip = SKIP_DIRS, filter } = {}) {
  const out = [];
  if (!existsSync(dir)) return out;
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    if (entry.isDirectory()) {
      if (skip.has(entry.name)) continue;
      out.push(...walk(join(dir, entry.name), { skip, filter }));
    } else if (entry.isFile()) {
      if (filter && !filter(entry.name)) continue;
      out.push(join(dir, entry.name));
    }
  }
  return out;
}

// Build secret patterns dynamically so this test file itself never trips secret scanners.
const SECRET_PATTERNS = [
  ['openai-style', new RegExp('sk' + '-[A-Za-z0-9]{20,}')],
  ['github-pat', new RegExp('ghp' + '_[A-Za-z0-9]{20,}')],
  ['huggingface-token', new RegExp('hf' + '_[A-Za-z0-9]{20,}')],
  ['aws-access-key', new RegExp('AKIA' + '[0-9A-Z]{16}')],
  ['private-key-block', new RegExp('-----BEGIN ' + '(RSA |EC |OPENSSH )?PRIVATE KEY-----')],
];

// Build client injection patterns dynamically as well.
const EVAL_RE = new RegExp('\\bev' + 'al\\s*\\(');
const NEW_FUNCTION_RE = new RegExp('new\\s+' + 'Function\\s*\\(');
const DOCUMENT_WRITE_RE = new RegExp('document\\.' + 'write\\s*\\(');
const JAVASCRIPT_HREF_RE = new RegExp('href\\s*=\\s*["\']' + 'javascript:', 'i');

test('zero hardcoded secrets across production source trees', () => {
  const androidMain = [];
  const androidDir = join(ROOT, 'android');
  if (existsSync(androidDir)) {
    for (const entry of readdirSync(androidDir, { withFileTypes: true })) {
      if (!entry.isDirectory()) continue;
      const mainDir = join(androidDir, entry.name, 'src', 'main');
      if (existsSync(mainDir)) {
        androidMain.push(...walk(mainDir, { skip: new Set(['build', 'node_modules']) }));
      }
    }
  }

  const roots = ['site', 'scripts', 'tools', 'xr-engine', 'shared']
    .map((dir) => join(ROOT, dir))
    .flatMap((dir) => walk(dir));

  const files = [...androidMain, ...roots].filter((file) => !BINARY_EXTS.has(extname(file).toLowerCase()));
  assert.ok(files.length > 0, 'secret scan must cover at least one production file');

  const findings = [];
  for (const file of files) {
    let text;
    try {
      text = readFileSync(file, 'utf8');
    } catch {
      continue;
    }
    const rel = relative(ROOT, file);
    for (const [name, re] of SECRET_PATTERNS) {
      if (re.test(text)) findings.push(`${rel} [${name}]`);
    }
  }

  assert.deepEqual(findings, [], `hardcoded secret patterns found:\n${findings.join('\n')}`);
});

test('client JS and HTML contain no dynamic code execution or javascript: hrefs', () => {
  const siteDir = join(ROOT, 'site');
  const jsDir = join(siteDir, 'js');
  const jsFiles = existsSync(jsDir)
    ? readdirSync(jsDir).filter((name) => name.endsWith('.js')).map((name) => join(jsDir, name))
    : [];
  const htmlFiles = readdirSync(siteDir)
    .filter((name) => name.endsWith('.html'))
    .map((name) => join(siteDir, name));

  assert.ok(jsFiles.length > 0, 'expected client JS files in site/js');
  assert.ok(htmlFiles.length > 0, 'expected HTML pages in site/');

  const findings = [];
  for (const file of jsFiles) {
    const text = readFileSync(file, 'utf8');
    const rel = relative(ROOT, file);
    const lines = text.split(/\r?\n/);
    lines.forEach((line, index) => {
      if (EVAL_RE.test(line)) findings.push(`${rel}:${index + 1} eval()`);
      if (NEW_FUNCTION_RE.test(line)) findings.push(`${rel}:${index + 1} new Function()`);
      if (DOCUMENT_WRITE_RE.test(line)) findings.push(`${rel}:${index + 1} document.write()`);
      if (JAVASCRIPT_HREF_RE.test(line)) findings.push(`${rel}:${index + 1} javascript: href`);
    });
  }

  for (const file of htmlFiles) {
    const text = readFileSync(file, 'utf8');
    const rel = relative(ROOT, file);
    const lines = text.split(/\r?\n/);
    lines.forEach((line, index) => {
      if (JAVASCRIPT_HREF_RE.test(line)) findings.push(`${rel}:${index + 1} javascript: href`);
    });
  }

  assert.deepEqual(findings, [], `client code-injection hazards found:\n${findings.join('\n')}`);
});

test('zero committed .class or .jar artifacts outside gradle wrapper', () => {
  const tracked = execFileSync('git', ['ls-files', '-z'], { cwd: ROOT, encoding: 'utf8' })
    .split('\0')
    .filter(Boolean);

  const strays = tracked.filter((file) => {
    if (!/\.(class|jar)$/i.test(file)) return false;
    if (/(^|\/)gradle\/wrapper\//.test(file)) return false;
    return true;
  });

  assert.deepEqual(strays, [], `stray compiled artifacts committed:\n${strays.join('\n')}`);
});

test('package.json is zero-runtime-dependency and licensed MIT', () => {
  const pkg = JSON.parse(readFileSync(join(ROOT, 'package.json'), 'utf8'));
  const runtimeDeps = Object.keys(pkg.dependencies ?? {});
  assert.deepEqual(runtimeDeps, [], `runtime dependencies must be zero, found: ${runtimeDeps.join(', ')}`);
  assert.equal(pkg.license, 'MIT', 'package.json license must be MIT');

  const licensePath = join(ROOT, 'LICENSE');
  assert.ok(statSync(licensePath).isFile(), 'LICENSE file must exist');
  const licenseText = readFileSync(licensePath, 'utf8');
  assert.match(licenseText, /^MIT License\b/m, 'LICENSE must be the MIT License');
  assert.match(licenseText, /Permission is hereby granted, free of charge/i, 'LICENSE must contain MIT grant text');
});

test('site/assets/aura_commands.json byte-equals shared/protocol/aura_commands.json', () => {
  const siteMirror = readFileSync(join(ROOT, 'site', 'assets', 'aura_commands.json'));
  const shared = readFileSync(join(ROOT, 'shared', 'protocol', 'aura_commands.json'));
  assert.ok(siteMirror.equals(shared), 'site protocol mirror drifted from shared/protocol/aura_commands.json');
});

test('Android manifest exists and does not allow global cleartext traffic', () => {
  const manifestPath = join(ROOT, 'android', 'app', 'src', 'main', 'AndroidManifest.xml');
  assert.ok(existsSync(manifestPath), 'AndroidManifest.xml must exist');
  const manifest = readFileSync(manifestPath, 'utf8');

  const cleartextTrue = /android:usesCleartextTraffic\s*=\s*["']true["']/i;
  assert.ok(!cleartextTrue.test(manifest), 'AndroidManifest must not set android:usesCleartextTraffic="true"');
  assert.match(manifest, /<manifest\b/, 'AndroidManifest must have a <manifest> root');
  assert.match(manifest, /<application\b/, 'AndroidManifest must declare an <application>');
});
