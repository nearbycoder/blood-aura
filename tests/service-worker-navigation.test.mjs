// Focused Service Worker fetch semantics: navigations to non-document assets
// (JSON, SVG, downloads) must not be replaced by the cached HTML shell, and
// partial (206) responses must never be stored as full offline assets.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';
import { BLOOD_VERSION } from '../tools/blood-workspace.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const CACHE = 'blood-aura-v' + JSON.parse(readFileSync(join(ROOT, 'package.json'), 'utf8')).version + '-blood-' + BLOOD_VERSION;
const SHELL = CACHE + '-shell';
const SW_SOURCE = readFileSync(join(ROOT, 'site', 'sw.js'), 'utf8');
const ORIGIN = 'https://blood-aura.test';
const BASE = `${ORIGIN}/`;
const abs = (rel) => new URL(rel, BASE).href;

class MockResponse {
  constructor(body, init = {}) {
    this.body = body;
    this.status = init.status ?? 200;
    this.statusText = init.statusText ?? 'OK';
    this.ok = this.status >= 200 && this.status < 300;
    this.headers = new Headers(init.headers);
    this.type = init.type ?? 'basic';
    this.url = init.url ?? '';
    this.redirected = init.redirected ?? false;
  }
  clone() {
    return new MockResponse(this.body, {
      status: this.status,
      statusText: this.statusText,
      headers: this.headers,
      type: this.type,
      url: this.url,
      redirected: this.redirected,
    });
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
    stores.set(name, new Map(entries.map(([url, response]) => [keyFor(url), response])));
  }
  return {
    stores,
    async open(name) {
      if (!stores.has(name)) stores.set(name, new Map());
      const map = stores.get(name);
      return {
        async match(request, opts = {}) {
          const direct = map.get(keyFor(request));
          if (direct) return direct.clone();
          if (opts.ignoreSearch) {
            const target = new URL(keyFor(request));
            target.search = '';
            for (const [key, value] of map.entries()) {
              const candidate = new URL(key);
              candidate.search = '';
              if (candidate.href === target.href) return value.clone();
            }
          }
          return undefined;
        },
        async put(request, response) {
          map.set(keyFor(request), response.clone());
        },
        async keys() {
          return [...map.keys()];
        },
      };
    },
    async keys() {
      return [...stores.keys()];
    },
    async delete(name) {
      return stores.delete(name);
    },
  };
}

function createSw({ caches = createMockCaches(), fetchImpl } = {}) {
  const listeners = new Map();
  const self = {
    location: new URL('sw.js', BASE),
    registration: { scope: BASE },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    skipWaiting: () => Promise.resolve(),
    clients: { claim: () => Promise.resolve() },
  };
  self.self = self;
  const fetchCalls = [];
  const sandbox = {
    self,
    caches,
    fetch: async (input, init) => {
      const url = keyFor(input);
      fetchCalls.push({ url, init });
      if (fetchImpl) return fetchImpl(url, input, init);
      return new MockResponse(`fresh:${url}`, { url });
    },
    Response: MockResponse,
    Headers,
    URL,
    Promise,
    console,
  };
  vm.createContext(sandbox);
  vm.runInContext(SW_SOURCE, sandbox, { filename: 'site/sw.js' });
  return { api: self.__BLOOD_AURA_SW__, listeners, caches, fetchCalls };
}

function dispatchFetch(sw, request) {
  const waits = [];
  let responded = null;
  const event = {
    request,
    waitUntil(p) {
      waits.push(p);
      return p;
    },
    respondWith(p) {
      responded = p;
      return p;
    },
  };
  for (const fn of sw.listeners.get('fetch') ?? []) fn(event);
  return {
    get responded() {
      return responded;
    },
    async settle() {
      const response = responded ? await responded : null;
      await Promise.all(waits);
      return response;
    },
  };
}

test('a navigation to a cached JSON asset returns and caches JSON, not the HTML shell', async () => {
  const jsonUrl = abs('./assets/aura_commands.json');
  const jsonBody = JSON.stringify({ schemaVersion: '1.0.0', tools: [] });
  const caches = createMockCaches({
    [SHELL]: [[
      abs('./index.html'),
      new MockResponse('<html>shell</html>', { headers: { 'Content-Type': 'text/html' } }),
    ]],
  });
  let online = true;
  const sw = createSw({
    caches,
    fetchImpl: async () => {
      if (!online) throw new Error('offline');
      return new MockResponse(jsonBody, { headers: { 'Content-Type': 'application/json; charset=utf-8' } });
    },
  });
  const request = { url: jsonUrl, method: 'GET', mode: 'navigate' };

  const onlineResponse = await dispatchFetch(sw, request).settle();
  assert.equal(onlineResponse.status, 200);
  assert.match(onlineResponse.headers.get('content-type') ?? '', /application\/json/);
  assert.equal(await onlineResponse.text(), jsonBody);

  online = false;
  const offlineResponse = await dispatchFetch(sw, request).settle();
  assert.equal(offlineResponse.status, 200);
  assert.match(offlineResponse.headers.get('content-type') ?? '', /application\/json/);
  assert.equal(await offlineResponse.text(), jsonBody);

  const shell = await caches.open(sw.api.SHELL_CACHE);
  assert.equal(await (await shell.match(jsonUrl))?.text(), jsonBody);
});

test('an uncached JSON navigation offline returns 503 text instead of the HTML shell', async () => {
  const caches = createMockCaches({
    [SHELL]: [[
      abs('./index.html'),
      new MockResponse('<html>shell</html>', { headers: { 'Content-Type': 'text/html' } }),
    ]],
  });
  const sw = createSw({
    caches,
    fetchImpl: async () => { throw new Error('offline'); },
  });
  const response = await dispatchFetch(sw, {
    url: abs('./assets/aura_commands.json'),
    method: 'GET',
    mode: 'navigate',
  }).settle();
  assert.equal(response.status, 503);
  assert.notEqual(await response.text(), '<html>shell</html>');
});

test('extensionless deep navigations still use network-first HTML fallback offline', async () => {
  const caches = createMockCaches({
    [SHELL]: [[
      abs('./index.html'),
      new MockResponse('<html>shell</html>', { headers: { 'Content-Type': 'text/html' } }),
    ]],
  });
  const sw = createSw({
    caches,
    fetchImpl: async () => { throw new Error('offline'); },
  });
  const response = await dispatchFetch(sw, {
    url: abs('./deep/link/route'),
    method: 'GET',
    mode: 'navigate',
  }).settle();
  assert.equal(response.status, 200);
  assert.equal(await response.text(), '<html>shell</html>');
});

test('a 206 partial response is passed through but never stored over a cached full asset', async () => {
  const assetUrl = abs('./styles/site.css');
  const caches = createMockCaches({
    [SHELL]: [[
      assetUrl,
      new MockResponse('full-css-copy', { headers: { 'Content-Type': 'text/css' } }),
    ]],
  });
  const sw = createSw({
    caches,
    fetchImpl: async () => new MockResponse('part', {
      status: 206,
      statusText: 'Partial Content',
      headers: { 'Content-Type': 'text/css', 'Content-Range': 'bytes 0-3/12' },
    }),
  });
  const response = await dispatchFetch(sw, {
    url: assetUrl,
    method: 'GET',
    mode: 'same-origin',
  }).settle();
  assert.equal(response.status, 200);
  assert.equal(await response.text(), 'full-css-copy');
  const cached = await (await caches.open(sw.api.SHELL_CACHE)).match(assetUrl);
  assert.equal(await cached.text(), 'full-css-copy');

  const partialUrl = abs('./styles/uncached.css');
  const sw2 = createSw({
    fetchImpl: async () => new MockResponse('part', {
      status: 206,
      statusText: 'Partial Content',
      headers: { 'Content-Type': 'text/css', 'Content-Range': 'bytes 0-3/12' },
    }),
  });
  const partial = await dispatchFetch(sw2, {
    url: partialUrl,
    method: 'GET',
    mode: 'same-origin',
  }).settle();
  assert.equal(partial.status, 206);
  assert.equal(await partial.text(), 'part');
  const stored = await (await sw2.caches.open(sw2.api.SHELL_CACHE)).match(partialUrl);
  assert.equal(stored, undefined);
});
