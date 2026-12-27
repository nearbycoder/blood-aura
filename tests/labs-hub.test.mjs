// Blood Aura — Unified Interactive Labs Hub tests.
// Covers catalog integrity (24 labs, 7 categories), pure filtering/resolution
// helpers, lazy dynamic loading, single-stage controller teardown, async race
// protection, error recovery, hash deep-linking and keyboard tabbing.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  LAB_CATALOG,
  LAB_CATEGORIES,
  LAB_CATEGORY_ALL,
  LABS_HUB_STYLE_ID,
  LABS_HUB_CSS,
  filterLabs,
  resolveLabById,
  parseLabHash,
  ensureLabsHubStyles,
  mountLabsHub,
} from '../site/js/labs-hub.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/labs-hub.js');
const jsSource = readFileSync(JS_PATH, 'utf8');

const EXPECTED_LABS = [
  ['bloodxr-arcade', './bloodxr-arcade.js', 'mountBloodXrArcade', 'XR Worlds'],
  ['live-wasm-runner', './live-wasm-runner.js', 'mountLiveWasmRunner', 'XR Worlds'],
  ['wasm-bench-charts', './wasm-bench-charts.js', 'mountWasmBenchCharts', 'XR Worlds'],
  ['watch-party', './watch-party-demo.js', 'mountWatchPartyDemo', 'Audio & Cinema'],
  ['audio-visualizer', './audio-visualizer.js', 'mountAudioVisualizer', 'Audio & Cinema'],
  ['trackir-cockpit', './trackir-cockpit-demo.js', 'mountTrackIrCockpitDemo', 'Gaming'],
  ['retro-crt', './retro-crt-demo.js', 'mountRetroCrtDemo', 'Gaming'],
  ['interpreter', './interpreter-demo.js', 'mountInterpreterDemo', 'Voice & AI'],
  ['agent-planner', './agent-planner-demo.js', 'mountAgentPlannerDemo', 'Voice & AI'],
  ['plugin-marketplace', './plugin-marketplace.js', 'mountPluginMarketplace', 'Voice & AI'],
  ['multimonitor-desk', './multimonitor-desk-demo.js', 'mountMultiMonitorDeskDemo', 'Productivity'],
  ['dev-cockpit', './dev-cockpit-demo.js', 'mountDevCockpitDemo', 'Productivity'],
  ['template-gallery', './template-gallery.js', 'mountTemplateGallery', 'Productivity'],
  ['travel-mode', './travel-mode-demo.js', 'mountTravelModeDemo', 'Ecosystem'],
  ['smarthome-calibration', './smarthome-calibration-demo.js', 'mountSmartHomeCalibrationDemo', 'Ecosystem'],
  ['fitness-lifestyle', './fitness-lifestyle-demo.js', 'mountFitnessLifestyleDemo', 'Ecosystem'],
  ['optics-accessibility', './optics-accessibility-lab.js', 'mountOpticsAccessibilityLab', 'Hardware'],
  ['puck-companion', './puck-companion-web.js', 'mountPuckCompanionWeb', 'Hardware'],
  ['globe-earth', './globe-earth-lab.js', 'mountGlobeEarthLab', 'XR Worlds'],
  ['modular-synth', './modular-synth-lab.js', 'mountModularSynthLab', 'Audio & Cinema'],
  ['voxel-sculpt', './voxel-sculpt-lab.js', 'mountVoxelSculptLab', 'XR Worlds'],
  ['mindmap-notes', './mindmap-notes-lab.js', 'mountMindMapNotesLab', 'Productivity'],
  ['copresence-room', './copresence-room-lab.js', 'mountCopresenceRoomLab', 'Voice & AI'],
  ['perf-profiler', './perf-profiler-lab.js', 'mountPerfProfilerLab', 'Hardware'],
];

const WAVE16_LAB_IDS = new Set([
  'globe-earth',
  'modular-synth',
  'voxel-sculpt',
  'mindmap-notes',
  'copresence-room',
  'perf-profiler',
]);

/* ── Compact mock DOM ───────────────────────────────────────────────────── */

function makeEvent(type, props = {}) {
  const event = {
    type,
    bubbles: props.bubbles !== undefined ? props.bubbles : true,
    cancelable: true,
    defaultPrevented: false,
    ...props,
  };
  if (typeof event.preventDefault !== 'function') {
    event.preventDefault = function preventDefault() {
      event.defaultPrevented = true;
    };
  }
  return event;
}

class MockElement {
  constructor(doc, tag) {
    this.ownerDocument = doc;
    this.tagName = String(tag).toUpperCase();
    this.nodeName = this.tagName;
    this.children = [];
    this.parentNode = null;
    this.attributes = new Map();
    this._listeners = new Map();
    this._text = '';
    this.className = '';
    this.id = '';
    this.value = '';
  }

  get firstChild() {
    return this.children[0] || null;
  }

  get textContent() {
    if (this.children.length === 0) return this._text;
    return this._text + this.children.map((child) => child.textContent).join('');
  }

  set textContent(value) {
    for (const child of this.children) child.parentNode = null;
    this.children = [];
    this._text = value === null || value === undefined ? '' : String(value);
  }

  get innerHTML() {
    return this.children.map((child) => child.innerHTML || child.textContent).join('') || this._text;
  }

  set innerHTML(value) {
    for (const child of this.children) child.parentNode = null;
    this.children = [];
    this._text = value === null || value === undefined ? '' : String(value);
  }

  appendChild(child) {
    if (!child) return child;
    if (child.parentNode && typeof child.parentNode.removeChild === 'function') {
      child.parentNode.removeChild(child);
    }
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

  replaceChildren(...nodes) {
    for (const child of this.children) child.parentNode = null;
    this.children = [];
    this._text = '';
    for (const node of nodes) this.appendChild(node);
  }

  setAttribute(name, value) {
    const key = String(name);
    const str = String(value);
    this.attributes.set(key, str);
    if (key === 'id') this.id = str;
    if (key === 'class') this.className = str;
  }

  getAttribute(name) {
    const key = String(name);
    return this.attributes.has(key) ? this.attributes.get(key) : null;
  }

  hasAttribute(name) {
    return this.attributes.has(String(name));
  }

  removeAttribute(name) {
    this.attributes.delete(String(name));
  }

  addEventListener(type, fn) {
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    this._listeners.get(type).push(fn);
  }

  removeEventListener(type, fn) {
    const list = this._listeners.get(type) || [];
    const idx = list.indexOf(fn);
    if (idx >= 0) list.splice(idx, 1);
  }

  dispatchEvent(event) {
    if (!event || !event.type) throw new Error('dispatchEvent requires an event type');
    if (event.target === undefined || event.target === null) event.target = this;
    let node = this;
    while (node) {
      event.currentTarget = node;
      const list = [...(node._listeners.get(event.type) || [])];
      for (const fn of list) fn.call(node, event);
      if (event.bubbles === false) break;
      node = node.parentNode;
    }
    return !event.defaultPrevented;
  }

  click() {
    return this.dispatchEvent(makeEvent('click', { bubbles: true }));
  }

  focus() {
    if (this.ownerDocument) this.ownerDocument.activeElement = this;
  }

  contains(node) {
    let current = node;
    while (current) {
      if (current === this) return true;
      current = current.parentNode;
    }
    return false;
  }
}

class MockDocument {
  constructor() {
    this.documentElement = new MockElement(this, 'html');
    this.head = new MockElement(this, 'head');
    this.body = new MockElement(this, 'body');
    this.documentElement.appendChild(this.head);
    this.documentElement.appendChild(this.body);
    this.defaultView = null;
    this.activeElement = null;
  }

  createElement(tag) {
    return new MockElement(this, String(tag));
  }

  getElementById(id) {
    const needle = String(id);
    const walk = (node) => {
      if (node.id === needle) return node;
      for (const child of node.children) {
        const found = walk(child);
        if (found) return found;
      }
      return null;
    };
    return walk(this.documentElement);
  }
}

function descendants(root) {
  const out = [];
  const walk = (node) => {
    for (const child of node.children) {
      out.push(child);
      walk(child);
    }
  };
  walk(root);
  return out;
}

function findAllByAttr(root, name, value) {
  return descendants(root).filter((el) => {
    if (value === undefined) return el.hasAttribute(name);
    return el.getAttribute(name) === String(value);
  });
}

function findByAttr(root, name, value) {
  return findAllByAttr(root, name, value)[0] || null;
}

function byClass(root, className) {
  return descendants(root).filter((el) => String(el.className || '').split(/\s+/).includes(className));
}

function badgeTexts(root, labId) {
  const btn = findByAttr(root, 'data-lab-id', labId);
  if (!btn) return [];
  return byClass(btn, 'labs-hub__badge').map((el) => el.textContent);
}

function createFakeWindow(initialHash = '') {
  const listeners = new Map();
  const historyCalls = [];
  const location = { hash: initialHash };
  const win = {
    location,
    history: {
      replaceState(state, title, url) {
        historyCalls.push(String(url));
        const raw = String(url);
        const idx = raw.indexOf('#');
        location.hash = idx >= 0 ? raw.slice(idx) : '';
      },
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
    dispatch(type, event = makeEvent(type, { bubbles: false })) {
      for (const fn of [...(listeners.get(type) || [])]) fn.call(win, event);
    },
    _listeners: listeners,
    _historyCalls: historyCalls,
  };
  return win;
}

function createFixture({
  loader,
  window: win,
  autoSelect = false,
  ...rest
} = {}) {
  const doc = new MockDocument();
  const fakeWin = win === undefined ? createFakeWindow() : win;
  doc.defaultView = fakeWin;
  const container = doc.createElement('div');
  doc.body.appendChild(container);

  const calls = [];
  const mounts = [];
  const destroys = [];
  const log = [];
  const fixture = { doc, container, win: fakeWin, calls, mounts, destroys, log, loader: null, hub: null };

  const defaultLoader = async (spec) => {
    calls.push(spec);
    const lab = LAB_CATALOG.find((item) => item.modulePath === spec);
    if (!lab) throw new Error(`Unexpected module path: ${spec}`);
    return {
      [lab.mountExport]: (host, options) => {
        mounts.push({ lab, host, options });
        log.push(`mount:${lab.id}`);
        const marker = doc.createElement('div');
        marker.setAttribute('data-mounted-lab', lab.id);
        marker.textContent = `Mounted ${lab.id}`;
        host.appendChild(marker);
        return {
          labId: lab.id,
          host,
          options,
          destroyed: false,
          destroy() {
            this.destroyed = true;
            destroys.push(lab.id);
            log.push(`destroy:${lab.id}`);
            if (marker.parentNode) marker.parentNode.removeChild(marker);
          },
        };
      },
    };
  };

  fixture.loader = loader || defaultLoader;
  fixture.hub = mountLabsHub(container, {
    loader: fixture.loader,
    window: fakeWin,
    autoSelect,
    ...rest,
  });
  return fixture;
}

function moduleFor(fixture, lab, { log = [], onDestroy, asyncMount } = {}) {
  const mount = (host) => {
    log.push(`mount:${lab.id}`);
    const marker = fixture.doc.createElement('div');
    marker.setAttribute('data-mounted-lab', lab.id);
    marker.textContent = `Mounted ${lab.id}`;
    host.appendChild(marker);
    return {
      labId: lab.id,
      destroy() {
        log.push(`destroy:${lab.id}`);
        if (marker.parentNode) marker.parentNode.removeChild(marker);
        if (onDestroy) onDestroy();
      },
    };
  };
  return {
    [lab.mountExport]: asyncMount
      ? async (host) => mount(host)
      : (host) => mount(host),
  };
}

async function flush(times = 4) {
  for (let i = 0; i < times; i += 1) {
    await new Promise((resolveTick) => setImmediate(resolveTick));
  }
}

async function waitFor(predicate, label = 'condition') {
  for (let i = 0; i < 80; i += 1) {
    if (predicate()) return;
    await new Promise((resolveTick) => setImmediate(resolveTick));
  }
  assert.fail(`Timed out waiting for ${label}`);
}

/* ── 1. Module hygiene ──────────────────────────────────────────────────── */

test('module exists, is substantial, parses cleanly and avoids static lab imports', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/labs-hub.js exists');
  assert.ok(statSync(JS_PATH).size > 12000, 'hub module is substantial');
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
  assert.doesNotMatch(jsSource, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(jsSource, /^\s*import\s+[^;]*from\s+['"]\.\//m, 'no static relative imports at top');
  assert.doesNotMatch(jsSource, /^\s*import\s+['"]\.\//m, 'no side-effect lab imports');
  assert.match(jsSource, /import\(spec\)/, 'uses dynamic import inside injectable loader');
  assert.doesNotMatch(jsSource, /^document\.|^window\./m, 'no top-level browser globals');
});

/* ── 2. Catalog & categories ────────────────────────────────────────────── */

test('LAB_CATALOG contains exactly 24 frozen, unique, well-formed labs', () => {
  assert.ok(Object.isFrozen(LAB_CATALOG));
  assert.equal(LAB_CATALOG.length, 24);
  assert.deepEqual(
    LAB_CATALOG.map((lab) => [lab.id, lab.modulePath, lab.mountExport, lab.category]),
    EXPECTED_LABS,
  );

  const ids = new Set();
  const paths = new Set();
  const exportsSet = new Set();
  for (const lab of LAB_CATALOG) {
    assert.ok(Object.isFrozen(lab), `${lab.id} entry is frozen`);
    assert.ok(Object.isFrozen(lab.tags), `${lab.id} tags are frozen`);
    assert.equal(typeof lab.id, 'string');
    assert.equal(typeof lab.title, 'string');
    assert.ok(lab.title.length > 3);
    assert.equal(typeof lab.description, 'string');
    assert.ok(lab.description.length > 20);
    assert.ok(Array.isArray(lab.tags) && lab.tags.length >= 3);
    assert.match(lab.modulePath, /^\.\/[a-z0-9-]+\.js$/);
    assert.match(lab.mountExport, /^mount[A-Z]/);
    assert.ok(LAB_CATEGORIES.includes(lab.category), `${lab.id} has a valid category`);
    assert.ok(!ids.has(lab.id), `duplicate id ${lab.id}`);
    assert.ok(!paths.has(lab.modulePath), `duplicate path ${lab.modulePath}`);
    assert.ok(!exportsSet.has(lab.mountExport), `duplicate export ${lab.mountExport}`);
    ids.add(lab.id);
    paths.add(lab.modulePath);
    exportsSet.add(lab.mountExport);
  }
  assert.equal(ids.size, 24);
});

test('LAB_CATEGORIES is frozen with the seven showcase categories', () => {
  assert.ok(Object.isFrozen(LAB_CATEGORIES));
  assert.deepEqual([...LAB_CATEGORIES], [
    'XR Worlds',
    'Audio & Cinema',
    'Gaming',
    'Voice & AI',
    'Productivity',
    'Ecosystem',
    'Hardware',
  ]);
  for (const category of LAB_CATEGORIES) {
    assert.ok(LAB_CATALOG.some((lab) => lab.category === category), `${category} has labs`);
  }
});

test('catalog module files present in site/js declare their mount export', () => {
  for (const lab of LAB_CATALOG) {
    const filePath = join(ROOT, 'site/js', lab.modulePath.replace(/^\.\//, ''));
    if (!existsSync(filePath)) {
      // Wave 16 lab modules are authored by sibling agents; the hub catalog
      // must be independently testable with the injectable mock loader.
      assert.ok(
        WAVE16_LAB_IDS.has(lab.id),
        `${lab.id} module ${lab.modulePath} exists in site/js/`,
      );
      continue;
    }
    const source = readFileSync(filePath, 'utf8');
    const fnPattern = new RegExp(`export\\s+(?:async\\s+)?function\\s+${lab.mountExport}\\b`);
    const constPattern = new RegExp(`export\\s+const\\s+${lab.mountExport}\\b`);
    assert.ok(
      fnPattern.test(source) || constPattern.test(source),
      `${lab.id} module ${lab.modulePath} exports ${lab.mountExport}`,
    );
  }
});

test('Wave 16 labs lazy-load through the injectable mock loader', async () => {
  const expected = [
    ['globe-earth', './globe-earth-lab.js', 'mountGlobeEarthLab', 'XR Worlds'],
    ['modular-synth', './modular-synth-lab.js', 'mountModularSynthLab', 'Audio & Cinema'],
    ['voxel-sculpt', './voxel-sculpt-lab.js', 'mountVoxelSculptLab', 'XR Worlds'],
    ['mindmap-notes', './mindmap-notes-lab.js', 'mountMindMapNotesLab', 'Productivity'],
    ['copresence-room', './copresence-room-lab.js', 'mountCopresenceRoomLab', 'Voice & AI'],
    ['perf-profiler', './perf-profiler-lab.js', 'mountPerfProfilerLab', 'Hardware'],
  ];
  const fixture = createFixture({ autoSelect: false });
  assert.equal(fixture.calls.length, 0);

  for (const [id, modulePath, mountExport, category] of expected) {
    const entry = resolveLabById(id);
    assert.ok(entry, `${id} exists in catalog`);
    assert.equal(entry.modulePath, modulePath);
    assert.equal(entry.mountExport, mountExport);
    assert.equal(entry.category, category);
    assert.ok(LAB_CATEGORIES.includes(entry.category), `${id} uses an existing category`);

    const controller = await fixture.hub.selectLab(id);
    assert.ok(controller, `${id} mounts via mock loader`);
    assert.equal(fixture.hub.getState().activeLabId, id);
    assert.equal(fixture.hub.getState().status, 'ready');
    assert.ok(findByAttr(fixture.container, 'data-mounted-lab', id));
  }

  assert.deepEqual(fixture.calls, expected.map(([, modulePath]) => modulePath));
  fixture.hub.destroy();
  assert.deepEqual(
    [...fixture.destroys].sort(),
    expected.map(([id]) => id).sort(),
  );
});

/* ── 3. Pure helpers ────────────────────────────────────────────────────── */

test('filterLabs filters by category, query and combined tokens without mutating input', () => {
  const snapshot = LAB_CATALOG.map((lab) => lab.id);

  assert.deepEqual(filterLabs(LAB_CATALOG).map((l) => l.id), snapshot);
  assert.equal(filterLabs(LAB_CATALOG, {}).length, 24);
  assert.equal(filterLabs(LAB_CATALOG, null).length, 24);
  assert.deepEqual(filterLabs(null), []);
  assert.deepEqual(filterLabs(LAB_CATALOG, { category: 'all' }).length, 24);
  assert.equal(filterLabs(LAB_CATALOG, { category: 'All 24' }).length, 24);

  const xr = filterLabs(LAB_CATALOG, { category: 'XR Worlds' });
  assert.deepEqual(xr.map((l) => l.id), [
    'bloodxr-arcade',
    'live-wasm-runner',
    'wasm-bench-charts',
    'globe-earth',
    'voxel-sculpt',
  ]);
  assert.deepEqual(
    filterLabs(LAB_CATALOG, { category: 'xr worlds' }).map((l) => l.id),
    ['bloodxr-arcade', 'live-wasm-runner', 'wasm-bench-charts', 'globe-earth', 'voxel-sculpt'],
  );
  assert.deepEqual(filterLabs(LAB_CATALOG, { category: 'Gaming' }).map((l) => l.id), [
    'trackir-cockpit',
    'retro-crt',
  ]);
  assert.deepEqual(filterLabs(LAB_CATALOG, { category: 'Hardware' }).map((l) => l.id), [
    'optics-accessibility',
    'puck-companion',
    'perf-profiler',
  ]);
  assert.deepEqual(filterLabs(LAB_CATALOG, { category: 'Nonexistent' }), []);

  assert.deepEqual(filterLabs(LAB_CATALOG, { query: 'crt' }).map((l) => l.id), ['retro-crt']);
  assert.deepEqual(filterLabs(LAB_CATALOG, { query: '  WASM  ' }).map((l) => l.id), [
    'bloodxr-arcade',
    'live-wasm-runner',
    'wasm-bench-charts',
  ]);
  assert.deepEqual(filterLabs(LAB_CATALOG, { query: 'wasm bench' }).map((l) => l.id), ['wasm-bench-charts']);
  assert.deepEqual(filterLabs(LAB_CATALOG, { query: 'voice' }).map((l) => l.id), [
    'interpreter',
    'agent-planner',
    'plugin-marketplace',
    'copresence-room',
  ]);
  assert.deepEqual(filterLabs(LAB_CATALOG, { query: 'hardware battery' }).map((l) => l.id), ['puck-companion']);
  assert.deepEqual(filterLabs(LAB_CATALOG, { query: 'no-such-lab-xyz' }), []);

  const combined = filterLabs(LAB_CATALOG, { category: 'Ecosystem', query: 'flight' });
  assert.deepEqual(combined.map((l) => l.id), ['travel-mode']);
  assert.deepEqual(filterLabs(LAB_CATALOG, { category: 'Gaming', query: 'voice' }), []);

  // Non-string / whitespace queries are tolerated.
  assert.equal(filterLabs(LAB_CATALOG, { query: '   ' }).length, 24);
  assert.equal(filterLabs(LAB_CATALOG, { query: null }).length, 24);
  assert.deepEqual(LAB_CATALOG.map((lab) => lab.id), snapshot, 'catalog order unchanged');
});

test('resolveLabById resolves known ids, tolerates case/space and rejects unknown ids', () => {
  for (const lab of LAB_CATALOG) {
    assert.equal(resolveLabById(lab.id), lab);
    assert.equal(resolveLabById(` ${lab.id} `), lab);
    assert.equal(resolveLabById(lab.id.toUpperCase()), lab);
  }
  assert.equal(resolveLabById('does-not-exist'), null);
  assert.equal(resolveLabById(''), null);
  assert.equal(resolveLabById('   '), null);
  assert.equal(resolveLabById(null), null);
  assert.equal(resolveLabById(undefined), null);
  assert.equal(resolveLabById(42), null);

  const custom = [{ id: 'alpha', title: 'Alpha', category: 'Gaming' }];
  assert.equal(resolveLabById('alpha', custom), custom[0]);
  assert.equal(resolveLabById('bloodxr-arcade', custom), null);
  assert.equal(resolveLabById('alpha', null), null);
});

test('parseLabHash extracts lab ids from deep-link hashes', () => {
  assert.equal(parseLabHash('#lab=retro-crt'), 'retro-crt');
  assert.equal(parseLabHash('lab=retro-crt'), 'retro-crt');
  assert.equal(parseLabHash('#foo=1&lab=watch-party&x=2'), 'watch-party');
  assert.equal(parseLabHash('#lab=optics%2Daccessibility'), 'optics-accessibility');
  assert.equal(parseLabHash(''), null);
  assert.equal(parseLabHash('#'), null);
  assert.equal(parseLabHash('#foo=bar'), null);
  assert.equal(parseLabHash('#lab='), null);
  assert.equal(parseLabHash(null), null);
  assert.equal(parseLabHash(undefined), null);
  assert.equal(parseLabHash(123), null);
});

test('ensureLabsHubStyles injects the stylesheet once and handles empty documents', () => {
  assert.equal(ensureLabsHubStyles(null), null);
  assert.equal(ensureLabsHubStyles({}), null);

  const doc = new MockDocument();
  const style = ensureLabsHubStyles(doc);
  assert.ok(style);
  assert.equal(style.id, LABS_HUB_STYLE_ID);
  assert.equal(style.tagName, 'STYLE');
  assert.equal(style.textContent, LABS_HUB_CSS);
  assert.ok(doc.head.children.includes(style));
  assert.match(LABS_HUB_CSS, /\.labs-hub__rail/);
  assert.match(LABS_HUB_CSS, /overflow-y:\s*auto/);
  assert.match(LABS_HUB_CSS, /\.labs-hub__stage/);

  const second = ensureLabsHubStyles(doc);
  assert.equal(second, style);
  assert.equal(doc.head.children.length, 1, 'stylesheet is not duplicated');
});

/* ── 4. Mount / lazy selection ──────────────────────────────────────────── */

test('mountLabsHub builds the shell, pills, rail and stays lazy until selected', () => {
  const fixture = createFixture();
  const { hub, container, doc } = fixture;
  assert.ok(hub);
  assert.deepEqual(
    Object.keys(hub).sort(),
    ['destroy', 'getActiveLab', 'getState', 'selectLab', 'setCategory', 'setQuery'].sort(),
  );
  for (const fn of Object.values(hub)) assert.equal(typeof fn, 'function');

  assert.equal(fixture.calls.length, 0, 'no lab module loaded before selection');
  assert.equal(fixture.mounts.length, 0);
  assert.ok(doc.getElementById(LABS_HUB_STYLE_ID), 'stylesheet injected on mount');

  const root = container.children[0];
  assert.equal(root.tagName, 'SECTION');
  assert.equal(root.className, 'labs-hub');
  assert.ok(root.hasAttribute('data-labs-hub'));

  const pills = findAllByAttr(root, 'data-hub-category');
  assert.equal(pills.length, 8);
  assert.equal(pills[0].textContent, 'All 24');
  assert.deepEqual(
    pills.slice(1).map((pill) => pill.textContent),
    ['XR Worlds', 'Audio & Cinema', 'Gaming', 'Voice & AI', 'Productivity', 'Ecosystem', 'Hardware'],
  );
  assert.equal(pills[0].getAttribute('aria-pressed'), 'true');
  assert.ok(pills[0].className.includes('is-active'));

  const railButtons = findAllByAttr(root, 'data-lab-id');
  assert.equal(railButtons.length, 24);
  assert.equal(new Set(railButtons.map((btn) => btn.getAttribute('data-lab-id'))).size, 24);

  const stage = findByAttr(root, 'data-hub-stage');
  assert.ok(stage, 'single stage host exists');
  assert.equal(findByAttr(stage, 'data-hub-state', 'idle') !== null, true);
  const state = hub.getState();
  assert.equal(state.category, 'all');
  assert.equal(state.query, '');
  assert.equal(state.activeLabId, null);
  assert.equal(state.activeLab, null);
  assert.equal(state.status, 'idle');
  assert.equal(state.error, null);
  assert.equal(state.labCount, 24);
  assert.equal(state.visibleLabIds.length, 24);
  assert.deepEqual(state.loadedIds, []);
  assert.equal(hub.getActiveLab(), null);
});

test('mountLabsHub returns null for invalid containers and supports selector strings', () => {
  assert.equal(mountLabsHub(null), null);
  assert.equal(mountLabsHub({}), null);
  const doc = new MockDocument();
  const bare = doc.createElement('div');
  bare.ownerDocument = null;
  assert.equal(mountLabsHub(bare), null, 'fails cleanly when container has no ownerDocument');

  const container = doc.createElement('div');
  doc.body.appendChild(container);
  doc.querySelector = (selector) => (selector === '#labs' ? container : null);
  const previousDocument = globalThis.document;
  globalThis.document = doc;
  try {
    const hub = mountLabsHub('#labs', {
      loader: async () => ({}),
      window: createFakeWindow(),
      autoSelect: false,
    });
    assert.ok(hub);
    assert.equal(container.children.length, 1);
    hub.destroy();
  } finally {
    if (previousDocument === undefined) delete globalThis.document;
    else globalThis.document = previousDocument;
  }
});

test('category pills and instant search filter the rail without loading labs', () => {
  const fixture = createFixture();
  const { hub, container, calls } = fixture;
  const root = container.children[0];
  const rail = () => findByAttr(root, 'data-hub-rail');

  const gamingPill = findByAttr(root, 'data-hub-category', 'Gaming');
  gamingPill.click();
  assert.equal(hub.getState().category, 'Gaming');
  assert.deepEqual(hub.getState().visibleLabIds, ['trackir-cockpit', 'retro-crt']);
  assert.equal(findAllByAttr(rail(), 'data-lab-id').length, 2);
  assert.equal(gamingPill.getAttribute('aria-pressed'), 'true');
  assert.equal(findByAttr(root, 'data-hub-category', 'all').getAttribute('aria-pressed'), 'false');
  assert.equal(calls.length, 0);

  hub.setCategory('xr worlds');
  assert.equal(hub.getState().category, 'XR Worlds');
  assert.equal(findAllByAttr(rail(), 'data-lab-id').length, 5);
  assert.equal(findByAttr(root, 'data-hub-category', 'XR Worlds').getAttribute('aria-pressed'), 'true');

  hub.setCategory('not-a-category');
  assert.equal(hub.getState().category, 'all');
  assert.equal(findAllByAttr(rail(), 'data-lab-id').length, 24);

  const search = findByAttr(root, 'data-hub-search');
  assert.ok(search);
  search.value = 'crt';
  search.dispatchEvent(makeEvent('input', { bubbles: true }));
  assert.equal(hub.getState().query, 'crt');
  assert.deepEqual(hub.getState().visibleLabIds, ['retro-crt']);
  assert.equal(findAllByAttr(rail(), 'data-lab-id').length, 1);
  assert.equal(calls.length, 0);

  const returned = hub.setQuery('  wasm  ');
  assert.equal(search.value, '  wasm  ');
  assert.equal(returned.query, '  wasm  ');
  assert.deepEqual(returned.visibleLabIds, ['bloodxr-arcade', 'live-wasm-runner', 'wasm-bench-charts']);

  hub.setCategory('XR Worlds');
  hub.setQuery('runner');
  assert.deepEqual(hub.getState().visibleLabIds, ['live-wasm-runner']);

  hub.setQuery('zzzz-no-match');
  assert.deepEqual(hub.getState().visibleLabIds, []);
  const empty = findByAttr(rail(), 'data-hub-empty');
  assert.ok(empty, 'empty state shown');
  const reset = findByAttr(empty, 'data-hub-action', 'reset-filters');
  assert.ok(reset);
  reset.click();
  assert.equal(hub.getState().category, 'all');
  assert.equal(hub.getState().query, '');
  assert.equal(search.value, '');
  assert.equal(findAllByAttr(rail(), 'data-lab-id').length, 24);
  assert.equal(calls.length, 0);
});

test('selectLab lazy-loads only the chosen module into the stable stage host', async () => {
  const options = { world: { id: 'demo-world' } };
  const fx = createFixture({ autoSelect: false, labOptions: options });
  await fx.hub.selectLab('retro-crt');

  assert.deepEqual(fx.calls, ['./retro-crt-demo.js'], 'only selected module path loaded');
  assert.equal(fx.mounts.length, 1);
  const mountInfo = fx.mounts[0];
  assert.equal(mountInfo.lab.id, 'retro-crt');
  const stage = findByAttr(fx.container, 'data-hub-stage');
  assert.equal(mountInfo.host, stage, 'mounted directly into the single stage host');
  assert.equal(mountInfo.options.world, options.world, 'labOptions forwarded');
  assert.equal(mountInfo.options.lab.id, 'retro-crt');
  assert.equal(mountInfo.options.hub, fx.hub, 'hub api exposed to lab');

  const state = fx.hub.getState();
  assert.equal(state.status, 'ready');
  assert.equal(state.error, null);
  assert.equal(state.activeLabId, 'retro-crt');
  assert.equal(state.activeLab.id, 'retro-crt');
  assert.deepEqual(state.loadedIds, ['retro-crt']);
  assert.equal(fx.hub.getActiveLab(), 'retro-crt');

  assert.ok(findByAttr(stage, 'data-mounted-lab', 'retro-crt'));
  assert.deepEqual(badgeTexts(fx.container, 'retro-crt'), ['Active', 'Loaded']);
  assert.equal(findByAttr(fx.container, 'data-lab-id', 'retro-crt').getAttribute('aria-selected'), 'true');
  assert.equal(fx.win.location.hash, '#lab=retro-crt');
  assert.ok(fx.win._historyCalls.includes('#lab=retro-crt'));

  // Invalid and unknown ids are ignored without loading anything.
  const before = fx.calls.length;
  assert.equal(await fx.hub.selectLab('nope-not-real'), null);
  assert.equal(fx.calls.length, before);
  assert.equal(fx.hub.getActiveLab(), 'retro-crt');
  fx.hub.destroy();
});

test('switching labs destroys the previous controller before mounting the next', async () => {
  const fixture = createFixture();
  const log = fixture.log;
  const { hub } = fixture;

  const first = await hub.selectLab('retro-crt');
  assert.ok(first);
  assert.deepEqual(log, ['mount:retro-crt']);
  assert.equal(fixture.mounts[0].host, findByAttr(fixture.container, 'data-hub-stage'));

  // Re-selecting the already-active ready lab is a no-op.
  const same = await hub.selectLab('retro-crt');
  assert.equal(same, first);
  assert.deepEqual(log, ['mount:retro-crt']);
  assert.equal(fixture.mounts.length, 1);

  const second = await hub.selectLab('travel-mode');
  assert.ok(second);
  assert.deepEqual(log, ['mount:retro-crt', 'destroy:retro-crt', 'mount:travel-mode']);
  assert.equal(first.destroyed, true);
  assert.equal(second.destroyed, false);
  assert.equal(fixture.mounts.length, 2);
  assert.equal(fixture.mounts[1].host, fixture.mounts[0].host, 'same single stage host reused');
  assert.equal(findByAttr(fixture.container, 'data-mounted-lab', 'retro-crt'), null);
  assert.ok(findByAttr(fixture.container, 'data-mounted-lab', 'travel-mode'));
  assert.equal(hub.getState().activeLabId, 'travel-mode');
  assert.deepEqual(badgeTexts(fixture.container, 'travel-mode'), ['Active', 'Loaded']);
  // Previously loaded label persists in the rail cache state.
  assert.deepEqual(badgeTexts(fixture.container, 'retro-crt'), ['Loaded']);

  // Modules are cached: switching back remounts without calling the loader again.
  const third = await hub.selectLab('retro-crt');
  assert.ok(third);
  assert.notEqual(third, first, 'fresh controller mounted on re-selection');
  assert.equal(second.destroyed, true);
  assert.equal(fixture.calls.filter((spec) => spec === './retro-crt-demo.js').length, 1);
  assert.equal(fixture.calls.filter((spec) => spec === './travel-mode-demo.js').length, 1);
  assert.deepEqual(log, [
    'mount:retro-crt',
    'destroy:retro-crt',
    'mount:travel-mode',
    'destroy:travel-mode',
    'mount:retro-crt',
  ]);
  assert.deepEqual(fixture.hub.getState().loadedIds.sort(), ['retro-crt', 'travel-mode']);
  assert.equal(fixture.win.location.hash, '#lab=retro-crt');
  hub.destroy();
});

test('autoSelect loads only the first lab (or deep link), never all 24', async () => {
  const fixture = createFixture({ autoSelect: true });
  await waitFor(() => fixture.hub.getState().status === 'ready', 'initial lab ready');
  assert.equal(fixture.hub.getActiveLab(), 'bloodxr-arcade');
  assert.deepEqual(fixture.calls, ['./bloodxr-arcade.js']);
  assert.equal(fixture.mounts.length, 1);
  assert.equal(fixture.win.location.hash, '#lab=bloodxr-arcade');
  fixture.hub.destroy();
});

test('async race: a slow stale module never mounts over a newer selection', async () => {
  const doc = new MockDocument();
  const win = createFakeWindow();
  doc.defaultView = win;
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  const log = [];
  let releaseSlow;
  const labA = resolveLabById('retro-crt');
  const labB = resolveLabById('interpreter');

  const loader = (spec) => {
    if (spec === labA.modulePath) {
      return new Promise((resolveLoad) => {
        releaseSlow = () => resolveLoad(moduleFor({ doc }, labA, { log }));
      });
    }
    if (spec === labB.modulePath) {
      return Promise.resolve(moduleFor({ doc }, labB, { log }));
    }
    throw new Error(`Unexpected module path ${spec}`);
  };

  const hub = mountLabsHub(container, { loader, window: win, autoSelect: false });
  const slowPromise = hub.selectLab('retro-crt');
  await flush(1);
  assert.equal(typeof releaseSlow, 'function', 'slow loader started');
  const fastController = await hub.selectLab('interpreter');
  assert.ok(fastController);
  assert.deepEqual(log, ['mount:interpreter']);
  assert.equal(hub.getState().activeLabId, 'interpreter');
  assert.equal(hub.getState().status, 'ready');
  assert.ok(findByAttr(container, 'data-mounted-lab', 'interpreter'));

  releaseSlow();
  const staleResult = await slowPromise;
  assert.equal(staleResult, null, 'stale selection resolves to null');
  assert.deepEqual(log, ['mount:interpreter'], 'stale lab never mounted');
  assert.equal(hub.getState().activeLabId, 'interpreter');
  assert.equal(hub.getState().status, 'ready');
  assert.equal(findByAttr(container, 'data-mounted-lab', 'retro-crt'), null);
  assert.ok(findByAttr(container, 'data-mounted-lab', 'interpreter'));
  hub.destroy();
});

test('loader rejection shows fallback UI, rail error badge and Recovers via Retry', async () => {
  const lab = resolveLabById('retro-crt');
  let attempts = 0;
  const calls = [];
  const doc = new MockDocument();
  const win = createFakeWindow();
  doc.defaultView = win;
  const container = doc.createElement('div');
  doc.body.appendChild(container);

  const loader = async (spec) => {
    calls.push(spec);
    attempts += 1;
    if (attempts === 1) throw new Error('network down');
    assert.equal(spec, lab.modulePath);
    return {
      [lab.mountExport]: (host) => {
        const marker = doc.createElement('div');
        marker.setAttribute('data-mounted-lab', lab.id);
        host.appendChild(marker);
        return {
          destroy() {
            if (marker.parentNode) marker.parentNode.removeChild(marker);
          },
        };
      },
    };
  };

  const hub = mountLabsHub(container, { loader, window: win, autoSelect: false });
  const result = await hub.selectLab('retro-crt');
  assert.equal(result, null);
  const errorState = hub.getState();
  assert.equal(errorState.status, 'error');
  assert.equal(errorState.activeLabId, 'retro-crt');
  assert.match(errorState.error, /network down/);
  assert.deepEqual(errorState.loadedIds, []);

  const stage = findByAttr(container, 'data-hub-stage');
  const errorBox = findByAttr(stage, 'data-hub-state', 'error');
  assert.ok(errorBox, 'error fallback UI rendered');
  assert.match(errorBox.textContent, /Could not load Retro CRT Shader Lab/);
  assert.match(errorBox.textContent, /network down/);
  assert.deepEqual(badgeTexts(container, 'retro-crt'), ['Active', 'Error']);
  assert.equal(calls.length, 1);

  const retry = findByAttr(errorBox, 'data-hub-action', 'retry');
  assert.ok(retry, 'retry button offered');
  retry.click();
  await waitFor(() => hub.getState().status === 'ready', 'retry success');
  assert.equal(calls.length, 2);
  assert.equal(hub.getState().error, null);
  assert.deepEqual(hub.getState().loadedIds, ['retro-crt']);
  assert.equal(findByAttr(stage, 'data-hub-state', 'error'), null);
  assert.ok(findByAttr(stage, 'data-mounted-lab', 'retro-crt'));
  assert.deepEqual(badgeTexts(container, 'retro-crt'), ['Active', 'Loaded']);
  hub.destroy();
});

test('mount throw and missing export surface clear error messages and allow switching away', async () => {
  const labRetro = resolveLabById('retro-crt');
  const labTravel = resolveLabById('travel-mode');
  const doc = new MockDocument();
  const win = createFakeWindow();
  doc.defaultView = win;
  const container = doc.createElement('div');
  doc.body.appendChild(container);

  const loader = async (spec) => {
    if (spec === labRetro.modulePath) {
      return {
        [labRetro.mountExport]: () => {
          throw new Error('mount exploded');
        },
      };
    }
    if (spec === labTravel.modulePath) return {}; // missing export
    throw new Error(`Unexpected spec ${spec}`);
  };

  const hub = mountLabsHub(container, { loader, window: win, autoSelect: false });
  assert.equal(await hub.selectLab('retro-crt'), null);
  assert.equal(hub.getState().status, 'error');
  assert.match(hub.getState().error, /mount exploded/);
  const stage = findByAttr(container, 'data-hub-stage');
  assert.match(findByAttr(stage, 'data-hub-state', 'error').textContent, /mount exploded/);

  assert.equal(await hub.selectLab('travel-mode'), null);
  assert.equal(hub.getState().status, 'error');
  assert.equal(hub.getState().activeLabId, 'travel-mode');
  assert.match(hub.getState().error, /does not export mountTravelModeDemo/);
  assert.match(findByAttr(stage, 'data-hub-state', 'error').textContent, /mountTravelModeDemo/);
  assert.equal(findByAttr(container, 'data-mounted-lab', 'retro-crt'), null);
  hub.destroy();
});

/* ── 5. Deep links & keyboard ───────────────────────────────────────────── */

test('deep link #lab= selects the linked lab on mount and hashchange switches labs', async () => {
  const win = createFakeWindow('#lab=trackir-cockpit');
  const fixture = createFixture({ window: win, autoSelect: true });
  await waitFor(() => fixture.hub.getState().status === 'ready', 'deep-linked lab');
  assert.equal(fixture.hub.getActiveLab(), 'trackir-cockpit');
  assert.deepEqual(fixture.calls, ['./trackir-cockpit-demo.js']);
  assert.equal(fixture.win.location.hash, '#lab=trackir-cockpit');

  fixture.win.location.hash = '#foo=1&lab=optics-accessibility';
  fixture.win.dispatch('hashchange');
  await waitFor(
    () => fixture.hub.getActiveLab() === 'optics-accessibility' && fixture.hub.getState().status === 'ready',
    'hashchange lab',
  );
  assert.deepEqual(fixture.calls, ['./trackir-cockpit-demo.js', './optics-accessibility-lab.js']);
  assert.equal(fixture.destroys.includes('trackir-cockpit'), true);

  // Unknown hash ids are ignored.
  const callsBefore = fixture.calls.length;
  fixture.win.location.hash = '#lab=not-a-real-lab';
  fixture.win.dispatch('hashchange');
  await flush(3);
  assert.equal(fixture.hub.getActiveLab(), 'optics-accessibility');
  assert.equal(fixture.calls.length, callsBefore);
  assert.equal(fixture.hub.getState().status, 'ready');
  fixture.hub.destroy();
});

test('invalid deep link and initialLabId fall back gracefully', async () => {
  const win = createFakeWindow('#lab=unknown-lab');
  const fixture = createFixture({ window: win, autoSelect: true });
  await waitFor(() => fixture.hub.getState().status === 'ready', 'fallback first lab');
  assert.equal(fixture.hub.getActiveLab(), 'bloodxr-arcade');
  assert.equal(fixture.win.location.hash, '#lab=bloodxr-arcade');
  fixture.hub.destroy();

  const fixture2 = createFixture({ initialLabId: 'puck-companion', autoSelect: true });
  await waitFor(() => fixture2.hub.getState().status === 'ready', 'initialLabId');
  assert.equal(fixture2.hub.getActiveLab(), 'puck-companion');
  assert.deepEqual(fixture2.calls, ['./puck-companion-web.js']);
  fixture2.hub.destroy();

  const fixture3 = createFixture({ autoSelect: true, category: 'Gaming', query: 'crt' });
  await waitFor(() => fixture3.hub.getState().status === 'ready', 'filtered initial selection');
  assert.equal(fixture3.hub.getActiveLab(), 'retro-crt');
  assert.equal(fixture3.hub.getState().category, 'Gaming');
  assert.equal(fixture3.hub.getState().query, 'crt');
  fixture3.hub.destroy();
});

test('ArrowLeft/ArrowRight cycles visible labs and ignores typing/modifier keys', async () => {
  const fixture = createFixture();
  const { hub, container } = fixture;
  const root = container.children[0];
  const press = (target, key, props = {}) =>
    target.dispatchEvent(makeEvent('keydown', { key, target, bubbles: true, ...props }));

  // No active lab -> both directions start at first visible lab.
  let event = makeEvent('keydown', { key: 'ArrowRight', target: root, bubbles: true });
  root.dispatchEvent(event);
  assert.equal(event.defaultPrevented, true);
  await waitFor(() => hub.getState().status === 'ready', 'first arrow selection');
  assert.equal(hub.getActiveLab(), 'bloodxr-arcade');

  press(root, 'ArrowRight');
  await waitFor(() => hub.getState().activeLabId === 'live-wasm-runner', 'right arrow');
  await waitFor(() => hub.getState().status === 'ready', 'right arrow ready');

  press(root, 'ArrowLeft');
  await waitFor(() => hub.getState().activeLabId === 'bloodxr-arcade', 'left arrow');
  await waitFor(() => hub.getState().status === 'ready', 'left arrow ready');

  // Wrap backwards from first to last.
  press(root, 'ArrowLeft');
  await waitFor(() => hub.getState().activeLabId === 'perf-profiler', 'wrap last');
  await waitFor(() => hub.getState().status === 'ready', 'wrap last ready');

  // Wrap forwards from last to first.
  press(root, 'ArrowRight');
  await waitFor(() => hub.getState().activeLabId === 'bloodxr-arcade', 'wrap first');
  await waitFor(() => hub.getState().status === 'ready', 'wrap first ready');

  // Typing targets, modifier combos and non-arrow keys do nothing.
  const activeBefore = hub.getActiveLab();
  const search = findByAttr(root, 'data-hub-search');
  const typingEvent = makeEvent('keydown', { key: 'ArrowRight', target: search, bubbles: true });
  search.dispatchEvent(typingEvent);
  assert.equal(typingEvent.defaultPrevented, false);
  const modifiedEvent = makeEvent('keydown', { key: 'ArrowRight', target: root, ctrlKey: true, bubbles: true });
  root.dispatchEvent(modifiedEvent);
  assert.equal(modifiedEvent.defaultPrevented, false);
  const otherEvent = makeEvent('keydown', { key: 'ArrowDown', target: root, bubbles: true });
  root.dispatchEvent(otherEvent);
  assert.equal(otherEvent.defaultPrevented, false);
  await flush(3);
  assert.equal(hub.getActiveLab(), activeBefore);

  // Keyboard cycling respects the active filter.
  hub.setCategory('Gaming');
  hub.setQuery('crt');
  assert.deepEqual(hub.getState().visibleLabIds, ['retro-crt']);
  press(root, 'ArrowRight');
  await waitFor(() => hub.getActiveLab() === 'retro-crt', 'filtered arrow');

  hub.setQuery('no-match-at-all');
  const beforeEmpty = hub.getActiveLab();
  press(root, 'ArrowRight');
  await flush(2);
  assert.equal(hub.getActiveLab(), beforeEmpty);
  hub.destroy();
});

/* ── 6. Destroy lifecycle ───────────────────────────────────────────────── */

test('destroy tears down active controller, listeners and DOM, and is idempotent', async () => {
  const fixture = createFixture();
  const { hub, container, win } = fixture;
  await hub.selectLab('retro-crt');
  const root = container.children[0];
  const stage = findByAttr(root, 'data-hub-stage');
  assert.equal(fixture.destroys.length, 0);
  assert.equal((win._listeners.get('hashchange') || []).length, 1);
  assert.equal((root._listeners.get('keydown') || []).length, 1);

  const destroyed = hub.destroy();
  assert.equal(destroyed, true);
  assert.deepEqual(fixture.destroys, ['retro-crt']);
  assert.equal(fixture.mounts[0].host, stage);
  assert.equal(container.children.length, 0, 'hub root removed from container');
  assert.equal((win._listeners.get('hashchange') || []).length, 0, 'hashchange listener removed');
  assert.equal((root._listeners.get('keydown') || []).length, 0, 'keydown listener removed');

  const callsBefore = fixture.calls.length;
  assert.equal(hub.destroy(), false, 'second destroy is a no-op');
  assert.equal(await hub.selectLab('travel-mode'), null, 'selection disabled after destroy');
  assert.equal(fixture.calls.length, callsBefore, 'no lazy import after destroy');
  assert.equal(hub.getActiveLab(), null);
  assert.equal(hub.getState().destroyed, true);
  assert.equal(hub.setCategory('Gaming').destroyed, true);
  assert.equal(hub.setQuery('x').destroyed, true);
  assert.equal(fixture.destroys.length, 1, 'controller destroy not repeated');

  // Detached root no longer reacts to keyboard events.
  root.dispatchEvent(makeEvent('keydown', { key: 'ArrowRight', target: root, bubbles: true }));
  await flush(2);
  assert.equal(fixture.calls.length, callsBefore);
});

test('destroy during a pending load prevents the stale mount', async () => {
  const lab = resolveLabById('retro-crt');
  const doc = new MockDocument();
  const win = createFakeWindow();
  doc.defaultView = win;
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  let release;
  let mounted = false;

  const loader = (spec) =>
    new Promise((resolveLoad) => {
      release = () =>
        resolveLoad({
          [lab.mountExport]: (host) => {
            mounted = true;
            const marker = doc.createElement('div');
            marker.setAttribute('data-mounted-lab', lab.id);
            host.appendChild(marker);
            return {
              destroy() {
                mounted = false;
              },
            };
          },
        });
    });

  const hub = mountLabsHub(container, { loader, window: win, autoSelect: false });
  const pending = hub.selectLab('retro-crt');
  await flush(1);
  assert.equal(typeof release, 'function');
  assert.equal(hub.getState().status, 'loading');
  assert.equal(hub.destroy(), true);
  release();
  const result = await pending;
  assert.equal(result, null);
  assert.equal(mounted, false);
  assert.equal(container.children.length, 0);
  assert.equal((win._listeners.get('hashchange') || []).length, 0);
});

test('a throwing previous controller destroy still lets the next lab mount', async () => {
  const doc = new MockDocument();
  const win = createFakeWindow();
  doc.defaultView = win;
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  const log = [];
  const loader = async (spec) => {
    const lab = LAB_CATALOG.find((item) => item.modulePath === spec);
    return {
      [lab.mountExport]: (host) => {
        log.push(`mount:${lab.id}`);
        const marker = doc.createElement('div');
        marker.setAttribute('data-mounted-lab', lab.id);
        host.appendChild(marker);
        return {
          destroy() {
            log.push(`destroy:${lab.id}`);
            if (lab.id === 'retro-crt') throw new Error('teardown exploded');
            if (marker.parentNode) marker.parentNode.removeChild(marker);
          },
        };
      },
    };
  };

  const hub = mountLabsHub(container, { loader, window: win, autoSelect: false });
  await hub.selectLab('retro-crt');
  const next = await hub.selectLab('travel-mode');
  assert.ok(next);
  assert.deepEqual(log, ['mount:retro-crt', 'destroy:retro-crt', 'mount:travel-mode']);
  assert.equal(hub.getState().status, 'ready');
  assert.equal(hub.getState().activeLabId, 'travel-mode');
  assert.ok(findByAttr(container, 'data-mounted-lab', 'travel-mode'));
  hub.destroy();
});

test('works without a window object and accepts async mount results', async () => {
  const lab = resolveLabById('watch-party');
  const doc = new MockDocument();
  doc.defaultView = null;
  const container = doc.createElement('div');
  doc.body.appendChild(container);
  let destroyed = false;

  const loader = async (spec) => {
    assert.equal(spec, lab.modulePath);
    return {
      [lab.mountExport]: async (host) => {
        const marker = doc.createElement('div');
        marker.setAttribute('data-mounted-lab', lab.id);
        host.appendChild(marker);
        await Promise.resolve();
        return {
          destroy() {
            destroyed = true;
            if (marker.parentNode) marker.parentNode.removeChild(marker);
          },
        };
      },
    };
  };

  const hub = mountLabsHub(container, {
    loader,
    window: null,
    autoSelect: false,
  });
  const controller = await hub.selectLab('watch-party');
  assert.ok(controller);
  assert.equal(hub.getState().status, 'ready');
  assert.equal(hub.getState().activeLabId, 'watch-party');
  assert.ok(findByAttr(container, 'data-mounted-lab', 'watch-party'));
  assert.equal(await hub.selectLab('nope'), null);
  hub.destroy();
  assert.equal(destroyed, true);
  assert.equal(container.children.length, 0);
});
