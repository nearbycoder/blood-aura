// Blood Aura — Zero-Dependency WebXR / Canvas2D Renderer Performance Primitives
//
// Headless-safe ES module. Pure data + math only; no DOM access at import time.
// Browser integration (matchMedia, visibilitychange) is opt-in through
// AdaptiveDprGovernor.attachEnvironment() / fromEnvironment().
//
// Four cooperating primitives for 120 Hz spatial canvases:
//   • AdaptiveDprGovernor — rolling 60-frame EMA frame-time telemetry and
//     smooth DPR stepping inside [0.75, maxDpr] with frame-count hysteresis
//     (6 slow frames > 19 ms step down, 45 fast frames < 11 ms step up).
//     Freezes adaptation for prefers-reduced-motion and hidden tabs.
//   • DirtyFrameScheduler — quantized scene-state signature (yaw, pitch, dim,
//     panelCount, activeAnim) so static frames skip redundant 2D redraws while
//     active animations keep rendering at 60/120 fps.
//   • BoundedLruResourceCache — deterministic LRU cache for radial gradients,
//     parsed glyph metrics and projected panel paths with hit-rate metrics.
//   • createRendererPerfTelemetry — compact HUD snapshot aggregating FPS,
//     p95/p99 frame ms, skipped frames, current DPR and cache hit rate.

/* ── Constants & small helpers ───────────────────────────────────────────── */

export const DPR_MIN = 0.75;
export const DPR_MAX = 2;
export const DPR_STEP = 0.125;
export const EMA_WINDOW = 60;
export const SLOW_FRAME_MS = 19;
export const FAST_FRAME_MS = 11;
export const DOWNSHIFT_FRAMES = 6;
export const UPSHIFT_FRAMES = 45;
export const REDUCED_MOTION_DPR = 1;

export const DPR_DEFAULTS = Object.freeze({
  minDpr: DPR_MIN,
  maxDpr: DPR_MAX,
  step: DPR_STEP,
  emaWindow: EMA_WINDOW,
  slowFrameMs: SLOW_FRAME_MS,
  fastFrameMs: FAST_FRAME_MS,
  downshiftFrames: DOWNSHIFT_FRAMES,
  upshiftFrames: UPSHIFT_FRAMES,
});

export const DEFAULT_SCENE_EPSILON = Object.freeze({
  yaw: 0.0005,
  pitch: 0.0005,
  dim: 0.002,
});

export const DEFAULT_LRU_CAPACITY = 128;
export const DEFAULT_TELEMETRY_CAPACITY = 120;

export const DEFAULT_RESOURCE_CACHE_CAPACITIES = Object.freeze({
  radialGradients: 32,
  glyphMetrics: 256,
  projectedPanelPaths: 64,
});

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const clamp01 = (value) => clamp(value, 0, 1);

const finiteOr = (value, fallback) => {
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value);
    if (Number.isFinite(parsed)) return parsed;
  }
  return fallback;
};

const positiveOr = (value, fallback) => {
  const n = finiteOr(value, fallback);
  return n > 0 ? n : fallback;
};

const roundTo = (value, places = 6) => {
  const factor = 10 ** places;
  return Math.round((value + Number.EPSILON) * factor) / factor;
};

/* ── AdaptiveDprGovernor ─────────────────────────────────────────────────── */

export class AdaptiveDprGovernor {
  /**
   * @param {object} [options]
   * @param {number} [options.maxDpr=2] Upper DPR bound; lower bound is fixed at 0.75.
   * @param {number} [options.step=0.125] Smooth DPR step per shift.
   * @param {number} [options.emaWindow=60] Span of the frame-time EMA.
   * @param {number} [options.slowFrameMs=19] Frames slower than this count as slow.
   * @param {number} [options.fastFrameMs=11] Frames faster than this count as fast.
   * @param {number} [options.downshiftFrames=6] Consecutive slow frames before downshift.
   * @param {number} [options.upshiftFrames=45] Consecutive fast frames before upshift.
   * @param {number} [options.initialDpr] Starting DPR (defaults to maxDpr).
   * @param {boolean} [options.prefersReducedMotion=false]
   * @param {boolean} [options.visible=true]
   * @param {Function} [options.onChange] Called as (dpr, direction, governor).
   */
  constructor(options = {}) {
    if (!options || typeof options !== 'object') options = {};

    const requestedMax = positiveOr(options.maxDpr, DPR_DEFAULTS.maxDpr);
    this.maxDpr = Math.max(DPR_MIN, roundTo(requestedMax));
    this.minDpr = DPR_MIN;

    const requestedStep = positiveOr(options.step, DPR_DEFAULTS.step);
    this.step = roundTo(Math.max(1e-4, requestedStep));

    this.emaWindow = Math.max(1, Math.floor(positiveOr(options.emaWindow, DPR_DEFAULTS.emaWindow)));
    const requestedAlpha = finiteOr(options.emaAlpha, Number.NaN);
    this.emaAlpha = requestedAlpha > 0 && requestedAlpha <= 1
      ? requestedAlpha
      : 2 / (this.emaWindow + 1);

    this.slowFrameMs = positiveOr(options.slowFrameMs, DPR_DEFAULTS.slowFrameMs);
    const requestedFast = positiveOr(options.fastFrameMs, DPR_DEFAULTS.fastFrameMs);
    this.fastFrameMs = requestedFast < this.slowFrameMs ? requestedFast : this.slowFrameMs / 2;
    this.downshiftFrames = Math.max(1, Math.floor(positiveOr(options.downshiftFrames, DPR_DEFAULTS.downshiftFrames)));
    this.upshiftFrames = Math.max(1, Math.floor(positiveOr(options.upshiftFrames, DPR_DEFAULTS.upshiftFrames)));

    this.reducedMotionDpr = Math.min(REDUCED_MOTION_DPR, this.maxDpr);
    this._prefersReducedMotion = Boolean(options.prefersReducedMotion);
    this._visible = options.visible !== false && options.visible !== 'hidden';

    const requestedInitial = positiveOr(options.initialDpr, this.maxDpr);
    this._configuredInitialDpr = clamp(roundTo(requestedInitial), this.minDpr, this.maxDpr);
    this.dpr = this._initialDprForState();

    this.emaFrameMs = 0;
    this._emaPrimed = false;
    this._samples = 0;
    this._slowStreak = 0;
    this._fastStreak = 0;
    this.adjustments = 0;
    this.lastDirection = null;
    this.onChange = typeof options.onChange === 'function' ? options.onChange : null;
    this._detachEnvironment = null;
  }

  _initialDprForState() {
    const initial = this._configuredInitialDpr;
    return this._prefersReducedMotion && initial > this.reducedMotionDpr
      ? this.reducedMotionDpr
      : initial;
  }

  /* ── Public state accessors ───────────────────────────────────────────── */

  get currentDpr() {
    return this.dpr;
  }

  get ema() {
    return this.emaFrameMs;
  }

  get samples() {
    return this._samples;
  }

  get slowStreak() {
    return this._slowStreak;
  }

  get fastStreak() {
    return this._fastStreak;
  }

  get visible() {
    return this._visible;
  }

  set visible(value) {
    this.setVisible(value);
  }

  get prefersReducedMotion() {
    return this._prefersReducedMotion;
  }

  set prefersReducedMotion(value) {
    this.setPrefersReducedMotion(value);
  }

  /* ── Adaptation ───────────────────────────────────────────────────────── */

  _emit(direction) {
    this.adjustments += 1;
    this.lastDirection = direction;
    if (this.onChange) this.onChange(this.dpr, direction, this);
  }

  _stepDown() {
    const next = clamp(roundTo(this.dpr - this.step), this.minDpr, this.maxDpr);
    if (next >= this.dpr) return false;
    this.dpr = next;
    this._emit('downshift');
    return true;
  }

  _stepUp() {
    const next = clamp(roundTo(this.dpr + this.step), this.minDpr, this.maxDpr);
    if (next <= this.dpr) return false;
    this.dpr = next;
    this._emit('upshift');
    return true;
  }

  /** Explicitly step DPR down one notch (respects reduced motion / bounds). */
  downgrade() {
    if (this._prefersReducedMotion) return false;
    return this._stepDown();
  }

  /** Explicitly step DPR up one notch (respects reduced motion / bounds). */
  upgrade() {
    if (this._prefersReducedMotion) return false;
    return this._stepUp();
  }

  /**
   * Record one rendered frame duration in milliseconds.
   * Returns 'downshift', 'upshift', or null. Zero allocations on the hot path.
   * @param {number} dtMs
   * @returns {'downshift'|'upshift'|null}
   */
  record(dtMs) {
    if (typeof dtMs !== 'number' || !Number.isFinite(dtMs) || dtMs <= 0) return null;
    if (!this._visible) return null;

    if (!this._emaPrimed) {
      this.emaFrameMs = dtMs;
      this._emaPrimed = true;
    } else {
      this.emaFrameMs += this.emaAlpha * (dtMs - this.emaFrameMs);
    }
    this._samples += 1;

    if (this._prefersReducedMotion) {
      this._slowStreak = 0;
      this._fastStreak = 0;
      return null;
    }

    if (dtMs > this.slowFrameMs) {
      this._slowStreak += 1;
      this._fastStreak = 0;
      if (this._slowStreak >= this.downshiftFrames) {
        this._slowStreak = 0;
        if (this.dpr > this.minDpr) {
          this._stepDown();
          return 'downshift';
        }
      }
      return null;
    }

    if (dtMs < this.fastFrameMs) {
      this._fastStreak += 1;
      this._slowStreak = 0;
      if (this._fastStreak >= this.upshiftFrames) {
        this._fastStreak = 0;
        if (this.dpr < this.maxDpr) {
          this._stepUp();
          return 'upshift';
        }
      }
      return null;
    }

    // Dead band (11 ms..19 ms inclusive) breaks both streaks: hysteresis.
    this._slowStreak = 0;
    this._fastStreak = 0;
    return null;
  }

  observe(dtMs) {
    return this.record(dtMs);
  }

  frame(dtMs) {
    return this.record(dtMs);
  }

  update(dtMs) {
    return dtMs === undefined ? null : this.record(dtMs);
  }

  /**
   * Pause adaptation while the tab/app is hidden. Hidden gaps never count as
   * slow frames, and streaks restart when the surface becomes visible again.
   */
  setVisible(value) {
    const next = Boolean(value);
    if (next === this._visible) return this;
    this._visible = next;
    this._slowStreak = 0;
    this._fastStreak = 0;
    if (!next) this._emaPrimed = false;
    return this;
  }

  /** Accepts 'visible' / 'hidden' or a boolean. */
  setVisibility(state) {
    return this.setVisible(state === 'visible' || state === true);
  }

  /**
   * prefers-reduced-motion freezes adaptation and caps DPR at 1 (or maxDpr
   * when lower). Turning it off lets the normal 45-frame upshift path resume.
   */
  setPrefersReducedMotion(value) {
    const next = Boolean(value);
    if (next === this._prefersReducedMotion) return this;
    this._prefersReducedMotion = next;
    this._slowStreak = 0;
    this._fastStreak = 0;
    if (next && this.dpr > this.reducedMotionDpr) {
      this.dpr = this.reducedMotionDpr;
      this._emit('reduced-motion');
    }
    return this;
  }

  /**
   * Clamp a device pixel ratio to the current adaptive DPR cap.
   * @param {number} [deviceDpr]
   * @returns {number}
   */
  effectiveDpr(deviceDpr) {
    let ratio = finiteOr(deviceDpr, 1);
    if (ratio <= 0) ratio = 1;
    return Math.min(ratio, this.dpr);
  }

  snapshot() {
    return {
      dpr: this.dpr,
      minDpr: this.minDpr,
      maxDpr: this.maxDpr,
      step: this.step,
      emaWindow: this.emaWindow,
      emaAlpha: this.emaAlpha,
      emaFrameMs: this.emaFrameMs,
      samples: this._samples,
      slowStreak: this._slowStreak,
      fastStreak: this._fastStreak,
      adjustments: this.adjustments,
      lastDirection: this.lastDirection,
      visible: this._visible,
      prefersReducedMotion: this._prefersReducedMotion,
    };
  }

  getStats() {
    return this.snapshot();
  }

  reset() {
    this.dpr = this._initialDprForState();
    this.emaFrameMs = 0;
    this._emaPrimed = false;
    this._samples = 0;
    this._slowStreak = 0;
    this._fastStreak = 0;
    this.adjustments = 0;
    this.lastDirection = null;
    return this;
  }

  /* ── Optional browser environment wiring ──────────────────────────────── */

  /**
   * Observe prefers-reduced-motion and document.visibilityState on a
   * window-like object. Safe to call in headless environments (no-op).
   * @param {object} [environment=globalThis]
   */
  attachEnvironment(environment = globalThis) {
    this.detachEnvironment();
    const env = environment && typeof environment === 'object' ? environment : null;
    if (!env) return this;
    const cleanups = [];

    try {
      if (typeof env.matchMedia === 'function') {
        const query = env.matchMedia('(prefers-reduced-motion: reduce)');
        if (query) {
          this.prefersReducedMotion = Boolean(query.matches);
          const onMotionChange = (event) => {
            const matches = event && typeof event.matches === 'boolean'
              ? event.matches
              : Boolean(query.matches);
            this.prefersReducedMotion = matches;
          };
          if (typeof query.addEventListener === 'function') {
            query.addEventListener('change', onMotionChange);
            cleanups.push(() => query.removeEventListener('change', onMotionChange));
          } else if (typeof query.addListener === 'function') {
            query.addListener(onMotionChange);
            cleanups.push(() => query.removeListener(onMotionChange));
          }
        }
      }
    } catch {
      // Ignore restricted matchMedia implementations.
    }

    try {
      const doc = env.document;
      if (doc && typeof doc.addEventListener === 'function') {
        const onVisibilityChange = () => {
          this.visible = doc.visibilityState !== 'hidden';
        };
        doc.addEventListener('visibilitychange', onVisibilityChange);
        cleanups.push(() => doc.removeEventListener('visibilitychange', onVisibilityChange));
        onVisibilityChange();
      }
    } catch {
      // Ignore restricted document implementations.
    }

    this._detachEnvironment = () => {
      for (const cleanup of cleanups.splice(0)) {
        try {
          cleanup();
        } catch {
          // Ignore host listener teardown failures.
        }
      }
    };
    return this;
  }

  detachEnvironment() {
    if (typeof this._detachEnvironment === 'function') {
      const detach = this._detachEnvironment;
      this._detachEnvironment = null;
      detach();
    }
    return this;
  }

  /**
   * Build a governor seeded from a browser-like environment. Does not touch
   * globals beyond the provided environment object.
   * @param {object} [environment=globalThis]
   * @param {object} [options]
   */
  static fromEnvironment(environment = globalThis, options = {}) {
    const env = environment && typeof environment === 'object' ? environment : {};
    const opts = options && typeof options === 'object' ? options : {};
    let prefersReducedMotion = false;
    let visible = true;
    try {
      if (typeof env.matchMedia === 'function') {
        const query = env.matchMedia('(prefers-reduced-motion: reduce)');
        prefersReducedMotion = Boolean(query && query.matches);
      }
    } catch {
      // Default to motion enabled.
    }
    try {
      const doc = env.document;
      if (doc && typeof doc.visibilityState === 'string') {
        visible = doc.visibilityState !== 'hidden';
      }
    } catch {
      // Default to visible.
    }
    const governor = new AdaptiveDprGovernor({
      ...opts,
      prefersReducedMotion,
      visible,
    });
    governor.attachEnvironment(env);
    return governor;
  }
}

/* ── DirtyFrameScheduler ─────────────────────────────────────────────────── */

const FNV_OFFSET = 0x811c9dc5;
const FNV_PRIME = 0x01000193;

/** Deterministic 32-bit FNV-1a hash of a scene signature string. */
export function hashSceneSignature(signature) {
  const text = typeof signature === 'string' ? signature : String(signature ?? '');
  let hash = FNV_OFFSET;
  for (let i = 0; i < text.length; i += 1) {
    hash ^= text.charCodeAt(i);
    hash = Math.imul(hash, FNV_PRIME);
  }
  return hash >>> 0;
}

const normalizeActiveAnim = (value) => {
  if (value === false || value === null || value === undefined || value === 0 || value === '') {
    return '';
  }
  return typeof value === 'string' ? value : String(value);
};

const quantize = (value, epsilon) => {
  const q = Math.round(value / epsilon);
  return q === 0 ? 0 : q;
};

export class DirtyFrameScheduler {
  /**
   * @param {object} [options]
   * @param {number} [options.yawEpsilon=0.0005] Radians per signature bucket.
   * @param {number} [options.pitchEpsilon=0.0005] Radians per signature bucket.
   * @param {number} [options.dimEpsilon=0.002] Dim level per signature bucket.
   */
  constructor(options = {}) {
    if (!options || typeof options !== 'object') options = {};
    const epsilon = options.epsilon && typeof options.epsilon === 'object' ? options.epsilon : {};
    this.yawEpsilon = positiveOr(options.yawEpsilon ?? epsilon.yaw, DEFAULT_SCENE_EPSILON.yaw);
    this.pitchEpsilon = positiveOr(options.pitchEpsilon ?? epsilon.pitch, DEFAULT_SCENE_EPSILON.pitch);
    this.dimEpsilon = positiveOr(options.dimEpsilon ?? epsilon.dim, DEFAULT_SCENE_EPSILON.dim);
    this.reset();
  }

  static hashSignature(signature) {
    return hashSceneSignature(signature);
  }

  _normalize(state) {
    const src = state && typeof state === 'object' ? state : {};
    const yaw = finiteOr(src.yaw, 0);
    const pitch = finiteOr(src.pitch, 0);
    const dim = finiteOr(src.dim, 0);
    const panelCount = Math.max(0, Math.trunc(finiteOr(src.panelCount, 0)));
    const activeAnim = normalizeActiveAnim(src.activeAnim);
    const qYaw = quantize(yaw, this.yawEpsilon);
    const qPitch = quantize(pitch, this.pitchEpsilon);
    const qDim = quantize(dim, this.dimEpsilon);
    const signature = `${qYaw}|${qPitch}|${qDim}|${panelCount}|${activeAnim}`;
    return {
      qYaw,
      qPitch,
      qDim,
      panelCount,
      activeAnim,
      animating: activeAnim !== '',
      signature,
      hash: hashSceneSignature(signature),
    };
  }

  /** Canonical quantized scene signature string. */
  signature(state = {}) {
    return this._normalize(state).signature;
  }

  /** Deterministic 32-bit hash of the current scene signature. */
  hash(state = {}) {
    return this._normalize(state).hash;
  }

  /**
   * Evaluate whether this frame requires a redraw.
   * @param {object} [state]
   * @returns {{draw: boolean, skipped: boolean, reason: string, signature: string,
   *   hash: number, changedFields: string[], activeAnim: boolean}}
   */
  evaluate(state = {}) {
    const next = this._normalize(state);
    const prev = this._last;
    this._frames += 1;

    let changedFields = [];
    if (prev) {
      if (prev.qYaw !== next.qYaw) changedFields.push('yaw');
      if (prev.qPitch !== next.qPitch) changedFields.push('pitch');
      if (prev.qDim !== next.qDim) changedFields.push('dim');
      if (prev.panelCount !== next.panelCount) changedFields.push('panelCount');
      if (prev.activeAnim !== next.activeAnim) changedFields.push('activeAnim');
    }

    let reason;
    let draw;
    if (!prev) {
      reason = 'initial';
      draw = true;
    } else if (next.animating) {
      reason = 'animation';
      draw = true;
    } else if (this._forced) {
      reason = 'forced';
      draw = true;
    } else if (prev.signature !== next.signature) {
      reason = 'changed';
      draw = true;
    } else {
      reason = 'static';
      draw = false;
    }

    this._forced = false;
    this._last = {
      qYaw: next.qYaw,
      qPitch: next.qPitch,
      qDim: next.qDim,
      panelCount: next.panelCount,
      activeAnim: next.activeAnim,
      signature: next.signature,
    };
    if (draw) this._drawn += 1;
    else this._skipped += 1;

    return {
      draw,
      skipped: !draw,
      reason,
      signature: next.signature,
      hash: next.hash,
      changedFields,
      activeAnim: next.animating,
    };
  }

  /** Convenience boolean wrapper around evaluate(). */
  shouldDraw(state = {}) {
    return this.evaluate(state).draw;
  }

  check(state = {}) {
    return this.evaluate(state);
  }

  update(state = {}) {
    return this.evaluate(state);
  }

  /** Force the next evaluated frame to draw (pointer/gesture/resize wake). */
  markDirty() {
    this._forced = true;
    return this;
  }

  wake() {
    return this.markDirty();
  }

  invalidate() {
    return this.markDirty();
  }

  get frames() {
    return this._frames;
  }

  get drawn() {
    return this._drawn;
  }

  get skipped() {
    return this._skipped;
  }

  get skipRate() {
    return this._frames > 0 ? this._skipped / this._frames : 0;
  }

  get lastSignature() {
    return this._last ? this._last.signature : null;
  }

  snapshot() {
    return {
      frames: this._frames,
      drawn: this._drawn,
      skipped: this._skipped,
      skipRate: this.skipRate,
      lastSignature: this.lastSignature,
    };
  }

  getStats() {
    return this.snapshot();
  }

  reset() {
    this._last = null;
    this._forced = false;
    this._frames = 0;
    this._drawn = 0;
    this._skipped = 0;
    return this;
  }
}

/* ── BoundedLruResourceCache ─────────────────────────────────────────────── */

const normalizeEntryBytes = (size) => {
  let bytes = size;
  if (bytes && typeof bytes === 'object') bytes = bytes.bytes;
  if (bytes === undefined) return 1;
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes < 0) {
    throw new RangeError('BoundedLruResourceCache entry size must be a non-negative finite number');
  }
  return bytes;
};

export class BoundedLruResourceCache {
  /**
   * @param {object|number} [options]
   * @param {number} [options.maxEntries=128] Maximum retained entries (alias: capacity).
   * @param {number} [options.maxBytes=Infinity] Byte budget across all entries.
   * @param {Function} [options.onEvict] Called as (key, value, bytes, reason).
   */
  constructor(options = {}) {
    if (typeof options === 'number') options = { maxEntries: options };
    if (!options || typeof options !== 'object') options = {};

    const maxEntries = options.maxEntries ?? options.capacity ?? DEFAULT_LRU_CAPACITY;
    if (maxEntries !== Infinity && (!Number.isInteger(maxEntries) || maxEntries < 1)) {
      throw new RangeError('BoundedLruResourceCache maxEntries must be a positive integer or Infinity');
    }
    const maxBytes = options.maxBytes ?? Infinity;
    if (maxBytes !== Infinity && (typeof maxBytes !== 'number' || !Number.isFinite(maxBytes) || maxBytes <= 0)) {
      throw new RangeError('BoundedLruResourceCache maxBytes must be a positive number or Infinity');
    }

    this.maxEntries = maxEntries;
    this.maxBytes = maxBytes;
    this.onEvict = typeof options.onEvict === 'function' ? options.onEvict : null;

    this._entries = new Map();
    this._bytes = 0;
    this._resetCounters();
  }

  _resetCounters() {
    this._hits = 0;
    this._misses = 0;
    this._evictions = 0;
    this._sets = 0;
    this._oversizeSkips = 0;
  }

  get size() {
    return this._entries.size;
  }

  get bytes() {
    return this._bytes;
  }

  get hits() {
    return this._hits;
  }

  get misses() {
    return this._misses;
  }

  get lookups() {
    return this._hits + this._misses;
  }

  get hitRate() {
    const lookups = this._hits + this._misses;
    return lookups > 0 ? this._hits / lookups : 0;
  }

  get missRate() {
    const lookups = this._hits + this._misses;
    return lookups > 0 ? this._misses / lookups : 0;
  }

  get evictions() {
    return this._evictions;
  }

  get sets() {
    return this._sets;
  }

  get oversizeSkips() {
    return this._oversizeSkips;
  }

  _touch(key, entry) {
    // Map preserves insertion order: delete + set moves the key to MRU.
    this._entries.delete(key);
    this._entries.set(key, entry);
  }

  _notifyEvict(key, value, bytes, reason) {
    if (this.onEvict) this.onEvict(key, value, bytes, reason);
  }

  _evictOverflow() {
    while (this._entries.size > this.maxEntries || this._bytes > this.maxBytes) {
      const oldest = this._entries.keys().next();
      if (oldest.done) break;
      const key = oldest.value;
      const entry = this._entries.get(key);
      const reason = this._entries.size > this.maxEntries ? 'capacity' : 'bytes';
      this._entries.delete(key);
      this._bytes = Math.max(0, this._bytes - entry.bytes);
      this._evictions += 1;
      this._notifyEvict(key, entry.value, entry.bytes, reason);
    }
  }

  /** Look up a key, updating LRU recency and hit/miss counters. */
  get(key) {
    const entry = this._entries.get(key);
    if (entry === undefined) {
      this._misses += 1;
      return undefined;
    }
    this._hits += 1;
    this._touch(key, entry);
    return entry.value;
  }

  /** Look up without touching recency or statistics. */
  peek(key) {
    const entry = this._entries.get(key);
    return entry === undefined ? undefined : entry.value;
  }

  /** Membership check without touching recency or statistics. */
  has(key) {
    return this._entries.has(key);
  }

  /**
   * Insert or refresh an entry. Deterministically evicts LRU entries until
   * both maxEntries and maxBytes budgets hold. Returns true if stored.
   * @param {*} key
   * @param {*} value
   * @param {number|{bytes: number}} [size=1]
   */
  set(key, value, size = 1) {
    const bytes = normalizeEntryBytes(size);
    const existed = this._entries.has(key);
    const previous = existed ? this._entries.get(key) : null;
    if (existed) {
      this._entries.delete(key);
      this._bytes = Math.max(0, this._bytes - previous.bytes);
    }

    if (bytes > this.maxBytes) {
      this._oversizeSkips += 1;
      if (existed) {
        this._evictions += 1;
        this._notifyEvict(key, previous.value, previous.bytes, 'oversize');
      }
      return false;
    }

    this._entries.set(key, { value, bytes });
    this._bytes += bytes;
    this._sets += 1;
    this._evictOverflow();
    return this._entries.has(key);
  }

  /**
   * Return the cached value or compute, store and return it on a miss.
   * @param {*} key
   * @param {Function|*} factory Called as factory(key) on a miss.
   * @param {number|{bytes: number}|Function} [size=1]
   */
  getOrCreate(key, factory, size = 1) {
    const entry = this._entries.get(key);
    if (entry !== undefined) {
      this._hits += 1;
      this._touch(key, entry);
      return entry.value;
    }
    this._misses += 1;
    const value = typeof factory === 'function' ? factory(key) : factory;
    const bytes = typeof size === 'function' ? size(key, value) : size;
    this.set(key, value, bytes);
    return value;
  }

  /** Promote an existing key to MRU without affecting hit/miss stats. */
  touch(key) {
    const entry = this._entries.get(key);
    if (entry === undefined) return false;
    this._touch(key, entry);
    return true;
  }

  delete(key) {
    const entry = this._entries.get(key);
    if (entry === undefined) return false;
    this._entries.delete(key);
    this._bytes = Math.max(0, this._bytes - entry.bytes);
    return true;
  }

  /** Keys ordered least-recently-used → most-recently-used. */
  keys() {
    return [...this._entries.keys()];
  }

  values() {
    return [...this._entries.values()].map((entry) => entry.value);
  }

  entries() {
    return [...this._entries.entries()].map(([key, entry]) => [key, entry.value]);
  }

  /** Remove all entries while leaving metrics intact. */
  clear() {
    this._entries.clear();
    this._bytes = 0;
    return this;
  }

  resetStats() {
    this._resetCounters();
    return this;
  }

  /** Remove all entries and zero metrics. */
  reset() {
    this.clear();
    this._resetCounters();
    return this;
  }

  snapshot() {
    return {
      size: this._entries.size,
      maxEntries: this.maxEntries,
      bytes: this._bytes,
      maxBytes: this.maxBytes,
      hits: this._hits,
      misses: this._misses,
      lookups: this.lookups,
      hitRate: this.hitRate,
      missRate: this.missRate,
      evictions: this._evictions,
      sets: this._sets,
      oversizeSkips: this._oversizeSkips,
    };
  }

  getStats() {
    return this.snapshot();
  }

  stats() {
    return this.snapshot();
  }
}

const formatKeyNumber = (value) => {
  const n = finiteOr(value, Number.NaN);
  if (!Number.isFinite(n)) return String(value);
  return String(roundTo(n, 4));
};

const formatKeyPart = (value) => {
  if (typeof value === 'string') return value;
  if (typeof value === 'number') return formatKeyNumber(value);
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
};

/** Deterministic cache-key builders for common Canvas2D resource classes. */
export const resourceCacheKey = Object.freeze({
  radialGradient(cx, cy, radius, innerRadius = 0, stops = '') {
    return `radialGradient:${formatKeyNumber(cx)},${formatKeyNumber(cy)},${formatKeyNumber(radius)},`
      + `${formatKeyNumber(innerRadius)}|${formatKeyPart(stops)}`;
  },
  glyphMetrics(char, font = '') {
    return `glyphMetrics:${formatKeyPart(font)}|${String(char)}`;
  },
  panelPath(panelId, width, height, radius = 0, pose = '') {
    return `panelPath:${String(panelId)}:${formatKeyNumber(width)}x${formatKeyNumber(height)}`
      + `@${formatKeyNumber(radius)}|${formatKeyPart(pose)}`;
  },
});

/** Build the three bounded resource caches used by the Canvas2D renderer. */
export function createRendererResourceCaches(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const prefsFor = (name, fallbackCapacity) => {
    const override = opts[name] && typeof opts[name] === 'object' ? opts[name] : {};
    return { capacity: fallbackCapacity, ...override };
  };
  return {
    radialGradients: new BoundedLruResourceCache(
      prefsFor('radialGradients', DEFAULT_RESOURCE_CACHE_CAPACITIES.radialGradients),
    ),
    glyphMetrics: new BoundedLruResourceCache(
      prefsFor('glyphMetrics', DEFAULT_RESOURCE_CACHE_CAPACITIES.glyphMetrics),
    ),
    projectedPanelPaths: new BoundedLruResourceCache(
      prefsFor('projectedPanelPaths', DEFAULT_RESOURCE_CACHE_CAPACITIES.projectedPanelPaths),
    ),
  };
}

/* ── createRendererPerfTelemetry ─────────────────────────────────────────── */

export function createRendererPerfTelemetry(options = {}) {
  if (!options || typeof options !== 'object') options = {};

  const requestedCapacity = finiteOr(options.capacity ?? options.sampleCapacity, DEFAULT_TELEMETRY_CAPACITY);
  const capacity = Number.isFinite(requestedCapacity) && requestedCapacity >= 1
    ? Math.floor(requestedCapacity)
    : DEFAULT_TELEMETRY_CAPACITY;

  const samples = new Float64Array(capacity);
  const scratch = new Float64Array(capacity);
  let head = 0;
  let count = 0;
  let sum = 0;
  let version = 0;
  let sortedVersion = -1;
  let localSkipped = 0;

  let governor = options.governor ?? options.dprGovernor ?? null;
  let cache = options.cache ?? null;
  let scheduler = options.scheduler ?? null;
  const initialDpr = positiveOr(options.dpr ?? options.initialDpr, 1);
  let dprOverride = null;
  let cacheHitRateOverride = null;

  const recordFrame = (dtMs) => {
    if (typeof dtMs !== 'number' || !Number.isFinite(dtMs) || dtMs <= 0) return false;
    if (count === capacity) {
      sum -= samples[head];
    } else {
      count += 1;
    }
    samples[head] = dtMs;
    sum += dtMs;
    head = (head + 1) % capacity;
    version += 1;
    return true;
  };

  const sortScratch = () => {
    if (sortedVersion === version) return;
    for (let i = 0; i < count; i += 1) {
      scratch[i] = samples[(head - count + i + capacity) % capacity];
    }
    scratch.subarray(0, count).sort();
    sortedVersion = version;
  };

  const percentile = (fraction) => {
    if (count === 0) return 0;
    sortScratch();
    const index = Math.min(count - 1, Math.max(0, Math.ceil(fraction * count) - 1));
    return scratch[index];
  };

  const currentFps = () => (count > 0 && sum > 0 ? (count * 1000) / sum : 0);

  const currentDpr = () => {
    if (dprOverride !== null) return dprOverride;
    if (governor && Number.isFinite(Number(governor.dpr))) return Number(governor.dpr);
    return initialDpr;
  };

  const currentCacheHitRate = () => {
    if (cacheHitRateOverride !== null) return cacheHitRateOverride;
    if (cache && Number.isFinite(Number(cache.hitRate))) return clamp01(Number(cache.hitRate));
    return 0;
  };

  const currentSkippedFrames = () => {
    const schedulerSkipped = scheduler && Number.isFinite(Number(scheduler.skipped))
      ? Math.max(0, Number(scheduler.skipped))
      : 0;
    return localSkipped + schedulerSkipped;
  };

  const recordSkip = (amount = 1) => {
    const n = finiteOr(amount, 0);
    if (n > 0) localSkipped += Math.max(1, Math.floor(n));
    return localSkipped;
  };

  const snapshot = () => {
    const fps = currentFps();
    const p95Ms = percentile(0.95);
    const p99Ms = percentile(0.99);
    const dpr = currentDpr();
    const cacheHitRate = currentCacheHitRate();
    const skippedFrames = currentSkippedFrames();
    const totalFrames = count + skippedFrames;
    const skipRate = totalFrames > 0 ? skippedFrames / totalFrames : 0;
    const hud = `${fps.toFixed(1)}fps p95 ${p95Ms.toFixed(1)}ms p99 ${p99Ms.toFixed(1)}ms `
      + `dpr ${dpr.toFixed(2)} skip ${skippedFrames} (${(skipRate * 100).toFixed(1)}%) `
      + `cache ${(cacheHitRate * 100).toFixed(0)}%`;
    return {
      fps,
      p95Ms,
      p99Ms,
      frames: count,
      skippedFrames,
      totalFrames,
      skipRate,
      dpr,
      cacheHitRate,
      hud,
    };
  };

  const telemetry = {
    capacity,

    recordFrame,
    record: recordFrame,
    frame: recordFrame,

    recordSkip,
    skip: recordSkip,

    /** Override reported DPR with a number or object exposing .dpr; null clears. */
    setDpr(value) {
      if (value === null || value === undefined) {
        dprOverride = null;
        return telemetry;
      }
      const n = typeof value === 'object' ? Number(value.dpr) : Number(value);
      if (Number.isFinite(n) && n > 0) dprOverride = n;
      return telemetry;
    },

    /** Override reported cache hit rate (clamped 0..1); null clears. */
    setCacheHitRate(value) {
      if (value === null || value === undefined) {
        cacheHitRateOverride = null;
        return telemetry;
      }
      const n = typeof value === 'object' ? Number(value.hitRate) : Number(value);
      if (Number.isFinite(n)) cacheHitRateOverride = clamp01(n);
      return telemetry;
    },

    /** Attach live governor / cache / scheduler sources for snapshot(). */
    attach(links = {}) {
      if (!links || typeof links !== 'object') return telemetry;
      if ('governor' in links) governor = links.governor ?? null;
      if ('dprGovernor' in links) governor = links.dprGovernor ?? null;
      if ('cache' in links) cache = links.cache ?? null;
      if ('scheduler' in links) scheduler = links.scheduler ?? null;
      return telemetry;
    },

    snapshot,
    getSnapshot: snapshot,

    reset() {
      samples.fill(0);
      scratch.fill(0);
      head = 0;
      count = 0;
      sum = 0;
      version += 1;
      sortedVersion = -1;
      localSkipped = 0;
      return telemetry;
    },

    resetStats() {
      return telemetry.reset();
    },

    get governor() {
      return governor;
    },

    get cache() {
      return cache;
    },

    get scheduler() {
      return scheduler;
    },

    get frames() {
      return count;
    },

    get fps() {
      return currentFps();
    },

    get p95() {
      return percentile(0.95);
    },

    get p99() {
      return percentile(0.99);
    },

    get p95Ms() {
      return percentile(0.95);
    },

    get p99Ms() {
      return percentile(0.99);
    },

    get skippedFrames() {
      return currentSkippedFrames();
    },

    get dpr() {
      return currentDpr();
    },

    get cacheHitRate() {
      return currentCacheHitRate();
    },

    get hud() {
      return snapshot().hud;
    },
  };

  return telemetry;
}
