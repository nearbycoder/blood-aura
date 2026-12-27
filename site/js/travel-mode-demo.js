// Blood Aura — Interactive Travel/Airplane 3DoF Turbulence Stabilizer & Ambient Lux Auto-Dimmer Demo.
// Standalone, zero-dependency, mountable ES module for the marketing site:
//   `mountTravelModeDemo(containerEl, options = {})` renders an obsidian-glass lab with a
//   split-view turbulence comparator (Raw Unstabilized vs. Blood Aura 3DoF Horizon Lock),
//   vehicle switcher pills, turbulence slider, banked-turn trigger, a log-lux
//   electrochromic auto-dimmer bench and a Compute Puck flight-endurance readout.
//
// Pure exported helpers (`VEHICLE_MODES`, `sampleCabinTurbulence`, `createTravelStabilizerState`,
// `stepTravelStabilizer`, `triggerBankedTurn`, `applyFollowDeadband`, `computeLuxDimming`,
// `estimateFlightEndurance`, `buildTravelModeMarkup`, `ensureTravelModeStyles`) are safe to
// import and test in Node. No DOM access happens at import time.

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const round = (value, places = 2) => {
  const f = 10 ** places;
  const rounded = Math.round(value * f) / f;
  return rounded === 0 ? 0 : rounded;
};
const finiteNumber = (value, fallback) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};
const degToRad = (deg) => (deg * Math.PI) / 180;
const radToDeg = (rad) => (rad * 180) / Math.PI;
const TAU = Math.PI * 2;
const escapeHtml = (value) =>
  String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');

/* ─────────────────────────────────────────────────────────────────────────────
 * 1. Hardware constants & vehicle profiles
 * ───────────────────────────────────────────────────────────────────────────── */

export const DEVICE_NAME = 'XREAL Aura';
export const TRAVEL_STYLE_ID = 'travel-mode-demo-styles';
export const DEFAULT_VEHICLE_ID = 'AIRPLANE_CABIN';
export const MAX_SUBSTEP_SEC = 1 / 120;
export const STABILIZER_ENERGY_TAU_SEC = 0.25;
export const STABILIZER_MAX_DT_SEC = 30;

/** XREAL Aura Compute Puck pack: 4,455 mAh / 34.84 Wh (2S Li-ion, 7.82 V nominal) + 57 W USB-C PD. */
export const PUCK_BATTERY_CAPACITY_MAH = 4455;
export const PUCK_BATTERY_WH = 34.84;
export const PUCK_NOMINAL_VOLTAGE_V = 7.82;
export const PUCK_MAX_PD_WATTS = 57;
export const BASELINE_SYSTEM_WATTS = 2.4;
export const DISPLAY_PEAK_WATTS = 5.8;
export const PANEL_COMPOSITOR_WATTS = 0.42;
export const BRIGHTNESS_FLOOR_FRACTION = 0.3;
export const DIMMING_SAVING_PER_LEVEL = 0.05;
export const MIN_DRAIN_WATTS = 0.5;
export const DEFAULT_FLIGHT_HOURS = 5;
export const DEFAULT_BRIGHTNESS_PCT = 70;
export const DEFAULT_REFRESH_HZ = 90;
export const REFRESH_POWER_FACTORS = Object.freeze({ 72: 0.82, 90: 1.0, 120: 1.32 });
export const SUPPORTED_REFRESH_RATES = Object.freeze([72, 90, 120]);
export const TRAVEL_BRIGHTNESS_FLOOR_PCT = 25;

const VEHICLE_SPECS = [
  {
    id: 'AIRPLANE_CABIN',
    label: 'Airplane Cabin',
    shortLabel: 'Airplane',
    icon: '✈',
    cabin: 'Fuselage · FL350 cruise',
    accent: '#ff4b5f',
    turbulenceHz: 2.4,
    turbulenceAmplitudeDeg: 2.7,
    yawRatio: 0.6,
    yawFreqRatio: 0.63,
    rollRatio: 1.2,
    rollFreqRatio: 0.84,
    driftAmplitudeDeg: 0.55,
    driftHz: 0.13,
    verticalHz: 3.1,
    verticalAmplitudeG: 0.16,
    bankDeg: 17,
    bankYawDeg: 11,
    turnDurationSec: 9,
    deadbandDeg: 0.75,
    followRateHz: 2.4,
    followFraction: 0.3,
    blurb: 'Seat-back cinema stays dead level while the cabin bumps and banks through turns.',
  },
  {
    id: 'HIGH_SPEED_TRAIN',
    label: 'High-Speed Train',
    shortLabel: 'Train',
    icon: '🚄',
    cabin: 'Rail · 300 km/h viaduct',
    accent: '#38bdf8',
    turbulenceHz: 4.9,
    turbulenceAmplitudeDeg: 1.45,
    yawRatio: 0.7,
    yawFreqRatio: 0.58,
    rollRatio: 1.35,
    rollFreqRatio: 0.91,
    driftAmplitudeDeg: 0.42,
    driftHz: 0.17,
    verticalHz: 5.4,
    verticalAmplitudeG: 0.1,
    bankDeg: 8,
    bankYawDeg: 7,
    turnDurationSec: 7.5,
    deadbandDeg: 0.55,
    followRateHz: 3.1,
    followFraction: 0.26,
    blurb: 'High-frequency rail chatter is filtered out while the curved screen tracks the horizon.',
  },
  {
    id: 'CAR_PASSENGER',
    label: 'Car Passenger',
    shortLabel: 'Car',
    icon: '🚗',
    cabin: 'Rear seat · highway cruise',
    accent: '#f59e0b',
    turbulenceHz: 1.75,
    turbulenceAmplitudeDeg: 2.25,
    yawRatio: 0.5,
    yawFreqRatio: 0.47,
    rollRatio: 1.1,
    rollFreqRatio: 0.72,
    driftAmplitudeDeg: 0.7,
    driftHz: 0.11,
    verticalHz: 2.2,
    verticalAmplitudeG: 0.24,
    bankDeg: 6,
    bankYawDeg: 6.5,
    turnDurationSec: 6.5,
    deadbandDeg: 0.8,
    followRateHz: 2.8,
    followFraction: 0.28,
    blurb: 'Road heave and camber roll are absorbed so the rear-seat screen floats steady.',
  },
  {
    id: 'STATIONARY_6DOF',
    label: 'Stationary 6DoF',
    shortLabel: 'Stationary',
    icon: '🛋',
    cabin: 'Desk · 6DoF room anchor',
    accent: '#a78bfa',
    turbulenceHz: 0.55,
    turbulenceAmplitudeDeg: 0.32,
    yawRatio: 0.65,
    yawFreqRatio: 0.52,
    rollRatio: 0.8,
    rollFreqRatio: 0.67,
    driftAmplitudeDeg: 0.46,
    driftHz: 0.09,
    verticalHz: 0.8,
    verticalAmplitudeG: 0.02,
    bankDeg: 2.5,
    bankYawDeg: 5,
    turnDurationSec: 5.5,
    deadbandDeg: 0.35,
    followRateHz: 4.2,
    followFraction: 0.34,
    blurb: 'Hand jitter and micro head sway inside the deadband never wobble the anchored screen.',
  },
];

function freezeVehicleProfile(spec) {
  return Object.freeze({
    id: spec.id,
    label: spec.label,
    shortLabel: spec.shortLabel,
    icon: spec.icon,
    cabin: spec.cabin,
    accent: spec.accent,
    turbulenceHz: spec.turbulenceHz,
    turbulenceAmplitudeDeg: spec.turbulenceAmplitudeDeg,
    yawRatio: spec.yawRatio,
    yawFreqRatio: spec.yawFreqRatio,
    rollRatio: spec.rollRatio,
    rollFreqRatio: spec.rollFreqRatio,
    driftAmplitudeDeg: spec.driftAmplitudeDeg,
    driftHz: spec.driftHz,
    verticalHz: spec.verticalHz,
    verticalAmplitudeG: spec.verticalAmplitudeG,
    bankDeg: spec.bankDeg,
    bankYawDeg: spec.bankYawDeg,
    turnDurationSec: spec.turnDurationSec,
    deadbandDeg: spec.deadbandDeg,
    followRateHz: spec.followRateHz,
    followFraction: spec.followFraction,
    blurb: spec.blurb,
  });
}

/** Frozen cabin/vehicle turbulence & bank-angle profiles keyed by mode id. */
export const VEHICLE_MODES = Object.freeze(
  Object.fromEntries(VEHICLE_SPECS.map((spec) => [spec.id, freezeVehicleProfile(spec)])),
);

export const VEHICLE_ORDER = Object.freeze(VEHICLE_SPECS.map((spec) => spec.id));

/** Resolves a vehicle mode by id (case-insensitive). Unknown ids return `fallback` (default null). */
export function resolveVehicleMode(vehicleId, fallback = null) {
  if (vehicleId && typeof vehicleId === 'object' && typeof vehicleId.id === 'string') {
    return VEHICLE_MODES[vehicleId.id] || fallback;
  }
  if (typeof vehicleId !== 'string') return fallback;
  const key = vehicleId.trim().toUpperCase().replace(/[\s-]+/g, '_');
  return VEHICLE_MODES[key] || fallback;
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 2. Optical ambient-lux auto dimmer (AmbientLuxDimmerEngine curve)
 * ───────────────────────────────────────────────────────────────────────────── */

export const LUX_MIN = 0.1;
export const LUX_MAX = 100000;
export const LOG_LUX_MIN = Math.log10(LUX_MIN); // -1
export const LOG_LUX_MAX = Math.log10(LUX_MAX); // 5
export const MIN_OLED_NITS = 40;
export const MAX_OLED_NITS = 1050;
export const MIN_READING_CONTRAST_RATIO = 10;
export const VISOR_AMBIENT_REFLECTANCE = 0.005;
export const OLED_BLACK_FLOOR_NITS = 0.02;
export const ELECTROCHROMIC_TRANSMISSION = Object.freeze([1.0, 0.62, 0.36, 0.18, 0.08, 0.03]);
export const DEFAULT_LUX_POLICY = 'WORK_CONTRAST';

export const DIMMING_LEVEL_LABELS = Object.freeze([
  'Clear Passthrough',
  'Light Tint',
  'Command Center',
  'Focus',
  'Gaming',
  'Cinema Blackout',
]);

const luxAtLogFraction = (fraction) => LUX_MIN * ((LUX_MAX / LUX_MIN) ** fraction);

/**
 * Frozen optical policies matching `AmbientLuxMode` / `LuxDimmingPolicy`
 * in `android/core-xr/.../AmbientLuxDimmerEngine.kt`:
 *  - AR_WALKING_SAFE: levels 0..2, 40..1050 nits, log-fraction thresholds 0.30 / 0.60
 *  - WORK_CONTRAST:   levels 1..4, 180..750 nits, log-fraction thresholds 0.25 / 0.50 / 0.75
 *  - CINEMA_IMMERSION: levels 2..5, 40..550 nits, fixed thresholds 0.5 / 2 / 5 lux
 */
export const LUX_DIMMING_POLICIES = Object.freeze({
  AR_WALKING_SAFE: Object.freeze({
    id: 'AR_WALKING_SAFE',
    mode: 'AR_WALKING_SAFE',
    label: 'AR Walking Safe',
    minLevel: 0,
    maxLevel: 2,
    minNits: 40,
    maxNits: 1050,
    thresholds: Object.freeze([luxAtLogFraction(0.3), luxAtLogFraction(0.6)]),
    blurb: 'Caps the electrochromic film at level 2 so real-world obstacles stay visible while 1050-nit OLED keeps HUD text legible in sun.',
  }),
  WORK_CONTRAST: Object.freeze({
    id: 'WORK_CONTRAST',
    mode: 'WORK_CONTRAST',
    label: 'Work Contrast',
    minLevel: 1,
    maxLevel: 4,
    minNits: 180,
    maxNits: 750,
    thresholds: Object.freeze([
      luxAtLogFraction(0.25),
      luxAtLogFraction(0.5),
      luxAtLogFraction(0.75),
    ]),
    blurb: 'Balanced levels 1–4 and 180–750 nits tuned for at least 10:1 contrast on the readable text plane.',
  }),
  CINEMA_IMMERSION: Object.freeze({
    id: 'CINEMA_IMMERSION',
    mode: 'CINEMA_IMMERSION',
    label: 'Cinema Immersion',
    minLevel: 2,
    maxLevel: 5,
    minNits: 40,
    maxNits: 550,
    thresholds: Object.freeze([0.5, 2, 5]),
    blurb: 'Biases toward level-5 cinema blackout in lit rooms while lowering OLED output in dark cabins.',
  }),
});

export const LUX_POLICY_ORDER = Object.freeze(Object.keys(LUX_DIMMING_POLICIES));

export function resolveLuxPolicy(policy, fallback = LUX_DIMMING_POLICIES[DEFAULT_LUX_POLICY]) {
  if (policy && typeof policy === 'object' && typeof policy.id === 'string') {
    return LUX_DIMMING_POLICIES[policy.id] || fallback;
  }
  if (typeof policy !== 'string') return fallback;
  const key = policy.trim().toUpperCase().replace(/[\s-]+/g, '_');
  return LUX_DIMMING_POLICIES[key] || fallback;
}

/** Clamps ambient lux into the 0.1..100 000 sensor envelope (NaN → 0.1). */
export function clampLux(lux) {
  const raw = finiteNumber(lux, LUX_MIN);
  if (Number.isNaN(raw) || raw <= LUX_MIN) return LUX_MIN;
  if (raw >= LUX_MAX) return LUX_MAX;
  return round(raw, 4);
}

/** Log-lux normalization 0..1 across 0.1..100 000 lx (six decades). */
export function luxToLogT(lux) {
  const clamped = clampLux(lux);
  return clamp((Math.log10(clamped) - LOG_LUX_MIN) / (LOG_LUX_MAX - LOG_LUX_MIN), 0, 1);
}

/** Inverse of luxToLogT — converts log position 0..1 back to ambient lux. */
export function logTToLux(t) {
  const clamped = clamp(finiteNumber(t, 0), 0, 1);
  return clamp(10 ** (LOG_LUX_MIN + clamped * (LOG_LUX_MAX - LOG_LUX_MIN)), LUX_MIN, LUX_MAX);
}

/** Maps lux to the 0..100 log slider position used by the UI range input. */
export function luxToSlider(lux) {
  return round(luxToLogT(lux) * 100, 2);
}

/** Maps the 0..100 UI slider position back to ambient lux. */
export function sliderToLux(sliderValue) {
  return round(logTToLux(finiteNumber(sliderValue, 0) / 100), 2);
}

/** Electrochromic level for a policy at `lux`, exactly matching `electrochromicLevelFor`. */
export function electrochromicLevelFor(policy, lux) {
  const policyDef = resolveLuxPolicy(policy);
  const value = clampLux(lux);
  let level = policyDef.minLevel;
  for (const threshold of policyDef.thresholds) {
    if (value >= threshold) level += 1;
  }
  return clamp(level, policyDef.minLevel, policyDef.maxLevel);
}

/** Auto dimming level for a policy at `lux` (default policy WORK_CONTRAST). */
export function computeAutoDimmingLevel(lux, policy = DEFAULT_LUX_POLICY) {
  return electrochromicLevelFor(policy, lux);
}

/** Log-linear OLED nits target for a policy at `lux`, matching `oledNitsFor`. */
export function oledNitsFor(policy, lux) {
  const policyDef = resolveLuxPolicy(policy);
  const value = clampLux(lux);
  if (value <= LUX_MIN) return policyDef.minNits;
  if (value >= LUX_MAX) return policyDef.maxNits;
  const fraction = luxToLogT(value);
  const nits = policyDef.minNits * ((policyDef.maxNits / policyDef.minNits) ** fraction);
  return round(clamp(nits, MIN_OLED_NITS, MAX_OLED_NITS), 2);
}

/** Effective contrast ratio against ambient reflection through the electrochromic stack. */
export function computeContrastRatio(lux, electrochromicLevel, oledNits) {
  const value = clampLux(lux);
  const level = clamp(Math.round(finiteNumber(electrochromicLevel, 0)), 0, 5);
  const nits = clamp(finiteNumber(oledNits, MAX_OLED_NITS), MIN_OLED_NITS, MAX_OLED_NITS);
  const reflected = value * VISOR_AMBIENT_REFLECTANCE * ELECTROCHROMIC_TRANSMISSION[level];
  return round(nits / (reflected + OLED_BLACK_FLOOR_NITS), 2);
}

function safetyBadgeFor(policyId, lux, dimmingLevel, contrastRatio) {
  if (policyId === 'AR_WALKING_SAFE') {
    if (dimmingLevel <= 0) return 'AR SAFE · CLEAR PASSTHROUGH';
    if (dimmingLevel >= 2) return 'AR SAFE · LENS CAPPED L2';
    return 'AR SAFE · LIGHT TINT L1';
  }
  if (policyId === 'CINEMA_IMMERSION') {
    if (dimmingLevel >= 5) return 'CINEMA · MAX BLACKOUT';
    if (lux >= 5) return 'CINEMA · LIT ROOM TINT';
    return 'DARK ROOM · CINEMA TINT';
  }
  if (contrastRatio >= MIN_READING_CONTRAST_RATIO) {
    if (lux >= 15000) return 'SUN-LOCK · ≥10:1 READING';
    if (lux >= 800) return 'BRIGHT · ≥10:1 READING';
    if (lux < 25) return 'DARK CABIN · LOW NITS';
    return 'READING · ≥10:1 CONTRAST';
  }
  return 'LOW CONTRAST · BOOST NITS';
}

/**
 * Maps ambient lux (`0.1..100000`) logarithmically to electrochromic dimming
 * level (0..5), Micro-OLED luminance (`40..1050` nits), effective contrast
 * ratio and a safety badge, matching `AmbientLuxDimmerEngine.kt`.
 *
 * @param {number} lux
 * @param {string} [policy='WORK_CONTRAST']
 */
export function computeLuxDimming(lux, policy = DEFAULT_LUX_POLICY) {
  const clampedLux = clampLux(lux);
  const policyDef = resolveLuxPolicy(policy);
  const t = luxToLogT(clampedLux);
  const dimmingLevel = electrochromicLevelFor(policyDef, clampedLux);
  const oledNits = Math.round(oledNitsFor(policyDef, clampedLux));
  const contrastRatio = computeContrastRatio(clampedLux, dimmingLevel, oledNits);
  const levelLabel = DIMMING_LEVEL_LABELS[dimmingLevel];
  const opacity = round(dimmingLevel / 5, 2);
  const label = dimmingLevel <= 0 ? 'Clear' : dimmingLevel >= 5 ? 'Blackout' : `Tint ${dimmingLevel}`;
  const transmission = ELECTROCHROMIC_TRANSMISSION[dimmingLevel];

  return {
    lux: clampedLux,
    logT: round(t, 4),
    normalizedLogLux: round(t, 4),
    autoLevel: dimmingLevel,
    dimmingLevel,
    dimmingLabel: levelLabel,
    opacity,
    shortLabel: label,
    oledNits,
    oledNitsExact: oledNitsFor(policyDef, clampedLux),
    contrastRatio,
    transmission,
    minLevel: policyDef.minLevel,
    maxLevel: policyDef.maxLevel,
    policy: policyDef.id,
    policyLabel: policyDef.label,
    safetyBadge: safetyBadgeFor(policyDef.id, clampedLux, dimmingLevel, contrastRatio),
  };
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 3. Flight endurance model (34.84 Wh puck + 57 W PD pass-through)
 * ───────────────────────────────────────────────────────────────────────────── */

export function normalizeRefreshHz(refreshHz) {
  const raw = finiteNumber(refreshHz, DEFAULT_REFRESH_HZ);
  let best = SUPPORTED_REFRESH_RATES[0];
  let bestDelta = Infinity;
  for (const rate of SUPPORTED_REFRESH_RATES) {
    const delta = Math.abs(rate - raw);
    if (delta < bestDelta) {
      best = rate;
      bestDelta = delta;
    }
  }
  return best;
}

export function refreshPowerFactor(refreshHz) {
  return REFRESH_POWER_FACTORS[normalizeRefreshHz(refreshHz)] || 1;
}

export function brightnessPowerFactor(brightnessPct) {
  const pct = clamp(finiteNumber(brightnessPct, DEFAULT_BRIGHTNESS_PCT), 0, 100) / 100;
  return BRIGHTNESS_FLOOR_FRACTION + (1 - BRIGHTNESS_FLOOR_FRACTION) * pct;
}

export function dimmingPowerFactor(dimmingLevel) {
  const level = clamp(Math.round(finiteNumber(dimmingLevel, 2)), 0, 5);
  return 1 - DIMMING_SAVING_PER_LEVEL * level;
}

function formatDurationHours(hours) {
  if (!Number.isFinite(hours)) return '∞ PD';
  if (hours <= 0) return '0m';
  const totalMinutes = Math.max(0, Math.round(hours * 60));
  const h = Math.floor(totalMinutes / 60);
  const m = totalMinutes % 60;
  return h > 0 ? `${h}h ${String(m).padStart(2, '0')}m` : `${m}m`;
}

export function formatEndurance(estimate) {
  if (!estimate || typeof estimate !== 'object') return '—';
  if (estimate.seatPowerSustains) return `∞ PD · ${formatDurationHours(estimate.flightHours)} flight`;
  return formatDurationHours(estimate.enduranceHours);
}

/**
 * Models Compute Puck endurance on a flight:
 *  - baseline system 2.4 W
 *  - dual Micro-OLED display `5.8 W × refresh × brightness × dimming`
 *  - one cinema compositor panel `0.42 W × refresh`
 *  - 34.84 Wh pack (4,455 mAh) and up to 57 W USB-C PD pass-through from the seat.
 *
 * @param {object} [inputs]
 */
export function estimateFlightEndurance(inputs = {}) {
  const raw = inputs && typeof inputs === 'object' ? inputs : {};
  const flightHours = clamp(finiteNumber(raw.flightHours, DEFAULT_FLIGHT_HOURS), 0.1, 24);
  const effectiveRefreshHz = normalizeRefreshHz(raw.refreshHz);
  const brightnessPct = clamp(finiteNumber(raw.brightnessPct, DEFAULT_BRIGHTNESS_PCT), 0, 100);
  const dimmingLevel = clamp(Math.round(finiteNumber(raw.dimmingLevel, 2)), 0, 5);
  const seatPowerWatts = clamp(finiteNumber(raw.seatPowerWatts, 0), 0, PUCK_MAX_PD_WATTS);

  const refreshFactor = refreshPowerFactor(effectiveRefreshHz);
  const brightnessFactor = brightnessPowerFactor(brightnessPct);
  const dimFactor = dimmingPowerFactor(dimmingLevel);

  const displayWatts = DISPLAY_PEAK_WATTS * refreshFactor * brightnessFactor * dimFactor;
  const panelWatts = PANEL_COMPOSITOR_WATTS * refreshFactor;
  const totalDrainWatts = Math.max(MIN_DRAIN_WATTS, BASELINE_SYSTEM_WATTS + displayWatts + panelWatts);
  const seatAssistWatts = Math.min(seatPowerWatts, totalDrainWatts);
  const netBatteryDrainWatts = Math.max(0, totalDrainWatts - seatAssistWatts);
  const chargingWatts = Math.max(0, seatPowerWatts - totalDrainWatts);
  const batteryOnlyHours = PUCK_BATTERY_WH / totalDrainWatts;
  const seatPowerSustains = seatPowerWatts >= totalDrainWatts;
  const enduranceHours = seatPowerSustains ? Infinity : PUCK_BATTERY_WH / Math.max(0.0001, netBatteryDrainWatts);
  const energyUsedWh = netBatteryDrainWatts * flightHours;
  const landingBatteryPct = round(
    clamp(100 - (energyUsedWh / PUCK_BATTERY_WH) * 100, 0, 100),
    1,
  );
  const flightFeasible = seatPowerSustains || netBatteryDrainWatts * flightHours < PUCK_BATTERY_WH;
  const powerSource = seatPowerSustains
    ? chargingWatts > 0.0001
      ? 'SEAT_PD_CHARGING'
      : 'SEAT_PD'
    : seatPowerWatts > 0
      ? 'SEAT_PD_ASSIST'
      : 'BATTERY';

  return {
    batteryWh: PUCK_BATTERY_WH,
    batteryCapacityMah: PUCK_BATTERY_CAPACITY_MAH,
    nominalVoltageV: PUCK_NOMINAL_VOLTAGE_V,
    maxPdWatts: PUCK_MAX_PD_WATTS,
    flightHours: round(flightHours, 2),
    refreshHz: effectiveRefreshHz,
    brightnessPct: round(brightnessPct, 1),
    dimmingLevel,
    seatPowerWatts: round(seatPowerWatts, 2),
    refreshFactor: round(refreshFactor, 4),
    brightnessFactor: round(brightnessFactor, 4),
    dimmingFactor: round(dimFactor, 4),
    baselineWatts: BASELINE_SYSTEM_WATTS,
    displayWatts: round(displayWatts, 4),
    panelWatts: round(panelWatts, 4),
    totalDrainWatts: round(totalDrainWatts, 4),
    seatAssistWatts: round(seatAssistWatts, 4),
    netBatteryDrainWatts: round(netBatteryDrainWatts, 4),
    chargingWatts: round(chargingWatts, 4),
    batteryOnlyEnduranceHours: round(batteryOnlyHours, 3),
    batteryOnlyEnduranceLabel: formatDurationHours(batteryOnlyHours),
    enduranceHours: Number.isFinite(enduranceHours) ? round(enduranceHours, 3) : Infinity,
    enduranceLabel: seatPowerSustains ? '∞ PD' : formatDurationHours(enduranceHours),
    seatPowerSustains,
    flightFeasible,
    landingBatteryPct,
    energyUsedWh: round(energyUsedWh, 3),
    powerSource,
    badge: seatPowerSustains
      ? chargingWatts > 0.0001
        ? 'SEAT PD · CHARGING'
        : 'SEAT PD · SUSTAINED'
      : flightFeasible
        ? 'BATTERY · LANDS WITH RESERVE'
        : 'BATTERY · CHARGE NEEDED',
  };
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 4. 3DoF turbulence stabilizer physics
 * ───────────────────────────────────────────────────────────────────────────── */

/** Smooth-follow deadband: values inside ±deadband map to 0, beyond it pass through smoothly. */
export function applyFollowDeadband(value, deadbandDeg) {
  const v = finiteNumber(value, 0);
  const band = Math.max(0, finiteNumber(deadbandDeg, 0));
  if (Math.abs(v) <= band) return 0;
  return Math.sign(v) * (Math.abs(v) - band);
}

/**
 * Deterministic cabin turbulence sample at `timeSec`: high-frequency pitch/yaw/roll shake,
 * vertical g-load and slow cabin sway drift.
 */
export function sampleCabinTurbulence(mode, turbulence, timeSec) {
  const profile = typeof mode === 'string'
    ? resolveVehicleMode(mode, VEHICLE_MODES[DEFAULT_VEHICLE_ID])
    : (mode && typeof mode === 'object' && Number.isFinite(mode.turbulenceHz)
      ? mode
      : VEHICLE_MODES[DEFAULT_VEHICLE_ID]);
  const turb = clamp(finiteNumber(turbulence, 0), 0, 1);
  const t = Math.max(0, finiteNumber(timeSec, 0));
  const f = profile.turbulenceHz;
  const amp = profile.turbulenceAmplitudeDeg * turb;
  const phase = TAU * f * t;

  const pitchDeg = amp * (0.68 * Math.sin(phase) + 0.32 * Math.sin(1.73 * phase + 0.9));
  const yawDeg = amp * profile.yawRatio * (
    0.62 * Math.sin(TAU * f * profile.yawFreqRatio * t + 1.2)
    + 0.38 * Math.sin(TAU * f * profile.yawFreqRatio * 1.87 * t + 2.1)
  );
  const rollDeg = amp * profile.rollRatio * (
    0.7 * Math.sin(TAU * f * profile.rollFreqRatio * t + 0.45)
    + 0.3 * Math.sin(TAU * f * profile.rollFreqRatio * 1.61 * t + 1.85)
  );
  const vf = profile.verticalHz;
  const verticalG = 1 + profile.verticalAmplitudeG * turb * (
    0.7 * Math.sin(TAU * vf * t)
    + 0.3 * Math.sin(TAU * vf * 1.81 * t + 0.7)
  );

  const driftScale = profile.driftAmplitudeDeg * (0.25 + 0.75 * turb);
  const driftPitchDeg = driftScale * Math.sin(TAU * profile.driftHz * t + 0.3);
  const driftYawDeg = driftScale * Math.sin(TAU * profile.driftHz * 0.77 * t + 1.4);
  const driftRollDeg = driftScale * 0.5 * Math.sin(TAU * profile.driftHz * 0.53 * t + 2.4);

  return {
    pitchDeg: round(pitchDeg, 4),
    yawDeg: round(yawDeg, 4),
    rollDeg: round(rollDeg, 4),
    verticalG: round(verticalG, 4),
    driftPitchDeg: round(driftPitchDeg, 4),
    driftYawDeg: round(driftYawDeg, 4),
    driftRollDeg: round(driftRollDeg, 4),
  };
}

const vectorMagnitude = (pitchDeg, yawDeg, rollDeg) =>
  Math.sqrt(pitchDeg * pitchDeg * 0.8 + yawDeg * yawDeg * 0.45 + rollDeg * rollDeg);

function comfortBandFor(score) {
  if (score >= 88) return 'ROCK SOLID';
  if (score >= 72) return 'COMFORTABLE';
  if (score >= 55) return 'MILD MOTION';
  return 'ROUGH AIR';
}

/** Fresh stabilizer state (clone-safe, deterministic) for a vehicle mode. */
export function createTravelStabilizerState(options = {}) {
  const raw = options && typeof options === 'object' ? options : {};
  const mode = resolveVehicleMode(raw.vehicleId, VEHICLE_MODES[DEFAULT_VEHICLE_ID]);
  const turbulence = clamp(finiteNumber(raw.turbulence, 0.55), 0, 1);
  const timeSec = Math.max(0, finiteNumber(raw.timeSec, 0));
  const sample = sampleCabinTurbulence(mode, turbulence, timeSec);
  return {
    vehicleId: mode.id,
    turbulence,
    timeSec,
    stepCount: 0,
    raw: {
      pitchDeg: round(sample.pitchDeg + sample.driftPitchDeg, 3),
      yawDeg: round(sample.yawDeg + sample.driftYawDeg, 3),
      rollDeg: round(sample.rollDeg + sample.driftRollDeg, 3),
      verticalG: round(sample.verticalG, 3),
      angularJitterDeg: round(vectorMagnitude(sample.pitchDeg, sample.yawDeg, sample.rollDeg), 3),
    },
    stabilized: {
      pitchDeg: 0,
      yawDeg: 0,
      rollDeg: 0,
      verticalG: 1,
      angularJitterDeg: 0,
    },
    rawEnergy: 0,
    lockedEnergy: 0,
    peakRawTiltDeg: 0,
    peakLockedTiltDeg: 0,
    jitterReductionPct: 100,
    comfortScore: 100,
    rawComfortScore: 100,
    comfortBand: 'ROCK SOLID',
    horizonErrorDeg: 0,
    bankDeg: 0,
    bankYawDeg: 0,
    turnDirection: 1,
    turnDurationSec: mode.turnDurationSec,
    turnRemainingSec: 0,
    turnCount: 0,
    turnActive: false,
    turnProgress: 0,
  };
}

function normalizeTravelStabilizerState(state) {
  const raw = state && typeof state === 'object' ? state : {};
  const mode = resolveVehicleMode(raw.vehicleId, VEHICLE_MODES[DEFAULT_VEHICLE_ID]);
  const turbulence = clamp(finiteNumber(raw.turbulence, 0.55), 0, 1);
  const timeSec = Math.max(0, finiteNumber(raw.timeSec, 0));
  const base = createTravelStabilizerState({ vehicleId: mode.id, turbulence, timeSec });
  const rawPose = raw.raw && typeof raw.raw === 'object' ? raw.raw : {};
  const stabPose = raw.stabilized && typeof raw.stabilized === 'object' ? raw.stabilized : {};
  const turnDurationSec = clamp(
    finiteNumber(raw.turnDurationSec, mode.turnDurationSec),
    1,
    30,
  );
  return {
    vehicleId: mode.id,
    turbulence,
    timeSec,
    stepCount: Math.max(0, Math.round(finiteNumber(raw.stepCount, 0))),
    raw: {
      pitchDeg: finiteNumber(rawPose.pitchDeg, base.raw.pitchDeg),
      yawDeg: finiteNumber(rawPose.yawDeg, base.raw.yawDeg),
      rollDeg: finiteNumber(rawPose.rollDeg, base.raw.rollDeg),
      verticalG: finiteNumber(rawPose.verticalG, base.raw.verticalG),
      angularJitterDeg: Math.max(0, finiteNumber(rawPose.angularJitterDeg, base.raw.angularJitterDeg)),
    },
    stabilized: {
      pitchDeg: finiteNumber(stabPose.pitchDeg, 0),
      yawDeg: finiteNumber(stabPose.yawDeg, 0),
      rollDeg: finiteNumber(stabPose.rollDeg, 0),
      verticalG: finiteNumber(stabPose.verticalG, 1),
      angularJitterDeg: Math.max(0, finiteNumber(stabPose.angularJitterDeg, 0)),
    },
    rawEnergy: Math.max(0, finiteNumber(raw.rawEnergy, 0)),
    lockedEnergy: Math.max(0, finiteNumber(raw.lockedEnergy, 0)),
    peakRawTiltDeg: Math.max(0, finiteNumber(raw.peakRawTiltDeg, 0)),
    peakLockedTiltDeg: Math.max(0, finiteNumber(raw.peakLockedTiltDeg, 0)),
    jitterReductionPct: clamp(finiteNumber(raw.jitterReductionPct, 100), 0, 100),
    comfortScore: clamp(finiteNumber(raw.comfortScore, 100), 0, 100),
    rawComfortScore: clamp(finiteNumber(raw.rawComfortScore, 100), 0, 100),
    comfortBand: typeof raw.comfortBand === 'string' ? raw.comfortBand : 'ROCK SOLID',
    horizonErrorDeg: Math.max(0, finiteNumber(raw.horizonErrorDeg, 0)),
    bankDeg: finiteNumber(raw.bankDeg, 0),
    bankYawDeg: finiteNumber(raw.bankYawDeg, 0),
    turnDirection: finiteNumber(raw.turnDirection, 1) < 0 ? -1 : 1,
    turnDurationSec,
    turnRemainingSec: clamp(finiteNumber(raw.turnRemainingSec, 0), 0, turnDurationSec),
    turnCount: Math.max(0, Math.round(finiteNumber(raw.turnCount, 0))),
    turnActive: Boolean(raw.turnActive),
    turnProgress: clamp(finiteNumber(raw.turnProgress, 0), 0, 1),
  };
}

function cloneStabilizerState(state) {
  return {
    ...state,
    raw: { ...state.raw },
    stabilized: { ...state.stabilized },
  };
}

/** Starts a banked turn on the next state (pure: input is untouched). */
export function triggerBankedTurn(state, direction = 1, durationSec) {
  const current = normalizeTravelStabilizerState(state);
  const mode = resolveVehicleMode(current.vehicleId, VEHICLE_MODES[DEFAULT_VEHICLE_ID]);
  const dir = finiteNumber(direction, 1) < 0 ? -1 : 1;
  const duration = clamp(finiteNumber(durationSec, mode.turnDurationSec), 1, 30);
  return {
    ...cloneStabilizerState(current),
    turnDirection: dir,
    turnDurationSec: duration,
    turnRemainingSec: duration,
    turnActive: true,
    turnProgress: 0,
    turnCount: current.turnCount + 1,
  };
}

/**
 * Advance the travel stabilizer by `dtSec` seconds. Pure: returns a fresh state and never
 * mutates the input. Large dt values are sub-stepped at 120 Hz.
 *
 * Raw Unstabilized View receives the full turbulence shake + cabin drift + bank angle.
 * Blood Aura's 3DoF Horizon-Locked View cancels high-frequency shake, locks roll to the
 * horizon and only smoothly follows slow drift beyond the follow deadband.
 *
 * @param {object} state
 * @param {number} dtSec
 */
export function stepTravelStabilizer(state, dtSec) {
  const current = normalizeTravelStabilizerState(state);
  const mode = resolveVehicleMode(current.vehicleId, VEHICLE_MODES[DEFAULT_VEHICLE_ID]);
  const dtRaw = finiteNumber(dtSec, 0);
  if (!(dtRaw > 0)) return cloneStabilizerState(current);

  let remaining = Math.min(dtRaw, STABILIZER_MAX_DT_SEC);
  let timeSec = current.timeSec;
  let stabPitch = current.stabilized.pitchDeg;
  let stabYaw = current.stabilized.yawDeg;
  let stabRoll = current.stabilized.rollDeg;
  let rawEnergy = current.rawEnergy;
  let lockedEnergy = current.lockedEnergy;
  let peakRawTilt = current.peakRawTiltDeg;
  let peakLockedTilt = current.peakLockedTiltDeg;
  let turnRemaining = current.turnRemainingSec;
  let turnDuration = current.turnDurationSec;
  let turnDirection = current.turnDirection;
  let stepCount = current.stepCount;
  let rawPitch = current.raw.pitchDeg;
  let rawYaw = current.raw.yawDeg;
  let rawRoll = current.raw.rollDeg;
  let rawVG = current.raw.verticalG;
  let rawJitter = current.raw.angularJitterDeg;
  let stabJitter = current.stabilized.angularJitterDeg;
  let bankDeg = current.bankDeg;
  let bankYawDeg = current.bankYawDeg;
  let turnProgress = current.turnProgress;
  let lastSample = sampleCabinTurbulence(mode, current.turbulence, timeSec);

  const energyAlphaBase = 1 - Math.exp(-1 / STABILIZER_ENERGY_TAU_SEC);
  const emaAt = (dt) => 1 - (1 - energyAlphaBase) ** (dt * 120);

  while (remaining > 1e-9) {
    const dt = Math.min(remaining, MAX_SUBSTEP_SEC);
    remaining -= dt;
    timeSec += dt;

    let envelope = 0;
    if (turnRemaining > 0) {
      const progressBefore = clamp(1 - turnRemaining / turnDuration, 0, 1);
      envelope = Math.sin(Math.PI * progressBefore);
      turnRemaining = Math.max(0, turnRemaining - dt);
      turnProgress = clamp(1 - turnRemaining / turnDuration, 0, 1);
    } else {
      turnProgress = 0;
    }
    bankDeg = turnDirection * mode.bankDeg * envelope;
    bankYawDeg = turnDirection * mode.bankYawDeg * envelope;

    const sample = sampleCabinTurbulence(mode, current.turbulence, timeSec);
    lastSample = sample;

    // Raw Unstabilized View: full shake + slow drift + banked cabin tilt.
    rawPitch = sample.pitchDeg + sample.driftPitchDeg;
    rawYaw = sample.yawDeg + sample.driftYawDeg + bankYawDeg;
    rawRoll = sample.rollDeg + sample.driftRollDeg + bankDeg;
    rawVG = sample.verticalG;

    // Blood Aura 3DoF Horizon-Locked View: vibration canceled, roll locked level,
    // slow pitch/yaw only follows once it escapes the comfort deadband.
    const pitchTarget = applyFollowDeadband(sample.driftPitchDeg, mode.deadbandDeg);
    const yawSlow = sample.driftYawDeg + bankYawDeg * mode.followFraction;
    const yawTarget = applyFollowDeadband(yawSlow, mode.deadbandDeg);
    const rollTarget = 0;
    const followAlpha = 1 - Math.exp(-mode.followRateHz * dt);
    stabPitch += (pitchTarget - stabPitch) * followAlpha;
    stabYaw += (yawTarget - stabYaw) * followAlpha;
    stabRoll += (rollTarget - stabRoll) * followAlpha;

    rawJitter = vectorMagnitude(sample.pitchDeg, sample.yawDeg, sample.rollDeg);
    stabJitter = Math.sqrt(
      (stabPitch - pitchTarget) ** 2
      + 0.45 * (stabYaw - yawTarget) ** 2
      + stabRoll ** 2,
    );

    const rawDev = vectorMagnitude(rawPitch, rawYaw, rawRoll);
    const lockedDev = vectorMagnitude(stabPitch, stabYaw, stabRoll);
    peakRawTilt = Math.max(peakRawTilt, rawDev);
    peakLockedTilt = Math.max(peakLockedTilt, lockedDev);

    const ema = emaAt(dt);
    rawEnergy += (rawDev * rawDev - rawEnergy) * ema;
    lockedEnergy += (lockedDev * lockedDev - lockedEnergy) * ema;
    stepCount += 1;
  }

  const rawRms = Math.sqrt(Math.max(0, rawEnergy));
  const lockedRms = Math.sqrt(Math.max(0, lockedEnergy));
  const jitterReductionPct = rawEnergy > 1e-6
    ? round(clamp(100 * (1 - Math.sqrt(lockedEnergy / rawEnergy)), 0, 100), 1)
    : 100;
  const rawComfortScore = Math.round(clamp(
    100 - rawRms * 9 - mode.verticalAmplitudeG * current.turbulence * 6,
    5,
    100,
  ));
  const comfortScore = Math.round(clamp(
    100
      - lockedRms * 11
      - (100 - jitterReductionPct) * 0.12
      - mode.verticalAmplitudeG * current.turbulence * 2.5,
    10,
    100,
  ));
  const comfortBand = comfortBandFor(comfortScore);
  const horizonErrorDeg = round(Math.sqrt(stabPitch * stabPitch + stabRoll * stabRoll), 3);
  const turnActive = turnRemaining > 1e-6;
  if (!turnActive) {
    bankDeg = 0;
    bankYawDeg = 0;
    turnProgress = 0;
  }

  return {
    vehicleId: mode.id,
    turbulence: current.turbulence,
    timeSec: round(timeSec, 6),
    stepCount,
    raw: {
      pitchDeg: round(rawPitch, 3),
      yawDeg: round(rawYaw, 3),
      rollDeg: round(rawRoll, 3),
      verticalG: round(rawVG, 3),
      angularJitterDeg: round(rawJitter, 3),
    },
    stabilized: {
      pitchDeg: round(stabPitch, 3),
      yawDeg: round(stabYaw, 3),
      rollDeg: round(stabRoll, 3),
      verticalG: 1,
      angularJitterDeg: round(stabJitter, 3),
    },
    rawEnergy: round(rawEnergy, 4),
    lockedEnergy: round(lockedEnergy, 4),
    peakRawTiltDeg: round(peakRawTilt, 3),
    peakLockedTiltDeg: round(peakLockedTilt, 3),
    jitterReductionPct,
    comfortScore,
    rawComfortScore,
    comfortBand,
    horizonErrorDeg,
    bankDeg: round(bankDeg, 2),
    bankYawDeg: round(bankYawDeg, 2),
    turnDirection,
    turnDurationSec: turnDuration,
    turnRemainingSec: round(turnRemaining, 4),
    turnCount: current.turnCount,
    turnActive,
    turnProgress: round(turnProgress, 4),
    lastSample: {
      pitchDeg: lastSample.pitchDeg,
      yawDeg: lastSample.yawDeg,
      rollDeg: lastSample.rollDeg,
      verticalG: lastSample.verticalG,
    },
  };
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 5. Presentation helpers & markup
 * ───────────────────────────────────────────────────────────────────────────── */

export function formatLux(lux) {
  const value = clampLux(lux);
  if (value < 10) return `${round(value, 1)} lx`;
  if (value < 1000) return `${Math.round(value)} lx`;
  return `${Math.round(value).toString().replace(/\B(?=(\d{3})+(?!\d))/g, ',')} lx`;
}

export function formatNits(nits) {
  const value = clamp(Math.round(finiteNumber(nits, MIN_OLED_NITS)), MIN_OLED_NITS, MAX_OLED_NITS);
  return `${value} nits`;
}

export function computeTravelLayout(width = 960, height = 420) {
  const w = Math.max(280, Math.round(finiteNumber(width, 960)));
  const h = Math.max(200, Math.round(finiteNumber(height, 420)));
  const narrow = w < 620;
  const pad = Math.round(clamp(w * 0.018, 8, 16));
  const gap = Math.round(clamp(w * 0.012, 6, 12));
  const paneW = Math.max(80, (w - pad * 2 - gap) / 2);
  const paneH = Math.max(120, h - pad * 2);
  return {
    width: w,
    height: h,
    narrow,
    pad,
    gap,
    left: { x: pad, y: pad, w: paneW, h: paneH },
    right: { x: pad + paneW + gap, y: pad, w: paneW, h: paneH },
    horizonRatio: 0.46,
  };
}

function renderModePill(mode, active) {
  return `<button type="button" class="tmd-pill${active ? ' is-active' : ''}" data-tmd-action="set-vehicle" data-tmd-vehicle="${escapeHtml(mode.id)}" aria-pressed="${active ? 'true' : 'false'}" title="${escapeHtml(mode.blurb)}">
        <span class="tmd-pill-icon" aria-hidden="true">${escapeHtml(mode.icon)}</span>
        <span class="tmd-pill-copy"><b>${escapeHtml(mode.shortLabel)}</b><i>${escapeHtml(mode.cabin)}</i></span>
      </button>`;
}

function renderLuxPreset(key, label, lux, active) {
  return `<button type="button" class="tmd-preset${active ? ' is-active' : ''}" data-tmd-action="set-lux" data-tmd-lux="${lux}" aria-pressed="${active ? 'true' : 'false'}">
        <span>${escapeHtml(label)}</span><b>${escapeHtml(formatLux(lux))}</b>
      </button>`;
}

/**
 * Builds the obsidian-glass travel lab markup for a snapshot. Headless-safe & pure.
 */
export function buildTravelModeMarkup(snapshot = {}) {
  const snap = snapshot && typeof snapshot === 'object' ? snapshot : {};
  const mode = resolveVehicleMode(snap.vehicleId, VEHICLE_MODES[DEFAULT_VEHICLE_ID]);
  const turbulence = clamp(finiteNumber(snap.turbulence, 0.55), 0, 1);
  const lux = clampLux(snap.lux ?? 400);
  const policy = resolveLuxPolicy(snap.policyId ?? snap.policy ?? DEFAULT_LUX_POLICY);
  const dim = snap.dimming && typeof snap.dimming === 'object'
    ? snap.dimming
    : computeLuxDimming(lux, policy.id);
  const endurance = snap.endurance && typeof snap.endurance === 'object'
    ? snap.endurance
    : estimateFlightEndurance({ dimmingLevel: dim.dimmingLevel });
  const seatOn = finiteNumber(snap.seatPowerWatts, 0) > 0;
  const segments = Array.from({ length: 6 }, (_, i) => {
    const lit = i <= dim.dimmingLevel;
    return `<span class="tmd-seg${lit ? ' is-lit' : ''}" data-tmd-seg="${i}" aria-hidden="true"></span>`;
  }).join('');

  return `
  <section class="tmd-demo" data-tmd-root aria-label="Interactive travel and airplane 3DoF turbulence stabilizer and ambient lux auto-dimmer lab">
    <header class="tmd-head">
      <div class="tmd-head-copy">
        <span class="tmd-kicker">WAVE 9 · TRAVEL LAB · 3DoF HORIZON LOCK</span>
        <h3 class="tmd-title">Travel Mode <em>&amp;</em> Cabin Stabilizer</h3>
        <p class="tmd-sub">Cabin vibration, rail chatter and banked turns are compared side by side: the raw feed shakes and drifts while Blood Aura's 3DoF horizon-locked screen stays rock solid inside its smooth-follow deadband. Below, an ambient lux sensor drives the 5-level electrochromic film and 40–1050 nit Micro-OLED panel across six decades of light.</p>
      </div>
      <div class="tmd-badges">
        <span class="tmd-badge tmd-badge-accent" data-tmd-vehicle-label>${escapeHtml(mode.label)}</span>
        <span class="tmd-badge">70° FOV · 3DoF</span>
        <span class="tmd-badge">4,455 mAh · 34.84 Wh · 57W PD</span>
      </div>
    </header>

    <div class="tmd-vehicle-bar">
      <div class="tmd-pills" role="group" aria-label="Vehicle mode">
        ${VEHICLE_ORDER.map((id) => renderModePill(VEHICLE_MODES[id], id === mode.id)).join('')}
      </div>
      <p class="tmd-vehicle-blurb" data-tmd-vehicle-blurb>${escapeHtml(mode.blurb)}</p>
    </div>

    <div class="tmd-toolbar">
      <label class="tmd-slider-row tmd-slider-turb" for="tmd-turbulence-range">
        <span class="tmd-slider-label">Turbulence Intensity <b data-tmd-turbulence-out>${Math.round(turbulence * 100)}%</b></span>
        <input id="tmd-turbulence-range" class="tmd-range" type="range" min="0" max="100" step="1" value="${Math.round(turbulence * 100)}" data-tmd-input="turbulence" aria-label="Turbulence intensity percent">
      </label>
      <button type="button" class="tmd-btn tmd-btn-turn" data-tmd-action="bank-turn" title="Simulate a cabin banked turn">
        <span class="tmd-btn-dot" aria-hidden="true"></span>
        <span>Trigger Banked Turn</span>
      </button>
      <span class="tmd-state-chip" data-tmd-state-badge>TURN READY</span>
    </div>

    <div class="tmd-stage" data-tmd-stage>
      <canvas class="tmd-canvas" data-tmd-canvas tabindex="0" role="img" aria-label="Split view: left raw unstabilized shaking cabin view, right Blood Aura 3DoF horizon-locked level cinema screen."></canvas>
      <div class="tmd-pane-label tmd-pane-label-raw" aria-hidden="true"><span>RAW · UNSTABILIZED</span><i>cabin vibration + bank</i></div>
      <div class="tmd-pane-label tmd-pane-label-locked" aria-hidden="true"><span>BLOOD AURA · 3DoF HORIZON LOCK</span><i>deadband smooth-follow</i></div>
    </div>

    <div class="tmd-strip" aria-label="Live stabilization telemetry">
      <div class="tmd-stat tmd-stat-good"><span>JITTER REDUCTION</span><b data-tmd-jitter-reduction>—</b><i>vs raw feed</i></div>
      <div class="tmd-stat"><span>COMFORT SCORE</span><b data-tmd-comfort>—</b><i data-tmd-comfort-band>—</i></div>
      <div class="tmd-stat"><span>RAW JITTER</span><b data-tmd-raw-jitter>—</b><i>deg RMS</i></div>
      <div class="tmd-stat"><span>LOCKED JITTER</span><b data-tmd-locked-jitter>—</b><i>deg RMS</i></div>
      <div class="tmd-stat"><span>BANK ANGLE</span><b data-tmd-bank>0.0°</b><i data-tmd-turn-label>level</i></div>
      <div class="tmd-stat"><span>RAW TILT</span><b data-tmd-raw-tilt>0.0°</b><i>peak hold</i></div>
    </div>

    <div class="tmd-grid">
      <section class="tmd-panel tmd-panel-lux" aria-label="Log-lux electrochromic auto-dimmer bench">
        <div class="tmd-panel-head">
          <h4 class="tmd-panel-title">Log-Lux Auto-Dimmer Bench</h4>
          <span class="tmd-panel-tag" data-tmd-lux-label>${escapeHtml(formatLux(lux))}</span>
        </div>
        <label class="tmd-slider-row tmd-slider-lux" for="tmd-lux-range">
          <span class="tmd-slider-label">Ambient Light <b data-tmd-lux-out>${escapeHtml(formatLux(lux))}</b></span>
          <input id="tmd-lux-range" class="tmd-range tmd-range-lux" type="range" min="0" max="100" step="0.5" value="${luxToSlider(lux)}" data-tmd-input="lux" aria-label="Ambient light in lux, logarithmic scale">
          <span class="tmd-range-scale" aria-hidden="true"><i>0.1 lx</i><i>1</i><i>100</i><i>10k</i><i>100k lx</i></span>
        </label>
        <div class="tmd-presets" role="group" aria-label="Ambient light presets">
          ${renderLuxPreset('bedroom', 'Dark Bedroom', 1, Math.abs(lux - 1) < 0.05)}
          ${renderLuxPreset('office', 'Office', 400, Math.abs(lux - 400) < 0.05)}
          ${renderLuxPreset('sun', 'Direct Sun', 85000, Math.abs(lux - 85000) < 50)}
        </div>
        <div class="tmd-policy-row">
          <span class="tmd-row-label">OPTICS POLICY</span>
          <div class="tmd-policy-pills" role="group" aria-label="Optics dimming policy">
            ${LUX_POLICY_ORDER.map((id) => {
              const p = LUX_DIMMING_POLICIES[id];
              return `<button type="button" class="tmd-policy${p.id === policy.id ? ' is-active' : ''}" data-tmd-action="set-policy" data-tmd-policy="${escapeHtml(p.id)}" aria-pressed="${p.id === policy.id ? 'true' : 'false'}" title="${escapeHtml(p.blurb)}">${escapeHtml(p.label)}</button>`;
            }).join('')}
          </div>
        </div>
        <div class="tmd-lux-readouts">
          <div class="tmd-lux-card tmd-lux-card-opacity">
            <span>ELECTROCHROMIC FILM</span>
            <div class="tmd-lux-figure"><b data-tmd-dim-level>${dim.dimmingLevel}</b><i>/ 5</i></div>
            <div class="tmd-segs" data-tmd-segs role="img" aria-label="Electrochromic dimming level ${dim.dimmingLevel} of 5">${segments}</div>
            <small data-tmd-dim-label>${escapeHtml(dim.dimmingLabel)}</small>
          </div>
          <div class="tmd-lux-card">
            <span>MICRO-OLED PANEL</span>
            <div class="tmd-lux-figure"><b data-tmd-nits>${dim.oledNits}</b><i>nits</i></div>
            <div class="tmd-nits-bar" aria-hidden="true"><span data-tmd-nits-bar style="width:${round(clamp((dim.oledNits - MIN_OLED_NITS) / (MAX_OLED_NITS - MIN_OLED_NITS), 0, 1) * 100, 1)}%"></span></div>
            <small>40 – 1050 nit additive Micro-OLED</small>
          </div>
          <div class="tmd-lux-card">
            <span>EFFECTIVE CONTRAST</span>
            <div class="tmd-lux-figure"><b data-tmd-contrast>${dim.contrastRatio.toFixed(2)}</b><i>: 1</i></div>
            <div class="tmd-safety" data-tmd-safety data-level="${dim.dimmingLevel}">${escapeHtml(dim.safetyBadge)}</div>
            <small data-tmd-policy-label>${escapeHtml(policy.label)}</small>
          </div>
        </div>
      </section>

      <section class="tmd-panel tmd-panel-flight" aria-label="Compute Puck flight endurance estimate">
        <div class="tmd-panel-head">
          <h4 class="tmd-panel-title">Flight Endurance</h4>
          <span class="tmd-panel-tag" data-tmd-endurance-badge>${escapeHtml(endurance.badge)}</span>
        </div>
        <div class="tmd-flight-route">
          <div class="tmd-flight-origin"><span>PACK</span><b>34.84 Wh</b><i>4,455 mAh · 7.82 V</i></div>
          <div class="tmd-flight-line" aria-hidden="true"><span></span></div>
          <div class="tmd-flight-dest"><span>ENDURANCE</span><b data-tmd-endurance>${escapeHtml(endurance.enduranceLabel)}</b><i>${escapeHtml(String(endurance.flightHours))}h flight</i></div>
        </div>
        <div class="tmd-flight-grid">
          <div><span>FLIGHT TIME</span><b data-tmd-flight-hours>${escapeHtml(String(endurance.flightHours))}h</b></div>
          <div><span>PANEL DRAW</span><b data-tmd-total-drain>${Number(endurance.totalDrainWatts).toFixed(2)} W</b></div>
          <div><span>NET BATTERY</span><b data-tmd-net-drain>${Number(endurance.netBatteryDrainWatts).toFixed(2)} W</b></div>
          <div><span>LANDING</span><b data-tmd-landing-pct>${escapeHtml(String(endurance.landingBatteryPct))}%</b></div>
        </div>
        <div class="tmd-flight-meter" aria-hidden="true"><span data-tmd-flight-meter style="width:${clamp(endurance.landingBatteryPct, 0, 100)}%"></span></div>
        <div class="tmd-flight-foot">
          <button type="button" class="tmd-btn tmd-btn-seat${seatOn ? ' is-on' : ''}" data-tmd-action="toggle-seat-power" aria-pressed="${seatOn ? 'true' : 'false'}">
            <span class="tmd-btn-dot" aria-hidden="true"></span>
            <span>Seat 57W PD Pass-Through · <b data-tmd-seat-power>${seatOn ? 'ON' : 'OFF'}</b></span>
          </button>
          <span class="tmd-flight-meta" data-tmd-endurance-meta>${escapeHtml(endurance.batteryOnlyEnduranceLabel)} on battery · 57W max PD</span>
        </div>
      </section>
    </div>

    <div class="tmd-hint">Switch vehicles and drag turbulence · Trigger Banked Turn to watch horizon lock cancel the bank · Slide six decades of ambient light to drive electrochromic opacity and OLED nits</div>
    <div class="tmd-sr" data-tmd-live aria-live="polite" aria-atomic="true"></div>
  </section>`;
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 6. Scoped obsidian-glass stylesheet
 * ───────────────────────────────────────────────────────────────────────────── */

export const TRAVEL_CSS = `
/* Blood Aura — Travel Mode Demo */
.tmd-demo {
  --tmd-void: #05050a;
  --tmd-panel: rgba(11, 12, 22, 0.86);
  --tmd-panel-2: rgba(18, 19, 34, 0.78);
  --tmd-line: rgba(255, 255, 255, 0.1);
  --tmd-line-strong: rgba(255, 255, 255, 0.18);
  --tmd-ink: var(--ink, #f8f6fb);
  --tmd-muted: var(--muted, #a39fb0);
  --tmd-crimson: var(--crimson, #ff3b5c);
  --tmd-cyan: var(--cyan, #38bdf8);
  --tmd-amber: #f59e0b;
  --tmd-green: #34d399;
  position: relative;
  box-sizing: border-box;
  width: 100%;
  max-width: 1180px;
  margin: 0 auto;
  padding: clamp(16px, 2.4vw, 28px);
  border-radius: 24px;
  border: 1px solid var(--tmd-line);
  background:
    radial-gradient(120% 85% at 8% -10%, rgba(255, 59, 92, 0.13), transparent 52%),
    radial-gradient(95% 80% at 96% 0%, rgba(56, 189, 248, 0.12), transparent 50%),
    linear-gradient(160deg, #0a0a14 0%, #080810 46%, #05050a 100%);
  color: var(--tmd-ink);
  font-family: ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
  font-size: 14px;
  line-height: 1.45;
  box-shadow: 0 28px 70px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.06);
  overflow: hidden;
  isolation: isolate;
}
.tmd-demo *, .tmd-demo *::before, .tmd-demo *::after { box-sizing: border-box; }
.tmd-demo ::selection { background: rgba(255, 59, 92, 0.35); }

.tmd-head { display: flex; flex-wrap: wrap; gap: 14px 22px; align-items: flex-start; justify-content: space-between; margin-bottom: 18px; }
.tmd-head-copy { min-width: 240px; flex: 1 1 440px; }
.tmd-kicker { display: inline-flex; align-items: center; gap: 8px; font-size: 10.5px; font-weight: 700; letter-spacing: 0.16em; text-transform: uppercase; color: var(--tmd-cyan); }
.tmd-kicker::before { content: ""; width: 18px; height: 1px; background: linear-gradient(90deg, var(--tmd-crimson), var(--tmd-cyan)); }
.tmd-title { margin: 6px 0 8px; font-size: clamp(22px, 3.2vw, 32px); font-weight: 800; letter-spacing: -0.02em; line-height: 1.08; }
.tmd-title em { font-style: normal; color: var(--tmd-crimson); }
.tmd-sub { margin: 0; max-width: 720px; color: var(--tmd-muted); font-size: 13px; line-height: 1.6; }
.tmd-badges { display: flex; flex-wrap: wrap; gap: 8px; justify-content: flex-end; }
.tmd-badge { display: inline-flex; align-items: center; padding: 5px 10px; border-radius: 999px; border: 1px solid var(--tmd-line); background: rgba(255, 255, 255, 0.035); font-size: 10.5px; font-weight: 700; letter-spacing: 0.07em; color: var(--tmd-muted); text-transform: uppercase; white-space: nowrap; }
.tmd-badge-accent { color: var(--tmd-ink); border-color: rgba(255, 59, 92, 0.45); background: rgba(255, 59, 92, 0.12); }

.tmd-vehicle-bar { display: flex; flex-wrap: wrap; gap: 12px 18px; align-items: center; justify-content: space-between; margin-bottom: 14px; }
.tmd-pills { display: flex; flex-wrap: wrap; gap: 8px; }
.tmd-pill { appearance: none; display: inline-flex; align-items: center; gap: 9px; padding: 8px 12px 8px 10px; border-radius: 13px; border: 1px solid var(--tmd-line); background: rgba(255, 255, 255, 0.03); color: var(--tmd-muted); font: inherit; cursor: pointer; transition: border-color 0.18s ease, background 0.18s ease, transform 0.18s ease, color 0.18s ease; text-align: left; }
.tmd-pill:hover { border-color: var(--tmd-line-strong); background: rgba(255, 255, 255, 0.06); color: var(--tmd-ink); transform: translateY(-1px); }
.tmd-pill.is-active { border-color: rgba(255, 59, 92, 0.55); background: linear-gradient(160deg, rgba(255, 59, 92, 0.18), rgba(56, 189, 248, 0.08)); color: var(--tmd-ink); box-shadow: 0 6px 20px rgba(255, 59, 92, 0.16); }
.tmd-pill-icon { display: inline-flex; align-items: center; justify-content: center; width: 28px; height: 28px; border-radius: 9px; background: rgba(0, 0, 0, 0.35); font-size: 15px; }
.tmd-pill-copy { display: flex; flex-direction: column; line-height: 1.15; }
.tmd-pill-copy b { font-size: 12px; font-weight: 700; letter-spacing: 0.02em; }
.tmd-pill-copy i { font-style: normal; font-size: 9.5px; color: var(--tmd-muted); letter-spacing: 0.04em; }
.tmd-vehicle-blurb { margin: 0; flex: 1 1 240px; max-width: 440px; color: var(--tmd-muted); font-size: 11.5px; text-align: right; }

.tmd-toolbar { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; margin-bottom: 12px; padding: 10px 12px; border-radius: 14px; border: 1px solid var(--tmd-line); background: rgba(255, 255, 255, 0.025); }
.tmd-slider-row { display: flex; flex-direction: column; gap: 6px; min-width: 180px; }
.tmd-slider-turb { flex: 1 1 240px; max-width: 420px; }
.tmd-slider-label { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; font-size: 10.5px; font-weight: 700; letter-spacing: 0.1em; text-transform: uppercase; color: var(--tmd-muted); }
.tmd-slider-label b { color: var(--tmd-ink); font-size: 12px; letter-spacing: 0.02em; font-variant-numeric: tabular-nums; }
.tmd-range { -webkit-appearance: none; appearance: none; width: 100%; height: 22px; margin: 0; background: transparent; cursor: pointer; }
.tmd-range::-webkit-slider-runnable-track { height: 5px; border-radius: 999px; background: linear-gradient(90deg, rgba(56, 189, 248, 0.55), rgba(255, 59, 92, 0.75)); }
.tmd-range::-moz-range-track { height: 5px; border-radius: 999px; background: linear-gradient(90deg, rgba(56, 189, 248, 0.55), rgba(255, 59, 92, 0.75)); }
.tmd-range::-webkit-slider-thumb { -webkit-appearance: none; appearance: none; width: 16px; height: 16px; margin-top: -5.5px; border-radius: 50%; background: #fff; border: 2px solid var(--tmd-crimson); box-shadow: 0 0 0 4px rgba(255, 59, 92, 0.18); }
.tmd-range::-moz-range-thumb { width: 14px; height: 14px; border-radius: 50%; background: #fff; border: 2px solid var(--tmd-crimson); box-shadow: 0 0 0 4px rgba(255, 59, 92, 0.18); }
.tmd-range-lux::-webkit-slider-runnable-track { background: linear-gradient(90deg, #0b1220 0%, #1e293b 18%, #f59e0b 58%, #fff7d6 100%); }
.tmd-range-lux::-moz-range-track { background: linear-gradient(90deg, #0b1220 0%, #1e293b 18%, #f59e0b 58%, #fff7d6 100%); }

.tmd-btn { appearance: none; display: inline-flex; align-items: center; gap: 8px; padding: 9px 14px; border-radius: 11px; border: 1px solid var(--tmd-line-strong); background: rgba(255, 255, 255, 0.05); color: var(--tmd-ink); font: inherit; font-size: 12px; font-weight: 700; letter-spacing: 0.02em; cursor: pointer; transition: border-color 0.18s ease, background 0.18s ease, transform 0.18s ease; white-space: nowrap; }
.tmd-btn:hover { background: rgba(255, 255, 255, 0.09); border-color: rgba(255, 255, 255, 0.3); transform: translateY(-1px); }
.tmd-btn:active { transform: translateY(0) scale(0.985); }
.tmd-btn:focus-visible, .tmd-pill:focus-visible, .tmd-preset:focus-visible, .tmd-policy:focus-visible, .tmd-canvas:focus-visible { outline: 2px solid var(--tmd-cyan); outline-offset: 2px; }
.tmd-btn-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--tmd-muted); box-shadow: 0 0 0 3px rgba(255, 255, 255, 0.05); }
.tmd-btn-turn .tmd-btn-dot { background: var(--tmd-crimson); box-shadow: 0 0 10px rgba(255, 59, 92, 0.8); }
.tmd-btn-turn.is-active { border-color: rgba(255, 59, 92, 0.6); background: rgba(255, 59, 92, 0.14); }
.tmd-btn-seat { font-size: 11px; padding: 7px 11px; }
.tmd-btn-seat.is-on { border-color: rgba(52, 211, 153, 0.55); background: rgba(52, 211, 153, 0.12); }
.tmd-btn-seat.is-on .tmd-btn-dot { background: var(--tmd-green); box-shadow: 0 0 10px rgba(52, 211, 153, 0.8); }
.tmd-state-chip { margin-left: auto; padding: 5px 10px; border-radius: 999px; border: 1px solid rgba(56, 189, 248, 0.3); background: rgba(56, 189, 248, 0.08); color: var(--tmd-cyan); font-size: 10px; font-weight: 700; letter-spacing: 0.1em; white-space: nowrap; }
.tmd-state-chip.is-turning { border-color: rgba(255, 59, 92, 0.45); background: rgba(255, 59, 92, 0.12); color: #ff8fa0; }

.tmd-stage { position: relative; border-radius: 18px; border: 1px solid var(--tmd-line); background: #05060c; overflow: hidden; box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.05), 0 18px 44px rgba(0, 0, 0, 0.45); }
.tmd-canvas { display: block; width: 100%; height: clamp(240px, 34vw, 380px); touch-action: pan-y; }
.tmd-pane-label { position: absolute; top: 12px; display: flex; flex-direction: column; gap: 2px; padding: 6px 10px; border-radius: 9px; background: rgba(5, 6, 12, 0.68); border: 1px solid rgba(255, 255, 255, 0.12); backdrop-filter: blur(8px); pointer-events: none; }
.tmd-pane-label span { font-size: 9.5px; font-weight: 800; letter-spacing: 0.12em; }
.tmd-pane-label i { font-style: normal; font-size: 9px; color: var(--tmd-muted); letter-spacing: 0.04em; }
.tmd-pane-label-raw { left: 16px; border-color: rgba(255, 59, 92, 0.42); }
.tmd-pane-label-raw span { color: #ff8fa0; }
.tmd-pane-label-locked { right: 16px; border-color: rgba(56, 189, 248, 0.45); text-align: right; }
.tmd-pane-label-locked span { color: #7dd3fc; }

.tmd-strip { display: grid; grid-template-columns: repeat(6, minmax(0, 1fr)); gap: 8px; margin-top: 12px; }
.tmd-stat { display: flex; flex-direction: column; gap: 1px; padding: 9px 11px; border-radius: 12px; border: 1px solid var(--tmd-line); background: rgba(255, 255, 255, 0.028); min-width: 0; }
.tmd-stat span { font-size: 9px; font-weight: 700; letter-spacing: 0.1em; color: var(--tmd-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.tmd-stat b { font-size: 17px; font-weight: 800; letter-spacing: -0.01em; font-variant-numeric: tabular-nums; white-space: nowrap; }
.tmd-stat i { font-style: normal; font-size: 9.5px; color: var(--tmd-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.tmd-stat-good b { color: var(--tmd-green); }

.tmd-grid { display: grid; grid-template-columns: minmax(0, 1.55fr) minmax(0, 1fr); gap: 12px; margin-top: 12px; align-items: stretch; }
.tmd-panel { border-radius: 16px; border: 1px solid var(--tmd-line); background: var(--tmd-panel); padding: 14px; min-width: 0; }
.tmd-panel-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-bottom: 12px; }
.tmd-panel-title { margin: 0; font-size: 13px; font-weight: 800; letter-spacing: -0.01em; }
.tmd-panel-tag { padding: 4px 8px; border-radius: 999px; border: 1px solid var(--tmd-line); background: rgba(255, 255, 255, 0.04); font-size: 10px; font-weight: 700; letter-spacing: 0.06em; color: var(--tmd-muted); white-space: nowrap; }

.tmd-slider-lux { margin-bottom: 12px; }
.tmd-range-scale { display: flex; justify-content: space-between; font-size: 9px; color: var(--tmd-muted); letter-spacing: 0.03em; }
.tmd-range-scale i { font-style: normal; }
.tmd-presets { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; margin-bottom: 12px; }
.tmd-preset { appearance: none; display: flex; flex-direction: column; gap: 1px; align-items: flex-start; padding: 8px 10px; border-radius: 11px; border: 1px solid var(--tmd-line); background: rgba(255, 255, 255, 0.03); color: var(--tmd-muted); font: inherit; cursor: pointer; text-align: left; transition: border-color 0.18s ease, background 0.18s ease; }
.tmd-preset span { font-size: 10px; letter-spacing: 0.02em; }
.tmd-preset b { font-size: 12.5px; color: var(--tmd-ink); font-variant-numeric: tabular-nums; }
.tmd-preset:hover { border-color: var(--tmd-line-strong); background: rgba(255, 255, 255, 0.06); }
.tmd-preset.is-active { border-color: rgba(245, 158, 11, 0.55); background: rgba(245, 158, 11, 0.1); color: var(--tmd-ink); }

.tmd-policy-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-bottom: 12px; }
.tmd-row-label { font-size: 9px; font-weight: 700; letter-spacing: 0.12em; color: var(--tmd-muted); }
.tmd-policy-pills { display: flex; flex-wrap: wrap; gap: 6px; }
.tmd-policy { appearance: none; padding: 5px 9px; border-radius: 999px; border: 1px solid var(--tmd-line); background: transparent; color: var(--tmd-muted); font: inherit; font-size: 10px; font-weight: 700; cursor: pointer; transition: border-color 0.18s ease, background 0.18s ease, color 0.18s ease; }
.tmd-policy:hover { color: var(--tmd-ink); border-color: var(--tmd-line-strong); }
.tmd-policy.is-active { color: var(--tmd-ink); border-color: rgba(56, 189, 248, 0.55); background: rgba(56, 189, 248, 0.12); }

.tmd-lux-readouts { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.tmd-lux-card { display: flex; flex-direction: column; gap: 4px; padding: 10px; border-radius: 12px; border: 1px solid var(--tmd-line); background: var(--tmd-panel-2); min-width: 0; }
.tmd-lux-card > span { font-size: 8.5px; font-weight: 700; letter-spacing: 0.1em; color: var(--tmd-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.tmd-lux-card small { font-size: 9.5px; color: var(--tmd-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.tmd-lux-figure { display: flex; align-items: baseline; gap: 4px; }
.tmd-lux-figure b { font-size: 24px; font-weight: 800; letter-spacing: -0.03em; line-height: 1.05; font-variant-numeric: tabular-nums; }
.tmd-lux-figure i { font-style: normal; font-size: 10px; color: var(--tmd-muted); }
.tmd-segs { display: grid; grid-template-columns: repeat(6, 1fr); gap: 3px; margin: 2px 0; }
.tmd-seg { height: 6px; border-radius: 999px; background: rgba(255, 255, 255, 0.08); transition: background 0.2s ease, box-shadow 0.2s ease; }
.tmd-seg.is-lit { background: linear-gradient(90deg, #ff3b5c, #ff7a59); box-shadow: 0 0 8px rgba(255, 59, 92, 0.45); }
.tmd-nits-bar { height: 6px; border-radius: 999px; background: rgba(255, 255, 255, 0.08); overflow: hidden; margin: 2px 0; }
.tmd-nits-bar span { display: block; height: 100%; border-radius: inherit; background: linear-gradient(90deg, #38bdf8, #f8fafc); transition: width 0.24s ease; }
.tmd-safety { display: inline-flex; align-items: center; align-self: flex-start; padding: 3px 7px; border-radius: 6px; border: 1px solid rgba(56, 189, 248, 0.3); background: rgba(56, 189, 248, 0.08); color: #7dd3fc; font-size: 8.5px; font-weight: 800; letter-spacing: 0.07em; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 100%; }
.tmd-safety[data-level="5"] { border-color: rgba(255, 59, 92, 0.45); background: rgba(255, 59, 92, 0.12); color: #ff9aa9; }
.tmd-safety[data-level="0"] { border-color: rgba(52, 211, 153, 0.35); background: rgba(52, 211, 153, 0.08); color: #86efac; }

.tmd-flight-route { display: flex; align-items: center; gap: 10px; padding: 10px 12px; border-radius: 12px; border: 1px solid var(--tmd-line); background: linear-gradient(160deg, rgba(255, 59, 92, 0.07), rgba(56, 189, 248, 0.06)); margin-bottom: 10px; }
.tmd-flight-origin, .tmd-flight-dest { display: flex; flex-direction: column; gap: 1px; min-width: 0; }
.tmd-flight-dest { text-align: right; margin-left: auto; }
.tmd-flight-origin span, .tmd-flight-dest span { font-size: 8.5px; font-weight: 700; letter-spacing: 0.12em; color: var(--tmd-muted); }
.tmd-flight-origin b, .tmd-flight-dest b { font-size: 20px; font-weight: 800; letter-spacing: -0.02em; font-variant-numeric: tabular-nums; white-space: nowrap; }
.tmd-flight-origin i, .tmd-flight-dest i { font-style: normal; font-size: 9.5px; color: var(--tmd-muted); }
.tmd-flight-line { flex: 1 1 30px; height: 1px; background: linear-gradient(90deg, rgba(255, 59, 92, 0.6), rgba(56, 189, 248, 0.6)); position: relative; }
.tmd-flight-line span { position: absolute; right: -1px; top: -3px; width: 7px; height: 7px; border-radius: 50%; background: var(--tmd-cyan); box-shadow: 0 0 10px rgba(56, 189, 248, 0.85); }
.tmd-flight-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 7px; margin-bottom: 10px; }
.tmd-flight-grid > div { display: flex; flex-direction: column; gap: 1px; padding: 8px 10px; border-radius: 10px; border: 1px solid var(--tmd-line); background: rgba(255, 255, 255, 0.028); min-width: 0; }
.tmd-flight-grid span { font-size: 8.5px; font-weight: 700; letter-spacing: 0.1em; color: var(--tmd-muted); }
.tmd-flight-grid b { font-size: 13.5px; font-weight: 800; font-variant-numeric: tabular-nums; }
.tmd-flight-meter { height: 7px; border-radius: 999px; background: rgba(255, 255, 255, 0.08); overflow: hidden; margin-bottom: 11px; }
.tmd-flight-meter span { display: block; height: 100%; border-radius: inherit; background: linear-gradient(90deg, var(--tmd-crimson), var(--tmd-amber), var(--tmd-green)); transition: width 0.24s ease; }
.tmd-flight-foot { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
.tmd-flight-meta { font-size: 9.5px; color: var(--tmd-muted); }

.tmd-hint { margin-top: 12px; font-size: 10.5px; color: var(--tmd-muted); text-align: center; letter-spacing: 0.02em; }
.tmd-sr { position: absolute; width: 1px; height: 1px; padding: 0; margin: -1px; overflow: hidden; clip: rect(0, 0, 0, 0); white-space: nowrap; border: 0; }

@media (max-width: 900px) {
  .tmd-strip { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .tmd-grid { grid-template-columns: minmax(0, 1fr); }
  .tmd-vehicle-blurb { text-align: left; max-width: none; }
}
@media (max-width: 560px) {
  .tmd-demo { padding: 14px; border-radius: 18px; }
  .tmd-strip { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .tmd-lux-readouts { grid-template-columns: minmax(0, 1fr); }
  .tmd-presets { grid-template-columns: minmax(0, 1fr); }
  .tmd-pane-label { padding: 5px 7px; max-width: 44%; }
  .tmd-pane-label span { font-size: 8px; }
  .tmd-pane-label i { display: none; }
  .tmd-state-chip { margin-left: 0; }
  .tmd-pill { flex: 1 1 130px; }
}
@media (prefers-reduced-motion: reduce) {
  .tmd-demo *, .tmd-demo *::before, .tmd-demo *::after { transition: none !important; animation: none !important; scroll-behavior: auto !important; }
}
`;

/* ─────────────────────────────────────────────────────────────────────────────
 * 7. Style injection & canvas rendering
 * ───────────────────────────────────────────────────────────────────────────── */

export function ensureTravelModeStyles(doc, fallbackParent) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(TRAVEL_STYLE_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = TRAVEL_STYLE_ID;
    style.setAttribute?.('data-tmd-styles', '');
    style.textContent = TRAVEL_CSS;
    const target = doc.head || doc.documentElement || fallbackParent || doc.body;
    if (target && typeof target.appendChild === 'function') target.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

function roundedRectPath(ctx, x, y, w, h, r) {
  const radius = Math.max(0, Math.min(r, w / 2, h / 2));
  ctx.beginPath();
  ctx.moveTo(x + radius, y);
  ctx.lineTo(x + w - radius, y);
  ctx.quadraticCurveTo(x + w, y, x + w, y + radius);
  ctx.lineTo(x + w, y + h - radius);
  ctx.quadraticCurveTo(x + w, y + h, x + w - radius, y + h);
  ctx.lineTo(x + radius, y + h);
  ctx.quadraticCurveTo(x, y + h, x, y + h - radius);
  ctx.lineTo(x, y + radius);
  ctx.quadraticCurveTo(x, y, x + radius, y);
  ctx.closePath();
}

function drawSkyPane(ctx, pane, layout, tilt, palette) {
  const cx = pane.x + pane.w / 2;
  const cy = pane.y + pane.h * layout.horizonRatio;
  ctx.save();
  roundedRectPath(ctx, pane.x, pane.y, pane.w, pane.h, 16);
  ctx.clip();
  const bg = ctx.createLinearGradient(pane.x, pane.y, pane.x, pane.y + pane.h);
  bg.addColorStop(0, '#070812');
  bg.addColorStop(1, '#04040a');
  ctx.fillStyle = bg;
  ctx.fillRect(pane.x, pane.y, pane.w, pane.h);

  const rollRad = degToRad(clamp(tilt.rollDeg, -45, 45));
  const pitchShift = clamp(tilt.pitchDeg, -30, 30) * 2.2;
  const yawShift = clamp(tilt.yawDeg, -40, 40) * 1.6;
  ctx.save();
  ctx.translate(cx - yawShift * 0.35, cy + pitchShift);
  ctx.rotate(rollRad);

  const sky = ctx.createLinearGradient(0, -pane.h * 1.4, 0, 0);
  sky.addColorStop(0, palette.skyTop);
  sky.addColorStop(0.55, palette.skyMid);
  sky.addColorStop(1, palette.skyLow);
  ctx.fillStyle = sky;
  ctx.fillRect(-pane.w * 1.8, -pane.h * 1.8, pane.w * 3.6, pane.h * 1.8);

  const glowX = pane.w * 0.22;
  const glow = ctx.createRadialGradient(glowX, -pane.h * 0.16, 0, glowX, -pane.h * 0.16, pane.w * 0.7);
  glow.addColorStop(0, palette.glow);
  glow.addColorStop(1, 'rgba(0, 0, 0, 0)');
  ctx.fillStyle = glow;
  ctx.fillRect(-pane.w * 1.8, -pane.h * 1.8, pane.w * 3.6, pane.h * 1.8);

  const ground = ctx.createLinearGradient(0, 0, 0, pane.h * 1.6);
  ground.addColorStop(0, palette.groundTop);
  ground.addColorStop(1, palette.groundBottom);
  ctx.fillStyle = ground;
  ctx.fillRect(-pane.w * 1.8, 0, pane.w * 3.6, pane.h * 1.8);

  // Distant terrain / cloud bank silhouettes.
  ctx.fillStyle = palette.silhouette;
  for (let i = 0; i < 9; i += 1) {
    const bw = pane.w * (0.18 + ((i * 37) % 13) / 70);
    const bh = pane.h * (0.04 + ((i * 29) % 11) / 120);
    const bx = -pane.w * 1.2 + i * (pane.w * 0.28);
    ctx.fillRect(bx, -bh, bw, bh);
  }

  ctx.strokeStyle = palette.horizon;
  ctx.lineWidth = 2;
  ctx.beginPath();
  ctx.moveTo(-pane.w * 1.8, 0);
  ctx.lineTo(pane.w * 1.8, 0);
  ctx.stroke();

  ctx.restore();
  ctx.restore();
}

function renderRawPane(ctx, pane, layout, snapshot) {
  const raw = snapshot.raw;
  drawSkyPane(ctx, pane, layout, raw, {
    skyTop: '#1c1024',
    skyMid: '#4a1425',
    skyLow: '#ff5464',
    glow: 'rgba(255, 170, 120, 0.42)',
    groundTop: '#180a14',
    groundBottom: '#04040a',
    silhouette: 'rgba(6, 6, 16, 0.7)',
    horizon: 'rgba(255, 120, 132, 0.85)',
  });

  const cx = pane.x + pane.w / 2;
  const cy = pane.y + pane.h / 2;

  ctx.save();
  roundedRectPath(ctx, pane.x, pane.y, pane.w, pane.h, 16);
  ctx.clip();

  // Airplane window / cabin seat frame, tilted with the raw feed.
  const rollRad = degToRad(clamp(raw.rollDeg, -45, 45));
  const shiftX = clamp(raw.yawDeg, -40, 40) * 1.8;
  const shiftY = clamp(raw.pitchDeg, -30, 30) * 2.4;
  ctx.save();
  ctx.translate(cx + shiftX * 0.5, cy + shiftY * 0.5);
  ctx.rotate(rollRad);
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.24)';
  ctx.lineWidth = Math.max(6, pane.w * 0.035);
  roundedRectPath(ctx, -pane.w * 0.3, -pane.h * 0.34, pane.w * 0.6, pane.h * 0.68, 34);
  ctx.stroke();
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.09)';
  ctx.lineWidth = 2;
  roundedRectPath(ctx, -pane.w * 0.26, -pane.h * 0.29, pane.w * 0.52, pane.h * 0.58, 26);
  ctx.stroke();

  // Vibration streaks proportional to raw angular jitter.
  const jitter = clamp(raw.angularJitterDeg, 0, 8);
  ctx.strokeStyle = 'rgba(255, 110, 125, 0.5)';
  ctx.lineWidth = 1.5;
  for (let i = 0; i < 5; i += 1) {
    const y = -pane.h * 0.24 + i * pane.h * 0.1;
    const len = pane.w * (0.18 + 0.05 * i);
    const offset = ((i % 2 === 0 ? 1 : -1) * jitter * 4) + Math.sin(i * 2.1 + raw.pitchDeg) * jitter * 2;
    ctx.beginPath();
    ctx.moveTo(-len / 2 + offset, y);
    ctx.lineTo(len / 2 + offset, y + jitter * 0.6);
    ctx.stroke();
  }
  ctx.restore();

  // Warning corner ticks.
  ctx.strokeStyle = 'rgba(255, 59, 92, 0.85)';
  ctx.lineWidth = 2;
  const m = 12;
  const t = 16;
  const corners = [
    [pane.x + m, pane.y + m, 1, 1],
    [pane.x + pane.w - m, pane.y + m, -1, 1],
    [pane.x + m, pane.y + pane.h - m, 1, -1],
    [pane.x + pane.w - m, pane.y + pane.h - m, -1, -1],
  ];
  for (const [x, y, sx, sy] of corners) {
    ctx.beginPath();
    ctx.moveTo(x + sx * t, y);
    ctx.lineTo(x, y);
    ctx.lineTo(x, y + sy * t);
    ctx.stroke();
  }
  ctx.restore();
}

function renderLockedPane(ctx, pane, layout, snapshot) {
  const stab = snapshot.stabilized;
  drawSkyPane(ctx, pane, layout, stab, {
    skyTop: '#060b1c',
    skyMid: '#122447',
    skyLow: '#38bdf8',
    glow: 'rgba(125, 211, 252, 0.38)',
    groundTop: '#08111d',
    groundBottom: '#03040a',
    silhouette: 'rgba(4, 10, 20, 0.72)',
    horizon: 'rgba(125, 211, 252, 0.8)',
  });

  const cx = pane.x + pane.w / 2;
  const cy = pane.y + pane.h / 2;
  ctx.save();
  roundedRectPath(ctx, pane.x, pane.y, pane.w, pane.h, 16);
  ctx.clip();

  const rollRad = degToRad(clamp(stab.rollDeg, -10, 10));
  const yawShift = clamp(stab.yawDeg, -20, 20) * 1.4;
  const pitchShift = clamp(stab.pitchDeg, -20, 20) * 1.6;
  const sw = pane.w * 0.68;
  const sh = sw * 0.5625;

  ctx.save();
  ctx.translate(cx + yawShift, cy + pitchShift);
  ctx.rotate(rollRad);

  ctx.save();
  ctx.strokeStyle = 'rgba(56, 189, 248, 0.24)';
  ctx.lineWidth = 6;
  roundedRectPath(ctx, -sw / 2 - 3, -sh / 2 - 3, sw + 6, sh + 6, 14);
  ctx.stroke();
  ctx.restore();

  const screen = ctx.createLinearGradient(0, -sh / 2, 0, sh / 2);
  screen.addColorStop(0, '#170a20');
  screen.addColorStop(0.5, '#34102a');
  screen.addColorStop(1, '#0b0714');
  ctx.fillStyle = screen;
  roundedRectPath(ctx, -sw / 2, -sh / 2, sw, sh, 12);
  ctx.fill();

  // Film frame: horizon glow, sun disc and cinematic letterbox bars.
  const field = ctx.createRadialGradient(-sw * 0.12, -sh * 0.06, 0, -sw * 0.12, -sh * 0.06, sw * 0.5);
  field.addColorStop(0, 'rgba(255, 110, 130, 0.72)');
  field.addColorStop(0.45, 'rgba(255, 59, 92, 0.22)');
  field.addColorStop(1, 'rgba(0, 0, 0, 0)');
  ctx.fillStyle = field;
  ctx.fillRect(-sw / 2, -sh / 2, sw, sh);

  ctx.fillStyle = 'rgba(0, 0, 0, 0.82)';
  ctx.fillRect(-sw / 2, -sh / 2, sw, sh * 0.12);
  ctx.fillRect(-sw / 2, sh / 2 - sh * 0.12, sw, sh * 0.12);

  ctx.fillStyle = 'rgba(248, 246, 251, 0.88)';
  ctx.beginPath();
  ctx.arc(-sw * 0.1, -sh * 0.04, Math.max(6, sh * 0.07), 0, TAU);
  ctx.fill();

  ctx.strokeStyle = 'rgba(56, 189, 248, 0.9)';
  ctx.lineWidth = 1.5;
  ctx.beginPath();
  ctx.moveTo(-sw / 2 + 12, sh * 0.16);
  ctx.lineTo(sw / 2 - 12, sh * 0.16);
  ctx.stroke();

  // Mini progress bar suggesting the anchored cinema player.
  ctx.fillStyle = 'rgba(255, 255, 255, 0.18)';
  ctx.fillRect(-sw * 0.34, sh * 0.34, sw * 0.68, 3);
  ctx.fillStyle = 'rgba(255, 59, 92, 0.95)';
  ctx.fillRect(-sw * 0.34, sh * 0.34, sw * 0.68 * 0.42, 3);

  ctx.strokeStyle = 'rgba(125, 211, 252, 0.6)';
  ctx.lineWidth = 1.5;
  roundedRectPath(ctx, -sw / 2, -sh / 2, sw, sh, 12);
  ctx.stroke();
  ctx.restore();

  // Horizon-lock reticle and level line.
  const lockCy = pane.y + pane.h * layout.horizonRatio;
  ctx.strokeStyle = 'rgba(125, 211, 252, 0.32)';
  ctx.lineWidth = 1;
  ctx.setLineDash?.([4, 6]);
  ctx.beginPath();
  ctx.moveTo(pane.x + 14, lockCy);
  ctx.lineTo(pane.x + pane.w - 14, lockCy);
  ctx.stroke();
  ctx.setLineDash?.([]);

  ctx.strokeStyle = 'rgba(125, 211, 252, 0.75)';
  ctx.lineWidth = 1.5;
  ctx.beginPath();
  ctx.arc(cx, cy, Math.min(pane.w, pane.h) * 0.2, 0, TAU);
  ctx.stroke();
  ctx.beginPath();
  ctx.moveTo(cx - 12, cy);
  ctx.lineTo(cx + 12, cy);
  ctx.moveTo(cx, cy - 12);
  ctx.lineTo(cx, cy + 12);
  ctx.stroke();

  // Verified lock badge ticks.
  ctx.strokeStyle = 'rgba(52, 211, 153, 0.9)';
  ctx.lineWidth = 2;
  const m = 12;
  const t = 16;
  const corners = [
    [pane.x + m, pane.y + m, 1, 1],
    [pane.x + pane.w - m, pane.y + m, -1, 1],
    [pane.x + m, pane.y + pane.h - m, 1, -1],
    [pane.x + pane.w - m, pane.y + pane.h - m, -1, -1],
  ];
  for (const [x, y, sx, sy] of corners) {
    ctx.beginPath();
    ctx.moveTo(x + sx * t, y);
    ctx.lineTo(x, y);
    ctx.lineTo(x, y + sy * t);
    ctx.stroke();
  }
  ctx.restore();
}

/** Renders both panes; wrapped by callers in try/catch so canvas issues never break controls. */
export function renderTravelCanvas(ctx, layout, snapshot) {
  if (!ctx || !layout || !snapshot) return false;
  const raw = snapshot.raw && typeof snapshot.raw === 'object'
    ? snapshot.raw
    : { pitchDeg: 0, yawDeg: 0, rollDeg: 0, angularJitterDeg: 0 };
  const stabilized = snapshot.stabilized && typeof snapshot.stabilized === 'object'
    ? snapshot.stabilized
    : { pitchDeg: 0, yawDeg: 0, rollDeg: 0, angularJitterDeg: 0 };
  const snap = { ...snapshot, raw, stabilized };
  ctx.clearRect?.(0, 0, layout.width, layout.height);
  try { renderRawPane(ctx, layout.left, layout, snap); } catch { /* ignore */ }
  try { renderLockedPane(ctx, layout.right, layout, snap); } catch { /* ignore */ }
  return true;
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 8. Mountable interactive lab
 * ───────────────────────────────────────────────────────────────────────────── */

const mountedInstances = new WeakMap();

/**
 * Mounts the interactive travel lab inside `containerEl`.
 *
 * @param {HTMLElement|string} containerEl
 * @param {object} [options]
 * @returns {object|null} controller `{ setVehicle, setTurbulence, triggerTurn, setLux, setPolicy, getState, step, destroy, ... }`
 */
export function mountTravelModeDemo(containerEl, options = {}) {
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

  ensureTravelModeStyles(doc, target);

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

  const initialMode = resolveVehicleMode(
    typeof opts.vehicleId === 'string' ? opts.vehicleId : opts.vehicle,
    VEHICLE_MODES[DEFAULT_VEHICLE_ID],
  );
  const initialPolicy = resolveLuxPolicy(opts.policyId ?? opts.policy, LUX_DIMMING_POLICIES[DEFAULT_LUX_POLICY]);
  const state = {
    vehicleId: initialMode.id,
    turbulence: clamp(finiteNumber(opts.turbulence, 0.55), 0, 1),
    lux: clampLux(opts.lux ?? 400),
    policyId: initialPolicy.id,
    flightHours: clamp(finiteNumber(opts.flightHours, DEFAULT_FLIGHT_HOURS), 0.1, 24),
    refreshHz: normalizeRefreshHz(opts.refreshHz ?? DEFAULT_REFRESH_HZ),
    brightnessPct: clamp(finiteNumber(opts.brightnessPct, DEFAULT_BRIGHTNESS_PCT), 0, 100),
    seatPowerWatts: clamp(finiteNumber(opts.seatPowerWatts, 0), 0, PUCK_MAX_PD_WATTS),
    nextTurnDirection: 1,
    announcement: '',
  };
  state.stabilizer = createTravelStabilizerState({
    vehicleId: state.vehicleId,
    turbulence: state.turbulence,
    timeSec: 0,
  });

  let running = false;
  let destroyed = false;
  let rafId = null;
  let lastTs = null;
  let cssWidth = clamp(Math.round(finiteNumber(opts.width, 960)), 280, 1920);
  let cssHeight = clamp(Math.round(finiteNumber(opts.height, 380)), 200, 1080);
  let dpr = 1;
  let layout = computeTravelLayout(cssWidth, cssHeight);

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

  /* ── Snapshot builder ──────────────────────────────────────────────────── */
  function currentMode() {
    return VEHICLE_MODES[state.vehicleId] || VEHICLE_MODES[DEFAULT_VEHICLE_ID];
  }

  function buildSnapshot() {
    const mode = currentMode();
    const stab = state.stabilizer;
    const dimming = computeLuxDimming(state.lux, state.policyId);
    const endurance = estimateFlightEndurance({
      flightHours: state.flightHours,
      refreshHz: state.refreshHz,
      brightnessPct: state.brightnessPct,
      dimmingLevel: dimming.dimmingLevel,
      seatPowerWatts: state.seatPowerWatts,
    });
    return {
      vehicleId: mode.id,
      vehicleLabel: mode.label,
      vehicleShort: mode.shortLabel,
      vehicleIcon: mode.icon,
      vehicleBlurb: mode.blurb,
      vehicleAccent: mode.accent,
      turbulence: state.turbulence,
      turbulencePct: Math.round(state.turbulence * 100),
      lux: state.lux,
      luxLabel: formatLux(state.lux),
      policyId: dimming.policy,
      policyLabel: dimming.policyLabel,
      dimming,
      endurance,
      flightHours: state.flightHours,
      refreshHz: state.refreshHz,
      brightnessPct: state.brightnessPct,
      seatPowerWatts: state.seatPowerWatts,
      timeSec: stab.timeSec,
      bankDeg: stab.bankDeg,
      bankYawDeg: stab.bankYawDeg,
      horizonErrorDeg: stab.horizonErrorDeg,
      jitterReductionPct: stab.jitterReductionPct,
      comfortScore: stab.comfortScore,
      rawComfortScore: stab.rawComfortScore,
      comfortBand: stab.comfortBand,
      peakRawTiltDeg: stab.peakRawTiltDeg,
      peakLockedTiltDeg: stab.peakLockedTiltDeg,
      raw: { ...stab.raw },
      stabilized: { ...stab.stabilized },
      turn: {
        active: stab.turnActive,
        direction: stab.turnDirection,
        progress: stab.turnProgress,
        remainingSec: stab.turnRemainingSec,
        durationSec: stab.turnDurationSec,
        bankDeg: stab.bankDeg,
        count: stab.turnCount,
      },
      running,
      destroyed,
      announcement: state.announcement,
    };
  }

  /* ── Initial markup & element refs ────────────────────────────────────── */
  if ('innerHTML' in target) target.innerHTML = buildTravelModeMarkup(buildSnapshot());
  const q = (sel) => (typeof target.querySelector === 'function' ? target.querySelector(sel) : null);
  const qa = (sel) => (typeof target.querySelectorAll === 'function' ? Array.from(target.querySelectorAll(sel)) : []);

  const refs = {
    root: q('[data-tmd-root]'),
    vehicleBtns: qa('[data-tmd-action="set-vehicle"]').map((el) => ({
      el,
      id: el.getAttribute('data-tmd-vehicle'),
    })),
    turnBtn: q('[data-tmd-action="bank-turn"]'),
    stateBadge: q('[data-tmd-state-badge]'),
    canvas: q('[data-tmd-canvas]'),
    turbInput: q('[data-tmd-input="turbulence"]'),
    turbOut: q('[data-tmd-turbulence-out]'),
    luxInput: q('[data-tmd-input="lux"]'),
    luxOut: q('[data-tmd-lux-out]'),
    luxLabel: q('[data-tmd-lux-label]'),
    luxPresets: qa('[data-tmd-action="set-lux"]').map((el) => ({
      el,
      lux: Number(el.getAttribute('data-tmd-lux')),
    })),
    policyBtns: qa('[data-tmd-action="set-policy"]').map((el) => ({
      el,
      id: el.getAttribute('data-tmd-policy'),
    })),
    dimLevel: q('[data-tmd-dim-level]'),
    dimLabel: q('[data-tmd-dim-label]'),
    segs: qa('[data-tmd-seg]').map((el) => ({ el, index: Number(el.getAttribute('data-tmd-seg')) })),
    segsWrap: q('[data-tmd-segs]'),
    nits: q('[data-tmd-nits]'),
    nitsBar: q('[data-tmd-nits-bar]'),
    contrast: q('[data-tmd-contrast]'),
    safety: q('[data-tmd-safety]'),
    policyLabel: q('[data-tmd-policy-label]'),
    vehicleLabel: q('[data-tmd-vehicle-label]'),
    vehicleBlurb: q('[data-tmd-vehicle-blurb]'),
    jitterReduction: q('[data-tmd-jitter-reduction]'),
    comfort: q('[data-tmd-comfort]'),
    comfortBand: q('[data-tmd-comfort-band]'),
    rawJitter: q('[data-tmd-raw-jitter]'),
    lockedJitter: q('[data-tmd-locked-jitter]'),
    bank: q('[data-tmd-bank]'),
    turnLabel: q('[data-tmd-turn-label]'),
    rawTilt: q('[data-tmd-raw-tilt]'),
    endurance: q('[data-tmd-endurance]'),
    enduranceBadge: q('[data-tmd-endurance-badge]'),
    enduranceMeta: q('[data-tmd-endurance-meta]'),
    totalDrain: q('[data-tmd-total-drain]'),
    netDrain: q('[data-tmd-net-drain]'),
    landingPct: q('[data-tmd-landing-pct]'),
    flightHours: q('[data-tmd-flight-hours]'),
    flightMeter: q('[data-tmd-flight-meter]'),
    seatPowerBtn: q('[data-tmd-action="toggle-seat-power"]'),
    seatPower: q('[data-tmd-seat-power]'),
    live: q('[data-tmd-live]'),
  };

  const canvas = refs.canvas;
  const ctx = canvas && typeof canvas.getContext === 'function'
    ? (() => { try { return canvas.getContext('2d'); } catch { return null; } })()
    : null;

  /* ── Sizing & canvas rendering ────────────────────────────────────────── */
  function resize() {
    if (destroyed || !canvas) return false;
    let rect = null;
    try {
      rect = typeof canvas.getBoundingClientRect === 'function' ? canvas.getBoundingClientRect() : null;
    } catch { rect = null; }
    const rectW = rect && Number.isFinite(rect.width) && rect.width > 0 ? rect.width : 0;
    const rectH = rect && Number.isFinite(rect.height) && rect.height > 0 ? rect.height : 0;
    const clientW = Number(canvas.clientWidth) > 0 ? Number(canvas.clientWidth) : 0;
    const clientH = Number(canvas.clientHeight) > 0 ? Number(canvas.clientHeight) : 0;
    const w = clamp(Math.round(rectW || clientW || cssWidth), 280, 1920);
    const h = clamp(Math.round(rectH || clientH || cssHeight), 200, 1080);
    const rawDpr = Number(opts.devicePixelRatio ?? win?.devicePixelRatio ?? globalThis.devicePixelRatio ?? 1);
    dpr = clamp(Number.isFinite(rawDpr) && rawDpr > 0 ? rawDpr : 1, 1, 2.5);
    const bw = Math.round(w * dpr);
    const bh = Math.round(h * dpr);
    const changed = w !== cssWidth || h !== cssHeight || canvas.width !== bw || canvas.height !== bh;
    cssWidth = w;
    cssHeight = h;
    if (canvas.width !== bw) canvas.width = bw;
    if (canvas.height !== bh) canvas.height = bh;
    layout = computeTravelLayout(w, h);
    if (ctx && typeof ctx.setTransform === 'function') {
      try { ctx.setTransform(dpr, 0, 0, dpr, 0, 0); } catch { /* ignore */ }
    } else if (ctx && typeof ctx.scale === 'function') {
      try { ctx.scale(dpr, dpr); } catch { /* ignore */ }
    }
    return changed;
  }

  function render() {
    if (destroyed || !ctx) return false;
    if (!layout) layout = computeTravelLayout(cssWidth, cssHeight);
    try {
      return renderTravelCanvas(ctx, layout, buildSnapshot());
    } catch {
      return false;
    }
  }

  /* ── DOM sync ─────────────────────────────────────────────────────────── */
  function setText(el, text) {
    if (el && 'textContent' in el) el.textContent = text;
  }

  function announce(text) {
    state.announcement = String(text);
    setText(refs.live, state.announcement);
  }

  function syncUI() {
    if (destroyed) return null;
    const snap = buildSnapshot();
    const { dimming, endurance } = snap;

    for (const btn of refs.vehicleBtns) {
      const active = btn.id === snap.vehicleId;
      if (btn.el.classList) btn.el.classList.toggle('is-active', active);
      btn.el.setAttribute?.('aria-pressed', active ? 'true' : 'false');
    }
    setText(refs.vehicleLabel, snap.vehicleLabel);
    setText(refs.vehicleBlurb, snap.vehicleBlurb);

    if (refs.turbInput && 'value' in refs.turbInput) refs.turbInput.value = String(snap.turbulencePct);
    setText(refs.turbOut, `${snap.turbulencePct}%`);

    if (refs.turnBtn) {
      if (refs.turnBtn.classList) refs.turnBtn.classList.toggle('is-active', snap.turn.active);
      refs.turnBtn.setAttribute?.('aria-pressed', snap.turn.active ? 'true' : 'false');
    }
    if (refs.stateBadge) {
      if (refs.stateBadge.classList) refs.stateBadge.classList.toggle('is-turning', snap.turn.active);
      const dirLabel = snap.turn.direction < 0 ? 'LEFT' : 'RIGHT';
      setText(
        refs.stateBadge,
        snap.turn.active
          ? `BANKED TURN · ${dirLabel} ${Math.abs(snap.bankDeg).toFixed(0)}°`
          : '3DoF HORIZON LOCK · ACTIVE',
      );
    }

    setText(refs.jitterReduction, `${Math.round(snap.jitterReductionPct)}%`);
    setText(refs.comfort, String(Math.round(snap.comfortScore)));
    setText(refs.comfortBand, snap.comfortBand);
    setText(refs.rawJitter, `${Math.sqrt(Math.max(0, state.stabilizer.rawEnergy)).toFixed(2)}°`);
    setText(refs.lockedJitter, `${Math.sqrt(Math.max(0, state.stabilizer.lockedEnergy)).toFixed(2)}°`);
    setText(refs.bank, `${snap.bankDeg >= 0 ? '+' : ''}${snap.bankDeg.toFixed(1)}°`);
    setText(
      refs.turnLabel,
      snap.turn.active
        ? `${snap.turn.direction < 0 ? 'left' : 'right'} bank · ${Math.round(snap.turn.progress * 100)}%`
        : 'level',
    );
    setText(refs.rawTilt, `${snap.peakRawTiltDeg.toFixed(1)}°`);

    if (refs.luxInput && 'value' in refs.luxInput) refs.luxInput.value = String(luxToSlider(snap.lux));
    setText(refs.luxOut, dimming ? formatLux(snap.lux) : '');
    setText(refs.luxLabel, formatLux(snap.lux));
    for (const preset of refs.luxPresets) {
      const active = Number.isFinite(preset.lux) && Math.abs(snap.lux - preset.lux) / Math.max(1, preset.lux) < 0.02;
      if (preset.el.classList) preset.el.classList.toggle('is-active', active);
      preset.el.setAttribute?.('aria-pressed', active ? 'true' : 'false');
    }
    for (const btn of refs.policyBtns) {
      const active = btn.id === dimming.policy;
      if (btn.el.classList) btn.el.classList.toggle('is-active', active);
      btn.el.setAttribute?.('aria-pressed', active ? 'true' : 'false');
    }
    setText(refs.dimLevel, String(dimming.dimmingLevel));
    setText(refs.dimLabel, dimming.dimmingLabel);
    for (const seg of refs.segs) {
      if (seg.el.classList) seg.el.classList.toggle('is-lit', seg.index <= dimming.dimmingLevel);
    }
    if (refs.segsWrap) refs.segsWrap.setAttribute?.('aria-label', `Electrochromic dimming level ${dimming.dimmingLevel} of 5`);
    setText(refs.nits, String(dimming.oledNits));
    if (refs.nitsBar && refs.nitsBar.style) {
      const pct = clamp((dimming.oledNits - MIN_OLED_NITS) / (MAX_OLED_NITS - MIN_OLED_NITS), 0, 1) * 100;
      refs.nitsBar.style.width = `${round(pct, 1)}%`;
    }
    setText(refs.contrast, dimming.contrastRatio.toFixed(2));
    setText(refs.safety, dimming.safetyBadge);
    if (refs.safety) refs.safety.setAttribute?.('data-level', String(dimming.dimmingLevel));
    setText(refs.policyLabel, dimming.policyLabel);

    setText(refs.endurance, endurance.enduranceLabel);
    setText(refs.enduranceBadge, endurance.badge);
    setText(refs.enduranceMeta, `${endurance.batteryOnlyEnduranceLabel} on battery · 57W max PD`);
    setText(refs.totalDrain, `${endurance.totalDrainWatts.toFixed(2)} W`);
    setText(refs.netDrain, `${endurance.netBatteryDrainWatts.toFixed(2)} W`);
    setText(refs.landingPct, `${endurance.landingBatteryPct}%`);
    setText(refs.flightHours, `${endurance.flightHours}h`);
    if (refs.flightMeter && refs.flightMeter.style) {
      refs.flightMeter.style.width = `${clamp(endurance.landingBatteryPct, 0, 100)}%`;
    }
    const seatOn = snap.seatPowerWatts > 0;
    if (refs.seatPowerBtn) {
      if (refs.seatPowerBtn.classList) refs.seatPowerBtn.classList.toggle('is-on', seatOn);
      refs.seatPowerBtn.setAttribute?.('aria-pressed', seatOn ? 'true' : 'false');
    }
    setText(refs.seatPower, seatOn ? 'ON' : 'OFF');

    render();
    return snap;
  }

  function notifyChange(snap) {
    if (typeof opts.onChange !== 'function') return;
    try { opts.onChange(snap || buildSnapshot()); } catch { /* host callback errors ignored */ }
  }

  /* ── State mutations ──────────────────────────────────────────────────── */
  function advance(dtMs) {
    const dt = clamp(finiteNumber(dtMs, 0), 0, STABILIZER_MAX_DT_SEC * 1000);
    if (dt > 0) {
      state.stabilizer = stepTravelStabilizer(state.stabilizer, dt / 1000);
    }
  }

  function setVehicle(vehicleId) {
    if (destroyed) return null;
    const mode = resolveVehicleMode(vehicleId);
    if (!mode) return null;
    state.vehicleId = mode.id;
    state.stabilizer = createTravelStabilizerState({
      vehicleId: mode.id,
      turbulence: state.turbulence,
      timeSec: state.stabilizer.timeSec,
    });
    state.nextTurnDirection = 1;
    const snap = syncUI();
    announce(`${mode.label} profile loaded · ${mode.blurb}`);
    notifyChange(snap);
    return mode.id;
  }

  function setTurbulence(value) {
    if (destroyed) return null;
    const next = round(clamp(finiteNumber(value, state.turbulence), 0, 1), 3);
    state.turbulence = next;
    state.stabilizer = { ...state.stabilizer, turbulence: next };
    const snap = syncUI();
    announce(`Turbulence intensity ${Math.round(next * 100)}%.`);
    notifyChange(snap);
    return next;
  }

  function triggerTurn(direction) {
    if (destroyed) return null;
    let dir;
    if (typeof direction === 'number' && Number.isFinite(direction)) {
      dir = direction < 0 ? -1 : 1;
    } else {
      dir = state.nextTurnDirection;
    }
    state.nextTurnDirection = dir === 1 ? -1 : 1;
    state.stabilizer = triggerBankedTurn(state.stabilizer, dir);
    const snap = syncUI();
    announce(`Banked turn triggered · ${dir < 0 ? 'left' : 'right'} bank ${currentMode().bankDeg}°.`);
    notifyChange(snap);
    return snap;
  }

  function setLux(lux) {
    if (destroyed) return null;
    state.lux = clampLux(lux);
    const snap = syncUI();
    announce(`Ambient light ${formatLux(state.lux)} · dimming level ${snap.dimming.dimmingLevel}, ${snap.dimming.oledNits} nits.`);
    notifyChange(snap);
    return state.lux;
  }

  function setPolicy(policy) {
    if (destroyed) return null;
    if (typeof policy === 'string') {
      const key = policy.trim().toUpperCase().replace(/[\s-]+/g, '_');
      if (!LUX_DIMMING_POLICIES[key]) return null;
    } else if (policy && typeof policy === 'object' && typeof policy.id === 'string') {
      if (!LUX_DIMMING_POLICIES[policy.id]) return null;
    } else {
      return null;
    }
    const resolved = resolveLuxPolicy(policy);
    state.policyId = resolved.id;
    const snap = syncUI();
    announce(`Optics policy ${resolved.label} · ${snap.dimming.safetyBadge}.`);
    notifyChange(snap);
    return resolved.id;
  }

  function setSeatPower(watts) {
    if (destroyed) return null;
    state.seatPowerWatts = clamp(finiteNumber(watts, 0), 0, PUCK_MAX_PD_WATTS);
    const snap = syncUI();
    announce(state.seatPowerWatts > 0 ? 'Seat 57W USB-C PD pass-through connected.' : 'Running on Compute Puck battery.');
    notifyChange(snap);
    return state.seatPowerWatts;
  }

  function toggleSeatPower(force) {
    if (destroyed) return null;
    const next = typeof force === 'boolean' ? force : state.seatPowerWatts <= 0;
    return setSeatPower(next ? PUCK_MAX_PD_WATTS : 0);
  }

  function step(dtMs = 1000 / 60) {
    if (destroyed) return null;
    advance(dtMs);
    const snap = syncUI();
    notifyChange(snap);
    return snap;
  }

  /* ── Events ───────────────────────────────────────────────────────────── */
  function handleClick(event) {
    if (destroyed) return;
    const el = event && event.target;
    const trigger = el && typeof el.closest === 'function' ? el.closest('[data-tmd-action]') : null;
    if (!trigger) return;
    if (typeof target.contains === 'function' && !target.contains(trigger)) return;
    const action = trigger.getAttribute('data-tmd-action');
    if (action === 'set-vehicle') {
      setVehicle(trigger.getAttribute('data-tmd-vehicle'));
    } else if (action === 'bank-turn') {
      triggerTurn();
    } else if (action === 'set-lux') {
      const value = Number(trigger.getAttribute('data-tmd-lux'));
      if (Number.isFinite(value)) setLux(value);
    } else if (action === 'set-policy') {
      setPolicy(trigger.getAttribute('data-tmd-policy'));
    } else if (action === 'toggle-seat-power') {
      toggleSeatPower();
    }
  }

  function handleInput(event) {
    if (destroyed) return;
    const el = event && event.target;
    if (!el) return;
    const trigger = typeof el.closest === 'function'
      ? el.closest('[data-tmd-input]')
      : (typeof el.getAttribute === 'function' && el.getAttribute('data-tmd-input') ? el : null);
    if (!trigger) return;
    const axis = trigger.getAttribute('data-tmd-input');
    const rawValue = el.value !== undefined && el.value !== null ? el.value : trigger.getAttribute('value');
    if (axis === 'turbulence') {
      const pct = finiteNumber(rawValue, NaN);
      if (Number.isFinite(pct)) setTurbulence(clamp(pct, 0, 100) / 100);
    } else if (axis === 'lux') {
      const slider = finiteNumber(rawValue, NaN);
      if (Number.isFinite(slider)) setLux(sliderToLux(slider));
    }
  }

  function handleKeyDown(event) {
    if (destroyed) return;
    const key = event && event.key;
    if (typeof key !== 'string') return;
    let handled = true;
    switch (key) {
      case 'ArrowLeft':
        setLux(sliderToLux(clamp(luxToSlider(state.lux) - 4, 0, 100)));
        break;
      case 'ArrowRight':
        setLux(sliderToLux(clamp(luxToSlider(state.lux) + 4, 0, 100)));
        break;
      case 'ArrowUp':
        setTurbulence(state.turbulence + 0.05);
        break;
      case 'ArrowDown':
        setTurbulence(state.turbulence - 0.05);
        break;
      case 't':
      case 'T':
        triggerTurn();
        break;
      case 'v':
      case 'V': {
        const idx = VEHICLE_ORDER.indexOf(state.vehicleId);
        setVehicle(VEHICLE_ORDER[(idx + 1) % VEHICLE_ORDER.length]);
        break;
      }
      default:
        handled = false;
        break;
    }
    if (handled) {
      event.preventDefault?.();
      event.stopPropagation?.();
    }
  }

  /* ── Animation loop ───────────────────────────────────────────────────── */
  function frameLoop(timestamp) {
    if (!running || destroyed) return;
    const ts = Number.isFinite(timestamp) ? timestamp : clockNow();
    const dtMs = lastTs === null ? 1000 / 60 : clamp(ts - lastTs, 0, 120);
    lastTs = ts;
    advance(dtMs);
    const snap = syncUI();
    notifyChange(snap);
    if (running && !destroyed && raf) rafId = raf(frameLoop);
  }

  function start() {
    if (destroyed) return false;
    if (running) return true;
    if (!raf) return false;
    running = true;
    lastTs = null;
    rafId = raf(frameLoop);
    syncUI();
    return true;
  }

  function stop() {
    const wasRunning = running;
    running = false;
    if (rafId !== null && caf) {
      try { caf(rafId); } catch { /* ignore */ }
    }
    rafId = null;
    lastTs = null;
    if (!destroyed) syncUI();
    return wasRunning;
  }

  function destroy() {
    if (destroyed) return false;
    destroyed = true;
    running = false;
    if (rafId !== null && caf) {
      try { caf(rafId); } catch { /* ignore */ }
    }
    rafId = null;
    lastTs = null;
    for (const dispose of disposers.splice(0)) {
      try { dispose(); } catch { /* ignore */ }
    }
    if ('innerHTML' in target) target.innerHTML = '';
    if (mountedInstances.get(target) === controller) mountedInstances.delete(target);
    return true;
  }

  /* ── Wire events ──────────────────────────────────────────────────────── */
  listen(target, 'click', handleClick);
  listen(target, 'input', handleInput);
  listen(canvas, 'keydown', handleKeyDown);
  listen(win, 'resize', () => {
    if (destroyed) return;
    if (resize()) render();
  });
  listen(doc, 'visibilitychange', () => { lastTs = null; });

  /* ── Controller ───────────────────────────────────────────────────────── */
  const controller = {
    containerEl: target,
    rootEl: refs.root,
    canvas,
    ctx,
    elements: refs,

    get running() { return running; },
    get destroyed() { return destroyed; },
    get vehicleId() { return state.vehicleId; },
    get policyId() { return state.policyId; },
    get lux() { return state.lux; },
    get turbulence() { return state.turbulence; },

    setVehicle,
    setTurbulence,
    triggerTurn,
    setLux,
    setPolicy,
    setSeatPower,
    toggleSeatPower,
    getState() {
      return buildSnapshot();
    },
    step,
    start,
    stop,
    destroy,
    resize() {
      if (destroyed) return false;
      const changed = resize();
      render();
      return changed;
    },
    render() {
      if (destroyed) return null;
      render();
      return buildSnapshot();
    },
  };

  mountedInstances.set(target, controller);

  resize();
  syncUI();
  announce(`${initialMode.label} travel profile loaded · 3DoF horizon lock active.`);
  const shouldAutoStart = typeof opts.autoStart === 'boolean' ? opts.autoStart : !prefersReducedMotion();
  if (shouldAutoStart) start();

  return controller;
}

export default mountTravelModeDemo;
