// Blood Aura — Interactive 5-Bay Modular Synth Lab tests.
// Covers: syntax/purity/exports, frozen preset + module catalogs, pure
// waveform sampling, harmonic spectrum generation + clamping, catenary SVG
// cable paths, preset switching, sliders, cable toggles, note triggers,
// optional Web Audio preview safety, and the full mock-DOM mount/destroy
// lifecycle including animation teardown cleanliness.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import mountModularSynthLabDefault, {
  SYNTH_WORLD_ID,
  SYNTH_WORLD_URL,
  SYNTH_WASM_URL,
  SYNTH_ENGINE,
  SYNTH_STYLE_ID,
  SYNTH_SPECTRUM_BINS,
  SYNTH_SPECTRUM_MAX_BINS,
  SYNTH_WAVES,
  SYNTH_MODULES,
  SYNTH_MODULE_IDS,
  SYNTH_MODULE_LIST,
  SYNTH_PATCH_PRESETS,
  SYNTH_PATCH_IDS,
  SYNTH_PATCH_LIST,
  DEFAULT_SYNTH_PATCH_ID,
  SYNTH_PARAM_SPECS,
  SYNTH_CABLES,
  SYNTH_CABLE_IDS,
  SYNTH_CABLE_VIEWBOX,
  SYNTH_CSS,
  normalizeWave,
  sampleOscillator,
  computeHarmonicSpectrum,
  computeCatenaryPath,
  computeSynthCableLayout,
  harmonicBarColor,
  resolveSynthPreset,
  resolveSynthParamSpec,
  normalizeSynthParams,
  formatSynthParamValue,
  noteNameToFrequency,
  ensureModularSynthStyles,
  mountModularSynthLab,
} from '../site/js/modular-synth-lab.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'modular-synth-lab.js');
const source = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, tolerance = 1e-6, label = '') => {
  assert.ok(
    Number.isFinite(actual) && Math.abs(actual - expected) <= tolerance,
    `${label || 'value'}: expected ${actual} to be within ${tolerance} of ${expected}`,
  );
};

/* ══════════════════════════════════════════════════════════════════════════
   Fake DOM / Canvas harness (zero dependencies)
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
    this.ops = [];
    this.fillStyle = '#000000';
    this.strokeStyle = '#000000';
    this.globalAlpha = 1;
    this.shadowBlur = 0;
    this.shadowColor = 'transparent';
    this._stack = [];
  }

  _record(name, args) {
    this.ops.push({ name, args, fillStyle: this.fillStyle, globalAlpha: this.globalAlpha });
  }

  save() { this._stack.push({ fillStyle: this.fillStyle, globalAlpha: this.globalAlpha, shadowBlur: this.shadowBlur, shadowColor: this.shadowColor }); }
  restore() {
    const state = this._stack.pop();
    if (state) Object.assign(this, state);
  }
  clearRect(x, y, w, h) { this._record('clearRect', [x, y, w, h]); }
  fillRect(x, y, w, h) { this._record('fillRect', [x, y, w, h]); }

  fillRects() { return this.ops.filter((op) => op.name === 'fillRect'); }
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
      setProperty(name, value) { self._styleVars[name] = String(value); },
      getPropertyValue(name) { return self._styleVars[name] || ''; },
      removeProperty(name) { delete self._styleVars[name]; },
    };
    this.id = '';
    this.value = '';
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

  allDescendants(out = []) {
    for (const child of this.children) {
      out.push(child);
      if (typeof child.allDescendants === 'function') child.allDescendants(out);
    }
    return out;
  }

  querySelectorAll(selector) {
    const sel = String(selector);
    const descendants = this.allDescendants();
    if (sel.startsWith('.')) {
      const cls = sel.slice(1);
      return descendants.filter((el) => el.classList?.contains(cls));
    }
    if (sel.startsWith('#')) {
      const id = sel.slice(1);
      return descendants.filter((el) => el.id === id);
    }
    if (sel.startsWith('[')) {
      const match = /^\[([\w-]+)(?:="([^"]*)")?\]$/.exec(sel);
      if (match) {
        return descendants.filter((el) => {
          if (typeof el.hasAttribute !== 'function' || !el.hasAttribute(match[1])) return false;
          return match[2] === undefined || el.getAttribute(match[1]) === match[2];
        });
      }
    }
    const tag = sel.toUpperCase();
    return descendants.filter((el) => el.tagName === tag);
  }

  querySelector(selector) {
    return this.querySelectorAll(selector)[0] || null;
  }

  getContext() { return null; }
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
    this.hidden = false;
    this.visibilityState = 'visible';
    attachEventApi(this);
  }

  createElement(tag) {
    const name = String(tag).toLowerCase();
    if (name === 'canvas') return new FakeCanvas(this);
    return new FakeElement(this, name);
  }

  createElementNS(_ns, tag) {
    return new FakeElement(this, tag);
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

  querySelectorAll(selector) {
    return this.documentElement.querySelectorAll(selector);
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
    get requested() { return nextId - 1; },
  };
}

class MockAudioParam {
  constructor(value = 0) {
    this.value = value;
    this.calls = [];
  }
  setValueAtTime(v, t) { this.value = v; this.calls.push(['setValueAtTime', v, t]); }
  exponentialRampToValueAtTime(v, t) { this.value = v; this.calls.push(['exponentialRampToValueAtTime', v, t]); }
}

class MockAudioContext {
  constructor() {
    this.currentTime = 0;
    this.state = 'running';
    this.destination = { kind: 'destination' };
    this.created = { oscillators: [], gains: [] };
    this.resumed = 0;
    this.closed = 0;
  }
  resume() { this.resumed += 1; return Promise.resolve(); }
  close() { this.closed += 1; this.state = 'closed'; return Promise.resolve(); }
  createGain() {
    const gain = { gain: new MockAudioParam(1), connections: [], connect(dest) { this.connections.push(dest); } };
    this.created.gains.push(gain);
    return gain;
  }
  createOscillator() {
    const osc = {
      type: 'sine',
      frequency: new MockAudioParam(440),
      connections: [],
      started: false,
      stopped: false,
      connect(dest) { this.connections.push(dest); },
      start(t) { this.started = true; this.startTime = t; },
      stop(t) { this.stopped = true; this.stopTime = t; },
    };
    this.created.oscillators.push(osc);
    return osc;
  }
}

function setupEnv(mountOptions = {}, envOptions = {}) {
  const win = new FakeWindow();
  win._reducedMotion = Boolean(envOptions.reducedMotion);
  const scheduler = envOptions.scheduler || null;
  if (scheduler) {
    win.requestAnimationFrame = scheduler.requestAnimationFrame;
    win.cancelAnimationFrame = scheduler.cancelAnimationFrame;
  }
  if (envOptions.AudioContext) win.AudioContext = envOptions.AudioContext;
  const doc = new FakeDocument(win);
  doc._noContext = Boolean(envOptions.noContext);
  const container = doc.createElement('div');
  container.id = 'lab-host';
  doc.body.appendChild(container);
  const controller = mountModularSynthLab(container, {
    autoStart: false,
    ...mountOptions,
  });
  return { win, doc, container, controller, scheduler };
}

function click(el) {
  assert.ok(el, 'clickable element exists');
  return el.dispatchEvent({ type: 'click' });
}

function textOf(el) {
  if (!el) return '';
  let out = el.textContent || '';
  for (const child of el.children || []) out += ` ${textOf(child)}`;
  return out;
}

/* ══════════════════════════════════════════════════════════════════════════
   1. File, syntax, purity & exports
   ══════════════════════════════════════════════════════════════════════════ */

test('modular-synth-lab.js exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/modular-synth-lab.js exists');
  assert.ok(statSync(JS_PATH).size > 30000, 'module is substantial');
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || result.stdout || 'syntax check failed');
});

test('module is standalone, pure at import time, and free of placeholders', () => {
  assert.doesNotMatch(source, /^\s*import\s/m, 'no dependencies imported');
  assert.doesNotMatch(source, /^document\.|^window\./m, 'no top-level DOM access');
  assert.doesNotMatch(source, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.match(source, /Blood Aura/);
  assert.match(source, /Blood 0\.0\.26/);
  assert.match(source, /aura-synth\.wasm/);
  assert.match(source, /prefers-reduced-motion: reduce/);
  assert.match(source, /computeCatenaryPath/);
  assert.equal(typeof globalThis.document, 'undefined');
});

test('module exports the required catalogs, helpers and mount function', () => {
  assert.equal(typeof mountModularSynthLab, 'function');
  assert.equal(mountModularSynthLabDefault, mountModularSynthLab);
  assert.match(source, /export function sampleOscillator\s*\(/);
  assert.match(source, /export function computeHarmonicSpectrum\s*\(\s*state\s*,\s*bins\s*=\s*SYNTH_SPECTRUM_BINS\s*\)/);
  assert.match(source, /export function computeCatenaryPath\s*\(\s*x1\s*,\s*y1\s*,\s*x2\s*,\s*y2\s*,\s*sag/);
  assert.match(source, /export function mountModularSynthLab\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  for (const fn of [
    normalizeWave, sampleOscillator, computeHarmonicSpectrum, computeCatenaryPath,
    computeSynthCableLayout, harmonicBarColor, resolveSynthPreset, resolveSynthParamSpec,
    normalizeSynthParams, formatSynthParamValue, noteNameToFrequency, ensureModularSynthStyles,
  ]) {
    assert.equal(typeof fn, 'function');
  }
  assert.equal(SYNTH_WORLD_ID, 'aura-synth');
  assert.equal(SYNTH_WORLD_URL, './arcade.html?world=aura-synth');
  assert.equal(SYNTH_WASM_URL, './xr/aura-synth.wasm');
  assert.ok(Object.isFrozen(SYNTH_ENGINE));
  assert.equal(SYNTH_ENGINE.world, 'aura-synth');
  assert.equal(SYNTH_ENGINE.engine, 'Blood 0.0.26');
  assert.equal(SYNTH_ENGINE.updateHz, 120);
  assert.equal(SYNTH_SPECTRUM_BINS, 16);
  assert.ok(Object.isFrozen(SYNTH_WAVES));
  assert.deepEqual([...SYNTH_WAVES], ['sine', 'saw', 'square', 'triangle', 'pulse']);
});

/* ══════════════════════════════════════════════════════════════════════════
   2. Frozen catalogs
   ══════════════════════════════════════════════════════════════════════════ */

test('SYNTH_MODULES exposes the five frozen bays in order with synth.blood colors', () => {
  assert.ok(Object.isFrozen(SYNTH_MODULES));
  assert.deepEqual(Object.keys(SYNTH_MODULES), ['VCO', 'VCF', 'LFO', 'ADSR', 'REVERB']);
  assert.deepEqual([...SYNTH_MODULE_IDS], ['VCO', 'VCF', 'LFO', 'ADSR', 'REVERB']);
  assert.equal(SYNTH_MODULE_LIST.length, 5);
  assert.ok(Object.isFrozen(SYNTH_MODULE_LIST));
  const colors = {
    VCO: '#ff2e58',
    VCF: '#38bdf8',
    LFO: '#facc15',
    ADSR: '#a855f7',
    REVERB: '#14dc6b',
  };
  const seenKnobs = new Set();
  SYNTH_MODULE_LIST.forEach((mod, index) => {
    assert.ok(Object.isFrozen(mod));
    assert.equal(mod.id, SYNTH_MODULE_IDS[index]);
    assert.equal(mod.name, mod.id);
    assert.equal(mod.bay, index);
    assert.equal(mod.color, colors[mod.id]);
    assert.match(mod.glow, /^#[0-9a-f]{6}$/i);
    assert.ok(mod.label && mod.role && mod.blurb);
    assert.ok(Object.isFrozen(mod.knobs) && Object.isFrozen(mod.knobIndices) && Object.isFrozen(mod.jacks));
    assert.ok(mod.jacks.length >= 2);
    assert.ok(mod.knobIndices.length >= 2 && mod.knobIndices.length <= mod.knobs.length);
    for (const idx of mod.knobIndices) {
      assert.ok(idx >= 0 && idx < 12);
      assert.ok(!seenKnobs.has(idx), `knob index ${idx} assigned once`);
      seenKnobs.add(idx);
    }
    for (const param of mod.params) {
      assert.ok(resolveSynthParamSpec(param), `${mod.id} param ${param} exists`);
    }
  });
  assert.equal(seenKnobs.size, 12, 'all twelve knobs assigned across five bays');
  assert.deepEqual([...SYNTH_MODULES.VCO.knobs], ['Tune', 'Shape', 'Glide']);
});

test('SYNTH_PATCH_PRESETS exposes the four frozen synth patches by name', () => {
  assert.ok(Object.isFrozen(SYNTH_PATCH_PRESETS));
  assert.deepEqual(Object.keys(SYNTH_PATCH_PRESETS), [
    'obsidian_pad', 'crimson_acid', 'prism_arp', 'ambient_drone',
  ]);
  assert.equal(SYNTH_PATCH_LIST.length, 4);
  assert.ok(Object.isFrozen(SYNTH_PATCH_LIST));
  assert.equal(DEFAULT_SYNTH_PATCH_ID, 'obsidian_pad');
  const expectedNames = ['Obsidian Pad', 'Crimson Acid', 'Prism Arp', 'Ambient Drone'];
  const wasmPatches = new Set();
  SYNTH_PATCH_IDS.forEach((id, index) => {
    const preset = SYNTH_PATCH_PRESETS[id];
    assert.ok(Object.isFrozen(preset));
    assert.equal(preset.id, id);
    assert.equal(preset.name, expectedNames[index]);
    assert.equal(preset.label, preset.name);
    assert.ok(preset.blurb && preset.short);
    assert.match(preset.color, /^#[0-9a-f]{6}$/i);
    assert.match(preset.glow, /^#[0-9a-f]{6}$/i);
    assert.ok(SYNTH_WAVES.includes(preset.wave));
    assert.equal(preset.wasmPatch, index);
    wasmPatches.add(preset.wasmPatch);
    assert.ok(Object.isFrozen(preset.params));
    assert.ok(Object.isFrozen(preset.envelope));
    assert.ok(Object.isFrozen(preset.knobs));
    assert.equal(preset.knobs.length, 12);
    assert.ok(Object.isFrozen(preset.aliases));
    for (const [key, value] of Object.entries(preset.params)) {
      const spec = SYNTH_PARAM_SPECS[key];
      assert.ok(spec, `${id}.${key} has a spec`);
      assert.ok(value >= spec.min && value <= spec.max, `${id}.${key} in range`);
    }
    for (const value of preset.knobs) {
      assert.ok(value >= 0 && value <= 1);
    }
    for (const envKey of ['attack', 'decay', 'sustain', 'release']) {
      assert.ok(Number.isFinite(preset.envelope[envKey]));
    }
    assert.ok(preset.reverb >= 0 && preset.reverb <= 1);
  });
  assert.equal(wasmPatches.size, 4);
});

test('SYNTH_CABLES matches the six catenary links from synth.blood', () => {
  assert.ok(Object.isFrozen(SYNTH_CABLES));
  assert.equal(SYNTH_CABLES.length, 6);
  assert.ok(Object.isFrozen(SYNTH_CABLE_IDS));
  assert.deepEqual([...SYNTH_CABLE_IDS], [
    'vco-vcf', 'vcf-reverb', 'lfo-vcf', 'adsr-reverb', 'lfo-reverb', 'adsr-vco',
  ]);
  const expected = [
    ['VCO', 'VCF'], ['VCF', 'REVERB'], ['LFO', 'VCF'],
    ['ADSR', 'REVERB'], ['LFO', 'REVERB'], ['ADSR', 'VCO'],
  ];
  SYNTH_CABLES.forEach((cable, index) => {
    assert.ok(Object.isFrozen(cable));
    assert.equal(cable.id, SYNTH_CABLE_IDS[index]);
    assert.deepEqual([cable.from, cable.to], expected[index]);
    assert.equal(cable.fromIndex, SYNTH_MODULE_IDS.indexOf(cable.from));
    assert.equal(cable.toIndex, SYNTH_MODULE_IDS.indexOf(cable.to));
    assert.ok(cable.sag > 0);
    assert.match(cable.color, /^#[0-9a-f]{6}$/i);
    assert.equal(cable.label, `${cable.from} → ${cable.to}`);
  });
  assert.ok(Object.isFrozen(SYNTH_CABLE_VIEWBOX));
  assert.equal(SYNTH_CABLE_VIEWBOX.width, 1000);
  assert.equal(SYNTH_CABLE_VIEWBOX.height, 240);
});

test('SYNTH_PARAM_SPECS defines the four slider ranges plus aliases', () => {
  assert.ok(Object.isFrozen(SYNTH_PARAM_SPECS));
  assert.deepEqual(Object.keys(SYNTH_PARAM_SPECS), ['frequency', 'cutoff', 'resonance', 'lfoRate']);
  for (const spec of Object.values(SYNTH_PARAM_SPECS)) {
    assert.ok(Object.isFrozen(spec));
    assert.ok(Number.isFinite(spec.min) && Number.isFinite(spec.max) && spec.max > spec.min);
    assert.ok(spec.step > 0);
    assert.ok(spec.defaultValue >= spec.min && spec.defaultValue <= spec.max);
    assert.ok(spec.label && spec.unit);
  }
  assert.equal(resolveSynthParamSpec('frequency').key, 'frequency');
  assert.equal(resolveSynthParamSpec('freq').key, 'frequency');
  assert.equal(resolveSynthParamSpec('filterCutoff').key, 'cutoff');
  assert.equal(resolveSynthParamSpec('Q').key, 'resonance');
  assert.equal(resolveSynthParamSpec('lfo').key, 'lfoRate');
  assert.equal(resolveSynthParamSpec('attack').key, 'attack');
  assert.equal(resolveSynthParamSpec('wet').key, 'reverb');
  assert.equal(resolveSynthParamSpec('nope'), null);
  assert.equal(resolveSynthParamSpec(null), null);
});

test('resolveSynthPreset handles ids, names, aliases, indices and objects', () => {
  assert.equal(resolveSynthPreset('obsidian_pad'), SYNTH_PATCH_PRESETS.obsidian_pad);
  assert.equal(resolveSynthPreset('Obsidian Pad'), SYNTH_PATCH_PRESETS.obsidian_pad);
  assert.equal(resolveSynthPreset('obsidian-pad'), SYNTH_PATCH_PRESETS.obsidian_pad);
  assert.equal(resolveSynthPreset('CRIMSON ACID'), SYNTH_PATCH_PRESETS.crimson_acid);
  assert.equal(resolveSynthPreset('acid'), SYNTH_PATCH_PRESETS.crimson_acid);
  assert.equal(resolveSynthPreset('prism arp'), SYNTH_PATCH_PRESETS.prism_arp);
  assert.equal(resolveSynthPreset('Drone'), SYNTH_PATCH_PRESETS.ambient_drone);
  assert.equal(resolveSynthPreset(0), SYNTH_PATCH_PRESETS.obsidian_pad);
  assert.equal(resolveSynthPreset(2), SYNTH_PATCH_PRESETS.prism_arp);
  assert.equal(resolveSynthPreset({ id: 'ambient_drone' }), SYNTH_PATCH_PRESETS.ambient_drone);
  assert.equal(resolveSynthPreset({ name: 'Crimson Acid' }), SYNTH_PATCH_PRESETS.crimson_acid);
  assert.equal(resolveSynthPreset('unknown-patch'), null);
  assert.equal(resolveSynthPreset(9), null);
  assert.equal(resolveSynthPreset(-1), null);
  assert.equal(resolveSynthPreset(null), null);
  assert.equal(resolveSynthPreset(''), null);
});

test('normalizeSynthParams clamps ranges and resolves aliases', () => {
  const defaults = normalizeSynthParams();
  for (const key of Object.keys(SYNTH_PARAM_SPECS)) {
    assert.equal(defaults[key], SYNTH_PARAM_SPECS[key].defaultValue);
  }
  const aliased = normalizeSynthParams({ freq: 440, filter: 3000, q: 0.8, lfo: 4 });
  assert.equal(aliased.frequency, 440);
  assert.equal(aliased.cutoff, 3000);
  assert.equal(aliased.resonance, 0.8);
  assert.equal(aliased.lfoRate, 4);

  const extreme = normalizeSynthParams({
    frequency: 999999, cutoff: -50, resonance: 50, lfoRate: 1e9,
  });
  assert.equal(extreme.frequency, SYNTH_PARAM_SPECS.frequency.max);
  assert.equal(extreme.cutoff, SYNTH_PARAM_SPECS.cutoff.min);
  assert.equal(extreme.resonance, 1);
  assert.equal(extreme.lfoRate, SYNTH_PARAM_SPECS.lfoRate.max);

  const nonFinite = normalizeSynthParams({ frequency: NaN, cutoff: 'abc', resonance: Infinity, lfoRate: null });
  for (const key of Object.keys(SYNTH_PARAM_SPECS)) {
    assert.ok(Number.isFinite(nonFinite[key]));
  }
  const withFallback = normalizeSynthParams({}, { frequency: 220, cutoff: 1200 });
  assert.equal(withFallback.frequency, 220);
  assert.equal(withFallback.cutoff, 1200);
});

/* ══════════════════════════════════════════════════════════════════════════
   3. Waveforms & oscillator sampling
   ══════════════════════════════════════════════════════════════════════════ */

test('normalizeWave canonicalizes aliases and falls back to sine', () => {
  assert.equal(normalizeWave('sine'), 'sine');
  assert.equal(normalizeWave('SIN'), 'sine');
  assert.equal(normalizeWave('sawtooth'), 'saw');
  assert.equal(normalizeWave('Saw'), 'saw');
  assert.equal(normalizeWave('SQUARE'), 'square');
  assert.equal(normalizeWave('tri'), 'triangle');
  assert.equal(normalizeWave('pwm'), 'pulse');
  assert.equal(normalizeWave('pulse'), 'pulse');
  assert.equal(normalizeWave('bogus'), 'sine');
  assert.equal(normalizeWave(null), 'sine');
  assert.equal(normalizeWave(42), 'sine');
});

test('sampleOscillator reproduces each canonical waveform', () => {
  // sine
  approx(sampleOscillator('sine', 0), 0, 1e-12);
  approx(sampleOscillator('sine', 0.25), 1, 1e-12);
  approx(sampleOscillator('sine', 0.5), 0, 1e-12);
  approx(sampleOscillator('sine', 0.75), -1, 1e-12);

  // saw (rising ramp -1 → +1)
  approx(sampleOscillator('saw', 0), -1, 1e-12);
  approx(sampleOscillator('saw', 0.25), -0.5, 1e-12);
  approx(sampleOscillator('saw', 0.5), 0, 1e-12);
  approx(sampleOscillator('saw', 0.75), 0.5, 1e-12);

  // square
  assert.equal(sampleOscillator('square', 0), 1);
  assert.equal(sampleOscillator('square', 0.49), 1);
  assert.equal(sampleOscillator('square', 0.5), -1);
  assert.equal(sampleOscillator('square', 0.99), -1);

  // triangle (phase aligned with sine: 0, +1, 0, -1)
  approx(sampleOscillator('triangle', 0), 0, 1e-12);
  approx(sampleOscillator('triangle', 0.25), 1, 1e-12);
  approx(sampleOscillator('triangle', 0.5), 0, 1e-12);
  approx(sampleOscillator('triangle', 0.75), -1, 1e-12);

  // pulse (25% duty, +1 then -1)
  assert.equal(sampleOscillator('pulse', 0), 1);
  assert.equal(sampleOscillator('pulse', 0.24), 1);
  assert.equal(sampleOscillator('pulse', 0.25), -1);
  assert.equal(sampleOscillator('pulse', 0.8), -1);
});

test('sampleOscillator wraps phase (including negatives and 1) periodically', () => {
  for (const wave of SYNTH_WAVES) {
    for (const p of [0, 0.125, 0.33, 0.5, 0.77, 0.999]) {
      approx(sampleOscillator(wave, p), sampleOscillator(wave, p + 1), 1e-12, `${wave} +1`);
      approx(sampleOscillator(wave, p), sampleOscillator(wave, p - 3), 1e-12, `${wave} -3`);
    }
    approx(sampleOscillator(wave, 1), sampleOscillator(wave, 0), 1e-12, `${wave} 1≡0`);
    approx(sampleOscillator(wave, 0.25), sampleOscillator(wave, -0.75), 1e-12, `${wave} -0.75`);
  }
});

test('sampleOscillator always returns finite values clamped to [-1, 1]', () => {
  const phases = [0, 0.001, 0.1, 0.25, 0.5, 0.75, 0.999, 1, 2, -1.5, 42.125];
  const waves = [...SYNTH_WAVES, 'sawtooth', 'tri', 'pwm', 'unknown', undefined, null, 7];
  for (const wave of waves) {
    for (const p of phases) {
      const v = sampleOscillator(wave, p);
      assert.ok(Number.isFinite(v), `finite ${wave} @ ${p}`);
      assert.ok(v >= -1 && v <= 1, `range ${wave} @ ${p}: ${v}`);
    }
  }
  for (const bad of [NaN, Infinity, -Infinity, 'nope', null, undefined, {}]) {
    const v = sampleOscillator('saw', bad);
    assert.ok(Number.isFinite(v), `finite phase ${String(bad)}`);
    assert.ok(v >= -1 && v <= 1);
  }
  assert.equal(sampleOscillator(undefined, 0), sampleOscillator('sine', 0));
});

/* ══════════════════════════════════════════════════════════════════════════
   4. Harmonic spectrum
   ══════════════════════════════════════════════════════════════════════════ */

test('computeHarmonicSpectrum returns 16 clamped finite bars by default', () => {
  const spectrum = computeHarmonicSpectrum({
    wave: 'saw', frequency: 110, cutoff: 2400, resonance: 0.3, lfoRate: 1, time: 0.4,
  });
  assert.ok(Array.isArray(spectrum));
  assert.equal(spectrum.length, 16);
  for (const v of spectrum) {
    assert.ok(Number.isFinite(v), 'bar finite');
    assert.ok(v >= 0 && v <= 1, `bar in [0,1]: ${v}`);
  }
  assert.ok(spectrum[0] > 0.2, 'fundamental is strong');
});

test('computeHarmonicSpectrum honours custom bins and clamps invalid counts', () => {
  assert.equal(computeHarmonicSpectrum({ wave: 'sine' }, 8).length, 8);
  assert.equal(computeHarmonicSpectrum({ wave: 'sine' }, 1).length, 1);
  assert.equal(computeHarmonicSpectrum({ wave: 'sine' }, 2.9).length, 2);
  assert.equal(computeHarmonicSpectrum({ wave: 'sine' }, '12').length, 12);
  assert.equal(computeHarmonicSpectrum({ wave: 'sine' }, 0).length, 1);
  assert.equal(computeHarmonicSpectrum({ wave: 'sine' }, -4).length, 1);
  assert.equal(computeHarmonicSpectrum({ wave: 'sine' }, 999).length, SYNTH_SPECTRUM_MAX_BINS);
  assert.equal(computeHarmonicSpectrum({ wave: 'sine' }, NaN).length, SYNTH_SPECTRUM_BINS);
  assert.equal(computeHarmonicSpectrum({ wave: 'sine' }, undefined).length, SYNTH_SPECTRUM_BINS);
  assert.equal(computeHarmonicSpectrum({ wave: 'sine' }, null).length, SYNTH_SPECTRUM_BINS);
});

test('harmonic content follows the selected waveform', () => {
  const base = { frequency: 100, cutoff: 19000, resonance: 0, lfoRate: 0, lfoDepth: 0, envelope: 1 };
  const sine = computeHarmonicSpectrum({ ...base, wave: 'sine' }, 16);
  assert.ok(sine[0] > 0.5);
  for (let i = 1; i < sine.length; i += 1) assert.equal(sine[i], 0, `sine silence at harmonic ${i + 1}`);

  const square = computeHarmonicSpectrum({ ...base, wave: 'square' }, 16);
  assert.ok(square[0] > 0);
  assert.equal(square[1], 0, 'square even harmonic 2 zero');
  assert.ok(square[2] > 0, 'square odd harmonic 3 present');
  assert.equal(square[3], 0, 'square even harmonic 4 zero');
  assert.ok(square[2] < square[0]);
  assert.ok(square[4] < square[2]);

  const triangle = computeHarmonicSpectrum({ ...base, wave: 'triangle' }, 16);
  assert.ok(triangle[0] > 0);
  assert.equal(triangle[1], 0, 'triangle even harmonic 2 zero');
  assert.ok(triangle[2] > 0);
  assert.ok(triangle[2] < square[2], 'triangle rolls off faster than square');

  const saw = computeHarmonicSpectrum({ ...base, wave: 'saw', resonance: 0.0 }, 16);
  assert.ok(saw[0] > saw[1]);
  assert.ok(saw[1] > saw[3]);
  assert.ok(saw[3] > saw[7]);
  assert.ok(saw[1] > 0, 'saw has harmonic 2');

  const pulse = computeHarmonicSpectrum({ ...base, wave: 'pulse' }, 16);
  assert.ok(pulse[0] > 0);
  assert.ok(pulse.some((v, i) => i > 0 && v > 0), 'pulse has upper harmonics');

  assert.deepEqual(
    computeHarmonicSpectrum({ ...base, wave: 'sawtooth' }, 16),
    computeHarmonicSpectrum({ ...base, wave: 'saw' }, 16),
    'wave alias matches canonical',
  );
});

test('cutoff attenuates high harmonics and resonance bumps the cutoff region', () => {
  const base = {
    wave: 'saw', frequency: 100, cutoff: 16000, resonance: 0,
    lfoRate: 0, lfoDepth: 0, envelope: 1, time: 0,
  };
  const open = computeHarmonicSpectrum(base, 16);
  const closed = computeHarmonicSpectrum({ ...base, cutoff: 260 }, 16);
  assert.ok(closed[0] >= open[0] - 0.02, 'fundamental barely affected by 260 Hz cutoff');
  assert.ok(closed[7] < open[7], '8th harmonic attenuated by low cutoff');
  assert.ok(closed[15] <= closed[7] + 1e-9, 'higher harmonics keep falling');

  // Harmonic 8 of a 100 Hz saw sits at 800 Hz; resonate right on the cutoff.
  const resonantBase = { ...base, cutoff: 800, resonance: 0 };
  const flat = computeHarmonicSpectrum(resonantBase, 16);
  const resonant = computeHarmonicSpectrum({ ...resonantBase, resonance: 1 }, 16);
  assert.ok(resonant[7] > flat[7], 'resonance lifts the harmonic at cutoff');
  assert.ok(resonant[7] <= 1);
  assert.ok(flat[7] <= 1);
});

test('LFO and time modulate the ribbon while staying deterministic', () => {
  const state = {
    wave: 'saw', frequency: 110, cutoff: 2000, resonance: 0.4,
    lfoRate: 3.5, lfoDepth: 0.3, envelope: 1, time: 0,
  };
  const a = computeHarmonicSpectrum(state, 16);
  const b = computeHarmonicSpectrum({ ...state, time: 0.37 }, 16);
  const c = computeHarmonicSpectrum({ ...state, time: 0.37 }, 16);
  assert.deepEqual(b, c, 'deterministic for identical state');
  assert.notDeepEqual(a, b, 'time moves the LFO and changes the spectrum');
  for (const v of b) assert.ok(v >= 0 && v <= 1);
  const lfoPhase = computeHarmonicSpectrum({ ...state, lfoPhase: 0.25 }, 16);
  assert.notDeepEqual(a, lfoPhase);
});

test('computeHarmonicSpectrum clamps extreme or malformed states safely', () => {
  const extremes = [
    { wave: 'saw', frequency: 999999, cutoff: -500, resonance: 99, envelope: 10, drive: 99, lfoRate: 1e9, time: 1e9 },
    { wave: 'square', frequency: -50, cutoff: 1e9, resonance: -5, envelope: -2, lfoRate: -30, time: -1e9 },
    { wave: 'pulse', duty: 0, frequency: 20, cutoff: 40, resonance: 1, envelope: 1, drive: 1 },
    { wave: 'triangle', duty: 1 },
  ];
  for (const state of extremes) {
    const spectrum = computeHarmonicSpectrum(state, 16);
    assert.equal(spectrum.length, 16);
    for (const v of spectrum) {
      assert.ok(Number.isFinite(v), `finite for ${JSON.stringify(state)}`);
      assert.ok(v >= 0 && v <= 1, `clamped 0..1 for ${JSON.stringify(state)}: ${v}`);
    }
  }
  // envelope 0 silences the ribbon
  const silent = computeHarmonicSpectrum({ wave: 'saw', envelope: 0 }, 16);
  assert.deepEqual(silent, new Array(16).fill(0));

  // Invalid state objects fall back cleanly
  for (const bad of [undefined, null, 'saw', 42, true]) {
    const spectrum = computeHarmonicSpectrum(bad, 16);
    assert.equal(spectrum.length, 16);
    for (const v of spectrum) assert.ok(Number.isFinite(v) && v >= 0 && v <= 1);
  }
  const numericState = computeHarmonicSpectrum({ frequency: '110', cutoff: '2400', resonance: '0.3' }, 16);
  for (const v of numericState) assert.ok(Number.isFinite(v) && v >= 0 && v <= 1);
});

/* ══════════════════════════════════════════════════════════════════════════
   5. Catenary SVG paths, cable layout & helpers
   ══════════════════════════════════════════════════════════════════════════ */

test('computeCatenaryPath builds a quadratic cable with exact midpoint sag', () => {
  assert.equal(computeCatenaryPath(0, 0, 100, 0, 20), 'M 0 0 Q 50 40 100 0');
  assert.equal(computeCatenaryPath(10, 20, 110, 60, 30), 'M 10 20 Q 60 100 110 60');

  const d = computeCatenaryPath(12, 34, 212, 74, 25);
  const nums = d.match(/-?\d+(?:\.\d+)?/g).map(Number);
  assert.equal(nums.length, 6);
  assert.equal(nums[0], 12);
  assert.equal(nums[1], 34);
  assert.equal(nums[2], 112, 'control x at horizontal midpoint');
  assert.equal(nums[3], (34 + 74) / 2 + 50, 'control y = chord midpoint + 2·sag');
  assert.equal(nums[4], 212);
  assert.equal(nums[5], 74);
});

test('computeCatenaryPath handles zero/negative sag and malformed inputs', () => {
  const flat = computeCatenaryPath(0, 10, 100, 10, 0);
  assert.equal(flat, 'M 0 10 Q 50 10 100 10');
  assert.equal(computeCatenaryPath(0, 10, 100, 10, -15), flat, 'negative sag clamps to 0');

  const deep = computeCatenaryPath(0, 10, 100, 10, 45);
  assert.notEqual(deep, flat);
  assert.match(deep, /^M -?\d+(?:\.\d+)? -?\d+(?:\.\d+)? Q -?\d+(?:\.\d+)? -?\d+(?:\.\d+)? -?\d+(?:\.\d+)? -?\d+(?:\.\d+)?$/);

  for (const args of [[], [NaN, 0, 10, 0, 5], [0, Infinity, 100, 0, 'x'], [null, undefined, undefined, undefined, undefined]]) {
    const path = computeCatenaryPath(...args);
    assert.match(path, /^M /);
    assert.match(path, / Q /);
    assert.doesNotMatch(path, /NaN|Infinity|undefined/);
    const nums = path.match(/-?\d+(?:\.\d+)?/g).map(Number);
    assert.equal(nums.length, 6);
    for (const n of nums) assert.ok(Number.isFinite(n));
  }
  assert.equal(computeCatenaryPath(0, 0, 100, 0, 20), computeCatenaryPath(0, 0, 100, 0, 20), 'pure');
  // Sagged midpoint below chord for every sag value
  for (const sag of [1, 12, 40, 120]) {
    const path = computeCatenaryPath(0, 0, 200, 0, sag);
    const nums = path.match(/-?\d+(?:\.\d+)?/g).map(Number);
    assert.equal(nums[3], sag * 2);
    assert.ok(nums[3] > 0);
  }
});

test('computeSynthCableLayout produces six frozen catenary cables in the viewBox', () => {
  const layout = computeSynthCableLayout();
  assert.ok(Object.isFrozen(layout));
  assert.equal(layout.length, 6);
  layout.forEach((geo, index) => {
    assert.ok(Object.isFrozen(geo));
    assert.equal(geo.index, index);
    assert.equal(geo.id, SYNTH_CABLE_IDS[index]);
    assert.equal(geo.from, SYNTH_CABLES[index].from);
    assert.equal(geo.to, SYNTH_CABLES[index].to);
    assert.equal(geo.color, SYNTH_CABLES[index].color);
    for (const key of ['x1', 'y1', 'x2', 'y2', 'sag']) {
      assert.ok(Number.isFinite(geo[key]), `${geo.id}.${key} finite`);
    }
    assert.ok(geo.sag > 0);
    assert.ok(geo.x1 >= 0 && geo.x1 <= SYNTH_CABLE_VIEWBOX.width);
    assert.ok(geo.x2 >= 0 && geo.x2 <= SYNTH_CABLE_VIEWBOX.width);
    assert.equal(geo.y1, geo.y2);
    assert.equal(geo.path, computeCatenaryPath(geo.x1, geo.y1, geo.x2, geo.y2, geo.sag));
    assert.match(geo.path, /^M .* Q .*$/);
  });
  assert.deepEqual(computeSynthCableLayout(), layout, 'deterministic layout');
});

test('harmonicBarColor sweeps the five bay hues as valid hex colors', () => {
  assert.equal(harmonicBarColor(0, 16), '#ff2e58');
  const seen = new Set();
  for (let i = 0; i < 16; i += 1) {
    const color = harmonicBarColor(i, 16);
    assert.match(color, /^#[0-9a-f]{6}$/i, `bar ${i}`);
    seen.add(color);
    assert.equal(harmonicBarColor(i, 16), color, 'deterministic');
  }
  assert.ok(seen.size >= 8, 'ribbon sweeps multiple hues');
  assert.match(harmonicBarColor(-5, 16), /^#[0-9a-f]{6}$/i);
  assert.match(harmonicBarColor(99, 16), /^#[0-9a-f]{6}$/i);
  assert.match(harmonicBarColor(NaN, NaN), /^#[0-9a-f]{6}$/i);
  assert.equal(harmonicBarColor(0, 1), '#ff2e58');
});

test('noteNameToFrequency and formatSynthParamValue format musically', () => {
  approx(noteNameToFrequency('A4'), 440, 1e-6);
  approx(noteNameToFrequency('C4'), 261.63, 0.01);
  approx(noteNameToFrequency('A#4'), 466.16, 0.01);
  approx(noteNameToFrequency('bb3'), 233.08, 0.01);
  approx(noteNameToFrequency('C1'), 32.7, 0.01);
  assert.equal(noteNameToFrequency('C-1'), 20, 'frequencies clamp to the 20 Hz floor');
  assert.equal(noteNameToFrequency('H4'), null);
  assert.equal(noteNameToFrequency('440'), null);
  assert.equal(noteNameToFrequency(null), null);

  assert.equal(formatSynthParamValue('frequency', 110), '110 Hz');
  assert.equal(formatSynthParamValue('cutoff', 2400), '2.4 kHz');
  assert.equal(formatSynthParamValue('cutoff', 12000), '12 kHz');
  assert.equal(formatSynthParamValue('resonance', 0.5), '50%');
  assert.equal(formatSynthParamValue('lfoRate', 1.2), '1.2 Hz');
  assert.equal(formatSynthParamValue('attack', 0.35), '350 ms');
  assert.equal(formatSynthParamValue('release', 1.3), '1.3 s');
  assert.equal(formatSynthParamValue('bogus', 1), '');
});

test('ensureModularSynthStyles injects the stylesheet once per document', () => {
  const nodes = [];
  const styleDoc = {
    head: {
      appendChild(el) { nodes.push(el); el.parentNode = this; return el; },
    },
    createElement(tag) {
      return { tagName: String(tag).toUpperCase(), id: '', textContent: '', attrs: {}, setAttribute(k, v) { this.attrs[k] = v; } };
    },
    getElementById(id) { return nodes.find((el) => el.id === id) || null; },
  };
  const first = ensureModularSynthStyles(styleDoc);
  assert.ok(first);
  assert.equal(first.id, SYNTH_STYLE_ID);
  assert.equal(nodes.length, 1);
  assert.equal(first.textContent, SYNTH_CSS);
  assert.match(SYNTH_CSS, /\.msl\b/);
  assert.match(SYNTH_CSS, /prefers-reduced-motion: reduce/);
  assert.match(SYNTH_CSS, /\.msl-cables/);
  assert.match(SYNTH_CSS, /is-off/);
  const second = ensureModularSynthStyles(styleDoc);
  assert.equal(second, first);
  assert.equal(nodes.length, 1, 'no duplicate stylesheet');
  assert.equal(ensureModularSynthStyles(null), null);
});

/* ══════════════════════════════════════════════════════════════════════════
   6. Mount lifecycle in a fake DOM
   ══════════════════════════════════════════════════════════════════════════ */

test('mountModularSynthLab rejects invalid containers without throwing', () => {
  assert.equal(mountModularSynthLab(null), null);
  assert.equal(mountModularSynthLab(undefined), null);
  assert.equal(mountModularSynthLab({}), null);
  assert.equal(mountModularSynthLab('#does-not-exist'), null);
});

test('mount renders an obsidian 5-bay rack with presets, sliders, cables, scope and arcade link', () => {
  const env = setupEnv();
  const { doc, container, controller } = env;
  assert.ok(controller);
  assert.deepEqual(
    Object.keys(controller).sort(),
    ['destroy', 'getState', 'selectPreset', 'setParam', 'toggleCable', 'triggerNote'],
  );
  for (const fn of Object.values(controller)) assert.equal(typeof fn, 'function');

  // Styles injected once into <head>
  const style = doc.getElementById(SYNTH_STYLE_ID);
  assert.ok(style);
  assert.equal(doc.head.querySelectorAll(`#${SYNTH_STYLE_ID}`).length, 1);

  // Root
  const root = container.querySelector('[data-msl-root]');
  assert.ok(root);
  assert.ok(root.classList.contains('msl'));
  assert.equal(root.getAttribute('data-preset'), 'obsidian_pad');
  assert.match(textOf(root), /Modular Synth\s+Lab/);
  assert.match(textOf(root), /aura-synth\.wasm/i);

  // Five bays with expected modules and twelve knobs
  const bays = container.querySelectorAll('.msl-bay');
  assert.equal(bays.length, 5);
  assert.deepEqual(bays.map((b) => b.getAttribute('data-msl-module')), ['VCO', 'VCF', 'LFO', 'ADSR', 'REVERB']);
  assert.equal(container.querySelectorAll('.msl-knob').length, 12);
  assert.equal(container.querySelectorAll('.msl-jack').length, 10);
  for (const bay of bays) {
    const mod = SYNTH_MODULES[bay.getAttribute('data-msl-module')];
    assert.equal(bay.style.getPropertyValue('--module-color'), mod.color);
    assert.equal(bay.getAttribute('role'), 'button');
    assert.equal(bay.getAttribute('tabindex'), '0');
  }

  // Four clickable preset pills with the required names
  const pills = container.querySelectorAll('.msl-preset-pill');
  assert.equal(pills.length, 4);
  assert.deepEqual(pills.map((p) => p.textContent), ['Obsidian Pad', 'Crimson Acid', 'Prism Arp', 'Ambient Drone']);
  assert.deepEqual(pills.map((p) => p.getAttribute('data-msl-preset')), [
    'obsidian_pad', 'crimson_acid', 'prism_arp', 'ambient_drone',
  ]);
  assert.equal(pills[0].getAttribute('aria-pressed'), 'true');
  assert.equal(pills[1].getAttribute('aria-pressed'), 'false');

  // Four sliders with correct ranges and initial preset values
  const sliders = container.querySelectorAll('.msl-slider');
  assert.equal(sliders.length, 4);
  assert.deepEqual(sliders.map((s) => s.getAttribute('data-msl-param')), ['frequency', 'cutoff', 'resonance', 'lfoRate']);
  for (const slider of sliders) {
    const key = slider.getAttribute('data-msl-param');
    const spec = SYNTH_PARAM_SPECS[key];
    assert.equal(slider.getAttribute('type'), 'range');
    assert.equal(Number(slider.getAttribute('min')), spec.min);
    assert.equal(Number(slider.getAttribute('max')), spec.max);
    assert.equal(Number(slider.getAttribute('step')), spec.step);
    assert.equal(Number(slider.value), SYNTH_PATCH_PRESETS.obsidian_pad.params[key]);
    const valueEl = container.querySelector(`[data-msl-value="${key}"]`);
    assert.ok(valueEl);
    assert.equal(valueEl.textContent, formatSynthParamValue(key, SYNTH_PATCH_PRESETS.obsidian_pad.params[key]));
  }

  // Six glowing SVG catenary cables
  const svg = container.querySelector('[data-msl-cables]');
  assert.ok(svg);
  assert.equal(svg.getAttribute('viewBox'), '0 0 1000 240');
  const cables = container.querySelectorAll('.msl-cable');
  assert.equal(cables.length, 6);
  assert.deepEqual(cables.map((c) => c.getAttribute('data-msl-cable')), [...SYNTH_CABLE_IDS]);
  for (const cable of cables) {
    assert.equal(cable.getAttribute('data-msl-active'), 'true');
    assert.equal(cable.classList.contains('is-off'), false);
  }
  const paths = container.querySelectorAll('.msl-cable-core');
  assert.equal(paths.length, 6);
  for (const path of paths) {
    const d = path.getAttribute('d');
    assert.match(d, /^M .* Q .*$/);
    assert.match(path.getAttribute('stroke'), /^#[0-9a-f]{6}$/i);
  }

  // Oscilloscope canvas has 16 bars drawn and spectrum state exposed
  const canvas = container.querySelector('[data-msl-scope]');
  assert.ok(canvas);
  assert.equal(canvas.width, 640);
  assert.equal(canvas.height, 170);
  const ctx = canvas._ctx;
  assert.ok(ctx, 'canvas gained a 2d context');
  assert.ok(ctx.fillRects().length >= 16, 'oscilloscope drew bar rectangles');
  assert.ok(ctx.fillRects().some((op) => op.fillStyle !== '#000000'));
  const spectrumAttr = root.getAttribute('data-msl-spectrum');
  assert.equal(spectrumAttr.split(',').length, 16);
  assert.equal(container.querySelector('[data-msl-scope-meta]').textContent.includes('STEP 01/16'), true);
  assert.equal(controller.getState().spectrum.length, 16);
  assert.ok(controller.getState().spectrum.every((v) => v >= 0 && v <= 1));

  // Arcade link
  const link = container.querySelector('[data-msl-link="arcade"]');
  assert.ok(link);
  assert.equal(link.tagName, 'A');
  assert.equal(link.getAttribute('href'), './arcade.html?world=aura-synth');
  assert.match(textOf(link), /Aura Synth/i);

  // Status + audio toggle default off
  assert.ok(container.querySelector('[data-msl-status]').textContent.includes('Obsidian Pad'));
  const audioBtn = container.querySelector('[data-msl-action="audio"]');
  assert.equal(audioBtn.getAttribute('aria-pressed'), 'false');
  assert.match(textOf(audioBtn), /Audio: Off/);

  controller.destroy();
});

test('selectPreset switches patches by pill click, name, id and index', () => {
  const env = setupEnv();
  const { container, controller } = env;
  const pills = container.querySelectorAll('.msl-preset-pill');
  const root = container.querySelector('[data-msl-root]');

  // Click Crimson Acid pill
  click(pills[1]);
  let state = controller.getState();
  assert.equal(state.presetId, 'crimson_acid');
  assert.equal(state.presetName, 'Crimson Acid');
  assert.equal(state.wave, 'saw');
  assert.equal(state.params.cutoff, 780);
  assert.equal(state.params.resonance, 0.82);
  assert.equal(state.params.frequency, 174.61);
  assert.equal(state.envelope.sustain, 0.32);
  assert.equal(state.reverb, 0.2);
  assert.equal(root.getAttribute('data-preset'), 'crimson_acid');
  assert.equal(pills[1].getAttribute('aria-pressed'), 'true');
  assert.equal(pills[1].classList.contains('is-active'), true);
  assert.equal(pills[0].getAttribute('aria-pressed'), 'false');
  assert.equal(Number(container.querySelector('[data-msl-param="cutoff"]').value), 780);
  assert.equal(container.querySelector('[data-msl-value="cutoff"]').textContent, '780 Hz');
  assert.ok(container.querySelector('[data-msl-status]').textContent.includes('Crimson Acid'));

  // Select by display name
  const prism = controller.selectPreset('Prism Arp');
  assert.equal(prism.id, 'prism_arp');
  state = controller.getState();
  assert.equal(state.presetId, 'prism_arp');
  assert.equal(state.wave, 'square');
  assert.equal(state.params.frequency, 440);
  assert.equal(state.params.resonance, 0.46);
  assert.equal(pills[2].getAttribute('aria-pressed'), 'true');

  // Select by alias / index
  assert.equal(controller.selectPreset('drone').id, 'ambient_drone');
  assert.equal(controller.getState().wave, 'triangle');
  assert.equal(controller.getState().params.lfoRate, 0.2);
  assert.equal(controller.selectPreset(0).id, 'obsidian_pad');
  assert.equal(controller.getState().presetId, 'obsidian_pad');

  // Unknown presets are ignored safely
  assert.equal(controller.selectPreset('nope'), null);
  assert.equal(controller.getState().presetId, 'obsidian_pad');
  assert.equal(controller.selectPreset(null), null);

  // Preset switch redraws oscilloscope with changed characteristics
  const canvas = container.querySelector('[data-msl-scope]');
  const before = canvas._ctx.ops.length;
  controller.selectPreset('Ambient Drone');
  assert.ok(canvas._ctx.ops.length > before, 'scope redrew on preset switch');
  controller.destroy();
});

test('sliders and setParam clamp values, resolve aliases and sync the UI', () => {
  const env = setupEnv();
  const { container, controller } = env;

  // Simulate dragging the cutoff slider
  const cutoffInput = container.querySelector('[data-msl-param="cutoff"]');
  cutoffInput.value = '2500';
  cutoffInput.dispatchEvent({ type: 'input' });
  assert.equal(controller.getState().params.cutoff, 2500);
  assert.equal(container.querySelector('[data-msl-value="cutoff"]').textContent, '2.5 kHz');

  // change event also works
  const resInput = container.querySelector('[data-msl-param="resonance"]');
  resInput.value = '0.65';
  resInput.dispatchEvent({ type: 'change' });
  assert.equal(controller.getState().params.resonance, 0.65);
  assert.equal(container.querySelector('[data-msl-value="resonance"]').textContent, '65%');

  // setParam clamps to spec bounds
  assert.equal(controller.setParam('cutoff', 999999), 12000);
  assert.equal(controller.getState().params.cutoff, 12000);
  assert.equal(Number(cutoffInput.value), 12000);
  assert.equal(container.querySelector('[data-msl-value="cutoff"]').textContent, '12 kHz');

  assert.equal(controller.setParam('frequency', -100), SYNTH_PARAM_SPECS.frequency.min);
  assert.equal(controller.setParam('resonance', -5), 0);
  assert.equal(controller.setParam('resonance', 50), 1);
  assert.equal(controller.setParam('lfoRate', 999), SYNTH_PARAM_SPECS.lfoRate.max);

  // aliases + non-finite fallback
  assert.equal(controller.setParam('freq', 330), 330);
  assert.equal(controller.getState().frequency, 330);
  assert.equal(controller.setParam('filterCutoff', 1800), 1800);
  assert.equal(controller.getState().params.cutoff, 1800);

  const before = controller.getState().params.cutoff;
  assert.equal(controller.setParam('cutoff', 'not-a-number'), before, 'non-finite keeps current');
  assert.equal(controller.setParam('bogusParam', 5), null);
  assert.equal(controller.setParam(null, 5), null);

  // Object form applies multiple params at once
  const applied = controller.setParam({ cutoff: 900, resonance: 0.4, lfoRate: 2.5, nope: 1 });
  assert.deepEqual(applied, { cutoff: 900, resonance: 0.4, lfoRate: 2.5 });
  assert.equal(controller.getState().params.cutoff, 900);
  assert.equal(controller.getState().params.lfoRate, 2.5);
  assert.equal(Number(container.querySelector('[data-msl-param="cutoff"]').value), 900);

  // Extra envelope/reverb params are accepted and returned
  assert.equal(controller.setParam('attack', 0.05), 0.05);
  assert.equal(controller.getState().envelope.attack, 0.05);
  assert.equal(controller.setParam('wet', 0.7), 0.7);
  assert.equal(controller.getState().reverb, 0.7);

  // Slider fill CSS var and aria-valuetext update
  const fill = cutoffInput.style.getPropertyValue('--fill');
  assert.match(fill, /%$/);
  assert.equal(cutoffInput.getAttribute('aria-valuetext'), '900 Hz');
  controller.destroy();
});

test('toggleCable patches and unpatches glowing cables and updates state', () => {
  const env = setupEnv();
  const { container, controller } = env;
  const group = container.querySelector('[data-msl-cable="vco-vcf"]');

  assert.equal(controller.getState().cables['vco-vcf'], true);
  assert.equal(controller.getState().activeCables.length, 6);

  // Toggle by id
  assert.equal(controller.toggleCable('vco-vcf'), false);
  assert.equal(controller.getState().cables['vco-vcf'], false);
  assert.equal(group.classList.contains('is-off'), true);
  assert.equal(group.getAttribute('data-msl-active'), 'false');
  assert.equal(controller.getState().activeCables.length, 5);
  assert.ok(!controller.getState().activeCables.includes('vco-vcf'));

  // Toggle by index
  assert.equal(controller.toggleCable(0), true);
  assert.equal(group.classList.contains('is-off'), false);
  assert.equal(group.getAttribute('data-msl-active'), 'true');

  // Toggle by from/to object and forced state
  assert.equal(controller.toggleCable({ from: 'LFO', to: 'VCF' }), false);
  assert.equal(controller.getState().cables['lfo-vcf'], false);
  assert.equal(controller.toggleCable('lfo-vcf', true), true);
  assert.equal(controller.getState().cables['lfo-vcf'], true);
  assert.equal(controller.toggleCable('lfo-vcf', true), true, 'forced idempotent');

  // Unknown cables return null and leave state untouched
  assert.equal(controller.toggleCable('nope'), null);
  assert.equal(controller.toggleCable(99), null);
  assert.equal(controller.toggleCable(null), null);
  assert.equal(controller.getState().activeCables.length, 6);

  // Preset switching preserves user cable patches
  controller.toggleCable('adsr-vco');
  assert.equal(controller.getState().cables['adsr-vco'], false);
  controller.selectPreset('Crimson Acid');
  assert.equal(controller.getState().cables['adsr-vco'], false);
  controller.destroy();
});

test('triggerNote advances pulses/steps, updates active bay and draws the ribbon', () => {
  const env = setupEnv();
  const { container, controller } = env;
  const bays = container.querySelectorAll('.msl-bay');

  let note = controller.triggerNote();
  assert.equal(note.bay, 0);
  assert.equal(note.moduleId, 'VCO');
  assert.equal(note.frequency, SYNTH_PATCH_PRESETS.obsidian_pad.params.frequency);
  assert.equal(note.step, 1);
  assert.equal(note.pulses, 1);
  let state = controller.getState();
  assert.equal(state.pulses, 1);
  assert.equal(state.step, 1);
  assert.equal(state.activeBay, 0);
  assert.equal(state.activeModule, 'VCO');
  assert.equal(bays[0].classList.contains('is-active'), true);

  // Trigger by bay index
  note = controller.triggerNote(2);
  assert.equal(note.bay, 2);
  assert.equal(note.moduleId, 'LFO');
  assert.equal(controller.getState().activeBay, 2);
  assert.equal(bays[2].classList.contains('is-active'), true);
  assert.equal(bays[0].classList.contains('is-active'), false);

  // Trigger by note name
  note = controller.triggerNote('A4');
  assert.equal(note.frequency, 440);
  assert.equal(note.bay, 2, 'bay retained');
  assert.equal(controller.getState().lastFrequency, 440);

  // Trigger by frequency number
  note = controller.triggerNote(880);
  assert.equal(note.frequency, 880);

  // Trigger by options object
  note = controller.triggerNote({ bay: 'REVERB', frequency: 123.4, velocity: 0.5 });
  assert.equal(note.bay, 4);
  assert.equal(note.moduleId, 'REVERB');
  assert.equal(note.frequency, 123.4);
  assert.equal(note.velocity, 0.5);
  assert.equal(controller.getState().activeBay, 4);

  // Step wraps around 16
  const stepBefore = controller.getState().step;
  for (let i = 0; i < 16; i += 1) controller.triggerNote(i % 5);
  assert.equal(controller.getState().step, stepBefore, '16 triggers wrap the step');
  assert.equal(controller.getState().pulses, 5 + 16);

  // Clicking a bay triggers a note at that bay; Enter / Space keyboard too
  const pulsesBefore = controller.getState().pulses;
  click(bays[3]);
  assert.equal(controller.getState().pulses, pulsesBefore + 1);
  assert.equal(controller.getState().activeBay, 3);
  assert.match(container.querySelector('[data-msl-status]').textContent, /ADSR/);

  const enterEv = { type: 'keydown', key: 'Enter' };
  bays[1].dispatchEvent(enterEv);
  assert.equal(controller.getState().pulses, pulsesBefore + 2);
  assert.equal(controller.getState().activeBay, 1);
  assert.equal(enterEv.defaultPrevented, true);

  const spaceEv = { type: 'keydown', key: ' ' };
  bays[3].dispatchEvent(spaceEv);
  assert.equal(controller.getState().pulses, pulsesBefore + 3);
  assert.equal(controller.getState().activeBay, 3);

  const noopEv = { type: 'keydown', key: 'x' };
  bays[1].dispatchEvent(noopEv);
  assert.equal(controller.getState().pulses, pulsesBefore + 3, 'other keys ignored');
  assert.equal(noopEv.defaultPrevented, undefined);

  // Scope meta tracks step + pulses + frequency
  const meta = container.querySelector('[data-msl-scope-meta]').textContent;
  assert.match(meta, /PULSES|PULSE/);
  assert.match(meta, /\d+ Hz/);
  const spectrum = controller.getState().spectrum;
  assert.equal(spectrum.length, 16);
  for (const v of spectrum) assert.ok(v >= 0 && v <= 1);
  controller.destroy();
});

test('Audio toggle is a safe no-op without Web Audio and drives a mock context when present', () => {
  // Headless / no AudioContext
  const headless = setupEnv();
  const audioBtn = headless.container.querySelector('[data-msl-action="audio"]');
  assert.doesNotThrow(() => click(audioBtn));
  assert.equal(headless.controller.getState().audioEnabled, false);
  assert.equal(audioBtn.getAttribute('aria-pressed'), 'false');
  assert.match(headless.container.querySelector('[data-msl-status]').textContent, /unavailable/i);
  assert.doesNotThrow(() => headless.controller.triggerNote(1));
  assert.equal(headless.controller.getState().pulses, 1);
  assert.equal(headless.controller.destroy(), true);

  // With a mock AudioContext supplied via window
  const env = setupEnv({ autoStart: false }, { AudioContext: MockAudioContext });
  const { container, controller, win } = env;
  const button = container.querySelector('[data-msl-action="audio"]');
  assert.equal(controller.getState().audioAvailable, true);
  click(button);
  let state = controller.getState();
  assert.equal(state.audioEnabled, true);
  assert.equal(button.getAttribute('aria-pressed'), 'true');
  assert.match(textOf(button), /Audio: On/);
  assert.match(container.querySelector('[data-msl-status]').textContent, /Web Audio preview on/i);

  // Triggering a note while enabled is safe against the supplied mock context
  assert.doesNotThrow(() => controller.triggerNote({ bay: 2, frequency: 440 }));
  click(button);
  assert.equal(controller.getState().audioEnabled, false);
  assert.match(textOf(button), /Audio: Off/);

  // Re-enable and verify context can be torn down cleanly on destroy
  click(button);
  controller.triggerNote(2);
  controller.destroy();
  assert.equal(controller.getState().audioEnabled, false);
  assert.equal(win.devicePixelRatio, 1);
});

test('Web Audio preview attaches oscillator and gain nodes on click and note trigger', () => {
  let created = null;
  class TrackingAudioContext extends MockAudioContext {
    constructor() {
      super();
      created = this;
    }
  }
  const env = setupEnv({ autoStart: false }, { AudioContext: TrackingAudioContext });
  const { container, controller } = env;
  click(container.querySelector('[data-msl-action="audio"]'));

  // Audio context is created lazily on enable (or first play)
  controller.triggerNote({ bay: 1, frequency: 330, velocity: 0.8 });
  assert.ok(created, 'AudioContext constructed');
  assert.equal(created.resumed, 1);
  assert.equal(created.created.oscillators.length, 1);
  const osc = created.created.oscillators[0];
  assert.equal(osc.type, 'sawtooth', 'VCO saw maps to Web Audio sawtooth');
  assert.equal(osc.frequency.value, 330);
  assert.equal(osc.started, true);
  assert.equal(osc.stopped, true);
  assert.ok(osc.connections.length >= 1);
  assert.equal(created.created.gains.length, 2, 'master gain plus note envelope gain');
  assert.ok(created.created.gains[1].gain.calls.length >= 2, 'gain envelopes the note');
  assert.equal(created.closed, 0);

  // Disabling keeps context idle; destroying closes it
  click(container.querySelector('[data-msl-action="audio"]'));
  assert.equal(controller.getState().audioEnabled, false);
  controller.destroy();
  assert.equal(created.closed, 1);
});

test('animation loop advances time and spectrum, and destroy cancels pending frames', () => {
  const scheduler = makeRafScheduler();
  const env = setupEnv({ autoStart: true }, { scheduler });
  const { container, controller, scheduler: sched } = env;
  assert.equal(sched.pendingCount, 1, 'animation frame scheduled');
  assert.equal(sched.requested, 1);

  const spectrums = [controller.getState().spectrum];
  const times = [controller.getState().time];
  for (let i = 1; i <= 4; i += 1) {
    const flushed = sched.flush(i * 40);
    assert.equal(flushed, 1);
    spectrums.push(controller.getState().spectrum);
    times.push(controller.getState().time);
    assert.equal(sched.pendingCount, 1, 'next frame scheduled');
  }
  assert.ok(times[4] > times[0], 'time advanced');
  assert.notDeepEqual(spectrums[0], spectrums[4], 'spectrum animates over time');
  const scopeCanvas = container.querySelector('[data-msl-scope]');
  assert.ok(scopeCanvas._ctx.ops.length > 0);

  // Reduced motion would stop it, but here destroy must cancel the pending frame
  const pendingBefore = sched.pendingCount;
  assert.equal(pendingBefore, 1);
  assert.equal(controller.destroy(), true);
  assert.equal(sched.pendingCount, 0, 'pending animation frame cancelled');
  assert.equal(controller.destroy(), false, 'idempotent destroy');
  assert.equal(sched.flush(1000), 0, 'no frame fires after destroy');
  assert.equal(container.children.length, 0, 'DOM cleaned up');
});

test('reduced motion renders one static frame and schedules no animation loop', () => {
  const scheduler = makeRafScheduler();
  const env = setupEnv({ autoStart: true }, { scheduler, reducedMotion: true });
  const { container, controller } = env;
  assert.equal(scheduler.pendingCount, 0);
  assert.equal(scheduler.requested, 0);
  const canvas = container.querySelector('[data-msl-scope]');
  assert.ok(canvas._ctx.fillRects().length >= 16);
  assert.equal(controller.getState().time, 0);
  // Interactions still work without animation
  controller.triggerNote(1);
  assert.equal(controller.getState().pulses, 1);
  controller.destroy();
  assert.equal(container.children.length, 0);
});

test('destroy removes DOM, listeners and allows clean remounting', () => {
  const scheduler = makeRafScheduler();
  const env = setupEnv({ autoStart: true }, { scheduler });
  const { container, controller, doc } = env;
  const root = container.querySelector('[data-msl-root]');
  const pill = container.querySelector('.msl-preset-pill');
  const audioBtn = container.querySelector('[data-msl-action="audio"]');
  assert.equal(pill.listenerCount('click'), 1);
  assert.equal(audioBtn.listenerCount('click'), 1);
  assert.equal(doc.listenerCount('visibilitychange'), 1);

  // Calling public methods after destroy is safe and returns null
  assert.equal(controller.destroy(), true);
  assert.equal(root.parentNode, null);
  assert.equal(container.children.length, 0);
  assert.equal(pill.listenerCount('click'), 0);
  assert.equal(audioBtn.listenerCount('click'), 0);
  assert.equal(doc.listenerCount('visibilitychange'), 0);
  assert.equal(scheduler.pendingCount, 0);
  assert.equal(controller.getState().destroyed, true);
  assert.equal(controller.selectPreset('Crimson Acid'), null);
  assert.equal(controller.setParam('cutoff', 500), null);
  assert.equal(controller.toggleCable('vco-vcf'), null);
  assert.equal(controller.triggerNote(1), null);

  // Remounting on the same container creates exactly one fresh root and one style
  const second = mountModularSynthLab(container, { autoStart: false, preset: 'Prism Arp' });
  assert.ok(second);
  assert.equal(container.children.length, 1);
  assert.equal(container.querySelectorAll('[data-msl-root]').length, 1);
  assert.equal(second.getState().presetId, 'prism_arp');
  assert.equal(doc.head.querySelectorAll(`#${SYNTH_STYLE_ID}`).length, 1, 'style not duplicated');

  // Mounting again over an existing instance destroys the old root first
  const third = mountModularSynthLab(container, { autoStart: false });
  assert.ok(third);
  assert.equal(container.children.length, 1);
  assert.equal(container.querySelectorAll('[data-msl-root]').length, 1);
  assert.equal(third.getState().presetId, 'obsidian_pad');
  third.destroy();
  assert.equal(container.children.length, 0);
});

test('mount works when the host canvas has no 2d context and honours options', () => {
  const env = setupEnv(
    {
      preset: 'Crimson Acid',
      params: { cutoff: 950, lfoRate: 3.3 },
      cables: { 'adsr-vco': false },
      time: 1.25,
      scopeWidth: 800,
      scopeHeight: 220,
    },
    { noContext: true },
  );
  const { container, controller } = env;
  const state = controller.getState();
  assert.equal(state.presetId, 'crimson_acid');
  assert.equal(state.params.cutoff, 950);
  assert.equal(state.params.lfoRate, 3.3);
  assert.equal(state.cables['adsr-vco'], false);
  assert.equal(state.time, 1.25);
  const canvas = container.querySelector('[data-msl-scope]');
  assert.equal(canvas._ctx, null);
  assert.equal(canvas.width, 800);
  assert.equal(canvas.height, 220);
  assert.equal(controller.getState().spectrum.length, 16);
  assert.equal(container.querySelector('[data-msl-cable="adsr-vco"]').classList.contains('is-off'), true);

  // Interactions and scope redraw never throw without a 2d context
  assert.doesNotThrow(() => {
    controller.setParam('cutoff', 2000);
    controller.selectPreset('Ambient Drone');
    controller.triggerNote(4);
    controller.toggleCable('adsr-vco');
  });
  assert.equal(controller.getState().spectrum.length, 16);
  controller.destroy();
});
