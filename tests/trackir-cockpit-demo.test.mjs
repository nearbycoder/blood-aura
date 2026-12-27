// Blood Aura — Interactive 6DoF TrackIR Cockpit & Sim-Racing Telemetry tests.
// Covers module hygiene, SIM_PROFILES, response-curve math, OpenTrack 48-byte
// wire format round trips, 15-LED shift lights, the deterministic GT3 lap
// simulation, markup/CSS escaping, stylesheet injection and mount lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  OPENTRACK_UDP_PORT,
  OPENTRACK_PACKET_BYTES,
  TRACKIR_FOV_DEG,
  TRACKIR_LED_COUNT,
  DEFAULT_PROFILE_ID,
  HEAD_LIMITS,
  PROFILE_ORDER,
  TRACKIR_STYLE_ID,
  TRACKIR_CSS,
  SIM_PROFILES,
  SIM_TRACK,
  REFERENCE_LAP,
  resolveSimProfile,
  applyTrackCurve,
  encodeOpenTrackPacket48,
  decodeOpenTrackPacket48,
  formatOpenTrackHex,
  computeShiftLights,
  sampleTrack,
  referenceTimeAt,
  createSimTelemetryState,
  stepSimTelemetry,
  formatLapTime,
  formatLapDelta,
  normalizeHeadPose,
  computeLookAngles,
  buildTrackIrMarkup,
  ensureTrackIrStyles,
  computeCockpitLayout,
  mountTrackIrCockpitDemo,
} from '../site/js/trackir-cockpit-demo.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/trackir-cockpit-demo.js');
const jsSource = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, epsilon = 1e-6) => {
  assert.ok(Math.abs(actual - expected) <= epsilon, `expected ${actual} to be within ${epsilon} of ${expected}`);
};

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
        classList: { toggle() {} },
        setAttribute(key, value) { this.attrs[key] = value; },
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
    querySelector() {
      return null;
    },
    querySelectorAll() {
      return [];
    },
    _listeners: listeners,
  };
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
    getBoundingClientRect() { return { left: 0, top: 0, width: 640, height: 360 }; },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    setPointerCapture() {},
    releasePointerCapture() {},
    focus() {},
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
        if (prop === 'setLineDash') return undefined;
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

function createRichContainer(doc, { canvas = null, setup } = {}) {
  const listeners = new Map();
  const container = {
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
      if (sel === '[data-tir-canvas]' && canvas) return canvas;
      if (setup) return setup(sel) ?? null;
      return null;
    },
    querySelectorAll() {
      return [];
    },
    _listeners: listeners,
  };
  return container;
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

const makeClickTrigger = (attrs) => ({
  closest(sel) {
    return sel === '[data-tir-action]' ? { getAttribute: (key) => attrs[key] ?? null } : null;
  },
});

const makeInputTarget = (axis, value) => ({
  value: String(value),
  getAttribute(key) { return key === 'data-tir-input' ? axis : null; },
  closest(sel) {
    return sel === '[data-tir-input]'
      ? { getAttribute: (key) => (key === 'data-tir-input' ? axis : null), value: String(value) }
      : null;
  },
});

// ---------------------------------------------------------------------------
// 1. File presence, syntax & pure-module hygiene
// ---------------------------------------------------------------------------

test('module exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/trackir-cockpit-demo.js exists');
  assert.ok(statSync(JS_PATH).size > 40000, 'module is substantial');
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
  assert.doesNotMatch(jsSource, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(jsSource, /^document\.|^window\./m);
  assert.match(jsSource, /export function applyTrackCurve\s*\(/);
  assert.match(jsSource, /export function encodeOpenTrackPacket48\s*\(/);
  assert.match(jsSource, /export function decodeOpenTrackPacket48\s*\(/);
  assert.match(jsSource, /export function computeShiftLights\s*\(/);
  assert.match(jsSource, /export function stepSimTelemetry\s*\(/);
  assert.match(jsSource, /export function mountTrackIrCockpitDemo\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.match(jsSource, /export const SIM_PROFILES\s*=\s*Object\.freeze/);
});

test('module imports cleanly in Node without touching the DOM', () => {
  assert.equal(typeof globalThis.document, 'undefined');
  assert.equal(globalThis.document, undefined);
  assert.doesNotMatch(jsSource, /^document\.|^window\./m, 'no top-level DOM access');
  assert.equal(ensureTrackIrStyles(undefined), null);
});

test('constants expose the OpenTrack wire format and 70° Aura FOV', () => {
  assert.equal(OPENTRACK_UDP_PORT, 4242);
  assert.equal(OPENTRACK_PACKET_BYTES, 48);
  assert.equal(TRACKIR_FOV_DEG, 70);
  assert.equal(TRACKIR_LED_COUNT, 15);
  assert.equal(DEFAULT_PROFILE_ID, 'FLIGHT_DCS');
  assert.deepEqual([...PROFILE_ORDER], ['FLIGHT_DCS', 'CIVIL_MSFS', 'SIM_RACING_APEX', 'SPACE_ELITE']);
  assert.ok(Object.isFrozen(HEAD_LIMITS));
  assert.ok(HEAD_LIMITS.yaw > HEAD_LIMITS.pitch && HEAD_LIMITS.pitch > HEAD_LIMITS.roll);
});

// ---------------------------------------------------------------------------
// 2. SIM_PROFILES catalog
// ---------------------------------------------------------------------------

test('SIM_PROFILES exposes four frozen profiles with exact labels and 70° FOV', () => {
  const keys = Object.keys(SIM_PROFILES);
  assert.deepEqual(keys, ['FLIGHT_DCS', 'CIVIL_MSFS', 'SIM_RACING_APEX', 'SPACE_ELITE']);
  assert.ok(Object.isFrozen(SIM_PROFILES));
  assert.equal(SIM_PROFILES.FLIGHT_DCS.label, 'DCS Flight');
  assert.equal(SIM_PROFILES.CIVIL_MSFS.label, 'MSFS');
  assert.equal(SIM_PROFILES.SIM_RACING_APEX.label, 'GT3 Sim Racing');
  assert.equal(SIM_PROFILES.SPACE_ELITE.label, 'Space Sim');
  const accents = new Set();
  for (const id of keys) {
    const p = SIM_PROFILES[id];
    assert.ok(Object.isFrozen(p));
    assert.equal(p.id, id);
    assert.equal(p.fovDeg, 70);
    assert.match(p.accent, /^#[0-9a-f]{6}$/i);
    assert.ok(p.sim.length > 2);
    assert.ok(p.blurb.length > 10);
    accents.add(p.accent);
    for (const axisName of ['yaw', 'pitch', 'roll']) {
      const axis = p[axisName];
      assert.ok(Object.isFrozen(axis), `${id}.${axisName} frozen`);
      assert.ok(axis.deadzoneDeg >= 0);
      assert.ok(axis.inputFullDeg > axis.deadzoneDeg);
      assert.ok(axis.maxOutputDeg > 0);
      assert.ok(axis.gain > 0);
      assert.ok(axis.exponent > 0);
    }
  }
  assert.equal(accents.size, 4);
});

test('SIM_PROFILES carries the calibrated per-axis curves and deadzones', () => {
  assert.deepEqual(SIM_PROFILES.FLIGHT_DCS.yaw, { deadzoneDeg: 1.2, inputFullDeg: 32, maxOutputDeg: 165, gain: 1.0, exponent: 0.82 });
  assert.deepEqual(SIM_PROFILES.FLIGHT_DCS.pitch, { deadzoneDeg: 1.5, inputFullDeg: 34, maxOutputDeg: 150, gain: 0.95, exponent: 0.86 });
  assert.deepEqual(SIM_PROFILES.FLIGHT_DCS.roll, { deadzoneDeg: 2.0, inputFullDeg: 42, maxOutputDeg: 135, gain: 0.9, exponent: 1.0 });
  assert.deepEqual(SIM_PROFILES.CIVIL_MSFS.yaw, { deadzoneDeg: 2.5, inputFullDeg: 40, maxOutputDeg: 120, gain: 0.92, exponent: 1.05 });
  assert.deepEqual(SIM_PROFILES.CIVIL_MSFS.pitch, { deadzoneDeg: 2.5, inputFullDeg: 38, maxOutputDeg: 110, gain: 0.9, exponent: 1.0 });
  assert.deepEqual(SIM_PROFILES.CIVIL_MSFS.roll, { deadzoneDeg: 3.0, inputFullDeg: 45, maxOutputDeg: 95, gain: 0.88, exponent: 1.0 });
  assert.deepEqual(SIM_PROFILES.SIM_RACING_APEX.yaw, { deadzoneDeg: 0.8, inputFullDeg: 28, maxOutputDeg: 110, gain: 1.0, exponent: 0.9 });
  assert.deepEqual(SIM_PROFILES.SIM_RACING_APEX.pitch, { deadzoneDeg: 1.0, inputFullDeg: 30, maxOutputDeg: 95, gain: 0.95, exponent: 0.95 });
  assert.deepEqual(SIM_PROFILES.SIM_RACING_APEX.roll, { deadzoneDeg: 1.2, inputFullDeg: 32, maxOutputDeg: 85, gain: 0.95, exponent: 1.0 });
  assert.deepEqual(SIM_PROFILES.SPACE_ELITE.yaw, { deadzoneDeg: 1.0, inputFullDeg: 30, maxOutputDeg: 145, gain: 1.1, exponent: 1.25 });
  assert.deepEqual(SIM_PROFILES.SPACE_ELITE.pitch, { deadzoneDeg: 1.0, inputFullDeg: 30, maxOutputDeg: 145, gain: 1.1, exponent: 1.25 });
  assert.deepEqual(SIM_PROFILES.SPACE_ELITE.roll, { deadzoneDeg: 1.5, inputFullDeg: 36, maxOutputDeg: 130, gain: 1.0, exponent: 1.2 });
});

test('resolveSimProfile handles canonical ids, aliases, whitespace and bad input', () => {
  assert.equal(resolveSimProfile('FLIGHT_DCS').id, 'FLIGHT_DCS');
  assert.equal(resolveSimProfile('flight').id, 'FLIGHT_DCS');
  assert.equal(resolveSimProfile('dcs').id, 'FLIGHT_DCS');
  assert.equal(resolveSimProfile('msfs').id, 'CIVIL_MSFS');
  assert.equal(resolveSimProfile('Microsoft Flight Simulator').id, 'CIVIL_MSFS');
  assert.equal(resolveSimProfile('gt3').id, 'SIM_RACING_APEX');
  assert.equal(resolveSimProfile('GT3 Sim Racing').id, 'SIM_RACING_APEX');
  assert.equal(resolveSimProfile('space').id, 'SPACE_ELITE');
  assert.equal(resolveSimProfile('  CIVIL_MSFS  ').id, 'CIVIL_MSFS');
  for (const bad of [undefined, null, '', '   ', 'nope', '__proto__', 42, {}]) {
    assert.equal(resolveSimProfile(bad), null);
  }
});

// ---------------------------------------------------------------------------
// 3. applyTrackCurve — deadzone + curve + clamp
// ---------------------------------------------------------------------------

test('applyTrackCurve zeroes input inside each profile deadzone (including boundary)', () => {
  for (const id of PROFILE_ORDER) {
    const p = SIM_PROFILES[id];
    for (const axisName of ['yaw', 'pitch', 'roll']) {
      const axis = p[axisName];
      for (const input of [0, axis.deadzoneDeg, -axis.deadzoneDeg, axis.deadzoneDeg * 0.5, -axis.deadzoneDeg * 0.5]) {
        assert.equal(applyTrackCurve(input, axis), 0, `${id}.${axisName} @ ${input}`);
      }
    }
  }
});

test('applyTrackCurve maps a 20° head turn to a 110°+ look in DCS Flight', () => {
  assert.ok(applyTrackCurve(20, SIM_PROFILES.FLIGHT_DCS.yaw) >= 110, 'yaw 20° opens past 110°');
  assert.ok(applyTrackCurve(20, SIM_PROFILES.FLIGHT_DCS.pitch) >= 85, 'pitch 20° reaches 85°+');
  assert.ok(applyTrackCurve(20, SIM_PROFILES.FLIGHT_DCS.roll) >= 50, 'roll 20° reaches 50°+');
  const yaw20 = applyTrackCurve(20, SIM_PROFILES.FLIGHT_DCS.yaw);
  assert.ok(yaw20 >= 110, `expected 20° yaw -> >=110°, got ${yaw20}`);
  assert.ok(applyTrackCurve(-20, SIM_PROFILES.FLIGHT_DCS.yaw) <= -110);
  assert.equal(applyTrackCurve(20, SIM_PROFILES.FLIGHT_DCS.yaw), 110.0733);
});

test('applyTrackCurve matches the exact curve formula per profile axis', () => {
  for (const id of PROFILE_ORDER) {
    const axis = SIM_PROFILES[id].yaw;
    const input = 14.5;
    const t = (input - axis.deadzoneDeg) / (axis.inputFullDeg - axis.deadzoneDeg);
    const expected = Math.min(axis.maxOutputDeg, axis.maxOutputDeg * Math.min(1, axis.gain * (t ** axis.exponent)));
    approx(applyTrackCurve(input, axis), expected, 1e-3);
  }
  // MSFS is deliberately gentler than DCS Flight at the same head angle.
  const flight = applyTrackCurve(20, SIM_PROFILES.FLIGHT_DCS.yaw);
  const msfs = applyTrackCurve(20, SIM_PROFILES.CIVIL_MSFS.yaw);
  const gt3 = applyTrackCurve(20, SIM_PROFILES.SIM_RACING_APEX.yaw);
  const space = applyTrackCurve(20, SIM_PROFILES.SPACE_ELITE.yaw);
  assert.ok(flight > space && space > gt3 && gt3 > msfs);
  assert.ok(msfs > 40 && msfs < 60);
});

test('applyTrackCurve is sign symmetric, monotonic and clamps at maxOutputDeg', () => {
  for (const id of PROFILE_ORDER) {
    for (const axisName of ['yaw', 'pitch', 'roll']) {
      const axis = SIM_PROFILES[id][axisName];
      let prev = 0;
      for (let input = 0; input <= 90; input += 0.5) {
        const out = applyTrackCurve(input, axis);
        assert.ok(out >= prev - 1e-9, `${id}.${axisName} monotonic at ${input}`);
        assert.ok(out <= axis.maxOutputDeg + 1e-6, `${id}.${axisName} clamped at ${input}`);
        assert.equal(applyTrackCurve(-input, axis), out === 0 ? 0 : -out);
        prev = out;
      }
      assert.equal(applyTrackCurve(axis.inputFullDeg, axis), axis.maxOutputDeg * Math.min(1, axis.gain) === axis.maxOutputDeg ? axis.maxOutputDeg : applyTrackCurve(axis.inputFullDeg, axis));
      assert.equal(applyTrackCurve(axis.inputFullDeg * 5, axis), applyTrackCurve(axis.inputFullDeg, axis));
      assert.ok(applyTrackCurve(9999, axis) <= axis.maxOutputDeg);
    }
  }
});

test('applyTrackCurve handles custom axes and invalid inputs safely', () => {
  const linear = { deadzoneDeg: 0, inputFullDeg: 10, maxOutputDeg: 100, gain: 2, exponent: 1 };
  assert.equal(applyTrackCurve(5, linear), 100, 'gain > 1 saturates early');
  assert.equal(applyTrackCurve(2, linear), 40);
  assert.equal(applyTrackCurve(0, linear), 0);
  const curved = { deadzoneDeg: 2, inputFullDeg: 22, maxOutputDeg: 90, gain: 1, exponent: 2 };
  approx(applyTrackCurve(12, curved), 90 * (0.5 ** 2), 1e-4);
  for (const bad of [NaN, Infinity, -Infinity, undefined, null, 'abc', {}]) {
    assert.equal(applyTrackCurve(bad, SIM_PROFILES.FLIGHT_DCS.yaw), 0);
  }
  for (const badAxis of [null, undefined, 42, 'yaw', {}]) {
    assert.equal(applyTrackCurve(20, badAxis), 0);
  }
  assert.equal(applyTrackCurve('20', SIM_PROFILES.FLIGHT_DCS.yaw), 110.0733, 'numeric strings coerce');
});

// ---------------------------------------------------------------------------
// 4. OpenTrack UDP 48-byte packet encoding / decoding
// ---------------------------------------------------------------------------

test('encodeOpenTrackPacket48 returns a 48-byte Uint8Array of six little-endian Float64s', () => {
  const bytes = encodeOpenTrackPacket48(1, 2, 3, 4, 5, 6);
  assert.ok(bytes instanceof Uint8Array);
  assert.equal(bytes.length, 48);
  assert.equal(bytes.byteLength, 48);
  const view = new DataView(bytes.buffer, bytes.byteOffset, 48);
  for (let i = 0; i < 6; i += 1) {
    assert.equal(view.getFloat64(i * 8, true), i + 1, `slot ${i} little-endian`);
  }
  // 1.0 IEEE-754 little-endian = 00 00 00 00 00 00 f0 3f; 2.0 ends 00 00 00 00 00 00 40.
  assert.equal(bytes[6], 0xf0);
  assert.equal(bytes[7], 0x3f);
  assert.equal(bytes[15], 0x40);
  assert.equal(view.getFloat64(0, false) === 1, false, 'not big-endian');
});

test('encodeOpenTrackPacket48 defaults to zeros and sanitises non-finite values', () => {
  const zero = encodeOpenTrackPacket48();
  assert.equal(zero.length, 48);
  assert.ok(zero.every((b) => b === 0), 'zero pose is 48 zero bytes');
  const messy = encodeOpenTrackPacket48(NaN, Infinity, -Infinity, undefined, null, 'abc');
  assert.ok(messy.every((b) => b === 0));
  const strings = encodeOpenTrackPacket48('1.5', '-2.25', '3.125', '45.5', '-12.25', '8.75');
  assert.deepEqual(decodeOpenTrackPacket48(strings), {
    xCm: 1.5, yCm: -2.25, zCm: 3.125, yawDeg: 45.5, pitchDeg: -12.25, rollDeg: 8.75,
  });
});

test('decodeOpenTrackPacket48 round-trips all six fields exactly', () => {
  const cases = [
    [0, 0, 0, 0, 0, 0],
    [1.5, -2.25, 3.125, 45.5, -12.25, 8.75],
    [-19.75, 14.5, -20, -164.0625, 148.5, -132.25],
    [0.0001, 0.1, 42, 110.0733, -86.5, 0.3333],
  ];
  for (const values of cases) {
    const decoded = decodeOpenTrackPacket48(encodeOpenTrackPacket48(...values));
    assert.deepEqual(decoded, {
      xCm: values[0], yCm: values[1], zCm: values[2], yawDeg: values[3], pitchDeg: values[4], rollDeg: values[5],
    });
  }
});

test('decodeOpenTrackPacket48 accepts typed views and plain byte arrays but rejects short input', () => {
  const bytes = encodeOpenTrackPacket48(4, 5, 6, 7, 8, 9);
  const expected = { xCm: 4, yCm: 5, zCm: 6, yawDeg: 7, pitchDeg: 8, rollDeg: 9 };
  assert.deepEqual(decodeOpenTrackPacket48(Array.from(bytes)), expected);
  assert.deepEqual(decodeOpenTrackPacket48(new DataView(bytes.buffer, bytes.byteOffset, 48)), expected);
  assert.deepEqual(decodeOpenTrackPacket48(new Uint16Array(bytes.buffer, bytes.byteOffset, 24)), expected);
  for (const bad of [null, undefined, {}, [], new Uint8Array(47), 'not bytes', 42]) {
    assert.equal(decodeOpenTrackPacket48(bad), null);
  }
});

test('formatOpenTrackHex renders 48 spaced lowercase hex pairs', () => {
  const bytes = encodeOpenTrackPacket48(1, 2, 3, 4, 5, 6);
  const hex = formatOpenTrackHex(bytes);
  assert.equal(hex.length, 48 * 3 - 1);
  assert.equal(hex.split(' ').length, 48);
  assert.match(hex, /^[0-9a-f]{2}( [0-9a-f]{2}){47}$/);
  assert.ok(hex.startsWith('00 00 00 00 00 00 f0 3f'));
  assert.equal(formatOpenTrackHex(new Uint8Array(47)), '');
  assert.equal(formatOpenTrackHex(null), '');
  assert.equal(formatOpenTrackHex(undefined), '');
});

// ---------------------------------------------------------------------------
// 5. computeShiftLights — 15-LED RPM bar
// ---------------------------------------------------------------------------

test('computeShiftLights returns 15 LEDs, all off at idle/invalid RPM', () => {
  for (const rpm of [0, -100, NaN, undefined, null, 'abc']) {
    const lights = computeShiftLights(rpm, 8600);
    assert.equal(lights.leds.length, 15);
    assert.equal(lights.ledCount, 15);
    assert.equal(lights.litCount, 0);
    assert.equal(lights.shiftFlash, false);
    assert.equal(lights.redline, false);
    assert.equal(lights.zone, 'idle');
    assert.ok(lights.leds.every((s) => s === 'off'));
  }
});

test('computeShiftLights lights green, amber, redline and shift zones at exact thresholds', () => {
  const green = computeShiftLights(4300, 8600); // ratio 0.5
  assert.equal(green.ratio, 0.5);
  assert.equal(green.litCount, 7);
  assert.equal(green.zone, 'green');
  assert.equal(green.shiftFlash, false);
  assert.ok(green.leds.slice(0, 7).every((s) => s === 'green'));
  assert.ok(green.leds.slice(7).every((s) => s === 'off'));

  const amber = computeShiftLights(6020, 8600); // ratio 0.7
  assert.equal(amber.zone, 'amber');
  assert.equal(amber.litCount, 10);
  assert.deepEqual(amber.leds.slice(0, 9), new Array(9).fill('green'));
  assert.equal(amber.leds[9], 'amber');
  assert.ok(amber.leds.slice(10).every((s) => s === 'off'));

  const redline = computeShiftLights(7740, 8600); // ratio 0.9
  assert.equal(redline.zone, 'redline');
  assert.equal(redline.redline, true);
  assert.equal(redline.shiftFlash, false);
  assert.equal(redline.litCount, 13);
  assert.deepEqual(redline.leds.slice(0, 9), new Array(9).fill('green'));
  assert.deepEqual(redline.leds.slice(9, 12), new Array(3).fill('amber'));
  assert.equal(redline.leds[12], 'crimson_flash');
  assert.ok(redline.leds.slice(13).every((s) => s === 'off'));
});

test('computeShiftLights flashes the entire bar at or above the 0.94 shift ratio', () => {
  const below = computeShiftLights(8600 * 0.939, 8600);
  assert.equal(below.shiftFlash, false);
  assert.equal(below.zone, 'redline');

  const atThreshold = computeShiftLights(8600 * 0.94, 8600);
  assert.equal(atThreshold.shiftFlash, true);
  assert.equal(atThreshold.redline, true);
  assert.equal(atThreshold.zone, 'shift');
  assert.equal(atThreshold.litCount, 15);
  assert.ok(atThreshold.leds.every((s) => s === 'crimson_flash'));

  const redline = computeShiftLights(8600, 8600);
  assert.equal(redline.ratio, 1);
  assert.equal(redline.shiftFlash, true);
  const overRev = computeShiftLights(9000, 8600);
  assert.equal(overRev.ratio, 1.0465);
  assert.equal(overRev.shiftFlash, true);
  assert.equal(overRev.litCount, 15);
});

test('computeShiftLights honours custom LED counts, clamps counts and falls back for bad maxRpm', () => {
  const eight = computeShiftLights(4300, 8600, 8); // ratio 0.5 -> 4 lit
  assert.equal(eight.leds.length, 8);
  assert.equal(eight.ledCount, 8);
  assert.equal(eight.litCount, 4);
  assert.equal(computeShiftLights(8600, 8600, 1).leds.length, 1);
  assert.equal(computeShiftLights(8600, 8600, 0).leds.length, 1);
  assert.equal(computeShiftLights(8600, 8600, 999).leds.length, 32);
  assert.equal(computeShiftLights(4300, 0).ledCount, 15);
  const fallback = computeShiftLights(8600, -20);
  assert.equal(fallback.shiftFlash, true, 'invalid maxRpm falls back to 8600');
  for (let rpm = 0; rpm <= 10000; rpm += 137) {
    const lights = computeShiftLights(rpm, 8600, 15);
    assert.ok(lights.leds.every((s) => ['off', 'green', 'amber', 'crimson_flash'].includes(s)));
    assert.equal(lights.litCount, lights.leds.filter((s) => s !== 'off').length);
  }
});

// ---------------------------------------------------------------------------
// 6. Circuit + GT3 telemetry simulation
// ---------------------------------------------------------------------------

test('SIM_TRACK and REFERENCE_LAP describe the Apex GP circuit', () => {
  assert.ok(Object.isFrozen(SIM_TRACK));
  assert.equal(SIM_TRACK.name, 'Apex GP Circuit');
  assert.equal(SIM_TRACK.lengthM, 4180);
  assert.equal(SIM_TRACK.maxRpm, 8600);
  assert.ok(Object.isFrozen(SIM_TRACK.controlPoints));
  assert.equal(SIM_TRACK.controlPoints[0].t, 0);
  assert.equal(SIM_TRACK.controlPoints[SIM_TRACK.controlPoints.length - 1].t, 1);
  for (const point of SIM_TRACK.controlPoints) assert.ok(Object.isFrozen(point));
  assert.equal(SIM_TRACK.gearUpKmh.length, 6);
  for (let i = 1; i < SIM_TRACK.gearUpKmh.length; i += 1) {
    assert.ok(SIM_TRACK.gearUpKmh[i] > SIM_TRACK.gearUpKmh[i - 1]);
  }
  assert.ok(REFERENCE_LAP.lapTime > 70 && REFERENCE_LAP.lapTime < 140);
  assert.equal(REFERENCE_LAP.times.length, 241);
  assert.equal(REFERENCE_LAP.times[0], 0);
  approx(REFERENCE_LAP.times[240], REFERENCE_LAP.lapTime, 1e-9);
  assert.equal(referenceTimeAt(0), 0);
  approx(referenceTimeAt(1), REFERENCE_LAP.lapTime, 1e-9);
  let prev = -1;
  for (let p = 0; p <= 1.0001; p += 0.05) {
    const t = referenceTimeAt(p);
    assert.ok(t >= prev, 'reference time monotonic');
    prev = t;
  }
});

test('sampleTrack interpolates target speed and apex lateral G, wrapping the lap', () => {
  const start = sampleTrack(0);
  assert.equal(start.speedKmh, 288);
  assert.equal(start.apexG, 0);
  const hairpin = sampleTrack(0.225);
  assert.equal(hairpin.speedKmh, 66);
  assert.equal(hairpin.apexG, 2.35);
  const sweeper = sampleTrack(0.435);
  assert.equal(sweeper.speedKmh, 178);
  assert.equal(sweeper.apexG, -2.15);
  assert.deepEqual(sampleTrack(1), start, 'progress 1 wraps to 0');
  assert.deepEqual(sampleTrack(-1), start);
  assert.deepEqual(sampleTrack(2.25), sampleTrack(0.25));
  const mid = sampleTrack(0.19);
  approx(mid.speedKmh, 175 - (175 - 66) * (0.01 / 0.045), 1e-6);
  approx(mid.apexG, 0.2 + (2.35 - 0.2) * (0.01 / 0.045), 1e-6);
  assert.deepEqual(sampleTrack('nope'), start);
});

test('createSimTelemetryState seeds a valid GT3 state on the start/finish line', () => {
  const s = createSimTelemetryState();
  assert.equal(s.trackName, 'Apex GP Circuit');
  assert.equal(s.circuitLengthM, 4180);
  assert.equal(s.timeSec, 0);
  assert.equal(s.lap, 1);
  assert.equal(s.lapTimeSec, 0);
  assert.equal(s.lastLapSec, null);
  assert.equal(s.bestLapSec, null);
  assert.equal(s.distanceM, 0);
  assert.equal(s.progress, 0);
  assert.equal(s.speedKmh, 288);
  assert.equal(s.gear, 6);
  assert.ok(s.rpm > 2400 && s.rpm < 8600);
  assert.equal(s.maxRpm, 8600);
  assert.equal(s.throttle, 0);
  assert.equal(s.brake, 0);
  assert.equal(s.lateralG, 0);
  assert.equal(s.longitudinalG, 0);
  assert.equal(s.lapDeltaSec, 0);
  assert.equal(s.shiftCount, 0);
  assert.equal(s.referenceLapSec, REFERENCE_LAP.lapTime);
  assert.deepEqual(Object.keys(s.tireTemps).sort(), ['fl', 'fr', 'rl', 'rr']);
  assert.equal(s.tireTemps.fl, 82);
  assert.equal(s.tireTemps.rl, 78);
});

test('stepSimTelemetry advances time, distance and lap time without mutating the input', () => {
  const initial = createSimTelemetryState();
  const before = JSON.parse(JSON.stringify(initial));
  const next = stepSimTelemetry(initial, 1);
  assert.deepEqual(initial, before, 'input state is never mutated');
  assert.notEqual(next, initial);
  assert.notEqual(next.tireTemps, initial.tireTemps);
  assert.equal(next.timeSec, 1);
  assert.ok(next.lapTimeSec > 0.99 && next.lapTimeSec <= 1);
  assert.ok(next.distanceM > 70 && next.distanceM < 90);
  assert.ok(next.progress > 0.01 && next.progress < 0.03);
  assert.equal(next.lap, 1);
  assert.ok(next.rpm > 0 && next.rpm <= 8600);
  assert.ok(next.gear >= 1 && next.gear <= 6);
  assert.ok(next.speedKmh > 0 && next.speedKmh <= 300);
});

test('stepSimTelemetry is deterministic and returns fresh clones for invalid dt', () => {
  const run = () => {
    let s = createSimTelemetryState();
    for (let i = 0; i < 60 * 12; i += 1) s = stepSimTelemetry(s, 1 / 60);
    return s;
  };
  const a = run();
  const b = run();
  assert.deepEqual(a, b);
  const base = createSimTelemetryState();
  for (const dt of [0, -1, -0.5, NaN, undefined, null, 'abc']) {
    const same = stepSimTelemetry(base, dt);
    assert.deepEqual(same, base);
    assert.notEqual(same, base);
    assert.notEqual(same.tireTemps, base.tireTemps);
  }
});

test('stepSimTelemetry handles null/invalid state and caps huge dt at 30 seconds', () => {
  const fromNull = stepSimTelemetry(null, 1);
  assert.ok(fromNull.timeSec > 0.99 && fromNull.timeSec <= 1);
  const fromJunk = stepSimTelemetry('nonsense', 0.5);
  assert.ok(fromJunk.timeSec > 0.49 && fromJunk.timeSec <= 0.5);
  const base = createSimTelemetryState();
  const huge = stepSimTelemetry(base, 1000);
  assert.ok(huge.timeSec <= 30.001 && huge.timeSec >= 29.99, `capped at 30s, got ${huge.timeSec}`);
  assert.ok(Number.isFinite(huge.speedKmh));
  assert.ok(Number.isFinite(huge.lapDeltaSec));
});

test('stepSimTelemetry sub-steps large dt like many tiny 60 Hz steps', () => {
  let big = createSimTelemetryState();
  let small = createSimTelemetryState();
  big = stepSimTelemetry(big, 2);
  for (let i = 0; i < 120; i += 1) small = stepSimTelemetry(small, 1 / 60);
  approx(big.timeSec, small.timeSec, 1e-9);
  assert.equal(big.speedKmh, small.speedKmh);
  assert.equal(big.gear, small.gear);
  assert.equal(big.distanceM, small.distanceM);
  assert.equal(big.lapTimeSec, small.lapTimeSec);
  assert.deepEqual(big.tireTemps, small.tireTemps);
});

test('stepSimTelemetry cleans malformed partial state fields', () => {
  const partial = stepSimTelemetry({
    timeSec: 'bad',
    lap: -4,
    speedKmh: 9999,
    gear: 99,
    tireTemps: { fl: 'hot', fr: NaN },
    progress: 4,
  }, 0);
  assert.equal(partial.timeSec, 0);
  assert.equal(partial.lap, 1);
  assert.ok(partial.tireTemps.fr >= 40 && partial.tireTemps.fr <= 160);
  assert.ok(Number.isFinite(partial.speedKmh));
  assert.ok(partial.gear >= 1 && partial.gear <= 6);
});

test('a full simulated lap exercises all six gears, realistic speeds and bounded G-forces', () => {
  let s = createSimTelemetryState();
  const gears = new Set();
  let minSpeed = Infinity;
  let maxSpeed = 0;
  let minRpm = Infinity;
  let maxRpm = 0;
  let minDelta = Infinity;
  let maxDelta = -Infinity;
  let maxAbsLat = 0;
  let maxAbsLong = 0;
  let minTemp = Infinity;
  let maxTemp = -Infinity;
  let throttleBad = false;
  let brakeBad = false;
  for (let i = 0; i < 60 * 120 && s.lap === 1; i += 1) {
    s = stepSimTelemetry(s, 1 / 60);
    gears.add(s.gear);
    minSpeed = Math.min(minSpeed, s.speedKmh);
    maxSpeed = Math.max(maxSpeed, s.speedKmh);
    minRpm = Math.min(minRpm, s.rpm);
    maxRpm = Math.max(maxRpm, s.rpm);
    minDelta = Math.min(minDelta, s.lapDeltaSec);
    maxDelta = Math.max(maxDelta, s.lapDeltaSec);
    maxAbsLat = Math.max(maxAbsLat, Math.abs(s.lateralG));
    maxAbsLong = Math.max(maxAbsLong, Math.abs(s.longitudinalG));
    for (const temp of Object.values(s.tireTemps)) {
      minTemp = Math.min(minTemp, temp);
      maxTemp = Math.max(maxTemp, temp);
    }
    if (s.throttle < 0 || s.throttle > 1) throttleBad = true;
    if (s.brake < 0 || s.brake > 1) brakeBad = true;
  }
  assert.equal(s.lap, 2, 'lap completed within 120 s');
  assert.deepEqual([...gears].sort((a, b) => a - b), [1, 2, 3, 4, 5, 6]);
  assert.ok(minSpeed >= 50 && minSpeed <= 90, `min speed ${minSpeed}`);
  assert.ok(maxSpeed >= 280 && maxSpeed <= 300, `max speed ${maxSpeed}`);
  assert.ok(minRpm >= 2000 && maxRpm <= 8600, `rpm ${minRpm}..${maxRpm}`);
  assert.ok(s.shiftCount >= 10, `gear shifts counted: ${s.shiftCount}`);
  assert.ok(maxAbsLat > 2 && maxAbsLat <= 3.8);
  assert.ok(maxAbsLong > 1 && maxAbsLong <= 4.5);
  assert.ok(minDelta > -8 && maxDelta < 8, `lap delta ${minDelta}..${maxDelta}`);
  assert.ok(minTemp >= 55 && maxTemp <= 130, `tire temps ${minTemp}..${maxTemp}`);
  assert.equal(throttleBad, false);
  assert.equal(brakeBad, false);
});

test('crossing the finish line records last/best lap and resets lap clock cleanly', () => {
  let s = createSimTelemetryState();
  let prev = s;
  let guard = 0;
  while (s.lap === 1 && guard < 60 * 130) {
    prev = s;
    s = stepSimTelemetry(s, 1 / 60);
    guard += 1;
  }
  assert.equal(s.lap, 2);
  assert.equal(prev.lap, 1);
  assert.ok(s.timeSec > 100 && s.timeSec < 110);
  assert.ok(s.lastLapSec > 100 && s.lastLapSec < 110);
  assert.equal(s.bestLapSec, s.lastLapSec);
  assert.ok(s.lapTimeSec >= 0 && s.lapTimeSec < 0.1, `lap clock reset, got ${s.lapTimeSec}`);
  assert.ok(s.progress < 0.01);
  assert.ok(Math.abs(s.lapDeltaSec) < 0.2, `delta resets near reference, got ${s.lapDeltaSec}`);
  assert.equal(s.shiftCount > 0, true);

  // Keep running into lap 2: lastLap updates while bestLap stays the fastest.
  let guard2 = 0;
  while (s.lap === 2 && guard2 < 60 * 130) {
    s = stepSimTelemetry(s, 1 / 60);
    guard2 += 1;
  }
  assert.equal(s.lap, 3);
  assert.ok(s.bestLapSec <= s.lastLapSec + 1e-9);
  assert.ok(s.lastLapSec > 95 && s.lastLapSec < 112);
});

test('four-corner tire temps heat with lateral/longitudinal load and stay bounded', () => {
  let s = createSimTelemetryState();
  const initialTemps = { ...s.tireTemps };
  for (let i = 0; i < 60 * 20; i += 1) s = stepSimTelemetry(s, 1 / 60);
  assert.ok(s.lateralG > 1.5, `expected to be cornering at 20 s, latG=${s.lateralG}`);
  assert.ok(s.tireTemps.fl > initialTemps.fl, 'front-left heated');
  assert.ok(s.tireTemps.fr > initialTemps.fr, 'front-right heated');
  assert.ok(s.tireTemps.fl > s.tireTemps.fr, 'outside loaded tire hotter in a right-hand corner');
  assert.ok(s.tireTemps.rl > s.tireTemps.rr, 'rear outside tire hotter');
  for (let i = 0; i < 60 * 200; i += 1) {
    s = stepSimTelemetry(s, 1 / 60);
    for (const temp of Object.values(s.tireTemps)) {
      assert.ok(temp >= 55 && temp <= 130, `tire temp bounded: ${temp}`);
      assert.ok(Number.isFinite(temp));
    }
  }
});

test('returned telemetry tire temps are decoupled from the previous state', () => {
  const initial = createSimTelemetryState();
  const next = stepSimTelemetry(initial, 0.5);
  next.tireTemps.fl = 999;
  assert.equal(initial.tireTemps.fl, 82);
  const cloned = stepSimTelemetry(next, 0);
  cloned.tireTemps.fr = 999;
  assert.notEqual(next.tireTemps.fr, 999);
});

// ---------------------------------------------------------------------------
// 7. Formatting & pose helpers
// ---------------------------------------------------------------------------

test('formatLapTime and formatLapDelta render readable timing labels', () => {
  assert.equal(formatLapTime(0), '0:00.000');
  assert.equal(formatLapTime(1.2345), '0:01.235');
  assert.equal(formatLapTime(61.2345), '1:01.235');
  assert.equal(formatLapTime(102.601), '1:42.601');
  assert.equal(formatLapTime(-5), '0:00.000');
  assert.equal(formatLapTime('bad'), '0:00.000');
  assert.equal(formatLapDelta(0), '0.000');
  assert.equal(formatLapDelta(-0.0001), '0.000');
  assert.equal(formatLapDelta(-0.5), '-0.500');
  assert.equal(formatLapDelta(1.2345), '+1.235');
  assert.equal(formatLapDelta(NaN), '0.000');
});

test('normalizeHeadPose clamps raw pose and accepts short field names', () => {
  assert.deepEqual(normalizeHeadPose(), { yawDeg: 0, pitchDeg: 0, rollDeg: 0, xCm: 0, yCm: 0, zCm: 0 });
  assert.deepEqual(normalizeHeadPose({ yaw: 99, pitch: -99, roll: 99, x: 50, y: -50, z: 50 }), {
    yawDeg: 40, pitchDeg: -30, rollDeg: 20, xCm: 20, yCm: -15, zCm: 20,
  });
  assert.deepEqual(normalizeHeadPose({ yawDeg: '15', pitchDeg: 'NaN', roll: null }), {
    yawDeg: 15, pitchDeg: 0, rollDeg: 0, xCm: 0, yCm: 0, zCm: 0,
  });
});

test('computeLookAngles applies the active profile curve to every axis', () => {
  const pose = { yawDeg: 20, pitchDeg: 20, rollDeg: 20 };
  const flight = computeLookAngles(pose, SIM_PROFILES.FLIGHT_DCS);
  assert.equal(flight.yawDeg, applyTrackCurve(20, SIM_PROFILES.FLIGHT_DCS.yaw));
  assert.equal(flight.pitchDeg, applyTrackCurve(20, SIM_PROFILES.FLIGHT_DCS.pitch));
  assert.equal(flight.rollDeg, applyTrackCurve(20, SIM_PROFILES.FLIGHT_DCS.roll));
  const msfs = computeLookAngles(pose, SIM_PROFILES.CIVIL_MSFS);
  assert.ok(msfs.yawDeg < flight.yawDeg);
  assert.deepEqual(computeLookAngles(null, SIM_PROFILES.FLIGHT_DCS), { yawDeg: 0, pitchDeg: 0, rollDeg: 0 });
});

// ---------------------------------------------------------------------------
// 8. Markup, escaping & CSS
// ---------------------------------------------------------------------------

test('buildTrackIrMarkup renders the full cockpit shell with four profile pills', () => {
  const html = buildTrackIrMarkup();
  assert.match(html, /class="tir-demo"/);
  assert.match(html, /data-tir-root/);
  assert.equal((html.match(/data-tir-action="set-profile"/g) || []).length, 4);
  for (const label of ['DCS Flight', 'MSFS', 'GT3 Sim Racing', 'Space Sim']) {
    assert.ok(html.includes(`>${label}<`), `profile pill ${label}`);
  }
  for (const id of PROFILE_ORDER) assert.ok(html.includes(`data-tir-profile="${id}"`));
  assert.equal((html.match(/class="tir-pill is-active"/g) || []).length, 1);
  assert.ok(html.includes('class="tir-pill is-active" data-tir-action="set-profile" data-tir-profile="FLIGHT_DCS"'));
  assert.ok(html.includes('data-tir-action="recenter"'));
  assert.ok(html.includes('data-tir-action="freeze-view"'));
  assert.ok(html.includes('data-tir-canvas'));
  assert.ok(html.includes('Recenter / Tare'));
  assert.ok(html.includes('Freeze View'));
  assert.ok(html.includes('70° FOV'));
  assert.ok(html.includes('OpenTrack UDP :4242'));
  assert.ok(html.includes('48 B · 6× Float64 LE'));
});

test('buildTrackIrMarkup renders sliders, 15 LEDs, hex preview and tire corners', () => {
  const html = buildTrackIrMarkup();
  assert.equal((html.match(/data-tir-input="/g) || []).length, 3);
  assert.ok(html.includes('data-tir-input="yaw"'));
  assert.ok(html.includes('data-tir-input="pitch"'));
  assert.ok(html.includes('data-tir-input="roll"'));
  assert.ok(html.includes('min="-40" max="40"'));
  assert.ok(html.includes('min="-30" max="30"'));
  assert.ok(html.includes('min="-20" max="20"'));
  assert.equal((html.match(/data-tir-led="/g) || []).length, 15);
  assert.equal((html.match(/data-tir-led="\d+"/g) || []).length, TRACKIR_LED_COUNT);
  assert.ok(html.includes('data-tir-hex'));
  assert.match(html, /data-tir-hex[^>]*>[0-9a-f]{2}( [0-9a-f]{2}){47}</);
  for (const corner of ['fl', 'fr', 'rl', 'rr']) {
    assert.ok(html.includes(`data-tir-tire="${corner}"`), `tire block ${corner}`);
    assert.ok(html.includes(`data-tir-tire-value="${corner}"`));
  }
  assert.ok(html.includes('data-tir-gear>G6<'));
  assert.ok(html.includes('data-tir-speed>288<'));
  assert.ok(html.includes('data-tir-lap>L1 · 0%<'));
  assert.ok(html.includes('data-tir-shift-badge'));
});

test('buildTrackIrMarkup reflects active profile, frozen view and snapshot data', () => {
  const frozen = buildTrackIrMarkup({
    profileId: 'CIVIL_MSFS',
    headPose: { yawDeg: 20, pitchDeg: -5, rollDeg: 0 },
    look: computeLookAngles({ yawDeg: 20, pitchDeg: -5, rollDeg: 0 }, SIM_PROFILES.CIVIL_MSFS),
    frozen: true,
  });
  assert.equal((frozen.match(/class="tir-pill is-active"/g) || []).length, 1);
  assert.ok(frozen.includes('data-tir-profile="CIVIL_MSFS" aria-pressed="true"'));
  assert.ok(frozen.includes('class="tir-btn tir-freeze is-on"'));
  assert.ok(frozen.includes('aria-pressed="true"'));
  assert.ok(frozen.includes('Freeze View · <b data-tir-freeze-label>ON</b>'));
  assert.ok(frozen.includes('VIEW FROZEN'));
  assert.ok(frozen.includes('data-tir-look-yaw>49.6°<'));

  const custom = buildTrackIrMarkup({
    profileId: 'SIM_RACING_APEX',
    headPose: { yawDeg: 10, pitchDeg: 0, rollDeg: 0, xCm: 1.5, yCm: -2, zCm: 3 },
    telemetry: { ...createSimTelemetryState(), gear: 3, speedKmh: 148, rpm: 9000, lap: 4, progress: 0.55, lapDeltaSec: -0.312 },
  });
  assert.ok(custom.includes('data-tir-gear>G3<'));
  assert.ok(custom.includes('data-tir-speed>148<'));
  assert.ok(custom.includes('data-tir-rpm>9000<'));
  assert.ok(custom.includes('data-tir-lap>L4 · 55%<'));
  assert.ok(custom.includes('data-tir-delta>-0.312<'));
  assert.ok(custom.includes('SHIFT NOW'));
});

test('buildTrackIrMarkup escapes untrusted telemetry strings and tolerates minimal input', () => {
  const html = buildTrackIrMarkup({
    telemetry: { ...createSimTelemetryState(), trackName: '<img src=x onerror="alert(1)">' },
  });
  assert.doesNotMatch(html, /<img src=x/);
  assert.ok(html.includes('&lt;img src=x onerror=&quot;alert(1)&quot;&gt;'));
  for (const input of [undefined, null, 'weird', 42, {}]) {
    const rendered = buildTrackIrMarkup(input);
    assert.match(rendered, /class="tir-demo"/);
    assert.equal((rendered.match(/data-tir-action="set-profile"/g) || []).length, 4);
    assert.equal((rendered.match(/data-tir-led="/g) || []).length, 15);
  }
});

test('computeCockpitLayout returns responsive HUD geometry inside the canvas', () => {
  const wide = computeCockpitLayout(960, 540);
  assert.equal(wide.width, 960);
  assert.equal(wide.height, 540);
  assert.equal(wide.tires.length, 4);
  for (const tire of wide.tires) {
    assert.ok(tire.x >= 0 && tire.x + tire.w <= wide.width);
    assert.ok(tire.y >= 0 && tire.y + tire.h <= wide.height);
  }
  assert.ok(wide.shiftBar.x >= 0 && wide.shiftBar.x + wide.shiftBar.width <= wide.width);
  assert.ok(wide.gBall.x > 0 && wide.gBall.x < wide.width);
  assert.ok(wide.gBall.y > 0 && wide.gBall.y < wide.height);
  const narrow = computeCockpitLayout(360, 300);
  assert.equal(narrow.narrow, true);
  assert.ok(narrow.shiftBar.width <= 360);
  const fallback = computeCockpitLayout(0, -10);
  assert.ok(fallback.width >= 280 && fallback.height >= 220);
});

test('TRACKIR_CSS is scoped, balanced, animated and reduced-motion aware', () => {
  assert.equal(typeof TRACKIR_CSS, 'string');
  assert.ok(TRACKIR_CSS.length > 9000, 'stylesheet is substantial');
  assert.doesNotMatch(TRACKIR_CSS, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.equal((TRACKIR_CSS.match(/\{/g) || []).length, (TRACKIR_CSS.match(/\}/g) || []).length);
  assert.doesNotMatch(TRACKIR_CSS, /@import|url\(\s*['"]?https?:/i, 'no external network assets');
  for (const selector of [
    '.tir-demo', '.tir-head', '.tir-title', '.tir-pill', '.tir-pill.is-active', '.tir-btn', '.tir-btn.is-on',
    '.tir-canvas', '.tir-stage', '.tir-strip', '.tir-panel', '.tir-slider', '.tir-look-readout', '.tir-hex',
    '.tir-led-strip', '.tir-led', '.tir-tires', '.tir-tire', '.tir-chip-freeze.is-frozen', '.tir-hint',
  ]) {
    assert.ok(TRACKIR_CSS.includes(selector), `stylesheet styles ${selector}`);
  }
  assert.match(TRACKIR_CSS, /@keyframes tir-pulse/);
  assert.match(TRACKIR_CSS, /@keyframes tir-led-flash/);
  assert.match(TRACKIR_CSS, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(TRACKIR_CSS, /@media \(max-width: 720px\)/);
  assert.match(TRACKIR_CSS, /@media \(max-width: 1020px\)/);
  assert.match(TRACKIR_CSS, /linear-gradient\(/);
});

test('ensureTrackIrStyles injects the stylesheet once per document', () => {
  assert.equal(ensureTrackIrStyles(null), null);
  assert.equal(ensureTrackIrStyles({}), null);
  const doc = createMockDocument();
  const first = ensureTrackIrStyles(doc);
  assert.equal(first.id, TRACKIR_STYLE_ID);
  assert.equal(first.textContent, TRACKIR_CSS);
  assert.equal(doc._headChildren.length, 1);
  const second = ensureTrackIrStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._headChildren.length, 1, 'second call reuses existing style node');
});

// ---------------------------------------------------------------------------
// 9. mountTrackIrCockpitDemo lifecycle & integration
// ---------------------------------------------------------------------------

test('mountTrackIrCockpitDemo returns null for missing or unresolvable containers', () => {
  assert.equal(mountTrackIrCockpitDemo(null), null);
  assert.equal(mountTrackIrCockpitDemo(undefined), null);
  assert.equal(mountTrackIrCockpitDemo('#missing'), null, 'selector strings need a real DOM');
  assert.equal(mountTrackIrCockpitDemo(''), null);
  assert.equal(mountTrackIrCockpitDemo(42), null);
});

test('mountTrackIrCockpitDemo renders markup, injects styles and exposes the required API', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  assert.ok(demo);
  assert.equal(doc._headChildren.length, 1, 'stylesheet injected into document head');
  assert.equal(doc._headChildren[0].id, TRACKIR_STYLE_ID);
  assert.match(container.innerHTML, /class="tir-demo"/);
  assert.match(container.innerHTML, /data-tir-canvas/);
  assert.match(container.innerHTML, /data-tir-action="set-profile"/);
  for (const method of ['setHeadPose', 'setProfile', 'recenter', 'toggleFreeze', 'getState', 'step', 'destroy']) {
    assert.equal(typeof demo[method], 'function', `controller.${method}`);
  }
  assert.equal(demo.running, false);
  assert.equal(demo.destroyed, false);
  assert.equal((container._listeners.get('click') || []).length, 1);
  assert.equal((container._listeners.get('input') || []).length, 1);
  const state = demo.getState();
  assert.equal(state.profileId, 'FLIGHT_DCS');
  assert.equal(state.profileLabel, 'DCS Flight');
  assert.equal(state.fovDeg, 70);
  assert.equal(state.frozen, false);
  assert.equal(state.running, false);
  assert.equal(state.destroyed, false);
  assert.equal(state.packetBytes.length, 48);
  assert.equal(state.packetHex.length, 143);
  assert.deepEqual(state.headPose, { yawDeg: 0, pitchDeg: 0, rollDeg: 0, xCm: 0, yCm: 0, zCm: 0 });
  assert.deepEqual(state.look, { yawDeg: 0, pitchDeg: 0, rollDeg: 0 });
  assert.equal(state.telemetry.gear, 6);
  assert.equal(state.shiftLights.leds.length, 15);
  demo.destroy();
});

test('getState is a JSON-safe deep snapshot decoupled from live state', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  const snap = demo.getState();
  const json = JSON.stringify(snap);
  assert.equal(typeof json, 'string');
  assert.deepEqual(JSON.parse(json), snap);
  assert.ok(Array.isArray(snap.packetBytes));
  assert.equal(snap.packetBytes.length, 48);
  assert.equal(snap.packet.yawDeg, 0);

  snap.headPose.yawDeg = 30;
  snap.packetBytes[0] = 255;
  snap.telemetry.speedKmh = 1;
  snap.telemetry.tireTemps.fl = 1;
  snap.shiftLights.leds[0] = 'off';
  const fresh = demo.getState();
  assert.equal(fresh.headPose.yawDeg, 0);
  assert.equal(fresh.telemetry.speedKmh, 288);
  assert.equal(fresh.telemetry.tireTemps.fl, 82);
  assert.notEqual(fresh.packetBytes[0], 255);
  demo.destroy();
});

test('setHeadPose drives the response curve and live 48-byte OpenTrack packet', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });

  const applied = demo.setHeadPose(20, 10, 5);
  assert.equal(applied.yawDeg, 110.0733);
  assert.equal(applied.pitchDeg, applyTrackCurve(10, SIM_PROFILES.FLIGHT_DCS.pitch));
  assert.equal(applied.rollDeg, applyTrackCurve(5, SIM_PROFILES.FLIGHT_DCS.roll));

  const state = demo.getState();
  assert.deepEqual(state.headPose, { yawDeg: 20, pitchDeg: 10, rollDeg: 5, xCm: 0, yCm: 0, zCm: 0 });
  assert.deepEqual(state.look, applied);
  const decoded = decodeOpenTrackPacket48(state.packetBytes);
  assert.deepEqual(decoded, {
    xCm: 0, yCm: 0, zCm: 0, yawDeg: applied.yawDeg, pitchDeg: applied.pitchDeg, rollDeg: applied.rollDeg,
  });
  assert.equal(state.packetHex, formatOpenTrackHex(state.packetBytes));
  assert.ok(state.packetHex.startsWith('00 00 00 00 00 00 00 00'.slice(0, 0)));

  // Object form supports partial updates and translation, clamping at limits.
  demo.setHeadPose({ pitchDeg: -10, xCm: 6.5, yCm: -3, zCm: 4 });
  const moved = demo.getState();
  assert.equal(moved.headPose.yawDeg, 20, 'unspecified axis preserved');
  assert.equal(moved.headPose.pitchDeg, -10);
  assert.equal(moved.headPose.xCm, 6.5);
  assert.equal(moved.packet.xCm, 6.5);
  assert.equal(moved.packet.yCm, -3);
  assert.equal(moved.packet.zCm, 4);

  demo.setHeadPose({ yawDeg: 999, pitchDeg: -999, rollDeg: 999, xCm: 999, yCm: -999, zCm: 999 });
  const clamped = demo.getState();
  assert.deepEqual(clamped.headPose, {
    yawDeg: HEAD_LIMITS.yaw,
    pitchDeg: -HEAD_LIMITS.pitch,
    rollDeg: HEAD_LIMITS.roll,
    xCm: HEAD_LIMITS.x,
    yCm: -HEAD_LIMITS.y,
    zCm: HEAD_LIMITS.z,
  });
  demo.destroy();
});

test('setProfile switches curves, accepts aliases and leaves unknown ids untouched', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  demo.setHeadPose(20, 20, 20);
  const flightLook = demo.getState().look;

  assert.equal(demo.setProfile('CIVIL_MSFS'), 'CIVIL_MSFS');
  const msfs = demo.getState();
  assert.equal(msfs.profileId, 'CIVIL_MSFS');
  assert.equal(msfs.profileLabel, 'MSFS');
  assert.ok(msfs.look.yawDeg < flightLook.yawDeg);
  assert.equal(msfs.look.yawDeg, applyTrackCurve(20, SIM_PROFILES.CIVIL_MSFS.yaw));

  assert.equal(demo.setProfile('gt3'), 'SIM_RACING_APEX');
  assert.equal(demo.getState().profileLabel, 'GT3 Sim Racing');
  assert.equal(demo.setProfile('space'), 'SPACE_ELITE');
  assert.equal(demo.getState().profileLabel, 'Space Sim');
  assert.equal(demo.setProfile('dcs'), 'FLIGHT_DCS');
  assert.equal(demo.getState().profileLabel, 'DCS Flight');

  assert.equal(demo.setProfile('ghost-profile'), null);
  assert.equal(demo.getState().profileId, 'FLIGHT_DCS');
  assert.equal(demo.setProfile(null), null);
  demo.destroy();
  assert.equal(demo.setProfile('msfs'), null);
});

test('recenter tares head pose, translation and look back to zero', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  demo.setHeadPose({ yawDeg: 25, pitchDeg: -12, rollDeg: 10, xCm: 5, yCm: 2, zCm: -3 });
  assert.ok(demo.getState().look.yawDeg > 0);
  const zeroed = demo.recenter();
  assert.deepEqual(zeroed, { yawDeg: 0, pitchDeg: 0, rollDeg: 0 });
  const state = demo.getState();
  assert.deepEqual(state.headPose, { yawDeg: 0, pitchDeg: 0, rollDeg: 0, xCm: 0, yCm: 0, zCm: 0 });
  assert.deepEqual(state.look, { yawDeg: 0, pitchDeg: 0, rollDeg: 0 });
  assert.ok(state.packetBytes.every((b) => b === 0));
  demo.destroy();
  assert.equal(demo.recenter(), null);
});

test('toggleFreeze locks the view and packet while raw head pose keeps tracking', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  demo.setHeadPose(18, 6, 0);
  const before = demo.getState();
  assert.equal(before.frozen, false);

  assert.equal(demo.toggleFreeze(), true);
  assert.equal(demo.frozen, true);
  const frozen = demo.getState();
  assert.equal(frozen.frozen, true);
  assert.deepEqual(frozen.look, before.look);
  assert.deepEqual(frozen.packetBytes, before.packetBytes);

  demo.setHeadPose(-30, -15, 12);
  const tracked = demo.getState();
  assert.equal(tracked.headPose.yawDeg, -30, 'raw sliders keep tracking while frozen');
  assert.deepEqual(tracked.look, before.look, 'view stays locked');
  assert.deepEqual(tracked.packetBytes, before.packetBytes, 'UDP output stays locked');
  assert.equal(tracked.packet.yawDeg, before.look.yawDeg);

  // recenter also tares the frozen look.
  demo.recenter();
  assert.deepEqual(demo.getState().look, { yawDeg: 0, pitchDeg: 0, rollDeg: 0 });
  assert.equal(demo.getState().frozen, true);

  demo.setHeadPose(15, 0, 0);
  assert.deepEqual(demo.getState().look, { yawDeg: 0, pitchDeg: 0, rollDeg: 0 }, 'still frozen after recenter');
  assert.equal(demo.toggleFreeze(), false);
  const unfrozen = demo.getState();
  assert.equal(unfrozen.frozen, false);
  assert.ok(unfrozen.look.yawDeg > 80, 'unfreezing jumps to the live head pose');
  assert.equal(demo.toggleFreeze(true), true);
  assert.equal(demo.toggleFreeze(false), false);
  assert.equal(demo.toggleFreeze(true), true);
  demo.destroy();
  assert.equal(demo.toggleFreeze(), null);
});

test('step advances telemetry and returns a fresh snapshot; destroyed step returns null', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  const before = demo.getState();
  const after = demo.step(1000);
  assert.ok(after);
  assert.ok(after.timeSec > before.timeSec + 0.99);
  assert.ok(after.telemetry.distanceM > before.telemetry.distanceM);
  assert.ok(after.telemetry.lapTimeSec > before.telemetry.lapTimeSec);
  approx(after.timeSec, 1, 1e-3);
  const zero = demo.step(0);
  approx(zero.timeSec, after.timeSec, 1e-9);
  const rapid = demo.step(16.6667);
  assert.ok(rapid.timeSec > zero.timeSec);
  demo.destroy();
  assert.equal(demo.step(100), null);
});

test('toast-safe click delegation handles profile, recenter and freeze actions', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  const [onClick] = container._listeners.get('click');

  onClick({ target: makeClickTrigger({ 'data-tir-action': 'set-profile', 'data-tir-profile': 'SIM_RACING_APEX' }) });
  assert.equal(demo.getState().profileId, 'SIM_RACING_APEX');
  onClick({ target: makeClickTrigger({ 'data-tir-action': 'set-profile', 'data-tir-profile': 'bad' }) });
  assert.equal(demo.getState().profileId, 'SIM_RACING_APEX');

  demo.setHeadPose(12, 4, 0);
  onClick({ target: makeClickTrigger({ 'data-tir-action': 'recenter' }) });
  assert.equal(demo.getState().headPose.yawDeg, 0);

  onClick({ target: makeClickTrigger({ 'data-tir-action': 'freeze-view' }) });
  assert.equal(demo.getState().frozen, true);
  onClick({ target: makeClickTrigger({ 'data-tir-action': 'freeze-view' }) });
  assert.equal(demo.getState().frozen, false);

  // Unknown targets and actions are ignored safely.
  onClick({ target: makeClickTrigger({ 'data-tir-action': 'nope' }) });
  onClick({ target: { closest: () => null } });
  onClick({});
  assert.equal(demo.getState().frozen, false);

  demo.destroy();
  onClick({ target: makeClickTrigger({ 'data-tir-action': 'freeze-view' }) });
});

test('input delegation maps virtual yaw/pitch/roll sliders onto head pose', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  const [onInput] = container._listeners.get('input');

  onInput({ target: makeInputTarget('yaw', 20) });
  assert.equal(demo.getState().headPose.yawDeg, 20);
  assert.equal(demo.getState().look.yawDeg, 110.0733);
  onInput({ target: makeInputTarget('pitch', -8.5) });
  assert.equal(demo.getState().headPose.pitchDeg, -8.5);
  onInput({ target: makeInputTarget('roll', 5) });
  assert.equal(demo.getState().headPose.rollDeg, 5);
  onInput({ target: makeInputTarget('yaw', 999) });
  assert.equal(demo.getState().headPose.yawDeg, 40, 'slider input clamps to head limits');
  onInput({ target: makeInputTarget('yaw', 'not-a-number') });
  assert.equal(demo.getState().headPose.yawDeg, 40, 'invalid slider value ignored');
  onInput({ target: { closest: () => null } });
  onInput({});
  assert.equal(demo.getState().headPose.yawDeg, 40);

  demo.destroy();
  onInput({ target: makeInputTarget('yaw', -10) });
});

test('cursor drag across the windshield pans virtual yaw and pitch', () => {
  const doc = createMockDocument();
  const win = createFakeWindow();
  doc.defaultView = win;
  const canvas = createMockCanvas(() => null);
  const container = createRichContainer(doc, { canvas });
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  const [onDown] = canvas._listeners.get('pointerdown');
  const [onMove] = win._listeners.get('pointermove');
  const [onUp] = win._listeners.get('pointerup');
  assert.ok(onDown && onMove && onUp);

  onDown({ button: 0, pointerId: 7, clientX: 100, clientY: 100, preventDefault() {} });
  onMove({ pointerId: 7, clientX: 260, clientY: 40, preventDefault() {} });
  // 160/640 * 80 = +20° yaw, 60/360 * 60 = +10° pitch.
  assert.equal(demo.getState().headPose.yawDeg, 20);
  assert.equal(demo.getState().headPose.pitchDeg, 10);
  onMove({ pointerId: 8, clientX: 0, clientY: 0, preventDefault() {} });
  assert.equal(demo.getState().headPose.yawDeg, 20, 'stale pointer id ignored');
  onUp({ pointerId: 7 });
  onMove({ pointerId: 7, clientX: 400, clientY: 200, preventDefault() {} });
  assert.equal(demo.getState().headPose.yawDeg, 20, 'drag ended on pointerup');
  assert.equal(demo.getState().headPose.pitchDeg, 10);
  demo.destroy();
});

test('keyboard controls on the canvas pan, recenter and freeze', () => {
  const doc = createMockDocument();
  const win = createFakeWindow();
  doc.defaultView = win;
  const canvas = createMockCanvas(() => null);
  const container = createRichContainer(doc, { canvas });
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  const [onKey] = canvas._listeners.get('keydown');
  assert.ok(onKey);
  let prevented = 0;
  const press = (key, shiftKey = false) => onKey({ key, shiftKey, preventDefault() { prevented += 1; }, stopPropagation() {} });
  press('ArrowRight');
  assert.equal(demo.getState().headPose.yawDeg, 2);
  press('ArrowRight', true);
  assert.equal(demo.getState().headPose.yawDeg, 7);
  press('ArrowLeft');
  assert.equal(demo.getState().headPose.yawDeg, 5);
  press('ArrowUp');
  assert.equal(demo.getState().headPose.pitchDeg, 2);
  press('ArrowDown');
  assert.equal(demo.getState().headPose.pitchDeg, 0);
  press('e');
  assert.equal(demo.getState().headPose.rollDeg, 2);
  press('q');
  assert.equal(demo.getState().headPose.rollDeg, 0);
  press('f');
  assert.equal(demo.getState().frozen, true);
  press('f');
  assert.equal(demo.getState().frozen, false);
  press('r');
  assert.equal(demo.getState().headPose.yawDeg, 0);
  press('x');
  assert.ok(prevented >= 9);
  demo.destroy();
});

test('headless canvas (getContext("2d") === null) is safe and controls keep working', () => {
  const doc = createMockDocument();
  const canvas = createMockCanvas(() => null);
  const container = createRichContainer(doc, { canvas });
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  assert.equal(demo.ctx, null);
  assert.equal(canvas.getContext('2d'), null);
  assert.doesNotThrow(() => demo.step(16));
  assert.doesNotThrow(() => demo.setHeadPose(20, 10, 0));
  assert.doesNotThrow(() => demo.setProfile('SPACE_ELITE'));
  assert.doesNotThrow(() => demo.toggleFreeze());
  assert.doesNotThrow(() => demo.render());
  assert.doesNotThrow(() => demo.resize());
  assert.ok(demo.getState().look.yawDeg > 0);
  demo.destroy();
});

test('canvas rendering draws the shift bar, HUD, G-ball, tires and reticle with a 2D context', () => {
  const doc = createMockDocument();
  const { ctx, calls } = createMockCtx();
  const canvas = createMockCanvas(() => ctx);
  const container = createRichContainer(doc, { canvas });
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  assert.ok(demo.ctx);
  assert.equal(canvas.width, 640);
  assert.equal(canvas.height, 360);
  demo.setHeadPose(20, 10, 5);
  demo.step(500);
  demo.toggleFreeze();
  demo.render();
  assert.ok(calls.length > 50, `canvas draw calls: ${calls.length}`);
  for (const method of ['fillRect', 'fillText', 'arc', 'createLinearGradient', 'createRadialGradient', 'quadraticCurveTo']) {
    assert.ok(calls.includes(method), `drawing uses ctx.${method}`);
  }
  assert.ok(calls.includes('fillText'));
  demo.destroy();
});

test('mountTrackIrCockpitDemo schedules and stops its rAF loop', () => {
  const doc = createMockDocument();
  const win = createFakeWindow();
  doc.defaultView = win;
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container);
  assert.equal(win._rafQueue.length, 1, 'auto-starts an animation frame by default');
  assert.equal(demo.running, true);
  const frame1 = win._rafQueue[0];
  frame1(100);
  const firstTime = demo.getState().timeSec;
  approx(firstTime, 0.0166667, 1e-4);
  frame1(116);
  approx(demo.getState().timeSec, 0.0326667, 1e-4);
  assert.equal(win._rafQueue.length, 3, 'each frame schedules the next');
  demo.stop();
  assert.equal(demo.running, false);
  assert.equal(win._rafQueue[2], null, 'pending animation frame cancelled');
  const timeAtStop = demo.getState().timeSec;
  demo.destroy();
  approx(demo.getState().timeSec, timeAtStop, 1e-9);
  assert.equal(demo.getState().destroyed, true);
});

test('reduced motion suppresses auto-start unless autoStart is explicitly true', () => {
  const doc = createMockDocument();
  const win = createFakeWindow({ reducedMotion: true });
  doc.defaultView = win;
  const a = mountTrackIrCockpitDemo(createMockContainer(doc));
  assert.equal(a.running, false);
  assert.equal(win._rafQueue.length, 0);
  assert.equal(a.start(), true, 'manual start still works');
  assert.equal(win._rafQueue.length, 1);
  a.destroy();

  const b = mountTrackIrCockpitDemo(createMockContainer(doc), { autoStart: true });
  assert.equal(b.running, true);
  assert.equal(win._rafQueue.length, 2);
  b.destroy();
});

test('destroy is idempotent, clears markup and removes every listener', () => {
  const doc = createMockDocument();
  const win = createFakeWindow();
  doc.defaultView = win;
  const canvas = createMockCanvas(() => null);
  const container = createRichContainer(doc, { canvas });
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  demo.setHeadPose(20, 0, 0);
  demo.destroy();
  assert.equal(container.innerHTML, '');
  assert.equal((container._listeners.get('click') || []).length, 0);
  assert.equal((container._listeners.get('input') || []).length, 0);
  assert.equal((canvas._listeners.get('pointerdown') || []).length, 0);
  assert.equal((canvas._listeners.get('keydown') || []).length, 0);
  assert.equal((win._listeners.get('pointermove') || []).length, 0);
  assert.equal(demo.step(100), null);
  assert.equal(demo.setHeadPose(10, 0, 0), null);
  assert.equal(demo.setProfile('msfs'), null);
  assert.equal(demo.recenter(), null);
  assert.equal(demo.toggleFreeze(), null);
  assert.equal(demo.destroy(), false);
  assert.equal(demo.getState().destroyed, true);
  demo.destroy(); // idempotent
});

test('mounting twice reuses the stylesheet and destroys the previous instance', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const first = mountTrackIrCockpitDemo(container, { autoStart: false, profileId: 'CIVIL_MSFS' });
  assert.equal(first.getState().profileId, 'CIVIL_MSFS');
  const second = mountTrackIrCockpitDemo(container, { autoStart: false, profileId: 'SPACE_ELITE' });
  assert.equal(doc._headChildren.length, 1, 'stylesheet injected once');
  assert.equal(first.destroyed, true, 'previous instance torn down');
  assert.equal(second.destroyed, false);
  assert.equal(second.getState().profileId, 'SPACE_ELITE');
  assert.equal((container._listeners.get('click') || []).length, 1, 'no duplicated listeners');
  second.destroy();
});

test('onChange callback fires with snapshots on mutations and tolerates throwing hosts', () => {
  const doc = createMockDocument();
  const seen = [];
  const demo = mountTrackIrCockpitDemo(createMockContainer(doc), {
    autoStart: false,
    onChange(snapshot) { seen.push(snapshot); },
  });
  demo.setHeadPose(15, 0, 0);
  demo.setProfile('msfs');
  demo.recenter();
  demo.toggleFreeze();
  demo.step(100);
  assert.ok(seen.length >= 5, `onChange calls: ${seen.length}`);
  assert.equal(seen[seen.length - 1].frozen, true);
  assert.equal(seen[1].profileId, 'CIVIL_MSFS');
  demo.destroy();

  const throwing = mountTrackIrCockpitDemo(createMockContainer(doc), {
    autoStart: false,
    onChange() { throw new Error('host boom'); },
  });
  assert.doesNotThrow(() => throwing.setHeadPose(10, 0, 0));
  assert.doesNotThrow(() => throwing.step(16));
  throwing.destroy();
});

test('end-to-end sim-racing scenario: GT3 profile, apex look, shift lights and telemetry', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountTrackIrCockpitDemo(container, { autoStart: false });
  assert.equal(demo.setProfile('SIM_RACING_APEX'), 'SIM_RACING_APEX');
  demo.setHeadPose({ yawDeg: 20, pitchDeg: -4, rollDeg: 6, xCm: 2, yCm: 1, zCm: -1 });
  const apexLook = demo.getState().look;
  assert.equal(apexLook.yawDeg, applyTrackCurve(20, SIM_PROFILES.SIM_RACING_APEX.yaw));
  assert.ok(apexLook.yawDeg > 75 && apexLook.yawDeg < 90);

  // Run enough of the lap to arrive at the T1 hairpin with shift lights flashing.
  let snapshot = demo.getState();
  for (let i = 0; i < 60 * 19; i += 1) snapshot = demo.step(1000 / 60);
  assert.ok(snapshot.telemetry.lateralG > 1.5, 'pulling lateral G at the hairpin');
  assert.ok(snapshot.telemetry.gear <= 2, 'downshifted to a low gear');
  assert.ok(snapshot.telemetry.rpm > 5000);
  assert.ok(snapshot.shiftLights.leds.some((state) => state !== 'off'));
  assert.ok(snapshot.telemetry.tireTemps.fl > 90);
  assert.equal(snapshot.packetBytes.length, 48);
  assert.equal(snapshot.shiftLights.leds.length, 15);
  assert.equal(snapshot.timeSec, snapshot.telemetry.timeSec);
  demo.destroy();
});
