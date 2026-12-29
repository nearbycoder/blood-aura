// Blood Aura — Interactive 5-Bay Modular Synth Lab for the Aura Synth world.
//
// Standalone, zero-dependency ES module for the Blood Aura GitHub Pages site.
// Pairs with the Blood 0.0.26 world `aura-synth.wasm` (site/xr/aura-synth.wasm):
// an obsidian-glass, five-bay modular rack (VCO, VCF, LFO, ADSR, REVERB) with
// twelve rotary knobs, glowing SVG catenary patch cables, a 16-bar harmonic
// oscilloscope ribbon, four synth patches (Obsidian Pad, Crimson Acid, Prism
// Arp, Ambient Drone), interactive frequency / cutoff / resonance / LFO-rate
// sliders and an optional Web Audio preview that is a safe no-op in headless
// hosts.
//
// No DOM access happens at import time, so the pure catalog/DSP/SVG helpers
// can be imported directly from Node tests and SSR.
//
// Pure helpers exported for Node tests:
//   SYNTH_MODULES, SYNTH_PATCH_PRESETS, SYNTH_CABLES, SYNTH_PARAM_SPECS,
//   normalizeWave, sampleOscillator, computeHarmonicSpectrum,
//   computeCatenaryPath, computeSynthCableLayout, harmonicBarColor,
//   resolveSynthPreset, resolveSynthParamSpec, normalizeSynthParams,
//   formatSynthParamValue, noteNameToFrequency, ensureModularSynthStyles.

/* ── Small numeric helpers ─────────────────────────────────────────────────── */

const TAU = Math.PI * 2;

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

const finiteNumber = (value, fallback = 0) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};

const roundTo = (value, places = 2) => {
  const factor = 10 ** places;
  const rounded = Math.round((value + Number.EPSILON) * factor) / factor;
  return rounded === 0 ? 0 : rounded;
};

const formatNumber = (value) => {
  const v = roundTo(finiteNumber(value, 0), 2);
  return String(v);
};

const toKebab = (value) => String(value || '').trim().toLowerCase().replace(/[\s_-]+/g, '_');

/* ── Identity / pairing with the Blood 0.0.26 world ───────────────────────── */

export const SYNTH_WORLD_ID = 'aura-synth';
export const SYNTH_WORLD_URL = './arcade.html?world=aura-synth';
export const SYNTH_WASM_URL = './xr/aura-synth.wasm';
export const SYNTH_ENGINE = Object.freeze({
  world: SYNTH_WORLD_ID,
  engine: 'Blood 0.0.26',
  wasm: SYNTH_WASM_URL,
  abi: 'bxr.abi v1',
  updateHz: 120,
  clockStepSec: 0.25,
});

export const SYNTH_STYLE_ID = 'modular-synth-lab-styles';
export const MODULAR_SYNTH_STYLE_ID = SYNTH_STYLE_ID;
export const SYNTH_SPECTRUM_BINS = 16;
export const SYNTH_SPECTRUM_MAX_BINS = 64;
export const SYNTH_WAVES = Object.freeze(['sine', 'saw', 'square', 'triangle', 'pulse']);

/* ── Module catalog (mirrors the five bays in synth.blood) ─────────────────── */

function moduleDef(def) {
  return Object.freeze({
    ...def,
    params: Object.freeze(def.params || []),
    knobs: Object.freeze(def.knobs || []),
    knobIndices: Object.freeze(def.knobIndices || []),
    jacks: Object.freeze(def.jacks || []),
  });
}

/**
 * Five rack bays. Colors match `bay_color()` in `xr-engine/synth/synth.blood`:
 * VCO crimson #ff2e58, VCF cyan #38bdf8, LFO gold #facc15, ADSR violet
 * #a855f7, REVERB emerald #14dc6b.
 */
export const SYNTH_MODULES = Object.freeze({
  VCO: moduleDef({
    id: 'VCO',
    name: 'VCO',
    label: 'Oscillator',
    role: 'Voltage Controlled Oscillator',
    blurb: 'Crimson saw / square source with tune, shape and glide.',
    color: '#ff2e58',
    glow: '#ff6b8b',
    bay: 0,
    params: ['frequency'],
    knobs: ['Tune', 'Shape', 'Glide'],
    knobIndices: [0, 1, 2],
    jacks: ['IN', 'OUT'],
  }),
  VCF: moduleDef({
    id: 'VCF',
    name: 'VCF',
    label: 'Filter',
    role: 'Voltage Controlled Filter',
    blurb: 'Resonant cyan low-pass ladder carving the harmonic ribbon.',
    color: '#38bdf8',
    glow: '#8bdcff',
    bay: 1,
    params: ['cutoff', 'resonance'],
    knobs: ['Cutoff', 'Resonance', 'Drive'],
    knobIndices: [3, 4, 5],
    jacks: ['IN', 'OUT'],
  }),
  LFO: moduleDef({
    id: 'LFO',
    name: 'LFO',
    label: 'Modulator',
    role: 'Low Frequency Oscillator',
    blurb: 'Gold modulation source sweeping tone and filter cutoff.',
    color: '#facc15',
    glow: '#fde68a',
    bay: 2,
    params: ['lfoRate'],
    knobs: ['Rate', 'Depth'],
    knobIndices: [6, 7],
    jacks: ['SYNC', 'OUT'],
  }),
  ADSR: moduleDef({
    id: 'ADSR',
    name: 'ADSR',
    label: 'Envelope',
    role: 'Attack · Decay · Sustain · Release',
    blurb: 'Violet amplitude envelope shaping every triggered note.',
    color: '#a855f7',
    glow: '#d8b4fe',
    bay: 3,
    params: ['attack', 'decay', 'sustain', 'release'],
    knobs: ['Attack', 'Release'],
    knobIndices: [8, 9],
    jacks: ['GATE', 'OUT'],
  }),
  REVERB: moduleDef({
    id: 'REVERB',
    name: 'REVERB',
    label: 'Space',
    role: 'Emerald Algorithmic Reverb',
    blurb: 'Emerald hall tail gluing the rack into a spatial room.',
    color: '#14dc6b',
    glow: '#6ee7b7',
    bay: 4,
    params: ['reverb'],
    knobs: ['Mix', 'Size'],
    knobIndices: [10, 11],
    jacks: ['IN', 'OUT'],
  }),
});

export const SYNTH_MODULE_IDS = Object.freeze(Object.keys(SYNTH_MODULES));
export const SYNTH_MODULE_LIST = Object.freeze(SYNTH_MODULE_IDS.map((id) => SYNTH_MODULES[id]));
const BAY_COLORS = Object.freeze(SYNTH_MODULE_LIST.map((mod) => mod.color));

/* ── Parameter catalog ─────────────────────────────────────────────────────── */

function paramDef(key, def) {
  return Object.freeze({
    key,
    ...def,
    aliases: Object.freeze(def.aliases || []),
    log: Boolean(def.log),
  });
}

/** Rack parameters driven by the four interactive sliders plus envelope extras. */
export const SYNTH_PARAM_SPECS = Object.freeze({
  frequency: paramDef('frequency', {
    label: 'Frequency',
    short: 'FREQ',
    unit: 'Hz',
    min: 20,
    max: 2000,
    step: 1,
    defaultValue: 110,
    log: true,
    aliases: ['freq', 'pitch', 'tune', 'vcoFrequency', 'oscFrequency'],
  }),
  cutoff: paramDef('cutoff', {
    label: 'Cutoff',
    short: 'CUTOFF',
    unit: 'Hz',
    min: 80,
    max: 12000,
    step: 1,
    defaultValue: 2400,
    log: true,
    aliases: ['filter', 'filterCutoff', 'vcfCutoff', 'cutoffHz'],
  }),
  resonance: paramDef('resonance', {
    label: 'Resonance',
    short: 'RES',
    unit: '%',
    min: 0,
    max: 1,
    step: 0.01,
    defaultValue: 0.28,
    aliases: ['res', 'q', 'filterResonance', 'vcfResonance'],
  }),
  lfoRate: paramDef('lfoRate', {
    label: 'LFO Rate',
    short: 'LFO',
    unit: 'Hz',
    min: 0.05,
    max: 12,
    step: 0.01,
    defaultValue: 1.2,
    log: true,
    aliases: ['lfo', 'lfoHz', 'rate', 'modRate', 'lfoFrequency'],
  }),
});

const EXTRA_PARAM_SPECS = Object.freeze({
  attack: paramDef('attack', { label: 'Attack', short: 'A', unit: 's', min: 0.001, max: 4, step: 0.005, defaultValue: 0.2, aliases: ['envAttack', 'a'] }),
  decay: paramDef('decay', { label: 'Decay', short: 'D', unit: 's', min: 0.005, max: 4, step: 0.005, defaultValue: 0.3, aliases: ['envDecay', 'd'] }),
  sustain: paramDef('sustain', { label: 'Sustain', short: 'S', unit: '%', min: 0, max: 1, step: 0.01, defaultValue: 0.6, aliases: ['envSustain', 's'] }),
  release: paramDef('release', { label: 'Release', short: 'R', unit: 's', min: 0.005, max: 6, step: 0.005, defaultValue: 0.6, aliases: ['envRelease', 'r'] }),
  reverb: paramDef('reverb', { label: 'Reverb Mix', short: 'MIX', unit: '%', min: 0, max: 1, step: 0.01, defaultValue: 0.4, aliases: ['wet', 'reverbMix', 'space'] }),
});

const ALL_PARAM_SPECS = Object.freeze({ ...SYNTH_PARAM_SPECS, ...EXTRA_PARAM_SPECS });

const PARAM_LOOKUP = (() => {
  const map = new Map();
  for (const spec of Object.values(ALL_PARAM_SPECS)) {
    map.set(spec.key.toLowerCase(), spec);
    for (const alias of spec.aliases) map.set(String(alias).toLowerCase(), spec);
  }
  return map;
})();

/** Resolve a parameter key or alias to its frozen spec, or null. */
export function resolveSynthParamSpec(key) {
  if (key === null || key === undefined) return null;
  const raw = String(key).trim();
  if (!raw) return null;
  return PARAM_LOOKUP.get(raw.toLowerCase()) || PARAM_LOOKUP.get(raw.toLowerCase().replace(/[\s_-]+/g, '')) || null;
}

/* ── Patch presets (four patches, 12 knob bases mirror synth.blood) ────────── */

function presetDef(def) {
  const params = {};
  for (const key of Object.keys(SYNTH_PARAM_SPECS)) {
    const spec = SYNTH_PARAM_SPECS[key];
    const fallback = def.params && def.params[key] !== undefined ? def.params[key] : spec.defaultValue;
    params[key] = roundTo(clamp(finiteNumber(fallback, spec.defaultValue), spec.min, spec.max), 4);
  }
  return Object.freeze({
    ...def,
    params: Object.freeze(params),
    envelope: Object.freeze({ ...def.envelope }),
    knobs: Object.freeze(def.knobs.map((v) => roundTo(clamp(finiteNumber(v, 0), 0, 1), 3))),
    aliases: Object.freeze(def.aliases || []),
  });
}

export const SYNTH_PATCH_PRESETS = Object.freeze({
  obsidian_pad: presetDef({
    id: 'obsidian_pad',
    name: 'Obsidian Pad',
    label: 'Obsidian Pad',
    short: 'OBSIDIAN',
    blurb: 'Wide obsidian saw pad — dark filter, long hall tail and slow drift.',
    color: '#a855f7',
    glow: '#d8b4fe',
    wave: 'saw',
    wasmPatch: 0,
    aliases: ['obsidian', 'pad', 'obsidian-pad'],
    params: { frequency: 110, cutoff: 1600, resonance: 0.26, lfoRate: 0.7 },
    envelope: { attack: 0.35, decay: 0.4, sustain: 0.72, release: 0.9 },
    reverb: 0.46,
    knobs: [0.35, 0.5, 0.25, 0.42, 0.6, 0.3, 0.2, 0.35, 0.15, 0.55, 0.45, 0.3],
  }),
  crimson_acid: presetDef({
    id: 'crimson_acid',
    name: 'Crimson Acid',
    label: 'Crimson Acid',
    short: 'ACID',
    blurb: 'Hot crimson monosynth acid — squelchy resonant sweep with a snappy envelope.',
    color: '#ff2e58',
    glow: '#ff6b8b',
    wave: 'saw',
    wasmPatch: 1,
    aliases: ['crimson', 'acid', 'crimson-acid', '303'],
    params: { frequency: 174.61, cutoff: 780, resonance: 0.82, lfoRate: 4.8 },
    envelope: { attack: 0.01, decay: 0.16, sustain: 0.32, release: 0.18 },
    reverb: 0.2,
    knobs: [0.7, 0.6, 0.55, 0.78, 0.35, 0.2, 0.55, 0.5, 0.05, 0.8, 0.7, 0.45],
  }),
  prism_arp: presetDef({
    id: 'prism_arp',
    name: 'Prism Arp',
    label: 'Prism Arp',
    short: 'PRISM',
    blurb: 'Bright cyan square-wave arp — crisp filter sparkle and fast glassy plucks.',
    color: '#38bdf8',
    glow: '#8bdcff',
    wave: 'square',
    wasmPatch: 2,
    aliases: ['prism', 'arp', 'prism-arp', 'arp-303'],
    params: { frequency: 440, cutoff: 3800, resonance: 0.46, lfoRate: 6.5 },
    envelope: { attack: 0.005, decay: 0.12, sustain: 0.25, release: 0.14 },
    reverb: 0.34,
    knobs: [0.2, 0.4, 0.1, 0.25, 0.75, 0.55, 0.12, 0.65, 0.6, 0.7, 0.55, 0.25],
  }),
  ambient_drone: presetDef({
    id: 'ambient_drone',
    name: 'Ambient Drone',
    label: 'Ambient Drone',
    short: 'DRONE',
    blurb: 'Deep emerald triangle drone — slow LFO tide, huge emerald reverb space.',
    color: '#14dc6b',
    glow: '#6ee7b7',
    wave: 'triangle',
    wasmPatch: 3,
    aliases: ['ambient', 'drone', 'ambient-drone'],
    params: { frequency: 65.41, cutoff: 1100, resonance: 0.18, lfoRate: 0.2 },
    envelope: { attack: 0.8, decay: 0.6, sustain: 0.86, release: 1.3 },
    reverb: 0.8,
    knobs: [0.85, 0.7, 0.78, 0.65, 0.5, 0.45, 0.82, 0.72, 0.03, 0.3, 0.4, 0.55],
  }),
});

export const SYNTH_PATCH_IDS = Object.freeze(Object.keys(SYNTH_PATCH_PRESETS));
export const SYNTH_PATCH_LIST = Object.freeze(SYNTH_PATCH_IDS.map((id) => SYNTH_PATCH_PRESETS[id]));
export const DEFAULT_SYNTH_PATCH_ID = 'obsidian_pad';

/** Resolve a preset from id, display name, alias, index, or object. */
export function resolveSynthPreset(input) {
  if (input === null || input === undefined) return null;
  if (typeof input === 'object') {
    if (input.id !== undefined) return resolveSynthPreset(input.id);
    if (input.name !== undefined) return resolveSynthPreset(input.name);
    return null;
  }
  if (typeof input === 'number' && Number.isFinite(input)) {
    const idx = Math.trunc(input);
    if (idx >= 0 && idx < SYNTH_PATCH_LIST.length) return SYNTH_PATCH_LIST[idx];
    return null;
  }
  const raw = String(input).trim();
  if (!raw) return null;
  if (SYNTH_PATCH_PRESETS[raw]) return SYNTH_PATCH_PRESETS[raw];
  const norm = toKebab(raw);
  if (SYNTH_PATCH_PRESETS[norm]) return SYNTH_PATCH_PRESETS[norm];
  const lower = raw.toLowerCase();
  for (const id of SYNTH_PATCH_IDS) {
    const preset = SYNTH_PATCH_PRESETS[id];
    if (preset.name.toLowerCase() === lower) return preset;
    if (preset.aliases.some((alias) => String(alias).toLowerCase() === lower || toKebab(alias) === norm)) return preset;
  }
  return null;
}

/* ── Patch cables (six catenary links, matching synth.blood) ───────────────── */

function cableDef(def) {
  return Object.freeze({ ...def });
}

export const SYNTH_CABLES = Object.freeze([
  cableDef({ id: 'vco-vcf', from: 'VCO', to: 'VCF', fromIndex: 0, toIndex: 1, anchorFrom: -0.045, anchorTo: 0.045, sag: 0.085, color: '#ff2e58', label: 'VCO → VCF' }),
  cableDef({ id: 'vcf-reverb', from: 'VCF', to: 'REVERB', fromIndex: 1, toIndex: 4, anchorFrom: -0.045, anchorTo: 0.045, sag: 0.155, color: '#38bdf8', label: 'VCF → REVERB' }),
  cableDef({ id: 'lfo-vcf', from: 'LFO', to: 'VCF', fromIndex: 2, toIndex: 1, anchorFrom: 0.045, anchorTo: -0.045, sag: 0.07, color: '#facc15', label: 'LFO → VCF' }),
  cableDef({ id: 'adsr-reverb', from: 'ADSR', to: 'REVERB', fromIndex: 3, toIndex: 4, anchorFrom: -0.045, anchorTo: 0.045, sag: 0.12, color: '#a855f7', label: 'ADSR → REVERB' }),
  cableDef({ id: 'lfo-reverb', from: 'LFO', to: 'REVERB', fromIndex: 2, toIndex: 4, anchorFrom: 0.045, anchorTo: -0.045, sag: 0.14, color: '#facc15', label: 'LFO → REVERB' }),
  cableDef({ id: 'adsr-vco', from: 'ADSR', to: 'VCO', fromIndex: 3, toIndex: 0, anchorFrom: 0.045, anchorTo: -0.045, sag: 0.13, color: '#a855f7', label: 'ADSR → VCO' }),
]);

export const SYNTH_CABLE_IDS = Object.freeze(SYNTH_CABLES.map((cable) => cable.id));

export const SYNTH_CABLE_VIEWBOX = Object.freeze({ width: 1000, height: 240 });
const CABLE_BAY_CENTERS = Object.freeze([100, 300, 500, 700, 900]);
const CABLE_JACK_Y = 172;
const CABLE_ANCHOR_SCALE = 900;
const CABLE_SAG_SCALE = 240;

/* ── Pure DSP: oscillator + harmonic spectrum ──────────────────────────────── */

/** Canonical waveform name from loose user input (defaults to 'sine'). */
export function normalizeWave(wave) {
  if (typeof wave !== 'string') return 'sine';
  const key = wave.trim().toLowerCase().replace(/[\s_-]+/g, '');
  if (key === 'sine' || key === 'sin' || key === 'sinusoid') return 'sine';
  if (key === 'saw' || key === 'sawtooth' || key === 'ramp' || key === 'sawup') return 'saw';
  if (key === 'square' || key === 'sq' || key === 'sqr') return 'square';
  if (key === 'triangle' || key === 'tri' || key === 'trisaw') return 'triangle';
  if (key === 'pulse' || key === 'pwm' || key === 'narrow') return 'pulse';
  return 'sine';
}

/**
 * Sample a naive oscillator at `phase` measured in cycles (0..1 wraps at 1).
 * Always returns a finite value clamped to [-1, 1]:
 *   sine     sin(2πp)
 *   saw      2p - 1 (rising ramp)
 *   square   +1 for p < 0.5, else -1
 *   triangle asin(sin(2πp)) * 2/π (peaks at p = 0.25, troughs at p = 0.75)
 *   pulse    25% duty +1, else -1
 */
export function sampleOscillator(wave, phase) {
  const canonical = normalizeWave(wave);
  let p = finiteNumber(phase, 0);
  p = ((p % 1) + 1) % 1;
  let value;
  switch (canonical) {
    case 'saw':
      value = 2 * p - 1;
      break;
    case 'square':
      value = p < 0.5 ? 1 : -1;
      break;
    case 'triangle':
      value = (2 / Math.PI) * Math.asin(Math.sin(TAU * p));
      break;
    case 'pulse':
      value = p < 0.25 ? 1 : -1;
      break;
    case 'sine':
    default:
      value = Math.sin(TAU * p);
      break;
  }
  if (!Number.isFinite(value)) return 0;
  return clamp(value, -1, 1);
}

function harmonicWeight(wave, harmonic, duty) {
  const n = Math.max(1, Math.trunc(harmonic));
  switch (wave) {
    case 'saw':
      return 1 / n;
    case 'square':
      return n % 2 === 1 ? 1 / n : 0;
    case 'triangle':
      return n % 2 === 1 ? 1 / (n * n) : 0;
    case 'pulse': {
      const d = clamp(finiteNumber(duty, 0.25), 0.05, 0.95);
      const fundamental = Math.sin(Math.PI * d);
      if (Math.abs(fundamental) < 1e-6) return 1 / n;
      return Math.abs(Math.sin(Math.PI * n * d)) / (n * fundamental);
    }
    case 'sine':
    default:
      return n === 1 ? 1 : 0;
  }
}

/**
 * Compute the 16-bar harmonic oscilloscope ribbon for a synth state.
 * Pure, deterministic and safe for arbitrary/missing inputs:
 *   - `bins` is truncated and clamped to [1, SYNTH_SPECTRUM_MAX_BINS]
 *     (invalid values fall back to 16).
 *   - Every returned bar is finite and clamped to [0, 1].
 * `state` accepts { wave, frequency, cutoff, resonance, lfoRate, lfoPhase,
 * time, envelope, drive, duty }. Resonance raises a bump around cutoff, the
 * LFO modulates the ribbon depth over `time`, and the waveform picks the
 * harmonic series.
 */
export function computeHarmonicSpectrum(state, bins = SYNTH_SPECTRUM_BINS) {
  const rawBins = finiteNumber(bins, SYNTH_SPECTRUM_BINS);
  const count = clamp(Math.trunc(rawBins), 1, SYNTH_SPECTRUM_MAX_BINS);
  const s = state && typeof state === 'object' ? state : {};
  const p = s.params && typeof s.params === 'object' ? s.params : {};
  const wave = normalizeWave(s.wave ?? s.waveform ?? s.oscillator ?? s.waveType ?? 'saw');
  const freq = clamp(finiteNumber(s.frequency ?? s.freq ?? s.freqHz ?? s.pitch ?? p.frequency ?? p.freq, 110), 20, 12000);
  const cutoff = clamp(finiteNumber(s.cutoff ?? s.cutoffHz ?? s.filterCutoff ?? s.filter ?? p.cutoff ?? p.filterCutoff, 2400), 40, 20000);
  const resonance = clamp(finiteNumber(s.resonance ?? s.res ?? s.q ?? p.resonance ?? p.q, 0.28), 0, 1);
  const lfoRate = clamp(finiteNumber(s.lfoRate ?? s.lfo ?? s.rate ?? p.lfoRate ?? p.lfo, 1.2), 0, 40);
  const lfoPhase = finiteNumber(s.lfoPhase, 0);
  const time = finiteNumber(s.time, 0);
  const lfoDepth = clamp(finiteNumber(s.lfoDepth, 0.22), 0, 1);
  const envelope = clamp(finiteNumber(s.envelope ?? s.amp ?? s.pulse ?? s.velocity, 1), 0, 1);
  const drive = clamp(finiteNumber(s.drive, 0), 0, 1);
  const duty = clamp(finiteNumber(s.duty, 0.25), 0.05, 0.95);

  const lfo = 1 - lfoDepth + lfoDepth * (0.5 + 0.5 * Math.sin(TAU * (lfoPhase + lfoRate * time)));
  const out = new Array(count);

  for (let i = 0; i < count; i += 1) {
    const harmonic = i + 1;
    const weight = harmonicWeight(wave, harmonic, duty);
    const ratio = (freq * harmonic) / cutoff;
    const lowpass = 1 / Math.sqrt(1 + ratio ** 4);
    let bump = 1;
    if (resonance > 0 && weight > 0) {
      const logRatio = Math.log2(Math.max(ratio, 1e-6));
      bump = 1 + resonance * 1.9 * Math.exp(-0.5 * (logRatio / 0.42) ** 2);
    }
    let amp = weight * lowpass * bump * lfo * envelope * (1 + drive * 0.35);
    if (!Number.isFinite(amp) || amp < 0) amp = 0;
    out[i] = clamp(roundTo(clamp(amp, 0, 1), 4), 0, 1);
  }

  return out;
}

/* ── Pure SVG catenary path + cable layout ─────────────────────────────────── */

/**
 * Build an SVG path `d` for a glowing patch cable between two jacks.
 * The curve is a quadratic Bézier standing in for a catenary: the control
 * point sits at the horizontal midpoint, `2 * sag` below the chord midpoint,
 * so the cable visibly hangs by exactly `sag` pixels at its centre. Sag is
 * clamped to >= 0; non-finite inputs degrade to 0 so the path always stays
 * finite.
 */
export function computeCatenaryPath(x1, y1, x2, y2, sag = 32) {
  const ax = roundTo(finiteNumber(x1, 0), 2);
  const ay = roundTo(finiteNumber(y1, 0), 2);
  const bx = roundTo(finiteNumber(x2, 0), 2);
  const by = roundTo(finiteNumber(y2, 0), 2);
  const sagPx = clamp(finiteNumber(sag, 0), 0, 4000);
  const cx = roundTo((ax + bx) / 2, 2);
  const cy = roundTo((ay + by) / 2 + sagPx * 2, 2);
  return `M ${formatNumber(ax)} ${formatNumber(ay)} Q ${formatNumber(cx)} ${formatNumber(cy)} ${formatNumber(bx)} ${formatNumber(by)}`;
}

/** Pure geometry for all six rack patch cables in the 1000×240 SVG viewBox. */
export function computeSynthCableLayout() {
  return Object.freeze(SYNTH_CABLES.map((cable, index) => {
    const fromCenter = CABLE_BAY_CENTERS[clamp(cable.fromIndex, 0, CABLE_BAY_CENTERS.length - 1)];
    const toCenter = CABLE_BAY_CENTERS[clamp(cable.toIndex, 0, CABLE_BAY_CENTERS.length - 1)];
    const x1 = roundTo(fromCenter + cable.anchorFrom * CABLE_ANCHOR_SCALE, 2);
    const x2 = roundTo(toCenter + cable.anchorTo * CABLE_ANCHOR_SCALE, 2);
    const y1 = CABLE_JACK_Y;
    const y2 = CABLE_JACK_Y;
    const sag = roundTo(cable.sag * CABLE_SAG_SCALE, 2);
    return Object.freeze({
      index,
      id: cable.id,
      from: cable.from,
      to: cable.to,
      color: cable.color,
      x1,
      y1,
      x2,
      y2,
      sag,
      path: computeCatenaryPath(x1, y1, x2, y2, sag),
    });
  }));
}

/* ── Color helpers for the harmonic ribbon ─────────────────────────────────── */

function hexToRgb(hex) {
  const raw = String(hex || '').trim().replace('#', '');
  const full = raw.length === 3 ? raw.split('').map((c) => c + c).join('') : raw;
  const n = Number.parseInt(full, 16);
  if (!Number.isFinite(n) || full.length !== 6) return { r: 255, g: 255, b: 255 };
  return { r: (n >> 16) & 255, g: (n >> 8) & 255, b: n & 255 };
}

function mixHex(a, b, t) {
  const ca = hexToRgb(a);
  const cb = hexToRgb(b);
  const k = clamp(finiteNumber(t, 0), 0, 1);
  const mix = (x, y) => Math.round(x + (y - x) * k);
  const toHex = (v) => clamp(v, 0, 255).toString(16).padStart(2, '0');
  return `#${toHex(mix(ca.r, cb.r))}${toHex(mix(ca.g, cb.g))}${toHex(mix(ca.b, cb.b))}`;
}

/** Sweep the five bay hues across the 16 oscilloscope bars (as in synth.blood). */
export function harmonicBarColor(index, bins = SYNTH_SPECTRUM_BINS) {
  const count = Math.max(1, Math.trunc(finiteNumber(bins, SYNTH_SPECTRUM_BINS)));
  const i = clamp(Math.trunc(finiteNumber(index, 0)), 0, count - 1);
  const pos = (i * BAY_COLORS.length) / count;
  const base = Math.floor(pos) % BAY_COLORS.length;
  const next = (base + 1) % BAY_COLORS.length;
  const t = pos - Math.floor(pos);
  return mixHex(BAY_COLORS[base], BAY_COLORS[next], t);
}

/* ── Note + formatting helpers ─────────────────────────────────────────────── */

const NOTE_SEMITONES = Object.freeze({
  c: 0, 'c#': 1, db: 1, d: 2, 'd#': 3, eb: 3, e: 4, f: 5, 'f#': 6, gb: 6,
  g: 7, 'g#': 8, ab: 8, a: 9, 'a#': 10, bb: 10, b: 11,
});

/** Convert scientific pitch notation (e.g. 'A4' → 440, 'C4' → 261.63) to Hz. */
export function noteNameToFrequency(name) {
  if (typeof name !== 'string') return null;
  const match = /^([a-gA-G])([#b]?)(-?\d+)$/.exec(name.trim());
  if (!match) return null;
  const key = `${match[1].toLowerCase()}${match[2].toLowerCase()}`;
  const semitone = NOTE_SEMITONES[key];
  if (semitone === undefined) return null;
  const octave = Number(match[3]);
  if (!Number.isFinite(octave)) return null;
  const midi = (octave + 1) * 12 + semitone;
  const freq = 440 * 2 ** ((midi - 69) / 12);
  if (!Number.isFinite(freq)) return null;
  return roundTo(clamp(freq, 20, 12000), 2);
}

/** Human-readable parameter value for readouts. */
export function formatSynthParamValue(key, value) {
  const spec = resolveSynthParamSpec(key);
  if (!spec) return '';
  const v = clamp(finiteNumber(value, spec.defaultValue), spec.min, spec.max);
  if (spec.key === 'frequency' || spec.key === 'cutoff') {
    if (v >= 1000) return `${roundTo(v / 1000, 2)} kHz`;
    return `${Math.round(v)} Hz`;
  }
  if (spec.key === 'resonance' || spec.key === 'reverb' || spec.key === 'sustain') {
    return `${Math.round(v * 100)}%`;
  }
  if (spec.key === 'lfoRate') return `${roundTo(v, 2)} Hz`;
  if (spec.key === 'attack' || spec.key === 'decay' || spec.key === 'release') {
    return v < 1 ? `${Math.round(v * 1000)} ms` : `${roundTo(v, 2)} s`;
  }
  return `${roundTo(v, 3)} ${spec.unit}`.trim();
}

/** Clamp/normalize a params object (accepts aliases), keeping fallbacks. */
export function normalizeSynthParams(input, fallback = {}) {
  const src = input && typeof input === 'object' ? input : {};
  const base = fallback && typeof fallback === 'object' ? fallback : {};
  const out = {};
  for (const key of Object.keys(SYNTH_PARAM_SPECS)) {
    const spec = SYNTH_PARAM_SPECS[key];
    let value = base[key] !== undefined ? base[key] : spec.defaultValue;
    if (src[key] !== undefined) value = src[key];
    else {
      for (const alias of spec.aliases) {
        if (src[alias] !== undefined) { value = src[alias]; break; }
      }
    }
    out[key] = roundTo(clamp(finiteNumber(value, spec.defaultValue), spec.min, spec.max), 4);
  }
  return out;
}

/* ── Styles ────────────────────────────────────────────────────────────────── */

const CSS_TEXT = `
.msl {
  --msl-void: #000000;
  --msl-panel: #080812;
  --msl-panel-2: #0d0d1b;
  --msl-glass: rgba(15, 15, 30, 0.78);
  --msl-line: rgba(255, 255, 255, 0.09);
  --msl-ink: #f8f6fb;
  --msl-muted: #a7a3b8;
  --msl-dim: #706c82;
  --msl-accent: #ff2e58;
  --msl-accent-2: #38bdf8;
  --msl-radius: 18px;
  position: relative;
  display: block;
  box-sizing: border-box;
  width: 100%;
  max-width: 1180px;
  margin: 0 auto;
  padding: 20px;
  border-radius: var(--msl-radius);
  border: 1px solid rgba(255, 255, 255, 0.1);
  background:
    radial-gradient(120% 90% at 12% -10%, rgba(255, 46, 88, 0.14), transparent 55%),
    radial-gradient(110% 90% at 90% 0%, rgba(56, 189, 248, 0.12), transparent 55%),
    radial-gradient(100% 100% at 50% 110%, rgba(20, 220, 107, 0.1), transparent 60%),
    linear-gradient(160deg, #0a0a15 0%, #05050b 48%, #030308 100%);
  color: var(--msl-ink);
  font-family: "Inter", "Segoe UI", system-ui, -apple-system, sans-serif;
  font-size: 14px;
  line-height: 1.45;
  box-shadow:
    0 24px 70px rgba(0, 0, 0, 0.72),
    inset 0 1px 0 rgba(255, 255, 255, 0.08),
    inset 0 0 60px rgba(120, 90, 255, 0.05);
  isolation: isolate;
  overflow: hidden;
}
.msl *,
.msl *::before,
.msl *::after { box-sizing: border-box; }
.msl::before {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.025) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.025) 1px, transparent 1px);
  background-size: 44px 44px;
  mask-image: linear-gradient(to bottom, rgba(0, 0, 0, 0.7), transparent 70%);
  z-index: 0;
}
.msl > * { position: relative; z-index: 1; }

/* ── Header ─────────────────────────────────────────────────────────────── */
.msl-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  margin-bottom: 16px;
}
.msl-titles { min-width: 240px; flex: 1 1 320px; }
.msl-eyebrow {
  display: inline-block;
  font-size: 10px;
  font-weight: 800;
  letter-spacing: 0.2em;
  text-transform: uppercase;
  color: #ff6b8b;
  margin-bottom: 6px;
}
.msl-title {
  margin: 0 0 6px;
  font-size: clamp(21px, 2.6vw, 30px);
  line-height: 1.1;
  letter-spacing: -0.02em;
  font-weight: 800;
  color: #ffffff;
}
.msl-title em {
  font-style: normal;
  background: linear-gradient(90deg, #ff2e58, #facc15 38%, #38bdf8 68%, #14dc6b);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}
.msl-subtitle {
  margin: 0;
  color: var(--msl-muted);
  font-size: 12.5px;
  max-width: 62ch;
}
.msl-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.msl-btn,
.msl-arcade-link {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 34px;
  padding: 7px 12px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.16);
  background: rgba(255, 255, 255, 0.04);
  color: var(--msl-ink);
  font: inherit;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.02em;
  text-decoration: none;
  cursor: pointer;
  transition: border-color 160ms ease, background 160ms ease, transform 160ms ease, box-shadow 160ms ease;
}
.msl-btn:hover,
.msl-arcade-link:hover {
  border-color: rgba(255, 255, 255, 0.34);
  background: rgba(255, 255, 255, 0.08);
  transform: translateY(-1px);
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.45);
}
.msl-btn:focus-visible,
.msl-arcade-link:focus-visible,
.msl-preset-pill:focus-visible,
.msl-slider:focus-visible,
.msl-bay:focus-visible {
  outline: 2px solid #38bdf8;
  outline-offset: 2px;
}
.msl-btn[aria-pressed="true"] {
  border-color: rgba(20, 220, 107, 0.7);
  background: rgba(20, 220, 107, 0.16);
  color: #9ff5c4;
  box-shadow: 0 0 18px rgba(20, 220, 107, 0.25);
}
.msl-arcade-link {
  border-color: rgba(255, 46, 88, 0.5);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.2), rgba(56, 189, 248, 0.16));
  color: #ffffff;
}
.msl-audio-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #5d5a70;
  box-shadow: 0 0 0 rgba(20, 220, 107, 0);
  transition: background 160ms ease, box-shadow 160ms ease;
}
.msl-btn[aria-pressed="true"] .msl-audio-dot {
  background: #14dc6b;
  box-shadow: 0 0 10px #14dc6b;
}

/* ── Preset pills ────────────────────────────────────────────────────────── */
.msl-presets {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 14px;
}
.msl-presets-label {
  font-size: 10px;
  font-weight: 800;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--msl-dim);
  margin-right: 2px;
}
.msl-preset-pill {
  --preset-color: #ff2e58;
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  min-height: 32px;
  padding: 6px 13px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.14);
  background: rgba(255, 255, 255, 0.035);
  color: var(--msl-muted);
  font: inherit;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
  transition: color 160ms ease, border-color 160ms ease, background 160ms ease, box-shadow 160ms ease, transform 160ms ease;
}
.msl-preset-pill::before {
  content: "";
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--preset-color);
  box-shadow: 0 0 10px var(--preset-color);
}
.msl-preset-pill:hover {
  color: #ffffff;
  border-color: rgba(255, 255, 255, 0.3);
  transform: translateY(-1px);
}
.msl-preset-pill.is-active,
.msl-preset-pill[aria-pressed="true"] {
  color: #ffffff;
  border-color: var(--preset-color);
  background: rgba(255, 255, 255, 0.08);
  box-shadow: 0 0 0 1px var(--preset-color) inset, 0 0 22px -4px var(--preset-color);
}

/* ── Rack ────────────────────────────────────────────────────────────────── */
.msl-rack {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-bottom: 14px;
}
.msl-scope-wrap {
  position: relative;
  border-radius: 14px;
  border: 1px solid rgba(255, 255, 255, 0.09);
  background:
    radial-gradient(80% 120% at 50% 0%, rgba(56, 189, 248, 0.1), transparent 60%),
    linear-gradient(180deg, rgba(10, 10, 22, 0.92), rgba(2, 2, 6, 0.96));
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.06), 0 12px 32px rgba(0, 0, 0, 0.5);
  overflow: hidden;
}
.msl-scope-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 9px 13px 0;
  font-size: 9.5px;
  font-weight: 800;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--msl-dim);
  pointer-events: none;
}
.msl-scope-meta { color: #8bdcff; letter-spacing: 0.1em; }
.msl-scope {
  display: block;
  width: 100%;
  height: 170px;
}
.msl-bays {
  position: relative;
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px;
  padding-bottom: 18px;
}
.msl-bay {
  --module-color: #ff2e58;
  --module-glow: #ff6b8b;
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-height: 178px;
  padding: 12px 10px 14px;
  border-radius: 14px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-top: 2px solid var(--module-color);
  background:
    radial-gradient(120% 70% at 50% -10%, var(--module-color), transparent 58%),
    linear-gradient(180deg, rgba(22, 22, 40, 0.88), rgba(6, 6, 14, 0.96));
  box-shadow:
    inset 0 1px 0 rgba(255, 255, 255, 0.08),
    0 10px 26px rgba(0, 0, 0, 0.45);
  cursor: pointer;
  overflow: hidden;
  transition: transform 160ms ease, border-color 160ms ease, box-shadow 200ms ease;
}
.msl-bay::after {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  background: radial-gradient(80% 50% at 50% 0%, var(--module-glow), transparent 70%);
  opacity: 0.12;
  transition: opacity 200ms ease;
}
.msl-bay:hover {
  transform: translateY(-2px);
  border-color: var(--module-color);
  box-shadow:
    inset 0 1px 0 rgba(255, 255, 255, 0.1),
    0 12px 30px rgba(0, 0, 0, 0.55),
    0 0 22px -6px var(--module-color);
}
.msl-bay:hover::after,
.msl-bay.is-active::after { opacity: 0.26; }
.msl-bay.is-active {
  border-color: var(--module-color);
  box-shadow:
    inset 0 0 0 1px var(--module-color),
    0 0 26px -4px var(--module-color);
  animation: msl-bay-pulse 1.4s ease-in-out infinite;
}
@keyframes msl-bay-pulse {
  0%, 100% { box-shadow: inset 0 0 0 1px var(--module-color), 0 0 18px -8px var(--module-color); }
  50% { box-shadow: inset 0 0 0 1px var(--module-color), 0 0 30px -2px var(--module-color); }
}
.msl-bay-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 6px;
}
.msl-bay-name {
  font-size: 15px;
  font-weight: 900;
  letter-spacing: 0.08em;
  color: #ffffff;
  text-shadow: 0 0 16px var(--module-color);
}
.msl-bay-label {
  font-size: 9px;
  font-weight: 800;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--module-glow);
  opacity: 0.85;
}
.msl-bay-role {
  margin: 0;
  font-size: 9.5px;
  line-height: 1.3;
  color: var(--msl-dim);
  min-height: 24px;
}
.msl-knobs {
  display: flex;
  align-items: flex-start;
  justify-content: space-around;
  gap: 4px;
  padding: 4px 0 2px;
}
.msl-knob {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  flex: 1 1 0;
  min-width: 0;
}
.msl-knob-dial {
  position: relative;
  width: 26px;
  height: 26px;
  border-radius: 50%;
  border: 1px solid rgba(255, 255, 255, 0.22);
  background:
    radial-gradient(circle at 34% 28%, rgba(255, 255, 255, 0.3), transparent 45%),
    radial-gradient(circle at 50% 50%, #1b1b30, #07070f 74%);
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.6), 0 0 12px -4px var(--module-color);
  transform: rotate(0deg);
  transition: transform 90ms linear;
}
.msl-knob-dial::before {
  content: "";
  position: absolute;
  left: 50%;
  top: 3px;
  width: 2px;
  height: 8px;
  margin-left: -1px;
  border-radius: 2px;
  background: var(--module-glow);
  box-shadow: 0 0 6px var(--module-color);
}
.msl-knob-label {
  font-size: 8px;
  font-weight: 700;
  letter-spacing: 0.06em;
  text-transform: uppercase;
  color: var(--msl-dim);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 100%;
}
.msl-jacks {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  margin-top: auto;
  padding-top: 2px;
}
.msl-jack {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 8px;
  font-weight: 800;
  letter-spacing: 0.08em;
  color: var(--msl-dim);
}
.msl-jack::before {
  content: "";
  width: 8px;
  height: 8px;
  border-radius: 50%;
  border: 1px solid var(--module-color);
  background: radial-gradient(circle at 50% 50%, var(--module-glow), #05050a 70%);
  box-shadow: 0 0 7px var(--module-color);
}
.msl-cables {
  position: absolute;
  inset: 0 0 18px 0;
  width: 100%;
  height: calc(100% - 18px);
  pointer-events: none;
  overflow: visible;
}
.msl-cable { transition: opacity 220ms ease; }
.msl-cable.is-off { opacity: 0.12; }
.msl-cable-halo {
  fill: none;
  stroke-width: 7;
  stroke-linecap: round;
  opacity: 0.35;
  filter: blur(3px);
}
.msl-cable-core {
  fill: none;
  stroke-width: 2.2;
  stroke-linecap: round;
  stroke-dasharray: 10 4;
  animation: msl-cable-flow 1.6s linear infinite;
}
.msl-cable.is-off .msl-cable-core { animation: none; stroke-dasharray: 3 6; }
.msl-cable-plug {
  stroke: rgba(255, 255, 255, 0.55);
  stroke-width: 1;
}
@keyframes msl-cable-flow {
  to { stroke-dashoffset: -28; }
}

/* ── Controls ────────────────────────────────────────────────────────────── */
.msl-controls {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  padding: 12px;
  border-radius: 14px;
  border: 1px solid rgba(255, 255, 255, 0.09);
  background: linear-gradient(180deg, rgba(16, 16, 32, 0.8), rgba(6, 6, 14, 0.9));
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.05);
}
.msl-control {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
}
.msl-control-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 6px;
}
.msl-control-label {
  font-size: 9.5px;
  font-weight: 800;
  letter-spacing: 0.12em;
  text-transform: uppercase;
  color: var(--msl-muted);
}
.msl-control-value {
  font-family: "JetBrains Mono", "SFMono-Regular", ui-monospace, monospace;
  font-size: 11px;
  font-weight: 700;
  color: #8bdcff;
  font-variant-numeric: tabular-nums;
}
.msl-slider {
  --fill: 50%;
  -webkit-appearance: none;
  appearance: none;
  width: 100%;
  height: 20px;
  margin: 0;
  background: transparent;
  cursor: pointer;
}
.msl-slider::-webkit-slider-runnable-track {
  height: 5px;
  border-radius: 999px;
  background: linear-gradient(90deg, var(--slider-color, #ff2e58) 0%, var(--slider-color, #ff2e58) var(--fill), rgba(255, 255, 255, 0.12) var(--fill));
}
.msl-slider::-moz-range-track {
  height: 5px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.12);
}
.msl-slider::-moz-range-progress {
  height: 5px;
  border-radius: 999px;
  background: var(--slider-color, #ff2e58);
}
.msl-slider::-webkit-slider-thumb {
  -webkit-appearance: none;
  appearance: none;
  width: 14px;
  height: 14px;
  margin-top: -4.5px;
  border-radius: 50%;
  border: 2px solid #ffffff;
  background: var(--slider-color, #ff2e58);
  box-shadow: 0 0 12px var(--slider-color, #ff2e58);
}
.msl-slider::-moz-range-thumb {
  width: 12px;
  height: 12px;
  border-radius: 50%;
  border: 2px solid #ffffff;
  background: var(--slider-color, #ff2e58);
  box-shadow: 0 0 12px var(--slider-color, #ff2e58);
}
.msl-slider[data-msl-param="frequency"] { --slider-color: #ff2e58; }
.msl-slider[data-msl-param="cutoff"] { --slider-color: #38bdf8; }
.msl-slider[data-msl-param="resonance"] { --slider-color: #facc15; }
.msl-slider[data-msl-param="lfoRate"] { --slider-color: #a855f7; }

.msl-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 12px;
}
.msl-status {
  margin: 0;
  flex: 1 1 260px;
  font-size: 11.5px;
  color: var(--msl-muted);
  min-height: 17px;
}
.msl-hint {
  font-size: 10px;
  letter-spacing: 0.04em;
  color: var(--msl-dim);
}
.msl-sr {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

/* ── Responsive ──────────────────────────────────────────────────────────── */
@media (max-width: 900px) {
  .msl { padding: 14px; }
  .msl-bays { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .msl-bay { min-height: 164px; }
  .msl-cables { display: none; }
  .msl-controls { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 560px) {
  .msl-bays { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .msl-controls { grid-template-columns: 1fr; }
  .msl-scope { height: 140px; }
}

@media (prefers-reduced-motion: reduce) {
  .msl-btn,
  .msl-arcade-link,
  .msl-preset-pill,
  .msl-bay,
  .msl-knob-dial,
  .msl-cable { transition: none; }
  .msl-btn:hover,
  .msl-arcade-link:hover,
  .msl-preset-pill:hover,
  .msl-bay:hover { transform: none; }
  .msl-bay.is-active { animation: none; }
  .msl-cable-core { animation: none; }
}
`;

export const SYNTH_CSS = CSS_TEXT;
export const MODULAR_SYNTH_CSS = CSS_TEXT;

/** Inject the scoped stylesheet once per document. */
export function ensureModularSynthStyles(doc, fallbackParent) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(SYNTH_STYLE_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = SYNTH_STYLE_ID;
    if (typeof style.setAttribute === 'function') style.setAttribute('data-msl-styles', '');
    style.textContent = CSS_TEXT;
    const target = doc.head || doc.documentElement || fallbackParent || doc.body;
    if (target && typeof target.appendChild === 'function') target.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

/* ── Mount ─────────────────────────────────────────────────────────────────── */

const mountedById = new Map();

/**
 * Mount the interactive 5-bay modular synth lab into `containerEl`.
 * Returns `{ selectPreset, setParam, toggleCable, triggerNote, getState,
 * destroy }` or null when the host cannot provide a DOM container.
 */
export function mountModularSynthLab(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    target = document.querySelector(containerEl);
  }
  if (!target || typeof target !== 'object' || typeof target.appendChild !== 'function') return null;

  const opts = options && typeof options === 'object' ? options : {};
  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const previous = mountedById.get(target);
  if (previous && typeof previous.destroy === 'function') {
    try { previous.destroy(); } catch { /* ignore stale instance teardown */ }
  }

  const win = opts.window || doc.defaultView || (typeof window !== 'undefined' ? window : null);

  ensureModularSynthStyles(doc, target);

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

  function prefersReducedMotion() {
    if (typeof opts.reducedMotion === 'boolean') return opts.reducedMotion;
    try {
      const mq = win && typeof win.matchMedia === 'function'
        ? win.matchMedia('(prefers-reduced-motion: reduce)')
        : null;
      return Boolean(mq && mq.matches);
    } catch {
      return false;
    }
  }

  /* ── Initial state ─────────────────────────────────────────────────────── */

  const initialPreset = resolveSynthPreset(opts.presetId ?? opts.preset) || SYNTH_PATCH_PRESETS[DEFAULT_SYNTH_PATCH_ID];
  const initialParams = normalizeSynthParams(opts.params, initialPreset.params);

  const state = {
    presetId: initialPreset.id,
    wave: initialPreset.wave,
    params: { ...initialParams },
    envelope: { ...initialPreset.envelope },
    reverb: initialPreset.reverb,
    knobs: [...initialPreset.knobs],
    cables: Object.fromEntries(SYNTH_CABLES.map((cable) => [cable.id, true])),
    activeBay: 0,
    step: 0,
    pulses: 0,
    audioEnabled: false,
    time: finiteNumber(opts.time, 0),
    lfoPhase: 0,
    pulseEnv: 0,
    lastFrequency: initialParams.frequency,
    spectrum: new Array(SYNTH_SPECTRUM_BINS).fill(0),
  };
  if (opts.cables && typeof opts.cables === 'object') {
    for (const cable of SYNTH_CABLES) {
      if (typeof opts.cables[cable.id] === 'boolean') state.cables[cable.id] = opts.cables[cable.id];
    }
  }
  if (typeof opts.audio === 'boolean') state.audioEnabled = opts.audio;

  let destroyed = false;
  let running = false;
  let rafId = null;
  let lastTs = null;
  let audioCtx = null;
  let audioMaster = null;
  const disposers = [];

  const AudioCtor = opts.AudioContext
    || (win && (win.AudioContext || win.webkitAudioContext))
    || (typeof globalThis !== 'undefined' && (globalThis.AudioContext || globalThis.webkitAudioContext))
    || null;

  /* ── DOM construction (no innerHTML; works with minimal shims) ─────────── */

  const makeEl = (tag, className, attrs) => {
    const el = doc.createElement(tag);
    if (className) el.className = className;
    if (attrs) {
      for (const [key, value] of Object.entries(attrs)) {
        if (value === undefined || value === null || value === false) continue;
        if (typeof el.setAttribute === 'function') el.setAttribute(key, value === true ? '' : String(value));
      }
    }
    return el;
  };

  const makeSvgEl = (tag, attrs) => {
    let el = null;
    if (typeof doc.createElementNS === 'function') {
      try { el = doc.createElementNS('http://www.w3.org/2000/svg', tag); } catch { el = null; }
    }
    if (!el) el = doc.createElement(tag);
    if (attrs) {
      for (const [key, value] of Object.entries(attrs)) {
        if (value === undefined || value === null || value === false) continue;
        if (typeof el.setAttribute === 'function') el.setAttribute(key, value === true ? '' : String(value));
      }
    }
    return el;
  };

  const setStyleVar = (el, name, value) => {
    if (!el || !el.style) return;
    if (typeof el.style.setProperty === 'function') el.style.setProperty(name, String(value));
    else el.style[name] = String(value);
  };

  const toggleClass = (el, name, force) => {
    if (!el || !el.classList) return;
    if (typeof el.classList.toggle === 'function') {
      el.classList.toggle(name, Boolean(force));
    } else if (force) el.classList.add(name);
    else el.classList.remove(name);
  };

  function listen(el, type, handler, listenerOpts) {
    if (!el || typeof el.addEventListener !== 'function') return;
    try {
      el.addEventListener(type, handler, listenerOpts);
      disposers.push(() => {
        try { el.removeEventListener?.(type, handler, listenerOpts); } catch { /* ignore */ }
      });
    } catch { /* ignore */ }
  }

  const rootEl = makeEl('section', 'msl', {
    'data-msl-root': '',
    'data-preset': state.presetId,
    'data-audio': 'off',
    'aria-label': 'Blood Aura modular synth lab — five-bay rack for the Aura Synth world',
  });

  /* Header */
  const headEl = makeEl('header', 'msl-head');
  const titlesEl = makeEl('div', 'msl-titles');
  const eyebrowEl = makeEl('span', 'msl-eyebrow');
  eyebrowEl.textContent = 'BLOOD 0.0.26 · AURA-SYNTH.WASM · 5-BAY RACK';
  const titleEl = makeEl('h3', 'msl-title');
  const titleText = makeEl('span');
  titleText.textContent = 'Modular Synth ';
  titleEl.appendChild(titleText);
  const titleEm = makeEl('em');
  titleEm.textContent = 'Lab';
  titleEl.appendChild(titleEm);
  const subtitleEl = makeEl('p', 'msl-subtitle');
  subtitleEl.textContent = 'Patch the obsidian rack, drop glowing catenary cables between VCO / VCF / LFO / ADSR / REVERB, and watch the 16-bar harmonic ribbon respond live.';
  titlesEl.appendChild(eyebrowEl);
  titlesEl.appendChild(titleEl);
  titlesEl.appendChild(subtitleEl);

  const actionsEl = makeEl('div', 'msl-actions');
  const audioToggle = makeEl('button', 'msl-btn msl-audio-toggle', {
    type: 'button',
    'data-msl-action': 'audio',
    'aria-pressed': 'false',
    title: 'Toggle optional Web Audio preview (safe no-op in headless hosts)',
  });
  const audioDot = makeEl('span', 'msl-audio-dot', { 'aria-hidden': 'true' });
  const audioLabel = makeEl('span', 'msl-audio-label');
  audioLabel.textContent = 'Audio: Off';
  audioToggle.appendChild(audioDot);
  audioToggle.appendChild(audioLabel);
  const arcadeLink = makeEl('a', 'msl-arcade-link', {
    href: SYNTH_WORLD_URL,
    'data-msl-link': 'arcade',
    title: 'Open the Aura Synth 3D world in the Spatial Arcade',
  });
  arcadeLink.textContent = 'Open Aura Synth World ↗';
  actionsEl.appendChild(audioToggle);
  actionsEl.appendChild(arcadeLink);
  headEl.appendChild(titlesEl);
  headEl.appendChild(actionsEl);

  /* Preset pills */
  const presetsEl = makeEl('div', 'msl-presets', { role: 'group', 'aria-label': 'Synth patches' });
  const presetsLabel = makeEl('span', 'msl-presets-label');
  presetsLabel.textContent = 'PATCHES';
  presetsEl.appendChild(presetsLabel);
  const presetButtons = new Map();
  for (const preset of SYNTH_PATCH_LIST) {
    const pill = makeEl('button', 'msl-preset-pill', {
      type: 'button',
      'data-msl-preset': preset.id,
      'aria-pressed': 'false',
      title: preset.blurb,
    });
    setStyleVar(pill, '--preset-color', preset.color);
    pill.textContent = preset.name;
    presetButtons.set(preset.id, pill);
    presetsEl.appendChild(pill);
  }

  /* Rack: oscilloscope + bays + cable overlay */
  const rackEl = makeEl('div', 'msl-rack', { 'data-msl-rack': '' });
  const scopeWrap = makeEl('div', 'msl-scope-wrap');
  const scopeHead = makeEl('div', 'msl-scope-head');
  const scopeTitle = makeEl('span');
  scopeTitle.textContent = '16-BAR HARMONIC OSCILLOSCOPE';
  const scopeMeta = makeEl('span', 'msl-scope-meta', { 'data-msl-scope-meta': '' });
  scopeMeta.textContent = 'STEP 00/16 · 0 PULSES';
  scopeHead.appendChild(scopeTitle);
  scopeHead.appendChild(scopeMeta);
  const scopeCanvas = makeEl('canvas', 'msl-scope', {
    'data-msl-scope': '',
    role: 'img',
    'aria-label': 'Animated 16-bar harmonic oscilloscope ribbon',
  });
  scopeCanvas.width = Math.max(160, Math.round(finiteNumber(opts.scopeWidth, 640)));
  scopeCanvas.height = Math.max(80, Math.round(finiteNumber(opts.scopeHeight, 170)));
  const scopeCtx = typeof scopeCanvas.getContext === 'function' ? scopeCanvas.getContext('2d') : null;
  scopeWrap.appendChild(scopeHead);
  scopeWrap.appendChild(scopeCanvas);

  const baysEl = makeEl('div', 'msl-bays', { 'data-msl-bays': '' });
  const bayEls = [];
  const bayRefs = [];
  const knobRefs = [];

  SYNTH_MODULE_LIST.forEach((mod, bayIndex) => {
    const bayEl = makeEl('div', 'msl-bay', {
      'data-msl-module': mod.id,
      'data-msl-bay': String(bayIndex),
      role: 'button',
      tabindex: '0',
      'aria-label': `${mod.id} ${mod.label} bay — click to trigger a note`,
      title: `${mod.role} — click to trigger a note`,
    });
    setStyleVar(bayEl, '--module-color', mod.color);
    setStyleVar(bayEl, '--module-glow', mod.glow);

    const bayHead = makeEl('div', 'msl-bay-head');
    const bayName = makeEl('span', 'msl-bay-name');
    bayName.textContent = mod.name;
    const bayLabel = makeEl('span', 'msl-bay-label');
    bayLabel.textContent = mod.label;
    bayHead.appendChild(bayName);
    bayHead.appendChild(bayLabel);
    bayEl.appendChild(bayHead);

    const bayRole = makeEl('p', 'msl-bay-role');
    bayRole.textContent = mod.role;
    bayEl.appendChild(bayRole);

    const knobsEl = makeEl('div', 'msl-knobs');
    mod.knobs.forEach((knobName, localIdx) => {
      const globalIdx = mod.knobIndices[localIdx] ?? 0;
      const knobEl = makeEl('div', 'msl-knob');
      const dialEl = makeEl('span', 'msl-knob-dial', { 'aria-hidden': 'true' });
      const labelEl = makeEl('span', 'msl-knob-label');
      labelEl.textContent = knobName;
      knobEl.appendChild(dialEl);
      knobEl.appendChild(labelEl);
      knobsEl.appendChild(knobEl);
      knobRefs.push({ dialEl, index: globalIdx });
    });
    bayEl.appendChild(knobsEl);

    const jacksEl = makeEl('div', 'msl-jacks');
    for (const jackName of mod.jacks) {
      const jackEl = makeEl('span', 'msl-jack');
      jackEl.textContent = jackName;
      jacksEl.appendChild(jackEl);
    }
    bayEl.appendChild(jacksEl);

    baysEl.appendChild(bayEl);
    bayEls.push(bayEl);
    bayRefs.push({ bayEl, mod });
  });

  const cablesSvg = makeSvgEl('svg', {
    class: 'msl-cables',
    'data-msl-cables': '',
    viewBox: `0 0 ${SYNTH_CABLE_VIEWBOX.width} ${SYNTH_CABLE_VIEWBOX.height}`,
    preserveAspectRatio: 'none',
    'aria-hidden': 'true',
    focusable: 'false',
  });
  const cableLayout = computeSynthCableLayout();
  const cableGroups = new Map();
  cableLayout.forEach((geo, index) => {
    const cable = SYNTH_CABLES[index];
    const group = makeSvgEl('g', {
      class: 'msl-cable',
      'data-msl-cable': cable.id,
      'data-msl-active': 'true',
    });
    const halo = makeSvgEl('path', {
      class: 'msl-cable-halo',
      d: geo.path,
      stroke: cable.color,
    });
    const core = makeSvgEl('path', {
      class: 'msl-cable-core',
      d: geo.path,
      stroke: cable.color,
    });
    const plugA = makeSvgEl('circle', {
      class: 'msl-cable-plug',
      cx: formatNumber(geo.x1),
      cy: formatNumber(geo.y1),
      r: '4',
      fill: cable.color,
    });
    const plugB = makeSvgEl('circle', {
      class: 'msl-cable-plug',
      cx: formatNumber(geo.x2),
      cy: formatNumber(geo.y2),
      r: '4',
      fill: cable.color,
    });
    group.appendChild(halo);
    group.appendChild(core);
    group.appendChild(plugA);
    group.appendChild(plugB);
    cablesSvg.appendChild(group);
    cableGroups.set(cable.id, group);
  });

  baysEl.appendChild(cablesSvg);
  rackEl.appendChild(scopeWrap);
  rackEl.appendChild(baysEl);

  /* Sliders */
  const controlsEl = makeEl('div', 'msl-controls', { 'data-msl-controls': '' });
  const SLIDER_KEYS = ['frequency', 'cutoff', 'resonance', 'lfoRate'];
  const paramInputs = new Map();
  const paramValues = new Map();
  for (const key of SLIDER_KEYS) {
    const spec = SYNTH_PARAM_SPECS[key];
    const controlEl = makeEl('div', 'msl-control', { 'data-msl-control': key });
    const controlHead = makeEl('div', 'msl-control-head');
    const labelEl = makeEl('label', 'msl-control-label', { for: `msl-${key}-input` });
    labelEl.textContent = spec.label;
    const valueEl = makeEl('span', 'msl-control-value', { 'data-msl-value': key, 'aria-live': 'off' });
    controlHead.appendChild(labelEl);
    controlHead.appendChild(valueEl);

    const input = makeEl('input', 'msl-slider', {
      id: `msl-${key}-input`,
      type: 'range',
      'data-msl-param': key,
      min: String(spec.min),
      max: String(spec.max),
      step: String(spec.step),
      value: String(state.params[key]),
      'aria-label': `${spec.label} (${spec.unit})`,
    });
    input.value = String(state.params[key]);
    controlEl.appendChild(controlHead);
    controlEl.appendChild(input);
    controlsEl.appendChild(controlEl);
    paramInputs.set(key, input);
    paramValues.set(key, valueEl);
  }

  /* Footer */
  const footEl = makeEl('div', 'msl-foot');
  const statusEl = makeEl('p', 'msl-status', { 'data-msl-status': '', role: 'status', 'aria-live': 'polite' });
  statusEl.textContent = `${initialPreset.name} patch loaded — 6 cables patched across 5 bays.`;
  const hintEl = makeEl('span', 'msl-hint');
  hintEl.textContent = 'Click a bay or trigger a note · toggle cables · sliders shape the harmonic ribbon';
  footEl.appendChild(statusEl);
  footEl.appendChild(hintEl);
  const liveEl = makeEl('div', 'msl-sr', { 'data-msl-live': '', 'aria-live': 'polite', 'aria-atomic': 'true' });

  rootEl.appendChild(headEl);
  rootEl.appendChild(presetsEl);
  rootEl.appendChild(rackEl);
  rootEl.appendChild(controlsEl);
  rootEl.appendChild(footEl);
  rootEl.appendChild(liveEl);
  target.appendChild(rootEl);

  /* ── Audio (optional; safe no-op when Web Audio is absent) ─────────────── */

  function announce(message) {
    const text = String(message || '');
    statusEl.textContent = text;
    liveEl.textContent = text;
  }

  function ensureAudioContext() {
    if (audioCtx) return audioCtx;
    if (typeof AudioCtor !== 'function') return null;
    try {
      audioCtx = new AudioCtor();
      if (audioCtx && typeof audioCtx.createGain === 'function') {
        audioMaster = audioCtx.createGain();
        if (audioMaster.gain) {
          if (typeof audioMaster.gain.setValueAtTime === 'function') audioMaster.gain.setValueAtTime(0.18, 0);
          else audioMaster.gain.value = 0.18;
        }
        if (typeof audioMaster.connect === 'function' && audioCtx.destination) audioMaster.connect(audioCtx.destination);
      }
      return audioCtx;
    } catch {
      audioCtx = null;
      audioMaster = null;
      return null;
    }
  }

  function toggleAudio(force) {
    const next = typeof force === 'boolean' ? force : !state.audioEnabled;
    if (next) {
      const ctx = ensureAudioContext();
      if (!ctx) {
        state.audioEnabled = false;
        announce('Web Audio preview is unavailable in this host — visuals stay interactive.');
        syncUI();
        return false;
      }
      state.audioEnabled = true;
      if (typeof ctx.resume === 'function') {
        try {
          const resume = ctx.resume();
          if (resume && typeof resume.catch === 'function') resume.catch(() => {});
        } catch { /* ignore */ }
      }
      announce('Web Audio preview on — trigger a note or click a bay.');
    } else {
      state.audioEnabled = false;
      announce('Web Audio preview off.');
    }
    syncUI();
    return state.audioEnabled;
  }

  function playAudioNote(frequency, wave, duration = 0.34, velocity = 1) {
    if (!state.audioEnabled) return false;
    const ctx = ensureAudioContext();
    if (!ctx || typeof ctx.createOscillator !== 'function') return false;
    try {
      if (typeof ctx.resume === 'function' && ctx.state === 'suspended') {
        const resume = ctx.resume();
        if (resume && typeof resume.catch === 'function') resume.catch(() => {});
      }
      const osc = ctx.createOscillator();
      const gain = typeof ctx.createGain === 'function' ? ctx.createGain() : null;
      const oscWave = wave === 'saw' ? 'sawtooth' : wave === 'pulse' ? 'square' : wave;
      if ('type' in osc || osc.type === undefined) osc.type = oscWave;
      const now = finiteNumber(ctx.currentTime, 0);
      const hz = clamp(frequency, 20, 12000);
      if (osc.frequency) {
        if (typeof osc.frequency.setValueAtTime === 'function') osc.frequency.setValueAtTime(hz, now);
        else osc.frequency.value = hz;
      }
      const peak = clamp(0.13 * velocity, 0.001, 0.3);
      if (gain && gain.gain) {
        if (typeof gain.gain.setValueAtTime === 'function') {
          gain.gain.setValueAtTime(0.0001, now);
          if (typeof gain.gain.exponentialRampToValueAtTime === 'function') {
            gain.gain.exponentialRampToValueAtTime(peak, now + 0.02);
            gain.gain.exponentialRampToValueAtTime(0.0001, now + duration + 0.08);
          }
        } else {
          gain.gain.value = peak;
        }
      }
      if (typeof osc.connect === 'function') osc.connect(gain || (audioMaster || ctx.destination));
      if (gain && typeof gain.connect === 'function') gain.connect(audioMaster || ctx.destination);
      if (typeof osc.start === 'function') osc.start(now);
      if (typeof osc.stop === 'function') osc.stop(now + duration + 0.12);
      return true;
    } catch {
      return false;
    }
  }

  /* ── Oscilloscope drawing ──────────────────────────────────────────────── */

  function currentSpectrum() {
    const envelope = clamp(0.52 + 0.48 * state.pulseEnv + 0.1 * (1 - state.envelope.sustain), 0, 1);
    return computeHarmonicSpectrum({
      ...state.params,
      wave: state.wave,
      time: state.time,
      lfoPhase: state.lfoPhase,
      envelope,
      drive: state.envelope.sustain > 0.75 ? 0.25 : 0.1,
    }, SYNTH_SPECTRUM_BINS);
  }

  function drawScope(spectrum) {
    if (!scopeCtx) return;
    try {
      const w = Number(scopeCanvas.width) || 640;
      const h = Number(scopeCanvas.height) || 170;
      if (typeof scopeCtx.clearRect === 'function') scopeCtx.clearRect(0, 0, w, h);
      const padX = 18;
      const padTop = 14;
      const padBottom = 18;
      const baseY = h - padBottom;
      const innerH = Math.max(8, baseY - padTop);
      const count = spectrum.length;
      const slot = (w - padX * 2) / count;

      if (typeof scopeCtx.save === 'function') scopeCtx.save();
      if (typeof scopeCtx.fillRect === 'function') {
        // Subtle frame grid
        scopeCtx.globalAlpha = 0.14;
        scopeCtx.fillStyle = '#6b6880';
        for (let g = 1; g <= 3; g += 1) {
          scopeCtx.fillRect(padX, baseY - (innerH * g) / 3, w - padX * 2, 1);
        }
        // Baseline rail
        scopeCtx.globalAlpha = 0.9;
        scopeCtx.fillStyle = '#ff2e58';
        scopeCtx.fillRect(padX, baseY, w - padX * 2, 1.5);

        for (let i = 0; i < count; i += 1) {
          const v = clamp(spectrum[i], 0, 1);
          const barW = Math.max(3, slot * 0.58);
          const x = padX + i * slot + (slot - barW) / 2;
          const barH = Math.max(3, v * innerH);
          const y = baseY - barH;
          const color = harmonicBarColor(i, count);

          // Additive bloom under the bar
          scopeCtx.globalAlpha = 0.2;
          scopeCtx.fillStyle = color;
          scopeCtx.shadowBlur = 0;
          scopeCtx.fillRect(x - 1, y - 3, barW + 2, barH + 6);

          // Core luminous bar
          scopeCtx.globalAlpha = 0.96;
          scopeCtx.fillStyle = color;
          scopeCtx.shadowColor = color;
          scopeCtx.shadowBlur = 14;
          scopeCtx.fillRect(x, y, barW, barH);
          scopeCtx.shadowBlur = 0;

          // Hot tip
          scopeCtx.globalAlpha = 0.85;
          scopeCtx.fillStyle = '#ffffff';
          scopeCtx.fillRect(x, y, barW, Math.min(2, barH));
        }
        scopeCtx.globalAlpha = 1;
      }
      if (typeof scopeCtx.restore === 'function') scopeCtx.restore();
    } catch { /* ignore canvas shim failures */ }
  }

  function renderScope() {
    const spectrum = currentSpectrum();
    state.spectrum = spectrum;
    drawScope(spectrum);
    try {
      if (typeof rootEl.setAttribute === 'function') {
        rootEl.setAttribute('data-msl-spectrum', spectrum.map((v) => Math.round(v * 100)).join(','));
      }
    } catch { /* ignore */ }
    scopeMeta.textContent = `STEP ${String(state.step + 1).padStart(2, '0')}/16 · ${state.pulses} ${state.pulses === 1 ? 'PULSE' : 'PULSES'} · ${Math.round(state.params.frequency)} Hz`;
  }

  /* ── UI sync ───────────────────────────────────────────────────────────── */

  function updateKnobs() {
    if (knobRefs.length === 0) return;
    for (const knob of knobRefs) {
      const base = state.knobs[knob.index] ?? 0.5;
      const rate = 0.65 + 0.27 * (knob.index % 5) + 0.09 * (SYNTH_PATCH_PRESETS[state.presetId]?.wasmPatch ?? 0);
      const lfo = Math.sin(state.time * rate + knob.index * 1.279 + state.activeBay * 0.63);
      const target = clamp(base + 0.2 * lfo * (0.55 + 0.45 * state.pulseEnv), 0, 1);
      const angle = roundTo(-140 + target * 280, 1);
      if (knob.dialEl && knob.dialEl.style) knob.dialEl.style.transform = `rotate(${angle}deg)`;
    }
  }

  function syncParamUI(key) {
    const spec = ALL_PARAM_SPECS[key];
    if (!spec) return;
    const value = key in state.params
      ? state.params[key]
      : key in state.envelope
        ? state.envelope[key]
        : key === 'reverb' ? state.reverb : spec.defaultValue;
    const input = paramInputs.get(key);
    if (input) {
      input.value = String(value);
      const pct = ((clamp(value, spec.min, spec.max) - spec.min) / (spec.max - spec.min)) * 100;
      setStyleVar(input, '--fill', `${roundTo(pct, 1)}%`);
      if (typeof input.setAttribute === 'function') input.setAttribute('aria-valuetext', formatSynthParamValue(key, value));
    }
    const valueEl = paramValues.get(key);
    if (valueEl) valueEl.textContent = formatSynthParamValue(key, value);
  }

  function syncCables() {
    for (const cable of SYNTH_CABLES) {
      const active = Boolean(state.cables[cable.id]);
      const group = cableGroups.get(cable.id);
      if (!group) continue;
      toggleClass(group, 'is-off', !active);
      if (typeof group.setAttribute === 'function') {
        group.setAttribute('data-msl-active', active ? 'true' : 'false');
      }
    }
  }

  function syncUI() {
    const preset = SYNTH_PATCH_PRESETS[state.presetId] || initialPreset;
    try {
      if (typeof rootEl.setAttribute === 'function') {
        rootEl.setAttribute('data-preset', state.presetId);
        rootEl.setAttribute('data-audio', state.audioEnabled ? 'on' : 'off');
        rootEl.setAttribute('data-active-bay', SYNTH_MODULE_IDS[state.activeBay] || 'VCO');
      }
    } catch { /* ignore */ }

    for (const [id, pill] of presetButtons) {
      const active = id === state.presetId;
      toggleClass(pill, 'is-active', active);
      if (typeof pill.setAttribute === 'function') pill.setAttribute('aria-pressed', active ? 'true' : 'false');
    }

    bayRefs.forEach((ref, idx) => {
      const active = idx === state.activeBay;
      toggleClass(ref.bayEl, 'is-active', active);
      if (typeof ref.bayEl.setAttribute === 'function') {
        ref.bayEl.setAttribute('aria-pressed', active ? 'true' : 'false');
      }
    });

    for (const key of SLIDER_KEYS) syncParamUI(key);

    if (typeof audioToggle.setAttribute === 'function') {
      audioToggle.setAttribute('aria-pressed', state.audioEnabled ? 'true' : 'false');
    }
    audioLabel.textContent = state.audioEnabled ? 'Audio: On' : 'Audio: Off';

    if (typeof arcadeLink.setAttribute === 'function') {
      arcadeLink.setAttribute('title', `Open ${preset.name} in the Aura Synth 3D world (${SYNTH_WASM_URL})`);
    }
    syncCables();
    updateKnobs();
  }

  /* ── Public controller actions ─────────────────────────────────────────── */

  function selectPreset(input) {
    if (destroyed) return null;
    const preset = resolveSynthPreset(input);
    if (!preset) return null;
    state.presetId = preset.id;
    state.wave = preset.wave;
    state.params = { ...preset.params };
    state.envelope = { ...preset.envelope };
    state.reverb = preset.reverb;
    state.knobs = [...preset.knobs];
    state.lastFrequency = preset.params.frequency;
    state.pulseEnv = Math.max(state.pulseEnv, 0.65);
    syncUI();
    renderScope();
    announce(`${preset.name} patch loaded — ${preset.blurb}`);
    return preset;
  }

  function setParam(key, value) {
    if (destroyed) return null;
    if (key && typeof key === 'object') {
      const applied = {};
      for (const [k, v] of Object.entries(key)) {
        const res = setParam(k, v);
        if (res !== null) applied[k] = res;
      }
      return applied;
    }
    const spec = resolveSynthParamSpec(key);
    if (!spec) return null;
    const current = spec.key in state.params
      ? state.params[spec.key]
      : spec.key in state.envelope
        ? state.envelope[spec.key]
        : spec.key === 'reverb' ? state.reverb : spec.defaultValue;
    const next = clamp(roundTo(clamp(finiteNumber(value, current), spec.min, spec.max), 4), spec.min, spec.max);
    if (spec.key in state.params) state.params[spec.key] = next;
    else if (spec.key in state.envelope) state.envelope[spec.key] = next;
    else if (spec.key === 'reverb') state.reverb = next;
    if (spec.key === 'frequency') state.lastFrequency = next;
    syncParamUI(spec.key);
    if (spec.key in state.params) renderScope();
    return next;
  }

  function findCable(input) {
    if (input === null || input === undefined) return null;
    if (typeof input === 'number' && Number.isFinite(input)) {
      const idx = Math.trunc(input);
      return idx >= 0 && idx < SYNTH_CABLES.length ? SYNTH_CABLES[idx] : null;
    }
    if (typeof input === 'object') {
      if (input.id !== undefined) return findCable(input.id);
      if (input.from !== undefined && input.to !== undefined) {
        const key = `${String(input.from).toUpperCase()}-${String(input.to).toUpperCase()}`;
        return SYNTH_CABLES.find((cable) => `${cable.from}-${cable.to}` === key) || null;
      }
      return null;
    }
    const raw = String(input).trim().toLowerCase().replace(/[\s_→>]+/g, '-').replace(/-+/g, '-');
    return SYNTH_CABLES.find((cable) => cable.id === raw) || null;
  }

  function toggleCable(input, force) {
    if (destroyed) return null;
    const cable = findCable(input);
    if (!cable) return null;
    const next = typeof force === 'boolean' ? force : !state.cables[cable.id];
    state.cables[cable.id] = next;
    syncCables();
    announce(`${cable.label} cable ${next ? 'patched' : 'unpatched'}.`);
    return next;
  }

  function parseNoteInput(input) {
    let bay = state.activeBay;
    let frequency = state.params.frequency;
    let velocity = 1;
    if (typeof input === 'number' && Number.isFinite(input)) {
      if (Number.isInteger(input) && input >= 0 && input < SYNTH_MODULE_LIST.length) {
        bay = input;
      } else {
        frequency = clamp(input, 20, 12000);
      }
    } else if (typeof input === 'string') {
      const named = noteNameToFrequency(input);
      if (named !== null) {
        frequency = named;
      } else {
        const bayIdx = SYNTH_MODULE_IDS.indexOf(input.trim().toUpperCase());
        if (bayIdx >= 0) bay = bayIdx;
      }
    } else if (input && typeof input === 'object') {
      const bayRaw = input.bay ?? input.module;
      if (bayRaw !== undefined) {
        if (typeof bayRaw === 'string') {
          const idx = SYNTH_MODULE_IDS.indexOf(bayRaw.trim().toUpperCase());
          if (idx >= 0) bay = idx;
        } else if (Number.isFinite(Number(bayRaw))) {
          bay = clamp(Math.trunc(Number(bayRaw)), 0, SYNTH_MODULE_LIST.length - 1);
        }
      }
      const freqRaw = input.frequency ?? input.freq ?? input.hz;
      if (freqRaw !== undefined && Number.isFinite(Number(freqRaw))) frequency = clamp(Number(freqRaw), 20, 12000);
      const velRaw = input.velocity ?? input.vel;
      if (velRaw !== undefined && Number.isFinite(Number(velRaw))) velocity = clamp(Number(velRaw), 0, 1);
    }
    return { bay, frequency, velocity };
  }

  function triggerNote(input) {
    if (destroyed) return null;
    const { bay, frequency, velocity } = parseNoteInput(input);
    state.activeBay = bay;
    state.pulses += 1;
    state.step = (state.step + 1) % SYNTH_SPECTRUM_BINS;
    state.pulseEnv = 1;
    state.lastFrequency = frequency;
    const note = {
      bay,
      moduleId: SYNTH_MODULE_IDS[bay],
      frequency: roundTo(frequency, 2),
      velocity,
      step: state.step,
      pulses: state.pulses,
      time: roundTo(state.time, 3),
    };
    playAudioNote(frequency, state.wave, 0.34, velocity > 0 ? velocity : 1);
    syncUI();
    renderScope();
    announce(`Triggered ${note.moduleId} · ${Math.round(frequency)} Hz · pulse ${state.pulses}.`);
    return note;
  }

  function getState() {
    const params = { ...state.params };
    const cables = { ...state.cables };
    return {
      presetId: state.presetId,
      preset: state.presetId,
      presetName: (SYNTH_PATCH_PRESETS[state.presetId] || initialPreset).name,
      wave: state.wave,
      params,
      frequency: params.frequency,
      cutoff: params.cutoff,
      resonance: params.resonance,
      lfoRate: params.lfoRate,
      envelope: { ...state.envelope },
      reverb: state.reverb,
      knobs: [...state.knobs],
      cables,
      activeCables: SYNTH_CABLES.filter((cable) => cables[cable.id]).map((cable) => cable.id),
      audioEnabled: state.audioEnabled,
      audioAvailable: typeof AudioCtor === 'function',
      pulses: state.pulses,
      step: state.step,
      activeBay: state.activeBay,
      activeModule: SYNTH_MODULE_IDS[state.activeBay] || 'VCO',
      lastFrequency: state.lastFrequency,
      time: roundTo(state.time, 4),
      spectrum: [...state.spectrum],
      destroyed,
    };
  }

  /* ── Animation loop ────────────────────────────────────────────────────── */

  function stepSimulation(dt) {
    state.time += dt;
    state.pulseEnv = Math.max(0, state.pulseEnv - dt * 2.6);
  }

  function tick(timestamp) {
    if (destroyed) return;
    const now = typeof timestamp === 'number' && Number.isFinite(timestamp)
      ? timestamp
      : (typeof performance !== 'undefined' && typeof performance.now === 'function' ? performance.now() : Date.now());
    if (lastTs === null) lastTs = now;
    const dt = clamp((now - lastTs) / 1000, 0, 0.1);
    lastTs = now;
    stepSimulation(dt);
    updateKnobs();
    renderScope();
    if (running && raf) {
      try { rafId = raf(tick); } catch { running = false; rafId = null; }
    }
  }

  function start() {
    if (destroyed || running || !raf) return false;
    running = true;
    lastTs = null;
    try {
      rafId = raf(tick);
    } catch {
      running = false;
      rafId = null;
      return false;
    }
    return true;
  }

  function stop() {
    running = false;
    if (rafId !== null && caf) {
      try { caf(rafId); } catch { /* ignore */ }
    }
    rafId = null;
    lastTs = null;
  }

  /* ── Event wiring ──────────────────────────────────────────────────────── */

  const autoAnimate = opts.autoStart !== false && !prefersReducedMotion() && Boolean(raf);

  for (const [id, pill] of presetButtons) {
    listen(pill, 'click', () => { if (!destroyed) selectPreset(id); });
  }

  for (const input of paramInputs.values()) {
    const key = input.getAttribute ? input.getAttribute('data-msl-param') : null;
    if (!key) continue;
    const handler = () => {
      if (destroyed) return;
      setParam(key, input.value);
    };
    listen(input, 'input', handler);
    listen(input, 'change', handler);
  }

  bayRefs.forEach((ref, idx) => {
    listen(ref.bayEl, 'click', () => { if (!destroyed) triggerNote(idx); });
    listen(ref.bayEl, 'keydown', (event) => {
      if (destroyed || !event) return;
      const key = String(event.key || '');
      if (key === 'Enter' || key === ' ') {
        event.preventDefault?.();
        triggerNote(idx);
      }
    });
  });

  listen(audioToggle, 'click', () => { if (!destroyed) toggleAudio(); });

  listen(win, 'resize', () => {
    if (destroyed || running) return;
    renderScope();
  });
  listen(doc, 'visibilitychange', () => {
    if (destroyed) return;
    const hidden = Boolean(doc.hidden || doc.visibilityState === 'hidden');
    if (hidden) stop();
    else if (autoAnimate) start();
  });

  function destroy() {
    if (destroyed) return false;
    destroyed = true;
    stop();
    for (const dispose of disposers.splice(0)) {
      try { dispose(); } catch { /* ignore */ }
    }
    if (audioCtx && typeof audioCtx.close === 'function') {
      try {
        const closed = audioCtx.close();
        if (closed && typeof closed.catch === 'function') closed.catch(() => {});
      } catch { /* ignore */ }
    }
    audioCtx = null;
    audioMaster = null;
    state.audioEnabled = false;
    try {
      if (rootEl.parentNode && typeof rootEl.parentNode.removeChild === 'function') {
        rootEl.parentNode.removeChild(rootEl);
      }
    } catch { /* ignore */ }
    if (mountedById.get(target) === controller) mountedById.delete(target);
    return true;
  }

  const controller = {
    selectPreset,
    setParam,
    toggleCable,
    triggerNote,
    getState,
    destroy,
  };
  mountedById.set(target, controller);

  /* ── Boot: first paint + optional animation loop ───────────────────────── */

  syncParamUI('frequency');
  syncUI();
  renderScope();
  if (autoAnimate) start();

  return controller;
}

export default mountModularSynthLab;
