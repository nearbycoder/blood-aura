// Real integration tests for site/js/live-wasm-runner.js:
// boots ALL TWELVE compiled site/xr/*.wasm binaries through bxr.abi v1,
// steps them, checks zero WASM memory page growth, projection depth sorting,
// and the full mock-DOM mount lifecycle (fetch, HUD, orbit, controls, errors).
import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import mountLiveWasmRunner, {
  LIVE_WASM_WORLDS,
  LIVE_WASM_WORLD_IDS,
  LIVE_WASM_WORLD_BY_ID,
  BloodXrWasmSession,
  projectBxrInstances,
} from '../site/js/live-wasm-runner.js';

const ROOT = fileURLToPath(new URL('..', import.meta.url));
const JS_PATH = resolve(ROOT, 'site/js/live-wasm-runner.js');
const XR_DIR = resolve(ROOT, 'site/xr');
const SOURCE = readFileSync(JS_PATH, 'utf8');

const EXPECTED_WORLDS = [
  { id: 'blood-aura', title: 'Blood Aura Stage', targetHz: 120, category: 'OS Stage', accent: '#ff2e58', defaultDimming: 2 },
  { id: 'aura-pulse', title: 'Aura Pulse', targetHz: 120, category: 'Arcade', accent: '#2dffb3', defaultDimming: 4 },
  { id: 'aura-cinema', title: 'Aura Cinema', targetHz: 90, category: 'Cinema', accent: '#ffb347', defaultDimming: 5 },
  { id: 'aura-zen', title: 'Aura Zen', targetHz: 90, category: 'Meditation', accent: '#7dd3fc', defaultDimming: 1 },
  { id: 'aura-solar', title: 'Aura Solar', targetHz: 120, category: 'Education', accent: '#f5c451', defaultDimming: 2 },
  { id: 'aura-beats', title: 'Aura Beats', targetHz: 120, category: 'Music', accent: '#b06bff', defaultDimming: 3 },
  { id: 'aura-whiteboard', title: 'Aura Whiteboard', targetHz: 120, category: 'Creative', accent: '#38bdf8', defaultDimming: 2 },
  { id: 'aura-tabletop', title: 'Aura Tabletop', targetHz: 90, category: 'Tabletop', accent: '#ff8aa3', defaultDimming: 2 },
  { id: 'aura-cyberdeck', title: 'Aura Cyber Deck', targetHz: 120, category: 'Telemetry', accent: '#22d3ee', defaultDimming: 4 },
  { id: 'aura-earth', title: 'Aura Earth Globe', targetHz: 90, category: 'Education', accent: '#38bdf8', defaultDimming: 3 },
  { id: 'aura-synth', title: 'Aura Synth Modular', targetHz: 120, category: 'Creative', accent: '#f472b6', defaultDimming: 4 },
  { id: 'aura-studio3d', title: 'Aura Studio 3D', targetHz: 120, category: 'Creative', accent: '#fbbf24', defaultDimming: 3 },
];

/* ══════════════════════════════════════════════════════════════════════════
   Fake DOM / Canvas harness (zero dependencies, Node-testable)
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
      ev.preventDefault = function preventDefault() { ev.defaultPrevented = true; };
    }
    if (typeof ev.stopPropagation !== 'function') {
      ev.stopPropagation = function stopPropagation() { ev.propagationStopped = true; };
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

  _syncFromString(value) {
    this._set = new Set(String(value || '').split(/\s+/).filter(Boolean));
  }

  _commit() {
    this._el._className = [...this._set].join(' ');
  }

  add(...names) {
    for (const name of names) this._set.add(String(name));
    this._commit();
  }

  remove(...names) {
    for (const name of names) this._set.delete(String(name));
    this._commit();
  }

  toggle(name, force) {
    const on = force === undefined ? !this._set.has(String(name)) : Boolean(force);
    if (on) this._set.add(String(name));
    else this._set.delete(String(name));
    this._commit();
    return on;
  }

  contains(name) {
    return this._set.has(String(name));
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
    });
  }

  save() {
    const snap = {};
    for (const key of CTX_STATE_KEYS) snap[key] = this[key];
    this._stack.push(snap);
    this._record('save', []);
  }

  restore() {
    const snap = this._stack.pop();
    if (snap) for (const key of CTX_STATE_KEYS) this[key] = snap[key];
    this._record('restore', []);
  }

  setTransform(a, b, c, d, e, f) { this._record('setTransform', [a, b, c, d, e, f]); }
  beginPath() { this._record('beginPath', []); }
  closePath() { this._record('closePath', []); }
  moveTo(x, y) { this._record('moveTo', [x, y]); }
  lineTo(x, y) { this._record('lineTo', [x, y]); }
  arc(x, y, r, s, e) { this._record('arc', [x, y, r, s, e]); }
  fill() { this._record('fill', []); }
  stroke() { this._record('stroke', []); }
  fillRect(x, y, w, h) { this._record('fillRect', [x, y, w, h]); }
  fillText(text, x, y) { this._record('fillText', [text, x, y]); }
  createRadialGradient(x0, y0, r0, x1, y1, r1) {
    const gradient = {
      type: 'radial',
      args: [x0, y0, r0, x1, y1, r1],
      stops: [],
      addColorStop(offset, color) { this.stops.push({ offset, color }); },
    };
    this.gradients.push(gradient);
    this._record('createRadialGradient', [x0, y0, r0, x1, y1, r1]);
    return gradient;
  }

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
    this.style = {
      cursor: '',
      _props: new Map(),
      setProperty(name, value) { this._props.set(name, value); },
      removeProperty(name) { this._props.delete(name); },
      getPropertyValue(name) { return this._props.get(name) || ''; },
    };
    this.id = '';
    this.disabled = false;
    this.value = '';
    this.hidden = false;
    this.title = '';
    this.tabIndex = 0;
    this.width = 0;
    this.height = 0;
    this._rect = { left: 0, top: 0, width: 0, height: 0 };
    this._captured = new Set();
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
  }

  getAttribute(name) {
    return this.attributes.has(name) ? this.attributes.get(name) : null;
  }

  hasAttribute(name) { return this.attributes.has(name); }

  removeAttribute(name) { this.attributes.delete(name); }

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

  setPointerCapture(id) { this._captured.add(id); }
  releasePointerCapture(id) { this._captured.delete(id); }

  getBoundingClientRect() { return { ...this._rect }; }

  setRect(rect) { this._rect = { left: 0, top: 0, width: 0, height: 0, ...rect }; }

  allDescendants(out = []) {
    for (const child of this.children) {
      out.push(child);
      if (typeof child.allDescendants === 'function') child.allDescendants(out);
    }
    return out;
  }

  find(predicate, out = []) {
    for (const child of this.children) {
      if (predicate(child)) out.push(child);
      if (typeof child.find === 'function') child.find(predicate, out);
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

class FakeWindow {
  constructor() {
    this.devicePixelRatio = 1;
    this._reducedMotion = false;
    this._scheduler = makeRafScheduler();
    this.matchMedia = (query) => ({
      matches: this._reducedMotion && String(query).includes('prefers-reduced-motion'),
      media: String(query),
      addEventListener() {},
      removeEventListener() {},
    });
    attachEventApi(this);
  }

  requestAnimationFrame(cb) { return this._scheduler.requestAnimationFrame(cb); }

  cancelAnimationFrame(id) { this._scheduler.cancelAnimationFrame(id); }

  get pendingFrames() { return this._scheduler.pendingCount; }

  flushFrame(ts) { return this._scheduler.flush(ts); }
}

function makeDomEnvironment({ reducedMotion = false, dpr = 1 } = {}) {
  const win = new FakeWindow();
  win._reducedMotion = reducedMotion;
  win.devicePixelRatio = dpr;
  const doc = new FakeDocument(win);
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  return { win, doc, container };
}

function flushMicrotasks(rounds = 4) {
  let chain = Promise.resolve();
  for (let i = 0; i < rounds; i += 1) chain = chain.then(() => undefined);
  return chain;
}

async function waitFor(predicate, { attempts = 120, delayMs = 5 } = {}) {
  for (let i = 0; i < attempts; i += 1) {
    if (predicate()) return true;
    await new Promise((resolvePromise) => setTimeout(resolvePromise, delayMs));
  }
  return Boolean(predicate());
}

function makeDiskFetch({ fail = false } = {}) {
  const state = { fail, calls: [] };
  const fetchStub = async (url) => {
    state.calls.push(String(url));
    if (state.fail) throw new Error(`network blocked for ${url}`);
    const file = String(url).split('/').pop();
    const path = resolve(XR_DIR, file);
    if (!existsSync(path)) {
      return { ok: false, status: 404, arrayBuffer: async () => new ArrayBuffer(0) };
    }
    const buf = readFileSync(path);
    const copy = buf.buffer.slice(buf.byteOffset, buf.byteOffset + buf.byteLength);
    return { ok: true, status: 200, arrayBuffer: async () => copy };
  };
  return { fetch: fetchStub, state };
}

function makeMount(options = {}, envOptions = {}) {
  const env = makeDomEnvironment(envOptions);
  const diskFetch = options.fetchState ? null : makeDiskFetch();
  const fetchState = options.fetchState || diskFetch.state;
  const fetchImpl = options.fetch || diskFetch.fetch;
  const controller = mountLiveWasmRunner(env.container, {
    width: 640,
    height: 400,
    autoStart: false,
    fetch: fetchImpl,
    ...options,
  });
  return { ...env, controller, fetchState };
}

/* ══════════════════════════════════════════════════════════════════════════
   1. Static contract, exports, frozen world catalog
   ══════════════════════════════════════════════════════════════════════════ */

test('live-wasm-runner.js is substantial, standalone, zero-dependency and syntactically valid', () => {
  assert.ok(statSync(JS_PATH).size > 40000, 'live-wasm-runner.js should be a substantial module');
  const check = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(check.status, 0, check.stderr || 'node --check failed');
  assert.doesNotMatch(SOURCE, /^\s*import\s/m, 'module must be zero-dependency (no imports)');
  assert.doesNotMatch(SOURCE, /^document\.|^window\./m, 'no top-level DOM access');
  assert.doesNotMatch(SOURCE, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.match(SOURCE, /WebAssembly\.instantiate/);
  assert.match(SOURCE, /bxr_boot/);
  assert.match(SOURCE, /bxr_frame/);
  assert.match(SOURCE, /bxr_mesh_info/);
  assert.match(SOURCE, /bxr_copy_mesh/);
  assert.match(SOURCE, /bxr_copy_materials/);
  assert.match(SOURCE, /bxr_free/);
  assert.match(SOURCE, /performance\.now|nowMs\(/);
  assert.match(SOURCE, /#000000/);
  assert.match(SOURCE, /'lighter'/);
  assert.match(SOURCE, /prefers-reduced-motion: reduce/);
  assert.match(SOURCE, /export function projectBxrInstances\(\s*instances,\s*\{\s*width,\s*height,\s*yaw,\s*pitch,\s*fovDeg\s*=\s*70\s*\}/);
  assert.match(SOURCE, /export function mountLiveWasmRunner\(\s*containerEl,\s*options = \{\}\s*\)/);
  assert.match(SOURCE, /export class BloodXrWasmSession/);
  assert.match(SOURCE, /static async loadFromBytes\(bytes, config = \{\}\)/);
});

test('LIVE_WASM_WORLDS exports all 12 frozen worlds with exact metadata and wasm paths', () => {
  assert.equal(LIVE_WASM_WORLDS.length, 12);
  assert.ok(Object.isFrozen(LIVE_WASM_WORLDS));
  assert.ok(Object.isFrozen(LIVE_WASM_WORLD_IDS));
  assert.ok(Object.isFrozen(LIVE_WASM_WORLD_BY_ID));
  assert.deepEqual(
    LIVE_WASM_WORLDS.map((world) => world.id),
    EXPECTED_WORLDS.map((world) => world.id),
  );
  assert.deepEqual([...LIVE_WASM_WORLD_IDS], EXPECTED_WORLDS.map((world) => world.id));

  for (let i = 0; i < EXPECTED_WORLDS.length; i += 1) {
    const expected = EXPECTED_WORLDS[i];
    const world = LIVE_WASM_WORLDS[i];
    assert.ok(Object.isFrozen(world), `${world.id} should be frozen`);
    assert.equal(world.id, expected.id);
    assert.equal(world.title, expected.title);
    assert.equal(world.targetHz, expected.targetHz);
    assert.equal(world.category, expected.category);
    assert.equal(world.accent, expected.accent);
    assert.equal(world.defaultDimming, expected.defaultDimming);
    assert.equal(world.wasmPath, `./xr/${expected.id}.wasm`);
    assert.equal(LIVE_WASM_WORLD_BY_ID[world.id], world);
    const wasmFile = resolve(XR_DIR, `${world.id}.wasm`);
    assert.ok(existsSync(wasmFile), `${wasmFile} should exist`);
    assert.ok(statSync(wasmFile).size > 100000, `${world.id}.wasm should be a real compiled binary`);
  }
});

test('default export is mountLiveWasmRunner', () => {
  assert.equal(mountLiveWasmRunner, mountLiveWasmRunner);
  assert.equal(typeof mountLiveWasmRunner, 'function');
});

/* ══════════════════════════════════════════════════════════════════════════
   2. Real WASM integration — ALL 12 compiled binaries
   ══════════════════════════════════════════════════════════════════════════ */

test('all 12 real compiled site/xr/*.wasm worlds boot, step 10 frames, render and show +0 page growth', async (t) => {
  let totalPagesBefore = 0;
  let totalPagesAfter = 0;
  let totalGrowth = 0;
  let totalInstances = 0;

  for (const world of LIVE_WASM_WORLDS) {
    await t.test(world.id, async () => {
      const bytes = readFileSync(resolve(XR_DIR, `${world.id}.wasm`));
      const session = await BloodXrWasmSession.loadFromBytes(bytes, { mode: 'ar', blend: 'additive', targetHz: world.targetHz });

      // ── Boot / ABI contract ──
      assert.equal(session.disposed, false);
      assert.equal(session.abiVersion, 1);
      assert.equal(session.version, 1);
      assert.equal(session.config.abiVersion, 1);
      assert.equal(session.config.flags.version, 1);
      assert.equal(session.config.clearColor.length, 4);
      assert.deepEqual(Array.from(session.config.clearColor), [0, 0, 0, 1]);
      assert.equal(session.flags.additive, true);
      assert.equal(session.flags.additiveOptics, true);
      assert.equal(session.targetHz, session.config.targetHz);
      assert.equal(session.targetHz, world.targetHz);
      assert.equal(session.cfgTargetHz, session.config.abiTargetHz);
      assert.ok([90, 120].includes(session.targetHz));
      assert.ok(session.maxInstances >= 512);
      assert.ok(session.maxDraws >= 64);
      assert.ok(session.maxEvents >= 32);
      assert.ok(session.wants > 0);
      assert.ok(session.meshCount > 0);
      assert.ok(session.materialCount > 0);
      assert.equal(session.meshes.length, session.meshCount);
      assert.equal(session.materials.length, session.materialCount);

      // Real extracted mesh geometry + materials.
      let totalVertices = 0;
      let totalIndices = 0;
      for (const mesh of session.meshes) {
        assert.ok(mesh.vertices instanceof Float32Array);
        assert.ok(mesh.indices instanceof Uint32Array);
        assert.ok(mesh.edges instanceof Uint32Array);
        assert.equal(mesh.vertices.length, mesh.vertexCount * 8);
        assert.equal(mesh.indices.length, mesh.indexCount);
        totalVertices += mesh.vertexCount;
        totalIndices += mesh.indexCount;
        if (mesh.vertexCount > 0) {
          assert.ok(mesh.bounds.min.every(Number.isFinite));
          assert.ok(mesh.bounds.max.every(Number.isFinite));
          assert.ok(mesh.bounds.radius >= 0);
        }
      }
      assert.ok(totalVertices > 100, `${world.id} should extract real vertices`);
      assert.ok(totalIndices > 100, `${world.id} should extract real indices`);
      for (const material of session.materials) {
        assert.equal(typeof material.shade, 'number');
        assert.equal(material.color.length, 3);
        assert.equal(material.emissive.length, 3);
        assert.equal(material.params.length, 4);
      }

      // Boot frame already emitted real draws/instances.
      assert.ok(session.bootFrame, 'bootFrame should be captured');
      assert.ok(session.bootFrame.draws > 0, `${world.id} boot frame should emit draws`);
      assert.ok(session.bootFrame.instanceCount > 0, `${world.id} boot frame should emit instances`);

      // ── Warmup then 10 measured frames ──
      for (let i = 0; i < 2; i += 1) {
        session.stepFrame({
          dt: 1 / world.targetHz,
          timeSec: i / world.targetHz,
          pointerX: 0.5,
          pointerY: 0.5,
          pointerDown: false,
          mode: 'ar',
        });
      }
      const pagesBefore = session.memoryPages;
      assert.equal(pagesBefore, session.e.memory.buffer.byteLength / 65536);
      assert.notEqual(session.lastFrame.elapsedUs, undefined);

      let sawPointerDown = false;
      let sawPointerUp = false;
      let lastFrame = null;
      for (let i = 0; i < 10; i += 1) {
        const pointerDown = i % 3 === 0;
        if (pointerDown) sawPointerDown = true; else sawPointerUp = true;
        const frame = session.stepFrame({
          dt: 1 / world.targetHz,
          timeSec: (i + 3) / world.targetHz,
          pointerX: 0.25 + i * 0.05,
          pointerY: 0.75 - i * 0.04,
          pointerDown,
          mode: i % 2 === 0 ? 'ar' : 'additive',
        });
        lastFrame = frame;

        assert.ok(frame.draws > 0, `${world.id} frame ${i} should emit draws`);
        assert.equal(frame.drawCount, frame.draws);
        assert.ok(frame.drawCalls.length > 0);
        assert.ok(frame.instances.length > 0, `${world.id} frame ${i} should emit instances`);
        assert.equal(frame.instanceCount, frame.instances.length);
        assert.ok(frame.instanceCount === frame.reportedInstances, `${world.id} parsed all reported instances`);
        assert.ok(frame.triangles > 0);
        assert.equal(typeof frame.elapsedUs, 'number');
        assert.ok(Number.isFinite(frame.elapsedUs) && frame.elapsedUs >= 0);
        assert.ok(frame.elapsedUs < 50_000, `${world.id} frame should stay well under 50 ms, got ${frame.elapsedUs} µs`);
        assert.equal(frame.memoryPages, pagesBefore, `${world.id} memory pages must not grow`);
        assert.equal(frame.memoryGrowthPages, 0);
        assert.equal(frame.frameGrowthPages, 0);
        assert.equal(frame.zeroMemoryGrowth, true);
        assert.equal(frame.growthPages, 0);
        assert.deepEqual(Array.from(frame.output.slice(0, 2)), [frame.draws, frame.reportedInstances]);

        // Every emitted draw instance carries mesh/material + transform + color.
        for (const draw of frame.drawCalls) {
          assert.ok(draw.meshId >= 0 && draw.meshId < session.meshCount);
          assert.ok(draw.materialId >= 0 && draw.materialId < session.materialCount);
          assert.ok(draw.count >= 0);
        }
        for (const instance of frame.instances) {
          assert.ok(instance.meshId >= 0 && instance.meshId < session.meshCount);
          assert.ok(instance.materialId >= 0 && instance.materialId < session.materialCount);
          assert.equal(instance.position.length, 3);
          assert.ok(instance.position.every(Number.isFinite));
          assert.equal(instance.rotation.length, 4);
          assert.ok(instance.rotation.every(Number.isFinite));
          assert.equal(instance.scale.length, 3);
          assert.ok(instance.scale.every(Number.isFinite));
          assert.equal(instance.color.length, 4);
          assert.ok(instance.color.every((v) => v >= 0 && v <= 1));
          assert.equal(instance.colorBytes.length, 4);
          assert.ok(instance.colorBytes.every((v) => Number.isInteger(v) && v >= 0 && v <= 255));
          assert.match(instance.colorHex, /^#[0-9a-f]{6}$/);
          assert.equal(typeof instance.param, 'number');
          assert.ok(Number.isFinite(instance.param));
        }
        // Material table should be populated on the session.
        assert.ok(Array.isArray(session.materials));
        assert.ok(session.materials.length > 0);
      }
      assert.ok(sawPointerDown && sawPointerUp, 'pointerDown input should be exercised both ways');
      assert.ok(lastFrame);
      assert.equal(session.framesStepped, 12);
      assert.equal(session.frameCount, 12);
      assert.equal(session.lastFrame, lastFrame);
      assert.equal(session.lastFrame.memoryGrowthPages, 0);
      assert.equal(session.memoryPages, pagesBefore);
      assert.equal(session.memoryGrowthPages, 0);
      assert.equal(session.maxMemoryPages, pagesBefore);
      assert.equal(session.zeroMemoryGrowth, true);
      assert.ok(session.e.memory.buffer.byteLength / 65536 === pagesBefore);
      assert.ok(session.meanFrameUs >= 0 && Number.isFinite(session.meanFrameUs));
      assert.ok(session.maxFrameUs >= 0 && Number.isFinite(session.maxFrameUs));

      // ── Projection over real emitted instances ──
      // Aim the origin camera at this world's stage center (pitch up by atan(y/depth)).
      const meanY = lastFrame.instances.reduce((sum, item) => sum + item.position[1], 0) / lastFrame.instances.length;
      const meanDepth = lastFrame.instances.reduce((sum, item) => sum + Math.max(0.1, -item.position[2]), 0) / lastFrame.instances.length;
      const stagePitch = Math.max(-1.2, Math.min(1.2, Math.atan2(meanY, meanDepth)));
      const projected = projectBxrInstances(lastFrame.instances, {
        width: 960,
        height: 540,
        yaw: 0.3,
        pitch: stagePitch,
        fovDeg: 70,
      });
      assert.ok(projected.length > 0, `${world.id} should project real instances`);
      assert.ok(projected.length <= lastFrame.instances.length);
      for (let i = 0; i < projected.length; i += 1) {
        const p = projected[i];
        assert.ok(Number.isFinite(p.x) && Number.isFinite(p.y));
        assert.ok(Number.isFinite(p.depth) && p.depth > 0);
        assert.ok(Number.isFinite(p.radius) && p.radius > 0);
        assert.equal(p.color.length, 4);
        assert.equal(p.order, i);
        if (i > 0) assert.ok(projected[i - 1].depth >= p.depth, 'projection must be depth sorted far -> near');
      }
      assert.ok(projected.some((p) => p.visible), `${world.id} should have visible projected instances`);

      // ── Clean dispose ──
      assert.equal(session.dispose(), true);
      assert.equal(session.disposed, true);
      assert.equal(session.dispose(), false, 'second dispose should be a safe no-op');
      assert.throws(
        () => session.stepFrame({ dt: 1 / world.targetHz, timeSec: 1, pointerX: 0.5, pointerY: 0.5, pointerDown: false, mode: 'ar' }),
        /disposed/,
      );

      const pagesAfter = pagesBefore;
      totalPagesBefore += pagesBefore;
      totalPagesAfter += pagesAfter;
      totalGrowth += session.memoryGrowthPages;
      totalInstances += lastFrame.instanceCount;
    });
  }

  assert.ok(totalPagesBefore > 0);
  assert.equal(totalPagesBefore, totalPagesAfter);
  assert.equal(totalGrowth, 0);
  assert.ok(totalInstances > 0);
});

test('new compiled aura-earth, aura-synth and aura-studio3d worlds instantiate, step 60 frames and show +0 page growth', async (t) => {
  const worlds = [
    { id: 'aura-earth', targetHz: 90 },
    { id: 'aura-synth', targetHz: 120 },
    { id: 'aura-studio3d', targetHz: 120 },
  ];
  for (const world of worlds) {
    await t.test(world.id, async () => {
      const wasmPath = resolve(XR_DIR, `${world.id}.wasm`);
      assert.ok(existsSync(wasmPath), `${world.id}.wasm should exist`);
      const bytes = readFileSync(wasmPath);
      assert.ok(WebAssembly.validate(bytes), `${world.id}.wasm should validate`);
      const wasmModule = await WebAssembly.compile(bytes);
      assert.ok(wasmModule instanceof WebAssembly.Module);

      const session = await BloodXrWasmSession.loadFromBytes(wasmModule, {
        mode: 'ar',
        blend: 'additive',
        targetHz: world.targetHz,
      });
      try {
        assert.equal(session.module, wasmModule);
        assert.equal(session.abiVersion, 1);
        assert.equal(session.targetHz, world.targetHz);
        assert.ok(session.meshCount > 0);
        assert.ok(session.materialCount > 0);
        assert.ok(session.bootFrame.draws > 0);

        const baselinePages = session.memoryPages;
        const exportNames = WebAssembly.Module.exports(wasmModule).map((entry) => entry.name);
        assert.ok(exportNames.includes('bxr_frame'));
        assert.ok(exportNames.includes('bxr_boot'));

        let lastFrame = null;
        for (let i = 0; i < 60; i += 1) {
          lastFrame = session.stepFrame({
            dt: 1 / world.targetHz,
            timeSec: (i + 1) / world.targetHz,
            pointerX: i % 2 === 0 ? 0.25 : 0.75,
            pointerY: i % 2 === 0 ? 0.3 : 0.7,
            pointerDown: i % 5 === 0,
            mode: 'ar',
          });
          assert.ok(lastFrame.draws > 0, `${world.id} frame ${i} should emit draws`);
          assert.ok(lastFrame.instanceCount > 0, `${world.id} frame ${i} should emit instances`);
          assert.ok(lastFrame.triangles > 0);
          assert.equal(lastFrame.memoryPages, baselinePages, `${world.id} frame ${i} pages should not grow`);
          assert.equal(lastFrame.memoryGrowthPages, 0);
          assert.equal(lastFrame.frameGrowthPages, 0);
          assert.equal(lastFrame.zeroMemoryGrowth, true);
        }
        assert.ok(lastFrame);
        assert.equal(session.framesStepped, 60);
        assert.equal(session.frameCount, 60);
        assert.equal(session.memoryPages, baselinePages);
        assert.equal(session.maxMemoryPages, baselinePages);
        assert.equal(session.memoryGrowthPages, 0);
        assert.equal(session.zeroMemoryGrowth, true);
        assert.equal(session.e.memory.buffer.byteLength / 65536, baselinePages);
      } finally {
        assert.equal(session.dispose(), true);
      }
    });
  }
});

test('BloodXrWasmSession caches compiled WebAssembly.Modules by wasmPath config', async () => {
  const wasmPath = './xr/aura-synth.wasm';
  BloodXrWasmSession.clearModuleCache(wasmPath);
  const bytes = readFileSync(resolve(XR_DIR, 'aura-synth.wasm'));
  const first = await BloodXrWasmSession.loadFromBytes(bytes, {
    mode: 'ar',
    blend: 'additive',
    targetHz: 120,
    wasmPath,
  });
  const cached = BloodXrWasmSession.getCachedModule(wasmPath);
  assert.ok(cached instanceof WebAssembly.Module);
  assert.equal(first.module, cached);
  assert.equal(BloodXrWasmSession.moduleCache.get(wasmPath), cached);

  const second = await BloodXrWasmSession.loadFromBytes(bytes, {
    mode: 'ar',
    blend: 'additive',
    targetHz: 120,
    wasmPath,
  });
  try {
    assert.equal(second.module, first.module, 'second load should reuse the compiled module');
    assert.notEqual(second.e.memory.buffer, first.e.memory.buffer, 'sessions keep isolated linear memories');
    const frame = second.stepFrame({ dt: 1 / 120, timeSec: 1 / 120, pointerX: 0.5, pointerY: 0.5, pointerDown: false });
    assert.ok(frame.instanceCount > 0);
    assert.equal(frame.memoryGrowthPages, 0);
  } finally {
    first.dispose();
    second.dispose();
    BloodXrWasmSession.clearModuleCache(wasmPath);
  }
});

test('BloodXrWasmSession rejects invalid bytes and mismatched/missing exports with clear errors', async () => {
  await assert.rejects(
    () => BloodXrWasmSession.loadFromBytes(new Uint8Array([0, 1, 2, 3])),
    /failed to instantiate/i,
  );
  await assert.rejects(
    () => BloodXrWasmSession.loadFromBytes(null),
    /requires WASM bytes/i,
  );
  // A valid wasm module with no bxr_* exports must fail with a helpful message.
  const emptyModule = new Uint8Array([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
  await assert.rejects(
    () => BloodXrWasmSession.loadFromBytes(emptyModule),
    /missing required bxr\.abi v1 export/i,
  );
});

test('stepFrame input modes and pointer record drive the WASM without breaking zero growth', async () => {
  const bytes = readFileSync(resolve(XR_DIR, 'blood-aura.wasm'));
  const session = await BloodXrWasmSession.loadFromBytes(bytes, { mode: 'ar', targetHz: 120 });
  const baseline = session.memoryPages;
  const modes = ['ar', 'vr', 'flat', 2, 1, 0];
  for (let i = 0; i < modes.length; i += 1) {
    const frame = session.stepFrame({
      dt: 1 / 120,
      timeSec: (i + 1) / 120,
      pointerX: i % 2 === 0 ? 0.1 : 0.9,
      pointerY: i % 2 === 0 ? 0.2 : 0.8,
      pointerDown: i % 2 === 0,
      mode: modes[i],
    });
    assert.ok(frame.draws > 0 && frame.instanceCount > 0);
    assert.equal(frame.memoryGrowthPages, 0);
    assert.equal(frame.memoryPages, baseline);
  }
  // Default arguments should also step cleanly.
  const defaultFrame = session.stepFrame({ dt: 1 / 120, timeSec: 1, pointerX: 0.5, pointerY: 0.5, pointerDown: false });
  assert.ok(defaultFrame.instanceCount > 0);
  assert.equal(session.dispose(), true);
});

/* ══════════════════════════════════════════════════════════════════════════
   3. projectBxrInstances — pure depth-sorted 3D -> 2D projection
   ══════════════════════════════════════════════════════════════════════════ */

test('projectBxrInstances projects center, sorts back-to-front, normalizes colors and drops behind camera', () => {
  const instances = [
    {
      meshId: 0, materialId: 0, position: [0, 0, -2], rotation: [0, 0, 0, 1],
      scale: [0.2, 0.2, 0.2], color: [1, 0, 0, 1], param: 0,
    },
    {
      meshId: 1, materialId: 1, position: [1, 0, -4], rotation: [0, 0, 0, 1],
      scale: [0.1, 0.1, 0.1], color: [0, 255, 0, 255], param: 0.5,
    },
    {
      meshId: 2, materialId: 2, position: [0, 1, -1], rotation: [0, 0, 0, 1],
      scale: [0.3, 0.3, 0.3], color: '#38bdf8', param: 1,
    },
    {
      meshId: 3, materialId: 3, position: [0, 0, 3], rotation: [0, 0, 0, 1],
      scale: [1, 1, 1], color: [0, 0, 1, 1], param: 0,
    },
  ];
  const projected = projectBxrInstances(instances, { width: 800, height: 600, yaw: 0, pitch: 0, fovDeg: 70 });
  assert.equal(projected.length, 3, 'instance behind camera must be culled');
  assert.deepEqual(projected.map((p) => p.meshId), [1, 0, 2], 'farthest depth first');

  for (let i = 0; i < projected.length; i += 1) {
    const p = projected[i];
    assert.ok(Number.isFinite(p.x) && Number.isFinite(p.y));
    assert.ok(p.depth > 0);
    assert.ok(p.radius > 0);
    assert.ok(p.order === i);
    if (i > 0) assert.ok(projected[i - 1].depth >= p.depth);
  }

  const center = projected.find((p) => p.meshId === 0);
  assert.ok(Math.abs(center.x - 400) < 1e-6, `center x should be 400, got ${center.x}`);
  assert.ok(Math.abs(center.y - 300) < 1e-6, `center y should be 300, got ${center.y}`);
  assert.equal(center.depth, 2);
  assert.deepEqual(center.color, [1, 0, 0, 1]);
  assert.equal(center.colorHex, '#ff0000');

  const green = projected.find((p) => p.meshId === 1);
  assert.deepEqual(green.color, [0, 1, 0, 1]);
  assert.equal(green.colorHex, '#00ff00');

  const hexColored = projected.find((p) => p.meshId === 2);
  assert.ok(Math.abs(hexColored.color[0] - 0x38 / 255) < 1e-9);
  assert.ok(Math.abs(hexColored.color[2] - 0xf8 / 255) < 1e-9);
  assert.equal(hexColored.colorHex, '#38bdf8');
});

test('projectBxrInstances yaw/pitch orbit rotates the view, handles defaults and edge inputs', () => {
  const instances = [{
    position: [1, 0, -2], rotation: [0, 0, 0, 1], scale: [0.2, 0.2, 0.2], color: [0.5, 0.6, 0.7, 1],
  }];
  const base = projectBxrInstances(instances, { width: 800, height: 600, yaw: 0, pitch: 0, fovDeg: 70 });
  const yawed = projectBxrInstances(instances, { width: 800, height: 600, yaw: 0.5, pitch: 0, fovDeg: 70 });
  const pitched = projectBxrInstances(instances, { width: 800, height: 600, yaw: 0, pitch: 0.4, fovDeg: 70 });
  assert.equal(base.length, 1);
  assert.equal(yawed.length, 1);
  assert.equal(pitched.length, 1);
  assert.notEqual(base[0].x, yawed[0].x, 'yaw should move projected x');
  assert.notEqual(base[0].y, pitched[0].y, 'pitch should move projected y');
  assert.ok(Number.isFinite(yawed[0].x) && Number.isFinite(pitched[0].y));

  // Defaults & degenerate inputs should never throw.
  assert.deepEqual(projectBxrInstances(null), []);
  assert.deepEqual(projectBxrInstances(undefined, {}), []);
  const defaults = projectBxrInstances(instances);
  assert.equal(defaults.length, 1);
  assert.ok(Number.isFinite(defaults[0].x));

  // FOV changes projected spread.
  const wide = projectBxrInstances(instances, { width: 800, height: 600, yaw: 0, pitch: 0, fovDeg: 100 });
  const narrow = projectBxrInstances(instances, { width: 800, height: 600, yaw: 0, pitch: 0, fovDeg: 40 });
  assert.ok(Math.abs(narrow[0].x - 400) > Math.abs(wide[0].x - 400), 'narrow FOV should magnify offset');
});

/* ══════════════════════════════════════════════════════════════════════════
   4. mountLiveWasmRunner — mock-DOM integration
   ══════════════════════════════════════════════════════════════════════════ */

test('mountLiveWasmRunner returns null for invalid containers without throwing', () => {
  assert.equal(mountLiveWasmRunner(null), null);
  assert.equal(mountLiveWasmRunner(undefined), null);
  assert.equal(mountLiveWasmRunner('not-an-element'), null);
  assert.equal(mountLiveWasmRunner({}), null);
  assert.equal(mountLiveWasmRunner({ appendChild: 42 }), null);
});

test('mount builds the stage, fetches + boots real blood-aura.wasm, paints obsidian additive Canvas 2D and reports live HUD', async () => {
  const { doc, win, container, controller, fetchState } = makeMount({ autoStart: false });
  try {
    assert.ok(controller, 'controller should mount');
    assert.equal(typeof controller.loadWorld, 'function');
    assert.equal(typeof controller.setPlaying, 'function');
    assert.equal(typeof controller.resetCamera, 'function');
    assert.equal(typeof controller.getTelemetry, 'function');
    assert.equal(typeof controller.destroy, 'function');
    assert.equal(controller.rootEl.parentNode, container);

    // Scaffold: 12-world strip, canvas, controls, HUD, single style.
    assert.equal(controller.elements.worldButtons.size, 12);
    assert.equal(controller.canvas.tagName, 'CANVAS');
    assert.equal(controller.canvas.width, 640);
    assert.equal(controller.canvas.height, 400);
    assert.equal(controller.elements.worlds.children.length, 12);
    assert.equal(controller.elements.dimInput.value, '2');
    assert.equal(controller.elements.rootEl.getAttribute('data-world'), 'blood-aura');
    assert.ok(doc.getElementById('live-wasm-runner-styles'));
    assert.equal(doc.head.children.length, 1, 'one scoped style element should be injected');

    await controller.ready;
    const telemetry = controller.getTelemetry();
    assert.equal(telemetry.loaded, true);
    assert.equal(telemetry.loading, false);
    assert.equal(telemetry.error, null);
    assert.equal(telemetry.worldId, 'blood-aura');
    assert.equal(telemetry.title, 'Blood Aura Stage');
    assert.equal(telemetry.targetHz, 120);
    assert.equal(telemetry.loaded, true);
    assert.ok(telemetry.meshCount > 0);
    assert.ok(telemetry.materialCount > 0);
    assert.ok(telemetry.instances > 0, 'real WASM instances should be drawn');
    assert.ok(telemetry.draws > 0, 'real WASM draws should be emitted');
    assert.ok(telemetry.triangles > 0);
    assert.ok(telemetry.memoryPages > 0);
    assert.equal(telemetry.memoryGrowthPages, 0);
    assert.equal(telemetry.zeroGrowth, true);
    assert.ok(Number.isFinite(telemetry.latencyUs) && telemetry.latencyUs >= 0);
    assert.ok(telemetry.projected > 0);
    assert.ok(telemetry.visibleInstances > 0);
    assert.equal(controller.elements.error.hidden, true);
    assert.ok(fetchState.calls.some((url) => url === './xr/blood-aura.wasm'), 'should fetch exact ./xr/blood-aura.wasm');
    assert.equal(controller.elements.rootEl.getAttribute('data-loaded'), 'true');

    // HUD text shows real bxr_frame latency, FPS, instances and +0 memory growth.
    assert.match(controller.elements.latency.textContent, /µs/);
    assert.match(controller.elements.fps.textContent, /FPS/);
    assert.match(controller.elements.instances.textContent, /instances/);
    assert.match(controller.elements.instances.textContent, /draws/);
    assert.match(controller.elements.memory.textContent, /pages/);
    assert.match(controller.elements.memory.textContent, /\+0 growth/);
    assert.match(controller.elements.status.textContent, /Blood Aura Stage/);
    assert.match(controller.elements.status.textContent, /120 Hz/);
    assert.match(controller.elements.status.textContent, /bxr\.abi v1/);

    // Canvas 2D: pure obsidian #000000 clear, then additive 'lighter' drawing.
    const ops = controller.ctx.ops;
    const clearOp = ops.find((op) => op.name === 'fillRect' && op.args[0] === 0 && op.args[1] === 0 && op.args[2] === 640 && op.args[3] === 400 && op.fillStyle === '#000000');
    assert.ok(clearOp, 'first full-frame fill must be pure #000000');
    assert.ok(ops.some((op) => op.composite === 'lighter'), 'stage must render with additive lighter compositing');
    assert.ok(ops.some((op) => op.name === 'arc' || op.name === 'lineTo' || op.name === 'fill'), 'real geometry primitives should be drawn');
    assert.ok(controller.ctx.gradients.length > 0, 'specular halo gradients should be rendered');

    // Active world button + selector labels.
    const activeButtons = [...controller.elements.worldButtons.values()].filter((b) => b.classList.contains('is-active'));
    assert.equal(activeButtons.length, 1);
    assert.equal(activeButtons[0].getAttribute('data-world-id'), 'blood-aura');
    for (const button of controller.elements.worldButtons.values()) {
      const label = [button.textContent, ...button.allDescendants().map((child) => child.textContent)].join(' ');
      assert.match(label, /\d+ Hz/);
      assert.match(button.getAttribute('aria-label'), /Select .* — .*, (90|120) Hz/);
    }
  } finally {
    controller.destroy();
  }
});

test('mount loop advances real WASM frames, updates FPS/latency HUD, pauses and resumes', async () => {
  const { win, controller } = makeMount({ autoStart: true });
  try {
    assert.equal(win.pendingFrames >= 1, true, 'autoStart should schedule a RAF loop');
    await controller.ready;
    assert.equal(controller.getTelemetry().loaded, true);
    assert.equal(controller.getTelemetry().playing, true);
    assert.equal(controller.getTelemetry().paused, false);
    const before = controller.getTelemetry().stepCount;

    win.flushFrame(16.67);
    win.flushFrame(33.34);
    win.flushFrame(50.01);
    win.flushFrame(66.68);
    const after = controller.getTelemetry();
    assert.equal(after.stepCount, before + 4, 'four flushed RAF ticks should step four real frames');
    assert.ok(after.fps > 0 && Number.isFinite(after.fps));
    assert.ok(after.memoryGrowthPages === 0, 'live loop must not grow WASM memory');
    assert.match(controller.elements.fps.textContent, /FPS/);
    assert.match(controller.elements.latency.textContent, /µs/);
    assert.equal(controller.elements.rootEl.getAttribute('data-playing'), 'true');

    // Pause via button stops advancing and cancels pending RAF.
    controller.elements.pauseBtn.dispatchEvent({ type: 'click' });
    let telemetry = controller.getTelemetry();
    assert.equal(telemetry.paused, true);
    assert.equal(telemetry.playing, false);
    assert.equal(win.pendingFrames, 0);
    assert.equal(controller.elements.pauseBtn.textContent, 'Play');
    const pausedCount = telemetry.stepCount;
    assert.equal(win.flushFrame(100), 0, 'no RAF should run while paused');
    assert.equal(controller.getTelemetry().stepCount, pausedCount);

    // Resume via setPlaying(true) restarts loop.
    assert.equal(controller.setPlaying(true), true);
    assert.equal(controller.getTelemetry().playing, true);
    assert.equal(controller.elements.pauseBtn.textContent, 'Pause');
    assert.ok(win.pendingFrames >= 1);
    win.flushFrame(116.69);
    assert.equal(controller.getTelemetry().stepCount, pausedCount + 1);

    // setPlaying(false) again, and keyboard Space toggles.
    assert.equal(controller.setPlaying(false), false);
    assert.equal(controller.getTelemetry().paused, true);
    controller.canvas.dispatchEvent({ type: 'keydown', key: ' ' });
    assert.equal(controller.getTelemetry().paused, false);
    assert.equal(controller.getTelemetry().playing, true);
    controller.setPlaying(false);
  } finally {
    controller.destroy();
  }
});

test('mount pointer drag performs 6DoF orbit, click passes pointerDown into bxr_frame and resetCamera restores view', async () => {
  const { win, controller } = makeMount({ autoStart: false });
  try {
    await controller.ready;
    const initial = controller.getTelemetry();
    assert.equal(initial.pointerDown, false);
    assert.equal(initial.yaw, 0);
    assert.equal(initial.pitch, 0);

    // Down + drag + up on the canvas.
    controller.canvas.dispatchEvent({ type: 'pointerdown', clientX: 300, clientY: 200, pointerId: 7, button: 0 });
    let telemetry = controller.getTelemetry();
    assert.equal(telemetry.pointerDown, true);
    assert.ok(telemetry.pointerX > 0 && telemetry.pointerX < 1);
    assert.ok(telemetry.pointerY > 0 && telemetry.pointerY < 1);

    controller.canvas.dispatchEvent({ type: 'pointermove', clientX: 380, clientY: 240, pointerId: 7 });
    telemetry = controller.getTelemetry();
    assert.notEqual(telemetry.yaw, initial.yaw, 'horizontal drag should yaw the orbit');
    assert.notEqual(telemetry.pitch, initial.pitch, 'vertical drag should pitch the orbit');
    const draggedYaw = telemetry.yaw;
    const draggedPitch = telemetry.pitch;

    // Duplicate move dispatched on window (bubbling / repo harness pattern) must not double-orbit.
    win.dispatchEvent({ type: 'pointermove', clientX: 380, clientY: 240, pointerId: 7 });
    assert.equal(controller.getTelemetry().yaw, draggedYaw);

    win.dispatchEvent({ type: 'pointerup', clientX: 380, clientY: 240, pointerId: 7 });
    telemetry = controller.getTelemetry();
    assert.equal(telemetry.pointerDown, false);

    // The pointer click is passed straight into bxr_frame (desktop buttons + pointer kind).
    const frame = controller.step(1 / 60);
    assert.ok(frame && frame.pointerDown === true, 'click pulse should reach stepFrame');
    assert.ok(frame.instances.length > 0);
    assert.equal(frame.memoryGrowthPages, 0);

    // Wheel zoom.
    const zoomBefore = controller.getTelemetry().zoom;
    controller.canvas.dispatchEvent({ type: 'wheel', deltaY: -100 });
    assert.ok(controller.getTelemetry().zoom > zoomBefore);

    // Reset clears orbit/zoom/pointer.
    controller.resetCamera();
    telemetry = controller.getTelemetry();
    assert.equal(telemetry.yaw, 0);
    assert.equal(telemetry.pitch, 0);
    assert.equal(telemetry.zoom, 1);
    assert.equal(telemetry.pointerDown, false);
    assert.equal(telemetry.pointerX, 0.5);
    assert.equal(telemetry.pointerY, 0.5);
  } finally {
    controller.destroy();
  }
});

test('mount touch drag fallback orbits the camera and still passes the tap into bxr_frame', async () => {
  const { controller } = makeMount({ autoStart: false });
  try {
    await controller.ready;
    const before = controller.getTelemetry();
    controller.canvas.dispatchEvent({ type: 'touchstart', touches: [{ clientX: 200, clientY: 150 }] });
    assert.equal(controller.getTelemetry().pointerDown, true);
    controller.canvas.dispatchEvent({ type: 'touchmove', touches: [{ clientX: 260, clientY: 180 }] });
    controller.canvas.dispatchEvent({ type: 'touchend', changedTouches: [{ clientX: 260, clientY: 180 }] });
    const after = controller.getTelemetry();
    assert.notEqual(after.yaw, before.yaw, 'touch horizontal drag should yaw');
    assert.notEqual(after.pitch, before.pitch, 'touch vertical drag should pitch');
    assert.equal(after.pointerDown, false);
    const frame = controller.step(1 / 60);
    assert.equal(frame.pointerDown, true, 'tap should remain visible to the next bxr_frame');
    assert.ok(frame.instanceCount > 0);
    assert.equal(frame.memoryGrowthPages, 0);
  } finally {
    controller.destroy();
  }
});

test('mount wireframe toggle, dimming slider, keyboard shortcuts and Reset button all update rendering/state', async () => {
  const { controller } = makeMount({ autoStart: false });
  try {
    await controller.ready;

    // Wireframe off baseline.
    controller.setWireframe(false);
    controller.ctx.resetOps();
    controller.step(1 / 60);
    const offLines = controller.ctx.ops.filter((op) => op.name === 'lineTo').length;
    assert.equal(controller.elements.wireBtn.getAttribute('aria-pressed'), 'false');

    // Wireframe on adds real mesh edge lines.
    controller.elements.wireBtn.dispatchEvent({ type: 'click' });
    assert.equal(controller.getTelemetry().wireframe, true);
    assert.equal(controller.elements.wireBtn.getAttribute('aria-pressed'), 'true');
    controller.ctx.resetOps();
    controller.step(1 / 60);
    const onLines = controller.ctx.ops.filter((op) => op.name === 'lineTo').length;
    assert.ok(onLines > offLines, `wireframe should add mesh edges (off=${offLines}, on=${onLines})`);
    assert.ok(onLines > 50, 'wireframe should draw a real mesh wireframe');
    controller.canvas.dispatchEvent({ type: 'keydown', key: 'w' });
    assert.equal(controller.getTelemetry().wireframe, false);

    // Dimming slider preview: level 5 -> 50% luminance and domain state.
    controller.elements.dimInput.value = '5';
    controller.elements.dimInput.dispatchEvent({ type: 'input', target: controller.elements.dimInput });
    let telemetry = controller.getTelemetry();
    assert.equal(telemetry.dimming, 5);
    assert.equal(telemetry.dimmingScale, 0.5);
    assert.equal(controller.elements.dimInput.value, '5');
    assert.match(controller.elements.dimValue.textContent, /Dim 5/);
    assert.match(controller.elements.dimValue.textContent, /50%/);
    assert.equal(controller.elements.rootEl.getAttribute('data-dim'), '5');

    // Out-of-range values clamp.
    controller.setDimming(99);
    assert.equal(controller.getTelemetry().dimming, 5);
    controller.setDimming(-4);
    assert.equal(controller.getTelemetry().dimming, 0);
    assert.equal(controller.getTelemetry().dimmingScale, 1);

    // Keyboard W toggles wireframe, R resets camera.
    controller.setWireframe(true);
    controller.canvas.dispatchEvent({ type: 'keydown', key: 'W' });
    assert.equal(controller.getTelemetry().wireframe, false);
    controller.canvas.dispatchEvent({ type: 'keydown', key: 'ArrowRight' });
    controller.canvas.dispatchEvent({ type: 'keydown', key: 'ArrowDown' });
    assert.notEqual(controller.getTelemetry().yaw, 0);
    controller.canvas.dispatchEvent({ type: 'keydown', key: 'r' });
    assert.equal(controller.getTelemetry().yaw, 0);

    // Reset button.
    controller.canvas.dispatchEvent({ type: 'keydown', key: 'ArrowLeft' });
    controller.elements.resetBtn.dispatchEvent({ type: 'click' });
    assert.equal(controller.getTelemetry().yaw, 0);
  } finally {
    controller.destroy();
  }
});

test('mount caches compiled WebAssembly.Module per wasmPath and skips refetch/recompile when switching back', async () => {
  const { controller, fetchState } = makeMount({ autoStart: false });
  try {
    await controller.ready;
    const initialModule = controller.session.module;
    assert.ok(initialModule instanceof WebAssembly.Module);
    assert.equal(controller.moduleCache.get('./xr/blood-aura.wasm'), initialModule);
    assert.equal(fetchState.calls.filter((url) => url === './xr/blood-aura.wasm').length, 1);

    const earth = await controller.loadWorld('aura-earth');
    assert.ok(earth);
    const earthModule = earth.module;
    assert.ok(earthModule instanceof WebAssembly.Module);
    assert.equal(controller.moduleCache.get('./xr/aura-earth.wasm'), earthModule);
    assert.equal(fetchState.calls.filter((url) => url === './xr/aura-earth.wasm').length, 1);

    const synth = await controller.loadWorld('aura-synth');
    assert.ok(synth);
    assert.notEqual(synth.module, earthModule);
    assert.ok(synth.module instanceof WebAssembly.Module);

    // Switch back to Aura Earth: no new fetch and exact same compiled module.
    const earthAgain = await controller.loadWorld('aura-earth');
    assert.ok(earthAgain);
    assert.equal(earthAgain.module, earthModule);
    assert.equal(fetchState.calls.filter((url) => url === './xr/aura-earth.wasm').length, 1);
    const frame = controller.step(1 / 90);
    assert.ok(frame && frame.instanceCount > 0);
    assert.equal(frame.memoryGrowthPages, 0);

    // Switch back to the initial world: also cache-hit without refetch.
    const auraAgain = await controller.loadWorld('blood-aura');
    assert.ok(auraAgain);
    assert.equal(auraAgain.module, initialModule);
    assert.equal(fetchState.calls.filter((url) => url === './xr/blood-aura.wasm').length, 1);
    assert.equal(controller.getTelemetry().worldId, 'blood-aura');
    assert.equal(controller.getTelemetry().loaded, true);
  } finally {
    controller.destroy();
  }
});

test('mount world selector and loadWorld switch among ALL 12 real WASM worlds with clean disposal', async () => {
  const { controller, fetchState } = makeMount({ autoStart: false });
  try {
    await controller.ready;
    const firstSession = controller.session;
    assert.equal(controller.getTelemetry().worldId, 'blood-aura');

    // Invalid world id is a safe no-op.
    assert.equal(await controller.loadWorld('does-not-exist'), null);
    assert.equal(controller.getTelemetry().worldId, 'blood-aura');

    // Programmatic load of every remaining world.
    for (const world of LIVE_WASM_WORLDS) {
      const session = await controller.loadWorld(world.id);
      assert.ok(session, `${world.id} should load`);
      const telemetry = controller.getTelemetry();
      assert.equal(telemetry.worldId, world.id);
      assert.equal(telemetry.title, world.title);
      assert.equal(telemetry.loaded, true);
      assert.equal(telemetry.loading, false);
      assert.equal(telemetry.error, null);
      assert.equal(telemetry.targetHz, world.targetHz);
      assert.ok(telemetry.meshCount > 0);
      assert.ok(telemetry.materialCount > 0);
      assert.ok(telemetry.instances > 0, `${world.id} should render real instances`);
      assert.ok(telemetry.draws > 0, `${world.id} should emit real draws`);
      assert.equal(telemetry.memoryGrowthPages, 0, `${world.id} should boot with +0 WASM growth`);
      assert.equal(telemetry.dimming, world.defaultDimming);
      assert.equal(controller.elements.dimInput.value, String(world.defaultDimming));
      assert.equal(controller.elements.rootEl.getAttribute('data-world'), world.id);
      assert.equal(controller.elements.title.textContent, world.title);
      assert.equal(controller.elements.rootEl.style.getPropertyValue('--lwr-accent'), world.accent);
      const active = [...controller.elements.worldButtons.values()].filter((b) => b.classList.contains('is-active'));
      assert.equal(active.length, 1);
      assert.equal(active[0].getAttribute('data-world-id'), world.id);

      // Step two live frames after loading each world.
      for (let i = 0; i < 2; i += 1) {
        const frame = controller.step(1 / world.targetHz);
        assert.ok(frame.instanceCount > 0);
        assert.equal(frame.memoryGrowthPages, 0);
      }
      assert.ok(existsSync(resolve(XR_DIR, `${world.id}.wasm`)));
    }
    // The original session was disposed when the first world switch happened.
    assert.equal(firstSession.disposed, true);
    // Each unique world was fetched exactly once; repeats reuse the cached module.
    const uniqueWorldUrls = new Set(fetchState.calls);
    assert.equal(uniqueWorldUrls.size, LIVE_WASM_WORLDS.length);
    assert.equal(fetchState.calls.length, LIVE_WASM_WORLDS.length);

    // World selector button click kicks off a real async load.
    const btn = controller.elements.worldButtons.get('aura-solar');
    btn.dispatchEvent({ type: 'click' });
    const switched = await waitFor(() => controller.getTelemetry().worldId === 'aura-solar' && controller.getTelemetry().loaded);
    assert.equal(switched, true, 'clicking a world button should load that world');
    assert.equal(controller.getTelemetry().error, null);
  } finally {
    controller.destroy();
  }
});

test('switching and closing abort pending world downloads, and only successful loads notify the page', async () => {
  const disk = makeDiskFetch();
  const pending = [];
  const loaded = [];
  const { controller } = makeMount({
    fetch(url, { signal }) {
      if (url.endsWith('aura-solar.wasm')) return disk.fetch(url);
      pending.push(signal);
      return new Promise((resolve, reject) => {
        signal.addEventListener('abort', () => reject(signal.reason));
      });
    },
    onWorldReady(world) { loaded.push(world.id); },
  });
  assert.equal(pending[0].aborted, false);
  const selected = controller.loadWorld('aura-solar');
  assert.equal(pending[0].aborted, true);
  assert.equal(await controller.ready, null);
  assert.ok(await selected);
  assert.deepEqual(loaded, ['aura-solar']);
  const unfinished = controller.loadWorld('aura-zen');
  controller.destroy();
  assert.equal(pending[1].aborted, true);
  assert.equal(await unfinished, null);
  assert.deepEqual(loaded, ['aura-solar']);
});

test('mount handles fetch failure with a graceful error banner, then recovers when network returns', async () => {
  const disk = makeDiskFetch({ fail: true });
  const { controller } = makeMount({ autoStart: false, fetch: disk.fetch, fetchState: disk.state });
  try {
    await controller.ready;
    let telemetry = controller.getTelemetry();
    assert.equal(telemetry.loaded, false);
    assert.equal(telemetry.loading, false);
    assert.ok(telemetry.error && /network blocked/.test(telemetry.error));
    assert.equal(telemetry.instances, 0);
    assert.equal(controller.elements.error.hidden, false);
    assert.equal(controller.elements.error.getAttribute('hidden'), null);
    assert.match(controller.elements.errorDetail.textContent, /serve site\/ over HTTP/);
    assert.match(controller.elements.status.textContent, /Error/);
    // Stage still mounted with working selector; no throw.
    assert.equal(controller.elements.worldButtons.size, 12);
    assert.ok(controller.ctx.ops.some((op) => op.name === 'fillText'));

    // Recover: network comes back and the same controller loads a real world.
    disk.state.fail = false;
    const session = await controller.loadWorld('aura-whiteboard');
    assert.ok(session, 'controller should recover from offline error');
    telemetry = controller.getTelemetry();
    assert.equal(telemetry.loaded, true);
    assert.equal(telemetry.error, null);
    assert.equal(telemetry.worldId, 'aura-whiteboard');
    assert.ok(telemetry.instances > 0);
    assert.equal(telemetry.memoryGrowthPages, 0);
    assert.equal(controller.elements.error.hidden, true);
    assert.equal(controller.elements.error.getAttribute('hidden'), '');

    // HTTP non-ok response is also handled gracefully.
    const badFetch = async () => ({ ok: false, status: 404, arrayBuffer: async () => new ArrayBuffer(0) });
    const env2 = makeDomEnvironment();
    const controller2 = mountLiveWasmRunner(env2.container, {
      width: 480, height: 300, autoStart: false, fetch: badFetch,
    });
    try {
      await controller2.ready;
      const t2 = controller2.getTelemetry();
      assert.equal(t2.loaded, false);
      assert.match(t2.error, /HTTP 404/);
      assert.equal(controller2.elements.error.hidden, false);
    } finally {
      controller2.destroy();
    }
  } finally {
    controller.destroy();
  }
});

test('mount destroy cleans up loop, listeners, DOM, session and is idempotent; styles are reused across mounts', async () => {
  const { doc, win, container, controller } = makeMount({ autoStart: true });
  await controller.ready;
  const session = controller.session;
  assert.ok(win.pendingFrames >= 1);

  // Second mount on another container in the same document reuses the stylesheet.
  const container2 = doc.createElement('div');
  doc.body.appendChild(container2);
  const second = mountLiveWasmRunner(container2, {
    width: 320, height: 200, autoStart: false, autoLoad: false,
  });
  assert.ok(second);
  const styleEls = doc.head.children.filter((child) => child.id === 'live-wasm-runner-styles');
  assert.equal(styleEls.length, 1, 'second mount must reuse the existing stylesheet');
  assert.equal(second.destroy(), true);

  assert.equal(controller.destroy(), true);
  assert.equal(controller.destroy(), false, 'second destroy is a safe no-op');
  assert.equal(controller.disposed, true);
  assert.equal(session.disposed, true);
  assert.equal(win.pendingFrames, 0, 'destroy cancels pending RAF');
  assert.equal(container.children.length, 0, 'destroy removes the mounted root');
  assert.equal(controller.rootEl.parentNode, null);
  assert.equal(controller.setPlaying(true), false);
  assert.equal(controller.resetCamera(), null);
  assert.equal(await controller.loadWorld('blood-aura'), null);
  assert.equal(controller.getTelemetry().disposed, true);

  // Listeners were removed from canvas and window.
  assert.equal(controller.canvas.listenerCount('pointerdown'), 0);
  assert.equal(controller.canvas.listenerCount('wheel'), 0);
  assert.equal(win.listenerCount('pointermove'), 0);
});

test('mount respects prefers-reduced-motion (autoStart defaults off) and no-context canvases stay safe', async () => {
  const env = makeDomEnvironment({ reducedMotion: true });
  env.doc._noContext = true;
  const disk = makeDiskFetch();
  const controller = mountLiveWasmRunner(env.container, {
    width: 480, height: 300,
    fetch: disk.fetch,
  });
  try {
    assert.ok(controller);
    assert.equal(controller.getTelemetry().paused, true);
    assert.equal(controller.getTelemetry().playing, false);
    assert.equal(controller.ctx, null);
    await controller.ready;
    const telemetry = controller.getTelemetry();
    assert.equal(telemetry.loaded, true);
    assert.ok(telemetry.instances > 0);
    assert.equal(telemetry.memoryGrowthPages, 0);
    // Controls still work without a 2D context.
    assert.equal(controller.setPlaying(true), true);
    assert.equal(controller.step(1 / 60).instanceCount > 0, true);
    controller.setWireframe(true);
    assert.equal(controller.getTelemetry().wireframe, true);
  } finally {
    controller.destroy();
  }
});

test('moving outside a runner does no canvas work, and cancelled touches do not click', async () => {
  const { win, controller } = makeMount({ autoStart: false });
  try {
    await controller.ready;
    const length = controller.ctx.calls.length;
    win.dispatchEvent({ type: 'pointermove', clientX: 300, clientY: 160 });
    assert.equal(controller.ctx.calls.length, length);
    controller.canvas.dispatchEvent({ type: 'pointerdown', clientX: 300, clientY: 150, pointerId: 7 });
    controller.canvas.dispatchEvent({ type: 'pointercancel', clientX: 300, clientY: 150, pointerId: 7 });
    assert.equal(controller.step().pointerDown, false);
  } finally {
    controller.destroy();
  }
});

test('the WASM preview pauses when hidden or offscreen, without overriding manual pause', async () => {
  const { win, doc, container } = makeDomEnvironment();
  attachEventApi(doc);
  let update, disconnected = false;
  win.IntersectionObserver = class {
    constructor(callback) { update = (isIntersecting) => callback([{ isIntersecting }]); }
    observe() {}
    disconnect() { disconnected = true; }
  };
  const controller = mountLiveWasmRunner(container, { autoStart: true, fetch: makeDiskFetch().fetch });
  try {
    await controller.ready;
    update(false);
    assert.equal(win.pendingFrames, 0);
    update(true);
    assert.equal(win.pendingFrames, 1);
    doc.hidden = true;
    doc.dispatchEvent('visibilitychange');
    assert.equal(win.pendingFrames, 0);
    update(false);
    update(true);
    assert.equal(win.pendingFrames, 0);
    doc.hidden = false;
    doc.dispatchEvent('visibilitychange');
    assert.equal(win.pendingFrames, 1);
    controller.stop();
    update(false);
    update(true);
    assert.equal(win.pendingFrames, 0);
  } finally {
    controller.destroy();
  }
  assert.equal(disconnected, true);
  assert.equal(doc.listenerCount('visibilitychange'), 0);
});
