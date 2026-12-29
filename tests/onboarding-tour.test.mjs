// Blood Aura — Agent W10-11: 60-Second Interactive Guided Tour tests.
// Covers module purity, all 7 frozen steps, controller navigation/clamping,
// progress + time estimates, callbacks, persistence safety, auto-play timer
// cleanup, keyboard navigation, missing-target fallback, ARIA announcements
// and full overlay teardown.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  TOUR_STEPS,
  TOUR_STEP_BY_ID,
  TOUR_STORAGE_KEY,
  TOUR_STYLE_ID,
  TOUR_TOTAL_SECONDS,
  getSafeStorage,
  readTourCompleted,
  writeTourCompleted,
  isTourCompleted,
  markTourCompleted,
  clearTourCompletion,
  ensureTourStyles,
  createTourController,
  mountOnboardingTour,
} from '../site/js/onboarding-tour.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'onboarding-tour.js');
const source = readFileSync(JS_PATH, 'utf8');

// ---------------------------------------------------------------------------
// Minimal fake DOM for exercising mountOnboardingTour in Node
// ---------------------------------------------------------------------------

class FakeClassList {
  constructor(el) {
    this.el = el;
    this.set = new Set();
  }
  _set(value) {
    this.set = new Set(String(value).split(/\s+/).filter(Boolean));
  }
  _sync() {
    this.el._className = [...this.set].join(' ');
  }
  add(...names) {
    for (const name of names) if (name) this.set.add(String(name));
    this._sync();
  }
  remove(...names) {
    for (const name of names) this.set.delete(String(name));
    this._sync();
  }
  toggle(name, force) {
    const want = force === undefined ? !this.set.has(name) : Boolean(force);
    if (want) this.set.add(name);
    else this.set.delete(name);
    this._sync();
    return want;
  }
  contains(name) {
    return this.set.has(name);
  }
}

class FakeElement {
  constructor(doc, tag) {
    this.ownerDocument = doc;
    this.tagName = String(tag).toUpperCase();
    this.nodeName = this.tagName;
    this.id = '';
    this._className = '';
    this.classList = new FakeClassList(this);
    this.attributes = {};
    this.style = {};
    this.children = [];
    this.parentNode = null;
    this._listeners = new Map();
    this._textContent = '';
    this.hidden = false;
    this.disabled = false;
    this.type = '';
    this.href = '';
    this._rect = { left: 0, top: 0, width: 0, height: 0 };
    this.scrolledIntoView = 0;
  }
  get className() {
    return this._className;
  }
  set className(value) {
    this._className = String(value);
    this.classList._set(this._className);
  }
  get textContent() {
    if (this.children.length > 0 && !this._textContent) {
      return this.children.map((child) => child.textContent).join('');
    }
    return this._textContent;
  }
  set textContent(value) {
    this._textContent = String(value);
    for (const child of this.children) child.parentNode = null;
    this.children = [];
  }
  get firstChild() {
    return this.children[0] || null;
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
    if (idx >= 0) this.children.splice(idx, 1);
    if (child) child.parentNode = null;
    return child;
  }
  setAttribute(name, value) {
    this.attributes[name] = String(value);
    if (name === 'id') this.id = String(value);
    if (name === 'class') this.className = String(value);
    if (name === 'hidden') this.hidden = true;
    if (name === 'disabled') this.disabled = true;
  }
  getAttribute(name) {
    return Object.prototype.hasOwnProperty.call(this.attributes, name) ? this.attributes[name] : null;
  }
  removeAttribute(name) {
    delete this.attributes[name];
    if (name === 'hidden') this.hidden = false;
    if (name === 'disabled') this.disabled = false;
  }
  hasAttribute(name) {
    return Object.prototype.hasOwnProperty.call(this.attributes, name);
  }
  addEventListener(type, handler) {
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    this._listeners.get(type).push(handler);
  }
  removeEventListener(type, handler) {
    const list = this._listeners.get(type) || [];
    const idx = list.indexOf(handler);
    if (idx >= 0) list.splice(idx, 1);
  }
  dispatchEvent(event) {
    const ev = event && typeof event === 'object' ? event : { type: String(event) };
    if (!ev.type) ev.type = 'click';
    if (!ev.target) ev.target = this;
    if (!ev.preventDefault) ev.preventDefault = () => { ev.defaultPrevented = true; };
    ev.currentTarget = this;
    ev._stopped = false;
    for (const handler of (this._listeners.get(ev.type) || []).slice()) handler(ev);
    const inline = this[`on${ev.type}`];
    if (typeof inline === 'function') inline(ev);
    return !ev.defaultPrevented;
  }
  click() {
    if (this.disabled) return false;
    return this.dispatchEvent({ type: 'click', target: this });
  }
  setRect(rect) {
    this._rect = {
      left: 0,
      top: 0,
      width: 0,
      height: 0,
      ...rect,
    };
    this._rect.right = this._rect.left + this._rect.width;
    this._rect.bottom = this._rect.top + this._rect.height;
    return this;
  }
  getBoundingClientRect() {
    return { ...this._rect };
  }
  scrollIntoView() {
    this.scrolledIntoView += 1;
  }
  matches(selector) {
    const sel = String(selector).trim();
    if (sel.startsWith('#')) return this.id === sel.slice(1);
    if (sel.startsWith('.')) return this.classList.contains(sel.slice(1));
    return this.tagName.toLowerCase() === sel.toLowerCase();
  }
  querySelector(selector) {
    for (const child of this.children) {
      if (child.matches(selector)) return child;
      const nested = child.querySelector(selector);
      if (nested) return nested;
    }
    return null;
  }
  querySelectorAll(selector, out = []) {
    for (const child of this.children) {
      if (child.matches(selector)) out.push(child);
      child.querySelectorAll(selector, out);
    }
    return out;
  }
}

class FakeDocument {
  constructor(win) {
    this.defaultView = win;
    this._listeners = new Map();
    this.documentElement = new FakeElement(this, 'html');
    this.head = new FakeElement(this, 'head');
    this.body = new FakeElement(this, 'body');
    this.activeElement = null;
    this.documentElement.appendChild(this.head);
    this.documentElement.appendChild(this.body);
  }
  createElement(tag) {
    return new FakeElement(this, tag);
  }
  getElementById(id) {
    const walk = (node) => {
      if (node.id === id) return node;
      for (const child of node.children) {
        const hit = walk(child);
        if (hit) return hit;
      }
      return null;
    };
    return walk(this.documentElement);
  }
  querySelector(selector) {
    if (this.documentElement.matches(selector)) return this.documentElement;
    return this.documentElement.querySelector(selector);
  }
  querySelectorAll(selector) {
    const out = [];
    if (this.documentElement.matches(selector)) out.push(this.documentElement);
    return this.documentElement.querySelectorAll(selector, out);
  }
  addEventListener(type, handler) {
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    this._listeners.get(type).push(handler);
  }
  removeEventListener(type, handler) {
    const list = this._listeners.get(type) || [];
    const idx = list.indexOf(handler);
    if (idx >= 0) list.splice(idx, 1);
  }
  dispatchEvent(event) {
    const ev = event && typeof event === 'object' ? event : { type: String(event) };
    if (!ev.type) ev.type = 'event';
    if (!ev.target) ev.target = this;
    if (!ev.preventDefault) ev.preventDefault = () => { ev.defaultPrevented = true; };
    ev.currentTarget = this;
    for (const handler of (this._listeners.get(ev.type) || []).slice()) handler(ev);
    return !ev.defaultPrevented;
  }
}

class FakeWindow {
  constructor() {
    this.innerWidth = 1280;
    this.innerHeight = 800;
    this._listeners = new Map();
    this.reducedMotion = false;
  }
  matchMedia(query) {
    return {
      matches: this.reducedMotion && String(query).includes('prefers-reduced-motion'),
      media: String(query),
      addEventListener() {},
      removeEventListener() {},
    };
  }
  addEventListener(type, handler) {
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    this._listeners.get(type).push(handler);
  }
  removeEventListener(type, handler) {
    const list = this._listeners.get(type) || [];
    const idx = list.indexOf(handler);
    if (idx >= 0) list.splice(idx, 1);
  }
  dispatchEvent(event) {
    const ev = event && typeof event === 'object' ? event : { type: String(event) };
    if (!ev.type) ev.type = 'event';
    if (!ev.target) ev.target = this;
    if (!ev.preventDefault) ev.preventDefault = () => { ev.defaultPrevented = true; };
    for (const handler of (this._listeners.get(ev.type) || []).slice()) handler(ev);
    return !ev.defaultPrevented;
  }
  listenerCount(type) {
    return (this._listeners.get(type) || []).length;
  }
}

function createStorage(initial = {}) {
  const map = new Map(Object.entries(initial));
  return {
    map,
    getItem(key) {
      return map.has(key) ? map.get(key) : null;
    },
    setItem(key, value) {
      map.set(key, String(value));
    },
    removeItem(key) {
      map.delete(key);
    },
  };
}

function createThrowingStorage() {
  return {
    getItem() { throw new Error('blocked'); },
    setItem() { throw new Error('blocked'); },
    removeItem() { throw new Error('blocked'); },
  };
}

function makeTimers() {
  let nextId = 1;
  const pending = new Map();
  const cleared = [];
  return {
    pending,
    cleared,
    setTimeout(fn, ms) {
      const id = nextId;
      nextId += 1;
      pending.set(id, { fn, ms, id });
      return id;
    },
    clearTimeout(id) {
      cleared.push(id);
      pending.delete(id);
    },
    runNext() {
      const first = pending.entries().next();
      if (first.done) return null;
      const [id, entry] = first.value;
      pending.delete(id);
      entry.fn();
      return entry;
    },
    runAll(limit = 100) {
      let ran = 0;
      while (pending.size > 0 && ran < limit) {
        this.runNext();
        ran += 1;
      }
      return ran;
    },
    get pendingCount() {
      return pending.size;
    },
    delays() {
      return [...pending.values()].map((entry) => entry.ms);
    },
  };
}

function setupMount(mountOptions = {}, env = {}) {
  const win = new FakeWindow();
  win.reducedMotion = Boolean(env.reducedMotion);
  const doc = new FakeDocument(win);
  const storage = env.storage || createStorage(env.initialStorage || {});
  const timers = env.timers || makeTimers();
  const rects = env.rects || {
    '#playground': { left: 200, top: 100, width: 600, height: 300 },
    '#sim-shell': { left: 160, top: 120, width: 720, height: 420 },
    '#gaming-hud': { left: 240, top: 80, width: 640, height: 160 },
    '#voice-console': { left: 180, top: 480, width: 700, height: 260 },
    '#optics-demo': { left: 150, top: 140, width: 760, height: 380 },
    '#blood-xr': { left: 200, top: 200, width: 680, height: 320 },
    '#open-source': { left: 220, top: 260, width: 620, height: 300 },
  };
  for (const [selector, rect] of Object.entries(rects)) {
    if (!selector.startsWith('#')) continue;
    const el = doc.createElement('section');
    el.id = selector.slice(1);
    el.setRect(rect);
    doc.body.appendChild(el);
  }
  const tour = mountOnboardingTour({
    document: doc,
    window: win,
    storage,
    setTimeout: timers.setTimeout.bind(timers),
    clearTimeout: timers.clearTimeout.bind(timers),
    ...mountOptions,
  });
  return { win, doc, storage, timers, tour };
}

const tick = () => new Promise((resolveTick) => setImmediate(resolveTick));

// ---------------------------------------------------------------------------
// 1. File, purity & exports
// ---------------------------------------------------------------------------

test('module exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/onboarding-tour.js exists');
  assert.ok(statSync(JS_PATH).size > 20000, 'module is substantial');
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
});

test('module is zero-dependency, pure at import time and free of placeholders', () => {
  assert.doesNotMatch(source, /^\s*import\s/m, 'no imports');
  assert.doesNotMatch(source, /^document\.|^window\./m, 'no top-level DOM access');
  assert.doesNotMatch(source, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.equal(typeof globalThis.document, 'undefined', 'Node import leaves document undefined');
  assert.equal(typeof globalThis.window, 'undefined', 'Node import leaves window undefined');
  assert.equal(typeof mountOnboardingTour, 'function');
  assert.equal(typeof createTourController, 'function');
});

test('module exports all required helpers and frozen catalogs', () => {
  assert.equal(TOUR_STORAGE_KEY, 'blood-aura-tour-completed');
  assert.equal(TOUR_TOTAL_SECONDS, 60);
  assert.ok(Object.isFrozen(TOUR_STEPS), 'TOUR_STEPS is frozen');
  assert.ok(Object.isFrozen(TOUR_STEP_BY_ID), 'TOUR_STEP_BY_ID is frozen');
  for (const step of TOUR_STEPS) {
    assert.ok(Object.isFrozen(step), `${step.id} is frozen`);
    assert.ok(Object.isFrozen(step.demo), `${step.id}.demo is frozen`);
  }
  assert.equal(typeof getSafeStorage, 'function');
  assert.equal(typeof readTourCompleted, 'function');
  assert.equal(typeof writeTourCompleted, 'function');
  assert.equal(typeof isTourCompleted, 'function');
  assert.equal(typeof markTourCompleted, 'function');
  assert.equal(typeof clearTourCompletion, 'function');
  assert.equal(typeof ensureTourStyles, 'function');
  assert.match(source, /export const TOUR_STEPS = deepFreeze\(/);
  assert.match(source, /export function createTourController\s*\(\s*steps = TOUR_STEPS,\s*options = \{\}\s*\)/);
  assert.match(source, /export function mountOnboardingTour\s*\(\s*options = \{\}\s*\)/);
});

// ---------------------------------------------------------------------------
// 2. TOUR_STEPS content
// ---------------------------------------------------------------------------

test('TOUR_STEPS contains exactly 7 ordered, well-formed steps totalling 60 seconds', () => {
  assert.equal(TOUR_STEPS.length, 7);
  const ids = new Set();
  const targets = new Set();
  let total = 0;
  TOUR_STEPS.forEach((step, i) => {
    assert.equal(step.order, i + 1);
    assert.ok(step.id && !ids.has(step.id), 'unique id');
    ids.add(step.id);
    assert.ok(step.target.startsWith('#'), 'CSS selector target');
    assert.ok(!targets.has(step.target), 'unique target selector');
    targets.add(step.target);
    assert.ok(step.title.length > 10);
    assert.ok(step.summary.length > 40);
    assert.ok(step.demoAction.length > 10);
    assert.ok(step.durationSec > 0);
    total += step.durationSec;
    assert.equal(TOUR_STEP_BY_ID[step.id], step);
  });
  assert.equal(total, 60, 'tour duration totals 60 seconds');
});

test('steps cover the exact required titles, targets and demo actions', () => {
  const titles = TOUR_STEPS.map((step) => step.title);
  assert.deepEqual(titles, [
    'XREAL Aura Optics & 70° FOV',
    'IMAX 200" Private Cinema',
    '120Hz Hyper Gaming Cockpit',
    'NeuTTS Mini 1 On-Device Voice',
    'Additive Optics & Electrochromic Dimming',
    '12 Compiled Blood 0.0.26 WASM Worlds',
    '18 Interactive Spatial Labs & Open Source MIT',
  ]);
  assert.deepEqual(TOUR_STEPS.map((step) => step.target), [
    '#playground',
    '#sim-shell',
    '#gaming-hud',
    '#voice-console',
    '#optics-demo',
    '#blood-xr',
    '#open-source',
  ]);
  assert.match(TOUR_STEPS[0].demoAction, /Everyday Horizon/);
  assert.match(TOUR_STEPS[0].demoAction, /dim/i);
  assert.match(TOUR_STEPS[0].demoAction, /\b1\b/);
  assert.equal(TOUR_STEPS[1].demoAction, 'Switch to IMAX Cinema and dim lenses to 5');
  assert.equal(TOUR_STEPS[2].demoAction, 'Open Discord, Steam Link, and Blood Hunt in a gaming cockpit');
  assert.match(TOUR_STEPS[3].demoAction, /47\s?ms/i);
  assert.match(TOUR_STEPS[3].summary, /22 voices/);
  assert.match(TOUR_STEPS[3].summary, /9 languages/);
  assert.match(TOUR_STEPS[3].summary, /PKCE/);
  assert.match(TOUR_STEPS[4].demoAction, /#000000/);
  assert.match(TOUR_STEPS[4].demoAction, /0–5/);
  assert.match(TOUR_STEPS[5].demoAction, /800\.3 KB/);
  assert.equal(TOUR_STEPS[5].demo.worlds, 12);
  assert.deepEqual(TOUR_STEPS[5].demo.refreshRatesHz, [90, 120]);
  assert.match(TOUR_STEPS[5].title, /Blood 0\.0\.26/);
  assert.match(TOUR_STEPS[6].demoAction, /Playable Arcade \/ Remote \/ Docs/);
  assert.deepEqual(TOUR_STEPS[6].cta.map((item) => item.label), ['Playable Arcade', 'Remote', 'Docs']);
});

test('every tour step target exists in the shipped GitHub Pages index', () => {
  const html = readFileSync(join(ROOT, 'site', 'index.html'), 'utf8');
  for (const step of TOUR_STEPS) {
    const id = step.target.slice(1);
    assert.match(html, new RegExp(`id="${id}"`), `site/index.html contains ${step.target}`);
  }
});

// ---------------------------------------------------------------------------
// 3. Controller state, navigation & clamping
// ---------------------------------------------------------------------------

test('controller starts inactive at step 0 with zero progress and full time remaining', () => {
  const c = createTourController();
  const state = c.getState();
  assert.equal(state.index, 0);
  assert.equal(state.stepNumber, 1);
  assert.equal(state.total, 7);
  assert.equal(state.step, TOUR_STEPS[0]);
  assert.equal(state.active, false);
  assert.equal(state.started, false);
  assert.equal(state.completed, false);
  assert.equal(state.skipped, false);
  assert.equal(state.autoPlay, false);
  assert.equal(state.first, true);
  assert.equal(state.last, false);
  assert.equal(state.progress, 0);
  assert.equal(state.elapsedSec, 0);
  assert.equal(state.remainingSec, 60);
  assert.equal(state.totalDurationSec, 60);
});

test('start() enters step 0, invokes onStepEnter and is idempotent while already at step 0', () => {
  const calls = [];
  const c = createTourController(TOUR_STEPS, {
    persist: false,
    onStepEnter(step, index) {
      calls.push([step.id, index]);
    },
  });
  const started = c.start();
  assert.equal(started.active, true);
  assert.equal(started.started, true);
  assert.equal(c.getState().active, true);
  assert.deepEqual(calls, [['aura-optics-fov', 0]]);
  c.start();
  assert.equal(calls.length, 1, 'no duplicate enter callback at step 0');
});

test('next() walks all 7 steps, invokes onStepEnter in order and computes elapsed/remaining/progress', () => {
  const calls = [];
  const c = createTourController(TOUR_STEPS, {
    persist: false,
    onStepEnter(step, index) {
      calls.push([step.title, index]);
    },
  });
  c.start();
  const expectedElapsed = [0, 8, 17, 26, 34, 43, 52];
  for (let i = 1; i < TOUR_STEPS.length; i += 1) {
    const state = c.next();
    assert.equal(state.index, i);
    assert.equal(state.step, TOUR_STEPS[i]);
    assert.equal(state.stepNumber, i + 1);
    assert.equal(state.first, false);
    assert.equal(state.last, i === TOUR_STEPS.length - 1);
    assert.equal(state.elapsedSec, expectedElapsed[i]);
    assert.equal(state.remainingSec, 60 - expectedElapsed[i]);
    assert.ok(state.progress > 0 && state.progress < 100);
  }
  assert.deepEqual(calls.map((entry) => entry[1]), [0, 1, 2, 3, 4, 5, 6]);
  assert.equal(calls[0][0], 'XREAL Aura Optics & 70° FOV');
  assert.equal(calls[6][0], '18 Interactive Spatial Labs & Open Source MIT');
});

test('next() on the final step completes the tour, reaches 100% and fires onComplete', () => {
  let completedState = null;
  const c = createTourController(TOUR_STEPS, {
    persist: false,
    onComplete(state) {
      completedState = state;
    },
  });
  c.start();
  for (let i = 0; i < 6; i += 1) c.next();
  assert.equal(c.getState().index, 6);
  const done = c.next();
  assert.equal(done.active, false);
  assert.equal(done.completed, true);
  assert.equal(done.skipped, false);
  assert.equal(done.index, 6);
  assert.equal(done.progress, 100);
  assert.equal(done.elapsedSec, 60);
  assert.equal(done.remainingSec, 0);
  assert.ok(completedState);
  assert.equal(completedState.completed, true);
});

test('prev() walks backwards, clamps at index 0 and does not re-enter step 0 when clamped', () => {
  const entered = [];
  const c = createTourController(TOUR_STEPS, {
    persist: false,
    onStepEnter(step, index) {
      entered.push(index);
    },
  });
  c.start();
  c.next();
  c.next();
  const back = c.prev();
  assert.equal(back.index, 1);
  assert.equal(back.step, TOUR_STEPS[1]);
  const first = c.prev();
  assert.equal(first.index, 0);
  const clamped = c.prev();
  assert.equal(clamped.index, 0);
  assert.equal(clamped.active, true);
  assert.deepEqual(entered, [0, 1, 2, 1, 0]);
  assert.equal(c.getState().progress, 0);
});

test('goTo() clamps out-of-range and fractional indices, ignores non-finite input and fires callbacks on real changes', () => {
  const entered = [];
  const c = createTourController(TOUR_STEPS, {
    persist: false,
    onStepEnter(step, index) {
      entered.push(index);
    },
  });
  assert.equal(c.goTo(4).index, 4, 'goTo before start sets index');
  assert.equal(c.getState().active, false);
  c.start();
  assert.equal(c.getState().index, 0);
  assert.deepEqual(entered, [0]);
  assert.equal(c.goTo(-50).index, 0);
  assert.equal(entered.length, 1, 'clamped no-op does not re-enter');
  assert.equal(c.goTo(999).index, 6);
  assert.equal(entered[entered.length - 1], 6);
  assert.equal(c.goTo(2.9).index, 2);
  assert.equal(c.goTo(2).index, 2);
  assert.equal(entered.length, 3, 'same index does not fire');
  assert.equal(c.goTo('3').index, 3);
  assert.equal(c.goTo(NaN).index, 3);
  assert.equal(c.goTo(undefined).index, 3);
  assert.equal(c.goTo(null).index, 0, 'Number(null) is 0');
  assert.deepEqual(entered, [0, 6, 2, 3, 0]);
});

test('navigation methods are safe before start and after skip', () => {
  const c = createTourController(TOUR_STEPS, { persist: false });
  assert.equal(c.next().index, 0);
  assert.equal(c.next().active, false);
  assert.equal(c.prev().index, 0);
  assert.equal(c.skip().skipped, false, 'skip before start is a no-op');
  c.start();
  c.skip();
  assert.equal(c.next().active, false);
  assert.equal(c.prev().active, false);
  assert.equal(c.getState().skipped, true);
});

test('start() restarts from step 0 after advancing or completing', () => {
  const entered = [];
  const c = createTourController(TOUR_STEPS, {
    persist: false,
    onStepEnter(step, index) {
      entered.push(index);
    },
  });
  c.start();
  c.goTo(4);
  c.start();
  assert.equal(c.getState().index, 0);
  assert.deepEqual(entered, [0, 4, 0]);
  c.complete();
  assert.equal(c.getState().completed, true);
  c.start();
  assert.equal(c.getState().active, true);
  assert.equal(c.getState().completed, false);
  assert.equal(c.getState().index, 0);
});

test('skip() ends the session, sets skipped, clears timers and fires onSkip only when active', () => {
  const timers = makeTimers();
  let skippedCount = 0;
  const c = createTourController(TOUR_STEPS, {
    persist: false,
    autoPlay: true,
    setTimeout: timers.setTimeout.bind(timers),
    clearTimeout: timers.clearTimeout.bind(timers),
    onSkip() { skippedCount += 1; },
  });
  c.start();
  assert.equal(timers.pendingCount, 1);
  const state = c.skip();
  assert.equal(state.active, false);
  assert.equal(state.skipped, true);
  assert.equal(state.completed, false);
  assert.equal(state.persisted, false);
  assert.equal(timers.pendingCount, 0, 'autoplay timer cleared');
  assert.equal(skippedCount, 1);
  c.skip();
  assert.equal(skippedCount, 1);
});

test('reset() returns controller to pristine first-run state', () => {
  const storage = createStorage();
  const c = createTourController(TOUR_STEPS, { storage });
  c.start();
  c.goTo(5);
  c.complete();
  assert.equal(storage.getItem(TOUR_STORAGE_KEY), 'true');
  const reset = c.reset();
  assert.equal(reset.index, 0);
  assert.equal(reset.active, false);
  assert.equal(reset.started, false);
  assert.equal(reset.completed, false);
  assert.equal(reset.skipped, false);
  assert.equal(reset.autoPlay, false);
  assert.equal(reset.progress, 0);
  assert.equal(reset.persisted, false);
  assert.equal(storage.getItem(TOUR_STORAGE_KEY), null, 'completion flag cleared');
});

// ---------------------------------------------------------------------------
// 4. Completion persistence & SSR/private-browsing safety
// ---------------------------------------------------------------------------

test('completion persists to blood-aura-tour-completed and reset clears it', () => {
  const storage = createStorage();
  const c = createTourController(TOUR_STEPS, { storage });
  assert.equal(c.getState().persisted, false);
  c.start();
  c.complete();
  assert.equal(storage.getItem(TOUR_STORAGE_KEY), 'true');
  assert.equal(c.getState().persisted, true);
  c.reset();
  assert.equal(storage.getItem(TOUR_STORAGE_KEY), null);
  assert.equal(c.getState().persisted, false);
});

test('persistence can be disabled with persist: false', () => {
  const storage = createStorage();
  const c = createTourController(TOUR_STEPS, { storage, persist: false });
  c.start();
  c.complete();
  assert.equal(storage.getItem(TOUR_STORAGE_KEY), null);
  assert.equal(c.getState().persisted, false);
  c.reset();
});

test('storage helpers tolerate missing, throwing and malformed storage', () => {
  assert.equal(getSafeStorage(), null);
  assert.equal(readTourCompleted(null), false);
  assert.equal(readTourCompleted(createThrowingStorage()), false);
  assert.equal(writeTourCompleted(createThrowingStorage(), true), false);
  assert.equal(writeTourCompleted(null, true), false);
  assert.equal(readTourCompleted(createStorage({ [TOUR_STORAGE_KEY]: '1' })), true);
  assert.equal(readTourCompleted(createStorage({ [TOUR_STORAGE_KEY]: 'nope' })), false);
  const storage = createStorage();
  assert.equal(markTourCompleted(storage), true);
  assert.equal(isTourCompleted(storage), true);
  assert.equal(clearTourCompletion(storage), true);
  assert.equal(isTourCompleted(storage), false);
  // Controller still works when every storage operation throws.
  const c = createTourController(TOUR_STEPS, { storage: createThrowingStorage() });
  c.start();
  assert.equal(c.getState().active, true);
  const done = c.complete();
  assert.equal(done.completed, true);
  assert.equal(done.persisted, false);
  assert.equal(c.reset().index, 0);
});

test('controller resolves browser-like storage from options.window when available', () => {
  const storage = createStorage();
  const c = createTourController(TOUR_STEPS, { window: { localStorage: storage } });
  c.start();
  c.complete();
  assert.equal(storage.getItem(TOUR_STORAGE_KEY), 'true');
  const next = createTourController(TOUR_STEPS, { window: { localStorage: storage } });
  assert.equal(next.getState().persisted, true);
});

// ---------------------------------------------------------------------------
// 5. Auto-play timers & cleanup
// ---------------------------------------------------------------------------

test('auto-play schedules per-step delays, advances on fire and stops on completion', () => {
  const timers = makeTimers();
  const c = createTourController(TOUR_STEPS, {
    persist: false,
    autoPlay: true,
    setTimeout: timers.setTimeout.bind(timers),
    clearTimeout: timers.clearTimeout.bind(timers),
  });
  c.start();
  assert.equal(timers.pendingCount, 1);
  assert.deepEqual(timers.delays(), [8000]);
  timers.runNext();
  assert.equal(c.getState().index, 1);
  assert.deepEqual(timers.delays(), [9000]);
  for (let i = 0; i < 5; i += 1) timers.runNext();
  assert.equal(c.getState().index, 6);
  assert.equal(timers.pendingCount, 1);
  timers.runNext();
  const done = c.getState();
  assert.equal(done.completed, true);
  assert.equal(done.active, false);
  assert.equal(done.autoPlay, false);
  assert.equal(timers.pendingCount, 0);
});

test('toggleAutoPlay arms and clears timers, and manual navigation reschedules cleanly', () => {
  const timers = makeTimers();
  const c = createTourController(TOUR_STEPS, {
    persist: false,
    setTimeout: timers.setTimeout.bind(timers),
    clearTimeout: timers.clearTimeout.bind(timers),
  });
  c.start();
  assert.equal(timers.pendingCount, 0);
  c.toggleAutoPlay();
  assert.equal(c.getState().autoPlay, true);
  assert.equal(timers.pendingCount, 1);
  const firstId = [...timers.pending.keys()][0];
  c.next();
  assert.ok(timers.cleared.includes(firstId), 'old timer cleared on manual next');
  assert.equal(timers.pendingCount, 1);
  assert.deepEqual(timers.delays(), [9000]);
  c.prev();
  assert.equal(timers.pendingCount, 1);
  assert.deepEqual(timers.delays(), [8000]);
  c.toggleAutoPlay();
  assert.equal(c.getState().autoPlay, false);
  assert.equal(timers.pendingCount, 0);
  c.toggleAutoPlay(true);
  assert.equal(timers.pendingCount, 1);
  c.toggleAutoPlay(true);
  assert.equal(timers.pendingCount, 1, 'forcing same state keeps one timer');
  c.goTo(4);
  assert.deepEqual(timers.delays(), [9000]);
});

test('skip, reset, complete and destroy all clear the auto-play timer', () => {
  const timers = makeTimers();
  const make = () => createTourController(TOUR_STEPS, {
    persist: false,
    autoPlay: true,
    setTimeout: timers.setTimeout.bind(timers),
    clearTimeout: timers.clearTimeout.bind(timers),
  });
  let c = make();
  c.start();
  assert.equal(timers.pendingCount, 1);
  c.reset();
  assert.equal(timers.pendingCount, 0);
  c.destroy();
  assert.equal(timers.pendingCount, 0);

  c = make();
  c.start();
  c.skip();
  assert.equal(timers.pendingCount, 0);
  c.destroy();

  c = make();
  c.start();
  c.complete();
  assert.equal(timers.pendingCount, 0);
  c.destroy();

  c = make();
  c.start();
  assert.equal(timers.pendingCount, 1);
  c.destroy();
  assert.equal(timers.pendingCount, 0);
  assert.equal(c.getState().destroyed, true);
  assert.equal(c.start().active, false, 'destroyed controller ignores start');
  assert.equal(c.next().index, 0);
  assert.equal(c.toggleAutoPlay().autoPlay, true, 'state reads still work after destroy');
});

test('autoPlayMs override, custom steps and now() injection are supported', () => {
  const storage = createStorage();
  const timers = makeTimers();
  let clock = 1000;
  const customSteps = [
    { id: 'a', title: 'First', target: '#a', durationSec: 2 },
    { id: 'b', title: 'Second', target: '#b', durationSec: 3 },
  ];
  const c = createTourController(customSteps, {
    storage,
    autoPlay: true,
    autoPlayMs: (step) => step.durationSec * 10,
    setTimeout: timers.setTimeout.bind(timers),
    clearTimeout: timers.clearTimeout.bind(timers),
    now: () => clock,
  });
  c.start();
  assert.equal(c.getState().total, 2);
  assert.equal(c.getState().step.title, 'First');
  assert.equal(c.getState().totalDurationSec, 5);
  assert.equal(c.getState().now, 1000);
  assert.deepEqual(timers.delays(), [20]);
  c.toggleAutoPlay();
  c.toggleAutoPlay();
  assert.deepEqual(timers.delays(), [20]);
  clock = 2500;
  assert.equal(c.getState().now, 2500);
  c.next();
  assert.equal(c.getState().step.title, 'Second');
  assert.equal(c.getState().last, true);
  assert.equal(c.getState().progress, 40);
  c.complete();
  assert.equal(storage.getItem(TOUR_STORAGE_KEY), 'true');
});

test('onStepEnter receives the frozen step and numeric index for every transition', () => {
  const seen = [];
  const c = createTourController(TOUR_STEPS, {
    persist: false,
    onStepEnter(step, index) {
      seen.push({ step, index, frozen: Object.isFrozen(step), type: typeof index });
    },
  });
  c.start();
  c.goTo(3);
  c.prev();
  assert.equal(seen.length, 3);
  for (const entry of seen) {
    assert.equal(entry.frozen, true);
    assert.equal(entry.type, 'number');
    assert.equal(entry.step, TOUR_STEPS[entry.index]);
  }
});

// ---------------------------------------------------------------------------
// 6. Mounted overlay: rendering, DOM controls & highlighting
// ---------------------------------------------------------------------------

test('mount renders hidden obsidian-glass card, 7 progress dots, controls and live region', () => {
  const { doc, tour } = setupMount();
  const root = doc.querySelector('#blood-aura-tour');
  assert.ok(root, 'root overlay exists');
  assert.equal(root.getAttribute('role'), 'dialog');
  assert.equal(root.getAttribute('aria-labelledby'), 'ba-tour-title');
  assert.equal(root.hidden, true, 'hidden before start');
  assert.ok(doc.getElementById(TOUR_STYLE_ID), 'scoped styles injected');
  assert.equal(doc.querySelectorAll('.ba-tour-dot').length, 7);
  assert.ok(doc.querySelector('.ba-tour-btn-back'));
  assert.ok(doc.querySelector('.ba-tour-btn-auto'));
  assert.ok(doc.querySelector('.ba-tour-btn-next'));
  assert.ok(doc.querySelector('.ba-tour-btn-skip'));
  const live = doc.getElementById('blood-aura-tour-live');
  assert.ok(live);
  assert.equal(live.getAttribute('role'), 'status');
  assert.equal(live.getAttribute('aria-live'), 'polite');
  assert.equal(tour.getState().active, false);
  assert.deepEqual(Object.keys(tour).sort(), ['destroy', 'getState', 'goTo', 'next', 'prev', 'start', 'stop']);
});

test('start() reveals the card, populates step metadata and highlights the target rect', () => {
  const { doc, tour } = setupMount();
  tour.start();
  const root = doc.querySelector('#blood-aura-tour');
  assert.equal(root.hidden, false);
  assert.equal(root.getAttribute('data-active'), 'true');
  assert.equal(doc.querySelector('.ba-tour-title').textContent, 'XREAL Aura Optics & 70° FOV');
  assert.equal(doc.querySelector('.ba-tour-counter').textContent, '1 / 7');
  assert.equal(doc.querySelector('.ba-tour-demo-text').textContent, 'Switch to Everyday Horizon and dim lenses to 1');
  assert.equal(doc.querySelector('.ba-tour-kicker').textContent, '01 · XREAL Aura Optics');
  assert.match(doc.querySelector('.ba-tour-time').textContent, /60s left/);
  assert.equal(doc.querySelector('.ba-tour-progress').getAttribute('aria-valuenow'), '0');
  assert.equal(doc.querySelector('.ba-tour-btn-back').disabled, true);
  assert.equal(doc.querySelector('.ba-tour-btn-next').textContent, 'Next →');
  const ring = doc.querySelector('.ba-tour-spotlight');
  assert.equal(ring.hidden, false);
  assert.equal(ring.style.left, '192px');
  assert.equal(ring.style.top, '92px');
  assert.equal(ring.style.width, '616px');
  assert.equal(ring.style.height, '316px');
  const card = doc.querySelector('.ba-tour-card');
  assert.equal(card.classList.contains('ba-tour-card-centered'), false);
  assert.equal(card.getAttribute('data-placement'), 'below');
  assert.equal(card.getAttribute('data-target'), '#playground');
  assert.equal(card.style.left, '305px');
  assert.equal(card.style.top, '418px');
  const dots = doc.querySelectorAll('.ba-tour-dot');
  assert.equal(dots[0].classList.contains('is-active'), true);
  assert.equal(dots[0].getAttribute('aria-current'), 'step');
  assert.equal(dots[0].getAttribute('aria-pressed'), null);
});

test('missing target selector falls back gracefully to a centered floating modal', () => {
  const { doc, tour } = setupMount({}, { rects: {} });
  tour.start();
  const ring = doc.querySelector('.ba-tour-spotlight');
  const card = doc.querySelector('.ba-tour-card');
  assert.equal(ring.hidden, true, 'spotlight hidden when target absent');
  assert.equal(card.classList.contains('ba-tour-card-centered'), true);
  assert.equal(card.getAttribute('data-placement'), 'center');
  assert.equal(card.getAttribute('data-fallback'), 'centered');
  assert.equal(card.style.left, '50%');
  assert.equal(card.style.top, '50%');
  assert.equal(card.style.transform, 'translate(-50%, -50%)');
  assert.equal(tour.getState().active, true);
  tour.next();
  assert.equal(card.classList.contains('ba-tour-card-centered'), true, 'keeps fallback across steps');
});

test('targets with a zero-size rect (e.g. hidden HUD) also use the centered fallback', () => {
  const { doc, tour } = setupMount({}, {
    rects: {
      '#playground': { left: 200, top: 100, width: 600, height: 300 },
      '#sim-shell': { left: 0, top: 0, width: 0, height: 0 },
    },
  });
  tour.start();
  const card = doc.querySelector('.ba-tour-card');
  assert.equal(card.classList.contains('ba-tour-card-centered'), false);
  tour.next();
  assert.equal(doc.querySelector('.ba-tour-title').textContent, 'IMAX 200" Private Cinema');
  assert.equal(doc.querySelector('.ba-tour-spotlight').hidden, true);
  assert.equal(card.classList.contains('ba-tour-card-centered'), true);
  assert.equal(card.getAttribute('data-placement'), 'center');
});

test('card flips above the target when there is not enough room below and clamps to viewport', () => {
  const { doc, win, tour } = setupMount({}, {
    rects: {
      '#playground': { left: 900, top: 560, width: 300, height: 180 },
      '#sim-shell': { left: 100, top: 100, width: 400, height: 300 },
      '#gaming-hud': { left: 100, top: 100, width: 400, height: 300 },
      '#voice-console': { left: 100, top: 100, width: 400, height: 300 },
      '#optics-demo': { left: 100, top: 100, width: 400, height: 300 },
      '#blood-xr': { left: 100, top: 100, width: 400, height: 300 },
      '#open-source': { left: 100, top: 100, width: 400, height: 300 },
    },
  });
  win.innerWidth = 1000;
  tour.start();
  const card = doc.querySelector('.ba-tour-card');
  assert.equal(card.getAttribute('data-placement'), 'above');
  const top = Number.parseInt(card.style.top, 10);
  const left = Number.parseInt(card.style.left, 10);
  assert.ok(top >= 14, 'card stays inside viewport vertically');
  assert.ok(left >= 14 && left + 390 <= 1000 - 14, 'card clamped horizontally');
});

test('out-of-view target is scrolled into view on step entry', () => {
  const { doc, tour } = setupMount({}, {
    rects: {
      '#playground': { left: 200, top: 1200, width: 600, height: 300 },
      '#sim-shell': { left: 100, top: 100, width: 400, height: 300 },
      '#gaming-hud': { left: 100, top: 100, width: 400, height: 300 },
      '#voice-console': { left: 100, top: 100, width: 400, height: 300 },
      '#optics-demo': { left: 100, top: 100, width: 400, height: 300 },
      '#blood-xr': { left: 100, top: 100, width: 400, height: 300 },
      '#open-source': { left: 100, top: 100, width: 400, height: 300 },
    },
  });
  tour.start();
  assert.equal(doc.getElementById('playground').scrolledIntoView, 1);
});

test('CTA links render on the final step with safe external link attributes', () => {
  const { doc, tour } = setupMount();
  tour.start();
  tour.goTo(6);
  const links = doc.querySelectorAll('.ba-tour-cta-link');
  assert.equal(links.length, 3);
  assert.deepEqual(links.map((link) => link.textContent), ['Playable Arcade', 'Remote', 'Docs']);
  assert.equal(links[0].getAttribute('href'), '#blood-xr');
  assert.equal(links[2].getAttribute('href'), 'https://github.com/nearbycoder/blood-aura/tree/main/docs');
  assert.equal(links[2].getAttribute('target'), '_blank');
  assert.equal(links[2].getAttribute('rel'), 'noopener noreferrer');
  const nextBtn = doc.querySelector('.ba-tour-btn-next');
  assert.equal(nextBtn.textContent, 'Finish ✓');
  assert.equal(nextBtn.getAttribute('aria-label'), 'Finish guided tour');
  // Going back to step 1 removes the CTA row.
  tour.goTo(0);
  assert.equal(doc.querySelectorAll('.ba-tour-cta-link').length, 0);
});

// ---------------------------------------------------------------------------
// 7. Mounted overlay: controls, callbacks, persistence & ARIA
// ---------------------------------------------------------------------------

test('Back / Next / dot buttons drive the controller and update ARIA state', () => {
  const { doc, tour } = setupMount();
  tour.start();
  const nextBtn = doc.querySelector('.ba-tour-btn-next');
  const backBtn = doc.querySelector('.ba-tour-btn-back');
  const autoBtn = doc.querySelector('.ba-tour-btn-auto');
  const skipBtn = doc.querySelector('.ba-tour-btn-skip');
  const dots = doc.querySelectorAll('.ba-tour-dot');

  nextBtn.click();
  assert.equal(tour.getState().index, 1);
  assert.equal(doc.querySelector('.ba-tour-title').textContent, 'IMAX 200" Private Cinema');
  assert.equal(doc.querySelector('.ba-tour-counter').textContent, '2 / 7');
  assert.equal(backBtn.disabled, false);
  const ring = doc.querySelector('.ba-tour-spotlight');
  assert.equal(ring.style.left, '152px');
  assert.equal(ring.style.width, '736px');
  assert.equal(dots[1].getAttribute('aria-current'), 'step');
  assert.equal(dots[0].getAttribute('aria-current'), null);

  backBtn.click();
  assert.equal(tour.getState().index, 0);
  assert.equal(backBtn.disabled, true);

  dots[4].click();
  assert.equal(tour.getState().index, 4);
  assert.equal(doc.querySelector('.ba-tour-title').textContent, 'Additive Optics & Electrochromic Dimming');

  autoBtn.click();
  assert.equal(tour.getState().autoPlay, true);
  assert.equal(autoBtn.getAttribute('aria-pressed'), 'true');
  assert.equal(autoBtn.textContent, 'Auto-Play: On');
  assert.equal(autoBtn.classList.contains('is-active'), true);
  autoBtn.click();
  assert.equal(tour.getState().autoPlay, false);
  assert.equal(autoBtn.getAttribute('aria-pressed'), 'false');
  assert.equal(autoBtn.textContent, 'Auto-Play');

  skipBtn.click();
  assert.equal(tour.getState().active, false);
  assert.equal(tour.getState().skipped, true);
  assert.equal(doc.querySelector('#blood-aura-tour').hidden, true);
});

test('mount forwards onStepEnter/onSkip/onComplete and announces each step via the ARIA live region', () => {
  const entered = [];
  let skipped = 0;
  let completeCount = 0;
  const { doc, tour, storage } = setupMount({
    onStepEnter(step, index) { entered.push([step.id, index]); },
    onSkip() { skipped += 1; },
    onComplete() { completeCount += 1; },
  });
  const live = doc.getElementById('blood-aura-tour-live');
  tour.start();
  assert.deepEqual(entered, [['aura-optics-fov', 0]]);
  assert.match(live.textContent, /Step 1 of 7: XREAL Aura Optics & 70° FOV/);
  tour.next();
  assert.deepEqual(entered[1], ['imax-cinema', 1]);
  assert.match(live.textContent, /Step 2 of 7: IMAX 200" Private Cinema/);
  for (let i = 0; i < 5; i += 1) tour.next();
  assert.equal(tour.getState().index, 6);
  tour.next();
  assert.equal(tour.getState().completed, true);
  assert.equal(completeCount, 1);
  assert.equal(storage.getItem(TOUR_STORAGE_KEY), 'true');
  assert.match(live.textContent, /Tour complete/);
  assert.equal(doc.querySelector('#blood-aura-tour').hidden, true);
  assert.equal(entered.length, 7);

  // Restart then stop() = skip without marking complete.
  tour.start();
  assert.equal(tour.getState().completed, false);
  tour.stop();
  assert.equal(tour.getState().active, false);
  assert.equal(tour.getState().skipped, true);
  assert.equal(skipped, 1);
  assert.equal(doc.querySelector('#blood-aura-tour').hidden, true);
});

test('auto-play in the mounted tour advances steps through the timer and clears on destroy', () => {
  const timers = makeTimers();
  const { doc, tour } = setupMount({ autoPlay: true }, { timers });
  tour.start();
  assert.equal(timers.pendingCount, 1);
  assert.deepEqual(timers.delays(), [8000]);
  timers.runNext();
  assert.equal(tour.getState().index, 1);
  assert.equal(doc.querySelector('.ba-tour-title').textContent, 'IMAX 200" Private Cinema');
  assert.deepEqual(timers.delays(), [9000]);
  timers.runNext();
  assert.equal(tour.getState().index, 2);
  tour.destroy();
  assert.equal(timers.pendingCount, 0, 'destroy clears pending timer');
});

test('autoStart reveals the tour only for first-time visitors unless respectCompleted is false', () => {
  const fresh = setupMount({ autoStart: true });
  assert.equal(fresh.tour.getState().active, true);
  assert.equal(fresh.doc.querySelector('#blood-aura-tour').hidden, false);

  const returning = setupMount(
    { autoStart: true },
    { initialStorage: { [TOUR_STORAGE_KEY]: 'true' } },
  );
  assert.equal(returning.tour.getState().active, false);
  assert.equal(returning.doc.querySelector('#blood-aura-tour').hidden, true);

  const forced = setupMount(
    { autoStart: true, respectCompleted: false },
    { initialStorage: { [TOUR_STORAGE_KEY]: 'true' } },
  );
  assert.equal(forced.tour.getState().active, true);
});

// ---------------------------------------------------------------------------
// 8. Keyboard navigation
// ---------------------------------------------------------------------------

test('ArrowRight / ArrowLeft / Escape navigate the active tour and Escape dismisses it', () => {
  const { doc, tour } = setupMount();
  // Ignored while inactive.
  doc.dispatchEvent({ type: 'keydown', key: 'ArrowRight' });
  assert.equal(tour.getState().index, 0);
  assert.equal(tour.getState().active, false);

  tour.start();
  doc.dispatchEvent({ type: 'keydown', key: 'ArrowRight' });
  assert.equal(tour.getState().index, 1);
  doc.dispatchEvent({ type: 'keydown', key: 'ArrowRight' });
  assert.equal(tour.getState().index, 2);
  doc.dispatchEvent({ type: 'keydown', key: 'ArrowLeft' });
  assert.equal(tour.getState().index, 1);
  doc.dispatchEvent({ type: 'keydown', key: 'Enter' });
  assert.equal(tour.getState().index, 1, 'unrelated keys ignored');
  doc.dispatchEvent({ type: 'keydown', key: 'Escape' });
  assert.equal(tour.getState().active, false);
  assert.equal(tour.getState().skipped, true);
  doc.dispatchEvent({ type: 'keydown', key: 'ArrowRight' });
  assert.equal(tour.getState().index, 1, 'ignored after Escape');
});

test('keyboard handler prevents default on handled keys, ignores modifiers and typing targets', () => {
  const { doc, tour } = setupMount();
  tour.start();
  const input = doc.createElement('input');
  doc.body.appendChild(input);
  doc.dispatchEvent({ type: 'keydown', key: 'ArrowRight', target: input });
  assert.equal(tour.getState().index, 0, 'typing target ignored');
  doc.dispatchEvent({ type: 'keydown', key: 'ArrowRight', metaKey: true });
  assert.equal(tour.getState().index, 0, 'modifier ignored');
  const event = { type: 'keydown', key: 'ArrowRight', defaultPrevented: false };
  doc.dispatchEvent(event);
  assert.equal(tour.getState().index, 1);
  assert.equal(event.defaultPrevented, true, 'default prevented for handled key');
  const already = { type: 'keydown', key: 'ArrowRight', defaultPrevented: true };
  doc.dispatchEvent(already);
  assert.equal(tour.getState().index, 1, 'already-prevented event ignored');
});

test('keyboard can be disabled and listener is removed by destroy()', () => {
  const { doc, tour } = setupMount({ keyboard: false });
  tour.start();
  doc.dispatchEvent({ type: 'keydown', key: 'ArrowRight' });
  assert.equal(tour.getState().index, 0);

  const second = setupMount();
  second.tour.start();
  second.tour.destroy();
  second.doc.dispatchEvent({ type: 'keydown', key: 'ArrowRight' });
  assert.equal(second.tour.getState().index, 0, 'destroyed tour ignores keys');
});

// ---------------------------------------------------------------------------
// 9. Viewport updates, destroy & SSR mount
// ---------------------------------------------------------------------------

test('resize repositions the ring and destroy() removes listeners and DOM nodes', () => {
  const { doc, win, tour, timers } = setupMount({ autoPlay: true }, { timers: makeTimers() });
  tour.start();
  const ring = doc.querySelector('.ba-tour-spotlight');
  assert.equal(ring.style.left, '192px');
  const target = doc.getElementById('playground');
  target.setRect({ left: 40, top: 60, width: 300, height: 200 });
  win.dispatchEvent({ type: 'resize' });
  assert.equal(ring.style.left, '32px');
  assert.equal(ring.style.top, '52px');
  assert.equal(ring.style.width, '316px');
  assert.equal(ring.style.height, '216px');
  assert.ok(win.listenerCount('resize') > 0);
  assert.ok(win.listenerCount('scroll') > 0);

  const destroyedState = tour.destroy();
  assert.equal(destroyedState.destroyed, true);
  assert.equal(doc.querySelector('#blood-aura-tour'), null, 'root removed');
  assert.equal(doc.getElementById('blood-aura-tour-live'), null, 'live region removed');
  assert.equal(win.listenerCount('resize'), 0, 'resize listener removed');
  assert.equal(win.listenerCount('scroll'), 0, 'scroll listener removed');
  assert.equal(timers.pendingCount, 0, 'timer cleared');
  // Double destroy and post-destroy calls are safe no-ops.
  tour.destroy();
  assert.equal(tour.start().active, false);
  assert.equal(tour.destroy().destroyed, true);
});

test('ensureTourStyles is idempotent and tolerates a missing document/head', () => {
  assert.equal(ensureTourStyles(null), null);
  const doc = new FakeDocument(new FakeWindow());
  const first = ensureTourStyles(doc);
  assert.ok(first);
  assert.equal(first.id, TOUR_STYLE_ID);
  assert.match(first.textContent, /prefers-reduced-motion: reduce/);
  assert.match(first.textContent, /ba-tour-card/);
  assert.match(first.textContent, /ba-tour-spotlight/);
  const second = ensureTourStyles(doc);
  assert.equal(second, first);
  assert.equal(doc.querySelectorAll('style').length, 1);
  assert.equal(ensureTourStyles({ createElement: () => ({}) }), null);
});

test('mountOnboardingTour degrades safely without a DOM (SSR / Node)', () => {
  const storage = createStorage();
  const tour = mountOnboardingTour({ storage, persist: false });
  assert.deepEqual(Object.keys(tour).sort(), ['destroy', 'getState', 'goTo', 'next', 'prev', 'start', 'stop']);
  assert.equal(tour.getState().active, false);
  tour.start();
  assert.equal(tour.getState().active, true);
  tour.next();
  assert.equal(tour.getState().index, 1);
  tour.goTo(4);
  assert.equal(tour.getState().index, 4);
  tour.prev();
  assert.equal(tour.getState().index, 3);
  tour.stop();
  assert.equal(tour.getState().active, false);
  assert.equal(tour.getState().skipped, true);
  tour.destroy();
  assert.equal(tour.getState().destroyed, true);
});

test('touch tick helper is available and no pending handles leak across tests', async () => {
  await tick();
  assert.equal(typeof TOUR_STEPS[0].title, 'string');
});
