// Exercise the deployed subdirectory, real service worker, voice UI, and all 12 3D worlds.
// Requires Node 22+ and Chrome/Chromium on PATH (or CHROME_BIN). No npm dependencies.
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { mkdtempSync, rmSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { CdpClient, launchChrome } from './capture-demo-clip.mjs';
import { createStaticServer } from './serve-site.mjs';
import { BUNDLED_XR_WORLDS } from '../site/js/protocol-data.js';

const profile = mkdtempSync(join(tmpdir(), 'aura-player-'));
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
  const load = async () => {
    let timeout;
    const loaded = new Promise((resolve, reject) => {
      cdp.on('Page.loadEventFired', resolve);
      timeout = setTimeout(() => reject(new Error('The simulator did not load.')), 30000);
    });
    try {
      await cdp.send('Page.navigate', { url });
      await loaded;
    } finally {
      clearTimeout(timeout);
    }
    await inPage(() => waitUntil(() => window.__bloodAura));
  };
  await load();
  await inPage(async () => {
    await navigator.serviceWorker.ready;
    await waitUntil(() => navigator.serviceWorker.controller);
  });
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
  assert.deepEqual(errors, []);
  console.log('Voice, switching, and workspace resume passed.');
} finally {
  cdp?.close();
  if (chrome?.proc.exitCode === null) {
    const exited = once(chrome.proc, 'exit');
    chrome.proc.kill();
    await exited;
  }
  server.close();
  server.closeAllConnections();
  rmSync(profile, { recursive: true, force: true, maxRetries: 3 });
}
