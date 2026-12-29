// Blood Aura — Compute Puck Companion Remote Simulator & LAN Companion tests.
// Covers module hygiene, LAN host / PIN / beam URL validation, canonical wire
// envelopes for every Android companion message type, session controller state
// transitions, sequence numbering, packet log capping, trackpad clamping &
// inertia, quick controls (dimming / volume / refresh / modes / voice),
// markup escaping, canvas rendering and the mock-DOM mount / destroy lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import defaultMount, {
  PUCK_COMPANION_STYLE_ID,
  PUCK_COMPANION_CSS,
  PACKET_LOG_LIMIT,
  PAIRING_PIN_LENGTH,
  SESSION_STATES,
  REMOTE_ENVELOPE_TYPES,
  QUICK_CONTROL_TYPES,
  SUPPORTED_REFRESH_RATES,
  TAP_KINDS,
  KEY_MODIFIERS,
  TRACKPAD_DELTA_LIMIT,
  TRACKPAD_SCROLL_LIMIT,
  TRACKPAD_INERTIA_START_SPEED,
  DEMO_SESSION_ID,
  DEMO_HOST,
  SPATIAL_MODES,
  SPATIAL_MODE_ORDER,
  DEFAULT_MODE_ID,
  validateLanHost,
  validatePairingPin,
  validateBeamUrl,
  normalizeTapKind,
  normalizeModifiers,
  clampTrackpadDelta,
  resolveSpatialMode,
  supportsRefreshRate,
  canonicalizeRemotePayload,
  buildRemoteEnvelope,
  createInertiaState,
  stepTrackpadInertia,
  createCompanionSessionController,
  buildPuckCompanionMarkup,
  drawPuckTouchpad,
  ensurePuckCompanionStyles,
  mountPuckCompanionWeb,
} from '../site/js/puck-companion-web.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/puck-companion-web.js');
const jsSource = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, epsilon = 1e-6) => {
  assert.ok(Math.abs(actual - expected) <= epsilon, `expected ${actual} to be within ${epsilon} of ${expected}`);
};

/* ── Headless DOM mocks ───────────────────────────────────────────────────── */

function createMockDocument() {
  const headChildren = [];
  const listeners = new Map();
  const doc = {
    activeElement: null,
    hidden: false,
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
    dispatch(type, event = {}) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    _listeners: listeners,
    _headChildren: headChildren,
  };
  return doc;
}

function createClassList() {
  const set = new Set();
  return {
    add(name) { set.add(name); },
    remove(name) { set.delete(name); },
    toggle(name, force) {
      if (force === undefined) {
        if (set.has(name)) set.delete(name);
        else set.add(name);
      } else if (force) set.add(name);
      else set.delete(name);
    },
    contains(name) { return set.has(name); },
    _set: set,
  };
}

function makeEl(attrs = {}) {
  const listeners = new Map();
  const el = {
    attrs: { ...attrs },
    style: {},
    textContent: '',
    innerHTML: '',
    value: '',
    disabled: false,
    classList: createClassList(),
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
      const m = /^\[([^\]="]+)(?:="([^"]*)")?\]$/.exec(sel);
      if (!m) return null;
      const [, attr, value] = m;
      if (!(attr in this.attrs)) return null;
      if (value !== undefined && this.attrs[attr] !== value) return null;
      return this;
    },
    dispatch(type, event = {}) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    _listeners: listeners,
  };
  return el;
}

function createActionNode(attrs = {}) {
  return makeEl(attrs);
}

function createFieldNode(name, value) {
  const node = makeEl({ 'data-pcw-input': name });
  node.value = value;
  return node;
}

function createMockContainer(doc, { canvas = null, refs = {}, all = {} } = {}) {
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
      if (sel === '[data-pcw-canvas]' && canvas) return canvas;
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

function createMockCanvas(ctxFactory = () => null) {
  const listeners = new Map();
  return {
    width: 0,
    height: 0,
    clientWidth: 0,
    clientHeight: 0,
    style: {},
    attrs: {},
    getContext() { return ctxFactory(); },
    getBoundingClientRect() { return { left: 0, top: 0, width: 820, height: 360 }; },
    setPointerCapture() {},
    releasePointerCapture() {},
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
    dispatch(type, event = {}) {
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

function createCompanionHarness(doc = createMockDocument()) {
  const mockCtx = createMockCtx();
  const canvas = createMockCanvas(() => mockCtx.ctx);
  const refs = {
    '[data-pcw-root]': makeEl({ 'data-pcw-root': '' }),
    '[data-pcw-connection]': makeEl({ 'data-pcw-connection': '' }),
    '[data-pcw-notice]': makeEl({ 'data-pcw-notice': '' }),
    '[data-pcw-input="host"]': makeEl({ 'data-pcw-input': 'host' }),
    '[data-pcw-input="pin"]': makeEl({ 'data-pcw-input': 'pin' }),
    '[data-pcw-input="keyboard"]': makeEl({ 'data-pcw-input': 'keyboard' }),
    '[data-pcw-input="beam-url"]': makeEl({ 'data-pcw-input': 'beam-url' }),
    '[data-pcw-input="dimming"]': makeEl({ 'data-pcw-input': 'dimming' }),
    '[data-pcw-dimming-out]': makeEl({ 'data-pcw-dimming-out': '' }),
    '[data-pcw-input="volume"]': makeEl({ 'data-pcw-input': 'volume' }),
    '[data-pcw-volume-out]': makeEl({ 'data-pcw-volume-out': '' }),
    '[data-pcw-volume-bar]': makeEl({ 'data-pcw-volume-bar': '' }),
    '[data-pcw-action="voice-orb"]': makeEl({ 'data-pcw-action': 'voice-orb' }),
    '[data-pcw-voice-label]': makeEl({ 'data-pcw-voice-label': '' }),
    '[data-pcw-packet-count]': makeEl({ 'data-pcw-packet-count': '' }),
    '[data-pcw-packet-json]': makeEl({ 'data-pcw-packet-json': '' }),
    '[data-pcw-packet-list]': makeEl({ 'data-pcw-packet-list': '' }),
    '[data-pcw-session]': makeEl({ 'data-pcw-session': '' }),
    '[data-pcw-inertia-state]': makeEl({ 'data-pcw-inertia-state': '' }),
    '[data-pcw-gesture-label]': makeEl({ 'data-pcw-gesture-label': '' }),
    '[data-pcw-action="disconnect"]': makeEl({ 'data-pcw-action': 'disconnect' }),
    '[data-pcw-canvas]': canvas,
  };
  const all = {
    '[data-pcw-pip]': Array.from({ length: 6 }, (_, i) => makeEl({ 'data-pcw-pip': String(i) })),
    '[data-pcw-action="set-refresh"]': SUPPORTED_REFRESH_RATES.map((hz) => makeEl({
      'data-pcw-action': 'set-refresh',
      'data-pcw-refresh': String(hz),
    })),
    '[data-pcw-action="set-mode"]': SPATIAL_MODE_ORDER.map((id) => makeEl({
      'data-pcw-action': 'set-mode',
      'data-pcw-mode': id,
    })),
  };
  const container = createMockContainer(doc, { canvas, refs, all });
  return { doc, canvas, mockCtx, refs, all, container };
}

function clickAction(container, action, extraAttrs = {}) {
  const target = createActionNode({ 'data-pcw-action': action, ...extraAttrs });
  container.dispatch('click', { target, preventDefault() {} });
}

function inputField(container, name, value, type = 'input') {
  const target = createFieldNode(name, value);
  container.dispatch(type, { target, preventDefault() {} });
}

function keyField(container, name, key, value = '') {
  const target = createFieldNode(name, value);
  container.dispatch('keydown', { target, key, preventDefault() {} });
}

function createTransport() {
  return {
    sent: [],
    closed: 0,
    failNext: false,
    send(json, envelope) {
      if (this.failNext) {
        this.failNext = false;
        throw new Error('socket offline');
      }
      this.sent.push({ json, envelope });
    },
    close() {
      this.closed += 1;
    },
  };
}

/* ── Module hygiene ───────────────────────────────────────────────────────── */

test('module exists, is zero-dependency and exports the full companion API', () => {
  assert.equal(existsSync(JS_PATH), true);
  assert.ok(statSync(JS_PATH).size > 12000);
  const matches = [...jsSource.matchAll(/\b(?:from|import)\s*\(?\s*['"](\.[^'"]+)['"]\s*\)?/g)];
  assert.equal(matches.length, 0, `unexpected relative module specifier: ${matches.map((m) => m[0]).join(', ')}`);
  assert.doesNotMatch(jsSource, /^\s*import\b/m);
  assert.doesNotMatch(jsSource, /getElementById\(\s*['"][\w-]+['"]\s*\)/);
  assert.doesNotMatch(jsSource, /<script\b/i);
  for (const name of [
    'validateLanHost',
    'validatePairingPin',
    'buildRemoteEnvelope',
    'validateBeamUrl',
    'createCompanionSessionController',
    'mountPuckCompanionWeb',
    'buildPuckCompanionMarkup',
    'drawPuckTouchpad',
    'ensurePuckCompanionStyles',
  ]) {
    assert.match(jsSource, new RegExp(`export (?:async )?function ${name}\\b`), `${name} exported`);
  }
  assert.equal(defaultMount, mountPuckCompanionWeb);
  assert.equal(PACKET_LOG_LIMIT, 40);
  assert.equal(PAIRING_PIN_LENGTH, 6);
  assert.deepEqual([...REMOTE_ENVELOPE_TYPES], [
    'trackpad_delta',
    'keyboard_text',
    'execute_aura_command',
    'beam_url',
    'quick_control',
    'ping',
  ]);
  assert.deepEqual([...QUICK_CONTROL_TYPES], ['dimming', 'volume', 'refresh_rate', 'mode', 'voice']);
  assert.deepEqual([...SUPPORTED_REFRESH_RATES], [72, 90, 120]);
  assert.deepEqual([...TAP_KINDS], ['none', 'tap', 'double_tap', 'long_press', 'right_click', 'two_finger_tap']);
  assert.deepEqual([...KEY_MODIFIERS], ['shift', 'ctrl', 'alt', 'meta', 'fn']);
  assert.equal(SPATIAL_MODES.length, 5);
  assert.deepEqual([...SPATIAL_MODE_ORDER], [
    'command_center',
    'imax_cinema',
    'hyper_gaming',
    'focus_pod',
    'spatial_party',
  ]);
  assert.equal(DEFAULT_MODE_ID, 'command_center');
  assert.equal(SPATIAL_MODES.find((m) => m.id === 'spatial_party').label, 'Spatial Sandbox');
});

test('PUCK_COMPANION_CSS is scoped obsidian glass, mobile-first and reference-free', () => {
  assert.equal(typeof PUCK_COMPANION_CSS, 'string');
  assert.ok(PUCK_COMPANION_CSS.length > 4000);
  assert.match(PUCK_COMPANION_CSS, /\.pcw-demo\s*\{/);
  assert.match(PUCK_COMPANION_CSS, /\.pcw-puck\s*\{/);
  assert.match(PUCK_COMPANION_CSS, /\.pcw-pad\s*\{/);
  assert.match(PUCK_COMPANION_CSS, /\.pcw-orb\s*\{/);
  assert.match(PUCK_COMPANION_CSS, /prefers-reduced-motion:\s*reduce/);
  assert.match(PUCK_COMPANION_CSS, /@media \(max-width: 760px\)/);
  assert.doesNotMatch(PUCK_COMPANION_CSS, /@import/);
  assert.doesNotMatch(PUCK_COMPANION_CSS, /url\(/);
  assert.equal(ensurePuckCompanionStyles(null), null);
  assert.equal(ensurePuckCompanionStyles({}), null);
  const doc = createMockDocument();
  const first = ensurePuckCompanionStyles(doc);
  const second = ensurePuckCompanionStyles(doc);
  assert.equal(first, second);
  assert.equal(first.id, PUCK_COMPANION_STYLE_ID);
  assert.equal(doc._headChildren.length, 1);
});

/* ── 1. LAN host validation ───────────────────────────────────────────────── */

test('validateLanHost accepts RFC-1918, loopback, localhost and .local mDNS', () => {
  for (const host of [
    '10.0.0.1',
    '10.255.255.254',
    '10.1.2.3',
    '172.16.0.1',
    '172.20.10.2',
    '172.31.255.255',
    '192.168.0.1',
    '192.168.1.42',
    '192.168.255.255',
    '127.0.0.1',
    'localhost',
    'LOCALHOST',
    'aura.local',
    'puck-1.local',
    'x1.local',
    ' 192.168.1.7 ',
    '  AURA.local ',
  ]) {
    assert.equal(validateLanHost(host), true, `expected ${JSON.stringify(host)} to be valid`);
  }
});

test('validateLanHost rejects public IPs, wildcard, schemes, traversal and malformed hosts', () => {
  for (const host of [
    '',
    '   ',
    null,
    undefined,
    42,
    {},
    ['192.168.1.1'],
    '8.8.8.8',
    '1.1.1.1',
    '11.0.0.1',
    '9.255.255.255',
    '172.15.255.255',
    '172.32.0.1',
    '192.167.1.1',
    '192.169.1.1',
    '0.0.0.0',
    '255.255.255.255',
    '127.0.0.2',
    '127.1.0.1',
    '169.254.1.1',
    '224.0.0.1',
    '192.168.1',
    '192.168.1.2.3',
    '192.168.1.256',
    '192.168.01.1',
    '010.0.0.1',
    '10.0.0.999',
    '10.0.0.-1',
    '::1',
    'fe80::1',
    'http://192.168.1.5',
    'https://aura.local',
    '192.168.1.5:8080',
    'localhost:8080',
    '192.168.1.5/path',
    '192.168.1.5/../admin',
    '../192.168.1.5',
    '..%2F192.168.1.5',
    'user@192.168.1.5',
    '192.168.1.5?x=1',
    '192.168.1.5#frag',
    'aura.local/path',
    'aura.local:443',
    'aura.local.',
    '.local',
    'local',
    'aura..local',
    '-aura.local',
    'aura-.local',
    'aura_local.local',
    'aura local',
    'aura\t.local',
    '<script>.local',
    'a'.repeat(254),
  ]) {
    assert.equal(validateLanHost(host), false, `expected ${JSON.stringify(host)} to be rejected`);
  }
});

/* ── 2. PIN validation ────────────────────────────────────────────────────── */

test('validatePairingPin requires exactly 6 ASCII digits', () => {
  for (const pin of ['000000', '123456', '999999', '007001']) {
    assert.equal(validatePairingPin(pin), true, `expected ${pin} valid`);
  }
  for (const pin of [
    '',
    '12345',
    '1234567',
    '12345a',
    'abc123',
    '12 456',
    ' 123456',
    '123456 ',
    '123456\n',
    '١٢٣٤٥٦',
    '１２３４５６',
    '123.45',
    '00000０',
    null,
    undefined,
    123456,
    ['123456'],
    {},
  ]) {
    assert.equal(validatePairingPin(pin), false, `expected ${JSON.stringify(pin)} rejected`);
  }
});

/* ── 3. Beam URL validation ───────────────────────────────────────────────── */

test('validateBeamUrl allows https, http and bloodaura URLs', () => {
  for (const url of [
    'https://example.com',
    'https://example.com/path?q=1#hash',
    'http://192.168.1.5:8080/index.html',
    'HTTP://LOCALHOST:3000',
    'bloodaura://world/cinema',
    'bloodaura://open?url=https%3A%2F%2Fexample.com',
    '  https://example.com/video  ',
  ]) {
    assert.equal(validateBeamUrl(url), true, `expected ${url} allowed`);
  }
});

test('validateBeamUrl blocks dangerous schemes and malformed URLs', () => {
  for (const url of [
    '',
    '   ',
    null,
    undefined,
    42,
    'javascript:alert(1)',
    'JAVASCRIPT:alert(1)',
    'JavaScript:alert(1)',
    '  javascript:alert(1)',
    'java\tscript:alert(1)',
    'java\nscript:alert(1)',
    'data:text/html,<script>alert(1)</script>',
    'DATA:text/html;base64,PHNjcmlwdD4=',
    'file:///etc/passwd',
    'FILE:///C:/Windows/System32/cmd.exe',
    'vbscript:msgbox(1)',
    'blob:https://example.com/uuid',
    'about:blank',
    'ftp://example.com/file',
    'chrome://settings',
    '//example.com/path',
    'example.com',
    '/relative/path',
    'https://',
    'http://',
    'bloodaura://',
    'https:///path',
    'bloodaura:///path',
    'https://exa mple.com',
    'https://example.com/\nnext',
    `https://example.com/${'a'.repeat(2100)}`,
  ]) {
    assert.equal(validateBeamUrl(url), false, `expected ${JSON.stringify(url)} blocked`);
  }
});

/* ── 4. Canonical wire envelopes ──────────────────────────────────────────── */

test('buildRemoteEnvelope emits canonical key-ordered JSON for trackpad_delta', () => {
  const json = buildRemoteEnvelope('trackpad_delta', {
    tapKind: 'Tap',
    fingers: 1,
    scrollDy: 0,
    scrollDx: 0,
    dy: -4,
    dx: 12.34,
    extra: 'ignored',
  }, { sessionId: 'sess-1', seq: 7, timestampMs: 1234 });
  assert.equal(
    json,
    '{"type":"trackpad_delta","sessionId":"sess-1","seq":7,"timestampMs":1234,"payload":{"dx":12.34,"dy":-4,"scrollDx":0,"scrollDy":0,"fingers":1,"tapKind":"tap"}}',
  );
  const parsed = JSON.parse(json);
  assert.deepEqual(Object.keys(parsed), ['type', 'sessionId', 'seq', 'timestampMs', 'payload']);
  assert.deepEqual(Object.keys(parsed.payload), ['dx', 'dy', 'scrollDx', 'scrollDy', 'fingers', 'tapKind']);
  assert.equal(json.includes('extra'), false);
});

test('buildRemoteEnvelope canonicalizes keyboard_text modifiers and key codes', () => {
  const json = buildRemoteEnvelope('keyboard_text', {
    modifiers: ['meta', 'ctrl', 'bogus', 'ctrl', 'shift', 'alt'],
    keyCode: 66,
    text: 'hello',
  }, { sessionId: 's1', seq: 1, timestampMs: 100 });
  assert.equal(
    json,
    '{"type":"keyboard_text","sessionId":"s1","seq":1,"timestampMs":100,"payload":{"text":"hello","keyCode":66,"modifiers":["shift","ctrl","alt","meta"]}}',
  );
  const keyOnly = JSON.parse(buildRemoteEnvelope('keyboard_text', {
    text: '',
    keyCode: 4,
    modifiers: 'fn shift',
  }, { sessionId: 's1', seq: 2, timestampMs: 101 }));
  assert.deepEqual(keyOnly.payload, { text: '', keyCode: 4, modifiers: ['shift', 'fn'] });
  assert.throws(() => buildRemoteEnvelope('keyboard_text', { text: '', keyCode: 0 }, {
    sessionId: 's1', seq: 1, timestampMs: 1,
  }), /keyboard_text/);
  const clampedKeyCode = JSON.parse(buildRemoteEnvelope('keyboard_text', { text: 'x', keyCode: 999999 }, {
    sessionId: 's1', seq: 1, timestampMs: 1,
  }));
  assert.equal(clampedKeyCode.payload.keyCode, 65535);
});

test('buildRemoteEnvelope canonicalizes execute_aura_command commandJson', () => {
  const json = buildRemoteEnvelope('execute_aura_command', {
    command: { parameters: { mode: 'imax_cinema' }, name: 'switch_mode' },
  }, { sessionId: 's1', seq: 3, timestampMs: 200 });
  assert.equal(
    json,
    '{"type":"execute_aura_command","sessionId":"s1","seq":3,"timestampMs":200,"payload":{"commandJson":"{\\"name\\":\\"switch_mode\\",\\"parameters\\":{\\"mode\\":\\"imax_cinema\\"}}"}}',
  );
  const parsed = JSON.parse(json);
  assert.deepEqual(JSON.parse(parsed.payload.commandJson), {
    name: 'switch_mode',
    parameters: { mode: 'imax_cinema' },
  });

  const fromString = JSON.parse(buildRemoteEnvelope('execute_aura_command', {
    commandJson: JSON.stringify({ name: 'recenter_space', params: { includePinned: true } }),
  }, { sessionId: 's1', seq: 4, timestampMs: 201 }));
  assert.deepEqual(JSON.parse(fromString.payload.commandJson), {
    name: 'recenter_space',
    parameters: { includePinned: true },
  });

  assert.throws(() => buildRemoteEnvelope('execute_aura_command', { commandJson: 'not json' }, {
    sessionId: 's1', seq: 1, timestampMs: 1,
  }), /valid JSON/);
  assert.throws(() => buildRemoteEnvelope('execute_aura_command', { command: { parameters: {} } }, {
    sessionId: 's1', seq: 1, timestampMs: 1,
  }), /command name/);
  assert.throws(() => buildRemoteEnvelope('execute_aura_command', {}, {
    sessionId: 's1', seq: 1, timestampMs: 1,
  }), /commandJson or command/);
});

test('buildRemoteEnvelope validates beam_url, quick_control and ping payloads', () => {
  const beam = JSON.parse(buildRemoteEnvelope('beam_url', {
    url: ' https://example.com/watch?v=1 ',
    title: 'Aura',
  }, { sessionId: 's1', seq: 5, timestampMs: 300 }));
  assert.equal(beam.payload.url, 'https://example.com/watch?v=1');
  assert.equal(beam.payload.title, 'Aura');
  assert.deepEqual(Object.keys(beam.payload), ['url', 'title']);
  const blood = JSON.parse(buildRemoteEnvelope('beam_url', { url: 'bloodaura://world/cinema' }, {
    sessionId: 's1', seq: 5, timestampMs: 300,
  }));
  assert.equal(blood.payload.url, 'bloodaura://world/cinema');
  assert.equal(blood.payload.title, '');
  assert.throws(() => buildRemoteEnvelope('beam_url', { url: 'javascript:alert(1)' }, {
    sessionId: 's1', seq: 1, timestampMs: 1,
  }), /Invalid beam URL/);
  assert.throws(() => buildRemoteEnvelope('beam_url', { url: 'data:text/html,x' }, {
    sessionId: 's1', seq: 1, timestampMs: 1,
  }), /Invalid beam URL/);

  const dim = JSON.parse(buildRemoteEnvelope('quick_control', { control: 'dimming', value: 99 }, {
    sessionId: 's1', seq: 6, timestampMs: 400,
  }));
  assert.deepEqual(dim.payload, { control: 'dimming', value: 5 });
  assert.deepEqual(Object.keys(dim.payload), ['control', 'value']);
  const dimLow = JSON.parse(buildRemoteEnvelope('quick_control', { control: 'dimming', value: -3 }, {
    sessionId: 's1', seq: 6, timestampMs: 400,
  }));
  assert.equal(dimLow.payload.value, 0);
  const vol = JSON.parse(buildRemoteEnvelope('quick_control', { control: 'volume', value: 140 }, {
    sessionId: 's1', seq: 6, timestampMs: 400,
  }));
  assert.equal(vol.payload.value, 100);
  const mode = JSON.parse(buildRemoteEnvelope('quick_control', { control: 'mode', value: 'IMAX Cinema' }, {
    sessionId: 's1', seq: 6, timestampMs: 400,
  }));
  assert.deepEqual(mode.payload, { control: 'mode', value: 'imax_cinema' });
  const voice = JSON.parse(buildRemoteEnvelope('quick_control', { control: 'voice', value: 'true' }, {
    sessionId: 's1', seq: 6, timestampMs: 400,
  }));
  assert.deepEqual(voice.payload, { control: 'voice', value: true });
  const refresh = JSON.parse(buildRemoteEnvelope('quick_control', { control: 'refresh_rate', value: 120 }, {
    sessionId: 's1', seq: 6, timestampMs: 400,
  }));
  assert.deepEqual(refresh.payload, { control: 'refresh_rate', value: 120 });
  assert.throws(() => buildRemoteEnvelope('quick_control', { control: 'refresh_rate', value: 60 }, {
    sessionId: 's1', seq: 1, timestampMs: 1,
  }), /refresh_rate/);
  assert.throws(() => buildRemoteEnvelope('quick_control', { control: 'mode', value: 'made_up' }, {
    sessionId: 's1', seq: 1, timestampMs: 1,
  }), /spatial mode/);
  assert.throws(() => buildRemoteEnvelope('quick_control', { control: 'nope', value: 1 }, {
    sessionId: 's1', seq: 1, timestampMs: 1,
  }), /Unknown quick_control/);

  const ping = JSON.parse(buildRemoteEnvelope('ping', { clientSeq: 9, sentAtMs: 5000 }, {
    sessionId: 's1', seq: 9, timestampMs: 5000,
  }));
  assert.deepEqual(ping.payload, { clientSeq: 9, sentAtMs: 5000 });
  assert.deepEqual(Object.keys(ping.payload), ['clientSeq', 'sentAtMs']);
});

test('buildRemoteEnvelope rejects unknown types and invalid metadata', () => {
  assert.throws(() => buildRemoteEnvelope('nope', {}, { sessionId: 's', seq: 1, timestampMs: 1 }), /Unknown remote envelope/);
  assert.throws(() => buildRemoteEnvelope('trackpad_delta', {}, { sessionId: '', seq: 1, timestampMs: 1 }), /sessionId/);
  assert.throws(() => buildRemoteEnvelope('trackpad_delta', {}, { seq: 1, timestampMs: 1 }), /sessionId/);
  assert.throws(() => buildRemoteEnvelope('trackpad_delta', {}, { sessionId: 's', seq: -1, timestampMs: 1 }), /seq/);
  assert.throws(() => buildRemoteEnvelope('trackpad_delta', {}, { sessionId: 's', seq: 1.5, timestampMs: 1 }), /seq/);
  assert.throws(() => buildRemoteEnvelope('trackpad_delta', {}, { sessionId: 's', seq: 1, timestampMs: -5 }), /timestampMs/);
  assert.throws(() => buildRemoteEnvelope('trackpad_delta', {}, { sessionId: 's', seq: 1 }), /timestampMs/);
  assert.throws(() => canonicalizeRemotePayload('unknown', {}), /Unknown remote envelope/);
  assert.equal(Number.isFinite(JSON.parse(buildRemoteEnvelope('ping', {}, {
    sessionId: ' s ', seq: 0, timestampMs: 0,
  })).timestampMs), true);
});

test('clampTrackpadDelta clamps, rounds and normalizes trackpad payloads', () => {
  const clamped = clampTrackpadDelta({
    dx: 9999,
    dy: -9999,
    scrollDx: -9999,
    scrollDy: 9999,
    fingers: 12,
    tapKind: 'Double Tap',
  });
  assert.deepEqual(clamped, {
    dx: TRACKPAD_DELTA_LIMIT,
    dy: -TRACKPAD_DELTA_LIMIT,
    scrollDx: -TRACKPAD_SCROLL_LIMIT,
    scrollDy: TRACKPAD_SCROLL_LIMIT,
    fingers: 5,
    tapKind: 'double_tap',
  });
  assert.deepEqual(clampTrackpadDelta({ dx: Number.NaN, dy: '12.345', scrollDy: -0.004, fingers: 0, tapKind: 'bogus' }), {
    dx: 0,
    dy: 12.35,
    scrollDx: 0,
    scrollDy: 0,
    fingers: 1,
    tapKind: 'none',
  });
  assert.equal(Object.is(clampTrackpadDelta({ scrollDy: -0.004 }).scrollDy, -0), false);
  assert.equal(Object.is(clampTrackpadDelta({ scrollDy: -0.004 }).scrollDy, 0), true);
  assert.deepEqual(clampTrackpadDelta(null), { dx: 0, dy: 0, scrollDx: 0, scrollDy: 0, fingers: 1, tapKind: 'none' });
  assert.equal(normalizeTapKind('TWO-FINGER TAP'), 'two_finger_tap');
  assert.equal(normalizeTapKind('unknown'), 'none');
  assert.deepEqual(normalizeModifiers(['ALT', 'shift', 'nope', 'alt']), ['shift', 'alt']);
  assert.equal(resolveSpatialMode('Spatial Sandbox').id, 'spatial_party');
  assert.equal(resolveSpatialMode('hyper-gaming').id, 'hyper_gaming');
  assert.equal(resolveSpatialMode('made-up'), null);
  assert.equal(supportsRefreshRate(90), true);
  assert.equal(supportsRefreshRate('120'), true);
  assert.equal(supportsRefreshRate(60), false);
});

/* ── 5. Inertia model ─────────────────────────────────────────────────────── */

test('stepTrackpadInertia decays velocity exponentially with clamping and stop threshold', () => {
  const created = createInertiaState({ vx: 99999, vy: -99999, active: true });
  assert.equal(Math.abs(created.vx) <= 4000, true);
  assert.equal(created.active, true);

  const step = stepTrackpadInertia(created, 50);
  approx(step.delta.dx, created.vx * 0.05, 1e-9);
  approx(step.delta.dy, created.vy * 0.05, 1e-9);
  approx(step.inertia.vx, created.vx * Math.exp(-50 / 180), 1e-9);
  assert.equal(step.active, true);

  const zeroDt = stepTrackpadInertia(created, 0);
  assert.equal(zeroDt.active, false);
  assert.deepEqual(zeroDt.delta, { dx: 0, dy: 0, scrollDx: 0, scrollDy: 0 });

  const idle = stepTrackpadInertia({ vx: 1000, vy: 0, active: false }, 50);
  assert.equal(idle.active, false);
  assert.deepEqual(idle.delta, { dx: 0, dy: 0, scrollDx: 0, scrollDy: 0 });

  let state = createInertiaState({ vx: 900, vy: 0, active: true });
  let steps = 0;
  while (state.active && steps < 100) {
    const result = stepTrackpadInertia(state, 50);
    state = result.inertia;
    steps += 1;
  }
  assert.ok(steps < 100, 'inertia terminates below threshold');
  assert.equal(state.active, false);
  assert.equal(state.vx, 0);
});

/* ── 6. Session controller pairing & lifecycle ────────────────────────────── */

test('controller starts DISCONNECTED with default controls and exposed API', () => {
  const ctrl = createCompanionSessionController({ now: () => 1000 });
  for (const method of [
    'getState', 'pairDemo', 'beginPairing', 'completePairingLan', 'pairLan', 'disconnect',
    'sendQuickControl', 'setDimming', 'setVolume', 'setRefreshRate', 'setMode',
    'setVoiceOrb', 'toggleVoiceOrb', 'emitTrackpadDelta', 'trackpadTap',
    'setInertiaVelocity', 'stopInertia', 'stepInertia', 'sendKeyboardText',
    'executeAuraCommand', 'beamUrl', 'ping', 'receivePacket', 'clearPacketLog',
  ]) {
    assert.equal(typeof ctrl[method], 'function', `${method} exposed`);
  }
  const snap = ctrl.getState();
  assert.equal(snap.connection, SESSION_STATES.DISCONNECTED);
  assert.equal(snap.paired, false);
  assert.equal(snap.demo, false);
  assert.equal(snap.lan, false);
  assert.equal(snap.host, '');
  assert.equal(snap.sessionId, null);
  assert.equal(snap.seq, 0);
  assert.equal(snap.dimming, 2);
  assert.equal(snap.volume, 70);
  assert.equal(snap.refreshRateHz, 90);
  assert.equal(snap.modeId, 'command_center');
  assert.equal(snap.modeLabel, 'Command Center');
  assert.equal(snap.voiceActive, false);
  assert.deepEqual(snap.packets, []);
  assert.equal(snap.packetCount, 0);
  assert.equal(snap.packetLimit, 40);
  assert.equal(snap.lastPacket, null);
  assert.equal(snap.lastError, null);
});

test('pairDemo transitions DISCONNECTED -> PAIRING -> PAIRED_DEMO and resets controls', () => {
  const transitions = [];
  const transport = createTransport();
  const ctrl = createCompanionSessionController({
    transport,
    now: () => 123456,
    onStateChange: (snapshot, previous, next) => transitions.push({ snapshot, previous, next }),
  });
  const result = ctrl.pairDemo();
  assert.equal(result.ok, true);
  assert.equal(result.connection, 'PAIRED_DEMO');
  assert.equal(result.sessionId, DEMO_SESSION_ID);
  assert.equal(result.host, DEMO_HOST);
  assert.deepEqual(transitions.map((t) => `${t.previous}->${t.next}`), [
    'DISCONNECTED->PAIRING',
    'PAIRING->PAIRED_DEMO',
  ]);
  assert.equal(transitions[0].snapshot.connection, 'PAIRING');
  assert.equal(transitions[1].snapshot.connection, 'PAIRED_DEMO');
  const snap = ctrl.getState();
  assert.equal(snap.connection, 'PAIRED_DEMO');
  assert.equal(snap.paired, true);
  assert.equal(snap.demo, true);
  assert.equal(snap.lan, false);
  assert.equal(snap.host, 'localhost');
  assert.equal(snap.sessionId, 'demo-loopback');
  assert.equal(snap.transport, 'demo');
  assert.equal(snap.pin, '');
  assert.equal(snap.seq, 0);
  assert.equal(snap.packets.length, 0);

  // Demo loopback never touches the real transport.
  const entry = ctrl.ping();
  assert.equal(entry.seq, 1);
  assert.equal(entry.loopback, true);
  assert.equal(entry.delivered, true);
  assert.equal(transport.sent.length, 0);
});

test('pairLan validates host and PIN before leaving DISCONNECTED', () => {
  const ctrl = createCompanionSessionController({ now: () => 5000 });
  let res = ctrl.pairLan({ host: '8.8.8.8', pin: '123456' });
  assert.equal(res.ok, false);
  assert.equal(res.error, 'invalid_host');
  assert.equal(ctrl.getState().connection, 'DISCONNECTED');
  assert.equal(ctrl.getState().lastError, 'invalid_host');

  res = ctrl.pairLan({ host: '192.168.1.50', pin: '12345' });
  assert.equal(res.ok, false);
  assert.equal(res.error, 'invalid_pin');
  assert.equal(ctrl.getState().connection, 'DISCONNECTED');
  assert.equal(ctrl.getState().lastError, 'invalid_pin');

  res = ctrl.pairLan({ host: 'http://192.168.1.50', pin: '123456' });
  assert.equal(res.ok, false);
  assert.equal(res.error, 'invalid_host');

  res = ctrl.pairLan('aura.local', '12ab56');
  assert.equal(res.ok, false);
  assert.equal(res.error, 'invalid_pin');
  assert.equal(ctrl.getState().packets.length, 0);
});

test('pairLan walks PAIRING -> PAIRED_LAN, normalizes host and clears PIN after pairing', () => {
  const transitions = [];
  const ctrl = createCompanionSessionController({
    now: () => 9000,
    onStateChange: (snapshot, previous, next) => transitions.push({
      previous, next, host: snapshot.host, pin: snapshot.pin, sessionId: snapshot.sessionId,
    }),
  });
  const started = ctrl.beginPairing({ host: '  AURA.LOCAL ', pin: '042099' });
  assert.equal(started.ok, true);
  assert.equal(started.connection, 'PAIRING');
  let snap = ctrl.getState();
  assert.equal(snap.connection, 'PAIRING');
  assert.equal(snap.pairing, true);
  assert.equal(snap.paired, false);
  assert.equal(snap.host, 'aura.local');
  assert.equal(snap.pin, '042099');
  assert.equal(snap.sessionId, null);

  const done = ctrl.completePairingLan();
  assert.equal(done.ok, true);
  assert.equal(done.connection, 'PAIRED_LAN');
  assert.match(done.sessionId, /^lan-[0-9a-f]{8}$/);
  snap = ctrl.getState();
  assert.equal(snap.connection, 'PAIRED_LAN');
  assert.equal(snap.paired, true);
  assert.equal(snap.lan, true);
  assert.equal(snap.demo, false);
  assert.equal(snap.transport, 'lan');
  assert.equal(snap.host, 'aura.local');
  assert.equal(snap.pin, '');
  assert.equal(snap.sessionId, done.sessionId);
  assert.deepEqual(transitions.map((t) => `${t.previous}->${t.next}`), [
    'DISCONNECTED->PAIRING',
    'PAIRING->PAIRED_LAN',
  ]);
  assert.equal(transitions[1].pin, '');
  assert.equal(ctrl.completePairingLan().ok, false);
  assert.equal(ctrl.completePairingLan().error, 'not_pairing');
});

test('LAN controller sends canonical envelopes through transport with monotonic sequence numbers', () => {
  const transport = createTransport();
  let nowMs = 1700000000000;
  const ctrl = createCompanionSessionController({
    transport,
    now: () => nowMs,
  });
  const paired = ctrl.pairLan('192.168.1.42', '654321');
  assert.equal(paired.ok, true);

  const first = ctrl.ping();
  assert.equal(first.seq, 1);
  assert.equal(first.timestampMs, nowMs);
  assert.equal(first.transport, 'lan');
  assert.equal(first.loopback, false);
  assert.equal(first.delivered, true);
  assert.equal(transport.sent.length, 1);
  assert.equal(transport.sent[0].json, first.json);
  assert.deepEqual(transport.sent[0].envelope, JSON.parse(first.json));
  assert.equal(JSON.parse(first.json).payload.clientSeq, 1);
  assert.equal(JSON.parse(first.json).payload.sentAtMs, nowMs);

  nowMs += 250;
  const cmd = ctrl.executeAuraCommand({ name: 'recenter_space', parameters: { includePinned: true } });
  assert.equal(cmd.seq, 2);
  assert.equal(cmd.timestampMs, nowMs);
  assert.equal(transport.sent.length, 2);
  assert.equal(transport.sent[1].json, cmd.json);
  assert.equal(JSON.parse(cmd.json).payload.commandJson, '{"name":"recenter_space","parameters":{"includePinned":true}}');

  const third = ctrl.beamUrl('https://example.com/a', 'Example');
  assert.equal(third.seq, 3);
  assert.equal(JSON.parse(third.json).payload.url, 'https://example.com/a');
  assert.deepEqual(ctrl.getState().packets.map((p) => p.seq), [3, 2, 1]);
});

test('transport failures are captured on the packet and lastError without breaking the session', () => {
  const transport = createTransport();
  const ctrl = createCompanionSessionController({ transport, now: () => 77 });
  ctrl.pairLan('10.0.0.5', '111111');
  transport.failNext = true;
  const entry = ctrl.ping();
  assert.ok(entry);
  assert.equal(entry.delivered, false);
  assert.equal(entry.error, 'socket offline');
  assert.equal(ctrl.getState().lastError, 'socket offline');
  assert.equal(ctrl.getState().packets.length, 1);
  assert.equal(ctrl.getState().seq, 1);

  const next = ctrl.ping();
  assert.equal(next.delivered, true);
  assert.equal(next.seq, 2);
});

test('disconnect closes transport, clears session and blocks further sends', () => {
  const transport = createTransport();
  const transitions = [];
  const ctrl = createCompanionSessionController({
    transport,
    now: () => 10,
    onStateChange: (snap, previous, next) => transitions.push(`${previous}->${next}`),
  });
  ctrl.pairLan('localhost', '000000');
  ctrl.setVolume(12);
  ctrl.setMode('focus_pod');
  ctrl.setVoiceOrb(true);
  ctrl.setInertiaVelocity({ vx: 500, vy: 0 });
  assert.equal(ctrl.getState().volume, 12);
  assert.equal(ctrl.getState().voiceActive, true);
  assert.equal(ctrl.getState().inertia.active, true);

  const result = ctrl.disconnect();
  assert.equal(result.ok, true);
  assert.equal(result.connection, 'DISCONNECTED');
  assert.equal(transport.closed, 1);
  const snap = ctrl.getState();
  assert.equal(snap.connection, 'DISCONNECTED');
  assert.equal(snap.paired, false);
  assert.equal(snap.host, '');
  assert.equal(snap.pin, '');
  assert.equal(snap.sessionId, null);
  assert.equal(snap.seq, 0);
  assert.equal(snap.volume, 70);
  assert.equal(snap.dimming, 2);
  assert.equal(snap.refreshRateHz, 90);
  assert.equal(snap.modeId, 'command_center');
  assert.equal(snap.voiceActive, false);
  assert.equal(snap.inertia.active, false);
  assert.equal(transitions.at(-1), 'PAIRED_LAN->DISCONNECTED');

  const countBefore = transport.sent.length;
  assert.equal(ctrl.ping(), null);
  assert.equal(ctrl.setDimming(4), null);
  assert.equal(ctrl.emitTrackpadDelta({ dx: 10, dy: 10 }), null);
  assert.equal(ctrl.sendKeyboardText('hi'), null);
  assert.equal(ctrl.beamUrl('https://example.com'), null);
  assert.equal(ctrl.executeAuraCommand({ name: 'list_open_windows' }), null);
  assert.equal(ctrl.trackpadTap('tap'), null);
  assert.equal(transport.sent.length, countBefore);
  assert.equal(ctrl.disconnect().ok, true);
  assert.equal(transport.closed, 1);
});

test('getState snapshots are detached copies', () => {
  const ctrl = createCompanionSessionController({ now: () => 42 });
  ctrl.pairDemo();
  ctrl.setDimming(4);
  const snap = ctrl.getState();
  snap.packets.length = 0;
  snap.packets.push({ seq: 999 });
  snap.dimming = 0;
  const fresh = ctrl.getState();
  assert.equal(fresh.packets.length, 1);
  assert.equal(fresh.packets[0].seq, 1);
  assert.equal(fresh.dimming, 4);
  fresh.packets[0].envelope.payload.value = 0;
  assert.equal(ctrl.getState().packets[0].envelope.payload.value, 4);
});

/* ── 7. Quick controls ────────────────────────────────────────────────────── */

test('quick dimming clamps 0..5, rounds and emits quick_control envelopes', () => {
  const ctrl = createCompanionSessionController({ now: () => 100 });
  ctrl.pairDemo();
  let entry = ctrl.setDimming(3);
  assert.equal(entry.type, 'quick_control');
  assert.deepEqual(entry.envelope.payload, { control: 'dimming', value: 3 });
  assert.equal(ctrl.getState().dimming, 3);
  assert.equal(entry.seq, 1);

  entry = ctrl.setDimming(99);
  assert.equal(entry.envelope.payload.value, 5);
  assert.equal(ctrl.getState().dimming, 5);

  entry = ctrl.setDimming(-4);
  assert.equal(entry.envelope.payload.value, 0);
  assert.equal(ctrl.getState().dimming, 0);

  entry = ctrl.setDimming(2.7);
  assert.equal(entry.envelope.payload.value, 3);
  assert.equal(ctrl.getState().dimming, 3);

  entry = ctrl.setDimming('4');
  assert.equal(entry.envelope.payload.value, 4);
  assert.equal(ctrl.getState().dimming, 4);
});

test('Bose volume clamps 0..100 and emits quick_control envelopes', () => {
  const ctrl = createCompanionSessionController({ now: () => 100 });
  ctrl.pairDemo();
  let entry = ctrl.setVolume(42);
  assert.deepEqual(entry.envelope.payload, { control: 'volume', value: 42 });
  assert.equal(ctrl.getState().volume, 42);

  entry = ctrl.setVolume(140);
  assert.equal(entry.envelope.payload.value, 100);
  assert.equal(ctrl.getState().volume, 100);

  entry = ctrl.setVolume(-20);
  assert.equal(entry.envelope.payload.value, 0);
  assert.equal(ctrl.getState().volume, 0);

  entry = ctrl.setVolume('73.6');
  assert.equal(entry.envelope.payload.value, 74);
  assert.equal(ctrl.getState().volume, 74);
});

test('refresh rate accepts only 72, 90 or 120 Hz', () => {
  const ctrl = createCompanionSessionController({ now: () => 100 });
  ctrl.pairDemo();
  let entry = ctrl.setRefreshRate(72);
  assert.deepEqual(entry.envelope.payload, { control: 'refresh_rate', value: 72 });
  assert.equal(ctrl.getState().refreshRateHz, 72);

  entry = ctrl.setRefreshRate('120');
  assert.equal(entry.envelope.payload.value, 120);
  assert.equal(ctrl.getState().refreshRateHz, 120);

  const seqBefore = ctrl.getState().seq;
  assert.equal(ctrl.setRefreshRate(60), null);
  assert.equal(ctrl.setRefreshRate(144), null);
  assert.equal(ctrl.setRefreshRate('fast'), null);
  assert.equal(ctrl.getState().refreshRateHz, 120);
  assert.equal(ctrl.getState().seq, seqBefore);
  assert.match(ctrl.getState().lastError, /refresh_rate/);

  entry = ctrl.setRefreshRate(90);
  assert.equal(entry.envelope.payload.value, 90);
  assert.equal(ctrl.getState().refreshRateHz, 90);
});

test('five spatial mode pills resolve presets and apply dimming/refresh defaults', () => {
  const ctrl = createCompanionSessionController({ now: () => 100 });
  ctrl.pairDemo();
  const expected = {
    command_center: { label: 'Command Center', dimming: 2, refresh: 90 },
    imax_cinema: { label: 'IMAX Cinema', dimming: 5, refresh: 90 },
    hyper_gaming: { label: 'Hyper Gaming', dimming: 4, refresh: 120 },
    focus_pod: { label: 'Focus Pod', dimming: 3, refresh: 90 },
    spatial_party: { label: 'Spatial Sandbox', dimming: 1, refresh: 90 },
  };
  for (const mode of SPATIAL_MODES) {
    const entry = ctrl.setMode(mode.id);
    assert.ok(entry, `${mode.id} accepted`);
    assert.deepEqual(entry.envelope.payload, { control: 'mode', value: mode.id });
    const snap = ctrl.getState();
    assert.equal(snap.modeId, mode.id);
    assert.equal(snap.modeLabel, expected[mode.id].label);
    assert.equal(snap.dimming, expected[mode.id].dimming);
    assert.equal(snap.refreshRateHz, expected[mode.id].refresh);
  }
  let entry = ctrl.setMode('Spatial Sandbox');
  assert.equal(entry.envelope.payload.value, 'spatial_party');
  entry = ctrl.setMode('hyper-gaming');
  assert.equal(entry.envelope.payload.value, 'hyper_gaming');
  const before = ctrl.getState().seq;
  assert.equal(ctrl.setMode('made_up'), null);
  assert.equal(ctrl.getState().seq, before);
  assert.equal(ctrl.getState().modeId, 'hyper_gaming');
});

test('voice orb and generic sendQuickControl update state and reject invalid controls', () => {
  const ctrl = createCompanionSessionController({ now: () => 100 });
  let entry = ctrl.sendQuickControl('dimming', 2);
  assert.equal(entry, null, 'unpaired sends are ignored');
  assert.equal(ctrl.getState().seq, 0);
  assert.equal(ctrl.getState().packets.length, 0);

  ctrl.pairDemo();
  entry = ctrl.setVoiceOrb(true);
  assert.deepEqual(entry.envelope.payload, { control: 'voice', value: true });
  assert.equal(ctrl.getState().voiceActive, true);
  entry = ctrl.toggleVoiceOrb();
  assert.deepEqual(entry.envelope.payload, { control: 'voice', value: false });
  assert.equal(ctrl.getState().voiceActive, false);
  entry = ctrl.toggleVoiceOrb();
  assert.equal(ctrl.getState().voiceActive, true);

  const before = ctrl.getState().seq;
  assert.equal(ctrl.sendQuickControl('nope', 1), null);
  assert.equal(ctrl.sendQuickControl(null, 1), null);
  assert.equal(ctrl.getState().seq, before);
});

/* ── 8. Packet log, keyboard, commands, beam, ping ────────────────────────── */

test('packet log is capped at 40 entries newest-first and clearable', () => {
  const ctrl = createCompanionSessionController({ now: () => 555 });
  ctrl.pairDemo();
  for (let i = 0; i < 55; i += 1) {
    const entry = ctrl.ping();
    assert.equal(entry.seq, i + 1);
  }
  const snap = ctrl.getState();
  assert.equal(snap.packets.length, PACKET_LOG_LIMIT);
  assert.equal(snap.packetLog.length, 40);
  assert.equal(snap.packetCount, 40);
  assert.equal(snap.packets[0].seq, 55);
  assert.equal(snap.packets[39].seq, 16);
  assert.equal(snap.packets[0].envelope.type, 'ping');
  assert.equal(snap.packets[0].envelope.payload.clientSeq, 55);
  assert.equal(snap.totalPacketsSent, 55);
  assert.equal(snap.lastPacket.seq, 55);

  ctrl.clearPacketLog();
  const cleared = ctrl.getState();
  assert.equal(cleared.packets.length, 0);
  assert.equal(cleared.packetCount, 0);
  assert.equal(cleared.lastPacket, null);
  assert.equal(cleared.seq, 55);
  const next = ctrl.ping();
  assert.equal(next.seq, 56);
  assert.equal(ctrl.getState().packets.length, 1);

  // Custom smaller log limit also caps at 40 max.
  const small = createCompanionSessionController({ now: () => 1, packetLogLimit: 3 });
  small.pairDemo();
  for (let i = 0; i < 6; i += 1) small.ping();
  assert.equal(small.getState().packets.length, 3);
  assert.deepEqual(small.getState().packets.map((p) => p.seq), [6, 5, 4]);
  const huge = createCompanionSessionController({ now: () => 1, packetLogLimit: 500 });
  huge.pairDemo();
  for (let i = 0; i < 45; i += 1) huge.ping();
  assert.equal(huge.getState().packets.length, 40);
});

test('receivePacket ingests incoming wire JSON into the capped log', () => {
  const ctrl = createCompanionSessionController({ now: () => 100 });
  ctrl.pairDemo();
  const raw = buildRemoteEnvelope('quick_control', { control: 'volume', value: 30 }, {
    sessionId: 'peer', seq: 1, timestampMs: 99,
  });
  const entry = ctrl.receivePacket(raw);
  assert.equal(entry.direction, 'in');
  assert.equal(entry.type, 'quick_control');
  assert.equal(entry.envelope.payload.value, 30);
  assert.equal(ctrl.getState().packets[0].direction, 'in');
  assert.equal(ctrl.receivePacket('{bad json'), null);
  assert.equal(ctrl.getState().lastError, 'invalid_packet_json');
  assert.equal(ctrl.receivePacket({ type: 'bogus' }), null);
  assert.equal(ctrl.getState().lastError, 'invalid_packet_type');
});

test('keyboard_text sends text, keyCode and modifiers with truncation and rejects empty', () => {
  const ctrl = createCompanionSessionController({ now: () => 100 });
  ctrl.pairDemo();
  let entry = ctrl.sendKeyboardText('Hello Aura');
  assert.equal(entry.type, 'keyboard_text');
  assert.deepEqual(entry.envelope.payload, { text: 'Hello Aura', keyCode: 0, modifiers: [] });
  assert.deepEqual(Object.keys(entry.envelope.payload), ['text', 'keyCode', 'modifiers']);

  entry = ctrl.sendKeyboardText('', { keyCode: 66, modifiers: ['shift', 'ctrl'] });
  assert.deepEqual(entry.envelope.payload, { text: '', keyCode: 66, modifiers: ['shift', 'ctrl'] });

  entry = ctrl.sendKeyboardText({ text: 'Tab', keyCode: 61, modifiers: 'alt shift alt' });
  assert.deepEqual(entry.envelope.payload, { text: 'Tab', keyCode: 61, modifiers: ['shift', 'alt'] });

  const seqBefore = ctrl.getState().seq;
  assert.equal(ctrl.sendKeyboardText(''), null);
  assert.equal(ctrl.sendKeyboardText('', { keyCode: 0 }), null);
  assert.equal(ctrl.getState().seq, seqBefore);

  entry = ctrl.sendKeyboardText('x'.repeat(5000));
  assert.equal(entry.envelope.payload.text.length, 4096);
});

test('execute_aura_command and beam_url enforce validation', () => {
  const ctrl = createCompanionSessionController({ now: () => 100 });
  ctrl.pairDemo();
  let entry = ctrl.executeAuraCommand({ name: 'switch_mode', parameters: { mode: 'focus_pod' } });
  assert.equal(entry.type, 'execute_aura_command');
  assert.equal(entry.envelope.payload.commandJson, '{"name":"switch_mode","parameters":{"mode":"focus_pod"}}');

  entry = ctrl.executeAuraCommand('{"name":"list_open_windows","parameters":{}}');
  assert.equal(entry.envelope.payload.commandJson, '{"name":"list_open_windows","parameters":{}}');

  const seqBefore = ctrl.getState().seq;
  assert.equal(ctrl.executeAuraCommand('{not json'), null);
  assert.equal(ctrl.getState().seq, seqBefore);
  assert.equal(ctrl.executeAuraCommand({ parameters: {} }), null);
  assert.equal(ctrl.getState().seq, seqBefore);

  entry = ctrl.beamUrl('https://example.com/space', 'Space');
  assert.equal(entry.type, 'beam_url');
  assert.deepEqual(entry.envelope.payload, { url: 'https://example.com/space', title: 'Space' });
  entry = ctrl.beamUrl('bloodaura://world/cinema');
  assert.equal(entry.envelope.payload.url, 'bloodaura://world/cinema');
  assert.equal(entry.envelope.payload.title, '');

  const snapshotSeq = ctrl.getState().seq;
  for (const bad of [
    'javascript:alert(1)',
    'data:text/html,<h1>x</h1>',
    'file:///etc/passwd',
    'not a url',
    'ftp://example.com',
  ]) {
    assert.equal(ctrl.beamUrl(bad), null, `${bad} blocked`);
  }
  assert.equal(ctrl.getState().seq, snapshotSeq);
  assert.equal(ctrl.getState().lastError, 'invalid_url');
});

test('ping payload carries monotonic clientSeq and injected sentAtMs', () => {
  let nowMs = 9876;
  const ctrl = createCompanionSessionController({ now: () => nowMs });
  ctrl.pairDemo();
  let entry = ctrl.ping();
  assert.deepEqual(entry.envelope.payload, { clientSeq: 1, sentAtMs: 9876 });
  nowMs = 9999;
  entry = ctrl.ping();
  assert.deepEqual(entry.envelope.payload, { clientSeq: 2, sentAtMs: 9999 });
  assert.equal(entry.envelope.seq, 2);
  assert.equal(entry.json, buildRemoteEnvelope('ping', { clientSeq: 2, sentAtMs: 9999 }, {
    sessionId: DEMO_SESSION_ID, seq: 2, timestampMs: 9999,
  }));
});

/* ── 9. Controller trackpad gestures & inertia ────────────────────────────── */

test('trackpad delta clamping and tap kinds flow through trackpad_delta envelopes', () => {
  const ctrl = createCompanionSessionController({ now: () => 200 });
  assert.equal(ctrl.emitTrackpadDelta({ dx: 10, dy: 10 }), null, 'unpaired ignored');
  ctrl.pairDemo();
  ctrl.stopInertia();

  const drag = ctrl.emitTrackpadDelta({
    dx: 900,
    dy: -900,
    scrollDx: -900,
    scrollDy: 900,
    fingers: 9,
    tapKind: 'long-press',
  });
  assert.equal(drag.type, 'trackpad_delta');
  assert.deepEqual(drag.envelope.payload, {
    dx: 512,
    dy: -512,
    scrollDx: -512,
    scrollDy: 512,
    fingers: 5,
    tapKind: 'long_press',
  });
  assert.deepEqual(Object.keys(drag.envelope.payload), ['dx', 'dy', 'scrollDx', 'scrollDy', 'fingers', 'tapKind']);

  const seqBefore = ctrl.getState().seq;
  assert.equal(ctrl.emitTrackpadDelta({ dx: 0, dy: 0 }), null);
  assert.equal(ctrl.getState().seq, seqBefore);

  const twoFinger = ctrl.emitTrackpadDelta({ scrollDx: 12.345, scrollDy: -8, fingers: 2 });
  assert.equal(twoFinger.envelope.payload.scrollDx, 12.35);
  assert.equal(twoFinger.envelope.payload.fingers, 2);

  const tap = ctrl.trackpadTap('tap');
  assert.deepEqual(tap.envelope.payload, {
    dx: 0, dy: 0, scrollDx: 0, scrollDy: 0, fingers: 1, tapKind: 'tap',
  });
  const doubleTap = ctrl.trackpadTap('double_tap');
  assert.equal(doubleTap.envelope.payload.tapKind, 'double_tap');
  const twoFingerTap = ctrl.trackpadTap('two_finger_tap');
  assert.equal(twoFingerTap.envelope.payload.fingers, 2);
  assert.equal(twoFingerTap.envelope.payload.tapKind, 'two_finger_tap');
  const rightClick = ctrl.trackpadTap('right_click');
  assert.equal(rightClick.envelope.payload.tapKind, 'right_click');
  const longPress = ctrl.trackpadTap('long_press');
  assert.equal(longPress.envelope.payload.tapKind, 'long_press');
  assert.equal(ctrl.trackpadTap('bogus'), null);
  assert.equal(ctrl.trackpadTap('none'), null);
});

test('inertia glides emit decaying trackpad deltas and stop below threshold', () => {
  const ctrl = createCompanionSessionController({ now: () => 300 });
  assert.equal(ctrl.setInertiaVelocity({ vx: 1000, vy: 0 }), false, 'unpaired inertia ignored');
  ctrl.pairDemo();
  assert.equal(ctrl.setInertiaVelocity({ vx: 1000, vy: -500 }), true);
  let snap = ctrl.getState();
  assert.equal(snap.inertia.active, true);
  assert.equal(snap.inertia.vx, 1000);
  assert.equal(snap.inertia.vy, -500);

  const first = ctrl.stepInertia(50);
  assert.ok(first);
  assert.equal(first.type, 'trackpad_delta');
  assert.equal(first.envelope.payload.dx, 50);
  assert.equal(first.envelope.payload.dy, -25);
  assert.equal(first.envelope.payload.fingers, 1);
  approx(ctrl.getState().inertia.vx, 1000 * Math.exp(-50 / 180), 1e-6);

  let emitted = 0;
  for (let i = 0; i < 80 && ctrl.getState().inertia.active; i += 1) {
    const entry = ctrl.stepInertia(50);
    if (entry) emitted += 1;
  }
  snap = ctrl.getState();
  assert.equal(snap.inertia.active, false);
  assert.equal(snap.inertia.speed, 0);
  assert.ok(emitted > 0);
  assert.equal(ctrl.stepInertia(50), null);

  assert.equal(ctrl.setInertiaVelocity({ scrollVx: 300, scrollVy: 0 }), true);
  const scrollEntry = ctrl.stepInertia(50);
  assert.equal(scrollEntry.envelope.payload.fingers, 2);
  assert.equal(scrollEntry.envelope.payload.scrollDx, 15);
  assert.equal(ctrl.stopInertia(), true);
  assert.equal(ctrl.getState().inertia.active, false);
});

/* ── 10. Markup & canvas ──────────────────────────────────────────────────── */

test('buildPuckCompanionMarkup renders all interactive hooks and defaults', () => {
  const html = buildPuckCompanionMarkup();
  assert.match(html, /class="pcw-demo"/);
  assert.match(html, /data-pcw-root/);
  assert.match(html, /data-pcw-connection[^>]*data-state="DISCONNECTED"/);
  assert.match(html, /data-pcw-input="host"/);
  assert.match(html, /data-pcw-input="pin"[^>]*maxlength="6"/);
  assert.match(html, /data-pcw-action="pair-lan"/);
  assert.match(html, /data-pcw-action="pair-demo"[^>]*>⚡ Demo Loopback Mode/);
  assert.match(html, /data-pcw-action="disconnect"[^>]*disabled/);
  assert.match(html, /data-pcw-canvas/);
  assert.match(html, /aria-label="Compute Puck capacitive touchpad"/);
  assert.match(html, /data-pcw-input="keyboard"/);
  assert.match(html, /data-pcw-action="send-keyboard"/);
  assert.match(html, /data-pcw-input="beam-url"/);
  assert.match(html, /data-pcw-action="beam-url"/);
  assert.match(html, /data-pcw-input="dimming"[^>]*min="0"[^>]*max="5"[^>]*step="1"[^>]*value="2"/);
  assert.match(html, /data-pcw-dimming-out>2 \/ 5</);
  assert.equal((html.match(/data-pcw-pip=/g) || []).length, 6);
  assert.match(html, /data-pcw-input="volume"[^>]*min="0"[^>]*max="100"[^>]*step="1"[^>]*value="70"/);
  assert.match(html, /data-pcw-volume-out>70%</);
  assert.match(html, /data-pcw-action="voice-orb"[^>]*aria-pressed="false"/);
  assert.match(html, /Hold to Talk/);
  for (const hz of SUPPORTED_REFRESH_RATES) {
    assert.match(html, new RegExp(`data-pcw-refresh="${hz}"`));
  }
  assert.match(html, /data-pcw-action="set-refresh" data-pcw-refresh="90" aria-pressed="true"/);
  for (const mode of SPATIAL_MODES) {
    assert.match(html, new RegExp(`data-pcw-mode="${mode.id}"`));
    assert.match(html, new RegExp(mode.label));
  }
  assert.match(html, /data-pcw-mode="command_center"[^>]*aria-pressed="true"/);
  assert.match(html, /data-pcw-packet-json/);
  assert.match(html, /data-pcw-packet-list/);
  assert.match(html, /data-pcw-packet-count>0 \/ 40</);
  assert.match(html, /aria-live="polite"/);
  assert.match(html, /Wire Protocol Inspector/);
  assert.match(html, /session: —/);
});

test('buildPuckCompanionMarkup reflects active state and escapes hostile inputs', () => {
  const hostile = buildPuckCompanionMarkup({
    connection: 'PAIRED_LAN',
    host: '"><img src=x onerror=alert(1)>',
    pin: '<script>alert(1)</script>',
    notice: '<b onclick=alert(1)>notice</b>',
    noticeTone: 'error',
    dimming: 5,
    volume: 12,
    refreshRateHz: 120,
    modeId: 'hyper_gaming',
    voiceActive: true,
    sessionId: 'lan-abc',
    transport: 'lan',
    packets: [{
      direction: 'out',
      type: 'keyboard_text',
      seq: 3,
      timestampMs: 444,
      envelope: { type: 'keyboard_text', payload: { text: '<img src=x>' } },
    }],
  });
  assert.doesNotMatch(hostile, /<img src=x/);
  assert.doesNotMatch(hostile, /<script>alert/);
  assert.doesNotMatch(hostile, /<b onclick/);
  assert.match(hostile, /&lt;img src=x onerror=alert\(1\)&gt;/);
  assert.match(hostile, /&lt;script&gt;alert\(1\)&lt;\/script&gt;/);
  assert.match(hostile, /data-pcw-connection[^>]*data-state="PAIRED_LAN"/);
  assert.match(hostile, /data-pcw-input="dimming"[^>]*value="5"/);
  assert.match(hostile, /data-pcw-volume-out>12%</);
  assert.match(hostile, /data-pcw-refresh="120" aria-pressed="true"/);
  assert.match(hostile, /data-pcw-mode="hyper_gaming"[^>]*aria-pressed="true"/);
  assert.match(hostile, /voice-orb[^>]*aria-pressed="true"/);
  assert.match(hostile, /Listening… release to stop/);
  assert.match(hostile, /data-pcw-packet-count>1 \/ 40</);
  assert.match(hostile, /data-pcw-action="disconnect"(?! disabled)/);
  assert.match(hostile, /KeyError|keyboard_text/);
  assert.match(hostile, /session: lan-abc · lan/);
  assert.match(hostile, /data-pcw-notice[^>]*data-tone="error"/);

  const fallback = buildPuckCompanionMarkup({
    connection: 'BOGUS',
    modeId: 'bogus',
    dimming: 99,
    volume: -4,
    refreshRateHz: 60,
    notice: 'ok',
  });
  assert.match(fallback, /data-state="DISCONNECTED"/);
  assert.match(fallback, /data-pcw-input="dimming"[^>]*value="5"/);
  assert.match(fallback, /data-pcw-volume-out>0%</);
  assert.match(fallback, /data-pcw-refresh="90" aria-pressed="true"/);
  assert.match(fallback, /data-pcw-mode="command_center"[^>]*aria-pressed="true"/);
});

test('drawPuckTouchpad handles pointers, inertia and broken contexts safely', () => {
  assert.equal(drawPuckTouchpad(null), false);
  assert.equal(drawPuckTouchpad({}), false);
  const { ctx, calls } = createMockCtx();
  assert.equal(drawPuckTouchpad(ctx, {
    width: 640,
    height: 300,
    pointers: [{ u: 0.25, v: 0.5 }, { u: 0.75, v: 0.5 }],
    inertiaActive: true,
    pulse: 0.4,
  }), true);
  assert.ok(calls.includes('fillRect'));
  assert.ok(calls.includes('arc'));
  assert.ok(calls.includes('stroke'));
  assert.ok(calls.includes('fillText'));
  const broken = new Proxy({}, {
    get() { throw new Error('context lost'); },
    set() { throw new Error('context lost'); },
  });
  assert.equal(drawPuckTouchpad(broken, { width: 320, height: 180 }), false);
});

/* ── 11. Mount lifecycle ──────────────────────────────────────────────────── */

test('mountPuckCompanionWeb returns null for missing or invalid containers', () => {
  assert.equal(mountPuckCompanionWeb(null), null);
  assert.equal(mountPuckCompanionWeb(42), null);
  assert.equal(mountPuckCompanionWeb('#missing'), null);
  assert.equal(mountPuckCompanionWeb({ innerHTML: '' }), null);
  assert.equal(mountPuckCompanionWeb({ innerHTML: '', ownerDocument: {} }), null);
});

test('mountPair companion mounts with defaults, styles and full controller contract', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow();
  const ctrl = mountPuckCompanionWeb(harness.container, { window: win });
  assert.ok(ctrl);
  for (const method of ['pairDemo', 'disconnect', 'sendQuickControl', 'beamUrl', 'getState', 'destroy']) {
    assert.equal(typeof ctrl[method], 'function', `${method} exposed`);
  }
  assert.equal(doc._headChildren.length, 1);
  assert.equal(doc._headChildren[0].id, PUCK_COMPANION_STYLE_ID);
  assert.ok(harness.container.innerHTML.includes('pcw-demo'));
  assert.ok(harness.container.innerHTML.includes('Demo Loopback Mode'));
  assert.ok(harness.container.innerHTML.includes('data-pcw-canvas'));

  assert.ok(harness.canvas.width > 0);
  assert.equal(harness.canvas.width, 820);
  assert.equal(harness.canvas.height, 360);
  assert.ok(harness.mockCtx.calls.includes('fillText'));

  const snap = ctrl.getState();
  assert.equal(snap.connection, 'DISCONNECTED');
  assert.equal(snap.paired, false);
  assert.equal(snap.dimming, 2);
  assert.equal(snap.volume, 70);
  assert.equal(snap.refreshRateHz, 90);
  assert.equal(snap.modeId, 'command_center');
  assert.equal(snap.destroyed, false);
  assert.match(snap.notice, /Demo Loopback Mode/);
  assert.equal(harness.refs['[data-pcw-connection]'].textContent, 'DISCONNECTED');
  assert.equal(harness.refs['[data-pcw-connection]'].attrs['data-state'], 'DISCONNECTED');
  assert.equal(harness.refs['[data-pcw-dimming-out]'].textContent, '2 / 5');
  assert.equal(harness.refs['[data-pcw-volume-out]'].textContent, '70%');
  assert.equal(harness.refs['[data-pcw-volume-bar]'].style.width, '70%');
  assert.equal(harness.refs['[data-pcw-packet-json]'].textContent, 'Awaiting first packet…');
  assert.match(harness.refs['[data-pcw-session]'].textContent, /session: —/);
  assert.equal(harness.refs['[data-pcw-action="disconnect"]'].disabled, true);
  assert.ok(harness.refs['[data-pcw-packet-list]'].innerHTML.includes('No packets yet'));

  assert.equal(ctrl.destroy(), true);
  assert.equal(ctrl.destroy(), false);
  assert.equal(ctrl.destroyed, true);
  assert.equal(harness.container.innerHTML, '');
  assert.equal((harness.container._listeners.get('click') || []).length, 0);
  assert.equal((harness.canvas._listeners.get('pointerdown') || []).length, 0);
});

test('mount injects styles once, replaces stale instances and supports reduced motion', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow({ reducedMotion: true });
  const first = mountPuckCompanionWeb(harness.container, { window: win });
  const second = mountPuckCompanionWeb(harness.container, { window: win });
  assert.equal(first.destroyed, true);
  assert.equal(second.destroyed, false);
  assert.equal(doc._headChildren.length, 1);
  assert.equal(first.getState().connection, 'DISCONNECTED');
  second.destroy();

  const harness2 = createCompanionHarness(createMockDocument());
  const auto = mountPuckCompanionWeb(harness2.container, { window: createFakeWindow(), autoPairDemo: true });
  assert.equal(auto.getState().connection, 'PAIRED_DEMO');
  assert.equal(auto.getState().sessionId, DEMO_SESSION_ID);
  auto.destroy();
});

test('mount exposes working pairDemo, disconnect, sendQuickControl, beamUrl and getState', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow();
  const ctrl = mountPuckCompanionWeb(harness.container, { window: win, now: () => 1000 });

  const paired = ctrl.pairDemo();
  assert.equal(paired.ok, true);
  assert.equal(paired.connection, 'PAIRED_DEMO');
  let snap = ctrl.getState();
  assert.equal(snap.connection, 'PAIRED_DEMO');
  assert.equal(snap.paired, true);
  assert.equal(snap.sessionId, DEMO_SESSION_ID);
  assert.equal(snap.host, 'localhost');
  assert.match(snap.notice, /Demo Loopback Mode active/);
  assert.equal(snap.noticeTone, 'success');
  assert.equal(harness.refs['[data-pcw-connection]'].textContent, 'PAIRED_DEMO');
  assert.equal(harness.refs['[data-pcw-connection]'].classList.contains('is-demo'), true);
  assert.equal(harness.refs['[data-pcw-action="disconnect"]'].disabled, false);
  assert.match(harness.refs['[data-pcw-session]'].textContent, /demo-loopback · demo/);
  assert.equal(harness.refs['[data-pcw-input="host"]'].value, 'localhost');

  const dim = ctrl.sendQuickControl('dimming', 4);
  assert.ok(dim);
  assert.equal(dim.seq, 1);
  assert.equal(dim.envelope.payload.value, 4);
  snap = ctrl.getState();
  assert.equal(snap.dimming, 4);
  assert.equal(harness.refs['[data-pcw-dimming-out]'].textContent, '4 / 5');
  assert.equal(harness.refs['[data-pcw-packet-count]'].textContent, '1 / 40');
  assert.ok(harness.refs['[data-pcw-packet-json]'].textContent.includes('"type": "quick_control"'));
  assert.ok(harness.refs['[data-pcw-packet-list]'].innerHTML.includes('quick_control'));

  const beam = ctrl.beamUrl('https://example.com/lab');
  assert.ok(beam);
  assert.equal(beam.seq, 2);
  assert.equal(beam.envelope.payload.url, 'https://example.com/lab');
  assert.match(ctrl.getState().notice, /Beamed https:\/\/example\.com\/lab/);
  assert.ok(harness.refs['[data-pcw-packet-json]'].textContent.includes('beam_url'));

  assert.equal(ctrl.beamUrl('javascript:alert(1)'), null);
  snap = ctrl.getState();
  assert.equal(snap.seq, 2);
  assert.equal(snap.packets.length, 2);
  assert.match(snap.notice, /Blocked unsafe URL/);
  assert.equal(snap.noticeTone, 'error');

  const disconnected = ctrl.disconnect();
  assert.equal(disconnected.ok, true);
  snap = ctrl.getState();
  assert.equal(snap.connection, 'DISCONNECTED');
  assert.equal(snap.paired, false);
  assert.equal(snap.packets.length, 2, 'history remains for inspection');
  assert.equal(harness.refs['[data-pcw-action="disconnect"]'].disabled, true);
  assert.match(snap.notice, /Disconnected/);

  // Unpaired mount actions surface the pairing notice and never throw.
  assert.equal(ctrl.sendQuickControl('volume', 20), null);
  assert.match(ctrl.getState().notice, /Pair over LAN or start Demo Loopback Mode first/);
  assert.equal(ctrl.beamUrl('https://example.com'), null);
  ctrl.destroy();
});

test('pairing bar validates LAN input and pairs through the UI with transport', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow();
  const transport = createTransport();
  const ctrl = mountPuckCompanionWeb(harness.container, {
    window: win,
    transport,
    now: () => 2500,
  });

  inputField(harness.container, 'host', '8.8.8.8');
  inputField(harness.container, 'pin', '123456');
  clickAction(harness.container, 'pair-lan');
  let snap = ctrl.getState();
  assert.equal(snap.connection, 'DISCONNECTED');
  assert.equal(snap.noticeTone, 'error');
  assert.match(snap.notice, /private LAN host/);
  assert.equal(harness.refs['[data-pcw-notice]'].attrs['data-tone'], 'error');

  inputField(harness.container, 'host', '192.168.1.42');
  inputField(harness.container, 'pin', '12345');
  clickAction(harness.container, 'pair-lan');
  snap = ctrl.getState();
  assert.equal(snap.connection, 'DISCONNECTED');
  assert.match(snap.notice, /exactly 6 digits/);
  assert.equal(harness.refs['[data-pcw-input="pin"]'].value, '12345', 'invalid pin stays editable');

  inputField(harness.container, 'host', '  Aura.Local ');
  inputField(harness.container, 'pin', '654321');
  clickAction(harness.container, 'pair-lan');
  snap = ctrl.getState();
  assert.equal(snap.connection, 'PAIRED_LAN');
  assert.equal(snap.host, 'aura.local');
  assert.equal(snap.pin, '');
  assert.match(snap.sessionId, /^lan-[0-9a-f]{8}$/);
  assert.equal(snap.noticeTone, 'success');
  assert.match(snap.notice, /Paired over LAN with aura\.local/);
  assert.equal(harness.refs['[data-pcw-input="pin"]'].value, '');
  assert.equal(harness.refs['[data-pcw-input="host"]'].value, 'aura.local');
  assert.equal(transport.sent.length, 0);
  assert.equal(harness.refs['[data-pcw-connection]'].classList.contains('is-lan'), true);

  // Keyboard Enter on host field pairs too.
  ctrl.disconnect();
  assert.equal(transport.closed, 1);
  inputField(harness.container, 'host', '10.0.0.8');
  inputField(harness.container, 'pin', '000001');
  keyField(harness.container, 'pin', 'Enter');
  snap = ctrl.getState();
  assert.equal(snap.connection, 'PAIRED_LAN');
  assert.equal(snap.host, '10.0.0.8');
  ctrl.destroy();
  assert.equal(transport.closed, 2);
});

test('quick control UI hooks update state, values and transport packets', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow();
  const transport = createTransport();
  const ctrl = mountPuckCompanionWeb(harness.container, {
    window: win,
    transport,
    now: () => 4000,
  });
  ctrl.pairDemo();

  // Demo mode never uses the LAN transport, even if provided.
  clickAction(harness.container, 'pair-demo');
  assert.equal(transport.sent.length, 0);
  assert.equal(ctrl.getState().connection, 'PAIRED_DEMO');

  inputField(harness.container, 'dimming', '5');
  let snap = ctrl.getState();
  assert.equal(snap.dimming, 5);
  assert.equal(snap.packets[0].envelope.payload.value, 5);
  assert.equal(harness.refs['[data-pcw-dimming-out]'].textContent, '5 / 5');
  assert.equal(harness.refs['[data-pcw-input="dimming"]'].value, '5');
  const pipState = harness.all['[data-pcw-pip]'].map((el) => el.classList.contains('is-active'));
  assert.deepEqual(pipState, [true, true, true, true, true, false]);
  assert.equal(harness.refs['[data-pcw-notice]'].textContent.includes('Electrochromic dimmer'), true);

  inputField(harness.container, 'volume', '33');
  snap = ctrl.getState();
  assert.equal(snap.volume, 33);
  assert.equal(harness.refs['[data-pcw-volume-out]'].textContent, '33%');
  assert.equal(harness.refs['[data-pcw-volume-bar]'].style.width, '33%');
  assert.equal(harness.refs['[data-pcw-input="volume"]'].value, '33');

  clickAction(harness.container, 'set-refresh', { 'data-pcw-refresh': '72' });
  snap = ctrl.getState();
  assert.equal(snap.refreshRateHz, 72);
  assert.equal(snap.packets[0].envelope.payload.control, 'refresh_rate');
  assert.equal(snap.packets[0].envelope.payload.value, 72);
  const refreshBtns = harness.all['[data-pcw-action="set-refresh"]'];
  assert.deepEqual(refreshBtns.map((el) => el.getAttribute('aria-pressed')), ['true', 'false', 'false']);
  assert.equal(harness.refs['[data-pcw-notice]'].textContent.includes('72 Hz'), true);

  clickAction(harness.container, 'set-mode', { 'data-pcw-mode': 'hyper_gaming' });
  snap = ctrl.getState();
  assert.equal(snap.modeId, 'hyper_gaming');
  assert.equal(snap.modeLabel, 'Hyper Gaming');
  assert.equal(snap.dimming, 4);
  assert.equal(snap.refreshRateHz, 120);
  assert.deepEqual(snap.packets[0].envelope.payload, { control: 'mode', value: 'hyper_gaming' });
  assert.equal(harness.refs['[data-pcw-dimming-out]'].textContent, '4 / 5');
  const modeBtns = harness.all['[data-pcw-action="set-mode"]'];
  assert.equal(modeBtns.find((el) => el.getAttribute('data-pcw-mode') === 'hyper_gaming').getAttribute('aria-pressed'), 'true');
  assert.equal(harness.refs['[data-pcw-notice]'].textContent.includes('Hyper Gaming engaged'), true);

  // LAN session sends through transport from UI actions.
  ctrl.disconnect();
  clickAction(harness.container, 'pair-demo');
  clickAction(harness.container, 'set-mode', { 'data-pcw-mode': 'imax_cinema' });
  assert.equal(ctrl.getState().modeId, 'imax_cinema');
  assert.equal(transport.sent.length, 0);

  ctrl.destroy();
});

test('LAN UI actions push packets through the supplied transport', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const transport = createTransport();
  const ctrl = mountPuckCompanionWeb(harness.container, {
    window: createFakeWindow(),
    transport,
    initialHost: '192.168.1.99',
    initialPin: '123456',
    now: () => 7000,
  });
  clickAction(harness.container, 'pair-lan');
  assert.equal(ctrl.getState().connection, 'PAIRED_LAN');
  assert.equal(transport.sent.length, 0);

  clickAction(harness.container, 'set-mode', { 'data-pcw-mode': 'focus_pod' });
  assert.equal(transport.sent.length, 1);
  const sent = JSON.parse(transport.sent[0].json);
  assert.equal(sent.type, 'quick_control');
  assert.deepEqual(sent.payload, { control: 'mode', value: 'focus_pod' });
  assert.equal(sent.sessionId, ctrl.getState().sessionId);

  ctrl.destroy();
  assert.equal(transport.closed, 1);
});

test('voice orb click toggle and push-to-talk hold emit quick_control voice packets', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const ctrl = mountPuckCompanionWeb(harness.container, { window: createFakeWindow(), now: () => 100 });
  // Unpaired orb shows pairing hint and does not emit.
  clickAction(harness.container, 'voice-orb');
  assert.equal(ctrl.getState().voiceActive, false);
  assert.match(ctrl.getState().notice, /Pair over LAN or start Demo Loopback Mode first/);
  assert.equal(ctrl.getState().packets.length, 0);

  ctrl.pairDemo();
  clickAction(harness.container, 'voice-orb');
  let snap = ctrl.getState();
  assert.equal(snap.voiceActive, true);
  assert.equal(snap.packets[0].envelope.payload.control, 'voice');
  assert.equal(snap.packets[0].envelope.payload.value, true);
  assert.equal(harness.refs['[data-pcw-action="voice-orb"]'].attrs['aria-pressed'], 'true');
  assert.equal(harness.refs['[data-pcw-action="voice-orb"]'].classList.contains('is-active'), true);
  assert.match(harness.refs['[data-pcw-voice-label]'].textContent, /Listening/);

  clickAction(harness.container, 'voice-orb');
  snap = ctrl.getState();
  assert.equal(snap.voiceActive, false);
  assert.equal(snap.packets[0].envelope.payload.value, false);
  assert.equal(harness.refs['[data-pcw-action="voice-orb"]'].attrs['aria-pressed'], 'false');
  assert.equal(harness.refs['[data-pcw-voice-label]'].textContent, 'Hold to Talk');

  // Pointer push-to-talk hold: down -> true, up -> false, suppressed click ignored.
  const orb = harness.refs['[data-pcw-action="voice-orb"]'];
  orb.dispatch('pointerdown', { pointerId: 1, preventDefault() {} });
  assert.equal(ctrl.getState().voiceActive, true);
  orb.dispatch('pointerup', { pointerId: 1, preventDefault() {} });
  assert.equal(ctrl.getState().voiceActive, false);
  const packetCount = ctrl.getState().packets.length;
  clickAction(harness.container, 'voice-orb');
  assert.equal(ctrl.getState().voiceActive, false, 'synthetic click after pointer hold is swallowed');
  assert.equal(ctrl.getState().packets.length, packetCount);
  ctrl.destroy();
});

test('keyboard quick type and beam URL bars emit validated envelopes', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const ctrl = mountPuckCompanionWeb(harness.container, { window: createFakeWindow(), now: () => 300 });
  ctrl.pairDemo();

  inputField(harness.container, 'keyboard', '');
  clickAction(harness.container, 'send-keyboard');
  assert.equal(ctrl.getState().packets.length, 0);
  assert.match(ctrl.getState().notice, /Enter text or a keyCode/);

  inputField(harness.container, 'keyboard', 'Hello Aura');
  clickAction(harness.container, 'send-keyboard');
  let snap = ctrl.getState();
  assert.equal(snap.packets.length, 1);
  assert.equal(snap.packets[0].type, 'keyboard_text');
  assert.equal(snap.packets[0].envelope.payload.text, 'Hello Aura');
  assert.equal(harness.refs['[data-pcw-input="keyboard"]'].value, '');
  assert.match(snap.notice, /Sent keyboard_text/);

  inputField(harness.container, 'keyboard', 'Enter');
  keyField(harness.container, 'keyboard', 'Enter', 'Enter');
  snap = ctrl.getState();
  assert.equal(snap.packets[0].type, 'keyboard_text');
  assert.equal(snap.packets[0].envelope.payload.text, 'Enter');

  inputField(harness.container, 'beam-url', 'javascript:alert(1)');
  clickAction(harness.container, 'beam-url');
  snap = ctrl.getState();
  assert.equal(snap.packets.length, 2);
  assert.match(snap.notice, /Blocked unsafe URL/);
  assert.equal(snap.noticeTone, 'error');

  inputField(harness.container, 'beam-url', 'https://example.com/demo');
  clickAction(harness.container, 'beam-url');
  snap = ctrl.getState();
  assert.equal(snap.packets.length, 3);
  assert.equal(snap.packets[0].type, 'beam_url');
  assert.equal(snap.packets[0].envelope.payload.url, 'https://example.com/demo');
  assert.equal(harness.refs['[data-pcw-input="beam-url"]'].value, '');
  assert.match(snap.notice, /Beamed/);

  inputField(harness.container, 'beam-url', 'bloodaura://world/cinema');
  keyField(harness.container, 'beam-url', 'Enter', 'bloodaura://world/cinema');
  snap = ctrl.getState();
  assert.equal(snap.packets[0].envelope.payload.url, 'bloodaura://world/cinema');

  clickAction(harness.container, 'clear-log');
  snap = ctrl.getState();
  assert.equal(snap.packets.length, 0);
  assert.equal(harness.refs['[data-pcw-packet-json]'].textContent, 'Awaiting first packet…');
  assert.equal(harness.refs['[data-pcw-packet-count]'].textContent, '0 / 40');
  ctrl.destroy();
});

/* ── 12. Mount touchpad gestures, inertia and canvas ──────────────────────── */

function canvasEvent(pointerId, clientX, clientY) {
  return { pointerId, clientX, clientY, preventDefault() {} };
}

test('touchpad canvas drag emits TrackpadDelta packets and starts inertia glide', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow();
  const clock = { now: 1000 };
  const ctrl = mountPuckCompanionWeb(harness.container, {
    window: win,
    now: () => clock.now,
  });

  // Unpaired pointerdown shows pairing hint and emits nothing.
  harness.canvas.dispatch('pointerdown', canvasEvent(1, 100, 100));
  assert.match(ctrl.getState().notice, /Pair over LAN or start Demo Loopback Mode to transmit/);
  assert.equal(ctrl.getState().packets.length, 0);

  ctrl.pairDemo();
  harness.canvas.dispatch('pointerdown', canvasEvent(1, 100, 100));
  assert.equal(ctrl.getState().packets.length, 0);

  clock.now += 16;
  harness.canvas.dispatch('pointermove', canvasEvent(1, 130, 140));
  let snap = ctrl.getState();
  assert.equal(snap.packets.length, 1);
  let packet = snap.packets[0];
  assert.equal(packet.type, 'trackpad_delta');
  assert.deepEqual(packet.envelope.payload, {
    dx: 30,
    dy: 40,
    scrollDx: 0,
    scrollDy: 0,
    fingers: 1,
    tapKind: 'none',
  });
  assert.match(harness.refs['[data-pcw-gesture-label]'].textContent, /drag 30, 40/);
  assert.ok(harness.mockCtx.calls.includes('arc'));

  clock.now += 16;
  harness.canvas.dispatch('pointerup', canvasEvent(1, 130, 140));
  snap = ctrl.getState();
  assert.equal(snap.inertia.active, true);
  assert.ok(snap.inertia.speed > 0);
  const rafCount = win._rafQueue.filter(Boolean).length;
  assert.ok(rafCount >= 1, 'inertia animation frame scheduled');
  assert.match(harness.refs['[data-pcw-inertia-state]'].textContent, /inertia \d+ px\/s/);

  const frame = win._rafQueue.find(Boolean);
  const beforeFrames = ctrl.getState().packets.length;
  frame(16);
  snap = ctrl.getState();
  assert.ok(snap.packets.length > beforeFrames, 'inertia frame emitted a decaying packet');
  assert.equal(snap.packets[0].type, 'trackpad_delta');
  assert.ok(Math.abs(snap.packets[0].envelope.payload.dx) > 0);

  ctrl.stopInertia();
  assert.equal(ctrl.getState().inertia.active, false);
  assert.equal(harness.refs['[data-pcw-inertia-state]'].textContent, 'inertia idle');
  ctrl.destroy();
});

test('touchpad taps detect tap, double tap, long press, two-finger tap and right click', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow();
  const clock = { now: 10_000 };
  const ctrl = mountPuckCompanionWeb(harness.container, { window: win, now: () => clock.now });
  ctrl.pairDemo();

  const tap = (downAt, upAt, x = 200, y = 150) => {
    clock.now = downAt;
    harness.canvas.dispatch('pointerdown', canvasEvent(1, x, y));
    clock.now = upAt;
    harness.canvas.dispatch('pointerup', canvasEvent(1, x, y));
  };

  tap(10_000, 10_050);
  let latest = ctrl.getState().packets[0].envelope.payload;
  assert.equal(latest.tapKind, 'tap');
  assert.equal(latest.fingers, 1);
  assert.equal(latest.dx, 0);

  tap(10_100, 10_150);
  latest = ctrl.getState().packets[0].envelope.payload;
  assert.equal(latest.tapKind, 'double_tap');

  tap(10_600, 10_650);
  latest = ctrl.getState().packets[0].envelope.payload;
  assert.equal(latest.tapKind, 'tap');

  tap(11_500, 12_100);
  latest = ctrl.getState().packets[0].envelope.payload;
  assert.equal(latest.tapKind, 'long_press');

  // Two-finger tap requires both pointers down and released without movement.
  clock.now = 13_000;
  harness.canvas.dispatch('pointerdown', canvasEvent(1, 100, 100));
  harness.canvas.dispatch('pointerdown', canvasEvent(2, 160, 100));
  clock.now = 13_080;
  harness.canvas.dispatch('pointerup', canvasEvent(1, 100, 100));
  harness.canvas.dispatch('pointerup', canvasEvent(2, 160, 100));
  latest = ctrl.getState().packets[0].envelope.payload;
  assert.equal(latest.tapKind, 'two_finger_tap');
  assert.equal(latest.fingers, 2);

  const countBefore = ctrl.getState().packets.length;
  harness.canvas.dispatch('contextmenu', { preventDefault() {} });
  latest = ctrl.getState().packets[0].envelope.payload;
  assert.equal(latest.tapKind, 'right_click');
  assert.equal(ctrl.getState().packets.length, countBefore + 1);
  assert.equal(harness.refs['[data-pcw-gesture-label]'].textContent, 'right click');
  ctrl.destroy();
});

test('two-finger drag emits scroll deltas on fingers 2', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow();
  const clock = { now: 20_000 };
  const ctrl = mountPuckCompanionWeb(harness.container, { window: win, now: () => clock.now });
  ctrl.pairDemo();

  harness.canvas.dispatch('pointerdown', canvasEvent(1, 100, 100));
  harness.canvas.dispatch('pointerdown', canvasEvent(2, 180, 100));
  clock.now += 16;
  harness.canvas.dispatch('pointermove', canvasEvent(1, 120, 112));
  let snap = ctrl.getState();
  assert.equal(snap.packets.length, 1);
  assert.deepEqual(snap.packets[0].envelope.payload, {
    dx: 0,
    dy: 0,
    scrollDx: 20,
    scrollDy: 12,
    fingers: 2,
    tapKind: 'none',
  });
  assert.match(harness.refs['[data-pcw-gesture-label]'].textContent, /2F scroll 20, 12/);

  clock.now += 16;
  harness.canvas.dispatch('pointermove', canvasEvent(2, 190, 95));
  snap = ctrl.getState();
  assert.equal(snap.packets.length, 2);
  assert.equal(snap.packets[0].envelope.payload.scrollDx, 10);
  assert.equal(snap.packets[0].envelope.payload.scrollDy, -5);
  assert.equal(snap.packets[0].envelope.payload.fingers, 2);

  harness.canvas.dispatch('pointerup', canvasEvent(1, 120, 112));
  harness.canvas.dispatch('pointerup', canvasEvent(2, 190, 95));
  snap = ctrl.getState();
  assert.equal(snap.packets.length, 2, 'two-finger release does not emit tap');
  assert.equal(snap.inertia.active, false);
  ctrl.destroy();
});

test('canvas resize and destroy tear down gesture listeners and transport', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow();
  const transport = createTransport();
  const ctrl = mountPuckCompanionWeb(harness.container, {
    window: win,
    transport,
    initialHost: 'localhost',
    initialPin: '123456',
  });
  clickAction(harness.container, 'pair-lan');
  assert.equal(ctrl.getState().connection, 'PAIRED_LAN');

  harness.canvas.getBoundingClientRect = () => ({ left: 0, top: 0, width: 600, height: 300 });
  for (const fn of win._listeners.get('resize') || []) fn();
  assert.equal(harness.canvas.width, 600);
  assert.equal(harness.canvas.height, 300);
  assert.equal(ctrl.resize(), false);

  ctrl.destroy();
  assert.equal(transport.closed, 1);
  assert.equal(harness.canvas.width, 600, 'destroy leaves last canvas dimensions');
  const packetsBefore = ctrl.getState().packets.length;
  harness.canvas.dispatch('pointerdown', canvasEvent(1, 50, 50));
  clickAction(harness.container, 'pair-demo');
  clickAction(harness.container, 'send-keyboard');
  assert.equal(ctrl.getState().packets.length, packetsBefore);
  assert.equal(ctrl.render(), null);
  assert.equal(ctrl.pairDemo(), null);
  assert.equal(ctrl.disconnect(), null);
});

test('disconnect mid-gesture cancels inertia and clears stale pointers for the next session', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow();
  const clock = { now: 30_000 };
  const ctrl = mountPuckCompanionWeb(harness.container, { window: win, now: () => clock.now });
  ctrl.pairDemo();

  // Leave pointer 1 captured mid-drag, then lose the session.
  harness.canvas.dispatch('pointerdown', canvasEvent(1, 100, 100));
  clock.now += 16;
  harness.canvas.dispatch('pointermove', canvasEvent(1, 140, 150));
  ctrl.disconnect();
  assert.equal(harness.refs['[data-pcw-gesture-label]'].textContent, 'Tap · Drag · 2-finger scroll');

  // Reconnect and tap with a new pointer id: the abandoned pointer 1 must not
  // leave the gesture engine stuck waiting for another release.
  ctrl.pairDemo();
  let before = ctrl.getState().packets.length;
  clock.now = 31_000;
  harness.canvas.dispatch('pointerdown', canvasEvent(2, 200, 150));
  clock.now = 31_040;
  harness.canvas.dispatch('pointerup', canvasEvent(2, 200, 150));
  let snap = ctrl.getState();
  assert.equal(snap.packets.length, before + 1);
  assert.equal(snap.packets[0].envelope.payload.tapKind, 'tap');

  // A rapid drag starts an inertia glide; disconnecting must cancel its frame.
  clock.now = 32_000;
  harness.canvas.dispatch('pointerdown', canvasEvent(3, 100, 100));
  clock.now += 16;
  harness.canvas.dispatch('pointermove', canvasEvent(3, 240, 180));
  clock.now += 16;
  harness.canvas.dispatch('pointerup', canvasEvent(3, 240, 180));
  assert.equal(win._rafQueue.filter(Boolean).length, 1, 'inertia glide scheduled');
  assert.equal(ctrl.getState().inertia.active, true);
  ctrl.disconnect();
  assert.equal(win._rafQueue.filter(Boolean).length, 0, 'disconnect cancels pending inertia frame');
  snap = ctrl.getState();
  assert.equal(snap.inertia.active, false);
  assert.equal(harness.refs['[data-pcw-gesture-label]'].textContent, 'Tap · Drag · 2-finger scroll');
  ctrl.destroy();
});

test('backgrounding the page cancels active touchpad pointers and inertia frames', () => {
  const doc = createMockDocument();
  const harness = createCompanionHarness(doc);
  const win = createFakeWindow();
  const clock = { now: 40_000 };
  const ctrl = mountPuckCompanionWeb(harness.container, { window: win, now: () => clock.now });
  ctrl.pairDemo();

  harness.canvas.dispatch('pointerdown', canvasEvent(1, 80, 90));
  clock.now += 16;
  harness.canvas.dispatch('pointermove', canvasEvent(1, 180, 150));
  clock.now += 16;
  harness.canvas.dispatch('pointerup', canvasEvent(1, 180, 150));
  assert.equal(win._rafQueue.filter(Boolean).length, 1, 'inertia glide scheduled');

  harness.canvas.dispatch('pointerdown', canvasEvent(2, 160, 120));
  doc.hidden = true;
  doc.dispatch('visibilitychange');
  assert.equal(win._rafQueue.filter(Boolean).length, 0, 'hidden page cancels pending frame');
  assert.equal(ctrl.getState().inertia.active, false);
  assert.equal(harness.refs['[data-pcw-gesture-label]'].textContent, 'Tap · Drag · 2-finger scroll');

  doc.hidden = false;
  const before = ctrl.getState().packets.length;
  clock.now = 41_000;
  harness.canvas.dispatch('pointerdown', canvasEvent(3, 220, 160));
  clock.now = 41_050;
  harness.canvas.dispatch('pointerup', canvasEvent(3, 220, 160));
  assert.equal(ctrl.getState().packets.length, before + 1);
  assert.equal(ctrl.getState().packets[0].envelope.payload.tapKind, 'tap');
  ctrl.destroy();
});
