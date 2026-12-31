#!/usr/bin/env node
// Blood Aura — deterministic site manifest/stats generator.
//
// Scans the live repository and emits site/assets/site-stats.json with real,
// verified metrics: protocol command/mode counts, XR WASM world sizes + hashes,
// Android module/source/test/C++ counts, client JS module metrics, docs index,
// and canonical hardware/voice constants.
//
// Zero dependencies. Deterministic output (sorted arrays, no timestamp unless
// --include-timestamp is explicitly passed) so generated diffs stay clean.
//
// Usage:
//   node tools/generate-site-manifest.mjs [--out <path>] [--check] [--json]
//                                         [--include-timestamp]
//
// Exports:
//   collectSiteStats({ root, includeTimestamp })
//   writeSiteStats({ root, outPath, includeTimestamp })

import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { basename, dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipLength } from './xr-size.mjs';
import { readBloodVersion } from './blood-workspace.mjs';
import { isDeepStrictEqual } from 'node:util';

export const REPO_ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
export const DEFAULT_OUT_PATH = 'site/assets/site-stats.json';
export const SCHEMA_VERSION = '1.0.0';

// Canonical Blood Aura hardware + voice constants (mirrored in site copy/docs).
export const CANONICAL_CONSTANTS = Object.freeze({
  fovDeg: 70,
  resolutionPerEye: '1920x1200',
  ppd: 32,
  maxRefreshHz: 120,
  peakNits: 1050,
  voicesCount: 22,
  languagesCount: 9,
  ttfaMedianMs: 47,
});

const IGNORED_ANDROID_DIRS = new Set(['.git', '.cxx', '.gradle', '.kotlin', 'build', 'node_modules']);

const compareStrings = (a, b) => (a < b ? -1 : a > b ? 1 : 0);

const readJson = (file) => JSON.parse(readFileSync(file, 'utf8'));

const walkFiles = (dir, predicate, acc = []) => {
  if (!existsSync(dir)) return acc;
  const entries = readdirSync(dir, { withFileTypes: true }).sort((a, b) => compareStrings(a.name, b.name));
  for (const entry of entries) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      if (IGNORED_ANDROID_DIRS.has(entry.name)) continue;
      walkFiles(full, predicate, acc);
    } else if (entry.isFile() && predicate(entry.name, full)) {
      acc.push(full);
    }
  }
  return acc;
};

/**
 * Collect verified repository metrics.
 *
 * @param {{ root?: string, includeTimestamp?: boolean }} [options]
 * @returns {Record<string, any>}
 */
export function collectSiteStats(options = {}) {
  const root = resolve(options.root || REPO_ROOT);
  const includeTimestamp = Boolean(options.includeTimestamp);

  // ── Protocol ──────────────────────────────────────────────────────────────
  const protocolPath = join(root, 'shared', 'protocol', 'aura_commands.json');
  const protocol = readJson(protocolPath);
  const commands = Array.isArray(protocol.commands) ? protocol.commands : [];
  const modes = Array.isArray(protocol.modes) ? protocol.modes : [];
  const protocolVersion = protocol.version || protocol.schemaVersion || '1.0.0';

  // ── XR WASM worlds ────────────────────────────────────────────────────────
  const xrDir = join(root, 'site', 'xr');
  const wasmFiles = existsSync(xrDir)
    ? readdirSync(xrDir, { withFileTypes: true })
        .filter((entry) => entry.isFile() && entry.name.endsWith('.wasm'))
        .map((entry) => entry.name)
        .sort(compareStrings)
    : [];

  const wasmWorlds = wasmFiles.map((file) => {
    const full = join(xrDir, file);
    const buffer = readFileSync(full);
    const rawBytes = buffer.length;
    const gzipBytes = gzipLength(buffer);
    const sha256 = createHash('sha256').update(buffer).digest('hex');
    return {
      id: basename(file, '.wasm'),
      file,
      rawBytes,
      gzipBytes,
      sha256,
    };
  });

  const totalRawBytes = wasmWorlds.reduce((sum, world) => sum + world.rawBytes, 0);
  const totalGzipBytes = wasmWorlds.reduce((sum, world) => sum + world.gzipBytes, 0);

  // ── Android project ───────────────────────────────────────────────────────
  const androidDir = join(root, 'android');
  const androidFiles = walkFiles(androidDir, () => true);
  const androidModules = new Set();
  for (const file of androidFiles) {
    const name = basename(file);
    if (name !== 'build.gradle' && name !== 'build.gradle.kts') continue;
    const moduleDir = dirname(file);
    if (resolve(moduleDir) === resolve(androidDir)) continue; // root project script
    androidModules.add(moduleDir);
  }

  let androidKotlinMainFiles = 0;
  let androidKotlinTestFiles = 0;
  let androidCppHeaders = 0;
  let androidCppSources = 0;

  for (const file of androidFiles) {
    const rel = relative(androidDir, file).split('\\').join('/');
    if (file.endsWith('.kt')) {
      if (/(?:^|\/)src\/main\//.test(rel)) androidKotlinMainFiles += 1;
      else if (/(?:^|\/)src\/test\//.test(rel)) androidKotlinTestFiles += 1;
    } else if (file.endsWith('.hpp')) {
      androidCppHeaders += 1;
    } else if (file.endsWith('.cpp')) {
      androidCppSources += 1;
    }
  }

  // ── Client JS modules ─────────────────────────────────────────────────────
  const jsDir = join(root, 'site', 'js');
  const jsFiles = existsSync(jsDir)
    ? readdirSync(jsDir, { withFileTypes: true })
        .filter((entry) => entry.isFile() && entry.name.endsWith('.js'))
        .map((entry) => entry.name)
        .sort(compareStrings)
    : [];
  const jsTotalBytes = jsFiles.reduce((sum, file) => sum + statSync(join(jsDir, file)).size, 0);

  // ── Docs ──────────────────────────────────────────────────────────────────
  const docsDir = join(root, 'docs');
  const docs = existsSync(docsDir)
    ? readdirSync(docsDir, { withFileTypes: true })
        .filter((entry) => entry.isFile() && entry.name.endsWith('.md'))
        .map((entry) => entry.name)
        .sort(compareStrings)
    : [];

  const stats = {
    schemaVersion: SCHEMA_VERSION,
    project: protocol.project || 'Blood Aura',
    protocolVersion,
    bloodVersion: readBloodVersion(root),
    commandsCount: commands.length,
    modesCount: modes.length,
    wasmWorldsCount: wasmWorlds.length,
    wasmWorlds,
    totalRawBytes,
    totalGzipBytes,
    androidModules: androidModules.size,
    androidKotlinMainFiles,
    androidKotlinTestFiles,
    androidKotlinFiles: androidKotlinMainFiles + androidKotlinTestFiles,
    androidCppHeaders,
    androidCppSources,
    androidCppFiles: androidCppHeaders + androidCppSources,
    jsModules: jsFiles.length,
    jsTotalBytes,
    docsCount: docs.length,
    docs,
    ...CANONICAL_CONSTANTS,
  };

  if (includeTimestamp) {
    stats.generatedAt = new Date().toISOString();
  }

  return stats;
}

/**
 * Serialize stats with stable pretty formatting and trailing newline.
 * @param {Record<string, any>} stats
 */
export const serializeSiteStats = (stats) => `${JSON.stringify(stats, null, 2)}\n`;

/**
 * Generate + write site-stats.json.
 *
 * @param {{ root?: string, outPath?: string, includeTimestamp?: boolean }} [options]
 * @returns {Record<string, any>} the collected stats
 */
export function writeSiteStats(options = {}) {
  const root = resolve(options.root || REPO_ROOT);
  const outPath = options.outPath
    ? resolve(options.outPath)
    : join(root, DEFAULT_OUT_PATH);
  const stats = collectSiteStats({ root, includeTimestamp: Boolean(options.includeTimestamp) });
  mkdirSync(dirname(outPath), { recursive: true });
  writeFileSync(outPath, serializeSiteStats(stats), 'utf8');
  return stats;
}

/**
 * Check whether an existing stats file matches freshly collected stats.
 *
 * @param {{ root?: string, outPath?: string }} [options]
 * @returns {{ ok: boolean, outPath: string, reason?: string, stats?: Record<string, any> }}
 */
export function checkSiteStats(options = {}) {
  const root = resolve(options.root || REPO_ROOT);
  const outPath = options.outPath
    ? resolve(options.outPath)
    : join(root, DEFAULT_OUT_PATH);
  if (!existsSync(outPath)) {
    return { ok: false, outPath, reason: `missing ${outPath}` };
  }
  let existing;
  try {
    existing = JSON.parse(readFileSync(outPath, 'utf8'));
  } catch (error) {
    return { ok: false, outPath, reason: `invalid JSON in ${outPath}: ${error.message}` };
  }
  const current = collectSiteStats({ root });
  if (!Array.isArray(existing?.wasmWorlds) || existing.wasmWorlds.length !== current.wasmWorlds.length) {
    return { ok: false, outPath, reason: 'site stats world list is out of date' };
  }
  // zlib versions can produce slightly different lengths for identical input.
  // Only the compressed sizes can vary. Check every published value and its sum.
  let total = 0;
  for (const [index, expected] of current.wasmWorlds.entries()) {
    const world = existing.wasmWorlds[index];
    if (!isDeepStrictEqual({ ...world, gzipBytes: expected.gzipBytes }, expected)) {
      return { ok: false, outPath, reason: `site stats are out of date for ${expected.file}` };
    }
    const bytes = world.gzipBytes;
    if (!Number.isSafeInteger(bytes) || bytes <= 0 ||
        Math.abs(bytes - expected.gzipBytes) > Math.max(bytes, expected.gzipBytes) * 0.05) {
      return { ok: false, outPath, reason: `invalid gzip size for ${expected.file}` };
    }
    total += bytes;
  }
  if (existing.totalGzipBytes !== total) {
    return { ok: false, outPath, reason: 'site stats gzip total does not match the world sizes' };
  }
  const normalized = { ...existing, wasmWorlds: current.wasmWorlds, totalGzipBytes: current.totalGzipBytes };
  if (!isDeepStrictEqual(normalized, current)) {
    return { ok: false, outPath, reason: 'site stats are out of date' };
  }
  return { ok: true, outPath, stats: current };
}

function parseArgs(argv) {
  const args = {
    outPath: null,
    check: false,
    json: false,
    includeTimestamp: false,
    help: false,
  };
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--out') {
      const value = argv[i + 1];
      if (!value || value.startsWith('--')) throw new Error('--out requires a path');
      args.outPath = value;
      i += 1;
    } else if (arg.startsWith('--out=')) {
      const value = arg.slice('--out='.length);
      if (!value) throw new Error('--out requires a path');
      args.outPath = value;
    } else if (arg === '--check') {
      args.check = true;
    } else if (arg === '--json') {
      args.json = true;
    } else if (arg === '--include-timestamp') {
      args.includeTimestamp = true;
    } else if (arg === '--help' || arg === '-h') {
      args.help = true;
    } else {
      throw new Error(`unknown argument: ${arg}`);
    }
  }
  return args;
}

function main(argv = process.argv.slice(2)) {
  let args;
  try {
    args = parseArgs(argv);
  } catch (error) {
    console.error(`generate-site-manifest: ${error.message}`);
    return 2;
  }
  if (args.help) {
    console.log('Usage: node tools/generate-site-manifest.mjs [--out <path>] [--check] [--json] [--include-timestamp]');
    return 0;
  }

  const root = REPO_ROOT;
  const outPath = args.outPath ? resolve(args.outPath) : join(root, DEFAULT_OUT_PATH);

  if (args.check) {
    const result = checkSiteStats({ root, outPath });
    if (result.ok) {
      if (args.json) {
        console.log(JSON.stringify({ ok: true, outPath: result.outPath }, null, 2));
      } else {
        console.log(`✓ site stats up to date: ${relative(root, result.outPath) || result.outPath}`);
      }
      return 0;
    }
    if (args.json) {
      console.log(JSON.stringify({ ok: false, outPath: result.outPath, reason: result.reason }, null, 2));
    } else {
      console.error(`✗ site stats check failed: ${result.reason}`);
    }
    return 1;
  }

  const stats = writeSiteStats({
    root,
    outPath,
    includeTimestamp: args.includeTimestamp,
  });

  if (args.json) {
    console.log(serializeSiteStats(stats).trimEnd());
  } else {
    console.log(`✓ wrote ${outPath}`);
    console.log(
      `  protocol ${stats.protocolVersion}: ${stats.commandsCount} commands, ${stats.modesCount} modes`,
    );
    console.log(
      `  ${stats.wasmWorldsCount} WASM worlds: ${stats.totalRawBytes} raw / ${stats.totalGzipBytes} gzip bytes`,
    );
    console.log(
      `  android: ${stats.androidModules} modules, ${stats.androidKotlinMainFiles} main + ${stats.androidKotlinTestFiles} test .kt, ${stats.androidCppFiles} C++`,
    );
    console.log(
      `  site: ${stats.jsModules} JS modules (${stats.jsTotalBytes} bytes), ${stats.docsCount} docs`,
    );
  }
  return 0;
}

const isDirectRun = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isDirectRun) {
  process.exitCode = main();
}
