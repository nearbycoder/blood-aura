// Blood Aura — Blood XR Developer Watch & Live WASM Hot-Reload CLI test suite.
// Exercises pure helpers, protocol chunking, LAN guard, debounce scheduling,
// the real HTTP + SSE server on an ephemeral port, and CLI dry-run/help modes.

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { get as httpGet, request as httpRequest } from 'node:http';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  root,
  WORLD_NAMES,
  DEFAULT_PORT,
  DEFAULT_HOST,
  DEFAULT_CHUNK_BYTES,
  SERVICE,
  PROTOCOL_VERSION,
  CliError,
  resolveWorldTarget,
  isLanAddress,
  lanPolicyDescription,
  chunkWasmPayload,
  createDebounceScheduler,
  createHotReloadHttpServer,
  parseArgs,
  createDryRunPlan,
  shouldWatchBloodFile,
  runWorldBuild,
  helpText,
} from '../scripts/dev-bloodxr.mjs';

const scriptPath = join(root, 'scripts', 'dev-bloodxr.mjs');
const delay = (ms) => new Promise((resolveDelay) => setTimeout(resolveDelay, ms));

function wasmBuffer(payloadSize = 64, seed = 1) {
  const header = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
  const body = Buffer.alloc(payloadSize);
  for (let i = 0; i < payloadSize; i += 1) body[i] = (i + seed) & 0xff;
  return Buffer.concat([header, body]);
}

function tempDir(t, prefix = 'blood-aura-dev-') {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function runCli(args, { env = {}, cwd = root } = {}) {
  return spawnSync(process.execPath, [scriptPath, ...args], {
    cwd,
    env: { ...process.env, NO_COLOR: '1', ...env },
    encoding: 'utf8',
    timeout: 30000,
  });
}

function request(url, { method = 'GET', headers = {} } = {}) {
  return new Promise((resolveRequest, rejectRequest) => {
    const req = httpRequest(url, { method, headers, agent: false }, (res) => {
      const chunks = [];
      res.on('data', (chunk) => chunks.push(chunk));
      res.on('end', () => {
        resolveRequest({
          status: res.statusCode,
          headers: res.headers,
          body: Buffer.concat(chunks),
        });
      });
    });
    req.on('error', rejectRequest);
    req.end();
  });
}

async function fetchJson(url, options = {}) {
  const response = await request(url, {
    ...options,
    headers: { Accept: 'application/json', ...(options.headers ?? {}) },
  });
  return { ...response, json: JSON.parse(response.body.toString('utf8')) };
}

function openSse(url) {
  return new Promise((resolveSse, rejectSse) => {
    const req = httpGet(url, { agent: false, headers: { Accept: 'text/event-stream' } }, (res) => {
      res.setEncoding('utf8');
      const events = [];
      const waiters = [];
      const closed = new Promise((resolveClosed) => {
        res.on('close', resolveClosed);
        req.on('close', resolveClosed);
      });
      let buffer = '';

      const matchEvent = (candidate, wanted) => {
        if (typeof wanted === 'string') return candidate.type === wanted;
        if (typeof wanted === 'function') return wanted(candidate);
        return true;
      };

      const flushWaiters = () => {
        for (let i = waiters.length - 1; i >= 0; i -= 1) {
          const waiter = waiters[i];
          const found = events.find((event) => matchEvent(event, waiter.wanted));
          if (!found) continue;
          waiters.splice(i, 1);
          clearTimeout(waiter.timer);
          waiter.resolve(found);
        }
      };

      res.on('data', (chunk) => {
        buffer += chunk;
        let boundary = buffer.indexOf('\n\n');
        while (boundary >= 0) {
          const block = buffer.slice(0, boundary);
          buffer = buffer.slice(boundary + 2);
          boundary = buffer.indexOf('\n\n');
          let eventName = '';
          const dataLines = [];
          for (const line of block.split('\n')) {
            if (line.startsWith('event:')) eventName = line.slice('event:'.length).trim();
            else if (line.startsWith('data:')) dataLines.push(line.slice('data:'.length).trim());
          }
          if (dataLines.length === 0) continue;
          let parsed;
          try {
            parsed = JSON.parse(dataLines.join('\n'));
          } catch {
            parsed = { raw: dataLines.join('\n') };
          }
          const event = { ...parsed, _event: eventName || parsed.type || '' };
          events.push(event);
          flushWaiters();
        }
      });

      const waitFor = (wanted, timeoutMs = 3000) => {
        const existing = events.find((event) => matchEvent(event, wanted));
        if (existing) return Promise.resolve(existing);
        return new Promise((resolveWait, rejectWait) => {
          const waiter = {
            wanted,
            resolve: resolveWait,
            timer: setTimeout(() => {
              const index = waiters.indexOf(waiter);
              if (index >= 0) waiters.splice(index, 1);
              rejectWait(new Error('Timed out waiting for SSE event'));
            }, timeoutMs),
          };
          waiters.push(waiter);
        });
      };

      const close = () => {
        req.destroy();
        res.destroy();
      };

      resolveSse({
        statusCode: res.statusCode,
        headers: res.headers,
        events,
        waitFor,
        closed,
        close,
      });
    });
    req.on('error', rejectSse);
  });
}

async function startServer(t, options = {}) {
  const server = createHotReloadHttpServer({
    port: 0,
    host: '127.0.0.1',
    worldId: 'pulse',
    ...options,
  });
  await server.start();
  t.after(async () => {
    await server.stop();
  });
  const address = server.address();
  return { server, port: address.port, base: `http://127.0.0.1:${address.port}` };
}

// ── World target resolution ──────────────────────────────────────────────────

test('WORLD_NAMES lists all ten supported Blood XR worlds', () => {
  assert.deepEqual(WORLD_NAMES, [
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
  ]);
  assert.equal(new Set(WORLD_NAMES).size, 10);
});

test('resolveWorldTarget maps stage to the root xr-engine stage build', () => {
  const target = resolveWorldTarget('stage', root);
  assert.equal(target.worldId, 'stage');
  assert.equal(target.canonicalId, 'blood-aura');
  assert.equal(target.sourceDir, join(root, 'xr-engine'));
  assert.equal(target.builder, join(root, 'tools', 'build-xr.mjs'));
  assert.equal(target.builderScript, target.builder);
  assert.equal(target.outputWasm, join(root, 'site', 'xr', 'blood-aura.wasm'));
  assert.equal(target.wasmPath, target.outputWasm);
});

test('resolveWorldTarget treats blood-aura as an alias of stage paths', () => {
  const stage = resolveWorldTarget('stage', root);
  const bloodAura = resolveWorldTarget('blood-aura', root);
  assert.equal(bloodAura.worldId, 'blood-aura');
  assert.equal(bloodAura.canonicalId, 'blood-aura');
  assert.equal(bloodAura.sourceDir, stage.sourceDir);
  assert.equal(bloodAura.builder, stage.builder);
  assert.equal(bloodAura.outputWasm, stage.outputWasm);
});

test('resolveWorldTarget maps pulse to its own workspace and aura-pulse.wasm', () => {
  const target = resolveWorldTarget('pulse', root);
  assert.equal(target.sourceDir, join(root, 'xr-engine', 'pulse'));
  assert.equal(target.builder, join(root, 'tools', 'build-pulse.mjs'));
  assert.equal(target.outputWasm, join(root, 'site', 'xr', 'aura-pulse.wasm'));
  assert.equal(target.builderRelative, 'tools/build-pulse.mjs');
  assert.equal(target.outputRelative, 'site/xr/aura-pulse.wasm');
});

test('resolveWorldTarget maps cinema to its own workspace and aura-cinema.wasm', () => {
  const target = resolveWorldTarget('cinema', root);
  assert.equal(target.sourceDir, join(root, 'xr-engine', 'cinema'));
  assert.equal(target.builder, join(root, 'tools', 'build-cinema.mjs'));
  assert.equal(target.outputWasm, join(root, 'site', 'xr', 'aura-cinema.wasm'));
});

test('resolveWorldTarget resolves all six new Wave 7 worlds', () => {
  for (const world of ['zen', 'solar', 'beats', 'whiteboard', 'tabletop', 'cyberdeck']) {
    const target = resolveWorldTarget(world, root);
    assert.equal(target.worldId, world);
    assert.equal(target.sourceDir, join(root, 'xr-engine', world));
    assert.equal(target.builder, join(root, 'tools', `build-${world}.mjs`));
    assert.equal(target.outputWasm, join(root, 'site', 'xr', `aura-${world}.wasm`));
    assert.deepEqual(target.watchDirs, [join(root, 'xr-engine', world)]);
  }
});

test('resolveWorldTarget rejects unknown worlds with a CliError', () => {
  assert.throws(
    () => resolveWorldTarget('not-a-world', root),
    (error) => {
      assert.ok(error instanceof CliError);
      assert.equal(error.exitCode, 2);
      assert.match(error.message, /Unknown Blood XR world/);
      assert.match(error.message, /cyberdeck/);
      return true;
    },
  );
  assert.throws(() => resolveWorldTarget('', root), CliError);
  assert.throws(() => resolveWorldTarget(null, root), CliError);
});

test('resolveWorldTarget honors a custom rootDir without requiring files to exist', (t) => {
  const dir = tempDir(t);
  const target = resolveWorldTarget('zen', dir);
  assert.equal(target.sourceDir, resolve(dir, 'xr-engine/zen'));
  assert.equal(target.builder, resolve(dir, 'tools/build-zen.mjs'));
  assert.equal(target.outputWasm, resolve(dir, 'site/xr/aura-zen.wasm'));
  assert.equal(target.sourceExists, false);
  assert.equal(target.builderExists, false);
  assert.equal(target.outputExists, false);
});

test('resolveWorldTarget accepts aura-prefixed aliases and mixed case', () => {
  assert.equal(resolveWorldTarget('aura-pulse', root).worldId, 'pulse');
  assert.equal(resolveWorldTarget('PULSE', root).worldId, 'pulse');
  assert.equal(resolveWorldTarget('aura-cyberdeck', root).worldId, 'cyberdeck');
  assert.equal(resolveWorldTarget('aura-pulse.wasm', root).worldId, 'pulse');
});

// ── LAN address guard ────────────────────────────────────────────────────────

test('isLanAddress accepts loopback addresses', () => {
  assert.equal(isLanAddress('127.0.0.1'), true);
  assert.equal(isLanAddress('localhost'), true);
  assert.equal(isLanAddress('LOCALHOST'), true);
});

test('isLanAddress accepts RFC1918 private ranges including boundaries', () => {
  for (const host of [
    '10.0.0.1',
    '10.1.2.3',
    '10.255.255.255',
    '192.168.0.1',
    '192.168.1.42',
    '192.168.255.254',
    '172.16.0.1',
    '172.20.10.5',
    '172.31.255.254',
  ]) {
    assert.equal(isLanAddress(host), true, `${host} should be allowed`);
  }
});

test('isLanAddress rejects wildcard and public internet addresses', () => {
  for (const host of [
    '0.0.0.0',
    '::',
    '::1',
    '8.8.8.8',
    '1.1.1.1',
    '172.15.0.1',
    '172.32.0.1',
    '192.169.0.1',
    '11.0.0.1',
    '127.0.0.2',
    '169.254.1.1',
  ]) {
    assert.equal(isLanAddress(host), false, `${host} should be refused`);
  }
});

test('isLanAddress rejects malformed values and hostname injection attempts', () => {
  for (const host of [
    '',
    null,
    undefined,
    42,
    ' localhost',
    'localhost ',
    'localhost.evil.com',
    '10.evil.com',
    '10.0.0',
    '10.0.0.1.2',
    '10.0.0.256',
    '010.0.0.1',
    '10.0.0.01',
    '10.0.0.1:7788',
    '10.0.0.1/24',
    'http://127.0.0.1',
    '127.1',
  ]) {
    assert.equal(isLanAddress(host), false, `${String(host)} should be refused`);
  }
});

test('lanPolicyDescription documents the allowed LAN ranges', () => {
  const text = lanPolicyDescription();
  for (const bit of ['127.0.0.1', 'localhost', '10.*', '192.168.*', '172.16-31.*']) {
    assert.ok(text.includes(bit), `policy should mention ${bit}`);
  }
});

// ── WASM chunking / BloodXrHotReloadClient wire frames ───────────────────────

test('chunkWasmPayload emits a protocol-exact BINARY_READY frame first', () => {
  const buffer = wasmBuffer(100, 7);
  const frames = chunkWasmPayload(buffer, { worldId: 'pulse', buildSeq: 3, chunkBytes: 64 });
  const ready = frames[0];
  assert.deepEqual(ready, {
    type: 'BINARY_READY',
    worldId: 'pulse',
    buildSeq: 3,
    sha256Hex: createHash('sha256').update(buffer).digest('hex'),
    byteSize: buffer.length,
    chunkCount: 2,
  });
  assert.equal(ready.sha256Hex.length, 64);
  assert.match(ready.sha256Hex, /^[0-9a-f]{64}$/);
});

test('chunkWasmPayload emits sequential base64 BINARY_CHUNK frames that reassemble exactly', () => {
  const buffer = wasmBuffer(300, 11);
  const frames = chunkWasmPayload(buffer, { worldId: 'zen', buildSeq: 9, chunkBytes: 64 });
  const chunks = frames.slice(1);
  assert.equal(chunks.length, frames[0].chunkCount);
  assert.equal(chunks.length, Math.ceil(buffer.length / 64));
  let rebuilt = Buffer.alloc(0);
  chunks.forEach((chunk, index) => {
    assert.deepEqual(Object.keys(chunk).sort(), ['buildSeq', 'chunkIndex', 'payload', 'type']);
    assert.equal(chunk.type, 'BINARY_CHUNK');
    assert.equal(chunk.buildSeq, 9);
    assert.equal(chunk.chunkIndex, index);
    assert.equal(typeof chunk.payload, 'string');
    assert.match(chunk.payload, /^[A-Za-z0-9+/]*={0,2}$/);
    rebuilt = Buffer.concat([rebuilt, Buffer.from(chunk.payload, 'base64')]);
  });
  assert.deepEqual(rebuilt, buffer);
  assert.equal(createHash('sha256').update(rebuilt).digest('hex'), frames[0].sha256Hex);
});

test('chunkWasmPayload defaults to 65536-byte chunks and emits one chunk for small payloads', () => {
  const buffer = wasmBuffer(1024);
  const frames = chunkWasmPayload(buffer, { worldId: 'stage', buildSeq: 1 });
  assert.equal(frames.length, 2);
  assert.equal(frames[0].chunkCount, 1);
  assert.equal(DEFAULT_CHUNK_BYTES, 65536);
  assert.equal(frames[0].byteSize, 1032);
  assert.equal(Buffer.from(frames[1].payload, 'base64').length, 1032);
});

test('chunkWasmPayload splits payloads larger than one 64KB chunk', () => {
  const buffer = wasmBuffer(140000);
  const frames = chunkWasmPayload(buffer, { worldId: 'solar', buildSeq: 2 });
  assert.equal(frames[0].chunkCount, 3);
  assert.equal(frames.length, 4);
  assert.equal(frames[1].chunkIndex, 0);
  assert.equal(frames[1].payload, buffer.subarray(0, 65536).toString('base64'));
  assert.equal(frames[3].payload, buffer.subarray(131072).toString('base64'));
});

test('chunkWasmPayload handles an exact chunk-size multiple with no empty trailing chunk', () => {
  const buffer = wasmBuffer(56); // 8 header + 56 body = 64 bytes
  const frames = chunkWasmPayload(buffer, { worldId: 'beats', buildSeq: 4, chunkBytes: 32 });
  assert.equal(frames[0].byteSize, 64);
  assert.equal(frames[0].chunkCount, 2);
  assert.equal(frames.length, 3);
  assert.equal(Buffer.concat(frames.slice(1).map((f) => Buffer.from(f.payload, 'base64'))).length, 64);
});

test('chunkWasmPayload rejects binaries without the \\0asm magic header', () => {
  for (const bad of [
    Buffer.from('not a wasm file at all'),
    Buffer.concat([Buffer.from([0x00, 0x61, 0x73, 0x00]), Buffer.alloc(32)]),
    Buffer.alloc(64, 0x41),
  ]) {
    assert.throws(
      () => chunkWasmPayload(bad, { worldId: 'pulse', buildSeq: 1 }),
      /\\0asm|WebAssembly/,
    );
  }
});

test('chunkWasmPayload rejects truncated WASM headers', () => {
  assert.throws(
    () => chunkWasmPayload(Buffer.from([0x00, 0x61, 0x73]), { worldId: 'pulse', buildSeq: 1 }),
    /truncated|WebAssembly/,
  );
  assert.throws(
    () => chunkWasmPayload(Buffer.from([0x00, 0x61, 0x73, 0x6d]), { worldId: 'pulse', buildSeq: 1 }),
    /truncated|WebAssembly/,
  );
});

test('chunkWasmPayload validates worldId, buildSeq, chunkBytes and buffer types', () => {
  const valid = wasmBuffer(16);
  assert.throws(() => chunkWasmPayload(valid, { worldId: '', buildSeq: 1 }), TypeError);
  assert.throws(() => chunkWasmPayload(valid, { buildSeq: 1 }), TypeError);
  assert.throws(() => chunkWasmPayload(valid, { worldId: 'pulse', buildSeq: -1 }), TypeError);
  assert.throws(() => chunkWasmPayload(valid, { worldId: 'pulse', buildSeq: 1.5 }), TypeError);
  assert.throws(() => chunkWasmPayload(valid, { worldId: 'pulse', buildSeq: 1, chunkBytes: 0 }), TypeError);
  assert.throws(() => chunkWasmPayload(valid, { worldId: 'pulse', buildSeq: 1, chunkBytes: -4 }), TypeError);
  assert.throws(() => chunkWasmPayload('not a buffer', { worldId: 'pulse', buildSeq: 1 }), TypeError);
  assert.throws(() => chunkWasmPayload(null, { worldId: 'pulse', buildSeq: 1 }), TypeError);
});

test('chunkWasmPayload accepts Uint8Array and ArrayBuffer views identically', () => {
  const buffer = wasmBuffer(80, 5);
  const fromUint8 = chunkWasmPayload(new Uint8Array(buffer), { worldId: 'pulse', buildSeq: 1, chunkBytes: 32 });
  const fromArrayBuffer = chunkWasmPayload(
    buffer.buffer.slice(buffer.byteOffset, buffer.byteOffset + buffer.byteLength),
    {
      worldId: 'pulse',
      buildSeq: 1,
      chunkBytes: 32,
    },
  );
  assert.deepEqual(fromUint8, fromArrayBuffer);
});

test('chunkWasmPayload exposes non-enumerable metadata helpers on the frames array', () => {
  const buffer = wasmBuffer(128, 2);
  const frames = chunkWasmPayload(buffer, { worldId: 'cinema', buildSeq: 6, chunkBytes: 50 });
  assert.ok(Array.isArray(frames));
  assert.equal(frames.frames, frames);
  assert.equal(frames.worldId, 'cinema');
  assert.equal(frames.buildSeq, 6);
  assert.equal(frames.sha256Hex, frames[0].sha256Hex);
  assert.equal(frames.byteSize, buffer.length);
  assert.equal(frames.chunkCount, frames[0].chunkCount);
  assert.equal(JSON.parse(JSON.stringify(frames)).length, frames.length);
});

test('chunkWasmPayload validates and hashes the real compiled aura-pulse.wasm binary', () => {
  const pulse = readFileSync(join(root, 'site', 'xr', 'aura-pulse.wasm'));
  const frames = chunkWasmPayload(pulse, { worldId: 'pulse', buildSeq: 12 });
  assert.equal(frames[0].type, 'BINARY_READY');
  assert.equal(frames[0].byteSize, pulse.length);
  assert.equal(frames[0].sha256Hex, createHash('sha256').update(pulse).digest('hex'));
  assert.equal(frames[0].chunkCount, Math.ceil(pulse.length / 65536));
  assert.equal(frames.length, frames[0].chunkCount + 1);
  const rebuilt = Buffer.concat(
    frames.slice(1).map((frame) => Buffer.from(frame.payload, 'base64')),
  );
  assert.deepEqual(rebuilt, pulse);
});

// ── Debounce scheduler ───────────────────────────────────────────────────────

test('createDebounceScheduler coalesces rapid calls into one latest-args invocation', async () => {
  const calls = [];
  const scheduler = createDebounceScheduler(25, (...args) => calls.push(args));
  scheduler('a.blood');
  scheduler.schedule('b.blood');
  scheduler.trigger('c.blood');
  assert.equal(scheduler.pending, true);
  assert.equal(scheduler.isPending(), true);
  await delay(70);
  assert.equal(calls.length, 1);
  assert.deepEqual(calls[0], ['c.blood']);
  assert.equal(scheduler.pending, false);
});

test('createDebounceScheduler fires again for a new save after the quiet window', async () => {
  const calls = [];
  const scheduler = createDebounceScheduler(20, (file) => calls.push(file));
  scheduler('first.blood');
  await delay(55);
  scheduler('second.blood');
  await delay(55);
  assert.deepEqual(calls, ['first.blood', 'second.blood']);
  assert.equal(scheduler.stats.runs, 2);
});

test('createDebounceScheduler cancel prevents the pending callback', async () => {
  let calls = 0;
  const scheduler = createDebounceScheduler(30, () => {
    calls += 1;
  });
  scheduler('pulse.blood');
  assert.equal(scheduler.pending, true);
  assert.equal(scheduler.cancel(), true);
  assert.equal(scheduler.cancel(), false);
  assert.equal(scheduler.pending, false);
  await delay(60);
  assert.equal(calls, 0);
  assert.equal(scheduler.stats.cancellations, 1);
});

test('createDebounceScheduler flush runs immediately and clears the timer', () => {
  const calls = [];
  const scheduler = createDebounceScheduler(500, (file) => {
    calls.push(file);
    return 'flushed';
  });
  assert.equal(scheduler.flush(), undefined);
  scheduler('zen.blood');
  scheduler('solar.blood');
  const result = scheduler.flush();
  assert.equal(result, 'flushed');
  assert.deepEqual(calls, ['solar.blood']);
  assert.equal(scheduler.pending, false);
  assert.equal(scheduler.flush(), undefined);
});

test('createDebounceScheduler validates delayMs and callback', () => {
  assert.throws(() => createDebounceScheduler(10, null), TypeError);
  assert.throws(() => createDebounceScheduler(-1, () => {}), TypeError);
  assert.throws(() => createDebounceScheduler(Number.NaN, () => {}), TypeError);
  assert.throws(() => createDebounceScheduler('10', () => {}), TypeError);
});

// ── CLI parsing and dry-run plan ─────────────────────────────────────────────

test('parseArgs applies documented defaults', () => {
  const opts = parseArgs([]);
  assert.equal(opts.world, 'stage');
  assert.equal(opts.port, DEFAULT_PORT);
  assert.equal(opts.host, DEFAULT_HOST);
  assert.equal(opts.dryRun, false);
  assert.equal(opts.once, false);
  assert.equal(opts.json, false);
  assert.equal(opts.help, false);
});

test('parseArgs parses every supported CLI flag in space and equals forms', () => {
  const opts = parseArgs([
    '--world',
    'pulse',
    '--port=0',
    '--host',
    '192.168.1.42',
    '--dry-run',
    '--once',
    '--json',
  ]);
  assert.equal(opts.world, 'pulse');
  assert.equal(opts.port, 0);
  assert.equal(opts.host, '192.168.1.42');
  assert.equal(opts.dryRun, true);
  assert.equal(opts.once, true);
  assert.equal(opts.json, true);
  const help = parseArgs(['--help']);
  assert.equal(help.help, true);
});

test('parseArgs rejects unknown options, missing values and invalid ports', () => {
  for (const argv of [
    ['--nope'],
    ['--world'],
    ['--port'],
    ['--port', '-1'],
    ['--port', '70000'],
    ['--port', 'abc'],
    ['--port', '12.5'],
    ['--host'],
  ]) {
    assert.throws(() => parseArgs(argv), CliError, `expected failure for ${argv.join(' ')}`);
  }
});

test('parseArgs rejects non-LAN hosts before binding anything', () => {
  for (const host of ['0.0.0.0', '::', '8.8.8.8', 'example.com', '172.15.0.1']) {
    assert.throws(
      () => parseArgs(['--host', host]),
      (error) => {
        assert.ok(error instanceof CliError);
        assert.match(error.message, /Refusing to use non-LAN address|LAN-only/);
        return true;
      },
    );
  }
  // --help is still allowed regardless of default host policy.
  assert.equal(parseArgs(['--help']).help, true);
});

test('createDryRunPlan returns world, server, watch and builder command metadata', () => {
  const opts = parseArgs(['--world', 'pulse', '--dry-run', '--json', '--port', '7799', '--host', 'localhost']);
  const plan = createDryRunPlan(opts, root);
  assert.equal(plan.dryRun, true);
  assert.equal(plan.ok, true);
  assert.equal(plan.service, SERVICE);
  assert.equal(plan.protocolVersion, PROTOCOL_VERSION);
  assert.equal(plan.world.worldId, 'pulse');
  assert.equal(plan.world.builder, join(root, 'tools', 'build-pulse.mjs'));
  assert.equal(plan.world.outputWasm, join(root, 'site', 'xr', 'aura-pulse.wasm'));
  assert.equal(plan.server.port, 7799);
  assert.equal(plan.server.host, 'localhost');
  assert.equal(plan.server.url, 'http://localhost:7799');
  assert.equal(plan.server.eventsUrl, 'http://localhost:7799/events');
  assert.equal(plan.watch.debounceMs, 150);
  assert.deepEqual(plan.watch.dirs, [join(root, 'xr-engine', 'pulse')]);
  assert.equal(plan.command, 'node tools/build-pulse.mjs');
  assert.ok(plan.steps.length >= 3);
});

test('shouldWatchBloodFile accepts .blood sources and ignores caches/engine copies', () => {
  assert.equal(shouldWatchBloodFile('pulse.blood'), true);
  assert.equal(shouldWatchBloodFile('src/world.blood'), true);
  assert.equal(shouldWatchBloodFile('xr-engine/pulse/pulse.blood'), true);
  assert.equal(shouldWatchBloodFile('pulse.wasm'), false);
  assert.equal(shouldWatchBloodFile('.blood/pkgs/foo.blood'), false);
  assert.equal(shouldWatchBloodFile('engine/world/frame.blood'), false);
  assert.equal(shouldWatchBloodFile('node_modules/pkg/a.blood'), false);
  assert.equal(shouldWatchBloodFile('build/a.blood'), false);
  assert.equal(shouldWatchBloodFile('dist/a.blood'), false);
  assert.equal(shouldWatchBloodFile(null), false);
  assert.equal(shouldWatchBloodFile(''), false);
});

test('helpText documents every CLI flag, endpoint and LAN restriction', () => {
  const text = helpText({}, { NO_COLOR: '1' });
  for (const needle of [
    '--world',
    '--port',
    '--host',
    '--dry-run',
    '--once',
    '--json',
    '--help',
    '/health',
    '/status',
    '/latest.wasm',
    '/events',
    'BUILD_STARTED',
    'BINARY_READY',
    'BUILD_ERROR',
    '127.0.0.1',
    '192.168.*',
    'pulse',
  ]) {
    assert.ok(text.includes(needle), `help should mention ${needle}`);
  }
  assert.ok(!text.includes('\x1b['), 'NO_COLOR help should not include ANSI escapes');
});

// ── CLI execution ────────────────────────────────────────────────────────────

test('CLI --help exits 0 and prints usage with all options', () => {
  const result = runCli(['--help']);
  assert.equal(result.status, 0);
  assert.match(result.stdout, /Usage/);
  assert.match(result.stdout, /--world <name>/);
  assert.match(result.stdout, /--dry-run/);
  assert.match(result.stdout, /--once/);
  assert.match(result.stdout, /\/events/);
  assert.equal(result.stderr, '');
});

test('CLI --dry-run --world pulse --json emits clean machine-readable JSON', () => {
  const result = runCli(['--dry-run', '--world', 'pulse', '--json']);
  assert.equal(result.status, 0, result.stderr);
  assert.ok(!result.stdout.includes('\x1b['), '--json must not include ANSI escapes');
  const plan = JSON.parse(result.stdout);
  assert.equal(plan.dryRun, true);
  assert.equal(plan.ok, true);
  assert.equal(plan.world.worldId, 'pulse');
  assert.equal(plan.world.builder, join(root, 'tools', 'build-pulse.mjs'));
  assert.equal(plan.world.outputWasm, join(root, 'site', 'xr', 'aura-pulse.wasm'));
  assert.equal(plan.server.host, '127.0.0.1');
  assert.equal(plan.server.port, 7788);
  assert.equal(plan.server.lanOnly, true);
  assert.ok(!('buffer' in plan), 'dry run must not read or emit WASM bytes');
});

test('CLI --dry-run text mode prints the plan without binding a port', () => {
  const result = runCli(['--dry-run', '--world', 'blood-aura', '--host', '192.168.1.50', '--port', '7800']);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /Blood XR Developer Hot-Reload \(dry run\)/);
  assert.match(result.stdout, /blood-aura/);
  assert.match(result.stdout, /tools\/build-xr\.mjs/);
  assert.match(result.stdout, /http:\/\/192\.168\.1\.50:7800/);
  assert.match(result.stdout, /Dry run only/);
  assert.ok(!result.stdout.includes('\x1b['), 'NO_COLOR text output should not include ANSI escapes');
});

test('CLI refuses to expose hot reload on a public or wildcard host', () => {
  for (const host of ['0.0.0.0', '8.8.8.8', '::']) {
    const result = runCli(['--dry-run', '--world', 'pulse', '--host', host, '--json']);
    assert.notEqual(result.status, 0, `${host} should be refused`);
    assert.match(result.stderr, /non-LAN|LAN-only/);
  }
});

test('CLI rejects unknown worlds and unknown flags with exit code 2', () => {
  const unknownWorld = runCli(['--dry-run', '--world', 'mars', '--json']);
  assert.equal(unknownWorld.status, 2);
  assert.match(unknownWorld.stderr, /Unknown Blood XR world/);

  const unknownFlag = runCli(['--dry-run', '--bogus']);
  assert.equal(unknownFlag.status, 2);
  assert.match(unknownFlag.stderr, /Unknown option/);
});

// ── Real HTTP + SSE hot-reload server ────────────────────────────────────────

test('createHotReloadHttpServer refuses non-LAN hosts at construction time', () => {
  for (const host of ['0.0.0.0', '8.8.8.8', 'example.com', '::']) {
    assert.throws(
      () => createHotReloadHttpServer({ port: 0, host, worldId: 'pulse' }),
      /non-LAN|LAN-only/,
    );
  }
});

test('createHotReloadHttpServer validates port and worldId', () => {
  assert.throws(() => createHotReloadHttpServer({ port: -1, host: '127.0.0.1', worldId: 'pulse' }), CliError);
  assert.throws(() => createHotReloadHttpServer({ port: 70000, host: '127.0.0.1', worldId: 'pulse' }), CliError);
  assert.throws(() => createHotReloadHttpServer({ port: 0, host: '127.0.0.1', worldId: '' }), CliError);
});

test('server listens on ephemeral port 0 and exposes /health JSON', async (t) => {
  const { server, base, port } = await startServer(t, { worldId: 'pulse' });
  assert.ok(port > 0);
  assert.equal(server.getUrl(), base);
  const response = await fetchJson(`${base}/health`);
  assert.equal(response.status, 200);
  assert.match(response.headers['content-type'], /application\/json/);
  assert.equal(response.json.ok, true);
  assert.equal(response.json.healthy, true);
  assert.equal(response.json.status, 'ok');
  assert.equal(response.json.service, SERVICE);
  assert.equal(response.json.worldId, 'pulse');
  assert.equal(response.json.hasBinary, false);
  assert.equal(response.json.buildSeq, 0);
  assert.equal(response.json.sseClients, 0);
  assert.equal(typeof response.json.uptimeMs, 'number');
});

test('server /status starts idle with no binary and exposes endpoint URLs', async (t) => {
  const { base } = await startServer(t, { worldId: 'solar' });
  const { status, json } = await fetchJson(`${base}/status`);
  assert.equal(status, 200);
  assert.equal(json.service, SERVICE);
  assert.equal(json.worldId, 'solar');
  assert.equal(json.status, 'idle');
  assert.equal(json.buildSeq, 0);
  assert.equal(json.sha256Hex, null);
  assert.equal(json.byteSize, 0);
  assert.equal(json.chunkCount, 0);
  assert.equal(json.hasBinary, false);
  assert.equal(json.error, null);
  assert.equal(json.latestWasmUrl, '/latest.wasm');
  assert.equal(json.eventsUrl, '/events');
  assert.deepEqual(json.endpoints, {
    health: '/health',
    status: '/status',
    latestWasm: '/latest.wasm',
    events: '/events',
  });
});

test('server /latest.wasm returns 404 before any build is published', async (t) => {
  const { base } = await startServer(t);
  const response = await fetchJson(`${base}/latest.wasm`);
  assert.equal(response.status, 404);
  assert.equal(response.json.ok, false);
  assert.equal(response.json.error, 'no_binary');
  assert.equal(response.json.worldId, 'pulse');
});

test('server returns JSON 404 for unknown paths and 405 for unsupported methods', async (t) => {
  const { base } = await startServer(t);
  const missing = await fetchJson(`${base}/nope`);
  assert.equal(missing.status, 404);
  assert.equal(missing.json.error, 'not_found');

  const post = await fetchJson(`${base}/health`, { method: 'POST' });
  assert.equal(post.status, 405);
  assert.equal(post.json.error, 'method_not_allowed');

  const options = await request(`${base}/health`, { method: 'OPTIONS' });
  assert.equal(options.status, 204);
  assert.equal(options.headers['access-control-allow-origin'], '*');
});

test('server publishBinary updates /status and serves raw application/wasm from /latest.wasm', async (t) => {
  const { server, base } = await startServer(t, { worldId: 'pulse' });
  const buffer = wasmBuffer(512, 3);
  const published = server.publishBinary(buffer);
  assert.equal(published.ok, true);
  assert.equal(published.worldId, 'pulse');
  assert.equal(published.buildSeq, 1);
  assert.equal(published.byteSize, buffer.length);
  assert.equal(published.sha256Hex, createHash('sha256').update(buffer).digest('hex'));
  assert.equal(published.chunkCount, 1);
  assert.equal(published.frames[0].type, 'BINARY_READY');

  const status = await fetchJson(`${base}/status`);
  assert.equal(status.json.status, 'ready');
  assert.equal(status.json.buildSeq, 1);
  assert.equal(status.json.sha256Hex, published.sha256Hex);
  assert.equal(status.json.byteSize, buffer.length);
  assert.equal(status.json.chunkCount, 1);
  assert.equal(status.json.hasBinary, true);
  assert.equal(status.json.error, null);
  assert.equal(status.json.stats.buildsPublished, 1);

  const wasm = await request(`${base}/latest.wasm`);
  assert.equal(wasm.status, 200);
  assert.equal(wasm.headers['content-type'], 'application/wasm');
  assert.equal(Number(wasm.headers['content-length']), buffer.length);
  assert.match(wasm.headers['cache-control'], /no-store/);
  assert.equal(wasm.headers['x-bloodxr-world-id'], 'pulse');
  assert.equal(wasm.headers['x-bloodxr-build-seq'], '1');
  assert.equal(wasm.headers['x-bloodxr-sha256'], published.sha256Hex);
  assert.equal(wasm.headers.etag, `"${published.sha256Hex}"`);
  assert.deepEqual(wasm.body, buffer);

  const head = await request(`${base}/latest.wasm`, { method: 'HEAD' });
  assert.equal(head.status, 200);
  assert.equal(head.body.length, 0);
  assert.equal(Number(head.headers['content-length']), buffer.length);
});

test('server beginBuild sets building status and publishBinary reuses the build sequence', async (t) => {
  const { server, base } = await startServer(t);
  const started = server.beginBuild();
  assert.deepEqual(started, { type: 'BUILD_STARTED', worldId: 'pulse', buildSeq: 1 });
  const during = await fetchJson(`${base}/status`);
  assert.equal(during.json.status, 'building');
  assert.equal(during.json.buildSeq, 1);
  assert.equal(during.json.stats.buildsStarted, 1);

  const first = server.publishBinary(wasmBuffer(64, 1));
  assert.equal(first.buildSeq, 1);
  const second = server.publishBinary(wasmBuffer(64, 2));
  assert.equal(second.buildSeq, 2);
  const after = await fetchJson(`${base}/status`);
  assert.equal(after.json.status, 'ready');
  assert.equal(after.json.buildSeq, 2);
  assert.equal(after.json.stats.buildsPublished, 2);
});

test('server publishError records compiler output and preserves the previous good binary', async (t) => {
  const { server, base } = await startServer(t);
  const good = wasmBuffer(128, 4);
  server.publishBinary(good);
  const goodSha = createHash('sha256').update(good).digest('hex');

  const frame = server.publishError('pulse.blood:12: type mismatch');
  assert.deepEqual(frame, {
    type: 'BUILD_ERROR',
    worldId: 'pulse',
    compilerOutput: 'pulse.blood:12: type mismatch',
  });

  const status = await fetchJson(`${base}/status`);
  assert.equal(status.json.status, 'error');
  assert.equal(status.json.error, 'pulse.blood:12: type mismatch');
  assert.equal(status.json.compilerOutput, 'pulse.blood:12: type mismatch');
  assert.equal(status.json.sha256Hex, goodSha);
  assert.equal(status.json.hasBinary, true);
  assert.equal(status.json.stats.buildsFailed, 1);

  const wasm = await request(`${base}/latest.wasm`);
  assert.equal(wasm.status, 200);
  assert.deepEqual(wasm.body, good);
});

test('server /events streams SSE BUILD_STARTED, BINARY_READY and BINARY_CHUNK protocol frames', async (t) => {
  const { server, base } = await startServer(t, { worldId: 'pulse', chunkBytes: 64 });
  const sse = await openSse(`${base}/events`);
  try {
    assert.equal(sse.statusCode, 200);
    assert.match(sse.headers['content-type'], /text\/event-stream/);
    assert.match(sse.headers['cache-control'], /no-cache/);

    const buffer = wasmBuffer(200, 9);
    server.beginBuild();
    const published = server.publishBinary(buffer);
    assert.equal(published.chunkCount, Math.ceil(buffer.length / 64));

    const started = await sse.waitFor('BUILD_STARTED');
    assert.equal(started._event, 'BUILD_STARTED');
    assert.equal(started.type, 'BUILD_STARTED');
    assert.equal(started.worldId, 'pulse');
    assert.equal(started.buildSeq, 1);

    const ready = await sse.waitFor('BINARY_READY');
    assert.equal(ready._event, 'BINARY_READY');
    assert.equal(ready.type, 'BINARY_READY');
    assert.equal(ready.worldId, 'pulse');
    assert.equal(ready.buildSeq, 1);
    assert.equal(ready.sha256Hex, createHash('sha256').update(buffer).digest('hex'));
    assert.equal(ready.byteSize, buffer.length);
    assert.equal(ready.chunkCount, published.chunkCount);

    const lastChunk = await sse.waitFor(
      (event) => event.type === 'BINARY_CHUNK' && event.chunkIndex === ready.chunkCount - 1,
    );
    assert.equal(lastChunk._event, 'BINARY_CHUNK');
    const chunks = sse.events.filter((event) => event.type === 'BINARY_CHUNK');
    assert.equal(chunks.length, ready.chunkCount);
    const rebuilt = Buffer.concat(
      chunks
        .sort((a, b) => a.chunkIndex - b.chunkIndex)
        .map((chunk) => Buffer.from(chunk.payload, 'base64')),
    );
    assert.deepEqual(rebuilt, buffer);
    assert.equal(createHash('sha256').update(rebuilt).digest('hex'), ready.sha256Hex);
  } finally {
    sse.close();
  }
});

test('server /events broadcasts BUILD_ERROR to connected clients', async (t) => {
  const { server, base } = await startServer(t, { worldId: 'zen' });
  const sse = await openSse(`${base}/events`);
  try {
    server.beginBuild();
    server.publishError('zen.blood: unreachable pattern');
    const started = await sse.waitFor('BUILD_STARTED');
    assert.equal(started.worldId, 'zen');
    const errorEvent = await sse.waitFor('BUILD_ERROR');
    assert.equal(errorEvent._event, 'BUILD_ERROR');
    assert.equal(errorEvent.type, 'BUILD_ERROR');
    assert.equal(errorEvent.worldId, 'zen');
    assert.equal(errorEvent.compilerOutput, 'zen.blood: unreachable pattern');
  } finally {
    sse.close();
  }
});

test('server /events streams the same frames to multiple LAN clients', async (t) => {
  const { server, base } = await startServer(t, { worldId: 'solar', chunkBytes: 128 });
  const sseA = await openSse(`${base}/events`);
  const sseB = await openSse(`${base}/events`);
  try {
    server.beginBuild();
    server.publishBinary(wasmBuffer(256, 2));
    const [startedA, startedB, readyA, readyB, chunkA, chunkB] = await Promise.all([
      sseA.waitFor('BUILD_STARTED'),
      sseB.waitFor('BUILD_STARTED'),
      sseA.waitFor('BINARY_READY'),
      sseB.waitFor('BINARY_READY'),
      sseA.waitFor('BINARY_CHUNK'),
      sseB.waitFor('BINARY_CHUNK'),
    ]);
    assert.equal(startedA.buildSeq, startedB.buildSeq);
    assert.equal(readyA.sha256Hex, readyB.sha256Hex);
    assert.equal(chunkA.payload, chunkB.payload);
  } finally {
    sseA.close();
    sseB.close();
  }
});

test('server close cleanly terminates open SSE connections and stops listening', async () => {
  const server = createHotReloadHttpServer({ port: 0, host: '127.0.0.1', worldId: 'pulse' });
  await server.start();
  const port = server.address().port;
  const sse = await openSse(`http://127.0.0.1:${port}/events`);
  assert.equal(server.sseClientCount(), 1);
  await server.stop();
  assert.equal(server.listening, false);
  assert.equal(server.sseClientCount(), 0);
  await Promise.race([
    sse.closed,
    delay(1500).then(() => {
      throw new Error('SSE connection did not close with the server');
    }),
  ]);
  await assert.rejects(() => request(`http://127.0.0.1:${port}/health`));
});

test('server helpers start idempotently and build the health snapshot directly', async (t) => {
  const { server } = await startServer(t);
  const addressBefore = server.address();
  const again = await server.start();
  assert.equal(again.port, addressBefore.port);
  const health = server.getHealth();
  assert.equal(health.ok, true);
  assert.equal(health.worldId, 'pulse');
  assert.equal(health.hasBinary, false);
  const status = server.getStatus();
  assert.equal(status.latestWasmUrl, '/latest.wasm');
  assert.equal(status.eventsUrl, '/events');
});

// ── Real builder runner ──────────────────────────────────────────────────────

test('runWorldBuild reports a missing builder script without throwing', async (t) => {
  const dir = tempDir(t);
  const target = resolveWorldTarget('zen', dir);
  const result = await runWorldBuild(target, { rootDir: dir });
  assert.equal(result.ok, false);
  assert.match(result.error, /Builder script not found/);
  assert.equal(result.exitCode, null);
});

test('runWorldBuild executes a builder script and returns its WASM buffer', async (t) => {
  const dir = tempDir(t);
  mkdirSync(join(dir, 'tools'), { recursive: true });
  mkdirSync(join(dir, 'site', 'xr'), { recursive: true });
  const builder = join(dir, 'tools', 'build-demo.mjs');
  const output = join(dir, 'site', 'xr', 'demo.wasm');
  const bytes = [...wasmBuffer(96, 6)];
  writeFileSync(
    builder,
    [
      "import { writeFileSync, mkdirSync } from 'node:fs';",
      "mkdirSync(new URL('../site/xr/', import.meta.url), { recursive: true });",
      `writeFileSync(new URL('../site/xr/demo.wasm', import.meta.url), Buffer.from(${JSON.stringify(bytes)}));`,
      "console.log('demo compiled');",
      '',
    ].join('\n'),
  );
  const target = {
    worldId: 'demo',
    builder,
    outputWasm: output,
  };
  const result = await runWorldBuild(target, { rootDir: dir });
  assert.equal(result.ok, true, result.error);
  assert.equal(result.exitCode, 0);
  assert.deepEqual(result.buffer, Buffer.from(bytes));
  assert.match(result.compilerOutput, /demo compiled/);
  assert.ok(result.durationMs >= 0);
});

test('runWorldBuild surfaces a failing builder exit code and compiler output', async (t) => {
  const dir = tempDir(t);
  mkdirSync(join(dir, 'tools'), { recursive: true });
  const builder = join(dir, 'tools', 'build-bad.mjs');
  writeFileSync(builder, "console.error('fatal: syntax error'); process.exit(7);\n");
  const target = { worldId: 'bad', builder, outputWasm: join(dir, 'site', 'xr', 'bad.wasm') };
  const result = await runWorldBuild(target, { rootDir: dir });
  assert.equal(result.ok, false);
  assert.equal(result.exitCode, 7);
  assert.match(result.compilerOutput, /fatal: syntax error/);
});

test('runWorldBuild rejects a builder that exits zero without producing WASM', async (t) => {
  const dir = tempDir(t);
  mkdirSync(join(dir, 'tools'), { recursive: true });
  const builder = join(dir, 'tools', 'build-empty.mjs');
  writeFileSync(builder, "console.log('did nothing');\n");
  const target = { worldId: 'empty', builder, outputWasm: join(dir, 'site', 'xr', 'empty.wasm') };
  const result = await runWorldBuild(target, { rootDir: dir });
  assert.equal(result.ok, false);
  assert.match(result.error, /did not produce/);
});
