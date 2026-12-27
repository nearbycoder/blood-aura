// Blood Aura — Everyday-Wear Spatial Fitness HUD & Hands-Free Kitchen Companion.
//
// Zero-dependency ES module for the Blood Aura marketing site. Pure helpers
// (zone models, workout simulation, recipe scaling, multi-timer stepping, HUD
// math and markup builders) are safe to import from Node tests and SSR: no DOM
// access happens at import time.
//
// `mountFitnessLifestyleDemo(containerEl, options)` renders a 2-tab demo:
//   1. BLE FTMS Indoor Cycling & Workout Spatial HUD — additive-optics HR and
//      power zones, interval presets, peripheral-safe top/bottom corner HUD
//      with the center 60% kept clear #000000 for road/trainer safety, live
//      NeuTTS coach captions and Max HR / FTP controls.
//   2. Hands-Free Spatial Kitchen & Multi-Timer Companion — 3 curated recipes,
//      serving scaler (1–24), metric/US units with kitchen fractions, step
//      stepper, voice pills and up to 4 parallel named timers with chimes.

/* ── Constants ─────────────────────────────────────────────────────────────── */

export const FITNESS_LIFESTYLE_STYLE_ID = 'fitness-lifestyle-demo-styles';
export const FITNESS_LIFESTYLE_TABS = Object.freeze(['fitness', 'kitchen']);
export const DEFAULT_FITNESS_LIFESTYLE_TAB = 'fitness';

export const DEFAULT_MAX_HR = 190;
export const DEFAULT_FTP = 250;
export const MAX_HR_RANGE = Object.freeze({ min: 120, max: 220, step: 1 });
export const FTP_RANGE = Object.freeze({ min: 100, max: 450, step: 5 });
export const RECIPE_MAX_SERVINGS = 24;
export const RECIPE_MAX_TIMERS = 4;
export const RECIPE_MAX_TIMER_SECONDS = 6 * 3600;

/* ── Small numeric / string helpers ────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

const round = (value, places = 2) => {
  const f = 10 ** places;
  const rounded = Math.round((value + Number.EPSILON) * f) / f;
  return rounded === 0 ? 0 : rounded;
};

const finiteNumber = (value, fallback) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] ?? ch));
}

const normalizeKey = (value) => String(value ?? '').trim().toLowerCase();

/* ── 1. Additive-optics zone models (aligned with SpatialFitnessHud.kt) ────── */

/**
 * Five-zone heart-rate model derived from a configurable maximum heart rate.
 * `accent` / `color` are hex equivalents of the Kotlin ARGB accents; all
 * zones carry additive glow parameters for the peripheral HUD.
 */
export const HR_ZONES = Object.freeze({
  Z1_RECOVERY: Object.freeze({
    id: 'Z1_RECOVERY', number: 1, name: 'Recovery', displayName: 'Recovery',
    minPercentOfMax: 0, accent: '#38bdf8', color: '#38bdf8', accentArgb: 0xff38bdf8,
    glowAlpha: 0.42, pulseHz: 0.40, additive: true,
  }),
  Z2_ENDURANCE: Object.freeze({
    id: 'Z2_ENDURANCE', number: 2, name: 'Endurance', displayName: 'Endurance',
    minPercentOfMax: 60, accent: '#34d399', color: '#34d399', accentArgb: 0xff34d399,
    glowAlpha: 0.52, pulseHz: 0.52, additive: true,
  }),
  Z3_TEMPO: Object.freeze({
    id: 'Z3_TEMPO', number: 3, name: 'Tempo', displayName: 'Tempo',
    minPercentOfMax: 70, accent: '#f5b942', color: '#f5b942', accentArgb: 0xfff5b942,
    glowAlpha: 0.64, pulseHz: 0.68, additive: true,
  }),
  Z4_THRESHOLD: Object.freeze({
    id: 'Z4_THRESHOLD', number: 4, name: 'Threshold', displayName: 'Threshold',
    minPercentOfMax: 80, accent: '#ff8a3d', color: '#ff8a3d', accentArgb: 0xffff8a3d,
    glowAlpha: 0.78, pulseHz: 0.90, additive: true,
  }),
  Z5_VO2MAX: Object.freeze({
    id: 'Z5_VO2MAX', number: 5, name: 'VO2 Max', displayName: 'VO2 Max',
    minPercentOfMax: 90, accent: '#ff3b5c', color: '#ff3b5c', accentArgb: 0xffff3b5c,
    glowAlpha: 0.90, pulseHz: 1.25, additive: true,
  }),
});

export const HR_ZONE_ORDER = Object.freeze(Object.keys(HR_ZONES));

/** Seven-zone FTP-based cycling power model (Coggan-style percentages). */
export const POWER_ZONES = Object.freeze({
  Z1_RECOVERY: Object.freeze({
    id: 'Z1_RECOVERY', number: 1, name: 'Active Recovery', displayName: 'Active Recovery',
    minPercentFtp: 0, accent: '#7dd3fc', color: '#7dd3fc', accentArgb: 0xff7dd3fc,
    glowAlpha: 0.38, pulseHz: 0.36, additive: true,
  }),
  Z2_ENDURANCE: Object.freeze({
    id: 'Z2_ENDURANCE', number: 2, name: 'Endurance', displayName: 'Endurance',
    minPercentFtp: 55, accent: '#34d399', color: '#34d399', accentArgb: 0xff34d399,
    glowAlpha: 0.50, pulseHz: 0.48, additive: true,
  }),
  Z3_TEMPO: Object.freeze({
    id: 'Z3_TEMPO', number: 3, name: 'Tempo', displayName: 'Tempo',
    minPercentFtp: 75, accent: '#facc15', color: '#facc15', accentArgb: 0xfffacc15,
    glowAlpha: 0.62, pulseHz: 0.62, additive: true,
  }),
  Z4_THRESHOLD: Object.freeze({
    id: 'Z4_THRESHOLD', number: 4, name: 'Lactate Threshold', displayName: 'Lactate Threshold',
    minPercentFtp: 90, accent: '#fb923c', color: '#fb923c', accentArgb: 0xfffb923c,
    glowAlpha: 0.76, pulseHz: 0.82, additive: true,
  }),
  Z5_VO2MAX: Object.freeze({
    id: 'Z5_VO2MAX', number: 5, name: 'VO2 Max', displayName: 'VO2 Max',
    minPercentFtp: 105, accent: '#f43f5e', color: '#f43f5e', accentArgb: 0xfff43f5e,
    glowAlpha: 0.88, pulseHz: 1.05, additive: true,
  }),
  Z6_ANAEROBIC: Object.freeze({
    id: 'Z6_ANAEROBIC', number: 6, name: 'Anaerobic Capacity', displayName: 'Anaerobic Capacity',
    minPercentFtp: 120, accent: '#d946ef', color: '#d946ef', accentArgb: 0xffd946ef,
    glowAlpha: 0.94, pulseHz: 1.30, additive: true,
  }),
  Z7_NEUROMUSCULAR: Object.freeze({
    id: 'Z7_NEUROMUSCULAR', number: 7, name: 'Neuromuscular', displayName: 'Neuromuscular',
    minPercentFtp: 150, accent: '#a78bfa', color: '#a78bfa', accentArgb: 0xffa78bfa,
    glowAlpha: 1.00, pulseHz: 1.55, additive: true,
  }),
});

export const POWER_ZONE_ORDER = Object.freeze(Object.keys(POWER_ZONES));

export function normalizeMaxHr(value, fallback = DEFAULT_MAX_HR) {
  return round(clamp(finiteNumber(value, fallback), 60, 240), 0);
}

export function normalizeFtp(value, fallback = DEFAULT_FTP) {
  return Math.round(clamp(finiteNumber(value, fallback), 50, 600));
}

/**
 * Classify a heart rate (bpm) into Z1_RECOVERY … Z5_VO2MAX using the exact
 * integer thresholds from SpatialFitnessHud.kt. Returns the frozen zone record
 * extended with the live bpm, clamped percentage of max HR and additive glow.
 */
export function computeHrZone(bpm, maxHr = DEFAULT_MAX_HR) {
  const max = Math.max(1, finiteNumber(maxHr, DEFAULT_MAX_HR));
  const safeBpm = Math.max(0, finiteNumber(bpm, 0));
  let zone;
  if (safeBpm * 100 >= max * 90) zone = HR_ZONES.Z5_VO2MAX;
  else if (safeBpm * 100 >= max * 80) zone = HR_ZONES.Z4_THRESHOLD;
  else if (safeBpm * 100 >= max * 70) zone = HR_ZONES.Z3_TEMPO;
  else if (safeBpm * 100 >= max * 60) zone = HR_ZONES.Z2_ENDURANCE;
  else zone = HR_ZONES.Z1_RECOVERY;
  const percentOfMax = round(clamp((safeBpm / max) * 100, 0, 200), 1);
  return {
    ...zone,
    bpm: Math.round(safeBpm),
    maxHr: round(max, 1),
    percentOfMax,
    glow: { color: zone.accent, alpha: zone.glowAlpha, pulseHz: zone.pulseHz, additive: true },
  };
}

/**
 * Classify a power output (watts) into Z1_RECOVERY … Z7_NEUROMUSCULAR relative
 * to FTP. Returns the frozen zone record extended with watts, %FTP and glow.
 */
export function computePowerZone(watts, ftp = DEFAULT_FTP) {
  const baseFtp = Math.max(1, finiteNumber(ftp, DEFAULT_FTP));
  const safeWatts = Math.max(0, finiteNumber(watts, 0));
  let zone;
  if (safeWatts * 100 >= baseFtp * 150) zone = POWER_ZONES.Z7_NEUROMUSCULAR;
  else if (safeWatts * 100 >= baseFtp * 120) zone = POWER_ZONES.Z6_ANAEROBIC;
  else if (safeWatts * 100 >= baseFtp * 105) zone = POWER_ZONES.Z5_VO2MAX;
  else if (safeWatts * 100 >= baseFtp * 90) zone = POWER_ZONES.Z4_THRESHOLD;
  else if (safeWatts * 100 >= baseFtp * 75) zone = POWER_ZONES.Z3_TEMPO;
  else if (safeWatts * 100 >= baseFtp * 55) zone = POWER_ZONES.Z2_ENDURANCE;
  else zone = POWER_ZONES.Z1_RECOVERY;
  const percentFtp = round(clamp((safeWatts / baseFtp) * 100, 0, 500), 1);
  return {
    ...zone,
    watts: Math.round(safeWatts),
    ftp: Math.round(baseFtp),
    percentFtp,
    percentOfFtp: percentFtp,
    glow: { color: zone.accent, alpha: zone.glowAlpha, pulseHz: zone.pulseHz, additive: true },
  };
}

/* ── 2. Interval presets & workout simulation ──────────────────────────────── */

export const WORKOUT_PRESETS = Object.freeze({
  ENDURANCE_Z2: Object.freeze({
    id: 'ENDURANCE_Z2', label: 'Endurance Z2', shortLabel: 'Z2', phase: 'endurance',
    ftpPercent: 65, cadenceRpm: 88, accent: '#34d399',
    description: 'Steady aerobic base · Zone 2 endurance',
  }),
  SWEET_SPOT: Object.freeze({
    id: 'SWEET_SPOT', label: 'Sweet Spot', shortLabel: 'SS', phase: 'sweetspot',
    ftpPercent: 90, cadenceRpm: 92, accent: '#f5b942',
    description: '88–92% FTP · threshold-building tempo',
  }),
  VO2MAX_SPRINTS: Object.freeze({
    id: 'VO2MAX_SPRINTS', label: 'VO2max Sprints', shortLabel: 'VO2', phase: 'vo2max',
    ftpPercent: 118, cadenceRpm: 104, accent: '#ff3b5c',
    description: '118% FTP · high-cadence VO2max surges',
  }),
  COOLDOWN: Object.freeze({
    id: 'COOLDOWN', label: 'Cooldown', shortLabel: 'CD', phase: 'cooldown',
    ftpPercent: 45, cadenceRpm: 78, accent: '#38bdf8',
    description: 'Easy spin · active recovery flush',
  }),
});

export const WORKOUT_PRESET_ORDER = Object.freeze(Object.keys(WORKOUT_PRESETS));

const PRESET_ALIASES = Object.freeze({
  endurancez2: 'ENDURANCE_Z2', endurance: 'ENDURANCE_Z2', z2: 'ENDURANCE_Z2', aerobic: 'ENDURANCE_Z2',
  sweetspot: 'SWEET_SPOT', sweetspotz3: 'SWEET_SPOT', ss: 'SWEET_SPOT',
  vo2maxsprints: 'VO2MAX_SPRINTS', vo2max: 'VO2MAX_SPRINTS', vo2: 'VO2MAX_SPRINTS', sprints: 'VO2MAX_SPRINTS', sprint: 'VO2MAX_SPRINTS',
  cooldown: 'COOLDOWN', recovery: 'COOLDOWN', z1: 'COOLDOWN', easyspin: 'COOLDOWN',
});

export function resolveWorkoutPreset(input) {
  if (input && typeof input === 'object' && typeof input.id === 'string') {
    if (WORKOUT_PRESETS[input.id]) return WORKOUT_PRESETS[input.id];
    input = input.id;
  }
  if (typeof input !== 'string') return null;
  const trimmed = input.trim();
  if (!trimmed) return null;
  if (Object.hasOwn(WORKOUT_PRESETS, trimmed)) return WORKOUT_PRESETS[trimmed];
  const compact = trimmed.toLowerCase().replace(/[^a-z0-9]+/g, '');
  if (Object.hasOwn(WORKOUT_PRESETS, trimmed.toUpperCase()) && compact) {
    return WORKOUT_PRESETS[trimmed.toUpperCase()];
  }
  const upper = trimmed.toUpperCase().replace(/[\s-]+/g, '_');
  if (Object.hasOwn(WORKOUT_PRESETS, upper)) return WORKOUT_PRESETS[upper];
  const alias = PRESET_ALIASES[compact];
  return alias ? WORKOUT_PRESETS[alias] : null;
}

const PHASE_FTP_PERCENT = Object.freeze({
  warmup: 50, warmupz1: 50, recovery: 45, rest: 45, cooldown: 45, z1: 45, easyspin: 45,
  endurance: 65, endurancez2: 65, z2: 65, aerobic: 65,
  tempo: 78, z3: 78,
  sweetspot: 90, sweetspotz4: 90, ss: 90,
  threshold: 100, thresholdz4: 100, z4: 100, ftp: 100,
  vo2max: 118, vo2: 118, z5: 118, sprint: 125, sprints: 125,
  anaerobic: 130, z6: 130,
  neuromuscular: 155, z7: 155, max: 155,
});

const PHASE_CADENCE = Object.freeze({
  warmup: 84, recovery: 78, rest: 78, cooldown: 78, z1: 78,
  endurance: 88, z2: 88, tempo: 92, z3: 92, sweetspot: 92,
  threshold: 95, z4: 95, ftp: 95,
  vo2max: 104, vo2: 104, z5: 104, sprint: 112, sprints: 112,
  anaerobic: 108, z6: 108, neuromuscular: 118, z7: 118,
});

function resolveIntervalTarget(intervalPhase, ftp, state, preset) {
  let targetWatts = null;
  let targetCadenceRpm = null;

  if (intervalPhase && typeof intervalPhase === 'object') {
    if (Number.isFinite(Number(intervalPhase.targetWatts))) {
      targetWatts = Number(intervalPhase.targetWatts);
    } else if (Number.isFinite(Number(intervalPhase.ftpPercent ?? intervalPhase.targetFtpPercent ?? intervalPhase.percent))) {
      targetWatts = (Number(intervalPhase.ftpPercent ?? intervalPhase.targetFtpPercent ?? intervalPhase.percent) / 100) * ftp;
    }
    if (Number.isFinite(Number(intervalPhase.cadenceRpm ?? intervalPhase.targetCadenceRpm ?? intervalPhase.cadence))) {
      targetCadenceRpm = Number(intervalPhase.cadenceRpm ?? intervalPhase.targetCadenceRpm ?? intervalPhase.cadence);
    }
  } else if (typeof intervalPhase === 'number' && Number.isFinite(intervalPhase)) {
    targetWatts = intervalPhase > 0 && intervalPhase <= 3 ? intervalPhase * ftp : intervalPhase;
  } else if (typeof intervalPhase === 'string' && intervalPhase.trim()) {
    const raw = intervalPhase.trim();
    const presetMatch = resolveWorkoutPreset(raw);
    if (presetMatch) {
      targetWatts = (presetMatch.ftpPercent / 100) * ftp;
      targetCadenceRpm = presetMatch.cadenceRpm;
    } else {
      const compact = raw.toLowerCase().replace(/[^a-z0-9]+/g, '');
      const pct = PHASE_FTP_PERCENT[compact];
      if (pct !== undefined) targetWatts = (pct / 100) * ftp;
      const cadence = PHASE_CADENCE[compact];
      if (cadence !== undefined) targetCadenceRpm = cadence;
    }
  }

  if (targetWatts === null || !Number.isFinite(targetWatts)) {
    if (Number.isFinite(Number(state.targetWatts))) targetWatts = Number(state.targetWatts);
    else if (Number.isFinite(Number(state.targetFtpPercent))) targetWatts = (Number(state.targetFtpPercent) / 100) * ftp;
    else if (preset) targetWatts = (preset.ftpPercent / 100) * ftp;
    else targetWatts = 0.65 * ftp;
  }
  if (targetCadenceRpm === null || !Number.isFinite(targetCadenceRpm)) {
    if (Number.isFinite(Number(state.targetCadenceRpm))) targetCadenceRpm = Number(state.targetCadenceRpm);
    else if (preset) targetCadenceRpm = preset.cadenceRpm;
    else targetCadenceRpm = 90;
  }

  return {
    targetWatts: round(clamp(targetWatts, 0, 2000), 1),
    targetCadenceRpm: round(clamp(targetCadenceRpm, 40, 150), 1),
  };
}

function zoneIdOf(zoneValue) {
  if (!zoneValue) return null;
  if (typeof zoneValue === 'string') return zoneValue;
  if (typeof zoneValue === 'object') return typeof zoneValue.id === 'string' ? zoneValue.id : null;
  return null;
}

function cloneCue(cue) {
  return cue && typeof cue === 'object' ? { ...cue } : null;
}

function cloneCues(cues) {
  return Array.isArray(cues) ? cues.map(cloneCue).filter(Boolean) : [];
}

/** Create a clean workout simulation state for a preset. */
export function createWorkoutState(presetId = 'ENDURANCE_Z2', overrides = {}) {
  const preset = resolveWorkoutPreset(presetId) || WORKOUT_PRESETS.ENDURANCE_Z2;
  const source = overrides && typeof overrides === 'object' ? overrides : {};
  const maxHr = normalizeMaxHr(source.maxHr ?? source.maxHeartRateBpm ?? DEFAULT_MAX_HR);
  const ftp = normalizeFtp(source.ftp ?? source.ftpWatts ?? DEFAULT_FTP);
  const bpm = round(clamp(finiteNumber(source.bpm, 72), 0, 240), 0);
  const targetWatts = round((preset.ftpPercent / 100) * ftp, 1);
  const hrZone = computeHrZone(bpm, maxHr);
  const powerZone = computePowerZone(0, ftp);
  const playing = Boolean(source.playing ?? source.autoPlay);
  return {
    presetId: preset.id,
    presetLabel: preset.label,
    phase: preset.phase,
    status: playing ? 'running' : 'paused',
    playing,
    elapsedSec: 0,
    bpm,
    bpmExact: bpm,
    watts: 0,
    cadenceRpm: 0,
    speedKmh: 0,
    distanceKm: 0,
    kcal: 0,
    maxHr,
    ftp,
    targetWatts,
    targetCadenceRpm: preset.cadenceRpm,
    hrZone,
    hrZoneId: hrZone.id,
    powerZone,
    powerZoneId: powerZone.id,
    percentOfMax: hrZone.percentOfMax,
    percentFtp: 0,
    voiceCues: [],
    lastVoiceCue: null,
    lastCoachLine: '',
    coachLine: '',
    cueSequence: 0,
  };
}

/**
 * Pure simulation step for the BLE FTMS indoor cycling HUD.
 *
 * Realistic physiology:
 *  - Power ramps toward the interval target with a ~3 s motor/leg response.
 *  - Cadence ramps toward the phase target with a ~4 s response.
 *  - Speed derives from power with a cubic cube-root drag curve (km/h).
 *  - Heart rate ramps toward a power-dependent target with an ~18 s cardiac
 *    lag and modest cardiac drift over long sessions.
 *  - Distance integrates `speedKmh * dtSec / 3600`; kcal uses mechanical
 *    work / 4.184 kJ/kcal / 0.24 gross efficiency.
 *
 * Emits NeuTTS voice coach cues on HR and power zone transitions and returns
 * a brand-new state object (the input is never mutated).
 */
export function stepWorkoutSimulation(state = {}, dtSec = 0, options = {}) {
  const input = state && typeof state === 'object' ? state : {};
  const dt = Math.max(0, finiteNumber(dtSec, 0));
  const opts = options && typeof options === 'object' ? options : {};
  const maxHr = normalizeMaxHr(opts.maxHr ?? input.maxHr ?? input.maxHeartRateBpm ?? DEFAULT_MAX_HR);
  const ftp = normalizeFtp(opts.ftp ?? input.ftp ?? input.ftpWatts ?? DEFAULT_FTP);
  const preset = resolveWorkoutPreset(input.presetId || opts.presetId);
  const { targetWatts, targetCadenceRpm } = resolveIntervalTarget(opts.intervalPhase, ftp, input, preset);

  const prevElapsed = Math.max(0, finiteNumber(input.elapsedSec, 0));
  const prevBpm = Math.max(0, finiteNumber(input.bpm, 0));
  const prevBpmExact = Math.max(0, finiteNumber(input.bpmExact, prevBpm));
  const prevWatts = Math.max(0, finiteNumber(input.watts, 0));
  const prevCadence = Math.max(0, finiteNumber(input.cadenceRpm, 0));
  const prevDistance = Math.max(0, finiteNumber(input.distanceKm, 0));
  const prevKcal = Math.max(0, finiteNumber(input.kcal, 0));
  const voiceCues = cloneCues(input.voiceCues);
  let cueSequence = Math.max(0, finiteNumber(input.cueSequence, voiceCues.length), voiceCues.length);
  let lastVoiceCue = cloneCue(input.lastVoiceCue);
  let lastCoachLine = typeof input.lastCoachLine === 'string'
    ? input.lastCoachLine
    : (lastVoiceCue && typeof lastVoiceCue.text === 'string' ? lastVoiceCue.text : '');
  const previousHrZoneId = zoneIdOf(input.hrZone) || (Number.isFinite(Number(input.bpm))
    ? computeHrZone(prevBpm, maxHr).id
    : null);
  const previousPowerZoneId = zoneIdOf(input.powerZone) || (Number.isFinite(Number(input.watts))
    ? computePowerZone(prevWatts, ftp).id
    : null);

  if (!(dt > 0)) {
    const unchangedHr = computeHrZone(prevBpm, maxHr);
    const unchangedPower = computePowerZone(prevWatts, ftp);
    return {
      ...input,
      presetId: preset ? preset.id : input.presetId,
      presetLabel: preset ? preset.label : input.presetLabel,
      maxHr,
      ftp,
      elapsedSec: prevElapsed,
      bpmExact: round(prevBpmExact, 3),
      distanceKm: round(prevDistance, 4),
      kcal: round(prevKcal, 2),
      targetWatts,
      targetCadenceRpm,
      hrZone: unchangedHr,
      hrZoneId: unchangedHr.id,
      powerZone: unchangedPower,
      powerZoneId: unchangedPower.id,
      percentOfMax: unchangedHr.percentOfMax,
      percentFtp: unchangedPower.percentFtp,
      voiceCues,
      lastVoiceCue,
      lastCoachLine,
      coachLine: lastCoachLine,
      cueSequence,
    };
  }

  const elapsedSec = round(prevElapsed + dt, 3);

  // Power & cadence response.
  const wattsResponse = 1 - Math.exp(-dt / 3);
  const nextWattsRaw = prevWatts + (targetWatts - prevWatts) * wattsResponse;
  const watts = Math.max(0, round(nextWattsRaw, 1));
  const wattsRounded = Math.round(watts);

  const cadenceResponse = 1 - Math.exp(-dt / 4);
  const cadenceRpm = round(clamp(prevCadence + (targetCadenceRpm - prevCadence) * cadenceResponse, 0, 200), 1);

  // Speed from power (cubic drag curve) & distance integration.
  const speedKmh = watts <= 0.5 ? 0 : round(12 + 10 * Math.cbrt(watts / 120), 1);
  const distanceKm = round(prevDistance + (speedKmh * dt) / 3600, 5);

  // Caloric expenditure: W*s → kJ → kcal at 24% gross efficiency.
  const kcal = round(prevKcal + (watts * dt) / 1000 / 4.184 / 0.24, 3);

  // Heart rate with cardiac lag and mild aerobic drift.
  const intensity = watts / Math.max(1, ftp);
  const drift = 1 + clamp(elapsedSec / 7200, 0, 1) * 0.03;
  const targetHrFraction = clamp(0.48 + 0.28 * Math.pow(Math.max(0, intensity), 1.3), 0.38, 1.02) * drift;
  const targetBpm = clamp(targetHrFraction * maxHr, 0, maxHr * 1.02);
  const hrResponse = 1 - Math.exp(-dt / 18);
  const nextBpmExact = Math.max(0, prevBpmExact + (targetBpm - prevBpmExact) * hrResponse);
  const bpm = Math.round(nextBpmExact);

  const hrZone = computeHrZone(bpm, maxHr);
  const powerZone = computePowerZone(wattsRounded, ftp);

  const newCues = [];
  if (previousHrZoneId && previousHrZoneId !== hrZone.id) {
    cueSequence += 1;
    newCues.push({
      sequence: cueSequence,
      kind: 'ZONE_CHANGE',
      source: 'hr',
      zoneId: hrZone.id,
      zoneNumber: hrZone.number,
      text: `Heart rate Zone ${hrZone.number} — ${hrZone.name}, ${bpm} bpm.`,
      atElapsedSec: elapsedSec,
      atElapsedMs: Math.round(elapsedSec * 1000),
    });
  }
  if (previousPowerZoneId && previousPowerZoneId !== powerZone.id) {
    cueSequence += 1;
    newCues.push({
      sequence: cueSequence,
      kind: 'ZONE_CHANGE',
      source: 'power',
      zoneId: powerZone.id,
      zoneNumber: powerZone.number,
      text: `Power Zone ${powerZone.number} — ${powerZone.name}, ${wattsRounded} watts.`,
      atElapsedSec: elapsedSec,
      atElapsedMs: Math.round(elapsedSec * 1000),
    });
  }
  for (const cue of newCues) {
    voiceCues.push(cue);
    lastVoiceCue = cue;
    lastCoachLine = cue.text;
  }
  while (voiceCues.length > 30) voiceCues.shift();

  return {
    ...input,
    presetId: preset ? preset.id : input.presetId,
    presetLabel: preset ? preset.label : input.presetLabel,
    phase: preset ? preset.phase : input.phase,
    maxHr,
    ftp,
    elapsedSec,
    bpm,
    bpmExact: round(nextBpmExact, 3),
    watts,
    cadenceRpm,
    speedKmh,
    distanceKm,
    kcal,
    targetWatts,
    targetCadenceRpm,
    hrZone,
    hrZoneId: hrZone.id,
    powerZone,
    powerZoneId: powerZone.id,
    percentOfMax: hrZone.percentOfMax,
    percentFtp: powerZone.percentFtp,
    voiceCues,
    lastVoiceCue,
    lastCoachLine,
    coachLine: lastCoachLine,
    cueSequence,
  };
}

/* ── 3. Curated recipes ────────────────────────────────────────────────────── */

/** Three curated hands-free recipes authored in metric quantities. */
export const RECIPES = Object.freeze([
  Object.freeze({
    id: 'crispy-garlic-butter-pasta',
    title: 'Crispy Garlic Butter Pasta',
    servings: 2,
    prepMinutes: 10,
    cookMinutes: 20,
    tags: Object.freeze(['pasta', 'vegetarian', 'weeknight']),
    ingredients: Object.freeze([
      Object.freeze({ name: 'Spaghetti', quantity: 200, unit: 'g', notes: 'dried' }),
      Object.freeze({ name: 'Unsalted butter', quantity: 50, unit: 'g', notes: 'cold, cubed' }),
      Object.freeze({ name: 'Olive oil', quantity: 30, unit: 'ml', notes: 'extra virgin' }),
      Object.freeze({ name: 'Garlic', quantity: 4, unit: 'clove', notes: 'thinly sliced' }),
      Object.freeze({ name: 'Vegetable stock', quantity: 120, unit: 'ml', notes: 'warm' }),
      Object.freeze({ name: 'Parmesan', quantity: 40, unit: 'g', notes: 'finely grated' }),
      Object.freeze({ name: 'Fresh parsley', quantity: 10, unit: 'g', notes: 'chopped' }),
      Object.freeze({ name: 'Lemon', quantity: 1, unit: 'piece', notes: 'zested' }),
      Object.freeze({ name: 'Fine salt', quantity: 4, unit: 'g' }),
      Object.freeze({ name: 'Black pepper', quantity: 2, unit: 'g', notes: 'freshly cracked' }),
    ]),
    steps: Object.freeze([
      Object.freeze({
        index: 1,
        instruction: 'Bring a large pot of salted water to a rolling boil and cook the spaghetti until just shy of al dente.',
        suggestedTimerSeconds: 480, temperatureC: 100, timerLabel: 'Pasta Boil',
      }),
      Object.freeze({
        index: 2,
        instruction: 'Melt the butter with the olive oil in a wide pan over medium heat and sizzle the garlic until golden and fragrant.',
        suggestedTimerSeconds: 120, temperatureC: 150, timerLabel: 'Garlic Pan',
      }),
      Object.freeze({
        index: 3,
        instruction: 'Pour in the warm stock, add the drained pasta, and toss hard until the butter emulsifies into a glossy sauce.',
        suggestedTimerSeconds: 120, temperatureC: 100, timerLabel: 'Sauce Toss',
      }),
      Object.freeze({
        index: 4,
        instruction: 'Fold in the Parmesan, parsley, lemon zest, salt, and pepper, then serve immediately.',
        suggestedTimerSeconds: null, temperatureC: null, timerLabel: null,
      }),
    ]),
  }),
  Object.freeze({
    id: 'fluffy-matcha-pancakes',
    title: 'Fluffy Matcha Pancakes',
    servings: 2,
    prepMinutes: 10,
    cookMinutes: 12,
    tags: Object.freeze(['breakfast', 'vegetarian', 'griddle']),
    ingredients: Object.freeze([
      Object.freeze({ name: 'All-purpose flour', quantity: 160, unit: 'g' }),
      Object.freeze({ name: 'Milk', quantity: 180, unit: 'ml' }),
      Object.freeze({ name: 'Large eggs', quantity: 2, unit: 'piece', notes: 'room temperature' }),
      Object.freeze({ name: 'Maple syrup', quantity: 30, unit: 'ml' }),
      Object.freeze({ name: 'Matcha powder', quantity: 6, unit: 'g', notes: 'ceremonial grade' }),
      Object.freeze({ name: 'Baking powder', quantity: 8, unit: 'g' }),
      Object.freeze({ name: 'Unsalted butter', quantity: 20, unit: 'g', notes: 'melted' }),
      Object.freeze({ name: 'Fine salt', quantity: 2, unit: 'g' }),
    ]),
    steps: Object.freeze([
      Object.freeze({
        index: 1,
        instruction: 'Whisk the flour, matcha, baking powder, and salt together in a large bowl.',
        suggestedTimerSeconds: null, temperatureC: null, timerLabel: null,
      }),
      Object.freeze({
        index: 2,
        instruction: 'Whisk the milk, eggs, maple syrup, and melted butter until smooth, then fold into the dry mix until just combined.',
        suggestedTimerSeconds: null, temperatureC: null, timerLabel: null,
      }),
      Object.freeze({
        index: 3,
        instruction: 'Rest the batter while the griddle heats so the matcha hydrates and the pancakes stay fluffy.',
        suggestedTimerSeconds: 300, temperatureC: 180, timerLabel: 'Batter Rest',
      }),
      Object.freeze({
        index: 4,
        instruction: 'Pour quarter-cup portions onto the hot griddle and flip when bubbles pop on the surface.',
        suggestedTimerSeconds: 120, temperatureC: 180, timerLabel: 'Griddle',
      }),
      Object.freeze({
        index: 5,
        instruction: 'Stack the pancakes on a warm plate and finish with a drizzle of maple syrup.',
        suggestedTimerSeconds: null, temperatureC: null, timerLabel: null,
      }),
    ]),
  }),
  Object.freeze({
    id: 'miso-glazed-salmon',
    title: 'Miso Glazed Salmon',
    servings: 4,
    prepMinutes: 10,
    cookMinutes: 18,
    tags: Object.freeze(['dinner', 'seafood', 'sheet-pan']),
    ingredients: Object.freeze([
      Object.freeze({ name: 'Salmon fillets', quantity: 4, unit: 'piece', notes: 'skin-on' }),
      Object.freeze({ name: 'White miso paste', quantity: 60, unit: 'g' }),
      Object.freeze({ name: 'Mirin', quantity: 30, unit: 'ml' }),
      Object.freeze({ name: 'Soy sauce', quantity: 30, unit: 'ml' }),
      Object.freeze({ name: 'Honey', quantity: 20, unit: 'g' }),
      Object.freeze({ name: 'Fresh ginger', quantity: 12, unit: 'g', notes: 'grated' }),
      Object.freeze({ name: 'Garlic', quantity: 2, unit: 'clove', notes: 'minced' }),
      Object.freeze({ name: 'Sesame seeds', quantity: 8, unit: 'g', notes: 'toasted' }),
      Object.freeze({ name: 'Scallions', quantity: 2, unit: 'stalk', notes: 'thinly sliced' }),
    ]),
    steps: Object.freeze([
      Object.freeze({
        index: 1,
        instruction: 'Heat the oven and line a sheet pan with parchment.',
        suggestedTimerSeconds: 600, temperatureC: 210, timerLabel: 'Oven Preheat',
      }),
      Object.freeze({
        index: 2,
        instruction: 'Whisk the miso, mirin, soy sauce, honey, ginger, and garlic into a glossy glaze.',
        suggestedTimerSeconds: null, temperatureC: null, timerLabel: null,
      }),
      Object.freeze({
        index: 3,
        instruction: 'Pat the salmon dry, brush generously with the glaze, and arrange on the sheet pan.',
        suggestedTimerSeconds: null, temperatureC: null, timerLabel: null,
      }),
      Object.freeze({
        index: 4,
        instruction: 'Roast until the glaze caramelises and the salmon flakes easily with a fork.',
        suggestedTimerSeconds: 720, temperatureC: 210, timerLabel: 'Oven Roast',
      }),
      Object.freeze({
        index: 5,
        instruction: 'Rest for two minutes, scatter with sesame seeds and scallions, and serve.',
        suggestedTimerSeconds: 120, temperatureC: null, timerLabel: 'Rest',
      }),
    ]),
  }),
]);

export const RECIPE_ORDER = Object.freeze(RECIPES.map((recipe) => recipe.id));

export function resolveRecipe(input) {
  if (input && typeof input === 'object' && typeof input.id === 'string') {
    input = input.id;
  }
  if (typeof input !== 'string') return null;
  const needle = normalizeKey(input);
  if (!needle) return null;
  const compactNeedle = needle.replace(/[^a-z0-9]+/g, '');
  return RECIPES.find((recipe) => {
    const id = normalizeKey(recipe.id);
    const title = normalizeKey(recipe.title);
    if (id === needle || title === needle) return true;
    if (id.replace(/[^a-z0-9]+/g, '') === compactNeedle) return true;
    return title.includes(needle) || needle.includes(title);
  }) || null;
}

/* ── 4. Kitchen units, conversions & fraction formatting ───────────────────── */

const OUNCE_GRAMS = 28.349523125;
const POUND_GRAMS = 453.59237;
const CUP_ML = 240;
const TABLESPOON_ML = 15;
const TEASPOON_ML = 5;
const FLUID_OUNCE_ML = 30;
const PINT_ML = 480;
const QUART_ML = 960;

const METRIC_UNITS = new Set(['g', 'kg', 'ml', 'l']);
const INVARIANT_UNITS = new Set(['g', 'kg', 'ml', 'l', 'oz', 'lb', 'tbsp', 'tsp', 'fl oz']);
const FRACTION_CANDIDATES = Object.freeze([
  [0, ''], [1 / 8, '1/8'], [1 / 4, '1/4'], [1 / 3, '1/3'], [3 / 8, '3/8'],
  [1 / 2, '1/2'], [5 / 8, '5/8'], [2 / 3, '2/3'], [3 / 4, '3/4'], [7 / 8, '7/8'], [1, ''],
]);

const PLURAL_TO_SINGULAR = Object.freeze({
  cups: 'cup', pints: 'pint', quarts: 'quart', cloves: 'clove', slices: 'slice',
  pieces: 'piece', pinches: 'pinch', bunches: 'bunch', sprigs: 'sprig', stalks: 'stalk',
  leaves: 'leaf', eggs: 'egg', cans: 'can', jars: 'jar', bottles: 'bottle', sticks: 'stick',
  scoops: 'scoop', dashes: 'dash', handfuls: 'handful', fillets: 'fillet', heads: 'head',
  packets: 'packet', packages: 'package',
});

const SINGULAR_TO_PLURAL = Object.freeze({
  cup: 'cups', pint: 'pints', quart: 'quarts', clove: 'cloves', slice: 'slices',
  piece: 'pieces', pinch: 'pinches', bunch: 'bunches', sprig: 'sprigs', stalk: 'stalks',
  leaf: 'leaves', egg: 'eggs', can: 'cans', jar: 'jars', bottle: 'bottles', stick: 'sticks',
  scoop: 'scoops', dash: 'dashes', handful: 'handfuls', fillet: 'fillets', head: 'heads',
  packet: 'packets', package: 'packages',
});

export function normalizeUnitSystem(input) {
  const key = normalizeKey(input).replace(/_/g, ' ');
  if (['us', 'us customary', 'uscustomary', 'imperial', 'customary', 'fahrenheit', 'f', 'oz', 'cups'].includes(key)) {
    return 'us';
  }
  return 'metric';
}

export function unitSystemLabel(system) {
  return normalizeUnitSystem(system) === 'us' ? 'US' : 'Metric';
}

function lookupUnitDefinition(rawUnit) {
  const key = normalizeKey(rawUnit).replace(/\./g, '').replace(/°/g, '').trim();
  if (!key) return null;
  switch (key) {
    case 'g': case 'gram': case 'grams': case 'gr':
      return { family: 'mass', metric: true, factorToBase: 1, canonical: 'g' };
    case 'kg': case 'kilogram': case 'kilograms':
      return { family: 'mass', metric: true, factorToBase: 1000, canonical: 'kg' };
    case 'oz': case 'ounce': case 'ounces':
      return { family: 'mass', metric: false, factorToBase: OUNCE_GRAMS, canonical: 'oz' };
    case 'lb': case 'lbs': case 'pound': case 'pounds':
      return { family: 'mass', metric: false, factorToBase: POUND_GRAMS, canonical: 'lb' };
    case 'ml': case 'milliliter': case 'milliliters': case 'millilitre': case 'millilitres':
      return { family: 'volume', metric: true, factorToBase: 1, canonical: 'ml' };
    case 'l': case 'liter': case 'liters': case 'litre': case 'litres':
      return { family: 'volume', metric: true, factorToBase: 1000, canonical: 'l' };
    case 'tsp': case 'teaspoon': case 'teaspoons': case 't':
      return { family: 'volume', metric: false, factorToBase: TEASPOON_ML, canonical: 'tsp' };
    case 'tbsp': case 'tablespoon': case 'tablespoons': case 'tbs':
      return { family: 'volume', metric: false, factorToBase: TABLESPOON_ML, canonical: 'tbsp' };
    case 'cup': case 'cups': case 'c':
      return { family: 'volume', metric: false, factorToBase: CUP_ML, canonical: 'cup' };
    case 'fl oz': case 'floz': case 'fluid ounce': case 'fluid ounces':
      return { family: 'volume', metric: false, factorToBase: FLUID_OUNCE_ML, canonical: 'fl oz' };
    case 'pint': case 'pints': case 'pt':
      return { family: 'volume', metric: false, factorToBase: PINT_ML, canonical: 'pint' };
    case 'quart': case 'quarts': case 'qt':
      return { family: 'volume', metric: false, factorToBase: QUART_ML, canonical: 'quart' };
    case 'celsius': case 'centigrade':
      return { family: 'temperature', metric: true, factorToBase: 1, canonical: '°C' };
    case 'f': case 'fahrenheit':
      return { family: 'temperature', metric: false, factorToBase: 1, canonical: '°F' };
    default:
      return null;
  }
}

export function canonicalUnit(rawUnit) {
  const trimmed = normalizeKey(rawUnit);
  if (!trimmed) return '';
  const def = lookupUnitDefinition(trimmed);
  if (def) return def.canonical;
  return PLURAL_TO_SINGULAR[trimmed] || trimmed;
}

/** Convert an amount between metric and US customary kitchen units. */
export function convertMeasurement(quantity, unit, targetSystem) {
  const safe = Number.isFinite(Number(quantity)) ? Number(quantity) : 0;
  const system = normalizeUnitSystem(targetSystem);
  const def = lookupUnitDefinition(unit);
  if (!def) {
    return { quantity: safe, unit: canonicalUnit(unit), converted: false };
  }
  const current = def.metric ? 'metric' : 'us';
  if (current === system) {
    return { quantity: safe, unit: def.canonical, converted: false };
  }
  if (def.family === 'mass') {
    const grams = safe * def.factorToBase;
    return system === 'metric'
      ? { quantity: grams, unit: 'g', converted: true }
      : { quantity: grams / OUNCE_GRAMS, unit: 'oz', converted: true };
  }
  if (def.family === 'volume') {
    const ml = safe * def.factorToBase;
    if (system === 'metric') return { quantity: ml, unit: 'ml', converted: true };
    if (ml >= CUP_ML * 0.25) return { quantity: ml / CUP_ML, unit: 'cup', converted: true };
    if (ml >= TABLESPOON_ML) return { quantity: ml / TABLESPOON_ML, unit: 'tbsp', converted: true };
    return { quantity: ml / TEASPOON_ML, unit: 'tsp', converted: true };
  }
  return { quantity: safe, unit: def.canonical, converted: false };
}

function formatDecimal(value, decimals) {
  const f = 10 ** decimals;
  const rounded = Math.round((value + Number.EPSILON) * f) / f;
  if (rounded === 0) return '0';
  const fixed = rounded.toFixed(decimals);
  return decimals === 0 ? fixed : fixed.replace(/\.?0+$/, '');
}

/** Snap a quantity to the nearest kitchen fraction, e.g. `1.5 -> 1 1/2`. */
export function formatFraction(value) {
  const n = Number(value);
  if (!Number.isFinite(n) || n <= 0) return '0';
  const whole = Math.floor(n);
  const fractionPart = n - whole;
  let bestDiff = Number.MAX_VALUE;
  let bestWhole = whole;
  let bestLabel = '';
  for (const [candidate, label] of FRACTION_CANDIDATES) {
    const diff = Math.abs(fractionPart - candidate);
    if (diff < bestDiff - 1e-12) {
      bestDiff = diff;
      bestLabel = label;
      bestWhole = candidate >= 1 ? whole + 1 : whole;
    }
  }
  if (!bestLabel) return bestWhole === 0 ? formatDecimal(n, 2) : String(bestWhole);
  return bestWhole === 0 ? bestLabel : `${bestWhole} ${bestLabel}`;
}

/** Round metric weights/volumes to tidy kitchen numbers. */
export function formatMetricValue(value) {
  const n = Number(value);
  if (!Number.isFinite(n) || n <= 0) return '0';
  return formatDecimal(n, n >= 10 ? 0 : 1);
}

/** Format a quantity according to its unit (metric decimals vs fractions). */
export function formatQuantity(quantity, unit) {
  const n = Number(quantity);
  const safe = Number.isFinite(n) && n >= 0 ? n : 0;
  const canonical = canonicalUnit(unit);
  return METRIC_UNITS.has(canonical) ? formatMetricValue(safe) : formatFraction(safe);
}

function isSingularFormattedQuantity(text) {
  const trimmed = String(text).trim();
  if (!trimmed) return true;
  if (trimmed.includes(' ')) return false;
  const slash = trimmed.indexOf('/');
  if (slash > 0) {
    const numerator = Number(trimmed.slice(0, slash));
    const denominator = Number(trimmed.slice(slash + 1));
    return Number.isFinite(numerator) && Number.isFinite(denominator) && denominator > 0 && numerator <= denominator + 1e-9;
  }
  const numeric = Number(trimmed);
  return Number.isFinite(numeric) ? numeric <= 1 + 1e-9 : true;
}

function genericPlural(singular) {
  if (/(ch|sh|x|s|z)$/.test(singular)) return `${singular}es`;
  if (singular.length > 1 && singular.endsWith('y') && !/[aeiou]/.test(singular[singular.length - 2])) {
    return `${singular.slice(0, -1)}ies`;
  }
  return `${singular}s`;
}

/** Pluralize a kitchen unit based on the formatted amount. */
export function pluralizeUnit(unit, formattedQuantity) {
  const canonical = canonicalUnit(unit);
  if (!canonical || INVARIANT_UNITS.has(canonical)) return canonical;
  if (isSingularFormattedQuantity(formattedQuantity)) return canonical;
  return SINGULAR_TO_PLURAL[canonical] || genericPlural(canonical);
}

export function convertTemperature(celsius, system) {
  const c = finiteNumber(celsius, 0);
  return normalizeUnitSystem(system) === 'us' ? c * 9 / 5 + 32 : c;
}

export function formatTemperature(celsius, system) {
  const normalized = normalizeUnitSystem(system);
  const value = Math.round(convertTemperature(celsius, normalized));
  return `${value}${normalized === 'us' ? '°F' : '°C'}`;
}

export function formatDurationSpoken(seconds) {
  const total = Math.max(0, Math.round(finiteNumber(seconds, 0)));
  if (total === 0) return '0 seconds';
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const secs = total % 60;
  const parts = [];
  if (hours > 0) parts.push(hours === 1 ? '1 hour' : `${hours} hours`);
  if (minutes > 0) parts.push(minutes === 1 ? '1 minute' : `${minutes} minutes`);
  if (secs > 0) parts.push(secs === 1 ? '1 second' : `${secs} seconds`);
  return parts.join(' ');
}

/** Format a timer duration as `8:00`, `4:30`, `1:02:05` (partial seconds ceil). */
export function formatClock(seconds) {
  const safe = Math.max(0, Number(seconds) || 0);
  const totalSeconds = Math.ceil(safe - 1e-9);
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const secs = totalSeconds % 60;
  if (hours > 0) {
    return `${hours}:${String(minutes).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
  }
  return `${minutes}:${String(secs).padStart(2, '0')}`;
}

/** Short label for a voice pill: `480 -> "8 min"`, `90 -> "90 sec"`. */
export function formatTimerPillDuration(seconds) {
  const total = Math.max(0, Math.round(finiteNumber(seconds, 0)));
  if (total >= 60 && total % 60 === 0) return `${total / 60} min`;
  if (total >= 60) return formatDurationSpoken(total);
  return `${total} sec`;
}

/**
 * Scale and convert every ingredient in `recipe` to `servings` (clamped to
 * 1–24) and the selected `unitSystem` ('metric' | 'us'). Returns a new array
 * of render-ready ingredient lines; the recipe is never mutated.
 */
export function scaleIngredients(recipe, servings, unitSystem = 'metric') {
  const source = recipe && typeof recipe === 'object' ? recipe : null;
  if (!source || !Array.isArray(source.ingredients)) return [];
  const baseServings = Math.max(1, Math.round(finiteNumber(source.servings, 1)));
  const targetServings = clamp(
    Math.round(finiteNumber(servings, baseServings)),
    1,
    RECIPE_MAX_SERVINGS,
  );
  const system = normalizeUnitSystem(unitSystem);
  const factor = targetServings / baseServings;

  const lines = [];
  for (const ingredient of source.ingredients) {
    if (!ingredient || typeof ingredient !== 'object') continue;
    const name = typeof ingredient.name === 'string' ? ingredient.name.trim() : '';
    const rawQuantity = Number(ingredient.quantity);
    if (!name || !Number.isFinite(rawQuantity) || rawQuantity <= 0) continue;
    const baseUnit = typeof ingredient.unit === 'string' ? ingredient.unit.trim() : '';
    const scaled = Math.max(0, rawQuantity * factor);
    const converted = convertMeasurement(scaled, baseUnit, system);
    const formattedQuantity = formatQuantity(converted.quantity, converted.unit);
    const displayUnit = pluralizeUnit(converted.unit, formattedQuantity);
    const quantityText = displayUnit ? `${formattedQuantity} ${displayUnit}` : formattedQuantity;
    const notes = typeof ingredient.notes === 'string' ? ingredient.notes.trim() : '';
    const baseText = quantityText ? `${quantityText} ${name}` : name;
    const displayText = notes ? `${baseText} (${notes})` : baseText;
    lines.push({
      name,
      baseQuantity: rawQuantity,
      baseUnit,
      quantity: round(converted.quantity, 4),
      unit: displayUnit,
      formattedQuantity,
      quantityText,
      displayText,
      notes,
      converted: converted.converted,
    });
  }
  return lines;
}

/** NeuTTS-ready spoken description of a recipe step. */
export function describeRecipeStep(step, unitSystem = 'metric') {
  if (!step || typeof step !== 'object') return '';
  const parts = [];
  const instruction = typeof step.instruction === 'string' ? step.instruction.trim() : '';
  if (instruction) {
    parts.push(/[.!?]$/.test(instruction) ? instruction : `${instruction}.`);
  }
  if (step.temperatureC !== null && step.temperatureC !== undefined && Number.isFinite(Number(step.temperatureC))) {
    parts.push(`Target temperature ${formatTemperature(step.temperatureC, unitSystem)}.`);
  }
  if (Number(step.suggestedTimerSeconds) > 0) {
    parts.push(`Suggested timer: ${formatDurationSpoken(step.suggestedTimerSeconds)}.`);
  }
  return parts.join(' ');
}

/* ── 5. Multi-timer management (up to 4 parallel named timers) ─────────────── */

export const KITCHEN_TIMER_STATUS = Object.freeze({
  RUNNING: 'running',
  PAUSED: 'paused',
  COMPLETED: 'completed',
});

export const RECIPE_MAX_TIMERS_CAP = RECIPE_MAX_TIMERS;

export function normalizeTimerLabel(raw) {
  const collapsed = String(raw ?? '').trim().replace(/\s+/g, ' ');
  const withoutSuffix = / timer$/i.test(collapsed) && collapsed.length > 6
    ? collapsed.slice(0, -6).trim()
    : collapsed;
  const base = (withoutSuffix || 'Timer').slice(0, 40).trim();
  if (!base) return 'Timer';
  return base.split(' ').filter(Boolean).map((word) => (
    word === word.toLowerCase() ? word[0].toUpperCase() + word.slice(1) : word
  )).join(' ');
}

export function timerAnnouncementText(label) {
  const trimmed = String(label ?? '').trim();
  if (!trimmed || /^timer$/i.test(trimmed)) return 'Your timer is done.';
  return `${trimmed} timer is done.`;
}

function normalizeTimerInput(timer, index) {
  if (!timer || typeof timer !== 'object') return null;
  const source = timer;
  const id = typeof source.id === 'string' && source.id.trim() ? source.id.trim() : `timer-${index + 1}`;
  const label = normalizeTimerLabel(source.label ?? source.name ?? 'Timer');
  let totalDurationSec = source.durationSec ?? source.totalDurationSec ?? source.durationSeconds ?? source.duration;
  if (totalDurationSec === undefined && source.totalDurationMs !== undefined) totalDurationSec = Number(source.totalDurationMs) / 1000;
  totalDurationSec = Math.max(1, finiteNumber(totalDurationSec, 1));
  let remainingSec = source.remainingSec ?? source.remainingSeconds ?? source.remaining;
  if (remainingSec === undefined && source.remainingMs !== undefined) remainingSec = Number(source.remainingMs) / 1000;
  remainingSec = clamp(finiteNumber(remainingSec, totalDurationSec), 0, totalDurationSec);
  const rawStatus = normalizeKey(source.status);
  let status = KITCHEN_TIMER_STATUS.RUNNING;
  if (rawStatus === 'paused' || rawStatus === 'pause') status = KITCHEN_TIMER_STATUS.PAUSED;
  else if (rawStatus === 'completed' || rawStatus === 'complete' || rawStatus === 'done') status = KITCHEN_TIMER_STATUS.COMPLETED;
  if (status !== KITCHEN_TIMER_STATUS.COMPLETED && remainingSec <= 0) {
    status = KITCHEN_TIMER_STATUS.COMPLETED;
    remainingSec = 0;
  }
  return {
    ...source,
    id,
    label,
    totalDurationSec: round(totalDurationSec, 3),
    durationSec: round(totalDurationSec, 3),
    remainingSec: round(remainingSec, 3),
    remainingSeconds: Math.ceil(remainingSec),
    status,
    stepIndex: Number.isFinite(Number(source.stepIndex)) ? Number(source.stepIndex) : null,
    addedSec: Math.max(0, finiteNumber(source.addedSec, 0)),
  };
}

function timerProgress(timer) {
  if (!timer || !(timer.totalDurationSec > 0)) return 1;
  return clamp((timer.totalDurationSec - timer.remainingSec) / timer.totalDurationSec, 0, 1);
}

/**
 * Pure multi-timer tick. Accepts an array of up to 4 named timers and advances
 * every RUNNING timer by `dtSec`, emitting a deterministic completion chime and
 * NeuTTS announcement exactly once when a timer hits zero.
 *
 * @returns {{ timers: object[], completed: object[], alerts: object[],
 *   announcements: object[], chimes: object[] }}
 */
export function stepKitchenTimers(timers = [], dtSec = 0) {
  const list = Array.isArray(timers) ? timers.slice(0, RECIPE_MAX_TIMERS) : [];
  const dt = Math.max(0, finiteNumber(dtSec, 0));
  const nextTimers = [];
  const completed = [];
  const alerts = [];

  list.forEach((raw, index) => {
    const timer = normalizeTimerInput(raw, index);
    if (!timer) return;
    if (timer.status !== KITCHEN_TIMER_STATUS.RUNNING || !(dt > 0)) {
      nextTimers.push(timer);
      return;
    }
    const nextRemaining = Math.max(0, timer.remainingSec - dt);
    if (nextRemaining <= 0) {
      const done = {
        ...timer,
        remainingSec: 0,
        remainingMs: 0,
        remainingSeconds: 0,
        status: KITCHEN_TIMER_STATUS.COMPLETED,
        completed: true,
      };
      nextTimers.push(done);
      completed.push({ ...done });
      const spokenText = timerAnnouncementText(done.label);
      alerts.push({
        id: `timer-complete:${done.id}`,
        timerId: done.id,
        label: done.label,
        kind: 'timer-complete',
        chime: true,
        spokenText,
        text: spokenText,
      });
    } else {
      nextTimers.push({
        ...timer,
        remainingSec: round(nextRemaining, 3),
        remainingMs: round(nextRemaining * 1000, 1),
        remainingSeconds: Math.ceil(nextRemaining),
        status: KITCHEN_TIMER_STATUS.RUNNING,
        completed: false,
      });
    }
  });

  return {
    timers: nextTimers,
    completed,
    alerts,
    announcements: alerts,
    chimes: alerts.map((alert) => ({ timerId: alert.timerId, chime: true })),
  };
}

/* ── 6. Markup builders ────────────────────────────────────────────────────── */

const TAB_LABELS = Object.freeze({
  fitness: '1 · BLE FTMS Cycling & Workout HUD',
  kitchen: '2 · Hands-Free Kitchen Companion',
});

function liveZonePill(zone, activeId, label) {
  const active = zone.id === activeId;
  return (
    `<span class="fld-zone-pill${active ? ' is-active' : ''}" style="--zone:${escapeHtml(zone.accent)}" ` +
      `title="${escapeHtml(label)}">` +
      `<b>Z${zone.number}</b><span>${escapeHtml(zone.name)}</span>` +
    `</span>`
  );
}

function hrZonesStripHtml(workout) {
  return HR_ZONE_ORDER.map((key) => liveZonePill(HR_ZONES[key], workout.hrZoneId, 'Heart-rate zone')).join('');
}

function powerZonesStripHtml(workout) {
  return POWER_ZONE_ORDER.map((key) => liveZonePill(POWER_ZONES[key], workout.powerZoneId, 'Power zone')).join('');
}

function presetButtonsHtml(activePresetId) {
  return WORKOUT_PRESET_ORDER.map((id) => {
    const preset = WORKOUT_PRESETS[id];
    const active = preset.id === activePresetId;
    return (
      `<button type="button" class="fld-preset${active ? ' is-active' : ''}" style="--preset:${escapeHtml(preset.accent)}" ` +
        `data-fld-action="set-preset" data-fld-preset="${escapeHtml(preset.id)}" aria-pressed="${active ? 'true' : 'false'}">` +
        `<span class="fld-preset-name">${escapeHtml(preset.label)}</span>` +
        `<span class="fld-preset-meta">${preset.ftpPercent}% FTP · ${preset.cadenceRpm} rpm</span>` +
      `</button>`
    );
  }).join('');
}

function coachHistoryHtml(workout) {
  const cues = Array.isArray(workout.voiceCues) ? workout.voiceCues.slice(-4).reverse() : [];
  if (!cues.length) {
    return '<li class="is-idle">NeuTTS coach waiting — press Play to start the BLE FTMS session.</li>';
  }
  return cues.map((cue) => `<li>${escapeHtml(cue.text || '')}</li>`).join('');
}

function fitnessPanelHtml(state) {
  const workout = state.workout;
  const hidden = state.tab === 'fitness' ? '' : ' hidden';
  const hrZone = workout.hrZone;
  const powerZone = workout.powerZone;
  const statusLabel = workout.playing ? 'LIVE · BLE FTMS 0x2AD2' : 'PAUSED · READY';
  const playLabel = workout.playing ? 'Pause' : 'Play';
  const coachLine = workout.lastCoachLine || 'Ready when you are — press Play for NeuTTS zone coaching.';
  return (
    `<section class="fld-panel" id="fld-panel-fitness" role="tabpanel" aria-labelledby="fld-tab-fitness" data-fld-panel="fitness"${hidden}>` +
      `<div class="fld-presets" role="group" aria-label="Interval presets">${presetButtonsHtml(workout.presetId)}</div>` +
      `<div class="fld-hud" data-fld-hud style="--fld-hr:${escapeHtml(hrZone.accent)};--fld-power:${escapeHtml(powerZone.accent)}">` +
        `<div class="fld-hud-clear" data-fld-clear-center aria-hidden="true"><span>CENTER 60% CLEAR · #000000</span></div>` +
        `<div class="fld-hud-corner fld-hud-tl">` +
          `<span class="fld-hud-tag">HR · BLE 0x2A37</span>` +
          `<div class="fld-hud-big"><span data-fld-live="bpm">${Math.round(workout.bpm)}</span><small>bpm</small></div>` +
          `<div class="fld-hud-zone"><i class="fld-zone-dot"></i><span data-fld-live="hrZoneLabel">${escapeHtml('Z' + hrZone.number + ' ' + hrZone.displayName)}</span></div>` +
          `<div class="fld-hud-sub"><span data-fld-live="hrPct">${hrZone.percentOfMax.toFixed(0)}%</span> of max <span data-fld-live="maxHrChip">${Math.round(workout.maxHr)}</span></div>` +
        `</div>` +
        `<div class="fld-hud-corner fld-hud-tr">` +
          `<span class="fld-hud-tag">POWER · FTMS</span>` +
          `<div class="fld-hud-big"><span data-fld-live="watts">${Math.round(workout.watts)}</span><small>W</small></div>` +
          `<div class="fld-hud-zone"><i class="fld-zone-dot"></i><span data-fld-live="powerZoneLabel">${escapeHtml('Z' + powerZone.number + ' ' + powerZone.displayName)}</span></div>` +
          `<div class="fld-hud-sub"><span data-fld-live="ftpPct">${powerZone.percentFtp.toFixed(0)}%</span> FTP · target <span data-fld-live="targetWatts">${Math.round(workout.targetWatts)}</span> W</div>` +
        `</div>` +
        `<div class="fld-hud-corner fld-hud-bl">` +
          `<span class="fld-hud-tag">SESSION · <span data-fld-live="statusLabel">${escapeHtml(statusLabel)}</span></span>` +
          `<div class="fld-hud-metrics">` +
            `<div><b data-fld-live="elapsed">${formatClock(workout.elapsedSec)}</b><span>time</span></div>` +
            `<div><b><span data-fld-live="speed">${workout.speedKmh.toFixed(1)}</span> km/h</b><span>speed</span></div>` +
            `<div><b><span data-fld-live="distance">${workout.distanceKm.toFixed(2)}</span> km</b><span>distance</span></div>` +
            `<div><b><span data-fld-live="cadence">${Math.round(workout.cadenceRpm)}</span> rpm</b><span>cadence</span></div>` +
            `<div><b><span data-fld-live="kcal">${workout.kcal.toFixed(0)}</span> kcal</b><span>energy</span></div>` +
          `</div>` +
        `</div>` +
        `<div class="fld-hud-corner fld-hud-br">` +
          `<span class="fld-hud-tag">NEUTTS COACH</span>` +
          `<p class="fld-hud-coach" data-fld-live="coachLine" aria-live="polite">${escapeHtml(coachLine)}</p>` +
          `<div class="fld-hud-sub">Preset · <span data-fld-live="presetLabel">${escapeHtml(workout.presetLabel)}</span></div>` +
        `</div>` +
      `</div>` +
      `<div class="fld-workout-controls">` +
        `<button type="button" class="fld-play-btn" data-fld-action="play-pause" aria-pressed="${workout.playing ? 'true' : 'false'}" data-fld-play-btn>${escapeHtml(playLabel)}</button>` +
        `<div class="fld-control">` +
          `<label class="fld-slider-label" for="fld-max-hr"><span>Max HR</span><output data-fld-live="maxHrOut">${Math.round(workout.maxHr)} bpm</output></label>` +
          `<input class="fld-range" id="fld-max-hr" type="range" min="${MAX_HR_RANGE.min}" max="${MAX_HR_RANGE.max}" step="${MAX_HR_RANGE.step}" value="${Math.round(workout.maxHr)}" data-fld-action="set-max-hr" data-fld-input="maxHr" aria-label="Maximum heart rate">` +
        `</div>` +
        `<div class="fld-control">` +
          `<label class="fld-slider-label" for="fld-ftp"><span>FTP</span><output data-fld-live="ftpOut">${Math.round(workout.ftp)} W</output></label>` +
          `<input class="fld-range" id="fld-ftp" type="range" min="${FTP_RANGE.min}" max="${FTP_RANGE.max}" step="${FTP_RANGE.step}" value="${Math.round(workout.ftp)}" data-fld-action="set-ftp" data-fld-input="ftp" aria-label="Functional threshold power">` +
        `</div>` +
      `</div>` +
      `<div class="fld-zone-strips">` +
        `<div class="fld-zone-strip" data-fld-hr-zone-strip><span class="fld-zone-strip-label">HR zones</span>${hrZonesStripHtml(workout)}</div>` +
        `<div class="fld-zone-strip" data-fld-power-zone-strip><span class="fld-zone-strip-label">Power zones</span>${powerZonesStripHtml(workout)}</div>` +
      `</div>` +
      `<div class="fld-coach-card">` +
        `<span class="fld-coach-tag">NeuTTS Mini 1 · Live coach caption ticker</span>` +
        `<ul class="fld-coach-history" data-fld-coach-history>${coachHistoryHtml(workout)}</ul>` +
      `</div>` +
    `</section>`
  );
}

function recipeButtonsHtml(activeRecipeId) {
  return RECIPES.map((recipe) => {
    const active = recipe.id === activeRecipeId;
    return (
      `<button type="button" class="fld-recipe-btn${active ? ' is-active' : ''}" data-fld-action="set-recipe" data-fld-recipe="${escapeHtml(recipe.id)}" aria-pressed="${active ? 'true' : 'false'}">` +
        `<span class="fld-recipe-btn-title">${escapeHtml(recipe.title)}</span>` +
        `<span class="fld-recipe-btn-meta">${recipe.servings} servings · ${recipe.prepMinutes + recipe.cookMinutes} min</span>` +
      `</button>`
    );
  }).join('');
}

function ingredientsListHtml(recipe, servings, unitSystem) {
  const lines = scaleIngredients(recipe, servings, unitSystem);
  return lines.map((line) => (
    `<li class="fld-ingredient${line.converted ? ' is-converted' : ''}">` +
      `<span class="fld-ingredient-qty">${escapeHtml(line.quantityText)}</span>` +
      `<span class="fld-ingredient-name">${escapeHtml(line.name)}${line.notes ? `<small>${escapeHtml(line.notes)}</small>` : ''}</span>` +
    `</li>`
  )).join('');
}

function stepVoicePillsHtml(recipe, step, unitSystem, stepIndex) {
  const canPrev = stepIndex > 0;
  const canNext = stepIndex < recipe.steps.length - 1;
  const timerPill = step && Number(step.suggestedTimerSeconds) > 0
    ? `<button type="button" class="fld-voice-pill fld-voice-pill-timer" data-fld-action="start-step-timer" data-fld-timer-seconds="${step.suggestedTimerSeconds}" data-fld-timer-label="${escapeHtml(step.timerLabel || 'Step ' + step.index)}" data-fld-step-index="${step.index}">Start ${escapeHtml(formatTimerPillDuration(step.suggestedTimerSeconds))} timer</button>`
    : '';
  return (
    `<div class="fld-voice-pills" role="group" aria-label="Hands-free voice pills">` +
      `<button type="button" class="fld-voice-pill" data-fld-action="prev-step"${canPrev ? '' : ' disabled'}>Previous step</button>` +
      `<button type="button" class="fld-voice-pill" data-fld-action="repeat-step">Repeat step</button>` +
      timerPill +
      `<button type="button" class="fld-voice-pill" data-fld-action="next-step"${canNext ? '' : ' disabled'}>Next step</button>` +
    `</div>`
  );
}

function stepCardHtml(recipe, stepIndex, unitSystem) {
  const steps = Array.isArray(recipe.steps) ? recipe.steps : [];
  const safeIndex = clamp(stepIndex, 0, Math.max(0, steps.length - 1));
  const step = steps[safeIndex];
  if (!step) return '<p class="fld-empty">No steps in this recipe.</p>';
  const temp = step.temperatureC !== null && step.temperatureC !== undefined
    ? `<span class="fld-step-chip">${escapeHtml(formatTemperature(step.temperatureC, unitSystem))}</span>`
    : '';
  const timerChip = Number(step.suggestedTimerSeconds) > 0
    ? `<span class="fld-step-chip">${escapeHtml(step.timerLabel || 'Timer')} · ${escapeHtml(formatClock(step.suggestedTimerSeconds))}</span>`
    : '';
  return (
    `<div class="fld-step-head">` +
      `<span class="fld-step-counter" data-fld-live="stepCounter">Step ${safeIndex + 1} of ${steps.length}</span>` +
      `<span class="fld-step-chips">${temp}${timerChip}</span>` +
    `</div>` +
    `<p class="fld-step-instruction" data-fld-live="stepInstruction">${escapeHtml(step.instruction)}</p>` +
    `<p class="fld-step-spoken" data-fld-live="stepSpoken">${escapeHtml(describeRecipeStep(step, unitSystem))}</p>` +
    stepVoicePillsHtml(recipe, step, unitSystem, safeIndex)
  );
}

function timersHtml(timers) {
  const list = Array.isArray(timers) ? timers.slice(0, RECIPE_MAX_TIMERS) : [];
  if (!list.length) {
    return '<p class="fld-empty">No active timers — tap a voice pill to start up to 4 parallel timers.</p>';
  }
  return list.map((timer) => {
    const status = timer.status || KITCHEN_TIMER_STATUS.RUNNING;
    const progress = Math.round(timerProgress(timer) * 100);
    const actionLabel = status === KITCHEN_TIMER_STATUS.COMPLETED
      ? 'Dismiss'
      : status === KITCHEN_TIMER_STATUS.PAUSED ? 'Resume' : 'Pause';
    return (
      `<div class="fld-timer-badge is-${escapeHtml(status)}" data-fld-timer="${escapeHtml(timer.id)}" data-fld-timer-status="${escapeHtml(status)}">` +
        `<div class="fld-timer-head">` +
          `<span class="fld-timer-label">${escapeHtml(timer.label)}</span>` +
          `<span class="fld-timer-clock" data-fld-live="timer:${escapeHtml(timer.id)}">${escapeHtml(formatClock(timer.remainingSec))}</span>` +
        `</div>` +
        `<div class="fld-timer-progress" aria-hidden="true"><i style="width:${progress}%"></i></div>` +
        `<div class="fld-timer-foot">` +
          `<span class="fld-timer-status">${escapeHtml(status)} · ${Math.round(timer.totalDurationSec)}s</span>` +
          `<button type="button" class="fld-timer-toggle" data-fld-action="toggle-timer" data-fld-timer-id="${escapeHtml(timer.id)}" data-fld-timer-label="${escapeHtml(timer.label)}" data-fld-timer-seconds="${timer.totalDurationSec}" data-fld-timer-status="${escapeHtml(status)}">${escapeHtml(actionLabel)}</button>` +
        `</div>` +
      `</div>`
    );
  }).join('');
}

function kitchenPanelHtml(state) {
  const kitchen = state.kitchen;
  const recipe = resolveRecipe(kitchen.recipeId) || RECIPES[0];
  const hidden = state.tab === 'kitchen' ? '' : ' hidden';
  const servings = clamp(kitchen.servings, 1, RECIPE_MAX_SERVINGS);
  const unitSystem = normalizeUnitSystem(kitchen.unitSystem);
  const stepIndex = clamp(kitchen.stepIndex, 0, Math.max(0, recipe.steps.length - 1));
  const systemLabel = unitSystemLabel(unitSystem);
  const alertText = kitchen.kitchenAlert || 'Hands-free — tap a voice pill or start a parallel timer.';
  return (
    `<section class="fld-panel" id="fld-panel-kitchen" role="tabpanel" aria-labelledby="fld-tab-kitchen" data-fld-panel="kitchen"${hidden}>` +
      `<div class="fld-recipes" role="group" aria-label="Curated recipes">${recipeButtonsHtml(recipe.id)}</div>` +
      `<div class="fld-recipe-head">` +
        `<div class="fld-recipe-title-wrap">` +
          `<h4 class="fld-recipe-title" data-fld-live="recipeTitle">${escapeHtml(recipe.title)}</h4>` +
          `<p class="fld-recipe-meta" data-fld-live="recipeMeta">${recipe.prepMinutes} min prep · ${recipe.cookMinutes} min cook · ${recipe.tags.map(escapeHtml).join(' · ')}</p>` +
        `</div>` +
        `<div class="fld-servings">` +
          `<button type="button" class="fld-round-btn" data-fld-action="servings-dec" aria-label="Decrease servings">−</button>` +
          `<div class="fld-servings-readout"><span>Serves</span><strong data-fld-live="servingsLabel">${servings}</strong></div>` +
          `<button type="button" class="fld-round-btn" data-fld-action="servings-inc" aria-label="Increase servings">+</button>` +
          `<input class="fld-range fld-range-servings" type="range" min="1" max="${RECIPE_MAX_SERVINGS}" step="1" value="${servings}" data-fld-action="set-servings" data-fld-input="servings" aria-label="Servings">` +
        `</div>` +
        `<div class="fld-unit-toggle" role="group" aria-label="Ingredient units">` +
          `<button type="button" class="fld-unit-btn${unitSystem === 'metric' ? ' is-active' : ''}" data-fld-action="set-units" data-fld-units="metric" aria-pressed="${unitSystem === 'metric' ? 'true' : 'false'}">Metric</button>` +
          `<button type="button" class="fld-unit-btn${unitSystem === 'us' ? ' is-active' : ''}" data-fld-action="set-units" data-fld-units="us" aria-pressed="${unitSystem === 'us' ? 'true' : 'false'}">US</button>` +
        `</div>` +
      `</div>` +
      `<div class="fld-kitchen-grid">` +
        `<div class="fld-card fld-ingredients-card">` +
          `<div class="fld-card-head"><h5>Ingredients</h5><span data-fld-live="unitSystemLabel">${escapeHtml(systemLabel)} · serves ${servings}</span></div>` +
          `<ul class="fld-ingredients" data-fld-ingredients>${ingredientsListHtml(recipe, servings, unitSystem)}</ul>` +
        `</div>` +
        `<div class="fld-card fld-step-card" data-fld-step>${stepCardHtml(recipe, stepIndex, unitSystem)}</div>` +
      `</div>` +
      `<div class="fld-timers-section">` +
        `<div class="fld-card-head"><h5>Parallel timers</h5><span><span data-fld-live="timerCount">${kitchen.timers.length}</span> / ${RECIPE_MAX_TIMERS}</span></div>` +
        `<div class="fld-timers" data-fld-timers>${timersHtml(kitchen.timers)}</div>` +
      `</div>` +
      `<div class="fld-kitchen-announce" data-fld-kitchen-announce aria-live="polite">` +
        `<span class="fld-chime-dot" aria-hidden="true"></span>` +
        `<span data-fld-live="kitchenAlert">${escapeHtml(alertText)}</span>` +
      `</div>` +
    `</section>`
  );
}

/**
 * Build the full demo markup for a state snapshot. Pure string builder so
 * tests and SSR can inspect it without a DOM.
 */
export function buildFitnessLifestyleMarkup(state = {}) {
  const source = state && typeof state === 'object' ? state : {};
  const tab = FITNESS_LIFESTYLE_TABS.includes(source.tab) ? source.tab : DEFAULT_FITNESS_LIFESTYLE_TAB;
  const workout = source.workout && typeof source.workout === 'object'
    ? source.workout
    : createWorkoutState(source.presetId || 'ENDURANCE_Z2');
  const kitchenSource = source.kitchen && typeof source.kitchen === 'object' ? source.kitchen : {};
  const recipe = resolveRecipe(kitchenSource.recipeId) || RECIPES[0];
  const kitchen = {
    recipeId: recipe.id,
    servings: clamp(Math.round(finiteNumber(kitchenSource.servings, recipe.servings)), 1, RECIPE_MAX_SERVINGS),
    unitSystem: normalizeUnitSystem(kitchenSource.unitSystem),
    stepIndex: clamp(Math.round(finiteNumber(kitchenSource.stepIndex, 0)), 0, Math.max(0, recipe.steps.length - 1)),
    timers: Array.isArray(kitchenSource.timers) ? kitchenSource.timers.slice(0, RECIPE_MAX_TIMERS) : [],
    kitchenAlert: typeof kitchenSource.kitchenAlert === 'string' ? kitchenSource.kitchenAlert : '',
    announcements: Array.isArray(kitchenSource.announcements) ? kitchenSource.announcements : [],
  };
  const normalized = { tab, workout, kitchen };
  const tabs = FITNESS_LIFESTYLE_TABS.map((id) => {
    const active = id === tab;
    return (
      `<button type="button" class="fld-tab${active ? ' is-active' : ''}" id="fld-tab-${id}" role="tab" aria-selected="${active ? 'true' : 'false'}" aria-controls="fld-panel-${id}" tabindex="${active ? '0' : '-1'}" data-fld-action="set-tab" data-fld-tab="${id}">${escapeHtml(TAB_LABELS[id])}</button>`
    );
  }).join('');

  return (
    `<div class="fld-lab" data-fld-root>` +
      `<div class="fld-top">` +
        `<div class="fld-top-copy">` +
          `<p class="fld-eyebrow">XREAL Aura · Everyday-Wear Spatial HUD · Wave 9 Flagships</p>` +
          `<h3 class="fld-title">Spatial Fitness HUD &amp; Hands-Free Kitchen Companion</h3>` +
          `<p class="fld-subtitle">BLE FTMS indoor cycling with additive-optics HR/power zones and a peripheral-safe top/bottom HUD — plus a 3-recipe kitchen companion with voice pills, serving scaling and 4 parallel timers.</p>` +
        `</div>` +
        `<div class="fld-spec-pill"><span>BLE HR 0x2A37</span><span>FTMS 0x2AD2</span><span>NeuTTS Mini 1</span><span>Center 60% clear</span><span>4 timers</span></div>` +
      `</div>` +
      `<div class="fld-tabs" role="tablist" aria-label="Fitness and kitchen tabs">${tabs}</div>` +
      fitnessPanelHtml(normalized) +
      kitchenPanelHtml(normalized) +
    `</div>`
  );
}

/* ── 7. Scoped stylesheet ──────────────────────────────────────────────────── */

export const FITNESS_LIFESTYLE_CSS = `
.fld-lab {
  --fld-bg: #07060b;
  --fld-panel: rgba(19, 16, 28, 0.78);
  --fld-card: rgba(24, 20, 35, 0.74);
  --fld-line: rgba(255, 255, 255, 0.09);
  --fld-line-strong: rgba(255, 255, 255, 0.16);
  --fld-crimson: #ff2e58;
  --fld-cyan: #6fe3ff;
  --fld-amber: #f5c451;
  --fld-mint: #7df5c4;
  --fld-violet: #a78bfa;
  --fld-text: #f5f2f8;
  --fld-muted: #a09aad;
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 20px;
  border-radius: 22px;
  border: 1px solid rgba(255, 46, 88, 0.24);
  background:
    radial-gradient(120% 90% at 8% 0%, rgba(255, 46, 88, 0.16), transparent 55%),
    radial-gradient(100% 80% at 100% 100%, rgba(111, 227, 255, 0.09), transparent 55%),
    linear-gradient(160deg, #0e0c15 0%, #07060a 70%);
  color: var(--fld-text);
  font-family: "Inter", "Segoe UI", system-ui, -apple-system, sans-serif;
  box-shadow: 0 26px 70px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.06);
  overflow: hidden;
  box-sizing: border-box;
}
.fld-lab *, .fld-lab *::before, .fld-lab *::after { box-sizing: border-box; }
.fld-top { display: flex; flex-wrap: wrap; justify-content: space-between; align-items: flex-start; gap: 14px; }
.fld-top-copy { max-width: 720px; }
.fld-eyebrow { margin: 0 0 6px; font-size: 11px; font-weight: 700; letter-spacing: 0.16em; text-transform: uppercase; color: var(--fld-crimson); }
.fld-title { margin: 0 0 6px; font-size: clamp(20px, 2.4vw, 28px); line-height: 1.15; letter-spacing: -0.02em; }
.fld-subtitle { margin: 0; font-size: 13px; line-height: 1.55; color: var(--fld-muted); }
.fld-spec-pill { display: flex; flex-wrap: wrap; gap: 6px; padding: 6px; border-radius: 12px; border: 1px solid var(--fld-line); background: rgba(255, 255, 255, 0.03); }
.fld-spec-pill span { padding: 5px 9px; border-radius: 8px; background: rgba(255, 46, 88, 0.12); border: 1px solid rgba(255, 46, 88, 0.24); font-size: 10.5px; font-weight: 700; letter-spacing: 0.04em; white-space: nowrap; }
.fld-tabs { display: flex; flex-wrap: wrap; gap: 8px; padding: 5px; border-radius: 14px; border: 1px solid var(--fld-line); background: rgba(5, 4, 10, 0.6); }
.fld-tab { flex: 1 1 240px; padding: 11px 14px; border-radius: 10px; border: 1px solid transparent; background: transparent; color: var(--fld-muted); font: inherit; font-size: 12.5px; font-weight: 700; text-align: left; cursor: pointer; transition: background 180ms ease, color 180ms ease, border-color 180ms ease, transform 180ms ease; }
.fld-tab:hover { color: var(--fld-text); background: rgba(255, 255, 255, 0.04); }
.fld-tab.is-active { color: #fff; border-color: rgba(255, 46, 88, 0.45); background: linear-gradient(135deg, rgba(255, 46, 88, 0.24), rgba(255, 46, 88, 0.08)); box-shadow: 0 8px 24px rgba(255, 46, 88, 0.16), inset 0 1px 0 rgba(255, 255, 255, 0.12); }
.fld-lab button:focus-visible, .fld-lab input:focus-visible { outline: 2px solid var(--fld-cyan); outline-offset: 2px; }
.fld-panel { display: flex; flex-direction: column; gap: 14px; min-width: 0; }
.fld-panel[hidden] { display: none; }

/* Fitness presets */
.fld-presets { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; }
.fld-preset { display: flex; flex-direction: column; gap: 4px; padding: 10px 12px; border-radius: 13px; border: 1px solid var(--fld-line); background: var(--fld-card); color: var(--fld-text); font: inherit; text-align: left; cursor: pointer; transition: border-color 180ms ease, transform 180ms ease, background 180ms ease, box-shadow 180ms ease; }
.fld-preset:hover { transform: translateY(-1px); border-color: var(--preset, var(--fld-crimson)); }
.fld-preset.is-active { border-color: var(--preset, var(--fld-crimson)); background: linear-gradient(160deg, color-mix(in srgb, var(--preset, #ff2e58) 22%, transparent), rgba(20, 16, 30, 0.86)); box-shadow: 0 10px 26px color-mix(in srgb, var(--preset, #ff2e58) 18%, transparent); }
.fld-preset-name { font-size: 12.5px; font-weight: 700; }
.fld-preset-meta { font-size: 10.5px; color: var(--fld-muted); }

/* Peripheral-safe HUD preview */
.fld-hud { position: relative; width: 100%; aspect-ratio: 16 / 9; min-height: 420px; border-radius: 18px; border: 1px solid var(--fld-line-strong); background: #000000; overflow: hidden; box-shadow: inset 0 0 60px rgba(0, 0, 0, 0.9), 0 18px 44px rgba(0, 0, 0, 0.5); }
.fld-hud-clear { position: absolute; left: 0; right: 0; top: 20%; height: 60%; background: #000000; z-index: 5; display: grid; place-items: center; pointer-events: none; }
.fld-hud-clear span { font-size: 9px; font-weight: 700; letter-spacing: 0.22em; color: rgba(255, 255, 255, 0.16); text-transform: uppercase; }
.fld-hud-corner { position: absolute; z-index: 2; display: flex; flex-direction: column; gap: 2px; padding: 7px 9px; border-radius: 12px; border: 1px solid rgba(255, 255, 255, 0.10); background: rgba(8, 6, 14, 0.62); backdrop-filter: blur(6px); max-width: 29%; max-height: calc(20% - 12px); overflow: hidden; }
.fld-hud-tl { top: 6px; left: 6px; border-left: 2px solid var(--fld-hr, var(--fld-crimson)); box-shadow: 0 0 28px color-mix(in srgb, var(--fld-hr, #ff2e58) 26%, transparent); }
.fld-hud-tr { top: 6px; right: 6px; text-align: right; align-items: flex-end; border-right: 2px solid var(--fld-power, var(--fld-amber)); box-shadow: 0 0 28px color-mix(in srgb, var(--fld-power, #f5c451) 26%, transparent); }
.fld-hud-bl { bottom: 6px; left: 6px; }
.fld-hud-br { bottom: 6px; right: 6px; text-align: right; align-items: flex-end; max-width: 34%; }
.fld-hud-tag { font-size: 8.5px; font-weight: 700; letter-spacing: 0.14em; text-transform: uppercase; color: var(--fld-muted); }
.fld-hud-big { display: flex; align-items: baseline; gap: 5px; font-variant-numeric: tabular-nums; }
.fld-hud-big span { font-size: clamp(20px, 2.6vw, 32px); font-weight: 800; line-height: 1; letter-spacing: -0.03em; }
.fld-hud-big small { font-size: 10px; font-weight: 700; color: var(--fld-muted); }
.fld-hud-zone { display: flex; align-items: center; gap: 5px; font-size: 10.5px; font-weight: 700; }
.fld-hud-tr .fld-hud-zone { flex-direction: row-reverse; }
.fld-zone-dot { width: 7px; height: 7px; border-radius: 50%; background: currentColor; box-shadow: 0 0 10px currentColor; }
.fld-hud-tl .fld-hud-zone { color: var(--fld-hr, var(--fld-crimson)); }
.fld-hud-tr .fld-hud-zone { color: var(--fld-power, var(--fld-amber)); }
.fld-hud-sub { font-size: 9.5px; color: var(--fld-muted); font-variant-numeric: tabular-nums; }
.fld-hud-metrics { display: flex; flex-wrap: wrap; gap: 10px 12px; }
.fld-hud-metrics div { display: flex; flex-direction: column; gap: 1px; }
.fld-hud-metrics b { font-size: 10.5px; font-weight: 700; font-variant-numeric: tabular-nums; }
.fld-hud-metrics span { font-size: 8px; letter-spacing: 0.08em; text-transform: uppercase; color: var(--fld-muted); }
.fld-hud-coach { margin: 0; font-size: 10px; line-height: 1.35; color: var(--fld-text); max-width: 250px; }

/* Workout controls */
.fld-workout-controls { display: grid; grid-template-columns: auto minmax(0, 1fr) minmax(0, 1fr); gap: 12px; align-items: end; padding: 12px; border-radius: 14px; border: 1px solid var(--fld-line); background: rgba(5, 4, 10, 0.55); }
.fld-play-btn { min-width: 104px; padding: 12px 18px; border-radius: 11px; border: 1px solid rgba(255, 46, 88, 0.55); background: linear-gradient(135deg, rgba(255, 46, 88, 0.85), rgba(255, 46, 88, 0.55)); color: #fff; font: inherit; font-size: 13px; font-weight: 800; letter-spacing: 0.03em; cursor: pointer; box-shadow: 0 10px 24px rgba(255, 46, 88, 0.24); transition: transform 160ms ease, filter 160ms ease; }
.fld-play-btn:hover { transform: translateY(-1px); filter: brightness(1.08); }
.fld-play-btn[aria-pressed="true"] { background: linear-gradient(135deg, rgba(111, 227, 255, 0.32), rgba(111, 227, 255, 0.12)); border-color: rgba(111, 227, 255, 0.55); box-shadow: 0 10px 24px rgba(111, 227, 255, 0.14); }
.fld-control { display: flex; flex-direction: column; gap: 5px; min-width: 0; }
.fld-slider-label { display: flex; justify-content: space-between; gap: 8px; font-size: 10.5px; font-weight: 700; color: var(--fld-muted); text-transform: uppercase; letter-spacing: 0.08em; }
.fld-slider-label output { color: var(--fld-text); text-transform: none; letter-spacing: 0; font-variant-numeric: tabular-nums; }
.fld-range { width: 100%; accent-color: var(--fld-crimson); cursor: pointer; }
.fld-zone-strips { display: flex; flex-direction: column; gap: 8px; }
.fld-zone-strip { display: flex; flex-wrap: wrap; align-items: center; gap: 5px; padding: 8px 10px; border-radius: 12px; border: 1px solid var(--fld-line); background: rgba(5, 4, 10, 0.42); }
.fld-zone-strip-label { font-size: 9.5px; font-weight: 700; letter-spacing: 0.1em; text-transform: uppercase; color: var(--fld-muted); margin-right: 4px; }
.fld-zone-pill { display: inline-flex; align-items: center; gap: 4px; padding: 3px 7px; border-radius: 99px; border: 1px solid rgba(255, 255, 255, 0.10); font-size: 9px; color: var(--fld-muted); }
.fld-zone-pill b { color: var(--zone); }
.fld-zone-pill.is-active { color: #fff; border-color: var(--zone); background: color-mix(in srgb, var(--zone) 22%, transparent); box-shadow: 0 0 16px color-mix(in srgb, var(--zone) 35%, transparent); }
.fld-coach-card { padding: 12px 14px; border-radius: 14px; border: 1px solid var(--fld-line); background: var(--fld-card); }
.fld-coach-tag { display: block; margin-bottom: 7px; font-size: 9.5px; font-weight: 700; letter-spacing: 0.14em; text-transform: uppercase; color: var(--fld-cyan); }
.fld-coach-history { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 4px; font-size: 11.5px; line-height: 1.4; color: var(--fld-text); }
.fld-coach-history li { padding-left: 12px; position: relative; }
.fld-coach-history li::before { content: ""; position: absolute; left: 0; top: 6px; width: 5px; height: 5px; border-radius: 50%; background: var(--fld-cyan); box-shadow: 0 0 8px var(--fld-cyan); }
.fld-coach-history li.is-idle { color: var(--fld-muted); }
.fld-coach-history li.is-idle::before { background: var(--fld-muted); box-shadow: none; }

/* Kitchen */
.fld-recipes { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.fld-recipe-btn { display: flex; flex-direction: column; gap: 4px; padding: 11px 12px; border-radius: 13px; border: 1px solid var(--fld-line); background: var(--fld-card); color: var(--fld-text); font: inherit; text-align: left; cursor: pointer; transition: border-color 180ms ease, background 180ms ease, transform 180ms ease; }
.fld-recipe-btn:hover { transform: translateY(-1px); border-color: rgba(125, 245, 196, 0.45); }
.fld-recipe-btn.is-active { border-color: rgba(125, 245, 196, 0.7); background: linear-gradient(160deg, rgba(125, 245, 196, 0.18), rgba(20, 16, 30, 0.86)); box-shadow: 0 10px 26px rgba(125, 245, 196, 0.12); }
.fld-recipe-btn-title { font-size: 12.5px; font-weight: 700; }
.fld-recipe-btn-meta { font-size: 10.5px; color: var(--fld-muted); }
.fld-recipe-head { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; justify-content: space-between; padding: 12px 14px; border-radius: 14px; border: 1px solid var(--fld-line); background: rgba(5, 4, 10, 0.5); }
.fld-recipe-title { margin: 0 0 3px; font-size: 16px; font-weight: 800; }
.fld-recipe-meta { margin: 0; font-size: 11px; color: var(--fld-muted); }
.fld-servings { display: flex; align-items: center; gap: 7px; }
.fld-round-btn { width: 30px; height: 30px; border-radius: 50%; border: 1px solid var(--fld-line-strong); background: rgba(255, 255, 255, 0.06); color: var(--fld-text); font: inherit; font-size: 16px; line-height: 1; cursor: pointer; }
.fld-round-btn:hover { border-color: var(--fld-mint); }
.fld-servings-readout { display: flex; flex-direction: column; align-items: center; min-width: 48px; font-size: 9px; text-transform: uppercase; letter-spacing: 0.08em; color: var(--fld-muted); }
.fld-servings-readout strong { font-size: 16px; color: var(--fld-text); font-variant-numeric: tabular-nums; }
.fld-range-servings { width: 92px; accent-color: var(--fld-mint); }
.fld-unit-toggle { display: flex; gap: 3px; padding: 3px; border-radius: 10px; border: 1px solid var(--fld-line); background: rgba(5, 4, 10, 0.6); }
.fld-unit-btn { padding: 6px 12px; border-radius: 7px; border: 1px solid transparent; background: transparent; color: var(--fld-muted); font: inherit; font-size: 11px; font-weight: 700; cursor: pointer; }
.fld-unit-btn.is-active { color: #fff; border-color: rgba(125, 245, 196, 0.45); background: rgba(125, 245, 196, 0.18); }
.fld-kitchen-grid { display: grid; grid-template-columns: minmax(0, 1.05fr) minmax(0, 1fr); gap: 12px; }
.fld-card { padding: 14px; border-radius: 15px; border: 1px solid var(--fld-line); background: var(--fld-card); min-width: 0; }
.fld-card-head { display: flex; justify-content: space-between; align-items: baseline; gap: 8px; margin-bottom: 9px; font-size: 10px; color: var(--fld-muted); text-transform: uppercase; letter-spacing: 0.08em; }
.fld-card-head h5 { margin: 0; font-size: 11px; font-weight: 700; letter-spacing: 0.1em; color: var(--fld-text); }
.fld-ingredients { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 6px; }
.fld-ingredient { display: flex; gap: 10px; align-items: baseline; padding-bottom: 5px; border-bottom: 1px dashed rgba(255, 255, 255, 0.07); font-size: 12px; }
.fld-ingredient:last-child { border-bottom: 0; padding-bottom: 0; }
.fld-ingredient-qty { flex: 0 0 92px; font-weight: 700; color: var(--fld-mint); font-variant-numeric: tabular-nums; }
.fld-ingredient-name { color: var(--fld-text); }
.fld-ingredient-name small { display: block; font-size: 10px; color: var(--fld-muted); }
.fld-step-head { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px; align-items: center; margin-bottom: 8px; }
.fld-step-counter { font-size: 10px; font-weight: 700; text-transform: uppercase; letter-spacing: 0.1em; color: var(--fld-amber); }
.fld-step-chips { display: flex; flex-wrap: wrap; gap: 5px; }
.fld-step-chip { padding: 3px 7px; border-radius: 99px; border: 1px solid rgba(245, 196, 81, 0.35); background: rgba(245, 196, 81, 0.1); font-size: 9.5px; font-weight: 700; color: #ffe2a3; }
.fld-step-instruction { margin: 0 0 8px; font-size: 13px; line-height: 1.5; font-weight: 600; }
.fld-step-spoken { margin: 0 0 12px; font-size: 10.5px; line-height: 1.45; color: var(--fld-muted); font-style: italic; }
.fld-voice-pills { display: flex; flex-wrap: wrap; gap: 7px; }
.fld-voice-pill { padding: 8px 11px; border-radius: 99px; border: 1px solid var(--fld-line-strong); background: rgba(255, 255, 255, 0.05); color: var(--fld-text); font: inherit; font-size: 11px; font-weight: 700; cursor: pointer; transition: border-color 160ms ease, background 160ms ease, transform 160ms ease; }
.fld-voice-pill:hover:not(:disabled) { transform: translateY(-1px); border-color: var(--fld-cyan); background: rgba(111, 227, 255, 0.1); }
.fld-voice-pill-timer { border-color: rgba(245, 196, 81, 0.5); background: rgba(245, 196, 81, 0.14); color: #ffe2a3; }
.fld-voice-pill:disabled { opacity: 0.35; cursor: not-allowed; }
.fld-timers-section { padding: 14px; border-radius: 15px; border: 1px solid var(--fld-line); background: rgba(5, 4, 10, 0.45); }
.fld-timers { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; }
.fld-timer-badge { display: flex; flex-direction: column; gap: 7px; padding: 10px; border-radius: 12px; border: 1px solid var(--fld-line-strong); background: var(--fld-card); }
.fld-timer-badge.is-completed { border-color: rgba(255, 46, 88, 0.65); background: linear-gradient(160deg, rgba(255, 46, 88, 0.22), rgba(20, 16, 30, 0.86)); animation: fld-chime 900ms ease-in-out 2; }
.fld-timer-badge.is-paused { opacity: 0.72; }
.fld-timer-head { display: flex; justify-content: space-between; align-items: baseline; gap: 6px; }
.fld-timer-label { font-size: 10.5px; font-weight: 700; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.fld-timer-clock { font-size: 15px; font-weight: 800; font-variant-numeric: tabular-nums; }
.fld-timer-progress { height: 4px; border-radius: 99px; background: rgba(255, 255, 255, 0.1); overflow: hidden; }
.fld-timer-progress i { display: block; height: 100%; border-radius: 99px; background: linear-gradient(90deg, var(--fld-cyan), var(--fld-mint)); transition: width 240ms linear; }
.fld-timer-badge.is-completed .fld-timer-progress i { background: var(--fld-crimson); }
.fld-timer-foot { display: flex; justify-content: space-between; align-items: center; gap: 6px; }
.fld-timer-status { font-size: 9px; text-transform: uppercase; letter-spacing: 0.06em; color: var(--fld-muted); }
.fld-timer-toggle { padding: 4px 8px; border-radius: 8px; border: 1px solid var(--fld-line-strong); background: rgba(255, 255, 255, 0.06); color: var(--fld-text); font: inherit; font-size: 9.5px; font-weight: 700; cursor: pointer; }
.fld-timer-toggle:hover { border-color: var(--fld-cyan); }
.fld-kitchen-announce { display: flex; align-items: center; gap: 8px; padding: 10px 12px; border-radius: 12px; border: 1px solid rgba(111, 227, 255, 0.24); background: rgba(111, 227, 255, 0.07); font-size: 11.5px; color: var(--fld-text); }
.fld-chime-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--fld-mint); box-shadow: 0 0 12px var(--fld-mint); flex: none; }
.fld-empty { margin: 0; font-size: 11px; color: var(--fld-muted); }
@keyframes fld-chime {
  0%, 100% { box-shadow: 0 0 0 rgba(255, 46, 88, 0); }
  50% { box-shadow: 0 0 26px rgba(255, 46, 88, 0.45); }
}
@media (max-width: 760px) {
  .fld-presets { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .fld-recipes { grid-template-columns: 1fr; }
  .fld-kitchen-grid { grid-template-columns: 1fr; }
  .fld-timers { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .fld-workout-controls { grid-template-columns: 1fr; }
}
@media (prefers-reduced-motion: reduce) {
  .fld-lab *, .fld-lab *::before, .fld-lab *::after { animation-duration: 0.001ms !important; transition-duration: 0.001ms !important; }
}
`;

/** Inject the scoped stylesheet once per document. Safe no-op without a DOM. */
export function ensureFitnessLifestyleStyles(doc, fallbackParent) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(FITNESS_LIFESTYLE_STYLE_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = FITNESS_LIFESTYLE_STYLE_ID;
    style.setAttribute?.('data-fld-styles', '');
    style.textContent = FITNESS_LIFESTYLE_CSS;
    const scope = doc.head || doc.documentElement || fallbackParent || doc.body;
    if (scope && typeof scope.appendChild === 'function') scope.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

/* ── 8. Live text / syncing helpers ────────────────────────────────────────── */

function workoutStatusText(workout) {
  return workout.playing ? 'LIVE · BLE FTMS 0x2AD2' : 'PAUSED · READY';
}

function liveText(state, key) {
  if (key.startsWith('timer:')) {
    const id = key.slice(6);
    const timer = state.kitchen.timers.find((t) => t.id === id);
    return timer ? formatClock(timer.remainingSec) : '0:00';
  }
  if (Object.hasOwn({
    presetLabel: 1, statusLabel: 1, bpm: 1, hrZoneLabel: 1, hrPct: 1, maxHrChip: 1,
    watts: 1, powerZoneLabel: 1, ftpPct: 1, targetWatts: 1, elapsed: 1, speed: 1,
    distance: 1, cadence: 1, kcal: 1, coachLine: 1, maxHrOut: 1, ftpOut: 1,
  }, key)) {
    const w = state.workout;
    switch (key) {
      case 'presetLabel': return w.presetLabel || '';
      case 'statusLabel': return workoutStatusText(w);
      case 'bpm': return String(Math.round(w.bpm));
      case 'hrZoneLabel': return `Z${w.hrZone.number} ${w.hrZone.displayName}`;
      case 'hrPct': return `${Math.round(w.percentOfMax)}%`;
      case 'maxHrChip': return String(Math.round(w.maxHr));
      case 'watts': return String(Math.round(w.watts));
      case 'powerZoneLabel': return `Z${w.powerZone.number} ${w.powerZone.displayName}`;
      case 'ftpPct': return `${Math.round(w.percentFtp)}%`;
      case 'targetWatts': return String(Math.round(w.targetWatts));
      case 'elapsed': return formatClock(w.elapsedSec);
      case 'speed': return w.speedKmh.toFixed(1);
      case 'distance': return w.distanceKm.toFixed(2);
      case 'cadence': return String(Math.round(w.cadenceRpm));
      case 'kcal': return w.kcal.toFixed(0);
      case 'coachLine': return w.lastCoachLine || 'Ready when you are — press Play for NeuTTS zone coaching.';
      case 'maxHrOut': return `${Math.round(w.maxHr)} bpm`;
      case 'ftpOut': return `${Math.round(w.ftp)} W`;
      default: return '';
    }
  }
  const recipe = resolveRecipe(state.kitchen.recipeId) || RECIPES[0];
  const kitchen = state.kitchen;
  const servings = clamp(kitchen.servings, 1, RECIPE_MAX_SERVINGS);
  const system = normalizeUnitSystem(kitchen.unitSystem);
  const stepIndex = clamp(kitchen.stepIndex, 0, Math.max(0, recipe.steps.length - 1));
  const step = recipe.steps[stepIndex];
  switch (key) {
    case 'recipeTitle': return recipe.title;
    case 'recipeMeta': return `${recipe.prepMinutes} min prep · ${recipe.cookMinutes} min cook · ${recipe.tags.join(' · ')}`;
    case 'servingsLabel': return String(servings);
    case 'unitSystemLabel': return `${unitSystemLabel(system)} · serves ${servings}`;
    case 'stepCounter': return `Step ${stepIndex + 1} of ${recipe.steps.length}`;
    case 'stepInstruction': return step ? step.instruction : '';
    case 'stepSpoken': return step ? describeRecipeStep(step, system) : '';
    case 'kitchenAlert': return kitchen.kitchenAlert || 'Hands-free — tap a voice pill or start a parallel timer.';
    case 'timerCount': return String(kitchen.timers.length);
    default: return '';
  }
}

/* ── 9. Mount / controller ─────────────────────────────────────────────────── */

const mountedInstances = new WeakMap();

function attr(el, name) {
  if (!el || typeof el.getAttribute !== 'function') return null;
  try { return el.getAttribute(name); } catch { return null; }
}

function setAttr(el, name, value) {
  if (!el || typeof el.setAttribute !== 'function') return;
  try { el.setAttribute(name, String(value)); } catch { /* ignore */ }
}

function setClassName(el, value) {
  if (!el) return;
  try {
    if ('className' in el || typeof el.className === 'string') {
      el.className = value;
      return;
    }
  } catch { /* fall through */ }
  setAttr(el, 'class', value);
}

function normalizeTab(tab) {
  if (FITNESS_LIFESTYLE_TABS.includes(tab)) return tab;
  const key = normalizeKey(tab);
  if (['fitness', 'workout', 'cycling', 'fitness-hud', 'workout-hud', 'cycling-hud'].includes(key)) return 'fitness';
  if (['kitchen', 'recipe', 'recipes', 'cooking', 'kitchen-companion'].includes(key)) return 'kitchen';
  return null;
}

function slugTimerId(label) {
  const slug = normalizeKey(label).replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
  return slug ? `timer-${slug}` : 'timer';
}

function cloneTimer(timer) {
  return timer && typeof timer === 'object' ? { ...timer } : null;
}

function cloneTimers(timers) {
  return Array.isArray(timers) ? timers.map(cloneTimer).filter(Boolean) : [];
}

function cloneWorkout(workout) {
  return {
    ...workout,
    hrZone: workout.hrZone ? { ...workout.hrZone, glow: workout.hrZone.glow ? { ...workout.hrZone.glow } : undefined } : null,
    powerZone: workout.powerZone ? { ...workout.powerZone, glow: workout.powerZone.glow ? { ...workout.powerZone.glow } : undefined } : null,
    voiceCues: cloneCues(workout.voiceCues),
    lastVoiceCue: cloneCue(workout.lastVoiceCue),
  };
}

/**
 * Mount the Fitness HUD & Kitchen Companion demo into `containerEl` (an
 * element or CSS selector).
 *
 * @param {Element|string} containerEl
 * @param {{ tab?: string, presetId?: string, recipeId?: string, servings?: number,
 *           unitSystem?: string, maxHr?: number, ftp?: number, autoPlay?: boolean,
 *           autoTick?: boolean, tickIntervalMs?: number, window?: Window }} [options]
 * @returns {object|null} controller `{ setTab, setWorkoutPreset, setRecipe,
 *   setServings, toggleTimer, getState, destroy, ... }` or null when no DOM
 *   target is available.
 */
export function mountFitnessLifestyleDemo(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    try { target = document.querySelector(containerEl); } catch { target = null; }
  }
  if (!target || typeof target !== 'object') return null;
  if (!('innerHTML' in target) && typeof target.appendChild !== 'function') return null;

  const opts = options && typeof options === 'object' ? options : {};
  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const previous = mountedInstances.get(target);
  if (previous && typeof previous.destroy === 'function') {
    try { previous.destroy(); } catch { /* ignore stale instance teardown */ }
  }

  const win = opts.window
    || (doc.defaultView && typeof doc.defaultView === 'object' ? doc.defaultView : null)
    || (typeof window !== 'undefined' ? window : null);

  ensureFitnessLifestyleStyles(doc, target);

  const initialTab = normalizeTab(opts.tab) || DEFAULT_FITNESS_LIFESTYLE_TAB;
  const initialPreset = resolveWorkoutPreset(opts.presetId || opts.preset) || WORKOUT_PRESETS.ENDURANCE_Z2;
  const initialRecipe = resolveRecipe(opts.recipeId || opts.recipe) || RECIPES[0];
  const initialServings = clamp(
    Math.round(finiteNumber(opts.servings, initialRecipe.servings)),
    1,
    RECIPE_MAX_SERVINGS,
  );

  const state = {
    tab: initialTab,
    workout: createWorkoutState(initialPreset.id, {
      maxHr: opts.maxHr,
      ftp: opts.ftp,
      playing: Boolean(opts.autoPlay),
    }),
    kitchen: {
      recipeId: initialRecipe.id,
      servings: initialServings,
      unitSystem: normalizeUnitSystem(opts.unitSystem),
      stepIndex: 0,
      timers: [],
      kitchenAlert: '',
      announcements: [],
      nextTimerId: 1,
    },
  };

  let destroyed = false;
  const disposers = [];

  function listen(el, type, handler, listenerOpts) {
    if (!el || typeof el.addEventListener !== 'function') return;
    try {
      el.addEventListener(type, handler, listenerOpts);
      disposers.push(() => {
        try { el.removeEventListener?.(type, handler, listenerOpts); } catch { /* ignore */ }
      });
    } catch { /* ignore */ }
  }

  const q = (sel) => {
    if (typeof target.querySelector !== 'function') return null;
    try { return target.querySelector(sel); } catch { return null; }
  };
  const qa = (sel) => {
    if (typeof target.querySelectorAll !== 'function') return [];
    try { return Array.from(target.querySelectorAll(sel)); } catch { return []; }
  };
  const childQuery = (el, sel) => {
    if (!el || typeof el.querySelector !== 'function') return null;
    try { return el.querySelector(sel); } catch { return null; }
  };

  function currentRecipe() {
    return resolveRecipe(state.kitchen.recipeId) || RECIPES[0];
  }

  function findTimerIndex(query) {
    const key = normalizeKey(query);
    if (!key) return -1;
    const timers = state.kitchen.timers;
    const byId = timers.findIndex((timer) => normalizeKey(timer.id) === key);
    if (byId >= 0) return byId;
    const byLabel = timers.findIndex((timer) => normalizeKey(timer.label) === key);
    if (byLabel >= 0) return byLabel;
    return timers.findIndex((timer) => {
      const label = normalizeKey(timer.label);
      return label.includes(key) || key.includes(label);
    });
  }

  function snapshot() {
    const recipe = currentRecipe();
    const unitSystem = normalizeUnitSystem(state.kitchen.unitSystem);
    const timers = cloneTimers(state.kitchen.timers);
    const ingredients = scaleIngredients(recipe, state.kitchen.servings, unitSystem);
    const stepIndex = clamp(state.kitchen.stepIndex, 0, Math.max(0, recipe.steps.length - 1));
    const kitchen = {
      recipeId: recipe.id,
      recipe: { ...recipe, tags: [...recipe.tags] },
      servings: state.kitchen.servings,
      unitSystem,
      unitSystemLabel: unitSystemLabel(unitSystem),
      stepIndex,
      currentStep: recipe.steps[stepIndex] ? { ...recipe.steps[stepIndex] } : null,
      ingredients,
      timers,
      activeTimerCount: timers.filter((timer) => timer.status !== KITCHEN_TIMER_STATUS.COMPLETED).length,
      kitchenAlert: state.kitchen.kitchenAlert,
      announcements: state.kitchen.announcements.map((a) => ({ ...a })),
    };
    return {
      tab: state.tab,
      workout: cloneWorkout(state.workout),
      kitchen,
      // Convenience top-level mirrors for lightweight inspection.
      recipeId: recipe.id,
      recipe: kitchen.recipe,
      servings: kitchen.servings,
      unitSystem: kitchen.unitSystem,
      stepIndex: kitchen.stepIndex,
      timers: cloneTimers(timers),
      ingredients: ingredients.map((line) => ({ ...line })),
      workoutPreset: state.workout.presetId,
      playing: state.workout.playing,
      destroyed,
    };
  }

  /* ── In-place syncing ──────────────────────────────────────────────── */

  function syncValues() {
    if (destroyed) return;
    const active = doc.activeElement || null;
    const workout = state.workout;
    const recipe = currentRecipe();
    const kitchen = state.kitchen;
    const unitSystem = normalizeUnitSystem(kitchen.unitSystem);
    const servings = clamp(kitchen.servings, 1, RECIPE_MAX_SERVINGS);
    const stepIndex = clamp(kitchen.stepIndex, 0, Math.max(0, recipe.steps.length - 1));

    for (const el of qa('[data-fld-tab]')) {
      const activeTab = attr(el, 'data-fld-tab') === state.tab;
      setClassName(el, `fld-tab${activeTab ? ' is-active' : ''}`);
      setAttr(el, 'aria-selected', activeTab ? 'true' : 'false');
      setAttr(el, 'tabindex', activeTab ? '0' : '-1');
    }
    for (const el of qa('[data-fld-panel]')) {
      const isActive = attr(el, 'data-fld-panel') === state.tab;
      try { el.hidden = !isActive; } catch { /* ignore */ }
      if (isActive) el.removeAttribute?.('hidden');
      else setAttr(el, 'hidden', '');
    }
    for (const el of qa('[data-fld-live]')) {
      const key = attr(el, 'data-fld-live') || '';
      el.textContent = liveText(state, key);
    }
    for (const el of qa('[data-fld-preset]')) {
      const activePreset = attr(el, 'data-fld-preset') === workout.presetId;
      setClassName(el, `fld-preset${activePreset ? ' is-active' : ''}`);
      setAttr(el, 'aria-pressed', activePreset ? 'true' : 'false');
    }
    for (const el of qa('[data-fld-recipe]')) {
      const activeRecipe = attr(el, 'data-fld-recipe') === recipe.id;
      setClassName(el, `fld-recipe-btn${activeRecipe ? ' is-active' : ''}`);
      setAttr(el, 'aria-pressed', activeRecipe ? 'true' : 'false');
    }
    for (const el of qa('[data-fld-units]')) {
      const activeUnits = attr(el, 'data-fld-units') === unitSystem;
      setClassName(el, `fld-unit-btn${activeUnits ? ' is-active' : ''}`);
      setAttr(el, 'aria-pressed', activeUnits ? 'true' : 'false');
    }
    const playBtn = q('[data-fld-play-btn]');
    if (playBtn) {
      playBtn.textContent = workout.playing ? 'Pause' : 'Play';
      setAttr(playBtn, 'aria-pressed', workout.playing ? 'true' : 'false');
    }
    const hud = q('[data-fld-hud]');
    if (hud && hud.style && typeof hud.style === 'object') {
      hud.style.setProperty?.('--fld-hr', workout.hrZone.accent);
      hud.style.setProperty?.('--fld-power', workout.powerZone.accent);
    }
    for (const el of qa('[data-fld-hr-zone-strip]')) el.innerHTML = `<span class="fld-zone-strip-label">HR zones</span>${hrZonesStripHtml(workout)}`;
    for (const el of qa('[data-fld-power-zone-strip]')) el.innerHTML = `<span class="fld-zone-strip-label">Power zones</span>${powerZonesStripHtml(workout)}`;
    for (const el of qa('[data-fld-coach-history]')) el.innerHTML = coachHistoryHtml(workout);
    for (const el of qa('[data-fld-ingredients]')) el.innerHTML = ingredientsListHtml(recipe, servings, unitSystem);
    for (const el of qa('[data-fld-step]')) el.innerHTML = stepCardHtml(recipe, stepIndex, unitSystem);
    for (const el of qa('[data-fld-timers]')) el.innerHTML = timersHtml(kitchen.timers);
    for (const el of qa('[data-fld-input]')) {
      const key = attr(el, 'data-fld-input') || '';
      if (active === el) continue;
      if (!('value' in el)) continue;
      if (key === 'maxHr') el.value = String(Math.round(workout.maxHr));
      else if (key === 'ftp') el.value = String(Math.round(workout.ftp));
      else if (key === 'servings') el.value = String(servings);
    }
    const timerBadges = qa('[data-fld-timer]');
    if (timerBadges.length) {
      for (const el of timerBadges) {
        const id = attr(el, 'data-fld-timer');
        const timer = kitchen.timers.find((item) => item.id === id);
        if (!timer) continue;
        setClassName(el, `fld-timer-badge is-${timer.status}`);
        setAttr(el, 'data-fld-timer-status', timer.status);
        const clockEl = childQuery(el, '[data-fld-live^="timer:"]');
        if (clockEl) clockEl.textContent = formatClock(timer.remainingSec);
        const barEl = childQuery(el, '.fld-timer-progress i');
        if (barEl && barEl.style) barEl.style.width = `${Math.round(timerProgress(timer) * 100)}%`;
      }
    }
  }

  /* ── Structural render ─────────────────────────────────────────────── */

  function render() {
    if (destroyed) return false;
    const markup = buildFitnessLifestyleMarkup({
      tab: state.tab,
      workout: state.workout,
      kitchen: state.kitchen,
    });
    if ('innerHTML' in target) target.innerHTML = markup;
    syncValues();
    return true;
  }

  function refreshLiveOrRender() {
    if (qa('[data-fld-live]').length > 0) syncValues();
    else render();
  }

  /* ── Actions ───────────────────────────────────────────────────────── */

  function setTab(tab) {
    if (destroyed) return null;
    const normalized = normalizeTab(tab);
    if (!normalized) return null;
    state.tab = normalized;
    render();
    return normalized;
  }

  function setWorkoutPreset(presetId) {
    if (destroyed) return null;
    const preset = resolveWorkoutPreset(presetId);
    if (!preset) return null;
    const wasPlaying = state.workout.playing;
    state.workout = createWorkoutState(preset.id, {
      maxHr: state.workout.maxHr,
      ftp: state.workout.ftp,
      playing: wasPlaying,
      bpm: state.workout.bpm,
    });
    state.workout.lastCoachLine = `${preset.label} loaded — ${preset.description}.`;
    render();
    return preset.id;
  }

  function setRecipe(recipeId) {
    if (destroyed) return null;
    const recipe = resolveRecipe(recipeId);
    if (!recipe) return null;
    state.kitchen.recipeId = recipe.id;
    state.kitchen.servings = recipe.servings;
    state.kitchen.stepIndex = 0;
    state.kitchen.kitchenAlert = `Recipe loaded: ${recipe.title}, serves ${recipe.servings}.`;
    render();
    return recipe.id;
  }

  function setServings(servings) {
    if (destroyed) return null;
    const current = state.kitchen.servings;
    const raw = finiteNumber(servings, current);
    const next = clamp(Math.round(raw), 1, RECIPE_MAX_SERVINGS);
    state.kitchen.servings = next;
    render();
    return next;
  }

  function setUnitSystem(system) {
    if (destroyed) return null;
    const normalized = normalizeUnitSystem(system);
    state.kitchen.unitSystem = normalized;
    render();
    return normalized;
  }

  function setStepIndex(index) {
    if (destroyed) return null;
    const recipe = currentRecipe();
    const next = clamp(Math.round(finiteNumber(index, state.kitchen.stepIndex)), 0, Math.max(0, recipe.steps.length - 1));
    state.kitchen.stepIndex = next;
    render();
    return next;
  }

  function nextStep() {
    if (destroyed) return null;
    return setStepIndex(state.kitchen.stepIndex + 1);
  }

  function previousStep() {
    if (destroyed) return null;
    return setStepIndex(state.kitchen.stepIndex - 1);
  }

  function repeatStep() {
    if (destroyed) return null;
    const recipe = currentRecipe();
    const step = recipe.steps[state.kitchen.stepIndex];
    if (!step) return null;
    state.kitchen.kitchenAlert = describeRecipeStep(step, state.kitchen.unitSystem);
    render();
    return state.kitchen.kitchenAlert;
  }

  function setMaxHr(value) {
    if (destroyed) return null;
    const maxHr = normalizeMaxHr(value, state.workout.maxHr);
    const workout = { ...state.workout, maxHr };
    const hrZone = computeHrZone(workout.bpm, maxHr);
    state.workout = {
      ...workout,
      hrZone,
      hrZoneId: hrZone.id,
      percentOfMax: hrZone.percentOfMax,
      lastCoachLine: `Max HR set to ${Math.round(maxHr)} bpm — ${`Z${hrZone.number} ${hrZone.name}`}.`,
    };
    render();
    return Math.round(maxHr);
  }

  function setFtp(value) {
    if (destroyed) return null;
    const ftp = normalizeFtp(value, state.workout.ftp);
    const preset = resolveWorkoutPreset(state.workout.presetId) || WORKOUT_PRESETS.ENDURANCE_Z2;
    const targetWatts = round((preset.ftpPercent / 100) * ftp, 1);
    const powerZone = computePowerZone(state.workout.watts, ftp);
    state.workout = {
      ...state.workout,
      ftp,
      targetWatts,
      powerZone,
      powerZoneId: powerZone.id,
      percentFtp: powerZone.percentFtp,
      lastCoachLine: `FTP set to ${Math.round(ftp)} W — target ${Math.round(targetWatts)} W.`,
    };
    render();
    return Math.round(ftp);
  }

  function togglePlay(force) {
    if (destroyed) return null;
    const playing = typeof force === 'boolean' ? force : !state.workout.playing;
    state.workout = {
      ...state.workout,
      playing,
      status: playing ? 'running' : 'paused',
    };
    if (playing && !state.workout.lastCoachLine) {
      const preset = WORKOUT_PRESETS[state.workout.presetId] || WORKOUT_PRESETS.ENDURANCE_Z2;
      state.workout.lastCoachLine = `Session started — ${preset.label}, target ${Math.round(state.workout.targetWatts)} watts.`;
    }
    render();
    return playing;
  }

  function toggleTimer(targetValue, durationSec, label) {
    if (destroyed) return { ok: false, reason: 'destroyed' };
    let query = null;
    let requestedDuration = (durationSec === undefined || durationSec === null || durationSec === '')
      ? null
      : Number(durationSec);
    let requestedLabel = typeof label === 'string' && label.trim() ? label : null;
    let requestedId = null;
    let stepIndex = null;

    if (targetValue && typeof targetValue === 'object') {
      query = targetValue.id || targetValue.label || null;
      const rawDuration = targetValue.durationSec ?? targetValue.totalDurationSec ?? targetValue.seconds;
      requestedDuration = (rawDuration === undefined || rawDuration === null || rawDuration === '')
        ? null
        : Number(rawDuration);
      requestedLabel = typeof (targetValue.label || targetValue.name) === 'string' && (targetValue.label || targetValue.name).trim()
        ? (targetValue.label || targetValue.name)
        : null;
      requestedId = typeof targetValue.id === 'string' && targetValue.id.trim() ? targetValue.id.trim() : null;
      if (Number.isFinite(Number(targetValue.stepIndex))) stepIndex = Number(targetValue.stepIndex);
    } else if (typeof targetValue === 'string') {
      query = targetValue;
    }

    const existingIndex = query !== null ? findTimerIndex(query) : -1;
    if (existingIndex >= 0) {
      const timer = state.kitchen.timers[existingIndex];
      if (timer.status === KITCHEN_TIMER_STATUS.COMPLETED) {
        state.kitchen.timers.splice(existingIndex, 1);
        state.kitchen.kitchenAlert = `${timer.label} timer dismissed.`;
        render();
        return { ok: true, action: 'dismissed', timer: cloneTimer(timer) };
      }
      const nextStatus = timer.status === KITCHEN_TIMER_STATUS.RUNNING
        ? KITCHEN_TIMER_STATUS.PAUSED
        : KITCHEN_TIMER_STATUS.RUNNING;
      const updated = { ...timer, status: nextStatus };
      state.kitchen.timers[existingIndex] = updated;
      state.kitchen.kitchenAlert = nextStatus === KITCHEN_TIMER_STATUS.PAUSED
        ? `${updated.label} timer paused.`
        : `${updated.label} timer resumed.`;
      render();
      return {
        ok: true,
        action: nextStatus === KITCHEN_TIMER_STATUS.PAUSED ? 'paused' : 'resumed',
        timer: cloneTimer(updated),
      };
    }

    // Starting a new timer.
    const recipe = currentRecipe();
    const durationMissing = requestedDuration === null || Number.isNaN(requestedDuration);
    if (durationMissing) {
      const step = recipe.steps[state.kitchen.stepIndex];
      if (step && Number(step.suggestedTimerSeconds) > 0) {
        requestedDuration = Number(step.suggestedTimerSeconds);
        requestedLabel = requestedLabel || step.timerLabel || `Step ${step.index}`;
        if (stepIndex === null) stepIndex = step.index;
      }
    }
    if (!Number.isFinite(requestedDuration) || requestedDuration <= 0) {
      return { ok: false, reason: 'invalid-duration' };
    }
    if (!requestedLabel) {
      const step = recipe.steps[state.kitchen.stepIndex];
      requestedLabel = query || step?.timerLabel || 'Timer';
    }
    if (requestedDuration > RECIPE_MAX_TIMER_SECONDS) {
      return { ok: false, reason: 'duration-too-long' };
    }
    if (state.kitchen.timers.length >= RECIPE_MAX_TIMERS) {
      return { ok: false, reason: 'max-timers' };
    }
    const cleanLabel = normalizeTimerLabel(requestedLabel || query || 'Timer');
    const id = requestedId || `timer-${state.kitchen.nextTimerId++}`;
    if (state.kitchen.timers.some((timer) => timer.id === id)) {
      return { ok: false, reason: 'duplicate-timer', timerId: id };
    }
    const duration = round(requestedDuration, 3);
    const timer = {
      id,
      label: cleanLabel,
      totalDurationSec: duration,
      durationSec: duration,
      remainingSec: duration,
      remainingSeconds: Math.ceil(duration),
      status: KITCHEN_TIMER_STATUS.RUNNING,
      stepIndex,
      addedSec: 0,
    };
    state.kitchen.timers.push(timer);
    state.kitchen.kitchenAlert = `${cleanLabel} timer started — ${formatDurationSpoken(duration)}.`;
    render();
    return { ok: true, action: 'started', timer: cloneTimer(timer) };
  }

  /** Advance the simulation by dtSec (used by the 1 s interval and tests). */
  function tick(dtSec = 1) {
    if (destroyed) return null;
    const dt = Math.max(0, finiteNumber(dtSec, 0));
    if (!(dt > 0)) return snapshot();
    let timersChanged = false;
    let completedAny = false;

    if (state.kitchen.timers.length > 0) {
      const result = stepKitchenTimers(state.kitchen.timers, dt);
      if (result.alerts.length > 0) {
        completedAny = true;
        timersChanged = true;
        const alert = result.alerts[result.alerts.length - 1];
        state.kitchen.kitchenAlert = alert.spokenText;
        state.kitchen.announcements = [...state.kitchen.announcements, ...result.alerts.map((a) => ({ ...a }))].slice(-12);
      }
      const before = JSON.stringify(state.kitchen.timers.map((t) => [t.remainingSec, t.status]));
      const after = JSON.stringify(result.timers.map((t) => [t.remainingSec, t.status]));
      if (before !== after) timersChanged = true;
      state.kitchen.timers = result.timers;
    }

    if (state.workout.playing) {
      const preset = WORKOUT_PRESETS[state.workout.presetId] || WORKOUT_PRESETS.ENDURANCE_Z2;
      state.workout = {
        ...stepWorkoutSimulation(state.workout, dt, { intervalPhase: preset.phase }),
        playing: true,
        status: 'running',
      };
    }

    if (completedAny || qa('[data-fld-live]').length === 0) render();
    else if (timersChanged || state.workout.playing) syncValues();
    return snapshot();
  }

  /* ── Event delegation ──────────────────────────────────────────────── */

  function findActionElement(node) {
    let el = node;
    let depth = 0;
    while (el && depth < 12) {
      if (typeof el.closest === 'function') {
        try {
          const hit = el.closest('[data-fld-action]');
          if (hit) return hit;
        } catch { /* ignore */ }
      }
      if (attr(el, 'data-fld-action')) return el;
      el = el.parentNode || el.parentElement || null;
      depth += 1;
    }
    return null;
  }

  function handleClick(event) {
    if (destroyed) return;
    const el = findActionElement(event && event.target);
    if (!el) return;
    const action = attr(el, 'data-fld-action');
    switch (action) {
      case 'set-tab':
        setTab(attr(el, 'data-fld-tab'));
        break;
      case 'set-preset':
        setWorkoutPreset(attr(el, 'data-fld-preset'));
        break;
      case 'play-pause':
        togglePlay();
        break;
      case 'set-recipe':
        setRecipe(attr(el, 'data-fld-recipe'));
        break;
      case 'servings-dec':
        setServings(state.kitchen.servings - 1);
        break;
      case 'servings-inc':
        setServings(state.kitchen.servings + 1);
        break;
      case 'set-units':
        setUnitSystem(attr(el, 'data-fld-units'));
        break;
      case 'prev-step':
        previousStep();
        break;
      case 'next-step':
        nextStep();
        break;
      case 'repeat-step':
        repeatStep();
        break;
      case 'start-step-timer': {
        const recipe = currentRecipe();
        const stepNumber = finiteNumber(attr(el, 'data-fld-step-index'), state.kitchen.stepIndex + 1);
        const step = recipe.steps.find((s) => s.index === stepNumber) || recipe.steps[state.kitchen.stepIndex];
        const seconds = finiteNumber(attr(el, 'data-fld-timer-seconds'), step?.suggestedTimerSeconds);
        const label = attr(el, 'data-fld-timer-label') || step?.timerLabel || 'Step';
        const id = `step-${recipe.id}-${stepNumber}`;
        let existing = state.kitchen.timers.find((timer) => timer.id === id);
        if (existing && existing.status === KITCHEN_TIMER_STATUS.COMPLETED) {
          state.kitchen.timers = state.kitchen.timers.filter((timer) => timer.id !== id);
          existing = null;
        }
        toggleTimer({
          id: existing ? id : undefined,
          label,
          durationSec: existing ? existing.totalDurationSec : seconds,
          stepIndex: stepNumber,
        });
        break;
      }
      case 'toggle-timer': {
        const existingId = attr(el, 'data-fld-timer-id');
        toggleTimer(existingId || attr(el, 'data-fld-timer-label') || 'Timer');
        break;
      }
      default:
        break;
    }
  }

  function handleInput(event) {
    if (destroyed) return;
    const el = findActionElement(event && event.target);
    if (!el) return;
    const action = attr(el, 'data-fld-action');
    const isRange = normalizeKey(el.type) === 'range';
    switch (action) {
      case 'set-max-hr': {
        const maxHr = normalizeMaxHr(el.value, state.workout.maxHr);
        const workout = { ...state.workout, maxHr };
        const hrZone = computeHrZone(workout.bpm, maxHr);
        state.workout = {
          ...workout,
          hrZone,
          hrZoneId: hrZone.id,
          percentOfMax: hrZone.percentOfMax,
        };
        if (isRange) refreshLiveOrRender();
        else render();
        break;
      }
      case 'set-ftp': {
        const ftp = normalizeFtp(el.value, state.workout.ftp);
        const preset = resolveWorkoutPreset(state.workout.presetId) || WORKOUT_PRESETS.ENDURANCE_Z2;
        const targetWatts = round((preset.ftpPercent / 100) * ftp, 1);
        const powerZone = computePowerZone(state.workout.watts, ftp);
        state.workout = {
          ...state.workout,
          ftp,
          targetWatts,
          powerZone,
          powerZoneId: powerZone.id,
          percentFtp: powerZone.percentFtp,
        };
        if (isRange) refreshLiveOrRender();
        else render();
        break;
      }
      case 'set-servings': {
        const next = clamp(Math.round(finiteNumber(el.value, state.kitchen.servings)), 1, RECIPE_MAX_SERVINGS);
        state.kitchen.servings = next;
        if (isRange) refreshLiveOrRender();
        else render();
        break;
      }
      default:
        break;
    }
  }

  /* ── Controller ────────────────────────────────────────────────────── */

  const controller = {
    containerEl: target,
    get rootEl() { return q('[data-fld-root]'); },
    get destroyed() { return destroyed; },
    get tab() { return state.tab; },
    get playing() { return state.workout.playing; },

    setTab,
    setWorkoutPreset,
    setRecipe,
    setServings,
    setUnitSystem,
    setStepIndex,
    nextStep,
    previousStep,
    repeatStep,
    setMaxHr,
    setFtp,
    togglePlay,
    toggleTimer,
    tick,
    getState: snapshot,
    render,
    destroy() {
      if (destroyed) return false;
      destroyed = true;
      for (const dispose of disposers.splice(0)) {
        try { dispose(); } catch { /* ignore */ }
      }
      if ('innerHTML' in target) target.innerHTML = '';
      if (mountedInstances.get(target) === controller) mountedInstances.delete(target);
      return true;
    },
  };

  mountedInstances.set(target, controller);

  listen(target, 'click', handleClick);
  listen(target, 'input', handleInput);
  listen(target, 'change', handleInput);

  // Optional 1 s wall-clock tick for live demos.
  const autoTick = opts.autoTick !== false;
  const tickIntervalMs = clamp(finiteNumber(opts.tickIntervalMs, 1000), 100, 60000);
  if (autoTick && win && typeof win.setInterval === 'function') {
    try {
      const handle = win.setInterval(() => { tick(1); }, tickIntervalMs);
      disposers.push(() => {
        try { win.clearInterval?.(handle); } catch { /* ignore */ }
      });
    } catch { /* ignore timer setup failures */ }
  }

  render();
  return controller;
}
