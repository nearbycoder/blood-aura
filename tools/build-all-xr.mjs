#!/usr/bin/env node
// Blood Aura — Unified Multi-World Blood Builder & WASM Manifest Generator.
//
// Discovers every `tools/build-*.mjs` world builder (xr, pulse, cinema, zen, solar,
// beats, whiteboard, tabletop, cyberdeck, ...), builds a selected subset (or all),
// and emits a deterministic manifest of `site/xr/*.wasm` with SHA-256 digests,
// raw/gzip sizes and WASM magic/version validation.
//
// Usage:
//   node tools/build-all-xr.mjs [--list] [--only xr,pulse] [--manifest-only] [--json] [--help]

import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipLength } from './xr-size.mjs';
import { BLOOD_VERSION } from './blood-workspace.mjs';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const GENERATOR = 'blood-aura/build-all-xr';
const SCHEMA_VERSION = 1;
const WASM_MAGIC = [0x00, 0x61, 0x73, 0x6d];
const WASM_VERSION = 1;

function compareStrings(a, b) {
  if (a < b) return -1;
  if (a > b) return 1;
  return 0;
}

function toHexBytes(bytes) {
  return [...bytes].map((byte) => byte.toString(16).padStart(2, '0')).join(' ');
}

/** Finds world builders without running the aggregator or the unrelated media build. */
export function discoverWorldBuilders(rootDir) {
  const base = resolve(rootDir ?? ROOT);
  const toolsDir = join(base, 'tools');
  if (!existsSync(toolsDir)) return [];

  let entries;
  try {
    entries = readdirSync(toolsDir, { withFileTypes: true });
  } catch {
    return [];
  }

  const builders = [];
  for (const entry of entries) {
    if (!entry.isFile()) continue;
    const file = entry.name;
    if (file === 'build-all-xr.mjs' || file === 'build-demo-reel.mjs' || file.endsWith('.test.mjs')) continue;
    const match = /^build-(.+)\.mjs$/.exec(file);
    if (!match) continue;
    const name = match[1];
    if (!name || name.startsWith('.')) continue;
    builders.push({
      name,
      file,
      path: join(toolsDir, file),
      relativePath: `tools/${file}`,
    });
  }

  builders.sort((a, b) => compareStrings(a.name, b.name) || compareStrings(a.file, b.file));
  return builders;
}

function toWasmBuffer(input) {
  if (Buffer.isBuffer(input)) return input;
  if (input instanceof Uint8Array) {
    return Buffer.from(input.buffer, input.byteOffset, input.byteLength);
  }
  if (input instanceof ArrayBuffer) return Buffer.from(input);
  throw new TypeError('inspectWasmBinary expects a Buffer, Uint8Array, or ArrayBuffer');
}

/**
 * Validates a WASM binary header (\0asm + version 1) and computes raw bytes,
 * gzip bytes and the SHA-256 digest. Never throws on malformed binary content.
 */
export function inspectWasmBinary(input) {
  const bytes = toWasmBuffer(input);
  const rawBytes = bytes.length;
  const sha256 = createHash('sha256').update(bytes).digest('hex');
  const gzipBytes = gzipLength(bytes);
  const magicOk =
    rawBytes >= 4 && WASM_MAGIC.every((expected, index) => bytes[index] === expected);
  const version = rawBytes >= 8 ? bytes.readUInt32LE(4) : null;

  let error;
  if (rawBytes < 8) {
    error = `truncated WASM header: ${rawBytes} bytes (expected at least 8)`;
  } else if (!magicOk) {
    error = `invalid WASM magic: expected 00 61 73 6d, got ${toHexBytes(bytes.subarray(0, 4))}`;
  } else if (version !== WASM_VERSION) {
    error = `unsupported WASM version: ${version} (expected ${WASM_VERSION})`;
  }

  const valid = error === undefined;
  const result = {
    valid,
    magicOk,
    version,
    bytes: rawBytes,
    rawBytes,
    gzipBytes,
    sha256,
  };
  if (error) result.error = error;
  return result;
}

/**
 * Scans `siteXrDir` for `.wasm` binaries and builds a deterministic manifest.
 * Valid binaries live in `binaries`; malformed files are reported in `invalid`.
 */
export function scanBuiltWorlds(siteXrDir) {
  const dir = siteXrDir ?? join(ROOT, 'site/xr');

  let files = [];
  try {
    files = readdirSync(dir, { withFileTypes: true })
      .filter((entry) => entry.isFile() && entry.name.toLowerCase().endsWith('.wasm'))
      .map((entry) => entry.name)
      .sort(compareStrings);
  } catch (error) {
    if (error && error.code === 'ENOENT') {
      files = [];
    } else {
      throw error;
    }
  }

  const binaries = [];
  const invalid = [];

  for (const file of files) {
    const filePath = join(dir, file);
    const inspected = inspectWasmBinary(readFileSync(filePath));
    const name = file.replace(/\.wasm$/i, '');
    const entry = {
      name,
      file,
      path: filePath,
      ...inspected,
      status: inspected.valid ? 'OK' : 'INVALID',
    };
    if (inspected.valid) binaries.push(entry);
    else invalid.push(entry);
  }

  return {
    generator: GENERATOR,
    schemaVersion: SCHEMA_VERSION,
    siteXr: dir,
    count: binaries.length,
    scannedCount: files.length,
    totalBytes: binaries.reduce((sum, entry) => sum + entry.bytes, 0),
    totalGzipBytes: binaries.reduce((sum, entry) => sum + entry.gzipBytes, 0),
    binaries,
    invalid,
  };
}

/** Renders a Markdown summary table with Raw KB, Gzip KB, SHA-256 prefix and Status. */
export function formatBuildSummaryTable(entries = []) {
  const rows = Array.isArray(entries) ? entries : (entries?.binaries ?? []);
  const lines = [
    '| World | Raw KB | Gzip KB | SHA-256 | Status |',
    '| --- | ---: | ---: | --- | --- |',
  ];

  if (rows.length === 0) {
    lines.push('| _(none)_ | 0.0 | 0.0 | ------------ | EMPTY |');
    return lines.join('\n');
  }

  for (const entry of rows) {
    const rawName =
      entry?.name ??
      (typeof entry?.file === 'string' ? entry.file.replace(/\.wasm$/i, '') : 'unknown');
    const name = String(rawName).replace(/\|/g, '\\|');
    const rawBytes = Number(entry?.rawBytes ?? entry?.bytes ?? 0);
    const gzipBytes = Number(entry?.gzipBytes ?? 0);
    const sha256 = typeof entry?.sha256 === 'string' ? entry.sha256 : '';
    const shaPrefix = sha256 ? sha256.slice(0, 12) : '------------';
    let status;
    if (entry?.status != null && entry.status !== '') status = String(entry.status);
    else if (entry?.valid === false) status = 'INVALID';
    else status = 'OK';

    lines.push(
      `| ${name} | ${(rawBytes / 1000).toFixed(1)} | ${(gzipBytes / 1000).toFixed(1)} | ${shaPrefix} | ${status} |`,
    );
  }

  return lines.join('\n');
}

function addOnlyNames(options, rawValue) {
  const names = String(rawValue)
    .split(',')
    .map((value) => value.trim())
    .filter(Boolean);
  if (names.length === 0) {
    throw new Error('--only requires at least one world name');
  }
  for (const name of names) {
    if (!options.only.includes(name)) options.only.push(name);
  }
}

/** Parses CLI arguments without touching the filesystem or spawning processes. */
export function parseCliArgs(argv = []) {
  const options = {
    list: false,
    manifestOnly: false,
    json: false,
    help: false,
    only: [],
  };

  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--list') {
      options.list = true;
    } else if (arg === '--manifest-only') {
      options.manifestOnly = true;
    } else if (arg === '--json') {
      options.json = true;
    } else if (arg === '--help' || arg === '-h') {
      options.help = true;
    } else if (arg === '--only') {
      const value = argv[++i];
      if (value === undefined || value.startsWith('--')) {
        throw new Error('--only requires a comma-separated list of world names');
      }
      addOnlyNames(options, value);
    } else if (arg.startsWith('--only=')) {
      addOnlyNames(options, arg.slice('--only='.length));
    } else {
      throw new Error(`Unknown argument: ${arg}`);
    }
  }

  return options;
}

/** Selects the requested builders (by world name) and rejects unknown names. */
export function selectWorldBuilders(worlds, only = []) {
  if (!Array.isArray(only) || only.length === 0) return [...worlds];

  const byName = new Map(worlds.map((world) => [world.name, world]));
  const unknown = [];
  const selected = [];

  for (const name of only) {
    const world = byName.get(name);
    if (!world) {
      unknown.push(name);
      continue;
    }
    if (!selected.includes(world)) selected.push(world);
  }

  if (unknown.length > 0) {
    const available = worlds.map((world) => world.name).join(', ') || '(none)';
    throw new Error(
      `Unknown world${unknown.length > 1 ? 's' : ''}: ${unknown.join(', ')} (available: ${available})`,
    );
  }

  return selected;
}

const HELP_TEXT = `Blood Aura — Unified Multi-World Blood ${BLOOD_VERSION} Builder & WASM Manifest Generator

Usage:
  node tools/build-all-xr.mjs [options]

Options:
  --list               List discovered world builders and built WASMs (no build)
  --only <a,b>         Build only the named world builders (e.g. --only xr,pulse)
  --manifest-only      Emit deterministic JSON manifest for site/xr/*.wasm without running blood
  --json               Emit machine-readable JSON
  --help, -h           Show this help

Examples:
  node tools/build-all-xr.mjs --list
  node tools/build-all-xr.mjs --only xr,pulse
  node tools/build-all-xr.mjs --manifest-only --json
`;

function buildWorld(world, rootDir) {
  const result = spawnSync(process.execPath, [world.path], {
    cwd: rootDir,
    encoding: 'utf8',
    env: { ...process.env, NO_COLOR: '1' },
    stdio: ['ignore', 'pipe', 'pipe'],
  });

  if (result.error) {
    return {
      name: world.name,
      script: world.relativePath,
      ok: false,
      exitCode: null,
      stdout: '',
      stderr: '',
      error: result.error.message,
    };
  }

  const ok = result.status === 0;
  const entry = {
    name: world.name,
    script: world.relativePath,
    ok,
    exitCode: result.status,
    stdout: result.stdout ?? '',
    stderr: result.stderr ?? '',
  };
  if (!ok) {
    entry.error = `${world.relativePath} exited with code ${result.status}`;
  }
  return entry;
}

function createListPayload(worlds, manifest) {
  return {
    generator: GENERATOR,
    schemaVersion: SCHEMA_VERSION,
    mode: 'list',
    worlds: worlds.map((world) => ({
      name: world.name,
      file: world.file,
      script: world.relativePath,
    })),
    manifest,
  };
}

function executeCli(argv, { rootDir, stdout, stderr }) {
  const options = parseCliArgs(argv);

  if (options.help) {
    stdout.write(HELP_TEXT);
    return 0;
  }

  const siteXrDir = join(rootDir, 'site/xr');

  if (options.manifestOnly) {
    const manifest = scanBuiltWorlds(siteXrDir);
    stdout.write(`${JSON.stringify(manifest, null, 2)}\n`);
    return 0;
  }

  if (options.list) {
    const worlds = selectWorldBuilders(discoverWorldBuilders(rootDir), options.only);
    const manifest = scanBuiltWorlds(siteXrDir);

    if (options.json) {
      stdout.write(`${JSON.stringify(createListPayload(worlds, manifest), null, 2)}\n`);
      return 0;
    }

    stdout.write(`Discovered world builders (${worlds.length}):\n`);
    if (worlds.length === 0) {
      stdout.write('  (none)\n');
    } else {
      const width = Math.max(...worlds.map((world) => world.name.length));
      for (const world of worlds) {
        stdout.write(`  - ${world.name.padEnd(width)}  ${world.relativePath}\n`);
      }
    }
    stdout.write(`\nBuilt WASM binaries in site/xr (${manifest.count}):\n`);
    stdout.write(`${formatBuildSummaryTable(manifest.binaries)}\n`);
    if (manifest.invalid.length > 0) {
      stdout.write(`\nInvalid WASM binaries (${manifest.invalid.length}):\n`);
      for (const entry of manifest.invalid) {
        stdout.write(`  - ${entry.file}: ${entry.error}\n`);
      }
    }
    return 0;
  }

  const worlds = selectWorldBuilders(discoverWorldBuilders(rootDir), options.only);
  const builds = [];

  for (const world of worlds) {
    if (!options.json) {
      stdout.write(`[build-all-xr] Building ${world.name} (${world.relativePath})...\n`);
    }
    const result = buildWorld(world, rootDir);
    builds.push(result);

    if (!options.json) {
      if (result.stdout) stdout.write(result.stdout.endsWith('\n') ? result.stdout : `${result.stdout}\n`);
      if (result.stderr) stderr.write(result.stderr.endsWith('\n') ? result.stderr : `${result.stderr}\n`);
      stdout.write(
        result.ok
          ? `[build-all-xr] ${world.name}: OK\n`
          : `[build-all-xr] ${world.name}: FAILED (${result.error})\n`,
      );
    }
  }

  const manifest = scanBuiltWorlds(siteXrDir);
  const buildsOk = builds.every((entry) => entry.ok);
  const pass = buildsOk && manifest.invalid.length === 0;

  if (options.json) {
    stdout.write(
      `${JSON.stringify(
        {
          generator: GENERATOR,
          schemaVersion: SCHEMA_VERSION,
          mode: 'build',
          builds,
          manifest,
          pass,
        },
        null,
        2,
      )}\n`,
    );
  } else {
    if (worlds.length === 0) {
      stdout.write('[build-all-xr] No world builders discovered.\n');
    }
    stdout.write(`\nWASM build summary (${manifest.count} binaries):\n`);
    stdout.write(`${formatBuildSummaryTable(manifest.binaries)}\n`);
    if (manifest.invalid.length > 0) {
      stdout.write(`\nInvalid WASM binaries (${manifest.invalid.length}):\n`);
      for (const entry of manifest.invalid) {
        stdout.write(`  - ${entry.file}: ${entry.error}\n`);
      }
    }
  }

  return pass ? 0 : 1;
}

/** Runs the CLI against rootDir; returns 0 on success and 1 on failure. */
export function runCli(argv = [], { rootDir = ROOT, stdout = process.stdout, stderr = process.stderr } = {}) {
  try {
    return executeCli(argv, { rootDir: resolve(rootDir), stdout, stderr });
  } catch (error) {
    stderr.write(`${error.message}\n`);
    return 1;
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exitCode = runCli(process.argv.slice(2));
}
