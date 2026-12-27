// Blood Aura — Interactive 32-Band Additive-Optics Spectrum & Bose 10-Band EQ Visualizer
//
// Standalone, zero-dependency ES module for the Blood Aura GitHub Pages site.
// Pure ES module, safe to import from Node tests and SSR: no DOM access happens
// at import time. `mountAudioVisualizer(containerEl, { spatialAudio })` mounts a
// glowing crimson/cyan additive-spectrum canvas with a draggable 10-band
// parametric EQ curve on a shared log-frequency axis (20 Hz .. 20 kHz).
//
// DSP model — matches android `ParametricEqEngine.kt` (BiquadCalculator /
// BiquadCoefficients) band for band, coefficient for coefficient:
//   - 10 fixed ISO-octave bands: 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz.
//   - Band 0 is an RBJ low shelf, bands 1..8 are RBJ peaking bells using the
//     engine Q table [0.707, 1.0, 1.0, 1.0, 1.0, 1.1, 1.2, 1.2, 1.1, 0.707],
//     band 9 is an RBJ high shelf (Cookbook shelf slope S = 1.0, 48 kHz).
//   - `evaluateEqCurveDb` reproduces `ParametricEqEngine.responseDbAt(hz)`:
//     the dB sum of the ten cascaded biquad magnitude responses. Shelves reach
//     half their band gain at the corner frequency and full gain at DC /
//     Nyquist; peaking bells reach their full band gain at the centre.
//   - The 32 spectrum bars are shaped by that composite curve while rendering,
//     so what you see on the bars is the audible result of the curve you drag.
//
// Presets mirror `ParametricEqPreset` (BOSE_OPEN_EAR_COMP, IMAX_SUB_PUNCH,
// GAMING_FOOTSTEPS, VOICE_PRESENCE, FLAT_REFERENCE) on the same ten band gains
// and cross-map to the `SpatialAudioRouter` / `AuraSpatialAudio` protocol ids
// (`bose_spatial`, `cinema_bass`, `gaming_footsteps`, `voice_clarity`).
// Selecting a preset pushes it straight into the supplied `spatialAudio`
// engine via `setEqPreset()`; Audition plays the matching spatial mode sting
// via `playModeShift()`.

/* ── Constants ─────────────────────────────────────────────────────────────── */

export const EQ_BANDS_HZ = Object.freeze([31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]);
export const EQ_BAND_LABELS = Object.freeze(['31', '62', '125', '250', '500', '1K', '2K', '4K', '8K', '16K']);

/** Filter shape per band, mirroring `ParametricEqEngine.BAND_SHAPES`. */
export const EQ_BAND_SHAPES = Object.freeze([
  'low_shelf',
  'peaking', 'peaking', 'peaking', 'peaking', 'peaking', 'peaking', 'peaking', 'peaking',
  'high_shelf',
]);

/** Peaking Q per band, mirroring `ParametricEqEngine.BAND_Q` (shelves use S=1.0). */
export const EQ_BAND_Q = Object.freeze([0.707, 1.0, 1.0, 1.0, 1.0, 1.1, 1.2, 1.2, 1.1, 0.707]);
export const EQ_SHELF_SLOPE = 1.0;

export const EQ_DB_MIN = -12;
export const EQ_DB_MAX = 12;
export const EQ_DISPLAY_DB = 15;
export const EQ_DEFAULT_Q = 0.7071067811865476;
export const EQ_DEFAULT_SAMPLE_RATE = 48000;
export const EQ_MIN_FREQUENCY_HZ = 10;
export const EQ_MAX_NYQUIST_RATIO = 0.45;

export const SPECTRUM_BANDS = 32;
export const SPECTRUM_MIN_HZ = 20;
export const SPECTRUM_MAX_HZ = 20000;

export const DEFAULT_EQ_PRESET_ID = 'bose_open_ear_comp';
export const CUSTOM_EQ_PRESET_ID = 'custom';

export const SYNTH_PERIOD_SEC = 64;
export const DEFAULT_SYNTH_SEED = 0x9e3779b9;

export const VISUALIZER_PALETTE = Object.freeze({
  void: '#05050a',
  void2: '#080811',
  panel: '#0a0b14',
  ink: '#f8f6fb',
  muted: '#a39fb0',
  dim: '#757182',
  crimson: '#ff2e58',
  crimsonHot: '#ff6b8b',
  cyan: '#38bdf8',
  cyanSoft: '#8bdcff',
  gold: '#f5c451',
  violet: '#a78bfa',
});

/* ── Bose 10-band preset catalog (mirrors ParametricEqPreset) ──────────────── */

/**
 * 10-band preset curves matching `ParametricEqPreset` in
 * `android/core-xr/.../audio/ParametricEqEngine.kt` exactly:
 * `gains[i]` is the band gain in dB for `EQ_BANDS_HZ[i]` (band 0 low shelf,
 * bands 1..8 peaking, band 9 high shelf).
 *
 * `enginePreset` is the Kotlin enum name, `eqPreset` is the matching
 * `AuraSpatialAudio` / protocol EQ id pushed via `spatialAudio.setEqPreset()`
 * (null for the flat reference) and `mode` selects the spatial mode sting the
 * Audition button triggers via `spatialAudio.playModeShift(mode)`.
 */
export const BOSE_EQ_PRESETS = Object.freeze({
  bose_open_ear_comp: Object.freeze({
    id: 'bose_open_ear_comp',
    enginePreset: 'BOSE_OPEN_EAR_COMP',
    label: 'Bose Open-Ear Comp',
    blurb: 'Restores unsealed sub-bass, softens 2–4 kHz nasal shout and adds air.',
    eqPreset: 'bose_spatial',
    mode: 'spatial_sandbox',
    gains: Object.freeze([4.0, 3.0, 1.5, 0.0, -0.5, -0.5, -1.5, -1.0, 1.0, 2.5]),
  }),
  imax_sub_punch: Object.freeze({
    id: 'imax_sub_punch',
    enginePreset: 'IMAX_SUB_PUNCH',
    label: 'IMAX Sub Punch',
    blurb: 'Deep LFE shelf and 62 Hz punch with a 250 Hz mud cut and gentle air lift.',
    eqPreset: 'cinema_bass',
    mode: 'imax_cinema',
    gains: Object.freeze([6.0, 5.0, 2.5, -2.0, -1.0, 0.0, 0.0, 0.5, 1.0, 1.5]),
  }),
  gaming_footsteps: Object.freeze({
    id: 'gaming_footsteps',
    enginePreset: 'GAMING_FOOTSTEPS',
    label: 'Gaming Footsteps',
    blurb: 'Low-mid scoop and 2–5 kHz presence lift for pinpoint footsteps and gunfire cues.',
    eqPreset: 'gaming_footsteps',
    mode: 'hyper_gaming',
    gains: Object.freeze([1.0, 1.0, -1.0, -2.5, -2.0, 0.0, 2.0, 4.0, 3.0, 1.5]),
  }),
  voice_presence: Object.freeze({
    id: 'voice_presence',
    enginePreset: 'VOICE_PRESENCE',
    label: 'Voice Presence',
    blurb: 'Speech-forward curve: trims boom and lifts 1–4 kHz intelligibility.',
    eqPreset: 'voice_clarity',
    mode: 'command_center',
    gains: Object.freeze([-2.0, -2.0, -1.0, -0.5, 0.0, 2.0, 3.0, 2.5, 1.5, 0.5]),
  }),
  flat_reference: Object.freeze({
    id: 'flat_reference',
    enginePreset: 'FLAT_REFERENCE',
    label: 'Flat Reference',
    blurb: 'Unity reference: all ten bands at 0 dB, bit-transparent pass-through.',
    eqPreset: null,
    mode: 'focus_pod',
    gains: Object.freeze([0, 0, 0, 0, 0, 0, 0, 0, 0, 0]),
  }),
});

export const BOSE_EQ_PRESET_IDS = Object.freeze(Object.keys(BOSE_EQ_PRESETS));

const AURA_MODE_BY_PRESET = Object.freeze({
  bose_open_ear_comp: 'spatial_sandbox',
  imax_sub_punch: 'imax_cinema',
  gaming_footsteps: 'hyper_gaming',
  voice_presence: 'command_center',
  flat_reference: 'focus_pod',
  custom: 'spatial_sandbox',
});

const PRESET_ALIASES = Object.freeze({
  // Bose Open-Ear Comp (engine name + spatial protocol id + legacy aliases)
  bose_open_ear_comp: 'bose_open_ear_comp',
  bose_open_ear: 'bose_open_ear_comp',
  open_ear_comp: 'bose_open_ear_comp',
  bose_spatial: 'bose_open_ear_comp',
  spatial: 'bose_open_ear_comp',
  bose: 'bose_open_ear_comp',
  // IMAX Sub Punch
  imax_sub_punch: 'imax_sub_punch',
  imax_sub: 'imax_sub_punch',
  sub_punch: 'imax_sub_punch',
  imax: 'imax_sub_punch',
  cinema_bass: 'imax_sub_punch',
  cinema: 'imax_sub_punch',
  bass: 'imax_sub_punch',
  // Gaming Footsteps
  gaming_footsteps: 'gaming_footsteps',
  gaming: 'gaming_footsteps',
  footsteps: 'gaming_footsteps',
  // Voice Presence (protocol id: voice_clarity)
  voice_presence: 'voice_presence',
  presence: 'voice_presence',
  voice: 'voice_presence',
  voice_clarity: 'voice_presence',
  clarity: 'voice_presence',
  // Flat Reference
  flat_reference: 'flat_reference',
  flat: 'flat_reference',
  reference: 'flat_reference',
  zero: 'flat_reference',
  neutral: 'flat_reference',
});

const ZERO_GAINS = Object.freeze(new Array(EQ_BANDS_HZ.length).fill(0));

const TAU = Math.PI * 2;

/* ── Small numeric helpers ─────────────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

function finite(value, fallback = 0) {
  const n = Number(value);
  return Number.isFinite(n) ? n : fallback;
}

function roundTo(value, places = 2) {
  const factor = 10 ** places;
  return Math.round((value + Number.EPSILON) * factor) / factor;
}

function wrap(value, period) {
  if (!Number.isFinite(value) || !Number.isFinite(period) || period <= 0) return 0;
  return ((value % period) + period) % period;
}

function hash01(seed, index) {
  let x = (seed ^ Math.imul((index + 1) | 0, 0x9e3779b1)) >>> 0;
  x ^= x << 13;
  x >>>= 0;
  x ^= x >>> 17;
  x ^= x << 5;
  x >>>= 0;
  return x / 4294967296;
}

/* ── Preset helpers ────────────────────────────────────────────────────────── */

/**
 * Normalise a preset name to a canonical `BOSE_EQ_PRESETS` id, or null when
 * the name is unknown. Accepts engine enum names (`BOSE_OPEN_EAR_COMP`),
 * canonical ids, protocol ids (`bose_spatial`, `cinema_bass`,
 * `voice_clarity`), display names ("Bose Open-Ear Comp") and short aliases.
 */
function canonicalPresetId(presetId) {
  if (typeof presetId !== 'string') return null;
  const key = presetId.trim().toLowerCase().replace(/[\s-]+/g, '_');
  return Object.hasOwn(PRESET_ALIASES, key) ? PRESET_ALIASES[key] : null;
}

/**
 * Resolve a preset name, protocol id or alias ("spatial", "cinema",
 * "footsteps", "voice", "flat", "BOSE_OPEN_EAR_COMP", ...) to a frozen preset
 * record. Unknown ids fall back to `bose_open_ear_comp` (the engine default,
 * protocol id `bose_spatial`).
 * @param {string} [presetId]
 */
export function resolveEqPreset(presetId) {
  const id = canonicalPresetId(presetId) || DEFAULT_EQ_PRESET_ID;
  return BOSE_EQ_PRESETS[id];
}

/**
 * Coerce any gain input (array, typed array, preset record, preset id or
 * `{ gains }`) into a fresh 10-element array of dB values clamped to ±12 dB.
 * Missing / non-finite entries fall back to `fallback` (default 0 dB).
 * @param {unknown} input
 * @param {number} [fallback=0]
 * @returns {number[]}
 */
export function normalizeEqGains(input, fallback = 0) {
  let source = input;
  if (input && typeof input === 'object' && !Array.isArray(input) && !ArrayBuffer.isView(input) && 'gains' in input) {
    source = input.gains;
  } else if (typeof input === 'string') {
    source = resolveEqPreset(input).gains;
  }
  const fb = clamp(finite(fallback, 0), EQ_DB_MIN, EQ_DB_MAX);
  const list = Array.isArray(source) || ArrayBuffer.isView(source) ? source : null;
  const out = new Array(EQ_BANDS_HZ.length);
  for (let i = 0; i < EQ_BANDS_HZ.length; i += 1) {
    const raw = list ? Number(list[i]) : Number.NaN;
    const value = Number.isFinite(raw) ? raw : fb;
    out[i] = roundTo(clamp(value, EQ_DB_MIN, EQ_DB_MAX), 2);
  }
  return out;
}

/**
 * Find which Bose preset exactly matches a set of gains (within `tolerance`
 * dB, default 0.001 like the engine's exact preset matching), or `'custom'`
 * when the curve has been hand-edited.
 * @param {unknown} gains
 * @param {number} [tolerance=0.001]
 * @returns {string}
 */
export function matchEqPreset(gains, tolerance = 0.001) {
  const norm = normalizeEqGains(gains);
  const tol = Math.max(0, finite(tolerance, 0.001));
  for (const id of BOSE_EQ_PRESET_IDS) {
    const presetGains = BOSE_EQ_PRESETS[id].gains;
    if (presetGains.every((g, i) => Math.abs(g - norm[i]) <= tol)) return id;
  }
  return CUSTOM_EQ_PRESET_ID;
}

/* ── Spectrum bin grid ─────────────────────────────────────────────────────── */

/**
 * Log-spaced spectrum bin center frequencies between `minHz` and `maxHz`.
 * @param {number} [count=32]
 * @param {number} [minHz=20]
 * @param {number} [maxHz=20000]
 * @returns {number[]}
 */
export function spectrumFrequencies(count = SPECTRUM_BANDS, minHz = SPECTRUM_MIN_HZ, maxHz = SPECTRUM_MAX_HZ) {
  const n = Math.max(2, Math.min(512, Math.round(finite(Number(count), SPECTRUM_BANDS))));
  const loRaw = Number(minHz);
  const lo = Number.isFinite(loRaw) && loRaw > 0 ? loRaw : SPECTRUM_MIN_HZ;
  const hiRaw = Number(maxHz);
  const hi = Number.isFinite(hiRaw) && hiRaw > lo ? hiRaw : Math.max(lo * 2, SPECTRUM_MAX_HZ);
  const out = new Array(n);
  for (let i = 0; i < n; i += 1) {
    const t = i / (n - 1);
    out[i] = roundTo(lo * (hi / lo) ** t, 3);
  }
  return out;
}

/** The 32 log-spaced bin center frequencies rendered by the spectrum. */
export const SPECTRUM_FREQUENCIES_HZ = Object.freeze(spectrumFrequencies(SPECTRUM_BANDS));

/* ── EQ magnitude response (matches ParametricEqEngine.kt biquads) ─────────── */

const BIQUAD_IDENTITY = Object.freeze({ b0: 1, b1: 0, b2: 0, a1: 0, a2: 0 });
const BIQUAD_MIN_FREQUENCY_HZ = 10;
const BIQUAD_MAX_NYQUIST_RATIO = 0.45;
const BIQUAD_MIN_GAIN_DB = -24;
const BIQUAD_MAX_GAIN_DB = 24;
const BIQUAD_MIN_Q = 0.1;
const BIQUAD_MAX_Q = 20;
const BIQUAD_DEFAULT_Q = 0.7071067811865476;
const BIQUAD_MIN_SHELF_SLOPE = 0.1;
const BIQUAD_MAX_SHELF_SLOPE = 1.5;
const BIQUAD_ZERO_GAIN_EPSILON = 1e-6;
const BIQUAD_EPSILON = 1e-12;

function normalizeBiquad(b0, b1, b2, a0, a1, a2) {
  if (!Number.isFinite(a0) || Math.abs(a0) < BIQUAD_EPSILON) return BIQUAD_IDENTITY;
  const inv = 1 / a0;
  const b0n = b0 * inv;
  const b1n = b1 * inv;
  const b2n = b2 * inv;
  const a1n = a1 * inv;
  const a2n = a2 * inv;
  if (![b0n, b1n, b2n, a1n, a2n].every(Number.isFinite)) return BIQUAD_IDENTITY;
  return { b0: b0n, b1: b1n, b2: b2n, a1: a1n, a2: a2n };
}

/**
 * RBJ Audio-EQ-Cookbook biquad design — a line-for-line port of
 * `BiquadCalculator.design()` in `ParametricEqEngine.kt` (low shelf, peaking
 * and high shelf, normalised by a0, returning identity for 0 dB / invalid
 * input).
 */
function designBiquad(shape, frequencyHz, gainDb, q, sampleRateHz, shelfSlope = EQ_SHELF_SLOPE) {
  if (!Number.isFinite(sampleRateHz) || sampleRateHz < 1000) return BIQUAD_IDENTITY;
  if (!Number.isFinite(frequencyHz) || !Number.isFinite(gainDb)) return BIQUAD_IDENTITY;
  const fs = Math.min(sampleRateHz, 768000);
  const gain = clamp(gainDb, BIQUAD_MIN_GAIN_DB, BIQUAD_MAX_GAIN_DB);
  if (Math.abs(gain) < BIQUAD_ZERO_GAIN_EPSILON) return BIQUAD_IDENTITY;
  const maxFrequency = fs * BIQUAD_MAX_NYQUIST_RATIO;
  if (maxFrequency < BIQUAD_MIN_FREQUENCY_HZ) return BIQUAD_IDENTITY;
  const f0 = clamp(frequencyHz, BIQUAD_MIN_FREQUENCY_HZ, maxFrequency);
  const qq = Number.isFinite(q) ? clamp(q, BIQUAD_MIN_Q, BIQUAD_MAX_Q) : BIQUAD_DEFAULT_Q;
  const slope = Number.isFinite(shelfSlope)
    ? clamp(shelfSlope, BIQUAD_MIN_SHELF_SLOPE, BIQUAD_MAX_SHELF_SLOPE)
    : 1.0;
  const w0 = (TAU * f0) / fs;
  const cosW0 = Math.cos(w0);
  const sinW0 = Math.sin(w0);
  const a = 10 ** (gain / 40);

  if (shape === 'low_shelf' || shape === 'high_shelf') {
    const radicand = Math.max(0, (a + 1 / a) * (1 / slope - 1) + 2);
    const alpha = (sinW0 / 2) * Math.sqrt(radicand);
    const sqrtA = Math.sqrt(a);
    if (shape === 'low_shelf') {
      // Low shelf: full gain at DC, half gain at the corner frequency.
      return normalizeBiquad(
        a * ((a + 1) - (a - 1) * cosW0 + 2 * sqrtA * alpha),
        2 * a * ((a - 1) - (a + 1) * cosW0),
        a * ((a + 1) - (a - 1) * cosW0 - 2 * sqrtA * alpha),
        (a + 1) + (a - 1) * cosW0 + 2 * sqrtA * alpha,
        -2 * ((a - 1) + (a + 1) * cosW0),
        (a + 1) + (a - 1) * cosW0 - 2 * sqrtA * alpha,
      );
    }
    // High shelf: half gain at the corner frequency, full gain at Nyquist.
    return normalizeBiquad(
      a * ((a + 1) + (a - 1) * cosW0 + 2 * sqrtA * alpha),
      -2 * a * ((a - 1) + (a + 1) * cosW0),
      a * ((a + 1) + (a - 1) * cosW0 - 2 * sqrtA * alpha),
      (a + 1) - (a - 1) * cosW0 + 2 * sqrtA * alpha,
      2 * ((a - 1) - (a + 1) * cosW0),
      (a + 1) - (a - 1) * cosW0 - 2 * sqrtA * alpha,
    );
  }

  // Peaking bell: exact band gain at the centre frequency.
  const alpha = sinW0 / (2 * qq);
  return normalizeBiquad(
    1 + alpha * a,
    -2 * cosW0,
    1 - alpha * a,
    1 + alpha / a,
    -2 * cosW0,
    1 - alpha / a,
  );
}

/**
 * Magnitude response in dB of one normalised biquad — port of
 * `BiquadCoefficients.responseDbAt()` (z^-1 = cos w - j sin w,
 * Hz clamped to [0, sampleRate / 2]).
 */
function biquadResponseDb(coeffs, frequencyHz, sampleRateHz) {
  if (!coeffs || !Number.isFinite(frequencyHz) || !Number.isFinite(sampleRateHz) || sampleRateHz <= 0) return 0;
  const clamped = clamp(frequencyHz, 0, sampleRateHz / 2);
  const w = (TAU * clamped) / sampleRateHz;
  const cos1 = Math.cos(w);
  const sin1 = Math.sin(w);
  const cos2 = Math.cos(2 * w);
  const sin2 = Math.sin(2 * w);
  const numRe = coeffs.b0 + coeffs.b1 * cos1 + coeffs.b2 * cos2;
  const numIm = -(coeffs.b1 * sin1 + coeffs.b2 * sin2);
  const denRe = 1 + coeffs.a1 * cos1 + coeffs.a2 * cos2;
  const denIm = -(coeffs.a1 * sin1 + coeffs.a2 * sin2);
  const numMagSq = numRe * numRe + numIm * numIm;
  const denMagSq = denRe * denRe + denIm * denIm;
  if (!Number.isFinite(numMagSq) || !Number.isFinite(denMagSq) || denMagSq <= 0) return 0;
  if (numMagSq <= 0) return Number.NEGATIVE_INFINITY;
  const db = 10 * Math.log10(numMagSq / denMagSq);
  return Number.isFinite(db) ? db : 0;
}

function resolveCurveGains(source) {
  if (source === null || source === undefined) return ZERO_GAINS;
  if (typeof source === 'string') return resolveEqPreset(source).gains;
  if (typeof source === 'object' && !Array.isArray(source) && !ArrayBuffer.isView(source)) {
    if (source.gains !== undefined) return normalizeEqGains(source.gains);
    return ZERO_GAINS;
  }
  return normalizeEqGains(source);
}

function sameBandGrid(bands) {
  if (bands.length !== EQ_BANDS_HZ.length) return false;
  for (let i = 0; i < EQ_BANDS_HZ.length; i += 1) {
    if (Number(bands[i]) !== EQ_BANDS_HZ[i]) return false;
  }
  return true;
}

/**
 * Composite parametric EQ magnitude response in dB at `frequencyHz`,
 * matching `ParametricEqEngine.responseDbAt(hz)` (low shelf + 8 peaking bells
 * + high shelf, 48 kHz default).
 *
 * Primary signature: `evaluateEqCurveDb(gainsOrPreset, frequencyHz, options)`.
 * For convenience `(frequencyHz, gainsOrPreset, options)` is also accepted.
 * `gainsOrPreset` may be a 10-element array/typed array of dB gains, a preset
 * id string, a preset record with `.gains`, or null for a flat 0 dB response.
 *
 * Options:
 *   - `bandsHz`     band center frequencies (default `EQ_BANDS_HZ`)
 *   - `shapes`      per-band shapes `'low_shelf' | 'peaking' | 'high_shelf'`
 *                   (default `EQ_BAND_SHAPES` on the 10-band grid, otherwise all
 *                   peaking)
 *   - `qs`          per-band peaking Q values (default `EQ_BAND_Q` on the
 *                   10-band grid, otherwise `EQ_DEFAULT_Q`)
 *   - `q`           overrides every peaking band's Q
 *   - `shelfSlope`  Cookbook shelf slope S (default `EQ_SHELF_SLOPE` = 1.0)
 *   - `sampleRate`  engine sample rate, clamped to 8000 .. 192000 Hz
 *   - `bypass`      when true the response is flat 0 dB everywhere
 *
 * Frequencies are clamped to [0, sampleRate / 2] like the engine; non-finite
 * frequencies return 0.
 *
 * @param {unknown} gainsOrPreset
 * @param {number} [frequencyHz=1000]
 * @param {object} [options]
 * @returns {number} composite dB gain
 */
export function evaluateEqCurveDb(gainsOrPreset, frequencyHz = 1000, options = {}) {
  let source = gainsOrPreset;
  let freqArg = frequencyHz;
  if (
    typeof gainsOrPreset === 'number'
    && frequencyHz !== undefined
    && typeof frequencyHz !== 'number'
  ) {
    source = frequencyHz;
    freqArg = gainsOrPreset;
  }
  const opts = options && typeof options === 'object' ? options : {};
  if (opts.bypass === true || opts.bypassed === true) return 0;
  let frequency;
  if (typeof freqArg === 'number') frequency = freqArg;
  else if (typeof freqArg === 'string' && freqArg.trim() !== '') frequency = Number(freqArg);
  else frequency = Number.NaN;
  if (!Number.isFinite(frequency)) return 0;

  const gains = resolveCurveGains(source);
  const customBands = Array.isArray(opts.bandsHz) || ArrayBuffer.isView(opts.bandsHz);
  const bands = customBands ? Array.from(opts.bandsHz) : EQ_BANDS_HZ;
  const defaultGrid = sameBandGrid(bands);
  const shapesOpt = Array.isArray(opts.shapes) || ArrayBuffer.isView(opts.shapes) ? Array.from(opts.shapes) : null;
  const shapes = shapesOpt || (defaultGrid ? EQ_BAND_SHAPES : null);
  const qsOpt = Array.isArray(opts.qs) || ArrayBuffer.isView(opts.qs) ? Array.from(opts.qs) : null;
  const qOverrideFinite = opts.q !== undefined && opts.q !== null && Number.isFinite(Number(opts.q));
  const qOverride = qOverrideFinite ? Number(opts.q) : BIQUAD_DEFAULT_Q;
  const srRaw = Number(opts.sampleRate);
  const sampleRate = Number.isFinite(srRaw) ? clamp(srRaw, 8000, 192000) : EQ_DEFAULT_SAMPLE_RATE;
  const slopeRaw = Number(opts.shelfSlope);
  const shelfSlope = opts.shelfSlope !== undefined && opts.shelfSlope !== null && Number.isFinite(slopeRaw)
    ? slopeRaw
    : EQ_SHELF_SLOPE;

  let totalDb = 0;
  let anyBand = false;
  const len = bands.length;
  for (let i = 0; i < len; i += 1) {
    const center = Number(bands[i]);
    if (!Number.isFinite(center)) continue;
    const gain = Number(gains[i] ?? 0);
    if (!Number.isFinite(gain) || Math.abs(gain) < BIQUAD_ZERO_GAIN_EPSILON) continue;
    const shape = shapes && shapes[i] !== undefined ? String(shapes[i]) : 'peaking';
    let q;
    if (qOverrideFinite) q = qOverride;
    else if (qsOpt && qsOpt[i] !== undefined) q = Number(qsOpt[i]);
    else if (defaultGrid && shapes === EQ_BAND_SHAPES) q = EQ_BAND_Q[i] ?? BIQUAD_DEFAULT_Q;
    else q = BIQUAD_DEFAULT_Q;
    const coeffs = designBiquad(
      shape,
      center,
      clamp(gain, BIQUAD_MIN_GAIN_DB, BIQUAD_MAX_GAIN_DB),
      q,
      sampleRate,
      shelfSlope,
    );
    const db = biquadResponseDb(coeffs, frequency, sampleRate);
    if (Number.isFinite(db)) {
      totalDb += db;
      anyBand = true;
    }
  }
  if (!anyBand) return 0;
  return Number.isFinite(totalDb) ? totalDb : 0;
}

/**
 * Sample the composite EQ curve at `count` log-spaced frequencies between
 * `options.minHz` (20 Hz) and `options.maxHz` (20 kHz).
 * @param {unknown} gainsOrPreset
 * @param {number} [count=160]
 * @param {{bandsHz?: number[], q?: number, sampleRate?: number, bypass?: boolean, minHz?: number, maxHz?: number}} [options]
 * @returns {{t: number, freq: number, db: number}[]}
 */
export function sampleEqCurveDb(gainsOrPreset, count = 160, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const n = Math.max(2, Math.min(2048, Math.round(finite(Number(count), 160))));
  const minRaw = Number(opts.minHz);
  const minHz = Number.isFinite(minRaw) && minRaw > 0 ? minRaw : SPECTRUM_MIN_HZ;
  const maxRaw = Number(opts.maxHz);
  const maxHz = Number.isFinite(maxRaw) && maxRaw > minHz ? maxRaw : SPECTRUM_MAX_HZ;
  const points = new Array(n);
  for (let i = 0; i < n; i += 1) {
    const t = i / (n - 1);
    const freq = minHz * (maxHz / minHz) ** t;
    points[i] = { t, freq, db: evaluateEqCurveDb(gainsOrPreset, freq, opts) };
  }
  return points;
}

/* ── Synthetic 32-band spectrum ────────────────────────────────────────────── */

/**
 * Deterministic, loopable (64 s period) synthetic 32-band spectrum.
 *
 * The scene layers a 120 BPM sub kick, bass bed, moving formant-like
 * mid/high peaks, 16th-note air shimmer, snare ghost and per-bin flutter, so
 * the visualizer has musical motion with no audio files or network requests.
 * Everything is a pure function of `timeSec`, `options.seed` and `options.energy`.
 *
 * Options:
 *   - `bandCount`   number of log-spaced bins (default 32)
 *   - `minHz` / `maxHz`  frequency span (default 20 .. 20000 Hz)
 *   - `seed`        deterministic integer seed (default 0x9e3779b9)
 *   - `energy`      amplitude multiplier clamped to 0.2 .. 2.5 (default 1)
 *   - `eqGains`     optional array / preset id / preset record; when supplied
 *                   the spectrum is shaped by the composite EQ curve
 *   - `bypass`      when true, ignores `eqGains`
 *
 * @param {number|{time?: number, t?: number}} [timeSec=0]
 * @param {object} [options]
 * @returns {number[]} amplitudes in [0.02, 0.98], length `bandCount`
 */
export function generateSyntheticSpectrum(timeSec = 0, options = {}) {
  let rawTime = timeSec;
  let opts = options;
  if (timeSec && typeof timeSec === 'object' && !Array.isArray(timeSec)) {
    opts = timeSec;
    rawTime = opts.time ?? opts.t ?? 0;
  }
  const o = opts && typeof opts === 'object' ? opts : {};
  const bandCount = Math.max(2, Math.min(256, Math.round(finite(Number(o.bandCount), SPECTRUM_BANDS))));
  const t = wrap(finite(Number(rawTime), 0), SYNTH_PERIOD_SEC);
  const seedNum = Number(o.seed);
  const seed = Number.isFinite(seedNum) ? (Math.trunc(seedNum) >>> 0) : DEFAULT_SYNTH_SEED;
  const energyRaw = Number(o.energy);
  const energy = Number.isFinite(energyRaw) ? clamp(energyRaw, 0.2, 2.5) : 1;

  let eqGains = null;
  if (o.eqGains !== null && o.eqGains !== undefined && o.bypass !== true) {
    eqGains = resolveCurveGains(o.eqGains);
  }

  const freqs = spectrumFrequencies(bandCount, o.minHz, o.maxHz);

  // Periodic envelopes (all rates are integer multiples of 1 / 64 Hz).
  const kick = Math.exp(-wrap(t * 2, 1) * 8.5);
  const snare = Math.exp(-wrap(t + 0.5, 1) * 11);
  const hat = Math.exp(-wrap(t * 8, 1) * 14);
  const breathe = 0.86 + 0.14 * Math.sin(TAU * 0.125 * t);
  const bassLfo = 0.72 + 0.28 * Math.sin(TAU * 0.25 * t + 1.1);
  const midLfo = 0.65 + 0.35 * Math.sin(TAU * 0.375 * t + 2.2);

  const sweepA = 0.3 + 0.085 * Math.sin(TAU * 0.25 * t + 0.4);
  const sweepB = 0.55 + 0.095 * Math.sin(TAU * 0.1875 * t + 1.9);
  const sweepC = 0.79 + 0.065 * Math.sin(TAU * 0.3125 * t + 3.3);
  const pulseA = 0.55 + 0.45 * Math.sin(TAU * 0.5 * t + 0.9);
  const pulseB = 0.55 + 0.45 * Math.sin(TAU * 0.375 * t + 2.4);
  const pulseC = 0.5 + 0.5 * Math.sin(TAU * 0.625 * t + 4.1);

  const out = new Array(bandCount);
  for (let i = 0; i < bandCount; i += 1) {
    const u = i / (bandCount - 1);
    const phase = hash01(seed, i) * TAU;
    const flutterRate = 1.5 + 0.25 * (i % 9);

    const subWeight = Math.exp(-((u - 0.06) ** 2) / (2 * 0.07 ** 2));
    const bassWeight = Math.exp(-((u - 0.18) ** 2) / (2 * 0.13 ** 2));
    const midWeight = Math.exp(-((u - 0.5) ** 2) / (2 * 0.2 ** 2));
    const airWeight = clamp((u - 0.55) / 0.45, 0, 1) ** 1.6;

    const peakA = Math.exp(-((u - sweepA) ** 2) / (2 * 0.045 ** 2)) * pulseA;
    const peakB = Math.exp(-((u - sweepB) ** 2) / (2 * 0.052 ** 2)) * pulseB;
    const peakC = Math.exp(-((u - sweepC) ** 2) / (2 * 0.038 ** 2)) * pulseC;

    const kickWeight = (0.55 * subWeight + 0.45 * bassWeight) * kick;
    const hatWeight = airWeight * (0.34 + 0.58 * hat);
    const snareWeight = Math.exp(-((u - 0.62) ** 2) / (2 * 0.06 ** 2)) * snare;
    const flutter = 0.5 + 0.5 * Math.sin(TAU * flutterRate * t + phase);
    const noiseFloor = 0.065 + 0.05 * hash01(seed ^ 0x5bd1e995, i);

    let value = noiseFloor
      + 0.06 * flutter
      + 0.42 * bassWeight * bassLfo
      + 0.24 * kickWeight
      + 0.17 * midWeight * midLfo
      + 0.2 * hatWeight
      + 0.22 * airWeight
      + 0.21 * peakA
      + 0.19 * peakB
      + 0.17 * peakC
      + 0.14 * snareWeight;
    value *= energy;

    if (eqGains) {
      const db = evaluateEqCurveDb(eqGains, freqs[i]);
      value *= Math.min(4, 10 ** (db / 20));
    }

    // Soft saturation keeps boosted bins lively without hard clipping.
    const shaped = (value / (1 + 0.2 * value)) * 1.32;
    out[i] = roundTo(clamp(shaped, 0.02, 0.98), 4);
  }
  return out;
}

/* ── Geometry & frequency mapping helpers ──────────────────────────────────── */

const DEFAULT_CANVAS_WIDTH = 960;
const DEFAULT_CANVAS_HEIGHT = 460;

/**
 * Split canvas dimensions into a spectrum zone (top), a shared frequency
 * label strip and an EQ zone (bottom) on one shared log-frequency x axis.
 * @param {number} [width=960]
 * @param {number} [height=460]
 */
export function computeVisualizerLayout(width = DEFAULT_CANVAS_WIDTH, height = DEFAULT_CANVAS_HEIGHT) {
  const w = Math.max(260, roundTo(finite(Number(width), DEFAULT_CANVAS_WIDTH), 0));
  const h = Math.max(220, roundTo(finite(Number(height), DEFAULT_CANVAS_HEIGHT), 0));
  const narrow = w < 560;
  const padLeft = narrow ? 36 : 48;
  const padRight = 14;
  const padTop = 30;
  const padBottom = 14;
  const divider = 26;
  const x0 = padLeft;
  const x1 = w - padRight;
  const plotW = Math.max(40, x1 - x0);
  const usableH = Math.max(120, h - padTop - padBottom - divider);
  const specH = Math.round(usableH * 0.48);
  const eqH = usableH - specH;
  const spectrumY0 = padTop;
  const spectrumY1 = padTop + specH;
  const eqY0 = spectrumY1 + divider;
  const eqY1 = eqY0 + eqH;
  return {
    width: w,
    height: h,
    padding: { left: padLeft, right: padRight, top: padTop, bottom: padBottom },
    spectrum: { x0, x1, y0: spectrumY0, y1: spectrumY1, width: plotW, height: specH },
    eq: { x0, x1, y0: eqY0, y1: eqY1, width: plotW, height: eqH },
    dividerY: spectrumY1 + divider / 2,
    zeroY: eqY0 + eqH / 2,
    minHz: SPECTRUM_MIN_HZ,
    maxHz: SPECTRUM_MAX_HZ,
    dbRange: EQ_DISPLAY_DB,
    bandCount: EQ_BANDS_HZ.length,
  };
}

function ensureLayout(layout) {
  if (layout && layout.eq && layout.spectrum) return layout;
  return computeVisualizerLayout(
    layout && Number.isFinite(layout.width) ? layout.width : DEFAULT_CANVAS_WIDTH,
    layout && Number.isFinite(layout.height) ? layout.height : DEFAULT_CANVAS_HEIGHT,
  );
}

/** Map a frequency in Hz to an x coordinate on the shared log axis. */
export function frequencyToX(frequencyHz, layout) {
  const l = ensureLayout(layout);
  const f = clamp(finite(Number(frequencyHz), l.minHz), l.minHz, l.maxHz);
  const t = Math.log(f / l.minHz) / Math.log(l.maxHz / l.minHz);
  return l.eq.x0 + t * l.eq.width;
}

/** Map an x coordinate back to Hz on the shared log axis. */
export function xToFrequency(x, layout) {
  const l = ensureLayout(layout);
  const t = clamp((finite(Number(x), l.eq.x0) - l.eq.x0) / l.eq.width, 0, 1);
  return l.minHz * (l.maxHz / l.minHz) ** t;
}

/** Map an EQ gain in dB (display range ±15 dB) to a y coordinate. */
export function dbToY(db, layout) {
  const l = ensureLayout(layout);
  const d = clamp(finite(Number(db), 0), -l.dbRange, l.dbRange);
  const t = (l.dbRange - d) / (2 * l.dbRange);
  return l.eq.y0 + t * l.eq.height;
}

/** Map a y coordinate in the EQ zone back to dB. */
export function yToDb(y, layout) {
  const l = ensureLayout(layout);
  const t = clamp((finite(Number(y), l.eq.y1) - l.eq.y0) / l.eq.height, 0, 1);
  return l.dbRange - t * 2 * l.dbRange;
}

/* ── Color helpers ─────────────────────────────────────────────────────────── */

const CRIMSON_RGB = [255, 46, 88];
const CYAN_RGB = [56, 189, 248];
const GOLD_RGB = [245, 196, 81];
const WHITE_RGB = [255, 255, 255];
const CRIMSON_HOT_RGB = [255, 107, 139];
const CYAN_SOFT_RGB = [139, 220, 255];

function mixRgb(a, b, t) {
  const k = clamp(t, 0, 1);
  return [
    Math.round(a[0] + (b[0] - a[0]) * k),
    Math.round(a[1] + (b[1] - a[1]) * k),
    Math.round(a[2] + (b[2] - a[2]) * k),
  ];
}

function rgba(rgb, alpha = 1) {
  return `rgba(${rgb[0]}, ${rgb[1]}, ${rgb[2]}, ${clamp(alpha, 0, 1).toFixed(3)})`;
}

function bandRgb(index, count = EQ_BANDS_HZ.length) {
  const t = count <= 1 ? 0 : index / (count - 1);
  return t < 0.5
    ? mixRgb(CRIMSON_RGB, CRIMSON_HOT_RGB, t * 2)
    : mixRgb(CRIMSON_HOT_RGB, CYAN_RGB, (t - 0.5) * 2);
}

function spectrumRgb(index, count = SPECTRUM_BANDS) {
  const t = count <= 1 ? 0 : index / (count - 1);
  // Crimson lows -> hot magenta mids -> cyan highs.
  return t < 0.55
    ? mixRgb(CRIMSON_RGB, [190, 92, 255], t / 0.55)
    : mixRgb([190, 92, 255], CYAN_RGB, (t - 0.55) / 0.45);
}

function shadeRgb(rgb, factor) {
  return [
    Math.min(255, Math.round(rgb[0] * factor)),
    Math.min(255, Math.round(rgb[1] * factor)),
    Math.min(255, Math.round(rgb[2] * factor)),
  ];
}

/* ── Formatting helpers ────────────────────────────────────────────────────── */

const FONT_MONO = '"JetBrains Mono", ui-monospace, "SFMono-Regular", Menlo, Consolas, monospace';
const font = (weight, size) => `${weight} ${size}px ${FONT_MONO}`;

function formatHz(hz) {
  const f = finite(hz, 0);
  if (f >= 1000) {
    const k = f / 1000;
    return `${Number.isInteger(k) ? k : k.toFixed(2).replace(/0+$/, '').replace(/\.$/, '')} kHz`;
  }
  return `${Math.round(f)} Hz`;
}

function formatSignedDb(db) {
  const v = finite(db, 0);
  const rounded = Math.abs(v) < 0.05 ? 0 : v;
  return `${rounded >= 0 ? '+' : ''}${rounded.toFixed(1)} dB`;
}

/* ── Injected scoped stylesheet ────────────────────────────────────────────── */

const STYLE_ELEMENT_ID = 'bav-styles';

const VISUALIZER_CSS = `
/* Blood Aura — Audio Visualizer (32-band additive spectrum + Bose 10-band EQ) */
.bav {
  --bav-crimson: #ff2e58;
  --bav-crimson-hot: #ff6b8b;
  --bav-cyan: #38bdf8;
  --bav-cyan-soft: #8bdcff;
  --bav-void: #05050a;
  --bav-ink: #f8f6fb;
  --bav-muted: #a39fb0;
  --bav-line: rgba(255, 255, 255, 0.1);
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: clamp(14px, 2.2vw, 22px);
  border-radius: 22px;
  border: 1px solid var(--bav-line);
  background:
    radial-gradient(110% 130% at 0% 0%, rgba(255, 46, 88, 0.14), transparent 48%),
    radial-gradient(110% 130% at 100% 0%, rgba(56, 189, 248, 0.13), transparent 50%),
    linear-gradient(180deg, #0b0c16 0%, #06060c 60%, #05050a 100%);
  color: var(--bav-ink);
  font-family: "Space Grotesk", "Inter", system-ui, -apple-system, "Segoe UI", sans-serif;
  overflow: hidden;
  isolation: isolate;
}
.bav *,
.bav *::before,
.bav *::after { box-sizing: border-box; }
.bav::before {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image: repeating-linear-gradient(0deg, rgba(255, 255, 255, 0.022) 0 1px, transparent 1px 3px);
  opacity: 0.5;
  z-index: 0;
}
.bav > * { position: relative; z-index: 1; }
.bav-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.bav-titles { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
.bav-eyebrow {
  font: 600 10px/1.2 "JetBrains Mono", ui-monospace, Menlo, Consolas, monospace;
  letter-spacing: 0.18em;
  text-transform: uppercase;
  color: var(--bav-cyan-soft);
  opacity: 0.85;
}
.bav-title {
  margin: 0;
  font-size: clamp(17px, 2.2vw, 23px);
  line-height: 1.12;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--bav-ink);
}
.bav-title em {
  font-style: normal;
  background: linear-gradient(90deg, var(--bav-crimson-hot), #ffffff 48%, var(--bav-cyan-soft));
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}
.bav-readout {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 6px 11px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.13);
  background: rgba(8, 8, 17, 0.72);
  font: 600 10.5px/1.2 "JetBrains Mono", ui-monospace, Menlo, Consolas, monospace;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--bav-ink);
  white-space: nowrap;
}
.bav-readout::before {
  content: "";
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--bav-crimson);
  box-shadow: 0 0 10px var(--bav-crimson);
}
.bav-readout.is-bypassed::before {
  background: var(--bav-cyan);
  box-shadow: 0 0 10px var(--bav-cyan);
}
.bav-presets {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
}
.bav-pill,
.bav-btn {
  appearance: none;
  border: 1px solid rgba(255, 255, 255, 0.13);
  background: rgba(12, 13, 24, 0.82);
  color: var(--bav-muted);
  font: 600 11px/1.2 "JetBrains Mono", ui-monospace, Menlo, Consolas, monospace;
  letter-spacing: 0.04em;
  padding: 7px 11px;
  border-radius: 999px;
  cursor: pointer;
  transition: color 140ms ease, border-color 140ms ease, background 140ms ease, box-shadow 140ms ease, transform 140ms ease;
  touch-action: manipulation;
}
.bav-pill:hover,
.bav-btn:hover {
  color: var(--bav-ink);
  border-color: rgba(255, 255, 255, 0.28);
  transform: translateY(-1px);
}
.bav-pill.is-active {
  color: #fff;
  border-color: rgba(255, 46, 88, 0.75);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.32), rgba(56, 189, 248, 0.22));
  box-shadow: 0 0 18px rgba(255, 46, 88, 0.26), inset 0 0 12px rgba(255, 255, 255, 0.06);
}
.bav-btn[aria-pressed="true"] {
  color: #fff;
  border-color: rgba(56, 189, 248, 0.75);
  background: linear-gradient(135deg, rgba(56, 189, 248, 0.28), rgba(255, 46, 88, 0.2));
  box-shadow: 0 0 16px rgba(56, 189, 248, 0.24);
}
.bav-pill:focus-visible,
.bav-btn:focus-visible,
.bav-canvas:focus-visible {
  outline: 2px solid var(--bav-cyan-soft);
  outline-offset: 2px;
}
.bav-stage {
  position: relative;
  border-radius: 16px;
  overflow: hidden;
  border: 1px solid rgba(255, 255, 255, 0.08);
  background: #05050a;
  box-shadow: inset 0 0 42px rgba(0, 0, 0, 0.65);
}
.bav-canvas {
  display: block;
  width: 100%;
  height: clamp(360px, 50vw, 490px);
  touch-action: none;
  cursor: default;
  user-select: none;
  -webkit-user-select: none;
}
.bav-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px 14px;
  flex-wrap: wrap;
}
.bav-band-readout {
  font: 600 11px/1.3 "JetBrains Mono", ui-monospace, Menlo, Consolas, monospace;
  letter-spacing: 0.06em;
  color: var(--bav-ink);
  padding: 6px 10px;
  border-radius: 10px;
  border: 1px solid rgba(255, 255, 255, 0.09);
  background: rgba(8, 8, 17, 0.68);
}
.bav-actions { display: flex; flex-wrap: wrap; gap: 7px; }
.bav-hint {
  flex-basis: 100%;
  font: 500 10px/1.45 "JetBrains Mono", ui-monospace, Menlo, Consolas, monospace;
  letter-spacing: 0.04em;
  color: var(--bav-muted);
  opacity: 0.78;
}
.bav-sr {
  position: absolute;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  overflow: hidden;
  clip: rect(0 0 0 0);
  clip-path: inset(50%);
  white-space: nowrap;
  border: 0;
}
@media (max-width: 620px) {
  .bav { border-radius: 18px; gap: 10px; }
  .bav-readout { font-size: 9.5px; padding: 5px 9px; }
  .bav-pill, .bav-btn { font-size: 10px; padding: 6px 9px; }
  .bav-canvas { height: clamp(330px, 82vw, 430px); }
}
@media (prefers-reduced-motion: reduce) {
  .bav-pill, .bav-btn { transition: none; }
  .bav-pill:hover, .bav-btn:hover { transform: none; }
}
`;

function ensureStyles(doc, fallbackParent) {
  if (!doc) return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(STYLE_ELEMENT_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = STYLE_ELEMENT_ID;
    style.setAttribute('data-bav-styles', '');
    style.textContent = VISUALIZER_CSS;
    const target = doc.head || doc.documentElement || fallbackParent || doc.body;
    if (target && typeof target.appendChild === 'function') target.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

/* ── Canvas drawing primitives ─────────────────────────────────────────────── */

function roundedRectPath(ctx, x, y, width, height, radius) {
  const w = Math.max(0, width);
  const h = Math.max(0, height);
  const r = Math.max(0, Math.min(radius, w / 2, h / 2));
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.lineTo(x + w - r, y);
  ctx.quadraticCurveTo(x + w, y, x + w, y + r);
  ctx.lineTo(x + w, y + h - r);
  ctx.quadraticCurveTo(x + w, y + h, x + w - r, y + h);
  ctx.lineTo(x + r, y + h);
  ctx.quadraticCurveTo(x, y + h, x, y + h - r);
  ctx.lineTo(x, y + r);
  ctx.quadraticCurveTo(x, y, x + r, y);
  ctx.closePath();
}

function strokeLine(ctx, x0, y0, x1, y1) {
  ctx.beginPath();
  ctx.moveTo(x0, y0);
  ctx.lineTo(x1, y1);
  ctx.stroke();
}

/* ── mountAudioVisualizer ──────────────────────────────────────────────────── */

const mountedInstances = new WeakMap();

/**
 * Mount the interactive audio visualizer inside `containerEl`.
 *
 * @param {HTMLElement} containerEl
 * @param {{
 *   spatialAudio?: object,
 *   presetId?: string, // canonical id, protocol id, engine enum name or alias
 *   gains?: number[],
 *   selectedBand?: number,
 *   width?: number,
 *   height?: number,
 *   seed?: number,
 *   autoStart?: boolean,
 *   requestAnimationFrame?: (cb: (t: number) => void) => number,
 *   cancelAnimationFrame?: (id: number) => void,
 *   now?: () => number,
 *   window?: Window,
 *   ResizeObserver?: typeof ResizeObserver,
 *   devicePixelRatio?: number,
 *   onChange?: (snapshot: object) => void,
 * }} [options]
 * @returns {object|null} controller, or null when the container is invalid
 */
export function mountAudioVisualizer(containerEl, options = {}) {
  if (!containerEl || typeof containerEl !== 'object' || typeof containerEl.appendChild !== 'function') {
    return null;
  }
  const opts = options && typeof options === 'object' ? options : {};
  const doc = containerEl.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const previous = mountedInstances.get(containerEl);
  if (previous && typeof previous.destroy === 'function') {
    try { previous.destroy(); } catch { /* ignore stale instance teardown errors */ }
  }

  const spatialAudio = opts.spatialAudio && typeof opts.spatialAudio === 'object' ? opts.spatialAudio : null;
  const win = opts.window || doc.defaultView || (typeof window !== 'undefined' ? window : null);

  ensureStyles(doc, containerEl);

  /* ── Resolve rAF / clock ─────────────────────────────────────────────── */

  const raf = typeof opts.requestAnimationFrame === 'function'
    ? (cb) => opts.requestAnimationFrame(cb)
    : win && typeof win.requestAnimationFrame === 'function'
      ? (cb) => win.requestAnimationFrame(cb)
      : typeof globalThis !== 'undefined' && typeof globalThis.requestAnimationFrame === 'function'
        ? (cb) => globalThis.requestAnimationFrame(cb)
        : null;
  const caf = typeof opts.cancelAnimationFrame === 'function'
    ? (id) => opts.cancelAnimationFrame(id)
    : win && typeof win.cancelAnimationFrame === 'function'
      ? (id) => win.cancelAnimationFrame(id)
      : typeof globalThis !== 'undefined' && typeof globalThis.cancelAnimationFrame === 'function'
        ? (id) => globalThis.cancelAnimationFrame(id)
        : null;
  const clockNow = typeof opts.now === 'function'
    ? () => opts.now()
    : win && win.performance && typeof win.performance.now === 'function'
      ? () => win.performance.now()
      : typeof performance !== 'undefined' && typeof performance.now === 'function'
        ? () => performance.now()
        : () => Date.now();

  function prefersReducedMotion() {
    try {
      const mq = win && typeof win.matchMedia === 'function'
        ? win.matchMedia('(prefers-reduced-motion: reduce)')
        : null;
      return Boolean(mq && mq.matches);
    } catch {
      return false;
    }
  }

  /* ── State ───────────────────────────────────────────────────────────── */

  let initialPreset;
  if (typeof opts.presetId === 'string' && opts.presetId.trim()) {
    initialPreset = resolveEqPreset(opts.presetId);
  } else if (Array.isArray(opts.gains) || ArrayBuffer.isView(opts.gains)) {
    const matched = matchEqPreset(opts.gains);
    initialPreset = matched === CUSTOM_EQ_PRESET_ID ? BOSE_EQ_PRESETS.flat_reference : BOSE_EQ_PRESETS[matched];
  } else if (spatialAudio && typeof spatialAudio.eqPreset === 'string' && canonicalPresetId(spatialAudio.eqPreset)) {
    initialPreset = resolveEqPreset(spatialAudio.eqPreset);
  } else {
    initialPreset = BOSE_EQ_PRESETS[DEFAULT_EQ_PRESET_ID];
  }

  const initialGains = Array.isArray(opts.gains) || ArrayBuffer.isView(opts.gains)
    ? normalizeEqGains(opts.gains)
    : initialPreset.gains.slice();
  const initialPresetId = typeof opts.presetId === 'string' && opts.presetId.trim()
    ? initialPreset.id
    : (Array.isArray(opts.gains) || ArrayBuffer.isView(opts.gains)
      ? matchEqPreset(initialGains)
      : initialPreset.id);

  const state = {
    presetId: initialPresetId,
    gains: initialGains,
    bypass: false,
    selectedBand: clamp(Math.round(finite(Number(opts.selectedBand), 5)), 0, EQ_BANDS_HZ.length - 1),
    hoverBand: -1,
    draggingBand: -1,
    dragPointerId: null,
    pulse: 0,
    time: Number.isFinite(Number(opts.time)) ? Number(opts.time) : 0,
    announcement: '',
  };

  const spectrumSeed = Number.isFinite(Number(opts.seed)) ? Math.trunc(Number(opts.seed)) >>> 0 : DEFAULT_SYNTH_SEED;

  /* ── Buffers & layout ────────────────────────────────────────────────── */

  const smoothed = new Float32Array(SPECTRUM_BANDS);
  const peaks = new Float32Array(SPECTRUM_BANDS);
  let smoothedReady = false;
  let spectrumGainLin = null;

  let cssWidth = 0;
  let cssHeight = 0;
  let dpr = 1;
  let layout = null;

  let running = false;
  let destroyed = false;
  let rafId = null;
  let lastFrameTs = null;
  let resizeObserver = null;
  let booted = false;

  /* ── Build DOM (no innerHTML: works with minimal DOM shims) ──────────── */

  const makeEl = (tag, className, attrs) => {
    const el = doc.createElement(tag);
    if (className) el.className = className;
    if (attrs) {
      for (const [key, value] of Object.entries(attrs)) {
        if (value === undefined || value === null || value === false) continue;
        el.setAttribute(key, value === true ? '' : String(value));
      }
    }
    return el;
  };

  const rootEl = makeEl('section', 'bav', { 'data-bav-root': '', 'aria-label': 'Blood Aura 32-band spectrum and Bose 10-band EQ visualizer' });

  const headEl = makeEl('header', 'bav-head');
  const titlesEl = makeEl('div', 'bav-titles');
  const eyebrowEl = makeEl('span', 'bav-eyebrow');
  eyebrowEl.textContent = 'ADDITIVE-OPTICS DSP · BOSE OPEN-EAR AUDIO';
  const titleEl = makeEl('h3', 'bav-title');
  const titleEm = makeEl('em');
  titleEm.textContent = '32-Band Spectrum + 10-Band EQ';
  titleEl.appendChild(titleEm);
  titlesEl.appendChild(eyebrowEl);
  titlesEl.appendChild(titleEl);
  const readoutEl = makeEl('div', 'bav-readout', { 'data-bav-readout': '', role: 'status', 'aria-live': 'off' });
  headEl.appendChild(titlesEl);
  headEl.appendChild(readoutEl);

  const presetsEl = makeEl('div', 'bav-presets', { role: 'group', 'aria-label': 'Bose EQ presets' });
  const presetButtons = new Map();
  for (const id of BOSE_EQ_PRESET_IDS) {
    const preset = BOSE_EQ_PRESETS[id];
    const btn = makeEl('button', 'bav-pill', {
      type: 'button',
      'data-bav-preset': id,
      'aria-pressed': 'false',
      title: `${preset.label} — ${preset.blurb}`,
    });
    btn.textContent = preset.label;
    presetsEl.appendChild(btn);
    presetButtons.set(id, btn);
  }

  const stageEl = makeEl('div', 'bav-stage');
  const canvas = makeEl('canvas', 'bav-canvas', {
    tabindex: '0',
    role: 'img',
    'data-bav-canvas': '',
    'aria-label': 'Interactive 32-band additive-optics spectrum and Bose 10-band EQ curve. Drag the ten EQ nodes, or focus and use left/right arrows to pick a band, up/down arrows to adjust it, Page Up/Down for larger steps, B to bypass and P to cycle presets.',
  });
  const ctx = typeof canvas.getContext === 'function' ? canvas.getContext('2d') : null;
  stageEl.appendChild(canvas);

  const footerEl = makeEl('div', 'bav-footer');
  const bandReadoutEl = makeEl('div', 'bav-band-readout', { 'data-bav-band-readout': '', 'aria-live': 'off' });
  const actionsEl = makeEl('div', 'bav-actions');

  const transportBtn = makeEl('button', 'bav-btn', { type: 'button', 'data-bav-action': 'transport', 'aria-pressed': 'false', title: 'Play or pause the synthetic spectrum animation' });
  const bypassBtn = makeEl('button', 'bav-btn', { type: 'button', 'data-bav-action': 'bypass', 'aria-pressed': 'false', title: 'Bypass the EQ (keyboard: B)' });
  bypassBtn.textContent = 'Bypass';
  const resetBtn = makeEl('button', 'bav-btn', { type: 'button', 'data-bav-action': 'reset', title: 'Reset all bands to 0 dB (Flat)' });
  resetBtn.textContent = 'Reset';
  const auditionBtn = makeEl('button', 'bav-btn', { type: 'button', 'data-bav-action': 'audition', title: 'Trigger a visual pulse and audition the matching Bose spatial mode sting' });
  auditionBtn.textContent = 'Audition';
  actionsEl.appendChild(transportBtn);
  actionsEl.appendChild(bypassBtn);
  actionsEl.appendChild(resetBtn);
  actionsEl.appendChild(auditionBtn);

  const hintEl = makeEl('div', 'bav-hint');
  hintEl.textContent = 'Drag the 10 crimson→cyan nodes · double-click a node to zero it · ←/→ band · ↑/↓ ±0.5 dB (Shift ±0.1) · P preset · B bypass';
  const liveEl = makeEl('div', 'bav-sr', { 'data-bav-live': '', 'aria-live': 'polite', 'aria-atomic': 'true' });

  footerEl.appendChild(bandReadoutEl);
  footerEl.appendChild(actionsEl);
  footerEl.appendChild(hintEl);

  rootEl.appendChild(headEl);
  rootEl.appendChild(presetsEl);
  rootEl.appendChild(stageEl);
  rootEl.appendChild(footerEl);
  rootEl.appendChild(liveEl);
  containerEl.appendChild(rootEl);

  const elements = {
    rootEl,
    headEl,
    readoutEl,
    presetsEl,
    presetButtons,
    stageEl,
    canvas,
    ctx,
    footerEl,
    bandReadoutEl,
    actionsEl,
    transportBtn,
    bypassBtn,
    resetBtn,
    auditionBtn,
    hintEl,
    liveEl,
  };

  /* ── Disposers ───────────────────────────────────────────────────────── */

  const disposers = [];
  function listen(target, type, handler, listenerOpts) {
    if (!target || typeof target.addEventListener !== 'function') return;
    try {
      target.addEventListener(type, handler, listenerOpts);
      disposers.push(() => {
        try { target.removeEventListener?.(type, handler, listenerOpts); } catch { /* ignore */ }
      });
    } catch { /* ignore */ }
  }

  /* ── EQ / spectrum cache ─────────────────────────────────────────────── */

  function spectrumDbAt(freq) {
    if (state.bypass) return 0;
    return evaluateEqCurveDb(state.gains, freq);
  }

  function invalidateSpectrumGains() {
    spectrumGainLin = new Float64Array(SPECTRUM_BANDS);
    for (let i = 0; i < SPECTRUM_BANDS; i += 1) {
      const db = spectrumDbAt(SPECTRUM_FREQUENCIES_HZ[i]);
      spectrumGainLin[i] = clamp(10 ** (db / 20), 0.05, 5);
    }
  }

  function bandCompositeDb(index) {
    return evaluateEqCurveDb(state.gains, EQ_BANDS_HZ[index]);
  }

  function currentPreset() {
    return Object.hasOwn(BOSE_EQ_PRESETS, state.presetId) ? BOSE_EQ_PRESETS[state.presetId] : null;
  }

  function currentPresetLabel() {
    const preset = currentPreset();
    return preset ? preset.label : 'Custom EQ';
  }

  function getBandPoint(index) {
    const idx = clamp(Math.round(finite(Number(index), 0)), 0, EQ_BANDS_HZ.length - 1);
    const l = ensureLayout(layout || computeVisualizerLayout(cssWidth || DEFAULT_CANVAS_WIDTH, cssHeight || DEFAULT_CANVAS_HEIGHT));
    const compositeDb = bandCompositeDb(idx);
    return {
      index: idx,
      frequencyHz: EQ_BANDS_HZ[idx],
      x: frequencyToX(EQ_BANDS_HZ[idx], l),
      y: dbToY(compositeDb, l),
      gainDb: compositeDb,
      bandGainDb: state.gains[idx],
    };
  }

  /* ── UI sync ─────────────────────────────────────────────────────────── */

  function announce(text) {
    state.announcement = String(text);
    if (liveEl) liveEl.textContent = state.announcement;
  }

  function syncUI() {
    const preset = currentPreset();
    const label = preset ? preset.label : 'Custom EQ';
    for (const [id, btn] of presetButtons) {
      const active = state.presetId === id;
      if (btn.classList) btn.classList.toggle('is-active', active);
      btn.setAttribute('aria-pressed', active ? 'true' : 'false');
    }
    readoutEl.textContent = `${label} · ${state.bypass ? 'BYPASSED' : 'ACTIVE'}`;
    if (readoutEl.classList) readoutEl.classList.toggle('is-bypassed', state.bypass);
    const sel = state.selectedBand;
    const point = getBandPoint(sel);
    bandReadoutEl.textContent = `BAND ${String(sel + 1).padStart(2, '0')}/${EQ_BANDS_HZ.length} · ${formatHz(EQ_BANDS_HZ[sel])} · ${formatSignedDb(point.gainDb)}`;
    bandReadoutEl.setAttribute('data-band', String(sel));
    bypassBtn.setAttribute('aria-pressed', state.bypass ? 'true' : 'false');
    bypassBtn.textContent = state.bypass ? 'Bypass · ON' : 'Bypass';
    transportBtn.setAttribute('aria-pressed', running ? 'true' : 'false');
    transportBtn.textContent = running ? 'Pause' : 'Play';
  }

  function notifyChange() {
    if (typeof opts.onChange === 'function') {
      try { opts.onChange(controller.snapshot()); } catch { /* host callback errors must not break the visualizer */ }
    }
  }

  function afterStateChange() {
    if (destroyed) return;
    if (!running) renderFrame(state.time, 0);
    notifyChange();
  }

  function applyPresetToAudio(preset) {
    if (!spatialAudio || !preset || !preset.eqPreset) return false;
    if (typeof spatialAudio.setEqPreset !== 'function') return false;
    try {
      spatialAudio.setEqPreset(preset.eqPreset);
      return true;
    } catch {
      return false;
    }
  }

  /* ── State mutations ─────────────────────────────────────────────────── */

  function commitGain(index, nextParam, { pulse = 0.2 } = {}) {
    const rounded = roundTo(clamp(nextParam, EQ_DB_MIN, EQ_DB_MAX), 2);
    state.gains[index] = rounded;
    if (state.bypass) state.bypass = false;
    state.presetId = matchEqPreset(state.gains);
    state.pulse = Math.min(1.45, state.pulse + pulse);
    invalidateSpectrumGains();
    syncUI();
    afterStateChange();
    return state.gains[index];
  }

  function setPreset(presetId, setOpts = {}) {
    if (destroyed) return null;
    const o = setOpts && typeof setOpts === 'object' ? setOpts : {};
    const preset = resolveEqPreset(presetId);
    state.presetId = preset.id;
    state.gains = preset.gains.slice();
    state.bypass = false;
    state.pulse = Math.min(1.45, state.pulse + 0.35);
    invalidateSpectrumGains();
    if (o.applyToAudio !== false) applyPresetToAudio(preset);
    syncUI();
    announce(`${preset.label} preset loaded · ${preset.blurb}.`);
    afterStateChange();
    return preset.id;
  }

  function setGain(bandIndex, gainDb) {
    if (destroyed) return null;
    const idx = Number(bandIndex);
    if (!Number.isInteger(idx) || idx < 0 || idx >= EQ_BANDS_HZ.length) return null;
    const raw = Number(gainDb);
    if (!Number.isFinite(raw)) return null;
    state.selectedBand = idx;
    const applied = commitGain(idx, raw, { pulse: 0.25 });
    const label = currentPresetLabel();
    announce(`Band ${formatHz(EQ_BANDS_HZ[idx])} set to ${formatSignedDb(bandCompositeDb(idx))} · ${label}.`);
    return applied;
  }

  function setGains(gains, setOpts = {}) {
    if (destroyed) return controller.getGains();
    const o = setOpts && typeof setOpts === 'object' ? setOpts : {};
    let source = gains;
    if (gains && typeof gains === 'object' && !Array.isArray(gains) && !ArrayBuffer.isView(gains) && Array.isArray(gains.gains)) {
      source = gains.gains;
    }
    const next = normalizeEqGains(source);
    state.gains = next;
    state.bypass = false;
    let presetId;
    if (typeof o.presetId === 'string' && o.presetId.trim()) {
      if (o.presetId.trim().toLowerCase() === CUSTOM_EQ_PRESET_ID) {
        presetId = CUSTOM_EQ_PRESET_ID;
      } else {
        presetId = canonicalPresetId(o.presetId) || DEFAULT_EQ_PRESET_ID;
      }
    } else {
      presetId = matchEqPreset(next);
    }
    state.presetId = presetId;
    invalidateSpectrumGains();
    if (o.applyToAudio !== false && Object.hasOwn(BOSE_EQ_PRESETS, presetId)) {
      applyPresetToAudio(BOSE_EQ_PRESETS[presetId]);
    }
    syncUI();
    announce(`${currentPresetLabel()} curve loaded.`);
    afterStateChange();
    return controller.getGains();
  }

  function setBypass(bypass) {
    if (destroyed) return false;
    state.bypass = Boolean(bypass);
    invalidateSpectrumGains();
    syncUI();
    announce(state.bypass ? 'EQ bypassed · flat spectrum response.' : 'EQ active.');
    afterStateChange();
    return state.bypass;
  }

  function toggleBypass() {
    return setBypass(!state.bypass);
  }

  function selectBand(index) {
    if (destroyed) return -1;
    const n = EQ_BANDS_HZ.length;
    const idx = ((Math.round(finite(Number(index), 0)) % n) + n) % n;
    state.selectedBand = idx;
    syncUI();
    announce(`Band ${idx + 1} of ${n} selected · ${formatHz(EQ_BANDS_HZ[idx])} · ${formatSignedDb(bandCompositeDb(idx))}.`);
    afterStateChange();
    return idx;
  }

  function nudgeBand(index, deltaDb) {
    if (destroyed) return null;
    const idx = clamp(Math.round(finite(Number(index), 0)), 0, EQ_BANDS_HZ.length - 1);
    const delta = finite(Number(deltaDb), 0);
    const next = roundTo(state.gains[idx] + delta, 1);
    state.selectedBand = idx;
    const applied = commitGain(idx, next, { pulse: 0.18 });
    announce(`Band ${formatHz(EQ_BANDS_HZ[idx])} ${formatSignedDb(bandCompositeDb(idx))} · ${currentPresetLabel()}.`);
    return applied;
  }

  function resetBand(index) {
    if (destroyed) return null;
    const idx = clamp(Math.round(finite(Number(index), 0)), 0, EQ_BANDS_HZ.length - 1);
    state.selectedBand = idx;
    const applied = commitGain(idx, 0, { pulse: 0.2 });
    announce(`Band ${formatHz(EQ_BANDS_HZ[idx])} reset to 0 dB band gain · ${currentPresetLabel()}.`);
    return applied;
  }

  function resetEq() {
    return setPreset('flat_reference');
  }

  /* ── Audition / spatial audio integration ────────────────────────────── */

  function audition() {
    if (destroyed) return false;
    state.pulse = Math.min(1.45, Math.max(state.pulse, 0.9) + 0.35);
    const preset = currentPreset();
    const mode = preset && preset.mode ? preset.mode : (AURA_MODE_BY_PRESET[state.presetId] || 'spatial_sandbox');
    let played = false;
    if (spatialAudio) {
      try {
        const unlocked = typeof spatialAudio.unlock === 'function' ? spatialAudio.unlock() : null;
        if (unlocked && typeof unlocked.catch === 'function') unlocked.catch(() => {});
      } catch { /* ignore autoplay / unlock failures */ }
      try {
        if (typeof spatialAudio.playModeShift === 'function') {
          played = spatialAudio.playModeShift(mode) !== false;
        } else if (typeof spatialAudio.playCurveBend === 'function') {
          const angle = -90 + (180 * state.selectedBand) / (EQ_BANDS_HZ.length - 1);
          played = spatialAudio.playCurveBend(angle) !== false;
        } else if (typeof spatialAudio.playGlassTap === 'function') {
          const x = (state.selectedBand - 4.5) * 0.14;
          played = spatialAudio.playGlassTap({ x, y: 0.05, z: 0.7 }) !== false;
        }
      } catch {
        played = false;
      }
    }
    announce(`${currentPresetLabel()} audition pulse.`);
    if (!running) renderFrame(state.time, 0);
    return played;
  }

  /* ── Rendering ───────────────────────────────────────────────────────── */

  function computeTargets(time) {
    const raw = generateSyntheticSpectrum(time, {
      seed: spectrumSeed,
      bandCount: SPECTRUM_BANDS,
      minHz: SPECTRUM_MIN_HZ,
      maxHz: SPECTRUM_MAX_HZ,
      energy: 1 + state.pulse * 0.72,
    });
    const targets = new Float32Array(SPECTRUM_BANDS);
    const lin = spectrumGainLin || new Float64Array(SPECTRUM_BANDS).fill(1);
    for (let i = 0; i < SPECTRUM_BANDS; i += 1) {
      const gain = state.bypass ? 1 : lin[i];
      targets[i] = clamp(raw[i] * 0.86 * gain, 0.02, 1);
    }
    return targets;
  }

  function drawBackground(g) {
    const { width: W, height: H } = g;
    const l = layout;
    g.save();
    g.globalCompositeOperation = 'source-over';
    const bg = g.createLinearGradient(0, 0, 0, H);
    bg.addColorStop(0, '#0a0b15');
    bg.addColorStop(0.55, '#06060d');
    bg.addColorStop(1, '#040408');
    g.fillStyle = bg;
    g.fillRect(0, 0, W, H);

    g.globalCompositeOperation = 'lighter';
    const crimsonGlow = g.createRadialGradient(
      l.eq.x0 + l.eq.width * 0.08, l.spectrum.y1, 0,
      l.eq.x0 + l.eq.width * 0.08, l.spectrum.y1, Math.max(W * 0.48, 220),
    );
    crimsonGlow.addColorStop(0, rgba(CRIMSON_RGB, 0.17));
    crimsonGlow.addColorStop(0.5, rgba(CRIMSON_RGB, 0.05));
    crimsonGlow.addColorStop(1, rgba(CRIMSON_RGB, 0));
    g.fillStyle = crimsonGlow;
    g.fillRect(0, 0, W, H);

    const cyanGlow = g.createRadialGradient(
      l.eq.x1 - l.eq.width * 0.08, l.spectrum.y0, 0,
      l.eq.x1 - l.eq.width * 0.08, l.spectrum.y0, Math.max(W * 0.5, 240),
    );
    cyanGlow.addColorStop(0, rgba(CYAN_RGB, 0.15));
    cyanGlow.addColorStop(0.5, rgba(CYAN_RGB, 0.045));
    cyanGlow.addColorStop(1, rgba(CYAN_RGB, 0));
    g.fillStyle = cyanGlow;
    g.fillRect(0, 0, W, H);
    g.restore();
  }

  function drawCaptions(g) {
    const l = layout;
    const y = 14;
    g.save();
    g.font = font(700, 10);
    g.textBaseline = 'middle';

    // Left: spectrum caption
    g.globalCompositeOperation = 'lighter';
    g.fillStyle = rgba(CRIMSON_RGB, 0.95);
    g.shadowColor = rgba(CRIMSON_RGB, 0.9);
    g.shadowBlur = 10;
    g.beginPath();
    g.arc(l.spectrum.x0 + 4, y, 3, 0, TAU);
    g.fill();
    g.shadowBlur = 0;
    g.fillStyle = 'rgba(248, 246, 251, 0.76)';
    g.textAlign = 'left';
    g.fillText('32-BAND ADDITIVE SPECTRUM', l.spectrum.x0 + 13, y + 0.5);

    // Right: EQ caption
    g.fillStyle = rgba(CYAN_RGB, 0.95);
    g.shadowColor = rgba(CYAN_RGB, 0.9);
    g.shadowBlur = 10;
    g.beginPath();
    g.arc(l.eq.x1 - 4, y, 3, 0, TAU);
    g.fill();
    g.shadowBlur = 0;
    g.fillStyle = 'rgba(248, 246, 251, 0.76)';
    g.textAlign = 'right';
    g.fillText('BOSE 10-BAND PARAMETRIC EQ · ±12 dB', l.eq.x1 - 13, y + 0.5);
    g.restore();
  }

  function drawSpectrum(g) {
    const l = layout;
    const s = l.spectrum;

    // Grid + frame
    g.save();
    g.strokeStyle = 'rgba(255, 255, 255, 0.055)';
    g.lineWidth = 1;
    for (let k = 1; k <= 3; k += 1) {
      const y = s.y0 + (s.height * k) / 4;
      strokeLine(g, s.x0, y + 0.5, s.x1, y + 0.5);
    }
    g.strokeStyle = 'rgba(255, 255, 255, 0.07)';
    strokeLine(g, s.x0 + 0.5, s.y0, s.x0 + 0.5, s.y1);
    strokeLine(g, s.x1 - 0.5, s.y0, s.x1 - 0.5, s.y1);
    g.restore();

    const slot = s.width / SPECTRUM_BANDS;
    const barW = Math.max(3, Math.min(20, slot * 0.58));
    const segments = 15;
    const segH = s.height / segments;

    g.save();
    g.globalCompositeOperation = 'lighter';
    for (let i = 0; i < SPECTRUM_BANDS; i += 1) {
      const value = clamp(smoothed[i], 0, 1);
      const peak = clamp(peaks[i], 0, 1);
      const x = s.x0 + (i + 0.5) * slot;
      const col = spectrumRgb(i, SPECTRUM_BANDS);
      const lit = Math.max(1, Math.min(segments, Math.round(value * segments)));
      const topY = s.y1 - value * s.height;

      // Wide additive aura behind the bar column.
      const aura = g.createLinearGradient(0, s.y1, 0, topY);
      aura.addColorStop(0, rgba(col, 0.2));
      aura.addColorStop(0.6, rgba(col, 0.11));
      aura.addColorStop(1, rgba(mixRgb(col, WHITE_RGB, 0.5), 0.06));
      g.fillStyle = aura;
      g.fillRect(x - slot * 0.46, topY, slot * 0.92, Math.max(0, value * s.height));

      // One soft additive glow silhouette per bar (cheap single shadow pass),
      // then crisp segmented optical cells without per-segment shadow cost.
      const barHeight = Math.max(1, value * s.height);
      g.shadowColor = rgba(col, 0.85);
      g.shadowBlur = 13 + state.pulse * 9;
      g.fillStyle = rgba(col, 0.3);
      roundedRectPath(g, x - barW / 2, topY, barW, barHeight, Math.min(3, barW / 2));
      g.fill();
      g.shadowBlur = 0;

      const barGrad = g.createLinearGradient(0, s.y1, 0, s.y0);
      barGrad.addColorStop(0, rgba(col, 0.92));
      barGrad.addColorStop(0.55, rgba(mixRgb(col, WHITE_RGB, 0.16), 0.86));
      barGrad.addColorStop(1, rgba(mixRgb(col, WHITE_RGB, 0.5), 0.95));
      g.fillStyle = barGrad;
      for (let seg = 0; seg < lit; seg += 1) {
        const segTop = s.y1 - (seg + 1) * segH;
        const segHeight = Math.max(1, segH - 2.1);
        const isTop = seg === lit - 1;
        g.globalAlpha = isTop ? 0.98 : 0.48 + 0.32 * (seg / segments);
        roundedRectPath(g, x - barW / 2, segTop + 1.15, barW, segHeight, Math.min(2.4, barW / 3));
        g.fill();
      }
      g.globalAlpha = 1;

      // White-hot top edge + glowing peak cap.
      g.shadowColor = rgba(mixRgb(col, WHITE_RGB, 0.55), 0.9);
      g.shadowBlur = 9;
      g.fillStyle = rgba(mixRgb(col, WHITE_RGB, 0.62), 0.92);
      roundedRectPath(g, x - barW * 0.24, topY + 0.8, barW * 0.48, Math.min(3.2, Math.max(1.6, segH * 0.46)), 1.4);
      g.fill();

      const peakY = s.y1 - peak * s.height;
      g.shadowColor = rgba(GOLD_RGB, 0.85);
      g.shadowBlur = 6;
      g.fillStyle = rgba(mixRgb(GOLD_RGB, col, 0.35), 0.94);
      roundedRectPath(g, x - barW / 2, clamp(peakY, s.y0, s.y1 - 2), barW, 2.2, 1.1);
      g.fill();
      g.shadowBlur = 0;
    }

    // Optical floor line: crimson -> cyan additive baseline.
    const floor = g.createLinearGradient(s.x0, 0, s.x1, 0);
    floor.addColorStop(0, rgba(CRIMSON_RGB, 0.85));
    floor.addColorStop(0.5, rgba(mixRgb(CRIMSON_RGB, CYAN_RGB, 0.5), 0.45));
    floor.addColorStop(1, rgba(CYAN_RGB, 0.85));
    g.strokeStyle = floor;
    g.lineWidth = 1.6;
    g.shadowColor = rgba(CYAN_RGB, 0.55);
    g.shadowBlur = 12;
    strokeLine(g, s.x0, s.y1, s.x1, s.y1);
    g.restore();
  }

  function drawFrequencyStrip(g) {
    const l = layout;
    const y = l.dividerY;
    g.save();
    g.font = font(600, 10);
    g.textAlign = 'center';
    g.textBaseline = 'middle';
    for (let i = 0; i < EQ_BANDS_HZ.length; i += 1) {
      const x = frequencyToX(EQ_BANDS_HZ[i], l);
      const active = i === state.selectedBand || i === state.draggingBand;
      const col = bandRgb(i);
      if (active) {
        g.fillStyle = rgba(mixRgb(col, WHITE_RGB, 0.45), 0.98);
        g.shadowColor = rgba(col, 0.9);
        g.shadowBlur = 8;
      } else {
        g.fillStyle = 'rgba(163, 159, 176, 0.72)';
        g.shadowBlur = 0;
      }
      g.fillText(EQ_BAND_LABELS[i], x, y + 0.5);
    }
    g.restore();
  }

  function drawEqPanel(g) {
    const l = layout;
    const e = l.eq;
    const zeroY = l.zeroY;
    const bypassed = state.bypass;

    // Panel backdrop + frame.
    g.save();
    g.fillStyle = 'rgba(255, 255, 255, 0.02)';
    g.fillRect(e.x0, e.y0, e.width, e.height);
    g.strokeStyle = 'rgba(255, 255, 255, 0.075)';
    g.lineWidth = 1;
    g.strokeRect(e.x0 + 0.5, e.y0 + 0.5, e.width - 1, e.height - 1);
    g.restore();

    // Horizontal dB grid + left axis labels.
    g.save();
    g.font = font(500, 9.5);
    g.textAlign = 'right';
    g.textBaseline = 'middle';
    const gridDbs = [12, 6, 0, -6, -12];
    for (const db of gridDbs) {
      const y = dbToY(db, l);
      g.beginPath();
      g.moveTo(e.x0, y + 0.5);
      g.lineTo(e.x1, y + 0.5);
      if (db === 0) {
        g.setLineDash([4, 5]);
        g.strokeStyle = 'rgba(248, 246, 251, 0.34)';
      } else {
        g.setLineDash([]);
        g.strokeStyle = 'rgba(255, 255, 255, 0.06)';
      }
      g.lineWidth = 1;
      g.stroke();
      g.setLineDash([]);
      g.fillStyle = db === 0 ? 'rgba(248, 246, 251, 0.66)' : 'rgba(163, 159, 176, 0.62)';
      g.fillText(db > 0 ? `+${db}` : String(db), e.x0 - 8, y + 0.5);
    }
    g.restore();

    // Vertical band guides.
    g.save();
    for (let i = 0; i < EQ_BANDS_HZ.length; i += 1) {
      const x = frequencyToX(EQ_BANDS_HZ[i], l);
      const active = i === state.selectedBand || i === state.draggingBand;
      g.strokeStyle = active ? rgba(bandRgb(i), 0.24) : 'rgba(255, 255, 255, 0.04)';
      g.lineWidth = 1;
      strokeLine(g, x + 0.5, e.y0, x + 0.5, e.y1);
    }
    g.restore();

    // Curve samples (true composite RBJ peaking cascade response).
    const curveSegments = 168;
    const curve = new Array(curveSegments + 1);
    for (let k = 0; k <= curveSegments; k += 1) {
      const t = k / curveSegments;
      const freq = l.minHz * (l.maxHz / l.minHz) ** t;
      const db = evaluateEqCurveDb(state.gains, freq);
      curve[k] = {
        x: e.x0 + t * e.width,
        y: dbToY(db, l),
        db,
      };
    }

    const traceCurve = () => {
      g.beginPath();
      g.moveTo(curve[0].x, curve[0].y);
      for (let k = 1; k < curve.length; k += 1) g.lineTo(curve[k].x, curve[k].y);
    };

    // Translucent fill between curve and 0 dB line.
    g.save();
    g.globalCompositeOperation = 'lighter';
    g.beginPath();
    g.moveTo(curve[0].x, zeroY);
    for (let k = 0; k < curve.length; k += 1) g.lineTo(curve[k].x, curve[k].y);
    g.lineTo(curve[curve.length - 1].x, zeroY);
    g.closePath();
    const fillGrad = g.createLinearGradient(e.x0, 0, e.x1, 0);
    fillGrad.addColorStop(0, rgba(CRIMSON_RGB, 0.17));
    fillGrad.addColorStop(0.5, rgba(mixRgb(CRIMSON_RGB, CYAN_RGB, 0.5), 0.1));
    fillGrad.addColorStop(1, rgba(CYAN_RGB, 0.17));
    g.fillStyle = fillGrad;
    g.fill();
    g.restore();

    // Curve gradient: crimson at 32 Hz -> cyan at 16 kHz.
    const curveGrad = g.createLinearGradient(e.x0, 0, e.x1, 0);
    curveGrad.addColorStop(0, rgba(CRIMSON_RGB, 0.98));
    curveGrad.addColorStop(0.5, rgba(mixRgb(CRIMSON_HOT_RGB, CYAN_SOFT_RGB, 0.5), 0.98));
    curveGrad.addColorStop(1, rgba(CYAN_RGB, 0.98));

    g.save();
    g.globalCompositeOperation = 'lighter';
    g.lineJoin = 'round';
    g.lineCap = 'round';

    // Wide additive glow stroke.
    traceCurve();
    g.strokeStyle = curveGrad;
    g.lineWidth = 8;
    g.globalAlpha = 0.22;
    g.shadowColor = rgba(CYAN_RGB, 0.7);
    g.shadowBlur = 18;
    g.stroke();

    // Chromatic split: crimson shifted left, cyan shifted right (additive optics).
    g.shadowBlur = 0;
    g.lineWidth = 1.9;
    g.globalAlpha = 0.72;
    g.save();
    g.translate(-1.15, 0);
    g.strokeStyle = rgba(CRIMSON_RGB, 0.86);
    traceCurve();
    g.stroke();
    g.restore();
    g.save();
    g.translate(1.15, 0);
    g.strokeStyle = rgba(CYAN_RGB, 0.86);
    traceCurve();
    g.stroke();
    g.restore();

    // White-hot core.
    traceCurve();
    g.strokeStyle = 'rgba(255, 255, 255, 0.92)';
    g.lineWidth = 1.6;
    g.globalAlpha = 0.94;
    g.stroke();
    g.restore();

    // Band handles sit exactly on the curve at their center frequencies.
    for (let i = 0; i < EQ_BANDS_HZ.length; i += 1) {
      const bp = getBandPoint(i);
      const x = bp.x;
      const y = bp.y;
      const col = bandRgb(i);
      const selected = i === state.selectedBand || i === state.draggingBand;
      const hovered = i === state.hoverBand;
      const radius = selected ? 6.6 : 5.4;

      g.save();
      g.globalCompositeOperation = 'lighter';
      // Stem to 0 dB line.
      g.strokeStyle = rgba(col, selected ? 0.5 : 0.22);
      g.lineWidth = 1;
      g.setLineDash([2, 4]);
      strokeLine(g, x, zeroY, x, y);
      g.setLineDash([]);

      // Radial optical halo.
      const haloR = selected ? 17 : 12.5;
      const halo = g.createRadialGradient(x, y, 0, x, y, haloR);
      halo.addColorStop(0, rgba(col, selected ? 0.62 : 0.42));
      halo.addColorStop(0.45, rgba(col, selected ? 0.24 : 0.15));
      halo.addColorStop(1, rgba(col, 0));
      g.fillStyle = halo;
      g.beginPath();
      g.arc(x, y, haloR, 0, TAU);
      g.fill();

      if (selected) {
        g.strokeStyle = rgba(mixRgb(col, WHITE_RGB, 0.45), 0.95);
        g.lineWidth = 1.4;
        g.setLineDash([3, 4]);
        g.beginPath();
        g.arc(x, y, 11.5, 0, TAU);
        g.stroke();
        g.setLineDash([]);
      }
      g.restore();

      // Node body: obsidian disc + glowing ring + white core.
      g.save();
      g.shadowColor = rgba(col, 0.92);
      g.shadowBlur = selected ? 17 : 10;
      g.fillStyle = '#070810';
      g.beginPath();
      g.arc(x, y, radius, 0, TAU);
      g.fill();
      g.shadowBlur = 0;
      g.strokeStyle = rgba(mixRgb(col, WHITE_RGB, hovered || selected ? 0.5 : 0.16), 0.98);
      g.lineWidth = selected || hovered ? 2.3 : 2;
      g.beginPath();
      g.arc(x, y, radius, 0, TAU);
      g.stroke();
      g.fillStyle = rgba(mixRgb(col, WHITE_RGB, 0.8), 0.96);
      g.beginPath();
      g.arc(x, y, 2.1, 0, TAU);
      g.fill();
      g.restore();
    }

    // Bypassed state: dim the curve and show the flat response reference.
    if (bypassed) {
      g.save();
      g.fillStyle = 'rgba(5, 5, 10, 0.5)';
      g.fillRect(e.x0 + 1, e.y0 + 1, e.width - 2, e.height - 2);
      g.globalCompositeOperation = 'lighter';
      g.strokeStyle = rgba(CYAN_RGB, 0.88);
      g.lineWidth = 1.6;
      g.setLineDash([8, 6]);
      strokeLine(g, e.x0, zeroY, e.x1, zeroY);
      g.setLineDash([]);
      g.fillStyle = rgba(CYAN_SOFT_RGB, 0.95);
      g.font = font(700, 10);
      g.textAlign = 'right';
      g.textBaseline = 'top';
      g.fillText('EQ BYPASSED · FLAT RESPONSE', e.x1 - 8, e.y0 + 7);
      g.restore();
    }

    // Active band tooltip pill.
    const activeIdx = state.draggingBand >= 0 ? state.draggingBand : (state.hoverBand >= 0 ? state.hoverBand : -1);
    if (activeIdx >= 0) {
      const bp = getBandPoint(activeIdx);
      const col = bandRgb(activeIdx);
      const label = `${formatHz(bp.frequencyHz)}  ${formatSignedDb(bp.gainDb)}`;
      g.save();
      g.font = font(700, 10.5);
      let textW = label.length * 6.8;
      try {
        const measured = typeof g.measureText === 'function' ? g.measureText(label) : null;
        if (measured && Number.isFinite(measured.width) && measured.width > 0) textW = measured.width;
      } catch { /* fall back to estimated width */ }
      const boxW = textW + 18;
      const boxH = 22;
      const boxX = clamp(bp.x - boxW / 2, e.x0 + 4, e.x1 - boxW - 4);
      const boxY = bp.y < e.y0 + 42 ? bp.y + 16 : bp.y - boxH - 14;
      g.fillStyle = 'rgba(7, 8, 16, 0.92)';
      g.strokeStyle = rgba(mixRgb(col, WHITE_RGB, 0.25), 0.85);
      g.lineWidth = 1;
      roundedRectPath(g, boxX, boxY, boxW, boxH, 7);
      g.fill();
      g.stroke();
      g.fillStyle = 'rgba(248, 246, 251, 0.96)';
      g.textAlign = 'center';
      g.textBaseline = 'middle';
      g.fillText(label, boxX + boxW / 2, boxY + boxH / 2 + 0.5);
      g.restore();
    }
  }

  function renderFrame(timeSec, dtSec = 0) {
    if (destroyed || !ctx || !layout) return;
    if (!spectrumGainLin) invalidateSpectrumGains();

    const targets = computeTargets(timeSec);
    const dt = clamp(finite(dtSec, 0), 0, 0.1);
    const attack = 1 - Math.exp(-dt / 0.045);
    const release = 1 - Math.exp(-dt / 0.2);
    if (!smoothedReady || dt <= 0) {
      for (let i = 0; i < SPECTRUM_BANDS; i += 1) {
        smoothed[i] = targets[i];
        peaks[i] = targets[i];
      }
      smoothedReady = true;
    } else {
      for (let i = 0; i < SPECTRUM_BANDS; i += 1) {
        const current = smoothed[i];
        const target = targets[i];
        const k = target > current ? attack : release;
        smoothed[i] = current + (target - current) * k;
        const decayed = peaks[i] - dt * 0.42;
        peaks[i] = Math.max(target, decayed, smoothed[i]);
      }
    }

    const g = ctx;
    g.save();
    g.globalAlpha = 1;
    g.shadowBlur = 0;
    g.setLineDash?.([]);
    drawBackground(g);
    drawCaptions(g);
    drawSpectrum(g);
    drawFrequencyStrip(g);
    drawEqPanel(g);
    g.restore();
  }

  /* ── Sizing ──────────────────────────────────────────────────────────── */

  function resize() {
    if (destroyed) return false;
    let rect = null;
    try {
      rect = typeof canvas.getBoundingClientRect === 'function' ? canvas.getBoundingClientRect() : null;
    } catch { rect = null; }
    const fallbackW = finite(Number(opts.width), DEFAULT_CANVAS_WIDTH);
    const fallbackH = finite(Number(opts.height), DEFAULT_CANVAS_HEIGHT);
    const rectW = rect && Number.isFinite(rect.width) && rect.width > 0 ? rect.width : 0;
    const rectH = rect && Number.isFinite(rect.height) && rect.height > 0 ? rect.height : 0;
    const clientW = Number(canvas.clientWidth) > 0 ? Number(canvas.clientWidth) : 0;
    const clientH = Number(canvas.clientHeight) > 0 ? Number(canvas.clientHeight) : 0;
    const w = Math.max(260, Math.round(rectW || clientW || fallbackW));
    const h = Math.max(220, Math.round(rectH || clientH || fallbackH));
    const rawDpr = Number(opts.devicePixelRatio ?? win?.devicePixelRatio ?? globalThis.devicePixelRatio ?? 1);
    dpr = clamp(Number.isFinite(rawDpr) && rawDpr > 0 ? rawDpr : 1, 1, 2.5);
    const bw = Math.round(w * dpr);
    const bh = Math.round(h * dpr);
    const changed = w !== cssWidth || h !== cssHeight || canvas.width !== bw || canvas.height !== bh;
    cssWidth = w;
    cssHeight = h;
    if (canvas.width !== bw) canvas.width = bw;
    if (canvas.height !== bh) canvas.height = bh;
    layout = computeVisualizerLayout(w, h);
    if (ctx) {
      if (typeof ctx.setTransform === 'function') {
        try { ctx.setTransform(dpr, 0, 0, dpr, 0, 0); } catch { /* ignore */ }
      } else if (typeof ctx.scale === 'function') {
        try { ctx.scale(dpr, dpr); } catch { /* ignore */ }
      }
    }
    if (changed && booted && !running) renderFrame(state.time, 0);
    return changed;
  }

  /* ── Pointer mapping & band hit testing ──────────────────────────────── */

  function resolvePoint(event) {
    const l = ensureLayout(layout);
    let rect = null;
    try {
      rect = typeof canvas.getBoundingClientRect === 'function' ? canvas.getBoundingClientRect() : null;
    } catch { rect = null; }
    const left = rect && Number.isFinite(rect.left) ? rect.left : 0;
    const top = rect && Number.isFinite(rect.top) ? rect.top : 0;
    const rectW = rect && Number.isFinite(rect.width) && rect.width > 0 ? rect.width : cssWidth;
    const rectH = rect && Number.isFinite(rect.height) && rect.height > 0 ? rect.height : cssHeight;
    const clientX = Number.isFinite(Number(event?.clientX)) ? Number(event.clientX) : 0;
    const clientY = Number.isFinite(Number(event?.clientY)) ? Number(event.clientY) : 0;
    return {
      x: (clientX - left) * (cssWidth / rectW),
      y: (clientY - top) * (cssHeight / rectH),
      layout: l,
    };
  }

  function bandHitInfo(point) {
    const l = point.layout || ensureLayout(layout);
    let nearest = -1;
    let nearestDist = Infinity;
    let nearestX = -1;
    let nearestXDx = Infinity;
    for (let i = 0; i < EQ_BANDS_HZ.length; i += 1) {
      const bp = getBandPoint(i);
      const dx = Math.abs(point.x - bp.x);
      const dist = Math.hypot(point.x - bp.x, point.y - bp.y);
      if (dist < nearestDist) {
        nearestDist = dist;
        nearest = i;
      }
      if (dx < nearestXDx) {
        nearestXDx = dx;
        nearestX = i;
      }
    }
    const hitRadius = cssWidth < 480 ? 20 : 26;
    const nearNode = nearest >= 0 && nearestDist <= hitRadius;
    const inEq = point.x >= l.eq.x0 - 8
      && point.x <= l.eq.x1 + 8
      && point.y >= l.eq.y0 - 10
      && point.y <= l.eq.y1 + 10;
    return { nearNode, inEq, nodeIndex: nearest, fallbackIndex: nearestX };
  }

  function dragBandToY(index, y) {
    if (destroyed) return null;
    const l = ensureLayout(layout);
    const targetDb = yToDb(y, l);
    const leakGains = state.gains.slice();
    leakGains[index] = 0;
    const leakDb = evaluateEqCurveDb(leakGains, EQ_BANDS_HZ[index]);
    // Composite at the band center = centerFactor * bandGain + neighbourLeak.
    // Peaking bells have centerFactor 1; low/high shelves sit at half gain on
    // their corner frequency (matching ParametricEqEngine), so invert that.
    const shape = EQ_BAND_SHAPES[index] || 'peaking';
    const centerFactor = shape === 'low_shelf' || shape === 'high_shelf' ? 0.5 : 1;
    const paramTarget = Math.round(((targetDb - leakDb) / centerFactor) * 10) / 10;
    const clamped = clamp(paramTarget, EQ_DB_MIN, EQ_DB_MAX);
    const rounded = roundTo(clamped, 2);
    if (Math.abs(rounded - state.gains[index]) < 1e-9 && !state.bypass) return state.gains[index];
    const applied = commitGain(index, rounded, { pulse: 0.07 });
    announce(`${formatHz(EQ_BANDS_HZ[index])} ${formatSignedDb(bandCompositeDb(index))} · ${currentPresetLabel()}.`);
    return applied;
  }

  function onPointerDown(event) {
    if (destroyed) return;
    const button = Number.isFinite(Number(event?.button)) ? Number(event.button) : 0;
    if (button !== 0 && event?.pointerType !== 'touch') return;
    const point = resolvePoint(event);
    const hit = bandHitInfo(point);
    if (!hit.nearNode && !hit.inEq) return;
    const idx = hit.nearNode ? hit.nodeIndex : hit.fallbackIndex;
    if (idx < 0) return;
    event.preventDefault?.();
    try { canvas.focus?.(); } catch { /* ignore */ }
    state.selectedBand = idx;
    state.hoverBand = idx;
    state.draggingBand = idx;
    state.dragPointerId = event?.pointerId ?? 1;
    try { canvas.setPointerCapture?.(state.dragPointerId); } catch { /* ignore */ }
    if (canvas.style) canvas.style.cursor = 'grabbing';
    if (!hit.nearNode) {
      // Clicking the EQ plot away from a node snaps that band to the pointer.
      dragBandToY(idx, point.y);
    } else {
      syncUI();
      announce(`Band ${formatHz(EQ_BANDS_HZ[idx])} selected · ${formatSignedDb(bandCompositeDb(idx))} · ${currentPresetLabel()}.`);
      afterStateChange();
    }
  }

  function onPointerMove(event) {
    if (destroyed) return;
    const point = resolvePoint(event);
    if (state.draggingBand >= 0) {
      if (state.dragPointerId !== null && event?.pointerId !== undefined && event.pointerId !== state.dragPointerId) return;
      event.preventDefault?.();
      dragBandToY(state.draggingBand, point.y);
      return;
    }
    const hit = bandHitInfo(point);
    const nextHover = hit.nearNode ? hit.nodeIndex : -1;
    if (nextHover !== state.hoverBand) {
      state.hoverBand = nextHover;
      if (canvas.style) canvas.style.cursor = nextHover >= 0 ? 'grab' : (hit.inEq ? 'crosshair' : 'default');
      if (!running) renderFrame(state.time, 0);
    }
  }

  function endDrag(event) {
    if (destroyed) return;
    if (state.draggingBand < 0) return;
    if (event && event.pointerId !== undefined && state.dragPointerId !== null && event.pointerId !== state.dragPointerId) return;
    const idx = state.draggingBand;
    try { canvas.releasePointerCapture?.(state.dragPointerId); } catch { /* ignore */ }
    state.draggingBand = -1;
    state.dragPointerId = null;
    if (canvas.style) canvas.style.cursor = state.hoverBand >= 0 ? 'grab' : 'default';
    syncUI();
    announce(`${formatHz(EQ_BANDS_HZ[idx])} set to ${formatSignedDb(bandCompositeDb(idx))} · ${currentPresetLabel()}.`);
    afterStateChange();
  }

  function onDoubleClick(event) {
    if (destroyed) return;
    const point = resolvePoint(event);
    const hit = bandHitInfo(point);
    if (!hit.nearNode && !hit.inEq) return;
    const idx = hit.nearNode ? hit.nodeIndex : hit.fallbackIndex;
    if (idx < 0) return;
    event.preventDefault?.();
    resetBand(idx);
  }

  /* ── Keyboard interaction ────────────────────────────────────────────── */

  function cyclePreset(direction = 1) {
    const ids = BOSE_EQ_PRESET_IDS;
    const currentIdx = ids.indexOf(state.presetId);
    const base = currentIdx < 0 ? 0 : currentIdx;
    const nextIdx = ((base + (direction >= 0 ? 1 : -1)) % ids.length + ids.length) % ids.length;
    return setPreset(ids[nextIdx]);
  }

  function onKeyDown(event) {
    if (destroyed) return;
    const key = event?.key;
    if (typeof key !== 'string') return;
    const step = event.shiftKey ? 0.1 : 0.5;
    let handled = true;
    switch (key) {
      case 'ArrowLeft':
        selectBand(state.selectedBand - 1);
        break;
      case 'ArrowRight':
        selectBand(state.selectedBand + 1);
        break;
      case 'ArrowUp':
        nudgeBand(state.selectedBand, step);
        break;
      case 'ArrowDown':
        nudgeBand(state.selectedBand, -step);
        break;
      case 'PageUp':
        nudgeBand(state.selectedBand, 3);
        break;
      case 'PageDown':
        nudgeBand(state.selectedBand, -3);
        break;
      case 'Home':
      case '0':
      case 'Delete':
      case 'Backspace':
        resetBand(state.selectedBand);
        break;
      case 'b':
      case 'B':
        toggleBypass();
        break;
      case 'p':
      case 'P':
        cyclePreset(event.shiftKey ? -1 : 1);
        break;
      case 'Enter':
      case ' ':
        audition();
        break;
      default:
        handled = false;
        break;
    }
    if (handled) {
      event.preventDefault?.();
      event.stopPropagation?.();
    }
  }

  /* ── Transport / animation loop ──────────────────────────────────────── */

  function frameLoop(timestamp) {
    if (!running || destroyed) return;
    const ts = Number.isFinite(timestamp) ? timestamp : clockNow();
    const dt = lastFrameTs === null ? 0 : clamp((ts - lastFrameTs) / 1000, 0, 0.1);
    lastFrameTs = ts;
    state.time += dt;
    state.pulse *= Math.exp(-dt * 2.6);
    if (state.pulse < 0.004) state.pulse = 0;
    renderFrame(state.time, dt);
    if (running && !destroyed && raf) rafId = raf(frameLoop);
  }

  function start() {
    if (destroyed) return false;
    if (running) return true;
    if (!raf) return false;
    running = true;
    lastFrameTs = null;
    rafId = raf(frameLoop);
    syncUI();
    return true;
  }

  function stop() {
    const wasRunning = running;
    running = false;
    if (rafId !== null && caf) {
      try { caf(rafId); } catch { /* ignore host cancellation failures */ }
    }
    rafId = null;
    lastFrameTs = null;
    if (!destroyed) syncUI();
    return wasRunning;
  }

  function toggleTransport() {
    if (destroyed) return false;
    if (running) {
      stop();
      return false;
    }
    return start();
  }

  function step(dtMs = 16.6667) {
    if (destroyed) return state.time;
    const dt = clamp(finite(Number(dtMs), 16.6667), 0, 200) / 1000;
    state.time += dt;
    state.pulse *= Math.exp(-dt * 2.6);
    if (state.pulse < 0.004) state.pulse = 0;
    renderFrame(state.time, dt);
    return state.time;
  }

  function render(timeSec = state.time) {
    if (destroyed) return null;
    if (Number.isFinite(Number(timeSec))) state.time = Number(timeSec);
    renderFrame(state.time, 0);
    return state.time;
  }

  function destroy() {
    if (destroyed) return false;
    destroyed = true;
    stop();
    state.draggingBand = -1;
    state.hoverBand = -1;
    state.dragPointerId = null;
    for (const dispose of disposers.splice(0)) {
      try { dispose(); } catch { /* ignore */ }
    }
    try { resizeObserver?.disconnect?.(); } catch { /* ignore */ }
    resizeObserver = null;
    try {
      if (rootEl.parentNode && typeof rootEl.parentNode.removeChild === 'function') {
        rootEl.parentNode.removeChild(rootEl);
      }
    } catch { /* ignore */ }
    if (mountedInstances.get(containerEl) === controller) mountedInstances.delete(containerEl);
    return true;
  }

  /* ── Wire events ─────────────────────────────────────────────────────── */

  for (const [id, btn] of presetButtons) {
    listen(btn, 'click', () => {
      if (destroyed) return;
      setPreset(id);
    });
  }
  listen(transportBtn, 'click', () => {
    if (destroyed) return;
    toggleTransport();
    if (!running) announce('Animation paused.');
    else announce('Animation playing.');
  });
  listen(bypassBtn, 'click', () => {
    if (destroyed) return;
    toggleBypass();
  });
  listen(resetBtn, 'click', () => {
    if (destroyed) return;
    resetEq();
  });
  listen(auditionBtn, 'click', () => {
    if (destroyed) return;
    audition();
  });

  listen(canvas, 'pointerdown', onPointerDown);
  listen(canvas, 'pointermove', onPointerMove);
  listen(canvas, 'dblclick', onDoubleClick);
  listen(canvas, 'keydown', onKeyDown);
  listen(canvas, 'contextmenu', (event) => event?.preventDefault?.());

  const dragSurface = win && typeof win.addEventListener === 'function' && win !== canvas ? win : null;
  if (dragSurface) {
    listen(dragSurface, 'pointermove', onPointerMove);
    listen(dragSurface, 'pointerup', endDrag);
    listen(dragSurface, 'pointercancel', endDrag);
  } else {
    listen(canvas, 'pointerup', endDrag);
    listen(canvas, 'pointercancel', endDrag);
  }

  listen(win, 'resize', () => {
    if (destroyed) return;
    if (resize() && !running) renderFrame(state.time, 0);
  });
  listen(doc, 'visibilitychange', () => {
    if (destroyed) return;
    lastFrameTs = null;
  });

  const ResizeObserverCtor = opts.ResizeObserver
    || (typeof globalThis !== 'undefined' && typeof globalThis.ResizeObserver === 'function' ? globalThis.ResizeObserver : null);
  if (typeof ResizeObserverCtor === 'function') {
    try {
      resizeObserver = new ResizeObserverCtor(() => {
        if (destroyed) return;
        if (resize() && !running) renderFrame(state.time, 0);
      });
      resizeObserver.observe?.(containerEl);
    } catch {
      resizeObserver = null;
    }
  }

  /* ── Controller ──────────────────────────────────────────────────────── */

  const controller = {
    containerEl,
    rootEl,
    canvas,
    ctx,
    elements,

    get running() { return running; },
    get destroyed() { return destroyed; },
    get presetId() { return state.presetId; },
    get bypassed() { return state.bypass; },
    get gains() { return state.gains.slice(); },
    get canvasWidth() { return cssWidth; },
    get canvasHeight() { return cssHeight; },
    get devicePixelRatio() { return dpr; },

    getLayout() {
      return layout ? layout : ensureLayout(computeVisualizerLayout(cssWidth || DEFAULT_CANVAS_WIDTH, cssHeight || DEFAULT_CANVAS_HEIGHT));
    },

    getState() {
      return {
        presetId: state.presetId,
        presetLabel: currentPresetLabel(),
        gains: state.gains.slice(),
        bypass: state.bypass,
        selectedBand: state.selectedBand,
        hoverBand: state.hoverBand,
        draggingBand: state.draggingBand,
        running,
        destroyed,
        time: state.time,
        pulse: state.pulse,
        announcement: state.announcement,
        spatialPreset: spatialAudio && typeof spatialAudio.eqPreset === 'string' ? spatialAudio.eqPreset : null,
        bandsHz: EQ_BANDS_HZ.slice(),
      };
    },

    snapshot() {
      const sel = getBandPoint(state.selectedBand);
      let peakIndex = 0;
      let peakValue = -1;
      let sum = 0;
      for (let i = 0; i < SPECTRUM_BANDS; i += 1) {
        sum += smoothed[i];
        if (smoothed[i] > peakValue) {
          peakValue = smoothed[i];
          peakIndex = i;
        }
      }
      return {
        ...controller.getState(),
        selectedBandDb: sel.gainDb,
        selectedBandY: sel.y,
        spectrumPeakHz: SPECTRUM_FREQUENCIES_HZ[peakIndex],
        spectrumPeak: Math.max(0, peakValue),
        spectrumMean: smoothedReady ? sum / SPECTRUM_BANDS : 0,
        width: cssWidth,
        height: cssHeight,
      };
    },

    getGains() {
      return state.gains.slice();
    },

    getBandPoint,
    getBandPoints() {
      return EQ_BANDS_HZ.map((_, i) => getBandPoint(i));
    },

    setPreset,
    setGain,
    setGains,
    setBypass,
    toggleBypass,
    selectBand,
    nudgeBand,
    resetBand,
    resetEq,
    applyPresetToSpatialAudio(presetId = state.presetId) {
      if (typeof presetId !== 'string' || presetId.trim().toLowerCase() === CUSTOM_EQ_PRESET_ID) return false;
      const canonical = canonicalPresetId(presetId);
      if (!canonical) return false;
      return applyPresetToAudio(BOSE_EQ_PRESETS[canonical]);
    },
    audition,
    resize,
    render,
    step,
    start,
    stop,
    toggleTransport,
    destroy,

    /** @internal exposed for debugging/tests */
    _nodes: { rootEl, canvas, readoutEl, bandReadoutEl, liveEl, transportBtn, bypassBtn, resetBtn, auditionBtn },
  };

  mountedInstances.set(containerEl, controller);

  // Initial layout, cache, UI and first frame.
  invalidateSpectrumGains();
  resize();
  syncUI();
  renderFrame(state.time, 0);
  booted = true;
  announce(`${currentPresetLabel()} loaded · drag the EQ nodes or pick a Bose preset.`);
  if (driverAutoStart()) start();

  function driverAutoStart() {
    if (typeof opts.autoStart === 'boolean') return opts.autoStart;
    return !prefersReducedMotion();
  }

  return controller;
}

export default mountAudioVisualizer;
