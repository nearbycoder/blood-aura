/*
 * Blood Aura offline-first Service Worker.
 * Caches the marketing showcase, interactive labs, and all twelve compiled
 * Blood 0.0.25 WASM XR worlds. Zero dependencies; safe to evaluate in Node
 * with mocked globals for lifecycle and strategy testing.
 */

const RELEASE = 'v1.1.0';
const CACHE_VERSION = `blood-aura-${RELEASE}`;
// Cache Storage belongs to the entire origin. A Pages project must not evict a sibling's data.
const scope = getScope();
const BASE_URL = new URL('./', scope.registration?.scope || scope.location?.href || 'https://blood-aura.local/');
const CACHE_PREFIX = BASE_URL.pathname === '/' ? 'blood-aura-' : `blood-aura@${BASE_URL.pathname}:`;
const CACHE_NAME = CACHE_PREFIX + RELEASE;
const SHELL_CACHE = `${CACHE_NAME}-shell`;
const WASM_CACHE = `${CACHE_NAME}-wasm`;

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
  './assets/site-stats.json',
  './media/demo-manifest.json',
  './media/posters/01-hero-spatial-stage.webp',
  './media/posters/03-mode-imax-cinema.webp',
  './media/posters/04-mode-hyper-gaming.webp',
  './media/posters/07-voice-console-24-cmds.webp',
  './media/posters/30-multimonitor-5screen.webp',
  './media/posters/33-travel-3dof-horizon.webp',
  './media/posters/19-wasm-aura-tabletop.webp',
  './media/posters/06-electrochromic-optics.webp',
  './media/blood-aura-demo-reel-poster.webp',
  './xr/dist/menu.wasm',
  './xr/assets/font/atlas.png',
  // The 3D host imports these in the window and in its module worker.
  ...[
    'run', 'abi', 'ahead', 'core', 'menu', 'modules', 'places', 'navigate', 'room', 'wait',
    'settings', 'start', 'start-worker', 'title', 'overlay', 'noise', 'flat/controls',
    'assets/index', 'assets/fetch', 'assets/ktx2',
    'audio/audio', 'audio/dsp', 'audio/ear', 'audio/mixer', 'audio/render', 'audio/sounds',
    'gl/renderer', 'gl/meshes', 'gl/programs', 'gl/shaders', 'gl/surfaces', 'gl/targets',
    'gl/textures', 'gl/timer', 'gl/gore', 'xr/adapt', 'xr/input', 'xr/session', 'xr/depth', 'xr/profiles',
  ].map(name => `./xr/host/${name}.js`),
  ...WASM_URLS.map(url => url.replace('./xr/', './assets/worlds/').replace('.wasm', '.webp')),
  ...[
    'tokens', 'base', 'site', 'home', 'simulator', 'redesign', 'labs-hub', 'architecture-explorer',
    'experience-demos', 'gesture-lab', 'showcase-extras', 'voice-studio',
  ].map(name => `./styles/${name}.css`),
  // Include each entrypoint and its imports. Individual labs are cached when visited.
  ...[
    'site', 'home', 'simulator', 'world-player', 'renderer', 'renderer-perf', 'world', 'protocol-data', 'voice-parser',
    'voice-console', 'spatial-audio', 'live-wasm-runner', 'bloodxr-arcade', 'wasm-bench-charts',
    'architecture-explorer', 'puck-companion-web', 'experience-demos', 'gesture-lab', 'voice-studio',
    'showcase-extras', 'labs-hub', 'command-palette', 'keyboard-shortcuts-overlay', 'onboarding-tour',
    'feature-atlas',
  ].map(name => `./js/${name}.js`),
];

const PRECACHE_URLS = [...SHELL_URLS, ...WASM_URLS];

const STATIC_ASSET_RE = /\.(?:css|js|mjs|svg|json|png|jpe?g|webp|gif|woff2?|ttf|ico|txt|md)(?:$|[?#])/i;

function getScope() {
  const g = typeof self !== 'undefined' ? self : globalThis;
  return g;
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
  return new URL(url, BASE_URL);
}

function isWasmRequest(url) {
  return /\.wasm$/i.test(url.pathname);
}

async function openCache(name) {
  try {
    return await getCaches().open(name);
  } catch {
    return null;
  }
}

async function match(cache, request, options) {
  try {
    return await cache?.match(request, options);
  } catch {
    return undefined;
  }
}

async function store(cache, request, response) {
  if (!cache || !response?.ok || response.status === 206) return false;
  try {
    await cache.put(request, response);
    return true;
  } catch {
    // Storage can be disabled or full. The page can still use the network response.
    return false;
  }
}

async function download(urls, shell, wasm) {
  const results = new Array(urls.length);
  let next = 0;
  async function worker() {
    while (next < urls.length) {
      const index = next++;
      const url = urls[index];
      const absolute = resolveUrl(url).href;
      const cache = url.endsWith('.wasm') ? wasm : shell;
      let ok = false;
      if (cache) {
        try {
          // Only the cache consumes this response. Cloning it here would buffer a second copy.
          const response = await getFetch()(absolute, { cache: 'no-cache', priority: 'low' });
          ok = await store(cache, absolute, response);
        } catch {
          // Keep going if a route is unavailable. The next online visit can fill the gap.
        }
      }
      results[index] = { url, ok };
    }
  }
  await Promise.all(Array.from({ length: Math.min(4, urls.length) }, worker));
  return results;
}

async function precache() {
  const [shell, wasm] = await Promise.all([openCache(SHELL_CACHE), openCache(WASM_CACHE)]);
  const results = await download(PRECACHE_URLS, shell, wasm);
  const failed = results.filter(item => !item.ok).map(item => item.url);
  return { cached: results.length - failed.length, failed };
}

async function precacheAllWasms() {
  return download(WASM_URLS, null, await openCache(WASM_CACHE));
}

function offline(message) {
  return new Response(message, {
    status: 503,
    statusText: 'Service Unavailable',
    headers: { 'Content-Type': 'text/plain; charset=utf-8' },
  });
}

async function cachedAsset(request, event, isWasm) {
  const cache = await openCache(isWasm ? WASM_CACHE : SHELL_CACHE);
  const cached = await match(cache, request);
  const network = (async () => {
    try {
      const fresh = await getFetch()(request, isWasm ? { cache: 'no-cache' } : undefined);
      if (fresh.ok && cache) {
        if (cached) await store(cache, request, fresh);
        else {
          const writing = store(cache, request, fresh.clone());
          if (event?.waitUntil) event.waitUntil(writing);
          else await writing;
        }
      }
      return fresh;
    } catch {
      return null;
    }
  })();
  if (cached) {
    event?.waitUntil?.(network);
    return cached;
  }
  const fresh = await network;
  if (fresh) return fresh;
  if (isWasm) {
    const fallback = await match(await openCache(SHELL_CACHE), request);
    if (fallback) return fallback;
  }
  return offline(isWasm ? 'WASM asset unavailable offline' : 'Asset unavailable offline');
}

function cacheFirstWasm(request, event) {
  return cachedAsset(request, event, true);
}

function staleWhileRevalidate(request, event) {
  return cachedAsset(request, event, false);
}

async function networkFirstNavigation(request, event) {
  const cache = openCache(SHELL_CACHE);
  try {
    const response = await getFetch()(request);
    if (response.ok) {
      const writing = store(await cache, request, response.clone());
      if (event?.waitUntil) event.waitUntil(writing);
      else await writing;
    }
    return response;
  } catch {
    const shell = await cache;
    return await match(shell, request, { ignoreSearch: true }) ||
      await match(shell, resolveUrl('./index.html').href) ||
      await match(shell, BASE_URL.href) || offline('Offline');
  }
}

function handleFetch(event) {
  const request = event.request;
  if (!request || (request.method && request.method !== 'GET')) return;

  let url;
  try {
    url = resolveUrl(request.url || request);
  } catch {
    return;
  }

  // A controlled page can also request assets belonging to other sites on the same origin.
  if (url.origin !== BASE_URL.origin || !url.pathname.startsWith(BASE_URL.pathname)) return;

  if (isWasmRequest(url)) {
    event.respondWith(cacheFirstWasm(request, event));
    return;
  }

  if (request.mode === 'navigate') {
    event.respondWith(networkFirstNavigation(request, event));
    return;
  }

  if (STATIC_ASSET_RE.test(url.pathname) || url.pathname === BASE_URL.pathname || url.pathname.endsWith('.webmanifest')) {
    event.respondWith(staleWhileRevalidate(request, event));
    return;
  }
}

async function cacheStatus() {
  const caches = getCaches();
  const names = (await caches.keys()).filter((name) => name.startsWith(CACHE_PREFIX));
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
    if (typeof g.skipWaiting === 'function') {
      const pending = g.skipWaiting();
      event.waitUntil?.(pending);
    }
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
  const task = precache().then(async (summary) => {
    const g = getScope();
    if (typeof g.skipWaiting === 'function') await g.skipWaiting();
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
      if (name.startsWith(CACHE_PREFIX) && !keep.has(name)) {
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

scope.__BLOOD_AURA_SW__ = api;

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
