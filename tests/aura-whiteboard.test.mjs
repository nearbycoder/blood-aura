// Verifies Aura Whiteboard 3D, the Blood XR spatial drawing canvas: builds the standalone Blood
// 0.0.26 package to wasm, checks the bxr.abi v1 contract plus wb_* exports, steps simulated XREAL
// Aura frames with bare hands, exercises the 192-node prism pool, palette dock, undo/clear, the
// pre-drawn emblem, AR/VR environments and zero WASM memory page growth.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const buildScript = resolve(root, 'tools/build-whiteboard.mjs');
const wasmPath = resolve(root, 'dist/aura-whiteboard.wasm');
const siteWasmPath = resolve(root, 'site/xr/aura-whiteboard.wasm');

let buildOutput = '';
let wasmBytes = null;

before(() => {
  buildOutput = execFileSync(process.execPath, [buildScript], {
    cwd: root,
    encoding: 'utf8',
    env: { ...process.env, NO_COLOR: '1' },
  });
  wasmBytes = readFileSync(wasmPath);
});

function makePerspective(fovY, aspect, near, far) {
  const f = 1 / Math.tan(fovY / 2);
  const m = new Float32Array(16);
  m[0] = f / aspect;
  m[5] = f;
  m[10] = (far + near) / (near - far);
  m[11] = -1;
  m[14] = (2 * far * near) / (near - far);
  return m;
}

function makeView(eye, quat) {
  const [qx, qy, qz, qw] = quat;
  const r = [
    1 - 2 * (qy * qy + qz * qz), 2 * (qx * qy - qz * qw), 2 * (qx * qz + qy * qw),
    2 * (qx * qy + qz * qw), 1 - 2 * (qx * qx + qz * qz), 2 * (qy * qz - qx * qw),
    2 * (qx * qz - qy * qw), 2 * (qy * qz + qx * qw), 1 - 2 * (qx * qx + qy * qy),
  ];
  const m = new Float32Array(16);
  m[0] = r[0]; m[1] = r[3]; m[2] = r[6]; m[3] = 0;
  m[4] = r[1]; m[5] = r[4]; m[6] = r[7]; m[7] = 0;
  m[8] = r[2]; m[9] = r[5]; m[10] = r[8]; m[11] = 0;
  m[12] = -(r[0] * eye[0] + r[3] * eye[1] + r[6] * eye[2]);
  m[13] = -(r[1] * eye[0] + r[4] * eye[1] + r[7] * eye[2]);
  m[14] = -(r[2] * eye[0] + r[5] * eye[1] + r[8] * eye[2]);
  m[15] = 1;
  return m;
}

function writeHead(x, pos, yaw) {
  const quat = [0, Math.sin(yaw / 2), 0, Math.cos(yaw / 2)];
  const at = abi.IN_HEAD;
  x.input[at] = pos[0];
  x.input[at + 1] = pos[1];
  x.input[at + 2] = pos[2];
  for (let k = 0; k < 4; k++) x.input[at + 3 + k] = quat[k];
  const view = makeView(pos, quat);
  const proj = makePerspective((70 * Math.PI) / 180, 16 / 10, 0.05, 120);
  x.input.set(view, abi.IN_VIEWS);
  x.input.set(proj, abi.IN_VIEWS + 16);
  const rightEye = [pos[0] + 0.032, pos[1], pos[2]];
  x.input.set(makeView(rightEye, quat), abi.IN_VIEWS + abi.VIEW_STRIDE);
  x.input.set(proj, abi.IN_VIEWS + abi.VIEW_STRIDE + 16);
}

function setupInput(x, {
  mode = abi.MODE_AR,
  blend = abi.BLEND_ADDITIVE,
  headPos = [0, 1.6, 0],
  yaw = 0,
  device = abi.DEVICE_ANDROID_XR,
} = {}) {
  x.input.fill(0);
  x.input[abi.IN_DT] = 1 / 120;
  x.input[abi.IN_TIME] = 0;
  x.input[abi.IN_VIEW_COUNT] = 1;
  x.input[abi.IN_MODE] = mode;
  x.input[abi.IN_DEVICE] = device;
  x.input[abi.IN_REFRESH_HZ] = 120;
  x.input[abi.IN_BLEND] = blend;
  x.input[abi.IN_BEAT] = abi.NO_BEAT;
  writeHead(x, headPos, yaw);
}

// A plausible 25-joint bare hand: wrist-to-middle-knuckle is 8.4 cm, thumb and index tips meet
// around `pinch` when pinched, or sit far apart when open, so bxr.input.Tracker reports a pinch.
const HAND_OFFSETS = [
  [0.000, -0.085, 0.015],
  [0.010, -0.070, 0.000], [0.006, -0.045, 0.000], [0.000, -0.020, 0.000], null,
  [0.025, -0.040, -0.010], [0.028, -0.020, -0.006], [0.024, -0.010, -0.002], [0.014, -0.003, 0.000], null,
  [0.004, -0.045, -0.004], [0.000, -0.005, -0.010], [0.000, 0.005, -0.015], [0.000, 0.010, -0.018], [0.000, 0.012, -0.020],
  [-0.013, -0.045, -0.004], [-0.014, -0.005, -0.010], [-0.014, 0.005, -0.015], [-0.014, 0.010, -0.018], [-0.014, 0.012, -0.020],
  [-0.026, -0.045, -0.002], [-0.028, -0.028, -0.004], [-0.028, -0.008, -0.010], [-0.028, 0.002, -0.015], [-0.028, 0.006, -0.018],
];

function setTrackedHand(x, hand, pinch, pinched = false) {
  const base = abi.IN_HANDS + hand * abi.HAND_STRIDE;
  x.input[base + abi.HAND_KIND] = abi.HAND_TRACKED_HAND;
  x.input[base + abi.HAND_TRACKED] = abi.TRACKED_GRIP | abi.TRACKED_AIM | abi.TRACKED_JOINTS;
  x.input[base + abi.HAND_TRIGGER] = 0;
  x.input[base + abi.HAND_SQUEEZE] = 0;
  for (const off of [abi.HAND_GRIP, abi.HAND_AIM]) {
    for (let k = 0; k < 3; k++) x.input[base + off + k] = pinch[k];
    x.input[base + off + 3] = 0;
    x.input[base + off + 4] = 0;
    x.input[base + off + 5] = 0;
    x.input[base + off + 6] = 1;
  }
  for (let j = 0; j < 25; j++) {
    let o = HAND_OFFSETS[j];
    if (j === 4) o = pinched ? [-0.004, 0.0, 0.0] : [-0.040, 0.020, 0.0];
    if (j === 9) o = pinched ? [0.004, 0.0, 0.0] : [0.040, 0.020, 0.0];
    const at = base + abi.HAND_JOINTS + j * abi.JOINT_STRIDE;
    x.input[at] = pinch[0] + o[0];
    x.input[at + 1] = pinch[1] + o[1];
    x.input[at + 2] = pinch[2] + o[2];
    x.input[at + 3] = 0;
    x.input[at + 4] = 0;
    x.input[at + 5] = 0;
    x.input[at + 6] = 1;
    x.input[at + 7] = 0.009;
  }
}

function validateFrame(x, limits) {
  const draws = x.out[abi.OUT_DRAWS];
  const instances = x.out[abi.OUT_INSTANCES];
  const meshes = x.out[abi.OUT_MESH_COUNT];
  const materials = x.out[abi.OUT_MATERIAL_COUNT];
  assert.ok(draws > 0, 'expected non-zero draw commands');
  assert.ok(instances > 0, 'expected non-zero instances');
  assert.ok(draws <= limits.maxDraws, `draws ${draws} exceed ${limits.maxDraws}`);
  assert.ok(instances <= limits.maxInstances, `instances ${instances} exceed ${limits.maxInstances}`);
  assert.ok(x.out[abi.OUT_TRIANGLES] > 0, 'expected non-zero triangles');
  assert.ok(materials > 0 && materials <= abi.MAX_MATERIALS);
  assert.ok(meshes > 0 && meshes <= 64, `expected a small mesh pool, got ${meshes}`);
  let covered = 0;
  for (let d = 0; d < draws; d++) {
    const at = d * abi.DRAW_STRIDE;
    const mesh = x.draws[at + abi.DRAW_MESH];
    const material = x.draws[at + abi.DRAW_MATERIAL];
    const first = x.draws[at + abi.DRAW_FIRST];
    const count = x.draws[at + abi.DRAW_COUNT];
    assert.ok(mesh < meshes, `draw mesh ${mesh} >= mesh count ${meshes}`);
    assert.ok(material < materials, `draw material ${material} >= material count ${materials}`);
    assert.ok(count > 0, 'draw should carry instances');
    assert.ok(first + count <= instances, `draw range ${first}+${count} exceeds ${instances}`);
    for (let i = first; i < first + count; i++) {
      const inst = i * abi.INSTANCE_STRIDE;
      // Word 3 holds the packed RGBA tint as raw bits, not a float, so only transform words are checked.
      for (const k of [0, 1, 2, 4, 5, 6, 7, 8, 9, 10, 11]) {
        assert.ok(Number.isFinite(x.inst[inst + k]), 'instance transform must be finite');
      }
    }
    covered += count;
  }
  assert.equal(covered, instances, 'draw ranges should cover every instance exactly once');
  return { draws, instances, triangles: x.out[abi.OUT_TRIANGLES] };
}

function alloc(x, words) {
  return x.e.blood_alloc(words * 4, 16) >>> 0;
}

function makeStateReader(x) {
  const at = alloc(x, 16);
  return () => {
    const n = x.e.wb_state(x.h, at, 16);
    const words = Array.from(new Uint32Array(x.e.memory.buffer, at, 16));
    return { n, words };
  };
}

const S = {
  color: 0, activeNodes: 1, activeStrokes: 2, undos: 3, clears: 4, poolSize: 5, targetHz: 6,
  frames: 7, drawing: 8, timeMs: 9, lastStroke: 10, totalNodes: 11, paletteHits: 12,
  emblemNodes: 13, strokesIssued: 14, brushes: 15,
};

// Dock layout mirrored from xr-engine/whiteboard/whiteboard.blood for head at EYE, yaw 0:
// forward is (0, 0, -1), right is (1, 0, 0), so dock points are (x, 1.6 + y, -d).
const EYE = [0, 1.6, 0];
const REST = [0.30, 1.40, -0.55];
const ORB_X = -0.44;
const ORB_D = 0.62;
const ORB_Y = [0.22, 0.12, 0.02, -0.08, -0.18];
const orbPos = (i) => [ORB_X, EYE[1] + ORB_Y[i], -ORB_D];
const UNDO_POS = [-0.50, EYE[1] - 0.32, -0.60];
const CLEAR_POS = [-0.38, EYE[1] - 0.32, -0.60];
const LEFT_REST = [-0.30, 1.40, -0.55];

function readEvents(x, counts) {
  const n = x.out[abi.OUT_EVENTS];
  assert.ok(n <= x.events.length / abi.EVENT_STRIDE);
  for (let i = 0; i < n; i++) {
    const kind = x.events[i * abi.EVENT_STRIDE + abi.EV_KIND];
    if (kind === abi.EVENT_SOUND) counts.sounds++;
    else if (kind === abi.EVENT_HAPTIC) counts.haptics++;
  }
  counts.events += n;
}

function makeSim(x, { mode = abi.MODE_AR, blend = abi.BLEND_ADDITIVE } = {}) {
  setupInput(x, { mode, blend, headPos: EYE, yaw: 0 });
  let frame = 0;
  const step = (right, rightPinched, left = LEFT_REST, leftPinched = false) => {
    if (right) setTrackedHand(x, 1, right, rightPinched);
    if (left) setTrackedHand(x, 0, left, leftPinched);
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    frame += 1;
  };
  return { step };
}

async function inspectBoot(bytes) {
  const module = await WebAssembly.compile(bytes);
  const instance = new WebAssembly.Instance(module, {});
  const e = instance.exports;
  e.__wasm_call_ctors?.();
  const cfgAt = e.blood_alloc(abi.CFG_WORDS * 4, 16) >>> 0;
  const h = e.bxr_boot(cfgAt, abi.CFG_WORDS);
  const cfg = Array.from(new Uint32Array(e.memory.buffer, cfgAt, abi.CFG_WORDS));
  return { e, h, cfg };
}

test('build script compiles Aura Whiteboard to valid wasm and publishes site/xr/aura-whiteboard.wasm', () => {
  assert.match(buildOutput, /Aura Whiteboard XR wasm/);
  assert.match(buildOutput, /uncompressed:/);
  assert.match(buildOutput, /gzipped:/);
  assert.ok(buildOutput.includes(wasmPath), 'build log should name dist/aura-whiteboard.wasm');
  assert.ok(existsSync(wasmPath), 'dist/aura-whiteboard.wasm should exist');
  assert.ok(existsSync(siteWasmPath), 'site/xr/aura-whiteboard.wasm should exist');
  assert.ok(statSync(wasmPath).size > 10_000, 'wasm should not be empty');
  assert.ok(WebAssembly.validate(wasmBytes), 'dist/aura-whiteboard.wasm must be valid WebAssembly');
  assert.deepEqual(readFileSync(siteWasmPath), wasmBytes);
  const exports = WebAssembly.Module.exports(new WebAssembly.Module(wasmBytes)).map((e) => e.name);
  for (const name of [
    'bxr_boot', 'bxr_frame', 'bxr_mesh_info', 'bxr_copy_mesh', 'bxr_copy_materials', 'bxr_free',
    'wb_state', 'wb_set_color', 'wb_undo', 'wb_clear',
  ]) {
    assert.ok(exports.includes(name), `wasm should export ${name}`);
  }
});

test('bxr_boot reports bxr.abi v1, VR+AR+hands wants, 120 Hz and pre-allocates the 192-prism pool', async () => {
  const { e, h, cfg } = await inspectBoot(wasmBytes);
  assert.ok(typeof h === 'bigint' && h !== 0n, 'bxr_boot should return a handle');
  assert.equal(cfg[abi.CFG_VERSION], abi.VERSION);
  assert.equal(cfg[abi.CFG_VERSION], 1);
  assert.equal(cfg[abi.CFG_WANTS], abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.equal(cfg[abi.CFG_TARGET_HZ], 120);
  assert.ok(cfg[abi.CFG_MAX_INSTANCES] >= 512, 'pool should have room for hundreds of instances');
  assert.ok(cfg[abi.CFG_MAX_DRAWS] >= 16);
  assert.ok(cfg[abi.CFG_MAX_EVENTS] >= 32);
  e.bxr_free(h);
});

test('frame 1 shows the pre-drawn Aura emblem, palette dock and pure-black AR optics', async () => {
  const x = await Experience.load(wasmBytes);
  assert.equal(x.wants, abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.equal(x.targetHz, 120);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE, headPos: EYE, yaw: 0 });
  setTrackedHand(x, 0, LEFT_REST, false);
  setTrackedHand(x, 1, REST, false);
  x.frame();
  const summary = validateFrame(x, limits);
  const { n, words: st } = readState();
  assert.equal(n, 16, 'wb_state should fill 16 words');
  assert.equal(st[S.color], 1, 'default brush is Prism Cyan');
  assert.equal(st[S.emblemNodes], 30, 'boot should pre-draw the 30-node Aura signature emblem');
  assert.equal(st[S.activeNodes], 30, 'emblem nodes should be visible on frame 1');
  assert.equal(st[S.activeStrokes], 1);
  assert.equal(st[S.poolSize], 192);
  assert.equal(st[S.brushes], 5);
  assert.equal(st[S.targetHz], 120);
  assert.equal(st[S.frames], 1);
  assert.equal(st[S.drawing], 0);
  assert.equal(st[S.lastStroke], 1);
  assert.ok(st[S.activeNodes] <= st[S.poolSize]);
  assert.ok(x.out[abi.OUT_ENTITIES] >= 192 + 30, `expected 192-node pool plus dock, got ${x.out[abi.OUT_ENTITIES]} entities`);
  assert.ok(summary.instances >= 60, `frame 1 should show emblem and dock, saw ${summary.instances}`);
  assert.ok(summary.draws >= 4, 'emblem, orb cores, halos and rings should draw in separate groups');
  assert.ok(x.out[abi.OUT_TRIANGLES] > 1000, 'emblem prisms should carry real geometry');

  // AR uses pure black additive optics so nothing darkens the real room.
  assert.equal(x.env[abi.ENV_EXPOSURE], 1);
  for (const key of [
    abi.ENV_SUN_COLOR, abi.ENV_SUN_COLOR + 1, abi.ENV_SUN_COLOR + 2,
    abi.ENV_SKY_TOP, abi.ENV_SKY_TOP + 1, abi.ENV_SKY_TOP + 2,
    abi.ENV_SKY_HORIZON, abi.ENV_SKY_HORIZON + 1, abi.ENV_SKY_HORIZON + 2,
    abi.ENV_SKY_GROUND, abi.ENV_SKY_GROUND + 1, abi.ENV_SKY_GROUND + 2,
  ]) {
    assert.equal(x.env[key], 0, `AR environment word ${key} should be pure black`);
  }
  assert.equal(x.env[abi.ENV_FOG_START], 0);
  assert.equal(x.env[abi.ENV_FOG_END], 0);
  assert.equal(x.env[abi.ENV_LAMP_REACH], 0);
  x.free();
});

test('right-hand pinch draws air-ribbon stroke nodes, palette/undo/clear pedestals work by bare pinch', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  const sim = makeSim(x);
  const counts = { events: 0, sounds: 0, haptics: 0 };
  const step = (...args) => {
    sim.step(...args);
    validateFrame(x, limits);
    readEvents(x, counts);
  };
  const st = () => readState().words;

  // Open hands settle for a few frames; the emblem is untouched.
  for (let i = 0; i < 8; i++) step(REST, false, LEFT_REST, false);
  assert.equal(st()[S.activeNodes], 30);
  assert.equal(st()[S.drawing], 0);

  // Close the right pinch and hold: the first bead spawns, but no more without movement.
  for (let i = 0; i < 6; i++) step([0.10, 1.50, -0.55], true, LEFT_REST, false);
  let s = st();
  assert.equal(s[S.drawing], 1, 'right pinch should start a stroke');
  assert.equal(s[S.activeNodes], 31, 'stroke start places one prism bead');
  assert.equal(s[S.activeStrokes], 2, 'user stroke is a second stroke beside the emblem');
  assert.equal(s[S.lastStroke], 2);
  assert.equal(s[S.strokesIssued], 3);

  // Move the pinch in 4.4 cm steps: every step beyond 2.5 cm adds an oriented bead.
  for (let k = 1; k <= 6; k++) step([0.10 + 0.04 * k, 1.50 + 0.02 * k, -0.55], true, LEFT_REST, false);
  s = st();
  assert.equal(s[S.activeNodes], 37, 'six >2.5 cm moves should add six more stroke nodes');
  assert.equal(s[S.activeStrokes], 2);
  assert.equal(s[S.lastStroke], 2);
  assert.ok(s[S.totalNodes] >= 37);

  // A tiny sub-2.5 cm wiggle does not spawn a node.
  step([0.34, 1.62, -0.55], true, LEFT_REST, false);
  step([0.35, 1.62, -0.55], true, LEFT_REST, false);
  assert.equal(st()[S.activeNodes], 37, 'motion under 2.5 cm should not spawn a bead');

  // Open the right hand in place, then lower it: drawing stops and the stroke stays in space.
  for (let i = 0; i < 8; i++) step([0.35, 1.62, -0.55], false, LEFT_REST, false);
  s = st();
  assert.equal(s[S.drawing], 0);
  assert.equal(s[S.activeNodes], 37);
  for (let i = 0; i < 4; i++) step(REST, false, LEFT_REST, false);

  // Switch brush by pinching Solar Amber (orb 2) with the right hand: no stroke is drawn.
  for (let i = 0; i < 6; i++) step(orbPos(2), true, LEFT_REST, false);
  s = st();
  assert.equal(s[S.color], 2, 'pinching orb 2 selects Solar Amber');
  assert.equal(s[S.paletteHits], 1);
  assert.equal(s[S.activeNodes], 37, 'palette pinch must not draw a stroke');
  assert.equal(s[S.drawing], 0);
  for (let i = 0; i < 8; i++) step(REST, false, LEFT_REST, false);

  // Left-hand pinch on Pure White (orb 4) also selects a brush.
  for (let i = 0; i < 6; i++) step(REST, false, orbPos(4), true);
  s = st();
  assert.equal(s[S.color], 4, 'left pinch on orb 4 selects Pure White');
  assert.equal(s[S.paletteHits], 2);
  assert.equal(s[S.activeNodes], 37);
  for (let i = 0; i < 8; i++) step(REST, false, LEFT_REST, false);

  // Draw a second stroke in Pure White, then pinch Undo with the left hand.
  for (let i = 0; i < 6; i++) step([-0.10, 1.52, -0.60], true, LEFT_REST, false);
  for (let k = 1; k <= 4; k++) step([-0.10 + 0.04 * k, 1.52, -0.60], true, LEFT_REST, false);
  s = st();
  assert.equal(s[S.activeNodes], 42, 'second stroke adds one start bead plus four trail beads');
  assert.equal(s[S.activeStrokes], 3);
  for (let i = 0; i < 8; i++) step([0.06, 1.52, -0.60], false, LEFT_REST, false);
  for (let i = 0; i < 4; i++) step(REST, false, LEFT_REST, false);

  for (let i = 0; i < 6; i++) step(REST, false, UNDO_POS, true);
  s = st();
  assert.equal(s[S.activeNodes], 37, 'undo removes the last stroke only');
  assert.equal(s[S.activeStrokes], 2);
  assert.equal(s[S.undos], 1);
  assert.equal(s[S.lastStroke], 2);
  for (let i = 0; i < 8; i++) step(REST, false, LEFT_REST, false);

  // A direct wb_undo removes the first user stroke; the emblem remains.
  x.e.wb_undo(x.h);
  s = st();
  assert.equal(s[S.activeNodes], 30);
  assert.equal(s[S.activeStrokes], 1);
  assert.equal(s[S.lastStroke], 1);
  assert.equal(s[S.undos], 2);

  // wb_set_color selects programmatically and ignores out-of-range indices.
  x.e.wb_set_color(x.h, 3);
  assert.equal(st()[S.color], 3);
  x.e.wb_set_color(x.h, 99);
  assert.equal(st()[S.color], 3, 'out-of-range colour index should be ignored');

  // Pinch the Clear pedestal: every stroke node disappears, the canvas is clean.
  for (let i = 0; i < 6; i++) step(REST, false, CLEAR_POS, true);
  s = st();
  assert.equal(s[S.activeNodes], 0, 'clear should hide every stroke node including the emblem');
  assert.equal(s[S.activeStrokes], 0);
  assert.equal(s[S.lastStroke], 0);
  assert.equal(s[S.clears], 1);
  assert.equal(s[S.drawing], 0);
  for (let i = 0; i < 8; i++) step(REST, false, LEFT_REST, false);

  // Draw again after clear, then wb_clear empties it directly.
  for (let i = 0; i < 6; i++) step([0.05, 1.55, -0.62], true, LEFT_REST, false);
  for (let k = 1; k <= 3; k++) step([0.05 + 0.045 * k, 1.55, -0.62], true, LEFT_REST, false);
  assert.equal(st()[S.activeNodes], 4);
  for (let i = 0; i < 8; i++) step([0.185, 1.55, -0.62], false, LEFT_REST, false);
  x.e.wb_clear(x.h);
  s = st();
  assert.equal(s[S.activeNodes], 0);
  assert.equal(s[S.activeStrokes], 0);
  assert.equal(s[S.clears], 2);

  assert.ok(counts.sounds >= 4, 'palette, undo and clear pinches should emit sound events');
  assert.ok(counts.haptics >= 4, 'bare-hand pinches should buzz the acting hand');
  assert.ok(counts.events > counts.sounds, 'events should include haptics alongside sounds');
  x.free();
});

test('the fixed 192-prism pool caps live nodes, recycles oldest slots and undo empties a wrapped stroke', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  const sim = makeSim(x);
  const step = (...args) => {
    sim.step(...args);
    validateFrame(x, limits);
  };
  const st = () => readState().words;

  for (let i = 0; i < 8; i++) step(REST, false, LEFT_REST, false);
  // Start a single exaggerated stroke and travel 230 beads worth of 3 cm steps.
  for (let i = 0; i < 6; i++) step([-0.20, 1.45, -0.60], true, LEFT_REST, false);
  for (let k = 1; k <= 230; k++) {
    const phase = k % 30;
    const x = -0.30 + 0.04 * (phase <= 15 ? phase : 30 - phase);
    const y = 1.45 + 0.08 * Math.sin(k * 0.2);
    step([x, y, -0.60], true, LEFT_REST, false);
  }
  let s = st();
  assert.equal(s[S.activeNodes], 192, 'live stroke nodes must never exceed the fixed 192 pool');
  assert.ok(s[S.totalNodes] > 220, 'nodes should be recycled into the ring once full');
  assert.equal(s[S.lastStroke], 2);
  assert.equal(s[S.activeStrokes], 1, 'the emblem has been recycled by the long stroke');
  // Undo removes every node of the still-live wrapped stroke.
  x.e.wb_undo(x.h);
  s = st();
  assert.equal(s[S.activeNodes], 0);
  assert.equal(s[S.activeStrokes], 0);
  assert.equal(s[S.lastStroke], 0);
  x.free();
});

test('AR keeps pure black passthrough while VR and flat show the glowing midnight studio', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE, headPos: EYE });
  x.frame();
  const arFrame = validateFrame(x, limits);
  const arEmblem = readState().words[S.activeNodes];

  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE, headPos: EYE });
  x.frame();
  const vrFrame = validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0, 'VR preview should show a midnight sky top');
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'VR preview should show a glowing horizon');
  assert.ok(x.env[abi.ENV_SKY_GROUND] > 0, 'VR preview should show a midnight ground');
  assert.ok(x.env[abi.ENV_FOG_END] > x.env[abi.ENV_FOG_START], 'VR preview should have depth fog');
  assert.ok(x.env[abi.ENV_LAMP_REACH] > 0);
  assert.equal(readState().words[S.activeNodes], arEmblem, 'both modes show the same opening emblem');
  assert.ok(vrFrame.instances >= arFrame.instances + 5, 'VR dressing adds grid, glows and visible motes');
  assert.ok(vrFrame.draws > arFrame.draws, 'the midnight grid adds a draw');

  setupInput(x, { mode: abi.MODE_FLAT, blend: abi.BLEND_OPAQUE, device: abi.DEVICE_DESKTOP, headPos: EYE });
  x.frame();
  const flatFrame = validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0 && x.env[abi.ENV_SKY_HORIZON] > 0, 'flat preview should show the midnight studio');
  assert.ok(flatFrame.instances >= vrFrame.instances);

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE, headPos: EYE });
  x.frame();
  const arAgain = validateFrame(x, limits);
  assert.equal(x.env[abi.ENV_SKY_TOP], 0);
  assert.equal(x.env[abi.ENV_SKY_HORIZON], 0);
  assert.equal(arAgain.draws, arFrame.draws);
  assert.equal(arAgain.instances, arFrame.instances);
  x.free();
});

test('mesh and material sync hands a renderer valid geometry and additive glow materials', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE, headPos: EYE });
  x.frame();
  validateFrame(x, limits);
  const meshCount = x.out[abi.OUT_MESH_COUNT];
  const materialCount = x.out[abi.OUT_MATERIAL_COUNT];
  assert.ok(meshCount >= 5, `expected prism, sphere, halo, ring and grid meshes, got ${meshCount}`);
  assert.ok(materialCount >= 4, `expected ink, halo, ring and grid materials, got ${materialCount}`);

  const infoAt = alloc(x, abi.MESH_INFO_WORDS);
  let totalVerts = 0;
  let totalIndices = 0;
  for (let id = 0; id < meshCount; id++) {
    x.e.bxr_mesh_info(x.h, id, infoAt, abi.MESH_INFO_WORDS);
    const info = Array.from(new Uint32Array(x.e.memory.buffer, infoAt, abi.MESH_INFO_WORDS));
    const vertices = info[0];
    const indices = info[1];
    assert.ok(vertices > 0 && indices > 0, `mesh ${id} should have geometry`);
    assert.ok(indices % 3 === 0, 'index count should be a triangle list');
    const vAt = alloc(x, vertices * abi.VERTEX_STRIDE);
    const iAt = alloc(x, indices);
    x.e.bxr_copy_mesh(x.h, id, vAt, vertices * abi.VERTEX_STRIDE, iAt, indices);
    const verts = new Float32Array(x.e.memory.buffer, vAt, vertices * abi.VERTEX_STRIDE);
    const ind = new Uint32Array(x.e.memory.buffer, iAt, indices);
    assert.ok(verts.every((v) => Number.isFinite(v)), `mesh ${id} vertices should be finite`);
    let maxIndex = 0;
    for (let k = 0; k < ind.length; k++) {
      assert.ok(ind[k] < vertices, `mesh ${id} index ${ind[k]} out of range`);
      if (ind[k] > maxIndex) maxIndex = ind[k];
    }
    assert.ok(maxIndex > 0, `mesh ${id} should use more than one vertex`);
    totalVerts += vertices;
    totalIndices += indices;
    x.e.blood_free(vAt, vertices * abi.VERTEX_STRIDE * 4);
    x.e.blood_free(iAt, indices * 4);
  }
  assert.ok(totalVerts >= 100 && totalIndices >= 150, 'meshes should carry real geometry');
  x.e.blood_free(infoAt, abi.MESH_INFO_WORDS * 4);

  const matAt = alloc(x, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE);
  x.e.bxr_copy_materials(x.h, matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE);
  const mats = new Float32Array(x.e.memory.buffer, matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE);
  const shades = new Set();
  let additive = 0;
  let glowTwoSided = 0;
  for (let m = 0; m < materialCount; m++) {
    const at = m * abi.MATERIAL_STRIDE;
    for (let k = 0; k < abi.MATERIAL_STRIDE; k++) {
      assert.ok(Number.isFinite(mats[at + k]), `material ${m} word ${k} should be finite`);
    }
    const shade = mats[at + abi.MAT_SHADE];
    const flags = mats[at + abi.MAT_FLAGS];
    shades.add(shade);
    if ((flags & abi.MATF_ADDITIVE) !== 0) additive++;
    if (shade === abi.SHADE_GLOW) {
      assert.ok((flags & abi.MATF_ADDITIVE) !== 0, 'glow materials should be additive');
      assert.ok((flags & abi.MATF_NO_DEPTH_WRITE) !== 0, 'glow materials should not write depth');
      if ((flags & abi.MATF_TWO_SIDED) !== 0) glowTwoSided++;
    }
    if (shade === abi.SHADE_GRID) assert.ok((flags & abi.MATF_BLEND) !== 0, 'studio grid should be blended');
    if (shade === abi.SHADE_UNLIT) {
      assert.ok((flags & abi.MATF_ADDITIVE) !== 0, 'rings and pedestals should be additive');
      assert.ok((flags & abi.MATF_NO_DEPTH_WRITE) !== 0, 'additive rings should not write depth');
    }
  }
  assert.ok(shades.has(abi.SHADE_GLOW), 'prisms, orbs and icons use glow shading');
  assert.ok(shades.has(abi.SHADE_UNLIT), 'rings and marks use unlit shading');
  assert.ok(shades.has(abi.SHADE_GRID), 'the VR/flat floor uses the grid shader');
  assert.ok(additive >= 3, 'ink glow, halo and ring materials should all be additive');
  assert.ok(glowTwoSided >= 1, 'the prism ink material should be two-sided additive glow');
  x.e.blood_free(matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE * 4);
  x.free();
});

test('long drawing session shows +0 WASM memory page growth after warmup', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const sim = makeSim(x);
  const frames = (n) => x.e.memory.buffer.byteLength / 65536;
  const step = (...args) => {
    sim.step(...args);
    validateFrame(x, limits);
  };

  // Warm up: first busy frame reserves culling scratch, and every interaction path is touched.
  for (let i = 0; i < 8; i++) step(REST, false, LEFT_REST, false);
  for (let i = 0; i < 6; i++) step([0.05, 1.5, -0.6], true, LEFT_REST, false);
  for (let k = 1; k <= 20; k++) step([0.05 + 0.035 * k, 1.5 + 0.02 * (k % 4), -0.6], true, LEFT_REST, false);
  for (let i = 0; i < 8; i++) step(REST, false, LEFT_REST, false);
  for (let i = 0; i < 6; i++) step(REST, false, orbPos(0), true);
  for (let i = 0; i < 8; i++) step(REST, false, LEFT_REST, false);
  for (let i = 0; i < 6; i++) step(REST, false, UNDO_POS, true);
  for (let i = 0; i < 8; i++) step(REST, false, LEFT_REST, false);
  for (let i = 0; i < 30; i++) step(REST, false, LEFT_REST, false);

  const before = frames();
  // 600 frames of cycling draw / release / draw / release with >2.5 cm hand motion.
  for (let cycle = 0; cycle < 12; cycle++) {
    const y0 = 1.44 + 0.02 * (cycle % 5);
    for (let i = 0; i < 5; i++) step([-0.25, y0, -0.58], true, LEFT_REST, false);
    for (let k = 1; k <= 26; k++) {
      step([-0.25 + 0.03 * k, y0 + 0.06 * Math.sin(k * 0.5 + cycle), -0.58 - 0.02 * Math.cos(k * 0.4)], true, LEFT_REST, false);
    }
    for (let i = 0; i < 6; i++) step(REST, false, LEFT_REST, false);
  }
  const after = frames();
  assert.equal(after, before, `WASM memory grew from ${before} to ${after} pages during warm drawing`);
  const st = makeStateReader(x)();
  assert.equal(st.n, 16);
  assert.ok(st.words[S.totalNodes] > 300, 'the session should have spawned hundreds of stroke nodes');
  assert.ok(st.words[S.activeNodes] <= 192, 'live nodes stay within the fixed pool');
  x.free();
});
