// Blood Aura — Interactive 5-Monitor Virtual Desktop & 3D Tiling Spatial WM tests.
// Covers module hygiene, presets & OS profiles, monitor geometry, tiling math,
// cursor seam routing, gaze-bandwidth allocation, markup, scoped CSS injection
// and the full mount / controller lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  DEVICE_NAME,
  ERGONOMIC_VIEW_DISTANCE_M,
  ERGONOMIC_AZIMUTH_LIMIT_DEG,
  ERGONOMIC_ELEVATION_LIMIT_DEG,
  ERGONOMIC_ARC_SWEEP_DEG,
  TILE_AZIMUTH_SPAN_DEG,
  TILE_ELEVATION_SPAN_DEG,
  MIN_TILING_WINDOWS,
  MAX_TILING_WINDOWS,
  DEFAULT_WINDOW_COUNT,
  MIN_MASTER_RATIO,
  MAX_MASTER_RATIO,
  DEFAULT_MASTER_RATIO,
  MIN_DESK_MONITORS,
  MAX_DESK_MONITORS,
  DEFAULT_TOTAL_MBPS,
  MIN_TOTAL_MBPS,
  MAX_TOTAL_MBPS,
  FOCUS_BANDWIDTH_SHARE,
  FOCUS_REFRESH_HZ,
  PERIPHERAL_REFRESH_HZ,
  PERIPHERAL_LOW_POWER_HZ,
  PERIPHERAL_TEXT_MIN_MBPS,
  MULTIMONITOR_STYLE_ID,
  MULTIMONITOR_CSS,
  DEFAULT_PRESET_ID,
  DEFAULT_ALGORITHM_ID,
  DEFAULT_HOST_OS_ID,
  DESK_PRESETS,
  DESK_PRESET_IDS,
  HOST_OS_PROFILES,
  HOST_OS_IDS,
  TILING_ALGORITHMS,
  TILING_ALGORITHM_IDS,
  computeMonitorWidthIn,
  computeMonitorPpd,
  computeMonitorPoses,
  createAuxMonitor,
  spreadMonitorAzimuths,
  rectsOverlap,
  computeTiledLayout,
  routeCursorAcrossMonitors,
  normalizeTotalMbps,
  allocateMonitorBitrates,
  createDeskState,
  buildDeskSnapshot,
  formatMbps,
  formatPpd,
  formatSharePct,
  renderLayoutTiles,
  buildMultiMonitorMarkup,
  ensureMultiMonitorStyles,
  mountMultiMonitorDeskDemo,
} from '../site/js/multimonitor-desk-demo.js';
import defaultExport from '../site/js/multimonitor-desk-demo.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/multimonitor-desk-demo.js');
const jsSource = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, epsilon = 1e-6, message = '') => {
  assert.ok(
    Math.abs(actual - expected) <= epsilon,
    message || `expected ${actual} to be within ${epsilon} of ${expected}`,
  );
};

const PENTA = DESK_PRESETS.PENTA_COMMAND_BRIDGE.monitors;
const DUAL = DESK_PRESETS.DUAL_4K_STUDIO.monitors;

function syntheticMonitors(count, height = 1440) {
  return Array.from({ length: count }, (_, i) => ({
    id: `m${i + 1}`,
    label: `Monitor ${i + 1}`,
    pixelWidth: 2560,
    pixelHeight: height,
    maxRefreshHz: 120,
    widthIn: 23.5,
  }));
}

function createMockDocument({ reducedMotion = false } = {}) {
  const headChildren = [];
  const doc = {
    defaultView: {
      matchMedia(query) {
        return { matches: reducedMotion && /prefers-reduced-motion/.test(query), media: query };
      },
    },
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
        className: '',
        innerHTML: '',
        style: { setProperty() {} },
        setAttribute() {},
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
    querySelector() {
      return null;
    },
  };
  doc._headChildren = headChildren;
  return doc;
}

function createMockContainer(doc) {
  const listeners = new Map();
  return {
    innerHTML: '',
    ownerDocument: doc || null,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    querySelector() {
      return null;
    },
    querySelectorAll() {
      return [];
    },
    _listeners: listeners,
  };
}

function makeActionTrigger(attrs, selector = '[data-mm-action]') {
  const node = { getAttribute: (key) => (key in attrs ? attrs[key] : null) };
  const element = {
    closest(sel) {
      return sel === selector ? node : null;
    },
  };
  return { node, element, target: { target: element } };
}

// ---------------------------------------------------------------------------
// 1. File presence, syntax & pure-module hygiene
// ---------------------------------------------------------------------------

test('module exists, is substantial, passes node --check and has no placeholders', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/multimonitor-desk-demo.js exists');
  assert.ok(statSync(JS_PATH).size > 40000, 'module is substantial');
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
  assert.doesNotMatch(jsSource, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(jsSource, /^document\.|^window\./m);
  assert.doesNotMatch(jsSource, /^\s*import\s+.*from\s+['"]/m, 'zero-dependency: no imports');
});

test('module exports the required constants, pure math and mount API', () => {
  assert.equal(typeof computeTiledLayout, 'function');
  assert.equal(typeof routeCursorAcrossMonitors, 'function');
  assert.equal(typeof allocateMonitorBitrates, 'function');
  assert.equal(typeof mountMultiMonitorDeskDemo, 'function');
  assert.equal(defaultExport, mountMultiMonitorDeskDemo);
  assert.equal(typeof buildMultiMonitorMarkup, 'function');
  assert.equal(typeof ensureMultiMonitorStyles, 'function');
  assert.equal(typeof createDeskState, 'function');
  assert.equal(typeof buildDeskSnapshot, 'function');
  assert.match(jsSource, /export function computeTiledLayout\s*\(\s*windowCount\s*,\s*algorithm\s*,\s*masterRatio\s*=\s*DEFAULT_MASTER_RATIO\s*\)/);
  assert.match(jsSource, /export function routeCursorAcrossMonitors\s*\(\s*monitors\s*,\s*activeIndex\s*,\s*xNorm\s*,\s*yNorm\s*\)/);
  assert.match(jsSource, /export function allocateMonitorBitrates\s*\(\s*monitors\s*,\s*focusedIndex\s*,\s*totalMbps\s*=\s*DEFAULT_TOTAL_MBPS\s*\)/);
  assert.match(jsSource, /export function mountMultiMonitorDeskDemo\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.equal(DEVICE_NAME, 'XREAL Aura');
});

test('module imports cleanly in Node without touching the DOM', () => {
  assert.equal(typeof globalThis.document, 'undefined');
  assert.doesNotMatch(jsSource, /^document\.|^window\./m, 'no top-level DOM access');
  assert.equal(ensureMultiMonitorStyles(undefined), null);
  assert.equal(DEFAULT_PRESET_ID, 'PENTA_COMMAND_BRIDGE');
  assert.equal(DEFAULT_ALGORITHM_ID, 'MASTER_STACK');
  assert.equal(DEFAULT_HOST_OS_ID, 'macos');
});

test('ergonomic arc and bandwidth constants are coherent', () => {
  assert.equal(ERGONOMIC_ARC_SWEEP_DEG, ERGONOMIC_AZIMUTH_LIMIT_DEG * 2);
  assert.ok(ERGONOMIC_AZIMUTH_LIMIT_DEG >= 40 && ERGONOMIC_AZIMUTH_LIMIT_DEG <= 60);
  assert.ok(ERGONOMIC_ELEVATION_LIMIT_DEG >= 8 && ERGONOMIC_ELEVATION_LIMIT_DEG <= 20);
  assert.ok(ERGONOMIC_VIEW_DISTANCE_M >= 1 && ERGONOMIC_VIEW_DISTANCE_M <= 2);
  assert.equal(MIN_TILING_WINDOWS, 1);
  assert.equal(MAX_TILING_WINDOWS, 12);
  assert.equal(DEFAULT_WINDOW_COUNT, 4);
  assert.equal(DEFAULT_MASTER_RATIO, 0.55);
  assert.ok(MIN_MASTER_RATIO < DEFAULT_MASTER_RATIO && DEFAULT_MASTER_RATIO < MAX_MASTER_RATIO);
  assert.equal(MAX_DESK_MONITORS, 8);
  assert.equal(MIN_DESK_MONITORS, 2);
  assert.equal(DEFAULT_TOTAL_MBPS, 120);
  assert.equal(MIN_TOTAL_MBPS, 20);
  assert.equal(MAX_TOTAL_MBPS, 400);
  assert.equal(FOCUS_BANDWIDTH_SHARE, 0.6);
  assert.equal(FOCUS_REFRESH_HZ, 120);
  assert.equal(PERIPHERAL_REFRESH_HZ, 60);
  assert.equal(PERIPHERAL_LOW_POWER_HZ, 30);
  assert.equal(PERIPHERAL_TEXT_MIN_MBPS, 8);
});

// ---------------------------------------------------------------------------
// 2. Desk presets & monitor catalog
// ---------------------------------------------------------------------------

test('DESK_PRESETS exposes four frozen presets as array + named keys', () => {
  assert.ok(Array.isArray(DESK_PRESETS));
  assert.ok(Object.isFrozen(DESK_PRESETS));
  assert.equal(DESK_PRESETS.length, 4);
  assert.deepEqual([...DESK_PRESET_IDS], ['DUAL_4K_STUDIO', 'TRIPLE_DEV_PANORAMA', 'QUAD_TRADER_WALL', 'PENTA_COMMAND_BRIDGE']);
  assert.equal(DESK_PRESETS.DUAL_4K_STUDIO, DESK_PRESETS[0]);
  assert.equal(DESK_PRESETS.TRIPLE_DEV_PANORAMA, DESK_PRESETS[1]);
  assert.equal(DESK_PRESETS.QUAD_TRADER_WALL, DESK_PRESETS[2]);
  assert.equal(DESK_PRESETS.PENTA_COMMAND_BRIDGE, DESK_PRESETS[3]);
  for (const preset of DESK_PRESETS) {
    assert.ok(Object.isFrozen(preset));
    assert.ok(Object.isFrozen(preset.monitors));
    assert.match(preset.accent, /^#[0-9a-f]{6}$/i);
  }
});

test('presets have 2, 3, 4 and 5 monitors with unique ids and valid focus indices', () => {
  assert.deepEqual(DESK_PRESETS.map((preset) => preset.monitors.length), [2, 3, 4, 5]);
  const ids = new Set();
  for (const preset of DESK_PRESETS) {
    assert.ok(preset.id && preset.label && preset.shortLabel && preset.shortSpec && preset.tagline);
    assert.ok(Number.isInteger(preset.focusIndex));
    assert.ok(preset.focusIndex >= 0 && preset.focusIndex < preset.monitors.length);
    assert.ok(Number.isFinite(preset.arcSpanDeg) && preset.arcSpanDeg > 0);
    for (const monitor of preset.monitors) {
      assert.ok(!ids.has(monitor.id), `duplicate monitor id ${monitor.id}`);
      ids.add(monitor.id);
      assert.ok(monitor.label && monitor.role);
    }
  }
  assert.equal(ids.size, 14);
});

test('PENTA_COMMAND_BRIDGE is five curved monitors around a 34″ UWQHD helm', () => {
  const penta = DESK_PRESETS.PENTA_COMMAND_BRIDGE;
  assert.equal(penta.monitors.length, 5);
  assert.equal(penta.focusIndex, 2);
  for (const monitor of penta.monitors) {
    assert.equal(monitor.curved, true, `${monitor.id} is curved`);
    assert.ok(monitor.curveRadiusMm >= 1000, `${monitor.id} curve radius`);
  }
  const center = penta.monitors[2];
  assert.equal(center.pixelWidth, 3440);
  assert.equal(center.pixelHeight, 1440);
  assert.equal(center.diagonalIn, 34);
  assert.equal(center.azimuthDeg, 0);
  assert.deepEqual(penta.monitors.map((m) => m.azimuthDeg), [-45, -23, 0, 23, 45]);
  assert.equal(penta.monitors.filter((m) => m.curved).length, 5);
});

test('DUAL_4K_STUDIO pairs two flat 32″ 4K 120 Hz displays', () => {
  const dual = DESK_PRESETS.DUAL_4K_STUDIO;
  assert.equal(dual.monitors.length, 2);
  for (const monitor of dual.monitors) {
    assert.equal(monitor.curved, false);
    assert.equal(monitor.curveRadiusMm, 0);
    assert.equal(monitor.pixelWidth, 3840);
    assert.equal(monitor.pixelHeight, 2160);
    assert.equal(monitor.diagonalIn, 32);
    assert.equal(monitor.maxRefreshHz, 120);
    assert.ok(monitor.ppd > 90, `4K 32-inch ppd ${monitor.ppd}`);
  }
  const left = dual.monitors[0];
  const right = dual.monitors[1];
  assert.ok(left.azimuthDeg < 0 && right.azimuthDeg > 0);
  assert.ok(left.azimuthDeg < right.azimuthDeg);
});

test('every preset monitor sits inside the ergonomic arc and has sane geometry', () => {
  for (const preset of DESK_PRESETS) {
    let previousAz = -Infinity;
    for (const monitor of preset.monitors) {
      assert.ok(Math.abs(monitor.azimuthDeg) <= ERGONOMIC_AZIMUTH_LIMIT_DEG);
      assert.ok(Math.abs(monitor.elevationDeg) <= ERGONOMIC_ELEVATION_LIMIT_DEG);
      assert.ok(monitor.radiusM >= 1 && monitor.radiusM <= 2);
      assert.ok(monitor.widthIn > 15 && monitor.widthIn < 45, `${monitor.id} widthIn ${monitor.widthIn}`);
      assert.ok(monitor.heightIn > 8 && monitor.heightIn < 25);
      assert.ok(monitor.ppd >= 80 && monitor.ppd <= 200, `${monitor.id} ppd ${monitor.ppd}`);
      assert.ok(monitor.maxRefreshHz >= 120);
      assert.ok(monitor.azimuthDeg >= previousAz, 'preset monitors are ordered left to right');
      previousAz = monitor.azimuthDeg;
      assert.ok(Object.isFrozen(monitor));
    }
  }
});

test('TRIPLE_DEV_PANORAMA and QUAD_TRADER_WALL sizes, curves and refresh rates', () => {
  const triple = DESK_PRESETS.TRIPLE_DEV_PANORAMA;
  assert.equal(triple.monitors.length, 3);
  assert.equal(triple.focusIndex, 1);
  for (const monitor of triple.monitors) {
    assert.equal(monitor.curved, true);
    assert.equal(monitor.curveRadiusMm, 1500);
    assert.equal(monitor.pixelWidth, 2560);
    assert.equal(monitor.pixelHeight, 1440);
    assert.equal(monitor.maxRefreshHz, 120);
  }
  const quad = DESK_PRESETS.QUAD_TRADER_WALL;
  assert.equal(quad.monitors.length, 4);
  assert.equal(quad.focusIndex, 1);
  for (const monitor of quad.monitors) {
    assert.equal(monitor.curved, true);
    assert.equal(monitor.maxRefreshHz, 165);
    assert.equal(monitor.pixelWidth, 2560);
    assert.equal(monitor.pixelHeight, 1440);
  }
  assert.equal(new Set(quad.monitors.map((m) => m.id)).size, 4);
});

test('computeMonitorWidthIn and computeMonitorPpd derive physical geometry', () => {
  const width27 = computeMonitorWidthIn(27, 2560, 1440);
  approx(width27, 23.53, 0.02);
  const width34 = computeMonitorWidthIn(34, 3440, 1440);
  approx(width34, 31.36, 0.05);
  const ppd4k = computeMonitorPpd(3840, 2160, 32, 1.3);
  assert.ok(ppd4k > 110 && ppd4k < 150, `ppd4k ${ppd4k}`);
  const closer = computeMonitorPpd(3840, 2160, 32, 0.9);
  assert.ok(closer < ppd4k, 'closer panels subtend more degrees so PPD drops');
  const farther = computeMonitorPpd(3840, 2160, 32, 2.2);
  assert.ok(farther > ppd4k, 'farther panels subtend fewer degrees so PPD rises');
  assert.ok(Number.isFinite(computeMonitorPpd(undefined, undefined, undefined, undefined)));
});

test('computeMonitorPoses yields curved cylinder poses with 3D coordinates', () => {
  const poses = computeMonitorPoses(PENTA);
  assert.equal(poses.length, 5);
  const center = poses[2];
  assert.equal(center.curvature, 'curved');
  assert.equal(typeof center.cylinderRadiusM, 'number');
  assert.ok(center.cylinderRadiusM >= 1 && center.cylinderRadiusM <= 2);
  assert.ok(center.arcDeg > 20, `center arc ${center.arcDeg}`);
  approx(center.azimuthDeg, 0, 0.01);
  assert.ok(center.zM > 1.2 && center.zM < 1.4);
  approx(center.xM, 0, 0.01);
  const farLeft = poses[0];
  assert.ok(farLeft.xM < -0.9, 'far-left monitor sits to the left in 3D');
  assert.ok(farLeft.zM > 0.9, 'far-left monitor curves forward');
  const farRight = poses[4];
  approx(farRight.xM, -farLeft.xM, 0.01);
  approx(farRight.zM, farLeft.zM, 0.01);
  for (const pose of poses) {
    assert.ok(Math.abs(pose.azimuthDeg) <= ERGONOMIC_AZIMUTH_LIMIT_DEG);
    assert.ok(Math.abs(pose.elevationDeg) <= ERGONOMIC_ELEVATION_LIMIT_DEG);
    assert.equal(pose.ergonomic, true);
    assert.equal(pose.withinArc, true);
    assert.ok(pose.ppd > 50);
    approx(pose.yawDeg, -pose.azimuthDeg, 0.01);
    approx(pose.cylinder.center.xM, pose.xM, 0.001);
    approx(pose.cylinder.arcDeg, pose.arcDeg, 0.001);
  }
});

test('computeMonitorPoses clamps rogue azimuths / elevations and marks flat panels', () => {
  const poses = computeMonitorPoses([
    { id: 'rogue', pixelWidth: 3840, pixelHeight: 2160, widthIn: 28, maxRefreshHz: 120, azimuthDeg: 120, elevationDeg: -80, radiusM: 1.3, curveRadiusMm: 0 },
  ]);
  assert.equal(poses.length, 1);
  assert.equal(poses[0].azimuthDeg, ERGONOMIC_AZIMUTH_LIMIT_DEG);
  assert.equal(poses[0].elevationDeg, -ERGONOMIC_ELEVATION_LIMIT_DEG);
  assert.equal(poses[0].curvature, 'flat');
  assert.equal(poses[0].cylinderRadiusM, null);
  assert.equal(poses[0].arcDeg, 0);
  assert.equal(poses[0].withinArc, false);
  assert.deepEqual(computeMonitorPoses(null), []);
});

test('createAuxMonitor and spreadMonitorAzimuths stay inside the arc', () => {
  const aux = createAuxMonitor(6, 12);
  assert.equal(aux.id, 'aux-6');
  assert.equal(aux.curved, true);
  assert.equal(aux.pixelWidth, 2560);
  assert.equal(aux.maxRefreshHz, 120);
  assert.equal(aux.azimuthDeg, 12);
  const spread = spreadMonitorAzimuths([...PENTA, aux], 45);
  assert.equal(spread.length, 6);
  assert.deepEqual(spread.map((m) => m.azimuthDeg), [-45, -27, -9, 9, 27, 45]);
  assert.ok(spread.every((m) => Math.abs(m.azimuthDeg) <= ERGONOMIC_AZIMUTH_LIMIT_DEG));
  const single = spreadMonitorAzimuths([aux], 45);
  assert.equal(single[0].azimuthDeg, 0);
  assert.deepEqual(spreadMonitorAzimuths(null, 45), []);
});

// ---------------------------------------------------------------------------
// 3. Host OS profiles & tiling algorithm metadata
// ---------------------------------------------------------------------------

test('HOST_OS_PROFILES covers macOS, Linux and Windows with chrome personalities', () => {
  assert.ok(Array.isArray(HOST_OS_PROFILES));
  assert.ok(Object.isFrozen(HOST_OS_PROFILES));
  assert.equal(HOST_OS_PROFILES.length, 3);
  assert.deepEqual([...HOST_OS_IDS], ['macos', 'linux', 'windows']);
  assert.deepEqual(HOST_OS_PROFILES.map((p) => p.label), ['macOS', 'Linux', 'Windows']);
  assert.equal(HOST_OS_PROFILES.macos, HOST_OS_PROFILES[0]);
  assert.equal(HOST_OS_PROFILES.linux, HOST_OS_PROFILES[1]);
  assert.equal(HOST_OS_PROFILES.windows, HOST_OS_PROFILES[2]);
  for (const profile of HOST_OS_PROFILES) {
    assert.ok(Object.isFrozen(profile));
    assert.ok(Object.isFrozen(profile.apps));
    assert.ok(profile.apps.length >= 8);
    assert.equal(new Set(profile.apps).size, profile.apps.length);
    assert.ok(profile.styleName && profile.switcher && profile.glyph);
    assert.match(profile.accent, /^#[0-9a-f]{6}$/i);
  }
  assert.equal(HOST_OS_PROFILES.macos.controls, 'left');
  assert.equal(HOST_OS_PROFILES.linux.controls, 'right');
  assert.equal(HOST_OS_PROFILES.windows.controls, 'right');
  assert.equal(new Set(HOST_OS_PROFILES.map((p) => p.switcher)).size, 3);
});

test('TILING_ALGORITHMS exposes four frozen algorithms as array + named keys', () => {
  assert.ok(Array.isArray(TILING_ALGORITHMS));
  assert.ok(Object.isFrozen(TILING_ALGORITHMS));
  assert.equal(TILING_ALGORITHMS.length, 4);
  assert.deepEqual([...TILING_ALGORITHM_IDS], ['MASTER_STACK', 'BSP_SPLIT', 'PANORAMIC_COLUMNS', 'GRID_AUTO']);
  assert.equal(TILING_ALGORITHMS.MASTER_STACK, TILING_ALGORITHMS[0]);
  assert.equal(TILING_ALGORITHMS.BSP_SPLIT, TILING_ALGORITHMS[1]);
  assert.equal(TILING_ALGORITHMS.PANORAMIC_COLUMNS, TILING_ALGORITHMS[2]);
  assert.equal(TILING_ALGORITHMS.GRID_AUTO, TILING_ALGORITHMS[3]);
  for (const algorithm of TILING_ALGORITHMS) {
    assert.ok(Object.isFrozen(algorithm));
    assert.ok(algorithm.label && algorithm.shortLabel && algorithm.shortSpec && algorithm.description && algorithm.glyph);
  }
});

// ---------------------------------------------------------------------------
// 4. computeTiledLayout — rects, non-overlap, coverage & 3D tile poses
// ---------------------------------------------------------------------------

test('computeTiledLayout tiles 1..12 windows for every algorithm without overlap', () => {
  for (const algorithm of TILING_ALGORITHM_IDS) {
    for (let n = 1; n <= MAX_TILING_WINDOWS; n += 1) {
      const layout = computeTiledLayout(n, algorithm, 0.55);
      assert.equal(layout.algorithm, algorithm);
      assert.equal(layout.windowCount, n);
      assert.equal(layout.rects.length, n, `${algorithm} n=${n} rect count`);
      const masters = layout.rects.filter((rect) => rect.isMaster);
      assert.equal(masters.length, 1, `${algorithm} n=${n} exactly one master`);
      assert.equal(masters[0].index, layout.masterIndex);
      assert.equal(layout.overlapCount, 0, `${algorithm} n=${n} overlapCount`);
      approx(layout.coverage, 1, 1e-6, `${algorithm} n=${n} coverage`);
      for (const rect of layout.rects) {
        assert.ok(rect.x >= -1e-9 && rect.x <= 1 + 1e-9, `${algorithm} n=${n} x in range`);
        assert.ok(rect.y >= -1e-9 && rect.y <= 1 + 1e-9, `${algorithm} n=${n} y in range`);
        assert.ok(rect.w > 0 && rect.h > 0, `${algorithm} n=${n} positive size`);
        assert.ok(rect.x + rect.w <= 1 + 1e-9, `${algorithm} n=${n} x+w <= 1`);
        assert.ok(rect.y + rect.h <= 1 + 1e-9, `${algorithm} n=${n} y+h <= 1`);
      }
      for (let i = 0; i < layout.rects.length; i += 1) {
        for (let j = i + 1; j < layout.rects.length; j += 1) {
          assert.equal(rectsOverlap(layout.rects[i], layout.rects[j]), false, `${algorithm} n=${n} pair ${i}/${j} must not overlap`);
        }
      }
    }
  }
});

test('computeTiledLayout is deterministic and does not depend on call order', () => {
  const first = computeTiledLayout(6, 'BSP_SPLIT', 0.6);
  const second = computeTiledLayout(6, 'BSP_SPLIT', 0.6);
  assert.deepEqual(first, second);
  computeTiledLayout(3, 'GRID_AUTO', 0.4);
  assert.deepEqual(computeTiledLayout(6, 'BSP_SPLIT', 0.6), first);
  assert.notEqual(first, second);
  assert.equal(JSON.parse(JSON.stringify(first)).windowCount, 6);
});

test('computeTiledLayout returns an empty layout for non-positive or invalid window counts', () => {
  for (const bad of [0, -1, -12, NaN, 'nope', null, undefined]) {
    const layout = computeTiledLayout(bad, 'MASTER_STACK', 0.55);
    assert.equal(layout.windowCount, 0, `windowCount for ${String(bad)}`);
    assert.deepEqual(layout.rects, []);
    assert.equal(layout.masterIndex, -1);
    assert.equal(layout.coverage, 0);
    assert.equal(layout.overlapCount, 0);
  }
});

test('computeTiledLayout clamps window counts above the maximum and truncates fractions', () => {
  const over = computeTiledLayout(99, 'GRID_AUTO', 0.55);
  assert.equal(over.windowCount, MAX_TILING_WINDOWS);
  assert.equal(over.rects.length, MAX_TILING_WINDOWS);
  approx(over.coverage, 1, 1e-6);
  const fractional = computeTiledLayout(3.9, 'MASTER_STACK', 0.55);
  assert.equal(fractional.windowCount, 3);
  assert.equal(fractional.rects.length, 3);
});

test('computeTiledLayout falls back to MASTER_STACK for unknown algorithms', () => {
  const unknown = computeTiledLayout(4, 'NOT_A_REAL_ALGO', 0.55);
  const master = computeTiledLayout(4, 'MASTER_STACK', 0.55);
  assert.equal(unknown.algorithm, 'MASTER_STACK');
  assert.equal(unknown.algorithmLabel, 'Master Stack');
  assert.deepEqual(unknown.rects, master.rects);
  assert.equal(computeTiledLayout(4, 'bsp split', 0.55).algorithm, 'BSP_SPLIT');
  assert.equal(computeTiledLayout(4, 'panoramic columns', 0.55).algorithm, 'PANORAMIC_COLUMNS');
});

test('MASTER_STACK gives the master pane masterRatio width and stacks the rest', () => {
  const layout = computeTiledLayout(4, 'MASTER_STACK', 0.55);
  const [master, ...stack] = layout.rects;
  assert.equal(master.index, 0);
  assert.equal(master.isMaster, true);
  assert.equal(master.x, 0);
  assert.equal(master.y, 0);
  approx(master.w, 0.55, 1e-9);
  approx(master.h, 1, 1e-9);
  assert.equal(stack.length, 3);
  stack.forEach((rect, i) => {
    assert.equal(rect.isMaster, false);
    approx(rect.x, 0.55, 1e-9);
    approx(rect.y, i / 3, 1e-9);
    approx(rect.w, 0.45, 1e-9);
    approx(rect.h, 1 / 3, 1e-9);
  });
  const single = computeTiledLayout(1, 'MASTER_STACK', 0.55);
  assert.deepEqual(single.rects.map((r) => [r.x, r.y, r.w, r.h]), [[0, 0, 1, 1]]);
});

test('MASTER_STACK master ratio resizes master and side panes monotonically', () => {
  const narrow = computeTiledLayout(4, 'MASTER_STACK', 0.35);
  const wide = computeTiledLayout(4, 'MASTER_STACK', 0.75);
  approx(narrow.rects[0].w, 0.35, 1e-9);
  approx(wide.rects[0].w, 0.75, 1e-9);
  assert.ok(wide.rects[0].w > narrow.rects[0].w);
  assert.ok(wide.rects[1].w < narrow.rects[1].w);
  assert.ok(wide.rects[0].area > narrow.rects[0].area);
  const clampedHigh = computeTiledLayout(3, 'MASTER_STACK', 5);
  approx(clampedHigh.rects[0].w, MAX_MASTER_RATIO, 1e-9);
  const clampedLow = computeTiledLayout(3, 'MASTER_STACK', -2);
  approx(clampedLow.rects[0].w, MIN_MASTER_RATIO, 1e-9);
});

test('BSP_SPLIT performs a master-ratio first cut then recursive halves', () => {
  const two = computeTiledLayout(2, 'BSP_SPLIT', 0.55);
  approx(two.rects[0].w, 0.55, 1e-9);
  approx(two.rects[0].h, 1, 1e-9);
  approx(two.rects[1].w, 0.45, 1e-9);
  approx(two.rects[1].h, 1, 1e-9);

  const three = computeTiledLayout(3, 'BSP_SPLIT', 0.55);
  assert.deepEqual(
    three.rects.map((r) => [+r.x.toFixed(4), +r.y.toFixed(4), +r.w.toFixed(4), +r.h.toFixed(4)]),
    [[0, 0, 0.55, 0.5], [0, 0.5, 0.55, 0.5], [0.55, 0, 0.45, 1]],
  );

  const four = computeTiledLayout(4, 'BSP_SPLIT', 0.55);
  assert.deepEqual(
    four.rects.map((r) => [+r.x.toFixed(4), +r.y.toFixed(4), +r.w.toFixed(4), +r.h.toFixed(4)]),
    [[0, 0, 0.275, 0.5], [0.275, 0, 0.275, 0.5], [0, 0.5, 0.55, 0.5], [0.55, 0, 0.45, 1]],
  );
  assert.equal(four.rects[0].isMaster, true);
  assert.equal(four.masterIndex, 0);
});

test('PANORAMIC_COLUMNS builds full-height columns with a widened centre master', () => {
  const layout = computeTiledLayout(5, 'PANORAMIC_COLUMNS', 0.55);
  assert.equal(layout.masterIndex, 2);
  assert.ok(layout.rects.every((r) => r.y === 0 && r.h === 1));
  assert.deepEqual(
    layout.rects.map((r) => +r.w.toFixed(4)),
    [0.1125, 0.1125, 0.55, 0.1125, 0.1125],
  );
  assert.equal(layout.rects[2].isMaster, true);
  const three = computeTiledLayout(3, 'PANORAMIC_COLUMNS', 0.6);
  assert.equal(three.masterIndex, 1);
  assert.deepEqual(three.rects.map((r) => +r.w.toFixed(4)), [0.2, 0.6, 0.2]);
  const four = computeTiledLayout(4, 'PANORAMIC_COLUMNS', 0.55);
  assert.equal(four.masterIndex, 1);
  assert.equal(four.rects[1].w, Math.max(...four.rects.map((r) => r.w)));
});

test('GRID_AUTO builds a ceil(sqrt(n)) grid with a stretched trailing row', () => {
  const three = computeTiledLayout(3, 'GRID_AUTO', 0.55);
  assert.deepEqual(
    three.rects.map((r) => [+r.x.toFixed(4), +r.y.toFixed(4), +r.w.toFixed(4), +r.h.toFixed(4)]),
    [[0, 0, 0.55, 0.5], [0.55, 0, 0.45, 0.5], [0, 0.5, 1, 0.5]],
  );
  const four = computeTiledLayout(4, 'GRID_AUTO', 0.55);
  assert.deepEqual(
    four.rects.map((r) => [+r.x.toFixed(4), +r.y.toFixed(4), +r.w.toFixed(4), +r.h.toFixed(4)]),
    [[0, 0, 0.55, 0.5], [0.55, 0, 0.45, 0.5], [0, 0.5, 0.55, 0.5], [0.55, 0.5, 0.45, 0.5]],
  );
  const five = computeTiledLayout(5, 'GRID_AUTO', 0.55);
  assert.equal(five.rects.length, 5);
  assert.deepEqual(
    five.rects.map((r) => [+r.x.toFixed(4), +r.y.toFixed(4), +r.w.toFixed(4)]),
    [[0, 0, 0.55], [0.55, 0, 0.225], [0.775, 0, 0.225], [0, 0.5, 0.55], [0.55, 0.5, 0.45]],
  );
  const seven = computeTiledLayout(7, 'GRID_AUTO', 0.5);
  assert.equal(seven.rects.length, 7);
  for (const rect of seven.rects) {
    approx(rect.h, 1 / 3, 1e-9, '7 panes use 3 rows, not 2');
  }
  assert.equal(seven.overlapCount, 0);
  approx(seven.coverage, 1, 1e-6);
});

test('tile poses stay inside Aura ergonomic arc and map center position to azimuth/elevation', () => {
  for (const algorithm of TILING_ALGORITHM_IDS) {
    const layout = computeTiledLayout(6, algorithm, 0.55);
    for (const rect of layout.rects) {
      assert.ok(Math.abs(rect.azimuthDeg) <= ERGONOMIC_AZIMUTH_LIMIT_DEG);
      assert.ok(Math.abs(rect.elevationDeg) <= ERGONOMIC_ELEVATION_LIMIT_DEG);
      assert.ok(Math.abs(rect.azimuthDeg) <= TILE_AZIMUTH_SPAN_DEG / 2 + 1e-9);
      assert.ok(Math.abs(rect.elevationDeg) <= TILE_ELEVATION_SPAN_DEG / 2 + 1e-9);
      approx(rect.azimuthDeg, (rect.x + rect.w / 2 - 0.5) * TILE_AZIMUTH_SPAN_DEG, 0.01);
      approx(rect.elevationDeg, (0.5 - (rect.y + rect.h / 2)) * TILE_ELEVATION_SPAN_DEG, 0.01);
      approx(rect.yawDeg, -rect.azimuthDeg, 0.01);
      approx(rect.cylinder.azimuthDeg, rect.azimuthDeg, 0.01);
      approx(rect.cylinder.elevationDeg, rect.elevationDeg, 0.01);
      approx(rect.cylinder.radiusM, rect.radiusM, 0.001);
      assert.ok(rect.arcDeg > 0);
      assert.ok(rect.radiusM >= 1.2 && rect.radiusM <= ERGONOMIC_VIEW_DISTANCE_M);
      assert.ok(rect.centerX >= 0 && rect.centerX <= 1);
      assert.ok(rect.centerY >= 0 && rect.centerY <= 1);
    }
    const sorted = [...layout.rects].sort((a, b) => a.centerX - b.centerX);
    for (let i = 1; i < sorted.length; i += 1) {
      assert.ok(sorted[i].azimuthDeg >= sorted[i - 1].azimuthDeg - 1e-9, `${algorithm} azimuth grows left→right`);
    }
    const top = layout.rects.reduce((a, b) => (a.centerY <= b.centerY ? a : b));
    const bottom = layout.rects.reduce((a, b) => (a.centerY >= b.centerY ? a : b));
    assert.ok(top.elevationDeg >= bottom.elevationDeg);
  }
});

test('tile cylinder arcs scale with pane width and wider panes sit closer', () => {
  const layout = computeTiledLayout(4, 'MASTER_STACK', 0.55);
  const master = layout.rects[0];
  const side = layout.rects[1];
  assert.ok(master.w > side.w);
  assert.ok(master.arcDeg > side.arcDeg);
  assert.ok(master.radiusM < side.radiusM);
  approx(side.arcDeg / master.arcDeg, side.w / master.w, 0.02);
  const single = computeTiledLayout(1, 'GRID_AUTO', 0.55);
  assert.ok(single.rects[0].arcDeg > 60);
});

test('rectsOverlap treats shared edges as non-overlapping', () => {
  const a = { x: 0, y: 0, w: 0.5, h: 1 };
  const b = { x: 0.5, y: 0, w: 0.5, h: 1 };
  assert.equal(rectsOverlap(a, b), false);
  assert.equal(rectsOverlap(a, { ...a }), true);
  assert.equal(rectsOverlap(a, { x: 0.6, y: 0, w: 0.4, h: 1 }), false);
  assert.equal(rectsOverlap(a, { x: 0.49, y: 0.5, w: 0.5, h: 0.5 }), true);
  assert.equal(rectsOverlap(a, null), false);
  assert.equal(rectsOverlap(undefined, b), false);
});

test('the four algorithms produce distinct layouts for five windows', () => {
  const layouts = TILING_ALGORITHM_IDS.map((id) => computeTiledLayout(5, id, 0.55));
  const signatures = layouts.map((layout) => JSON.stringify(layout.rects.map((r) => [
    +r.x.toFixed(4), +r.y.toFixed(4), +r.w.toFixed(4), +r.h.toFixed(4),
  ])));
  assert.equal(new Set(signatures).size, 4);
  for (const layout of layouts) {
    approx(layout.coverage, 1, 1e-6);
    assert.equal(layout.overlapCount, 0);
    assert.equal(layout.rects.length, 5);
  }
});

// ---------------------------------------------------------------------------
// 5. routeCursorAcrossMonitors — seamless edge teleport + Y-ratio normalization
// ---------------------------------------------------------------------------

const CURSOR_MONITORS = [
  { id: 'left', pixelWidth: 3840, pixelHeight: 2160 },
  { id: 'center', pixelWidth: 3840, pixelHeight: 2160 },
  { id: 'right', pixelWidth: 2560, pixelHeight: 1440 },
];

test('cursor inside a monitor stays put with no crossing', () => {
  const result = routeCursorAcrossMonitors(CURSOR_MONITORS, 1, 0.4, 0.6);
  assert.equal(result.activeIndex, 1);
  assert.equal(result.previousIndex, 1);
  assert.equal(result.crossed, false);
  assert.equal(result.direction, 'none');
  assert.equal(result.edge, null);
  assert.equal(result.hops, 0);
  assert.equal(result.wrapped, false);
  assert.equal(result.xNorm, 0.4);
  assert.equal(result.yNorm, 0.6);
  assert.equal(result.monitorId, 'center');
  assert.equal(result.fromMonitorId, 'center');
  assert.equal(result.targetPixelX, Math.round(0.4 * 3840));
  assert.equal(result.targetPixelY, Math.round(0.6 * 2160));
  assert.equal(routeCursorAcrossMonitors(CURSOR_MONITORS, 3, 0.001, 0.999).crossed, false);
  assert.equal(routeCursorAcrossMonitors(CURSOR_MONITORS, 3, 0.999, 0.001).crossed, false);
});

test('crossing the right edge teleports to the next monitor left edge', () => {
  const result = routeCursorAcrossMonitors(CURSOR_MONITORS, 0, 1, 0.5);
  assert.equal(result.activeIndex, 1);
  assert.equal(result.previousIndex, 0);
  assert.equal(result.crossed, true);
  assert.equal(result.direction, 'right');
  assert.equal(result.edge, 'right');
  assert.equal(result.hops, 1);
  assert.equal(result.wrapped, false);
  assert.equal(result.xNorm, 0);
  assert.equal(result.yNorm, 0.5);
  assert.equal(result.monitorId, 'center');
  assert.equal(result.fromMonitorId, 'left');
  assert.equal(result.sourcePixelX, 3840);
  assert.equal(result.targetPixelX, 0);
  assert.equal(result.sourcePixelY, 1080);
  assert.equal(result.targetPixelY, 1080);
});

test('crossing the left edge teleports to the previous monitor right edge', () => {
  const result = routeCursorAcrossMonitors(CURSOR_MONITORS, 1, 0, 0.5);
  assert.equal(result.activeIndex, 0);
  assert.equal(result.previousIndex, 1);
  assert.equal(result.crossed, true);
  assert.equal(result.direction, 'left');
  assert.equal(result.edge, 'left');
  assert.equal(result.hops, 1);
  assert.equal(result.wrapped, false);
  assert.equal(result.xNorm, 1);
  assert.equal(result.monitorId, 'left');
  assert.equal(result.targetPixelX, 3840);
  assert.equal(result.targetPixelHeight, 2160);
});

test('cursor routing wraps cyclically at both ends of the monitor strip', () => {
  const rightWrap = routeCursorAcrossMonitors(CURSOR_MONITORS, 2, 1, 0.25);
  assert.equal(rightWrap.activeIndex, 0);
  assert.equal(rightWrap.previousIndex, 2);
  assert.equal(rightWrap.crossed, true);
  assert.equal(rightWrap.direction, 'right');
  assert.equal(rightWrap.wrapped, true);
  assert.equal(rightWrap.xNorm, 0);
  assert.equal(rightWrap.fromMonitorId, 'right');
  assert.equal(rightWrap.monitorId, 'left');
  assert.equal(rightWrap.sourcePixelY, 360);
  assert.equal(rightWrap.targetPixelY, 540);
  assert.equal(rightWrap.targetPixelHeight, 2160);

  const leftWrap = routeCursorAcrossMonitors(CURSOR_MONITORS, 0, 0, 0.25);
  assert.equal(leftWrap.activeIndex, 2);
  assert.equal(leftWrap.previousIndex, 0);
  assert.equal(leftWrap.crossed, true);
  assert.equal(leftWrap.direction, 'left');
  assert.equal(leftWrap.wrapped, true);
  assert.equal(leftWrap.xNorm, 1);
  assert.equal(leftWrap.monitorId, 'right');
  assert.equal(leftWrap.targetPixelX, 2560);
  assert.equal(leftWrap.targetPixelHeight, 1440);
});

test('Y-ratio is preserved verbatim while pixel rows normalize per panel height', () => {
  const result = routeCursorAcrossMonitors(CURSOR_MONITORS, 1, 1, 0.25);
  assert.equal(result.activeIndex, 2);
  assert.equal(result.yNorm, 0.25);
  assert.equal(result.yRatio, 0.25);
  assert.equal(result.sourcePixelY, Math.round(0.25 * 2160));
  assert.equal(result.targetPixelY, Math.round(0.25 * 1440));
  assert.equal(result.targetPixelHeight, 1440);
  assert.equal(result.sourcePixelHeight, 2160);
  approx(result.targetPixelY / result.targetPixelHeight, 0.25, 0.001);
  const back = routeCursorAcrossMonitors(CURSOR_MONITORS, 2, 0, 0.25);
  assert.equal(back.activeIndex, 1);
  assert.equal(back.yNorm, 0.25);
  assert.equal(back.targetPixelY, 540);
  assert.equal(back.targetPixelHeight, 2160);
});

test('overshooting the right edge carries residual X across one or more monitors', () => {
  const one = routeCursorAcrossMonitors(CURSOR_MONITORS, 0, 1.25, 0.5);
  assert.equal(one.activeIndex, 1);
  assert.equal(one.hops, 1);
  assert.equal(one.wrapped, false);
  assert.equal(one.xNorm, 0.25);
  assert.equal(one.crossed, true);

  const two = routeCursorAcrossMonitors(CURSOR_MONITORS, 0, 2.25, 0.5);
  assert.equal(two.activeIndex, 2);
  assert.equal(two.hops, 2);
  assert.equal(two.wrapped, false);
  assert.equal(two.xNorm, 0.25);

  const wrapped = routeCursorAcrossMonitors(CURSOR_MONITORS, 0, 3.25, 0.5);
  assert.equal(wrapped.activeIndex, 0);
  assert.equal(wrapped.hops, 3);
  assert.equal(wrapped.wrapped, true);
  assert.equal(wrapped.xNorm, 0.25);
});

test('overshooting the left edge carries residual X backwards (and wraps)', () => {
  const one = routeCursorAcrossMonitors(CURSOR_MONITORS, 2, -0.25, 0.5);
  assert.equal(one.activeIndex, 1);
  assert.equal(one.hops, 1);
  assert.equal(one.wrapped, false);
  assert.equal(one.xNorm, 0.75);
  assert.equal(one.direction, 'left');

  const wrap = routeCursorAcrossMonitors(CURSOR_MONITORS, 0, -0.25, 0.5);
  assert.equal(wrap.activeIndex, 2);
  assert.equal(wrap.hops, 1);
  assert.equal(wrap.wrapped, true);
  assert.equal(wrap.xNorm, 0.75);

  const multi = routeCursorAcrossMonitors(CURSOR_MONITORS, 2, -1.75, 0.5);
  assert.equal(multi.activeIndex, 0);
  assert.equal(multi.hops, 2);
  assert.equal(multi.wrapped, false);
  assert.equal(multi.xNorm, 0.25);
});

test('cursor routing wraps multiple laps when overshoot exceeds the strip width', () => {
  const result = routeCursorAcrossMonitors(CURSOR_MONITORS, 1, 6.3, 0.4);
  assert.equal(result.hops, 6);
  assert.equal(result.wrapped, true);
  assert.equal(result.activeIndex, 1);
  approx(result.xNorm, 0.3, 1e-9);
  assert.equal(result.yNorm, 0.4);
});

test('cursor routing clamps Y and falls back to centre for non-finite coordinates', () => {
  const low = routeCursorAcrossMonitors(CURSOR_MONITORS, 0, 1, -2);
  assert.equal(low.yNorm, 0);
  assert.equal(low.targetPixelY, 0);
  const high = routeCursorAcrossMonitors(CURSOR_MONITORS, 0, 1, 9);
  assert.equal(high.yNorm, 1);
  assert.equal(high.targetPixelY, 2160);
  const fallback = routeCursorAcrossMonitors(CURSOR_MONITORS, 1, NaN, undefined);
  assert.equal(fallback.crossed, false);
  assert.equal(fallback.xNorm, 0.5);
  assert.equal(fallback.yNorm, 0.5);
});

test('cursor routing normalizes out-of-range or negative activeIndex values', () => {
  const negative = routeCursorAcrossMonitors(CURSOR_MONITORS, -1, 0.5, 0.5);
  assert.equal(negative.activeIndex, 2);
  assert.equal(negative.monitorId, 'right');
  const overflow = routeCursorAcrossMonitors(CURSOR_MONITORS, 7, 0.5, 0.5);
  assert.equal(overflow.activeIndex, 1);
  assert.equal(overflow.monitorId, 'center');
  const hop = routeCursorAcrossMonitors(CURSOR_MONITORS, -1, 1, 0.5);
  assert.equal(hop.activeIndex, 0);
  assert.equal(hop.wrapped, true);
});

test('cursor routing returns null for missing monitors and supports resolution-array panels', () => {
  assert.equal(routeCursorAcrossMonitors([], 0, 0.5, 0.5), null);
  assert.equal(routeCursorAcrossMonitors(null, 0, 0.5, 0.5), null);
  assert.equal(routeCursorAcrossMonitors(undefined, 0, 0.5, 0.5), null);
  const legacy = [
    { resolution: [3840, 2160] },
    { resolution: [1920, 1080] },
  ];
  const result = routeCursorAcrossMonitors(legacy, 0, 1, 0.5);
  assert.equal(result.activeIndex, 1);
  assert.equal(result.targetPixelHeight, 1080);
  assert.equal(result.targetPixelY, 540);
  assert.equal(result.monitorId, null);
  assert.equal(result.targetPixelX, 0);
});

// ---------------------------------------------------------------------------
// 6. allocateMonitorBitrates — 60% gaze pipe, 120 Hz, crisp static-text panels
// ---------------------------------------------------------------------------

test('penta desk allocates 60% (72 Mbps @120 Hz) to the gazed monitor and 12 Mbps @60 Hz to each peripheral', () => {
  const result = allocateMonitorBitrates(PENTA, 2, 120);
  assert.equal(result.totalMbps, 120);
  assert.equal(result.focusedIndex, 2);
  assert.equal(result.focusedMbps, 72);
  assert.equal(result.peripheralMbps, 48);
  assert.equal(result.totalAssigned, 120);
  assert.equal(result.focusedShare, 0.6);
  assert.equal(result.allocations.length, 5);
  const focused = result.allocations[2];
  assert.equal(focused.focused, true);
  assert.equal(focused.id, 'penta-center');
  assert.equal(focused.targetMbps, 72);
  assert.equal(focused.refreshHz, 120);
  assert.equal(focused.mode, 'gaze-focus');
  assert.equal(focused.lowLatency, true);
  assert.equal(focused.crispText, true);
  assert.equal(focused.chroma, '4:4:4');
  assert.equal(focused.codec, 'AV1 10-bit 4:4:4');
  assert.equal(focused.textProfile, 'motion + text');
  assert.equal(focused.staticTextRate, null);
  assert.equal(focused.share, 0.6);
  assert.equal(focused.percentOfTotal, 60);
  assert.equal(focused.ppd, PENTA[2].ppd);
  for (const allocation of result.allocations.filter((a) => !a.focused)) {
    assert.equal(allocation.targetMbps, 12);
    assert.equal(allocation.refreshHz, 60);
    assert.equal(allocation.mode, 'static-text');
    assert.equal(allocation.lowLatency, false);
    assert.equal(allocation.crispText, true);
    assert.equal(allocation.chroma, '4:4:4');
    assert.equal(allocation.codec, 'AV1 10-bit RGB');
    assert.equal(allocation.textProfile, 'crisp static text · 1:1 pixels');
    assert.equal(allocation.sharpen, 0.15);
    assert.equal(allocation.staticTextRate, '60 Hz');
    assert.equal(allocation.share, 0.1);
    assert.equal(allocation.percentOfTotal, 10);
  }
  const sum = result.allocations.reduce((acc, a) => acc + a.targetMbps, 0);
  approx(sum, 120, 1e-9);
});

test('60/40 split and total conservation hold for 2..8 monitors', () => {
  for (let n = 2; n <= 8; n += 1) {
    const monitors = syntheticMonitors(n);
    const result = allocateMonitorBitrates(monitors, n - 1, 120);
    assert.equal(result.allocations.length, n);
    assert.equal(result.allocations.filter((a) => a.focused).length, 1);
    assert.equal(result.allocations[n - 1].focused, true);
    approx(result.focusedMbps, 72, 0.05, `n=${n} focused Mbps`);
    approx(result.peripheralMbps, 48, 0.05, `n=${n} peripheral Mbps`);
    approx(result.totalAssigned, 120, 1e-9, `n=${n} total assigned`);
    for (const allocation of result.allocations.filter((a) => !a.focused)) {
      approx(allocation.targetMbps, 48 / (n - 1), 0.01, `n=${n} peripheral share`);
    }
    const shareSum = result.allocations.reduce((acc, a) => acc + a.share, 0);
    approx(shareSum, 1, 0.001, `n=${n} shares sum to 1`);
  }
});

test('a single monitor receives the whole 120 Mbps pipe at 120 Hz', () => {
  const result = allocateMonitorBitrates(syntheticMonitors(1), 0, 120);
  assert.equal(result.allocations.length, 1);
  assert.equal(result.focusedIndex, 0);
  assert.equal(result.focusedMbps, 120);
  assert.equal(result.peripheralMbps, 0);
  assert.equal(result.focusedShare, 1);
  assert.equal(result.peripheralShare, 0);
  const [allocation] = result.allocations;
  assert.equal(allocation.share, 1);
  assert.equal(allocation.targetMbps, 120);
  assert.equal(allocation.refreshHz, 120);
  assert.equal(allocation.mode, 'gaze-focus');
  assert.equal(allocation.percentOfTotal, 100);
});

test('peripheral panels drop to 30 Hz static-text when their slice falls below 8 Mbps', () => {
  const result = allocateMonitorBitrates(PENTA, 2, 20);
  assert.equal(result.focusedMbps, 12);
  assert.equal(result.peripheralMbps, 8);
  for (const allocation of result.allocations.filter((a) => !a.focused)) {
    assert.equal(allocation.targetMbps, 2);
    assert.equal(allocation.refreshHz, 30);
    assert.equal(allocation.mode, 'static-text-low');
    assert.equal(allocation.bandwidthTier, 'text-lite');
    assert.equal(allocation.crispText, true);
    assert.equal(allocation.chroma, '4:4:4');
    assert.equal(allocation.staticTextRate, '30 Hz');
  }
  assert.equal(result.allocations[2].refreshHz, 120);
});

test('8 monitors at 120 Mbps shift peripherals to 30 Hz text-lite while the focus holds 120 Hz', () => {
  const result = allocateMonitorBitrates(syntheticMonitors(8), 0, 120);
  assert.equal(result.allocations[0].refreshHz, 120);
  assert.equal(result.allocations[0].targetMbps, 71.98);
  for (const allocation of result.allocations.slice(1)) {
    approx(allocation.targetMbps, 48 / 7, 0.01);
    assert.equal(allocation.refreshHz, 30);
    assert.equal(allocation.mode, 'static-text-low');
  }
  assert.equal(result.totalAssigned, 120);
});

test('8 Mbps peripheral boundary yields 60 Hz at 80 Mbps and 30 Hz below it', () => {
  const atThreshold = allocateMonitorBitrates(PENTA, 2, 80);
  assert.equal(atThreshold.focusedMbps, 48);
  assert.ok(atThreshold.allocations.filter((a) => !a.focused).every((a) => a.targetMbps === 8 && a.refreshHz === PERIPHERAL_REFRESH_HZ && a.mode === 'static-text'));
  const below = allocateMonitorBitrates(PENTA, 2, 79.9);
  assert.ok(below.allocations.filter((a) => !a.focused).every((a) => a.targetMbps < PERIPHERAL_TEXT_MIN_MBPS && a.refreshHz === PERIPHERAL_LOW_POWER_HZ && a.mode === 'static-text-low'));
});

test('totalMbps is normalized: defaults to 120, clamps to [20, 400] and scales linearly', () => {
  assert.equal(normalizeTotalMbps(undefined), 120);
  assert.equal(normalizeTotalMbps('nope'), 120);
  assert.equal(normalizeTotalMbps(5), MIN_TOTAL_MBPS);
  assert.equal(normalizeTotalMbps(9999), MAX_TOTAL_MBPS);
  assert.equal(normalizeTotalMbps(240), 240);
  const fallback = allocateMonitorBitrates(PENTA, 2);
  assert.equal(fallback.totalMbps, DEFAULT_TOTAL_MBPS);
  assert.equal(fallback.focusedMbps, 72);
  const double = allocateMonitorBitrates(PENTA, 2, 240);
  assert.equal(double.focusedMbps, 144);
  assert.equal(double.peripheralMbps, 96);
  assert.ok(double.allocations.filter((a) => !a.focused).every((a) => a.targetMbps === 24 && a.refreshHz === 60));
  const tiny = allocateMonitorBitrates(PENTA, 2, 1);
  assert.equal(tiny.totalMbps, 20);
  assert.equal(tiny.focusedMbps, 12);
  const huge = allocateMonitorBitrates(PENTA, 2, 5000);
  assert.equal(huge.totalMbps, 400);
  assert.equal(huge.focusedMbps, 240);
});

test('focusedIndex normalizes out-of-range values and invalid input falls back to monitor 0', () => {
  const over = allocateMonitorBitrates(PENTA, 12, 120);
  assert.equal(over.focusedIndex, 2);
  assert.equal(over.allocations[2].focused, true);
  const negative = allocateMonitorBitrates(PENTA, -1, 120);
  assert.equal(negative.focusedIndex, 4);
  assert.equal(negative.allocations[4].focused, true);
  assert.equal(negative.allocations[4].targetMbps, 72);
  const bogus = allocateMonitorBitrates(PENTA, 'abc', 120);
  assert.equal(bogus.focusedIndex, 0);
  assert.equal(bogus.allocations.filter((a) => a.focused).length, 1);
});

test('empty monitor list yields an empty allocation result', () => {
  const result = allocateMonitorBitrates([], 0, 120);
  assert.deepEqual(result.allocations, []);
  assert.equal(result.focusedIndex, -1);
  assert.equal(result.focusedMbps, 0);
  assert.equal(result.peripheralMbps, 0);
  assert.equal(result.totalAssigned, 0);
  assert.equal(result.totalMbps, 120);
  assert.deepEqual(allocateMonitorBitrates(null, 0).allocations, []);
});

test('switching focus moves the 60% pipe and 120 Hz clock to the new monitor', () => {
  const before = allocateMonitorBitrates(PENTA, 2, 120);
  const after = allocateMonitorBitrates(PENTA, 0, 120);
  assert.equal(before.allocations[2].targetMbps, 72);
  assert.equal(before.allocations[0].targetMbps, 12);
  assert.equal(after.allocations[0].targetMbps, 72);
  assert.equal(after.allocations[2].targetMbps, 12);
  assert.equal(after.allocations[0].refreshHz, 120);
  assert.equal(after.allocations[2].refreshHz, 60);
  assert.equal(after.allocations[0].mode, 'gaze-focus');
  assert.equal(after.allocations[2].mode, 'static-text');
  assert.equal(after.allocations[2].ppd, PENTA[2].ppd);
});

test('fractional bandwidth budgets still sum exactly to totalMbps', () => {
  const result = allocateMonitorBitrates(syntheticMonitors(6), 3, 100.01);
  assert.equal(result.totalMbps, 100.01);
  const sum = result.allocations.reduce((acc, a) => acc + a.targetMbps, 0);
  approx(sum, 100.01, 1e-9);
  assert.equal(result.totalAssigned, 100.01);
  assert.ok(result.allocations.every((a) => a.targetMbps > 0));
});

test('focused refresh caps at the panel max and allocations are JSON-serializable', () => {
  const slow = [{ id: 'slow', pixelWidth: 1920, pixelHeight: 1080, maxRefreshHz: 60, widthIn: 24, ppd: 80 }];
  const result = allocateMonitorBitrates(slow, 0, 120);
  assert.equal(result.allocations[0].panelMaxHz, 60);
  assert.equal(result.allocations[0].refreshHz, 60);
  assert.equal(result.allocations[0].mode, 'gaze-focus');
  const roundtrip = JSON.parse(JSON.stringify(result));
  assert.deepEqual(roundtrip, result);
});

// ---------------------------------------------------------------------------
// 7. Desk state, snapshots & rendering helpers
// ---------------------------------------------------------------------------

test('createDeskState defaults to the 5-monitor penta bridge with 4 tiled panes', () => {
  const state = createDeskState();
  assert.equal(state.presetId, 'PENTA_COMMAND_BRIDGE');
  assert.equal(state.algorithm, 'MASTER_STACK');
  assert.equal(state.masterRatio, 0.55);
  assert.equal(state.hostOs, 'macos');
  assert.equal(state.windowCount, 4);
  assert.equal(state.focusedIndex, 2);
  assert.equal(state.monocle, false);
  assert.equal(state.totalMbps, 120);
  assert.equal(state.monitors.length, 5);
  assert.notEqual(state.monitors[0], PENTA[0], 'state clones preset monitors');
  assert.deepEqual(state.monitors[0], PENTA[0]);
});

test('createDeskState normalizes options and clamps out-of-range values', () => {
  const state = createDeskState({
    presetId: 'dual',
    algorithm: 'grid auto',
    masterRatio: 0.9,
    hostOs: 'Linux',
    windowCount: 99,
    focusedIndex: -1,
    monocle: 1,
    totalMbps: 5000,
  });
  assert.equal(state.presetId, 'DUAL_4K_STUDIO');
  assert.equal(state.algorithm, 'GRID_AUTO');
  assert.equal(state.masterRatio, 0.75);
  assert.equal(state.hostOs, 'linux');
  assert.equal(state.windowCount, MAX_TILING_WINDOWS);
  assert.equal(state.focusedIndex, 1);
  assert.equal(state.monocle, true);
  assert.equal(state.totalMbps, MAX_TOTAL_MBPS);
  const garbage = createDeskState({ presetId: 'nope', algorithm: 'nope', hostOs: 'nope', masterRatio: 'abc', windowCount: 'abc', focusedIndex: 'abc', totalMbps: 'abc' });
  assert.equal(garbage.presetId, DEFAULT_PRESET_ID);
  assert.equal(garbage.algorithm, DEFAULT_ALGORITHM_ID);
  assert.equal(garbage.hostOs, DEFAULT_HOST_OS_ID);
  assert.equal(garbage.masterRatio, DEFAULT_MASTER_RATIO);
  assert.equal(garbage.windowCount, DEFAULT_WINDOW_COUNT);
  assert.equal(garbage.focusedIndex, 2);
  assert.equal(garbage.totalMbps, DEFAULT_TOTAL_MBPS);
  assert.equal(createDeskState(null).presetId, DEFAULT_PRESET_ID);
});

test('buildDeskSnapshot derives placements, layout, bandwidth, arc and seam data', () => {
  const snapshot = buildDeskSnapshot(createDeskState());
  assert.equal(snapshot.presetId, 'PENTA_COMMAND_BRIDGE');
  assert.equal(snapshot.presetLabel, 'Penta Command Bridge');
  assert.equal(snapshot.algorithm, 'MASTER_STACK');
  assert.equal(snapshot.hostOs, 'macos');
  assert.equal(snapshot.hostOsLabel, 'macOS');
  assert.equal(snapshot.monitorCount, 5);
  assert.equal(snapshot.monitors.length, 5);
  assert.equal(snapshot.focusedIndex, 2);
  assert.equal(snapshot.focusedMonitor.id, 'penta-center');
  assert.equal(snapshot.layout.rects.length, 4);
  assert.equal(snapshot.allocations.length, 5);
  assert.equal(snapshot.bandwidth.focusedMbps, 72);
  assert.equal(snapshot.bandwidth.peripheralMbps, 48);
  assert.equal(snapshot.bandwidth.peripheralEachMbps, 12);
  assert.equal(snapshot.bandwidth.focusedRefreshHz, 120);
  assert.equal(snapshot.bandwidth.focusedPpd, PENTA[2].ppd);
  assert.equal(snapshot.bandwidth.focusedId, 'penta-center');
  assert.equal(snapshot.arc.curvedCount, 5);
  assert.equal(snapshot.arc.azimuthSpanDeg, 90);
  assert.equal(snapshot.arc.elevationSpanDeg, 4);
  assert.equal(snapshot.arc.sweepLimitDeg, ERGONOMIC_ARC_SWEEP_DEG);
  assert.equal(snapshot.canAddMonitor, true);
  assert.equal(snapshot.seam.fromMonitorId, 'penta-center');
  assert.equal(snapshot.seam.monitorId, 'penta-mid-right');
  assert.equal(snapshot.seam.yRatio, 0.34);
  for (const monitor of snapshot.monitors) {
    assert.ok(monitor.cylinder && typeof monitor.cylinder === 'object');
    assert.ok(monitor.allocation && typeof monitor.allocation.targetMbps === 'number');
    assert.equal(monitor.bitrateMbps, monitor.allocation.targetMbps);
    assert.equal(monitor.streamHz, monitor.allocation.refreshHz);
    assert.ok(monitor.cardFlex > 0);
    assert.equal(typeof monitor.focused, 'boolean');
  }
  assert.equal(snapshot.monitors[2].focused, true);
  assert.equal(snapshot.monitors.filter((m) => m.focused).length, 1);
  assert.equal(snapshot.allocations[2].focused, true);
  assert.deepEqual(JSON.parse(JSON.stringify(snapshot)), snapshot);
});

test('dual desk snapshot reports flat panels, 36° span and the right monitor focused', () => {
  const snapshot = buildDeskSnapshot(createDeskState({ presetId: 'DUAL_4K_STUDIO' }));
  assert.equal(snapshot.monitorCount, 2);
  assert.equal(snapshot.focusedIndex, 1);
  assert.equal(snapshot.focusedMonitor.id, 'dual-right');
  assert.equal(snapshot.arc.curvedCount, 0);
  assert.equal(snapshot.arc.azimuthSpanDeg, 36);
  assert.equal(snapshot.arc.elevationSpanDeg, 2);
  assert.equal(snapshot.monitors[0].curvature, 'flat');
  assert.equal(snapshot.allocations[0].targetMbps, 48);
  assert.equal(snapshot.allocations[1].targetMbps, 72);
  assert.equal(snapshot.allocations[1].refreshHz, 120);
  assert.equal(snapshot.seam.fromMonitorId, 'dual-right');
  assert.equal(snapshot.seam.monitorId, 'dual-left');
  assert.equal(snapshot.seam.wrapped, true);
});

test('formatting helpers render Mbps, PPD and share percentages', () => {
  assert.equal(formatMbps(72), '72.0 Mbps');
  assert.equal(formatMbps(12.34), '12.3 Mbps');
  assert.equal(formatMbps(undefined), '0.0 Mbps');
  assert.equal(formatPpd(102.4), '102 PPD');
  assert.equal(formatPpd('nope'), '0 PPD');
  assert.equal(formatSharePct(0.6), '60%');
  assert.equal(formatSharePct(0.125), '13%');
  assert.equal(formatSharePct(undefined), '0%');
});

test('renderLayoutTiles draws positioned tiles and an empty-state fallback', () => {
  const layout = computeTiledLayout(3, 'GRID_AUTO', 0.55);
  const html = renderLayoutTiles(layout);
  assert.equal((html.match(/class="mm-layout-tile/g) || []).length, 3);
  assert.match(html, /class="mm-layout-tile is-master"/);
  assert.match(html, /data-mm-tile="0"/);
  assert.match(html, /left:0\.00%;top:0\.00%;width:55\.00%;height:50\.00%/);
  assert.match(html, /<em>M<\/em>/);
  assert.equal((html.match(/<em>M<\/em>/g) || []).length, 1);
  assert.match(renderLayoutTiles(computeTiledLayout(0, 'GRID_AUTO')), /mm-layout-empty/);
  assert.match(renderLayoutTiles(null), /mm-layout-empty/);
});

// ---------------------------------------------------------------------------
// 8. Markup
// ---------------------------------------------------------------------------

test('buildMultiMonitorMarkup renders the full 5-monitor obsidian shell', () => {
  const html = buildMultiMonitorMarkup(buildDeskSnapshot(createDeskState()));
  assert.match(html, /<section class="mm-demo" data-mm-root/);
  assert.match(html, /data-mm-preset="PENTA_COMMAND_BRIDGE"/);
  assert.match(html, /data-mm-algorithm="MASTER_STACK"/);
  assert.match(html, /data-mm-os="macos"/);
  assert.equal((html.match(/data-mm-action="focus-monitor"/g) || []).length, 5);
  for (let i = 0; i < 5; i += 1) {
    assert.ok(html.includes(`data-mm-monitor="${i}"`), `monitor card ${i}`);
  }
  assert.equal((html.match(/class="mm-monitor[^"]*is-focused/g) || []).length, 1);
  assert.equal((html.match(/class="mm-monitor[^"]*is-peripheral/g) || []).length, 4);
  assert.equal((html.match(/aria-pressed="true"/g) || []).length, 4, 'focused monitor + active preset + active algorithm + active OS');
  assert.match(html, /data-mm-readout-bandwidth>72\.0 Mbps · 120 Hz/);
  assert.match(html, /data-mm-readout-share>60% of 120\.0 Mbps · 4 × 12\.0 Mbps/);
  assert.match(html, /data-mm-readout-ppd>102 PPD · 4:4:4/);
  assert.match(html, /data-mm-readout-arc>90° sweep · 5\/5 curved/);
  assert.match(html, /data-mm-readout-focus>focused · Command Center/);
  assert.match(html, /data-mm-monitor-bitrate>72\.0<\/b>/);
  assert.match(html, /data-mm-monitor-hz>120<\/b>/);
  assert.match(html, /data-mm-monitor-mode>GAZE FOCUS/);
  assert.equal((html.match(/data-mm-monitor-mode>STATIC TEXT · 60Hz/g) || []).length, 4);
  assert.equal((html.match(/data-mm-tile="/g) || []).length, 4);
  assert.match(html, /data-mm-tile="0"[^>]*><b>1<\/b><em>M<\/em>/);
  assert.equal((html.match(/data-mm-action="set-preset"/g) || []).length, 4);
  assert.equal((html.match(/data-mm-action="set-algorithm"/g) || []).length, 4);
  assert.equal((html.match(/data-mm-action="set-os"/g) || []).length, 3);
  assert.match(html, /data-mm-action="add-monitor"/);
  assert.match(html, /data-mm-action="toggle-monocle"/);
  assert.match(html, /Monocle Zoom: OFF/);
  assert.match(html, /data-mm-action="windows-dec"/);
  assert.match(html, /data-mm-action="windows-inc"/);
  assert.match(html, /data-mm-ratio min="0\.35" max="0\.75" step="0\.01" value="0\.55"/);
  assert.match(html, /data-mm-ratio-value>55%/);
  assert.match(html, /data-mm-window-count>4 panes/);
  assert.match(html, /Penta Bridge/);
  assert.match(html, /5 curved displays · 34″ UWQHD helm \+ 4 × 27″ QHD/);
  assert.match(html, /macOS/);
  assert.match(html, /Linux/);
  assert.match(html, /Windows/);
  assert.match(html, /data-mm-seam>Seam teleport penta-center → penta-mid-right · y 34% preserved · row 490px on target/);
  assert.doesNotMatch(html, /undefined|NaN|\[object Object\]/);
});

test('buildMultiMonitorMarkup accepts a raw state and matches the snapshot render', () => {
  const state = createDeskState({ presetId: 'TRIPLE_DEV_PANORAMA', algorithm: 'BSP_SPLIT' });
  const fromState = buildMultiMonitorMarkup(state);
  const fromSnapshot = buildMultiMonitorMarkup(buildDeskSnapshot(state));
  assert.equal(fromState, fromSnapshot);
  assert.equal((fromState.match(/data-mm-action="focus-monitor"/g) || []).length, 3);
  assert.match(fromState, /data-mm-tile="/);
  assert.equal((fromState.match(/data-mm-tile="/g) || []).length, 4);
  assert.match(buildMultiMonitorMarkup(null), /data-mm-preset="PENTA_COMMAND_BRIDGE"/);
});

test('markup reflects monocle zoom, dimmed peripherals and active button state', () => {
  const html = buildMultiMonitorMarkup(buildDeskSnapshot(createDeskState({ monocle: true })));
  assert.match(html, /<section class="mm-demo is-monocle"/);
  assert.equal((html.match(/class="mm-monitor[^"]*is-dimmed/g) || []).length, 4);
  assert.match(html, /data-mm-monocle="true"/);
  assert.match(html, /class="mm-btn mm-btn-monocle is-on"/);
  assert.match(html, /aria-pressed="true"[^>]*>[\s\S]*Monocle Zoom: ON/);
  assert.match(html, /Monocle Zoom: ON/);
  const reduced = buildMultiMonitorMarkup(buildDeskSnapshot(createDeskState()), { reducedMotion: true });
  assert.match(reduced, /class="mm-demo is-reduced-motion"/);
  assert.match(reduced, /data-mm-reduced-motion="true"/);
});

test('markup follows dual + Linux + ratio 0.7 + 3 panes + Panoramic Columns', () => {
  const state = createDeskState({
    presetId: 'DUAL_4K_STUDIO',
    algorithm: 'PANORAMIC_COLUMNS',
    masterRatio: 0.7,
    hostOs: 'linux',
    windowCount: 3,
    focusedIndex: 0,
  });
  const html = buildMultiMonitorMarkup(buildDeskSnapshot(state));
  assert.equal((html.match(/data-mm-action="focus-monitor"/g) || []).length, 2);
  assert.match(html, /data-mm-os="linux"/);
  assert.match(html, /data-mm-algorithm="PANORAMIC_COLUMNS"/);
  assert.match(html, /value="0\.7"/);
  assert.match(html, /data-mm-ratio-value>70%/);
  assert.match(html, /data-mm-window-count>3 panes/);
  assert.equal((html.match(/data-mm-tile="/g) || []).length, 3);
  assert.match(html, /Linux/);
  assert.match(html, /Neovim/);
  assert.match(html, /Wayland/);
  assert.match(html, /controls right/);
  assert.match(html, /72\.0 Mbps · 120 Hz/);
  assert.match(html, /60% of 120\.0 Mbps · 1 × 48\.0 Mbps/);
  assert.match(html, /data-mm-tile="1"/);
  assert.match(html, /is-controls|is-right/);
  assert.doesNotMatch(html, /undefined|NaN/);
});

test('markup for 8 monitors disables Add Monitor and shows 8/8', () => {
  const monitors = [...PENTA, createAuxMonitor(6, 45), createAuxMonitor(7, 45), createAuxMonitor(8, 45)];
  const snapshot = buildDeskSnapshot({ ...createDeskState(), monitors: spreadMonitorAzimuths(monitors, 45) });
  assert.equal(snapshot.monitorCount, 8);
  assert.equal(snapshot.canAddMonitor, false);
  const html = buildMultiMonitorMarkup(snapshot);
  assert.equal((html.match(/data-mm-action="focus-monitor"/g) || []).length, 8);
  assert.match(html, /data-mm-action="add-monitor" disabled/);
  assert.match(html, /8\/8 displays · desk full/);
  assert.match(html, /data-mm-tile="/);
  assert.doesNotMatch(html, /undefined|NaN/);
});

test('markup is self-contained and balanced with no external resources or scripts', () => {
  const html = buildMultiMonitorMarkup(buildDeskSnapshot(createDeskState()));
  assert.doesNotMatch(html, /<script/i);
  assert.doesNotMatch(html, /https?:\/\//i);
  assert.doesNotMatch(html, /javascript:/i);
  assert.equal((html.match(/<section\b/g) || []).length, 1);
  assert.equal((html.match(/<\/section>/g) || []).length, 1);
  assert.equal((html.match(/<button\b/g) || []).length, (html.match(/<\/button>/g) || []).length);
  assert.equal((html.match(/<span\b/g) || []).length, (html.match(/<\/span>/g) || []).length);
  assert.equal((html.match(/<div\b/g) || []).length, (html.match(/<\/div>/g) || []).length);
  assert.equal((html.match(/<b\b/g) || []).length, (html.match(/<\/b>/g) || []).length);
});

// ---------------------------------------------------------------------------
// 9. Stylesheet & one-time injection
// ---------------------------------------------------------------------------

test('MULTIMONITOR_CSS is substantial, balanced and free of external assets', () => {
  assert.ok(MULTIMONITOR_CSS.length > 12000, `CSS length ${MULTIMONITOR_CSS.length}`);
  assert.doesNotMatch(MULTIMONITOR_CSS, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.equal((MULTIMONITOR_CSS.match(/\{/g) || []).length, (MULTIMONITOR_CSS.match(/\}/g) || []).length);
  assert.doesNotMatch(MULTIMONITOR_CSS, /@import|url\(\s*['"]?https?:/i, 'no external network assets');
  assert.doesNotMatch(MULTIMONITOR_CSS, /data:image/);
});

test('stylesheet styles the desk, focused/peripheral monitors, pills, layout preview and monocle', () => {
  for (const selector of [
    '.mm-demo',
    '.mm-title',
    '.mm-readout',
    '.mm-pill.is-active',
    '.mm-stage',
    '.mm-monitor',
    '.mm-monitor.is-focused',
    '.mm-monitor.is-peripheral',
    '.mm-monitor.is-dimmed',
    '.mm-monitor.is-curved',
    '.mm-monitor-screen',
    '.mm-screen-hud',
    '.mm-layout-tile',
    '.mm-layout-tile.is-master',
    '.mm-btn-monocle.is-on',
    '.mm-demo.is-monocle .mm-monitor.is-focused',
    '.mm-demo.is-reduced-motion',
    '.mm-seam',
  ]) {
    assert.ok(MULTIMONITOR_CSS.includes(selector), `stylesheet styles ${selector}`);
  }
  assert.match(MULTIMONITOR_CSS, /--mm-accent/);
  assert.match(MULTIMONITOR_CSS, /--mm-os-accent/);
});

test('stylesheet defines keyframes, responsive breakpoints and reduced-motion support', () => {
  assert.match(MULTIMONITOR_CSS, /@keyframes mm-monitor-in/);
  assert.match(MULTIMONITOR_CSS, /@keyframes mm-gaze-pulse/);
  assert.match(MULTIMONITOR_CSS, /@keyframes mm-screen-scan/);
  assert.match(MULTIMONITOR_CSS, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(MULTIMONITOR_CSS, /@media \(max-width: 1024px\)/);
  assert.match(MULTIMONITOR_CSS, /@media \(max-width: 820px\)/);
  assert.match(MULTIMONITOR_CSS, /@media \(max-width: 640px\)/);
  assert.match(MULTIMONITOR_CSS, /grid-template-columns: minmax\(0, 1fr\) 288px/);
  assert.match(MULTIMONITOR_CSS, /\.mm-demo button:focus-visible/);
  assert.match(MULTIMONITOR_CSS, /\.mm-demo button:disabled/);
});

test('ensureMultiMonitorStyles is a headless-safe no-op without a document', () => {
  assert.equal(ensureMultiMonitorStyles(undefined), null);
  assert.equal(ensureMultiMonitorStyles(null), null);
  assert.equal(ensureMultiMonitorStyles({}), null);
  assert.equal(ensureMultiMonitorStyles({ head: {} }), null);
  assert.equal(ensureMultiMonitorStyles({ head: {}, createElement: () => ({}) }), null, 'no appendChild');
  assert.equal(MULTIMONITOR_STYLE_ID, 'multimonitor-desk-demo-styles');
});

test('ensureMultiMonitorStyles injects the stylesheet once per document', () => {
  const doc = createMockDocument();
  const first = ensureMultiMonitorStyles(doc);
  assert.equal(first.id, MULTIMONITOR_STYLE_ID);
  assert.equal(first.textContent, MULTIMONITOR_CSS);
  assert.equal(doc._headChildren.length, 1);
  const second = ensureMultiMonitorStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._headChildren.length, 1, 'second call reuses existing style node');
});

// ---------------------------------------------------------------------------
// 10. mountMultiMonitorDeskDemo — controller lifecycle & integration
// ---------------------------------------------------------------------------

test('mountMultiMonitorDeskDemo returns null for missing or unresolvable containers', () => {
  assert.equal(mountMultiMonitorDeskDemo(null), null);
  assert.equal(mountMultiMonitorDeskDemo(undefined), null);
  assert.equal(mountMultiMonitorDeskDemo('#missing'), null, 'selector strings need a real DOM');
  assert.equal(mountMultiMonitorDeskDemo(''), null);
  assert.equal(mountMultiMonitorDeskDemo(42), null);
  assert.equal(mountMultiMonitorDeskDemo({}), null);
});

test('mountMultiMonitorDeskDemo resolves a selector string through the global document', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  doc.querySelector = (sel) => (sel === '#desk-mount' ? container : null);
  const previous = globalThis.document;
  globalThis.document = doc;
  try {
    const demo = mountMultiMonitorDeskDemo('#desk-mount', { presetId: 'DUAL_4K_STUDIO', world: { id: 'desk-world' } });
    assert.ok(demo);
    assert.equal(demo.getState().presetId, 'DUAL_4K_STUDIO');
    assert.equal(demo.getState().monitorCount, 2);
    assert.deepEqual(demo.world, { id: 'desk-world' });
    assert.equal(doc._headChildren.length, 1);
    demo.destroy();
  } finally {
    if (previous === undefined) delete globalThis.document;
    else globalThis.document = previous;
  }
});

test('mountMultiMonitorDeskDemo works headless without any document or stylesheet host', () => {
  const container = { innerHTML: '' };
  const demo = mountMultiMonitorDeskDemo(container);
  assert.ok(demo);
  assert.match(container.innerHTML, /class="mm-demo"/);
  assert.equal(demo.getState().monitorCount, 5);
  assert.equal(demo.setPreset('TRIPLE_DEV_PANORAMA').monitorCount, 3);
  assert.equal(demo.destroy(), undefined);
  assert.equal(container.innerHTML, '');
});

test('mount wires markup, stylesheet, listeners and the world reference', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const world = { id: 'aura-world', camera: { fov: 70 } };
  const demo = mountMultiMonitorDeskDemo(container, { world });
  assert.ok(demo);
  assert.equal(demo.world, world);
  assert.equal(doc._headChildren.length, 1, 'stylesheet injected into document head');
  assert.equal(doc._headChildren[0].id, MULTIMONITOR_STYLE_ID);
  assert.match(container.innerHTML, /data-mm-root/);
  assert.match(container.innerHTML, /data-mm-preset="PENTA_COMMAND_BRIDGE"/);
  assert.equal((container.innerHTML.match(/data-mm-action="focus-monitor"/g) || []).length, 5);
  assert.equal((container._listeners.get('click') || []).length, 1);
  assert.equal((container._listeners.get('input') || []).length, 1);
  assert.equal((container._listeners.get('change') || []).length, 1);
  assert.equal((container._listeners.get('pointerover') || []).length, 1);
  const state = demo.getState();
  assert.equal(state.monitorCount, 5);
  assert.equal(state.allocations[2].targetMbps, 72);
  assert.equal(state.allocations[2].refreshHz, 120);
  assert.equal(state.allocations[0].targetMbps, 12);
  assert.equal(state.hostOs, 'macos');
  assert.equal(state.windowCount, 4);
  demo.destroy();
});

test('mount honors constructor options for preset, algorithm, ratio, OS, windows, focus, total and monocle', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container, {
    presetId: 'quad',
    algorithm: 'panoramic_columns',
    masterRatio: 0.65,
    hostOs: 'windows',
    windowCount: 3,
    focusedIndex: 0,
    totalMbps: 240,
    monocle: true,
  });
  const state = demo.getState();
  assert.equal(state.presetId, 'QUAD_TRADER_WALL');
  assert.equal(state.algorithm, 'PANORAMIC_COLUMNS');
  assert.equal(state.masterRatio, 0.65);
  assert.equal(state.hostOs, 'windows');
  assert.equal(state.windowCount, 3);
  assert.equal(state.focusedIndex, 0);
  assert.equal(state.monocle, true);
  assert.equal(state.bandwidth.focusedMbps, 144);
  assert.equal(state.monitors[0].streamHz, 120);
  assert.equal(state.monitors[1].streamHz, 60);
  assert.match(container.innerHTML, /<section class="mm-demo is-monocle"/);
  assert.match(container.innerHTML, /Windows/);
  assert.equal(doc._headChildren.length, 1);
  demo.destroy();
});

test('setPreset switches desks, resets focus, accepts aliases and rejects unknown ids', () => {
  const doc = createMockDocument();
  const demo = mountMultiMonitorDeskDemo(createMockContainer(doc));
  const before = demo.getState();
  const dual = demo.setPreset('dual');
  assert.equal(dual.presetId, 'DUAL_4K_STUDIO');
  assert.equal(dual.monitorCount, 2);
  assert.equal(dual.focusedIndex, 1);
  assert.equal(dual.allocations[1].targetMbps, 72);
  assert.equal(dual.allocations[0].targetMbps, 48);
  assert.match(demo.container.innerHTML, /data-mm-preset="DUAL_4K_STUDIO"/);
  const triple = demo.setPreset('triple dev panorama');
  assert.equal(triple.presetId, 'TRIPLE_DEV_PANORAMA');
  assert.equal(triple.monitorCount, 3);
  assert.equal(triple.focusedIndex, 1);
  const invalid = demo.setPreset('ULTRA_WIDE_9000');
  assert.equal(invalid, null);
  assert.equal(demo.getState().presetId, 'TRIPLE_DEV_PANORAMA');
  assert.equal(demo.setPreset(null), null);
  assert.equal(demo.setPreset(''), null);
  assert.equal(demo.getState().monitorCount, 3, 'invalid preset leaves state intact');
  assert.notDeepEqual(before.presetId, triple.presetId);
  demo.destroy();
});

test('setAlgorithm switches tiling layout and rejects unknown ids', () => {
  const doc = createMockDocument();
  const demo = mountMultiMonitorDeskDemo(createMockContainer(doc));
  const bsp = demo.setAlgorithm('bsp split');
  assert.equal(bsp.algorithm, 'BSP_SPLIT');
  assert.equal(bsp.layout.algorithm, 'BSP_SPLIT');
  assert.equal(bsp.layout.rects.length, 4);
  assert.equal(bsp.layout.overlapCount, 0);
  assert.match(demo.container.innerHTML, /data-mm-algorithm="BSP_SPLIT"/);
  assert.match(demo.container.innerHTML, /BSP Split · 4 panes/);
  const master = demo.setAlgorithm('MASTER_STACK');
  assert.equal(master.layout.rects[0].w, 0.55);
  assert.notDeepEqual(bsp.layout.rects, master.layout.rects);
  assert.equal(demo.setAlgorithm('NOT_REAL'), null);
  assert.equal(demo.getState().algorithm, 'MASTER_STACK');
  assert.equal(demo.setAlgorithm('panoramic-columns').algorithm, 'PANORAMIC_COLUMNS');
  assert.equal(demo.setAlgorithm('grid_auto').algorithm, 'GRID_AUTO');
  demo.destroy();
});

test('setMasterRatio clamps values, updates the layout and preserves state on garbage', () => {
  const doc = createMockDocument();
  const demo = mountMultiMonitorDeskDemo(createMockContainer(doc));
  assert.equal(demo.setMasterRatio(0.7), 0.7);
  assert.equal(demo.getState().masterRatio, 0.7);
  approx(demo.getState().layout.rects[0].w, 0.7, 1e-9);
  assert.equal(demo.setMasterRatio(1.2), MAX_MASTER_RATIO);
  assert.equal(demo.setMasterRatio(0.01), MIN_MASTER_RATIO);
  assert.equal(demo.setMasterRatio('0.623'), 0.62);
  assert.equal(demo.setMasterRatio('not-a-number'), 0.62, 'garbage falls back to current ratio');
  assert.equal(demo.setMasterRatio(Infinity), 0.62);
  approx(demo.getState().layout.rects[0].w, 0.62, 1e-9);
  demo.destroy();
});

test('focusMonitor accepts index, numeric string and monitor id, and shifts bitrates', () => {
  const doc = createMockDocument();
  const demo = mountMultiMonitorDeskDemo(createMockContainer(doc));
  const focusedFarLeft = demo.focusMonitor(0);
  assert.equal(focusedFarLeft.focusedIndex, 0);
  assert.equal(focusedFarLeft.focusedMonitor.id, 'penta-far-left');
  assert.equal(focusedFarLeft.allocations[0].targetMbps, 72);
  assert.equal(focusedFarLeft.allocations[0].refreshHz, 120);
  assert.equal(focusedFarLeft.allocations[2].targetMbps, 12);
  assert.equal(focusedFarLeft.allocations[2].refreshHz, 60);
  assert.equal(focusedFarLeft.bandwidth.focusedMbps, 72);
  assert.equal(focusedFarLeft.bandwidth.focusedPpd, PENTA[0].ppd);

  const byId = demo.focusMonitor('penta-center');
  assert.equal(byId.focusedIndex, 2);
  assert.equal(byId.focusedMonitor.id, 'penta-center');
  assert.equal(byId.allocations[2].targetMbps, 72);

  const byStringIndex = demo.focusMonitor('4');
  assert.equal(byStringIndex.focusedIndex, 4);
  assert.equal(byStringIndex.focusedMonitor.id, 'penta-far-right');

  assert.equal(demo.focusMonitor(99), null);
  assert.equal(demo.focusMonitor(-1), null);
  assert.equal(demo.focusMonitor('ghost-id'), null);
  assert.equal(demo.focusMonitor(null), null);
  assert.equal(demo.getState().focusedIndex, 4, 'invalid focus leaves state intact');
  demo.destroy();
});

test('click delegation handles monitor focus while hover focus is ignored in monocle mode', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container);
  const pointerOver = container._listeners.get('pointerover')[0];
  const click = container._listeners.get('click')[0];

  pointerOver(makeActionTrigger({ 'data-mm-monitor': '0' }, '[data-mm-monitor]').target);
  assert.equal(demo.getState().focusedIndex, 0);
  assert.equal(demo.getState().allocations[0].targetMbps, 72);
  pointerOver(makeActionTrigger({ 'data-mm-monitor': '0' }, '[data-mm-monitor]').target);
  assert.equal(demo.getState().focusedIndex, 0);

  assert.equal(demo.toggleMonocle(true), true);
  pointerOver(makeActionTrigger({ 'data-mm-monitor': '3' }, '[data-mm-monitor]').target);
  assert.equal(demo.getState().focusedIndex, 0, 'hover does not switch displays in monocle zoom');

  click(makeActionTrigger({ 'data-mm-action': 'focus-monitor', 'data-mm-monitor': '3' }).target);
  assert.equal(demo.getState().focusedIndex, 3);
  assert.equal(demo.getState().monocle, true, 'clicking a display keeps monocle zoom active');
  pointerOver({ target: { closest: () => null } });
  pointerOver({});
  demo.destroy();
});

test('click delegation drives presets, algorithms, OS pills, windows, add monitor and monocle', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container);
  const click = container._listeners.get('click')[0];

  click(makeActionTrigger({ 'data-mm-action': 'set-preset', 'data-mm-preset': 'QUAD_TRADER_WALL' }).target);
  assert.equal(demo.getState().presetId, 'QUAD_TRADER_WALL');
  click(makeActionTrigger({ 'data-mm-action': 'set-algorithm', 'data-mm-algorithm': 'GRID_AUTO' }).target);
  assert.equal(demo.getState().algorithm, 'GRID_AUTO');
  click(makeActionTrigger({ 'data-mm-action': 'set-os', 'data-mm-os': 'linux' }).target);
  assert.equal(demo.getState().hostOs, 'linux');
  assert.match(container.innerHTML, /Neovim/);
  click(makeActionTrigger({ 'data-mm-action': 'windows-inc' }).target);
  assert.equal(demo.getState().windowCount, 5);
  click(makeActionTrigger({ 'data-mm-action': 'windows-dec' }).target);
  assert.equal(demo.getState().windowCount, 4);
  click(makeActionTrigger({ 'data-mm-action': 'add-monitor' }).target);
  assert.equal(demo.getState().monitorCount, 5);
  click(makeActionTrigger({ 'data-mm-action': 'toggle-monocle' }).target);
  assert.equal(demo.getState().monocle, true);
  click(makeActionTrigger({ 'data-mm-action': 'focus-monitor', 'data-mm-monitor': '1' }).target);
  assert.equal(demo.getState().focusedIndex, 1);
  click(makeActionTrigger({ 'data-mm-action': 'unknown-action' }).target);
  click({ target: null });
  click({ target: { closest: () => null } });
  click(undefined);
  click(makeActionTrigger({ 'data-mm-action': 'set-os', 'data-mm-os': 'nope' }).target);
  assert.equal(demo.getState().hostOs, 'linux');
  demo.destroy();
});

test('input delegation from the master-ratio slider updates the state', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container);
  const onInput = container._listeners.get('input')[0];
  const ratioTarget = {
    value: '0.68',
    getAttribute: (key) => (key === 'data-mm-ratio' ? '' : null),
  };
  onInput({ target: ratioTarget });
  assert.equal(demo.getState().masterRatio, 0.68);
  approx(demo.getState().layout.rects[0].w, 0.68, 1e-9);
  onInput({ target: { value: '0.2', getAttribute: (key) => (key === 'data-mm-ratio' ? '' : null) } });
  assert.equal(demo.getState().masterRatio, MIN_MASTER_RATIO);
  onInput({ target: { value: '0.9', getAttribute: () => null } });
  assert.equal(demo.getState().masterRatio, MIN_MASTER_RATIO, 'non-ratio inputs are ignored');
  onInput({ target: null });
  onInput(undefined);
  demo.destroy();
});

test('setHostOs swaps window chrome and app names, rejecting unknown OS ids', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container);
  const linux = demo.setHostOs('Linux');
  assert.equal(linux.hostOs, 'linux');
  assert.equal(linux.hostOsLabel, 'Linux');
  assert.match(container.innerHTML, /data-mm-os="linux"/);
  assert.match(container.innerHTML, /Neovim/);
  assert.match(container.innerHTML, /Blender/);
  assert.match(container.innerHTML, /Tiling compositor · Wayland/);
  const windows = demo.setHostOs('windows');
  assert.equal(windows.hostOs, 'windows');
  assert.match(container.innerHTML, /VS Code/);
  assert.match(container.innerHTML, /PowerToys/);
  assert.match(container.innerHTML, /Snap layouts · Mica chrome/);
  const mac = demo.setHostOs('macOS');
  assert.equal(mac.hostOs, 'macos');
  assert.match(container.innerHTML, /Traffic lights · stage manager/);
  assert.match(container.innerHTML, /Xcode/);
  assert.equal(demo.setHostOs('beos'), null);
  assert.equal(demo.setHostOs(null), null);
  assert.equal(demo.getState().hostOs, 'macos');
  demo.destroy();
});

test('addMonitor appends auxiliary curved displays in the arc up to the 8-monitor cap', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container, { presetId: 'PENTA_COMMAND_BRIDGE' });
  assert.equal(demo.getState().monitorCount, 5);
  const six = demo.addMonitor();
  assert.equal(six.monitorCount, 6);
  assert.equal(six.monitors[5].id, 'aux-6');
  assert.equal(six.monitors[5].label, 'Aux Deck 6');
  assert.equal(six.monitors[5].curved, true);
  assert.equal(six.monitors[5].elevationDeg, 0);
  assert.deepEqual(six.monitors.map((m) => m.azimuthDeg), [-45, -27, -9, 9, 27, 45]);
  assert.ok(six.monitors.every((m) => Math.abs(m.azimuthDeg) <= ERGONOMIC_AZIMUTH_LIMIT_DEG));
  assert.equal(six.canAddMonitor, true);
  assert.equal(six.allocations[2].targetMbps, 72, 'added displays do not steal focus share');
  assert.equal(six.allocations[5].targetMbps, 9.6);
  assert.equal(six.allocations[5].refreshHz, 60);
  assert.equal((container.innerHTML.match(/data-mm-action="focus-monitor"/g) || []).length, 6);

  const seven = demo.addMonitor();
  assert.equal(seven.monitorCount, 7);
  assert.equal(seven.monitors[6].id, 'aux-7');
  assert.equal(seven.allocations[6].refreshHz, 60);
  const eight = demo.addMonitor();
  assert.equal(eight.monitorCount, 8);
  assert.equal(eight.monitors[7].id, 'aux-8');
  assert.equal(eight.canAddMonitor, false);
  assert.equal(eight.allocations[7].refreshHz, 30, '8-way split drops auxiliaries to 30 Hz text-lite');
  assert.ok(eight.monitors.every((m) => Math.abs(m.azimuthDeg) <= ERGONOMIC_AZIMUTH_LIMIT_DEG));
  assert.ok(eight.monitors.every((m) => Math.abs(m.elevationDeg) <= ERGONOMIC_ELEVATION_LIMIT_DEG));
  approx(eight.layout.coverage, 1, 1e-6);
  assert.equal(eight.layout.overlapCount, 0);
  assert.match(container.innerHTML, /data-mm-action="add-monitor" disabled/);
  assert.equal(demo.addMonitor(), null);
  assert.equal(demo.getState().monitorCount, 8, 'cap protects state');
  demo.destroy();
});

test('addMonitor spreads a dual desk to three displays without leaving the arc', () => {
  const doc = createMockDocument();
  const demo = mountMultiMonitorDeskDemo(createMockContainer(doc), { presetId: 'DUAL_4K_STUDIO' });
  const three = demo.addMonitor();
  assert.equal(three.monitorCount, 3);
  assert.equal(three.monitors[2].id, 'aux-3');
  assert.deepEqual(three.monitors.map((m) => m.azimuthDeg), [-24, 0, 24]);
  assert.equal(three.focusedIndex, 1);
  assert.equal(three.allocations[1].targetMbps, 72);
  approx(three.layout.coverage, 1, 1e-6);
  demo.destroy();
});

test('setWindowCount clamps panes between 1 and 12 and keeps the layout valid', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container);
  assert.equal(demo.setWindowCount(7), 7);
  assert.equal(demo.getState().layout.rects.length, 7);
  assert.equal(demo.setWindowCount(0), MIN_TILING_WINDOWS);
  assert.equal(demo.getState().layout.rects.length, 1);
  assert.equal(demo.setWindowCount(500), MAX_TILING_WINDOWS);
  assert.equal(demo.getState().layout.rects.length, MAX_TILING_WINDOWS);
  assert.equal(demo.setWindowCount('not-a-number'), MAX_TILING_WINDOWS, 'garbage keeps current count');
  assert.equal(demo.setWindowCount(4.6), 5);
  assert.equal((container.innerHTML.match(/data-mm-tile="/g) || []).length, 5);
  approx(demo.getState().layout.coverage, 1, 1e-6);
  assert.equal(demo.getState().layout.overlapCount, 0);
  demo.destroy();
});

test('toggleMonocle flips, honours explicit force booleans and returns the boolean state', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container);
  assert.equal(demo.toggleMonocle(), true);
  assert.equal(demo.getState().monocle, true);
  assert.match(container.innerHTML, /<section class="mm-demo is-monocle"/);
  assert.match(container.innerHTML, /Monocle Zoom: ON/);
  assert.equal((container.innerHTML.match(/is-dimmed/g) || []).length, 4);
  assert.equal(demo.toggleMonocle(true), true);
  assert.equal(demo.toggleMonocle(false), false);
  assert.equal(demo.getState().monocle, false);
  assert.match(container.innerHTML, /Monocle Zoom: OFF/);
  assert.doesNotMatch(container.innerHTML, /is-dimmed/);
  assert.equal(demo.toggleMonocle(), true);
  assert.equal(demo.toggleMonocle('truthy-string'), false, 'non-boolean force toggles');
  demo.destroy();
});

test('render re-renders from current state and restores wiped markup', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container, { presetId: 'TRIPLE_DEV_PANORAMA', algorithm: 'BSP_SPLIT' });
  demo.focusMonitor(2);
  const html = demo.render();
  assert.equal(typeof html, 'string');
  assert.equal(container.innerHTML, html);
  assert.match(html, /data-mm-preset="TRIPLE_DEV_PANORAMA"/);
  assert.match(html, /data-mm-algorithm="BSP_SPLIT"/);
  assert.match(html, /data-mm-focused="2"/);
  container.innerHTML = '';
  const restored = demo.render();
  assert.match(restored, /data-mm-root/);
  assert.equal(container.innerHTML, restored);
  assert.equal(demo.getState().focusedIndex, 2);
  demo.destroy();
  assert.equal(demo.render(), null);
});

test('destroy removes listeners, clears markup, is idempotent and nulls every method', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container);
  assert.equal((container._listeners.get('click') || []).length, 1);
  demo.destroy();
  assert.equal(container.innerHTML, '');
  assert.equal((container._listeners.get('click') || []).length, 0);
  assert.equal((container._listeners.get('input') || []).length, 0);
  assert.equal((container._listeners.get('change') || []).length, 0);
  assert.equal((container._listeners.get('pointerover') || []).length, 0);
  assert.equal(demo.getState(), null);
  assert.equal(demo.setPreset('DUAL_4K_STUDIO'), null);
  assert.equal(demo.setAlgorithm('GRID_AUTO'), null);
  assert.equal(demo.setMasterRatio(0.7), null);
  assert.equal(demo.setHostOs('linux'), null);
  assert.equal(demo.focusMonitor(0), null);
  assert.equal(demo.toggleMonocle(), null);
  assert.equal(demo.addMonitor(), null);
  assert.equal(demo.setWindowCount(3), null);
  assert.equal(demo.render(), null);
  assert.equal(demo.destroy(), undefined, 'second destroy is a safe no-op');
});

test('mounting twice on one document reuses the stylesheet and keeps state isolated', () => {
  const doc = createMockDocument();
  const a = mountMultiMonitorDeskDemo(createMockContainer(doc), { presetId: 'DUAL_4K_STUDIO' });
  const b = mountMultiMonitorDeskDemo(createMockContainer(doc), { presetId: 'PENTA_COMMAND_BRIDGE' });
  assert.ok(a && b);
  assert.equal(doc._headChildren.length, 1, 'stylesheet injected only once');
  assert.notEqual(a.getState(), b.getState());
  assert.equal(a.getState().monitorCount, 2);
  assert.equal(b.getState().monitorCount, 5);
  a.setMasterRatio(0.7);
  a.focusMonitor(0);
  assert.equal(b.getState().masterRatio, 0.55);
  assert.equal(b.getState().focusedIndex, 2);
  a.destroy();
  assert.equal(b.getState().monitorCount, 5, 'destroying one instance leaves the other alive');
  b.destroy();
});

test('reduced-motion preference is reflected on the rendered root', () => {
  const doc = createMockDocument({ reducedMotion: true });
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container);
  assert.match(container.innerHTML, /class="mm-demo is-reduced-motion"/);
  assert.match(container.innerHTML, /data-mm-reduced-motion="true"/);
  assert.equal((doc._headChildren[0].textContent.match(/prefers-reduced-motion/g) || []).length, 1);
  demo.destroy();

  const normalDoc = createMockDocument({ reducedMotion: false });
  const normal = mountMultiMonitorDeskDemo(createMockContainer(normalDoc));
  assert.doesNotMatch(normal.container.innerHTML, /is-reduced-motion/);
  assert.match(normal.container.innerHTML, /data-mm-reduced-motion="false"/);
  normal.destroy();
});

test('end-to-end desk scenario keeps every invariant while switching desks and modes', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountMultiMonitorDeskDemo(container, { world: { id: 'spatial-desk' } });

  // Start on penta: 5 curved displays, centre monitor gets the gaze pipe.
  let snap = demo.getState();
  assert.equal(snap.monitorCount, 5);
  assert.equal(snap.arc.curvedCount, 5);
  assert.equal(snap.bandwidth.focusedMbps, 72);
  approx(snap.bandwidth.totalMbps, snap.allocations.reduce((s, a) => s + a.targetMbps, 0), 1e-9);

  // Switch to BSP, raise master ratio, focus the left telemetry display.
  snap = demo.setAlgorithm('BSP_SPLIT');
  assert.equal(demo.setMasterRatio(0.62), 0.62);
  snap = demo.focusMonitor('penta-far-left');
  assert.equal(snap.focusedIndex, 0);
  assert.equal(snap.allocations[0].targetMbps, 72);
  assert.equal(snap.allocations[0].refreshHz, 120);
  assert.equal(snap.allocations[2].targetMbps, 12);
  assert.equal(snap.allocations[2].refreshHz, 60);
  assert.equal(snap.layout.algorithm, 'BSP_SPLIT');
  assert.equal(snap.layout.masterRatio, 0.62);
  assert.ok(snap.layout.rects.some((rect) => Math.abs(rect.w - 0.62) < 1e-9), 'BSP first cut honours master ratio');
  assert.ok(snap.layout.rects.some((rect) => Math.abs(rect.w - 0.31) < 1e-9), 'deeper BSP cuts halve the longer edge');

  // Add three auxiliary displays, monocle zoom, then exit monocle.
  demo.addMonitor();
  demo.addMonitor();
  snap = demo.addMonitor();
  assert.equal(snap.monitorCount, 8);
  assert.equal(snap.canAddMonitor, false);
  assert.equal(demo.toggleMonocle(true), true);
  snap = demo.getState();
  assert.equal(snap.monocle, true);
  approx(snap.allocations[0].targetMbps, 72, 0.05);
  assert.equal(snap.allocations[0].refreshHz, 120);
  assert.ok(snap.allocations.slice(1).every((a) => a.refreshHz === 30));
  assert.equal(demo.toggleMonocle(false), false);

  // Switch to quad trader wall, Windows chrome, 6 panes, grid auto.
  demo.setPreset('QUAD_TRADER_WALL');
  demo.setHostOs('windows');
  demo.setWindowCount(6);
  snap = demo.setAlgorithm('GRID_AUTO');
  assert.equal(snap.monitorCount, 4);
  assert.equal(snap.focusedIndex, 1);
  assert.equal(snap.hostOs, 'windows');
  assert.equal(snap.windowCount, 6);
  assert.equal(snap.layout.rects.length, 6);
  approx(snap.layout.coverage, 1, 1e-6);
  assert.equal(snap.layout.overlapCount, 0);
  assert.equal(snap.bandwidth.focusedMbps, 72);
  assert.equal(snap.allocations.reduce((s, a) => s + a.targetMbps, 0), 120);
  for (const monitor of snap.monitors) {
    assert.ok(Math.abs(monitor.azimuthDeg) <= ERGONOMIC_AZIMUTH_LIMIT_DEG);
    assert.ok(Math.abs(monitor.elevationDeg) <= ERGONOMIC_ELEVATION_LIMIT_DEG);
    assert.ok(monitor.ppd > 80);
  }
  assert.match(container.innerHTML, /VS Code/);
  assert.doesNotMatch(container.innerHTML, /undefined|NaN/);

  demo.destroy();
  assert.equal(container.innerHTML, '');
  assert.equal(doc._headChildren.length, 1);
});
