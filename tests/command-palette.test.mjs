// Blood Aura — Cmd+K / Ctrl+K Spatial Spotlight Command Palette tests.
// Covers: module syntax/headless hygiene, fuzzy scoring (exact, prefix,
// acronyms, subsequence, keyword boost), curated 79-item catalog across 5
// groups, recency-aware ranking & group headers, accessible dialog/combobox/
// listbox markup, keyboard navigation, action dispatch, recent storage guards
// and clean listener removal on destroy().

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { COMMAND_NAMES } from '../site/js/protocol-data.js';
import {
  PALETTE_GROUPS,
  PALETTE_GROUP_ORDER,
  MAX_RECENT_ACTIONS,
  COMMAND_PALETTE_STYLE_ID,
  COMMAND_PALETTE_CSS,
  normalizePaletteText,
  scoreFuzzyMatch,
  buildDefaultPaletteItems,
  searchPaletteItems,
  groupPaletteResults,
  buildCommandPaletteMarkup,
  isTypingTarget,
  ensureCommandPaletteStyles,
  mountCommandPalette,
} from '../site/js/command-palette.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/command-palette.js');
const TEST_PATH = join(ROOT, 'tests/command-palette.test.mjs');
const jsSource = readFileSync(JS_PATH, 'utf8');

/* ── Lightweight DOM test double ─────────────────────────────────────────── */

class MockNode {
  constructor(tag, doc) {
    this.tagName = String(tag).toUpperCase();
    this.nodeName = this.tagName;
    this.ownerDocument = doc;
    this.children = [];
    this.parentNode = null;
    this.attrs = new Map();
    this.listeners = new Map();
    this.className = '';
    this.id = '';
    this.hidden = false;
    this.value = '';
    this.innerHTML = '';
    this.textContent = '';
    this.style = {};
    this.dataset = {};
    this.focused = false;
  }

  setAttribute(key, value) {
    const text = String(value);
    this.attrs.set(key, text);
    if (key === 'id') this.id = text;
    if (key === 'class') this.className = text;
    if (key === 'hidden') this.hidden = true;
  }

  getAttribute(key) {
    if (key === 'id') return this.id || null;
    if (key === 'class') return this.className || null;
    return this.attrs.has(key) ? this.attrs.get(key) : null;
  }

  removeAttribute(key) {
    this.attrs.delete(key);
    if (key === 'hidden') this.hidden = false;
  }

  addEventListener(type, fn) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    const list = this.listeners.get(type);
    if (!list.includes(fn)) list.push(fn);
  }

  removeEventListener(type, fn) {
    const list = this.listeners.get(type);
    if (!list) return;
    const index = list.indexOf(fn);
    if (index >= 0) list.splice(index, 1);
  }

  dispatchEvent(event) {
    if (!event || typeof event !== 'object') return true;
    if (!event.target) event.target = this;
    event.currentTarget = this;
    if (typeof event.preventDefault !== 'function') {
      event.defaultPrevented = false;
      event.preventDefault = function preventDefault() {
        this.defaultPrevented = true;
      };
    }
    event.stopPropagation = event.stopPropagation || function stopPropagation() {};
    const list = (this.listeners.get(event.type) || []).slice();
    for (const fn of list) fn.call(this, event);
    return !event.defaultPrevented;
  }

  appendChild(child) {
    if (child.parentNode && typeof child.parentNode.removeChild === 'function') {
      child.parentNode.removeChild(child);
    }
    child.parentNode = this;
    this.children.push(child);
    return child;
  }

  removeChild(child) {
    const index = this.children.indexOf(child);
    if (index >= 0) this.children.splice(index, 1);
    child.parentNode = null;
    return child;
  }

  remove() {
    if (this.parentNode) this.parentNode.removeChild(this);
  }

  focus() {
    this.focused = true;
    if (this.ownerDocument) this.ownerDocument.activeElement = this;
  }

  blur() {
    this.focused = false;
  }

  click() {
    this.dispatchEvent({ type: 'click', target: this });
  }

  closest(selector) {
    if (selector === '[data-cp-backdrop]' && this.getAttribute('data-cp-backdrop') !== null) return this;
    if (selector === '[data-cp-item]' && this.getAttribute('data-cp-item') !== null) return this;
    return this.parentNode && typeof this.parentNode.closest === 'function' ? this.parentNode.closest(selector) : null;
  }

  querySelector() {
    return null;
  }

  querySelectorAll() {
    return [];
  }

  findById(id) {
    if (this.id === id) return this;
    for (const child of this.children) {
      const found = child.findById ? child.findById(id) : null;
      if (found) return found;
    }
    return null;
  }
}

function createMockDocument() {
  const doc = {
    listeners: new Map(),
    activeElement: null,
    createElement(tag) {
      return new MockNode(tag, doc);
    },
    createTextNode(text) {
      const node = new MockNode('#text', doc);
      node.textContent = String(text);
      return node;
    },
    getElementById(id) {
      return doc.documentElement.findById(id);
    },
    querySelector() {
      return null;
    },
    addEventListener(type, fn) {
      if (!doc.listeners.has(type)) doc.listeners.set(type, []);
      const list = doc.listeners.get(type);
      if (!list.includes(fn)) list.push(fn);
    },
    removeEventListener(type, fn) {
      const list = doc.listeners.get(type);
      if (!list) return;
      const index = list.indexOf(fn);
      if (index >= 0) list.splice(index, 1);
    },
    dispatchEvent(event) {
      if (!event) return true;
      if (!event.target) event.target = doc.body;
      if (typeof event.preventDefault !== 'function') {
        event.defaultPrevented = false;
        event.preventDefault = function preventDefault() {
          this.defaultPrevented = true;
        };
      }
      const list = (doc.listeners.get(event.type) || []).slice();
      for (const fn of list) fn.call(doc, event);
      return !event.defaultPrevented;
    },
    listenerCount(type) {
      return (doc.listeners.get(type) || []).length;
    },
  };
  doc.documentElement = new MockNode('html', doc);
  doc.head = new MockNode('head', doc);
  doc.body = new MockNode('body', doc);
  doc.documentElement.appendChild(doc.head);
  doc.documentElement.appendChild(doc.body);
  doc.activeElement = doc.body;
  doc.defaultView = {
    localStorage: null,
    location: { href: '' },
    open() {},
  };
  return doc;
}

function keydown(doc, key, extra = {}) {
  const event = {
    type: 'keydown',
    key,
    code: extra.code || '',
    metaKey: Boolean(extra.metaKey),
    ctrlKey: Boolean(extra.ctrlKey),
    altKey: Boolean(extra.altKey),
    target: extra.target || doc.body,
    isComposing: false,
    preventDefault() {
      this.defaultPrevented = true;
    },
  };
  doc.dispatchEvent(event);
  return event;
}

function typeInPalette(doc, paletteInput, value) {
  paletteInput.value = value;
  paletteInput.dispatchEvent({ type: 'input', target: paletteInput });
}

function clickItem(root, index, id = '') {
  const itemTarget = {
    closest(selector) {
      if (selector !== '[data-cp-item]') return null;
      return {
        getAttribute(key) {
          if (key === 'data-cp-index') return String(index);
          if (key === 'data-cp-id') return id;
          return null;
        },
      };
    },
  };
  root.dispatchEvent({ type: 'click', target: itemTarget });
}

function clickBackdrop(root, backdrop) {
  root.dispatchEvent({ type: 'click', target: backdrop });
}

/* ── 1. File ownership, syntax & module hygiene ─────────────────────────── */

test('owned files exist, are substantive and pass node --check', () => {
  assert.ok(existsSync(JS_PATH), 'command-palette.js exists');
  assert.ok(existsSync(TEST_PATH), 'command-palette.test.mjs exists');
  assert.ok(statSync(JS_PATH).size > 20000, 'command-palette.js should contain the full widget');
  assert.ok(jsSource.length > 20000);
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || result.stdout);
});

test('module imports in Node without a DOM and has no top-level DOM access', () => {
  assert.equal(typeof globalThis.document, 'undefined');
  assert.equal(typeof globalThis.window, 'undefined');
  assert.match(jsSource, /export function mountCommandPalette\(options = \{\}\)/);
  assert.match(jsSource, /export default mountCommandPalette/);
  assert.match(jsSource, /export function scoreFuzzyMatch\(/);
  assert.match(jsSource, /export function buildDefaultPaletteItems\(/);
  assert.match(jsSource, /export function searchPaletteItems\(/);
});

test('mountCommandPalette is defensive without a document', () => {
  assert.equal(mountCommandPalette(), null);
  assert.equal(mountCommandPalette({}), null);
  assert.equal(mountCommandPalette({ document: null }), null);
});

/* ── 2. Fuzzy scoring engine ─────────────────────────────────────────────── */

test('normalizePaletteText lowercases, strips diacritics and collapses whitespace', () => {
  assert.equal(normalizePaletteText('  Café   AURA  '), 'cafe aura');
  assert.equal(normalizePaletteText(null), '');
  assert.equal(normalizePaletteText(undefined), '');
});

test('scoreFuzzyMatch returns 0 for empty queries and non-matches', () => {
  assert.equal(scoreFuzzyMatch('', 'IMAX Cinema'), 0);
  assert.equal(scoreFuzzyMatch('   ', 'IMAX Cinema'), 0);
  assert.equal(scoreFuzzyMatch('zzzz', 'IMAX Cinema'), 0);
  assert.equal(scoreFuzzyMatch('qqq', 'TrackIR Demo'), 0);
  assert.equal(scoreFuzzyMatch('imx', ''), 0);
});

test('exact matches outrank prefix, acronym and subsequence matches', () => {
  const exact = scoreFuzzyMatch('IMAX Cinema', 'IMAX Cinema');
  const prefix = scoreFuzzyMatch('IMAX', 'IMAX Cinema');
  const wordPrefix = scoreFuzzyMatch('cine', 'IMAX Cinema');
  const subsequence = scoreFuzzyMatch('imcn', 'IMAX Cinema');
  assert.equal(exact, 1000);
  assert.ok(prefix > wordPrefix, `prefix ${prefix} should beat word prefix ${wordPrefix}`);
  assert.ok(wordPrefix > subsequence, `word prefix ${wordPrefix} should beat subsequence ${subsequence}`);
  assert.ok(subsequence > 0);
});

test('word-boundary acronym matching handles IMAX and TrackIR examples', () => {
  const imx = scoreFuzzyMatch('imx', 'IMAX Cinema');
  const td = scoreFuzzyMatch('td', 'TrackIR Demo');
  assert.ok(imx > 0, '"imx" matches "IMAX Cinema"');
  assert.ok(td > 0, '"td" matches "TrackIR Demo"');
  assert.ok(td >= 700, `"td" exact initials should be a strong acronym match (got ${td})`);
  assert.ok(imx >= 600, `"imx" boundary acronym should be strong (got ${imx})`);
  assert.ok(td > scoreFuzzyMatch('td', 'Totally Unrelated Target'));
  // Boundaried acronym should beat an arbitrary internal subsequence.
  assert.ok(td > scoreFuzzyMatch('td', 'Saturday Detour'));
  assert.ok(imx > scoreFuzzyMatch('imx', 'A mixed extra string'));
});

test('subsequence matching rewards consecutive and word-boundary characters', () => {
  const strong = scoreFuzzyMatch('arc', 'Arcade');
  const spread = scoreFuzzyMatch('acd', 'A very long cinematic demo');
  assert.ok(strong > spread);
  assert.ok(spread > 0);
  assert.ok(scoreFuzzyMatch('bldhnt', 'Blood Hunt') > 0);
});

test('multi-word queries require all tokens and rank phrase matches highest', () => {
  const phrase = scoreFuzzyMatch('blood hunt', 'Blood Hunt');
  const tokens = scoreFuzzyMatch('blood hunt', 'Blood Hunt Arena');
  assert.equal(phrase, 1000);
  assert.ok(tokens > 0);
  assert.ok(phrase > tokens);
  assert.equal(scoreFuzzyMatch('blood zzz', 'Blood Hunt'), 0);
});

test('keyword boosts surface item keyword matches', () => {
  const item = {
    title: 'Blood Hunt',
    keywords: ['wave survival', 'crimson nebula', '120 Hz panic'],
  };
  assert.ok(scoreFuzzyMatch('wave', item) > 0, 'keyword match');
  assert.ok(scoreFuzzyMatch('wave', item) > scoreFuzzyMatch('wave', 'Blood Hunt'));
  assert.ok(scoreFuzzyMatch('nebula', item) > 0);
  assert.equal(scoreFuzzyMatch('zzzz', item), 0);
  // String-array targets return the best element score.
  assert.equal(scoreFuzzyMatch('imx', ['TrackIR Demo', 'IMAX Cinema']), scoreFuzzyMatch('imx', 'IMAX Cinema'));
});

test('object targets score title, label, subtitle and id without throwing on sparse input', () => {
  const item = { label: 'Playable XR Arcade', subtitle: '9 WASM worlds', id: 'page-arcade' };
  assert.equal(scoreFuzzyMatch('arcade', { label: 'Playable XR Arcade' }), scoreFuzzyMatch('arcade', 'Playable XR Arcade'));
  assert.ok(scoreFuzzyMatch('playable', item) > 0);
  assert.ok(scoreFuzzyMatch('wasm', item) > 0);
  assert.ok(scoreFuzzyMatch('page arcade', item) > 0);
  assert.equal(scoreFuzzyMatch('imax', { title: '', keywords: [] }), 0);
});

/* ── 3. Curated catalog ──────────────────────────────────────────────────── */

test('buildDefaultPaletteItems returns 50+ fresh items across exactly 5 groups', () => {
  const items = buildDefaultPaletteItems();
  assert.ok(Array.isArray(items));
  assert.ok(items.length >= 50, `expected 50+ items, got ${items.length}`);
  assert.equal(items.length, 79);
  const ids = items.map((item) => item.id);
  assert.equal(new Set(ids).size, ids.length, 'all ids are unique');
  const groups = new Set(items.map((item) => item.group));
  assert.deepEqual(Array.from(groups).sort(), [...PALETTE_GROUP_ORDER].sort());
  assert.deepEqual(PALETTE_GROUP_ORDER, [
    'Spatial Modes',
    'Blood XR 12 Worlds',
    'Voice Commands',
    'Interactive Labs',
    'Pages & Docs',
  ]);
  for (const item of items) {
    assert.ok(item.id);
    assert.ok(item.title);
    assert.equal(item.label, item.title);
    assert.ok(Array.isArray(item.keywords));
    assert.ok(item.action && typeof item.action.type === 'string');
    assert.ok(item.subtitle.length > 0);
  }
  // Every call returns fresh, independently mutable objects.
  const second = buildDefaultPaletteItems();
  assert.notEqual(items, second);
  assert.notEqual(items[0], second[0]);
  items[0].title = 'mutated';
  assert.notEqual(second[0].title, 'mutated');
});

test('Spatial Modes group contains all 5 named modes with protocol-compatible ids', () => {
  const items = buildDefaultPaletteItems();
  const modes = items.filter((item) => item.group === PALETTE_GROUPS.MODES);
  assert.equal(modes.length, 5);
  assert.deepEqual(
    modes.map((item) => item.title),
    ['Everyday Horizon', 'Studio Focus', 'IMAX Cinema', 'Hyper Gaming', 'Zen Ambient'],
  );
  assert.deepEqual(
    modes.map((item) => item.action.modeId),
    ['command_center', 'focus_pod', 'imax_cinema', 'hyper_gaming', 'spatial_party'],
  );
  assert.ok(modes.every((item) => item.action.type === 'mode'));
  // Legacy protocol names remain searchable as aliases.
  const byKeyword = searchPaletteItems(items, 'command center', { limit: 5 });
  assert.equal(byKeyword[0].title, 'Everyday Horizon');
});

test('Blood XR 12 Worlds group has all 12 compiled WASM worlds linking to arcade.html', () => {
  const items = buildDefaultPaletteItems();
  const worlds = items.filter((item) => item.group === PALETTE_GROUPS.WORLDS);
  assert.equal(worlds.length, 12);
  const expectedIds = [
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
  assert.deepEqual(worlds.map((item) => item.worldId), expectedIds);
  const titlesById = Object.fromEntries(worlds.map((world) => [world.worldId, world.title]));
  assert.equal(titlesById['aura-earth'], 'Aura Earth Globe');
  assert.equal(titlesById['aura-synth'], 'Aura Synth Modular');
  assert.equal(titlesById['aura-studio3d'], 'Aura Studio 3D');
  for (const world of worlds) {
    assert.equal(world.href, `./arcade.html?world=${world.worldId}`);
    assert.equal(world.action.type, 'world');
    assert.equal(world.action.href, world.href);
    assert.equal(world.worldId, world.action.worldId);
  }
});

test('Voice Commands group covers all 24 spatial commands with runnable examples', () => {
  const items = buildDefaultPaletteItems();
  const voices = items.filter((item) => item.group === PALETTE_GROUPS.VOICE);
  assert.equal(voices.length, 24);
  const covered = voices.map((item) => item.action.commandName).sort();
  assert.deepEqual(covered, [...COMMAND_NAMES].sort());
  for (const voice of voices) {
    assert.equal(voice.action.type, 'voice');
    assert.ok(voice.action.command.length > 3, `${voice.id} has a natural-language example`);
    assert.equal(voice.command, voice.action.command);
    assert.equal(voice.runnable, true);
    assert.ok(voice.keywords.includes(voice.action.commandName));
  }
});

test('Interactive Labs group jumps to lab tabs and Pages & Docs has required destinations', () => {
  const items = buildDefaultPaletteItems();
  const labs = items.filter((item) => item.group === PALETTE_GROUPS.LABS);
  assert.equal(labs.length, 26);
  for (const lab of labs) {
    assert.equal(lab.action.type, 'lab');
    assert.ok(lab.tab);
    assert.equal(lab.tab, lab.action.tab);
    assert.ok(lab.href.includes('#'));
    assert.ok(lab.keywords.includes(lab.tab));
  }
  const trackir = labs.find((lab) => lab.tab === 'trackir');
  assert.ok(trackir);
  assert.equal(trackir.title, 'TrackIR Demo');

  const newWebXrLabs = {
    'globe-earth': 'Globe Earth Lab',
    'modular-synth': 'Modular Synth Lab',
    'voxel-sculpt': 'Voxel Sculpt Lab',
    'mindmap-notes': 'Mindmap Notes Lab',
    'copresence-room': 'Copresence Room Lab',
    'perf-profiler': 'Perf Profiler Lab',
  };
  for (const [labId, title] of Object.entries(newWebXrLabs)) {
    const lab = labs.find((entry) => entry.tab === labId);
    assert.ok(lab, `${labId} lab is in the palette catalog`);
    assert.equal(lab.id, `lab-${labId}`);
    assert.equal(lab.title, title);
    assert.equal(lab.href, `./index.html#lab=${labId}`);
    assert.equal(lab.action.href, lab.href);
    assert.ok(lab.keywords.includes(labId));
  }

  const pages = items.filter((item) => item.group === PALETTE_GROUPS.PAGES);
  assert.equal(pages.length, 12);
  const byTitle = Object.fromEntries(pages.map((page) => [page.title, page]));
  assert.ok(byTitle.Simulator);
  assert.match(byTitle.Simulator.href, /#playground$/);
  assert.equal(byTitle['Playable XR Arcade'].href, './arcade.html');
  assert.equal(byTitle['Compute Puck Remote'].href, './remote.html');
  assert.equal(byTitle['Architecture Docs'].href, './docs.html');
  assert.equal(byTitle['GitHub Repo'].href, 'https://github.com/nearbycoder/blood-aura');
  assert.ok(byTitle['GitHub Repo'].external);
  assert.equal(byTitle['40 Live Feature Demos'].href, './index.html#video-library');
  assert.equal(byTitle['40 Live Feature Demos'].action.type, 'page');
  assert.equal(byTitle['16-Chapter Demo Reel'].href, './index.html#demo-reel-mount');
  assert.equal(byTitle['16-Chapter Demo Reel'].action.type, 'page');
});

/* ── 4. searchPaletteItems ranking, recency & groups ─────────────────────── */

test('empty query returns 12 items by default, with group headers and recents first', () => {
  const items = buildDefaultPaletteItems();
  const results = searchPaletteItems(items, '', { limit: 12, recentIds: ['world-aura-zen', 'lab-trackir-demo'] });
  assert.equal(results.length, 12);
  assert.equal(results[0].id, 'world-aura-zen');
  assert.equal(results[1].id, 'lab-trackir-demo');
  assert.equal(results[0].recent, true);
  assert.equal(results[1].recent, true);
  assert.equal(results[2].recent, false);
  assert.equal(results[0].groupStart, true);
  assert.ok(Array.isArray(results.groups));
  assert.ok(results.groups.length >= 1);
  assert.equal(results.groups.flatMap((group) => group.items).length, 12);
  assert.equal(results.groups[0].label, results[0].group);
  assert.equal(results.totalMatches, items.length);
  assert.equal(groupPaletteResults(results).length, results.groups.length);

  const plain = searchPaletteItems(items, '');
  assert.equal(plain.length, 12);
  assert.equal(plain[0].group, PALETTE_GROUPS.MODES);
  assert.equal(plain[0].title, 'Everyday Horizon');
  assert.equal(plain.filter((item) => item.groupStart).length, plain.groups.length);
});

test('empty-query recency order respects recents order, deduplicates and ignores unknown ids', () => {
  const items = buildDefaultPaletteItems();
  const results = searchPaletteItems(items, '', {
    recentIds: ['page-docs', 'missing-id', 'mode-imax-cinema', 'page-docs'],
    limit: 5,
  });
  assert.deepEqual(results.slice(0, 2).map((item) => item.id), ['page-docs', 'mode-imax-cinema']);
  assert.equal(new Set(results.map((item) => item.id)).size, results.length);
  assert.ok(!results.some((item) => item.id === 'missing-id'));
});

test('non-empty query ranks fuzzy matches and supports acronym lookup', () => {
  const items = buildDefaultPaletteItems();
  const imx = searchPaletteItems(items, 'imx', { limit: 8 });
  assert.ok(imx.length > 0);
  const imaxTop = imx.find((item) => item.title === 'IMAX Cinema');
  assert.ok(imaxTop, 'IMAX Cinema appears in imx results');
  assert.equal(imx[0].title, 'IMAX Cinema');

  const td = searchPaletteItems(items, 'td', { limit: 8 });
  assert.ok(td.length > 0);
  assert.equal(td[0].title, 'TrackIR Demo');

  const arcade = searchPaletteItems(items, 'arcade', { limit: 8 });
  assert.ok(arcade.length > 0);
  assert.equal(arcade[0].title, 'Playable XR Arcade');
  assert.equal(arcade[0].href, './arcade.html');

  const docs = searchPaletteItems(items, 'docs', { limit: 8 });
  assert.equal(docs[0].title, 'Architecture Docs');
  assert.ok(docs.some((item) => item.href === './docs.html'));

  const remote = searchPaletteItems(items, 'remote', { limit: 8 });
  assert.ok(remote.some((item) => item.href === './remote.html'));
});

test('search matches keywords, subtitles and commands, not only titles', () => {
  const items = buildDefaultPaletteItems();
  const nebula = searchPaletteItems(items, 'nebula', { limit: 10 });
  assert.ok(nebula.some((item) => item.title === 'Make the scene a crimson nebula'));
  const wasm = searchPaletteItems(items, 'wasm', { limit: 20 });
  assert.ok(wasm.some((item) => item.title === 'Playable XR Arcade'));
  assert.ok(wasm.some((item) => item.group === PALETTE_GROUPS.WORLDS));
  const pkce = searchPaletteItems(items, 'pkce', { limit: 10 });
  assert.ok(pkce.some((item) => item.title === 'OpenAI PKCE Handshake'));
});

test('new worlds, WebXR labs and demo quick jumps are fuzzy-searchable', () => {
  const items = buildDefaultPaletteItems();
  const exactEntries = [
    ['Aura Earth Globe', 'world-aura-earth'],
    ['Aura Synth Modular', 'world-aura-synth'],
    ['Aura Studio 3D', 'world-aura-studio3d'],
    ['Globe Earth Lab', 'lab-globe-earth'],
    ['Modular Synth Lab', 'lab-modular-synth'],
    ['Voxel Sculpt Lab', 'lab-voxel-sculpt'],
    ['Mindmap Notes Lab', 'lab-mindmap-notes'],
    ['Copresence Room Lab', 'lab-copresence-room'],
    ['Perf Profiler Lab', 'lab-perf-profiler'],
    ['40 Live Feature Demos', 'page-video-library'],
    ['16-Chapter Demo Reel', 'page-demo-reel'],
  ];
  for (const [query, expectedId] of exactEntries) {
    const results = searchPaletteItems(items, query, { limit: 12 });
    assert.ok(results.length > 0, `${query} returns matches`);
    assert.equal(results[0].id, expectedId, `${query} ranks ${expectedId} first`);
  }
  for (const [query, expectedId] of [
    ['globe-earth', 'lab-globe-earth'],
    ['modular-synth', 'lab-modular-synth'],
    ['voxel-sculpt', 'lab-voxel-sculpt'],
    ['mindmap-notes', 'lab-mindmap-notes'],
    ['copresence-room', 'lab-copresence-room'],
    ['perf-profiler', 'lab-perf-profiler'],
    ['video library', 'page-video-library'],
    ['demo reel', 'page-demo-reel'],
    ['aura earth', 'world-aura-earth'],
    ['modular synthesizer', 'world-aura-synth'],
    ['voxel sculptor', 'world-aura-studio3d'],
  ]) {
    const results = searchPaletteItems(items, query, { limit: 12 });
    assert.ok(results.some((item) => item.id === expectedId), `${query} finds ${expectedId}`);
  }
});

test('recency boost breaks equal-score ties and lifts recent matches', () => {
  const custom = [
    { id: 'a', title: 'Alpha One', group: 'Group A' },
    { id: 'b', title: 'Alpha One', group: 'Group B' },
    { id: 'c', title: 'Alpha Two', group: 'Group A' },
  ];
  const plain = searchPaletteItems(custom, 'alpha', { limit: 5 });
  assert.equal(plain[0].id, 'a');
  assert.equal(plain[0].recent, false);

  const recent = searchPaletteItems(custom, 'alpha', { limit: 5, recentIds: ['b'] });
  assert.equal(recent[0].id, 'b');
  assert.equal(recent[0].recent, true);
  assert.ok(recent[0].recentBoost > 0);
  assert.equal(recent[0].score, recent[0].baseScore + recent[0].recentBoost);
  assert.equal(recent[0].item, custom[1], 'result preserves reference to source item');
});

test('search respects limit, returns empty for no matches and works with bad inputs', () => {
  const items = buildDefaultPaletteItems();
  assert.equal(searchPaletteItems(items, 'aura', { limit: 3 }).length, 3);
  assert.equal(searchPaletteItems(items, 'aura', { limit: 1 }).length, 1);
  assert.equal(searchPaletteItems(items, 'aura', { limit: 0 }).length, 0);
  const none = searchPaletteItems(items, 'zzzzzz-no-match');
  assert.equal(none.length, 0);
  assert.deepEqual(none.groups, []);
  assert.equal(searchPaletteItems(null, 'aura').length, 0);
  assert.equal(searchPaletteItems([null, 42, { id: 'x', title: 'Aura' }], 'aura').length, 1);
  // Duplicate ids are deduplicated.
  const dup = searchPaletteItems(
    [
      { id: 'same', title: 'Aura stage', group: 'G' },
      { id: 'same', title: 'Aura stage', group: 'G' },
    ],
    'aura',
  );
  assert.equal(dup.length, 1);
});

test('group headers are ordered by first ranked appearance and marked with groupStart', () => {
  const custom = [
    { id: 'w1', title: 'Zeta', group: 'Worlds' },
    { id: 'm1', title: 'Zeta Mode', group: 'Modes' },
    { id: 'w2', title: 'Zetaed World', group: 'Worlds' },
  ];
  const results = searchPaletteItems(custom, 'zeta', { limit: 10 });
  assert.equal(results[0].id, 'w1');
  assert.deepEqual(results.groups.map((group) => group.label), ['Worlds', 'Modes']);
  assert.deepEqual(results.groups.map((group) => group.items.length), [2, 1]);
  assert.equal(results.filter((item) => item.groupStart).length, 2);
  assert.equal(results[0].groupStart, true);
});

/* ── 5. Accessible markup & styles ───────────────────────────────────────── */

test('buildCommandPaletteMarkup renders dialog, combobox and listbox ARIA', () => {
  const html = buildCommandPaletteMarkup({ id: 'cp-test' });
  assert.match(html, /role="dialog"/);
  assert.match(html, /aria-modal="true"/);
  assert.match(html, /aria-labelledby="cp-test-title"/);
  assert.match(html, /aria-describedby="cp-test-desc"/);
  assert.match(html, /role="combobox"/);
  assert.match(html, /aria-controls="cp-test-listbox"/);
  assert.match(html, /aria-autocomplete="list"/);
  assert.match(html, /aria-activedescendant=""/);
  assert.match(html, /role="listbox"/);
  assert.match(html, /aria-label="Command results"/);
  assert.match(html, /aria-live="polite"/);
  assert.match(html, /data-cp-input/);
  assert.match(html, /data-cp-list/);
});

test('COMMAND_PALETTE_CSS is scoped, balanced and reduced-motion aware', () => {
  assert.equal(typeof COMMAND_PALETTE_CSS, 'string');
  assert.ok(COMMAND_PALETTE_CSS.length > 3000);
  assert.equal((COMMAND_PALETTE_CSS.match(/\{/g) || []).length, (COMMAND_PALETTE_CSS.match(/\}/g) || []).length);
  assert.match(COMMAND_PALETTE_CSS, /\.cp-root\[hidden\]/);
  assert.match(COMMAND_PALETTE_CSS, /\.cp-backdrop/);
  assert.match(COMMAND_PALETTE_CSS, /\.cp-dialog/);
  assert.match(COMMAND_PALETTE_CSS, /\.cp-item\.is-active/);
  assert.match(COMMAND_PALETTE_CSS, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(COMMAND_PALETTE_CSS, /@media \(max-width: 640px\)/);
  assert.doesNotMatch(COMMAND_PALETTE_CSS, /@import|url\(\s*['"]?https?:/i);
});

test('ensureCommandPaletteStyles injects once per document', () => {
  const doc = createMockDocument();
  assert.equal(ensureCommandPaletteStyles(null), null);
  const first = ensureCommandPaletteStyles(doc);
  const second = ensureCommandPaletteStyles(doc);
  assert.ok(first);
  assert.equal(first.id, COMMAND_PALETTE_STYLE_ID);
  assert.equal(second, first);
  assert.equal(doc.head.children.filter((node) => node.id === COMMAND_PALETTE_STYLE_ID).length, 1);
});

test('isTypingTarget detects inputs, textareas, selects, editable and ARIA roles', () => {
  for (const tag of ['INPUT', 'TEXTAREA', 'SELECT']) {
    assert.equal(isTypingTarget({ tagName: tag }), true, tag);
  }
  assert.equal(isTypingTarget({ tagName: 'DIV', getAttribute: () => 'textbox' }), true);
  assert.equal(isTypingTarget({ tagName: 'DIV', getAttribute: () => 'combobox' }), true);
  assert.equal(isTypingTarget({ tagName: 'DIV', isContentEditable: true }), true);
  assert.equal(isTypingTarget({ tagName: 'DIV', getAttribute: () => null }), false);
  assert.equal(isTypingTarget({ tagName: 'BUTTON' }), false);
  assert.equal(isTypingTarget(null), false);
});

/* ── 6. Interactive mount: state, keyboard, dispatch & ARIA ──────────────── */

function setupMount(options = {}) {
  const doc = createMockDocument();
  const actions = [];
  const controller = mountCommandPalette({
    document: doc,
    window: doc.defaultView,
    onAction: (item, context) => actions.push({ item, context }),
    ...options,
  });
  assert.ok(controller, 'controller mounted');
  const root = doc.getElementById('blood-aura-command-palette') || doc.body.children.find((node) => node.getAttribute('data-cp-root') !== null);
  assert.ok(root, 'root element mounted into body');
  const dialog = root.children.find((child) => child.getAttribute('role') === 'dialog');
  const backdrop = root.children.find((child) => child.getAttribute('data-cp-backdrop') !== null);
  const input = root.findById(`${root.id}-input`);
  const list = root.findById(`${root.id}-listbox`);
  assert.ok(dialog && backdrop && input && list);
  return { doc, controller, actions, root, dialog, backdrop, input, list };
}

test('mount exposes the complete controller API and starts closed and hidden', () => {
  const { doc, controller, root, dialog, input, list } = setupMount();
  for (const method of ['open', 'close', 'toggle', 'isOpen', 'setQuery', 'selectIndex', 'executeActive', 'getState', 'destroy']) {
    assert.equal(typeof controller[method], 'function', `${method} is a function`);
  }
  assert.equal(controller.isOpen(), false);
  assert.equal(root.hidden, true);
  assert.equal(root.getAttribute('hidden'), '');
  assert.equal(controller.getState().isOpen, false);
  assert.equal(controller.getState().itemCount, 79);
  assert.equal(controller.getState().totalResults, 12);
  assert.ok(doc.getElementById(COMMAND_PALETTE_STYLE_ID), 'stylesheet injected');

  // Accessible shell attributes on the mounted dialog/combobox/listbox.
  assert.equal(dialog.getAttribute('role'), 'dialog');
  assert.equal(dialog.getAttribute('aria-modal'), 'true');
  assert.match(dialog.getAttribute('aria-labelledby'), /-title$/);
  assert.match(dialog.getAttribute('aria-describedby'), /-desc$/);
  assert.equal(input.getAttribute('role'), 'combobox');
  assert.equal(input.getAttribute('aria-controls'), list.id);
  assert.equal(input.getAttribute('aria-autocomplete'), 'list');
  assert.equal(list.getAttribute('role'), 'listbox');
  assert.equal(list.getAttribute('aria-label'), 'Command results');
  assert.equal(dialog.children.some((child) => child.getAttribute('role') === 'status'), true);
  controller.destroy();
});

test('Ctrl+K and Cmd+K open; Escape closes; toggle works', () => {
  const { doc, controller, root, input } = setupMount();
  const ctrlEvent = keydown(doc, 'k', { ctrlKey: true });
  assert.equal(ctrlEvent.defaultPrevented, true);
  assert.equal(controller.isOpen(), true);
  assert.equal(root.hidden, false);
  assert.equal(root.getAttribute('hidden'), null);
  assert.equal(input.focused, true);
  assert.match(input.getAttribute('aria-activedescendant'), /-option-0$/);
  assert.match(input.value, /^$/);

  const esc = keydown(doc, 'Escape');
  assert.equal(esc.defaultPrevented, true);
  assert.equal(controller.isOpen(), false);
  assert.equal(root.hidden, true);

  const metaEvent = keydown(doc, 'K', { metaKey: true, code: 'KeyK' });
  assert.equal(metaEvent.defaultPrevented, true);
  assert.equal(controller.isOpen(), true);
  controller.close();
  assert.equal(controller.isOpen(), false);

  controller.toggle();
  assert.equal(controller.isOpen(), true);
  controller.toggle();
  assert.equal(controller.isOpen(), false);
  controller.destroy();
});

test('slash opens only when not typing in an input', () => {
  const { doc, controller } = setupMount();
  const inputTarget = { tagName: 'INPUT', getAttribute: () => null };
  const ignored = keydown(doc, '/', { target: inputTarget });
  assert.notEqual(ignored.defaultPrevented, true);
  assert.equal(controller.isOpen(), false);

  const textareaTarget = { tagName: 'TEXTAREA', getAttribute: () => null };
  keydown(doc, '/', { target: textareaTarget });
  assert.equal(controller.isOpen(), false);

  const opened = keydown(doc, '/', { target: doc.body });
  assert.equal(opened.defaultPrevented, true);
  assert.equal(controller.isOpen(), true);
  controller.destroy();
});

test('setQuery and input events filter results and update combobox ARIA', () => {
  const { doc, controller, input, list } = setupMount();
  controller.open();
  typeInPalette(doc, input, 'imax');
  const state = controller.getState();
  assert.equal(state.query, 'imax');
  assert.ok(state.results.length > 0 && state.results.length < 12);
  assert.equal(state.results[0].title, 'IMAX Cinema');
  assert.equal(state.activeIndex, 0);
  assert.match(list.innerHTML, /role="option"/);
  assert.match(list.innerHTML, /aria-selected="true"/);
  assert.ok(list.innerHTML.replace(/<[^>]+>/g, '').includes('IMAX Cinema'));
  assert.match(list.innerHTML, /<mark>IMAX<\/mark> Cinema/);
  assert.match(list.innerHTML, /class="cp-group-head"/);
  assert.match(list.innerHTML, /Spatial Modes/);
  assert.match(input.getAttribute('aria-activedescendant'), /-option-0$/);

  controller.setQuery('trackir');
  assert.equal(input.value, 'trackir');
  assert.equal(controller.getState().results[0].title, 'TrackIR Demo');
  assert.match(list.innerHTML, /<mark>/);

  controller.setQuery('zzzz-no-match');
  const empty = controller.getState();
  assert.equal(empty.results.length, 0);
  assert.equal(empty.activeItem, null);
  assert.equal(input.getAttribute('aria-activedescendant'), '');
  assert.equal(controller.executeActive(), null);

  controller.setQuery('');
  assert.equal(controller.getState().results.length, 12);
  controller.destroy();
});

test('ArrowDown/ArrowUp navigation wraps, clamps and updates aria-activedescendant', () => {
  const { doc, controller, input, list } = setupMount();
  controller.open();
  const total = controller.getState().results.length;
  assert.ok(total > 2);
  assert.equal(controller.getState().activeIndex, 0);

  keydown(doc, 'ArrowDown');
  assert.equal(controller.getState().activeIndex, 1);
  assert.match(input.getAttribute('aria-activedescendant'), /-option-1$/);
  assert.match(list.innerHTML, /id="[^"]*-option-1"[^>]*aria-selected="true"/);

  keydown(doc, 'ArrowUp');
  keydown(doc, 'ArrowUp');
  assert.equal(controller.getState().activeIndex, total - 1, 'wraps upward to the last option');

  keydown(doc, 'ArrowDown');
  assert.equal(controller.getState().activeIndex, 0, 'wraps downward to the first option');

  keydown(doc, 'End');
  assert.equal(controller.getState().activeIndex, total - 1);
  keydown(doc, 'Home');
  assert.equal(controller.getState().activeIndex, 0);

  assert.equal(controller.selectIndex(3).id, controller.getState().results[3].id);
  assert.equal(controller.getState().activeIndex, 3);
  controller.selectIndex(999);
  assert.equal(controller.getState().activeIndex, total - 1, 'selectIndex clamps high');
  controller.selectIndex(-5);
  assert.equal(controller.getState().activeIndex, 0, 'selectIndex clamps low');
  controller.destroy();
});

test('rendered options, indexes and active descendant stay aligned with ranked results', () => {
  const { doc, controller, actions, root, input, list } = setupMount({
    recentIds: ['world-aura-zen', 'lab-trackir-demo'],
  });
  controller.open();
  const state = controller.getState();
  assert.equal(state.results[0].id, 'world-aura-zen');
  assert.equal(state.results[1].id, 'lab-trackir-demo');

  const parseOptions = () =>
    Array.from(
      list.innerHTML.matchAll(
        /<div class="cp-item([^"]*)" id="([^"]+)" role="option" aria-selected="([^"]+)" data-cp-item data-cp-index="(\d+)" data-cp-id="([^"]+)"/g,
      ),
      (match) => ({
        active: match[1].includes('is-active'),
        id: match[2],
        selected: match[3],
        index: Number(match[4]),
        itemId: match[5],
      }),
    );

  const options = parseOptions();
  assert.equal(options.length, state.results.length);
  options.forEach((option, position) => {
    const result = state.results[position];
    const isActive = position === state.activeIndex;
    assert.equal(option.index, position, `option ${position} data-cp-index matches result index`);
    assert.equal(option.itemId, result.id, `option ${position} renders ${result.id}`);
    assert.equal(option.active, isActive, `option ${position} active styling matches activeIndex`);
    assert.equal(option.selected, isActive ? 'true' : 'false');
  });
  assert.equal(input.getAttribute('aria-activedescendant'), `${root.id}-option-${state.activeIndex}`);
  assert.equal(options[state.activeIndex].id, input.getAttribute('aria-activedescendant'));

  keydown(doc, 'ArrowDown');
  const moved = controller.getState();
  assert.equal(moved.activeIndex, 1);
  assert.equal(moved.activeId, 'lab-trackir-demo');
  assert.equal(input.getAttribute('aria-activedescendant'), `${root.id}-option-1`);
  const movedOptions = parseOptions();
  assert.equal(movedOptions[1].id, `${root.id}-option-1`);
  assert.equal(movedOptions[1].itemId, 'lab-trackir-demo');
  assert.equal(movedOptions[1].active, true);
  assert.equal(movedOptions[0].active, false);

  keydown(doc, 'Enter');
  assert.equal(actions.length, 1);
  assert.equal(actions[0].item.id, 'lab-trackir-demo', 'Enter executes the visibly active option');
  controller.destroy();
});

test('Enter executes the active item, closes the palette and records recency', () => {
  const { doc, controller, actions, input } = setupMount();
  controller.open();
  controller.setQuery('remote');
  const active = controller.getState().activeItem;
  assert.equal(active.title, 'Compute Puck Remote');
  const enter = keydown(doc, 'Enter');
  assert.equal(enter.defaultPrevented, true);
  assert.equal(actions.length, 1);
  assert.equal(actions[0].item, active);
  assert.equal(actions[0].item.href, './remote.html');
  assert.equal(controller.isOpen(), false);
  assert.deepEqual(controller.getState().recentIds, ['page-remote']);
  assert.equal(controller.getState().query, '');

  // Reopening shows the recent action first on an empty query.
  controller.open();
  assert.equal(controller.getState().results[0].id, 'page-remote');
  assert.equal(controller.getState().results[0].recent, true);
  assert.equal(input.value, '');

  // Executed callback can be invoked programmatically too.
  controller.setQuery('docs');
  const result = controller.executeActive();
  assert.equal(result.title, 'Architecture Docs');
  assert.equal(actions.length, 2);
  assert.deepEqual(controller.getState().recentIds, ['page-docs', 'page-remote']);
  controller.destroy();
});

test('recent actions are capped at 6, deduplicated and ordered most-recent-first', () => {
  const custom = Array.from({ length: 8 }, (_, index) => ({
    id: `cmd-${index}`,
    title: `Command ${index}`,
    subtitle: `Test command ${index}`,
    group: 'Test',
    action: { type: 'test' },
  }));
  const { doc, controller, actions } = setupMount({ items: custom });
  for (let index = 0; index < 8; index += 1) {
    controller.open();
    controller.setQuery(`Command ${index}`);
    assert.ok(controller.executeActive(), `executed Command ${index}`);
  }
  assert.equal(actions.length, 8);
  const recent = controller.getState().recentIds;
  assert.equal(recent.length, MAX_RECENT_ACTIONS);
  assert.equal(recent.length, 6);
  assert.deepEqual(recent, ['cmd-7', 'cmd-6', 'cmd-5', 'cmd-4', 'cmd-3', 'cmd-2']);

  // Re-running an existing recent moves it back to the front without duplicating.
  controller.open();
  controller.setQuery('Command 4');
  controller.executeActive();
  assert.deepEqual(controller.getState().recentIds, ['cmd-4', 'cmd-7', 'cmd-6', 'cmd-5', 'cmd-3', 'cmd-2']);

  controller.open();
  const ids = controller.getState().results.slice(0, 6).map((item) => item.id);
  assert.deepEqual(ids, ['cmd-4', 'cmd-7', 'cmd-6', 'cmd-5', 'cmd-3', 'cmd-2']);
  controller.destroy();
});

test('clicking an option executes it and backdrop click closes the palette', () => {
  const { controller, actions, root, backdrop } = setupMount();
  controller.open();
  const second = controller.getState().results[1].item;
  clickItem(root, 1, second.id);
  assert.equal(actions.length, 1);
  assert.equal(actions[0].item, second);
  assert.equal(controller.isOpen(), false);

  controller.open();
  clickBackdrop(root, backdrop);
  assert.equal(controller.isOpen(), false);
  assert.equal(actions.length, 1, 'backdrop click does not execute anything');
  controller.destroy();
});

test('recent actions persist through guarded localStorage and survive storage errors', () => {
  const store = new Map();
  const storage = {
    getItem(key) {
      return store.has(key) ? store.get(key) : null;
    },
    setItem(key, value) {
      store.set(key, String(value));
    },
  };
  const doc = createMockDocument();
  const controller = mountCommandPalette({
    document: doc,
    window: doc.defaultView,
    storage,
    onAction() {},
  });
  controller.open();
  controller.setQuery('docs');
  controller.executeActive();
  const saved = JSON.parse(store.get('blood-aura:command-palette:recent'));
  assert.deepEqual(saved, ['page-docs']);
  assert.deepEqual(controller.getState().recentIds, ['page-docs']);
  controller.destroy();

  // A second mount reads the persisted recents back.
  const remount = mountCommandPalette({ document: doc, window: doc.defaultView, storage, navigate: false });
  assert.deepEqual(remount.getState().recentIds, ['page-docs']);
  remount.open();
  assert.equal(remount.getState().results[0].id, 'page-docs');
  remount.destroy();

  // Throwing storage must never break mounting or execution.
  const hostile = {
    getItem() {
      throw new Error('storage blocked');
    },
    setItem() {
      throw new Error('quota exceeded');
    },
  };
  const safe = mountCommandPalette({
    document: doc,
    window: doc.defaultView,
    storage: hostile,
    onAction() {},
  });
  safe.open();
  safe.setQuery('docs');
  assert.ok(safe.executeActive());
  assert.deepEqual(safe.getState().recentIds, ['page-docs'], 'in-memory recents still update');
  safe.destroy();
});

test('default actions wire voice commands into the live simulator form', () => {
  const doc = createMockDocument();
  const voiceInput = new MockNode('input', doc);
  voiceInput.id = 'voice-input';
  const voiceForm = new MockNode('form', doc);
  voiceForm.id = 'voice-form';
  let submitted = 0;
  voiceForm.requestSubmit = () => {
    submitted += 1;
  };
  doc.body.appendChild(voiceInput);
  doc.body.appendChild(voiceForm);

  const controller = mountCommandPalette({ document: doc, window: doc.defaultView, navigate: false });
  controller.open();
  controller.setQuery('capture a spatial moment');
  const active = controller.getState().activeItem;
  assert.equal(active.action.type, 'voice');
  const executed = controller.executeActive();
  assert.equal(executed.title, 'Capture a spatial moment screenshot');
  assert.equal(voiceInput.value, 'Capture a spatial moment screenshot');
  assert.equal(submitted, 1);
  assert.equal(controller.isOpen(), false);
  controller.destroy();
});

test('type-specific callbacks (onVoiceCommand, onMode, onWorld, onLab, onNavigate) dispatch', () => {
  const doc = createMockDocument();
  const calls = [];
  const controller = mountCommandPalette({
    document: doc,
    window: doc.defaultView,
    onVoiceCommand: (command) => calls.push(['voice', command]),
    onMode: (modeId) => calls.push(['mode', modeId]),
    onWorld: (worldId, item) => calls.push(['world', worldId, item.href]),
    onLab: (tab, item) => calls.push(['lab', tab, item.href]),
    onNavigate: (href) => calls.push(['nav', href]),
  });
  const run = (query) => {
    controller.open();
    controller.setQuery(query);
    assert.ok(controller.executeActive(), `query ${query} executes`);
  };
  run('Open Discord on a floating panel');
  run('Everyday Horizon');
  run('Aura Cinema');
  run('trackir');
  run('Architecture Docs');
  assert.deepEqual(
    calls.map((entry) => entry[0]),
    ['voice', 'mode', 'world', 'lab', 'nav'],
  );
  assert.equal(calls[0][1], 'Open Discord on a floating panel');
  assert.equal(calls[1][1], 'command_center');
  assert.equal(calls[2][1], 'aura-cinema');
  assert.equal(calls[2][2], './arcade.html?world=aura-cinema');
  assert.equal(calls[3][1], 'trackir');
  assert.equal(calls[4][1], './docs.html');
  controller.destroy();
});

test('destroy removes global and element listeners, unmounts DOM and is idempotent', () => {
  const { doc, controller, root, input, actions } = setupMount();
  assert.equal(doc.listenerCount('keydown'), 1);
  assert.equal((input.listeners.get('input') || []).length, 1);
  assert.equal((root.listeners.get('click') || []).length, 1);
  assert.ok(doc.body.children.includes(root));

  controller.open();
  controller.destroy();
  assert.equal(doc.listenerCount('keydown'), 0, 'global keydown listener removed');
  assert.equal((input.listeners.get('input') || []).length, 0, 'input listener removed');
  assert.equal((root.listeners.get('click') || []).length, 0, 'click listener removed');
  assert.equal(root.parentNode, null);
  assert.ok(!doc.body.children.includes(root), 'root removed from body');
  assert.equal(controller.isOpen(), false);

  // Key presses after destroy do nothing and never throw.
  keydown(doc, 'k', { ctrlKey: true });
  assert.equal(controller.isOpen(), false);
  assert.equal(actions.length, 0);

  // Second destroy is a no-op, and controller methods stay safe.
  controller.destroy();
  controller.open();
  assert.equal(controller.isOpen(), false);
  assert.equal(controller.executeActive(), null);
  assert.equal(controller.setQuery('imax').length, 0);
});

test('custom items, limit and initial query are supported on mount', () => {
  const items = [
    { id: 'x1', title: 'Zebra One', subtitle: 'First', group: 'Custom', action: { type: 'test' } },
    { id: 'x2', title: 'Zebra Two', subtitle: 'Second', group: 'Custom', action: { type: 'test' } },
    { id: 'x3', title: 'Yak Three', subtitle: 'Third', group: 'Custom', action: { type: 'test' } },
  ];
  const { doc, controller, actions, list } = setupMount({ items, limit: 2 });
  controller.open('zebra');
  const state = controller.getState();
  assert.equal(state.itemCount, 3);
  assert.equal(state.results.length, 2);
  assert.equal(state.query, 'zebra');
  assert.equal(state.groups.length, 1);
  assert.equal(state.groups[0].label, 'Custom');
  assert.ok(list.innerHTML.replace(/<[^>]+>/g, '').includes('Zebra One'));
  assert.doesNotMatch(list.innerHTML, /Yak Three/);
  keydown(doc, 'Enter');
  assert.equal(actions[0].item.id, 'x1');
  controller.destroy();
});
