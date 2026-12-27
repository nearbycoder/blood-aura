// Blood Aura — Interactive 6DoF Wall-Pinned Smart Home & Optical IPD Calibration Lab tests.
// Covers module hygiene, Matter / Home Assistant device fixtures, scene and lock
// state transitions, stereo IPD / eye-relief / prescription calibration math,
// canvas preview geometry, markup escaping, scoped stylesheet injection and the
// mount / controller lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  SMART_HOME_CALIBRATION_STYLE_ID,
  SMART_HOME_CALIBRATION_CSS,
  CALIBRATION_TABS,
  DEFAULT_CALIBRATION_TAB,
  OPTICAL_SPEC,
  CALIBRATION_RANGES,
  DEFAULT_CALIBRATION,
  DEFAULT_SMART_DEVICES,
  SMART_SCENES,
  SMART_SCENE_ORDER,
  resolveSmartScene,
  requiresLockConfirmation,
  deriveDeviceState,
  toggleSmartDevice,
  setSmartDeviceValue,
  applySmartScene,
  comfortRatingForScore,
  computeOpticalCalibration,
  computeOpticalPreviewModel,
  buildSmartHomeCalibrationMarkup,
  drawOpticalPreview,
  ensureSmartHomeCalibrationStyles,
  mountSmartHomeCalibrationDemo,
} from '../site/js/smarthome-calibration-demo.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/smarthome-calibration-demo.js');
const jsSource = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, epsilon = 1e-6) => {
  assert.ok(Math.abs(actual - expected) <= epsilon, `expected ${actual} to be within ${epsilon} of ${expected}`);
};

const clone = (value) => JSON.parse(JSON.stringify(value));

/* ── DOM mocks ─────────────────────────────────────────────────────────────── */

function createMockDocument() {
  const headChildren = [];
  const doc = {
    activeElement: null,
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
        attrs: {},
        style: {},
        setAttribute(key, value) { this.attrs[key] = value; },
        getAttribute(key) { return this.attrs[key] ?? null; },
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
    _headChildren: headChildren,
  };
  return doc;
}

function createMockCanvas(ctxFactory = () => null) {
  const listeners = new Map();
  return {
    width: 640,
    height: 300,
    style: {},
    attrs: {},
    getContext() { return ctxFactory(); },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    setAttribute(key, value) { this.attrs[key] = value; },
    getAttribute(key) { return this.attrs[key] ?? null; },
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

function createMockTarget(doc, { canvas = null, qMap = {}, qaMap = {} } = {}) {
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
      if (sel === '[data-shc-canvas]') return canvas;
      return qMap[sel] ?? null;
    },
    querySelectorAll(sel) {
      const value = qaMap[sel];
      return Array.isArray(value) ? value : [];
    },
    _listeners: listeners,
    _emit(type, event) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
  };
}

function createFakeWindow({ reducedMotion = false } = {}) {
  return {
    matchMedia(query) {
      return { matches: reducedMotion && /prefers-reduced-motion/.test(query) };
    },
  };
}

function actionNode(attrs) {
  const node = {
    attrs: { ...attrs },
    getAttribute(key) { return this.attrs[key] ?? null; },
    closest(sel) {
      return sel === '[data-shc-action]' ? node : null;
    },
  };
  return node;
}

function clickAction(target, action, attrs = {}) {
  const node = actionNode({ 'data-shc-action': action, ...attrs });
  target._emit('click', { target: node });
}

function inputAction(target, action, attrs = {}, extra = {}) {
  const node = actionNode({ 'data-shc-action': action, ...attrs });
  Object.assign(node, extra);
  target._emit('input', { target: node });
}

const byId = (devices, id) => devices.find((device) => device.entityId === id);

/* ── Module hygiene ────────────────────────────────────────────────────────── */

test('module file exists and is a substantial client module', () => {
  assert.ok(existsSync(JS_PATH));
  assert.ok(statSync(JS_PATH).size > 18000, 'module should be a complete implementation');
});

test('module passes node --check syntax validation', () => {
  const out = execFileSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(out.trim(), '');
});

test('module exports every required pure helper and mount function', () => {
  for (const name of [
    'DEFAULT_SMART_DEVICES',
    'SMART_SCENES',
    'applySmartScene',
    'toggleSmartDevice',
    'computeOpticalCalibration',
    'mountSmartHomeCalibrationDemo',
  ]) {
    assert.match(jsSource, new RegExp(`export (?:function|const) ${name}\\b`), name);
  }
});

test('module is standalone with no import or require dependencies', () => {
  assert.equal(/\bimport\s+[\s\S]*?\s+from\s+['"]/.test(jsSource), false, 'no static imports');
  assert.equal(/\bimport\s*\(/.test(jsSource), false, 'no dynamic imports');
  assert.equal(/\brequire\s*\(/.test(jsSource), false, 'no CommonJS require');
});

test('module imports cleanly in Node without a DOM', () => {
  assert.equal(typeof mountSmartHomeCalibrationDemo, 'function');
  assert.equal(typeof computeOpticalCalibration, 'function');
  assert.equal(typeof globalThis.document, 'undefined');
});

test('scoped stylesheet uses .shc- prefixes, reduced-motion media query and no external url()', () => {
  assert.match(SMART_HOME_CALIBRATION_CSS, /\.shc-lab\s*\{/);
  assert.match(SMART_HOME_CALIBRATION_CSS, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(SMART_HOME_CALIBRATION_CSS, /\.shc-reduced-motion/);
  assert.equal(/url\(/.test(SMART_HOME_CALIBRATION_CSS), false);
  assert.ok(SMART_HOME_CALIBRATION_CSS.length > 4000);
});

/* ── DEFAULT_SMART_DEVICES ─────────────────────────────────────────────────── */

test('DEFAULT_SMART_DEVICES contains exactly six unique devices', () => {
  assert.equal(Array.isArray(DEFAULT_SMART_DEVICES), true);
  assert.equal(DEFAULT_SMART_DEVICES.length, 6);
  assert.equal(new Set(DEFAULT_SMART_DEVICES.map((d) => d.entityId)).size, 6);
  assert.equal(new Set(DEFAULT_SMART_DEVICES.map((d) => d.name)).size, 6);
});

test('DEFAULT_SMART_DEVICES includes the six required named fixtures', () => {
  const names = DEFAULT_SMART_DEVICES.map((d) => d.name);
  for (const expected of [
    'Living Room Hue Strip',
    'Ceiling Lights',
    'Nest Thermostat',
    'Motorized Blinds',
    'Front Door Smart Lock',
    'Sonos/Bose Arc',
  ]) {
    assert.ok(names.includes(expected), `missing ${expected}`);
  }
});

test('DEFAULT_SMART_DEVICES pins every device to wall coordinates (x, y) in percent', () => {
  for (const device of DEFAULT_SMART_DEVICES) {
    assert.equal(typeof device.x, 'number', device.name);
    assert.equal(typeof device.y, 'number', device.name);
    assert.ok(device.x >= 0 && device.x <= 100, `${device.name} x`);
    assert.ok(device.y >= 0 && device.y <= 100, `${device.name} y`);
  }
  const positions = DEFAULT_SMART_DEVICES.map((d) => `${d.x},${d.y}`);
  assert.equal(new Set(positions).size, 6, 'all wall pins should be distinct');
});

test('DEFAULT_SMART_DEVICES carries numeric brightness and temperature on every device', () => {
  for (const device of DEFAULT_SMART_DEVICES) {
    assert.equal(Number.isFinite(device.brightness), true, `${device.name} brightness`);
    assert.equal(Number.isFinite(device.temperature), true, `${device.name} temperature`);
    assert.equal(typeof device.on, 'boolean', `${device.name} on`);
    assert.equal(typeof device.state, 'string', `${device.name} state`);
    assert.equal(device.state, deriveDeviceState(device), `${device.name} state derived`);
  }
});

test('DEFAULT_SMART_DEVICES uses Matter / Home Assistant integrations and domain-prefixed entity ids', () => {
  for (const device of DEFAULT_SMART_DEVICES) {
    assert.match(device.integration, /Matter|Home Assistant/, device.name);
    assert.match(device.protocol, /Matter|Home Assistant/, device.name);
    const domain = device.entityId.split('.')[0];
    const expectedDomain = device.kind === 'media' ? 'media_player' : device.kind;
    assert.equal(domain, expectedDomain, `${device.name} domain`);
  }
});

test('only the Front Door Smart Lock requires confirmation and is flagged as security', () => {
  const lock = byId(DEFAULT_SMART_DEVICES, 'lock.front_door_smart_lock');
  assert.equal(lock.kind, 'lock');
  assert.equal(lock.locked, true);
  assert.equal(lock.state, 'locked');
  assert.equal(lock.requiresConfirmation, true);
  assert.equal(lock.security, true);
  assert.equal(requiresLockConfirmation(lock), true);
  for (const device of DEFAULT_SMART_DEVICES) {
    if (device.entityId === lock.entityId) continue;
    assert.equal(device.requiresConfirmation, false, device.name);
    assert.equal(requiresLockConfirmation(device), false, device.name);
  }
});

test('Nest Thermostat exposes a target temperature, mode and room reading', () => {
  const nest = byId(DEFAULT_SMART_DEVICES, 'climate.nest_thermostat');
  assert.equal(nest.kind, 'climate');
  assert.equal(typeof nest.targetTemperature, 'number');
  assert.ok(nest.targetTemperature >= 16 && nest.targetTemperature <= 28);
  assert.equal(typeof nest.mode, 'string');
  assert.equal(nest.temperature, 21.5);
});

test('DEFAULT_SMART_DEVICES and its records are frozen', () => {
  assert.equal(Object.isFrozen(DEFAULT_SMART_DEVICES), true);
  for (const device of DEFAULT_SMART_DEVICES) assert.equal(Object.isFrozen(device), true, device.name);
});

/* ── SMART_SCENES ──────────────────────────────────────────────────────────── */

test('SMART_SCENES exposes exactly the four required scenes', () => {
  assert.deepEqual(Object.keys(SMART_SCENES).sort(), ['ALL_OFF', 'CINEMA_NIGHT', 'HYPER_GAMING', 'MORNING_FOCUS']);
  assert.deepEqual([...SMART_SCENE_ORDER], ['CINEMA_NIGHT', 'MORNING_FOCUS', 'HYPER_GAMING', 'ALL_OFF']);
  for (const scene of Object.values(SMART_SCENES)) assert.equal(Object.isFrozen(scene), true);
});

test('CINEMA_NIGHT sets lights 5%, blinds closed and dimming 5', () => {
  const scene = SMART_SCENES.CINEMA_NIGHT;
  assert.equal(scene.lightBrightness, 5);
  assert.equal(scene.blindsPosition, 0);
  assert.equal(scene.dimming, 5);
  assert.equal(scene.mediaOn, true);
});

test('MORNING_FOCUS sets lights 85%, blinds open and dimming 1', () => {
  const scene = SMART_SCENES.MORNING_FOCUS;
  assert.equal(scene.lightBrightness, 85);
  assert.equal(scene.blindsPosition, 100);
  assert.equal(scene.dimming, 1);
  assert.equal(scene.mediaOn, false);
});

test('HYPER_GAMING sets crimson Hue 70% and dimming 4', () => {
  const scene = SMART_SCENES.HYPER_GAMING;
  assert.equal(scene.lightBrightness, 70);
  assert.equal(scene.dimming, 4);
  assert.equal(scene.lightColor.toLowerCase(), '#ff2e58');
  assert.match(scene.blurb, /Crimson Hue 70%/);
});

test('ALL_OFF turns lights off, closes blinds and clears dimming', () => {
  const scene = SMART_SCENES.ALL_OFF;
  assert.equal(scene.lightBrightness, 0);
  assert.equal(scene.blindsPosition, 0);
  assert.equal(scene.dimming, 0);
  assert.equal(scene.mediaOn, false);
  assert.equal(scene.mediaVolume, 0);
});

test('resolveSmartScene accepts canonical ids, case, separators and aliases', () => {
  assert.equal(resolveSmartScene('CINEMA_NIGHT'), SMART_SCENES.CINEMA_NIGHT);
  assert.equal(resolveSmartScene('cinema_night'), SMART_SCENES.CINEMA_NIGHT);
  assert.equal(resolveSmartScene('cinema night'), SMART_SCENES.CINEMA_NIGHT);
  assert.equal(resolveSmartScene('Cinema-Night'), SMART_SCENES.CINEMA_NIGHT);
  assert.equal(resolveSmartScene('movie'), SMART_SCENES.CINEMA_NIGHT);
  assert.equal(resolveSmartScene('morning'), SMART_SCENES.MORNING_FOCUS);
  assert.equal(resolveSmartScene('gaming'), SMART_SCENES.HYPER_GAMING);
  assert.equal(resolveSmartScene('blackout'), SMART_SCENES.ALL_OFF);
});

test('resolveSmartScene rejects unknown, empty and non-string inputs', () => {
  assert.equal(resolveSmartScene('DISCO_PARTY'), null);
  assert.equal(resolveSmartScene(''), null);
  assert.equal(resolveSmartScene('   '), null);
  assert.equal(resolveSmartScene(null), null);
  assert.equal(resolveSmartScene(42), null);
  assert.equal(resolveSmartScene({}), null);
});

/* ── applySmartScene ───────────────────────────────────────────────────────── */

test('applySmartScene is pure: returns new arrays and device objects without mutating input', () => {
  const before = clone(DEFAULT_SMART_DEVICES);
  const result = applySmartScene(DEFAULT_SMART_DEVICES, 'CINEMA_NIGHT');
  assert.notEqual(result, DEFAULT_SMART_DEVICES);
  for (let i = 0; i < result.length; i += 1) assert.notEqual(result[i], DEFAULT_SMART_DEVICES[i]);
  assert.deepEqual(clone(DEFAULT_SMART_DEVICES), before);
});

test('applySmartScene CINEMA_NIGHT applies 5% lights and closed blinds', () => {
  const result = applySmartScene(DEFAULT_SMART_DEVICES, 'CINEMA_NIGHT');
  for (const light of result.filter((d) => d.kind === 'light')) {
    assert.equal(light.brightness, 5);
    assert.equal(light.on, true);
    assert.equal(light.state, 'on');
  }
  const blinds = byId(result, 'cover.motorized_blinds');
  assert.equal(blinds.position, 0);
  assert.equal(blinds.on, false);
  assert.equal(blinds.state, 'closed');
});

test('applySmartScene MORNING_FOCUS applies 85% lights and open blinds', () => {
  const result = applySmartScene(DEFAULT_SMART_DEVICES, 'MORNING_FOCUS');
  for (const light of result.filter((d) => d.kind === 'light')) {
    assert.equal(light.brightness, 85);
    assert.equal(light.on, true);
  }
  const blinds = byId(result, 'cover.motorized_blinds');
  assert.equal(blinds.position, 100);
  assert.equal(blinds.on, true);
  assert.equal(blinds.state, 'open');
});

test('applySmartScene HYPER_GAMING paints every light crimson at 70%', () => {
  const result = applySmartScene(DEFAULT_SMART_DEVICES, 'HYPER_GAMING');
  for (const light of result.filter((d) => d.kind === 'light')) {
    assert.equal(light.brightness, 70);
    assert.equal(light.on, true);
    assert.equal(light.color, '#ff2e58');
  }
});

test('applySmartScene ALL_OFF switches lights and media off and closes blinds', () => {
  const result = applySmartScene(DEFAULT_SMART_DEVICES, 'ALL_OFF');
  for (const light of result.filter((d) => d.kind === 'light')) {
    assert.equal(light.brightness, 0);
    assert.equal(light.on, false);
    assert.equal(light.state, 'off');
  }
  const blinds = byId(result, 'cover.motorized_blinds');
  assert.equal(blinds.position, 0);
  assert.equal(blinds.on, false);
  const media = byId(result, 'media_player.sonos_bose_arc');
  assert.equal(media.on, false);
  assert.equal(media.volume, 0);
  assert.equal(media.state, 'standby');
});

test('applySmartScene never modifies or unlocks the smart lock', () => {
  for (const id of SMART_SCENE_ORDER) {
    const before = byId(DEFAULT_SMART_DEVICES, 'lock.front_door_smart_lock');
    const lock = byId(applySmartScene(DEFAULT_SMART_DEVICES, id), 'lock.front_door_smart_lock');
    assert.equal(lock.locked, before.locked, id);
    assert.equal(lock.on, before.on, id);
    assert.equal(lock.requiresConfirmation, true, id);
    assert.equal(lock.state, 'locked', id);
  }
});

test('applySmartScene maps climate setpoint and mode per scene', () => {
  const expected = {
    CINEMA_NIGHT: [21.0, 'auto'],
    MORNING_FOCUS: [22.0, 'heat'],
    HYPER_GAMING: [20.0, 'cool'],
    ALL_OFF: [18.0, 'eco'],
  };
  for (const [id, [temp, mode]] of Object.entries(expected)) {
    const nest = byId(applySmartScene(DEFAULT_SMART_DEVICES, id), 'climate.nest_thermostat');
    assert.equal(nest.targetTemperature, temp, id);
    assert.equal(nest.mode, mode, id);
    assert.equal(nest.on, true, id);
  }
});

test('applySmartScene maps Sonos/Bose Arc playback and volume per scene', () => {
  const cinema = byId(applySmartScene(DEFAULT_SMART_DEVICES, 'CINEMA_NIGHT'), 'media_player.sonos_bose_arc');
  assert.equal(cinema.on, true);
  assert.equal(cinema.volume, 42);
  assert.equal(cinema.state, 'playing');
  const morning = byId(applySmartScene(DEFAULT_SMART_DEVICES, 'MORNING_FOCUS'), 'media_player.sonos_bose_arc');
  assert.equal(morning.on, false);
  assert.equal(morning.volume, 25);
});

test('applySmartScene with an unknown scene returns an unchanged clone', () => {
  const before = clone(DEFAULT_SMART_DEVICES);
  const result = applySmartScene(DEFAULT_SMART_DEVICES, 'NOT_A_SCENE');
  assert.notEqual(result, DEFAULT_SMART_DEVICES);
  assert.deepEqual(clone(result), before);
  for (let i = 0; i < result.length; i += 1) assert.notEqual(result[i], DEFAULT_SMART_DEVICES[i]);
});

test('applySmartScene accepts lowercase aliases identically to canonical ids', () => {
  assert.deepEqual(
    clone(applySmartScene(DEFAULT_SMART_DEVICES, 'cinema night')),
    clone(applySmartScene(DEFAULT_SMART_DEVICES, 'CINEMA_NIGHT')),
  );
  assert.deepEqual(
    clone(applySmartScene(DEFAULT_SMART_DEVICES, 'gaming')),
    clone(applySmartScene(DEFAULT_SMART_DEVICES, 'HYPER_GAMING')),
  );
});

test('applySmartScene tolerates partial device lists, missing kinds and frozen inputs', () => {
  const frozen = Object.freeze([
    Object.freeze({ entityId: 'light.x', kind: 'light', on: false, brightness: 0, state: 'off' }),
    Object.freeze({ entityId: 'lock.x', kind: 'lock', locked: true, on: true, state: 'locked' }),
    Object.freeze({ entityId: 'sensor.x', state: 'idle' }),
  ]);
  const result = applySmartScene(frozen, 'CINEMA_NIGHT');
  assert.equal(result.length, 3);
  assert.equal(result[0].brightness, 5);
  assert.equal(result[0].on, true);
  assert.equal(result[1].locked, true);
  assert.equal(result[1].state, 'locked');
  assert.equal(result[2].state, 'idle');
  assert.deepEqual(applySmartScene(null, 'CINEMA_NIGHT'), []);
});

test('applySmartScene sequence overrides prior scene values cleanly', () => {
  const morning = applySmartScene(DEFAULT_SMART_DEVICES, 'MORNING_FOCUS');
  const gaming = applySmartScene(morning, 'HYPER_GAMING');
  for (const light of gaming.filter((d) => d.kind === 'light')) {
    assert.equal(light.brightness, 70);
    assert.equal(light.color, '#ff2e58');
  }
  const off = applySmartScene(gaming, 'ALL_OFF');
  for (const light of off.filter((d) => d.kind === 'light')) {
    assert.equal(light.brightness, 0);
    assert.equal(light.on, false);
  }
});

/* ── toggleSmartDevice ─────────────────────────────────────────────────────── */

test('toggleSmartDevice flips a light off and back on purely', () => {
  const before = clone(DEFAULT_SMART_DEVICES);
  const off = toggleSmartDevice(DEFAULT_SMART_DEVICES, 'light.ceiling_lights');
  const offLight = byId(off, 'light.ceiling_lights');
  assert.equal(offLight.on, false);
  assert.equal(offLight.state, 'off');
  assert.equal(offLight.brightness, 45, 'brightness memory preserved');
  assert.deepEqual(clone(DEFAULT_SMART_DEVICES), before);

  const on = toggleSmartDevice(off, 'light.ceiling_lights');
  assert.equal(byId(on, 'light.ceiling_lights').on, true);
  assert.equal(byId(on, 'light.ceiling_lights').brightness, 45);
});

test('toggleSmartDevice restores a default brightness when turning on a 0% light', () => {
  const dark = setSmartDeviceValue(DEFAULT_SMART_DEVICES, 'light.living_room_hue_strip', { brightness: 0 });
  assert.equal(byId(dark, 'light.living_room_hue_strip').on, false);
  const lit = toggleSmartDevice(dark, 'light.living_room_hue_strip');
  assert.equal(byId(lit, 'light.living_room_hue_strip').on, true);
  assert.equal(byId(lit, 'light.living_room_hue_strip').brightness, 50);
});

test('toggleSmartDevice blocks an unconfirmed smart lock change', () => {
  const before = clone(DEFAULT_SMART_DEVICES);
  const same = toggleSmartDevice(DEFAULT_SMART_DEVICES, 'lock.front_door_smart_lock');
  const lock = byId(same, 'lock.front_door_smart_lock');
  assert.equal(lock.locked, true);
  assert.equal(lock.on, true);
  assert.equal(lock.state, 'locked');
  assert.notEqual(same, DEFAULT_SMART_DEVICES);
  assert.deepEqual(clone(DEFAULT_SMART_DEVICES), before);
});

test('toggleSmartDevice blocks a lock when confirmed is explicitly false', () => {
  const same = toggleSmartDevice(DEFAULT_SMART_DEVICES, 'lock.front_door_smart_lock', { confirmed: false });
  assert.equal(byId(same, 'lock.front_door_smart_lock').locked, true);
});

test('toggleSmartDevice unlocks the lock only with confirmed: true', () => {
  const unlocked = toggleSmartDevice(DEFAULT_SMART_DEVICES, 'lock.front_door_smart_lock', { confirmed: true });
  const lock = byId(unlocked, 'lock.front_door_smart_lock');
  assert.equal(lock.locked, false);
  assert.equal(lock.on, false);
  assert.equal(lock.state, 'unlocked');
  assert.equal(lock.requiresConfirmation, true);
  assert.equal(byId(DEFAULT_SMART_DEVICES, 'lock.front_door_smart_lock').locked, true, 'original untouched');
});

test('toggleSmartDevice confirmed twice relocks the door', () => {
  const unlocked = toggleSmartDevice(DEFAULT_SMART_DEVICES, 'lock.front_door_smart_lock', { confirmed: true });
  const relocked = toggleSmartDevice(unlocked, 'lock.front_door_smart_lock', { confirmed: true });
  assert.equal(byId(relocked, 'lock.front_door_smart_lock').locked, true);
  assert.equal(byId(relocked, 'lock.front_door_smart_lock').state, 'locked');
});

test('toggleSmartDevice gates any non-lock device flagged requiresConfirmation', () => {
  const devices = [{ entityId: 'cover.garage', kind: 'cover', name: 'Garage', on: true, position: 100, requiresConfirmation: true, state: 'open' }];
  const blocked = toggleSmartDevice(devices, 'cover.garage');
  assert.equal(blocked[0].position, 100);
  const allowed = toggleSmartDevice(devices, 'cover.garage', { confirmed: true });
  assert.equal(allowed[0].position, 0);
  assert.equal(allowed[0].state, 'closed');
});

test('toggleSmartDevice toggles media and climate devices', () => {
  const mediaOn = toggleSmartDevice(DEFAULT_SMART_DEVICES, 'media_player.sonos_bose_arc');
  const media = byId(mediaOn, 'media_player.sonos_bose_arc');
  assert.equal(media.on, true);
  assert.equal(media.state, 'playing');

  const climateOff = toggleSmartDevice(DEFAULT_SMART_DEVICES, 'climate.nest_thermostat');
  const nest = byId(climateOff, 'climate.nest_thermostat');
  assert.equal(nest.on, false);
  assert.equal(nest.state, 'off');
  const climateOn = toggleSmartDevice(climateOff, 'climate.nest_thermostat');
  assert.equal(byId(climateOn, 'climate.nest_thermostat').state, 'heat');
});

test('toggleSmartDevice toggles blinds between closed and open positions', () => {
  const closed = toggleSmartDevice(DEFAULT_SMART_DEVICES, 'cover.motorized_blinds');
  const blinds = byId(closed, 'cover.motorized_blinds');
  assert.equal(blinds.position, 0);
  assert.equal(blinds.on, false);
  assert.equal(blinds.state, 'closed');
  const reopened = toggleSmartDevice(closed, 'cover.motorized_blinds');
  assert.equal(byId(reopened, 'cover.motorized_blinds').position, 100);
  assert.equal(byId(reopened, 'cover.motorized_blinds').state, 'open');
});

test('toggleSmartDevice leaves unknown entity ids unchanged in a cloned list', () => {
  const before = clone(DEFAULT_SMART_DEVICES);
  const result = toggleSmartDevice(DEFAULT_SMART_DEVICES, 'light.does_not_exist');
  assert.notEqual(result, DEFAULT_SMART_DEVICES);
  assert.deepEqual(clone(result), before);
  const empty = toggleSmartDevice(null, 'light.x');
  assert.deepEqual(empty, []);
});

/* ── setSmartDeviceValue ───────────────────────────────────────────────────── */

test('setSmartDeviceValue clamps brightness to 0–100 and drives the on flag', () => {
  const hi = setSmartDeviceValue(DEFAULT_SMART_DEVICES, 'light.ceiling_lights', { brightness: 140 });
  assert.equal(byId(hi, 'light.ceiling_lights').brightness, 100);
  assert.equal(byId(hi, 'light.ceiling_lights').on, true);
  const lo = setSmartDeviceValue(DEFAULT_SMART_DEVICES, 'light.ceiling_lights', { brightness: -20 });
  assert.equal(byId(lo, 'light.ceiling_lights').brightness, 0);
  assert.equal(byId(lo, 'light.ceiling_lights').on, false);
});

test('setSmartDeviceValue clamps thermostat target temperature to 16–28 °C', () => {
  const hi = setSmartDeviceValue(DEFAULT_SMART_DEVICES, 'climate.nest_thermostat', { targetTemperature: 45 });
  assert.equal(byId(hi, 'climate.nest_thermostat').targetTemperature, 28);
  const lo = setSmartDeviceValue(DEFAULT_SMART_DEVICES, 'climate.nest_thermostat', { targetTemperature: 2 });
  assert.equal(byId(lo, 'climate.nest_thermostat').targetTemperature, 16);
  const rounded = setSmartDeviceValue(DEFAULT_SMART_DEVICES, 'climate.nest_thermostat', { targetTemperature: 21.26 });
  assert.equal(byId(rounded, 'climate.nest_thermostat').targetTemperature, 21.3);
});

test('setSmartDeviceValue clamps blind position and updates derived state', () => {
  const half = setSmartDeviceValue(DEFAULT_SMART_DEVICES, 'cover.motorized_blinds', { position: 48.6 });
  assert.equal(byId(half, 'cover.motorized_blinds').position, 49);
  assert.equal(byId(half, 'cover.motorized_blinds').on, true);
  assert.equal(byId(half, 'cover.motorized_blinds').state, 'open');
  const closed = setSmartDeviceValue(half, 'cover.motorized_blinds', { position: -10 });
  assert.equal(byId(closed, 'cover.motorized_blinds').position, 0);
  assert.equal(byId(closed, 'cover.motorized_blinds').state, 'closed');
});

test('setSmartDeviceValue clamps media volume and leaves other devices untouched', () => {
  const loud = setSmartDeviceValue(DEFAULT_SMART_DEVICES, 'media_player.sonos_bose_arc', { volume: 999 });
  assert.equal(byId(loud, 'media_player.sonos_bose_arc').volume, 100);
  assert.equal(byId(loud, 'light.ceiling_lights').brightness, 45);
  const quiet = setSmartDeviceValue(loud, 'media_player.sonos_bose_arc', { volume: -5 });
  assert.equal(byId(quiet, 'media_player.sonos_bose_arc').volume, 0);
});

test('setSmartDeviceValue enforces lock confirmation for locked/on patches', () => {
  const blocked = setSmartDeviceValue(DEFAULT_SMART_DEVICES, 'lock.front_door_smart_lock', { locked: false });
  assert.equal(byId(blocked, 'lock.front_door_smart_lock').locked, true);
  const allowed = setSmartDeviceValue(DEFAULT_SMART_DEVICES, 'lock.front_door_smart_lock', { locked: false, confirmed: true });
  assert.equal(byId(allowed, 'lock.front_door_smart_lock').locked, false);
  assert.equal(byId(allowed, 'lock.front_door_smart_lock').state, 'unlocked');
});

/* ── computeOpticalCalibration ─────────────────────────────────────────────── */

test('nominal calibration (64 mm IPD, 18 mm relief, no inserts) is optimal and fully safe', () => {
  const cal = computeOpticalCalibration({});
  assert.equal(cal.ipdMm, 64);
  assert.equal(cal.eyeReliefMm, 18);
  assert.equal(cal.prescriptionEnabled, false);
  assert.equal(cal.ipdDeltaMm, 0);
  assert.equal(cal.perEyeShiftMm, 0);
  assert.equal(cal.eyeBoxShiftPx, 0);
  assert.equal(cal.stereoConvergenceDeg, 0);
  assert.equal(cal.effectiveFovDeg, 70);
  assert.equal(cal.eyeReliefDeltaMm, 0);
  assert.equal(cal.insertShrinkPct, 0);
  assert.equal(cal.eyeBoxMarginMm, 6);
  assert.equal(cal.safeWidthPct, 94);
  assert.equal(cal.safeHeightPct, 92);
  assert.equal(cal.safeInsetXPct, 3);
  assert.equal(cal.safeInsetYPct, 4);
  assert.equal(cal.safeViewport.widthPx, 1805);
  assert.equal(cal.safeViewport.heightPx, 1104);
  assert.equal(cal.safeViewport.xPx, 58);
  assert.equal(cal.safeViewport.yPx, 48);
  assert.equal(cal.comfortScore, 100);
  assert.equal(cal.comfortRating, 'Optimal');
  assert.deepEqual(cal.warnings, []);
  assert.deepEqual(cal.warningCodes, []);
});

test('OPTICAL_SPEC pins the 1920×1200 / 70° FOV / 32 PPD display', () => {
  assert.equal(OPTICAL_SPEC.widthPx, 1920);
  assert.equal(OPTICAL_SPEC.heightPx, 1200);
  assert.equal(OPTICAL_SPEC.fovDeg, 70);
  assert.equal(OPTICAL_SPEC.ppd, 32);
  assert.equal(OPTICAL_SPEC.nominalIpdMm, 64);
  assert.equal(OPTICAL_SPEC.nominalEyeReliefMm, 18);
  assert.equal(Object.isFrozen(OPTICAL_SPEC), true);
  assert.equal(CALIBRATION_RANGES.ipdMm.min, 52);
  assert.equal(CALIBRATION_RANGES.ipdMm.max, 78);
  assert.equal(CALIBRATION_RANGES.eyeReliefMm.min, 12);
  assert.equal(CALIBRATION_RANGES.eyeReliefMm.max, 24);
});

test('wider IPD shifts the stereo eye box positively and shrinks the safe HUD width', () => {
  const wide = computeOpticalCalibration({ ipdMm: 72 });
  assert.equal(wide.ipdDeltaMm, 8);
  assert.equal(wide.perEyeShiftMm, 4);
  assert.ok(wide.eyeBoxShiftPx > 0);
  assert.ok(wide.stereoConvergenceDeg > 0);
  assert.ok(wide.safeInsetXPct > 3);
  assert.ok(wide.safeWidthPct < 94);
  assert.ok(wide.comfortScore < 100);
  assert.ok(wide.warnings.length >= 1);
  const expectedPerEye = (Math.atan2(4, 18) * 180 / Math.PI) * 32;
  approx(wide.eyeBoxShiftPx, Math.round(expectedPerEye * 10) / 10, 0.11);
  approx(wide.stereoConvergenceDeg, Math.round(2 * Math.atan2(4, 18) * 180 / Math.PI * 100) / 100, 0.011);
});

test('narrower IPD shifts the stereo eye box negatively with symmetric safety', () => {
  const narrow = computeOpticalCalibration({ ipdMm: 56 });
  const wide = computeOpticalCalibration({ ipdMm: 72 });
  assert.equal(narrow.ipdDeltaMm, -8);
  assert.equal(narrow.perEyeShiftMm, -4);
  assert.ok(narrow.eyeBoxShiftPx < 0);
  assert.equal(Math.abs(narrow.eyeBoxShiftPx), Math.abs(wide.eyeBoxShiftPx));
  assert.equal(narrow.safeWidthPct, wide.safeWidthPct);
  assert.equal(narrow.comfortScore, wide.comfortScore);
});

test('computeOpticalCalibration clamps IPD to the 52–78 mm slider range', () => {
  const low = computeOpticalCalibration({ ipdMm: 10 });
  const high = computeOpticalCalibration({ ipdMm: 200 });
  assert.equal(low.ipdMm, 52);
  assert.equal(high.ipdMm, 78);
  assert.equal(low.ipdDeltaMm, -12);
  assert.equal(high.ipdDeltaMm, 14);
});

test('computeOpticalCalibration clamps eye relief to 12–24 mm', () => {
  assert.equal(computeOpticalCalibration({ eyeReliefMm: 0 }).eyeReliefMm, 12);
  assert.equal(computeOpticalCalibration({ eyeReliefMm: 99 }).eyeReliefMm, 24);
});

test('eye relief changes apparent FOV: closer widens, farther narrows', () => {
  const nominal = computeOpticalCalibration({ eyeReliefMm: 18 });
  const close = computeOpticalCalibration({ eyeReliefMm: 12 });
  const far = computeOpticalCalibration({ eyeReliefMm: 24 });
  assert.equal(nominal.effectiveFovDeg, 70);
  assert.ok(close.effectiveFovDeg > 70);
  assert.ok(far.effectiveFovDeg < 70);
  approx(far.effectiveFovDeg, Math.round(2 * Math.atan(Math.tan(35 * Math.PI / 180) * 18 / 24) * 180 / Math.PI * 10) / 10, 0.11);
  assert.ok(close.warnings.some((w) => /comfort floor/.test(w)));
  assert.ok(far.warnings.some((w) => /drops apparent FOV/.test(w)));
});

test('eye relief extremes inset the safe HUD height and lower comfort', () => {
  const close = computeOpticalCalibration({ eyeReliefMm: 12 });
  const far = computeOpticalCalibration({ eyeReliefMm: 24 });
  assert.ok(close.safeInsetYPct > 4);
  assert.ok(far.safeInsetYPct > 4);
  assert.equal(close.safeInsetYPct, far.safeInsetYPct, 'eye relief penalty is symmetric');
  assert.ok(close.safeHeightPct < 92);
  assert.ok(far.safeHeightPct < 92);
  assert.ok(close.comfortScore < 100);
  assert.ok(far.comfortScore < 100);
});

test('prescription inserts disabled ignore diopter inputs entirely', () => {
  const nominal = computeOpticalCalibration({});
  const withDiopters = computeOpticalCalibration({ prescriptionEnabled: false, leftDiopter: 5, rightDiopter: -5 });
  assert.equal(withDiopters.insertShrinkPct, 0);
  assert.equal(withDiopters.safeWidthPct, nominal.safeWidthPct);
  assert.equal(withDiopters.safeHeightPct, nominal.safeHeightPct);
  assert.equal(withDiopters.comfortScore, nominal.comfortScore);
  assert.deepEqual(withDiopters.warnings, []);
});

test('prescription inserts shrink the eye box, inset the HUD and emit a warning', () => {
  const plain = computeOpticalCalibration({});
  const rx = computeOpticalCalibration({ prescriptionEnabled: true, leftDiopter: 3, rightDiopter: 3 });
  assert.equal(rx.insertShrinkPct, Math.round((4 + 3 * 2.2) * 10) / 10);
  assert.ok(rx.safeWidthPct < plain.safeWidthPct);
  assert.ok(rx.safeHeightPct < plain.safeHeightPct);
  assert.ok(rx.safeViewport.widthPx < plain.safeViewport.widthPx);
  assert.ok(rx.comfortScore < plain.comfortScore);
  assert.ok(rx.eyeBoxMarginMm < plain.eyeBoxMarginMm);
  assert.equal(rx.warnings.length, 1);
  assert.equal(rx.warningCodes[0], 'prescription-inserts');
  assert.match(rx.warnings[0], /Prescription inserts active/);
});

test('stronger prescription power shrinks the eye box further', () => {
  const low = computeOpticalCalibration({ prescriptionEnabled: true, leftDiopter: 1, rightDiopter: 1 });
  const mid = computeOpticalCalibration({ prescriptionEnabled: true, leftDiopter: 3, rightDiopter: 3 });
  const high = computeOpticalCalibration({ prescriptionEnabled: true, leftDiopter: 6, rightDiopter: 6 });
  assert.ok(low.insertShrinkPct < mid.insertShrinkPct);
  assert.ok(mid.insertShrinkPct < high.insertShrinkPct);
  assert.ok(high.safeWidthPct < mid.safeWidthPct);
  assert.ok(high.comfortScore < mid.comfortScore);
  assert.ok(high.comfortScore < low.comfortScore);
});

test('anisometropia above 2 D adds a warning and a larger inset', () => {
  const balanced = computeOpticalCalibration({ prescriptionEnabled: true, leftDiopter: 3, rightDiopter: 3 });
  const uneven = computeOpticalCalibration({ prescriptionEnabled: true, leftDiopter: 5, rightDiopter: 1 });
  assert.equal(uneven.anisometropia, 4);
  approx(uneven.insertShrinkPct, Math.round((4 + 5 * 2.2 + 4 * 1.5) * 10) / 10, 0.11);
  assert.ok(uneven.insertShrinkPct > balanced.insertShrinkPct);
  assert.ok(uneven.safeWidthPct < balanced.safeWidthPct);
  assert.ok(uneven.warningCodes.includes('anisometropia'));
  assert.ok(uneven.warnings.some((w) => /Anisometropia 4\.00 D/.test(w)));
});

test('diopter inputs clamp to ±8 D and magnitude uses the stronger eye', () => {
  const clamped = computeOpticalCalibration({ prescriptionEnabled: true, leftDiopter: -20, rightDiopter: 30 });
  assert.equal(clamped.leftDiopter, -8);
  assert.equal(clamped.rightDiopter, 8);
  assert.equal(clamped.diopterMagnitude, 8);
  assert.equal(clamped.anisometropia, 16);
  assert.ok(clamped.insertShrinkPct <= 30, 'insert shrink is capped at 30%');
});

test('missing, null, NaN and non-object inputs fall back to nominal defaults', () => {
  for (const input of [undefined, null, 'bad', 42, [], {}, { ipdMm: 'abc', eyeReliefMm: NaN, leftDiopter: null }]) {
    const cal = computeOpticalCalibration(input);
    assert.equal(cal.ipdMm, 64);
    assert.equal(cal.eyeReliefMm, 18);
    assert.equal(cal.comfortScore, 100);
  }
});

test('numeric strings from range inputs parse identically to numbers', () => {
  const fromNumbers = computeOpticalCalibration({ ipdMm: 70.5, eyeReliefMm: 16.5, prescriptionEnabled: true, leftDiopter: 2.25, rightDiopter: 1.5 });
  const fromStrings = computeOpticalCalibration({ ipdMm: '70.5', eyeReliefMm: '16.5', prescriptionEnabled: true, leftDiopter: '2.25', rightDiopter: '1.5' });
  assert.deepEqual(fromStrings, fromNumbers);
});

test('comfort rating follows score bands and stays within 0–100 across the input sweep', () => {
  assert.equal(comfortRatingForScore(100), 'Optimal');
  assert.equal(comfortRatingForScore(90), 'Optimal');
  assert.equal(comfortRatingForScore(89), 'Comfortable');
  assert.equal(comfortRatingForScore(75), 'Comfortable');
  assert.equal(comfortRatingForScore(74), 'Adjusted');
  assert.equal(comfortRatingForScore(55), 'Adjusted');
  assert.equal(comfortRatingForScore(54), 'Strained');
  assert.equal(comfortRatingForScore(35), 'Strained');
  assert.equal(comfortRatingForScore(34), 'Fatiguing');
  assert.equal(comfortRatingForScore(-5), 'Fatiguing');
  for (const ipdMm of [52, 58, 64, 70, 78]) {
    for (const eyeReliefMm of [12, 15, 18, 21, 24]) {
      for (const rx of [false, true]) {
        const cal = computeOpticalCalibration({ ipdMm, eyeReliefMm, prescriptionEnabled: rx, leftDiopter: 4, rightDiopter: -2 });
        assert.ok(cal.comfortScore >= 0 && cal.comfortScore <= 100, `${ipdMm}/${eyeReliefMm}/${rx}`);
        assert.equal(cal.comfortRating, comfortRatingForScore(cal.comfortScore));
      }
    }
  }
});

test('safe HUD viewport always protects corners and stays internally consistent', () => {
  for (const ipdMm of [52, 64, 78]) {
    for (const eyeReliefMm of [12, 18, 24]) {
      for (const [leftDiopter, rightDiopter] of [[0, 0], [4, 4], [4, -4], [-6, 2]]) {
        const cal = computeOpticalCalibration({ ipdMm, eyeReliefMm, prescriptionEnabled: true, leftDiopter, rightDiopter });
        assert.ok(cal.safeInsetXPct >= 3, 'x inset floor');
        assert.ok(cal.safeInsetYPct >= 4, 'y inset floor');
        assert.ok(cal.safeWidthPct > 0 && cal.safeWidthPct < 100);
        assert.ok(cal.safeHeightPct > 0 && cal.safeHeightPct < 100);
        approx(cal.safeWidthPct, 100 - 2 * cal.safeInsetXPct, 0.11);
        approx(cal.safeHeightPct, 100 - 2 * cal.safeInsetYPct, 0.11);
        assert.equal(cal.safeViewport.widthPct, cal.safeWidthPct);
        assert.equal(cal.safeViewport.heightPct, cal.safeHeightPct);
        assert.equal(cal.safeViewport.xPct, cal.safeInsetXPct);
        assert.equal(cal.safeViewport.yPct, cal.safeInsetYPct);
        assert.equal(cal.safeViewport.widthPx, Math.round(1920 * cal.safeWidthPct / 100));
        assert.equal(cal.safeViewport.heightPx, Math.round(1200 * cal.safeHeightPct / 100));
        assert.equal(cal.safeViewport.xPx, Math.round(1920 * cal.safeInsetXPct / 100));
        assert.equal(cal.safeViewport.yPx, Math.round(1200 * cal.safeInsetYPct / 100));
        assert.deepEqual(cal.safeHudPct, { widthPct: cal.safeWidthPct, heightPct: cal.safeHeightPct });
        assert.ok(cal.effectiveFovDeg >= 40 && cal.effectiveFovDeg <= 88);
      }
    }
  }
});

test('extreme IPD + close relief + prescription lands in a low comfort band with all warnings', () => {
  const cal = computeOpticalCalibration({ ipdMm: 78, eyeReliefMm: 12, prescriptionEnabled: true, leftDiopter: 4, rightDiopter: -4 });
  assert.ok(cal.comfortScore < 35, `score was ${cal.comfortScore}`);
  assert.equal(cal.comfortRating, 'Fatiguing');
  assert.ok(cal.safeWidthPct < 60);
  for (const code of ['ipd-offset', 'eye-relief-close', 'prescription-inserts', 'anisometropia', 'comfort-low']) {
    assert.ok(cal.warningCodes.includes(code), code);
  }
  assert.ok(cal.warnings.length >= 5);
});

test('moderate deviations still rate Comfortable while severe deviations rate Strained or worse', () => {
  const moderate = computeOpticalCalibration({ ipdMm: 72 });
  assert.equal(moderate.comfortRating, 'Comfortable');
  const severe = computeOpticalCalibration({ ipdMm: 78, eyeReliefMm: 12, prescriptionEnabled: true, leftDiopter: 4, rightDiopter: 4 });
  assert.ok(['Strained', 'Fatiguing'].includes(severe.comfortRating), severe.comfortRating);
  assert.ok(severe.comfortScore < moderate.comfortScore);
});

test('computeOpticalCalibration is deterministic and returns fresh mutable arrays', () => {
  const a = computeOpticalCalibration({ ipdMm: 78 });
  const b = computeOpticalCalibration({ ipdMm: 78 });
  assert.deepEqual(a, b);
  a.warnings.push('mutated');
  a.warningCodes.push('mutated');
  const c = computeOpticalCalibration({ ipdMm: 78 });
  assert.equal(c.warnings.includes('mutated'), false);
  assert.equal(c.warningCodes.includes('mutated'), false);
});

/* ── computeOpticalPreviewModel ────────────────────────────────────────────── */

test('preview model centres two symmetric lenses at nominal calibration', () => {
  const model = computeOpticalPreviewModel(computeOpticalCalibration({}), { width: 640, height: 300 });
  assert.equal(model.width, 640);
  assert.equal(model.height, 300);
  assert.equal(model.barOffsetPx, 0);
  assert.equal(model.insertScale, 1);
  assert.equal(model.lensCenters.left.y, model.lensCenters.right.y);
  assert.ok(model.lensCenters.left.x < 320);
  assert.ok(model.lensCenters.right.x > 320);
  approx(model.lensCenters.left.x + model.lensCenters.right.x, 640, 0.2);
  approx(320 - model.lensCenters.left.x, model.lensCenters.right.x - 320, 0.11);
});

test('preview model shifts the Vernier bar with IPD and injects anisometropia only with inserts', () => {
  const wide = computeOpticalPreviewModel({ ipdMm: 72 }, { width: 640, height: 300 });
  assert.ok(wide.barOffsetPx > 0);
  approx(wide.barOffsetPx, 8 * 2.4, 0.05);
  const uneven = computeOpticalPreviewModel({ ipdMm: 64, prescriptionEnabled: true, leftDiopter: -2, rightDiopter: 2 }, { width: 640, height: 300 });
  approx(uneven.barOffsetPx, 4 * 2.5, 0.05);
  const unevenOff = computeOpticalPreviewModel({ ipdMm: 64, prescriptionEnabled: false, leftDiopter: -2, rightDiopter: 2 }, { width: 640, height: 300 });
  assert.equal(unevenOff.barOffsetPx, 0);
});

test('preview model safe frame matches safe viewport percentages and clamps canvas size', () => {
  const cal = computeOpticalCalibration({ ipdMm: 72, eyeReliefMm: 21, prescriptionEnabled: true, leftDiopter: 2, rightDiopter: 2 });
  const model = computeOpticalPreviewModel(cal, { width: 800, height: 400 });
  approx(model.safeFrame.x, 800 * cal.safeViewport.insetXPct / 100, 0.11);
  approx(model.safeFrame.y, 400 * cal.safeViewport.insetYPct / 100, 0.11);
  approx(model.safeFrame.width, 800 * cal.safeViewport.widthPct / 100, 0.11);
  approx(model.safeFrame.height, 400 * cal.safeViewport.heightPct / 100, 0.11);
  assert.ok(model.safeFrame.x + model.safeFrame.width <= 800);
  assert.ok(model.safeFrame.y + model.safeFrame.height <= 400);
  const tiny = computeOpticalPreviewModel({}, { width: 10, height: 10 });
  assert.equal(tiny.width, 240);
  assert.equal(tiny.height, 140);
  const huge = computeOpticalPreviewModel({}, { width: 9000, height: 9000 });
  assert.equal(huge.width, 1920);
  assert.equal(huge.height, 1080);
});

/* ── Markup builder ────────────────────────────────────────────────────────── */

test('markup renders two tabs, all six orbs, four scenes and the optics canvas', () => {
  const html = buildSmartHomeCalibrationMarkup({ tab: 'smarthome' });
  assert.match(html, /data-shc-root/);
  assert.match(html, /role="tablist"/);
  assert.match(html, /data-shc-tab="smarthome"/);
  assert.match(html, /data-shc-tab="optics"/);
  assert.equal((html.match(/data-shc-orb="/g) || []).length, 6);
  assert.equal((html.match(/data-shc-scene="/g) || []).length, 4);
  assert.match(html, /data-shc-canvas/);
  assert.match(html, /1920×1200/);
  assert.match(html, /70° FOV/);
  assert.match(html, /32 PPD/);
  assert.match(html, /data-shc-panel="optics" hidden/);
  assert.equal(/data-shc-panel="smarthome" hidden/.test(html), false);
});

test('markup pins every orb to its device wall coordinates', () => {
  const html = buildSmartHomeCalibrationMarkup({ tab: 'smarthome' });
  for (const device of DEFAULT_SMART_DEVICES) {
    assert.ok(html.includes(`data-shc-entity="${device.entityId}"`), device.entityId);
    assert.ok(html.includes(`left:${device.x}%;top:${device.y}%`), `${device.name} style`);
  }
  assert.equal((html.match(/left:\d+%;top:\d+%/g) || []).length, 6);
});

test('markup shows the optics panel and enables diopter sliders when inserts are on', () => {
  const offHtml = buildSmartHomeCalibrationMarkup({ tab: 'optics', calibration: { prescriptionEnabled: false } });
  assert.match(offHtml, /data-shc-panel="optics">/);
  assert.match(offHtml, /data-shc-panel="smarthome" hidden/);
  assert.match(offHtml, /id="shc-tab-optics"[^>]*aria-selected="true"/);
  assert.equal((offHtml.match(/data-shc-diopter[^>]*disabled/g) || []).length, 2);
  assert.equal((offHtml.match(/data-shc-input="ipdMm"/g) || []).length, 1);
  assert.match(offHtml, /min="52" max="78"/);
  assert.match(offHtml, /min="12" max="24"/);

  const onHtml = buildSmartHomeCalibrationMarkup({ tab: 'optics', calibration: { prescriptionEnabled: true, leftDiopter: 2, rightDiopter: 2 } });
  assert.equal((onHtml.match(/data-shc-diopter[^>]*disabled/g) || []).length, 0);
  assert.match(onHtml, /data-shc-input="prescriptionEnabled" checked/);
  assert.match(onHtml, /Prescription inserts active/);
  assert.equal(/no warnings/.test(onHtml), false);
});

test('markup renders no lock prompt by default and a confirmation dialog when pending', () => {
  const clean = buildSmartHomeCalibrationMarkup({ tab: 'smarthome' });
  assert.equal(/data-shc-pending-lock/.test(clean), false);
  assert.equal(/data-shc-action="confirm-lock"/.test(clean), false);

  const pending = buildSmartHomeCalibrationMarkup({ tab: 'smarthome', pendingLock: 'lock.front_door_smart_lock' });
  assert.match(pending, /data-shc-pending-lock="lock\.front_door_smart_lock"/);
  assert.match(pending, /role="alertdialog"/);
  assert.match(pending, /Unlock Front Door Smart Lock\?/);
  assert.match(pending, /data-shc-action="confirm-lock"/);
  assert.match(pending, /data-shc-action="cancel-lock"/);
  assert.match(pending, /Matter security/);
});

test('markup escapes hostile device names and scene labels', () => {
  const hostile = [{
    entityId: 'light.evil"><script>',
    name: '<img src=x onerror=alert(1)>',
    room: '"><b>',
    kind: 'light',
    integration: '<script>',
    x: 10,
    y: 20,
    on: true,
    brightness: 50,
    temperature: 21,
    state: 'on',
  }];
  const html = buildSmartHomeCalibrationMarkup({ tab: 'smarthome', devices: hostile });
  assert.equal(html.includes('<script>'), false);
  assert.equal(html.includes('<img src=x'), false);
  assert.ok(html.includes('&lt;img src=x onerror=alert(1)&gt;'));
  assert.match(html, /&lt;script&gt;/);
});

test('markup applies the reduced-motion class only when requested', () => {
  assert.match(buildSmartHomeCalibrationMarkup({ reducedMotion: true }), /class="shc-lab shc-reduced-motion"/);
  assert.equal(/shc-reduced-motion/.test(buildSmartHomeCalibrationMarkup({ reducedMotion: false })), false);
});

test('markup on optics tab renders calibration metric hooks and warning list', () => {
  const html = buildSmartHomeCalibrationMarkup({ tab: 'optics' });
  for (const key of ['eyeBoxShiftPx', 'eyeBoxShiftMm', 'stereoConvergenceDeg', 'effectiveFovDeg', 'comfortRating', 'comfortScore', 'safeWidthPct', 'safeHeightPct', 'safeWidthPx', 'safeHeightPx', 'insertShrinkPct', 'eyeBoxMarginMm']) {
    assert.ok(html.includes(`data-shc-cal="${key}"`), key);
  }
  assert.match(html, /data-shc-warnings/);
  assert.match(html, /Eye box centred · HUD corners safe · no warnings/);
  assert.match(html, /data-shc-action="reset-calibration"/);
});

/* ── Canvas drawing & stylesheet injection ─────────────────────────────────── */

test('drawOpticalPreview returns false for missing canvases or unavailable 2D context', () => {
  assert.equal(drawOpticalPreview(null, {}), false);
  assert.equal(drawOpticalPreview({}, {}), false);
  assert.equal(drawOpticalPreview(createMockCanvas(() => null), {}), false);
  assert.equal(drawOpticalPreview(createMockCanvas(() => { throw new Error('no ctx'); }), {}), false);
});

test('drawOpticalPreview paints backdrop, lenses, Vernier bars and safe HUD frame', () => {
  const { ctx, calls } = createMockCtx();
  const canvas = createMockCanvas(() => ctx);
  assert.equal(drawOpticalPreview(canvas, computeOpticalCalibration({ ipdMm: 72 })), true);
  for (const op of ['fillRect', 'strokeRect', 'arc', 'fillText', 'beginPath', 'stroke']) {
    assert.ok(calls.includes(op), `expected ctx.${op}`);
  }
  assert.ok(calls.includes('createLinearGradient') || calls.includes('createRadialGradient'));
  assert.ok(calls.filter((name) => name === 'fillText').length >= 4);
});

test('drawOpticalPreview handles prescription inserts and reduced motion labels', () => {
  const { ctx, calls } = createMockCtx();
  const canvas = createMockCanvas(() => ctx);
  const cal = computeOpticalCalibration({ prescriptionEnabled: true, leftDiopter: 3, rightDiopter: 3, eyeReliefMm: 21 });
  assert.equal(drawOpticalPreview(canvas, cal, { reducedMotion: true }), true);
  assert.ok(calls.includes('createRadialGradient'));
  assert.ok(calls.filter((name) => name === 'arc').length >= 6, 'insert rings add arcs');
});

test('ensureSmartHomeCalibrationStyles injects the scoped stylesheet once', () => {
  const doc = createMockDocument();
  const style = ensureSmartHomeCalibrationStyles(doc, doc.head);
  assert.ok(style);
  assert.equal(style.id, SMART_HOME_CALIBRATION_STYLE_ID);
  assert.equal(style.textContent, SMART_HOME_CALIBRATION_CSS);
  assert.equal(doc._headChildren.length, 1);
  const again = ensureSmartHomeCalibrationStyles(doc, doc.head);
  assert.equal(again, style);
  assert.equal(doc._headChildren.length, 1);
});

test('ensureSmartHomeCalibrationStyles is a headless-safe no-op without a document', () => {
  assert.equal(ensureSmartHomeCalibrationStyles(null, null), null);
  assert.equal(ensureSmartHomeCalibrationStyles({}, null), null);
});

/* ── Mount lifecycle & controller ──────────────────────────────────────────── */

test('mountSmartHomeCalibrationDemo returns null for invalid targets', () => {
  assert.equal(mountSmartHomeCalibrationDemo(null), null);
  assert.equal(mountSmartHomeCalibrationDemo({}), null);
  assert.equal(mountSmartHomeCalibrationDemo('#missing-container'), null);
});

test('mount renders markup, injects styles and returns the full controller surface', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow() });
  assert.ok(controller);
  assert.equal(controller.destroyed, false);
  assert.equal(doc._headChildren.length, 1);
  assert.match(target.innerHTML, /data-shc-root/);
  assert.equal(target.innerHTML.includes(SMART_HOME_CALIBRATION_STYLE_ID), false, 'stylesheet lives in head, not inline');
  for (const method of ['setTab', 'toggleDevice', 'applyScene', 'setCalibration', 'getState', 'render', 'destroy']) {
    assert.equal(typeof controller[method], 'function', method);
  }
  const state = controller.getState();
  assert.equal(state.tab, DEFAULT_CALIBRATION_TAB);
  assert.equal(state.devices.length, 6);
  assert.equal(state.devices[0].state, 'on');
  assert.equal(state.calibration.comfortScore, 100);
  assert.equal(state.pendingLock, null);
  controller.destroy();
});

test('controller setTab switches tabs, rerenders and rejects invalid tabs', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow() });
  assert.equal(controller.setTab('optics'), 'optics');
  assert.equal(controller.getState().tab, 'optics');
  assert.match(target.innerHTML, /data-shc-panel="optics">/);
  assert.equal(controller.setTab('bogus'), null);
  assert.equal(controller.getState().tab, 'optics');
  assert.equal(controller.setTab('smarthome'), 'smarthome');
  assert.equal(controller.getState().tab, 'smarthome');
  controller.destroy();
});

test('controller toggleDevice flips a light and clears any active scene', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow(), sceneId: 'MORNING_FOCUS' });
  assert.equal(controller.getState().sceneId, 'MORNING_FOCUS');
  const result = controller.toggleDevice('light.ceiling_lights');
  assert.equal(result.ok, true);
  assert.equal(result.device.on, false);
  assert.equal(controller.getState().sceneId, null);
  assert.equal(byId(controller.getState().devices, 'light.ceiling_lights').on, false);
  assert.equal(controller.toggleDevice('light.nope').ok, false);
  assert.equal(controller.toggleDevice('light.nope').reason, 'unknown-device');
  controller.destroy();
});

test('controller gates the smart lock behind pendingLock until confirmLock is called', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow() });
  const blocked = controller.toggleDevice('lock.front_door_smart_lock');
  assert.equal(blocked.ok, false);
  assert.equal(blocked.requiresConfirmation, true);
  assert.equal(blocked.reason, 'confirmation-required');
  assert.equal(controller.getState().pendingLock, 'lock.front_door_smart_lock');
  assert.equal(byId(controller.getState().devices, 'lock.front_door_smart_lock').locked, true);
  assert.match(target.innerHTML, /data-shc-pending-lock="lock\.front_door_smart_lock"/);

  const confirmed = controller.confirmLock();
  assert.equal(confirmed.ok, true);
  assert.equal(confirmed.device.locked, false);
  assert.equal(controller.getState().pendingLock, null);
  assert.equal(byId(controller.getState().devices, 'lock.front_door_smart_lock').state, 'unlocked');
  assert.equal(/data-shc-pending-lock/.test(target.innerHTML), false);
  controller.destroy();
});

test('controller cancelLock dismisses the prompt without touching the lock', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow() });
  controller.toggleDevice('lock.front_door_smart_lock');
  const cancelled = controller.cancelLock();
  assert.equal(cancelled.ok, true);
  assert.equal(cancelled.cancelled, true);
  assert.equal(controller.getState().pendingLock, null);
  assert.equal(byId(controller.getState().devices, 'lock.front_door_smart_lock').locked, true);
  assert.equal(controller.confirmLock().ok, false);
  assert.equal(controller.confirmLock().reason, 'no-pending-lock');
  controller.destroy();
});

test('controller applyScene updates devices, clears pending lock and reports dimming', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow() });
  controller.toggleDevice('lock.front_door_smart_lock');
  assert.equal(controller.getState().pendingLock, 'lock.front_door_smart_lock');
  const result = controller.applyScene('HYPER_GAMING');
  assert.equal(result.ok, true);
  assert.equal(result.sceneId, 'HYPER_GAMING');
  assert.equal(result.dimming, 4);
  const state = controller.getState();
  assert.equal(state.sceneId, 'HYPER_GAMING');
  assert.equal(state.pendingLock, null);
  assert.equal(byId(state.devices, 'light.ceiling_lights').brightness, 70);
  assert.equal(byId(state.devices, 'lock.front_door_smart_lock').locked, true);
  assert.match(target.innerHTML, /data-shc-scene="HYPER_GAMING"[^>]*aria-pressed="true"/);
  const bad = controller.applyScene('NOPE');
  assert.equal(bad.ok, false);
  assert.equal(bad.reason, 'unknown-scene');
  assert.equal(controller.getState().sceneId, 'HYPER_GAMING');
  controller.destroy();
});

test('controller setCalibration recomputes optical output live and clamps inputs', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow(), tab: 'optics' });
  const updated = controller.setCalibration({ ipdMm: 72, eyeReliefMm: 20 });
  assert.equal(updated.ipdMm, 72);
  assert.equal(updated.eyeReliefMm, 20);
  assert.ok(updated.eyeBoxShiftPx > 0);
  assert.ok(updated.safeWidthPct < 94);
  const rx = controller.setCalibration({ prescriptionEnabled: true, leftDiopter: 3, rightDiopter: 3 });
  assert.equal(rx.prescriptionEnabled, true);
  assert.ok(rx.insertShrinkPct > 0);
  assert.ok(rx.warnings.some((w) => /Prescription inserts active/.test(w)));
  const clamped = controller.setCalibration({ eyeReliefMm: 1, ipd: 70, prescription: false });
  assert.equal(clamped.ipdMm, 70);
  assert.equal(clamped.eyeReliefMm, 12);
  assert.equal(clamped.prescriptionEnabled, false);
  controller.destroy();
});

test('controller getState returns defensive copies of devices and calibration', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow() });
  const first = controller.getState();
  first.devices[0].name = 'HACKED';
  first.devices[0].on = false;
  first.calibration.ipdMm = 1;
  first.calibration.safeViewport.widthPct = 1;
  first.calibration.warnings.push('HACKED');
  const second = controller.getState();
  assert.equal(second.devices[0].name, 'Living Room Hue Strip');
  assert.equal(second.devices[0].on, true);
  assert.equal(second.calibration.ipdMm, 64);
  assert.equal(second.calibration.safeViewport.widthPct, 94);
  assert.equal(second.calibration.warnings.includes('HACKED'), false);
  controller.destroy();
});

test('controller device value methods clamp values and return updated device snapshots', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow() });
  assert.equal(controller.setDeviceBrightness('light.ceiling_lights', 140).device.brightness, 100);
  assert.equal(controller.setDeviceBrightness('light.ceiling_lights', -5).device.on, false);
  assert.equal(controller.setDeviceTemperature('climate.nest_thermostat', 50).device.targetTemperature, 28);
  assert.equal(controller.setBlindsPosition('cover.motorized_blinds', 30).device.position, 30);
  assert.equal(controller.setMediaVolume('media_player.sonos_bose_arc', 77).device.volume, 77);
  assert.equal(controller.setDeviceBrightness('light.nope', 10).ok, false);
  controller.destroy();
});

test('controller click delegation handles tabs, orbs, scenes, confirm, cancel and reset', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow() });
  clickAction(target, 'set-tab', { 'data-shc-tab': 'optics' });
  assert.equal(controller.getState().tab, 'optics');
  clickAction(target, 'set-prescription');
  clickAction(target, 'reset-calibration');
  clickAction(target, 'set-tab', { 'data-shc-tab': 'smarthome' });
  clickAction(target, 'apply-scene', { 'data-shc-scene': 'CINEMA_NIGHT' });
  assert.equal(controller.getState().sceneId, 'CINEMA_NIGHT');
  assert.equal(byId(controller.getState().devices, 'light.ceiling_lights').brightness, 5);

  clickAction(target, 'toggle-device', { 'data-shc-entity': 'light.ceiling_lights' });
  assert.equal(byId(controller.getState().devices, 'light.ceiling_lights').on, false);

  clickAction(target, 'toggle-device', { 'data-shc-entity': 'lock.front_door_smart_lock' });
  assert.equal(controller.getState().pendingLock, 'lock.front_door_smart_lock');
  clickAction(target, 'cancel-lock');
  assert.equal(controller.getState().pendingLock, null);
  clickAction(target, 'toggle-device', { 'data-shc-entity': 'lock.front_door_smart_lock' });
  clickAction(target, 'confirm-lock');
  assert.equal(byId(controller.getState().devices, 'lock.front_door_smart_lock').locked, false);
  controller.destroy();
});

test('controller input delegation updates device sliders and calibration sliders', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow(), tab: 'optics' });
  inputAction(target, 'set-brightness', { 'data-shc-entity': 'light.ceiling_lights' }, { value: '88' });
  assert.equal(byId(controller.getState().devices, 'light.ceiling_lights').brightness, 88);
  inputAction(target, 'set-temp', { 'data-shc-entity': 'climate.nest_thermostat' }, { value: '24.5' });
  assert.equal(byId(controller.getState().devices, 'climate.nest_thermostat').targetTemperature, 24.5);
  inputAction(target, 'set-blind', { 'data-shc-entity': 'cover.motorized_blinds' }, { value: '40' });
  assert.equal(byId(controller.getState().devices, 'cover.motorized_blinds').position, 40);
  inputAction(target, 'set-volume', { 'data-shc-entity': 'media_player.sonos_bose_arc' }, { value: '65' });
  assert.equal(byId(controller.getState().devices, 'media_player.sonos_bose_arc').volume, 65);

  inputAction(target, 'set-ipd', {}, { value: '71' });
  assert.equal(controller.getState().calibration.ipdMm, 71);
  inputAction(target, 'set-eye-relief', {}, { value: '21' });
  assert.equal(controller.getState().calibration.eyeReliefMm, 21);
  inputAction(target, 'set-prescription', {}, { checked: true });
  assert.equal(controller.getState().calibration.prescriptionEnabled, true);
  inputAction(target, 'set-left-diopter', {}, { value: '3.5' });
  inputAction(target, 'set-right-diopter', {}, { value: '-2' });
  const cal = controller.getState().calibration;
  assert.equal(cal.leftDiopter, 3.5);
  assert.equal(cal.rightDiopter, -2);
  assert.equal(cal.anisometropia, 5.5);
  inputAction(target, 'set-prescription', {}, { checked: false });
  assert.equal(controller.getState().calibration.prescriptionEnabled, false);
  controller.destroy();
});

test('controller draws the optics canvas on mount and when switching to the optics tab', () => {
  const doc = createMockDocument();
  const { ctx, calls } = createMockCtx();
  const canvas = createMockCanvas(() => ctx);
  const target = createMockTarget(doc, { canvas });
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow(), tab: 'optics' });
  assert.ok(calls.includes('fillRect'));
  assert.ok(calls.includes('strokeRect'));
  assert.match(canvas.attrs['aria-label'] || canvas.getAttribute('aria-label'), /IPD 64\.0 millimetres/);
  const before = calls.length;
  controller.setCalibration({ ipdMm: 74, prescriptionEnabled: true, leftDiopter: 2, rightDiopter: 2 });
  assert.ok(calls.length > before, 're-rendered preview after calibration change');
  controller.setTab('smarthome');
  assert.match(target.innerHTML, /data-shc-panel="optics" hidden/);
  controller.destroy();
});

test('controller syncs live DOM readouts and safe bars in place', () => {
  const doc = createMockDocument();
  const readouts = [
    { key: 'safeWidthPct', textContent: '' },
    { key: 'comfortRating', textContent: '' },
  ].map((entry) => ({
    textContent: entry.textContent,
    getAttribute(name) { return name === 'data-shc-cal' ? entry.key : null; },
  }));
  const bars = [{ key: 'width', style: {}, getAttribute: (n) => (n === 'data-shc-safe-bar' ? 'width' : null) }];
  const warnings = [{ innerHTML: '' }];
  const live = [{ textContent: '' }];
  const target = createMockTarget(doc, {
    qaMap: {
      '[data-shc-cal]': readouts,
      '[data-shc-safe-bar]': bars,
      '[data-shc-warnings]': warnings,
      '[data-shc-cal-live]': live,
    },
  });
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow(), tab: 'optics' });
  assert.equal(readouts[0].textContent, '94.0%');
  assert.equal(readouts[1].textContent, 'Optimal');
  assert.equal(bars[0].style.width, '94%');
  assert.match(live[0].textContent, /IPD 64\.0 mm/);
  controller.setCalibration({ ipdMm: 74, prescriptionEnabled: true, leftDiopter: 4, rightDiopter: 4 });
  assert.notEqual(readouts[0].textContent, '94.0%');
  assert.notEqual(readouts[1].textContent, 'Optimal');
  assert.match(warnings[0].innerHTML, /Prescription inserts active/);
  assert.match(live[0].textContent, /IPD 74\.0 mm/);
  controller.destroy();
});

test('controller honors prefers-reduced-motion via matchMedia and explicit option', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow({ reducedMotion: true }) });
  assert.equal(controller.reducedMotion, true);
  assert.equal(controller.getState().reducedMotion, true);
  assert.match(target.innerHTML, /shc-lab shc-reduced-motion/);
  controller.destroy();

  const target2 = createMockTarget(createMockDocument());
  const forced = mountSmartHomeCalibrationDemo(target2, { window: createFakeWindow({ reducedMotion: true }), reducedMotion: false });
  assert.equal(forced.reducedMotion, false);
  assert.equal(/shc-reduced-motion/.test(target2.innerHTML), false);
  forced.destroy();
});

test('controller accepts initial devices, scene, calibration and tab options', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const customDevices = [
    { entityId: 'light.desk', name: 'Desk Lamp', kind: 'light', x: 30, y: 40, on: false, brightness: 0, temperature: 20 },
    { entityId: 'lock.side_door', name: 'Side Door', kind: 'lock', x: 70, y: 40, locked: true, temperature: 20 },
  ];
  const controller = mountSmartHomeCalibrationDemo(target, {
    window: createFakeWindow(),
    tab: 'optics',
    devices: customDevices,
    sceneId: 'MORNING_FOCUS',
    calibration: { ipdMm: 70, eyeReliefMm: 16 },
  });
  const state = controller.getState();
  assert.equal(state.tab, 'optics');
  assert.equal(state.devices.length, 2);
  assert.equal(state.sceneId, 'MORNING_FOCUS');
  assert.equal(byId(state.devices, 'light.desk').brightness, 85, 'custom device receives scene');
  assert.equal(byId(state.devices, 'lock.side_door').requiresConfirmation, true, 'custom lock is gated');
  assert.equal(state.calibration.ipdMm, 70);
  assert.equal(state.calibration.eyeReliefMm, 16);
  const blocked = controller.toggleDevice('lock.side_door');
  assert.equal(blocked.requiresConfirmation, true);
  controller.destroy();
});

test('controller destroy clears markup, removes listeners and makes methods safe no-ops', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow() });
  assert.ok((target._listeners.get('click') || []).length > 0);
  assert.equal(controller.destroy(), true);
  assert.equal(controller.destroy(), false, 'second destroy is a no-op');
  assert.equal(controller.destroyed, true);
  assert.equal(target.innerHTML, '');
  assert.equal((target._listeners.get('click') || []).length, 0);
  assert.equal((target._listeners.get('input') || []).length, 0);
  assert.equal(controller.render(), false);
  assert.equal(controller.setTab('optics'), null);
  assert.equal(controller.toggleDevice('light.ceiling_lights').reason, 'destroyed');
  assert.equal(controller.applyScene('ALL_OFF').reason, 'destroyed');
  assert.equal(controller.setCalibration({ ipdMm: 70 }), null);
  assert.equal(controller.getState().destroyed, true);
  // Events fired after destroy must not throw or mutate state.
  clickAction(target, 'set-tab', { 'data-shc-tab': 'optics' });
  assert.equal(target.innerHTML, '');
});

test('mounting twice in the same container tears down the previous controller', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const first = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow() });
  const second = mountSmartHomeCalibrationDemo(target, { window: createFakeWindow(), tab: 'optics' });
  assert.equal(first.destroyed, true);
  assert.equal(second.destroyed, false);
  assert.equal(second.getState().tab, 'optics');
  assert.equal(doc._headChildren.length, 1, 'stylesheet is still injected only once');
  second.destroy();
});
