// Blood Aura — Zero-Overhead Web Frame-Time Ring Buffer & Adaptive DPR/Quality Governor
//
// Headless-safe ES module. Pure data + math only; no DOM access at import time.
// Browser integration (requestAnimationFrame) is opt-in through start().
//
// FrameTimeRing keeps a fixed Float64Array window of frame durations and never
// allocates while recording. Statistics are computed from a preallocated
// scratch buffer (sorted lazily and cached until the next sample).
//
// AdaptiveQualityGovernor watches the rolling p95 frame time and trades render
// quality for frame rate with strict hysteresis:
//   - p95 > highP95Ms (18.5 ms)  -> step quality down
//   - p95 < lowP95Ms  (12 ms)    -> step quality up
//   - 12 ms <= p95 <= 18.5 ms    -> dead band, hold steady
// Every change starts a cooldown window (measured in accumulated frame time)
// so the governor cannot oscillate frame-over-frame.

export const DEFAULT_RING_CAPACITY = 120;
export const JANK_THRESHOLD_MS = 25;
export const HIGH_P95_MS = 18.5;
export const LOW_P95_MS = 12;

export const QUALITY_LIMITS = Object.freeze({
  dprCap: Object.freeze({ min: 1.0, max: 2.0 }),
  particleScale: Object.freeze({ min: 0.25, max: 1.0 }),
  glowPasses: Object.freeze({ min: 1, max: 2 }),
  curveSegments: Object.freeze({ min: 8, max: 24 }),
});

export const DEFAULT_QUALITY = Object.freeze({
  dprCap: 2.0,
  particleScale: 1.0,
  glowPasses: 2,
  curveSegments: 24,
});

export const PERF_THRESHOLDS = Object.freeze({
  highP95Ms: HIGH_P95_MS,
  lowP95Ms: LOW_P95_MS,
  jankThresholdMs: JANK_THRESHOLD_MS,
});

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const roundTo = (value, places = 4) => {
  const factor = 10 ** places;
  return Math.round((value + Number.EPSILON) * factor) / factor;
};

/* ── FrameTimeRing ───────────────────────────────────────────────────────── */

export class FrameTimeRing {
  /**
   * @param {number} [capacity=120] Fixed number of frame samples to retain.
   * @param {number} [jankThresholdMs=25] Frames slower than this count as jank.
   */
  constructor(capacity = DEFAULT_RING_CAPACITY, jankThresholdMs = JANK_THRESHOLD_MS) {
    const n = Math.floor(Number(capacity));
    if (!Number.isFinite(n) || n < 1) {
      throw new RangeError('FrameTimeRing capacity must be a positive integer');
    }
    const jank = Number(jankThresholdMs);
    this.capacity = n;
    this.jankThresholdMs = Number.isFinite(jank) && jank > 0 ? jank : JANK_THRESHOLD_MS;
    this._samples = new Float64Array(n);
    this._scratch = new Float64Array(n);
    this._head = 0;
    this._count = 0;
    this._sum = 0;
    this._jankCount = 0;
    this._evicted = 0;
    this._version = 0;
    this._scratchVersion = -1;
  }

  get count() {
    return this._count;
  }

  get length() {
    return this._count;
  }

  get isEmpty() {
    return this._count === 0;
  }

  /**
   * Append a frame duration in milliseconds. Non-positive / non-finite values
   * are ignored. Returns true when a sample was recorded. Zero allocations.
   * @param {number} dtMs
   * @returns {boolean}
   */
  record(dtMs) {
    if (typeof dtMs !== 'number' || !Number.isFinite(dtMs) || dtMs <= 0) {
      return false;
    }
    // Zero cannot be a sample, so it also marks a growing window.
    let evicted = 0;
    if (this._count === this.capacity) {
      evicted = this._samples[this._head];
      this._sum -= evicted;
      if (evicted > this.jankThresholdMs) this._jankCount -= 1;
    } else {
      this._count += 1;
    }
    this._samples[this._head] = dtMs;
    if (dtMs > this.jankThresholdMs) this._jankCount += 1;
    this._sum += dtMs;
    this._head = (this._head + 1) % this.capacity;
    this._version += 1;
    this._evicted = evicted;
    return true;
  }

  /** Average frames per second across the retained window. */
  get fps() {
    if (this._count === 0 || this._sum <= 0) return 0;
    return (this._count * 1000) / this._sum;
  }

  /** Mean frame duration in milliseconds across the retained window. */
  get mean() {
    if (this._count === 0) return 0;
    return this._sum / this._count;
  }

  _lowerBoundScratch(value, length) {
    const scratch = this._scratch;
    let lo = 0;
    let hi = length;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (scratch[mid] < value) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  }

  // If only one sample changed since the last percentile read, move the
  // intervening range just once. Recording stays O(1) even during cooldowns.
  _updateScratch(value) {
    const { _scratch: scratch, _evicted: evicted, _count: count } = this;
    if (evicted === value) return;
    const length = evicted ? count : count - 1;
    const from = evicted ? this._lowerBoundScratch(evicted, length) : length;
    let to = this._lowerBoundScratch(value, length);
    if (from < to) {
      to -= 1;
      scratch.copyWithin(from, from + 1, to + 1);
    } else if (from > to) {
      scratch.copyWithin(to + 1, to, from);
    }
    scratch[to] = value;
  }

  _sortScratch() {
    if (this._scratchVersion === this._version) return;
    const { _scratch: scratch, _samples: samples, _count: count, _head: head } = this;
    if (this._scratchVersion === this._version - 1) {
      this._updateScratch(samples[head === 0 ? this.capacity - 1 : head - 1]);
    } else {
      // Only the live prefix matters before the first wrap. After it the
      // entire ring is live and sorting does not need chronological order.
      scratch.set(samples);
      if (count < this.capacity) scratch.fill(Infinity, count);
      scratch.sort();
    }
    this._scratchVersion = this._version;
  }

  _quantile(fraction) {
    if (this._count === 0) return 0;
    this._sortScratch();
    const index = Math.min(this._count - 1, Math.max(0, Math.ceil(fraction * this._count) - 1));
    return this._scratch[index];
  }

  get p50() {
    return this._quantile(0.5);
  }

  get p95() {
    return this._quantile(0.95);
  }

  get p99() {
    return this._quantile(0.99);
  }

  /** Fraction of samples slower than jankThresholdMs (0..1). */
  get jankRatio() {
    if (this._count === 0) return 0;
    return this._jankCount / this._count;
  }

  /** Oldest-to-newest copy of the retained samples (allocates). */
  toArray() {
    const out = new Array(this._count);
    const n = this.capacity;
    for (let i = 0; i < this._count; i += 1) {
      out[i] = this._samples[(this._head - this._count + i + n) % n];
    }
    return out;
  }

  getStats() {
    return {
      count: this._count,
      capacity: this.capacity,
      fps: this.fps,
      mean: this.mean,
      p50: this.p50,
      p95: this.p95,
      p99: this.p99,
      jankRatio: this.jankRatio,
    };
  }

  stats() {
    return this.getStats();
  }

  reset() {
    this._samples.fill(0);
    this._head = 0;
    this._count = 0;
    this._sum = 0;
    this._jankCount = 0;
    this._version += 1;
    this._scratchVersion = -1;
    return this;
  }
}

/* ── AdaptiveQualityGovernor ─────────────────────────────────────────────── */

export class AdaptiveQualityGovernor {
  /**
   * @param {object|FrameTimeRing} [options]
   */
  constructor(options = {}) {
    if (options instanceof FrameTimeRing) options = { ring: options };
    if (!options || typeof options !== 'object') options = {};

    this.highP95Ms = Number.isFinite(Number(options.highP95Ms))
      ? Number(options.highP95Ms)
      : HIGH_P95_MS;
    this.lowP95Ms = Number.isFinite(Number(options.lowP95Ms))
      ? Number(options.lowP95Ms)
      : LOW_P95_MS;
    this.cooldownMs = Number.isFinite(Number(options.cooldownMs))
      ? Math.max(0, Number(options.cooldownMs))
      : 1000;
    this.minSamples = Number.isFinite(Number(options.minSamples))
      ? Math.max(1, Math.floor(Number(options.minSamples)))
      : 10;

    this.dprStep = Number.isFinite(Number(options.dprStep))
      ? Math.max(0.001, Number(options.dprStep))
      : 0.125;
    this.particleStep = Number.isFinite(Number(options.particleStep))
      ? Math.max(0.001, Number(options.particleStep))
      : 0.125;
    this.curveStep = Number.isFinite(Number(options.curveStep))
      ? Math.max(1, Math.floor(Number(options.curveStep)))
      : 2;
    this.glowStep = 1;

    this.ring = options.ring instanceof FrameTimeRing
      ? options.ring
      : new FrameTimeRing(options.capacity ?? DEFAULT_RING_CAPACITY, options.jankThresholdMs);

    this.dprCap = options.dprCap ?? DEFAULT_QUALITY.dprCap;
    this.particleScale = options.particleScale ?? DEFAULT_QUALITY.particleScale;
    this.glowPasses = options.glowPasses ?? DEFAULT_QUALITY.glowPasses;
    this.curveSegments = options.curveSegments ?? DEFAULT_QUALITY.curveSegments;
    this.clamp();

    this._initialQuality = this.getQuality();
    this._cooldownRemainingMs = 0;
    this._elapsedMs = 0;
    this.adjustments = 0;
    this.lastDirection = null;
    this.onChange = typeof options.onChange === 'function' ? options.onChange : null;
  }

  get quality() {
    return this.getQuality();
  }

  get cooldownRemainingMs() {
    return this._cooldownRemainingMs;
  }

  get p95() {
    return this.ring.p95;
  }

  _requiredSamples() {
    return Math.min(this.minSamples, this.ring.capacity);
  }

  _qualitySignature() {
    return `${this.dprCap}|${this.particleScale}|${this.glowPasses}|${this.curveSegments}`;
  }

  /** Clamp all quality knobs into their documented ranges. */
  clamp() {
    const numeric = (value, fallback) => (Number.isFinite(Number(value)) ? Number(value) : fallback);
    this.dprCap = roundTo(
      clamp(numeric(this.dprCap, DEFAULT_QUALITY.dprCap), QUALITY_LIMITS.dprCap.min, QUALITY_LIMITS.dprCap.max),
    );
    this.particleScale = roundTo(
      clamp(
        numeric(this.particleScale, DEFAULT_QUALITY.particleScale),
        QUALITY_LIMITS.particleScale.min,
        QUALITY_LIMITS.particleScale.max,
      ),
    );
    this.glowPasses = Math.round(
      clamp(
        numeric(this.glowPasses, DEFAULT_QUALITY.glowPasses),
        QUALITY_LIMITS.glowPasses.min,
        QUALITY_LIMITS.glowPasses.max,
      ),
    );
    this.curveSegments = Math.round(
      clamp(
        numeric(this.curveSegments, DEFAULT_QUALITY.curveSegments),
        QUALITY_LIMITS.curveSegments.min,
        QUALITY_LIMITS.curveSegments.max,
      ),
    );
    return this;
  }

  getQuality() {
    return {
      dprCap: this.dprCap,
      particleScale: this.particleScale,
      glowPasses: this.glowPasses,
      curveSegments: this.curveSegments,
    };
  }

  setQuality(partial = {}) {
    if (partial && typeof partial === 'object') {
      if (partial.dprCap !== undefined) this.dprCap = partial.dprCap;
      if (partial.particleScale !== undefined) this.particleScale = partial.particleScale;
      if (partial.glowPasses !== undefined) this.glowPasses = partial.glowPasses;
      if (partial.curveSegments !== undefined) this.curveSegments = partial.curveSegments;
      this.clamp();
    }
    return this.getQuality();
  }

  _finishAdjustment(direction, before) {
    this.clamp();
    const changed = this._qualitySignature() !== before;
    if (!changed) return false;
    this._cooldownRemainingMs = this.cooldownMs;
    this.adjustments += 1;
    this.lastDirection = direction;
    if (this.onChange) this.onChange(this.getQuality(), direction, this);
    return true;
  }

  /** Step render quality down one notch. Returns true if anything changed. */
  downgrade() {
    const before = this._qualitySignature();
    this.dprCap -= this.dprStep;
    this.particleScale -= this.particleStep;
    this.glowPasses -= this.glowStep;
    this.curveSegments -= this.curveStep;
    return this._finishAdjustment('downgrade', before);
  }

  /** Step render quality up one notch. Returns true if anything changed. */
  upgrade() {
    const before = this._qualitySignature();
    this.dprCap += this.dprStep;
    this.particleScale += this.particleStep;
    this.glowPasses += this.glowStep;
    this.curveSegments += this.curveStep;
    return this._finishAdjustment('upgrade', before);
  }

  /**
   * Evaluate the rolling p95 against hysteresis thresholds and cooldown.
   * Returns 'downgrade', 'upgrade', or null.
   */
  evaluate() {
    if (this.ring.count < this._requiredSamples()) return null;
    if (this._cooldownRemainingMs > 0) return null;
    const p95 = this.ring.p95;
    if (p95 > this.highP95Ms) {
      if (this.downgrade()) return 'downgrade';
      this._cooldownRemainingMs = this.cooldownMs;
      return null;
    }
    if (p95 < this.lowP95Ms) {
      if (this.upgrade()) return 'upgrade';
      this._cooldownRemainingMs = this.cooldownMs;
      return null;
    }
    return null;
  }

  /**
   * Record a frame duration (ms), advance cooldown, and evaluate quality.
   * Returns 'downgrade', 'upgrade', or null. Zero allocations on the hot path.
   */
  record(dtMs) {
    if (!this.ring.record(dtMs)) return null;
    this._elapsedMs += dtMs;
    if (this._cooldownRemainingMs > 0) {
      this._cooldownRemainingMs = Math.max(0, this._cooldownRemainingMs - dtMs);
    }
    return this.evaluate();
  }

  observe(dtMs) {
    return this.record(dtMs);
  }

  update(dtMs) {
    return dtMs === undefined ? this.evaluate() : this.record(dtMs);
  }

  reset() {
    this.ring.reset();
    this.dprCap = this._initialQuality.dprCap;
    this.particleScale = this._initialQuality.particleScale;
    this.glowPasses = this._initialQuality.glowPasses;
    this.curveSegments = this._initialQuality.curveSegments;
    this._cooldownRemainingMs = 0;
    this._elapsedMs = 0;
    this.adjustments = 0;
    this.lastDirection = null;
    return this;
  }
}

/* ── createPerfMonitor ───────────────────────────────────────────────────── */

export function createPerfMonitor(options = {}) {
  if (!options || typeof options !== 'object') options = {};

  const ring = options.ring instanceof FrameTimeRing
    ? options.ring
    : new FrameTimeRing(
      options.capacity ?? DEFAULT_RING_CAPACITY,
      options.jankThresholdMs ?? JANK_THRESHOLD_MS,
    );

  const governorOverrides = options.governor && typeof options.governor === 'object'
    ? options.governor
    : {};
  const onChange = governorOverrides.onChange
    ?? options.onQualityChange
    ?? options.onChange
    ?? null;

  const governor = new AdaptiveQualityGovernor({
    highP95Ms: options.highP95Ms,
    lowP95Ms: options.lowP95Ms,
    cooldownMs: options.cooldownMs,
    minSamples: options.minSamples,
    ...governorOverrides,
    ring,
    onChange: typeof onChange === 'function' ? onChange : null,
  });

  const win = options.window ?? (typeof window !== 'undefined' ? window : null);
  const raf = typeof options.requestAnimationFrame === 'function'
    ? options.requestAnimationFrame
    : win && typeof win.requestAnimationFrame === 'function'
      ? (cb) => win.requestAnimationFrame(cb)
      : typeof globalThis !== 'undefined' && typeof globalThis.requestAnimationFrame === 'function'
        ? (cb) => globalThis.requestAnimationFrame(cb)
        : null;
  const caf = typeof options.cancelAnimationFrame === 'function'
    ? options.cancelAnimationFrame
    : win && typeof win.cancelAnimationFrame === 'function'
      ? (id) => win.cancelAnimationFrame(id)
      : typeof globalThis !== 'undefined' && typeof globalThis.cancelAnimationFrame === 'function'
        ? (id) => globalThis.cancelAnimationFrame(id)
        : null;

  const now = typeof options.now === 'function'
    ? options.now
    : win && win.performance && typeof win.performance.now === 'function'
      ? () => win.performance.now()
      : typeof performance !== 'undefined' && typeof performance.now === 'function'
        ? () => performance.now()
        : () => Date.now();

  const maxFrameMs = Number.isFinite(Number(options.maxFrameMs))
    ? Math.max(1, Number(options.maxFrameMs))
    : 1000;

  let running = false;
  let destroyed = false;
  let rafId = null;
  let lastTimestamp = null;

  const tick = (timestamp) => {
    if (!running || destroyed) return;
    const ts = typeof timestamp === 'number' && Number.isFinite(timestamp) ? timestamp : now();
    if (lastTimestamp !== null) {
      const dt = ts - lastTimestamp;
      // Ignore non-monotonic clock jumps and tab-resume stalls.
      if (dt > 0 && dt <= maxFrameMs) governor.record(dt);
    }
    lastTimestamp = ts;
    if (running && !destroyed && raf) {
      rafId = raf(tick);
    }
  };

  const monitor = {
    ring,
    governor,

    /** Record a frame duration (ms). Returns 'downgrade', 'upgrade', or null. */
    record(dtMs) {
      if (destroyed) return null;
      return governor.record(dtMs);
    },

    observe(dtMs) {
      return monitor.record(dtMs);
    },

    frame(dtMs) {
      return monitor.record(dtMs);
    },

    getStats() {
      return ring.getStats();
    },

    getQuality() {
      return governor.getQuality();
    },

    snapshot() {
      return {
        ...ring.getStats(),
        frames: ring.count,
        ...governor.getQuality(),
        lastDirection: governor.lastDirection,
        adjustments: governor.adjustments,
        running,
      };
    },

    getSnapshot() {
      return monitor.snapshot();
    },

    /**
     * Clamp the device pixel ratio to the current adaptive cap.
     * @param {number} [deviceDpr]
     */
    effectiveDpr(deviceDpr) {
      let ratio = deviceDpr;
      if (ratio === undefined || ratio === null) {
        const w = win ?? (typeof window !== 'undefined' ? window : null);
        ratio = w && Number.isFinite(w.devicePixelRatio) ? w.devicePixelRatio : 1;
      }
      ratio = Number(ratio);
      if (!Number.isFinite(ratio) || ratio <= 0) ratio = 1;
      return Math.min(ratio, governor.dprCap);
    },

    start() {
      if (destroyed) return false;
      if (running) return true;
      if (!raf) return false;
      running = true;
      lastTimestamp = null;
      rafId = raf(tick);
      return true;
    },

    stop() {
      const wasRunning = running;
      running = false;
      if (rafId !== null && caf) {
        try {
          caf(rafId);
        } catch {
          // Ignore host cancellation failures during teardown.
        }
      }
      rafId = null;
      lastTimestamp = null;
      return wasRunning;
    },

    reset() {
      ring.reset();
      governor.reset();
      lastTimestamp = null;
      return monitor;
    },

    destroy() {
      monitor.stop();
      destroyed = true;
    },

    get running() {
      return running;
    },

    get destroyed() {
      return destroyed;
    },

    get fps() {
      return ring.fps;
    },

    get p50() {
      return ring.p50;
    },

    get p95() {
      return ring.p95;
    },

    get p99() {
      return ring.p99;
    },

    get jankRatio() {
      return ring.jankRatio;
    },

    get count() {
      return ring.count;
    },

    get dprCap() {
      return governor.dprCap;
    },

    get particleScale() {
      return governor.particleScale;
    },

    get glowPasses() {
      return governor.glowPasses;
    },

    get curveSegments() {
      return governor.curveSegments;
    },
  };

  if (options.autoStart) monitor.start();
  return monitor;
}

export default createPerfMonitor;
