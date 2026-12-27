// Blood Aura — Media Decoder Budget Manager & Poster Prefetch Queue.
// Zero-dependency ES module. Keeps the 40-video gallery and 16-chapter demo
// reel fast on desktop and mobile networks by bounding simultaneous decoders,
// gating prefetch on data/accessibility preferences, and limiting concurrent
// poster warm-ups.

const SLOW_EFFECTIVE_TYPES = new Set(['slow-2g', '2g']);

function readEnvValue(env, keys) {
  if (!env || typeof env !== 'object') return undefined;
  for (const key of keys) {
    if (env[key] !== undefined && env[key] !== null) return env[key];
  }
  return undefined;
}

function getDefaultDocument(doc) {
  if (doc !== undefined) return doc;
  return typeof globalThis.document !== 'undefined' ? globalThis.document : null;
}

/**
 * Enforces a strict cap on simultaneously active/playing <video> elements.
 * Evicts the least-recently-used video (pause + reset to start) when a new
 * video starts, and pauses all active videos when the tab is hidden.
 */
export class VideoDecoderBudgetManager {
  constructor(options = {}) {
    const max = Number.isFinite(options.maxActiveVideos)
      ? Math.floor(options.maxActiveVideos)
      : 2;

    this.maxActiveVideos = Math.max(1, max);
    this.document = getDefaultDocument(options.document);

    // Map preserves insertion order; we re-insert on touch to track LRU.
    this.active = new Map();
    this._onPlay = this._onPlay.bind(this);
    this._onPause = this._onPause.bind(this);
    this._onVisibilityChange = this._onVisibilityChange.bind(this);
    this._destroyed = false;

    if (this.document && typeof this.document.addEventListener === 'function') {
      this.document.addEventListener('visibilitychange', this._onVisibilityChange);
    }
  }

  get activeCount() {
    return this.active.size;
  }

  get activeVideos() {
    return Array.from(this.active.keys());
  }

  isActive(video) {
    return this.active.has(video);
  }

  /**
   * Register a video element so its play/playing/pause/ended events feed the
   * budget automatically. Safe to call multiple times.
   */
  register(video) {
    if (!video || typeof video !== 'object') return this;
    if (video.__mediaPrefetchRegistered === this) return this;
    video.__mediaPrefetchRegistered = this;

    if (typeof video.addEventListener === 'function') {
      video.addEventListener('play', this._onPlay);
      video.addEventListener('playing', this._onPlay);
      video.addEventListener('pause', this._onPause);
      video.addEventListener('ended', this._onPause);
    }
    return this;
  }

  /**
   * Detach listeners and release any active slot held by this video.
   */
  unregister(video) {
    if (!video || typeof video !== 'object') return this;
    if (video.__mediaPrefetchRegistered === this) {
      video.__mediaPrefetchRegistered = null;
      if (typeof video.removeEventListener === 'function') {
        video.removeEventListener('play', this._onPlay);
        video.removeEventListener('playing', this._onPlay);
        video.removeEventListener('pause', this._onPause);
        video.removeEventListener('ended', this._onPause);
      }
    }
    this.release(video);
    return this;
  }

  /**
   * Mark a video as active/playing. If this exceeds the cap, the LRU active
   * video is paused and reset to currentTime 0.
   */
  activate(video) {
    if (!video || this._destroyed) return this;
    if (this.active.has(video)) {
      // Touch for LRU ordering.
      this.active.delete(video);
      this.active.set(video, { touchedAt: Date.now() });
      return this;
    }

    this.active.set(video, { touchedAt: Date.now() });

    while (this.active.size > this.maxActiveVideos) {
      const oldest = this.active.keys().next().value;
      if (oldest === video) break;
      this.active.delete(oldest);
      this._pauseAndReset(oldest);
    }
    return this;
  }

  /**
   * Release an active slot without pausing the element.
   */
  release(video) {
    if (!video) return this;
    this.active.delete(video);
    return this;
  }

  /**
   * Pause every active video (used when the document becomes hidden or during
   * teardown). Active slots are released.
   */
  pauseAll() {
    const videos = Array.from(this.active.keys());
    this.active.clear();
    for (const video of videos) {
      this._pause(video);
    }
    return this;
  }

  /**
   * Pause and reset all videos, including ones that were active earlier.
   */
  pauseAllAndReset() {
    const videos = Array.from(this.active.keys());
    this.active.clear();
    for (const video of videos) {
      this._pauseAndReset(video);
    }
    return this;
  }

  destroy() {
    if (this._destroyed) return;
    this._destroyed = true;
    this.pauseAll();
    if (this.document && typeof this.document.removeEventListener === 'function') {
      this.document.removeEventListener('visibilitychange', this._onVisibilityChange);
    }
  }

  // Internal handlers -----------------------------------------------------

  _onPlay(event) {
    const video = event && event.currentTarget ? event.currentTarget : event && event.target;
    if (video) this.activate(video);
  }

  _onPause(event) {
    const video = event && event.currentTarget ? event.currentTarget : event && event.target;
    if (video) this.release(video);
  }

  _onVisibilityChange() {
    if (this.document && this.document.hidden) {
      this.pauseAll();
    }
  }

  _pause(video) {
    const pause = video && video.pause;
    if (typeof pause === 'function') {
      try {
        pause.call(video);
      } catch {
        // Ignore pause errors from detached/media-less elements.
      }
    }
  }

  _pauseAndReset(video) {
    this._pause(video);
    try {
      if ('currentTime' in video) video.currentTime = 0;
    } catch {
      // Some media elements reject currentTime writes before metadata loads.
    }
  }
}

/**
 * Decide whether poster/video prefetch is appropriate for the current env.
 * Respects Save-Data, slow 2g/slow-2g connections, and reduced motion.
 */
export function shouldPrefetchMedia(env = {}) {
  const safeEnv = env && typeof env === 'object' ? env : {};
  const connection =
    safeEnv.connection ||
    (safeEnv.navigator && safeEnv.navigator.connection) ||
    {};

  const saveData =
    readEnvValue(safeEnv, ['saveData']) ??
    readEnvValue(connection, ['saveData']);
  if (saveData === true) return false;

  const effectiveType =
    readEnvValue(safeEnv, ['effectiveType']) ??
    readEnvValue(connection, ['effectiveType']);
  if (typeof effectiveType === 'string') {
    const normalized = effectiveType.toLowerCase();
    if (SLOW_EFFECTIVE_TYPES.has(normalized)) return false;
  }

  let reducedMotion = readEnvValue(safeEnv, [
    'prefersReducedMotion',
    'reducedMotion',
  ]);
  if (reducedMotion === undefined) {
    reducedMotion = readEnvValue(safeEnv, ['reducedMotionQuery', 'matchMedia']);
    if (typeof reducedMotion === 'function') {
      try {
        reducedMotion = Boolean(
          reducedMotion('(prefers-reduced-motion: reduce)')?.matches
        );
      } catch {
        reducedMotion = false;
      }
    } else if (reducedMotion && typeof reducedMotion.matches === 'boolean') {
      reducedMotion = reducedMotion.matches;
    }
  }
  if (reducedMotion === true) return false;

  return true;
}

/**
 * Bounded-concurrency poster prefetch queue with deduplication and
 * cancellation. `fetchPoster(key, ...args)` performs the warm-up work.
 */
export function createPosterPrefetchQueue(options = {}) {
  if (typeof options.fetchPoster !== 'function') {
    throw new TypeError('createPosterPrefetchQueue requires a fetchPoster function');
  }
  const max = Number.isFinite(options.maxConcurrent)
    ? Math.floor(options.maxConcurrent)
    : 2;
  const maxConcurrent = Math.max(1, max);
  const fetchPoster = options.fetchPoster;

  const pending = []; // FIFO entries: { key, args, resolve, reject, ... }
  const active = new Map(); // key -> entry
  let disposed = false;

  function settle(entry, ok, value) {
    if (entry.settled) return;
    entry.settled = true;
    if (ok) entry.resolve(value);
    else entry.reject(value);
  }

  function pump() {
    while (!disposed && active.size < maxConcurrent && pending.length > 0) {
      const entry = pending.shift();
      if (entry.cancelled) continue;
      active.set(entry.key, entry);
      entry.state = 'active';

      let result;
      try {
        result = fetchPoster(entry.key, ...entry.args);
      } catch (error) {
        active.delete(entry.key);
        entry.state = 'done';
        if (!entry.cancelled) settle(entry, false, error);
        pump();
        continue;
      }

      Promise.resolve(result).then(
        (value) => {
          if (active.get(entry.key) === entry) active.delete(entry.key);
          entry.state = 'done';
          if (!entry.cancelled) settle(entry, true, value);
          pump();
        },
        (error) => {
          if (active.get(entry.key) === entry) active.delete(entry.key);
          entry.state = 'done';
          if (!entry.cancelled) settle(entry, false, error);
          pump();
        }
      );
    }
  }

  function enqueue(key, ...args) {
    if (disposed) return Promise.resolve(null);

    if (active.has(key)) return active.get(key).promise;
    const queued = pending.find((entry) => entry.key === key);
    if (queued) return queued.promise;

    let resolve;
    let reject;
    const promise = new Promise((res, rej) => {
      resolve = res;
      reject = rej;
    });
    const entry = {
      key,
      args,
      state: 'pending',
      cancelled: false,
      settled: false,
      promise,
      resolve,
      reject,
    };
    pending.push(entry);
    pump();
    return promise;
  }

  function cancel(key) {
    const activeEntry = active.get(key);
    if (activeEntry) {
      activeEntry.cancelled = true;
      active.delete(key);
      activeEntry.state = 'done';
      settle(activeEntry, true, null);
      pump();
      return true;
    }
    const index = pending.findIndex((entry) => entry.key === key);
    if (index !== -1) {
      const [entry] = pending.splice(index, 1);
      entry.cancelled = true;
      entry.state = 'done';
      settle(entry, true, null);
      return true;
    }
    return false;
  }

  function cancelAll() {
    const pendingEntries = pending.splice(0, pending.length);
    for (const entry of pendingEntries) {
      entry.cancelled = true;
      entry.state = 'done';
      settle(entry, true, null);
    }
    for (const [key, entry] of Array.from(active.entries())) {
      active.delete(key);
      entry.cancelled = true;
      entry.state = 'done';
      settle(entry, true, null);
    }
  }

  function dispose() {
    disposed = true;
    cancelAll();
  }

  return {
    get maxConcurrent() {
      return maxConcurrent;
    },
    get activeCount() {
      return active.size;
    },
    get pendingCount() {
      return pending.length;
    },
    get size() {
      return active.size + pending.length;
    },
    enqueue,
    cancel,
    cancelAll,
    dispose,
    isActive: (key) => active.has(key),
    isPending: (key) => pending.some((entry) => entry.key === key),
    has: (key) => active.has(key) || pending.some((entry) => entry.key === key),
  };
}

export default {
  VideoDecoderBudgetManager,
  shouldPrefetchMedia,
  createPosterPrefetchQueue,
};
