// Blood Aura — Interactive 5-Monitor Virtual Desktop & 3D Tiling Spatial WM Demo.
// Standalone, zero-dependency, mountable ES module for the GitHub Pages site:
//   `mountMultiMonitorDeskDemo(containerEl, { world } = {})` renders an
//   obsidian-glass curved monitor desk with clickable / hoverable displays,
//   desk presets (2–5 monitors + add-monitor), host-OS window chrome,
//   four tiling algorithms, a master-ratio slider, monocle zoom and live
//   per-monitor bandwidth / Hz / PPD readouts.
//
// Pure helpers (`DESK_PRESETS`, `TILING_ALGORITHMS`, `HOST_OS_PROFILES`,
// `computeTiledLayout`, `routeCursorAcrossMonitors`,
// `allocateMonitorBitrates`, `createDeskState`, `buildDeskSnapshot`,
// `buildMultiMonitorMarkup`, `ensureMultiMonitorStyles`) are exported for Node
// tests and headless hosts. No DOM access happens at import time.

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const round = (value, places = 2) => {
  const f = 10 ** places;
  const rounded = Math.round(value * f) / f;
  return rounded === 0 ? 0 : rounded;
};
const finiteNumber = (value, fallback) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};
const degToRad = (deg) => (deg * Math.PI) / 180;
const radToDeg = (rad) => (rad * 180) / Math.PI;

const freezeArrayWithKeys = (items, keyOf) => {
  for (const item of items) items[keyOf(item)] = item;
  return Object.freeze(items);
};

// ─────────────────────────────────────────────────────────────────────────────
// 1. Constants, ergonomic arc & monitor catalog
// ─────────────────────────────────────────────────────────────────────────────

export const DEVICE_NAME = 'XREAL Aura';

/** Aura spatial-WM ergonomic envelope (all monitor & tile poses stay inside). */
export const ERGONOMIC_VIEW_DISTANCE_M = 1.4;
export const ERGONOMIC_AZIMUTH_LIMIT_DEG = 48;
export const ERGONOMIC_ELEVATION_LIMIT_DEG = 14;
export const ERGONOMIC_ARC_SWEEP_DEG = ERGONOMIC_AZIMUTH_LIMIT_DEG * 2;

/** Tiled-window pose envelope (curved cylinder arc in front of the viewer). */
export const TILE_AZIMUTH_SPAN_DEG = 76;
export const TILE_ELEVATION_SPAN_DEG = 18;

export const MIN_TILING_WINDOWS = 1;
export const MAX_TILING_WINDOWS = 12;
export const DEFAULT_WINDOW_COUNT = 4;

export const MIN_MASTER_RATIO = 0.35;
export const MAX_MASTER_RATIO = 0.75;
export const DEFAULT_MASTER_RATIO = 0.55;

export const MIN_DESK_MONITORS = 2;
export const MAX_DESK_MONITORS = 8;

export const DEFAULT_TOTAL_MBPS = 120;
export const MIN_TOTAL_MBPS = 20;
export const MAX_TOTAL_MBPS = 400;
export const FOCUS_BANDWIDTH_SHARE = 0.6;
export const FOCUS_REFRESH_HZ = 120;
export const PERIPHERAL_REFRESH_HZ = 60;
export const PERIPHERAL_LOW_POWER_HZ = 30;
export const PERIPHERAL_TEXT_MIN_MBPS = 8;

export const MULTIMONITOR_STYLE_ID = 'multimonitor-desk-demo-styles';
export const DEFAULT_PRESET_ID = 'PENTA_COMMAND_BRIDGE';
export const DEFAULT_ALGORITHM_ID = 'MASTER_STACK';
export const DEFAULT_HOST_OS_ID = 'macos';

/** Height of a monitor in inches derived from its diagonal + pixel aspect. */
export function computeMonitorWidthIn(diagonalIn, pixelWidth, pixelHeight) {
  const diag = Math.max(1, finiteNumber(diagonalIn, 27));
  const pw = Math.max(1, finiteNumber(pixelWidth, 1920));
  const ph = Math.max(1, finiteNumber(pixelHeight, 1080));
  return round((diag * pw) / Math.hypot(pw, ph), 2);
}

/** Horizontal pixels-per-degree for a panel at a given viewing distance. */
export function computeMonitorPpd(pixelWidth, pixelHeight, diagonalIn, viewingDistanceM = ERGONOMIC_VIEW_DISTANCE_M) {
  const pw = Math.max(1, finiteNumber(pixelWidth, 1920));
  const ph = Math.max(1, finiteNumber(pixelHeight, 1080));
  const diag = Math.max(1, finiteNumber(diagonalIn, 27));
  const dist = clamp(finiteNumber(viewingDistanceM, ERGONOMIC_VIEW_DISTANCE_M), 0.4, 4);
  const widthM = (diag * 0.0254 * pw) / Math.hypot(pw, ph);
  const fovDeg = 2 * radToDeg(Math.atan((widthM / 2) / dist));
  return round(pw / Math.max(1, fovDeg), 1);
}

function defineMonitor(spec = {}) {
  const pixelWidth = Math.round(clamp(finiteNumber(spec.pixelWidth, 2560), 320, 10240));
  const pixelHeight = Math.round(clamp(finiteNumber(spec.pixelHeight, 1440), 200, 8640));
  const diagonalIn = round(clamp(finiteNumber(spec.diagonalIn, 27), 10, 120), 1);
  const widthIn = computeMonitorWidthIn(diagonalIn, pixelWidth, pixelHeight);
  const heightIn = round((widthIn * pixelHeight) / pixelWidth, 2);
  const curveRadiusMm = Math.max(0, Math.round(finiteNumber(spec.curveRadiusMm, 0)));
  const azimuthDeg = round(clamp(finiteNumber(spec.azimuthDeg, 0), -ERGONOMIC_AZIMUTH_LIMIT_DEG, ERGONOMIC_AZIMUTH_LIMIT_DEG), 2);
  const elevationDeg = round(clamp(finiteNumber(spec.elevationDeg, 0), -ERGONOMIC_ELEVATION_LIMIT_DEG, ERGONOMIC_ELEVATION_LIMIT_DEG), 2);
  const radiusM = round(clamp(finiteNumber(spec.radiusM, ERGONOMIC_VIEW_DISTANCE_M), 0.6, 3.2), 3);
  const maxRefreshHz = round(clamp(finiteNumber(spec.maxRefreshHz, 120), 30, 480), 1);
  const ppd = computeMonitorPpd(pixelWidth, pixelHeight, diagonalIn, radiusM);
  return Object.freeze({
    id: String(spec.id || 'monitor'),
    label: String(spec.label || 'Display'),
    role: String(spec.role || 'aux'),
    diagonalIn,
    pixelWidth,
    pixelHeight,
    widthIn,
    heightIn,
    maxRefreshHz,
    curveRadiusMm,
    curved: curveRadiusMm > 0,
    azimuthDeg,
    elevationDeg,
    radiusM,
    ppd,
    surface: String(spec.surface || 'matte'),
  });
}

const DUAL_MONITORS = Object.freeze([
  defineMonitor({
    id: 'dual-left', label: 'Studio Reference', role: 'reference',
    diagonalIn: 32, pixelWidth: 3840, pixelHeight: 2160, maxRefreshHz: 120,
    curveRadiusMm: 0, azimuthDeg: -18, elevationDeg: 0, radiusM: 1.32, surface: 'matte',
  }),
  defineMonitor({
    id: 'dual-right', label: 'Studio Primary', role: 'primary',
    diagonalIn: 32, pixelWidth: 3840, pixelHeight: 2160, maxRefreshHz: 120,
    curveRadiusMm: 0, azimuthDeg: 18, elevationDeg: 2, radiusM: 1.26, surface: 'glossy',
  }),
]);

const TRIPLE_MONITORS = Object.freeze([
  defineMonitor({
    id: 'triple-left', label: 'Docs & Logs', role: 'reference',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 120,
    curveRadiusMm: 1500, azimuthDeg: -31, elevationDeg: 0, radiusM: 1.45, surface: 'matte',
  }),
  defineMonitor({
    id: 'triple-center', label: 'Primary IDE', role: 'primary',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 120,
    curveRadiusMm: 1500, azimuthDeg: 0, elevationDeg: 3, radiusM: 1.34, surface: 'glossy',
  }),
  defineMonitor({
    id: 'triple-right', label: 'Live Preview', role: 'preview',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 120,
    curveRadiusMm: 1500, azimuthDeg: 31, elevationDeg: 0, radiusM: 1.45, surface: 'matte',
  }),
]);

const QUAD_MONITORS = Object.freeze([
  defineMonitor({
    id: 'quad-watchlist', label: 'Watchlist', role: 'markets',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 165,
    curveRadiusMm: 1500, azimuthDeg: -36, elevationDeg: 6, radiusM: 1.48, surface: 'matte',
  }),
  defineMonitor({
    id: 'quad-book', label: 'Order Book', role: 'primary',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 165,
    curveRadiusMm: 1500, azimuthDeg: -12, elevationDeg: -1, radiusM: 1.36, surface: 'glossy',
  }),
  defineMonitor({
    id: 'quad-positions', label: 'Positions', role: 'markets',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 165,
    curveRadiusMm: 1500, azimuthDeg: 12, elevationDeg: -1, radiusM: 1.36, surface: 'glossy',
  }),
  defineMonitor({
    id: 'quad-news', label: 'News Tape', role: 'comms',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 165,
    curveRadiusMm: 1500, azimuthDeg: 36, elevationDeg: 6, radiusM: 1.48, surface: 'matte',
  }),
]);

const PENTA_MONITORS = Object.freeze([
  defineMonitor({
    id: 'penta-far-left', label: 'Telemetry', role: 'reference',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 120,
    curveRadiusMm: 1000, azimuthDeg: -45, elevationDeg: -1, radiusM: 1.5, surface: 'matte',
  }),
  defineMonitor({
    id: 'penta-mid-left', label: 'Code & Review', role: 'reference',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 120,
    curveRadiusMm: 1000, azimuthDeg: -23, elevationDeg: 1, radiusM: 1.4, surface: 'glossy',
  }),
  defineMonitor({
    id: 'penta-center', label: 'Command Center', role: 'primary',
    diagonalIn: 34, pixelWidth: 3440, pixelHeight: 1440, maxRefreshHz: 165,
    curveRadiusMm: 1500, azimuthDeg: 0, elevationDeg: 3, radiusM: 1.32, surface: 'glossy',
  }),
  defineMonitor({
    id: 'penta-mid-right', label: 'Comms & Calendar', role: 'comms',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 120,
    curveRadiusMm: 1000, azimuthDeg: 23, elevationDeg: 1, radiusM: 1.4, surface: 'glossy',
  }),
  defineMonitor({
    id: 'penta-far-right', label: 'Reference', role: 'reference',
    diagonalIn: 27, pixelWidth: 2560, pixelHeight: 1440, maxRefreshHz: 120,
    curveRadiusMm: 1000, azimuthDeg: 45, elevationDeg: -1, radiusM: 1.5, surface: 'matte',
  }),
]);

/**
 * Desk presets. Exposed as a frozen array that ALSO carries named keys
 * (`DESK_PRESETS.PENTA_COMMAND_BRIDGE`, etc.) for convenience.
 */
export const DESK_PRESETS = freezeArrayWithKeys([
  Object.freeze({
    id: 'DUAL_4K_STUDIO',
    key: 'dual',
    label: 'Dual 4K Studio',
    shortLabel: 'Dual 4K',
    shortSpec: '2 × 32″ 4K',
    tagline: '2 × 32″ 4K · flat twin studio pair',
    accent: '#38bdf8',
    focusIndex: 1,
    arcSpanDeg: 18,
    monitors: DUAL_MONITORS,
  }),
  Object.freeze({
    id: 'TRIPLE_DEV_PANORAMA',
    key: 'triple',
    label: 'Triple Dev Panorama',
    shortLabel: 'Triple Dev',
    shortSpec: '3 × 27″ QHD',
    tagline: '3 × 27″ QHD · 1500R panoramic dev wrap',
    accent: '#2dffb3',
    focusIndex: 1,
    arcSpanDeg: 31,
    monitors: TRIPLE_MONITORS,
  }),
  Object.freeze({
    id: 'QUAD_TRADER_WALL',
    key: 'quad',
    label: 'Quad Trader Wall',
    shortLabel: 'Quad Trader',
    shortSpec: '4 × 27″ QHD · 165 Hz',
    tagline: '4 × 27″ QHD 165 Hz · curved trader wall',
    accent: '#f5c451',
    focusIndex: 1,
    arcSpanDeg: 36,
    monitors: QUAD_MONITORS,
  }),
  Object.freeze({
    id: 'PENTA_COMMAND_BRIDGE',
    key: 'penta',
    label: 'Penta Command Bridge',
    shortLabel: 'Penta Bridge',
    shortSpec: '5 curved · 34″ + 4 × 27″',
    tagline: '5 curved displays · 34″ UWQHD helm + 4 × 27″ QHD',
    accent: '#ff2e58',
    focusIndex: 2,
    arcSpanDeg: 45,
    monitors: PENTA_MONITORS,
  }),
], (preset) => preset.id);

export const DESK_PRESET_IDS = Object.freeze(DESK_PRESETS.map((preset) => preset.id));

/** Host operating-system window-chrome personalities. */
export const HOST_OS_PROFILES = freezeArrayWithKeys([
  Object.freeze({
    id: 'macos', label: 'macOS', glyph: '⌘', controls: 'left', switcher: '⌘ + Tab',
    accent: '#38bdf8', styleName: 'Traffic lights · stage manager',
    apps: Object.freeze(['Xcode', 'Figma', 'Arc', 'Slack', 'Ghostty', 'Notes', 'Linear', 'Maps']),
  }),
  Object.freeze({
    id: 'linux', label: 'Linux', glyph: '🐧', controls: 'right', switcher: 'Super + Tab',
    accent: '#2dffb3', styleName: 'Tiling compositor · Wayland',
    apps: Object.freeze(['Neovim', 'Blender', 'Firefox', 'Signal', 'Kitty', 'Files', 'GIMP', 'Obsidian']),
  }),
  Object.freeze({
    id: 'windows', label: 'Windows', glyph: '⊞', controls: 'right', switcher: 'Alt + Tab',
    accent: '#f5c451', styleName: 'Snap layouts · Mica chrome',
    apps: Object.freeze(['VS Code', 'Terminal', 'Edge', 'Teams', 'Explorer', 'Notion', 'OBS', 'PowerToys']),
  }),
], (profile) => profile.id);

export const HOST_OS_IDS = Object.freeze(HOST_OS_PROFILES.map((profile) => profile.id));

/** Tiling algorithms. Frozen array that also carries named keys. */
export const TILING_ALGORITHMS = freezeArrayWithKeys([
  Object.freeze({
    id: 'MASTER_STACK', key: 'master_stack', label: 'Master Stack', shortLabel: 'Master Stack',
    glyph: '▍', shortSpec: '55% master · stacked side panes',
    description: 'Large master pane on the left, remaining panes stacked vertically on the right.',
  }),
  Object.freeze({
    id: 'BSP_SPLIT', key: 'bsp_split', label: 'BSP Split', shortLabel: 'BSP Split',
    glyph: '⊞', shortSpec: 'recursive binary split',
    description: 'Recursive binary space partition: first cut honours master ratio, deeper cuts halve the longer edge.',
  }),
  Object.freeze({
    id: 'PANORAMIC_COLUMNS', key: 'panoramic_columns', label: 'Panoramic Columns', shortLabel: 'Panorama',
    glyph: '▥', shortSpec: 'full-height columns · centre master',
    description: 'Full-height panoramic columns with a widened centre master column.',
  }),
  Object.freeze({
    id: 'GRID_AUTO', key: 'grid_auto', label: 'Auto Grid', shortLabel: 'Auto Grid',
    glyph: '▦', shortSpec: 'sqrt(n) grid · master bias',
    description: 'Responsive ceil(sqrt(n)) grid with a widened first column and stretched trailing row.',
  }),
], (algorithm) => algorithm.id);

export const TILING_ALGORITHM_IDS = Object.freeze(TILING_ALGORITHMS.map((algorithm) => algorithm.id));

export function findPreset(id) {
  if (id && typeof id === 'object' && id.id) id = id.id;
  const needle = String(id ?? '').trim().toLowerCase();
  if (!needle) return null;
  return DESK_PRESETS.find((preset) => (
    preset.id.toLowerCase() === needle || preset.key.toLowerCase() === needle || preset.label.toLowerCase() === needle
  )) || null;
}

export function normalizePresetId(value, fallback = DEFAULT_PRESET_ID) {
  return findPreset(value)?.id || findPreset(fallback)?.id || DEFAULT_PRESET_ID;
}

export function findAlgorithm(value) {
  if (value && typeof value === 'object' && value.id) value = value.id;
  const needle = String(value ?? '').trim().toLowerCase().replace(/[\s-]+/g, '_');
  if (!needle) return null;
  return TILING_ALGORITHMS.find((algorithm) => (
    algorithm.id.toLowerCase() === needle || algorithm.key === needle || algorithm.label.toLowerCase() === needle
  )) || null;
}

export function normalizeAlgorithm(value, fallback = DEFAULT_ALGORITHM_ID) {
  return findAlgorithm(value)?.id || findAlgorithm(fallback)?.id || DEFAULT_ALGORITHM_ID;
}

export function findHostOs(value) {
  if (value && typeof value === 'object' && value.id) value = value.id;
  const needle = String(value ?? '').trim().toLowerCase();
  if (!needle) return null;
  return HOST_OS_PROFILES.find((profile) => profile.id === needle || profile.label.toLowerCase() === needle) || null;
}

export function normalizeHostOs(value, fallback = DEFAULT_HOST_OS_ID) {
  return findHostOs(value)?.id || findHostOs(fallback)?.id || DEFAULT_HOST_OS_ID;
}

export function normalizeMasterRatio(value, fallback = DEFAULT_MASTER_RATIO) {
  const raw = finiteNumber(value, NaN);
  if (!Number.isFinite(raw)) {
    const fb = finiteNumber(fallback, DEFAULT_MASTER_RATIO);
    return round(clamp(fb, MIN_MASTER_RATIO, MAX_MASTER_RATIO), 2);
  }
  return round(clamp(raw, MIN_MASTER_RATIO, MAX_MASTER_RATIO), 2);
}

// ─────────────────────────────────────────────────────────────────────────────
// 2. Monitor placements — curved 3D cylinder poses inside Aura's ergonomic arc
// ─────────────────────────────────────────────────────────────────────────────

function resolveMonitorWidthM(monitor) {
  const widthIn = finiteNumber(monitor.widthIn, NaN);
  if (Number.isFinite(widthIn)) return widthIn * 0.0254;
  const pw = Math.max(1, finiteNumber(monitor.pixelWidth, 1920));
  const ph = Math.max(1, finiteNumber(monitor.pixelHeight, 1080));
  const diag = Math.max(1, finiteNumber(monitor.diagonalIn, 27));
  return (diag * 0.0254 * pw) / Math.hypot(pw, ph);
}

function resolveMonitorPpd(monitor, widthM, radiusM) {
  const explicit = finiteNumber(monitor.ppd, NaN);
  if (Number.isFinite(explicit) && explicit > 0) return round(explicit, 1);
  const pw = Math.max(1, finiteNumber(monitor.pixelWidth, 1920));
  const fovDeg = 2 * radToDeg(Math.atan((widthM / 2) / radiusM));
  return round(pw / Math.max(1, fovDeg), 1);
}

/**
 * Compute curved 3D cylinder placements for an ordered (left→right) monitor
 * list. Every pose is clamped into Aura's ergonomic arc.
 */
export function computeMonitorPoses(monitors) {
  if (!Array.isArray(monitors)) return [];
  return monitors.map((monitor, index) => {
    const input = monitor && typeof monitor === 'object' ? monitor : {};
    const pixelWidth = Math.max(1, Math.round(finiteNumber(input.pixelWidth, 1920)));
    const pixelHeight = Math.max(1, Math.round(finiteNumber(input.pixelHeight, 1080)));
    const widthM = resolveMonitorWidthM(input);
    const heightM = (widthM * pixelHeight) / pixelWidth;
    const rawAz = finiteNumber(input.azimuthDeg, 0);
    const rawEl = finiteNumber(input.elevationDeg, 0);
    const azimuthDeg = round(clamp(rawAz, -ERGONOMIC_AZIMUTH_LIMIT_DEG, ERGONOMIC_AZIMUTH_LIMIT_DEG), 2);
    const elevationDeg = round(clamp(rawEl, -ERGONOMIC_ELEVATION_LIMIT_DEG, ERGONOMIC_ELEVATION_LIMIT_DEG), 2);
    const radiusM = round(clamp(finiteNumber(input.radiusM, ERGONOMIC_VIEW_DISTANCE_M), 0.6, 3.2), 3);
    const curveRadiusMm = Math.max(0, finiteNumber(input.curveRadiusMm, input.curved ? 1500 : 0));
    const cylinderRadiusM = curveRadiusMm > 0 ? round(curveRadiusMm / 1000, 3) : null;
    const arcDeg = cylinderRadiusM
      ? round(2 * radToDeg(Math.asin(clamp(widthM / (2 * cylinderRadiusM), -1, 1))), 2)
      : 0;
    const fovDeg = round(2 * radToDeg(Math.atan((widthM / 2) / radiusM)), 2);
    const ppd = resolveMonitorPpd(input, widthM, radiusM);
    const azRad = degToRad(azimuthDeg);
    const elRad = degToRad(elevationDeg);
    const xM = round(radiusM * Math.sin(azRad) * Math.cos(elRad), 3);
    const yM = round(radiusM * Math.sin(elRad), 3);
    const zM = round(radiusM * Math.cos(azRad) * Math.cos(elRad), 3);
    const diagonalIn = finiteNumber(input.diagonalIn, round((Math.hypot(pixelWidth, pixelHeight) / pixelWidth) * (widthM / 0.0254), 1));
    return {
      index,
      id: String(input.id || `monitor-${index + 1}`),
      label: String(input.label || `Display ${index + 1}`),
      diagonalIn,
      pixelWidth,
      pixelHeight,
      widthIn: round(widthM / 0.0254, 2),
      heightIn: round(heightM / 0.0254, 2),
      widthM: round(widthM, 4),
      heightM: round(heightM, 4),
      maxRefreshHz: round(clamp(finiteNumber(input.maxRefreshHz, 120), 30, 480), 1),
      curveRadiusMm: Math.round(curveRadiusMm),
      cylinderRadiusM,
      curvature: cylinderRadiusM ? 'curved' : 'flat',
      curved: cylinderRadiusM !== null,
      arcDeg,
      fovDeg,
      ppd,
      azimuthDeg,
      elevationDeg,
      radiusM,
      yawDeg: round(-azimuthDeg, 2),
      pitchDeg: round(-elevationDeg, 2),
      xM,
      yM,
      zM,
      ergonomic: Math.abs(azimuthDeg) <= ERGONOMIC_AZIMUTH_LIMIT_DEG && Math.abs(elevationDeg) <= ERGONOMIC_ELEVATION_LIMIT_DEG,
      withinArc: Math.abs(rawAz) <= ERGONOMIC_AZIMUTH_LIMIT_DEG && Math.abs(rawEl) <= ERGONOMIC_ELEVATION_LIMIT_DEG,
      cylinder: {
        radiusM,
        arcDeg,
        azimuthDeg,
        elevationDeg,
        curveRadiusM: cylinderRadiusM,
        center: { xM, yM, zM },
      },
    };
  });
}

/** Build an auxiliary 27″ QHD 120 Hz curved display for `+ Add Monitor`. */
export function createAuxMonitor(sequence = 1, azimuthDeg = 0) {
  const n = Math.max(1, Math.round(finiteNumber(sequence, 1)));
  return defineMonitor({
    id: `aux-${n}`,
    label: `Aux Deck ${n}`,
    role: 'aux',
    diagonalIn: 27,
    pixelWidth: 2560,
    pixelHeight: 1440,
    maxRefreshHz: 120,
    curveRadiusMm: 1200,
    azimuthDeg,
    elevationDeg: 0,
    radiusM: 1.42,
    surface: 'matte',
  });
}

/** Evenly re-spread monitors across ±spanDeg inside the ergonomic arc. */
export function spreadMonitorAzimuths(monitors, spanDeg = 45) {
  if (!Array.isArray(monitors) || monitors.length === 0) return [];
  const count = monitors.length;
  const span = clamp(finiteNumber(spanDeg, 45), 0, ERGONOMIC_AZIMUTH_LIMIT_DEG);
  return monitors.map((monitor, index) => {
    const azimuthDeg = count === 1 ? 0 : round(-span + (2 * span * index) / (count - 1), 2);
    return { ...monitor, azimuthDeg };
  });
}

// ─────────────────────────────────────────────────────────────────────────────
// 3. Tiling algorithms — normalized [0..1] rects + curved 3D tile poses
// ─────────────────────────────────────────────────────────────────────────────

/** Axis-aligned overlap test with a small epsilon so touching panes don't count. */
export function rectsOverlap(a, b, epsilon = 1e-9) {
  if (!a || !b) return false;
  return (
    a.x < b.x + b.w - epsilon &&
    a.x + a.w > b.x + epsilon &&
    a.y < b.y + b.h - epsilon &&
    a.y + a.h > b.y + epsilon
  );
}

function makeRect(index, x, y, w, h) {
  return { index, x, y, w, h };
}

function tilePoses(rect) {
  const centerX = rect.x + rect.w / 2;
  const centerY = rect.y + rect.h / 2;
  const azimuthDeg = round((centerX - 0.5) * TILE_AZIMUTH_SPAN_DEG, 2);
  const elevationDeg = round((0.5 - centerY) * TILE_ELEVATION_SPAN_DEG, 2);
  const radiusM = round(ERGONOMIC_VIEW_DISTANCE_M - rect.w * 0.16, 3);
  const arcDeg = round(rect.w * TILE_AZIMUTH_SPAN_DEG * 0.92, 2);
  const yawDeg = round(-azimuthDeg, 2);
  const pitchDeg = round(-elevationDeg * 0.6, 2);
  const azRad = degToRad(azimuthDeg);
  const elRad = degToRad(elevationDeg);
  const xM = round(radiusM * Math.sin(azRad), 3);
  const yM = round(radiusM * Math.sin(elRad) * Math.cos(azRad), 3);
  const zM = round(radiusM * Math.cos(azRad) * Math.cos(elRad), 3);
  return {
    centerX: round(centerX, 4),
    centerY: round(centerY, 4),
    area: rect.w * rect.h,
    azimuthDeg,
    elevationDeg,
    radiusM,
    arcDeg,
    yawDeg,
    pitchDeg,
    xM,
    yM,
    zM,
    cylinder: {
      radiusM,
      arcDeg,
      azimuthDeg,
      elevationDeg,
      center: { xM, yM, zM },
    },
  };
}

function layoutMasterStack(n, ratio) {
  if (n === 1) return { rects: [makeRect(0, 0, 0, 1, 1)], masterIndex: 0 };
  const rects = [makeRect(0, 0, 0, ratio, 1)];
  const sideWidth = 1 - ratio;
  const stackCount = n - 1;
  const rowHeight = 1 / stackCount;
  for (let i = 0; i < stackCount; i += 1) {
    rects.push(makeRect(i + 1, ratio, i * rowHeight, sideWidth, rowHeight));
  }
  return { rects, masterIndex: 0 };
}

function layoutBspSplit(n, ratio) {
  if (n === 1) return { rects: [makeRect(0, 0, 0, 1, 1)], masterIndex: 0 };
  const rects = [];
  let nextIndex = 0;
  const subdivide = (rect, count, depth) => {
    if (count <= 1) {
      rects.push(makeRect(nextIndex, rect.x, rect.y, rect.w, rect.h));
      nextIndex += 1;
      return;
    }
    const share = depth === 0 ? ratio : 0.5;
    const firstCount = Math.min(count - 1, Math.max(1, Math.ceil(count * share)));
    const secondCount = count - firstCount;
    if (rect.w >= rect.h) {
      const firstW = rect.w * share;
      subdivide({ x: rect.x, y: rect.y, w: firstW, h: rect.h }, firstCount, depth + 1);
      subdivide({ x: rect.x + firstW, y: rect.y, w: rect.w - firstW, h: rect.h }, secondCount, depth + 1);
    } else {
      const firstH = rect.h * share;
      subdivide({ x: rect.x, y: rect.y, w: rect.w, h: firstH }, firstCount, depth + 1);
      subdivide({ x: rect.x, y: rect.y + firstH, w: rect.w, h: rect.h - firstH }, secondCount, depth + 1);
    }
  };
  subdivide({ x: 0, y: 0, w: 1, h: 1 }, n, 0);
  return { rects, masterIndex: 0 };
}

function layoutPanoramicColumns(n, ratio) {
  if (n === 1) return { rects: [makeRect(0, 0, 0, 1, 1)], masterIndex: 0 };
  const masterIndex = Math.floor((n - 1) / 2);
  const otherWidth = (1 - ratio) / (n - 1);
  const rects = [];
  let x = 0;
  for (let i = 0; i < n; i += 1) {
    const w = i === masterIndex ? ratio : otherWidth;
    rects.push(makeRect(i, x, 0, w, 1));
    x += w;
  }
  return { rects, masterIndex };
}

function layoutGridAuto(n, ratio) {
  if (n === 1) return { rects: [makeRect(0, 0, 0, 1, 1)], masterIndex: 0 };
  const cols = Math.ceil(Math.sqrt(n));
  const rows = Math.ceil(n / cols);
  const colWidths = cols === 1
    ? [1]
    : [ratio, ...Array.from({ length: cols - 1 }, () => (1 - ratio) / (cols - 1))];
  const colStarts = [];
  let cursor = 0;
  for (const width of colWidths) {
    colStarts.push(cursor);
    cursor += width;
  }
  const rowHeight = 1 / rows;
  const rects = [];
  for (let i = 0; i < n; i += 1) {
    const row = Math.floor(i / cols);
    const col = i % cols;
    const isTrailingRow = row === rows - 1;
    const itemsInRow = isTrailingRow ? n - row * cols : cols;
    const y = row * rowHeight;
    if (itemsInRow === cols) {
      rects.push(makeRect(i, colStarts[col], y, colWidths[col], rowHeight));
    } else if (itemsInRow === 1) {
      rects.push(makeRect(i, 0, y, 1, rowHeight));
    } else {
      const widths = itemsInRow === 1
        ? [1]
        : [ratio, ...Array.from({ length: itemsInRow - 1 }, () => (1 - ratio) / (itemsInRow - 1))];
      const startX = widths.slice(0, col).reduce((sum, width) => sum + width, 0);
      rects.push(makeRect(i, startX, y, widths[col], rowHeight));
    }
  }
  return { rects, masterIndex: 0 };
}

/**
 * Tile `windowCount` application windows using one of `TILING_ALGORITHMS`.
 * Returns non-overlapping normalized rects in [0..1]×[0..1], each with a
 * curved 3D cylinder pose (azimuth / elevation / radius / arc) inside Aura's
 * ergonomic arc.
 */
export function computeTiledLayout(windowCount, algorithm, masterRatio = DEFAULT_MASTER_RATIO) {
  const rawCount = Math.trunc(finiteNumber(windowCount, 0));
  const algo = findAlgorithm(algorithm) || TILING_ALGORITHMS[0];
  const ratio = normalizeMasterRatio(masterRatio);
  if (!Number.isFinite(rawCount) || rawCount <= 0) {
    return {
      algorithm: algo.id,
      algorithmLabel: algo.label,
      windowCount: 0,
      masterRatio: ratio,
      masterIndex: -1,
      rects: [],
      coverage: 0,
      overlapCount: 0,
      azimuthSpanDeg: TILE_AZIMUTH_SPAN_DEG,
      elevationSpanDeg: TILE_ELEVATION_SPAN_DEG,
    };
  }
  const n = Math.min(MAX_TILING_WINDOWS, rawCount);
  let built;
  if (algo.id === 'BSP_SPLIT') built = layoutBspSplit(n, ratio);
  else if (algo.id === 'PANORAMIC_COLUMNS') built = layoutPanoramicColumns(n, ratio);
  else if (algo.id === 'GRID_AUTO') built = layoutGridAuto(n, ratio);
  else built = layoutMasterStack(n, ratio);

  const rects = built.rects.map((rect, i) => {
    const index = rect.index ?? i;
    const posed = tilePoses(rect);
    return {
      index,
      x: rect.x,
      y: rect.y,
      w: rect.w,
      h: rect.h,
      isMaster: index === built.masterIndex,
      zone: index === built.masterIndex ? 'master' : 'support',
      ...posed,
    };
  });

  let overlapCount = 0;
  let coverage = 0;
  for (let i = 0; i < rects.length; i += 1) {
    coverage += rects[i].w * rects[i].h;
    for (let j = i + 1; j < rects.length; j += 1) {
      if (rectsOverlap(rects[i], rects[j])) overlapCount += 1;
    }
  }

  return {
    algorithm: algo.id,
    algorithmLabel: algo.label,
    windowCount: n,
    masterRatio: ratio,
    masterIndex: built.masterIndex,
    rects,
    coverage: round(coverage, 6),
    overlapCount,
    azimuthSpanDeg: TILE_AZIMUTH_SPAN_DEG,
    elevationSpanDeg: TILE_ELEVATION_SPAN_DEG,
  };
}

// ─────────────────────────────────────────────────────────────────────────────
// 4. Seamless edge-teleport cursor routing across adjacent monitors
// ─────────────────────────────────────────────────────────────────────────────

function monitorPixelHeight(monitor) {
  const h = finiteNumber(monitor?.pixelHeight, NaN);
  if (Number.isFinite(h) && h > 0) return h;
  const res = monitor?.resolution;
  if (Array.isArray(res) && Number.isFinite(Number(res[1])) && Number(res[1]) > 0) return Number(res[1]);
  const fallback = finiteNumber(monitor?.heightPx, 1080);
  return Math.max(1, Math.round(fallback));
}

function monitorPixelWidth(monitor) {
  const w = finiteNumber(monitor?.pixelWidth, NaN);
  if (Number.isFinite(w) && w > 0) return w;
  const res = monitor?.resolution;
  if (Array.isArray(res) && Number.isFinite(Number(res[0])) && Number(res[0]) > 0) return Number(res[0]);
  const fallback = finiteNumber(monitor?.widthPx, 1920);
  return Math.max(1, Math.round(fallback));
}

/**
 * Route a normalized cursor across an ordered strip of monitors. Reaching
 * xNorm ≥ 1 teleports to the next monitor's left edge; xNorm ≤ 0 teleports to
 * the previous monitor's right edge. Overshoot carries across as a residual
 * (multiple monitors if needed) and wraps cyclically. The Y ratio is preserved
 * verbatim and converted to each panel's own pixel row (Y-ratio normalization).
 */
export function routeCursorAcrossMonitors(monitors, activeIndex, xNorm, yNorm) {
  if (!Array.isArray(monitors) || monitors.length === 0) return null;
  const count = monitors.length;
  const safeX = finiteNumber(xNorm, 0.5);
  const safeY = clamp(finiteNumber(yNorm, 0.5), 0, 1);
  let sourceIndex = Math.trunc(finiteNumber(activeIndex, 0));
  sourceIndex = ((sourceIndex % count) + count) % count;

  const build = (targetIndex, outX, crossed, direction, hops, wrapped, edge) => {
    const source = monitors[sourceIndex] || {};
    const target = monitors[targetIndex] || {};
    const outY = round(clamp(safeY, 0, 1), 6);
    const targetPxW = monitorPixelWidth(target);
    const targetPxH = monitorPixelHeight(target);
    const sourcePxW = monitorPixelWidth(source);
    const sourcePxH = monitorPixelHeight(source);
    return {
      activeIndex: targetIndex,
      previousIndex: sourceIndex,
      monitorId: target.id ?? null,
      fromMonitorId: source.id ?? null,
      crossed,
      direction,
      edge,
      hops,
      wrapped,
      xNorm: round(outX, 6),
      yNorm: outY,
      yRatio: outY,
      sourcePixelX: Math.round(clamp(safeX, 0, 1) * sourcePxW),
      sourcePixelY: Math.round(clamp(safeY, 0, 1) * sourcePxH),
      targetPixelX: Math.round(clamp(outX, 0, 1) * targetPxW),
      targetPixelY: Math.round(outY * targetPxH),
      sourcePixelHeight: sourcePxH,
      targetPixelHeight: targetPxH,
    };
  };

  // Strictly inside the active monitor: no edge crossing.
  if (safeX > 0 && safeX < 1) {
    return build(sourceIndex, safeX, false, 'none', 0, false, null);
  }

  if (safeX >= 1) {
    const travel = safeX - 1;
    const hops = 1 + Math.floor(travel);
    const residual = travel - Math.floor(travel);
    const rawTarget = sourceIndex + hops;
    const wrapped = rawTarget >= count || rawTarget < 0;
    const targetIndex = ((rawTarget % count) + count) % count;
    return build(targetIndex, residual, true, 'right', hops, wrapped, 'right');
  }

  // safeX <= 0 → hop left, landing from the right edge inward.
  const travel = -safeX;
  const hops = 1 + Math.floor(travel);
  const residual = travel - Math.floor(travel);
  const outX = 1 - residual;
  const rawTarget = sourceIndex - hops;
  const wrapped = rawTarget < 0 || rawTarget >= count;
  const targetIndex = ((rawTarget % count) + count) % count;
  return build(targetIndex, outX, true, 'left', hops, wrapped, 'left');
}

// ─────────────────────────────────────────────────────────────────────────────
// 5. Bandwidth allocation — 60% gaze pipe @120 Hz, static-text peripherals
// ─────────────────────────────────────────────────────────────────────────────

export function normalizeTotalMbps(value, fallback = DEFAULT_TOTAL_MBPS) {
  const raw = finiteNumber(value, NaN);
  if (!Number.isFinite(raw)) {
    return round(clamp(finiteNumber(fallback, DEFAULT_TOTAL_MBPS), MIN_TOTAL_MBPS, MAX_TOTAL_MBPS), 2);
  }
  return round(clamp(raw, MIN_TOTAL_MBPS, MAX_TOTAL_MBPS), 2);
}

/**
 * Split the Aura link budget across monitors. The focused/gazed display gets
 * 60% of `totalMbps` and a 120 Hz motion clock; peripheral panels share the
 * remaining 40% at crisp static-text rates (4:4:4, 1:1 pixels, 60 Hz or 30 Hz
 * when their slice drops below 8 Mbps).
 */
export function allocateMonitorBitrates(monitors, focusedIndex, totalMbps = DEFAULT_TOTAL_MBPS) {
  const total = normalizeTotalMbps(totalMbps);
  if (!Array.isArray(monitors) || monitors.length === 0) {
    return {
      totalMbps: total,
      focusedIndex: -1,
      focusedMbps: 0,
      peripheralMbps: 0,
      focusedShare: 0,
      peripheralShare: 0,
      totalAssigned: 0,
      allocations: [],
    };
  }
  const count = monitors.length;
  let fi = Math.trunc(finiteNumber(focusedIndex, 0));
  fi = ((fi % count) + count) % count;
  const focusedShare = count === 1 ? 1 : FOCUS_BANDWIDTH_SHARE;
  const peripheralShare = count === 1 ? 0 : (1 - FOCUS_BANDWIDTH_SHARE) / (count - 1);
  const exact = monitors.map((_, index) => (index === fi ? total * focusedShare : total * peripheralShare));
  const rounded = exact.map((value) => round(value, 2));
  let otherSum = 0;
  for (let i = 0; i < count; i += 1) if (i !== fi) otherSum += rounded[i];
  rounded[fi] = round(total - otherSum, 2);

  const allocations = monitors.map((monitor, index) => {
    const focused = index === fi;
    const panelMaxHz = round(clamp(finiteNumber(monitor?.maxRefreshHz, FOCUS_REFRESH_HZ), 30, 480), 1);
    const ppd = resolveMonitorPpd(monitor || {}, resolveMonitorWidthM(monitor || {}), ERGONOMIC_VIEW_DISTANCE_M);
    const target = rounded[index];
    let refreshHz;
    if (focused) {
      refreshHz = Math.min(FOCUS_REFRESH_HZ, panelMaxHz);
    } else {
      const desired = target >= PERIPHERAL_TEXT_MIN_MBPS ? PERIPHERAL_REFRESH_HZ : PERIPHERAL_LOW_POWER_HZ;
      refreshHz = Math.min(desired, panelMaxHz);
    }
    const share = focused ? focusedShare : peripheralShare;
    return {
      index,
      id: String(monitor?.id ?? `monitor-${index + 1}`),
      label: String(monitor?.label ?? `Display ${index + 1}`),
      focused,
      share: round(share, 4),
      targetMbps: target,
      percentOfTotal: round(total > 0 ? (target / total) * 100 : 0, 1),
      refreshHz,
      panelMaxHz,
      mode: focused ? 'gaze-focus' : (refreshHz <= PERIPHERAL_LOW_POWER_HZ ? 'static-text-low' : 'static-text'),
      bandwidthTier: focused ? 'gaze' : (refreshHz <= PERIPHERAL_LOW_POWER_HZ ? 'text-lite' : 'static-text'),
      codec: focused ? 'AV1 10-bit 4:4:4' : 'AV1 10-bit RGB',
      chroma: '4:4:4',
      textProfile: focused ? 'motion + text' : 'crisp static text · 1:1 pixels',
      priority: focused ? 'gaze' : 'static-text',
      crispText: true,
      lowLatency: focused,
      sharpen: focused ? 0 : 0.15,
      ppd,
      effectivePpd: ppd,
      staticTextRate: focused ? null : `${refreshHz} Hz`,
    };
  });

  const focusedMbps = rounded[fi];
  const totalAssigned = round(rounded.reduce((sum, value) => sum + value, 0), 2);
  return {
    totalMbps: total,
    focusedIndex: fi,
    focusedMbps,
    peripheralMbps: round(total - focusedMbps, 2),
    focusedShare: round(focusedShare, 4),
    peripheralShare: round(peripheralShare, 4),
    totalAssigned,
    allocations,
  };
}

// ─────────────────────────────────────────────────────────────────────────────
// 6. Desk state & snapshot
// ─────────────────────────────────────────────────────────────────────────────

export function createDeskState(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const preset = findPreset(opts.presetId) || findPreset(DEFAULT_PRESET_ID);
  const algorithm = findAlgorithm(opts.algorithm)?.id || DEFAULT_ALGORITHM_ID;
  const masterRatio = normalizeMasterRatio(opts.masterRatio, DEFAULT_MASTER_RATIO);
  const hostOs = normalizeHostOs(opts.hostOs ?? opts.os, DEFAULT_HOST_OS_ID);
  const windowCount = Math.round(clamp(
    finiteNumber(opts.windowCount, DEFAULT_WINDOW_COUNT),
    MIN_TILING_WINDOWS,
    MAX_TILING_WINDOWS,
  ));
  const monitors = preset.monitors.map((monitor) => ({ ...monitor }));
  const rawFocus = Number.isFinite(Number(opts.focusedIndex))
    ? Math.trunc(Number(opts.focusedIndex))
    : preset.focusIndex;
  const focusedIndex = ((rawFocus % monitors.length) + monitors.length) % monitors.length;
  return {
    presetId: preset.id,
    algorithm,
    masterRatio,
    hostOs,
    windowCount,
    focusedIndex,
    monocle: Boolean(opts.monocle),
    totalMbps: normalizeTotalMbps(opts.totalMbps, DEFAULT_TOTAL_MBPS),
    monitors,
  };
}

/** Build a fully derived, JSON-serializable snapshot of the desk. */
export function buildDeskSnapshot(state) {
  const input = state && typeof state === 'object' ? state : {};
  const preset = findPreset(input.presetId) || findPreset(DEFAULT_PRESET_ID);
  const algorithm = findAlgorithm(input.algorithm) || TILING_ALGORITHMS[0];
  const osProfile = findHostOs(input.hostOs) || findHostOs(DEFAULT_HOST_OS_ID);
  const masterRatio = normalizeMasterRatio(input.masterRatio, DEFAULT_MASTER_RATIO);
  const windowCount = Math.round(clamp(
    finiteNumber(input.windowCount, DEFAULT_WINDOW_COUNT),
    MIN_TILING_WINDOWS,
    MAX_TILING_WINDOWS,
  ));
  const totalMbps = normalizeTotalMbps(input.totalMbps, DEFAULT_TOTAL_MBPS);
  const baseMonitors = Array.isArray(input.monitors) && input.monitors.length > 0
    ? input.monitors
    : preset.monitors;
  const count = baseMonitors.length;
  let focusedIndex = Math.trunc(finiteNumber(input.focusedIndex, preset.focusIndex));
  focusedIndex = ((focusedIndex % count) + count) % count;

  const poses = computeMonitorPoses(baseMonitors);
  const allocationResult = allocateMonitorBitrates(baseMonitors, focusedIndex, totalMbps);
  const layout = computeTiledLayout(windowCount, algorithm.id, masterRatio);

  const monitors = baseMonitors.map((monitor, index) => {
    const pose = poses[index];
    const allocation = allocationResult.allocations[index];
    const azimuthRad = degToRad(pose.azimuthDeg);
    const cosAz = Math.cos(azimuthRad);
    const cardFlex = round(clamp((pose.widthM * cosAz) / 0.6, 0.62, 1.9), 2);
    const diagIn = finiteNumber(monitor.diagonalIn, pose.diagonalIn);
    return {
      ...monitor,
      ...pose,
      diagonalIn: round(diagIn, 1),
      focused: index === focusedIndex,
      allocation,
      bitrateMbps: allocation.targetMbps,
      share: allocation.share,
      streamHz: allocation.refreshHz,
      mode: allocation.mode,
      crispText: allocation.crispText,
      cardFlex,
    };
  });

  const focusedMonitor = monitors[focusedIndex];
  const azimuths = monitors.map((monitor) => monitor.azimuthDeg);
  const elevations = monitors.map((monitor) => monitor.elevationDeg);
  const radii = monitors.map((monitor) => monitor.radiusM);
  const seam = routeCursorAcrossMonitors(monitors, focusedIndex, 1, 0.34);

  return {
    presetId: preset.id,
    presetLabel: preset.label,
    presetShortLabel: preset.shortLabel,
    presetTagline: preset.tagline,
    presetAccent: preset.accent,
    algorithm: algorithm.id,
    algorithmLabel: algorithm.label,
    algorithmDescription: algorithm.description,
    masterRatio,
    hostOs: osProfile.id,
    hostOsLabel: osProfile.label,
    hostOsProfile: osProfile,
    windowCount,
    focusedIndex,
    monocle: Boolean(input.monocle),
    totalMbps,
    monitorCount: count,
    monitors,
    focusedMonitor,
    layout,
    allocations: allocationResult.allocations,
    bandwidth: {
      totalMbps,
      focusedIndex,
      focusedId: focusedMonitor.id,
      focusedLabel: focusedMonitor.label,
      focusedMbps: allocationResult.focusedMbps,
      peripheralMbps: allocationResult.peripheralMbps,
      peripheralEachMbps: count > 1 ? round(allocationResult.peripheralMbps / (count - 1), 2) : 0,
      focusedShare: allocationResult.focusedShare,
      peripheralShare: allocationResult.peripheralShare,
      focusedRefreshHz: focusedMonitor.streamHz,
      focusedPpd: focusedMonitor.allocation.ppd,
      totalAssigned: allocationResult.totalAssigned,
    },
    arc: {
      azimuthSpanDeg: round(Math.max(...azimuths) - Math.min(...azimuths), 2),
      elevationSpanDeg: round(Math.max(...elevations) - Math.min(...elevations), 2),
      radiusMinM: Math.min(...radii),
      radiusMaxM: Math.max(...radii),
      curvedCount: monitors.filter((monitor) => monitor.curved).length,
      sweepLimitDeg: ERGONOMIC_ARC_SWEEP_DEG,
    },
    seam,
    canAddMonitor: count < MAX_DESK_MONITORS,
    canRemoveWindow: windowCount > MIN_TILING_WINDOWS,
    canAddWindow: windowCount < MAX_TILING_WINDOWS,
  };
}

// ─────────────────────────────────────────────────────────────────────────────
// 7. Formatting helpers & markup
// ─────────────────────────────────────────────────────────────────────────────

export function formatMbps(value) {
  const n = finiteNumber(value, 0);
  return `${n.toFixed(1)} Mbps`;
}

export function formatPpd(value) {
  const n = finiteNumber(value, 0);
  return `${Math.round(n)} PPD`;
}

export function formatSharePct(share) {
  return `${Math.round(finiteNumber(share, 0) * 100)}%`;
}

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
  }[ch]));
}

function renderMonitorCard(monitor, snapshot, index, osProfile) {
  const allocation = monitor.allocation || snapshot.allocations[index];
  const focused = Boolean(monitor.focused);
  const dimmed = snapshot.monocle && !focused;
  const apps = osProfile.apps;
  const primaryApp = apps[index % apps.length];
  const secondaryApp = apps[(index + 2) % apps.length];
  const tertiaryApp = apps[(index + 4) % apps.length];
  const azNum = round(monitor.azimuthDeg, 2);
  const elNum = round(monitor.elevationDeg, 2);
  const fillPct = clamp(allocation.share * 100, 0, 100);
  const modeLabel = allocation.mode === 'gaze-focus'
    ? 'GAZE FOCUS'
    : `STATIC TEXT · ${allocation.refreshHz}Hz`;
  const classes = [
    'mm-monitor',
    monitor.curved ? 'is-curved' : 'is-flat',
    focused ? 'is-focused' : 'is-peripheral',
    dimmed ? 'is-dimmed' : '',
  ].filter(Boolean).join(' ');
  const spec = `${Math.round(monitor.diagonalIn)}″ · ${monitor.pixelWidth}×${monitor.pixelHeight} · ${monitor.curved ? `${monitor.curveRadiusMm}R curved` : 'flat'}`;
  const aria = `${monitor.label}, ${monitor.pixelWidth} by ${monitor.pixelHeight}, ${monitor.curved ? 'curved' : 'flat'}, ${formatMbps(allocation.targetMbps)} at ${allocation.refreshHz} hertz, ${Math.round(allocation.ppd)} pixels per degree${focused ? ', focused' : ''}. Focus this display.`;
  return `
    <button type="button" class="${classes}" data-mm-action="focus-monitor" data-mm-monitor="${index}" data-mm-monitor-id="${escapeHtml(monitor.id)}" data-mm-mode="${escapeHtml(allocation.mode)}" data-mm-focused="${focused}" aria-pressed="${focused}" aria-label="${escapeHtml(aria)}" style="--mm-index:${index};--mm-az:${azNum};--mm-el:${elNum};--mm-flex:${monitor.cardFlex ?? 1};--mm-accent:${escapeHtml(snapshot.presetAccent)};">
      <span class="mm-monitor-bezel">
        <span class="mm-monitor-screen">
          <span class="mm-screen-top">
            <span class="mm-dots${osProfile.controls === 'left' ? ' is-left' : ' is-right'}" aria-hidden="true"><i></i><i></i><i></i></span>
            <span class="mm-screen-title">${escapeHtml(primaryApp)}</span>
            <span class="mm-screen-os">${escapeHtml(osProfile.label)}</span>
          </span>
          <span class="mm-screen-windows" aria-hidden="true">
            <span class="mm-win mm-win-wide">${escapeHtml(monitor.label)}</span>
            <span class="mm-win">${escapeHtml(secondaryApp)}</span>
            <span class="mm-win">${escapeHtml(tertiaryApp)}</span>
          </span>
          <span class="mm-screen-hud">
            <span class="mm-hud-dot" aria-hidden="true"></span>
            <b data-mm-monitor-bitrate>${allocation.targetMbps.toFixed(1)}</b>
            <span class="mm-hud-unit">Mbps</span>
            <span class="mm-hud-sep">·</span>
            <b data-mm-monitor-hz>${allocation.refreshHz}</b>
            <span class="mm-hud-unit">Hz</span>
          </span>
          <span class="mm-screen-bar" aria-hidden="true"><i data-mm-monitor-fill style="width:${fillPct.toFixed(1)}%"></i></span>
        </span>
      </span>
      <span class="mm-monitor-meta">
        <span class="mm-monitor-name">${escapeHtml(monitor.label)}<em>${focused ? 'GAZE' : `M${index + 1}`}</em></span>
        <span class="mm-monitor-spec">${escapeHtml(spec)}</span>
        <span class="mm-monitor-tags">
          <span class="mm-tag mm-tag-mode" data-mm-monitor-mode>${escapeHtml(modeLabel)}</span>
          <span class="mm-tag" data-mm-monitor-ppd>${Math.round(allocation.ppd)} PPD</span>
        </span>
      </span>
    </button>`;
}

export function renderLayoutTiles(layout) {
  if (!layout || !Array.isArray(layout.rects) || layout.rects.length === 0) {
    return '<span class="mm-layout-empty">No windows tiled</span>';
  }
  return layout.rects.map((rect) => {
    const style = `left:${(rect.x * 100).toFixed(2)}%;top:${(rect.y * 100).toFixed(2)}%;width:${(rect.w * 100).toFixed(2)}%;height:${(rect.h * 100).toFixed(2)}%`;
    return `<span class="mm-layout-tile${rect.isMaster ? ' is-master' : ''}" style="${style}" data-mm-tile="${rect.index}"><b>${rect.index + 1}</b>${rect.isMaster ? '<em>M</em>' : ''}</span>`;
  }).join('');
}

/**
 * Pure HTML renderer for the multi-monitor desk shell. Accepts a snapshot from
 * `buildDeskSnapshot` (or a raw state from `createDeskState`).
 */
export function buildMultiMonitorMarkup(snapshotInput, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const needsBuild = !snapshotInput
    || typeof snapshotInput !== 'object'
    || !snapshotInput.layout
    || !Array.isArray(snapshotInput.allocations)
    || !snapshotInput.bandwidth;
  const snapshot = needsBuild ? buildDeskSnapshot(snapshotInput || {}) : snapshotInput;
  const osProfile = snapshot.hostOsProfile || findHostOs(snapshot.hostOs) || HOST_OS_PROFILES[0];
  const activePreset = findPreset(snapshot.presetId) || DESK_PRESETS[0];
  const activeAlgorithm = findAlgorithm(snapshot.algorithm) || TILING_ALGORITHMS[0];
  const bw = snapshot.bandwidth;
  const count = snapshot.monitorCount;
  const ratioPct = Math.round(snapshot.masterRatio * 100);
  const peripheralEachText = count > 1
    ? `${count - 1} × ${formatMbps(bw.peripheralEachMbps)}`
    : 'single display';
  const ppds = snapshot.monitors.map((monitor) => monitor.allocation.ppd);
  const ppdMin = Math.round(Math.min(...ppds));
  const ppdMax = Math.round(Math.max(...ppds));
  const seam = snapshot.seam;
  const seamText = seam
    ? `Seam teleport ${seam.fromMonitorId} → ${seam.monitorId} · y ${Math.round(seam.yRatio * 100)}% preserved · row ${seam.targetPixelY}px on target`
    : 'Seam teleport armed';

  const presetPills = DESK_PRESETS.map((preset) => {
    const active = preset.id === snapshot.presetId;
    return `<button type="button" class="mm-pill mm-pill-preset${active ? ' is-active' : ''}" data-mm-action="set-preset" data-mm-preset="${preset.id}" aria-pressed="${active}" title="${escapeHtml(preset.tagline)}">
      <span class="mm-pill-glyph" style="color:${preset.accent}">◆</span>
      <span class="mm-pill-copy"><b>${escapeHtml(preset.shortLabel)}</b><small>${escapeHtml(preset.shortSpec)}</small></span>
    </button>`;
  }).join('');

  const algorithmPills = TILING_ALGORITHMS.map((algorithm) => {
    const active = algorithm.id === snapshot.algorithm;
    return `<button type="button" class="mm-pill mm-pill-algo${active ? ' is-active' : ''}" data-mm-action="set-algorithm" data-mm-algorithm="${algorithm.id}" aria-pressed="${active}" title="${escapeHtml(algorithm.description)}">
      <span class="mm-pill-glyph">${algorithm.glyph}</span>
      <span class="mm-pill-copy"><b>${escapeHtml(algorithm.shortLabel)}</b><small>${escapeHtml(algorithm.shortSpec)}</small></span>
    </button>`;
  }).join('');

  const osPills = HOST_OS_PROFILES.map((profile) => {
    const active = profile.id === snapshot.hostOs;
    return `<button type="button" class="mm-pill mm-pill-os${active ? ' is-active' : ''}" data-mm-action="set-os" data-mm-os="${profile.id}" aria-pressed="${active}" title="${escapeHtml(profile.styleName)}">
      <span class="mm-pill-glyph">${profile.glyph}</span>
      <span class="mm-pill-copy"><b>${escapeHtml(profile.label)}</b><small>${escapeHtml(profile.switcher)}</small></span>
    </button>`;
  }).join('');

  const monitorCards = snapshot.monitors.map((monitor, index) => renderMonitorCard(monitor, snapshot, index, osProfile)).join('');
  const cardsClass = `mm-monitors${snapshot.monocle ? ' is-monocle' : ''}`;
  const rootClasses = ['mm-demo', snapshot.monocle ? 'is-monocle' : '', opts.reducedMotion ? 'is-reduced-motion' : ''].filter(Boolean).join(' ');

  return `
  <section class="${rootClasses}" data-mm-root data-mm-preset="${snapshot.presetId}" data-mm-algorithm="${snapshot.algorithm}" data-mm-os="${snapshot.hostOs}" data-mm-focused="${snapshot.focusedIndex}" data-mm-monocle="${snapshot.monocle}" data-mm-reduced-motion="${opts.reducedMotion ? 'true' : 'false'}" data-mm-accent="${escapeHtml(snapshot.presetAccent)}" style="--mm-accent:${escapeHtml(snapshot.presetAccent)};--mm-os-accent:${escapeHtml(osProfile.accent)};" aria-label="Interactive multi-monitor virtual desktop and 3D tiling window manager demo">
    <header class="mm-head">
      <div class="mm-head-copy">
        <span class="mm-kicker">WAVE 8 · SPATIAL WORKSPACE</span>
        <h3 class="mm-title">Multi-Monitor Virtual Desktop <em>&amp;</em> 3D Tiling WM</h3>
        <p class="mm-sub">Up to eight curved virtual displays anchored inside XREAL Aura's ergonomic arc. Hover or click a display to gaze-focus it: 60% of the ${formatMbps(bw.totalMbps)} link snaps to 120 Hz while peripheral panels hold crisp static-text rates. Cursor seams teleport with Y-ratio normalization.</p>
      </div>
      <div class="mm-readouts">
        <div class="mm-readout mm-readout-primary">
          <span class="mm-readout-label">Gaze pipe</span>
          <strong class="mm-readout-value" data-mm-readout-bandwidth>${formatMbps(bw.focusedMbps)} · ${bw.focusedRefreshHz} Hz</strong>
          <span class="mm-readout-note" data-mm-readout-share>${formatSharePct(bw.focusedShare)} of ${formatMbps(bw.totalMbps)} · ${escapeHtml(peripheralEachText)}</span>
        </div>
        <div class="mm-readout">
          <span class="mm-readout-label">Angular density</span>
          <strong class="mm-readout-value" data-mm-readout-ppd>${formatPpd(bw.focusedPpd)} · 4:4:4</strong>
          <span class="mm-readout-note" data-mm-readout-ppd-note>panels ${ppdMin}–${ppdMax} PPD</span>
        </div>
        <div class="mm-readout">
          <span class="mm-readout-label">Ergonomic arc</span>
          <strong class="mm-readout-value" data-mm-readout-arc>${snapshot.arc.azimuthSpanDeg.toFixed(0)}° sweep · ${snapshot.arc.curvedCount}/${count} curved</strong>
          <span class="mm-readout-note" data-mm-readout-focus>focused · ${escapeHtml(snapshot.focusedMonitor.label)}</span>
        </div>
      </div>
    </header>

    <div class="mm-toolbar">
      <div class="mm-control-block">
        <span class="mm-control-label">Desk Preset</span>
        <div class="mm-pills" role="group" aria-label="Multi-monitor desk presets">${presetPills}</div>
      </div>
      <div class="mm-control-block">
        <span class="mm-control-label">Tiling Algorithm</span>
        <div class="mm-pills" role="group" aria-label="Tiling algorithms">${algorithmPills}</div>
      </div>
      <div class="mm-control-block mm-control-block-os">
        <span class="mm-control-label">Host OS</span>
        <div class="mm-pills" role="group" aria-label="Host operating system switcher">${osPills}</div>
      </div>
    </div>

    <div class="mm-stage-wrap">
      <div class="mm-stage" data-mm-stage>
        <div class="mm-stage-glow" aria-hidden="true"></div>
        <div class="mm-arc" aria-hidden="true"><span></span></div>
        <div class="${cardsClass}" data-mm-monitors role="group" aria-label="${count} virtual monitors in Aura's ergonomic arc">${monitorCards}</div>
        <div class="mm-stage-floor" aria-hidden="true"></div>
      </div>
      <aside class="mm-side" aria-label="Desk controls">
        <div class="mm-panel">
          <div class="mm-panel-head">
            <span class="mm-control-label">Master Pane Ratio</span>
            <output class="mm-ratio-value" data-mm-ratio-value>${ratioPct}%</output>
          </div>
          <input type="range" class="mm-range" data-mm-ratio min="${MIN_MASTER_RATIO}" max="${MAX_MASTER_RATIO}" step="0.01" value="${snapshot.masterRatio}" aria-label="Master pane ratio">
          <div class="mm-range-scale"><span>${Math.round(MIN_MASTER_RATIO * 100)}%</span><span>${Math.round(DEFAULT_MASTER_RATIO * 100)}%</span><span>${Math.round(MAX_MASTER_RATIO * 100)}%</span></div>
        </div>
        <div class="mm-panel">
          <div class="mm-panel-head">
            <span class="mm-control-label">Tiled Windows</span>
            <span class="mm-stepper">
              <button type="button" class="mm-step-btn" data-mm-action="windows-dec" aria-label="Remove one tiled window"${snapshot.canRemoveWindow ? '' : ' disabled'}>−</button>
              <span class="mm-step-value" data-mm-window-count>${snapshot.windowCount} panes</span>
              <button type="button" class="mm-step-btn" data-mm-action="windows-inc" aria-label="Add one tiled window"${snapshot.canAddWindow ? '' : ' disabled'}>+</button>
            </span>
          </div>
          <div class="mm-preview-head">
            <span data-mm-layout-label>${escapeHtml(activeAlgorithm.label)} · ${snapshot.windowCount} panes</span>
            <span>${Math.round(snapshot.layout.coverage * 100)}% fill</span>
          </div>
          <div class="mm-layout-grid" data-mm-layout-preview role="img" aria-label="${escapeHtml(activeAlgorithm.label)} tiling preview with ${snapshot.windowCount} panes">${renderLayoutTiles(snapshot.layout)}</div>
        </div>
        <div class="mm-panel mm-panel-actions">
          <button type="button" class="mm-btn mm-btn-add" data-mm-action="add-monitor"${snapshot.canAddMonitor ? '' : ' disabled'}>
            <span class="mm-btn-glyph">+</span>
            <span class="mm-btn-copy"><b>Add Monitor</b><small>${count}/${MAX_DESK_MONITORS} displays${snapshot.canAddMonitor ? '' : ' · desk full'}</small></span>
          </button>
          <button type="button" class="mm-btn mm-btn-monocle${snapshot.monocle ? ' is-on' : ''}" data-mm-action="toggle-monocle" aria-pressed="${snapshot.monocle}">
            <span class="mm-btn-glyph">◎</span>
            <span class="mm-btn-copy"><b data-mm-monocle-label>Monocle Zoom: ${snapshot.monocle ? 'ON' : 'OFF'}</b><small>${snapshot.monocle ? 'single display · others dimmed' : 'expand the gazed display'}</small></span>
          </button>
        </div>
        <div class="mm-panel mm-panel-os">
          <span class="mm-control-label">Window Chrome</span>
          <p class="mm-os-note" data-mm-os-note><b>${escapeHtml(osProfile.label)}</b> · ${escapeHtml(osProfile.styleName)} · <span>${escapeHtml(osProfile.controls === 'left' ? 'controls left' : 'controls right')}</span></p>
        </div>
      </aside>
    </div>

    <footer class="mm-footer">
      <p class="mm-summary" data-mm-summary>${escapeHtml(snapshot.focusedMonitor.label)} · ${escapeHtml(activeAlgorithm.label)} @ ${ratioPct}% master · ${snapshot.windowCount} windows tiled · ${escapeHtml(osProfile.label)} chrome · ${escapeHtml(activePreset.tagline)}</p>
      <p class="mm-seam" data-mm-seam>${escapeHtml(seamText)}</p>
    </footer>
  </section>`;
}

// ─────────────────────────────────────────────────────────────────────────────
// 8. Scoped obsidian-glass stylesheet (injected once)
// ─────────────────────────────────────────────────────────────────────────────

export const MULTIMONITOR_CSS = `
.mm-demo {
  --mm-bg: #06060d;
  --mm-panel: rgba(13, 14, 25, 0.88);
  --mm-line: rgba(255, 255, 255, 0.1);
  --mm-ink: var(--ink, #f8f6fb);
  --mm-muted: var(--muted, #a39fb0);
  --mm-crimson: #ff2e58;
  --mm-cyan: #38bdf8;
  --mm-gold: #f5c451;
  --mm-mint: #2dffb3;
  --mm-accent: #ff2e58;
  --mm-os-accent: #38bdf8;
  position: relative;
  isolation: isolate;
  overflow: hidden;
  margin: clamp(24px, 4vw, 48px) 0;
  padding: clamp(16px, 3vw, 34px);
  color: var(--mm-ink);
  font-family: var(--font-ui, "Inter", system-ui, sans-serif);
  border-radius: var(--radius-xl, 34px);
  border: 1px solid var(--mm-line);
  background:
    radial-gradient(110% 75% at 0% 0%, rgba(255, 46, 88, 0.14), transparent 52%),
    radial-gradient(95% 75% at 100% 0%, rgba(56, 189, 248, 0.12), transparent 55%),
    radial-gradient(80% 60% at 50% 100%, rgba(45, 255, 179, 0.07), transparent 60%),
    linear-gradient(180deg, rgba(13, 14, 25, 0.95), rgba(5, 5, 10, 0.98));
  box-shadow: 0 34px 100px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.06);
}
.mm-demo *, .mm-demo *::before, .mm-demo *::after { box-sizing: border-box; }
.mm-demo button { font: inherit; color: inherit; cursor: pointer; }
.mm-demo button:disabled { cursor: not-allowed; opacity: 0.45; }
.mm-demo button:focus-visible, .mm-demo input:focus-visible { outline: 2px solid var(--mm-gold); outline-offset: 2px; }
.mm-demo ::selection { background: rgba(255, 46, 88, 0.35); color: #fff; }
.mm-kicker {
  display: inline-block;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  letter-spacing: 0.18em;
  color: var(--mm-cyan);
}
.mm-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
}
.mm-head-copy { max-width: 660px; }
.mm-title {
  margin: 8px 0 8px;
  font-family: var(--font-display, "Syne", system-ui, sans-serif);
  font-size: clamp(24px, 3.4vw, 38px);
  line-height: 1.04;
  letter-spacing: -0.02em;
}
.mm-title em { color: var(--mm-crimson); font-style: normal; }
.mm-sub { margin: 0; color: var(--mm-muted); font-size: 14px; line-height: 1.55; max-width: 64ch; }
.mm-readouts {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  flex: 1 1 420px;
  max-width: 640px;
}
.mm-readout {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 14px;
  border-radius: 16px;
  border: 1px solid var(--mm-line);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.045), rgba(255, 255, 255, 0.015));
  min-width: 0;
}
.mm-readout-primary {
  border-color: rgba(255, 46, 88, 0.38);
  background: linear-gradient(180deg, rgba(255, 46, 88, 0.12), rgba(255, 46, 88, 0.03));
  box-shadow: inset 0 0 0 1px rgba(255, 46, 88, 0.08);
}
.mm-readout-label {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--mm-muted);
}
.mm-readout-value {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 14px;
  line-height: 1.3;
  color: var(--mm-ink);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.mm-readout-primary .mm-readout-value { color: #ffd9e1; }
.mm-readout-note { font-size: 11px; line-height: 1.35; color: var(--mm-muted); }
.mm-toolbar {
  display: flex;
  flex-direction: column;
  gap: 14px;
  margin-top: 22px;
  padding-top: 18px;
  border-top: 1px solid var(--mm-line);
}
.mm-control-block { display: flex; flex-direction: column; gap: 8px; min-width: 0; }
.mm-control-label {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.18em;
  text-transform: uppercase;
  color: var(--mm-muted);
}
.mm-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.mm-pill {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  padding: 8px 12px;
  border-radius: 14px;
  border: 1px solid var(--mm-line);
  background: rgba(255, 255, 255, 0.025);
  text-align: left;
  transition: border-color 160ms ease, background 160ms ease, transform 160ms ease, box-shadow 160ms ease;
}
.mm-pill:hover { border-color: rgba(255, 255, 255, 0.24); background: rgba(255, 255, 255, 0.06); transform: translateY(-1px); }
.mm-pill.is-active {
  border-color: color-mix(in srgb, var(--mm-accent) 62%, transparent);
  background: linear-gradient(180deg, color-mix(in srgb, var(--mm-accent) 22%, transparent), rgba(255, 255, 255, 0.03));
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--mm-accent) 26%, transparent), 0 10px 28px -14px var(--mm-accent);
}
.mm-pill-glyph {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.06);
  font-size: 12px;
  line-height: 1;
  flex: none;
}
.mm-pill-copy { display: flex; flex-direction: column; line-height: 1.15; gap: 2px; }
.mm-pill-copy b { font-size: 12px; font-weight: 650; letter-spacing: 0.01em; white-space: nowrap; }
.mm-pill-copy small { font-size: 10px; color: var(--mm-muted); white-space: nowrap; }
.mm-pill-os .mm-pill-glyph { color: var(--mm-os-accent); }
.mm-stage-wrap {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 288px;
  gap: 18px;
  margin-top: 20px;
  align-items: stretch;
}
.mm-stage {
  position: relative;
  overflow: hidden;
  min-height: 420px;
  padding: clamp(22px, 3vw, 38px) clamp(12px, 2vw, 26px) 26px;
  border-radius: 26px;
  border: 1px solid var(--mm-line);
  background:
    radial-gradient(80% 55% at 50% 0%, color-mix(in srgb, var(--mm-accent) 13%, transparent), transparent 66%),
    radial-gradient(70% 60% at 50% 100%, rgba(56, 189, 248, 0.09), transparent 68%),
    linear-gradient(180deg, #0a0a15 0%, #06060d 70%, #040409 100%);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.05), inset 0 -40px 80px rgba(0, 0, 0, 0.55);
  perspective: 1500px;
}
.mm-stage::before {
  content: "";
  position: absolute;
  inset: 0;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.045) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.045) 1px, transparent 1px);
  background-size: 42px 42px;
  mask-image: radial-gradient(75% 70% at 50% 45%, #000 20%, transparent 80%);
  pointer-events: none;
  opacity: 0.6;
}
.mm-stage-glow {
  position: absolute;
  left: 50%;
  top: 38%;
  width: 60%;
  height: 46%;
  transform: translate(-50%, -50%);
  background: radial-gradient(closest-side, color-mix(in srgb, var(--mm-accent) 22%, transparent), transparent 72%);
  filter: blur(24px);
  pointer-events: none;
  opacity: 0.8;
}
.mm-arc {
  position: absolute;
  left: 5%;
  right: 5%;
  top: 56%;
  height: 190px;
  border-top: 1px dashed rgba(255, 255, 255, 0.16);
  border-radius: 50% 50% 0 0 / 70% 70% 0 0;
  pointer-events: none;
}
.mm-arc span {
  position: absolute;
  left: 50%;
  top: -5px;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  transform: translateX(-50%);
  background: var(--mm-accent);
  box-shadow: 0 0 14px 3px color-mix(in srgb, var(--mm-accent) 65%, transparent);
  animation: mm-gaze-pulse 3.2s ease-in-out infinite;
}
.mm-stage-floor {
  position: absolute;
  left: 8%;
  right: 8%;
  bottom: 12px;
  height: 26px;
  border-radius: 50%;
  background: radial-gradient(closest-side, rgba(0, 0, 0, 0.72), transparent);
  filter: blur(6px);
  pointer-events: none;
}
.mm-monitors {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  gap: clamp(4px, 0.9vw, 12px);
  min-height: 320px;
  transform-style: preserve-3d;
}
.mm-monitor {
  --mm-glow: transparent;
  flex: var(--mm-flex, 1) 1 0;
  min-width: 0;
  max-width: 300px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 0;
  border: 0;
  background: transparent;
  text-align: left;
  transform:
    perspective(1100px)
    translateY(calc(var(--mm-el, 0) * -3.4px))
    rotateY(calc(var(--mm-az, 0) * 0.52deg));
  transform-origin: 50% 90%;
  transition: transform 240ms ease, opacity 240ms ease, filter 240ms ease;
  animation: mm-monitor-in 520ms cubic-bezier(0.2, 0.85, 0.25, 1) both;
  animation-delay: calc(var(--mm-index, 0) * 45ms);
}
.mm-monitor:hover { transform: perspective(1100px) translateY(calc(var(--mm-el, 0) * -3.4px - 5px)) rotateY(calc(var(--mm-az, 0) * 0.52deg)); }
.mm-monitor.is-focused {
  transform:
    perspective(1100px)
    translateY(calc(var(--mm-el, 0) * -3.4px - 8px))
    rotateY(calc(var(--mm-az, 0) * 0.46deg))
    scale(1.045);
  z-index: 3;
}
.mm-monitor.is-peripheral .mm-monitor-screen { filter: saturate(0.86) brightness(0.94); }
.mm-monitor.is-dimmed { opacity: 0.24; filter: saturate(0.4); transform: perspective(1100px) scale(0.94) translateY(10px); }
.mm-monitor.is-dimmed:hover { transform: perspective(1100px) scale(0.94) translateY(10px); opacity: 0.36; }
.mm-monitor-bezel {
  display: block;
  padding: 7px 7px 9px;
  border-radius: 16px;
  background: linear-gradient(180deg, #23232f, #0c0c14 55%, #05050a);
  border: 1px solid rgba(255, 255, 255, 0.14);
  box-shadow: 0 24px 44px -22px rgba(0, 0, 0, 0.9), inset 0 1px 0 rgba(255, 255, 255, 0.16);
  transition: box-shadow 220ms ease, border-color 220ms ease;
}
.mm-monitor.is-curved .mm-monitor-bezel { border-radius: 22px / 26px; }
.mm-monitor.is-curved .mm-monitor-screen { border-radius: 15px / 19px; }
.mm-monitor.is-focused .mm-monitor-bezel {
  border-color: color-mix(in srgb, var(--mm-accent) 62%, white 8%);
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--mm-accent) 42%, transparent), 0 26px 52px -20px color-mix(in srgb, var(--mm-accent) 55%, transparent), inset 0 1px 0 rgba(255, 255, 255, 0.2);
}
.mm-monitor-screen {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 5px;
  aspect-ratio: 16 / 10;
  padding: 7px;
  overflow: hidden;
  border-radius: 10px;
  background:
    radial-gradient(120% 90% at 15% 0%, color-mix(in srgb, var(--mm-accent) 25%, transparent), transparent 55%),
    radial-gradient(100% 90% at 100% 100%, rgba(56, 189, 248, 0.16), transparent 60%),
    linear-gradient(155deg, #10121f 0%, #080912 55%, #05060c 100%);
  border: 1px solid rgba(255, 255, 255, 0.08);
}
.mm-monitor-screen::after {
  content: "";
  position: absolute;
  inset: 0;
  background: linear-gradient(118deg, rgba(255, 255, 255, 0.12), transparent 32%, transparent 70%, rgba(255, 255, 255, 0.05));
  pointer-events: none;
  mix-blend-mode: screen;
}
.mm-monitor.is-focused .mm-monitor-screen { animation: mm-screen-scan 4.6s linear infinite; }
.mm-screen-top {
  display: flex;
  align-items: center;
  gap: 5px;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 8px;
  color: rgba(255, 255, 255, 0.72);
}
.mm-dots { display: inline-flex; gap: 3px; order: 1; }
.mm-dots.is-right { order: 2; }
.mm-dots i { width: 5px; height: 5px; border-radius: 50%; background: #ff5f57; display: block; }
.mm-dots i:nth-child(2) { background: #febc2e; }
.mm-dots i:nth-child(3) { background: #28c840; }
.mm-dots.is-right i:nth-child(1) { background: var(--mm-os-accent); }
.mm-screen-title { flex: 1; min-width: 0; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; letter-spacing: 0.04em; }
.mm-screen-os { color: var(--mm-os-accent); opacity: 0.85; white-space: nowrap; }
.mm-screen-windows {
  flex: 1;
  display: grid;
  grid-template-columns: 1.35fr 1fr;
  grid-template-rows: 1fr 1fr;
  gap: 4px;
  min-height: 0;
}
.mm-win {
  display: flex;
  align-items: flex-end;
  padding: 4px 5px;
  border-radius: 5px;
  background: rgba(255, 255, 255, 0.055);
  border: 1px solid rgba(255, 255, 255, 0.07);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 7px;
  line-height: 1.15;
  color: rgba(255, 255, 255, 0.68);
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.mm-win-wide {
  grid-row: 1 / span 2;
  background: linear-gradient(160deg, color-mix(in srgb, var(--mm-accent) 30%, transparent), rgba(255, 255, 255, 0.04));
  border-color: color-mix(in srgb, var(--mm-accent) 34%, transparent);
  color: #fff;
  font-weight: 650;
}
.mm-screen-hud {
  display: flex;
  align-items: baseline;
  gap: 3px;
  padding: 3px 6px;
  border-radius: 6px;
  background: rgba(3, 3, 8, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.08);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 8px;
  color: var(--mm-muted);
  white-space: nowrap;
  overflow: hidden;
}
.mm-screen-hud b { font-size: 11px; color: #fff; font-weight: 700; }
.mm-hud-dot { width: 5px; height: 5px; border-radius: 50%; background: var(--mm-muted); flex: none; align-self: center; }
.mm-monitor.is-focused .mm-hud-dot { background: var(--mm-accent); box-shadow: 0 0 8px var(--mm-accent); }
.mm-monitor.is-peripheral .mm-hud-dot { background: var(--mm-cyan); box-shadow: 0 0 6px rgba(56, 189, 248, 0.7); }
.mm-hud-unit { font-size: 7px; opacity: 0.75; }
.mm-hud-sep { opacity: 0.4; }
.mm-screen-bar { display: block; height: 3px; border-radius: 99px; background: rgba(255, 255, 255, 0.08); overflow: hidden; }
.mm-screen-bar i { display: block; height: 100%; border-radius: inherit; background: linear-gradient(90deg, var(--mm-accent), var(--mm-gold)); transition: width 260ms ease; }
.mm-monitor.is-peripheral .mm-screen-bar i { background: linear-gradient(90deg, var(--mm-cyan), var(--mm-mint)); }
.mm-monitor-meta { display: flex; flex-direction: column; gap: 3px; padding: 0 2px; min-width: 0; }
.mm-monitor-name {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  font-weight: 650;
  letter-spacing: 0.01em;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.mm-monitor-name em {
  font-style: normal;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 7px;
  letter-spacing: 0.1em;
  padding: 2px 4px;
  border-radius: 4px;
  background: rgba(255, 255, 255, 0.07);
  color: var(--mm-muted);
  flex: none;
}
.mm-monitor.is-focused .mm-monitor-name em { background: color-mix(in srgb, var(--mm-accent) 32%, transparent); color: #fff; }
.mm-monitor-spec {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 8px;
  color: var(--mm-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.mm-monitor-tags { display: flex; flex-wrap: wrap; gap: 4px; }
.mm-tag {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 7px;
  letter-spacing: 0.06em;
  padding: 2px 5px;
  border-radius: 99px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  color: var(--mm-muted);
  background: rgba(255, 255, 255, 0.03);
  white-space: nowrap;
}
.mm-monitor.is-focused .mm-tag-mode { border-color: color-mix(in srgb, var(--mm-accent) 50%, transparent); color: #ffd9e1; background: color-mix(in srgb, var(--mm-accent) 16%, transparent); }
.mm-monitor.is-peripheral .mm-tag-mode { border-color: rgba(56, 189, 248, 0.32); color: #bae6fd; }
.mm-side { display: flex; flex-direction: column; gap: 12px; min-width: 0; }
.mm-panel {
  padding: 13px 14px;
  border-radius: 18px;
  border: 1px solid var(--mm-line);
  background: linear-gradient(180deg, rgba(17, 18, 31, 0.9), rgba(8, 9, 17, 0.9));
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.04);
}
.mm-panel-head, .mm-preview-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.mm-panel-head { margin-bottom: 10px; }
.mm-preview-head { margin: 10px 0 7px; font-family: var(--font-mono, ui-monospace, monospace); font-size: 9px; color: var(--mm-muted); }
.mm-ratio-value {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 13px;
  font-weight: 700;
  color: var(--mm-gold);
}
.mm-range { width: 100%; height: 22px; margin: 0; accent-color: var(--mm-accent); background: transparent; cursor: pointer; }
.mm-range-scale { display: flex; justify-content: space-between; font-family: var(--font-mono, ui-monospace, monospace); font-size: 8px; color: var(--mm-muted); opacity: 0.75; }
.mm-stepper { display: inline-flex; align-items: center; gap: 6px; }
.mm-step-btn {
  width: 24px;
  height: 24px;
  padding: 0;
  border-radius: 8px;
  border: 1px solid var(--mm-line);
  background: rgba(255, 255, 255, 0.04);
  line-height: 1;
  font-size: 14px;
}
.mm-step-btn:hover:not(:disabled) { background: rgba(255, 255, 255, 0.1); }
.mm-step-value { font-family: var(--font-mono, ui-monospace, monospace); font-size: 11px; min-width: 54px; text-align: center; }
.mm-layout-grid {
  position: relative;
  aspect-ratio: 16 / 9;
  border-radius: 10px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.025);
  border: 1px solid rgba(255, 255, 255, 0.09);
}
.mm-layout-tile {
  position: absolute;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  padding: 2px;
  border-radius: 4px;
  border: 1px solid color-mix(in srgb, var(--mm-cyan) 46%, transparent);
  background: linear-gradient(160deg, rgba(56, 189, 248, 0.2), rgba(56, 189, 248, 0.05));
  box-shadow: inset 0 0 0 1px rgba(6, 8, 16, 0.65);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 8px;
  color: #dff5ff;
  overflow: hidden;
  transition: left 220ms ease, top 220ms ease, width 220ms ease, height 220ms ease;
}
.mm-layout-tile.is-master {
  border-color: color-mix(in srgb, var(--mm-accent) 65%, transparent);
  background: linear-gradient(160deg, color-mix(in srgb, var(--mm-accent) 34%, transparent), color-mix(in srgb, var(--mm-accent) 8%, transparent));
  color: #fff;
}
.mm-layout-tile em {
  font-style: normal;
  font-size: 6px;
  padding: 1px 3px;
  border-radius: 3px;
  background: rgba(0, 0, 0, 0.35);
  color: var(--mm-gold);
}
.mm-layout-empty { position: absolute; inset: 0; display: grid; place-items: center; font-size: 10px; color: var(--mm-muted); }
.mm-panel-actions { display: flex; flex-direction: column; gap: 8px; }
.mm-btn {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 10px 12px;
  border-radius: 14px;
  border: 1px solid var(--mm-line);
  background: rgba(255, 255, 255, 0.03);
  text-align: left;
  transition: border-color 160ms ease, background 160ms ease, transform 160ms ease;
}
.mm-btn:hover:not(:disabled) { border-color: rgba(255, 255, 255, 0.24); background: rgba(255, 255, 255, 0.07); transform: translateY(-1px); }
.mm-btn-glyph {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: 9px;
  background: rgba(255, 255, 255, 0.06);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 14px;
  flex: none;
}
.mm-btn-copy { display: flex; flex-direction: column; gap: 2px; line-height: 1.2; min-width: 0; }
.mm-btn-copy b { font-size: 12px; font-weight: 650; }
.mm-btn-copy small { font-size: 10px; color: var(--mm-muted); }
.mm-btn-monocle.is-on {
  border-color: color-mix(in srgb, var(--mm-gold) 58%, transparent);
  background: linear-gradient(180deg, rgba(245, 196, 81, 0.16), rgba(245, 196, 81, 0.04));
}
.mm-btn-monocle.is-on .mm-btn-glyph { color: var(--mm-gold); }
.mm-panel-os { display: flex; flex-direction: column; gap: 6px; }
.mm-os-note { margin: 0; font-size: 11px; line-height: 1.45; color: var(--mm-muted); }
.mm-os-note b { color: var(--mm-ink); }
.mm-demo.is-monocle .mm-stage { perspective: 1200px; }
.mm-demo.is-monocle .mm-monitor.is-focused {
  transform: perspective(1200px) translateY(-6px) scale(1.12);
  z-index: 4;
}
.mm-demo.is-monocle .mm-monitor.is-focused .mm-monitor-bezel {
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--mm-gold) 55%, transparent), 0 34px 70px -20px rgba(0, 0, 0, 0.9), 0 0 60px -10px color-mix(in srgb, var(--mm-accent) 60%, transparent);
}
.mm-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 18px;
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px solid var(--mm-line);
}
.mm-summary, .mm-seam { margin: 0; font-size: 11px; line-height: 1.45; color: var(--mm-muted); }
.mm-summary { max-width: 70ch; }
.mm-seam { font-family: var(--font-mono, ui-monospace, monospace); font-size: 10px; color: var(--mm-cyan); }
.mm-demo.is-reduced-motion *, .mm-demo.is-reduced-motion *::before, .mm-demo.is-reduced-motion *::after {
  animation: none !important;
  transition: none !important;
  scroll-behavior: auto !important;
}
@keyframes mm-monitor-in {
  from { opacity: 0; translate: 0 18px; filter: blur(6px); }
  to { opacity: 1; translate: 0 0; filter: blur(0); }
}
@keyframes mm-gaze-pulse {
  0%, 100% { transform: translateX(-50%) scale(1); opacity: 0.75; }
  50% { transform: translateX(-50%) scale(1.45); opacity: 1; }
}
@keyframes mm-screen-scan {
  0% { background-position: 0% 0%; }
  50% { background-position: 100% 100%; }
  100% { background-position: 0% 0%; }
}
@media (max-width: 1024px) {
  .mm-stage-wrap { grid-template-columns: minmax(0, 1fr); }
  .mm-side { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); align-items: start; }
  .mm-panel-actions { grid-column: 1 / -1; }
}
@media (max-width: 820px) {
  .mm-readouts { grid-template-columns: repeat(2, minmax(0, 1fr)); max-width: none; flex-basis: 100%; }
  .mm-readout-primary { grid-column: 1 / -1; }
  .mm-monitors { flex-wrap: wrap; align-items: stretch; gap: 12px; }
  .mm-monitor { flex: 1 1 200px; max-width: 280px; transform: none !important; }
  .mm-monitor.is-dimmed { transform: scale(0.94) !important; }
  .mm-stage { min-height: 0; }
  .mm-arc { display: none; }
}
@media (max-width: 640px) {
  .mm-demo { padding: 16px 14px; border-radius: 24px; }
  .mm-readouts { grid-template-columns: 1fr; }
  .mm-side { grid-template-columns: 1fr; }
  .mm-pill { flex: 1 1 calc(50% - 8px); }
  .mm-pill-os { flex: 1 1 30%; }
  .mm-pill-copy small { white-space: normal; }
  .mm-monitor { flex: 1 1 100%; max-width: none; }
  .mm-title { font-size: 24px; }
}
@media (prefers-reduced-motion: reduce) {
  .mm-demo *, .mm-demo *::before, .mm-demo *::after {
    animation: none !important;
    transition: none !important;
  }
}
`;

/** Inject the demo stylesheet once per document. Safe no-op without a DOM. */
export function ensureMultiMonitorStyles(doc) {
  if (!doc || !doc.head || typeof doc.head.appendChild !== 'function' || typeof doc.createElement !== 'function') return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(MULTIMONITOR_STYLE_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = MULTIMONITOR_STYLE_ID;
  style.textContent = MULTIMONITOR_CSS;
  doc.head.appendChild(style);
  return style;
}

// ─────────────────────────────────────────────────────────────────────────────
// 9. Mountable interactive controller
// ─────────────────────────────────────────────────────────────────────────────

function detectReducedMotion(doc) {
  try {
    const view = doc && doc.defaultView;
    if (view && typeof view.matchMedia === 'function') {
      const mq = view.matchMedia('(prefers-reduced-motion: reduce)');
      return Boolean(mq && mq.matches);
    }
  } catch { /* ignore */ }
  return false;
}

class MultiMonitorDeskDemo {
  constructor(container, options = {}) {
    const opts = options && typeof options === 'object' ? options : {};
    this.container = container;
    this.options = opts;
    this.world = opts.world && typeof opts.world === 'object' ? opts.world : null;
    this._destroyed = false;
    this._doc = container.ownerDocument
      || (typeof document !== 'undefined' ? document : null);
    this._reducedMotion = detectReducedMotion(this._doc);
    ensureMultiMonitorStyles(this._doc);

    this.state = createDeskState({
      presetId: opts.presetId,
      algorithm: opts.algorithm,
      masterRatio: opts.masterRatio,
      hostOs: opts.hostOs ?? opts.os,
      windowCount: opts.windowCount,
      focusedIndex: opts.focusedIndex,
      monocle: opts.monocle,
      totalMbps: opts.totalMbps,
    });
    this._snapshot = null;
    this._els = null;

    this._handlers = {
      click: (event) => this._onClick(event),
      input: (event) => this._onInput(event),
      change: (event) => this._onInput(event),
      pointerover: (event) => this._onPointerOver(event),
    };

    this._paintFull();
    if (typeof container.addEventListener === 'function') {
      container.addEventListener('click', this._handlers.click);
      container.addEventListener('input', this._handlers.input);
      container.addEventListener('change', this._handlers.change);
      container.addEventListener('pointerover', this._handlers.pointerover);
    }
  }

  _resolveTrigger(event, selector) {
    const target = event && event.target;
    if (!target) return null;
    let trigger = null;
    if (typeof target.closest === 'function') {
      try { trigger = target.closest(selector); } catch { trigger = null; }
    }
    if (!trigger && typeof target.getAttribute === 'function' && target.getAttribute(selector.slice(1, -1))) {
      trigger = target;
    }
    if (!trigger) return null;
    if (typeof this.container.contains === 'function') {
      try { if (!this.container.contains(trigger)) return null; } catch { /* ignore */ }
    }
    return trigger;
  }

  _cacheRefs() {
    const root = this.container;
    const q = (sel) => (typeof root.querySelector === 'function' ? root.querySelector(sel) : null);
    const qa = (scope, sel) => (scope && typeof scope.querySelectorAll === 'function'
      ? Array.from(scope.querySelectorAll(sel))
      : []);
    const demoRoot = q('[data-mm-root]');
    const monitorRefs = qa(root, '[data-mm-action="focus-monitor"]').map((card) => {
      const inner = (sel) => (typeof card.querySelector === 'function' ? card.querySelector(sel) : null);
      const index = Number(card.getAttribute('data-mm-monitor'));
      return {
        card,
        index: Number.isFinite(index) ? index : 0,
        bitrate: inner('[data-mm-monitor-bitrate]'),
        hz: inner('[data-mm-monitor-hz]'),
        mode: inner('[data-mm-monitor-mode]'),
        ppd: inner('[data-mm-monitor-ppd]'),
        fill: inner('[data-mm-monitor-fill]'),
      };
    });
    this._els = {
      root: demoRoot,
      monitors: monitorRefs,
      readouts: {
        bandwidth: q('[data-mm-readout-bandwidth]'),
        share: q('[data-mm-readout-share]'),
        ppd: q('[data-mm-readout-ppd]'),
        ppdNote: q('[data-mm-readout-ppd-note]'),
        arc: q('[data-mm-readout-arc]'),
        focus: q('[data-mm-readout-focus]'),
        summary: q('[data-mm-summary]'),
        seam: q('[data-mm-seam]'),
        layoutLabel: q('[data-mm-layout-label]'),
        osNote: q('[data-mm-os-note]'),
        ratioValue: q('[data-mm-ratio-value]'),
        ratioInput: q('input[data-mm-ratio]'),
        windowCount: q('[data-mm-window-count]'),
        layoutPreview: q('[data-mm-layout-preview]'),
        monocleLabel: q('[data-mm-monocle-label]'),
      },
      presetPills: qa(root, '[data-mm-action="set-preset"]').map((el) => ({ el, id: el.getAttribute('data-mm-preset') })),
      algorithmPills: qa(root, '[data-mm-action="set-algorithm"]').map((el) => ({ el, id: el.getAttribute('data-mm-algorithm') })),
      osPills: qa(root, '[data-mm-action="set-os"]').map((el) => ({ el, id: el.getAttribute('data-mm-os') })),
    };
  }

  _paintFull() {
    this._snapshot = buildDeskSnapshot(this.state);
    const html = buildMultiMonitorMarkup(this._snapshot, { reducedMotion: this._reducedMotion });
    this.container.innerHTML = html;
    this._cacheRefs();
    this._applyReducedMotion();
    this._syncUi();
    return html;
  }

  _applyReducedMotion() {
    const root = this._els && this._els.root;
    if (!root) return;
    if (root.classList) root.classList.toggle('is-reduced-motion', this._reducedMotion);
    if (typeof root.setAttribute === 'function') {
      root.setAttribute('data-mm-reduced-motion', this._reducedMotion ? 'true' : 'false');
    }
  }

  _syncUi() {
    if (this._destroyed) return;
    const snapshot = buildDeskSnapshot(this.state);
    this._snapshot = snapshot;
    const el = this._els;
    if (!el) return;
    const root = el.root;
    const bw = snapshot.bandwidth;
    const count = snapshot.monitorCount;
    const ratioPct = Math.round(snapshot.masterRatio * 100);
    const osProfile = snapshot.hostOsProfile;

    if (root) {
      if (root.classList) root.classList.toggle('is-monocle', snapshot.monocle);
      if (typeof root.setAttribute === 'function') {
        root.setAttribute('data-mm-preset', snapshot.presetId);
        root.setAttribute('data-mm-algorithm', snapshot.algorithm);
        root.setAttribute('data-mm-os', snapshot.hostOs);
        root.setAttribute('data-mm-focused', String(snapshot.focusedIndex));
        root.setAttribute('data-mm-monocle', snapshot.monocle ? 'true' : 'false');
      }
      if (root.style && typeof root.style.setProperty === 'function') {
        root.style.setProperty('--mm-accent', snapshot.presetAccent);
        root.style.setProperty('--mm-os-accent', osProfile.accent);
      }
    }

    for (const ref of el.monitors) {
      const monitor = snapshot.monitors[ref.index];
      if (!monitor) continue;
      const allocation = monitor.allocation;
      const focused = Boolean(monitor.focused);
      if (ref.card.classList) {
        ref.card.classList.toggle('is-focused', focused);
        ref.card.classList.toggle('is-peripheral', !focused);
        ref.card.classList.toggle('is-dimmed', snapshot.monocle && !focused);
      }
      if (typeof ref.card.setAttribute === 'function') {
        ref.card.setAttribute('aria-pressed', focused ? 'true' : 'false');
        ref.card.setAttribute('data-mm-focused', focused ? 'true' : 'false');
        ref.card.setAttribute('data-mm-mode', allocation.mode);
      }
      if (ref.bitrate) ref.bitrate.textContent = allocation.targetMbps.toFixed(1);
      if (ref.hz) ref.hz.textContent = String(allocation.refreshHz);
      if (ref.mode) {
        ref.mode.textContent = allocation.mode === 'gaze-focus'
          ? 'GAZE FOCUS'
          : `STATIC TEXT · ${allocation.refreshHz}Hz`;
      }
      if (ref.ppd) ref.ppd.textContent = `${Math.round(allocation.ppd)} PPD`;
      if (ref.fill && ref.fill.style) ref.fill.style.width = `${clamp(allocation.share * 100, 0, 100).toFixed(1)}%`;
    }

    const ro = el.readouts;
    const peripheralEachText = count > 1 ? `${count - 1} × ${formatMbps(bw.peripheralEachMbps)}` : 'single display';
    if (ro.bandwidth) ro.bandwidth.textContent = `${formatMbps(bw.focusedMbps)} · ${bw.focusedRefreshHz} Hz`;
    if (ro.share) ro.share.textContent = `${formatSharePct(bw.focusedShare)} of ${formatMbps(bw.totalMbps)} · ${peripheralEachText}`;
    if (ro.ppd) ro.ppd.textContent = `${formatPpd(bw.focusedPpd)} · 4:4:4`;
    if (ro.ppdNote) {
      const ppds = snapshot.monitors.map((monitor) => Math.round(monitor.allocation.ppd));
      ro.ppdNote.textContent = `panels ${Math.min(...ppds)}–${Math.max(...ppds)} PPD`;
    }
    if (ro.arc) ro.arc.textContent = `${snapshot.arc.azimuthSpanDeg.toFixed(0)}° sweep · ${snapshot.arc.curvedCount}/${count} curved`;
    if (ro.focus) ro.focus.textContent = `focused · ${snapshot.focusedMonitor.label}`;
    if (ro.summary) {
      ro.summary.textContent = `${snapshot.focusedMonitor.label} · ${snapshot.algorithmLabel} @ ${ratioPct}% master · ${snapshot.windowCount} windows tiled · ${snapshot.hostOsLabel} chrome · ${snapshot.presetTagline}`;
    }
    if (ro.seam) {
      const seam = snapshot.seam;
      ro.seam.textContent = seam
        ? `Seam teleport ${seam.fromMonitorId} → ${seam.monitorId} · y ${Math.round(seam.yRatio * 100)}% preserved · row ${seam.targetPixelY}px on target`
        : 'Seam teleport armed';
    }
    if (ro.layoutLabel) ro.layoutLabel.textContent = `${snapshot.algorithmLabel} · ${snapshot.windowCount} panes`;
    if (ro.layoutPreview) ro.layoutPreview.innerHTML = renderLayoutTiles(snapshot.layout);
    if (ro.osNote) {
      ro.osNote.innerHTML = `<b>${escapeHtml(osProfile.label)}</b> · ${escapeHtml(osProfile.styleName)} · <span>${escapeHtml(osProfile.controls === 'left' ? 'controls left' : 'controls right')}</span>`;
    }
    if (ro.ratioValue) ro.ratioValue.textContent = `${ratioPct}%`;
    if (ro.ratioInput) ro.ratioInput.value = String(snapshot.masterRatio);
    if (ro.windowCount) ro.windowCount.textContent = `${snapshot.windowCount} panes`;
    if (ro.monocleLabel) ro.monocleLabel.textContent = `Monocle Zoom: ${snapshot.monocle ? 'ON' : 'OFF'}`;

    for (const pill of el.presetPills) {
      const active = pill.id === snapshot.presetId;
      if (pill.el.classList) pill.el.classList.toggle('is-active', active);
      if (typeof pill.el.setAttribute === 'function') pill.el.setAttribute('aria-pressed', active ? 'true' : 'false');
    }
    for (const pill of el.algorithmPills) {
      const active = pill.id === snapshot.algorithm;
      if (pill.el.classList) pill.el.classList.toggle('is-active', active);
      if (typeof pill.el.setAttribute === 'function') pill.el.setAttribute('aria-pressed', active ? 'true' : 'false');
    }
    for (const pill of el.osPills) {
      const active = pill.id === snapshot.hostOs;
      if (pill.el.classList) pill.el.classList.toggle('is-active', active);
      if (typeof pill.el.setAttribute === 'function') pill.el.setAttribute('aria-pressed', active ? 'true' : 'false');
    }
  }

  _onClick(event) {
    if (this._destroyed) return;
    const trigger = this._resolveTrigger(event, '[data-mm-action]');
    if (!trigger) return;
    const action = trigger.getAttribute('data-mm-action');
    if (action === 'set-preset') {
      this.setPreset(trigger.getAttribute('data-mm-preset'));
    } else if (action === 'set-algorithm') {
      this.setAlgorithm(trigger.getAttribute('data-mm-algorithm'));
    } else if (action === 'set-os') {
      this.setHostOs(trigger.getAttribute('data-mm-os'));
    } else if (action === 'focus-monitor') {
      this.focusMonitor(trigger.getAttribute('data-mm-monitor') ?? trigger.getAttribute('data-mm-monitor-id'));
    } else if (action === 'add-monitor') {
      this.addMonitor();
    } else if (action === 'toggle-monocle') {
      this.toggleMonocle();
    } else if (action === 'windows-dec') {
      this.setWindowCount(this.state.windowCount - 1);
    } else if (action === 'windows-inc') {
      this.setWindowCount(this.state.windowCount + 1);
    }
  }

  _onInput(event) {
    if (this._destroyed) return;
    const target = event && event.target;
    if (!target || typeof target.getAttribute !== 'function') return;
    if (target.getAttribute('data-mm-ratio') === null) return;
    const value = target.value !== undefined ? target.value : target.getAttribute('value');
    this.setMasterRatio(value);
  }

  _onPointerOver(event) {
    if (this._destroyed || this.state.monocle) return;
    const trigger = this._resolveTrigger(event, '[data-mm-monitor]');
    if (!trigger) return;
    const index = Number(trigger.getAttribute('data-mm-monitor'));
    if (!Number.isFinite(index) || index === this.state.focusedIndex) return;
    this.focusMonitor(index);
  }

  // ── Public controller methods ────────────────────────────────────────────

  getState() {
    if (this._destroyed) return null;
    this._snapshot = buildDeskSnapshot(this.state);
    return this._snapshot;
  }

  render() {
    if (this._destroyed) return null;
    return this._paintFull();
  }

  setPreset(id) {
    if (this._destroyed) return null;
    const preset = findPreset(id);
    if (!preset) return null;
    this.state.presetId = preset.id;
    this.state.monitors = preset.monitors.map((monitor) => ({ ...monitor }));
    this.state.focusedIndex = clamp(
      Math.round(finiteNumber(preset.focusIndex, 0)),
      0,
      this.state.monitors.length - 1,
    );
    this._paintFull();
    return this.getState();
  }

  setAlgorithm(id) {
    if (this._destroyed) return null;
    const algorithm = findAlgorithm(id);
    if (!algorithm) return null;
    this.state.algorithm = algorithm.id;
    this._paintFull();
    return this.getState();
  }

  setMasterRatio(value) {
    if (this._destroyed) return null;
    this.state.masterRatio = normalizeMasterRatio(value, this.state.masterRatio);
    this._syncUi();
    return this.state.masterRatio;
  }

  setHostOs(id) {
    if (this._destroyed) return null;
    const profile = findHostOs(id);
    if (!profile) return null;
    this.state.hostOs = profile.id;
    this._paintFull();
    return this.getState();
  }

  focusMonitor(target) {
    if (this._destroyed) return null;
    let index = -1;
    if (typeof target === 'string') {
      const trimmed = target.trim();
      const byId = this.state.monitors.findIndex((monitor) => monitor.id === trimmed);
      if (byId >= 0) index = byId;
      else if (/^-?\d+$/.test(trimmed)) index = Number(trimmed);
    } else if (typeof target === 'number') {
      index = Math.trunc(target);
    } else if (target && typeof target === 'object' && target.id) {
      index = this.state.monitors.findIndex((monitor) => monitor.id === target.id);
    }
    if (!Number.isFinite(index) || index < 0 || index >= this.state.monitors.length) return null;
    if (this.state.focusedIndex !== index) {
      this.state.focusedIndex = index;
      this._syncUi();
    }
    return this.getState();
  }

  toggleMonocle(force) {
    if (this._destroyed) return null;
    const next = typeof force === 'boolean' ? force : !this.state.monocle;
    if (next !== this.state.monocle) {
      this.state.monocle = next;
      this._paintFull();
    }
    return this.state.monocle;
  }

  addMonitor() {
    if (this._destroyed) return null;
    if (this.state.monitors.length >= MAX_DESK_MONITORS) return null;
    const preset = findPreset(this.state.presetId) || DESK_PRESETS[0];
    const sequence = this.state.monitors.length + 1;
    const aux = createAuxMonitor(sequence, 0);
    const combined = [...this.state.monitors, aux];
    const span = Math.min(
      ERGONOMIC_AZIMUTH_LIMIT_DEG,
      Math.max(24, finiteNumber(preset.arcSpanDeg, 45), ...preset.monitors.map((monitor) => Math.abs(monitor.azimuthDeg))),
    );
    this.state.monitors = spreadMonitorAzimuths(combined, span);
    this._paintFull();
    return this.getState();
  }

  setWindowCount(count) {
    if (this._destroyed) return null;
    const next = Math.round(clamp(
      finiteNumber(count, this.state.windowCount),
      MIN_TILING_WINDOWS,
      MAX_TILING_WINDOWS,
    ));
    if (next !== this.state.windowCount) {
      this.state.windowCount = next;
      this._paintFull();
    } else {
      this._syncUi();
    }
    return this.state.windowCount;
  }

  destroy() {
    if (this._destroyed) return;
    this._destroyed = true;
    if (typeof this.container.removeEventListener === 'function') {
      this.container.removeEventListener('click', this._handlers.click);
      this.container.removeEventListener('input', this._handlers.input);
      this.container.removeEventListener('change', this._handlers.change);
      this.container.removeEventListener('pointerover', this._handlers.pointerover);
    }
    this._els = null;
    this._snapshot = null;
    this.container.innerHTML = '';
  }
}

/**
 * Mount the Interactive Multi-Monitor Virtual Desktop & 3D Tiling WM demo into
 * a container element (or selector string). Returns a controller with
 * `{ setPreset, setAlgorithm, setMasterRatio, focusMonitor, toggleMonocle,
 *    getState, render, destroy }` plus `setHostOs`, `addMonitor`,
 * `setWindowCount` and `world`.
 * Returns `null` when the container cannot be resolved.
 */
export function mountMultiMonitorDeskDemo(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    try { target = document.querySelector(containerEl); } catch { target = null; }
  }
  if (!target || typeof target !== 'object') return null;
  if (typeof target.innerHTML !== 'string' && typeof target.appendChild !== 'function') return null;
  const opts = options && typeof options === 'object' ? options : {};
  return new MultiMonitorDeskDemo(target, opts);
}

export default mountMultiMonitorDeskDemo;
