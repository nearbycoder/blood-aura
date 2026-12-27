// Blood Aura — Interactive 6DoF TrackIR Cockpit & Sim-Racing Telemetry Demo.
//
// Standalone, zero-dependency ES module for the Blood Aura marketing site.
// Pure helpers (`SIM_PROFILES`, `applyTrackCurve`, `encodeOpenTrackPacket48`,
// `decodeOpenTrackPacket48`, `computeShiftLights`, `stepSimTelemetry`, ...)
// are safe to import from Node tests and SSR: no DOM access happens at import
// time. `mountTrackIrCockpitDemo(containerEl, options)` renders an obsidian
// glass additive-optics canvas cockpit with a 70° FOV window, simulated
// 6DoF head look (OpenTrack UDP :4242 48-byte packets), a 15-LED RPM shift
// light bar, G-force ball and 4-corner tire temperatures.

/* ── Constants ─────────────────────────────────────────────────────────────── */

export const OPENTRACK_UDP_PORT = 4242;
export const OPENTRACK_PACKET_BYTES = 48;
export const OPENTRACK_FLOAT_COUNT = 6;
export const TRACKIR_FOV_DEG = 70;
export const TRACKIR_LED_COUNT = 15;
export const DEFAULT_PROFILE_ID = 'FLIGHT_DCS';

export const SHIFT_GREEN_LIMIT = 0.6;
export const SHIFT_AMBER_LIMIT = 0.86;
export const SHIFT_FLASH_RATIO = 0.94;

export const HEAD_LIMITS = Object.freeze({
  yaw: 40,
  pitch: 30,
  roll: 20,
  x: 20,
  y: 15,
  z: 20,
});

export const PROFILE_ORDER = Object.freeze([
  'FLIGHT_DCS',
  'CIVIL_MSFS',
  'SIM_RACING_APEX',
  'SPACE_ELITE',
]);

export const TRACKIR_STYLE_ID = 'trackir-cockpit-demo-styles';

const TAU = Math.PI * 2;

/* ── Small numeric helpers ─────────────────────────────────────────────────── */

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

/* ── 1. TrackIR simulation profiles (exact yaw / pitch / roll curves) ─────── */

/**
 * Four calibrated sim profiles. Each axis carries:
 *   - deadzoneDeg    physical head motion ignored around centre
 *   - inputFullDeg   physical head angle that reaches the end of the curve
 *   - maxOutputDeg   cockpit look ceiling in degrees
 *   - gain           sensitivity multiplier (clamped into maxOutputDeg)
 *   - exponent       response-curve exponent (<1 amplifies near-centre)
 */
export const SIM_PROFILES = Object.freeze({
  FLIGHT_DCS: Object.freeze({
    id: 'FLIGHT_DCS',
    label: 'DCS Flight',
    sim: 'DCS World · dogfight',
    accent: '#ff2e58',
    fovDeg: TRACKIR_FOV_DEG,
    blurb: 'Fast 1:1 fighter-pilot look with a 110°+ yaw check at a 20° head turn.',
    yaw: Object.freeze({ deadzoneDeg: 1.2, inputFullDeg: 32, maxOutputDeg: 165, gain: 1.0, exponent: 0.82 }),
    pitch: Object.freeze({ deadzoneDeg: 1.5, inputFullDeg: 34, maxOutputDeg: 150, gain: 0.95, exponent: 0.86 }),
    roll: Object.freeze({ deadzoneDeg: 2.0, inputFullDeg: 42, maxOutputDeg: 135, gain: 0.9, exponent: 1.0 }),
  }),
  CIVIL_MSFS: Object.freeze({
    id: 'CIVIL_MSFS',
    label: 'MSFS',
    sim: 'Microsoft Flight Simulator',
    accent: '#38bdf8',
    fovDeg: TRACKIR_FOV_DEG,
    blurb: 'Gentle airliner pan with a wide 2.5° deadzone and damped gain.',
    yaw: Object.freeze({ deadzoneDeg: 2.5, inputFullDeg: 40, maxOutputDeg: 120, gain: 0.92, exponent: 1.05 }),
    pitch: Object.freeze({ deadzoneDeg: 2.5, inputFullDeg: 38, maxOutputDeg: 110, gain: 0.9, exponent: 1.0 }),
    roll: Object.freeze({ deadzoneDeg: 3.0, inputFullDeg: 45, maxOutputDeg: 95, gain: 0.88, exponent: 1.0 }),
  }),
  SIM_RACING_APEX: Object.freeze({
    id: 'SIM_RACING_APEX',
    label: 'GT3 Sim Racing',
    sim: 'Apex GT3 · circuit racing',
    accent: '#f5c451',
    fovDeg: TRACKIR_FOV_DEG,
    blurb: 'Tight deadzone and fast apex look-ahead for hairpins and chicanes.',
    yaw: Object.freeze({ deadzoneDeg: 0.8, inputFullDeg: 28, maxOutputDeg: 110, gain: 1.0, exponent: 0.9 }),
    pitch: Object.freeze({ deadzoneDeg: 1.0, inputFullDeg: 30, maxOutputDeg: 95, gain: 0.95, exponent: 0.95 }),
    roll: Object.freeze({ deadzoneDeg: 1.2, inputFullDeg: 32, maxOutputDeg: 85, gain: 0.95, exponent: 1.0 }),
  }),
  SPACE_ELITE: Object.freeze({
    id: 'SPACE_ELITE',
    label: 'Space Sim',
    sim: 'Space sim · 6DoF cockpit',
    accent: '#a78bfa',
    fovDeg: TRACKIR_FOV_DEG,
    blurb: 'Expanded head-look envelope for 6DoF ships with crisp centre control.',
    yaw: Object.freeze({ deadzoneDeg: 1.0, inputFullDeg: 30, maxOutputDeg: 145, gain: 1.1, exponent: 1.25 }),
    pitch: Object.freeze({ deadzoneDeg: 1.0, inputFullDeg: 30, maxOutputDeg: 145, gain: 1.1, exponent: 1.25 }),
    roll: Object.freeze({ deadzoneDeg: 1.5, inputFullDeg: 36, maxOutputDeg: 130, gain: 1.0, exponent: 1.2 }),
  }),
});

const PROFILE_ALIASES = Object.freeze({
  flight_dcs: 'FLIGHT_DCS',
  dcs: 'FLIGHT_DCS',
  dcs_flight: 'FLIGHT_DCS',
  flight: 'FLIGHT_DCS',
  elite_dangerous: 'FLIGHT_DCS',
  civil_msfs: 'CIVIL_MSFS',
  msfs: 'CIVIL_MSFS',
  civil: 'CIVIL_MSFS',
  microsoft_flight_simulator: 'CIVIL_MSFS',
  sim_racing_apex: 'SIM_RACING_APEX',
  gt3: 'SIM_RACING_APEX',
  gt3_sim_racing: 'SIM_RACING_APEX',
  sim_racing: 'SIM_RACING_APEX',
  racing: 'SIM_RACING_APEX',
  apex: 'SIM_RACING_APEX',
  space_elite: 'SPACE_ELITE',
  space: 'SPACE_ELITE',
  space_sim: 'SPACE_ELITE',
  elite: 'SPACE_ELITE',
});

/** Resolve a profile id/alias to a frozen `SIM_PROFILES` record, or null. */
export function resolveSimProfile(profileId) {
  if (typeof profileId !== 'string') return null;
  const key = profileId.trim().toLowerCase().replace(/[\s-]+/g, '_');
  if (!key) return null;
  if (Object.hasOwn(SIM_PROFILES, profileId)) return SIM_PROFILES[profileId];
  const canonical = Object.hasOwn(PROFILE_ALIASES, key) ? PROFILE_ALIASES[key] : null;
  if (canonical) return SIM_PROFILES[canonical];
  const upper = key.toUpperCase();
  return Object.hasOwn(SIM_PROFILES, upper) ? SIM_PROFILES[upper] : null;
}

/* ── 2. Response curve: deadzone + amplified curve + clamp ─────────────────── */

function normalizeAxis(axis) {
  if (!axis || typeof axis !== 'object') return null;
  const hasAxisField = ['deadzoneDeg', 'deadzone', 'inputFullDeg', 'fullDeg', 'maxOutputDeg', 'maxDeg', 'gain', 'exponent', 'curve']
    .some((key) => Number.isFinite(Number(axis[key])));
  if (!hasAxisField) return null;
  const deadzoneDeg = Math.max(0, finiteNumber(axis.deadzoneDeg ?? axis.deadzone, 0));
  const inputFullDeg = Math.max(deadzoneDeg + 0.001, finiteNumber(axis.inputFullDeg ?? axis.fullDeg, 35));
  const maxOutputDeg = Math.max(0.001, finiteNumber(axis.maxOutputDeg ?? axis.maxDeg, 120));
  const gain = Math.max(0, finiteNumber(axis.gain, 1));
  const exponent = Math.max(0.05, finiteNumber(axis.exponent ?? axis.curve, 1));
  return { deadzoneDeg, inputFullDeg, maxOutputDeg, gain, exponent };
}

/**
 * Apply a TrackIR axis curve: deadzone, normalised 0..1 travel, exponent
 * response curve, gain multiplier and hard clamp to `maxOutputDeg`.
 * Sign symmetric; non-finite / invalid inputs yield 0.
 *
 * @param {number} inputDeg physical head rotation in degrees
 * @param {{deadzoneDeg?: number, inputFullDeg?: number, maxOutputDeg?: number, gain?: number, exponent?: number}} profileAxis
 * @returns {number} mapped cockpit look angle in degrees
 */
export function applyTrackCurve(inputDeg, profileAxis) {
  const axis = normalizeAxis(profileAxis);
  if (!axis) return 0;
  const input = finiteNumber(inputDeg, 0);
  const magnitude = Math.abs(input);
  if (magnitude <= axis.deadzoneDeg) return 0;
  const span = Math.max(1e-6, axis.inputFullDeg - axis.deadzoneDeg);
  const normalized = clamp((magnitude - axis.deadzoneDeg) / span, 0, 1);
  const curved = clamp(axis.gain * (normalized ** axis.exponent), 0, 1);
  const output = clamp(axis.maxOutputDeg * curved, 0, axis.maxOutputDeg);
  const rounded = round(output, 4);
  return input < 0 ? -rounded : rounded;
}

/* ── 3. OpenTrack UDP :4242 wire format (48 bytes = 6 × Float64 LE) ────────── */

/**
 * Encode the exact OpenTrack UDP packet: six little-endian IEEE 754 Float64
 * values — x, y, z in centimetres followed by yaw, pitch, roll in degrees.
 *
 * @returns {Uint8Array} 48-byte packet
 */
export function encodeOpenTrackPacket48(xCm = 0, yCm = 0, zCm = 0, yawDeg = 0, pitchDeg = 0, rollDeg = 0) {
  const bytes = new Uint8Array(OPENTRACK_PACKET_BYTES);
  const view = new DataView(bytes.buffer, bytes.byteOffset, OPENTRACK_PACKET_BYTES);
  const values = [xCm, yCm, zCm, yawDeg, pitchDeg, rollDeg];
  for (let i = 0; i < OPENTRACK_FLOAT_COUNT; i += 1) {
    view.setFloat64(i * 8, finiteNumber(values[i], 0), true);
  }
  return bytes;
}

/**
 * Decode a 48-byte OpenTrack packet back into named fields.
 * Accepts Uint8Array, other typed arrays / DataView or plain byte arrays.
 * Returns null when fewer than 48 bytes are available.
 */
export function decodeOpenTrackPacket48(bytes) {
  if (!bytes || typeof bytes !== 'object') return null;
  let u8;
  if (bytes instanceof DataView) {
    if (bytes.byteLength < OPENTRACK_PACKET_BYTES) return null;
    u8 = new Uint8Array(bytes.buffer, bytes.byteOffset, OPENTRACK_PACKET_BYTES);
  } else if (bytes instanceof Uint8Array) {
    if (bytes.length < OPENTRACK_PACKET_BYTES) return null;
    u8 = bytes;
  } else if (ArrayBuffer.isView(bytes)) {
    if (bytes.byteLength < OPENTRACK_PACKET_BYTES) return null;
    u8 = new Uint8Array(bytes.buffer, bytes.byteOffset, OPENTRACK_PACKET_BYTES);
  } else if (typeof bytes.length === 'number' && bytes.length >= OPENTRACK_PACKET_BYTES) {
    u8 = new Uint8Array(OPENTRACK_PACKET_BYTES);
    for (let i = 0; i < OPENTRACK_PACKET_BYTES; i += 1) u8[i] = Number(bytes[i]) & 0xff;
  } else {
    return null;
  }
  const view = new DataView(u8.buffer, u8.byteOffset, OPENTRACK_PACKET_BYTES);
  const names = ['xCm', 'yCm', 'zCm', 'yawDeg', 'pitchDeg', 'rollDeg'];
  const out = {};
  for (let i = 0; i < OPENTRACK_FLOAT_COUNT; i += 1) {
    const value = view.getFloat64(i * 8, true);
    out[names[i]] = Number.isFinite(value) ? value : 0;
  }
  return out;
}

/** Format a byte sequence as space-separated lowercase hex pairs. */
export function formatOpenTrackHex(bytes) {
  if (!bytes || typeof bytes.length !== 'number' || bytes.length < OPENTRACK_PACKET_BYTES) return '';
  const parts = [];
  for (let i = 0; i < OPENTRACK_PACKET_BYTES; i += 1) {
    parts.push((Number(bytes[i]) & 0xff).toString(16).padStart(2, '0'));
  }
  return parts.join(' ');
}

/* ── 4. 15-LED RPM shift lights ────────────────────────────────────────────── */

/**
 * Compute per-LED shift light states for an RPM reading.
 * LED thresholds are evenly spaced across 0..1 of maxRpm; the first 60% of
 * the bar is green, the next band amber, the top band crimson. At or above
 * `SHIFT_FLASH_RATIO` (0.94) every LED reports `crimson_flash` and
 * `shiftFlash` is true.
 *
 * @param {number} rpm
 * @param {number} maxRpm
 * @param {number} [ledCount=15]
 */
export function computeShiftLights(rpm, maxRpm, ledCount = TRACKIR_LED_COUNT) {
  const count = Math.round(clamp(finiteNumber(ledCount, TRACKIR_LED_COUNT), 1, 32));
  const max = finiteNumber(maxRpm, 8600) > 0 ? finiteNumber(maxRpm, 8600) : 8600;
  const rev = Math.max(0, finiteNumber(rpm, 0));
  const ratio = rev / max;
  const normalized = clamp(ratio, 0, 1);
  const shiftFlash = normalized >= SHIFT_FLASH_RATIO;
  const redline = normalized >= SHIFT_AMBER_LIMIT;
  const leds = new Array(count);
  let litCount = 0;
  let zone;
  if (normalized <= 0) zone = 'idle';
  else if (normalized < SHIFT_GREEN_LIMIT) zone = 'green';
  else if (normalized < SHIFT_AMBER_LIMIT) zone = 'amber';
  else if (!shiftFlash) zone = 'redline';
  else zone = 'shift';

  if (shiftFlash) {
    for (let i = 0; i < count; i += 1) leds[i] = 'crimson_flash';
    litCount = count;
  } else {
    for (let i = 0; i < count; i += 1) {
      const position = (i + 1) / count;
      if (normalized < position) {
        leds[i] = 'off';
        continue;
      }
      litCount += 1;
      if (position <= SHIFT_GREEN_LIMIT) leds[i] = 'green';
      else if (position <= SHIFT_AMBER_LIMIT) leds[i] = 'amber';
      else leds[i] = 'crimson_flash';
    }
  }

  return {
    leds,
    ledCount: count,
    litCount,
    rpm: rev,
    maxRpm: max,
    ratio: round(ratio, 4),
    shiftFlash,
    redline,
    zone,
  };
}

/* ── 5. GT3 sim-racing telemetry simulation (pure, deterministic) ──────────── */

export const SIM_TRACK = Object.freeze({
  name: 'Apex GP Circuit',
  lengthM: 4180,
  maxRpm: 8600,
  idleRpm: 2400,
  maxSpeedKmh: 300,
  gearUpKmh: Object.freeze([78, 124, 170, 216, 262, 300]),
  controlPoints: Object.freeze([
    Object.freeze({ t: 0.0, speedKmh: 288, apexG: 0 }),
    Object.freeze({ t: 0.13, speedKmh: 288, apexG: 0 }),
    Object.freeze({ t: 0.18, speedKmh: 175, apexG: 0.2 }),
    Object.freeze({ t: 0.225, speedKmh: 66, apexG: 2.35 }),
    Object.freeze({ t: 0.27, speedKmh: 78, apexG: 2.0 }),
    Object.freeze({ t: 0.32, speedKmh: 150, apexG: 0.3 }),
    Object.freeze({ t: 0.38, speedKmh: 232, apexG: 0 }),
    Object.freeze({ t: 0.435, speedKmh: 178, apexG: -2.15 }),
    Object.freeze({ t: 0.49, speedKmh: 162, apexG: -2.05 }),
    Object.freeze({ t: 0.535, speedKmh: 150, apexG: -1.2 }),
    Object.freeze({ t: 0.58, speedKmh: 88, apexG: 2.2 }),
    Object.freeze({ t: 0.615, speedKmh: 74, apexG: -2.3 }),
    Object.freeze({ t: 0.665, speedKmh: 145, apexG: -0.45 }),
    Object.freeze({ t: 0.72, speedKmh: 294, apexG: 0 }),
    Object.freeze({ t: 0.82, speedKmh: 294, apexG: 0 }),
    Object.freeze({ t: 0.855, speedKmh: 150, apexG: -0.6 }),
    Object.freeze({ t: 0.9, speedKmh: 72, apexG: -2.4 }),
    Object.freeze({ t: 0.945, speedKmh: 86, apexG: -1.85 }),
    Object.freeze({ t: 0.975, speedKmh: 200, apexG: 0 }),
    Object.freeze({ t: 1.0, speedKmh: 288, apexG: 0 }),
  ]),
});

const MAX_SUBSTEP_SEC = 1 / 60;
const ACCEL_BASE_MS2 = 9.0;
const BRAKE_BASE_MS2 = 26.0;

function maxAccelMs2(speedMs) {
  return ACCEL_BASE_MS2 * (1 - 0.55 * clamp(speedMs / 85, 0, 1));
}

/** Sample the circuit's target speed and signed apex lateral-G at progress 0..1. */
export function sampleTrack(progress) {
  const raw = finiteNumber(progress, 0);
  let p = raw % 1;
  if (p < 0) p += 1;
  const pts = SIM_TRACK.controlPoints;
  for (let i = 0; i < pts.length - 1; i += 1) {
    const a = pts[i];
    const b = pts[i + 1];
    if (p >= a.t && p <= b.t) {
      if (p === a.t) return { speedKmh: a.speedKmh, apexG: a.apexG };
      if (p === b.t) return { speedKmh: b.speedKmh, apexG: b.apexG };
      const u = b.t === a.t ? 0 : (p - a.t) / (b.t - a.t);
      return {
        speedKmh: a.speedKmh + (b.speedKmh - a.speedKmh) * u,
        apexG: a.apexG + (b.apexG - a.apexG) * u,
      };
    }
  }
  const first = pts[0];
  return { speedKmh: first.speedKmh, apexG: first.apexG };
}

function buildReferenceLap() {
  const N = 240;
  const lengthM = SIM_TRACK.lengthM;
  const ds = lengthM / N;
  const speeds = new Float64Array(N);
  for (let k = 0; k < N; k += 1) speeds[k] = sampleTrack(k / N).speedKmh / 3.6;
  // Two wrapped backward (braking) and forward (acceleration) passes.
  for (let pass = 0; pass < 2; pass += 1) {
    for (let k = N - 1; k >= 0; k -= 1) {
      const next = speeds[(k + 1) % N];
      const limit = Math.sqrt(next * next + 2 * BRAKE_BASE_MS2 * 0.82 * ds);
      if (speeds[k] > limit) speeds[k] = limit;
    }
    for (let k = 0; k < N; k += 1) {
      const prev = speeds[(k - 1 + N) % N];
      const limit = Math.sqrt(prev * prev + 2 * maxAccelMs2(prev) * 0.85 * ds);
      if (speeds[k] > limit) speeds[k] = limit;
    }
  }
  const times = new Float64Array(N + 1);
  for (let k = 0; k < N; k += 1) {
    const v0 = speeds[k];
    const v1 = speeds[(k + 1) % N];
    const avg = Math.max(8, (v0 + v1) / 2);
    times[k + 1] = times[k] + ds / avg;
  }
  return Object.freeze({
    times: Object.freeze(Array.from(times)),
    lapTime: times[N],
    lengthM,
  });
}

export const REFERENCE_LAP = buildReferenceLap();

/** Reference lap elapsed time in seconds at a given lap progress (0..1). */
export function referenceTimeAt(progress) {
  const p = clamp(finiteNumber(progress, 0), 0, 1);
  const N = REFERENCE_LAP.times.length - 1;
  const scaled = p * N;
  const i0 = clamp(Math.floor(scaled), 0, N - 1);
  const frac = scaled - i0;
  const t0 = REFERENCE_LAP.times[i0];
  const t1 = REFERENCE_LAP.times[i0 + 1];
  return t0 + (t1 - t0) * frac;
}

function gearForSpeed(speedKmh) {
  const boundaries = SIM_TRACK.gearUpKmh;
  let gear = 1;
  for (let i = 0; i < boundaries.length - 1; i += 1) {
    if (speedKmh >= boundaries[i]) gear = i + 2;
  }
  return clamp(gear, 1, 6);
}

function rpmForGear(speedKmh, gear) {
  const boundaries = SIM_TRACK.gearUpKmh;
  const lower = gear <= 1 ? 0 : boundaries[gear - 2];
  const upper = boundaries[gear - 1];
  const span = Math.max(1, upper - lower);
  const frac = clamp((speedKmh - lower) / span, 0, 1);
  return clamp(
    SIM_TRACK.idleRpm + frac * (SIM_TRACK.maxRpm - SIM_TRACK.idleRpm),
    SIM_TRACK.idleRpm * 0.6,
    SIM_TRACK.maxRpm,
  );
}

/** Fresh deterministic GT3 telemetry state at the start/finish line. */
export function createSimTelemetryState() {
  const startSpeedKmh = 288;
  const startSpeedMs = startSpeedKmh / 3.6;
  const gear = gearForSpeed(startSpeedKmh);
  return {
    trackName: SIM_TRACK.name,
    circuitLengthM: SIM_TRACK.lengthM,
    timeSec: 0,
    lap: 1,
    lapTimeSec: 0,
    lastLapSec: null,
    bestLapSec: null,
    distanceM: 0,
    progress: 0,
    speedKmh: startSpeedKmh,
    speedMs: startSpeedMs,
    gear,
    rpm: rpmForGear(startSpeedKmh, gear),
    maxRpm: SIM_TRACK.maxRpm,
    throttle: 0,
    brake: 0,
    lateralG: 0,
    longitudinalG: 0,
    lapDeltaSec: 0,
    shiftCount: 0,
    targetSpeedKmh: sampleTrack(0).speedKmh,
    apexG: sampleTrack(0).apexG,
    referenceLapSec: REFERENCE_LAP.lapTime,
    tireTemps: { fl: 82, fr: 82, rl: 78, rr: 78 },
  };
}

function cloneTelemetry(state) {
  const temps = state && state.tireTemps && typeof state.tireTemps === 'object' ? state.tireTemps : {};
  return {
    ...state,
    tireTemps: {
      fl: finiteNumber(temps.fl, 82),
      fr: finiteNumber(temps.fr, 82),
      rl: finiteNumber(temps.rl, 78),
      rr: finiteNumber(temps.rr, 78),
    },
  };
}

function normalizeTelemetryState(state) {
  if (!state || typeof state !== 'object') return createSimTelemetryState();
  const base = createSimTelemetryState();
  const temps = state.tireTemps && typeof state.tireTemps === 'object' ? state.tireTemps : {};
  const merged = {
    trackName: typeof state.trackName === 'string' && state.trackName ? state.trackName : base.trackName,
    circuitLengthM: finiteNumber(state.circuitLengthM, base.circuitLengthM),
    timeSec: Math.max(0, finiteNumber(state.timeSec, 0)),
    lap: Math.max(1, Math.round(finiteNumber(state.lap, 1))),
    lapTimeSec: Math.max(0, finiteNumber(state.lapTimeSec, 0)),
    lastLapSec: Number.isFinite(Number(state.lastLapSec)) && state.lastLapSec !== null ? Number(state.lastLapSec) : null,
    bestLapSec: Number.isFinite(Number(state.bestLapSec)) && state.bestLapSec !== null ? Number(state.bestLapSec) : null,
    distanceM: Math.max(0, finiteNumber(state.distanceM, 0)),
    progress: clamp(finiteNumber(state.progress, 0), 0, 1),
    speedKmh: Math.max(0, finiteNumber(state.speedKmh, base.speedKmh)),
    speedMs: Math.max(0, finiteNumber(state.speedMs, base.speedMs)),
    gear: clamp(Math.round(finiteNumber(state.gear, base.gear)), 1, 6),
    rpm: clamp(finiteNumber(state.rpm, base.rpm), 0, SIM_TRACK.maxRpm * 1.05),
    maxRpm: finiteNumber(state.maxRpm, SIM_TRACK.maxRpm) > 0 ? finiteNumber(state.maxRpm, SIM_TRACK.maxRpm) : SIM_TRACK.maxRpm,
    throttle: clamp(finiteNumber(state.throttle, 0), 0, 1),
    brake: clamp(finiteNumber(state.brake, 0), 0, 1),
    lateralG: clamp(finiteNumber(state.lateralG, 0), -5, 5),
    longitudinalG: clamp(finiteNumber(state.longitudinalG, 0), -5, 5),
    lapDeltaSec: finiteNumber(state.lapDeltaSec, 0),
    shiftCount: Math.max(0, Math.round(finiteNumber(state.shiftCount, 0))),
    targetSpeedKmh: finiteNumber(state.targetSpeedKmh, sampleTrack(state.progress).speedKmh),
    apexG: finiteNumber(state.apexG, sampleTrack(state.progress).apexG),
    referenceLapSec: finiteNumber(state.referenceLapSec, REFERENCE_LAP.lapTime),
    tireTemps: {
      fl: clamp(finiteNumber(temps.fl, 82), 40, 160),
      fr: clamp(finiteNumber(temps.fr, 82), 40, 160),
      rl: clamp(finiteNumber(temps.rl, 78), 40, 160),
      rr: clamp(finiteNumber(temps.rr, 78), 40, 160),
    },
  };
  return merged;
}

/**
 * Advance the GT3 lap simulation by `dtSec`. Pure: returns a fresh state and
 * never mutates the input (invalid dt returns a clone). Large dt values are
 * sub-stepped at 60 Hz so one big step matches many small ones.
 *
 * @param {object|null|undefined} state
 * @param {number} dtSec
 */
export function stepSimTelemetry(state, dtSec) {
  const current = normalizeTelemetryState(state);
  const dtRaw = finiteNumber(dtSec, 0);
  if (!(dtRaw > 0)) return cloneTelemetry(current);

  const lengthM = Math.max(100, current.circuitLengthM);
  let remaining = Math.min(dtRaw, 30);

  let timeSec = current.timeSec;
  let lap = current.lap;
  let lapTimeSec = current.lapTimeSec;
  let lastLapSec = current.lastLapSec;
  let bestLapSec = current.bestLapSec;
  let distanceM = current.distanceM;
  let speedMs = current.speedMs;
  let gear = current.gear;
  let rpm = current.rpm;
  let throttle = current.throttle;
  let brake = current.brake;
  let lateralG = current.lateralG;
  let longitudinalG = current.longitudinalG;
  let shiftCount = current.shiftCount;
  const temps = { ...current.tireTemps };

  while (remaining > 1e-9) {
    const dtSub = Math.min(remaining, MAX_SUBSTEP_SEC);
    remaining -= dtSub;
    timeSec += dtSub;

    const progressBefore = ((distanceM % lengthM) + lengthM) % lengthM / lengthM;
    const track = sampleTrack(progressBefore);
    const targetMs = track.speedKmh / 3.6;
    const accelLimit = maxAccelMs2(speedMs);
    let deltaV = 0;
    if (speedMs < targetMs) {
      deltaV = Math.min(accelLimit * dtSub, targetMs - speedMs);
    } else if (speedMs > targetMs) {
      deltaV = -Math.min(BRAKE_BASE_MS2 * dtSub, speedMs - targetMs);
    }
    speedMs = Math.max(2, speedMs + deltaV);

    const rawLongAccel = deltaV / dtSub;
    const longTarget = clamp(rawLongAccel / 9.81, -4.5, 4.5);
    const gAlpha = 1 - Math.exp(-dtSub / 0.06);
    longitudinalG += (longTarget - longitudinalG) * gAlpha;

    const speedKmhNow = speedMs * 3.6;
    const latTarget = clamp(
      track.apexG * ((speedKmhNow / Math.max(track.speedKmh, 20)) ** 2),
      -3.8,
      3.8,
    );
    lateralG += (latTarget - lateralG) * gAlpha;

    const throttleTarget = clamp(rawLongAccel / Math.max(0.5, accelLimit), 0, 1);
    const brakeTarget = clamp(-rawLongAccel / BRAKE_BASE_MS2, 0, 1);
    throttle += (throttleTarget - throttle) * 0.22;
    brake += (brakeTarget - brake) * 0.22;

    const nextGear = gearForSpeed(speedKmhNow);
    if (nextGear !== gear) shiftCount += 1;
    gear = nextGear;
    rpm = rpmForGear(speedKmhNow, gear);

    // 4-corner tire thermal model: load + brake/throttle bias + lateral transfer.
    const baseTemp = 82
      + Math.abs(lateralG) * 5.0
      + Math.abs(longitudinalG) * 1.2
      + (speedKmhNow / 300) * 6;
    const frontBias = 3.0 + brake * 5.0;
    const rearBias = 1.0 + throttle * 3.5;
    const load = lateralG * 2.0;
    const targets = {
      fl: clamp(baseTemp + frontBias + load, 55, 128),
      fr: clamp(baseTemp + frontBias - load * 0.8, 55, 128),
      rl: clamp(baseTemp + rearBias + load * 0.75, 55, 128),
      rr: clamp(baseTemp + rearBias - load * 0.6, 55, 128),
    };
    const tempAlpha = 1 - Math.exp(-dtSub / 5.5);
    temps.fl += (targets.fl - temps.fl) * tempAlpha;
    temps.fr += (targets.fr - temps.fr) * tempAlpha;
    temps.rl += (targets.rl - temps.rl) * tempAlpha;
    temps.rr += (targets.rr - temps.rr) * tempAlpha;

    const oldDistance = distanceM;
    const newDistance = oldDistance + speedMs * dtSub;
    const nextBoundary = (Math.floor(oldDistance / lengthM) + 1) * lengthM;
    lapTimeSec += dtSub;
    if (newDistance >= nextBoundary) {
      const timeToLine = (nextBoundary - oldDistance) / speedMs;
      const completed = lapTimeSec - dtSub + timeToLine;
      lastLapSec = completed;
      bestLapSec = bestLapSec === null || completed < bestLapSec ? completed : bestLapSec;
      lap += 1;
      lapTimeSec = Math.max(0, dtSub - timeToLine);
    }
    distanceM = newDistance;
  }

  const progress = ((distanceM % lengthM) + lengthM) % lengthM / lengthM;
  const speedKmh = speedMs * 3.6;
  const trackNow = sampleTrack(progress);
  const lapDeltaSec = lapTimeSec - referenceTimeAt(progress);

  return {
    trackName: current.trackName,
    circuitLengthM: lengthM,
    timeSec,
    lap,
    lapTimeSec,
    lastLapSec,
    bestLapSec,
    distanceM,
    progress,
    speedKmh,
    speedMs,
    gear,
    rpm,
    maxRpm: current.maxRpm,
    throttle: clamp(throttle, 0, 1),
    brake: clamp(brake, 0, 1),
    lateralG,
    longitudinalG,
    lapDeltaSec,
    shiftCount,
    targetSpeedKmh: trackNow.speedKmh,
    apexG: trackNow.apexG,
    referenceLapSec: current.referenceLapSec,
    tireTemps: temps,
  };
}

/* ── 6. Formatting helpers ─────────────────────────────────────────────────── */

export function formatLapTime(sec) {
  const value = Math.max(0, finiteNumber(sec, 0));
  const totalMs = Math.round(value * 1000);
  const minutes = Math.floor(totalMs / 60000);
  const seconds = Math.floor((totalMs % 60000) / 1000);
  const millis = totalMs % 1000;
  return `${minutes}:${String(seconds).padStart(2, '0')}.${String(millis).padStart(3, '0')}`;
}

export function formatLapDelta(sec) {
  const value = round(finiteNumber(sec, 0), 3);
  if (value === 0) return '0.000';
  return `${value > 0 ? '+' : ''}${value.toFixed(3)}`;
}

/* ── 7. Shared head-pose / look helpers ────────────────────────────────────── */

export function normalizeHeadPose(input) {
  const src = input && typeof input === 'object' ? input : {};
  const pick = (camel, short, limit) => clamp(
    finiteNumber(src[camel] ?? src[short], 0),
    -limit,
    limit,
  );
  return {
    yawDeg: pick('yawDeg', 'yaw', HEAD_LIMITS.yaw),
    pitchDeg: pick('pitchDeg', 'pitch', HEAD_LIMITS.pitch),
    rollDeg: pick('rollDeg', 'roll', HEAD_LIMITS.roll),
    xCm: clamp(finiteNumber(src.xCm ?? src.x, 0), -HEAD_LIMITS.x, HEAD_LIMITS.x),
    yCm: clamp(finiteNumber(src.yCm ?? src.y, 0), -HEAD_LIMITS.y, HEAD_LIMITS.y),
    zCm: clamp(finiteNumber(src.zCm ?? src.z, 0), -HEAD_LIMITS.z, HEAD_LIMITS.z),
  };
}

export function computeLookAngles(headPose, profile) {
  const pose = normalizeHeadPose(headPose);
  const resolved = profile || SIM_PROFILES[DEFAULT_PROFILE_ID];
  return {
    yawDeg: applyTrackCurve(pose.yawDeg, resolved.yaw),
    pitchDeg: applyTrackCurve(pose.pitchDeg, resolved.pitch),
    rollDeg: applyTrackCurve(pose.rollDeg, resolved.roll),
  };
}

/* ── 8. Markup (pure, testable in Node) ────────────────────────────────────── */

function renderProfilePill(profile, active) {
  return `<button type="button" class="tir-pill${active ? ' is-active' : ''}" data-tir-action="set-profile" data-tir-profile="${escapeHtml(profile.id)}" aria-pressed="${active}" title="${escapeHtml(profile.blurb)}">${escapeHtml(profile.label)}</button>`;
}

function renderSliderRow(label, hint, axis, value) {
  return `
        <label class="tir-slider-row">
          <span class="tir-slider-label">${label} <em>${hint}</em></span>
          <input type="range" class="tir-slider" data-tir-input="${axis}" min="${-HEAD_LIMITS[axis]}" max="${HEAD_LIMITS[axis]}" step="0.5" value="${round(value, 1).toFixed(1)}" aria-label="Virtual head ${axis} in degrees">
          <output class="tir-slider-value" data-tir-head-${axis}>${round(value, 1).toFixed(1)}°</output>
        </label>`;
}

/**
 * Pure HTML renderer for the full TrackIR cockpit demo shell. Accepts a
 * controller snapshot (or a minimal `{}`) and defaults every field.
 */
export function buildTrackIrMarkup(snapshot = {}) {
  const snap = snapshot && typeof snapshot === 'object' ? snapshot : {};
  const profile = resolveSimProfile(snap.profileId) || SIM_PROFILES[DEFAULT_PROFILE_ID];
  const headPose = normalizeHeadPose(snap.headPose);
  const look = snap.look && typeof snap.look === 'object'
    ? {
      yawDeg: finiteNumber(snap.look.yawDeg, 0),
      pitchDeg: finiteNumber(snap.look.pitchDeg, 0),
      rollDeg: finiteNumber(snap.look.rollDeg, 0),
    }
    : computeLookAngles(headPose, profile);
  const telemetry = normalizeTelemetryState(snap.telemetry);
  const lights = snap.shiftLights && Array.isArray(snap.shiftLights.leds)
    ? snap.shiftLights
    : computeShiftLights(telemetry.rpm, telemetry.maxRpm, TRACKIR_LED_COUNT);
  const frozen = Boolean(snap.frozen);
  const packetBytes = encodeOpenTrackPacket48(
    headPose.xCm, headPose.yCm, headPose.zCm,
    look.yawDeg, look.pitchDeg, look.rollDeg,
  );
  const packetHex = typeof snap.packetHex === 'string' && snap.packetHex.length
    ? snap.packetHex
    : formatOpenTrackHex(packetBytes);
  const profileLabel = profile.label;
  const gearLabel = `G${telemetry.gear}`;
  const speedLabel = String(Math.round(telemetry.speedKmh));
  const rpmLabel = String(Math.round(telemetry.rpm));
  const lapLabel = `L${telemetry.lap} · ${Math.round(telemetry.progress * 100)}%`;
  const deltaLabel = formatLapDelta(telemetry.lapDeltaSec);
  const shiftLabel = lights.shiftFlash ? 'SHIFT NOW' : lights.redline ? 'REDLINE' : `${Math.round(clamp(lights.ratio, 0, 1) * 100)}%`;
  const tireDefs = [
    ['fl', 'FL', 'Front Left'],
    ['fr', 'FR', 'Front Right'],
    ['rl', 'RL', 'Rear Left'],
    ['rr', 'RR', 'Rear Right'],
  ];
  const ledMarkup = Array.from({ length: TRACKIR_LED_COUNT }, (_, i) => {
    const state = lights.leds[i] || 'off';
    return `<span class="tir-led" data-tir-led="${i}" data-state="${escapeHtml(state)}"></span>`;
  }).join('');

  return `
  <section class="tir-demo" data-tir-root aria-label="Interactive 6DoF TrackIR cockpit and GT3 sim-racing telemetry lab">
    <header class="tir-head">
      <div class="tir-head-copy">
        <span class="tir-kicker">WAVE 5 · 6DoF TRACKING · OPENTRACK UDP :${OPENTRACK_UDP_PORT}</span>
        <h3 class="tir-title">Sim Cockpit <em>&amp;</em> TrackIR Lab</h3>
        <p class="tir-sub">Virtual head pose passes through per-sim deadzones and amplified response curves, then streams as a 48-byte OpenTrack UDP packet. Inside Aura's ${TRACKIR_FOV_DEG}° FOV a 20° head turn opens up a 110°+ cockpit look while GT3 telemetry drives the shift lights, G-ball and tire temps.</p>
      </div>
      <div class="tir-badges">
        <span class="tir-badge" data-tir-fov>${TRACKIR_FOV_DEG}° FOV</span>
        <span class="tir-badge" data-tir-mode-badge>${escapeHtml(profileLabel)} · 48-byte UDP</span>
      </div>
    </header>

    <div class="tir-toolbar">
      <div class="tir-profiles" role="group" aria-label="Simulation profile">
        ${PROFILE_ORDER.map((id) => renderProfilePill(SIM_PROFILES[id], id === profile.id)).join('')}
      </div>
      <div class="tir-actions">
        <button type="button" class="tir-btn" data-tir-action="recenter" title="Tare the head tracker back to centre">Recenter / Tare</button>
        <button type="button" class="tir-btn tir-freeze${frozen ? ' is-on' : ''}" data-tir-action="freeze-view" aria-pressed="${frozen}" title="Freeze the cockpit view at its current look angle">
          <span class="tir-freeze-dot" aria-hidden="true"></span>
          <span>Freeze View · <b data-tir-freeze-label>${frozen ? 'ON' : 'OFF'}</b></span>
        </button>
      </div>
    </div>

    <div class="tir-stage">
      <canvas class="tir-canvas" data-tir-canvas tabindex="0" role="img" aria-label="Perspective cockpit windshield with horizon tilt, apex look-ahead, 15-LED RPM shift light bar, gear and speed HUD, G-force ball and four-corner tire temperatures. Drag to look around, arrow keys to pan, R to recenter and F to freeze the view."></canvas>
      <div class="tir-stage-badges" aria-hidden="true">
        <span class="tir-chip" data-tir-profile-label>${escapeHtml(profileLabel)}</span>
        <span class="tir-chip tir-chip-freeze" data-tir-freeze-badge>${frozen ? 'VIEW FROZEN' : '6DoF LIVE'}</span>
      </div>
    </div>

    <div class="tir-strip" aria-label="Live GT3 telemetry readouts">
      <div class="tir-stat"><span>GEAR</span><b data-tir-gear>${escapeHtml(gearLabel)}</b></div>
      <div class="tir-stat"><span>SPEED</span><b data-tir-speed>${speedLabel}</b><i>km/h</i></div>
      <div class="tir-stat"><span>RPM</span><b data-tir-rpm>${rpmLabel}</b></div>
      <div class="tir-stat"><span>LAP</span><b data-tir-lap>${escapeHtml(lapLabel)}</b></div>
      <div class="tir-stat"><span>DELTA</span><b data-tir-delta>${escapeHtml(deltaLabel)}</b></div>
      <div class="tir-stat"><span>LAT G</span><b data-tir-lat-g>${telemetry.lateralG.toFixed(2)}</b></div>
      <div class="tir-stat"><span>LONG G</span><b data-tir-long-g>${telemetry.longitudinalG.toFixed(2)}</b></div>
    </div>

    <div class="tir-grid">
      <section class="tir-panel" aria-label="6DoF head tracking controls">
        <div class="tir-panel-head">
          <h4 class="tir-panel-title">6DoF Head Tracking</h4>
          <span class="tir-panel-tag">${escapeHtml(profile.sim)}</span>
        </div>
        <div class="tir-sliders">
          ${renderSliderRow('Yaw', `±${HEAD_LIMITS.yaw}°`, 'yaw', headPose.yawDeg)}
          ${renderSliderRow('Pitch', `±${HEAD_LIMITS.pitch}°`, 'pitch', headPose.pitchDeg)}
          ${renderSliderRow('Roll', `±${HEAD_LIMITS.roll}°`, 'roll', headPose.rollDeg)}
        </div>
        <div class="tir-look-readout" data-tir-look-readout>
          <span>APPLIED LOOK</span>
          <b data-tir-look-yaw>${look.yawDeg.toFixed(1)}°</b>
          <b data-tir-look-pitch>${look.pitchDeg.toFixed(1)}°</b>
          <b data-tir-look-roll>${look.rollDeg.toFixed(1)}°</b>
        </div>
        <div class="tir-shift-row">
          <span class="tir-shift-label">SHIFT LIGHTS · ${Math.round(lights.ratio * 100)}%</span>
          <span class="tir-shift-badge" data-tir-shift-badge data-zone="${escapeHtml(lights.zone)}">${escapeHtml(shiftLabel)}</span>
        </div>
        <div class="tir-led-strip" data-tir-led-strip role="img" aria-label="15-LED RPM shift light bar">${ledMarkup}</div>
      </section>

      <section class="tir-panel tir-panel-packet" aria-label="OpenTrack UDP packet preview">
        <div class="tir-panel-head">
          <h4 class="tir-panel-title">OpenTrack UDP :${OPENTRACK_UDP_PORT}</h4>
          <span class="tir-panel-tag">${OPENTRACK_PACKET_BYTES} B · 6× Float64 LE</span>
        </div>
        <pre class="tir-hex" data-tir-hex aria-label="48-byte OpenTrack UDP packet hex preview">${escapeHtml(packetHex)}</pre>
        <div class="tir-packet-readout" data-tir-packet-readout>X ${headPose.xCm.toFixed(1)} cm · Y ${headPose.yCm.toFixed(1)} cm · Z ${headPose.zCm.toFixed(1)} cm · Yaw ${look.yawDeg.toFixed(1)}° · Pitch ${look.pitchDeg.toFixed(1)}° · Roll ${look.rollDeg.toFixed(1)}°</div>
      </section>

      <section class="tir-panel tir-panel-tires" aria-label="Four corner tire temperatures">
        <div class="tir-panel-head">
          <h4 class="tir-panel-title">GT3 Tire Temps</h4>
          <span class="tir-panel-tag" data-tir-best-lap>BEST ${telemetry.bestLapSec === null ? '—' : formatLapTime(telemetry.bestLapSec)}</span>
        </div>
        <div class="tir-tires">
          ${tireDefs.map(([key, short, long]) => `
          <div class="tir-tire" data-tir-tire="${key}" aria-label="${long} tire temperature">
            <span class="tir-tire-corner">${short}</span>
            <b data-tir-tire-value="${key}">${Math.round(telemetry.tireTemps[key])}°C</b>
          </div>`).join('')}
        </div>
        <div class="tir-tire-caption">FL / FR / RL / RR · thermal load from ${escapeHtml(telemetry.trackName)} · ${Math.round(telemetry.circuitLengthM)} m lap</div>
      </section>
    </div>

    <div class="tir-hint">Drag the windshield to look around · sliders drive real 6DoF packets · Recenter tares to 0° · Freeze View locks the current look</div>
    <div class="tir-sr" data-tir-live aria-live="polite" aria-atomic="true"></div>
  </section>`;
}

/* ── 9. Scoped obsidian-glass additive-optics stylesheet ───────────────────── */

export const TRACKIR_CSS = `
/* Blood Aura — TrackIR Cockpit & Sim-Racing Telemetry Demo */
.tir-demo {
  --tir-void: #05050a;
  --tir-panel: rgba(11, 12, 22, 0.86);
  --tir-line: rgba(255, 255, 255, 0.1);
  --tir-ink: var(--ink, #f8f6fb);
  --tir-muted: var(--muted, #a39fb0);
  --tir-crimson: #ff2e58;
  --tir-crimson-hot: #ff6b8b;
  --tir-cyan: #38bdf8;
  --tir-cyan-soft: #8bdcff;
  --tir-gold: #f5c451;
  --tir-mint: #2dffb3;
  --tir-violet: #a78bfa;
  position: relative;
  isolation: isolate;
  overflow: hidden;
  margin: clamp(24px, 4vw, 48px) 0;
  padding: clamp(16px, 3vw, 34px);
  color: var(--tir-ink);
  font-family: var(--font-ui, "Inter", "Space Grotesk", system-ui, -apple-system, "Segoe UI", sans-serif);
  border-radius: var(--radius-xl, 34px);
  border: 1px solid var(--tir-line);
  background:
    radial-gradient(110% 80% at 0% 0%, rgba(255, 46, 88, 0.15), transparent 50%),
    radial-gradient(100% 80% at 100% 0%, rgba(56, 189, 248, 0.12), transparent 54%),
    radial-gradient(80% 70% at 50% 100%, rgba(167, 139, 250, 0.08), transparent 60%),
    linear-gradient(180deg, rgba(13, 14, 25, 0.95), rgba(5, 5, 10, 0.98));
  box-shadow: 0 30px 90px rgba(0, 0, 0, 0.52), inset 0 1px 0 rgba(255, 255, 255, 0.07);
}
.tir-demo *,
.tir-demo *::before,
.tir-demo *::after { box-sizing: border-box; }
.tir-demo::before {
  content: "";
  position: absolute;
  inset: 0;
  z-index: 0;
  pointer-events: none;
  background-image: repeating-linear-gradient(0deg, rgba(255, 255, 255, 0.02) 0 1px, transparent 1px 3px);
  opacity: 0.5;
}
.tir-demo > * { position: relative; z-index: 1; }
.tir-demo button { font: inherit; color: inherit; cursor: pointer; }
.tir-demo button:focus-visible,
.tir-demo input:focus-visible,
.tir-canvas:focus-visible { outline: 2px solid var(--tir-cyan-soft); outline-offset: 2px; }
.tir-demo ::selection { background: rgba(255, 46, 88, 0.35); color: #fff; }

.tir-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
}
.tir-head-copy { max-width: 680px; }
.tir-kicker {
  display: inline-block;
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 10px;
  letter-spacing: 0.18em;
  color: var(--tir-cyan-soft);
}
.tir-title {
  margin: 8px 0;
  font-family: var(--font-display, "Syne", system-ui, sans-serif);
  font-size: clamp(24px, 3.4vw, 38px);
  line-height: 1.04;
  letter-spacing: -0.02em;
}
.tir-title em {
  font-style: normal;
  color: var(--tir-crimson);
  text-shadow: 0 0 22px rgba(255, 46, 88, 0.45);
}
.tir-sub {
  margin: 0;
  max-width: 62ch;
  color: var(--tir-muted);
  font-size: 14px;
  line-height: 1.55;
}
.tir-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.tir-badge {
  display: inline-flex;
  align-items: center;
  min-height: 32px;
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid rgba(139, 220, 255, 0.28);
  background: rgba(8, 10, 20, 0.78);
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--tir-cyan-soft);
  white-space: nowrap;
}

.tir-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 14px;
  margin: 18px 0 14px;
}
.tir-profiles,
.tir-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.tir-pill,
.tir-btn {
  appearance: none;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-height: 36px;
  padding: 8px 14px;
  border-radius: 999px;
  border: 1px solid var(--tir-line);
  background: rgba(255, 255, 255, 0.035);
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--tir-muted);
  transition: color 140ms ease, border-color 140ms ease, background 140ms ease, box-shadow 140ms ease, transform 140ms ease;
  touch-action: manipulation;
}
.tir-pill:hover,
.tir-btn:hover {
  color: var(--tir-ink);
  border-color: rgba(255, 255, 255, 0.28);
  transform: translateY(-1px);
}
.tir-pill.is-active {
  color: #fff;
  border-color: rgba(255, 46, 88, 0.78);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.34), rgba(56, 189, 248, 0.22));
  box-shadow: 0 0 18px rgba(255, 46, 88, 0.28), inset 0 0 12px rgba(255, 255, 255, 0.06);
}
.tir-freeze-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--tir-muted);
  box-shadow: 0 0 0 4px rgba(255, 255, 255, 0.05);
}
.tir-btn.is-on {
  color: #fff;
  border-color: rgba(56, 189, 248, 0.7);
  background: linear-gradient(135deg, rgba(56, 189, 248, 0.28), rgba(255, 46, 88, 0.2));
  box-shadow: 0 0 16px rgba(56, 189, 248, 0.26);
}
.tir-btn.is-on .tir-freeze-dot {
  background: var(--tir-cyan);
  box-shadow: 0 0 0 4px rgba(56, 189, 248, 0.18), 0 0 12px rgba(56, 189, 248, 0.9);
  animation: tir-pulse 1.4s ease-in-out infinite;
}
.tir-btn b { font-family: var(--font-mono, ui-monospace, monospace); font-size: 10px; letter-spacing: 0.08em; }

.tir-stage {
  position: relative;
  border-radius: 20px;
  overflow: hidden;
  border: 1px solid rgba(255, 255, 255, 0.09);
  background: #04040a;
  box-shadow: inset 0 0 60px rgba(0, 0, 0, 0.7), 0 18px 50px rgba(0, 0, 0, 0.42);
}
.tir-stage::after {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  border-radius: inherit;
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, 0.04), inset 0 0 70px rgba(0, 0, 0, 0.5);
}
.tir-canvas {
  display: block;
  width: 100%;
  height: clamp(360px, 52vw, 560px);
  touch-action: none;
  cursor: grab;
  user-select: none;
  -webkit-user-select: none;
}
.tir-canvas:active { cursor: grabbing; }
.tir-stage-badges {
  position: absolute;
  top: 12px;
  left: 12px;
  right: 12px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  pointer-events: none;
}
.tir-chip {
  display: inline-flex;
  align-items: center;
  padding: 5px 10px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  background: rgba(6, 7, 15, 0.74);
  backdrop-filter: blur(8px);
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 9.5px;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--tir-ink);
}
.tir-chip:first-child::before {
  content: "";
  width: 6px;
  height: 6px;
  margin-right: 7px;
  border-radius: 50%;
  background: var(--tir-crimson);
  box-shadow: 0 0 10px rgba(255, 46, 88, 0.85);
}
.tir-chip-freeze { color: var(--tir-cyan-soft); border-color: rgba(56, 189, 248, 0.36); }
.tir-chip-freeze.is-frozen {
  color: #fff;
  border-color: rgba(56, 189, 248, 0.85);
  background: rgba(56, 189, 248, 0.26);
  box-shadow: 0 0 18px rgba(56, 189, 248, 0.35);
}

.tir-strip {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 8px;
  margin: 12px 0;
}
.tir-stat {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 2px 5px;
  padding: 9px 10px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.08);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.045), rgba(255, 255, 255, 0.012));
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
}
.tir-stat span {
  flex-basis: 100%;
  font-size: 8.5px;
  letter-spacing: 0.12em;
  color: var(--tir-muted);
}
.tir-stat b {
  font-size: 15px;
  line-height: 1.1;
  color: var(--tir-ink);
}
.tir-stat i {
  font-style: normal;
  font-size: 9px;
  color: var(--tir-muted);
}

.tir-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.05fr) minmax(0, 1.15fr) minmax(0, 0.9fr);
  gap: 12px;
}
.tir-panel {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 11px;
  padding: 14px;
  border-radius: 18px;
  border: 1px solid var(--tir-line);
  background:
    radial-gradient(120% 100% at 100% 0%, rgba(56, 189, 248, 0.07), transparent 55%),
    linear-gradient(180deg, rgba(255, 255, 255, 0.045), rgba(255, 255, 255, 0.012)),
    rgba(8, 8, 17, 0.84);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.05);
  min-width: 0;
}
.tir-panel-packet {
  background:
    radial-gradient(120% 100% at 100% 0%, rgba(255, 46, 88, 0.09), transparent 55%),
    linear-gradient(180deg, rgba(255, 255, 255, 0.045), rgba(255, 255, 255, 0.012)),
    rgba(8, 8, 17, 0.86);
}
.tir-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.tir-panel-title {
  margin: 0;
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.12em;
  text-transform: uppercase;
  color: var(--tir-cyan-soft);
}
.tir-panel-tag {
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 9px;
  letter-spacing: 0.06em;
  color: var(--tir-muted);
  white-space: nowrap;
}
.tir-sliders { display: flex; flex-direction: column; gap: 8px; }
.tir-slider-row {
  display: grid;
  grid-template-columns: 92px minmax(0, 1fr) 52px;
  align-items: center;
  gap: 8px;
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 10px;
  color: var(--tir-muted);
}
.tir-slider-label em { font-style: normal; opacity: 0.6; }
.tir-slider {
  -webkit-appearance: none;
  appearance: none;
  width: 100%;
  height: 6px;
  border-radius: 999px;
  background: linear-gradient(90deg, rgba(56, 189, 248, 0.35), rgba(255, 46, 88, 0.45));
  outline: none;
  cursor: pointer;
}
.tir-slider::-webkit-slider-thumb {
  -webkit-appearance: none;
  appearance: none;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  border: 2px solid #fff;
  background: var(--tir-crimson);
  box-shadow: 0 0 12px rgba(255, 46, 88, 0.8);
}
.tir-slider::-moz-range-thumb {
  width: 14px;
  height: 14px;
  border-radius: 50%;
  border: 2px solid #fff;
  background: var(--tir-crimson);
  box-shadow: 0 0 12px rgba(255, 46, 88, 0.8);
}
.tir-slider-value {
  text-align: right;
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 11px;
  color: var(--tir-ink);
}
.tir-look-readout {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 8px;
  padding: 9px 10px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.08);
  background: rgba(0, 0, 0, 0.25);
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 10px;
  color: var(--tir-muted);
}
.tir-look-readout span { flex-basis: 100%; font-size: 8.5px; letter-spacing: 0.12em; }
.tir-look-readout b { color: var(--tir-cyan-soft); font-size: 13px; }
.tir-look-readout b:first-of-type { color: var(--tir-crimson-hot); }
.tir-shift-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 9px;
  letter-spacing: 0.1em;
  color: var(--tir-muted);
}
.tir-shift-badge {
  padding: 3px 8px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  color: var(--tir-ink);
}
.tir-shift-badge[data-zone="green"] { color: var(--tir-mint); border-color: rgba(45, 255, 179, 0.4); }
.tir-shift-badge[data-zone="amber"] { color: var(--tir-gold); border-color: rgba(245, 196, 81, 0.45); }
.tir-shift-badge[data-zone="redline"],
.tir-shift-badge[data-zone="shift"] {
  color: #fff;
  border-color: rgba(255, 46, 88, 0.75);
  background: rgba(255, 46, 88, 0.24);
  box-shadow: 0 0 14px rgba(255, 46, 88, 0.35);
}
.tir-led-strip {
  display: flex;
  gap: 4px;
  padding: 8px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.08);
  background: rgba(0, 0, 0, 0.3);
}
.tir-led {
  flex: 1 1 0;
  height: 12px;
  border-radius: 3px;
  background: rgba(255, 255, 255, 0.07);
  transition: background 80ms linear, box-shadow 80ms linear;
}
.tir-led[data-state="green"] { background: var(--tir-mint); box-shadow: 0 0 8px rgba(45, 255, 179, 0.7); }
.tir-led[data-state="amber"] { background: var(--tir-gold); box-shadow: 0 0 8px rgba(245, 196, 81, 0.7); }
.tir-led[data-state="crimson_flash"] {
  background: var(--tir-crimson);
  box-shadow: 0 0 10px rgba(255, 46, 88, 0.85);
  animation: tir-led-flash 0.16s steps(2, jump-none) infinite;
}

.tir-hex {
  margin: 0;
  padding: 11px 12px;
  border-radius: 12px;
  border: 1px solid rgba(56, 189, 248, 0.22);
  background:
    repeating-linear-gradient(0deg, rgba(56, 189, 248, 0.03) 0 1px, transparent 1px 3px),
    rgba(3, 5, 12, 0.86);
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 10.5px;
  line-height: 1.65;
  letter-spacing: 0.04em;
  color: var(--tir-cyan-soft);
  white-space: pre-wrap;
  word-break: break-all;
  text-shadow: 0 0 12px rgba(56, 189, 248, 0.28);
  min-height: 70px;
}
.tir-packet-readout {
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 9.5px;
  line-height: 1.5;
  color: var(--tir-muted);
  overflow-wrap: anywhere;
}

.tir-tires {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}
.tir-tire {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.09);
  background:
    radial-gradient(120% 100% at 100% 0%, rgba(245, 196, 81, 0.08), transparent 60%),
    rgba(0, 0, 0, 0.26);
}
.tir-tire-corner {
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 8.5px;
  letter-spacing: 0.14em;
  color: var(--tir-muted);
}
.tir-tire b {
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 16px;
  color: var(--tir-gold);
}
.tir-tire[data-temp-band="cool"] b { color: var(--tir-cyan); }
.tir-tire[data-temp-band="warm"] b { color: var(--tir-mint); }
.tir-tire[data-temp-band="hot"] b { color: var(--tir-crimson-hot); }
.tir-tire-caption {
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 9px;
  line-height: 1.45;
  color: var(--tir-muted);
  opacity: 0.8;
}

.tir-hint {
  margin-top: 12px;
  font-family: var(--font-mono, ui-monospace, "JetBrains Mono", monospace);
  font-size: 10px;
  line-height: 1.45;
  letter-spacing: 0.03em;
  color: var(--tir-muted);
  opacity: 0.8;
}
.tir-sr {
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

@keyframes tir-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.45; }
}
@keyframes tir-led-flash {
  0% { opacity: 1; filter: brightness(1.35); }
  100% { opacity: 0.38; filter: brightness(0.8); }
}

@media (max-width: 1020px) {
  .tir-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .tir-panel-tires { grid-column: 1 / -1; }
  .tir-tires { grid-template-columns: repeat(4, minmax(0, 1fr)); }
}
@media (max-width: 720px) {
  .tir-demo { border-radius: 22px; }
  .tir-strip { grid-template-columns: repeat(4, minmax(0, 1fr)); }
  .tir-grid { grid-template-columns: 1fr; }
  .tir-tires { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .tir-canvas { height: clamp(320px, 78vw, 440px); }
  .tir-toolbar { align-items: stretch; }
  .tir-profiles, .tir-actions { width: 100%; }
  .tir-pill, .tir-btn { flex: 1 1 auto; justify-content: center; }
  .tir-slider-row { grid-template-columns: 78px minmax(0, 1fr) 48px; }
}
@media (prefers-reduced-motion: reduce) {
  .tir-btn.is-on .tir-freeze-dot,
  .tir-led[data-state="crimson_flash"] { animation: none; }
  .tir-pill, .tir-btn, .tir-led { transition: none; }
  .tir-pill:hover, .tir-btn:hover { transform: none; }
}
`;

/** Inject the demo stylesheet once per document. Safe no-op without a DOM. */
export function ensureTrackIrStyles(doc, fallbackParent) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(TRACKIR_STYLE_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = TRACKIR_STYLE_ID;
    style.setAttribute?.('data-tir-styles', '');
    style.textContent = TRACKIR_CSS;
    const target = doc.head || doc.documentElement || fallbackParent || doc.body;
    if (target && typeof target.appendChild === 'function') target.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

/* ── 10. Canvas cockpit layout & rendering helpers ─────────────────────────── */

export function computeCockpitLayout(width = 960, height = 540) {
  const w = Math.max(280, Math.round(finiteNumber(width, 960)));
  const h = Math.max(220, Math.round(finiteNumber(height, 540)));
  const narrow = w < 560;
  const pad = Math.round(clamp(w * 0.025, 12, 26));
  const shiftBarW = Math.round(clamp(w * 0.44, 220, 420));
  const shiftBarH = narrow ? 18 : 22;
  const gBallR = Math.round(clamp(h * 0.085, 24, 42));
  const tireW = Math.round(clamp(w * 0.085, 52, 78));
  const tireH = Math.round(clamp(h * 0.072, 36, 50));
  const tireGap = 8;
  const tireX = w - pad - tireW * 2 - tireGap;
  const tireY = h - pad - tireH * 2 - tireGap - (narrow ? 0 : 6);
  return {
    width: w,
    height: h,
    narrow,
    pad,
    horizonY: Math.round(h * 0.44),
    cockpitY: Math.round(h * 0.7),
    shiftBar: {
      x: Math.round((w - shiftBarW) / 2),
      y: pad + (narrow ? 26 : 18),
      width: shiftBarW,
      height: shiftBarH,
      gap: narrow ? 3 : 4,
    },
    gBall: {
      x: w - pad - gBallR - 6,
      y: h - pad - gBallR - 10 - (narrow ? 0 : 6) - tireH * 2 - tireGap - 26,
      r: gBallR,
    },
    tires: [
      { key: 'fl', x: tireX, y: tireY, w: tireW, h: tireH },
      { key: 'fr', x: tireX + tireW + tireGap, y: tireY, w: tireW, h: tireH },
      { key: 'rl', x: tireX, y: tireY + tireH + tireGap, w: tireW, h: tireH },
      { key: 'rr', x: tireX + tireW + tireGap, y: tireY + tireH + tireGap, w: tireW, h: tireH },
    ],
    tireGap,
    gear: { x: pad, y: h - pad - 66 },
    speed: { x: pad + 96, y: h - pad - 66 },
    delta: { x: w - pad, y: pad + (narrow ? 52 : 44) },
    reticle: { x: w * 0.5, y: h * 0.45 },
  };
}

function roundedRectPath(ctx, x, y, w, h, r) {
  const width = Math.max(0, w);
  const height = Math.max(0, h);
  const radius = Math.max(0, Math.min(r, width / 2, height / 2));
  ctx.beginPath();
  ctx.moveTo(x + radius, y);
  ctx.lineTo(x + width - radius, y);
  ctx.quadraticCurveTo(x + width, y, x + width, y + radius);
  ctx.lineTo(x + width, y + height - radius);
  ctx.quadraticCurveTo(x + width, y + height, x + width - radius, y + height);
  ctx.lineTo(x + radius, y + height);
  ctx.quadraticCurveTo(x, y + height, x, y + height - radius);
  ctx.lineTo(x, y + radius);
  ctx.quadraticCurveTo(x, y, x + radius, y);
  ctx.closePath();
}

function strokeLine(ctx, x0, y0, x1, y1) {
  ctx.beginPath();
  ctx.moveTo(x0, y0);
  ctx.lineTo(x1, y1);
  ctx.stroke();
}

function lerp(a, b, t) { return a + (b - a) * t; }

function tireBand(temp) {
  if (temp < 76) return 'cool';
  if (temp < 94) return 'warm';
  return 'hot';
}

function tireColor(temp) {
  const t = clamp((temp - 65) / 55, 0, 1);
  if (t < 0.4) {
    const k = t / 0.4;
    return `rgb(${Math.round(lerp(56, 45, k))}, ${Math.round(lerp(189, 255, k))}, ${Math.round(lerp(248, 179, k))})`;
  }
  if (t < 0.72) {
    const k = (t - 0.4) / 0.32;
    return `rgb(${Math.round(lerp(45, 245, k))}, ${Math.round(lerp(255, 196, k))}, ${Math.round(lerp(179, 81, k))})`;
  }
  const k = (t - 0.72) / 0.28;
  return `rgb(${Math.round(lerp(245, 255, k))}, ${Math.round(lerp(196, 46, k))}, ${Math.round(lerp(81, 88, k))})`;
}

function renderCockpitCanvas(ctx, layout, snapshot) {
  if (!ctx || !layout) return;
  const W = layout.width;
  const H = layout.height;
  const lookYaw = finiteNumber(snapshot.look.yawDeg, 0);
  const lookPitch = finiteNumber(snapshot.look.pitchDeg, 0);
  const lookRoll = finiteNumber(snapshot.look.rollDeg, 0);
  const telemetry = snapshot.telemetry;
  const latG = finiteNumber(telemetry.lateralG, 0);
  const longG = finiteNumber(telemetry.longitudinalG, 0);
  const frozen = Boolean(snapshot.frozen);
  const lights = snapshot.shiftLights;
  const profile = resolveSimProfile(snapshot.profileId) || SIM_PROFILES[DEFAULT_PROFILE_ID];

  ctx.save();
  ctx.globalAlpha = 1;
  ctx.globalCompositeOperation = 'source-over';
  ctx.setLineDash?.([]);

  // ── Sky, ground and tilted horizon ──────────────────────────────────────
  const horizonShiftX = (lookYaw / 165) * W * 0.24;
  const horizonShiftY = -(lookPitch / 150) * H * 0.2;
  const horizonY = layout.horizonY + horizonShiftY;
  const horizonTilt = (-lookRoll * 0.24 - latG * 0.9) * (Math.PI / 180);
  const vpX = W * 0.5 + horizonShiftX;
  const vpY = horizonY;

  ctx.save();
  ctx.translate(W * 0.5 + horizonShiftX * 0.4, horizonY);
  ctx.rotate(horizonTilt);
  ctx.translate(-(W * 0.5 + horizonShiftX * 0.4), -horizonY);

  const sky = ctx.createLinearGradient(0, -H * 0.3, 0, horizonY);
  sky.addColorStop(0, '#070814');
  sky.addColorStop(0.45, '#1a0b22');
  sky.addColorStop(0.78, '#52132c');
  sky.addColorStop(1, '#ff4b5f');
  ctx.fillStyle = sky;
  ctx.fillRect(-W * 0.5, -H * 0.6, W * 2, horizonY + H * 0.6 + H * 0.15);

  // Sun glow sitting just above the horizon.
  const sunX = W * 0.5 + horizonShiftX * 0.55 + clamp(telemetry.apexG || 0, -2.4, 2.4) * W * 0.025;
  const sunGlow = ctx.createRadialGradient(sunX, horizonY - H * 0.07, 0, sunX, horizonY - H * 0.07, W * 0.26);
  sunGlow.addColorStop(0, 'rgba(255, 196, 140, 0.85)');
  sunGlow.addColorStop(0.25, 'rgba(255, 96, 110, 0.42)');
  sunGlow.addColorStop(1, 'rgba(255, 46, 88, 0)');
  ctx.globalCompositeOperation = 'lighter';
  ctx.fillStyle = sunGlow;
  ctx.fillRect(sunX - W * 0.28, horizonY - H * 0.35, W * 0.56, H * 0.4);
  ctx.globalCompositeOperation = 'source-over';
  ctx.fillStyle = 'rgba(255, 214, 170, 0.92)';
  ctx.beginPath();
  ctx.arc(sunX, horizonY - H * 0.07, Math.max(12, H * 0.05), 0, TAU);
  ctx.fill();

  const ground = ctx.createLinearGradient(0, horizonY, 0, H * 1.2);
  ground.addColorStop(0, '#180a17');
  ground.addColorStop(0.35, '#0b0710');
  ground.addColorStop(1, '#04040a');
  ctx.fillStyle = ground;
  ctx.fillRect(-W * 0.5, horizonY, W * 2, H * 1.2);

  // Horizon additive line.
  ctx.globalCompositeOperation = 'lighter';
  const horizonGrad = ctx.createLinearGradient(0, 0, W, 0);
  horizonGrad.addColorStop(0, 'rgba(255, 46, 88, 0)');
  horizonGrad.addColorStop(0.3, 'rgba(255, 46, 88, 0.65)');
  horizonGrad.addColorStop(0.7, 'rgba(56, 189, 248, 0.65)');
  horizonGrad.addColorStop(1, 'rgba(56, 189, 248, 0)');
  ctx.strokeStyle = horizonGrad;
  ctx.lineWidth = 1.6;
  strokeLine(ctx, -W * 0.3, horizonY, W * 1.3, horizonY);

  // Distant skyline silhouettes.
  ctx.fillStyle = 'rgba(7, 8, 18, 0.72)';
  for (let i = 0; i < 18; i += 1) {
    const bx = (i / 18) * W - 40;
    const bw = Math.max(12, W * (0.018 + ((i * 37) % 11) / 420));
    const bh = H * (0.025 + ((i * 53) % 13) / 260);
    ctx.fillRect(bx, horizonY - bh, bw, bh);
  }
  ctx.globalCompositeOperation = 'source-over';
  ctx.restore();

  // ── Circuit road ribbon with apex look-ahead ────────────────────────────
  const roadBottomY = H * 0.86;
  const roadHalfBottom = W * (layout.narrow ? 0.3 : 0.33);
  const roadHalfTop = Math.max(10, W * 0.022);
  const curvePull = clamp(telemetry.apexG || 0, -2.4, 2.4) * W * 0.085;
  const endX = vpX + curvePull;
  const ctrlX = lerp(W * 0.5, vpX, 0.52) + curvePull * 0.25;
  const ctrlY = lerp(roadBottomY, vpY, 0.55);
  const roadGrad = ctx.createLinearGradient(0, roadBottomY, 0, vpY);
  roadGrad.addColorStop(0, '#1b1b26');
  roadGrad.addColorStop(0.55, '#13131d');
  roadGrad.addColorStop(1, '#0a0a12');
  ctx.fillStyle = roadGrad;
  ctx.beginPath();
  ctx.moveTo(W * 0.5 - roadHalfBottom, roadBottomY);
  ctx.quadraticCurveTo(ctrlX - roadHalfBottom * 0.45, ctrlY, endX - roadHalfTop, vpY);
  ctx.lineTo(endX + roadHalfTop, vpY);
  ctx.quadraticCurveTo(ctrlX + roadHalfBottom * 0.45, ctrlY, W * 0.5 + roadHalfBottom, roadBottomY);
  ctx.closePath();
  ctx.fill();

  // Road edge lines (crimson left, cyan right).
  ctx.lineWidth = Math.max(2, W * 0.0035);
  ctx.strokeStyle = 'rgba(255, 46, 88, 0.82)';
  ctx.beginPath();
  ctx.moveTo(W * 0.5 - roadHalfBottom + 4, roadBottomY);
  ctx.quadraticCurveTo(ctrlX - roadHalfBottom * 0.45 + 2, ctrlY, endX - roadHalfTop, vpY);
  ctx.stroke();
  ctx.strokeStyle = 'rgba(56, 189, 248, 0.82)';
  ctx.beginPath();
  ctx.moveTo(W * 0.5 + roadHalfBottom - 4, roadBottomY);
  ctx.quadraticCurveTo(ctrlX + roadHalfBottom * 0.45 - 2, ctrlY, endX + roadHalfTop, vpY);
  ctx.stroke();

  // Dashed centre line along the curve.
  ctx.save();
  ctx.strokeStyle = 'rgba(248, 246, 251, 0.58)';
  ctx.lineWidth = Math.max(2, W * 0.003);
  ctx.setLineDash([Math.max(6, W * 0.012), Math.max(8, W * 0.016)]);
  ctx.beginPath();
  ctx.moveTo(W * 0.5, roadBottomY);
  ctx.quadraticCurveTo(ctrlX, ctrlY, endX, vpY);
  ctx.stroke();
  ctx.restore();

  // Apex marker: appears on the corner side and lights up when looked at.
  const apexG = finiteNumber(telemetry.apexG, 0);
  const apexSide = apexG >= 0 ? 1 : -1;
  const apexStrength = clamp(Math.abs(apexG) / 2.4, 0, 1);
  if (apexStrength > 0.12) {
    const apexT = 0.62;
    const oneMinusT = 1 - apexT;
    const apexCenterX = oneMinusT * oneMinusT * W * 0.5
      + 2 * oneMinusT * apexT * ctrlX
      + apexT * apexT * endX;
    const apexY = oneMinusT * oneMinusT * roadBottomY
      + 2 * oneMinusT * apexT * ctrlY
      + apexT * apexT * vpY;
    const apexX = apexCenterX + apexSide * W * 0.055;
    const locked = (apexSide > 0 && lookYaw >= 14) || (apexSide < 0 && lookYaw <= -14);
    const pulse = 0.72 + 0.28 * Math.sin((telemetry.timeSec || 0) * 6);
    ctx.save();
    ctx.globalCompositeOperation = 'lighter';
    const apexColor = apexSide > 0 ? '56, 189, 248' : '255, 46, 88';
    const glow = ctx.createRadialGradient(apexX, apexY, 0, apexX, apexY, W * 0.085);
    glow.addColorStop(0, `rgba(${apexColor}, ${(locked ? 0.72 : 0.42) * pulse})`);
    glow.addColorStop(1, `rgba(${apexColor}, 0)`);
    ctx.fillStyle = glow;
    ctx.beginPath();
    ctx.arc(apexX, apexY, W * 0.085, 0, TAU);
    ctx.fill();
    ctx.fillStyle = `rgba(${apexColor}, ${locked ? 0.98 : 0.62})`;
    ctx.beginPath();
    ctx.moveTo(apexX, apexY - 14);
    ctx.lineTo(apexX + 11, apexY + 10);
    ctx.lineTo(apexX - 11, apexY + 10);
    ctx.closePath();
    ctx.fill();
    ctx.font = '700 10px ui-monospace, monospace';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'bottom';
    ctx.fillStyle = locked ? 'rgba(248, 246, 251, 0.96)' : 'rgba(163, 159, 176, 0.85)';
    ctx.fillText(locked ? 'APEX LOCK' : 'APEX', apexX, apexY - 18);
    ctx.restore();
  }

  // ── Cockpit dashboard, pillars and steering wheel ───────────────────────
  const dashTop = layout.cockpitY;
  const dashGrad = ctx.createLinearGradient(0, dashTop - 30, 0, H);
  dashGrad.addColorStop(0, '#101019');
  dashGrad.addColorStop(0.35, '#08080f');
  dashGrad.addColorStop(1, '#020206');
  ctx.fillStyle = dashGrad;
  ctx.beginPath();
  ctx.moveTo(-20, H + 20);
  ctx.lineTo(-20, dashTop + 26);
  ctx.quadraticCurveTo(W * 0.22, dashTop - 26, W * 0.5, dashTop - 30);
  ctx.quadraticCurveTo(W * 0.78, dashTop - 26, W + 20, dashTop + 26);
  ctx.lineTo(W + 20, H + 20);
  ctx.closePath();
  ctx.fill();

  // Dashboard additively-lit top edge.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  const dashEdge = ctx.createLinearGradient(0, 0, W, 0);
  dashEdge.addColorStop(0, 'rgba(255, 46, 88, 0.55)');
  dashEdge.addColorStop(0.5, 'rgba(139, 220, 255, 0.35)');
  dashEdge.addColorStop(1, 'rgba(56, 189, 248, 0.55)');
  ctx.strokeStyle = dashEdge;
  ctx.lineWidth = 1.4;
  ctx.beginPath();
  ctx.moveTo(-20, dashTop + 26);
  ctx.quadraticCurveTo(W * 0.22, dashTop - 26, W * 0.5, dashTop - 30);
  ctx.quadraticCurveTo(W * 0.78, dashTop - 26, W + 20, dashTop + 26);
  ctx.stroke();
  ctx.restore();

  // A-pillars.
  ctx.fillStyle = 'rgba(4, 4, 10, 0.92)';
  ctx.beginPath();
  ctx.moveTo(0, 0);
  ctx.lineTo(W * 0.085, 0);
  ctx.lineTo(W * 0.165, H * 0.82);
  ctx.lineTo(0, H);
  ctx.closePath();
  ctx.fill();
  ctx.beginPath();
  ctx.moveTo(W, 0);
  ctx.lineTo(W * 0.915, 0);
  ctx.lineTo(W * 0.835, H * 0.82);
  ctx.lineTo(W, H);
  ctx.closePath();
  ctx.fill();

  // Steering wheel rim (bottom-centre) rotated by look + lateral load.
  const wheelX = W * 0.5 + clamp(lookYaw * 0.25, -34, 34);
  const wheelY = H + H * 0.055;
  const wheelR = W * (layout.narrow ? 0.2 : 0.165);
  const wheelAngle = clamp((lookYaw * 0.42) + latG * 14, -75, 75) * (Math.PI / 180);
  ctx.save();
  ctx.translate(wheelX, wheelY);
  ctx.rotate(wheelAngle);
  ctx.strokeStyle = 'rgba(24, 25, 38, 0.98)';
  ctx.lineWidth = Math.max(12, wheelR * 0.105);
  ctx.beginPath();
  ctx.arc(0, 0, wheelR, Math.PI * 1.06, Math.PI * 1.94);
  ctx.stroke();
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.08)';
  ctx.lineWidth = 2;
  ctx.beginPath();
  ctx.arc(0, 0, wheelR + 5, Math.PI * 1.1, Math.PI * 1.9);
  ctx.stroke();
  // Spokes.
  ctx.strokeStyle = 'rgba(22, 23, 36, 0.96)';
  ctx.lineWidth = Math.max(7, wheelR * 0.06);
  strokeLine(ctx, -wheelR * 0.72, -wheelR * 0.62, -wheelR * 0.2, -wheelR * 0.2);
  strokeLine(ctx, wheelR * 0.72, -wheelR * 0.62, wheelR * 0.2, -wheelR * 0.2);
  strokeLine(ctx, 0, -wheelR * 0.92, 0, -wheelR * 0.22);
  // Top-centre marker stripe.
  ctx.strokeStyle = '#ff2e58';
  ctx.lineWidth = Math.max(4, wheelR * 0.035);
  strokeLine(ctx, 0, -wheelR * 1.0, 0, -wheelR * 0.79);
  ctx.restore();

  // Glass reflection streaks.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.fillStyle = 'rgba(139, 220, 255, 0.045)';
  ctx.beginPath();
  ctx.moveTo(W * 0.1, 0);
  ctx.lineTo(W * 0.24, 0);
  ctx.lineTo(W * 0.14, H * 0.62);
  ctx.lineTo(W * 0.02, H * 0.56);
  ctx.closePath();
  ctx.fill();
  ctx.fillStyle = 'rgba(255, 46, 88, 0.035)';
  ctx.beginPath();
  ctx.moveTo(W * 0.79, 0);
  ctx.lineTo(W * 0.9, 0);
  ctx.lineTo(W * 0.98, H * 0.48);
  ctx.lineTo(W * 0.88, H * 0.52);
  ctx.closePath();
  ctx.fill();
  ctx.restore();

  // ── Shift light bar (15 LEDs) ───────────────────────────────────────────
  const bar = layout.shiftBar;
  ctx.save();
  ctx.fillStyle = 'rgba(5, 6, 14, 0.68)';
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.1)';
  ctx.lineWidth = 1;
  roundedRectPath(ctx, bar.x - 12, bar.y - 8, bar.width + 24, bar.height + 16, 12);
  ctx.fill();
  ctx.stroke();
  const ledCount = Math.max(1, lights.leds.length);
  const gap = bar.gap;
  const ledW = Math.max(4, (bar.width - gap * (ledCount - 1)) / ledCount);
  const flashBright = lights.shiftFlash && (Math.floor((telemetry.timeSec || 0) * 12) % 2 === 0);
  for (let i = 0; i < ledCount; i += 1) {
    const state = lights.leds[i];
    const x = bar.x + i * (ledW + gap);
    let color = 'rgba(255, 255, 255, 0.08)';
    let glow = 0;
    if (state === 'green') { color = '#2dffb3'; glow = 8; }
    else if (state === 'amber') { color = '#f5c451'; glow = 9; }
    else if (state === 'crimson_flash') {
      if (lights.shiftFlash && !flashBright) { color = 'rgba(255, 46, 88, 0.28)'; glow = 0; }
      else { color = '#ff2e58'; glow = 14; }
    }
    ctx.save();
    if (glow > 0) {
      ctx.shadowColor = color;
      ctx.shadowBlur = glow;
    }
    ctx.fillStyle = color;
    roundedRectPath(ctx, x, bar.y, ledW, bar.height, 4);
    ctx.fill();
    ctx.restore();
  }
  ctx.restore();

  // ── HUD: gear, speed, RPM, lap delta ────────────────────────────────────
  ctx.save();
  ctx.textBaseline = 'alphabetic';
  // Gear + speed block on dashboard.
  ctx.font = '800 46px ui-monospace, "JetBrains Mono", monospace';
  ctx.textAlign = 'left';
  ctx.fillStyle = '#f8f6fb';
  ctx.shadowColor = 'rgba(255, 46, 88, 0.55)';
  ctx.shadowBlur = 16;
  ctx.fillText(`G${telemetry.gear}`, layout.gear.x, layout.gear.y + 38);
  ctx.shadowBlur = 0;
  ctx.font = '800 30px ui-monospace, "JetBrains Mono", monospace';
  ctx.fillStyle = '#8bdcff';
  ctx.fillText(`${Math.round(telemetry.speedKmh)}`, layout.speed.x, layout.speed.y + 26);
  ctx.font = '600 11px ui-monospace, "JetBrains Mono", monospace';
  ctx.fillStyle = 'rgba(163, 159, 176, 0.9)';
  ctx.fillText('km/h', layout.speed.x + 64, layout.speed.y + 26);
  // RPM readout bar.
  const rpmRatio = clamp(telemetry.rpm / Math.max(1, telemetry.maxRpm), 0, 1);
  const rpmBarW = Math.min(180, W * 0.2);
  ctx.fillStyle = 'rgba(255, 255, 255, 0.09)';
  roundedRectPath(ctx, layout.speed.x, layout.speed.y + 36, rpmBarW, 6, 3);
  ctx.fill();
  ctx.fillStyle = rpmRatio >= SHIFT_FLASH_RATIO ? '#ff2e58' : rpmRatio >= SHIFT_AMBER_LIMIT ? '#f5c451' : '#2dffb3';
  roundedRectPath(ctx, layout.speed.x, layout.speed.y + 36, rpmBarW * rpmRatio, 6, 3);
  ctx.fill();
  ctx.font = '600 10px ui-monospace, "JetBrains Mono", monospace';
  ctx.fillStyle = 'rgba(248, 246, 251, 0.82)';
  ctx.fillText(`${Math.round(telemetry.rpm)} RPM · ${telemetry.lap >= 1 ? `LAP ${telemetry.lap}` : ''}`, layout.speed.x, layout.speed.y + 58);

  // Profile + lap delta top-left / top-right on canvas.
  ctx.font = '700 10px ui-monospace, "JetBrains Mono", monospace';
  ctx.textAlign = 'left';
  ctx.fillStyle = 'rgba(248, 246, 251, 0.82)';
  ctx.fillText(`${profile.label.toUpperCase()} · ${profile.fovDeg}° FOV · ${Math.round(telemetry.progress * 100)}%`, layout.pad, H - 12);
  const deltaVal = finiteNumber(telemetry.lapDeltaSec, 0);
  ctx.textAlign = 'right';
  ctx.font = '700 12px ui-monospace, "JetBrains Mono", monospace';
  ctx.fillStyle = deltaVal <= 0 ? '#2dffb3' : '#ff6b8b';
  ctx.fillText(`Δ ${formatLapDelta(deltaVal)}s`, layout.delta.x, layout.delta.y + 20);
  ctx.font = '600 9px ui-monospace, "JetBrains Mono", monospace';
  ctx.fillStyle = 'rgba(163, 159, 176, 0.85)';
  ctx.fillText(`BEST ${telemetry.bestLapSec === null ? '—' : formatLapTime(telemetry.bestLapSec)}`, layout.delta.x, layout.delta.y + 36);
  ctx.restore();

  // ── G-force ball ────────────────────────────────────────────────────────
  const gb = layout.gBall;
  if (gb.y > layout.cockpitY - gb.r * 1.4) gb.y = layout.cockpitY - gb.r * 1.4;
  ctx.save();
  ctx.fillStyle = 'rgba(5, 6, 14, 0.72)';
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.16)';
  ctx.lineWidth = 1;
  ctx.beginPath();
  ctx.arc(gb.x, gb.y, gb.r, 0, TAU);
  ctx.fill();
  ctx.stroke();
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.12)';
  ctx.beginPath();
  ctx.arc(gb.x, gb.y, gb.r * 0.5, 0, TAU);
  ctx.stroke();
  strokeLine(ctx, gb.x - gb.r, gb.y, gb.x + gb.r, gb.y);
  strokeLine(ctx, gb.x, gb.y - gb.r, gb.x, gb.y + gb.r);
  const dotX = gb.x + clamp(latG / 3.5, -1, 1) * gb.r * 0.86;
  const dotY = gb.y - clamp(longG / 4.5, -1, 1) * gb.r * 0.86;
  ctx.globalCompositeOperation = 'lighter';
  const dotGlow = ctx.createRadialGradient(dotX, dotY, 0, dotX, dotY, gb.r * 0.5);
  dotGlow.addColorStop(0, 'rgba(255, 46, 88, 0.95)');
  dotGlow.addColorStop(0.45, 'rgba(255, 46, 88, 0.4)');
  dotGlow.addColorStop(1, 'rgba(255, 46, 88, 0)');
  ctx.fillStyle = dotGlow;
  ctx.beginPath();
  ctx.arc(dotX, dotY, gb.r * 0.5, 0, TAU);
  ctx.fill();
  ctx.fillStyle = '#ffffff';
  ctx.beginPath();
  ctx.arc(dotX, dotY, Math.max(3, gb.r * 0.16), 0, TAU);
  ctx.fill();
  ctx.globalCompositeOperation = 'source-over';
  ctx.font = '600 8px ui-monospace, "JetBrains Mono", monospace';
  ctx.textAlign = 'center';
  ctx.fillStyle = 'rgba(163, 159, 176, 0.9)';
  ctx.fillText('G-BALL', gb.x, gb.y + gb.r + 12);
  ctx.restore();

  // ── Four-corner tire temperature blocks ─────────────────────────────────
  ctx.save();
  for (const tire of layout.tires) {
    const temp = finiteNumber(telemetry.tireTemps?.[tire.key], 80);
    ctx.fillStyle = 'rgba(5, 6, 14, 0.74)';
    ctx.strokeStyle = tireColor(temp);
    ctx.lineWidth = 1.4;
    roundedRectPath(ctx, tire.x, tire.y, tire.w, tire.h, 8);
    ctx.fill();
    ctx.stroke();
    ctx.font = '700 8px ui-monospace, "JetBrains Mono", monospace';
    ctx.textAlign = 'left';
    ctx.textBaseline = 'top';
    ctx.fillStyle = 'rgba(163, 159, 176, 0.92)';
    ctx.fillText(tire.key.toUpperCase(), tire.x + 6, tire.y + 5);
    ctx.font = '800 13px ui-monospace, "JetBrains Mono", monospace';
    ctx.textBaseline = 'bottom';
    ctx.fillStyle = tireColor(temp);
    ctx.fillText(`${Math.round(temp)}°`, tire.x + 6, tire.y + tire.h - 5);
  }
  ctx.restore();

  // ── 6DoF head-look reticle ──────────────────────────────────────────────
  const reticleX = layout.reticle.x + (lookYaw / 165) * W * 0.22;
  const reticleY = layout.reticle.y - (lookPitch / 150) * H * 0.18;
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.strokeStyle = frozen ? 'rgba(139, 220, 255, 0.95)' : 'rgba(56, 189, 248, 0.78)';
  ctx.lineWidth = 1.4;
  ctx.beginPath();
  ctx.arc(reticleX, reticleY, 10, 0, TAU);
  ctx.stroke();
  strokeLine(ctx, reticleX - 17, reticleY, reticleX - 5, reticleY);
  strokeLine(ctx, reticleX + 5, reticleY, reticleX + 17, reticleY);
  strokeLine(ctx, reticleX, reticleY - 17, reticleX, reticleY - 5);
  strokeLine(ctx, reticleX, reticleY + 5, reticleX, reticleY + 17);
  ctx.fillStyle = 'rgba(248, 246, 251, 0.95)';
  ctx.beginPath();
  ctx.arc(reticleX, reticleY, 2.2, 0, TAU);
  ctx.fill();
  ctx.font = '600 9px ui-monospace, "JetBrains Mono", monospace';
  ctx.textAlign = 'left';
  ctx.textBaseline = 'middle';
  ctx.fillStyle = 'rgba(139, 220, 255, 0.9)';
  ctx.fillText(`${lookYaw.toFixed(0)}° / ${lookPitch.toFixed(0)}°`, reticleX + 15, reticleY - 12);
  ctx.restore();

  // ── Freeze overlay + vignette ───────────────────────────────────────────
  if (frozen) {
    ctx.save();
    ctx.strokeStyle = 'rgba(56, 189, 248, 0.85)';
    ctx.lineWidth = 3;
    ctx.strokeRect(1.5, 1.5, W - 3, H - 3);
    ctx.fillStyle = 'rgba(56, 189, 248, 0.14)';
    roundedRectPath(ctx, W * 0.5 - 68, H * 0.5 - 18, 136, 36, 18);
    ctx.fill();
    ctx.font = '700 12px ui-monospace, "JetBrains Mono", monospace';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.fillStyle = '#ffffff';
    ctx.fillText('VIEW FROZEN', W * 0.5, H * 0.5);
    ctx.restore();
  }

  const vignette = ctx.createRadialGradient(W * 0.5, H * 0.48, Math.min(W, H) * 0.3, W * 0.5, H * 0.48, Math.max(W, H) * 0.72);
  vignette.addColorStop(0, 'rgba(0, 0, 0, 0)');
  vignette.addColorStop(0.78, 'rgba(0, 0, 0, 0.16)');
  vignette.addColorStop(1, 'rgba(0, 0, 0, 0.62)');
  ctx.fillStyle = vignette;
  ctx.fillRect(0, 0, W, H);

  ctx.restore();
}

/* ── 11. Mountable interactive controller ──────────────────────────────────── */

const mountedInstances = new WeakMap();

/**
 * Mount the Interactive 6DoF TrackIR Cockpit & Sim-Racing Telemetry Demo.
 *
 * @param {HTMLElement|string} containerEl
 * @param {object} [options]
 * @returns {object|null} controller with `{ setHeadPose, setProfile, recenter, toggleFreeze, getState, step, destroy, ... }`
 */
export function mountTrackIrCockpitDemo(containerEl, options = {}) {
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

  ensureTrackIrStyles(doc, target);

  /* ── Animation frame / clock wiring ─────────────────────────────────── */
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

  /* ── Initial state ──────────────────────────────────────────────────── */
  const initialProfile = resolveSimProfile(
    typeof opts.profileId === 'string' ? opts.profileId : DEFAULT_PROFILE_ID,
  ) || SIM_PROFILES[DEFAULT_PROFILE_ID];

  const state = {
    profileId: initialProfile.id,
    headPose: normalizeHeadPose(opts.headPose || {}),
    frozen: false,
    frozenLook: { yawDeg: 0, pitchDeg: 0, rollDeg: 0 },
    telemetry: stepSimTelemetry(createSimTelemetryState(), 0),
    announcement: '',
  };
  if (state.headPose.yawDeg !== 0 || state.headPose.pitchDeg !== 0 || state.headPose.rollDeg !== 0) {
    state.frozenLook = computeLookAngles(state.headPose, initialProfile);
  }

  let running = false;
  let destroyed = false;
  let rafId = null;
  let lastTs = null;
  let cssWidth = clamp(Math.round(finiteNumber(opts.width, 960)), 280, 1920);
  let cssHeight = clamp(Math.round(finiteNumber(opts.height, 540)), 220, 1080);
  let dpr = 1;
  let layout = computeCockpitLayout(cssWidth, cssHeight);
  let dragState = null;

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

  /* ── DOM construction & refs ────────────────────────────────────────── */
  const initialSnapshot = buildInitialSnapshot();
  if ('innerHTML' in target) target.innerHTML = buildTrackIrMarkup(initialSnapshot);
  const q = (sel) => (typeof target.querySelector === 'function' ? target.querySelector(sel) : null);
  const qa = (sel) => (typeof target.querySelectorAll === 'function' ? Array.from(target.querySelectorAll(sel)) : []);

  const refs = {
    profileBtns: qa('[data-tir-action="set-profile"]').map((el) => ({
      el,
      id: el.getAttribute('data-tir-profile'),
    })),
    recenterBtn: q('[data-tir-action="recenter"]'),
    freezeBtn: q('[data-tir-action="freeze-view"]'),
    freezeLabel: q('[data-tir-freeze-label]'),
    freezeBadge: q('[data-tir-freeze-badge]'),
    profileLabel: q('[data-tir-profile-label]'),
    modeBadge: q('[data-tir-mode-badge]'),
    canvas: q('[data-tir-canvas]'),
    sliders: qa('[data-tir-input]').map((el) => ({
      el,
      axis: el.getAttribute('data-tir-input'),
    })),
    headOut: {
      yaw: q('[data-tir-head-yaw]'),
      pitch: q('[data-tir-head-pitch]'),
      roll: q('[data-tir-head-roll]'),
    },
    lookOut: {
      yaw: q('[data-tir-look-yaw]'),
      pitch: q('[data-tir-look-pitch]'),
      roll: q('[data-tir-look-roll]'),
    },
    hex: q('[data-tir-hex]'),
    packetReadout: q('[data-tir-packet-readout]'),
    gear: q('[data-tir-gear]'),
    speed: q('[data-tir-speed]'),
    rpm: q('[data-tir-rpm]'),
    lap: q('[data-tir-lap]'),
    delta: q('[data-tir-delta]'),
    latG: q('[data-tir-lat-g]'),
    longG: q('[data-tir-long-g]'),
    bestLap: q('[data-tir-best-lap]'),
    shiftBadge: q('[data-tir-shift-badge]'),
    shiftLabel: q('.tir-shift-label'),
    ledStrip: q('[data-tir-led-strip]'),
    leds: qa('[data-tir-led]').map((el) => ({ el, index: Number(el.getAttribute('data-tir-led')) })),
    tires: qa('[data-tir-tire]').map((el) => ({
      el,
      key: el.getAttribute('data-tir-tire'),
      valueEl: typeof el.querySelector === 'function'
        ? (el.querySelector('[data-tir-tire-value]') || q(`[data-tir-tire-value="${el.getAttribute('data-tir-tire')}"]`))
        : q(`[data-tir-tire-value="${el.getAttribute('data-tir-tire')}"]`),
    })),
    tireValues: qa('[data-tir-tire-value]').map((el) => ({
      el,
      key: el.getAttribute('data-tir-tire-value'),
    })),
    live: q('[data-tir-live]'),
  };

  const canvas = refs.canvas;
  const ctx = canvas && typeof canvas.getContext === 'function'
    ? (() => { try { return canvas.getContext('2d'); } catch { return null; } })()
    : null;

  /* ── Core snapshot helpers ──────────────────────────────────────────── */
  function currentProfile() {
    return SIM_PROFILES[state.profileId] || SIM_PROFILES[DEFAULT_PROFILE_ID];
  }

  function currentLook() {
    if (state.frozen) {
      return {
        yawDeg: state.frozenLook.yawDeg,
        pitchDeg: state.frozenLook.pitchDeg,
        rollDeg: state.frozenLook.rollDeg,
      };
    }
    return computeLookAngles(state.headPose, currentProfile());
  }

  function buildSnapshot() {
    const profile = currentProfile();
    const look = currentLook();
    const headPose = { ...state.headPose };
    const bytes = encodeOpenTrackPacket48(
      headPose.xCm, headPose.yCm, headPose.zCm,
      look.yawDeg, look.pitchDeg, look.rollDeg,
    );
    const packet = decodeOpenTrackPacket48(bytes);
    const telemetry = cloneTelemetry(state.telemetry);
    const lights = computeShiftLights(telemetry.rpm, telemetry.maxRpm, TRACKIR_LED_COUNT);
    return {
      profileId: profile.id,
      profileLabel: profile.label,
      profileSim: profile.sim,
      profileAccent: profile.accent,
      fovDeg: profile.fovDeg ?? TRACKIR_FOV_DEG,
      headPose,
      look,
      frozen: state.frozen,
      running,
      destroyed,
      timeSec: telemetry.timeSec,
      packetBytes: Array.from(bytes),
      packetHex: formatOpenTrackHex(bytes),
      packet,
      shiftLights: lights,
      telemetry,
      profileAxis: {
        yaw: { ...profile.yaw },
        pitch: { ...profile.pitch },
        roll: { ...profile.roll },
      },
      udp: {
        host: '127.0.0.1',
        port: OPENTRACK_UDP_PORT,
        packetBytes: OPENTRACK_PACKET_BYTES,
      },
      announcement: state.announcement,
    };
  }

  function buildInitialSnapshot() {
    const profile = initialProfile;
    const pose = { ...state.headPose };
    const look = computeLookAngles(pose, profile);
    const bytes = encodeOpenTrackPacket48(pose.xCm, pose.yCm, pose.zCm, look.yawDeg, look.pitchDeg, look.rollDeg);
    const telemetry = cloneTelemetry(state.telemetry);
    return {
      profileId: profile.id,
      profileLabel: profile.label,
      headPose: pose,
      look,
      frozen: false,
      packetHex: formatOpenTrackHex(bytes),
      shiftLights: computeShiftLights(telemetry.rpm, telemetry.maxRpm, TRACKIR_LED_COUNT),
      telemetry,
      timeSec: telemetry.timeSec,
    };
  }

  /* ── Sizing & canvas rendering ──────────────────────────────────────── */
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
    const h = clamp(Math.round(rectH || clientH || cssHeight), 220, 1080);
    const rawDpr = Number(opts.devicePixelRatio ?? win?.devicePixelRatio ?? globalThis.devicePixelRatio ?? 1);
    dpr = clamp(Number.isFinite(rawDpr) && rawDpr > 0 ? rawDpr : 1, 1, 2.5);
    const bw = Math.round(w * dpr);
    const bh = Math.round(h * dpr);
    const changed = w !== cssWidth || h !== cssHeight || canvas.width !== bw || canvas.height !== bh;
    cssWidth = w;
    cssHeight = h;
    if (canvas.width !== bw) canvas.width = bw;
    if (canvas.height !== bh) canvas.height = bh;
    layout = computeCockpitLayout(w, h);
    if (ctx && typeof ctx.setTransform === 'function') {
      try { ctx.setTransform(dpr, 0, 0, dpr, 0, 0); } catch { /* ignore */ }
    } else if (ctx && typeof ctx.scale === 'function') {
      try { ctx.scale(dpr, dpr); } catch { /* ignore */ }
    }
    return changed;
  }

  function render() {
    if (destroyed || !ctx) return;
    if (!layout) layout = computeCockpitLayout(cssWidth, cssHeight);
    const snap = buildSnapshot();
    try {
      renderCockpitCanvas(ctx, layout, snap);
    } catch {
      // Canvas drawing must never break the interactive controls.
    }
  }

  /* ── DOM sync ───────────────────────────────────────────────────────── */
  function setText(el, text) {
    if (el && 'textContent' in el) el.textContent = text;
  }

  function announce(text) {
    state.announcement = String(text);
    setText(refs.live, state.announcement);
  }

  function syncUI() {
    if (destroyed) return;
    const snap = buildSnapshot();
    const { profileId, profileLabel, headPose, look, telemetry, shiftLights, frozen } = snap;

    for (const btn of refs.profileBtns) {
      const active = btn.id === profileId;
      if (btn.el.classList) btn.el.classList.toggle('is-active', active);
      btn.el.setAttribute('aria-pressed', active ? 'true' : 'false');
    }
    if (refs.freezeBtn) {
      if (refs.freezeBtn.classList) refs.freezeBtn.classList.toggle('is-on', frozen);
      refs.freezeBtn.setAttribute('aria-pressed', frozen ? 'true' : 'false');
    }
    setText(refs.freezeLabel, frozen ? 'ON' : 'OFF');
    setText(refs.freezeBadge, frozen ? 'VIEW FROZEN' : '6DoF LIVE');
    if (refs.freezeBadge && refs.freezeBadge.classList) refs.freezeBadge.classList.toggle('is-frozen', frozen);
    setText(refs.profileLabel, profileLabel);
    setText(refs.modeBadge, `${profileLabel} · 48-byte UDP`);

    for (const slider of refs.sliders) {
      const axis = slider.axis;
      if (axis === 'yaw' || axis === 'pitch' || axis === 'roll') {
        const value = headPose[`${axis}Deg`];
        if ('value' in slider.el) slider.el.value = round(value, 1).toFixed(1);
        setText(refs.headOut[axis], `${round(value, 1).toFixed(1)}°`);
      }
    }
    setText(refs.lookOut.yaw, `${look.yawDeg.toFixed(1)}°`);
    setText(refs.lookOut.pitch, `${look.pitchDeg.toFixed(1)}°`);
    setText(refs.lookOut.roll, `${look.rollDeg.toFixed(1)}°`);

    setText(refs.hex, snap.packetHex);
    setText(
      refs.packetReadout,
      `X ${headPose.xCm.toFixed(1)} cm · Y ${headPose.yCm.toFixed(1)} cm · Z ${headPose.zCm.toFixed(1)} cm · Yaw ${look.yawDeg.toFixed(1)}° · Pitch ${look.pitchDeg.toFixed(1)}° · Roll ${look.rollDeg.toFixed(1)}°`,
    );

    setText(refs.gear, `G${telemetry.gear}`);
    setText(refs.speed, String(Math.round(telemetry.speedKmh)));
    setText(refs.rpm, String(Math.round(telemetry.rpm)));
    setText(refs.lap, `L${telemetry.lap} · ${Math.round(telemetry.progress * 100)}%`);
    setText(refs.delta, formatLapDelta(telemetry.lapDeltaSec));
    setText(refs.latG, telemetry.lateralG.toFixed(2));
    setText(refs.longG, telemetry.longitudinalG.toFixed(2));
    setText(refs.bestLap, `BEST ${telemetry.bestLapSec === null ? '—' : formatLapTime(telemetry.bestLapSec)}`);

    const shiftLabel = shiftLights.shiftFlash
      ? 'SHIFT NOW'
      : shiftLights.redline
        ? 'REDLINE'
        : `${Math.round(clamp(shiftLights.ratio, 0, 1) * 100)}%`;
    setText(refs.shiftBadge, shiftLabel);
    if (refs.shiftBadge) refs.shiftBadge.setAttribute('data-zone', shiftLights.zone);
    setText(refs.shiftLabel, `SHIFT LIGHTS · ${Math.round(clamp(shiftLights.ratio, 0, 1) * 100)}%`);

    for (const led of refs.leds) {
      const ledState = shiftLights.leds[Math.floor(led.index)] || 'off';
      led.el.setAttribute('data-state', ledState);
    }
    for (const tire of refs.tireValues) {
      const temp = telemetry.tireTemps[tire.key] ?? 80;
      setText(tire.el, `${Math.round(temp)}°C`);
    }
    for (const tire of refs.tires) {
      const temp = telemetry.tireTemps[tire.key] ?? 80;
      if (tire.el.setAttribute) tire.el.setAttribute('data-temp-band', tireBand(temp));
      if (tire.valueEl) setText(tire.valueEl, `${Math.round(temp)}°C`);
    }

    render();
    return snap;
  }

  function notifyChange(snap) {
    if (typeof opts.onChange !== 'function') return;
    try { opts.onChange(snap || buildSnapshot()); } catch { /* host callback errors ignored */ }
  }

  /* ── State mutations ────────────────────────────────────────────────── */
  function setHeadPose(yawOrPose, pitchDeg, rollDeg) {
    if (destroyed) return null;
    const current = state.headPose;
    let next;
    if (yawOrPose && typeof yawOrPose === 'object') {
      next = normalizeHeadPose({
        yawDeg: yawOrPose.yawDeg ?? yawOrPose.yaw ?? current.yawDeg,
        pitchDeg: yawOrPose.pitchDeg ?? yawOrPose.pitch ?? current.pitchDeg,
        rollDeg: yawOrPose.rollDeg ?? yawOrPose.roll ?? current.rollDeg,
        xCm: yawOrPose.xCm ?? yawOrPose.x ?? current.xCm,
        yCm: yawOrPose.yCm ?? yawOrPose.y ?? current.yCm,
        zCm: yawOrPose.zCm ?? yawOrPose.z ?? current.zCm,
      });
    } else {
      next = normalizeHeadPose({
        yawDeg: finiteNumber(yawOrPose, current.yawDeg),
        pitchDeg: finiteNumber(pitchDeg, current.pitchDeg),
        rollDeg: finiteNumber(rollDeg, current.rollDeg),
        xCm: current.xCm,
        yCm: current.yCm,
        zCm: current.zCm,
      });
    }
    state.headPose = next;
    const snap = syncUI();
    notifyChange(snap);
    return { ...currentLook() };
  }

  function setProfile(profileId) {
    if (destroyed) return null;
    const profile = resolveSimProfile(profileId);
    if (!profile) return null;
    state.profileId = profile.id;
    const snap = syncUI();
    announce(`${profile.label} profile loaded · ${profile.blurb}`);
    notifyChange(snap);
    return profile.id;
  }

  function recenter() {
    if (destroyed) return null;
    state.headPose = normalizeHeadPose({});
    if (state.frozen) state.frozenLook = { yawDeg: 0, pitchDeg: 0, rollDeg: 0 };
    const snap = syncUI();
    announce('Head tracker tared to centre.');
    notifyChange(snap);
    return { ...currentLook() };
  }

  function toggleFreeze(force) {
    if (destroyed) return null;
    const next = typeof force === 'boolean' ? force : !state.frozen;
    if (next === state.frozen) return state.frozen;
    if (next) {
      state.frozenLook = computeLookAngles(state.headPose, currentProfile());
      state.frozen = true;
      announce('View frozen at current look angle.');
    } else {
      state.frozen = false;
      announce('View unfrozen · 6DoF tracking live.');
    }
    const snap = syncUI();
    notifyChange(snap);
    return state.frozen;
  }

  function advanceTelemetry(dtMs) {
    const dt = clamp(finiteNumber(dtMs, 0), 0, 30000);
    if (dt > 0) state.telemetry = stepSimTelemetry(state.telemetry, dt / 1000);
  }

  function step(dtMs = 16.6667) {
    if (destroyed) return null;
    advanceTelemetry(dtMs);
    const snap = syncUI();
    notifyChange(snap);
    return snap;
  }

  /* ── Events ─────────────────────────────────────────────────────────── */
  function handleClick(event) {
    if (destroyed) return;
    const el = event && event.target;
    const trigger = el && typeof el.closest === 'function' ? el.closest('[data-tir-action]') : null;
    if (!trigger) return;
    if (typeof target.contains === 'function' && !target.contains(trigger)) return;
    const action = trigger.getAttribute('data-tir-action');
    if (action === 'set-profile') {
      setProfile(trigger.getAttribute('data-tir-profile'));
    } else if (action === 'recenter') {
      recenter();
    } else if (action === 'freeze-view') {
      toggleFreeze();
    }
  }

  function handleInput(event) {
    if (destroyed) return;
    const el = event && event.target;
    if (!el) return;
    const trigger = typeof el.closest === 'function'
      ? el.closest('[data-tir-input]')
      : (typeof el.getAttribute === 'function' && el.getAttribute('data-tir-input') ? el : null);
    if (!trigger) return;
    const axis = trigger.getAttribute('data-tir-input');
    const rawValue = el.value !== undefined && el.value !== null ? el.value : trigger.getAttribute('value');
    const value = finiteNumber(rawValue, NaN);
    if (!Number.isFinite(value)) return;
    if (axis === 'yaw') setHeadPose({ yawDeg: value });
    else if (axis === 'pitch') setHeadPose({ pitchDeg: value });
    else if (axis === 'roll') setHeadPose({ rollDeg: value });
  }

  function handleKeyDown(event) {
    if (destroyed) return;
    const key = event && event.key;
    if (typeof key !== 'string') return;
    const stepSize = event.shiftKey ? 5 : 2;
    let handled = true;
    switch (key) {
      case 'ArrowLeft':
        setHeadPose({ yawDeg: state.headPose.yawDeg - stepSize });
        break;
      case 'ArrowRight':
        setHeadPose({ yawDeg: state.headPose.yawDeg + stepSize });
        break;
      case 'ArrowUp':
        setHeadPose({ pitchDeg: state.headPose.pitchDeg + stepSize });
        break;
      case 'ArrowDown':
        setHeadPose({ pitchDeg: state.headPose.pitchDeg - stepSize });
        break;
      case 'q':
      case 'Q':
        setHeadPose({ rollDeg: state.headPose.rollDeg - stepSize });
        break;
      case 'e':
      case 'E':
        setHeadPose({ rollDeg: state.headPose.rollDeg + stepSize });
        break;
      case 'r':
      case 'R':
        recenter();
        break;
      case 'f':
      case 'F':
        toggleFreeze();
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

  function pointerPoint(event) {
    let rect = null;
    try {
      rect = canvas && typeof canvas.getBoundingClientRect === 'function' ? canvas.getBoundingClientRect() : null;
    } catch { rect = null; }
    const width = rect && Number.isFinite(rect.width) && rect.width > 0 ? rect.width : cssWidth;
    const height = rect && Number.isFinite(rect.height) && rect.height > 0 ? rect.height : cssHeight;
    return {
      x: finiteNumber(event?.clientX, 0),
      y: finiteNumber(event?.clientY, 0),
      width,
      height,
    };
  }

  function handlePointerDown(event) {
    if (destroyed || !canvas) return;
    const button = finiteNumber(event?.button, 0);
    if (button !== 0 && event?.pointerType !== 'touch') return;
    event.preventDefault?.();
    try { canvas.focus?.(); } catch { /* ignore */ }
    const point = pointerPoint(event);
    dragState = {
      pointerId: event?.pointerId ?? 1,
      startX: point.x,
      startY: point.y,
      startYaw: state.headPose.yawDeg,
      startPitch: state.headPose.pitchDeg,
      width: Math.max(120, point.width),
      height: Math.max(80, point.height),
    };
    try { canvas.setPointerCapture?.(dragState.pointerId); } catch { /* ignore */ }
  }

  function handlePointerMove(event) {
    if (destroyed || !dragState) return;
    if (event?.pointerId !== undefined && event.pointerId !== dragState.pointerId) return;
    event.preventDefault?.();
    const point = pointerPoint(event);
    const dx = point.x - dragState.startX;
    const dy = point.y - dragState.startY;
    const yaw = dragState.startYaw + (dx / dragState.width) * (HEAD_LIMITS.yaw * 2);
    const pitch = dragState.startPitch - (dy / dragState.height) * (HEAD_LIMITS.pitch * 2);
    setHeadPose({ yawDeg: yaw, pitchDeg: pitch });
  }

  function handlePointerUp(event) {
    if (!dragState) return;
    if (event?.pointerId !== undefined && event.pointerId !== dragState.pointerId) return;
    try { canvas?.releasePointerCapture?.(dragState.pointerId); } catch { /* ignore */ }
    dragState = null;
  }

  /* ── Animation loop ─────────────────────────────────────────────────── */
  function frameLoop(timestamp) {
    if (!running || destroyed) return;
    const ts = Number.isFinite(timestamp) ? timestamp : clockNow();
    const dtMs = lastTs === null ? 16.6667 : clamp(ts - lastTs, 0, 120);
    lastTs = ts;
    advanceTelemetry(dtMs);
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
    dragState = null;
    for (const dispose of disposers.splice(0)) {
      try { dispose(); } catch { /* ignore */ }
    }
    if ('innerHTML' in target) target.innerHTML = '';
    if (mountedInstances.get(target) === controller) mountedInstances.delete(target);
    return true;
  }

  /* ── Wire events ────────────────────────────────────────────────────── */
  listen(target, 'click', handleClick);
  listen(target, 'input', handleInput);
  listen(canvas, 'keydown', handleKeyDown);
  listen(canvas, 'pointerdown', handlePointerDown);
  listen(canvas, 'contextmenu', (event) => event?.preventDefault?.());
  if (win && typeof win.addEventListener === 'function' && win !== canvas) {
    listen(win, 'pointermove', handlePointerMove);
    listen(win, 'pointerup', handlePointerUp);
    listen(win, 'pointercancel', handlePointerUp);
  } else {
    listen(canvas, 'pointermove', handlePointerMove);
    listen(canvas, 'pointerup', handlePointerUp);
    listen(canvas, 'pointercancel', handlePointerUp);
  }
  listen(win, 'resize', () => {
    if (destroyed) return;
    if (resize()) render();
  });
  listen(doc, 'visibilitychange', () => { lastTs = null; });

  /* ── Controller ─────────────────────────────────────────────────────── */
  const controller = {
    containerEl: target,
    rootEl: q('[data-tir-root]'),
    canvas,
    ctx,
    elements: refs,

    get running() { return running; },
    get destroyed() { return destroyed; },
    get profileId() { return state.profileId; },
    get frozen() { return state.frozen; },

    setHeadPose,
    setProfile,
    recenter,
    toggleFreeze,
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
  announce(`${initialProfile.label} profile loaded · drag or slide to look around.`);
  const shouldAutoStart = typeof opts.autoStart === 'boolean' ? opts.autoStart : !prefersReducedMotion();
  if (shouldAutoStart) start();

  return controller;
}

export default mountTrackIrCockpitDemo;
