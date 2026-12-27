// Blood Aura — Aura Studio 3D Voxel Sculpt Lab tests.
// Covers: module integrity / frozen constants, pure voxel placement, X/Z symmetry
// mirroring, bounded undo/redo history (max 30), JSON blueprint round-trip,
// isometric projection with painter depth sorting, and mock-DOM mount/destroy.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { resolve } from 'node:path';

import {
  BLUEPRINT_FORMAT,
  BLUEPRINT_VERSION,
  DEFAULT_GRID_SIZE,
  DEFAULT_MATERIAL,
  DEFAULT_TEMPLATE,
  HISTORY_LIMIT,
  ISO_PITCH,
  ISO_YAW,
  MAX_HISTORY,
  TARGET_HZ,
  VOXEL_LAB_CSS,
  VOXEL_LAB_STYLE_ID,
  VOXEL_MATERIALS,
  VOXEL_MATERIAL_IDS,
  VOXEL_TEMPLATES,
  VOXEL_TEMPLATE_NAMES,
  VOXEL_WORLD_HREF,
  canRedo,
  canUndo,
  cloneVoxelGrid,
  countVoxels,
  createGridFromTemplate,
  createHistory,
  createVoxelBlueprint,
  createVoxelGrid,
  depthSortVoxels,
  ensureVoxelSculptStyles,
  exportBlueprint,
  getVoxel,
  importBlueprint,
  isInBounds,
  listVoxels,
  mountVoxelSculptLab,
  normalizeMaterial,
  normalizeTemplateName,
  parseBlueprint,
  projectVoxelIsometric,
  pushHistory,
  redoHistory,
  removeVoxel,
  restoreVoxelGrid,
  serializeBlueprint,
  snapshotVoxelGrid,
  sortVoxelsByDepth,
  toggleVoxel,
  undoHistory,
} from '../site/js/voxel-sculpt-lab.js';

const MODULE_PATH = resolve('site/js/voxel-sculpt-lab.js');

/* ── Module integrity & frozen constants ────────────────────────────────── */

test('voxel-sculpt-lab.js exists, is substantial, and passes node --check', () => {
  assert.ok(existsSync(MODULE_PATH), 'site/js/voxel-sculpt-lab.js exists');
  assert.ok(statSync(MODULE_PATH).size > 20_000, 'module contains the full lab');
  const source = readFileSync(MODULE_PATH, 'utf8');
  assert.match(source, /export function createVoxelGrid\s*\(/);
  assert.match(source, /export function toggleVoxel\s*\(/);
  assert.match(source, /export function projectVoxelIsometric\s*\(/);
  assert.match(source, /export function mountVoxelSculptLab\s*\(/);
  assert.match(source, /export default mountVoxelSculptLab/);
  assert.match(source, /additive-optics/i);
  const check = spawnSync(process.execPath, ['--check', MODULE_PATH], { encoding: 'utf8' });
  assert.equal(check.status, 0, check.stderr || check.stdout);
});

test('module imports in Node without a DOM and exposes no top-level document access', () => {
  assert.equal(typeof globalThis.document, 'undefined');
  assert.equal(typeof globalThis.window, 'undefined');
});

test('VOXEL_MATERIALS is frozen with crimson, cyan, gold and violet swatches', () => {
  assert.ok(Object.isFrozen(VOXEL_MATERIALS));
  assert.deepEqual(Object.keys(VOXEL_MATERIALS), ['crimson', 'cyan', 'gold', 'violet']);
  assert.deepEqual(VOXEL_MATERIAL_IDS, ['crimson', 'cyan', 'gold', 'violet']);
  assert.equal(DEFAULT_MATERIAL, 'cyan');
  const expected = {
    crimson: '#ff2e58',
    cyan: '#38bdf8',
    gold: '#ffbf3a',
    violet: '#b06bff',
  };
  for (const id of VOXEL_MATERIAL_IDS) {
    const material = VOXEL_MATERIALS[id];
    assert.ok(Object.isFrozen(material), `${id} frozen`);
    assert.equal(material.id, id);
    assert.equal(material.hex, expected[id]);
    assert.ok(Object.isFrozen(material.rgb));
    assert.ok(Object.isFrozen(material.linear));
    assert.ok(material.rgb.every((channel) => channel >= 0 && channel <= 255));
    assert.ok(material.linear.every((channel) => channel >= 0 && channel <= 1));
    assert.equal(normalizeMaterial(id.toUpperCase()), id);
  }
  assert.equal(normalizeMaterial('plasma'), null);
  assert.equal(normalizeMaterial(null), null);
});

test('VOXEL_TEMPLATES is frozen with Cyber Arch, Orbital Spire, Prism Cube and Clear Grid', () => {
  assert.ok(Object.isFrozen(VOXEL_TEMPLATES));
  assert.deepEqual(Object.keys(VOXEL_TEMPLATES), [
    'Cyber Arch',
    'Orbital Spire',
    'Prism Cube',
    'Clear Grid',
  ]);
  assert.deepEqual(VOXEL_TEMPLATE_NAMES, [
    'Cyber Arch',
    'Orbital Spire',
    'Prism Cube',
    'Clear Grid',
  ]);
  assert.equal(DEFAULT_TEMPLATE, 'Cyber Arch');
  assert.equal(VOXEL_WORLD_HREF, './arcade.html?world=aura-studio3d');
  assert.equal(TARGET_HZ, 120);
  assert.equal(MAX_HISTORY, 30);
  assert.equal(HISTORY_LIMIT, 30);

  for (const name of VOXEL_TEMPLATE_NAMES) {
    const template = VOXEL_TEMPLATES[name];
    assert.ok(Object.isFrozen(template), `${name} frozen`);
    assert.equal(template.name, name);
    assert.ok(Object.isFrozen(template.voxels), `${name} voxels frozen`);
    assert.match(template.description, /\w/);
    const seen = new Set();
    for (const voxel of template.voxels) {
      assert.ok(Object.isFrozen(voxel));
      assert.ok(Number.isInteger(voxel.x) && voxel.x >= 0 && voxel.x < DEFAULT_GRID_SIZE);
      assert.ok(Number.isInteger(voxel.y) && voxel.y >= 0 && voxel.y < DEFAULT_GRID_SIZE);
      assert.ok(Number.isInteger(voxel.z) && voxel.z >= 0 && voxel.z < DEFAULT_GRID_SIZE);
      assert.ok(VOXEL_MATERIALS[voxel.material], `${name} has valid material`);
      const key = `${voxel.x},${voxel.y},${voxel.z}`;
      assert.ok(!seen.has(key), `${name} has no duplicate cell ${key}`);
      seen.add(key);
    }
    if (name === 'Clear Grid') assert.equal(template.voxels.length, 0);
    else assert.ok(template.voxels.length >= 20, `${name} is a substantial sculpture`);
  }
  assert.equal(normalizeTemplateName('cyber-arch'), 'Cyber Arch');
  assert.equal(normalizeTemplateName('  ORBITAL   SPIRE '), 'Orbital Spire');
  assert.equal(normalizeTemplateName('prism_cube'), 'Prism Cube');
  assert.equal(normalizeTemplateName('nope'), null);
});

test('scoped CSS defines the additive-optics lab shell and responsive rules', () => {
  assert.ok(VOXEL_LAB_CSS.length > 4000);
  assert.match(VOXEL_LAB_CSS, /\.vsl\s*\{/);
  assert.match(VOXEL_LAB_CSS, /\.vsl-canvas\s*\{/);
  assert.match(VOXEL_LAB_CSS, /\.vsl-swatch/);
  assert.match(VOXEL_LAB_CSS, /prefers-reduced-motion/);
  assert.match(VOXEL_LAB_CSS, /@media \(max-width: 640px\)/);
  assert.equal(VOXEL_LAB_STYLE_ID, 'voxel-sculpt-lab-styles');
});

/* ── Pure grid + placement + mirroring ──────────────────────────────────── */

test('createVoxelGrid defaults to an empty 8³ grid and clamps size', () => {
  const grid = createVoxelGrid();
  assert.equal(grid.size, DEFAULT_GRID_SIZE);
  assert.equal(grid.size, 8);
  assert.ok(grid.voxels instanceof Map);
  assert.equal(countVoxels(grid), 0);
  assert.equal(grid.material, 'cyan');
  assert.equal(grid.mirrorX, false);
  assert.equal(grid.mirrorZ, false);
  assert.equal(isInBounds(grid, 0, 0, 0), true);
  assert.equal(isInBounds(grid, 7, 7, 7), true);
  assert.equal(isInBounds(grid, 8, 0, 0), false);
  assert.equal(isInBounds(grid, -1, 0, 0), false);
  assert.equal(createVoxelGrid(4).size, 4);
  assert.equal(createVoxelGrid(1).size, 2);
  assert.equal(createVoxelGrid(99).size, 24);
  assert.equal(createVoxelGrid(5.9).size, 5);
});

test('toggleVoxel places and removes voxels purely without mutating the input grid', () => {
  const original = createVoxelGrid(8);
  const placed = toggleVoxel(original, 2, 3, 4, 'gold');

  assert.notEqual(placed, original);
  assert.equal(countVoxels(original), 0, 'input grid untouched');
  assert.equal(getVoxel(original, 2, 3, 4), null);
  assert.equal(countVoxels(placed), 1);
  const voxel = getVoxel(placed, 2, 3, 4);
  assert.deepEqual({ ...voxel }, { x: 2, y: 3, z: 4, material: 'gold' });
  assert.ok(Object.isFrozen(voxel));
  assert.equal(placed.size, 8);

  const removed = toggleVoxel(placed, 2, 3, 4, 'crimson');
  assert.notEqual(removed, placed);
  assert.equal(countVoxels(placed), 1, 'previous state preserved for undo');
  assert.equal(countVoxels(removed), 0);
  assert.equal(getVoxel(removed, 2, 3, 4), null);

  // Out of bounds / fractional coordinates are ignored, returning an unchanged clone.
  for (const args of [[8, 0, 0], [-1, 0, 0], [0, 8, 0], [0, 0, 8], [1.5, 2, 3]]) {
    const next = toggleVoxel(placed, ...args, 'cyan');
    assert.notEqual(next, placed);
    assert.equal(countVoxels(next), 1);
    assert.deepEqual(listVoxels(next), listVoxels(placed));
  }
  assert.throws(() => toggleVoxel(placed, 1, 1, 1, 'plasma'), /Unknown voxel material/);
});

test('X mirror toggles a symmetric pair and removing the primary removes both', () => {
  const empty = createVoxelGrid(8);
  const mirrored = toggleVoxel(empty, 1, 2, 1, 'cyan', { mirrorX: true, mirrorZ: false });
  assert.equal(countVoxels(mirrored), 2);
  assert.equal(getVoxel(mirrored, 1, 2, 1).material, 'cyan');
  assert.equal(getVoxel(mirrored, 6, 2, 1).material, 'cyan');
  assert.equal(getVoxel(mirrored, 1, 2, 6), null);

  const pairedOff = toggleVoxel(mirrored, 1, 2, 1, 'cyan', { mirrorX: true, mirrorZ: false });
  assert.equal(countVoxels(pairedOff), 0, 'primary removal clears mirror partner');

  // Toggling from the mirrored side removes the original as well.
  const offFromMirror = toggleVoxel(mirrored, 6, 2, 1, 'gold', { mirrorX: true, mirrorZ: false });
  assert.equal(countVoxels(offFromMirror), 0);
  assert.equal(countVoxels(mirrored), 2);
});

test('Z mirror toggles a symmetric pair', () => {
  const empty = createVoxelGrid(8);
  const mirrored = toggleVoxel(empty, 1, 2, 1, 'violet', { mirrorX: false, mirrorZ: true });
  assert.equal(countVoxels(mirrored), 2);
  assert.equal(getVoxel(mirrored, 1, 2, 1).material, 'violet');
  assert.equal(getVoxel(mirrored, 1, 2, 6).material, 'violet');
  assert.equal(getVoxel(mirrored, 6, 2, 1), null);

  const pairedOff = toggleVoxel(mirrored, 1, 2, 6, 'violet', { mirrorX: false, mirrorZ: true });
  assert.equal(countVoxels(pairedOff), 0);
});

test('X + Z mirroring fills all four quadrants and dedupes the center on odd grids', () => {
  const empty = createVoxelGrid(8);
  const quad = toggleVoxel(empty, 1, 2, 1, 'crimson', { mirrorX: true, mirrorZ: true });
  assert.equal(countVoxels(quad), 4);
  for (const [x, z] of [[1, 1], [6, 1], [1, 6], [6, 6]]) {
    assert.equal(getVoxel(quad, x, 2, z).material, 'crimson', `quadrant ${x},${z}`);
  }
  assert.equal(countVoxels(toggleVoxel(quad, 6, 2, 6, 'crimson', { mirrorX: true, mirrorZ: true })), 0);

  // Existing mirror partner keeps its own material when a new primary is placed.
  const partnerFirst = toggleVoxel(empty, 6, 2, 1, 'gold', { mirrorX: false, mirrorZ: false });
  const filled = toggleVoxel(partnerFirst, 1, 2, 1, 'cyan', { mirrorX: true, mirrorZ: false });
  assert.equal(countVoxels(filled), 2);
  assert.equal(getVoxel(filled, 1, 2, 1).material, 'cyan');
  assert.equal(getVoxel(filled, 6, 2, 1).material, 'gold');

  // Odd grid: center at 4 mirrors to itself, so only one voxel is created.
  const odd = createVoxelGrid(9);
  const center = toggleVoxel(odd, 4, 3, 4, 'gold', { mirrorX: true, mirrorZ: true });
  assert.equal(countVoxels(center), 1);
  assert.equal(getVoxel(center, 4, 3, 4).material, 'gold');
  const axis = toggleVoxel(odd, 4, 3, 1, 'cyan', { mirrorX: true, mirrorZ: true });
  assert.equal(countVoxels(axis), 2);
  assert.equal(getVoxel(axis, 4, 3, 7).material, 'cyan');
});

test('clone, list, remove and clear helpers behave deterministically', () => {
  let grid = createGridFromTemplate('Prism Cube', 8, { material: 'violet', mirrorX: true });
  assert.ok(countVoxels(grid) > 0);
  const clone = cloneVoxelGrid(grid);
  assert.notEqual(clone, grid);
  assert.notEqual(clone.voxels, grid.voxels);
  assert.equal(countVoxels(clone), countVoxels(grid));
  assert.equal(clone.material, 'violet');
  assert.equal(clone.mirrorX, true);
  assert.equal(clone.template, 'Prism Cube');
  const listed = listVoxels(grid);
  assert.equal(listed.length, countVoxels(grid));
  const sortedKeys = listed.map((v) => [v.y, v.z, v.x]);
  const reSorted = [...sortedKeys].sort((a, b) => a[0] - b[0] || a[1] - b[1] || a[2] - b[2]);
  assert.deepEqual(sortedKeys, reSorted);

  const removed = removeVoxel(grid, listed[0].x, listed[0].y, listed[0].z);
  assert.equal(countVoxels(removed), countVoxels(grid) - 1);
  assert.equal(getVoxel(removed, listed[0].x, listed[0].y, listed[0].z), null);
  assert.ok(getVoxel(grid, listed[0].x, listed[0].y, listed[0].z), 'removeVoxel is pure');

  const cleared = toggleVoxel(createVoxelGrid(8), 0, 0, 0, 'cyan'); // keep helper imported
  assert.equal(countVoxels(cleared), 1);
  grid = cloneVoxelGrid(createGridFromTemplate('Clear Grid'));
  assert.equal(countVoxels(grid), 0);
});

/* ── Isometric projection & painter depth sorting ───────────────────────── */

test('projectVoxelIsometric maps axes deterministically for yaw=0, pitch=0', () => {
  const p = projectVoxelIsometric(1, 2, 3, 0, 0);
  assert.equal(p.x, 1);
  assert.equal(p.y, -2);
  assert.equal(p.depth, -3);
  assert.equal(projectVoxelIsometric(0, 1, 0, 0, 0).y, -1, 'Y points up on screen');
  assert.equal(projectVoxelIsometric(1, 0, 0, 0, 0).x, 1, 'X points right');
  const origin = projectVoxelIsometric(0, 0, 0, ISO_YAW, ISO_PITCH);
  assert.ok(Math.abs(origin.x) < 1e-12 && Math.abs(origin.y) < 1e-12 && Math.abs(origin.depth) < 1e-12);
});

test('projectVoxelIsometric elevates with pitch and remains finite for non-finite inputs', () => {
  const flat = projectVoxelIsometric(0, 0, 2, 0, 0);
  const tilted = projectVoxelIsometric(0, 0, 2, 0, Math.PI / 4);
  assert.notEqual(flat.y, tilted.y);
  assert.ok(Math.abs(tilted.y - 2 * Math.sin(Math.PI / 4)) < 1e-12, 'pitch projects +Z down-screen toward the camera');
  assert.ok(Math.abs(tilted.depth + 2 * Math.cos(Math.PI / 4)) < 1e-12, '+Z approaches the camera (smaller depth)');
  for (const value of [projectVoxelIsometric(NaN, 1, 2, 0.4, 0.5), projectVoxelIsometric(1, 2, 3, Infinity, undefined)]) {
    assert.ok(Number.isFinite(value.x) && Number.isFinite(value.y) && Number.isFinite(value.depth));
  }
  const near = projectVoxelIsometric(1, 1, 1, ISO_YAW, ISO_PITCH);
  const far = projectVoxelIsometric(-1, -1, -1, ISO_YAW, ISO_PITCH);
  assert.ok(near.depth < far.depth, 'positive octant sits nearer the default orbit camera');
});

test('sortVoxelsByDepth paints far → near, annotates screen coords and supports nearFirst', () => {
  const voxels = [
    { x: 1, y: 1, z: 1, material: 'cyan' },
    { x: -1, y: -1, z: -1, material: 'gold' },
    { x: 0, y: 2, z: 0, material: 'crimson' },
    { x: -2, y: 0, z: 1, material: 'violet' },
  ];
  const snapshot = JSON.stringify(voxels);
  const sorted = sortVoxelsByDepth(voxels, ISO_YAW, ISO_PITCH);
  assert.equal(sorted.length, 4);
  assert.equal(JSON.stringify(voxels), snapshot, 'input list untouched');
  for (let i = 1; i < sorted.length; i += 1) {
    assert.ok(sorted[i - 1].depth >= sorted[i].depth, 'far-to-near depth order');
  }
  const far = sorted[0];
  const near = sorted[sorted.length - 1];
  assert.equal(far.x, -1);
  assert.equal(near.x, 1);
  for (const entry of sorted) {
    assert.ok(Number.isFinite(entry.sx) && Number.isFinite(entry.sy));
    assert.equal(entry.sx, entry.projection.x);
    assert.equal(entry.sy, entry.projection.y);
    assert.equal(entry.depth, projectVoxelIsometric(entry.x, entry.y, entry.z, ISO_YAW, ISO_PITCH).depth);
  }
  const nearFirst = sortVoxelsByDepth(voxels, ISO_YAW, ISO_PITCH, { nearFirst: true });
  for (let i = 1; i < nearFirst.length; i += 1) {
    assert.ok(nearFirst[i - 1].depth <= nearFirst[i].depth, 'near-to-far option');
  }
  assert.equal(depthSortVoxels, sortVoxelsByDepth);

  // Accepts a grid directly and ignores malformed entries.
  const grid = createGridFromTemplate('Cyber Arch');
  const fromGrid = sortVoxelsByDepth(grid, ISO_YAW, ISO_PITCH);
  assert.equal(fromGrid.length, countVoxels(grid));
  assert.equal(sortVoxelsByDepth([null, { x: 'bad' }, ...voxels]).length, 4);
});

/* ── Undo / redo history stack (max 30) ─────────────────────────────────── */

test('history stack supports undo, redo, redo clearing and a hard 30-step limit', () => {
  const history = createHistory('s0', 50);
  assert.equal(history.limit, 30, 'limit clamps to MAX_HISTORY');
  assert.equal(canUndo(history), false);
  assert.equal(canRedo(history), false);
  assert.equal(undoHistory(history), null);
  assert.equal(redoHistory(history), null);

  pushHistory(history, 's1');
  pushHistory(history, 's2');
  assert.equal(history.present, 's2');
  assert.equal(history.past.length, 2);
  assert.equal(canUndo(history), true);
  assert.equal(undoHistory(history), 's1');
  assert.equal(undoHistory(history), 's0');
  assert.equal(undoHistory(history), null);
  assert.equal(canRedo(history), true);
  assert.equal(redoHistory(history), 's1');
  assert.equal(redoHistory(history), 's2');

  // Undo then push clears the redo branch.
  assert.equal(undoHistory(history), 's1');
  pushHistory(history, 'branch');
  assert.equal(canRedo(history), false);
  assert.equal(history.future.length, 0);
  assert.equal(redoHistory(history), null);

  // 40 commits keep only the newest 30 undo steps.
  const bounded = createHistory(0);
  for (let i = 1; i <= 40; i += 1) pushHistory(bounded, i);
  assert.equal(bounded.present, 40);
  assert.equal(bounded.past.length, 30);
  assert.equal(bounded.past[0], 10);
  let undone = 0;
  let last = null;
  while (undoHistory(bounded) !== null) {
    undone += 1;
    last = bounded.present;
  }
  assert.equal(undone, 30);
  assert.equal(last, 10);
  assert.equal(undoHistory(bounded), null);

  let redone = 0;
  while (redoHistory(bounded) !== null) redone += 1;
  assert.equal(redone, 30);
  assert.equal(bounded.present, 40);

  // Snapshot values are cloned, so later mutation cannot corrupt history entries.
  const snapshots = createHistory({ list: [1] });
  const next = { list: [1, 2] };
  pushHistory(snapshots, next);
  next.list.push(3);
  assert.deepEqual(undoHistory(snapshots), { list: [1] });
  assert.deepEqual(history.push('again'), history);
  assert.equal(typeof history.undo, 'function');
  assert.equal(typeof history.canUndo, 'function');
});

test('grid snapshots restore voxel state through history helpers', () => {
  const grid = toggleVoxel(createVoxelGrid(8), 1, 1, 1, 'cyan');
  const snap = snapshotVoxelGrid(grid);
  assert.deepEqual(snap, {
    size: 8,
    template: null,
    voxels: [{ x: 1, y: 1, z: 1, material: 'cyan' }],
  });
  const restored = restoreVoxelGrid(createVoxelGrid(8, { material: 'gold' }), snap);
  assert.equal(countVoxels(restored), 1);
  assert.equal(getVoxel(restored, 1, 1, 1).material, 'cyan');
  assert.equal(restored.material, 'gold', 'metadata preserved on target grid');

  const history = createHistory(snap);
  const next = toggleVoxel(grid, 2, 2, 2, 'gold');
  pushHistory(history, snapshotVoxelGrid(next));
  const undone = undoHistory(history);
  assert.deepEqual(undone.voxels, snap.voxels);
  const redone = redoHistory(history);
  assert.equal(redone.voxels.length, 2);
});

/* ── JSON blueprint export / import ─────────────────────────────────────── */

test('JSON blueprint export → import round-trips voxels, metadata and formatting', () => {
  const grid = createGridFromTemplate('Prism Cube', 8, {
    material: 'gold',
    mirrorX: true,
    mirrorZ: false,
    template: 'Prism Cube',
    layer: 2,
  });
  const json = exportBlueprint(grid, { material: 'gold', mirrorX: true, mirrorZ: false, layer: 2 });
  assert.equal(typeof json, 'string');
  assert.equal(serializeBlueprint(grid, { material: 'gold', mirrorX: true, mirrorZ: false, layer: 2 }), json);
  const parsed = JSON.parse(json);
  assert.equal(parsed.format, BLUEPRINT_FORMAT);
  assert.equal(parsed.version, BLUEPRINT_VERSION);
  assert.equal(parsed.world, 'aura-studio3d');
  assert.equal(parsed.targetHz, 120);
  assert.equal(parsed.size, 8);
  assert.equal(parsed.material, 'gold');
  assert.equal(parsed.mirrorX, true);
  assert.equal(parsed.mirrorZ, false);
  assert.equal(parsed.template, 'Prism Cube');
  assert.equal(parsed.layer, 2);
  assert.equal(parsed.voxelCount, countVoxels(grid));
  assert.equal(parsed.voxels.length, countVoxels(grid));
  assert.ok(parsed.voxels.every((v) => Number.isInteger(v.x) && Number.isInteger(v.y) && Number.isInteger(v.z)));
  assert.equal(createVoxelBlueprint(grid, { material: 'gold', mirrorX: true, mirrorZ: false, layer: 2 }).voxelCount, countVoxels(grid));

  const imported = importBlueprint(json);
  assert.equal(imported.size, 8);
  assert.equal(countVoxels(imported), countVoxels(grid));
  assert.equal(imported.material, 'gold');
  assert.equal(imported.mirrorX, true);
  assert.equal(imported.mirrorZ, false);
  assert.equal(imported.template, 'Prism Cube');
  assert.equal(imported.layer, 2);
  assert.deepEqual(listVoxels(imported), listVoxels(grid));
  assert.equal(exportBlueprint(imported), json, 'second export is byte-identical');

  const compact = exportBlueprint(grid, { space: 0, material: 'gold', mirrorX: true, mirrorZ: false, layer: 2 });
  assert.ok(!compact.includes('\n'));
  assert.deepEqual(parseBlueprint(compact).voxels.size, imported.voxels.size);
  assert.equal(parseBlueprint(compact, {}).size, 8);

  // Accepts a plain object and dedupes repeated cells (last write wins).
  const custom = importBlueprint({
    format: BLUEPRINT_FORMAT,
    version: 1,
    size: 4,
    material: 'crimson',
    voxels: [
      { x: 1, y: 0, z: 1, material: 'crimson' },
      { x: 1, y: 0, z: 1, material: 'cyan' },
      { x: 3, y: 3, z: 3, material: 'violet' },
    ],
  });
  assert.equal(custom.size, 4);
  assert.equal(countVoxels(custom), 2);
  assert.equal(getVoxel(custom, 1, 0, 1).material, 'cyan');
  assert.equal(getVoxel(custom, 3, 3, 3).material, 'violet');

  const emptyJson = exportBlueprint(createVoxelGrid(8));
  assert.equal(countVoxels(importBlueprint(emptyJson)), 0);
});

test('importBlueprint rejects malformed, unsupported, and out-of-bounds blueprints', () => {
  assert.throws(() => importBlueprint('{not json'), /Invalid voxel blueprint JSON/);
  assert.throws(() => importBlueprint(null), /must be a JSON object/);
  assert.throws(() => importBlueprint([]), /must be a JSON object/);
  assert.throws(
    () => importBlueprint({ format: 'other-format', version: 1, size: 8, voxels: [] }),
    /Unsupported voxel blueprint format/,
  );
  assert.throws(
    () => importBlueprint({ format: BLUEPRINT_FORMAT, version: 9, size: 8, voxels: [] }),
    /Unsupported voxel blueprint version/,
  );
  assert.throws(() => importBlueprint({ size: 99, voxels: [] }), /size must be an integer/);
  assert.throws(() => importBlueprint({ size: 8, voxels: 'nope' }), /voxels array/);
  assert.throws(() => importBlueprint({ size: 8, voxels: [{}] }), /non-integer coordinates/);
  assert.throws(
    () => importBlueprint({ size: 8, voxels: [{ x: 8, y: 0, z: 0, material: 'cyan' }] }),
    /out of bounds/,
  );
  assert.throws(
    () => importBlueprint({ size: 8, voxels: [{ x: 0, y: 0, z: 0, material: 'plasma' }] }),
    /unknown material/,
  );
  assert.throws(() => importBlueprint({ size: 8, voxels: [null] }), /must be an object/);
});

/* ── Mock DOM helpers for mount / destroy ───────────────────────────────── */

function createMockContext() {
  const calls = [];
  const record = (name) => (...args) => calls.push([name, ...args]);
  return {
    calls,
    globalCompositeOperation: 'source-over',
    globalAlpha: 1,
    fillStyle: '#000000',
    strokeStyle: '#000000',
    lineWidth: 1,
    shadowBlur: 0,
    shadowColor: 'transparent',
    font: '',
    setTransform: record('setTransform'),
    fillRect: record('fillRect'),
    beginPath: record('beginPath'),
    moveTo: record('moveTo'),
    lineTo: record('lineTo'),
    closePath: record('closePath'),
    stroke: record('stroke'),
    fill: record('fill'),
    ellipse: record('ellipse'),
    arc: record('arc'),
    fillText: record('fillText'),
    save: record('save'),
    restore: record('restore'),
    setLineDash: record('setLineDash'),
    createRadialGradient: () => ({ addColorStop() {} }),
  };
}

function camelDataKey(name) {
  return name.replace(/^data-/, '').replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
}

function createMockElement(tagName = 'div', attrs = {}, ownerDocument = null) {
  const listeners = new Map();
  const attributes = new Map();
  const classSet = new Set();
  const el = {
    tagName: String(tagName).toUpperCase(),
    ownerDocument,
    id: '',
    textContent: '',
    innerHTML: '',
    value: '',
    checked: false,
    disabled: false,
    selected: false,
    style: {},
    dataset: {},
    width: 0,
    height: 0,
    clientWidth: 0,
    clientHeight: 0,
    attributes,
    classList: {
      add: (name) => classSet.add(name),
      remove: (name) => classSet.delete(name),
      contains: (name) => classSet.has(name),
      toggle: (name, force) => {
        if (force === undefined) {
          if (classSet.has(name)) classSet.delete(name);
          else classSet.add(name);
        } else if (force) classSet.add(name);
        else classSet.delete(name);
        return classSet.has(name);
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
      const payload = { target: this, preventDefault() {}, ...event };
      for (const fn of Array.from(listeners.get(type) || [])) fn(payload);
      return payload;
    },
    listenerCount(type) {
      return listeners.get(type)?.size || 0;
    },
    totalListeners() {
      let total = 0;
      for (const set of listeners.values()) total += set.size;
      return total;
    },
    setAttribute(name, value) {
      const stringValue = String(value);
      attributes.set(name, stringValue);
      if (name === 'id') this.id = stringValue;
      if (name === 'href') this.href = stringValue;
      if (name === 'value') this.value = stringValue;
      if (name.startsWith('data-')) this.dataset[camelDataKey(name)] = stringValue;
    },
    getAttribute(name) {
      return attributes.has(name) ? attributes.get(name) : null;
    },
    hasAttribute(name) {
      return attributes.has(name);
    },
    removeAttribute(name) {
      attributes.delete(name);
    },
    focus() {},
    select() {
      this.selected = true;
    },
    setPointerCapture() {},
    releasePointerCapture() {},
    getBoundingClientRect() {
      return { left: 0, top: 0, width: 720, height: 480, right: 720, bottom: 480 };
    },
  };
  for (const [name, value] of Object.entries(attrs)) el.setAttribute(name, value);
  return el;
}

function createMockEnvironment() {
  const doc = {
    head: {
      children: [],
      appendChild(el) {
        this.children.push(el);
        return el;
      },
    },
    createElement(tag) {
      return createMockElement(tag, {}, doc);
    },
    getElementById(id) {
      return doc.head.children.find((el) => el.id === id) || null;
    },
  };

  const frames = new Map();
  let nextFrameId = 1;
  const winListeners = new Map();
  const copied = [];
  const win = {
    devicePixelRatio: 1,
    navigator: {
      clipboard: {
        writeText: async (text) => {
          copied.push(text);
        },
      },
    },
    requestAnimationFrame(cb) {
      const id = nextFrameId;
      nextFrameId += 1;
      frames.set(id, cb);
      return id;
    },
    cancelAnimationFrame(id) {
      frames.delete(id);
    },
    matchMedia() {
      return { matches: false };
    },
    addEventListener(type, fn) {
      if (!winListeners.has(type)) winListeners.set(type, new Set());
      winListeners.get(type).add(fn);
    },
    removeEventListener(type, fn) {
      winListeners.get(type)?.delete(fn);
    },
  };
  doc.defaultView = win;

  const canvas = createMockElement('canvas', {}, doc);
  canvas.width = 960;
  canvas.height = 560;
  const context = createMockContext();
  canvas.getContext = (type) => (type === '2d' ? context : null);

  const make = (tag, attrs) => createMockElement(tag, attrs, doc);
  const materialButtons = ['crimson', 'cyan', 'gold', 'violet'].map((id) =>
    make('button', { type: 'button', 'data-voxel-material': id }),
  );
  const mirrorButtons = ['x', 'z'].map((axis) =>
    make('button', { type: 'button', 'data-voxel-mirror': axis }),
  );
  const elements = {
    '[data-voxel-canvas]': canvas,
    '[data-voxel-readout]': make('div', { 'data-voxel-readout': '' }),
    '[data-voxel-template]': make('select', { 'data-voxel-template': '' }),
    '[data-voxel-layer]': make('input', { 'data-voxel-layer': '', value: '0' }),
    '[data-voxel-layer-readout]': make('span', { 'data-voxel-layer-readout': '' }),
    '[data-voxel-undo]': make('button', { 'data-voxel-undo': '' }),
    '[data-voxel-redo]': make('button', { 'data-voxel-redo': '' }),
    '[data-voxel-copy]': make('button', { 'data-voxel-copy': '' }),
    '[data-voxel-json]': make('textarea', { 'data-voxel-json': '' }),
    '[data-voxel-status]': make('span', { 'data-voxel-status': '' }),
    '[data-voxel-world-link]': make('a', { 'data-voxel-world-link': '', href: VOXEL_WORLD_HREF }),
    '[data-voxel-root]': make('div', { 'data-voxel-root': '' }),
  };
  const queryAll = {
    '[data-voxel-material]': materialButtons,
    '[data-voxel-mirror]': mirrorButtons,
  };

  const container = createMockElement('div', {}, doc);
  container.querySelector = (selector) => elements[selector] || null;
  container.querySelectorAll = (selector) => queryAll[selector] || [];

  return {
    doc,
    win,
    container,
    canvas,
    context,
    elements,
    materialButtons,
    mirrorButtons,
    copied,
    frames,
    winListeners,
    styleCount: () => doc.head.children.filter((el) => el.id === VOXEL_LAB_STYLE_ID).length,
    runFrame(timestamp) {
      const pending = Array.from(frames.entries());
      frames.clear();
      for (const [, cb] of pending) cb(timestamp);
    },
  };
}

/* ── Mount / destroy ────────────────────────────────────────────────────── */

test('mountVoxelSculptLab returns a safe no-op controller for invalid containers', () => {
  for (const invalid of [null, undefined, 42, {}, '#missing']) {
    const controller = mountVoxelSculptLab(invalid, { template: 'Clear Grid' });
    assert.equal(typeof controller.loadTemplate, 'function');
    assert.equal(typeof controller.setMaterial, 'function');
    assert.equal(typeof controller.setMirror, 'function');
    assert.equal(typeof controller.placeVoxel, 'function');
    assert.equal(typeof controller.undo, 'function');
    assert.equal(typeof controller.redo, 'function');
    assert.equal(typeof controller.getState, 'function');
    assert.equal(typeof controller.destroy, 'function');
    assert.equal(controller.loadTemplate('Prism Cube'), false);
    assert.equal(controller.setMaterial('gold'), false);
    assert.equal(controller.placeVoxel(1, 1, 1), false);
    assert.equal(controller.undo(), false);
    assert.equal(controller.redo(), false);
    assert.equal(controller.getState().destroyed, true);
    controller.destroy();
  }
});

test('mountVoxelSculptLab renders the lab shell, styles, arcade link and canvas', () => {
  const env = createMockEnvironment();
  const controller = mountVoxelSculptLab(env.container, {
    template: 'Cyber Arch',
    material: 'crimson',
    autoRotate: false,
  });
  try {
    const html = env.container.innerHTML;
    assert.match(html, /data-voxel-root/);
    assert.match(html, /href="\.\/arcade\.html\?world=aura-studio3d"/);
    assert.match(html, /data-voxel-world-link/);
    assert.match(html, /data-voxel-canvas/);
    assert.match(html, /data-voxel-material="crimson"/);
    assert.match(html, /data-voxel-material="cyan"/);
    assert.match(html, /data-voxel-material="gold"/);
    assert.match(html, /data-voxel-material="violet"/);
    assert.match(html, /data-voxel-mirror="x"/);
    assert.match(html, /data-voxel-mirror="z"/);
    assert.match(html, /<option value="Cyber Arch" selected>/);
    assert.match(html, /<option value="Orbital Spire"/);
    assert.match(html, /<option value="Prism Cube"/);
    assert.match(html, /<option value="Clear Grid"/);
    assert.match(html, /data-voxel-layer/);
    assert.match(html, /data-voxel-undo/);
    assert.match(html, /data-voxel-redo/);
    assert.match(html, /data-voxel-copy/);
    assert.match(html, /data-voxel-json/);
    assert.match(html, /120 Hz/);

    assert.equal(env.styleCount(), 1, 'stylesheet injected once');
    const style = env.doc.head.children[0];
    assert.equal(style.id, VOXEL_LAB_STYLE_ID);
    assert.equal(style.textContent, VOXEL_LAB_CSS);
    ensureVoxelSculptStyles(env.doc);
    assert.equal(env.styleCount(), 1, 'stylesheet injection is idempotent');

    const state = controller.getState();
    assert.equal(state.size, 8);
    assert.equal(state.template, 'Cyber Arch');
    assert.equal(state.material, 'crimson');
    assert.equal(state.mirrorX, false);
    assert.equal(state.mirrorZ, false);
    assert.equal(state.layer, 0);
    assert.equal(state.voxelCount, VOXEL_TEMPLATES['Cyber Arch'].voxels.length);
    assert.equal(state.voxels.length, state.voxelCount);
    assert.ok(state.grid instanceof Object && state.grid.voxels instanceof Map);
    assert.equal(state.canUndo, false);
    assert.equal(state.canRedo, false);
    assert.equal(state.historyLimit, MAX_HISTORY);
    assert.equal(state.worldHref, VOXEL_WORLD_HREF);
    assert.equal(state.destroyed, false);
    assert.equal(state.blueprint.format, BLUEPRINT_FORMAT);
    assert.equal(state.blueprint.material, 'crimson');

    assert.equal(env.materialButtons[0].getAttribute('aria-pressed'), 'true');
    assert.equal(env.materialButtons[1].getAttribute('aria-pressed'), 'false');
    assert.equal(env.elements['[data-voxel-template]'].value, 'Cyber Arch');
    assert.equal(env.elements['[data-voxel-layer]'].value, '0');
    assert.equal(env.elements['[data-voxel-layer]'].getAttribute('max'), '7');
    assert.equal(env.elements['[data-voxel-undo]'].disabled, true);
    assert.equal(env.elements['[data-voxel-redo]'].disabled, true);
    assert.equal(env.elements['[data-voxel-world-link]'].href, VOXEL_WORLD_HREF);
    const jsonValue = env.elements['[data-voxel-json]'].value;
    assert.equal(typeof jsonValue, 'string');
    assert.equal(JSON.parse(jsonValue).format, BLUEPRINT_FORMAT);
    assert.match(env.elements['[data-voxel-readout]'].textContent, new RegExp(`${state.voxelCount} voxels`));
    assert.match(env.elements['[data-voxel-readout]'].textContent, /Layer Y0/);
    assert.match(env.elements['[data-voxel-readout]'].textContent, /Crimson/);

    // Canvas painted additive-optics geometry.
    assert.ok(env.context.calls.length > 50, 'canvas renderer issued draw calls');
    assert.ok(env.context.calls.some(([name]) => name === 'fillRect'));
    assert.ok(env.context.calls.some(([name]) => name === 'lineTo'));
    assert.ok(env.context.calls.some(([name]) => name === 'fillText'));
    assert.equal(env.frames.size, 0, 'autoRotate:false does not schedule animation frames');
  } finally {
    controller.destroy();
  }
});

test('controller material, mirror, layer, template and undo/redo API works with X/Z symmetry', () => {
  const env = createMockEnvironment();
  const controller = mountVoxelSculptLab(env.container, {
    template: 'Clear Grid',
    autoRotate: false,
  });
  try {
    assert.equal(controller.getState().voxelCount, 0);
    assert.equal(controller.setMaterial('gold'), true);
    assert.equal(controller.getState().material, 'gold');
    assert.equal(controller.setMaterial('plasma'), false);
    assert.equal(controller.getState().material, 'gold');
    assert.equal(controller.setMaterial(3), true);
    assert.equal(controller.getState().material, 'violet');
    assert.equal(controller.setMaterial(99), false);
    assert.equal(controller.getState().material, 'violet');
    assert.equal(controller.setMaterial('cyan'), true);
    assert.equal(env.materialButtons[1].getAttribute('aria-pressed'), 'true');
    assert.equal(env.materialButtons[2].getAttribute('aria-pressed'), 'false');

    assert.deepEqual(controller.setMirror('x', true), { mirrorX: true, mirrorZ: false });
    assert.deepEqual(controller.setMirror('z', true), { mirrorX: true, mirrorZ: true });
    assert.deepEqual(controller.setMirror('x'), { mirrorX: false, mirrorZ: true });
    assert.deepEqual(controller.setMirror({ mirrorX: true, mirrorZ: false }), { mirrorX: true, mirrorZ: false });
    assert.deepEqual(controller.setMirror({ x: false, z: true }), { mirrorX: false, mirrorZ: true });
    assert.deepEqual(controller.setMirror('both', true), { mirrorX: true, mirrorZ: true });
    assert.deepEqual(controller.setMirror(true), { mirrorX: true, mirrorZ: true });
    assert.deepEqual(controller.setMirror(false), { mirrorX: false, mirrorZ: false });

    assert.equal(controller.setLayer(3), true);
    assert.equal(controller.getState().layer, 3);
    assert.equal(controller.setLayer(999), true);
    assert.equal(controller.getState().layer, 7);
    assert.equal(controller.setLayer(-4), true);
    assert.equal(controller.getState().layer, 0);
    assert.equal(controller.setLayer(2), true);

    // Symmetric placement via API.
    assert.deepEqual(controller.setMirror('both', true), { mirrorX: true, mirrorZ: true });
    assert.equal(controller.placeVoxel(1, 2, 1), true);
    let state = controller.getState();
    assert.equal(state.voxelCount, 4);
    assert.equal(state.canUndo, true);
    assert.equal(state.undoDepth, 1);
    for (const [x, z] of [[1, 1], [6, 1], [1, 6], [6, 6]]) {
      assert.ok(state.voxels.some((v) => v.x === x && v.y === 2 && v.z === z && v.material === 'cyan'));
    }
    assert.equal(controller.placeVoxel(1, 2, 1), true, 'toggling occupied primary removes all four');
    assert.equal(controller.getState().voxelCount, 0);

    assert.equal(controller.undo(), true);
    assert.equal(controller.getState().voxelCount, 4);
    assert.equal(controller.getState().canRedo, true);
    assert.equal(controller.undo(), true);
    assert.equal(controller.getState().voxelCount, 0, 'undo returns to the Clear Grid template');
    assert.equal(controller.undo(), false, 'no older history in this mount');
    assert.equal(controller.redo(), true);
    assert.equal(controller.getState().voxelCount, 4);
    assert.equal(controller.redo(), true);
    assert.equal(controller.getState().voxelCount, 0);
    assert.equal(controller.redo(), false);

    // Invalid placement coordinates and material overrides are rejected.
    assert.equal(controller.placeVoxel(8, 0, 0), false);
    assert.equal(controller.placeVoxel(-1, 0, 0), false);
    assert.equal(controller.placeVoxel(1.5, 0, 0), false);
    assert.equal(controller.placeVoxel(1, 1, 1, 'plasma'), false);
    assert.equal(controller.placeVoxel(1, 1, 1, 'gold'), true);
    assert.equal(controller.getState().voxels.find((v) => v.x === 1 && v.y === 1 && v.z === 1).material, 'gold');

    // Template switcher by API.
    assert.equal(controller.loadTemplate('nope'), false);
    assert.equal(controller.loadTemplate('prism-cube'), true);
    assert.equal(controller.getState().template, 'Prism Cube');
    assert.equal(controller.getState().voxelCount, VOXEL_TEMPLATES['Prism Cube'].voxels.length);
    assert.equal(controller.loadTemplate('Orbital Spire', { record: false }), true);
    assert.equal(controller.getState().template, 'Orbital Spire');
    assert.equal(controller.getState().canUndo, false, 'record:false resets history');
    assert.equal(controller.loadTemplate('Clear Grid'), true);
    assert.equal(controller.getState().voxelCount, 0);
    assert.equal(controller.undo(), true);
    assert.equal(controller.getState().template, 'Orbital Spire', 'undo restores prior template voxels');
  } finally {
    controller.destroy();
  }
});

test('DOM controls drive material, mirror, template, layer, undo/redo and copy', async () => {
  const env = createMockEnvironment();
  const controller = mountVoxelSculptLab(env.container, {
    template: 'Clear Grid',
    autoRotate: false,
  });
  try {
    // Click material swatch button.
    env.materialButtons[2].dispatch('click');
    assert.equal(controller.getState().material, 'gold');

    // Click mirror X and Z toggles.
    env.mirrorButtons[0].dispatch('click');
    assert.equal(controller.getState().mirrorX, true);
    assert.equal(env.mirrorButtons[0].getAttribute('aria-pressed'), 'true');
    env.mirrorButtons[1].dispatch('click');
    assert.equal(controller.getState().mirrorZ, true);
    assert.equal(env.mirrorButtons[1].getAttribute('aria-pressed'), 'true');

    // Place via API then undo/redo buttons.
    assert.equal(controller.placeVoxel(2, 1, 2), true);
    const placedCount = controller.getState().voxelCount; // 4 mirrored voxels
    assert.equal(placedCount, 4);
    assert.equal(env.elements['[data-voxel-undo]'].disabled, false);
    env.elements['[data-voxel-undo]'].dispatch('click');
    assert.equal(controller.getState().voxelCount, 0);
    assert.equal(env.elements['[data-voxel-redo]'].disabled, false);
    env.elements['[data-voxel-redo]'].dispatch('click');
    assert.equal(controller.getState().voxelCount, 4);

    // Template select change.
    env.elements['[data-voxel-template]'].value = 'Prism Cube';
    env.elements['[data-voxel-template]'].dispatch('change');
    assert.equal(controller.getState().template, 'Prism Cube');
    assert.equal(controller.getState().voxelCount, VOXEL_TEMPLATES['Prism Cube'].voxels.length);

    // Layer slider input + change.
    env.elements['[data-voxel-layer]'].value = '5';
    env.elements['[data-voxel-layer]'].dispatch('input');
    assert.equal(controller.getState().layer, 5);
    assert.equal(env.elements['[data-voxel-layer-readout]'].textContent, '5');
    env.elements['[data-voxel-layer]'].value = '2';
    env.elements['[data-voxel-layer]'].dispatch('change');
    assert.equal(controller.getState().layer, 2);

    // Copy JSON button → clipboard + status feedback.
    env.elements['[data-voxel-copy]'].dispatch('click');
    await Promise.resolve();
    await Promise.resolve();
    assert.equal(env.copied.length, 1);
    const pasted = JSON.parse(env.copied[0]);
    assert.equal(pasted.format, BLUEPRINT_FORMAT);
    assert.equal(pasted.template, 'Prism Cube');
    assert.equal(pasted.voxelCount, VOXEL_TEMPLATES['Prism Cube'].voxels.length);
    assert.match(env.elements['[data-voxel-status]'].textContent, /Copied/);

    const direct = await controller.copyJSON();
    assert.equal(direct, true);
    assert.equal(env.copied.length, 2);
    assert.equal(JSON.parse(env.copied[1]).format, BLUEPRINT_FORMAT);

    // Import JSON round-trip through the mounted controller.
    const source = createGridFromTemplate('Cyber Arch', 8, {
      material: 'violet',
      mirrorX: true,
      mirrorZ: false,
      layer: 4,
    });
    const sourceJson = exportBlueprint(source, { material: 'violet', mirrorX: true, mirrorZ: false, layer: 4 });
    assert.equal(controller.importJSON(sourceJson), true);
    const importedState = controller.getState();
    assert.equal(importedState.template, 'Cyber Arch');
    assert.equal(importedState.material, 'violet');
    assert.equal(importedState.mirrorX, true);
    assert.equal(importedState.mirrorZ, false);
    assert.equal(importedState.layer, 4);
    assert.equal(importedState.voxelCount, VOXEL_TEMPLATES['Cyber Arch'].voxels.length);
    assert.equal(controller.importJSON('{bad json'), false);
    assert.equal(controller.importJSON(exportBlueprint(createVoxelGrid(4))), false, 'size mismatch rejected');
  } finally {
    controller.destroy();
  }
});

test('canvas orbit drag, voxel click removal, grid click placement and keyboard shortcuts', () => {
  const env = createMockEnvironment();
  const controller = mountVoxelSculptLab(env.container, {
    template: 'Clear Grid',
    material: 'cyan',
    autoRotate: false,
  });
  const yaw0 = controller.getState().yaw;
  try {
    controller.setView(0, 0.6);
    assert.equal(controller.getState().yaw, 0);
    assert.ok(Math.abs(controller.getState().pitch - 0.6) < 1e-12);

    // Drag horizontally rotates the turntable without placing a voxel.
    env.canvas.dispatch('pointerdown', { clientX: 100, clientY: 100, pointerId: 1 });
    env.canvas.dispatch('pointermove', { clientX: 180, clientY: 112, pointerId: 1 });
    env.canvas.dispatch('pointerup', { clientX: 180, clientY: 112, pointerId: 1 });
    const draggedYaw = controller.getState().yaw;
    assert.ok(draggedYaw > 0.5, 'drag advances yaw');
    assert.equal(controller.getState().voxelCount, 0, 'drag does not place');

    // Keydown orbit + undo/redo shortcuts.
    env.canvas.dispatch('keydown', { key: 'ArrowLeft' });
    assert.ok(controller.getState().yaw < draggedYaw);
    env.canvas.dispatch('keydown', { key: 'ArrowRight' });
    env.canvas.dispatch('keydown', { key: 'ArrowUp' });
    assert.ok(controller.getState().pitch > 0.6);

    // Empty rim click advances by 15°.
    controller.setView(0, 0.6);
    env.canvas.dispatch('pointerdown', { clientX: 5, clientY: 5, pointerId: 2 });
    env.canvas.dispatch('pointerup', { clientX: 5, clientY: 5, pointerId: 2 });
    const afterRim = controller.getState().yaw;
    assert.ok(afterRim > 0);

    // Click a projected grid cell to place a voxel on the active layer.
    controller.setView(0, 0.6);
    controller.setLayer(0);
    controller.render();
    const scale = Math.min(720 / (8 * 2.15), 480 / (8 * 1.95));
    const originX = 360;
    const originY = 480 * 0.56;
    const projectCell = (gx, gy, gz) => {
      const p = projectVoxelIsometric(gx - 3.5, gy - 3.5, gz - 3.5, 0, 0.6);
      return { x: originX + p.x * scale, y: originY + p.y * scale };
    };
    const target = projectCell(2, 0, 3);
    env.canvas.dispatch('pointerdown', { clientX: target.x, clientY: target.y, pointerId: 3 });
    env.canvas.dispatch('pointerup', { clientX: target.x, clientY: target.y, pointerId: 3 });
    let state = controller.getState();
    assert.equal(state.voxelCount, 1);
    assert.equal(getVoxel(state.grid, 2, 0, 3).material, 'cyan');

    // Click the projected voxel itself to toggle it off.
    const voxelTarget = projectCell(2, 0, 3);
    env.canvas.dispatch('pointerdown', { clientX: voxelTarget.x, clientY: voxelTarget.y, pointerId: 4 });
    env.canvas.dispatch('pointerup', { clientX: voxelTarget.x, clientY: voxelTarget.y, pointerId: 4 });
    assert.equal(controller.getState().voxelCount, 0);

    // Keyboard undo (z) and redo (Shift+Z).
    env.canvas.dispatch('keydown', { key: 'z' });
    assert.equal(controller.getState().voxelCount, 1);
    env.canvas.dispatch('keydown', { key: 'Z', shiftKey: true });
    assert.equal(controller.getState().voxelCount, 0);

    // Space places at the center cell on the current layer.
    env.canvas.dispatch('keydown', { key: ' ' });
    assert.equal(controller.getState().voxelCount, 1);
    assert.ok(getVoxel(controller.getState().grid, 4, 0, 4));

    // Pointer cancel clears an in-flight drag.
    env.canvas.dispatch('pointerdown', { clientX: 300, clientY: 200, pointerId: 5 });
    env.canvas.dispatch('pointercancel', {});
    env.canvas.dispatch('pointerup', { clientX: 300, clientY: 200, pointerId: 5 });
    assert.notEqual(controller.getState().yaw, yaw0);
  } finally {
    controller.destroy();
  }
});

test('controller history is capped at 30 steps and auto-rotation ticks via requestAnimationFrame', () => {
  const env = createMockEnvironment();
  const controller = mountVoxelSculptLab(env.container, {
    template: 'Clear Grid',
    autoRotate: true,
  });
  try {
    assert.equal(env.frames.size, 1, 'animation loop scheduled');
    assert.equal(controller.getState().autoRotate, true);
    const yaw0 = controller.getState().yaw;
    env.runFrame(0);
    env.runFrame(100);
    const yaw1 = controller.getState().yaw;
    assert.ok(yaw1 > yaw0, 'auto-rotation advances yaw');
    assert.equal(env.frames.size, 1, 'next frame scheduled');

    // 35 unique placements: only the newest 30 undo steps survive.
    for (let i = 0; i < 35; i += 1) {
      const x = i % 8;
      const y = Math.floor(i / 8);
      assert.equal(controller.placeVoxel(x, y, 0), true);
    }
    let state = controller.getState();
    assert.equal(state.voxelCount, 35);
    assert.equal(state.undoDepth, 30);
    let undos = 0;
    while (controller.undo()) undos += 1;
    assert.equal(undos, 30);
    state = controller.getState();
    assert.equal(state.voxelCount, 5, 'oldest five placements fall off the 30-step stack');
    assert.equal(state.canUndo, false);
    let redos = 0;
    while (controller.redo()) redos += 1;
    assert.equal(redos, 30);
    assert.equal(controller.getState().voxelCount, 35);
  } finally {
    controller.destroy();
  }
});

test('destroy removes listeners, cancels animation, clears markup and makes methods inert', async () => {
  const env = createMockEnvironment();
  const controller = mountVoxelSculptLab(env.container, { autoRotate: true });
  assert.ok(env.container.innerHTML.length > 1000);
  assert.ok(env.canvas.totalListeners() > 0);
  assert.ok((env.winListeners.get('resize')?.size || 0) > 0);
  assert.equal(env.frames.size, 1);
  assert.ok(env.styleCount() >= 1);

  const firstFrame = [...env.frames.values()][0];
  assert.equal(typeof firstFrame, 'function');

  controller.destroy();
  assert.equal(env.container.innerHTML, '');
  assert.equal(env.container.classList.contains('vsl-destroyed'), true);
  assert.equal(env.canvas.totalListeners(), 0);
  assert.equal(env.frames.size, 0, 'pending animation frame cancelled');
  for (const button of env.materialButtons) assert.equal(button.totalListeners(), 0);
  for (const button of env.mirrorButtons) assert.equal(button.totalListeners(), 0);
  assert.equal(env.elements['[data-voxel-undo]'].totalListeners(), 0);
  assert.equal(env.elements['[data-voxel-copy]'].totalListeners(), 0);
  assert.equal(env.winListeners.get('resize')?.size || 0, 0);
  assert.equal(controller.getState().destroyed, true);
  assert.equal(controller.render(), null);
  assert.equal(controller.loadTemplate('Prism Cube'), false);
  assert.equal(controller.setMaterial('gold'), false);
  assert.equal(controller.placeVoxel(1, 1, 1), false);
  assert.equal(controller.undo(), false);
  assert.equal(controller.redo(), false);
  assert.equal(controller.setLayer(2), false);
  assert.equal(controller.setView(1, 1), false);
  assert.equal(controller.importJSON(exportBlueprint(createVoxelGrid(8))), false);
  assert.equal(await controller.copyJSON(), false);
  controller.destroy();
  assert.equal(env.container.innerHTML, '');
});

test('mount resolves a CSS selector string through document.querySelector', () => {
  const env = createMockEnvironment();
  env.doc.querySelector = (selector) => (selector === '#sculpt' ? env.container : null);
  const previousDocument = globalThis.document;
  globalThis.document = env.doc;
  try {
    const controller = mountVoxelSculptLab('#sculpt', { template: 'Clear Grid', autoRotate: false });
    assert.equal(controller.getState().destroyed, false);
    assert.equal(controller.getState().template, 'Clear Grid');
    assert.equal(controller.placeVoxel(0, 0, 0), true);
    assert.equal(controller.getState().voxelCount, 1);
    controller.destroy();
    const missing = mountVoxelSculptLab('#not-there');
    assert.equal(missing.getState().destroyed, true);
  } finally {
    if (previousDocument === undefined) delete globalThis.document;
    else globalThis.document = previousDocument;
  }
});
