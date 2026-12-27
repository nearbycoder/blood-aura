// Blood Aura — 12 Spatial Workspace Blueprints Gallery.
// Zero-dependency ES module for the marketing site + live simulator:
//   - 12 curated 6DoF spatial setups across Coding / Cinema / Gaming / Travel / Creative / Focus
//   - pure filtering, top-down FOV mini-map SVG, canonical AuraCommand protocol compilation
//   - live application to a SpatialWorld instance and an interactive mountable gallery
//     with category pills, search, mode filter, protocol JSON preview modal and live apply.
// No DOM access happens at import time; all pure helpers are safe to import from Node tests.

import {
  MODES,
  MODE_BY_ID,
  LAYOUT_BY_ID,
  APP_BY_ID,
  DIM_LABELS,
} from './protocol-data.js';

/* ─────────────────────────────────────────────────────────────────────────────
 * Helpers & constants
 * ───────────────────────────────────────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const roundTo = (value, places = 2) => {
  const f = 10 ** places;
  const rounded = Math.round((Number(value) + Number.EPSILON) * f) / f;
  return rounded === 0 ? 0 : rounded;
};
const round2 = (value) => roundTo(value, 2);
const round1 = (value) => roundTo(value, 1);
const finiteNumber = (value, fallback) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};
const degToRad = (deg) => (deg * Math.PI) / 180;

const escapeHtml = (value) =>
  String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] ?? ch));

const escapeXml = escapeHtml;

function deepFreeze(value) {
  if (!value || typeof value !== 'object' || Object.isFrozen(value)) return value;
  Object.freeze(value);
  for (const key of Object.keys(value)) deepFreeze(value[key]);
  return value;
}

export const DISPLAY_NAME = 'XREAL Aura';
export const BLUEPRINT_STYLE_ID = 'template-gallery-styles';
export const PUCK_BATTERY_WH = 34.84;

/** Canonical blueprint categories in gallery order. `All` is the UI-only reset pill. */
export const BLUEPRINT_CATEGORIES = Object.freeze([
  'Coding',
  'Cinema',
  'Gaming',
  'Travel',
  'Creative',
  'Focus',
]);

/** Canonical layout defaults mirrored from WorkspaceLayout.kt (curvatureDeg, radiusMeters). */
export const BLUEPRINT_LAYOUT_DEFAULTS = Object.freeze({
  panoramic_arc: Object.freeze({ curvatureDeg: 24, radiusMeters: 2.1 }),
  cinema_hero: Object.freeze({ curvatureDeg: 42, radiusMeters: 3.2 }),
  tiered_wall: Object.freeze({ curvatureDeg: 18, radiusMeters: 2.4 }),
  carousel_ring: Object.freeze({ curvatureDeg: 20, radiusMeters: 2.0 }),
  gaming_cockpit: Object.freeze({ curvatureDeg: 30, radiusMeters: 1.8 }),
  stacked_focus: Object.freeze({ curvatureDeg: 12, radiusMeters: 1.7 }),
});

export const REFRESH_RATES = Object.freeze([72, 90, 120]);
export const DIMING_MIN = 0;
export const DIMING_MAX = 5;

const DEFAULT_WIDTH_M = 0.35;
const MAX_WIDTH_M = 4.0;
const MIN_ASPECT = 0.5;
const MAX_ASPECT = 3.2;
const MAX_CURVE_DEG = 60;
const FOV_HALF_DEG = 35;

const PANEL_ACCENT_PALETTE = Object.freeze([
  '#ff2e58',
  '#38bdf8',
  '#f5c451',
  '#a78bfa',
  '#2dffb3',
  '#ff8aa3',
  '#ffb347',
  '#66c0f4',
]);

/** Estimates live power draw (W) for a curated blueprint on the 34.84 Wh Compute Puck. */
export function estimateBlueprintWatts(panelCount, refreshHz, dimming) {
  const count = Array.isArray(panelCount) ? panelCount.length : Math.max(0, finiteNumber(panelCount, 0));
  const hz = finiteNumber(refreshHz, 90);
  const dim = clamp(Math.round(finiteNumber(dimming, 2)), DIMING_MIN, DIMING_MAX);
  const refreshAdj = hz === 120 ? 1.35 : hz === 72 ? -0.35 : 0;
  const base = 2.1 + count * 0.55 + refreshAdj - 0.07 * dim;
  return round2(clamp(base, 1.2, 18));
}

/** Battery endurance in hours on the 34.84 Wh XREAL Aura Compute Puck. */
export function estimateBlueprintBatteryHours(watts) {
  const w = Math.max(0.5, finiteNumber(watts, 4));
  return round1(PUCK_BATTERY_WH / w);
}

function panelWidthMeters(panel) {
  const depth = Math.max(0.35, finiteNumber(panel?.depthM, 2));
  const widthDeg = clamp(finiteNumber(panel?.widthDeg, 30), 4, 120);
  const meters = 2 * depth * Math.tan(degToRad(widthDeg / 2));
  return round2(clamp(meters, DEFAULT_WIDTH_M, MAX_WIDTH_M));
}

function panelAspectRatio(appId) {
  const app = APP_BY_ID[appId];
  const aspect = finiteNumber(app?.aspect, 16 / 9);
  return roundTo(clamp(aspect, MIN_ASPECT, MAX_ASPECT), 3);
}

function panelKind(appId) {
  return APP_BY_ID[appId]?.kind || 'web_panel';
}

function panelSlot(panel) {
  const yaw = finiteNumber(panel?.yawDeg, 0);
  const pitch = finiteNumber(panel?.pitchDeg, 0);
  if (pitch >= 12) return 'upper';
  if (pitch <= -12) return 'lower';
  if (yaw >= 8) return 'right';
  if (yaw <= -8) return 'left';
  return 'center';
}

function createBlueprint(spec) {
  const panels = spec.panels.map((panel) => Object.freeze({
    appId: panel.appId,
    label: panel.label,
    yawDeg: panel.yawDeg,
    pitchDeg: panel.pitchDeg,
    depthM: panel.depthM,
    widthDeg: panel.widthDeg,
    curve: panel.curve,
  }));
  const estimatedWatts = estimateBlueprintWatts(panels.length, spec.refreshHz, spec.dimming);
  return deepFreeze({
    id: spec.id,
    name: spec.name,
    category: spec.category,
    mode: spec.mode,
    layout: spec.layout,
    dimming: spec.dimming,
    refreshHz: spec.refreshHz,
    panels,
    voiceCommand: spec.voiceCommand,
    estimatedWatts,
    batteryHours: estimateBlueprintBatteryHours(estimatedWatts),
  });
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 1. The 12 curated Spatial Workspace Blueprints
 * ───────────────────────────────────────────────────────────────────────────── */

const RAW_BLUEPRINTS = [
  {
    id: 'fullstack_dev_studio',
    name: 'Full-Stack 5-Panel Dev Studio',
    category: 'Coding',
    mode: 'command_center',
    layout: 'panoramic_arc',
    dimming: 2,
    refreshHz: 90,
    panels: [
      { appId: 'vscode', label: 'VS Code', yawDeg: 0, pitchDeg: 0, depthM: 1.9, widthDeg: 44, curve: 24 },
      { appId: 'terminal', label: 'Terminal', yawDeg: -27, pitchDeg: -2, depthM: 2.0, widthDeg: 30, curve: 24 },
      { appId: 'chrome', label: 'Localhost Preview', yawDeg: 27, pitchDeg: 0, depthM: 2.0, widthDeg: 32, curve: 24 },
      { appId: 'notes', label: 'API Docs', yawDeg: -46, pitchDeg: 6, depthM: 2.3, widthDeg: 26, curve: 20 },
      { appId: 'discord', label: 'Team Standup', yawDeg: 46, pitchDeg: 6, depthM: 2.3, widthDeg: 26, curve: 20 },
    ],
    voiceCommand: 'Aura, open my full-stack dev studio with five panels.',
  },
  {
    id: 'imax_private_cinema',
    name: 'IMAX 200" Private Cinema',
    category: 'Cinema',
    mode: 'imax_cinema',
    layout: 'cinema_hero',
    dimming: 5,
    refreshHz: 90,
    panels: [
      { appId: 'plex', label: '200-inch IMAX Feature', yawDeg: 0, pitchDeg: 2, depthM: 3.0, widthDeg: 62, curve: 42 },
      { appId: 'spotify', label: 'Spatial Soundtrack', yawDeg: -38, pitchDeg: 0, depthM: 2.4, widthDeg: 24, curve: 24 },
      { appId: 'youtube', label: 'Trailer Lounge', yawDeg: 38, pitchDeg: 0, depthM: 2.4, widthDeg: 24, curve: 24 },
      { appId: 'discord', label: 'Watch Party Chat', yawDeg: 0, pitchDeg: -16, depthM: 2.0, widthDeg: 26, curve: 18 },
    ],
    voiceCommand: 'Aura, start my IMAX private cinema and dim the lenses.',
  },
  {
    id: 'hyper_gaming_cockpit',
    name: '120Hz Hyper Gaming Cockpit',
    category: 'Gaming',
    mode: 'hyper_gaming',
    layout: 'gaming_cockpit',
    dimming: 4,
    refreshHz: 120,
    panels: [
      { appId: 'dpin', label: 'USB-C DP-In Console', yawDeg: 0, pitchDeg: 0, depthM: 1.8, widthDeg: 50, curve: 30 },
      { appId: 'discord', label: 'Squad Voice', yawDeg: -36, pitchDeg: 0, depthM: 2.0, widthDeg: 28, curve: 26 },
      { appId: 'spotify', label: 'Focus Playlist', yawDeg: 36, pitchDeg: 0, depthM: 2.0, widthDeg: 28, curve: 26 },
      { appId: 'chrome', label: 'Patch Notes', yawDeg: -18, pitchDeg: 14, depthM: 2.2, widthDeg: 24, curve: 20 },
    ],
    voiceCommand: 'Aura, launch my 120Hz hyper gaming cockpit.',
  },
  {
    id: 'airplane_focus_pod',
    name: 'Airplane Red-Eye Focus Pod',
    category: 'Travel',
    mode: 'focus_pod',
    layout: 'stacked_focus',
    dimming: 3,
    refreshHz: 72,
    panels: [
      { appId: 'plex', label: 'Offline Movie', yawDeg: 0, pitchDeg: 0, depthM: 1.9, widthDeg: 46, curve: 14 },
      { appId: 'notes', label: 'Trip Itinerary', yawDeg: -28, pitchDeg: 0, depthM: 2.2, widthDeg: 28, curve: 12 },
      { appId: 'spotify', label: 'Sleep Soundscape', yawDeg: 28, pitchDeg: 0, depthM: 2.2, widthDeg: 24, curve: 12 },
      { appId: 'chrome', label: 'Flight Tracker', yawDeg: 0, pitchDeg: -15, depthM: 2.2, widthDeg: 28, curve: 10 },
    ],
    voiceCommand: 'Aura, set up my airplane red-eye focus pod.',
  },
  {
    id: 'travel_interpreter',
    name: '9-Language Travel Interpreter',
    category: 'Travel',
    mode: 'spatial_party',
    layout: 'carousel_ring',
    dimming: 0,
    refreshHz: 90,
    panels: [
      { appId: 'chrome', label: 'Live Translate', yawDeg: 0, pitchDeg: 0, depthM: 1.6, widthDeg: 40, curve: 16 },
      { appId: 'notes', label: 'Phrasebook', yawDeg: -30, pitchDeg: 0, depthM: 1.8, widthDeg: 26, curve: 14 },
      { appId: 'chrome', label: 'Offline Maps', yawDeg: 30, pitchDeg: 0, depthM: 1.8, widthDeg: 28, curve: 14 },
      { appId: 'youtube', label: 'Local Etiquette', yawDeg: -58, pitchDeg: 3, depthM: 2.0, widthDeg: 24, curve: 12 },
      { appId: 'notes', label: 'Currency & Tips', yawDeg: 58, pitchDeg: 3, depthM: 2.0, widthDeg: 24, curve: 12 },
    ],
    voiceCommand: 'Aura, start the nine-language travel interpreter in clear passthrough.',
  },
  {
    id: 'sim_racing_rig',
    name: 'Sim-Racing 6DoF Telemetry Rig',
    category: 'Gaming',
    mode: 'hyper_gaming',
    layout: 'gaming_cockpit',
    dimming: 4,
    refreshHz: 120,
    panels: [
      { appId: 'dpin', label: 'PC Sim Feed', yawDeg: 0, pitchDeg: 0, depthM: 1.7, widthDeg: 58, curve: 32 },
      { appId: 'chrome', label: 'Telemetry Tower', yawDeg: -32, pitchDeg: 10, depthM: 2.2, widthDeg: 26, curve: 22 },
      { appId: 'chrome', label: 'Sector Timing', yawDeg: 32, pitchDeg: 10, depthM: 2.2, widthDeg: 26, curve: 22 },
      { appId: 'discord', label: 'League Radio', yawDeg: 0, pitchDeg: -16, depthM: 2.0, widthDeg: 28, curve: 18 },
      { appId: 'spotify', label: 'Engine Mix', yawDeg: -58, pitchDeg: 0, depthM: 2.4, widthDeg: 22, curve: 20 },
    ],
    voiceCommand: 'Aura, wire up my sim-racing 6DoF telemetry rig.',
  },
  {
    id: 'day_trader_wall',
    name: 'Day Trader Quad Command Wall',
    category: 'Coding',
    mode: 'command_center',
    layout: 'tiered_wall',
    dimming: 2,
    refreshHz: 90,
    panels: [
      { appId: 'chrome', label: 'TradingView Charts', yawDeg: 0, pitchDeg: 0, depthM: 2.1, widthDeg: 42, curve: 18 },
      { appId: 'chrome', label: 'Options Flow', yawDeg: -34, pitchDeg: 0, depthM: 2.2, widthDeg: 32, curve: 18 },
      { appId: 'chrome', label: 'Market News', yawDeg: 34, pitchDeg: 0, depthM: 2.2, widthDeg: 32, curve: 18 },
      { appId: 'notes', label: 'Trade Journal', yawDeg: 0, pitchDeg: -14, depthM: 2.1, widthDeg: 36, curve: 16 },
    ],
    voiceCommand: 'Aura, build my day trader quad command wall.',
  },
  {
    id: 'podcast_music_studio',
    name: 'Spatial Podcast & Music Studio',
    category: 'Creative',
    mode: 'command_center',
    layout: 'panoramic_arc',
    dimming: 2,
    refreshHz: 90,
    panels: [
      { appId: 'spotify', label: 'Reference Mixes', yawDeg: 0, pitchDeg: 0, depthM: 2.0, widthDeg: 38, curve: 22 },
      { appId: 'notes', label: 'Show Notes', yawDeg: -30, pitchDeg: 0, depthM: 2.1, widthDeg: 28, curve: 20 },
      { appId: 'youtube', label: 'Guest Video Feed', yawDeg: 30, pitchDeg: 0, depthM: 2.1, widthDeg: 30, curve: 20 },
      { appId: 'discord', label: 'Producer Comms', yawDeg: -52, pitchDeg: 4, depthM: 2.3, widthDeg: 24, curve: 20 },
      { appId: 'chrome', label: 'DAW Meter Bridge', yawDeg: 52, pitchDeg: 4, depthM: 2.3, widthDeg: 26, curve: 20 },
    ],
    voiceCommand: 'Aura, open my spatial podcast and music studio.',
  },
  {
    id: 'smart_home_wall',
    name: 'Smart Home Living Room Wall',
    category: 'Cinema',
    mode: 'spatial_party',
    layout: 'tiered_wall',
    dimming: 1,
    refreshHz: 72,
    panels: [
      { appId: 'youtube', label: 'Living Room Cinema', yawDeg: 0, pitchDeg: 2, depthM: 2.6, widthDeg: 48, curve: 24 },
      { appId: 'spotify', label: 'Whole-Home Audio', yawDeg: -34, pitchDeg: 0, depthM: 2.2, widthDeg: 26, curve: 18 },
      { appId: 'notes', label: 'Shared Calendar', yawDeg: 34, pitchDeg: 0, depthM: 2.2, widthDeg: 26, curve: 18 },
      { appId: 'interiordesigner', label: 'Ambient Art Wall', yawDeg: -58, pitchDeg: 4, depthM: 2.5, widthDeg: 24, curve: 18 },
      { appId: 'chrome', label: 'Home Assistant', yawDeg: 58, pitchDeg: 4, depthM: 2.5, widthDeg: 24, curve: 18 },
    ],
    voiceCommand: 'Aura, light up the smart home living room wall.',
  },
  {
    id: 'live_streamer_desk',
    name: 'Live Streamer Broadcast Desk',
    category: 'Creative',
    mode: 'command_center',
    layout: 'tiered_wall',
    dimming: 3,
    refreshHz: 90,
    panels: [
      { appId: 'dpin', label: 'Camera Return', yawDeg: 0, pitchDeg: 0, depthM: 1.9, widthDeg: 46, curve: 20 },
      { appId: 'chrome', label: 'Stream Dashboard', yawDeg: -34, pitchDeg: 0, depthM: 2.1, widthDeg: 30, curve: 18 },
      { appId: 'chrome', label: 'Chat & Alerts', yawDeg: 34, pitchDeg: 0, depthM: 2.1, widthDeg: 30, curve: 18 },
      { appId: 'discord', label: 'Co-Host Line', yawDeg: 0, pitchDeg: -15, depthM: 2.0, widthDeg: 28, curve: 16 },
      { appId: 'spotify', label: 'Stream Soundtrack', yawDeg: 28, pitchDeg: 14, depthM: 2.3, widthDeg: 24, curve: 16 },
    ],
    voiceCommand: 'Aura, set up my live streamer broadcast desk.',
  },
  {
    id: 'zen_reading_sanctuary',
    name: 'Minimalist Zen Reading Sanctuary',
    category: 'Focus',
    mode: 'focus_pod',
    layout: 'stacked_focus',
    dimming: 3,
    refreshHz: 72,
    panels: [
      { appId: 'notes', label: 'Reading Pane', yawDeg: 0, pitchDeg: 0, depthM: 1.8, widthDeg: 44, curve: 12 },
      { appId: 'chrome', label: 'Longform Article', yawDeg: -34, pitchDeg: 0, depthM: 2.2, widthDeg: 26, curve: 10 },
      { appId: 'spotify', label: 'Ambient Rain', yawDeg: 34, pitchDeg: 0, depthM: 2.2, widthDeg: 22, curve: 10 },
    ],
    voiceCommand: 'Aura, settle into my minimalist zen reading sanctuary.',
  },
  {
    id: 'kitchen_recipe_hud',
    name: 'Kitchen Hands-Free Recipe HUD',
    category: 'Focus',
    mode: 'focus_pod',
    layout: 'stacked_focus',
    dimming: 1,
    refreshHz: 72,
    panels: [
      { appId: 'youtube', label: 'Step-by-Step Recipe', yawDeg: 0, pitchDeg: -2, depthM: 1.9, widthDeg: 40, curve: 12 },
      { appId: 'notes', label: 'Ingredient Checklist', yawDeg: -32, pitchDeg: 0, depthM: 2.1, widthDeg: 24, curve: 10 },
      { appId: 'spotify', label: 'Kitchen Timer & Music', yawDeg: 32, pitchDeg: 0, depthM: 2.1, widthDeg: 22, curve: 10 },
      { appId: 'chrome', label: 'Substitution Guide', yawDeg: 0, pitchDeg: -17, depthM: 2.2, widthDeg: 24, curve: 10 },
    ],
    voiceCommand: 'Aura, show my hands-free kitchen recipe HUD.',
  },
];

/** Frozen catalog of the 12 curated Blood Aura Spatial Workspace Blueprints. */
export const WORKSPACE_BLUEPRINTS = Object.freeze(RAW_BLUEPRINTS.map(createBlueprint));

const BLUEPRINT_BY_ID = Object.freeze(
  Object.fromEntries(WORKSPACE_BLUEPRINTS.map((blueprint) => [blueprint.id, blueprint])),
);

/* ─────────────────────────────────────────────────────────────────────────────
 * 2. Pure helpers — validation, filtering, mini-map SVG, protocol, world apply
 * ───────────────────────────────────────────────────────────────────────────── */

/** Looks up a blueprint by id. */
export function getBlueprint(id) {
  if (id && typeof id === 'object') return BLUEPRINT_BY_ID[String(id.id ?? '')] || null;
  return BLUEPRINT_BY_ID[String(id ?? '').trim()] || null;
}

/** Validates a blueprint against canonical modes, layouts, dimming, refresh and panel ranges. */
export function validateBlueprint(blueprint) {
  const errors = [];
  if (!blueprint || typeof blueprint !== 'object') return ['blueprint must be an object'];
  if (!blueprint.id || typeof blueprint.id !== 'string') errors.push('id is required');
  if (!blueprint.name || typeof blueprint.name !== 'string') errors.push('name is required');
  if (!MODE_BY_ID[blueprint.mode]) errors.push(`mode must be one of ${MODES.map((m) => m.id).join(', ')}`);
  if (!LAYOUT_BY_ID[blueprint.layout]) errors.push(`layout must be one of ${Object.keys(LAYOUT_BY_ID).join(', ')}`);
  if (!Number.isInteger(blueprint.dimming) || blueprint.dimming < DIMING_MIN || blueprint.dimming > DIMING_MAX) {
    errors.push('dimming must be an integer 0..5');
  }
  if (!REFRESH_RATES.includes(blueprint.refreshHz)) errors.push('refreshHz must be 72, 90 or 120');
  if (!Array.isArray(blueprint.panels) || blueprint.panels.length === 0) {
    errors.push('panels must contain at least one panel');
  } else {
    blueprint.panels.forEach((panel, index) => {
      if (!panel || typeof panel !== 'object') {
        errors.push(`panels[${index}] must be an object`);
        return;
      }
      if (!panel.appId || typeof panel.appId !== 'string') errors.push(`panels[${index}].appId is required`);
      if (!panel.label || typeof panel.label !== 'string') errors.push(`panels[${index}].label is required`);
      ['yawDeg', 'pitchDeg', 'depthM', 'widthDeg', 'curve'].forEach((field) => {
        if (!Number.isFinite(panel[field])) errors.push(`panels[${index}].${field} must be finite`);
      });
    });
  }
  if (!blueprint.voiceCommand || typeof blueprint.voiceCommand !== 'string') errors.push('voiceCommand is required');
  if (!Number.isFinite(blueprint.estimatedWatts) || blueprint.estimatedWatts <= 0) errors.push('estimatedWatts must be positive');
  if (!Number.isFinite(blueprint.batteryHours) || blueprint.batteryHours <= 0) errors.push('batteryHours must be positive');
  return errors;
}

/**
 * Filters blueprints by category, canonical mode and whitespace-tokenized full-text query.
 * Empty / `all` / `*` category and mode values disable that facet.
 */
export function filterBlueprints(blueprints, { category = 'all', mode = 'all', query = '' } = {}) {
  const list = Array.isArray(blueprints) ? blueprints : WORKSPACE_BLUEPRINTS;
  const categoryKey = String(category ?? 'all').trim().toLowerCase();
  const modeKey = String(mode ?? 'all').trim().toLowerCase();
  const tokens = String(query ?? '').trim().toLowerCase().split(/\s+/).filter(Boolean);
  const skipCategory = !categoryKey || categoryKey === 'all' || categoryKey === '*';
  const skipMode = !modeKey || modeKey === 'all' || modeKey === '*';

  return list.filter((blueprint) => {
    if (!blueprint || typeof blueprint !== 'object') return false;
    if (!skipCategory && String(blueprint.category || '').toLowerCase() !== categoryKey) return false;
    if (!skipMode && String(blueprint.mode || '').toLowerCase() !== modeKey) return false;
    if (!tokens.length) return true;
    const panels = Array.isArray(blueprint.panels) ? blueprint.panels : [];
    const haystack = [
      blueprint.id,
      blueprint.name,
      blueprint.category,
      blueprint.mode,
      MODE_BY_ID[blueprint.mode]?.label,
      blueprint.layout,
      LAYOUT_BY_ID[blueprint.layout]?.label,
      blueprint.voiceCommand,
      ...panels.flatMap((panel) => [panel.appId, panel.label]),
    ]
      .filter(Boolean)
      .join(' ')
      .toLowerCase();
    return tokens.every((token) => haystack.includes(token));
  });
}

function miniMapPoint(cx, cy, radius, angleDeg) {
  const rad = degToRad(angleDeg);
  return {
    x: round2(cx + Math.sin(rad) * radius),
    y: round2(cy - Math.cos(rad) * radius),
  };
}

function appAccent(appId, index = 0) {
  return APP_BY_ID[appId]?.color || PANEL_ACCENT_PALETTE[index % PANEL_ACCENT_PALETTE.length];
}

function truncateLabel(label, max = 13) {
  const text = String(label ?? '').trim();
  return text.length > max ? `${text.slice(0, max - 1)}…` : text;
}

/**
 * Renders a crisp top-down 6DoF curved-arc schematic as an SVG string.
 * Shows the user's 70° FOV cone, depth rings and every panel's angular placement.
 */
export function buildBlueprintMiniMapSvg(blueprint, { width = 320, height = 200 } = {}) {
  const w = clamp(Math.round(finiteNumber(width, 320)), 140, 1200);
  const h = clamp(Math.round(finiteNumber(height, 200)), 90, 800);
  const panels = Array.isArray(blueprint?.panels) ? blueprint.panels : [];
  const name = String(blueprint?.name ?? 'Blueprint');
  const id = String(blueprint?.id ?? '');
  const labelText = `Top-down 6DoF layout for ${name}: 70 degree FOV cone with ${panels.length} panel${panels.length === 1 ? '' : 's'}`;

  const userX = round2(w / 2);
  const userY = h - 18;
  const safePanels = panels.map((panel, index) => ({
    panel,
    index,
    yawDeg: clamp(finiteNumber(panel?.yawDeg, 0), -180, 180),
    pitchDeg: clamp(finiteNumber(panel?.pitchDeg, 0), -60, 60),
    depthM: clamp(finiteNumber(panel?.depthM, 2), 0.4, 8),
    widthDeg: clamp(finiteNumber(panel?.widthDeg, 30), 4, 120),
    curve: clamp(finiteNumber(panel?.curve, 0), 0, 60),
    label: String(panel?.label ?? panel?.appId ?? `Panel ${index + 1}`),
    appId: String(panel?.appId ?? ''),
  }));

  const maxDepth = Math.max(1.6, ...safePanels.map((entry) => entry.depthM));
  const maxLateral = Math.max(
    1,
    ...safePanels.map((entry) => Math.abs(Math.sin(degToRad(entry.yawDeg))) * entry.depthM + 0.35),
  );
  const verticalScale = (userY - 14) / maxDepth;
  const horizontalScale = (w / 2 - 10) / maxLateral;
  const scale = Math.max(4, Math.min(verticalScale, horizontalScale));

  const sinHalfFov = Math.sin(degToRad(FOV_HALF_DEG));
  const cosHalfFov = Math.cos(degToRad(FOV_HALF_DEG));
  const maxConeRadius = Math.min((userY - 8) / cosHalfFov, (w / 2 - 8) / sinHalfFov);
  const coneRadius = round2(Math.max(18, Math.min(maxConeRadius, maxDepth * scale * 1.02)));
  const coneLeft = miniMapPoint(userX, userY, coneRadius, -FOV_HALF_DEG);
  const coneRight = miniMapPoint(userX, userY, coneRadius, FOV_HALF_DEG);
  const fovLabelY = round2(Math.max(11, userY - coneRadius - 3));

  const parts = [];
  parts.push(
    `<svg xmlns="http://www.w3.org/2000/svg" class="tg-minimap" viewBox="0 0 ${w} ${h}" width="${w}" height="${h}" role="img" aria-label="${escapeXml(labelText)}" data-blueprint-id="${escapeXml(id)}" data-panel-count="${panels.length}">`,
    `<title>${escapeXml(labelText)}</title>`,
    `<rect x="0" y="0" width="${w}" height="${h}" rx="12" fill="#080b13" stroke="rgba(148,163,184,0.2)" stroke-width="1"/>`,
  );

  // Depth rings (0.5x and 1.0x max depth) inside the FOV cone.
  [0.5, 1].forEach((fraction) => {
    const ringRadius = round2(maxDepth * scale * fraction);
    if (ringRadius < 10 || ringRadius > coneRadius + 0.5) return;
    const ringLeft = miniMapPoint(userX, userY, ringRadius, -FOV_HALF_DEG);
    const ringRight = miniMapPoint(userX, userY, ringRadius, FOV_HALF_DEG);
    parts.push(
      `<path class="tg-depth-ring" d="M ${ringLeft.x} ${ringLeft.y} A ${ringRadius} ${ringRadius} 0 0 1 ${ringRight.x} ${ringRight.y}" fill="none" stroke="rgba(148,163,184,0.28)" stroke-width="1" stroke-dasharray="3 4"/>`,
    );
  });

  // 70° FOV cone.
  parts.push(
    `<path class="tg-fov-cone" d="M ${userX} ${userY} L ${coneLeft.x} ${coneLeft.y} A ${coneRadius} ${coneRadius} 0 0 1 ${coneRight.x} ${coneRight.y} Z" fill="rgba(56,189,248,0.09)" stroke="rgba(56,189,248,0.55)" stroke-width="1.2" stroke-dasharray="5 4"/>`,
    `<text class="tg-fov-label" x="${userX}" y="${fovLabelY}" text-anchor="middle" font-family="ui-monospace, SFMono-Regular, Menlo, monospace" font-size="9" letter-spacing="0.8" fill="rgba(125,211,252,0.85)">70° FOV</text>`,
  );

  // Panels, rendered as curved arc segments around the user.
  safePanels.forEach((entry) => {
    const { panel, index, yawDeg, pitchDeg, depthM, widthDeg, label, appId } = entry;
    const projectedDepth = depthM * Math.cos(degToRad(pitchDeg));
    const radius = Math.max(6, projectedDepth * scale);
    const start = miniMapPoint(userX, userY, radius, yawDeg - widthDeg / 2);
    const end = miniMapPoint(userX, userY, radius, yawDeg + widthDeg / 2);
    const mid = miniMapPoint(userX, userY, radius, yawDeg);
    const color = appAccent(appId, index);
    const labelX = clamp(mid.x, Math.min(24, w / 2), Math.max(w - 24, w / 2));
    const labelY = clamp(mid.y - 8, 14, h - 22);
    const title = `${label} · yaw ${round1(yawDeg)}° · pitch ${round1(pitchDeg)}° · ${depthM.toFixed(2)}m · ${Math.round(widthDeg)}° wide · ${Math.round(entry.curve)}° curve`;
    parts.push(
      `<g class="tg-panel" data-panel-index="${index}" data-app-id="${escapeXml(appId)}" data-yaw="${round1(yawDeg)}" data-pitch="${round1(pitchDeg)}">`,
      `<title>${escapeXml(title)}</title>`,
      `<path class="tg-panel-arc" d="M ${start.x} ${start.y} A ${radius} ${radius} 0 0 1 ${end.x} ${end.y}" fill="none" stroke="${color}" stroke-width="${clamp(widthDeg / 7, 3.5, 8)}" stroke-linecap="round" opacity="0.92"/>`,
      `<circle class="tg-panel-dot" cx="${mid.x}" cy="${mid.y}" r="2" fill="${color}"/>`,
      `<text class="tg-map-label" x="${round2(labelX)}" y="${round2(labelY)}" text-anchor="middle" font-family="ui-sans-serif, system-ui, -apple-system, sans-serif" font-size="8.5" font-weight="600" fill="#e2e8f0" paint-order="stroke" stroke="#080b13" stroke-width="2.5" stroke-linejoin="round">${escapeXml(truncateLabel(label))}</text>`,
      `</g>`,
    );
  });

  // User marker at the bottom centre.
  parts.push(
    `<g class="tg-user-marker">`,
    `<circle cx="${userX}" cy="${userY}" r="5" fill="rgba(255,46,88,0.22)" stroke="#ff2e58" stroke-width="1.5"/>`,
    `<circle cx="${userX}" cy="${userY}" r="1.8" fill="#ff2e58"/>`,
    `<text x="${userX}" y="${Math.min(h - 3, userY + 13)}" text-anchor="middle" font-family="ui-monospace, SFMono-Regular, Menlo, monospace" font-size="8" letter-spacing="1" fill="rgba(255,140,160,0.9)">YOU</text>`,
    `</g>`,
    `</svg>`,
  );
  return parts.join('');
}

/**
 * Compiles a blueprint into the exact ordered canonical AuraCommand JSON sequence
 * (`{ name, parameters }`): mode → arrange → dimming → refresh → open each panel.
 */
export function buildBlueprintProtocolSequence(blueprint) {
  if (!blueprint || typeof blueprint !== 'object') return [];
  const panels = Array.isArray(blueprint.panels) ? blueprint.panels : [];
  if (!panels.length) return [];

  const layoutDefaults = BLUEPRINT_LAYOUT_DEFAULTS[blueprint.layout]
    || BLUEPRINT_LAYOUT_DEFAULTS.panoramic_arc;
  const dimming = clamp(Math.round(finiteNumber(blueprint.dimming, 2)), DIMING_MIN, DIMING_MAX);
  const refreshHz = REFRESH_RATES.includes(Number(blueprint.refreshHz)) ? Number(blueprint.refreshHz) : 90;

  const commands = [
    {
      name: 'switch_mode',
      parameters: { mode: blueprint.mode },
    },
    {
      name: 'arrange_workspace',
      parameters: {
        layout: blueprint.layout,
        radiusMeters: layoutDefaults.radiusMeters,
        curvatureDeg: layoutDefaults.curvatureDeg,
      },
    },
    {
      name: 'set_electrochromic_dimming',
      parameters: { level: dimming },
    },
    {
      name: 'set_refresh_rate',
      parameters: { hz: refreshHz },
    },
  ];

  panels.forEach((panel) => {
    const appId = String(panel?.appId ?? '').trim();
    if (!appId) return;
    commands.push({
      name: 'open_app',
      parameters: {
        target: appId,
        kind: panelKind(appId),
        slot: panelSlot(panel),
        widthMeters: panelWidthMeters(panel),
        aspectRatio: panelAspectRatio(appId),
        curveDeg: round2(clamp(finiteNumber(panel?.curve, 0), 0, MAX_CURVE_DEG)),
      },
    });
  });

  return commands;
}

/**
 * Applies a blueprint to a live SpatialWorld (or any `{ execute(name, args, meta) }` object).
 * Executes exactly `buildBlueprintProtocolSequence(blueprint)` in order.
 */
export function applyBlueprintToWorld(blueprint, world) {
  const protocol = buildBlueprintProtocolSequence(blueprint);
  const base = {
    blueprintId: blueprint?.id ?? null,
    ok: false,
    applied: false,
    executed: 0,
    failed: 0,
    commandCount: protocol.length,
    commands: protocol,
    results: [],
  };
  if (!world || typeof world.execute !== 'function') {
    return { ...base, reason: 'no-world', error: 'No SpatialWorld instance with execute() was provided.' };
  }
  if (!protocol.length) {
    return { ...base, reason: 'empty-sequence', error: 'Blueprint did not compile to any protocol commands.' };
  }

  const results = [];
  let executed = 0;
  let failed = 0;
  let resetExisting = false;
  protocol.forEach((command) => {
    try {
      const response = world.execute(command.name, { ...command.parameters }, { source: 'template_gallery' });
      executed += 1;
      const ok = !(response && response.ok === false);
      if (!ok) failed += 1;
      results.push({ name: command.name, ok, response: response ?? null });
      // Live SpatialWorld instances auto-add preset panels on switch_mode.
      // Atomically clear those unpinned defaults (and any prior panels) so the
      // blueprint's exact panel list materializes instead of stacking on top.
      if (
        command.name === 'switch_mode'
        && Array.isArray(world.windows)
        && world.windows.some((win) => !win.pinned)
      ) {
        try {
          const cleared = world.execute('close_app', { closeAll: true }, { source: 'template_gallery' });
          resetExisting = !(cleared && cleared.ok === false);
        } catch {
          resetExisting = false;
        }
      }
    } catch (error) {
      failed += 1;
      results.push({
        name: command.name,
        ok: false,
        error: error instanceof Error ? error.message : String(error),
      });
    }
  });

  const ok = failed === 0;
  return {
    ...base,
    ok,
    applied: ok,
    partial: !ok && executed > 0,
    executed,
    failed,
    resetExisting,
    results,
  };
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 3. Styles
 * ───────────────────────────────────────────────────────────────────────────── */

export const BLUEPRINT_GALLERY_CSS = `
.tg-shell{--tg-bg:#07090f;--tg-panel:rgba(16,20,31,.86);--tg-panel-2:rgba(22,27,41,.92);--tg-border:rgba(148,163,184,.18);--tg-border-hot:rgba(255,46,88,.5);--tg-text:#e8edf7;--tg-muted:#8b97ad;--tg-crimson:#ff2e58;--tg-cyan:#38bdf8;--tg-gold:#f5c451;position:relative;font-family:"Inter",ui-sans-serif,system-ui,-apple-system,"Segoe UI",sans-serif;color:var(--tg-text);background:radial-gradient(1200px 520px at 12% -12%,rgba(255,46,88,.14),transparent 60%),radial-gradient(900px 480px at 100% 0%,rgba(56,189,248,.1),transparent 58%),var(--tg-bg);border:1px solid var(--tg-border);border-radius:22px;padding:24px;overflow:hidden;box-sizing:border-box;line-height:1.45}
.tg-shell *,.tg-shell *::before,.tg-shell *::after{box-sizing:border-box}
.tg-head{display:flex;flex-wrap:wrap;justify-content:space-between;align-items:flex-end;gap:16px;margin-bottom:18px}
.tg-kicker{margin:0 0 6px;font:600 11px/1.2 ui-monospace,SFMono-Regular,Menlo,monospace;letter-spacing:.16em;text-transform:uppercase;color:var(--tg-crimson)}
.tg-title{margin:0;font-size:clamp(22px,3vw,32px);letter-spacing:-.02em;font-weight:750}
.tg-sub{margin:8px 0 0;max-width:62ch;color:var(--tg-muted);font-size:14px}
.tg-stats{display:flex;flex-wrap:wrap;gap:8px}
.tg-stat{display:inline-flex;align-items:center;gap:6px;padding:6px 10px;border-radius:999px;border:1px solid var(--tg-border);background:rgba(255,255,255,.03);font:600 11px/1.2 ui-monospace,SFMono-Regular,Menlo,monospace;color:#cbd5e1;white-space:nowrap}
.tg-stat strong{color:#fff}
.tg-controls{display:flex;flex-wrap:wrap;gap:12px;align-items:center;justify-content:space-between;margin-bottom:16px}
.tg-cats{display:flex;flex-wrap:wrap;gap:7px}
.tg-pill{appearance:none;border:1px solid var(--tg-border);background:rgba(255,255,255,.035);color:#cbd5e1;font:600 12px/1 inherit;padding:8px 12px;border-radius:999px;cursor:pointer;transition:border-color .15s,background .15s,color .15s,transform .15s;display:inline-flex;align-items:center;gap:6px}
.tg-pill:hover{border-color:rgba(255,255,255,.32);color:#fff;transform:translateY(-1px)}
.tg-pill.is-active{background:linear-gradient(135deg,rgba(255,46,88,.24),rgba(56,189,248,.16));border-color:var(--tg-border-hot);color:#fff;box-shadow:0 0 0 1px rgba(255,46,88,.18) inset}
.tg-pill .tg-pill-count{font:600 10px/1 ui-monospace,SFMono-Regular,Menlo,monospace;opacity:.65}
.tg-tools{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
.tg-search{position:relative;display:flex;align-items:center}
.tg-sr{position:absolute;width:1px;height:1px;padding:0;margin:-1px;overflow:hidden;clip:rect(0,0,0,0);white-space:nowrap;border:0}
.tg-input,.tg-select{appearance:none;background:rgba(8,11,19,.85);border:1px solid var(--tg-border);color:#e8edf7;border-radius:10px;padding:9px 12px;font:500 13px/1.2 inherit;outline:none;transition:border-color .15s,box-shadow .15s}
.tg-input{min-width:220px;padding-left:32px}
.tg-input:focus,.tg-select:focus{border-color:rgba(56,189,248,.65);box-shadow:0 0 0 3px rgba(56,189,248,.16)}
.tg-search-icon{position:absolute;left:11px;color:#7b8aa3;font-size:13px;pointer-events:none}
.tg-select{padding-right:28px;cursor:pointer}
.tg-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(255px,1fr));gap:12px;margin-bottom:18px}
.tg-card{position:relative;display:flex;flex-direction:column;gap:9px;padding:13px;border-radius:16px;border:1px solid var(--tg-border);background:linear-gradient(160deg,rgba(24,29,45,.92),rgba(12,15,25,.92));cursor:pointer;transition:border-color .16s,transform .16s,box-shadow .16s;text-align:left}
.tg-card:hover{border-color:rgba(255,255,255,.28);transform:translateY(-2px)}
.tg-card.is-selected{border-color:var(--tg-border-hot);box-shadow:0 0 0 1px rgba(255,46,88,.22) inset,0 14px 34px -20px rgba(255,46,88,.6)}
.tg-card.is-applied::after{content:"APPLIED";position:absolute;top:10px;right:10px;padding:3px 6px;border-radius:5px;font:700 8px/1 ui-monospace,SFMono-Regular,Menlo,monospace;letter-spacing:.1em;color:#04140d;background:#2dffb3}
.tg-card-top{display:flex;align-items:center;justify-content:space-between;gap:8px}
.tg-badge{display:inline-flex;align-items:center;gap:5px;padding:3px 7px;border-radius:999px;font:650 10px/1.2 ui-monospace,SFMono-Regular,Menlo,monospace;letter-spacing:.04em;text-transform:uppercase;color:#dbe7ff;background:rgba(56,189,248,.12);border:1px solid rgba(56,189,248,.28)}
.tg-badge.tg-badge-cat{color:#ffd7df;background:rgba(255,46,88,.12);border-color:rgba(255,46,88,.3)}
.tg-card-mini{border-radius:11px;overflow:hidden;border:1px solid rgba(148,163,184,.12);background:#080b13;line-height:0}
.tg-card-mini svg{display:block;width:100%;height:auto}
.tg-card-title{margin:0;font-size:14.5px;line-height:1.25;font-weight:700;letter-spacing:-.01em}
.tg-card-meta{display:flex;flex-wrap:wrap;gap:5px}
.tg-chip{display:inline-flex;align-items:center;gap:4px;padding:3px 6px;border-radius:6px;background:rgba(255,255,255,.045);border:1px solid rgba(148,163,184,.13);font:550 10px/1.25 ui-monospace,SFMono-Regular,Menlo,monospace;color:#aebbd0;white-space:nowrap}
.tg-chip.tg-chip-hot{color:#ffe1e7;border-color:rgba(255,46,88,.26);background:rgba(255,46,88,.1)}
.tg-chip.tg-chip-cyan{color:#d5f2ff;border-color:rgba(56,189,248,.26);background:rgba(56,189,248,.1)}
.tg-card-actions{display:flex;gap:6px;margin-top:auto;padding-top:4px}
.tg-btn{appearance:none;border:1px solid var(--tg-border);background:rgba(255,255,255,.04);color:#e2e8f0;border-radius:9px;padding:8px 10px;font:650 12px/1.15 inherit;cursor:pointer;transition:border-color .15s,background .15s,transform .15s;display:inline-flex;align-items:center;justify-content:center;gap:5px}
.tg-btn:hover{border-color:rgba(255,255,255,.34);background:rgba(255,255,255,.08)}
.tg-btn:active{transform:translateY(1px)}
.tg-btn-primary{flex:1;border-color:rgba(255,46,88,.6);background:linear-gradient(135deg,#ff2e58,#c9143a);color:#fff;box-shadow:0 10px 24px -14px rgba(255,46,88,.9)}
.tg-btn-primary:hover{background:linear-gradient(135deg,#ff4266,#d81b44);border-color:rgba(255,130,150,.8)}
.tg-btn-ghost{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:10.5px;letter-spacing:.03em}
.tg-btn-sm{padding:6px 8px;font-size:11px;border-radius:8px}
.tg-empty{grid-column:1/-1;padding:28px;text-align:center;border:1px dashed var(--tg-border);border-radius:16px;color:var(--tg-muted);font-size:14px}
.tg-empty strong{display:block;color:#fff;font-size:16px;margin-bottom:6px}
.tg-detail{border:1px solid var(--tg-border);border-radius:18px;background:linear-gradient(165deg,rgba(20,25,39,.9),rgba(10,13,22,.92));padding:18px;display:grid;gap:14px}
.tg-detail-head{display:flex;flex-wrap:wrap;justify-content:space-between;gap:12px;align-items:flex-start}
.tg-detail-title{margin:4px 0 0;font-size:clamp(18px,2.2vw,24px);letter-spacing:-.015em;line-height:1.15}
.tg-voice{margin:8px 0 0;color:#c7d2e5;font-size:13px}
.tg-voice span{color:var(--tg-gold);font:600 10px/1 ui-monospace,SFMono-Regular,Menlo,monospace;letter-spacing:.1em;text-transform:uppercase;display:block;margin-bottom:3px}
.tg-detail-actions{display:flex;flex-wrap:wrap;gap:8px}
.tg-detail-body{display:grid;grid-template-columns:minmax(220px,340px) minmax(0,1fr);gap:14px;align-items:start}
.tg-detail-map{border:1px solid rgba(148,163,184,.14);border-radius:14px;overflow:hidden;background:#080b13;line-height:0}
.tg-detail-map svg{display:block;width:100%;height:auto}
.tg-panel-table{width:100%;border-collapse:collapse;font-size:12px}
.tg-panel-table th{text-align:left;padding:6px 8px;color:#7f8da6;font:650 9.5px/1.2 ui-monospace,SFMono-Regular,Menlo,monospace;letter-spacing:.08em;text-transform:uppercase;border-bottom:1px solid var(--tg-border)}
.tg-panel-table td{padding:7px 8px;border-bottom:1px solid rgba(148,163,184,.09);color:#d6deec;vertical-align:middle}
.tg-panel-table tr:last-child td{border-bottom:none}
.tg-panel-name{display:flex;align-items:center;gap:7px;font-weight:650;color:#f1f5fb}
.tg-panel-dot-sm{width:7px;height:7px;border-radius:50%;flex:0 0 auto;background:var(--tg-cyan)}
.tg-mono{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:11px;color:#9fb0c9;white-space:nowrap}
.tg-status{margin:0;padding:10px 12px;border-radius:10px;border:1px solid var(--tg-border);background:rgba(255,255,255,.03);font-size:12.5px;color:#cbd5e1}
.tg-status.is-ok{border-color:rgba(45,255,179,.35);background:rgba(45,255,179,.08);color:#c9ffe9}
.tg-status.is-error{border-color:rgba(255,46,88,.45);background:rgba(255,46,88,.1);color:#ffd4dc}
.tg-status.is-preview{border-color:rgba(56,189,248,.35);background:rgba(56,189,248,.08);color:#d6f2ff}
.tg-modal-backdrop{position:fixed;inset:0;z-index:9999;display:flex;align-items:center;justify-content:center;padding:18px;background:rgba(2,4,9,.72);backdrop-filter:blur(7px)}
.tg-modal{width:min(760px,100%);max-height:86vh;display:flex;flex-direction:column;border-radius:18px;border:1px solid rgba(255,46,88,.36);background:linear-gradient(160deg,#141a29,#080b13);box-shadow:0 34px 90px -30px rgba(0,0,0,.95);overflow:hidden}
.tg-modal-head{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:14px 16px;border-bottom:1px solid var(--tg-border)}
.tg-modal-title{margin:0;font-size:15px;font-weight:700}
.tg-modal-kicker{margin:2px 0 0;color:var(--tg-muted);font:550 10px/1.3 ui-monospace,SFMono-Regular,Menlo,monospace;letter-spacing:.08em;text-transform:uppercase}
.tg-modal-body{padding:14px 16px;overflow:auto}
.tg-protocol{max-height:52vh;overflow:auto;margin:0;padding:14px;border-radius:12px;border:1px solid rgba(148,163,184,.16);background:#05070c;color:#c7f9e6;font:500 11.5px/1.55 ui-monospace,SFMono-Regular,Menlo,monospace;white-space:pre;tab-size:2}
.tg-modal-foot{display:flex;flex-wrap:wrap;justify-content:space-between;gap:10px;align-items:center;padding:12px 16px;border-top:1px solid var(--tg-border);color:var(--tg-muted);font-size:12px}
.tg-icon-btn{appearance:none;border:1px solid var(--tg-border);background:rgba(255,255,255,.04);color:#e2e8f0;border-radius:8px;width:30px;height:30px;cursor:pointer;font-size:15px;line-height:1}
.tg-icon-btn:hover{border-color:rgba(255,255,255,.34)}
@media (max-width:720px){.tg-shell{padding:16px;border-radius:16px}.tg-detail-body{grid-template-columns:1fr}.tg-input{min-width:0;width:100%}.tg-tools{width:100%}.tg-search{flex:1 1 100%}}
@media (prefers-reduced-motion:reduce){.tg-shell *{transition:none!important}}
`;

function ensureBlueprintGalleryStyles(doc, fallbackParent) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(BLUEPRINT_STYLE_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = BLUEPRINT_STYLE_ID;
    style.setAttribute?.('data-tg-styles', '');
    style.textContent = BLUEPRINT_GALLERY_CSS;
    const parent = doc.head || doc.documentElement || fallbackParent || doc.body;
    if (parent && typeof parent.appendChild === 'function') parent.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 4. Markup builders
 * ───────────────────────────────────────────────────────────────────────────── */

function normalizeCategoryOption(value) {
  const key = String(value ?? '').trim().toLowerCase();
  if (!key || key === 'all' || key === '*') return 'All';
  const found = BLUEPRINT_CATEGORIES.find((category) => category.toLowerCase() === key);
  return found || 'All';
}

function normalizeModeOption(value) {
  const key = String(value ?? '').trim().toLowerCase();
  if (!key || key === 'all' || key === '*') return 'all';
  return MODE_BY_ID[key] ? key : 'all';
}

function dimmingLabel(level) {
  return DIM_LABELS[level] || `Level ${level}`;
}

function modeShortLabel(modeId) {
  return MODE_BY_ID[modeId]?.short || MODE_BY_ID[modeId]?.label || modeId;
}

function layoutLabel(layoutId) {
  return LAYOUT_BY_ID[layoutId]?.label || layoutId;
}

function panelCardsMarkup(blueprint) {
  return blueprint.panels
    .map((panel, index) => {
      const accent = appAccent(panel.appId, index);
      return `<tr data-panel-row="${index}">
        <td><span class="tg-panel-name"><span class="tg-panel-dot-sm" style="background:${escapeHtml(accent)}"></span>${escapeHtml(panel.label)}</span><div class="tg-mono">${escapeHtml(panel.appId)}</div></td>
        <td class="tg-mono">${panel.yawDeg > 0 ? '+' : ''}${panel.yawDeg}°</td>
        <td class="tg-mono">${panel.pitchDeg > 0 ? '+' : ''}${panel.pitchDeg}°</td>
        <td class="tg-mono">${panel.depthM.toFixed(2)}m</td>
        <td class="tg-mono">${panel.widthDeg}°</td>
        <td class="tg-mono">${panel.curve}°</td>
      </tr>`;
    })
    .join('');
}

function blueprintCardMarkup(blueprint, state, protocol) {
  const selected = state.selectedId === blueprint.id;
  const applied = state.lastAppliedId === blueprint.id;
  const classes = ['tg-card', selected ? 'is-selected' : '', applied ? 'is-applied' : ''].filter(Boolean).join(' ');
  return `<article class="${classes}" data-tg-action="select" data-blueprint-id="${escapeHtml(blueprint.id)}" role="button" tabindex="0" aria-pressed="${selected ? 'true' : 'false'}">
    <div class="tg-card-top">
      <span class="tg-badge tg-badge-cat">${escapeHtml(blueprint.category)}</span>
      <span class="tg-chip tg-chip-cyan">${escapeHtml(modeShortLabel(blueprint.mode))}</span>
    </div>
    <div class="tg-card-mini">${buildBlueprintMiniMapSvg(blueprint, { width: 320, height: 168 })}</div>
    <h3 class="tg-card-title">${escapeHtml(blueprint.name)}</h3>
    <div class="tg-card-meta">
      <span class="tg-chip">${blueprint.panels.length} panels</span>
      <span class="tg-chip tg-chip-hot">${blueprint.refreshHz}Hz</span>
      <span class="tg-chip">dim ${blueprint.dimming}/5</span>
      <span class="tg-chip">${blueprint.estimatedWatts.toFixed(1)}W · ${blueprint.batteryHours.toFixed(1)}h</span>
    </div>
    <div class="tg-card-actions">
      <button type="button" class="tg-btn tg-btn-primary tg-btn-sm" data-tg-action="apply" data-blueprint-id="${escapeHtml(blueprint.id)}">Apply to Live Simulator</button>
      <button type="button" class="tg-btn tg-btn-ghost tg-btn-sm" data-tg-action="protocol" data-blueprint-id="${escapeHtml(blueprint.id)}" title="Preview canonical AuraCommand JSON">${protocol.length} cmds</button>
    </div>
  </article>`;
}

function detailMarkup(blueprint, state, protocol) {
  if (!blueprint) {
    return `<div class="tg-empty"><strong>No blueprint selected</strong>Clear the search or pick another category to browse all 12 spatial setups.</div>`;
  }
  const statusClass = state.statusTone === 'ok' ? 'is-ok' : state.statusTone === 'error' ? 'is-error' : state.statusTone === 'preview' ? 'is-preview' : '';
  const modeLabel = MODE_BY_ID[blueprint.mode]?.label || blueprint.mode;
  return `<div class="tg-detail-head">
      <div>
        <span class="tg-badge tg-badge-cat">${escapeHtml(blueprint.category)}</span>
        <span class="tg-badge">${escapeHtml(modeLabel)}</span>
        <h3 class="tg-detail-title">${escapeHtml(blueprint.name)}</h3>
        <p class="tg-voice"><span>Voice trigger</span>“${escapeHtml(blueprint.voiceCommand)}”</p>
      </div>
      <div class="tg-detail-actions">
        <button type="button" class="tg-btn tg-btn-primary" data-tg-action="apply" data-blueprint-id="${escapeHtml(blueprint.id)}">Apply to Live Simulator</button>
        <button type="button" class="tg-btn" data-tg-action="protocol" data-blueprint-id="${escapeHtml(blueprint.id)}">Preview Protocol JSON</button>
      </div>
    </div>
    <div class="tg-card-meta">
      <span class="tg-chip tg-chip-cyan">${escapeHtml(layoutLabel(blueprint.layout))}</span>
      <span class="tg-chip tg-chip-hot">${blueprint.refreshHz}Hz · ${blueprint.dimming}/5 ${escapeHtml(dimmingLabel(blueprint.dimming))}</span>
      <span class="tg-chip">${blueprint.estimatedWatts.toFixed(2)} W</span>
      <span class="tg-chip">${blueprint.batteryHours.toFixed(1)} h on 34.84 Wh Puck</span>
      <span class="tg-chip">${protocol.length} protocol commands</span>
    </div>
    <div class="tg-detail-body">
      <div class="tg-detail-map">${buildBlueprintMiniMapSvg(blueprint, { width: 420, height: 260 })}</div>
      <div>
        <table class="tg-panel-table" aria-label="Panel placement table">
          <thead><tr><th>Panel</th><th>Yaw</th><th>Pitch</th><th>Depth</th><th>Width</th><th>Curve</th></tr></thead>
          <tbody>${panelCardsMarkup(blueprint)}</tbody>
        </table>
      </div>
    </div>
    <p class="tg-status ${statusClass}" data-tg-status role="status">${escapeHtml(state.status)}</p>`;
}

function modalMarkup(blueprint, protocol) {
  if (!blueprint) return '';
  const json = JSON.stringify(protocol, null, 2);
  return `<div class="tg-modal-backdrop" data-tg-backdrop>
    <div class="tg-modal" data-tg-modal role="dialog" aria-modal="true" aria-label="Canonical AuraCommand JSON for ${escapeHtml(blueprint.name)}">
      <div class="tg-modal-head">
        <div>
          <h3 class="tg-modal-title">${escapeHtml(blueprint.name)}</h3>
          <p class="tg-modal-kicker">Canonical AuraCommand JSON · ${protocol.length} commands</p>
        </div>
        <button type="button" class="tg-icon-btn" data-tg-action="close-protocol" aria-label="Close protocol preview">×</button>
      </div>
      <div class="tg-modal-body">
        <pre class="tg-protocol" data-tg-protocol-json>${escapeHtml(json)}</pre>
      </div>
      <div class="tg-modal-foot">
        <span>switch_mode → arrange_workspace → set_electrochromic_dimming → set_refresh_rate → open_app ×${blueprint.panels.length}</span>
        <button type="button" class="tg-btn tg-btn-primary tg-btn-sm" data-tg-action="apply" data-blueprint-id="${escapeHtml(blueprint.id)}">Apply to Live Simulator</button>
      </div>
    </div>
  </div>`;
}

function buildGalleryMarkup(state) {
  const filtered = filterBlueprints(WORKSPACE_BLUEPRINTS, state);
  const selected = getBlueprint(state.selectedId);
  const selectedProtocol = selected ? buildBlueprintProtocolSequence(selected) : [];
  const counts = Object.fromEntries(BLUEPRINT_CATEGORIES.map((category) => [
    category,
    WORKSPACE_BLUEPRINTS.filter((blueprint) => blueprint.category === category).length,
  ]));

  const categoryPills = [`All`, ...BLUEPRINT_CATEGORIES]
    .map((category) => {
      const active = state.category === category;
      const count = category === 'All' ? WORKSPACE_BLUEPRINTS.length : counts[category];
      return `<button type="button" class="tg-pill${active ? ' is-active' : ''}" data-tg-action="category" data-category="${escapeHtml(category)}" role="tab" aria-selected="${active ? 'true' : 'false'}">${escapeHtml(category)}<span class="tg-pill-count">${count}</span></button>`;
    })
    .join('');

  const modeOptions = [`<option value="all"${state.mode === 'all' ? ' selected' : ''}>All modes</option>`]
    .concat(MODES.map((mode) => `<option value="${escapeHtml(mode.id)}"${state.mode === mode.id ? ' selected' : ''}>${escapeHtml(mode.label)}</option>`))
    .join('');

  const cards = filtered.length
    ? filtered.map((blueprint) => blueprintCardMarkup(blueprint, state, buildBlueprintProtocolSequence(blueprint))).join('')
    : `<div class="tg-empty" data-tg-empty><strong>No blueprints match</strong>Try another category or clear your search. <button type="button" class="tg-btn tg-btn-sm" data-tg-action="clear-filters" style="margin-left:8px">Clear filters</button></div>`;

  const worldLabel = state.worldConnected ? 'World connected' : 'Preview mode';

  return `<div class="tg-shell" data-tg-root>
    <div class="tg-head">
      <div>
        <p class="tg-kicker">12 Spatial Workspace Blueprints</p>
        <h2 class="tg-title">One-tap 6DoF blueprints for XREAL Aura</h2>
        <p class="tg-sub">Curated multi-app spatial setups across Coding, Cinema, Gaming, Travel, Creative and Focus. Preview the 70° FOV cone and canonical protocol sequence, then materialize live.</p>
      </div>
      <div class="tg-stats">
        <span class="tg-stat"><strong>${filtered.length}</strong>/${WORKSPACE_BLUEPRINTS.length} shown</span>
        <span class="tg-stat">Puck <strong>34.84 Wh</strong></span>
        <span class="tg-stat"><strong>${escapeHtml(worldLabel)}</strong></span>
      </div>
    </div>
    <div class="tg-controls">
      <div class="tg-cats" role="tablist" aria-label="Blueprint categories">${categoryPills}</div>
      <div class="tg-tools">
        <label class="tg-search">
          <span class="tg-sr">Search blueprints</span>
          <span class="tg-search-icon" aria-hidden="true">⌕</span>
          <input type="search" class="tg-input" data-tg-search placeholder="Search blueprints, apps, modes…" value="${escapeHtml(state.query)}" autocomplete="off" />
        </label>
        <select class="tg-select" data-tg-mode aria-label="Filter by spatial mode">${modeOptions}</select>
      </div>
    </div>
    <div class="tg-grid" data-tg-grid>${cards}</div>
    <section class="tg-detail" data-tg-detail aria-live="polite">${detailMarkup(selected, state, selectedProtocol)}</section>
    ${state.protocolOpen ? modalMarkup(selected, selectedProtocol) : ''}
  </div>`;
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 5. Interactive mount
 * ───────────────────────────────────────────────────────────────────────────── */

const mountedInstances = new Map();

function attrOf(el, name) {
  if (!el || typeof el.getAttribute !== 'function') return null;
  try {
    return el.getAttribute(name);
  } catch {
    return null;
  }
}

function closestAction(node) {
  if (!node) return null;
  if (typeof node.closest === 'function') {
    try {
      return node.closest('[data-tg-action]');
    } catch {
      return null;
    }
  }
  return null;
}

/**
 * Mounts the interactive 12 Spatial Workspace Blueprints gallery into `containerEl`.
 * Options: `{ world, onApplyBlueprint, onSelectBlueprint, initialCategory, initialMode,
 * initialQuery, initialBlueprintId }`. Returns `{ setCategory, selectBlueprint,
 * applyBlueprint, getState, destroy }` plus convenience setters.
 */
export function mountTemplateGallery(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    try {
      target = document.querySelector(containerEl);
    } catch {
      target = null;
    }
  }
  if (!target || typeof target !== 'object') return null;
  if (!('innerHTML' in target) && typeof target.appendChild !== 'function') return null;

  const opts = options && typeof options === 'object' ? options : {};
  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const previous = mountedInstances.get(target);
  if (previous && typeof previous.destroy === 'function') {
    try {
      previous.destroy();
    } catch {
      // Ignore a stale instance teardown failure and remount cleanly.
    }
  }

  ensureBlueprintGalleryStyles(doc, target);

  const state = {
    category: normalizeCategoryOption(opts.initialCategory ?? opts.category),
    mode: normalizeModeOption(opts.initialMode ?? opts.mode),
    query: typeof opts.initialQuery === 'string' ? opts.initialQuery : typeof opts.query === 'string' ? opts.query : '',
    selectedId: null,
    protocolOpen: false,
    status: 'Select a blueprint to preview its 6DoF layout, power budget and canonical protocol payload.',
    statusTone: 'idle',
    lastAppliedId: null,
  };

  let destroyed = false;

  function currentFiltered() {
    return filterBlueprints(WORKSPACE_BLUEPRINTS, {
      category: state.category,
      mode: state.mode,
      query: state.query,
    });
  }

  function pickInitialSelection() {
    const requested = getBlueprint(opts.initialBlueprintId ?? opts.selectedId);
    const filtered = currentFiltered();
    if (requested && (!filtered.length || filtered.some((blueprint) => blueprint.id === requested.id))) {
      return requested.id;
    }
    return (filtered[0] || WORKSPACE_BLUEPRINTS[0]).id;
  }

  function ensureSelectionVisible() {
    const filtered = currentFiltered();
    if (!filtered.length) return;
    if (!filtered.some((blueprint) => blueprint.id === state.selectedId)) {
      state.selectedId = filtered[0].id;
    }
  }

  state.selectedId = pickInitialSelection();

  function render() {
    if (destroyed) return;
    target.innerHTML = buildGalleryMarkup({
      ...state,
      worldConnected: Boolean(opts.world && typeof opts.world.execute === 'function'),
    });
  }

  const disposers = [];
  function listen(el, type, handler, listenerOpts) {
    if (!el || typeof el.addEventListener !== 'function') return;
    try {
      el.addEventListener(type, handler, listenerOpts);
      disposers.push(() => {
        try {
          el.removeEventListener?.(type, handler, listenerOpts);
        } catch {
          // ignore
        }
      });
    } catch {
      // ignore
    }
  }

  function setStatus(message, tone = 'idle') {
    state.status = String(message ?? '');
    state.statusTone = tone;
  }

  function selectBlueprintInternal(id, { silent = false, renderAfter = true } = {}) {
    const blueprint = getBlueprint(id);
    if (!blueprint) return null;
    const changed = state.selectedId !== blueprint.id;
    state.selectedId = blueprint.id;
    if (renderAfter) render();
    if (!silent && (changed || typeof opts.onSelectBlueprint === 'function')) {
      if (typeof opts.onSelectBlueprint === 'function') {
        try {
          opts.onSelectBlueprint(blueprint, getState());
        } catch {
          // A faulty listener must never break the gallery.
        }
      }
    }
    return blueprint;
  }

  function applyBlueprintInternal(id) {
    const blueprint = getBlueprint(id ?? state.selectedId);
    if (!blueprint) {
      const message = `Unknown blueprint "${String(id ?? '')}".`;
      setStatus(message, 'error');
      render();
      return { ok: false, applied: false, blueprintId: id ?? null, error: message };
    }
    const protocol = buildBlueprintProtocolSequence(blueprint);
    let rawResult;
    try {
      if (typeof opts.onApplyBlueprint === 'function') {
        rawResult = opts.onApplyBlueprint(blueprint, {
          world: opts.world || null,
          protocol,
          applyToWorld: (targetBlueprint = blueprint, targetWorld = opts.world) => applyBlueprintToWorld(targetBlueprint, targetWorld),
        });
      } else if (opts.world && typeof opts.world.execute === 'function') {
        rawResult = applyBlueprintToWorld(blueprint, opts.world);
      } else {
        rawResult = {
          ok: true,
          applied: false,
          previewOnly: true,
          reason: 'no-world',
          blueprintId: blueprint.id,
          commands: protocol,
        };
      }
    } catch (error) {
      rawResult = {
        ok: false,
        applied: false,
        blueprintId: blueprint.id,
        commands: protocol,
        error: error instanceof Error ? error.message : String(error),
      };
    }

    const result = rawResult && typeof rawResult === 'object' ? { ...rawResult } : { ok: rawResult !== false, applied: rawResult !== false };
    if (result.ok === undefined) result.ok = result.applied !== false;
    if (result.applied === undefined) {
      result.applied = Boolean(result.ok && (typeof opts.onApplyBlueprint === 'function' || (opts.world && typeof opts.world.execute === 'function')));
    }
    if (result.blueprintId === undefined) result.blueprintId = blueprint.id;
    if (result.protocol === undefined) result.protocol = protocol;

    if (!result.ok) {
      setStatus(`Could not apply “${blueprint.name}”: ${result.error || 'world rejected the protocol sequence'}`, 'error');
    } else if (result.applied) {
      state.lastAppliedId = blueprint.id;
      setStatus(`Applied “${blueprint.name}” → ${blueprint.panels.length} panels · ${blueprint.refreshHz}Hz · dim ${blueprint.dimming}/5 · ${protocol.length} protocol commands dispatched.`, 'ok');
    } else {
      state.lastAppliedId = blueprint.id;
      setStatus(`Previewed “${blueprint.name}” → ${protocol.length} canonical protocol commands ready. Connect a world or onApplyBlueprint handler to materialize live.`, 'preview');
    }
    render();
    return result;
  }

  function setCategory(category) {
    if (destroyed) return getState();
    state.category = normalizeCategoryOption(category);
    ensureSelectionVisible();
    render();
    return getState();
  }

  function setMode(mode) {
    if (destroyed) return getState();
    state.mode = normalizeModeOption(mode);
    ensureSelectionVisible();
    render();
    return getState();
  }

  function setQuery(query) {
    if (destroyed) return getState();
    state.query = String(query ?? '');
    ensureSelectionVisible();
    render();
    return getState();
  }

  function selectBlueprint(id) {
    if (destroyed) return null;
    return selectBlueprintInternal(id, { renderAfter: true });
  }

  function applyBlueprint(id) {
    if (destroyed) return { ok: false, applied: false, error: 'Gallery instance was destroyed.' };
    return applyBlueprintInternal(id);
  }

  function openProtocol(id) {
    if (destroyed) return getState();
    const blueprint = getBlueprint(id ?? state.selectedId);
    if (!blueprint) return getState();
    state.selectedId = blueprint.id;
    state.protocolOpen = true;
    render();
    return getState();
  }

  function closeProtocol() {
    if (destroyed) return getState();
    if (!state.protocolOpen) return getState();
    state.protocolOpen = false;
    render();
    return getState();
  }

  function getState() {
    const selected = getBlueprint(state.selectedId);
    const filtered = currentFiltered();
    return {
      category: state.category,
      mode: state.mode,
      query: state.query,
      selectedId: state.selectedId,
      selectedBlueprint: selected,
      protocolOpen: state.protocolOpen,
      filteredIds: filtered.map((blueprint) => blueprint.id),
      filteredCount: filtered.length,
      totalCount: WORKSPACE_BLUEPRINTS.length,
      blueprintCount: WORKSPACE_BLUEPRINTS.length,
      lastAppliedId: state.lastAppliedId,
      status: state.status,
      statusTone: state.statusTone,
      worldConnected: Boolean(opts.world && typeof opts.world.execute === 'function'),
      categories: [...BLUEPRINT_CATEGORIES],
    };
  }

  function handleClick(event) {
    if (destroyed) return;
    const node = event?.target;
    const actionEl = closestAction(node);
    if (!actionEl) {
      // Close the protocol modal when the click lands directly on its backdrop.
      if (state.protocolOpen && attrOf(node, 'data-tg-backdrop') !== null) {
        state.protocolOpen = false;
        render();
      }
      return;
    }
    const action = attrOf(actionEl, 'data-tg-action');
    const id = attrOf(actionEl, 'data-blueprint-id') || state.selectedId;
    if (action === 'category') {
      setCategory(attrOf(actionEl, 'data-category'));
    } else if (action === 'select') {
      selectBlueprintInternal(id, { renderAfter: true });
    } else if (action === 'apply') {
      applyBlueprintInternal(id);
    } else if (action === 'protocol') {
      openProtocol(id);
    } else if (action === 'close-protocol') {
      closeProtocol();
    } else if (action === 'clear-filters') {
      state.category = 'All';
      state.mode = 'all';
      state.query = '';
      ensureSelectionVisible();
      render();
    }
  }

  function handleInput(event) {
    if (destroyed) return;
    const node = event?.target;
    if (attrOf(node, 'data-tg-search') === null) return;
    state.query = typeof node.value === 'string' ? node.value : '';
    ensureSelectionVisible();
    render();
  }

  function handleChange(event) {
    if (destroyed) return;
    const node = event?.target;
    if (attrOf(node, 'data-tg-mode') === null) return;
    state.mode = normalizeModeOption(node.value);
    ensureSelectionVisible();
    render();
  }

  function handleKeydown(event) {
    if (destroyed) return;
    if (event?.key === 'Escape' && state.protocolOpen) {
      state.protocolOpen = false;
      render();
      return;
    }
    const actionEl = closestAction(event?.target);
    if (!actionEl) return;
    if (event.key === 'Enter' || event.key === ' ') {
      const action = attrOf(actionEl, 'data-tg-action');
      if (action === 'select' || action === 'category' || action === 'protocol' || action === 'close-protocol') {
        if (typeof event.preventDefault === 'function') event.preventDefault();
        handleClick(event);
      }
    }
  }

  listen(target, 'click', handleClick);
  listen(target, 'input', handleInput);
  listen(target, 'change', handleChange);
  listen(target, 'keydown', handleKeydown);
  if (typeof doc.addEventListener === 'function') listen(doc, 'keydown', handleKeydown);

  render();

  function destroy() {
    if (destroyed) return;
    destroyed = true;
    while (disposers.length) {
      const dispose = disposers.pop();
      try {
        dispose();
      } catch {
        // ignore
      }
    }
    if (mountedInstances.get(target) === api) mountedInstances.delete(target);
    state.protocolOpen = false;
    try {
      target.innerHTML = '';
    } catch {
      // ignore
    }
  }

  const api = {
    setCategory,
    selectBlueprint,
    applyBlueprint,
    getState,
    destroy,
    setMode,
    setQuery,
    openProtocol,
    closeProtocol,
  };
  mountedInstances.set(target, api);
  return api;
}
