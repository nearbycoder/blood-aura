// Tests for the zero-dependency WasmModuleCache (site/js/wasm-worker-pool.js)
// against the real compiled Blood 0.0.25 WASM binaries in site/xr/.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  WasmModuleCache,
  WASM_MAGIC,
  hasValidWasmMagic,
  assertValidWasmMagic,
} from '../site/js/wasm-worker-pool.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const binaries = {
  pulse: resolve(root, 'site/xr/aura-pulse.wasm'),
  solar: resolve(root, 'site/xr/aura-solar.wasm'),
  blood: resolve(root, 'site/xr/blood-aura.wasm'),
};

function diskLoader() {
  const calls = [];
  const loader = async (url) => {
    calls.push(url);
    return new Uint8Array(await readFile(url));
  };
  loader.calls = calls;
  return loader;
}

function delay(ms) {
  return new Promise((resolveDelay) => setTimeout(resolveDelay, ms));
}

async function waitFor(predicate, timeoutMs = 2000) {
  const deadline = Date.now() + timeoutMs;
  while (!(await predicate())) {
    if (Date.now() > deadline) throw new Error('Timed out waiting for condition');
    await new Promise((resolveTick) => setTimeout(resolveTick, 1));
  }
}

test('validates the real Blood 0.0.25 wasm magic headers', async () => {
  assert.deepEqual(Array.from(WASM_MAGIC), [0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
  for (const [name, path] of Object.entries(binaries)) {
    const bytes = new Uint8Array(await readFile(path));
    assert.equal(hasValidWasmMagic(bytes), true, `${name} should have valid magic`);
    assert.doesNotThrow(() => assertValidWasmMagic(bytes, name));
  }
  assert.equal(hasValidWasmMagic(new Uint8Array([0x00, 0x61, 0x73])), false);
});

test('concurrent deduplication: five simultaneous loads of aura-pulse invoke loader and compile exactly once', async () => {
  let loaderCalls = 0;
  let compileCalls = 0;
  const bytes = new Uint8Array(await readFile(binaries.pulse));
  const cache = new WasmModuleCache({
    fetchBytes: async (url) => {
      assert.equal(url, binaries.pulse);
      loaderCalls += 1;
      await delay(20);
      return bytes;
    },
    compileImpl: async (input) => {
      compileCalls += 1;
      return WebAssembly.compile(input);
    },
  });

  const pending = Array.from({ length: 5 }, () => cache.load('pulse', binaries.pulse));
  await delay(5);
  assert.equal(loaderCalls, 1, 'loader should be invoked once while in flight');
  assert.equal(cache.getStats().inflightCount, 1);
  assert.equal(cache.getStats().compiledCount, 0);

  const modules = await Promise.all(pending);
  assert.equal(loaderCalls, 1, 'all concurrent loads share one fetch');
  assert.equal(compileCalls, 1, 'all concurrent loads share one compile');
  for (const mod of modules) {
    assert.ok(mod instanceof WebAssembly.Module);
    assert.equal(mod, modules[0], 'every caller receives the same compiled module');
  }

  const stats = cache.getStats();
  assert.equal(stats.compiledCount, 1);
  assert.equal(stats.inflightCount, 0);
  assert.equal(stats.misses, 1);
  assert.equal(stats.hits, 4, 'joined concurrent callers count as hits');
  assert.equal(stats.totalBytesCompiled, bytes.byteLength);
  assert.ok(stats.lastCompileMs >= 0);

  const loaded = await cache.load('pulse', binaries.pulse);
  assert.equal(loaded, modules[0]);
  assert.equal(loaderCalls, 1);
  assert.equal(cache.getStats().hits, 5);
});

test('compiles, instantiates, and serves cached real WASM modules with cache-hit speedup', async () => {
  const loader = diskLoader();
  const cache = new WasmModuleCache({ fetchBytes: loader });

  const firstStart = performance.now();
  const bloodModule = await cache.load('blood', binaries.blood);
  const firstElapsed = performance.now() - firstStart;
  assert.ok(bloodModule instanceof WebAssembly.Module);
  assert.equal(loader.calls.length, 1);

  const statsAfterCompile = cache.getStats();
  assert.equal(statsAfterCompile.compiledCount, 1);
  assert.equal(statsAfterCompile.misses, 1);
  assert.equal(statsAfterCompile.hits, 0);
  assert.equal(statsAfterCompile.inflightCount, 0);
  assert.equal(
    statsAfterCompile.totalBytesCompiled,
    (await readFile(binaries.blood)).byteLength,
  );
  assert.ok(statsAfterCompile.lastCompileMs > 0, 'real compile should record duration');

  // Instantiate the cached module synchronously via the async API.
  const instance = await cache.instantiate('blood', {});
  assert.ok(instance instanceof WebAssembly.Instance);
  assert.equal(instance.exports.memory instanceof WebAssembly.Memory, true);
  assert.equal(typeof instance.exports.blood_alloc, 'function');
  assert.equal(typeof instance.exports.blood_free, 'function');
  assert.equal(loader.calls.length, 1, 'instantiate must not fetch');

  // Cache hits return the exact same module without fetch/compile.
  const cachedStart = performance.now();
  const hitCount = 50;
  for (let i = 0; i < hitCount; i++) {
    const mod = await cache.load('blood', binaries.blood);
    assert.equal(mod, bloodModule);
  }
  const cachedElapsed = performance.now() - cachedStart;
  const statsAfterHits = cache.getStats();
  assert.equal(statsAfterHits.hits, hitCount);
  assert.equal(statsAfterHits.misses, 1);
  assert.equal(statsAfterHits.totalBytesCompiled, statsAfterCompile.totalBytesCompiled);
  assert.equal(statsAfterHits.lastCompileMs, statsAfterCompile.lastCompileMs);
  assert.equal(loader.calls.length, 1);

  const averageHitMs = cachedElapsed / hitCount;
  const compileMs = statsAfterCompile.lastCompileMs;
  assert.ok(
    averageHitMs < compileMs,
    `average cache hit ${averageHitMs.toFixed(4)}ms should beat compile ${compileMs.toFixed(4)}ms`,
  );
  assert.ok(cachedElapsed < firstElapsed, 'cached loads should beat initial fetch+compile');

  // Load the remaining two real binaries and instantiate them too.
  const pulseModule = await cache.load('pulse', binaries.pulse);
  const solarModule = await cache.load('solar', binaries.solar);
  assert.ok(pulseModule instanceof WebAssembly.Module);
  assert.ok(solarModule instanceof WebAssembly.Module);
  assert.equal(loader.calls.length, 3);

  const pulseInstance = await cache.instantiate('pulse', {});
  const solarInstance = await cache.instantiate('solar', {});
  assert.equal(typeof pulseInstance.exports.blood_alloc, 'function');
  assert.equal(typeof solarInstance.exports.blood_alloc, 'function');
  assert.equal(cache.getStats().compiledCount, 3);

  // Injectable browser-like fetchImpl path also consumes real bytes.
  let fetchCalls = 0;
  const fetchCache = new WasmModuleCache({
    fetchImpl: async (url) => {
      fetchCalls += 1;
      return new Response(await readFile(url), { status: 200 });
    },
  });
  const viaFetch = await fetchCache.load('pulse', binaries.pulse);
  assert.ok(viaFetch instanceof WebAssembly.Module);
  assert.equal(fetchCalls, 1);
  assert.equal((await fetchCache.instantiate('pulse', {})).exports.memory instanceof WebAssembly.Memory, true);
});

test('rejects corrupt/invalid magic headers before WebAssembly.compile is called', async () => {
  const realPulse = new Uint8Array(await readFile(binaries.pulse));
  const corruptCases = [
    { name: 'bad version byte', bytes: (() => { const b = realPulse.slice(); b[4] = 0x02; return b; })() },
    { name: 'bad magic byte', bytes: (() => { const b = realPulse.slice(); b[1] = 0x00; return b; })() },
    { name: 'too short', bytes: new Uint8Array([0x00, 0x61, 0x73]) },
    { name: 'empty', bytes: new Uint8Array(0) },
  ];

  for (const { name, bytes } of corruptCases) {
    let loaderCalls = 0;
    let compileCalls = 0;
    const cache = new WasmModuleCache({
      fetchBytes: async () => {
        loaderCalls += 1;
        return bytes;
      },
      compileImpl: async (input) => {
        compileCalls += 1;
        return WebAssembly.compile(input);
      },
    });

    await assert.rejects(
      () => cache.load('corrupt', '/xr/corrupt.wasm'),
      (error) => {
        assert.equal(error.code, 'INVALID_WASM_MAGIC', name);
        assert.match(error.message, /Invalid WebAssembly magic header/i, name);
        return true;
      },
      name,
    );

    assert.equal(loaderCalls, 1, `${name}: loader invoked once`);
    assert.equal(compileCalls, 0, `${name}: compile must not run for invalid magic`);
    const stats = cache.getStats();
    assert.equal(stats.compiledCount, 0, `${name}: nothing cached`);
    assert.equal(stats.inflightCount, 0, `${name}: inflight entry cleared`);
    assert.equal(stats.totalBytesCompiled, 0, `${name}: no bytes compiled`);
    assert.equal(stats.misses, 1, `${name}: recorded as miss`);
  }
});

test('corrupt loader failure can be retried after cache cleanup', async () => {
  const realSolar = new Uint8Array(await readFile(binaries.solar));
  const corrupt = realSolar.slice();
  corrupt[0] = 0xff;
  let first = true;
  const cache = new WasmModuleCache({
    fetchBytes: async () => {
      if (first) {
        first = false;
        return corrupt;
      }
      return realSolar;
    },
  });

  await assert.rejects(() => cache.load('solar'), { code: 'INVALID_WASM_MAGIC' });
  assert.equal(cache.getStats().compiledCount, 0);
  assert.equal(cache.getStats().inflightCount, 0);

  const mod = await cache.load('solar');
  assert.ok(mod instanceof WebAssembly.Module);
  assert.equal(cache.getStats().compiledCount, 1);
  assert.equal(cache.getStats().misses, 2);
});

test('LRU eviction respects maxCompiledModules and refreshes on hits and instantiate', async () => {
  const loader = diskLoader();
  const cache = new WasmModuleCache({
    fetchBytes: loader,
    maxCompiledModules: 2,
    worldUrls: {
      pulse: binaries.pulse,
      solar: binaries.solar,
      blood: binaries.blood,
    },
  });

  const pulse = await cache.load('pulse');
  const solar = await cache.load('solar');
  assert.equal(cache.getStats().compiledCount, 2);
  assert.equal(cache.getStats().evictions, 0);

  // Refresh pulse so solar becomes least-recently-used.
  const pulseHit = await cache.load('pulse');
  assert.equal(pulseHit, pulse);
  assert.equal(cache.getStats().hits, 1);

  const blood = await cache.load('blood');
  let stats = cache.getStats();
  assert.equal(stats.compiledCount, 2);
  assert.equal(stats.evictions, 1);
  assert.equal(stats.totalBytesCompiled,
    (await readFile(binaries.pulse)).byteLength
    + (await readFile(binaries.solar)).byteLength
    + (await readFile(binaries.blood)).byteLength);

  await assert.rejects(() => cache.instantiate('solar', {}), { code: 'WASM_MODULE_NOT_CACHED' });
  assert.ok((await cache.instantiate('pulse', {})) instanceof WebAssembly.Instance);
  assert.ok((await cache.instantiate('blood', {})) instanceof WebAssembly.Instance);
  assert.equal(await cache.load('pulse'), pulse);
  assert.equal(await cache.load('blood'), blood);
  assert.equal(loader.calls.length, 3, 'evicted solar alone caused no extra fetch');

  // instantiate(pulse) touched pulse, so loading blood again (hit) then solar
  // should evict blood? Verify touch on instantiate keeps pulse alive instead:
  assert.ok((await cache.instantiate('pulse', {})) instanceof WebAssembly.Instance);
  const solarReloaded = await cache.load('solar');
  assert.ok(solarReloaded instanceof WebAssembly.Module);
  stats = cache.getStats();
  assert.equal(loader.calls.length, 4, 'solar was reloaded after eviction');
  assert.equal(stats.compiledCount, 2);
  assert.equal(stats.evictions, 2);
  assert.equal(stats.totalBytesCompiled,
    (await readFile(binaries.pulse)).byteLength
    + (await readFile(binaries.solar)).byteLength
    + (await readFile(binaries.blood)).byteLength
    + (await readFile(binaries.solar)).byteLength);
  await assert.rejects(() => cache.instantiate('blood', {}), { code: 'WASM_MODULE_NOT_CACHED' });
  assert.ok((await cache.instantiate('pulse', {})) instanceof WebAssembly.Instance);
});

test('idle prefetch batching loads queued worlds in idle batches', async () => {
  let loaderCalls = 0;
  const loader = async (url) => {
    loaderCalls += 1;
    await delay(2);
    return new Uint8Array(await readFile(url));
  };
  const scheduled = [];
  const cache = new WasmModuleCache({
    fetchBytes: loader,
    prefetchBatchSize: 2,
    scheduleIdle: (callback) => {
      scheduled.push(callback);
    },
  });

  const prefetchPromise = cache.prefetchWorlds([
    { id: 'pulse', url: binaries.pulse },
    { id: 'solar', url: binaries.solar },
    { id: 'blood', url: binaries.blood },
  ]);

  assert.equal(loaderCalls, 0, 'prefetch must wait for idle scheduling');
  assert.equal(scheduled.length, 1, 'first idle batch should be scheduled');
  assert.equal(cache.getStats().prefetchQueued, 3);
  assert.equal(cache.getStats().compiledCount, 0);

  // Run first idle batch: only the first 2 items should start.
  scheduled.shift()();
  await waitFor(() => loaderCalls === 2 && scheduled.length === 1);
  assert.equal(cache.getStats().prefetchBatches, 1);
  assert.equal(cache.getStats().compiledCount, 2);
  assert.equal(cache.getStats().prefetchQueued, 3);

  // Second batch starts only when idle callback fires.
  assert.equal(loaderCalls, 2);
  scheduled.shift()();
  const summary = await prefetchPromise;
  assert.deepEqual(summary, { total: 3, loaded: 3, failed: 0 });
  assert.equal(loaderCalls, 3);
  assert.equal(scheduled.length, 0);

  const stats = cache.getStats();
  assert.equal(stats.prefetchBatches, 2);
  assert.equal(stats.prefetched, 3);
  assert.equal(stats.prefetchFailed, 0);
  assert.equal(stats.compiledCount, 3);
  assert.equal(stats.inflightCount, 0);
  assert.equal(stats.misses, 3);

  // All three prefetched modules can be instantiated immediately.
  for (const id of ['pulse', 'solar', 'blood']) {
    const instance = await cache.instantiate(id, {});
    assert.ok(instance instanceof WebAssembly.Instance);
  }

  // Already-cached worlds are skipped by prefetch.
  const skipped = await cache.prefetchWorlds([
    { id: 'pulse', url: binaries.pulse },
    { id: 'solar', url: binaries.solar },
  ]);
  assert.deepEqual(skipped, { total: 0, loaded: 0, failed: 0 });
  assert.equal(scheduled.length, 0);
});

test('prefetch resolves world URLs through worldUrls and reports loader failures', async () => {
  let failBlood = true;
  const cache = new WasmModuleCache({
    worldUrls: {
      pulse: binaries.pulse,
      blood: binaries.blood,
    },
    fetchBytes: async (url) => {
      if (url === binaries.blood && failBlood) throw new Error('boom');
      return new Uint8Array(await readFile(url));
    },
    prefetchBatchSize: 1,
  });

  const summary = await cache.prefetchWorlds(['pulse', 'blood']);
  assert.deepEqual(summary, { total: 2, loaded: 1, failed: 1 });
  const stats = cache.getStats();
  assert.equal(stats.compiledCount, 1);
  assert.equal(stats.prefetchBatches, 2);
  assert.equal(stats.prefetched, 1);
  assert.equal(stats.prefetchFailed, 1);
  assert.equal(stats.inflightCount, 0);

  failBlood = false;
  const retry = await cache.prefetchWorlds(['blood']);
  assert.deepEqual(retry, { total: 1, loaded: 1, failed: 0 });
  assert.equal(cache.getStats().compiledCount, 2);
});

test('clear() drops cached modules and resets stats, canceling queued prefetch', async () => {
  const scheduled = [];
  const loader = diskLoader();
  const cache = new WasmModuleCache({
    fetchBytes: loader,
    prefetchBatchSize: 1,
    scheduleIdle: (callback) => {
      scheduled.push(callback);
    },
  });

  const mod = await cache.load('pulse', binaries.pulse);
  assert.ok(mod instanceof WebAssembly.Module);
  await cache.load('pulse', binaries.pulse);
  assert.equal(cache.getStats().hits, 1);
  assert.equal(cache.getStats().compiledCount, 1);

  const pendingPrefetch = cache.prefetchWorlds([
    { id: 'solar', url: binaries.solar },
    { id: 'blood', url: binaries.blood },
  ]);
  assert.equal(scheduled.length, 1);

  cache.clear();
  const summary = await pendingPrefetch;
  assert.deepEqual(summary, { total: 2, loaded: 0, failed: 2 });

  const stats = cache.getStats();
  assert.equal(stats.compiledCount, 0);
  assert.equal(stats.inflightCount, 0);
  assert.equal(stats.hits, 0);
  assert.equal(stats.misses, 0);
  assert.equal(stats.totalBytesCompiled, 0);
  assert.equal(stats.lastCompileMs, 0);
  assert.equal(stats.prefetchQueued, 0);
  assert.equal(stats.prefetchBatches, 0);
  assert.equal(stats.prefetched, 0);
  assert.equal(stats.prefetchFailed, 0);

  // Firing the stale idle callback does not start work after clear.
  scheduled.shift()();
  await delay(5);
  assert.equal(loader.calls.length, 1);

  await assert.rejects(() => cache.instantiate('pulse', {}), { code: 'WASM_MODULE_NOT_CACHED' });

  // Cache remains usable after clear.
  const reloaded = await cache.load('pulse', binaries.pulse);
  assert.ok(reloaded instanceof WebAssembly.Module);
  assert.equal(loader.calls.length, 2);
  assert.equal(cache.getStats().compiledCount, 1);
});

test('constructor validates option ranges and world ID resolution', async () => {
  assert.throws(() => new WasmModuleCache({ maxCompiledModules: 0 }), RangeError);
  assert.throws(() => new WasmModuleCache({ maxCompiledModules: 1.5 }), RangeError);
  assert.throws(() => new WasmModuleCache({ prefetchBatchSize: 0 }), RangeError);

  const loader = diskLoader();
  const cache = new WasmModuleCache({
    fetchBytes: loader,
    resolveUrl: (id) => (id === 'solar-world' ? binaries.solar : undefined),
  });
  const mod = await cache.load('solar-world');
  assert.ok(mod instanceof WebAssembly.Module);
  assert.equal(loader.calls[0], binaries.solar);
  const instance = await cache.instantiate('solar-world', {});
  assert.ok(instance instanceof WebAssembly.Instance);
});
