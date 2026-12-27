#!/usr/bin/env node
// Blood Aura · Blood XR Developer Watch & Live WASM Hot-Reload CLI.
// Zero external dependencies — pure Node 20+ ESM.
//
// Watches a Blood XR world's `.blood` sources, rebuilds it through its existing
// `tools/build-*.mjs` builder, and serves the freshly compiled WASM over a
// LAN-only HTTP + SSE hot-reload endpoint for XREAL Aura glasses on Wi-Fi 7 and
// browser developer tools.
//
// Usage:
//   node scripts/dev-bloodxr.mjs [--world pulse] [--port 7788] [--host 127.0.0.1]
//                                [--dry-run] [--once] [--json] [--help]

import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, statSync, watch } from 'node:fs';
import { createServer } from 'node:http';
import { basename, join, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

export const root = resolve(fileURLToPath(new URL('..', import.meta.url)));

export const SERVICE = 'bloodxr-dev-hot-reload';
export const DEFAULT_WORLD = 'stage';
export const DEFAULT_PORT = 7788;
export const DEFAULT_HOST = '127.0.0.1';
export const DEFAULT_CHUNK_BYTES = 65536;
export const DEFAULT_DEBOUNCE_MS = 150;
export const PROTOCOL_VERSION = 1;
export const ABI_VERSION = 1;
export const WASM_MAGIC = [0x00, 0x61, 0x73, 0x6d];
export const MAX_WASM_BYTES = 16 * 1024 * 1024;

export const WORLD_NAMES = [
  'stage',
  'blood-aura',
  'pulse',
  'cinema',
  'zen',
  'solar',
  'beats',
  'whiteboard',
  'tabletop',
  'cyberdeck',
];

const ANSI = {
  reset: '\x1b[0m',
  bold: '\x1b[1m',
  dim: '\x1b[2m',
  red: '\x1b[31m',
  green: '\x1b[32m',
  yellow: '\x1b[33m',
  cyan: '\x1b[36m',
};

function colorsEnabled(env = process.env) {
  if (env.NO_COLOR && env.NO_COLOR !== '') return false;
  if (env.FORCE_COLOR === '0') return false;
  return true;
}

function bold(text, env = process.env) {
  return colorsEnabled(env) ? `${ANSI.bold}${text}${ANSI.reset}` : String(text);
}

function dim(text, env = process.env) {
  return colorsEnabled(env) ? `${ANSI.dim}${text}${ANSI.reset}` : String(text);
}

export class CliError extends Error {
  constructor(message, exitCode = 2) {
    super(message);
    this.name = 'CliError';
    this.exitCode = exitCode;
  }
}

const WORLD_DEFINITIONS = {
  stage: {
    source: 'xr-engine',
    builder: 'tools/build-xr.mjs',
    output: 'site/xr/blood-aura.wasm',
    dist: 'dist/blood-aura.wasm',
    canonical: 'blood-aura',
  },
  'blood-aura': {
    source: 'xr-engine',
    builder: 'tools/build-xr.mjs',
    output: 'site/xr/blood-aura.wasm',
    dist: 'dist/blood-aura.wasm',
    canonical: 'blood-aura',
  },
  pulse: {
    source: 'xr-engine/pulse',
    builder: 'tools/build-pulse.mjs',
    output: 'site/xr/aura-pulse.wasm',
    dist: 'dist/aura-pulse.wasm',
    canonical: 'pulse',
  },
  cinema: {
    source: 'xr-engine/cinema',
    builder: 'tools/build-cinema.mjs',
    output: 'site/xr/aura-cinema.wasm',
    dist: 'dist/aura-cinema.wasm',
    canonical: 'cinema',
  },
  zen: {
    source: 'xr-engine/zen',
    builder: 'tools/build-zen.mjs',
    output: 'site/xr/aura-zen.wasm',
    dist: 'dist/aura-zen.wasm',
    canonical: 'zen',
  },
  solar: {
    source: 'xr-engine/solar',
    builder: 'tools/build-solar.mjs',
    output: 'site/xr/aura-solar.wasm',
    dist: 'dist/aura-solar.wasm',
    canonical: 'solar',
  },
  beats: {
    source: 'xr-engine/beats',
    builder: 'tools/build-beats.mjs',
    output: 'site/xr/aura-beats.wasm',
    dist: 'dist/aura-beats.wasm',
    canonical: 'beats',
  },
  whiteboard: {
    source: 'xr-engine/whiteboard',
    builder: 'tools/build-whiteboard.mjs',
    output: 'site/xr/aura-whiteboard.wasm',
    dist: 'dist/aura-whiteboard.wasm',
    canonical: 'whiteboard',
  },
  tabletop: {
    source: 'xr-engine/tabletop',
    builder: 'tools/build-tabletop.mjs',
    output: 'site/xr/aura-tabletop.wasm',
    dist: 'dist/aura-tabletop.wasm',
    canonical: 'tabletop',
  },
  cyberdeck: {
    source: 'xr-engine/cyberdeck',
    builder: 'tools/build-cyberdeck.mjs',
    output: 'site/xr/aura-cyberdeck.wasm',
    dist: 'dist/aura-cyberdeck.wasm',
    canonical: 'cyberdeck',
  },
};

// Friendly aliases accepted from CLI flags or tests without changing the catalog.
const WORLD_ALIASES = {
  'blood_aura': 'blood-aura',
  'blood-aura-stage': 'blood-aura',
  'blood_aura_stage': 'blood-aura',
  'aura-stage': 'stage',
  'aura-pulse': 'pulse',
  'aura-pulse.wasm': 'pulse',
  'aura-pulse_wasm': 'pulse',
  'aura-cinema': 'cinema',
  'aura-zen': 'zen',
  'aura-solar': 'solar',
  'aura-beats': 'beats',
  'aura-whiteboard': 'whiteboard',
  'aura-tabletop': 'tabletop',
  'aura-cyberdeck': 'cyberdeck',
};

function normalizeWorldName(worldName) {
  if (typeof worldName !== 'string') return '';
  let value = worldName.trim().toLowerCase();
  if (value.endsWith('.wasm')) value = value.slice(0, -'.wasm'.length);
  if (WORLD_DEFINITIONS[value]) return value;
  if (WORLD_ALIASES[value]) return WORLD_ALIASES[value];
  if (WORLD_ALIASES[`aura-${value}`]) return WORLD_ALIASES[`aura-${value}`];
  if (value.startsWith('aura-') && WORLD_DEFINITIONS[value.slice('aura-'.length)]) {
    return value.slice('aura-'.length);
  }
  if (value.startsWith('blood-aura-') && WORLD_DEFINITIONS[value.slice('blood-aura-'.length)]) {
    return value.slice('blood-aura-'.length);
  }
  return value;
}

function safeIsDirectory(path) {
  try {
    return existsSync(path) && statSync(path).isDirectory();
  } catch {
    return false;
  }
}

function safeIsFile(path) {
  try {
    return existsSync(path) && statSync(path).isFile();
  } catch {
    return false;
  }
}

/**
 * Resolves a Blood XR world name to its source directory, builder script and
 * published `.wasm` output path. Pure path resolution — never requires the
 * source or builder to exist yet so new worlds can be planned before creation.
 *
 * @param {string} worldName
 * @param {string} [rootDir]
 */
export function resolveWorldTarget(worldName, rootDir = root) {
  const normalized = normalizeWorldName(worldName);
  const definition = WORLD_DEFINITIONS[normalized];
  if (!definition) {
    throw new CliError(
      `Unknown Blood XR world "${worldName ?? ''}". Expected one of: ${WORLD_NAMES.join(', ')}.`,
      2,
    );
  }
  const base = resolve(rootDir ?? root);
  const sourceDir = resolve(base, definition.source);
  const builder = resolve(base, definition.builder);
  const outputWasm = resolve(base, definition.output);
  const distWasm = resolve(base, definition.dist);
  const outputFileName = basename(outputWasm);

  return {
    requested: worldName,
    world: normalized,
    name: normalized,
    worldId: normalized,
    canonicalId: definition.canonical,
    sourceDir,
    source: sourceDir,
    sourceRelative: definition.source,
    builder,
    builderScript: builder,
    builderPath: builder,
    builderRelative: definition.builder,
    outputWasm,
    output: outputWasm,
    wasmPath: outputWasm,
    outputPath: outputWasm,
    outputFile: outputFileName,
    outputRelative: definition.output,
    distWasm,
    watchDirs: [sourceDir],
    watchExtension: '.blood',
    sourceExists: safeIsDirectory(sourceDir),
    builderExists: safeIsFile(builder),
    outputExists: safeIsFile(outputWasm),
  };
}

/**
 * Validates that a host is a loopback or RFC1918 private LAN address.
 * Public internet addresses, wildcard binds (0.0.0.0 / ::) and host-name
 * injection attempts are rejected so hot reload never leaks onto the internet.
 *
 * @param {string} host
 * @returns {boolean}
 */
export function isLanAddress(host) {
  if (typeof host !== 'string' || host.length === 0) return false;
  if (/^localhost$/i.test(host)) return true;

  const parts = host.split('.');
  if (parts.length !== 4) return false;
  for (const part of parts) {
    // Reject empty parts, signs, whitespace, and octal/hex/leading-zero tricks.
    if (!/^(0|[1-9][0-9]{0,2})$/.test(part)) return false;
  }
  const octets = parts.map((part) => Number(part));
  if (octets.some((value) => !Number.isInteger(value) || value < 0 || value > 255)) return false;

  const [a, b] = octets;
  if (a === 127) return host === '127.0.0.1';
  if (a === 10) return true;
  if (a === 192 && b === 168) return true;
  if (a === 172 && b >= 16 && b <= 31) return true;
  return false;
}

export function lanPolicyDescription() {
  return '127.0.0.1, localhost, 10.*, 192.168.*, 172.16-31.*';
}

function assertLanHost(host) {
  if (!isLanAddress(host)) {
    throw new CliError(
      `Refusing to use non-LAN address "${host}". Hot reload is LAN-only for security; allowed: ${lanPolicyDescription()}.`,
      2,
    );
  }
}

function toWasmBuffer(input) {
  if (Buffer.isBuffer(input)) return input;
  if (input instanceof ArrayBuffer) return Buffer.from(input);
  if (input instanceof Uint8Array) return Buffer.from(input.buffer, input.byteOffset, input.byteLength);
  throw new TypeError('chunkWasmPayload expects a Buffer, Uint8Array, or ArrayBuffer');
}

function assertWasmHeader(bytes) {
  if (bytes.length < 8) {
    throw new Error(
      `Invalid WebAssembly binary: truncated header (${bytes.length} bytes, need at least 8 starting with \\0asm)`,
    );
  }
  for (let i = 0; i < WASM_MAGIC.length; i += 1) {
    if (bytes[i] !== WASM_MAGIC[i]) {
      throw new Error(
        'Invalid WebAssembly binary: missing \\0asm magic header (expected 00 61 73 6d)',
      );
    }
  }
}

/**
 * Chunks a compiled WASM buffer into protocol-exact BloodXrHotReloadClient
 * frames (BINARY_READY followed by BINARY_CHUNK base64 payloads).
 *
 * @param {Buffer|Uint8Array|ArrayBuffer} buffer
 * @param {{ worldId: string, buildSeq: number, chunkBytes?: number }} options
 * @returns {Array<object>} frames (also exposes non-enumerable metadata helpers)
 */
export function chunkWasmPayload(buffer, options = {}) {
  const bytes = toWasmBuffer(buffer);
  const { worldId, buildSeq = 1, chunkBytes = DEFAULT_CHUNK_BYTES } = options ?? {};

  if (typeof worldId !== 'string' || worldId.trim() === '') {
    throw new TypeError('chunkWasmPayload requires a non-empty worldId string');
  }
  if (!Number.isInteger(buildSeq) || buildSeq < 0) {
    throw new TypeError('chunkWasmPayload requires buildSeq to be a non-negative integer');
  }
  if (!Number.isInteger(chunkBytes) || chunkBytes <= 0) {
    throw new TypeError('chunkWasmPayload requires chunkBytes to be a positive integer');
  }

  assertWasmHeader(bytes);

  const sha256Hex = createHash('sha256').update(bytes).digest('hex');
  const byteSize = bytes.length;
  const chunkCount = Math.ceil(byteSize / chunkBytes);

  const frames = [
    {
      type: 'BINARY_READY',
      worldId,
      buildSeq,
      sha256Hex,
      byteSize,
      chunkCount,
    },
  ];

  for (let chunkIndex = 0; chunkIndex < chunkCount; chunkIndex += 1) {
    const start = chunkIndex * chunkBytes;
    const end = Math.min(start + chunkBytes, byteSize);
    frames.push({
      type: 'BINARY_CHUNK',
      buildSeq,
      chunkIndex,
      payload: bytes.subarray(start, end).toString('base64'),
    });
  }

  const metadata = {
    frames,
    ready: frames[0],
    chunks: frames.slice(1),
    worldId,
    buildSeq,
    sha256Hex,
    sha256: sha256Hex,
    byteSize,
    size: byteSize,
    chunkCount,
    chunkBytes,
  };
  for (const [key, value] of Object.entries(metadata)) {
    Object.defineProperty(frames, key, {
      value,
      enumerable: false,
      writable: false,
      configurable: true,
    });
  }
  return frames;
}

/**
 * Coalesces rapid `.blood` saves into a single trailing-edge invocation.
 * Returns a callable scheduler function with `.schedule()`, `.cancel()`,
 * `.flush()`, `.isPending()` and a `.pending` getter attached.
 *
 * @param {number} delayMs
 * @param {Function} fn
 */
export function createDebounceScheduler(delayMs, fn) {
  if (typeof fn !== 'function') {
    throw new TypeError('createDebounceScheduler requires a callback function');
  }
  if (typeof delayMs !== 'number' || !Number.isFinite(delayMs) || delayMs < 0) {
    throw new TypeError('createDebounceScheduler requires delayMs to be a non-negative number');
  }

  let timer = null;
  let lastArgs = null;
  let runs = 0;
  let cancellations = 0;

  function scheduler(...args) {
    lastArgs = args;
    if (timer !== null) clearTimeout(timer);
    timer = setTimeout(() => {
      timer = null;
      const callArgs = lastArgs ?? [];
      lastArgs = null;
      runs += 1;
      fn(...callArgs);
    }, delayMs);
    return scheduler;
  }

  scheduler.schedule = scheduler;
  scheduler.trigger = scheduler;

  scheduler.cancel = () => {
    if (timer === null) return false;
    clearTimeout(timer);
    timer = null;
    lastArgs = null;
    cancellations += 1;
    return true;
  };

  scheduler.flush = () => {
    if (timer === null) return undefined;
    clearTimeout(timer);
    timer = null;
    const callArgs = lastArgs ?? [];
    lastArgs = null;
    runs += 1;
    return fn(...callArgs);
  };

  scheduler.isPending = () => timer !== null;
  Object.defineProperty(scheduler, 'pending', {
    get() {
      return timer !== null;
    },
    enumerable: false,
  });
  Object.defineProperty(scheduler, 'stats', {
    get() {
      return { runs, cancellations, pending: timer !== null };
    },
    enumerable: false,
  });
  return scheduler;
}

function jsonResponse(res, statusCode, payload, extraHeaders = {}, method = 'GET') {
  const body = Buffer.from(JSON.stringify(payload), 'utf8');
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': body.length,
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
    'Access-Control-Allow-Origin': '*',
    ...extraHeaders,
  });
  if (method === 'HEAD') res.end();
  else res.end(body);
}

function textResponse(res, statusCode, text, extraHeaders = {}, method = 'GET') {
  const body = Buffer.from(String(text), 'utf8');
  res.writeHead(statusCode, {
    'Content-Type': 'text/plain; charset=utf-8',
    'Content-Length': body.length,
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
    'Access-Control-Allow-Origin': '*',
    ...extraHeaders,
  });
  if (method === 'HEAD') res.end();
  else res.end(body);
}

/**
 * Creates (but does not start) a LAN-only HTTP + SSE hot-reload server.
 * Returns a Node `http.Server` augmented with hot-reload helpers:
 * `beginBuild`/`publishBuildStarted`, `publishBinary`/`publishBuild`,
 * `publishError`, `broadcast`, `getStatus`, `getHealth`, `start`, `stop`.
 *
 * @param {{ port?: number, host?: string, worldId?: string, chunkBytes?: number }} [options]
 */
export function createHotReloadHttpServer(options = {}) {
  const port = options.port ?? DEFAULT_PORT;
  const host = options.host ?? DEFAULT_HOST;
  const worldId = options.worldId ?? 'blood-aura';
  const defaultChunkBytes = options.chunkBytes ?? DEFAULT_CHUNK_BYTES;

  assertLanHost(host);
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new CliError(`Invalid port "${port}". Expected an integer in 0..65535.`, 2);
  }
  if (typeof worldId !== 'string' || worldId.trim() === '') {
    throw new CliError('createHotReloadHttpServer requires a non-empty worldId.', 2);
  }
  if (!Number.isInteger(defaultChunkBytes) || defaultChunkBytes <= 0) {
    throw new CliError('createHotReloadHttpServer requires chunkBytes to be a positive integer.', 2);
  }

  const startedAtMs = Date.now();
  const state = {
    status: 'idle',
    buildSeq: 0,
    sha256Hex: null,
    byteSize: 0,
    chunkCount: 0,
    chunkBytes: defaultChunkBytes,
    error: null,
    compilerOutput: null,
    updatedAt: new Date().toISOString(),
    binary: null,
    lastFrames: [],
    buildsStarted: 0,
    buildsPublished: 0,
    buildsFailed: 0,
  };

  const sseClients = new Set();
  const heartbeatMs = 15000;

  function snapshot() {
    return {
      ok: true,
      service: SERVICE,
      protocolVersion: PROTOCOL_VERSION,
      abiVersion: ABI_VERSION,
      worldId,
      status: state.status,
      buildSeq: state.buildSeq,
      sha256Hex: state.sha256Hex,
      sha256: state.sha256Hex,
      byteSize: state.byteSize,
      size: state.byteSize,
      chunkCount: state.chunkCount,
      chunkBytes: state.chunkBytes,
      hasBinary: Boolean(state.binary),
      binaryAvailable: Boolean(state.binary),
      error: state.error,
      compilerOutput: state.compilerOutput,
      updatedAt: state.updatedAt,
      startedAt: new Date(startedAtMs).toISOString(),
      uptimeMs: Date.now() - startedAtMs,
      sseClients: sseClients.size,
      endpoints: {
        health: '/health',
        status: '/status',
        latestWasm: '/latest.wasm',
        events: '/events',
      },
      stats: {
        buildsStarted: state.buildsStarted,
        buildsPublished: state.buildsPublished,
        buildsFailed: state.buildsFailed,
      },
    };
  }

  function writeSse(res, frame) {
    const type = frame?.type || 'MESSAGE';
    const payload = JSON.stringify(frame);
    res.write(`event: ${type}\ndata: ${payload}\n\n`);
  }

  function broadcast(frameOrType, data) {
    let frame = frameOrType;
    if (typeof frameOrType === 'string') {
      frame = { type: frameOrType, ...(data ?? {}) };
    }
    if (!frame || typeof frame !== 'object') return 0;
    if (!frame.type && typeof frameOrType === 'string') frame.type = frameOrType;
    let delivered = 0;
    for (const client of [...sseClients]) {
      try {
        writeSse(client.res, frame);
        delivered += 1;
      } catch {
        removeSseClient(client);
      }
    }
    return delivered;
  }

  function removeSseClient(client) {
    if (!sseClients.delete(client)) return;
    if (client.heartbeat) clearInterval(client.heartbeat);
    try {
      if (!client.res.writableEnded) client.res.end();
    } catch {
      // client already gone
    }
  }

  function beginBuild(info = {}) {
    state.buildSeq = Number.isInteger(info.buildSeq) && info.buildSeq >= 0
      ? info.buildSeq
      : state.buildSeq + 1;
    state.status = 'building';
    state.error = null;
    state.compilerOutput = null;
    state.updatedAt = new Date().toISOString();
    state.buildsStarted += 1;
    const frame = {
      type: 'BUILD_STARTED',
      worldId,
      buildSeq: state.buildSeq,
    };
    broadcast(frame);
    return frame;
  }

  function publishBinary(buffer, publishOptions = {}) {
    if (
      buffer &&
      typeof buffer === 'object' &&
      !Buffer.isBuffer(buffer) &&
      !(buffer instanceof Uint8Array) &&
      !(buffer instanceof ArrayBuffer) &&
      'buffer' in buffer
    ) {
      publishOptions = { ...buffer, ...publishOptions };
      buffer = publishOptions.buffer;
    }
    const bytes = toWasmBuffer(buffer);
    if (bytes.length > MAX_WASM_BYTES) {
      throw new Error(`WASM binary is ${bytes.length} bytes, exceeding the ${MAX_WASM_BYTES} byte hot-reload limit`);
    }
    let buildSeq;
    if (Number.isInteger(publishOptions.buildSeq) && publishOptions.buildSeq >= 0) {
      buildSeq = publishOptions.buildSeq;
      state.buildSeq = Math.max(state.buildSeq, buildSeq);
    } else if (state.status === 'building' && state.buildSeq > 0) {
      buildSeq = state.buildSeq;
    } else {
      state.buildSeq += 1;
      buildSeq = state.buildSeq;
    }
    const chunkBytes = publishOptions.chunkBytes ?? state.chunkBytes;
    const frames = chunkWasmPayload(bytes, { worldId, buildSeq, chunkBytes });
    const ready = frames[0];
    const stored = Buffer.from(bytes);

    state.binary = stored;
    state.status = 'ready';
    state.sha256Hex = ready.sha256Hex;
    state.byteSize = ready.byteSize;
    state.chunkCount = ready.chunkCount;
    state.chunkBytes = chunkBytes;
    state.error = null;
    state.compilerOutput = null;
    state.updatedAt = new Date().toISOString();
    state.lastFrames = frames;
    state.buildsPublished += 1;

    for (const frame of frames) broadcast(frame);
    return {
      ok: true,
      worldId,
      buildSeq,
      sha256Hex: ready.sha256Hex,
      byteSize: ready.byteSize,
      chunkCount: ready.chunkCount,
      chunkBytes,
      frames,
    };
  }

  function publishError(error, errorOptions = {}) {
    const compilerOutput = errorOptions.compilerOutput
      ?? (typeof error === 'string' ? error : error?.message ?? String(error ?? 'Unknown build error'));
    state.status = 'error';
    state.error = compilerOutput;
    state.compilerOutput = compilerOutput;
    state.updatedAt = new Date().toISOString();
    state.buildsFailed += 1;
    if (Number.isInteger(errorOptions.buildSeq) && errorOptions.buildSeq >= 0) {
      state.buildSeq = Math.max(state.buildSeq, errorOptions.buildSeq);
    }
    const frame = {
      type: 'BUILD_ERROR',
      worldId,
      compilerOutput,
    };
    broadcast(frame);
    return frame;
  }

  function reset() {
    state.status = 'idle';
    state.buildSeq = 0;
    state.sha256Hex = null;
    state.byteSize = 0;
    state.chunkCount = 0;
    state.error = null;
    state.compilerOutput = null;
    state.binary = null;
    state.lastFrames = [];
    state.buildsStarted = 0;
    state.buildsPublished = 0;
    state.buildsFailed = 0;
    state.updatedAt = new Date().toISOString();
  }

  const server = createServer((req, res) => {
    const method = (req.method || 'GET').toUpperCase();
    let pathname;
    try {
      pathname = decodeURIComponent(new URL(req.url || '/', 'http://localhost').pathname);
    } catch {
      jsonResponse(res, 400, { ok: false, error: 'bad_request' }, {}, method);
      return;
    }

    if (method === 'OPTIONS') {
      res.writeHead(204, {
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Methods': 'GET, HEAD, OPTIONS',
        'Access-Control-Allow-Headers': 'Accept, Content-Type',
        'Content-Length': 0,
      });
      res.end();
      return;
    }
    if (method !== 'GET' && method !== 'HEAD') {
      jsonResponse(res, 405, { ok: false, error: 'method_not_allowed' }, { Allow: 'GET, HEAD, OPTIONS' }, method);
      return;
    }

    if (pathname === '/health') {
      const current = snapshot();
      jsonResponse(
        res,
        200,
        {
          ok: true,
          healthy: true,
          status: 'ok',
          buildStatus: current.status,
          service: SERVICE,
          protocolVersion: PROTOCOL_VERSION,
          abiVersion: ABI_VERSION,
          worldId,
          buildSeq: current.buildSeq,
          hasBinary: current.hasBinary,
          sseClients: current.sseClients,
          uptimeMs: current.uptimeMs,
          timestamp: new Date().toISOString(),
        },
        {},
        method,
      );
      return;
    }

    if (pathname === '/status') {
      const current = snapshot();
      jsonResponse(
        res,
        200,
        {
          ...current,
          latestWasmUrl: '/latest.wasm',
          eventsUrl: '/events',
        },
        {},
        method,
      );
      return;
    }

    if (pathname === '/latest.wasm') {
      if (!state.binary) {
        jsonResponse(
          res,
          404,
          {
            ok: false,
            error: 'no_binary',
            message: `No WASM build has been published for world "${worldId}" yet`,
            worldId,
            status: state.status,
          },
          {},
          method,
        );
        return;
      }
      res.writeHead(200, {
        'Content-Type': 'application/wasm',
        'Content-Length': state.binary.length,
        'Cache-Control': 'no-store, max-age=0',
        'X-Content-Type-Options': 'nosniff',
        'Access-Control-Allow-Origin': '*',
        'X-BloodXr-World-Id': worldId,
        'X-BloodXr-Build-Seq': String(state.buildSeq),
        'X-BloodXr-Sha256': state.sha256Hex ?? '',
        ETag: `"${state.sha256Hex ?? ''}"`,
      });
      if (method === 'HEAD') res.end();
      else res.end(state.binary);
      return;
    }

    if (pathname === '/events') {
      if (method === 'HEAD') {
        textResponse(res, 405, 'Use GET for the SSE event stream', { Allow: 'GET' }, method);
        return;
      }
      res.writeHead(200, {
        'Content-Type': 'text/event-stream; charset=utf-8',
        'Cache-Control': 'no-cache, no-store, no-transform',
        Connection: 'keep-alive',
        'X-Accel-Buffering': 'no',
        'X-Content-Type-Options': 'nosniff',
        'Access-Control-Allow-Origin': '*',
      });
      if (typeof res.flushHeaders === 'function') res.flushHeaders();
      res.write('retry: 1000\n\n');
      res.write(`: connected to ${SERVICE} world=${worldId}\n\n`);

      const client = { res, heartbeat: null };
      client.heartbeat = setInterval(() => {
        try {
          res.write(': keep-alive\n\n');
        } catch {
          removeSseClient(client);
        }
      }, heartbeatMs);
      if (typeof client.heartbeat.unref === 'function') client.heartbeat.unref();
      sseClients.add(client);
      req.on('close', () => removeSseClient(client));
      res.on('close', () => removeSseClient(client));
      res.on('error', () => removeSseClient(client));
      return;
    }

    jsonResponse(
      res,
      404,
      {
        ok: false,
        error: 'not_found',
        path: pathname,
        endpoints: ['/health', '/status', '/latest.wasm', '/events'],
      },
      {},
      method,
    );
  });

  const originalClose = server.close.bind(server);
  server.close = (callback) => {
    for (const client of [...sseClients]) removeSseClient(client);
    sseClients.clear();
    if (typeof server.closeIdleConnections === 'function') server.closeIdleConnections();
    return originalClose(callback);
  };

  server.hotReload = {
    worldId,
    host,
    port,
    state,
    snapshot,
    broadcast,
    beginBuild,
    publishBinary,
    publishError,
    reset,
  };
  server.worldId = worldId;
  server.host = host;
  server.requestedPort = port;
  server.chunkBytes = defaultChunkBytes;
  server.getStatus = () => ({ ...snapshot(), latestWasmUrl: '/latest.wasm', eventsUrl: '/events' });
  server.getHealth = () => ({
    ok: true,
    healthy: true,
    status: 'ok',
    buildStatus: state.status,
    service: SERVICE,
    protocolVersion: PROTOCOL_VERSION,
    abiVersion: ABI_VERSION,
    worldId,
    buildSeq: state.buildSeq,
    hasBinary: Boolean(state.binary),
    sseClients: sseClients.size,
    uptimeMs: Date.now() - startedAtMs,
  });
  server.beginBuild = beginBuild;
  server.markBuildStarted = beginBuild;
  server.publishBuildStarted = beginBuild;
  server.publishBinary = publishBinary;
  server.publishBuild = publishBinary;
  server.setBinary = publishBinary;
  server.publishError = publishError;
  server.publishBuildError = publishError;
  server.markBuildError = publishError;
  server.broadcast = broadcast;
  server.emitEvent = broadcast;
  server.reset = reset;
  server.sseClientCount = () => sseClients.size;

  server.start = () => new Promise((resolveStart, rejectStart) => {
    if (server.listening) {
      resolveStart(server.address());
      return;
    }
    const onError = (error) => {
      server.off('listening', onListening);
      rejectStart(error);
    };
    const onListening = () => {
      server.off('error', onError);
      resolveStart(server.address());
    };
    server.once('error', onError);
    server.once('listening', onListening);
    server.listen(port, host);
  });

  server.stop = () => new Promise((resolveStop, rejectStop) => {
    if (!server.listening) {
      resolveStop();
      return;
    }
    server.close((error) => {
      if (error) rejectStop(error);
      else resolveStop();
    });
  });

  server.getUrl = () => {
    const address = server.address();
    if (!address || typeof address === 'string') return null;
    return `http://${host}:${address.port}`;
  };

  return server;
}

function requireValue(argv, index, flag) {
  const value = argv[index + 1];
  if (value === undefined || value.startsWith('-')) {
    throw new CliError(`${flag} requires a value.`, 2);
  }
  return value;
}

function parsePort(value) {
  const text = String(value).trim();
  if (!/^\d+$/.test(text)) {
    throw new CliError(`Invalid --port "${value}". Expected an integer in 0..65535.`, 2);
  }
  const port = Number(text);
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new CliError(`Invalid --port "${value}". Expected an integer in 0..65535.`, 2);
  }
  return port;
}

export function parseArgs(argv = []) {
  const opts = {
    help: false,
    dryRun: false,
    once: false,
    json: false,
    world: DEFAULT_WORLD,
    port: DEFAULT_PORT,
    host: DEFAULT_HOST,
    debounceMs: DEFAULT_DEBOUNCE_MS,
  };

  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--help' || arg === '-h') {
      opts.help = true;
    } else if (arg === '--dry-run') {
      opts.dryRun = true;
    } else if (arg === '--once') {
      opts.once = true;
    } else if (arg === '--json') {
      opts.json = true;
    } else if (arg === '--world') {
      opts.world = requireValue(argv, i, '--world').trim();
      i += 1;
    } else if (arg.startsWith('--world=')) {
      opts.world = arg.slice('--world='.length).trim();
      if (!opts.world) throw new CliError('--world requires a world name.', 2);
    } else if (arg === '--port' || arg === '-p') {
      opts.port = parsePort(requireValue(argv, i, '--port'));
      i += 1;
    } else if (arg.startsWith('--port=')) {
      opts.port = parsePort(arg.slice('--port='.length));
    } else if (arg === '--host') {
      opts.host = requireValue(argv, i, '--host').trim();
      i += 1;
    } else if (arg.startsWith('--host=')) {
      opts.host = arg.slice('--host='.length).trim();
      if (!opts.host) throw new CliError('--host requires a LAN address.', 2);
    } else if (arg === '--debounce') {
      opts.debounceMs = parsePort(requireValue(argv, i, '--debounce'));
      i += 1;
    } else if (arg.startsWith('--debounce=')) {
      opts.debounceMs = parsePort(arg.slice('--debounce='.length));
    } else {
      throw new CliError(`Unknown option: ${arg}`, 2);
    }
  }

  if (!opts.help) {
    assertLanHost(opts.host);
  }
  return opts;
}

export function createDryRunPlan(opts, rootDir = root) {
  const target = resolveWorldTarget(opts.world, rootDir);
  assertLanHost(opts.host);
  const baseUrl = `http://${opts.host}:${opts.port}`;
  const command = `node ${target.builderRelative}`;
  return {
    dryRun: true,
    ok: true,
    service: SERVICE,
    project: 'Blood Aura',
    protocolVersion: PROTOCOL_VERSION,
    abiVersion: ABI_VERSION,
    world: {
      requested: target.requested,
      worldId: target.worldId,
      canonicalId: target.canonicalId,
      sourceDir: target.sourceDir,
      sourceExists: target.sourceExists,
      builder: target.builder,
      builderExists: target.builderExists,
      outputWasm: target.outputWasm,
      outputExists: target.outputExists,
      distWasm: target.distWasm,
    },
    server: {
      host: opts.host,
      port: opts.port,
      lanOnly: true,
      url: baseUrl,
      healthUrl: `${baseUrl}/health`,
      statusUrl: `${baseUrl}/status`,
      latestWasmUrl: `${baseUrl}/latest.wasm`,
      eventsUrl: `${baseUrl}/events`,
    },
    watch: {
      dirs: target.watchDirs,
      extension: '.blood',
      debounceMs: opts.debounceMs,
    },
    once: Boolean(opts.once),
    command,
    steps: [
      {
        label: 'Start LAN-only hot-reload HTTP/SSE server',
        command: `node scripts/dev-bloodxr.mjs --world ${target.worldId} --host ${opts.host} --port ${opts.port}`,
      },
      {
        label: 'Run initial build and publish latest.wasm',
        command,
      },
      {
        label: 'Watch .blood saves and rebuild',
        command: `watch ${target.sourceDir} (debounce ${opts.debounceMs}ms)`,
      },
    ],
  };
}

function formatBytes(bytes) {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${bytes} B`;
}

/**
 * Runs a world's real builder script (`tools/build-*.mjs`). Returns the
 * compiled WASM buffer plus captured compiler output; never throws on a
 * missing builder or non-zero exit.
 */
export function runWorldBuild(target, { rootDir = root, env = process.env, timeoutMs = 180000 } = {}) {
  return new Promise((resolveBuild) => {
    const startedAt = Date.now();
    if (!target || typeof target.builder !== 'string') {
      resolveBuild({
        ok: false,
        error: 'Invalid world target',
        compilerOutput: 'Invalid world target',
        exitCode: null,
        durationMs: 0,
        outputWasm: target?.outputWasm ?? null,
      });
      return;
    }
    if (!existsSync(target.builder)) {
      const message = `Builder script not found: ${target.builder}`;
      resolveBuild({
        ok: false,
        error: message,
        compilerOutput: message,
        exitCode: null,
        durationMs: Date.now() - startedAt,
        outputWasm: target.outputWasm,
        stdout: '',
        stderr: '',
      });
      return;
    }

    let child;
    try {
      child = spawn(process.execPath, [target.builder], {
        cwd: rootDir,
        env: { ...env, NO_COLOR: '1' },
        stdio: ['ignore', 'pipe', 'pipe'],
      });
    } catch (error) {
      const message = `Failed to start builder: ${error.message}`;
      resolveBuild({
        ok: false,
        error: message,
        compilerOutput: message,
        exitCode: null,
        durationMs: Date.now() - startedAt,
        outputWasm: target.outputWasm,
        stdout: '',
        stderr: '',
      });
      return;
    }

    let stdout = '';
    let stderr = '';
    let timedOut = false;
    let settled = false;
    const timer = setTimeout(() => {
      timedOut = true;
      try {
        child.kill('SIGKILL');
      } catch {
        // already exited
      }
    }, timeoutMs);
    if (typeof timer.unref === 'function') timer.unref();

    child.stdout.on('data', (chunk) => {
      stdout += chunk.toString();
    });
    child.stderr.on('data', (chunk) => {
      stderr += chunk.toString();
    });

    const finish = (payload) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolveBuild(payload);
    };

    child.on('error', (error) => {
      const message = `Failed to run builder: ${error.message}`;
      finish({
        ok: false,
        error: message,
        compilerOutput: `${stdout}${stderr}`.trim() || message,
        exitCode: null,
        durationMs: Date.now() - startedAt,
        outputWasm: target.outputWasm,
        stdout,
        stderr,
      });
    });

    child.on('close', (code, signal) => {
      const compilerOutput = `${stdout}${stderr}`.trim();
      const durationMs = Date.now() - startedAt;
      if (timedOut) {
        const message = `Build timed out after ${timeoutMs} ms`;
        finish({
          ok: false,
          error: message,
          compilerOutput: compilerOutput || message,
          exitCode: code,
          signal,
          durationMs,
          outputWasm: target.outputWasm,
          stdout,
          stderr,
        });
        return;
      }
      if (code !== 0) {
        const message = compilerOutput || `Builder exited with code ${code ?? 'unknown'}`;
        finish({
          ok: false,
          error: message,
          compilerOutput: message,
          exitCode: code,
          signal,
          durationMs,
          outputWasm: target.outputWasm,
          stdout,
          stderr,
        });
        return;
      }
      if (!existsSync(target.outputWasm)) {
        const message = `Builder succeeded but did not produce ${target.outputWasm}`;
        finish({
          ok: false,
          error: message,
          compilerOutput: compilerOutput || message,
          exitCode: code,
          signal,
          durationMs,
          outputWasm: target.outputWasm,
          stdout,
          stderr,
        });
        return;
      }

      let buffer;
      try {
        buffer = readFileSync(target.outputWasm);
        // Validate header + compute metadata now so publish failures surface as build failures.
        chunkWasmPayload(buffer, { worldId: target.worldId, buildSeq: 1 });
      } catch (error) {
        finish({
          ok: false,
          error: error.message,
          compilerOutput: compilerOutput || error.message,
          exitCode: code,
          signal,
          durationMs,
          outputWasm: target.outputWasm,
          stdout,
          stderr,
        });
        return;
      }

      finish({
        ok: true,
        exitCode: code,
        signal,
        durationMs,
        outputWasm: target.outputWasm,
        compilerOutput,
        stdout,
        stderr,
        buffer,
      });
    });
  });
}

export function shouldWatchBloodFile(filename) {
  if (!filename) return false;
  const text = String(filename).replace(/\\/g, '/');
  if (!text.toLowerCase().endsWith('.blood')) return false;
  const segments = text.split('/').filter(Boolean);
  if (segments.some((segment) => segment === '.blood' || segment === 'node_modules' || segment === 'build' || segment === 'dist')) {
    return false;
  }
  if (segments[0] === 'engine') return false;
  return true;
}

export function helpText(opts = {}, env = process.env) {
  const b = (text) => bold(text, env);
  const d = (text) => dim(text, env);
  return [
    b('Blood Aura · Blood XR Developer Watch & Live WASM Hot-Reload'),
    '',
    'Watches a Blood XR world\'s .blood sources, rebuilds it with its existing',
    'tools/build-*.mjs builder, and serves the compiled WASM over a LAN-only',
    'HTTP + SSE endpoint for XREAL Aura glasses and browser dev tools.',
    '',
    b('Usage'),
    '  node scripts/dev-bloodxr.mjs [options]',
    '',
    b('Options'),
    `  --world <name>     World to watch (default: ${DEFAULT_WORLD}; ${WORLD_NAMES.join(', ')})`,
    `  --port <port>      HTTP/SSE port (default: ${DEFAULT_PORT}; 0 picks an ephemeral port)`,
    `  --host <address>   LAN-only bind address (default: ${DEFAULT_HOST})`,
    `  --dry-run          Print the watch/build/server plan without running anything`,
    '  --once             Build the selected world once, validate it, and exit',
    '  --json             Print a machine-readable plan or build summary',
    '  --help, -h         Show this help and exit',
    '',
    b('LAN-only security'),
    `  Allowed bind/target hosts: ${lanPolicyDescription()}`,
    '  Wildcard (0.0.0.0 / ::), public IPs and arbitrary hostnames are refused.',
    '',
    b('HTTP endpoints'),
    '  GET /health         Liveness + world/build-seq status JSON',
    '  GET /status         Full hot-reload state (sha256, byteSize, chunkCount, error)',
    '  GET /latest.wasm    Latest compiled WASM binary (application/wasm)',
    '  GET /events         SSE stream: BUILD_STARTED, BINARY_READY, BINARY_CHUNK, BUILD_ERROR',
    '',
    b('Examples'),
    `  node scripts/dev-bloodxr.mjs --dry-run --world pulse --json`,
    `  node scripts/dev-bloodxr.mjs --world pulse --host 127.0.0.1 --port ${DEFAULT_PORT}`,
    `  node scripts/dev-bloodxr.mjs --world blood-aura --host 192.168.1.20 --port 7788`,
    `  node scripts/dev-bloodxr.mjs --world solar --once --json`,
    '',
    d('The /events stream uses BloodXrHotReloadClient wire frames with base64 BINARY_CHUNK payloads.'),
    '',
  ].join('\n');
}

function dryRunText(plan, env = process.env) {
  const lines = [
    bold('Blood Aura · Blood XR Developer Hot-Reload (dry run)', env),
    '',
    `World    : ${plan.world.worldId}${plan.world.canonicalId !== plan.world.worldId ? ` (${plan.world.canonicalId})` : ''}`,
    `Source   : ${plan.world.sourceDir}${plan.world.sourceExists ? '' : ' (not created yet)'}`,
    `Builder  : ${plan.world.builder}${plan.world.builderExists ? '' : ' (not found yet)'}`,
    `Output   : ${plan.world.outputWasm}${plan.world.outputExists ? '' : ' (not built yet)'}`,
    `Watch    : .blood files under ${plan.watch.dirs.join(', ')} (debounce ${plan.watch.debounceMs}ms)`,
    `Server   : ${plan.server.url} (LAN-only: ${lanPolicyDescription()})`,
    `Endpoints: /health · /status · /latest.wasm · /events (SSE)`,
    '',
    bold('Planned steps', env),
  ];
  plan.steps.forEach((step, index) => {
    lines.push(`  ${index + 1}. # ${step.label}`);
    lines.push(`     ${step.command}`);
  });
  lines.push('');
  lines.push('Dry run only: no build was run, no files were watched, and no port was bound.');
  lines.push('');
  return `${lines.join('\n')}\n`;
}

function buildSummaryText(result, target, env = process.env) {
  const lines = [
    bold(`Blood Aura · Blood XR build ${result.ok ? 'succeeded' : 'failed'}`, env),
    '',
    `World    : ${target.worldId}`,
    `Builder  : ${target.builderRelative}`,
    `Output   : ${target.outputWasm}`,
  ];
  if (result.ok) {
    lines.push(`Size     : ${formatBytes(result.byteSize)} (${result.byteSize} bytes)`);
    lines.push(`Chunks   : ${result.chunkCount} × ${result.chunkBytes} bytes max`);
    lines.push(`SHA-256  : ${result.sha256Hex}`);
  }
  if (result.durationMs !== undefined) lines.push(`Duration : ${result.durationMs} ms`);
  if (result.compilerOutput) {
    lines.push('');
    lines.push(bold('Compiler output', env));
    for (const line of result.compilerOutput.split(/\r?\n/)) lines.push(`  ${line}`);
  }
  lines.push('');
  return `${lines.join('\n')}\n`;
}

async function executeOnce(opts) {
  const target = resolveWorldTarget(opts.world, root);
  const build = await runWorldBuild(target, { env: process.env, rootDir: root });
  let summary;
  if (build.ok) {
    const frames = chunkWasmPayload(build.buffer, {
      worldId: target.worldId,
      buildSeq: 1,
      chunkBytes: DEFAULT_CHUNK_BYTES,
    });
    const ready = frames[0];
    summary = {
      ok: true,
      once: true,
      service: SERVICE,
      world: {
        worldId: target.worldId,
        sourceDir: target.sourceDir,
        builder: target.builder,
        outputWasm: target.outputWasm,
      },
      buildSeq: 1,
      sha256Hex: ready.sha256Hex,
      byteSize: ready.byteSize,
      chunkCount: ready.chunkCount,
      chunkBytes: DEFAULT_CHUNK_BYTES,
      durationMs: build.durationMs,
      compilerOutput: build.compilerOutput,
    };
  } else {
    summary = {
      ok: false,
      once: true,
      service: SERVICE,
      world: {
        worldId: target.worldId,
        sourceDir: target.sourceDir,
        builder: target.builder,
        outputWasm: target.outputWasm,
      },
      error: build.error,
      compilerOutput: build.compilerOutput,
      exitCode: build.exitCode,
      durationMs: build.durationMs,
    };
  }
  if (opts.json) {
    process.stdout.write(`${JSON.stringify(summary, null, 2)}\n`);
  } else if (build.ok) {
    process.stdout.write(buildSummaryText(summary, target));
  } else {
    process.stderr.write(buildSummaryText(summary, target));
  }
  return summary.ok ? 0 : 1;
}

function setupDirectoryWatcher(dir, onChange, log) {
  if (!existsSync(dir)) {
    log(`! Watch directory does not exist yet: ${dir}`);
    return { close() {} };
  }
  let watcher;
  try {
    watcher = watch(dir, { recursive: true }, (eventType, filename) => {
      if (!filename || !shouldWatchBloodFile(filename)) return;
      onChange(eventType, String(filename));
    });
  } catch {
    watcher = watch(dir, (eventType, filename) => {
      if (!filename || !shouldWatchBloodFile(filename)) return;
      onChange(eventType, String(filename));
    });
  }
  watcher.on('error', (error) => {
    log(`! Watcher error: ${error.message}`);
  });
  return watcher;
}

async function runWatchMode(opts) {
  const target = resolveWorldTarget(opts.world, root);
  let server;
  try {
    server = createHotReloadHttpServer({
      port: opts.port,
      host: opts.host,
      worldId: target.worldId,
    });
  } catch (error) {
    throw error;
  }

  try {
    await server.start();
  } catch (error) {
    throw new CliError(
      `Could not bind hot-reload server on ${opts.host}:${opts.port}: ${error.message}`,
      1,
    );
  }

  const actualPort = server.address().port;
  const baseUrl = `http://${opts.host}:${actualPort}`;
  const jsonEvents = Boolean(opts.json);

  const printInfo = (event, message) => {
    if (opts.json) {
      process.stdout.write(`${JSON.stringify({ event, worldId: target.worldId, ...message })}\n`);
    } else {
      process.stdout.write(`${message.line ?? message}\n`);
    }
  };

  if (!opts.json) {
    process.stdout.write(`${bold('Blood Aura · Blood XR Live WASM Hot-Reload')}\n\n`);
    process.stdout.write(`World    : ${target.worldId} (${target.sourceRelative})\n`);
    process.stdout.write(`Builder  : ${target.builderRelative}\n`);
    process.stdout.write(`Server   : ${baseUrl} (LAN-only: ${lanPolicyDescription()})\n`);
    process.stdout.write(`Endpoints: /health · /status · /latest.wasm · /events (SSE)\n`);
    process.stdout.write(`Watching : .blood saves under ${target.sourceDir} (debounce ${opts.debounceMs}ms)\n\n`);
  } else {
    printInfo('server_started', {
      url: baseUrl,
      host: opts.host,
      port: actualPort,
      healthUrl: `${baseUrl}/health`,
      statusUrl: `${baseUrl}/status`,
      latestWasmUrl: `${baseUrl}/latest.wasm`,
      eventsUrl: `${baseUrl}/events`,
    });
  }

  let building = false;
  let queuedTrigger = null;

  async function rebuild(trigger) {
    if (building) {
      queuedTrigger = trigger;
      return;
    }
    building = true;
    try {
      const started = server.beginBuild({ trigger });
      if (!jsonEvents) {
        process.stdout.write(`${dim(`→ [${started.buildSeq}] Building ${target.worldId} (${trigger}) ...`)}\n`);
      } else {
        printInfo('build_started', { buildSeq: started.buildSeq, trigger });
      }
      const result = await runWorldBuild(target, { env: process.env, rootDir: root });
      if (result.ok) {
        let published;
        try {
          published = server.publishBinary(result.buffer);
        } catch (error) {
          server.publishError(error);
          if (jsonEvents) {
            printInfo('build_error', { compilerOutput: error.message });
          } else {
            process.stderr.write(`✗ Build publish failed (${started.buildSeq}): ${error.message}\n`);
          }
          return;
        }
        if (jsonEvents) {
          printInfo('binary_ready', {
            buildSeq: published.buildSeq,
            sha256Hex: published.sha256Hex,
            byteSize: published.byteSize,
            chunkCount: published.chunkCount,
            durationMs: result.durationMs,
            latestWasmUrl: `${baseUrl}/latest.wasm`,
          });
        } else {
          process.stdout.write(
            `✓ [${published.buildSeq}] Published ${formatBytes(published.byteSize)} · ${published.chunkCount} chunk(s) · sha256 ${published.sha256Hex.slice(0, 12)}… · ${result.durationMs} ms\n`,
          );
          process.stdout.write(`  ${baseUrl}/latest.wasm · ${baseUrl}/events\n`);
        }
      } else {
        server.publishError(result.compilerOutput || result.error || 'Build failed');
        if (jsonEvents) {
          printInfo('build_error', {
            buildSeq: started.buildSeq,
            compilerOutput: result.compilerOutput || result.error,
          });
        } else {
          process.stderr.write(`✗ [${started.buildSeq}] Build failed\n`);
          const output = result.compilerOutput || result.error || '';
          for (const line of String(output).split(/\r?\n/)) {
            if (line) process.stderr.write(`  ${line}\n`);
          }
          process.stderr.write('  Keeping the previous good WASM available at /latest.wasm.\n');
        }
      }
    } finally {
      building = false;
      if (queuedTrigger) {
        const nextTrigger = queuedTrigger;
        queuedTrigger = null;
        void rebuild(nextTrigger);
      }
    }
  }

  await rebuild('initial');

  const watchers = [];
  const debounced = createDebounceScheduler(opts.debounceMs, () => {
    void rebuild('watch');
  });
  for (const dir of target.watchDirs) {
    const watcher = setupDirectoryWatcher(
      dir,
      (eventType, filename) => {
        if (!jsonEvents) process.stdout.write(`  changed: ${filename} (${eventType})\n`);
        debounced.schedule(filename);
      },
      (line) => {
        if (jsonEvents) printInfo('watch_warning', { message: line });
        else process.stdout.write(`${line}\n`);
      },
    );
    watchers.push(watcher);
  }

  return new Promise((resolveExit) => {
    let closing = false;
    const shutdown = async (signal) => {
      if (closing) return;
      closing = true;
      debounced.cancel();
      for (const watcher of watchers) {
        try {
          watcher.close();
        } catch {
          // ignore
        }
      }
      if (!jsonEvents) {
        process.stdout.write(`\nStopping Blood XR dev server (${signal}) ...\n`);
      }
      try {
        await server.stop();
      } catch {
        // ignore close race
      }
      resolveExit(0);
    };
    process.once('SIGINT', () => void shutdown('SIGINT'));
    process.once('SIGTERM', () => void shutdown('SIGTERM'));
  });
}

async function main(argv = process.argv.slice(2)) {
  const opts = parseArgs(argv);
  if (opts.help) {
    process.stdout.write(helpText(opts, process.env));
    return 0;
  }

  if (opts.dryRun) {
    const plan = createDryRunPlan(opts, root);
    if (opts.json) process.stdout.write(`${JSON.stringify(plan, null, 2)}\n`);
    else process.stdout.write(dryRunText(plan, process.env));
    return 0;
  }

  if (opts.once) {
    return executeOnce(opts);
  }

  return runWatchMode(opts);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main()
    .then((code) => {
      process.exitCode = code ?? 0;
    })
    .catch((error) => {
      console.error(`✗ ${error.message}`);
      process.exitCode = error.exitCode ?? 1;
    });
}
