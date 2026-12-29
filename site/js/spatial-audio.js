// Blood Aura — Zero-dependency procedural Web Audio spatial sound engine.
// Inspired by XREAL Aura's Bose open-ear spatial speakers: every interaction
// in the spatial OS gets a tactile, localized sound synthesized live in the
// browser with no audio files, no libraries and no network requests.
//
// Pure ES module, safe to import from Node tests and SSR: when `AudioContext`
// is unavailable (or the engine is muted) every playback call is a safe no-op
// that returns `false`. Pure maths helpers (`panCoordinatesFromWindow`,
// `eqFilterSpecForPreset`) are exported independently for unit tests.

export const EQ_PRESET_IDS = Object.freeze([
  'bose_spatial',
  'cinema_bass',
  'gaming_footsteps',
  'voice_clarity',
]);

// 4-band BiquadFilterNode chains per preset. Frequencies in Hz, gain in dB.
export const EQ_FILTER_SPECS = Object.freeze({
  bose_spatial: Object.freeze([
    Object.freeze({ type: 'lowshelf', frequency: 95, Q: 0.7, gain: 2.0 }),
    Object.freeze({ type: 'peaking', frequency: 420, Q: 0.9, gain: -1.0 }),
    Object.freeze({ type: 'peaking', frequency: 2400, Q: 0.8, gain: 1.5 }),
    Object.freeze({ type: 'highshelf', frequency: 8200, Q: 0.7, gain: 3.0 }),
  ]),
  cinema_bass: Object.freeze([
    Object.freeze({ type: 'lowshelf', frequency: 82, Q: 0.7, gain: 8.0 }),
    Object.freeze({ type: 'peaking', frequency: 55, Q: 1.1, gain: 4.0 }),
    Object.freeze({ type: 'peaking', frequency: 260, Q: 0.9, gain: -2.0 }),
    Object.freeze({ type: 'highshelf', frequency: 9000, Q: 0.7, gain: -1.5 }),
  ]),
  gaming_footsteps: Object.freeze([
    Object.freeze({ type: 'highpass', frequency: 110, Q: 0.7, gain: 0 }),
    Object.freeze({ type: 'peaking', frequency: 2500, Q: 1.4, gain: 5.0 }),
    Object.freeze({ type: 'peaking', frequency: 6200, Q: 1.2, gain: 3.0 }),
    Object.freeze({ type: 'highshelf', frequency: 10500, Q: 0.7, gain: 1.5 }),
  ]),
  voice_clarity: Object.freeze([
    Object.freeze({ type: 'highpass', frequency: 90, Q: 0.7, gain: 0 }),
    Object.freeze({ type: 'peaking', frequency: 320, Q: 1.0, gain: -3.0 }),
    Object.freeze({ type: 'peaking', frequency: 3000, Q: 1.2, gain: 4.0 }),
    Object.freeze({ type: 'highshelf', frequency: 7600, Q: 0.7, gain: 2.0 }),
  ]),
});

const PAN_DEFAULTS = Object.freeze({
  referenceDistance: 1,
  maxDistance: 20,
  rolloffFactor: 0.35,
  windowDistance: 2.5,
});

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

// An input burst can schedule several simultaneous oscillators per cue.
// Bound the live graph even when the audio clock is stalled.
const MAX_ACTIVE_SOURCES = 64;

function disconnectNode(node) {
  try {
    node?.disconnect?.();
  } catch {
    // Some contexts throw when a node is already disconnected.
  }
}

function toFinite(value, fallback = 0) {
  const n = Number(value);
  return Number.isFinite(n) ? n : fallback;
}

/**
 * Return a fresh, mutable copy of the EQ BiquadFilterNode chain for a preset.
 * Unknown presets fall back to `bose_spatial`.
 * @param {string} preset
 * @returns {{type: string, frequency: number, Q: number, gain: number}[]}
 */
export function eqFilterSpecForPreset(preset) {
  const id = Object.hasOwn(EQ_FILTER_SPECS, preset) ? preset : 'bose_spatial';
  return EQ_FILTER_SPECS[id].map((spec) => ({ ...spec }));
}

/**
 * Map a panel's 3D position (metres relative to the viewer, +x right, +y up,
 * +z forward toward the panel) into spatial audio parameters.
 *
 * Accepts either `(x, y, z, options)` or `({ x, y, z }, options)`.
 * Returns azimuth/elevation in degrees, distance, constant-power-ish stereo
 * pan (-1..1), inverse-distance gain and a Web Audio PannerNode position
 * (where the listener faces -Z, so forward panels have negative panner z).
 *
 * @param {number|{x?: number, y?: number, z?: number}} x
 * @param {number} [y]
 * @param {number} [z]
 * @param {{referenceDistance?: number, maxDistance?: number, rolloffFactor?: number}} [options]
 */
export function panCoordinatesFromWindow(x = 0, y = 0, z = PAN_DEFAULTS.windowDistance, options = {}) {
  let px;
  let py;
  let pz;
  let opts = options;
  if (x && typeof x === 'object' && !Array.isArray(x)) {
    opts = y && typeof y === 'object' ? y : {};
    px = toFinite(x.x, 0);
    py = toFinite(x.y, 0);
    pz = toFinite(x.z, PAN_DEFAULTS.windowDistance);
  } else if (Array.isArray(x)) {
    px = toFinite(x[0], 0);
    py = toFinite(x[1], 0);
    pz = toFinite(x[2], PAN_DEFAULTS.windowDistance);
  } else {
    px = toFinite(x, 0);
    py = toFinite(y, 0);
    pz = toFinite(z, PAN_DEFAULTS.windowDistance);
  }

  const referenceDistance = Math.max(0.01, toFinite(opts?.referenceDistance, PAN_DEFAULTS.referenceDistance));
  const maxDistance = Math.max(referenceDistance, toFinite(opts?.maxDistance, PAN_DEFAULTS.maxDistance));
  const rolloffFactor = Math.max(0, toFinite(opts?.rolloffFactor, PAN_DEFAULTS.rolloffFactor));

  const rawDistance = Math.hypot(px, py, pz);
  const distance = clamp(rawDistance, 0, maxDistance);
  const horizontal = Math.hypot(px, pz);

  // Azimuth: 0° straight ahead, +90° right, -90° left, ±180° directly behind.
  const azimuthRad = rawDistance === 0 ? 0 : Math.atan2(px, pz);
  const azimuthDeg = (azimuthRad * 180) / Math.PI;
  const elevationDeg = rawDistance === 0 ? 0 : (Math.atan2(py, horizontal) * 180) / Math.PI;
  // Front hemisphere maps linearly to stereo pan; behind the listener the pan
  // folds back toward centre so a panel directly behind is never hard-panned.
  const absAzimuth = Math.abs(azimuthDeg);
  const pan = absAzimuth <= 90
    ? clamp(azimuthDeg / 90, -1, 1)
    : clamp(Math.sign(azimuthDeg) * ((180 - absAzimuth) / 90), -1, 1);

  // Inverse-distance attenuation anchored at referenceDistance (1.0 at ref).
  const effectiveDistance = Math.max(distance, referenceDistance);
  const gain = clamp(
    1 / (1 + rolloffFactor * (effectiveDistance - referenceDistance)),
    0,
    1,
  );

  return {
    x: px,
    y: py,
    z: pz,
    azimuthDeg,
    elevationDeg,
    azimuthRad,
    distance,
    pan,
    gain,
    panner: {
      // Listener faces -Z in Web Audio, so forward (+z) maps to negative panner z.
      x: clamp(px, -maxDistance, maxDistance),
      y: clamp(py, -maxDistance, maxDistance),
      z: -clamp(pz, -maxDistance, maxDistance),
    },
  };
}

const MODE_ALIASES = Object.freeze({
  command: 'command_center',
  command_center: 'command_center',
  imax: 'imax_cinema',
  cinema: 'imax_cinema',
  imax_cinema: 'imax_cinema',
  gaming: 'hyper_gaming',
  game: 'hyper_gaming',
  hyper_gaming: 'hyper_gaming',
  focus: 'focus_pod',
  focus_pod: 'focus_pod',
  sandbox: 'spatial_sandbox',
  spatial_sandbox: 'spatial_sandbox',
  party: 'spatial_sandbox',
  spatial_party: 'spatial_sandbox',
});

const DIMMING_CUTOFFS = Object.freeze([16000, 9000, 4800, 2400, 1100, 420]);

export class AuraSpatialAudio {
  /**
   * @param {{
   *   audioContext?: BaseAudioContext,
   *   context?: BaseAudioContext,
   *   muted?: boolean,
   *   volume?: number,
   *   eqPreset?: string,
   *   windowDistance?: number,
   * }} [options]
   */
  constructor(options = {}) {
    const opts = options && typeof options === 'object' ? options : {};
    this._injectedContext = opts.audioContext || opts.context || null;
    this.ctx = this._injectedContext;
    this._ownsContext = false;
    this._muted = Boolean(opts.muted);
    this._eqPreset = Object.hasOwn(EQ_FILTER_SPECS, opts.eqPreset) ? opts.eqPreset : 'bose_spatial';
    this._volume = clamp(toFinite(opts.volume, 0.85), 0, 2);
    this._windowDistance = Math.max(0.1, toFinite(opts.windowDistance, PAN_DEFAULTS.windowDistance));
    this._master = null;
    this._eqFilters = [];
    this._compressor = null;
    this._noiseBuffer = null;
    this._voiceEntries = new Map();
    this._busVoices = new Map();
    this._resuming = null;
    this._attachments = new Set();
    this._disposed = false;
    this._graphReady = false;
  }

  /** True when a Web Audio context is available (native or injected). */
  get supported() {
    if (this._injectedContext) return true;
    return typeof globalThis !== 'undefined'
      && (typeof globalThis.AudioContext === 'function' || typeof globalThis.webkitAudioContext === 'function');
  }

  get muted() {
    return this._muted;
  }

  get eqPreset() {
    return this._eqPreset;
  }

  get volume() {
    return this._volume;
  }

  get activeVoiceCount() {
    return this._voiceEntries.size;
  }

  // ── Lifecycle / state ───────────────────────────────────────────────────

  _ensureGraph() {
    if (this._disposed || !this.supported) return null;
    if (this._graphReady && this.ctx) {
      if (this.ctx.state === 'closed') {
        this._releaseVoices(false);
        this._teardownGraph();
        return null;
      }
      // The context may have been suspended after the graph was built (tab
      // visibility changes, OS interruptions). Retry resume on every use.
      this._resume();
      return this.ctx;
    }

    if (!this.ctx) {
      const Ctor = globalThis.AudioContext || globalThis.webkitAudioContext;
      if (typeof Ctor !== 'function') return null;
      try {
        this.ctx = new Ctor({ latencyHint: 'interactive' });
        this._ownsContext = true;
      } catch {
        try {
          this.ctx = new Ctor();
          this._ownsContext = true;
        } catch {
          this.ctx = null;
          return null;
        }
      }
    }

    const ctx = this.ctx;
    if (!ctx || ctx.state === 'closed') return null;
    try {
      this._master = ctx.createGain();
      this._master.gain.value = this._muted ? 0 : this._volume;

      this._compressor = ctx.createDynamicsCompressor ? ctx.createDynamicsCompressor() : null;
      if (this._compressor) {
        const p = this._compressor;
        if (p.threshold) p.threshold.value = -14;
        if (p.knee) p.knee.value = 18;
        if (p.ratio) p.ratio.value = 6;
        if (p.attack) p.attack.value = 0.004;
        if (p.release) p.release.value = 0.18;
      }

      this._eqFilters = this._buildEqChain(this._eqPreset);
      this._wireGraph();
      this._graphReady = true;
      this._updateListener();
      this._resume();
      return ctx;
    } catch {
      // Never leave a half-built graph connected after a failed construction.
      this._teardownGraph();
      return null;
    }
  }

  _teardownGraph() {
    disconnectNode(this._master);
    for (const filter of this._eqFilters) disconnectNode(filter);
    disconnectNode(this._compressor);
    this._eqFilters = [];
    this._master = null;
    this._compressor = null;
    this._graphReady = false;
  }

  _wireGraph() {
    const ctx = this.ctx;
    const tail = this._compressor || ctx.destination;
    for (const filter of this._eqFilters) filter.disconnect?.();
    this._master.disconnect?.();
    if (!this._eqFilters.length) {
      this._master.connect(tail);
    } else {
      this._master.connect(this._eqFilters[0]);
      for (let i = 0; i < this._eqFilters.length; i += 1) {
        const next = this._eqFilters[i + 1] || tail;
        this._eqFilters[i].connect(next);
      }
    }
    if (this._compressor) {
      this._compressor.disconnect?.();
      this._compressor.connect(ctx.destination);
    }
  }

  _buildEqChain(preset) {
    const ctx = this.ctx;
    if (!ctx.createBiquadFilter) return [];
    const filters = [];
    try {
      for (const spec of eqFilterSpecForPreset(preset)) {
        const filter = ctx.createBiquadFilter();
        filters.push(filter);
        filter.type = spec.type;
        filter.frequency.value = spec.frequency;
        if (filter.Q) filter.Q.value = spec.Q;
        if (filter.gain) filter.gain.value = spec.gain;
      }
      return filters;
    } catch (error) {
      for (const filter of filters) {
        try {
          filter.disconnect?.();
        } catch {
          // ignore
        }
      }
      throw error;
    }
  }

  _applyEqToNodes(preset) {
    if (!this._eqFilters.length) return;
    const specs = eqFilterSpecForPreset(preset);
    const now = this.ctx?.currentTime ?? 0;
    specs.forEach((spec, index) => {
      const filter = this._eqFilters[index];
      if (!filter) return;
      filter.type = spec.type;
      this._setParam(filter.frequency, spec.frequency, now);
      if (filter.Q) this._setParam(filter.Q, spec.Q, now);
      if (filter.gain) this._setParam(filter.gain, spec.gain, now);
    });
  }

  _setParam(param, value, now) {
    if (!param) return;
    if (typeof param.setTargetAtTime === 'function') {
      try {
        param.setTargetAtTime(value, now, 0.03);
        return;
      } catch {
        // Fall through to direct assignment.
      }
    }
    if (typeof param.setValueAtTime === 'function') {
      try {
        param.setValueAtTime(value, now);
        return;
      } catch {
        // Fall through to direct assignment.
      }
    }
    param.value = value;
  }

  _resume() {
    const ctx = this.ctx;
    if (!ctx || this._resuming || typeof ctx.resume !== 'function') return;
    if (ctx.state !== 'suspended' && ctx.state !== 'interrupted') return;

    // Autoplay restrictions can leave resume() pending until another gesture.
    // Share the attempt and let dispose() wake anyone waiting on it.
    let finish;
    const promise = new Promise(resolve => { finish = resolve; });
    const attempt = { promise, finish };
    this._resuming = attempt;
    promise.then(() => {
      if (this._resuming === attempt) this._resuming = null;
    });
    try {
      Promise.resolve(ctx.resume()).then(finish, finish);
    } catch {
      finish();
    }
  }

  /** Call from a user gesture to unlock the audio context. */
  async unlock() {
    const ctx = this._ensureGraph();
    if (!ctx) return false;
    if (this._resuming) await this._resuming.promise;
    return !this._disposed && this.ctx === ctx && ctx.state === 'running';
  }

  getState() {
    return {
      supported: this.supported,
      muted: this._muted,
      eqPreset: this._eqPreset,
      volume: this._volume,
      activeVoices: this._voiceEntries.size,
      disposed: this._disposed,
      contextState: this.ctx?.state ?? 'unavailable',
    };
  }

  // ── Controls ────────────────────────────────────────────────────────────

  setMuted(muted) {
    this._muted = Boolean(muted);
    if (this._muted && this._voiceEntries.size) this._releaseVoices(true);
    if (this._master && this.ctx) {
      const now = this.ctx.currentTime ?? 0;
      const target = this._muted ? 0 : this._volume;
      this._setParam(this._master.gain, target, now);
    }
    return this._muted;
  }

  mute() {
    return this.setMuted(true);
  }

  unmute() {
    return this.setMuted(false);
  }

  toggleMuted() {
    return this.setMuted(!this._muted);
  }

  setVolume(volume) {
    this._volume = clamp(toFinite(volume, this._volume), 0, 2);
    if (this._master && this.ctx && !this._muted) {
      this._setParam(this._master.gain, this._volume, this.ctx.currentTime ?? 0);
    }
    return this._volume;
  }

  /**
   * Switch the master BiquadFilterNode EQ curve. Returns the resolved preset id.
   * @param {string} preset
   */
  setEqPreset(preset) {
    const resolved = Object.hasOwn(EQ_FILTER_SPECS, preset) ? preset : 'bose_spatial';
    this._eqPreset = resolved;
    if (this._disposed) return resolved;
    if (this._ensureGraph()) {
      const specs = eqFilterSpecForPreset(resolved);
      if (this._eqFilters.length !== specs.length) {
        const old = this._eqFilters;
        this._eqFilters = this._buildEqChain(resolved);
        this._wireGraph();
        for (const filter of old) filter.disconnect?.();
      } else {
        this._applyEqToNodes(resolved);
      }
    }
    return resolved;
  }

  // ── Low-level synthesis helpers ─────────────────────────────────────────

  _ready() {
    if (this._disposed || this._muted || !this._volume) return false;
    const ctx = this._ensureGraph();
    if (!ctx) return false;
    // A suspended context freezes currentTime. Avoid a burst of old cues on resume.
    if (ctx.state === 'suspended' || ctx.state === 'interrupted') this._releaseVoices(true);
    return true;
  }

  _track(node, ownedNodes = [], bus = null) {
    if (this._voiceEntries.size >= MAX_ACTIVE_SOURCES) {
      this._finishVoice(this._voiceEntries.keys().next().value, true);
    }
    const trackedBus = this._busVoices.has(bus) ? bus : null;
    if (trackedBus) this._busVoices.set(bus, this._busVoices.get(bus) + 1);
    this._voiceEntries.set(node, { owned: ownedNodes, bus: trackedBus });
    node.onended = () => this._finishVoice(node);
  }

  _finishVoice(node, stop = false) {
    const entry = this._voiceEntries.get(node);
    if (!entry) return;
    this._voiceEntries.delete(node);
    node.onended = null;
    if (stop) {
      try {
        node.stop?.();
      } catch {
        // Already stopped.
      }
    }
    disconnectNode(node);
    for (const owned of entry.owned) disconnectNode(owned);
    if (entry.bus) {
      const remaining = (this._busVoices.get(entry.bus) || 0) - 1;
      if (remaining <= 0) {
        this._busVoices.delete(entry.bus);
        disconnectNode(entry.bus);
      } else {
        this._busVoices.set(entry.bus, remaining);
      }
    }
  }

  _releaseVoices(stopSources) {
    for (const node of this._voiceEntries.keys()) this._finishVoice(node, stopSources);
    // A cue may have created an output before scheduling a source.
    for (const bus of this._busVoices.keys()) disconnectNode(bus);
    this._busVoices.clear();
  }

  _updateListener() {
    const ctx = this.ctx;
    const listener = ctx?.listener;
    if (!listener) return;
    const now = ctx.currentTime ?? 0;
    try {
      if (listener.positionX) {
        this._setParam(listener.positionX, 0, now);
        this._setParam(listener.positionY, 0, now);
        this._setParam(listener.positionZ, 0, now);
        this._setParam(listener.forwardX, 0, now);
        this._setParam(listener.forwardY, 0, now);
        this._setParam(listener.forwardZ, -1, now);
        this._setParam(listener.upX, 0, now);
        this._setParam(listener.upY, 1, now);
        this._setParam(listener.upZ, 0, now);
      } else if (typeof listener.setPosition === 'function') {
        listener.setPosition(0, 0, 0);
        listener.setOrientation?.(0, 0, -1, 0, 1, 0);
      }
    } catch {
      // Listener setup is best-effort across browser implementations.
    }
  }

  _resolvePosition(pos) {
    let coords;
    if (pos && typeof pos === 'object') {
      coords = panCoordinatesFromWindow(pos);
    } else if (Array.isArray(pos)) {
      coords = panCoordinatesFromWindow(pos);
    } else if (typeof pos === 'number') {
      coords = panCoordinatesFromWindow(pos, 0, this._windowDistance);
    } else {
      coords = panCoordinatesFromWindow(0, 0, this._windowDistance);
    }
    // Keep default null/undefined z at the comfortable window distance.
    if (pos && typeof pos === 'object' && pos.z === undefined) {
      coords = panCoordinatesFromWindow(pos.x ?? 0, pos.y ?? 0, this._windowDistance);
    }
    return coords;
  }

  _createSpatialOutput(pos) {
    const ctx = this.ctx;
    const coords = this._resolvePosition(pos);
    this._updateListener();

    if (ctx.createPanner) {
      const panner = ctx.createPanner();
      panner.panningModel = 'HRTF';
      panner.distanceModel = 'inverse';
      panner.refDistance = 1;
      panner.maxDistance = 20;
      panner.rolloffFactor = 0.35;
      panner.coneInnerAngle = 360;
      try {
        if (panner.positionX) {
          const now = ctx.currentTime ?? 0;
          this._setParam(panner.positionX, coords.panner.x, now);
          this._setParam(panner.positionY, coords.panner.y, now);
          this._setParam(panner.positionZ, coords.panner.z, now);
        } else if (typeof panner.setPosition === 'function') {
          panner.setPosition(coords.panner.x, coords.panner.y, coords.panner.z);
        }
      } catch {
        // ignore
      }
      panner.connect(this._master);
      this._busVoices.set(panner, 0);
      return panner;
    }

    if (ctx.createStereoPanner) {
      const stereo = ctx.createStereoPanner();
      stereo.pan.value = coords.pan;
      stereo.connect(this._master);
      this._busVoices.set(stereo, 0);
      return stereo;
    }
    return this._master;
  }

  _scheduleTone(dest, spec) {
    const ctx = this.ctx;
    const now = ctx.currentTime ?? 0;
    const start = now + (spec.start ?? 0);
    const attack = Math.max(0.001, spec.attack ?? 0.006);
    const hold = Math.max(0, spec.hold ?? 0);
    const decay = Math.max(0.02, spec.decay ?? 0.2);
    const peak = Math.max(0.0001, spec.gain ?? 0.18);
    const freq = Math.max(20, spec.freq ?? 440);

    const osc = ctx.createOscillator();
    osc.type = spec.type || 'sine';
    osc.frequency.setValueAtTime(freq, start);
    if (spec.freqEnd) {
      osc.frequency.exponentialRampToValueAtTime(Math.max(20, spec.freqEnd), start + Math.max(0.02, spec.sweep ?? attack + hold + decay));
    }
    if (spec.detune) osc.detune?.setValueAtTime(spec.detune, start);

    const gain = ctx.createGain();
    gain.gain.setValueAtTime(0.0001, start);
    gain.gain.exponentialRampToValueAtTime(peak, start + attack);
    if (hold > 0) gain.gain.setValueAtTime(peak, start + attack + hold);
    gain.gain.exponentialRampToValueAtTime(0.0001, start + attack + hold + decay);

    let tail = osc;
    let filter = null;
    if (spec.filter) {
      filter = ctx.createBiquadFilter();
      filter.type = spec.filter.type || 'lowpass';
      filter.frequency.setValueAtTime(spec.filter.frequency ?? 1200, start);
      if (spec.filter.freqEnd) {
        filter.frequency.exponentialRampToValueAtTime(Math.max(20, spec.filter.freqEnd), start + Math.max(0.02, spec.filter.sweep ?? attack + hold + decay));
      }
      if (filter.Q) filter.Q.value = spec.filter.Q ?? 1;
      osc.connect(filter);
      tail = filter;
    }
    tail.connect(gain);
    gain.connect(dest);

    osc.start(start);
    osc.stop(start + attack + hold + decay + 0.05);
    this._track(osc, [filter, gain], dest);
    return osc;
  }

  _getNoiseBuffer() {
    const ctx = this.ctx;
    if (this._noiseBuffer) return this._noiseBuffer;
    if (typeof ctx.createBuffer !== 'function') return null;
    const length = Math.max(1, Math.floor((ctx.sampleRate || 44100) * 1.5));
    const buffer = ctx.createBuffer(1, length, ctx.sampleRate || 44100);
    const data = buffer.getChannelData(0);
    let seed = 0x9e3779b9;
    for (let i = 0; i < length; i += 1) {
      // Deterministic xorshift white noise for repeatable tactile textures.
      seed ^= seed << 13;
      seed ^= seed >>> 17;
      seed ^= seed << 5;
      data[i] = ((seed >>> 0) / 0xffffffff) * 2 - 1;
    }
    this._noiseBuffer = buffer;
    return buffer;
  }

  _scheduleNoise(dest, spec) {
    const ctx = this.ctx;
    const buffer = this._getNoiseBuffer();
    if (!buffer || !ctx.createBufferSource) return null;
    const now = ctx.currentTime ?? 0;
    const start = now + (spec.start ?? 0);
    const attack = Math.max(0.002, spec.attack ?? 0.02);
    const hold = Math.max(0, spec.hold ?? 0);
    const decay = Math.max(0.02, spec.decay ?? 0.25);
    const peak = Math.max(0.0001, spec.gain ?? 0.12);

    const source = ctx.createBufferSource();
    source.buffer = buffer;
    source.loop = true;

    const filter = ctx.createBiquadFilter();
    filter.type = spec.filterType || 'bandpass';
    filter.frequency.setValueAtTime(Math.max(20, spec.freq ?? 900), start);
    if (spec.freqEnd) {
      filter.frequency.exponentialRampToValueAtTime(Math.max(20, spec.freqEnd), start + attack + hold + decay);
    }
    if (filter.Q) filter.Q.value = spec.Q ?? 1.2;

    const gain = ctx.createGain();
    gain.gain.setValueAtTime(0.0001, start);
    gain.gain.exponentialRampToValueAtTime(peak, start + attack);
    if (hold > 0) gain.gain.setValueAtTime(peak, start + attack + hold);
    gain.gain.exponentialRampToValueAtTime(0.0001, start + attack + hold + decay);

    source.connect(filter);
    filter.connect(gain);
    gain.connect(dest);
    source.start(start);
    source.stop(start + attack + hold + decay + 0.05);
    this._track(source, [filter, gain], dest);
    return source;
  }

  // ── Tactile XR sound palette ────────────────────────────────────────────

  /** Crisp crystalline additive-glass chime. */
  playGlassTap(pos = null) {
    if (!this._ready()) return false;
    const bus = this._createSpatialOutput(pos);
    const base = 1760;
    const partials = [
      { ratio: 1, gain: 0.16, decay: 0.26 },
      { ratio: 2.76, gain: 0.085, decay: 0.16 },
      { ratio: 5.4, gain: 0.04, decay: 0.1 },
    ];
    partials.forEach((p, i) => {
      this._scheduleTone(bus, {
        type: 'sine',
        freq: base * p.ratio,
        gain: p.gain,
        attack: 0.002,
        decay: p.decay,
        start: i * 0.012,
      });
    });
    this._scheduleNoise(bus, {
      filterType: 'highpass',
      freq: 6000,
      gain: 0.03,
      attack: 0.001,
      decay: 0.03,
    });
    return true;
  }

  /** Magnetic spatial lock-on whoosh when pinching a panel. */
  playPinchGrab(pos = null) {
    if (!this._ready()) return false;
    const bus = this._createSpatialOutput(pos);
    this._scheduleNoise(bus, {
      filterType: 'bandpass',
      freq: 420,
      freqEnd: 2400,
      Q: 2.2,
      gain: 0.14,
      attack: 0.03,
      hold: 0.03,
      decay: 0.14,
    });
    this._scheduleTone(bus, {
      type: 'sine',
      freq: 170,
      freqEnd: 540,
      gain: 0.13,
      attack: 0.015,
      decay: 0.16,
      sweep: 0.16,
    });
    this._scheduleTone(bus, {
      type: 'triangle',
      freq: 1320,
      gain: 0.07,
      attack: 0.002,
      decay: 0.09,
      start: 0.11,
    });
    return true;
  }

  /** Magnetic release whoosh when letting go of a panel. */
  playPinchRelease(pos = null) {
    if (!this._ready()) return false;
    const bus = this._createSpatialOutput(pos);
    this._scheduleNoise(bus, {
      filterType: 'bandpass',
      freq: 2100,
      freqEnd: 320,
      Q: 1.8,
      gain: 0.11,
      attack: 0.01,
      hold: 0.02,
      decay: 0.17,
    });
    this._scheduleTone(bus, {
      type: 'sine',
      freq: 520,
      freqEnd: 150,
      gain: 0.12,
      attack: 0.01,
      decay: 0.18,
      sweep: 0.18,
    });
    this._scheduleTone(bus, {
      type: 'sine',
      freq: 990,
      gain: 0.05,
      attack: 0.002,
      decay: 0.06,
      start: 0.02,
    });
    return true;
  }

  /** Harmonic pitch-mapped resonant sweep for bending a spatial curve. */
  playCurveBend(deg = 0) {
    if (!this._ready()) return false;
    const angle = clamp(toFinite(deg, 0), -90, 90);
    const t = (angle + 90) / 180;
    const target = 220 * 2 ** (t * 3); // 220 Hz .. 1760 Hz
    const bus = this._createSpatialOutput(null);
    this._scheduleTone(bus, {
      type: 'triangle',
      freq: target,
      freqEnd: target * 1.5,
      gain: 0.13,
      attack: 0.01,
      hold: 0.04,
      decay: 0.22,
      sweep: 0.24,
      filter: {
        type: 'lowpass',
        frequency: Math.max(400, target * 2),
        freqEnd: target * 3.5,
        Q: 6,
        sweep: 0.24,
      },
    });
    this._scheduleTone(bus, {
      type: 'sine',
      freq: target * 0.5,
      gain: 0.07,
      attack: 0.02,
      decay: 0.2,
      sweep: 0.2,
    });
    return true;
  }

  /** Shimmering three-note chord for the left palm-up radial wheel. */
  playRadialBloom() {
    if (!this._ready()) return false;
    const bus = this._createSpatialOutput({ x: -0.9, y: -0.3, z: 0.55 });
    const chord = [523.25, 659.25, 783.99, 1046.5];
    chord.forEach((freq, i) => {
      this._scheduleTone(bus, {
        type: i % 2 === 0 ? 'sine' : 'triangle',
        freq,
        gain: 0.085,
        attack: 0.03,
        hold: 0.05,
        decay: 0.42,
        start: i * 0.055,
        detune: i * 4,
      });
      this._scheduleTone(bus, {
        type: 'sine',
        freq: freq * 2,
        gain: 0.025,
        attack: 0.015,
        decay: 0.26,
        start: i * 0.055 + 0.03,
      });
    });
    return true;
  }

  /** Electrochromic filter low-pass sweep for lens dimming level 0–5. */
  playDimmingSweep(level = 3) {
    if (!this._ready()) return false;
    const clamped = clamp(Math.round(toFinite(level, 3)), 0, 5);
    const cutoff = DIMMING_CUTOFFS[clamped];
    const bus = this._createSpatialOutput(null);
    const from = DIMMING_CUTOFFS[clamped === 0 ? 1 : clamped - 1] ?? 16000;
    const duration = 0.18 + clamped * 0.045;

    this._scheduleNoise(bus, {
      filterType: 'lowpass',
      freq: from,
      freqEnd: cutoff,
      Q: 1.5,
      gain: 0.12,
      attack: 0.02,
      hold: 0.04,
      decay: duration,
    });
    this._scheduleTone(bus, {
      type: 'sawtooth',
      freq: 110 + clamped * 24,
      gain: 0.06,
      attack: 0.02,
      hold: 0.05,
      decay: duration,
      filter: {
        type: 'lowpass',
        frequency: from,
        freqEnd: cutoff,
        Q: 3.5,
        sweep: duration + 0.06,
      },
    });
    if (clamped >= 4) {
      this._scheduleTone(bus, {
        type: 'sine',
        freq: 48,
        gain: 0.1,
        attack: 0.04,
        hold: 0.06,
        decay: duration,
      });
    }
    return true;
  }

  /** NeuTTS / OpenAI voice orb activation chimes. */
  playVoiceOrbPulse(state = 'listening') {
    if (!this._ready()) return false;
    const bus = this._createSpatialOutput({ x: 0, y: 0.1, z: 0.7 });
    switch (state) {
      case 'thinking':
        [330, 415, 494, 415].forEach((freq, i) => {
          this._scheduleTone(bus, {
            type: 'triangle',
            freq,
            gain: 0.075,
            attack: 0.008,
            decay: 0.11,
            start: i * 0.075,
          });
        });
        break;
      case 'speaking':
        [196, 246.94, 293.66].forEach((freq, i) => {
          this._scheduleTone(bus, {
            type: 'sine',
            freq,
            gain: 0.07,
            attack: 0.03,
            hold: 0.08,
            decay: 0.3,
            start: i * 0.025,
            detune: i * 3,
          });
        });
        break;
      case 'barge_in':
        this._scheduleTone(bus, {
          type: 'square',
          freq: 1040,
          freqEnd: 300,
          gain: 0.08,
          attack: 0.003,
          decay: 0.1,
          sweep: 0.1,
          filter: { type: 'lowpass', frequency: 3200, Q: 2 },
        });
        this._scheduleTone(bus, {
          type: 'square',
          freq: 780,
          freqEnd: 220,
          gain: 0.07,
          attack: 0.003,
          decay: 0.12,
          start: 0.09,
          sweep: 0.12,
          filter: { type: 'lowpass', frequency: 2600, Q: 2 },
        });
        break;
      case 'listening':
      default:
        this._scheduleTone(bus, {
          type: 'sine',
          freq: 660,
          freqEnd: 990,
          gain: 0.1,
          attack: 0.008,
          hold: 0.02,
          decay: 0.16,
          sweep: 0.14,
        });
        this._scheduleTone(bus, {
          type: 'sine',
          freq: 1320,
          gain: 0.045,
          attack: 0.004,
          decay: 0.12,
          start: 0.12,
        });
        break;
    }
    return true;
  }

  /** Distinct sonic signature for each Blood Aura spatial mode. */
  playModeShift(mode = 'command_center') {
    if (!this._ready()) return false;
    const key = MODE_ALIASES[String(mode || '').toLowerCase()] || 'command_center';
    const bus = this._createSpatialOutput(null);

    if (key === 'imax_cinema') {
      // Deep cinematic sub-bass swell.
      this._scheduleTone(bus, {
        type: 'sine',
        freq: 34,
        freqEnd: 92,
        gain: 0.34,
        attack: 0.12,
        hold: 0.08,
        decay: 0.9,
        sweep: 0.8,
      });
      this._scheduleTone(bus, {
        type: 'triangle',
        freq: 68,
        freqEnd: 46,
        gain: 0.14,
        attack: 0.08,
        hold: 0.1,
        decay: 0.8,
        sweep: 0.85,
      });
      this._scheduleNoise(bus, {
        filterType: 'lowpass',
        freq: 520,
        freqEnd: 120,
        gain: 0.12,
        attack: 0.15,
        hold: 0.05,
        decay: 0.7,
      });
      return true;
    }

    if (key === 'hyper_gaming') {
      // 120Hz pulse train into a fast high chirp.
      for (let i = 0; i < 4; i += 1) {
        this._scheduleTone(bus, {
          type: 'square',
          freq: 120,
          gain: 0.07,
          attack: 0.002,
          decay: 0.035,
          start: i / 120,
          filter: { type: 'lowpass', frequency: 1800, Q: 2 },
        });
      }
      this._scheduleTone(bus, {
        type: 'sawtooth',
        freq: 880,
        freqEnd: 3520,
        gain: 0.09,
        attack: 0.004,
        hold: 0.02,
        decay: 0.22,
        start: 0.03,
        sweep: 0.14,
        filter: { type: 'highpass', frequency: 700, Q: 1.2 },
      });
      return true;
    }

    if (key === 'focus_pod') {
      // Zen bell: 432 Hz fundamental with soft inharmonic bloom.
      [432, 864, 1296, 1728].forEach((freq, i) => {
        this._scheduleTone(bus, {
          type: 'sine',
          freq,
          gain: [0.16, 0.07, 0.03, 0.014][i],
          attack: 0.02,
          decay: 1.4 - i * 0.25,
          start: i * 0.015,
        });
      });
      return true;
    }

    if (key === 'spatial_sandbox') {
      // Ascending pentatonic shimmer sparkles.
      [523.25, 587.33, 659.25, 783.99, 880, 1046.5].forEach((freq, i) => {
        this._scheduleTone(bus, {
          type: 'sine',
          freq,
          gain: 0.065,
          attack: 0.008,
          decay: 0.32,
          start: i * 0.05,
        });
        this._scheduleTone(bus, {
          type: 'triangle',
          freq: freq * 2,
          gain: 0.02,
          attack: 0.005,
          decay: 0.18,
          start: i * 0.05 + 0.02,
        });
      });
      return true;
    }

    // Command Center: clean two-step productivity arpeggio.
    [392, 523.25, 659.25].forEach((freq, i) => {
      this._scheduleTone(bus, {
        type: 'triangle',
        freq,
        gain: 0.1,
        attack: 0.006,
        decay: 0.2,
        start: i * 0.07,
      });
    });
    this._scheduleTone(bus, {
      type: 'sine',
      freq: 1318.5,
      gain: 0.04,
      attack: 0.004,
      decay: 0.16,
      start: 0.21,
    });
    return true;
  }

  // ── Teardown ────────────────────────────────────────────────────────────

  dispose() {
    if (this._disposed) return;
    this._disposed = true;
    for (const detach of [...this._attachments]) {
      try {
        detach();
      } catch {
        // ignore
      }
    }
    this._attachments.clear();
    this._releaseVoices(true);
    this._teardownGraph();
    this._noiseBuffer = null;
    this._resuming?.finish();
    this._resuming = null;
    if (this._ownsContext && this.ctx && typeof this.ctx.close === 'function') {
      try {
        const result = this.ctx.close();
        if (result && typeof result.catch === 'function') result.catch(() => {});
      } catch {
        // ignore
      }
      this.ctx = null;
      this._ownsContext = false;
    }
  }

  close() {
    this.dispose();
  }
}

/**
 * Factory for the Blood Aura spatial sound engine.
 * @param {ConstructorParameters<typeof AuraSpatialAudio>[0]} [options]
 * @returns {AuraSpatialAudio}
 */
export function createSpatialAudio(options = {}) {
  return new AuraSpatialAudio(options);
}

// SpatialWorld emits a command followed by a change. Only the command plays a cue.
const worldConnections = new WeakMap();

export function connectSpatialAudio(world, audio) {
  if (!world || !audio || audio._disposed) return () => {};
  const applySettings = () => {
    const { volumePercent, muted, eqPreset } = world.audio;
    audio.setVolume(volumePercent / 100);
    audio.setMuted(muted);
    if (audio.eqPreset !== eqPreset) audio.setEqPreset(eqPreset);
  };
  const existingMap = worldConnections.get(world);
  const existing = existingMap?.get(audio);
  if (existing) {
    existing.applySettings();
    return existing.disconnect;
  }
  applySettings();

  let active = true;
  let entry = null;
  let disconnect = null;
  const unsubscribe = world.subscribe(({ type, ok, name, args }) => {
    if (!active || audio._disposed) return;
    if (type !== 'command' || !ok) return;
    if (name === 'audio_control' || name === 'load_workspace_snapshot') return applySettings();
    if (audio.muted || !audio.volume) return;
    if (name === 'switch_mode') audio.playModeShift(world.mode);
    else if (name === 'set_electrochromic_dimming') audio.playDimmingSweep(world.dimming);
    else if (name === 'move_resize_window' && args?.curveDeg != null) audio.playCurveBend(args.curveDeg);
    else if (name === 'open_app' || name === 'focus_window' || name === 'launch_blood_xr_world') {
      const win = world.audio.spatialAnchorAudio && world.windows.find((w) => w.id === world.focusId);
      audio.playGlassTap(win ? { x: win.x, y: win.y, z: win.z } : null);
    } else if (name === 'set_voice_persona' || name === 'start_voice_clone') audio.playVoiceOrbPulse('speaking');
  });

  disconnect = () => {
    if (!active) return;
    active = false;
    try {
      unsubscribe?.();
    } catch {
      // ignore
    }
    const map = worldConnections.get(world);
    if (map && map.get(audio) === entry) {
      map.delete(audio);
      if (!map.size) worldConnections.delete(world);
    }
    audio._attachments?.delete(disconnect);
  };
  entry = { disconnect, applySettings };
  let map = worldConnections.get(world);
  if (!map) {
    map = new Map();
    worldConnections.set(world, map);
  }
  map.set(audio, entry);
  audio._attachments?.add(disconnect);
  return disconnect;
}

export default AuraSpatialAudio;
