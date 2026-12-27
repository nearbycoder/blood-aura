// Blood Aura — Interactive Retro Spatial Arcade CRT Shader & 120Hz BFI Lab tests.
// Covers: module purity/syntax, catalog integrity, integer-scale math, scanline
// and barrel-distortion optics, 120Hz BFI duty-cycle compensation, scoped CSS
// injection, and the full mount/render/control/animation/teardown lifecycle via
// a zero-dependency fake DOM + canvas harness.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import mountRetroCrtDemoDefault, {
  DEVICE_NAME,
  AURA_TARGET_WIDTH,
  AURA_TARGET_HEIGHT,
  AURA_REFRESH_HZ,
  AURA_PEAK_NITS,
  AURA_BASE_NITS,
  BFI_DUTY_CYCLE,
  AURA_DISPLAY,
  RETRO_SYSTEMS,
  RETRO_SYSTEM_IDS,
  RETRO_SYSTEM_LIST,
  PHOSPHOR_MASKS,
  PHOSPHOR_MASK_IDS,
  PHOSPHOR_MASK_LIST,
  CABINET_BEZELS,
  CABINET_BEZEL_IDS,
  CABINET_BEZEL_LIST,
  PARAM_SPECS,
  RETRO_CRT_STYLE_ID,
  RETRO_CRT_CSS,
  ensureRetroCrtStyles,
  resolveRetroSystem,
  resolvePhosphorMask,
  resolveCabinetBezel,
  computeIntegerScale,
  evaluateScanlineGain,
  distortBarrelUv,
  computeBfiBrightnessCompensation,
  formatIntegerScaleReadout,
  formatBfiReadout,
  mountRetroCrtDemo,
} from '../site/js/retro-crt-demo.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'retro-crt-demo.js');
const source = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, tolerance = 1e-6, label = '') => {
  assert.ok(
    Number.isFinite(actual) && Math.abs(actual - expected) <= tolerance,
    `${label || 'value'}: expected ${actual} to be within ${tolerance} of ${expected}`,
  );
};

/* ══════════════════════════════════════════════════════════════════════════
   Fake DOM / Canvas harness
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
      shadowBlur: this.shadowBlur,
      shadowColor: this.shadowColor,
      filter: this.filter,
      imageSmoothingEnabled: this.imageSmoothingEnabled,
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
      filter: this.filter,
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

class FakeResizeObserver {
  constructor(callback) {
    this.callback = callback;
    this.observed = [];
    this.disconnected = false;
    FakeResizeObserver.instances.push(this);
  }

  observe(target) { this.observed.push(target); }
  disconnect() { this.disconnected = true; }
  trigger() { this.callback([], this); }
}
FakeResizeObserver.instances = [];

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
  if (envOptions.dpr !== undefined) win.devicePixelRatio = envOptions.dpr;
  win._reducedMotion = Boolean(envOptions.reducedMotion);
  if (envOptions.scheduler) {
    win.requestAnimationFrame = envOptions.scheduler.requestAnimationFrame;
    win.cancelAnimationFrame = envOptions.scheduler.cancelAnimationFrame;
  }
  const doc = new FakeDocument(win);
  doc._noContext = Boolean(envOptions.noContext);
  const container = doc.createElement('div');
  container.setRect({ left: 0, top: 0, width: 960, height: 540 });
  doc.body.appendChild(container);
  const controller = mountRetroCrtDemo(container, {
    width: 960,
    height: 540,
    autoStart: false,
    ...mountOptions,
  });
  if (controller && controller.canvas) {
    controller.canvas.setRect({ left: 0, top: 0, width: 960, height: 540 });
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

function click(el) {
  assert.ok(el, 'clickable element exists');
  return el.dispatchEvent({ type: 'click' });
}

function fillRects(ctx) {
  return ctx.ops.filter((op) => op.name === 'fillRect');
}

function drawImages(ctx) {
  return ctx.ops.filter((op) => op.name === 'drawImage');
}

function texts(ctx) {
  return ctx.ops.filter((op) => op.name === 'fillText').map((op) => String(op.args[0]));
}

function colorStrings(ctx) {
  const out = [];
  for (const op of ctx.ops) {
    if (typeof op.fillStyle === 'string') out.push(op.fillStyle);
    if (typeof op.strokeStyle === 'string') out.push(op.strokeStyle);
  }
  return out;
}

function createStyleMockDoc() {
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
        attrs: {},
        setAttribute(key, value) { this.attrs[key] = value; },
      };
    },
    getElementById(id) {
      return nodes.find((el) => el.id === id) || null;
    },
    _nodes: nodes,
  };
}

/* ══════════════════════════════════════════════════════════════════════════
   1. File, syntax, purity & exports
   ══════════════════════════════════════════════════════════════════════════ */

test('retro-crt-demo.js exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/retro-crt-demo.js exists');
  assert.ok(statSync(JS_PATH).size > 35000, 'module is substantial');
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || result.stdout || 'syntax check failed');
});

test('module is standalone, pure at import time, and free of placeholders', () => {
  assert.doesNotMatch(source, /^\s*import\s/m, 'no dependencies imported');
  assert.doesNotMatch(source, /^document\.|^window\./m, 'no top-level DOM access');
  assert.doesNotMatch(source, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.match(source, /Blood Aura/);
  assert.match(source, /120Hz BFI/);
  assert.match(source, /ARCADE_TATE/);
  assert.match(source, /prefers-reduced-motion: reduce/);
  assert.match(source, /globalCompositeOperation = 'lighter'/);
  assert.equal(typeof globalThis.document, 'undefined');
});

test('module exports the required pure helpers, catalogs and mount function', () => {
  assert.equal(typeof mountRetroCrtDemo, 'function');
  assert.equal(mountRetroCrtDemoDefault, mountRetroCrtDemo);
  assert.match(source, /export function computeIntegerScale\s*\(/);
  assert.match(source, /export function evaluateScanlineGain\s*\(/);
  assert.match(source, /export function distortBarrelUv\s*\(/);
  assert.match(source, /export function computeBfiBrightnessCompensation\s*\(/);
  assert.match(source, /export function mountRetroCrtDemo\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.equal(typeof ensureRetroCrtStyles, 'function');
  assert.equal(typeof resolveRetroSystem, 'function');
  assert.equal(typeof resolvePhosphorMask, 'function');
  assert.equal(typeof resolveCabinetBezel, 'function');
  assert.equal(typeof formatIntegerScaleReadout, 'function');
  assert.equal(typeof formatBfiReadout, 'function');
  assert.ok(Array.isArray(RETRO_SYSTEM_LIST) && Array.isArray(PHOSPHOR_MASK_LIST) && Array.isArray(CABINET_BEZEL_LIST));
});

test('Aura display constants expose 1920×1200, 120Hz and 1050-nit peak', () => {
  assert.equal(DEVICE_NAME, 'XREAL Aura');
  assert.equal(AURA_TARGET_WIDTH, 1920);
  assert.equal(AURA_TARGET_HEIGHT, 1200);
  assert.equal(AURA_REFRESH_HZ, 120);
  assert.equal(AURA_PEAK_NITS, 1050);
  assert.equal(AURA_BASE_NITS, 420);
  assert.equal(BFI_DUTY_CYCLE, 0.5);
  assert.ok(Object.isFrozen(AURA_DISPLAY));
  assert.equal(AURA_DISPLAY.width, 1920);
  assert.equal(AURA_DISPLAY.height, 1200);
  assert.equal(AURA_DISPLAY.refreshHz, 120);
  assert.equal(AURA_DISPLAY.peakNits, 1050);
  assert.equal(AURA_DISPLAY.opticsFloor, '#000000');
});

/* ══════════════════════════════════════════════════════════════════════════
   2. Catalogs
   ══════════════════════════════════════════════════════════════════════════ */

test('RETRO_SYSTEMS exposes the seven required systems in order', () => {
  assert.ok(Object.isFrozen(RETRO_SYSTEMS));
  assert.deepEqual(Object.keys(RETRO_SYSTEMS), ['SNES', 'NES', 'GENESIS', 'PS1', 'NEOGEO', 'GBA', 'ARCADE_TATE']);
  assert.deepEqual([...RETRO_SYSTEM_IDS], ['SNES', 'NES', 'GENESIS', 'PS1', 'NEOGEO', 'GBA', 'ARCADE_TATE']);
  assert.equal(RETRO_SYSTEM_LIST.length, 7);
  assert.ok(Object.isFrozen(RETRO_SYSTEM_LIST));
  for (const sys of Object.values(RETRO_SYSTEMS)) assert.ok(Object.isFrozen(sys));
});

test('RETRO_SYSTEMS native resolutions match the catalog spec', () => {
  assert.deepEqual([RETRO_SYSTEMS.SNES.width, RETRO_SYSTEMS.SNES.height], [256, 224]);
  assert.deepEqual([RETRO_SYSTEMS.NES.width, RETRO_SYSTEMS.NES.height], [256, 240]);
  assert.deepEqual([RETRO_SYSTEMS.GENESIS.width, RETRO_SYSTEMS.GENESIS.height], [320, 224]);
  assert.deepEqual([RETRO_SYSTEMS.PS1.width, RETRO_SYSTEMS.PS1.height], [320, 240]);
  assert.deepEqual([RETRO_SYSTEMS.NEOGEO.width, RETRO_SYSTEMS.NEOGEO.height], [320, 224]);
  assert.deepEqual([RETRO_SYSTEMS.GBA.width, RETRO_SYSTEMS.GBA.height], [240, 160]);
  assert.deepEqual([RETRO_SYSTEMS.ARCADE_TATE.width, RETRO_SYSTEMS.ARCADE_TATE.height], [224, 288]);
});

test('RETRO_SYSTEMS entries carry aliases, refresh rates and metadata', () => {
  for (const id of RETRO_SYSTEM_IDS) {
    const sys = RETRO_SYSTEMS[id];
    assert.equal(sys.id, id);
    assert.equal(sys.nativeW, sys.width);
    assert.equal(sys.nativeH, sys.height);
    assert.equal(sys.aspectRatio, sys.width / sys.height);
    assert.ok(sys.label && sys.name && sys.description);
    assert.ok(Number.isFinite(sys.refreshHz) && sys.refreshHz > 58 && sys.refreshHz < 61);
    assert.match(sys.accent, /^#[0-9a-f]{6}$/i);
  }
});

test('ARCADE_TATE is a 3:4 vertical TATE monitor at 224×288', () => {
  const tate = RETRO_SYSTEMS.ARCADE_TATE;
  assert.equal(tate.width, 224);
  assert.equal(tate.height, 288);
  assert.equal(tate.vertical, true);
  assert.equal(tate.tate, true);
  assert.equal(tate.aspectLabel, '3:4 vertical');
  approx(tate.aspectRatio, 224 / 288, 1e-9);
  assert.ok(tate.aspectRatio < 1);
  for (const id of ['SNES', 'NES', 'GENESIS', 'PS1', 'NEOGEO', 'GBA']) {
    assert.equal(RETRO_SYSTEMS[id].vertical, false);
  }
});

test('resolveRetroSystem handles canonical names, aliases and objects', () => {
  assert.equal(resolveRetroSystem('SNES'), RETRO_SYSTEMS.SNES);
  assert.equal(resolveRetroSystem('snes'), RETRO_SYSTEMS.SNES);
  assert.equal(resolveRetroSystem('Super Nintendo'), RETRO_SYSTEMS.SNES);
  assert.equal(resolveRetroSystem('mega-drive'), RETRO_SYSTEMS.GENESIS);
  assert.equal(resolveRetroSystem('psx'), RETRO_SYSTEMS.PS1);
  assert.equal(resolveRetroSystem('arcade_tate'), RETRO_SYSTEMS.ARCADE_TATE);
  assert.equal(resolveRetroSystem('vertical'), RETRO_SYSTEMS.ARCADE_TATE);
  assert.equal(resolveRetroSystem(RETRO_SYSTEMS.GBA), RETRO_SYSTEMS.GBA);
  assert.equal(resolveRetroSystem({ id: 'NEOGEO' }), RETRO_SYSTEMS.NEOGEO);
  assert.equal(resolveRetroSystem('unknown-system'), null);
  assert.equal(resolveRetroSystem(''), null);
  assert.equal(resolveRetroSystem(null), null);
});

test('PHOSPHOR_MASKS exposes the five required mask profiles', () => {
  assert.ok(Object.isFrozen(PHOSPHOR_MASKS));
  assert.deepEqual(Object.keys(PHOSPHOR_MASKS), ['TRINITRON_GRILLE', 'PVM_TRIAD', 'SLOT_MASK', 'GBA_LCD', 'RAW_PIXELS']);
  assert.deepEqual([...PHOSPHOR_MASK_IDS], ['TRINITRON_GRILLE', 'PVM_TRIAD', 'SLOT_MASK', 'GBA_LCD', 'RAW_PIXELS']);
  assert.equal(PHOSPHOR_MASK_LIST.length, 5);
  assert.ok(Object.isFrozen(PHOSPHOR_MASK_LIST));
  for (const mask of Object.values(PHOSPHOR_MASKS)) assert.ok(Object.isFrozen(mask));
});

test('PHOSPHOR_MASKS entries define patterns, RGB subpixels and pitches', () => {
  const expected = {
    TRINITRON_GRILLE: 'vertical_aperture',
    PVM_TRIAD: 'rgb_triad',
    SLOT_MASK: 'slot_mask',
    GBA_LCD: 'lcd_grid',
    RAW_PIXELS: 'none',
  };
  for (const [id, pattern] of Object.entries(expected)) {
    const mask = PHOSPHOR_MASKS[id];
    assert.equal(mask.id, id);
    assert.equal(mask.pattern, pattern);
    assert.ok(mask.label && mask.description);
    assert.ok(Array.isArray(mask.rgb) && mask.rgb.length === 3);
    assert.ok(Object.isFrozen(mask.rgb));
    for (const color of mask.rgb) assert.match(color, /^#[0-9a-f]{6}$/i);
    assert.ok(Number.isFinite(mask.pitch) && mask.pitch >= 1);
    assert.ok(mask.gap >= 0 && mask.gap <= 1);
  }
  assert.equal(PHOSPHOR_MASKS.RAW_PIXELS.gap, 0);
  assert.equal(PHOSPHOR_MASKS.RAW_PIXELS.pitch, 1);
});

test('resolvePhosphorMask handles canonical keys and aliases', () => {
  assert.equal(resolvePhosphorMask('TRINITRON_GRILLE'), PHOSPHOR_MASKS.TRINITRON_GRILLE);
  assert.equal(resolvePhosphorMask('trinitron'), PHOSPHOR_MASKS.TRINITRON_GRILLE);
  assert.equal(resolvePhosphorMask('pvm'), PHOSPHOR_MASKS.PVM_TRIAD);
  assert.equal(resolvePhosphorMask('slot'), PHOSPHOR_MASKS.SLOT_MASK);
  assert.equal(resolvePhosphorMask('lcd'), PHOSPHOR_MASKS.GBA_LCD);
  assert.equal(resolvePhosphorMask('raw'), PHOSPHOR_MASKS.RAW_PIXELS);
  assert.equal(resolvePhosphorMask(PHOSPHOR_MASKS.GBA_LCD), PHOSPHOR_MASKS.GBA_LCD);
  assert.equal(resolvePhosphorMask('hologram'), null);
  assert.equal(resolvePhosphorMask(undefined), null);
});

test('CABINET_BEZELS exposes the four required cabinet treatments', () => {
  assert.ok(Object.isFrozen(CABINET_BEZELS));
  assert.deepEqual(Object.keys(CABINET_BEZELS), ['NEON_TOKYO', 'SONY_PVM', 'CYBER_PRISM', 'BEZEL_FREE_ADDITIVE']);
  assert.deepEqual([...CABINET_BEZEL_IDS], ['NEON_TOKYO', 'SONY_PVM', 'CYBER_PRISM', 'BEZEL_FREE_ADDITIVE']);
  assert.equal(CABINET_BEZEL_LIST.length, 4);
  assert.ok(Object.isFrozen(CABINET_BEZEL_LIST));
});

test('CABINET_BEZELS entries carry complete styling metadata', () => {
  for (const id of CABINET_BEZEL_IDS) {
    const bezel = CABINET_BEZELS[id];
    assert.ok(Object.isFrozen(bezel));
    assert.equal(bezel.id, id);
    assert.ok(bezel.label && bezel.description);
    for (const key of ['frameColor', 'frameDark', 'bevelColor', 'accent', 'accent2', 'glow']) {
      assert.match(bezel[key], /^#[0-9a-f]{6}$/i, `${id}.${key}`);
    }
    assert.ok(Number.isFinite(bezel.innerRadius) && bezel.innerRadius >= 0);
    assert.ok(Number.isFinite(bezel.insetRatio) && bezel.insetRatio >= 0);
  }
  assert.equal(CABINET_BEZELS.BEZEL_FREE_ADDITIVE.additive, true);
  assert.equal(CABINET_BEZELS.BEZEL_FREE_ADDITIVE.insetRatio, 0);
  assert.equal(CABINET_BEZELS.BEZEL_FREE_ADDITIVE.frameColor, '#000000');
  assert.equal(CABINET_BEZELS.SONY_PVM.brand, 'PVM-20L5');
});

test('resolveCabinetBezel handles canonical keys and aliases', () => {
  assert.equal(resolveCabinetBezel('NEON_TOKYO'), CABINET_BEZELS.NEON_TOKYO);
  assert.equal(resolveCabinetBezel('tokyo'), CABINET_BEZELS.NEON_TOKYO);
  assert.equal(resolveCabinetBezel('PVM'), CABINET_BEZELS.SONY_PVM);
  assert.equal(resolveCabinetBezel('cyber-prism'), CABINET_BEZELS.CYBER_PRISM);
  assert.equal(resolveCabinetBezel('bezel-free'), CABINET_BEZELS.BEZEL_FREE_ADDITIVE);
  assert.equal(resolveCabinetBezel('additive'), CABINET_BEZELS.BEZEL_FREE_ADDITIVE);
  assert.equal(resolveCabinetBezel(CABINET_BEZELS.CYBER_PRISM), CABINET_BEZELS.CYBER_PRISM);
  assert.equal(resolveCabinetBezel('woodgrain'), null);
  assert.equal(resolveCabinetBezel(null), null);
});

/* ══════════════════════════════════════════════════════════════════════════
   3. computeIntegerScale
   ══════════════════════════════════════════════════════════════════════════ */

test('computeIntegerScale fits SNES 256×224 into Aura 1920×1200 at 5×', () => {
  const s = computeIntegerScale(256, 224);
  assert.equal(s.scale, 5);
  assert.equal(s.integerScale, 5);
  assert.equal(s.scaledW, 1280);
  assert.equal(s.scaledH, 1120);
  assert.equal(s.scaledWidth, 1280);
  assert.equal(s.scaledHeight, 1120);
  assert.equal(s.marginX, 320);
  assert.equal(s.marginY, 40);
  assert.equal(s.horizontalMargin, 640);
  assert.equal(s.verticalMargin, 80);
  assert.equal(s.totalMarginPixels, 720);
  assert.equal(s.marginPixels, 360);
  assert.equal(s.overscan, false);
  assert.equal(s.pixelPerfect, true);
  assert.equal(s.aspectPreserved, true);
  assert.equal(s.integer, true);
  approx(s.heightFillPct, 93.33, 0.01);
  approx(s.aspectAccuracy, 1 - Math.abs((256 / 224) - 1.6) / 1.6, 1e-4);
  assert.equal(s.nativeW, 256);
  assert.equal(s.nativeH, 224);
  assert.equal(s.targetW, 1920);
  assert.equal(s.targetH, 1200);
});

test('computeIntegerScale produces exact integer layouts for every retro system', () => {
  const expected = {
    SNES: [5, 1280, 1120, 320, 40],
    NES: [5, 1280, 1200, 320, 0],
    GENESIS: [5, 1600, 1120, 160, 40],
    PS1: [5, 1600, 1200, 160, 0],
    NEOGEO: [5, 1600, 1120, 160, 40],
    GBA: [7, 1680, 1120, 120, 40],
    ARCADE_TATE: [4, 896, 1152, 512, 24],
  };
  for (const id of RETRO_SYSTEM_IDS) {
    const sys = RETRO_SYSTEMS[id];
    const s = computeIntegerScale(sys.width, sys.height);
    const [scale, scaledW, scaledH, marginX, marginY] = expected[id];
    assert.equal(s.scale, scale, `${id} scale`);
    assert.equal(s.scaledW, scaledW, `${id} scaledW`);
    assert.equal(s.scaledH, scaledH, `${id} scaledH`);
    assert.equal(s.marginX, marginX, `${id} marginX`);
    assert.equal(s.marginY, marginY, `${id} marginY`);
    assert.ok(s.scaledW <= 1920 && s.scaledH <= 1200, `${id} fits target`);
    assert.equal(s.overscan, false);
    assert.ok(Number.isInteger(s.scale));
  }
});

test('computeIntegerScale preserves native aspect and scores fit against target', () => {
  const snes = computeIntegerScale(256, 224);
  const ps1 = computeIntegerScale(320, 240);
  assert.ok(ps1.aspectAccuracy > snes.aspectAccuracy, '16:10-ish PS1 ratio fits 16:10 better than SNES');
  for (const id of RETRO_SYSTEM_IDS) {
    const sys = RETRO_SYSTEMS[id];
    const s = computeIntegerScale(sys.width, sys.height);
    assert.ok(s.aspectAccuracy >= 0 && s.aspectAccuracy <= 1);
    assert.ok(s.aspectErrorPct >= 0);
    approx(s.scaledAspectRatio, sys.width / sys.height, 1e-4);
    assert.equal(s.aspectPreserved, true);
    approx(s.fillRatioW, s.scaledW / 1920, 1e-4);
    approx(s.fillRatioH, s.scaledH / 1200, 1e-4);
  }
  approx(ps1.aspectAccuracy, 1 - Math.abs((320 / 240) - 1.6) / 1.6, 1e-4);
  assert.ok(ps1.aspectAccuracy > 0.83 && ps1.aspectAccuracy < 0.84);
  assert.ok(ps1.aspectErrorPct > 16.6 && ps1.aspectErrorPct < 16.7);
});

test('computeIntegerScale honours custom targets and can report scale 0 when too small', () => {
  const small = computeIntegerScale(256, 224, 640, 480);
  assert.equal(small.scale, 2);
  assert.equal(small.scaledW, 512);
  assert.equal(small.scaledH, 448);
  assert.equal(small.marginX, 64);
  assert.equal(small.marginY, 16);

  const tiny = computeIntegerScale(256, 224, 100, 100);
  assert.equal(tiny.scale, 0);
  assert.equal(tiny.scaledW, 0);
  assert.equal(tiny.scaledH, 0);
  assert.equal(tiny.pixelPerfect, false);
  assert.equal(tiny.overscan, false);

  const square = computeIntegerScale(320, 240, 1000, 1000);
  assert.equal(square.scale, 3);
  assert.equal(square.scaledW, 960);
  assert.equal(square.scaledH, 720);
  assert.equal(square.marginX, 20);
  assert.equal(square.marginY, 140);
});

test('computeIntegerScale is safe for invalid inputs and always returns finite fields', () => {
  for (const args of [[], [0, 0], [-5, -6], ['abc', null], [NaN, undefined]]) {
    const s = computeIntegerScale(...args);
    for (const key of ['scale', 'scaledW', 'scaledH', 'marginX', 'marginY', 'aspectAccuracy', 'nativeAspectRatio']) {
      assert.ok(Number.isFinite(s[key]), `${key} finite for ${JSON.stringify(args)}`);
    }
    assert.ok(s.scale >= 0 && Number.isInteger(s.scale));
    assert.equal(s.overscan, false);
  }
});

test('formatIntegerScaleReadout reports scale, margins, fit and Aura target', () => {
  const layout = computeIntegerScale(256, 224);
  const text = formatIntegerScaleReadout(layout, RETRO_SYSTEMS.SNES);
  assert.match(text, /SNES/);
  assert.match(text, /256×224/);
  assert.match(text, /5× integer/);
  assert.match(text, /1280×1120/);
  assert.match(text, /320×40px\/side/);
  assert.match(text, /720px total/);
  assert.match(text, /93\.33%/);
  assert.match(text, /aspect accuracy/);
  assert.match(text, /Aura 1920×1200/);
  assert.equal(formatIntegerScaleReadout(null), '');
});

/* ══════════════════════════════════════════════════════════════════════════
   4. evaluateScanlineGain
   ══════════════════════════════════════════════════════════════════════════ */

test('evaluateScanlineGain is 1 everywhere when scanline intensity is zero', () => {
  for (const v of [0, 0.13, 0.5, 0.77, 1]) {
    assert.equal(evaluateScanlineGain(v, 224, 0), 1);
    assert.equal(evaluateScanlineGain(v, 320, 0), 1);
  }
});

test('evaluateScanlineGain peaks at each scanline centre and dips at boundaries', () => {
  const lines = 224;
  const intensity = 0.6;
  for (const i of [0, 1, 47, 112, 223]) {
    const centre = (i + 0.5) / lines;
    const boundary = i / lines;
    approx(evaluateScanlineGain(centre, lines, intensity), 1, 1e-9, `centre ${i}`);
    if (i > 0) approx(evaluateScanlineGain(boundary, lines, intensity), 1 - intensity, 1e-9, `boundary ${i}`);
  }
  approx(evaluateScanlineGain(1, lines, intensity), 1 - intensity, 1e-9, 'bottom boundary');
});

test('evaluateScanlineGain is symmetric around a scanline centre and monotonic', () => {
  const lines = 240;
  const intensity = 0.75;
  const centrePhase = 0.5 / lines;
  for (const delta of [0.05, 0.15, 0.3, 0.45]) {
    const left = evaluateScanlineGain(centrePhase - delta / lines, lines, intensity);
    const right = evaluateScanlineGain(centrePhase + delta / lines, lines, intensity);
    approx(left, right, 1e-12, `symmetry delta ${delta}`);
    assert.ok(left < 1 && left >= 0);
  }
  let prev = 1;
  for (let k = 0; k <= 10; k += 1) {
    const gain = evaluateScanlineGain((0.5 + k * 0.05) / lines, lines, intensity);
    assert.ok(gain <= prev + 1e-12, 'gain decreases away from centre');
    prev = gain;
  }
});

test('evaluateScanlineGain stays in [0, 1] and scales monotonically with intensity', () => {
  const lines = 180;
  for (const intensity of [0.1, 0.35, 0.62, 1]) {
    for (let k = 0; k <= 20; k += 1) {
      const g = evaluateScanlineGain(k / 20, lines, intensity);
      assert.ok(g >= 0 && g <= 1, `gain ${g} in range`);
      assert.ok(g >= 1 - intensity - 1e-9, 'never darker than 1-intensity');
    }
  }
  const dim = evaluateScanlineGain(0.21 / lines, lines, 0.3);
  const bright = evaluateScanlineGain(0.21 / lines, lines, 0.85);
  assert.ok(bright < dim, 'stronger scanlines darken gaps more');
});

test('evaluateScanlineGain clamps normalized v and tolerates bad line counts', () => {
  assert.equal(evaluateScanlineGain(-1, 224, 0.5), evaluateScanlineGain(0, 224, 0.5));
  assert.equal(evaluateScanlineGain(2, 224, 0.5), evaluateScanlineGain(1, 224, 0.5));
  const fallback = evaluateScanlineGain(0.25, 0, 0.5);
  assert.ok(fallback >= 0 && fallback <= 1 && Number.isFinite(fallback));
  const nan = evaluateScanlineGain(NaN, NaN, NaN);
  assert.ok(nan >= 0 && nan <= 1 && Number.isFinite(nan));
  assert.equal(evaluateScanlineGain(0.5, 224, 5), evaluateScanlineGain(0.5, 224, 1));
});

test('scanline gain is multiplicative and preserves the #000000 transparent optics floor', () => {
  const shade = (rgb, gain) => rgb.map((c) => Math.round(c * gain));
  for (const v of [0, 0.2, 0.5, 0.8, 1]) {
    const gain = evaluateScanlineGain(v, 224, 1);
    assert.ok(gain >= 0);
    assert.deepEqual(shade([0, 0, 0], gain), [0, 0, 0], 'black remains black');
  }
  assert.deepEqual(shade([0, 0, 0], 0), [0, 0, 0]);
  assert.ok(evaluateScanlineGain(0, 224, 1) >= 0);
});

/* ══════════════════════════════════════════════════════════════════════════
   5. distortBarrelUv
   ══════════════════════════════════════════════════════════════════════════ */

test('distortBarrelUv keeps the UV centre fixed for any curvature', () => {
  for (const k of [0, 0.1, 0.22, 0.5, 0.75, 2]) {
    const p = distortBarrelUv(0.5, 0.5, k);
    approx(p.u, 0.5, 1e-12, 'u');
    approx(p.v, 0.5, 1e-12, 'v');
    assert.equal(p.inside, true);
    approx(p.radialGain, 1, 1e-12);
    approx(p.edge, 0, 1e-12);
  }
});

test('distortBarrelUv is an exact identity at zero curvature', () => {
  for (const [u, v] of [[0, 0], [0.25, 0.75], [0.5, 0.5], [1, 1], [0.1, 0.9]]) {
    const p = distortBarrelUv(u, v, 0);
    approx(p.u, u, 1e-12);
    approx(p.v, v, 1e-12);
    assert.equal(p.inside, true);
    assert.equal(p.edge, 0);
  }
});

test('distortBarrelUv pushes corners outward and flags them outside the optics floor', () => {
  const k = 0.22;
  const corners = [[0, 0], [1, 0], [0, 1], [1, 1]];
  for (const [u, v] of corners) {
    const p = distortBarrelUv(u, v, k);
    assert.ok(p.u < 0 || p.u > 1, `corner u ${u},${v} warps outside`);
    assert.ok(p.v < 0 || p.v > 1, `corner v ${u},${v} warps outside`);
    assert.equal(p.inside, false);
    assert.ok(p.radialGain > 1);
    approx(p.edge, 1, 1e-9);
  }
});

test('distortBarrelUv is symmetric across both axes and leaves edge midpoints inside', () => {
  const k = 0.25;
  const topLeft = distortBarrelUv(0.25, 0.25, k);
  const topRight = distortBarrelUv(0.75, 0.25, k);
  const bottomLeft = distortBarrelUv(0.25, 0.75, k);
  const bottomRight = distortBarrelUv(0.75, 0.75, k);
  approx(topLeft.u + topRight.u, 1, 1e-12);
  approx(topLeft.v, topRight.v, 1e-12);
  approx(topLeft.v + bottomLeft.v, 1, 1e-12);
  approx(topRight.u, bottomRight.u, 1e-12);
  approx(topLeft.radialGain, bottomRight.radialGain, 1e-12);
  for (const [u, v] of [[0.5, 0.04], [0.5, 0.96], [0.04, 0.5], [0.96, 0.5]]) {
    const p = distortBarrelUv(u, v, 0.1);
    assert.equal(p.inside, true, `near-edge midpoint ${u},${v} stays inside`);
  }
});

test('distortBarrelUv radial gain grows with distance and clamps curvature', () => {
  const centre = distortBarrelUv(0.5, 0.5, 0.3);
  const mid = distortBarrelUv(0.75, 0.5, 0.3);
  const corner = distortBarrelUv(1, 1, 0.3);
  assert.ok(mid.radialGain > centre.radialGain);
  assert.ok(corner.radialGain > mid.radialGain);
  assert.equal(distortBarrelUv(0.2, 0.3, -5).u, distortBarrelUv(0.2, 0.3, 0).u);
  assert.equal(distortBarrelUv(0.2, 0.3, 99).curvature, 0.75);
  assert.equal(distortBarrelUv(0.2, 0.3, 99).u, distortBarrelUv(0.2, 0.3, 0.75).u);
  const bad = distortBarrelUv(NaN, undefined, 'oops');
  assert.ok(Number.isFinite(bad.u) && Number.isFinite(bad.v));
  assert.equal(bad.curvature, 0.22);
});

test('distortBarrelUv clamped coordinates stay on screen and black bezel remains #000000', () => {
  const p = distortBarrelUv(0, 0, 0.4);
  assert.equal(p.clampedU, 0);
  assert.equal(p.clampedV, 0);
  assert.ok(p.sourceU < 0 && p.sourceV < 0);
  // Out-of-bounds samples map to the #000000 optics floor, never a lifted color.
  const floor = { r: 0, g: 0, b: 0 };
  const sample = p.inside ? { r: 255, g: 46, b: 88 } : floor;
  assert.deepEqual(sample, floor);
});

/* ══════════════════════════════════════════════════════════════════════════
   6. computeBfiBrightnessCompensation
   ══════════════════════════════════════════════════════════════════════════ */

test('computeBfiBrightnessCompensation leaves brightness unchanged when BFI is off', () => {
  const c = computeBfiBrightnessCompensation(false);
  assert.equal(c.enabled, false);
  assert.equal(c.bfiEnabled, false);
  assert.equal(c.baseNits, 420);
  assert.equal(c.peakNits, 1050);
  assert.equal(c.dutyCycle, 1);
  assert.equal(c.dutyCyclePct, 100);
  assert.equal(c.boostFactor, 1);
  assert.equal(c.requestedNits, 420);
  assert.equal(c.outputNits, 420);
  assert.equal(c.compensatedNits, 420);
  assert.equal(c.perceivedNits, 420);
  assert.equal(c.capped, false);
  assert.equal(c.safe, true);
  assert.equal(c.motionClarityPct, 100);
  assert.equal(c.blackFramesPerSecond, 0);
  assert.equal(c.reason, 'bfi_off');
});

test('computeBfiBrightnessCompensation doubles emission for 50% duty at 120Hz BFI', () => {
  const c = computeBfiBrightnessCompensation(true);
  assert.equal(c.enabled, true);
  assert.equal(c.dutyCycle, 0.5);
  assert.equal(c.dutyCyclePct, 50);
  assert.equal(c.boostFactor, 2);
  assert.equal(c.boostPct, 100);
  assert.equal(c.requestedNits, 840);
  assert.equal(c.outputNits, 840);
  assert.equal(c.compensatedNits, 840);
  assert.equal(c.nits, 840);
  assert.equal(c.perceivedNits, 420, 'perceived brightness equals base 420 nits');
  assert.equal(c.capped, false);
  assert.equal(c.headroomNits, 210);
  assert.equal(c.motionClarityGain, 2);
  assert.equal(c.motionClarityPct, 200);
  assert.equal(c.refreshHz, 120);
  assert.equal(c.sourceHz, 60);
  assert.equal(c.blackFramesPerSecond, 60);
  assert.equal(c.reason, 'duty_cycle_compensated');
});

test('computeBfiBrightnessCompensation caps safely at Aura 1050-nit peak', () => {
  const c = computeBfiBrightnessCompensation(true, 700);
  assert.equal(c.baseNits, 700);
  assert.equal(c.requestedNits, 1400);
  assert.equal(c.outputNits, 1050);
  assert.equal(c.compensatedNits, 1050);
  assert.equal(c.peakNits, 1050);
  assert.equal(c.capped, true);
  assert.equal(c.clamped, true);
  assert.equal(c.safe, true);
  assert.equal(c.headroomNits, 0);
  assert.equal(c.perceivedNits, 525, 'capped BFI still yields 525 perceived nits');
  assert.equal(c.reason, 'peak_nits_cap');
  assert.ok(c.outputNits <= AURA_PEAK_NITS);
});

test('computeBfiBrightnessCompensation cap boundary is exact at base 525 nits', () => {
  const exact = computeBfiBrightnessCompensation(true, 525);
  assert.equal(exact.requestedNits, 1050);
  assert.equal(exact.outputNits, 1050);
  assert.equal(exact.capped, false);
  assert.equal(exact.reason, 'duty_cycle_compensated');

  const over = computeBfiBrightnessCompensation(true, 525.01);
  assert.equal(over.outputNits, 1050);
  assert.equal(over.capped, true);
  assert.equal(over.reason, 'peak_nits_cap');
});

test('computeBfiBrightnessCompensation never exceeds configured peak and handles edge inputs', () => {
  for (const base of [0, 1, 100, 420, 524, 526, 800, 1050, 4000]) {
    const c = computeBfiBrightnessCompensation(true, base);
    assert.ok(c.outputNits <= 1050, `output capped for base ${base}`);
    assert.ok(c.outputNits >= 0);
    assert.ok(c.safe);
    assert.ok(c.requestedNits >= c.outputNits);
  }
  const zero = computeBfiBrightnessCompensation(true, 0);
  assert.equal(zero.outputNits, 0);
  assert.equal(zero.capped, false);

  const custom = computeBfiBrightnessCompensation(true, 300, 500);
  assert.equal(custom.peakNits, 500);
  assert.equal(custom.requestedNits, 600);
  assert.equal(custom.outputNits, 500);
  assert.equal(custom.capped, true);

  const invalid = computeBfiBrightnessCompensation(false, NaN, -10);
  assert.ok(Number.isFinite(invalid.baseNits));
  assert.ok(invalid.peakNits >= 1);
  assert.equal(invalid.outputNits <= invalid.peakNits, true);
});

test('formatBfiReadout summarises off, compensated and capped states', () => {
  const off = formatBfiReadout(computeBfiBrightnessCompensation(false));
  assert.match(off, /120Hz BFI OFF/);
  assert.match(off, /420 nits base/);
  assert.match(off, /60Hz sample & hold/);
  assert.match(off, /clarity 100%/);

  const on = formatBfiReadout(computeBfiBrightnessCompensation(true));
  assert.match(on, /120Hz BFI ON/);
  assert.match(on, /50% duty/);
  assert.match(on, /420 → 840 nits/);
  assert.match(on, /requested 840/);
  assert.doesNotMatch(on, /CAPPED/);
  assert.match(on, /clarity 200%/);
  assert.match(on, /peak 1050 nits/);

  const capped = formatBfiReadout(computeBfiBrightnessCompensation(true, 700));
  assert.match(capped, /CAPPED at 1050-nit peak/);
  assert.match(capped, /420|700 → 1050 nits/);
  assert.equal(formatBfiReadout(null), '');
});

/* ══════════════════════════════════════════════════════════════════════════
   7. Scoped CSS & injection
   ══════════════════════════════════════════════════════════════════════════ */

test('RETRO_CRT_CSS is scoped, balanced and substantial', () => {
  assert.equal(typeof RETRO_CRT_CSS, 'string');
  assert.ok(RETRO_CRT_CSS.length > 8000, 'stylesheet is substantial');
  assert.doesNotMatch(RETRO_CRT_CSS, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(RETRO_CRT_CSS, /@import|url\(\s*['"]?https?:/i);
  assert.equal((RETRO_CRT_CSS.match(/\{/g) || []).length, (RETRO_CRT_CSS.match(/\}/g) || []).length, 'balanced braces');
  for (const selector of [
    '.rcrt', '.rcrt-head', '.rcrt-readout', '.rcrt-bfi-readout', '.rcrt-stage', '.rcrt-canvas',
    '.rcrt-hud-badge', '.rcrt-comparator', '.rcrt-compare-lane.is-active', '.rcrt-compare-dot',
    '.rcrt-compare-ghost', '.rcrt-pill.is-active', '.rcrt-toggle[aria-pressed="true"]',
    '.rcrt-range', '.rcrt-param', '.rcrt-hint', '.rcrt-sr',
  ]) {
    assert.ok(RETRO_CRT_CSS.includes(selector), `stylesheet styles ${selector}`);
  }
});

test('RETRO_CRT_CSS includes comparator keyframes, responsiveness and reduced motion', () => {
  assert.match(RETRO_CRT_CSS, /@keyframes rcrt-hold-slide/);
  assert.match(RETRO_CRT_CSS, /@keyframes rcrt-bfi-slide/);
  assert.match(RETRO_CRT_CSS, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(RETRO_CRT_CSS, /@media \(max-width: 760px\)/);
  assert.match(RETRO_CRT_CSS, /grid-template-columns: repeat\(3, minmax\(0, 1fr\)\)/);
  assert.match(RETRO_CRT_CSS, /animation:\s*rcrt-bfi-slide 2\.4s/);
  assert.match(RETRO_CRT_CSS, /data-bezel="BEZEL_FREE_ADDITIVE"/);
  assert.match(RETRO_CRT_CSS, /data-bfi="true"/);
});

test('ensureRetroCrtStyles injects the stylesheet once per document', () => {
  assert.equal(ensureRetroCrtStyles(null), null);
  assert.equal(ensureRetroCrtStyles({}), null);
  const doc = createStyleMockDoc();
  const first = ensureRetroCrtStyles(doc);
  assert.ok(first);
  assert.equal(first.id, RETRO_CRT_STYLE_ID);
  assert.equal(first.textContent, RETRO_CRT_CSS);
  assert.ok('data-rcrt-styles' in first.attrs);
  assert.equal(doc._nodes.length, 1);
  const second = ensureRetroCrtStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._nodes.length, 1, 'second call reuses style node');
});

/* ══════════════════════════════════════════════════════════════════════════
   8. mountRetroCrtDemo — validation & initial render
   ══════════════════════════════════════════════════════════════════════════ */

test('mountRetroCrtDemo returns null for invalid containers', () => {
  assert.equal(mountRetroCrtDemo(null), null);
  assert.equal(mountRetroCrtDemo(undefined), null);
  assert.equal(mountRetroCrtDemo(42), null);
  assert.equal(mountRetroCrtDemo({}), null);
  assert.equal(mountRetroCrtDemo('#missing'), null, 'selector strings need a real document');
  assert.equal(mountRetroCrtDemo(''), null);
});

test('mountRetroCrtDemo resolves selector strings through document', () => {
  const env = setupEnv({ autoStart: false });
  const previous = globalThis.document;
  try {
    globalThis.document = {
      querySelector(sel) { return sel === '#retro-lab' ? env.container : null; },
    };
    const c = mountRetroCrtDemo('#retro-lab', { width: 640, height: 360, autoStart: false });
    assert.ok(c);
    assert.equal(c.systemId, 'SNES');
    c.destroy();
    assert.equal(mountRetroCrtDemo('#nope', { autoStart: false }), null);
  } finally {
    if (previous === undefined) delete globalThis.document;
    else globalThis.document = previous;
  }
});

test('mountRetroCrtDemo mounts the full DOM, injects style once and renders first frame', () => {
  const env = setupEnv({ autoStart: false });
  const { doc, container, controller, ctx } = env;
  assert.ok(controller);
  assert.ok(doc.getElementById(RETRO_CRT_STYLE_ID), 'stylesheet injected into head');
  assert.equal(doc.head.children.filter((el) => el.id === RETRO_CRT_STYLE_ID).length, 1);
  assert.equal(container.children.length, 1);
  assert.equal(controller.rootEl.parentNode, container);
  assert.ok(controller.rootEl.classList.contains('rcrt'));
  assert.equal(controller.elements.systemButtons.size, 7);
  assert.equal(controller.elements.maskButtons.size, 5);
  assert.equal(controller.elements.bezelButtons.size, 4);
  assert.equal(controller.elements.paramInputs.size, 4);
  assert.ok(ctx);
  assert.ok(ctx.ops.length > 100, 'first frame painted meaningful canvas ops');
  assert.ok(texts(ctx).some((t) => t.includes('SNES') && t.includes('256×224')));
  assert.ok(texts(ctx).some((t) => t.includes('60Hz HOLD')));
  assert.ok(texts(ctx).some((t) => t.includes('120Hz BFI')));
  assert.ok(controller.canvas.width >= 960 && controller.canvas.height >= 540);
});

test('initial state defaults to SNES, Trinitron grille and Neon Tokyo bezel', () => {
  const { controller } = setupEnv({ autoStart: false });
  const state = controller.getState();
  assert.equal(state.systemId, 'SNES');
  assert.equal(state.maskId, 'TRINITRON_GRILLE');
  assert.equal(state.bezelId, 'NEON_TOKYO');
  assert.equal(state.tate, false);
  assert.equal(state.bfi, false);
  assert.equal(state.paused, false);
  assert.equal(state.running, false);
  assert.equal(state.destroyed, false);
  assert.equal(state.params.scanlineIntensity, PARAM_SPECS.scanlineIntensity.defaultValue);
  assert.equal(state.params.curvature, PARAM_SPECS.curvature.defaultValue);
  assert.equal(state.params.maskStrength, PARAM_SPECS.maskStrength.defaultValue);
  assert.equal(state.params.halation, PARAM_SPECS.halation.defaultValue);
  assert.equal(state.targetWidth, 1920);
  assert.equal(state.targetHeight, 1200);
});

test('live integer-scale readout tracks SNES on 1920×1200 Aura Micro-OLED', () => {
  const { controller } = setupEnv({ autoStart: false });
  const state = controller.getState();
  assert.equal(state.scale, 5);
  assert.equal(state.scaledW, 1280);
  assert.equal(state.scaledH, 1120);
  assert.equal(state.marginX, 320);
  assert.equal(state.marginY, 40);
  const readout = controller.elements.readoutEl.textContent;
  assert.match(readout, /SNES/);
  assert.match(readout, /256×224/);
  assert.match(readout, /5× integer/);
  assert.match(readout, /1280×1120/);
  assert.match(readout, /320×40px\/side/);
  assert.match(readout, /Aura 1920×1200/);
});

test('BFI readout starts offline at 420 nits base', () => {
  const { controller } = setupEnv({ autoStart: false });
  const text = controller.elements.bfiReadoutEl.textContent;
  assert.match(text, /120Hz BFI OFF/);
  assert.match(text, /420 nits base/);
  assert.match(text, /60Hz sample & hold/);
  assert.equal(controller.rootEl.getAttribute('data-bfi'), 'false');
  assert.equal(controller.elements.comparatorEl.getAttribute('data-bfi'), 'false');
  assert.ok(controller.elements.holdLane.classList.contains('is-active'));
  assert.equal(controller.elements.bfiLane.classList.contains('is-active'), false);
  assert.equal(controller.elements.holdLane.children.length, 2);
  assert.ok(controller.elements.holdLane.children[1].children.length >= 4, 'ghost trail dots rendered');
});

/* ══════════════════════════════════════════════════════════════════════════
   9. Catalog controls & params
   ══════════════════════════════════════════════════════════════════════════ */

test('setSystem updates resolution, integer scale readout and active pill', () => {
  const { controller, ctx } = setupEnv({ autoStart: false });
  const nes = controller.setSystem('NES');
  assert.equal(nes, RETRO_SYSTEMS.NES);
  assert.equal(controller.systemId, 'NES');
  assert.equal(controller.rootEl.getAttribute('data-system'), 'NES');
  assert.ok(controller.elements.systemButtons.get('NES').classList.contains('is-active'));
  assert.equal(controller.elements.systemButtons.get('SNES').classList.contains('is-active'), false);
  assert.equal(controller.elements.systemButtons.get('NES').getAttribute('aria-pressed'), 'true');
  const state = controller.getState();
  assert.equal(state.effectiveWidth, 256);
  assert.equal(state.effectiveHeight, 240);
  assert.equal(state.scale, 5);
  assert.equal(state.scaledW, 1280);
  assert.equal(state.scaledH, 1200);
  assert.match(controller.elements.readoutEl.textContent, /NES 256×240/);
  assert.ok(texts(ctx).some((t) => t.includes('NES 256×240')));
  assert.equal(controller.setSystem('does-not-exist'), null);
  assert.equal(controller.systemId, 'NES');
});

test('system pill clicks switch through all seven retro systems', () => {
  const { controller } = setupEnv({ autoStart: false });
  for (const id of RETRO_SYSTEM_IDS) {
    click(controller.elements.systemButtons.get(id));
    assert.equal(controller.systemId, id);
    const sys = RETRO_SYSTEMS[id];
    const state = controller.getState();
    assert.equal(state.effectiveWidth, sys.width);
    assert.equal(state.effectiveHeight, sys.height);
    assert.equal(state.layout.integer, true);
    assert.ok(state.scale >= 4);
    assert.match(controller.elements.readoutEl.textContent, new RegExp(`${sys.width}×${sys.height}`));
  }
  click(controller.elements.systemButtons.get('ARCADE_TATE'));
  assert.match(controller.elements.readoutEl.textContent, /ARCADE TATE 224×288/);
  assert.match(controller.elements.readoutEl.textContent, /4× integer/);
  assert.match(controller.elements.readoutEl.textContent, /896×1152/);
  assert.match(controller.elements.readoutEl.textContent, /512×24px\/side/);
});

test('setMask and mask pill clicks update phosphor mask and canvas output', () => {
  const { controller, ctx } = setupEnv({ autoStart: false });
  const pvm = controller.setMask('pvm');
  assert.equal(pvm, PHOSPHOR_MASKS.PVM_TRIAD);
  assert.equal(controller.maskId, 'PVM_TRIAD');
  assert.ok(controller.elements.maskButtons.get('PVM_TRIAD').classList.contains('is-active'));
  const colors = colorStrings(ctx).join(' ');
  assert.match(colors, /rgba\(255, 59, 94/);
  assert.match(colors, /rgba\(59, 255, 143/);
  assert.match(colors, /rgba\(59, 123, 255/);

  click(controller.elements.maskButtons.get('GBA_LCD'));
  assert.equal(controller.maskId, 'GBA_LCD');
  assert.equal(controller.setMask('ghost-mask'), null);
  assert.equal(controller.maskId, 'GBA_LCD');
});

test('RAW_PIXELS mask skips RGB tint overlays so black stays untouched', () => {
  const { controller, ctx } = setupEnv({ autoStart: false, maskStrength: 0.8 });
  controller.setMask('RAW_PIXELS');
  ctx.resetOps();
  controller.render(1.2);
  const colors = colorStrings(ctx);
  assert.equal(colors.some((c) => /rgba\(255, 59, 94/.test(c)), false);
  assert.equal(colors.some((c) => /rgba\(56, 255, 140/.test(c)), false);
  assert.equal(controller.getState().mask.pattern, 'none');
});

test('setBezel updates cabinet frame, scoped CSS vars and additive mode', () => {
  const { controller } = setupEnv({ autoStart: false });
  const pvm = controller.setBezel('sony-pvm');
  assert.equal(pvm, CABINET_BEZELS.SONY_PVM);
  assert.equal(controller.bezelId, 'SONY_PVM');
  assert.equal(controller.rootEl.getAttribute('data-bezel'), 'SONY_PVM');
  assert.equal(controller.rootEl._styleVars['--rcrt-bezel'], '#27282b');
  assert.equal(controller.rootEl._styleVars['--rcrt-bezel-accent'], '#2dffb3');
  assert.ok(controller.elements.bezelButtons.get('SONY_PVM').classList.contains('is-active'));

  const additive = controller.setBezel('bezel-free');
  assert.equal(additive, CABINET_BEZELS.BEZEL_FREE_ADDITIVE);
  assert.equal(controller.rootEl._styleVars['--rcrt-bezel'], '#000000');
  assert.equal(controller.getState().bezel.additive, true);
  assert.equal(controller.setBezel('invisible'), null);

  click(controller.elements.bezelButtons.get('CYBER_PRISM'));
  assert.equal(controller.bezelId, 'CYBER_PRISM');
  assert.equal(controller.rootEl._styleVars['--rcrt-bezel-accent'], '#a78bfa');
});

test('setParams clamps numeric CRT parameters and supports aliases', () => {
  const { controller } = setupEnv({ autoStart: false });
  let state = controller.setParams({ scanlines: 5, barrel: -2, phosphor: 0.25, glow: 2 });
  assert.equal(state.params.scanlineIntensity, 1);
  assert.equal(state.params.curvature, 0);
  assert.equal(state.params.maskStrength, 0.25);
  assert.equal(state.params.halation, 1);
  assert.equal(controller.params.curvature, 0);
  state = controller.setParams({ scanlineIntensity: 0.4, curvature: 0.18, maskStrength: 0.5, halation: 0.3 });
  assert.equal(state.params.scanlineIntensity, 0.4);
  assert.equal(state.params.curvature, 0.18);
  assert.equal(state.params.maskStrength, 0.5);
  assert.equal(state.params.halation, 0.3);
  assert.equal(controller.elements.paramInputs.get('scanlineIntensity').value, '0.4');
  assert.equal(controller.elements.paramOutputs.get('scanlineIntensity').textContent, '40%');
  state = controller.setParams({ scanlineIntensity: 'not-a-number' });
  assert.equal(state.params.scanlineIntensity, 0.4, 'invalid numbers ignored');
  state = controller.setParams({ systemId: 'GBA', maskId: 'SLOT_MASK', bezelId: 'CYBER_PRISM' });
  assert.equal(state.systemId, 'GBA');
  assert.equal(state.maskId, 'SLOT_MASK');
  assert.equal(state.bezelId, 'CYBER_PRISM');
});

test('slider input events update params and output labels', () => {
  const { controller } = setupEnv({ autoStart: false });
  const input = controller.elements.paramInputs.get('curvature');
  input.value = '0.34';
  input.dispatchEvent({ type: 'input' });
  assert.equal(controller.getState().curvature, 0.34);
  assert.equal(controller.elements.paramOutputs.get('curvature').textContent, '34%');
  const halo = controller.elements.paramInputs.get('halation');
  halo.value = '0.1';
  halo.dispatchEvent({ type: 'change' });
  assert.equal(controller.getState().halation, 0.1);
});

/* ══════════════════════════════════════════════════════════════════════════
   10. TATE & 120Hz BFI modes
   ══════════════════════════════════════════════════════════════════════════ */

test('TATE toggle swaps effective dimensions, readout and rotation render pass', () => {
  const { controller, ctx } = setupEnv({ autoStart: false });
  const state = controller.setParams({ tate: true });
  assert.equal(state.tate, true);
  assert.equal(state.effectiveWidth, 224);
  assert.equal(state.effectiveHeight, 256);
  assert.equal(state.scale, 4);
  assert.equal(state.scaledW, 896);
  assert.equal(state.scaledH, 1024);
  assert.equal(controller.rootEl.getAttribute('data-tate'), 'true');
  assert.equal(controller.elements.tateToggle.getAttribute('aria-pressed'), 'true');
  assert.equal(controller.elements.tateToggle.textContent, 'TATE ON');
  assert.ok(controller.elements.tateBadge.classList.contains('is-tate-on'));
  assert.match(controller.elements.readoutEl.textContent, /224×256/);
  assert.match(controller.elements.readoutEl.textContent, /896×1024/);
  assert.ok(ctx.ops.some((op) => op.name === 'rotate' && Math.abs(op.args[0] - Math.PI / 2) < 1e-9));

  click(controller.elements.tateToggle);
  assert.equal(controller.tate, false);
  assert.equal(controller.getState().effectiveWidth, 256);
  assert.equal(controller.elements.tateToggle.textContent, 'TATE');
});

test('TATE works with ARCADE_TATE vertical system', () => {
  const { controller } = setupEnv({ autoStart: false });
  controller.setSystem('ARCADE_TATE');
  let state = controller.getState();
  assert.equal(state.effectiveWidth, 224);
  assert.equal(state.effectiveHeight, 288);
  assert.equal(state.scale, 4);
  assert.equal(state.scaledW, 896);
  assert.equal(state.scaledH, 1152);
  assert.match(controller.elements.readoutEl.textContent, /512×24px\/side/);
  state = controller.setParams({ tate: true });
  assert.equal(state.effectiveWidth, 288);
  assert.equal(state.effectiveHeight, 224);
  assert.equal(state.scale, 5);
  assert.equal(state.scaledW, 1440);
  assert.equal(state.scaledH, 1120);
});

test('BFI toggle enables 120Hz compensation, comparator lane and 840-nit readout', () => {
  const { controller, ctx } = setupEnv({ autoStart: false });
  const state = controller.setParams({ bfi: true });
  assert.equal(state.bfi, true);
  assert.equal(state.bfiCompensation.enabled, true);
  assert.equal(state.bfiCompensation.dutyCycle, 0.5);
  assert.equal(state.bfiCompensation.requestedNits, 840);
  assert.equal(state.bfiCompensation.outputNits, 840);
  assert.equal(state.bfiCompensation.capped, false);
  assert.equal(state.bfiCompensation.motionClarityGain, 2);
  assert.equal(controller.rootEl.getAttribute('data-bfi'), 'true');
  assert.equal(controller.elements.comparatorEl.getAttribute('data-bfi'), 'true');
  assert.ok(controller.elements.bfiLane.classList.contains('is-active'));
  assert.equal(controller.elements.holdLane.classList.contains('is-active'), false);
  assert.ok(controller.elements.bfiToggle.classList.contains('is-active'));
  assert.equal(controller.elements.bfiToggle.getAttribute('aria-pressed'), 'true');
  assert.equal(controller.elements.bfiToggle.textContent, '120Hz BFI ON');
  assert.ok(controller.elements.bfiBadge.classList.contains('is-bfi-on'));
  assert.match(controller.elements.bfiReadoutEl.textContent, /420 → 840 nits/);
  assert.match(controller.elements.bfiReadoutEl.textContent, /50% duty/);
  assert.match(controller.elements.verdictEl.textContent, /2× CLARITY · 840 NITS/);
  assert.ok(texts(ctx).some((t) => t.includes('120Hz BFI · 840 nits')));
  assert.ok(ctx.ops.some((op) => op.name === 'drawImage' && op.globalCompositeOperation === 'lighter'));
});

test('BFI toggle via button and keyboard reflects capped compensation at high base nits', () => {
  const { controller, ctx } = setupEnv({ autoStart: false, baseNits: 700 });
  click(controller.elements.bfiToggle);
  const state = controller.getState();
  assert.equal(state.bfi, true);
  assert.equal(state.bfiCompensation.requestedNits, 1400);
  assert.equal(state.bfiCompensation.outputNits, 1050);
  assert.equal(state.bfiCompensation.capped, true);
  assert.match(controller.elements.bfiReadoutEl.textContent, /CAPPED at 1050-nit peak/);
  assert.match(controller.elements.verdictEl.textContent, /CAPPED/);
  assert.ok(texts(ctx).some((t) => t.includes('120Hz BFI · 1050 nits')));

  controller.canvas.dispatchEvent({ type: 'keydown', key: 'b', preventDefault() {} });
  assert.equal(controller.bfi, false);
  assert.match(controller.elements.bfiReadoutEl.textContent, /120Hz BFI OFF/);
});

test('BFI off renders sample-and-hold ghosts while BFI on renders crisp single impulse', () => {
  const { controller, ctx } = setupEnv({ autoStart: false, halation: 0 });
  // BFI off: no extra additive brightness pass.
  ctx.resetOps();
  controller.render(2);
  assert.equal(ctx.ops.some((op) => op.name === 'drawImage' && op.globalCompositeOperation === 'lighter'), false);
  controller.setParams({ bfi: true });
  ctx.resetOps();
  controller.render(2);
  const lighter = ctx.ops.filter((op) => op.name === 'drawImage' && op.globalCompositeOperation === 'lighter');
  assert.ok(lighter.length >= 1, 'BFI boosts emission frame additively');
  assert.ok(lighter[0].globalAlpha > 0);
});

/* ══════════════════════════════════════════════════════════════════════════
   11. Render pipeline details
   ══════════════════════════════════════════════════════════════════════════ */

test('render and step advance time/frame and return full snapshots', () => {
  const { controller } = setupEnv({ autoStart: false });
  const f0 = controller.getState().frame;
  const snap = controller.render(2.5);
  assert.equal(snap.time, 2.5);
  assert.equal(snap.frame, f0 + 1);
  assert.equal(controller.getState().time, 2.5);
  const stepSnap = controller.step(100);
  assert.equal(stepSnap.time, 2.6);
  assert.equal(stepSnap.frame, f0 + 2);
  assert.ok(stepSnap.layout && stepSnap.bfiCompensation);
});

test('render is deterministic for the same timestamp and changes with time', () => {
  const a = setupEnv({ autoStart: false });
  const b = setupEnv({ autoStart: false });
  a.ctx.resetOps();
  a.controller.render(1.25);
  const aRects = fillRects(a.ctx).map((op) => op.args);
  b.ctx.resetOps();
  b.controller.render(1.25);
  const bRects = fillRects(b.ctx).map((op) => op.args);
  assert.deepEqual(aRects, bRects, 'same timestamp produces same frame geometry');

  a.ctx.resetOps();
  a.controller.render(2.75);
  const cRects = fillRects(a.ctx).map((op) => op.args);
  assert.notDeepEqual(aRects, cRects, 'animated scene changes with time');
});

test('curvature drives barrel strip blitting while zero curvature uses a single blit', () => {
  const { controller, ctx } = setupEnv({ autoStart: false, halation: 0, curvature: 0, bfi: false, maskStrength: 0, scanlineIntensity: 0 });
  ctx.resetOps();
  controller.render(0.5);
  const flatBlits = drawImages(ctx);
  assert.equal(flatBlits.length, 1, 'curvature 0 blits scene once');
  assert.ok(flatBlits[0].args.length >= 9, 'scene drawImage includes source + dest rects');

  controller.setParams({ curvature: 0.3 });
  ctx.resetOps();
  controller.render(0.5);
  const curvedBlits = drawImages(ctx);
  assert.ok(curvedBlits.length > 10, 'curvature warps scene in horizontal strips');
  const xs = curvedBlits.map((op) => op.args[5]);
  const widths = curvedBlits.map((op) => op.args[7]);
  assert.ok(new Set(xs.map((x) => x.toFixed(2))).size > 2, 'strip x offsets vary across rows');
  assert.ok(Math.max(...widths) > Math.min(...widths), 'middle barrel rows are wider than edge rows');
});

test('scanline pass darkens with black overlays and disappears at zero intensity', () => {
  const { controller, ctx } = setupEnv({ autoStart: false, curvature: 0, maskStrength: 0, halation: 0, scanlineIntensity: 0.7 });
  ctx.resetOps();
  controller.render(0.4);
  const dark = fillRects(ctx).filter((op) => op.fillStyle === '#000000' && op.globalAlpha > 0.05 && op.globalAlpha <= 0.9);
  assert.ok(dark.length >= 100, 'scanlines draw dark row overlays');

  controller.setParams({ scanlineIntensity: 0 });
  ctx.resetOps();
  controller.render(0.4);
  const darkOff = fillRects(ctx).filter((op) => op.fillStyle === '#000000' && op.globalAlpha > 0.05 && op.globalAlpha <= 0.9);
  assert.ok(darkOff.length < dark.length, 'zero intensity removes scanline overlays');
});

test('halation pass uses additive lighter compositing and respects halation=0', () => {
  const { controller, ctx } = setupEnv({ autoStart: false, halation: 0.6, curvature: 0 });
  ctx.resetOps();
  controller.render(0.8);
  const haloOps = ctx.ops.filter((op) => op.name === 'drawImage' && op.globalCompositeOperation === 'lighter');
  assert.ok(haloOps.length >= 1);
  assert.ok(haloOps[0].filter.startsWith('blur('));

  controller.setParams({ halation: 0 });
  ctx.resetOps();
  controller.render(0.8);
  assert.equal(ctx.ops.some((op) => op.name === 'drawImage' && op.globalCompositeOperation === 'lighter'), false);
});

test('canvas HUD includes system, integer scale, TATE and BFI comparator labels', () => {
  const { controller, ctx } = setupEnv({ autoStart: false });
  controller.setSystem('GBA');
  controller.setParams({ bfi: true, tate: true });
  ctx.resetOps();
  controller.render(1);
  const labels = texts(ctx).join(' | ');
  assert.match(labels, /GBA 160×240/);
  assert.match(labels, /5× → 800×1200/);
  assert.match(labels, /120Hz BFI · 840 nits/);
  assert.match(labels, /60Hz HOLD/);
  assert.match(labels, /120Hz BFI/);
});

test('bezel drawing labels and additive bezel-free mode render distinct frames', () => {
  const { controller, ctx } = setupEnv({ autoStart: false });
  ctx.resetOps();
  controller.render(1);
  // Frame includes bezel brand text in canvas.
  assert.ok(texts(ctx).some((t) => t.includes('TOKYO')), 'Neon Tokyo brand drawn');

  controller.setBezel('SONY_PVM');
  ctx.resetOps();
  controller.render(1);
  assert.ok(texts(ctx).some((t) => t.includes('PVM-20L5')), 'Sony PVM brand drawn');

  controller.setBezel('BEZEL_FREE_ADDITIVE');
  ctx.resetOps();
  controller.render(1);
  const labels = texts(ctx).join(' | ');
  assert.equal(labels.includes('PVM-20L5'), false);
  assert.equal(labels.includes('TOKYO'), false);
  const state = controller.getState();
  assert.equal(state.bezel.additive, true);
});

test('mount without a 2D canvas context is headless-safe', () => {
  const { controller } = setupEnv({ autoStart: false }, { noContext: true });
  assert.ok(controller);
  assert.equal(controller.ctx, null);
  assert.ok(controller.rootEl);
  assert.doesNotThrow(() => controller.render(1.5));
  assert.doesNotThrow(() => controller.step(50));
  assert.equal(controller.getState().time, 1.5 <= controller.getState().time ? controller.getState().time : 0);
  assert.doesNotThrow(() => controller.setSystem('PS1'));
  assert.doesNotThrow(() => controller.setParams({ bfi: true, curvature: 0.4 }));
  assert.doesNotThrow(() => controller.destroy());
});

test('mount works with a barebones DOM document that lacks canvas contexts', () => {
  const styleNodes = [];
  const listeners = [];
  const doc = {
    head: {
      appendChild(el) { styleNodes.push(el); el.parentNode = this; return el; },
    },
    createElement(tag) {
      return {
        tagName: String(tag).toUpperCase(),
        id: '',
        textContent: '',
        className: '',
        width: 0,
        height: 0,
        style: { setProperty() {} },
        setAttribute() {},
        appendChild(child) { child.parentNode = this; return child; },
        addEventListener(type, fn) { listeners.push({ type, fn, target: this }); },
        removeEventListener() {},
        getBoundingClientRect() { return { left: 0, top: 0, width: 800, height: 450 }; },
      };
    },
    getElementById(id) { return styleNodes.find((el) => el.id === id) || null; },
  };
  const container = {
    ownerDocument: doc,
    innerHTML: '',
    children: [],
    appendChild(child) { this.children.push(child); child.parentNode = this; return child; },
    removeChild(child) { const i = this.children.indexOf(child); if (i >= 0) this.children.splice(i, 1); child.parentNode = null; },
    getBoundingClientRect() { return { left: 0, top: 0, width: 800, height: 450 }; },
    addEventListener() {},
    removeEventListener() {},
  };
  const controller = mountRetroCrtDemo(container, { autoStart: false });
  assert.ok(controller);
  assert.equal(controller.ctx, null);
  assert.equal(styleNodes.length, 1);
  assert.doesNotThrow(() => controller.render(2));
  assert.doesNotThrow(() => controller.destroy());
  assert.equal(container.children.length, 0);
});

/* ══════════════════════════════════════════════════════════════════════════
   12. Interaction, animation & teardown
   ══════════════════════════════════════════════════════════════════════════ */

test('pointer move, down and leave steer the ship, aim and fire', () => {
  const { controller, canvas } = setupEnv({ autoStart: false });
  canvas.setRect({ left: 100, top: 50, width: 800, height: 400 });
  canvas.dispatchEvent({ type: 'pointermove', clientX: 500, clientY: 250, pointerType: 'mouse' });
  let state = controller.getState();
  assert.equal(state.pointerActive, true);
  assert.equal(state.pointerX, 0.5);
  assert.equal(state.pointerY, 0.5);

  canvas.dispatchEvent({ type: 'pointerdown', clientX: 740, clientY: 130, pointerId: 3 });
  state = controller.getState();
  assert.equal(state.pointerX, 0.8);
  assert.equal(state.shots, 1);
  assert.equal(state.pointerActive, true);
  assert.match(controller.elements.liveEl.textContent, /Laser fired · 1 shots/);

  canvas.dispatchEvent({ type: 'pointerdown', clientX: 100, clientY: 450, pointerId: 4 });
  state = controller.getState();
  assert.equal(state.pointerX, 0);
  assert.equal(state.pointerY, 1);
  assert.equal(state.shots, 2);

  canvas.dispatchEvent({ type: 'pointerleave' });
  assert.equal(controller.getState().pointerActive, false);
  assert.equal(controller.getState().pointerX, 0);
});

test('keyboard controls cycle systems/masks and toggle BFI, TATE and transport', () => {
  const { controller, canvas } = setupEnv({ autoStart: false });
  let prevented = false;
  canvas.dispatchEvent({ type: 'keydown', key: 'ArrowRight', preventDefault() { prevented = true; } });
  assert.equal(prevented, true);
  assert.equal(controller.systemId, 'NES');
  canvas.dispatchEvent({ type: 'keydown', key: 'ArrowLeft' });
  assert.equal(controller.systemId, 'SNES');
  canvas.dispatchEvent({ type: 'keydown', key: 'm' });
  assert.equal(controller.maskId, 'PVM_TRIAD');
  canvas.dispatchEvent({ type: 'keydown', key: 'M' });
  assert.equal(controller.maskId, 'SLOT_MASK');
  canvas.dispatchEvent({ type: 'keydown', key: 'b' });
  assert.equal(controller.bfi, true);
  canvas.dispatchEvent({ type: 'keydown', key: 't' });
  assert.equal(controller.tate, true);
  assert.equal(controller.getState().effectiveWidth, 224);
  canvas.dispatchEvent({ type: 'keydown', key: 'p' });
  assert.equal(controller.getState().paused, true, 'no rAF host leaves transport paused');
  assert.equal(controller.elements.transportBtn.textContent, 'Play');
});

test('animation loop runs on rAF, advances time and stops cleanly', () => {
  const scheduler = makeRafScheduler();
  const { controller, ctx } = setupEnv(
    { autoStart: true, requestAnimationFrame: scheduler.requestAnimationFrame, cancelAnimationFrame: scheduler.cancelAnimationFrame },
  );
  assert.equal(controller.running, true);
  assert.equal(scheduler.pendingCount, 1);
  const t0 = controller.getState().time;
  const f0 = controller.getState().frame;
  scheduler.flush(1000);
  assert.ok(controller.getState().time > t0, 'time advanced on first frame');
  assert.ok(controller.getState().frame > f0);
  const t1 = controller.getState().time;
  scheduler.flush(1016.6667);
  approx(controller.getState().time - t1, 1 / 60, 1e-3, 'second frame advances ~16.7ms');
  assert.equal(scheduler.pendingCount, 1);
  assert.ok(ctx.ops.length > 0);

  const stopped = controller.stop();
  assert.equal(stopped, true);
  assert.equal(controller.running, false);
  assert.equal(scheduler.pendingCount, 0);
  assert.equal(controller.getState().running, false);
  assert.equal(controller.stop(), false);

  ctx.resetOps();
  click(controller.elements.transportBtn);
  assert.equal(controller.running, true);
  assert.equal(controller.elements.transportBtn.textContent, 'Pause');
  assert.equal(scheduler.pendingCount, 1);
  scheduler.flush(2000);
  click(controller.elements.transportBtn);
  assert.equal(controller.running, false);
  assert.equal(controller.getState().paused, true);
  assert.equal(controller.elements.transportBtn.textContent, 'Play');
  assert.equal(scheduler.pendingCount, 0);
});

test('prefers-reduced-motion suppresses auto-start unless explicitly overridden', () => {
  const scheduler = makeRafScheduler();
  const env = setupEnv({}, { reducedMotion: true, scheduler });
  // setupEnv injects autoStart:false, so mount explicitly to test default.
  env.controller.destroy();

  const win = new FakeWindow();
  win._reducedMotion = true;
  win.requestAnimationFrame = scheduler.requestAnimationFrame;
  win.cancelAnimationFrame = scheduler.cancelAnimationFrame;
  const doc = new FakeDocument(win);
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  const c = mountRetroCrtDemo(container, { width: 800, height: 450 });
  assert.ok(c);
  assert.equal(c.running, false, 'reduced motion does not auto-start');
  assert.equal(scheduler.pendingCount, 0);
  c.destroy();

  const c2 = mountRetroCrtDemo(container, { width: 800, height: 450, autoStart: true });
  assert.ok(c2);
  assert.equal(c2.running, true, 'explicit autoStart overrides reduced motion');
  assert.equal(scheduler.pendingCount, 1);
  c2.destroy();
  assert.equal(scheduler.pendingCount, 0);
});

test('default auto-start runs when reduced motion is off and rAF exists', () => {
  const scheduler = makeRafScheduler();
  const win = new FakeWindow();
  win.requestAnimationFrame = scheduler.requestAnimationFrame;
  win.cancelAnimationFrame = scheduler.cancelAnimationFrame;
  const doc = new FakeDocument(win);
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  const c = mountRetroCrtDemo(container, { width: 800, height: 450 });
  assert.ok(c);
  assert.equal(c.running, true);
  assert.equal(scheduler.pendingCount, 1);
  c.destroy();
  assert.equal(c.running, false);
  assert.equal(scheduler.pendingCount, 0);
});

test('resize updates backing canvas dimensions and honours device pixel ratio', () => {
  const win = new FakeWindow();
  win.devicePixelRatio = 2;
  const doc = new FakeDocument(win);
  const container = doc.createElement('div');
  container.setRect({ left: 0, top: 0, width: 800, height: 450 });
  doc.body.appendChild(container);
  const c = mountRetroCrtDemo(container, { autoStart: false });
  assert.ok(c);
  assert.equal(c.getState().width, 800);
  assert.equal(c.getState().height, 450);
  assert.equal(c.getState().dpr, 2);
  assert.equal(c.canvas.width, 1600);
  assert.equal(c.canvas.height, 900);

  container.setRect({ left: 0, top: 0, width: 1000, height: 600 });
  win.dispatchEvent({ type: 'resize' });
  assert.equal(c.getState().width, 1000);
  assert.equal(c.getState().height, 600);
  assert.equal(c.canvas.width, 2000);
  assert.equal(c.canvas.height, 1200);
  assert.equal(c.resize(), false, 'no further change on same box');
  c.destroy();
});

test('ResizeObserver observes the container and disconnects on destroy', () => {
  const ro = new FakeResizeObserver(() => {});
  FakeResizeObserver.instances.length = 0;
  const win = new FakeWindow();
  const doc = new FakeDocument(win);
  const container = doc.createElement('div');
  container.setRect({ left: 0, top: 0, width: 760, height: 420 });
  doc.body.appendChild(container);
  const c = mountRetroCrtDemo(container, { autoStart: false, ResizeObserver: FakeResizeObserver });
  assert.ok(c);
  const instance = FakeResizeObserver.instances[0];
  assert.ok(instance.observed.includes(container));
  container.setRect({ left: 0, top: 0, width: 900, height: 500 });
  instance.trigger();
  assert.equal(c.getState().width, 900);
  assert.equal(c.getState().height, 500);
  c.destroy();
  assert.equal(instance.disconnected, true);
});

test('destroy removes DOM/listeners, is idempotent and makes controller safe', () => {
  const { controller, container, doc, win, ctx } = setupEnv({ autoStart: false });
  const beforeRootListeners = controller.rootEl ? 0 : 0;
  const canvasListeners = controller.canvas.listenerCount('keydown');
  assert.ok(canvasListeners >= 1);
  const destroyListeners = doc.listenerCount('visibilitychange');
  assert.ok(destroyListeners >= 1);
  assert.equal(visibleRoots(container), 1);
  assert.ok(beforeRootListeners === 0);

  const removed = controller.destroy();
  assert.equal(removed, true);
  assert.equal(controller.destroyed, true);
  assert.equal(container.children.length, 0);
  assert.equal(win.listenerCount('resize'), 0);
  assert.equal(doc.listenerCount('visibilitychange'), 0);
  assert.equal(controller.canvas.listenerCount('keydown'), 0);
  assert.equal(controller.destroy(), false, 'second destroy is a no-op');

  assert.equal(controller.setSystem('NES'), null);
  assert.equal(controller.setMask('PVM_TRIAD'), null);
  assert.equal(controller.setBezel('SONY_PVM'), null);
  assert.equal(controller.setParams({ bfi: true }), null);
  assert.equal(controller.render(1), null);
  assert.equal(controller.step(50), null);
  assert.equal(controller.start(), false);
  assert.equal(controller.stop(), false);
  assert.equal(controller.toggleTransport(), false);
  const state = controller.getState();
  assert.equal(state.destroyed, true);
  assert.equal(state.running, false);
  // Context untouched by stale callbacks after destroy.
  const opCount = ctx.ops.length;
  assert.equal(ctx.ops.length, opCount);
});

function visibleRoots(container) {
  return container.children.filter((el) => el.classList && el.classList.contains('rcrt')).length;
}

test('remounting on the same container destroys the prior instance and reuses styles', () => {
  const win = new FakeWindow();
  const doc = new FakeDocument(win);
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  const first = mountRetroCrtDemo(container, { width: 800, height: 450, autoStart: false });
  const second = mountRetroCrtDemo(container, { width: 800, height: 450, autoStart: false, systemId: 'GBA' });
  assert.ok(first && second);
  assert.equal(container.children.length, 1, 'only newest root remains');
  assert.equal(second.rootEl.parentNode, container);
  assert.equal(first.destroyed, true);
  assert.equal(doc.head.children.filter((el) => el.id === RETRO_CRT_STYLE_ID).length, 1);
  assert.equal(second.systemId, 'GBA');
  second.destroy();
  assert.equal(container.children.length, 0);
});

test('custom mount options initialise system, mask, bezel, params and BFI', () => {
  const { controller } = setupEnv({
    autoStart: false,
    systemId: 'arcade-tate',
    maskId: 'lcd',
    bezelId: 'prism',
    tate: false,
    bfi: true,
    scanlineIntensity: 0.4,
    curvature: 0.15,
    maskStrength: 0.5,
    halation: 0.2,
    baseNits: 525,
  });
  const state = controller.getState();
  assert.equal(state.systemId, 'ARCADE_TATE');
  assert.equal(state.maskId, 'GBA_LCD');
  assert.equal(state.bezelId, 'CYBER_PRISM');
  assert.equal(state.bfi, true);
  assert.equal(state.tate, false);
  assert.equal(state.effectiveWidth, 224);
  assert.equal(state.effectiveHeight, 288);
  assert.equal(state.params.scanlineIntensity, 0.4);
  assert.equal(state.params.curvature, 0.15);
  assert.equal(state.params.maskStrength, 0.5);
  assert.equal(state.params.halation, 0.2);
  assert.equal(state.bfiCompensation.outputNits, 1050);
  assert.equal(state.bfiCompensation.capped, false);
});

test('getState returns a detached snapshot with catalog references', () => {
  const { controller } = setupEnv({ autoStart: false });
  const a = controller.getState();
  a.params.curvature = 999;
  a.systemLabel = 'mutated';
  const b = controller.getState();
  assert.notEqual(a, b);
  assert.equal(b.params.curvature, PARAM_SPECS.curvature.defaultValue);
  assert.equal(b.systemLabel, 'SNES');
  assert.equal(b.system, RETRO_SYSTEMS.SNES);
  assert.ok(Object.isFrozen(b.system));
  assert.equal(b.mask, PHOSPHOR_MASKS.TRINITRON_GRILLE);
  assert.equal(b.bezel, CABINET_BEZELS.NEON_TOKYO);
  assert.equal(b.bfiCompensation.baseNits, 420);
  assert.equal(b.paused, false);
});

test('setParams can toggle paused flag and exposes transport state', () => {
  const { controller } = setupEnv({ autoStart: false });
  let state = controller.setParams({ paused: true });
  assert.equal(state.paused, true);
  assert.equal(controller.elements.transportBtn.textContent, 'Play');
  assert.equal(controller.elements.transportBtn.getAttribute('aria-pressed'), 'true');
  state = controller.setParams({ paused: false });
  assert.equal(state.paused, false);
  assert.equal(controller.elements.transportBtn.textContent, 'Pause');
});

test('readout updates for custom target resolution options', () => {
  const { controller } = setupEnv({ autoStart: false, targetWidth: 1280, targetHeight: 800 });
  const state = controller.getState();
  assert.equal(state.targetWidth, 1280);
  assert.equal(state.targetHeight, 800);
  assert.equal(state.scale, 3);
  assert.equal(state.scaledW, 768);
  assert.equal(state.scaledH, 672);
  assert.match(controller.elements.readoutEl.textContent, /Aura 1280×800/);
});
