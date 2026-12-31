// Blood Aura — Interactive Blood XR 12-World Live WASM Arcade Launcher & 3D
// Preview Stage tests.
// Covers: module purity/syntax, catalog integrity, filtering/search, WASM
// header validation, deterministic 3D preview projection for all 12 bespoke
// presets, scoped CSS injection, real WASM probing (including the real
// site/xr/*.wasm binaries), and the full mount/render/interaction/
// animation/teardown lifecycle through a zero-dependency fake DOM + canvas.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import mountBloodXrArcadeDefault, {
  DEVICE_NAME,
  BLOODXR_COMPILER,
  BLOODXR_ABI,
  BLOODXR_ALLOCS_PER_FRAME,
  BLOODXR_ARCADE_WORLDS,
  BLOODXR_ARCADE_WORLD_IDS,
  BLOODXR_ARCADE_WORLD_BY_ID,
  ARCADE_CATEGORIES,
  ARCADE_CATEGORY_IDS,
  PREVIEW_PRESETS,
  PREVIEW_VIEWBOX,
  WASM_MAGIC,
  WASM_VERSION,
  BLOODXR_ARCADE_STYLE_ID,
  BLOODXR_ARCADE_CSS,
  ensureBloodXrArcadeStyles,
  normalizeArcadeCategory,
  normalizeSearchText,
  resolveArcadeWorld,
  filterArcadeWorlds,
  toUint8Array,
  inspectWasmHeader,
  validateWasmHeader,
  formatWasmBytes,
  formatWasmProbeStatus,
  normalizePointer,
  projectWorldPreviewFrame,
  mountBloodXrArcade,
} from '../site/js/bloodxr-arcade.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'bloodxr-arcade.js');
const source = readFileSync(JS_PATH, 'utf8');

const EXPECTED_WORLD_IDS = [
  'blood-aura',
  'aura-pulse',
  'aura-cinema',
  'aura-zen',
  'aura-solar',
  'aura-beats',
  'aura-whiteboard',
  'aura-tabletop',
  'aura-cyberdeck',
  'aura-earth',
  'aura-synth',
  'aura-studio3d',
];

const EXPECTED_CATEGORIES = ['all', 'gaming', 'cinema', 'creative', 'productivity', 'relax'];

const approx = (actual, expected, tolerance = 1e-6, label = '') => {
  assert.ok(
    Number.isFinite(actual) && Math.abs(actual - expected) <= tolerance,
    `${label || 'value'}: expected ${actual} to be within ${tolerance} of ${expected}`,
  );
};

/* ══════════════════════════════════════════════════════════════════════════
   Zero-dependency fake DOM / canvas harness
   ══════════════════════════════════════════════════════════════════════════ */

function attachEventApi(target) {
  target._listeners = new Map();
  target.addEventListener = function addEventListener(type, fn) {
    if (typeof fn !== 'function') return;
    if (!this._listeners.has(type)) this._listeners.set(type, new Set());
    this._listeners.get(type).add(fn);
  };
  target.removeEventListener = function removeEventListener(type, fn) {
    const set = this._listeners.get(type);
    if (set) set.delete(fn);
  };
  target.dispatchEvent = function dispatchEvent(event) {
    const ev = event && typeof event === 'object' ? event : { type: String(event) };
    ev.type = ev.type || 'event';
    if (typeof ev.preventDefault !== 'function') {
      ev.preventDefault = function preventDefault() {
        ev.defaultPrevented = true;
      };
    }
    if (typeof ev.stopPropagation !== 'function') {
      ev.stopPropagation = function stopPropagation() {
        ev.propagationStopped = true;
      };
    }
    ev.target = ev.target || this;
    ev.currentTarget = this;
    const set = this._listeners.get(ev.type);
    if (set) {
      for (const fn of [...set]) fn.call(this, ev);
    }
    return !ev.defaultPrevented;
  };
  target.listenerCount = function listenerCount(type) {
    return this._listeners.get(type)?.size || 0;
  };
  return target;
}

class FakeClassList {
  constructor(el) {
    this._el = el;
    this._set = new Set();
  }

  _sync(names) {
    this._set = new Set(names);
    this._el._className = [...this._set].join(' ');
  }

  _syncFromString(value) {
    this._sync(String(value || '').split(/\s+/).filter(Boolean));
  }

  add(...names) {
    for (const n of names) this._set.add(String(n));
    this._el._className = [...this._set].join(' ');
  }

  remove(...names) {
    for (const n of names) this._set.delete(String(n));
    this._el._className = [...this._set].join(' ');
  }

  toggle(name, force) {
    const key = String(name);
    const shouldAdd = force === undefined ? !this._set.has(key) : Boolean(force);
    if (shouldAdd) this._set.add(key);
    else this._set.delete(key);
    this._el._className = [...this._set].join(' ');
    return shouldAdd;
  }

  contains(name) {
    return this._set.has(String(name));
  }
}

class FakeCtx {
  constructor() {
    this.calls = [];
    this.ops = [];
    this.gradients = [];
    this.fillStyle = '#000000';
    this.strokeStyle = '#000000';
    this.lineWidth = 1;
    this.globalAlpha = 1;
    this.globalCompositeOperation = 'source-over';
    this.font = '10px sans-serif';
    this.textAlign = 'start';
    this.textBaseline = 'alphabetic';
    this.shadowBlur = 0;
    this.shadowColor = 'transparent';
    this.filter = 'none';
    this.imageSmoothingEnabled = true;
    this.lineCap = 'butt';
    this.lineJoin = 'miter';
    this._lineDash = [];
    this._stack = [];
  }

  _captureState() {
    return {
      fillStyle: this.fillStyle,
      strokeStyle: this.strokeStyle,
      lineWidth: this.lineWidth,
      globalAlpha: this.globalAlpha,
      globalCompositeOperation: this.globalCompositeOperation,
      font: this.font,
      textAlign: this.textAlign,
      textBaseline: this.textBaseline,
      lineCap: this.lineCap,
      lineJoin: this.lineJoin,
    };
  }

  _restoreState(state) {
    Object.assign(this, state);
  }

  _record(name, args) {
    const entry = {
      name,
      args,
      fillStyle: this.fillStyle,
      strokeStyle: this.strokeStyle,
      globalAlpha: this.globalAlpha,
      globalCompositeOperation: this.globalCompositeOperation,
    };
    this.calls.push(entry);
    this.ops.push(entry);
  }

  save() {
    this._stack.push(this._captureState());
    this._record('save', []);
  }

  restore() {
    const state = this._stack.pop();
    if (state) this._restoreState(state);
    this._record('restore', []);
  }

  beginPath() { this._record('beginPath', []); }
  closePath() { this._record('closePath', []); }
  moveTo(x, y) { this._record('moveTo', [x, y]); }
  lineTo(x, y) { this._record('lineTo', [x, y]); }
  quadraticCurveTo(a, b, c, d) { this._record('quadraticCurveTo', [a, b, c, d]); }
  bezierCurveTo(a, b, c, d, e, f) { this._record('bezierCurveTo', [a, b, c, d, e, f]); }
  arc(x, y, r, s, e) { this._record('arc', [x, y, r, s, e]); }
  ellipse(x, y, rx, ry, rot, s, e) { this._record('ellipse', [x, y, rx, ry, rot, s, e]); }
  rect(x, y, w, h) { this._record('rect', [x, y, w, h]); }
  fill() { this._record('fill', []); }
  stroke() { this._record('stroke', []); }
  fillRect(x, y, w, h) { this._record('fillRect', [x, y, w, h]); }
  strokeRect(x, y, w, h) { this._record('strokeRect', [x, y, w, h]); }
  clearRect(x, y, w, h) { this._record('clearRect', [x, y, w, h]); }
  clip() { this._record('clip', []); }
  setLineDash(arr) { this._lineDash = Array.isArray(arr) ? [...arr] : []; this._record('setLineDash', [arr]); }
  getLineDash() { return [...this._lineDash]; }
  setTransform(a, b, c, d, e, f) { this._record('setTransform', [a, b, c, d, e, f]); }
  resetTransform() { this._record('resetTransform', []); }
  translate(x, y) { this._record('translate', [x, y]); }
  rotate(a) { this._record('rotate', [a]); }
  scale(x, y) { this._record('scale', [x, y]); }
  fillText(text, x, y) { this._record('fillText', [text, x, y]); }
  strokeText(text, x, y) { this._record('strokeText', [text, x, y]); }
  measureText(text) {
    this._record('measureText', [text]);
    return { width: String(text).length * 5.6 };
  }
  drawImage(...args) { this._record('drawImage', args); }

  createGradient(type, args) {
    const gradient = {
      type,
      args,
      stops: [],
      addColorStop(offset, color) {
        this.stops.push({ offset, color });
      },
    };
    this.gradients.push(gradient);
    this._record(type === 'linear' ? 'createLinearGradient' : 'createRadialGradient', args);
    return gradient;
  }

  createLinearGradient(x0, y0, x1, y1) { return this.createGradient('linear', [x0, y0, x1, y1]); }
  createRadialGradient(x0, y0, r0, x1, y1, r1) { return this.createGradient('radial', [x0, y0, r0, x1, y1, r1]); }

  resetOps() {
    this.calls.length = 0;
    this.ops.length = 0;
    this.gradients.length = 0;
  }
}

class FakeElement {
  constructor(doc, tagName) {
    this.ownerDocument = doc;
    this.tagName = String(tagName).toUpperCase();
    this.nodeName = this.tagName;
    this.nodeType = 1;
    this.children = [];
    this.parentNode = null;
    this.attributes = new Map();
    this._className = '';
    this.classList = new FakeClassList(this);
    this._text = '';
    this._styleVars = {};
    const self = this;
    this.style = {
      cursor: '',
      width: '',
      height: '',
      setProperty(name, value) { self._styleVars[name] = String(value); },
      getPropertyValue(name) { return self._styleVars[name] || ''; },
      removeProperty(name) { delete self._styleVars[name]; },
    };
    this.id = '';
    this.disabled = false;
    this.value = '';
    this._rect = { left: 0, top: 0, width: 0, height: 0 };
    this.clientWidth = 0;
    this.clientHeight = 0;
    this._capturedPointers = new Set();
    attachEventApi(this);
  }

  get className() { return this._className; }

  set className(value) {
    this._className = String(value);
    this.classList._syncFromString(this._className);
  }

  get textContent() { return this._text; }

  set textContent(value) { this._text = String(value); }

  setAttribute(name, value) {
    const key = String(name);
    const val = String(value);
    this.attributes.set(key, val);
    if (key === 'id') this.id = val;
    if (key === 'class') this.className = val;
    if (key === 'value') this.value = val;
  }

  getAttribute(name) {
    return this.attributes.has(name) ? this.attributes.get(name) : null;
  }

  hasAttribute(name) { return this.attributes.has(name); }

  removeAttribute(name) {
    this.attributes.delete(name);
    if (name === 'id') this.id = '';
    if (name === 'class') this.className = '';
  }

  appendChild(child) {
    if (!child) return child;
    if (child.parentNode) child.parentNode.removeChild(child);
    child.parentNode = this;
    this.children.push(child);
    return child;
  }

  removeChild(child) {
    const idx = this.children.indexOf(child);
    if (idx >= 0) {
      this.children.splice(idx, 1);
      child.parentNode = null;
    }
    return child;
  }

  remove() {
    if (this.parentNode) this.parentNode.removeChild(this);
  }

  focus() {
    if (this.ownerDocument) this.ownerDocument.activeElement = this;
  }

  blur() {
    if (this.ownerDocument && this.ownerDocument.activeElement === this) this.ownerDocument.activeElement = null;
  }

  setPointerCapture(id) { this._capturedPointers.add(id); }
  releasePointerCapture(id) { this._capturedPointers.delete(id); }

  getBoundingClientRect() { return { ...this._rect }; }

  setRect(rect) {
    this._rect = { left: 0, top: 0, width: 0, height: 0, ...rect };
    this.clientWidth = this._rect.width;
    this.clientHeight = this._rect.height;
  }

  getContext() { return null; }

  allDescendants(out = []) {
    for (const child of this.children) {
      out.push(child);
      if (typeof child.allDescendants === 'function') child.allDescendants(out);
    }
    return out;
  }

  querySelector(selector) {
    const descendants = this.allDescendants();
    if (String(selector).startsWith('.')) {
      const cls = String(selector).slice(1);
      return descendants.find((el) => el.classList?.contains(cls)) || null;
    }
    if (String(selector).startsWith('[data-')) {
      const match = /^\[([\w-]+)(?:="([^"]*)")?\]$/.exec(String(selector));
      if (match) {
        return descendants.find((el) => {
          if (!el.hasAttribute(match[1])) return false;
          return match[2] === undefined || el.getAttribute(match[1]) === match[2];
        }) || null;
      }
    }
    const idMatch = /^#([\w-]+)$/.exec(String(selector));
    if (idMatch) return descendants.find((el) => el.id === idMatch[1]) || null;
    return null;
  }
}

class FakeCanvas extends FakeElement {
  constructor(doc) {
    super(doc, 'canvas');
    this.width = 300;
    this.height = 150;
    this._ctx = null;
  }

  getContext(kind) {
    if (kind !== '2d') return null;
    if (this.ownerDocument._noContext) return null;
    if (!this._ctx) this._ctx = new FakeCtx();
    return this._ctx;
  }
}

class FakeDocument {
  constructor(win) {
    this.defaultView = win;
    this.head = new FakeElement(this, 'head');
    this.body = new FakeElement(this, 'body');
    this.documentElement = new FakeElement(this, 'html');
    this.documentElement.appendChild(this.head);
    this.documentElement.appendChild(this.body);
    this.activeElement = null;
    this._noContext = false;
    attachEventApi(this);
  }

  createElement(tag) {
    const name = String(tag).toLowerCase();
    if (name === 'canvas') return new FakeCanvas(this);
    return new FakeElement(this, name);
  }

  getElementById(id) {
    for (const el of this.documentElement.allDescendants()) {
      if (el.id === id) return el;
    }
    return null;
  }

  querySelector(selector) {
    return this.documentElement.querySelector(selector);
  }
}

class FakeWindow {
  constructor() {
    this.devicePixelRatio = 1;
    this._reducedMotion = false;
    this.matchMedia = (query) => ({
      matches: this._reducedMotion && String(query).includes('prefers-reduced-motion'),
      media: String(query),
      addEventListener() {},
      removeEventListener() {},
    });
    attachEventApi(this);
  }
}

function makeRafScheduler() {
  let nextId = 1;
  const pending = new Map();
  return {
    requestAnimationFrame(cb) {
      const id = nextId;
      nextId += 1;
      pending.set(id, cb);
      return id;
    },
    cancelAnimationFrame(id) { pending.delete(id); },
    flush(timestamp) {
      const entries = [...pending.entries()];
      pending.clear();
      for (const [, cb] of entries) cb(timestamp);
      return entries.length;
    },
    get pendingCount() { return pending.size; },
  };
}

function setupEnv(mountOptions = {}, envOptions = {}) {
  const win = new FakeWindow();
  if (envOptions.IntersectionObserver) win.IntersectionObserver = envOptions.IntersectionObserver;
  win._reducedMotion = Boolean(envOptions.reducedMotion);
  if (envOptions.dpr !== undefined) win.devicePixelRatio = envOptions.dpr;
  if (envOptions.scheduler) {
    win.requestAnimationFrame = envOptions.scheduler.requestAnimationFrame;
    win.cancelAnimationFrame = envOptions.scheduler.cancelAnimationFrame;
  }
  if (envOptions.fetch) win.fetch = envOptions.fetch;
  const doc = new FakeDocument(win);
  doc._noContext = Boolean(envOptions.noContext);
  const container = doc.createElement('div');
  container.setAttribute('id', 'arcade');
  container.setRect({ left: 0, top: 0, width: 1200, height: 800 });
  doc.body.appendChild(container);
  const controller = mountBloodXrArcade(container, {
    window: win,
    autoStart: false,
    ...mountOptions,
  });
  if (controller && controller.canvas) {
    controller.canvas.setRect({ left: 100, top: 50, width: 960, height: 540 });
  }
  return {
    win,
    doc,
    container,
    controller,
    canvas: controller?.canvas || null,
    ctx: controller?.ctx || null,
  };
}

function click(el, extra = {}) {
  assert.ok(el, 'clickable element exists');
  return el.dispatchEvent({ type: 'click', ...extra });
}

function makeStyleMockDoc() {
  const nodes = [];
  return {
    head: {
      appendChild(el) {
        nodes.push(el);
        el.parentNode = this;
        return el;
      },
    },
    createElement(tag) {
      return {
        tagName: String(tag).toUpperCase(),
        id: '',
        textContent: '',
        setAttribute(key, value) { this[key] = value; },
      };
    },
    getElementById(id) {
      return nodes.find((el) => el.id === id) || null;
    },
    _nodes: nodes,
  };
}

const VALID_WASM = new Uint8Array([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);

function mockResponse(buffer, options = {}) {
  const bytes = buffer instanceof Uint8Array
    ? buffer
    : (buffer instanceof ArrayBuffer ? new Uint8Array(buffer) : new Uint8Array(0));
  return {
    ok: options.ok ?? true,
    status: options.status ?? 200,
    async arrayBuffer() {
      return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
    },
  };
}

/* ══════════════════════════════════════════════════════════════════════════
   1. File, syntax, purity & exports
   ══════════════════════════════════════════════════════════════════════════ */

test('bloodxr-arcade.js exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/bloodxr-arcade.js exists');
  assert.ok(statSync(JS_PATH).size > 32000, 'module is substantial');
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || result.stdout || 'syntax check failed');
});

test('module is standalone, zero-dependency and pure at import time', () => {
  assert.doesNotMatch(source, /^\s*import\s/m, 'no dependencies imported');
  assert.doesNotMatch(source, /^document\.|^window\./m, 'no top-level DOM access');
  assert.doesNotMatch(source, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.equal(typeof globalThis.document, 'undefined');
});

test('module contains the required spec markers and strings', () => {
  assert.match(source, /Blood 0\.0\.28/);
  assert.match(source, /bxr\.abi v1/);
  assert.match(source, /0 allocs/);
  assert.match(source, /120 Hz/);
  assert.match(source, /Boot Native Blood XR WASM/);
  assert.match(source, /Launch in Simulator/);
  assert.match(source, /Probe Native WASM/);
  assert.match(source, /prefers-reduced-motion: reduce/);
  assert.match(source, /globalCompositeOperation = 'lighter'/);
  assert.match(source, /projectWorldPreviewFrame/);
  assert.match(source, /validateWasmHeader/);
  assert.match(source, /filterArcadeWorlds/);
  assert.match(source, /boot to probe/);
  assert.match(source, /12-World Preview Stage/);
  assert.match(source, /Twelve compiled Blood 0\.0\.28 WASM worlds/);
  assert.doesNotMatch(source, /9-World|9 worlds|Nine compiled/i);
});

test('module exports the required helpers, catalogs and mount function', () => {
  assert.equal(typeof mountBloodXrArcade, 'function');
  assert.equal(mountBloodXrArcadeDefault, mountBloodXrArcade);
  assert.equal(typeof filterArcadeWorlds, 'function');
  assert.equal(typeof validateWasmHeader, 'function');
  assert.equal(typeof projectWorldPreviewFrame, 'function');
  assert.equal(typeof ensureBloodXrArcadeStyles, 'function');
  assert.equal(typeof resolveArcadeWorld, 'function');
  assert.equal(typeof normalizeArcadeCategory, 'function');
  assert.equal(typeof normalizeSearchText, 'function');
  assert.equal(typeof normalizePointer, 'function');
  assert.equal(typeof inspectWasmHeader, 'function');
  assert.equal(typeof toUint8Array, 'function');
  assert.equal(typeof formatWasmBytes, 'function');
  assert.equal(typeof formatWasmProbeStatus, 'function');
  assert.match(source, /export function filterArcadeWorlds\s*\(/);
  assert.match(source, /export function validateWasmHeader\s*\(/);
  assert.match(source, /export function projectWorldPreviewFrame\s*\(/);
  assert.match(source, /export function mountBloodXrArcade\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.ok(Array.isArray(BLOODXR_ARCADE_WORLDS));
  assert.ok(Array.isArray(ARCADE_CATEGORIES));
});

test('public constants match the Blood 0.0.28 / XREAL Aura spec', () => {
  assert.equal(DEVICE_NAME, 'XREAL Aura');
  assert.equal(BLOODXR_COMPILER, 'Blood 0.0.28');
  assert.equal(BLOODXR_ABI, 'bxr.abi v1');
  assert.equal(BLOODXR_ALLOCS_PER_FRAME, 0);
  assert.deepEqual([...WASM_MAGIC], [0x00, 0x61, 0x73, 0x6d]);
  assert.equal(WASM_VERSION, 1);
  assert.deepEqual({ ...PREVIEW_VIEWBOX }, { width: 960, height: 540 });
  assert.equal(BLOODXR_ARCADE_STYLE_ID, 'bloodxr-arcade-styles');
  assert.ok(Object.isFrozen(PREVIEW_VIEWBOX));
});

/* ══════════════════════════════════════════════════════════════════════════
   2. Catalog: the 12 compiled Blood 0.0.28 WASM worlds
   ══════════════════════════════════════════════════════════════════════════ */

test('BLOODXR_ARCADE_WORLDS exposes exactly the 12 required worlds in order', () => {
  assert.ok(Object.isFrozen(BLOODXR_ARCADE_WORLDS));
  assert.equal(BLOODXR_ARCADE_WORLDS.length, 12);
  assert.deepEqual([...BLOODXR_ARCADE_WORLD_IDS], EXPECTED_WORLD_IDS);
  assert.deepEqual(BLOODXR_ARCADE_WORLDS.map((world) => world.id), EXPECTED_WORLD_IDS);
  assert.deepEqual(Object.keys(BLOODXR_ARCADE_WORLD_BY_ID), EXPECTED_WORLD_IDS);
  for (const world of BLOODXR_ARCADE_WORLDS) {
    assert.ok(Object.isFrozen(world), `${world.id} is frozen`);
    assert.equal(BLOODXR_ARCADE_WORLD_BY_ID[world.id], world);
  }
});

test('every world exposes its exact ./xr/<file>.wasm path and wasm metadata', () => {
  for (const world of BLOODXR_ARCADE_WORLDS) {
    assert.equal(world.wasmFile, `${world.id}.wasm`);
    assert.equal(world.wasmPath, `./xr/${world.id}.wasm`);
    assert.match(world.wasmPath, /^\.\/xr\/[a-z0-9-]+\.wasm$/);
    assert.equal(world.compiler, 'Blood 0.0.28');
    assert.equal(world.abi, 'bxr.abi v1');
    assert.equal(world.allocs, 0);
  }
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['blood-aura'].wasmPath, './xr/blood-aura.wasm');
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-cyberdeck'].wasmPath, './xr/aura-cyberdeck.wasm');
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-earth'].wasmPath, './xr/aura-earth.wasm');
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-synth'].wasmPath, './xr/aura-synth.wasm');
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-studio3d'].wasmPath, './xr/aura-studio3d.wasm');
});

test('every world targets 120 Hz or 90 Hz with the expected rate mix', () => {
  const valid = new Set([120, 90]);
  for (const world of BLOODXR_ARCADE_WORLDS) {
    assert.ok(valid.has(world.targetHz), `${world.id} targetHz ${world.targetHz}`);
  }
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['blood-aura'].targetHz, 120);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-pulse'].targetHz, 120);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-cinema'].targetHz, 90);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-zen'].targetHz, 90);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-solar'].targetHz, 120);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-beats'].targetHz, 120);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-whiteboard'].targetHz, 120);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-tabletop'].targetHz, 90);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-cyberdeck'].targetHz, 120);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-earth'].targetHz, 90);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-synth'].targetHz, 120);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-studio3d'].targetHz, 120);
  assert.equal(BLOODXR_ARCADE_WORLDS.filter((w) => w.targetHz === 120).length, 8);
  assert.equal(BLOODXR_ARCADE_WORLDS.filter((w) => w.targetHz === 90).length, 4);
});

test('every world carries one of the twelve exact categories', () => {
  const expectedCategories = ['OS Stage', 'Arcade', 'Cinema', 'Meditation', 'Education', 'Music', 'Creative', 'Tabletop', 'Telemetry', 'Education', 'Music', 'Creative'];
  assert.deepEqual(BLOODXR_ARCADE_WORLDS.map((world) => world.category), expectedCategories);
  for (const world of BLOODXR_ARCADE_WORLDS) {
    assert.equal(typeof world.category, 'string');
    assert.ok(world.category.length > 0);
  }
});

test('every world carries a hex accent, dimming preset, gesture and bespoke preview', () => {
  const presets = new Set();
  for (const world of BLOODXR_ARCADE_WORLDS) {
    assert.match(world.accent, /^#[0-9a-f]{6}$/i, `${world.id} accent`);
    assert.match(world.accent2, /^#[0-9a-f]{6}$/i, `${world.id} accent2`);
    assert.ok(Number.isInteger(world.dimming) && world.dimming >= 0 && world.dimming <= 5, `${world.id} dimming`);
    assert.equal(world.dimmingPreset.level, world.dimming);
    assert.ok(world.dimmingPreset.label && world.dimmingLabel);
    assert.equal(typeof world.gesture, 'string');
    assert.ok(world.gesture.length > 30, `${world.id} gesture instructions`);
    assert.ok(Array.isArray(world.gestures) && world.gestures.length >= 2, `${world.id} gesture steps`);
    assert.ok(world.gestures.every((step) => typeof step === 'string' && step.length > 8));
    assert.equal(world.instruction, world.gesture);
    assert.ok(world.preview && typeof world.preview === 'object');
    assert.equal(world.preview.preset, world.previewPreset);
    assert.equal(PREVIEW_PRESETS[world.id], world.previewPreset);
    assert.ok(!presets.has(world.previewPreset), `${world.id} preview preset is bespoke`);
    presets.add(world.previewPreset);
    assert.ok(world.tagline && world.description);
    assert.ok(world.keywords.length > 0);
    assert.ok(world.glyph.length >= 2);
    assert.ok(world.preview.count > 0);
  }
  assert.equal(presets.size, 12);
});

test('world dimming presets match the scene modes', () => {
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['blood-aura'].dimming, 2);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-pulse'].dimming, 4);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-cinema'].dimming, 5);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-zen'].dimming, 1);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-cyberdeck'].dimming, 4);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-earth'].dimming, 2);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-synth'].dimming, 3);
  assert.equal(BLOODXR_ARCADE_WORLD_BY_ID['aura-studio3d'].dimming, 2);
  assert.match(BLOODXR_ARCADE_WORLD_BY_ID['aura-cinema'].dimmingLabel, /IMAX Cinema/);
  assert.match(BLOODXR_ARCADE_WORLD_BY_ID['aura-earth'].dimmingLabel, /Focus Pod/);
  assert.match(BLOODXR_ARCADE_WORLD_BY_ID['aura-synth'].dimmingLabel, /Focus Pod/);
  assert.match(BLOODXR_ARCADE_WORLD_BY_ID['aura-studio3d'].dimmingLabel, /Spatial Sandbox/);
});

test('resolveArcadeWorld handles ids, case, paths, titles and objects', () => {
  assert.equal(resolveArcadeWorld('blood-aura'), BLOODXR_ARCADE_WORLD_BY_ID['blood-aura']);
  assert.equal(resolveArcadeWorld('AURA-ZEN'), BLOODXR_ARCADE_WORLD_BY_ID['aura-zen']);
  assert.equal(resolveArcadeWorld('aura-solar.wasm'), BLOODXR_ARCADE_WORLD_BY_ID['aura-solar']);
  assert.equal(resolveArcadeWorld('./xr/aura-whiteboard.wasm'), BLOODXR_ARCADE_WORLD_BY_ID['aura-whiteboard']);
  assert.equal(resolveArcadeWorld('xr/aura-beats.wasm'), BLOODXR_ARCADE_WORLD_BY_ID['aura-beats']);
  assert.equal(resolveArcadeWorld('Aura Tabletop'), BLOODXR_ARCADE_WORLD_BY_ID['aura-tabletop']);
  assert.equal(resolveArcadeWorld(BLOODXR_ARCADE_WORLD_BY_ID['aura-cinema']), BLOODXR_ARCADE_WORLD_BY_ID['aura-cinema']);
  assert.equal(resolveArcadeWorld({ id: 'aura-solar' }), BLOODXR_ARCADE_WORLD_BY_ID['aura-solar']);
  assert.equal(resolveArcadeWorld('aura-earth'), BLOODXR_ARCADE_WORLD_BY_ID['aura-earth']);
  assert.equal(resolveArcadeWorld('AURA-SYNTH'), BLOODXR_ARCADE_WORLD_BY_ID['aura-synth']);
  assert.equal(resolveArcadeWorld('./xr/aura-studio3d.wasm'), BLOODXR_ARCADE_WORLD_BY_ID['aura-studio3d']);
  assert.equal(resolveArcadeWorld('Aura Earth'), BLOODXR_ARCADE_WORLD_BY_ID['aura-earth']);
  assert.equal(resolveArcadeWorld('Aura Studio 3D'), BLOODXR_ARCADE_WORLD_BY_ID['aura-studio3d']);
  assert.equal(resolveArcadeWorld({ id: 'aura-synth' }), BLOODXR_ARCADE_WORLD_BY_ID['aura-synth']);
  assert.equal(resolveArcadeWorld(''), null);
  assert.equal(resolveArcadeWorld('unknown-world'), null);
  assert.equal(resolveArcadeWorld({ id: 'nope' }), null);
  assert.equal(resolveArcadeWorld(null), null);
  assert.equal(resolveArcadeWorld(undefined), null);
});

/* ══════════════════════════════════════════════════════════════════════════
   3. Categories, filtering & search
   ══════════════════════════════════════════════════════════════════════════ */

test('ARCADE_CATEGORIES exposes the six filter ids and labels', () => {
  assert.ok(Object.isFrozen(ARCADE_CATEGORIES));
  assert.deepEqual([...ARCADE_CATEGORY_IDS], EXPECTED_CATEGORIES);
  assert.deepEqual(ARCADE_CATEGORIES.map((category) => category.id), EXPECTED_CATEGORIES);
  assert.equal(ARCADE_CATEGORIES.length, 6);
  for (const category of ARCADE_CATEGORIES) {
    assert.ok(Object.isFrozen(category));
    assert.ok(category.label.length > 0);
  }
  assert.deepEqual(ARCADE_CATEGORIES.map((category) => category.label), ['All Worlds', 'Gaming', 'Cinema', 'Creative', 'Productivity', 'Relax']);
});

test('normalizeArcadeCategory handles ids, labels, aliases and unknown values', () => {
  assert.equal(normalizeArcadeCategory('gaming'), 'gaming');
  assert.equal(normalizeArcadeCategory('CINEMA'), 'cinema');
  assert.equal(normalizeArcadeCategory('All Worlds'), 'all');
  assert.equal(normalizeArcadeCategory(''), 'all');
  assert.equal(normalizeArcadeCategory(null), 'all');
  assert.equal(normalizeArcadeCategory(undefined), 'all');
  assert.equal(normalizeArcadeCategory('movies'), 'cinema');
  assert.equal(normalizeArcadeCategory('games'), 'gaming');
  assert.equal(normalizeArcadeCategory('zen'), 'relax');
  assert.equal(normalizeArcadeCategory('OS Stage'), null);
  assert.equal(normalizeArcadeCategory('Telemetry'), null);
  assert.equal(normalizeArcadeCategory('bogus'), null);
});

test('normalizeSearchText lowercases, strips accents and punctuation', () => {
  assert.equal(normalizeSearchText('  Aura-Cinema  '), 'aura cinema');
  assert.equal(normalizeSearchText('Café  120Hz!'), 'cafe 120hz');
  assert.equal(normalizeSearchText(null), '');
  assert.equal(normalizeSearchText(undefined), '');
});

test('filterArcadeWorlds returns all 12 worlds by default', () => {
  const all = filterArcadeWorlds();
  assert.equal(all.length, 12);
  assert.deepEqual(all.map((world) => world.id), EXPECTED_WORLD_IDS);
  assert.notEqual(all, BLOODXR_ARCADE_WORLDS, 'returns a new array');
  assert.equal(filterArcadeWorlds('all', '').length, 12);
  assert.equal(filterArcadeWorlds({}).length, 12);
});

test('filterArcadeWorlds filters each category deterministically', () => {
  assert.deepEqual(filterArcadeWorlds('gaming').map((w) => w.id), ['aura-pulse', 'aura-tabletop']);
  assert.deepEqual(filterArcadeWorlds('cinema').map((w) => w.id), ['aura-cinema']);
  assert.deepEqual(filterArcadeWorlds('creative').map((w) => w.id), ['aura-beats', 'aura-whiteboard', 'aura-synth', 'aura-studio3d']);
  assert.deepEqual(filterArcadeWorlds('productivity').map((w) => w.id), ['blood-aura', 'aura-solar', 'aura-cyberdeck', 'aura-earth']);
  assert.deepEqual(filterArcadeWorlds('relax').map((w) => w.id), ['aura-zen']);
  assert.equal(filterArcadeWorlds('gaming').length + filterArcadeWorlds('cinema').length + filterArcadeWorlds('creative').length + filterArcadeWorlds('productivity').length + filterArcadeWorlds('relax').length, 12);
});

test('filterArcadeWorlds returns [] for unknown categories and accepts labels/aliases', () => {
  assert.deepEqual(filterArcadeWorlds('bogus'), []);
  assert.deepEqual(filterArcadeWorlds('Cinema').map((w) => w.id), ['aura-cinema']);
  assert.deepEqual(filterArcadeWorlds('Gaming').map((w) => w.id), ['aura-pulse', 'aura-tabletop']);
  assert.deepEqual(filterArcadeWorlds('games').map((w) => w.id), ['aura-pulse', 'aura-tabletop']);
  assert.deepEqual(filterArcadeWorlds('Education').map((w) => w.id), ['blood-aura', 'aura-solar', 'aura-cyberdeck', 'aura-earth']);
  assert.deepEqual(filterArcadeWorlds('work').map((w) => w.id), ['blood-aura', 'aura-solar', 'aura-cyberdeck', 'aura-earth']);
  assert.deepEqual(filterArcadeWorlds('Music').map((w) => w.id), ['aura-beats', 'aura-whiteboard', 'aura-synth', 'aura-studio3d']);
  assert.deepEqual(filterArcadeWorlds('Creative').map((w) => w.id), ['aura-beats', 'aura-whiteboard', 'aura-synth', 'aura-studio3d']);
});

test('filterArcadeWorlds searches ids, titles, gestures, presets and keywords', () => {
  assert.deepEqual(filterArcadeWorlds('all', 'zen').map((w) => w.id), ['aura-zen']);
  assert.deepEqual(filterArcadeWorlds('all', 'SOLAR').map((w) => w.id), ['aura-solar']);
  assert.deepEqual(filterArcadeWorlds('all', 'koi').map((w) => w.id), ['aura-zen']);
  assert.deepEqual(filterArcadeWorlds('all', 'imax').map((w) => w.id), ['aura-cinema']);
  assert.deepEqual(filterArcadeWorlds('all', 'tabletop').map((w) => w.id), ['aura-tabletop']);
  assert.deepEqual(filterArcadeWorlds('all', 'trajectory-nope'), []);
  assert.deepEqual(filterArcadeWorlds('all', 'neon orbs').map((w) => w.id), ['aura-pulse']);
  assert.deepEqual(filterArcadeWorlds('all', 'glasses').map((w) => w.id), []);
  assert.deepEqual(filterArcadeWorlds('all', 'globe').map((w) => w.id), ['aura-earth']);
  assert.deepEqual(filterArcadeWorlds('all', 'aurora').map((w) => w.id), ['aura-earth']);
  assert.deepEqual(filterArcadeWorlds('all', 'modular').map((w) => w.id), ['aura-synth']);
  assert.deepEqual(filterArcadeWorlds('all', 'oscilloscope').map((w) => w.id), ['aura-synth']);
  assert.deepEqual(filterArcadeWorlds('all', 'voxel').map((w) => w.id), ['aura-studio3d']);
  assert.deepEqual(filterArcadeWorlds('all', 'symmetry').map((w) => w.id), ['aura-studio3d']);
  assert.ok(filterArcadeWorlds('all', 'pinch').length >= 10, 'pinch appears in most gesture instructions');
  assert.deepEqual(filterArcadeWorlds('all', '   ').length, 12);
});

test('filterArcadeWorlds composes category and search deterministically', () => {
  assert.deepEqual(filterArcadeWorlds('gaming', 'dice').map((w) => w.id), ['aura-tabletop']);
  assert.deepEqual(filterArcadeWorlds('gaming', 'zen'), []);
  assert.deepEqual(filterArcadeWorlds('productivity', 'solar').map((w) => w.id), ['aura-solar']);
  assert.deepEqual(filterArcadeWorlds('productivity', 'earth').map((w) => w.id), ['aura-earth']);
  assert.deepEqual(filterArcadeWorlds('creative', 'pads').map((w) => w.id), ['aura-beats']);
  assert.deepEqual(filterArcadeWorlds('creative', 'modular').map((w) => w.id), ['aura-synth']);
  assert.deepEqual(filterArcadeWorlds('creative', 'voxel').map((w) => w.id), ['aura-studio3d']);
  assert.deepEqual(filterArcadeWorlds('cinema', 'cinema').map((w) => w.id), ['aura-cinema']);
  assert.deepEqual(filterArcadeWorlds({ category: 'relax', query: 'moon' }).map((w) => w.id), ['aura-zen']);
  assert.deepEqual(filterArcadeWorlds({ category: 'relax', search: 'pads' }), []);
  assert.deepEqual(filterArcadeWorlds('all', 'cyberdeck').map((w) => w.id), ['aura-cyberdeck']);
});

/* ══════════════════════════════════════════════════════════════════════════
   4. WASM header validation
   ══════════════════════════════════════════════════════════════════════════ */

test('validateWasmHeader accepts a valid \\0asm v1 header', () => {
  assert.equal(validateWasmHeader(VALID_WASM), true);
  assert.equal(validateWasmHeader(VALID_WASM.buffer), true);
  assert.equal(validateWasmHeader(VALID_WASM, true), true);
});

test('validateWasmHeader accepts real compiled site/xr WASM binaries', () => {
  const built = ['blood-aura', 'aura-pulse', 'aura-cinema', 'aura-earth', 'aura-synth', 'aura-studio3d'].filter((name) => existsSync(join(ROOT, 'site', 'xr', `${name}.wasm`)));
  assert.equal(built.length, 6, 'all six checked wasm binaries exist');
  for (const name of built) {
    const bytes = readFileSync(join(ROOT, 'site', 'xr', `${name}.wasm`));
    assert.equal(validateWasmHeader(bytes), true, `${name}.wasm header valid`);
    const info = inspectWasmHeader(bytes);
    assert.equal(info.ok, true);
    assert.equal(info.magicOk, true);
    assert.equal(info.versionOk, true);
    assert.equal(info.version, 1);
    assert.equal(info.byteLength, bytes.byteLength);
  }
});

test('all 12 compiled site/xr/<world>.wasm binaries exist with valid headers and manifest sizes', () => {
  const { wasmWorlds } = JSON.parse(readFileSync(join(ROOT, 'site/assets/site-stats.json'), 'utf8'));
  for (const world of BLOODXR_ARCADE_WORLDS) {
    const wasmPath = join(ROOT, 'site', 'xr', `${world.id}.wasm`);
    assert.ok(existsSync(wasmPath), `site/xr/${world.id}.wasm exists`);
    const bytes = readFileSync(wasmPath);
    assert.ok(bytes.length > 1000, `${world.id}.wasm is substantial`);
    assert.equal(validateWasmHeader(bytes), true, `${world.id}.wasm header valid`);
    const info = inspectWasmHeader(bytes);
    assert.equal(info.byteLength, bytes.byteLength);
    const binary = wasmWorlds.find(w => w.id === world.id);
    assert.equal(bytes.byteLength, binary.rawBytes);
    assert.equal(formatWasmBytes(bytes.byteLength), `${(binary.rawBytes / 1000).toFixed(1)} KB`);
  }
});

test('validateWasmHeader rejects bad magic, bad version and truncated headers', () => {
  assert.equal(validateWasmHeader(new Uint8Array([0x01, 0x61, 0x73, 0x6d, 1, 0, 0, 0])), false, 'bad magic');
  assert.equal(validateWasmHeader(new Uint8Array([0x00, 0x61, 0x73, 0x6d, 2, 0, 0, 0])), false, 'version 2');
  assert.equal(validateWasmHeader(new Uint8Array([0x00, 0x61, 0x73, 0x6d, 1, 0, 0, 1])), false, 'big-endian version');
  assert.equal(validateWasmHeader(new Uint8Array([0x00, 0x61, 0x73, 0x6d, 1, 0, 0])), false, '7-byte header');
  assert.equal(validateWasmHeader(new Uint8Array(0)), false, 'empty');
  assert.equal(validateWasmHeader(new TextEncoder().encode('wasm')), false, 'ascii "wasm"');
});

test('validateWasmHeader rejects non-binary inputs safely', () => {
  assert.equal(validateWasmHeader(null), false);
  assert.equal(validateWasmHeader(undefined), false);
  assert.equal(validateWasmHeader('wasm'), false);
  assert.equal(validateWasmHeader(123), false);
  assert.equal(validateWasmHeader({}), false);
  assert.equal(validateWasmHeader([0, 97, 115, 109, 1, 0, 0, 0]), true, 'accepts plain byte arrays');
  assert.equal(validateWasmHeader([0, 97, 115, 109, 1, 0, 0, 999]), false, 'rejects out-of-range byte arrays');
});

test('toUint8Array and inspectWasmHeader report detailed reasons', () => {
  const bytes = new Uint8Array([0x00, 0x61, 0x73, 0x6d, 1, 0, 0, 0, 9, 9]);
  const view = new DataView(bytes.buffer, 2, 8);
  assert.equal(toUint8Array(view).byteLength, 8);
  assert.equal(toUint8Array(null), null);
  assert.equal(toUint8Array('nope'), null);
  const badMagic = inspectWasmHeader(new Uint8Array([0x01, 0x61, 0x73, 0x6d, 1, 0, 0, 0]));
  assert.equal(badMagic.ok, false);
  assert.equal(badMagic.reason, 'bad-magic');
  const tooShort = inspectWasmHeader(new Uint8Array([0, 97, 115]));
  assert.equal(tooShort.reason, 'too-short');
  const badVersion = inspectWasmHeader(new Uint8Array([0, 97, 115, 109, 3, 0, 0, 0]));
  assert.equal(badVersion.reason, 'unsupported-version');
  assert.equal(badVersion.version, 3);
  const ok = inspectWasmHeader(bytes);
  assert.equal(ok.ok, true);
  assert.equal(ok.reason, 'ok');
  assert.equal(ok.magic, '\\0asm');
  assert.equal(ok.byteLength, 10);
  const notBinary = inspectWasmHeader('x');
  assert.equal(notBinary.reason, 'not-binary');
});

test('formatWasmBytes and formatWasmProbeStatus produce readable strings', () => {
  assert.equal(formatWasmBytes(512), '512 B');
  assert.equal(formatWasmBytes(1000), '1.0 KB');
  assert.equal(formatWasmBytes(265698), '265.7 KB');
  assert.equal(formatWasmBytes(1024 * 1024 * 2), '2.10 MB');
  assert.equal(formatWasmBytes(-10), '0 B');
  assert.match(formatWasmProbeStatus(null), /idle/i);
  assert.match(formatWasmProbeStatus({ loading: true, url: './xr/a.wasm' }), /Probing/);
  assert.match(formatWasmProbeStatus({ ok: true, bytes: 2048, exports: [{}, {}], url: './xr/a.wasm' }), /Native WASM verified · 2\.0 KB · \\0asm v1 · 2 exports/);
  assert.match(formatWasmProbeStatus({ ok: false, error: 'http-404', url: './xr/a.wasm' }), /Probe failed — http-404/);
});

/* ══════════════════════════════════════════════════════════════════════════
   5. Pure 3D → 2D preview projection (all 12 bespoke presets)
   ══════════════════════════════════════════════════════════════════════════ */

const frameByKind = (frame, kind) => frame.primitives.filter((prim) => prim.kind === kind);

test('projectWorldPreviewFrame returns a deterministic, additive frame for every world', () => {
  for (const world of BLOODXR_ARCADE_WORLDS) {
    const a = projectWorldPreviewFrame(world.id, 1.25, { x: 0.4, y: 0.6 });
    const b = projectWorldPreviewFrame(world.id, 1.25, { x: 0.4, y: 0.6 });
    assert.ok(a, `${world.id} frame exists`);
    assert.deepEqual(a, b, `${world.id} deterministic`);
    assert.equal(a.worldId, world.id);
    assert.equal(a.preset, world.previewPreset);
    assert.equal(a.additive, true);
    assert.deepEqual({ ...a.viewBox }, { width: 960, height: 540 });
    assert.equal(a.primitives.length, a.stats.primitiveCount);
    assert.deepEqual({ ...a.stats.byKind }, Object.fromEntries(
      Object.entries(a.primitives.reduce((acc, prim) => {
        acc[prim.kind] = (acc[prim.kind] || 0) + 1;
        return acc;
      }, {})),
    ));
    assert.equal(a.interaction.impulse, 0);
    assert.equal(a.interaction.active, false);
    approx(a.stats.totalGlow, a.primitives.reduce((sum, prim) => sum + prim.glow, 0), 0.02);
  }
});

test('preview frames are finite, additive, depth-sorted and ordered', () => {
  for (const world of BLOODXR_ARCADE_WORLDS) {
    const frame = projectWorldPreviewFrame(world.id, 2.4, { x: 0.7, y: 0.3 });
    let prevZ = Infinity;
    frame.primitives.forEach((prim, index) => {
      assert.equal(prim.order, index, `${world.id} order`);
      assert.equal(prim.additive, true, `${world.id} ${prim.id} additive`);
      assert.ok(prim.z <= prevZ + 1e-9, `${world.id} sorted by z`);
      prevZ = prim.z;
      assert.match(prim.color, /^#[0-9a-f]{6}$/i, `${world.id} ${prim.id} color`);
      for (const key of ['x', 'y', 'z', 'depth', 'scale', 'radius', 'width', 'height', 'rotation', 'glow', 'intensity', 'opacity']) {
        assert.ok(Number.isFinite(prim[key]), `${world.id} ${prim.id}.${key} is finite`);
      }
      assert.ok(prim.depth >= 0 && prim.depth <= 1, `${world.id} depth range`);
      assert.ok(prim.opacity >= 0 && prim.opacity <= 1, `${world.id} opacity range`);
      assert.ok(prim.intensity >= 0 && prim.intensity <= 2.2, `${world.id} intensity range`);
    });
    for (const key of ['yaw', 'pitch', 'distance', 'fov', 'pointerX', 'pointerY']) {
      assert.ok(Number.isFinite(frame.camera[key]), `${world.id} camera.${key}`);
    }
  }
});

test('preview time drives animation for every world', () => {
  for (const world of BLOODXR_ARCADE_WORLDS) {
    const a = projectWorldPreviewFrame(world.id, 0, { x: 0.5, y: 0.5 });
    const b = projectWorldPreviewFrame(world.id, 1.7, { x: 0.5, y: 0.5 });
    assert.notEqual(JSON.stringify(a.primitives), JSON.stringify(b.primitives), `${world.id} animates with time`);
    assert.equal(b.time, 1.7);
  }
});

test('preview pointer orbits the camera and moves projected primitives', () => {
  const left = projectWorldPreviewFrame('aura-solar', 1, { x: 0.1, y: 0.2 });
  const right = projectWorldPreviewFrame('aura-solar', 1, { x: 0.9, y: 0.8 });
  assert.ok(left.camera.yaw < right.camera.yaw);
  assert.ok(left.camera.pitch > right.camera.pitch);
  assert.notEqual(JSON.stringify(left.primitives), JSON.stringify(right.primitives));
  assert.ok(left.stats.primitiveCount === right.stats.primitiveCount);
});

test('normalizePointer handles objects, arrays, numbers, defaults and clamps', () => {
  assert.deepEqual(normalizePointer(null), { x: 0.5, y: 0.5 });
  assert.deepEqual(normalizePointer(undefined), { x: 0.5, y: 0.5 });
  assert.deepEqual(normalizePointer({ x: 0.25, y: 0.75 }), { x: 0.25, y: 0.75 });
  assert.deepEqual(normalizePointer([0.2, 0.8]), { x: 0.2, y: 0.8 });
  assert.deepEqual(normalizePointer(0.4), { x: 0.4, y: 0.5 });
  assert.deepEqual(normalizePointer({ x: -1, y: 2 }), { x: 0, y: 1 });
  assert.deepEqual(normalizePointer({ x: 'bad', y: 0.3 }), { x: 0.5, y: 0.3 });
});

test('stage preset draws 5 panels, 5 pedestals, voice orb, horizon ring and motes', () => {
  const frame = projectWorldPreviewFrame('blood-aura', 1.2, { x: 0.5, y: 0.5 });
  const panels = frameByKind(frame, 'panel');
  const pedestals = frameByKind(frame, 'pedestal');
  assert.equal(panels.length, 5);
  assert.deepEqual(panels.map((p) => p.socket).sort((a, b) => a - b), [0, 1, 2, 3, 4]);
  assert.equal(pedestals.length, 5);
  assert.equal(frameByKind(frame, 'ring').length, 1);
  assert.equal(frameByKind(frame, 'mote').length, 10);
  const orbs = frameByKind(frame, 'orb');
  assert.equal(orbs.length, 1);
  assert.equal(orbs[0].role, 'voice-orb');
  assert.equal(pedestals.filter((p) => p.active).length, 1);
});

test('pulse preset draws 12 orbiting neon orbs around a core plus orbit rings', () => {
  const frame = projectWorldPreviewFrame('aura-pulse', 0.8, { x: 0.5, y: 0.5 });
  const orbs = frameByKind(frame, 'orb');
  assert.equal(orbs.length, 13);
  assert.equal(orbs.filter((o) => o.role === 'target').length, 12);
  assert.equal(orbs.filter((o) => o.role === 'core').length, 1);
  assert.equal(frameByKind(frame, 'ring').length, 3);
  assert.ok(new Set(orbs.map((o) => o.color)).size >= 4);
  assert.ok(orbs.every((o) => o.radius > 0));
});

test('cinema preset draws a curved screen mesh and three hand sliders', () => {
  const frame = projectWorldPreviewFrame('aura-cinema', 0.5, { x: 0.5, y: 0.5 });
  const screens = frameByKind(frame, 'screen');
  assert.equal(screens.length, 1);
  const screen = screens[0];
  assert.equal(screen.curved, true);
  assert.equal(screen.columns, 9);
  assert.equal(screen.rows, 5);
  assert.ok(screen.curvatureDeg >= 39 && screen.curvatureDeg <= 45);
  assert.equal(screen.mesh.length, 6);
  assert.equal(screen.mesh[0].length, 10);
  assert.ok(screen.mesh.flat().every((point) => Number.isFinite(point.x) && Number.isFinite(point.y)));
  const sliders = frameByKind(frame, 'slider');
  assert.equal(sliders.length, 3);
  assert.deepEqual(sliders.map((s) => s.label).sort(), ['CURVE', 'DIMMING', 'VOLUME']);
  assert.ok(sliders.every((s) => s.value > 0 && s.value <= 1));
  assert.equal(frameByKind(frame, 'mote').length, 8);
});

test('zen preset draws three koi, six ripples, a moon and petals', () => {
  const frame = projectWorldPreviewFrame('aura-zen', 1.4, { x: 0.5, y: 0.5 });
  const koi = frameByKind(frame, 'koi');
  const ripples = frameByKind(frame, 'ripple');
  assert.equal(koi.length, 3);
  assert.deepEqual(koi.map((k) => k.koiIndex).sort((a, b) => a - b), [0, 1, 2]);
  assert.equal(ripples.length, 6);
  assert.ok(ripples.every((r) => r.squash > 0 && r.phase >= 0 && r.phase < 1));
  const moon = frameByKind(frame, 'orb').find((o) => o.role === 'moon');
  assert.ok(moon && moon.label === 'MOON');
  assert.equal(frameByKind(frame, 'petal').length, 5);
});

test('solar preset draws 8 orbiting planets on 8 inclined orbits', () => {
  const frame = projectWorldPreviewFrame('aura-solar', 2.2, { x: 0.5, y: 0.5 });
  const planets = frameByKind(frame, 'planet');
  const orbits = frameByKind(frame, 'orbit');
  assert.equal(planets.length, 8);
  assert.equal(orbits.length, 8);
  const sortedPlanets = [...planets].sort((a, b) => a.planetIndex - b.planetIndex);
  assert.deepEqual(sortedPlanets.map((p) => p.planetIndex), [0, 1, 2, 3, 4, 5, 6, 7]);
  assert.equal(planets.filter((p) => p.ringed).length, 1);
  assert.equal(planets.find((p) => p.ringed).planetIndex, 5);
  const sun = frameByKind(frame, 'sun');
  assert.equal(sun.length, 1);
  assert.equal(sun[0].planetCount, 8);
  assert.equal(frameByKind(frame, 'mote').length, 14);
  assert.deepEqual(sortedPlanets.map((p) => p.orbitRadius), [1.05, 1.45, 1.9, 2.4, 2.95, 3.55, 4.15, 4.8]);
});

test('beats preset draws an 8×4 grid of 32 pulsing pads and a waveform', () => {
  const frame = projectWorldPreviewFrame('aura-beats', 1.1, { x: 0.5, y: 0.5 });
  const pads = frameByKind(frame, 'pad');
  assert.equal(pads.length, 32);
  const cells = new Set(pads.map((p) => `${p.row}:${p.col}`));
  assert.equal(cells.size, 32);
  assert.equal(Math.max(...pads.map((p) => p.row)), 7);
  assert.equal(Math.max(...pads.map((p) => p.col)), 3);
  assert.ok(pads.every((p) => p.padIndex === p.row * 4 + p.col));
  assert.equal(pads.filter((p) => p.active).length, 1);
  assert.ok(new Set(pads.map((p) => p.color)).size === 4);
  const waves = frameByKind(frame, 'wave');
  assert.equal(waves.length, 1);
  assert.equal(waves[0].points.length, 28);
  assert.equal(frameByKind(frame, 'frame').length, 1);
});

test('whiteboard preset draws seven prism ribbons, a canvas frame and notes', () => {
  const frame = projectWorldPreviewFrame('aura-whiteboard', 0.9, { x: 0.5, y: 0.5 });
  const ribbons = frameByKind(frame, 'ribbon');
  assert.equal(ribbons.length, 7);
  for (const ribbon of ribbons) {
    assert.equal(ribbon.points.length, 20);
    assert.ok(ribbon.points.every((pt) => Number.isFinite(pt.x) && Number.isFinite(pt.y)));
    assert.ok(ribbon.thickness >= 5);
  }
  const frames = frameByKind(frame, 'frame');
  assert.equal(frames.length, 1);
  assert.equal(frames[0].corners.length, 4);
  assert.equal(frameByKind(frame, 'note').length, 2);
  assert.equal(frameByKind(frame, 'orb').length, 4);
});

test('tabletop preset draws an 8×8 board of 64 pieces plus two dice', () => {
  const frame = projectWorldPreviewFrame('aura-tabletop', 1.6, { x: 0.5, y: 0.5 });
  const pieces = frameByKind(frame, 'piece');
  assert.equal(pieces.length, 64);
  const cells = new Set(pieces.map((p) => `${p.row}:${p.col}`));
  assert.equal(cells.size, 64);
  assert.equal(Math.max(...pieces.map((p) => p.row)), 7);
  assert.equal(Math.max(...pieces.map((p) => p.col)), 7);
  assert.ok(pieces.every((p) => p.pieceIndex === p.row * 8 + p.col));
  assert.equal(pieces.filter((p) => p.dark).length, 32);
  assert.equal(pieces.filter((p) => p.focused).length, 1);
  assert.ok(pieces.some((p) => p.stack === 2));
  const board = frameByKind(frame, 'board');
  assert.equal(board.length, 1);
  assert.equal(board[0].corners.length, 4);
  const dice = frameByKind(frame, 'die');
  assert.equal(dice.length, 2);
  assert.ok(dice.every((d) => Number.isInteger(d.value) && d.value >= 1 && d.value <= 6));
});

test('cyberdeck preset draws 8 labelled telemetry pillars, grid, core and packets', () => {
  const frame = projectWorldPreviewFrame('aura-cyberdeck', 2.6, { x: 0.5, y: 0.5 });
  const pillars = frameByKind(frame, 'pillar');
  assert.equal(pillars.length, 8);
  assert.deepEqual(pillars.map((p) => p.label).sort(), ['CPU', 'FPS', 'GPU', 'LAT', 'NET', 'NPU', 'PWR', 'TEMP']);
  assert.ok(pillars.every((p) => p.value > 0 && p.value <= 1 && p.heightWorld > 0));
  assert.ok(pillars.every((p) => Number.isInteger(p.pillarIndex)));
  const grid = frameByKind(frame, 'grid');
  assert.equal(grid.length, 1);
  assert.equal(grid[0].lines.length, 18);
  assert.equal(grid[0].gridSize, 9);
  assert.equal(frameByKind(frame, 'packet').length, 8);
  const core = frameByKind(frame, 'orb')[0];
  assert.equal(core.role, 'core');
});

test('earth preset draws a holographic globe, 6 city beacons, orbital arcs and aurora', () => {
  const frame = projectWorldPreviewFrame('aura-earth', 0.75, { x: 0.5, y: 0.5 });
  const globes = frameByKind(frame, 'globe');
  assert.equal(globes.length, 1);
  const globe = globes[0];
  assert.equal(globe.lines.length, 16);
  assert.ok(globe.lines.every((line) => line.length >= 19 && line.every((pt) => Number.isFinite(pt.x) && Number.isFinite(pt.y))));
  assert.equal(globe.land.length, 30);
  assert.ok(globe.land.every((dot) => Number.isFinite(dot.x) && Number.isFinite(dot.y) && dot.r > 0));
  const beacons = frameByKind(frame, 'beacon');
  assert.equal(beacons.length, 6);
  assert.deepEqual(beacons.map((b) => b.cityIndex).sort((a, b) => a - b), [0, 1, 2, 3, 4, 5]);
  assert.deepEqual(beacons.map((b) => b.label).sort(), ['CAIRO', 'LONDON', 'NEW YORK', 'SAO PAULO', 'SYDNEY', 'TOKYO']);
  assert.equal(beacons.filter((b) => b.active).length, 1);
  assert.ok(beacons.every((b) => b.beamHeight > 0));
  const arcs = frameByKind(frame, 'arc');
  assert.equal(arcs.length, 3);
  assert.ok(arcs.every((a) => a.points.length === 25 && a.thickness > 0 && a.progress >= 0 && a.progress < 1));
  assert.equal(frameByKind(frame, 'packet').length, 3);
  const auroras = frameByKind(frame, 'aurora');
  assert.equal(auroras.length, 3);
  assert.ok(auroras.every((a) => a.points.length === 29));
  assert.equal(frameByKind(frame, 'mote').length, 14);
  assert.equal(frameByKind(frame, 'ring').length, 1);
  assert.equal(frame.stats.primitiveCount, 31);
});

test('synth preset draws 5 modular bays, catenary cables and a 16-bar oscilloscope', () => {
  const frame = projectWorldPreviewFrame('aura-synth', 0.9, { x: 0.5, y: 0.5 });
  const bays = frameByKind(frame, 'bay');
  assert.equal(bays.length, 5);
  const sortedBays = [...bays].sort((a, b) => a.bayIndex - b.bayIndex);
  assert.deepEqual(sortedBays.map((b) => b.label), ['OSC', 'FILTER', 'ENV', 'LFO', 'FX']);
  assert.equal(bays.filter((b) => b.active).length, 1);
  assert.ok(bays.every((b) => b.knobs.length === 3 && b.knobs.every((v) => v >= 0 && v <= 1) && b.level > 0 && b.level <= 1));
  const cables = frameByKind(frame, 'cable');
  assert.equal(cables.length, 6);
  assert.ok(cables.every((c) => c.points.length === 19 && c.thickness > 0 && Number.isInteger(c.fromBay) && Number.isInteger(c.toBay)));
  const bars = frameByKind(frame, 'bar');
  assert.equal(bars.length, 16);
  assert.deepEqual([...bars].sort((a, b) => a.barIndex - b.barIndex).map((b) => b.barIndex), [...Array(16).keys()]);
  assert.ok(bars.every((b) => b.value > 0 && b.value <= 1 && b.peak >= 0 && b.peak <= 1 && Number.isFinite(b.baseY)));
  assert.equal(new Set(bars.map((b) => b.color)).size, 4);
  const frames = frameByKind(frame, 'frame');
  assert.equal(frames.length, 1);
  assert.equal(frames[0].label, '16-BAR OSC');
  const waves = frameByKind(frame, 'wave');
  assert.equal(waves.length, 1);
  assert.equal(waves[0].points.length, 32);
  assert.equal(frameByKind(frame, 'mote').length, 10);
  assert.equal(frame.stats.primitiveCount, 39);
});

test('studio3d preset draws a 47-voxel turntable sculpture, neon swatches, mirror and gizmo', () => {
  const frame = projectWorldPreviewFrame('aura-studio3d', 0.75, { x: 0.5, y: 0.5 });
  const voxels = frameByKind(frame, 'voxel');
  assert.equal(voxels.length, 47);
  assert.deepEqual([...voxels].sort((a, b) => a.voxelIndex - b.voxelIndex).map((v) => v.voxelIndex), [...Array(47).keys()]);
  assert.ok(voxels.every((v) => v.faces.length >= 2 && v.faces.length <= 3));
  assert.ok(voxels.every((v) => v.faces.every((face) => face.points.length === 4 && face.points.every((pt) => Number.isFinite(pt.x) && Number.isFinite(pt.y)))));
  assert.equal(new Set(voxels.map((v) => v.color)).size, 5);
  const cells = new Set(voxels.map((v) => `${v.gridX}:${v.gridZ}:${v.layer}`));
  for (const v of voxels) {
    assert.ok(cells.has(`${-v.gridX}:${v.gridZ}:${v.layer}`), `mirrored voxel for ${v.gridX},${v.gridZ},${v.layer}`);
  }
  assert.ok(voxels.some((v) => v.selected));
  const turntable = frameByKind(frame, 'turntable');
  assert.equal(turntable.length, 1);
  assert.equal(turntable[0].points.length, 41);
  assert.equal(turntable[0].innerRing.length, 33);
  assert.equal(turntable[0].ticks.length, 24);
  const mirror = frameByKind(frame, 'mirror');
  assert.equal(mirror.length, 1);
  assert.equal(mirror[0].corners.length, 4);
  assert.equal(mirror[0].label, 'MIRROR X');
  const swatches = frameByKind(frame, 'swatch');
  assert.equal(swatches.length, 5);
  assert.deepEqual(swatches.map((s) => s.swatchIndex).sort((a, b) => a - b), [0, 1, 2, 3, 4]);
  assert.equal(swatches.filter((s) => s.selected).length, 1);
  const gizmo = frameByKind(frame, 'gizmo');
  assert.equal(gizmo.length, 1);
  assert.deepEqual(gizmo[0].axes.map((a) => a.label), ['X', 'Y', 'Z']);
  assert.equal(frameByKind(frame, 'mote').length, 8);
  assert.equal(frame.stats.primitiveCount, 63);
});

test('click impulse brightens nearby primitives deterministically', () => {
  const calm = projectWorldPreviewFrame('aura-pulse', 1, { x: 0.5, y: 0.5 }, { impulse: 0 });
  const hit = projectWorldPreviewFrame('aura-pulse', 1, { x: 0.5, y: 0.5 }, { impulse: 1 });
  assert.equal(hit.interaction.impulse, 1);
  assert.equal(hit.interaction.active, true);
  assert.ok(hit.stats.totalGlow > calm.stats.totalGlow);
  assert.deepEqual(hit, projectWorldPreviewFrame('aura-pulse', 1, { x: 0.5, y: 0.5 }, { impulse: 1 }));
  const clamped = projectWorldPreviewFrame('aura-pulse', 1, { x: 0.5, y: 0.5 }, { impulse: 9 });
  assert.equal(clamped.interaction.impulse, 1);
});

test('projectWorldPreviewFrame returns null for unknown worlds and accepts objects/titles', () => {
  assert.equal(projectWorldPreviewFrame('nope', 0, null), null);
  assert.equal(projectWorldPreviewFrame(null, 0, null), null);
  assert.equal(projectWorldPreviewFrame('aura-zen', NaN, undefined).time, 0);
  assert.equal(projectWorldPreviewFrame('Aura Zen', 1, null).worldId, 'aura-zen');
  assert.equal(projectWorldPreviewFrame(BLOODXR_ARCADE_WORLD_BY_ID['aura-beats'], 1, null).worldId, 'aura-beats');
});

/* ══════════════════════════════════════════════════════════════════════════
   6. Scoped CSS injection
   ══════════════════════════════════════════════════════════════════════════ */

test('BLOODXR_ARCADE_CSS is scoped, complete and reduced-motion aware', () => {
  assert.equal(typeof BLOODXR_ARCADE_CSS, 'string');
  assert.ok(BLOODXR_ARCADE_CSS.length > 5000);
  assert.match(BLOODXR_ARCADE_CSS, /\.bxr-arcade\s*\{/);
  assert.match(BLOODXR_ARCADE_CSS, /\.bxr-canvas\s*\{/);
  assert.match(BLOODXR_ARCADE_CSS, /\.bxr-world-card/);
  assert.match(BLOODXR_ARCADE_CSS, /\.bxr-pill/);
  assert.match(BLOODXR_ARCADE_CSS, /\.bxr-badge/);
  assert.match(BLOODXR_ARCADE_CSS, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(BLOODXR_ARCADE_CSS, /focus-visible/);
  assert.match(BLOODXR_ARCADE_CSS, /obsidian|--bxr-bg/);
  assert.doesNotMatch(BLOODXR_ARCADE_CSS, /lorem|TODO/i);
  const opens = (BLOODXR_ARCADE_CSS.match(/\{/g) || []).length;
  const closes = (BLOODXR_ARCADE_CSS.match(/\}/g) || []).length;
  assert.equal(opens, closes, 'balanced CSS braces');
});

test('ensureBloodXrArcadeStyles injects the stylesheet exactly once', () => {
  const doc = makeStyleMockDoc();
  const first = ensureBloodXrArcadeStyles(doc);
  assert.ok(first);
  assert.equal(first.id, BLOODXR_ARCADE_STYLE_ID);
  assert.equal(first.textContent, BLOODXR_ARCADE_CSS);
  assert.equal(doc._nodes.length, 1);
  const second = ensureBloodXrArcadeStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._nodes.length, 1);
});

test('ensureBloodXrArcadeStyles is headless-safe and falls back to a parent', () => {
  assert.equal(ensureBloodXrArcadeStyles(null), null);
  assert.equal(ensureBloodXrArcadeStyles(undefined), null);
  assert.equal(ensureBloodXrArcadeStyles({}), null);
  const parent = {
    children: [],
    appendChild(el) { this.children.push(el); return el; },
  };
  const style = ensureBloodXrArcadeStyles({ createElement: (tag) => ({ tagName: tag.toUpperCase(), id: '', textContent: '' }) }, parent);
  assert.ok(style);
  assert.equal(parent.children.length, 1);
  assert.equal(parent.children[0].id, BLOODXR_ARCADE_STYLE_ID);
});

/* ══════════════════════════════════════════════════════════════════════════
   7. Mounting, gallery, filters and world selection
   ══════════════════════════════════════════════════════════════════════════ */

test('mountBloodXrArcade returns null for invalid containers and selectors', () => {
  assert.equal(mountBloodXrArcade(null), null);
  assert.equal(mountBloodXrArcade(undefined), null);
  assert.equal(mountBloodXrArcade({}), null);
  assert.equal(mountBloodXrArcade('#missing'), null);
});

test('mountBloodXrArcade resolves string selectors through document.querySelector', () => {
  const env = setupEnv({ autoStart: false });
  const doc = env.doc;
  const container = doc.createElement('div');
  container.setAttribute('id', 'arcade-target');
  container.setRect({ left: 0, top: 0, width: 1200, height: 800 });
  doc.body.appendChild(container);
  const previousDocument = globalThis.document;
  globalThis.document = doc;
  try {
    const controller = mountBloodXrArcade('#arcade-target', { window: env.win, autoStart: false });
    assert.ok(controller);
    assert.equal(container.children.length, 1);
    assert.equal(controller.worldId, 'blood-aura');
    controller.destroy();
  } finally {
    if (previousDocument === undefined) delete globalThis.document;
    else globalThis.document = previousDocument;
    env.controller.destroy();
  }
});

test('controller exposes the full required API surface', () => {
  const { controller } = setupEnv();
  for (const method of ['selectWorld', 'setCategory', 'setSearch', 'probeWasm', 'getState', 'render', 'destroy']) {
    assert.equal(typeof controller[method], 'function', `${method} is a function`);
  }
  for (const method of ['launchWorld', 'triggerInteraction', 'togglePause', 'step', 'start', 'stop', 'resize']) {
    assert.equal(typeof controller[method], 'function', `${method} helper exists`);
  }
  assert.ok(controller.elements);
  assert.ok(controller.rootEl);
  assert.equal(controller.canvas, controller.elements.canvas);
});

test('mount injects styles once and builds the obsidian-glass 12-world gallery', () => {
  const { doc, container, controller, canvas } = setupEnv();
  const styleId = BLOODXR_ARCADE_STYLE_ID;
  assert.ok(doc.getElementById(styleId), 'scoped stylesheet injected');
  assert.equal(container.children.length, 1);
  const root = controller.rootEl;
  assert.equal(root.parentNode, container);
  assert.ok(root.classList.contains('bxr-arcade'));
  assert.ok(canvas);
  assert.equal(canvas.tagName, 'CANVAS');
  assert.equal(controller.elements.worldCards.size, 12);
  assert.equal(controller.elements.categoryPills.size, 6);
  assert.equal(controller.elements.searchInput.tagName, 'INPUT');
  assert.equal(controller.elements.launchButton.textContent, 'Launch in Simulator');
  assert.equal(controller.elements.probeButton.textContent, 'Boot Native Blood XR WASM');
  assert.equal(controller.elements.probeQuickButton.textContent, 'Probe Native WASM');
  for (const [id, refs] of controller.elements.worldCards.entries()) {
    assert.ok(EXPECTED_WORLD_IDS.includes(id));
    assert.equal(refs.button.getAttribute('data-bxr-world-id'), id);
  }
});

test('initial mount selects blood-aura and renders spec telemetry badges', () => {
  const { controller } = setupEnv();
  const state = controller.getState();
  assert.equal(state.worldId, 'blood-aura');
  assert.equal(state.category, 'all');
  assert.equal(state.search, '');
  assert.equal(state.visibleWorldIds.length, 12);
  const root = controller.rootEl;
  assert.equal(root.getAttribute('data-world'), 'blood-aura');
  assert.equal(root.getAttribute('data-category'), 'all');
  assert.equal(root.getAttribute('data-hz'), '120');
  assert.equal(root.getAttribute('data-preset'), 'stage-five-panel');
  assert.equal(root._styleVars['--bxr-accent'], '#ff2e58');
  assert.equal(controller.elements.stageTitle.textContent, 'Blood Aura Stage');
  assert.match(controller.elements.stageMeta.textContent, /OS Stage/);
  assert.match(controller.elements.gesture.textContent, /Open palm/);
  assert.equal(controller.elements.badgeHz.textContent, '120 Hz');
  assert.equal(controller.elements.badgeAllocs.textContent, '0 allocs');
  assert.equal(controller.elements.badgeAbi.textContent, 'bxr.abi v1');
  assert.equal(controller.elements.badgeCompiler.textContent, 'Blood 0.0.28');
  assert.equal(controller.elements.wasmPath.textContent, './xr/blood-aura.wasm');
  assert.equal(controller.elements.worldCards.get('blood-aura').button.getAttribute('aria-pressed'), 'true');
  assert.equal(controller.elements.worldCards.get('aura-zen').button.getAttribute('aria-pressed'), 'false');
  assert.ok(controller.elements.worldCards.get('blood-aura').button.classList.contains('is-active'));
});

test('mount options select an initial world and fall back for unknown worlds', () => {
  const zen = setupEnv({ world: 'aura-zen' }).controller;
  assert.equal(zen.worldId, 'aura-zen');
  assert.equal(zen.getState().worldId, 'aura-zen');
  const solar = setupEnv({ world: BLOODXR_ARCADE_WORLD_BY_ID['aura-solar'] }).controller;
  assert.equal(solar.worldId, 'aura-solar');
  const fallback = setupEnv({ world: 'does-not-exist' }).controller;
  assert.equal(fallback.worldId, 'blood-aura');
});

test('selectWorld updates stage, badges, gesture, dimming, wasm path and active cards', () => {
  const { controller } = setupEnv();
  for (const world of BLOODXR_ARCADE_WORLDS) {
    const selected = controller.selectWorld(world.id);
    assert.equal(selected, world);
    const state = controller.getState();
    assert.equal(state.worldId, world.id);
    assert.equal(state.world, world);
    const root = controller.rootEl;
    assert.equal(root.getAttribute('data-world'), world.id);
    assert.equal(root.getAttribute('data-hz'), String(world.targetHz));
    assert.equal(root.getAttribute('data-preset'), world.previewPreset);
    assert.equal(root._styleVars['--bxr-accent'], world.accent);
    assert.equal(controller.elements.badgeHz.textContent, `${world.targetHz} Hz`);
    assert.equal(controller.elements.badgeAllocs.textContent, '0 allocs');
    assert.equal(controller.elements.badgeAbi.textContent, 'bxr.abi v1');
    assert.equal(controller.elements.badgePreset.textContent, world.previewPreset);
    assert.equal(controller.elements.wasmPath.textContent, world.wasmPath);
    assert.equal(controller.elements.gesture.textContent, world.gesture);
    assert.match(controller.elements.dimming.textContent, new RegExp(`Dim ${world.dimming}`));
    assert.match(controller.elements.hudTitle.textContent, new RegExp(world.glyph));
    for (const [id, refs] of controller.elements.worldCards.entries()) {
      const active = id === world.id;
      assert.equal(refs.button.getAttribute('aria-pressed'), active ? 'true' : 'false');
      assert.equal(refs.button.classList.contains('is-active'), active);
    }
  }
});

test('selectWorld ignores unknown ids and leaves the current world intact', () => {
  const { controller } = setupEnv({ world: 'aura-cinema' });
  assert.equal(controller.selectWorld('missing'), null);
  assert.equal(controller.selectWorld(''), null);
  assert.equal(controller.selectWorld(null), null);
  assert.equal(controller.getState().worldId, 'aura-cinema');
});

test('clicking a world card selects that world', () => {
  const { controller } = setupEnv();
  click(controller.elements.worldCards.get('aura-tabletop').button);
  assert.equal(controller.getState().worldId, 'aura-tabletop');
  assert.equal(controller.elements.stageTitle.textContent, 'Aura Tabletop');
  assert.equal(controller.elements.badgeHz.textContent, '90 Hz');
  click(controller.elements.worldCards.get('aura-cyberdeck').button);
  assert.equal(controller.getState().worldId, 'aura-cyberdeck');
  assert.equal(controller.elements.badgeHz.textContent, '120 Hz');
  click(controller.elements.worldCards.get('aura-earth').button);
  assert.equal(controller.getState().worldId, 'aura-earth');
  assert.equal(controller.elements.stageTitle.textContent, 'Aura Earth');
  assert.equal(controller.elements.badgeHz.textContent, '90 Hz');
  assert.equal(controller.elements.wasmPath.textContent, './xr/aura-earth.wasm');
  click(controller.elements.worldCards.get('aura-synth').button);
  assert.equal(controller.getState().worldId, 'aura-synth');
  assert.equal(controller.elements.stageTitle.textContent, 'Aura Synth');
  assert.equal(controller.elements.badgeHz.textContent, '120 Hz');
  assert.equal(controller.elements.wasmPath.textContent, './xr/aura-synth.wasm');
  click(controller.elements.worldCards.get('aura-studio3d').button);
  assert.equal(controller.getState().worldId, 'aura-studio3d');
  assert.equal(controller.elements.stageTitle.textContent, 'Aura Studio 3D');
  assert.equal(controller.elements.badgeHz.textContent, '120 Hz');
  assert.equal(controller.elements.wasmPath.textContent, './xr/aura-studio3d.wasm');
});

test('category filter pills filter the gallery and update the empty state', () => {
  const { controller } = setupEnv();
  const { categoryPills, worldCards, galleryCount, emptyState } = controller.elements;

  click(categoryPills.get('gaming'));
  let state = controller.getState();
  assert.equal(state.category, 'gaming');
  assert.deepEqual(state.visibleWorldIds, ['aura-pulse', 'aura-tabletop']);
  assert.equal(controller.rootEl.getAttribute('data-category'), 'gaming');
  assert.equal(galleryCount.textContent, '2 of 12 worlds');
  assert.equal(categoryPills.get('gaming').getAttribute('aria-pressed'), 'true');
  assert.ok(categoryPills.get('gaming').classList.contains('is-active'));
  assert.equal(categoryPills.get('all').getAttribute('aria-pressed'), 'false');
  for (const [id, refs] of worldCards.entries()) {
    const visible = state.visibleWorldIds.includes(id);
    assert.equal(refs.button.classList.contains('is-hidden'), !visible, `${id} hidden class`);
    assert.equal(refs.button.hasAttribute('hidden'), !visible, `${id} hidden attr`);
  }
  assert.equal(emptyState.hasAttribute('hidden'), true);

  click(categoryPills.get('relax'));
  assert.deepEqual(controller.getState().visibleWorldIds, ['aura-zen']);
  click(categoryPills.get('all'));
  assert.equal(controller.getState().visibleWorldIds.length, 12);
  assert.equal(galleryCount.textContent, '12 of 12 worlds');
  for (const refs of worldCards.values()) {
    assert.equal(refs.button.classList.contains('is-hidden'), false);
    assert.equal(refs.button.hasAttribute('hidden'), false);
  }
});

test('setCategory handles aliases, case, blanks, unknowns and never mutates state on failure', () => {
  const { controller } = setupEnv();
  assert.equal(controller.setCategory('CINEMA'), 'cinema');
  assert.deepEqual(controller.getState().visibleWorldIds, ['aura-cinema']);
  assert.equal(controller.setCategory('games'), 'gaming');
  assert.equal(controller.getState().visibleWorldIds.length, 2);
  assert.equal(controller.setCategory('work'), 'productivity');
  assert.deepEqual(controller.getState().visibleWorldIds, ['blood-aura', 'aura-solar', 'aura-cyberdeck', 'aura-earth']);
  assert.equal(controller.setCategory('OS Stage'), null);
  assert.equal(controller.getState().category, 'productivity');
  assert.equal(controller.setCategory('bogus'), null);
  assert.equal(controller.getState().category, 'productivity');
  assert.equal(controller.setCategory(''), 'all');
  assert.equal(controller.getState().visibleWorldIds.length, 12);
});

test('search filters worlds live via input events and controller.setSearch', () => {
  const { controller } = setupEnv();
  const input = controller.elements.searchInput;
  input.value = 'koi';
  input.dispatchEvent({ type: 'input' });
  assert.equal(controller.getState().search, 'koi');
  assert.deepEqual(controller.getState().visibleWorldIds, ['aura-zen']);
  assert.equal(controller.elements.galleryCount.textContent, '1 of 12 worlds');
  assert.equal(controller.elements.worldCards.get('aura-zen').button.hasAttribute('hidden'), false);
  assert.equal(controller.elements.worldCards.get('blood-aura').button.hasAttribute('hidden'), true);

  const results = controller.setSearch('SOLAR');
  assert.deepEqual(results.map((w) => w.id), ['aura-solar']);
  assert.equal(input.value, 'SOLAR');

  controller.setSearch('neon orbs');
  assert.deepEqual(controller.getState().visibleWorldIds, ['aura-pulse']);

  controller.setSearch('zzzz-nothing');
  assert.deepEqual(controller.getState().visibleWorldIds, []);
  assert.equal(controller.elements.galleryCount.textContent, '0 of 12 worlds');
  assert.ok(!controller.elements.emptyState.hasAttribute('hidden'));
  assert.match(controller.elements.emptyState.textContent, /No Blood XR worlds match "zzzz-nothing"/);

  controller.setSearch('');
  assert.equal(controller.getState().visibleWorldIds.length, 12);
  assert.equal(controller.elements.emptyState.hasAttribute('hidden'), true);
});

test('category + search compose and clearing restores visibility', () => {
  const { controller } = setupEnv();
  controller.setCategory('gaming');
  controller.setSearch('dice');
  assert.deepEqual(controller.getState().visibleWorldIds, ['aura-tabletop']);
  controller.setSearch('zen');
  assert.deepEqual(controller.getState().visibleWorldIds, []);
  assert.match(controller.elements.emptyState.textContent, /in gaming/);
  controller.setSearch('');
  assert.deepEqual(controller.getState().visibleWorldIds, ['aura-pulse', 'aura-tabletop']);
  controller.setCategory('all');
  assert.equal(controller.getState().visibleWorldIds.length, 12);
});

/* ══════════════════════════════════════════════════════════════════════════
   8. Launch callback & native WASM probing
   ══════════════════════════════════════════════════════════════════════════ */

test('Launch in Simulator invokes onLaunchWorld with world + detail and updates state', () => {
  const calls = [];
  const { controller } = setupEnv({
    world: 'aura-pulse',
    onLaunchWorld: (world, detail) => calls.push({ world, detail }),
  });
  click(controller.elements.launchButton);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].world.id, 'aura-pulse');
  assert.equal(calls[0].detail.source, 'simulator');
  assert.equal(calls[0].detail.worldId, 'aura-pulse');
  assert.equal(calls[0].detail.targetHz, 120);
  assert.equal(calls[0].detail.wasmPath, './xr/aura-pulse.wasm');
  assert.equal(calls[0].detail.immersive, false);
  assert.equal(calls[0].detail.launchIndex, 1);
  let state = controller.getState();
  assert.equal(state.launches, 1);
  assert.equal(state.lastLaunch.worldId, 'aura-pulse');
  assert.match(controller.elements.launchStatus.textContent, /Launched Aura Pulse in Simulator · 120 Hz · \.\/xr\/aura-pulse\.wasm/);

  const world = controller.launchWorld('aura-cinema');
  assert.equal(world.id, 'aura-cinema');
  state = controller.getState();
  assert.equal(state.worldId, 'aura-cinema');
  assert.equal(state.launches, 2);
  assert.equal(calls.length, 2);
  assert.equal(calls[1].detail.launchIndex, 2);
  assert.equal(controller.launchWorld('missing'), null);
});

test('onLaunchWorld exceptions and rejected promises do not break the UI', async () => {
  let thrown = 0;
  const env = setupEnv({
    onLaunchWorld: () => {
      thrown += 1;
      throw new Error('host exploded');
    },
  });
  assert.doesNotThrow(() => click(env.controller.elements.launchButton));
  assert.equal(thrown, 1);
  assert.equal(env.controller.getState().launches, 1);
  const env2 = setupEnv({ onLaunchWorld: () => Promise.reject(new Error('nope')) });
  click(env2.controller.elements.launchButton);
  await new Promise((resolve) => setTimeout(resolve, 5));
  assert.equal(env2.controller.getState().launches, 1);
});

test('probeWasm fetches ./xr/<world>.wasm, validates and records exports', async () => {
  const requests = [];
  const { controller } = setupEnv({ world: 'aura-pulse' }, {
    fetch: async (url, init) => {
      requests.push({ url, init });
      return mockResponse(VALID_WASM, { status: 200 });
    },
  });
  const result = await controller.probeWasm();
  assert.equal(requests.length, 1);
  assert.equal(requests[0].url, './xr/aura-pulse.wasm');
  assert.equal(requests[0].init.cache, 'no-store');
  assert.equal(result.ok, true);
  assert.equal(result.worldId, 'aura-pulse');
  assert.equal(result.url, './xr/aura-pulse.wasm');
  assert.equal(result.status, 200);
  assert.equal(result.bytes, 8);
  assert.equal(result.header.ok, true);
  assert.equal(result.header.version, 1);
  assert.equal(result.webAssemblyValid, true);
  assert.ok(Array.isArray(result.exports));
  assert.ok(Array.isArray(result.exportNames));
  assert.equal(result.error, null);

  const state = controller.getState();
  assert.equal(state.wasmProbe.ok, true);
  assert.equal(state.probeState.status, 'ok');
  assert.equal(state.wasmProbes['aura-pulse'].ok, true);
  assert.equal(controller.getStateOfWorld('aura-pulse').ok, true);
  assert.match(controller.elements.wasmStatus.textContent, /Native WASM verified · 8 B · \\0asm v1/);
  assert.equal(controller.elements.wasmStatus.getAttribute('data-state'), 'ok');
  assert.ok(controller.elements.wasmDot.classList.contains('is-ok'));
  assert.equal(controller.elements.probeButton.getAttribute('aria-busy'), 'false');
});

test('probeWasm validates the real compiled site/xr/blood-aura.wasm binary and lists exports', async () => {
  const realPath = join(ROOT, 'site', 'xr', 'blood-aura.wasm');
  assert.ok(existsSync(realPath), 'site/xr/blood-aura.wasm exists');
  const realBytes = readFileSync(realPath);
  const urls = [];
  const { controller } = setupEnv({ world: 'blood-aura' }, {
    fetch: async (url) => {
      urls.push(url);
      return mockResponse(realBytes, { status: 200 });
    },
  });
  const result = await controller.probeWasm('blood-aura');
  assert.equal(urls[0], './xr/blood-aura.wasm');
  assert.equal(result.ok, true);
  assert.equal(result.bytes, realBytes.byteLength);
  assert.equal(result.webAssemblyValid, true);
  assert.equal(result.header.magicOk, true);
  assert.ok(result.exportNames.includes('aura_command'));
  assert.ok(result.exportNames.includes('aura_apply_command'));
  assert.ok(result.exportNames.includes('bxr_boot'));
  assert.ok(result.exportNames.includes('bxr_frame'));
  assert.ok(result.exportNames.includes('bxr_tool'));
  assert.ok(result.exports.some((entry) => entry.name === 'bxr_frame' && entry.kind === 'function'));
  assert.match(controller.elements.wasmStatus.textContent, /Native WASM verified/);
});

test('probeWasm validates the real aura-earth, aura-synth and aura-studio3d binaries', async () => {
  const expected = {
    'aura-earth': ['bxr_boot', 'bxr_frame', 'earth_state', 'earth_select', 'earth_cycle_city', 'earth_set_zoom', 'earth_set_spin'],
    'aura-synth': ['bxr_boot', 'bxr_frame', 'synth_state', 'synth_trigger', 'synth_set_patch'],
    'aura-studio3d': ['bxr_boot', 'bxr_frame', 'studio_state', 'studio_place', 'studio_reset', 'studio_set_swatch', 'studio_toggle_mirror'],
  };
  const { controller } = setupEnv({ world: 'aura-earth' }, {
    fetch: async (url) => {
      const bytes = readFileSync(join(ROOT, 'site', url.replace(/^\.\//, '')));
      return mockResponse(bytes, { status: 200 });
    },
  });
  for (const [id, exportNames] of Object.entries(expected)) {
    const result = await controller.probeWasm(id);
    assert.equal(result.worldId, id);
    assert.equal(result.url, `./xr/${id}.wasm`);
    assert.equal(result.ok, true, `${id} probe ok`);
    assert.equal(result.webAssemblyValid, true, `${id} validates`);
    assert.equal(result.bytes, readFileSync(join(ROOT, 'site', 'xr', `${id}.wasm`)).byteLength);
    for (const name of exportNames) {
      assert.ok(result.exportNames.includes(name), `${id}.wasm exports ${name}`);
    }
    assert.match(controller.getStateOfWorld(id).exportNames.join(','), /bxr_boot/);
  }
  assert.equal(Object.keys(controller.getState().wasmProbes).length, 3);
});

test('Probe button kicks off a fetch and updates the WASM UI', async () => {
  let calls = 0;
  const { controller } = setupEnv({ world: 'aura-zen' }, {
    fetch: async () => {
      calls += 1;
      return mockResponse(VALID_WASM);
    },
  });
  click(controller.elements.probeButton);
  assert.equal(calls, 1);
  await new Promise((resolve) => setTimeout(resolve, 25));
  assert.equal(controller.getState().wasmProbe.ok, true);
  assert.equal(controller.getState().probeState.status, 'ok');
  assert.equal(controller.elements.wasmStatus.getAttribute('data-state'), 'ok');
});

test('probeWasm reports HTTP errors cleanly', async () => {
  const { controller } = setupEnv({ world: 'aura-solar' }, {
    fetch: async () => mockResponse(VALID_WASM, { ok: false, status: 404 }),
  });
  const result = await controller.probeWasm();
  assert.equal(result.ok, false);
  assert.equal(result.status, 404);
  assert.equal(result.error, 'http-404');
  assert.equal(result.bytes, 0);
  const state = controller.getState();
  assert.equal(state.probeState.status, 'error');
  assert.equal(state.wasmProbe.error, 'http-404');
  assert.equal(controller.elements.wasmStatus.getAttribute('data-state'), 'error');
  assert.match(controller.elements.wasmStatus.textContent, /Probe failed — HTTP 404 · \.\/xr\/aura-solar\.wasm/);
  assert.ok(controller.elements.wasmDot.classList.contains('is-error'));
});

test('probeWasm rejects bad magic, bad version and truncated binaries', async () => {
  const cases = [
    { bytes: new TextEncoder().encode('not a wasm binary'), reason: 'bad-magic' },
    { bytes: new Uint8Array([0x00, 0x61, 0x73, 0x6d, 2, 0, 0, 0]), reason: 'unsupported-version' },
    { bytes: new Uint8Array([0x00, 0x61, 0x73]), reason: 'too-short' },
  ];
  for (const testCase of cases) {
    const { controller } = setupEnv({ world: 'aura-beats' }, {
      fetch: async () => mockResponse(testCase.bytes),
    });
    const result = await controller.probeWasm();
    assert.equal(result.ok, false, testCase.reason);
    assert.equal(result.error, testCase.reason);
    assert.equal(result.webAssemblyValid, false);
    assert.equal(result.header.reason, testCase.reason);
    assert.equal(controller.getState().probeState.status, 'error');
    assert.equal(controller.elements.wasmStatus.getAttribute('data-state'), 'error');
  }
});

test('probeWasm rejects a valid header whose body fails WebAssembly.validate', async () => {
  const broken = new Uint8Array([0x00, 0x61, 0x73, 0x6d, 1, 0, 0, 0, 0xff, 0xff, 0xff]);
  const { controller } = setupEnv({ world: 'aura-whiteboard' }, {
    fetch: async () => mockResponse(broken),
  });
  const result = await controller.probeWasm();
  assert.equal(result.header.ok, true);
  assert.equal(result.webAssemblyValid, false);
  assert.equal(result.ok, false);
  assert.equal(result.error, 'wasm-invalid');
  assert.equal(controller.getState().probeState.status, 'error');
});

test('probeWasm handles rejected fetches and unavailable fetch gracefully', async () => {
  const { controller } = setupEnv({ world: 'aura-cyberdeck' }, {
    fetch: async () => { throw new Error('network down'); },
  });
  const failed = await controller.probeWasm();
  assert.equal(failed.ok, false);
  assert.equal(failed.error, 'network down');
  assert.equal(failed.status, 0);
  assert.equal(controller.getState().probeState.status, 'error');

  const previousFetch = globalThis.fetch;
  globalThis.fetch = undefined;
  try {
    const env = setupEnv({ world: 'aura-cyberdeck' });
    const noFetch = await env.controller.probeWasm();
    assert.equal(noFetch.ok, false);
    assert.equal(noFetch.error, 'fetch-unavailable');
    assert.match(env.controller.elements.wasmStatus.textContent, /fetch unavailable/);
  } finally {
    if (previousFetch === undefined) delete globalThis.fetch;
    else globalThis.fetch = previousFetch;
  }
});

test('probing another world selects it and keeps per-world probe results', async () => {
  const fetchMock = async (url) => mockResponse(VALID_WASM);
  const { controller } = setupEnv({ world: 'blood-aura' }, { fetch: fetchMock });
  await controller.probeWasm('aura-cinema');
  assert.equal(controller.getState().worldId, 'aura-cinema');
  assert.equal(controller.getState().wasmProbe.worldId, 'aura-cinema');
  controller.selectWorld('blood-aura');
  assert.equal(controller.getState().wasmProbe, null);
  assert.match(controller.elements.wasmStatus.textContent, /idle/);
  await controller.probeWasm('blood-aura');
  controller.selectWorld('aura-cinema');
  assert.equal(controller.getState().wasmProbe.worldId, 'aura-cinema');
  assert.equal(Object.keys(controller.getState().wasmProbes).length, 2);
  assert.equal(await controller.probeWasm('unknown'), null);
});

test('overlapping probes keep per-world loading and results isolated across world switches', async () => {
  const pending = new Map();
  const { controller } = setupEnv({ world: 'blood-aura' }, {
    fetch: (url) => new Promise((resolve) => pending.set(url, resolve)),
  });
  const probeA = controller.probeWasm();
  assert.match(controller.elements.wasmStatus.textContent, /Probing native WASM/);
  assert.equal(controller.elements.probeButton.getAttribute('aria-busy'), 'true');

  controller.selectWorld('aura-pulse');
  assert.match(controller.elements.wasmStatus.textContent, /idle/);
  const probeB = controller.probeWasm();
  assert.match(controller.elements.wasmStatus.textContent, /Probing native WASM · \.\/xr\/aura-pulse\.wasm/);

  // Switching back to a world whose probe is still in flight restores its loading UI.
  controller.selectWorld('blood-aura');
  assert.match(controller.elements.wasmStatus.textContent, /Probing native WASM · \.\/xr\/blood-aura\.wasm/);
  assert.equal(controller.elements.probeButton.getAttribute('aria-busy'), 'true');

  controller.selectWorld('aura-pulse');
  assert.match(controller.elements.wasmStatus.textContent, /Probing native WASM · \.\/xr\/aura-pulse\.wasm/);

  // Resolve the newer world first; the older slow world must not clobber its status.
  pending.get('./xr/aura-pulse.wasm')(mockResponse(VALID_WASM));
  await probeB;
  assert.equal(controller.getState().probeState.worldId, 'aura-pulse');
  assert.equal(controller.getState().probeState.status, 'ok');
  assert.equal(controller.elements.wasmStatus.getAttribute('data-state'), 'ok');

  pending.get('./xr/blood-aura.wasm')(mockResponse(VALID_WASM));
  await probeA;
  assert.equal(controller.getState().worldId, 'aura-pulse');
  assert.equal(controller.getState().probeState.worldId, 'aura-pulse');
  assert.equal(controller.getState().probeState.status, 'ok');
  assert.equal(controller.elements.wasmStatus.getAttribute('data-state'), 'ok');

  // Each world retains its own completed probe UI when revisited.
  controller.selectWorld('blood-aura');
  assert.equal(controller.getState().probeState.worldId, 'blood-aura');
  assert.equal(controller.elements.wasmStatus.getAttribute('data-state'), 'ok');
  controller.selectWorld('aura-pulse');
  assert.equal(controller.getState().probeState.worldId, 'aura-pulse');
  assert.equal(controller.elements.wasmStatus.getAttribute('data-state'), 'ok');
});

test('an older duplicate probe cannot overwrite a newer probe result for the same world', async () => {
  const resolutions = [];
  const { controller } = setupEnv({ world: 'aura-zen' }, {
    fetch: () => new Promise((resolve) => resolutions.push(resolve)),
  });
  const first = controller.probeWasm();
  const second = controller.probeWasm();
  assert.equal(resolutions.length, 2);
  resolutions[1](mockResponse(VALID_WASM));
  await second;
  assert.equal(controller.getState().probeState.status, 'ok');
  resolutions[0](mockResponse(VALID_WASM, { ok: false, status: 503 }));
  await first;
  assert.equal(controller.getState().probeState.status, 'ok');
  assert.equal(controller.getState().wasmProbe.ok, true);
  assert.equal(controller.elements.wasmStatus.getAttribute('data-state'), 'ok');
});

/* ══════════════════════════════════════════════════════════════════════════
   9. Canvas rendering, interaction, animation & teardown
   ══════════════════════════════════════════════════════════════════════════ */

test('render draws a background and additive-optics primitives on the canvas', () => {
  const { controller, ctx, canvas } = setupEnv();
  assert.ok(ctx, 'fake 2d context created');
  ctx.resetOps();
  const frame = controller.render(1.5);
  assert.equal(frame.worldId, 'blood-aura');
  assert.equal(controller.getState().time, 1.5);
  assert.ok(ctx.ops.some((op) => op.name === 'setTransform'), 'canvas transform applied');
  assert.ok(ctx.ops.some((op) => op.name === 'createLinearGradient'), 'background gradient');
  assert.ok(ctx.ops.some((op) => op.name === 'createRadialGradient'), 'wash gradient');
  assert.ok(ctx.ops.filter((op) => op.name === 'fillRect').length >= 2, 'background filled');
  assert.ok(ctx.ops.some((op) => op.name === 'fill' && op.globalCompositeOperation === 'lighter'), 'additive fills');
  assert.ok(ctx.ops.some((op) => op.name === 'stroke' && op.globalCompositeOperation === 'lighter'), 'additive strokes');
  assert.ok(canvas.width >= 960 && canvas.height >= 540, 'backing store sized');
  assert.match(controller.elements.hudReadout.textContent, /T\+1\.5s/);
  assert.match(controller.elements.hudReadout.textContent, /22 prims/);
});

test('every world renders distinct bespoke primitives through the canvas', () => {
  const { controller, ctx } = setupEnv();
  const counts = new Map();
  for (const world of BLOODXR_ARCADE_WORLDS) {
    ctx.resetOps();
    controller.selectWorld(world.id);
    const frame = controller.render(0.75);
    assert.equal(frame.preset, world.previewPreset);
    assert.ok(ctx.ops.length > 30, `${world.id} draws meaningful geometry`);
    assert.ok(ctx.ops.some((op) => op.name === 'fill'), `${world.id} fills primitives`);
    counts.set(world.id, ctx.ops.length);
  }
  assert.equal(new Set(counts.values()).size >= 5, true, 'different worlds produce different draw workloads');
});

test('render works gracefully when canvas 2d context is unavailable', () => {
  const { controller, ctx } = setupEnv({}, { noContext: true });
  assert.equal(ctx, null);
  const before = controller.getState().frames;
  const frame = controller.render(2);
  assert.ok(frame);
  assert.equal(frame.worldId, 'blood-aura');
  assert.equal(controller.getState().frames, before + 1);
  assert.equal(controller.render('not-a-number').time, 2);
});

test('reduced motion renders a static frame and never starts the rAF loop', () => {
  const scheduler = makeRafScheduler();
  const { controller } = setupEnv({ autoStart: true }, { scheduler, reducedMotion: true });
  const state = controller.getState();
  assert.equal(state.reducedMotion, true);
  assert.equal(state.running, false);
  assert.equal(scheduler.pendingCount, 0);
  assert.ok(state.frames >= 1);
  assert.equal(controller.start(), false);
  assert.equal(scheduler.pendingCount, 0);
  assert.ok(controller.render(3));
  assert.equal(controller.getState().time, 3);
});

test('pointer drag orbits the preview and updates pointer state', () => {
  const { controller, canvas } = setupEnv();
  const initial = controller.getState().pointer;
  assert.deepEqual(initial, { x: 0.5, y: 0.5 });
  canvas.dispatchEvent({ type: 'pointerdown', clientX: 580, clientY: 320, pointerId: 7 });
  assert.equal(controller.getState().dragging, true);
  assert.ok(canvas.classList.contains('is-dragging'));
  assert.ok(canvas._capturedPointers.has(7));
  canvas.dispatchEvent({ type: 'pointermove', clientX: 700, clientY: 400, pointerId: 7 });
  const moved = controller.getState();
  assert.equal(moved.dragging, true);
  assert.ok(moved.pointer.x > initial.x);
  assert.ok(moved.pointer.y > initial.y);
  canvas.dispatchEvent({ type: 'pointerup', clientX: 700, clientY: 400, pointerId: 7 });
  assert.equal(controller.getState().dragging, false);
  assert.equal(canvas.classList.contains('is-dragging'), false);
  assert.equal(canvas._capturedPointers.has(7), false);
});

test('clicking the canvas triggers an interaction pulse that decays over time', () => {
  const { controller, canvas } = setupEnv();
  canvas.dispatchEvent({ type: 'click', clientX: 580, clientY: 320 });
  let state = controller.getState();
  assert.equal(state.interactionCount, 1);
  assert.equal(state.impulse, 1);
  assert.deepEqual(state.pointer, { x: 0.5, y: 0.5 });
  assert.match(controller.elements.hudInteractions.textContent, /interactions 1/);
  const t0 = state.time;
  controller.step(100);
  state = controller.getState();
  approx(state.time, t0 + 0.1, 1e-6);
  assert.ok(state.impulse > 0 && state.impulse < 1);
  for (let i = 0; i < 8; i++) controller.step(100);
  assert.equal(controller.getState().impulse, 0);
  controller.triggerInteraction([0.2, 0.8]);
  state = controller.getState();
  assert.equal(state.interactionCount, 2);
  assert.deepEqual(state.pointer, { x: 0.2, y: 0.8 });
  assert.equal(state.impulse, 1);
});

test('keyboard arrows orbit, Enter interacts and P toggles pause', () => {
  const { controller, canvas } = setupEnv();
  canvas.dispatchEvent({ type: 'keydown', key: 'ArrowRight' });
  assert.ok(controller.getState().pointer.x > 0.5);
  canvas.dispatchEvent({ type: 'keydown', key: 'ArrowUp' });
  assert.ok(controller.getState().pointer.y < 0.5);
  const x = controller.getState().pointer.x;
  canvas.dispatchEvent({ type: 'keydown', key: 'ArrowLeft' });
  assert.ok(controller.getState().pointer.x < x);
  canvas.dispatchEvent({ type: 'keydown', key: 'Enter' });
  assert.equal(controller.getState().interactionCount, 1);
  canvas.dispatchEvent({ type: 'keydown', key: ' ' });
  assert.equal(controller.getState().interactionCount, 2);
  canvas.dispatchEvent({ type: 'keydown', key: 'p' });
  assert.equal(controller.getState().paused, true);
  assert.equal(controller.elements.pauseButton.textContent, 'Resume');
  assert.equal(controller.elements.hudReadout.getAttribute('aria-live'), null);
});

test('pause button pauses time while step/advance resumes on toggle', () => {
  const { controller } = setupEnv();
  const start = controller.getState().time;
  controller.step(50);
  assert.ok(controller.getState().time > start);
  click(controller.elements.pauseButton);
  assert.equal(controller.getState().paused, true);
  assert.equal(controller.elements.pauseButton.getAttribute('aria-pressed'), 'true');
  const pausedTime = controller.getState().time;
  controller.step(100);
  assert.equal(controller.getState().time, pausedTime, 'time frozen while paused');
  click(controller.elements.pauseButton);
  assert.equal(controller.getState().paused, false);
  controller.step(100);
  assert.ok(controller.getState().time > pausedTime);
});

test('a hidden or paused Arcade preview schedules no frames and respects a manual stop', () => {
  const scheduler = makeRafScheduler();
  let visible;
  let disconnected = false;
  class IntersectionObserver {
    constructor(callback) { visible = value => callback([{ isIntersecting: value }]); }
    observe() {}
    disconnect() { disconnected = true; }
  }
  const { controller, doc } = setupEnv({ autoStart: true }, { scheduler, IntersectionObserver });
  assert.equal(scheduler.pendingCount, 0);
  visible(true);
  assert.equal(scheduler.pendingCount, 1);
  controller.togglePause();
  assert.equal(scheduler.pendingCount, 0);
  visible(false);
  visible(true);
  assert.equal(scheduler.pendingCount, 0);
  controller.togglePause();
  assert.equal(scheduler.pendingCount, 1);
  doc.hidden = true;
  doc.dispatchEvent({ type: 'visibilitychange' });
  assert.equal(scheduler.pendingCount, 0);
  doc.hidden = false;
  doc.dispatchEvent({ type: 'visibilitychange' });
  assert.equal(scheduler.pendingCount, 1);
  visible(false);
  assert.equal(scheduler.pendingCount, 0);
  controller.stop();
  visible(true);
  assert.equal(scheduler.pendingCount, 0);
  controller.destroy();
  assert.ok(disconnected);
});

test('only the latest successful load can claim a world is running', async () => {
  const results = [];
  const { controller } = setupEnv({ onLaunchWorld: () => new Promise(resolve => results.push(resolve)) });
  const status = controller.elements.launchStatus;
  controller.launchWorld('aura-solar');
  assert.match(status.textContent, /Loading Aura Solar/);
  controller.launchWorld('aura-beats');
  results[0](true);
  await Promise.resolve();
  assert.match(status.textContent, /Loading Aura Beats/);
  results[1](false);
  await Promise.resolve();
  assert.match(status.textContent, /Could not load Aura Beats/);
  controller.launchWorld('aura-beats');
  results[2](true);
  await Promise.resolve();
  assert.match(status.textContent, /Launched Aura Beats/);
  controller.destroy();
});

test('rAF animation loop advances time, renders frames and cancels cleanly', () => {
  const scheduler = makeRafScheduler();
  const { controller } = setupEnv({ autoStart: true }, { scheduler });
  assert.equal(scheduler.pendingCount, 1, 'loop scheduled');
  assert.equal(controller.getState().running, true);
  const frame0 = controller.getState().frames;
  scheduler.flush(1000);
  let state = controller.getState();
  assert.equal(state.running, true);
  assert.ok(state.frames > frame0);
  approx(state.time, 0.0166667, 1e-3);
  scheduler.flush(1016.6667);
  approx(controller.getState().time, 0.0333334, 2e-3);
  assert.equal(scheduler.pendingCount, 1);

  assert.equal(controller.stop(), true);
  assert.equal(controller.getState().running, false);
  assert.equal(scheduler.pendingCount, 0);
  assert.equal(controller.stop(), false);
  assert.equal(controller.start(), true);
  assert.equal(scheduler.pendingCount, 1);
  scheduler.flush(2000);
  assert.ok(controller.getState().time > 0.033);
  controller.destroy();
  assert.equal(scheduler.pendingCount, 0);
});

test('DPR and window resize sizing update the canvas backing store', () => {
  const dprEnv = setupEnv({}, { dpr: 2 });
  assert.equal(dprEnv.controller.canvas.width, 1920);
  assert.equal(dprEnv.controller.canvas.height, 1080);
  const { controller, canvas, win } = setupEnv();
  assert.equal(canvas.width, 960);
  assert.equal(canvas.height, 540);
  canvas.setRect({ left: 0, top: 0, width: 480, height: 270 });
  win.dispatchEvent({ type: 'resize' });
  assert.equal(canvas.width, 480);
  assert.equal(canvas.height, 270);
  controller.resize();
  assert.equal(canvas.width, 480);
});

test('destroy tears down DOM, listeners, animations and is idempotent', async () => {
  const scheduler = makeRafScheduler();
  const fetchCalls = [];
  const { controller, container, doc } = setupEnv({ autoStart: true }, {
    scheduler,
    fetch: async (url) => {
      fetchCalls.push(url);
      return mockResponse(VALID_WASM);
    },
  });
  assert.ok(scheduler.pendingCount > 0);
  assert.equal(container.children.length, 1);
  const root = controller.rootEl;
  const worldCard = controller.elements.worldCards.get('aura-zen').button;
  const launchButton = controller.elements.launchButton;
  assert.equal(controller.destroy(), true);
  assert.equal(scheduler.pendingCount, 0);
  assert.equal(container.children.length, 0);
  assert.equal(root.parentNode, null);
  assert.equal(worldCard.listenerCount('click'), 0);
  assert.equal(launchButton.listenerCount('click'), 0);
  assert.equal(controller.getState(), null);
  assert.equal(controller.render(1), null);
  assert.equal(controller.selectWorld('aura-zen'), null);
  assert.equal(controller.setCategory('gaming'), null);
  assert.equal(controller.setSearch('zen'), null);
  assert.equal(controller.launchWorld(), null);
  assert.equal(await controller.probeWasm(), null);
  assert.equal(controller.destroy(), false);
  assert.equal(fetchCalls.length, 0);
  assert.ok(doc.getElementById(BLOODXR_ARCADE_STYLE_ID), 'shared stylesheet remains for other mounts');
});

test('remounting the same container destroys the previous controller first', () => {
  const env = setupEnv();
  const first = env.controller;
  const second = mountBloodXrArcade(env.container, { window: env.win, autoStart: false, world: 'aura-beats' });
  assert.ok(second);
  assert.equal(first.getState(), null);
  assert.equal(env.container.children.length, 1);
  assert.equal(env.container.children[0], second.rootEl);
  assert.equal(second.getState().worldId, 'aura-beats');
  second.destroy();
  assert.equal(env.container.children.length, 0);
});
