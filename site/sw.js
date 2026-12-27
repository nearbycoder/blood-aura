/*
 * Blood Aura offline-first Service Worker.
 * Caches the marketing showcase, interactive labs, and all twelve compiled
 * Blood 0.0.22 WASM XR worlds. Zero dependencies; safe to evaluate in Node
 * with mocked globals for lifecycle and strategy testing.
 */

const CACHE_VERSION = 'blood-aura-v1.1.0';
const SHELL_CACHE = `${CACHE_VERSION}-shell`;
const WASM_CACHE = `${CACHE_VERSION}-wasm`;

const WASM_URLS = [
  './xr/blood-aura.wasm',
  './xr/aura-pulse.wasm',
  './xr/aura-cinema.wasm',
  './xr/aura-zen.wasm',
  './xr/aura-solar.wasm',
  './xr/aura-beats.wasm',
  './xr/aura-whiteboard.wasm',
  './xr/aura-tabletop.wasm',
  './xr/aura-cyberdeck.wasm',
  './xr/aura-earth.wasm',
  './xr/aura-synth.wasm',
  './xr/aura-studio3d.wasm',
];

const SHELL_URLS = [
  './',
  './index.html',
  './arcade.html',
  './docs.html',
  './remote.html',
  './manifest.webmanifest',
  './assets/icon.svg',
  './assets/aura_commands.json',
  './styles/tokens.css',
  './styles/base.css',
  './styles/site.css',
  './js/protocol-data.js',
  './js/voice-parser.js',
  './js/world.js',
  './js/renderer.js',
  './js/site.js',
];

const PRECACHE_URLS = [...SHELL_URLS, ...WASM_URLS];

const STATIC_ASSET_RE = /\.(?:css|js|mjs|svg|json|png|jpe?g|webp|gif|woff2?|ttf|ico|txt|md)(?:$|[?#])/i;

function getScope() {
  const g = typeof self !== 'undefined' ? self : globalThis;
  return g;
}

function getOrigin() {
  const g = getScope();
  if (g.location && g.location.origin) return g.location.origin;
  return 'https://blood-aura.local';
}

function getCaches() {
  if (typeof self !== 'undefined' && self.caches) return self.caches;
  if (typeof globalThis !== 'undefined' && globalThis.caches) return globalThis.caches;
  return undefined;
}

function getFetch() {
  if (typeof self !== 'undefined' && typeof self.fetch === 'function') return self.fetch.bind(self);
  if (typeof globalThis !== 'undefined' && typeof globalThis.fetch === 'function') {
    return globalThis.fetch.bind(globalThis);
  }
  return null;
}

function resolveUrl(input) {
  const url = typeof input === 'string' ? input : input && input.url ? input.url : String(input);
  return new URL(url, getOrigin() + '/');
}

function isWasmRequest(url) {
  return /\.wasm(?:$|[?#])/i.test(url.pathname + url.search);
}

async function fetchAndCache(cacheName, url, requestOptions) {
  const fetchFn = getFetch();
  if (!fetchFn) throw new Error('fetch is unavailable');
  const request = typeof url === 'string' ? url : url;
  const response = await fetchFn(request, requestOptions);
  if (response && response.ok) {
    const cache = await getCaches().open(cacheName);
    await cache.put(request, response.clone());
  }
  return response;
}

async function precache() {
  const caches = getCaches();
  if (!caches) return { cached: 0, failed: [] };
  const origin = getOrigin();
  let cached = 0;
  const failed = [];

  for (const rel of PRECACHE_URLS) {
    const isWasm = /\.wasm$/i.test(rel);
    const cacheName = isWasm ? WASM_CACHE : SHELL_CACHE;
    const absolute = new URL(rel, origin + '/').href;
    try {
      const response = await getFetch()(absolute, { cache: 'reload' });
      if (!response || !response.ok) {
        failed.push(rel);
        continue;
      }
      const cache = await caches.open(cacheName);
      await cache.put(absolute, response.clone());
      cached += 1;
    } catch {
      failed.push(rel);
    }
  }
  return { cached, failed };
}

async function precacheAllWasms() {
  const caches = getCaches();
  const origin = getOrigin();
  const cache = await caches.open(WASM_CACHE);
  const results = [];
  for (const rel of WASM_URLS) {
    const absolute = new URL(rel, origin + '/').href;
    try {
      const response = await getFetch()(absolute, { cache: 'reload' });
      if (response && response.ok) {
        await cache.put(absolute, response.clone());
        results.push({ url: rel, ok: true });
      } else {
        results.push({ url: rel, ok: false });
      }
    } catch {
      results.push({ url: rel, ok: false });
    }
  }
  return results;
}

async function cacheFirstWasm(request, event) {
  const caches = getCaches();
  const cache = await caches.open(WASM_CACHE);
  const cached = await cache.match(request);
  const revalidate = async () => {
    try {
      const fresh = await getFetch()(request, { cache: 'no-cache' });
      if (fresh && fresh.ok) {
        await cache.put(request, fresh.clone());
        return fresh;
      }
    } catch {
      /* offline: keep existing cached binary */
    }
    return null;
  };

  if (cached) {
    const bg = revalidate();
    if (event && typeof event.waitUntil === 'function') event.waitUntil(bg);
    return cached;
  }

  const fresh = await revalidate();
  if (fresh) return fresh;

  const shell = await caches.open(SHELL_CACHE);
  const fallback = await shell.match(request);
  if (fallback) return fallback;

  return new Response('WASM asset unavailable offline', {
    status: 503,
    statusText: 'Service Unavailable',
    headers: { 'Content-Type': 'text/plain; charset=utf-8' },
  });
}

async function networkFirstNavigation(request, event) {
  const caches = getCaches();
  try {
    const response = await getFetch()(request);
    if (response && response.ok) {
      const cache = await caches.open(SHELL_CACHE);
      const put = cache.put(request, response.clone()).catch(() => {});
      if (event && typeof event.waitUntil === 'function') event.waitUntil(put);
    }
    return response;
  } catch {
    const cache = await caches.open(SHELL_CACHE);
    const exact = await cache.match(request, { ignoreSearch: true });
    if (exact) return exact;
    const fallback = await cache.match('./index.html');
    if (fallback) return fallback;
    const rootFallback = await cache.match('/');
    if (rootFallback) return rootFallback;
    return new Response('Offline', {
      status: 503,
      statusText: 'Service Unavailable',
      headers: { 'Content-Type': 'text/plain; charset=utf-8' },
    });
  }
}

async function staleWhileRevalidate(request, event) {
  const caches = getCaches();
  const cache = await caches.open(SHELL_CACHE);
  const cached = await cache.match(request);

  const network = (async () => {
    try {
      const response = await getFetch()(request);
      if (response && response.ok) {
        await cache.put(request, response.clone());
      }
      return response;
    } catch {
      return null;
    }
  })();

  if (cached) {
    if (event && typeof event.waitUntil === 'function') event.waitUntil(network);
    return cached;
  }

  const fresh = await network;
  if (fresh && fresh.ok) return fresh;
  if (fresh) return fresh;
  return new Response('Asset unavailable offline', {
    status: 503,
    statusText: 'Service Unavailable',
    headers: { 'Content-Type': 'text/plain; charset=utf-8' },
  });
}

function handleFetch(event) {
  const request = event.request;
  if (!request || (request.method && request.method !== 'GET')) return;

  const origin = getOrigin();
  let url;
  try {
    url = resolveUrl(request.url || request);
  } catch {
    return;
  }

  // Cross-origin requests pass straight through to the network, never cached.
  if (url.origin !== origin) return;

  if (isWasmRequest(url)) {
    event.respondWith(cacheFirstWasm(request, event));
    return;
  }

  if (request.mode === 'navigate') {
    event.respondWith(networkFirstNavigation(request, event));
    return;
  }

  const pathWithSearch = url.pathname + url.search;
  if (STATIC_ASSET_RE.test(pathWithSearch)) {
    event.respondWith(staleWhileRevalidate(request, event));
    return;
  }

  // Remaining same-origin GETs: network with cache fallback via SWR semantics.
  if (STATIC_ASSET_RE.test(url.pathname) || pathWithSearch === '/') {
    event.respondWith(staleWhileRevalidate(request, event));
  }
}

async function cacheStatus() {
  const caches = getCaches();
  const names = (await caches.keys()).filter((name) => name.startsWith('blood-aura-'));
  const counts = {};
  for (const name of names) {
    const cache = await caches.open(name);
    const keys = await cache.keys();
    counts[name] = keys.length;
  }
  return {
    cacheVersion: CACHE_VERSION,
    shellCache: SHELL_CACHE,
    wasmCache: WASM_CACHE,
    caches: counts,
    wasmUrls: [...WASM_URLS],
    precacheUrls: [...PRECACHE_URLS],
  };
}

function reply(event, payload) {
  if (event.ports && event.ports[0] && typeof event.ports[0].postMessage === 'function') {
    event.ports[0].postMessage(payload);
    return;
  }
  if (event.source && typeof event.source.postMessage === 'function') {
    event.source.postMessage(payload);
  }
}

function handleMessage(event) {
  const data = event && event.data ? event.data : {};
  const action = typeof data === 'string' ? data : data.action || data.type;
  const g = getScope();

  if (action === 'SKIP_WAITING') {
    if (typeof g.skipWaiting === 'function') g.skipWaiting();
    reply(event, { ok: true, action });
    return;
  }

  if (action === 'PRECACHE_ALL_WASMS') {
    const task = precacheAllWasms().then((results) => {
      const ok = results.every((r) => r.ok);
      reply(event, { ok, action, results });
      return results;
    });
    if (event && typeof event.waitUntil === 'function') event.waitUntil(task);
    return;
  }

  if (action === 'GET_CACHE_STATUS') {
    const task = cacheStatus().then((status) => {
      reply(event, { ok: true, action, ...status });
      return status;
    });
    if (event && typeof event.waitUntil === 'function') event.waitUntil(task);
    return;
  }

  reply(event, { ok: false, error: 'Unknown action', action: action || null });
}

function install(event) {
  const task = precache().then((summary) => {
    const g = getScope();
    if (typeof g.skipWaiting === 'function') g.skipWaiting();
    return summary;
  });
  if (event && typeof event.waitUntil === 'function') event.waitUntil(task);
  return task;
}

function activate(event) {
  const task = (async () => {
    const caches = getCaches();
    const keep = new Set([SHELL_CACHE, WASM_CACHE]);
    const names = await caches.keys();
    const deleted = [];
    for (const name of names) {
      if (name.startsWith('blood-aura-') && !keep.has(name)) {
        await caches.delete(name);
        deleted.push(name);
      }
    }
    const g = getScope();
    if (g.clients && typeof g.clients.claim === 'function') {
      await g.clients.claim();
    }
    return deleted;
  })();
  if (event && typeof event.waitUntil === 'function') event.waitUntil(task);
  return task;
}

const api = {
  CACHE_VERSION,
  SHELL_CACHE,
  WASM_CACHE,
  WASM_URLS,
  SHELL_URLS,
  PRECACHE_URLS,
  install,
  activate,
  handleFetch,
  handleMessage,
  precache,
  precacheAllWasms,
  cacheFirstWasm,
  networkFirstNavigation,
  staleWhileRevalidate,
  cacheStatus,
  isWasmRequest,
  resolveUrl,
};

const globalScope = getScope();
globalScope.__BLOOD_AURA_SW__ = api;

if (typeof self !== 'undefined' && typeof self.addEventListener === 'function') {
  self.addEventListener('install', (event) => {
    install(event);
  });
  self.addEventListener('activate', (event) => {
    activate(event);
  });
  self.addEventListener('fetch', (event) => {
    handleFetch(event);
  });
  self.addEventListener('message', (event) => {
    handleMessage(event);
  });
}
