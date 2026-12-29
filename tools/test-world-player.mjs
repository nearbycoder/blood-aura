// Exercise the deployed subdirectory, real service worker, voice UI, and all 12 3D worlds.
// Requires Node 22+ and Chrome/Chromium on PATH (or CHROME_BIN). No npm dependencies.
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { CdpClient, closeChrome, launchChrome } from './capture-demo-clip.mjs';
import { createStaticServer } from './serve-site.mjs';
import { BUNDLED_XR_WORLDS } from '../site/js/protocol-data.js';

const profile = await mkdtemp(join(tmpdir(), 'aura-player-'));
const base = '/blood-aura/';
const files = createStaticServer();
let offline = false;
const server = createServer((request, response) => {
  if (offline) return response.destroy();
  if (!request.url.startsWith(base)) {
    response.writeHead(404).end();
    return;
  }
  request.url = request.url.slice(base.length - 1);
  files.emit('request', request, response);
});
let chrome;
let cdp;
const errors = [];

// This function runs in the page. Wait for actual frames instead of sleeping for a fixed duration.
async function waitUntil(predicate) {
  const deadline = performance.now() + 18000;
  while (!predicate()) {
    const status = document.querySelector('#xr-status')?.textContent;
    if (document.querySelector('#xr-dialog')?.dataset.state === 'error' || performance.now() > deadline) {
      throw new Error(`Timed out waiting for ${predicate}. Player reported ${status}`);
    }
    await new Promise((resolve) => requestAnimationFrame(resolve));
  }
}

async function inPage(fn, ...args) {
  return cdp.evalJs(`(async () => { const waitUntil = ${waitUntil}; return (${fn})(...${JSON.stringify(args)}); })()`);
}

try {
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const url = `http://127.0.0.1:${server.address().port}${base}`;
  chrome = await launchChrome({ width: 780, height: 860, userDataDir: profile });
  cdp = new CdpClient(chrome.pageWsUrl);
  await cdp.connect();
  await cdp.send('Page.enable');
  await cdp.send('Runtime.enable');
  cdp.on('Runtime.exceptionThrown', ({ exceptionDetails }) => {
    errors.push(exceptionDetails.exception?.description || exceptionDetails.text);
  });
  const load = async (destination = url) => {
    let timeout;
    const loaded = new Promise((resolve, reject) => {
      cdp.on('Page.loadEventFired', resolve);
      timeout = setTimeout(() => reject(new Error('The simulator did not load.')), 30000);
    });
    try {
      await cdp.send('Page.navigate', { url: destination });
      await loaded;
    } finally {
      clearTimeout(timeout);
    }
    if (destination === url) await inPage(() => waitUntil(() => window.__bloodAura));
  };
  await load();
  await inPage(async () => {
    await navigator.serviceWorker.ready;
    await waitUntil(() => navigator.serviceWorker.controller);
  });
  // Exercise upgrades in the browser's actual Cache Storage before disconnecting.
  await inPage(async () => {
    const names = (await caches.keys()).filter(name => name.startsWith(`blood-aura@${location.pathname}:`));
    for (const [asset, suffix] of [['./js/simulator.js', '-shell'], ['./xr/aura-zen.wasm', '-wasm']]) {
      const name = names.find(key => key.endsWith(suffix));
      if (!name) throw new Error(`Missing scoped ${suffix} cache`);
      const cache = await caches.open(name);
      const url = new URL(asset, location.href);
      const original = await cache.match(url);
      if (!original) throw new Error(`${asset} was not precached`);
      const bytes = await original.arrayBuffer();
      const matchesOriginal = async response => {
        if (!response || response.headers.get('content-type') !== original.headers.get('content-type')) return false;
        const actual = new Uint8Array(await response.arrayBuffer());
        return actual.length === bytes.byteLength && new Uint8Array(bytes).every((byte, i) => byte === actual[i]);
      };
      await cache.put(url, new Response('<html>login</html>', { headers: { 'Content-Type': 'text/html' } }));
      if (!await matchesOriginal(await fetch(url))) throw new Error(`First request for ${asset} returned stale HTML`);
      const deadline = performance.now() + 8000;
      while (!await matchesOriginal(await cache.match(url))) {
        if (performance.now() > deadline) throw new Error(`Failed to repair cached ${asset}`);
        await new Promise(resolve => requestAnimationFrame(resolve));
      }
    }
  });
  console.log('First-request recovery of stale HTML in the script and WASM caches passed.');
  offline = true;
  await cdp.send('Network.emulateNetworkConditions', { offline: true, latency: 0, downloadThroughput: 0, uploadThroughput: 0 });
  await load();
  const ids = await inPage(async () => {
    document.getElementById('voice-input').value = 'step inside Aura Synth';
    document.getElementById('voice-form').requestSubmit();
    await waitUntil(() => __bloodAura.ui.xr.player?.loadedId === 'aura-synth');
    if (__bloodAura.simStage._running) throw new Error('Background stage is still rendering');
    return Array.from(document.getElementById('xr-select').options, (o) => o.value);
  });
  assert.deepEqual(ids, BUNDLED_XR_WORLDS.map(({ id }) => id));
  for (const id of ids) {
    const result = await inPage(async (id) => {
      const player = __bloodAura.ui.xr.player;
      const select = document.getElementById('xr-select');
      select.value = id;
      select.dispatchEvent(new Event('change'));
      await waitUntil(() => player.loadedId === id);
      const app = player.host;
      if (!app) throw new Error('The 3D test needs WebGL 2');
      const start = app.frames;
      await waitUntil(() => app.frames >= start + 4);
      const gl = app.renderer.gl;
      return { id: player.loadedId, glError: gl.getError(), lost: gl.isContextLost(), error: app.error?.message || null };
    }, id);
    assert.deepEqual(result, { id, glError: 0, lost: false, error: null });
    console.log(`Offline 3D playback passed for ${id}`);
  }
  const closed = await inPage(async () => {
    document.getElementById('xr-dialog').close();
    await waitUntil(() => __bloodAura.ui.xr.state === 'canvas');
    return [__bloodAura.ui.playableWorld().id, __bloodAura.simStage._running, document.querySelectorAll('#xr-player canvas').length];
  });
  assert.deepEqual(closed, [ids.at(-1), true, 0]);
  console.log('Voice, switching, and workspace resume passed.');
  await load(url + 'arcade.html?world=aura-studio3d');
  const share = await inPage(async () => {
    const active = id => document.documentElement.dataset.world === id &&
      document.querySelector('[data-lwr-root]')?.dataset.world === id &&
      document.querySelector('[data-world-link].is-active')?.dataset.worldLink === id &&
      new URL(location.href).searchParams.get('world') === id;
    await waitUntil(() => active('aura-studio3d'));
    document.getElementById('arcade-catalog-mount').scrollIntoView();
    await waitUntil(() => document.querySelector('[data-bxr-world-id="aura-solar"]'));
    document.querySelector('[data-bxr-world-id="aura-solar"]').click();
    document.querySelector('[data-bxr-action="launch"]').click();
    await waitUntil(() => active('aura-solar') && document.activeElement?.hasAttribute('data-lwr-canvas'));
    document.querySelector('[data-lwr-world="aura-beats"]').click();
    await waitUntil(() => active('aura-beats'));
    return location.href;
  });
  assert.equal(share, url + 'arcade.html?world=aura-beats');
  const timings = await inPage(async () => {
    const mount = document.getElementById('bench-charts-mount');
    mount.scrollIntoView();
    const button = action => mount.querySelector(`[data-wbc-action="${action}"]`);
    const status = () => mount.querySelector('[data-wbc-probe-status]')?.textContent;
    await waitUntil(() => button('probe'));
    button('probe').click();
    button('cancel').click();
    await waitUntil(() => button('probe'));
    button('probe').click();
    await waitUntil(() => button('probe'));
    const result = [status(), mount.querySelector('[data-wbc-root]').dataset.wbcLive,
      mount.querySelectorAll('.wbc-table-row').length];
    button('baseline')?.click();
    return [...result, mount.querySelector('[data-wbc-root]').dataset.wbcLive];
  });
  assert.deepEqual(timings, ['Probe #1 · 12/12 worlds timed live', 'true', 12, 'false']);
  console.log('Offline WASM worker cancellation, 12-world measurement and baseline restore passed.');
  await load(share);
  await inPage(() => waitUntil(() => document.documentElement.dataset.world === 'aura-beats'));
  assert.deepEqual(errors, []);
  console.log('Offline Arcade deep link, catalog launch, player selection and reload passed.');
} finally {
  await closeChrome(chrome?.proc, cdp);
  server.close();
  server.closeAllConnections();
  await rm(profile, { recursive: true, force: true, maxRetries: 8, retryDelay: 150 });
}
