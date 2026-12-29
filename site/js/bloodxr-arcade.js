// Blood Aura — Interactive Blood XR 12-World Live WASM Arcade Launcher & 3D Preview Stage.
//
// Standalone, zero-dependency ES module for the Blood Aura marketing site.
// No DOM access happens at import time, so every pure catalog/helper can be
// imported directly in Node tests and headless hosts.
//
// Pure exports:
//   BLOODXR_ARCADE_WORLDS, BLOODXR_ARCADE_WORLD_IDS, BLOODXR_ARCADE_WORLD_BY_ID,
//   ARCADE_CATEGORIES, ARCADE_CATEGORY_IDS, filterArcadeWorlds,
//   resolveArcadeWorld, normalizeArcadeCategory, normalizeSearchText,
//   WASM_MAGIC, WASM_VERSION, toUint8Array, inspectWasmHeader,
//   validateWasmHeader, normalizePointer, projectWorldPreviewFrame,
//   formatWasmBytes, BLOODXR_ARCADE_STYLE_ID, BLOODXR_ARCADE_CSS,
//   ensureBloodXrArcadeStyles, mountBloodXrArcade.
//
// `mountBloodXrArcade(containerEl, { world, onLaunchWorld, ... })` renders an
// obsidian-glass 12-world gallery with category filter pills, search, live WASM
// spec telemetry badges (`120 Hz`, `0 allocs`, `bxr.abi v1`), a live
// interactive 60fps additive-optics 3D preview canvas (drag to orbit, click to
// interact) and a "Boot Native Blood XR WASM" button that fetches and probes
// the real `./xr/<world>.wasm` binary before launch.

/* ── Small numeric helpers ─────────────────────────────────────────────────── */

const TAU = Math.PI * 2;
const DEG = Math.PI / 180;

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

const finiteNumber = (value, fallback = 0) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};

const roundTo = (value, places = 2) => {
  const factor = 10 ** places;
  const rounded = Math.round((value + Number.EPSILON) * factor) / factor;
  return rounded === 0 ? 0 : rounded;
};

const r2 = (value) => roundTo(value, 2);
const r3 = (value) => roundTo(value, 3);
const r4 = (value) => roundTo(value, 4);

function hexToRgba(color, alpha = 1) {
  const raw = String(color || '').trim();
  let hex = raw.startsWith('#') ? raw.slice(1) : raw;
  if (hex.length === 3) hex = hex.split('').map((ch) => ch + ch).join('');
  if (!/^[0-9a-f]{6}$/i.test(hex)) hex = 'ffffff';
  const int = Number.parseInt(hex, 16);
  const r = (int >> 16) & 255;
  const g = (int >> 8) & 255;
  const b = int & 255;
  return `rgba(${r}, ${g}, ${b}, ${clamp(finiteNumber(alpha, 1), 0, 1)})`;
}

/* ── Public constants ──────────────────────────────────────────────────────── */

export const DEVICE_NAME = 'XREAL Aura';
export const BLOODXR_COMPILER = 'Blood 0.0.25';
export const BLOODXR_TARGET_HZ = 120;
export const BLOODXR_BALANCED_HZ = 90;
export const BLOODXR_ABI = 'bxr.abi v1';
export const BLOODXR_ALLOCS_PER_FRAME = 0;
export const BLOODXR_ARCADE_STYLE_ID = 'bloodxr-arcade-styles';
export const STYLE_ELEMENT_ID = BLOODXR_ARCADE_STYLE_ID;
export const PREVIEW_VIEWBOX = Object.freeze({ width: 960, height: 540 });
export const PREVIEW_VIEW_WIDTH = PREVIEW_VIEWBOX.width;
export const PREVIEW_VIEW_HEIGHT = PREVIEW_VIEWBOX.height;
export const WASM_MAGIC = Object.freeze([0x00, 0x61, 0x73, 0x6d]);
export const WASM_VERSION = 1;
export const WASM_HEADER_BYTES = 8;

/** Preview preset id per world — each preset renders bespoke primitives. */
export const PREVIEW_PRESETS = Object.freeze({
  'blood-aura': 'stage-five-panel',
  'aura-pulse': 'pulse-neon-orbs',
  'aura-cinema': 'cinema-curved-screen',
  'aura-zen': 'zen-koi-ripples',
  'aura-solar': 'solar-orbiting-planets',
  'aura-beats': 'beats-pad-grid',
  'aura-whiteboard': 'whiteboard-prism-ribbons',
  'aura-tabletop': 'tabletop-8x8-grid',
  'aura-cyberdeck': 'cyberdeck-telemetry-pillars',
  'aura-earth': 'earth-holographic-globe',
  'aura-synth': 'synth-modular-rack',
  'aura-studio3d': 'studio3d-voxel-sculptor',
});

/* ── 1. Catalog: the 12 compiled Blood 0.0.25 WASM worlds ─────────────────── */

function worldDef(def) {
  const dimmingPreset = Object.freeze({
    level: def.dimming,
    label: def.dimmingLabel,
    mode: def.dimmingMode,
  });
  return Object.freeze({
    id: def.id,
    title: def.title,
    name: def.title,
    glyph: def.glyph,
    category: def.category,
    filterGroup: def.filterGroup,
    group: def.filterGroup,
    targetHz: def.targetHz,
    accent: def.accent,
    accent2: def.accent2,
    dimming: def.dimming,
    dimmingLabel: def.dimmingLabel,
    dimmingMode: def.dimmingMode,
    dimmingPreset,
    gesture: def.gesture,
    gestures: Object.freeze([...def.gestures]),
    instruction: def.gesture,
    previewPreset: def.previewPreset,
    preview: Object.freeze({ ...def.preview }),
    wasmFile: `${def.id}.wasm`,
    wasmPath: `./xr/${def.id}.wasm`,
    compiler: BLOODXR_COMPILER,
    abi: BLOODXR_ABI,
    allocs: BLOODXR_ALLOCS_PER_FRAME,
    tagline: def.tagline,
    description: def.description,
    keywords: Object.freeze([...def.keywords]),
  });
}

/**
 * All twelve compiled Blood 0.0.25 WASM worlds available in the Blood XR Arcade.
 * Every world exposes its exact `./xr/<file>.wasm` path, target refresh rate,
 * category, accent, dimming preset, bare-hand gesture instructions and a
 * bespoke 3D preview preset.
 */
export const BLOODXR_ARCADE_WORLDS = Object.freeze([
  worldDef({
    id: 'blood-aura',
    title: 'Blood Aura Stage',
    glyph: 'BA',
    category: 'OS Stage',
    filterGroup: 'productivity',
    targetHz: 120,
    accent: '#ff2e58',
    accent2: '#38bdf8',
    dimming: 2,
    dimmingLabel: 'Command Center · dim 2',
    dimmingMode: 'command_center',
    gesture: 'Open palm to summon the 5-petal launcher, pinch a pedestal to switch spatial modes, pinch the voice orb to cycle listening.',
    gestures: [
      'Open palm aims the 5-petal mode launcher',
      'Pinch one of the 5 mode pedestals to switch stage layout',
      'Pinch the reactive voice orb to cycle Idle → Listening → Thinking → Speaking',
    ],
    previewPreset: 'stage-five-panel',
    preview: { preset: 'stage-five-panel', count: 5, primaryKind: 'panel', columns: 5, description: 'Five floating glass panels in a curved arc above the mode pedestals.' },
    tagline: 'The orbital stage where every Blood XR world launches.',
    description: 'Additive-optics OS stage with a 16-panel pool, 5 mode pedestals, palm launcher and reactive voice orb — TARGET_HZ 120 with zero warm-frame allocations.',
    keywords: ['os', 'stage', 'hub', 'panels', 'pedestals', 'voice orb', 'command center', 'bxr'],
  }),
  worldDef({
    id: 'aura-pulse',
    title: 'Aura Pulse',
    glyph: 'AP',
    category: 'Arcade',
    filterGroup: 'gaming',
    targetHz: 120,
    accent: '#2dffb3',
    accent2: '#ff2d9c',
    dimming: 4,
    dimmingLabel: 'Hyper Gaming · dim 4',
    dimmingMode: 'hyper_gaming',
    gesture: 'Aim your hand ray at neon orbs and pinch to burst them — chain violet orbs for a 4× combo multiplier.',
    gestures: [
      'Point your index ray to lock the nearest neon orb',
      'Pinch to burst the orb and detonate a shockwave ring',
      'Chain violet orbs within 2 seconds for a 4× combo',
    ],
    previewPreset: 'pulse-neon-orbs',
    preview: { preset: 'pulse-neon-orbs', count: 12, primaryKind: 'orb', rings: 2, description: 'Twin bands of neon orbs orbit a pulsing white-hot core.' },
    tagline: 'Neon orb rhythm arcade at a locked 120 Hz.',
    description: 'Twelve orbiting neon targets wrap a reactive pulse core with combo scoring, shockwave rings and bare-hand ray targeting.',
    keywords: ['pulse', 'arcade', 'orbs', 'neon', 'combo', 'rhythm', 'game'],
  }),
  worldDef({
    id: 'aura-cinema',
    title: 'Aura Cinema',
    glyph: 'AC',
    category: 'Cinema',
    filterGroup: 'cinema',
    targetHz: 90,
    accent: '#ffb347',
    accent2: '#ff2e58',
    dimming: 5,
    dimmingLabel: 'IMAX Cinema · dim 5',
    dimmingMode: 'imax_cinema',
    gesture: 'Pinch the screen edge to resize, two-hand pinch to bend 18°–42° curvature, pinch the dimming rail to drop lenses to level 5.',
    gestures: [
      'Pinch-drag screen corners to resize the curved canvas',
      'Two-hand pinch bends curvature between 18° and 42°',
      'Pinch-drag the DIMMING slider to blackout at level 5',
    ],
    previewPreset: 'cinema-curved-screen',
    preview: { preset: 'cinema-curved-screen', count: 9, primaryKind: 'screen', columns: 9, rows: 5, curvatureDeg: 42, description: 'A 9-panel curved cinema screen with volume, curve and dimming rails.' },
    tagline: 'A 42° curved IMAX canvas dimmed to blackout.',
    description: 'Nine curved screen segments, four environment moods, hand sliders for volume/curvature/dimming and Bose spatial audio staging at 90 Hz.',
    keywords: ['cinema', 'imax', 'curved', 'screen', 'movie', 'theater', 'blackout'],
  }),
  worldDef({
    id: 'aura-zen',
    title: 'Aura Zen',
    glyph: 'AZ',
    category: 'Meditation',
    filterGroup: 'relax',
    targetHz: 90,
    accent: '#7dd3fc',
    accent2: '#fbcfe8',
    dimming: 1,
    dimmingLabel: 'Spatial Sandbox · dim 1',
    dimmingMode: 'spatial_party',
    gesture: 'Open palm stirs the koi pond current; a slow pinch releases a ripple, two-hand spread breathes the horizon ring.',
    gestures: [
      'Open palm sweeps and guides the koi current',
      'Slow pinch releases concentric pond ripples',
      'Two-hand spread breathes the horizon ring for box breathing',
    ],
    previewPreset: 'zen-koi-ripples',
    preview: { preset: 'zen-koi-ripples', count: 3, primaryKind: 'koi', ripples: 6, description: 'Three luminous koi circle a moonlit pond of expanding ripples.' },
    tagline: 'Bare-hand box breathing over a koi pond in passthrough.',
    description: 'A calm mixed-reality koi pond with expanding ripple rings, floating petals and a breath-paced horizon guided by slow hand gestures.',
    keywords: ['zen', 'meditation', 'koi', 'pond', 'ripples', 'breath', 'calm', 'relax', 'moon'],
  }),
  worldDef({
    id: 'aura-solar',
    title: 'Aura Solar',
    glyph: 'AS',
    category: 'Education',
    filterGroup: 'productivity',
    targetHz: 120,
    accent: '#f5c451',
    accent2: '#38bdf8',
    dimming: 2,
    dimmingLabel: 'Focus Pod · dim 2',
    dimmingMode: 'focus_pod',
    gesture: 'Point at a planet to pull its orbit card close; pinch to scale the solar system, twist both hands to tilt the ecliptic.',
    gestures: [
      'Point at an orbiting planet to pull its fact card close',
      'Pinch to scale the whole solar system toward you',
      'Two-hand twist tilts the ecliptic plane',
    ],
    previewPreset: 'solar-orbiting-planets',
    preview: { preset: 'solar-orbiting-planets', count: 8, primaryKind: 'planet', orbits: 8, description: 'Eight planets orbit a live sun along inclined rings.' },
    tagline: 'An eight-planet orrery you can grab and tilt.',
    description: 'Eight planets with distinct orbital speeds, inclinations and sizes circle a glowing sun, with a ringed giant and deep-field star motes.',
    keywords: ['solar', 'planets', 'orrery', 'orbit', 'education', 'space', 'astronomy', 'science'],
  }),
  worldDef({
    id: 'aura-beats',
    title: 'Aura Beats',
    glyph: 'AB',
    category: 'Music',
    filterGroup: 'creative',
    targetHz: 120,
    accent: '#b06bff',
    accent2: '#ff2d9c',
    dimming: 3,
    dimmingLabel: 'Focus Pod · dim 3',
    dimmingMode: 'focus_pod',
    gesture: 'Tap the 8×4 pad grid with your index ray to trigger samples; pinch-drag vertically to sweep the filter cutoff.',
    gestures: [
      'Tap any of the 32 pads with your index ray to play a sample',
      'Pinch-drag vertically to sweep filter cutoff',
      'Double-pinch a pad to latch a looping beat',
    ],
    previewPreset: 'beats-pad-grid',
    preview: { preset: 'beats-pad-grid', count: 32, primaryKind: 'pad', rows: 8, cols: 4, description: 'An 8×4 wall of pulsing drum pads above a live waveform.' },
    tagline: 'A 32-pad spatial beat deck at 120 Hz.',
    description: 'Eight rows by four columns of velocity-sensitive pads, a live waveform ribbon and filter sweeps driven by bare-hand taps.',
    keywords: ['beats', 'music', 'pads', 'sampler', 'drum', 'beat', 'audio', 'synth'],
  }),
  worldDef({
    id: 'aura-whiteboard',
    title: 'Aura Whiteboard',
    glyph: 'AW',
    category: 'Creative',
    filterGroup: 'creative',
    targetHz: 120,
    accent: '#38bdf8',
    accent2: '#b06bff',
    dimming: 2,
    dimmingLabel: 'Spatial Sandbox · dim 2',
    dimmingMode: 'spatial_party',
    gesture: 'Pinch to draw prism ribbons in mid-air; open palm erases, two-hand pinch grabs and moves the whole canvas.',
    gestures: [
      'Pinch and move to draw a luminous prism ribbon',
      'Open palm sweeps erase strokes in mid-air',
      'Two-hand pinch grabs and repositions the canvas',
    ],
    previewPreset: 'whiteboard-prism-ribbons',
    preview: { preset: 'whiteboard-prism-ribbons', count: 7, primaryKind: 'ribbon', ribbons: 7, description: 'Seven prism-colour ribbons flow across a floating glass canvas.' },
    tagline: 'Infinite mid-air canvas with prism-ink ribbons.',
    description: 'Seven flowing prism ribbons, floating sticky notes and a tool ring orbit a frame that can be grabbed, scaled and erased with bare hands.',
    keywords: ['whiteboard', 'creative', 'draw', 'prism', 'ribbons', 'canvas', 'notes', 'sketch'],
  }),
  worldDef({
    id: 'aura-tabletop',
    title: 'Aura Tabletop',
    glyph: 'AT',
    category: 'Tabletop',
    filterGroup: 'gaming',
    targetHz: 90,
    accent: '#ff8aa3',
    accent2: '#f5c451',
    dimming: 2,
    dimmingLabel: 'Spatial Sandbox · dim 2',
    dimmingMode: 'spatial_party',
    gesture: 'Pinch to lift and place pieces on the 8×8 board; two-hand twist rotates the table, flick to roll the dice.',
    gestures: [
      'Pinch a piece to lift it off the 8×8 board',
      'Two-hand twist rotates the table toward you',
      'Flick your wrist to roll the two dice',
    ],
    previewPreset: 'tabletop-8x8-grid',
    preview: { preset: 'tabletop-8x8-grid', count: 64, primaryKind: 'piece', rows: 8, cols: 8, description: 'A full 8×8 tabletop of luminous pieces with dice and focus cursor.' },
    tagline: 'A full 8×8 tabletop world with bare-hand dice.',
    description: 'Sixty-four glowing pieces on a tilted 8×8 board, a moving focus cursor, stacked pieces and two physics-rolled dice.',
    keywords: ['tabletop', 'board', 'chess', 'pieces', 'dice', 'game', 'strategy'],
  }),
  worldDef({
    id: 'aura-cyberdeck',
    title: 'Aura Cyber Deck',
    glyph: 'CD',
    category: 'Telemetry',
    filterGroup: 'productivity',
    targetHz: 120,
    accent: '#22d3ee',
    accent2: '#2dffb3',
    dimming: 4,
    dimmingLabel: 'Hyper Gaming · dim 4',
    dimmingMode: 'hyper_gaming',
    gesture: 'Point at telemetry pillars to expand live graphs; pinch-slide to scrub time, two-hand spread scales the 3D deck.',
    gestures: [
      'Point at a telemetry pillar to expand its live graph',
      'Pinch-slide across the deck to scrub telemetry history',
      'Two-hand spread scales the 3D operations deck',
    ],
    previewPreset: 'cyberdeck-telemetry-pillars',
    preview: { preset: 'cyberdeck-telemetry-pillars', count: 8, primaryKind: 'pillar', pillars: 8, description: 'Eight live telemetry pillars ring a glowing deck core above a grid.' },
    tagline: 'An operations deck of live telemetry pillars at 120 Hz.',
    description: 'Eight animated CPU/GPU/NPU/NET/PWR/TEMP/FPS/LAT pillars, a wireframe floor grid, data packets and a holographic deck core.',
    keywords: ['cyberdeck', 'cyber', 'telemetry', 'pillars', 'ops', 'monitor', 'deck', 'graph', 'metrics'],
  }),
  worldDef({
    id: 'aura-earth',
    title: 'Aura Earth',
    glyph: 'AE',
    category: 'Education',
    filterGroup: 'productivity',
    targetHz: 90,
    accent: '#38bdf8',
    accent2: '#2dffb3',
    dimming: 2,
    dimmingLabel: 'Focus Pod · dim 2',
    dimmingMode: 'focus_pod',
    gesture: 'Twist both hands to spin the holographic globe, point at a city beacon to open its callout, pinch to zoom the orbital flight arcs and polar aurora.',
    gestures: [
      'Two-hand twist spins the holographic Earth globe',
      'Point at one of the 6 city beacons to focus its callout',
      'Pinch-drag to zoom and tilt the orbital flight arcs',
    ],
    previewPreset: 'earth-holographic-globe',
    preview: { preset: 'earth-holographic-globe', count: 6, primaryKind: 'beacon', beacons: 6, arcs: 3, description: 'A holographic Earth globe with 6 city beacons, orbital flight arcs and a polar aurora.' },
    tagline: 'A holographic Earth globe with six live city beacons.',
    description: 'A rotating 3D holographic globe with lat/long wireframe, six glowing city beacons, three orbital flight arcs and a breathing polar aurora at 90 Hz.',
    keywords: ['earth', 'globe', 'hologram', 'beacons', 'cities', 'orbital', 'aurora', 'geography', 'planet', 'map'],
  }),
  worldDef({
    id: 'aura-synth',
    title: 'Aura Synth',
    glyph: 'SY',
    category: 'Music',
    filterGroup: 'creative',
    targetHz: 120,
    accent: '#ff2d9c',
    accent2: '#b06bff',
    dimming: 3,
    dimmingLabel: 'Focus Pod · dim 3',
    dimmingMode: 'focus_pod',
    gesture: 'Point at one of the five modules to audition its voice, pinch two jacks to patch a catenary cable, drag across the 16-bar oscilloscope to sweep harmonics.',
    gestures: [
      'Point at one of the 5 modular bays to focus its voice',
      'Pinch two jacks to patch a glowing catenary cable',
      'Drag across the 16-bar oscilloscope to shape harmonics',
    ],
    previewPreset: 'synth-modular-rack',
    preview: { preset: 'synth-modular-rack', count: 5, primaryKind: 'bay', bays: 5, cables: 6, bars: 16, description: 'Five modular synth bays linked by catenary patch cables over a 16-bar oscilloscope.' },
    tagline: 'A five-bay modular synthesizer you can patch in mid-air.',
    description: 'Five glowing modular bays (OSC, FILTER, ENV, LFO, FX), six animated catenary patch cables, live knobs and a 16-bar oscilloscope at 120 Hz.',
    keywords: ['synth', 'modular', 'synthesizer', 'cables', 'patch', 'oscilloscope', 'music', 'audio', 'oscillator', 'filter'],
  }),
  worldDef({
    id: 'aura-studio3d',
    title: 'Aura Studio 3D',
    glyph: 'S3',
    category: 'Creative',
    filterGroup: 'creative',
    targetHz: 120,
    accent: '#2dffb3',
    accent2: '#ff2d9c',
    dimming: 2,
    dimmingLabel: 'Spatial Sandbox · dim 2',
    dimmingMode: 'spatial_party',
    gesture: 'Pinch any voxel to extrude or carve the turntable sculpture, tap one of the five neon swatches to recolour it, grab the symmetry mirror plane to sculpt mirrored halves.',
    gestures: [
      'Pinch any voxel to extrude or carve the turntable sculpture',
      'Tap one of the 5 neon swatches to recolour the model',
      'Grab the symmetry mirror plane to sculpt mirrored halves',
    ],
    previewPreset: 'studio3d-voxel-sculptor',
    preview: { preset: 'studio3d-voxel-sculptor', count: 47, primaryKind: 'voxel', swatches: 5, description: 'A voxel and CAD turntable sculpture with five neon swatches and a symmetry mirror.' },
    tagline: 'A voxel and CAD turntable sculptor with symmetry mirror.',
    description: 'A rotating 3D voxel and CAD turntable sculpture with extruded blocks, five neon swatches, a glowing symmetry mirror plane and an XYZ axis gizmo at 120 Hz.',
    keywords: ['studio', '3d', 'voxel', 'cad', 'sculptor', 'turntable', 'swatches', 'mirror', 'symmetry', 'design'],
  }),
]);

export const BLOODXR_ARCADE_WORLD_IDS = Object.freeze(BLOODXR_ARCADE_WORLDS.map((world) => world.id));

export const BLOODXR_ARCADE_WORLD_BY_ID = Object.freeze(
  Object.fromEntries(BLOODXR_ARCADE_WORLDS.map((world) => [world.id, world])),
);

/* ── 2. Category filters ───────────────────────────────────────────────────── */

export const ARCADE_CATEGORIES = Object.freeze([
  Object.freeze({ id: 'all', label: 'All Worlds' }),
  Object.freeze({ id: 'gaming', label: 'Gaming' }),
  Object.freeze({ id: 'cinema', label: 'Cinema' }),
  Object.freeze({ id: 'creative', label: 'Creative' }),
  Object.freeze({ id: 'productivity', label: 'Productivity' }),
  Object.freeze({ id: 'relax', label: 'Relax' }),
]);

export const ARCADE_CATEGORY_IDS = Object.freeze(ARCADE_CATEGORIES.map((category) => category.id));

const CATEGORY_ALIASES = Object.freeze({
  all: 'all',
  '*': 'all',
  game: 'gaming',
  games: 'gaming',
  arcade: 'gaming',
  play: 'gaming',
  film: 'cinema',
  films: 'cinema',
  movie: 'cinema',
  movies: 'cinema',
  theater: 'cinema',
  theatre: 'cinema',
  art: 'creative',
  music: 'creative',
  create: 'creative',
  work: 'productivity',
  education: 'productivity',
  edu: 'productivity',
  zen: 'relax',
  meditation: 'relax',
  calm: 'relax',
  wellness: 'relax',
});

/**
 * Normalize a category filter input to one of ARCADE_CATEGORY_IDS.
 * Blank / missing input maps to `all`; unknown categories return null.
 */
export function normalizeArcadeCategory(category) {
  if (category === null || category === undefined) return 'all';
  const raw = normalizeSearchText(category);
  if (!raw) return 'all';
  if (ARCADE_CATEGORY_IDS.includes(raw)) return raw;
  if (Object.prototype.hasOwnProperty.call(CATEGORY_ALIASES, raw)) return CATEGORY_ALIASES[raw];
  for (const categoryDef of ARCADE_CATEGORIES) {
    if (normalizeSearchText(categoryDef.label) === raw) return categoryDef.id;
  }
  return null;
}

/** Lowercase, de-accent and collapse punctuation for deterministic search. */
export function normalizeSearchText(value) {
  return String(value ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

function searchHaystack(world) {
  return normalizeSearchText([
    world.id,
    world.title,
    world.glyph,
    world.category,
    world.filterGroup,
    world.targetHz ? `${world.targetHz} hz` : '',
    world.dimmingLabel,
    world.previewPreset,
    world.tagline,
    world.description,
    world.gesture,
    ...world.gestures,
    ...world.keywords,
  ].join(' '));
}

const WORLD_HAYSTACKS = new Map(BLOODXR_ARCADE_WORLDS.map((world) => [world.id, searchHaystack(world)]));

/** Resolve a world by id, title, wasm file/path or catalog object. */
export function resolveArcadeWorld(value) {
  if (!value) return null;
  if (typeof value === 'object') {
    if (typeof value.id === 'string') return BLOODXR_ARCADE_WORLD_BY_ID[value.id] || null;
    return null;
  }
  const raw = String(value).trim();
  if (!raw) return null;
  if (BLOODXR_ARCADE_WORLD_BY_ID[raw]) return BLOODXR_ARCADE_WORLD_BY_ID[raw];
  const lower = raw.toLowerCase();
  if (BLOODXR_ARCADE_WORLD_BY_ID[lower]) return BLOODXR_ARCADE_WORLD_BY_ID[lower];
  const normalized = lower.replace(/^\.?\//, '').replace(/^xr\//, '').replace(/\.wasm$/, '');
  if (BLOODXR_ARCADE_WORLD_BY_ID[normalized]) return BLOODXR_ARCADE_WORLD_BY_ID[normalized];
  const titleMatch = BLOODXR_ARCADE_WORLDS.find((world) => world.title.toLowerCase() === lower);
  return titleMatch || null;
}

/**
 * Deterministically filter the 12-world catalog by category and search query.
 * Every whitespace-separated query token must match id, title, category,
 * gesture instructions, preview preset, dimming label or keywords.
 * Unknown category ids yield an empty list (following filterCommands()).
 *
 * @param {string|{category?: string, query?: string, search?: string}} [category]
 * @param {string} [searchQuery]
 */
export function filterArcadeWorlds(category = 'all', searchQuery = '') {
  let rawCategory = category;
  let rawQuery = searchQuery;
  if (category && typeof category === 'object') {
    rawCategory = category.category ?? 'all';
    rawQuery = category.query ?? category.search ?? '';
  }
  const normalizedCategory = normalizeArcadeCategory(rawCategory);
  if (normalizedCategory === null) return [];
  const tokens = normalizeSearchText(rawQuery).split(' ').filter(Boolean);
  return BLOODXR_ARCADE_WORLDS.filter((world) => {
    if (normalizedCategory !== 'all' && world.filterGroup !== normalizedCategory) return false;
    if (!tokens.length) return true;
    const haystack = WORLD_HAYSTACKS.get(world.id) || '';
    return tokens.every((token) => haystack.includes(token));
  });
}

/* ── 3. WASM header validation & probing helpers ──────────────────────────── */

/** Convert ArrayBuffer / TypedArray / DataView / Buffer / byte array to Uint8Array. */
export function toUint8Array(bytes) {
  if (bytes === null || bytes === undefined) return null;
  if (bytes instanceof Uint8Array) return bytes;
  if (typeof ArrayBuffer !== 'undefined' && bytes instanceof ArrayBuffer) return new Uint8Array(bytes);
  if (typeof SharedArrayBuffer !== 'undefined' && bytes instanceof SharedArrayBuffer) return new Uint8Array(bytes);
  if (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView(bytes)) {
    return new Uint8Array(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  }
  if (Array.isArray(bytes)) {
    if (!bytes.every((value) => Number.isInteger(value) && value >= 0 && value <= 255)) return null;
    return Uint8Array.from(bytes);
  }
  return null;
}

/**
 * Inspect a WebAssembly binary header: magic `\0asm` and little-endian v1.
 * Returns a detailed descriptor with `ok`, `reason`, `version` and `byteLength`.
 */
export function inspectWasmHeader(bytes) {
  const view = toUint8Array(bytes);
  if (!view) {
    return { ok: false, reason: 'not-binary', magicOk: false, versionOk: false, version: null, byteLength: 0, magic: null };
  }
  const byteLength = view.byteLength;
  if (byteLength < WASM_HEADER_BYTES) {
    return { ok: false, reason: 'too-short', magicOk: false, versionOk: false, version: null, byteLength, magic: null };
  }
  const magicOk = view[0] === 0x00 && view[1] === 0x61 && view[2] === 0x73 && view[3] === 0x6d;
  const version = (view[4] | (view[5] << 8) | (view[6] << 16) | (view[7] << 24)) >>> 0;
  const versionOk = version === WASM_VERSION;
  const magic = `\\0asm`;
  let reason = 'ok';
  if (!magicOk) reason = 'bad-magic';
  else if (!versionOk) reason = 'unsupported-version';
  return {
    ok: magicOk && versionOk,
    reason,
    magicOk,
    versionOk,
    version,
    byteLength,
    magic: magicOk ? magic : null,
  };
}

/**
 * Verify the 8-byte WebAssembly header (`\0asm` + version 1) before launching
 * or instantiating a real `.wasm` binary. Returns a boolean.
 */
export function validateWasmHeader(bytes) {
  return inspectWasmHeader(bytes).ok;
}

/** Human-readable byte count, e.g. `267.8 KB`. */
export function formatWasmBytes(bytes) {
  const n = Math.max(0, finiteNumber(bytes, 0));
  if (n < 1024) return `${Math.round(n)} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(2)} MB`;
}

/** One-line summary for a completed probe result. */
export function formatWasmProbeStatus(result) {
  if (!result || typeof result !== 'object') return 'Native WASM idle — not probed';
  if (result.loading) return `Probing ${result.url || 'native WASM'}…`;
  if (result.ok) {
    const exports = Array.isArray(result.exports) ? result.exports.length : 0;
    return `Native WASM verified · ${formatWasmBytes(result.bytes)} · \\0asm v1 · ${exports} exports`;
  }
  return `Probe failed — ${result.error || 'unknown-error'}${result.url ? ` · ${result.url}` : ''}`;
}

/* ── 4. Pure 3D → 2D preview projection ───────────────────────────────────── */

/** Normalize a pointer position to `{x, y}` in 0..1 (default canvas centre). */
export function normalizePointer(pointerNorm) {
  let x = 0.5;
  let y = 0.5;
  if (Array.isArray(pointerNorm)) {
    x = finiteNumber(pointerNorm[0], 0.5);
    y = finiteNumber(pointerNorm[1], 0.5);
  } else if (pointerNorm && typeof pointerNorm === 'object') {
    x = finiteNumber(pointerNorm.x, 0.5);
    y = finiteNumber(pointerNorm.y, 0.5);
  } else if (typeof pointerNorm === 'number') {
    x = finiteNumber(pointerNorm, 0.5);
    y = 0.5;
  }
  return { x: r4(clamp(x, 0, 1)), y: r4(clamp(y, 0, 1)) };
}

function project3d(x, y, z, cam) {
  const cy = Math.cos(cam.yaw);
  const sy = Math.sin(cam.yaw);
  const rx = x * cy - z * sy;
  const rz0 = x * sy + z * cy;
  const cp = Math.cos(cam.pitch);
  const sp = Math.sin(cam.pitch);
  const ry = y * cp - rz0 * sp;
  const rz = y * sp + rz0 * cp;
  const depth = rz + cam.distance;
  const safeDepth = Math.max(0.35, depth);
  const ppu = cam.fov / safeDepth;
  return {
    x: cam.centerX + rx * ppu,
    y: cam.centerY - ry * ppu,
    z: depth,
    ppu,
    scale: ppu / (cam.fov / cam.distance),
  };
}

function makePrim(cam, kind, id, pos, geom = {}, meta = {}) {
  const p = project3d(pos.x, pos.y, pos.z, cam);
  const prim = {
    id,
    kind,
    x: r2(p.x),
    y: r2(p.y),
    z: r2(p.z),
    depth: r4(clamp((22 - p.z) / 22, 0, 1)),
    scale: r4(p.scale),
    radius: r2((geom.radius ?? 0) * p.ppu),
    width: r2((geom.width ?? 0) * p.ppu),
    height: r2((geom.height ?? 0) * p.ppu),
    rotation: r4(meta.rotation ?? 0),
    glow: r2(meta.glow ?? 1),
    intensity: r3(clamp(meta.intensity ?? 1, 0, 2)),
    opacity: r3(clamp(meta.opacity ?? 1, 0, 1)),
    color: meta.color || '#ffffff',
    additive: true,
  };
  if (meta.extra && typeof meta.extra === 'object') {
    for (const [key, value] of Object.entries(meta.extra)) {
      if (prim[key] === undefined) prim[key] = value;
    }
  }
  return prim;
}

function projectPolyline(cam, points) {
  return points.map((point) => {
    const p = project3d(point.x, point.y, point.z, cam);
    return { x: r2(p.x), y: r2(p.y) };
  });
}

function buildCurvedScreenMesh(cam, { center, width, height, curveDeg, cols, rows }) {
  const curvature = curveDeg * DEG;
  const radius = width / Math.max(0.001, curvature);
  const mesh = [];
  for (let row = 0; row <= rows; row++) {
    const v = row / rows - 0.5;
    const rowPoints = [];
    for (let col = 0; col <= cols; col++) {
      const u = col / cols - 0.5;
      const angle = u * curvature;
      const x = center.x + Math.sin(angle) * radius;
      const z = center.z + (1 - Math.cos(angle)) * radius * 0.92;
      const y = center.y - v * height;
      const p = project3d(x, y, z, cam);
      rowPoints.push({ x: r2(p.x), y: r2(p.y), z: r2(p.z) });
    }
    mesh.push(rowPoints);
  }
  return mesh;
}

/* ── 5. Bespoke preview preset builders ───────────────────────────────────── */

function buildStagePreset(ctx) {
  const { time, cam, world } = ctx;
  const accent = world.accent;
  const accent2 = world.accent2;
  const prims = [];
  const angles = [-50, -25, 0, 25, 50];
  const widths = [1.22, 1.5, 2.0, 1.5, 1.22];
  const heights = [0.82, 0.96, 1.16, 0.96, 0.82];
  angles.forEach((deg, i) => {
    const angle = deg * DEG;
    const radius = 3.35;
    const bob = Math.sin(time * 1.1 + i * 0.8) * 0.04;
    const pos = {
      x: Math.sin(angle) * radius,
      y: 0.85 + (i === 2 ? 0.14 : 0) + bob,
      z: -Math.cos(angle) * radius,
    };
    const wave = 0.5 + 0.5 * Math.sin(time * 1.6 + i * 0.9);
    prims.push(makePrim(cam, 'panel', `stage-panel-${i}`, pos, { width: widths[i], height: heights[i] }, {
      color: i % 2 === 0 ? accent : accent2,
      rotation: -angle * 0.42,
      glow: i === 2 ? 1.8 : 1.1,
      intensity: 0.68 + wave * 0.32,
      extra: { socket: i, panelIndex: i, panels: 5, label: `PANEL 0${i + 1}` },
    }));
  });

  const pedestalAngles = [-62, -31, 0, 31, 62];
  const activePedestal = ((Math.floor(time * 0.35) % 5) + 5) % 5;
  pedestalAngles.forEach((deg, i) => {
    const angle = deg * DEG;
    const pos = { x: Math.sin(angle) * 2.35, y: -1.02, z: -Math.cos(angle) * 2.35 };
    const active = i === activePedestal;
    prims.push(makePrim(cam, 'pedestal', `stage-pedestal-${i}`, pos, { width: 0.2, height: 0.36 }, {
      color: active ? accent : accent2,
      glow: active ? 1.8 : 0.8,
      intensity: active ? 1 : 0.45,
      extra: { socket: i, active },
    }));
  });

  prims.push(makePrim(cam, 'orb', 'stage-voice-orb', { x: 0, y: -0.05, z: -1.15 }, { radius: 0.24 }, {
    color: accent2,
    glow: 2.2,
    intensity: 0.75 + 0.25 * Math.sin(time * 2.4),
    extra: { role: 'voice-orb', label: 'VOICE ORB' },
  }));

  prims.push(makePrim(cam, 'ring', 'stage-horizon-ring', { x: 0, y: -1.18, z: -1.4 }, { radius: 3.9 }, {
    color: accent,
    glow: 0.9,
    intensity: 0.5,
    opacity: 0.55,
    extra: { squash: 0.28, role: 'horizon' },
  }));

  for (let i = 0; i < 10; i++) {
    const angle = i * 2.39996 + time * 0.12;
    const radius = 1.6 + ((i * 37) % 10) * 0.22;
    prims.push(makePrim(cam, 'mote', `stage-mote-${i}`, {
      x: Math.cos(angle) * radius,
      y: -0.75 + ((i * 13) % 7) * 0.26 + Math.sin(time * 0.8 + i) * 0.06,
      z: -1.6 + Math.sin(angle) * radius,
    }, { radius: 0.035 + (i % 3) * 0.012 }, {
      color: i % 2 ? accent2 : accent,
      glow: 1.4,
      intensity: 0.55 + 0.3 * Math.sin(time * 1.7 + i),
      opacity: 0.75,
    }));
  }
  return prims;
}

function buildPulsePreset(ctx) {
  const { time, cam, world } = ctx;
  const accent = world.accent;
  const hot = '#ff2d9c';
  const violet = '#b06bff';
  const cyan = '#38bdf8';
  const prims = [];
  const orbits = [
    { radius: 1.85, squash: 0.62, rotation: 0.45, color: accent },
    { radius: 2.85, squash: 0.5, rotation: -0.3, color: cyan },
    { radius: 1.15, squash: 0.75, rotation: 1.1, color: violet },
  ];
  orbits.forEach((orbit, i) => {
    prims.push(makePrim(cam, 'ring', `pulse-orbit-${i}`, { x: 0, y: 0.05, z: -1.25 }, { radius: orbit.radius }, {
      color: orbit.color,
      glow: 0.9,
      intensity: 0.5,
      opacity: 0.45,
      rotation: orbit.rotation,
      extra: { squash: orbit.squash, role: 'orbit' },
    }));
  });

  prims.push(makePrim(cam, 'orb', 'pulse-core', { x: 0, y: 0.05, z: -1.25 }, { radius: 0.36 + 0.05 * Math.sin(time * 3) }, {
    color: '#ffffff',
    glow: 3,
    intensity: 1.15,
    extra: { role: 'core', label: 'PULSE CORE', orbIndex: 0 },
  }));

  const palette = [accent, hot, violet, cyan];
  const bands = [
    { count: 6, radius: 1.85, speed: 1.15, squash: 0.62, tilt: 0.45, y: 0.05 },
    { count: 6, radius: 2.85, speed: -0.82, squash: 0.5, tilt: -0.3, y: 0.05 },
  ];
  let orbIndex = 1;
  bands.forEach((band, b) => {
    for (let i = 0; i < band.count; i++) {
      const angle = time * band.speed + i * (TAU / band.count) + b * 0.5;
      const radius = band.radius + Math.sin(time * 1.4 + i) * 0.12;
      const px = Math.cos(angle) * radius;
      let pz = Math.sin(angle) * radius * band.squash;
      const py = pz * Math.sin(band.tilt) + band.y + Math.sin(time * 2 + i * 1.7) * 0.18;
      pz = pz * Math.cos(band.tilt) - 1.25;
      const pulse = 0.5 + 0.5 * Math.sin(time * 4.2 + i * 1.3 + b);
      prims.push(makePrim(cam, 'orb', `pulse-orb-${orbIndex - 1}`, { x: px, y: py, z: pz }, {
        radius: 0.16 + pulse * 0.08 + (b === 1 ? 0.04 : 0),
      }, {
        color: palette[(i + b) % palette.length],
        glow: 1.5 + pulse * 1.2,
        intensity: 0.6 + pulse * 0.6,
        opacity: 0.92,
        extra: { role: 'target', orbIndex, band: b, phase: r3(angle) },
      }));
      orbIndex += 1;
    }
  });
  return prims;
}

function buildCinemaPreset(ctx) {
  const { time, cam, world } = ctx;
  const accent = world.accent;
  const hot = '#ff2e58';
  const cool = '#38bdf8';
  const prims = [];
  const center = { x: 0, y: 0.28, z: -4.6 };
  const cols = 9;
  const rows = 5;
  const curvatureDeg = 42 + Math.sin(time * 0.45) * 3;
  const mesh = buildCurvedScreenMesh(cam, {
    center,
    width: 6.8,
    height: 3.2,
    curveDeg: curvatureDeg,
    cols,
    rows,
  });
  prims.push(makePrim(cam, 'screen', 'cinema-screen', center, { width: 6.8, height: 3.2 }, {
    color: accent,
    glow: 1.4,
    intensity: 0.92,
    extra: {
      curved: true,
      curvatureDeg: r2(curvatureDeg),
      columns: cols,
      rows,
      mesh,
      segments: 9,
      label: 'IMAX 42°',
      accent2: hot,
    },
  }));

  const sliderValues = [
    0.55 + 0.35 * Math.sin(time * 0.8),
    0.35 + 0.15 * Math.sin(time * 0.6 + 1),
    0.88 + 0.1 * Math.cos(time * 0.7),
  ];
  const sliderPositions = [
    { x: -2.3, y: -1.55, z: -2.1 },
    { x: 0, y: -1.66, z: -1.9 },
    { x: 2.3, y: -1.55, z: -2.1 },
  ];
  ['VOLUME', 'CURVE', 'DIMMING'].forEach((label, i) => {
    prims.push(makePrim(cam, 'slider', `cinema-slider-${i}`, sliderPositions[i], { width: 1.15, height: 0.08 }, {
      color: i === 2 ? hot : cool,
      glow: 1.2,
      intensity: 0.8,
      extra: { value: r3(clamp(sliderValues[i], 0.05, 1)), label, sliderIndex: i },
    }));
  });

  for (let i = 0; i < 8; i++) {
    const side = i % 2 === 0 ? -1 : 1;
    const row = Math.floor(i / 2);
    prims.push(makePrim(cam, 'mote', `cinema-mote-${i}`, {
      x: side * (3.9 + (row % 2) * 0.25),
      y: -1.1 + row * 0.72,
      z: -3.2 - (row % 3) * 0.45,
    }, { radius: 0.06 + (row % 3) * 0.015 }, {
      color: i % 3 === 0 ? hot : i % 3 === 1 ? accent : cool,
      glow: 1.6,
      intensity: 0.45 + 0.35 * Math.sin(time * 1.2 + i),
      opacity: 0.7,
    }));
  }
  return prims;
}

function buildZenPreset(ctx) {
  const { time, cam, world } = ctx;
  const pond = { x: 0, y: -0.92, z: -1.7 };
  const prims = [];

  for (let i = 0; i < 6; i++) {
    const phase = (((time * 0.32 + i / 6) % 1) + 1) % 1;
    const radius = 0.25 + phase * 2.75;
    const pos = {
      x: pond.x + Math.sin(i * 2.1) * 0.45,
      y: pond.y,
      z: pond.z + Math.cos(i * 1.7) * 0.35,
    };
    prims.push(makePrim(cam, 'ripple', `zen-ripple-${i}`, pos, { radius }, {
      color: i % 2 ? world.accent : '#bae6fd',
      glow: 1.1,
      intensity: 0.25 + (1 - phase) * 0.75,
      opacity: (1 - phase) * 0.72,
      extra: { squash: 0.34, phase: r3(phase), rippleIndex: i },
    }));
  }

  const koiColors = ['#ff8aa3', '#ffb347', '#7dd3fc'];
  for (let i = 0; i < 3; i++) {
    const angle = time * (0.55 + i * 0.13) + i * 2.1;
    const radius = 1.35 + i * 0.38;
    const pos = {
      x: Math.sin(angle) * radius,
      y: pond.y + 0.12 + Math.sin(angle * 2 + i) * 0.1,
      z: pond.z + Math.cos(angle) * radius * 0.68,
    };
    const heading = Math.atan2(Math.cos(angle), -Math.sin(angle) * 0.68);
    prims.push(makePrim(cam, 'koi', `zen-koi-${i}`, pos, {
      radius: 0.24 + i * 0.035,
      width: 0.62 + i * 0.05,
      height: 0.34,
    }, {
      color: koiColors[i],
      glow: 1.3,
      intensity: 0.82 + 0.18 * Math.sin(time * 2 + i),
      rotation: heading,
      extra: { koiIndex: i, tailPhase: r3((Math.sin(time * 4 + i) + 1) / 2), heading: r3(heading) },
    }));
  }

  prims.push(makePrim(cam, 'orb', 'zen-moon', { x: 0.3, y: 1.65, z: -4.2 }, { radius: 0.46 }, {
    color: '#dbeafe',
    glow: 2.2,
    intensity: 0.65 + 0.12 * Math.sin(time * 0.9),
    opacity: 0.85,
    extra: { role: 'moon', label: 'MOON' },
  }));

  for (let i = 0; i < 5; i++) {
    const angle = i * (TAU / 5) + time * 0.08;
    prims.push(makePrim(cam, 'petal', `zen-petal-${i}`, {
      x: Math.cos(angle) * 1.9,
      y: -0.55 + Math.sin(time * 0.7 + i) * 0.12,
      z: pond.z + Math.sin(angle) * 1.3,
    }, { radius: 0.11, width: 0.36, height: 0.16 }, {
      color: '#fbcfe8',
      glow: 1.1,
      intensity: 0.45 + 0.25 * Math.sin(time * 1.1 + i),
      opacity: 0.6,
      rotation: angle,
    }));
  }
  return prims;
}

function buildSolarPreset(ctx) {
  const { time, cam } = ctx;
  const center = { x: 0, y: 0.15, z: -1.4 };
  const prims = [];
  const orbitRadii = [1.05, 1.45, 1.9, 2.4, 2.95, 3.55, 4.15, 4.8];
  const inclinations = [0.04, -0.08, 0.12, -0.14, 0.09, 0.18, -0.16, 0.2];
  const speeds = [2.1, 1.65, 1.35, 1.1, 0.9, 0.74, 0.6, 0.48];
  const planetColors = ['#cbd5e1', '#f5c451', '#38bdf8', '#ff6b81', '#ffb347', '#fde68a', '#7dd3fc', '#818cf8'];
  const planetSizes = [0.09, 0.13, 0.14, 0.11, 0.24, 0.2, 0.17, 0.16];
  const phases = [0.3, 1.9, 3.2, 4.4, 5.6, 0.9, 2.7, 4.9];

  orbitRadii.forEach((radius, i) => {
    prims.push(makePrim(cam, 'orbit', `solar-orbit-${i}`, center, { radius }, {
      color: i === 3 ? '#ff8aa3' : '#38bdf8',
      glow: 0.8,
      intensity: 0.42,
      opacity: 0.38,
      rotation: inclinations[i] * 1.8,
      extra: { squash: 0.55 - Math.abs(inclinations[i]) * 0.6, orbitIndex: i, orbitRadius: radius },
    }));
  });

  prims.push(makePrim(cam, 'sun', 'solar-sun', center, { radius: 0.56 + 0.03 * Math.sin(time * 2.2) }, {
    color: '#ffb347',
    glow: 3,
    intensity: 1.15,
    extra: { role: 'sun', label: 'SOL', planetCount: 8 },
  }));

  orbitRadii.forEach((radius, i) => {
    const angle = time * speeds[i] + phases[i];
    const inc = inclinations[i];
    const pos = {
      x: Math.cos(angle) * radius,
      y: center.y + Math.sin(angle) * radius * inc,
      z: center.z + Math.sin(angle) * radius * 0.55,
    };
    const pulse = 0.5 + 0.5 * Math.sin(time * 2.5 + i);
    prims.push(makePrim(cam, 'planet', `solar-planet-${i}`, pos, { radius: planetSizes[i] }, {
      color: planetColors[i],
      glow: 1.4 + pulse * 0.6,
      intensity: 0.78 + pulse * 0.22,
      extra: { planetIndex: i, orbitIndex: i, orbitRadius: radius, ringed: i === 5, phase: r3(angle) },
    }));
  });

  for (let i = 0; i < 14; i++) {
    const sx = (((i * 137) % 17) / 16 - 0.5) * 11;
    const sy = (((i * 71) % 11) / 10 - 0.5) * 5.6;
    const sz = -4.5 - ((i * 29) % 5) * 0.5;
    prims.push(makePrim(cam, 'mote', `solar-star-${i}`, { x: sx, y: sy, z: sz }, { radius: 0.045 + (i % 3) * 0.018 }, {
      color: i % 4 === 0 ? '#fde68a' : '#dbeafe',
      glow: 1.5,
      intensity: 0.4 + 0.45 * (0.5 + 0.5 * Math.sin(time * 1.6 + i * 1.3)),
      opacity: 0.8,
      extra: { star: true },
    }));
  }
  return prims;
}

function buildBeatsPreset(ctx) {
  const { time, cam } = ctx;
  const prims = [];
  const palette = ['#b06bff', '#ff2d9c', '#38bdf8', '#2dffb3'];
  const activeRow = ((Math.floor(time * 3.2) % 8) + 8) % 8;
  const activeCol = ((Math.floor(time * 6.4) % 4) + 4) % 4;
  const gridCenter = { x: 0, y: -0.05, z: -2.7 };

  prims.push(makePrim(cam, 'frame', 'beats-deck', gridCenter, { width: 3.9, height: 4.35 }, {
    color: '#b06bff',
    glow: 1,
    intensity: 0.55,
    opacity: 0.8,
    extra: { label: 'BEAT DECK', columns: 4, rows: 8 },
  }));

  for (let row = 0; row < 8; row++) {
    for (let col = 0; col < 4; col++) {
      const x = gridCenter.x + (col - 1.5) * 0.82;
      const y = gridCenter.y + (3.5 - row) * 0.5;
      const z = gridCenter.z - ((row + col) % 2) * 0.04;
      const wave = 0.5 + 0.5 * Math.sin(time * 4.4 + row * 0.85 + col * 1.35);
      const pulse = Math.pow(wave, 2.4);
      const active = row === activeRow && col === activeCol;
      const rowActive = row === activeRow;
      const intensity = r3(clamp(0.22 + pulse * 0.62 + (rowActive ? 0.25 : 0) + (active ? 0.4 : 0), 0, 1.6));
      const lift = active ? 0.12 + 0.06 * Math.sin(time * 12) : 0;
      prims.push(makePrim(cam, 'pad', `beats-pad-${row * 4 + col}`, { x, y, z: z + lift }, {
        width: 0.66,
        height: 0.36,
      }, {
        color: palette[col],
        glow: 0.9 + pulse * 1.4 + (active ? 1.4 : 0),
        intensity,
        opacity: 0.55 + pulse * 0.45,
        extra: {
          row,
          col,
          padIndex: row * 4 + col,
          rows: 8,
          cols: 4,
          active,
          velocity: r3(pulse),
        },
      }));
    }
  }

  const wavePts = [];
  for (let i = 0; i < 28; i++) {
    const u = i / 27;
    const x = (u - 0.5) * 5.4;
    const y = -2.55
      + Math.sin(u * 18 + time * 5.2) * 0.16 * (0.45 + 0.55 * Math.sin(u * Math.PI))
      + Math.sin(u * 7 - time * 2.1) * 0.07;
    const z = -1.9;
    const p = project3d(x, y, z, cam);
    wavePts.push({ x: r2(p.x), y: r2(p.y) });
  }
  prims.push(makePrim(cam, 'wave', 'beats-wave', { x: 0, y: -2.55, z: -1.9 }, { width: 0.01, height: 0.01 }, {
    color: '#2dffb3',
    glow: 1.3,
    intensity: 0.85,
    extra: { points: wavePts, waveIndex: 0 },
  }));
  return prims;
}

function buildWhiteboardPreset(ctx) {
  const { time, cam } = ctx;
  const prims = [];
  const prism = ['#ff2e58', '#ffb347', '#f5c451', '#2dffb3', '#38bdf8', '#818cf8', '#b06bff'];
  const corners = projectPolyline(cam, [
    { x: -3.1, y: 2, z: -3.6 },
    { x: 3.1, y: 2, z: -3.6 },
    { x: 3.1, y: -2, z: -3.6 },
    { x: -3.1, y: -2, z: -3.6 },
  ]);

  prims.push(makePrim(cam, 'frame', 'whiteboard-frame', { x: 0, y: 0, z: -3.6 }, { width: 6.2, height: 4 }, {
    color: '#38bdf8',
    glow: 0.9,
    intensity: 0.5,
    opacity: 0.6,
    extra: { corners, closed: true, label: 'PRISM CANVAS' },
  }));

  for (let i = 0; i < 7; i++) {
    const cx = (i - 3) * 0.32 + Math.sin(time * 0.4 + i) * 0.15;
    const cy = 0.6 - (i % 3) * 0.72 + Math.cos(time * 0.35 + i * 1.2) * 0.18;
    const amp = 0.42 + (i % 3) * 0.14;
    const phase = i * 1.17 + time * (0.65 + i * 0.05);
    const points3d = [];
    for (let k = 0; k < 20; k++) {
      const u = k / 19 - 0.5;
      points3d.push({
        x: cx + u * 4.3 + Math.sin(u * 5 + i * 1.4 + time * 0.5) * 0.28,
        y: cy + Math.sin(u * (4.2 + (i % 3)) + phase) * amp + Math.sin(u * 9 - time * 0.8 + i) * 0.1,
        z: -3.2 + Math.cos(u * 3.4 + i + time * 0.4) * 0.55,
      });
    }
    const points = projectPolyline(cam, points3d);
    prims.push(makePrim(cam, 'ribbon', `whiteboard-ribbon-${i}`, { x: cx, y: cy, z: -3.2 }, { width: 0.1, height: 0.04 }, {
      color: prism[i % prism.length],
      glow: 1.8,
      intensity: 0.75 + 0.25 * Math.sin(time * 1.6 + i),
      opacity: 0.9,
      extra: { points, ribbonIndex: i, thickness: 5 + (i % 3), phase: r3(phase) },
    }));
  }

  for (let i = 0; i < 4; i++) {
    const angle = i * (TAU / 4) + time * 0.25;
    prims.push(makePrim(cam, 'orb', `whiteboard-tool-${i}`, {
      x: Math.cos(angle) * 2.75,
      y: -1.6 + Math.sin(angle) * 0.25,
      z: -2.1 + Math.sin(angle) * 0.8,
    }, { radius: 0.1 }, {
      color: prism[i],
      glow: 1.5,
      intensity: 0.7 + 0.25 * Math.sin(time * 2 + i),
      extra: { role: 'tool', toolIndex: i, label: ['PEN', 'PALETTE', 'ERASE', 'GRAB'][i] },
    }));
  }

  const notes = [
    { x: -2.25, y: 1.35, label: 'SHIP IT', color: '#fde68a', rotation: -0.08 },
    { x: 2.2, y: -1.2, label: 'v0.0.25', color: '#a5f3fc', rotation: 0.06 },
  ];
  notes.forEach((note, i) => {
    prims.push(makePrim(cam, 'note', `whiteboard-note-${i}`, { x: note.x, y: note.y, z: -2.8 }, {
      width: 0.72,
      height: 0.5,
    }, {
      color: note.color,
      glow: 0.8,
      intensity: 0.6 + 0.1 * Math.sin(time * 1.2 + i),
      rotation: note.rotation,
      extra: { label: note.label, noteIndex: i },
    }));
  });
  return prims;
}

function buildTabletopPreset(ctx) {
  const { time, cam, world } = ctx;
  const accent = world.accent;
  const accent2 = world.accent2;
  const center = { x: 0, y: -0.4, z: -1.8 };
  const prims = [];
  const boardRadius = 2.45;
  const corners = projectPolyline(cam, [
    { x: -boardRadius, y: center.y, z: center.z - boardRadius },
    { x: boardRadius, y: center.y, z: center.z - boardRadius },
    { x: boardRadius, y: center.y, z: center.z + boardRadius },
    { x: -boardRadius, y: center.y, z: center.z + boardRadius },
  ]);

  prims.push(makePrim(cam, 'board', 'tabletop-board', center, {
    width: boardRadius * 2,
    height: boardRadius * 2,
  }, {
    color: accent,
    glow: 1,
    intensity: 0.6,
    opacity: 0.9,
    extra: { corners, label: '8×8 TABLE', accent2 },
  }));

  const focusRow = clamp(Math.round((Math.sin(time * 0.55) * 0.5 + 0.5) * 7), 0, 7);
  const focusCol = clamp(Math.round((Math.cos(time * 0.43) * 0.5 + 0.5) * 7), 0, 7);
  for (let row = 0; row < 8; row++) {
    for (let col = 0; col < 8; col++) {
      const spacing = 0.54;
      const x = center.x + (col - 3.5) * spacing - 0.02;
      const z = center.z + (row - 3.5) * spacing;
      const dark = (row + col) % 2 === 1;
      const stack = (row * 5 + col * 3) % 4 === 0 ? 2 : 1;
      const lift = stack === 2 ? 0.12 : 0.02;
      const focused = row === focusRow && col === focusCol;
      const bob = 0.025 * Math.sin(time * 2.2 + row * 0.6 + col * 0.4);
      const y = center.y + lift + bob;
      prims.push(makePrim(cam, 'piece', `tabletop-piece-${row * 8 + col}`, { x, y, z }, {
        width: 0.4,
        height: 0.4,
      }, {
        color: dark ? accent : '#fde68a',
        glow: focused ? 2.2 : 0.85,
        intensity: focused ? 1.15 : 0.55 + (dark ? 0.1 : 0),
        opacity: focused ? 1 : 0.88,
        extra: { row, col, pieceIndex: row * 8 + col, dark, stack, focused, focusRow, focusCol },
      }));
    }
  }

  for (let i = 0; i < 2; i++) {
    const roll = (((Math.floor(time * 0.9 + i * 2.5) % 6) + 6) % 6) + 1;
    prims.push(makePrim(cam, 'die', `tabletop-die-${i}`, {
      x: -1.2 + i * 2.4,
      y: center.y + 0.35 + 0.1 * Math.abs(Math.sin(time * 1.8 + i * 1.4)),
      z: -0.95 - i * 0.35,
    }, { radius: 0.18, width: 0.34, height: 0.34 }, {
      color: '#f8fafc',
      glow: 1.4,
      intensity: 0.9,
      rotation: (i === 0 ? 0.25 : -0.4) + Math.sin(time * 0.7 + i) * 0.2,
      extra: { value: roll, dieIndex: i },
    }));
  }

  for (let i = 0; i < 6; i++) {
    const angle = i * (TAU / 6) + time * 0.15;
    prims.push(makePrim(cam, 'mote', `tabletop-mote-${i}`, {
      x: Math.cos(angle) * 3,
      y: -0.1 + Math.sin(time + i) * 0.15,
      z: center.z + Math.sin(angle) * 3,
    }, { radius: 0.045 }, {
      color: i % 2 ? accent2 : accent,
      glow: 1.3,
      intensity: 0.45 + 0.25 * Math.sin(time * 1.5 + i),
      opacity: 0.7,
    }));
  }
  return prims;
}

function buildCyberdeckPreset(ctx) {
  const { time, cam, world } = ctx;
  const accent = world.accent;
  const accent2 = world.accent2;
  const center = { x: 0, y: -0.3, z: -1.7 };
  const prims = [];
  const labels = ['CPU', 'GPU', 'NPU', 'NET', 'PWR', 'TEMP', 'FPS', 'LAT'];

  const gridLines = [];
  for (let i = -4; i <= 4; i++) {
    const lineA = [];
    const lineB = [];
    for (let k = 0; k <= 8; k++) {
      const u = k / 8 - 0.5;
      const pA = project3d(i * 0.72, -1.22, center.z + u * 6.2, cam);
      lineA.push({ x: r2(pA.x), y: r2(pA.y) });
      const pB = project3d(u * 6.2, -1.22, center.z + i * 0.72, cam);
      lineB.push({ x: r2(pB.x), y: r2(pB.y) });
    }
    gridLines.push(lineA, lineB);
  }
  prims.push(makePrim(cam, 'grid', 'cyberdeck-grid', { x: 0, y: -1.22, z: center.z }, { width: 0.01, height: 0.01 }, {
    color: accent2,
    glow: 0.6,
    intensity: 0.4,
    opacity: 0.42,
    extra: { lines: gridLines, gridSize: 9 },
  }));

  for (let i = 0; i < 8; i++) {
    const angle = i * (TAU / 8) + 0.35;
    const ringRadius = 2.25;
    const x = Math.cos(angle) * ringRadius;
    const z = center.z + Math.sin(angle) * ringRadius * 0.78;
    const wave = 0.5 + 0.5 * Math.sin(time * 1.45 + i * 0.92);
    const height = 0.55 + (i % 3) * 0.26 + wave * 0.72;
    const baseY = -1.15;
    prims.push(makePrim(cam, 'pillar', `cyberdeck-pillar-${i}`, { x, y: baseY + height / 2, z }, {
      width: 0.27,
      height,
    }, {
      color: i % 2 === 0 ? accent : accent2,
      glow: 1.2 + wave * 1.2,
      intensity: 0.6 + wave * 0.45,
      opacity: 0.95,
      extra: {
        pillarIndex: i,
        value: r3(clamp(height / 1.8, 0, 1)),
        label: labels[i],
        active: wave > 0.72,
        heightWorld: r2(height),
        baseY,
      },
    }));
  }

  prims.push(makePrim(cam, 'orb', 'cyberdeck-core', { x: 0, y: 0.25, z: center.z }, {
    radius: 0.34 + 0.04 * Math.sin(time * 2.6),
  }, {
    color: '#e0fffa',
    glow: 2.6,
    intensity: 0.9 + 0.2 * Math.sin(time * 2.6),
    extra: { role: 'core', label: 'DECK CORE' },
  }));

  for (let i = 0; i < 8; i++) {
    const angle = time * (0.9 + (i % 3) * 0.25) + i * (TAU / 8);
    prims.push(makePrim(cam, 'packet', `cyberdeck-packet-${i}`, {
      x: Math.cos(angle) * 1.55,
      y: -0.35 + Math.sin(time * 2 + i) * 0.85,
      z: center.z + Math.sin(angle) * 1.2,
    }, { radius: 0.065 }, {
      color: i % 2 ? accent : '#f8fafc',
      glow: 1.8,
      intensity: 0.8,
      opacity: 0.9,
      extra: { packetIndex: i },
    }));
  }
  return prims;
}

function buildEarthPreset(ctx) {
  const { time, cam, world } = ctx;
  const accent = world.accent;
  const auroraColor = world.accent2;
  const prims = [];
  const center = { x: 0, y: 0.05, z: -1.5 };
  const radius = 1.68;
  const spin = time * 0.32;

  const spherePoint = (latDeg, lonDeg, r) => {
    const lat = latDeg * DEG;
    const lon = lonDeg * DEG + spin;
    return {
      x: center.x + Math.cos(lat) * Math.sin(lon) * r,
      y: center.y + Math.sin(lat) * r,
      z: center.z + Math.cos(lat) * Math.cos(lon) * r,
    };
  };
  const latLonVec = (latDeg, lonDeg) => {
    const lat = latDeg * DEG;
    const lon = lonDeg * DEG + spin;
    return {
      x: Math.cos(lat) * Math.sin(lon),
      y: Math.sin(lat),
      z: Math.cos(lat) * Math.cos(lon),
    };
  };

  // Holographic lat/long wireframe rotates with the globe.
  const wireLines = [];
  for (let lat = -60; lat <= 60; lat += 20) {
    const pts = [];
    for (let k = 0; k <= 36; k++) pts.push(spherePoint(lat, (k / 36) * 360, radius));
    wireLines.push(projectPolyline(cam, pts));
  }
  for (let lon = 0; lon < 180; lon += 20) {
    const pts = [];
    for (let k = 0; k <= 18; k++) pts.push(spherePoint(-90 + (k / 18) * 180, lon, radius));
    wireLines.push(projectPolyline(cam, pts));
  }

  const landCoords = [
    [48, -98], [42, -76], [35, -90], [28, -98], [19, -99], [12, -84],
    [-5, -60], [-15, -48], [-25, -50], [-35, -62], [-22, -45],
    [50, 10], [58, 25], [45, 15], [38, -4],
    [30, 10], [15, 20], [0, 22], [-15, 28], [-28, 25], [8, -5],
    [55, 60], [45, 90], [35, 105], [25, 80], [40, 125], [22, 115], [55, 130],
    [-25, 135], [-35, 148],
  ];
  const land = landCoords.map(([lat, lon], i) => {
    const worldPos = spherePoint(lat, lon, radius * 1.008);
    const p = project3d(worldPos.x, worldPos.y, worldPos.z, cam);
    return {
      index: i,
      lat,
      lon,
      x: r2(p.x),
      y: r2(p.y),
      r: r2(1.1 + (i % 3) * 0.34),
    };
  });

  prims.push(makePrim(cam, 'globe', 'earth-globe', center, { radius }, {
    color: accent,
    glow: 1.9,
    intensity: 0.86 + 0.08 * Math.sin(time * 1.3),
    opacity: 0.95,
    extra: {
      role: 'globe',
      lines: wireLines,
      land,
      latCount: 7,
      lonCount: 9,
      spin: r3(spin),
      rimColor: auroraColor,
    },
  }));

  prims.push(makePrim(cam, 'ring', 'earth-halo-ring', center, { radius: 2.15 }, {
    color: accent,
    glow: 1,
    intensity: 0.55,
    opacity: 0.5,
    rotation: 0.28,
    extra: { squash: 0.28, role: 'halo' },
  }));

  const cities = [
    { label: 'TOKYO', lat: 35.7, lon: 139.7 },
    { label: 'LONDON', lat: 51.5, lon: -0.1 },
    { label: 'NEW YORK', lat: 40.7, lon: -74.0 },
    { label: 'SYDNEY', lat: -33.9, lon: 151.2 },
    { label: 'CAIRO', lat: 30.0, lon: 31.2 },
    { label: 'SAO PAULO', lat: -23.5, lon: -46.6 },
  ];
  const activeCity = ((Math.floor(time * 0.4) % cities.length) + cities.length) % cities.length;
  cities.forEach((city, i) => {
    const pos = spherePoint(city.lat, city.lon, radius * 1.03);
    const active = i === activeCity;
    const pulse = 0.5 + 0.5 * Math.sin(time * 3 + i * 1.1);
    prims.push(makePrim(cam, 'beacon', `earth-beacon-${i}`, pos, { radius: 0.075 + (active ? 0.03 : 0) }, {
      color: active ? '#ffffff' : auroraColor,
      glow: active ? 2.4 : 1.3 + pulse * 0.5,
      intensity: active ? 1.1 : 0.55 + pulse * 0.25,
      opacity: 0.95,
      extra: {
        cityIndex: i,
        label: city.label,
        lat: city.lat,
        lon: city.lon,
        active,
        beamHeight: r3(0.55 + (active ? 0.35 : 0.1) + pulse * 0.12),
      },
    }));
  });

  const arcPairs = [[0, 1], [2, 3], [4, 5]];
  arcPairs.forEach(([fromIndex, toIndex], arcIndex) => {
    const a = cities[fromIndex];
    const b = cities[toIndex];
    const vA = latLonVec(a.lat, a.lon);
    const vB = latLonVec(b.lat, b.lon);
    const omega = Math.acos(clamp(vA.x * vB.x + vA.y * vB.y + vA.z * vB.z, -1, 1));
    const sinOmega = Math.sin(omega) || 1e-5;
    const pts3d = [];
    for (let k = 0; k <= 24; k++) {
      const t = k / 24;
      const w1 = Math.sin((1 - t) * omega) / sinOmega;
      const w2 = Math.sin(t * omega) / sinOmega;
      const vx = vA.x * w1 + vB.x * w2;
      const vy = vA.y * w1 + vB.y * w2;
      const vz = vA.z * w1 + vB.z * w2;
      const lift = radius * (1.05 + Math.sin(Math.PI * t) * 0.24);
      pts3d.push({
        x: center.x + vx * lift,
        y: center.y + vy * lift,
        z: center.z + vz * lift,
      });
    }
    const points = projectPolyline(cam, pts3d);
    const progress = (((time * 0.22 + arcIndex * 0.31) % 1) + 1) % 1;
    prims.push(makePrim(cam, 'arc', `earth-arc-${arcIndex}`, {
      x: center.x,
      y: center.y + 0.45,
      z: center.z,
    }, { radius: 0.03 }, {
      color: arcIndex % 2 ? auroraColor : '#f5c451',
      glow: 1.6,
      intensity: 0.75 + 0.2 * Math.sin(time * 1.8 + arcIndex),
      opacity: 0.9,
      extra: {
        points,
        arcIndex,
        from: fromIndex,
        to: toIndex,
        progress: r3(progress),
        thickness: 2.4,
      },
    }));

    const sample = Math.min(23, Math.floor(progress * 24));
    const frac = progress * 24 - sample;
    const p0 = pts3d[sample];
    const p1 = pts3d[Math.min(24, sample + 1)];
    prims.push(makePrim(cam, 'packet', `earth-packet-${arcIndex}`, {
      x: p0.x + (p1.x - p0.x) * frac,
      y: p0.y + (p1.y - p0.y) * frac,
      z: p0.z + (p1.z - p0.z) * frac,
    }, { radius: 0.07 }, {
      color: '#ffffff',
      glow: 2.2,
      intensity: 1,
      opacity: 0.95,
      extra: { packetIndex: arcIndex, arcIndex, progress: r3(progress) },
    }));
  });

  for (let a = 0; a < 3; a++) {
    const pts3d = [];
    const latBase = 68 + a * 6;
    for (let k = 0; k <= 28; k++) {
      const lon = (k / 28) * 360;
      const wave = Math.sin(lon * DEG * 3 + time * 2 + a * 1.4) * 5;
      const r = radius * (1.06 + 0.04 * Math.sin(lon * DEG * 2 + time * 1.7 + a));
      pts3d.push(spherePoint(latBase + wave, lon + time * 18, r));
    }
    const points = projectPolyline(cam, pts3d);
    prims.push(makePrim(cam, 'aurora', `earth-aurora-${a}`, {
      x: center.x,
      y: center.y + 1.35,
      z: center.z,
    }, { radius: 0.04 }, {
      color: a === 1 ? '#38bdf8' : auroraColor,
      glow: 1.5,
      intensity: 0.6 + 0.25 * Math.sin(time * 1.6 + a),
      opacity: 0.75 - a * 0.12,
      extra: {
        points,
        auroraIndex: a,
        thickness: 2.2 - a * 0.4,
        curtain: a,
      },
    }));
  }

  for (let i = 0; i < 14; i++) {
    const sx = (((i * 137) % 17) / 16 - 0.5) * 11;
    const sy = (((i * 71) % 11) / 10 - 0.5) * 5.6;
    const sz = -4.8 - ((i * 29) % 5) * 0.5;
    prims.push(makePrim(cam, 'mote', `earth-star-${i}`, { x: sx, y: sy, z: sz }, {
      radius: 0.04 + (i % 3) * 0.016,
    }, {
      color: i % 5 === 0 ? auroraColor : '#dbeafe',
      glow: 1.4,
      intensity: 0.35 + 0.4 * (0.5 + 0.5 * Math.sin(time * 1.5 + i * 1.3)),
      opacity: 0.75,
      extra: { star: true },
    }));
  }
  return prims;
}

function buildSynthPreset(ctx) {
  const { time, cam, world } = ctx;
  const accent = world.accent;
  const accent2 = world.accent2;
  const prims = [];
  const palette = ['#ff2d9c', '#b06bff', '#38bdf8', '#2dffb3', '#f5c451'];
  const labels = ['OSC', 'FILTER', 'ENV', 'LFO', 'FX'];
  const rackCenter = { x: 0, y: 0.75, z: -2.4 };
  const bayWidth = 1.08;
  const bayHeight = 2.35;
  const gap = 0.16;
  const activeBay = ((Math.floor(time * 1.6) % 5) + 5) % 5;
  const bayPositions = [];

  labels.forEach((label, i) => {
    const active = i === activeBay;
    const pulse = 0.5 + 0.5 * Math.sin(time * 2.1 + i * 0.9);
    const pos = {
      x: rackCenter.x + (i - 2) * (bayWidth + gap),
      y: rackCenter.y + (active ? 0.05 : 0) + Math.sin(time * 1.2 + i * 0.7) * 0.025,
      z: rackCenter.z + Math.abs(i - 2) * 0.13,
    };
    bayPositions.push(pos);
    const knobs = [0, 1, 2].map((k) => r3(0.5 + 0.45 * Math.sin(time * (0.7 + k * 0.35) + i * 1.3 + k * 1.9)));
    prims.push(makePrim(cam, 'bay', `synth-bay-${i}`, pos, {
      width: bayWidth,
      height: bayHeight,
    }, {
      color: palette[i % palette.length],
      glow: active ? 2.1 : 1.1,
      intensity: active ? 0.95 : 0.62 + pulse * 0.12,
      opacity: 0.96,
      extra: {
        bayIndex: i,
        label,
        knobs,
        active,
        level: r3(clamp(0.35 + pulse * 0.55, 0, 1)),
        accent2,
      },
    }));
  });

  const cableDefs = [
    { from: [0, -0.35], to: [1, 0.42] },
    { from: [1, -0.42], to: [2, 0.28] },
    { from: [2, -0.3], to: [3, 0.45] },
    { from: [3, -0.45], to: [4, 0.22] },
    { from: [4, -0.35], to: [0, 0.1] },
    { from: [0, 0.34], to: [3, -0.12] },
  ];
  cableDefs.forEach((def, i) => {
    const aPos = bayPositions[def.from[0]];
    const bPos = bayPositions[def.to[0]];
    const A = { x: aPos.x, y: aPos.y + def.from[1] * bayHeight, z: aPos.z + 0.16 };
    const B = { x: bPos.x, y: bPos.y + def.to[1] * bayHeight, z: bPos.z + 0.16 };
    const sag = 0.5 + (i % 3) * 0.18;
    const pts3d = [];
    for (let k = 0; k <= 18; k++) {
      const t = k / 18;
      const arc = Math.sin(Math.PI * t);
      pts3d.push({
        x: A.x + (B.x - A.x) * t,
        y: A.y + (B.y - A.y) * t - arc * sag + Math.sin(time * 2 + t * 8 + i) * 0.035 * arc,
        z: A.z + (B.z - A.z) * t + arc * (0.42 + (i % 2) * 0.12),
      });
    }
    const points = projectPolyline(cam, pts3d);
    prims.push(makePrim(cam, 'cable', `synth-cable-${i}`, {
      x: (A.x + B.x) / 2,
      y: (A.y + B.y) / 2 - sag * 0.6,
      z: (A.z + B.z) / 2 + 0.4,
    }, { radius: 0.05 }, {
      color: palette[(i + 1) % palette.length],
      glow: 1.6,
      intensity: 0.78 + 0.14 * Math.sin(time * 2.2 + i),
      opacity: 0.92,
      extra: {
        points,
        cableIndex: i,
        thickness: 3.4,
        sag: r3(sag),
        fromBay: def.from[0],
        toBay: def.to[0],
      },
    }));
  });

  const scopeCenter = { x: 0, y: -1.78, z: -1.55 };
  prims.push(makePrim(cam, 'frame', 'synth-scope-frame', scopeCenter, {
    width: 6.5,
    height: 1.5,
  }, {
    color: accent2,
    glow: 1.1,
    intensity: 0.55,
    opacity: 0.85,
    extra: { label: '16-BAR OSC', columns: 16, rows: 1 },
  }));

  const barCount = 16;
  for (let i = 0; i < barCount; i++) {
    const u = i / (barCount - 1);
    const x = scopeCenter.x + (u - 0.5) * 5.9;
    const harmonic = 0.5 + 0.5 * Math.sin(time * 2.6 + i * 0.72);
    const overtone = 0.5 + 0.5 * Math.sin(time * 4.3 - i * 1.13);
    const value = clamp(0.16 + harmonic * 0.5 + overtone * 0.28, 0.08, 1);
    const hWorld = 0.12 + value * 0.92;
    const baseY = scopeCenter.y - 0.56;
    prims.push(makePrim(cam, 'bar', `synth-bar-${i}`, {
      x,
      y: baseY + hWorld / 2,
      z: scopeCenter.z + 0.06,
    }, { width: 0.22, height: hWorld }, {
      color: palette[i % 4],
      glow: 1.2 + value * 1.3,
      intensity: 0.55 + value * 0.55,
      opacity: 0.92,
      extra: {
        barIndex: i,
        value: r3(value),
        harmonic: r3(harmonic),
        baseY: r3(baseY),
        peak: r3(clamp(value + 0.08 * Math.sin(time * 5 + i), 0, 1)),
      },
    }));
  }

  const tracePts = [];
  for (let i = 0; i < 32; i++) {
    const u = i / 31;
    const x = scopeCenter.x + (u - 0.5) * 5.9;
    const y = scopeCenter.y + 0.42 + Math.sin(u * 22 + time * 5.2) * 0.1 * (0.5 + 0.5 * Math.sin(u * Math.PI));
    const p = project3d(x, y, scopeCenter.z + 0.14, cam);
    tracePts.push({ x: r2(p.x), y: r2(p.y) });
  }
  prims.push(makePrim(cam, 'wave', 'synth-scope-trace', { x: 0, y: scopeCenter.y + 0.42, z: scopeCenter.z + 0.14 }, {
    width: 0.01,
    height: 0.01,
  }, {
    color: '#ffffff',
    glow: 1.2,
    intensity: 0.55,
    opacity: 0.8,
    extra: { points: tracePts, waveIndex: 1 },
  }));

  for (let i = 0; i < 10; i++) {
    const angle = i * 2.39996 + time * 0.22;
    const orbitRadius = 3.4 + (i % 3) * 0.35;
    prims.push(makePrim(cam, 'mote', `synth-mote-${i}`, {
      x: Math.cos(angle) * orbitRadius,
      y: -1.2 + ((i * 37) % 10) * 0.28 + Math.sin(time * 1.3 + i) * 0.08,
      z: rackCenter.z + Math.sin(angle) * orbitRadius * 0.55,
    }, { radius: 0.04 + (i % 2) * 0.014 }, {
      color: palette[i % palette.length],
      glow: 1.4,
      intensity: 0.45 + 0.3 * Math.sin(time * 2 + i),
      opacity: 0.7,
      extra: { note: ['C', 'D', 'E', 'G', 'A'][i % 5] },
    }));
  }
  return prims;
}

function buildStudio3DPreset(ctx) {
  const { time, cam, world } = ctx;
  const accent = world.accent;
  const prims = [];
  const palette = ['#ff2d9c', '#ffb347', '#2dffb3', '#38bdf8', '#b06bff'];
  const origin = { x: 0, y: -0.1, z: -1.85 };
  const cellSize = 0.34;
  const baseY = -0.62;
  const angle = 0.62 + time * 0.32;
  const cosA = Math.cos(angle);
  const sinA = Math.sin(angle);

  const rotateLocal = (p) => ({
    x: origin.x + p.x * cosA - p.z * sinA,
    y: origin.y + p.y,
    z: origin.z + p.x * sinA + p.z * cosA,
  });
  const projectLocal = (p) => {
    const w = rotateLocal(p);
    return project3d(w.x, w.y, w.z, cam);
  };

  const heightAt = (gx, gz) => {
    const ax = Math.abs(gx);
    const r = Math.hypot(gx, gz);
    let h = 0;
    if (r <= 2.55) h = 1;
    if (r <= 1.95) h = 2;
    if (gz === 0 && ax <= 2) h = Math.max(h, ax === 0 ? 4 : ax === 1 ? 4 : 3);
    if (ax === 0 && gz === 0) h = 5;
    if (gz === 1 && ax >= 1 && ax <= 2) h = Math.max(h, ax === 1 ? 3 : 2);
    if (gz === -1 && ax <= 1) h = Math.max(h, ax === 0 ? 3 : 2);
    if (gz === 2 && ax <= 1) h = Math.max(h, 1);
    if (ax === 0 && Math.abs(gz) === 1) h = Math.max(h, 3);
    return h;
  };

  const selectedSwatch = ((Math.floor(time * 0.8) % 5) + 5) % 5;
  const selectedColor = palette[selectedSwatch];
  const faceSigns = [
    { name: 'top', normal: [0, 1, 0], corners: [[-1, 1, -1], [-1, 1, 1], [1, 1, 1], [1, 1, -1]], shade: 1 },
    { name: 'front', normal: [0, 0, 1], corners: [[-1, -1, 1], [1, -1, 1], [1, 1, 1], [-1, 1, 1]], shade: 0.62 },
    { name: 'back', normal: [0, 0, -1], corners: [[1, -1, -1], [-1, -1, -1], [-1, 1, -1], [1, 1, -1]], shade: 0.42 },
    { name: 'right', normal: [1, 0, 0], corners: [[1, -1, -1], [1, -1, 1], [1, 1, 1], [1, 1, -1]], shade: 0.56 },
    { name: 'left', normal: [-1, 0, 0], corners: [[-1, -1, 1], [-1, -1, -1], [-1, 1, -1], [-1, 1, 1]], shade: 0.5 },
  ];

  let voxelIndex = 0;
  for (let gz = -3; gz <= 3; gz++) {
    for (let gx = -3; gx <= 3; gx++) {
      const columnHeight = heightAt(gx, gz);
      for (let layer = 0; layer < columnHeight; layer++) {
        const lx = gx * cellSize;
        const lz = gz * cellSize;
        const ly = baseY + (layer + 0.5) * cellSize;
        const half = cellSize * 0.455;
        const swatchIndex = ((layer + Math.abs(gx) + (gz + 3)) % 5 + 5) % 5;
        const color = palette[swatchIndex];
        const faces = [];
        for (const face of faceSigns) {
          const n = face.normal;
          const nx = n[0] * cosA + n[2] * sinA;
          const nz = -n[0] * sinA + n[2] * cosA;
          const visible = face.name === 'top' ? true : nz > 0.03;
          if (!visible) continue;
          const points = face.corners.map(([sx, sy, sz]) => {
            const p = projectLocal({
              x: lx + sx * half,
              y: ly + sy * half,
              z: lz + sz * half,
            });
            return { x: r2(p.x), y: r2(p.y) };
          });
          faces.push({ name: face.name, top: face.name === 'top', shade: face.shade, points });
        }
        const centerWorld = rotateLocal({ x: lx, y: ly, z: lz });
        const selected = color === selectedColor || (layer === columnHeight - 1 && swatchIndex === selectedSwatch);
        prims.push(makePrim(cam, 'voxel', `studio-voxel-${voxelIndex}`, centerWorld, {
          width: cellSize,
          height: cellSize,
        }, {
          color,
          glow: 0.9 + (selected ? 0.8 : 0),
          intensity: 0.62 + (layer / 6) * 0.25 + (selected ? 0.2 : 0),
          opacity: 0.95,
          extra: {
            voxelIndex,
            gridX: gx,
            gridZ: gz,
            layer,
            columnHeight,
            swatchIndex,
            mirrored: gx === 0 ? 0 : 1,
            faces,
            selected,
          },
        }));
        voxelIndex += 1;
      }
    }
  }

  const platformRadius = 2.55;
  const platform = [];
  const innerRing = [];
  for (let k = 0; k <= 40; k++) {
    const a = (k / 40) * TAU;
    const p = projectLocal({ x: Math.cos(a) * platformRadius, y: baseY, z: Math.sin(a) * platformRadius });
    platform.push({ x: r2(p.x), y: r2(p.y) });
  }
  for (let k = 0; k <= 32; k++) {
    const a = (k / 32) * TAU;
    const p = projectLocal({ x: Math.cos(a) * 1.95, y: baseY + 0.02, z: Math.sin(a) * 1.95 });
    innerRing.push({ x: r2(p.x), y: r2(p.y) });
  }
  const ticks = [];
  for (let i = 0; i < 24; i++) {
    const a = (i / 24) * TAU;
    const inner = projectLocal({ x: Math.cos(a) * 2.32, y: baseY + 0.01, z: Math.sin(a) * 2.32 });
    const outer = projectLocal({ x: Math.cos(a) * 2.62, y: baseY + 0.01, z: Math.sin(a) * 2.62 });
    ticks.push({
      a: { x: r2(inner.x), y: r2(inner.y) },
      b: { x: r2(outer.x), y: r2(outer.y) },
    });
  }
  prims.push(makePrim(cam, 'turntable', 'studio-turntable', origin, { radius: platformRadius }, {
    color: accent,
    glow: 1.1,
    intensity: 0.6,
    opacity: 0.82,
    extra: {
      points: platform,
      innerRing,
      ticks,
      angle: r4(angle),
      radius: platformRadius,
    },
  }));

  const mirrorCorners3d = [
    { x: 0, y: baseY + 2.55, z: -2.35 },
    { x: 0, y: baseY + 2.55, z: 2.35 },
    { x: 0, y: baseY, z: 2.35 },
    { x: 0, y: baseY, z: -2.35 },
  ];
  const corners = mirrorCorners3d.map((p) => {
    const proj = projectLocal(p);
    return { x: r2(proj.x), y: r2(proj.y) };
  });
  prims.push(makePrim(cam, 'mirror', 'studio-mirror', {
    x: origin.x,
    y: origin.y + baseY + 1.25,
    z: origin.z,
  }, { width: 0.01, height: 2.5 }, {
    color: accent,
    glow: 1.5,
    intensity: 0.72 + 0.12 * Math.sin(time * 1.7),
    opacity: 0.82,
    extra: { corners, label: 'MIRROR X', active: true },
  }));

  const swatchLabels = ['MAGENTA', 'AMBER', 'MINT', 'CYAN', 'VIOLET'];
  for (let i = 0; i < 5; i++) {
    const selected = i === selectedSwatch;
    prims.push(makePrim(cam, 'swatch', `studio-swatch-${i}`, {
      x: 3.15 - i * 0.05,
      y: 1.05 - i * 0.44,
      z: -1.35 + (i % 2) * 0.08,
    }, { width: 0.32, height: 0.32 }, {
      color: palette[i],
      glow: selected ? 2.2 : 1.1,
      intensity: selected ? 1 : 0.55 + 0.2 * Math.sin(time * 2 + i),
      opacity: 0.95,
      extra: { swatchIndex: i, label: swatchLabels[i], selected },
    }));
  }

  const gizmoOrigin = { x: -3.25, y: -1.35, z: -1.1 };
  const originScreen = project3d(gizmoOrigin.x, gizmoOrigin.y, gizmoOrigin.z, cam);
  const axes = [
    { axis: 'X', label: 'X', color: '#ff2d9c', end: { x: gizmoOrigin.x + 0.62, y: gizmoOrigin.y, z: gizmoOrigin.z }, dx: 9, dy: 0 },
    { axis: 'Y', label: 'Y', color: '#2dffb3', end: { x: gizmoOrigin.x, y: gizmoOrigin.y + 0.62, z: gizmoOrigin.z }, dx: 0, dy: -10 },
    { axis: 'Z', label: 'Z', color: '#38bdf8', end: { x: gizmoOrigin.x, y: gizmoOrigin.y, z: gizmoOrigin.z + 0.62 }, dx: 8, dy: 6 },
  ].map((item) => {
    const end = project3d(item.end.x, item.end.y, item.end.z, cam);
    return {
      axis: item.axis,
      label: item.label,
      color: item.color,
      end: { x: r2(end.x), y: r2(end.y) },
      dx: item.dx,
      dy: item.dy,
    };
  });
  prims.push(makePrim(cam, 'gizmo', 'studio-gizmo', gizmoOrigin, { radius: 0.04 }, {
    color: '#e6f8ff',
    glow: 1.2,
    intensity: 0.7,
    opacity: 0.9,
    extra: {
      originScreen: { x: r2(originScreen.x), y: r2(originScreen.y) },
      axes,
    },
  }));

  for (let i = 0; i < 8; i++) {
    const a = i * (TAU / 8) + time * 0.18;
    prims.push(makePrim(cam, 'mote', `studio-mote-${i}`, {
      x: Math.cos(a) * 3.6,
      y: -0.9 + ((i * 31) % 8) * 0.32,
      z: origin.z + Math.sin(a) * 2.0,
    }, { radius: 0.045 }, {
      color: palette[i % palette.length],
      glow: 1.4,
      intensity: 0.45 + 0.25 * Math.sin(time * 1.7 + i),
      opacity: 0.72,
    }));
  }
  return prims;
}

const PREVIEW_BUILDERS = Object.freeze({
  'stage-five-panel': buildStagePreset,
  'pulse-neon-orbs': buildPulsePreset,
  'cinema-curved-screen': buildCinemaPreset,
  'zen-koi-ripples': buildZenPreset,
  'solar-orbiting-planets': buildSolarPreset,
  'beats-pad-grid': buildBeatsPreset,
  'whiteboard-prism-ribbons': buildWhiteboardPreset,
  'tabletop-8x8-grid': buildTabletopPreset,
  'cyberdeck-telemetry-pillars': buildCyberdeckPreset,
  'earth-holographic-globe': buildEarthPreset,
  'synth-modular-rack': buildSynthPreset,
  'studio3d-voxel-sculptor': buildStudio3DPreset,
});

function applyImpulse(prims, pointer, impulse) {
  if (impulse <= 0) return;
  const hitX = pointer.x * PREVIEW_VIEW_WIDTH;
  const hitY = pointer.y * PREVIEW_VIEW_HEIGHT;
  for (const prim of prims) {
    const distance = Math.hypot(prim.x - hitX, prim.y - hitY);
    const boost = impulse * clamp(1 - distance / 240, 0, 1);
    if (boost <= 0.001) continue;
    prim.intensity = r3(clamp(prim.intensity + boost * 0.9, 0, 2.2));
    prim.glow = r2(clamp(prim.glow + boost * 2.2, 0, 5));
    if (prim.kind !== 'screen' && prim.kind !== 'grid' && prim.kind !== 'ribbon' && prim.kind !== 'wave') {
      prim.radius = r2(prim.radius * (1 + boost * 0.18));
    }
  }
}

/**
 * Pure deterministic 3D → 2D projection for the selected world's preview stage.
 * Produces additive-optics primitives in a 960×540 logical viewBox for the
 * bespoke preset of each of the 12 worlds. `pointerNorm` is `{x, y}` in 0..1
 * (default 0.5, 0.5); an optional 4th argument `{ impulse }` brightens targets
 * near the pointer for click interactions. Unknown world ids return null.
 */
export function projectWorldPreviewFrame(worldId, timeSec, pointerNorm, options = {}) {
  const world = resolveArcadeWorld(worldId);
  if (!world) return null;
  const time = finiteNumber(timeSec, 0);
  const pointer = normalizePointer(pointerNorm);
  const pointerX = (pointer.x - 0.5) * 2;
  const pointerY = (pointer.y - 0.5) * 2;
  const cam = {
    yaw: r4(pointerX * 0.58 + Math.sin(time * 0.21) * 0.045),
    pitch: r4(0.13 - pointerY * 0.34 + Math.cos(time * 0.17) * 0.018),
    distance: 9.4,
    fov: 600,
    centerX: PREVIEW_VIEW_WIDTH / 2,
    centerY: PREVIEW_VIEW_HEIGHT / 2 + 34,
  };
  const builder = PREVIEW_BUILDERS[world.previewPreset] || buildStagePreset;
  const prims = builder({ world, time, pointer, cam });
  const impulse = clamp(finiteNumber(options && options.impulse, 0), 0, 1);
  applyImpulse(prims, pointer, impulse);
  prims.sort((a, b) => {
    if (b.z !== a.z) return b.z - a.z;
    if (a.id < b.id) return -1;
    if (a.id > b.id) return 1;
    return 0;
  });

  const byKind = {};
  let totalGlow = 0;
  prims.forEach((prim, index) => {
    prim.order = index;
    byKind[prim.kind] = (byKind[prim.kind] || 0) + 1;
    totalGlow += prim.glow;
  });

  return {
    worldId: world.id,
    title: world.title,
    category: world.category,
    preset: world.previewPreset,
    accent: world.accent,
    time: r4(time),
    pointer: { x: pointer.x, y: pointer.y },
    viewBox: { width: PREVIEW_VIEW_WIDTH, height: PREVIEW_VIEW_HEIGHT },
    camera: {
      yaw: cam.yaw,
      pitch: cam.pitch,
      distance: cam.distance,
      fov: cam.fov,
      pointerX: r4(pointerX),
      pointerY: r4(pointerY),
    },
    additive: true,
    interaction: {
      impulse: r3(impulse),
      active: impulse > 0.001,
      hit: { x: r2(pointer.x * PREVIEW_VIEW_WIDTH), y: r2(pointer.y * PREVIEW_VIEW_HEIGHT) },
    },
    primitives: prims,
    stats: {
      primitiveCount: prims.length,
      visibleCount: prims.length,
      byKind,
      totalGlow: r2(totalGlow),
      interactive: true,
    },
  };
}

/* ── 6. Scoped obsidian-glass styles (injected once) ──────────────────────── */

export const BLOODXR_ARCADE_CSS = `
.bxr-arcade {
  --bxr-bg: #05060c;
  --bxr-panel: rgba(11, 13, 22, 0.86);
  --bxr-panel-2: rgba(15, 18, 30, 0.72);
  --bxr-line: rgba(255, 255, 255, 0.09);
  --bxr-line-strong: rgba(255, 255, 255, 0.18);
  --bxr-ink: var(--ink, #f8f6fb);
  --bxr-muted: var(--muted, #a39fb0);
  --bxr-accent: #ff2e58;
  --bxr-accent-2: #38bdf8;
  --bxr-accent-soft: rgba(255, 46, 88, 0.16);
  position: relative;
  isolation: isolate;
  overflow: hidden;
  margin: clamp(24px, 4vw, 48px) 0;
  padding: clamp(16px, 3vw, 34px);
  color: var(--bxr-ink);
  font-family: var(--font-ui, "Inter", system-ui, sans-serif);
  border-radius: var(--radius-xl, 34px);
  border: 1px solid var(--bxr-line);
  background:
    radial-gradient(110% 80% at 0% 0%, var(--bxr-accent-soft), transparent 52%),
    radial-gradient(100% 80% at 100% 0%, rgba(56, 189, 248, 0.1), transparent 54%),
    linear-gradient(180deg, rgba(12, 13, 24, 0.96), rgba(4, 5, 10, 0.98));
  box-shadow: 0 30px 90px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.06);
  transition: --bxr-accent 0.3s ease;
}
.bxr-arcade *, .bxr-arcade *::before, .bxr-arcade *::after { box-sizing: border-box; }
.bxr-arcade [hidden] { display: none !important; }
.bxr-arcade button, .bxr-arcade input { font: inherit; color: inherit; }
.bxr-arcade button { cursor: pointer; }
.bxr-arcade button:focus-visible,
.bxr-arcade input:focus-visible,
.bxr-canvas:focus-visible { outline: 2px solid var(--bxr-accent); outline-offset: 2px; }
.bxr-arcade ::selection { background: var(--bxr-accent); color: #fff; }
.bxr-sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.bxr-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
}
.bxr-head-copy { max-width: 720px; }
.bxr-kicker {
  display: inline-block;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  letter-spacing: 0.18em;
  color: var(--bxr-accent);
}
.bxr-title {
  margin: 8px 0;
  font-family: var(--font-display, "Syne", system-ui, sans-serif);
  font-size: clamp(24px, 3.4vw, 38px);
  line-height: 1.04;
  letter-spacing: -0.02em;
}
.bxr-title em { color: var(--bxr-accent); font-style: normal; }
.bxr-sub { margin: 0; color: var(--bxr-muted); font-size: 14px; line-height: 1.55; max-width: 66ch; }
.bxr-head-meta { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.bxr-chip {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 7px 12px;
  border-radius: 999px;
  border: 1px solid var(--bxr-line);
  background: rgba(255, 255, 255, 0.03);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  letter-spacing: 0.1em;
  color: var(--bxr-muted);
  white-space: nowrap;
}
.bxr-chip-live { color: var(--bxr-accent); border-color: var(--bxr-accent); }
.bxr-chip-live::before {
  content: "";
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--bxr-accent);
  box-shadow: 0 0 10px var(--bxr-accent);
  animation: bxr-pulse 1.8s ease-in-out infinite;
}

.bxr-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 20px 0 16px;
}
.bxr-cats { display: flex; flex-wrap: wrap; gap: 8px; }
.bxr-pill {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  min-height: 34px;
  padding: 6px 13px;
  border-radius: 999px;
  border: 1px solid var(--bxr-line);
  background: rgba(255, 255, 255, 0.035);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.01em;
  transition: border-color 0.16s ease, background 0.16s ease, color 0.16s ease, transform 0.16s ease;
}
.bxr-pill:hover { border-color: var(--bxr-line-strong); transform: translateY(-1px); }
.bxr-pill.is-active {
  border-color: var(--bxr-accent);
  background: var(--bxr-accent-soft);
  color: #fff;
}
.bxr-pill-count {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  color: var(--bxr-muted);
}
.bxr-pill.is-active .bxr-pill-count { color: var(--bxr-accent); }
.bxr-search { position: relative; flex: 1 1 240px; max-width: 340px; min-width: 200px; }
.bxr-search-input {
  width: 100%;
  min-height: 38px;
  padding: 8px 14px 8px 36px;
  border-radius: 999px;
  border: 1px solid var(--bxr-line);
  background: rgba(255, 255, 255, 0.035) url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='14' height='14' viewBox='0 0 24 24' fill='none' stroke='%23a39fb0' stroke-width='2' stroke-linecap='round'%3E%3Ccircle cx='11' cy='11' r='7'/%3E%3Cpath d='m20 20-3.5-3.5'/%3E%3C/svg%3E") no-repeat 13px center;
  font-size: 13px;
  outline: none;
  transition: border-color 0.16s ease, background-color 0.16s ease;
}
.bxr-search-input::placeholder { color: var(--bxr-muted); opacity: 0.8; }
.bxr-search-input:focus { border-color: var(--bxr-accent); background-color: rgba(255, 255, 255, 0.06); }

.bxr-layout {
  display: grid;
  grid-template-columns: minmax(260px, 340px) minmax(0, 1fr);
  gap: clamp(14px, 2vw, 22px);
  align-items: start;
}
.bxr-gallery {
  padding: 14px;
  border-radius: 22px;
  border: 1px solid var(--bxr-line);
  background: linear-gradient(180deg, rgba(15, 17, 30, 0.78), rgba(7, 8, 15, 0.82));
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.05);
}
.bxr-gallery-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
}
.bxr-gallery-title {
  margin: 0;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--bxr-muted);
}
.bxr-gallery-count {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  color: var(--bxr-accent);
}
.bxr-gallery-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 8px;
  max-height: 620px;
  overflow-y: auto;
  padding-right: 2px;
  scrollbar-width: thin;
  scrollbar-color: rgba(255, 255, 255, 0.18) transparent;
}
.bxr-world-card {
  position: relative;
  display: grid;
  gap: 4px;
  width: 100%;
  padding: 11px 12px 10px 14px;
  text-align: left;
  border-radius: 14px;
  border: 1px solid var(--bxr-line);
  background: rgba(255, 255, 255, 0.028);
  overflow: hidden;
  transition: border-color 0.16s ease, background 0.16s ease, transform 0.16s ease;
}
.bxr-world-card:hover { border-color: var(--bxr-line-strong); transform: translateX(2px); background: rgba(255, 255, 255, 0.05); }
.bxr-world-card.is-active {
  border-color: var(--bxr-card-accent, var(--bxr-accent));
  background: linear-gradient(95deg, rgba(255, 255, 255, 0.07), rgba(255, 255, 255, 0.02));
  box-shadow: 0 8px 26px rgba(0, 0, 0, 0.35), inset 0 0 0 1px rgba(255, 255, 255, 0.04);
}
.bxr-world-card.is-active .bxr-card-accent { opacity: 1; box-shadow: 0 0 16px var(--bxr-card-accent, var(--bxr-accent)); }
.bxr-world-card.is-hidden { display: none; }
.bxr-card-accent {
  position: absolute;
  left: 0;
  top: 8px;
  bottom: 8px;
  width: 3px;
  border-radius: 3px;
  background: var(--bxr-card-accent, var(--bxr-accent));
  opacity: 0.55;
  transition: opacity 0.16s ease;
}
.bxr-card-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.bxr-card-glyph {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: 8px;
  border: 1px solid var(--bxr-card-accent, var(--bxr-accent));
  background: rgba(255, 255, 255, 0.03);
  color: var(--bxr-card-accent, var(--bxr-accent));
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  font-weight: 700;
  letter-spacing: 0.04em;
}
.bxr-card-hz {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.08em;
  color: var(--bxr-muted);
}
.bxr-card-title {
  font-family: var(--font-display, "Syne", system-ui, sans-serif);
  font-size: 14px;
  font-weight: 600;
  line-height: 1.2;
  color: #fff;
}
.bxr-card-cat {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--bxr-card-accent, var(--bxr-accent));
}
.bxr-card-gesture {
  font-size: 11px;
  line-height: 1.45;
  color: var(--bxr-muted);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.bxr-card-preview {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  color: rgba(163, 159, 176, 0.7);
  letter-spacing: 0.04em;
}
.bxr-empty {
  margin: 10px 4px 4px;
  padding: 18px 12px;
  border-radius: 14px;
  border: 1px dashed var(--bxr-line-strong);
  text-align: center;
  color: var(--bxr-muted);
  font-size: 12px;
  line-height: 1.5;
}

.bxr-stage {
  display: grid;
  gap: 12px;
  min-width: 0;
}
.bxr-stage-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.bxr-stage-titles { min-width: 0; }
.bxr-stage-title {
  margin: 0;
  font-family: var(--font-display, "Syne", system-ui, sans-serif);
  font-size: clamp(19px, 2.2vw, 26px);
  line-height: 1.1;
  letter-spacing: -0.01em;
}
.bxr-stage-meta {
  margin: 4px 0 0;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  letter-spacing: 0.08em;
  color: var(--bxr-muted);
}
.bxr-stage-tools { display: flex; align-items: center; gap: 8px; }
.bxr-pause {
  min-height: 32px;
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid var(--bxr-line);
  background: rgba(255, 255, 255, 0.035);
  font-size: 11px;
  font-weight: 600;
  color: var(--bxr-muted);
}
.bxr-pause:hover { border-color: var(--bxr-line-strong); color: #fff; }

.bxr-canvas-wrap {
  position: relative;
  border-radius: 22px;
  overflow: hidden;
  border: 1px solid var(--bxr-line);
  background: #04050a;
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.5), inset 0 1px 0 rgba(255, 255, 255, 0.06);
}
.bxr-canvas-wrap::after {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  border-radius: inherit;
  box-shadow: inset 0 0 80px rgba(0, 0, 0, 0.5);
}
.bxr-canvas {
  display: block;
  width: 100%;
  height: clamp(280px, 46vw, 520px);
  max-height: 62vh;
  aspect-ratio: 16 / 9;
  touch-action: none;
  cursor: grab;
  background: radial-gradient(circle at 50% 45%, rgba(255, 255, 255, 0.05), transparent 60%), #04050a;
}
.bxr-canvas.is-dragging { cursor: grabbing; }
.bxr-hud {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: 14px 16px;
  pointer-events: none;
  font-family: var(--font-mono, ui-monospace, monospace);
}
.bxr-hud-top { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; }
.bxr-hud-world { display: grid; gap: 3px; }
.bxr-hud-kicker { font-size: 9px; letter-spacing: 0.16em; color: var(--bxr-accent); text-transform: uppercase; }
.bxr-hud-title { font-size: 12px; font-weight: 700; letter-spacing: 0.06em; color: #fff; text-shadow: 0 2px 14px rgba(0, 0, 0, 0.8); }
.bxr-hud-readout {
  padding: 5px 9px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  background: rgba(4, 5, 10, 0.55);
  font-size: 9px;
  letter-spacing: 0.06em;
  color: rgba(248, 246, 251, 0.82);
  white-space: nowrap;
  backdrop-filter: blur(8px);
}
.bxr-hud-bottom { display: flex; flex-wrap: wrap; align-items: flex-end; justify-content: space-between; gap: 8px; }
.bxr-hud-hint {
  font-size: 9px;
  letter-spacing: 0.08em;
  color: rgba(248, 246, 251, 0.62);
  text-shadow: 0 1px 10px rgba(0, 0, 0, 0.9);
}
.bxr-hud-interactions {
  padding: 4px 9px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  background: rgba(4, 5, 10, 0.5);
  font-size: 9px;
  letter-spacing: 0.06em;
  color: var(--bxr-accent);
  white-space: nowrap;
}

.bxr-gesture {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px 12px;
  padding: 11px 14px;
  border-radius: 14px;
  border: 1px solid var(--bxr-line);
  background: var(--bxr-panel-2);
}
.bxr-gesture-label {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.16em;
  color: var(--bxr-accent);
  white-space: nowrap;
}
.bxr-gesture-text { flex: 1 1 240px; font-size: 12px; line-height: 1.5; color: var(--bxr-ink); }
.bxr-dimming {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.06em;
  padding: 4px 9px;
  border-radius: 999px;
  border: 1px solid var(--bxr-line);
  color: var(--bxr-muted);
  white-space: nowrap;
}

.bxr-telemetry {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
}
.bxr-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  border-radius: 9px;
  border: 1px solid var(--bxr-line);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.055), rgba(255, 255, 255, 0.02));
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  letter-spacing: 0.05em;
  color: var(--bxr-ink);
  white-space: nowrap;
}
.bxr-badge::before {
  content: "";
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--bxr-accent);
  box-shadow: 0 0 8px var(--bxr-accent);
}
.bxr-badge-hz { border-color: var(--bxr-accent); color: #fff; }
.bxr-badge-preset { color: var(--bxr-muted); }

.bxr-wasm {
  display: grid;
  gap: 12px;
  padding: 14px;
  border-radius: 18px;
  border: 1px solid var(--bxr-line);
  background: linear-gradient(180deg, rgba(14, 16, 28, 0.82), rgba(6, 7, 13, 0.86));
}
.bxr-wasm-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.bxr-wasm-path-wrap { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; min-width: 0; }
.bxr-wasm-label {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.16em;
  color: var(--bxr-muted);
}
.bxr-wasm-path {
  padding: 4px 8px;
  border-radius: 7px;
  border: 1px solid var(--bxr-line);
  background: rgba(0, 0, 0, 0.35);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 11px;
  color: var(--bxr-accent);
  overflow-wrap: anywhere;
}
.bxr-wasm-state {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1 1 100%;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  line-height: 1.5;
  color: var(--bxr-muted);
}
.bxr-dot {
  flex: none;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--bxr-muted);
  box-shadow: 0 0 0 3px rgba(255, 255, 255, 0.05);
  transition: background 0.18s ease, box-shadow 0.18s ease;
}
.bxr-dot.is-loading { background: #f5c451; box-shadow: 0 0 0 3px rgba(245, 196, 81, 0.16), 0 0 12px rgba(245, 196, 81, 0.8); animation: bxr-pulse 0.9s ease-in-out infinite; }
.bxr-dot.is-ok { background: #2dffb3; box-shadow: 0 0 0 3px rgba(45, 255, 179, 0.16), 0 0 12px rgba(45, 255, 179, 0.85); }
.bxr-dot.is-error { background: #ff2e58; box-shadow: 0 0 0 3px rgba(255, 46, 88, 0.16), 0 0 12px rgba(255, 46, 88, 0.8); }
.bxr-wasm-status[data-state="ok"] { color: #b8ffe5; }
.bxr-wasm-status[data-state="error"] { color: #ffb3c2; }
.bxr-wasm-status[data-state="loading"] { color: #ffe7a3; }

.bxr-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 9px;
}
.bxr-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 40px;
  padding: 9px 16px;
  border-radius: 999px;
  border: 1px solid var(--bxr-line-strong);
  background: rgba(255, 255, 255, 0.045);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.01em;
  transition: transform 0.16s ease, border-color 0.16s ease, background 0.16s ease, box-shadow 0.16s ease;
}
.bxr-btn:hover { transform: translateY(-1px); border-color: rgba(255, 255, 255, 0.34); }
.bxr-btn:active { transform: translateY(0); }
.bxr-btn-primary {
  border-color: var(--bxr-accent);
  background: linear-gradient(180deg, var(--bxr-accent), var(--bxr-accent));
  color: #08080f;
  box-shadow: 0 10px 26px var(--bxr-accent-soft);
}
.bxr-btn-primary:hover { box-shadow: 0 14px 34px var(--bxr-accent-soft); filter: brightness(1.06); }
.bxr-btn-probe { border-color: var(--bxr-accent-2); color: #e6f8ff; background: rgba(56, 189, 248, 0.09); }
.bxr-btn-probe[aria-busy="true"] { opacity: 0.8; cursor: progress; }
.bxr-launch-status {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  letter-spacing: 0.03em;
  color: var(--bxr-muted);
}
.bxr-wasm-note {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.04em;
  color: rgba(163, 159, 176, 0.72);
}

@keyframes bxr-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.4; }
}
@keyframes bxr-glow {
  0%, 100% { box-shadow: 0 0 0 rgba(255, 255, 255, 0); }
  50% { box-shadow: 0 0 26px var(--bxr-accent-soft); }
}

@media (max-width: 1080px) {
  .bxr-layout { grid-template-columns: 1fr; }
  .bxr-gallery-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    max-height: none;
  }
  .bxr-card-gesture { display: none; }
}
@media (max-width: 720px) {
  .bxr-gallery-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .bxr-toolbar { align-items: stretch; }
  .bxr-search { max-width: none; flex-basis: 100%; }
  .bxr-canvas { height: clamp(230px, 64vw, 360px); }
  .bxr-hud { padding: 10px 11px; }
  .bxr-hud-hint { display: none; }
  .bxr-actions { width: 100%; }
  .bxr-btn { flex: 1 1 auto; }
}
@media (max-width: 460px) {
  .bxr-gallery-grid { grid-template-columns: 1fr; }
}
@media (prefers-reduced-motion: reduce) {
  .bxr-chip-live::before,
  .bxr-dot.is-loading { animation: none; }
  .bxr-world-card, .bxr-pill, .bxr-btn, .bxr-pause, .bxr-dot, .bxr-pill:hover, .bxr-world-card:hover, .bxr-btn:hover { transition: none; }
  .bxr-pill:hover, .bxr-world-card:hover, .bxr-btn:hover { transform: none; }
}
`;

/** Inject the scoped arcade stylesheet once per document. Safe no-op headless. */
export function ensureBloodXrArcadeStyles(doc, fallbackParent) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  const host = (doc.head && typeof doc.head.appendChild === 'function')
    ? doc.head
    : (fallbackParent && typeof fallbackParent.appendChild === 'function' ? fallbackParent : null);
  if (!host) return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(BLOODXR_ARCADE_STYLE_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = BLOODXR_ARCADE_STYLE_ID;
  style.textContent = BLOODXR_ARCADE_CSS;
  host.appendChild(style);
  return style;
}

/* ── 7. Canvas painter (additive optics) ──────────────────────────────────── */

function roundedRectPath(ctx, x, y, w, h, r) {
  const radius = Math.max(0, Math.min(r, Math.abs(w) / 2, Math.abs(h) / 2));
  ctx.beginPath();
  ctx.moveTo(x - w / 2 + radius, y - h / 2);
  ctx.lineTo(x + w / 2 - radius, y - h / 2);
  ctx.quadraticCurveTo(x + w / 2, y - h / 2, x + w / 2, y - h / 2 + radius);
  ctx.lineTo(x + w / 2, y + h / 2 - radius);
  ctx.quadraticCurveTo(x + w / 2, y + h / 2, x + w / 2 - radius, y + h / 2);
  ctx.lineTo(x - w / 2 + radius, y + h / 2);
  ctx.quadraticCurveTo(x - w / 2, y + h / 2, x - w / 2, y + h / 2 - radius);
  ctx.lineTo(x - w / 2, y - h / 2 + radius);
  ctx.quadraticCurveTo(x - w / 2, y - h / 2, x - w / 2 + radius, y - h / 2);
  ctx.closePath();
}

function drawGlowDot(ctx, x, y, radius, color, alpha, glow) {
  const r = Math.max(0.6, radius);
  const halo = Math.max(r * (1.6 + glow * 0.9), 2);
  const gradient = ctx.createRadialGradient(x, y, 0, x, y, halo);
  gradient.addColorStop(0, hexToRgba(color, clamp(alpha, 0, 1)));
  gradient.addColorStop(0.35, hexToRgba(color, clamp(alpha * 0.65, 0, 1)));
  gradient.addColorStop(1, hexToRgba(color, 0));
  ctx.fillStyle = gradient;
  ctx.beginPath();
  ctx.arc(x, y, halo, 0, TAU);
  ctx.fill();
  ctx.fillStyle = hexToRgba('#ffffff', clamp(alpha * 0.85, 0, 1));
  ctx.beginPath();
  ctx.arc(x, y, Math.max(0.5, r * 0.32), 0, TAU);
  ctx.fill();
}

function drawPrimitive(ctx, prim, frame) {
  const alpha = clamp(prim.opacity, 0, 1);
  const intensity = clamp(prim.intensity, 0, 2.2);
  const color = prim.color;
  const glow = prim.glow;
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';

  switch (prim.kind) {
    case 'panel': {
      const w = Math.max(8, prim.width);
      const h = Math.max(6, prim.height);
      ctx.globalAlpha = alpha;
      ctx.translate(prim.x, prim.y);
      ctx.rotate(prim.rotation || 0);
      ctx.fillStyle = hexToRgba(color, 0.07 + intensity * 0.16);
      roundedRectPath(ctx, 0, 0, w, h, Math.min(w, h) * 0.11);
      ctx.fill();
      ctx.lineWidth = 1.2 + glow * 0.55;
      ctx.strokeStyle = hexToRgba(color, 0.35 + intensity * 0.55);
      ctx.stroke();
      ctx.fillStyle = hexToRgba(color, 0.2 + intensity * 0.35);
      roundedRectPath(ctx, 0, -h * 0.36, w * 0.55, Math.max(2.5, h * 0.07), 2);
      ctx.fill();
      ctx.fillStyle = hexToRgba('#ffffff', 0.35 * intensity);
      ctx.beginPath();
      ctx.arc(-w / 2 + 8, -h / 2 + 8, 2, 0, TAU);
      ctx.fill();
      if (prim.socket !== undefined) {
        ctx.font = '700 9px ui-monospace, monospace';
        ctx.textAlign = 'left';
        ctx.textBaseline = 'bottom';
        ctx.fillStyle = hexToRgba(color, 0.85);
        ctx.fillText(String(prim.socket + 1).padStart(2, '0'), -w / 2 + 6, h / 2 - 5);
      }
      break;
    }
    case 'pedestal': {
      const w = Math.max(3, prim.width);
      const h = Math.max(6, prim.height);
      const grad = ctx.createLinearGradient(prim.x, prim.y - h / 2, prim.x, prim.y + h / 2);
      grad.addColorStop(0, hexToRgba(color, 0.85 * alpha));
      grad.addColorStop(1, hexToRgba(color, 0.05 * alpha));
      ctx.fillStyle = grad;
      ctx.fillRect(prim.x - w / 2, prim.y - h / 2, w, h);
      ctx.fillStyle = hexToRgba(color, 0.8 * alpha);
      ctx.beginPath();
      ctx.ellipse(prim.x, prim.y + h / 2, w * 1.15, w * 0.42, 0, 0, TAU);
      ctx.fill();
      if (prim.active) drawGlowDot(ctx, prim.x, prim.y - h / 2, w * 0.3, '#ffffff', 0.8 * intensity, glow);
      break;
    }
    case 'orb':
    case 'sun':
    case 'core': {
      const radius = Math.max(1.5, prim.radius);
      const halo = radius * (1.8 + glow * 0.55) * (prim.kind === 'sun' ? 1.7 : 1);
      const grad = ctx.createRadialGradient(prim.x, prim.y, 0, prim.x, prim.y, halo);
      grad.addColorStop(0, hexToRgba(color, 0.95 * alpha));
      grad.addColorStop(0.28, hexToRgba(color, 0.66 * alpha));
      grad.addColorStop(0.62, hexToRgba(color, 0.2 * alpha));
      grad.addColorStop(1, hexToRgba(color, 0));
      ctx.globalAlpha = 1;
      ctx.fillStyle = grad;
      ctx.beginPath();
      ctx.arc(prim.x, prim.y, halo, 0, TAU);
      ctx.fill();
      ctx.fillStyle = hexToRgba('#ffffff', clamp(0.55 + intensity * 0.3, 0, 0.95));
      ctx.beginPath();
      ctx.arc(prim.x, prim.y, Math.max(1, radius * 0.42), 0, TAU);
      ctx.fill();
      if (prim.kind === 'sun') {
        ctx.strokeStyle = hexToRgba(color, 0.55 * alpha);
        ctx.lineWidth = 1.5;
        ctx.beginPath();
        ctx.arc(prim.x, prim.y, radius * 1.45, 0, TAU);
        ctx.stroke();
      }
      break;
    }
    case 'planet': {
      const radius = Math.max(1.5, prim.radius);
      drawGlowDot(ctx, prim.x, prim.y, radius * 0.55, color, 0.9 * alpha, glow);
      if (prim.ringed) {
        ctx.strokeStyle = hexToRgba('#fde68a', 0.55 * alpha);
        ctx.lineWidth = Math.max(1, radius * 0.18);
        ctx.beginPath();
        ctx.ellipse(prim.x, prim.y, radius * 1.9, radius * 0.62, -0.35, 0, TAU);
        ctx.stroke();
      }
      break;
    }
    case 'ring':
    case 'orbit': {
      const rx = Math.max(2, prim.radius);
      const ry = rx * clamp(prim.squash ?? 0.36, 0.12, 1);
      ctx.globalAlpha = alpha;
      ctx.strokeStyle = hexToRgba(color, 0.28 + intensity * 0.42);
      ctx.lineWidth = prim.kind === 'orbit' ? 1.1 : 1.5;
      ctx.setLineDash(prim.kind === 'orbit' ? [5, 6] : []);
      ctx.beginPath();
      ctx.ellipse(prim.x, prim.y, rx, ry, prim.rotation || 0, 0, TAU);
      ctx.stroke();
      ctx.setLineDash([]);
      break;
    }
    case 'screen': {
      const mesh = Array.isArray(prim.mesh) ? prim.mesh : [];
      const rows = mesh.length;
      ctx.globalAlpha = 1;
      for (let r = 0; r < rows - 1; r++) {
        const row = mesh[r];
        const next = mesh[r + 1];
        if (!Array.isArray(row) || !Array.isArray(next)) continue;
        for (let c = 0; c < row.length - 1; c++) {
          const a = row[c];
          const b = row[c + 1];
          const d = next[c + 1];
          const e = next[c];
          if (!a || !b || !d || !e) continue;
          const cx = (a.x + b.x + d.x + e.x) / 4;
          const cy = (a.y + b.y + d.y + e.y) / 4;
          const dx = (cx - 480) / 480;
          const dy = (cy - 300) / 300;
          const face = clamp(1 - Math.hypot(dx, dy) * 0.55, 0.2, 1);
          const flicker = 0.9 + 0.1 * Math.sin(frame.time * 2.4 + c * 0.7 + r * 0.4);
          ctx.fillStyle = hexToRgba(color, 0.05 + face * 0.15 * flicker * intensity);
          ctx.beginPath();
          ctx.moveTo(a.x, a.y);
          ctx.lineTo(b.x, b.y);
          ctx.lineTo(d.x, d.y);
          ctx.lineTo(e.x, e.y);
          ctx.closePath();
          ctx.fill();
          ctx.strokeStyle = hexToRgba(prim.accent2 || color, 0.14 + face * 0.12);
          ctx.lineWidth = 0.6;
          ctx.stroke();
        }
      }
      const first = mesh[0] || [];
      const leftTop = first[0];
      const rightTop = first[first.length - 1];
      const last = mesh[mesh.length - 1] || [];
      const leftBottom = last[0];
      const rightBottom = last[last.length - 1];
      if (leftTop && rightTop && leftBottom && rightBottom) {
        ctx.strokeStyle = hexToRgba(color, 0.45 + intensity * 0.3);
        ctx.lineWidth = 1.6 + glow * 0.4;
        ctx.beginPath();
        ctx.moveTo(leftTop.x, leftTop.y);
        for (let c = 1; c < first.length; c++) ctx.lineTo(first[c].x, first[c].y);
        for (let r = 1; r < mesh.length; r++) ctx.lineTo(mesh[r][mesh[r].length - 1].x, mesh[r][mesh[r].length - 1].y);
        for (let c = last.length - 2; c >= 0; c--) ctx.lineTo(last[c].x, last[c].y);
        for (let r = mesh.length - 2; r >= 0; r--) ctx.lineTo(mesh[r][0].x, mesh[r][0].y);
        ctx.closePath();
        ctx.stroke();
        ctx.font = '700 10px ui-monospace, monospace';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        ctx.fillStyle = hexToRgba('#fff7e6', 0.78);
        ctx.fillText(prim.label || 'CINEMA', prim.x, prim.y);
      }
      break;
    }
    case 'slider': {
      const w = Math.max(14, prim.width);
      const h = Math.max(3, prim.height);
      roundedRectPath(ctx, prim.x, prim.y, w, h, h / 2);
      ctx.fillStyle = hexToRgba(color, 0.18 * alpha);
      ctx.fill();
      ctx.strokeStyle = hexToRgba(color, 0.55 * alpha);
      ctx.lineWidth = 1;
      ctx.stroke();
      const knobX = prim.x - w / 2 + w * clamp(prim.value ?? 0.5, 0, 1);
      drawGlowDot(ctx, knobX, prim.y, h * 0.8, color, 0.9, 1.4);
      ctx.font = '600 8px ui-monospace, monospace';
      ctx.textAlign = 'center';
      ctx.textBaseline = 'top';
      ctx.fillStyle = hexToRgba('#e6f8ff', 0.62);
      ctx.fillText(prim.label || '', prim.x, prim.y + h + 5);
      break;
    }
    case 'ripple': {
      const rx = Math.max(2, prim.radius);
      ctx.globalAlpha = alpha;
      ctx.strokeStyle = hexToRgba(color, 0.3 + intensity * 0.45);
      ctx.lineWidth = 1.4;
      ctx.beginPath();
      ctx.ellipse(prim.x, prim.y, rx, rx * clamp(prim.squash ?? 0.38, 0.1, 1), 0, 0, TAU);
      ctx.stroke();
      break;
    }
    case 'koi': {
      const w = Math.max(16, prim.width);
      const h = Math.max(9, prim.height);
      ctx.globalAlpha = alpha;
      ctx.translate(prim.x, prim.y);
      ctx.rotate(prim.rotation || 0);
      ctx.fillStyle = hexToRgba(color, 0.22 + intensity * 0.25);
      ctx.beginPath();
      ctx.ellipse(0, 0, w * 0.42, h * 0.42, 0, 0, TAU);
      ctx.fill();
      ctx.strokeStyle = hexToRgba(color, 0.55 + intensity * 0.35);
      ctx.lineWidth = 1.2;
      ctx.beginPath();
      ctx.ellipse(0, 0, w * 0.42, h * 0.42, 0, 0, TAU);
      ctx.stroke();
      const tail = (prim.tailPhase ?? 0.5) - 0.5;
      ctx.fillStyle = hexToRgba(color, 0.55);
      ctx.beginPath();
      ctx.moveTo(-w * 0.36, 0);
      ctx.quadraticCurveTo(-w * 0.6, -h * (0.5 + tail * 0.4), -w * 0.72, -h * 0.28);
      ctx.quadraticCurveTo(-w * 0.52, 0, -w * 0.72, h * 0.28);
      ctx.quadraticCurveTo(-w * 0.6, h * (0.5 + tail * 0.4), -w * 0.36, 0);
      ctx.fill();
      ctx.fillStyle = hexToRgba('#ffffff', 0.9);
      ctx.beginPath();
      ctx.arc(w * 0.24, -h * 0.1, Math.max(1, w * 0.045), 0, TAU);
      ctx.fill();
      break;
    }
    case 'petal': {
      const w = Math.max(6, prim.width);
      const h = Math.max(3, prim.height);
      ctx.globalAlpha = alpha;
      ctx.translate(prim.x, prim.y);
      ctx.rotate(prim.rotation || 0);
      ctx.fillStyle = hexToRgba(color, 0.25 + intensity * 0.35);
      ctx.beginPath();
      ctx.ellipse(0, 0, w * 0.5, h * 0.5, 0, 0, TAU);
      ctx.fill();
      break;
    }
    case 'pad': {
      const w = Math.max(8, prim.width);
      const h = Math.max(5, prim.height);
      ctx.globalAlpha = alpha;
      ctx.translate(prim.x, prim.y);
      roundedRectPath(ctx, 0, 0, w, h, Math.min(w, h) * 0.2);
      ctx.fillStyle = hexToRgba(color, 0.1 + intensity * 0.34);
      ctx.fill();
      ctx.lineWidth = 1 + glow * 0.35;
      ctx.strokeStyle = hexToRgba(color, 0.35 + intensity * 0.55);
      ctx.stroke();
      if (intensity > 0.5) {
        ctx.fillStyle = hexToRgba('#ffffff', (intensity - 0.5) * 0.32);
        roundedRectPath(ctx, 0, 0, w * 0.52, h * 0.52, Math.min(w, h) * 0.14);
        ctx.fill();
      }
      break;
    }
    case 'wave': {
      const points = Array.isArray(prim.points) ? prim.points : [];
      if (points.length < 2) break;
      ctx.globalAlpha = alpha;
      ctx.strokeStyle = hexToRgba(color, 0.35 + intensity * 0.4);
      ctx.lineWidth = 4;
      ctx.beginPath();
      ctx.moveTo(points[0].x, points[0].y);
      for (let i = 1; i < points.length; i++) ctx.lineTo(points[i].x, points[i].y);
      ctx.stroke();
      ctx.strokeStyle = hexToRgba('#ffffff', 0.5 + intensity * 0.3);
      ctx.lineWidth = 1.2;
      ctx.stroke();
      break;
    }
    case 'ribbon': {
      const points = Array.isArray(prim.points) ? prim.points : [];
      if (points.length < 2) break;
      ctx.globalAlpha = alpha;
      ctx.strokeStyle = hexToRgba(color, 0.22 * intensity);
      ctx.lineWidth = (prim.thickness || 5) * 3.2;
      ctx.beginPath();
      ctx.moveTo(points[0].x, points[0].y);
      for (let i = 1; i < points.length; i++) ctx.lineTo(points[i].x, points[i].y);
      ctx.stroke();
      ctx.strokeStyle = hexToRgba(color, 0.72 + intensity * 0.22);
      ctx.lineWidth = prim.thickness || 5;
      ctx.stroke();
      ctx.strokeStyle = hexToRgba('#ffffff', 0.35);
      ctx.lineWidth = Math.max(1, (prim.thickness || 5) * 0.3);
      ctx.stroke();
      const anchor = points[Math.floor(points.length / 2)];
      if (anchor) drawGlowDot(ctx, anchor.x, anchor.y, 2.6, color, 0.9, 1.4);
      break;
    }
    case 'frame': {
      const corners = Array.isArray(prim.corners) ? prim.corners : null;
      ctx.globalAlpha = alpha;
      ctx.strokeStyle = hexToRgba(color, 0.35 + intensity * 0.35);
      ctx.lineWidth = 1.4;
      if (corners && corners.length >= 3) {
        ctx.fillStyle = hexToRgba(color, 0.045);
        ctx.beginPath();
        ctx.moveTo(corners[0].x, corners[0].y);
        for (let i = 1; i < corners.length; i++) ctx.lineTo(corners[i].x, corners[i].y);
        if (prim.closed) ctx.closePath();
        ctx.fill();
        ctx.stroke();
      } else {
        const w = Math.max(10, prim.width);
        const h = Math.max(10, prim.height);
        roundedRectPath(ctx, prim.x, prim.y, w, h, 12);
        ctx.fillStyle = hexToRgba(color, 0.04);
        ctx.fill();
        ctx.stroke();
      }
      break;
    }
    case 'board': {
      const corners = Array.isArray(prim.corners) ? prim.corners : [];
      if (corners.length >= 4) {
        ctx.globalAlpha = alpha;
        ctx.fillStyle = hexToRgba(color, 0.08);
        ctx.beginPath();
        ctx.moveTo(corners[0].x, corners[0].y);
        for (let i = 1; i < corners.length; i++) ctx.lineTo(corners[i].x, corners[i].y);
        ctx.closePath();
        ctx.fill();
        ctx.strokeStyle = hexToRgba(prim.accent2 || color, 0.55 + intensity * 0.3);
        ctx.lineWidth = 1.6;
        ctx.stroke();
      }
      break;
    }
    case 'piece': {
      const w = Math.max(5, prim.width);
      const h = Math.max(5, prim.height);
      ctx.globalAlpha = alpha;
      ctx.translate(prim.x, prim.y);
      if (prim.stack > 1) {
        ctx.fillStyle = hexToRgba(color, 0.16);
        roundedRectPath(ctx, 1.5, -3, w * 0.86, h * 0.86, Math.min(w, h) * 0.26);
        ctx.fill();
      }
      ctx.fillStyle = hexToRgba(color, 0.16 + intensity * 0.32);
      roundedRectPath(ctx, 0, 0, w * 0.86, h * 0.86, Math.min(w, h) * 0.26);
      ctx.fill();
      ctx.lineWidth = prim.focused ? 2 : 1;
      ctx.strokeStyle = hexToRgba(prim.focused ? '#ffffff' : color, 0.5 + intensity * 0.45);
      ctx.stroke();
      if (prim.focused) drawGlowDot(ctx, prim.x, prim.y, 3, '#ffffff', 0.85, 2);
      break;
    }
    case 'die': {
      const w = Math.max(8, prim.width || prim.radius * 2);
      const h = Math.max(8, prim.height || prim.radius * 2);
      ctx.globalAlpha = alpha;
      ctx.translate(prim.x, prim.y);
      ctx.rotate(prim.rotation || 0);
      ctx.fillStyle = hexToRgba(color, 0.16 + intensity * 0.28);
      roundedRectPath(ctx, 0, 0, w, h, w * 0.2);
      ctx.fill();
      ctx.strokeStyle = hexToRgba(color, 0.7);
      ctx.lineWidth = 1.2;
      ctx.stroke();
      const pips = clamp(Math.round(prim.value ?? 1), 1, 6);
      ctx.fillStyle = hexToRgba('#ffffff', 0.85);
      for (let p = 0; p < pips; p++) {
        const col = p % 2 === 0 ? -w * 0.16 : w * 0.16;
        const rowIndex = Math.floor(p / 2);
        const rowCount = Math.ceil(pips / 2);
        const rowY = rowCount === 1 ? 0 : (rowIndex - (rowCount - 1) / 2) * h * 0.26;
        ctx.beginPath();
        ctx.arc(col, rowY, Math.max(1, w * 0.06), 0, TAU);
        ctx.fill();
      }
      break;
    }
    case 'pillar': {
      const w = Math.max(5, prim.width);
      const h = Math.max(8, prim.height);
      const top = prim.y - h / 2;
      const bottom = prim.y + h / 2;
      const grad = ctx.createLinearGradient(prim.x, top, prim.x, bottom);
      grad.addColorStop(0, hexToRgba(color, 0.78 * alpha));
      grad.addColorStop(0.55, hexToRgba(color, 0.32 * alpha));
      grad.addColorStop(1, hexToRgba(color, 0.07 * alpha));
      ctx.fillStyle = grad;
      ctx.fillRect(prim.x - w / 2, top, w, h);
      ctx.fillStyle = hexToRgba(color, 0.7 * alpha);
      roundedRectPath(ctx, prim.x, top, w * 1.08, Math.max(2.5, w * 0.24), 2);
      ctx.fill();
      ctx.fillStyle = hexToRgba('#ffffff', clamp(0.35 + intensity * 0.3, 0, 0.9));
      roundedRectPath(ctx, prim.x, top, w * 0.62, Math.max(1.5, w * 0.12), 1.5);
      ctx.fill();
      if (prim.label) {
        ctx.font = '600 8px ui-monospace, monospace';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'bottom';
        ctx.fillStyle = hexToRgba('#e6f8ff', 0.72);
        ctx.fillText(prim.label, prim.x, top - 4);
      }
      break;
    }
    case 'grid': {
      const lines = Array.isArray(prim.lines) ? prim.lines : [];
      ctx.globalAlpha = alpha;
      ctx.strokeStyle = hexToRgba(color, 0.28 + intensity * 0.25);
      ctx.lineWidth = 1;
      for (const line of lines) {
        if (!Array.isArray(line) || line.length < 2) continue;
        ctx.beginPath();
        ctx.moveTo(line[0].x, line[0].y);
        for (let i = 1; i < line.length; i++) ctx.lineTo(line[i].x, line[i].y);
        ctx.stroke();
      }
      break;
    }
    case 'packet': {
      drawGlowDot(ctx, prim.x, prim.y, Math.max(1.2, prim.radius * 0.4), color, 0.9 * alpha, glow);
      break;
    }
    case 'mote': {
      ctx.globalAlpha = alpha;
      drawGlowDot(ctx, prim.x, prim.y, Math.max(0.8, prim.radius * 0.35), color, 0.9 * alpha, glow);
      break;
    }
    case 'note': {
      const w = Math.max(18, prim.width);
      const h = Math.max(12, prim.height);
      ctx.globalAlpha = alpha;
      ctx.translate(prim.x, prim.y);
      ctx.rotate(prim.rotation || 0);
      ctx.fillStyle = hexToRgba(color, 0.16 + intensity * 0.16);
      roundedRectPath(ctx, 0, 0, w, h, 5);
      ctx.fill();
      ctx.strokeStyle = hexToRgba(color, 0.55);
      ctx.lineWidth = 1.1;
      ctx.stroke();
      if (prim.label) {
        ctx.font = '700 8px ui-monospace, monospace';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        ctx.fillStyle = hexToRgba('#ffffff', 0.78);
        ctx.fillText(prim.label, 0, 0);
      }
      break;
    }
    case 'globe': {
      const sphereRadius = Math.max(8, prim.radius);
      const grad = ctx.createRadialGradient(
        prim.x - sphereRadius * 0.28,
        prim.y - sphereRadius * 0.3,
        sphereRadius * 0.1,
        prim.x,
        prim.y,
        sphereRadius * 1.05,
      );
      grad.addColorStop(0, hexToRgba('#bae6fd', 0.3 * alpha + 0.08));
      grad.addColorStop(0.45, hexToRgba(color, 0.22 * alpha));
      grad.addColorStop(0.86, hexToRgba(color, 0.08 * alpha));
      grad.addColorStop(1, hexToRgba(color, 0));
      ctx.globalAlpha = 1;
      ctx.fillStyle = grad;
      ctx.beginPath();
      ctx.arc(prim.x, prim.y, sphereRadius * 1.05, 0, TAU);
      ctx.fill();
      ctx.strokeStyle = hexToRgba(prim.rimColor || color, 0.45 * alpha);
      ctx.lineWidth = 1.6 + glow * 0.35;
      ctx.beginPath();
      ctx.arc(prim.x, prim.y, sphereRadius, 0, TAU);
      ctx.stroke();
      const lines = Array.isArray(prim.lines) ? prim.lines : [];
      ctx.strokeStyle = hexToRgba(color, 0.3 + intensity * 0.3);
      ctx.lineWidth = 0.9;
      for (const line of lines) {
        if (!Array.isArray(line) || line.length < 2) continue;
        ctx.beginPath();
        ctx.moveTo(line[0].x, line[0].y);
        for (let i = 1; i < line.length; i++) ctx.lineTo(line[i].x, line[i].y);
        ctx.stroke();
      }
      const land = Array.isArray(prim.land) ? prim.land : [];
      ctx.fillStyle = hexToRgba(prim.rimColor || '#7dd3fc', 0.55 + intensity * 0.2);
      for (const dot of land) {
        ctx.beginPath();
        ctx.arc(dot.x, dot.y, Math.max(1, dot.r || 1.2), 0, TAU);
        ctx.fill();
      }
      break;
    }
    case 'beacon': {
      const beaconRadius = Math.max(2, prim.radius);
      const beam = Math.max(beaconRadius * 2.2, beaconRadius * (3.4 + (prim.beamHeight || 0.5) * 5));
      const topY = prim.y - beam;
      const grad = ctx.createLinearGradient(prim.x, prim.y, prim.x, topY);
      grad.addColorStop(0, hexToRgba(color, 0.75 * alpha));
      grad.addColorStop(0.55, hexToRgba(color, 0.28 * alpha));
      grad.addColorStop(1, hexToRgba(color, 0));
      ctx.fillStyle = grad;
      ctx.beginPath();
      ctx.moveTo(prim.x - beaconRadius * 0.55, prim.y);
      ctx.lineTo(prim.x - beaconRadius * 0.18, topY);
      ctx.lineTo(prim.x + beaconRadius * 0.18, topY);
      ctx.lineTo(prim.x + beaconRadius * 0.55, prim.y);
      ctx.closePath();
      ctx.fill();
      drawGlowDot(ctx, prim.x, prim.y, beaconRadius, color, 0.95 * alpha, glow);
      if (prim.label) {
        ctx.font = '700 8px ui-monospace, monospace';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'bottom';
        ctx.fillStyle = hexToRgba(prim.active ? '#ffffff' : color, prim.active ? 0.92 : 0.66);
        ctx.fillText(prim.label, prim.x, topY - 3);
      }
      break;
    }
    case 'arc': {
      const points = Array.isArray(prim.points) ? prim.points : [];
      if (points.length < 2) break;
      ctx.globalAlpha = alpha;
      ctx.strokeStyle = hexToRgba(color, 0.22 * intensity);
      ctx.lineWidth = (prim.thickness || 2) * 3;
      ctx.beginPath();
      ctx.moveTo(points[0].x, points[0].y);
      for (let i = 1; i < points.length; i++) ctx.lineTo(points[i].x, points[i].y);
      ctx.stroke();
      ctx.setLineDash([5, 5]);
      ctx.strokeStyle = hexToRgba(color, 0.55 + intensity * 0.3);
      ctx.lineWidth = prim.thickness || 2;
      ctx.stroke();
      ctx.setLineDash([]);
      break;
    }
    case 'aurora': {
      const points = Array.isArray(prim.points) ? prim.points : [];
      if (points.length < 2) break;
      ctx.globalAlpha = alpha;
      ctx.strokeStyle = hexToRgba(color, 0.2 + intensity * 0.28);
      ctx.lineWidth = (prim.thickness || 2) * 3.6;
      ctx.beginPath();
      ctx.moveTo(points[0].x, points[0].y);
      for (let i = 1; i < points.length; i++) ctx.lineTo(points[i].x, points[i].y);
      ctx.stroke();
      ctx.strokeStyle = hexToRgba('#e0fff8', 0.28 + intensity * 0.25);
      ctx.lineWidth = Math.max(1, (prim.thickness || 2) * 0.7);
      ctx.stroke();
      break;
    }
    case 'bay': {
      const w = Math.max(12, prim.width);
      const h = Math.max(16, prim.height);
      ctx.globalAlpha = alpha;
      ctx.translate(prim.x, prim.y);
      roundedRectPath(ctx, 0, 0, w, h, Math.min(w, h) * 0.07);
      ctx.fillStyle = hexToRgba(color, 0.07 + intensity * 0.09);
      ctx.fill();
      ctx.lineWidth = prim.active ? 1.8 + glow * 0.35 : 1.2;
      ctx.strokeStyle = hexToRgba(color, 0.4 + intensity * 0.45);
      ctx.stroke();
      const headH = Math.max(8, h * 0.11);
      roundedRectPath(ctx, 0, -h / 2 + headH * 0.75, w * 0.86, headH, 3);
      ctx.fillStyle = hexToRgba(color, 0.22 + intensity * 0.22);
      ctx.fill();
      if (prim.label) {
        ctx.font = '700 8px ui-monospace, monospace';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        ctx.fillStyle = hexToRgba('#ffffff', 0.86);
        ctx.fillText(prim.label, 0, -h / 2 + headH * 0.78);
      }
      const knobs = Array.isArray(prim.knobs) ? prim.knobs : [];
      const knobY = -h * 0.16;
      knobs.forEach((value, k) => {
        const kx = (k - (knobs.length - 1) / 2) * w * 0.28;
        const kr = Math.max(3, w * 0.085);
        ctx.strokeStyle = hexToRgba(color, 0.55 + intensity * 0.2);
        ctx.lineWidth = 1.3;
        ctx.beginPath();
        ctx.arc(kx, knobY, kr, 0, TAU);
        ctx.stroke();
        const ang = -Math.PI * 0.75 + clamp(value, 0, 1) * Math.PI * 1.5;
        ctx.beginPath();
        ctx.moveTo(kx, knobY);
        ctx.lineTo(kx + Math.cos(ang) * kr * 0.8, knobY + Math.sin(ang) * kr * 0.8);
        ctx.stroke();
      });
      const meterX = w * 0.34;
      const meterTop = h * 0.06;
      const meterH = h * 0.32;
      ctx.fillStyle = hexToRgba(color, 0.16);
      roundedRectPath(ctx, meterX, meterTop + meterH / 2, Math.max(3, w * 0.08), meterH, 2);
      ctx.fill();
      const level = clamp(prim.level ?? 0.5, 0, 1);
      ctx.fillStyle = hexToRgba(color, 0.75);
      roundedRectPath(ctx, meterX, meterTop + meterH - (meterH * level) / 2, Math.max(3, w * 0.08), Math.max(1.5, meterH * level), 2);
      ctx.fill();
      for (let i = 0; i < 4; i++) {
        const on = level > (i + 0.5) / 4;
        ctx.fillStyle = hexToRgba(on ? '#ffffff' : color, on ? 0.72 : 0.2);
        ctx.beginPath();
        ctx.arc((i - 1.5) * w * 0.15, h * 0.32, Math.max(1.5, w * 0.035), 0, TAU);
        ctx.fill();
      }
      break;
    }
    case 'cable': {
      const points = Array.isArray(prim.points) ? prim.points : [];
      if (points.length < 2) break;
      ctx.globalAlpha = alpha;
      ctx.strokeStyle = hexToRgba(color, 0.18 * intensity);
      ctx.lineWidth = (prim.thickness || 3) * 3.2;
      ctx.beginPath();
      ctx.moveTo(points[0].x, points[0].y);
      for (let i = 1; i < points.length; i++) ctx.lineTo(points[i].x, points[i].y);
      ctx.stroke();
      ctx.strokeStyle = hexToRgba(color, 0.62 + intensity * 0.24);
      ctx.lineWidth = prim.thickness || 3;
      ctx.stroke();
      ctx.strokeStyle = hexToRgba('#ffffff', 0.34);
      ctx.lineWidth = Math.max(1, (prim.thickness || 3) * 0.3);
      ctx.stroke();
      for (const end of [points[0], points[points.length - 1]]) {
        drawGlowDot(ctx, end.x, end.y, 2.8, '#ffffff', 0.8 * alpha, 1.4);
      }
      break;
    }
    case 'bar': {
      const w = Math.max(4, prim.width);
      const h = Math.max(4, prim.height);
      const top = prim.y - h / 2;
      const bottom = prim.y + h / 2;
      const grad = ctx.createLinearGradient(prim.x, bottom, prim.x, top);
      grad.addColorStop(0, hexToRgba(color, 0.16 * alpha));
      grad.addColorStop(0.55, hexToRgba(color, 0.55 * alpha));
      grad.addColorStop(1, hexToRgba(color, 0.95 * alpha));
      ctx.fillStyle = grad;
      roundedRectPath(ctx, prim.x, prim.y, w, h, Math.min(w, h) * 0.28);
      ctx.fill();
      ctx.fillStyle = hexToRgba('#ffffff', 0.75);
      roundedRectPath(ctx, prim.x, top + Math.max(1.5, w * 0.16), w * 0.72, Math.max(1.5, w * 0.18), 1.5);
      ctx.fill();
      break;
    }
    case 'voxel': {
      const faces = Array.isArray(prim.faces) ? prim.faces : [];
      ctx.globalAlpha = alpha;
      for (const face of faces) {
        const points = face && Array.isArray(face.points) ? face.points : [];
        if (points.length < 3) continue;
        const shade = clamp(face.shade ?? 0.6, 0.15, 1.2);
        ctx.beginPath();
        ctx.moveTo(points[0].x, points[0].y);
        for (let i = 1; i < points.length; i++) ctx.lineTo(points[i].x, points[i].y);
        ctx.closePath();
        ctx.fillStyle = hexToRgba(color, clamp((0.08 + intensity * 0.22) * shade, 0, 0.75));
        ctx.fill();
        ctx.strokeStyle = hexToRgba(face.top ? '#ffffff' : color, clamp((prim.selected ? 0.72 : 0.38) * shade + intensity * 0.16, 0, 0.95));
        ctx.lineWidth = face.top ? 1.2 : 0.8;
        ctx.stroke();
      }
      if (prim.selected) {
        drawGlowDot(ctx, prim.x, prim.y - Math.max(2, prim.height * 0.18), 2.6, color, 0.75, 1.6);
      }
      break;
    }
    case 'swatch': {
      const w = Math.max(8, prim.width);
      const h = Math.max(8, prim.height);
      ctx.globalAlpha = alpha;
      ctx.translate(prim.x, prim.y);
      roundedRectPath(ctx, 0, 0, w, h, Math.min(w, h) * 0.26);
      ctx.fillStyle = hexToRgba(color, 0.22 + intensity * 0.38);
      ctx.fill();
      ctx.lineWidth = prim.selected ? 2 : 1.1;
      ctx.strokeStyle = hexToRgba(prim.selected ? '#ffffff' : color, 0.55 + intensity * 0.35);
      ctx.stroke();
      if (prim.selected) {
        ctx.strokeStyle = hexToRgba(color, 0.65);
        ctx.lineWidth = 1;
        roundedRectPath(ctx, 0, 0, w * 1.35, h * 1.35, Math.min(w, h) * 0.36);
        ctx.stroke();
      }
      drawGlowDot(ctx, 0, 0, w * 0.28, color, 0.85, 1.2);
      if (prim.label) {
        ctx.font = '600 7px ui-monospace, monospace';
        ctx.textAlign = 'left';
        ctx.textBaseline = 'middle';
        ctx.fillStyle = hexToRgba('#ffffff', 0.58);
        ctx.fillText(prim.label, w * 0.75, 0);
      }
      break;
    }
    case 'mirror': {
      const corners = Array.isArray(prim.corners) ? prim.corners : [];
      if (corners.length < 4) break;
      ctx.globalAlpha = alpha;
      ctx.fillStyle = hexToRgba(color, 0.05 + intensity * 0.05);
      ctx.beginPath();
      ctx.moveTo(corners[0].x, corners[0].y);
      for (let i = 1; i < corners.length; i++) ctx.lineTo(corners[i].x, corners[i].y);
      ctx.closePath();
      ctx.fill();
      ctx.strokeStyle = hexToRgba(color, 0.45 + intensity * 0.3);
      ctx.lineWidth = 1.5;
      ctx.setLineDash([6, 5]);
      ctx.stroke();
      ctx.setLineDash([]);
      ctx.beginPath();
      ctx.moveTo(corners[0].x, corners[0].y);
      ctx.lineTo(corners[3].x, corners[3].y);
      ctx.stroke();
      if (prim.label) {
        ctx.font = '700 8px ui-monospace, monospace';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'bottom';
        ctx.fillStyle = hexToRgba('#ffffff', 0.72);
        ctx.fillText(prim.label, (corners[0].x + corners[1].x) / 2, Math.min(corners[0].y, corners[3].y) - 4);
      }
      break;
    }
    case 'turntable': {
      const points = Array.isArray(prim.points) ? prim.points : [];
      if (points.length < 3) break;
      ctx.globalAlpha = alpha;
      ctx.beginPath();
      ctx.moveTo(points[0].x, points[0].y);
      for (let i = 1; i < points.length; i++) ctx.lineTo(points[i].x, points[i].y);
      ctx.closePath();
      ctx.fillStyle = hexToRgba(color, 0.04 + intensity * 0.04);
      ctx.fill();
      ctx.strokeStyle = hexToRgba(color, 0.45 + intensity * 0.35);
      ctx.lineWidth = 1.4;
      ctx.stroke();
      const inner = Array.isArray(prim.innerRing) ? prim.innerRing : [];
      if (inner.length >= 3) {
        ctx.strokeStyle = hexToRgba(color, 0.24);
        ctx.lineWidth = 0.9;
        ctx.beginPath();
        ctx.moveTo(inner[0].x, inner[0].y);
        for (let i = 1; i < inner.length; i++) ctx.lineTo(inner[i].x, inner[i].y);
        ctx.closePath();
        ctx.stroke();
      }
      const ticks = Array.isArray(prim.ticks) ? prim.ticks : [];
      ctx.strokeStyle = hexToRgba(color, 0.42 + intensity * 0.2);
      ctx.lineWidth = 1;
      for (const tick of ticks) {
        if (!tick || !tick.a || !tick.b) continue;
        ctx.beginPath();
        ctx.moveTo(tick.a.x, tick.a.y);
        ctx.lineTo(tick.b.x, tick.b.y);
        ctx.stroke();
      }
      break;
    }
    case 'gizmo': {
      const origin = prim.originScreen;
      const axes = Array.isArray(prim.axes) ? prim.axes : [];
      if (!origin) break;
      ctx.globalAlpha = alpha;
      for (const axis of axes) {
        if (!axis || !axis.end) continue;
        ctx.strokeStyle = hexToRgba(axis.color || color, 0.75 + intensity * 0.15);
        ctx.lineWidth = 1.8;
        ctx.beginPath();
        ctx.moveTo(axis.origin?.x ?? origin.x, axis.origin?.y ?? origin.y);
        ctx.lineTo(axis.end.x, axis.end.y);
        ctx.stroke();
        ctx.fillStyle = hexToRgba(axis.color || color, 0.92);
        ctx.beginPath();
        ctx.arc(axis.end.x, axis.end.y, 2.2, 0, TAU);
        ctx.fill();
        if (axis.label) {
          ctx.font = '700 8px ui-monospace, monospace';
          ctx.textAlign = 'center';
          ctx.textBaseline = 'middle';
          ctx.fillStyle = hexToRgba(axis.color || '#ffffff', 0.88);
          ctx.fillText(axis.label, axis.end.x + (axis.dx || 0), axis.end.y + (axis.dy || 0));
        }
      }
      break;
    }
    default: {
      drawGlowDot(ctx, prim.x, prim.y, Math.max(1.5, prim.radius * 0.45 || 2), color, 0.85 * alpha, glow);
      break;
    }
  }
  ctx.restore();
}

/* ── 8. Mountable interactive controller ──────────────────────────────────── */

const mountByTarget = new WeakMap();

function createListenStore() {
  const entries = [];
  return {
    on(target, type, handler, options) {
      if (!target || typeof target.addEventListener !== 'function') return;
      target.addEventListener(type, handler, options);
      entries.push({ target, type, handler, options });
    },
    dispose() {
      for (const entry of entries.splice(0)) {
        try {
          entry.target.removeEventListener(entry.type, entry.handler, entry.options);
        } catch {
          /* ignore stale listener teardown */
        }
      }
    },
  };
}

function describeProbeError(result) {
  if (!result) return 'unknown-error';
  const error = result.error || 'unknown-error';
  if (error.startsWith('http-')) return `HTTP ${error.slice(5)}`;
  if (error === 'wasm-invalid') return 'WebAssembly.validate rejected the binary';
  if (error === 'fetch-unavailable') return 'fetch unavailable in this environment';
  return error;
}

/**
 * Mount the Interactive Blood XR 12-World Live WASM Arcade Launcher & 3D
 * Preview Stage into a container element (or selector string). Returns a
 * controller `{ selectWorld, setCategory, setSearch, probeWasm, getState,
 * render, destroy, ... }` or null when the container cannot be resolved.
 */
export function mountBloodXrArcade(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    target = document.querySelector(containerEl);
  }
  if (!target || typeof target !== 'object' || typeof target.appendChild !== 'function') return null;

  const opts = options && typeof options === 'object' ? options : {};
  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const previous = mountByTarget.get(target);
  if (previous && typeof previous.destroy === 'function') {
    try {
      previous.destroy();
    } catch {
      /* ignore stale instance teardown */
    }
  }

  const win = opts.window || doc.defaultView || (typeof window !== 'undefined' ? window : null);
  ensureBloodXrArcadeStyles(doc, target);

  /* ── rAF / clock / reduced motion ─────────────────────────────────────── */

  const raf = typeof opts.requestAnimationFrame === 'function'
    ? (cb) => opts.requestAnimationFrame(cb)
    : win && typeof win.requestAnimationFrame === 'function'
      ? (cb) => win.requestAnimationFrame(cb)
      : typeof globalThis !== 'undefined' && typeof globalThis.requestAnimationFrame === 'function'
        ? (cb) => globalThis.requestAnimationFrame(cb)
        : null;
  const caf = typeof opts.cancelAnimationFrame === 'function'
    ? (id) => opts.cancelAnimationFrame(id)
    : win && typeof win.cancelAnimationFrame === 'function'
      ? (id) => win.cancelAnimationFrame(id)
      : typeof globalThis !== 'undefined' && typeof globalThis.cancelAnimationFrame === 'function'
        ? (id) => globalThis.cancelAnimationFrame(id)
        : null;

  function prefersReducedMotion() {
    try {
      const mq = win && typeof win.matchMedia === 'function'
        ? win.matchMedia('(prefers-reduced-motion: reduce)')
        : null;
      return Boolean(mq && mq.matches);
    } catch {
      return false;
    }
  }

  /* ── State ────────────────────────────────────────────────────────────── */

  const initialWorld = resolveArcadeWorld(opts.world ?? opts.worldId) || BLOODXR_ARCADE_WORLDS[0];
  const initialCategory = normalizeArcadeCategory(opts.category) || 'all';
  const initialSearch = typeof opts.search === 'string' ? opts.search : '';
  const reducedMotion = prefersReducedMotion();

  const state = {
    worldId: initialWorld.id,
    category: initialCategory,
    search: initialSearch,
    time: finiteNumber(opts.time, 0),
    frames: 0,
    running: false,
    paused: Boolean(opts.paused),
    dragging: false,
    pointer: { x: 0.5, y: 0.5 },
    dragLast: null,
    dragMoved: 0,
    impulse: 0,
    interactionCount: 0,
    launches: 0,
    lastLaunch: null,
    probeState: null,
    lastFrame: null,
    reducedMotion,
  };

  const probes = new Map();
  const probeStates = new Map();
  const probeVersions = new Map();
  let probeVersionSeq = 0;
  let destroyed = false;
  let rafId = null;
  let timerId = null;
  let lastTs = null;
  let resizeObserver = null;
  let viewportObserver = null;
  let inViewport = !win?.IntersectionObserver;
  let wantsPlayback = false;
  let launchStatus = null;
  let cssWidth = 0;
  let cssHeight = 0;
  let dpr = 1;
  let ctx = null;
  const listeners = createListenStore();

  /* ── Element factory (no innerHTML; works with minimal shims) ─────────── */

  const makeEl = (tag, className, attrs, text) => {
    const el = doc.createElement(tag);
    if (className) el.className = className;
    if (attrs) {
      for (const [key, value] of Object.entries(attrs)) {
        if (value === undefined || value === null || value === false) continue;
        if (typeof el.setAttribute === 'function') el.setAttribute(key, value === true ? '' : String(value));
      }
    }
    if (text !== undefined) el.textContent = String(text);
    return el;
  };

  const setStyleVar = (el, name, value) => {
    if (el && el.style && typeof el.style.setProperty === 'function') el.style.setProperty(name, value);
  };

  const setHidden = (el, hidden) => {
    if (!el) return;
    if (el.classList) el.classList.toggle('is-hidden', hidden);
    if (hidden) {
      if (typeof el.setAttribute === 'function') el.setAttribute('hidden', '');
    } else if (typeof el.removeAttribute === 'function') {
      el.removeAttribute('hidden');
    }
  };

  /* ── DOM construction ─────────────────────────────────────────────────── */

  const rootEl = makeEl('section', 'bxr-arcade', {
    'data-bxr-root': '',
    'data-world': state.worldId,
    'data-category': state.category,
    'data-hz': String(initialWorld.targetHz),
    'data-preset': initialWorld.previewPreset,
    'aria-label': 'Interactive Blood XR 12-world live WASM arcade launcher and 3D preview stage',
  });
  rootEl.style && setStyleVar(rootEl, '--bxr-accent', initialWorld.accent);
  rootEl.style && setStyleVar(rootEl, '--bxr-accent-2', initialWorld.accent2);
  rootEl.style && setStyleVar(rootEl, '--bxr-accent-soft', hexToRgba(initialWorld.accent, 0.16));

  const headEl = makeEl('header', 'bxr-head');
  const headCopy = makeEl('div', 'bxr-head-copy');
  headCopy.appendChild(makeEl('span', 'bxr-kicker', null, 'WAVE 7 · BLOOD 0.0.25 · LIVE WASM ARCADE'));
  const titleEl = makeEl('h3', 'bxr-title');
  if (typeof doc.createTextNode === 'function') {
    titleEl.appendChild(doc.createTextNode('Interactive Blood XR Arcade'));
  } else {
    titleEl.textContent = 'Interactive Blood XR Arcade';
  }
  titleEl.appendChild(makeEl('em', null, null, ' · 12-World Preview Stage'));
  headCopy.appendChild(titleEl);
  headCopy.appendChild(makeEl(
    'p',
    'bxr-sub',
    null,
    'Twelve compiled Blood 0.0.25 WASM worlds in one obsidian-glass launcher. Drag the live additive-optics stage to orbit, click to pulse a target, then boot and validate the real ./xr/<world>.wasm binary before launching in the Simulator.',
  ));
  const headMeta = makeEl('div', 'bxr-head-meta');
  headMeta.appendChild(makeEl('span', 'bxr-chip bxr-chip-live', null, `${BLOODXR_ARCADE_WORLDS.length} WORLDS LIVE`));
  headMeta.appendChild(makeEl('span', 'bxr-chip', null, 'BLOOD 0.0.25 · BXR.ABI V1'));
  headEl.appendChild(headCopy);
  headEl.appendChild(headMeta);

  const toolbarEl = makeEl('div', 'bxr-toolbar');
  const catsEl = makeEl('div', 'bxr-cats', { role: 'group', 'aria-label': 'Filter Blood XR worlds by category' });
  const categoryPills = new Map();
  for (const category of ARCADE_CATEGORIES) {
    const count = category.id === 'all'
      ? BLOODXR_ARCADE_WORLDS.length
      : BLOODXR_ARCADE_WORLDS.filter((world) => world.filterGroup === category.id).length;
    const pill = makeEl('button', 'bxr-pill', {
      type: 'button',
      'data-bxr-category': category.id,
      'aria-pressed': String(category.id === state.category),
    });
    pill.appendChild(makeEl('span', 'bxr-pill-label', null, category.label));
    pill.appendChild(makeEl('span', 'bxr-pill-count', null, String(count)));
    if (category.id === state.category && pill.classList) pill.classList.add('is-active');
    catsEl.appendChild(pill);
    categoryPills.set(category.id, pill);
  }
  const searchWrap = makeEl('label', 'bxr-search');
  searchWrap.appendChild(makeEl('span', 'bxr-sr-only', null, 'Search Blood XR worlds, gestures, categories and presets'));
  const searchInput = makeEl('input', 'bxr-search-input', {
    type: 'search',
    placeholder: 'Search worlds, gestures, presets…',
    'data-bxr-search': '',
    'aria-label': 'Search Blood XR worlds, gestures, categories and presets',
    autocomplete: 'off',
    spellcheck: 'false',
  });
  searchInput.value = state.search;
  searchWrap.appendChild(searchInput);
  toolbarEl.appendChild(catsEl);
  toolbarEl.appendChild(searchWrap);

  const layoutEl = makeEl('div', 'bxr-layout');
  const galleryEl = makeEl('aside', 'bxr-gallery', { 'aria-label': 'Blood XR world gallery' });
  const galleryHead = makeEl('div', 'bxr-gallery-head');
  galleryHead.appendChild(makeEl('h4', 'bxr-gallery-title', null, 'World Gallery'));
  const galleryCountEl = makeEl('span', 'bxr-gallery-count', { 'data-bxr-count': '' }, `${BLOODXR_ARCADE_WORLDS.length} of ${BLOODXR_ARCADE_WORLDS.length} worlds`);
  galleryHead.appendChild(galleryCountEl);
  galleryEl.appendChild(galleryHead);
  const galleryGrid = makeEl('div', 'bxr-gallery-grid', { 'data-bxr-gallery': '' });

  const worldCards = new Map();
  for (const world of BLOODXR_ARCADE_WORLDS) {
    const card = makeEl('button', 'bxr-world-card', {
      type: 'button',
      'data-bxr-world-id': world.id,
      'data-bxr-hz': String(world.targetHz),
      'aria-pressed': String(world.id === state.worldId),
      'aria-label': `Select ${world.title} — ${world.category}, ${world.targetHz} Hz. ${world.gesture}`,
    });
    setStyleVar(card, '--bxr-card-accent', world.accent);
    card.appendChild(makeEl('span', 'bxr-card-accent', { 'aria-hidden': 'true' }));
    const top = makeEl('span', 'bxr-card-top');
    top.appendChild(makeEl('span', 'bxr-card-glyph', { 'aria-hidden': 'true' }, world.glyph));
    top.appendChild(makeEl('span', 'bxr-card-hz', null, `${world.targetHz} Hz`));
    card.appendChild(top);
    card.appendChild(makeEl('span', 'bxr-card-title', null, world.title));
    card.appendChild(makeEl('span', 'bxr-card-cat', null, `${world.category} · ${world.filterGroup}`));
    card.appendChild(makeEl('span', 'bxr-card-gesture', null, world.gesture));
    card.appendChild(makeEl('span', 'bxr-card-preview', null, world.previewPreset));
    if (world.id === state.worldId && card.classList) card.classList.add('is-active');
    galleryGrid.appendChild(card);
    worldCards.set(world.id, { button: card });
  }
  galleryEl.appendChild(galleryGrid);
  const emptyEl = makeEl('p', 'bxr-empty', { 'data-bxr-empty': '', role: 'status' }, 'No Blood XR worlds match your search.');
  setHidden(emptyEl, true);
  galleryEl.appendChild(emptyEl);

  const stageEl = makeEl('section', 'bxr-stage', { 'aria-label': 'Live Blood XR 3D preview stage' });
  const stageHead = makeEl('div', 'bxr-stage-head');
  const stageTitles = makeEl('div', 'bxr-stage-titles');
  const stageTitleEl = makeEl('h4', 'bxr-stage-title', { 'data-bxr-world-title': '' }, initialWorld.title);
  const stageMetaEl = makeEl('p', 'bxr-stage-meta', { 'data-bxr-world-meta': '' }, `${initialWorld.category} · ${initialWorld.glyph} · ${initialWorld.tagline}`);
  stageTitles.appendChild(stageTitleEl);
  stageTitles.appendChild(stageMetaEl);
  const stageTools = makeEl('div', 'bxr-stage-tools');
  const pauseButton = makeEl('button', 'bxr-pause', {
    type: 'button',
    'data-bxr-action': 'toggle-pause',
    'aria-pressed': String(state.paused),
  }, state.paused ? 'Resume' : 'Pause');
  stageTools.appendChild(pauseButton);
  stageHead.appendChild(stageTitles);
  stageHead.appendChild(stageTools);

  const canvasWrap = makeEl('div', 'bxr-canvas-wrap');
  const canvas = makeEl('canvas', 'bxr-canvas', {
    tabindex: '0',
    role: 'img',
    'data-bxr-canvas': '',
    'aria-label': `Live ${initialWorld.title} 3D preview stage. Drag or use arrow keys to orbit, click or press Enter to interact.`,
  });
  ctx = typeof canvas.getContext === 'function' ? canvas.getContext('2d') : null;
  canvasWrap.appendChild(canvas);

  const hudEl = makeEl('div', 'bxr-hud', { 'aria-hidden': 'true' });
  const hudTop = makeEl('div', 'bxr-hud-top');
  const hudWorld = makeEl('div', 'bxr-hud-world');
  hudWorld.appendChild(makeEl('span', 'bxr-hud-kicker', null, 'LIVE 3D PREVIEW · ADDITIVE OPTICS'));
  const hudTitleEl = makeEl('span', 'bxr-hud-title', { 'data-bxr-hud-title': '' }, `${initialWorld.glyph} · ${initialWorld.title.toUpperCase()}`);
  hudWorld.appendChild(hudTitleEl);
  const hudReadoutEl = makeEl('span', 'bxr-hud-readout', { 'data-bxr-readout': '' }, 'T+0.0s · 0 frames');
  hudTop.appendChild(hudWorld);
  hudTop.appendChild(hudReadoutEl);
  const hudBottom = makeEl('div', 'bxr-hud-bottom');
  hudBottom.appendChild(makeEl('span', 'bxr-hud-hint', null, 'DRAG TO ORBIT · CLICK TO PULSE TARGETS'));
  const hudInteractionsEl = makeEl('span', 'bxr-hud-interactions', { 'data-bxr-interactions': '' }, 'interactions 0');
  hudBottom.appendChild(hudInteractionsEl);
  hudEl.appendChild(hudTop);
  hudEl.appendChild(hudBottom);
  canvasWrap.appendChild(hudEl);

  const gestureEl = makeEl('div', 'bxr-gesture');
  gestureEl.appendChild(makeEl('span', 'bxr-gesture-label', null, 'HAND GESTURE'));
  const gestureTextEl = makeEl('span', 'bxr-gesture-text', { 'data-bxr-gesture': '' }, initialWorld.gesture);
  gestureEl.appendChild(gestureTextEl);
  const dimmingEl = makeEl('span', 'bxr-dimming', { 'data-bxr-dimming': '' }, `Dim ${initialWorld.dimming} · ${initialWorld.dimmingLabel}`);
  gestureEl.appendChild(dimmingEl);

  const telemetryEl = makeEl('div', 'bxr-telemetry', { 'aria-label': 'Blood XR WASM specification telemetry' });
  const badgeHz = makeEl('span', 'bxr-badge bxr-badge-hz', { 'data-bxr-badge': 'hz' }, `${initialWorld.targetHz} Hz`);
  const badgeAllocs = makeEl('span', 'bxr-badge', { 'data-bxr-badge': 'allocs' }, `${initialWorld.allocs} allocs`);
  const badgeAbi = makeEl('span', 'bxr-badge', { 'data-bxr-badge': 'abi' }, initialWorld.abi);
  const badgeCompiler = makeEl('span', 'bxr-badge', { 'data-bxr-badge': 'compiler' }, initialWorld.compiler);
  const badgeDimming = makeEl('span', 'bxr-badge', { 'data-bxr-badge': 'dimming' }, `dim ${initialWorld.dimming}`);
  const badgePreset = makeEl('span', 'bxr-badge bxr-badge-preset', { 'data-bxr-badge': 'preset' }, initialWorld.previewPreset);
  telemetryEl.appendChild(badgeHz);
  telemetryEl.appendChild(badgeAllocs);
  telemetryEl.appendChild(badgeAbi);
  telemetryEl.appendChild(badgeCompiler);
  telemetryEl.appendChild(badgeDimming);
  telemetryEl.appendChild(badgePreset);

  const wasmEl = makeEl('div', 'bxr-wasm', { 'data-bxr-wasm': '' });
  const wasmRow = makeEl('div', 'bxr-wasm-row');
  const wasmPathWrap = makeEl('div', 'bxr-wasm-path-wrap');
  wasmPathWrap.appendChild(makeEl('span', 'bxr-wasm-label', null, 'NATIVE WASM BINARY'));
  const wasmPathEl = makeEl('code', 'bxr-wasm-path', { 'data-bxr-wasm-path': '' }, initialWorld.wasmPath);
  wasmPathWrap.appendChild(wasmPathEl);
  wasmRow.appendChild(wasmPathWrap);
  const wasmStateRow = makeEl('div', 'bxr-wasm-state');
  const wasmDotEl = makeEl('span', 'bxr-dot', { 'data-bxr-wasm-dot': '', 'aria-hidden': 'true' });
  const wasmStatusEl = makeEl('span', 'bxr-wasm-status', {
    'data-bxr-wasm-status': '',
    role: 'status',
    'aria-live': 'polite',
    'data-state': 'idle',
  }, `Native WASM idle — boot to probe ${initialWorld.wasmPath}`);
  wasmStateRow.appendChild(wasmDotEl);
  wasmStateRow.appendChild(wasmStatusEl);
  wasmRow.appendChild(wasmStateRow);
  wasmEl.appendChild(wasmRow);

  const actionsEl = makeEl('div', 'bxr-actions');
  const launchButton = makeEl('button', 'bxr-btn bxr-btn-primary', {
    type: 'button',
    'data-bxr-action': 'launch',
  }, 'Launch in Simulator');
  const probeQuickButton = makeEl('button', 'bxr-btn', {
    type: 'button',
    'data-bxr-action': 'probe-quick',
    'aria-label': 'Probe Native WASM header for the selected world',
  }, 'Probe Native WASM');
  const probeButton = makeEl('button', 'bxr-btn bxr-btn-probe', {
    type: 'button',
    'data-bxr-action': 'probe',
    'aria-busy': 'false',
    'aria-label': 'Probe Native WASM — Boot Native Blood XR WASM binary',
  }, 'Boot Native Blood XR WASM');
  actionsEl.appendChild(launchButton);
  actionsEl.appendChild(probeQuickButton);
  actionsEl.appendChild(probeButton);
  wasmEl.appendChild(actionsEl);
  const launchStatusEl = makeEl('span', 'bxr-launch-status', { 'data-bxr-launch-status': '' }, `Simulator idle — launch ${initialWorld.title} at ${initialWorld.targetHz} Hz`);
  wasmEl.appendChild(launchStatusEl);
  wasmEl.appendChild(makeEl('span', 'bxr-wasm-note', null, 'Probe Native WASM fetches the real binary, verifies the \\0asm v1 header and validates it with WebAssembly.validate before launch.'));

  stageEl.appendChild(stageHead);
  stageEl.appendChild(canvasWrap);
  stageEl.appendChild(gestureEl);
  stageEl.appendChild(telemetryEl);
  stageEl.appendChild(wasmEl);

  layoutEl.appendChild(galleryEl);
  layoutEl.appendChild(stageEl);
  rootEl.appendChild(headEl);
  rootEl.appendChild(toolbarEl);
  rootEl.appendChild(layoutEl);
  target.appendChild(rootEl);

  const elements = {
    root: rootEl,
    stage: stageEl,
    canvas,
    canvasWrap,
    categoryPills,
    worldCards,
    searchInput,
    galleryGrid,
    galleryCount: galleryCountEl,
    emptyState: emptyEl,
    stageTitle: stageTitleEl,
    stageMeta: stageMetaEl,
    pauseButton,
    hudTitle: hudTitleEl,
    hudReadout: hudReadoutEl,
    hudInteractions: hudInteractionsEl,
    gesture: gestureTextEl,
    dimming: dimmingEl,
    badgeHz,
    badgeAllocs,
    badgeAbi,
    badgeCompiler,
    badgeDimming,
    badgePreset,
    wasmPath: wasmPathEl,
    wasmStatus: wasmStatusEl,
    wasmDot: wasmDotEl,
    launchButton,
    probeButton,
    probeQuickButton,
    launchStatus: launchStatusEl,
  };

  /* ── Canvas sizing & painting ─────────────────────────────────────────── */

  function resizeCanvas() {
    const rect = typeof canvas.getBoundingClientRect === 'function' ? canvas.getBoundingClientRect() : null;
    let width = finiteNumber(rect && rect.width, 0) || finiteNumber(canvas.clientWidth, 0) || PREVIEW_VIEW_WIDTH;
    let height = finiteNumber(rect && rect.height, 0) || finiteNumber(canvas.clientHeight, 0) || PREVIEW_VIEW_HEIGHT;
    width = Math.max(160, Math.round(width));
    height = Math.max(90, Math.round(height));
    const ratio = clamp(finiteNumber(win && win.devicePixelRatio, 1), 1, 3);
    const backingW = Math.round(width * ratio);
    const backingH = Math.round(height * ratio);
    if (canvas.width !== backingW) canvas.width = backingW;
    if (canvas.height !== backingH) canvas.height = backingH;
    cssWidth = width;
    cssHeight = height;
    dpr = ratio;
  }

  function drawFrame(frame, world) {
    if (!ctx) return;
    if (!cssWidth || !cssHeight) resizeCanvas();
    const cw = cssWidth || PREVIEW_VIEW_WIDTH;
    const ch = cssHeight || PREVIEW_VIEW_HEIGHT;
    const scaleX = cw / PREVIEW_VIEW_WIDTH;
    const scaleY = ch / PREVIEW_VIEW_HEIGHT;

    ctx.save();
    if (typeof ctx.setTransform === 'function') {
      ctx.setTransform(dpr * scaleX, 0, 0, dpr * scaleY, 0, 0);
    }
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = 'source-over';

    const bg = ctx.createLinearGradient(0, 0, 0, PREVIEW_VIEW_HEIGHT);
    bg.addColorStop(0, '#080b14');
    bg.addColorStop(0.55, '#05060d');
    bg.addColorStop(1, '#0a0710');
    ctx.fillStyle = bg;
    ctx.fillRect(0, 0, PREVIEW_VIEW_WIDTH, PREVIEW_VIEW_HEIGHT);

    const wash = ctx.createRadialGradient(480, 300, 30, 480, 300, 560);
    wash.addColorStop(0, hexToRgba(world.accent, 0.12));
    wash.addColorStop(0.55, hexToRgba(world.accent2, 0.04));
    wash.addColorStop(1, 'rgba(0, 0, 0, 0)');
    ctx.fillStyle = wash;
    ctx.fillRect(0, 0, PREVIEW_VIEW_WIDTH, PREVIEW_VIEW_HEIGHT);

    // Horizon baseline grid for depth cues.
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.045)';
    ctx.lineWidth = 1;
    for (let i = 0; i < 5; i++) {
      const y = 392 + i * 30;
      ctx.beginPath();
      ctx.moveTo(60, y);
      ctx.lineTo(900, y);
      ctx.stroke();
    }

    ctx.globalCompositeOperation = 'lighter';
    for (const prim of frame.primitives) drawPrimitive(ctx, prim, frame);
    ctx.globalCompositeOperation = 'source-over';
    ctx.globalAlpha = 1;
    ctx.restore();
  }

  function updateHud(frame) {
    if (elements.hudReadout) {
      elements.hudReadout.textContent = `T+${state.time.toFixed(1)}s · ${state.frames} frames · ${frame.stats.primitiveCount} prims`;
    }
    if (elements.hudInteractions) {
      elements.hudInteractions.textContent = `interactions ${state.interactionCount}`;
    }
  }

  function currentWorld() {
    return BLOODXR_ARCADE_WORLD_BY_ID[state.worldId] || BLOODXR_ARCADE_WORLDS[0];
  }

  function renderFrame(time) {
    if (destroyed) return null;
    const world = currentWorld();
    const frame = projectWorldPreviewFrame(world.id, time, state.pointer, { impulse: state.impulse });
    if (!frame) return null;
    state.frames += 1;
    state.lastFrame = frame;
    drawFrame(frame, world);
    updateHud(frame);
    return frame;
  }

  /* ── UI sync ──────────────────────────────────────────────────────────── */

  function updateWasmUI(world) {
    const probeState = state.probeState;
    const stored = probes.get(world.id) || null;
    const active = probeState && probeState.worldId === world.id ? probeState : null;
    elements.wasmPath.textContent = world.wasmPath;
    elements.wasmDot.classList.remove('is-loading', 'is-ok', 'is-error');

    if (active && active.status === 'loading') {
      elements.wasmStatus.textContent = `Probing native WASM · ${world.wasmPath}…`;
      elements.wasmStatus.setAttribute('data-state', 'loading');
      elements.wasmDot.classList.add('is-loading');
      elements.probeButton.setAttribute('aria-busy', 'true');
      return;
    }
    if (active && active.status === 'ok') {
      elements.wasmStatus.textContent = formatWasmProbeStatus(stored || active.result || { ok: true, url: world.wasmPath });
      elements.wasmStatus.setAttribute('data-state', 'ok');
      elements.wasmDot.classList.add('is-ok');
      elements.probeButton.setAttribute('aria-busy', 'false');
      return;
    }
    if (active && active.status === 'error') {
      elements.wasmStatus.textContent = `Probe failed — ${describeProbeError(stored || active.result)} · ${world.wasmPath}`;
      elements.wasmStatus.setAttribute('data-state', 'error');
      elements.wasmDot.classList.add('is-error');
      elements.probeButton.setAttribute('aria-busy', 'false');
      return;
    }
    elements.wasmStatus.textContent = `Native WASM idle — boot to probe ${world.wasmPath}`;
    elements.wasmStatus.setAttribute('data-state', 'idle');
    elements.probeButton.setAttribute('aria-busy', 'false');
  }

  function updateWorldUI(world) {
    rootEl.setAttribute('data-world', world.id);
    rootEl.setAttribute('data-hz', String(world.targetHz));
    rootEl.setAttribute('data-preset', world.previewPreset);
    setStyleVar(rootEl, '--bxr-accent', world.accent);
    setStyleVar(rootEl, '--bxr-accent-2', world.accent2);
    setStyleVar(rootEl, '--bxr-accent-soft', hexToRgba(world.accent, 0.16));

    for (const [id, refs] of worldCards.entries()) {
      const active = id === world.id;
      if (refs.button && refs.button.classList) refs.button.classList.toggle('is-active', active);
      if (refs.button) refs.button.setAttribute('aria-pressed', active ? 'true' : 'false');
    }

    elements.stageTitle.textContent = world.title;
    elements.stageMeta.textContent = `${world.category} · ${world.glyph} · ${world.tagline}`;
    elements.hudTitle.textContent = `${world.glyph} · ${world.title.toUpperCase()}`;
    elements.gesture.textContent = world.gesture;
    elements.dimming.textContent = `Dim ${world.dimming} · ${world.dimmingLabel}`;
    elements.badgeHz.textContent = `${world.targetHz} Hz`;
    elements.badgeAllocs.textContent = `${world.allocs} allocs`;
    elements.badgeAbi.textContent = world.abi;
    elements.badgeCompiler.textContent = world.compiler;
    elements.badgeDimming.textContent = `dim ${world.dimming}`;
    elements.badgePreset.textContent = world.previewPreset;
    elements.launchStatus.textContent = state.lastLaunch?.worldId === world.id
      ? launchStatus
      : `Simulator idle — launch ${world.title} at ${world.targetHz} Hz`;
    if (typeof canvas.setAttribute === 'function') {
      canvas.setAttribute(
        'aria-label',
        `Live ${world.title} 3D preview stage. Drag or use arrow keys to orbit, click or press Enter to interact. ${world.gesture}`,
      );
    }
    state.probeState = probeStates.get(world.id) || null;
    updateWasmUI(world);
  }

  function applyFilters() {
    const results = filterArcadeWorlds(state.category, state.search);
    const visible = new Set(results.map((world) => world.id));
    for (const [id, refs] of worldCards.entries()) {
      setHidden(refs.button, !visible.has(id));
    }
    elements.galleryCount.textContent = `${results.length} of ${BLOODXR_ARCADE_WORLDS.length} worlds`;
    setHidden(elements.emptyState, results.length > 0);
    if (results.length === 0) {
      const query = state.search.trim();
      elements.emptyState.textContent = query
        ? `No Blood XR worlds match "${query}" in ${state.category === 'all' ? 'all categories' : state.category}.`
        : `No Blood XR worlds in ${state.category}.`;
    }
    for (const [id, pill] of categoryPills.entries()) {
      const active = id === state.category;
      if (pill.classList) pill.classList.toggle('is-active', active);
      pill.setAttribute('aria-pressed', active ? 'true' : 'false');
    }
    rootEl.setAttribute('data-category', state.category);
    if (elements.searchInput && elements.searchInput.value !== state.search) {
      elements.searchInput.value = state.search;
    }
    return results;
  }

  /* ── Actions ──────────────────────────────────────────────────────────── */

  function selectWorld(worldId) {
    if (destroyed) return null;
    const world = resolveArcadeWorld(worldId);
    if (!world) return null;
    state.worldId = world.id;
    state.impulse = 0;
    updateWorldUI(world);
    renderFrame(state.time);
    return world;
  }

  function setCategory(category) {
    if (destroyed) return null;
    const normalized = normalizeArcadeCategory(category);
    if (normalized === null) return null;
    state.category = normalized;
    applyFilters();
    return normalized;
  }

  function setSearch(query) {
    if (destroyed) return null;
    state.search = query === null || query === undefined ? '' : String(query);
    return applyFilters();
  }

  function launchWorld(worldId = state.worldId) {
    if (destroyed) return null;
    const world = resolveArcadeWorld(worldId);
    if (!world) return null;
    const detail = {
      source: 'simulator',
      worldId: world.id,
      title: world.title,
      targetHz: world.targetHz,
      wasmPath: world.wasmPath,
      dimming: world.dimming,
      gesture: world.gesture,
      immersive: false,
      launchIndex: state.launches + 1,
    };
    state.launches += 1;
    state.lastLaunch = detail;
    const report = (message) => {
      if (destroyed || state.lastLaunch !== detail) return;
      launchStatus = message;
      if (state.worldId === world.id) elements.launchStatus.textContent = message;
    };
    const finish = (ok) => report(ok === false || ok === null
      ? `Could not load ${world.title}. Try again.`
      : `Launched ${world.title} in Simulator · ${world.targetHz} Hz · ${world.wasmPath}`);
    report(`Loading ${world.title}…`);
    if (state.worldId !== world.id) selectWorld(world.id);
    try {
      const outcome = opts.onLaunchWorld?.(world, detail);
      if (typeof outcome?.then === 'function') outcome.then(finish, () => finish(false));
      else finish(outcome);
    } catch {
      finish(false);
    }
    return world;
  }

  function finishProbe(world, result, version) {
    if (!destroyed && probeVersions.get(world.id) === version) {
      probeVersions.delete(world.id);
      probes.set(world.id, result);
      const nextState = {
        status: result.ok ? 'ok' : 'error',
        worldId: world.id,
        url: world.wasmPath,
        result,
      };
      probeStates.set(world.id, nextState);
      if (state.worldId === world.id) {
        state.probeState = nextState;
        updateWasmUI(world);
      }
    }
    return result;
  }

  function probeWasm(worldId = state.worldId) {
    if (destroyed) return Promise.resolve(null);
    const world = resolveArcadeWorld(worldId);
    if (!world) return Promise.resolve(null);
    const fetchFn = typeof opts.fetch === 'function'
      ? opts.fetch
      : typeof opts.fetchFn === 'function'
        ? opts.fetchFn
        : win && typeof win.fetch === 'function'
          ? win.fetch.bind(win)
          : typeof globalThis !== 'undefined' && typeof globalThis.fetch === 'function'
            ? globalThis.fetch
            : null;

    if (state.worldId !== world.id) {
      state.worldId = world.id;
      updateWorldUI(world);
      if (!state.running) renderFrame(state.time);
    }
    const version = ++probeVersionSeq;
    probeVersions.set(world.id, version);
    state.probeState = { status: 'loading', worldId: world.id, url: world.wasmPath };
    probeStates.set(world.id, state.probeState);
    updateWasmUI(world);

    const base = { worldId: world.id, url: world.wasmPath };

    if (!fetchFn) {
      return Promise.resolve(finishProbe(world, {
        ...base,
        ok: false,
        status: 0,
        bytes: 0,
        header: null,
        webAssemblyValid: false,
        exports: [],
        exportNames: [],
        error: 'fetch-unavailable',
      }, version));
    }

    let request;
    try {
      request = Promise.resolve(fetchFn(world.wasmPath, { cache: 'no-store' }));
    } catch (error) {
      request = Promise.reject(error);
    }

    return request
      .then(async (response) => {
        const status = response && Number.isFinite(Number(response.status))
          ? Number(response.status)
          : (response && response.ok !== false ? 200 : 0);
        const httpOk = Boolean(response)
          && response.ok !== false
          && (response.status === undefined || (status >= 200 && status < 300));
        if (!httpOk) {
          return {
            ...base,
            ok: false,
            status,
            bytes: 0,
            header: null,
            webAssemblyValid: false,
            exports: [],
            exportNames: [],
            error: `http-${status || 'error'}`,
          };
        }
        let buffer = null;
        if (typeof response.arrayBuffer === 'function') buffer = await response.arrayBuffer();
        else if (typeof response.bytes === 'function') buffer = await response.bytes();
        else if (response.body && typeof response.body.byteLength === 'number') buffer = response.body;
        else if (response.buffer && typeof response.buffer.byteLength === 'number') buffer = response.buffer;
        const bytes = toUint8Array(buffer);
        const header = inspectWasmHeader(bytes);
        let webAssemblyValid = false;
        let exports = [];
        let wasmError = null;
        if (header.ok && typeof WebAssembly !== 'undefined') {
          try {
            if (typeof WebAssembly.validate === 'function') webAssemblyValid = WebAssembly.validate(bytes);
            if (webAssemblyValid && typeof WebAssembly.compile === 'function') {
              const module = await WebAssembly.compile(bytes);
              exports = WebAssembly.Module.exports(module).map((entry) => ({ name: entry.name, kind: entry.kind }));
            }
          } catch (error) {
            webAssemblyValid = false;
            wasmError = error && error.message ? String(error.message) : 'wasm-compile-error';
          }
        }
        const ok = header.ok && (typeof WebAssembly === 'undefined' || webAssemblyValid);
        let error = null;
        if (!header.ok) error = header.reason;
        else if (!ok) error = wasmError ? 'wasm-invalid' : 'wasm-invalid';
        return {
          ...base,
          ok,
          status,
          bytes: bytes ? bytes.byteLength : 0,
          header,
          webAssemblyValid,
          exports,
          exportNames: exports.map((entry) => entry.name),
          error,
        };
      })
      .catch((error) => ({
        ...base,
        ok: false,
        status: 0,
        bytes: 0,
        header: null,
        webAssemblyValid: false,
        exports: [],
        exportNames: [],
        error: error && error.message ? String(error.message) : 'fetch-failed',
      }))
      .then((result) => finishProbe(world, result, version));
  }

  /* ── Interaction / animation ──────────────────────────────────────────── */

  function pointerFromEvent(event) {
    const rect = typeof canvas.getBoundingClientRect === 'function' ? canvas.getBoundingClientRect() : null;
    const width = finiteNumber(rect && rect.width, 0) || cssWidth || PREVIEW_VIEW_WIDTH;
    const height = finiteNumber(rect && rect.height, 0) || cssHeight || PREVIEW_VIEW_HEIGHT;
    if (event && Number.isFinite(Number(event.clientX)) && Number.isFinite(Number(event.clientY))) {
      const left = finiteNumber(rect && rect.left, 0);
      const top = finiteNumber(rect && rect.top, 0);
      return normalizePointer({
        x: (Number(event.clientX) - left) / Math.max(1, width),
        y: (Number(event.clientY) - top) / Math.max(1, height),
      });
    }
    return { ...state.pointer };
  }

  function triggerInteraction(pointerNorm) {
    if (destroyed) return null;
    if (pointerNorm !== undefined) state.pointer = normalizePointer(pointerNorm);
    state.impulse = 1;
    state.interactionCount += 1;
    renderFrame(state.time);
    return getState();
  }

  function advance(dtMs) {
    if (destroyed) return null;
    const dt = clamp(finiteNumber(dtMs, 16.6667), 0, 120) / 1000;
    if (!state.paused) {
      state.time += dt;
      if (state.impulse > 0) state.impulse = Math.max(0, state.impulse - dt * 2.2);
    }
    return renderFrame(state.time);
  }

  function start() {
    if (destroyed) return false;
    wantsPlayback = true;
    return syncPlayback();
  }

  function syncPlayback() {
    if (destroyed || !wantsPlayback || state.paused || doc.hidden || !inViewport) {
      cancelPlayback();
      return false;
    }
    if (state.running) return true;
    if (reducedMotion) {
      renderFrame(state.time);
      return false;
    }
    if (raf && caf) {
      state.running = true;
      lastTs = null;
      const loop = (ts) => {
        if (destroyed || !state.running) return;
        const dt = lastTs == null ? 16.6667 : clamp(ts - lastTs, 0, 100);
        lastTs = ts;
        const frameDt = state.paused ? 0 : dt;
        if (!state.paused) {
          state.time += frameDt / 1000;
          if (state.impulse > 0) state.impulse = Math.max(0, state.impulse - (frameDt / 1000) * 2.2);
        }
        renderFrame(state.time);
        rafId = raf(loop);
      };
      rafId = raf(loop);
      return true;
    }
    if (typeof setInterval === 'function') {
      state.running = true;
      timerId = setInterval(() => {
        if (destroyed || !state.running) return;
        advance(state.paused ? 0 : 16.6667);
      }, 16);
      return true;
    }
    state.running = false;
    return false;
  }

  function stop() {
    wantsPlayback = false;
    return cancelPlayback();
  }

  function cancelPlayback() {
    const wasRunning = state.running;
    state.running = false;
    if (rafId != null && caf) {
      try {
        caf(rafId);
      } catch {
        /* ignore */
      }
    }
    rafId = null;
    lastTs = null;
    if (timerId != null) {
      clearInterval(timerId);
      timerId = null;
    }
    return wasRunning;
  }

  function togglePause() {
    if (destroyed) return false;
    state.paused = !state.paused;
    syncPlayback();
    if (elements.pauseButton) {
      elements.pauseButton.textContent = state.paused ? 'Resume' : 'Pause';
      elements.pauseButton.setAttribute('aria-pressed', state.paused ? 'true' : 'false');
    }
    return state.paused;
  }

  function render(timeSec) {
    if (destroyed) return null;
    if (timeSec !== undefined && timeSec !== null && Number.isFinite(Number(timeSec))) {
      state.time = Number(timeSec);
    }
    return renderFrame(state.time);
  }

  function step(dtMs = 16.6667) {
    if (destroyed) return null;
    advance(dtMs);
    return getState();
  }

  function getState() {
    if (destroyed) return null;
    const world = currentWorld();
    const visibleWorldIds = filterArcadeWorlds(state.category, state.search).map((item) => item.id);
    return {
      worldId: world.id,
      world,
      category: state.category,
      search: state.search,
      visibleWorldIds,
      time: r4(state.time),
      frames: state.frames,
      running: state.running,
      paused: state.paused,
      dragging: state.dragging,
      reducedMotion,
      pointer: { x: state.pointer.x, y: state.pointer.y },
      impulse: r3(state.impulse),
      interactionCount: state.interactionCount,
      launches: state.launches,
      lastLaunch: state.lastLaunch ? { ...state.lastLaunch } : null,
      probeState: state.probeState ? { ...state.probeState } : null,
      wasmProbe: probes.get(world.id) || null,
      wasmProbes: Object.fromEntries(probes),
      primitiveCount: state.lastFrame ? state.lastFrame.stats.primitiveCount : 0,
    };
  }

  function resize() {
    if (destroyed) return;
    resizeCanvas();
    if (!state.running) renderFrame(state.time);
  }

  function destroy() {
    if (destroyed) return false;
    destroyed = true;
    stop();
    listeners.dispose();
    viewportObserver?.disconnect();
    try {
      resizeObserver?.disconnect?.();
    } catch {
      /* ignore */
    }
    resizeObserver = null;
    try {
      if (rootEl.parentNode && typeof rootEl.parentNode.removeChild === 'function') {
        rootEl.parentNode.removeChild(rootEl);
      }
    } catch {
      /* ignore */
    }
    ctx = null;
    if (mountByTarget.get(target) === controller) mountByTarget.delete(target);
    return true;
  }

  /* ── Event wiring ─────────────────────────────────────────────────────── */

  for (const [id, pill] of categoryPills.entries()) {
    listeners.on(pill, 'click', () => {
      if (!destroyed) setCategory(id);
    });
  }
  for (const [id, refs] of worldCards.entries()) {
    listeners.on(refs.button, 'click', () => {
      if (!destroyed) selectWorld(id);
    });
  }
  listeners.on(searchInput, 'input', () => {
    if (!destroyed) setSearch(searchInput.value);
  });
  listeners.on(searchInput, 'search', () => {
    if (!destroyed) setSearch(searchInput.value);
  });
  listeners.on(elements.pauseButton, 'click', () => {
    if (!destroyed) togglePause();
  });
  listeners.on(elements.launchButton, 'click', () => {
    if (!destroyed) launchWorld();
  });
  listeners.on(elements.probeButton, 'click', () => {
    if (!destroyed) probeWasm();
  });
  listeners.on(elements.probeQuickButton, 'click', () => {
    if (!destroyed) probeWasm();
  });

  listeners.on(canvas, 'pointerdown', (event) => {
    if (destroyed) return;
    if (event && typeof event.preventDefault === 'function') event.preventDefault();
    state.dragging = true;
    state.dragMoved = 0;
    state.dragLast = { x: finiteNumber(event && event.clientX, 0), y: finiteNumber(event && event.clientY, 0) };
    if (event && event.pointerId !== undefined && typeof canvas.setPointerCapture === 'function') {
      try {
        canvas.setPointerCapture(event.pointerId);
      } catch {
        /* ignore */
      }
    }
    if (canvas.classList) canvas.classList.add('is-dragging');
  });
  listeners.on(canvas, 'pointermove', (event) => {
    if (destroyed) return;
    if (state.dragging) {
      const clientX = finiteNumber(event && event.clientX, state.dragLast ? state.dragLast.x : 0);
      const clientY = finiteNumber(event && event.clientY, state.dragLast ? state.dragLast.y : 0);
      const dx = state.dragLast ? clientX - state.dragLast.x : 0;
      const dy = state.dragLast ? clientY - state.dragLast.y : 0;
      state.dragLast = { x: clientX, y: clientY };
      state.dragMoved += Math.abs(dx) + Math.abs(dy);
      const rect = typeof canvas.getBoundingClientRect === 'function' ? canvas.getBoundingClientRect() : null;
      const width = Math.max(1, finiteNumber(rect && rect.width, 0) || cssWidth || PREVIEW_VIEW_WIDTH);
      const height = Math.max(1, finiteNumber(rect && rect.height, 0) || cssHeight || PREVIEW_VIEW_HEIGHT);
      state.pointer = normalizePointer({
        x: state.pointer.x + (dx / width) * 1.6,
        y: state.pointer.y + (dy / height) * 1.6,
      });
    } else if (event && Number.isFinite(Number(event.clientX)) && Number.isFinite(Number(event.clientY))) {
      state.pointer = pointerFromEvent(event);
    }
    if (!state.running) renderFrame(state.time);
  });
  const endDrag = (event) => {
    if (destroyed) return;
    state.dragging = false;
    state.dragLast = null;
    if (event && event.pointerId !== undefined && typeof canvas.releasePointerCapture === 'function') {
      try {
        canvas.releasePointerCapture(event.pointerId);
      } catch {
        /* ignore */
      }
    }
    if (canvas.classList) canvas.classList.remove('is-dragging');
  };
  listeners.on(canvas, 'pointerup', endDrag);
  listeners.on(canvas, 'pointercancel', endDrag);
  listeners.on(canvas, 'pointerleave', () => {
    if (destroyed) return;
    if (state.dragging) endDrag();
  });
  listeners.on(canvas, 'click', (event) => {
    if (destroyed) return;
    const pointer = pointerFromEvent(event);
    triggerInteraction(pointer);
  });
  listeners.on(canvas, 'keydown', (event) => {
    if (destroyed || !event) return;
    const key = String(event.key || '');
    const stepSize = 0.07;
    let handled = true;
    if (key === 'ArrowLeft') state.pointer = normalizePointer({ x: state.pointer.x - stepSize, y: state.pointer.y });
    else if (key === 'ArrowRight') state.pointer = normalizePointer({ x: state.pointer.x + stepSize, y: state.pointer.y });
    else if (key === 'ArrowUp') state.pointer = normalizePointer({ x: state.pointer.x, y: state.pointer.y - stepSize });
    else if (key === 'ArrowDown') state.pointer = normalizePointer({ x: state.pointer.x, y: state.pointer.y + stepSize });
    else if (key === 'Enter' || key === ' ') triggerInteraction();
    else if (key === 'p' || key === 'P') togglePause();
    else handled = false;
    if (handled) {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      if (key.startsWith('Arrow') && !state.running) renderFrame(state.time);
    }
  });

  listeners.on(doc, 'visibilitychange', syncPlayback);
  if (win?.IntersectionObserver) {
    viewportObserver = new win.IntersectionObserver((entries) => {
      inViewport = entries.at(-1).isIntersecting;
      syncPlayback();
    });
    viewportObserver.observe(canvas);
  }

  // Resize observer + window resize fallback.
  const ResizeObserverCtor = (win && typeof win.ResizeObserver === 'function')
    ? win.ResizeObserver
    : (typeof globalThis !== 'undefined' && typeof globalThis.ResizeObserver === 'function' ? globalThis.ResizeObserver : null);
  if (ResizeObserverCtor) {
    try {
      resizeObserver = new ResizeObserverCtor(() => resize());
      resizeObserver.observe(canvasWrap);
    } catch {
      resizeObserver = null;
    }
  }
  if (win && typeof win.addEventListener === 'function') {
    listeners.on(win, 'resize', () => resize());
  }

  resizeCanvas();
  applyFilters();
  updateWorldUI(initialWorld);
  renderFrame(state.time);
  if (opts.autoStart !== false && !reducedMotion) {
    start();
  }

  const controller = {
    elements,
    rootEl,
    canvas,
    get ctx() {
      return ctx;
    },
    get worldId() {
      return state.worldId;
    },
    get category() {
      return state.category;
    },
    get search() {
      return state.search;
    },
    selectWorld,
    setCategory,
    setSearch,
    probeWasm,
    launchWorld,
    triggerInteraction,
    togglePause,
    getState,
    render,
    step,
    start,
    stop,
    resize,
    getStateOfWorld(worldId) {
      const world = resolveArcadeWorld(worldId);
      if (!world) return null;
      return probes.get(world.id) || null;
    },
    destroy,
  };
  rootEl._bxrController = controller;
  mountByTarget.set(target, controller);
  return controller;
}

export default mountBloodXrArcade;

