// Focused lifecycle coverage for the on-device WASM timing probe:
// input validation before download, per-frame scene output, abort cleanup,
// worker bridge message/abort handling, visibility cancellation and reruns.

import test from 'node:test';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

import { Experience } from '../site/xr/host/core.js';
import * as abi from '../site/xr/host/abi.js';
import { measureWorlds } from '../site/js/xr-bench-worker.js';
import {
  WASM_BENCHMARK_DATASET,
  mountWasmBenchCharts,
  runLiveTimingProbe,
} from '../site/js/wasm-bench-charts.js';

const BLOOD_AURA = WASM_BENCHMARK_DATASET[0];

function makeStepClock(stepMs = 0.128) {
  let t = 0;
  return () => {
    t += stepMs;
    return t;
  };
}

const readWorld = async (url, { signal } = {}) => {
  signal?.throwIfAborted();
  return new Response(readFileSync(url), { headers: { 'Content-Type': 'application/wasm' } });
};

async function withLoadedWorld(world, fn) {
  const original = Experience.load;
  Experience.load = async () => world;
  try {
    return await fn();
  } finally {
    Experience.load = original;
  }
}

function createFakeDocument({ hidden = false } = {}) {
  const headChildren = [];
  const listeners = new Map();
  const doc = {
    hidden,
    visibilityState: hidden ? 'hidden' : 'visible',
    head: {
      appendChild(el) {
        headChildren.push(el);
        el.parentNode = doc.head;
        return el;
      },
    },
    createElement(tag) {
      return { tagName: String(tag).toUpperCase(), id: '', textContent: '', className: '', innerHTML: '' };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    _dispatch(type, event = {}) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    _listenerCount(type) {
      if (type) return (listeners.get(type) || []).length;
      let count = 0;
      for (const list of listeners.values()) count += list.length;
      return count;
    },
  };
  return doc;
}

function createFakeContainer(doc) {
  const listeners = new Map();
  const detailEl = { innerHTML: '' };
  const statusEl = { textContent: '' };
  let html = '';
  return {
    ownerDocument: doc,
    get innerHTML() {
      return html;
    },
    set innerHTML(value) {
      html = String(value);
      detailEl.innerHTML = '';
      statusEl.textContent = '';
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    querySelector(selector) {
      if (selector === '[data-wbc-detail]') return html.includes('data-wbc-detail') ? detailEl : null;
      if (selector === '[data-wbc-probe-status]') return html.includes('data-wbc-probe-status') ? statusEl : null;
      return null;
    },
    querySelectorAll() {
      return [];
    },
    _dispatch(type, event = {}) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    _statusEl: statusEl,
  };
}

function click(container, attrs) {
  container._dispatch('click', {
    target: {
      getAttribute(name) {
        return Object.prototype.hasOwnProperty.call(attrs, name) ? attrs[name] : null;
      },
      closest() {
        return this;
      },
    },
    preventDefault() {},
  });
}

test('worker validates every entry before fetching any module', async () => {
  let downloads = 0;
  const fetch = async () => {
    downloads += 1;
    return new Response('x');
  };
  await assert.rejects(
    measureWorlds([{ id: 'blood-aura', targetHz: 120 }, { id: '../escape' }], { fetch }),
    /Invalid world identifier/,
  );
  assert.equal(downloads, 0);
  await assert.rejects(
    measureWorlds([{ id: 'blood-aura', targetHz: 120 }, null], { fetch }),
    /Invalid world identifier/,
  );
  assert.equal(downloads, 0);
  await assert.rejects(measureWorlds(undefined, { fetch }), /Invalid world identifier/);
  assert.equal(downloads, 0);
});

test('worker rejects any measured frame with no scene output and still frees the module', async () => {
  const out = new Uint32Array(2);
  let frames = 0;
  let freed = false;
  const world = {
    targetHz: 120,
    h: 1,
    input: new Float32Array(abi.IN_WORDS),
    out,
    e: { aura_command: () => 0, memory: { buffer: { byteLength: 65536 * 2 } } },
    frame() {
      frames += 1;
      out[0] = frames === 125 ? 0 : 8;
      out[1] = 3;
    },
    free() {
      freed = true;
    },
  };

  await withLoadedWorld(world, () =>
    assert.rejects(
      measureWorlds([BLOOD_AURA], {
        samples: 5,
        fetch: async () => new Response('x'),
        now: makeStepClock(0.128),
      }),
      /No scene output from blood-aura/,
    ),
  );
  assert.equal(frames, 125, 'stopped at the empty measured frame instead of waiting for the batch end');
  assert.equal(freed, true);
});

test('worker abort stops between batches and frees the loaded module', async () => {
  const out = new Uint32Array(2);
  const controller = new AbortController();
  let frames = 0;
  let freed = false;
  const world = {
    targetHz: 120,
    h: 1,
    input: new Float32Array(abi.IN_WORDS),
    out,
    e: { aura_command: () => 0, memory: { buffer: { byteLength: 65536 * 2 } } },
    frame() {
      frames += 1;
      out[0] = 8;
      out[1] = 3;
      if (frames === 152) controller.abort();
    },
    free() {
      freed = true;
    },
  };

  await withLoadedWorld(world, () =>
    assert.rejects(
      measureWorlds([BLOOD_AURA], {
        samples: 5,
        fetch: async () => new Response('x'),
        now: makeStepClock(0.128),
        signal: controller.signal,
      }),
      { name: 'AbortError' },
    ),
  );
  assert.equal(frames, 152);
  assert.equal(freed, true);
});

test('worker bridge rejects malformed messages and aborts without a signal reason', async () => {
  const originalWorker = globalThis.Worker;
  const entry = [{ id: 'blood-aura', name: 'Blood Aura Stage', targetHz: 120 }];
  try {
    let terminated = false;
    let posted = null;
    class MalformedWorker {
      constructor(url, options) {
        assert.ok(url instanceof URL);
        assert.equal(options.type, 'module');
      }
      postMessage(message) {
        posted = message;
        queueMicrotask(() => this.onmessage({ data: null }));
      }
      terminate() {
        terminated = true;
      }
    }
    globalThis.Worker = MalformedWorker;
    await assert.rejects(runLiveTimingProbe(entry), /Could not read the timing results/);
    assert.equal(posted.entries.length, 1);
    assert.equal(terminated, true);

    let abortedTerminated = false;
    class HangingWorker {
      constructor() {}
      postMessage() {}
      terminate() {
        abortedTerminated = true;
      }
    }
    let abortListener;
    const fakeSignal = {
      aborted: false,
      reason: undefined,
      throwIfAborted() {
        if (this.aborted) {
          const error = new Error('aborted');
          error.name = 'AbortError';
          throw error;
        }
      },
      addEventListener(type, fn) {
        if (type === 'abort') abortListener = fn;
      },
      removeEventListener() {},
    };
    globalThis.Worker = HangingWorker;
    const job = runLiveTimingProbe(entry, { signal: fakeSignal });
    fakeSignal.aborted = true;
    abortListener();
    await assert.rejects(job, { name: 'AbortError' });
    assert.equal(abortedTerminated, true);
  } finally {
    if (originalWorker === undefined) delete globalThis.Worker;
    else globalThis.Worker = originalWorker;
  }
});

test('hiding the page cancels an active probe, keeps earlier results, and blocks hidden runs', async () => {
  const doc = createFakeDocument();
  const container = createFakeContainer(doc);
  let calls = 0;
  let pendingSignal = null;
  let markPending;
  const pendingStarted = new Promise((resolve) => { markPending = resolve; });
  const fetch = (url, options) => {
    calls += 1;
    if (calls === 2) {
      pendingSignal = options.signal;
      markPending();
      return new Promise((_resolve, reject) => {
        options.signal.addEventListener('abort', () => reject(options.signal.reason), { once: true });
      });
    }
    return readWorld(url, options);
  };
  const api = mountWasmBenchCharts(container, {
    entries: [BLOOD_AURA],
    probe: { samples: 5, now: makeStepClock(0.128), fetch },
  });

  const firstResults = await api.runProbe();
  assert.equal(firstResults.length, 1);
  assert.equal(api.getState().probeRuns, 1);
  assert.equal(api.getState().live['blood-aura'].meanUs, 4);

  const second = api.runProbe();
  await pendingStarted;
  assert.equal(api.getState().probing, true);
  doc.hidden = true;
  doc.visibilityState = 'hidden';
  doc._dispatch('visibilitychange');

  assert.equal(pendingSignal.aborted, true);
  assert.equal(api.getState().probing, false);
  assert.ok(container.innerHTML.includes('page was hidden'));
  assert.equal(api.getState().live['blood-aura'].meanUs, 4);
  assert.deepEqual(await second, []);
  assert.equal(api.getState().probeRuns, 1);

  const beforeHiddenRun = calls;
  assert.deepEqual(await api.runProbe(), []);
  assert.equal(calls, beforeHiddenRun, 'hidden page must not start a worker measurement');
  assert.ok(container.innerHTML.includes('visible page'));
  assert.equal(api.getState().probing, false);

  doc.hidden = false;
  doc.visibilityState = 'visible';
  doc._dispatch('visibilitychange');
  const rerun = await api.runProbe();
  assert.equal(rerun.length, 1);
  assert.equal(api.getState().probeRuns, 2);
  assert.equal(api.getState().live['blood-aura'].meanUs, 4);

  api.destroy();
  assert.equal(doc._listenerCount('visibilitychange'), 0);
});

test('cancelling a probe updates state immediately and lets a rerun proceed without stale cleanup', async () => {
  const doc = createFakeDocument();
  const container = createFakeContainer(doc);
  let calls = 0;
  const signals = [];
  let markFirst, markSecond;
  const firstStarted = new Promise((resolve) => { markFirst = resolve; });
  const secondStarted = new Promise((resolve) => { markSecond = resolve; });
  let releaseSecond;
  const fetch = (url, options) => {
    calls += 1;
    signals[calls] = options.signal;
    if (calls === 1) {
      markFirst();
      return new Promise((_resolve, reject) => {
        options.signal.addEventListener('abort', () => reject(options.signal.reason), { once: true });
      });
    }
    if (calls === 2) {
      markSecond();
      return new Promise((resolve) => {
        releaseSecond = () => resolve(new Response(readFileSync(url), { headers: { 'Content-Type': 'application/wasm' } }));
      });
    }
    throw new Error('unexpected third fetch');
  };
  const api = mountWasmBenchCharts(container, {
    entries: [BLOOD_AURA],
    probe: { samples: 5, now: makeStepClock(0.128), fetch },
  });

  const first = api.runProbe();
  await firstStarted;
  click(container, { 'data-wbc-action': 'cancel' });
  assert.equal(api.getState().probing, false);
  assert.equal(signals[1].aborted, true);
  assert.ok(container.innerHTML.includes('Timing cancelled'));

  const second = api.runProbe();
  assert.notEqual(second, first);
  await secondStarted;
  assert.equal(api.getState().probing, true);
  assert.deepEqual(await first, []);
  assert.equal(api.getState().probing, true, 'old cancelled job must not clear the new run');
  assert.equal(signals[2].aborted, false);

  releaseSecond();
  const results = await second;
  assert.equal(results.length, 1);
  assert.equal(api.getState().probeRuns, 1);
  assert.equal(api.getState().live['blood-aura'].meanUs, 4);
  api.destroy();
});
