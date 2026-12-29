// Focused unit tests for the WebGL/Canvas world player lifecycle in a fake DOM.
// The WebGL host and Canvas fallback modules are replaced with controllable fakes
// so cancellation, context loss and repeated input can be exercised deterministically.
import test from 'node:test';
import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';

const HOST_MOCK = 'mock:world-player-host';
const FALLBACK_MOCK = 'mock:world-player-fallback';

registerHooks({
  resolve(specifier, context, nextResolve) {
    if (context.parentURL?.endsWith('/site/js/world-player.js')) {
      if (specifier === '../xr/host/run.js') return { url: HOST_MOCK, shortCircuit: true, format: 'module' };
      if (specifier === './live-wasm-runner.js') return { url: FALLBACK_MOCK, shortCircuit: true, format: 'module' };
    }
    return nextResolve(specifier, context);
  },
  load(url, context, nextLoad) {
    if (url === HOST_MOCK) {
      return {
        format: 'module',
        shortCircuit: true,
        source: `export function run(canvas, url, options) {
          if (!globalThis.__worldPlayerMock?.run) throw new Error('host mock not installed');
          return globalThis.__worldPlayerMock.run(canvas, url, options);
        }`,
      };
    }
    if (url === FALLBACK_MOCK) {
      return {
        format: 'module',
        shortCircuit: true,
        source: `const gate = globalThis.__worldPlayerMock?.fallbackImportGate;
          if (gate) {
            gate.started?.();
            await gate.promise;
          }
          export function mountLiveWasmRunner(container, options) {
            if (!globalThis.__worldPlayerMock?.mountFallback) throw new Error('fallback mock not installed');
            return globalThis.__worldPlayerMock.mountFallback(container, options);
          }`,
      };
    }
    return nextLoad(url, context);
  },
});

const { mountWorldPlayer } = await import('../site/js/world-player.js');

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

async function flush() {
  for (let i = 0; i < 6; i++) await Promise.resolve();
}

async function waitFor(predicate, label = 'condition', timeout = 1000) {
  const deadline = Date.now() + timeout;
  while (!predicate()) {
    if (Date.now() > deadline) throw new Error(`Timed out waiting for ${label}`);
    await new Promise((resolve) => setImmediate(resolve));
  }
}

function makeNode(id, extra = {}) {
  const listeners = new Map();
  const node = {
    id,
    dataset: {},
    attributes: new Map(),
    hidden: false,
    disabled: false,
    textContent: '',
    value: '',
    setAttribute(name, value) { this.attributes.set(name, String(value)); },
    getAttribute(name) { return this.attributes.get(name) ?? null; },
    addEventListener(type, fn, options) {
      if (typeof fn !== 'function') return;
      if (options?.signal?.aborted) return;
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(fn);
      options?.signal?.addEventListener('abort', () => listeners.get(type)?.delete(fn), { once: true });
    },
    removeEventListener(type, fn) { listeners.get(type)?.delete(fn); },
    dispatch(type) {
      for (const fn of [...(listeners.get(type) || [])]) fn({ type, target: this });
    },
    ...extra,
  };
  return node;
}

function makeSelect() {
  const options = [];
  const node = makeNode('select', {
    options,
    get length() { return options.length; },
    add(option) { options.push(option); },
  });
  return node;
}

function makeFixture({ initialId = 'blood-aura', webgl = true, fallbackImportGate = null } = {}) {
  const nodes = {
    player: makeNode('player', { children: [] }),
    status: makeNode('status'),
    select: makeSelect(),
    retry: makeNode('retry', { hidden: true }),
    reset: makeNode('reset', { disabled: true }),
    sound: makeNode('sound', { textContent: 'Mute' }),
    ar: makeNode('ar', { hidden: true }),
    vr: makeNode('vr', { hidden: true }),
    arcade: makeNode('arcade', { href: '' }),
  };
  nodes.player.replaceChildren = (...children) => { nodes.player.children = children; };
  class Option {
    constructor(text, value) {
      this.text = text;
      this.value = value;
    }
  }
  const view = {
    Option,
    devicePixelRatio: 2,
    matchMedia: () => ({ matches: false }),
    navigator: {},
    fetch: async () => { throw new Error('unexpected fetch'); },
    WebGL2RenderingContext: webgl ? function WebGL2RenderingContext() {} : undefined,
  };
  const doc = {
    defaultView: view,
    createElement(tag) { return makeNode(tag, { tagName: String(tag).toUpperCase() }); },
  };
  const dialog = {
    ownerDocument: doc,
    dataset: {},
    querySelector(selector) { return nodes[selector.replace(/^#xr-/, '')] || null; },
  };
  const world = {
    audio: { muted: false, volumePercent: 80 },
    subscribers: new Set(),
    subscribe(fn) { this.subscribers.add(fn); return () => this.subscribers.delete(fn); },
    execute() {},
  };
  const abort = new AbortController();
  const player = mountWorldPlayer(dialog, {
    world,
    initialId,
    signal: abort.signal,
    stageUrl: './xr/blood-aura.wasm',
  });
  return {
    dialog, nodes, view, doc, world, abort, player,
    setMock(mock) { globalThis.__worldPlayerMock = mock; },
    cleanup() {
      if (!abort.signal.aborted) abort.abort();
      delete globalThis.__worldPlayerMock;
    },
  };
}

function makeHost() {
  const host = {
    session: null,
    error: null,
    controls: {
      placed: [],
      looked: [],
      place(...args) { this.placed.push(args); },
      lookAt(...args) { this.looked.push(args); },
    },
    audio: { volume: null, setVolume(value) { host.audio.volume = value; } },
    opens: [],
    enterCalls: [],
    disposeCalls: 0,
    enabledAudio: 0,
    open(url) {
      this.opens.push(url);
      return Promise.resolve(true);
    },
    enter(mode) {
      this.enterCalls.push(mode);
      return Promise.resolve();
    },
    enableAudio() { this.enabledAudio += 1; },
    dispose() {
      this.disposeCalls += 1;
      return Promise.resolve();
    },
  };
  return host;
}

async function liveFixture(t, { initialId = 'blood-aura', host = makeHost(), fallback = null, webgl = true } = {}) {
  const fixture = makeFixture({ initialId, webgl });
  const runs = [];
  fixture.setMock({
    run: async (canvas, url, options) => {
      const current = host;
      runs.push({ canvas, url, options, host: current });
      options.onOpening(current);
      return current;
    },
    mountFallback: fallback || (() => { throw new Error('unexpected fallback mount'); }),
  });
  t.after(() => fixture.cleanup());
  await waitFor(() => fixture.dialog.dataset.state === 'live', 'live state');
  return { ...fixture, host, runs };
}

test('retry after graphics loss coalesces clicks and disposes the failed host once', async (t) => {
  const first = makeHost();
  const second = makeHost();
  const disposeGate = deferred();
  first.dispose = () => { first.disposeCalls += 1; return disposeGate.promise; };
  const fixture = makeFixture();
  const runs = [];
  fixture.setMock({
    run: async (canvas, url, options) => {
      const host = runs.length === 0 ? first : second;
      runs.push({ canvas, url, options, host });
      options.onOpening(host);
      return host;
    },
    mountFallback: () => { throw new Error('unexpected fallback mount'); },
  });
  t.after(() => fixture.cleanup());

  await waitFor(() => fixture.dialog.dataset.state === 'live', 'initial live state');
  assert.equal(fixture.player.host, first);

  const failure = new Error('The graphics stopped and did not come back.');
  first.error = failure;
  runs[0].options.onError(failure);
  assert.equal(fixture.dialog.dataset.state, 'error');
  assert.equal(fixture.nodes.retry.hidden, false);
  assert.equal(fixture.nodes.reset.disabled, true);

  fixture.nodes.retry.dispatch('click');
  fixture.nodes.retry.dispatch('click');
  await flush();
  assert.equal(runs.length, 1, 'replacement host waits for the failed host to be released');
  assert.equal(first.disposeCalls, 1, 'concurrent retries dispose the failed host once');

  disposeGate.resolve();
  await waitFor(() => fixture.dialog.dataset.state === 'live', 'recovered live state');
  assert.equal(runs.length, 2, 'only one replacement host is created');
  assert.equal(fixture.player.host, second);
  assert.equal(fixture.player.loadedId, 'blood-aura');
  assert.equal(first.disposeCalls, 1);
  assert.equal(second.disposeCalls, 0);

  // A late error from the retired host must not replace the recovered player.
  runs[0].options.onError(new Error('late failure'));
  assert.equal(fixture.dialog.dataset.state, 'live');
  assert.notEqual(fixture.nodes.status.textContent, 'late failure');
});

test('switching during initial host startup keeps one context and disposes the cancelled host', async (t) => {
  const first = makeHost();
  const second = makeHost();
  const openingGate = deferred();
  const finishFirst = deferred();
  const runs = [];
  const fixture = makeFixture({ initialId: 'blood-aura' });
  fixture.setMock({
    run: async (canvas, url, options) => {
      const index = runs.length;
      runs.push({ canvas, url, options });
      if (index === 0) {
        await openingGate.promise;
        options.onOpening(first);
        await finishFirst.promise;
        return first;
      }
      options.onOpening(second);
      return second;
    },
    mountFallback: () => { throw new Error('unexpected fallback mount'); },
  });
  t.after(() => fixture.cleanup());

  await waitFor(() => runs.length === 1, 'first host attempt');
  fixture.nodes.select.value = 'aura-zen';
  fixture.nodes.select.dispatch('change');
  await flush();
  assert.equal(runs.length, 1, 'no second WebGL context starts while the first is still opening');

  openingGate.resolve();
  await waitFor(() => first.disposeCalls === 1, 'cancelled host disposal');
  assert.equal(fixture.player.host, null, 'cancelled host is never published');

  finishFirst.resolve();
  await waitFor(() => fixture.dialog.dataset.state === 'live', 'switched live state');
  assert.equal(runs.length, 2);
  assert.equal(runs[1].url, './xr/aura-zen.wasm');
  assert.equal(first.disposeCalls, 1);
  assert.equal(second.disposeCalls, 0);
  assert.equal(fixture.player.host, second);
  assert.equal(fixture.player.loadedId, 'aura-zen');
  assert.equal(fixture.nodes.select.value, 'aura-zen');
  assert.equal(fixture.dialog.dataset.renderer, 'webgl2');
});

test('graphics loss during a world switch is not overwritten with a live state', async (t) => {
  const host = makeHost();
  const switchGate = deferred();
  host.open = (url) => {
    host.opens.push(url);
    return switchGate.promise;
  };
  const { dialog, nodes, player, runs } = await liveFixture(t, { host });
  assert.equal(dialog.dataset.state, 'live');

  nodes.select.value = 'aura-pulse';
  nodes.select.dispatch('change');
  await waitFor(() => host.opens.includes('./xr/aura-pulse.wasm'), 'switch open call');

  const failure = new Error('The graphics stopped and did not come back.');
  host.error = failure;
  runs[0].options.onError(failure);
  switchGate.resolve(true);
  await flush();

  assert.equal(dialog.dataset.state, 'error');
  assert.equal(nodes.status.textContent, failure.message);
  assert.equal(nodes.retry.hidden, false);
  assert.equal(nodes.reset.disabled, true);
  assert.equal(player.loadedId, 'blood-aura');
  assert.equal(runs.length, 1, 'existing host is reused for switching');
});

test('cancelling the dialog during initial host startup disposes the late host', async (t) => {
  const host = makeHost();
  const gate = deferred();
  const fixture = makeFixture({ initialId: 'blood-aura' });
  const runs = [];
  fixture.setMock({
    run: async (canvas, url, options) => {
      runs.push({ canvas, url, options });
      await gate.promise;
      options.onOpening(host);
      return host;
    },
    mountFallback: () => { throw new Error('unexpected fallback mount'); },
  });
  t.after(() => fixture.cleanup());

  await waitFor(() => runs.length === 1, 'host attempt');
  fixture.abort.abort();
  gate.resolve();
  await flush();

  assert.equal(host.disposeCalls, 1);
  assert.equal(fixture.player.host, null);
  assert.equal(fixture.nodes.player.children.length, 0);
  assert.equal(fixture.dialog.dataset.renderer, undefined);
  assert.equal(fixture.dialog.dataset.state, undefined);
});

test('stale fallback import mounts only the latest world once', async (t) => {
  const importGate = deferred();
  const importStarted = deferred();
  const mounts = [];
  const fixture = makeFixture({ initialId: 'blood-aura', webgl: false });
  Object.assign(importGate, { started: () => importStarted.resolve() });
  fixture.setMock({
    fallbackImportGate: importGate,
    run: () => { throw new Error('WebGL should not be used'); },
    mountFallback: (container, options) => {
      mounts.push({ container, options });
      return {
        ready: Promise.resolve({}),
        loadWorld: () => Promise.resolve({}),
        resetCamera() {},
        destroy() {},
        getTelemetry: () => ({ error: null }),
      };
    },
  });
  t.after(() => fixture.cleanup());

  await importStarted.promise;
  fixture.nodes.select.value = 'aura-zen';
  fixture.nodes.select.dispatch('change');
  importGate.resolve();
  await waitFor(() => fixture.dialog.dataset.state === 'live', 'fallback live state');

  assert.equal(mounts.length, 1, 'only the newest selection mounts a fallback');
  assert.equal(mounts[0].options.world, 'aura-zen');
  assert.equal(fixture.player.loadedId, 'aura-zen');
  assert.equal(fixture.dialog.dataset.renderer, 'canvas');
});

test('repeated headset button clicks request only one XR session', async (t) => {
  const host = makeHost();
  const gate = deferred();
  host.enter = async (mode) => {
    host.enterCalls.push(mode);
    await gate.promise;
    host.session = { mode };
  };
  const { nodes, player } = await liveFixture(t, { host });
  assert.equal(player.host, host);

  nodes.vr.hidden = false;
  nodes.vr.dispatch('click');
  nodes.vr.dispatch('click');
  await flush();
  assert.deepEqual(host.enterCalls, ['immersive-vr']);

  gate.resolve();
  await flush();
  nodes.vr.dispatch('click');
  await flush();
  assert.deepEqual(host.enterCalls, ['immersive-vr'], 'an active session is not requested again');
});

test('headset entry can be retried after a rejected session request', async (t) => {
  const host = makeHost();
  let attempts = 0;
  host.enter = async () => {
    attempts += 1;
    if (attempts === 1) throw new Error('Headset refused');
    host.session = { mode: 'immersive-vr' };
  };
  const { nodes, dialog } = await liveFixture(t, { host });

  nodes.vr.dispatch('click');
  await waitFor(() => nodes.status.textContent === 'Headset refused', 'entry error');
  nodes.vr.dispatch('click');
  await waitFor(() => host.session !== null, 'second entry attempt');
  assert.equal(attempts, 2);
  assert.equal(dialog.dataset.state, 'live');
});
