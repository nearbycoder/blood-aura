// Blood Aura — Aura Studio 3D Voxel Sculpt Lab companion.
// Zero-dependency ES module pairing with the Blood 0.0.22 `aura-studio3d.wasm` world.
// Pure voxel/projection/history/blueprint engines + an additive-optics canvas lab mount.
//
// The WASM world renders the floating 120 Hz turntable inside XREAL Aura; this module
// mirrors its 8³ voxel grid, four neon swatches (Crimson, Cyan, Gold, Violet), X/Z
// symmetry mirroring, template seeds, 30-deep undo/redo history and JSON blueprints.

/* ── Constants ──────────────────────────────────────────────────────────── */

export const VOXEL_WORLD_ID = 'aura-studio3d';
export const VOXEL_WORLD_HREF = './arcade.html?world=aura-studio3d';
export const TARGET_HZ = 120;
export const DEFAULT_GRID_SIZE = 8;
export const MIN_GRID_SIZE = 2;
export const MAX_GRID_SIZE = 24;
export const MAX_HISTORY = 30;
export const HISTORY_LIMIT = MAX_HISTORY;
export const HISTORY_MAX = MAX_HISTORY;
export const MAX_UNDO_DEPTH = MAX_HISTORY;
export const BLUEPRINT_FORMAT = 'blood-aura-voxel-blueprint';
export const BLUEPRINT_VERSION = 1;
export const ISO_YAW = Math.PI / 4;
export const ISO_PITCH = Math.atan(1 / Math.SQRT2); // ≈ 35.264° true isometric elevation

export const VOXEL_LAB_STYLE_ID = 'voxel-sculpt-lab-styles';

/* ── Frozen material palette (matches xr-engine/studio3d/studio3d.blood) ── */

const MATERIAL_LIST = [
  Object.freeze({
    id: 'crimson',
    name: 'Crimson',
    label: 'Blood Crimson',
    hex: '#ff2e58',
    rgb: Object.freeze([255, 46, 88]),
    linear: Object.freeze([1.0, 0.0273, 0.0976]),
  }),
  Object.freeze({
    id: 'cyan',
    name: 'Cyan',
    label: 'Prism Cyan',
    hex: '#38bdf8',
    rgb: Object.freeze([56, 189, 248]),
    linear: Object.freeze([0.0395, 0.5089, 0.9387]),
  }),
  Object.freeze({
    id: 'gold',
    name: 'Gold',
    label: 'Solar Gold',
    hex: '#ffbf3a',
    rgb: Object.freeze([255, 191, 58]),
    linear: Object.freeze([1.0, 0.56, 0.09]),
  }),
  Object.freeze({
    id: 'violet',
    name: 'Violet',
    label: 'Ultraviolet',
    hex: '#b06bff',
    rgb: Object.freeze([176, 107, 255]),
    linear: Object.freeze([0.36, 0.1, 0.92]),
  }),
];

export const VOXEL_MATERIALS = Object.freeze(
  Object.fromEntries(MATERIAL_LIST.map((material) => [material.id, material])),
);
export const VOXEL_MATERIAL_IDS = Object.freeze(MATERIAL_LIST.map((material) => material.id));
export const VOXEL_MATERIAL_LIST = Object.freeze(MATERIAL_LIST);
export const DEFAULT_MATERIAL = 'cyan';

/* ── Small helpers ──────────────────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

function finiteNumber(value, fallback) {
  const n = Number(value);
  return Number.isFinite(n) ? n : fallback;
}

function toInteger(value, fallback) {
  const n = Number(value);
  return Number.isFinite(n) ? Math.trunc(n) : fallback;
}

function normalizeSize(size) {
  const n = toInteger(size, DEFAULT_GRID_SIZE);
  return clamp(n, MIN_GRID_SIZE, MAX_GRID_SIZE);
}

const cellKey = (x, y, z) => `${x},${y},${z}`;

/** Normalises a material ID (case-insensitive) or returns null when unknown. */
export function normalizeMaterial(material) {
  if (typeof material !== 'string') return null;
  const id = material.trim().toLowerCase();
  return VOXEL_MATERIALS[id] ? id : null;
}

/** Normalises a template name (case/space/dash insensitive) or returns null. */
export function normalizeTemplateName(name) {
  if (typeof name !== 'string') return null;
  const key = name.trim().toLowerCase().replace(/[\s_-]+/g, ' ');
  for (const canonical of Object.keys(VOXEL_TEMPLATES)) {
    const candidate = canonical.toLowerCase().replace(/[\s_-]+/g, ' ');
    if (candidate === key) return canonical;
  }
  return null;
}

/* ── Templates (coords fit the default 8³ grid; Clear Grid is empty) ───── */

function voxel(x, y, z, material) {
  return Object.freeze({ x, y, z, material });
}

function deepFreezeList(list) {
  return Object.freeze(list.map((entry) => Object.freeze(entry)));
}

function buildCyberArch() {
  const out = [];
  const add = (x, y, z, material) => out.push(voxel(x, y, z, material));
  // Stepped arch legs mirrored across X, with twin Z rails.
  for (const z of [3, 4]) {
    for (const x of [1, 6]) {
      for (let y = 0; y <= 3; y += 1) add(x, y, z, (y + x) % 2 === 0 ? 'cyan' : 'violet');
      add(x === 1 ? 2 : 5, 4, z, 'cyan');
    }
  }
  // Crown arch + stepped shoulders.
  for (const z of [3, 4]) {
    for (const x of [2, 3, 4, 5]) add(x, 5, z, 'cyan');
    for (const x of [1, 6]) add(x, 5, z, 'cyan');
    for (const x of [2, 5]) add(x, 6, z, 'gold');
  }
  // Central spire rising to the gold beacon.
  for (let y = 0; y <= 6; y += 1) {
    for (const z of [3, 4]) {
      add(3, y, z, y >= 5 ? 'gold' : 'violet');
      add(4, y, z, y >= 6 ? 'gold' : 'crimson');
    }
  }
  for (const [x, z] of [[3, 3], [4, 4], [3, 4], [4, 3]]) add(x, 7, z, 'gold');
  // Shoulder braces and feet.
  for (const [x, z] of [[2, 2], [5, 2], [2, 5], [5, 5]]) add(x, 1, z, 'crimson');
  for (const [x, z] of [[1, 2], [6, 2], [1, 5], [6, 5]]) add(x, 0, z, 'violet');
  return dedupeVoxels(out);
}

function buildOrbitalSpire() {
  const out = [];
  const add = (x, y, z, material) => out.push(voxel(x, y, z, material));
  // Core column.
  for (let y = 0; y <= 7; y += 1) {
    add(3, y, 3, y % 2 === 0 ? 'gold' : 'violet');
    add(4, y, 4, y % 2 === 0 ? 'violet' : 'gold');
  }
  // Orbital rings at three heights.
  for (const [y, material, radius] of [[1, 'cyan', 2], [3, 'crimson', 2], [5, 'cyan', 2], [7, 'violet', 1]]) {
    const c = 3.5;
    for (let x = 0; x < 8; x += 1) {
      for (let z = 0; z < 8; z += 1) {
        const dx = x - c;
        const dz = z - c;
        const d = Math.sqrt(dx * dx + dz * dz);
        if (Math.abs(d - radius) <= 0.45) add(x, y, z, material);
      }
    }
  }
  // Stabiliser fins and beacon.
  for (const [x, z] of [[3, 0], [4, 0], [3, 7], [4, 7], [0, 3], [0, 4], [7, 3], [7, 4]]) {
    add(x, 2, z, 'crimson');
  }
  for (const [x, z] of [[3, 3], [3, 4], [4, 3], [4, 4]]) add(x, 0, z, 'crimson');
  add(2, 7, 3, 'gold');
  add(5, 7, 4, 'gold');
  return dedupeVoxels(out);
}

function buildPrismCube() {
  const out = [];
  const colors = ['crimson', 'cyan', 'gold', 'violet'];
  for (let y = 1; y <= 4; y += 1) {
    for (let x = 2; x <= 5; x += 1) {
      for (let z = 2; z <= 5; z += 1) {
        // Hollow the center so the additive faces glow through it.
        const shell = x === 2 || x === 5 || y === 1 || y === 4 || z === 2 || z === 5;
        if (!shell) continue;
        const idx = (x + y * 2 + z * 3) % colors.length;
        out.push(voxel(x, y, z, colors[idx]));
      }
    }
  }
  // Floating crown + corner studs.
  for (const [x, z] of [[3, 3], [4, 3], [3, 4], [4, 4]]) out.push(voxel(x, 6, z, 'gold'));
  for (const [x, y, z] of [[1, 2, 1], [6, 2, 1], [1, 2, 6], [6, 2, 6]]) out.push(voxel(x, y, z, 'cyan'));
  return dedupeVoxels(out);
}

function buildClearGrid() {
  return [];
}

function dedupeVoxels(list) {
  const map = new Map();
  for (const entry of list) {
    map.set(cellKey(entry.x, entry.y, entry.z), entry);
  }
  return Array.from(map.values()).sort(
    (a, b) => a.y - b.y || a.z - b.z || a.x - b.x || a.material.localeCompare(b.material),
  );
}

const TEMPLATE_DEFS = {
  'Cyber Arch': {
    id: 'cyber-arch',
    name: 'Cyber Arch',
    description: 'Seeded 38-voxel-inspired cyber arch with a gold-beacon central spire.',
    voxels: buildCyberArch(),
  },
  'Orbital Spire': {
    id: 'orbital-spire',
    name: 'Orbital Spire',
    description: 'Twin-column orbital spire ringed with Cyan, Crimson and Violet halos.',
    voxels: buildOrbitalSpire(),
  },
  'Prism Cube': {
    id: 'prism-cube',
    name: 'Prism Cube',
    description: 'Hollow prism-shell cube with four-neon gradient faces and crown studs.',
    voxels: buildPrismCube(),
  },
  'Clear Grid': {
    id: 'clear-grid',
    name: 'Clear Grid',
    description: 'Empty 8³ additive grid ready for freeform sculpting.',
    voxels: buildClearGrid(),
  },
};

export const VOXEL_TEMPLATES = Object.freeze(
  Object.fromEntries(
    Object.entries(TEMPLATE_DEFS).map(([name, def]) => [
      name,
      Object.freeze({
        id: def.id,
        name: def.name,
        description: def.description,
        voxels: deepFreezeList(def.voxels),
      }),
    ]),
  ),
);
export const VOXEL_TEMPLATE_NAMES = Object.freeze(Object.keys(VOXEL_TEMPLATES));
export const DEFAULT_TEMPLATE = 'Cyber Arch';

/* ── Pure voxel grid engine ─────────────────────────────────────────────── */

/** Creates an empty cubic voxel grid (`size³`, default 8). */
export function createVoxelGrid(size = DEFAULT_GRID_SIZE, options = {}) {
  const dim = normalizeSize(size);
  const opts = options && typeof options === 'object' ? options : {};
  const material = normalizeMaterial(opts.material) || DEFAULT_MATERIAL;
  return {
    size: dim,
    voxels: new Map(),
    material,
    mirrorX: Boolean(opts.mirrorX),
    mirrorZ: Boolean(opts.mirrorZ),
    template: normalizeTemplateName(opts.template),
    layer: clamp(toInteger(opts.layer, 0), 0, dim - 1),
  };
}

/** True when x/y/z are integer lattice coordinates inside the grid. */
export function isInBounds(grid, x, y, z) {
  const size = normalizeSize(grid?.size);
  return [x, y, z].every((n) => Number.isInteger(n) && n >= 0 && n < size);
}

/** Returns the frozen voxel record at a cell, or null. */
export function getVoxel(grid, x, y, z) {
  if (!grid || !(grid.voxels instanceof Map)) return null;
  if (!isInBounds(grid, x, y, z)) return null;
  return grid.voxels.get(cellKey(x, y, z)) || null;
}

/** Total occupied voxel count. */
export function countVoxels(grid) {
  return grid && grid.voxels instanceof Map ? grid.voxels.size : 0;
}

/** Returns all voxels in deterministic Y → Z → X order. */
export function listVoxels(grid) {
  if (!grid || !(grid.voxels instanceof Map)) return [];
  return Array.from(grid.voxels.values()).sort(
    (a, b) => a.y - b.y || a.z - b.z || a.x - b.x || a.material.localeCompare(b.material),
  );
}

/** Deep-clones a voxel grid (voxel records themselves are immutable). */
export function cloneVoxelGrid(grid) {
  const size = normalizeSize(grid?.size);
  const copy = createVoxelGrid(size, {
    material: grid?.material,
    mirrorX: grid?.mirrorX,
    mirrorZ: grid?.mirrorZ,
    template: grid?.template,
    layer: grid?.layer,
  });
  if (grid?.voxels instanceof Map) {
    for (const [key, value] of grid.voxels) {
      if (!value) continue;
      copy.voxels.set(key, Object.freeze({
        x: value.x,
        y: value.y,
        z: value.z,
        material: normalizeMaterial(value.material) || DEFAULT_MATERIAL,
      }));
    }
  }
  return copy;
}

/** Returns a fresh grid populated with a template's frozen voxels. */
export function createGridFromTemplate(templateName, size = DEFAULT_GRID_SIZE, options = {}) {
  const canonical = normalizeTemplateName(templateName) || DEFAULT_TEMPLATE;
  const spec = VOXEL_TEMPLATES[canonical];
  const dim = normalizeSize(size);
  const opts = options && typeof options === 'object' ? options : {};
  const grid = createVoxelGrid(dim, { ...opts, template: canonical });
  for (const entry of spec.voxels) {
    if (!isInBounds(grid, entry.x, entry.y, entry.z)) continue;
    grid.voxels.set(cellKey(entry.x, entry.y, entry.z), entry);
  }
  return grid;
}

/**
 * Pure symmetric voxel toggle. Returns a NEW grid and never mutates `grid`.
 *
 * - If `(x, y, z)` is occupied, it and every occupied mirror partner across
 *   the enabled X/Z axes are removed.
 * - If `(x, y, z)` is empty, it is filled with `material`, and empty mirror
 *   partners are filled too (existing partners keep their material).
 * - Out-of-bounds coordinates return an unchanged clone.
 */
export function toggleVoxel(grid, x, y, z, material = DEFAULT_MATERIAL, options = {}) {
  const next = cloneVoxelGrid(grid);
  if (!Number.isInteger(x) || !Number.isInteger(y) || !Number.isInteger(z)) return next;
  const size = next.size;
  if (!isInBounds(next, x, y, z)) return next;

  const explicitMaterial = material !== undefined && material !== null;
  const mat = explicitMaterial ? normalizeMaterial(material) : normalizeMaterial(next.material) || DEFAULT_MATERIAL;
  if (!mat) throw new RangeError(`Unknown voxel material: ${String(material)}`);

  const opts = options && typeof options === 'object' ? options : {};
  const mirrorX = Boolean(opts.mirrorX);
  const mirrorZ = Boolean(opts.mirrorZ);
  const xs = mirrorX ? Array.from(new Set([x, size - 1 - x])) : [x];
  const zs = mirrorZ ? Array.from(new Set([z, size - 1 - z])) : [z];

  const primaryKey = cellKey(x, y, z);
  if (next.voxels.has(primaryKey)) {
    for (const cx of xs) {
      for (const cz of zs) next.voxels.delete(cellKey(cx, y, cz));
    }
    return next;
  }

  for (const cx of xs) {
    for (const cz of zs) {
      const key = cellKey(cx, y, cz);
      if (!next.voxels.has(key)) {
        next.voxels.set(key, Object.freeze({ x: cx, y, z: cz, material: mat }));
      }
    }
  }
  return next;
}

/** Removes a single occupied voxel (no mirroring), returning a new grid. */
export function removeVoxel(grid, x, y, z) {
  const next = cloneVoxelGrid(grid);
  if (isInBounds(next, x, y, z)) next.voxels.delete(cellKey(x, y, z));
  return next;
}

/** Clears every voxel, returning a new empty grid with the same metadata. */
export function clearVoxelGrid(grid) {
  const next = cloneVoxelGrid(grid);
  next.voxels.clear();
  return next;
}

/* ── Isometric projection & painter depth sorting ───────────────────────── */

/**
 * Projects a voxel-space point through an orbit camera. `yaw` rotates around Y
 * and `pitch` elevates the camera (both radians). Returns screen-space `x`
 * (right positive), `y` (down positive, matching Canvas 2D) and `depth`
 * (larger = farther from the camera).
 */
export function projectVoxelIsometric(x, y, z, yaw = ISO_YAW, pitch = ISO_PITCH) {
  const px = finiteNumber(x, 0);
  const py = finiteNumber(y, 0);
  const pz = finiteNumber(z, 0);
  const a = finiteNumber(yaw, ISO_YAW);
  const e = finiteNumber(pitch, ISO_PITCH);
  const cy = Math.cos(a);
  const sy = Math.sin(a);
  const cp = Math.cos(e);
  const sp = Math.sin(e);

  const right = px * cy - pz * sy;
  const up = -px * sy * sp + py * cp - pz * cy * sp;
  const towardCamera = px * sy * cp + py * sp + pz * cy * cp;
  return { x: right, y: -up, depth: -towardCamera };
}

function collectVoxelList(source) {
  if (!source) return [];
  if (source instanceof Map) return Array.from(source.values());
  if (source instanceof Set) return Array.from(source);
  if (Array.isArray(source)) return source;
  if (source.voxels instanceof Map) return Array.from(source.voxels.values());
  if (ArrayBuffer.isView(source) || typeof source[Symbol.iterator] !== 'function') return [];
  return Array.from(source);
}

/**
 * Painter's-algorithm sort: returns voxel copies annotated with `sx`, `sy`,
 * `depth` and `projection`, ordered FAR → NEAR so earlier draws sit behind.
 */
export function sortVoxelsByDepth(voxels, yaw = ISO_YAW, pitch = ISO_PITCH, options = {}) {
  const list = collectVoxelList(voxels);
  const nearFirst = Boolean(options && options.nearFirst);
  const annotated = list
    .filter((v) => v && Number.isFinite(Number(v.x)) && Number.isFinite(Number(v.y)) && Number.isFinite(Number(v.z)))
    .map((v) => {
      const projection = projectVoxelIsometric(Number(v.x), Number(v.y), Number(v.z), yaw, pitch);
      return { ...v, sx: projection.x, sy: projection.y, depth: projection.depth, projection };
    });

  annotated.sort((a, b) => {
    const delta = nearFirst ? a.depth - b.depth : b.depth - a.depth;
    if (Math.abs(delta) > 1e-9) return delta;
    return (
      Number(a.y) - Number(b.y) ||
      Number(a.z) - Number(b.z) ||
      Number(a.x) - Number(b.x) ||
      String(a.material || '').localeCompare(String(b.material || ''))
    );
  });
  return annotated;
}

export const depthSortVoxels = sortVoxelsByDepth;
export const depthSort = sortVoxelsByDepth;

/* ── Undo / redo history stack (max 30) ─────────────────────────────────── */

function cloneHistoryValue(value) {
  if (value === null || value === undefined || typeof value !== 'object') return value;
  if (typeof structuredClone === 'function') {
    try {
      return structuredClone(value);
    } catch {
      // fall through to JSON copy for plain snapshots
    }
  }
  try {
    return JSON.parse(JSON.stringify(value));
  } catch {
    return value;
  }
}

/**
 * Creates a bounded undo/redo snapshot history.
 * `past` holds up to `limit` (max 30) previous states; `future` holds redo states.
 */
export function createHistory(initialState = null, limit = MAX_HISTORY) {
  const cap = clamp(
    toInteger(typeof limit === 'object' && limit !== null ? limit.limit : limit, MAX_HISTORY),
    1,
    MAX_HISTORY,
  );
  const history = {
    past: [],
    present: cloneHistoryValue(initialState),
    future: [],
    limit: cap,
  };
  Object.defineProperties(history, {
    push: {
      value(nextState) {
        pushHistory(history, nextState);
        return history;
      },
    },
    undo: { value() { return undoHistory(history); } },
    redo: { value() { return redoHistory(history); } },
    canUndo: { value() { return history.past.length > 0; } },
    canRedo: { value() { return history.future.length > 0; } },
    undoStack: { get() { return history.past; }, enumerable: false },
    redoStack: { get() { return history.future; }, enumerable: false },
  });
  return history;
}

/** Records a new present state, clearing redo and trimming the stack to `limit`. */
export function pushHistory(history, nextState) {
  if (!history || !Array.isArray(history.past) || !Array.isArray(history.future)) return null;
  const cap = clamp(toInteger(history.limit, MAX_HISTORY), 1, MAX_HISTORY);
  history.limit = cap;
  if (history.present !== null && history.present !== undefined) {
    history.past.push(cloneHistoryValue(history.present));
    while (history.past.length > cap) history.past.shift();
  }
  history.present = cloneHistoryValue(nextState);
  history.future.length = 0;
  return history.present;
}

/** Steps backward; returns the restored snapshot or null when empty. */
export function undoHistory(history) {
  if (!history || !Array.isArray(history.past) || history.past.length === 0) return null;
  history.future.push(cloneHistoryValue(history.present));
  history.present = history.past.pop();
  return cloneHistoryValue(history.present);
}

/** Steps forward; returns the restored snapshot or null when empty. */
export function redoHistory(history) {
  if (!history || !Array.isArray(history.future) || history.future.length === 0) return null;
  history.past.push(cloneHistoryValue(history.present));
  const cap = clamp(toInteger(history.limit, MAX_HISTORY), 1, MAX_HISTORY);
  while (history.past.length > cap) history.past.shift();
  history.present = history.future.pop();
  return cloneHistoryValue(history.present);
}

export const canUndo = (history) => Boolean(history && history.past && history.past.length > 0);
export const canRedo = (history) => Boolean(history && history.future && history.future.length > 0);
export const recordHistory = pushHistory;

/** Compact snapshot of a grid's size, template and voxels for history stacks. */
export function snapshotVoxelGrid(grid) {
  return {
    size: normalizeSize(grid?.size),
    template: grid?.template ?? null,
    voxels: listVoxels(grid).map((v) => ({ x: v.x, y: v.y, z: v.z, material: v.material })),
  };
}

/** Restores a snapshot onto a grid (preserving current material/mirror metadata). */
export function restoreVoxelGrid(grid, snapshot) {
  const base = grid && grid.voxels instanceof Map
    ? grid
    : createVoxelGrid(snapshot?.size ?? DEFAULT_GRID_SIZE);
  const next = cloneVoxelGrid(base);
  next.voxels.clear();
  const size = next.size;
  if (snapshot && Array.isArray(snapshot.voxels)) {
    for (const entry of snapshot.voxels) {
      if (!entry) continue;
      const x = toInteger(entry.x, -1);
      const y = toInteger(entry.y, -1);
      const z = toInteger(entry.z, -1);
      if (!isInBounds(next, x, y, z)) continue;
      const material = normalizeMaterial(entry.material) || DEFAULT_MATERIAL;
      next.voxels.set(cellKey(x, y, z), Object.freeze({ x, y, z, material }));
    }
  }
  if (snapshot && typeof snapshot.template === 'string') {
    next.template = normalizeTemplateName(snapshot.template);
  }
  return next;
}

/* ── JSON blueprint export / import ─────────────────────────────────────── */

function pickBlueprintMeta(grid, extras = {}) {
  const extra = extras && typeof extras === 'object' ? extras : {};
  const material = normalizeMaterial(extra.material) || normalizeMaterial(grid?.material) || DEFAULT_MATERIAL;
  return {
    material,
    mirrorX: Boolean(extra.mirrorX ?? grid?.mirrorX),
    mirrorZ: Boolean(extra.mirrorZ ?? grid?.mirrorZ),
    template: normalizeTemplateName(extra.template) || normalizeTemplateName(grid?.template) || null,
    layer: clamp(toInteger(extra.layer ?? grid?.layer, 0), 0, normalizeSize(grid?.size) - 1),
  };
}

/** Builds the plain blueprint object (before JSON stringification). */
export function createVoxelBlueprint(grid, extras = {}) {
  const size = normalizeSize(grid?.size);
  const meta = pickBlueprintMeta(grid, extras);
  return {
    format: BLUEPRINT_FORMAT,
    version: BLUEPRINT_VERSION,
    world: VOXEL_WORLD_ID,
    targetHz: TARGET_HZ,
    size,
    material: meta.material,
    mirrorX: meta.mirrorX,
    mirrorZ: meta.mirrorZ,
    template: meta.template,
    layer: meta.layer,
    voxelCount: countVoxels(grid),
    voxels: listVoxels(grid).map((v) => ({ x: v.x, y: v.y, z: v.z, material: v.material })),
  };
}

/**
 * Serialises a grid to a deterministic JSON blueprint string. Pass
 * `{ space: 0 }` for compact output (defaults to pretty 2-space JSON).
 */
export function exportBlueprint(grid, extras = {}) {
  const extra = extras && typeof extras === 'object' ? extras : {};
  const space = extra.space === undefined ? 2 : clamp(toInteger(extra.space, 2), 0, 8);
  return JSON.stringify(createVoxelBlueprint(grid, extra), null, space);
}

export function serializeBlueprint(grid, extras = {}) {
  return exportBlueprint(grid, extras);
}

/** Parses and validates a blueprint JSON string or object into a fresh grid. */
export function importBlueprint(input, options = {}) {
  let data = input;
  if (typeof input === 'string') {
    try {
      data = JSON.parse(input);
    } catch (error) {
      throw new Error(`Invalid voxel blueprint JSON: ${error.message}`);
    }
  }
  if (!data || typeof data !== 'object' || Array.isArray(data)) {
    throw new TypeError('Voxel blueprint must be a JSON object');
  }
  if (data.format !== undefined && data.format !== BLUEPRINT_FORMAT) {
    throw new Error(`Unsupported voxel blueprint format: ${String(data.format)}`);
  }
  if (data.version !== undefined) {
    const version = toInteger(data.version, NaN);
    if (!Number.isFinite(version) || version < 1 || version > BLUEPRINT_VERSION) {
      throw new Error(`Unsupported voxel blueprint version: ${String(data.version)}`);
    }
  }
  const size = normalizeSize(data.size ?? options.size ?? DEFAULT_GRID_SIZE);
  if (data.size !== undefined && (!Number.isInteger(Number(data.size)) || Number(data.size) < MIN_GRID_SIZE || Number(data.size) > MAX_GRID_SIZE)) {
    throw new RangeError(`Voxel blueprint size must be an integer ${MIN_GRID_SIZE}..${MAX_GRID_SIZE}`);
  }
  if (!Array.isArray(data.voxels)) {
    throw new TypeError('Voxel blueprint must include a voxels array');
  }

  const opts = options && typeof options === 'object' ? options : {};
  const grid = createVoxelGrid(size, {
    material: normalizeMaterial(data.material) || normalizeMaterial(opts.material) || DEFAULT_MATERIAL,
    mirrorX: data.mirrorX ?? opts.mirrorX,
    mirrorZ: data.mirrorZ ?? opts.mirrorZ,
    template: normalizeTemplateName(data.template) || normalizeTemplateName(opts.template),
    layer: data.layer ?? opts.layer,
  });

  for (let i = 0; i < data.voxels.length; i += 1) {
    const entry = data.voxels[i];
    if (!entry || typeof entry !== 'object') {
      throw new TypeError(`Voxel blueprint entry ${i} must be an object`);
    }
    const x = Number(entry.x);
    const y = Number(entry.y);
    const z = Number(entry.z);
    if (![x, y, z].every(Number.isInteger)) {
      throw new RangeError(`Voxel blueprint entry ${i} has non-integer coordinates`);
    }
    if (!isInBounds(grid, x, y, z)) {
      throw new RangeError(`Voxel blueprint entry ${i} is out of bounds for size ${size}`);
    }
    const material = normalizeMaterial(entry.material);
    if (!material) {
      throw new RangeError(`Voxel blueprint entry ${i} has unknown material: ${String(entry.material)}`);
    }
    grid.voxels.set(cellKey(x, y, z), Object.freeze({ x, y, z, material }));
  }
  return grid;
}

export function parseBlueprint(input, options = {}) {
  return importBlueprint(input, options);
}

/* ── Scoped additive-optics stylesheet ──────────────────────────────────── */

export const VOXEL_LAB_CSS = `
.vsl {
  --vsl-bg: #05070d;
  --vsl-panel: rgba(10, 16, 28, 0.78);
  --vsl-line: rgba(125, 211, 252, 0.16);
  --vsl-ink: #e8f2ff;
  --vsl-muted: #8ca3c4;
  --vsl-crimson: #ff2e58;
  --vsl-cyan: #38bdf8;
  --vsl-gold: #ffbf3a;
  --vsl-violet: #b06bff;
  position: relative;
  display: grid;
  gap: 14px;
  padding: 18px;
  border-radius: 22px;
  border: 1px solid var(--vsl-line);
  background:
    radial-gradient(120% 90% at 12% 0%, rgba(255, 46, 88, 0.12), transparent 52%),
    radial-gradient(110% 90% at 92% 8%, rgba(56, 189, 248, 0.14), transparent 55%),
    linear-gradient(160deg, #070b14 0%, #05070d 48%, #02040a 100%);
  color: var(--vsl-ink);
  font-family: "JetBrains Mono", ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.06), 0 24px 60px rgba(0, 0, 0, 0.55);
  overflow: hidden;
}
.vsl *, .vsl *::before, .vsl *::after { box-sizing: border-box; }
.vsl-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.vsl-kicker {
  display: inline-block;
  margin-bottom: 6px;
  font-size: 10px;
  letter-spacing: 0.18em;
  text-transform: uppercase;
  color: var(--vsl-cyan);
}
.vsl-title {
  margin: 0;
  font-size: clamp(20px, 2.4vw, 28px);
  letter-spacing: -0.02em;
  line-height: 1.1;
  color: #ffffff;
  text-shadow: 0 0 22px rgba(56, 189, 248, 0.35);
}
.vsl-sub {
  margin: 6px 0 0;
  max-width: 62ch;
  font-size: 12px;
  line-height: 1.55;
  color: var(--vsl-muted);
}
.vsl-launch {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 10px 14px;
  border-radius: 999px;
  border: 1px solid rgba(56, 189, 248, 0.5);
  background: linear-gradient(135deg, rgba(56, 189, 248, 0.2), rgba(176, 107, 255, 0.16));
  color: #e9f6ff;
  font-size: 12px;
  font-weight: 700;
  text-decoration: none;
  white-space: nowrap;
  box-shadow: 0 0 24px rgba(56, 189, 248, 0.25);
  transition: transform 140ms ease, box-shadow 140ms ease, border-color 140ms ease;
}
.vsl-launch:hover, .vsl-launch:focus-visible {
  transform: translateY(-1px);
  border-color: var(--vsl-cyan);
  box-shadow: 0 0 32px rgba(56, 189, 248, 0.45);
  outline: none;
}
.vsl-stage {
  position: relative;
  border-radius: 18px;
  border: 1px solid rgba(56, 189, 248, 0.2);
  background: #000000;
  overflow: hidden;
  min-height: 300px;
}
.vsl-canvas {
  display: block;
  width: 100%;
  height: clamp(300px, 46vw, 520px);
  background: #000000;
  cursor: crosshair;
  touch-action: none;
  outline: none;
}
.vsl-canvas:focus-visible {
  box-shadow: inset 0 0 0 2px var(--vsl-cyan);
}
.vsl-readout {
  position: absolute;
  top: 12px;
  left: 12px;
  padding: 6px 10px;
  border-radius: 999px;
  border: 1px solid rgba(56, 189, 248, 0.3);
  background: rgba(2, 6, 14, 0.72);
  color: #cfe9ff;
  font-size: 11px;
  letter-spacing: 0.04em;
  pointer-events: none;
  backdrop-filter: blur(8px);
}
.vsl-tip {
  position: absolute;
  right: 12px;
  bottom: 10px;
  color: rgba(140, 163, 196, 0.8);
  font-size: 10px;
  letter-spacing: 0.04em;
  pointer-events: none;
}
.vsl-panel {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 12px;
  padding: 14px;
  border-radius: 16px;
  border: 1px solid var(--vsl-line);
  background: var(--vsl-panel);
  backdrop-filter: blur(12px);
}
.vsl-group {
  display: grid;
  gap: 8px;
  align-content: start;
  min-width: 0;
}
.vsl-label {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--vsl-muted);
}
.vsl-swatches {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.vsl-swatch {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 7px 10px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  background: rgba(255, 255, 255, 0.04);
  color: #dbeafe;
  font: inherit;
  font-size: 11px;
  cursor: pointer;
  transition: border-color 120ms ease, box-shadow 120ms ease, background 120ms ease;
}
.vsl-swatch-dot {
  width: 11px;
  height: 11px;
  border-radius: 50%;
  background: var(--vsl-swatch, var(--vsl-cyan));
  box-shadow: 0 0 12px var(--vsl-swatch, var(--vsl-cyan));
}
.vsl-swatch[aria-pressed="true"] {
  border-color: var(--vsl-swatch, var(--vsl-cyan));
  background: rgba(56, 189, 248, 0.12);
  box-shadow: 0 0 20px color-mix(in srgb, var(--vsl-swatch, var(--vsl-cyan)) 45%, transparent);
  color: #ffffff;
}
.vsl-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.vsl-toggle, .vsl-btn {
  padding: 8px 11px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.24);
  background: rgba(15, 23, 42, 0.72);
  color: #dbeafe;
  font: inherit;
  font-size: 11px;
  cursor: pointer;
  transition: border-color 120ms ease, box-shadow 120ms ease, opacity 120ms ease;
}
.vsl-toggle[aria-pressed="true"] {
  border-color: var(--vsl-cyan);
  background: rgba(56, 189, 248, 0.16);
  box-shadow: 0 0 18px rgba(56, 189, 248, 0.35);
  color: #ffffff;
}
.vsl-btn:hover:not(:disabled), .vsl-toggle:hover {
  border-color: rgba(56, 189, 248, 0.6);
}
.vsl-btn:disabled {
  opacity: 0.38;
  cursor: not-allowed;
}
.vsl-btn:focus-visible, .vsl-toggle:focus-visible, .vsl-swatch:focus-visible, .vsl-select:focus-visible, .vsl-range:focus-visible {
  outline: 2px solid var(--vsl-cyan);
  outline-offset: 2px;
}
.vsl-select {
  width: 100%;
  padding: 9px 10px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: #0b1220;
  color: #e8f2ff;
  font: inherit;
  font-size: 12px;
}
.vsl-range {
  width: 100%;
  accent-color: var(--vsl-cyan);
}
.vsl-actions {
  grid-auto-flow: row;
  grid-template-columns: 1fr;
}
.vsl-actions .vsl-row { display: grid; grid-template-columns: 1fr 1fr; }
.vsl-actions .vsl-btn--copy { grid-column: 1 / -1; }
.vsl-export {
  display: grid;
  gap: 6px;
}
.vsl-export-head {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  font-size: 10px;
  letter-spacing: 0.12em;
  text-transform: uppercase;
  color: var(--vsl-muted);
}
.vsl-status { color: var(--vsl-gold); letter-spacing: 0.04em; }
.vsl-json {
  width: 100%;
  min-height: 108px;
  max-height: 220px;
  padding: 12px;
  border-radius: 14px;
  border: 1px solid var(--vsl-line);
  background: rgba(2, 6, 14, 0.86);
  color: #9fd8ff;
  font: inherit;
  font-size: 10.5px;
  line-height: 1.5;
  resize: vertical;
}
.vsl-destroyed { opacity: 0.6; }
@media (max-width: 640px) {
  .vsl { padding: 12px; border-radius: 16px; }
  .vsl-stage { min-height: 240px; }
  .vsl-canvas { height: 280px; }
  .vsl-panel { grid-template-columns: 1fr; }
  .vsl-tip { display: none; }
}
@media (prefers-reduced-motion: reduce) {
  .vsl-launch, .vsl-swatch, .vsl-toggle, .vsl-btn { transition: none; }
}
`;

/** Injects the scoped stylesheet into a document head exactly once. */
export function ensureVoxelSculptStyles(doc) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  const head = doc.head;
  if (!head || typeof head.appendChild !== 'function') return null;
  let existing = null;
  if (typeof doc.getElementById === 'function') existing = doc.getElementById(VOXEL_LAB_STYLE_ID);
  if (!existing && Array.isArray(head.children)) {
    existing = head.children.find((child) => child && child.id === VOXEL_LAB_STYLE_ID) || null;
  }
  if (existing) return existing;
  const style = doc.createElement('style');
  style.id = VOXEL_LAB_STYLE_ID;
  style.textContent = VOXEL_LAB_CSS;
  head.appendChild(style);
  return style;
}

/* ── Markup ─────────────────────────────────────────────────────────────── */

function dataAttr(el, name) {
  if (!el) return undefined;
  if (el.dataset && name in el.dataset) return el.dataset[name];
  if (typeof el.getAttribute === 'function') {
    const value = el.getAttribute(`data-${name}`);
    if (value !== null) return value;
  }
  const camel = name.replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
  if (el.dataset && camel in el.dataset) return el.dataset[camel];
  return undefined;
}

function buildMarkup(state) {
  const materialButtons = VOXEL_MATERIAL_LIST.map((material) => `
    <button type="button" class="vsl-swatch" data-voxel-material="${material.id}" style="--vsl-swatch:${material.hex}" aria-pressed="${material.id === state.material}" aria-label="Select ${material.label} material" title="${material.label} ${material.hex}">
      <span class="vsl-swatch-dot" aria-hidden="true"></span>${material.name}
    </button>`).join('');
  const templateOptions = VOXEL_TEMPLATE_NAMES.map((name) => {
    const template = VOXEL_TEMPLATES[name];
    return `<option value="${name}"${name === state.template ? ' selected' : ''}>${name} · ${template.voxels.length} voxels</option>`;
  }).join('');

  return `
<div class="vsl" data-voxel-root>
  <header class="vsl-head">
    <div>
      <span class="vsl-kicker">Aura Studio 3D · Blood 0.0.22 WASM · ${TARGET_HZ} Hz</span>
      <h2 class="vsl-title">Voxel Sculpt Lab</h2>
      <p class="vsl-sub">Additive-optics voxel turntable companion to <code>aura-studio3d.wasm</code> — sculpt the 8³ grid with four neon swatches, X/Z symmetry, a layer slider, 30-step undo/redo and copyable JSON blueprints.</p>
    </div>
    <a class="vsl-launch" href="${VOXEL_WORLD_HREF}" data-voxel-world-link>Open in Arcade →</a>
  </header>

  <div class="vsl-stage">
    <canvas class="vsl-canvas" data-voxel-canvas width="960" height="560" tabindex="0" role="img" aria-label="Interactive additive-optics 3D voxel sculpture turntable. Drag to orbit, click a voxel to remove it, or click the layer grid to place the active material."></canvas>
    <div class="vsl-readout" data-voxel-readout aria-live="polite"></div>
    <div class="vsl-tip">Drag to orbit · Click a voxel to remove · Click the grid to place</div>
  </div>

  <div class="vsl-panel">
    <div class="vsl-group">
      <span class="vsl-label">Material swatch</span>
      <div class="vsl-swatches" role="group" aria-label="Voxel material swatches">${materialButtons}</div>
    </div>
    <div class="vsl-group">
      <span class="vsl-label">Symmetry mirror</span>
      <div class="vsl-row" role="group" aria-label="Symmetry mirror toggles">
        <button type="button" class="vsl-toggle" data-voxel-mirror="x" aria-pressed="false">Mirror X</button>
        <button type="button" class="vsl-toggle" data-voxel-mirror="z" aria-pressed="false">Mirror Z</button>
      </div>
    </div>
    <div class="vsl-group">
      <label class="vsl-label" for="vsl-template-select">Template</label>
      <select class="vsl-select" id="vsl-template-select" data-voxel-template aria-label="Voxel template">${templateOptions}</select>
    </div>
    <div class="vsl-group">
      <label class="vsl-label" for="vsl-layer-range">Layer Y · <span data-voxel-layer-readout>${state.layer}</span></label>
      <input class="vsl-range" id="vsl-layer-range" type="range" data-voxel-layer min="0" max="${state.size - 1}" step="1" value="${state.layer}" aria-label="Voxel placement layer" />
    </div>
    <div class="vsl-group vsl-actions">
      <span class="vsl-label">History &amp; blueprint</span>
      <div class="vsl-row">
        <button type="button" class="vsl-btn" data-voxel-undo aria-label="Undo last voxel edit">↶ Undo</button>
        <button type="button" class="vsl-btn" data-voxel-redo aria-label="Redo voxel edit">Redo ↷</button>
        <button type="button" class="vsl-btn vsl-btn--copy" data-voxel-copy aria-label="Copy voxel blueprint JSON">Copy JSON</button>
      </div>
    </div>
  </div>

  <div class="vsl-export">
    <div class="vsl-export-head"><span>Blueprint JSON</span><span class="vsl-status" data-voxel-status aria-live="polite"></span></div>
    <textarea class="vsl-json" data-voxel-json readonly spellcheck="false" aria-label="Voxel blueprint JSON export"></textarea>
  </div>
</div>`;
}

/* ── Interactive lab controller ─────────────────────────────────────────── */

function initialState(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const size = normalizeSize(opts.size ?? DEFAULT_GRID_SIZE);
  const mirrorOpts = opts.mirror && typeof opts.mirror === 'object' ? opts.mirror : {};
  const material = normalizeMaterial(opts.material) || DEFAULT_MATERIAL;
  const template = normalizeTemplateName(opts.template ?? opts.initialTemplate) || DEFAULT_TEMPLATE;
  return {
    size,
    material,
    mirrorX: Boolean(opts.mirrorX ?? mirrorOpts.x ?? mirrorOpts.mirrorX ?? false),
    mirrorZ: Boolean(opts.mirrorZ ?? mirrorOpts.z ?? mirrorOpts.mirrorZ ?? false),
    template,
    layer: clamp(toInteger(opts.layer, 0), 0, size - 1),
    yaw: finiteNumber(opts.yaw, ISO_YAW),
    pitch: finiteNumber(opts.pitch, ISO_PITCH),
    autoRotate: opts.autoRotate !== false,
  };
}

function makeNoopController(options = {}) {
  const state = initialState(options);
  const grid = createGridFromTemplate(state.template, state.size, state);
  const noop = () => false;
  return {
    loadTemplate: noop,
    setMaterial: noop,
    setMirror: () => ({ mirrorX: state.mirrorX, mirrorZ: state.mirrorZ }),
    placeVoxel: noop,
    undo: noop,
    redo: noop,
    setLayer: noop,
    setView: noop,
    exportJSON: () => exportBlueprint(grid, state),
    importJSON: noop,
    render: () => null,
    getState: () => ({
      size: state.size,
      template: state.template,
      material: state.material,
      mirrorX: state.mirrorX,
      mirrorZ: state.mirrorZ,
      layer: state.layer,
      yaw: state.yaw,
      pitch: state.pitch,
      voxelCount: countVoxels(grid),
      voxels: listVoxels(grid),
      grid: cloneVoxelGrid(grid),
      canUndo: false,
      canRedo: false,
      undoDepth: 0,
      redoDepth: 0,
      historyLimit: MAX_HISTORY,
      worldHref: VOXEL_WORLD_HREF,
      destroyed: true,
    }),
    destroy: () => {},
  };
}

/**
 * Mounts the interactive additive-optics voxel sculpt lab into `containerEl`.
 * Safe in Node/SSR: returns a no-op controller when the container is invalid.
 */
export function mountVoxelSculptLab(containerEl, options = {}) {
  let container = containerEl;
  if (typeof container === 'string') {
    const rootDoc = typeof document !== 'undefined' ? document : null;
    container = rootDoc && typeof rootDoc.querySelector === 'function'
      ? rootDoc.querySelector(container)
      : null;
  }
  if (
    !container ||
    typeof container !== 'object' ||
    (typeof container.querySelector !== 'function' && !('innerHTML' in container))
  ) {
    return makeNoopController(options);
  }

  const doc = container.ownerDocument || (typeof document !== 'undefined' ? document : null);
  const win = doc?.defaultView || (typeof window !== 'undefined' ? window : globalThis);
  const state = initialState(options);
  const opts = options && typeof options === 'object' ? options : {};

  if (doc) ensureVoxelSculptStyles(doc);

  try {
    container.innerHTML = buildMarkup(state);
  } catch {
    return makeNoopController(options);
  }

  const resolve = (selector) => {
    if (typeof container.querySelector !== 'function') return null;
    try {
      return container.querySelector(selector);
    } catch {
      return null;
    }
  };
  const resolveAll = (selector) => {
    if (typeof container.querySelectorAll !== 'function') return [];
    try {
      return Array.from(container.querySelectorAll(selector));
    } catch {
      return [];
    }
  };

  const els = {
    canvas: resolve('[data-voxel-canvas]'),
    readout: resolve('[data-voxel-readout]'),
    template: resolve('[data-voxel-template]'),
    layer: resolve('[data-voxel-layer]'),
    layerReadout: resolve('[data-voxel-layer-readout]'),
    undo: resolve('[data-voxel-undo]'),
    redo: resolve('[data-voxel-redo]'),
    copy: resolve('[data-voxel-copy]'),
    json: resolve('[data-voxel-json]'),
    status: resolve('[data-voxel-status]'),
    materialButtons: resolveAll('[data-voxel-material]'),
    mirrorButtons: resolveAll('[data-voxel-mirror]'),
    worldLink: resolve('[data-voxel-world-link]'),
    root: resolve('[data-voxel-root]'),
  };

  let grid = createGridFromTemplate(state.template, state.size, state);
  let material = state.material;
  let mirrorX = state.mirrorX;
  let mirrorZ = state.mirrorZ;
  let layer = state.layer;
  let template = state.template;
  let yaw = state.yaw;
  let pitch = state.pitch;
  let autoRotate = state.autoRotate;
  let destroyed = false;
  let rafId = null;
  let lastFrameTs = null;
  let copiedTimer = null;

  const history = createHistory(snapshotVoxelGrid(grid), MAX_HISTORY);
  const listeners = [];

  function syncGridMeta() {
    grid.material = material;
    grid.mirrorX = mirrorX;
    grid.mirrorZ = mirrorZ;
    grid.template = template;
    grid.layer = layer;
  }
  syncGridMeta();

  function listen(el, type, handler, listenerOptions) {
    if (!el || typeof el.addEventListener !== 'function') return;
    try {
      el.addEventListener(type, handler, listenerOptions);
    } catch {
      el.addEventListener(type, handler);
    }
    listeners.push({ el, type, handler, listenerOptions });
  }

  const setText = (el, text) => {
    if (!el) return;
    if ('textContent' in el || typeof el.textContent !== 'undefined') el.textContent = text;
  };
  const setValue = (el, value) => {
    if (el && ('value' in el || typeof el.value !== 'undefined')) el.value = String(value);
  };
  const setAttr = (el, name, value) => {
    if (el && typeof el.setAttribute === 'function') el.setAttribute(name, String(value));
  };
  const setDisabled = (el, disabled) => {
    if (!el) return;
    try {
      el.disabled = Boolean(disabled);
    } catch {
      // ignore read-only mock nodes
    }
  };
  const setPressed = (el, pressed) => {
    if (!el) return;
    setAttr(el, 'aria-pressed', pressed ? 'true' : 'false');
    if (el.classList && typeof el.classList.toggle === 'function') {
      el.classList.toggle('is-active', Boolean(pressed));
    } else if (el.classList) {
      if (pressed && typeof el.classList.add === 'function') el.classList.add('is-active');
      if (!pressed && typeof el.classList.remove === 'function') el.classList.remove('is-active');
    }
  };

  /* ── Blueprint metadata for export ──────────────────────────────────── */

  function blueprintExtras() {
    return { material, mirrorX, mirrorZ, template, layer };
  }

  function exportJSON() {
    syncGridMeta();
    return exportBlueprint(grid, blueprintExtras());
  }

  /* ── Canvas renderer ─────────────────────────────────────────────────── */

  let ctx = null;
  let canvasW = 0;
  let canvasH = 0;
  let dpr = 1;
  let lastPickTargets = [];

  function getContext() {
    if (ctx) return ctx;
    if (!els.canvas || typeof els.canvas.getContext !== 'function') return null;
    try {
      ctx = els.canvas.getContext('2d');
    } catch {
      ctx = null;
    }
    return ctx;
  }

  function measureCanvas() {
    const canvas = els.canvas;
    if (!canvas) return { w: 0, h: 0, dpr: 1 };
    let rect = null;
    if (typeof canvas.getBoundingClientRect === 'function') {
      try {
        rect = canvas.getBoundingClientRect();
      } catch {
        rect = null;
      }
    }
    const cssW = Math.max(240, Math.round(rect?.width || canvas.clientWidth || canvas.width || 640));
    const cssH = Math.max(220, Math.round(rect?.height || canvas.clientHeight || canvas.height || 420));
    const ratio = clamp(finiteNumber(win?.devicePixelRatio, 1), 1, 2);
    const pixelW = Math.round(cssW * ratio);
    const pixelH = Math.round(cssH * ratio);
    if (canvas.width !== pixelW) canvas.width = pixelW;
    if (canvas.height !== pixelH) canvas.height = pixelH;
    return { w: cssW, h: cssH, dpr: ratio };
  }

  function rasterColor(materialId, factor = 1, alpha = 1) {
    const mat = VOXEL_MATERIALS[materialId] || VOXEL_MATERIALS[DEFAULT_MATERIAL];
    const [r, g, b] = mat.rgb;
    const f = clamp(factor, 0, 2);
    const rr = clamp(Math.round(r * f), 0, 255);
    const gg = clamp(Math.round(g * f), 0, 255);
    const bb = clamp(Math.round(b * f), 0, 255);
    return `rgba(${rr}, ${gg}, ${bb}, ${clamp(alpha, 0, 1)})`;
  }

  function drawScene() {
    const canvas = els.canvas;
    if (!canvas) return;
    const dims = measureCanvas();
    const context = getContext();
    if (!context) return;
    const w = dims.w;
    const h = dims.h;
    canvasW = w;
    canvasH = h;
    dpr = dims.dpr;

    if (typeof context.setTransform === 'function') context.setTransform(dpr, 0, 0, dpr, 0, 0);
    context.globalCompositeOperation = 'source-over';
    context.globalAlpha = 1;
    if ('shadowBlur' in context) context.shadowBlur = 0;
    if ('shadowColor' in context) context.shadowColor = 'transparent';
    context.fillStyle = '#000000';
    context.fillRect(0, 0, w, h);
    context.globalCompositeOperation = 'lighter';

    const size = grid.size;
    const center = (size - 1) / 2;
    const scale = Math.min(w / (size * 2.15), h / (size * 1.95));
    const originX = w / 2;
    const originY = h * 0.56;
    const cy = Math.cos(yaw);
    const sy = Math.sin(yaw);

    const projectLocal = (x, y, z) => {
      const p = projectVoxelIsometric(x - center, y - center, z - center, yaw, pitch);
      return { x: originX + p.x * scale, y: originY + p.y * scale, depth: p.depth };
    };

    // Soft additive floor halo beneath the turntable.
    if (typeof context.createRadialGradient === 'function') {
      try {
        const halo = context.createRadialGradient(originX, originY + scale * 1.7, 0, originX, originY + scale * 1.7, scale * size * 0.95);
        halo.addColorStop(0, 'rgba(56, 189, 248, 0.16)');
        halo.addColorStop(0.5, 'rgba(255, 46, 88, 0.06)');
        halo.addColorStop(1, 'rgba(0, 0, 0, 0)');
        context.fillStyle = halo;
        context.beginPath();
        context.ellipse(originX, originY + scale * 1.7, scale * size * 0.95, scale * size * 0.32, 0, 0, Math.PI * 2);
        context.fill();
      } catch {
        // decorative only
      }
    }

    // Active layer grid plane.
    const layerY = layer;
    const gridStroke = 'rgba(56, 189, 248, 0.24)';
    const gridEdge = 'rgba(255, 46, 88, 0.55)';
    context.lineWidth = 1;
    context.strokeStyle = gridStroke;
    context.beginPath();
    for (let i = 0; i < size; i += 1) {
      const a = projectLocal(i, layerY, 0);
      const b = projectLocal(i, layerY, size - 1);
      context.moveTo(a.x, a.y);
      context.lineTo(b.x, b.y);
      const c = projectLocal(0, layerY, i);
      const d = projectLocal(size - 1, layerY, i);
      context.moveTo(c.x, c.y);
      context.lineTo(d.x, d.y);
    }
    context.stroke();

    // Layer boundary + footprint corner ticks.
    context.strokeStyle = gridEdge;
    context.lineWidth = 1.2;
    const corners = [
      projectLocal(0, layerY, 0),
      projectLocal(size - 1, layerY, 0),
      projectLocal(size - 1, layerY, size - 1),
      projectLocal(0, layerY, size - 1),
    ];
    context.beginPath();
    context.moveTo(corners[0].x, corners[0].y);
    for (let i = 1; i < corners.length; i += 1) context.lineTo(corners[i].x, corners[i].y);
    context.closePath();
    context.stroke();

    // Turntable rim ring.
    context.strokeStyle = 'rgba(56, 189, 248, 0.34)';
    context.lineWidth = 1.5;
    context.beginPath();
    for (let i = 0; i <= 48; i += 1) {
      const angle = (i / 48) * Math.PI * 2;
      const radius = size * 0.68;
      const px = Math.cos(angle) * radius;
      const pz = Math.sin(angle) * radius;
      const p = projectVoxelIsometric(px, -center - 0.35, pz, yaw, pitch);
      const x = originX + p.x * scale;
      const y = originY + p.y * scale;
      if (i === 0) context.moveTo(x, y);
      else context.lineTo(x, y);
    }
    context.stroke();

    // Voxels: painter-sorted FAR → NEAR, additive two-sided faces.
    const centeredVoxels = listVoxels(grid).map((v) => ({
      x: v.x - center,
      y: v.y - center,
      z: v.z - center,
      gx: v.x,
      gy: v.y,
      gz: v.z,
      material: v.material,
    }));
    const sorted = sortVoxelsByDepth(centeredVoxels, yaw, pitch);
    const half = 0.4;
    lastPickTargets = [];

    for (const voxel of sorted) {
      const bx = voxel.x;
      const by = voxel.y;
      const bz = voxel.z;
      const mat = VOXEL_MATERIALS[voxel.material] || VOXEL_MATERIALS[DEFAULT_MATERIAL];
      const rel = (dx, dy, dz) => {
        const p = projectLocal(bx + center + dx, by + center + dy, bz + center + dz);
        return { x: p.x, y: p.y, depth: p.depth };
      };
      // Cube corner projections.
      const topA = rel(-half, half, -half);
      const topB = rel(half, half, -half);
      const topC = rel(half, half, half);
      const topD = rel(-half, half, half);
      const botA = rel(-half, -half, -half);
      const botB = rel(half, -half, -half);
      const botC = rel(half, -half, half);
      const botD = rel(-half, -half, half);

      const centerProj = projectLocal(voxel.gx, voxel.gy, voxel.gz);
      const onLayer = voxel.gy === layer;
      const pulse = 0.86 + 0.14 * Math.sin((voxel.gx + voxel.gy + voxel.gz) * 0.9 + yaw * 2);

      // Cube side faces (far → near by face-center depth).
      const sides = [
        { pts: [topA, topB, botB, botA], shade: 0.5, depth: (topA.depth + topB.depth + botA.depth + botB.depth) / 4, normal: [0, 0, -1] },
        { pts: [topB, topC, botC, botB], shade: 0.72, depth: (topB.depth + topC.depth + botB.depth + botC.depth) / 4, normal: [1, 0, 0] },
        { pts: [topC, topD, botD, botC], shade: 0.58, depth: (topC.depth + topD.depth + botC.depth + botD.depth) / 4, normal: [0, 0, 1] },
        { pts: [topD, topA, botA, botD], shade: 0.8, depth: (topD.depth + topA.depth + botD.depth + botA.depth) / 4, normal: [-1, 0, 0] },
      ].sort((a, b) => b.depth - a.depth);

      if ('shadowBlur' in context) {
        context.shadowColor = mat.hex;
        context.shadowBlur = onLayer ? 16 : 10;
      }
      for (const face of sides) {
        const facing = face.normal[0] * sy * Math.cos(pitch) + face.normal[1] * Math.sin(pitch) + face.normal[2] * cy * Math.cos(pitch);
        const alpha = facing > 0 ? 0.72 : 0.3;
        context.fillStyle = rasterColor(mat.id, face.shade * pulse, alpha);
        context.beginPath();
        context.moveTo(face.pts[0].x, face.pts[0].y);
        for (let i = 1; i < face.pts.length; i += 1) context.lineTo(face.pts[i].x, face.pts[i].y);
        context.closePath();
        context.fill();
      }

      // Bright additive top face.
      context.fillStyle = rasterColor(mat.id, 1.18 * pulse, onLayer ? 0.95 : 0.74);
      context.beginPath();
      context.moveTo(topA.x, topA.y);
      context.lineTo(topB.x, topB.y);
      context.lineTo(topC.x, topC.y);
      context.lineTo(topD.x, topD.y);
      context.closePath();
      context.fill();
      context.strokeStyle = rasterColor(mat.id, 1.35, 0.85);
      context.lineWidth = 1;
      context.stroke();

      if ('shadowBlur' in context) {
        context.shadowBlur = 0;
        context.shadowColor = 'transparent';
      }

      lastPickTargets.push({
        x: voxel.gx,
        y: voxel.gy,
        z: voxel.gz,
        sx: centerProj.x,
        sy: centerProj.y,
        radius: scale * 0.55,
        depth: voxel.depth,
      });
    }

    // Rotating axis gizmo (X crimson / Y mint / Z cyan) lower-left.
    const gizmoX = 44;
    const gizmoY = h - 44;
    const gizmoLen = 24;
    const axes = [
      { vec: [1, 0, 0], color: '#ff2e58', label: 'X' },
      { vec: [0, 1, 0], color: '#2dffb3', label: 'Y' },
      { vec: [0, 0, 1], color: '#38bdf8', label: 'Z' },
    ];
    context.lineWidth = 2;
    context.font = '10px ui-monospace, monospace';
    for (const axis of axes) {
      const p = projectVoxelIsometric(axis.vec[0], axis.vec[1], axis.vec[2], yaw, pitch);
      const ex = gizmoX + p.x * gizmoLen;
      const ey = gizmoY + p.y * gizmoLen;
      context.strokeStyle = axis.color;
      context.beginPath();
      context.moveTo(gizmoX, gizmoY);
      context.lineTo(ex, ey);
      context.stroke();
      context.fillStyle = axis.color;
      context.fillText(axis.label, ex + 3, ey + 3);
    }

    context.globalCompositeOperation = 'source-over';
    context.globalAlpha = 1;
    if ('shadowBlur' in context) context.shadowBlur = 0;
  }

  /* ── DOM sync ────────────────────────────────────────────────────────── */

  function readoutText(voxelCount) {
    const twoPi = Math.PI * 2;
    const deg = Math.round(((((yaw % twoPi) + twoPi) % twoPi) * 180) / Math.PI);
    return `${voxelCount} voxels · Layer Y${layer} · ${VOXEL_MATERIALS[material].name} · Mirror ${mirrorX ? 'X' : '–'}${mirrorZ ? 'Z' : '–'} · ${deg}°`;
  }

  function render() {
    if (destroyed) return null;
    const json = exportJSON();
    const stateSnapshot = getState();

    for (const button of els.materialButtons) {
      const id = dataAttr(button, 'voxel-material');
      setPressed(button, id === material);
    }
    for (const button of els.mirrorButtons) {
      const axis = String(dataAttr(button, 'voxel-mirror') || '').toLowerCase();
      setPressed(button, axis === 'x' ? mirrorX : mirrorZ);
    }
    setValue(els.template, template);
    setValue(els.layer, layer);
    setAttr(els.layer, 'max', grid.size - 1);
    setText(els.layerReadout, String(layer));
    setText(els.readout, readoutText(stateSnapshot.voxelCount));
    setDisabled(els.undo, !stateSnapshot.canUndo);
    setDisabled(els.redo, !stateSnapshot.canRedo);
    if (els.json) {
      if ('value' in els.json) els.json.value = json;
      else els.json.textContent = json;
    }
    if (els.worldLink) setAttr(els.worldLink, 'href', VOXEL_WORLD_HREF);
    drawScene();
    return stateSnapshot;
  }

  /* ── Mutations ───────────────────────────────────────────────────────── */

  function commitGrid(nextGrid, record = true) {
    if (record) pushHistory(history, snapshotVoxelGrid(nextGrid));
    else {
      history.present = snapshotVoxelGrid(nextGrid);
      history.past.length = 0;
      history.future.length = 0;
    }
    grid = nextGrid;
    syncGridMeta();
    render();
  }

  function loadTemplate(name, loadOptions = {}) {
    if (destroyed) return false;
    const canonical = normalizeTemplateName(name);
    if (!canonical) return false;
    const record = loadOptions && typeof loadOptions === 'object' ? loadOptions.record !== false : true;
    const nextGrid = createGridFromTemplate(canonical, grid.size, {
      material,
      mirrorX,
      mirrorZ,
      layer,
    });
    template = canonical;
    commitGrid(nextGrid, record);
    return true;
  }

  function setMaterial(nextMaterial) {
    if (destroyed) return false;
    let id = normalizeMaterial(nextMaterial);
    if (!id && Number.isInteger(Number(nextMaterial))) {
      id = VOXEL_MATERIAL_IDS[Number(nextMaterial)] || null;
    }
    if (!id) return false;
    material = id;
    syncGridMeta();
    render();
    return true;
  }

  function setMirror(axisOrConfig, enabled) {
    if (destroyed) return { mirrorX, mirrorZ };
    let changed = false;
    if (axisOrConfig && typeof axisOrConfig === 'object') {
      const cfg = axisOrConfig;
      if ('mirrorX' in cfg || 'x' in cfg) {
        const next = Boolean(cfg.mirrorX ?? cfg.x);
        changed = changed || next !== mirrorX;
        mirrorX = next;
      }
      if ('mirrorZ' in cfg || 'z' in cfg) {
        const next = Boolean(cfg.mirrorZ ?? cfg.z);
        changed = changed || next !== mirrorZ;
        mirrorZ = next;
      }
      if ('axis' in cfg) return setMirror(cfg.axis, cfg.enabled);
    } else if (typeof axisOrConfig === 'boolean') {
      const next = axisOrConfig;
      if (next !== mirrorX || next !== mirrorZ) changed = true;
      mirrorX = next;
      mirrorZ = next;
    } else if (typeof axisOrConfig === 'string') {
      const axis = axisOrConfig.toLowerCase();
      const wantsX = axis.includes('x') || axis === 'both' || axis === 'all' || axis === 'xz';
      const wantsZ = axis.includes('z') || axis === 'both' || axis === 'all' || axis === 'xz';
      if (wantsX) {
        const next = enabled === undefined ? !mirrorX : Boolean(enabled);
        if (next !== mirrorX) changed = true;
        mirrorX = next;
      }
      if (wantsZ) {
        const next = enabled === undefined ? !mirrorZ : Boolean(enabled);
        if (next !== mirrorZ) changed = true;
        mirrorZ = next;
      }
    } else if (axisOrConfig === undefined) {
      mirrorX = !mirrorX;
      mirrorZ = !mirrorZ;
      changed = true;
    }
    syncGridMeta();
    if (changed) render();
    return { mirrorX, mirrorZ };
  }

  function placeVoxel(x, y, z, materialOverride) {
    if (destroyed) return false;
    const ix = Number(x);
    const iy = Number(y);
    const iz = Number(z);
    if (![ix, iy, iz].every(Number.isInteger) || !isInBounds(grid, ix, iy, iz)) return false;
    const mat = materialOverride === undefined ? material : normalizeMaterial(materialOverride);
    if (!mat) return false;
    const nextGrid = toggleVoxel(grid, ix, iy, iz, mat, { mirrorX, mirrorZ });
    const changed = countVoxels(nextGrid) !== countVoxels(grid) ||
      listVoxels(nextGrid).some((voxel) => {
        const existing = grid.voxels.get(cellKey(voxel.x, voxel.y, voxel.z));
        return !existing || existing.material !== voxel.material;
      });
    if (!changed) return false;
    commitGrid(nextGrid, true);
    return true;
  }

  function undo() {
    if (destroyed) return false;
    const snapshot = undoHistory(history);
    if (!snapshot) return false;
    grid = restoreVoxelGrid(grid, snapshot);
    if (snapshot.template) template = normalizeTemplateName(snapshot.template) || template;
    syncGridMeta();
    render();
    return true;
  }

  function redo() {
    if (destroyed) return false;
    const snapshot = redoHistory(history);
    if (!snapshot) return false;
    grid = restoreVoxelGrid(grid, snapshot);
    if (snapshot.template) template = normalizeTemplateName(snapshot.template) || template;
    syncGridMeta();
    render();
    return true;
  }

  function setLayer(nextLayer) {
    if (destroyed) return false;
    const y = clamp(toInteger(nextLayer, layer), 0, grid.size - 1);
    if (y === layer) return true;
    layer = y;
    syncGridMeta();
    render();
    return true;
  }

  function setView(nextYaw, nextPitch) {
    if (destroyed) return false;
    if (nextYaw !== undefined) yaw = finiteNumber(nextYaw, yaw);
    if (nextPitch !== undefined) pitch = clamp(finiteNumber(nextPitch, pitch), -1.35, 1.35);
    render();
    return true;
  }

  function importJSON(input, importOptions = {}) {
    if (destroyed) return false;
    let nextGrid;
    try {
      nextGrid = importBlueprint(input, {
        material,
        mirrorX,
        mirrorZ,
        template,
        layer,
        ...(importOptions && typeof importOptions === 'object' ? importOptions : {}),
      });
    } catch {
      return false;
    }
    if (nextGrid.size !== grid.size) {
      // Keep the mounted grid dimensions stable: only import matching sizes.
      return false;
    }
    if (normalizeMaterial(nextGrid.material)) material = normalizeMaterial(nextGrid.material);
    mirrorX = Boolean(nextGrid.mirrorX);
    mirrorZ = Boolean(nextGrid.mirrorZ);
    layer = clamp(toInteger(nextGrid.layer, layer), 0, grid.size - 1);
    if (nextGrid.template) template = normalizeTemplateName(nextGrid.template) || template;
    commitGrid(nextGrid, true);
    return true;
  }

  function copyJSON() {
    if (destroyed) return Promise.resolve(false);
    const json = exportJSON();
    const setStatus = (text) => setText(els.status, text);
    const finish = (ok) => {
      setStatus(ok ? 'Copied ✓' : 'Select & copy');
      if (copiedTimer && typeof clearTimeout === 'function') clearTimeout(copiedTimer);
      if (typeof setTimeout === 'function') {
        copiedTimer = setTimeout(() => {
          if (!destroyed) setText(els.status, '');
        }, 2400);
        if (copiedTimer && typeof copiedTimer.unref === 'function') copiedTimer.unref();
      }
      return ok;
    };
    const clipboard = win?.navigator?.clipboard;
    if (clipboard && typeof clipboard.writeText === 'function') {
      try {
        return Promise.resolve(clipboard.writeText(json)).then(() => finish(true)).catch(() => finish(false));
      } catch {
        return Promise.resolve(finish(false));
      }
    }
    try {
      if (els.json && typeof els.json.select === 'function') els.json.select();
      if (doc && typeof doc.execCommand === 'function') return Promise.resolve(finish(Boolean(doc.execCommand('copy'))));
    } catch {
      // fall through to manual copy status
    }
    return Promise.resolve(finish(false));
  }

  function getState() {
    const voxels = listVoxels(grid);
    return {
      size: grid.size,
      template,
      material,
      mirrorX,
      mirrorZ,
      layer,
      yaw,
      pitch,
      autoRotate,
      voxelCount: voxels.length,
      count: voxels.length,
      voxels,
      grid: cloneVoxelGrid(grid),
      canUndo: canUndo(history),
      canRedo: canRedo(history),
      undoDepth: history.past.length,
      redoDepth: history.future.length,
      historyLimit: history.limit,
      blueprint: createVoxelBlueprint(grid, blueprintExtras()),
      json: exportJSON(),
      worldHref: VOXEL_WORLD_HREF,
      destroyed,
    };
  }

  /* ── Canvas interaction: orbit drag, click-to-sculpt ─────────────────── */

  function canvasPoint(event) {
    const canvas = els.canvas;
    let rect = { left: 0, top: 0, width: canvasW || 640, height: canvasH || 420 };
    if (canvas && typeof canvas.getBoundingClientRect === 'function') {
      try {
        const measured = canvas.getBoundingClientRect();
        if (measured && measured.width && measured.height) rect = measured;
      } catch {
        // fall back
      }
    }
    const clientX = finiteNumber(event?.clientX ?? event?.x, rect.left + rect.width / 2);
    const clientY = finiteNumber(event?.clientY ?? event?.y, rect.top + rect.height / 2);
    return {
      x: (clientX - rect.left) * ((canvasW || rect.width) / rect.width),
      y: (clientY - rect.top) * ((canvasH || rect.height) / rect.height),
    };
  }

  function pickAt(px, py) {
    // Nearest projected voxel first (lastPickTargets is far → near).
    for (let i = lastPickTargets.length - 1; i >= 0; i -= 1) {
      const target = lastPickTargets[i];
      const dx = px - target.sx;
      const dy = py - target.sy;
      if (dx * dx + dy * dy <= target.radius * target.radius) {
        return { type: 'voxel', x: target.x, y: target.y, z: target.z };
      }
    }
    if (!canvasW || !canvasH) return null;
    const size = grid.size;
    const center = (size - 1) / 2;
    const scale = Math.min(canvasW / (size * 2.15), canvasH / (size * 1.95));
    const originX = canvasW / 2;
    const originY = canvasH * 0.56;
    const dx = (px - originX) / scale;
    const dy = (py - originY) / scale;
    const cy = Math.cos(yaw);
    const sy = Math.sin(yaw);
    const cp = Math.cos(pitch);
    const sp = Math.sin(pitch);
    const right = [cy, 0, -sy];
    const up = [-sy * sp, cp, -cy * sp];
    const toward = [sy * cp, sp, cy * cp];
    if (Math.abs(toward[1]) < 1e-5) return null;
    // Orthographic ray: offset by screen-space dx/dy, march opposite the camera axis.
    const origin = [
      toward[0] * 12 + right[0] * dx - up[0] * dy,
      toward[1] * 12 + right[1] * dx - up[1] * dy,
      toward[2] * 12 + right[2] * dx - up[2] * dy,
    ];
    const ray = [-toward[0], -toward[1], -toward[2]];
    const planeY = layer - center;
    const t = (planeY - origin[1]) / ray[1];
    if (!Number.isFinite(t) || t <= 0) return null;
    const hx = origin[0] + ray[0] * t;
    const hz = origin[2] + ray[2] * t;
    const gx = Math.round(hx + center);
    const gz = Math.round(hz + center);
    if (gx < 0 || gx >= size || gz < 0 || gz >= size) return null;
    return { type: 'grid', x: gx, y: layer, z: gz };
  }

  let pointer = null;
  let dragMoved = false;

  function onPointerDown(event) {
    if (destroyed) return;
    const point = canvasPoint(event);
    pointer = {
      id: event?.pointerId ?? 0,
      startX: point.x,
      startY: point.y,
      lastX: point.x,
      lastY: point.y,
      yaw,
      pitch,
    };
    dragMoved = false;
    if (typeof event?.preventDefault === 'function') event.preventDefault();
    if (els.canvas && typeof els.canvas.setPointerCapture === 'function') {
      try {
        els.canvas.setPointerCapture(event.pointerId);
      } catch {
        // ignore
      }
    }
  }

  function onPointerMove(event) {
    if (destroyed || !pointer) return;
    const point = canvasPoint(event);
    const totalDx = point.x - pointer.startX;
    const totalDy = point.y - pointer.startY;
    if (Math.hypot(totalDx, totalDy) > 3) dragMoved = true;
    if (dragMoved) {
      yaw = pointer.yaw + totalDx * 0.011;
      pitch = clamp(pointer.pitch + totalDy * 0.006, 0.12, 1.2);
      pointer.lastX = point.x;
      pointer.lastY = point.y;
      render();
    }
  }

  function onPointerUp(event) {
    if (destroyed || !pointer) return;
    const point = canvasPoint(event);
    const wasDrag = dragMoved;
    pointer = null;
    dragMoved = false;
    if (wasDrag) return;
    const hit = pickAt(point.x, point.y);
    if (!hit) {
      // Empty click/rim advances the turntable by 15° like the WASM world.
      yaw += Math.PI / 12;
      render();
      return;
    }
    if (hit.type === 'voxel') {
      placeVoxel(hit.x, hit.y, hit.z);
    } else {
      setLayer(hit.y);
      placeVoxel(hit.x, hit.y, hit.z);
    }
  }

  function onPointerCancel() {
    pointer = null;
    dragMoved = false;
  }

  function onCanvasKeyDown(event) {
    const key = event?.key;
    if (key === 'ArrowLeft') {
      yaw -= 0.14;
      render();
      event.preventDefault?.();
    } else if (key === 'ArrowRight') {
      yaw += 0.14;
      render();
      event.preventDefault?.();
    } else if (key === 'ArrowUp') {
      pitch = clamp(pitch + 0.08, 0.12, 1.2);
      render();
      event.preventDefault?.();
    } else if (key === 'ArrowDown') {
      pitch = clamp(pitch - 0.08, 0.12, 1.2);
      render();
      event.preventDefault?.();
    } else if (key === 'z' || key === 'Z') {
      if (event.shiftKey) redo();
      else undo();
      event.preventDefault?.();
    } else if (key === ' ') {
      const hit = { x: Math.floor(grid.size / 2), y: layer, z: Math.floor(grid.size / 2) };
      placeVoxel(hit.x, hit.y, hit.z);
      event.preventDefault?.();
    }
  }

  /* ── Event wiring ────────────────────────────────────────────────────── */

  for (const button of els.materialButtons) {
    listen(button, 'click', () => {
      setMaterial(dataAttr(button, 'voxel-material'));
    });
  }
  for (const button of els.mirrorButtons) {
    listen(button, 'click', () => {
      const axis = String(dataAttr(button, 'voxel-mirror') || '').toLowerCase();
      setMirror(axis);
    });
  }
  listen(els.template, 'change', (event) => {
    const value = event?.target?.value ?? els.template?.value;
    loadTemplate(value);
  });
  listen(els.layer, 'input', (event) => {
    const value = event?.target?.value ?? els.layer?.value;
    setLayer(Number(value));
  });
  listen(els.layer, 'change', (event) => {
    const value = event?.target?.value ?? els.layer?.value;
    setLayer(Number(value));
  });
  listen(els.undo, 'click', () => undo());
  listen(els.redo, 'click', () => redo());
  listen(els.copy, 'click', () => {
    copyJSON();
  });
  listen(els.canvas, 'pointerdown', onPointerDown);
  listen(els.canvas, 'pointermove', onPointerMove);
  listen(els.canvas, 'pointerup', onPointerUp);
  listen(els.canvas, 'pointercancel', onPointerCancel);
  listen(els.canvas, 'keydown', onCanvasKeyDown);

  const onResize = () => {
    if (!destroyed) render();
  };
  listen(win, 'resize', onResize);

  /* ── Turntable animation loop ────────────────────────────────────────── */

  const raf = typeof win?.requestAnimationFrame === 'function'
    ? win.requestAnimationFrame.bind(win)
    : (typeof globalThis.requestAnimationFrame === 'function' ? globalThis.requestAnimationFrame.bind(globalThis) : null);
  const caf = typeof win?.cancelAnimationFrame === 'function'
    ? win.cancelAnimationFrame.bind(win)
    : (typeof globalThis.cancelAnimationFrame === 'function' ? globalThis.cancelAnimationFrame.bind(globalThis) : null);

  let reduceMotion = false;
  try {
    reduceMotion = Boolean(win?.matchMedia?.('(prefers-reduced-motion: reduce)')?.matches);
  } catch {
    reduceMotion = false;
  }

  function tick(timestamp) {
    if (destroyed) return;
    const ts = finiteNumber(timestamp, 0);
    if (lastFrameTs === null) lastFrameTs = ts;
    const dt = clamp((ts - lastFrameTs) / 1000, 0, 0.1);
    lastFrameTs = ts;
    if (autoRotate && !reduceMotion && !pointer) {
      yaw += dt * 0.24;
      drawScene();
      setText(els.readout, readoutText(countVoxels(grid)));
    }
    if (raf) rafId = raf(tick);
  }

  function destroy() {
    if (destroyed) return;
    destroyed = true;
    if (rafId !== null && caf) {
      try {
        caf(rafId);
      } catch {
        // ignore
      }
    }
    rafId = null;
    if (copiedTimer && typeof clearTimeout === 'function') clearTimeout(copiedTimer);
    copiedTimer = null;
    for (const { el, type, handler, listenerOptions } of listeners) {
      if (el && typeof el.removeEventListener === 'function') {
        try {
          el.removeEventListener(type, handler, listenerOptions);
        } catch {
          el.removeEventListener(type, handler);
        }
      }
    }
    listeners.length = 0;
    pointer = null;
    try {
      container.innerHTML = '';
    } catch {
      // ignore read-only hosts
    }
    if (container.classList && typeof container.classList.add === 'function') {
      container.classList.add('vsl-destroyed');
    }
  }

  render();

  if (raf && autoRotate && !reduceMotion && opts.animate !== false) {
    rafId = raf(tick);
  }

  return {
    loadTemplate,
    setMaterial,
    setMirror,
    placeVoxel,
    undo,
    redo,
    setLayer,
    setView,
    exportJSON,
    importJSON,
    copyJSON,
    render,
    getState,
    destroy,
  };
}

export default mountVoxelSculptLab;
