// Blood Aura — Interactive 6DoF Wall-Pinned Smart Home & Optical IPD Calibration Lab.
//
// Standalone, zero-dependency ES module for the Blood Aura marketing site.
// Pure helpers (`DEFAULT_SMART_DEVICES`, `SMART_SCENES`, `applySmartScene`,
// `toggleSmartDevice`, `computeOpticalCalibration`, `computeOpticalPreviewModel`,
// `buildSmartHomeCalibrationMarkup`, ...) are safe to import from Node tests and
// SSR: no DOM access happens at import time.
//
// `mountSmartHomeCalibrationDemo(containerEl, options)` renders a 2-tab
// obsidian-glass lab:
//   1. 6DoF Wall-Pinned Smart Home — room wireframe with Matter / Home Assistant
//      orbs pinned to (x, y) wall coordinates, 4 lighting scenes and a
//      confirmation-gated Matter smart lock.
//   2. Optical IPD & Prescription Calibration — live binocular Vernier
//      alignment preview for 1920×1200 / 70° FOV / 32 PPD with per-eye IPD,
//      eye relief, prescription inserts and a corner-safe HUD viewport overlay.

/* ── Constants ─────────────────────────────────────────────────────────────── */

export const SMART_HOME_CALIBRATION_STYLE_ID = 'smarthome-calibration-demo-styles';
export const CALIBRATION_TABS = Object.freeze(['smarthome', 'optics']);
export const DEFAULT_CALIBRATION_TAB = 'smarthome';

export const OPTICAL_SPEC = Object.freeze({
  widthPx: 1920,
  heightPx: 1200,
  fovDeg: 70,
  ppd: 32,
  nominalIpdMm: 64,
  nominalEyeReliefMm: 18,
});

export const CALIBRATION_RANGES = Object.freeze({
  ipdMm: Object.freeze({ min: 52, max: 78, step: 0.5, default: 64 }),
  eyeReliefMm: Object.freeze({ min: 12, max: 24, step: 0.5, default: 18 }),
  diopter: Object.freeze({ min: -8, max: 8, step: 0.25, default: 0 }),
  temperatureC: Object.freeze({ min: 16, max: 28, step: 0.5 }),
  percent: Object.freeze({ min: 0, max: 100, step: 1 }),
});

export const DEFAULT_CALIBRATION = Object.freeze({
  ipdMm: 64,
  eyeReliefMm: 18,
  prescriptionEnabled: false,
  leftDiopter: 0,
  rightDiopter: 0,
});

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

const signed = (value, places = 2) => {
  const fixed = Number(value).toFixed(places);
  return Number(value) > 0 ? `+${fixed}` : fixed;
};

/* ── 1. Matter / Home Assistant wall-pinned devices ────────────────────────── */

/**
 * Six room-pinned devices. Every device carries numeric `(x, y)` wall
 * coordinates in percent (0–100, origin top-left of the wall plane), an `on`
 * state, a derived `state` label, numeric `brightness` and `temperature`
 * readouts, and `requiresConfirmation` on security devices (the smart lock).
 */
export const DEFAULT_SMART_DEVICES = Object.freeze([
  Object.freeze({
    entityId: 'light.living_room_hue_strip',
    name: 'Living Room Hue Strip',
    room: 'Living Room',
    kind: 'light',
    integration: 'Matter · Thread',
    protocol: 'Matter',
    x: 16,
    y: 74,
    on: true,
    state: 'on',
    brightness: 62,
    color: '#ff2e58',
    temperature: 21.5,
    targetTemperature: null,
    locked: null,
    position: null,
    volume: null,
    requiresConfirmation: false,
    security: false,
  }),
  Object.freeze({
    entityId: 'light.ceiling_lights',
    name: 'Ceiling Lights',
    room: 'Living Room',
    kind: 'light',
    integration: 'Matter · Wi-Fi',
    protocol: 'Matter',
    x: 50,
    y: 13,
    on: true,
    state: 'on',
    brightness: 45,
    color: '#ffe6c2',
    temperature: 21.5,
    targetTemperature: null,
    locked: null,
    position: null,
    volume: null,
    requiresConfirmation: false,
    security: false,
  }),
  Object.freeze({
    entityId: 'climate.nest_thermostat',
    name: 'Nest Thermostat',
    room: 'Living Room',
    kind: 'climate',
    integration: 'Matter · Nest',
    protocol: 'Matter',
    x: 76,
    y: 34,
    on: true,
    state: 'heat',
    mode: 'heat',
    brightness: 0,
    color: '#6fe3ff',
    temperature: 21.5,
    targetTemperature: 22.0,
    locked: null,
    position: null,
    volume: null,
    requiresConfirmation: false,
    security: false,
  }),
  Object.freeze({
    entityId: 'cover.motorized_blinds',
    name: 'Motorized Blinds',
    room: 'Living Room',
    kind: 'cover',
    integration: 'Matter · Zigbee',
    protocol: 'Matter',
    x: 87,
    y: 60,
    on: true,
    state: 'open',
    brightness: 0,
    color: '#a78bfa',
    temperature: 22.0,
    targetTemperature: null,
    locked: null,
    position: 100,
    volume: null,
    requiresConfirmation: false,
    security: false,
  }),
  Object.freeze({
    entityId: 'lock.front_door_smart_lock',
    name: 'Front Door Smart Lock',
    room: 'Entryway',
    kind: 'lock',
    integration: 'Matter · Thread',
    protocol: 'Matter',
    x: 8,
    y: 42,
    on: true,
    state: 'locked',
    brightness: 0,
    color: '#ff2e58',
    temperature: 20.5,
    targetTemperature: null,
    locked: true,
    position: null,
    volume: null,
    requiresConfirmation: true,
    security: true,
  }),
  Object.freeze({
    entityId: 'media_player.sonos_bose_arc',
    name: 'Sonos/Bose Arc',
    room: 'Living Room',
    kind: 'media',
    integration: 'Home Assistant · AirPlay 2',
    protocol: 'Home Assistant',
    x: 50,
    y: 86,
    on: false,
    state: 'standby',
    brightness: 0,
    color: '#7df5c4',
    temperature: 21.5,
    targetTemperature: null,
    locked: null,
    position: null,
    volume: 30,
    requiresConfirmation: false,
    security: false,
  }),
]);

const SMART_DEVICE_KINDS = Object.freeze(['light', 'climate', 'cover', 'lock', 'media']);

/* ── 2. Lighting scenes ────────────────────────────────────────────────────── */

/**
 * Four one-tap home scenes. `dimming` is Aura's 5-level electrochromic lens
 * tint (0 = clear passthrough, 5 = cinema blackout). Scenes never touch locks.
 */
export const SMART_SCENES = Object.freeze({
  CINEMA_NIGHT: Object.freeze({
    id: 'CINEMA_NIGHT',
    label: 'Cinema Night',
    blurb: 'Lights 5% · blinds closed · lens dimming 5',
    lightBrightness: 5,
    lightColor: '#ff8a5c',
    blindsPosition: 0,
    dimming: 5,
    targetTemperature: 21.0,
    climateMode: 'auto',
    mediaOn: true,
    mediaVolume: 42,
    accent: '#ff2e58',
  }),
  MORNING_FOCUS: Object.freeze({
    id: 'MORNING_FOCUS',
    label: 'Morning Focus',
    blurb: 'Lights 85% · blinds open · lens dimming 1',
    lightBrightness: 85,
    lightColor: '#ffe6c2',
    blindsPosition: 100,
    dimming: 1,
    targetTemperature: 22.0,
    climateMode: 'heat',
    mediaOn: false,
    mediaVolume: 25,
    accent: '#f5c451',
  }),
  HYPER_GAMING: Object.freeze({
    id: 'HYPER_GAMING',
    label: 'Hyper Gaming',
    blurb: 'Crimson Hue 70% · blinds closed · lens dimming 4',
    lightBrightness: 70,
    lightColor: '#ff2e58',
    blindsPosition: 0,
    dimming: 4,
    targetTemperature: 20.0,
    climateMode: 'cool',
    mediaOn: true,
    mediaVolume: 58,
    accent: '#ff2e58',
  }),
  ALL_OFF: Object.freeze({
    id: 'ALL_OFF',
    label: 'All Off',
    blurb: 'Lights off · blinds closed · dimming 0',
    lightBrightness: 0,
    lightColor: '#ff2e58',
    blindsPosition: 0,
    dimming: 0,
    targetTemperature: 18.0,
    climateMode: 'eco',
    mediaOn: false,
    mediaVolume: 0,
    accent: '#9b95a8',
  }),
});

export const SMART_SCENE_ORDER = Object.freeze(Object.keys(SMART_SCENES));

const SCENE_ALIASES = Object.freeze({
  cinema: 'CINEMA_NIGHT',
  cinema_night: 'CINEMA_NIGHT',
  movie: 'CINEMA_NIGHT',
  movie_night: 'CINEMA_NIGHT',
  morning: 'MORNING_FOCUS',
  morning_focus: 'MORNING_FOCUS',
  focus: 'MORNING_FOCUS',
  work: 'MORNING_FOCUS',
  gaming: 'HYPER_GAMING',
  hyper_gaming: 'HYPER_GAMING',
  game: 'HYPER_GAMING',
  all_off: 'ALL_OFF',
  off: 'ALL_OFF',
  blackout: 'ALL_OFF',
});

/** Resolve a scene id / alias to a frozen SMART_SCENES record, or null. */
export function resolveSmartScene(sceneId) {
  if (typeof sceneId !== 'string') return null;
  const trimmed = sceneId.trim();
  if (!trimmed) return null;
  if (Object.hasOwn(SMART_SCENES, trimmed)) return SMART_SCENES[trimmed];
  const upper = trimmed.toUpperCase().replace(/[\s-]+/g, '_');
  if (Object.hasOwn(SMART_SCENES, upper)) return SMART_SCENES[upper];
  const key = trimmed.toLowerCase().replace(/[\s-]+/g, '_');
  const canonical = Object.hasOwn(SCENE_ALIASES, key) ? SCENE_ALIASES[key] : null;
  return canonical ? SMART_SCENES[canonical] : null;
}

/* ── 3. Pure device state transitions ──────────────────────────────────────── */

function cloneDevice(device) {
  return device && typeof device === 'object' ? { ...device } : device;
}

function cloneDevices(devices) {
  return Array.isArray(devices) ? devices.map(cloneDevice) : [];
}

/** True when toggling this device must be gated on explicit confirmation. */
export function requiresLockConfirmation(device) {
  if (!device || typeof device !== 'object') return false;
  return device.requiresConfirmation === true || device.kind === 'lock';
}

/** Derive the canonical state label from a device's flags. */
export function deriveDeviceState(device) {
  if (!device || typeof device !== 'object') return 'unknown';
  switch (device.kind) {
    case 'light':
      return device.on ? 'on' : 'off';
    case 'climate':
      return device.on ? (device.mode || 'heat') : 'off';
    case 'cover':
      return (finiteNumber(device.position, 0) > 0) ? 'open' : 'closed';
    case 'lock':
      return device.locked !== false ? 'locked' : 'unlocked';
    case 'media':
      return device.on ? 'playing' : 'standby';
    default:
      return device.on ? 'on' : 'off';
  }
}

function toggleDeviceRecord(device) {
  const next = { ...device };
  switch (next.kind) {
    case 'lock': {
      const wasLocked = next.locked !== false;
      next.locked = !wasLocked;
      next.on = next.locked;
      break;
    }
    case 'light': {
      next.on = !next.on;
      if (next.on && finiteNumber(next.brightness, 0) <= 0) next.brightness = 50;
      break;
    }
    case 'cover': {
      const isOpen = next.on === true || finiteNumber(next.position, 0) > 0;
      next.on = !isOpen;
      next.position = next.on ? 100 : 0;
      break;
    }
    case 'climate': {
      next.on = !next.on;
      break;
    }
    case 'media': {
      next.on = !next.on;
      break;
    }
    default: {
      next.on = !next.on;
      break;
    }
  }
  next.state = deriveDeviceState(next);
  return next;
}

/**
 * Pure toggle of one device. Returns a new array of new device objects; the
 * input array and its devices are never mutated. Locks (and any device with
 * `requiresConfirmation: true`) are left unchanged unless `{ confirmed: true }`
 * is passed. Unknown entity ids return a cloned, unchanged list.
 */
export function toggleSmartDevice(devices, entityId, options = {}) {
  const confirmed = Boolean(options && typeof options === 'object' && options.confirmed);
  const list = Array.isArray(devices) ? devices : [];
  return list.map((device) => {
    if (!device || typeof device !== 'object') return device;
    if (device.entityId !== entityId) return { ...device };
    if (requiresLockConfirmation(device) && !confirmed) return { ...device };
    return toggleDeviceRecord(device);
  });
}

/** Find a device by entity id (returns the live record or null). */
export function findSmartDevice(devices, entityId) {
  if (!Array.isArray(devices)) return null;
  return devices.find((device) => device && device.entityId === entityId) || null;
}

/**
 * Pure scalar adjustment for a device: brightness / targetTemperature /
 * temperature / position / volume / color / on. Values are clamped. A lock's
 * `locked` or `on` field still requires `patch.confirmed === true`.
 */
export function setSmartDeviceValue(devices, entityId, patch = {}) {
  const list = Array.isArray(devices) ? devices : [];
  const changes = patch && typeof patch === 'object' ? patch : {};
  const confirmed = Boolean(changes.confirmed);
  return list.map((device) => {
    if (!device || typeof device !== 'object') return device;
    if (device.entityId !== entityId) return { ...device };
    if (requiresLockConfirmation(device) && (changes.locked !== undefined || changes.on !== undefined) && !confirmed) {
      return { ...device };
    }
    const next = { ...device };

    if (changes.brightness !== undefined) {
      next.brightness = Math.round(clamp(finiteNumber(changes.brightness, finiteNumber(next.brightness, 0)), 0, 100));
      next.on = next.brightness > 0;
    }
    if (changes.position !== undefined) {
      next.position = Math.round(clamp(finiteNumber(changes.position, finiteNumber(next.position, 0)), 0, 100));
      next.on = next.position > 0;
    }
    if (changes.targetTemperature !== undefined) {
      next.targetTemperature = round(clamp(finiteNumber(changes.targetTemperature, finiteNumber(next.targetTemperature, 22)), 16, 28), 1);
    }
    if (changes.temperature !== undefined) {
      next.temperature = round(clamp(finiteNumber(changes.temperature, finiteNumber(next.temperature, 21.5)), 5, 40), 1);
    }
    if (changes.volume !== undefined) {
      next.volume = Math.round(clamp(finiteNumber(changes.volume, finiteNumber(next.volume, 0)), 0, 100));
    }
    if (typeof changes.color === 'string' && changes.color.trim()) {
      next.color = changes.color.trim();
    }
    if (changes.mode !== undefined && next.kind === 'climate') {
      next.mode = String(changes.mode);
    }
    if (changes.on !== undefined && !requiresLockConfirmation(next)) {
      const wantOn = Boolean(changes.on);
      if (next.kind === 'cover') {
        next.position = wantOn ? 100 : 0;
        next.on = wantOn;
      } else {
        next.on = wantOn;
        if (next.kind === 'light' && wantOn && finiteNumber(next.brightness, 0) <= 0) next.brightness = 50;
      }
    }
    if (confirmed && changes.locked !== undefined) {
      next.locked = Boolean(changes.locked);
      next.on = next.locked;
    }
    next.state = deriveDeviceState(next);
    return next;
  });
}

/**
 * Pure scene transition. Returns a new device array; the input is untouched.
 * Lights take the scene brightness/colour, blinds take the scene position,
 * media takes the scene playback state and climate takes the scene setpoint.
 * Locks are intentionally never modified by a scene. An unknown scene id
 * returns an unchanged clone.
 */
export function applySmartScene(devices, sceneId) {
  const list = Array.isArray(devices) ? devices : [];
  const scene = resolveSmartScene(sceneId);
  if (!scene) return cloneDevices(list);
  return list.map((device) => {
    if (!device || typeof device !== 'object') return device;
    const next = { ...device };
    switch (next.kind) {
      case 'light':
        next.brightness = scene.lightBrightness;
        next.on = scene.lightBrightness > 0;
        next.color = scene.lightColor;
        break;
      case 'cover':
        next.position = scene.blindsPosition;
        next.on = scene.blindsPosition > 0;
        break;
      case 'media':
        next.on = scene.mediaOn;
        next.volume = scene.mediaVolume;
        break;
      case 'climate':
        next.targetTemperature = scene.targetTemperature;
        next.on = true;
        next.mode = scene.climateMode;
        break;
      case 'lock':
      default:
        break;
    }
    if (next.kind === 'light' || next.kind === 'cover' || next.kind === 'media' || next.kind === 'climate') {
      next.state = deriveDeviceState(next);
    }
    return next;
  });
}

/* ── 4. Optical IPD & prescription calibration math ────────────────────────── */

const COMFORT_BANDS = Object.freeze([
  Object.freeze({ min: 90, rating: 'Optimal' }),
  Object.freeze({ min: 75, rating: 'Comfortable' }),
  Object.freeze({ min: 55, rating: 'Adjusted' }),
  Object.freeze({ min: 35, rating: 'Strained' }),
  Object.freeze({ min: -Infinity, rating: 'Fatiguing' }),
]);

/** Map a 0–100 comfort score to its human rating label. */
export function comfortRatingForScore(score) {
  const numeric = finiteNumber(score, 0);
  const band = COMFORT_BANDS.find((entry) => numeric >= entry.min);
  return band ? band.rating : 'Fatiguing';
}

/**
 * Compute the stereo calibration for a 1920×1200 · 70° FOV · 32 PPD display.
 *
 *  - IPD delta moves each lens half the inter-pupillary error; the angular
 *    shift at the current eye relief converts to display pixels at 32 PPD.
 *  - Eye relief scales apparent FOV (2·atan(tan(FOV/2)·18/ER)) and shrinks the
 *    exit-pupil margin as the eye moves away from the 18 mm nominal.
 *  - Prescription inserts add a lens stack: they shrink the usable eye box and
 *    force a larger HUD safe-area inset so corner chips stay legible.
 *  - `safeViewport` / `safeWidthPct` / `safeHeightPct` describe the inner HUD
 *    rectangle (percent and pixels) that remains safe on every corner.
 */
export function computeOpticalCalibration(input = {}) {
  const source = input && typeof input === 'object' ? input : {};
  const ipdMm = round(clamp(finiteNumber(source.ipdMm, DEFAULT_CALIBRATION.ipdMm), 52, 78), 2);
  const eyeReliefMm = round(clamp(finiteNumber(source.eyeReliefMm, DEFAULT_CALIBRATION.eyeReliefMm), 12, 24), 2);
  const prescriptionEnabled = Boolean(source.prescriptionEnabled);
  const leftDiopter = round(clamp(finiteNumber(source.leftDiopter, 0), -8, 8), 2);
  const rightDiopter = round(clamp(finiteNumber(source.rightDiopter, 0), -8, 8), 2);

  const { widthPx, heightPx, fovDeg, ppd, nominalIpdMm, nominalEyeReliefMm } = OPTICAL_SPEC;

  // Stereo eye-box shift.
  const ipdDeltaMm = round(ipdMm - nominalIpdMm, 2);
  const perEyeShiftMm = round(ipdDeltaMm / 2, 3);
  const perEyeAngleDeg = Math.atan2(perEyeShiftMm, eyeReliefMm) * (180 / Math.PI);
  const eyeBoxShiftPx = round(perEyeAngleDeg * ppd, 1);
  const stereoConvergenceDeg = round(perEyeAngleDeg * 2, 2);

  // Eye relief → apparent FOV.
  const eyeReliefDeltaMm = round(eyeReliefMm - nominalEyeReliefMm, 2);
  const halfFovRad = (fovDeg * Math.PI / 180) / 2;
  const effectiveFovDeg = round(
    clamp(
      2 * Math.atan(Math.tan(halfFovRad) * (nominalEyeReliefMm / eyeReliefMm)) * (180 / Math.PI),
      40,
      88,
    ),
    1,
  );

  // Prescription inserts.
  const diopterMagnitude = Math.max(Math.abs(leftDiopter), Math.abs(rightDiopter));
  const anisometropia = round(Math.abs(leftDiopter - rightDiopter), 2);
  const insertShrinkPct = prescriptionEnabled
    ? round(clamp(4 + diopterMagnitude * 2.2 + anisometropia * 1.5, 4, 30), 1)
    : 0;

  // Remaining exit-pupil / eye-box margin in millimetres (6 mm nominal).
  const eyeBoxMarginMm = round(
    clamp(
      6
        - Math.abs(eyeReliefDeltaMm) * 0.35
        - Math.abs(perEyeShiftMm) * 0.25
        - (prescriptionEnabled ? 0.8 + diopterMagnitude * 0.3 + anisometropia * 0.15 : 0),
      0,
      6,
    ),
    2,
  );

  // Corner-safe HUD viewport (percent inset per side of the 1920×1200 frame).
  const insetXPct = round(
    clamp(
      3
        + Math.abs(ipdDeltaMm) * 0.9
        + Math.abs(eyeReliefDeltaMm) * 0.6
        + (prescriptionEnabled ? 1.5 + diopterMagnitude * 0.5 + anisometropia * 0.35 : 0),
      3,
      26,
    ),
    1,
  );
  const insetYPct = round(
    clamp(
      4
        + Math.abs(eyeReliefDeltaMm) * 0.9
        + (prescriptionEnabled ? 1.0 + diopterMagnitude * 0.35 + anisometropia * 0.25 : 0),
      4,
      24,
    ),
    1,
  );
  const safeWidthPct = round(100 - 2 * insetXPct, 1);
  const safeHeightPct = round(100 - 2 * insetYPct, 1);
  const safeInsetXPx = Math.round(widthPx * insetXPct / 100);
  const safeInsetYPx = Math.round(heightPx * insetYPct / 100);
  const safeWidthPx = Math.round(widthPx * safeWidthPct / 100);
  const safeHeightPx = Math.round(heightPx * safeHeightPct / 100);

  const safeViewport = {
    insetXPct,
    insetYPct,
    widthPct: safeWidthPct,
    heightPct: safeHeightPct,
    xPct: insetXPct,
    yPct: insetYPct,
    xPx: safeInsetXPx,
    yPx: safeInsetYPx,
    insetXPx: safeInsetXPx,
    insetYPx: safeInsetYPx,
    widthPx: safeWidthPx,
    heightPx: safeHeightPx,
  };

  // Comfort budget.
  let score = 100;
  score -= Math.min(30, Math.abs(ipdDeltaMm) * 2.2);
  score -= Math.min(20, Math.abs(eyeReliefDeltaMm) * 2.4);
  if (prescriptionEnabled) {
    score -= Math.min(26, 6 + diopterMagnitude * 2.2 + anisometropia * 1.8);
  }
  score -= Math.max(0, 6 - eyeBoxMarginMm) * 1.5;
  const comfortScore = Math.round(clamp(score, 0, 100));
  const comfortRating = comfortRatingForScore(comfortScore);

  const warnings = [];
  const warningCodes = [];
  const warn = (code, text) => {
    warningCodes.push(code);
    warnings.push(text);
  };

  if (Math.abs(ipdDeltaMm) > 4) {
    warn(
      'ipd-offset',
      `IPD ${ipdMm.toFixed(1)} mm is ${Math.abs(ipdDeltaMm).toFixed(1)} mm ${ipdDeltaMm > 0 ? 'wider' : 'narrower'} than the 64 mm optical nominal — binocular lock drifts ${Math.abs(eyeBoxShiftPx).toFixed(0)} px.`,
    );
  }
  if (eyeReliefMm < 15) {
    warn('eye-relief-close', `Eye relief ${eyeReliefMm.toFixed(1)} mm is inside the 15 mm comfort floor — lashes may graze the insert and corner HUD clips.`);
  } else if (eyeReliefMm > 21) {
    warn('eye-relief-far', `Eye relief ${eyeReliefMm.toFixed(1)} mm drops apparent FOV to ${effectiveFovDeg.toFixed(1)}° and narrows the eye box.`);
  }
  if (prescriptionEnabled) {
    warn(
      'prescription-inserts',
      `Prescription inserts active (${signed(leftDiopter)} D / ${signed(rightDiopter)} D): lens-stack thickness shrinks the eye box by ${insertShrinkPct.toFixed(1)}% — HUD corners inset to ${safeWidthPct.toFixed(1)}% × ${safeHeightPct.toFixed(1)}%.`,
    );
    if (anisometropia > 2) {
      warn(
        'anisometropia',
        `Anisometropia ${anisometropia.toFixed(2)} D between eyes — stereo Vernier alignment needs per-eye compensation.`,
      );
    }
  }
  if (comfortScore < 55) {
    warn('comfort-low', `Comfort score ${comfortScore}/100 (${comfortRating}) — recentre the eye box or reduce prescription power for long sessions.`);
  }

  return {
    ipdMm,
    eyeReliefMm,
    prescriptionEnabled,
    leftDiopter,
    rightDiopter,
    ipdDeltaMm,
    perEyeShiftMm,
    eyeBoxShiftMm: perEyeShiftMm,
    eyeBoxShiftPx,
    stereoConvergenceDeg,
    eyeReliefDeltaMm,
    effectiveFovDeg,
    diopterMagnitude,
    anisometropia,
    insertShrinkPct,
    eyeBoxMarginMm,
    safeWidthPct,
    safeHeightPct,
    safeInsetXPct: insetXPct,
    safeInsetYPct: insetYPct,
    safeHudPct: { widthPct: safeWidthPct, heightPct: safeHeightPct },
    safeViewport,
    comfortScore,
    comfortRating,
    warnings,
    warningCodes,
    spec: OPTICAL_SPEC,
  };
}

function isCalibrationResult(value) {
  return Boolean(value && typeof value === 'object' && value.safeViewport && typeof value.comfortScore === 'number');
}

/**
 * Pure geometry for the binocular Vernier preview canvas. Given a calibration
 * result (or raw inputs) and canvas size, returns lens centres, the per-eye
 * Vernier bar offset in pixels and the corner-safe HUD frame in canvas space.
 */
export function computeOpticalPreviewModel(calibration, size = {}) {
  const cal = isCalibrationResult(calibration) ? calibration : computeOpticalCalibration(calibration);
  const source = size && typeof size === 'object' ? size : {};
  const width = clamp(Math.round(finiteNumber(source.width, 640)), 240, 1920);
  const height = clamp(Math.round(finiteNumber(source.height, 300)), 140, 1080);

  const lensRadius = round(Math.min(height * 0.34, width * 0.19), 1);
  const centerY = round(height * 0.5, 1);
  const separation = round(lensRadius * 2.25 + Math.abs(cal.ipdDeltaMm) * 0.6, 1);
  const left = { side: 'left', x: round(width / 2 - separation / 2, 1), y: centerY };
  const right = { side: 'right', x: round(width / 2 + separation / 2, 1), y: centerY };

  const diopterDifference = cal.prescriptionEnabled ? (cal.rightDiopter - cal.leftDiopter) : 0;
  const barOffsetPx = round(cal.ipdDeltaMm * 2.4 + diopterDifference * 2.5, 1);

  const frameX = round(width * cal.safeViewport.insetXPct / 100, 1);
  const frameY = round(height * cal.safeViewport.insetYPct / 100, 1);
  const frameWidth = round(width * cal.safeViewport.widthPct / 100, 1);
  const frameHeight = round(height * cal.safeViewport.heightPct / 100, 1);

  return {
    width,
    height,
    lensRadius,
    lensCenters: { left, right },
    separation,
    barOffsetPx,
    safeFrame: { x: frameX, y: frameY, width: frameWidth, height: frameHeight },
    insertScale: cal.prescriptionEnabled ? round(1 - cal.insertShrinkPct / 100, 3) : 1,
  };
}

/* ── 5. Markup builders ────────────────────────────────────────────────────── */

const DEVICE_GLYPHS = Object.freeze({
  light: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M9 18h6M10 21h4M12 3a6 6 0 0 0-3.6 10.8c.5.4.8 1 .9 1.6h5.4c.1-.6.4-1.2.9-1.6A6 6 0 0 0 12 3Z"/></svg>',
  climate: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M14 14.8V5a2 2 0 0 0-4 0v9.8a4 4 0 1 0 4 0ZM12 9v8"/></svg>',
  cover: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 4h16v5H4zM4 12h16M7 15v5M12 15v5M17 15v5"/></svg>',
  lock: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M7 11V8a5 5 0 0 1 10 0v3M6 11h12v9H6zM12 15v2"/></svg>',
  media: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 10v4h3l4 4V6L8 10H5zM16 9a4 4 0 0 1 0 6M18.5 6.5a8 8 0 0 1 0 11"/></svg>',
});

function deviceGlyph(kind) {
  return DEVICE_GLYPHS[kind] || DEVICE_GLYPHS.light;
}

function deviceStateText(device) {
  if (!device) return '';
  switch (device.kind) {
    case 'light':
      return device.on ? `${Math.round(finiteNumber(device.brightness, 0))}% · on` : 'Off';
    case 'climate': {
      const temp = finiteNumber(device.temperature, 21.5).toFixed(1);
      const target = finiteNumber(device.targetTemperature, 22).toFixed(1);
      return device.on ? `${temp}°C → ${target}°C` : `Off · ${temp}°C`;
    }
    case 'cover': {
      const pos = Math.round(finiteNumber(device.position, 0));
      return pos >= 95 ? 'Open' : pos <= 5 ? 'Closed' : `${pos}% open`;
    }
    case 'lock':
      return device.locked !== false ? 'Locked' : 'Unlocked';
    case 'media':
      return device.on ? `Playing · ${Math.round(finiteNumber(device.volume, 0))}%` : `Standby · ${Math.round(finiteNumber(device.volume, 0))}%`;
    default:
      return device.on ? 'On' : 'Off';
  }
}

function powerLabel(device) {
  if (!device) return '';
  if (device.kind === 'lock') return device.locked !== false ? 'Unlock…' : 'Lock…';
  if (device.kind === 'cover') return finiteNumber(device.position, 0) > 0 ? 'Close' : 'Open';
  if (device.kind === 'media') return device.on ? 'Pause' : 'Play';
  return device.on ? 'Turn off' : 'Turn on';
}

function isDeviceActive(device) {
  if (!device) return false;
  if (device.kind === 'lock') return device.locked !== false;
  return Boolean(device.on);
}

function readoutText(kind, device) {
  if (!device) return '';
  switch (kind) {
    case 'brightness':
      return `${Math.round(finiteNumber(device.brightness, 0))}%`;
    case 'temperature':
      return `${finiteNumber(device.targetTemperature, 22).toFixed(1)}°C`;
    case 'position':
      return deviceStateText(device);
    case 'volume':
      return `${Math.round(finiteNumber(device.volume, 0))}%`;
    default:
      return deviceStateText(device);
  }
}

const CAL_TEXT = Object.freeze({
  ipdMm: (c) => `${c.ipdMm.toFixed(1)} mm`,
  eyeReliefMm: (c) => `${c.eyeReliefMm.toFixed(1)} mm`,
  leftDiopter: (c) => `${signed(c.leftDiopter)} D`,
  rightDiopter: (c) => `${signed(c.rightDiopter)} D`,
  eyeBoxShiftMm: (c) => `${signed(c.eyeBoxShiftMm)} mm`,
  eyeBoxShiftPx: (c) => `${Math.abs(c.eyeBoxShiftPx).toFixed(1)} px`,
  stereoConvergenceDeg: (c) => `${c.stereoConvergenceDeg.toFixed(2)}°`,
  effectiveFovDeg: (c) => `${c.effectiveFovDeg.toFixed(1)}°`,
  eyeBoxMarginMm: (c) => `${c.eyeBoxMarginMm.toFixed(2)} mm`,
  insertShrinkPct: (c) => `${c.insertShrinkPct.toFixed(1)}%`,
  safeWidthPct: (c) => `${c.safeWidthPct.toFixed(1)}%`,
  safeHeightPct: (c) => `${c.safeHeightPct.toFixed(1)}%`,
  safeInsetXPct: (c) => `${c.safeViewport.insetXPct.toFixed(1)}%`,
  safeInsetYPct: (c) => `${c.safeViewport.insetYPct.toFixed(1)}%`,
  safeWidthPx: (c) => `${c.safeViewport.widthPx} px`,
  safeHeightPx: (c) => `${c.safeViewport.heightPx} px`,
  comfortScore: (c) => `${c.comfortScore}/100`,
  comfortRating: (c) => c.comfortRating,
});

const TAB_LABELS = Object.freeze({
  smarthome: '1 · 6DoF Wall-Pinned Smart Home',
  optics: '2 · Optical IPD & Prescription',
});

function sceneButtonHtml(scene, active) {
  const dots = Array.from({ length: 6 }, (_, index) => `<i class="${index < scene.dimming && index > 0 ? 'is-lit' : ''}"></i>`).join('');
  return (
    `<button type="button" class="shc-scene-btn${active ? ' is-active' : ''}" data-shc-action="apply-scene" data-shc-scene="${escapeHtml(scene.id)}" aria-pressed="${active ? 'true' : 'false'}">` +
      `<span class="shc-scene-name">${escapeHtml(scene.label)}</span>` +
      `<span class="shc-scene-meta">${escapeHtml(scene.blurb)}</span>` +
      `<span class="shc-scene-dots" aria-hidden="true">${dots}</span>` +
    `</button>`
  );
}

function orbHtml(device) {
  const active = isDeviceActive(device);
  const slug = escapeHtml(device.entityId);
  return (
    `<button type="button" class="shc-orb shc-kind-${escapeHtml(device.kind)} ${active ? 'is-on' : 'is-off'}" ` +
      `style="left:${clamp(finiteNumber(device.x, 50), 0, 100)}%;top:${clamp(finiteNumber(device.y, 50), 0, 100)}%" ` +
      `data-shc-action="toggle-device" data-shc-entity="${slug}" data-shc-orb="${slug}" aria-pressed="${active ? 'true' : 'false'}" ` +
      `aria-label="Toggle ${escapeHtml(device.name)}">` +
      `<span class="shc-orb-halo" aria-hidden="true"></span>` +
      `<span class="shc-orb-core" aria-hidden="true">${deviceGlyph(device.kind)}</span>` +
      `<span class="shc-orb-card">` +
        `<span class="shc-orb-name">${escapeHtml(device.name)}</span>` +
        `<span class="shc-orb-state" data-shc-orb-state>${escapeHtml(deviceStateText(device))}</span>` +
      `</span>` +
    `</button>`
  );
}

function deviceControlHtml(device) {
  const id = escapeHtml(device.entityId);
  switch (device.kind) {
    case 'light':
      return (
        `<label class="shc-slider-label" for="shc-b-${id}"><span>Brightness</span><output data-shc-readout="brightness:${id}">${readoutText('brightness', device)}</output></label>` +
        `<input class="shc-range" id="shc-b-${id}" type="range" min="0" max="100" step="1" value="${Math.round(finiteNumber(device.brightness, 0))}" ` +
          `data-shc-action="set-brightness" data-shc-input="brightness:${id}" data-shc-entity="${id}" aria-label="${escapeHtml(device.name)} brightness">`
      );
    case 'climate':
      return (
        `<label class="shc-slider-label" for="shc-t-${id}"><span>Target temperature</span><output data-shc-readout="temperature:${id}">${readoutText('temperature', device)}</output></label>` +
        `<input class="shc-range" id="shc-t-${id}" type="range" min="16" max="28" step="0.5" value="${finiteNumber(device.targetTemperature, 22).toFixed(1)}" ` +
          `data-shc-action="set-temp" data-shc-input="temperature:${id}" data-shc-entity="${id}" aria-label="${escapeHtml(device.name)} target temperature">` +
        `<p class="shc-card-note">Room sensor ${finiteNumber(device.temperature, 21.5).toFixed(1)}°C · Matter thermostat</p>`
      );
    case 'cover':
      return (
        `<label class="shc-slider-label" for="shc-p-${id}"><span>Blind position</span><output data-shc-readout="position:${id}">${readoutText('position', device)}</output></label>` +
        `<input class="shc-range" id="shc-p-${id}" type="range" min="0" max="100" step="1" value="${Math.round(finiteNumber(device.position, 0))}" ` +
          `data-shc-action="set-blind" data-shc-input="position:${id}" data-shc-entity="${id}" aria-label="${escapeHtml(device.name)} position">`
      );
    case 'media':
      return (
        `<label class="shc-slider-label" for="shc-v-${id}"><span>Volume</span><output data-shc-readout="volume:${id}">${readoutText('volume', device)}</output></label>` +
        `<input class="shc-range" id="shc-v-${id}" type="range" min="0" max="100" step="1" value="${Math.round(finiteNumber(device.volume, 0))}" ` +
          `data-shc-action="set-volume" data-shc-input="volume:${id}" data-shc-entity="${id}" aria-label="${escapeHtml(device.name)} volume">`
      );
    case 'lock':
      return (
        `<div class="shc-lock-row">` +
          `<span class="shc-lock-badge ${device.locked !== false ? 'is-locked' : 'is-unlocked'}">${device.locked !== false ? 'Locked' : 'Unlocked'}</span>` +
          `<button type="button" class="shc-small-btn" data-shc-action="toggle-device" data-shc-entity="${id}" data-shc-power="${id}">${escapeHtml(powerLabel(device))}</button>` +
        `</div>` +
        `<p class="shc-card-note">Matter security · confirmation required before every lock change</p>`
      );
    default:
      return '';
  }
}

function deviceCardHtml(device) {
  const active = isDeviceActive(device);
  const id = escapeHtml(device.entityId);
  const powerAction = device.kind === 'lock'
    ? ''
    : `<button type="button" class="shc-power-btn" data-shc-action="toggle-device" data-shc-entity="${id}" data-shc-power="${id}" aria-label="${escapeHtml(powerLabel(device))} ${escapeHtml(device.name)}">${escapeHtml(powerLabel(device))}</button>`;
  return (
    `<article class="shc-card shc-kind-${escapeHtml(device.kind)}${active ? ' is-on' : ''}" data-shc-card="${id}">` +
      `<header class="shc-card-head">` +
        `<span class="shc-card-glyph" aria-hidden="true">${deviceGlyph(device.kind)}</span>` +
        `<div class="shc-card-title"><h4>${escapeHtml(device.name)}</h4><p>${escapeHtml(device.room)} · ${escapeHtml(device.integration)}</p></div>` +
        `<span class="shc-card-state" data-shc-card-state>${escapeHtml(deviceStateText(device))}</span>` +
      `</header>` +
      `<div class="shc-card-controls">` +
        `<div class="shc-card-toggles">${powerAction}<span class="shc-entity-id">${id}</span></div>` +
        deviceControlHtml(device) +
      `</div>` +
    `</article>`
  );
}

function pendingLockHtml(devices, pendingLock) {
  if (!pendingLock) return '';
  const device = findSmartDevice(devices, pendingLock);
  if (!device) return '';
  const unlocking = device.locked !== false;
  const verb = unlocking ? 'Unlock' : 'Lock';
  const detail = unlocking
    ? 'Unlocking opens the front door. Matter security requires an explicit physical-presence confirmation.'
    : 'Locking secures the front door and arms the entryway contact sensor.';
  return (
    `<div class="shc-confirm-backdrop" data-shc-pending-lock="${escapeHtml(device.entityId)}">` +
      `<div class="shc-confirm" role="alertdialog" aria-modal="true" aria-label="Confirm smart lock action">` +
        `<p class="shc-confirm-eyebrow">Matter security gate</p>` +
        `<p class="shc-confirm-title">${verb} ${escapeHtml(device.name)}?</p>` +
        `<p class="shc-confirm-copy">${escapeHtml(detail)}</p>` +
        `<div class="shc-confirm-actions">` +
          `<button type="button" class="shc-btn shc-btn-danger" data-shc-action="confirm-lock">Confirm ${verb}</button>` +
          `<button type="button" class="shc-btn" data-shc-action="cancel-lock">Cancel</button>` +
        `</div>` +
      `</div>` +
    `</div>`
  );
}

function smartHomePanelHtml(state) {
  const devices = Array.isArray(state.devices) ? state.devices : [];
  const scene = state.sceneId ? SMART_SCENES[state.sceneId] : null;
  const scenes = SMART_SCENE_ORDER.map((id) => sceneButtonHtml(SMART_SCENES[id], state.sceneId === id)).join('');
  const orbs = devices.map(orbHtml).join('');
  const cards = devices.map(deviceCardHtml).join('');
  const activeLabel = scene
    ? `Scene: ${scene.label} · lens dimming ${scene.dimming}/5`
    : 'Manual override · 6 devices pinned to the wall plane';
  return (
    `<section class="shc-panel" id="shc-panel-smarthome" role="tabpanel" aria-labelledby="shc-tab-smarthome" data-shc-panel="smarthome"${state.tab === 'smarthome' ? '' : ' hidden'}>` +
      `<div class="shc-scenes" role="group" aria-label="Smart home scenes">${scenes}</div>` +
      `<div class="shc-room-wrap">` +
        `<div class="shc-room" data-shc-room>` +
          `<div class="shc-room-grid" aria-hidden="true"></div>` +
          `<div class="shc-room-wall-label">WALL PLANE · 6DoF PINNED · MATTER / HOME ASSISTANT</div>` +
          `<div class="shc-room-scan" aria-hidden="true"></div>` +
          orbs +
          pendingLockHtml(devices, state.pendingLock) +
        `</div>` +
        `<div class="shc-room-caption">` +
          `<span>Tap an orb to toggle. Matter locks always stop at a confirmation gate.</span>` +
          `<span class="shc-room-active" data-shc-scene-label>${escapeHtml(activeLabel)}</span>` +
        `</div>` +
      `</div>` +
      `<div class="shc-device-grid">${cards}</div>` +
    `</section>`
  );
}

function opticsPanelHtml(state) {
  const cal = state.calibration || computeOpticalCalibration(DEFAULT_CALIBRATION);
  const hidden = state.tab === 'optics' ? '' : ' hidden';
  const rxOff = cal.prescriptionEnabled ? '' : ' disabled';
  return (
    `<section class="shc-panel" id="shc-panel-optics" role="tabpanel" aria-labelledby="shc-tab-optics" data-shc-panel="optics"${hidden}>` +
      `<div class="shc-optics-grid">` +
        `<div class="shc-optics-canvas-col">` +
          `<div class="shc-canvas-frame">` +
            `<span class="shc-canvas-tag">BINOCULAR VERNIER ALIGNMENT · 1920×1200 · 70° FOV · 32 PPD</span>` +
            `<canvas class="shc-canvas" data-shc-canvas width="640" height="300" role="img" aria-label="Binocular Vernier alignment preview: IPD ${cal.ipdMm.toFixed(1)} millimetres, eye relief ${cal.eyeReliefMm.toFixed(1)} millimetres, safe HUD ${cal.safeWidthPct.toFixed(1)} by ${cal.safeHeightPct.toFixed(1)} percent"></canvas>` +
            `<div class="shc-canvas-legend"><span><i class="shc-dot shc-dot-l"></i>Left eye display</span><span><i class="shc-dot shc-dot-r"></i>Right eye display</span><span><i class="shc-dot shc-dot-safe"></i>Corner-safe HUD</span></div>` +
          `</div>` +
          `<div class="shc-metrics">` +
            `<div class="shc-metric"><span class="shc-metric-label">Eye-box shift</span><strong class="shc-metric-value" data-shc-cal="eyeBoxShiftPx">${CAL_TEXT.eyeBoxShiftPx(cal)}</strong><span class="shc-metric-sub" data-shc-cal="eyeBoxShiftMm">${CAL_TEXT.eyeBoxShiftMm(cal)}</span></div>` +
            `<div class="shc-metric"><span class="shc-metric-label">Convergence</span><strong class="shc-metric-value" data-shc-cal="stereoConvergenceDeg">${CAL_TEXT.stereoConvergenceDeg(cal)}</strong><span class="shc-metric-sub">per-eye angular shift</span></div>` +
            `<div class="shc-metric"><span class="shc-metric-label">Effective FOV</span><strong class="shc-metric-value" data-shc-cal="effectiveFovDeg">${CAL_TEXT.effectiveFovDeg(cal)}</strong><span class="shc-metric-sub">from ${cal.eyeReliefMm.toFixed(1)} mm relief</span></div>` +
            `<div class="shc-metric shc-metric-comfort" data-shc-rating-tile="${escapeHtml(cal.comfortRating.toLowerCase())}"><span class="shc-metric-label">Comfort</span><strong class="shc-metric-value" data-shc-cal="comfortRating">${escapeHtml(cal.comfortRating)}</strong><span class="shc-metric-sub" data-shc-cal="comfortScore">${CAL_TEXT.comfortScore(cal)}</span></div>` +
          `</div>` +
          `<p class="shc-cal-live" data-shc-cal-live aria-live="polite">IPD ${cal.ipdMm.toFixed(1)} mm · eye relief ${cal.eyeReliefMm.toFixed(1)} mm · safe HUD ${cal.safeWidthPct.toFixed(1)}% × ${cal.safeHeightPct.toFixed(1)}% · ${cal.comfortRating}</p>` +
        `</div>` +
        `<div class="shc-optics-controls">` +
          `<div class="shc-control">` +
            `<label class="shc-slider-label" for="shc-ipd"><span>Inter-pupillary distance</span><output data-shc-cal="ipdMm">${CAL_TEXT.ipdMm(cal)}</output></label>` +
            `<input class="shc-range" id="shc-ipd" type="range" min="${CALIBRATION_RANGES.ipdMm.min}" max="${CALIBRATION_RANGES.ipdMm.max}" step="${CALIBRATION_RANGES.ipdMm.step}" value="${cal.ipdMm}" data-shc-action="set-ipd" data-shc-input="ipdMm" aria-label="Inter-pupillary distance in millimetres">` +
            `<div class="shc-range-scale"><span>${CALIBRATION_RANGES.ipdMm.min} mm</span><span>64 nominal</span><span>${CALIBRATION_RANGES.ipdMm.max} mm</span></div>` +
          `</div>` +
          `<div class="shc-control">` +
            `<label class="shc-slider-label" for="shc-er"><span>Eye relief</span><output data-shc-cal="eyeReliefMm">${CAL_TEXT.eyeReliefMm(cal)}</output></label>` +
            `<input class="shc-range" id="shc-er" type="range" min="${CALIBRATION_RANGES.eyeReliefMm.min}" max="${CALIBRATION_RANGES.eyeReliefMm.max}" step="${CALIBRATION_RANGES.eyeReliefMm.step}" value="${cal.eyeReliefMm}" data-shc-action="set-eye-relief" data-shc-input="eyeReliefMm" aria-label="Eye relief in millimetres">` +
            `<div class="shc-range-scale"><span>${CALIBRATION_RANGES.eyeReliefMm.min} mm</span><span>18 nominal</span><span>${CALIBRATION_RANGES.eyeReliefMm.max} mm</span></div>` +
          `</div>` +
          `<label class="shc-switch" for="shc-rx">` +
            `<input id="shc-rx" type="checkbox" data-shc-action="set-prescription" data-shc-input="prescriptionEnabled"${cal.prescriptionEnabled ? ' checked' : ''}>` +
            `<span class="shc-switch-track" aria-hidden="true"><i></i></span>` +
            `<span class="shc-switch-copy"><strong>Prescription inserts</strong><small>Lens stack shrinks eye box and insets corner HUD</small></span>` +
          `</label>` +
          `<div class="shc-diopter-grid">` +
            `<div class="shc-control">` +
              `<label class="shc-slider-label" for="shc-left-d"><span>Left diopter</span><output data-shc-cal="leftDiopter">${CAL_TEXT.leftDiopter(cal)}</output></label>` +
              `<input class="shc-range" id="shc-left-d" type="range" min="${CALIBRATION_RANGES.diopter.min}" max="${CALIBRATION_RANGES.diopter.max}" step="${CALIBRATION_RANGES.diopter.step}" value="${cal.leftDiopter}" data-shc-action="set-left-diopter" data-shc-input="leftDiopter" data-shc-diopter aria-label="Left eye prescription diopter"${rxOff}>` +
            `</div>` +
            `<div class="shc-control">` +
              `<label class="shc-slider-label" for="shc-right-d"><span>Right diopter</span><output data-shc-cal="rightDiopter">${CAL_TEXT.rightDiopter(cal)}</output></label>` +
              `<input class="shc-range" id="shc-right-d" type="range" min="${CALIBRATION_RANGES.diopter.min}" max="${CALIBRATION_RANGES.diopter.max}" step="${CALIBRATION_RANGES.diopter.step}" value="${cal.rightDiopter}" data-shc-action="set-right-diopter" data-shc-input="rightDiopter" data-shc-diopter aria-label="Right eye prescription diopter"${rxOff}>` +
            `</div>` +
          `</div>` +
          `<div class="shc-safe-card">` +
            `<div class="shc-safe-head"><span>Safe HUD inner viewport</span><strong><span data-shc-cal="safeWidthPct">${CAL_TEXT.safeWidthPct(cal)}</span> × <span data-shc-cal="safeHeightPct">${CAL_TEXT.safeHeightPct(cal)}</span></strong></div>` +
            `<div class="shc-safe-bars" aria-hidden="true"><span class="shc-safe-bar"><i data-shc-safe-bar="width"></i></span><span class="shc-safe-bar"><i data-shc-safe-bar="height"></i></span></div>` +
            `<div class="shc-safe-meta"><span>Inner corners <strong data-shc-cal="safeWidthPx">${CAL_TEXT.safeWidthPx(cal)}</strong> × <strong data-shc-cal="safeHeightPx">${CAL_TEXT.safeHeightPx(cal)}</strong></span><span>Eye-box margin <strong data-shc-cal="eyeBoxMarginMm">${CAL_TEXT.eyeBoxMarginMm(cal)}</strong></span><span>Insert shrink <strong data-shc-cal="insertShrinkPct">${CAL_TEXT.insertShrinkPct(cal)}</strong></span></div>` +
            `<ul class="shc-warnings" data-shc-warnings aria-live="polite">${warningsHtml(cal)}</ul>` +
          `</div>` +
          `<button type="button" class="shc-btn shc-btn-ghost" data-shc-action="reset-calibration">Reset to 64 mm · 18 mm · no inserts</button>` +
        `</div>` +
      `</div>` +
    `</section>`
  );
}

function warningsHtml(cal) {
  if (!cal.warnings || cal.warnings.length === 0) {
    return '<li class="is-ok">Eye box centred · HUD corners safe · no warnings</li>';
  }
  return cal.warnings.map((warning) => `<li>${escapeHtml(warning)}</li>`).join('');
}

/**
 * Build the full lab markup for a given state snapshot. Pure string builder so
 * tests and SSR can inspect it without a DOM.
 */
export function buildSmartHomeCalibrationMarkup(state = {}) {
  const source = state && typeof state === 'object' ? state : {};
  const tab = CALIBRATION_TABS.includes(source.tab) ? source.tab : DEFAULT_CALIBRATION_TAB;
  const devices = Array.isArray(source.devices) && source.devices.length
    ? source.devices
    : DEFAULT_SMART_DEVICES;
  const sceneId = source.sceneId && SMART_SCENES[source.sceneId] ? source.sceneId : null;
  const calibration = isCalibrationResult(source.calibration)
    ? source.calibration
    : computeOpticalCalibration(source.calibration || DEFAULT_CALIBRATION);
  const normalized = {
    tab,
    devices,
    sceneId,
    pendingLock: source.pendingLock || null,
    calibration,
  };
  const reduced = Boolean(source.reducedMotion);
  const tabs = CALIBRATION_TABS.map((id) => {
    const active = id === tab;
    return (
      `<button type="button" class="shc-tab${active ? ' is-active' : ''}" id="shc-tab-${id}" role="tab" aria-selected="${active ? 'true' : 'false'}" aria-controls="shc-panel-${id}" tabindex="${active ? '0' : '-1'}" data-shc-action="set-tab" data-shc-tab="${id}">${escapeHtml(TAB_LABELS[id])}</button>`
    );
  }).join('');

  return (
    `<div class="shc-lab${reduced ? ' shc-reduced-motion' : ''}" data-shc-root>` +
      `<div class="shc-top">` +
        `<div class="shc-top-copy">` +
          `<p class="shc-eyebrow">XREAL Aura · 6DoF Spatial OS · Lab 19</p>` +
          `<h3 class="shc-title">Wall-Pinned Smart Home &amp; Optical IPD Calibration</h3>` +
          `<p class="shc-subtitle">Matter / Home Assistant devices stay pinned to your living-room wall while Aura checks IPD, eye relief and prescription inserts against a 1920×1200 · 70° FOV · 32 PPD display.</p>` +
        `</div>` +
        `<div class="shc-spec-pill"><span>1920×1200</span><span>70° FOV</span><span>32 PPD</span><span>5-level dimming</span></div>` +
      `</div>` +
      `<div class="shc-tabs" role="tablist" aria-label="Smart home and optical calibration tabs">${tabs}</div>` +
      smartHomePanelHtml(normalized) +
      opticsPanelHtml(normalized) +
    `</div>`
  );
}

/* ── 6. Canvas preview ─────────────────────────────────────────────────────── */

function safeCtxCall(ctx, method, ...args) {
  if (ctx && typeof ctx[method] === 'function') {
    try { return ctx[method](...args); } catch { /* ignore headless stub failures */ }
  }
  return undefined;
}

/**
 * Draw the binocular Vernier alignment preview onto a canvas 2D context.
 * Returns false when no 2D context is available (SSR / headless stubs).
 */
export function drawOpticalPreview(canvas, calibration, options = {}) {
  if (!canvas || typeof canvas.getContext !== 'function') return false;
  let ctx = null;
  try { ctx = canvas.getContext('2d'); } catch { ctx = null; }
  if (!ctx) return false;

  const cal = isCalibrationResult(calibration) ? calibration : computeOpticalCalibration(calibration);
  const width = Math.max(240, Math.round(finiteNumber(canvas.width, 640)));
  const height = Math.max(140, Math.round(finiteNumber(canvas.height, 300)));
  const model = computeOpticalPreviewModel(cal, { width, height });
  const reduced = Boolean(options && options.reducedMotion);

  // Backdrop.
  const bg = typeof ctx.createLinearGradient === 'function'
    ? ctx.createLinearGradient(0, 0, width, height)
    : null;
  if (bg && typeof bg.addColorStop === 'function') {
    bg.addColorStop(0, '#09070f');
    bg.addColorStop(0.55, '#0d0a14');
    bg.addColorStop(1, '#05040a');
    ctx.fillStyle = bg;
  } else {
    ctx.fillStyle = '#07060c';
  }
  ctx.fillRect(0, 0, width, height);

  // Wall grid.
  ctx.strokeStyle = 'rgba(255,255,255,0.045)';
  ctx.lineWidth = 1;
  for (let x = 0; x <= width; x += 32) {
    ctx.beginPath();
    ctx.moveTo(x + 0.5, 0);
    ctx.lineTo(x + 0.5, height);
    ctx.stroke();
  }
  for (let y = 0; y <= height; y += 32) {
    ctx.beginPath();
    ctx.moveTo(0, y + 0.5);
    ctx.lineTo(width, y + 0.5);
    ctx.stroke();
  }

  // Safe HUD frame (corner legibility zone).
  const frame = model.safeFrame;
  ctx.save();
  ctx.fillStyle = 'rgba(111,227,255,0.045)';
  ctx.fillRect(frame.x, frame.y, frame.width, frame.height);
  ctx.strokeStyle = 'rgba(111,227,255,0.62)';
  ctx.lineWidth = 1.25;
  if (typeof ctx.setLineDash === 'function') ctx.setLineDash([6, 5]);
  ctx.strokeRect(frame.x + 0.5, frame.y + 0.5, frame.width - 1, frame.height - 1);
  if (typeof ctx.setLineDash === 'function') ctx.setLineDash([]);
  // Corner brackets.
  ctx.strokeStyle = '#6fe3ff';
  ctx.lineWidth = 2;
  const bracket = 14;
  const corners = [
    [frame.x, frame.y, 1, 1],
    [frame.x + frame.width, frame.y, -1, 1],
    [frame.x, frame.y + frame.height, 1, -1],
    [frame.x + frame.width, frame.y + frame.height, -1, -1],
  ];
  for (const [cx, cy, dx, dy] of corners) {
    ctx.beginPath();
    ctx.moveTo(cx + dx * bracket, cy);
    ctx.lineTo(cx, cy);
    ctx.lineTo(cx, cy + dy * bracket);
    ctx.stroke();
  }
  ctx.fillStyle = 'rgba(111,227,255,0.92)';
  ctx.font = '600 10px ui-monospace, SFMono-Regular, Menlo, monospace';
  ctx.textAlign = 'left';
  ctx.textBaseline = 'top';
  ctx.fillText(`SAFE HUD ${cal.safeWidthPct.toFixed(1)}% × ${cal.safeHeightPct.toFixed(1)}%  ·  ${cal.safeViewport.widthPx}×${cal.safeViewport.heightPx}px`, frame.x + 8, frame.y + 6);
  ctx.restore();

  // Binocular lenses.
  const { left, right } = model.lensCenters;
  const radius = model.lensRadius * model.insertScale;
  const drawLens = (center, side, barX) => {
    const glow = ctx.createRadialGradient
      ? ctx.createRadialGradient(center.x, center.y, radius * 0.15, center.x, center.y, radius * 1.35)
      : null;
    if (glow && typeof glow.addColorStop === 'function') {
      glow.addColorStop(0, side === 'left' ? 'rgba(255,46,88,0.20)' : 'rgba(111,227,255,0.20)');
      glow.addColorStop(1, 'rgba(0,0,0,0)');
      ctx.fillStyle = glow;
      ctx.beginPath();
      ctx.arc(center.x, center.y, radius * 1.35, 0, Math.PI * 2);
      ctx.fill();
    }
    ctx.fillStyle = 'rgba(9,7,16,0.92)';
    ctx.beginPath();
    ctx.arc(center.x, center.y, radius, 0, Math.PI * 2);
    ctx.fill();
    ctx.strokeStyle = side === 'left' ? 'rgba(255,46,88,0.85)' : 'rgba(111,227,255,0.85)';
    ctx.lineWidth = 1.6;
    ctx.stroke();

    // Reticle ring + tick marks.
    ctx.strokeStyle = 'rgba(255,255,255,0.16)';
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.arc(center.x, center.y, radius * 0.68, 0, Math.PI * 2);
    ctx.stroke();
    for (let i = 0; i < 12; i += 1) {
      const a = (i / 12) * Math.PI * 2;
      const r0 = radius * 0.68;
      const r1 = radius * (i % 3 === 0 ? 0.78 : 0.74);
      ctx.beginPath();
      ctx.moveTo(center.x + Math.cos(a) * r0, center.y + Math.sin(a) * r0);
      ctx.lineTo(center.x + Math.cos(a) * r1, center.y + Math.sin(a) * r1);
      ctx.stroke();
    }

    // Fixation cross.
    ctx.strokeStyle = 'rgba(255,255,255,0.28)';
    ctx.beginPath();
    ctx.moveTo(center.x - 6, center.y);
    ctx.lineTo(center.x + 6, center.y);
    ctx.moveTo(center.x, center.y - 6);
    ctx.lineTo(center.x, center.y + 6);
    ctx.stroke();

    // Vernier bar.
    ctx.strokeStyle = side === 'left' ? '#ff2e58' : '#6fe3ff';
    ctx.lineWidth = 3;
    ctx.beginPath();
    ctx.moveTo(barX, center.y - radius * 0.62);
    ctx.lineTo(barX, center.y - radius * 0.16);
    ctx.moveTo(barX, center.y + radius * 0.16);
    ctx.lineTo(barX, center.y + radius * 0.62);
    ctx.stroke();

    // Prescription insert lens ring.
    if (cal.prescriptionEnabled) {
      ctx.strokeStyle = 'rgba(245,196,81,0.72)';
      ctx.lineWidth = 1.2;
      ctx.beginPath();
      ctx.arc(center.x, center.y, radius * 0.9, 0, Math.PI * 2);
      ctx.stroke();
    }

    ctx.fillStyle = 'rgba(255,255,255,0.62)';
    ctx.font = '600 10px ui-monospace, SFMono-Regular, Menlo, monospace';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'bottom';
    ctx.fillText(side === 'left' ? `L · ${cal.ipdMm <= 64 ? 'IPD −' : 'IPD +'}${Math.abs(cal.ipdDeltaMm).toFixed(1)}mm` : 'R · Vernier target', center.x, center.y + radius + 18);
  };

  drawLens(left, 'left', left.x);
  drawLens(right, 'right', right.x + model.barOffsetPx);

  // Stereo merge cue between the lenses.
  const midX = width / 2;
  const midY = model.lensCenters.left.y;
  ctx.strokeStyle = 'rgba(255,255,255,0.24)';
  ctx.lineWidth = 1;
  ctx.beginPath();
  ctx.moveTo(left.x + radius + 4, midY);
  ctx.lineTo(right.x - radius - 4, midY);
  ctx.stroke();
  ctx.fillStyle = cal.comfortScore >= 75 ? '#7df5c4' : cal.comfortScore >= 55 ? '#f5c451' : '#ff2e58';
  ctx.beginPath();
  ctx.arc(midX, midY, 4, 0, Math.PI * 2);
  ctx.fill();
  ctx.fillStyle = 'rgba(255,255,255,0.78)';
  ctx.font = '600 10px ui-monospace, SFMono-Regular, Menlo, monospace';
  ctx.textAlign = 'center';
  ctx.textBaseline = 'bottom';
  ctx.fillText(`Δ ${signed(model.barOffsetPx, 1)} px`, midX, midY - 10);

  // Footer telemetry.
  ctx.textAlign = 'left';
  ctx.textBaseline = 'bottom';
  ctx.fillStyle = 'rgba(255,255,255,0.68)';
  ctx.fillText(
    `ER ${cal.eyeReliefMm.toFixed(1)} mm  ·  FOV ${cal.effectiveFovDeg.toFixed(1)}°  ·  comfort ${cal.comfortScore}/100 ${cal.comfortRating}${reduced ? '  ·  reduced motion' : ''}`,
    frame.x + 8,
    height - 8,
  );

  return true;
}

/* ── 7. Scoped stylesheet ──────────────────────────────────────────────────── */

export const SMART_HOME_CALIBRATION_CSS = `
.shc-lab {
  --shc-bg: #07060b;
  --shc-panel: rgba(19, 16, 28, 0.78);
  --shc-card: rgba(24, 20, 35, 0.72);
  --shc-line: rgba(255, 255, 255, 0.09);
  --shc-line-strong: rgba(255, 255, 255, 0.16);
  --shc-crimson: #ff2e58;
  --shc-cyan: #6fe3ff;
  --shc-amber: #f5c451;
  --shc-mint: #7df5c4;
  --shc-violet: #a78bfa;
  --shc-text: #f5f2f8;
  --shc-muted: #a09aad;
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
  color: var(--shc-text);
  font-family: "Inter", "Segoe UI", system-ui, -apple-system, sans-serif;
  box-shadow: 0 26px 70px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.06);
  overflow: hidden;
  box-sizing: border-box;
}
.shc-lab *, .shc-lab *::before, .shc-lab *::after { box-sizing: border-box; }
.shc-top { display: flex; flex-wrap: wrap; justify-content: space-between; align-items: flex-start; gap: 14px; }
.shc-top-copy { max-width: 720px; }
.shc-eyebrow {
  margin: 0 0 6px;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--shc-crimson);
}
.shc-title { margin: 0 0 6px; font-size: clamp(20px, 2.4vw, 28px); line-height: 1.15; letter-spacing: -0.02em; }
.shc-subtitle { margin: 0; font-size: 13px; line-height: 1.55; color: var(--shc-muted); }
.shc-spec-pill {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding: 6px;
  border-radius: 12px;
  border: 1px solid var(--shc-line);
  background: rgba(255, 255, 255, 0.03);
}
.shc-spec-pill span {
  padding: 5px 9px;
  border-radius: 8px;
  background: rgba(255, 46, 88, 0.12);
  border: 1px solid rgba(255, 46, 88, 0.24);
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.04em;
  white-space: nowrap;
}
.shc-tabs { display: flex; flex-wrap: wrap; gap: 8px; padding: 5px; border-radius: 14px; border: 1px solid var(--shc-line); background: rgba(5, 4, 10, 0.6); }
.shc-tab {
  flex: 1 1 220px;
  padding: 11px 14px;
  border-radius: 10px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--shc-muted);
  font: inherit;
  font-size: 12.5px;
  font-weight: 700;
  letter-spacing: 0.01em;
  text-align: left;
  cursor: pointer;
  transition: background 180ms ease, color 180ms ease, border-color 180ms ease, transform 180ms ease;
}
.shc-tab:hover { color: var(--shc-text); background: rgba(255, 255, 255, 0.04); }
.shc-tab.is-active {
  color: #fff;
  border-color: rgba(255, 46, 88, 0.45);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.24), rgba(255, 46, 88, 0.08));
  box-shadow: 0 8px 24px rgba(255, 46, 88, 0.16), inset 0 1px 0 rgba(255, 255, 255, 0.12);
}
.shc-tab:focus-visible, .shc-lab button:focus-visible, .shc-lab input:focus-visible {
  outline: 2px solid var(--shc-cyan);
  outline-offset: 2px;
}
.shc-panel { display: flex; flex-direction: column; gap: 14px; min-width: 0; }
.shc-panel[hidden] { display: none; }

/* Scenes */
.shc-scenes { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; }
.shc-scene-btn {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 10px 12px;
  border-radius: 13px;
  border: 1px solid var(--shc-line);
  background: var(--shc-card);
  color: var(--shc-text);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 180ms ease, transform 180ms ease, background 180ms ease, box-shadow 180ms ease;
}
.shc-scene-btn:hover { transform: translateY(-1px); border-color: rgba(255, 46, 88, 0.4); }
.shc-scene-btn.is-active {
  border-color: rgba(255, 46, 88, 0.72);
  background: linear-gradient(160deg, rgba(255, 46, 88, 0.22), rgba(20, 16, 30, 0.86));
  box-shadow: 0 10px 26px rgba(255, 46, 88, 0.16);
}
.shc-scene-name { font-size: 12.5px; font-weight: 700; }
.shc-scene-meta { font-size: 10.5px; line-height: 1.35; color: var(--shc-muted); }
.shc-scene-dots { display: flex; gap: 3px; margin-top: 2px; }
.shc-scene-dots i { width: 11px; height: 3px; border-radius: 99px; background: rgba(255, 255, 255, 0.14); }
.shc-scene-dots i.is-lit { background: var(--shc-crimson); box-shadow: 0 0 8px rgba(255, 46, 88, 0.6); }

/* Room stage */
.shc-room-wrap { display: flex; flex-direction: column; gap: 8px; }
.shc-room {
  position: relative;
  width: 100%;
  aspect-ratio: 16 / 8.6;
  min-height: 340px;
  border-radius: 18px;
  border: 1px solid var(--shc-line-strong);
  background:
    radial-gradient(90% 70% at 50% 0%, rgba(255, 46, 88, 0.10), transparent 60%),
    radial-gradient(70% 60% at 100% 100%, rgba(111, 227, 255, 0.08), transparent 60%),
    linear-gradient(180deg, #0c0a13 0%, #07060c 100%);
  overflow: hidden;
  box-shadow: inset 0 0 60px rgba(0, 0, 0, 0.55);
}
.shc-room-grid {
  position: absolute;
  inset: 0;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.045) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.045) 1px, transparent 1px);
  background-size: 8.333% 12.5%;
  mask-image: linear-gradient(180deg, rgba(0, 0, 0, 0.9), rgba(0, 0, 0, 0.45));
  pointer-events: none;
}
.shc-room-wall-label {
  position: absolute;
  top: 10px;
  left: 12px;
  z-index: 2;
  padding: 4px 8px;
  border-radius: 7px;
  background: rgba(5, 4, 10, 0.72);
  border: 1px solid var(--shc-line);
  font-size: 9.5px;
  font-weight: 700;
  letter-spacing: 0.12em;
  color: var(--shc-muted);
  pointer-events: none;
}
.shc-room-scan {
  position: absolute;
  inset: 0;
  background: linear-gradient(180deg, transparent 0%, rgba(255, 46, 88, 0.07) 48%, rgba(255, 46, 88, 0.16) 50%, rgba(255, 46, 88, 0.07) 52%, transparent 100%);
  background-size: 100% 220%;
  animation: shc-scan 8s linear infinite;
  pointer-events: none;
  opacity: 0.7;
}
@keyframes shc-scan {
  0% { background-position: 0 -110%; }
  100% { background-position: 0 110%; }
}
.shc-room-caption { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px; font-size: 11px; color: var(--shc-muted); }
.shc-room-active { color: var(--shc-cyan); font-weight: 600; }

/* Orbs */
.shc-orb {
  position: absolute;
  z-index: 3;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--shc-text);
  font: inherit;
  transform: translate(-50%, -50%);
  cursor: pointer;
  transition: transform 180ms ease;
}
.shc-orb:hover { transform: translate(-50%, -50%) scale(1.06); z-index: 4; }
.shc-orb-halo {
  position: absolute;
  top: 19px;
  left: 50%;
  width: 58px;
  height: 58px;
  border-radius: 50%;
  transform: translate(-50%, -50%);
  border: 1px solid currentColor;
  opacity: 0.35;
  pointer-events: none;
}
.shc-orb.is-on .shc-orb-halo { animation: shc-pulse 2.8s ease-in-out infinite; opacity: 0.55; }
@keyframes shc-pulse {
  0%, 100% { transform: translate(-50%, -50%) scale(0.92); opacity: 0.35; }
  50% { transform: translate(-50%, -50%) scale(1.22); opacity: 0.8; }
}
.shc-orb-core {
  position: relative;
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  border-radius: 50%;
  border: 1.5px solid currentColor;
  background: radial-gradient(circle at 35% 30%, rgba(255, 255, 255, 0.28), rgba(10, 8, 16, 0.9) 62%);
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.55), 0 0 20px color-mix(in srgb, currentColor 45%, transparent);
}
.shc-orb-core svg { width: 18px; height: 18px; fill: none; stroke: currentColor; stroke-width: 1.8; stroke-linecap: round; stroke-linejoin: round; }
.shc-orb.is-off { opacity: 0.68; }
.shc-orb.is-off .shc-orb-core { box-shadow: 0 4px 12px rgba(0, 0, 0, 0.45); background: rgba(10, 8, 16, 0.85); }
.shc-orb.is-off .shc-orb-halo { opacity: 0.14; }
.shc-orb-card {
  display: flex;
  flex-direction: column;
  gap: 1px;
  padding: 4px 7px;
  border-radius: 8px;
  border: 1px solid var(--shc-line);
  background: rgba(8, 6, 14, 0.84);
  backdrop-filter: blur(6px);
  text-align: center;
  max-width: 128px;
  pointer-events: none;
}
.shc-orb-name { font-size: 10px; font-weight: 700; line-height: 1.2; white-space: nowrap; }
.shc-orb-state { font-size: 9.5px; color: var(--shc-muted); white-space: nowrap; }
.shc-kind-light { color: var(--shc-amber); }
.shc-kind-climate { color: var(--shc-cyan); }
.shc-kind-cover { color: var(--shc-violet); }
.shc-kind-lock { color: var(--shc-crimson); }
.shc-kind-media { color: var(--shc-mint); }
.shc-orb .shc-orb-name, .shc-orb .shc-orb-state { color: var(--shc-text); }
.shc-orb .shc-orb-state { color: var(--shc-muted); }

/* Confirmation gate */
.shc-confirm-backdrop {
  position: absolute;
  inset: 0;
  z-index: 8;
  display: grid;
  place-items: center;
  padding: 16px;
  background: radial-gradient(80% 80% at 50% 50%, rgba(40, 8, 16, 0.72), rgba(4, 3, 8, 0.88));
  backdrop-filter: blur(5px);
}
.shc-confirm {
  width: min(420px, 100%);
  padding: 18px;
  border-radius: 16px;
  border: 1px solid rgba(255, 46, 88, 0.55);
  background: linear-gradient(160deg, rgba(36, 12, 22, 0.96), rgba(12, 9, 18, 0.98));
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.65), 0 0 40px rgba(255, 46, 88, 0.18);
}
.shc-confirm-eyebrow { margin: 0 0 6px; font-size: 10px; font-weight: 700; letter-spacing: 0.14em; text-transform: uppercase; color: var(--shc-crimson); }
.shc-confirm-title { margin: 0 0 8px; font-size: 17px; font-weight: 800; }
.shc-confirm-copy { margin: 0 0 14px; font-size: 12px; line-height: 1.5; color: var(--shc-muted); }
.shc-confirm-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.shc-btn {
  padding: 9px 14px;
  border-radius: 10px;
  border: 1px solid var(--shc-line-strong);
  background: rgba(255, 255, 255, 0.06);
  color: var(--shc-text);
  font: inherit;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
  transition: background 160ms ease, border-color 160ms ease, transform 160ms ease;
}
.shc-btn:hover { transform: translateY(-1px); background: rgba(255, 255, 255, 0.1); }
.shc-btn-danger {
  border-color: rgba(255, 46, 88, 0.7);
  background: linear-gradient(135deg, #ff2e58, #c4143e);
  color: #fff;
  box-shadow: 0 10px 24px rgba(255, 46, 88, 0.3);
}
.shc-btn-ghost { width: 100%; background: transparent; color: var(--shc-muted); }
.shc-btn-ghost:hover { color: var(--shc-text); border-color: rgba(255, 46, 88, 0.45); }

/* Device grid */
.shc-device-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
.shc-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  border-radius: 14px;
  border: 1px solid var(--shc-line);
  background: var(--shc-card);
  min-width: 0;
  transition: border-color 180ms ease, box-shadow 180ms ease;
}
.shc-card.is-on { border-color: color-mix(in srgb, currentColor 38%, rgba(255, 255, 255, 0.08)); box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.05); }
.shc-card-head { display: flex; align-items: flex-start; gap: 8px; }
.shc-card-glyph { flex: none; display: grid; place-items: center; width: 30px; height: 30px; border-radius: 9px; border: 1px solid currentColor; background: rgba(255, 255, 255, 0.04); }
.shc-card-glyph svg { width: 16px; height: 16px; fill: none; stroke: currentColor; stroke-width: 1.8; stroke-linecap: round; stroke-linejoin: round; }
.shc-card-title { min-width: 0; flex: 1; }
.shc-card-title h4 { margin: 0 0 2px; font-size: 12.5px; font-weight: 700; color: var(--shc-text); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.shc-card-title p { margin: 0; font-size: 9.5px; color: var(--shc-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.shc-card-state { flex: none; padding: 3px 6px; border-radius: 6px; background: rgba(255, 255, 255, 0.06); font-size: 9.5px; font-weight: 700; color: var(--shc-text); white-space: nowrap; }
.shc-card-controls { display: flex; flex-direction: column; gap: 7px; }
.shc-card-toggles { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.shc-power-btn {
  padding: 4px 8px;
  border-radius: 7px;
  border: 1px solid var(--shc-line-strong);
  background: rgba(255, 255, 255, 0.05);
  color: var(--shc-text);
  font: inherit;
  font-size: 10px;
  font-weight: 700;
  cursor: pointer;
}
.shc-power-btn:hover { border-color: rgba(255, 46, 88, 0.5); }
.shc-entity-id { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 8.5px; color: var(--shc-muted); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.shc-slider-label { display: flex; justify-content: space-between; align-items: baseline; gap: 8px; font-size: 10.5px; color: var(--shc-muted); }
.shc-slider-label output { color: var(--shc-text); font-weight: 700; font-variant-numeric: tabular-nums; }
.shc-range { width: 100%; margin: 0; accent-color: var(--shc-crimson); cursor: pointer; }
.shc-range:disabled { opacity: 0.35; cursor: not-allowed; }
.shc-card-note { margin: 0; font-size: 9.5px; line-height: 1.4; color: var(--shc-muted); }
.shc-lock-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.shc-lock-badge { padding: 4px 8px; border-radius: 7px; font-size: 10px; font-weight: 800; letter-spacing: 0.06em; text-transform: uppercase; }
.shc-lock-badge.is-locked { background: rgba(255, 46, 88, 0.18); border: 1px solid rgba(255, 46, 88, 0.55); color: #ff8da5; }
.shc-lock-badge.is-unlocked { background: rgba(125, 245, 196, 0.14); border: 1px solid rgba(125, 245, 196, 0.5); color: var(--shc-mint); }
.shc-small-btn {
  padding: 6px 10px;
  border-radius: 8px;
  border: 1px solid rgba(255, 46, 88, 0.55);
  background: rgba(255, 46, 88, 0.16);
  color: #fff;
  font: inherit;
  font-size: 10.5px;
  font-weight: 700;
  cursor: pointer;
}
.shc-small-btn:hover { background: rgba(255, 46, 88, 0.28); }

/* Optics */
.shc-optics-grid { display: grid; grid-template-columns: minmax(0, 1.35fr) minmax(280px, 0.9fr); gap: 14px; align-items: start; }
.shc-optics-canvas-col { display: flex; flex-direction: column; gap: 10px; min-width: 0; }
.shc-canvas-frame {
  position: relative;
  padding: 10px;
  border-radius: 16px;
  border: 1px solid var(--shc-line-strong);
  background: linear-gradient(180deg, rgba(14, 11, 22, 0.9), rgba(6, 5, 10, 0.95));
  box-shadow: inset 0 0 40px rgba(0, 0, 0, 0.5);
}
.shc-canvas-tag {
  display: block;
  margin-bottom: 8px;
  font-size: 9.5px;
  font-weight: 700;
  letter-spacing: 0.12em;
  color: var(--shc-muted);
}
.shc-canvas { display: block; width: 100%; height: auto; border-radius: 11px; border: 1px solid var(--shc-line); background: #05040a; }
.shc-canvas-legend { display: flex; flex-wrap: wrap; gap: 12px; margin-top: 8px; font-size: 10px; color: var(--shc-muted); }
.shc-canvas-legend span { display: inline-flex; align-items: center; gap: 5px; }
.shc-dot { display: inline-block; width: 8px; height: 8px; border-radius: 50%; }
.shc-dot-l { background: var(--shc-crimson); }
.shc-dot-r { background: var(--shc-cyan); }
.shc-dot-safe { background: transparent; border: 1px dashed var(--shc-cyan); }
.shc-metrics { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; }
.shc-metric { display: flex; flex-direction: column; gap: 2px; padding: 10px; border-radius: 12px; border: 1px solid var(--shc-line); background: var(--shc-card); min-width: 0; }
.shc-metric-label { font-size: 9.5px; font-weight: 700; letter-spacing: 0.08em; text-transform: uppercase; color: var(--shc-muted); }
.shc-metric-value { font-size: 16px; font-weight: 800; color: var(--shc-text); font-variant-numeric: tabular-nums; }
.shc-metric-sub { font-size: 9.5px; color: var(--shc-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.shc-metric-comfort[data-shc-rating-tile="optimal"] .shc-metric-value,
.shc-metric-comfort[data-shc-rating-tile="comfortable"] .shc-metric-value { color: var(--shc-mint); }
.shc-metric-comfort[data-shc-rating-tile="adjusted"] .shc-metric-value { color: var(--shc-amber); }
.shc-metric-comfort[data-shc-rating-tile="strained"] .shc-metric-value,
.shc-metric-comfort[data-shc-rating-tile="fatiguing"] .shc-metric-value { color: var(--shc-crimson); }
.shc-cal-live { margin: 0; padding: 8px 10px; border-radius: 10px; border: 1px dashed var(--shc-line); font-size: 10.5px; color: var(--shc-muted); font-variant-numeric: tabular-nums; }
.shc-optics-controls { display: flex; flex-direction: column; gap: 12px; padding: 14px; border-radius: 16px; border: 1px solid var(--shc-line); background: var(--shc-card); min-width: 0; }
.shc-control { display: flex; flex-direction: column; gap: 4px; }
.shc-range-scale { display: flex; justify-content: space-between; font-size: 9px; color: var(--shc-muted); font-variant-numeric: tabular-nums; }
.shc-switch { display: flex; align-items: center; gap: 10px; padding: 10px; border-radius: 11px; border: 1px solid var(--shc-line); background: rgba(255, 255, 255, 0.03); cursor: pointer; }
.shc-switch input { position: absolute; opacity: 0; width: 1px; height: 1px; }
.shc-switch-track { position: relative; flex: none; width: 38px; height: 22px; border-radius: 99px; border: 1px solid var(--shc-line-strong); background: rgba(255, 255, 255, 0.08); transition: background 180ms ease, border-color 180ms ease; }
.shc-switch-track i { position: absolute; top: 2px; left: 2px; width: 16px; height: 16px; border-radius: 50%; background: #d9d4e2; transition: transform 180ms ease, background 180ms ease; }
.shc-switch input:checked + .shc-switch-track { background: rgba(255, 46, 88, 0.35); border-color: rgba(255, 46, 88, 0.75); }
.shc-switch input:checked + .shc-switch-track i { transform: translateX(16px); background: #fff; }
.shc-switch input:focus-visible + .shc-switch-track { outline: 2px solid var(--shc-cyan); outline-offset: 2px; }
.shc-switch-copy { display: flex; flex-direction: column; gap: 2px; }
.shc-switch-copy strong { font-size: 11.5px; }
.shc-switch-copy small { font-size: 9.5px; line-height: 1.35; color: var(--shc-muted); }
.shc-diopter-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.shc-safe-card { display: flex; flex-direction: column; gap: 8px; padding: 12px; border-radius: 12px; border: 1px solid rgba(111, 227, 255, 0.26); background: rgba(111, 227, 255, 0.05); }
.shc-safe-head { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 6px; font-size: 11px; color: var(--shc-muted); }
.shc-safe-head strong { color: var(--shc-text); font-variant-numeric: tabular-nums; }
.shc-safe-bars { display: flex; flex-direction: column; gap: 5px; }
.shc-safe-bar { display: block; height: 5px; border-radius: 99px; background: rgba(255, 255, 255, 0.08); overflow: hidden; }
.shc-safe-bar i { display: block; height: 100%; width: 100%; border-radius: 99px; background: linear-gradient(90deg, var(--shc-cyan), #b8f2ff); }
.shc-safe-meta { display: flex; flex-wrap: wrap; gap: 4px 12px; font-size: 9.5px; color: var(--shc-muted); font-variant-numeric: tabular-nums; }
.shc-safe-meta strong { color: var(--shc-text); }
.shc-warnings { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 5px; }
.shc-warnings li { position: relative; padding: 6px 8px 6px 20px; border-radius: 8px; background: rgba(245, 196, 81, 0.08); border: 1px solid rgba(245, 196, 81, 0.24); font-size: 10px; line-height: 1.45; color: #f3d69a; }
.shc-warnings li::before { content: "!"; position: absolute; left: 7px; top: 6px; font-weight: 800; color: var(--shc-amber); }
.shc-warnings li.is-ok { background: rgba(125, 245, 196, 0.07); border-color: rgba(125, 245, 196, 0.22); color: #b6f3dc; }
.shc-warnings li.is-ok::before { content: "✓"; color: var(--shc-mint); }

/* Responsive */
@media (max-width: 960px) {
  .shc-device-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .shc-optics-grid { grid-template-columns: minmax(0, 1fr); }
  .shc-scenes { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 620px) {
  .shc-lab { padding: 14px; border-radius: 16px; }
  .shc-room { min-height: 320px; aspect-ratio: 4 / 4.4; }
  .shc-orb-card { max-width: 92px; padding: 3px 5px; }
  .shc-orb-name { font-size: 9px; white-space: normal; }
  .shc-orb-core { width: 32px; height: 32px; }
  .shc-orb-halo { width: 48px; height: 48px; top: 16px; }
  .shc-device-grid { grid-template-columns: minmax(0, 1fr); }
  .shc-metrics { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .shc-diopter-grid { grid-template-columns: minmax(0, 1fr); }
}

/* Reduced motion */
.shc-lab.shc-reduced-motion *,
.shc-lab.shc-reduced-motion *::before,
.shc-lab.shc-reduced-motion *::after {
  animation: none !important;
  transition: none !important;
  scroll-behavior: auto !important;
}
.shc-lab.shc-reduced-motion .shc-orb:hover,
.shc-lab.shc-reduced-motion .shc-scene-btn:hover,
.shc-lab.shc-reduced-motion .shc-btn:hover { transform: none; }
@media (prefers-reduced-motion: reduce) {
  .shc-lab *, .shc-lab *::before, .shc-lab *::after {
    animation: none !important;
    transition: none !important;
    scroll-behavior: auto !important;
  }
  .shc-lab .shc-orb:hover, .shc-lab .shc-scene-btn:hover, .shc-lab .shc-btn:hover { transform: none; }
}
`;

/** Inject the lab stylesheet once per document. Safe no-op without a DOM. */
export function ensureSmartHomeCalibrationStyles(doc, fallbackParent) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(SMART_HOME_CALIBRATION_STYLE_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = SMART_HOME_CALIBRATION_STYLE_ID;
    style.setAttribute?.('data-shc-styles', '');
    style.textContent = SMART_HOME_CALIBRATION_CSS;
    const scope = doc.head || doc.documentElement || fallbackParent || doc.body;
    if (scope && typeof scope.appendChild === 'function') scope.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

/* ── 8. Mount / controller ─────────────────────────────────────────────────── */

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

function computeReducedMotion(win, opts) {
  if (opts && typeof opts.reducedMotion === 'boolean') return opts.reducedMotion;
  try {
    if (win && typeof win.matchMedia === 'function') {
      return Boolean(win.matchMedia('(prefers-reduced-motion: reduce)')?.matches);
    }
  } catch { /* ignore */ }
  return false;
}

function cloneCalibrationResult(cal) {
  return {
    ...cal,
    safeHudPct: { ...(cal.safeHudPct || {}) },
    safeViewport: { ...(cal.safeViewport || {}) },
    warnings: Array.isArray(cal.warnings) ? [...cal.warnings] : [],
    warningCodes: Array.isArray(cal.warningCodes) ? [...cal.warningCodes] : [],
  };
}

function normalizeInitialDevices(input, scene) {
  const list = Array.isArray(input) && input.length
    ? input.filter((d) => d && typeof d === 'object').map((d, index) => ({
        entityId: typeof d.entityId === 'string' && d.entityId ? d.entityId : `device.${index + 1}`,
        name: typeof d.name === 'string' && d.name ? d.name : `Device ${index + 1}`,
        room: typeof d.room === 'string' ? d.room : 'Living Room',
        kind: typeof d.kind === 'string' ? d.kind : 'light',
        integration: typeof d.integration === 'string' ? d.integration : 'Matter',
        x: finiteNumber(d.x, 50),
        y: finiteNumber(d.y, 50),
        on: d.on !== undefined ? Boolean(d.on) : true,
        brightness: finiteNumber(d.brightness, 0),
        color: typeof d.color === 'string' ? d.color : '#ff2e58',
        temperature: finiteNumber(d.temperature, 21.5),
        targetTemperature: d.targetTemperature === null || d.targetTemperature === undefined
          ? (typeof d.kind === 'string' && d.kind === 'climate' ? 22 : null)
          : finiteNumber(d.targetTemperature, 22),
        locked: d.kind === 'lock' ? d.locked !== false : (d.locked ?? null),
        position: d.position === null || d.position === undefined ? (d.kind === 'cover' ? 100 : null) : finiteNumber(d.position, 0),
        volume: d.volume === null || d.volume === undefined ? (d.kind === 'media' ? 30 : null) : finiteNumber(d.volume, 0),
        requiresConfirmation: Boolean(d.requiresConfirmation) || d.kind === 'lock',
        security: Boolean(d.security) || d.kind === 'lock',
        ...(typeof d.mode === 'string' ? { mode: d.mode } : {}),
      }))
    : DEFAULT_SMART_DEVICES.map((device) => ({ ...device }));

  for (const device of list) {
    if (device.kind === 'lock') device.on = device.locked !== false;
    device.state = deriveDeviceState(device);
  }
  return scene ? applySmartScene(list, scene.id) : list;
}

/**
 * Mount the Interactive 6DoF Wall-Pinned Smart Home & Optical IPD Calibration
 * Lab into `containerEl` (an element or CSS selector).
 *
 * @param {Element|string} containerEl
 * @param {{ tab?: string, devices?: object[], sceneId?: string, calibration?: object,
 *           reducedMotion?: boolean, window?: Window }} [options]
 * @returns {object|null} controller `{ setTab, toggleDevice, applyScene, setCalibration,
 *   getState, render, destroy, ... }` or null when no DOM target is available.
 */
export function mountSmartHomeCalibrationDemo(containerEl, options = {}) {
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

  ensureSmartHomeCalibrationStyles(doc, target);

  /* ── State ──────────────────────────────────────────────────────────── */
  const initialTab = CALIBRATION_TABS.includes(opts.tab) ? opts.tab : DEFAULT_CALIBRATION_TAB;
  const initialScene = opts.sceneId ? resolveSmartScene(opts.sceneId) : null;
  const initialCalibrationInput = opts.calibration && typeof opts.calibration === 'object'
    ? { ...DEFAULT_CALIBRATION, ...opts.calibration }
    : { ...DEFAULT_CALIBRATION };

  const state = {
    tab: initialTab,
    devices: normalizeInitialDevices(opts.devices, initialScene),
    sceneId: initialScene ? initialScene.id : null,
    pendingLock: null,
    calibration: computeOpticalCalibration(initialCalibrationInput),
  };
  const reducedMotion = computeReducedMotion(win, opts);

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
  const getCanvas = () => q('[data-shc-canvas]');
  const childQuery = (el, sel) => {
    if (!el || typeof el.querySelector !== 'function') return null;
    try { return el.querySelector(sel); } catch { return null; }
  };
  const findDevice = (entityId) => findSmartDevice(state.devices, entityId);

  function snapshot() {
    return {
      tab: state.tab,
      sceneId: state.sceneId,
      pendingLock: state.pendingLock,
      devices: state.devices.map((device) => ({ ...device })),
      calibration: cloneCalibrationResult(state.calibration),
      reducedMotion,
      destroyed,
    };
  }

  /* ── In-place syncing (keeps sliders focused while dragging) ─────────── */
  function syncValues() {
    if (destroyed) return;
    const cal = state.calibration;
    const active = doc.activeElement || null;

    for (const el of qa('[data-shc-orb]')) {
      const device = findDevice(attr(el, 'data-shc-orb'));
      if (!device) continue;
      const activeDevice = isDeviceActive(device);
      setClassName(el, `shc-orb shc-kind-${device.kind} ${activeDevice ? 'is-on' : 'is-off'}`);
      setAttr(el, 'aria-pressed', activeDevice ? 'true' : 'false');
      setAttr(el, 'aria-label', `Toggle ${device.name}`);
      const stateEl = childQuery(el, '[data-shc-orb-state]');
      if (stateEl) stateEl.textContent = deviceStateText(device);
    }

    for (const el of qa('[data-shc-card]')) {
      const device = findDevice(attr(el, 'data-shc-card'));
      if (!device) continue;
      setClassName(el, `shc-card shc-kind-${device.kind}${isDeviceActive(device) ? ' is-on' : ''}`);
      const stateEl = childQuery(el, '[data-shc-card-state]');
      if (stateEl) stateEl.textContent = deviceStateText(device);
      const powerEl = childQuery(el, '[data-shc-power]');
      if (powerEl) powerEl.textContent = powerLabel(device);
    }

    for (const el of qa('[data-shc-readout]')) {
      const key = attr(el, 'data-shc-readout') || '';
      const sep = key.indexOf(':');
      if (sep < 0) continue;
      const device = findDevice(key.slice(sep + 1));
      if (device) el.textContent = readoutText(key.slice(0, sep), device);
    }

    for (const el of qa('[data-shc-input]')) {
      const key = attr(el, 'data-shc-input') || '';
      const sep = key.indexOf(':');
      if (sep >= 0) {
        const device = findDevice(key.slice(sep + 1));
        if (!device || active === el) continue;
        const field = key.slice(0, sep);
        const value = field === 'brightness' ? device.brightness
          : field === 'temperature' ? device.targetTemperature
            : field === 'position' ? device.position
              : field === 'volume' ? device.volume
                : device[field];
        if (value !== null && value !== undefined && 'value' in el) el.value = String(value);
      } else if (key === 'prescriptionEnabled') {
        if ('checked' in el) el.checked = cal.prescriptionEnabled;
      } else if (key in cal && active !== el && 'value' in el) {
        el.value = String(cal[key]);
      }
    }

    for (const el of qa('[data-shc-diopter]')) {
      const disabled = !cal.prescriptionEnabled;
      try { el.disabled = disabled; } catch { /* ignore */ }
      setClassName(el, `shc-range${disabled ? ' is-disabled' : ''}`);
    }

    for (const el of qa('[data-shc-scene]')) {
      const activeScene = state.sceneId === attr(el, 'data-shc-scene');
      setClassName(el, `shc-scene-btn${activeScene ? ' is-active' : ''}`);
      setAttr(el, 'aria-pressed', activeScene ? 'true' : 'false');
    }

    for (const el of qa('[data-shc-cal]')) {
      const key = attr(el, 'data-shc-cal');
      const formatter = CAL_TEXT[key];
      if (formatter) el.textContent = formatter(cal);
    }

    for (const el of qa('[data-shc-rating-tile]')) {
      setAttr(el, 'data-shc-rating-tile', cal.comfortRating.toLowerCase());
    }

    for (const el of qa('[data-shc-safe-bar]')) {
      const key = attr(el, 'data-shc-safe-bar');
      const pct = key === 'height' ? cal.safeHeightPct : cal.safeWidthPct;
      if (el.style && typeof el.style === 'object') el.style.width = `${clamp(pct, 0, 100)}%`;
    }

    for (const el of qa('[data-shc-warnings]')) {
      el.innerHTML = warningsHtml(cal);
    }

    for (const el of qa('[data-shc-cal-live]')) {
      el.textContent = `IPD ${cal.ipdMm.toFixed(1)} mm · eye relief ${cal.eyeReliefMm.toFixed(1)} mm · safe HUD ${cal.safeWidthPct.toFixed(1)}% × ${cal.safeHeightPct.toFixed(1)}% · ${cal.comfortRating}`;
    }

    for (const el of qa('[data-shc-scene-label]')) {
      const scene = state.sceneId ? SMART_SCENES[state.sceneId] : null;
      el.textContent = scene
        ? `Scene: ${scene.label} · lens dimming ${scene.dimming}/5`
        : 'Manual override · 6 devices pinned to the wall plane';
    }

    const canvas = getCanvas();
    if (canvas) {
      const label = `Binocular Vernier alignment preview: IPD ${cal.ipdMm.toFixed(1)} millimetres, eye relief ${cal.eyeReliefMm.toFixed(1)} millimetres, safe HUD ${cal.safeWidthPct.toFixed(1)} by ${cal.safeHeightPct.toFixed(1)} percent`;
      setAttr(canvas, 'aria-label', label);
      drawOpticalPreview(canvas, cal, { reducedMotion });
    }
  }

  /* ── Structural render ──────────────────────────────────────────────── */
  function render() {
    if (destroyed) return false;
    const markup = buildSmartHomeCalibrationMarkup({
      tab: state.tab,
      devices: state.devices,
      sceneId: state.sceneId,
      pendingLock: state.pendingLock,
      calibration: state.calibration,
      reducedMotion,
    });
    if ('innerHTML' in target) target.innerHTML = markup;
    syncValues();
    return true;
  }

  /* ── Actions ────────────────────────────────────────────────────────── */
  function setTab(tab) {
    if (destroyed) return null;
    if (!CALIBRATION_TABS.includes(tab)) return null;
    state.tab = tab;
    render();
    return tab;
  }

  function toggleDevice(entityId, toggleOptions = {}) {
    if (destroyed) return { ok: false, reason: 'destroyed', entityId };
    const device = findDevice(entityId);
    if (!device) return { ok: false, reason: 'unknown-device', entityId };
    const confirmed = Boolean(toggleOptions && typeof toggleOptions === 'object' && toggleOptions.confirmed);
    if (requiresLockConfirmation(device) && !confirmed) {
      state.pendingLock = entityId;
      render();
      return {
        ok: false,
        reason: 'confirmation-required',
        requiresConfirmation: true,
        entityId,
        device: { ...device },
      };
    }
    state.devices = toggleSmartDevice(state.devices, entityId, { confirmed: true });
    state.pendingLock = null;
    state.sceneId = null;
    render();
    const updated = findDevice(entityId);
    return {
      ok: true,
      reason: 'toggled',
      requiresConfirmation: requiresLockConfirmation(updated),
      entityId,
      device: updated ? { ...updated } : null,
    };
  }

  function confirmLock() {
    if (destroyed) return { ok: false, reason: 'destroyed' };
    if (!state.pendingLock) return { ok: false, reason: 'no-pending-lock' };
    const entityId = state.pendingLock;
    return toggleDevice(entityId, { confirmed: true });
  }

  function cancelLock() {
    if (destroyed) return { ok: false, reason: 'destroyed' };
    if (!state.pendingLock) return { ok: true, cancelled: false };
    state.pendingLock = null;
    render();
    return { ok: true, cancelled: true };
  }

  function applyScene(sceneId) {
    if (destroyed) return { ok: false, reason: 'destroyed', sceneId };
    const scene = resolveSmartScene(sceneId);
    if (!scene) return { ok: false, reason: 'unknown-scene', sceneId };
    state.devices = applySmartScene(state.devices, scene.id);
    state.sceneId = scene.id;
    state.pendingLock = null;
    render();
    return { ok: true, sceneId: scene.id, dimming: scene.dimming, devices: state.devices.map((device) => ({ ...device })) };
  }

  function setCalibration(partial = {}) {
    if (destroyed) return null;
    const current = state.calibration;
    const source = partial && typeof partial === 'object' ? partial : {};
    const pick = (...keys) => {
      for (const key of keys) {
        if (source[key] !== undefined) return source[key];
      }
      return undefined;
    };
    const merged = {
      ipdMm: pick('ipdMm', 'ipd') ?? current.ipdMm,
      eyeReliefMm: pick('eyeReliefMm', 'eyeRelief') ?? current.eyeReliefMm,
      prescriptionEnabled: pick('prescriptionEnabled', 'prescription') ?? current.prescriptionEnabled,
      leftDiopter: pick('leftDiopter', 'left') ?? current.leftDiopter,
      rightDiopter: pick('rightDiopter', 'right') ?? current.rightDiopter,
    };
    state.calibration = computeOpticalCalibration(merged);
    syncValues();
    return cloneCalibrationResult(state.calibration);
  }

  function applyDevicePatch(entityId, patch) {
    if (destroyed) return { ok: false, reason: 'destroyed', entityId };
    const device = findDevice(entityId);
    if (!device) return { ok: false, reason: 'unknown-device', entityId };
    state.devices = setSmartDeviceValue(state.devices, entityId, patch);
    state.pendingLock = null;
    state.sceneId = null;
    syncValues();
    const updated = findDevice(entityId);
    return { ok: true, entityId, device: updated ? { ...updated } : null };
  }

  const setDeviceBrightness = (entityId, value) => applyDevicePatch(entityId, { brightness: value });
  const setDeviceTemperature = (entityId, value) => applyDevicePatch(entityId, { targetTemperature: value });
  const setBlindsPosition = (entityId, value) => applyDevicePatch(entityId, { position: value });
  const setMediaVolume = (entityId, value) => applyDevicePatch(entityId, { volume: value });

  /* ── Event delegation ───────────────────────────────────────────────── */
  function findActionElement(node) {
    let el = node;
    let depth = 0;
    while (el && depth < 12) {
      if (typeof el.closest === 'function') {
        try {
          const hit = el.closest('[data-shc-action]');
          if (hit) return hit;
        } catch { /* ignore */ }
      }
      if (attr(el, 'data-shc-action')) return el;
      el = el.parentNode || el.parentElement || null;
      depth += 1;
    }
    return null;
  }

  function handleClick(event) {
    if (destroyed) return;
    const el = findActionElement(event && event.target);
    if (!el) return;
    const action = attr(el, 'data-shc-action');
    const entityId = attr(el, 'data-shc-entity');
    switch (action) {
      case 'set-tab':
        setTab(attr(el, 'data-shc-tab'));
        break;
      case 'toggle-device':
        if (entityId) toggleDevice(entityId);
        break;
      case 'apply-scene':
        applyScene(attr(el, 'data-shc-scene'));
        break;
      case 'confirm-lock':
        confirmLock();
        break;
      case 'cancel-lock':
        cancelLock();
        break;
      case 'reset-calibration':
        setCalibration({ ...DEFAULT_CALIBRATION });
        break;
      default:
        break;
    }
  }

  function handleInput(event) {
    if (destroyed) return;
    const el = findActionElement(event && event.target);
    if (!el) return;
    const action = attr(el, 'data-shc-action');
    const entityId = attr(el, 'data-shc-entity');
    switch (action) {
      case 'set-brightness':
        if (entityId) setDeviceBrightness(entityId, el.value);
        break;
      case 'set-temp':
        if (entityId) setDeviceTemperature(entityId, el.value);
        break;
      case 'set-blind':
        if (entityId) setBlindsPosition(entityId, el.value);
        break;
      case 'set-volume':
        if (entityId) setMediaVolume(entityId, el.value);
        break;
      case 'set-ipd':
        setCalibration({ ipdMm: el.value });
        break;
      case 'set-eye-relief':
        setCalibration({ eyeReliefMm: el.value });
        break;
      case 'set-left-diopter':
        setCalibration({ leftDiopter: el.value });
        break;
      case 'set-right-diopter':
        setCalibration({ rightDiopter: el.value });
        break;
      case 'set-prescription': {
        const enabled = 'checked' in el ? Boolean(el.checked) : el.value !== 'false';
        setCalibration({ prescriptionEnabled: enabled });
        break;
      }
      default:
        break;
    }
  }

  /* ── Controller ─────────────────────────────────────────────────────── */
  const controller = {
    containerEl: target,
    get rootEl() { return q('[data-shc-root]'); },
    get canvas() { return getCanvas(); },
    get destroyed() { return destroyed; },
    get tab() { return state.tab; },
    get reducedMotion() { return reducedMotion; },

    setTab,
    toggleDevice,
    confirmLock,
    cancelLock,
    applyScene,
    setCalibration,
    setDeviceBrightness,
    setDeviceTemperature,
    setBlindsPosition,
    setMediaVolume,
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

  render();
  return controller;
}
