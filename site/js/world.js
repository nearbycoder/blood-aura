// Blood Aura — spatial world state machine.
// Pure JS (no DOM): powers the live browser simulator, the hero mirror and the Node tests.
// Every one of the 24 shared protocol commands is implemented as `_cmd_<name>`.

import {
  MODES,
  MODE_BY_ID,
  COMMANDS,
  COMMAND_NAMES,
  THEMES,
  LOCALES,
  LANGUAGE_BY_ID,
  VOICES,
  VOICE_BY_ID,
  APPS,
  APP_BY_ID,
  BLOOD_XR_WORLDS,
  WORLD_BY_ID,
  ARRANGE_LAYOUTS,
  LAYOUT_BY_ID,
  DIM_LABELS,
  BACKDROP_LABELS,
  EQ_LABELS,
  ANCHOR_LABELS,
  PUCK_LABELS,
  resolveLocaleCode,
  resolveVoiceId,
  voiceLanguage,
} from './protocol-data.js';

const KINDS = ['android_app', 'web_panel', 'dp_in_stream', 'blood_xr_world', 'media_player'];
const SLOTS = ['auto', 'center', 'left', 'right', 'upper', 'lower', 'free'];
const ANCHORS = ['world_6dof', 'body_follow', 'head_hud'];
const LAYOUTS = ARRANGE_LAYOUTS.map((layout) => layout.id);
const BACKDROPS = Object.keys(BACKDROP_LABELS);
const REFRESH_RATES = [72, 90, 120];
const MEDIA_ACTIONS = ['play', 'pause', 'toggle', 'next', 'previous', 'seek_forward', 'seek_back', 'toggle_subtitles', 'toggle_ambient_glow'];
const EQ_PRESETS = Object.keys(EQ_LABELS);
const PALM_HANDS = ['left', 'right', 'both'];
const PUCK_MODES = Object.keys(PUCK_LABELS);
const CAPTURE_KINDS = ['photo', 'clip_15s'];

const MODE_PRESETS = {
  command_center: { dimming: 2, hz: 90, layout: 'panoramic_arc', curvature: 24 },
  imax_cinema: { dimming: 5, hz: 90, layout: 'cinema_hero', curvature: 42 },
  hyper_gaming: { dimming: 4, hz: 120, layout: 'gaming_cockpit', curvature: 30 },
  focus_pod: { dimming: 3, hz: 90, layout: 'stacked_focus', curvature: 12 },
  spatial_party: { dimming: 1, hz: 90, layout: 'panoramic_arc', curvature: 18 },
};

const SYNTHETIC_PALETTE = ['#ff2e58', '#38bdf8', '#f5c451', '#a78bfa', '#2dffb3', '#ff8aa3', '#ffb347', '#66c0f4'];

const clamp = (n, min, max) => Math.min(max, Math.max(min, n));
const round = (n, places = 3) => {
  const f = 10 ** places;
  return Math.round(n * f) / f;
};
const num = (value) => {
  if (value === null || value === undefined || value === '') return NaN;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : NaN;
};

function normalize(value) {
  return String(value ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/['’]/g, '')
    .replace(/[_\-.]+/g, ' ')
    .replace(/[^a-z0-9 ]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function hashString(text) {
  let hash = 2166136261;
  for (let i = 0; i < text.length; i += 1) {
    hash ^= text.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  return hash >>> 0;
}

function monogramFor(title) {
  const words = String(title || 'App')
    .replace(/[^a-zA-Z0-9 ]/g, ' ')
    .split(/\s+/)
    .filter(Boolean);
  if (!words.length) return 'AP';
  if (words.length === 1) return words[0].slice(0, 2).toUpperCase();
  return (words[0][0] + words[1][0]).toUpperCase();
}

function formatTime(seconds) {
  const safe = Math.max(0, Math.round(seconds));
  const mins = Math.floor(safe / 60);
  const secs = String(safe % 60).padStart(2, '0');
  return `${mins}:${secs}`;
}

function slugify(text) {
  return normalize(text).replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
}

const COMMAND_NAME_SET = new Set(COMMAND_NAMES);
const LAYOUT_SET = new Set(LAYOUTS);

// The app/world catalogs are static: normalize each lookup key once instead of
// re-running String.normalize + regex passes on every open_app/focus dispatch.
const APP_MATCH_INDEX = APPS.map((app) => ({
  app,
  resolveNames: [app.id, app.title, app.short, ...(app.aliases || [])].map(normalize),
  lookupNames: [app.id, app.title, ...(app.aliases || [])].map(normalize),
  normalizedTitle: normalize(app.title),
}));

const WORLD_MATCH_INDEX = BLOOD_XR_WORLDS.map((world) => {
  const app = APP_BY_ID[world.appId];
  return {
    world,
    exactNames: [world.id, world.title, world.appId, ...(app?.aliases || [])].map(normalize),
    partialNames: [world.id, world.title, ...(app?.aliases || [])].map(normalize),
  };
});

// Window titles repeat across focus/close lookups; cache the normalized title
// beside the live string so direct title changes still invalidate naturally.
const WINDOW_TITLE_CACHE = new WeakMap();
function normalizedWindowTitle(win) {
  if (typeof win.title !== 'string') return normalize(win.title);
  let cached = WINDOW_TITLE_CACHE.get(win);
  if (!cached || cached.raw !== win.title) {
    cached = { raw: win.title, normalized: normalize(win.title) };
    WINDOW_TITLE_CACHE.set(win, cached);
  }
  return cached.normalized;
}

export class SpatialWorld {
  /**
   * @param {{seed?: boolean, listeners?: Array<Function>}} [options]
   */
  constructor(options = {}) {
    this.listeners = new Set(options.listeners || []);
    this.protocolVersion = '1.0.0';
    this.snapshots = new Map();
    this.history = [];
    this.seq = 0;
    this.nextId = 1;
    this.revision = 0;

    this.mode = 'command_center';
    this.layout = 'panoramic_arc';
    this.dimming = 2;
    this.autoDimming = false;
    this.refreshHz = 90;
    this.brightness = 85;
    this.theme = 'blood_crimson';
    this.borderGlow = 0.72;
    this.panelOpacity = 0.62;

    this.voice = { voiceId: 'amelia', language: 'en', speechRate: 1, spatialCaptions: true, clone: null };
    this.audio = { volumePercent: 70, muted: false, eqPreset: 'bose_spatial', spatialAnchorAudio: true };
    this.media = { playing: false, position: 42, duration: 214, subtitles: true, ambientGlow: true, trackIndex: 0 };
    this.gaming = { dpInEnabled: true, lowLatencyMode: true, fpsOverlay: true, crosshairHud: true };
    this.hands = { raysVisible: true, palmMenuHand: 'left', puckTouchpadMode: 'laser_pointer' };
    this.xr = {
      worldId: null,
      immersive: false,
      backdrop: 'passthrough_clear',
      accentColorHex: '#ff2e58',
      gridIntensity: 0.35,
      ambientParticles: true,
      launchedAt: 0,
    };

    this.windows = [];
    this.focusId = null;
    this.recenterToken = 0;
    this.captureCount = 0;
    this.lastCapture = null;
    this.lastResult = null;

    if (options.seed !== false) this._seed();
    this.revision = 1;
  }

  // ── Events ────────────────────────────────────────────────────────────────

  subscribe(listener) {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  _emit(event) {
    for (const listener of [...this.listeners]) {
      try {
        listener(event, this);
      } catch {
        // A faulty UI listener must never break the spatial state machine.
      }
    }
  }

  _touch(reason = 'direct', extra = {}) {
    this.revision += 1;
    this._emit({ type: 'change', reason, ...extra });
  }

  // ── Lookups & helpers ─────────────────────────────────────────────────────

  _seed() {
    this._openInternal('youtube', { focus: false, silent: true });
    this._openInternal('discord', { focus: false, silent: true });
    this._openInternal('bloodhunt', { focus: false, silent: true });
    const youtube = this.windows.find((w) => w.appId === 'youtube');
    this.focusId = youtube ? youtube.id : this.windows[0]?.id ?? null;
    this.xr.worldId = null;
    this.xr.backdrop = 'passthrough_clear';
    this.layout = 'panoramic_arc';
    this._arrangeInternal('panoramic_arc', { resetManual: true, curvatureDeg: 24 });
  }

  _focusedWindow() {
    return this.windows.find((w) => w.id === this.focusId) || null;
  }

  _focusTarget(preferredId = null) {
    let activeId = null;
    for (const win of this.windows) {
      if (win.parked) continue;
      if (preferredId && win.id === preferredId) return win.id;
      if (activeId === null) activeId = win.id;
    }
    return activeId;
  }

  _baseW(win) {
    return APP_BY_ID[win.appId]?.width ?? win.baseW ?? 1.0;
  }

  _syntheticApp(target) {
    const raw = String(target).trim();
    const looksLikeUrl = /^https?:\/\//i.test(raw) || /^[\w-]+(\.[\w-]+)+(\/\S*)?$/i.test(raw);
    let url = null;
    let title = raw;
    if (looksLikeUrl) {
      const absolute = /^https?:\/\//i.test(raw) ? raw : `https://${raw}`;
      try {
        const parsed = new URL(absolute);
        url = parsed.href;
        title = parsed.hostname.replace(/^www\./i, '');
      } catch {
        url = absolute;
        title = raw;
      }
    } else {
      title = title
        .replace(/[_-]+/g, ' ')
        .replace(/\b\w/g, (char) => char.toUpperCase());
    }
    title = title.slice(0, 42);
    const slug = slugify(raw).slice(0, 36) || 'app';
    const color = SYNTHETIC_PALETTE[hashString(slug) % SYNTHETIC_PALETTE.length];
    return {
      id: slug,
      title,
      short: title,
      monogram: monogramFor(title),
      category: looksLikeUrl ? 'Web & Tools' : 'Android Apps',
      kind: looksLikeUrl ? 'web_panel' : 'android_app',
      screen: looksLikeUrl ? 'chrome' : 'generic',
      color,
      width: looksLikeUrl ? 1.18 : 1.0,
      aspect: 1.6,
      curve: 12,
      aliases: [],
      synthetic: true,
      url,
    };
  }

  _resolveApp(target) {
    const raw = String(target ?? '').trim();
    if (!raw) throw new Error('open_app needs a target app, web URL or world.');
    if (APP_BY_ID[raw]) return APP_BY_ID[raw];
    const norm = normalize(raw);
    if (!norm) throw new Error('open_app needs a target app, web URL or world.');

    let best = null;
    let bestScore = 0;
    for (const entry of APP_MATCH_INDEX) {
      for (const alias of entry.resolveNames) {
        if (!alias) continue;
        let score = 0;
        if (alias === norm) score = 1000 + alias.length;
        else if (alias.length >= 3 && norm.includes(alias)) score = alias.length;
        else if (norm.length >= 4 && alias.includes(norm)) score = norm.length * 0.8;
        if (score > bestScore) {
          best = entry.app;
          bestScore = score;
        }
      }
    }
    if (best) return best;
    return this._syntheticApp(raw);
  }

  _resolveWorld(target) {
    const raw = String(target ?? '').trim();
    if (!raw) throw new Error('launch_blood_xr_world needs a worldId.');
    if (WORLD_BY_ID[raw]) return WORLD_BY_ID[raw];
    const norm = normalize(raw);
    for (const entry of WORLD_MATCH_INDEX) {
      if (entry.exactNames.some((name) => name === norm)) return entry.world;
    }
    for (const entry of WORLD_MATCH_INDEX) {
      if (entry.partialNames.some((name) => name.length >= 4 && (norm.includes(name) || name.includes(norm)))) return entry.world;
    }
    throw new Error(`Unknown Blood XR world "${raw}". Try: ${BLOOD_XR_WORLDS.map((w) => w.id).join(', ')}.`);
  }

  _findWindow(args = {}) {
    if (args.windowId) {
      if (args.windowId === 'focused') return this._focusedWindow();
      const exact = this.windows.find((w) => w.id === args.windowId);
      if (exact) return exact;
      const appById = APP_BY_ID[args.windowId];
      if (appById) {
        const focused = this._focusedWindow();
        if (focused && focused.appId === appById.id) return focused;
        let fallback = null;
        for (const win of this.windows) {
          if (win.appId !== appById.id) continue;
          if (!win.parked) return win;
          if (!fallback) fallback = win;
        }
        if (fallback) return fallback;
      }
    }
    if (args.titleMatch) {
      const q = normalize(args.titleMatch);
      if (q) {
        const reverseAllowed = q.length >= 3;
        let exact = null;
        let partial = null;
        let reverse = null;
        for (const win of this.windows) {
          const title = normalizedWindowTitle(win);
          if (title === q) {
            exact = win;
            break;
          }
          if (!partial && title.includes(q)) partial = win;
          if (reverseAllowed && !reverse && q.includes(title)) reverse = win;
        }
        if (exact) return exact;
        if (partial) return partial;
        if (reverse) return reverse;
        const appHit = APP_MATCH_INDEX.find((entry) => entry.lookupNames.includes(q));
        if (appHit) {
          const target = appHit.normalizedTitle;
          const byApp = this.windows.find(
            (w) => w.appId === appHit.app.id || normalizedWindowTitle(w) === target,
          );
          if (byApp) return byApp;
        }
      }
    }
    return null;
  }

  _resolveWindow(args = {}, options = { allowFocused: true }) {
    const explicit = Boolean(args.windowId || args.titleMatch);
    const hit = this._findWindow(args);
    if (hit) return hit;
    if (!explicit && options.allowFocused !== false) {
      const focused = this._focusedWindow();
      if (focused) return focused;
    }
    if (args.windowId) throw new Error(`No open panel with id "${args.windowId}".`);
    if (args.titleMatch) throw new Error(`No open panel matching "${args.titleMatch}".`);
    throw new Error('No panel is focused. Open one from the dock or tap a floating panel first.');
  }

  _windowBrief(win) {
    return {
      id: win.id,
      title: win.title,
      appId: win.appId,
      kind: win.kind,
      x: round(win.x),
      y: round(win.y),
      z: round(win.z),
      widthMeters: round(win.w),
      heightMeters: round(win.h),
      aspectRatio: round(win.aspect),
      curveDeg: round(win.curve, 1),
      pinned: win.pinned,
      anchorMode: win.anchorMode,
      parked: win.parked,
      focused: win.id === this.focusId,
    };
  }

  _openInternal(target, options = {}) {
    const app = typeof target === 'string' ? this._resolveApp(target) : target;
    const kind = KINDS.includes(options.kind) ? options.kind : app.kind;
    const width = num(options.widthMeters);
    const aspectInput = num(options.aspectRatio);
    const curveInput = num(options.curveDeg);
    const aspect = Number.isFinite(aspectInput) ? clamp(aspectInput, 0.5, 3.2) : clamp(app.aspect || 1.6, 0.5, 3.2);
    const w = clamp(Number.isFinite(width) ? width : app.width || 1.0, 0.35, 4.0);
    const curve = clamp(Number.isFinite(curveInput) ? curveInput : app.curve ?? 14, 0, 60);
    const win = {
      id: `panel-${String(this.nextId++).padStart(2, '0')}`,
      appId: app.id,
      kind,
      title: app.title,
      screen: app.screen || 'generic',
      worldId: app.worldId || null,
      url: app.url || null,
      color: app.color || '#ff2e58',
      monogram: app.monogram || monogramFor(app.title),
      baseW: app.width || 1.0,
      x: 0,
      y: 0.02,
      z: 2.15,
      w,
      h: round(w / aspect, 4),
      aspect,
      curve: round(curve, 2),
      pinned: false,
      anchorMode: 'world_6dof',
      parked: false,
      manual: false,
      createdAt: this.nextId,
    };
    this.windows.push(win);
    if (options.focus !== false) this.focusId = win.id;
    return win;
  }

  _placeExplicit(win, slot) {
    const spots = {
      center: [0, 0.02, 1.95],
      left: [-1.12, 0.06, 2.15],
      right: [1.12, 0.06, 2.15],
      upper: [0, 0.46, 2.15],
      lower: [0, -0.42, 2.15],
      free: [0, 0.02, 2.15],
    };
    const spot = spots[slot] || spots.free;
    win.x = spot[0];
    win.y = spot[1];
    win.z = spot[2];
    win.h = round(win.w / win.aspect, 4);
    win.manual = true;
    win.parked = false;
  }

  // ── Arrangement engine ────────────────────────────────────────────────────

  _assignBySlots(ordered, slots, pickFocusSlot, apply) {
    const focusIndex = ordered.findIndex((w) => w.id === this.focusId);
    if (focusIndex === -1 || slots.length !== ordered.length) {
      for (let index = 0; index < ordered.length; index += 1) apply(ordered[index], slots[index]);
      return;
    }
    const bestIndex = pickFocusSlot(slots);
    apply(ordered[focusIndex], slots[bestIndex]);
    let slotIndex = 0;
    for (let index = 0; index < ordered.length; index += 1) {
      if (index === focusIndex) continue;
      if (slotIndex === bestIndex) slotIndex += 1;
      apply(ordered[index], slots[slotIndex]);
      slotIndex += 1;
    }
  }

  _layoutPlace(win, x, y, z, width, curve) {
    win.x = round(x, 4);
    win.y = round(y, 4);
    win.z = round(z, 4);
    win.w = round(clamp(width, 0.35, 4.0), 4);
    win.h = round(win.w / win.aspect, 4);
    win.curve = round(clamp(curve, 0, 60), 2);
    win.parked = false;
    win.manual = false;
  }

  _centerSlotIndex(slots) {
    let best = 0;
    let bestScore = Infinity;
    slots.forEach((slot, index) => {
      const score = Math.abs(slot.angle) + Math.abs(slot.y) * 1.5;
      if (score < bestScore) {
        bestScore = score;
        best = index;
      }
    });
    return best;
  }

  _layoutPanoramic(list, opts) {
    const n = list.length;
    const rows = n <= 6 ? 1 : n <= 14 ? 2 : Math.ceil(n / 7);
    const perRow = Math.ceil(n / rows);
    const capped = Math.min(perRow, 7);
    const halfSpan = { 1: 0, 2: 16, 3: 20, 4: 27, 5: 29, 6: 31, 7: 33 }[capped] ?? 35;
    const baseScale = { 1: 1, 2: 0.95, 3: 0.66, 4: 0.56, 5: 0.49, 6: 0.43, 7: 0.38 }[capped] ?? 0.34;
    const rowShrink = rows === 1 ? 1 : rows === 2 ? 0.9 : rows === 3 ? 0.82 : 0.72;
    const scale = Math.max(0.2, baseScale * rowShrink * (perRow > 7 ? 7 / perRow : 1));
    const radius = 2.15 + Math.min(rows - 1, 4) * 0.05;
    const gap = rows > 1 ? Math.min(0.36, 0.9 / (rows - 1)) : 0;
    const yStart = ((rows - 1) * gap) / 2;
    const curve = opts.curvatureDeg ?? 24;
    const base = Math.floor(n / rows);
    const rem = n % rows;
    const slots = [];
    for (let r = 0; r < rows; r += 1) {
      const count = base + (r < rem ? 1 : 0);
      const y = yStart - r * gap;
      for (let i = 0; i < count; i += 1) {
        const t = count === 1 ? 0 : (i / (count - 1)) * 2 - 1;
        const angle = (t * halfSpan * Math.PI) / 180;
        slots.push({ x: Math.sin(angle) * radius, y, z: Math.cos(angle) * radius, angle });
      }
    }
    this._assignBySlots(
      list,
      slots,
      (slotList) => this._centerSlotIndex(slotList),
      (win, slot) => this._layoutPlace(win, slot.x, slot.y, slot.z, this._baseW(win) * scale, curve),
    );
  }

  _layoutTiered(list, opts) {
    const n = list.length;
    const cols = n <= 1 ? 1 : n <= 4 ? 2 : n <= 9 ? 3 : n <= 16 ? 4 : 5;
    const rows = Math.ceil(n / cols);
    const colGap = cols <= 2 ? 0.98 : cols === 3 ? 0.86 : cols === 4 ? 0.8 : 0.72;
    const rowGap = rows <= 1 ? 0 : Math.min(0.58, 1.12 / (rows - 1));
    const colScale = { 1: 1, 2: 0.88, 3: 0.72, 4: 0.62, 5: 0.54 }[cols];
    const rowScale = rows <= 2 ? 1 : rows === 3 ? 0.84 : 0.72;
    const scale = Math.max(0.2, colScale * rowScale);
    const radius = 2.58 + (rows > 2 ? 0.08 : 0);
    const curve = opts.curvatureDeg ?? 8;
    const slots = [];
    let placed = 0;
    for (let r = 0; r < rows && placed < n; r += 1) {
      const count = Math.min(cols, n - r * cols);
      const shift = count < cols ? ((cols - count) * colGap) / 2 : 0;
      const y = ((rows - 1) / 2 - r) * rowGap;
      for (let c = 0; c < count; c += 1) {
        const x = (c - (cols - 1) / 2) * colGap + shift;
        slots.push({ x, y, z: radius + r * 0.03, angle: Math.atan2(x, radius) });
        placed += 1;
      }
    }
    this._assignBySlots(
      list,
      slots,
      (slotList) => this._centerSlotIndex(slotList),
      (win, slot) => this._layoutPlace(win, slot.x, slot.y, slot.z, this._baseW(win) * scale, curve),
    );
  }

  _layoutCarousel(list, opts) {
    const n = list.length;
    const radius = 2.3;
    const scale = n <= 4 ? 0.86 : n <= 8 ? 0.72 : n <= 12 ? 0.6 : Math.max(0.34, 0.6 * Math.sqrt(12 / n));
    const curve = opts.curvatureDeg ?? 16;
    const focusIndex = list.findIndex((w) => w.id === this.focusId);
    const place = (win, index) => {
      const angle = (index / n) * Math.PI * 2;
      this._layoutPlace(win, Math.sin(angle) * radius, 0, Math.cos(angle) * radius, this._baseW(win) * scale, curve);
    };
    if (focusIndex > 0) {
      place(list[focusIndex], 0);
      let index = 1;
      for (let i = 0; i < n; i += 1) {
        if (i === focusIndex) continue;
        place(list[i], index);
        index += 1;
      }
      return;
    }
    for (let i = 0; i < n; i += 1) place(list[i], i);
  }

  _layoutCinema(list, opts) {
    const curve = opts.curvatureDeg ?? 42;
    let focusedEligible = null;
    let firstMedia = null;
    let firstFocused = null;
    for (const win of list) {
      if (win.id === this.focusId) {
        if (win.kind === 'media_player' || win.kind === 'blood_xr_world' || win.screen === 'gaming') {
          focusedEligible = win;
          break;
        }
        if (!firstFocused) firstFocused = win;
      }
      if (!firstMedia && win.kind === 'media_player') firstMedia = win;
    }
    const hero = focusedEligible || firstMedia || firstFocused || list[0];
    this._layoutPlace(hero, 0, 0.02, 2.68, clamp(this._baseW(hero) * 2.2, 1.9, 2.8), curve);
    let index = 0;
    for (const win of list) {
      if (win === hero) continue;
      const side = index % 2 === 0 ? -1 : 1;
      const tier = Math.floor(index / 4);
      const y = (index % 4 < 2 ? 0.27 : -0.27) + (index % 3) * 0.02;
      this._layoutPlace(win, side * (1.62 + tier * 0.16), y, 2.25 + tier * 0.2, this._baseW(win) * 0.62, curve);
      index += 1;
    }
  }

  _layoutGaming(list, opts) {
    const curve = opts.curvatureDeg ?? 30;
    let focusedEligible = null;
    let firstDp = null;
    let firstGaming = null;
    let firstWorld = null;
    for (const win of list) {
      if (win.id === this.focusId) {
        if (win.kind === 'dp_in_stream' || win.screen === 'gaming' || win.kind === 'blood_xr_world') {
          focusedEligible = win;
          break;
        }
      }
      if (!firstDp && win.kind === 'dp_in_stream') firstDp = win;
      if (!firstGaming && win.screen === 'gaming') firstGaming = win;
      if (!firstWorld && win.kind === 'blood_xr_world') firstWorld = win;
    }
    const main = focusedEligible || firstDp || firstGaming || firstWorld || list[0];
    const rank = (w) => (w.screen === 'gaming' ? 0 : w.kind === 'blood_xr_world' ? 1 : w.appId === 'discord' ? 2 : 3);
    const buckets = [[], [], [], []];
    for (const win of list) {
      if (win === main) continue;
      buckets[rank(win)].push(win);
    }
    this._layoutPlace(main, 0, -0.05, 2.24, clamp(this._baseW(main) * 1.26, 1.5, 1.8), curve);
    const flank = [
      { x: -1.56, y: 0.16, z: 2.3, f: 0.62 },
      { x: 1.56, y: 0.16, z: 2.3, f: 0.62 },
      { x: -1.06, y: 0.56, z: 2.5, f: 0.5 },
      { x: 1.06, y: 0.56, z: 2.5, f: 0.5 },
      { x: -1.95, y: -0.02, z: 2.45, f: 0.48 },
      { x: 1.95, y: -0.02, z: 2.45, f: 0.48 },
    ];
    let index = 0;
    for (const bucket of buckets) {
      for (const win of bucket) {
        let spot;
        if (index < flank.length) spot = flank[index];
        else {
          const k = index - flank.length;
          const side = k % 2 === 0 ? -1 : 1;
          spot = { x: side * (1.72 + 0.1 * Math.floor(k / 4)), y: 0.42 - (k % 4) * 0.24, z: 2.58 + 0.14 * Math.floor(k / 4), f: 0.42 };
        }
        this._layoutPlace(win, spot.x, spot.y, spot.z, clamp(this._baseW(win) * spot.f, 0.45, 1.05), curve);
        index += 1;
      }
    }
  }

  _layoutStacked(list, opts) {
    const curve = opts.curvatureDeg ?? 16;
    const focusWin = list.find((w) => w.id === this.focusId) || list[0];
    this._layoutPlace(focusWin, 0, 0.02, 1.92, clamp(this._baseW(focusWin) * 1.52, 1.45, 2.0), curve);
    let index = 0;
    for (const win of list) {
      if (win === focusWin) continue;
      const side = index % 2 === 0 ? -1 : 1;
      const layer = Math.floor(index / 2);
      this._layoutPlace(
        win,
        side * (0.58 + layer * 0.2),
        0.06 + (layer % 2 === 0 ? 0 : -0.12),
        2.2 + layer * 0.3,
        clamp(this._baseW(win) * (0.74 - Math.min(0.2, layer * 0.04)), 0.42, 1.1),
        curve,
      );
      index += 1;
    }
  }

  /**
   * Arranges every eligible window in the given layout.
   * Pinned panels stay anchored unless `includePinned`; manually placed panels stay put unless `resetManual !== false`.
   */
  _arrangeInternal(layout, opts = {}) {
    if (!LAYOUT_SET.has(layout)) {
      throw new Error(`Unknown layout "${layout}". Try: ${LAYOUTS.join(', ')}.`);
    }
    const resetManual = opts.resetManual !== false;
    const includePinned = opts.includePinned === true;
    const curvatureDeg = num(opts.curvatureDeg);
    const radiusMeters = num(opts.radiusMeters);
    this.layout = layout;

    const movable = this.windows.filter((w) => !w.parked && (includePinned || !w.pinned) && (resetManual || !w.manual));
    if (!movable.length) return { arranged: 0, skipped: this.windows.length };

    const layoutOpts = { curvatureDeg: Number.isFinite(curvatureDeg) ? clamp(curvatureDeg, 0, 60) : null };
    switch (layout) {
      case 'panoramic_arc':
        this._layoutPanoramic(movable, layoutOpts);
        break;
      case 'tiered_wall':
        this._layoutTiered(movable, layoutOpts);
        break;
      case 'carousel_ring':
        this._layoutCarousel(movable, layoutOpts);
        break;
      case 'cinema_hero':
        this._layoutCinema(movable, layoutOpts);
        break;
      case 'gaming_cockpit':
        this._layoutGaming(movable, layoutOpts);
        break;
      case 'stacked_focus':
        this._layoutStacked(movable, layoutOpts);
        break;
      default:
        break;
    }

    if (Number.isFinite(radiusMeters)) {
      const factor = clamp(radiusMeters, 1.0, 4.5) / 2.2;
      for (const win of movable) {
        win.x = round(win.x * factor, 4);
        win.y = round(win.y * Math.min(1.25, factor), 4);
        win.z = round(win.z >= 0 ? clamp(win.z * factor, 0.95, 4.8) : win.z * factor, 4);
      }
    }

    return { arranged: movable.length, skipped: this.windows.length - movable.length };
  }

  // ── Mode presets ──────────────────────────────────────────────────────────

  _applyMode(modeId) {
    const preset = MODE_PRESETS[modeId];
    const meta = MODE_BY_ID[modeId];
    this.mode = modeId;
    this.autoDimming = false;
    this.dimming = preset.dimming;
    this.refreshHz = preset.hz;

    // A mode switch is a clean preset: bring parked panels back into play.
    for (const win of this.windows) win.parked = false;

    if (modeId === 'imax_cinema' && !this.windows.some((w) => w.kind === 'media_player')) {
      this._openInternal('youtube', { focus: false, silent: true });
    }
    if (modeId === 'hyper_gaming') {
      if (!this.windows.some((w) => w.kind === 'dp_in_stream')) this._openInternal('dpin', { focus: false, silent: true });
      if (!this.windows.some((w) => w.appId === 'steamlink')) this._openInternal('steamlink', { focus: false, silent: true });
    }
    if (modeId === 'spatial_party' && !this.windows.some((w) => w.kind === 'blood_xr_world')) {
      this._openInternal('bloodhunt', { focus: false, silent: true });
    }

    let chosen = null;
    if (modeId === 'command_center') {
      chosen = this._focusedWindow() || this.windows[0] || null;
    } else if (modeId === 'imax_cinema') {
      chosen =
        this.windows.find((w) => w.kind === 'media_player' && !w.pinned) ||
        this.windows.find((w) => w.kind === 'media_player') ||
        this._focusedWindow() ||
        this.windows[0] ||
        null;
    } else if (modeId === 'hyper_gaming') {
      chosen =
        this.windows.find((w) => w.kind === 'dp_in_stream' && !w.pinned) ||
        this.windows.find((w) => w.kind === 'dp_in_stream') ||
        this.windows.find((w) => w.screen === 'gaming' && !w.pinned) ||
        this._focusedWindow() ||
        this.windows[0] ||
        null;
    } else if (modeId === 'focus_pod') {
      chosen = this._focusedWindow() || this.windows.find((w) => !w.pinned) || this.windows[0] || null;
    } else if (modeId === 'spatial_party') {
      chosen =
        this.windows.find((w) => w.kind === 'blood_xr_world' && !w.pinned) ||
        this.windows.find((w) => w.kind === 'blood_xr_world') ||
        this._focusedWindow() ||
        this.windows[0] ||
        null;
    }
    if (chosen) {
      chosen.parked = false;
      chosen.manual = false;
      this.focusId = chosen.id;
    }

    if (modeId === 'spatial_party') {
      const worldWin =
        this.windows.find((w) => w.id === this.focusId && w.kind === 'blood_xr_world') ||
        this.windows.find((w) => w.kind === 'blood_xr_world');
      const worldId = worldWin?.worldId || this.xr.worldId || 'blood-hunt';
      const worldMeta = WORLD_BY_ID[worldId];
      this.xr.worldId = worldId;
      this.xr.immersive = true;
      this.xr.backdrop = 'crimson_nebula';
      this.xr.accentColorHex = worldMeta ? worldMeta.color : this.xr.accentColorHex;
      this.xr.ambientParticles = true;
      this.xr.gridIntensity = 0.6;
    }

    const info = this._arrangeInternal(preset.layout, {
      resetManual: true,
      curvatureDeg: preset.curvature,
      includePinned: false,
    });

    if (this.xr.worldId && modeId !== 'spatial_party') {
      this.xr.backdrop = meta.backdrop;
    }
    return info;
  }

  // ── Public command dispatcher ─────────────────────────────────────────────

  listCommands() {
    return COMMANDS.map((command) => ({ ...command }));
  }

  /**
   * Execute a protocol command. Never throws: returns a rich result record.
   * @param {string} name
   * @param {object} [args]
   * @param {{source?: string}} [meta]
   */
  execute(name, args = {}, meta = {}) {
    const safeArgs = args && typeof args === 'object' && !Array.isArray(args) ? { ...args } : {};
    const source = meta.source || 'api';
    const at = Date.now();
    let record;
    try {
      if (!COMMAND_NAME_SET.has(name)) throw new Error(`Unknown protocol command "${name}".`);
      const handler = this[`_cmd_${name}`];
      if (typeof handler !== 'function') throw new Error(`Command "${name}" is not wired up.`);
      const outcome = handler.call(this, safeArgs, meta) || {};
      if (outcome.ok === false) throw new Error(outcome.error || 'Command rejected.');
      const message = outcome.message || `${name} complete.`;
      this.seq += 1;
      record = {
        seq: this.seq,
        name,
        args: safeArgs,
        ok: true,
        message,
        result: outcome.result ?? null,
        source,
        at,
      };
      this.history.push({ seq: record.seq, name, args: safeArgs, ok: true, message, source, at });
      if (this.history.length > 80) this.history.splice(0, this.history.length - 80);
      this.lastResult = record;
      this.revision += 1;
      this._emit({ type: 'command', ...record });
      this._emit({ type: 'change', reason: name, command: record });
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      this.seq += 1;
      record = {
        seq: this.seq,
        name,
        args: safeArgs,
        ok: false,
        message,
        error: message,
        result: null,
        source,
        at,
      };
      this.history.push({ seq: record.seq, name, args: safeArgs, ok: false, message, source, at });
      if (this.history.length > 80) this.history.splice(0, this.history.length - 80);
      this.lastResult = record;
      this._emit({ type: 'command', ...record });
      this._emit({ type: 'change', reason: name, command: record });
    }
    return record;
  }

  // ── 1. open_app ───────────────────────────────────────────────────────────

  _cmd_open_app(args) {
    const slot = args.slot ?? 'auto';
    if (!SLOTS.includes(slot)) throw new Error(`Unknown slot "${slot}". Use: ${SLOTS.join(', ')}.`);
    if (args.kind != null && !KINDS.includes(args.kind)) throw new Error(`Unknown kind "${args.kind}". Use: ${KINDS.join(', ')}.`);
    const app = this._resolveApp(args.target);
    const win = this._openInternal(app, {
      kind: args.kind || app.kind,
      widthMeters: args.widthMeters,
      aspectRatio: args.aspectRatio,
      curveDeg: args.curveDeg,
      focus: true,
    });
    this.focusId = win.id;
    if (slot === 'auto') {
      this._arrangeInternal(this.layout, { resetManual: false });
    } else {
      this._placeExplicit(win, slot);
    }
    return {
      message: `Opened ${win.title} · ${win.w.toFixed(2)}m panel${slot !== 'auto' ? ` (${slot})` : ''} in ${LAYOUT_BY_ID[this.layout].label}.`,
      result: { window: this._windowBrief(win), layout: this.layout, totalWindows: this.windows.length },
    };
  }

  // ── 2. close_app ──────────────────────────────────────────────────────────

  _cmd_close_app(args) {
    if (args.closeAll === true) {
      const before = this.windows.length;
      const kept = [];
      const focusId = this.focusId;
      let focusKept = false;
      let closed = 0;
      for (const win of this.windows) {
        if (win.pinned) {
          kept.push(win);
          if (win.id === focusId) focusKept = true;
        } else {
          closed += 1;
        }
      }
      if (!closed) {
        return {
          message: before ? `All ${before} open panels are pinned — nothing closed.` : 'No floating panels are open.',
          result: { closed: 0, remaining: before },
        };
      }
      this.windows = kept;
      if (!focusKept) this.focusId = kept[kept.length - 1]?.id ?? null;
      return {
        message: `Closed ${closed} floating panel${closed === 1 ? '' : 's'} · ${kept.length} pinned stayed anchored.`,
        result: { closed, remaining: kept.length },
      };
    }
    const win = this._resolveWindow(args);
    const remaining = [];
    for (const candidate of this.windows) {
      if (candidate.id !== win.id) remaining.push(candidate);
    }
    this.windows = remaining;
    if (this.focusId === win.id) this.focusId = this._focusTarget();
    return {
      message: `Closed ${win.title} · ${remaining.length} panel${remaining.length === 1 ? '' : 's'} still floating.`,
      result: { closed: 1, windowId: win.id, remaining: remaining.length },
    };
  }

  // ── 3. focus_window ───────────────────────────────────────────────────────

  _cmd_focus_window(args) {
    const win = this._resolveWindow(args);
    win.parked = false;
    if (!win.pinned) win.manual = false;
    this.focusId = win.id;
    this._arrangeInternal(this.layout, { resetManual: false });
    return {
      message: win.pinned
        ? `Focused ${win.title} · pinned ${ANCHOR_LABELS[win.anchorMode]} anchor locked.`
        : `Focused ${win.title} · pulled into the 70° sweet spot.`,
      result: { window: this._windowBrief(win), layout: this.layout },
    };
  }

  // ── 4. arrange_workspace ──────────────────────────────────────────────────

  _cmd_arrange_workspace(args) {
    if (!LAYOUT_SET.has(args.layout)) {
      throw new Error(`Unknown layout "${args.layout}". Use one of: ${LAYOUTS.join(', ')}.`);
    }
    let curvatureDeg = null;
    if (args.curvatureDeg != null) {
      curvatureDeg = num(args.curvatureDeg);
      if (!Number.isFinite(curvatureDeg)) throw new Error('curvatureDeg must be a number from 0 to 60.');
    }
    let radiusMeters = null;
    if (args.radiusMeters != null) {
      radiusMeters = num(args.radiusMeters);
      if (!Number.isFinite(radiusMeters)) throw new Error('radiusMeters must be a number from 1.0 to 4.5.');
    }
    const info = this._arrangeInternal(args.layout, { resetManual: true, curvatureDeg, radiusMeters });
    if (this.focusId && this.windows.find((w) => w.id === this.focusId)?.parked) {
      this.focusId = this.windows.find((w) => !w.parked)?.id ?? null;
    }
    const extras = [];
    if (Number.isFinite(radiusMeters)) extras.push(`radius ${clamp(radiusMeters, 1.0, 4.5).toFixed(1)}m`);
    if (Number.isFinite(curvatureDeg)) extras.push(`curve ${Math.round(clamp(curvatureDeg, 0, 60))}°`);
    const pinnedSkipped = info.skipped;
    return {
      message: `Arranged ${info.arranged} panel${info.arranged === 1 ? '' : 's'} → ${LAYOUT_BY_ID[args.layout].label}${extras.length ? ` · ${extras.join(' · ')}` : ''}${pinnedSkipped ? ` · ${pinnedSkipped} pinned kept anchored` : ''}.`,
      result: { layout: args.layout, arranged: info.arranged, skipped: pinnedSkipped, curvatureDeg, radiusMeters },
    };
  }

  // ── 5. move_resize_window ─────────────────────────────────────────────────

  _cmd_move_resize_window(args) {
    const win = this._resolveWindow({ windowId: args.windowId, titleMatch: args.titleMatch });
    const changed = [];
    if (args.x != null) {
      const x = num(args.x);
      if (!Number.isFinite(x)) throw new Error('x must be a number.');
      win.x = clamp(x, -6, 6);
      changed.push('x');
    }
    if (args.y != null) {
      const y = num(args.y);
      if (!Number.isFinite(y)) throw new Error('y must be a number.');
      win.y = clamp(y, -3, 3);
      changed.push('y');
    }
    if (args.z != null) {
      const z = num(args.z);
      if (!Number.isFinite(z)) throw new Error('z must be a number.');
      win.z = clamp(z, 0.9, 5.0);
      changed.push('z');
    }
    if (args.scale != null) {
      const scale = num(args.scale);
      if (!Number.isFinite(scale)) throw new Error('scale must be a number from 0.4 to 3.0.');
      win.w = round(clamp(win.w * clamp(scale, 0.4, 3.0), 0.35, 4.0), 4);
      win.h = round(win.w / win.aspect, 4);
      changed.push('scale');
    }
    if (args.curveDeg != null) {
      const curve = num(args.curveDeg);
      if (!Number.isFinite(curve)) throw new Error('curveDeg must be a number from 0 to 60.');
      win.curve = round(clamp(curve, 0, 60), 2);
      changed.push('curveDeg');
    }
    if (changed.length) {
      win.manual = true;
      win.parked = false;
      this.focusId = win.id;
    }
    return {
      message: changed.length
        ? `Moved ${win.title} → ${win.w.toFixed(2)}m wide · ${Math.round(win.curve)}° curve · ${win.z.toFixed(2)}m away.`
        : `${win.title} is ${win.w.toFixed(2)}m wide at ${win.z.toFixed(2)}m · ${Math.round(win.curve)}° curve.`,
      result: { window: this._windowBrief(win), changed },
    };
  }

  // ── 6. pin_window ─────────────────────────────────────────────────────────

  _cmd_pin_window(args) {
    if (!ANCHORS.includes(args.anchorMode)) {
      throw new Error(`Unknown anchorMode "${args.anchorMode}". Use: ${ANCHORS.join(', ')}.`);
    }
    const win = this._resolveWindow({ windowId: args.windowId, titleMatch: args.titleMatch });
    const wasPinnedSame = win.pinned && (win.anchorMode === args.anchorMode || args.unpin === true);
    if (wasPinnedSame || args.unpin === true) {
      win.pinned = false;
      return {
        message: `Unpinned ${win.title} · back to free-floating placement.`,
        result: { windowId: win.id, title: win.title, pinned: false, anchorMode: win.anchorMode },
      };
    }
    win.pinned = true;
    win.anchorMode = args.anchorMode;
    win.parked = false;
    return {
      message: `Pinned ${win.title} · ${ANCHOR_LABELS[args.anchorMode]} anchor locked.`,
      result: { windowId: win.id, title: win.title, pinned: true, anchorMode: win.anchorMode },
    };
  }

  // ── 7. switch_mode ────────────────────────────────────────────────────────

  _cmd_switch_mode(args) {
    if (!MODE_BY_ID[args.mode] || !MODE_PRESETS[args.mode]) {
      throw new Error(`Unknown mode "${args.mode}". Use: ${MODES.map((mode) => mode.id).join(', ')}.`);
    }
    const before = this.windows.length;
    this._applyMode(args.mode);
    const mode = MODE_BY_ID[args.mode];
    return {
      message: `Switched to ${mode.label} · ${this.refreshHz}Hz · dim ${this.dimming}/5 · ${LAYOUT_BY_ID[this.layout].label}.`,
      result: {
        mode: this.mode,
        layout: this.layout,
        dimming: this.dimming,
        refreshHz: this.refreshHz,
        brightness: this.brightness,
        curvatureDeg: mode.curvatureDeg,
        focusId: this.focusId,
        windows: this.windows.length,
        added: this.windows.length - before,
      },
    };
  }

  // ── 8. set_electrochromic_dimming ─────────────────────────────────────────

  _cmd_set_electrochromic_dimming(args) {
    if (args.auto === true) {
      this.autoDimming = true;
      this.dimming = MODE_BY_ID[this.mode].defaultDimming;
      return {
        message: `Auto dimming engaged → level ${this.dimming}/5 · ${DIM_LABELS[this.dimming]} for ${MODE_BY_ID[this.mode].label}.`,
        result: { level: this.dimming, auto: true, label: DIM_LABELS[this.dimming] },
      };
    }
    if (args.level == null) {
      return {
        message: `Electrochromic dimming at level ${this.dimming}/5 · ${DIM_LABELS[this.dimming]}.`,
        result: { level: this.dimming, auto: this.autoDimming, label: DIM_LABELS[this.dimming] },
      };
    }
    const raw = num(args.level);
    if (!Number.isFinite(raw)) throw new Error('level must be a number from 0 to 5.');
    const level = clamp(Math.round(raw), 0, 5);
    this.autoDimming = false;
    this.dimming = level;
    return {
      message: `Electrochromic dimming → level ${level}/5 · ${DIM_LABELS[level]}.`,
      result: { level, auto: false, label: DIM_LABELS[level] },
    };
  }

  // ── 9. set_refresh_rate ───────────────────────────────────────────────────

  _cmd_set_refresh_rate(args) {
    const hz = num(args.hz);
    if (!REFRESH_RATES.includes(hz)) throw new Error('hz must be 72, 90 or 120.');
    this.refreshHz = hz;
    const note = hz === 120 ? 'low-latency Hyper Gaming' : hz === 72 ? 'battery saver' : 'balanced';
    return {
      message: `Micro-OLED refresh locked to ${hz}Hz · ${note}.`,
      result: { hz, note },
    };
  }

  // ── 10. set_display_brightness ────────────────────────────────────────────

  _cmd_set_display_brightness(args) {
    const raw = num(args.percent);
    if (!Number.isFinite(raw)) throw new Error('percent must be a number from 5 to 100.');
    const percent = clamp(Math.round(raw), 5, 100);
    this.brightness = percent;
    const nits = Math.round((1050 * percent) / 100);
    return {
      message: `Micro-OLED brightness → ${percent}% · ${nits} nits peak.`,
      result: { percent, nits },
    };
  }

  // ── 11. media_control ─────────────────────────────────────────────────────

  _cmd_media_control(args) {
    const action = args.action;
    if (!MEDIA_ACTIONS.includes(action)) {
      throw new Error(`Unknown media action "${action}". Use: ${MEDIA_ACTIONS.join(', ')}.`);
    }
    const m = this.media;
    const secondsRaw = num(args.seconds);
    const seconds = Number.isFinite(secondsRaw) ? clamp(secondsRaw, 1, 3600) : 10;
    let message = '';
    switch (action) {
      case 'play':
        m.playing = true;
        message = `Playback rolling from ${formatTime(m.position)} · spatial audio anchored.`;
        break;
      case 'pause':
        m.playing = false;
        message = `Playback paused at ${formatTime(m.position)}.`;
        break;
      case 'toggle':
        m.playing = !m.playing;
        message = m.playing ? `Playback resumed at ${formatTime(m.position)}.` : `Playback paused at ${formatTime(m.position)}.`;
        break;
      case 'next':
        m.trackIndex += 1;
        m.position = 0;
        m.playing = true;
        message = 'Skipped to the next title in the queue.';
        break;
      case 'previous':
        m.trackIndex = Math.max(0, m.trackIndex - 1);
        m.position = 0;
        message = 'Back to the previous title.';
        break;
      case 'seek_forward':
        m.position = clamp(m.position + seconds, 0, m.duration);
        message = `Seek +${seconds}s → ${formatTime(m.position)}.`;
        break;
      case 'seek_back':
        m.position = clamp(m.position - seconds, 0, m.duration);
        message = `Seek −${seconds}s → ${formatTime(m.position)}.`;
        break;
      case 'toggle_subtitles':
        m.subtitles = !m.subtitles;
        message = `Spatial subtitles ${m.subtitles ? 'on' : 'off'} · word-synced captions.`;
        break;
      case 'toggle_ambient_glow':
        m.ambientGlow = !m.ambientGlow;
        message = `Ambient theater glow ${m.ambientGlow ? 'on' : 'off'}.`;
        break;
      default:
        break;
    }
    return {
      message,
      result: {
        action,
        playing: m.playing,
        position: round(m.position, 1),
        duration: m.duration,
        subtitles: m.subtitles,
        ambientGlow: m.ambientGlow,
        trackIndex: m.trackIndex,
      },
    };
  }

  // ── 12. audio_control ─────────────────────────────────────────────────────

  _cmd_audio_control(args) {
    const audio = { ...this.audio };
    const parts = [];
    if (args.volumePercent != null) {
      const v = num(args.volumePercent);
      if (!Number.isFinite(v)) throw new Error('volumePercent must be a number from 0 to 100.');
      audio.volumePercent = clamp(Math.round(v), 0, 100);
      parts.push(`volume ${audio.volumePercent}%`);
    }
    if (args.mute != null) {
      if (typeof args.mute !== 'boolean') throw new Error('mute must be a boolean.');
      audio.muted = args.mute;
      parts.push(args.mute ? 'muted' : 'unmuted');
    }
    if (args.eqPreset != null) {
      if (!EQ_PRESETS.includes(args.eqPreset)) throw new Error(`Unknown eqPreset "${args.eqPreset}". Use: ${EQ_PRESETS.join(', ')}.`);
      audio.eqPreset = args.eqPreset;
      parts.push(`${EQ_LABELS[args.eqPreset]} EQ`);
    }
    if (args.spatialAnchorAudio != null) {
      if (typeof args.spatialAnchorAudio !== 'boolean') throw new Error('spatialAnchorAudio must be a boolean.');
      audio.spatialAnchorAudio = args.spatialAnchorAudio;
      parts.push(args.spatialAnchorAudio ? 'per-window spatial anchors on' : 'spatial anchors off');
    }
    if (!parts.length) throw new Error('audio_control needs volumePercent, mute, eqPreset or spatialAnchorAudio.');
    this.audio = audio;
    return {
      message: `Bose open-ear spatial audio → ${parts.join(' · ')}.`,
      result: { ...this.audio },
    };
  }

  // ── 13. launch_blood_xr_world ─────────────────────────────────────────────

  _cmd_launch_blood_xr_world(args) {
    const world = this._resolveWorld(args.worldId);
    const immersive = args.immersive !== false;
    this.xr.worldId = world.id;
    this.xr.immersive = immersive;
    this.xr.backdrop = world.backdrop;
    this.xr.accentColorHex = world.color;
    this.xr.gridIntensity = 0.55;
    this.xr.ambientParticles = true;
    this.xr.launchedAt += 1;

    let win =
      this.windows.find((w) => w.worldId === world.id && w.kind === 'blood_xr_world' && !w.parked) ||
      this.windows.find((w) => w.worldId === world.id && w.kind === 'blood_xr_world');
    let created = false;
    if (win) {
      win.parked = false;
      win.manual = false;
    } else {
      win = this._openInternal(world.appId, { focus: false });
      created = true;
    }
    this.focusId = win.id;
    this._arrangeInternal(this.layout, { resetManual: false });
    return {
      message: `Launched ${world.title} inside Blood Aura · ${immersive ? 'Full Space immersion' : 'bounded Spatial Container'} · ${BACKDROP_LABELS[world.backdrop]}.`,
      result: { worldId: world.id, windowId: win.id, immersive, backdrop: this.xr.backdrop, accentColorHex: this.xr.accentColorHex, created },
    };
  }

  // ── 14. mutate_xr_scene ───────────────────────────────────────────────────

  _cmd_mutate_xr_scene(args) {
    const patch = {};
    if (args.accentColorHex != null) {
      const hex = String(args.accentColorHex).trim();
      if (!/^#[0-9a-fA-F]{6}$/.test(hex)) throw new Error('accentColorHex must look like #ff2e58.');
      patch.accentColorHex = hex.toLowerCase();
    }
    if (args.gridIntensity != null) {
      const value = num(args.gridIntensity);
      if (!Number.isFinite(value)) throw new Error('gridIntensity must be a number from 0 to 1.');
      patch.gridIntensity = clamp(value, 0, 1);
    }
    if (args.ambientParticles != null) {
      if (typeof args.ambientParticles !== 'boolean') throw new Error('ambientParticles must be a boolean.');
      patch.ambientParticles = args.ambientParticles;
    }
    if (args.backdrop != null) {
      if (!BACKDROPS.includes(args.backdrop)) throw new Error(`Unknown backdrop "${args.backdrop}". Use: ${BACKDROPS.join(', ')}.`);
      patch.backdrop = args.backdrop;
    }
    if (!Object.keys(patch).length) {
      throw new Error('mutate_xr_scene needs at least one of accentColorHex, gridIntensity, ambientParticles or backdrop.');
    }
    let activatedHub = false;
    if (!this.xr.worldId) {
      this.xr.worldId = 'aura-hub';
      this.xr.immersive = true;
      this.xr.backdrop = WORLD_BY_ID['aura-hub'].backdrop;
      this.xr.accentColorHex = WORLD_BY_ID['aura-hub'].color;
      this.xr.gridIntensity = 0.45;
      activatedHub = true;
    }
    Object.assign(this.xr, patch);
    return {
      message: `Blood XR scene mutated → ${BACKDROP_LABELS[this.xr.backdrop]} · accent ${this.xr.accentColorHex} · grid ${Math.round(this.xr.gridIntensity * 100)}%${this.xr.ambientParticles ? ' · particles on' : ' · particles off'}.`,
      result: {
        worldId: this.xr.worldId,
        backdrop: this.xr.backdrop,
        accentColorHex: this.xr.accentColorHex,
        gridIntensity: round(this.xr.gridIntensity, 3),
        ambientParticles: this.xr.ambientParticles,
        activatedStage: activatedHub,
      },
    };
  }

  // ── 15. gaming_profile ────────────────────────────────────────────────────

  _cmd_gaming_profile(args) {
    const fields = [
      ['dpInEnabled', 'DP-In passthrough'],
      ['lowLatencyMode', 'X1S low-latency'],
      ['fpsOverlay', 'FPS HUD'],
      ['crosshairHud', 'crosshair HUD'],
    ];
    const parts = [];
    for (const [key, label] of fields) {
      if (args[key] == null) continue;
      if (typeof args[key] !== 'boolean') throw new Error(`${key} must be a boolean.`);
      this.gaming[key] = args[key];
      parts.push(`${label} ${args[key] ? 'on' : 'off'}`);
    }
    if (!parts.length) throw new Error('gaming_profile needs at least one boolean field: dpInEnabled, lowLatencyMode, fpsOverlay, crosshairHud.');
    return {
      message: `Hyper Gaming profile → ${parts.join(' · ')}.`,
      result: { ...this.gaming },
    };
  }

  // ── 16. set_voice_persona ─────────────────────────────────────────────────

  _cmd_set_voice_persona(args) {
    const hasAny = args.voiceId != null || args.language != null || args.speechRate != null || args.spatialCaptions != null;
    if (!hasAny) throw new Error('set_voice_persona needs voiceId, language, speechRate or spatialCaptions.');
    const next = { ...this.voice };
    if (args.voiceId != null) {
      const id = resolveVoiceId(args.voiceId);
      if (!id) throw new Error(`Unknown NeuTTS voice "${args.voiceId}". There are ${VOICES.length} built-in voices.`);
      const voice = VOICE_BY_ID[id];
      next.voiceId = id;
      next.language = voice.locale;
    }
    if (args.language != null) {
      const locale = resolveLocaleCode(args.language);
      if (!locale || !LOCALES.includes(locale)) throw new Error(`Unsupported language "${args.language}". Use: ${LOCALES.join(', ')}.`);
      next.language = locale;
    }
    if (args.speechRate != null) {
      const rate = num(args.speechRate);
      if (!Number.isFinite(rate)) throw new Error('speechRate must be a number from 0.75 to 1.5.');
      next.speechRate = Math.round(clamp(rate, 0.75, 1.5) * 100) / 100;
    }
    if (args.spatialCaptions != null) {
      if (typeof args.spatialCaptions !== 'boolean') throw new Error('spatialCaptions must be a boolean.');
      next.spatialCaptions = args.spatialCaptions;
    }
    this.voice = { ...this.voice, ...next };
    const active = VOICE_BY_ID[this.voice.voiceId];
    return {
      message: `NeuTTS voice → ${active.name} · ${active.style} · ${this.voice.language} · ${this.voice.speechRate}×${this.voice.spatialCaptions ? ' · spatial captions on' : ''}.`,
      result: {
        voiceId: this.voice.voiceId,
        voiceName: active.name,
        voiceStyle: active.style,
        language: this.voice.language,
        speechRate: this.voice.speechRate,
        spatialCaptions: this.voice.spatialCaptions,
      },
    };
  }

  // ── 17. start_voice_clone ─────────────────────────────────────────────────

  _cmd_start_voice_clone(args) {
    const rawName = String(args.voiceName ?? '').trim();
    if (!rawName) throw new Error('start_voice_clone needs a voiceName for the cloned voice.');
    const name = rawName.slice(0, 32);
    let language = this.voice.language;
    if (args.language != null) {
      const locale = resolveLocaleCode(args.language);
      if (!locale) throw new Error(`Unsupported language "${args.language}".`);
      language = locale;
    }
    const clone = {
      id: `clone-${slugify(name) || 'voice'}`,
      name,
      language,
      createdAt: Date.now(),
      sampleSeconds: 6,
      format: '.mtv',
      model: 'NeuTTS Mini 1',
      status: 'recording',
    };
    this.voice = { ...this.voice, clone };
    return {
      message: `Recording a 5–8s sample for "${name}" through the 4-mic array · NeuTTS Mini 1 will compile it into a local ${clone.id}.mtv voice.`,
      result: { clone },
    };
  }

  // ── 18. save_workspace_snapshot ───────────────────────────────────────────

  _captureSnapshot(name) {
    const copy = (value) => JSON.parse(JSON.stringify(value));
    return {
      name,
      savedAt: Date.now(),
      mode: this.mode,
      layout: this.layout,
      dimming: this.dimming,
      autoDimming: this.autoDimming,
      refreshHz: this.refreshHz,
      brightness: this.brightness,
      theme: this.theme,
      borderGlow: this.borderGlow,
      panelOpacity: this.panelOpacity,
      focusId: this.focusId,
      voice: copy(this.voice),
      audio: copy(this.audio),
      media: copy(this.media),
      gaming: copy(this.gaming),
      hands: copy(this.hands),
      xr: copy(this.xr),
      windows: copy(this.windows),
    };
  }

  _cmd_save_workspace_snapshot(args) {
    const name = String(args.name ?? '').trim();
    if (!name) throw new Error('save_workspace_snapshot needs a name.');
    const clean = name.slice(0, 48);
    const existing = [...this.snapshots.keys()].find((key) => key.toLowerCase() === clean.toLowerCase());
    const snapshot = this._captureSnapshot(clean);
    this.snapshots.set(existing || clean, snapshot);
    return {
      message: `Saved workspace "${existing || clean}" · ${snapshot.windows.length} panel${snapshot.windows.length === 1 ? '' : 's'} · ${MODE_BY_ID[snapshot.mode].label}.`,
      result: { name: existing || clean, windows: snapshot.windows.length, mode: snapshot.mode, layout: snapshot.layout },
    };
  }

  // ── 19. load_workspace_snapshot ───────────────────────────────────────────

  _cmd_load_workspace_snapshot(args) {
    const name = String(args.name ?? '').trim();
    if (!name) throw new Error('load_workspace_snapshot needs a name.');
    const key = [...this.snapshots.keys()].find((candidate) => candidate.toLowerCase() === name.toLowerCase());
    if (!key) {
      const available = [...this.snapshots.keys()];
      throw new Error(`No saved workspace named "${name}".${available.length ? ` Saved: ${available.join(', ')}.` : ' Save one with save_workspace_snapshot first.'}`);
    }
    const snap = JSON.parse(JSON.stringify(this.snapshots.get(key)));
    this.mode = MODE_BY_ID[snap.mode] ? snap.mode : 'command_center';
    this.layout = LAYOUTS.includes(snap.layout) ? snap.layout : 'panoramic_arc';
    this.dimming = clamp(Math.round(Number(snap.dimming) || 0), 0, 5);
    this.autoDimming = Boolean(snap.autoDimming);
    this.refreshHz = REFRESH_RATES.includes(snap.refreshHz) ? snap.refreshHz : 90;
    this.brightness = clamp(Math.round(Number(snap.brightness) || 85), 5, 100);
    this.theme = THEMES[snap.theme] ? snap.theme : 'blood_crimson';
    this.borderGlow = clamp(Number(snap.borderGlow) || 0, 0, 1);
    this.panelOpacity = clamp(Number(snap.panelOpacity) || 0.62, 0.4, 1.0);
    this.voice = { ...this.voice, ...(snap.voice || {}) };
    this.audio = { ...this.audio, ...(snap.audio || {}) };
    this.media = { ...this.media, ...(snap.media || {}) };
    this.gaming = { ...this.gaming, ...(snap.gaming || {}) };
    this.hands = { ...this.hands, ...(snap.hands || {}) };
    this.xr = { ...this.xr, ...(snap.xr || {}) };
    this.windows = Array.isArray(snap.windows) ? snap.windows : [];
    this.focusId = this._focusTarget(snap.focusId);
    for (const win of this.windows) {
      const match = /^panel-(\d+)$/.exec(win.id || '');
      if (match) this.nextId = Math.max(this.nextId, Number(match[1]) + 1);
    }
    return {
      message: `Restored workspace "${key}" · ${this.windows.length} panel${this.windows.length === 1 ? '' : 's'} · ${MODE_BY_ID[this.mode].label}.`,
      result: { name: key, windows: this.windows.length, mode: this.mode, layout: this.layout, focusId: this.focusId },
    };
  }

  // ── 20. recenter_space ────────────────────────────────────────────────────

  _cmd_recenter_space(args) {
    const includePinned = args.includePinned === true;
    this.recenterToken += 1;
    const info = this._arrangeInternal(this.layout, { resetManual: true, includePinned });
    return {
      message: info.arranged
        ? `Recentered spatial origin${includePinned ? ' · pinned anchors re-seated' : ''} · ${info.arranged} panel${info.arranged === 1 ? '' : 's'} realigned.`
        : `Recentered spatial origin${includePinned ? ' · pinned anchors re-seated' : ''} · no free panels to move.`,
      result: { recenterToken: this.recenterToken, panels: info.arranged, includePinned, layout: this.layout },
    };
  }

  // ── 21. toggle_hand_rays ──────────────────────────────────────────────────

  _cmd_toggle_hand_rays(args) {
    const parts = [];
    if (args.raysVisible != null) {
      if (typeof args.raysVisible !== 'boolean') throw new Error('raysVisible must be a boolean.');
      this.hands.raysVisible = args.raysVisible;
      parts.push(`hand rays ${args.raysVisible ? 'visible' : 'hidden'}`);
    }
    if (args.palmMenuHand != null) {
      if (!PALM_HANDS.includes(args.palmMenuHand)) throw new Error(`palmMenuHand must be one of: ${PALM_HANDS.join(', ')}.`);
      this.hands.palmMenuHand = args.palmMenuHand;
      parts.push(`palm radial menu → ${args.palmMenuHand} hand`);
    }
    if (args.puckTouchpadMode != null) {
      if (!PUCK_MODES.includes(args.puckTouchpadMode)) throw new Error(`puckTouchpadMode must be one of: ${PUCK_MODES.join(', ')}.`);
      this.hands.puckTouchpadMode = args.puckTouchpadMode;
      parts.push(`puck touchpad → ${PUCK_LABELS[args.puckTouchpadMode].toLowerCase()}`);
    }
    if (!parts.length) {
      this.hands.raysVisible = !this.hands.raysVisible;
      parts.push(`hand rays ${this.hands.raysVisible ? 'visible' : 'hidden'}`);
    }
    return {
      message: `Hand input → ${parts.join(' · ')}.`,
      result: { ...this.hands },
    };
  }

  // ── 22. customize_theme ───────────────────────────────────────────────────

  _cmd_customize_theme(args) {
    const parts = [];
    if (args.preset != null) {
      if (!THEMES[args.preset]) throw new Error(`Unknown theme preset "${args.preset}". Use: ${Object.keys(THEMES).join(', ')}.`);
      this.theme = args.preset;
      parts.push(THEMES[args.preset].label);
    }
    if (args.borderGlow != null) {
      const glow = num(args.borderGlow);
      if (!Number.isFinite(glow)) throw new Error('borderGlow must be a number from 0 to 1.');
      this.borderGlow = clamp(glow, 0, 1);
      parts.push(`rim glow ${Math.round(this.borderGlow * 100)}%`);
    }
    if (args.panelOpacity != null) {
      const opacity = num(args.panelOpacity);
      if (!Number.isFinite(opacity)) throw new Error('panelOpacity must be a number from 0.4 to 1.0.');
      this.panelOpacity = clamp(opacity, 0.4, 1.0);
      parts.push(`panel opacity ${Math.round(this.panelOpacity * 100)}%`);
    }
    if (!parts.length) throw new Error('customize_theme needs preset, borderGlow or panelOpacity.');
    return {
      message: `Spatial glass theme → ${parts.join(' · ')}.`,
      result: { preset: this.theme, borderGlow: round(this.borderGlow, 3), panelOpacity: round(this.panelOpacity, 3) },
    };
  }

  // ── 23. list_open_windows ─────────────────────────────────────────────────

  _cmd_list_open_windows() {
    const focus = this._focusedWindow();
    const mode = MODE_BY_ID[this.mode];
    const layout = LAYOUT_BY_ID[this.layout];
    const windows = this.windows.map((win) => this._windowBrief(win));
    const parked = windows.filter((win) => win.parked).length;
    const message = windows.length
      ? `${windows.length} floating panel${windows.length === 1 ? '' : 's'} open${parked ? ` (${parked} parked)` : ''} · focused: ${focus ? focus.title : 'none'} · ${mode.label} / ${layout.label} · ${this.refreshHz}Hz.`
      : `No floating panels open · ${mode.label} / ${layout.label} · use + Spawn App to begin.`;
    return {
      message,
      result: {
        count: windows.length,
        focusId: focus?.id ?? null,
        mode: this.mode,
        layout: this.layout,
        refreshHz: this.refreshHz,
        dimming: this.dimming,
        brightness: this.brightness,
        theme: this.theme,
        windows,
      },
    };
  }

  // ── 24. capture_spatial_moment ────────────────────────────────────────────

  _cmd_capture_spatial_moment(args) {
    if (!CAPTURE_KINDS.includes(args.kind)) throw new Error("kind must be 'photo' or 'clip_15s'.");
    this.captureCount += 1;
    const filename = `blood-aura-${args.kind === 'photo' ? 'photo' : 'clip'}-${String(this.captureCount).padStart(3, '0')}.${args.kind === 'photo' ? 'png' : 'mp4'}`;
    this.lastCapture = { kind: args.kind, filename, at: Date.now(), seq: this.captureCount, count: this.captureCount };
    return {
      message:
        args.kind === 'photo'
          ? `Spatial photo captured · ${filename} · RGB camera + floating UI (privacy LED on).`
          : `15-second spatial clip captured · ${filename} · 120Hz HUD baked in.`,
      result: { ...this.lastCapture },
    };
  }

  // ── Direct manipulation helpers (pointer, dock, sliders) ──────────────────

  setFocus(id) {
    if (!this.windows.some((w) => w.id === id)) return false;
    if (this.focusId === id) return true;
    this.focusId = id;
    this._touch('focus');
    return true;
  }

  updateWindow(id, patch = {}) {
    const win = this.windows.find((w) => w.id === id);
    if (!win) return null;
    let changed = false;
    for (const key of ['x', 'y', 'z']) {
      const value = num(patch[key]);
      if (Number.isFinite(value) && patch[key] !== undefined) {
        win[key] = key === 'z' ? clamp(value, 0.9, 5.0) : clamp(value, key === 'x' ? -6 : -3, key === 'x' ? 6 : 3);
        changed = true;
      }
    }
    if (patch.w !== undefined) {
      const value = num(patch.w);
      if (Number.isFinite(value)) {
        win.w = round(clamp(value, 0.35, 4.0), 4);
        win.h = round(win.w / win.aspect, 4);
        changed = true;
      }
    }
    if (patch.curve !== undefined) {
      const value = num(patch.curve);
      if (Number.isFinite(value)) {
        win.curve = round(clamp(value, 0, 60), 2);
        changed = true;
      }
    }
    if (patch.manual !== false && changed) {
      win.manual = true;
      win.parked = false;
    }
    if (changed && patch.silent !== true) this._touch('update-window', { windowId: id });
    return win;
  }

  closeWindow(id) {
    let win = null;
    const remaining = [];
    for (const candidate of this.windows) {
      if (candidate.id === id) {
        if (!win) win = candidate;
      } else {
        remaining.push(candidate);
      }
    }
    if (!win) return null;
    this.windows = remaining;
    if (this.focusId === id) this.focusId = this._focusTarget();
    this._touch('close-window', { windowId: id });
    return win;
  }

  parkWindow(id = null) {
    const win = id ? this.windows.find((w) => w.id === id) : this._focusedWindow();
    if (!win) return null;
    win.parked = true;
    win.pinned = false;
    if (this.focusId === win.id) {
      const next = this.windows.find((w) => !w.parked);
      this.focusId = next ? next.id : null;
    }
    this._touch('park-window', { windowId: win.id });
    return win;
  }

  unparkWindow(id) {
    const win = this.windows.find((w) => w.id === id);
    if (!win || !win.parked) return null;
    win.parked = false;
    win.manual = false;
    this.focusId = win.id;
    this._arrangeInternal(this.layout, { resetManual: false });
    this._touch('unpark-window', { windowId: id });
    return win;
  }

  togglePin(id) {
    const win = this.windows.find((w) => w.id === id);
    if (!win) return null;
    if (win.pinned) {
      win.pinned = false;
    } else {
      win.pinned = true;
      win.anchorMode = 'world_6dof';
      win.parked = false;
    }
    this._touch('toggle-pin', { windowId: id });
    return win;
  }
}

export default SpatialWorld;
