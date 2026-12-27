// Blood Aura — Holographic Earth Lab tests.
// Covers module hygiene, city/satellite catalogs, pure geometry (great-circle
// distance, arc sampling, projection), style injection, mock-DOM mount,
// selection/toggles, click delegation, animation lifecycle and clean teardown.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  EARTH_RADIUS_KM,
  GLOBE_LAUNCH_URL,
  GLOBE_LAB_STYLE_ID,
  GLOBE_EARTH_LAB_CSS,
  EARTH_CITY_BEACONS,
  ORBITAL_SATELLITES,
  findCityBeacon,
  latLonToVec3,
  computeGreatCircleDistanceKm,
  computeGreatCircleArc,
  projectGlobePoint,
  computeSatellitePosition,
  ensureGlobeEarthLabStyles,
  mountGlobeEarthLab,
} from '../site/js/globe-earth-lab.js';
import defaultMount from '../site/js/globe-earth-lab.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/globe-earth-lab.js');
const jsSource = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, epsilon = 1e-6) => {
  assert.ok(
    Math.abs(actual - expected) <= epsilon,
    `expected ${actual} to be within ${epsilon} of ${expected}`,
  );
};

const norm3 = (v) => Math.hypot(v.x, v.y, v.z);

/* ── Mock DOM helpers ───────────────────────────────────────────────────── */

function createMockElement(tag = 'div', attrs = {}) {
  const listeners = new Map();
  const attributes = new Map(Object.entries(attrs));
  const classes = new Set();
  const el = {
    tagName: String(tag).toUpperCase(),
    id: attrs.id || '',
    innerHTML: '',
    textContent: '',
    value: attrs.value ?? '',
    checked: Boolean(attrs.checked),
    style: {},
    width: attrs.width,
    height: attrs.height,
    parentNode: null,
    classList: {
      add(name) { classes.add(name); },
      remove(name) { classes.delete(name); },
      contains(name) { return classes.has(name); },
      toggle(name, force) {
        if (force === undefined) {
          if (classes.has(name)) classes.delete(name);
          else classes.add(name);
        } else if (force) classes.add(name);
        else classes.delete(name);
      },
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(fn);
    },
    removeEventListener(type, fn) {
      listeners.get(type)?.delete(fn);
    },
    dispatch(type, event = {}) {
      const payload = {
        target: el,
        stopPropagation() { payload._stopped = true; },
        preventDefault() { payload._prevented = true; },
        ...event,
      };
      for (const fn of [...(listeners.get(type) || [])]) fn(payload);
      return payload;
    },
    listenerCount(type) {
      return listeners.get(type)?.size || 0;
    },
    setAttribute(name, value) {
      attributes.set(name, String(value));
    },
    getAttribute(name) {
      return attributes.has(name) ? attributes.get(name) : null;
    },
    closest(selector) {
      if (selector === '[data-gel-city]' && attributes.has('data-gel-city')) return el;
      if (selector === '[data-gel-action]' && attributes.has('data-gel-action')) return el;
      return null;
    },
  };
  return el;
}

function createMockDocument() {
  const headChildren = [];
  const doc = {
    head: {
      children: headChildren,
      appendChild(el) {
        headChildren.push(el);
        el.parentNode = doc.head;
        return el;
      },
    },
    createElement(tag) {
      return createMockElement(tag);
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
  };
  return doc;
}

function createMockContext() {
  const calls = [];
  const gradient = { addColorStop() {} };
  return new Proxy({ calls }, {
    get(target, prop) {
      if (prop in target) return target[prop];
      if (prop === 'createRadialGradient' || prop === 'createLinearGradient') {
        return (...args) => {
          target.calls.push([prop, ...args]);
          return gradient;
        };
      }
      if (typeof prop === 'string') {
        return (...args) => {
          target.calls.push([prop, ...args]);
          return undefined;
        };
      }
      return undefined;
    },
    set(target, prop, value) {
      target[prop] = value;
      return true;
    },
  });
}

function createMockEnvironment({ ctx = null, raf = null, matchMediaReduce = false } = {}) {
  const map = new Map();
  const container = createMockElement('div');
  container.querySelector = (selector) => {
    if (!map.has(selector)) {
      const el = createMockElement('div');
      if (selector === '[data-gel-canvas]') {
        el.width = 720;
        el.height = 720;
        el.getContext = (type) => (type === '2d' ? ctx : null);
      }
      map.set(selector, el);
    }
    return map.get(selector);
  };
  container.querySelectorAll = () => [];
  container.element = (selector) => container.querySelector(selector);

  const doc = createMockDocument();
  doc.defaultView = {
    matchMedia(query) {
      return { matches: Boolean(matchMediaReduce) && /prefers-reduced-motion/.test(query) };
    },
  };
  if (raf) doc.defaultView = { ...doc.defaultView, ...raf };
  container.ownerDocument = doc;
  return { container, doc, map };
}

function createFakeRafWindow() {
  const queue = [];
  return {
    queue,
    requestAnimationFrame(fn) {
      queue.push(fn);
      return queue.length;
    },
    cancelAnimationFrame(id) {
      queue[id - 1] = null;
    },
  };
}

/* ── 1. Module integrity ────────────────────────────────────────────────── */

test('globe-earth-lab module exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/globe-earth-lab.js exists');
  const source = readFileSync(JS_PATH, 'utf8');
  assert.ok(source.length > 15000, `module is substantial (${source.length} bytes)`);
  assert.ok(statSync(JS_PATH).size > 100);
  assert.doesNotMatch(source, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(source, /^import\s|require\(/m, 'zero-dependency ES module');
  assert.doesNotMatch(source, /^document\.|^window\./m, 'no top-level DOM access');
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
});

test('module exports the complete public API and default mount', () => {
  assert.equal(typeof mountGlobeEarthLab, 'function');
  assert.equal(defaultMount, mountGlobeEarthLab);
  assert.equal(typeof latLonToVec3, 'function');
  assert.equal(typeof computeGreatCircleDistanceKm, 'function');
  assert.equal(typeof computeGreatCircleArc, 'function');
  assert.equal(typeof projectGlobePoint, 'function');
  assert.equal(typeof computeSatellitePosition, 'function');
  assert.equal(typeof findCityBeacon, 'function');
  assert.equal(typeof ensureGlobeEarthLabStyles, 'function');
  assert.equal(EARTH_RADIUS_KM, 6371);
  assert.equal(GLOBE_LAUNCH_URL, './arcade.html?world=aura-earth');
  assert.equal(typeof GLOBE_EARTH_LAB_CSS, 'string');
  assert.ok(Array.isArray(EARTH_CITY_BEACONS));
  assert.ok(Array.isArray(ORBITAL_SATELLITES));
  assert.equal(globalThis.document, undefined, 'importing module does not create a document');
});

/* ── 2. City beacons & satellites ───────────────────────────────────────── */

test('EARTH_CITY_BEACONS contains 6 frozen global hubs with routes and UTC offsets', () => {
  assert.ok(Object.isFrozen(EARTH_CITY_BEACONS));
  assert.equal(EARTH_CITY_BEACONS.length, 6);
  const names = new Set(EARTH_CITY_BEACONS.map((c) => c.name));
  for (const name of ['Tokyo', 'New York', 'London', 'San Francisco', 'Sydney', 'São Paulo']) {
    assert.ok(names.has(name), `includes ${name}`);
  }
  const ids = new Set(EARTH_CITY_BEACONS.map((c) => c.id));
  assert.equal(ids.size, 6);
  assert.deepEqual(
    EARTH_CITY_BEACONS.map((c) => c.id),
    ['tokyo', 'new-york', 'london', 'san-francisco', 'sydney', 'sao-paulo'],
  );
  for (const city of EARTH_CITY_BEACONS) {
    assert.ok(Object.isFrozen(city), `${city.id} is frozen`);
    assert.ok(Number.isFinite(city.lat) && city.lat >= -90 && city.lat <= 90, `${city.id} lat`);
    assert.ok(Number.isFinite(city.lon) && city.lon >= -180 && city.lon <= 180, `${city.id} lon`);
    assert.ok(Number.isFinite(city.utcOffset), `${city.id} utcOffset`);
    assert.match(city.utcOffsetLabel, /^UTC[+-]\d{2}:\d{2}$/);
    assert.ok(Object.isFrozen(city.routes), `${city.id} routes frozen`);
    assert.ok(city.routes.length >= 2, `${city.id} has routes`);
    for (const routeId of city.routes) {
      assert.ok(ids.has(routeId), `${city.id} route ${routeId} resolves`);
      assert.notEqual(routeId, city.id, 'no self route');
    }
  }
  assert.equal(findCityBeacon('tokyo').name, 'Tokyo');
  assert.equal(findCityBeacon('São Paulo').id, 'sao-paulo');
  assert.equal(findCityBeacon('new york').id, 'new-york');
  assert.equal(findCityBeacon('atlantis'), null);
});

test('ORBITAL_SATELLITES exposes 6 frozen live satellites', () => {
  assert.ok(Object.isFrozen(ORBITAL_SATELLITES));
  assert.ok(ORBITAL_SATELLITES.length >= 4);
  const ids = new Set(ORBITAL_SATELLITES.map((s) => s.id));
  assert.equal(ids.size, ORBITAL_SATELLITES.length);
  for (const sat of ORBITAL_SATELLITES) {
    assert.ok(Object.isFrozen(sat));
    assert.ok(typeof sat.id === 'string' && sat.id.length > 0);
    assert.ok(typeof sat.name === 'string' && sat.name.length > 0);
    assert.ok(sat.altitudeKm > 0);
    assert.ok(sat.inclinationDeg >= 0 && sat.inclinationDeg <= 180);
    assert.ok(sat.periodMin > 0);
  }
});

/* ── 3. Pure geometry helpers ───────────────────────────────────────────── */

test('latLonToVec3 maps equirectangular coordinates onto a unit sphere', () => {
  const front = latLonToVec3(0, 0, 1);
  approx(front.x, 0);
  approx(front.y, 0);
  approx(front.z, 1);

  const north = latLonToVec3(90, 0, 1);
  approx(north.y, 1, 1e-12);
  approx(norm3(north), 1, 1e-12);

  const south = latLonToVec3(-90, 123, 1);
  approx(south.y, -1, 1e-12);

  const east = latLonToVec3(0, 90, 1);
  approx(east.x, 1, 1e-12);
  approx(east.z, 0, 1e-12);

  const scaled = latLonToVec3(35.6762, 139.6503, 2.5);
  approx(norm3(scaled), 2.5, 1e-9);

  for (const city of EARTH_CITY_BEACONS) {
    approx(norm3(latLonToVec3(city.lat, city.lon, 1)), 1, 1e-9);
  }
  const fallback = latLonToVec3(NaN, undefined, 1);
  approx(norm3(fallback), 1, 1e-9);
});

test('computeGreatCircleDistanceKm matches known intercity distances', () => {
  const byId = Object.fromEntries(EARTH_CITY_BEACONS.map((c) => [c.id, c]));
  const nycLondon = computeGreatCircleDistanceKm(byId['new-york'], byId.london);
  approx(nycLondon, 5570, 25);
  assert.ok(Math.abs(nycLondon - 5570.222) < 5);

  const nycSf = computeGreatCircleDistanceKm(byId['new-york'], byId['san-francisco']);
  assert.ok(nycSf > 4100 && nycSf < 4170, `NYC→SF ~4130 km, got ${nycSf}`);

  const tokyoSf = computeGreatCircleDistanceKm(byId.tokyo, byId['san-francisco']);
  assert.ok(tokyoSf > 8200 && tokyoSf < 8350, `Tokyo→SF ~8275 km, got ${tokyoSf}`);

  assert.equal(computeGreatCircleDistanceKm(byId.tokyo, byId.tokyo), 0);
  assert.ok(
    Math.abs(
      computeGreatCircleDistanceKm(byId.tokyo, byId.sydney)
        - computeGreatCircleDistanceKm(byId.sydney, byId.tokyo),
    ) < 1e-9,
    'distance is symmetric',
  );
  // Antipodal points are half the great circle (~20,015 km).
  approx(computeGreatCircleDistanceKm({ lat: 0, lon: 0 }, { lat: 0, lon: 180 }), Math.PI * EARTH_RADIUS_KM, 1e-6);
});

test('computeGreatCircleArc returns a raised smooth arc between hubs', () => {
  const nyc = EARTH_CITY_BEACONS.find((c) => c.id === 'new-york');
  const london = EARTH_CITY_BEACONS.find((c) => c.id === 'london');
  const arc = computeGreatCircleArc(nyc, london, 24);
  assert.equal(arc.length, 25);

  const start = latLonToVec3(nyc.lat, nyc.lon, 1);
  const end = latLonToVec3(london.lat, london.lon, 1);
  approx(arc[0].x, start.x, 1e-9);
  approx(arc[0].y, start.y, 1e-9);
  approx(arc[0].z, start.z, 1e-9);
  approx(arc[24].x, end.x, 1e-9);
  approx(arc[24].y, end.y, 1e-9);
  approx(arc[24].z, end.z, 1e-9);

  // Endpoints on the surface, midpoint lifts above the globe.
  approx(norm3(arc[0]), 1, 1e-9);
  approx(norm3(arc[24]), 1, 1e-9);
  const mid = arc[12];
  assert.ok(norm3(mid) > 1.02, 'midpoint is raised above the surface');
  assert.ok(norm3(mid) < 1.2, 'midpoint lift stays modest');

  // Every sample remains finite and radius rises monotonically to midpoint.
  for (const pt of arc) {
    assert.ok(Number.isFinite(pt.x) && Number.isFinite(pt.y) && Number.isFinite(pt.z));
  }
  assert.ok(norm3(arc[6]) > norm3(arc[0]));
  assert.ok(norm3(arc[6]) < norm3(arc[12]));

  // Degenerate and custom-step calls stay safe.
  const same = computeGreatCircleArc(nyc, nyc, 4);
  assert.equal(same.length, 5);
  for (const pt of same) approx(norm3(pt), 1, 0.05);
  const scaled = computeGreatCircleArc(nyc, london, 8, 2);
  approx(norm3(scaled[0]), 2, 1e-9);
  assert.ok(norm3(scaled[4]) > 2);
});

test('projectGlobePoint rotates by yaw/pitch and reports hemisphere visibility', () => {
  const front = latLonToVec3(0, 0, 1);
  const identity = projectGlobePoint(front, 0, 0);
  approx(identity.x, 0);
  approx(identity.y, 0);
  approx(identity.z, 1);
  assert.equal(identity.visible, true);
  assert.equal(identity.depth, identity.z);

  const back = projectGlobePoint(front, Math.PI, 0);
  approx(back.z, -1, 1e-12);
  assert.equal(back.visible, false);

  const side = projectGlobePoint(front, Math.PI / 2, 0);
  approx(side.x, 1, 1e-12);
  approx(side.z, 0, 1e-12);
  assert.equal(side.visible, false);

  // Rotation preserves vector length.
  const north = latLonToVec3(90, 0, 1);
  const tilted = projectGlobePoint(north, 0.7, 0.4);
  approx(Math.hypot(tilted.x, tilted.y, tilted.z), 1, 1e-12);

  // Pitching the globe rotates the north pole onto the front hemisphere.
  const pitched = projectGlobePoint(north, 0, Math.PI / 2);
  approx(pitched.z, 1, 1e-12);
  assert.equal(pitched.visible, true);

  // Accepts array-style vectors too and stays finite for junk input.
  const arrayForm = projectGlobePoint([0, 0, 1], 0, 0);
  approx(arrayForm.z, 1);
  assert.ok(Number.isFinite(projectGlobePoint({}, NaN, NaN).x));
});

test('computeSatellitePosition traces a periodic orbit above the Earth', () => {
  for (const sat of ORBITAL_SATELLITES) {
    const p0 = computeSatellitePosition(sat, 0);
    const expectedRadius = 1 + sat.altitudeKm / EARTH_RADIUS_KM;
    approx(p0.radius, expectedRadius, 1e-9);
    approx(norm3(p0), expectedRadius, 1e-9);
    assert.ok(p0.radius > 1);

    const periodMs = sat.periodMin * 60000;
    const pLater = computeSatellitePosition(sat, periodMs / 4);
    assert.ok(Math.abs(pLater.x - p0.x) + Math.abs(pLater.y - p0.y) + Math.abs(pLater.z - p0.z) > 1e-3);
    const pPeriod = computeSatellitePosition(sat, periodMs);
    approx(pPeriod.x, p0.x, 1e-9);
    approx(pPeriod.y, p0.y, 1e-9);
    approx(pPeriod.z, p0.z, 1e-9);
  }
});

/* ── 4. Styles & markup ─────────────────────────────────────────────────── */

test('GLOBE_EARTH_LAB_CSS is scoped, obsidian glass and reduced-motion aware', () => {
  const css = GLOBE_EARTH_LAB_CSS;
  assert.ok(css.length > 3000, 'stylesheet is substantial');
  assert.doesNotMatch(css, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.equal((css.match(/\{/g) || []).length, (css.match(/\}/g) || []).length, 'balanced braces');
  assert.doesNotMatch(css, /@import|url\(\s*['"]?https?:/i, 'no external assets');
  assert.ok(css.includes('#05050a'), 'obsidian glass background');
  assert.ok(css.includes('#ff2e58'), 'crimson accent');
  assert.ok(css.includes('#38bdf8'), 'cyan accent');
  assert.match(css, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(css, /@media \(max-width: 720px\)/);
  for (const selector of [
    '.gel ',
    '.gel-stage',
    '.gel-canvas',
    '.gel-beacon',
    '.gel-beacon.is-selected',
    '.gel-toggle.is-on',
    '.gel-launch',
    '.gel-readout',
    '.gel-routes',
  ]) {
    assert.ok(css.includes(selector), `stylesheet styles ${selector}`);
  }
});

test('ensureGlobeEarthLabStyles injects the stylesheet exactly once per document', () => {
  assert.equal(ensureGlobeEarthLabStyles(null), null);
  assert.equal(ensureGlobeEarthLabStyles({}), null);
  const doc = createMockDocument();
  const first = ensureGlobeEarthLabStyles(doc);
  assert.ok(first);
  assert.equal(first.id, GLOBE_LAB_STYLE_ID);
  assert.equal(first.textContent, GLOBE_EARTH_LAB_CSS);
  assert.equal(doc.head.children.length, 1);
  const second = ensureGlobeEarthLabStyles(doc);
  assert.equal(second, first);
  assert.equal(doc.head.children.length, 1);
});

/* ── 5. Mount lifecycle ─────────────────────────────────────────────────── */

test('mountGlobeEarthLab returns a safe no-op controller for invalid containers', () => {
  for (const input of [null, undefined, '#missing', '', 42]) {
    const controller = mountGlobeEarthLab(input);
    for (const method of ['selectCity', 'setAurora', 'setOrbit', 'getState', 'destroy']) {
      assert.equal(typeof controller[method], 'function', `${method} is a function`);
    }
    assert.equal(controller.selectCity('tokyo'), null);
    assert.equal(controller.setAurora(false), null);
    assert.equal(controller.setOrbit(false), null);
    const state = controller.getState();
    assert.equal(state.selectedCityId, 'tokyo');
    assert.equal(state.aurora, true);
    assert.equal(state.orbit, true);
    assert.equal(state.cities.length, 6);
    assert.equal(state.satellites.length, ORBITAL_SATELLITES.length);
    controller.destroy();
    controller.destroy();
  }
});

test('mountGlobeEarthLab renders markup, injects styles and exposes the API', () => {
  const env = createMockEnvironment();
  const controller = mountGlobeEarthLab(env.container, { autoStart: false });
  assert.deepEqual(
    Object.keys(controller).sort(),
    ['destroy', 'getState', 'selectCity', 'setAurora', 'setOrbit'],
  );
  assert.equal(env.doc.head.children.length, 1);
  assert.equal(env.doc.head.children[0].id, GLOBE_LAB_STYLE_ID);

  const html = env.container.innerHTML;
  assert.match(html, /data-gel-root/);
  assert.match(html, /class="gel"/);
  assert.match(html, /data-gel-canvas/);
  assert.match(html, /data-gel-action="aurora"/);
  assert.match(html, /data-gel-action="orbit"/);
  assert.match(html, /href="\.\/arcade\.html\?world=aura-earth"/);
  assert.match(html, /data-gel-launch/);
  for (const city of EARTH_CITY_BEACONS) {
    assert.ok(html.includes(`data-gel-city="${city.id}"`), `markup includes ${city.id} beacon`);
    assert.ok(html.includes(city.name.replace('&', '&amp;')), `markup includes ${city.name}`);
  }
  assert.match(html, /Aurora/);
  assert.match(html, /Tokyo/);

  const state = controller.getState();
  assert.equal(state.selectedCityId, 'tokyo');
  assert.equal(state.selectedCity.id, 'tokyo');
  assert.equal(state.city.id, 'tokyo');
  assert.equal(state.aurora, true);
  assert.equal(state.orbit, true);
  assert.equal(state.cities.length, 6);
  assert.equal(state.satellites.length, ORBITAL_SATELLITES.length);
  assert.equal(state.routes.length, 3);
  for (const route of state.routes) {
    assert.ok(route.distanceKm > 1000);
    assert.ok(Array.isArray(route.arc) && route.arc.length > 2);
  }
  assert.equal(state.launchUrl, './arcade.html?world=aura-earth');
  assert.ok(Number.isFinite(state.yaw) && Number.isFinite(state.pitch));
  assert.equal(state.reducedMotion, false);
  assert.equal(state.destroyed, false);

  controller.destroy();
});

test('selectCity switches hub, routes and readouts while rejecting unknown hubs', () => {
  const env = createMockEnvironment();
  const controller = mountGlobeEarthLab(env.container, { autoStart: false, selectedCityId: 'london' });
  assert.equal(controller.getState().selectedCityId, 'london');
  assert.equal(env.container.element('[data-gel-city-name]').textContent, 'London');

  const nyc = controller.selectCity('new-york');
  assert.equal(nyc.id, 'new-york');
  assert.equal(controller.getState().selectedCityId, 'new-york');
  assert.equal(controller.getState().selectedCity.name, 'New York');
  assert.deepEqual(
    controller.getState().routes.map((r) => r.toId),
    ['london', 'san-francisco', 'sao-paulo'],
  );
  assert.equal(env.container.element('[data-gel-city-name]').textContent, 'New York');
  assert.match(env.container.element('[data-gel-city-coords]').textContent, /N/);
  assert.match(env.container.element('[data-gel-city-coords]').textContent, /W/);
  assert.match(env.container.element('[data-gel-utc]').textContent, /UTC-05:00/);
  assert.match(env.container.element('[data-gel-routes]').innerHTML, /London/);
  assert.match(env.container.element('[data-gel-routes]').innerHTML, /Sao Paulo|São Paulo/);
  assert.match(env.container.element('[data-gel-readout]').textContent, /New York/);
  assert.equal(env.container.element('[data-gel-root]').getAttribute('data-selected-city'), 'new-york');
  assert.equal(env.container.element('[data-gel-city="new-york"]').getAttribute('aria-pressed'), 'true');
  assert.equal(env.container.element('[data-gel-city="london"]').getAttribute('aria-pressed'), 'false');
  assert.ok(env.container.element('[data-gel-city="new-york"]').classList.contains('is-selected'));

  // Accent-insensitive names and objects are accepted.
  assert.equal(controller.selectCity('São Paulo').id, 'sao-paulo');
  assert.equal(controller.selectCity({ id: 'sydney' }).id, 'sydney');
  assert.equal(controller.selectCity('atlantis'), null);
  assert.equal(controller.selectCity(''), null);
  assert.equal(controller.getState().selectedCityId, 'sydney');

  controller.destroy();
});

test('setAurora and setOrbit toggle state and synced UI controls', () => {
  const env = createMockEnvironment();
  const controller = mountGlobeEarthLab(env.container, { autoStart: false });

  const auroraBtn = env.container.element('[data-gel-action="aurora"]');
  const orbitBtn = env.container.element('[data-gel-action="orbit"]');
  assert.equal(controller.getState().aurora, true);
  assert.equal(auroraBtn.getAttribute('aria-pressed'), 'true');
  assert.ok(auroraBtn.classList.contains('is-on'));

  assert.equal(controller.setAurora(false), false);
  assert.equal(controller.getState().aurora, false);
  assert.equal(auroraBtn.getAttribute('aria-pressed'), 'false');
  assert.equal(auroraBtn.classList.contains('is-on'), false);
  assert.equal(env.container.element('[data-gel-aurora-state]').textContent, 'OFF');
  assert.equal(env.container.element('[data-gel-root]').getAttribute('data-aurora'), 'false');
  assert.match(env.container.element('[data-gel-readout]').textContent, /AURORA OFF/);

  assert.equal(controller.setAurora(true), true);
  assert.equal(controller.getState().aurora, true);
  assert.equal(env.container.element('[data-gel-aurora-state]').textContent, 'ON');

  assert.equal(controller.setOrbit(false), false);
  assert.equal(controller.getState().orbit, false);
  assert.equal(orbitBtn.getAttribute('aria-pressed'), 'false');
  assert.equal(env.container.element('[data-gel-orbit-state]').textContent, 'OFF');
  assert.equal(env.container.element('[data-gel-root]').getAttribute('data-orbit'), 'false');
  assert.match(env.container.element('[data-gel-readout]').textContent, /ORBIT OFF/);

  controller.setOrbit(true);
  assert.equal(controller.getState().orbit, true);
  assert.equal(env.container.element('[data-gel-orbit-state]').textContent, 'ON');
  controller.destroy();
});

test('mount respects initial options and reduced-motion preference', () => {
  const env = createMockEnvironment({ matchMediaReduce: true });
  const controller = mountGlobeEarthLab(env.container, {
    selectedCityId: 'sydney',
    aurora: false,
    orbit: false,
    yaw: 1.2,
    pitch: 0.3,
  });
  const state = controller.getState();
  assert.equal(state.selectedCityId, 'sydney');
  assert.equal(state.aurora, false);
  assert.equal(state.orbit, false);
  assert.ok(Math.abs(state.yaw - 1.2) < 1e-9);
  assert.ok(Math.abs(state.pitch - 0.3) < 1e-9);
  assert.equal(state.reducedMotion, true);
  controller.destroy();

  const env2 = createMockEnvironment();
  const explicit = mountGlobeEarthLab(env2.container, { reducedMotion: true });
  assert.equal(explicit.getState().reducedMotion, true);
  explicit.destroy();
});

/* ── 6. Click delegation & direct controls ──────────────────────────────── */

test('clicks on city beacons and toggles update state', () => {
  const env = createMockEnvironment();
  const controller = mountGlobeEarthLab(env.container, { autoStart: false });

  const [onClick] = [...(env.container.listenerCount('click') ? [true] : [])];
  assert.ok(onClick);
  assert.equal(env.container.listenerCount('click'), 1);

  // Delegated beacon click (target.closest('[data-gel-city]')).
  const beaconTarget = createMockElement('button', { 'data-gel-city': 'london' });
  const delegated = env.container.dispatch('click', { target: beaconTarget });
  assert.equal(controller.getState().selectedCityId, 'london');
  assert.equal(delegated._stopped, undefined);

  // Delegated toggle action click.
  const auroraTarget = createMockElement('button', { 'data-gel-action': 'aurora' });
  env.container.dispatch('click', { target: auroraTarget });
  assert.equal(controller.getState().aurora, false);
  const orbitTarget = createMockElement('button', { 'data-gel-action': 'orbit' });
  env.container.dispatch('click', { target: orbitTarget });
  assert.equal(controller.getState().orbit, false);

  // Non-matching target is a safe no-op.
  env.container.dispatch('click', { target: { closest: () => null } });
  env.container.dispatch('click', {});
  assert.equal(controller.getState().selectedCityId, 'london');

  // Direct listener on resolved toggle buttons works too (stopPropagation path).
  const auroraBtn = env.container.element('[data-gel-action="aurora"]');
  const payload = auroraBtn.dispatch('click');
  assert.equal(payload._stopped, true);
  assert.equal(controller.getState().aurora, true);

  // Direct beacon button listener selects that hub.
  const tokyoBtn = env.container.element('[data-gel-city="tokyo"]');
  tokyoBtn.dispatch('click');
  assert.equal(controller.getState().selectedCityId, 'tokyo');

  controller.destroy();
});

/* ── 7. Canvas animation & clean teardown ───────────────────────────────── */

test('animation loop advances time/orbit and destroy cancels frames and listeners', () => {
  const raf = createFakeRafWindow();
  const ctx = createMockContext();
  const env = createMockEnvironment({ ctx, raf });
  const controller = mountGlobeEarthLab(env.container, { selectedCityId: 'tokyo' });

  assert.equal(raf.queue.length, 1, 'one frame scheduled on mount');
  const initial = controller.getState();
  assert.ok(ctx.calls.some(([name]) => name === 'arc'), 'canvas globe is drawn');

  raf.queue[0](100);
  assert.equal(raf.queue.length, 2, 'next frame scheduled');
  const afterFirst = controller.getState();
  assert.equal(afterFirst.timeMs, 16, 'first frame uses 16 ms tick');
  assert.ok(afterFirst.yaw !== initial.yaw, 'orbit auto-rotates yaw');

  const yawBefore = afterFirst.yaw;
  raf.queue[1](116);
  const afterSecond = controller.getState();
  assert.equal(afterSecond.timeMs, 32);
  assert.ok(afterSecond.yaw !== yawBefore);

  // Turning orbit off freezes yaw while time continues.
  controller.setOrbit(false);
  const frozen = controller.getState();
  raf.queue[2](132);
  const afterPausedOrbit = controller.getState();
  assert.equal(afterPausedOrbit.timeMs, 48);
  assert.equal(afterPausedOrbit.yaw, frozen.yaw);

  controller.destroy();
  assert.equal(raf.queue[3], null, 'pending frame cancelled on destroy');
  assert.equal(env.container.innerHTML, '');
  assert.equal(env.container.listenerCount('click'), 0, 'click listener removed');
  assert.equal(controller.selectCity('london'), null);
  assert.equal(controller.setAurora(false), null);
  assert.equal(controller.setOrbit(true), null);
  assert.equal(controller.getState().destroyed, true);
  const callsAtDestroy = ctx.calls.length;
  controller.destroy(); // idempotent
  assert.equal(ctx.calls.length, callsAtDestroy);

  // Even if a stale frame callback fires, it must not reschedule or draw.
  const stale = raf.queue[0];
  if (typeof stale === 'function') stale(1000);
  assert.equal(ctx.calls.length, callsAtDestroy);
});

test('reduced motion prevents animation scheduling and style mounting is one-time', () => {
  const raf = createFakeRafWindow();
  const ctx = createMockContext();
  const env = createMockEnvironment({ ctx, raf, matchMediaReduce: true });
  const controller = mountGlobeEarthLab(env.container);
  assert.equal(raf.queue.length, 0, 'no animation frames under reduced motion');
  assert.ok(ctx.calls.length > 0, 'static frame still renders once');

  // Mounting a second lab on the same document reuses the injected style.
  const env2 = createMockEnvironment({ raf: createFakeRafWindow() });
  env2.container.ownerDocument = env.doc;
  env.doc.defaultView = env2.doc.defaultView;
  const second = mountGlobeEarthLab(env2.container, { autoStart: false });
  assert.equal(env.doc.head.children.length, 1);
  assert.notEqual(second.getState().selectedCityId, undefined);

  controller.destroy();
  second.destroy();
  controller.destroy();
  assert.equal(env.container.listenerCount('click'), 0);
  assert.equal(env2.container.listenerCount('click'), 0);
});

test('orbit drag rotates yaw/pitch and cleans up listeners on destroy', () => {
  const env = createMockEnvironment();
  const controller = mountGlobeEarthLab(env.container, { autoStart: false });
  const stage = env.container.element('[data-gel-stage]');
  assert.equal(stage.listenerCount('pointerdown'), 1);
  assert.equal(stage.listenerCount('pointermove'), 1);
  assert.equal(stage.listenerCount('pointerup'), 1);

  const before = controller.getState();
  const down = stage.dispatch('pointerdown', { clientX: 100, clientY: 100 });
  assert.equal(down._prevented, true);
  assert.ok(stage.classList.contains('is-dragging'));
  stage.dispatch('pointermove', { clientX: 140, clientY: 110 });
  const after = controller.getState();
  assert.ok(after.yaw !== before.yaw);
  assert.ok(after.pitch > before.pitch);
  stage.dispatch('pointerup', {});
  assert.equal(stage.classList.contains('is-dragging'), false);

  // Moves after release do nothing.
  const settled = controller.getState();
  stage.dispatch('pointermove', { clientX: 300, clientY: 300 });
  assert.equal(controller.getState().yaw, settled.yaw);
  assert.equal(controller.getState().pitch, settled.pitch);

  controller.destroy();
  assert.equal(stage.listenerCount('pointerdown'), 0);
  assert.equal(stage.listenerCount('pointermove'), 0);
  assert.equal(stage.listenerCount('pointerup'), 0);
  assert.equal(stage.listenerCount('pointercancel'), 0);
});

test('interval fallback is cleared on destroy (no dangling timers)', () => {
  const originalSetInterval = globalThis.setInterval;
  const originalClearInterval = globalThis.clearInterval;
  const active = new Map();
  let nextId = 1;
  globalThis.setInterval = (fn, ms) => {
    const id = nextId++;
    active.set(id, { fn, ms });
    return id;
  };
  globalThis.clearInterval = (id) => {
    active.delete(id);
  };
  try {
    const ctx = createMockContext();
    const env = createMockEnvironment({ ctx });
    // defaultView has no requestAnimationFrame -> interval fallback path
    const controller = mountGlobeEarthLab(env.container);
    assert.equal(active.size, 1, 'one interval scheduled');
    const [id, entry] = [...active.entries()][0];
    entry.fn();
    assert.equal(controller.getState().timeMs, 16);
    controller.destroy();
    assert.equal(active.size, 0, 'interval cleared on destroy');
    assert.ok(!active.has(id));
  } finally {
    globalThis.setInterval = originalSetInterval;
    globalThis.clearInterval = originalClearInterval;
  }
});
