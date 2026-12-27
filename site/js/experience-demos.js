// Blood Aura — Interactive IMAX Cinema & 120Hz Hyper Gaming Lab.
// Standalone, mountable web module: `mountExperienceDemos(containerEl, { world })`.
// Pure configuration + math helpers are exported for Node tests and for any
// host page that wants to drive the live SpatialWorld directly.

import { DIM_LABELS } from './protocol-data.js';

const TAU = Math.PI * 2;
const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const round = (value, places = 3) => {
  const f = 10 ** places;
  return Math.round(value * f) / f;
};
const wrap01 = (value) => ((value % 1) + 1) % 1;
const toBool = (value, fallback) => (typeof value === 'boolean' ? value : fallback);
const finiteNumber = (value, fallback) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};

// ---------------------------------------------------------------------------
// IMAX Cinema Lab — catalogs, defaults & pure helpers
// ---------------------------------------------------------------------------

export const CINEMA_LIMITS = {
  screenSize: [100, 300],
  curvatureDeg: [0, 50],
  dimming: [0, 5],
};

export const CINEMA_ASPECTS = [
  { id: '16:9', label: '16:9', short: '16:9', ratio: 16 / 9, sbs: false, tag: 'Full-frame', blurb: 'Classic 4K HDR widescreen' },
  { id: '21:9', label: '21:9', short: '21:9', ratio: 21 / 9, sbs: false, tag: 'Ultra-wide', blurb: 'Phone-to-IMAX panoramic canvas' },
  { id: '2.39:1', label: '2.39:1 Anamorphic', short: '2.39:1', ratio: 2.39, sbs: false, tag: 'Anamorphic', blurb: 'Director-scope ultra-wide cinema' },
  { id: '3d_sbs', label: '3D SBS', short: '3D SBS', ratio: 16 / 9, sbs: true, tag: 'Dual-eye', blurb: 'Side-by-side stereoscopic 3D' },
];

export const CINEMA_DEFAULTS = {
  screenSize: 240,
  curvatureDeg: 38,
  dimming: 5,
  aspectId: '21:9',
  ambientGlow: true,
  eqId: 'spatial',
};

export const EQ_CURVES = {
  spatial: {
    id: 'spatial',
    label: 'Spatial',
    eqPreset: 'bose_spatial',
    blurb: 'open-ear stage, lifted air',
    frequencies: [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000],
    gains: [3.4, 4.0, 2.2, 0.4, -0.8, 0.2, 1.4, 2.4, 3.0, 2.1],
    colors: ['#38bdf8', '#ff2e58'],
  },
  cinema_bass: {
    id: 'cinema_bass',
    label: 'Cinema Bass',
    eqPreset: 'cinema_bass',
    blurb: 'sub-woofer weight, velvet mids',
    frequencies: [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000],
    gains: [7.6, 7.1, 5.2, 2.2, 0.2, -0.6, 0.0, 0.9, 1.4, 0.5],
    colors: ['#ff2e58', '#f5c451'],
  },
  voice_clarity: {
    id: 'voice_clarity',
    label: 'Voice Clarity',
    eqPreset: 'voice_clarity',
    blurb: 'dialogue-forward presence lift',
    frequencies: [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000],
    gains: [-2.2, -1.4, 0.0, 1.2, 2.6, 4.0, 5.0, 3.6, 2.0, 1.0],
    colors: ['#2dffb3', '#38bdf8'],
  },
};

export function cinemaAspect(aspectId) {
  return CINEMA_ASPECTS.find((item) => item.id === aspectId) || CINEMA_ASPECTS.find((item) => item.id === CINEMA_DEFAULTS.aspectId);
}

export function normalizeCinemaState(input = {}) {
  const raw = input && typeof input === 'object' ? input : {};
  const aspect = CINEMA_ASPECTS.find((item) => item.id === raw.aspectId) || cinemaAspect(CINEMA_DEFAULTS.aspectId);
  const eqId = EQ_CURVES[raw.eqId] ? raw.eqId : CINEMA_DEFAULTS.eqId;
  return {
    screenSize: Math.round(clamp(finiteNumber(raw.screenSize, CINEMA_DEFAULTS.screenSize), CINEMA_LIMITS.screenSize[0], CINEMA_LIMITS.screenSize[1])),
    curvatureDeg: Math.round(clamp(finiteNumber(raw.curvatureDeg, CINEMA_DEFAULTS.curvatureDeg), CINEMA_LIMITS.curvatureDeg[0], CINEMA_LIMITS.curvatureDeg[1])),
    dimming: Math.round(clamp(finiteNumber(raw.dimming, CINEMA_DEFAULTS.dimming), CINEMA_LIMITS.dimming[0], CINEMA_LIMITS.dimming[1])),
    aspectId: aspect.id,
    ambientGlow: toBool(raw.ambientGlow, CINEMA_DEFAULTS.ambientGlow),
    eqId,
  };
}

/** Maps a 100"-300" virtual screen to the live SpatialWorld cinema hero width in meters. */
export function cinemaScreenWidthMeters(screenSizeInches) {
  const size = clamp(finiteNumber(screenSizeInches, CINEMA_DEFAULTS.screenSize), 100, 300);
  return round(1.9 + ((size - 100) / 200) * 0.9, 3);
}

export function eqGainAt(eqOrId, frequencyHz) {
  const curve = typeof eqOrId === 'string' ? EQ_CURVES[eqOrId] : eqOrId;
  const freq = finiteNumber(frequencyHz, NaN);
  if (!curve || !Number.isFinite(freq)) return 0;
  const freqs = curve.frequencies;
  const gains = curve.gains;
  const f = clamp(freq, freqs[0], freqs[freqs.length - 1]);
  const lf = Math.log2(f);
  for (let i = 0; i < freqs.length - 1; i += 1) {
    const a = Math.log2(freqs[i]);
    const b = Math.log2(freqs[i + 1]);
    if (lf <= b || i === freqs.length - 2) {
      const t = clamp((lf - a) / (b - a), 0, 1);
      return round(gains[i] + (gains[i + 1] - gains[i]) * t, 3);
    }
  }
  return 0;
}

/** Returns `count` log-spaced points along the selected Bose EQ profile. */
export function sampleEqCurve(eqOrId, count = 48) {
  const curve = typeof eqOrId === 'string' ? EQ_CURVES[eqOrId] || EQ_CURVES.spatial : eqOrId || EQ_CURVES.spatial;
  const n = Math.max(2, Math.round(finiteNumber(count, 48)));
  const fMin = curve.frequencies[0];
  const fMax = curve.frequencies[curve.frequencies.length - 1];
  const points = [];
  for (let i = 0; i < n; i += 1) {
    const t = i / (n - 1);
    const freq = fMin * (fMax / fMin) ** t;
    points.push({ t, freq: round(freq, 2), gain: eqGainAt(curve, freq) });
  }
  return points;
}

export function dimLabel(level) {
  const index = Math.round(clamp(finiteNumber(level, 0), 0, 5));
  return DIM_LABELS[index] || DIM_LABELS[0];
}

// ---------------------------------------------------------------------------
// 120Hz Hyper Gaming Lab — sources, HUD, cadence & crosshair helpers
// ---------------------------------------------------------------------------

export function frameCadenceMs(hz) {
  const safe = finiteNumber(hz, 60);
  if (safe <= 0) return 0;
  return round(1000 / safe, 3);
}

export const HZ120_FRAME_MS = frameCadenceMs(120);

export const GAMING_SOURCES = [
  {
    id: 'steam_deck',
    label: 'Steam Deck 1200p@120Hz',
    device: 'Steam Deck',
    glyph: 'SD',
    resolution: '1200p',
    hz: 120,
    aspect: 1.6,
    kind: 'dp_in_stream',
    target: 'dpin',
    link: 'USB-C DP Alt Mode',
    widthMeters: 1.78,
    curveDeg: 30,
    latencyMs: 3,
    note: '16:10 handheld feed stretched into a 30° cockpit with X1S 3 ms reprojection.',
    status: 'Rail-ready 120Hz',
  },
  {
    id: 'ps5',
    label: 'PS5 1080p@120Hz',
    device: 'PlayStation 5',
    glyph: 'PS5',
    resolution: '1080p',
    hz: 120,
    aspect: 16 / 9,
    kind: 'dp_in_stream',
    target: 'dpin',
    link: 'USB-C DP Alt Mode',
    widthMeters: 1.8,
    curveDeg: 30,
    latencyMs: 3,
    note: 'Performance-mode 120Hz console output captured straight over USB-C DP-In.',
    status: 'Console 120Hz',
  },
  {
    id: 'switch',
    label: 'Nintendo Switch',
    device: 'Nintendo Switch',
    glyph: 'NS',
    resolution: '1080p',
    hz: 60,
    aspect: 16 / 9,
    kind: 'dp_in_stream',
    target: 'dpin',
    link: 'USB-C DP Alt Mode',
    widthMeters: 1.68,
    curveDeg: 28,
    latencyMs: 3,
    note: 'Docked 1080p60 source cadence-doubled cleanly by X1S low-latency reprojection.',
    status: 'Docked 1080p60',
  },
  {
    id: 'macbook',
    label: 'MacBook Pro',
    device: 'MacBook Pro',
    glyph: 'MB',
    resolution: '1200p',
    hz: 120,
    aspect: 1.6,
    kind: 'dp_in_stream',
    target: 'dpin',
    link: 'USB-C DP Alt Mode',
    widthMeters: 1.82,
    curveDeg: 30,
    latencyMs: 3,
    note: 'Extended desktop or game feed at 120Hz in a wide curvature-matched panel.',
    status: 'Desktop 120Hz',
  },
  {
    id: 'native_xr',
    label: 'Native Blood XR — Aura Pulse',
    device: 'Native Blood XR',
    glyph: 'XR',
    resolution: 'Native',
    hz: 120,
    aspect: 16 / 9,
    kind: 'blood_xr_world',
    target: 'bloodhunt',
    worldId: 'blood-hunt',
    link: 'Native 6DoF pipeline',
    widthMeters: 1.82,
    curveDeg: 30,
    latencyMs: 3,
    note: 'Aura Pulse flagship Blood XR run: native 120Hz 6DoF render, zero capture hop.',
    status: 'Native 120Hz 6DoF',
  },
];

export const GAMING_SOURCE_BY_ID = Object.fromEntries(GAMING_SOURCES.map((source) => [source.id, source]));

export const CROSSHAIR_STYLES = [
  { id: 'dot', label: 'Dot', blurb: 'Single additive photon point' },
  { id: 'cross', label: 'Cross', blurb: 'Classic gap-stem reticle' },
  { id: 'chevron', label: 'Chevron', blurb: 'Apex-down targeting bracket' },
  { id: 'circle_dot', label: 'Circle-Dot', blurb: 'Ringed center with outer ticks' },
];

export const HUD_COLORS = [
  { id: 'crimson', label: 'Crimson', hex: '#ff2e58' },
  { id: 'cyan', label: 'Cyan', hex: '#38bdf8' },
  { id: 'emerald', label: 'Emerald', hex: '#2dffb3' },
];

export const HUD_COLOR_BY_ID = Object.fromEntries(HUD_COLORS.map((color) => [color.id, color]));

export const GAMING_DEFAULTS = {
  sourceId: 'steam_deck',
  crosshairStyle: 'dot',
  hudColor: 'crimson',
  crosshairHud: true,
  fpsOverlay: true,
  lowLatencyMode: true,
  slowMotion: false,
};

export function normalizeGamingState(input = {}) {
  const raw = input && typeof input === 'object' ? input : {};
  const sourceId = GAMING_SOURCE_BY_ID[raw.sourceId] ? raw.sourceId : GAMING_DEFAULTS.sourceId;
  return {
    sourceId,
    crosshairStyle: CROSSHAIR_STYLES.some((style) => style.id === raw.crosshairStyle) ? raw.crosshairStyle : GAMING_DEFAULTS.crosshairStyle,
    hudColor: HUD_COLOR_BY_ID[raw.hudColor] ? raw.hudColor : GAMING_DEFAULTS.hudColor,
    crosshairHud: toBool(raw.crosshairHud, GAMING_DEFAULTS.crosshairHud),
    fpsOverlay: toBool(raw.fpsOverlay, GAMING_DEFAULTS.fpsOverlay),
    lowLatencyMode: toBool(raw.lowLatencyMode, GAMING_DEFAULTS.lowLatencyMode),
    slowMotion: toBool(raw.slowMotion, GAMING_DEFAULTS.slowMotion),
  };
}

export const MOTION_TRACKS = [
  { id: 'cadence-120', hz: 120, label: '120 Hz', short: '120Hz', frameMs: frameCadenceMs(120), color: '#38bdf8', rgb: '56,189,248', ghostFrames: 0, note: 'smooth · 8.33 ms frame hold' },
  { id: 'cadence-60', hz: 60, label: '60 Hz', short: '60Hz', frameMs: frameCadenceMs(60), color: '#ff2e58', rgb: '255,46,88', ghostFrames: 2, note: 'judder · 16.67 ms double-step hold' },
];

/**
 * Samples the prism pursuit position for a display running at `hz`.
 * The pursuit moves continuously, but each display can only hold the nearest
 * frame sample, so the held position advances in 1000/hz millisecond steps.
 */
export function samplePursuit(timeSec, hz, options = {}) {
  const t = finiteNumber(timeSec, 0);
  const rate = Math.max(1, finiteNumber(hz, 60));
  const speed = finiteNumber(options.speed, 0.72);
  const frame = Math.floor(t * rate);
  const frameTime = frame / rate;
  const position = wrap01(frameTime * speed);
  const continuous = wrap01(t * speed);
  return {
    hz: rate,
    frame,
    frameTime: round(frameTime, 6),
    cadenceMs: frameCadenceMs(rate),
    holdMs: round((t - frameTime) * 1000, 3),
    frameProgress: round((t - frameTime) * rate, 3),
    position: round(position, 5),
    continuous: round(continuous, 5),
  };
}

/** Adds previous-frame ghost samples used to visualise 60Hz judder/smear. */
export function motionSampleWithGhosts(timeSec, hz, options = {}) {
  const rate = Math.max(1, finiteNumber(hz, 60));
  const main = samplePursuit(timeSec, rate, options);
  const ghostCount = Number.isFinite(options.ghostFrames) ? Math.max(0, Math.round(options.ghostFrames)) : rate <= 60 ? 2 : 0;
  const ghosts = [];
  for (let k = 1; k <= ghostCount; k += 1) {
    const prev = samplePursuit(finiteNumber(timeSec, 0) - k / rate, rate, options);
    ghosts.push({
      ageFrames: k,
      ageMs: round((k * 1000) / rate, 3),
      position: prev.position,
      alpha: round(1 / (k + 1.4), 3),
    });
  }
  return { ...main, ghosts };
}

export function getSourceCadence(sourceOrId) {
  const source = typeof sourceOrId === 'string' ? GAMING_SOURCE_BY_ID[sourceOrId] : sourceOrId;
  const hz = source?.hz || 60;
  return { hz, frameMs: frameCadenceMs(hz) };
}

/** Additive-optics reticle geometry, shared by the live HUD canvas and tests. */
export function crosshairGeometry(styleId, cx, cy, size = 44, options = {}) {
  const style = CROSSHAIR_STYLES.some((item) => item.id === styleId) ? styleId : 'dot';
  const s = Math.max(6, finiteNumber(size, 44));
  const half = s / 2;
  const strokeWidth = finiteNumber(options.strokeWidth, Math.max(1.5, s * 0.075));
  const gap = s * clamp(finiteNumber(options.gapRatio, 0.2), 0.05, 0.45);
  const out = { style, cx, cy, size: s, strokeWidth, circles: [], lines: [], dots: [] };
  switch (style) {
    case 'cross':
      out.lines.push({ x1: cx, y1: cy - gap, x2: cx, y2: cy - half, weight: 1 });
      out.lines.push({ x1: cx, y1: cy + gap, x2: cx, y2: cy + half, weight: 1 });
      out.lines.push({ x1: cx - gap, y1: cy, x2: cx - half, y2: cy, weight: 1 });
      out.lines.push({ x1: cx + gap, y1: cy, x2: cx + half, y2: cy, weight: 1 });
      out.dots.push({ cx, cy, r: Math.max(1.4, s * 0.065) });
      break;
    case 'chevron':
      out.lines.push({ x1: cx - half, y1: cy + s * 0.26, x2: cx, y2: cy - s * 0.34, weight: 1 });
      out.lines.push({ x1: cx, y1: cy - s * 0.34, x2: cx + half, y2: cy + s * 0.26, weight: 1 });
      out.lines.push({ x1: cx - s * 0.26, y1: cy + s * 0.26, x2: cx, y2: cy - s * 0.06, weight: 0.55 });
      out.lines.push({ x1: cx, y1: cy - s * 0.06, x2: cx + s * 0.26, y2: cy + s * 0.26, weight: 0.55 });
      out.dots.push({ cx, cy: cy + s * 0.34, r: Math.max(1.3, s * 0.055) });
      break;
    case 'circle_dot': {
      const inner = s * 0.42;
      const outer = half;
      out.circles.push({ cx, cy, r: s * 0.34, fill: false, weight: 1 });
      out.dots.push({ cx, cy, r: Math.max(1.6, s * 0.1) });
      out.lines.push({ x1: cx, y1: cy - inner, x2: cx, y2: cy - outer, weight: 0.9 });
      out.lines.push({ x1: cx, y1: cy + inner, x2: cx, y2: cy + outer, weight: 0.9 });
      out.lines.push({ x1: cx - inner, y1: cy, x2: cx - outer, y2: cy, weight: 0.9 });
      out.lines.push({ x1: cx + inner, y1: cy, x2: cx + outer, y2: cy, weight: 0.9 });
      break;
    }
    case 'dot':
    default:
      out.dots.push({ cx, cy, r: s * 0.13 });
      out.circles.push({ cx, cy, r: s * 0.24, fill: false, weight: 0.45 });
      break;
  }
  return out;
}

// ---------------------------------------------------------------------------
// Perspective-curved cinema screen projector
// ---------------------------------------------------------------------------

/**
 * Projects a cylindrical cinema arc onto a 2D canvas coordinate space.
 * Segments are ordered left -> right, each with projected top/bottom points
 * ready to be traced as a filled outline or clipped film frame.
 */
export function computeCinemaGeometry(state = {}, width = 1000, height = 600) {
  const s = normalizeCinemaState(state);
  const aspect = cinemaAspect(s.aspectId);
  const cw = Math.max(1, finiteNumber(width, 1000));
  const ch = Math.max(1, finiteNumber(height, 600));
  const theta = (s.curvatureDeg * Math.PI) / 180;
  const worldWidth = round(1.5 + ((s.screenSize - 100) / 200) * 1.5, 4);
  const worldHeight = worldWidth / aspect.ratio;
  const distance = 3.4;
  const focal = (distance * (0.58 * cw)) / 2.25;
  const curved = theta > 0.0001;
  const radius = curved ? worldWidth / theta : Infinity;
  const centerX = cw * 0.5;
  const centerY = ch * 0.52;
  const segmentCount = 28;
  const segments = [];
  for (let i = 0; i <= segmentCount; i += 1) {
    const t = i / segmentCount;
    const angle = (t - 0.5) * theta;
    const wx = curved ? radius * Math.sin(angle) : (t - 0.5) * worldWidth;
    const wz = curved ? distance - radius * (1 - Math.cos(angle)) : distance;
    const scale = focal / wz;
    const halfH = (worldHeight / 2) * scale;
    segments.push({
      t,
      angle,
      wx: round(wx, 4),
      wz: round(wz, 4),
      scale: round(scale, 4),
      top: { x: round(centerX + wx * scale, 2), y: round(centerY - halfH, 2), z: round(wz, 4) },
      bottom: { x: round(centerX + wx * scale, 2), y: round(centerY + halfH, 2), z: round(wz, 4) },
    });
  }
  let minX = Infinity;
  let maxX = -Infinity;
  let minY = Infinity;
  let maxY = -Infinity;
  for (const seg of segments) {
    minX = Math.min(minX, seg.top.x, seg.bottom.x);
    maxX = Math.max(maxX, seg.top.x, seg.bottom.x);
    minY = Math.min(minY, seg.top.y);
    maxY = Math.max(maxY, seg.bottom.y);
  }
  const outline = [...segments.map((seg) => seg.top), ...segments.slice().reverse().map((seg) => seg.bottom)];
  const mid = segments[Math.floor(segmentCount / 2)];
  const edge = segments[0];
  return {
    state: s,
    aspect,
    aspectRatio: aspect.ratio,
    width: cw,
    height: ch,
    focal: round(focal, 3),
    theta: round(theta, 5),
    radius: Number.isFinite(radius) ? round(radius, 4) : null,
    distance,
    worldWidth,
    worldHeight: round(worldHeight, 4),
    centerX,
    centerY,
    centerZ: distance,
    centerScale: round(focal / distance, 4),
    bounds: {
      x: round(minX, 2),
      y: round(minY, 2),
      w: round(maxX - minX, 2),
      h: round(maxY - minY, 2),
    },
    outline,
    segments,
    bulgePx: round(mid.top.y - edge.top.y, 2),
  };
}

// ---------------------------------------------------------------------------
// Protocol command plans + SpatialWorld sync
// ---------------------------------------------------------------------------

function op(name, args) {
  return { name, args };
}

function runOps(world, ops) {
  const records = [];
  let ok = true;
  for (const entry of ops) {
    let record = null;
    try {
      record = world.execute(entry.name, { ...entry.args }, { source: 'experience-lab' });
    } catch (error) {
      record = { name: entry.name, args: entry.args, ok: false, message: error instanceof Error ? error.message : String(error) };
    }
    if (!record) record = { name: entry.name, args: entry.args, ok: false, message: 'No response from SpatialWorld.' };
    records.push(record);
    if (record.ok === false) ok = false;
  }
  return { ok, records };
}

export function buildCinemaCommandPlan(state = {}, context = {}) {
  const s = normalizeCinemaState(state);
  const eq = EQ_CURVES[s.eqId] || EQ_CURVES.spatial;
  const ops = [
    op('switch_mode', { mode: 'imax_cinema' }),
    op('set_electrochromic_dimming', { level: s.dimming }),
    op('audio_control', { eqPreset: eq.eqPreset }),
  ];
  if (typeof context.ambientGlow === 'boolean' && context.ambientGlow !== s.ambientGlow) {
    ops.push(op('media_control', { action: 'toggle_ambient_glow' }));
  }
  const windowWidth = finiteNumber(context.windowWidth, NaN);
  if (Number.isFinite(windowWidth) && windowWidth > 0) {
    const targetWidth = cinemaScreenWidthMeters(s.screenSize);
    ops.push(
      op('move_resize_window', {
        windowId: context.windowId || 'focused',
        curveDeg: s.curvatureDeg,
        scale: round(clamp(targetWidth / windowWidth, 0.4, 3.0), 4),
      }),
    );
  }
  return ops;
}

export function buildGamingCommandPlan(state = {}) {
  const s = normalizeGamingState(state);
  const source = GAMING_SOURCE_BY_ID[s.sourceId];
  return [
    op('switch_mode', { mode: 'hyper_gaming' }),
    op('set_refresh_rate', { hz: 120 }),
    op('set_electrochromic_dimming', { level: 4 }),
    op('gaming_profile', {
      dpInEnabled: source.kind === 'dp_in_stream',
      lowLatencyMode: s.lowLatencyMode,
      fpsOverlay: s.fpsOverlay,
      crosshairHud: s.crosshairHud,
    }),
    op('audio_control', { eqPreset: 'gaming_footsteps' }),
    op('open_app', {
      target: source.target,
      kind: source.kind,
      slot: 'center',
      widthMeters: source.widthMeters,
      aspectRatio: source.aspect,
      curveDeg: source.curveDeg,
    }),
  ];
}

/** Issues the IMAX Cinema rig into the live SpatialWorld via protocol commands. */
export function applyCinemaToWorld(world, state = {}) {
  const s = normalizeCinemaState(state);
  const aspect = cinemaAspect(s.aspectId);
  if (!world || typeof world.execute !== 'function') {
    return { ok: false, error: 'No live simulator world connected.', records: [], state: s, windowId: null };
  }
  const context = {};
  if (world.media && typeof world.media.ambientGlow === 'boolean') context.ambientGlow = world.media.ambientGlow;
  const base = runOps(world, buildCinemaCommandPlan(s, context));
  const records = [...base.records];
  let ok = base.ok;

  const windows = Array.isArray(world.windows) ? world.windows : [];
  const focused = windows.find((win) => win.id === world.focusId) || null;
  const hero =
    (focused && (focused.kind === 'media_player' || focused.screen === 'youtube') ? focused : null) ||
    windows.find((win) => win.kind === 'media_player') ||
    focused;

  if (hero && ok) {
    const targetWidth = cinemaScreenWidthMeters(s.screenSize);
    const currentWidth = Math.max(0.35, finiteNumber(hero.w, targetWidth));
    const move = runOps(world, [
      op('move_resize_window', {
        windowId: hero.id,
        curveDeg: s.curvatureDeg,
        scale: round(clamp(targetWidth / currentWidth, 0.4, 3.0), 4),
      }),
    ]);
    records.push(...move.records);
    ok = ok && move.ok;
    hero.aspect = aspect.ratio;
    hero.sbs = Boolean(aspect.sbs);
    hero.h = round(hero.w / aspect.ratio, 4);
    if (typeof world.updateWindow === 'function') {
      world.updateWindow(hero.id, { w: hero.w, curve: s.curvatureDeg });
      hero.aspect = aspect.ratio;
      hero.h = round(hero.w / aspect.ratio, 4);
    } else {
      if (typeof world._touch === 'function') world._touch('cinema-lab');
    }
    hero.cinemaLab = {
      aspectId: aspect.id,
      screenSize: s.screenSize,
      curvatureDeg: s.curvatureDeg,
      ambientGlow: s.ambientGlow,
      eqId: s.eqId,
    };
  }

  return {
    ok,
    records,
    state: s,
    windowId: hero?.id ?? null,
    error: ok ? null : records.find((record) => record.ok === false)?.message || 'Cinema command failed.',
  };
}

/** Issues the Hyper Gaming rig (source, HUD, 120Hz profile) into the live SpatialWorld. */
export function applyGamingToWorld(world, state = {}) {
  const s = normalizeGamingState(state);
  const source = GAMING_SOURCE_BY_ID[s.sourceId];
  const color = HUD_COLOR_BY_ID[s.hudColor];
  if (!world || typeof world.execute !== 'function') {
    return { ok: false, error: 'No live simulator world connected.', records: [], state: s, source, windowId: null };
  }
  const run = runOps(world, buildGamingCommandPlan(s));
  const records = [...run.records];
  let ok = run.ok;

  const windows = Array.isArray(world.windows) ? world.windows : [];
  const win = windows.find((item) => item.id === world.focusId) || null;
  if (win && ok) {
    win.aspect = source.aspect;
    win.h = round(win.w / source.aspect, 4);
    win.dpInSource = source.id;
    win.crosshairStyle = s.crosshairStyle;
    win.hudColor = color.hex;
    if (typeof world.updateWindow === 'function') {
      world.updateWindow(win.id, { w: win.w, curve: source.curveDeg });
      win.aspect = source.aspect;
      win.h = round(win.w / source.aspect, 4);
    }
  }

  if (world.gaming && typeof world.gaming === 'object') {
    Object.assign(world.gaming, {
      dpInSource: source.id,
      crosshairStyle: s.crosshairStyle,
      hudColor: s.hudColor,
      hudColorHex: color.hex,
      lowLatencyMode: s.lowLatencyMode,
      crosshairHud: s.crosshairHud,
      fpsOverlay: s.fpsOverlay,
    });
    if (typeof world._touch === 'function') world._touch('gaming-lab');
  }

  return {
    ok,
    records,
    state: s,
    source,
    windowId: win?.id ?? null,
    error: ok ? null : records.find((record) => record.ok === false)?.message || 'Gaming command failed.',
  };
}

// ---------------------------------------------------------------------------
// Canvas rendering primitives
// ---------------------------------------------------------------------------

const FALLBACK_CANVAS = {
  cinema: [920, 560],
  eq: [440, 150],
  motion: [920, 440],
  hud: [560, 320],
};

function hexToRgba(hex, alpha = 1) {
  const cleaned = String(hex || '#ffffff').replace('#', '');
  const full = cleaned.length === 3 ? cleaned.split('').map((c) => c + c).join('') : cleaned;
  const n = Number.parseInt(full, 16);
  if (!Number.isFinite(n)) return `rgba(255,255,255,${alpha})`;
  return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${alpha})`;
}

function prepareCanvas(canvas, fallbackW, fallbackH) {
  if (!canvas || typeof canvas.getContext !== 'function') return null;
  let rect = { width: 0, height: 0 };
  try {
    rect = canvas.getBoundingClientRect();
  } catch {
    rect = { width: 0, height: 0 };
  }
  let cssW = Math.round(rect.width || canvas.clientWidth || 0);
  let cssH = Math.round(rect.height || canvas.clientHeight || 0);
  if (!cssW) {
    cssW = fallbackW;
    cssH = fallbackH;
  } else if (!cssH) {
    cssH = Math.round((cssW * fallbackH) / fallbackW);
  }
  cssW = Math.max(80, cssW);
  cssH = Math.max(60, cssH);
  const dpr = Math.min(2, (typeof window !== 'undefined' && window.devicePixelRatio) || 1);
  const targetW = Math.round(cssW * dpr);
  const targetH = Math.round(cssH * dpr);
  if (canvas.width !== targetW) canvas.width = targetW;
  if (canvas.height !== targetH) canvas.height = targetH;
  let ctx = null;
  try {
    ctx = canvas.getContext('2d');
  } catch {
    ctx = null;
  }
  if (!ctx) return null;
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  return { ctx, width: cssW, height: cssH };
}

function roundRectPath(ctx, x, y, w, h, r) {
  const radius = Math.max(0, Math.min(Number(r) || 0, Math.abs(w) / 2, Math.abs(h) / 2));
  ctx.beginPath();
  ctx.moveTo(x + radius, y);
  ctx.lineTo(x + w - radius, y);
  ctx.quadraticCurveTo(x + w, y, x + w, y + radius);
  ctx.lineTo(x + w, y + h - radius);
  ctx.quadraticCurveTo(x + w, y + h, x + w - radius, y + h);
  ctx.lineTo(x + radius, y + h);
  ctx.quadraticCurveTo(x, y + h, x, y + h - radius);
  ctx.lineTo(x, y + radius);
  ctx.quadraticCurveTo(x, y, x + radius, y);
  ctx.closePath();
}

function tracePolygon(ctx, points) {
  if (!points || !points.length) return;
  ctx.beginPath();
  ctx.moveTo(points[0].x, points[0].y);
  for (let i = 1; i < points.length; i += 1) ctx.lineTo(points[i].x, points[i].y);
  ctx.closePath();
}

function drawCinemaRoom(ctx, g, room) {
  const { width: W, height: H } = g;
  ctx.save();
  ctx.globalAlpha = room;
  const wall = ctx.createLinearGradient(0, 0, 0, H);
  wall.addColorStop(0, '#0c1024');
  wall.addColorStop(0.55, '#151127');
  wall.addColorStop(0.72, '#251226');
  wall.addColorStop(1, '#07060d');
  ctx.fillStyle = wall;
  ctx.fillRect(0, 0, W, H);

  const lampA = ctx.createRadialGradient(W * 0.1, H * 0.28, 0, W * 0.1, H * 0.28, H * 0.52);
  lampA.addColorStop(0, 'rgba(255,179,71,0.28)');
  lampA.addColorStop(1, 'rgba(255,179,71,0)');
  ctx.fillStyle = lampA;
  ctx.fillRect(0, 0, W, H);
  const lampB = ctx.createRadialGradient(W * 0.92, H * 0.34, 0, W * 0.92, H * 0.34, H * 0.56);
  lampB.addColorStop(0, 'rgba(56,189,248,0.24)');
  lampB.addColorStop(1, 'rgba(56,189,248,0)');
  ctx.fillStyle = lampB;
  ctx.fillRect(0, 0, W, H);

  const horizon = H * 0.66;
  const vx = W / 2;
  ctx.strokeStyle = 'rgba(255,255,255,0.12)';
  ctx.lineWidth = 1;
  for (let i = -7; i <= 7; i += 1) {
    const bx = vx + (i / 7) * W * 1.15;
    ctx.beginPath();
    ctx.moveTo(vx + i * W * 0.035, horizon);
    ctx.lineTo(bx, H);
    ctx.stroke();
  }
  for (let i = 1; i <= 6; i += 1) {
    const t = (i / 6) ** 1.8;
    const y = horizon + (H - horizon) * t;
    ctx.beginPath();
    ctx.moveTo(0, y);
    ctx.lineTo(W, y);
    ctx.stroke();
  }
  for (const side of [-1, 1]) {
    for (let i = 0; i < 3; i += 1) {
      const px = side < 0 ? W * 0.03 + i * W * 0.055 : W * 0.97 - i * W * 0.055;
      const ph = H * (0.34 + i * 0.05);
      ctx.fillStyle = `rgba(255,255,255,${(0.045 - i * 0.01).toFixed(3)})`;
      ctx.fillRect(px - W * 0.012, H * 0.2, W * 0.024, ph);
    }
  }
  const floor = ctx.createLinearGradient(0, horizon, 0, H);
  floor.addColorStop(0, 'rgba(255,46,88,0.14)');
  floor.addColorStop(1, 'rgba(0,0,0,0)');
  ctx.fillStyle = floor;
  ctx.fillRect(0, horizon, W, H - horizon);

  ctx.fillStyle = 'rgba(248,246,251,0.68)';
  ctx.font = '600 10px "JetBrains Mono", ui-monospace, monospace';
  ctx.textAlign = 'left';
  ctx.textBaseline = 'top';
  ctx.fillText(`PASSTHROUGH ${Math.round(room * 100)}%`, 16, 14);
  ctx.restore();
}

function drawAmbientGlow(ctx, g, time) {
  const b = g.bounds;
  const pulse = 0.78 + 0.22 * Math.sin(time * 1.7);
  const span = Math.max(b.w, b.h);
  const blobs = [
    { x: b.x + b.w * 0.1, y: b.y + b.h * 1.05, r: span * 0.62, rgb: '255,46,88', a: 0.34 },
    { x: b.x + b.w * 0.9, y: b.y + b.h * 1.02, r: span * 0.58, rgb: '56,189,248', a: 0.28 },
    { x: b.x + b.w * 0.5, y: b.y - b.h * 0.08, r: span * 0.72, rgb: '167,139,250', a: 0.2 },
    { x: b.x + b.w * 0.28, y: b.y + b.h * 0.55, r: span * 0.42, rgb: '255,107,139', a: 0.18 },
  ];
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  for (const blob of blobs) {
    const grd = ctx.createRadialGradient(blob.x, blob.y, 0, blob.x, blob.y, blob.r);
    grd.addColorStop(0, `rgba(${blob.rgb},${(blob.a * pulse).toFixed(3)})`);
    grd.addColorStop(0.55, `rgba(${blob.rgb},${(blob.a * pulse * 0.35).toFixed(3)})`);
    grd.addColorStop(1, 'rgba(0,0,0,0)');
    ctx.fillStyle = grd;
    ctx.beginPath();
    ctx.arc(blob.x, blob.y, blob.r, 0, TAU);
    ctx.fill();
  }
  ctx.restore();
}

function drawCinemaFrame(ctx, g, rect, time, parallax, frameIndex) {
  const { x, y, w, h } = rect;
  ctx.save();
  ctx.beginPath();
  ctx.rect(x, y, w, h);
  ctx.clip();
  const horizon = y + h * 0.6;

  const sky = ctx.createLinearGradient(0, y, 0, horizon);
  sky.addColorStop(0, '#050716');
  sky.addColorStop(0.42, '#120a2a');
  sky.addColorStop(0.76, '#4a0f34');
  sky.addColorStop(1, '#ff2e58');
  ctx.fillStyle = sky;
  ctx.fillRect(x, y, w, h);

  for (let i = 0; i < 34; i += 1) {
    const sx = x + (((i * 73 + 13) % 100) / 100) * w;
    const sy = y + (((i * 29 + 5) % 56) / 100) * (horizon - y);
    const twinkle = 0.25 + 0.65 * Math.abs(Math.sin(i * 1.31 + time * (0.4 + (i % 5) * 0.12)));
    ctx.fillStyle = i % 4 === 0 ? `rgba(139,220,255,${twinkle.toFixed(3)})` : `rgba(255,255,255,${(twinkle * 0.8).toFixed(3)})`;
    const r = 0.6 + (i % 3) * 0.35;
    ctx.fillRect(sx, sy, r, r);
  }

  const neb = ctx.createRadialGradient(x + w * (0.3 + parallax), y + h * 0.32, 0, x + w * (0.3 + parallax), y + h * 0.32, w * 0.45);
  neb.addColorStop(0, 'rgba(56,189,248,0.16)');
  neb.addColorStop(1, 'rgba(56,189,248,0)');
  ctx.fillStyle = neb;
  ctx.fillRect(x, y, w, horizon - y);

  const sunX = x + w * (0.65 + parallax * 0.5);
  const sunY = horizon - h * 0.17;
  const sunR = Math.min(w * 0.42, h * 0.24);
  const halo = ctx.createRadialGradient(sunX, sunY, sunR * 0.2, sunX, sunY, sunR * 2.8);
  halo.addColorStop(0, 'rgba(255,107,139,0.5)');
  halo.addColorStop(0.35, 'rgba(255,46,88,0.24)');
  halo.addColorStop(0.7, 'rgba(245,196,81,0.08)');
  halo.addColorStop(1, 'rgba(0,0,0,0)');
  ctx.fillStyle = halo;
  ctx.beginPath();
  ctx.arc(sunX, sunY, sunR * 2.8, 0, TAU);
  ctx.fill();

  ctx.save();
  ctx.beginPath();
  ctx.arc(sunX, sunY, sunR, 0, TAU);
  ctx.clip();
  const sunCore = ctx.createLinearGradient(0, sunY - sunR, 0, sunY + sunR);
  sunCore.addColorStop(0, '#fff2f5');
  sunCore.addColorStop(0.45, '#ff9ab2');
  sunCore.addColorStop(1, '#ff2e58');
  ctx.fillStyle = sunCore;
  ctx.fillRect(sunX - sunR, sunY - sunR, sunR * 2, sunR * 2);
  for (let i = 0; i < 7; i += 1) {
    const sy2 = sunY + sunR * (0.04 + i * 0.145);
    ctx.fillStyle = 'rgba(9,7,22,0.86)';
    ctx.fillRect(sunX - sunR, sy2, sunR * 2, 1 + i * 1.1);
  }
  ctx.restore();

  const ridge = (baseY, amp, color, phase) => {
    ctx.beginPath();
    ctx.moveTo(x, y + h);
    for (let i = 0; i <= 28; i += 1) {
      const t = i / 28;
      const px = x + t * w;
      const py = baseY - Math.sin(t * 7 + phase) * amp - Math.sin(t * 17 + phase * 2.3) * amp * 0.35 - Math.cos(t * 3.1 + phase) * amp * 0.5;
      ctx.lineTo(px, py);
    }
    ctx.lineTo(x + w, y + h);
    ctx.closePath();
    ctx.fillStyle = color;
    ctx.fill();
  };
  const phaseA = 1.2 + parallax * 6;
  ridge(horizon + h * 0.02, h * 0.11, '#16102b', phaseA);
  ctx.beginPath();
  for (let i = 0; i <= 28; i += 1) {
    const t = i / 28;
    const px = x + t * w;
    const py =
      horizon +
      h * 0.02 -
      Math.sin(t * 7 + phaseA) * h * 0.11 -
      Math.sin(t * 17 + phaseA * 2.3) * h * 0.11 * 0.35 -
      Math.cos(t * 3.1 + phaseA) * h * 0.11 * 0.5;
    if (i === 0) ctx.moveTo(px, py);
    else ctx.lineTo(px, py);
  }
  ctx.strokeStyle = 'rgba(255,107,139,0.5)';
  ctx.lineWidth = 1.2;
  ctx.stroke();
  ridge(horizon + h * 0.1, h * 0.075, '#070712', -0.8 + parallax * 3);

  const ground = ctx.createLinearGradient(0, horizon, 0, y + h);
  ground.addColorStop(0, '#0b0718');
  ground.addColorStop(1, '#020208');
  ctx.fillStyle = ground;
  ctx.fillRect(x, horizon + h * 0.03, w, y + h - horizon);

  ctx.save();
  ctx.strokeStyle = 'rgba(56,189,248,0.24)';
  ctx.lineWidth = 1;
  const vpx = sunX;
  const vpy = horizon + h * 0.06;
  for (let i = -8; i <= 8; i += 1) {
    ctx.beginPath();
    ctx.moveTo(vpx + i * w * 0.012, vpy);
    ctx.lineTo(vpx + i * w * 0.17, y + h + 4);
    ctx.stroke();
  }
  for (let i = 1; i <= 8; i += 1) {
    const t = (i / 8) ** 1.9;
    const py = vpy + (y + h - vpy) * t;
    ctx.beginPath();
    ctx.moveTo(x, py);
    ctx.lineTo(x + w, py);
    ctx.stroke();
  }
  const refl = ctx.createLinearGradient(0, horizon, 0, y + h);
  refl.addColorStop(0, 'rgba(255,46,88,0.38)');
  refl.addColorStop(1, 'rgba(255,46,88,0)');
  ctx.fillStyle = refl;
  ctx.fillRect(sunX - w * 0.045, horizon + h * 0.07, w * 0.09, h * 0.32);
  ctx.restore();

  const topFade = ctx.createLinearGradient(0, y, 0, y + h * 0.12);
  topFade.addColorStop(0, 'rgba(0,0,0,0.55)');
  topFade.addColorStop(1, 'rgba(0,0,0,0)');
  ctx.fillStyle = topFade;
  ctx.fillRect(x, y, w, h * 0.12);

  const fs = Math.max(8, Math.min(11, w * 0.022));
  ctx.font = `600 ${fs}px "JetBrains Mono", ui-monospace, monospace`;
  ctx.textAlign = 'left';
  ctx.textBaseline = 'bottom';
  ctx.fillStyle = 'rgba(255,255,255,0.76)';
  const halfFrame = w < g.bounds.w * 0.62;
  if (halfFrame) {
    ctx.fillText(frameIndex === 0 ? 'EYE L · 01' : 'EYE R · 01', x + w * 0.045, y + h * 0.93);
    ctx.textAlign = 'right';
    ctx.fillStyle = 'rgba(139,220,255,0.72)';
    ctx.fillText('SBS 3D', x + w * 0.955, y + h * 0.93);
  } else {
    ctx.fillText(frameIndex === 0 ? 'MIDNIGHT CINEMA · REEL 01' : 'MIDNIGHT CINEMA · EYE R', x + w * 0.045, y + h * 0.93);
    ctx.textAlign = 'right';
    ctx.fillStyle = 'rgba(139,220,255,0.72)';
    ctx.fillText(frameIndex === 0 ? '4K HDR · 32 PPD' : '3D SBS · +2.1 PARALLAX', x + w * 0.955, y + h * 0.93);
  }

  const vig = ctx.createRadialGradient(x + w / 2, y + h / 2, Math.min(w, h) * 0.25, x + w / 2, y + h / 2, Math.max(w, h) * 0.72);
  vig.addColorStop(0, 'rgba(0,0,0,0)');
  vig.addColorStop(1, 'rgba(0,0,0,0.5)');
  ctx.fillStyle = vig;
  ctx.fillRect(x, y, w, h);
  ctx.restore();
}

function drawCinema(canvas, state, timeSec) {
  const prepared = prepareCanvas(canvas, ...FALLBACK_CANVAS.cinema);
  if (!prepared) return;
  const { ctx, width: W, height: H } = prepared;
  const s = normalizeCinemaState(state);
  const g = computeCinemaGeometry(s, W, H);
  const t = finiteNumber(timeSec, 0);
  ctx.clearRect(0, 0, W, H);
  const bg = ctx.createLinearGradient(0, 0, 0, H);
  bg.addColorStop(0, '#05050a');
  bg.addColorStop(1, '#080811');
  ctx.fillStyle = bg;
  ctx.fillRect(0, 0, W, H);

  const room = clamp(1 - s.dimming / 5, 0, 1);
  if (room > 0.015) drawCinemaRoom(ctx, g, room);
  if (s.ambientGlow) drawAmbientGlow(ctx, g, t);

  ctx.save();
  const halo = ctx.createRadialGradient(g.centerX, g.centerY, 0, g.centerX, g.centerY, Math.max(g.bounds.w, g.bounds.h) * 0.78);
  halo.addColorStop(0, 'rgba(0,0,0,0.55)');
  halo.addColorStop(1, 'rgba(0,0,0,0)');
  ctx.fillStyle = halo;
  ctx.fillRect(0, 0, W, H);
  ctx.restore();

  ctx.save();
  tracePolygon(ctx, g.outline);
  ctx.clip();
  ctx.fillStyle = '#010207';
  ctx.fillRect(g.bounds.x, g.bounds.y, g.bounds.w, g.bounds.h);
  if (g.aspect.sbs) {
    const gap = Math.max(1, g.bounds.w * 0.004);
    const halfW = (g.bounds.w - gap) / 2;
    drawCinemaFrame(ctx, g, { x: g.bounds.x, y: g.bounds.y, w: halfW, h: g.bounds.h }, t, -0.025, 0);
    drawCinemaFrame(ctx, g, { x: g.bounds.x + halfW + gap, y: g.bounds.y, w: halfW, h: g.bounds.h }, t, 0.025, 1);
    ctx.fillStyle = 'rgba(1,2,7,0.92)';
    ctx.fillRect(g.bounds.x + halfW, g.bounds.y, gap, g.bounds.h);
  } else {
    drawCinemaFrame(ctx, g, g.bounds, t, 0, 0);
  }

  const sheen = ctx.createLinearGradient(g.bounds.x, 0, g.bounds.x + g.bounds.w, 0);
  sheen.addColorStop(0, 'rgba(0,0,0,0.55)');
  sheen.addColorStop(0.16, 'rgba(0,0,0,0.1)');
  sheen.addColorStop(0.44, 'rgba(255,255,255,0.05)');
  sheen.addColorStop(0.52, 'rgba(255,255,255,0)');
  sheen.addColorStop(0.84, 'rgba(0,0,0,0.1)');
  sheen.addColorStop(1, 'rgba(0,0,0,0.55)');
  ctx.fillStyle = sheen;
  ctx.fillRect(g.bounds.x, g.bounds.y, g.bounds.w, g.bounds.h);
  const vert = ctx.createLinearGradient(0, g.bounds.y, 0, g.bounds.y + g.bounds.h);
  vert.addColorStop(0, 'rgba(255,255,255,0.1)');
  vert.addColorStop(0.18, 'rgba(255,255,255,0)');
  vert.addColorStop(0.82, 'rgba(0,0,0,0)');
  vert.addColorStop(1, 'rgba(0,0,0,0.35)');
  ctx.fillStyle = vert;
  ctx.fillRect(g.bounds.x, g.bounds.y, g.bounds.w, g.bounds.h);

  const segs = g.segments;
  for (let i = 1; i < segs.length - 1; i += 2) {
    const seg = segs[i];
    ctx.strokeStyle = 'rgba(255,255,255,0.055)';
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(seg.top.x, seg.top.y);
    ctx.lineTo(seg.bottom.x, seg.bottom.y);
    ctx.stroke();
  }
  for (let row = 1; row < 5; row += 1) {
    const k = row / 5;
    ctx.strokeStyle = 'rgba(255,255,255,0.035)';
    ctx.lineWidth = 1;
    ctx.beginPath();
    segs.forEach((seg, index) => {
      const px = seg.top.x;
      const py = seg.top.y + (seg.bottom.y - seg.top.y) * k;
      if (index === 0) ctx.moveTo(px, py);
      else ctx.lineTo(px, py);
    });
    ctx.stroke();
  }
  ctx.restore();

  ctx.save();
  const rim = ctx.createLinearGradient(g.bounds.x, 0, g.bounds.x + g.bounds.w, 0);
  rim.addColorStop(0, 'rgba(56,189,248,0.95)');
  rim.addColorStop(0.5, 'rgba(255,255,255,0.95)');
  rim.addColorStop(1, 'rgba(255,46,88,0.95)');
  tracePolygon(ctx, g.outline);
  ctx.strokeStyle = rim;
  ctx.lineWidth = 2.4;
  ctx.lineJoin = 'round';
  ctx.shadowColor = 'rgba(255,46,88,0.6)';
  ctx.shadowBlur = 16;
  ctx.stroke();
  ctx.shadowBlur = 0;
  ctx.lineWidth = 1;
  ctx.strokeStyle = 'rgba(255,255,255,0.25)';
  tracePolygon(ctx, g.outline);
  ctx.stroke();
  ctx.beginPath();
  segs.forEach((seg, index) => {
    if (index === 0) ctx.moveTo(seg.top.x, seg.top.y);
    else ctx.lineTo(seg.top.x, seg.top.y);
  });
  ctx.strokeStyle = 'rgba(255,255,255,0.6)';
  ctx.lineWidth = 1.2;
  ctx.stroke();
  ctx.restore();

  if (room > 0.015) {
    ctx.save();
    ctx.globalAlpha = room * 0.5;
    const bounce = ctx.createLinearGradient(0, g.bounds.y + g.bounds.h, 0, g.bounds.y + g.bounds.h + H * 0.16);
    bounce.addColorStop(0, 'rgba(255,46,88,0.24)');
    bounce.addColorStop(1, 'rgba(255,46,88,0)');
    ctx.fillStyle = bounce;
    ctx.fillRect(g.bounds.x - g.bounds.w * 0.08, g.bounds.y + g.bounds.h - 2, g.bounds.w * 1.16, H * 0.16);
    ctx.restore();
  }
}

function drawEq(canvas, state) {
  const prepared = prepareCanvas(canvas, ...FALLBACK_CANVAS.eq);
  if (!prepared) return;
  const { ctx, width: W, height: H } = prepared;
  const s = normalizeCinemaState(state);
  const curve = EQ_CURVES[s.eqId] || EQ_CURVES.spatial;
  ctx.clearRect(0, 0, W, H);
  const pad = { l: 12, r: 12, t: 16, b: 24 };
  const pw = W - pad.l - pad.r;
  const ph = H - pad.t - pad.b;
  const midY = pad.t + ph / 2;

  ctx.save();
  for (const gain of [9, 0, -9]) {
    const y = midY - (gain / 10) * (ph / 2);
    ctx.strokeStyle = gain === 0 ? 'rgba(255,255,255,0.18)' : 'rgba(255,255,255,0.07)';
    ctx.setLineDash(gain === 0 ? [] : [3, 5]);
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(pad.l, y);
    ctx.lineTo(pad.l + pw, y);
    ctx.stroke();
  }
  ctx.setLineDash([]);

  const samples = sampleEqCurve(curve, 56);
  const pts = samples.map((pt) => ({
    x: pad.l + pt.t * pw,
    y: midY - clamp(pt.gain / 10, -1, 1) * (ph / 2),
    gain: pt.gain,
    freq: pt.freq,
  }));
  const [c1, c2] = curve.colors;
  const lineGrad = ctx.createLinearGradient(pad.l, 0, pad.l + pw, 0);
  lineGrad.addColorStop(0, c1);
  lineGrad.addColorStop(1, c2);
  const area = ctx.createLinearGradient(0, pad.t, 0, pad.t + ph);
  area.addColorStop(0, hexToRgba(c1, 0.32));
  area.addColorStop(0.55, hexToRgba(c2, 0.12));
  area.addColorStop(1, 'rgba(0,0,0,0)');

  ctx.beginPath();
  ctx.moveTo(pts[0].x, pad.t + ph);
  pts.forEach((p) => ctx.lineTo(p.x, p.y));
  ctx.lineTo(pts[pts.length - 1].x, pad.t + ph);
  ctx.closePath();
  ctx.fillStyle = area;
  ctx.fill();

  ctx.beginPath();
  pts.forEach((p, index) => {
    if (index === 0) ctx.moveTo(p.x, p.y);
    else ctx.lineTo(p.x, p.y);
  });
  ctx.strokeStyle = lineGrad;
  ctx.lineWidth = 2.4;
  ctx.lineJoin = 'round';
  ctx.lineCap = 'round';
  ctx.shadowColor = hexToRgba(c2, 0.8);
  ctx.shadowBlur = 14;
  ctx.stroke();
  ctx.shadowBlur = 0;

  const fMin = curve.frequencies[0];
  const fMax = curve.frequencies[curve.frequencies.length - 1];
  curve.frequencies.forEach((freq, index) => {
    const t = Math.log(freq / fMin) / Math.log(fMax / fMin);
    const x = pad.l + t * pw;
    const y = midY - clamp(curve.gains[index] / 10, -1, 1) * (ph / 2);
    ctx.beginPath();
    ctx.arc(x, y, 3, 0, TAU);
    ctx.fillStyle = '#080811';
    ctx.fill();
    ctx.strokeStyle = c2;
    ctx.lineWidth = 1.6;
    ctx.stroke();
  });

  ctx.font = '600 9px "JetBrains Mono", ui-monospace, monospace';
  ctx.fillStyle = 'rgba(163,159,176,0.8)';
  ctx.textBaseline = 'top';
  for (const [freq, label] of [[32, '32'], [250, '250'], [1000, '1k'], [4000, '4k'], [16000, '16k']]) {
    const t = Math.log(freq / fMin) / Math.log(fMax / fMin);
    const x = pad.l + t * pw;
    ctx.textAlign = freq === fMin ? 'left' : freq === fMax ? 'right' : 'center';
    ctx.fillText(label, x, pad.t + ph + 7);
  }
  ctx.restore();
}

function drawPrism(ctx, x, y, size, rgb, alpha, glow) {
  ctx.save();
  ctx.globalAlpha = clamp(alpha, 0, 1);
  if (glow) {
    ctx.globalCompositeOperation = 'lighter';
    const halo = ctx.createRadialGradient(x, y, 0, x, y, size * 2.6);
    halo.addColorStop(0, `rgba(${rgb},0.42)`);
    halo.addColorStop(0.45, `rgba(${rgb},0.14)`);
    halo.addColorStop(1, `rgba(${rgb},0)`);
    ctx.fillStyle = halo;
    ctx.beginPath();
    ctx.arc(x, y, size * 2.6, 0, TAU);
    ctx.fill();
    ctx.globalCompositeOperation = 'source-over';
  }
  const tipX = x + size * 1.02;
  const backX = x - size * 0.68;
  const shoulderX = x - size * 0.18;
  ctx.beginPath();
  ctx.moveTo(tipX, y);
  ctx.lineTo(shoulderX, y - size * 0.76);
  ctx.lineTo(backX, y - size * 0.5);
  ctx.lineTo(x - size * 0.24, y);
  ctx.lineTo(backX, y + size * 0.5);
  ctx.lineTo(shoulderX, y + size * 0.76);
  ctx.closePath();
  const fill = ctx.createLinearGradient(backX, y - size, tipX, y + size);
  fill.addColorStop(0, `rgba(${rgb},0.36)`);
  fill.addColorStop(0.5, 'rgba(255,255,255,0.95)');
  fill.addColorStop(1, `rgba(${rgb},0.95)`);
  ctx.fillStyle = fill;
  ctx.fill();
  ctx.strokeStyle = 'rgba(255,255,255,0.92)';
  ctx.lineWidth = 1.2;
  ctx.lineJoin = 'round';
  ctx.stroke();
  ctx.beginPath();
  ctx.moveTo(shoulderX, y - size * 0.76);
  ctx.lineTo(x - size * 0.24, y);
  ctx.lineTo(shoulderX, y + size * 0.76);
  ctx.strokeStyle = 'rgba(255,255,255,0.55)';
  ctx.lineWidth = 1;
  ctx.stroke();
  ctx.beginPath();
  ctx.moveTo(x - size * 0.24, y);
  ctx.lineTo(tipX, y);
  ctx.strokeStyle = `rgba(${rgb},0.9)`;
  ctx.lineWidth = 1.4;
  ctx.stroke();
  ctx.restore();
}

function drawMotion(canvas, state, timeSec) {
  const prepared = prepareCanvas(canvas, ...FALLBACK_CANVAS.motion);
  if (!prepared) return;
  const { ctx, width: W, height: H } = prepared;
  const s = normalizeGamingState(state);
  const clock = finiteNumber(timeSec, 0);
  const t = s.slowMotion ? clock * 0.2 : clock;
  ctx.clearRect(0, 0, W, H);

  const bg = ctx.createLinearGradient(0, 0, 0, H);
  bg.addColorStop(0, '#060711');
  bg.addColorStop(1, '#090a16');
  ctx.fillStyle = bg;
  ctx.fillRect(0, 0, W, H);
  ctx.save();
  ctx.strokeStyle = 'rgba(255,255,255,0.03)';
  ctx.lineWidth = 1;
  for (let x = 0; x <= W; x += 48) {
    ctx.beginPath();
    ctx.moveTo(x, 0);
    ctx.lineTo(x, H);
    ctx.stroke();
  }
  for (let y = 0; y <= H; y += 48) {
    ctx.beginPath();
    ctx.moveTo(0, y);
    ctx.lineTo(W, y);
    ctx.stroke();
  }
  ctx.restore();

  const padX = 18;
  const padTop = 16;
  const gap = 14;
  const laneH = (H - padTop * 2 - gap) / 2;
  const speed = 0.72;
  const lanes = [
    { track: MOTION_TRACKS[0], y: padTop, ghost: false, accent: '#38bdf8', rgb: '56,189,248', sub: 'Smooth pursuit · 1 frame = 8.33 ms' },
    { track: MOTION_TRACKS[1], y: padTop + laneH + gap, ghost: true, accent: '#ff2e58', rgb: '255,46,88', sub: 'Double-step judder · 1 frame = 16.67 ms' },
  ];

  for (const lane of lanes) {
    const lx = padX;
    const ly = lane.y;
    const lw = W - padX * 2;
    const lh = laneH;
    ctx.save();
    roundRectPath(ctx, lx, ly, lw, lh, 14);
    ctx.fillStyle = 'rgba(10,11,20,0.9)';
    ctx.fill();
    ctx.strokeStyle = `rgba(${lane.rgb},0.26)`;
    ctx.lineWidth = 1;
    ctx.stroke();
    roundRectPath(ctx, lx, ly, lw, lh, 14);
    ctx.clip();

    for (let i = 0; i < 16; i += 1) {
      const phase = wrap01(i / 16 + t * speed * (lane.ghost ? 0.9 : 1.05));
      const px = lx + phase * lw;
      ctx.strokeStyle = i % 2 ? `rgba(${lane.rgb},0.08)` : 'rgba(255,255,255,0.045)';
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(px, ly + 34);
      ctx.lineTo(px - 26, ly + lh - 30);
      ctx.stroke();
    }

    const labelSize = Math.max(10, Math.min(13, lw * 0.015));
    ctx.font = `700 ${labelSize}px "JetBrains Mono", ui-monospace, monospace`;
    ctx.textBaseline = 'top';
    ctx.textAlign = 'left';
    ctx.fillStyle = lane.accent;
    ctx.fillText(`${lane.track.label} TRACK`, lx + 16, ly + 13);
    ctx.fillStyle = 'rgba(163,159,176,0.88)';
    ctx.font = `600 ${Math.max(9, labelSize - 2)}px "JetBrains Mono", ui-monospace, monospace`;
    ctx.textAlign = 'right';
    ctx.fillText(lane.ghost ? '16.67 ms / frame' : '8.33 ms / frame', lx + lw - 16, ly + 14);

    const trackX = lx + 34;
    const trackRight = lx + lw - 34;
    const trackW = trackRight - trackX;
    const trackY = ly + lh * 0.5 + 2;

    ctx.strokeStyle = 'rgba(255,255,255,0.09)';
    ctx.lineWidth = 1;
    ctx.setLineDash([4, 6]);
    ctx.beginPath();
    ctx.moveTo(trackX, trackY);
    ctx.lineTo(trackRight, trackY);
    ctx.stroke();
    ctx.setLineDash([]);

    for (let i = 0; i < 10; i += 1) {
      const phase = wrap01(i / 10 - t * speed * 1.2);
      const cx = trackX + phase * trackW;
      const size = 7;
      ctx.strokeStyle = `rgba(${lane.rgb},0.22)`;
      ctx.lineWidth = 1.6;
      ctx.beginPath();
      ctx.moveTo(cx - size, trackY - size);
      ctx.lineTo(cx, trackY);
      ctx.lineTo(cx - size, trackY + size);
      ctx.stroke();
    }

    const sample = samplePursuit(t, lane.track.hz, { speed });
    const heldX = trackX + sample.position * trackW;
    const prismSize = Math.max(18, Math.min(30, lh * 0.19));

    if (lane.ghost) {
      for (let k = 1; k <= 3; k += 1) {
        const prev = samplePursuit(t - k / lane.track.hz, lane.track.hz, { speed });
        const gx = trackX + prev.position * trackW;
        if (Math.abs(gx - heldX) < trackW * 0.45) {
          ctx.fillStyle = `rgba(${lane.rgb},${(0.05 + 0.035 * (4 - k)).toFixed(3)})`;
          roundRectPath(ctx, Math.min(gx, heldX), trackY - prismSize * 0.42, Math.abs(heldX - gx), prismSize * 0.84, 6);
          ctx.fill();
          drawPrism(ctx, gx, trackY, prismSize, lane.rgb, 0.14 + 0.07 * (4 - k), false);
        }
      }
    } else {
      for (let k = 1; k <= 4; k += 1) {
        const prev = samplePursuit(t - k / (lane.track.hz * 2), lane.track.hz, { speed });
        const gx = trackX + prev.position * trackW;
        if (Math.abs(gx - heldX) < trackW * 0.2) {
          ctx.strokeStyle = `rgba(${lane.rgb},${(0.34 - k * 0.07).toFixed(3)})`;
          ctx.lineWidth = Math.max(0.6, 2 - k * 0.3);
          ctx.lineCap = 'round';
          ctx.beginPath();
          ctx.moveTo(gx, trackY);
          ctx.lineTo(heldX - prismSize * 0.4, trackY);
          ctx.stroke();
        }
      }
    }
    drawPrism(ctx, heldX, trackY, prismSize, lane.rgb, 1, true);

    const railY = ly + lh - 24;
    const msSpan = 560;
    const frameSpacing = (trackW * (1000 / lane.track.hz)) / msSpan;
    ctx.strokeStyle = 'rgba(255,255,255,0.16)';
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(trackX, railY);
    ctx.lineTo(trackRight, railY);
    ctx.stroke();
    const scroll = (t * 1000 * speed * 0.6) % frameSpacing;
    for (let x = trackRight - scroll; x >= trackX; x -= frameSpacing) {
      const active = Math.abs(x - heldX) < frameSpacing * 0.5;
      ctx.strokeStyle = active ? lane.accent : `rgba(${lane.rgb},0.5)`;
      ctx.lineWidth = active ? 2 : 1.2;
      ctx.beginPath();
      ctx.moveTo(x, railY - (active ? 7 : 4));
      ctx.lineTo(x, railY + 3);
      ctx.stroke();
    }
    ctx.fillStyle = lane.accent;
    ctx.beginPath();
    ctx.arc(heldX, railY, 2.4, 0, TAU);
    ctx.fill();

    ctx.font = '600 9px "JetBrains Mono", ui-monospace, monospace';
    ctx.textAlign = 'left';
    ctx.textBaseline = 'bottom';
    ctx.fillStyle = `rgba(${lane.rgb},0.8)`;
    const compactLane = lw < 460;
    if (compactLane) {
      ctx.fillText(lane.ghost ? '16.67 ms · 60Hz' : '8.33 ms · 120Hz', lx + 16, ly + lh - 8);
    } else {
      ctx.fillText(lane.ghost ? '16.67 ms' : '8.33 ms', lx + 16, ly + lh - 8);
      ctx.fillStyle = 'rgba(163,159,176,0.72)';
      ctx.textAlign = 'right';
      ctx.fillText(lane.sub, lx + lw - 16, ly + lh - 8);
    }
    ctx.restore();
  }
}

function drawHud(canvas, state, timeSec) {
  const prepared = prepareCanvas(canvas, ...FALLBACK_CANVAS.hud);
  if (!prepared) return;
  const { ctx, width: W, height: H } = prepared;
  const s = normalizeGamingState(state);
  const source = GAMING_SOURCE_BY_ID[s.sourceId];
  const colorDef = HUD_COLOR_BY_ID[s.hudColor];
  const color = colorDef.hex;
  const rgbParts = hexToRgba(color, 1).match(/\d+/g) || ['255', '46', '88'];
  const rgb = rgbParts.slice(0, 3).join(',');
  const t = finiteNumber(timeSec, 0);
  ctx.clearRect(0, 0, W, H);

  const bg = ctx.createLinearGradient(0, 0, 0, H);
  bg.addColorStop(0, '#070818');
  bg.addColorStop(0.55, '#0d0a20');
  bg.addColorStop(1, '#04040b');
  ctx.fillStyle = bg;
  ctx.fillRect(0, 0, W, H);

  const vx = W * 0.5 + Math.sin(t * 0.6) * W * 0.025;
  const vy = H * 0.5;
  ctx.save();
  for (let i = 0; i < 7; i += 1) {
    const depth = wrap01(i / 7 + (t * 0.16) % 1);
    const sz = 0.08 + depth * 0.85;
    const rw = W * 0.58 * sz;
    const rh = H * 0.68 * sz;
    const alpha = 0.06 + depth * 0.16;
    ctx.strokeStyle = i % 2 === 0 ? `rgba(${rgb},${alpha.toFixed(3)})` : `rgba(167,139,250,${alpha.toFixed(3)})`;
    ctx.lineWidth = 1 + depth * 1.4;
    roundRectPath(ctx, vx - rw / 2, vy - rh / 2, rw, rh, 8 + depth * 14);
    ctx.stroke();
  }
  const vg = ctx.createRadialGradient(vx, vy, 0, vx, vy, W * 0.45);
  vg.addColorStop(0, `rgba(${rgb},0.2)`);
  vg.addColorStop(1, 'rgba(0,0,0,0)');
  ctx.fillStyle = vg;
  ctx.fillRect(0, 0, W, H);

  const droneX = W * 0.5 + Math.sin(t * 0.9) * W * 0.22;
  const droneY = H * 0.46 + Math.cos(t * 1.3) * H * 0.1;
  ctx.fillStyle = 'rgba(255,255,255,0.08)';
  ctx.beginPath();
  ctx.arc(droneX, droneY, H * 0.09, 0, TAU);
  ctx.fill();
  ctx.strokeStyle = 'rgba(255,255,255,0.5)';
  ctx.lineWidth = 1.5;
  ctx.beginPath();
  ctx.arc(droneX, droneY, H * 0.055, 0, TAU);
  ctx.stroke();
  ctx.fillStyle = 'rgba(255,46,88,0.85)';
  ctx.beginPath();
  ctx.arc(droneX, droneY, H * 0.014, 0, TAU);
  ctx.fill();
  ctx.restore();

  ctx.save();
  ctx.globalAlpha = 0.1;
  ctx.fillStyle = '#000';
  for (let y = 0; y < H; y += 4) ctx.fillRect(0, y, W, 1);
  ctx.restore();
  const vig = ctx.createRadialGradient(vx, vy, Math.min(W, H) * 0.3, vx, vy, Math.max(W, H) * 0.72);
  vig.addColorStop(0, 'rgba(0,0,0,0)');
  vig.addColorStop(1, 'rgba(2,2,8,0.78)');
  ctx.fillStyle = vig;
  ctx.fillRect(0, 0, W, H);

  if (s.crosshairHud) {
    const size = Math.max(26, Math.min(W, H) * 0.2);
    const geom = crosshairGeometry(s.crosshairStyle, vx, vy, size, { strokeWidth: Math.max(1.6, size * 0.075) });
    ctx.save();
    ctx.globalCompositeOperation = 'lighter';
    ctx.strokeStyle = hexToRgba(color, 0.3);
    ctx.lineWidth = 1.2;
    const bs = size * 1.15;
    const bl = size * 0.22;
    for (const [sx, sy] of [[-1, -1], [1, -1], [-1, 1], [1, 1]]) {
      ctx.beginPath();
      ctx.moveTo(vx + sx * bs, vy + sy * (bs - bl));
      ctx.lineTo(vx + sx * bs, vy + sy * bs);
      ctx.lineTo(vx + sx * (bs - bl), vy + sy * bs);
      ctx.stroke();
    }
    ctx.shadowColor = color;
    ctx.shadowBlur = size * 0.3;
    ctx.strokeStyle = color;
    ctx.fillStyle = color;
    ctx.lineCap = 'round';
    for (const c of geom.circles) {
      ctx.globalAlpha = c.fill ? 1 : clamp(c.weight ?? 1, 0.2, 1);
      ctx.lineWidth = geom.strokeWidth * (c.weight ?? 1);
      ctx.beginPath();
      ctx.arc(c.cx, c.cy, c.r, 0, TAU);
      if (c.fill) ctx.fill();
      else ctx.stroke();
    }
    ctx.globalAlpha = 1;
    for (const l of geom.lines) {
      ctx.lineWidth = geom.strokeWidth * (l.weight ?? 1);
      ctx.beginPath();
      ctx.moveTo(l.x1, l.y1);
      ctx.lineTo(l.x2, l.y2);
      ctx.stroke();
    }
    for (const d of geom.dots) {
      ctx.beginPath();
      ctx.arc(d.cx, d.cy, d.r, 0, TAU);
      ctx.fill();
    }
    ctx.shadowBlur = 0;
    ctx.fillStyle = 'rgba(255,255,255,0.92)';
    ctx.beginPath();
    ctx.arc(vx, vy, Math.max(1.2, size * 0.035), 0, TAU);
    ctx.fill();
    ctx.restore();
  }

  if (s.fpsOverlay) {
    const pad = 12;
    const x = pad;
    const y = pad;
    const bw = Math.min(164, W * 0.44);
    const bh = 52;
    ctx.save();
    roundRectPath(ctx, x, y, bw, bh, 10);
    ctx.fillStyle = 'rgba(5,5,10,0.66)';
    ctx.fill();
    ctx.strokeStyle = hexToRgba(color, 0.45);
    ctx.lineWidth = 1;
    ctx.stroke();
    ctx.fillStyle = hexToRgba(color, 0.95);
    ctx.fillRect(x + 10, y + 10, 3, bh - 20);
    ctx.textAlign = 'left';
    ctx.textBaseline = 'top';
    ctx.font = '700 9px "JetBrains Mono", ui-monospace, monospace';
    ctx.fillStyle = 'rgba(163,159,176,0.9)';
    ctx.fillText('FPS · ADDITIVE HUD', x + 20, y + 9);
    ctx.font = `800 ${Math.round(Math.min(24, bh * 0.46))}px "Space Grotesk", "Inter", sans-serif`;
    ctx.fillStyle = '#f8f6fb';
    ctx.fillText(`${source.hz}`, x + 20, y + 20);
    const numW = ctx.measureText(`${source.hz}`).width;
    ctx.font = '600 9px "JetBrains Mono", ui-monospace, monospace';
    ctx.fillStyle = hexToRgba(color, 0.9);
    ctx.fillText(`FPS · ${frameCadenceMs(source.hz).toFixed(2)} ms`, x + 28 + numW, y + 31);
    ctx.restore();
  }

  const tag = s.lowLatencyMode ? 'X1S · 3 ms MTP' : 'X1S · LOW LATENCY OFF';
  ctx.save();
  ctx.font = '700 9px "JetBrains Mono", ui-monospace, monospace';
  ctx.textAlign = 'right';
  ctx.textBaseline = 'top';
  const tw = ctx.measureText(tag).width + 20;
  roundRectPath(ctx, W - 12 - tw, 12, tw, 24, 12);
  ctx.fillStyle = 'rgba(5,5,10,0.66)';
  ctx.fill();
  ctx.strokeStyle = s.lowLatencyMode ? 'rgba(245,196,81,0.5)' : 'rgba(255,255,255,0.2)';
  ctx.lineWidth = 1;
  ctx.stroke();
  ctx.fillStyle = s.lowLatencyMode ? '#f5c451' : 'rgba(163,159,176,0.9)';
  ctx.fillText(tag, W - 22, 20);
  ctx.restore();

  ctx.save();
  ctx.font = '600 9px "JetBrains Mono", ui-monospace, monospace';
  ctx.textAlign = 'left';
  ctx.textBaseline = 'bottom';
  ctx.fillStyle = 'rgba(248,246,251,0.62)';
  ctx.fillText(`${source.device} · ${source.resolution} · ${source.hz}Hz`, 14, H - 12);
  ctx.textAlign = 'right';
  ctx.fillStyle = hexToRgba(color, 0.85);
  const styleLabel = CROSSHAIR_STYLES.find((item) => item.id === s.crosshairStyle)?.label || 'Dot';
  ctx.fillText(`${styleLabel} · ${colorDef.label} · additive`, W - 14, H - 12);
  ctx.restore();
}

// ---------------------------------------------------------------------------
// DOM markup builders
// ---------------------------------------------------------------------------

function escapeHtml(value) {
  return String(value).replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]));
}

function cinemaPreviewWidth(s) {
  return (1.5 + ((s.screenSize - 100) / 200) * 1.5).toFixed(2);
}

function rangeField({ key, label, min, max, step, value, output, scale, hint }) {
  return `
    <label class="exp-field">
      <span class="exp-field-top">
        <span class="exp-field-label">${escapeHtml(label)}</span>
        <output class="exp-field-value" data-cinema-output="${key}">${escapeHtml(output)}</output>
      </span>
      <input class="exp-range" type="range" data-cinema-slider="${key}" min="${min}" max="${max}" step="${step}" value="${value}" aria-label="${escapeHtml(label)}" />
      <span class="exp-field-scale" aria-hidden="true"><span>${escapeHtml(scale[0])}</span><span>${escapeHtml(scale[1])}</span></span>
      <span class="exp-field-hint">${escapeHtml(hint)}</span>
    </label>`;
}

function switchButton({ family, key, checked, label }) {
  return `<button type="button" class="exp-switch${checked ? ' is-on' : ''}" role="switch" aria-checked="${checked ? 'true' : 'false'}" data-${family}-toggle="${key}" aria-label="${escapeHtml(label)}"><span class="exp-switch-knob"></span></button>`;
}

function buildCinemaMarkup(cs) {
  const aspect = cinemaAspect(cs.aspectId);
  const eq = EQ_CURVES[cs.eqId] || EQ_CURVES.spatial;
  const aspectButtons = CINEMA_ASPECTS.map(
    (item) => `
      <button type="button" class="exp-pill exp-pill--aspect${item.id === cs.aspectId ? ' is-active' : ''}" data-cinema-aspect="${escapeHtml(item.id)}" aria-pressed="${item.id === cs.aspectId ? 'true' : 'false'}" aria-label="${escapeHtml(item.label)}" title="${escapeHtml(item.blurb)}">
        <b>${escapeHtml(item.short)}</b>
        <small>${escapeHtml(item.tag)}</small>
      </button>`,
  ).join('');
  const eqButtons = Object.values(EQ_CURVES)
    .map(
      (curve) => `
      <button type="button" class="exp-pill exp-pill--eq${curve.id === cs.eqId ? ' is-active' : ''}" data-cinema-eq="${escapeHtml(curve.id)}" aria-pressed="${curve.id === cs.eqId ? 'true' : 'false'}" title="${escapeHtml(curve.blurb)}">
        <b>${escapeHtml(curve.label)}</b>
      </button>`,
    )
    .join('');

  return `
  <article class="exp-lab exp-lab--cinema" data-lab="cinema" aria-labelledby="exp-cinema-title">
    <div class="exp-lab-head">
      <div class="exp-lab-title">
        <p class="exp-kicker"><span class="exp-kicker-dot" aria-hidden="true"></span>LAB 01 · IMAX CINEMA</p>
        <h3 id="exp-cinema-title">Bend the screen <span class="exp-grad exp-grad--crimson">around your eyes.</span></h3>
        <p class="exp-lede">Drag a slider and watch the theater re-project live. Every pixel of the curved Micro-OLED canvas responds instantly — curvature, scale, aspect, dimming and the ambient light spilling into the room.</p>
      </div>
      <div class="exp-head-badges" aria-hidden="true">
        <span class="exp-badge">90 Hz</span>
        <span class="exp-badge">70° FOV</span>
        <span class="exp-badge">Bose spatial</span>
      </div>
    </div>
    <div class="exp-lab-body exp-lab-body--cinema">
      <div class="exp-stage-col">
        <div class="exp-canvas-card exp-cinema-card">
          <canvas class="exp-canvas exp-canvas--cinema" data-exp-canvas="cinema" role="img" aria-label="Perspective-curved virtual cinema screen reacting live to virtual screen size, curvature, aspect ratio, electrochromic dimming and ambient glow"></canvas>
          <div class="exp-stage-chips" aria-hidden="true">
            <span class="exp-chip exp-chip--crimson" data-cinema-chip="size">${cs.screenSize}"</span>
            <span class="exp-chip" data-cinema-chip="aspect">${escapeHtml(aspect.short)}</span>
            <span class="exp-chip" data-cinema-chip="curve">${cs.curvatureDeg}° curve</span>
            <span class="exp-chip exp-chip--dim" data-cinema-chip="dim">Dim ${cs.dimming}/5</span>
          </div>
          <div class="exp-stage-foot">
            <span class="exp-foot-item"><b data-cinema-readout="fov">70°</b> FOV window</span>
            <span class="exp-foot-item"><b data-cinema-readout="width">${cinemaPreviewWidth(cs)} m</b> virtual width</span>
            <span class="exp-foot-item"><b data-cinema-readout="ppd">32</b> PPD density</span>
            <span class="exp-foot-item"><b data-cinema-readout="dim">${cs.dimming}/5</b> electrochromic</span>
          </div>
        </div>
        <div class="exp-eq-panel">
          <div class="exp-panel-head">
            <span class="exp-panel-label">BOSE OPEN-EAR EQ</span>
            <span class="exp-panel-meta" data-cinema-eq-label>${escapeHtml(eq.label)} · ${escapeHtml(eq.blurb)}</span>
          </div>
          <div class="exp-eq-body">
            <canvas class="exp-canvas exp-canvas--eq" data-exp-canvas="eq" role="img" aria-label="Bose open-ear equalizer curve visualizer for the selected Spatial, Cinema Bass or Voice Clarity profile"></canvas>
            <div class="exp-pills exp-pills--eq" role="group" aria-label="Bose EQ profile">${eqButtons}</div>
          </div>
        </div>
      </div>
      <div class="exp-controls">
        <div class="exp-control-group">
          <div class="exp-group-head">
            <span class="exp-panel-label">THEATER OPTICS</span>
            <span class="exp-group-hint">Live canvas</span>
          </div>
          ${rangeField({
            key: 'screenSize',
            label: 'Virtual Screen Size',
            min: 100,
            max: 300,
            step: 5,
            value: cs.screenSize,
            output: `${cs.screenSize}"`,
            scale: ['100"', '300"'],
            hint: 'Pocket theater to a 300-inch IMAX wall.',
          })}
          ${rangeField({
            key: 'curvatureDeg',
            label: 'Screen Curvature',
            min: 0,
            max: 50,
            step: 1,
            value: cs.curvatureDeg,
            output: `${cs.curvatureDeg}°`,
            scale: ['0° flat', '50° wrap'],
            hint: 'Cylindrical arc wrapped around the eye point.',
          })}
          ${rangeField({
            key: 'dimming',
            label: 'Electrochromic Dimming',
            min: 0,
            max: 5,
            step: 1,
            value: cs.dimming,
            output: `${cs.dimming}/5 · ${dimLabel(cs.dimming)}`,
            scale: ['0 clear', '5 blackout'],
            hint: 'Level 0 lets the room through; level 5 is full cinema blackout.',
          })}
        </div>
        <div class="exp-control-group">
          <div class="exp-group-head">
            <span class="exp-panel-label">ASPECT RATIO</span>
            <span class="exp-group-hint" data-cinema-aspect-label>${escapeHtml(aspect.label)}</span>
          </div>
          <div class="exp-pills exp-pills--aspect" role="group" aria-label="Aspect ratio">${aspectButtons}</div>
        </div>
        <div class="exp-toggle-row">
          <div class="exp-toggle-copy">
            <span class="exp-toggle-title">Ambient Reactive Glow</span>
            <span class="exp-toggle-sub">Spills the film palette into the dark around the screen.</span>
          </div>
          ${switchButton({ family: 'cinema', key: 'ambientGlow', checked: cs.ambientGlow, label: 'Ambient Reactive Glow' })}
        </div>
        <div class="exp-apply-row">
          <button type="button" class="btn btn-primary exp-apply-btn" data-exp-apply="cinema">
            <span>Apply to Live Simulator</span><span class="exp-apply-arrow" aria-hidden="true">→</span>
          </button>
          <p class="exp-apply-note" data-exp-status="cinema" role="status" aria-live="polite">Syncs IMAX Cinema mode, dimming, Bose EQ, curvature and aspect into the live stage.</p>
        </div>
        <ul class="exp-plan" data-exp-plan="cinema" aria-label="Protocol commands sent when applying the cinema rig"></ul>
      </div>
    </div>
  </article>`;
}

function buildGamingMarkup(gs) {
  const source = GAMING_SOURCE_BY_ID[gs.sourceId];
  const style = CROSSHAIR_STYLES.find((item) => item.id === gs.crosshairStyle) || CROSSHAIR_STYLES[0];
  const color = HUD_COLOR_BY_ID[gs.hudColor] || HUD_COLORS[0];
  const sourceButtons = GAMING_SOURCES.map(
    (item) => `
      <button type="button" class="exp-source${item.id === gs.sourceId ? ' is-active' : ''}" data-gaming-source="${escapeHtml(item.id)}" aria-pressed="${item.id === gs.sourceId ? 'true' : 'false'}">
        <span class="exp-source-glyph" aria-hidden="true">${escapeHtml(item.glyph)}</span>
        <span class="exp-source-text"><b>${escapeHtml(item.label)}</b><small>${escapeHtml(item.link)} · ${escapeHtml(item.status)}</small></span>
        <span class="exp-source-signal" aria-hidden="true"></span>
      </button>`,
  ).join('');
  const styleButtons = CROSSHAIR_STYLES.map(
    (item) => `
      <button type="button" class="exp-pill exp-pill--hud${item.id === gs.crosshairStyle ? ' is-active' : ''}" data-hud-style="${escapeHtml(item.id)}" aria-pressed="${item.id === gs.crosshairStyle ? 'true' : 'false'}" title="${escapeHtml(item.blurb)}">
        <b>${escapeHtml(item.label)}</b>
      </button>`,
  ).join('');
  const swatches = HUD_COLORS.map(
    (item) => `
      <button type="button" class="exp-swatch exp-swatch--${escapeHtml(item.id)}${item.id === gs.hudColor ? ' is-active' : ''}" data-hud-color="${escapeHtml(item.id)}" aria-pressed="${item.id === gs.hudColor ? 'true' : 'false'}" aria-label="${escapeHtml(item.label)} crosshair color" title="${escapeHtml(item.label)}"><span aria-hidden="true"></span></button>`,
  ).join('');

  return `
  <article class="exp-lab exp-lab--gaming" data-lab="gaming" aria-labelledby="exp-gaming-title">
    <div class="exp-lab-head">
      <div class="exp-lab-title">
        <p class="exp-kicker exp-kicker--cyan"><span class="exp-kicker-dot" aria-hidden="true"></span>LAB 02 · 120Hz HYPER GAMING</p>
        <h3 id="exp-gaming-title">Twice the cadence. <span class="exp-grad exp-grad--cyan">Zero smear.</span></h3>
        <p class="exp-lede">Race the prism on dual motion tracks, switch USB-C DP-In sources, then build an additive-optics reticle from pure light. 8.33 ms frame holds vs 16.67 ms double-steps — with X1S 3 ms MTP reprojection on top.</p>
      </div>
      <div class="exp-head-badges" aria-hidden="true">
        <span class="exp-badge exp-badge--cyan">120 Hz</span>
        <span class="exp-badge exp-badge--gold">X1S · 3 ms MTP</span>
        <span class="exp-badge">USB-C DP-In</span>
      </div>
    </div>
    <div class="exp-lab-body exp-lab-body--gaming">
      <div class="exp-stage-col">
        <div class="exp-canvas-card exp-motion-card">
          <canvas class="exp-canvas exp-canvas--motion" data-exp-canvas="motion" role="img" aria-label="Dual-track motion clarity comparator: a prism pursuit animated at 120Hz with 8.33 millisecond frame cadence versus 60Hz with 16.67 millisecond cadence and ghosting"></canvas>
          <div class="exp-stage-foot exp-stage-foot--motion">
            <span class="exp-mtp-badge"><i aria-hidden="true"></i>X1S · 3 ms MTP</span>
            <span class="exp-foot-item"><b>8.33 ms</b> 120Hz cadence</span>
            <span class="exp-foot-item"><b>16.67 ms</b> 60Hz cadence</span>
            <button type="button" class="exp-mini-toggle" data-gaming-toggle="slowMotion" aria-pressed="false">Slow-mo ×0.2</button>
          </div>
        </div>
        <div class="exp-source-panel">
          <div class="exp-panel-head">
            <span class="exp-panel-label">ACTIVE DP-IN SOURCE</span>
            <span class="exp-panel-meta" data-source-stat="status">${escapeHtml(source.status)}</span>
          </div>
          <div class="exp-source-stats">
            <div class="exp-stat"><span>Signal</span><b data-source-stat="signal">${escapeHtml(source.resolution)} · ${source.hz} Hz</b></div>
            <div class="exp-stat"><span>Frame cadence</span><b data-source-stat="cadence">${frameCadenceMs(source.hz).toFixed(2)} ms</b></div>
            <div class="exp-stat"><span>Link</span><b data-source-stat="link">${escapeHtml(source.link)}</b></div>
            <div class="exp-stat"><span>Reprojection</span><b data-source-stat="latency">3 ms MTP</b></div>
          </div>
          <p class="exp-source-note" data-source-stat="note">${escapeHtml(source.note)}</p>
        </div>
      </div>
      <div class="exp-controls">
        <div class="exp-control-group">
          <div class="exp-group-head">
            <span class="exp-panel-label">USB-C DP-IN SOURCE</span>
            <span class="exp-group-hint">Pick a feed</span>
          </div>
          <div class="exp-source-list" role="group" aria-label="USB-C DP-In source">${sourceButtons}</div>
        </div>
        <div class="exp-control-group exp-hud-builder">
          <div class="exp-group-head">
            <span class="exp-panel-label">ADDITIVE-OPTICS HUD BUILDER</span>
            <span class="exp-group-hint" data-hud-label>${escapeHtml(style.label)} · ${escapeHtml(color.label)}</span>
          </div>
          <div class="exp-hud-stage">
            <canvas class="exp-canvas exp-canvas--hud" data-exp-canvas="hud" role="img" aria-label="Live preview of the additive-optics crosshair, FPS counter and selected HUD color over a neon game scene"></canvas>
          </div>
          <div class="exp-subgroup">
            <span class="exp-sub-label">Reticle</span>
            <div class="exp-pills exp-pills--hud" role="group" aria-label="Crosshair style">${styleButtons}</div>
          </div>
          <div class="exp-subgroup exp-subgroup--split">
            <div>
              <span class="exp-sub-label">Photon color</span>
              <div class="exp-swatches" role="group" aria-label="HUD color">${swatches}</div>
            </div>
            <div class="exp-hud-toggles">
              <div class="exp-toggle-row exp-toggle-row--compact">
                <span class="exp-toggle-title">Crosshair HUD</span>
                ${switchButton({ family: 'gaming', key: 'crosshairHud', checked: gs.crosshairHud, label: 'Crosshair HUD' })}
              </div>
              <div class="exp-toggle-row exp-toggle-row--compact">
                <span class="exp-toggle-title">FPS counter</span>
                ${switchButton({ family: 'gaming', key: 'fpsOverlay', checked: gs.fpsOverlay, label: 'FPS counter' })}
              </div>
              <div class="exp-toggle-row exp-toggle-row--compact">
                <span class="exp-toggle-title">X1S low latency</span>
                ${switchButton({ family: 'gaming', key: 'lowLatencyMode', checked: gs.lowLatencyMode, label: 'X1S low latency' })}
              </div>
            </div>
          </div>
        </div>
        <div class="exp-apply-row">
          <button type="button" class="btn btn-primary exp-apply-btn exp-apply-btn--cyan" data-exp-apply="gaming">
            <span>Apply to Live Simulator</span><span class="exp-apply-arrow" aria-hidden="true">→</span>
          </button>
          <p class="exp-apply-note" data-exp-status="gaming" role="status" aria-live="polite">Syncs Hyper Gaming mode, 120Hz, USB-C DP-In source and HUD profile into the live stage.</p>
        </div>
        <ul class="exp-plan" data-exp-plan="gaming" aria-label="Protocol commands sent when applying the gaming rig"></ul>
      </div>
    </div>
  </article>`;
}

function buildRootMarkup(state) {
  return `
  <section class="exp-labs" aria-label="Interactive IMAX Cinema and 120Hz Hyper Gaming Labs">
    <header class="exp-labs-head">
      <p class="kicker"><i aria-hidden="true"></i>Interactive Optical Labs</p>
      <h2>Bend the light. <span class="exp-grad">Feel the frame rate.</span></h2>
      <p class="exp-labs-lede">Two playable benches for the XREAL Aura optics: a perspective-curved IMAX theater that re-projects as you drag, and a 120Hz pursuit track with a build-your-own additive HUD. Dial a rig in, then push it straight into the live spatial simulator.</p>
      <div class="exp-labs-meta" aria-hidden="true">
        <span><b>2</b> live canvases</span>
        <span><b>8.33</b> ms frame cadence</span>
        <span><b>50°</b> max curvature</span>
        <span><b>3</b> ms X1S MTP</span>
      </div>
    </header>
    <div class="exp-labs-grid">
      ${buildCinemaMarkup(state.cinema)}
      ${buildGamingMarkup(state.gaming)}
    </div>
  </section>`;
}

// ---------------------------------------------------------------------------
// Mount controller
// ---------------------------------------------------------------------------

const mountedInstances = new WeakMap();

function formatSourceStat(source) {
  return {
    status: source.status,
    signal: `${source.resolution} · ${source.hz} Hz`,
    cadence: `${frameCadenceMs(source.hz).toFixed(2)} ms`,
    link: source.link,
    latency: '3 ms MTP',
    note: source.note,
  };
}

/**
 * Mounts both interactive labs into `containerEl` and returns a controller.
 * @param {Element} containerEl
 * @param {{ world?: object }} [options]
 */
export function mountExperienceDemos(containerEl, options = {}) {
  if (!containerEl || typeof containerEl !== 'object' || typeof containerEl.querySelector !== 'function') return null;
  const previous = mountedInstances.get(containerEl);
  if (previous && typeof previous.destroy === 'function') previous.destroy();

  const world = options && typeof options === 'object' && options.world ? options.world : null;
  const state = { cinema: normalizeCinemaState(), gaming: normalizeGamingState() };
  containerEl.classList.add('exp-labs-host');
  containerEl.innerHTML = buildRootMarkup(state);
  const root = containerEl.querySelector('.exp-labs') || containerEl;

  const $ = (selector) => root.querySelector(selector);
  const $$ = (selector) => Array.from(root.querySelectorAll(selector));
  const canvases = {
    cinema: $('[data-exp-canvas="cinema"]'),
    eq: $('[data-exp-canvas="eq"]'),
    motion: $('[data-exp-canvas="motion"]'),
    hud: $('[data-exp-canvas="hud"]'),
  };
  const disposers = [];
  const listen = (target, type, handler, opts) => {
    if (!target || typeof target.addEventListener !== 'function') return;
    target.addEventListener(type, handler, opts);
    disposers.push(() => target.removeEventListener(type, handler, opts));
  };
  const setText = (selector, text) => {
    const el = $(selector);
    if (el) el.textContent = text;
  };
  const syncPressed = (selector, isActive) => {
    $$(selector).forEach((btn) => {
      const on = Boolean(isActive(btn));
      btn.classList.toggle('is-active', on);
      btn.setAttribute('aria-pressed', on ? 'true' : 'false');
    });
  };
  const setSwitch = (btn, on) => {
    if (!btn) return;
    btn.classList.toggle('is-on', on);
    if (btn.getAttribute('role') === 'switch') btn.setAttribute('aria-checked', on ? 'true' : 'false');
    else btn.setAttribute('aria-pressed', on ? 'true' : 'false');
  };

  function syncCinemaUI() {
    const s = state.cinema;
    const aspect = cinemaAspect(s.aspectId);
    const eq = EQ_CURVES[s.eqId] || EQ_CURVES.spatial;
    $$('[data-cinema-slider]').forEach((input) => {
      const key = input.dataset.cinemaSlider;
      if (key && key in s) {
        input.value = String(s[key]);
        const min = finiteNumber(input.min, 0);
        const max = finiteNumber(input.max, 100);
        const pct = max > min ? ((Number(s[key]) - min) / (max - min)) * 100 : 0;
        input.style.setProperty('--fill', `${clamp(pct, 0, 100).toFixed(2)}%`);
      }
    });
    setText('[data-cinema-output="screenSize"]', `${s.screenSize}"`);
    setText('[data-cinema-output="curvatureDeg"]', `${s.curvatureDeg}°`);
    setText('[data-cinema-output="dimming"]', `${s.dimming}/5 · ${dimLabel(s.dimming)}`);
    setText('[data-cinema-chip="size"]', `${s.screenSize}"`);
    setText('[data-cinema-chip="aspect"]', aspect.short);
    setText('[data-cinema-chip="curve"]', `${s.curvatureDeg}° curve`);
    setText('[data-cinema-chip="dim"]', `Dim ${s.dimming}/5`);
    setText('[data-cinema-readout="fov"]', '70°');
    setText('[data-cinema-readout="width"]', `${cinemaPreviewWidth(s)} m`);
    setText('[data-cinema-readout="ppd"]', '32');
    setText('[data-cinema-readout="dim"]', `${s.dimming}/5`);
    setText('[data-cinema-eq-label]', `${eq.label} · ${eq.blurb}`);
    setText('[data-cinema-aspect-label]', aspect.label);
    syncPressed('[data-cinema-aspect]', (btn) => btn.dataset.cinemaAspect === s.aspectId);
    syncPressed('[data-cinema-eq]', (btn) => btn.dataset.cinemaEq === s.eqId);
    setSwitch($('[data-cinema-toggle="ambientGlow"]'), s.ambientGlow);
    const planEl = $('[data-exp-plan="cinema"]');
    if (planEl) {
      const entries = [
        ['switch_mode', 'imax_cinema'],
        ['set_electrochromic_dimming', `${s.dimming}/5`],
        ['move_resize_window', `${s.curvatureDeg}° · ${cinemaScreenWidthMeters(s.screenSize).toFixed(2)} m`],
        ['audio_control', eq.eqPreset],
        ['media_control', s.ambientGlow ? 'ambient glow on' : 'ambient glow off'],
      ];
      planEl.innerHTML = entries
        .map(([name, detail]) => `<li><code>${escapeHtml(name)}</code><span>${escapeHtml(detail)}</span></li>`)
        .join('');
    }
  }

  function syncGamingUI() {
    const s = state.gaming;
    const source = GAMING_SOURCE_BY_ID[s.sourceId] || GAMING_SOURCES[0];
    const style = CROSSHAIR_STYLES.find((item) => item.id === s.crosshairStyle) || CROSSHAIR_STYLES[0];
    const color = HUD_COLOR_BY_ID[s.hudColor] || HUD_COLORS[0];
    const stats = formatSourceStat(source);
    Object.entries(stats).forEach(([key, value]) => setText(`[data-source-stat="${key}"]`, value));
    setText('[data-hud-label]', `${style.label} · ${color.label}`);
    syncPressed('[data-gaming-source]', (btn) => btn.dataset.gamingSource === s.sourceId);
    syncPressed('[data-hud-style]', (btn) => btn.dataset.hudStyle === s.crosshairStyle);
    syncPressed('[data-hud-color]', (btn) => btn.dataset.hudColor === s.hudColor);
    $$('[data-gaming-toggle]').forEach((btn) => {
      const key = btn.dataset.gamingToggle;
      if (key === 'slowMotion') {
        setSwitch(btn, s.slowMotion);
        btn.textContent = s.slowMotion ? 'Slow-mo ×0.2 · ON' : 'Slow-mo ×0.2';
      } else if (key in s) {
        setSwitch(btn, Boolean(s[key]));
      }
    });
    const planEl = $('[data-exp-plan="gaming"]');
    if (planEl) {
      const entries = [
        ['switch_mode', 'hyper_gaming'],
        ['set_refresh_rate', '120 Hz'],
        ['set_electrochromic_dimming', '4/5'],
        ['gaming_profile', `${s.crosshairHud ? 'crosshair on' : 'crosshair off'} · ${s.fpsOverlay ? 'FPS on' : 'FPS off'}`],
        ['audio_control', 'gaming_footsteps'],
        ['open_app', `${source.target} · ${source.resolution}@${source.hz}Hz`],
      ];
      planEl.innerHTML = entries
        .map(([name, detail]) => `<li><code>${escapeHtml(name)}</code><span>${escapeHtml(detail)}</span></li>`)
        .join('');
    }
  }

  let lastTime = 1.2;
  function drawAll(time = lastTime) {
    const t = finiteNumber(time, lastTime);
    lastTime = t;
    drawCinema(canvases.cinema, state.cinema, t);
    drawEq(canvases.eq, state.cinema);
    drawMotion(canvases.motion, state.gaming, t);
    drawHud(canvases.hud, state.gaming, t);
  }

  const motionQuery = typeof window !== 'undefined' && typeof window.matchMedia === 'function' ? window.matchMedia('(prefers-reduced-motion: reduce)') : null;
  let reducedMotion = Boolean(motionQuery && motionQuery.matches);
  let destroyed = false;
  let visible = true;
  let rafId = null;
  const canRaf = typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function';

  const tick = (now) => {
    rafId = null;
    if (destroyed || !visible) return;
    if (reducedMotion) {
      drawAll(lastTime);
      return;
    }
    drawAll(now / 1000);
    if (!destroyed && visible) rafId = window.requestAnimationFrame(tick);
  };
  const startLoop = () => {
    if (destroyed || reducedMotion || !visible || rafId != null || !canRaf) return;
    rafId = window.requestAnimationFrame(tick);
  };
  const stopLoop = () => {
    if (rafId != null && canRaf) window.cancelAnimationFrame(rafId);
    rafId = null;
  };

  const applyCinema = () => {
    const result = applyCinemaToWorld(world, state.cinema);
    const s = state.cinema;
    const eq = EQ_CURVES[s.eqId] || EQ_CURVES.spatial;
    const statusEl = $('[data-exp-status="cinema"]');
    if (statusEl) {
      statusEl.classList.toggle('is-ok', result.ok);
      statusEl.classList.toggle('is-error', !result.ok);
      statusEl.textContent = result.ok
        ? `Applied ✓ IMAX ${s.screenSize}" · ${s.curvatureDeg}° · dim ${s.dimming}/5 · ${eq.label} EQ synced to the live stage.`
        : `Not synced — ${result.error || 'simulator unavailable'}.`;
    }
    dispatchApply('cinema', result);
    return result;
  };
  const applyGaming = () => {
    const result = applyGamingToWorld(world, state.gaming);
    const s = state.gaming;
    const source = GAMING_SOURCE_BY_ID[s.sourceId] || GAMING_SOURCES[0];
    const statusEl = $('[data-exp-status="gaming"]');
    if (statusEl) {
      statusEl.classList.toggle('is-ok', result.ok);
      statusEl.classList.toggle('is-error', !result.ok);
      statusEl.textContent = result.ok
        ? `Applied ✓ Hyper Gaming · ${source.device} ${source.resolution}@${source.hz}Hz · 120Hz stage · X1S 3 ms MTP synced.`
        : `Not synced — ${result.error || 'simulator unavailable'}.`;
    }
    dispatchApply('gaming', result);
    return result;
  };
  const dispatchApply = (lab, result) => {
    try {
      if (typeof CustomEvent === 'function' && typeof root.dispatchEvent === 'function') {
        root.dispatchEvent(
          new CustomEvent('aura:experience-apply', {
            bubbles: true,
            detail: {
              lab,
              state: lab === 'cinema' ? { ...state.cinema } : { ...state.gaming },
              ok: result.ok,
              records: result.records,
            },
          }),
        );
      }
    } catch {
      /* CustomEvent is a progressive enhancement only. */
    }
  };

  const redrawNow = () => {
    drawAll(reducedMotion ? lastTime : typeof performance !== 'undefined' ? performance.now() / 1000 : lastTime);
  };

  const handleClick = (event) => {
    const target = event.target && typeof event.target.closest === 'function' ? event.target : null;
    if (!target) return;
    const aspectBtn = target.closest('[data-cinema-aspect]');
    if (aspectBtn && root.contains(aspectBtn)) {
      state.cinema = normalizeCinemaState({ ...state.cinema, aspectId: aspectBtn.dataset.cinemaAspect });
      syncCinemaUI();
      redrawNow();
      return;
    }
    const eqBtn = target.closest('[data-cinema-eq]');
    if (eqBtn && root.contains(eqBtn)) {
      state.cinema = normalizeCinemaState({ ...state.cinema, eqId: eqBtn.dataset.cinemaEq });
      syncCinemaUI();
      redrawNow();
      return;
    }
    const cinemaToggle = target.closest('[data-cinema-toggle]');
    if (cinemaToggle && root.contains(cinemaToggle)) {
      const key = cinemaToggle.dataset.cinemaToggle;
      if (key === 'ambientGlow') {
        state.cinema = normalizeCinemaState({ ...state.cinema, ambientGlow: !state.cinema.ambientGlow });
        syncCinemaUI();
        redrawNow();
      }
      return;
    }
    const sourceBtn = target.closest('[data-gaming-source]');
    if (sourceBtn && root.contains(sourceBtn)) {
      state.gaming = normalizeGamingState({ ...state.gaming, sourceId: sourceBtn.dataset.gamingSource });
      syncGamingUI();
      redrawNow();
      return;
    }
    const styleBtn = target.closest('[data-hud-style]');
    if (styleBtn && root.contains(styleBtn)) {
      state.gaming = normalizeGamingState({ ...state.gaming, crosshairStyle: styleBtn.dataset.hudStyle });
      syncGamingUI();
      redrawNow();
      return;
    }
    const colorBtn = target.closest('[data-hud-color]');
    if (colorBtn && root.contains(colorBtn)) {
      state.gaming = normalizeGamingState({ ...state.gaming, hudColor: colorBtn.dataset.hudColor });
      syncGamingUI();
      redrawNow();
      return;
    }
    const gamingToggle = target.closest('[data-gaming-toggle]');
    if (gamingToggle && root.contains(gamingToggle)) {
      const key = gamingToggle.dataset.gamingToggle;
      if (key === 'slowMotion') {
        state.gaming = normalizeGamingState({ ...state.gaming, slowMotion: !state.gaming.slowMotion });
        syncGamingUI();
        redrawNow();
      } else if (key in state.gaming) {
        state.gaming = normalizeGamingState({ ...state.gaming, [key]: !state.gaming[key] });
        syncGamingUI();
        redrawNow();
      }
      return;
    }
    const applyBtn = target.closest('[data-exp-apply]');
    if (applyBtn && root.contains(applyBtn)) {
      if (applyBtn.dataset.expApply === 'cinema') applyCinema();
      else if (applyBtn.dataset.expApply === 'gaming') applyGaming();
    }
  };

  const handleInput = (event) => {
    const input = event.target;
    if (!input || !input.dataset || !input.dataset.cinemaSlider) return;
    const key = input.dataset.cinemaSlider;
    if (!['screenSize', 'curvatureDeg', 'dimming'].includes(key)) return;
    const value = finiteNumber(input.value, NaN);
    if (!Number.isFinite(value)) return;
    state.cinema = normalizeCinemaState({ ...state.cinema, [key]: value });
    syncCinemaUI();
    drawAll(lastTime);
  };

  listen(root, 'click', handleClick);
  listen(root, 'input', handleInput);

  if (typeof window !== 'undefined') {
    listen(window, 'resize', redrawNow);
  }
  if (typeof ResizeObserver === 'function') {
    const ro = new ResizeObserver(() => drawAll(lastTime));
    ro.observe(root);
    disposers.push(() => ro.disconnect());
  }
  if (typeof IntersectionObserver === 'function') {
    const io = new IntersectionObserver(
      (entries) => {
        visible = entries.some((entry) => entry.isIntersecting);
        if (visible) {
          drawAll(lastTime);
          startLoop();
        } else {
          stopLoop();
        }
      },
      { threshold: 0.02 },
    );
    io.observe(root);
    disposers.push(() => io.disconnect());
  }
  if (motionQuery) {
    const onMotionChange = (event) => {
      reducedMotion = Boolean(event.matches);
      if (reducedMotion) {
        stopLoop();
        drawAll(lastTime);
      } else {
        startLoop();
      }
    };
    if (typeof motionQuery.addEventListener === 'function') {
      motionQuery.addEventListener('change', onMotionChange);
      disposers.push(() => motionQuery.removeEventListener('change', onMotionChange));
    }
  }

  syncCinemaUI();
  syncGamingUI();
  drawAll(1.2);
  startLoop();

  const controller = {
    root,
    world,
    get state() {
      return { cinema: { ...state.cinema }, gaming: { ...state.gaming } };
    },
    setCinemaState(patch = {}) {
      state.cinema = normalizeCinemaState({ ...state.cinema, ...(patch || {}) });
      syncCinemaUI();
      drawAll(lastTime);
      return { ...state.cinema };
    },
    setGamingState(patch = {}) {
      state.gaming = normalizeGamingState({ ...state.gaming, ...(patch || {}) });
      syncGamingUI();
      drawAll(lastTime);
      return { ...state.gaming };
    },
    applyCinema,
    applyGaming,
    draw(time) {
      drawAll(finiteNumber(time, lastTime));
    },
    refresh() {
      syncCinemaUI();
      syncGamingUI();
      drawAll(lastTime);
    },
    destroy() {
      if (destroyed) return;
      destroyed = true;
      stopLoop();
      disposers.splice(0).forEach((dispose) => {
        try {
          dispose();
        } catch {
          /* ignore teardown errors */
        }
      });
      containerEl.classList.remove('exp-labs-host');
      if (mountedInstances.get(containerEl) === controller) mountedInstances.delete(containerEl);
    },
  };

  mountedInstances.set(containerEl, controller);
  return controller;
}

export default mountExperienceDemos;
