// Blood Aura — PWA manifest & offline Service Worker test suite.
// Validates the web app manifest, statically checks sw.js, and simulates the
// full Service Worker lifecycle with mocked self / caches / fetch.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const SITE = join(ROOT, 'site');
const ORIGIN = 'https://blood-aura.test';
const BASE = `${ORIGIN}/`;
const SW_PATH = join(SITE, 'sw.js');
const SW_SOURCE = readFileSync(SW_PATH, 'utf8');
const MANIFEST_PATH = join(SITE, 'manifest.webmanifest');

const WASM_FILES = [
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

const abs = (rel) => new URL(rel, BASE).href;

class MockResponse {
  constructor(body, init = {}) {
    this.body = body;
    this.status = init.status ?? 200;
    this.statusText = init.statusText ?? 'OK';
    this.ok = this.status >= 200 && this.status < 300;
    this.headers = new Headers(init.headers);
    this.type = init.type ?? 'basic';
    this._cloned = false;
  }
  clone() {
    const copy = new MockResponse(this.body, {
      status: this.status,
      statusText: this.statusText,
      headers: this.headers,
      type: this.type,
    });
    copy._cloned = true;
    return copy;
  }
  text() {
    return Promise.resolve(String(this.body ?? ''));
  }
}

function keyFor(input) {
  const raw = typeof input === 'string' ? input : input.url;
  return new URL(raw, BASE).href;
}

function createMockCaches(initial = {}) {
  const stores = new Map();
  for (const [name, entries] of Object.entries(initial)) {
    const map = new Map();
    for (const [url, response] of entries) map.set(keyFor(url), response);
    stores.set(name, map);
  }
  const opened = [];
  return {
    stores,
    opened,
    async open(name) {
      opened.push(name);
      if (!stores.has(name)) stores.set(name, new Map());
      const map = stores.get(name);
      return {
        async match(request, opts = {}) {
          const direct = map.get(keyFor(request));
          if (direct) return direct.clone();
          if (opts && opts.ignoreSearch) {
            const target = new URL(keyFor(request));
            target.search = '';
            for (const [k, v] of map.entries()) {
              const ku = new URL(k);
              ku.search = '';
              if (ku.href === target.href) return v.clone();
            }
          }
          return undefined;
        },
        async put(request, response) {
          map.set(keyFor(request), response.clone ? response.clone() : response);
        },
        async add(request) {
          map.set(keyFor(request), new MockResponse('added'));
        },
        async keys() {
          return [...map.keys()];
        },
        async delete(request) {
          return map.delete(keyFor(request));
        }
      };
    },
    async keys() {
      return [...stores.keys()];
    },
    async delete(name) {
      return stores.delete(name);
    },
    async match(request, opts) {
      for (const map of stores.values()) {
        const hit = map.get(keyFor(request));
        if (hit) return hit.clone();
        if (opts && opts.ignoreSearch) {
          const target = new URL(keyFor(request));
          target.search = '';
          for (const [k, v] of map.entries()) {
            const ku = new URL(k);
            ku.search = '';
            if (ku.href === target.href) return v.clone();
          }
        }
      }
      return undefined;
    },
    async has(name) {
      return stores.has(name);
    }
  };
}

function createSw({ caches, fetchImpl, scope = BASE } = {}) {
  const listeners = new Map();
  const skipped = [];
  let claimCount = 0;
  const self = {
    location: new URL('sw.js', scope),
    registration: { scope },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    skipWaiting() {
      skipped.push(true);
      return Promise.resolve();
    },
    clients: {
      claim() {
        claimCount += 1;
        return Promise.resolve();
      }
    }
  };
  self.self = self;
  const mockCaches = caches ?? createMockCaches();
  const fetchCalls = [];
  const mockFetch = async (input, init) => {
    const url = keyFor(input);
    fetchCalls.push({ url, init });
    if (fetchImpl) return fetchImpl(url, input, init, fetchCalls);
    return new MockResponse(`fresh:${url}`);
  };
  const sandbox = {
    self,
    caches: mockCaches,
    fetch: mockFetch,
    Response: MockResponse,
    URL,
    Promise,
    console,
    setTimeout,
    clearTimeout,
  };
  vm.createContext(sandbox);
  vm.runInContext(SW_SOURCE, sandbox, { filename: 'site/sw.js' });
  const api = self.__BLOOD_AURA_SW__;
  return { api, self, listeners, mockCaches, fetchCalls, skipped, getClaimCount: () => claimCount, sandbox };
}

function dispatch(sw, type, event = {}) {
  const handlers = sw.listeners.get(type) ?? [];
  const waits = [];
  let responded = null;
  const fullEvent = {
    ...event,
    waitUntil(p) {
      waits.push(p);
      return p;
    },
    respondWith(p) {
      responded = p;
      return p;
    },
  };
  for (const fn of handlers) fn(fullEvent);
  return {
    event: fullEvent,
    waits,
    get responded() {
      return responded;
    },
    async settle() {
      await Promise.all(waits);
      if (responded) return responded;
      return null;
    }
  };
}

test('manifest.webmanifest is valid JSON with required PWA fields', () => {
  const raw = readFileSync(MANIFEST_PATH, 'utf8');
  const manifest = JSON.parse(raw);
  assert.equal(manifest.name, 'Blood Aura — Android XR Spatial OS');
  assert.equal(manifest.short_name, 'Blood Aura');
  assert.equal(manifest.start_url, './index.html');
  assert.equal(manifest.scope, './');
  assert.equal(manifest.display, 'standalone');
  assert.equal(manifest.background_color, '#04060b');
  assert.equal(manifest.theme_color, '#dc2626');
  assert.equal(manifest.orientation, 'any');
  assert.deepEqual(manifest.categories, ['productivity', 'games', 'entertainment', 'utilities']);
  assert.ok(Array.isArray(manifest.icons) && manifest.icons.length >= 2);
  const purposes = manifest.icons.map((i) => i.purpose);
  assert.ok(purposes.includes('any'));
  assert.ok(purposes.includes('maskable'));
  for (const icon of manifest.icons) {
    assert.equal(icon.src, './assets/icon.svg');
    assert.equal(icon.type, 'image/svg+xml');
    assert.ok(existsSync(join(SITE, icon.src)), `icon must exist: ${icon.src}`);
  }
});

test('manifest shortcuts cover arcade, remote, and docs pages', () => {
  const manifest = JSON.parse(readFileSync(MANIFEST_PATH, 'utf8'));
  assert.ok(Array.isArray(manifest.shortcuts));
  const byUrl = new Map(manifest.shortcuts.map((s) => [s.url, s]));
  assert.ok(byUrl.has('./arcade.html'), 'arcade shortcut missing');
  assert.ok(byUrl.has('./remote.html'), 'remote shortcut missing');
  assert.ok(byUrl.has('./docs.html'), 'docs shortcut missing');
  assert.match(byUrl.get('./arcade.html').name, /12-World XR Arcade/i);
  assert.match(byUrl.get('./remote.html').name, /Compute Puck LAN Remote/i);
  assert.match(byUrl.get('./docs.html').name, /Architecture Docs/i);
  for (const shortcut of manifest.shortcuts) {
    assert.ok(shortcut.name && shortcut.url);
    if (shortcut.icons) {
      for (const icon of shortcut.icons) {
        assert.ok(existsSync(join(SITE, icon.src)), `shortcut icon must exist: ${icon.src}`);
      }
    }
  }
});

test('sw.js passes node --check syntax validation', () => {
  assert.doesNotThrow(() => {
    execFileSync(process.execPath, ['--check', SW_PATH], { stdio: 'pipe' });
  });
});

test('sw.js exposes expected constants and precaches all 12 WASM XR worlds', () => {
  const sw = createSw();
  const { api } = sw;
  assert.equal(api.CACHE_VERSION, 'blood-aura-v1.1.0');
  assert.equal(api.SHELL_CACHE, 'blood-aura-v1.1.0-shell');
  assert.equal(api.WASM_CACHE, 'blood-aura-v1.1.0-wasm');

  for (const wasm of WASM_FILES) {
    assert.ok(api.PRECACHE_URLS.includes(wasm), `PRECACHE_URLS missing ${wasm}`);
    assert.ok(api.WASM_URLS.includes(wasm), `WASM_URLS missing ${wasm}`);
  }
  assert.equal(api.WASM_URLS.length, 12);

  const mustPrecache = [
    './',
    './index.html',
    './arcade.html',
    './docs.html',
    './remote.html',
    './assets/icon.svg',
    './assets/aura_commands.json',
    './manifest.webmanifest',
  ];
  for (const url of mustPrecache) {
    assert.ok(api.PRECACHE_URLS.includes(url), `PRECACHE_URLS missing ${url}`);
  }
  assert.ok(api.PRECACHE_URLS.some((u) => u.endsWith('.css')), 'expected core CSS in precache');
  assert.ok(api.PRECACHE_URLS.some((u) => u.endsWith('.js')), 'expected core JS in precache');
});

test('sw.js has no static import statements and avoids false-positive module specifiers', () => {
  assert.doesNotMatch(SW_SOURCE, /^\s*import\s+/m);
  assert.doesNotMatch(SW_SOURCE, /^\s*export\s+/m);
  assert.doesNotMatch(SW_SOURCE, /\bfrom\s+['"]\./);
  // Guarded registration so Node evaluation stays clean.
  assert.match(SW_SOURCE, /typeof self !== 'undefined'/);
});

test('install precaches shell and all WASM binaries while tolerating missing optional pages', async () => {
  const optionalMissing = new Set([abs('./arcade.html'), abs('./docs.html'), abs('./remote.html')]);
  const sw = createSw({
    fetchImpl: async (url) => {
      if (optionalMissing.has(url)) return new MockResponse('missing', { status: 404, statusText: 'Not Found' });
      return new MockResponse(`asset:${url}`);
    }
  });
  const pending = sw.api.install({});
  const summary = await pending;
  assert.equal(summary.failed.length, 3);

  const shell = sw.mockCaches.stores.get(sw.api.SHELL_CACHE);
  const wasm = sw.mockCaches.stores.get(sw.api.WASM_CACHE);
  assert.ok(shell, 'shell cache should be created');
  assert.ok(wasm, 'wasm cache should be created');
  assert.ok(shell.has(abs('./index.html')), 'index.html should be precached');
  assert.ok(shell.has(abs('./assets/icon.svg')), 'icon should be precached');
  assert.ok(shell.has(abs('./assets/aura_commands.json')), 'commands should be precached');
  assert.equal(wasm.size, 13, 'the twelve worlds and the headset menu should be cached');
  for (const rel of WASM_FILES) {
    assert.ok(wasm.has(abs(rel)), `wasm cache missing ${rel}`);
  }
  assert.equal(sw.skipped.length, 1, 'install should call skipWaiting');
});

test('install event via addEventListener works and waits for precache', async () => {
  const sw = createSw();
  const d = dispatch(sw, 'install');
  assert.ok(d.waits.length >= 1);
  await d.settle();
  assert.ok(sw.mockCaches.stores.get(sw.api.SHELL_CACHE).has(abs('./index.html')));
});

test('activate purges stale blood-aura caches and claims clients', async () => {
  const caches = createMockCaches({
    'blood-aura-v0.9.0-shell': [[abs('./index.html'), new MockResponse('old')]],
    'blood-aura-v0.9.0-wasm': [[abs(WASM_FILES[0]), new MockResponse('old')]],
    'blood-aura-v1.1.0-shell': [[abs('./index.html'), new MockResponse('new')]],
    'blood-aura-v1.1.0-wasm': [[abs(WASM_FILES[0]), new MockResponse('new')]],
    'unrelated-cache': [[abs('./other'), new MockResponse('keep')]]
  });
  const sw = createSw({ caches });
  const deleted = await sw.api.activate({});
  assert.deepEqual(Array.from(deleted).sort(), ['blood-aura-v0.9.0-shell', 'blood-aura-v0.9.0-wasm']);
  assert.ok(!caches.stores.has('blood-aura-v0.9.0-shell'));
  assert.ok(!caches.stores.has('blood-aura-v0.9.0-wasm'));
  assert.ok(caches.stores.has('blood-aura-v1.1.0-shell'));
  assert.ok(caches.stores.has('blood-aura-v1.1.0-wasm'));
  assert.ok(caches.stores.has('unrelated-cache'), 'non blood-aura caches must be preserved');
  assert.equal(sw.getClaimCount(), 1, 'clients.claim should be invoked');
});

test('fetch: same-origin WASM is cache-first with background revalidation', async () => {
  const wasmUrl = abs('./xr/aura-solar.wasm');
  const cachedResponse = new MockResponse('wasm-v1', {
    headers: { 'Content-Type': 'application/wasm' }
  });
  const caches = createMockCaches({
    'blood-aura-v1.1.0-wasm': [[wasmUrl, cachedResponse]]
  });
  let releaseFresh;
  const freshGate = new Promise((r) => { releaseFresh = r; });
  const sw = createSw({
    caches,
    fetchImpl: async (url) => {
      await freshGate;
      return new MockResponse('wasm-v2', { headers: { 'Content-Type': 'application/wasm' } });
    }
  });
  const request = { url: wasmUrl, method: 'GET', mode: 'cors' };
  const d = dispatch(sw, 'fetch', { request });
  assert.ok(d.responded, 'WASM fetch should be intercepted');
  const response = await d.responded;
  assert.equal(await response.text(), 'wasm-v1', 'cached binary returned immediately');

  // Background revalidation completes and updates cache.
  releaseFresh();
  await Promise.all(d.waits);
  const updated = await caches.open(sw.api.WASM_CACHE).then((c) => c.match(wasmUrl));
  assert.equal(await updated.text(), 'wasm-v2');
});

test('fetch: uncached WASM is fetched and stored; failed network falls back gracefully', async () => {
  const wasmUrl = abs('./xr/aura-zen.wasm');
  const sw = createSw();
  const request = { url: wasmUrl, method: 'GET', mode: 'cors' };
  const online = dispatch(sw, 'fetch', { request });
  const res = await online.responded;
  assert.equal(await res.text(), `fresh:${wasmUrl}`);
  assert.ok(sw.mockCaches.stores.get(sw.api.WASM_CACHE).has(wasmUrl));

  const offlineUrl = abs('./xr/aura-beats.wasm');
  const offlineSw = createSw({
    fetchImpl: async () => { throw new Error('offline'); }
  });
  const offline = dispatch(offlineSw, 'fetch', { request: { url: offlineUrl, method: 'GET', mode: 'cors' } });
  const offlineRes = await offline.responded;
  assert.equal(offlineRes.status, 503);
  assert.equal(offlineRes.ok, false);
});

test('fetch: navigation is network-first, caches response, and falls back to index.html offline', async () => {
  const sw = createSw();
  const request = { url: abs('./arcade.html'), method: 'GET', mode: 'navigate' };
  const online = dispatch(sw, 'fetch', { request });
  assert.ok(online.responded);
  const onlineRes = await online.responded;
  assert.equal(await onlineRes.text(), `fresh:${abs('./arcade.html')}`);
  await Promise.all(online.waits);
  assert.ok(sw.mockCaches.stores.get(sw.api.SHELL_CACHE).has(abs('./arcade.html')));

  // Offline navigation to an uncached deep route falls back to cached index.html.
  const caches = createMockCaches({
    'blood-aura-v1.1.0-shell': [[abs('./index.html'), new MockResponse('<html>shell</html>')]]
  });
  const offlineSw = createSw({
    caches,
    fetchImpl: async () => { throw new Error('network down'); }
  });
  const offline = dispatch(offlineSw, 'fetch', {
    request: { url: abs('./deep/link/route'), method: 'GET', mode: 'navigate' }
  });
  const fallback = await offline.responded;
  assert.equal(fallback.ok, true);
  assert.match(await fallback.text(), /shell/);
});

test('fetch: static CSS/JS/SVG/JSON uses stale-while-revalidate', async () => {
  const assetUrl = abs('./styles/site.css');
  const caches = createMockCaches({
    'blood-aura-v1.1.0-shell': [[assetUrl, new MockResponse('css-v1')]]
  });
  const sw = createSw({
    caches,
    fetchImpl: async (url) => new MockResponse(url === assetUrl ? 'css-v2' : `fresh:${url}`)
  });
  const d = dispatch(sw, 'fetch', {
    request: { url: assetUrl, method: 'GET', mode: 'no-cors' }
  });
  assert.ok(d.responded);
  const stale = await d.responded;
  assert.equal(await stale.text(), 'css-v1', 'stale cached asset served immediately');
  await Promise.all(d.waits);
  const refreshed = await caches.open(sw.api.SHELL_CACHE).then((c) => c.match(assetUrl));
  assert.equal(await refreshed.text(), 'css-v2', 'background revalidation updates cache');

  // Uncached static asset resolves from network when online.
  const jsUrl = abs('./js/site.js');
  const uncached = dispatch(sw, 'fetch', {
    request: { url: jsUrl, method: 'GET', mode: 'cors' }
  });
  const fresh = await uncached.responded;
  assert.equal(await fresh.text(), `fresh:${jsUrl}`);
});

test('fetch: cross-origin requests pass through untouched and are never cached', async () => {
  const sw = createSw();
  const d = dispatch(sw, 'fetch', {
    request: {
      url: 'https://cdn.example.com/third-party-tracker.js',
      method: 'GET',
      mode: 'no-cors'
    }
  });
  assert.equal(d.responded, null, 'cross-origin request must not call respondWith');
  assert.equal(sw.fetchCalls.length, 0, 'SW must not fetch cross-origin on behalf of page');
  const totalCached = [...sw.mockCaches.stores.values()].reduce((n, m) => n + m.size, 0);
  assert.equal(totalCached, 0);
});

test('fetch: non-GET requests pass through and are not intercepted', () => {
  const sw = createSw();
  const d = dispatch(sw, 'fetch', {
    request: { url: abs('./api/action'), method: 'POST', mode: 'cors' }
  });
  assert.equal(d.responded, null);
});

test('message: SKIP_WAITING, PRECACHE_ALL_WASMS, GET_CACHE_STATUS, and unknown action', async () => {
  const sw = createSw();
  const messages = [];
  const port = { postMessage: (msg) => messages.push(msg) };

  // SKIP_WAITING
  const skipWait = [];
  const skipEvent = {
    data: { action: 'SKIP_WAITING' },
    ports: [port],
    waitUntil: (p) => skipWait.push(p)
  };
  sw.api.handleMessage(skipEvent);
  assert.equal(sw.skipped.length, 1);
  assert.equal(messages.at(-1).ok, true);
  assert.equal(messages.at(-1).action, 'SKIP_WAITING');

  // PRECACHE_ALL_WASMS
  const waitTasks = [];
  sw.api.handleMessage({
    data: { action: 'PRECACHE_ALL_WASMS' },
    ports: [port],
    waitUntil: (p) => waitTasks.push(p)
  });
  await Promise.all(waitTasks);
  const wasmReply = messages.at(-1);
  assert.equal(wasmReply.ok, true);
  assert.equal(wasmReply.action, 'PRECACHE_ALL_WASMS');
  assert.equal(wasmReply.results.length, 12);
  assert.ok(wasmReply.results.every((r) => r.ok));
  assert.equal(sw.mockCaches.stores.get(sw.api.WASM_CACHE).size, 12);

  // GET_CACHE_STATUS
  sw.api.handleMessage({
    data: { action: 'GET_CACHE_STATUS' },
    ports: [port],
    waitUntil: (p) => waitTasks.push(p)
  });
  await Promise.all(waitTasks);
  const statusReply = messages.at(-1);
  assert.equal(statusReply.ok, true);
  assert.equal(statusReply.cacheVersion, 'blood-aura-v1.1.0');
  assert.equal(statusReply.shellCache, 'blood-aura-v1.1.0-shell');
  assert.equal(statusReply.wasmCache, 'blood-aura-v1.1.0-wasm');
  assert.equal(statusReply.caches['blood-aura-v1.1.0-wasm'], 12);
  assert.equal(statusReply.wasmUrls.length, 12);

  // Unknown action
  sw.api.handleMessage({ data: { action: 'DOES_NOT_EXIST' }, ports: [port] });
  const unknown = messages.at(-1);
  assert.equal(unknown.ok, false);

  // Message listener wired through self.addEventListener
  const viaListener = [];
  const listenerPort = { postMessage: (m) => viaListener.push(m) };
  for (const fn of sw.listeners.get('message') ?? []) {
    fn({ data: { action: 'SKIP_WAITING' }, ports: [listenerPort] });
  }
  assert.equal(viaListener.length, 1);
  assert.equal(viaListener[0].ok, true);
});

test('SW evaluates cleanly without browser globals and registers handlers only when available', () => {
  const sandbox = { URL, Promise, console };
  sandbox.self = sandbox;
  sandbox.Location = undefined;
  vm.createContext(sandbox);
  assert.doesNotThrow(() => vm.runInContext(SW_SOURCE, sandbox, { filename: 'site/sw.js' }));
  // No addEventListener -> no throw, api still exposed for inspection.
  assert.ok(sandbox.__BLOOD_AURA_SW__);
  assert.equal(sandbox.__BLOOD_AURA_SW__.PRECACHE_URLS.length > 9, true);
});

test('a cold install below the GitHub Pages project path serves the real pages, imports and all worlds offline', async () => {
  const scope = `${ORIGIN}/blood-aura/`;
  let offline = false;
  const sw = createSw({ scope, fetchImpl: async (url) => {
    if (offline) throw new Error('offline');
    if (!url.startsWith(scope)) return new MockResponse('outside deployment', { status: 404 });
    const file = join(SITE, url.slice(scope.length) || 'index.html');
    return new MockResponse(readFileSync(file));
  } });
  const summary = await sw.api.install({});
  assert.equal(summary.failed.length, 0, summary.failed.join(', '));
  assert.ok(sw.fetchCalls.every(({ url }) => url.startsWith(scope)));
  assert.equal(new Set(sw.fetchCalls.map(c => c.url)).size, sw.api.PRECACHE_URLS.length);
  offline = true;
  const visited = new Set();
  async function check(url, navigate = false) {
    if (visited.has(url)) return;
    visited.add(url);
    const request = { url, method: 'GET', mode: navigate ? 'navigate' : 'same-origin' };
    const dispatched = dispatch(sw, 'fetch', { request });
    const response = await dispatched.responded;
    assert.equal(response?.status, 200, url);
    await Promise.all(dispatched.waits);
    const relative = new URL(url).pathname.slice('/blood-aura/'.length) || 'index.html';
    const bytes = readFileSync(join(SITE, relative));
    assert.ok(bytes.equals(response.body), `wrong body for ${url}`);
    if (relative.endsWith('.wasm')) {
      assert.ok(WebAssembly.validate(response.body), url);
      return;
    }
    if (!/\.(?:html|js)$/.test(relative)) return;
    const text = bytes.toString();
    for (const [, poster] of text.matchAll(/poster="(\.\/media\/[^"]+\.webp)"/g)) {
      await check(new URL(poster, url).href);
    }
    // Follow local stylesheet and module entrypoints, then all static imports.
    for (const match of text.matchAll(/(?:\b(?:src|href)=|\bfrom\s+|\bimport\s+)['"](\.{1,2}\/[^'"\s]+\.(?:js|css))['"]/g)) {
      await check(new URL(match[1], url).href);
    }
  }
  for (const page of ['', 'index.html', 'arcade.html?world=aura-earth', 'docs.html', 'remote.html']) {
    await check(new URL(page, scope).href, true);
  }
  for (const rel of WASM_FILES) {
    await check(new URL(rel, scope).href);
    await check(new URL(rel.replace('./xr/', './assets/worlds/').replace('.wasm', '.webp'), scope).href);
  }
  await check(new URL('./js/world-player.js', scope).href);
  for (const file of ['host/run.js', 'host/start-worker.js', 'dist/menu.wasm', 'assets/font/atlas.png']) {
    await check(new URL('./xr/' + file, scope).href);
  }
  const fallback = await dispatch(sw, 'fetch', { request: { url: `${scope}missing`, mode: 'navigate' } }).responded;
  assert.ok(readFileSync(join(SITE, 'index.html')).equals(fallback.body));
  for (const path of ['/other/index.html', '/blood-aura-next/app.js', '/xr/aura-beats.wasm']) {
    const request = { url: ORIGIN + path, mode: 'navigate', method: 'GET' };
    assert.equal(dispatch(sw, 'fetch', { request }).responded, null, path);
  }
});

test('precache bounds concurrent downloads, reuses open caches and preserves the declared error order', async () => {
  let active = 0, peak = 0;
  const sw = createSw({ fetchImpl: async (url) => {
    peak = Math.max(peak, ++active);
    await new Promise(resolve => setTimeout(resolve, url.endsWith('arcade.html') ? 8 : 1));
    active--;
    return new MockResponse('ok', { status: /(?:arcade|docs)\.html$/.test(url) ? 404 : 200 });
  } });
  const result = await sw.api.precache();
  assert.ok(peak > 1 && peak <= 4, `observed ${peak} simultaneous downloads`);
  assert.deepEqual(Array.from(result.failed), ['./arcade.html', './docs.html']);
  assert.equal(sw.mockCaches.opened.length, 2);
  const results = await sw.api.precacheAllWasms();
  assert.deepEqual(Array.from(results, item => item.url), Array.from(sw.api.WASM_URLS));
  assert.equal(sw.mockCaches.opened.length, 3);
});

test('a full or unavailable cache cannot hide a good network response', async () => {
  for (const unavailable of [true, false]) {
    const caches = createMockCaches();
    caches.open = async () => {
      if (unavailable) throw new Error('cache disabled');
      return { match: async () => undefined, put: async () => { throw new Error('out of storage'); } };
    };
    const sw = createSw({ caches });
    for (const rel of ['./xr/blood-aura.wasm', './js/home.js', './index.html']) {
      const request = { url: abs(rel), method: 'GET', mode: rel.endsWith('.html') ? 'navigate' : 'same-origin' };
      const event = dispatch(sw, 'fetch', { request });
      assert.equal(await (await event.responded).text(), `fresh:${request.url}`);
      await Promise.all(event.waits);
    }
  }
});

test('two project paths on the same host keep separate offline caches across activation', async () => {
  const caches = createMockCaches();
  const first = createSw({ scope: BASE, caches });
  const second = createSw({ scope: BASE + 'blood-aura/', caches });
  await first.api.install({});
  await second.api.install({});
  assert.notEqual(first.api.SHELL_CACHE, second.api.SHELL_CACHE);
  assert.notEqual(first.api.WASM_CACHE, second.api.WASM_CACHE);
  await first.api.activate({});
  await second.api.activate({});
  assert.equal(caches.stores.size, 4);
  assert.equal(caches.stores.get(second.api.WASM_CACHE).size, 13);
});

test('navigation falls back to the cached page when an online refresh returns an HTTP failure', async () => {
  const pageUrl = abs('./arcade.html');
  const caches = createMockCaches({
    'blood-aura-v1.1.0-shell': [[
      pageUrl,
      new MockResponse('<html>cached arcade</html>', { headers: { 'Content-Type': 'text/html; charset=utf-8' } })
    ]]
  });
  const sw = createSw({
    caches,
    fetchImpl: async () => new MockResponse('Service Unavailable', {
      status: 503,
      statusText: 'Service Unavailable',
      headers: { 'Content-Type': 'text/plain' }
    })
  });
  const d = dispatch(sw, 'fetch', { request: { url: pageUrl, method: 'GET', mode: 'navigate' } });
  const response = await d.responded;
  assert.equal(response.status, 200);
  assert.match(await response.text(), /cached arcade/);
  await Promise.all(d.waits);
  const cached = await caches.open(sw.api.SHELL_CACHE).then((c) => c.match(pageUrl));
  assert.match(await cached.text(), /cached arcade/);
});

test('an HTML error page returned for WASM cannot poison the cached binary', async () => {
  const wasmUrl = abs('./xr/aura-solar.wasm');
  const caches = createMockCaches({
    'blood-aura-v1.1.0-wasm': [[
      wasmUrl,
      new MockResponse('wasm-v1', { headers: { 'Content-Type': 'application/wasm' } })
    ]]
  });
  const sw = createSw({
    caches,
    fetchImpl: async () => new MockResponse('<html>not found</html>', {
      status: 200,
      headers: { 'Content-Type': 'text/html' }
    })
  });
  const d = dispatch(sw, 'fetch', {
    request: { url: wasmUrl, method: 'GET', mode: 'cors' }
  });
  const response = await d.responded;
  assert.equal(await response.text(), 'wasm-v1');
  await Promise.all(d.waits);
  const cached = await caches.open(sw.api.WASM_CACHE).then((c) => c.match(wasmUrl));
  assert.equal(await cached.text(), 'wasm-v1');
});

test('an invalid revalidation response cannot replace a cached script', async () => {
  const jsUrl = abs('./js/home.js');
  const caches = createMockCaches({
    'blood-aura-v1.1.0-shell': [[
      jsUrl,
      new MockResponse('good-script', { headers: { 'Content-Type': 'application/javascript' } })
    ]]
  });
  const sw = createSw({
    caches,
    fetchImpl: async () => new MockResponse('<html>error</html>', {
      status: 200,
      headers: { 'Content-Type': 'text/html' }
    })
  });
  const d = dispatch(sw, 'fetch', {
    request: { url: jsUrl, method: 'GET', mode: 'same-origin' }
  });
  const response = await d.responded;
  assert.equal(await response.text(), 'good-script');
  await Promise.all(d.waits);
  const cached = await caches.open(sw.api.SHELL_CACHE).then((c) => c.match(jsUrl));
  assert.equal(await cached.text(), 'good-script');
});

test('precache preserves a good cached entry when an install refresh returns an invalid response', async () => {
  const jsUrl = abs('./js/home.js');
  const caches = createMockCaches({
    'blood-aura-v1.1.0-shell': [[
      jsUrl,
      new MockResponse('good-script', { headers: { 'Content-Type': 'application/javascript' } })
    ]]
  });
  const sw = createSw({
    caches,
    fetchImpl: async (url) => url === jsUrl
      ? new MockResponse('<html>error</html>', { status: 200, headers: { 'Content-Type': 'text/html' } })
      : new MockResponse('ok')
  });
  const summary = await sw.api.precache();
  assert.ok(summary.failed.includes('./js/home.js'));
  const cached = await caches.open(sw.api.SHELL_CACHE).then((c) => c.match(jsUrl));
  assert.equal(await cached.text(), 'good-script');
});

test('a captive-portal redirect cannot replace the cached navigation page', async () => {
  const pageUrl = abs('./arcade.html');
  const caches = createMockCaches({
    'blood-aura-v1.1.0-shell': [[
      pageUrl,
      new MockResponse('<html>cached arcade</html>', { headers: { 'Content-Type': 'text/html; charset=utf-8' } })
    ]]
  });
  const sw = createSw({
    caches,
    fetchImpl: async () => {
      const portal = new MockResponse('<html>captive portal login</html>', {
        status: 200,
        headers: { 'Content-Type': 'text/html' }
      });
      portal.redirected = true;
      portal.url = 'https://portal.example/login';
      return portal;
    }
  });
  const d = dispatch(sw, 'fetch', { request: { url: pageUrl, method: 'GET', mode: 'navigate' } });
  const response = await d.responded;
  assert.match(await response.text(), /cached arcade/);
  await Promise.all(d.waits);
  const cached = await caches.open(sw.api.SHELL_CACHE).then((c) => c.match(pageUrl));
  assert.match(await cached.text(), /cached arcade/);
});

test('a non-HTML 200 navigation response cannot poison the cached page', async () => {
  const pageUrl = abs('./arcade.html');
  const caches = createMockCaches({
    'blood-aura-v1.1.0-shell': [[
      pageUrl,
      new MockResponse('<html>cached arcade</html>', { headers: { 'Content-Type': 'text/html; charset=utf-8' } })
    ]]
  });
  const sw = createSw({
    caches,
    fetchImpl: async () => new MockResponse('Bad Gateway', {
      status: 200,
      headers: { 'Content-Type': 'text/plain; charset=utf-8' }
    })
  });
  const d = dispatch(sw, 'fetch', { request: { url: pageUrl, method: 'GET', mode: 'navigate' } });
  const response = await d.responded;
  assert.match(await response.text(), /cached arcade/);
  await Promise.all(d.waits);
  const cached = await caches.open(sw.api.SHELL_CACHE).then((c) => c.match(pageUrl));
  assert.match(await cached.text(), /cached arcade/);
});

test('a live missing page stays a 404 even when the home page is cached', async () => {
  const caches = createMockCaches({
    'blood-aura-v1.1.0-shell': [[abs('./index.html'), new MockResponse('home')]],
  });
  const sw = createSw({
    caches, fetchImpl: async () => new MockResponse('missing', { status: 404 }),
  });
  const request = { url: abs('./missing.html'), method: 'GET', mode: 'navigate' };
  const response = await dispatch(sw, 'fetch', { request }).responded;
  assert.equal(response.status, 404);
  assert.equal(await response.text(), 'missing');
});

test('a no-store response can be displayed without being saved for offline use', async () => {
  const url = abs('./docs.html');
  const caches = createMockCaches({
    'blood-aura-v1.1.0-shell': [[url, new MockResponse('offline copy')]],
  });
  const sw = createSw({
    caches, fetchImpl: async () => new MockResponse('online copy', {
      headers: { 'Content-Type': 'text/html', 'Cache-Control': 'private, no-store' },
    }),
  });
  const d = dispatch(sw, 'fetch', { request: { url, method: 'GET', mode: 'navigate' } });
  assert.equal(await (await d.responded).text(), 'online copy');
  await Promise.all(d.waits);
  const cached = await (await caches.open(sw.api.SHELL_CACHE)).match(url);
  assert.equal(await cached.text(), 'offline copy');
});

test('a script cached as HTML by an older worker is repaired on the first online request', async () => {
  const url = abs('./js/simulator.js');
  const caches = createMockCaches({
    'blood-aura-v1.1.0-shell': [[url, new MockResponse('login', { headers: { 'Content-Type': 'text/html' } })]],
  });
  const sw = createSw({
    caches,
    fetchImpl: async () => new MockResponse('fixed', { headers: { 'Content-Type': 'text/javascript' } }),
  });
  const d = dispatch(sw, 'fetch', { request: { url, method: 'GET', mode: 'same-origin' } });
  assert.equal(await (await d.responded).text(), 'fixed');
  await Promise.all(d.waits);
  const shell = await caches.open(sw.api.SHELL_CACHE);
  const repaired = await shell.match(url);
  assert.equal(await repaired.text(), 'fixed');
});

test('offline startup ignores unusable old entries and uses valid same-scope fallbacks', async () => {
  const wasm = abs(WASM_FILES[0]);
  const page = abs('./arcade.html');
  const caches = createMockCaches({
    'blood-aura-v1.1.0-wasm': [[wasm, new MockResponse('error', { headers: { 'Content-Type': 'text/html' } })]],
    'blood-aura-v1.1.0-shell': [
      [wasm, new MockResponse('binary', { headers: { 'Content-Type': 'application/wasm' } })],
      [page, new MockResponse('stale', { headers: { 'Content-Type': 'text/html', 'Cache-Control': 'no-store' } })],
      [abs('./index.html'), new MockResponse('home', { headers: { 'Content-Type': 'text/html' } })],
    ],
  });
  const sw = createSw({ caches, fetchImpl: async () => { throw new Error('offline'); } });
  for (const [url, mode, expected] of [[wasm, 'same-origin', 'binary'], [page, 'navigate', 'home']]) {
    const d = dispatch(sw, 'fetch', { request: { url, method: 'GET', mode } });
    assert.equal(await (await d.responded).text(), expected);
    await Promise.all(d.waits);
  }
});
