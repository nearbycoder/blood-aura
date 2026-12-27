// Blood Aura — WebAssembly Module Cache & Worker Pool Loader
//
// Zero-dependency, headless-safe ES module usable from both Browser and Node.
// Deduplicates concurrent fetch + compile work per world URL/ID, validates the
// wasm binary header before any compilation attempt, keeps compiled
// WebAssembly.Module objects in an LRU cache, and supports batched idle
// prefetching for upcoming worlds.
//
// Browser usage:
//   const cache = new WasmModuleCache();
//   const module = await cache.load('pulse', '/xr/aura-pulse.wasm');
//   const instance = await cache.instantiate('pulse', { env: {} });
//
// Node usage with real disk binaries:
//   const cache = new WasmModuleCache({
//     fetchBytes: (url) => readFile(url), // accepts string, path or file URL
//   });

export const WASM_MAGIC = Object.freeze([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
export const DEFAULT_MAX_COMPILED_MODULES = 12;
export const DEFAULT_PREFETCH_BATCH_SIZE = 2;

/**
 * Returns true when `bytes` starts with the WebAssembly core module header:
 * `\0asm` magic plus version 1 (`01 00 00 00`).
 */
export function hasValidWasmMagic(bytes) {
  if (!(bytes instanceof Uint8Array) || bytes.byteLength < WASM_MAGIC.length) return false;
  for (let i = 0; i < WASM_MAGIC.length; i++) {
    if (bytes[i] !== WASM_MAGIC[i]) return false;
  }
  return true;
}

/**
 * Throws a descriptive error (with `code = 'INVALID_WASM_MAGIC'`) when the
 * supplied bytes are not a version-1 WebAssembly module.
 */
export function assertValidWasmMagic(bytes, label = 'wasm') {
  if (hasValidWasmMagic(bytes)) return;
  const length = bytes instanceof Uint8Array ? bytes.byteLength : -1;
  const head = bytes instanceof Uint8Array
    ? Array.from(bytes.subarray(0, 8), (b) => b.toString(16).padStart(2, '0')).join(' ')
    : String(bytes);
  const error = new Error(
    `Invalid WebAssembly magic header for ${label} (bytes=${length}, header=[${head}])`,
  );
  error.code = 'INVALID_WASM_MAGIC';
  throw error;
}

function defaultNow() {
  return typeof performance !== 'undefined' && typeof performance.now === 'function'
    ? performance.now()
    : Date.now();
}

function defaultScheduleIdle(callback) {
  if (typeof requestIdleCallback === 'function') {
    return requestIdleCallback((deadline) => callback(deadline), { timeout: 50 });
  }
  return setTimeout(callback, 0);
}

function responseBytes(response, url) {
  if (!response) throw new Error(`Empty WASM response for ${url}`);
  if (typeof response.ok === 'boolean' && !response.ok) {
    throw new Error(`Failed to fetch WASM ${url}: HTTP ${response.status}`);
  }
  if (typeof response.arrayBuffer === 'function') {
    return response.arrayBuffer();
  }
  return response;
}

async function coerceBytes(raw) {
  if (raw instanceof Uint8Array) return raw;
  if (raw instanceof ArrayBuffer) return new Uint8Array(raw);
  if (ArrayBuffer.isView(raw)) {
    return new Uint8Array(raw.buffer, raw.byteOffset, raw.byteLength);
  }
  if (raw && typeof raw.arrayBuffer === 'function') {
    return new Uint8Array(await raw.arrayBuffer());
  }
  throw new TypeError('WASM bytes loader must return Uint8Array, ArrayBuffer, ArrayBufferView, or Response');
}

export class WasmModuleCache {
  #cache = new Map(); // id -> { id, url, module, bytes, lastUsed }
  #inflight = new Map(); // id -> Promise<WebAssembly.Module>
  #worldUrls;
  #resolveUrl;
  #fetchBytes;
  #compileImpl;
  #compileStreamingImpl;
  #useCompileStreaming;
  #maxCompiledModules;
  #prefetchBatchSize;
  #scheduleIdle;
  #now;
  #generation = 0;
  #accessClock = 0;

  #prefetchQueue = []; // { id, url, settle }
  #prefetchActive = new Set(); // entries currently in a running batch
  #prefetchQueuedIds = new Set();
  #prefetchRunning = false;

  #stats = {
    hits: 0,
    misses: 0,
    totalBytesCompiled: 0,
    lastCompileMs: 0,
    evictions: 0,
    prefetchQueued: 0,
    prefetchBatches: 0,
    prefetched: 0,
    prefetchFailed: 0,
  };

  /**
   * @param {object} [options]
   * @param {number} [options.maxCompiledModules=12]
   * @param {(url: string, id?: string) => any} [options.fetchBytes] Injectable byte loader (Node disk, mock, etc.)
   * @param {Function} [options.fetchImpl] Fetch implementation used when `fetchBytes` is absent
   * @param {(bytes: Uint8Array) => Promise<WebAssembly.Module>} [options.compileImpl] Injectable compiler
   * @param {Function} [options.compileStreamingImpl] Injectable WebAssembly.compileStreaming
   * @param {boolean} [options.useCompileStreaming=true] Prefer compileStreaming when available
   * @param {Record<string,string>|Map<string,string>} [options.worldUrls] ID -> URL mapping
   * @param {(id: string) => string|undefined} [options.resolveUrl] Optional ID -> URL resolver
   * @param {number} [options.prefetchBatchSize=2]
   * @param {(cb: Function) => any} [options.scheduleIdle] Idle scheduler for prefetch batches
   */
  constructor(options = {}) {
    const {
      maxCompiledModules = DEFAULT_MAX_COMPILED_MODULES,
      fetchBytes = null,
      fetchImpl = null,
      compileImpl = null,
      compileStreamingImpl = null,
      useCompileStreaming = true,
      worldUrls = null,
      resolveUrl = null,
      prefetchBatchSize = DEFAULT_PREFETCH_BATCH_SIZE,
      scheduleIdle = defaultScheduleIdle,
      now = defaultNow,
    } = options;

    if (!Number.isInteger(maxCompiledModules) || maxCompiledModules < 1) {
      throw new RangeError('maxCompiledModules must be a positive integer');
    }
    if (!Number.isInteger(prefetchBatchSize) || prefetchBatchSize < 1) {
      throw new RangeError('prefetchBatchSize must be a positive integer');
    }

    this.#maxCompiledModules = maxCompiledModules;
    this.#prefetchBatchSize = prefetchBatchSize;
    this.#worldUrls = worldUrls instanceof Map ? worldUrls : new Map(Object.entries(worldUrls ?? {}));
    this.#resolveUrl = typeof resolveUrl === 'function' ? resolveUrl : null;
    this.#compileImpl = typeof compileImpl === 'function' ? compileImpl : null;
    this.#compileStreamingImpl = typeof compileStreamingImpl === 'function' ? compileStreamingImpl : null;
    this.#useCompileStreaming = useCompileStreaming !== false;
    this.#scheduleIdle = typeof scheduleIdle === 'function' ? scheduleIdle : defaultScheduleIdle;
    this.#now = typeof now === 'function' ? now : defaultNow;

    if (typeof fetchBytes === 'function') {
      this.#fetchBytes = async (url, id) => fetchBytes(url, id);
    } else if (typeof fetchImpl === 'function') {
      this.#fetchBytes = async (url) => {
        const response = await fetchImpl(url);
        return coerceBytes(await responseBytes(response, url));
      };
    } else {
      this.#fetchBytes = async (url) => {
        if (typeof fetch !== 'function') {
          throw new Error(`No fetch available for ${url}; provide fetchBytes or fetchImpl`);
        }
        const response = await fetch(url);
        return coerceBytes(await responseBytes(response, url));
      };
    }
  }

  #resolveTarget(id, url) {
    if (typeof id !== 'string' || id.length === 0) {
      throw new TypeError('WasmModuleCache id must be a non-empty string');
    }
    let resolvedUrl = url;
    if (!resolvedUrl) {
      if (this.#worldUrls.has(id)) {
        resolvedUrl = this.#worldUrls.get(id);
      } else if (this.#resolveUrl) {
        resolvedUrl = this.#resolveUrl(id) ?? id;
      } else {
        resolvedUrl = id;
      }
    }
    return { id, url: String(resolvedUrl) };
  }

  #touch(entry) {
    this.#accessClock += 1;
    entry.lastUsed = this.#accessClock;
    this.#cache.delete(entry.id);
    this.#cache.set(entry.id, entry);
  }

  #store(entry) {
    this.#cache.set(entry.id, entry);
    while (this.#cache.size > this.#maxCompiledModules) {
      const oldestKey = this.#cache.keys().next().value;
      this.#cache.delete(oldestKey);
      this.#stats.evictions += 1;
    }
  }

  async #compileBytes(bytes) {
    if (this.#compileImpl) {
      return await this.#compileImpl(bytes);
    }
    if (this.#compileStreamingImpl) {
      return await this.#compileStreamingImpl(new Response(bytes.slice(), {
        headers: { 'content-type': 'application/wasm' },
      }));
    }
    if (
      this.#useCompileStreaming &&
      typeof WebAssembly.compileStreaming === 'function' &&
      typeof Response === 'function'
    ) {
      try {
        const body = bytes.slice();
        return await WebAssembly.compileStreaming(new Response(body, {
          headers: { 'content-type': 'application/wasm' },
        }));
      } catch {
        // Fall through to WebAssembly.compile for runtimes with partial streaming support.
      }
    }
    return await WebAssembly.compile(bytes);
  }

  /**
   * Load and compile a world module, returning the cached WebAssembly.Module.
   * Concurrent calls for the same id share a single fetch + compile operation.
   */
  async load(id, url) {
    const target = this.#resolveTarget(id, url);

    const cached = this.#cache.get(target.id);
    if (cached) {
      this.#touch(cached);
      this.#stats.hits += 1;
      return cached.module;
    }

    const inflight = this.#inflight.get(target.id);
    if (inflight) {
      this.#stats.hits += 1;
      return await inflight;
    }

    this.#stats.misses += 1;
    const generation = this.#generation;

    const operation = (async () => {
      const raw = await this.#fetchBytes(target.url, target.id);
      const bytes = await coerceBytes(raw);
      assertValidWasmMagic(bytes, target.id);

      const compileStartedAt = this.#now();
      const module = await this.#compileBytes(bytes);
      const compileMs = Math.max(0, this.#now() - compileStartedAt);

      if (generation === this.#generation) {
        const entry = {
          id: target.id,
          url: target.url,
          module,
          bytes: bytes.byteLength,
          lastUsed: 0,
        };
        this.#touch(entry);
        this.#store(entry);
        this.#stats.totalBytesCompiled += bytes.byteLength;
        this.#stats.lastCompileMs = compileMs;
      }
      return module;
    })();

    this.#inflight.set(target.id, operation);
    try {
      return await operation;
    } finally {
      if (this.#inflight.get(target.id) === operation) {
        this.#inflight.delete(target.id);
      }
    }
  }

  /**
   * Synchronously instantiate a previously compiled module from the cache.
   * Returns a Promise for API symmetry with load(); no fetch or compile occurs.
   */
  async instantiate(id, imports = {}) {
    const target = this.#resolveTarget(id);
    const entry = this.#cache.get(target.id);
    if (!entry) {
      const error = new Error(`WASM module is not compiled in cache: ${target.id}`);
      error.code = 'WASM_MODULE_NOT_CACHED';
      throw error;
    }
    this.#touch(entry);
    return new WebAssembly.Instance(entry.module, imports);
  }

  /**
   * Queue modules for lower-priority idle prefetching. Items may be URL strings,
   * IDs resolvable through worldUrls/resolveUrl, or `{ id, url }` objects.
   * Returns a promise resolving to `{ total, loaded, failed }` for this call.
   */
  prefetchWorlds(worlds) {
    const items = Array.isArray(worlds) ? worlds : [worlds];
    const waiter = { remaining: 0, loaded: 0, failed: 0 };
    let promiseResolve;
    const promise = new Promise((resolve) => {
      promiseResolve = resolve;
    });

    for (const item of items) {
      let id;
      let url;
      if (typeof item === 'string') {
        id = item;
        url = undefined;
      } else if (item && typeof item === 'object') {
        id = item.id ?? item.url;
        url = item.url;
      } else {
        continue;
      }
      if (typeof id !== 'string' || id.length === 0) continue;
      const target = this.#resolveTarget(id, url);
      if (this.#cache.has(target.id) || this.#prefetchQueuedIds.has(target.id)) continue;

      this.#prefetchQueuedIds.add(target.id);
      this.#stats.prefetchQueued += 1;
      waiter.remaining += 1;

      let settled = false;
      const settle = (ok, record = true) => {
        if (settled) return;
        settled = true;
        this.#prefetchQueuedIds.delete(target.id);
        if (ok) {
          waiter.loaded += 1;
          if (record) this.#stats.prefetched += 1;
        } else {
          waiter.failed += 1;
          if (record) this.#stats.prefetchFailed += 1;
        }
        waiter.remaining -= 1;
        if (waiter.remaining === 0) {
          promiseResolve({ total: waiter.loaded + waiter.failed, loaded: waiter.loaded, failed: waiter.failed });
        }
      };

      this.#prefetchQueue.push({ id: target.id, url: target.url, settle });
    }

    if (waiter.remaining === 0) {
      promiseResolve({ total: 0, loaded: 0, failed: 0 });
      return promise;
    }

    this.#startPrefetchRunner();
    return promise;
  }

  #startPrefetchRunner() {
    if (this.#prefetchRunning) return;
    this.#prefetchRunning = true;
    this.#schedulePrefetchBatch();
  }

  #schedulePrefetchBatch() {
    if (this.#prefetchQueue.length === 0) {
      this.#prefetchRunning = false;
      return;
    }
    const generation = this.#generation;
    this.#scheduleIdle(() => {
      if (generation !== this.#generation) return;
      this.#runPrefetchBatch();
    });
  }

  #runPrefetchBatch() {
    const batch = this.#prefetchQueue.splice(0, this.#prefetchBatchSize);
    if (batch.length === 0) {
      this.#prefetchRunning = false;
      return;
    }
    this.#stats.prefetchBatches += 1;
    const generation = this.#generation;
    for (const entry of batch) this.#prefetchActive.add(entry);

    Promise.allSettled(batch.map((entry) => this.load(entry.id, entry.url))).then((results) => {
      for (const entry of batch) this.#prefetchActive.delete(entry);
      results.forEach((result, index) => {
        batch[index].settle(result.status === 'fulfilled');
      });
      if (generation !== this.#generation) return;
      if (this.#prefetchQueue.length > 0) {
        this.#schedulePrefetchBatch();
      } else {
        this.#prefetchRunning = false;
      }
    });
  }

  getStats() {
    return {
      compiledCount: this.#cache.size,
      inflightCount: this.#inflight.size,
      hits: this.#stats.hits,
      misses: this.#stats.misses,
      totalBytesCompiled: this.#stats.totalBytesCompiled,
      lastCompileMs: this.#stats.lastCompileMs,
      evictions: this.#stats.evictions,
      prefetchQueued: this.#stats.prefetchQueued,
      prefetchBatches: this.#stats.prefetchBatches,
      prefetched: this.#stats.prefetched,
      prefetchFailed: this.#stats.prefetchFailed,
    };
  }

  /**
   * Drop all compiled modules, queued prefetches, and reset stats. In-flight
   * loads already started will still resolve to their caller but will not be
   * inserted into the cleared cache.
   */
  clear() {
    this.#generation += 1;
    this.#cache.clear();
    this.#inflight.clear();
    const pending = this.#prefetchQueue.splice(0);
    const active = Array.from(this.#prefetchActive);
    this.#prefetchActive.clear();
    this.#prefetchQueuedIds.clear();
    this.#prefetchRunning = false;
    for (const entry of pending) entry.settle(false, false);
    for (const entry of active) entry.settle(false, false);
    this.#accessClock = 0;
    this.#stats = {
      hits: 0,
      misses: 0,
      totalBytesCompiled: 0,
      lastCompileMs: 0,
      evictions: 0,
      prefetchQueued: 0,
      prefetchBatches: 0,
      prefetched: 0,
      prefetchFailed: 0,
    };
  }
}

export default WasmModuleCache;
