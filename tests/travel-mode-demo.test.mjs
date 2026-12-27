// Blood Aura — Interactive Travel/Airplane 3DoF Turbulence Stabilizer & Ambient Lux
// Auto-Dimmer Demo tests. Covers module hygiene, vehicle profiles, deadband follow,
// deterministic turbulence/banked-turn physics, log-lux dimming thresholds & policies,
// Compute Puck 57W PD flight endurance, markup/CSS injection and mount lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  TRAVEL_STYLE_ID,
  TRAVEL_CSS,
  VEHICLE_MODES,
  VEHICLE_ORDER,
  DEFAULT_VEHICLE_ID,
  MAX_SUBSTEP_SEC,
  PUCK_BATTERY_CAPACITY_MAH,
  PUCK_BATTERY_WH,
  PUCK_MAX_PD_WATTS,
  PUCK_NOMINAL_VOLTAGE_V,
  REFRESH_POWER_FACTORS,
  LUX_MIN,
  LUX_MAX,
  MIN_OLED_NITS,
  MAX_OLED_NITS,
  MIN_READING_CONTRAST_RATIO,
  VISOR_AMBIENT_REFLECTANCE,
  OLED_BLACK_FLOOR_NITS,
  ELECTROCHROMIC_TRANSMISSION,
  DEFAULT_LUX_POLICY,
  DIMMING_LEVEL_LABELS,
  LUX_DIMMING_POLICIES,
  LUX_POLICY_ORDER,
  resolveVehicleMode,
  resolveLuxPolicy,
  applyFollowDeadband,
  sampleCabinTurbulence,
  createTravelStabilizerState,
  triggerBankedTurn,
  stepTravelStabilizer,
  computeAutoDimmingLevel,
  electrochromicLevelFor,
  oledNitsFor,
  computeContrastRatio,
  clampLux,
  luxToLogT,
  logTToLux,
  luxToSlider,
  sliderToLux,
  computeLuxDimming,
  formatLux,
  normalizeRefreshHz,
  refreshPowerFactor,
  brightnessPowerFactor,
  dimmingPowerFactor,
  estimateFlightEndurance,
  formatEndurance,
  buildTravelModeMarkup,
  computeTravelLayout,
  renderTravelCanvas,
  ensureTravelModeStyles,
  mountTravelModeDemo,
} from '../site/js/travel-mode-demo.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/travel-mode-demo.js');
const jsSource = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, epsilon = 1e-6) => {
  assert.ok(Math.abs(actual - expected) <= epsilon, `expected ${actual} to be within ${epsilon} of ${expected}`);
};

/* ── Headless DOM mocks ───────────────────────────────────────────────────── */

function createMockDocument() {
  const headChildren = [];
  const listeners = new Map();
  const doc = {
    head: {
      appendChild(el) {
        headChildren.push(el);
        el.parentNode = doc.head;
        return el;
      },
    },
    createElement(tag) {
      return {
        tagName: String(tag).toUpperCase(),
        id: '',
        textContent: '',
        className: '',
        innerHTML: '',
        attrs: {},
        style: { setProperty() {} },
        classList: {
          _set: new Set(),
          toggle(name, force) {
            if (force === undefined) {
              if (this._set.has(name)) this._set.delete(name);
              else this._set.add(name);
            } else if (force) this._set.add(name);
            else this._set.delete(name);
          },
          contains(name) { return this._set.has(name); },
        },
        setAttribute(key, value) { this.attrs[key] = String(value); },
        getAttribute(key) { return this.attrs[key] ?? null; },
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    _headChildren: headChildren,
    _listeners: listeners,
  };
  return doc;
}

function createMockCanvas(ctxFactory = () => null) {
  const listeners = new Map();
  return {
    width: 0,
    height: 0,
    clientWidth: 0,
    clientHeight: 0,
    style: {},
    getContext() { return ctxFactory(); },
    getBoundingClientRect() { return { left: 0, top: 0, width: 820, height: 360 }; },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    runEvent(type, event) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    _listeners: listeners,
  };
}

function createMockCtx() {
  const calls = [];
  const gradient = { addColorStop() {} };
  const store = {};
  const ctx = new Proxy(store, {
    get(target, prop) {
      if (prop in target) return target[prop];
      return (...args) => {
        calls.push(String(prop));
        if (prop === 'createLinearGradient' || prop === 'createRadialGradient') return gradient;
        if (prop === 'measureText') return { width: 48 };
        return undefined;
      };
    },
    set(target, prop, value) {
      target[prop] = value;
      return true;
    },
  });
  return { ctx, calls };
}

function makeMockElement(attrs = {}, initial = {}) {
  const listeners = new Map();
  const classes = new Set();
  const el = {
    textContent: '',
    innerHTML: '',
    value: '',
    attrs: { ...attrs },
    style: { width: '' },
    classList: {
      toggle(name, force) {
        if (force === undefined) {
          if (classes.has(name)) classes.delete(name);
          else classes.add(name);
        } else if (force) classes.add(name);
        else classes.delete(name);
      },
      contains(name) { return classes.has(name); },
    },
    setAttribute(key, value) { this.attrs[key] = String(value); },
    getAttribute(key) { return this.attrs[key] ?? null; },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    closest(sel) {
      const attr = sel.replace(/^\[|\]$/g, '');
      return Object.prototype.hasOwnProperty.call(this.attrs, attr) ? this : null;
    },
    _listeners: listeners,
  };
  Object.assign(el, initial);
  return el;
}

function createMockContainer(doc) {
  const listeners = new Map();
  return {
    innerHTML: '',
    ownerDocument: doc || null,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    querySelector() { return null; },
    querySelectorAll() { return []; },
    dispatch(type, event) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    _listeners: listeners,
  };
}

function createRichContainer(doc, { canvas = null, refs = {}, all = {} } = {}) {
  const listeners = new Map();
  return {
    innerHTML: '',
    ownerDocument: doc || null,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    querySelector(sel) {
      if (sel === '[data-tmd-canvas]' && canvas) return canvas;
      return refs[sel] ?? null;
    },
    querySelectorAll(sel) {
      return all[sel] ?? [];
    },
    dispatch(type, event) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    _listeners: listeners,
  };
}

function createFakeWindow({ reducedMotion = false } = {}) {
  const rafQueue = [];
  const listeners = new Map();
  return {
    devicePixelRatio: 1,
    performance: { now: () => 0 },
    matchMedia(query) {
      return { matches: reducedMotion && /prefers-reduced-motion/.test(query) };
    },
    requestAnimationFrame(fn) {
      rafQueue.push(fn);
      return rafQueue.length;
    },
    cancelAnimationFrame(id) {
      rafQueue[id - 1] = null;
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    _rafQueue: rafQueue,
    _listeners: listeners,
  };
}

const makeClickTrigger = (attrs) => {
  const el = makeMockElement(attrs);
  return el;
};

const makeInputTarget = (axis, value) => makeMockElement({ 'data-tmd-input': axis }, { value: String(value) });

/* ─────────────────────────────────────────────────────────────────────────────
 * 1. Module hygiene & exports
 * ───────────────────────────────────────────────────────────────────────────── */

test('module exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/travel-mode-demo.js exists');
  assert.ok(statSync(JS_PATH).size > 30000, 'module is substantial');
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
  assert.doesNotMatch(jsSource, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(jsSource, /^document\.|^window\./m);
  assert.doesNotMatch(jsSource, /@import\s+url/);
});

test('module exports all required pure helpers and mount function', () => {
  assert.equal(typeof VEHICLE_MODES, 'object');
  assert.equal(typeof stepTravelStabilizer, 'function');
  assert.equal(typeof computeLuxDimming, 'function');
  assert.equal(typeof estimateFlightEndurance, 'function');
  assert.equal(typeof mountTravelModeDemo, 'function');
  assert.match(jsSource, /export function mountTravelModeDemo\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.match(jsSource, /export const VEHICLE_MODES\s*=\s*Object\.freeze/);
  assert.match(jsSource, /export function stepTravelStabilizer\s*\(\s*state\s*,\s*dtSec\s*\)/);
  assert.match(jsSource, /export function computeLuxDimming\s*\(\s*lux\s*,\s*policy\s*=\s*DEFAULT_LUX_POLICY\s*\)/);
});

test('module contains no accidental relative import/export specifier strings', () => {
  const matches = [...jsSource.matchAll(/\b(?:from|import)\s*\(?\s*['"](\.[^'"]+)['"]\s*\)?/g)];
  assert.equal(matches.length, 0, `unexpected module-like specifier: ${matches.map((m) => m[0]).join(', ')}`);
  assert.doesNotMatch(jsSource, /\$\(\s*['"][\w-]+['"]\s*\)/);
  assert.doesNotMatch(jsSource, /getElementById\(\s*['"][\w-]+['"]\s*\)/);
});

test('TRAVEL_CSS is scoped obsidian glass, reduced-motion aware and reference-free', () => {
  assert.equal(typeof TRAVEL_CSS, 'string');
  assert.ok(TRAVEL_CSS.length > 4000);
  assert.match(TRAVEL_CSS, /\.tmd-demo\s*\{/);
  assert.match(TRAVEL_CSS, /prefers-reduced-motion:\s*reduce/);
  assert.match(TRAVEL_CSS, /\.tmd-canvas\s*\{/);
  assert.doesNotMatch(TRAVEL_CSS, /@import/);
  assert.doesNotMatch(TRAVEL_CSS, /url\(/);
});

test('buildTravelModeMarkup renders required interactive hooks and data', () => {
  const html = buildTravelModeMarkup({
    vehicleId: 'HIGH_SPEED_TRAIN',
    turbulence: 0.8,
    lux: 400,
    policyId: 'WORK_CONTRAST',
    seatPowerWatts: 0,
  });
  assert.match(html, /class="tmd-demo"/);
  assert.match(html, /data-tmd-canvas/);
  assert.match(html, /data-tmd-input="turbulence"/);
  assert.match(html, /data-tmd-action="bank-turn"/);
  assert.match(html, /data-tmd-input="lux"/);
  for (const id of VEHICLE_ORDER) assert.match(html, new RegExp(`data-tmd-vehicle="${id}"`));
  assert.match(html, /data-tmd-action="set-vehicle" data-tmd-vehicle="HIGH_SPEED_TRAIN"[^>]*aria-pressed="true"/);
  assert.match(html, /data-tmd-lux="1"/);
  assert.match(html, /data-tmd-lux="400"/);
  assert.match(html, /data-tmd-lux="85000"/);
  assert.match(html, /Dark Bedroom/);
  assert.match(html, /Office/);
  assert.match(html, /Direct Sun/);
  for (const policy of LUX_POLICY_ORDER) assert.match(html, new RegExp(`data-tmd-policy="${policy}"`));
  assert.match(html, /data-tmd-dim-level>3</);
  assert.match(html, /data-tmd-nits>424</);
  assert.match(html, /data-tmd-action="toggle-seat-power"/);
  assert.match(html, /aria-live="polite"/);
});

test('buildTravelModeMarkup is null-safe and escapes hostile ids', () => {
  const html = buildTravelModeMarkup(null);
  assert.match(html, /Airplane Cabin/);
  const hostile = buildTravelModeMarkup({ vehicleId: '<img src=x onerror=alert(1)>', lux: 400 });
  assert.doesNotMatch(hostile, /<img src=x/);
  assert.match(hostile, /Airplane Cabin/);
});

test('ensureTravelModeStyles is headless-safe and injects only once', () => {
  assert.equal(ensureTravelModeStyles(null), null);
  assert.equal(ensureTravelModeStyles({}), null);
  const doc = createMockDocument();
  const first = ensureTravelModeStyles(doc);
  assert.ok(first);
  assert.equal(first.id, TRAVEL_STYLE_ID);
  assert.equal(first.textContent, TRAVEL_CSS);
  assert.equal(first.attrs['data-tmd-styles'], '');
  assert.equal(doc._headChildren.length, 1);
  const second = ensureTravelModeStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._headChildren.length, 1);
});

test('ensureTravelModeStyles survives throwing document shims', () => {
  const doc = {
    createElement() { throw new Error('boom'); },
  };
  assert.equal(ensureTravelModeStyles(doc), null);
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 2. Vehicle modes
 * ───────────────────────────────────────────────────────────────────────────── */

test('VEHICLE_MODES exposes the four required profiles in order', () => {
  assert.deepEqual(Array.from(VEHICLE_ORDER), [
    'AIRPLANE_CABIN',
    'HIGH_SPEED_TRAIN',
    'CAR_PASSENGER',
    'STATIONARY_6DOF',
  ]);
  assert.deepEqual(Object.keys(VEHICLE_MODES), Array.from(VEHICLE_ORDER));
  assert.equal(DEFAULT_VEHICLE_ID, 'AIRPLANE_CABIN');
});

test('each vehicle profile has finite turbulence, bank and deadband parameters', () => {
  for (const id of VEHICLE_ORDER) {
    const mode = VEHICLE_MODES[id];
    assert.ok(Object.isFrozen(mode), `${id} profile frozen`);
    assert.equal(mode.id, id);
    assert.equal(typeof mode.label, 'string');
    assert.ok(mode.label.length > 2);
    assert.equal(typeof mode.shortLabel, 'string');
    assert.equal(typeof mode.blurb, 'string');
    assert.ok(mode.blurb.length > 10);
    assert.match(mode.accent, /^#[0-9a-f]{6}$/i);
    for (const key of [
      'turbulenceHz', 'turbulenceAmplitudeDeg', 'yawRatio', 'yawFreqRatio',
      'rollRatio', 'rollFreqRatio', 'driftAmplitudeDeg', 'driftHz',
      'verticalHz', 'verticalAmplitudeG', 'bankDeg', 'bankYawDeg',
      'turnDurationSec', 'deadbandDeg', 'followRateHz', 'followFraction',
    ]) {
      assert.ok(Number.isFinite(mode[key]), `${id}.${key} finite`);
      assert.ok(mode[key] >= 0, `${id}.${key} non-negative`);
    }
    assert.ok(mode.turbulenceHz > 0 && mode.turbulenceHz < 20);
    assert.ok(mode.turbulenceAmplitudeDeg > 0 && mode.turbulenceAmplitudeDeg < 10);
    assert.ok(mode.bankDeg > 0 && mode.bankDeg <= 30);
    assert.ok(mode.turnDurationSec >= 3 && mode.turnDurationSec <= 20);
    assert.ok(mode.deadbandDeg > 0 && mode.deadbandDeg < 3);
    assert.ok(mode.followFraction > 0 && mode.followFraction <= 1);
  }
});

test('vehicle profiles have physically distinct turbulence and bank signatures', () => {
  const airplane = VEHICLE_MODES.AIRPLANE_CABIN;
  const train = VEHICLE_MODES.HIGH_SPEED_TRAIN;
  const car = VEHICLE_MODES.CAR_PASSENGER;
  const stationary = VEHICLE_MODES.STATIONARY_6DOF;
  assert.ok(airplane.turbulenceAmplitudeDeg > train.turbulenceAmplitudeDeg);
  assert.ok(airplane.turbulenceAmplitudeDeg > car.turbulenceAmplitudeDeg);
  assert.ok(train.turbulenceHz > airplane.turbulenceHz);
  assert.ok(car.turbulenceHz < airplane.turbulenceHz);
  assert.ok(airplane.verticalAmplitudeG > train.verticalAmplitudeG);
  assert.ok(car.verticalAmplitudeG > train.verticalAmplitudeG);
  assert.ok(airplane.bankDeg > train.bankDeg);
  assert.ok(train.bankDeg > car.bankDeg);
  assert.ok(car.bankDeg > stationary.bankDeg);
  assert.ok(stationary.turbulenceAmplitudeDeg < train.turbulenceAmplitudeDeg);
  assert.ok(stationary.turbulenceHz < car.turbulenceHz);
});

test('vehicle profiles are immutable', () => {
  assert.throws(() => { VEHICLE_MODES.AIRPLANE_CABIN.bankDeg = 99; }, TypeError);
  assert.notEqual(VEHICLE_MODES.AIRPLANE_CABIN.bankDeg, 99);
});

test('resolveVehicleMode accepts ids, objects, case variants and falls back safely', () => {
  assert.equal(resolveVehicleMode('AIRPLANE_CABIN')?.id, 'AIRPLANE_CABIN');
  assert.equal(resolveVehicleMode('high-speed train')?.id, 'HIGH_SPEED_TRAIN');
  assert.equal(resolveVehicleMode('  car_passenger ')?.id, 'CAR_PASSENGER');
  assert.equal(resolveVehicleMode(VEHICLE_MODES.STATIONARY_6DOF)?.id, 'STATIONARY_6DOF');
  assert.equal(resolveVehicleMode('nope'), null);
  assert.equal(resolveVehicleMode(null), null);
  assert.equal(resolveVehicleMode('nope', VEHICLE_MODES.CAR_PASSENGER)?.id, 'CAR_PASSENGER');
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 3. Turbulence sampling & stabilizer physics
 * ───────────────────────────────────────────────────────────────────────────── */

test('applyFollowDeadband blocks motion inside the band and subtracts beyond it', () => {
  assert.equal(applyFollowDeadband(0, 0.75), 0);
  assert.equal(applyFollowDeadband(0.5, 0.75), 0);
  assert.equal(applyFollowDeadband(-0.75, 0.75), 0);
  assert.equal(applyFollowDeadband(0.75, 0.75), 0);
  approx(applyFollowDeadband(1.75, 0.75), 1.0);
  approx(applyFollowDeadband(-1.75, 0.75), -1.0);
  assert.equal(applyFollowDeadband(3, 0), 3);
  assert.equal(applyFollowDeadband(-3, 0), -3);
  assert.equal(applyFollowDeadband(3, -2), 3);
  assert.equal(applyFollowDeadband(Number.NaN, 1), 0);
});

test('sampleCabinTurbulence is deterministic and scales linearly with turbulence', () => {
  const a = sampleCabinTurbulence('AIRPLANE_CABIN', 0.8, 3.21);
  const b = sampleCabinTurbulence('AIRPLANE_CABIN', 0.8, 3.21);
  assert.deepEqual(a, b);
  const half = sampleCabinTurbulence('AIRPLANE_CABIN', 0.4, 3.21);
  approx(half.pitchDeg, a.pitchDeg / 2, 0.002);
  approx(half.yawDeg, a.yawDeg / 2, 0.002);
  approx(half.rollDeg, a.rollDeg / 2, 0.002);
});

test('sampleCabinTurbulence with zero turbulence leaves vertical g at 1 and shake at 0', () => {
  const sample = sampleCabinTurbulence('CAR_PASSENGER', 0, 2.5);
  assert.equal(sample.pitchDeg, 0);
  assert.equal(sample.yawDeg, 0);
  assert.equal(sample.rollDeg, 0);
  assert.equal(sample.verticalG, 1);
  assert.ok(Math.abs(sample.driftPitchDeg) > 0, 'slow cabin drift remains even at zero turbulence');
});

test('sampleCabinTurbulence stays within physical amplitude envelopes', () => {
  for (const id of VEHICLE_ORDER) {
    const mode = VEHICLE_MODES[id];
    for (let i = 0; i < 40; i += 1) {
      const t = i * 0.137;
      const sample = sampleCabinTurbulence(mode, 1, t);
      assert.ok(Math.abs(sample.pitchDeg) <= mode.turbulenceAmplitudeDeg * 1.05);
      assert.ok(Math.abs(sample.yawDeg) <= mode.turbulenceAmplitudeDeg * mode.yawRatio * 1.05);
      assert.ok(Math.abs(sample.rollDeg) <= mode.turbulenceAmplitudeDeg * mode.rollRatio * 1.05);
      assert.ok(sample.verticalG >= 1 - mode.verticalAmplitudeG * 1.05);
      assert.ok(sample.verticalG <= 1 + mode.verticalAmplitudeG * 1.05);
    }
  }
});

test('createTravelStabilizerState applies defaults and clamps inputs', () => {
  const s = createTravelStabilizerState();
  assert.equal(s.vehicleId, 'AIRPLANE_CABIN');
  assert.equal(s.turbulence, 0.55);
  assert.equal(s.timeSec, 0);
  assert.equal(s.turnActive, false);
  assert.equal(s.turnCount, 0);
  assert.equal(s.jitterReductionPct, 100);
  assert.equal(s.comfortScore, 100);
  assert.ok(Number.isFinite(s.raw.rollDeg));
  assert.equal(s.stabilized.rollDeg, 0);

  const clamped = createTravelStabilizerState({ vehicleId: 'bogus', turbulence: 5, timeSec: -4 });
  assert.equal(clamped.vehicleId, 'AIRPLANE_CABIN');
  assert.equal(clamped.turbulence, 1);
  assert.equal(clamped.timeSec, 0);

  const clampedLow = createTravelStabilizerState({ vehicleId: 'car-passenger', turbulence: -2 });
  assert.equal(clampedLow.vehicleId, 'CAR_PASSENGER');
  assert.equal(clampedLow.turbulence, 0);
});

test('stepTravelStabilizer is pure and never mutates its input state', () => {
  const initial = createTravelStabilizerState({ vehicleId: 'AIRPLANE_CABIN', turbulence: 0.7 });
  const before = JSON.stringify(initial);
  const next = stepTravelStabilizer(initial, 1 / 60);
  assert.notEqual(next, initial);
  assert.notEqual(next.raw, initial.raw);
  assert.notEqual(next.stabilized, initial.stabilized);
  assert.equal(JSON.stringify(initial), before);
  assert.ok(next.timeSec > initial.timeSec);
});

test('stepTravelStabilizer returns a fresh clone for zero, negative and invalid dt', () => {
  const state = stepTravelStabilizer(createTravelStabilizerState({ turbulence: 0.6 }), 0.5);
  for (const dt of [0, -1, Number.NaN, 'nope']) {
    const next = stepTravelStabilizer(state, dt);
    assert.notEqual(next, state);
    assert.notEqual(next.raw, state.raw);
    assert.equal(next.timeSec, state.timeSec);
    assert.equal(next.stepCount, state.stepCount);
    assert.equal(next.raw.rollDeg, state.raw.rollDeg);
  }
});

test('stepTravelStabilizer sub-steps at 120 Hz and clamps huge dt', () => {
  const start = createTravelStabilizerState({ turbulence: 0.5 });
  const oneSecond = stepTravelStabilizer(start, 1);
  assert.equal(oneSecond.stepCount, 120);
  approx(oneSecond.timeSec, 1, 0.001);
  assert.ok(MAX_SUBSTEP_SEC <= 1 / 120 + 1e-12);

  const huge = stepTravelStabilizer(start, 1e9);
  assert.ok(huge.timeSec <= 30.001);
  assert.ok(huge.stepCount <= 30 * 120);
});

test('stepTravelStabilizer large step matches repeated small steps', () => {
  const big = stepTravelStabilizer(createTravelStabilizerState({ vehicleId: 'HIGH_SPEED_TRAIN', turbulence: 0.8 }), 1);
  let small = createTravelStabilizerState({ vehicleId: 'HIGH_SPEED_TRAIN', turbulence: 0.8 });
  for (let i = 0; i < 60; i += 1) small = stepTravelStabilizer(small, 1 / 60);
  assert.equal(big.stepCount, 120);
  assert.equal(small.stepCount, 120);
  approx(big.timeSec, small.timeSec, 0.002);
  approx(big.raw.rollDeg, small.raw.rollDeg, 0.02);
  approx(big.stabilized.rollDeg, small.stabilized.rollDeg, 0.02);
  approx(big.jitterReductionPct, small.jitterReductionPct, 2);
});

test('stepTravelStabilizer is deterministic across identical runs', () => {
  const run = () => {
    let s = createTravelStabilizerState({ vehicleId: 'CAR_PASSENGER', turbulence: 0.65 });
    s = triggerBankedTurn(s, 1);
    for (let i = 0; i < 180; i += 1) s = stepTravelStabilizer(s, 1 / 60);
    return s;
  };
  assert.deepEqual(run(), run());
});

test('raw view jitters far more than the 3DoF horizon-locked view', () => {
  let state = createTravelStabilizerState({ vehicleId: 'AIRPLANE_CABIN', turbulence: 0.8 });
  for (let i = 0; i < 240; i += 1) state = stepTravelStabilizer(state, 1 / 60);
  const rawRms = Math.sqrt(state.rawEnergy);
  const lockedRms = Math.sqrt(state.lockedEnergy);
  assert.ok(rawRms > 0.5, `raw rms ${rawRms} should show real shake`);
  assert.ok(lockedRms < rawRms * 0.2, `locked rms ${lockedRms} should be much smaller`);
  assert.ok(state.jitterReductionPct >= 80, `jitter reduction ${state.jitterReductionPct}%`);
  assert.ok(state.comfortScore > state.rawComfortScore);
  assert.ok(state.comfortScore >= 90);
  assert.ok(state.peakRawTiltDeg > state.peakLockedTiltDeg);
});

test('3DoF horizon lock keeps stabilized roll level for every vehicle in turbulence', () => {
  for (const id of VEHICLE_ORDER) {
    let state = createTravelStabilizerState({ vehicleId: id, turbulence: 1 });
    for (let i = 0; i < 240; i += 1) {
      state = stepTravelStabilizer(state, 1 / 60);
      assert.ok(Math.abs(state.stabilized.rollDeg) < 0.01, `${id} roll locked`);
      assert.ok(Math.abs(state.raw.rollDeg) >= 0, 'finite raw roll');
    }
    assert.ok(state.jitterReductionPct > 60, `${id} reduction ${state.jitterReductionPct}`);
    assert.ok(state.comfortScore >= 70, `${id} comfort ${state.comfortScore}`);
  }
});

test('slow drift inside the follow deadband never moves the locked screen', () => {
  for (const id of VEHICLE_ORDER) {
    const mode = VEHICLE_MODES[id];
    let state = createTravelStabilizerState({ vehicleId: id, turbulence: 0 });
    let maxLocked = 0;
    for (let i = 0; i < 300; i += 1) {
      state = stepTravelStabilizer(state, 1 / 60);
      maxLocked = Math.max(
        maxLocked,
        Math.abs(state.stabilized.pitchDeg),
        Math.abs(state.stabilized.yawDeg),
        Math.abs(state.stabilized.rollDeg),
      );
    }
    assert.ok(mode.driftAmplitudeDeg * 0.75 <= mode.deadbandDeg || mode.driftAmplitudeDeg < mode.deadbandDeg);
    assert.ok(maxLocked < 0.01, `${id} drift stayed inside deadband (${maxLocked})`);
  }
});

test('higher turbulence intensity increases raw jitter without breaking horizon lock', () => {
  const run = (turbulence) => {
    let state = createTravelStabilizerState({ vehicleId: 'AIRPLANE_CABIN', turbulence });
    for (let i = 0; i < 240; i += 1) state = stepTravelStabilizer(state, 1 / 60);
    return state;
  };
  const low = run(0.25);
  const high = run(0.95);
  assert.ok(high.rawEnergy > low.rawEnergy * 4);
  assert.ok(high.peakRawTiltDeg > low.peakRawTiltDeg);
  assert.ok(Math.abs(high.stabilized.rollDeg) < 0.01);
  assert.ok(high.comfortScore >= 85);
});

test('stationary 6DoF mode produces less raw shake than airborne modes', () => {
  const settle = (id) => {
    let state = createTravelStabilizerState({ vehicleId: id, turbulence: 0.8 });
    for (let i = 0; i < 240; i += 1) state = stepTravelStabilizer(state, 1 / 60);
    return state;
  };
  const airplane = settle('AIRPLANE_CABIN');
  const train = settle('HIGH_SPEED_TRAIN');
  const car = settle('CAR_PASSENGER');
  const stationary = settle('STATIONARY_6DOF');
  assert.ok(stationary.rawEnergy < airplane.rawEnergy);
  assert.ok(stationary.rawEnergy < train.rawEnergy);
  assert.ok(stationary.rawEnergy < car.rawEnergy);
  assert.ok(stationary.comfortScore >= 95);
});

test('triggerBankedTurn is pure and configures a timed turn', () => {
  const base = createTravelStabilizerState({ vehicleId: 'AIRPLANE_CABIN', turbulence: 0.5 });
  const before = JSON.stringify(base);
  const turned = triggerBankedTurn(base, -1);
  assert.equal(JSON.stringify(base), before);
  assert.equal(turned.turnActive, true);
  assert.equal(turned.turnDirection, -1);
  assert.equal(turned.turnDurationSec, VEHICLE_MODES.AIRPLANE_CABIN.turnDurationSec);
  assert.equal(turned.turnRemainingSec, VEHICLE_MODES.AIRPLANE_CABIN.turnDurationSec);
  assert.equal(turned.turnCount, 1);
  assert.equal(turned.turnProgress, 0);

  const custom = triggerBankedTurn(base, 1, 4);
  assert.equal(custom.turnDurationSec, 4);
  assert.equal(custom.turnRemainingSec, 4);
  const clamped = triggerBankedTurn(base, 1, 999);
  assert.equal(clamped.turnDurationSec, 30);
});

test('banked turn swings raw roll to the profile bank while locked roll stays level', () => {
  for (const id of VEHICLE_ORDER) {
    const mode = VEHICLE_MODES[id];
    let state = triggerBankedTurn(
      createTravelStabilizerState({ vehicleId: id, turbulence: 0.3 }),
      1,
    );
    let peakBank = 0;
    let peakRawRoll = 0;
    let peakLockedRoll = 0;
    const steps = Math.ceil(mode.turnDurationSec * 60) + 10;
    for (let i = 0; i < steps; i += 1) {
      state = stepTravelStabilizer(state, 1 / 60);
      peakBank = Math.max(peakBank, Math.abs(state.bankDeg));
      peakRawRoll = Math.max(peakRawRoll, Math.abs(state.raw.rollDeg));
      peakLockedRoll = Math.max(peakLockedRoll, Math.abs(state.stabilized.rollDeg));
      if (state.turnActive) {
        assert.ok(state.turnProgress >= 0 && state.turnProgress <= 1);
      }
    }
    approx(peakBank, mode.bankDeg, 0.5);
    assert.ok(peakRawRoll >= mode.bankDeg * 0.85, `${id} raw roll swings with bank (${peakRawRoll})`);
    assert.ok(peakLockedRoll < 0.01, `${id} locked roll stays level (${peakLockedRoll})`);
    assert.equal(state.turnActive, false);
    assert.equal(state.turnCount, 1);
    assert.equal(state.bankDeg, 0);
    assert.ok(state.turnProgress === 0 || state.turnProgress === 1);
  }
});

test('banked turn direction flips the sign of raw roll and bank angle', () => {
  const samplePeak = (dir) => {
    let state = triggerBankedTurn(createTravelStabilizerState({ vehicleId: 'AIRPLANE_CABIN', turbulence: 0 }), dir);
    let extreme = 0;
    for (let i = 0; i < 240; i += 1) {
      state = stepTravelStabilizer(state, 1 / 60);
      if (Math.abs(state.raw.rollDeg) > Math.abs(extreme)) extreme = state.raw.rollDeg;
    }
    return extreme;
  };
  const right = samplePeak(1);
  const left = samplePeak(-1);
  assert.ok(right > 8, `right bank raw roll ${right}`);
  assert.ok(left < -8, `left bank raw roll ${left}`);
});

test('retriggering an active turn restarts its timer and increments turnCount', () => {
  let state = createTravelStabilizerState({ vehicleId: 'CAR_PASSENGER', turbulence: 0.4 });
  state = triggerBankedTurn(state, 1, 5);
  for (let i = 0; i < 60; i += 1) state = stepTravelStabilizer(state, 1 / 60);
  assert.equal(state.turnActive, true);
  assert.ok(state.turnProgress > 0.1 && state.turnProgress < 0.5);
  const restarted = triggerBankedTurn(state, -1, 5);
  assert.equal(restarted.turnCount, 2);
  assert.equal(restarted.turnDirection, -1);
  assert.equal(restarted.turnRemainingSec, 5);
  assert.equal(restarted.turnActive, true);
});

test('comfort score and band respond to turbulence and stay within bounds', () => {
  const bands = new Set(['ROCK SOLID', 'COMFORTABLE', 'MILD MOTION', 'ROUGH AIR']);
  for (const id of VEHICLE_ORDER) {
    for (const turbulence of [0, 0.35, 0.7, 1]) {
      let state = createTravelStabilizerState({ vehicleId: id, turbulence });
      state = triggerBankedTurn(state, 1);
      for (let i = 0; i < 180; i += 1) state = stepTravelStabilizer(state, 1 / 60);
      assert.ok(state.comfortScore >= 10 && state.comfortScore <= 100);
      assert.ok(state.rawComfortScore >= 5 && state.rawComfortScore <= 100);
      assert.ok(state.jitterReductionPct >= 0 && state.jitterReductionPct <= 100);
      assert.ok(bands.has(state.comfortBand));
      assert.ok(state.horizonErrorDeg >= 0);
      assert.equal(state.stabilized.verticalG, 1);
    }
  }
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 4. Log-lux auto dimmer
 * ───────────────────────────────────────────────────────────────────────────── */

test('lux dimming thresholds match AmbientLuxEngine modes and log curves', () => {
  const work = LUX_DIMMING_POLICIES.WORK_CONTRAST;
  const ar = LUX_DIMMING_POLICIES.AR_WALKING_SAFE;
  const cinema = LUX_DIMMING_POLICIES.CINEMA_IMMERSION;
  approx(work.thresholds[0], 3.16227766, 1e-4);
  approx(work.thresholds[1], 100, 1e-4);
  approx(work.thresholds[2], 3162.27766, 1e-3);
  approx(ar.thresholds[0], 6.30957344, 1e-4);
  approx(ar.thresholds[1], 398.10717055, 1e-3);
  assert.deepEqual(Array.from(cinema.thresholds), [0.5, 2, 5]);

  const workCases = [
    [0.1, 1], [3.16, 1], [3.17, 2], [99.9, 2], [100, 3],
    [3162.27, 3], [3162.3, 4], [400, 3], [85000, 4], [100000, 4],
  ];
  for (const [lux, level] of workCases) {
    assert.equal(computeLuxDimming(lux).dimmingLevel, level, `WORK ${lux} lx`);
    assert.equal(electrochromicLevelFor('WORK_CONTRAST', lux), level);
    assert.equal(computeAutoDimmingLevel(lux), level);
  }

  const arCases = [
    [0.1, 0], [6.3, 0], [6.31, 1], [398.1, 1], [398.2, 2], [100000, 2],
  ];
  for (const [lux, level] of arCases) {
    assert.equal(computeLuxDimming(lux, 'AR_WALKING_SAFE').dimmingLevel, level, `AR ${lux} lx`);
    assert.ok(level <= LUX_DIMMING_POLICIES.AR_WALKING_SAFE.maxLevel);
  }

  const cinemaCases = [
    [0.1, 2], [0.49, 2], [0.5, 3], [1.99, 3], [2, 4], [4.99, 4], [5, 5], [100000, 5],
  ];
  for (const [lux, level] of cinemaCases) {
    assert.equal(computeLuxDimming(lux, 'CINEMA_IMMERSION').dimmingLevel, level, `CINEMA ${lux} lx`);
  }
});

test('computeLuxDimming clamps lux into the 0.1..100000 sensor envelope', () => {
  assert.equal(clampLux(-50), LUX_MIN);
  assert.equal(clampLux(0), LUX_MIN);
  assert.equal(clampLux(1e9), LUX_MAX);
  assert.equal(clampLux(Number.NaN), LUX_MIN);
  assert.equal(clampLux('abc'), LUX_MIN);
  assert.equal(computeLuxDimming(-100).lux, LUX_MIN);
  assert.equal(computeLuxDimming(999999).lux, LUX_MAX);
  assert.equal(computeLuxDimming(0).dimmingLevel, 1);
  assert.equal(computeAutoDimmingLevel(0), 1);
  assert.equal(computeAutoDimmingLevel(-2), 1);
});

test('Micro-OLED nits follow each mode log-linear ramp within 40..1050', () => {
  const ar = LUX_DIMMING_POLICIES.AR_WALKING_SAFE;
  const work = LUX_DIMMING_POLICIES.WORK_CONTRAST;
  const cinema = LUX_DIMMING_POLICIES.CINEMA_IMMERSION;
  assert.equal(computeLuxDimming(0.1, 'AR_WALKING_SAFE').oledNits, 40);
  assert.equal(computeLuxDimming(100000, 'AR_WALKING_SAFE').oledNits, 1050);
  assert.equal(computeLuxDimming(0.1, 'WORK_CONTRAST').oledNits, 180);
  assert.equal(computeLuxDimming(100000, 'WORK_CONTRAST').oledNits, 750);
  assert.equal(computeLuxDimming(0.1, 'CINEMA_IMMERSION').oledNits, 40);
  assert.equal(computeLuxDimming(100000, 'CINEMA_IMMERSION').oledNits, 550);

  // Geometric ramp: nits = minNits * (maxNits / minNits) ^ normalizedLogLux.
  approx(oledNitsFor(work, 100), work.minNits * (work.maxNits / work.minNits) ** 0.5, 0.5);
  approx(oledNitsFor(ar, 100), ar.minNits * (ar.maxNits / ar.minNits) ** 0.5, 0.5);
  approx(oledNitsFor(cinema, 100), cinema.minNits * (cinema.maxNits / cinema.minNits) ** 0.5, 0.5);

  const luxes = [0.1, 0.5, 1, 10, 25, 150, 400, 800, 4000, 15000, 50000, 85000, 100000];
  for (const policy of LUX_POLICY_ORDER) {
    let previous = 0;
    for (const lux of luxes) {
      const { oledNits } = computeLuxDimming(lux, policy);
      assert.ok(Number.isInteger(oledNits));
      assert.ok(oledNits >= MIN_OLED_NITS && oledNits <= MAX_OLED_NITS);
      assert.ok(oledNits >= previous, `${policy} nits non-decreasing at ${lux} lx`);
      previous = oledNits;
    }
  }
  assert.equal(computeLuxDimming(1).oledNits, 228);
  assert.equal(computeLuxDimming(400).oledNits, 424);
  assert.equal(computeLuxDimming(85000).oledNits, 738);
  assert.equal(computeLuxDimming(400, 'AR_WALKING_SAFE').oledNits, 284);
  assert.equal(computeLuxDimming(400, 'CINEMA_IMMERSION').oledNits, 193);
});

test('contrast ratio matches the AmbientLuxEngine reflection and transmission math', () => {
  assert.deepEqual(Array.from(ELECTROCHROMIC_TRANSMISSION), [1.0, 0.62, 0.36, 0.18, 0.08, 0.03]);
  assert.equal(VISOR_AMBIENT_REFLECTANCE, 0.005);
  assert.equal(OLED_BLACK_FLOOR_NITS, 0.02);
  assert.equal(MIN_READING_CONTRAST_RATIO, 10);

  approx(
    computeContrastRatio(100000, 4, 750),
    750 / (100000 * 0.005 * 0.08 + 0.02),
    0.01,
  );
  approx(computeContrastRatio(0.1, 0, 40), 40 / (0.1 * 0.005 * 1 + 0.02), 0.01);

  const work400 = computeLuxDimming(400);
  const workSun = computeLuxDimming(100000);
  approx(work400.contrastRatio, 424 / (400 * 0.005 * 0.18 + 0.02), 0.06);
  approx(workSun.contrastRatio, 750 / 40.02, 0.02);
  assert.ok(workSun.contrastRatio >= MIN_READING_CONTRAST_RATIO, 'work curve clears 10:1 reading contrast in sun');

  // AR caps lens tint at level 2, so outdoor contrast drops below Work Contast by design.
  const arSun = computeLuxDimming(100000, 'AR_WALKING_SAFE');
  assert.ok(arSun.contrastRatio < workSun.contrastRatio);
  assert.equal(arSun.transmission, ELECTROCHROMIC_TRANSMISSION[2]);

  // Cinema blackout darkens the film to level 5 for the highest sun contrast.
  const cinemaSun = computeLuxDimming(100000, 'CINEMA_IMMERSION');
  assert.ok(cinemaSun.contrastRatio > workSun.contrastRatio);
  assert.equal(cinemaSun.transmission, ELECTROCHROMIC_TRANSMISSION[5]);

  // In a dark cabin, contrast is very high because there is almost no ambient reflection.
  assert.ok(computeLuxDimming(1).contrastRatio > 1000);
});

test('safety badges describe AR, work-reading and cinema conditions', () => {
  assert.match(computeLuxDimming(1).safetyBadge, /DARK CABIN/);
  assert.match(computeLuxDimming(400).safetyBadge, /READING/);
  assert.match(computeLuxDimming(85000).safetyBadge, /SUN-LOCK/);
  assert.match(computeLuxDimming(0.1, 'AR_WALKING_SAFE').safetyBadge, /AR SAFE · CLEAR/);
  assert.match(computeLuxDimming(400, 'AR_WALKING_SAFE').safetyBadge, /AR SAFE · LENS CAPPED L2/);
  assert.match(computeLuxDimming(400, 'CINEMA_IMMERSION').safetyBadge, /CINEMA · MAX BLACKOUT/);
  assert.match(computeLuxDimming(0.1, 'CINEMA_IMMERSION').safetyBadge, /DARK ROOM · CINEMA TINT/);
  for (const policy of LUX_POLICY_ORDER) {
    for (const lux of [0.1, 5, 100, 400, 5000, 85000]) {
      const badge = computeLuxDimming(lux, policy).safetyBadge;
      assert.equal(typeof badge, 'string');
      assert.ok(badge.length > 4);
    }
  }
});

test('dimming labels, opacity and policy fields are consistent', () => {
  for (let level = 0; level <= 5; level += 1) {
    assert.equal(typeof DIMMING_LEVEL_LABELS[level], 'string');
  }
  for (const policy of LUX_POLICY_ORDER) {
    for (const lux of [0.1, 50, 400, 2000, 9000, 50000]) {
      const dim = computeLuxDimming(lux, policy);
      assert.equal(dim.dimmingLabel, DIMMING_LEVEL_LABELS[dim.dimmingLevel]);
      approx(dim.opacity, dim.dimmingLevel / 5, 1e-9);
      assert.equal(dim.policy, policy);
      assert.equal(dim.policyLabel, LUX_DIMMING_POLICIES[policy].label);
      assert.ok(dim.logT >= 0 && dim.logT <= 1);
      assert.ok(dim.dimmingLevel >= LUX_DIMMING_POLICIES[policy].minLevel);
      assert.ok(dim.dimmingLevel <= LUX_DIMMING_POLICIES[policy].maxLevel);
      for (const key of ['lux', 'logT', 'normalizedLogLux', 'autoLevel', 'dimmingLevel', 'opacity', 'oledNits', 'oledNitsExact', 'contrastRatio', 'transmission', 'minLevel', 'maxLevel']) {
        assert.ok(Number.isFinite(dim[key]), `${policy} ${lux} ${key} finite`);
      }
      assert.equal(typeof dim.dimmingLabel, 'string');
      assert.equal(typeof dim.shortLabel, 'string');
      assert.equal(typeof dim.safetyBadge, 'string');
    }
  }
});

test('optics policies trade immersion, legibility and OLED drive as designed', () => {
  const work = computeLuxDimming(400, 'WORK_CONTRAST');
  const ar = computeLuxDimming(400, 'AR_WALKING_SAFE');
  const cinema = computeLuxDimming(400, 'CINEMA_IMMERSION');
  assert.equal(LUX_POLICY_ORDER.length, 3);
  assert.ok(ar.dimmingLevel <= 2, 'AR lens capped at level 2');
  assert.ok(work.dimmingLevel >= 1 && work.dimmingLevel <= 4);
  assert.ok(cinema.dimmingLevel >= 2, 'Cinema biases upward');
  assert.ok(cinema.dimmingLevel > work.dimmingLevel);
  assert.ok(cinema.oledNits < work.oledNits);
  assert.ok(ar.oledNits < work.oledNits);
  assert.ok(computeLuxDimming(100000, 'AR_WALKING_SAFE').oledNits > computeLuxDimming(100000, 'WORK_CONTRAST').oledNits);
  assert.equal(computeLuxDimming(0.1, 'CINEMA_IMMERSION').dimmingLevel, 2);
  assert.equal(computeLuxDimming(0.1, 'AR_WALKING_SAFE').dimmingLevel, 0);
  assert.equal(computeLuxDimming(100000, 'CINEMA_IMMERSION').dimmingLevel, 5);
});

test('resolveLuxPolicy accepts ids, slugs, objects and falls back to Work Contrast', () => {
  assert.equal(resolveLuxPolicy('work_contrast').id, 'WORK_CONTRAST');
  assert.equal(resolveLuxPolicy('Cinema-Immersion').id, 'CINEMA_IMMERSION');
  assert.equal(resolveLuxPolicy('ar walking safe').id, 'AR_WALKING_SAFE');
  assert.equal(resolveLuxPolicy(LUX_DIMMING_POLICIES.CINEMA_IMMERSION).id, 'CINEMA_IMMERSION');
  assert.equal(resolveLuxPolicy('not-a-policy').id, DEFAULT_LUX_POLICY);
  assert.equal(resolveLuxPolicy(null).id, DEFAULT_LUX_POLICY);
  const dim = computeLuxDimming(400, 'bogus');
  assert.equal(dim.policy, 'WORK_CONTRAST');
  assert.equal(dim.dimmingLevel, computeLuxDimming(400).dimmingLevel);
  assert.equal(computeLuxDimming(400, LUX_DIMMING_POLICIES.CINEMA_IMMERSION).policy, 'CINEMA_IMMERSION');
});

test('log-lux slider mapping is a monotonic round trip across six decades', () => {
  assert.equal(luxToLogT(0.1), 0);
  assert.equal(luxToLogT(100000), 1);
  assert.equal(luxToSlider(0.1), 0);
  assert.equal(luxToSlider(100000), 100);
  assert.equal(sliderToLux(0), 0.1);
  assert.equal(sliderToLux(100), 100000);
  approx(luxToLogT(100), 0.5, 1e-9);
  approx(sliderToLux(50), 100, 0.05);
  for (const lux of [0.1, 0.5, 1, 25, 150, 400, 800, 4000, 15000, 85000, 100000]) {
    const roundTrip = sliderToLux(luxToSlider(lux));
    approx(roundTrip, lux, Math.max(0.05, lux * 0.003));
  }
  approx(logTToLux(luxToLogT(400)), 400, 0.5);
  assert.equal(luxToSlider(1e9), 100);
  assert.equal(luxToSlider(-5), 0);
});

test('formatLux formats sensor readings cleanly', () => {
  assert.equal(formatLux(0.1), '0.1 lx');
  assert.equal(formatLux(1), '1 lx');
  assert.equal(formatLux(400), '400 lx');
  assert.equal(formatLux(85000), '85,000 lx');
  assert.equal(formatLux(100000), '100,000 lx');
  assert.equal(formatLux(-4), '0.1 lx');
  assert.equal(formatLux(999999), '100,000 lx');
});

test('endurance constants match the XREAL Aura Compute Puck spec', () => {
  assert.equal(PUCK_BATTERY_CAPACITY_MAH, 4455);
  assert.equal(PUCK_BATTERY_WH, 34.84);
  assert.equal(PUCK_NOMINAL_VOLTAGE_V, 7.82);
  assert.equal(PUCK_MAX_PD_WATTS, 57);
  approx((PUCK_BATTERY_CAPACITY_MAH / 1000) * PUCK_NOMINAL_VOLTAGE_V, PUCK_BATTERY_WH, 0.03);
  assert.deepEqual({ ...REFRESH_POWER_FACTORS }, { 72: 0.82, 90: 1.0, 120: 1.32 });
});

test('default flight endurance breaks down every watt and lands with reserve', () => {
  const e = estimateFlightEndurance();
  assert.equal(e.batteryWh, 34.84);
  assert.equal(e.maxPdWatts, 57);
  assert.equal(e.refreshHz, 90);
  assert.equal(e.seatPowerWatts, 0);
  approx(e.displayWatts, 5.8 * 1 * 0.79 * 0.9, 1e-4);
  approx(e.panelWatts, 0.42, 1e-4);
  approx(e.baselineWatts, 2.4, 1e-4);
  approx(e.totalDrainWatts, 2.4 + 4.1238 + 0.42, 1e-4);
  approx(e.batteryOnlyEnduranceHours, 34.84 / e.totalDrainWatts, 0.002);
  approx(e.enduranceHours, e.batteryOnlyEnduranceHours, 1e-9);
  assert.equal(e.seatPowerSustains, false);
  assert.equal(e.flightFeasible, true);
  assert.equal(e.powerSource, 'BATTERY');
  assert.ok(e.landingBatteryPct > 0 && e.landingBatteryPct < 5);
  assert.equal(e.enduranceLabel, '5h 01m');
});

test('refresh rate normalizes to 72 / 90 / 120 Hz with matching power factors', () => {
  assert.equal(normalizeRefreshHz(72), 72);
  assert.equal(normalizeRefreshHz(90), 90);
  assert.equal(normalizeRefreshHz(120), 120);
  assert.equal(normalizeRefreshHz(60), 72);
  assert.equal(normalizeRefreshHz(74), 72);
  assert.equal(normalizeRefreshHz(110), 120);
  assert.equal(normalizeRefreshHz(Number.NaN), 90);
  assert.equal(refreshPowerFactor(72), 0.82);
  assert.equal(refreshPowerFactor(90), 1);
  assert.equal(refreshPowerFactor(120), 1.32);
});

test('brightness and dimming power factors follow the hardware formula', () => {
  approx(brightnessPowerFactor(0), 0.3);
  approx(brightnessPowerFactor(50), 0.65);
  approx(brightnessPowerFactor(100), 1);
  assert.ok(brightnessPowerFactor(80) > brightnessPowerFactor(40));
  approx(dimmingPowerFactor(0), 1);
  approx(dimmingPowerFactor(2), 0.9);
  approx(dimmingPowerFactor(5), 0.75);
  assert.ok(dimmingPowerFactor(4) < dimmingPowerFactor(1));
  approx(brightnessPowerFactor(-50), 0.3);
  approx(brightnessPowerFactor(500), 1);
});

test('drain increases with refresh and brightness, and decreases with electrochromic dimming', () => {
  const base = estimateFlightEndurance({ refreshHz: 90, brightnessPct: 70, dimmingLevel: 2 });
  const hz72 = estimateFlightEndurance({ refreshHz: 72, brightnessPct: 70, dimmingLevel: 2 });
  const hz120 = estimateFlightEndurance({ refreshHz: 120, brightnessPct: 70, dimmingLevel: 2 });
  assert.ok(hz72.totalDrainWatts < base.totalDrainWatts);
  assert.ok(hz120.totalDrainWatts > base.totalDrainWatts);
  assert.ok(hz120.enduranceHours < base.enduranceHours);

  const dim = estimateFlightEndurance({ brightnessPct: 30 });
  const bright = estimateFlightEndurance({ brightnessPct: 100 });
  assert.ok(bright.totalDrainWatts > dim.totalDrainWatts);

  const clear = estimateFlightEndurance({ dimmingLevel: 0 });
  const blackout = estimateFlightEndurance({ dimmingLevel: 5 });
  assert.ok(blackout.totalDrainWatts < clear.totalDrainWatts);
  approx(blackout.displayWatts / clear.displayWatts, 0.75, 0.001);
});

test('57W USB-C PD pass-through sustains infinite endurance and charges the puck', () => {
  const pd = estimateFlightEndurance({ seatPowerWatts: 57 });
  assert.equal(pd.seatPowerSustains, true);
  assert.equal(pd.enduranceHours, Infinity);
  assert.equal(pd.enduranceLabel, '∞ PD');
  assert.equal(pd.netBatteryDrainWatts, 0);
  assert.ok(pd.chargingWatts > 49 && pd.chargingWatts < 51);
  assert.equal(pd.flightFeasible, true);
  assert.equal(pd.powerSource, 'SEAT_PD_CHARGING');
  assert.match(pd.badge, /CHARGING/);
  assert.equal(pd.landingBatteryPct, 100);
  assert.match(formatEndurance(pd), /∞ PD/);
});

test('partial seat power extends endurance and raises landing battery', () => {
  const bare = estimateFlightEndurance({ seatPowerWatts: 0 });
  const assisted = estimateFlightEndurance({ seatPowerWatts: 4 });
  assert.equal(assisted.seatPowerSustains, false);
  assert.equal(assisted.powerSource, 'SEAT_PD_ASSIST');
  approx(assisted.seatAssistWatts, 4, 1e-6);
  approx(assisted.netBatteryDrainWatts, bare.totalDrainWatts - 4, 1e-3);
  approx(assisted.enduranceHours, 34.84 / (bare.totalDrainWatts - 4), 0.01);
  assert.ok(assisted.enduranceHours > bare.enduranceHours * 2);
  assert.ok(assisted.landingBatteryPct > bare.landingBatteryPct);
});

test('exactly matching seat power sustains without charging', () => {
  const probe = estimateFlightEndurance({ seatPowerWatts: 0 });
  const matched = estimateFlightEndurance({ seatPowerWatts: probe.totalDrainWatts });
  assert.equal(matched.seatPowerSustains, true);
  assert.equal(matched.enduranceHours, Infinity);
  assert.ok(matched.chargingWatts < 0.001);
  assert.equal(matched.powerSource, 'SEAT_PD');
  assert.match(matched.badge, /SUSTAINED/);
});

test('endurance inputs clamp and sanitize hostile values', () => {
  const extreme = estimateFlightEndurance({
    flightHours: 999,
    refreshHz: -50,
    brightnessPct: 500,
    dimmingLevel: 99,
    seatPowerWatts: 999,
  });
  assert.equal(extreme.flightHours, 24);
  assert.equal(extreme.refreshHz, 72);
  assert.equal(extreme.brightnessPct, 100);
  assert.equal(extreme.dimmingLevel, 5);
  assert.equal(extreme.seatPowerWatts, 57);
  assert.ok(extreme.totalDrainWatts >= 0.5);

  const negative = estimateFlightEndurance({ flightHours: -5, brightnessPct: -10, dimmingLevel: -3, seatPowerWatts: -20 });
  assert.equal(negative.flightHours, 0.1);
  assert.equal(negative.brightnessPct, 0);
  assert.equal(negative.dimmingLevel, 0);
  assert.equal(negative.seatPowerWatts, 0);

  const junk = estimateFlightEndurance(null);
  assert.equal(junk.flightHours, 5);
  assert.equal(junk.refreshHz, 90);
  assert.equal(junk.brightnessPct, 70);
  assert.equal(junk.dimmingLevel, 2);
});

test('long flights deplete the battery and report zero landing percent', () => {
  const e = estimateFlightEndurance({ flightHours: 12, brightnessPct: 100, refreshHz: 120, dimmingLevel: 0 });
  assert.equal(e.flightFeasible, false);
  assert.equal(e.landingBatteryPct, 0);
  assert.match(e.badge, /CHARGE NEEDED/);
  assert.ok(e.totalDrainWatts > 10);
  const clampedEnergy = e.netBatteryDrainWatts * e.flightHours;
  approx(e.energyUsedWh, clampedEnergy, 0.01);
});

test('formatEndurance handles finite, infinite and invalid estimates', () => {
  assert.equal(formatEndurance(null), '—');
  assert.equal(formatEndurance({ seatPowerSustains: true, flightHours: 5 }), '∞ PD · 5h 00m flight');
  assert.equal(formatEndurance({ seatPowerSustains: false, enduranceHours: 2.5 }), '2h 30m');
  assert.equal(formatEndurance({ seatPowerSustains: false, enduranceHours: 0.25 }), '15m');
  assert.equal(formatEndurance({ seatPowerSustains: false, enduranceHours: 0 }), '0m');
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 6. Layout, canvas rendering & mounting
 * ───────────────────────────────────────────────────────────────────────────── */

test('computeTravelLayout produces two side-by-side panes inside bounds', () => {
  const layout = computeTravelLayout(960, 380);
  assert.equal(layout.width, 960);
  assert.equal(layout.height, 380);
  assert.ok(layout.left.x >= 0 && layout.left.w > 0);
  assert.ok(layout.right.x > layout.left.x + layout.left.w);
  assert.ok(layout.right.x + layout.right.w <= layout.width);
  assert.equal(layout.left.w, layout.right.w);
  assert.equal(layout.left.h, layout.right.h);
  const narrow = computeTravelLayout(300, 200);
  assert.equal(narrow.narrow, true);
  assert.ok(narrow.left.w >= 80);
  const clamped = computeTravelLayout(10, 10);
  assert.equal(clamped.width, 280);
  assert.equal(clamped.height, 200);
});

test('renderTravelCanvas draws both panes on a mock 2D context', () => {
  const { ctx, calls } = createMockCtx();
  const layout = computeTravelLayout(900, 360);
  const snapshot = {
    raw: { pitchDeg: 2, yawDeg: 1.5, rollDeg: 12, angularJitterDeg: 3 },
    stabilized: { pitchDeg: 0.2, yawDeg: 0.4, rollDeg: 0, angularJitterDeg: 0.02 },
  };
  assert.equal(renderTravelCanvas(ctx, layout, snapshot), true);
  assert.ok(calls.includes('fillRect'));
  assert.ok(calls.includes('rotate'));
  assert.ok(calls.includes('stroke'));
  assert.equal(renderTravelCanvas(null, layout, snapshot), false);
});

test('mountTravelModeDemo returns null for invalid containers', () => {
  assert.equal(mountTravelModeDemo(null), null);
  assert.equal(mountTravelModeDemo(42), null);
  assert.equal(mountTravelModeDemo('#missing'), null);
  const noDoc = { innerHTML: '' };
  assert.equal(mountTravelModeDemo(noDoc), null);
  const docOnly = {};
  assert.equal(mountTravelModeDemo({ innerHTML: '', ownerDocument: docOnly }), null);
});

test('mountTravelModeDemo mounts with defaults and exposes the full controller', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const win = createFakeWindow();
  const controller = mountTravelModeDemo(container, { window: win, autoStart: false });
  assert.ok(controller);
  for (const method of ['setVehicle', 'setTurbulence', 'triggerTurn', 'setLux', 'setPolicy', 'getState', 'step', 'destroy']) {
    assert.equal(typeof controller[method], 'function', `${method} exposed`);
  }
  assert.equal(controller.running, false);
  assert.equal(doc._headChildren.length, 1);
  assert.equal(doc._headChildren[0].id, TRAVEL_STYLE_ID);
  assert.ok(container.innerHTML.includes('tmd-demo'));
  const snap = controller.getState();
  assert.equal(snap.vehicleId, 'AIRPLANE_CABIN');
  assert.equal(snap.turbulence, 0.55);
  assert.equal(snap.lux, 400);
  assert.equal(snap.policyId, 'WORK_CONTRAST');
  assert.equal(snap.dimming.dimmingLevel, 3);
  assert.equal(snap.endurance.maxPdWatts, 57);
  assert.equal(snap.turn.active, false);
  assert.ok(snap.raw && snap.stabilized);
});

test('mount auto-starts animation frames unless reduced motion is requested', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const win = createFakeWindow({ reducedMotion: false });
  const ctrl = mountTravelModeDemo(container, { window: win });
  assert.equal(ctrl.running, true);
  assert.equal(win._rafQueue.length, 1);
  ctrl.destroy();

  const doc2 = createMockDocument();
  const container2 = createMockContainer(doc2);
  const win2 = createFakeWindow({ reducedMotion: true });
  const ctrl2 = mountTravelModeDemo(container2, { window: win2 });
  assert.equal(ctrl2.running, false);
  assert.equal(win2._rafQueue.length, 0);
  ctrl2.destroy();

  const forced = mountTravelModeDemo(createMockContainer(createMockDocument()), {
    window: createFakeWindow({ reducedMotion: true }),
    autoStart: true,
  });
  assert.equal(forced.running, true);
  forced.destroy();
});

test('setVehicle switches modes, resets turn state and rejects unknown ids', () => {
  const doc = createMockDocument();
  const cap = [];
  const ctrl = mountTravelModeDemo(createMockContainer(doc), {
    window: createFakeWindow(),
    autoStart: false,
    onChange: (snap) => cap.push(snap),
  });
  assert.equal(ctrl.setVehicle('HIGH_SPEED_TRAIN'), 'HIGH_SPEED_TRAIN');
  assert.equal(ctrl.getState().vehicleId, 'HIGH_SPEED_TRAIN');
  assert.equal(ctrl.getState().vehicleLabel, 'High-Speed Train');
  ctrl.triggerTurn();
  assert.equal(ctrl.getState().turn.active, true);
  assert.equal(ctrl.setVehicle('CAR_PASSENGER'), 'CAR_PASSENGER');
  const snap = ctrl.getState();
  assert.equal(snap.vehicleId, 'CAR_PASSENGER');
  assert.equal(snap.turn.active, false);
  assert.equal(snap.raw.pitchDeg !== undefined, true);
  assert.equal(ctrl.setVehicle('SPACESHIP'), null);
  assert.equal(ctrl.vehicleId, 'CAR_PASSENGER');
  assert.ok(cap.length >= 3);
  ctrl.destroy();
});

test('setTurbulence clamps 0..1 and updates the stabilizer', () => {
  const doc = createMockDocument();
  const ctrl = mountTravelModeDemo(createMockContainer(doc), { window: createFakeWindow(), autoStart: false });
  assert.equal(ctrl.setTurbulence(0.9), 0.9);
  assert.equal(ctrl.turbulence, 0.9);
  assert.equal(ctrl.getState().turbulencePct, 90);
  assert.equal(ctrl.setTurbulence(4), 1);
  assert.equal(ctrl.setTurbulence(-3), 0);
  assert.equal(ctrl.setTurbulence(Number.NaN), 0);
  assert.equal(ctrl.getState().stabilizer, undefined);
  ctrl.destroy();
});

test('triggerTurn starts banked turns and alternates left/right directions', () => {
  const doc = createMockDocument();
  const ctrl = mountTravelModeDemo(createMockContainer(doc), {
    window: createFakeWindow(),
    autoStart: false,
    vehicleId: 'AIRPLANE_CABIN',
  });
  const first = ctrl.triggerTurn();
  assert.equal(first.turn.active, true);
  assert.equal(first.turn.direction, 1);
  assert.equal(first.turn.durationSec, VEHICLE_MODES.AIRPLANE_CABIN.turnDurationSec);
  const second = ctrl.triggerTurn();
  assert.equal(second.turn.direction, -1);
  const third = ctrl.triggerTurn(1);
  assert.equal(third.turn.direction, 1);
  assert.equal(third.turn.count, 3);
  assert.match(ctrl.getState().announcement, /Banked turn triggered/);
  ctrl.destroy();
});

test('step advances turbulence simulation and reports horizon lock metrics', () => {
  const doc = createMockDocument();
  const ctrl = mountTravelModeDemo(createMockContainer(doc), {
    window: createFakeWindow(),
    autoStart: false,
    vehicleId: 'AIRPLANE_CABIN',
    turbulence: 0.75,
  });
  const before = ctrl.getState();
  const after = ctrl.step(1000);
  assert.equal(after.timeSec, 1);
  assert.ok(after.timeSec > before.timeSec);
  assert.ok(after.jitterReductionPct > 50);
  assert.ok(after.comfortScore >= 50);
  assert.equal(after.stabilized.rollDeg < 0.01, true);
  const zero = ctrl.step(0);
  assert.equal(zero.timeSec, after.timeSec);
  const invalid = ctrl.step(Number.NaN);
  assert.equal(invalid.timeSec, after.timeSec);
  ctrl.step(200);
  const mid = ctrl.triggerTurn();
  const midStep = ctrl.step(2500);
  assert.ok(Math.abs(midStep.bankDeg) > 1);
  assert.equal(mid.turn.active, true);
  ctrl.destroy();
});

test('setLux maps presets to expected electrochromic and OLED values', () => {
  const doc = createMockDocument();
  const ctrl = mountTravelModeDemo(createMockContainer(doc), { window: createFakeWindow(), autoStart: false });
  assert.equal(ctrl.setLux(1), 1);
  let snap = ctrl.getState();
  assert.equal(snap.dimming.dimmingLevel, 1);
  assert.equal(snap.dimming.oledNits, 228);
  assert.match(snap.dimming.safetyBadge, /DARK CABIN/);

  ctrl.setLux(400);
  snap = ctrl.getState();
  assert.equal(snap.dimming.dimmingLevel, 3);
  assert.equal(snap.dimming.oledNits, 424);

  ctrl.setLux(85000);
  snap = ctrl.getState();
  assert.equal(snap.dimming.dimmingLevel, 4);
  assert.equal(snap.dimming.oledNits, 738);
  assert.match(snap.dimming.safetyBadge, /SUN-LOCK/);

  assert.equal(ctrl.setLux(-100), 0.1);
  assert.equal(ctrl.setLux(9999999), 100000);
  ctrl.destroy();
});

test('setPolicy switches optics policies and rejects unknown ids', () => {
  const doc = createMockDocument();
  const ctrl = mountTravelModeDemo(createMockContainer(doc), { window: createFakeWindow(), autoStart: false });
  assert.equal(ctrl.setPolicy('CINEMA_IMMERSION'), 'CINEMA_IMMERSION');
  assert.equal(ctrl.getState().policyId, 'CINEMA_IMMERSION');
  assert.equal(ctrl.getState().dimming.dimmingLevel, 5);
  assert.equal(ctrl.getState().policyId, 'CINEMA_IMMERSION');
  assert.equal(ctrl.setPolicy('AR_WALKING_SAFE'), 'AR_WALKING_SAFE');
  assert.equal(ctrl.getState().dimming.dimmingLevel, 2);
  assert.equal(ctrl.getState().dimming.oledNits, 284);
  assert.equal(ctrl.setPolicy('MADE_UP'), null);
  assert.equal(ctrl.policyId, 'AR_WALKING_SAFE');
  assert.equal(ctrl.setPolicy(null), null);
  ctrl.destroy();
});

test('seat PD toggle switches endurance from battery to infinite PD', () => {
  const doc = createMockDocument();
  const ctrl = mountTravelModeDemo(createMockContainer(doc), { window: createFakeWindow(), autoStart: false });
  const battery = ctrl.getState().endurance;
  assert.equal(battery.seatPowerSustains, false);
  assert.equal(ctrl.toggleSeatPower(), 57);
  const pd = ctrl.getState().endurance;
  assert.equal(pd.seatPowerSustains, true);
  assert.equal(pd.enduranceHours, Infinity);
  assert.equal(pd.powerSource, 'SEAT_PD_CHARGING');
  assert.equal(ctrl.setSeatPower(12), 12);
  assert.equal(ctrl.getState().endurance.seatPowerWatts, 12);
  assert.equal(ctrl.toggleSeatPower(false), 0);
  assert.equal(ctrl.getState().endurance.seatPowerWatts, 0);
  ctrl.destroy();
});

test('rich DOM refs sync telemetry, dimmer readouts and active classes', () => {
  const doc = createMockDocument();
  const canvas = createMockCanvas(() => createMockCtx().ctx);
  const refs = {
    '[data-tmd-action="bank-turn"]': makeMockElement(),
    '[data-tmd-state-badge]': makeMockElement(),
    '[data-tmd-input="turbulence"]': makeMockElement({ 'data-tmd-input': 'turbulence' }),
    '[data-tmd-turbulence-out]': makeMockElement(),
    '[data-tmd-input="lux"]': makeMockElement({ 'data-tmd-input': 'lux' }),
    '[data-tmd-lux-out]': makeMockElement(),
    '[data-tmd-lux-label]': makeMockElement(),
    '[data-tmd-dim-level]': makeMockElement(),
    '[data-tmd-dim-label]': makeMockElement(),
    '[data-tmd-nits]': makeMockElement(),
    '[data-tmd-nits-bar]': makeMockElement(),
    '[data-tmd-contrast]': makeMockElement(),
    '[data-tmd-safety]': makeMockElement(),
    '[data-tmd-policy-label]': makeMockElement(),
    '[data-tmd-vehicle-label]': makeMockElement(),
    '[data-tmd-vehicle-blurb]': makeMockElement(),
    '[data-tmd-jitter-reduction]': makeMockElement(),
    '[data-tmd-comfort]': makeMockElement(),
    '[data-tmd-comfort-band]': makeMockElement(),
    '[data-tmd-raw-jitter]': makeMockElement(),
    '[data-tmd-locked-jitter]': makeMockElement(),
    '[data-tmd-bank]': makeMockElement(),
    '[data-tmd-turn-label]': makeMockElement(),
    '[data-tmd-raw-tilt]': makeMockElement(),
    '[data-tmd-endurance]': makeMockElement(),
    '[data-tmd-endurance-badge]': makeMockElement(),
    '[data-tmd-endurance-meta]': makeMockElement(),
    '[data-tmd-total-drain]': makeMockElement(),
    '[data-tmd-net-drain]': makeMockElement(),
    '[data-tmd-landing-pct]': makeMockElement(),
    '[data-tmd-flight-hours]': makeMockElement(),
    '[data-tmd-flight-meter]': makeMockElement(),
    '[data-tmd-action="toggle-seat-power"]': makeMockElement({ 'data-tmd-action': 'toggle-seat-power' }),
    '[data-tmd-seat-power]': makeMockElement(),
    '[data-tmd-live]': makeMockElement(),
  };
  const all = {
    '[data-tmd-action="set-vehicle"]': VEHICLE_ORDER.map((id) => makeMockElement({ 'data-tmd-action': 'set-vehicle', 'data-tmd-vehicle': id })),
    '[data-tmd-action="set-lux"]': [
      makeMockElement({ 'data-tmd-action': 'set-lux', 'data-tmd-lux': '1' }),
      makeMockElement({ 'data-tmd-action': 'set-lux', 'data-tmd-lux': '400' }),
      makeMockElement({ 'data-tmd-action': 'set-lux', 'data-tmd-lux': '85000' }),
    ],
    '[data-tmd-action="set-policy"]': LUX_POLICY_ORDER.map((id) => makeMockElement({ 'data-tmd-action': 'set-policy', 'data-tmd-policy': id })),
    '[data-tmd-seg]': [0, 1, 2, 3, 4, 5].map((i) => makeMockElement({ 'data-tmd-seg': String(i) })),
  };
  const container = createRichContainer(doc, { canvas, refs, all });
  const ctrl = mountTravelModeDemo(container, { window: createFakeWindow(), autoStart: false });

  ctrl.step(1200);
  assert.match(refs['[data-tmd-jitter-reduction]'].textContent, /%$/);
  assert.ok(Number(refs['[data-tmd-comfort]'].textContent) >= 50);
  assert.equal(refs['[data-tmd-vehicle-label]'].textContent, 'Airplane Cabin');
  assert.equal(refs['[data-tmd-turbulence-out]'].textContent, '55%');
  assert.equal(refs['[data-tmd-nits]'].textContent, '424');
  assert.equal(refs['[data-tmd-dim-level]'].textContent, '3');
  assert.equal(refs['[data-tmd-dim-label]'].textContent, 'Focus');
  assert.equal(refs['[data-tmd-safety]'].attrs['data-level'], '3');
  assert.equal(refs['[data-tmd-lux-label]'].textContent, '400 lx');
  assert.equal(refs['[data-tmd-nits-bar]'].style.width, '38%');
  assert.equal(refs['[data-tmd-seat-power]'].textContent, 'OFF');
  assert.ok(all['[data-tmd-seg]'][0].classList.contains('is-lit'));
  assert.ok(all['[data-tmd-seg]'][3].classList.contains('is-lit'));
  assert.ok(!all['[data-tmd-seg]'][4].classList.contains('is-lit'));
  assert.ok(all['[data-tmd-action="set-vehicle"]'][0].classList.contains('is-active'));
  assert.ok(all['[data-tmd-action="set-policy"]'][1].classList.contains('is-active'));

  ctrl.setVehicle('STATIONARY_6DOF');
  assert.equal(refs['[data-tmd-vehicle-label]'].textContent, 'Stationary 6DoF');
  assert.ok(all['[data-tmd-action="set-vehicle"]'][3].classList.contains('is-active'));
  assert.ok(!all['[data-tmd-action="set-vehicle"]'][0].classList.contains('is-active'));

  ctrl.setLux(85000);
  assert.equal(refs['[data-tmd-dim-level]'].textContent, '4');
  assert.equal(refs['[data-tmd-dim-label]'].textContent, 'Gaming');
  assert.ok(all['[data-tmd-seg]'][4].classList.contains('is-lit'));
  assert.ok(!all['[data-tmd-seg]'][5].classList.contains('is-lit'));
  assert.ok(all['[data-tmd-action="set-lux"]'][2].classList.contains('is-active'));
  assert.equal(refs['[data-tmd-lux-label]'].textContent, '85,000 lx');

  ctrl.toggleSeatPower();
  assert.equal(refs['[data-tmd-seat-power]'].textContent, 'ON');
  assert.match(refs['[data-tmd-endurance]'].textContent, /∞ PD/);
  assert.ok(canvas.width > 0 && canvas.height > 0);

  ctrl.triggerTurn();
  assert.match(refs['[data-tmd-state-badge]'].textContent, /BANKED TURN/);
  ctrl.step(1500);
  assert.ok(Number.parseFloat(refs['[data-tmd-bank]'].textContent) > 0);
  ctrl.destroy();
});

test('DOM click and input events drive the controller state', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const ctrl = mountTravelModeDemo(container, { window: createFakeWindow(), autoStart: false });

  container.dispatch('input', { target: makeInputTarget('turbulence', 82) });
  assert.equal(ctrl.turbulence, 0.82);
  container.dispatch('input', { target: makeInputTarget('turbulence', 250) });
  assert.equal(ctrl.turbulence, 1);
  container.dispatch('input', { target: makeInputTarget('lux', 50) });
  approx(ctrl.lux, 100, 0.5);
  container.dispatch('input', { target: makeInputTarget('lux', 0) });
  assert.equal(ctrl.lux, 0.1);
  container.dispatch('input', { target: makeInputTarget('lux', 100) });
  assert.equal(ctrl.lux, 100000);

  container.dispatch('click', { target: makeClickTrigger({ 'data-tmd-action': 'set-vehicle', 'data-tmd-vehicle': 'HIGH_SPEED_TRAIN' }) });
  assert.equal(ctrl.vehicleId, 'HIGH_SPEED_TRAIN');
  container.dispatch('click', { target: makeClickTrigger({ 'data-tmd-action': 'bank-turn' }) });
  assert.equal(ctrl.getState().turn.active, true);
  container.dispatch('click', { target: makeClickTrigger({ 'data-tmd-action': 'set-lux', 'data-tmd-lux': '400' }) });
  assert.equal(ctrl.lux, 400);
  container.dispatch('click', { target: makeClickTrigger({ 'data-tmd-action': 'set-policy', 'data-tmd-policy': 'CINEMA_IMMERSION' }) });
  assert.equal(ctrl.policyId, 'CINEMA_IMMERSION');
  container.dispatch('click', { target: makeClickTrigger({ 'data-tmd-action': 'toggle-seat-power' }) });
  assert.equal(ctrl.getState().seatPowerWatts, 57);
  ctrl.destroy();
});

test('canvas keyboard shortcuts adjust turbulence, lux, turn and vehicle', () => {
  const doc = createMockDocument();
  const canvas = createMockCanvas(() => null);
  const container = createRichContainer(doc, { canvas });
  const ctrl = mountTravelModeDemo(container, { window: createFakeWindow(), autoStart: false });
  let prevented = 0;
  const press = (key) => canvas.runEvent('keydown', { key, preventDefault() { prevented += 1; }, stopPropagation() {} });

  press('ArrowUp');
  approx(ctrl.turbulence, 0.6, 1e-9);
  press('ArrowDown');
  approx(ctrl.turbulence, 0.55, 1e-9);
  const luxBefore = ctrl.lux;
  press('ArrowRight');
  assert.ok(ctrl.lux > luxBefore);
  press('ArrowLeft');
  press('t');
  assert.equal(ctrl.getState().turn.active, true);
  press('v');
  assert.equal(ctrl.vehicleId, 'HIGH_SPEED_TRAIN');
  press('x');
  assert.ok(prevented >= 6);
  ctrl.destroy();
});

test('destroy stops frames, removes listeners, clears markup and is idempotent', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const win = createFakeWindow();
  const ctrl = mountTravelModeDemo(container, { window: win });
  assert.equal(ctrl.running, true);
  assert.ok(container._listeners.get('click')?.length > 0);
  assert.equal(ctrl.destroy(), true);
  assert.equal(ctrl.destroy(), false);
  assert.equal(ctrl.destroyed, true);
  assert.equal(ctrl.running, false);
  assert.equal(container.innerHTML, '');
  assert.equal((container._listeners.get('click') || []).length, 0);
  assert.equal((container._listeners.get('input') || []).length, 0);
  assert.equal(ctrl.step(100), null);
  assert.equal(ctrl.setVehicle('CAR_PASSENGER'), null);
  assert.equal(ctrl.setTurbulence(0.2), null);
  assert.equal(ctrl.triggerTurn(), null);
  assert.equal(ctrl.setLux(200), null);
  assert.equal(ctrl.setPolicy('AR_WALKING_SAFE'), null);
  const snap = ctrl.getState();
  assert.equal(snap.destroyed, true);
  assert.equal(snap.running, false);
});

test('mounting twice on the same container destroys the previous instance', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const win = createFakeWindow();
  const first = mountTravelModeDemo(container, { window: win, autoStart: true });
  const firstRafCount = win._rafQueue.length;
  const second = mountTravelModeDemo(container, { window: win, autoStart: false });
  assert.equal(first.destroyed, true);
  assert.equal(second.destroyed, false);
  assert.equal(doc._headChildren.length, 1);
  assert.ok(win._rafQueue.length >= firstRafCount);
  second.destroy();
});

test('animation frame loop advances elapsed time and can stop/start', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const win = createFakeWindow();
  const ctrl = mountTravelModeDemo(container, { window: win, autoStart: true });
  assert.equal(ctrl.running, true);
  const frame = win._rafQueue[0];
  assert.equal(typeof frame, 'function');
  frame(16.67);
  frame(33.34);
  assert.ok(ctrl.getState().timeSec > 0);
  assert.equal(ctrl.stop(), true);
  const stoppedAt = ctrl.getState().timeSec;
  assert.equal(ctrl.stop(), false);
  assert.equal(ctrl.start(), true);
  assert.equal(ctrl.start(), true);
  ctrl.stop();
  assert.equal(ctrl.getState().timeSec, stoppedAt);
  ctrl.destroy();
});

test('resize updates canvas backing store and layout responds to window resize', () => {
  const doc = createMockDocument();
  const canvas = createMockCanvas(() => createMockCtx().ctx);
  const container = createRichContainer(doc, { canvas });
  const win = createFakeWindow();
  const ctrl = mountTravelModeDemo(container, { window: win, autoStart: false, devicePixelRatio: 2 });
  assert.equal(canvas.width, 1640);
  assert.equal(canvas.height, 720);
  canvas.getBoundingClientRect = () => ({ left: 0, top: 0, width: 600, height: 300 });
  for (const fn of win._listeners.get('resize') || []) fn();
  assert.equal(canvas.width, 1200);
  assert.equal(canvas.height, 600);
  assert.equal(ctrl.resize(), false);
  ctrl.destroy();
});

test('render() returns snapshot and canvas errors never break controls', () => {
  const doc = createMockDocument();
  const brokenCtx = new Proxy({}, {
    get(_t, prop) {
      if (prop === 'createLinearGradient') throw new Error('no gradients');
      return () => {};
    },
    set() { return true; },
  });
  const canvas = createMockCanvas(() => brokenCtx);
  const container = createRichContainer(doc, { canvas });
  const ctrl = mountTravelModeDemo(container, { window: createFakeWindow(), autoStart: false });
  const snap = ctrl.render();
  assert.equal(snap.vehicleId, 'AIRPLANE_CABIN');
  ctrl.setLux(1);
  ctrl.setVehicle('CAR_PASSENGER');
  assert.equal(ctrl.getState().vehicleId, 'CAR_PASSENGER');
  ctrl.destroy();
});

test('options configure initial vehicle, turbulence, lux, policy and endurance inputs', () => {
  const doc = createMockDocument();
  const ctrl = mountTravelModeDemo(createMockContainer(doc), {
    window: createFakeWindow(),
    autoStart: false,
    vehicleId: 'car-passenger',
    turbulence: 0.8,
    lux: 85000,
    policy: 'AR_WALKING_SAFE',
    flightHours: 7,
    refreshHz: 120,
    brightnessPct: 100,
    seatPowerWatts: 0,
  });
  const snap = ctrl.getState();
  assert.equal(snap.vehicleId, 'CAR_PASSENGER');
  assert.equal(snap.turbulence, 0.8);
  assert.equal(snap.lux, 85000);
  assert.equal(snap.policyId, 'AR_WALKING_SAFE');
  assert.equal(snap.dimming.dimmingLevel, 2);
  assert.equal(snap.dimming.oledNits, 1010);
  assert.equal(snap.endurance.flightHours, 7);
  assert.equal(snap.endurance.refreshHz, 120);
  assert.equal(snap.endurance.brightnessPct, 100);
  ctrl.destroy();
});
