// Verifies the unified Blood 0.0.28 multi-world builder & WASM manifest generator:
// world discovery, WASM header validation, SHA-256/gzip sizing, manifest determinism,
// Markdown summary formatting, and every CLI mode.
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
  chmodSync,
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
  statSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';
import { WORLDS } from '../tools/android-worlds.mjs';
import {
  discoverWorldBuilders,
  formatBuildSummaryTable,
  inspectWasmBinary,
  parseCliArgs,
  runCli,
  scanBuiltWorlds,
  selectWorldBuilders,
} from '../tools/build-all-xr.mjs';

const root = resolve(fileURLToPath(new URL('..', import.meta.url)));
const toolPath = resolve(root, 'tools/build-all-xr.mjs');
const siteXr = resolve(root, 'site/xr');
const MINIMAL_WASM = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
const CORE_WORLDS = ['cinema', 'pulse', 'xr'];

function tempDir(t, prefix = 'build-all-xr-') {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function capture() {
  let stdout = '';
  let stderr = '';
  return {
    stdout: { write: (chunk) => ((stdout += String(chunk)), true) },
    stderr: { write: (chunk) => ((stderr += String(chunk)), true) },
    out: () => stdout,
    err: () => stderr,
  };
}

function spawnTool(args, extraEnv = {}) {
  return spawnSync(process.execPath, [toolPath, ...args], {
    cwd: root,
    encoding: 'utf8',
    env: { ...process.env, NO_COLOR: '1', ...extraEnv },
  });
}

function listWasm(dir) {
  if (!existsSync(dir)) return [];
  return readdirSync(dir).filter((name) => name.endsWith('.wasm')).sort();
}

function writeFakeBuilder(rootDir, name, wasmFile, { fail = false } = {}) {
  const toolsDir = join(rootDir, 'tools');
  mkdirSync(toolsDir, { recursive: true });
  const lines = [
    "import { mkdirSync, writeFileSync } from 'node:fs';",
    "import { dirname, join } from 'node:path';",
    "import { fileURLToPath } from 'node:url';",
    'const root = dirname(dirname(fileURLToPath(import.meta.url)));',
  ];
  if (fail) {
    lines.push("process.stderr.write('fake build " + name + " failed\\n');");
    lines.push('process.exit(3);');
  } else {
    lines.push(
      `const out = join(root, 'site/xr', ${JSON.stringify(wasmFile)});`,
      'mkdirSync(dirname(out), { recursive: true });',
      `writeFileSync(out, Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]));`,
      `process.stdout.write('fake build ${name}\\n');`,
    );
  }
  writeFileSync(join(toolsDir, `build-${name}.mjs`), `${lines.join('\n')}\n`);
}

// ── Discovery ───────────────────────────────────────────────────────────────

test('the default build runs exactly one builder per bundled world and never the video assembler', () => {
  const builders = discoverWorldBuilders(root).map(({ name }) => name);
  assert.deepEqual(builders, WORLDS.map(({ id }) => id === 'blood-aura' ? 'xr' : id.slice('aura-'.length)).sort());
});

test('discoverWorldBuilders finds the core xr/pulse/cinema builders in the repo', () => {
  const builders = discoverWorldBuilders(root);
  const names = builders.map((entry) => entry.name);
  for (const name of CORE_WORLDS) {
    assert.ok(names.includes(name), `expected builder for ${name}`);
  }
});

test('discoverWorldBuilders excludes build-all-xr.mjs itself', () => {
  const builders = discoverWorldBuilders(root);
  assert.equal(
    builders.some((entry) => entry.file === 'build-all-xr.mjs' || entry.name === 'all-xr'),
    false,
  );
});

test('discoverWorldBuilders returns entries sorted deterministically by name', () => {
  const a = discoverWorldBuilders(root);
  const b = discoverWorldBuilders(root);
  assert.deepEqual(a, b);
  const names = a.map((entry) => entry.name);
  assert.deepEqual(names, [...names].sort());
});

test('discoverWorldBuilders auto-discovers future build-<world>.mjs scripts', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  writeFakeBuilder(dir, 'solar', 'solar.wasm');
  writeFakeBuilder(dir, 'beats', 'beats.wasm');
  writeFakeBuilder(dir, 'whiteboard', 'whiteboard.wasm');
  writeFakeBuilder(dir, 'tabletop', 'tabletop.wasm');
  writeFakeBuilder(dir, 'cyberdeck', 'cyberdeck.wasm');

  const names = discoverWorldBuilders(dir).map((entry) => entry.name);
  assert.deepEqual(names, ['beats', 'cyberdeck', 'solar', 'tabletop', 'whiteboard', 'zen']);
});

test('discoverWorldBuilders ignores non-matching files and directories', (t) => {
  const dir = tempDir(t);
  const toolsDir = join(dir, 'tools');
  mkdirSync(toolsDir, { recursive: true });
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  writeFileSync(join(toolsDir, 'build-all-xr.mjs'), 'export {};\n');
  writeFileSync(join(toolsDir, 'build.mjs'), 'export {};\n');
  writeFileSync(join(toolsDir, 'build-.mjs'), 'export {};\n');
  writeFileSync(join(toolsDir, 'build-xr.test.mjs'), 'export {};\n');
  writeFileSync(join(toolsDir, 'not-build-zen.mjs'), 'export {};\n');
  writeFileSync(join(toolsDir, 'build-beats.txt'), 'nope\n');
  writeFileSync(join(toolsDir, 'build.json'), 'nope\n');
  mkdirSync(join(toolsDir, 'build-dir.mjs'));

  const names = discoverWorldBuilders(dir).map((entry) => entry.name);
  assert.deepEqual(names, ['zen']);
});

test('discoverWorldBuilders returns an empty list when root or tools dir is missing', (t) => {
  const dir = tempDir(t);
  assert.deepEqual(discoverWorldBuilders(dir), []);
  assert.deepEqual(discoverWorldBuilders(join(dir, 'does-not-exist')), []);
});

test('discoverWorldBuilders entries carry resolved script paths', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  const [entry] = discoverWorldBuilders(dir);
  assert.equal(entry.name, 'zen');
  assert.equal(entry.file, 'build-zen.mjs');
  assert.equal(entry.relativePath, 'tools/build-zen.mjs');
  assert.equal(entry.path, join(dir, 'tools/build-zen.mjs'));
  assert.equal(existsSync(entry.path), true);
});

// ── WASM inspection ─────────────────────────────────────────────────────────

test('inspectWasmBinary accepts a minimal valid version-1 WASM header', () => {
  const result = inspectWasmBinary(MINIMAL_WASM);
  assert.equal(result.valid, true);
  assert.equal(result.magicOk, true);
  assert.equal(result.version, 1);
  assert.equal(result.bytes, 8);
  assert.equal(result.rawBytes, 8);
  assert.equal(result.error, undefined);
});

test('inspectWasmBinary accepts a real compiled Blood XR wasm binary', () => {
  const buffer = readFileSync(join(siteXr, 'blood-aura.wasm'));
  const result = inspectWasmBinary(buffer);
  assert.equal(result.valid, true);
  assert.equal(result.magicOk, true);
  assert.equal(result.version, 1);
  assert.equal(result.rawBytes, buffer.length);
  assert.equal(result.bytes, statSync(join(siteXr, 'blood-aura.wasm')).size);
});

test('inspectWasmBinary rejects binaries with invalid magic', () => {
  const bad = Buffer.concat([Buffer.from('NOPE', 'ascii'), Buffer.from([1, 0, 0, 0])]);
  const result = inspectWasmBinary(bad);
  assert.equal(result.valid, false);
  assert.equal(result.magicOk, false);
  assert.equal(result.version, 1);
  assert.match(result.error, /magic/i);
  assert.match(result.error, /4e 4f 50 45/);
});

test('inspectWasmBinary rejects unsupported WASM version 2', () => {
  const bad = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x02, 0x00, 0x00, 0x00]);
  const result = inspectWasmBinary(bad);
  assert.equal(result.valid, false);
  assert.equal(result.magicOk, true);
  assert.equal(result.version, 2);
  assert.match(result.error, /version: 2/);
});

test('inspectWasmBinary rejects WASM version 0', () => {
  const bad = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x00, 0x00, 0x00, 0x00]);
  const result = inspectWasmBinary(bad);
  assert.equal(result.valid, false);
  assert.equal(result.magicOk, true);
  assert.equal(result.version, 0);
  assert.match(result.error, /version: 0/);
});

test('inspectWasmBinary rejects truncated headers and reports truncated error', () => {
  for (const buffer of [
    Buffer.alloc(0),
    Buffer.from([0x00, 0x61, 0x73]),
    Buffer.from([0x00, 0x61, 0x73, 0x6d]),
    Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00]),
  ]) {
    const result = inspectWasmBinary(buffer);
    assert.equal(result.valid, false, `${buffer.length} byte buffer should be invalid`);
    assert.equal(result.version, null);
    assert.match(result.error, /truncated/i);
  }
});

test('inspectWasmBinary computes the SHA-256 hex digest independently', () => {
  const expected = createHash('sha256').update(MINIMAL_WASM).digest('hex');
  const result = inspectWasmBinary(MINIMAL_WASM);
  assert.equal(result.sha256, expected);
  assert.match(result.sha256, /^[0-9a-f]{64}$/);
});

test('inspectWasmBinary computes gzip and raw sizes independently', () => {
  const real = readFileSync(join(siteXr, 'aura-pulse.wasm'));
  const result = inspectWasmBinary(real);
  assert.equal(result.rawBytes, real.length);
  assert.equal(result.gzipBytes, gzipSync(real, { level: 9 }).length);
  assert.ok(result.gzipBytes > 0);
  assert.ok(result.gzipBytes < result.rawBytes);
});

test('inspectWasmBinary accepts Uint8Array views with a byte offset', () => {
  const padded = Buffer.concat([Buffer.from([0xff, 0xff, 0xaa]), MINIMAL_WASM, Buffer.from([0xbb])]);
  const view = new Uint8Array(padded.buffer, padded.byteOffset + 3, MINIMAL_WASM.length);
  const result = inspectWasmBinary(view);
  assert.equal(result.valid, true);
  assert.equal(result.rawBytes, MINIMAL_WASM.length);
  assert.deepEqual(result, inspectWasmBinary(MINIMAL_WASM));
});

test('inspectWasmBinary accepts an ArrayBuffer', () => {
  const arrayBuffer = MINIMAL_WASM.buffer.slice(
    MINIMAL_WASM.byteOffset,
    MINIMAL_WASM.byteOffset + MINIMAL_WASM.byteLength,
  );
  assert.deepEqual(inspectWasmBinary(arrayBuffer), inspectWasmBinary(MINIMAL_WASM));
});

test('inspectWasmBinary throws TypeError for non-binary inputs', () => {
  for (const value of ['wasm', null, undefined, 42, {}, ['00']]) {
    assert.throws(() => inspectWasmBinary(value), TypeError);
  }
});

test('inspectWasmBinary is deterministic across repeated calls', () => {
  const buffer = readFileSync(join(siteXr, 'aura-cinema.wasm'));
  assert.deepEqual(inspectWasmBinary(buffer), inspectWasmBinary(buffer));
});

// ── Scanning built worlds ───────────────────────────────────────────────────

test('scanBuiltWorlds discovers every valid repo wasm in deterministic sorted order', () => {
  const manifest = scanBuiltWorlds(siteXr);
  const names = manifest.binaries.map((entry) => entry.name);
  assert.deepEqual(names, [...names].sort());
  for (const name of ['aura-cinema', 'aura-pulse', 'blood-aura']) {
    assert.ok(names.includes(name), `expected ${name} in manifest`);
  }
  assert.equal(manifest.count, manifest.binaries.length);
  assert.equal(manifest.invalid.length, 0);
});

test('scanBuiltWorlds entry metadata matches disk and inspectWasmBinary', () => {
  const manifest = scanBuiltWorlds(siteXr);
  for (const entry of manifest.binaries) {
    const diskPath = join(siteXr, `${entry.name}.wasm`);
    const raw = readFileSync(diskPath);
    const inspected = inspectWasmBinary(raw);
    assert.equal(entry.valid, true);
    assert.equal(entry.status, 'OK');
    assert.equal(entry.file, `${entry.name}.wasm`);
    assert.equal(entry.path, diskPath);
    assert.equal(entry.rawBytes, statSync(diskPath).size);
    assert.equal(entry.bytes, entry.rawBytes);
    assert.equal(entry.gzipBytes, inspected.gzipBytes);
    assert.equal(entry.sha256, inspected.sha256);
    assert.equal(entry.version, 1);
    assert.match(entry.sha256, /^[0-9a-f]{64}$/);
  }
});

test('scanBuiltWorlds totals equal the sum of raw and gzip sizes', () => {
  const manifest = scanBuiltWorlds(siteXr);
  const sumRaw = manifest.binaries.reduce((sum, entry) => sum + entry.rawBytes, 0);
  const sumGzip = manifest.binaries.reduce((sum, entry) => sum + entry.gzipBytes, 0);
  assert.equal(manifest.totalBytes, sumRaw);
  assert.equal(manifest.totalGzipBytes, sumGzip);
  assert.ok(manifest.totalBytes > 0);
  assert.ok(manifest.totalGzipBytes > 0 && manifest.totalGzipBytes < manifest.totalBytes);
});

test('scanBuiltWorlds produces a deterministic manifest across calls', () => {
  assert.deepEqual(scanBuiltWorlds(siteXr), scanBuiltWorlds(siteXr));
});

test('scanBuiltWorlds separates invalid wasm and ignores non-wasm or directories', (t) => {
  const dir = tempDir(t);
  copyFileSync(join(siteXr, 'aura-pulse.wasm'), join(dir, 'good.wasm'));
  writeFileSync(join(dir, 'bad-magic.wasm'), Buffer.concat([Buffer.from('NOPE'), Buffer.from([1, 0, 0, 0])]));
  writeFileSync(join(dir, 'truncated.wasm'), Buffer.from([0x00, 0x61]));
  writeFileSync(join(dir, 'notes.txt'), 'not wasm');
  mkdirSync(join(dir, 'folder.wasm'));

  const manifest = scanBuiltWorlds(dir);
  assert.equal(manifest.count, 1);
  assert.deepEqual(manifest.binaries.map((entry) => entry.name), ['good']);
  assert.deepEqual(manifest.invalid.map((entry) => entry.name), ['bad-magic', 'truncated']);
  for (const entry of manifest.invalid) {
    assert.equal(entry.valid, false);
    assert.equal(entry.status, 'INVALID');
    assert.ok(entry.error);
  }
  assert.equal(manifest.totalBytes, manifest.binaries[0].rawBytes);
  assert.equal(manifest.totalGzipBytes, manifest.binaries[0].gzipBytes);
});

test('scanBuiltWorlds sorts mixed-case wasm filenames stably', (t) => {
  const dir = tempDir(t);
  writeFileSync(join(dir, 'zeta.wasm'), MINIMAL_WASM);
  writeFileSync(join(dir, 'Alpha.WASM'), MINIMAL_WASM);
  writeFileSync(join(dir, 'mid.wasm'), MINIMAL_WASM);

  const manifest = scanBuiltWorlds(dir);
  assert.deepEqual(manifest.binaries.map((entry) => entry.file), ['Alpha.WASM', 'mid.wasm', 'zeta.wasm']);
  assert.deepEqual(manifest.binaries.map((entry) => entry.name), ['Alpha', 'mid', 'zeta']);
});

test('scanBuiltWorlds returns an empty manifest for a missing directory', (t) => {
  const dir = tempDir(t);
  const manifest = scanBuiltWorlds(join(dir, 'missing'));
  assert.equal(manifest.count, 0);
  assert.equal(manifest.scannedCount, 0);
  assert.equal(manifest.totalBytes, 0);
  assert.equal(manifest.totalGzipBytes, 0);
  assert.deepEqual(manifest.binaries, []);
  assert.deepEqual(manifest.invalid, []);
});

test('scanBuiltWorlds returns an empty manifest for an empty directory', (t) => {
  const dir = tempDir(t);
  const manifest = scanBuiltWorlds(dir);
  assert.equal(manifest.count, 0);
  assert.deepEqual(manifest.binaries, []);
});

// ── Summary table ───────────────────────────────────────────────────────────

test('formatBuildSummaryTable renders headers, KB sizes, sha prefix and status', () => {
  const sha = createHash('sha256').update(MINIMAL_WASM).digest('hex');
  const table = formatBuildSummaryTable([
    { name: 'demo', rawBytes: 2048, gzipBytes: 1024, sha256: sha, status: 'OK' },
  ]);
  const lines = table.split('\n');
  assert.equal(lines[0], '| World | Raw KB | Gzip KB | SHA-256 | Status |');
  assert.match(lines[1], /^\| --- \| ---: \| ---: \| --- \| --- \|$/);
  assert.equal(lines[2], `| demo | 2.0 | 1.0 | ${sha.slice(0, 12)} | OK |`);
});

test('formatBuildSummaryTable includes every real manifest entry', () => {
  const manifest = scanBuiltWorlds(siteXr);
  const table = formatBuildSummaryTable(manifest.binaries);
  for (const entry of manifest.binaries) {
    assert.ok(table.includes(`| ${entry.name} |`), `table should include ${entry.name}`);
    assert.ok(table.includes(entry.sha256.slice(0, 12)), 'table should include sha prefix');
    const rawKb = (entry.rawBytes / 1000).toFixed(1);
    const gzipKb = (entry.gzipBytes / 1000).toFixed(1);
    assert.ok(table.includes(`| ${rawKb} | ${gzipKb} |`), 'table should include KB columns');
  }
});

test('formatBuildSummaryTable handles empty input without throwing', () => {
  const table = formatBuildSummaryTable([]);
  assert.match(table, /\| World \| Raw KB \| Gzip KB \| SHA-256 \| Status \|/);
  assert.match(table, /_\(none\)_/);
  assert.equal(table.includes('undefined'), false);
  assert.equal(formatBuildSummaryTable().split('\n').length, 3);
});

test('formatBuildSummaryTable derives INVALID status and handles missing digests', () => {
  const table = formatBuildSummaryTable([
    { name: 'broken', rawBytes: 100, gzipBytes: 50, valid: false },
    { name: 'override', bytes: 1024, gzipBytes: 512, sha256: 'abcdef0123456789', status: 'FAILED' },
  ]);
  assert.match(table, /\| broken \| 0\.1 \| 0\.1 \| ------------ \| INVALID \|/);
  assert.match(table, /\| override \| 1\.0 \| 0\.5 \| abcdef012345 \| FAILED \|/);
});

test('formatBuildSummaryTable preserves order and does not mutate entries', () => {
  const entries = [
    { name: 'zeta', rawBytes: 100, gzipBytes: 50, sha256: 'b'.repeat(64), status: 'OK' },
    { name: 'alpha', rawBytes: 200, gzipBytes: 100, sha256: 'a'.repeat(64), status: 'OK' },
  ];
  const snapshot = structuredClone(entries);
  const table = formatBuildSummaryTable(entries);
  const lines = table.split('\n');
  assert.match(lines[2], /^\| zeta \|/);
  assert.match(lines[3], /^\| alpha \|/);
  assert.deepEqual(entries, snapshot);
});

// ── CLI argument parsing & selection ────────────────────────────────────────

test('parseCliArgs returns false/empty defaults', () => {
  assert.deepEqual(parseCliArgs([]), {
    list: false,
    manifestOnly: false,
    json: false,
    help: false,
    only: [],
  });
});

test('parseCliArgs recognizes --list, --manifest-only, --json and --help', () => {
  assert.equal(parseCliArgs(['--list']).list, true);
  assert.equal(parseCliArgs(['--manifest-only']).manifestOnly, true);
  assert.equal(parseCliArgs(['--json']).json, true);
  assert.equal(parseCliArgs(['--help']).help, true);
  assert.equal(parseCliArgs(['-h']).help, true);
  const combined = parseCliArgs(['--list', '--json', '--manifest-only']);
  assert.equal(combined.list, true);
  assert.equal(combined.json, true);
  assert.equal(combined.manifestOnly, true);
});

test('parseCliArgs parses --only CSV, = form, merges repeats and dedupes', () => {
  assert.deepEqual(parseCliArgs(['--only', 'xr,pulse']).only, ['xr', 'pulse']);
  assert.deepEqual(parseCliArgs(['--only', ' xr , pulse , xr ']).only, ['xr', 'pulse']);
  assert.deepEqual(parseCliArgs(['--only=zen,solar']).only, ['zen', 'solar']);
  assert.deepEqual(parseCliArgs(['--only', 'xr', '--only', 'pulse,xr']).only, ['xr', 'pulse']);
});

test('parseCliArgs rejects missing, empty or option-like --only values', () => {
  assert.throws(() => parseCliArgs(['--only']), /--only requires a comma-separated/);
  assert.throws(() => parseCliArgs(['--only', '--json']), /--only requires a comma-separated/);
  assert.throws(() => parseCliArgs(['--only=']), /at least one world name/);
  assert.throws(() => parseCliArgs(['--only', ' , ']), /at least one world name/);
});

test('parseCliArgs rejects unknown arguments', () => {
  assert.throws(() => parseCliArgs(['--bogus']), /Unknown argument: --bogus/);
  assert.throws(() => parseCliArgs(['extra']), /Unknown argument: extra/);
});

test('selectWorldBuilders returns a copy of all builders when no filter is given', () => {
  const worlds = [{ name: 'xr' }, { name: 'pulse' }];
  const selected = selectWorldBuilders(worlds, []);
  assert.deepEqual(selected, worlds);
  assert.notEqual(selected, worlds);
});

test('selectWorldBuilders filters in requested order and dedupes', () => {
  const worlds = [{ name: 'xr' }, { name: 'pulse' }, { name: 'cinema' }];
  assert.deepEqual(
    selectWorldBuilders(worlds, ['cinema', 'xr', 'cinema']).map((entry) => entry.name),
    ['cinema', 'xr'],
  );
});

test('selectWorldBuilders rejects unknown world names with available list', () => {
  const worlds = [{ name: 'xr' }, { name: 'pulse' }];
  assert.throws(
    () => selectWorldBuilders(worlds, ['xr', 'zen', 'solar']),
    /Unknown worlds: zen, solar \(available: xr, pulse\)/,
  );
  assert.throws(() => selectWorldBuilders(worlds, ['zen']), /Unknown world: zen/);
});

// ── runCli against temp fixture roots ───────────────────────────────────────

test('runCli builds all discovered worlds and prints a summary table', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  writeFakeBuilder(dir, 'solar', 'solar.wasm');
  const io = capture();

  const code = runCli([], { rootDir: dir, stdout: io.stdout, stderr: io.stderr });
  assert.equal(code, 0);
  assert.deepEqual(listWasm(join(dir, 'site/xr')), ['solar.wasm', 'zen.wasm']);
  assert.match(io.out(), /\[build-all-xr\] Building solar/);
  assert.match(io.out(), /fake build solar/);
  assert.match(io.out(), /fake build zen/);
  assert.match(io.out(), /\| World \| Raw KB \| Gzip KB \| SHA-256 \| Status \|/);
  assert.match(io.out(), /\| solar \|/);
  assert.match(io.out(), /\| zen \|/);
  assert.equal(io.err(), '');
});

test('runCli --only builds just the requested subset', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  writeFakeBuilder(dir, 'solar', 'solar.wasm');
  const io = capture();

  const code = runCli(['--only', 'solar'], { rootDir: dir, stdout: io.stdout, stderr: io.stderr });
  assert.equal(code, 0);
  assert.deepEqual(listWasm(join(dir, 'site/xr')), ['solar.wasm']);
  assert.match(io.out(), /\| solar \|/);
  assert.equal(io.out().includes('| zen |'), false);
});

test('runCli --json build mode emits pure parseable JSON', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  writeFakeBuilder(dir, 'solar', 'solar.wasm');
  const io = capture();

  const code = runCli(['--json', '--only', 'solar,zen'], {
    rootDir: dir,
    stdout: io.stdout,
    stderr: io.stderr,
  });
  assert.equal(code, 0);
  const parsed = JSON.parse(io.out());
  assert.equal(parsed.generator, 'blood-aura/build-all-xr');
  assert.equal(parsed.schemaVersion, 1);
  assert.equal(parsed.mode, 'build');
  assert.equal(parsed.pass, true);
  assert.deepEqual(parsed.builds.map((entry) => entry.name), ['solar', 'zen']);
  for (const entry of parsed.builds) {
    assert.equal(entry.ok, true);
    assert.equal(entry.exitCode, 0);
    assert.match(entry.script, /^tools\/build-/);
  }
  assert.equal(parsed.manifest.count, 2);
  assert.deepEqual(parsed.manifest.binaries.map((entry) => entry.name), ['solar', 'zen']);
  assert.equal(io.out().includes('Building'), false);
});

test('runCli exits 1 when a builder fails and reports it in JSON', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'good', 'good.wasm');
  writeFakeBuilder(dir, 'broken', 'broken.wasm', { fail: true });
  const io = capture();

  const code = runCli(['--json'], { rootDir: dir, stdout: io.stdout, stderr: io.stderr });
  assert.equal(code, 1);
  const parsed = JSON.parse(io.out());
  assert.equal(parsed.pass, false);
  const broken = parsed.builds.find((entry) => entry.name === 'broken');
  assert.equal(broken.ok, false);
  assert.equal(broken.exitCode, 3);
  assert.match(broken.stderr, /fake build broken failed/);
  assert.ok(broken.error);
  assert.equal(parsed.manifest.count, 1);
});

test('runCli --list discovers worlds without running any builder', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  writeFakeBuilder(dir, 'solar', 'solar.wasm');
  const io = capture();

  const code = runCli(['--list'], { rootDir: dir, stdout: io.stdout, stderr: io.stderr });
  assert.equal(code, 0);
  assert.deepEqual(listWasm(join(dir, 'site/xr')), []);
  assert.match(io.out(), /Discovered world builders \(2\)/);
  assert.match(io.out(), /tools\/build-solar\.mjs/);
  assert.match(io.out(), /tools\/build-zen\.mjs/);
  assert.match(io.out(), /Built WASM binaries in site\/xr \(0\)/);
  assert.equal(io.out().includes('Building'), false);
});

test('runCli --list --json emits worlds and current manifest', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  mkdirSync(join(dir, 'site/xr'), { recursive: true });
  writeFileSync(join(dir, 'site/xr/prebuilt.wasm'), MINIMAL_WASM);
  const io = capture();

  const code = runCli(['--list', '--json'], { rootDir: dir, stdout: io.stdout, stderr: io.stderr });
  assert.equal(code, 0);
  const parsed = JSON.parse(io.out());
  assert.equal(parsed.mode, 'list');
  assert.deepEqual(parsed.worlds.map((entry) => entry.name), ['zen']);
  assert.equal(parsed.worlds[0].script, 'tools/build-zen.mjs');
  assert.deepEqual(parsed.manifest.binaries.map((entry) => entry.name), ['prebuilt']);
  assert.deepEqual(listWasm(join(dir, 'site/xr')), ['prebuilt.wasm']);
});

test('runCli --list --only filters the reported builders', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  writeFakeBuilder(dir, 'solar', 'solar.wasm');
  const io = capture();

  const code = runCli(['--list', '--json', '--only', 'zen'], {
    rootDir: dir,
    stdout: io.stdout,
    stderr: io.stderr,
  });
  assert.equal(code, 0);
  const parsed = JSON.parse(io.out());
  assert.deepEqual(parsed.worlds.map((entry) => entry.name), ['zen']);
});

test('runCli --manifest-only emits pure JSON and never builds anything', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  const xrDir = join(dir, 'site/xr');
  mkdirSync(xrDir, { recursive: true });
  writeFileSync(join(xrDir, 'alpha.wasm'), MINIMAL_WASM);
  writeFileSync(join(xrDir, 'broken.wasm'), Buffer.from('NOPE'));
  const io = capture();

  const code = runCli(['--manifest-only'], { rootDir: dir, stdout: io.stdout, stderr: io.stderr });
  assert.equal(code, 0);
  const parsed = JSON.parse(io.out());
  assert.deepEqual(parsed, scanBuiltWorlds(xrDir));
  assert.equal(parsed.count, 1);
  assert.equal(parsed.binaries[0].name, 'alpha');
  assert.equal(parsed.invalid.length, 1);
  assert.equal(parsed.invalid[0].name, 'broken');
  assert.deepEqual(listWasm(xrDir), ['alpha.wasm', 'broken.wasm']);
  assert.equal(io.out().includes('Building'), false);
});

test('runCli --manifest-only --json is identical to plain --manifest-only', (t) => {
  const dir = tempDir(t);
  mkdirSync(join(dir, 'site/xr'), { recursive: true });
  writeFileSync(join(dir, 'site/xr/alpha.wasm'), MINIMAL_WASM);
  const a = capture();
  const b = capture();

  assert.equal(runCli(['--manifest-only'], { rootDir: dir, stdout: a.stdout, stderr: a.stderr }), 0);
  assert.equal(
    runCli(['--manifest-only', '--json'], { rootDir: dir, stdout: b.stdout, stderr: b.stderr }),
    0,
  );
  assert.equal(a.out(), b.out());
});

test('runCli --help prints usage and returns zero', () => {
  const io = capture();
  const code = runCli(['--help'], { stdout: io.stdout, stderr: io.stderr });
  assert.equal(code, 0);
  assert.match(io.out(), /Usage:/);
  for (const flag of ['--list', '--only', '--manifest-only', '--json', '--help']) {
    assert.ok(io.out().includes(flag), `help should document ${flag}`);
  }
  assert.equal(io.err(), '');
});

test('runCli unknown world exits 1 with available worlds listed', (t) => {
  const dir = tempDir(t);
  writeFakeBuilder(dir, 'zen', 'zen.wasm');
  const io = capture();
  const code = runCli(['--only', 'nope'], { rootDir: dir, stdout: io.stdout, stderr: io.stderr });
  assert.equal(code, 1);
  assert.match(io.err(), /Unknown world: nope/);
  assert.match(io.err(), /available: zen/);
  assert.equal(io.out(), '');
  assert.deepEqual(listWasm(join(dir, 'site/xr')), []);
});

test('runCli rejects an unknown flag and returns exit code 1', () => {
  const io = capture();
  const code = runCli(['--wat'], { stdout: io.stdout, stderr: io.stderr });
  assert.equal(code, 1);
  assert.match(io.err(), /Unknown argument: --wat/);
  assert.equal(io.out(), '');
});

// ── Spawned CLI against the real repository ─────────────────────────────────

test('CLI --help exits 0 and prints usage', () => {
  const result = spawnTool(['--help']);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /Usage:/);
  assert.match(result.stdout, /--manifest-only/);
  assert.match(result.stdout, /--only <a,b>/);
});

test('CLI --list exits 0 and lists worlds plus built WASMs without rebuilding', () => {
  const result = spawnTool(['--list']);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /Discovered world builders/);
  for (const world of CORE_WORLDS) {
    assert.match(result.stdout, new RegExp(`tools/build-${world}\\.mjs`));
  }
  assert.match(result.stdout, /Built WASM binaries in site\/xr/);
  for (const name of ['aura-cinema', 'aura-pulse', 'blood-aura']) {
    assert.ok(result.stdout.includes(`| ${name} |`), `--list should show ${name}`);
  }
  assert.equal(result.stdout.includes('Building'), false);
});

test('CLI --list --json exits 0 with parseable worlds and binaries', () => {
  const result = spawnTool(['--list', '--json']);
  assert.equal(result.status, 0, result.stderr);
  const parsed = JSON.parse(result.stdout);
  assert.equal(parsed.mode, 'list');
  for (const world of CORE_WORLDS) {
    assert.ok(parsed.worlds.some((entry) => entry.name === world), `worlds should include ${world}`);
  }
  for (const name of ['aura-cinema', 'aura-pulse', 'blood-aura']) {
    assert.ok(parsed.manifest.binaries.some((entry) => entry.name === name), `manifest should include ${name}`);
  }
});

test('CLI --manifest-only exits 0 with a clean validated JSON manifest', () => {
  const result = spawnTool(['--manifest-only']);
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout.startsWith('{'), true);
  const parsed = JSON.parse(result.stdout);
  assert.equal(parsed.generator, 'blood-aura/build-all-xr');
  assert.equal(parsed.schemaVersion, 1);
  assert.equal(parsed.siteXr, siteXr);
  assert.ok(parsed.count >= 3);
  assert.equal(parsed.count, parsed.binaries.length);
  assert.equal(parsed.invalid.length, 0);
  assert.deepEqual(
    parsed.binaries.map((entry) => entry.name),
    [...parsed.binaries.map((entry) => entry.name)].sort(),
  );
  for (const entry of parsed.binaries) {
    assert.equal(entry.valid, true);
    assert.equal(entry.magicOk, true);
    assert.equal(entry.version, 1);
    assert.equal(entry.status, 'OK');
    assert.ok(entry.rawBytes > 0);
    assert.ok(entry.gzipBytes > 0);
    assert.match(entry.sha256, /^[0-9a-f]{64}$/);
    assert.equal(entry.bytes, entry.rawBytes);
    assert.equal(entry.sha256, createHash('sha256').update(readFileSync(entry.path)).digest('hex'));
  }
});

test('CLI --manifest-only --json emits the same manifest as --manifest-only', () => {
  const plain = spawnTool(['--manifest-only']);
  const withJson = spawnTool(['--manifest-only', '--json']);
  assert.equal(plain.status, 0, plain.stderr);
  assert.equal(withJson.status, 0, withJson.stderr);
  assert.equal(withJson.stdout, plain.stdout);
  assert.deepEqual(JSON.parse(withJson.stdout), scanBuiltWorlds(siteXr));
});

test('CLI --manifest-only never invokes blood even when BLOOD_BIN points to a tripwire', (t) => {
  const dir = tempDir(t);
  const marker = join(dir, 'blood-was-called');
  const fakeBlood = join(dir, 'blood-tripwire.sh');
  writeFileSync(
    fakeBlood,
    `#!/bin/sh\nprintf called > ${JSON.stringify(marker)}\nexit 99\n`,
  );
  chmodSync(fakeBlood, 0o755);

  const result = spawnTool(['--manifest-only'], { BLOOD_BIN: fakeBlood });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(existsSync(marker), false);
  assert.equal(JSON.parse(result.stdout).count, scanBuiltWorlds(siteXr).count);
});

test('CLI unknown flag exits 1 with an error on stderr', () => {
  const result = spawnTool(['--bogus']);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /Unknown argument: --bogus/);
  assert.equal(result.stdout, '');
});

test('CLI --only with missing value exits 1', () => {
  const result = spawnTool(['--only']);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /--only requires/);
});

test('CLI --only with unknown world exits 1 before building', () => {
  const result = spawnTool(['--only', 'nonexistent-world']);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /Unknown world: nonexistent-world/);
  assert.equal(result.stdout, '');
});
