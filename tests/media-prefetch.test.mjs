// Blood Aura — Media decoder budget manager & poster prefetch queue tests.
// Verifies max-2 <video> decoder eviction, tab-hidden pause-all, Save-Data /
// reduced-motion / slow-network gating, and bounded concurrent poster prefetch
// with deduplication and cancellation.

import test from 'node:test';
import assert from 'node:assert/strict';

import {
  VideoDecoderBudgetManager,
  shouldPrefetchMedia,
  createPosterPrefetchQueue,
} from '../site/js/media-prefetch.js';

function makeDoc(initialHidden = false) {
  const listeners = new Map();
  const doc = {
    hidden: initialHidden,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(fn);
    },
    removeEventListener(type, fn) {
      listeners.get(type)?.delete(fn);
    },
    dispatch(type) {
      for (const fn of [...(listeners.get(type) || [])]) fn({ type });
    },
    listenerCount(type) {
      return listeners.get(type)?.size || 0;
    },
    setHidden(value) {
      doc.hidden = value;
      doc.dispatch('visibilitychange');
    },
  };
  return doc;
}

function makeVideo(id) {
  const listeners = new Map();
  const video = {
    id,
    paused: true,
    currentTime: 42,
    pauseCalls: 0,
    resetCount: 0,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(fn);
    },
    removeEventListener(type, fn) {
      listeners.get(type)?.delete(fn);
    },
    emit(type) {
      for (const fn of [...(listeners.get(type) || [])]) {
        fn({ type, target: video, currentTarget: video });
      }
    },
    play() {
      video.paused = false;
      video.emit('play');
    },
    pause() {
      video.pauseCalls += 1;
      video.paused = true;
      video.emit('pause');
    },
  };
  return video;
}

test('VideoDecoderBudgetManager defaults to max 2 active videos', () => {
  const manager = new VideoDecoderBudgetManager({ document: null });
  assert.equal(manager.maxActiveVideos, 2);
  const a = makeVideo('a');
  const b = makeVideo('b');
  const c = makeVideo('c');
  manager.register(a).register(b).register(c);
  a.play();
  b.play();
  assert.equal(manager.activeCount, 2);
  assert.deepEqual(manager.activeVideos.map((v) => v.id), ['a', 'b']);

  c.play();
  assert.equal(manager.activeCount, 2);
  assert.deepEqual(manager.activeVideos.map((v) => v.id), ['b', 'c']);
  assert.equal(a.paused, true);
  assert.equal(a.currentTime, 0);
  assert.equal(a.pauseCalls, 1);
  assert.equal(b.paused, false);
  assert.equal(c.paused, false);
});

test('eviction is least-recently-used: touched video survives', () => {
  const manager = new VideoDecoderBudgetManager({ document: null });
  const a = makeVideo('a');
  const b = makeVideo('b');
  const c = makeVideo('c');
  manager.register(a).register(b).register(c);
  a.play();
  b.play();
  // Touch A so B becomes the LRU entry.
  a.play();
  manager.register(c);
  c.play();

  assert.deepEqual(manager.activeVideos.map((v) => v.id), ['a', 'c']);
  assert.equal(b.paused, true);
  assert.equal(b.currentTime, 0);
  assert.equal(a.paused, false);
  assert.equal(c.paused, false);
});

test('duplicate play events do not evict or duplicate slots', () => {
  const manager = new VideoDecoderBudgetManager({ document: null });
  const a = makeVideo('a');
  const b = makeVideo('b');
  const c = makeVideo('c');
  manager.register(a).register(b).register(c);
  a.play();
  a.emit('playing');
  b.play();
  a.play();
  assert.equal(manager.activeCount, 2);
  assert.equal(c.pauseCalls, 0);
  assert.deepEqual(manager.activeVideos.map((v) => v.id), ['b', 'a']);

  c.play();
  assert.equal(b.paused, true);
  assert.equal(a.paused, false);
  assert.equal(c.paused, false);
});

test('pause/ended events release slots and allow new videos', () => {
  const manager = new VideoDecoderBudgetManager({ document: null });
  const a = makeVideo('a');
  const b = makeVideo('b');
  const c = makeVideo('c');
  manager.register(a).register(b).register(c);
  a.play();
  b.play();
  b.pause();
  assert.equal(manager.activeCount, 1);
  a.emit('ended');
  assert.equal(manager.activeCount, 0);
  c.play();
  assert.equal(manager.isActive(c), true);
});

test('tab hidden pauses all videos and clears active slots', () => {
  const doc = makeDoc(false);
  const manager = new VideoDecoderBudgetManager({ document: doc });
  const a = makeVideo('a');
  const b = makeVideo('b');
  const c = makeVideo('c');
  manager.register(a).register(b).register(c);
  a.play();
  b.play();
  assert.equal(manager.activeCount, 2);

  doc.setHidden(true);
  assert.equal(manager.activeCount, 0);
  assert.equal(a.pauseCalls, 1);
  assert.equal(b.pauseCalls, 1);
  assert.equal(c.pauseCalls, 0);
  assert.equal(a.paused, true);
  assert.equal(b.paused, true);
  // Becoming visible again does not auto-resume.
  doc.setHidden(false);
  assert.equal(manager.activeCount, 0);
  assert.equal(a.paused, true);
});

test('destroy pauses active videos and removes visibility listener', () => {
  const doc = makeDoc(false);
  const manager = new VideoDecoderBudgetManager({ document: doc });
  const a = makeVideo('a');
  manager.register(a).activate(a);
  assert.equal(doc.listenerCount('visibilitychange'), 1);

  manager.destroy();
  assert.equal(doc.listenerCount('visibilitychange'), 0);
  assert.equal(a.paused, true);
  assert.equal(manager.activeCount, 0);
  manager.activate(a);
  assert.equal(manager.activeCount, 0);
});

test('custom maxActiveVideos is honored', () => {
  const manager = new VideoDecoderBudgetManager({
    maxActiveVideos: 1,
    document: null,
  });
  const a = makeVideo('a');
  const b = makeVideo('b');
  manager.activate(a).activate(b);
  assert.equal(manager.activeCount, 1);
  assert.equal(a.paused, true);
  assert.equal(a.currentTime, 0);
});

test('shouldPrefetchMedia allows fast connections by default', () => {
  assert.equal(shouldPrefetchMedia(), true);
  assert.equal(shouldPrefetchMedia({}), true);
  assert.equal(shouldPrefetchMedia({ effectiveType: '4g' }), true);
  assert.equal(shouldPrefetchMedia({ effectiveType: '3g' }), true);
  assert.equal(
    shouldPrefetchMedia({ connection: { effectiveType: '4g', saveData: false } }),
    true
  );
});

test('shouldPrefetchMedia blocks Save-Data, slow 2g, and reduced motion', () => {
  assert.equal(shouldPrefetchMedia({ saveData: true }), false);
  assert.equal(shouldPrefetchMedia({ connection: { saveData: true } }), false);
  assert.equal(
    shouldPrefetchMedia({ navigator: { connection: { saveData: true } } }),
    false
  );
  assert.equal(shouldPrefetchMedia({ effectiveType: 'slow-2g' }), false);
  assert.equal(shouldPrefetchMedia({ effectiveType: '2g' }), false);
  assert.equal(shouldPrefetchMedia({ effectiveType: '2G' }), false);
  assert.equal(
    shouldPrefetchMedia({ connection: { effectiveType: 'slow-2g' } }),
    false
  );
  assert.equal(shouldPrefetchMedia({ prefersReducedMotion: true }), false);
  assert.equal(
    shouldPrefetchMedia({
      matchMedia: (query) => ({ matches: query.includes('prefers-reduced-motion') }),
    }),
    false
  );
  assert.equal(
    shouldPrefetchMedia({
      matchMedia: () => ({ matches: false }),
      effectiveType: '4g',
    }),
    true
  );
});

test('poster queue deduplicates keys and enforces maxConcurrent', async () => {
  const calls = [];
  const gates = new Map();
  const queue = createPosterPrefetchQueue({
    maxConcurrent: 2,
    fetchPoster: (key) => {
      calls.push(key);
      return new Promise((resolve) => {
        gates.set(key, resolve);
      });
    },
  });

  const p1 = queue.enqueue('a');
  const p2 = queue.enqueue('b');
  const p3 = queue.enqueue('c');
  const p4 = queue.enqueue('d');
  const duplicate = queue.enqueue('a');
  assert.equal(p1, duplicate);
  assert.deepEqual(calls, ['a', 'b']);
  assert.equal(queue.activeCount, 2);
  assert.equal(queue.pendingCount, 2);
  assert.equal(queue.size, 4);
  assert.equal(queue.isActive('a'), true);
  assert.equal(queue.isActive('c'), false);
  assert.equal(queue.has('c'), true);

  gates.get('a')('poster-a');
  assert.equal(await p1, 'poster-a');
  assert.deepEqual(calls, ['a', 'b', 'c']);

  gates.get('b')('poster-b');
  gates.get('c')('poster-c');
  assert.deepEqual(await Promise.all([p2, p3]), ['poster-b', 'poster-c']);
  assert.deepEqual(calls, ['a', 'b', 'c', 'd']);
  gates.get('d')('poster-d');
  assert.equal(await p4, 'poster-d');
  assert.equal(queue.size, 0);
});

test('poster queue supports cancellation of pending and active work', async () => {
  const calls = [];
  const gates = new Map();
  const queue = createPosterPrefetchQueue({
    maxConcurrent: 1,
    fetchPoster: (key) => {
      calls.push(key);
      return new Promise((resolve) => gates.set(key, resolve));
    },
  });

  const p1 = queue.enqueue('a');
  const p2 = queue.enqueue('b');
  const p3 = queue.enqueue('c');
  assert.deepEqual(calls, ['a']);

  assert.equal(queue.cancel('b'), true);
  assert.equal(await p2, null);
  assert.equal(queue.cancel('b'), false);
  assert.equal(queue.pendingCount, 1);

  // Cancel active 'a': resolves null and pumps 'c' into the free slot.
  assert.equal(queue.cancel('a'), true);
  assert.equal(await p1, null);
  assert.deepEqual(calls, ['a', 'c']);
  assert.equal(queue.isActive('c'), true);

  gates.get('a')('late-a');
  gates.get('c')('poster-c');
  assert.equal(await p3, 'poster-c');
  assert.equal(queue.size, 0);
});

test('poster queue isolates failures and continues pumping', async () => {
  let failB;
  const calls = [];
  const queue = createPosterPrefetchQueue({
    maxConcurrent: 1,
    fetchPoster: (key) => {
      calls.push(key);
      if (key === 'b') return Promise.reject(new Error('boom'));
      return Promise.resolve(`ok-${key}`);
    },
  });

  const pa = queue.enqueue('a');
  const pb = queue.enqueue('b');
  const pc = queue.enqueue('c');
  assert.equal(await pa, 'ok-a');
  await assert.rejects(pb, /boom/);
  assert.equal(await pc, 'ok-c');
  assert.deepEqual(calls, ['a', 'b', 'c']);
  assert.equal(queue.size, 0);
});

test('poster queue forwards args, cancelAll, dispose, and sync throw handling', async () => {
  const seen = [];
  let releaseFirst;
  const queue = createPosterPrefetchQueue({
    maxConcurrent: 1,
    fetchPoster: (key, suffix) => {
      seen.push([key, suffix]);
      if (key === 'throw') throw new Error('sync-fail');
      if (key === 'slow') {
        return new Promise((resolve) => {
          releaseFirst = resolve;
        });
      }
      return Promise.resolve(`${key}${suffix ?? ''}`);
    },
  });

  const throwP = queue.enqueue('throw');
  await assert.rejects(throwP, /sync-fail/);

  const okP = queue.enqueue('ok', '-x');
  assert.equal(await okP, 'ok-x');
  assert.deepEqual(seen[1], ['ok', '-x']);

  const slowP = queue.enqueue('slow');
  const queuedP = queue.enqueue('queued');
  queue.cancelAll();
  assert.equal(await slowP, null);
  assert.equal(await queuedP, null);
  releaseFirst('ignored');
  assert.equal(queue.size, 0);

  queue.dispose();
  assert.equal(await queue.enqueue('after-dispose'), null);
  assert.equal(seen.some(([k]) => k === 'queued' || k === 'after-dispose'), false);
});

test('createPosterPrefetchQueue validates fetchPoster', () => {
  assert.throws(() => createPosterPrefetchQueue(), TypeError);
  assert.throws(() => createPosterPrefetchQueue({ fetchPoster: 42 }), TypeError);
});
