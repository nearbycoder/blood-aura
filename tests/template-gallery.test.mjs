// Blood Aura — 12 Spatial Workspace Blueprints Gallery tests.
// Covers catalog integrity, canonical protocol mirroring, filtering, top-down
// 6DoF FOV mini-map SVG rendering, AuraCommand sequence compilation, live
// SpatialWorld application, and full interactive mount/destroy lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  MODES,
  MODE_BY_ID,
  ARRANGE_LAYOUTS,
  LAYOUT_BY_ID,
  APP_BY_ID,
  DIM_LABELS,
  COMMAND_NAMES,
} from '../site/js/protocol-data.js';
import { SpatialWorld } from '../site/js/world.js';
import {
  WORKSPACE_BLUEPRINTS,
  BLUEPRINT_CATEGORIES,
  BLUEPRINT_LAYOUT_DEFAULTS,
  REFRESH_RATES,
  PUCK_BATTERY_WH,
  BLUEPRINT_STYLE_ID,
  BLUEPRINT_GALLERY_CSS,
  estimateBlueprintWatts,
  estimateBlueprintBatteryHours,
  getBlueprint,
  validateBlueprint,
  filterBlueprints,
  buildBlueprintMiniMapSvg,
  buildBlueprintProtocolSequence,
  applyBlueprintToWorld,
  mountTemplateGallery,
} from '../site/js/template-gallery.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/template-gallery.js');
const SHARED_PROTOCOL_PATH = join(ROOT, 'shared/protocol/aura_commands.json');

const EXPECTED_NAMES = [
  'Full-Stack 5-Panel Dev Studio',
  'IMAX 200" Private Cinema',
  '120Hz Hyper Gaming Cockpit',
  'Airplane Red-Eye Focus Pod',
  'Sim-Racing 6DoF Telemetry Rig',
  'Day Trader Quad Command Wall',
  'Spatial Podcast & Music Studio',
  'Smart Home Living Room Wall',
  'Live Streamer Broadcast Desk',
  '9-Language Travel Interpreter',
  'Minimalist Zen Reading Sanctuary',
  'Kitchen Hands-Free Recipe HUD',
];

const EXPECTED_CATEGORIES = ['Coding', 'Cinema', 'Gaming', 'Travel', 'Creative', 'Focus'];
const CANONICAL_MODES = ['command_center', 'imax_cinema', 'hyper_gaming', 'focus_pod', 'spatial_party'];
const CANONICAL_LAYOUTS = [
  'panoramic_arc',
  'cinema_hero',
  'tiered_wall',
  'carousel_ring',
  'gaming_cockpit',
  'stacked_focus',
];

const escapeHtmlLike = (value) =>
  String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] ?? ch));

const unescapeHtml = (value) =>
  String(value ?? '')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&amp;/g, '&');

const countOccurrences = (text, needle) => String(text).split(needle).length - 1;

const approx = (actual, expected, epsilon = 1e-6) => {
  assert.ok(Math.abs(actual - expected) <= epsilon, `expected ${actual} to be within ${epsilon} of ${expected}`);
};

/* ── Headless DOM mocks ───────────────────────────────────────────────────── */

function createMockDocument() {
  const headChildren = [];
  const docListeners = new Map();
  const doc = {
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
        attrs: {},
        setAttribute(key, value) {
          this.attrs[key] = String(value);
        },
        getAttribute(key) {
          return Object.prototype.hasOwnProperty.call(this.attrs, key) ? this.attrs[key] : null;
        },
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
    addEventListener(type, fn) {
      if (!docListeners.has(type)) docListeners.set(type, []);
      docListeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = docListeners.get(type) || [];
      const index = list.indexOf(fn);
      if (index >= 0) list.splice(index, 1);
    },
    dispatch(type, event = {}) {
      for (const fn of [...(docListeners.get(type) || [])]) fn(event);
    },
    listenerCount(type) {
      return (docListeners.get(type) || []).length;
    },
    _headChildren: headChildren,
    _listeners: docListeners,
  };
  return doc;
}

function createMockContainer(doc) {
  const listeners = new Map();
  const container = {
    innerHTML: '',
    ownerDocument: doc || null,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const index = list.indexOf(fn);
      if (index >= 0) list.splice(index, 1);
    },
    querySelector() {
      return null;
    },
    querySelectorAll() {
      return [];
    },
    dispatch(type, event = {}) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    listenerCount(type) {
      return (listeners.get(type) || []).length;
    },
    totalListeners() {
      return [...listeners.values()].reduce((sum, list) => sum + list.length, 0);
    },
    _listeners: listeners,
  };
  return container;
}

function targetWith(attrs = {}, props = {}) {
  const target = {
    defaultPrevented: false,
    ...props,
    getAttribute(name) {
      return Object.prototype.hasOwnProperty.call(attrs, name) ? attrs[name] : null;
    },
    hasAttribute(name) {
      return Object.prototype.hasOwnProperty.call(attrs, name);
    },
    closest(selector) {
      if (typeof selector !== 'string' || selector[0] !== '[' || selector[selector.length - 1] !== ']') return null;
      const key = selector.slice(1, -1);
      return Object.prototype.hasOwnProperty.call(attrs, key) ? target : null;
    },
    preventDefault() {
      target.defaultPrevented = true;
    },
  };
  return target;
}

function clickAction(container, action, extra = {}) {
  container.dispatch('click', {
    target: targetWith({ 'data-tg-action': action, ...extra }),
  });
}

function mountWith(options = {}) {
  const doc = options.doc || createMockDocument();
  const container = options.container || createMockContainer(doc);
  const api = mountTemplateGallery(container, options.mountOptions || {});
  return { doc, container, api };
}

function createRecordingWorld({ failOn = null, throwOn = null, returnFalseOn = null } = {}) {
  const calls = [];
  return {
    calls,
    execute(name, args, meta) {
      calls.push({ name, args, meta });
      if (throwOn && name === throwOn) throw new Error(`synthetic throw on ${name}`);
      if (returnFalseOn && name === returnFalseOn) {
        return { ok: false, error: `${name} rejected by mock world`, message: 'rejected' };
      }
      return { ok: true, message: `${name} ok` };
    },
  };
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 1. Module hygiene + catalog integrity
 * ───────────────────────────────────────────────────────────────────────────── */

test('module file exists, is zero-dependency, and imports only canonical protocol data', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/template-gallery.js must exist');
  const source = readFileSync(JS_PATH, 'utf8');
  assert.ok(statSync(JS_PATH).size > 12000, 'module should be a substantial implementation');
  assert.match(source, /^\/\/ Blood Aura — 12 Spatial Workspace Blueprints Gallery\./);

  const imports = [...source.matchAll(/^\s*import\s+[^;]*?from\s+['"]([^'"]+)['"]/gm)].map((match) => match[1]);
  assert.deepEqual(imports, ['./protocol-data.js'], 'only the local canonical protocol catalog may be imported');
  assert.doesNotMatch(source, /\brequire\s*\(/, 'must be a pure ES module');
  assert.doesNotMatch(source, /\bimport\s*\(/, 'must not dynamically import');
  const withoutSvgNamespace = source.replace(/http:\/\/www\.w3\.org\/2000\/svg/g, '');
  assert.doesNotMatch(withoutSvgNamespace, /https?:\/\//, 'no network dependencies');
  assert.doesNotMatch(source, /\bfetch\s*\(|XMLHttpRequest/, 'must not perform network I/O');
  assert.match(source, /no DOM access happens at import time/i);
  // Ensure no top-level document/window access outside guarded functions.
  const firstFunctionIndex = source.indexOf('function ');
  const topLevel = source.slice(0, firstFunctionIndex);
  assert.doesNotMatch(topLevel, /\bdocument\./, 'no top-level document access');
  assert.doesNotMatch(topLevel, /\bwindow\./, 'no top-level window access');
});

test('BLUEPRINT_CATEGORIES exposes the six canonical categories in gallery order, frozen', () => {
  assert.ok(Object.isFrozen(BLUEPRINT_CATEGORIES));
  assert.deepEqual([...BLUEPRINT_CATEGORIES], EXPECTED_CATEGORIES);
  assert.equal(BLUEPRINT_CATEGORIES.length, 6);
});

test('WORKSPACE_BLUEPRINTS contains exactly the 12 curated blueprints with expected names', () => {
  assert.ok(Array.isArray(WORKSPACE_BLUEPRINTS));
  assert.ok(Object.isFrozen(WORKSPACE_BLUEPRINTS));
  assert.equal(WORKSPACE_BLUEPRINTS.length, 12);
  assert.deepEqual(WORKSPACE_BLUEPRINTS.map((blueprint) => blueprint.name).sort(), [...EXPECTED_NAMES].sort());

  const ids = WORKSPACE_BLUEPRINTS.map((blueprint) => blueprint.id);
  assert.equal(new Set(ids).size, 12, 'blueprint ids must be unique');
  ids.forEach((id) => assert.match(id, /^[a-z][a-z0-9_]*$/, `id "${id}" should be lowercase snake_case`));
});

test('every blueprint is deeply frozen and covers all canonical categories evenly', () => {
  const categoryCounts = Object.fromEntries(EXPECTED_CATEGORIES.map((category) => [category, 0]));
  for (const blueprint of WORKSPACE_BLUEPRINTS) {
    assert.ok(Object.isFrozen(blueprint), `${blueprint.id} must be frozen`);
    assert.ok(Object.isFrozen(blueprint.panels), `${blueprint.id}.panels must be frozen`);
    blueprint.panels.forEach((panel) => assert.ok(Object.isFrozen(panel), `${blueprint.id} panel must be frozen`));
    assert.ok(BLUEPRINT_CATEGORIES.includes(blueprint.category), `${blueprint.id} has unknown category ${blueprint.category}`);
    categoryCounts[blueprint.category] += 1;
  }
  for (const category of EXPECTED_CATEGORIES) {
    assert.equal(categoryCounts[category], 2, `${category} should have exactly 2 blueprints`);
  }
  assert.equal(getBlueprint('imax_private_cinema').name, 'IMAX 200" Private Cinema');
  assert.equal(getBlueprint('imax_private_cinema'), WORKSPACE_BLUEPRINTS.find((bp) => bp.id === 'imax_private_cinema'));
  assert.equal(getBlueprint('does_not_exist'), null);
  assert.equal(getBlueprint(null), null);
});

test('every blueprint validates against canonical modes, layouts, dimming and refresh rates', () => {
  assert.deepEqual([...REFRESH_RATES], [72, 90, 120]);
  assert.equal(DIM_LABELS.length, 6);
  assert.equal(PUCK_BATTERY_WH, 34.84);

  assert.deepEqual(Object.keys(BLUEPRINT_LAYOUT_DEFAULTS).sort(), [...CANONICAL_LAYOUTS].sort());
  assert.deepEqual(BLUEPRINT_LAYOUT_DEFAULTS.panoramic_arc, { curvatureDeg: 24, radiusMeters: 2.1 });
  assert.deepEqual(BLUEPRINT_LAYOUT_DEFAULTS.cinema_hero, { curvatureDeg: 42, radiusMeters: 3.2 });
  assert.deepEqual(BLUEPRINT_LAYOUT_DEFAULTS.tiered_wall, { curvatureDeg: 18, radiusMeters: 2.4 });
  assert.deepEqual(BLUEPRINT_LAYOUT_DEFAULTS.carousel_ring, { curvatureDeg: 20, radiusMeters: 2.0 });
  assert.deepEqual(BLUEPRINT_LAYOUT_DEFAULTS.gaming_cockpit, { curvatureDeg: 30, radiusMeters: 1.8 });
  assert.deepEqual(BLUEPRINT_LAYOUT_DEFAULTS.stacked_focus, { curvatureDeg: 12, radiusMeters: 1.7 });

  const seenModes = new Set();
  const seenLayouts = new Set();
  const seenHz = new Set();
  const seenDimming = new Set();

  for (const blueprint of WORKSPACE_BLUEPRINTS) {
    assert.deepEqual(validateBlueprint(blueprint), [], `${blueprint.id} should be valid`);
    const requiredKeys = [
      'id', 'name', 'category', 'mode', 'layout', 'dimming', 'refreshHz',
      'panels', 'voiceCommand', 'estimatedWatts', 'batteryHours',
    ];
    assert.deepEqual(Object.keys(blueprint).sort(), [...requiredKeys].sort());
    assert.ok(CANONICAL_MODES.includes(blueprint.mode));
    assert.ok(MODE_BY_ID[blueprint.mode], `${blueprint.id} mode must exist in canonical catalog`);
    assert.ok(CANONICAL_LAYOUTS.includes(blueprint.layout));
    assert.ok(LAYOUT_BY_ID[blueprint.layout], `${blueprint.id} layout must exist in canonical catalog`);
    assert.ok(Number.isInteger(blueprint.dimming) && blueprint.dimming >= 0 && blueprint.dimming <= 5);
    assert.ok(REFRESH_RATES.includes(blueprint.refreshHz));
    assert.match(blueprint.voiceCommand, /^Aura, /);
    assert.ok(blueprint.panels.length >= 2 && blueprint.panels.length <= 6);

    seenModes.add(blueprint.mode);
    seenLayouts.add(blueprint.layout);
    seenHz.add(blueprint.refreshHz);
    seenDimming.add(blueprint.dimming);

    const labels = new Set();
    for (const panel of blueprint.panels) {
      assert.deepEqual(
        Object.keys(panel).sort(),
        ['appId', 'curve', 'depthM', 'label', 'pitchDeg', 'widthDeg', 'yawDeg'],
      );
      assert.ok(APP_BY_ID[panel.appId], `${blueprint.id} panel appId "${panel.appId}" must be a canonical app`);
      assert.ok(typeof panel.label === 'string' && panel.label.length > 0);
      assert.ok(!labels.has(panel.label), `${blueprint.id} panel labels should be unique`);
      labels.add(panel.label);
      assert.ok(Number.isFinite(panel.yawDeg) && panel.yawDeg >= -75 && panel.yawDeg <= 75);
      assert.ok(Number.isFinite(panel.pitchDeg) && panel.pitchDeg >= -25 && panel.pitchDeg <= 25);
      assert.ok(panel.depthM >= 1 && panel.depthM <= 3.5);
      assert.ok(panel.widthDeg >= 16 && panel.widthDeg <= 70);
      assert.ok(panel.curve >= 0 && panel.curve <= 60);
    }
    assert.equal(blueprint.panels.filter((panel) => Math.abs(panel.yawDeg) < 8).length >= 1, true, `${blueprint.id} needs a centred hero panel`);

    assert.equal(blueprint.estimatedWatts, estimateBlueprintWatts(blueprint.panels.length, blueprint.refreshHz, blueprint.dimming));
    assert.ok(blueprint.estimatedWatts > 1 && blueprint.estimatedWatts < 15);
    assert.equal(blueprint.batteryHours, estimateBlueprintBatteryHours(blueprint.estimatedWatts));
    assert.equal(blueprint.batteryHours, Math.round((34.84 / blueprint.estimatedWatts) * 10) / 10);
    assert.ok(blueprint.batteryHours > 1 && blueprint.batteryHours < 20);
  }

  assert.deepEqual([...seenModes].sort(), [...CANONICAL_MODES].sort(), 'all 5 canonical modes should be represented');
  assert.deepEqual([...seenLayouts].sort(), [...CANONICAL_LAYOUTS].sort(), 'all 6 canonical layouts should be represented');
  assert.deepEqual([...seenHz].sort((a, b) => a - b), [72, 90, 120], 'all 3 refresh rates should be represented');
  assert.ok(seenDimming.has(0) && seenDimming.has(5), 'dimming should span 0..5');
});

test('curated blueprints match their signature mode/layout/dimming/refresh setups', () => {
  const byName = Object.fromEntries(WORKSPACE_BLUEPRINTS.map((blueprint) => [blueprint.name, blueprint]));

  const dev = byName['Full-Stack 5-Panel Dev Studio'];
  assert.equal(dev.category, 'Coding');
  assert.equal(dev.mode, 'command_center');
  assert.equal(dev.layout, 'panoramic_arc');
  assert.equal(dev.dimming, 2);
  assert.equal(dev.refreshHz, 90);
  assert.equal(dev.panels.length, 5);
  assert.equal(dev.panels[0].appId, 'vscode');

  const cinema = byName['IMAX 200" Private Cinema'];
  assert.equal(cinema.category, 'Cinema');
  assert.equal(cinema.mode, 'imax_cinema');
  assert.equal(cinema.layout, 'cinema_hero');
  assert.equal(cinema.dimming, 5);
  assert.equal(cinema.refreshHz, 90);
  assert.ok(cinema.panels[0].widthDeg >= 60);

  const gaming = byName['120Hz Hyper Gaming Cockpit'];
  assert.equal(gaming.category, 'Gaming');
  assert.equal(gaming.mode, 'hyper_gaming');
  assert.equal(gaming.layout, 'gaming_cockpit');
  assert.equal(gaming.dimming, 4);
  assert.equal(gaming.refreshHz, 120);
  assert.equal(gaming.panels[0].appId, 'dpin');

  const airplane = byName['Airplane Red-Eye Focus Pod'];
  assert.equal(airplane.category, 'Travel');
  assert.equal(airplane.mode, 'focus_pod');
  assert.equal(airplane.layout, 'stacked_focus');
  assert.equal(airplane.refreshHz, 72);

  const sim = byName['Sim-Racing 6DoF Telemetry Rig'];
  assert.equal(sim.category, 'Gaming');
  assert.equal(sim.mode, 'hyper_gaming');
  assert.equal(sim.refreshHz, 120);
  assert.equal(sim.panels.length, 5);

  const trader = byName['Day Trader Quad Command Wall'];
  assert.equal(trader.category, 'Coding');
  assert.equal(trader.mode, 'command_center');
  assert.equal(trader.layout, 'tiered_wall');

  const podcast = byName['Spatial Podcast & Music Studio'];
  assert.equal(podcast.category, 'Creative');
  assert.equal(podcast.mode, 'command_center');
  assert.equal(podcast.panels.length, 5);

  const smartHome = byName['Smart Home Living Room Wall'];
  assert.equal(smartHome.category, 'Cinema');
  assert.equal(smartHome.mode, 'spatial_party');
  assert.equal(smartHome.refreshHz, 72);
  assert.equal(smartHome.dimming, 1);

  const streamer = byName['Live Streamer Broadcast Desk'];
  assert.equal(streamer.category, 'Creative');
  assert.equal(streamer.layout, 'tiered_wall');

  const interpreter = byName['9-Language Travel Interpreter'];
  assert.equal(interpreter.category, 'Travel');
  assert.equal(interpreter.mode, 'spatial_party');
  assert.equal(interpreter.layout, 'carousel_ring');
  assert.equal(interpreter.dimming, 0);
  assert.equal(interpreter.panels.length, 5);

  const zen = byName['Minimalist Zen Reading Sanctuary'];
  assert.equal(zen.category, 'Focus');
  assert.equal(zen.mode, 'focus_pod');
  assert.equal(zen.layout, 'stacked_focus');
  assert.equal(zen.refreshHz, 72);
  assert.equal(zen.panels.length, 3);

  const kitchen = byName['Kitchen Hands-Free Recipe HUD'];
  assert.equal(kitchen.category, 'Focus');
  assert.equal(kitchen.mode, 'focus_pod');
  assert.equal(kitchen.dimming, 1);
  assert.equal(kitchen.refreshHz, 72);
});

test('validateBlueprint reports invalid fields clearly', () => {
  const bad = {
    id: '',
    name: '',
    category: '',
    mode: 'turbo_mode',
    layout: 'spiral_void',
    dimming: 9,
    refreshHz: 144,
    panels: [],
    voiceCommand: '',
    estimatedWatts: 0,
    batteryHours: -1,
  };
  const errors = validateBlueprint(bad);
  assert.ok(errors.some((message) => message.includes('id')));
  assert.ok(errors.some((message) => message.includes('name')));
  assert.ok(errors.some((message) => message.includes('mode')));
  assert.ok(errors.some((message) => message.includes('layout')));
  assert.ok(errors.some((message) => message.includes('dimming')));
  assert.ok(errors.some((message) => message.includes('refreshHz')));
  assert.ok(errors.some((message) => message.includes('panels')));
  assert.ok(errors.some((message) => message.includes('voiceCommand')));
  assert.ok(errors.some((message) => message.includes('estimatedWatts')));
  assert.ok(errors.some((message) => message.includes('batteryHours')));
  assert.deepEqual(validateBlueprint(null), ['blueprint must be an object']);

  const badPanel = {
    ...WORKSPACE_BLUEPRINTS[0],
    dimming: 2.5,
    panels: [{ appId: '', label: '', yawDeg: NaN, pitchDeg: 0, depthM: 2, widthDeg: 20, curve: 10 }],
  };
  const panelErrors = validateBlueprint(badPanel);
  assert.ok(panelErrors.some((message) => message.includes('panels[0].appId')));
  assert.ok(panelErrors.some((message) => message.includes('panels[0].label')));
  assert.ok(panelErrors.some((message) => message.includes('panels[0].yawDeg')));
  assert.ok(panelErrors.some((message) => message.includes('dimming')));
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 2. filterBlueprints
 * ───────────────────────────────────────────────────────────────────────────── */

test('filterBlueprints returns all blueprints with no filters or all/* values', () => {
  assert.equal(filterBlueprints().length, 12);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS).length, 12);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS, {}).length, 12);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'all', mode: 'all', query: '' }).length, 12);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'ALL', mode: '*', query: '   ' }).length, 12);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: '  ', mode: ' ' }).map((bp) => bp.id), WORKSPACE_BLUEPRINTS.map((bp) => bp.id));
  assert.deepEqual(filterBlueprints(null, undefined), WORKSPACE_BLUEPRINTS);
});

test('filterBlueprints filters by category case-insensitively', () => {
  const gaming = filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Gaming' });
  assert.deepEqual(gaming.map((bp) => bp.id).sort(), ['hyper_gaming_cockpit', 'sim_racing_rig']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'gaming' }).map((bp) => bp.id), gaming.map((bp) => bp.id));
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: '  gAmInG ' }).map((bp) => bp.id), gaming.map((bp) => bp.id));

  const travel = filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Travel' });
  assert.deepEqual(travel.map((bp) => bp.name).sort(), ['9-Language Travel Interpreter', 'Airplane Red-Eye Focus Pod']);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Coding' }).length, 2);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Cinema' }).length, 2);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Creative' }).length, 2);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Focus' }).length, 2);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Sports' }), []);
});

test('filterBlueprints filters by canonical mode and combines with category', () => {
  const hyper = filterBlueprints(WORKSPACE_BLUEPRINTS, { mode: 'hyper_gaming' });
  assert.deepEqual(hyper.map((bp) => bp.id).sort(), ['hyper_gaming_cockpit', 'sim_racing_rig']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { mode: 'imax_cinema' }).map((bp) => bp.id), ['imax_private_cinema']);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS, { mode: 'focus_pod' }).length, 3);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS, { mode: 'spatial_party' }).length, 2);
  assert.equal(filterBlueprints(WORKSPACE_BLUEPRINTS, { mode: 'command_center' }).length, 4);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { mode: 'unknown_mode' }), []);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { mode: 'FOCUS_POD' }).length, 3);

  const combined = filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Gaming', mode: 'hyper_gaming' });
  assert.deepEqual(combined.map((bp) => bp.id).sort(), ['hyper_gaming_cockpit', 'sim_racing_rig']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Travel', mode: 'focus_pod' }).map((bp) => bp.id), ['airplane_focus_pod']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Cinema', mode: 'hyper_gaming' }), []);
});

test('filterBlueprints performs tokenized full-text search across names, panels, modes and voice commands', () => {
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: 'imax' }).map((bp) => bp.id), ['imax_private_cinema']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: '  SIM   racing ' }).map((bp) => bp.id), ['sim_racing_rig']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: 'sleep soundscape' }).map((bp) => bp.id), ['airplane_focus_pod']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: 'red-eye' }).map((bp) => bp.id), ['airplane_focus_pod']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: 'dpin' }).map((bp) => bp.id).sort(), ['hyper_gaming_cockpit', 'live_streamer_desk', 'sim_racing_rig']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: 'focus pod' }).map((bp) => bp.id).sort(), ['airplane_focus_pod', 'kitchen_recipe_hud', 'zen_reading_sanctuary']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: 'camera return' }).map((bp) => bp.id), ['live_streamer_desk']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: 'translation translator' }).map((bp) => bp.id), []);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: 'interpreter' }).map((bp) => bp.id), ['travel_interpreter']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: 'quad command' }).map((bp) => bp.id), ['day_trader_wall']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { query: 'nonexistent token' }), []);

  const combined = filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Gaming', mode: 'hyper_gaming', query: 'telemetry' });
  assert.deepEqual(combined.map((bp) => bp.id), ['sim_racing_rig']);
  assert.deepEqual(filterBlueprints(WORKSPACE_BLUEPRINTS, { category: 'Travel', query: 'telemetry' }), []);
});

test('filterBlueprints supports custom arrays, returns new arrays, and does not mutate inputs', () => {
  const custom = [
    { id: 'a', name: 'Alpha Studio', category: 'Coding', mode: 'command_center', layout: 'panoramic_arc', voiceCommand: 'Aura, alpha', panels: [{ appId: 'vscode', label: 'Editor' }] },
    { id: 'b', name: 'Beta Cinema', category: 'Cinema', mode: 'imax_cinema', layout: 'cinema_hero', voiceCommand: 'Aura, beta', panels: [{ appId: 'plex', label: 'Movie' }] },
  ];
  const snapshot = JSON.stringify(custom);
  const result = filterBlueprints(custom, { category: 'Cinema' });
  assert.deepEqual(result.map((bp) => bp.id), ['b']);
  assert.notEqual(result, custom);
  assert.deepEqual(filterBlueprints(custom, { query: 'editor' }).map((bp) => bp.id), ['a']);
  assert.deepEqual(filterBlueprints([], {}), []);
  assert.equal(JSON.stringify(custom), snapshot, 'filterBlueprints must not mutate the source list');
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 3. buildBlueprintMiniMapSvg
 * ───────────────────────────────────────────────────────────────────────────── */

test('buildBlueprintMiniMapSvg renders a valid 70° FOV top-down schematic for every blueprint', () => {
  for (const blueprint of WORKSPACE_BLUEPRINTS) {
    const svg = buildBlueprintMiniMapSvg(blueprint);
    assert.equal(typeof svg, 'string');
    assert.ok(svg.startsWith('<svg '), `${blueprint.id} svg should start with <svg`);
    assert.ok(svg.trimEnd().endsWith('</svg>'), `${blueprint.id} svg should be closed`);
    assert.match(svg, /xmlns="http:\/\/www\.w3\.org\/2000\/svg"/);
    assert.match(svg, /viewBox="0 0 320 200"/);
    assert.match(svg, /width="320" height="200"/);
    assert.match(svg, /role="img"/);
    assert.ok(svg.includes(`data-blueprint-id="${escapeHtmlLike(blueprint.id)}"`));
    assert.ok(svg.includes(`data-panel-count="${blueprint.panels.length}"`));
    assert.ok(svg.includes('70° FOV'), 'must label the user 70° FOV cone');
    assert.ok(svg.includes('class="tg-fov-cone"'), 'must draw the FOV cone path');
    assert.ok(svg.includes('class="tg-depth-ring"'), 'must draw depth rings');
    assert.ok(svg.includes('class="tg-user-marker"'), 'must draw the user marker');
    assert.equal(countOccurrences(svg, 'class="tg-panel"'), blueprint.panels.length, 'one group per panel');
    assert.equal(countOccurrences(svg, 'class="tg-panel-arc"'), blueprint.panels.length, 'one curved arc per panel');
    assert.equal(countOccurrences(svg, 'class="tg-map-label"'), blueprint.panels.length, 'one label per panel');

    blueprint.panels.forEach((panel, index) => {
      assert.ok(svg.includes(`data-panel-index="${index}"`));
      assert.ok(svg.includes(`data-app-id="${panel.appId}"`));
      assert.ok(svg.includes(`yaw ${panel.yawDeg}°`), `${blueprint.id} tooltip should carry panel yaw`);
      assert.ok(svg.includes(`pitch ${panel.pitchDeg}°`), `${blueprint.id} tooltip should carry panel pitch`);
      assert.ok(svg.includes(`${panel.depthM.toFixed(2)}m`), `${blueprint.id} tooltip should carry panel depth`);
      assert.ok(svg.includes(escapeHtmlLike(panel.label)) || svg.includes(escapeHtmlLike(panel.label.slice(0, 12))), `${blueprint.id} should render label ${panel.label}`);
    });

    assert.doesNotMatch(svg, /\bNaN\b/, `${blueprint.id} svg must not contain NaN`);
    assert.doesNotMatch(svg, /\bundefined\b/, `${blueprint.id} svg must not contain undefined`);
    assert.doesNotMatch(svg, /\bInfinity\b/, `${blueprint.id} svg must not contain Infinity`);
    assert.equal(svg, buildBlueprintMiniMapSvg(blueprint), 'rendering must be deterministic');
  }
});

test('buildBlueprintMiniMapSvg honors custom dimensions and clamps unsafe sizes', () => {
  const blueprint = WORKSPACE_BLUEPRINTS[0];
  const custom = buildBlueprintMiniMapSvg(blueprint, { width: 480, height: 260 });
  assert.match(custom, /viewBox="0 0 480 260"/);
  assert.match(custom, /width="480" height="260"/);

  const tiny = buildBlueprintMiniMapSvg(blueprint, { width: 10, height: 5 });
  assert.match(tiny, /viewBox="0 0 140 90"/);
  assert.match(tiny, /width="140" height="90"/);

  const huge = buildBlueprintMiniMapSvg(blueprint, { width: 99999, height: 99999 });
  assert.match(huge, /viewBox="0 0 1200 800"/);

  const fallback = buildBlueprintMiniMapSvg(blueprint, { width: 'nope', height: null });
  assert.match(fallback, /viewBox="0 0 320 200"/);

  assert.doesNotMatch(tiny, /\bNaN\b/);
  assert.doesNotMatch(huge, /\bNaN\b/);
});

test('buildBlueprintMiniMapSvg reflects angular placement geometry and stays within the viewBox', () => {
  const base = {
    id: 'geometry_test',
    name: 'Geometry Test',
    panels: [{ appId: 'chrome', label: 'Centre', yawDeg: 0, pitchDeg: 0, depthM: 2, widthDeg: 30, curve: 10 }],
  };
  const left = buildBlueprintMiniMapSvg({ ...base, panels: [{ ...base.panels[0], yawDeg: -34 }] });
  const centre = buildBlueprintMiniMapSvg(base);
  const right = buildBlueprintMiniMapSvg({ ...base, panels: [{ ...base.panels[0], yawDeg: 34 }] });

  assert.notEqual(left, centre);
  assert.notEqual(right, centre);
  assert.notEqual(left, right);

  const midpoint = (svg) => {
    const match = svg.match(/class="tg-panel-dot" cx="([-\d.]+)" cy="([-\d.]+)"/);
    assert.ok(match, 'panel dot should exist');
    return { x: Number(match[1]), y: Number(match[2]) };
  };
  const leftPoint = midpoint(left);
  const centrePoint = midpoint(centre);
  const rightPoint = midpoint(right);
  assert.ok(leftPoint.x < centrePoint.x, 'negative yaw must sit left of centre');
  assert.ok(rightPoint.x > centrePoint.x, 'positive yaw must sit right of centre');
  assert.ok(centrePoint.y < leftPoint.y && centrePoint.y < rightPoint.y, 'centre panel should sit closer to the top');
  for (const point of [leftPoint, centrePoint, rightPoint]) {
    assert.ok(point.x >= 0 && point.x <= 320);
    assert.ok(point.y >= 0 && point.y <= 200);
  }

  // Pitch reduces projected depth, pulling the marker closer to the user (larger y).
  const flat = midpoint(buildBlueprintMiniMapSvg({
    ...base,
    panels: [{ ...base.panels[0], yawDeg: 0, pitchDeg: 0 }],
  }));
  const pitched = midpoint(buildBlueprintMiniMapSvg({
    ...base,
    panels: [{ ...base.panels[0], yawDeg: 0, pitchDeg: 24 }],
  }));
  assert.ok(pitched.y > flat.y, 'positive pitch should foreshorten depth in the top-down schematic');

  const wide = buildBlueprintMiniMapSvg({
    ...base,
    panels: [{ ...base.panels[0], yawDeg: 58, depthM: 3.5, widthDeg: 70 }],
  });
  for (const match of wide.matchAll(/(?:cx|x|y)="(-?\d+(?:\.\d+)?)"/g)) {
    const number = Number(match[1]);
    // SVG coordinates should remain finite and within a generous padding envelope.
    assert.ok(Number.isFinite(number));
  }
  assert.doesNotMatch(wide, /NaN/);
});

test('buildBlueprintMiniMapSvg escapes untrusted blueprint names and panel labels', () => {
  const hostile = {
    id: 'x"><script>alert(1)</script>',
    name: 'Bad <Blueprint> & "Friends"',
    panels: [
      {
        appId: 'chrome"><img src=x onerror=alert(1)>',
        label: '"><script>alert(1)</script>',
        yawDeg: 0,
        pitchDeg: 0,
        depthM: 2,
        widthDeg: 30,
        curve: 12,
      },
    ],
  };
  const svg = buildBlueprintMiniMapSvg(hostile);
  assert.ok(!svg.includes('<script>'), 'must not emit a raw script tag');
  assert.ok(!svg.includes('<img'), 'must not emit a raw img tag');
  assert.ok(!svg.includes('"><script>'), 'must escape attribute breakout attempts');
  assert.ok(svg.includes('&lt;script&gt;'), 'script text should be entity-escaped');
  assert.ok(svg.includes('&lt;Blueprint&gt;'));
  assert.ok(svg.includes('&amp; &quot;Friends&quot;'));
  assert.ok(svg.includes('&lt;img src=x onerror=alert(1)&gt;'));
  // Tracked XML parser sanity: every '<' starts a known svg tag.
  const tags = [...svg.matchAll(/<\/?([a-zA-Z][\w:-]*)/g)].map((match) => match[1]);
  const allowed = new Set(['svg', 'title', 'rect', 'path', 'text', 'g', 'circle']);
  tags.forEach((tag) => assert.ok(allowed.has(tag), `unexpected tag <${tag}>`));
});

test('buildBlueprintMiniMapSvg tolerates missing/empty blueprint input', () => {
  for (const input of [undefined, null, {}, { panels: [] }, { name: 'Only Name' }]) {
    const svg = buildBlueprintMiniMapSvg(input);
    assert.ok(svg.startsWith('<svg '));
    assert.ok(svg.includes('data-panel-count="0"'));
    assert.ok(svg.includes('70° FOV'));
    assert.doesNotMatch(svg, /\bNaN\b|\bundefined\b|\bInfinity\b/);
  }
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 4. buildBlueprintProtocolSequence
 * ───────────────────────────────────────────────────────────────────────────── */

test('buildBlueprintProtocolSequence compiles every blueprint into the exact canonical ordered batch', () => {
  const protocol = JSON.parse(readFileSync(SHARED_PROTOCOL_PATH, 'utf8'));
  const protocolCommands = Object.fromEntries(protocol.commands.map((command) => [command.name, command]));
  const protocolModes = new Set(protocol.modes.map((mode) => mode.id));
  const arrangeSchema = protocolCommands.arrange_workspace.parameters.properties;

  assert.deepEqual(CANONICAL_MODES, [...protocolModes]);

  for (const blueprint of WORKSPACE_BLUEPRINTS) {
    const sequence = buildBlueprintProtocolSequence(blueprint);
    assert.ok(Array.isArray(sequence));
    assert.equal(sequence.length, 4 + blueprint.panels.length, `${blueprint.id} should emit 4 setup commands + one open_app per panel`);
    assert.deepEqual(
      sequence.slice(0, 4).map((command) => command.name),
      ['switch_mode', 'arrange_workspace', 'set_electrochromic_dimming', 'set_refresh_rate'],
      'canonical setup order is mode → arrange → dimming → refresh',
    );
    assert.deepEqual(sequence.slice(4).map((command) => command.name), blueprint.panels.map(() => 'open_app'));

    sequence.forEach((command) => {
      assert.deepEqual(Object.keys(command).sort(), ['name', 'parameters'], 'AuraCommand wire envelope is {name, parameters}');
      assert.ok(COMMAND_NAMES.includes(command.name), `${command.name} must be one of the 24 canonical commands`);
      assert.ok(protocolCommands[command.name], `${command.name} must exist in shared protocol JSON`);
      assert.ok(command.parameters && typeof command.parameters === 'object' && !Array.isArray(command.parameters));
      assert.deepEqual(JSON.parse(JSON.stringify(command)), command, 'every payload must be plain JSON');
    });

    assert.ok(!sequence.some((command) => command.name === 'arrange_layout'), 'must use canonical arrange_workspace, not arrange_layout');

    const [switchMode, arrange, dimming, refresh] = sequence;
    assert.deepEqual(switchMode.parameters, { mode: blueprint.mode });
    assert.ok(protocolModes.has(switchMode.parameters.mode));
    assert.deepEqual(arrange.parameters, {
      layout: blueprint.layout,
      radiusMeters: BLUEPRINT_LAYOUT_DEFAULTS[blueprint.layout].radiusMeters,
      curvatureDeg: BLUEPRINT_LAYOUT_DEFAULTS[blueprint.layout].curvatureDeg,
    });
    assert.ok(arrangeSchema.layout.enum.includes(arrange.parameters.layout));
    assert.ok(arrange.parameters.radiusMeters >= arrangeSchema.radiusMeters.minimum && arrange.parameters.radiusMeters <= arrangeSchema.radiusMeters.maximum);
    assert.ok(arrange.parameters.curvatureDeg >= arrangeSchema.curvatureDeg.minimum && arrange.parameters.curvatureDeg <= arrangeSchema.curvatureDeg.maximum);
    assert.deepEqual(dimming.parameters, { level: blueprint.dimming });
    assert.deepEqual(refresh.parameters, { hz: blueprint.refreshHz });

    blueprint.panels.forEach((panel, index) => {
      const open = sequence[4 + index];
      assert.equal(open.parameters.target, panel.appId);
      assert.equal(open.parameters.kind, APP_BY_ID[panel.appId].kind);
      assert.equal(open.parameters.curveDeg, panel.curve);
      assert.ok(open.parameters.widthMeters >= 0.35 && open.parameters.widthMeters <= 4.0);
      assert.ok(open.parameters.aspectRatio >= 0.5 && open.parameters.aspectRatio <= 3.2);
      assert.deepEqual(Object.keys(open.parameters).sort(), ['aspectRatio', 'curveDeg', 'kind', 'slot', 'target', 'widthMeters']);
      assert.ok(['auto', 'center', 'left', 'right', 'upper', 'lower', 'free'].includes(open.parameters.slot));

      const expectedWidth = Math.round(
        Math.min(4, Math.max(0.35, 2 * panel.depthM * Math.tan((panel.widthDeg * Math.PI) / 360))) * 100,
      ) / 100;
      approx(open.parameters.widthMeters, expectedWidth, 0.011);
      approx(open.parameters.aspectRatio, Math.round(APP_BY_ID[panel.appId].aspect * 1000) / 1000, 0.0011);

      if (panel.pitchDeg >= 12) assert.equal(open.parameters.slot, 'upper');
      else if (panel.pitchDeg <= -12) assert.equal(open.parameters.slot, 'lower');
      else if (panel.yawDeg >= 8) assert.equal(open.parameters.slot, 'right');
      else if (panel.yawDeg <= -8) assert.equal(open.parameters.slot, 'left');
      else assert.equal(open.parameters.slot, 'center');
    });
  }
});

test('buildBlueprintProtocolSequence emits exact payloads for the Full-Stack Dev Studio', () => {
  const blueprint = getBlueprint('fullstack_dev_studio');
  const sequence = buildBlueprintProtocolSequence(blueprint);
  assert.deepEqual(sequence.map((command) => command.name), [
    'switch_mode',
    'arrange_workspace',
    'set_electrochromic_dimming',
    'set_refresh_rate',
    'open_app',
    'open_app',
    'open_app',
    'open_app',
    'open_app',
  ]);
  assert.deepEqual(sequence, [
    { name: 'switch_mode', parameters: { mode: 'command_center' } },
    { name: 'arrange_workspace', parameters: { layout: 'panoramic_arc', radiusMeters: 2.1, curvatureDeg: 24 } },
    { name: 'set_electrochromic_dimming', parameters: { level: 2 } },
    { name: 'set_refresh_rate', parameters: { hz: 90 } },
    {
      name: 'open_app',
      parameters: { target: 'vscode', kind: 'web_panel', slot: 'center', widthMeters: 1.54, aspectRatio: 1.6, curveDeg: 24 },
    },
    {
      name: 'open_app',
      parameters: { target: 'terminal', kind: 'android_app', slot: 'left', widthMeters: 1.07, aspectRatio: 1.6, curveDeg: 24 },
    },
    {
      name: 'open_app',
      parameters: { target: 'chrome', kind: 'web_panel', slot: 'right', widthMeters: 1.15, aspectRatio: 1.6, curveDeg: 24 },
    },
    {
      name: 'open_app',
      parameters: { target: 'notes', kind: 'android_app', slot: 'left', widthMeters: 1.06, aspectRatio: 1.5, curveDeg: 20 },
    },
    {
      name: 'open_app',
      parameters: { target: 'discord', kind: 'android_app', slot: 'right', widthMeters: 1.06, aspectRatio: 1.6, curveDeg: 20 },
    },
  ]);
});

test('buildBlueprintProtocolSequence returns fresh JSON payloads that cannot mutate blueprint state', () => {
  const blueprint = WORKSPACE_BLUEPRINTS[1];
  const first = buildBlueprintProtocolSequence(blueprint);
  const second = buildBlueprintProtocolSequence(blueprint);
  assert.notEqual(first, second);
  assert.notEqual(first[0], second[0]);
  assert.notEqual(first[0].parameters, second[0].parameters);
  assert.notEqual(first[4], second[4]);
  assert.notEqual(first[4].parameters, second[4].parameters);
  assert.deepEqual(first, second);

  first[0].parameters.mode = 'mutated';
  first[4].parameters.target = 'mutated';
  first.push({ name: 'close_app', parameters: {} });
  assert.deepEqual(buildBlueprintProtocolSequence(blueprint), second);
  assert.equal(blueprint.mode, 'imax_cinema');
  assert.equal(blueprint.panels[0].appId, 'plex');
  assert.deepEqual(JSON.parse(JSON.stringify(second)), second);
});

test('buildBlueprintProtocolSequence handles invalid or empty blueprints gracefully', () => {
  assert.deepEqual(buildBlueprintProtocolSequence(null), []);
  assert.deepEqual(buildBlueprintProtocolSequence(undefined), []);
  assert.deepEqual(buildBlueprintProtocolSequence({}), []);
  assert.deepEqual(buildBlueprintProtocolSequence({ id: 'empty', panels: [] }), []);
  assert.deepEqual(buildBlueprintProtocolSequence({ id: 'bad', panels: 'nope' }), []);

  const minimal = {
    id: 'minimal',
    mode: 'focus_pod',
    layout: 'unknown_layout',
    dimming: 99,
    refreshHz: 144,
    panels: [{ appId: 'notes', label: 'Notes', yawDeg: 0, pitchDeg: 0, depthM: 2, widthDeg: 30, curve: 99 }],
  };
  const sequence = buildBlueprintProtocolSequence(minimal);
  assert.equal(sequence.length, 5);
  assert.deepEqual(sequence[0], { name: 'switch_mode', parameters: { mode: 'focus_pod' } });
  assert.deepEqual(sequence[1], { name: 'arrange_workspace', parameters: { layout: 'unknown_layout', radiusMeters: 2.1, curvatureDeg: 24 } });
  assert.deepEqual(sequence[2], { name: 'set_electrochromic_dimming', parameters: { level: 5 } });
  assert.deepEqual(sequence[3], { name: 'set_refresh_rate', parameters: { hz: 90 } });
  assert.equal(sequence[4].parameters.curveDeg, 60);
  assert.equal(sequence[4].parameters.kind, 'android_app');

  const skippedBlankPanel = buildBlueprintProtocolSequence({
    ...minimal,
    panels: [{ appId: '   ', label: 'Blank', yawDeg: 0, pitchDeg: 0, depthM: 2, widthDeg: 30, curve: 10 }],
  });
  assert.equal(skippedBlankPanel.length, 4, 'blank app targets must not emit an invalid open_app');
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 5. applyBlueprintToWorld
 * ───────────────────────────────────────────────────────────────────────────── */

test('applyBlueprintToWorld executes the exact protocol sequence with source metadata', () => {
  const world = createRecordingWorld();
  const blueprint = getBlueprint('fullstack_dev_studio');
  const sequence = buildBlueprintProtocolSequence(blueprint);
  const result = applyBlueprintToWorld(blueprint, world);

  assert.equal(result.ok, true);
  assert.equal(result.applied, true);
  assert.equal(result.blueprintId, 'fullstack_dev_studio');
  assert.equal(result.executed, sequence.length);
  assert.equal(result.failed, 0);
  assert.equal(result.commandCount, sequence.length);
  assert.equal(result.results.length, sequence.length);
  assert.ok(result.results.every((entry) => entry.ok === true));
  assert.deepEqual(result.commands, sequence);

  assert.equal(world.calls.length, sequence.length);
  world.calls.forEach((call, index) => {
    assert.equal(call.name, sequence[index].name);
    assert.deepEqual(call.args, sequence[index].parameters);
    assert.deepEqual(call.meta, { source: 'template_gallery' });
    assert.notEqual(call.args, sequence[index].parameters);
  });
});

test('applyBlueprintToWorld works for all 12 blueprints against a recording world', () => {
  for (const blueprint of WORKSPACE_BLUEPRINTS) {
    const world = createRecordingWorld();
    const result = applyBlueprintToWorld(blueprint, world);
    const sequence = buildBlueprintProtocolSequence(blueprint);
    assert.equal(result.ok, true, `${blueprint.id} should apply cleanly`);
    assert.equal(world.calls.length, sequence.length);
    assert.deepEqual(world.calls.map((call) => call.name), sequence.map((command) => command.name));
  }
});

test('applyBlueprintToWorld reports rejected commands without throwing', () => {
  const world = createRecordingWorld({ returnFalseOn: 'set_refresh_rate' });
  const result = applyBlueprintToWorld(getBlueprint('imax_private_cinema'), world);

  assert.equal(result.ok, false);
  assert.equal(result.applied, false);
  assert.equal(result.partial, true);
  assert.equal(result.failed, 1);
  assert.equal(result.executed, result.commandCount);
  const rejected = result.results.find((entry) => !entry.ok);
  assert.equal(rejected.name, 'set_refresh_rate');
  assert.match(rejected.response.error, /rejected by mock world/);
  // The rest of the batch is still attempted so the world reflects the blueprint.
  assert.equal(world.calls[world.calls.length - 1].name, 'open_app');
});

test('applyBlueprintToWorld catches thrown world errors and records them', () => {
  const world = createRecordingWorld({ throwOn: 'open_app' });
  const blueprint = getBlueprint('smart_home_wall');
  let result;
  assert.doesNotThrow(() => {
    result = applyBlueprintToWorld(blueprint, world);
  });
  assert.equal(result.ok, false);
  assert.equal(result.applied, false);
  assert.ok(result.failed >= blueprint.panels.length, 'every failing open_app should be counted');
  const errors = result.results.filter((entry) => !entry.ok);
  assert.equal(errors.length, blueprint.panels.length);
  errors.forEach((entry) => {
    assert.equal(entry.name, 'open_app');
    assert.match(entry.error, /synthetic throw on open_app/);
  });
  assert.equal(world.calls.length, result.commandCount);
});

test('applyBlueprintToWorld handles missing worlds and invalid blueprints', () => {
  const blueprint = getBlueprint('zen_reading_sanctuary');
  for (const world of [null, undefined, {}, { execute: 'nope' }]) {
    const result = applyBlueprintToWorld(blueprint, world);
    assert.equal(result.ok, false);
    assert.equal(result.applied, false);
    assert.equal(result.reason, 'no-world');
    assert.match(result.error, /No SpatialWorld/);
    assert.deepEqual(result.commands, buildBlueprintProtocolSequence(blueprint));
    assert.equal(result.executed, 0);
  }

  const world = createRecordingWorld();
  const emptyResult = applyBlueprintToWorld({ id: 'empty', panels: [] }, world);
  assert.equal(emptyResult.ok, false);
  assert.equal(emptyResult.reason, 'empty-sequence');
  assert.equal(world.calls.length, 0);
});

test('applyBlueprintToWorld integrates with the real SpatialWorld state machine for all 12 blueprints', () => {
  for (const blueprint of WORKSPACE_BLUEPRINTS) {
    const world = new SpatialWorld({ seed: false });
    const result = applyBlueprintToWorld(blueprint, world);

    assert.equal(result.ok, true, `${blueprint.id} should apply to SpatialWorld: ${JSON.stringify(result.results.filter((r) => !r.ok))}`);
    assert.equal(result.applied, true);
    assert.equal(world.mode, blueprint.mode);
    assert.equal(world.layout, blueprint.layout);
    assert.equal(world.dimming, blueprint.dimming);
    assert.equal(world.refreshHz, blueprint.refreshHz);
    assert.equal(world.windows.length, blueprint.panels.length);

    blueprint.panels.forEach((panel, index) => {
      assert.equal(world.windows[index].appId, panel.appId, `${blueprint.id} window ${index} should be ${panel.appId}`);
    });
    assert.equal(world.focusId, world.windows[world.windows.length - 1].id);
    assert.equal(world.lastResult.ok, true);
    // Live worlds may insert one close_app reset right after switch_mode so mode
    // presets do not stack extra default panels onto the blueprint.
    const expectedNames = result.commands.map((command) => command.name);
    const historyNames = world.history.map((entry) => entry.name);
    assert.deepEqual(
      historyNames.filter((name) => name !== 'close_app'),
      expectedNames,
      `${blueprint.id} protocol history should match the compiled sequence`,
    );
    assert.ok(historyNames.length === expectedNames.length || historyNames.length === expectedNames.length + 1);
    assert.ok(world.history.every((entry) => entry.ok === true), 'no protocol command should be rejected');
    assert.equal(result.executed, result.commandCount, 'reset close_app is auxiliary and not counted as a blueprint command');
  }
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 6. mountTemplateGallery
 * ───────────────────────────────────────────────────────────────────────────── */

test('mountTemplateGallery injects styles once and returns the full control API', () => {
  const doc = createMockDocument();
  const containerA = createMockContainer(doc);
  const containerB = createMockContainer(doc);
  const api = mountTemplateGallery(containerA, {});
  assert.ok(api);
  ['setCategory', 'selectBlueprint', 'applyBlueprint', 'getState', 'destroy'].forEach((name) => {
    assert.equal(typeof api[name], 'function', `API must expose ${name}()`);
  });

  const style = doc.getElementById(BLUEPRINT_STYLE_ID);
  assert.ok(style, 'style element must be injected into the document head');
  assert.equal(style.id, BLUEPRINT_STYLE_ID);
  assert.equal(style.textContent, BLUEPRINT_GALLERY_CSS);
  assert.equal(style.getAttribute('data-tg-styles'), '');
  assert.ok(BLUEPRINT_GALLERY_CSS.includes('.tg-shell'));
  assert.ok(BLUEPRINT_GALLERY_CSS.includes('.tg-card'));
  assert.ok(BLUEPRINT_GALLERY_CSS.includes('.tg-modal'));
  assert.ok(BLUEPRINT_GALLERY_CSS.includes('prefers-reduced-motion'));

  const second = mountTemplateGallery(containerB, {});
  assert.ok(second);
  assert.equal(doc._headChildren.length, 1, 'styles must not be duplicated across mounts');
  assert.equal(doc.getElementById(BLUEPRINT_STYLE_ID), style);
  second.destroy();
});

test('mountTemplateGallery renders the initial gallery shell with 12 cards, pills, search, mode filter and detail', () => {
  const { container, api } = mountWith();
  const html = container.innerHTML;
  assert.ok(html.includes('class="tg-shell"'));
  assert.ok(html.includes('12 Spatial Workspace Blueprints'));
  assert.ok(html.includes('One-tap 6DoF blueprints for XREAL Aura'));

  // Category pills: All + six canonical categories.
  assert.equal(countOccurrences(html, 'data-tg-action="category"'), 7);
  for (const category of ['All', ...EXPECTED_CATEGORIES]) {
    assert.ok(html.includes(`data-category="${category}"`), `missing category pill ${category}`);
  }
  assert.ok(html.includes('class="tg-pill is-active" data-tg-action="category" data-category="All"'));

  // Search + mode controls.
  assert.ok(html.includes('data-tg-search'));
  assert.ok(html.includes('data-tg-mode'));
  assert.ok(html.includes('<option value="all" selected>All modes</option>'));
  for (const mode of MODES) {
    assert.ok(html.includes(`<option value="${mode.id}">${escapeHtmlLike(mode.label)}</option>`));
  }

  // All 12 cards with inline mini-map SVGs and action buttons.
  assert.equal(countOccurrences(html, 'data-tg-action="select"'), 12);
  assert.equal(countOccurrences(html, 'data-tg-action="apply"'), 13, '12 card apply buttons + detail apply button');
  assert.equal(countOccurrences(html, 'data-tg-action="protocol"'), 13, '12 card preview buttons + detail preview button');
  assert.equal(countOccurrences(html, '<svg '), 13, '12 card mini-maps + large detail mini-map');
  assert.equal(countOccurrences(html, '<article class="tg-card'), 12);
  assert.equal(countOccurrences(html, 'Apply to Live Simulator'), 13);

  for (const name of EXPECTED_NAMES) {
    assert.ok(html.includes(escapeHtmlLike(name)), `gallery should render blueprint name ${name}`);
  }
  assert.ok(html.includes('IMAX 200&quot; Private Cinema'));
  assert.ok(html.includes('Spatial Podcast &amp; Music Studio'));
  assert.ok(html.includes('70° FOV'));
  assert.ok(html.includes('data-panel-count="5"'));
  assert.ok(!html.includes('data-tg-modal'), 'protocol modal starts closed');
  assert.equal(container.listenerCount('click'), 1);
  assert.equal(container.listenerCount('input'), 1);
  assert.equal(container.listenerCount('change'), 1);
  assert.equal(container.listenerCount('keydown'), 1);

  const state = api.getState();
  assert.equal(state.category, 'All');
  assert.equal(state.mode, 'all');
  assert.equal(state.query, '');
  assert.equal(state.selectedId, WORKSPACE_BLUEPRINTS[0].id);
  assert.equal(state.selectedBlueprint, WORKSPACE_BLUEPRINTS[0]);
  assert.equal(state.protocolOpen, false);
  assert.equal(state.filteredCount, 12);
  assert.equal(state.totalCount, 12);
  assert.equal(state.blueprintCount, 12);
  assert.deepEqual(state.filteredIds, WORKSPACE_BLUEPRINTS.map((blueprint) => blueprint.id));
  assert.deepEqual(state.categories, EXPECTED_CATEGORIES);
  assert.equal(state.lastAppliedId, null);
  assert.equal(state.statusTone, 'idle');
  assert.equal(state.worldConnected, false);

  api.destroy();
});

test('mountTemplateGallery honors initial options and normalizes unknown filter values', () => {
  const { container, api } = mountWith({
    mountOptions: {
      initialCategory: 'gaming',
      initialMode: 'hyper_gaming',
      initialBlueprintId: 'sim_racing_rig',
      initialQuery: '',
    },
  });
  let state = api.getState();
  assert.equal(state.category, 'Gaming');
  assert.equal(state.mode, 'hyper_gaming');
  assert.equal(state.selectedId, 'sim_racing_rig');
  assert.deepEqual(state.filteredIds.sort(), ['hyper_gaming_cockpit', 'sim_racing_rig']);
  assert.ok(container.innerHTML.includes('class="tg-card is-selected" data-tg-action="select" data-blueprint-id="sim_racing_rig"'));
  api.destroy();

  const normalized = mountWith({
    mountOptions: {
      initialCategory: 'NotACategory',
      initialMode: 'warp_drive',
      initialQuery: 'imax',
      initialBlueprintId: 'missing_id',
    },
  });
  state = normalized.api.getState();
  assert.equal(state.category, 'All');
  assert.equal(state.mode, 'all');
  assert.equal(state.query, 'imax');
  assert.equal(state.selectedId, 'imax_private_cinema', 'falls back to first filtered blueprint when requested id is unknown');
  assert.deepEqual(state.filteredIds, ['imax_private_cinema']);
  normalized.api.destroy();

  const selectedButFilteredOut = mountWith({
    mountOptions: { initialCategory: 'Cinema', initialBlueprintId: 'fullstack_dev_studio' },
  });
  state = selectedButFilteredOut.api.getState();
  assert.equal(state.category, 'Cinema');
  assert.equal(state.selectedId, 'imax_private_cinema', 'initial selection must resolve inside the active filter');
  selectedButFilteredOut.api.destroy();
});

test('setCategory filters cards and keeps the selection visible', () => {
  const { container, api } = mountWith();
  assert.equal(api.getState().selectedId, 'fullstack_dev_studio');

  let state = api.setCategory('Cinema');
  assert.equal(state.category, 'Cinema');
  assert.deepEqual(state.filteredIds, ['imax_private_cinema', 'smart_home_wall']);
  assert.equal(state.selectedId, 'imax_private_cinema');
  assert.equal(container.innerHTML.includes('data-blueprint-id="fullstack_dev_studio"'), false);
  assert.equal(container.innerHTML.includes('data-blueprint-id="imax_private_cinema"'), true);
  assert.equal(container.innerHTML.includes('IMAX 200&quot; Private Cinema'), true);
  assert.equal(countOccurrences(container.innerHTML, 'data-tg-action="select"'), 2);
  assert.ok(container.innerHTML.includes('class="tg-pill is-active" data-tg-action="category" data-category="Cinema"'));
  assert.equal(container.innerHTML.includes('IMAX 200&quot; Private Cinema ·'), false); // no stray formatting

  // Case-insensitive and reset aliases.
  state = api.setCategory('gAmInG');
  assert.equal(state.category, 'Gaming');
  assert.deepEqual(state.filteredIds, ['hyper_gaming_cockpit', 'sim_racing_rig']);
  assert.equal(state.selectedId, 'hyper_gaming_cockpit');

  state = api.setCategory('all');
  assert.equal(state.category, 'All');
  assert.equal(state.filteredCount, 12);
  assert.equal(state.selectedId, 'hyper_gaming_cockpit', 'existing valid selection is preserved when widening filters');

  state = api.setCategory('*');
  assert.equal(state.category, 'All');
  state = api.setCategory('Focus');
  assert.equal(state.category, 'Focus');
  assert.deepEqual(state.filteredIds, ['zen_reading_sanctuary', 'kitchen_recipe_hud']);
  state = api.setCategory('bogus');
  assert.equal(state.category, 'All');

  api.destroy();
});

test('setMode and setQuery combine with category filters, including empty-result state', () => {
  const { container, api } = mountWith();

  let state = api.setMode('focus_pod');
  assert.equal(state.mode, 'focus_pod');
  assert.deepEqual(state.filteredIds, ['airplane_focus_pod', 'zen_reading_sanctuary', 'kitchen_recipe_hud']);
  assert.equal(container.innerHTML.includes('<option value="focus_pod" selected>Focus Pod</option>'), true);
  assert.equal(container.innerHTML.includes('data-blueprint-id="imax_private_cinema"'), false);

  state = api.setMode('all');
  assert.equal(state.mode, 'all');
  assert.equal(state.filteredCount, 12);
  state = api.setMode('nonsense');
  assert.equal(state.mode, 'all');

  state = api.setQuery('telemetry');
  assert.equal(state.query, 'telemetry');
  assert.deepEqual(state.filteredIds, ['sim_racing_rig']);
  assert.ok(container.innerHTML.includes('value="telemetry"'));
  assert.equal(state.selectedId, 'sim_racing_rig');

  state = api.setQuery('dpin');
  assert.deepEqual(state.filteredIds.sort(), ['hyper_gaming_cockpit', 'live_streamer_desk', 'sim_racing_rig']);

  // Combine category + mode + query down to a single match.
  api.setCategory('Gaming');
  api.setMode('hyper_gaming');
  state = api.setQuery('telemetry');
  assert.deepEqual(state.filteredIds, ['sim_racing_rig']);
  assert.equal(state.filteredCount, 1);

  // Empty result keeps the previous selection and renders the empty state.
  const previousSelection = state.selectedId;
  state = api.setQuery('does-not-exist');
  assert.deepEqual(state.filteredIds, []);
  assert.equal(state.filteredCount, 0);
  assert.equal(state.selectedId, previousSelection);
  assert.ok(container.innerHTML.includes('data-tg-empty'));
  assert.ok(container.innerHTML.includes('No blueprints match'));
  assert.ok(container.innerHTML.includes('data-tg-action="clear-filters"'));
  assert.equal(countOccurrences(container.innerHTML, 'data-tg-action="select"'), 0);

  // Detail still shows the selected blueprint while the grid is empty.
  assert.ok(container.innerHTML.includes('Sim-Racing 6DoF Telemetry Rig'));

  api.destroy();
});

test('selectBlueprint returns blueprints, notifies listener, updates detail, and ignores unknown ids', () => {
  const selections = [];
  const { container, api } = mountWith({
    mountOptions: {
      onSelectBlueprint(blueprint, state) {
        selections.push({ id: blueprint.id, selectedId: state.selectedId, filteredCount: state.filteredCount });
      },
    },
  });

  const chosen = api.selectBlueprint('live_streamer_desk');
  assert.equal(chosen.id, 'live_streamer_desk');
  assert.equal(chosen.name, 'Live Streamer Broadcast Desk');
  assert.equal(api.getState().selectedId, 'live_streamer_desk');
  assert.deepEqual(selections, [{ id: 'live_streamer_desk', selectedId: 'live_streamer_desk', filteredCount: 12 }]);
  assert.ok(container.innerHTML.includes('class="tg-card is-selected" data-tg-action="select" data-blueprint-id="live_streamer_desk"'));
  assert.ok(container.innerHTML.includes('Aura, set up my live streamer broadcast desk.'));
  assert.ok(container.innerHTML.includes('Camera Return'));
  assert.ok(container.innerHTML.includes('Stream Dashboard'));
  assert.ok(container.innerHTML.includes('3/5 Deep focus tint'));

  const unknown = api.selectBlueprint('not_a_blueprint');
  assert.equal(unknown, null);
  assert.equal(api.getState().selectedId, 'live_streamer_desk');
  assert.equal(selections.length, 1);
  assert.equal(api.selectBlueprint(null), null);
  assert.equal(api.getState().selectedId, 'live_streamer_desk');

  // A faulty selection listener must never break the gallery.
  const faulty = mountWith({ mountOptions: { onSelectBlueprint() { throw new Error('listener boom'); } } });
  assert.doesNotThrow(() => faulty.api.selectBlueprint('zen_reading_sanctuary'));
  assert.equal(faulty.api.getState().selectedId, 'zen_reading_sanctuary');
  faulty.api.destroy();
  api.destroy();
});

test('delegated click events drive category pills, card selection and clear-filters', () => {
  const { container, api } = mountWith();

  clickAction(container, 'category', { 'data-category': 'Travel' });
  assert.equal(api.getState().category, 'Travel');
  assert.deepEqual(api.getState().filteredIds, ['airplane_focus_pod', 'travel_interpreter']);
  assert.equal(api.getState().selectedId, 'airplane_focus_pod');

  clickAction(container, 'select', { 'data-blueprint-id': 'travel_interpreter' });
  assert.equal(api.getState().selectedId, 'travel_interpreter');
  assert.ok(container.innerHTML.includes('9-Language Travel Interpreter'));
  assert.ok(container.innerHTML.includes('Aura, start the nine-language travel interpreter in clear passthrough.'));
  assert.ok(container.innerHTML.includes('0/5 Clear passthrough'));

  // No results, then reset everything via clear-filters.
  api.setMode('hyper_gaming');
  const empty = api.getState();
  assert.deepEqual(empty.filteredIds, []);
  assert.equal(empty.selectedId, 'travel_interpreter');
  clickAction(container, 'clear-filters');
  const reset = api.getState();
  assert.equal(reset.category, 'All');
  assert.equal(reset.mode, 'all');
  assert.equal(reset.query, '');
  assert.equal(reset.filteredCount, 12);
  assert.equal(reset.selectedId, 'travel_interpreter', 'existing selection stays selected when it is visible again after reset');
  assert.equal(container.innerHTML.includes('data-tg-empty'), false);
  assert.equal(countOccurrences(container.innerHTML, 'data-tg-action="select"'), 12);

  // Click outside interactive elements is a harmless no-op.
  container.dispatch('click', { target: targetWith({ class: 'tg-head' }) });
  assert.equal(api.getState().selectedId, 'travel_interpreter');
  api.destroy();
});

test('delegated input, change and keyboard events update query, mode and modal state', () => {
  const { doc, container, api } = mountWith();

  container.dispatch('input', {
    target: targetWith({ 'data-tg-search': '' }, { value: 'travel' }),
  });
  assert.equal(api.getState().query, 'travel');
  assert.deepEqual(api.getState().filteredIds, ['airplane_focus_pod', 'travel_interpreter']);
  assert.equal(api.getState().selectedId, 'airplane_focus_pod');

  container.dispatch('change', {
    target: targetWith({ 'data-tg-mode': '' }, { value: 'spatial_party' }),
  });
  assert.equal(api.getState().mode, 'spatial_party');
  assert.deepEqual(api.getState().filteredIds, ['travel_interpreter']);
  assert.equal(api.getState().selectedId, 'travel_interpreter');

  // Inputs without our data attributes are ignored.
  const before = api.getState();
  container.dispatch('input', { target: targetWith({ class: 'tg-input' }, { value: 'ignored' }) });
  container.dispatch('change', { target: targetWith({ class: 'tg-select' }, { value: 'focus_pod' }) });
  assert.deepEqual(api.getState(), before);

  // Keyboard activation on a selectable card.
  clickAction(container, 'clear-filters');
  const enterTarget = targetWith({ 'data-tg-action': 'select', 'data-blueprint-id': 'day_trader_wall' });
  const enterEvent = {
    key: 'Enter',
    target: enterTarget,
    defaultPrevented: false,
    preventDefault() {
      this.defaultPrevented = true;
    },
  };
  doc.dispatch('keydown', enterEvent);
  assert.equal(api.getState().selectedId, 'day_trader_wall');
  assert.equal(enterEvent.defaultPrevented, true);

  // Escape without an open modal is a no-op.
  doc.dispatch('keydown', { key: 'Escape', target: targetWith({}) });
  assert.equal(api.getState().protocolOpen, false);
  api.destroy();
});

test('protocol preview buttons open the JSON modal, render valid sequence JSON, and close via button/backdrop/Escape', () => {
  const { doc, container, api } = mountWith();

  clickAction(container, 'protocol', { 'data-blueprint-id': 'zen_reading_sanctuary' });
  let state = api.getState();
  assert.equal(state.protocolOpen, true);
  assert.equal(state.selectedId, 'zen_reading_sanctuary');
  assert.ok(container.innerHTML.includes('data-tg-modal'));
  assert.ok(container.innerHTML.includes('role="dialog"'));
  assert.ok(container.innerHTML.includes('aria-modal="true"'));
  assert.ok(container.innerHTML.includes('Canonical AuraCommand JSON'));
  assert.ok(container.innerHTML.includes('switch_mode → arrange_workspace → set_electrochromic_dimming → set_refresh_rate → open_app ×3'));

  const match = container.innerHTML.match(/<pre class="tg-protocol"[^>]*>([\s\S]*?)<\/pre>/);
  assert.ok(match, 'protocol modal must include the JSON <pre>');
  const previewJson = JSON.parse(unescapeHtml(match[1]));
  assert.deepEqual(previewJson, buildBlueprintProtocolSequence(getBlueprint('zen_reading_sanctuary')));
  assert.equal(previewJson.length, 7);
  assert.ok(container.innerHTML.includes('switch_mode'));
  assert.ok(container.innerHTML.includes('arrange_workspace'));

  // Close button.
  clickAction(container, 'close-protocol');
  state = api.getState();
  assert.equal(state.protocolOpen, false);
  assert.equal(container.innerHTML.includes('data-tg-modal'), false);

  // Backdrop click closes.
  api.openProtocol('imax_private_cinema');
  assert.equal(api.getState().protocolOpen, true);
  container.dispatch('click', { target: targetWith({ 'data-tg-backdrop': '' }) });
  assert.equal(api.getState().protocolOpen, false);

  // Clicking inside the modal (non-action element) does not close it.
  api.openProtocol('imax_private_cinema');
  container.dispatch('click', { target: targetWith({ class: 'tg-modal-body' }) });
  assert.equal(api.getState().protocolOpen, true);

  // Escape closes, including through the document-level keyboard listener.
  doc.dispatch('keydown', { key: 'Escape', target: targetWith({}) });
  assert.equal(api.getState().protocolOpen, false);
  assert.equal(container.innerHTML.includes('data-tg-modal'), false);

  // Container-level keydown fallback also works.
  api.openProtocol('imax_private_cinema');
  container.dispatch('keydown', { key: 'Escape', target: targetWith({}) });
  assert.equal(api.getState().protocolOpen, false);

  // Programmatic open/close API + unknown id.
  assert.equal(api.openProtocol('unknown').protocolOpen, false);
  assert.equal(api.openProtocol().protocolOpen, true, 'openProtocol() defaults to the selected blueprint');
  assert.equal(api.getState().selectedId, 'imax_private_cinema');
  assert.equal(api.closeProtocol().protocolOpen, false);
  assert.equal(api.closeProtocol().protocolOpen, false);
  api.destroy();
});

test('Apply to Live Simulator dispatches the protocol sequence to a connected world', () => {
  const world = createRecordingWorld();
  const { container, api } = mountWith({ mountOptions: { world } });
  assert.equal(api.getState().worldConnected, true);

  clickAction(container, 'apply', { 'data-blueprint-id': 'sim_racing_rig' });
  const sequence = buildBlueprintProtocolSequence(getBlueprint('sim_racing_rig'));
  assert.equal(world.calls.length, sequence.length);
  assert.deepEqual(world.calls.map((call) => call.name), sequence.map((command) => command.name));
  assert.ok(world.calls.every((call) => call.meta.source === 'template_gallery'));

  const state = api.getState();
  assert.equal(state.lastAppliedId, 'sim_racing_rig');
  assert.equal(state.statusTone, 'ok');
  assert.ok(state.status.includes('Applied “Sim-Racing 6DoF Telemetry Rig”'));
  assert.ok(state.status.includes('5 panels'));
  assert.ok(state.status.includes('120Hz'));
  assert.ok(state.status.includes('dim 4/5'));
  assert.ok(container.innerHTML.includes('data-tg-status'));
  assert.ok(container.innerHTML.includes('class="tg-status is-ok"'));
  assert.equal(container.innerHTML.includes('class="tg-card is-applied"'), true);
  assert.ok(container.innerHTML.includes('data-blueprint-id="sim_racing_rig"'));

  // Programmatic apply uses the selected blueprint when no id is provided.
  api.selectBlueprint('zen_reading_sanctuary');
  const callsBefore = world.calls.length;
  const result = api.applyBlueprint();
  assert.equal(result.ok, true);
  assert.equal(result.applied, true);
  assert.equal(result.blueprintId, 'zen_reading_sanctuary');
  assert.deepEqual(result.protocol, buildBlueprintProtocolSequence(getBlueprint('zen_reading_sanctuary')));
  assert.equal(world.calls.length, callsBefore + result.protocol.length);
  assert.equal(api.getState().lastAppliedId, 'zen_reading_sanctuary');
  assert.equal(api.getState().statusTone, 'ok');

  api.destroy();
});

test('Apply calls options.onApplyBlueprint instead of the world and passes a rich context', () => {
  const world = createRecordingWorld();
  const callbackCalls = [];
  const { container, api } = mountWith({
    mountOptions: {
      world,
      onApplyBlueprint(blueprint, context) {
        callbackCalls.push({ blueprint, context });
        return { ok: true, applied: true, custom: 'handled-by-host' };
      },
    },
  });

  const result = api.applyBlueprint('travel_interpreter');
  assert.equal(callbackCalls.length, 1);
  const { blueprint, context } = callbackCalls[0];
  assert.equal(blueprint.id, 'travel_interpreter');
  assert.equal(context.world, world);
  assert.deepEqual(context.protocol, buildBlueprintProtocolSequence(blueprint));
  assert.equal(typeof context.applyToWorld, 'function');
  assert.equal(world.calls.length, 0, 'host callback takes precedence over automatic world dispatch');

  assert.equal(result.ok, true);
  assert.equal(result.applied, true);
  assert.equal(result.custom, 'handled-by-host');
  assert.equal(result.blueprintId, 'travel_interpreter');
  assert.deepEqual(result.protocol, context.protocol);
  assert.equal(api.getState().lastAppliedId, 'travel_interpreter');
  assert.equal(api.getState().statusTone, 'ok');
  assert.ok(api.getState().status.includes('9-Language Travel Interpreter'));

  // The context helper can delegate world dispatch itself.
  const delegated = context.applyToWorld(blueprint, world);
  assert.equal(delegated.ok, true);
  assert.equal(world.calls.length, context.protocol.length);

  // Click-path apply also invokes the host callback.
  callbackCalls.length = 0;
  clickAction(container, 'apply', { 'data-blueprint-id': 'kitchen_recipe_hud' });
  assert.equal(callbackCalls.length, 1);
  assert.equal(callbackCalls[0].blueprint.id, 'kitchen_recipe_hud');
  assert.equal(api.getState().lastAppliedId, 'kitchen_recipe_hud');
  api.destroy();
});

test('Apply handles preview-only mode, rejected callbacks, thrown callbacks and invalid ids', () => {
  // Preview-only: no world and no callback.
  const preview = mountWith();
  const previewResult = preview.api.applyBlueprint('imax_private_cinema');
  assert.equal(previewResult.ok, true);
  assert.equal(previewResult.applied, false);
  assert.equal(previewResult.previewOnly, true);
  assert.equal(previewResult.reason, 'no-world');
  assert.equal(previewResult.blueprintId, 'imax_private_cinema');
  assert.deepEqual(previewResult.protocol, buildBlueprintProtocolSequence(getBlueprint('imax_private_cinema')));
  let state = preview.api.getState();
  assert.equal(state.lastAppliedId, 'imax_private_cinema');
  assert.equal(state.statusTone, 'preview');
  assert.ok(state.status.includes('canonical protocol commands ready'));
  assert.ok(preview.container.innerHTML.includes('class="tg-status is-preview"'));
  assert.equal(previewResult.commands.length, 8);
  preview.api.destroy();

  // Host callback rejects.
  const rejecting = mountWith({
    mountOptions: { onApplyBlueprint: () => ({ ok: false, applied: false, error: 'quota exceeded' }) },
  });
  const rejected = rejecting.api.applyBlueprint('fullstack_dev_studio');
  assert.equal(rejected.ok, false);
  assert.equal(rejected.applied, false);
  state = rejecting.api.getState();
  assert.equal(state.statusTone, 'error');
  assert.equal(state.lastAppliedId, null);
  assert.ok(state.status.includes('quota exceeded'));
  assert.ok(rejecting.container.innerHTML.includes('class="tg-status is-error"'));
  rejecting.api.destroy();

  // Host callback throws.
  const throwing = mountWith({
    mountOptions: {
      onApplyBlueprint() {
        throw new Error('bridge offline');
      },
    },
  });
  let thrownResult;
  assert.doesNotThrow(() => {
    thrownResult = throwing.api.applyBlueprint('smart_home_wall');
  });
  assert.equal(thrownResult.ok, false);
  assert.equal(thrownResult.applied, false);
  assert.equal(thrownResult.error, 'bridge offline');
  assert.equal(thrownResult.blueprintId, 'smart_home_wall');
  assert.equal(throwing.api.getState().statusTone, 'error');
  assert.ok(throwing.api.getState().status.includes('bridge offline'));
  throwing.api.destroy();

  // Host callback returns a bare boolean-ish value / undefined.
  const undefinedReturn = mountWith({ mountOptions: { onApplyBlueprint: () => undefined } });
  const undefinedResult = undefinedReturn.api.applyBlueprint('day_trader_wall');
  assert.equal(undefinedResult.ok, true);
  assert.equal(undefinedResult.applied, true);
  assert.equal(undefinedReturn.api.getState().lastAppliedId, 'day_trader_wall');
  undefinedReturn.api.destroy();

  // World rejects a command.
  const rejectingWorld = mountWith({ mountOptions: { world: createRecordingWorld({ returnFalseOn: 'set_refresh_rate' }) } });
  const worldRejected = rejectingWorld.api.applyBlueprint('hyper_gaming_cockpit');
  assert.equal(worldRejected.ok, false);
  assert.equal(worldRejected.applied, false);
  assert.equal(worldRejected.failed, 1);
  state = rejectingWorld.api.getState();
  assert.equal(state.lastAppliedId, null);
  assert.equal(state.statusTone, 'error');
  assert.ok(state.status.includes('Could not apply'));
  assert.ok(rejectingWorld.container.innerHTML.includes('class="tg-status is-error"'));
  rejectingWorld.api.destroy();

  // Unknown blueprint id.
  const unknown = mountWith();
  const unknownResult = unknown.api.applyBlueprint('ghost_blueprint');
  assert.equal(unknownResult.ok, false);
  assert.equal(unknownResult.applied, false);
  assert.match(unknownResult.error, /Unknown blueprint "ghost_blueprint"/);
  assert.equal(unknown.api.getState().statusTone, 'error');
  assert.equal(unknown.api.getState().selectedId, WORKSPACE_BLUEPRINTS[0].id);
  unknown.api.destroy();
});

test('mountTemplateGallery applies a blueprint live to a real SpatialWorld', () => {
  const world = new SpatialWorld({ seed: false });
  const { container, api } = mountWith({ mountOptions: { world } });
  assert.equal(api.getState().worldConnected, true);
  assert.ok(container.innerHTML.includes('<strong>World connected</strong>'));

  const result = api.applyBlueprint('zen_reading_sanctuary');
  assert.equal(result.ok, true);
  assert.equal(result.applied, true);
  assert.equal(world.mode, 'focus_pod');
  assert.equal(world.layout, 'stacked_focus');
  assert.equal(world.dimming, 3);
  assert.equal(world.refreshHz, 72);
  assert.equal(world.windows.length, 3);
  assert.deepEqual(world.windows.map((win) => win.appId), ['notes', 'chrome', 'spotify']);
  assert.equal(api.getState().lastAppliedId, 'zen_reading_sanctuary');
  assert.equal(api.getState().statusTone, 'ok');
  api.destroy();
});

test('remounting on the same container disposes the previous instance and swaps listeners cleanly', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const firstWorld = createRecordingWorld();
  const first = mountTemplateGallery(container, { world: firstWorld });
  assert.equal(container.totalListeners(), 4);
  assert.equal(container.listenerCount('click'), 1);

  const secondWorld = createRecordingWorld();
  const second = mountTemplateGallery(container, { world: secondWorld });
  assert.ok(second);
  assert.notEqual(first, second);
  assert.equal(container.totalListeners(), 4, 'previous listeners must be removed before re-binding');
  assert.equal(container.listenerCount('click'), 1);
  assert.equal(second.getState().filteredCount, 12);

  // Old instance no longer drives the DOM or world.
  const oldRender = container.innerHTML;
  first.setCategory('Gaming');
  assert.equal(container.innerHTML, oldRender, 'destroyed instance must not re-render the shared container');
  const oldApply = first.applyBlueprint('zen_reading_sanctuary');
  assert.equal(oldApply.ok, false);
  assert.match(oldApply.error, /destroyed/i);
  assert.equal(firstWorld.calls.length, 0);
  assert.equal(first.selectBlueprint('imax_private_cinema'), null);

  // New instance works normally.
  clickAction(container, 'apply', { 'data-blueprint-id': 'zen_reading_sanctuary' });
  assert.equal(secondWorld.calls.length, 7);
  assert.equal(second.getState().lastAppliedId, 'zen_reading_sanctuary');

  second.destroy();
  assert.equal(container.innerHTML, '');
  assert.equal(container.totalListeners(), 0);
  assert.equal(doc.listenerCount('keydown'), 0);
});

test('destroy clears the container, removes all listeners, and makes remaining API calls safe no-ops', () => {
  const { doc, container, api } = mountWith({ mountOptions: { world: createRecordingWorld() } });
  assert.ok(container.innerHTML.length > 0);
  assert.equal(doc.listenerCount('keydown'), 1);
  assert.equal(container.totalListeners(), 4);

  api.selectBlueprint('imax_private_cinema');
  api.openProtocol('imax_private_cinema');
  api.destroy();

  assert.equal(container.innerHTML, '');
  assert.equal(container.totalListeners(), 0);
  assert.equal(doc.listenerCount('keydown'), 0);

  // Idempotent destroy.
  assert.doesNotThrow(() => api.destroy());
  assert.doesNotThrow(() => api.destroy());

  // API calls after destroy are safe and do not re-render or throw.
  const stateBefore = api.getState();
  assert.equal(typeof stateBefore, 'object');
  assert.equal(api.setCategory('Gaming').category, stateBefore.category);
  assert.equal(api.setMode('hyper_gaming').mode, stateBefore.mode);
  assert.equal(api.setQuery('x').query, stateBefore.query);
  assert.equal(api.selectBlueprint('fullstack_dev_studio'), null);
  assert.equal(api.applyBlueprint('fullstack_dev_studio').ok, false);
  assert.equal(api.openProtocol('fullstack_dev_studio').protocolOpen, false);
  assert.equal(api.closeProtocol().protocolOpen, false);
  assert.equal(container.innerHTML, '');
  assert.equal(container.totalListeners(), 0);

  // Remounting after destroy produces a fresh working gallery with styles still present.
  const fresh = mountTemplateGallery(container, {});
  assert.ok(fresh);
  assert.equal(fresh.getState().filteredCount, 12);
  assert.ok(container.innerHTML.includes('data-tg-action="select"'));
  assert.equal(doc._headChildren.length, 1);
  fresh.destroy();
});

test('mountTemplateGallery resolves string selectors and rejects invalid containers', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  doc.querySelector = (selector) => (selector === '#blueprint-gallery' ? container : null);
  const previousDocument = Object.getOwnPropertyDescriptor(globalThis, 'document');
  Object.defineProperty(globalThis, 'document', { value: doc, configurable: true, writable: true });
  try {
    const api = mountTemplateGallery('#blueprint-gallery', { initialCategory: 'Creative' });
    assert.ok(api);
    assert.equal(api.getState().category, 'Creative');
    assert.equal(api.getState().filteredCount, 2);
    assert.equal(mountTemplateGallery('#missing-gallery', {}), null);
    api.destroy();
  } finally {
    if (previousDocument) Object.defineProperty(globalThis, 'document', previousDocument);
    else delete globalThis.document;
  }

  // Invalid targets / documents.
  assert.equal(mountTemplateGallery(null), null);
  assert.equal(mountTemplateGallery(undefined), null);
  assert.equal(mountTemplateGallery(42), null);
  assert.equal(mountTemplateGallery({}), null, 'object without innerHTML or appendChild is rejected');
  assert.equal(mountTemplateGallery({ innerHTML: '' }), null, 'container without ownerDocument and no global document is rejected');
  assert.equal(mountTemplateGallery({ innerHTML: '', ownerDocument: {} }), null, 'document without createElement is rejected');
  assert.equal(mountTemplateGallery('#selector-without-document'), null);
});

test('mountTemplateGallery keeps injected markup inert when query/blueprint text is hostile', () => {
  const { container, api } = mountWith();
  api.setQuery('"><script>alert(1)</script>');
  assert.ok(!container.innerHTML.includes('<script>alert(1)</script>'));
  assert.ok(container.innerHTML.includes('value="&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;"'));
  assert.ok(container.innerHTML.includes('data-tg-empty'));

  api.setQuery('');
  api.setCategory('Coding');
  assert.ok(!container.innerHTML.includes('<script>'));
  assert.equal(countOccurrences(container.innerHTML, 'data-tg-action="select"'), 2);
  api.destroy();
});

test('the interactive gallery never leaks mutable internal state', () => {
  const { api } = mountWith({ mountOptions: { initialCategory: 'Gaming' } });
  const snapshot = api.getState();
  snapshot.category = 'Hacked';
  snapshot.filteredIds.push('injected');
  snapshot.categories.push('Injected');
  snapshot.status = 'tampered';
  const next = api.getState();
  assert.equal(next.category, 'Gaming');
  assert.deepEqual(next.filteredIds, ['hyper_gaming_cockpit', 'sim_racing_rig']);
  assert.deepEqual(next.categories, EXPECTED_CATEGORIES);
  assert.notEqual(next.status, 'tampered');
  assert.notEqual(next.selectedBlueprint, null);
  assert.ok(Object.isFrozen(next.selectedBlueprint));
  api.destroy();
});
