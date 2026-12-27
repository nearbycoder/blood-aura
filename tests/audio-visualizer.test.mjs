// Blood Aura — Interactive 32-Band Additive-Optics Spectrum & Bose 10-Band EQ Visualizer tests.
// Covers: syntax & purity, Bose 10-band preset catalog matching ParametricEqEngine,
// RBJ low-shelf/peaking/high-shelf biquad composite curve evaluation, deterministic loopable synthetic spectrum,
// layout/frequency/dB mapping helpers, and the full DOM/canvas mount lifecycle
// (rendering, presets, spatialAudio sync, pointer dragging, keyboard control,
// animation loop, resize, teardown) via a lightweight fake DOM harness.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import mountAudioVisualizerDefault, {
  EQ_BANDS_HZ,
  EQ_BAND_LABELS,
  EQ_BAND_SHAPES,
  EQ_BAND_Q,
  EQ_SHELF_SLOPE,
  EQ_DB_MIN,
  EQ_DB_MAX,
  EQ_DISPLAY_DB,
  EQ_DEFAULT_Q,
  EQ_DEFAULT_SAMPLE_RATE,
  SPECTRUM_BANDS,
  SPECTRUM_MIN_HZ,
  SPECTRUM_MAX_HZ,
  SPECTRUM_FREQUENCIES_HZ,
  DEFAULT_EQ_PRESET_ID,
  CUSTOM_EQ_PRESET_ID,
  SYNTH_PERIOD_SEC,
  VISUALIZER_PALETTE,
  BOSE_EQ_PRESETS,
  BOSE_EQ_PRESET_IDS,
  resolveEqPreset,
  normalizeEqGains,
  matchEqPreset,
  spectrumFrequencies,
  evaluateEqCurveDb,
  sampleEqCurveDb,
  generateSyntheticSpectrum,
  computeVisualizerLayout,
  frequencyToX,
  xToFrequency,
  dbToY,
  yToDb,
  mountAudioVisualizer,
} from '../site/js/audio-visualizer.js';
import { AuraSpatialAudio, EQ_PRESET_IDS } from '../site/js/spatial-audio.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'audio-visualizer.js');
const source = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, tolerance = 1e-6, label = '') => {
  assert.ok(
    Number.isFinite(actual) && Math.abs(actual - expected) <= tolerance,
    `${label || 'value'}: expected ${actual} to be within ${tolerance} of ${expected}`,
  );
};

const mean = (arr) => arr.reduce((sum, v) => sum + v, 0) / arr.length;
const zeros = () => new Array(EQ_BANDS_HZ.length).fill(0);
const singleBand = (index, gain) => {
  const gains = zeros();
  gains[index] = gain;
  return gains;
};
const signedDb = (db) => {
  const rounded = Math.abs(db) < 0.05 ? 0 : db;
  return `${rounded >= 0 ? '+' : ''}${rounded.toFixed(1)} dB`;
};

/* ══════════════════════════════════════════════════════════════════════════
   Fake DOM / Canvas harness (zero dependencies, enough for the visualizer)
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
    const on = force === undefined ? !this._set.has(name) : Boolean(force);
    if (on) this._set.add(String(name));
    else this._set.delete(String(name));
    this._el._className = [...this._set].join(' ');
    return on;
  }

  contains(name) {
    return this._set.has(String(name));
  }

  get value() {
    return [...this._set].join(' ');
  }
}

const CTX_STATE_KEYS = [
  'fillStyle', 'strokeStyle', 'lineWidth', 'globalAlpha', 'globalCompositeOperation',
  'shadowBlur', 'shadowColor', 'font', 'textAlign', 'textBaseline', 'lineCap', 'lineJoin',
];

class FakeCtx {
  constructor() {
    this.calls = [];
    this.ops = [];
    this.gradients = [];
    this._stack = [];
    this._lineDash = [];
    this.fillStyle = '#000000';
    this.strokeStyle = '#000000';
    this.lineWidth = 1;
    this.globalAlpha = 1;
    this.globalCompositeOperation = 'source-over';
    this.shadowBlur = 0;
    this.shadowColor = 'transparent';
    this.font = '10px sans-serif';
    this.textAlign = 'start';
    this.textBaseline = 'alphabetic';
    this.lineCap = 'butt';
    this.lineJoin = 'miter';
  }

  _record(name, args) {
    this.calls.push({ name, args });
    this.ops.push({
      name,
      args,
      fillStyle: this.fillStyle,
      strokeStyle: this.strokeStyle,
      lineWidth: this.lineWidth,
      globalAlpha: this.globalAlpha,
      composite: this.globalCompositeOperation,
      shadowBlur: this.shadowBlur,
      shadowColor: this.shadowColor,
      font: this.font,
      textAlign: this.textAlign,
      lineDash: [...this._lineDash],
    });
  }

  save() {
    const snap = {};
    for (const key of CTX_STATE_KEYS) snap[key] = this[key];
    snap._lineDash = [...this._lineDash];
    this._stack.push(snap);
    this._record('save', []);
  }

  restore() {
    const snap = this._stack.pop();
    if (snap) {
      for (const key of CTX_STATE_KEYS) this[key] = snap[key];
      this._lineDash = [...snap._lineDash];
    }
    this._record('restore', []);
  }

  beginPath() { this._record('beginPath', []); }
  closePath() { this._record('closePath', []); }
  moveTo(x, y) { this._record('moveTo', [x, y]); }
  lineTo(x, y) { this._record('lineTo', [x, y]); }
  quadraticCurveTo(cpx, cpy, x, y) { this._record('quadraticCurveTo', [cpx, cpy, x, y]); }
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
    return { width: String(text).length * 6.8 };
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
    this.style = { cursor: '', setProperty() {}, removeProperty() {} };
    this.id = '';
    this.disabled = false;
    this.value = '';
    this._rect = { left: 0, top: 0, width: 0, height: 0 };
    this.clientWidth = 0;
    this.clientHeight = 0;
    this._capturedPointers = new Set();
    attachEventApi(this);
  }

  get className() {
    return this._className;
  }

  set className(value) {
    this._className = String(value);
    this.classList._syncFromString(this._className);
  }

  get textContent() {
    return this._text;
  }

  set textContent(value) {
    this._text = String(value);
  }

  setAttribute(name, value) {
    const key = String(name);
    const val = String(value);
    this.attributes.set(key, val);
    if (key === 'id') this.id = val;
    if (key === 'class') this.className = val;
  }

  getAttribute(name) {
    return this.attributes.has(name) ? this.attributes.get(name) : null;
  }

  hasAttribute(name) {
    return this.attributes.has(name);
  }

  removeAttribute(name) {
    this.attributes.delete(name);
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

  focus() {
    if (this.ownerDocument) this.ownerDocument.activeElement = this;
  }

  blur() {
    if (this.ownerDocument && this.ownerDocument.activeElement === this) this.ownerDocument.activeElement = null;
  }

  setPointerCapture(id) {
    this._capturedPointers.add(id);
  }

  releasePointerCapture(id) {
    this._capturedPointers.delete(id);
  }

  getBoundingClientRect() {
    return { ...this._rect };
  }

  setRect(rect) {
    this._rect = { left: 0, top: 0, width: 0, height: 0, ...rect };
    this.clientWidth = this._rect.width;
    this.clientHeight = this._rect.height;
  }

  getContext() {
    return null;
  }

  allDescendants(out = []) {
    for (const child of this.children) {
      out.push(child);
      if (typeof child.allDescendants === 'function') child.allDescendants(out);
    }
    return out;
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

  observe(target) {
    this.observed.push(target);
  }

  disconnect() {
    this.disconnected = true;
  }

  trigger() {
    this.callback([], this);
  }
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
    cancelAnimationFrame(id) {
      pending.delete(id);
    },
    flush(timestamp) {
      const entries = [...pending.entries()];
      pending.clear();
      for (const [, cb] of entries) cb(timestamp);
      return entries.length;
    },
    get pendingCount() {
      return pending.size;
    },
  };
}

function makeSpatialAudio(eqPreset = 'bose_spatial') {
  const calls = { setEqPreset: [], playModeShift: [], playCurveBend: [], playGlassTap: [], unlock: 0 };
  return {
    calls,
    eqPreset,
    muted: false,
    setEqPreset(id) {
      calls.setEqPreset.push(id);
      this.eqPreset = id;
      return id;
    },
    renderCalls: [],
    playModeShift(mode) {
      calls.playModeShift.push(mode);
      return true;
    },
    playCurveBend(deg) {
      calls.playCurveBend.push(deg);
      return true;
    },
    playGlassTap(pos) {
      calls.playGlassTap.push(pos);
      return true;
    },
    unlock() {
      calls.unlock += 1;
      return Promise.resolve(true);
    },
  };
}

function setupEnv(mountOptions = {}, envOptions = {}) {
  const win = new FakeWindow();
  if (envOptions.dpr !== undefined) win.devicePixelRatio = envOptions.dpr;
  win._reducedMotion = Boolean(envOptions.reducedMotion);
  const doc = new FakeDocument(win);
  doc._noContext = Boolean(envOptions.noContext);
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  const spatialAudio = envOptions.spatial === false ? null : makeSpatialAudio(envOptions.eqPreset || 'bose_spatial');
  const controller = mountAudioVisualizer(container, {
    spatialAudio,
    width: 960,
    height: 460,
    ...mountOptions,
  });
  return {
    win,
    doc,
    container,
    spatialAudio,
    controller,
    canvas: controller?.canvas,
    ctx: controller?.canvas?._ctx || null,
  };
}

function pointer(env, type, x, y, options = {}) {
  const { pointerId = 1, button = 0, pointerType = 'mouse', canvasOnly = false } = options;
  const makeEvent = () => ({
    type,
    clientX: x,
    clientY: y,
    pointerId,
    button,
    pointerType,
  });
  if (canvasOnly || type === 'pointerdown' || type === 'dblclick') {
    return env.canvas.dispatchEvent(makeEvent());
  }
  env.canvas.dispatchEvent(makeEvent());
  return env.win.dispatchEvent(makeEvent());
}

function keydown(env, key, extra = {}) {
  const event = { type: 'keydown', key, shiftKey: false, ...extra };
  env.canvas.dispatchEvent(event);
  return event;
}

function click(el) {
  return el.dispatchEvent({ type: 'click' });
}

function texts(ctx) {
  return ctx.ops.filter((op) => op.name === 'fillText').map((op) => String(op.args[0]));
}

function colorStrings(ctx) {
  const out = [];
  for (const op of ctx.ops) {
    for (const key of ['fillStyle', 'strokeStyle', 'shadowColor']) {
      const value = op[key];
      if (typeof value === 'string') out.push(value);
    }
  }
  for (const grad of ctx.gradients) {
    for (const stop of grad.stops) out.push(stop.color);
  }
  return out;
}

/* ══════════════════════════════════════════════════════════════════════════
   1. File, syntax, purity & exports
   ══════════════════════════════════════════════════════════════════════════ */

test('audio-visualizer.js exists, is substantial, standalone, and passes node --check', () => {
  assert.ok(statSync(JS_PATH).size > 30000, 'audio-visualizer.js should be a substantial module');
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || 'syntax check failed');
  // Standalone: no imports, no top-level DOM/window access, no placeholders.
  assert.doesNotMatch(source, /^\s*import\s/m, 'module must be dependency-free');
  assert.doesNotMatch(source, /^document\.|^window\./m, 'no top-level DOM access');
  assert.doesNotMatch(source, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.match(source, /Blood Aura/);
  assert.match(source, /ADDITIVE-OPTICS/);
  assert.match(source, /globalCompositeOperation = 'lighter'/);
  assert.match(source, /prefers-reduced-motion: reduce/);
});

test('module exports the pure DSP helpers and mountAudioVisualizer', () => {
  assert.equal(typeof mountAudioVisualizer, 'function');
  assert.equal(mountAudioVisualizerDefault, mountAudioVisualizer);
  assert.ok(Object.isFrozen(EQ_BANDS_HZ));
  assert.ok(Object.isFrozen(BOSE_EQ_PRESETS));
  assert.ok(Object.isFrozen(SPECTRUM_FREQUENCIES_HZ));
  assert.equal(typeof evaluateEqCurveDb, 'function');
  assert.equal(typeof generateSyntheticSpectrum, 'function');
  assert.equal(typeof sampleEqCurveDb, 'function');
  assert.equal(typeof resolveEqPreset, 'function');
  assert.equal(typeof normalizeEqGains, 'function');
  assert.equal(typeof matchEqPreset, 'function');
  assert.equal(typeof computeVisualizerLayout, 'function');
  assert.equal(typeof frequencyToX, 'function');
  assert.equal(typeof xToFrequency, 'function');
  assert.equal(typeof dbToY, 'function');
  assert.equal(typeof yToDb, 'function');
  // Mount function signature is mountAudioVisualizer(containerEl, { spatialAudio })
  assert.match(source, /export function mountAudioVisualizer\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.match(source, /spatialAudio/);
  assert.equal(VISUALIZER_PALETTE.crimson, '#ff2e58');
  assert.equal(VISUALIZER_PALETTE.cyan, '#38bdf8');
});

/* ══════════════════════════════════════════════════════════════════════════
   2. Band grid & Bose preset catalog
   ══════════════════════════════════════════════════════════════════════════ */

test('EQ_BANDS_HZ matches ParametricEqEngine: 10 frozen ISO-octave bands, shapes, Q and labels', () => {
  assert.deepEqual([...EQ_BANDS_HZ], [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]);
  assert.equal(EQ_BANDS_HZ.length, 10);
  assert.ok(Object.isFrozen(EQ_BANDS_HZ));
  for (let i = 1; i < EQ_BANDS_HZ.length; i += 1) {
    assert.ok(EQ_BANDS_HZ[i] > EQ_BANDS_HZ[i - 1], 'bands strictly ascending');
    const ratio = EQ_BANDS_HZ[i] / EQ_BANDS_HZ[i - 1];
    assert.ok(ratio > 1.9 && ratio < 2.1, 'bands are roughly one octave apart');
  }
  assert.equal(EQ_BAND_LABELS.length, EQ_BANDS_HZ.length);
  assert.ok(Object.isFrozen(EQ_BAND_LABELS));
  assert.deepEqual([...EQ_BAND_LABELS], ['31', '62', '125', '250', '500', '1K', '2K', '4K', '8K', '16K']);

  // Band layout mirrors ParametricEqEngine.BAND_SHAPES: low shelf, 8 bells, high shelf.
  assert.ok(Object.isFrozen(EQ_BAND_SHAPES));
  assert.equal(EQ_BAND_SHAPES.length, 10);
  assert.equal(EQ_BAND_SHAPES[0], 'low_shelf');
  assert.equal(EQ_BAND_SHAPES[9], 'high_shelf');
  for (let i = 1; i <= 8; i += 1) assert.equal(EQ_BAND_SHAPES[i], 'peaking');
  // Q table mirrors ParametricEqEngine.BAND_Q.
  assert.ok(Object.isFrozen(EQ_BAND_Q));
  assert.deepEqual([...EQ_BAND_Q], [0.707, 1.0, 1.0, 1.0, 1.0, 1.1, 1.2, 1.2, 1.1, 0.707]);
  assert.equal(EQ_SHELF_SLOPE, 1.0);

  assert.equal(EQ_DB_MIN, -12);
  assert.equal(EQ_DB_MAX, 12);
  assert.equal(EQ_DISPLAY_DB, 15);
  assert.equal(EQ_DEFAULT_Q, 0.7071067811865476);
  assert.equal(EQ_DEFAULT_SAMPLE_RATE, 48000);
  assert.equal(SPECTRUM_BANDS, 32);
  assert.equal(SPECTRUM_MIN_HZ, 20);
  assert.equal(SPECTRUM_MAX_HZ, 20000);
});

test('BOSE_EQ_PRESETS mirrors ParametricEqPreset gains and cross-maps every protocol EQ id', () => {
  assert.deepEqual([...BOSE_EQ_PRESET_IDS], ['bose_open_ear_comp', 'imax_sub_punch', 'gaming_footsteps', 'voice_presence', 'flat_reference']);
  assert.deepEqual(
    BOSE_EQ_PRESET_IDS.map((id) => BOSE_EQ_PRESETS[id].enginePreset),
    ['BOSE_OPEN_EAR_COMP', 'IMAX_SUB_PUNCH', 'GAMING_FOOTSTEPS', 'VOICE_PRESENCE', 'FLAT_REFERENCE'],
  );
  assert.equal(DEFAULT_EQ_PRESET_ID, 'bose_open_ear_comp');
  assert.equal(CUSTOM_EQ_PRESET_ID, 'custom');

  // Exact gain vectors from ParametricEqEngine.kt ParametricEqPreset.
  assert.deepEqual([...BOSE_EQ_PRESETS.bose_open_ear_comp.gains], [4.0, 3.0, 1.5, 0.0, -0.5, -0.5, -1.5, -1.0, 1.0, 2.5]);
  assert.deepEqual([...BOSE_EQ_PRESETS.imax_sub_punch.gains], [6.0, 5.0, 2.5, -2.0, -1.0, 0.0, 0.0, 0.5, 1.0, 1.5]);
  assert.deepEqual([...BOSE_EQ_PRESETS.gaming_footsteps.gains], [1.0, 1.0, -1.0, -2.5, -2.0, 0.0, 2.0, 4.0, 3.0, 1.5]);
  assert.deepEqual([...BOSE_EQ_PRESETS.voice_presence.gains], [-2.0, -2.0, -1.0, -0.5, 0.0, 2.0, 3.0, 2.5, 1.5, 0.5]);
  assert.deepEqual([...BOSE_EQ_PRESETS.flat_reference.gains], zeros());

  // Every protocol EQ preset from spatial-audio.js is cross-mapped exactly once.
  for (const protocolId of EQ_PRESET_IDS) {
    const matches = BOSE_EQ_PRESET_IDS.filter((id) => BOSE_EQ_PRESETS[id].eqPreset === protocolId);
    assert.equal(matches.length, 1, `one 10-band preset maps to protocol ${protocolId}`);
  }
  assert.equal(BOSE_EQ_PRESETS.bose_open_ear_comp.eqPreset, 'bose_spatial');
  assert.equal(BOSE_EQ_PRESETS.imax_sub_punch.eqPreset, 'cinema_bass');
  assert.equal(BOSE_EQ_PRESETS.gaming_footsteps.eqPreset, 'gaming_footsteps');
  assert.equal(BOSE_EQ_PRESETS.voice_presence.eqPreset, 'voice_clarity');
  assert.equal(BOSE_EQ_PRESETS.flat_reference.eqPreset, null);

  // Every preset is frozen, well-formed, in range, labelled and has a valid mode sting.
  const validModes = new Set(['spatial_sandbox', 'imax_cinema', 'hyper_gaming', 'command_center', 'focus_pod']);
  for (const id of BOSE_EQ_PRESET_IDS) {
    const preset = BOSE_EQ_PRESETS[id];
    assert.ok(Object.isFrozen(preset), `${id} frozen`);
    assert.ok(Object.isFrozen(preset.gains), `${id}.gains frozen`);
    assert.equal(preset.id, id);
    assert.ok(typeof preset.label === 'string' && preset.label.length > 3);
    assert.ok(typeof preset.blurb === 'string' && preset.blurb.length > 8);
    assert.equal(preset.gains.length, EQ_BANDS_HZ.length);
    assert.ok(validModes.has(preset.mode), `${id} mode ${preset.mode}`);
    for (const gain of preset.gains) {
      assert.ok(Number.isFinite(gain));
      assert.ok(gain >= EQ_DB_MIN && gain <= EQ_DB_MAX, `${id} gain ${gain} in range`);
    }
  }
});

test('Bose preset curves have the expected tonal signatures', () => {
  const {
    bose_open_ear_comp: bose,
    imax_sub_punch: imax,
    gaming_footsteps: gaming,
    voice_presence: voice,
    flat_reference: flat,
  } = BOSE_EQ_PRESETS;
  // Bose Open-Ear Comp: restores sub-bass, softens 2-4 kHz nasal band, lifts air.
  assert.ok(bose.gains[0] > 3 && bose.gains[1] > 2.5 && bose.gains[2] > 1);
  assert.ok(bose.gains[5] < 0 && bose.gains[6] < -1 && bose.gains[7] < 0);
  assert.ok(bose.gains[8] > 0.5 && bose.gains[9] > 2);
  // IMAX Sub Punch: strongest sub shelf + 62 Hz punch, 250 Hz mud cut, gentle air.
  assert.ok(imax.gains[0] >= 6 && imax.gains[1] >= 5 && imax.gains[0] > bose.gains[0]);
  assert.ok(imax.gains[3] <= -2 && imax.gains[4] < 0);
  assert.ok(imax.gains[9] > 1 && imax.gains[9] < bose.gains[9]);
  // Gaming Footsteps: low-mid scoop + 2-5 kHz lift.
  assert.equal(Math.max(...gaming.gains), gaming.gains[7]);
  assert.equal(gaming.gains[7], 4);
  assert.ok(gaming.gains[8] >= 3 && gaming.gains[6] >= 2);
  assert.ok(gaming.gains[3] <= -2 && gaming.gains[4] <= -1.5);
  assert.ok(gaming.gains[7] > bose.gains[7] && gaming.gains[3] < bose.gains[3]);
  // Voice Presence: trims boom and lifts 1-4 kHz intelligibility.
  assert.equal(Math.max(...voice.gains), voice.gains[6]);
  assert.ok(voice.gains[6] >= 3 && voice.gains[5] >= 2 && voice.gains[7] >= 2);
  assert.ok(voice.gains[0] < -1 && voice.gains[1] < -1 && voice.gains[3] < 0);
  // Flat Reference is unity.
  assert.deepEqual([...flat.gains], zeros());
  // All five presets are distinct.
  const signatures = new Set(BOSE_EQ_PRESET_IDS.map((id) => BOSE_EQ_PRESETS[id].gains.join(',')));
  assert.equal(signatures.size, BOSE_EQ_PRESET_IDS.length);
});

test('resolveEqPreset handles canonical ids, engine names, protocol ids, aliases and safe fallbacks', () => {
  // Canonical ids
  assert.equal(resolveEqPreset('bose_open_ear_comp').id, 'bose_open_ear_comp');
  assert.equal(resolveEqPreset('imax_sub_punch').id, 'imax_sub_punch');
  assert.equal(resolveEqPreset('gaming_footsteps').id, 'gaming_footsteps');
  assert.equal(resolveEqPreset('voice_presence').id, 'voice_presence');
  assert.equal(resolveEqPreset('flat_reference').id, 'flat_reference');
  // Kotlin ParametricEqPreset enum names
  assert.equal(resolveEqPreset('BOSE_OPEN_EAR_COMP').id, 'bose_open_ear_comp');
  assert.equal(resolveEqPreset('IMAX_SUB_PUNCH').id, 'imax_sub_punch');
  assert.equal(resolveEqPreset('GAMING_FOOTSTEPS').id, 'gaming_footsteps');
  assert.equal(resolveEqPreset('VOICE_PRESENCE').id, 'voice_presence');
  assert.equal(resolveEqPreset('FLAT_REFERENCE').id, 'flat_reference');
  // Display names
  assert.equal(resolveEqPreset('Bose Open-Ear Comp').id, 'bose_open_ear_comp');
  assert.equal(resolveEqPreset('IMAX Sub Punch').id, 'imax_sub_punch');
  assert.equal(resolveEqPreset('Flat Reference').id, 'flat_reference');
  // SpatialAudioRouter / protocol ids
  assert.equal(resolveEqPreset('bose_spatial').id, 'bose_open_ear_comp');
  assert.equal(resolveEqPreset('cinema_bass').id, 'imax_sub_punch');
  assert.equal(resolveEqPreset('voice_clarity').id, 'voice_presence');
  // Loose aliases (case/whitespace-insensitive)
  assert.equal(resolveEqPreset('spatial').id, 'bose_open_ear_comp');
  assert.equal(resolveEqPreset('BOSE').id, 'bose_open_ear_comp');
  assert.equal(resolveEqPreset('cinema').id, 'imax_sub_punch');
  assert.equal(resolveEqPreset('  Cinema_Bass  ').id, 'imax_sub_punch');
  assert.equal(resolveEqPreset('bass').id, 'imax_sub_punch');
  assert.equal(resolveEqPreset('imax').id, 'imax_sub_punch');
  assert.equal(resolveEqPreset('footsteps').id, 'gaming_footsteps');
  assert.equal(resolveEqPreset('Gaming').id, 'gaming_footsteps');
  assert.equal(resolveEqPreset('voice').id, 'voice_presence');
  assert.equal(resolveEqPreset('clarity').id, 'voice_presence');
  assert.equal(resolveEqPreset('flat').id, 'flat_reference');
  assert.equal(resolveEqPreset('zero').id, 'flat_reference');
  // Unknown / empty / non-string fall back to bose_open_ear_comp (the engine default).
  assert.equal(resolveEqPreset('does-not-exist').id, 'bose_open_ear_comp');
  assert.equal(resolveEqPreset('').id, 'bose_open_ear_comp');
  assert.equal(resolveEqPreset(null).id, 'bose_open_ear_comp');
  assert.equal(resolveEqPreset(42).id, 'bose_open_ear_comp');
  assert.equal(resolveEqPreset('nonsense'), BOSE_EQ_PRESETS.bose_open_ear_comp);
});

test('normalizeEqGains clamps, pads, rounds and copies input', () => {
  const input = [1, 2];
  const norm = normalizeEqGains(input);
  assert.equal(norm.length, 10);
  assert.deepEqual(norm, [1, 2, 0, 0, 0, 0, 0, 0, 0, 0]);
  assert.notEqual(norm, input);
  input[0] = 9;
  assert.equal(norm[0], 1, 'returned array is independent of input');
  assert.deepEqual(normalizeEqGains([99, -99, 3.456, -3.456, NaN, Infinity, '2.5', null, undefined, 0]), [12, -12, 3.46, -3.46, 0, 0, 2.5, 0, 0, 0]);
  assert.deepEqual(normalizeEqGains([1, 2, 3], -4), [1, 2, 3, -4, -4, -4, -4, -4, -4, -4]);
  assert.deepEqual(normalizeEqGains(new Float32Array([1, -1])), [1, -1, 0, 0, 0, 0, 0, 0, 0, 0]);
  assert.deepEqual(normalizeEqGains('imax_sub_punch'), [...BOSE_EQ_PRESETS.imax_sub_punch.gains]);
  assert.deepEqual(normalizeEqGains('cinema_bass'), [...BOSE_EQ_PRESETS.imax_sub_punch.gains], 'protocol ids resolve');
  assert.deepEqual(normalizeEqGains({ gains: [2, 2] }), [2, 2, 0, 0, 0, 0, 0, 0, 0, 0]);
  assert.deepEqual(normalizeEqGains(BOSE_EQ_PRESETS.voice_presence), [...BOSE_EQ_PRESETS.voice_presence.gains]);
  assert.deepEqual(normalizeEqGains(null), zeros());
  // Excess entries are ignored, result always 10 long.
  assert.deepEqual(normalizeEqGains(new Array(20).fill(5)).length, 10);
});

test('matchEqPreset identifies presets and flags hand-edited curves as custom', () => {
  for (const id of BOSE_EQ_PRESET_IDS) {
    assert.equal(matchEqPreset(BOSE_EQ_PRESETS[id].gains), id);
  }
  assert.equal(matchEqPreset(zeros()), 'flat_reference');
  assert.equal(matchEqPreset([0, 0, 0, 0, 0, 0, 0, 0, 0, 0]), 'flat_reference');
  assert.equal(matchEqPreset([0.03, 0, 0, 0, 0, 0, 0, 0, 0, 0]), 'custom', 'engine-style exact matching by default');
  assert.equal(matchEqPreset([0.03, 0, 0, 0, 0, 0, 0, 0, 0, 0], 0.05), 'flat_reference', 'explicit tolerance honoured');
  assert.equal(matchEqPreset([0.2, 0, 0, 0, 0, 0, 0, 0, 0, 0]), 'custom');
  const tweaked = [...BOSE_EQ_PRESETS.voice_presence.gains];
  tweaked[4] += 0.01;
  assert.equal(matchEqPreset(tweaked), 'custom');
  assert.equal(matchEqPreset(tweaked, 0.05), 'voice_presence', 'custom tolerance honoured');
  assert.equal(matchEqPreset(BOSE_EQ_PRESETS.imax_sub_punch), 'imax_sub_punch', 'accepts preset records');
  assert.equal(matchEqPreset('voice_clarity'), 'voice_presence', 'accepts preset ids/aliases');
  assert.equal(matchEqPreset(null), 'flat_reference');
});

test('preset catalog and band layout stay in parity with ParametricEqEngine.kt when present', () => {
  const kotlinPath = join(ROOT, 'android', 'core-xr', 'src', 'main', 'kotlin', 'com', 'bloodaura', 'core', 'audio', 'ParametricEqEngine.kt');
  if (!existsSync(kotlinPath)) return; // Android engine may live on another track; parity is enforced when it is present
  const kt = readFileSync(kotlinPath, 'utf8');

  const freqMatch = kt.match(/val BAND_FREQUENCIES_HZ: List<Float> =\s*listOf\(([^)]+)\)/);
  const qMatch = kt.match(/val BAND_Q: List<Float> = listOf\(([^)]+)\)/);
  const shapeMatch = kt.match(/val BAND_SHAPES: List<ParametricEqShape> = listOf\(([\s\S]*?)\)\s*\n/);
  assert.ok(freqMatch, 'BAND_FREQUENCIES_HZ parsed from ParametricEqEngine.kt');
  assert.ok(qMatch, 'BAND_Q parsed from ParametricEqEngine.kt');
  assert.ok(shapeMatch, 'BAND_SHAPES parsed from ParametricEqEngine.kt');

  assert.deepEqual(freqMatch[1].split(',').map((v) => parseFloat(v)), [...EQ_BANDS_HZ], 'band frequencies match the engine');
  const ktQ = qMatch[1].split(',').map((v) => parseFloat(v));
  assert.equal(ktQ.length, EQ_BAND_Q.length);
  ktQ.forEach((q, i) => approx(q, EQ_BAND_Q[i], 1e-12, `band Q ${i}`));
  const shapeMap = { LOW_SHELF: 'low_shelf', PEAKING: 'peaking', HIGH_SHELF: 'high_shelf' };
  const ktShapes = [...shapeMatch[1].matchAll(/ParametricEqShape\.(\w+)/g)].map((m) => shapeMap[m[1]]);
  assert.deepEqual(ktShapes, [...EQ_BAND_SHAPES], 'band shapes match the engine');
  assert.equal(EQ_SHELF_SLOPE, 1.0);

  // Parse every ParametricEqPreset entry and compare names, labels and gains.
  const enumStart = kt.indexOf('enum class ParametricEqPreset');
  const enumEnd = enumStart >= 0 ? kt.indexOf('\n}', enumStart) : -1;
  assert.ok(enumStart >= 0 && enumEnd > enumStart, 'ParametricEqPreset enum found');
  const enumBlock = kt.slice(enumStart, enumEnd);
  const ktPresets = [...enumBlock.matchAll(/([A-Z][A-Z0-9_]+)\(\s*displayName = "([^"]+)",\s*description = "([^"]+)",\s*gainsDb = listOf\(([^)]+)\)/g)]
    .map((m) => ({ name: m[1], label: m[2], gains: m[4].split(',').map((v) => parseFloat(v)) }));
  assert.equal(ktPresets.length, BOSE_EQ_PRESET_IDS.length, 'engine exposes the same number of presets');
  ktPresets.forEach((ktPreset, i) => {
    const mine = BOSE_EQ_PRESETS[BOSE_EQ_PRESET_IDS[i]];
    assert.equal(mine.enginePreset, ktPreset.name, `preset ${i} engine enum name`);
    assert.equal(mine.label, ktPreset.label, `preset ${i} display name`);
    assert.equal(mine.gains.length, ktPreset.gains.length);
    ktPreset.gains.forEach((gain, band) => approx(gain, mine.gains[band], 1e-9, `${ktPreset.name} band ${band}`));
  });
});

/* ══════════════════════════════════════════════════════════════════════════
   3. evaluateEqCurveDb — ParametricEqEngine biquad composite response
   ══════════════════════════════════════════════════════════════════════════ */

test('evaluateEqCurveDb returns a flat 0 dB response for flat, null, zeroed or bypassed curves', () => {
  const probes = [20, 31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000, 20000];
  for (const f of probes) {
    assert.equal(evaluateEqCurveDb(zeros(), f), 0);
    assert.equal(evaluateEqCurveDb('flat', f), 0);
    assert.equal(evaluateEqCurveDb('flat_reference', f), 0);
    assert.equal(evaluateEqCurveDb(BOSE_EQ_PRESETS.flat_reference, f), 0);
    assert.equal(evaluateEqCurveDb(null, f), 0);
    assert.equal(evaluateEqCurveDb(undefined, f), 0);
    // Bypass forces flat response even for loud presets.
    assert.equal(evaluateEqCurveDb(BOSE_EQ_PRESETS.imax_sub_punch, f, { bypass: true }), 0);
    assert.equal(evaluateEqCurveDb('gaming_footsteps', f, { bypassed: true }), 0);
  }
});

test('peaking bands 1..8 hit full gain at centre; low/high shelves hit half at the corner', () => {
  // Engine peaking bands: exact band gain at the centre frequency.
  for (let band = 1; band <= 8; band += 1) {
    for (const gain of [-12, -6, -1.5, 2.5, 6, 12]) {
      const db = evaluateEqCurveDb(singleBand(band, gain), EQ_BANDS_HZ[band]);
      approx(db, gain, 1e-7, `band ${band} gain ${gain}`);
    }
  }
  // Band 0 = low shelf at 31 Hz: full gain at DC, half gain at the corner, ~0 far above.
  for (const gain of [-12, -6, 3, 7.5, 12]) {
    const low = singleBand(0, gain);
    approx(evaluateEqCurveDb(low, 31), gain / 2, 1e-7, `low shelf corner gain ${gain}`);
    approx(evaluateEqCurveDb(low, 0), gain, 1e-7, 'low shelf full gain at DC');
    assert.ok(Math.abs(evaluateEqCurveDb(low, 1000)) < 0.01, 'low shelf flat far above corner');
    assert.ok(Math.abs(evaluateEqCurveDb(low, 10)) > Math.abs(gain) * 0.9, 'low shelf near full gain at 10 Hz');
  }
  // Band 9 = high shelf at 16 kHz: half gain at the corner, full gain at Nyquist, ~0 far below.
  for (const gain of [-12, -6, 3, 7.5, 12]) {
    const high = singleBand(9, gain);
    approx(evaluateEqCurveDb(high, 16000), gain / 2, 1e-7, `high shelf corner gain ${gain}`);
    approx(evaluateEqCurveDb(high, 24000), gain, 1e-7, 'high shelf full gain at Nyquist');
    assert.ok(Math.abs(evaluateEqCurveDb(high, 125)) < 0.05, 'high shelf flat far below corner');
    assert.ok(Math.abs(evaluateEqCurveDb(high, 20000)) > Math.abs(gain) * 0.9, 'high shelf near full boost at 20 kHz');
  }
  // Half-gain shelf midpoint holds at other sample rates too.
  approx(evaluateEqCurveDb(singleBand(0, 6), 31, { sampleRate: 44100 }), 3, 1e-6);
  approx(evaluateEqCurveDb(singleBand(9, 6), 16000, { sampleRate: 44100 }), 3, 1e-6);
  // Per-band Q table: passing EQ_BAND_Q[5] explicitly matches the default 1 kHz bell.
  assert.equal(
    evaluateEqCurveDb(singleBand(5, 4), 1000, { q: EQ_BAND_Q[5], sampleRate: EQ_DEFAULT_SAMPLE_RATE }),
    evaluateEqCurveDb(singleBand(5, 4), 1000),
  );
  // And the engine Q values are actually used (Q=1.1 for 1 kHz vs generic default 0.707).
  assert.notEqual(evaluateEqCurveDb(singleBand(5, 4), 500), evaluateEqCurveDb(singleBand(5, 4), 500, { q: 0.707 }));
});

test('peaking response is localised around the centre frequency and symmetric in gain sign', () => {
  const boost = singleBand(5, 6); // 1 kHz +6 dB (Q = 1.1)
  const cut = singleBand(5, -6);
  // Far-away bands are essentially untouched.
  for (const f of [20, 31, 62, 16000, 20000]) {
    assert.ok(Math.abs(evaluateEqCurveDb(boost, f)) < 0.05, `far field @${f}`);
  }
  // Halfway (in log frequency) neighbours are boosted, but less than the center.
  const halfBelow = evaluateEqCurveDb(boost, Math.sqrt(500 * 1000));
  const halfAbove = evaluateEqCurveDb(boost, Math.sqrt(1000 * 2000));
  assert.ok(halfBelow > 0.5 && halfBelow < 6, `halfBelow=${halfBelow}`);
  assert.ok(halfAbove > 0.5 && halfAbove < 6, `halfAbove=${halfAbove}`);
  // Positive/negative gains mirror each other exactly in dB for bells and shelves.
  for (const f of [10, 20, 31, 62, 250, 500, 707, 1000, 1414, 4000, 16000, 20000, 24000]) {
    approx(evaluateEqCurveDb(boost, f), -evaluateEqCurveDb(cut, f), 1e-9, `mirror @${f}`);
    approx(evaluateEqCurveDb(singleBand(0, 6), f), -evaluateEqCurveDb(singleBand(0, -6), f), 1e-9, `low-shelf mirror @${f}`);
    approx(evaluateEqCurveDb(singleBand(9, 6), f), -evaluateEqCurveDb(singleBand(9, -6), f), 1e-9, `high-shelf mirror @${f}`);
  }
});

test('composite response equals the dB sum of every single-band filter (biquad cascade)', () => {
  const gains = [4, -2, 3, 0, 0, 1.5, 0, -3, 2, 0];
  const probes = [20, 31, 45, 62, 90, 125, 180, 360, 720, 1440, 2880, 5760, 11520, 19000];
  for (const f of probes) {
    let sum = 0;
    for (let i = 0; i < gains.length; i += 1) {
      if (gains[i]) sum += evaluateEqCurveDb(singleBand(i, gains[i]), f);
    }
    approx(evaluateEqCurveDb(gains, f), sum, 1e-9, `linearity @${f}`);
  }
  // Presets produce the expected directional tilt at key frequencies.
  assert.ok(evaluateEqCurveDb('imax_sub_punch', 20) > 5.5);
  assert.ok(evaluateEqCurveDb('imax_sub_punch', 62) > 5.5);
  assert.ok(evaluateEqCurveDb('imax_sub_punch', 62) > evaluateEqCurveDb('bose_open_ear_comp', 62) + 1);
  assert.ok(evaluateEqCurveDb('gaming_footsteps', 4000) > 4);
  assert.ok(evaluateEqCurveDb('gaming_footsteps', 250) < -1.5);
  assert.ok(evaluateEqCurveDb('voice_presence', 1000) > 2);
  assert.ok(evaluateEqCurveDb('voice_presence', 2000) > 3);
  assert.ok(evaluateEqCurveDb('voice_presence', 31) < -1);
  assert.ok(evaluateEqCurveDb('bose_open_ear_comp', 16000) > 1);
  assert.ok(evaluateEqCurveDb('bose_open_ear_comp', 0) > 3.5);
  // Engine DC / Nyquist law: only the shelves contribute at the extreme ends,
  // so response(0 Hz) == low-shelf band gain and response(Nyquist) == high-shelf band gain.
  for (const id of BOSE_EQ_PRESET_IDS) {
    approx(evaluateEqCurveDb(id, 0), BOSE_EQ_PRESETS[id].gains[0], 0.02, `${id} DC = low-shelf gain`);
    approx(evaluateEqCurveDb(id, 24000), BOSE_EQ_PRESETS[id].gains[9], 0.02, `${id} Nyquist = high-shelf gain`);
  }
});

test('evaluateEqCurveDb supports preset ids, records, swapped args and custom filter options', () => {
  const freq = 125;
  const expected = evaluateEqCurveDb(BOSE_EQ_PRESETS.imax_sub_punch.gains, freq);
  assert.equal(evaluateEqCurveDb('imax_sub_punch', freq), expected);
  assert.equal(evaluateEqCurveDb('cinema_bass', freq), expected, 'protocol alias works');
  assert.equal(evaluateEqCurveDb('cinema', freq), expected, 'short alias works');
  assert.equal(evaluateEqCurveDb('IMAX_SUB_PUNCH', freq), expected, 'engine enum name works');
  assert.equal(evaluateEqCurveDb('IMAX Sub Punch', freq), expected, 'display name works');
  assert.equal(evaluateEqCurveDb(BOSE_EQ_PRESETS.imax_sub_punch, freq), expected);
  assert.equal(evaluateEqCurveDb({ gains: BOSE_EQ_PRESETS.imax_sub_punch.gains }, freq), expected);
  assert.equal(evaluateEqCurveDb(freq, 'imax_sub_punch'), expected, 'swapped (freq, preset) signature');
  assert.equal(evaluateEqCurveDb(freq, BOSE_EQ_PRESETS.imax_sub_punch.gains), expected, 'swapped (freq, gains) signature');
  assert.equal(evaluateEqCurveDb(new Float32Array(BOSE_EQ_PRESETS.imax_sub_punch.gains), freq), expected);

  // Higher Q narrows the bell: less spill into the neighbouring band centre.
  const single = singleBand(5, 6);
  const qLow = evaluateEqCurveDb(single, 500, { q: 0.7 });
  const qDefault = evaluateEqCurveDb(single, 500, { q: 1.1 });
  const qHigh = evaluateEqCurveDb(single, 500, { q: 4 });
  assert.ok(qLow > qDefault && qDefault > qHigh && qHigh > 0, `Q narrowing: ${qLow} > ${qDefault} > ${qHigh}`);
  approx(evaluateEqCurveDb(single, 500), qDefault, 1e-12, 'default 1 kHz Q is 1.1');
  approx(evaluateEqCurveDb(single, 1000, { q: 4 }), 6, 1e-9);

  // Custom sample rate keeps the centre gain exact (digital biquad invariant).
  approx(evaluateEqCurveDb(single, 1000, { sampleRate: 44100 }), 6, 1e-7);
  approx(evaluateEqCurveDb(single, 1000, { sampleRate: 96000 }), 6, 1e-7);

  // Custom band grids default to peaking bells; shapes can be supplied explicitly.
  approx(evaluateEqCurveDb([3, 0], 100, { bandsHz: [100, 1000] }), 3, 1e-7);
  approx(evaluateEqCurveDb([0, 3], 1000, { bandsHz: [100, 1000] }), 3, 1e-7);
  assert.ok(evaluateEqCurveDb([3, 0], 1000, { bandsHz: [100, 1000] }) < 0.1, 'one decade away spill stays tiny');
  approx(evaluateEqCurveDb([3, 0], 100, { bandsHz: [100, 1000], shapes: ['low_shelf', 'peaking'] }), 1.5, 1e-7, 'explicit low shelf hits half gain at corner');
  approx(evaluateEqCurveDb([0, 3], 1000, { bandsHz: [100, 1000], shapes: ['peaking', 'high_shelf'] }), 1.5, 1e-7, 'explicit high shelf hits half gain at corner');
  // Per-band Q overrides via `qs` and shelf slope option.
  const spillDefault = evaluateEqCurveDb([3, 0], 1000, { bandsHz: [100, 1000] });
  const spillNarrow = evaluateEqCurveDb([3, 0], 1000, { bandsHz: [100, 1000], q: 4 });
  assert.ok(spillNarrow < spillDefault, 'higher Q reduces remote spill');
  approx(evaluateEqCurveDb(singleBand(0, 6), 31, { shelfSlope: 0.5 }), 3, 1e-6, 'shelf corner is half gain for any slope');
});

test('evaluateEqCurveDb is finite and bounded for edge-case inputs', () => {
  const gains = BOSE_EQ_PRESETS.imax_sub_punch.gains;
  for (const f of [NaN, Infinity, -Infinity, 'abc', '', null, true, {}, []]) {
    assert.equal(evaluateEqCurveDb(gains, f), 0, `non-finite frequency ${String(f)} returns 0`);
  }
  // Omitting the frequency defaults to the 1 kHz reference frequency.
  assert.equal(evaluateEqCurveDb(gains, undefined), evaluateEqCurveDb(gains, 1000));
  assert.equal(evaluateEqCurveDb(gains), evaluateEqCurveDb(gains, 1000));
  for (const f of [-50, 0, 1e-6, 1, 24000, 50000, 1e6]) {
    assert.ok(Number.isFinite(evaluateEqCurveDb(gains, f)), `finite for frequency ${String(f)}`);
  }
  // Engine clamping: <= 0 Hz evaluates at DC, >= Nyquist evaluates at Nyquist.
  approx(evaluateEqCurveDb(gains, -50), evaluateEqCurveDb(gains, 0), 1e-12);
  approx(evaluateEqCurveDb(gains, -50), gains[0], 0.02);
  approx(evaluateEqCurveDb(gains, 0), gains[0], 0.02);
  approx(evaluateEqCurveDb(gains, 50000), evaluateEqCurveDb(gains, 24000), 1e-12);
  approx(evaluateEqCurveDb(gains, 1e6), gains[9], 0.02);
  // Stacked +12 dB gains stay finite (no NaN/Infinity).
  const extreme = new Array(10).fill(12);
  for (const f of EQ_BANDS_HZ) {
    const value = evaluateEqCurveDb(extreme, f);
    assert.ok(Number.isFinite(value) && value > 0 && value <= 24 * 10);
  }
  // Sample rate clamps to 8000 .. 192000 Hz like ParametricEqEngine; bad values fall back to 48 kHz.
  const single = singleBand(5, 6);
  approx(evaluateEqCurveDb(single, 1000, { sampleRate: 1 }), evaluateEqCurveDb(single, 1000, { sampleRate: 8000 }), 1e-9);
  approx(evaluateEqCurveDb(single, 1000, { sampleRate: 1e9 }), evaluateEqCurveDb(single, 1000, { sampleRate: 192000 }), 1e-9);
  approx(evaluateEqCurveDb(single, 1000, { sampleRate: NaN }), 6, 1e-9);
  // Bad q / shelfSlope options are sanitised instead of throwing.
  approx(evaluateEqCurveDb(single, 1000, { q: -3 }), 6, 1e-9);
  approx(evaluateEqCurveDb(single, 1000, { q: 'nope' }), 6, 1e-9);
  approx(evaluateEqCurveDb(singleBand(0, 6), 31, { shelfSlope: 0 }), 3, 1e-6);
  approx(evaluateEqCurveDb(singleBand(0, 6), 31, { shelfSlope: 100 }), 3, 1e-6);
});

test('sampleEqCurveDb samples log-spaced points and honours count/options', () => {
  const pts = sampleEqCurveDb('bose_open_ear_comp', 96);
  assert.equal(pts.length, 96);
  approx(pts[0].freq, 20, 1e-9);
  approx(pts[pts.length - 1].freq, 20000, 1e-6);
  for (let i = 0; i < pts.length; i += 1) {
    assert.ok(pts[i].db === evaluateEqCurveDb('bose_open_ear_comp', pts[i].freq));
    assert.ok(pts[i].db === evaluateEqCurveDb('bose_spatial', pts[i].freq), 'protocol alias samples identically');
    if (i > 0) {
      assert.ok(pts[i].freq > pts[i - 1].freq);
      assert.ok(pts[i].t > pts[i - 1].t);
    }
  }
  assert.equal(sampleEqCurveDb(zeros(), 1).length, 2, 'minimum 2 points');
  const flat = sampleEqCurveDb('imax_sub_punch', 12, { bypass: true });
  assert.ok(flat.every((p) => p.db === 0));
  const custom = sampleEqCurveDb('flat_reference', 5, { minHz: 100, maxHz: 1000 });
  approx(custom[0].freq, 100, 1e-9);
  approx(custom[4].freq, 1000, 1e-9);
  assert.ok(custom.every((p) => p.db === 0));
});

/* ══════════════════════════════════════════════════════════════════════════
   4. generateSyntheticSpectrum — deterministic 32-band source
   ══════════════════════════════════════════════════════════════════════════ */

test('SPECTRUM_FREQUENCIES_HZ & spectrumFrequencies span 20 Hz to 20 kHz logarithmically', () => {
  assert.equal(SPECTRUM_FREQUENCIES_HZ.length, 32);
  assert.ok(Object.isFrozen(SPECTRUM_FREQUENCIES_HZ));
  assert.equal(SPECTRUM_FREQUENCIES_HZ[0], 20);
  approx(SPECTRUM_FREQUENCIES_HZ[31], 20000, 1e-3);
  for (let i = 1; i < SPECTRUM_FREQUENCIES_HZ.length; i += 1) {
    assert.ok(SPECTRUM_FREQUENCIES_HZ[i] > SPECTRUM_FREQUENCIES_HZ[i - 1]);
    const ratio = SPECTRUM_FREQUENCIES_HZ[i] / SPECTRUM_FREQUENCIES_HZ[i - 1];
    approx(ratio, 1000 ** (1 / 31), 1e-3, 'constant log spacing');
  }
  const custom = spectrumFrequencies(5, 100, 1600);
  assert.equal(custom.length, 5);
  assert.equal(custom[0], 100);
  approx(custom[4], 1600, 1e-6);
  assert.equal(spectrumFrequencies(0).length, 2, 'clamped to at least 2 bins');
  assert.equal(spectrumFrequencies(NaN).length, 32);
});

test('generateSyntheticSpectrum returns 32 finite, bounded, deterministic amplitudes', () => {
  const s0 = generateSyntheticSpectrum(0);
  assert.ok(Array.isArray(s0));
  assert.equal(s0.length, SPECTRUM_BANDS);
  for (const value of s0) {
    assert.ok(Number.isFinite(value));
    assert.ok(value >= 0.02 && value <= 0.98, `bounded value ${value}`);
  }
  assert.deepEqual(generateSyntheticSpectrum(0), s0, 'pure & deterministic');
  assert.deepEqual(generateSyntheticSpectrum(1.25), generateSyntheticSpectrum(1.25));
  // Non-trivial movement over time and across seeds.
  const s1 = generateSyntheticSpectrum(0.3);
  const s2 = generateSyntheticSpectrum(0.4);
  const diff = s1.reduce((sum, v, i) => sum + Math.abs(v - s2[i]), 0) / s1.length;
  assert.ok(diff > 0.015, `spectrum should move over time (mean abs diff ${diff})`);
  // Continuity: 10 ms apart is smoother than 100 ms apart.
  const near = generateSyntheticSpectrum(0.31);
  const nearDiff = s1.reduce((sum, v, i) => sum + Math.abs(v - near[i]), 0) / s1.length;
  assert.ok(nearDiff < diff, 'spectrum evolves smoothly frame to frame');
  const otherSeed = generateSyntheticSpectrum(0.3, { seed: 12345 });
  const seedDiff = s1.reduce((sum, v, i) => sum + Math.abs(v - otherSeed[i]), 0) / s1.length;
  assert.ok(seedDiff > 0.01, 'different seeds give different texture');
});

test('generateSyntheticSpectrum loops seamlessly on a 64 s period and normalises time', () => {
  assert.equal(SYNTH_PERIOD_SEC, 64);
  for (const t of [0, 0.75, 13.37, 63.2]) {
    const a = generateSyntheticSpectrum(t);
    const b = generateSyntheticSpectrum(t + SYNTH_PERIOD_SEC);
    const c = generateSyntheticSpectrum(t + SYNTH_PERIOD_SEC * 3);
    for (let i = 0; i < a.length; i += 1) {
      approx(a[i], b[i], 1e-6, `loop t=${t} i=${i}`);
      approx(a[i], c[i], 1e-6, `loop x3 t=${t} i=${i}`);
    }
  }
  assert.deepEqual(generateSyntheticSpectrum(-1), generateSyntheticSpectrum(63));
  assert.deepEqual(generateSyntheticSpectrum(-0.25), generateSyntheticSpectrum(63.75));
  assert.deepEqual(generateSyntheticSpectrum(NaN), generateSyntheticSpectrum(0));
  assert.deepEqual(generateSyntheticSpectrum(Infinity), generateSyntheticSpectrum(0));
  // Object argument form.
  assert.deepEqual(generateSyntheticSpectrum({ time: 0.3 }), generateSyntheticSpectrum(0.3));
  assert.deepEqual(generateSyntheticSpectrum({ t: 0.3 }), generateSyntheticSpectrum(0.3));
});

test('generateSyntheticSpectrum options: bandCount, energy, range and seed clamping', () => {
  const small = generateSyntheticSpectrum(0.5, { bandCount: 16 });
  assert.equal(small.length, 16);
  assert.ok(small.every((v) => v >= 0.02 && v <= 0.98));
  assert.equal(generateSyntheticSpectrum(0.5, { bandCount: 1 }).length, 2);
  assert.equal(generateSyntheticSpectrum(0.5, { bandCount: 999 }).length, 256);

  // Energy raises overall level monotonically and clamps at 0.2 .. 2.5.
  const levels = [0.2, 0.5, 1, 1.6, 2.5].map((energy) => mean(generateSyntheticSpectrum(0.5, { energy })));
  for (let i = 1; i < levels.length; i += 1) assert.ok(levels[i] > levels[i - 1], 'energy increases mean level');
  assert.deepEqual(generateSyntheticSpectrum(0.5, { energy: 0 }), generateSyntheticSpectrum(0.5, { energy: 0.2 }));
  assert.deepEqual(generateSyntheticSpectrum(0.5, { energy: 50 }), generateSyntheticSpectrum(0.5, { energy: 2.5 }));
  assert.deepEqual(generateSyntheticSpectrum(0.5, { energy: NaN }), generateSyntheticSpectrum(0.5, { energy: 1 }));
});

test('generateSyntheticSpectrum eqGains shapes the spectrum using the parametric curve', () => {
  const t = 0.3;
  const raw = generateSyntheticSpectrum(t);
  const gaming = generateSyntheticSpectrum(t, { eqGains: 'gaming_footsteps' });
  const idx4k = SPECTRUM_FREQUENCIES_HZ.findIndex((f) => f >= 4000);
  const idx250 = SPECTRUM_FREQUENCIES_HZ.findIndex((f) => f >= 250);
  assert.ok(gaming[idx4k] > raw[idx4k], 'footstep lift boosts the ~4 kHz bin');
  assert.ok(gaming[idx250] < raw[idx250], 'low-mid scoop cuts the ~250 Hz bin');
  // Preset id, preset record, raw gains, protocol alias and swapped arguments all agree.
  assert.deepEqual(generateSyntheticSpectrum(t, { eqGains: 'voice_presence' }), generateSyntheticSpectrum(t, { eqGains: BOSE_EQ_PRESETS.voice_presence.gains }));
  assert.deepEqual(generateSyntheticSpectrum(t, { eqGains: 'voice_clarity' }), generateSyntheticSpectrum(t, { eqGains: BOSE_EQ_PRESETS.voice_presence.gains }));
  assert.deepEqual(generateSyntheticSpectrum(t, { eqGains: BOSE_EQ_PRESETS.voice_presence }), generateSyntheticSpectrum(t, { eqGains: BOSE_EQ_PRESETS.voice_presence.gains }));
  // Bypass ignores eqGains entirely.
  assert.deepEqual(generateSyntheticSpectrum(t, { eqGains: 'imax_sub_punch', bypass: true }), raw);
  // Flat EQ does not change the spectrum (all gains 0 dB -> ×1).
  assert.deepEqual(generateSyntheticSpectrum(t, { eqGains: 'flat_reference' }), raw);
  assert.deepEqual(generateSyntheticSpectrum(t, { eqGains: 'flat' }), raw);
  // Every shaped sample stays bounded.
  for (const value of generateSyntheticSpectrum(t, { eqGains: 'imax_sub_punch', energy: 2 })) {
    assert.ok(value >= 0.02 && value <= 0.98);
  }
});

test('generateSyntheticSpectrum has a lively non-uniform moving profile', () => {
  // Averaging across the 64 s loop gives a rich, non-flat spectral profile.
  const avg = new Array(32).fill(0);
  let frames = 0;
  for (let t = 0; t < SYNTH_PERIOD_SEC; t += 0.25) {
    const s = generateSyntheticSpectrum(t);
    for (let i = 0; i < 32; i += 1) avg[i] += s[i];
    frames += 1;
  }
  for (let i = 0; i < 32; i += 1) avg[i] /= frames;
  assert.ok(Math.max(...avg) - Math.min(...avg) > 0.15, 'profile is not flat');
  assert.ok(avg.every((v) => v > 0.25 && v < 0.8), 'all 32 bins stay lively across the loop');
  // Bass "kick" pulses produce frame-to-frame motion in the low bins.
  const lowA = mean(generateSyntheticSpectrum(0.02).slice(0, 6));
  const lowB = mean(generateSyntheticSpectrum(0.27).slice(0, 6));
  assert.ok(Math.abs(lowA - lowB) > 0.03, 'kick envelope modulates the bass bins');
});

/* ══════════════════════════════════════════════════════════════════════════
   5. Layout & coordinate mapping helpers
   ══════════════════════════════════════════════════════════════════════════ */

test('computeVisualizerLayout splits spectrum and EQ zones on a shared x axis', () => {
  const l = computeVisualizerLayout(960, 460);
  assert.equal(l.width, 960);
  assert.equal(l.height, 460);
  assert.equal(l.spectrum.x0, l.eq.x0);
  assert.equal(l.spectrum.x1, l.eq.x1);
  assert.equal(l.spectrum.width, l.eq.width);
  assert.equal(l.spectrum.x0, l.padding.left);
  assert.equal(l.spectrum.x1, 960 - l.padding.right);
  assert.ok(l.spectrum.y0 >= 24, 'caption strip above spectrum');
  assert.ok(l.spectrum.y1 < l.eq.y0, 'spectrum zone sits above EQ zone');
  assert.ok(l.dividerY > l.spectrum.y1 && l.dividerY < l.eq.y0, 'frequency strip between zones');
  assert.ok(l.eq.y1 <= 460 - l.padding.bottom + 1e-9);
  assert.ok(l.eq.height >= 120, 'EQ zone tall enough to drag');
  approx(l.zeroY, l.eq.y0 + l.eq.height / 2, 1e-9);
  assert.equal(l.minHz, 20);
  assert.equal(l.maxHz, 20000);
  assert.equal(l.dbRange, 15);
  assert.equal(l.bandCount, 10);
});

test('computeVisualizerLayout clamps tiny/invalid dimensions and narrows padding on mobile', () => {
  const tiny = computeVisualizerLayout(10, 10);
  assert.equal(tiny.width, 260);
  assert.equal(tiny.height, 220);
  const defaults = computeVisualizerLayout();
  assert.equal(defaults.width, 960);
  assert.equal(defaults.height, 460);
  assert.equal(computeVisualizerLayout(NaN, NaN).width, 960);
  const narrow = computeVisualizerLayout(360, 380);
  assert.equal(narrow.padding.left, 36);
  assert.ok(narrow.eq.height > 80);
  assert.ok(narrow.eq.y1 <= 380);
});

test('frequencyToX / xToFrequency round-trip logarithmically across 20 Hz .. 20 kHz', () => {
  const l = computeVisualizerLayout(960, 460);
  for (const f of [20, 32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000, 20000]) {
    const x = frequencyToX(f, l);
    assert.ok(x >= l.eq.x0 - 1e-9 && x <= l.eq.x1 + 1e-9);
    approx(xToFrequency(x, l), f, 1e-6, `round-trip ${f} Hz`);
  }
  // Octaves are evenly spaced on the log axis.
  const octave1 = frequencyToX(64, l) - frequencyToX(32, l);
  const octave2 = frequencyToX(8000, l) - frequencyToX(4000, l);
  approx(octave1, octave2, 1e-9, 'equal octave widths');
  // Out-of-range frequencies clamp to the plot edges.
  assert.equal(frequencyToX(1, l), l.eq.x0);
  assert.equal(frequencyToX(100000, l), l.eq.x1);
  assert.equal(frequencyToX(NaN, l), l.eq.x0);
  approx(xToFrequency(-999, l), 20, 1e-9);
  approx(xToFrequency(99999, l), 20000, 1e-6);
});

test('dbToY / yToDb round-trip the ±15 dB display range and clamp', () => {
  const l = computeVisualizerLayout(960, 460);
  assert.equal(dbToY(15, l), l.eq.y0);
  assert.equal(dbToY(-15, l), l.eq.y1);
  approx(dbToY(0, l), l.zeroY, 1e-9);
  for (const db of [-15, -12, -6, -2.5, 0, 1.5, 6, 12, 15]) {
    const y = dbToY(db, l);
    assert.ok(y >= l.eq.y0 - 1e-9 && y <= l.eq.y1 + 1e-9);
    approx(yToDb(y, l), db, 1e-9, `db round-trip ${db}`);
  }
  assert.equal(dbToY(999, l), l.eq.y0, 'clamped to top');
  assert.equal(dbToY(-999, l), l.eq.y1, 'clamped to bottom');
  assert.equal(dbToY(NaN, l), l.zeroY);
  // Higher dB is higher on screen (smaller y).
  assert.ok(dbToY(6, l) < dbToY(0, l) && dbToY(0, l) < dbToY(-6, l));
  // Helpers work without an explicit layout.
  approx(dbToY(0), dbToY(0, computeVisualizerLayout()), 1e-9);
  approx(frequencyToX(1000), frequencyToX(1000, computeVisualizerLayout()), 1e-9);
});

/* ══════════════════════════════════════════════════════════════════════════
   6. mountAudioVisualizer — mounting, rendering & accessibility
   ══════════════════════════════════════════════════════════════════════════ */

test('mountAudioVisualizer returns null for invalid containers and never throws', () => {
  for (const bad of [null, undefined, {}, 'div', 42, [], { appendChild: 'nope' }]) {
    assert.equal(mountAudioVisualizer(bad), null);
  }
});

test('mount builds the standalone UI scaffold, injects one scoped stylesheet and draws a frame', () => {
  const env = setupEnv();
  const { controller, doc, container, ctx } = env;
  assert.ok(controller, 'controller returned');
  assert.ok(container.children.includes(controller.rootEl));
  assert.equal(controller.rootEl.parentNode, container);
  assert.ok(controller.rootEl.classList.contains('bav'));

  // Stylesheet injected once with scoped .bav rules and reduced-motion support.
  const styleEls = doc.head.allDescendants().filter((el) => el.tagName === 'STYLE');
  assert.equal(styleEls.length, 1);
  assert.equal(styleEls[0].id, 'bav-styles');
  assert.match(styleEls[0].textContent, /\.bav-canvas/);
  assert.match(styleEls[0].textContent, /prefers-reduced-motion: reduce/);
  assert.match(styleEls[0].textContent, /\.bav-pill\.is-active/);

  // A second mount reuses the stylesheet.
  const otherContainer = doc.createElement('div');
  doc.body.appendChild(otherContainer);
  const other = mountAudioVisualizer(otherContainer, { width: 800, height: 400, autoStart: false });
  assert.ok(other);
  assert.equal(doc.head.allDescendants().filter((el) => el.tagName === 'STYLE').length, 1);
  other.destroy();

  // Canvas: accessible, focusable, sized with DPR transform.
  const canvas = controller.canvas;
  assert.equal(canvas.tagName, 'CANVAS');
  assert.equal(canvas.getAttribute('tabindex'), '0');
  assert.equal(canvas.getAttribute('role'), 'img');
  assert.match(canvas.getAttribute('aria-label'), /32-band/i);
  assert.match(canvas.getAttribute('aria-label'), /Drag/i);
  assert.match(canvas.getAttribute('aria-label'), /arrow/i);
  assert.equal(canvas.width, 960);
  assert.equal(canvas.height, 460);
  assert.ok(ctx.calls.some((call) => call.name === 'setTransform'));
  const setTransformCall = ctx.calls.find((call) => call.name === 'setTransform');
  assert.deepEqual(setTransformCall.args, [1, 0, 0, 1, 0, 0]);

  // Header, preset pills, transport and action buttons.
  assert.equal(controller.elements.presetButtons.size, 5);
  assert.deepEqual([...controller.elements.presetButtons.keys()], [...BOSE_EQ_PRESET_IDS]);
  for (const [id, btn] of controller.elements.presetButtons) {
    assert.equal(btn.getAttribute('type'), 'button');
    assert.equal(btn.getAttribute('data-bav-preset'), id);
    assert.equal(btn.textContent, BOSE_EQ_PRESETS[id].label);
    assert.equal(btn.getAttribute('aria-pressed'), id === 'bose_open_ear_comp' ? 'true' : 'false');
  }
  assert.equal(controller.elements.transportBtn.getAttribute('type'), 'button');
  assert.equal(controller.elements.transportBtn.textContent, 'Play');
  assert.equal(controller.elements.bypassBtn.textContent, 'Bypass');
  assert.equal(controller.elements.resetBtn.textContent, 'Reset');
  assert.equal(controller.elements.auditionBtn.textContent, 'Audition');
  assert.equal(controller.elements.liveEl.getAttribute('aria-live'), 'polite');
  assert.match(controller.elements.hintEl.textContent, /double-click/i);
  assert.match(controller.elements.hintEl.textContent, /Shift/);

  // Initial frame drew the full scene.
  const drawnTexts = texts(ctx);
  for (const expected of [
    '32-BAND ADDITIVE SPECTRUM',
    'BOSE 10-BAND PARAMETRIC EQ · ±12 dB',
    '+12', '+6', '0', '-6', '-12',
    ...EQ_BAND_LABELS,
  ]) {
    assert.ok(drawnTexts.includes(expected), `canvas should draw text "${expected}"`);
  }
});

test('initial canvas render uses additive crimson/cyan optics, 32 bars and 10 EQ nodes', () => {
  const env = setupEnv();
  const { ctx } = env;
  // Additive blending is used extensively (bars, glow strokes, halos, fills).
  const additive = ctx.ops.filter((op) => op.composite === 'lighter');
  assert.ok(additive.length > 80, `expected many additive ops, got ${additive.length}`);
  assert.ok(additive.some((op) => op.name === 'fill' && op.fillStyle && typeof op.fillStyle === 'object'));
  // Crimson and cyan are both present in gradients/shadows/styles.
  const colors = colorStrings(ctx);
  assert.ok(colors.some((c) => /255,\s*46,\s*88/.test(c)), 'crimson rgba used');
  assert.ok(colors.some((c) => /56,\s*189,\s*248/.test(c)), 'cyan rgba used');
  assert.ok(colors.some((c) => /245,\s*196,\s*81/.test(c)), 'gold peak caps used');
  // 10 band nodes + 10 halos = arcs at node radii and halo radii.
  const arcs = ctx.ops.filter((op) => op.name === 'arc');
  // Each node is drawn as a filled disc + stroked ring; the selected node is larger.
  const nodeArcs = arcs.filter((op) => op.args[2] === 5.4 || op.args[2] === 6.6);
  assert.equal(nodeArcs.length, 20, 'one disc + one ring per EQ band');
  assert.equal(nodeArcs.filter((op) => op.args[2] === 5.4).length, 18);
  const selectedArcs = nodeArcs.filter((op) => op.args[2] === 6.6);
  assert.equal(selectedArcs.length, 2, 'selected band is larger');
  // The selected band defaults to 1 kHz (index 5) and sits on the evaluated curve.
  for (const arc of selectedArcs) {
    approx(arc.args[0], frequencyToX(1000, env.controller.getLayout()), 0.01);
    approx(arc.args[1], dbToY(env.controller.getBandPoint(5).gainDb, env.controller.getLayout()), 0.01);
  }
  // Floor line + panel frame + grid strokes exist.
  assert.ok(ctx.ops.filter((op) => op.name === 'stroke').length > 20);
  assert.ok(ctx.ops.some((op) => op.name === 'strokeRect'));
  // 10 dashed band stems drawn.
  const stemStrokes = ctx.ops.filter((op) => op.name === 'stroke' && op.lineDash.length === 2 && op.lineDash[0] === 2);
  assert.equal(stemStrokes.length, 10, 'one stem per band');
});

test('default refit of a real canvas rect works and responds to resize + DPR', () => {
  const win = new FakeWindow();
  const doc = new FakeDocument(win);
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  win.devicePixelRatio = 2;
  const controller = mountAudioVisualizer(container, { width: 960, height: 460, autoStart: false });
  assert.equal(controller.devicePixelRatio, 2);
  assert.equal(controller.canvas.width, 1920);
  assert.equal(controller.canvas.height, 920);
  assert.equal(controller.canvasWidth, 960);
  controller.canvas.setRect({ width: 700, height: 380 });
  const changed = controller.resize();
  assert.equal(changed, true);
  assert.equal(controller.canvasWidth, 700);
  assert.equal(controller.canvasHeight, 380);
  assert.equal(controller.canvas.width, 1400);
  assert.equal(controller.canvas.height, 760);
  assert.equal(controller.getLayout().width, 700);
  // Same size again is a no-op.
  assert.equal(controller.resize(), false);
  // Window resize event triggers re-measure after rect change.
  controller.canvas.setRect({ width: 640, height: 360 });
  win.dispatchEvent({ type: 'resize' });
  assert.equal(controller.canvasWidth, 640);
  assert.equal(controller.canvas.width, 1280);
  controller.destroy();
});

test('devicePixelRatio is clamped to the 1 .. 2.5 range', () => {
  const low = setupEnv({ width: 800, height: 400 }, { dpr: 0.25 });
  assert.equal(low.controller.devicePixelRatio, 1);
  assert.equal(low.canvas.width, 800);
  assert.equal(low.canvas.height, 400);
  const high = setupEnv({ width: 800, height: 400 }, { dpr: 8 });
  assert.equal(high.controller.devicePixelRatio, 2.5);
  assert.equal(high.canvas.width, 2000);
  assert.equal(high.canvas.height, 1000);
});

test('ResizeObserver integration observes the container and disconnects on destroy', () => {
  FakeResizeObserver.instances.length = 0;
  const env = setupEnv({ autoStart: false, ResizeObserver: FakeResizeObserver });
  const { controller, container, ctx } = env;
  assert.equal(FakeResizeObserver.instances.length, 1);
  const observer = FakeResizeObserver.instances[0];
  assert.ok(observer.observed.includes(container));
  controller.canvas.setRect({ width: 820, height: 420 });
  ctx.resetOps();
  observer.trigger();
  assert.equal(controller.canvasWidth, 820);
  assert.equal(controller.canvas.width, 820);
  assert.ok(ctx.ops.length > 50, 'resize redraws while paused');
  controller.destroy();
  assert.equal(observer.disconnected, true);
});

test('headless mount works when canvas.getContext("2d") returns null', () => {
  const env = setupEnv({ autoStart: false }, { noContext: true });
  const { controller, ctx } = env;
  assert.equal(ctx, null);
  assert.equal(controller.ctx, null);
  assert.doesNotThrow(() => {
    controller.setPreset('cinema_bass');
    controller.setGain(3, 4.5);
    controller.setBypass(true);
  });
  assert.match(controller.elements.liveEl.textContent, /bypassed/i);
  assert.doesNotThrow(() => {
    controller.selectBand(4);
    controller.render(2);
    controller.step(16);
    controller.resize();
    controller.audition();
  });
  assert.equal(controller.getState().presetId, 'custom');
  assert.equal(controller.getGains()[3], 4.5);
  assert.match(controller.elements.liveEl.textContent, /audition pulse/i);
  assert.doesNotThrow(() => controller.destroy());
});

test('reduced-motion preference disables autoplay unless autoStart is explicitly true', () => {
  const sched = makeRafScheduler();
  const env = setupEnv(
    { requestAnimationFrame: sched.requestAnimationFrame, cancelAnimationFrame: sched.cancelAnimationFrame },
    { reducedMotion: true },
  );
  assert.equal(env.controller.running, false);
  assert.equal(sched.pendingCount, 0);
  assert.equal(env.controller.elements.transportBtn.textContent, 'Play');
  assert.ok(env.ctx.ops.length > 100, 'still paints the initial frame');
  env.controller.destroy();

  const sched2 = makeRafScheduler();
  const env2 = setupEnv(
    { autoStart: true, requestAnimationFrame: sched2.requestAnimationFrame, cancelAnimationFrame: sched2.cancelAnimationFrame },
    { reducedMotion: true },
  );
  assert.equal(env2.controller.running, true);
  assert.equal(sched2.pendingCount, 1);
  env2.controller.destroy();
});

/* ══════════════════════════════════════════════════════════════════════════
   7. spatialAudio integration & preset switching
   ══════════════════════════════════════════════════════════════════════════ */

test('mount adopts the spatialAudio eqPreset without mutating audio state', () => {
  const env = setupEnv({}, { eqPreset: 'cinema_bass' });
  const { controller, spatialAudio } = env;
  assert.equal(controller.presetId, 'imax_sub_punch', 'protocol cinema_bass maps to IMAX Sub Punch');
  assert.deepEqual(controller.getGains(), [...BOSE_EQ_PRESETS.imax_sub_punch.gains]);
  assert.equal(controller.elements.readoutEl.textContent, 'IMAX Sub Punch · ACTIVE');
  assert.equal(controller.elements.presetButtons.get('imax_sub_punch').getAttribute('aria-pressed'), 'true');
  assert.equal(controller.elements.presetButtons.get('bose_open_ear_comp').getAttribute('aria-pressed'), 'false');
  assert.equal(controller.getState().spatialPreset, 'cinema_bass');
  assert.deepEqual(spatialAudio.calls.setEqPreset, [], 'mount must not call setEqPreset');

  // Default bose_spatial maps to Bose Open-Ear Comp.
  const defaultEnv = setupEnv({});
  assert.equal(defaultEnv.controller.presetId, 'bose_open_ear_comp');
  // Engine enum names / display names are adopted too.
  const enumEnv = setupEnv({}, { eqPreset: 'VOICE_PRESENCE' });
  assert.equal(enumEnv.controller.presetId, 'voice_presence');
  assert.deepEqual(enumEnv.controller.getGains(), [...BOSE_EQ_PRESETS.voice_presence.gains]);
  // An unknown eqPreset falls back to the default preset.
  const fallback = setupEnv({}, { eqPreset: 'mystery' });
  assert.equal(fallback.controller.presetId, 'bose_open_ear_comp');
});

test('setPreset updates gains, DOM state, canvas and pushes protocol presets to spatialAudio', () => {
  const env = setupEnv({ autoStart: false });
  const { controller, spatialAudio, ctx } = env;
  ctx.resetOps();

  assert.equal(controller.setPreset('gaming_footsteps'), 'gaming_footsteps');
  assert.deepEqual(spatialAudio.calls.setEqPreset, ['gaming_footsteps']);
  assert.equal(spatialAudio.eqPreset, 'gaming_footsteps');
  assert.equal(controller.presetId, 'gaming_footsteps');
  assert.deepEqual(controller.getGains(), [...BOSE_EQ_PRESETS.gaming_footsteps.gains]);
  assert.equal(controller.elements.readoutEl.textContent, 'Gaming Footsteps · ACTIVE');
  assert.equal(controller.elements.presetButtons.get('gaming_footsteps').getAttribute('aria-pressed'), 'true');
  assert.equal(controller.elements.presetButtons.get('bose_open_ear_comp').getAttribute('aria-pressed'), 'false');
  assert.match(controller.elements.liveEl.textContent, /Gaming Footsteps/);
  assert.ok(ctx.ops.length > 50, 'canvas re-rendered on preset change');
  // Returned gains are a copy.
  const gains = controller.getGains();
  gains[0] = 99;
  assert.equal(controller.getGains()[0], BOSE_EQ_PRESETS.gaming_footsteps.gains[0]);

  // Flat Reference has no protocol eqPreset: no extra spatialAudio call.
  assert.equal(controller.setPreset('flat'), 'flat_reference');
  assert.deepEqual(spatialAudio.calls.setEqPreset, ['gaming_footsteps']);
  assert.deepEqual(controller.getGains(), zeros());
  assert.equal(controller.elements.readoutEl.textContent, 'Flat Reference · ACTIVE');

  // Protocol ids, engine enum names, display names and aliases resolve to the
  // canonical ParametricEqEngine preset and push the protocol id.
  assert.equal(controller.setPreset('cinema_bass'), 'imax_sub_punch');
  assert.equal(controller.setPreset('cinema'), 'imax_sub_punch');
  assert.equal(controller.setPreset('IMAX_SUB_PUNCH'), 'imax_sub_punch');
  assert.equal(controller.setPreset('voice_clarity'), 'voice_presence');
  assert.equal(controller.setPreset('voice'), 'voice_presence');
  assert.equal(controller.setPreset('VOICE_PRESENCE'), 'voice_presence');
  assert.equal(controller.setPreset('spatial'), 'bose_open_ear_comp');
  assert.equal(controller.setPreset('Bose Open-Ear Comp'), 'bose_open_ear_comp');
  assert.deepEqual(spatialAudio.calls.setEqPreset, [
    'gaming_footsteps',
    'cinema_bass', 'cinema_bass', 'cinema_bass',
    'voice_clarity', 'voice_clarity', 'voice_clarity',
    'bose_spatial', 'bose_spatial',
  ]);

  // Unknown ids fall back to bose_open_ear_comp (protocol bose_spatial).
  assert.equal(controller.setPreset('nope'), 'bose_open_ear_comp');
  assert.deepEqual(spatialAudio.calls.setEqPreset.at(-1), 'bose_spatial');

  // setPreset clears bypass and resets gains.
  controller.setBypass(true);
  controller.setPreset('cinema_bass');
  assert.equal(controller.bypassed, false);
  assert.deepEqual(controller.getGains(), [...BOSE_EQ_PRESETS.imax_sub_punch.gains]);

  // applyToAudio:false skips the engine.
  const before = spatialAudio.calls.setEqPreset.length;
  controller.setPreset('voice_clarity', { applyToAudio: false });
  assert.equal(spatialAudio.calls.setEqPreset.length, before);
  assert.equal(controller.presetId, 'voice_presence');
});

test('preset pill clicks drive state; engine failures are contained', () => {
  const env = setupEnv({ autoStart: false });
  click(env.controller.elements.presetButtons.get('imax_sub_punch'));
  assert.equal(env.controller.presetId, 'imax_sub_punch');
  assert.deepEqual(env.spatialAudio.calls.setEqPreset, ['cinema_bass']);
  click(env.controller.elements.presetButtons.get('voice_presence'));
  assert.equal(env.controller.presetId, 'voice_presence');
  assert.equal(env.spatialAudio.calls.setEqPreset.at(-1), 'voice_clarity');

  // spatialAudio whose setEqPreset throws must not break the visualizer.
  const throwingAudio = {
    eqPreset: 'bose_spatial',
    setEqPreset() { throw new Error('audio graph offline'); },
  };
  const doc = new FakeDocument(new FakeWindow());
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  const controller = mountAudioVisualizer(container, { spatialAudio: throwingAudio, autoStart: false, width: 800, height: 400 });
  assert.doesNotThrow(() => {
    assert.equal(controller.setPreset('imax_sub_punch'), 'imax_sub_punch');
  });
  assert.equal(controller.presetId, 'imax_sub_punch');
  assert.equal(controller.applyPresetToSpatialAudio('voice_clarity'), false);
  controller.destroy();
});

test('without spatialAudio or with a partial engine, all preset actions stay safe', () => {
  const env = setupEnv({ autoStart: false }, { spatial: false });
  const { controller } = env;
  assert.equal(controller.presetId, 'bose_open_ear_comp');
  assert.equal(controller.setPreset('cinema_bass'), 'imax_sub_punch');
  assert.equal(controller.applyPresetToSpatialAudio('cinema_bass'), false);
  assert.equal(controller.audition(), false, 'no engine -> visual pulse only');
  assert.ok(controller.getState().pulse > 0);
  // Partial engine: only eqPreset property present.
  const partial = { eqPreset: 'voice_clarity' };
  const doc = new FakeDocument(new FakeWindow());
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  const c2 = mountAudioVisualizer(container, { spatialAudio: partial, autoStart: false, width: 800, height: 400 });
  assert.equal(c2.presetId, 'voice_presence');
  assert.equal(c2.audition(), false);
  assert.doesNotThrow(() => c2.setPreset('cinema_bass'));
  assert.equal(c2.presetId, 'imax_sub_punch');
  c2.destroy();
});

test('mount integrates with a real AuraSpatialAudio engine instance (headless, no AudioContext)', () => {
  const audio = new AuraSpatialAudio();
  assert.equal(audio.supported, false, 'Node has no Web Audio context');
  const doc = new FakeDocument(new FakeWindow());
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  const controller = mountAudioVisualizer(container, { spatialAudio: audio, autoStart: false, width: 900, height: 430 });
  assert.equal(controller.presetId, 'bose_open_ear_comp', 'adopts engine default bose_spatial');
  assert.equal(audio.eqPreset, 'bose_spatial');

  // Selecting protocol presets drives the real engine's eqPreset property.
  for (const id of EQ_PRESET_IDS) {
    const resolved = controller.setPreset(id);
    assert.equal(resolved, resolveEqPreset(id).id);
    assert.equal(audio.eqPreset, id, `engine switched to ${id}`);
    assert.equal(controller.getState().spatialPreset, id);
  }
  // Flat Reference has no protocol eqPreset so the engine keeps its last preset.
  controller.setPreset('flat');
  assert.equal(controller.presetId, 'flat_reference');
  assert.equal(audio.eqPreset, 'voice_clarity');
  assert.equal(controller.audition(), false, 'headless engine returns false but never throws');
  assert.ok(controller.getState().pulse > 0.8);
  assert.doesNotThrow(() => controller.setGain(2, 3));
  assert.equal(controller.getState().presetId, 'custom');
  controller.destroy();
  audio.dispose();
});

test('initial gains option drives a custom or matched curve', () => {
  const custom = setupEnv({ gains: [1, 2, 3], autoStart: false });
  assert.equal(custom.controller.presetId, 'custom');
  assert.deepEqual(custom.controller.getGains(), [1, 2, 3, 0, 0, 0, 0, 0, 0, 0]);
  assert.equal(custom.controller.elements.readoutEl.textContent, 'Custom EQ · ACTIVE');
  for (const btn of custom.controller.elements.presetButtons.values()) {
    assert.equal(btn.getAttribute('aria-pressed'), 'false');
  }
  const matched = setupEnv({ gains: [...BOSE_EQ_PRESETS.voice_presence.gains], autoStart: false });
  assert.equal(matched.controller.presetId, 'voice_presence');
  const matchedImax = setupEnv({ gains: [...BOSE_EQ_PRESETS.imax_sub_punch.gains], autoStart: false });
  assert.equal(matchedImax.controller.presetId, 'imax_sub_punch');
  const explicit = setupEnv({ presetId: 'cinema', autoStart: false });
  assert.equal(explicit.controller.presetId, 'imax_sub_punch');
  const explicitProtocol = setupEnv({ presetId: 'bose_spatial', autoStart: false });
  assert.equal(explicitProtocol.controller.presetId, 'bose_open_ear_comp');
  const zero = setupEnv({ gains: zeros(), autoStart: false });
  assert.equal(zero.controller.presetId, 'flat_reference');
});

/* ══════════════════════════════════════════════════════════════════════════
   8. setGain / setGains / bypass API
   ══════════════════════════════════════════════════════════════════════════ */

test('setGain clamps, rounds, selects the band, marks custom and never touches audio', () => {
  const env = setupEnv({ autoStart: false });
  const { controller, spatialAudio, ctx } = env;
  assert.equal(controller.setPreset('flat'), 'flat_reference');
  const audioCallsBefore = spatialAudio.calls.setEqPreset.length;
  ctx.resetOps();

  assert.equal(controller.setGain(2, 5.555), 5.56);
  assert.equal(controller.getGains()[2], 5.56);
  assert.equal(controller.presetId, 'custom');
  assert.equal(controller.getState().selectedBand, 2);
  assert.equal(controller.elements.readoutEl.textContent, 'Custom EQ · ACTIVE');
  assert.equal(controller.elements.bandReadoutEl.textContent, `BAND 03/10 · 125 Hz · ${signedDb(controller.getBandPoint(2).gainDb)}`);
  assert.match(controller.elements.liveEl.textContent, /125 Hz/);
  assert.equal(spatialAudio.calls.setEqPreset.length, audioCallsBefore, 'custom edits are not pushed to the 4-preset engine');
  assert.ok(ctx.ops.length > 50, 'canvas redrawn');
  for (const btn of controller.elements.presetButtons.values()) {
    assert.equal(btn.getAttribute('aria-pressed'), 'false');
  }

  // Clamping, rounding and numeric strings.
  assert.equal(controller.setGain(0, 99), 12);
  assert.equal(controller.setGain(1, -99), -12);
  assert.equal(controller.setGain(3, '3.456'), 3.46);
  assert.equal(controller.setGain(4, 1.0), 1);

  // Invalid bands / values are ignored and return null.
  const snapshot = JSON.stringify(controller.getGains());
  for (const [idx, val] of [[-1, 3], [10, 3], [1.5, 3], [NaN, 3], ['x', 3], [2, NaN], [2, Infinity], [2, -Infinity], [2, 'abc']]) {
    assert.equal(controller.setGain(idx, val), null, `rejects (${String(idx)}, ${String(val)})`);
  }
  assert.equal(JSON.stringify(controller.getGains()), snapshot);

  // Setting a band exactly back to a preset curve rediscovers the preset.
  assert.equal(controller.setPreset('flat'), 'flat_reference');
  assert.equal(controller.setGain(5, 0), 0);
  assert.equal(controller.presetId, 'flat_reference', 'zero edit matches Flat Reference again');
  // Restoring IMAX Sub Punch gains via setGains syncs the engine.
  controller.setPreset('flat');
  controller.setGains([...BOSE_EQ_PRESETS.imax_sub_punch.gains]);
  assert.equal(controller.presetId, 'imax_sub_punch');
  assert.equal(spatialAudio.calls.setEqPreset.at(-1), 'cinema_bass');
  // Shelf band gain readout reflects the composite response at the corner
  // (half the band gain for a shelf with flat neighbours).
  controller.setPreset('flat');
  controller.setGain(0, 8);
  approx(controller.getGains()[0], 8, 1e-9);
  approx(controller.getBandPoint(0).gainDb, 4, 1e-9, '31 Hz low-shelf corner reads half band gain');
  assert.match(controller.elements.bandReadoutEl.textContent, /BAND 01\/10 · 31 Hz · \+4\.0 dB/);
});

test('setGains normalizes inputs, detects presets and supports explicit presetId/applyToAudio', () => {
  const env = setupEnv({ autoStart: false });
  const { controller, spatialAudio } = env;
  const returned = controller.setGains([99, -99, 2, 3]);
  assert.deepEqual(returned, [12, -12, 2, 3, 0, 0, 0, 0, 0, 0]);
  assert.equal(controller.presetId, 'custom');
  assert.deepEqual(controller.getGains(), returned);
  returned[0] = 0;
  assert.equal(controller.getGains()[0], 12, 'returned copy is independent');
  assert.equal(spatialAudio.calls.setEqPreset.length, 0, 'custom curve does not touch the engine');

  // Preset record -> matched preset, synced to the audio engine.
  controller.setGains(BOSE_EQ_PRESETS.voice_presence);
  assert.equal(controller.presetId, 'voice_presence');
  assert.equal(spatialAudio.calls.setEqPreset.at(-1), 'voice_clarity');
  // Preset id string (canonical or protocol alias) -> resolved.
  controller.setGains('imax_sub_punch');
  assert.equal(controller.presetId, 'imax_sub_punch');
  assert.equal(spatialAudio.calls.setEqPreset.at(-1), 'cinema_bass');
  controller.setGains('cinema_bass');
  assert.equal(controller.presetId, 'imax_sub_punch');
  assert.equal(spatialAudio.calls.setEqPreset.at(-1), 'cinema_bass');
  // Explicit canonical presetId without audio side effects.
  const callsBefore = spatialAudio.calls.setEqPreset.length;
  controller.setGains([1, 2, 3], { presetId: 'voice_presence', applyToAudio: false });
  assert.equal(controller.presetId, 'voice_presence');
  assert.equal(spatialAudio.calls.setEqPreset.length, callsBefore);
  // With applyToAudio default the explicit protocol preset is pushed.
  controller.setGains([0, 0], { presetId: 'cinema' });
  assert.equal(controller.presetId, 'imax_sub_punch');
  assert.equal(spatialAudio.calls.setEqPreset.at(-1), 'cinema_bass');
  // Explicit custom presetId marks the curve custom without touching the engine.
  const customCalls = spatialAudio.calls.setEqPreset.length;
  controller.setGains([1, 2, 3], { presetId: 'custom' });
  assert.equal(controller.presetId, 'custom');
  assert.equal(spatialAudio.calls.setEqPreset.length, customCalls);
  // applyPresetToSpatialAudio is a safe no-op for custom/unknown ids.
  assert.equal(controller.applyPresetToSpatialAudio(), false);
  assert.equal(controller.applyPresetToSpatialAudio('custom'), false);
  assert.equal(controller.applyPresetToSpatialAudio('nonsense'), false);
  assert.equal(spatialAudio.calls.setEqPreset.length, customCalls);
  assert.equal(controller.applyPresetToSpatialAudio('cinema'), true);
  assert.equal(spatialAudio.calls.setEqPreset.at(-1), 'cinema_bass');
  // Empty/null input becomes Flat Reference.
  controller.setGains(null);
  assert.equal(controller.presetId, 'flat_reference');
  assert.deepEqual(controller.getGains(), zeros());
});

test('setBypass / toggleBypass dim the curve, flatten the spectrum and clear on edit', () => {
  const env = setupEnv({ autoStart: false });
  const { controller, ctx } = env;
  controller.setPreset('imax_sub_punch');
  controller.render(0.5);
  const activeMean = controller.snapshot().spectrumMean;

  ctx.resetOps();
  assert.equal(controller.setBypass(true), true);
  assert.equal(controller.bypassed, true);
  assert.equal(ctx.ops.some((op) => op.name === 'fillText' && op.args[0] === 'EQ BYPASSED · FLAT RESPONSE'), true);
  assert.equal(controller.elements.readoutEl.textContent, 'IMAX Sub Punch · BYPASSED');
  assert.equal(controller.elements.bypassBtn.textContent, 'Bypass · ON');
  assert.equal(controller.elements.bypassBtn.getAttribute('aria-pressed'), 'true');
  assert.equal(controller.elements.readoutEl.classList.contains('is-bypassed'), true);
  const bypassedMean = controller.snapshot().spectrumMean;
  assert.ok(activeMean > bypassedMean, `bypass should remove the IMAX bass lift (${activeMean} vs ${bypassedMean})`);

  // Bypass matches a flat preset curve at the same time/pulse (setPreset bumps pulse equally).
  const flatEnv = setupEnv({ autoStart: false });
  flatEnv.controller.setPreset('flat_reference');
  flatEnv.controller.render(0.5);
  const flatMean = flatEnv.controller.snapshot().spectrumMean;
  approx(bypassedMean, flatMean, 1e-9, 'bypassed IMAX Sub Punch equals flat spectrum');
  // Curve evaluation honours bypass.
  assert.equal(evaluateEqCurveDb(controller.getGains(), 62, { bypass: true }), 0);

  assert.equal(controller.setBypass(false), false);
  assert.equal(controller.bypassed, false);
  assert.equal(controller.elements.readoutEl.textContent, 'IMAX Sub Punch · ACTIVE');
  assert.equal(controller.toggleBypass(), true);
  assert.equal(controller.toggleBypass(), false);

  // Any gain edit clears bypass.
  controller.setBypass(true);
  controller.setGain(0, 1);
  assert.equal(controller.bypassed, false);
  controller.setBypass(true);
  controller.setPreset('voice_clarity');
  assert.equal(controller.bypassed, false);
  controller.setBypass(true);
  controller.resetEq();
  assert.equal(controller.bypassed, false);
  // Bypass button click toggles.
  click(controller.elements.bypassBtn);
  assert.equal(controller.bypassed, true);
  click(controller.elements.bypassBtn);
  assert.equal(controller.bypassed, false);
});

/* ══════════════════════════════════════════════════════════════════════════
   9. Draggable EQ curve (pointer interactions)
   ══════════════════════════════════════════════════════════════════════════ */

test('getBandPoint / getBandPoints place all 10 nodes on the rendered curve', () => {
  const env = setupEnv({ autoStart: false });
  const { controller } = env;
  const l = controller.getLayout();
  assert.deepEqual(l, computeVisualizerLayout(960, 460));
  const pts = controller.getBandPoints();
  assert.equal(pts.length, 10);
  for (let i = 0; i < pts.length; i += 1) {
    const p = pts[i];
    assert.equal(p.index, i);
    assert.equal(p.frequencyHz, EQ_BANDS_HZ[i]);
    approx(p.x, frequencyToX(EQ_BANDS_HZ[i], l), 1e-9);
    approx(p.gainDb, evaluateEqCurveDb(controller.getGains(), EQ_BANDS_HZ[i]), 1e-9);
    approx(p.y, dbToY(p.gainDb, l), 1e-9);
    assert.equal(p.bandGainDb, controller.getGains()[i]);
    if (i > 0) assert.ok(p.x > pts[i - 1].x);
  }
  const p = controller.getBandPoint(99);
  assert.equal(p.index, 9, 'index clamps');
  assert.equal(controller.getBandPoint(-3).index, 0);
});

test('dragging band 2 to +6 dB sets band gain 6 dB (flat neighbours) and custom preset', () => {
  const env = setupEnv({ autoStart: false });
  const { controller, spatialAudio, ctx } = env;
  controller.setPreset('flat');
  controller.render(0.25);
  const l = controller.getLayout();
  const start = controller.getBandPoint(2);
  ctx.resetOps();

  // Pointer down on the node: selects it, starts dragging, no gain jump yet.
  pointer(env, 'pointerdown', start.x, start.y);
  assert.equal(controller.getState().draggingBand, 2);
  assert.equal(controller.getState().selectedBand, 2);
  assert.deepEqual(controller.getGains(), zeros(), 'grabbing a node alone does not edit it');
  assert.equal(env.canvas._capturedPointers.has(1), true, 'pointer captured');
  assert.equal(env.doc.activeElement, env.canvas, 'canvas focused for keyboard control');
  assert.equal(env.canvas.style.cursor, 'grabbing');

  // Drag up to the +6 dB grid line.
  const targetY = dbToY(6, l);
  pointer(env, 'pointermove', start.x + 2, targetY);
  approx(controller.getGains()[2], 6, 1e-9, 'band param equals the pointer target with flat neighbours');
  approx(controller.getBandPoint(2).gainDb, 6, 1e-9);
  approx(controller.getBandPoint(2).y, targetY, 1e-9, 'node sits under the pointer');
  assert.equal(controller.presetId, 'custom');
  assert.equal(controller.elements.readoutEl.textContent, 'Custom EQ · ACTIVE');
  assert.match(controller.elements.bandReadoutEl.textContent, /BAND 03\/10 · 125 Hz · \+6\.0 dB/);
  assert.ok(ctx.ops.length > 50, 'redraw happened while paused');
  assert.deepEqual(spatialAudio.calls.setEqPreset, [], 'dragging never calls setEqPreset');

  // Moving after release must not edit the curve; only hover updates.
  pointer(env, 'pointerup', start.x + 2, targetY);
  assert.equal(controller.getState().draggingBand, -1);
  assert.equal(env.canvas._capturedPointers.has(1), false, 'pointer released');
  assert.match(controller.elements.liveEl.textContent, /125 Hz set to \+6\.0 dB/);
  pointer(env, 'pointermove', start.x, dbToY(-6, l), { canvasOnly: true });
  approx(controller.getGains()[2], 6, 1e-9, 'hover after release leaves gains untouched');
  assert.equal(controller.getState().hoverBand, -1, 'pointer far from the moved node is not hovering it');
  // Pointer move over node updates hover state & cursor.
  const moved = controller.getBandPoint(2);
  pointer(env, 'pointermove', moved.x, moved.y, { canvasOnly: true });
  assert.equal(controller.getState().hoverBand, 2);
  assert.equal(env.canvas.style.cursor, 'grab');
  pointer(env, 'pointermove', moved.x, l.spectrum.y0 + 10, { canvasOnly: true });
  assert.equal(controller.getState().hoverBand, -1);
  assert.equal(env.canvas.style.cursor, 'default');
});

test('dragging the low shelf (31 Hz) compensates for half-gain corner semantics like ParametricEqEngine', () => {
  const env = setupEnv({ autoStart: false });
  const { controller } = env;
  controller.setPreset('flat');
  const l = controller.getLayout();
  const p0 = controller.getBandPoint(0);
  assert.equal(p0.frequencyHz, 31);
  assert.equal(p0.bandGainDb, 0);
  // Drag the 31 Hz node to a +4 dB composite target at the corner.
  pointer(env, 'pointerdown', p0.x, p0.y);
  pointer(env, 'pointermove', p0.x, dbToY(4, l));
  approx(controller.getGains()[0], 8, 0.11, 'low shelf param doubles the corner target');
  approx(controller.getBandPoint(0).gainDb, 4, 0.07, 'corner composite reads +4 dB');
  approx(controller.getBandPoint(0).y, dbToY(4, l), 0.6, 'node tracks the pointer');
  // Below the corner the shelf reaches the full +8 dB band gain (DC response).
  approx(evaluateEqCurveDb(controller.getGains(), 0), 8, 0.11);
  assert.match(controller.elements.bandReadoutEl.textContent, /BAND 01\/10 · 31 Hz · \+4\.0 dB/);
  pointer(env, 'pointerup', p0.x, dbToY(4, l));

  // High shelf (16 kHz) behaves symmetrically: +3 dB corner target => 6 dB band gain.
  controller.setPreset('flat');
  const p9 = controller.getBandPoint(9);
  pointer(env, 'pointerdown', p9.x, p9.y);
  pointer(env, 'pointermove', p9.x, dbToY(3, l));
  approx(controller.getGains()[9], 6, 0.11);
  approx(controller.getBandPoint(9).gainDb, 3, 0.07);
  pointer(env, 'pointerup', p9.x, dbToY(3, l));
  // A shelf node cannot push its band gain past ±12 dB (corner caps at ±6 dB).
  pointer(env, 'pointerdown', p9.x, controller.getBandPoint(9).y);
  pointer(env, 'pointermove', p9.x, dbToY(14, l));
  assert.equal(controller.getGains()[9], 12);
  assert.ok(controller.getBandPoint(9).gainDb <= 6.05);
  pointer(env, 'pointerup', p9.x, dbToY(14, l));
});

test('dragging over a boosted neighbour compensates for composite leakage (matches ParametricEqEngine)', () => {
  const env = setupEnv({ autoStart: false });
  const { controller } = env;
  controller.setPreset('flat');
  controller.setGain(1, 6); // 64 Hz +6 dB
  const l = controller.getLayout();
  const before = controller.getBandPoint(2);
  // The 125 Hz node already reads > 0 dB even though its own band gain is 0.
  assert.ok(before.gainDb > 0.3 && before.bandGainDb === 0, `composite at 125 Hz = ${before.gainDb}`);
  const leak = evaluateEqCurveDb([0, 6, 0, 0, 0, 0, 0, 0, 0, 0], 125);

  const targetY = dbToY(3, l);
  pointer(env, 'pointerdown', before.x, before.y);
  pointer(env, 'pointermove', before.x, targetY);
  const gains = controller.getGains();
  // Band parameter = target composite - neighbour leakage, so the composite curve hits +3 dB.
  approx(gains[2], 3 - leak, 0.06, 'stored band param compensates for leak');
  assert.ok(gains[2] < 2.95, 'band param is lower than the displayed composite boost');
  approx(evaluateEqCurveDb(gains, 125), 3, 0.06, 'composite response at 125 Hz');
  approx(controller.getBandPoint(2).y, targetY, 0.5, 'node tracks the pointer');
  assert.match(controller.elements.bandReadoutEl.textContent, /\+3\.0 dB/);
  pointer(env, 'pointerup', before.x, targetY);

  // With a flat neighbourhood the stored param equals the displayed gain again.
  controller.setPreset('flat');
  const p5 = controller.getBandPoint(5);
  pointer(env, 'pointerdown', p5.x, p5.y);
  pointer(env, 'pointermove', p5.x, dbToY(-4.5, l));
  pointer(env, 'pointerup', p5.x, dbToY(-4.5, l));
  approx(controller.getGains()[5], -4.5, 0.06);
  approx(evaluateEqCurveDb(controller.getGains(), 1000), -4.5, 0.06);
});

test('dragging clamps band gains at ±12 dB and handles extreme pointer positions (including shelves)', () => {
  const env = setupEnv({ autoStart: false });
  const { controller } = env;
  controller.setPreset('flat');
  // High-shelf band 9 (16 kHz): corner response is half the band gain, so the
  // stored band gain clamps at ±12 dB => corner response clamps at ±6 dB.
  const p9 = controller.getBandPoint(9);
  assert.ok(p9.bandGainDb === 0);
  pointer(env, 'pointerdown', p9.x, p9.y);
  pointer(env, 'pointermove', p9.x, -500);
  assert.equal(controller.getGains()[9], 12, 'band gain clamped to +12 dB at the top');
  approx(controller.getBandPoint(9).gainDb, 6, 1e-6, '16 kHz high-shelf corner reads +6 dB');
  pointer(env, 'pointermove', p9.x, 99999);
  assert.equal(controller.getGains()[9], -12, 'band gain clamped to -12 dB at the bottom');
  assert.equal(controller.getState().draggingBand, 9);
  approx(controller.getBandPoint(9).gainDb, -6, 1e-6, '16 kHz high-shelf corner reads -6 dB');
  pointer(env, 'pointerup', p9.x, 99999);
  assert.equal(controller.getState().draggingBand, -1);

  // Peaking band 7 (4 kHz): corner/center response equals the band gain directly.
  controller.setPreset('flat');
  const p7 = controller.getBandPoint(7);
  pointer(env, 'pointerdown', p7.x, p7.y);
  pointer(env, 'pointermove', p7.x, -500);
  assert.equal(controller.getGains()[7], 12);
  approx(controller.getBandPoint(7).gainDb, 12, 1e-6);
  pointer(env, 'pointermove', p7.x, 99999);
  assert.equal(controller.getGains()[7], -12);
  approx(controller.getBandPoint(7).gainDb, -12, 1e-6);
  pointer(env, 'pointerup', p7.x, 99999);
});

test('clicking the EQ plot away from a node snaps the nearest band to the pointer', () => {
  const env = setupEnv({ autoStart: false });
  const { controller } = env;
  controller.setPreset('flat');
  const l = controller.getLayout();
  const p4 = controller.getBandPoint(4); // 500 Hz
  const p3 = controller.getBandPoint(3); // 250 Hz
  const clickX = p4.x - 40; // outside 26 px hit radius, closer to 500 Hz than 250 Hz
  const clickY = dbToY(-5, l);
  pointer(env, 'pointerdown', clickX, clickY);
  assert.equal(controller.getState().draggingBand, 4);
  assert.equal(controller.getState().selectedBand, 4);
  approx(controller.getGains()[4], -5, 0.06);
  approx(controller.getBandPoint(4).gainDb, -5, 0.06);
  pointer(env, 'pointerup', clickX, clickY);

  // Pointer down in the spectrum zone (outside EQ and far from nodes) does nothing.
  controller.setPreset('flat');
  const selectedBefore = controller.getState().selectedBand;
  const ev = {
    type: 'pointerdown',
    clientX: controller.getBandPoint(4).x,
    clientY: l.spectrum.y0 + 12,
    pointerId: 1,
    button: 0,
  };
  env.canvas.dispatchEvent(ev);
  assert.equal(controller.getState().draggingBand, -1);
  assert.equal(controller.getState().selectedBand, selectedBefore, 'selection unchanged');
  assert.equal(JSON.stringify(controller.getGains()), JSON.stringify(zeros()));
  // Right-click / non-primary button is ignored too.
  pointer(env, 'pointerdown', p3.x, p3.y, { button: 2 });
  assert.equal(controller.getState().draggingBand, -1);
});

test('pointer id mismatches, pointercancel and hover-only moves behave correctly', () => {
  const env = setupEnv({ autoStart: false });
  const { controller } = env;
  controller.setPreset('flat');
  const l = controller.getLayout();
  const p2 = controller.getBandPoint(2);

  pointer(env, 'pointerdown', p2.x, p2.y, { pointerId: 7 });
  assert.equal(controller.getState().draggingBand, 2);
  // Move from a different pointer id is ignored.
  pointer(env, 'pointermove', p2.x, dbToY(5, l), { pointerId: 8 });
  assert.deepEqual(controller.getGains(), zeros(), 'foreign pointer cannot drag');
  // Release from a different pointer id is ignored.
  pointer(env, 'pointerup', p2.x, dbToY(5, l), { pointerId: 8 });
  assert.equal(controller.getState().draggingBand, 2, 'still dragging pointer 7');
  // Correct pointer drags then cancels.
  pointer(env, 'pointermove', p2.x, dbToY(5, l), { pointerId: 7 });
  approx(controller.getGains()[2], 5, 0.06);
  pointer(env, 'pointercancel', p2.x, dbToY(5, l), { pointerId: 7 });
  assert.equal(controller.getState().draggingBand, -1);
  assert.equal(env.canvas._capturedPointers.size, 0);
  approx(controller.getGains()[2], 5, 0.06, 'cancel keeps the last value');

  // Hovering over the EQ plot away from nodes shows crosshair without dragging.
  pointer(env, 'pointermove', controller.getBandPoint(6).x - 35, dbToY(2, l), { canvasOnly: true });
  assert.equal(controller.getState().hoverBand, -1);
  assert.equal(env.canvas.style.cursor, 'crosshair');
  assert.equal(controller.getState().draggingBand, -1);
  // Hover over a node sets hoverBand & grab cursor and redraws when paused.
  const p6 = controller.getBandPoint(6);
  env.ctx.resetOps();
  pointer(env, 'pointermove', p6.x, p6.y, { canvasOnly: true });
  assert.equal(controller.getState().hoverBand, 6);
  assert.equal(env.canvas.style.cursor, 'grab');
  assert.ok(env.ctx.ops.length > 50, 'hover redraw while paused');
  // Tooltip pill draws the band readout above the active node.
  const tooltip = env.ctx.ops.find((op) => op.name === 'fillText' && String(op.args[0]).includes('2 kHz'));
  assert.ok(tooltip, 'hover tooltip rendered');
  assert.match(String(tooltip.args[0]), /2 kHz/i);
});

test('dragging while bypassed automatically re-enables the EQ', () => {
  const env = setupEnv({ autoStart: false });
  const { controller } = env;
  controller.setPreset('flat');
  controller.setBypass(true);
  assert.equal(controller.bypassed, true);
  const p2 = controller.getBandPoint(2);
  const l = controller.getLayout();
  pointer(env, 'pointerdown', p2.x, p2.y);
  assert.equal(controller.getState().draggingBand, 2);
  assert.equal(controller.bypassed, true, 'merely grabbing the node does not edit the curve yet');
  pointer(env, 'pointermove', p2.x, dbToY(2, l));
  assert.equal(controller.bypassed, false, 'editing a band clears bypass');
  approx(controller.getGains()[2], 2, 0.06);
  pointer(env, 'pointerup', p2.x, dbToY(2, l));
});

test('double-clicking a node zeroes that band (and keeps neighbours intact)', () => {
  const env = setupEnv({ autoStart: false });
  const { controller } = env;
  controller.setPreset('imax_sub_punch');
  const p3 = controller.getBandPoint(3);
  env.canvas.dispatchEvent({ type: 'dblclick', clientX: p3.x, clientY: p3.y });
  assert.equal(controller.getGains()[3], 0);
  assert.equal(controller.presetId, 'custom');
  assert.match(controller.elements.liveEl.textContent, /250 Hz reset to 0 dB/);
  // Other bands untouched.
  assert.equal(controller.getGains()[0], BOSE_EQ_PRESETS.imax_sub_punch.gains[0]);
  // Double-clicking the spectrum zone does nothing.
  env.canvas.dispatchEvent({ type: 'dblclick', clientX: p3.x, clientY: controller.getLayout().spectrum.y0 + 10 });
  assert.equal(controller.getGains()[4], BOSE_EQ_PRESETS.imax_sub_punch.gains[4]);
});

/* ══════════════════════════════════════════════════════════════════════════
   10. Keyboard interaction
   ══════════════════════════════════════════════════════════════════════════ */

test('arrow keys select bands (wrapping) and nudge gain in 0.5 / 0.1 dB steps', () => {
  const env = setupEnv({ autoStart: false });
  const { controller } = env;
  controller.setPreset('flat');
  assert.equal(controller.getState().selectedBand, 5);

  let ev = keydown(env, 'ArrowRight');
  assert.equal(controller.getState().selectedBand, 6);
  assert.equal(ev.defaultPrevented, true);
  assert.equal(ev.propagationStopped, true);
  keydown(env, 'ArrowLeft');
  keydown(env, 'ArrowLeft');
  assert.equal(controller.getState().selectedBand, 4);
  assert.match(controller.elements.liveEl.textContent, /Band 5 of 10 selected · 500 Hz/);
  // Wraps around both ends.
  controller.selectBand(0);
  keydown(env, 'ArrowLeft');
  assert.equal(controller.getState().selectedBand, 9);
  keydown(env, 'ArrowRight');
  assert.equal(controller.getState().selectedBand, 0);
  controller.selectBand(4);

  keydown(env, 'ArrowUp');
  approx(controller.getGains()[4], 0.5, 1e-9);
  keydown(env, 'ArrowUp', { shiftKey: true });
  approx(controller.getGains()[4], 0.6, 1e-9);
  keydown(env, 'ArrowDown');
  approx(controller.getGains()[4], 0.1, 1e-9);
  keydown(env, 'PageUp');
  approx(controller.getGains()[4], 3.1, 1e-9);
  keydown(env, 'PageDown');
  approx(controller.getGains()[4], 0.1, 1e-9);
  keydown(env, 'PageDown');
  approx(controller.getGains()[4], -2.9, 1e-9);
  assert.equal(controller.presetId, 'custom');
  assert.match(controller.elements.bandReadoutEl.textContent, /BAND 05\/10 · 500 Hz · -2\.9 dB/);
  // Repeated nudges clamp at ±12 dB.
  for (let i = 0; i < 40; i += 1) keydown(env, 'ArrowUp');
  assert.equal(controller.getGains()[4], 12);
  for (let i = 0; i < 60; i += 1) keydown(env, 'ArrowDown');
  assert.equal(controller.getGains()[4], -12);
});

test('Home / 0 / Delete / Backspace reset the selected band; B, P, Enter/Space shortcuts work', () => {
  const env = setupEnv({ autoStart: false }, { eqPreset: 'voice_clarity' });
  const { controller, spatialAudio } = env;
  assert.equal(controller.presetId, 'voice_presence');
  controller.selectBand(6);
  for (const key of ['Home', '0', 'Delete', 'Backspace']) {
    controller.setGain(6, 7);
    keydown(env, key);
    assert.equal(controller.getGains()[6], 0, `${key} zeroes the band gain`);
  }
  assert.equal(controller.getGains()[0], BOSE_EQ_PRESETS.voice_presence.gains[0], 'other bands untouched');

  // B toggles bypass.
  keydown(env, 'b');
  assert.equal(controller.bypassed, true);
  keydown(env, 'B');
  assert.equal(controller.bypassed, false);

  // P cycles presets forward; Shift+P backwards (order = BOSE_EQ_PRESET_IDS).
  controller.setPreset('flat_reference');
  keydown(env, 'p');
  assert.equal(controller.presetId, 'bose_open_ear_comp');
  keydown(env, 'p');
  assert.equal(controller.presetId, 'imax_sub_punch');
  keydown(env, 'P', { shiftKey: true });
  assert.equal(controller.presetId, 'bose_open_ear_comp');

  // Enter / Space audition the current preset's spatial mode sting.
  controller.setPreset('imax_sub_punch');
  keydown(env, 'Enter');
  assert.deepEqual(spatialAudio.calls.playModeShift, ['imax_cinema']);
  assert.equal(spatialAudio.calls.unlock, 1);
  keydown(env, ' ');
  assert.deepEqual(spatialAudio.calls.playModeShift, ['imax_cinema', 'imax_cinema']);
  assert.ok(controller.getState().pulse >= 0.9);

  // Unhandled keys are not swallowed.
  const before = JSON.stringify(controller.getState());
  const ev = keydown(env, 'x');
  assert.equal(ev.defaultPrevented, undefined);
  assert.equal(JSON.stringify(controller.getGains()), JSON.stringify(JSON.parse(before).gains));
});

test('selectBand / nudgeBand / resetBand API wrap, clamp and clamp indices', () => {
  const env = setupEnv({ autoStart: false });
  const { controller } = env;
  assert.equal(controller.selectBand(-1), 9);
  assert.equal(controller.selectBand(10), 0);
  assert.equal(controller.selectBand(3.2), 3);
  controller.setPreset('flat');
  assert.equal(controller.nudgeBand(1, 2.25), 2.3, 'nudges round to 0.1 dB');
  assert.equal(controller.nudgeBand(1, 99), 12);
  assert.equal(controller.resetBand(1), 0);
  assert.equal(controller.presetId, 'flat_reference');
  assert.equal(controller.resetEq(), 'flat_reference');
  assert.deepEqual(controller.getGains(), zeros());
  // Reset button click resets a custom curve.
  controller.setGain(2, 4);
  click(controller.elements.resetBtn);
  assert.equal(controller.presetId, 'flat_reference');
  assert.deepEqual(controller.getGains(), zeros());
  assert.equal(controller.bypassed, false);
  assert.equal(controller.elements.readoutEl.textContent, 'Flat Reference · ACTIVE');
});

/* ══════════════════════════════════════════════════════════════════════════
   11. Audition button & spatial mode mapping
   ══════════════════════════════════════════════════════════════════════════ */

test('Audition button maps presets to spatial playModeShift stings and pulses the canvas', () => {
  const env = setupEnv({ autoStart: false });
  const { controller, spatialAudio, ctx } = env;
  const expectations = [
    ['imax_sub_punch', 'imax_cinema'],
    ['gaming_footsteps', 'hyper_gaming'],
    ['voice_presence', 'command_center'],
    ['bose_open_ear_comp', 'spatial_sandbox'],
    ['flat_reference', 'focus_pod'],
    ['cinema_bass', 'imax_cinema'],
    ['voice_clarity', 'command_center'],
    ['bose_spatial', 'spatial_sandbox'],
    ['flat', 'focus_pod'],
  ];
  for (const [presetId, mode] of expectations) {
    controller.setPreset(presetId);
    controller.elements.auditionBtn.dispatchEvent({ type: 'click' });
    assert.equal(spatialAudio.calls.playModeShift.at(-1), mode, `${presetId} -> ${mode}`);
  }
  assert.equal(spatialAudio.calls.unlock, expectations.length);
  // Custom curve uses the spatial sandbox bloom.
  controller.setGain(3, 3);
  controller.audition();
  assert.equal(spatialAudio.calls.playModeShift.at(-1), 'spatial_sandbox');
  assert.ok(controller.getState().pulse > 0.8);
  assert.match(controller.elements.liveEl.textContent, /Custom EQ audition pulse/);
  // The pulse decays as animation steps run.
  const pulseA = controller.getState().pulse;
  controller.step(120);
  controller.step(120);
  assert.ok(controller.getState().pulse < pulseA);
  assert.ok(controller.getState().pulse >= 0);
  assert.ok(ctx.ops.length > 0);
});

test('audition falls back to playCurveBend or playGlassTap on partial engines', () => {
  const makeController = (audio) => {
    const doc = new FakeDocument(new FakeWindow());
    const container = doc.createElement('div');
    doc.body.appendChild(container);
    return mountAudioVisualizer(container, { spatialAudio: audio, autoStart: false, width: 800, height: 400, selectedBand: 2 });
  };
  const bendCalls = [];
  const bendAudio = { playCurveBend(deg) { bendCalls.push(deg); return true; } };
  const c1 = makeController(bendAudio);
  assert.equal(c1.audition(), true);
  assert.equal(c1.audition(), true);
  assert.ok(bendCalls.every((deg) => deg >= -90 && deg <= 90));
  approx(bendCalls[0], -90 + (180 * 2) / 9, 1e-9);
  c1.destroy();

  const tapCalls = [];
  const tapAudio = { playGlassTap(pos) { tapCalls.push(pos); return true; } };
  const c2 = makeController(tapAudio);
  assert.equal(c2.audition(), true);
  assert.equal(tapCalls.length, 1);
  assert.ok(Number.isFinite(tapCalls[0].x) && Number.isFinite(tapCalls[0].y) && Number.isFinite(tapCalls[0].z));
  c2.destroy();

  // Engine throwing during audition is contained.
  const c3 = makeController({ unlock() { throw new Error('locked'); }, playModeShift() { throw new Error('boom'); } });
  assert.equal(c3.audition(), false);
  assert.ok(c3.getState().pulse > 0);
  c3.destroy();
});

/* ══════════════════════════════════════════════════════════════════════════
   12. Animation loop, timing, snapshots & callbacks
   ══════════════════════════════════════════════════════════════════════════ */

test('rAF loop advances time, redraws frames, clamps stalls and stops cleanly', () => {
  const sched = makeRafScheduler();
  const env = setupEnv({ requestAnimationFrame: sched.requestAnimationFrame, cancelAnimationFrame: sched.cancelAnimationFrame });
  const { controller, ctx } = env;
  assert.equal(controller.running, true);
  assert.equal(controller.elements.transportBtn.textContent, 'Pause');
  assert.equal(controller.elements.transportBtn.getAttribute('aria-pressed'), 'true');
  assert.equal(sched.pendingCount, 1);
  ctx.resetOps();

  assert.equal(sched.flush(1000), 1);
  assert.equal(controller.getState().time, 0, 'first frame establishes the time base');
  assert.ok(ctx.ops.length > 50, 'first frame rendered');
  assert.equal(sched.pendingCount, 1, 'loop re-schedules itself');
  const opsAfterFirst = ctx.ops.length;

  sched.flush(1016.6667);
  approx(controller.getState().time, 0.0166667, 1e-6);
  assert.ok(ctx.ops.length > opsAfterFirst, 'subsequent frame rendered');
  sched.flush(1033.3334);
  approx(controller.getState().time, 0.0333334, 1e-6);

  // Huge timestamp gaps are clamped to 100 ms so tab-resume never teleports time.
  sched.flush(90000);
  approx(controller.getState().time, 0.1333334, 1e-5);
  // Non-monotonic timestamps clamp to zero delta.
  sched.flush(100);
  approx(controller.getState().time, 0.1333334, 1e-5);

  // start() while already running is idempotent.
  assert.equal(controller.start(), true);
  assert.equal(sched.pendingCount, 1);

  // stop() cancels pending rAF and updates transport UI.
  assert.equal(controller.stop(), true);
  assert.equal(controller.running, false);
  assert.equal(sched.pendingCount, 0);
  assert.equal(controller.elements.transportBtn.textContent, 'Play');
  assert.equal(controller.elements.transportBtn.getAttribute('aria-pressed'), 'false');
  assert.equal(sched.flush(200), 0, 'no frames run after stop');
  assert.equal(controller.stop(), false);

  // start() again resumes; transport button toggles it too.
  assert.equal(controller.start(), true);
  assert.equal(sched.pendingCount, 1);
  click(controller.elements.transportBtn);
  assert.equal(controller.running, false);
  assert.equal(sched.pendingCount, 0);
  click(controller.elements.transportBtn);
  assert.equal(controller.running, true);
  assert.equal(sched.pendingCount, 1);
  controller.destroy();
  assert.equal(sched.pendingCount, 0, 'destroy cancels pending frame');
});

test('start() returns false and mount stays static when requestAnimationFrame is unavailable', () => {
  const env = setupEnv({ autoStart: true });
  const { controller } = env;
  assert.equal(controller.running, false);
  assert.equal(controller.start(), false);
  assert.equal(controller.running, false);
  // Manual stepping and rendering still work.
  const t0 = controller.getState().time;
  const t1 = controller.step(50);
  approx(t1, t0 + 0.05, 1e-9);
  assert.equal(controller.render(2.5), 2.5);
  assert.equal(controller.getState().time, 2.5);
  // step clamps huge dt to 200 ms.
  const t2 = controller.step(999999);
  approx(t2, 2.7, 1e-9);
  // render with non-finite time keeps current time.
  assert.equal(controller.render(NaN), 2.7);
});

test('snapshot and onChange callback expose coherent state', () => {
  const events = [];
  const env = setupEnv({ autoStart: false, onChange: (snap) => events.push(snap) });
  const { controller } = env;
  assert.equal(events.length, 0, 'no callback spam on mount');
  controller.setPreset('imax_sub_punch');
  assert.equal(events.length, 1);
  const snap = events[0];
  assert.equal(snap.presetId, 'imax_sub_punch');
  assert.equal(snap.presetLabel, 'IMAX Sub Punch');
  assert.equal(snap.bypass, false);
  assert.equal(snap.destroyed, false);
  assert.equal(snap.running, false);
  assert.deepEqual(snap.gains, [...BOSE_EQ_PRESETS.imax_sub_punch.gains]);
  assert.equal(snap.bandsHz.length, 10);
  assert.deepEqual(snap.bandsHz, [...EQ_BANDS_HZ]);
  assert.equal(snap.width, 960);
  assert.equal(snap.height, 460);
  assert.equal(snap.selectedBand, 5);
  approx(snap.selectedBandDb, evaluateEqCurveDb(BOSE_EQ_PRESETS.imax_sub_punch.gains, 1000), 1e-9);
  assert.ok(snap.selectedBandY >= env.controller.getLayout().eq.y0 && snap.selectedBandY <= env.controller.getLayout().eq.y1);
  assert.ok(snap.spectrumPeak >= 0 && snap.spectrumPeak <= 1);
  assert.ok(snap.spectrumMean > 0);
  assert.ok(snap.spectrumPeakHz >= 20 && snap.spectrumPeakHz <= 20000);

  controller.setGain(2, 4);
  assert.equal(events.length, 2);
  assert.equal(events[1].presetId, 'custom');
  assert.equal(events[1].selectedBand, 2);
  controller.setBypass(true);
  assert.equal(events.length, 3);
  assert.equal(events[2].bypass, true);

  // A throwing host callback cannot break the visualizer.
  const doc = new FakeDocument(new FakeWindow());
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  const c2 = mountAudioVisualizer(container, {
    autoStart: false,
    width: 800,
    height: 400,
    onChange() { throw new Error('host bug'); },
  });
  assert.doesNotThrow(() => c2.setPreset('voice_clarity'));
  assert.equal(c2.presetId, 'voice_presence');
  c2.destroy();
});

test('render(time) and step() draw deterministic frames and smooth with dt', () => {
  const env = setupEnv({ autoStart: false });
  const { controller, ctx } = env;
  controller.setPreset('flat');

  // render(t) snaps the smoothed bars to their exact targets, deterministically.
  controller.render(0.5);
  const snapA = controller.snapshot();
  const opsA = ctx.ops.length;
  controller.render(0.5);
  const snapB = controller.snapshot();
  assert.equal(snapA.spectrumMean, snapB.spectrumMean);
  assert.equal(snapA.spectrumPeak, snapB.spectrumPeak);
  assert.ok(ctx.ops.length > opsA, 'render always repaints');

  // A large jump in time produces a different frame.
  controller.render(3.25);
  const snapC = controller.snapshot();
  assert.notEqual(snapC.spectrumPeak, snapA.spectrumPeak);

  // step() moves forward with smoothing (no snap) and keeps values in range.
  controller.render(0.5);
  const before = controller.snapshot();
  const timeAfter = controller.step(16);
  approx(timeAfter, 0.516, 1e-9);
  const after = controller.snapshot();
  assert.ok(after.spectrumMean > 0 && after.spectrumMean < 1);
  assert.notEqual(after.spectrumMean, before.spectrumMean, 'smoothed frame differs from snapped target');
  // Snapping the same timestamp matches the target exactly, proving smoothing lagged.
  controller.render(0.516);
  const snapped = controller.snapshot();
  assert.notEqual(snapped.spectrumMean, after.spectrumMean);
  // step(0) is effectively a repaint at the current time.
  const t = controller.getState().time;
  assert.equal(controller.step(0), t);
});

test('canvas renders bars using generated spectrum levels and peak caps', () => {
  const env = setupEnv({ autoStart: false });
  const { controller, ctx } = env;
  controller.setPreset('flat_reference');
  ctx.resetOps();
  controller.render(0.5);
  // Peak caps are drawn with a gold glow; there should be exactly 32 per frame.
  const caps = ctx.ops.filter((op) => op.name === 'fill' && typeof op.shadowColor === 'string' && /245,\s*196,\s*81/.test(op.shadowColor));
  assert.equal(caps.length, 32, 'one peak-hold cap per spectrum band');
  // Spectrum bars use rounded rectangles (quadraticCurveTo path) — many segment fills.
  const fills = ctx.ops.filter((op) => op.name === 'fill');
  assert.ok(fills.length > 300, `segmented bars & nodes produce many fills (${fills.length})`);
  // Selecting a different band moves the enlarged node ring.
  controller.selectBand(1);
  ctx.resetOps();
  controller.render(0.5);
  const selected = ctx.ops.filter((op) => op.name === 'arc' && op.args[2] === 6.6);
  assert.equal(selected.length, 2, 'selected node disc + ring');
  for (const arc of selected) {
    approx(arc.args[0], frequencyToX(EQ_BANDS_HZ[1], controller.getLayout()), 0.01);
    approx(arc.args[1], dbToY(controller.getBandPoint(1).gainDb, controller.getLayout()), 0.01);
  }
});

/* ══════════════════════════════════════════════════════════════════════════
   13. Teardown, remount & listener behaviour
   ══════════════════════════════════════════════════════════════════════════ */

test('destroy tears down DOM, listeners, rAF and makes the controller inert', () => {
  const sched = makeRafScheduler();
  const env = setupEnv({ requestAnimationFrame: sched.requestAnimationFrame, cancelAnimationFrame: sched.cancelAnimationFrame });
  const { controller, container, win } = env;
  assert.equal(sched.pendingCount, 1);
  assert.ok(container.children.includes(controller.rootEl));

  assert.equal(controller.destroy(), true);
  assert.equal(controller.destroyed, true);
  assert.equal(controller.running, false);
  assert.equal(sched.pendingCount, 0);
  assert.equal(container.children.length, 0, 'root removed from container');
  assert.equal(controller.rootEl.parentNode, null);
  assert.equal(win.listenerCount('pointermove'), 0, 'window drag listeners removed');
  assert.equal(win.listenerCount('pointerup'), 0);
  assert.equal(win.listenerCount('pointercancel'), 0);
  assert.equal(win.listenerCount('resize'), 0);
  assert.equal(controller.canvas.listenerCount('pointerdown'), 0);
  assert.equal(controller.canvas.listenerCount('keydown'), 0);
  assert.equal(controller.canvas.listenerCount('dblclick'), 0);

  // All public methods are inert after destroy.
  assert.equal(controller.destroy(), false);
  assert.equal(controller.start(), false);
  assert.equal(controller.stop(), false);
  assert.equal(controller.render(1), null);
  assert.equal(controller.resize(), false);
  assert.equal(controller.setPreset('cinema_bass'), null);
  assert.equal(controller.setGain(0, 4), null);
  assert.equal(controller.selectBand(2), -1);
  assert.equal(controller.nudgeBand(0, 1), null);
  assert.equal(controller.resetBand(0), null);
  assert.equal(controller.audition(), false);
  assert.equal(controller.setBypass(true), false);
  assert.deepEqual(controller.setGains([1, 2]), controller.getGains());
  assert.equal(controller.step(16), controller.getState().time);
  // Dispatching stale events does not throw or mutate state.
  const stateBefore = JSON.stringify(controller.getState());
  assert.doesNotThrow(() => {
    pointer(env, 'pointerdown', 100, 300);
    pointer(env, 'pointermove', 100, 320);
    pointer(env, 'pointerup', 100, 320);
    keydown(env, 'ArrowUp');
    win.dispatchEvent({ type: 'resize' });
    env.doc.dispatchEvent({ type: 'visibilitychange' });
  });
  assert.equal(JSON.stringify(controller.getState()), stateBefore);
});

test('remounting the same container destroys the previous instance cleanly', () => {
  const env = setupEnv({ autoStart: false });
  const first = env.controller;
  const doc = env.doc;
  const container = env.container;
  const second = mountAudioVisualizer(container, { autoStart: false, width: 800, height: 420, spatialAudio: env.spatialAudio });
  assert.ok(second);
  assert.notEqual(second, first);
  assert.equal(first.destroyed, true, 'previous instance torn down');
  assert.equal(container.children.length, 1, 'only one visualizer root in container');
  assert.equal(container.children[0], second.rootEl);
  assert.equal(doc.head.allDescendants().filter((el) => el.tagName === 'STYLE').length, 1);
  assert.equal(second.canvasWidth, 800);
  second.destroy();
  assert.equal(container.children.length, 0);
});

test('visibilitychange resets the frame clock without breaking the loop', () => {
  const sched = makeRafScheduler();
  const env = setupEnv({ requestAnimationFrame: sched.requestAnimationFrame, cancelAnimationFrame: sched.cancelAnimationFrame });
  const { controller, doc } = env;
  sched.flush(1000);
  sched.flush(1016);
  approx(controller.getState().time, 0.016, 1e-9);
  doc.dispatchEvent({ type: 'visibilitychange' });
  sched.flush(5000);
  assert.equal(sched.pendingCount, 1, 'loop still scheduled');
  approx(controller.getState().time, 0.016, 1e-9, 'first frame after visibility change re-bases the clock');
  sched.flush(5016);
  approx(controller.getState().time, 0.032, 1e-9);
  controller.destroy();
});

test('layout survives narrow mobile widths and draws without overflow errors', () => {
  const env = setupEnv({ width: 340, height: 380, autoStart: false });
  const { controller, ctx } = env;
  assert.equal(controller.canvasWidth, 340);
  assert.equal(controller.canvas.height, 380);
  const l = controller.getLayout();
  assert.equal(l.width, 340);
  assert.equal(l.padding.left, 36);
  assert.ok(l.eq.x1 <= 340);
  assert.ok(l.eq.y1 <= 380);
  // All displayed band labels fit inside the canvas.
  const labelOps = ctx.ops.filter((op) => op.name === 'fillText' && EQ_BAND_LABELS.includes(String(op.args[0])));
  assert.equal(labelOps.length, 10);
  for (const op of labelOps) {
    assert.ok(op.args[1] >= 0 && op.args[1] <= 340);
    assert.ok(op.args[2] >= 0 && op.args[2] <= 380);
  }
  // Dragging still works on the narrow layout: the composite curve (and node)
  // tracks the pointer's +4 dB target even with the preset's neighbour spill.
  const p = controller.getBandPoint(4);
  const others = controller.getGains();
  others[4] = 0;
  const leak = evaluateEqCurveDb(others, 500);
  pointer(env, 'pointerdown', p.x, p.y);
  pointer(env, 'pointermove', p.x, dbToY(4, l));
  pointer(env, 'pointerup', p.x, dbToY(4, l));
  approx(controller.getBandPoint(4).gainDb, 4, 0.07);
  approx(controller.getBandPoint(4).y, dbToY(4, l), 0.6);
  approx(controller.getGains()[4], 4 - leak, 0.11, 'stored band gain compensates for neighbour spill');
  approx(evaluateEqCurveDb(controller.getGains(), 500), 4, 0.07);
});
